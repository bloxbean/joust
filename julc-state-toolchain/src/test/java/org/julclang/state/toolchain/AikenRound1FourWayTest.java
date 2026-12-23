package org.julclang.state.toolchain;

import org.julclang.state.aiken.AikenCompiler;
import org.julclang.state.dsl.JscMain;
import org.julclang.state.dsl.v2.Interpreter.BigMapV;
import org.julclang.state.dsl.v2.Interpreter.Bytes;
import org.julclang.state.dsl.v2.Interpreter.Rec;
import org.julclang.state.processor.JoustProcessor;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import javax.tools.Diagnostic;
import javax.tools.DiagnosticCollector;
import javax.tools.JavaFileObject;
import javax.tools.SimpleJavaFileObject;
import javax.tools.ToolProvider;
import java.math.BigInteger;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import static org.julclang.state.toolchain.FourWay.rec;
import static org.junit.jupiter.api.Assertions.*;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/**
 * Round r1 on #262 (ADR-0026 M4b): regressions for the Aiken backend's findings, each built through both build paths (the
 * processor's, as Gradle runs it: {@code jsc --onchain aiken} then javac with the JOUST and JuLC processors and the Aiken
 * options; and the toolchain's two phases), their Aiken scripts byte-equal, and, where a vector set is given, every leg
 * of the four-way run with the Aiken validator beside JuLC's, in the default and the traced build, every context's
 * verdict and whole trace list equal on both validators.
 * <ul>
 *   <li>C300: states made only of BigMaps (one map, two maps): the creation and every continuing commit write the whole
 *       state record (no spread, which Aiken's {@code -D} build refuses as a redundant update). The two-map contract
 *       (C308) writes one map, the other, both at once, and reads one while writing the other.</li>
 *   <li>C301: Safes with its owned record renamed {@code Input} (a name the generated Aiken keeps: {@code Input__}) and its
 *       payable owned init: the generated result's Java component is the declared record, not the Aiken spelling.</li>
 *   <li>V1000: declared types and variants named like the validator's unqualified stdlib imports (Certificate, Publishing,
 *       Voting, Proposing, Withdrawing), with and without purpose handlers: 20 builds, each on both backends; one in the
 *       four-way run.</li>
 * </ul>
 */
class AikenRound1FourWayTest {

    static final String DIR = JscGen.PKG.replace('.', '/') + "/";
    static final byte[] OWNER = fill(0x0A), ANN = fill(0xA1), BEN = fill(0xB2), EVE = fill(0xEE);
    static final BigInteger T0 = BigInteger.valueOf(1_800_000_000_000L);

    static final String MAP_ONLY = """
            jsc 1
            package org.julclang.state.fuzz

            // #262 C300: a state of one BigMap and nothing else.
            contract MapOnly {
              state { balances: BigMap<Bytes, Int> }

              init() {
                return { balances: BigMap.empty() }
              }

              action credit(k: Bytes, n: Int) open {
                require(n > 0, "a positive credit")
                return { balances: balances.set(k, balances[k] + n) }
              }

              action debit(k: Bytes, n: Int) open {
                const have = balances[k]
                require(n > 0 && n <= have, "not that much")
                return { ...state, balances: balances.set(k, have - n) }
              }

              destroy close() open {
                pay(caller, balance)
              }
            }
            """;

    static final String MAP_PAIR = """
            jsc 1
            package org.julclang.state.fuzz

            // #262 C300 and C308: a state of two BigMaps and nothing else (field indices 0 and 1 in the map claims).
            contract MapPair {
              state { counts: BigMap<Bytes, Int>, tags: BigMap<Bytes, Bytes> }

              init() {
                return { counts: BigMap.empty(), tags: BigMap.empty() }
              }

              action count(k: Bytes, n: Int) open {
                require(n > 0, "a positive count")
                return { ...state, counts: counts.set(k, counts[k] + n) }
              }

              action tag(k: Bytes, v: Bytes) open {
                require(v != utf8(""), "a tag")
                return { ...state, tags: tags.set(k, v) }
              }

              // Both maps written in one call.
              action both(k: Bytes, n: Int, v: Bytes) open {
                require(n > 0 && v != utf8(""), "a count and a tag")
                return { counts: counts.set(k, counts[k] + n), tags: tags.set(k, v) }
              }

              // One map read, the other written (and the read key dropped).
              action promote(k: Bytes) open {
                const c = counts[k]
                require(c > 0, "counted first")
                return { counts: counts.set(k, 0), tags: tags.set(k, #61) }
              }

              destroy close() open {
                pay(caller, balance)
              }
            }
            """;

    static byte[] fill(int b) {
        byte[] x = new byte[28];
        Arrays.fill(x, (byte) b);
        return x;
    }

    static Bytes bs(int n, int b) {
        byte[] x = new byte[n];
        Arrays.fill(x, (byte) b);
        return Bytes.of(x);
    }

    static org.julclang.state.dsl.v2.Interpreter.Tx at(byte[] caller, long balance) {
        return FourWay.tx(caller, 0, balance, T0, T0.add(BigInteger.valueOf(120_000)));
    }

    static BigInteger n(long v) {
        return BigInteger.valueOf(v);
    }

    static Map<Bytes, Object> map(Object... kv) {
        var m = new LinkedHashMap<Bytes, Object>();
        for (int i = 0; i < kv.length; i += 2) m.put((Bytes) kv[i], kv[i + 1]);
        return m;
    }

    // ------------------------------------------------------------------ C300 (and C308's two-map contract)

    @ParameterizedTest(name = "traces={0}")
    @ValueSource(booleans = {false, true})
    void statesMadeOnlyOfBigMaps_buildOnBothPaths_andEveryLegAgrees(boolean traces) throws Exception {
        assumeTrue(AikenTestCompiler.find() != null, "the pinned Aiken compiler (required under joust.aiken.required; #262 C314)");
        Map<String, String> options = traces ? Map.of("joust.traces", "true") : Map.of();
        var files = new LinkedHashMap<String, String>();
        files.put(DIR + "MapOnly.jsc", MAP_ONLY);
        files.put(DIR + "MapPair.jsc", MAP_PAIR);

        Bytes k1 = bs(4, 0x11), k2 = bs(4, 0x22), big = bs(65, 0x33);
        var traced = new ArrayList<String>();
        // MapOnly: credit and debit over an empty and a two-key map, close over both.
        var only = GeneratedContracts.build(new JscGen.Plan("MapOnly", files, DIR + "MapOnly.jsc", null, List.of(), List.of("one BigMap"),
                Map.of("init", "init", "credit", "action", "debit", "action", "close", "destroy")), JscGen.PKG, options);
        assertNotNull(only.aikenProgram(), "the Aiken leg of MapOnly");
        FourWay legs = only.legs();
        var outcomes = new ArrayList<String>();
        AikenLeg.record(legs);
        try {
            outcomes.add(legs.check("init", null, List.of(), at(OWNER, 0), OWNER));
            for (Map<Bytes, Object> m : List.of(map(), map(k1, n(5), k2, n(1)))) {
                Rec s = rec("State", BigMapV.of(m));
                for (Bytes k : List.of(k1, k2, big)) {
                    for (long v : List.of(1L, 5L, 0L, -2L)) {
                        outcomes.add(legs.check("credit", s, List.of(k, n(v)), at(ANN, 0), ANN));
                        outcomes.add(legs.check("debit", s, List.of(k, n(v)), at(ANN, 0), ANN));
                    }
                }
                outcomes.add(legs.check("close", s, List.of(), at(BEN, 3_000_000), BEN));
            }
            traced.addAll(AikenActionlessFourWayTest.sameTraces("MapOnly", legs, AikenLeg.SEEN.get(legs)));
            claimEdits("MapOnly", legs, AikenLeg.SEEN.get(legs), traces);
        } finally {
            AikenLeg.SEEN.remove(legs);
        }
        assertTrue(outcomes.get(0).startsWith("ok:") && outcomes.stream().filter(o -> o.startsWith("ok:")).count() >= 8
                && outcomes.contains("refused"), outcomes.toString());

        // MapPair: each map alone, both at once, one read while the other is written.
        var pair = GeneratedContracts.build(new JscGen.Plan("MapPair", files, DIR + "MapPair.jsc", null, List.of(), List.of("two BigMaps"),
                Map.of("init", "init", "count", "action", "tag", "action", "both", "action", "promote", "action", "close", "destroy")),
                JscGen.PKG, options);
        assertNotNull(pair.aikenProgram(), "the Aiken leg of MapPair");
        FourWay pl = pair.legs();
        var pairOutcomes = new ArrayList<String>();
        AikenLeg.record(pl);
        List<org.julclang.core.PlutusData> julcSeen;
        try {
            pairVectors(pl, pairOutcomes);
            julcSeen = List.copyOf(AikenLeg.SEEN.get(pl));
            traced.addAll(AikenActionlessFourWayTest.sameTraces("MapPair", pl, AikenLeg.SEEN.get(pl)));
            int edits = claimEdits("MapPair", pl, AikenLeg.SEEN.get(pl), traces);
            assertTrue(edits > 0, "MapPair: semantic claim edits ran");
        } finally {
            AikenLeg.SEEN.remove(pl);
        }
        assertTrue(pairOutcomes.get(0).startsWith("ok:") && pairOutcomes.stream().filter(o -> o.startsWith("ok:")).count() >= 20
                && pairOutcomes.contains("refused"), pairOutcomes.toString());
        assertTrue(traced.contains("MapOnly [a positive credit]") && traced.contains("MapPair [counted first]"), traced.toString());
        nativePass(files, options, pl, pairOutcomes, julcSeen);

        assertEquals(List.of(), AikenLeg.MISMATCHES, "the Aiken validator disagrees with the JuLC validator");
        bothPathsAgree(files, traces, List.of("MapOnly", "MapPair"));
        for (var b : List.of(only, pair)) {
            int[] tally = AikenLeg.BY_PROGRAM.get(b.aikenProgram());
            assertNotNull(tally, "the Aiken validator of " + b.plan().name() + " ran");
            assertTrue(tally[1] > 0 && tally[2] > 0, b.plan().name() + ": accepted " + tally[1] + ", refused " + tally[2]);
            System.out.println("[aiken r1 maps, " + (traces ? "traced" : "default") + "] " + b.plan().name() + ": " + tally[0]
                    + " contexts on both validators (" + tally[1] + " accepted, " + tally[2] + " refused), every trace list equal");
        }
    }

    // ------------------------------------------------------------------ C301

    @Test
    void safesWithItsOwnedRecordNamedInput_andAPayableOwnedInit_buildsOnBothPaths() throws Exception {
        assumeTrue(AikenTestCompiler.find() != null, "the pinned Aiken compiler (required under joust.aiken.required; #262 C314)");
        String safes = Files.readString(Path.of("../examples/dsl/src/main/jsc/org/julclang/state/examples/dsl/Safes.jsc"))
                .replace("package org.julclang.state.examples.dsl", "package org.julclang.state.fuzz")
                .replaceAll("\\bSafe\\b", "Input");
        assertTrue(safes.contains("owned Input {") && safes.contains("owned init Input.openSafe(") && safes.contains(") payable {"), safes);
        var files = new LinkedHashMap<String, String>();
        files.put(DIR + "Safes.jsc", safes);
        var scripts = bothPathsAgree(files, false, List.of("Safes"));
        assertEquals(1, scripts.size());
        // The binding maps the result's Java component to the declared record, once (no Input__ Java record).
        var built = AikenToolchain.buildGeneratedForTests(files, Map.of());
        assertTrue(built.ok(), built.result().diagnostics().toString());
    }

    // ------------------------------------------------------------------ V1000

    static final List<String> STDLIB_NAMES = List.of("Certificate", "Publishing", "Voting", "Proposing", "Withdrawing");

    static String named(String name, boolean variant, boolean purposes) {
        String decl = variant ? "enum Mode { " + name + ", Other }" : "type " + name + " = { a: Int }";
        String type = variant ? "Mode" : name;
        return "jsc 1\npackage org.julclang.state.fuzz\n\n" + decl + "\n\ncontract Named {\n"
                + (purposes ? "  params { gov: Credential }\n" : "")
                + "  state { owner: Key, x: " + type + ", n: Int }\n\n"
                + "  init(x: " + type + ") {\n    return { owner: caller, x, n: 0 }\n  }\n\n"
                + "  action bump(by: Int, y: " + type + ") only owner {\n    require(by > 0, \"a positive step\")\n"
                + "    return { ...state, x: y, n: n + by }\n  }\n\n"
                + "  destroy close() only owner {\n    pay(owner, balance)\n  }\n"
                + (purposes ? "\n  certify any(cert: TxCert) authorized params.gov = true\n\n"
                        + "  vote judge(voter: Voter, action: GovernanceActionId, choice: Vote) authorized params.gov = true\n\n"
                        + "  propose rail(p: ProposalProcedure) = p.deposit > 0\n\n"
                        + "  withdraw take(amount: Int) authorized params.gov {\n    require(amount >= 0, \"a withdrawal\")\n  }\n" : "")
                + "}\n";
    }

    @Test
    void typesAndVariantsNamedLikeTheValidatorsStdlibImports_buildOnBothBackends() throws Exception {
        AikenCompiler compiler = AikenTestCompiler.find();
        assumeTrue(compiler != null, "the pinned Aiken compiler (required under joust.aiken.required)");
        var failures = new ArrayList<String>();
        int builds = 0;
        for (String name : STDLIB_NAMES) {
            for (boolean variant : List.of(false, true)) {
                for (boolean purposes : List.of(false, true)) {
                    String label = name + (variant ? " (variant)" : " (type)") + (purposes ? " with purpose handlers" : "");
                    var files = Map.of(DIR + "Named.jsc", named(name, variant, purposes));
                    var julc = Toolchain.build(files, Map.of());
                    if (!julc.ok()) failures.add(label + ": JuLC " + julc.diagnostics());
                    var built = AikenToolchain.buildGeneratedForTests(files, Map.of());
                    if (!built.ok()) {
                        failures.add(label + ": Aiken phase one " + built.result().diagnostics());
                        continue;
                    }
                    var attached = AikenToolchain.compileAndAttach(built, compiler, Files.createTempDirectory("joust-v1000-"));
                    if (!attached.result().ok()) failures.add(label + ": Aiken " + attached.result().diagnostics());
                    else builds++;
                }
            }
        }
        assertEquals(List.of(), failures);
        assertEquals(20, builds);
    }

    @ParameterizedTest(name = "traces={0}")
    @ValueSource(booleans = {false, true})
    void aTypeNamedVoting_everyLegAgrees(boolean traces) throws Exception {
        assumeTrue(AikenTestCompiler.find() != null, "the pinned Aiken compiler (required under joust.aiken.required; #262 C314)");
        Map<String, String> options = traces ? Map.of("joust.traces", "true") : Map.of();
        var files = new LinkedHashMap<String, String>();
        files.put(DIR + "Named.jsc", named("Voting", false, false));
        var built = GeneratedContracts.build(new JscGen.Plan("Named", files, DIR + "Named.jsc", null, List.of(), List.of("a type named Voting"),
                Map.of("init", "init", "bump", "action", "close", "destroy")), JscGen.PKG, options);
        assertNotNull(built.aikenProgram(), "the Aiken leg");
        FourWay legs = built.legs();
        var outcomes = new ArrayList<String>();
        AikenLeg.record(legs);
        try {
            outcomes.add(legs.check("init", null, List.of(rec("Voting", n(3))), at(OWNER, 0), OWNER));
            Rec s = rec("State", Bytes.of(OWNER), rec("Voting", n(3)), n(1));
            for (long by : List.of(1L, 0L, -1L)) {
                outcomes.add(legs.check("bump", s, List.of(n(by), rec("Voting", n(by))), at(OWNER, 0), OWNER));
                outcomes.add(legs.check("bump", s, List.of(n(by), rec("Voting", n(by))), at(EVE, 0), EVE));
            }
            outcomes.add(legs.check("close", s, List.of(), at(OWNER, 2_000_000), OWNER));
            outcomes.add(legs.check("close", s, List.of(), at(EVE, 2_000_000), EVE));
            AikenActionlessFourWayTest.sameTraces("Named", legs, AikenLeg.SEEN.get(legs));
        } finally {
            AikenLeg.SEEN.remove(legs);
        }
        assertTrue(outcomes.get(0).startsWith("ok:") && outcomes.get(1).startsWith("ok:") && outcomes.contains("refused"), outcomes.toString());
        assertEquals(List.of(), AikenLeg.MISMATCHES, "the Aiken validator disagrees with the JuLC validator");
        bothPathsAgree(files, traces, List.of("Named"));
    }

    static final Bytes K1 = bs(4, 0x11), K2 = bs(4, 0x22), BIG = bs(65, 0x33);

    /** MapPair's vectors: each map alone, both at once, one read while the other is written, over three pairs of maps. */
    static void pairVectors(FourWay pl, List<String> outcomes) throws Exception {
        outcomes.add(pl.check("init", null, List.of(), at(OWNER, 0), OWNER));
        Bytes tag = Bytes.of(new byte[]{0x62}), none = Bytes.of(new byte[0]);
        for (var ms : List.of(List.of(map(), map()), List.of(map(K1, n(3)), map(K2, tag)), List.of(map(K1, n(3), K2, n(9)), map(K1, tag)))) {
            Rec s = rec("State", BigMapV.of(ms.get(0)), BigMapV.of(ms.get(1)));
            for (Bytes k : List.of(K1, K2, BIG)) {
                for (long v : List.of(2L, 0L)) outcomes.add(pl.check("count", s, List.of(k, n(v)), at(ANN, 0), ANN));
                for (Bytes t : List.of(tag, none)) outcomes.add(pl.check("tag", s, List.of(k, t), at(ANN, 0), ANN));
                for (long v : List.of(1L, 0L)) {
                    for (Bytes t : List.of(tag, none)) outcomes.add(pl.check("both", s, List.of(k, n(v), t), at(ANN, 0), ANN));
                }
                outcomes.add(pl.check("promote", s, List.of(k), at(ANN, 0), ANN));
            }
            outcomes.add(pl.check("close", s, List.of(), at(BEN, 3_000_000), BEN));
        }
    }

    /**
     * C308's native pass over the two-map contract: the same vectors on a harness built on the Aiken script itself
     * ({@link FourWay#SCRIPT_OVERRIDE}: the transactions and the map verifier's claims built for the Aiken policy, nothing
     * renamed), each four-way check holding the Aiken verdict to the JVM's and the interpreters'; then paired with the JuLC
     * run by position: the same outcomes, the same number of evaluations, equal verdicts and whole trace lists.
     */
    static void nativePass(Map<String, String> files, Map<String, String> options, FourWay julc, List<String> julcOutcomes,
                           List<org.julclang.core.PlutusData> julcSeen) throws Exception {
        var built = AikenToolchain.buildGeneratedForTests(files, options);
        assertTrue(built.ok(), built.result().diagnostics().toString());
        var dir = Files.createTempDirectory(Files.createDirectories(GeneratedContracts.OUT.resolve("aiken")), "native-MapPair");
        var attached = AikenToolchain.compileAndAttach(built, AikenTestCompiler.find(), dir);
        assertTrue(attached.result().ok(), attached.result().diagnostics().toString());
        String cborHex = attached.result().contracts().stream().filter(c -> c.name().equals("MapPair")).findFirst().orElseThrow().scriptCborHex();
        FourWay.SCRIPT_OVERRIDE.set(cborHex);
        FourWay nat;
        try {
            nat = new FourWay(julc.pkg, julc.loader, julc.name, MAP_PAIR, DIR + "MapPair.jsc", org.julclang.state.dsl.v2.JscModules.of(files),
                    org.julclang.state.dsl.v2.JavaLibraries.NONE, julc.transitions, julc.params);
        } finally {
            FourWay.SCRIPT_OVERRIDE.remove();
        }
        assertFalse(Arrays.equals(julc.harness.policy(), nat.harness.policy()), "the native harness is the Aiken build's");
        var results = new ArrayList<org.julclang.vm.EvalResult>();
        var contexts = new ArrayList<org.julclang.core.PlutusData>();
        nat.harness.observer((key, context, result) -> {
            contexts.add(org.julclang.state.testkit.ScriptContexts.ledgerOrdered(context));
            results.add(result);
        });
        var outcomes = new ArrayList<String>();
        pairVectors(nat, outcomes);
        assertEquals(julcOutcomes, outcomes, "the native run's outcomes are the JuLC run's");
        assertEquals(julcSeen.size(), results.size(), "the same evaluations");
        var problems = new ArrayList<String>();
        int refused = 0;
        for (int i = 0; i < results.size(); i++) {
            var j = org.julclang.testkit.ValidatorTest.evaluate(julc.harness.program(), julcSeen.get(i));
            var a = results.get(i);
            if (!a.isSuccess()) refused++;
            if (j.isSuccess() != a.isSuccess() || !j.traces().equals(a.traces())) {
                problems.add("evaluation " + i + ": JuLC " + j.isSuccess() + " " + j.traces() + ", Aiken (native) " + a.isSuccess() + " " + a.traces());
            }
        }
        assertEquals(List.of(), problems, "the native pass, paired with the JuLC run");
        System.out.println("[aiken r1 native] MapPair: " + results.size() + " evaluations of the Aiken script on its own transactions ("
                + refused + " refused), paired with the JuLC run: equal verdicts and whole trace lists");
    }

    /**
     * C308 and V1001: every semantic MapClaims edit ({@link AikenMapClaimEdits}: a claim missing, duplicated, reordered, for
     * another policy, owner or field; two claims' owners, fields or roots swapped; reads and writes that do not net) of
     * every context both validators accept, compared by verdict and whole trace list. A two-claim context must have the
     * swapped and the missing-second-claim edits, each refused by both. Returns the number of edits.
     */
    static int claimEdits(String name, FourWay legs, List<org.julclang.core.PlutusData> seen, boolean traces) {
        var problems = new ArrayList<String>();
        int edits = 0, refused = 0, twoClaims = 0;
        var acceptedKinds = new java.util.TreeMap<String, Integer>();
        int controls = 0;
        for (var c : List.copyOf(seen)) {
            var r = AikenLeg.both(legs, c);
            if (!r[0].isSuccess() || !r[1].isSuccess()) continue;
            // #262 C318: the unchanged control. Translated with the claims renamed, the accepted context is accepted by the
            // Aiken validator (r[1]); translated by the ledger positions only, a call that reads or writes a map is refused
            // (its claim is not found under the Aiken policy), so an edit judged on that translation would be refused for
            // that reason and mask the edit's own verdict. The raw and ill-typed paths now check this control first.
            if (touches(c, 0)) {
                controls++;
                assertFalse(AikenLeg.aikenWithoutClaimRenaming(legs, c).isSuccess(),
                        name + ": a map call translated without its claims renamed is refused (the control the raw paths check)");
            }
            for (var v : AikenMapClaimEdits.variants(c)) {
                var e = AikenLeg.both(legs, v.edit().apply(c, k -> k));
                edits++;
                if (!e[0].isSuccess()) refused++;
                else acceptedKinds.merge(v.name().replaceAll("\\d+", "N"), 1, Integer::sum);
                if (e[0].isSuccess() != e[1].isSuccess() || !e[0].traces().equals(e[1].traces())) {
                    problems.add(name + " [" + v.name() + "]: JuLC " + e[0].isSuccess() + " " + e[0].traces() + ", Aiken " + e[1].isSuccess()
                            + " " + e[1].traces());
                }
                // A claim is found by (policy, owner, field), never by position: two claims swapped are the same claims.
                // A second claim missing is refused whenever the call reads or writes that map (else nothing asks for it).
                if (v.name().endsWith(": claims 0 and 1 swapped")) {
                    twoClaims++;
                    if (!e[0].isSuccess()) problems.add(name + " [" + v.name() + "]: refused (claims are found by key)");
                } else if (v.name().endsWith(": claim 1 missing") && touches(c, 1)) {
                    twoClaims++;
                    if (e[0].isSuccess()) problems.add(name + " [" + v.name() + "]: accepted (the call reads or writes that map)");
                }
            }
        }
        assertEquals(List.of(), problems, name + ": semantic claim edits, verdicts and traces");
        acceptedKinds.forEach((k, n) -> System.out.println("[aiken r1 claims] " + name + " accepted by both: " + n + " x " + k));
        if (name.equals("MapPair")) assertTrue(twoClaims > 0, "MapPair: a two-claim context was edited");
        assertTrue(controls > 0, name + ": an accepted map call checked against its unrenamed translation");
        System.out.println("[aiken r1 claims, " + (traces ? "traced" : "default") + "] " + name + ": " + edits + " semantic MapClaims edits ("
                + refused + " refused by both, " + twoClaims + " two-claim swaps or missing second claims), every verdict and trace list equal");
        return edits;
    }

    /** Whether claim {@code i} of the context's MapClaims has a read or a write. */
    static boolean touches(org.julclang.core.PlutusData c, int i) {
        var info = (org.julclang.core.PlutusData.ConstrData) ((org.julclang.core.PlutusData.ConstrData) c).fields().get(0);
        for (var p : ((org.julclang.core.PlutusData.MapData) info.fields().get(9)).entries()) {
            if (!AikenMapClaimEdits.isMapClaims(p.value())) continue;
            var claims = ((org.julclang.core.PlutusData.ListData) AikenMapClaimEdits.field(p.value(), 0)).items();
            if (claims.size() <= i) return false;
            return !((org.julclang.core.PlutusData.ListData) AikenMapClaimEdits.field(claims.get(i), 4)).items().isEmpty()
                    || !((org.julclang.core.PlutusData.ListData) AikenMapClaimEdits.field(claims.get(i), 5)).items().isEmpty();
        }
        return false;
    }

    // ------------------------------------------------------------------ C315

    /**
     * #262 C315: a .jsc library's type named like a generated constructor ({@code CallBuy}) and its enum's variant of the
     * same shape ({@code CallSell}) own their names in every importer: {@code CallBuy__}, {@code CallSell__}, whether the
     * importer has the matching action (Buyer: {@code buy}, {@code sell}) or not (Purchaser: {@code purchase}). Both build
     * paths: the processor's javac walk of the binding (AikenContracts.Walk) and the toolchain's, each verifying the
     * structure against the dsl's binding (before, the walk named them by the importer's constructors and refused
     * Purchaser). Default and traced.
     */
    @ParameterizedTest(name = "traces={0}")
    @ValueSource(booleans = {false, true})
    void aLibrarysTypeAndEnumVariantNamedLikeACallCtor_buildInEveryImporter_onBothPaths(boolean traces) throws Exception {
        assumeTrue(AikenTestCompiler.find() != null, "the pinned Aiken compiler (required under joust.aiken.required)");
        String lib = """
                jsc 1
                library PKG

                type CallBuy = { n: Int, tag: Option<Int> }
                enum Kind { CallSell, Hold { n: Int } }

                fn bump(c: CallBuy): CallBuy = CallBuy { n: c.n + 1, tag: c.tag }
                fn weight(k: Kind): Int = match k { CallSell => 1, Hold { n } => n }
                """.replace("PKG", JscGen.PKG);
        java.util.function.BiFunction<String, String, String> importer = (name, actions) -> """
                jsc 1
                package PKG
                import { CallBuy, Kind, bump, weight } from "./shoplib.jsc"
                contract NAME {
                  state { owner: Key, last: CallBuy, kind: Kind }
                  init() { return { owner: caller, last: CallBuy { n: 0, tag: None }, kind: CallSell } }
                """.replace("PKG", JscGen.PKG).replace("NAME", name) + actions + """
                  destroy close() only owner { pay(owner, balance) }
                }
                """;
        String set = "  action METHOD(c: CallBuy, k: Kind) only owner {\n    require(weight(k) >= 0, \"weight\")\n"
                + "    return { ...state, last: bump(c), kind: k }\n  }\n";
        var files = new LinkedHashMap<String, String>();
        files.put(DIR + "shoplib.jsc", lib);
        files.put(DIR + "Buyer.jsc", importer.apply("Buyer", set.replace("METHOD", "buy") + set.replace("METHOD", "sell")));
        files.put(DIR + "Purchaser.jsc", importer.apply("Purchaser", set.replace("METHOD", "purchase")));
        var scripts = bothPathsAgree(files, traces, List.of("Buyer", "Purchaser"));
        assertEquals(2, scripts.size());
        var built = AikenToolchain.buildGeneratedForTests(files, traces ? Map.of("joust.traces", "true") : Map.of());
        assertTrue(built.ok(), built.result().diagnostics().toString());
    }

    // ------------------------------------------------------------------ both build paths

    /**
     * The Aiken scripts of {@code contracts} built by the processor path (Gradle's, in process: {@code jsc --onchain aiken
     * --aiken-out}, then javac with the JOUST and JuLC processors and the Aiken options) and by the toolchain's two phases:
     * every hand-off file equal. Returns the processor path's hand-off files by resource path.
     */
    static Map<String, String> bothPathsAgree(Map<String, String> files, boolean traces, List<String> contracts) throws Exception {
        AikenCompiler compiler = AikenTestCompiler.find();
        assumeTrue(compiler != null, "the pinned Aiken compiler (required under joust.aiken.required)");
        Path work = Files.createTempDirectory("joust-r1-paths-");
        Path src = work.resolve("src"), java = work.resolve("java"), emitted = work.resolve("emitted"), aikenWork = work.resolve("aiken-work"),
                classes = work.resolve("classes");
        for (var e : files.entrySet()) {
            Path f = src.resolve(e.getKey());
            Files.createDirectories(f.getParent());
            Files.writeString(f, e.getValue());
        }
        Files.createDirectories(aikenWork);
        Files.createDirectories(classes);
        // The ABI manifests a build checks (JSC0003), accepted as a developer would before committing them.
        assertEquals(0, JscMain.run(new String[]{src.toString(), work.resolve("abi").toString(), "--accept-abi"}), "jsc --accept-abi");
        assertEquals(0, JscMain.run(new String[]{src.toString(), java.toString(), "--onchain", "aiken", "--aiken-out", emitted.toString()}),
                "jsc --onchain aiken");
        var units = new ArrayList<JavaFileObject>();
        try (Stream<Path> s = Files.walk(java)) {
            for (Path p : s.filter(p -> p.toString().endsWith(".java")).sorted().toList()) {
                String text = Files.readString(p);
                units.add(new SimpleJavaFileObject(URI.create("string:///" + java.relativize(p)), JavaFileObject.Kind.SOURCE) {
                    @Override
                    public CharSequence getCharContent(boolean ignore) {
                        return text;
                    }
                });
            }
        }
        var args = new ArrayList<>(List.of("-d", classes.toString(), "-s", classes.toString(), "-implicit:class", "-parameters",
                "-classpath", System.getProperty("java.class.path"), "-Ajoust.onchain=aiken", "-Ajoust.aiken.emitted=" + emitted,
                "-Ajoust.aiken.compiler=" + compiler.binary(), "-Ajoust.aiken.work=" + aikenWork, "-Ajulc.blueprint=false"));
        if (traces) args.add("-Ajoust.traces=true");
        var diags = new DiagnosticCollector<JavaFileObject>();
        var task = ToolProvider.getSystemJavaCompiler().getTask(null, null, diags, args, null, units);
        task.setProcessors(List.of(new JoustProcessor(), new org.julclang.processor.JulcAnnotationProcessor()));
        boolean compiled = task.call();
        var errors = diags.getDiagnostics().stream().filter(d -> d.getKind() == Diagnostic.Kind.ERROR).map(d -> d.getMessage(null))
                .collect(Collectors.toList());
        assertTrue(compiled && errors.isEmpty(), "the processor path: " + String.join("\n", errors));

        AikenToolchain.Built built = AikenToolchain.buildGeneratedForTests(files, traces ? Map.of("joust.traces", "true") : Map.of());
        assertTrue(built.ok(), built.result().diagnostics().toString());
        AikenToolchain.Attached attached = AikenToolchain.compileAndAttach(built, compiler, work.resolve("toolchain-aiken"));
        assertTrue(attached.result().ok(), "the toolchain path: " + attached.result().diagnostics());
        var processor = new TreeMap<String, String>();
        for (String c : contracts) {
            String rel = "META-INF/plutus/" + DIR + c + "Validator.plutus.json";
            assertTrue(Files.exists(classes.resolve(rel)), "the processor path wrote " + rel);
            String text = Files.readString(classes.resolve(rel));
            assertEquals(text, attached.resources().get(rel), c + ": the two paths' hand-off files");
            processor.put(rel, text);
        }
        return processor;
    }
}
