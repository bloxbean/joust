package org.julclang.state.processor;

import org.julclang.state.dsl.JscMain;
import org.julclang.state.processor.gen.AikenBindingReader;
import org.julclang.state.processor.gen.AikenValidatorGenerator;
import org.julclang.state.processor.gen.ValidatorGenerator;
import org.julclang.state.processor.ir.ContractIR;
import org.junit.jupiter.api.Test;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeSet;
import java.util.regex.Pattern;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * ADR-0026 M2 end to end: the real {@code .jsc} contracts of examples/dsl the Aiken backend builds (M1's, M2's and the
 * early M3 ones), through {@code JscMain --onchain aiken} and then the processor with the Aiken compiler: every contract's
 * Aiken validator builds, and passes the wire check and I3.
 */
class AikenDslCorpusTest {

    static final Path EXAMPLES = Path.of("../examples/dsl/src/main/jsc/org/julclang/state/examples/dsl");
    static final Path GOLDEN = Path.of("../julc-state-dsl/src/test/resources/aiken/golden");
    static final List<String> CORPUS = List.of("Counter2", "Pledges", "Vectors", "Vault", "Escrow", "Oracle", "Guards", "Branches",
            "Crowdfund", "StdBytes", "Coins", "Wards", "Dex", "Pot", "Council", "Ratio", "Stash", "StashReader", "Tips", "Tipper",
            "Stall", "Kiosk", "Inbox", "Treasury");

    @Test
    void theCorpus_buildsWithAiken() throws Exception {
        Path aiken = AikenTestSupport.aiken();
        Path dir = AikenTestSupport.tempDir("joust-aiken-corpus-");
        Path src = dir.resolve("src/org/julclang/state/examples/dsl");
        Files.createDirectories(src);
        // Each contract with its committed ABI manifest.
        for (String c : CORPUS) {
            Files.copy(EXAMPLES.resolve(c + ".jsc"), src.resolve(c + ".jsc"));
            if (Files.exists(EXAMPLES.resolve(c + ".abi.json"))) Files.copy(EXAMPLES.resolve(c + ".abi.json"), src.resolve(c + ".abi.json"));
        }
        Path java = dir.resolve("java"), emitted = dir.resolve("aiken"), work = dir.resolve("work");
        Files.createDirectories(work);
        int rc = JscMain.run(new String[]{dir.resolve("src").toString(), java.toString(), "--onchain", "aiken", "--aiken-out", emitted.toString()});
        assertEquals(0, rc, "jsc --onchain aiken");
        var sources = new ArrayList<javax.tools.JavaFileObject>();
        try (Stream<Path> s = Files.walk(java)) {
            for (Path p : s.filter(p -> p.toString().endsWith(".java")).toList()) {
                sources.add(AikenTestSupport.source(java.relativize(p).toString(), Files.readString(p)));
            }
        }
        var r = AikenTestSupport.compile(sources, List.of("-Ajoust.onchain=aiken", "-Ajoust.aiken.emitted=" + emitted,
                "-Ajoust.aiken.compiler=" + aiken, "-Ajoust.aiken.work=" + work));
        assertTrue(r.success(), String.join("\n", r.errors()));
        // Every contract got its Aiken validator, and the generator's checks are the recorded ones (I3), per arm.
        var irs = AikenTestSupport.irs(sources);
        for (String c : CORPUS) {
            assertTrue(Files.exists(r.out().resolve("META-INF/plutus/" + c + "Validator.plutus.json")), c);
            ContractIR ir = irs.get(c);
            String fqcn = "org.julclang.state.examples.dsl." + c;
            var binding = AikenBindingReader.parse(Files.readAllBytes(emitted.resolve(AikenBindingReader.path(fqcn))));
            var gen = AikenValidatorGenerator.generate(ir, binding, false);
            var recorded = ValidatorGenerator.checks(ir);
            assertEquals(recorded.keySet(), gen.emitted().keySet(), c);
            for (var e : recorded.entrySet()) {
                assertEquals(new TreeSet<>(e.getValue()), new TreeSet<>(gen.emitted().get(e.getKey())), c + " " + e.getKey());
            }
            statesAreBoundTypedFirst(c, binding, gen.source());
            spendPreambleIsJulcsBoundary(c, gen.source());
            ownValueBeforeFunds(c, gen.source());
        }
        // Fable V23 on #238: this is the default (deployable) build. StateContractHandle.scriptFor refuses an *applied*
        // script over 15,000 bytes; what is measured here is the script before its params are applied (Codex, r10). A
        // contract without params is deployed as measured, so it must fit the bound itself. One with params is held to
        // PARAMS_ROOM less, the room its params take when applied (a constant of their data: an Instance is about 70
        // bytes, a key 30, an Int up to 9), so a deployment with params of ordinary size fits; a deployment with very
        // large params (hundreds of keys) is checked by scriptFor itself. A traced build is not held to either bound.
        var over = new ArrayList<String>();
        for (var e : AikenCorpusSizeReport.aikenSizes(r).entrySet()) {
            boolean params = irs.get(e.getKey()).paramsType() != null;
            int bound = MAX_SCRIPT_BYTES - (params ? PARAMS_ROOM : 0);
            if (e.getValue() > bound) over.add(e.getKey() + " " + e.getValue() + " (bound " + bound + ")");
        }
        assertTrue(over.isEmpty(), "default builds over their bound: " + over);
    }

    /** StateContractHandle.scriptFor refuses a larger applied script (ADR-0009 r2). */
    static final int MAX_SCRIPT_BYTES = 15_000;

    /** The room left for a parameterised contract's params, applied (see theCorpus_buildsWithAiken). */
    static final int PARAMS_ROOM = 1_000;

    /**
     * #243 C8/R7: every contract of examples/dsl the Aiken backend lowers (the purpose contracts included), through
     * {@code JscMain --onchain aiken} and the processor: each binding passes the reader's structure check against the one
     * library-type table, and each composed validator builds with I3 per arm.
     */
    @Test
    void everyExample_buildsWithAiken() throws Exception {
        Path aiken = AikenTestSupport.aiken();
        Path dir = AikenTestSupport.tempDir("joust-aiken-all-");
        Path src = dir.resolve("src/org/julclang/state/examples/dsl");
        Files.createDirectories(src);
        // The contracts the Aiken backend lowers: the dsl's golden set (one directory per contract); the others are refused
        // (Guarded's java: import, StdMath's expMod). M4: fees.jsc, the library Shop imports, beside them.
        var all = new ArrayList<String>();
        try (Stream<Path> s = Files.list(GOLDEN)) {
            s.filter(Files::isDirectory).map(p -> p.getFileName().toString()).sorted().forEach(all::add);
        }
        assertTrue(all.size() >= 65, "golden contracts: " + all.size());
        Files.copy(EXAMPLES.resolve("fees.jsc"), src.resolve("fees.jsc"));
        for (String c : all) {
            Files.copy(EXAMPLES.resolve(c + ".jsc"), src.resolve(c + ".jsc"));
            if (Files.exists(EXAMPLES.resolve(c + ".abi.json"))) Files.copy(EXAMPLES.resolve(c + ".abi.json"), src.resolve(c + ".abi.json"));
        }
        Path java = dir.resolve("java"), emitted = dir.resolve("aiken"), work = dir.resolve("work");
        Files.createDirectories(work);
        int rc = JscMain.run(new String[]{dir.resolve("src").toString(), java.toString(), "--onchain", "aiken", "--aiken-out", emitted.toString()});
        assertEquals(0, rc, "jsc --onchain aiken");
        var sources = new ArrayList<javax.tools.JavaFileObject>();
        try (Stream<Path> s = Files.walk(java)) {
            for (Path p : s.filter(p -> p.toString().endsWith(".java")).toList()) {
                sources.add(AikenTestSupport.source(java.relativize(p).toString(), Files.readString(p)));
            }
        }
        // -Ajulc.blueprint=false: contracts with vote and propose handlers (the CIP-57 vocabulary gap, ADR-0010).
        var r = AikenTestSupport.compile(sources, List.of("-Ajoust.onchain=aiken", "-Ajoust.aiken.emitted=" + emitted,
                "-Ajoust.aiken.compiler=" + aiken, "-Ajoust.aiken.work=" + work, "-Ajulc.blueprint=false"));
        assertTrue(r.success(), String.join("\n", r.errors()));
        var irs = AikenTestSupport.irs(sources);
        var bindings = new ArrayList<Path>();
        try (Stream<Path> s = Files.walk(emitted)) {
            s.filter(p -> p.toString().endsWith(".aiken.json")).sorted().forEach(bindings::add);
        }
        int purposes = 0, ctorSets = 0;
        var corpus = new java.util.LinkedHashMap<String, String>();
        try (Stream<Path> s = Files.list(src)) {
            for (Path p : s.filter(p -> p.toString().endsWith(".jsc")).toList()) {
                corpus.put("org/julclang/state/examples/dsl/" + p.getFileName(), Files.readString(p));
            }
        }
        var untyped = new ArrayList<String>();
        int[] reads = {0};
        boolean sanity = false, priorSanity = false, arrivingSanity = false;
        int renameSanity = 0, flippedSanity = 0, crossSanity = 0, swapSanity = 0;
        for (Path f : bindings) {
            var binding = AikenBindingReader.parse(Files.readAllBytes(f));
            String c = binding.contract().substring(binding.contract().lastIndexOf('.') + 1);
            ContractIR ir = irs.get(c);
            assertTrue(ir != null, c);
            assertTrue(Files.exists(r.out().resolve("META-INF/plutus/" + c + "Validator.plutus.json")), c);
            if (!ir.purposes().isEmpty()) purposes++;
            var gen = AikenValidatorGenerator.generate(ir, binding, false);
            // r28: the dsl renames a declared type named like a redeemer constructor by the processor's own set.
            assertEquals(AikenBindingReader.generatedCtors(ir), org.julclang.state.dsl.v2.JscV2.aikenRedeemerCtors(corpus,
                    "org/julclang/state/examples/dsl/" + c + ".jsc"), c);
            ctorSets++;
            var recorded = ValidatorGenerator.checks(ir);
            assertEquals(recorded.keySet(), gen.emitted().keySet(), c);
            for (var e : recorded.entrySet()) {
                assertEquals(new TreeSet<>(e.getValue()), new TreeSet<>(gen.emitted().get(e.getKey())), c + " " + e.getKey());
            }
            // m2b's structural gates (#238 r7) on every M3 arm: typed state reads, JuLC's spend boundary, tag-only reads.
            statesAreBoundTypedFirst(c, binding, gen.source());
            spendPreambleIsJulcsBoundary(c, gen.source());
            // R6 (#243 r2): every state, purpose argument and intent a transition receives was read with a typed expect.
            for (String problem : AikenTypedReads.check(gen.source(), binding, reads, ir.stakeSelf())) untyped.add(c + ": " + problem);
            // The check bites: the same source with its first typed state read made an unchecked binding is refused.
            for (String typed : List.of("expect current: State = ", "expect held: Holding = ", "expect shared: State = ")) {
                if (gen.source().contains(typed)) {
                    String weakened = gen.source().replaceFirst(Pattern.quote(typed),
                            typed.replace("expect", "let").replaceAll(": \\w+ = ", ": Data = "));
                    assertTrue(!AikenTypedReads.check(weakened, binding, new int[1]).isEmpty(), c + ": the check misses a weakened " + typed);
                    sanity = true;
                }
            }
            // Review r3 C22's negative mutations: a prior state read from other data, and a transition call renamed.
            if (gen.source().contains("expect prior__: ")) {
                String other = gen.source().replaceFirst("= prior_data__\n", "= own.output.datum\n");
                assertTrue(!other.equals(gen.source()) && !AikenTypedReads.check(other, binding, new int[1]).isEmpty(),
                        c + ": the check misses a prior state read from other data");
                priorSanity = true;
                // Review r4 C44: the prior output looked up among the reference inputs, and the prior read as another type.
                String refs = gen.source().replace("purposes.spent_output(self.inputs, seed)", "purposes.spent_output(self.reference_inputs, seed)");
                assertTrue(!refs.equals(gen.source()) && !AikenTypedReads.check(refs, binding, new int[1]).isEmpty(),
                        c + ": the check misses a prior output looked up among the reference inputs");
                String retyped = gen.source().replaceFirst("expect prior__: [\\w.]+ = ", "expect prior__: Data = ");
                assertTrue(!retyped.equals(gen.source()) && !AikenTypedReads.check(retyped, binding, new int[1]).isEmpty(),
                        c + ": the check misses a prior read as another type");
            }
            if (gen.source().contains("expect arriving__: ")) {
                // Review r4 C44: the arriving object named by another identifier, and read as another type.
                String other = gen.source().replaceFirst("objects\\.arriving_value\\(self, policy, r__\\w+,", "objects.arriving_value(self, policy, id,");
                assertTrue(!other.equals(gen.source()) && !AikenTypedReads.check(other, binding, new int[1]).isEmpty(),
                        c + ": the check misses an arriving object of another identifier");
                String retyped = gen.source().replaceFirst("expect arriving__: [\\w.]+ = ", "expect arriving__: Data = ");
                assertTrue(!retyped.equals(gen.source()) && !AikenTypedReads.check(retyped, binding, new int[1]).isEmpty(),
                        c + ": the check misses an arriving object read as another type");
                arrivingSanity = true;
                // Review r5 C49: the address-selection Boolean flipped, and the arriving object taken from another arm's
                // redeemer field (in both arrives_here and arriving_value of its own arm, so only the arm's scope tells).
                String flipped = gen.source().replaceFirst("(objects\\.arriving_value\\(self, policy, r__\\w+, )(True|False)\\)",
                        "$1" + (ir.stakeSelf() ? "False" : "True") + ")");
                assertTrue(!flipped.equals(gen.source()) && !AikenTypedReads.check(flipped, binding, new int[1], ir.stakeSelf()).isEmpty(),
                        c + ": the check misses an arriving read at the other state address");
                flippedSanity++;
                String crossed = crossArm(gen.source());
                if (crossed != null) {
                    assertTrue(AikenTypedReads.check(gen.source(), binding, new int[1], ir.stakeSelf()).isEmpty(), c);
                    assertTrue(!AikenTypedReads.check(crossed, binding, new int[1], ir.stakeSelf()).isEmpty(),
                            c + ": the check misses an arriving object taken from another arm's redeemer field");
                    crossSanity++;
                }
                // #244 r6 C71: the arriving object's field binding swapped with another field's in the same arm head
                // (id: r__other, other: r__id): every helper still reads r__id, now bound from the other field.
                // The corpus's admitting actions take one argument: a second field (other: r__other) is added first; the
                // head with it unswapped passes, so only the swap is refused.
                String[] pair = swapFields(gen.source());
                if (pair != null) {
                    assertEquals(List.of(), AikenTypedReads.check(pair[0], binding, new int[1], ir.stakeSelf()),
                            c + ": a second field in the arm head, unswapped");
                    assertTrue(!AikenTypedReads.check(pair[1], binding, new int[1], ir.stakeSelf()).isEmpty(),
                            c + ": the check misses an arriving object bound from another field of its own arm");
                    swapSanity++;
                }
            }
            var call = AikenTypedReads.CALL.matcher(gen.source());
            if (call.find()) {
                String renamed = gen.source().substring(0, call.start(1)) + call.group(1) + "_renamed" + gen.source().substring(call.end(1));
                assertTrue(!AikenTypedReads.check(renamed, binding, new int[1]).isEmpty(), c + ": the check misses a renamed call");
                renameSanity++;
            }
        }
        assertEquals(List.of(), untyped);
        assertTrue(sanity && reads[0] > 100, "typed reads checked: " + reads[0]);
        assertTrue(priorSanity && arrivingSanity && renameSanity > 40, "negative mutations: prior " + priorSanity + ", arriving "
                + arrivingSanity + ", renamed calls " + renameSanity);
        assertTrue(flippedSanity > 0 && crossSanity > 0, "r5 C49 negative mutations: flipped stakeSelf " + flippedSanity + ", cross-arm "
                + crossSanity);
        System.out.println("[C49] negative mutations: flipped stakeSelf " + flippedSanity + ", cross-arm arriving object " + crossSanity);
        assertTrue(swapSanity > 0, "r6 C71 negative mutations: swapped field bindings " + swapSanity);
        System.out.println("[C71] negative mutations: the arriving object's field binding swapped " + swapSanity);
        System.out.println("[aiken] typed reads: " + reads[0] + " transition arguments, each bound by its typed read");
        System.out.println("[aiken] every example: " + bindings.size() + " bindings, " + purposes + " with purpose handlers");
        assertEquals(all.size(), bindings.size(), "a binding per contract");
        assertTrue(purposes >= 11, purposes + " with purposes");
        assertEquals(bindings.size(), ctorSets, "every contract's redeemer constructor names compared");
        // Review r3 C23: the size bound of theCorpus_buildsWithAiken on every contract of this (default) build, each loaded
        // through its spec and scriptFor with the pin; a contract without a measurement fails.
        var sizes = AikenCorpusSizeReport.aikenSizes(r, all);
        assertEquals(new TreeSet<>(all), new TreeSet<>(sizes.keySet()), "a size per contract");
        var over = new ArrayList<String>();
        int largest = 0;
        for (String c : all) {
            boolean params = irs.get(c).paramsType() != null;
            int bound = MAX_SCRIPT_BYTES - (params ? PARAMS_ROOM : 0);
            Integer size = sizes.get(c);
            assertTrue(size != null && size > 0, c + ": no measurement");
            largest = Math.max(largest, size);
            if (size > bound) over.add(c + " " + size + " (bound " + bound + ")");
        }
        System.out.println("[aiken] every example: sizes " + sizes + "; largest " + largest);
        assertTrue(over.isEmpty(), "default builds over their bound: " + over);
    }

    /**
     * Review R2 on #243, tightened by review r7 on #238 (C22): the transitions take the plain state with no entry decode
     * of their own (AikenStateEvidencePlainTest measures that), so the composed validator must bind every state it hands
     * to a transition by a typed decode first. The state argument of each {@code transitions.<fn>(..)} call (a method or an
     * invariant taking the state) is a name whose most recent binding visible from the call (same handler, same arm or an
     * enclosing block) is one of:
     * <ul>
     *   <li>the own state's typed extraction, exactly {@code expect <x>: State = instance.inline_datum(own.output)};</li>
     *   <li>a transition's result, {@code let <x>[: T] = transitions.<fn>(..)};</li>
     *   <li>the state of a transition's result record, {@code let <x>: State = <r>.state}, where {@code r} is itself bound
     *   to a transition's result.</li>
     * </ul>
     * A contract with spend methods (an action or destroy taking the state) must have a spend handler.
     */
    /**
     * Review r5 C49: {@code ak} with its first arriving read's object replaced, in its own arm's arrives_here and
     * arriving_value, by a redeemer field another arm binds and this arm does not (null: no such field).
     */
    /**
     * #244 r6 C71: {unswapped, swapped}: the arm head of the first arriving read with a second field bound beside the
     * arriving object's (its own when it has one; else {@code other: r__other} added before ctx), then the two fields'
     * locals swapped ({@code id: r__other, other: r__id}). Null when no arm reads an arriving object.
     */
    static String[] swapFields(String ak) {
        String[] lines = ak.split("\n", -1);
        for (int i = 0; i < lines.length; i++) {
            var bm = java.util.regex.Pattern.compile("objects\\.arriving_value\\(self, policy, (r__\\w+),").matcher(lines[i]);
            if (!bm.find()) continue;
            int[] arm = AikenTypedReads.arm(lines, i);
            if (arm == null) return null;
            String pattern = AikenTypedReads.head(lines[arm[0]]).group(3);
            if (pattern == null) return null;
            String x = bm.group(1), label = x.substring("r__".length());
            String own = label + ": " + x;
            if (!java.util.Arrays.asList(pattern.split(", ")).contains(own)) return null;
            String other = null;
            for (String f : pattern.split(", ")) if (f.matches("\\w+: r__\\w+") && !f.equals(own)) { other = f; break; }
            String widened = pattern;
            if (other == null) {
                other = "other: r__other";
                widened = pattern.replace(own, own + ", " + other);
            }
            String[] kv = other.split(": ");
            String swapped = widened.replace(own, "\u0000").replace(other, kv[0] + ": " + x).replace("\u0000", label + ": " + kv[1]);
            String head = lines[arm[0]];
            var unswappedLines = lines.clone();
            unswappedLines[arm[0]] = head.replace("{ " + pattern + " }", "{ " + widened + " }");
            var swappedLines = lines.clone();
            swappedLines[arm[0]] = head.replace("{ " + pattern + " }", "{ " + swapped + " }");
            if (swappedLines[arm[0]].equals(head)) return null;
            return new String[]{String.join("\n", unswappedLines), String.join("\n", swappedLines)};
        }
        return null;
    }

    static String crossArm(String ak) {
        String[] lines = ak.split("\n", -1);
        for (int i = 0; i < lines.length; i++) {
            var bm = java.util.regex.Pattern.compile("objects\\.arriving_value\\(self, policy, (r__\\w+),").matcher(lines[i]);
            if (!bm.find()) continue;
            int[] arm = AikenTypedReads.arm(lines, i);
            if (arm == null) return null;
            String own = AikenTypedReads.head(lines[arm[0]]).group(3);
            String x = bm.group(1);
            for (int h = 0; h < lines.length; h++) {
                if (h == arm[0]) continue;
                var hm = AikenTypedReads.head(lines[h]);
                if (hm == null || hm.group(3) == null) continue;
                var fm = java.util.regex.Pattern.compile("\\w+: (r__\\w+)").matcher(hm.group(3));
                while (fm.find()) {
                    String other = fm.group(1);
                    if (own != null && own.matches(".*\\b" + other + "\\b.*")) continue;
                    var out = lines.clone();
                    for (int k = arm[0]; k <= arm[1]; k++) {
                        out[k] = out[k].replace("objects.arrives_here(self, policy, " + x + ",", "objects.arrives_here(self, policy, " + other + ",")
                                .replace("objects.arriving_value(self, policy, " + x + ",", "objects.arriving_value(self, policy, " + other + ",");
                    }
                    return String.join("\n", out);
                }
            }
            return null;
        }
        return null;
    }

    static void statesAreBoundTypedFirst(String contract, AikenBindingReader.Binding b, String ak) {
        var withState = new java.util.LinkedHashMap<String, Integer>();
        boolean spends = false;
        for (var m : b.methods()) {
            for (int i = 0; i < m.params().size(); i++) {
                if (m.params().get(i).role().equals("state")) {
                    withState.put(m.function(), i);
                    if (!m.kind().equals("view")) spends = true;
                }
            }
        }
        for (var inv : b.invariants()) withState.put(inv.function(), 0);
        if (spends) assertTrue(java.util.regex.Pattern.compile("\\bspend\\(").matcher(ak).find(), contract + ": spend methods need a spend handler");
        int calls = statesBound(contract, withState, ak);
        if (spends) assertTrue(calls > 0, contract + ": a transition taking the state is called");
        var spendFns = new java.util.LinkedHashMap<String, Integer>();
        for (var m : b.methods()) {
            if (m.kind().equals("view")) continue;
            for (int i = 0; i < m.params().size(); i++) if (m.params().get(i).role().equals("state")) spendFns.put(m.function(), i);
        }
        spendStatesAreTheOwnState(contract, spendFns, ak);
        protectedNamesAreBoundOnlyTheirWay(contract, ak);
        statesHandedOnAreTyped(contract, ak);
    }

    /**
     * Codex C28: in an asset-aware spend arm the own value is decoded (and forced) before the funds' inputs, the offer
     * and the deposits in, as JuLC computes {@code inValue} before {@code fundsLocal}.
     */
    static void ownValueBeforeFunds(String contract, String ak) {
        String code = withoutComments(ak);
        var arm = java.util.regex.Pattern.compile("(?m)^        Call\\w+ .*-> \\{$").matcher(code);
        var starts = new ArrayList<Integer>();
        while (arm.find()) starts.add(arm.start());
        starts.add(code.length());
        for (int k = 0; k + 1 < starts.size(); k++) {
            String body = code.substring(starts.get(k), starts.get(k + 1));
            int own = body.indexOf("let in_value = effects.ledger(own.output.value)\n");
            for (String funds : List.of("let offered_in", "let deposits_in")) {
                int f = body.indexOf(funds);
                if (f < 0) continue;
                assertTrue(own >= 0 && own < f, contract + ": the own value is decoded before `" + funds + "`\n" + body);
                assertTrue(java.util.regex.Pattern.compile("let in_value = effects\\.ledger\\(own\\.output\\.value\\)\n\\s*expect j__seq\\(in_value\\)\n")
                        .matcher(body).find(), contract + ": in_value forced at once\n" + body);
            }
        }
    }

    /** The own state's typed extraction: the one way the spend handler binds {@code current}. */
    static final String OWN_STATE = "expect current: State = instance.inline_datum(own.output)";

    /**
     * Codex C27 on #238: each spend transition (an action or destroy taking the state) gets the own state itself: its
     * state argument is {@code current}, whose most recent visible binding is the typed extraction of the own input's
     * inline datum (never an initializer's result, a projection or the handler's datum argument).
     */
    static void spendStatesAreTheOwnState(String contract, Map<String, Integer> spendFns, String ak) {
        String code = withoutComments(ak);
        int[] block = blocks(code);
        int[] parent = parents(code);
        for (var e : spendFns.entrySet()) {
            var m = java.util.regex.Pattern.compile("\\btransitions\\." + e.getKey() + "\\(").matcher(code);
            while (m.find()) {
                List<String> args = arguments(code, m.end());
                String where = contract + " " + e.getKey() + "(" + String.join(", ", args) + ")";
                String arg = args.get(e.getValue());
                // M3: a batch step's state is j__step's `s: State`, the fold's state from j__batch's `batch_state: State`,
                // which the Batch arm passes from OWN_STATE (AikenTypedReads checks the j__batch call).
                int step = code.lastIndexOf("\nfn j__step(", m.start());
                if (arg.equals("s") && step >= 0 && code.indexOf("\n}\n", step) > m.start() && code.startsWith("\nfn j__step(s: State,", step)) {
                    continue;
                }
                // M4 (BigMap): the own state with its maps opened (`opened`, bound over `current`: statesBound checks how).
                if (arg.equals("opened")) {
                    String opened = visibleBinding(code, block, parent, "opened", m.start());
                    assertTrue(opened != null && opened.matches("let opened: [A-Z]\\w* = [A-Z]\\w* \\{ \\.\\.current, .*"),
                            where + ": opened is the own state with its maps opened, not `" + opened + "`");
                    continue;
                }
                assertEquals("current", arg, where + ": a spend transition takes the own state");
                // M3: an owned object's or a keyed node's own state is the value of its typed Holding (m3StateBinding).
                if (m3StateBinding(code, block, parent, "current", m.start())) continue;
                assertEquals(OWN_STATE, visibleBinding(code, block, parent, "current", m.start()),
                        where + ": the own state is its typed extraction");
            }
        }
    }

    /** The names a state, or the result a state is projected from, is bound to. */
    static final List<String> PROTECTED = List.of("current", "next", "initial", "result", "raw__", "made__");

    /**
     * M4 (BigMap): {@code text} binds {@code name} as the state {@code base} with each map committed: its new root, from the
     * map verifier's claim for {@code ref} against {@code root} (the field's own root, or the empty root for a creation).
     */
    static boolean committed(String text, String name, String base, String root, String ref) {
        var m = java.util.regex.Pattern.compile("let " + name + ": ([A-Z]\\w*) = \\1 \\{ \\.\\." + base + ", (.*) \\}").matcher(text);
        if (!m.matches()) return false;
        String fields = m.group(2);
        var field = java.util.regex.Pattern.compile("\\G(?:, )?([a-z_][a-z0-9_]*): bigmap\\.stored\\(bigmap\\.commit\\(" + root.replace("%F%", "\\1")
                + ", " + base + "\\.\\1, bigmap\\.claim_for\\(mc__, policy, " + ref + ", -?\\d+\\)\\)\\)").matcher(fields);
        int end = 0;
        while (field.find()) end = field.end();
        return end > 0 && end == fields.length();
    }

    /**
     * Codex C27: a protected name is bound only in the generator's typed forms, and never by a pattern (a destructuring
     * such as {@code expect Some(current) = datum} would shadow the typed binding without naming it plainly). Each
     * {@code let} or {@code expect} whose pattern mentions a protected name must be exactly one of: the own state's
     * extraction ({@code current}); a transition's result or its {@code .state} ({@code next}, {@code initial}); a
     * transition's result ({@code result}).
     */
    static void protectedNamesAreBoundOnlyTheirWay(String contract, String ak) {
        String code = withoutComments(ak);
        for (Binding b : bindings(code)) {
            for (String name : PROTECTED) {
                if (!b.binders().contains(name)) continue;
                String where = contract + ": `" + b.text() + "`";
                // M3: an owned object's or a keyed node's state, destructured from the arm's typed Holding (`held`, whose
                // binding m3StateBinding checks at each transition call): the one pattern that may bind `current`.
                if (name.equals("current") && b.text().matches(heldState("current"))) continue;
                assertTrue(b.pattern().equals(name) || b.pattern().matches(name + ": \\S.*"), where + " binds " + name + " by a pattern");
                boolean ok = switch (name) {
                    case "current" -> b.text().equals(OWN_STATE);
                    // M3: an owned object's next state has its own type.
                    // M4: or the transition's result (raw__) with its maps committed against their roots.
                    case "next" -> b.text().matches("let next: (State|[A-Z]\\w*) = (transitions\\.\\w+\\(.*|result\\.state)")
                            || committed(b.text(), "next", "raw__", "current\\.%F%\\.root", "own_ref");
                    case "initial" -> b.text().matches("let " + name + ": State = (transitions\\.\\w+\\(.*|result\\.state)")
                            || committed(b.text(), "initial", "made__", "bigmap\\.empty_root", "seed");
                    // M4: the transition's result before its maps are committed.
                    case "raw__", "made__" -> b.text().matches("let " + name + ": [A-Z]\\w* = (transitions\\.\\w+\\(.*|result\\.state)");
                    default -> b.text().matches("let result(: [A-Za-z_][\\w.]*)? = transitions\\.\\w+\\(.*");
                };
                assertTrue(ok, where + " binds " + name + " only in its typed form");
            }
        }
        // Nor as a lambda's parameter or a `when` arm's pattern (the generator binds a protected name only by let/expect).
        for (String where : otherBinders(code)) {
            for (String name : PROTECTED) {
                assertFalse(AikenPatternReader.binders(where).contains(name), contract + ": `" + where + "` binds " + name);
            }
        }
    }

    /**
     * A {@code let} or {@code expect} binding (Codex C33): its pattern scanned whole, through balanced delimiters and any
     * whitespace or line breaks, up to the assignment's {@code =} or a backpassing {@code <-} (Fable V25, r11), whichever
     * comes first ({@code op}); {@code text} is the binding with its whitespace collapsed, {@code value} the rest of its
     * first line at depth 0. A backpassing binding's text never equals an accepted form, which all assign with {@code =}.
     */
    record Binding(int start, String keyword, String pattern, String op, String value, List<String> binders) {
        String text() {
            return keyword + " " + pattern + " " + op + " " + value;
        }
    }

    /** Every {@code let}/{@code expect} binding of {@code code} (comments removed); an {@code expect} with no pattern is none. */
    static List<Binding> bindings(String code) {
        var out = new ArrayList<Binding>();
        var kw = java.util.regex.Pattern.compile("(?<![A-Za-z0-9_.])(let|expect)(?![A-Za-z0-9_])").matcher(code);
        while (kw.find()) {
            int depth = 0, eq = -1, width = 1;
            scan:
            for (int i = kw.end(); i < code.length(); i++) {
                char ch = code.charAt(i);
                switch (ch) {
                    case '(', '[', '{' -> depth++;
                    case ')', ']', '}' -> {
                        if (depth == 0) break scan;   // the enclosing block ends: an expect with no pattern
                        depth--;
                    }
                    case '<' -> {
                        // Backpassing (`let x <- f(y)`, `expect Some(x) <- f(y)`) binds the pattern for the rest of the block.
                        if (depth == 0 && i + 1 < code.length() && code.charAt(i + 1) == '-') {
                            eq = i;
                            width = 2;
                            break scan;
                        }
                    }
                    case '=' -> {
                        char before = code.charAt(i - 1), after = i + 1 < code.length() ? code.charAt(i + 1) : ' ';
                        if (depth == 0 && after != '=' && before != '=' && before != '!' && before != '<' && before != '>') {
                            eq = i;
                            break scan;
                        }
                    }
                    default -> {
                        // At depth 0, the next statement starts: no assignment for this keyword.
                        if (depth == 0 && Character.isLetter(ch) && (code.startsWith("let", i) || code.startsWith("expect", i))
                                && !Character.isLetterOrDigit(code.charAt(i - 1)) && code.charAt(i - 1) != '_') {
                            String w = code.substring(i).split("[^A-Za-z0-9_]", 2)[0];
                            if (w.equals("let") || w.equals("expect")) break scan;
                        }
                    }
                }
            }
            if (eq < 0) continue;
            String pattern = collapse(code.substring(kw.end(), eq));
            int v = eq + width;
            while (v < code.length() && Character.isWhitespace(code.charAt(v))) v++;
            int e = v, d = 0;
            while (e < code.length()) {
                char ch = code.charAt(e);
                if (ch == '(' || ch == '[' || ch == '{') d++;
                else if ((ch == ')' || ch == ']' || ch == '}') && d > 0) d--;
                else if (ch == '\n' && d == 0) break;
                e++;
            }
            String value = collapse(code.substring(v, e));
            // Every binder of every parameter (Codex C38, r12): a backpassing binding has several, each with its own type.
            List<String> binders = AikenPatternReader.binders(pattern);
            out.add(new Binding(kw.start(), kw.group(1), pattern, width == 2 ? "<-" : "=", value, binders));
        }
        return out;
    }

    static String collapse(String s) {
        return s.strip().replaceAll("\\s+", " ");
    }

    /**
     * Every binding position other than {@code let}/{@code expect} (Fable V24, Codex C33), collapsed: each function's and
     * lambda's parameters ({@code fn name(..)}, {@code fn(..)}, a validator handler's {@code spend(..)}, their types
     * dropped), each {@code when} clause's pattern (before {@code ->}) and each {@code if … is} pattern (up to its type
     * annotation or block).
     */
    static List<String> otherBinders(String code) {
        var out = new ArrayList<String>();
        var fn = java.util.regex.Pattern.compile("(?<![A-Za-z0-9_])(fn(\\s+[a-z_][a-z0-9_]*)?|(?m:^\\s*(spend|mint|withdraw|publish|vote|propose|else)))\\s*\\(")
                .matcher(code);
        while (fn.find()) {
            // The generator's settlement takes the next state as its parameter `next`: every call's argument is checked by
            // statesHandedOnAreTyped. No other function or lambda binds a protected name.
            if (fn.group().matches("fn\\s+j__settle\\s*\\(")) continue;
            out.add(collapse(String.join(", ", arguments(code, fn.end()))));
        }
        // `if … is` patterns, read by tokens up to the branch's brace (a record pattern's brace is not it; Codex C39, r12).
        var ifIs = java.util.regex.Pattern.compile("(?<![A-Za-z0-9_])if(?![A-Za-z0-9_])").matcher(code);
        while (ifIs.find()) {
            int depth = 0, is = -1;
            for (int k = ifIs.end(); k < code.length() && is < 0; k++) {
                char ch = code.charAt(k);
                if (ch == '(' || ch == '[') depth++;
                else if ((ch == ')' || ch == ']') && depth > 0) depth--;
                else if (depth == 0 && (ch == '{' || ch == '}')) break;
                else if (depth == 0 && code.startsWith("is", k) && !Character.isLetterOrDigit(code.charAt(k - 1))
                        && code.charAt(k - 1) != '_' && k + 2 < code.length() && !Character.isLetterOrDigit(code.charAt(k + 2))
                        && code.charAt(k + 2) != '_') is = k + 2;
            }
            if (is < 0) continue;
            int end = AikenPatternReader.ifPatternEnd(code, is);
            assertTrue(end > is, "an `if … is` pattern without a branch at " + is);
            out.add(collapse(code.substring(is, end)));
        }
        // Every `when` clause's whole pattern, forward from the clause's start to its arrow (C36, C39).
        for (String pat : AikenPatternReader.whenClauses(code)) out.add(collapse(pat));
        // And, as a second net, the text before each arrow back to its line's start or enclosing bracket.
        var arrow = java.util.regex.Pattern.compile("->").matcher(code);
        while (arrow.find()) {
            int depth = 0, k = arrow.start() - 1;
            while (k >= 0 && Character.isWhitespace(code.charAt(k))) k--;
            for (; k >= 0; k--) {
                char ch = code.charAt(k);
                if (ch == ')' || ch == ']' || ch == '}') depth++;
                else if (ch == '(' || ch == '[' || ch == '{') { if (depth == 0) break; depth--; }
                else if (ch == '\n' && depth == 0) break;
            }
            String pat = collapse(code.substring(k + 1, arrow.start()));
            if (pat.isEmpty() || pat.matches(".*(?<![A-Za-z0-9_])fn(?![A-Za-z0-9_]).*")) continue;   // a fn's return type
            out.add(pat);
        }
        return out;
    }

    /**
     * Fable V16 on #238: the states the arm checks against the outputs are typed too. Every binding of {@code current},
     * {@code next} and {@code initial} is one of the generator's typed forms (the own state's typed extraction; a
     * transition's result, or the state of one), and every state handed to {@code instance.continues} or
     * {@code j__settle} is the arm's {@code next}, whose most recent visible binding is typed.
     */
    static void statesHandedOnAreTyped(String contract, String ak) {
        String code = withoutComments(ak);
        int[] block = blocks(code);
        int[] parent = parents(code);
        for (Binding b : bindings(code)) {
            for (String name : List.of("current", "next", "initial")) {
                if (!b.binders().contains(name)) continue;
                // M3: an owned object's or a keyed node's own state, the value of the arm's Holding read by its typed expect
                // (heldState, as m3StateBinding accepts it at each transition call).
                if (name.equals("current") && b.text().matches(heldState(name))
                        && "expect held: Holding = instance.inline_datum(own.output)".equals(visibleBinding(code, block, parent, "held", b.start()))) {
                    continue;
                }
                assertTrue(acceptedStateBinding(code, block, parent, b.text(), name, b.start()),
                        contract + ": `" + b.text() + "` binds a state by its typed decode or a transition");
            }
        }
        // ADR-0004: the batch folds from the arm's own state, read by its typed expect (j__batch's batch_state parameter).
        var batches = java.util.regex.Pattern.compile("\\bj__batch\\(").matcher(code);
        while (batches.find()) {
            List<String> args = arguments(code, batches.end());
            if (args.get(0).equals("self: Transaction")) continue;   // j__batch's definition
            String where = contract + " j__batch(" + String.join(", ", args) + ")";
            assertEquals("current", args.get(4), where + ": the batch folds the arm's own state");
            assertEquals(OWN_STATE, visibleBinding(code, block, parent, "current", batches.start()), where + ": the own state is its typed extraction");
        }
        // ADR-0016: a keyed node continues with the arm's next, bound by a transition (j__keyed_continues's next_value).
        var keyed = java.util.regex.Pattern.compile("\\bj__keyed_continues\\(").matcher(code);
        while (keyed.find()) {
            List<String> args = arguments(code, keyed.end());
            if (args.get(0).equals("self: Transaction")) continue;   // the definition
            String where = contract + " j__keyed_continues(" + String.join(", ", args) + ")";
            assertEquals("next", args.get(7), where + ": the node continues with the arm's next");
            String binding = visibleBinding(code, block, parent, "next", keyed.start());
            assertTrue(binding != null && acceptedStateBinding(code, block, parent, binding, "next", keyed.start()),
                    where + ": next is bound by a transition, not `" + binding + "`");
        }
        var handed = java.util.regex.Pattern.compile("\\b(instance\\.continues|j__settle)\\(").matcher(code);
        while (handed.find()) {
            List<String> args = arguments(code, handed.end());
            if (args.get(0).equals("self: Transaction")) continue;   // j__settle's definition
            String arg = args.get(handed.group(1).equals("j__settle") ? 5 : 4);
            if (handed.group(1).equals("j__settle") && arg.equals("0")) continue;   // a destroy: no next state
            String where = contract + " " + handed.group(1) + "(" + String.join(", ", args) + ")";
            // M3: an object continues as its Holding built from the arm's next (the instance kept, or a move's destination).
            var holding = java.util.regex.Pattern.compile("[A-Z]\\w* \\{ instance: [a-z_]+, value: (\\w+) \\}").matcher(arg);
            if (holding.matches()) arg = holding.group(1);
            // ADR-0004: a batch continues with its fold's state, typed by the fold (j__batch's `batch_state: State`, each step's
            // State result); the arm hands j__batch the state read by `expect current: State` (AikenTypedReads).
            int batch = code.lastIndexOf("\nfn j__batch(", handed.start());
            if (arg.equals("state") && batch >= 0 && code.indexOf("\n}\n", batch) > handed.start()
                    && code.substring(batch, handed.start()).contains("  batch_state: State,\n")
                    && code.substring(batch, handed.start()).contains("let (state, balance, applied, ok) =\n")) continue;
            assertEquals("next", arg, where + ": the state handed on is the arm's next");
            String binding = visibleBinding(code, block, parent, arg, handed.start());
            assertTrue(binding != null && acceptedStateBinding(code, block, parent, binding, arg, handed.start()),
                    where + ": next is bound by a transition, not `" + binding + "`");
        }
    }

    /** The check of {@link #statesAreBoundTypedFirst} on {@code ak}, given each function's state position; returns the calls seen. */
    static int statesBound(String contract, Map<String, Integer> withState, String ak) {
        String code = withoutComments(ak);
        int[] block = blocks(code);
        int[] parent = parents(code);
        int calls = 0;
        for (var e : withState.entrySet()) {
            var m = java.util.regex.Pattern.compile("\\btransitions\\." + e.getKey() + "\\(").matcher(code);
            while (m.find()) {
                List<String> args = arguments(code, m.end());
                String arg = args.get(e.getValue());
                String where = contract + " " + e.getKey() + "(" + String.join(", ", args) + ")";
                assertTrue(arg.matches("[a-z_][a-z0-9_]*"), where + ": the state argument is a name");
                // M3: an object's value destructured from its typed Holding, or a batch step's typed parameter.
                if (m3StateBinding(code, block, parent, arg, m.start())) {
                    calls++;
                    continue;
                }
                String binding = visibleBinding(code, block, parent, arg, m.start());
                assertTrue(binding != null, where + ": " + arg + " is bound before the call");
                assertTrue(acceptedStateBinding(code, block, parent, binding, arg, m.start()),
                        where + ": the state is bound by its typed decode or a transition, not `" + binding + "`");
                calls++;
            }
        }
        return calls;
    }

    static boolean acceptedStateBinding(String code, int[] block, int[] parent, String binding, String arg, int at) {
        if (binding.equals("expect " + arg + ": State = instance.inline_datum(own.output)")) return true;
        if (binding.matches("let " + arg + "(: [A-Za-z_][\\w.]*)? = transitions\\.\\w+\\(.*")) return true;
        // M4 (BigMap): a transition's result with its maps committed (`next` over `raw__` against the own state's roots and
        // own_ref; `initial` over `made__` against the empty root and the seed), where that result is bound as a state is.
        for (String[] c : new String[][]{{"raw__", "current\\.%F%\\.root", "own_ref"}, {"made__", "bigmap\\.empty_root", "seed"}}) {
            if (committed(binding, arg, c[0], c[1], c[2])) {
                String r = visibleBinding(code, block, parent, c[0], at);
                return r != null && acceptedStateBinding(code, block, parent, r, c[0], at);
            }
        }
        // M4 (BigMap): the arm's state with its maps opened, each against its own root and the map verifier's claim for this
        // instance or object (`let opened: T = T { ..current, f: bigmap.open(current.f.root, bigmap.claim_for(mc__, policy,
        // own_ref, i)), … }`), where `current` is itself bound as a state is (its typed decode, or an M3 Holding's value).
        var opened = java.util.regex.Pattern.compile("let " + arg + ": ([A-Z]\\w*) = \\1 \\{ \\.\\.([a-z_][a-z0-9_]*), (.*) \\}").matcher(binding);
        if (opened.matches()) {
            String base = opened.group(2), fields = opened.group(3);
            var field = java.util.regex.Pattern.compile("\\G(?:, )?([a-z_][a-z0-9_]*): bigmap\\.open\\(" + base
                    + "\\.\\1\\.root, bigmap\\.claim_for\\(mc__, policy, own_ref, \\d+\\)\\)").matcher(fields);
            int end = 0;
            while (field.find()) end = field.end();
            if (end == 0 || end != fields.length()) return false;
            if (m3StateBinding(code, block, parent, base, at)) return true;
            String b = visibleBinding(code, block, parent, base, at);
            return b != null && !b.equals(binding) && acceptedStateBinding(code, block, parent, b, base, at);
        }
        // The state of a transition's result record: the contract's State, or (M3) an owned object's own type.
        var record = java.util.regex.Pattern.compile("let " + arg + ": [A-Z]\\w* = ([a-z_][a-z0-9_]*)\\.state").matcher(binding);
        if (record.matches()) {
            String r = visibleBinding(code, block, parent, record.group(1), at);
            return r != null && r.matches("let " + record.group(1) + "(: [A-Za-z_][\\w.]*)? = transitions\\.\\w+\\(.*");
        }
        return false;
    }

    /**
     * M3 (ADR-0003/0012/0016, ADR-0004): {@code name}'s most recent visible binding before {@code at} ({@link
     * #visibleBinding}, scanned whole) is a destructuring of the arm's Holding ({@link #heldState}), where {@code held}'s
     * own most recent visible binding is {@code expect held: Holding = instance.inline_datum(own.output)}; or {@code name}
     * is the {@code State} parameter of the batch step {@code j__step} the call is in (AikenTypedReads checks that every
     * j__step call passes a state read by {@code expect current: State} and an intent by {@code expect it: Intent}).
     */
    static boolean m3StateBinding(String code, int[] block, int[] parent, String name, int at) {
        int step = code.lastIndexOf("\nfn j__step(", at);
        if (step >= 0 && code.indexOf("\n}\n", step) > at && code.startsWith("\nfn j__step(" + name + ": State,", step)) return true;
        var visible = new java.util.HashSet<Integer>();
        for (int k = block[at]; k >= 0; k = parent[k]) visible.add(k);
        Binding last = null;
        for (Binding b : bindings(code)) {
            if (b.start() < at && b.binders().contains(name) && visible.contains(block[b.start()])) last = b;
        }
        if (last == null || !last.text().matches(heldState(name))) return false;
        return "expect held: Holding = instance.inline_datum(own.output)".equals(visibleBinding(code, block, parent, "held", last.start()));
    }

    /** M3: {@code name} destructured as the value of the arm's Holding (a Holding, a sealed Holding_T or a keyed node). */
    static String heldState(String name) {
        return "(let|expect) (Holding(_[A-Z]\\w*)?|Keyed_[A-Z]\\w*) \\{ instance: (held_instance|_), (next: _, linked_at: _, )?value: "
                + name + " \\} = held";
    }

    /**
     * The most recent binding of {@code name} before {@code at} visible from it: any {@code let} or {@code expect} whose
     * pattern binds it, however formatted ({@link #bindings}, C33), as its collapsed text.
     */
    static String visibleBinding(String code, int[] block, int[] parent, String name, int at) {
        var visible = new java.util.HashSet<Integer>();
        for (int k = block[at]; k >= 0; k = parent[k]) visible.add(k);
        String last = null;
        for (Binding b : bindings(code)) {
            if (b.start() < at && b.binders().contains(name) && visible.contains(block[b.start()])) last = b.text();
        }
        return last;
    }

    /** {@code ak} with each comment replaced by spaces (positions kept). */
    static String withoutComments(String ak) {
        var sb = new StringBuilder(ak);
        var m = java.util.regex.Pattern.compile("//[^\\n]*").matcher(ak);
        while (m.find()) for (int k = m.start(); k < m.end(); k++) sb.setCharAt(k, ' ');
        return sb.toString();
    }

    /** For each position, the innermost {@code { }} block holding it (-1: top level); blocks numbered by their opening brace. */
    static int[] blocks(String code) {
        int[] out = new int[code.length() + 1];
        var stack = new java.util.ArrayDeque<Integer>();
        int n = 0;
        for (int k = 0; k < code.length(); k++) {
            char ch = code.charAt(k);
            if (ch == '{') stack.push(n++);
            out[k] = stack.isEmpty() ? -1 : stack.peek();
            if (ch == '}' && !stack.isEmpty()) stack.pop();
        }
        out[code.length()] = -1;
        return out;
    }

    /** Each block's enclosing block (-1: top level). */
    static int[] parents(String code) {
        var parent = new ArrayList<Integer>();
        var stack = new java.util.ArrayDeque<Integer>();
        for (int k = 0; k < code.length(); k++) {
            char ch = code.charAt(k);
            if (ch == '{') {
                parent.add(stack.isEmpty() ? -1 : stack.peek());
                stack.push(parent.size() - 1);
            } else if (ch == '}' && !stack.isEmpty()) {
                stack.pop();
            }
        }
        return parent.stream().mapToInt(Integer::intValue).toArray();
    }

    /** The top-level arguments of a call whose opening parenthesis ends at {@code from}. */
    static List<String> arguments(String s, int from) {
        var out = new ArrayList<String>();
        int depth = 0, start = from;
        for (int i = from; i < s.length(); i++) {
            char ch = s.charAt(i);
            if (ch == '(' || ch == '[' || ch == '{') depth++;
            else if ((ch == ')' || ch == ']' || ch == '}') && depth > 0) depth--;
            else if (ch == ',' && depth == 0) { out.add(s.substring(start, i).strip()); start = i + 1; }
            else if (ch == ')') { if (!s.substring(start, i).isBlank()) out.add(s.substring(start, i).strip()); return out; }
        }
        throw new IllegalStateException("unclosed call at " + from);
    }

    // ---- C22: the structural checks refuse a validator that hands a state to a transition without its typed decode

    static final String ARMS = """
            validator v {
              spend(
                datum: Option<State>,
                redeemer: Calls,
                own_ref: OutputReference,
                self: Transaction,
              ) {
                let datum_argument: Data = datum
                expect instance.datum_option_ok(datum_argument)
                expect Some(own) = list.foldl(self.inputs, None, fn(i, r) { if i.output_reference == own_ref { Some(i) } else { r } })
                let policy = instance.credential_hash(own.output.address)
                %STATE%
                when redeemer is {
                  Bump -> {
                    %ARM%
                    let next: State = transitions.bump(current)
                    expect j__seq(next)
                    True
                  }
                  Close -> {
                    let after = transitions.close(%CLOSE%)
                    True
                  }
                }
              }
            }
            """;

    static final Map<String, Integer> ARM_FNS = Map.of("bump", 0, "close", 0);

    static String arms(String state, String arm, String close) {
        return ARMS.replace("%STATE%", state).replace("%ARM%", arm).replace("%CLOSE%", close);
    }

    @Test
    void theStructuralCheck_acceptsTheTypedDecodeAndTransitionResults() {
        assertEquals(2, statesBound("ok", ARM_FNS, arms("expect current: State = instance.inline_datum(own.output)", "", "current")));
        // A transition's result handed on.
        assertEquals(3, statesBound("ok", ARM_FNS, arms("expect current: State = instance.inline_datum(own.output)",
                "let mid = transitions.bump(current)", "current")));
    }

    @Test
    void theStructuralCheck_refusesAConstructedState() {
        // Codex's C22 mutation: the own state built, not decoded.
        AssertionError e = org.junit.jupiter.api.Assertions.assertThrows(AssertionError.class,
                () -> statesBound("mutated", ARM_FNS, arms("let current: State = State { n: 0 }", "", "current")));
        assertTrue(e.getMessage().contains("typed decode"), e.getMessage());
        // A typed `let` of something else, or an untyped local.
        org.junit.jupiter.api.Assertions.assertThrows(AssertionError.class,
                () -> statesBound("mutated", ARM_FNS, arms("let current: State = own.output.datum", "", "current")));
        org.junit.jupiter.api.Assertions.assertThrows(AssertionError.class,
                () -> statesBound("mutated", ARM_FNS, arms("let current = instance.inline_datum(own.output)", "", "current")));
        // A later rebinding shadows the decode: the most recent binding counts.
        org.junit.jupiter.api.Assertions.assertThrows(AssertionError.class,
                () -> statesBound("mutated", ARM_FNS, arms("expect current: State = instance.inline_datum(own.output)",
                        "let current: State = State { n: 0 }", "current")));
    }

    /** M4: an arm's state with its BigMap opened over the decoded state ({@link #acceptedStateBinding}). */
    static String openedOver(String base, String root, String map) {
        return "let current: State = State { .." + base + ", m: " + map.replace("%R%", root) + " }";
    }

    static final String OPEN = "bigmap.open(%R%.m.root, bigmap.claim_for(mc__, policy, own_ref, 0))";

    @Test
    void theStructuralCheck_acceptsMapsOpenedOverTheDecodedState_andNothingElse() {
        String decoded = "expect decoded: State = instance.inline_datum(own.output)";
        assertEquals(2, statesBound("ok", ARM_FNS, arms(decoded, openedOver("decoded", "decoded", OPEN), "decoded")));
        // The base constructed, the map opened over another state's root, or a map that is not opened from a claim.
        org.junit.jupiter.api.Assertions.assertThrows(AssertionError.class, () -> statesBound("mutated", ARM_FNS,
                arms("let decoded: State = State { n: 0 }", openedOver("decoded", "decoded", OPEN), "decoded")));
        org.junit.jupiter.api.Assertions.assertThrows(AssertionError.class, () -> statesBound("mutated", ARM_FNS,
                arms(decoded + "\n    let other: State = State { n: 0 }", openedOver("decoded", "other", OPEN), "decoded")));
        org.junit.jupiter.api.Assertions.assertThrows(AssertionError.class, () -> statesBound("mutated", ARM_FNS,
                arms(decoded, openedOver("decoded", "decoded", "bigmap.empty()"), "decoded")));
        // AikenTypedReads' line forms: opened over current, each map against its own root and own_ref's claim.
        String open = "let opened: State = State { ..current, m: bigmap.open(current.m.root, bigmap.claim_for(mc__, policy, own_ref, 0)) }";
        assertTrue(AikenTypedReads.opened(open));
        assertTrue(AikenTypedReads.opened(open.replace(" }", ", n: bigmap.open(current.n.root, bigmap.claim_for(mc__, policy, own_ref, 1)) }")));
        for (String bad : List.of(open.replace("..current", "..other"), open.replace("current.m.root", "current.n.root"),
                open.replace("own_ref", "seed"), open.replace("State = State", "State = Other"), open.replace(" }", ", n: bigmap.empty() }"))) {
            org.junit.jupiter.api.Assertions.assertFalse(AikenTypedReads.opened(bad), bad);
        }
        // And the committed forms: next over raw__ against current's roots and own_ref, initial over made__ from the seed.
        String next = "let next: State = State { ..raw__, m: bigmap.stored(bigmap.commit(current.m.root, raw__.m, bigmap.claim_for(mc__, policy, own_ref, 0))) }";
        assertTrue(committed(next, "next", "raw__", "current\\.%F%\\.root", "own_ref"));
        String initial = "let initial: State = State { ..made__, m: bigmap.stored(bigmap.commit(bigmap.empty_root, made__.m, bigmap.claim_for(mc__, policy, seed, -1))) }";
        assertTrue(committed(initial, "initial", "made__", "bigmap\\.empty_root", "seed"));
        for (String bad : List.of(next.replace("raw__.m,", "current.m,"), next.replace("current.m.root", "current.n.root"), next.replace("own_ref", "seed"),
                next.replace("bigmap.stored(", "("))) {
            org.junit.jupiter.api.Assertions.assertFalse(committed(bad, "next", "raw__", "current\\.%F%\\.root", "own_ref"), bad);
        }
        org.junit.jupiter.api.Assertions.assertFalse(committed(initial.replace("bigmap.empty_root", "current.m.root"), "initial", "made__",
                "bigmap\\.empty_root", "seed"));
    }

    static final String HANDED = """
            validator v {
              spend(datum: Option<State>, redeemer: Calls, own_ref: OutputReference, self: Transaction) {
                expect current: State = instance.inline_datum(own.output)
                %EXTRA%
                when redeemer is {
                  Bump -> {
                    let next: State = transitions.bump(current)
                    instance.continues(self, own, policy, id, next, in_lovelace, min_ada, max_datum_bytes)
                  }
                  Take -> {
                    let result: Outcome = transitions.take(current)
                    %NEXT%
                    j__settle(self, own, policy, id, in_value, next, False, 0, [])
                  }
                }
              }
            }
            """;

    static String handed(String extra, String next) {
        return HANDED.replace("%EXTRA%", extra).replace("%NEXT%", next);
    }

    @Test
    void theStructuralCheck_refusesAStateHandedOnUntyped() {
        statesHandedOnAreTyped("ok", handed("", "let next: State = result.state"));
        // Fable's V16 mutations: the Take arm's next taken raw (the Bump arm's typed next does not reach it) ...
        org.junit.jupiter.api.Assertions.assertThrows(AssertionError.class,
                () -> statesHandedOnAreTyped("mutated", handed("", "let next = j__raw(result)")));
        org.junit.jupiter.api.Assertions.assertThrows(AssertionError.class,
                () -> statesHandedOnAreTyped("mutated", handed("", "")));
        // ... and a second binding of current after the typed one.
        org.junit.jupiter.api.Assertions.assertThrows(AssertionError.class,
                () -> statesHandedOnAreTyped("mutated", handed("let current = datum", "let next: State = result.state")));
        org.junit.jupiter.api.Assertions.assertThrows(AssertionError.class,
                () -> statesBound("mutated", Map.of("take", 0, "bump", 0), handed("let current = datum", "let next: State = result.state")));
    }

    @Test
    void theStructuralCheck_refusesAnInitializerOrTheDatumArgumentAsTheOwnState() {
        // Codex C27's two mutations of a generated validator.
        String ok = arms("expect current: State = instance.inline_datum(own.output)", "", "current");
        Map<String, Integer> spend = Map.of("bump", 0, "close", 0);
        spendStatesAreTheOwnState("ok", spend, ok);
        protectedNamesAreBoundOnlyTheirWay("ok", ok);
        String init = arms("let current: State = transitions.init(params)", "", "current");
        org.junit.jupiter.api.Assertions.assertThrows(AssertionError.class, () -> spendStatesAreTheOwnState("mutated", spend, init));
        org.junit.jupiter.api.Assertions.assertThrows(AssertionError.class, () -> protectedNamesAreBoundOnlyTheirWay("mutated", init));
        String shadowed = arms("expect current: State = instance.inline_datum(own.output)\n    expect Some(current) = datum", "", "current");
        org.junit.jupiter.api.Assertions.assertThrows(AssertionError.class, () -> protectedNamesAreBoundOnlyTheirWay("mutated", shadowed));
        // A projection handed to a spend transition, and a destructured result.
        String projected = arms("expect current: State = instance.inline_datum(own.output)", "", "next");
        org.junit.jupiter.api.Assertions.assertThrows(AssertionError.class, () -> spendStatesAreTheOwnState("mutated", spend, projected));
        String destructured = arms("expect current: State = instance.inline_datum(own.output)\n    let (result, x) = (datum, 1)", "", "current");
        org.junit.jupiter.api.Assertions.assertThrows(AssertionError.class, () -> protectedNamesAreBoundOnlyTheirWay("mutated", destructured));
    }

    @Test
    void theStructuralCheck_readsBindingsWhateverTheirFormatting() {
        // Codex C33: the shadowing binding formatted without spaces round `=`, or its pattern broken over lines (both
        // accepted by the pinned formatter), after the correct typed extraction.
        String typed = "expect current: State = instance.inline_datum(own.output)";
        Map<String, Integer> spend = Map.of("bump", 0, "close", 0);
        for (String extra : List.of("expect Some(current)=datum", "expect Some(\n      current,\n    ) = datum",
                "expect Some(\n      current,\n    )\n      = datum", "let current=datum", "let (\n      result,\n      x,\n    ) = (datum, 1)")) {
            String mutated = arms(typed + "\n    " + extra, "", "current");
            org.junit.jupiter.api.Assertions.assertThrows(AssertionError.class, () -> protectedNamesAreBoundOnlyTheirWay("mutated", mutated),
                    extra);
            if (!extra.contains("result")) {
                org.junit.jupiter.api.Assertions.assertThrows(AssertionError.class, () -> spendStatesAreTheOwnState("mutated", spend, mutated),
                        extra);
                org.junit.jupiter.api.Assertions.assertThrows(AssertionError.class, () -> statesBound("mutated", ARM_FNS, mutated), extra);
            }
        }
        // Fable V24: a protected name bound in a when clause, a lambda's parameter, an `if … is` pattern, or a fn's parameter.
        for (String extra : List.of("expect list.all([], fn(current) { True })",
                "expect when datum is {\n      Some(current) -> True\n      None -> True\n    }",
                "let n =\n      when datum is {\n        Some(current) -> {\n          1\n        }\n        None -> 0\n      }",
                "let f =\n      fn(current: State) {\n        current\n      }",
                "let g =\n      if datum is Some(current): Option<State> {\n        1\n      } else {\n        0\n      }",
                "let h =\n      fn(\n        x: Int,\n        next: State,\n      ) -> Int {\n        x\n      }",
                // Codex C36 (r11): the clause's arrow on a line of its own, the shadowed state routed into the transition.
                "expect when datum is {\n      Some(current)\n        -> {\n          let next: State =\n            transitions.bump(current)\n"
                        + "          expect j__seq(next)\n          True\n        }\n      None -> False\n    }",
                "expect when datum is {\n      Some(\n        current,\n      )\n\n        ->\n          True\n      None -> False\n    }")) {
            org.junit.jupiter.api.Assertions.assertThrows(AssertionError.class,
                    () -> protectedNamesAreBoundOnlyTheirWay("mutated", arms(typed + "\n    " + extra, "", "current")), extra);
        }
        // The scanner takes a multi-line binding as one, and a plain expect as none.
        var bs = bindings(withoutComments(arms(typed + "\n    expect j__seq(policy)\n    let x =\n      foo(\n        1,\n      )", "", "current")));
        assertTrue(bs.stream().anyMatch(b -> b.text().equals(typed)), bs.toString());
        assertTrue(bs.stream().anyMatch(b -> b.pattern().equals("x") && b.value().equals("foo( 1, )")), bs.toString());
        assertTrue(bs.stream().noneMatch(b -> b.pattern().startsWith("j__seq")), bs.toString());
        protectedNamesAreBoundOnlyTheirWay("ok", arms(typed, "", "current"));
    }

    /**
     * Fable V25 (r11, with Codex's C36): 27 mutations of the generated Counter2 and Views validators, each binding
     * {@code current} anew ahead of the spend transition's call (or around it), in the traced and the default builds.
     * Every one is refused by {@code statesAreBoundTypedFirst}: among them backpassing ({@code let current <- f(datum)},
     * {@code expect Some(current) <- f(datum)}) and a {@code when} clause whose arrow is on the next line, the six that
     * passed at 33c59542. The unmutated validators pass.
     */
    @Test
    void theStructuralCheck_refusesEveryRebindingOfTheOwnState() throws Exception {
        for (String c : List.of("Counter2", "Views")) {
            Path dir = AikenTestSupport.tempDir("joust-aiken-v25-");
            String fqcn;
            if (c.equals("Views")) {
                Path d = dir.resolve("src/t/dsl");
                Files.createDirectories(d);
                Files.writeString(d.resolve("Views.jsc"), AikenDslReviewEvaluationTest.VIEWS);
                fqcn = "t.dsl.Views";
            } else {
                Path d = dir.resolve("src/org/julclang/state/examples/dsl");
                Files.createDirectories(d);
                Files.copy(EXAMPLES.resolve(c + ".jsc"), d.resolve(c + ".jsc"));
                if (Files.exists(EXAMPLES.resolve(c + ".abi.json"))) Files.copy(EXAMPLES.resolve(c + ".abi.json"), d.resolve(c + ".abi.json"));
                fqcn = "org.julclang.state.examples.dsl." + c;
            }
            Path javaDir = dir.resolve("java"), emitted = dir.resolve("aiken");
            assertEquals(0, JscMain.run(new String[]{dir.resolve("src").toString(), javaDir.toString(), "--accept-abi", "--onchain", "aiken",
                    "--aiken-out", emitted.toString()}), "jsc");
            var sources = new ArrayList<javax.tools.JavaFileObject>();
            try (var files = Files.walk(javaDir)) {
                for (Path f : files.filter(f -> f.toString().endsWith(".java")).toList()) {
                    sources.add(AikenTestSupport.source(javaDir.relativize(f).toString(), Files.readString(f)));
                }
            }
            ContractIR ir = AikenTestSupport.irs(sources).get(c);
            var binding = AikenBindingReader.parse(Files.readAllBytes(emitted.resolve(AikenBindingReader.path(fqcn))));
            for (boolean traced : List.of(false, true)) {
                String ak = AikenValidatorGenerator.generate(ir, binding, traced).source();
                String w = c + (traced ? " (traced)" : " (default)");
                statesAreBoundTypedFirst(w, binding, ak);
                var call = java.util.regex.Pattern.compile("(?m)^(\\s*)let next: State = transitions\\.\\w+\\(current").matcher(ak);
                assertTrue(call.find(), w + ": the spend transition's call\n" + ak);
                int at = call.start();
                String ind = call.group(1);
                int end = enclosingEnd(ak, at);
                var line = new java.util.LinkedHashMap<String, String>();   // inserted before the call
                line.put("C33a", "expect Some(current)=datum");
                line.put("C33b", "expect Some(\n" + ind + "  current,\n" + ind + ") = datum");
                line.put("C33c", "expect Some(current)\n" + ind + "  = datum");
                line.put("let, no spaces", "let current=datum");
                line.put("tabs", "expect Some(current)\t=\tdatum");
                line.put("as-pattern", "expect Some(_) as current = datum");
                line.put("tuple", "let (current, _) = (datum, 0)");
                line.put("list pattern", "expect [current, ..] = [datum]");
                line.put("record field pun", "let Wrap { current } = wrap(datum)");
                line.put("record field renamed", "let Wrap { inner: current } = wrap(datum)");
                line.put("backpassing let", "let current <- with_state(datum)");
                line.put("backpassing let, typed", "let current: State <- with_state(datum)");
                line.put("backpassing expect", "expect Some(current) <- with_state(datum)");
                line.put("backpassing, two names", "let current, other <- with_two(datum)");
                line.put("comment between", "expect Some(current) // x\n" + ind + "  = datum");
                line.put("after another statement", "let other = 1 let current = datum");
                // Codex C38 (r12): every parameter of a backpassing binding, each with its own type or pattern.
                line.put("C38a backpassing, typed, second", "let _x: Int, current: State <- with_two(datum)");
                line.put("C38b backpassing, destructured, second", "expect _x: Int, Some(current) <- with_two(datum)");
                line.put("backpassing, typed, third", "let _x: Int, _y: List<Int>, current: State <- with_three(datum)");
                line.put("backpassing, tuple, third", "let _x, _y: Pairs<Int, Int>, (_, current): (Int, State) <- with_three(datum)");
                line.put("backpassing, typed, second, over lines", "let _x: Int,\n" + ind + "  current: State\n" + ind + "  <- with_two(datum)");
                line.put("record pattern, renamed, typed", "let Wrap { inner: current }: Wrap = wrap(datum)");
                for (var e : line.entrySet()) {
                    String mutated = ak.substring(0, at) + ind + e.getValue() + "\n" + ak.substring(at);
                    org.junit.jupiter.api.Assertions.assertThrows(AssertionError.class, () -> statesAreBoundTypedFirst(w, binding, mutated),
                            w + ": " + e.getKey());
                }
                var wrap = new java.util.LinkedHashMap<String, String[]>();   // a prefix before the call, a suffix before the block's end
                wrap.put("V24a when clause", new String[]{"when datum is {\n" + ind + "  Some(current) -> {\n",
                        ind + "  }\n" + ind + "  None -> fail\n" + ind + "}\n"});
                wrap.put("V24b fn parameter", new String[]{"let step = fn(current: State) {\n", ind + "}\n" + ind + "step(current)\n"});
                wrap.put("V24c if-is", new String[]{"if datum is Some(current): Option<State> {\n", ind + "} else {\n" + ind + "  fail\n" + ind + "}\n"});
                wrap.put("if-is, no annotation", new String[]{"if datum is Some(current) {\n", ind + "} else {\n" + ind + "  fail\n" + ind + "}\n"});
                wrap.put("when clause, pattern over lines", new String[]{"when datum is {\n" + ind + "  Some(\n" + ind + "    current,\n" + ind
                        + "  ) -> {\n", ind + "  }\n" + ind + "  None -> fail\n" + ind + "}\n"});
                wrap.put("when clause, alternatives", new String[]{"when (datum, datum) is {\n" + ind
                        + "  (Some(current), _) | (_, Some(current)) -> {\n", ind + "  }\n" + ind + "  _ -> fail\n" + ind + "}\n"});
                wrap.put("when clause, as-pattern", new String[]{"when other is {\n" + ind + "  State { .. } as current -> {\n",
                        ind + "  }\n" + ind + "}\n"});
                wrap.put("C36 arrow on the next line", new String[]{"when datum is {\n" + ind + "  Some(current)\n" + ind + "    -> {\n",
                        ind + "  }\n" + ind + "  None -> fail\n" + ind + "}\n"});
                wrap.put("fn parameter over lines", new String[]{"let step = fn(\n" + ind + "  current: State,\n" + ind + ") {\n",
                        ind + "}\n" + ind + "step(current)\n"});
                wrap.put("fn parameter, untyped", new String[]{"let step = fn(current) {\n", ind + "}\n" + ind + "step(current)\n"});
                wrap.put("backpassing over the rest", new String[]{"let current <- with_state(datum)\n", ""});
                // Codex C39 (r12): an alias on the clause's next line; a record pattern's brace in an `if … is`.
                wrap.put("C39a when clause, alias on the next line", new String[]{"when datum is {\n" + ind + "  Some(current)\n" + ind
                        + "    as opt -> {\n" + ind + "      expect Some(_) = opt\n", ind + "    }\n" + ind + "  None -> fail\n" + ind + "}\n"});
                wrap.put("C39b if-is, record pattern", new String[]{"expect Some(x) = datum\n" + ind + "let box: Data = Wrap { inner: x }\n" + ind
                        + "if box is Wrap { inner: current }: Wrap {\n", ind + "} else {\n" + ind + "  fail\n" + ind + "}\n"});
                // Codex C47 (#238 final pass): a record pattern with an alias, the branch's brace after its annotation.
                wrap.put("C47 if-is, aliased record pattern", new String[]{"expect Some(x) = datum\n" + ind + "let box: Data = Wrap { inner: x }\n"
                        + ind + "if box is Wrap { inner: current } as wrapped: Wrap {\n" + ind + "  expect wrapped.inner == current\n",
                        ind + "} else {\n" + ind + "  fail\n" + ind + "}\n"});
                wrap.put("if-is, aliased record pattern, no annotation", new String[]{"if box is Wrap { inner: current } as wrapped {\n",
                        ind + "} else {\n" + ind + "  fail\n" + ind + "}\n"});
                wrap.put("if-is, record pattern, no annotation", new String[]{"if box is Wrap { inner: current } {\n",
                        ind + "} else {\n" + ind + "  fail\n" + ind + "}\n"});
                wrap.put("if-is, record pun", new String[]{"if box is Wrap { current }: Wrap {\n", ind + "} else {\n" + ind + "  fail\n" + ind + "}\n"});
                wrap.put("when clause, alias over two lines", new String[]{"when datum is {\n" + ind + "  Some(_)\n" + ind + "    as\n" + ind
                        + "    current -> {\n", ind + "    }\n" + ind + "  None -> fail\n" + ind + "}\n"});
                wrap.put("fn parameters, typed, second", new String[]{"let step = fn(_x: Int, current: State) {\n",
                        ind + "}\n" + ind + "step(0, current)\n"});
                for (var e : wrap.entrySet()) {
                    String mutated = ak.substring(0, at) + ind + e.getValue()[0] + ak.substring(at, end) + e.getValue()[1] + ak.substring(end);
                    org.junit.jupiter.api.Assertions.assertThrows(AssertionError.class, () -> statesAreBoundTypedFirst(w, binding, mutated),
                            w + ": " + e.getKey());
                }
                assertEquals(41, line.size() + wrap.size());
            }
        }
    }

    /** Codex C38/C39 (r12): the shared pattern reader collects every binder of a binding position, and only those. */
    @Test
    void thePatternReader_collectsEveryBinder() {
        var cases = new java.util.LinkedHashMap<String, List<String>>();
        cases.put("current: State", List.of("current"));
        cases.put("_x: Int, current: State", List.of("current"));
        cases.put("_x: Int, Some(current)", List.of("current"));
        cases.put("a, _y: Pairs<Int, Int>, (_, b): (Int, State)", List.of("a", "b"));
        cases.put("Wrap { inner: current }: Wrap", List.of("current"));
        cases.put("Wrap { current, other: o }", List.of("current", "o"));
        cases.put("Some(current)\n    as opt", List.of("current", "opt"));
        cases.put("m.Wrap { inner: x }", List.of("x"));
        cases.put("[x, ..rest]", List.of("x", "rest"));
        cases.put("datum: Option<State>, own_ref: OutputReference", List.of("datum", "own_ref"));
        for (var e : cases.entrySet()) assertEquals(e.getValue(), AikenPatternReader.binders(e.getKey()), e.getKey());
        String ifs = "if box is Wrap { inner: current }: Wrap {\n  1\n} else { 2 }";
        assertEquals(ifs.indexOf("Wrap {\n"), AikenPatternReader.ifPatternEnd(ifs, ifs.indexOf(" is ") + 3) - "Wrap ".length());
        String bare = "if box is Wrap { inner: current } {\n  1\n} else { 2 }";
        assertEquals(bare.indexOf("} {") + 2, AikenPatternReader.ifPatternEnd(bare, bare.indexOf(" is ") + 3));
        String aliased = "if box is Wrap { inner: current } as wrapped: Wrap {\n  1\n} else { 2 }";
        assertEquals(aliased.indexOf("Wrap {\n"), AikenPatternReader.ifPatternEnd(aliased, aliased.indexOf(" is ") + 3) - "Wrap ".length());
        String aliasedBare = "if box is Wrap { inner: current } as wrapped {\n  1\n} else { 2 }";
        assertEquals(aliasedBare.indexOf("wrapped {") + "wrapped ".length(), AikenPatternReader.ifPatternEnd(aliasedBare, aliasedBare.indexOf(" is ") + 3));
        assertEquals(List.of("current", "wrapped"), AikenPatternReader.binders("Wrap { inner: current } as wrapped: Wrap"));
        String unit = "if box is Empty {\n  1\n} else { 2 }";
        assertEquals(unit.indexOf('{'), AikenPatternReader.ifPatternEnd(unit, unit.indexOf(" is ") + 3));
        assertEquals(List.of("Some(current)\n    as opt ", "None "),
                AikenPatternReader.whenClauses("when d is {\n  Some(current)\n    as opt -> {\n    f(opt)\n  }\n  None -> fail\n}"));
        assertEquals(List.of("Some(x) ", "None "), AikenPatternReader.whenClauses("when d is {\n  Some(x) -> x\n    + 1\n  None -> 0\n}"));
    }

    /** The end of the block (or bracket) enclosing position {@code at}. */
    static int enclosingEnd(String s, int at) {
        int depth = 0;
        for (int i = at; i < s.length(); i++) {
            char ch = s.charAt(i);
            if (ch == '{' || ch == '(' || ch == '[') depth++;
            else if (ch == '}' || ch == ')' || ch == ']') {
                if (depth == 0) return i;
                depth--;
            }
        }
        throw new IllegalStateException("no enclosing block");
    }

    @Test
    void theStructuralCheck_respectsArmScope() {
        // The decode in the Bump arm does not reach the Close arm.
        org.junit.jupiter.api.Assertions.assertThrows(AssertionError.class,
                () -> statesBound("scoped", ARM_FNS, arms("", "expect current: State = instance.inline_datum(own.output)", "current")));
        // Nor does a transition's result bound in another arm.
        org.junit.jupiter.api.Assertions.assertThrows(AssertionError.class,
                () -> statesBound("scoped", ARM_FNS, arms("expect current: State = instance.inline_datum(own.output)", "", "next")));
    }

    /**
     * Codex D4 / review V13 (m1c 30092353, 331a1c71): the spend handler checks its datum argument's Option shape first, as
     * JuLC's boundary does, and takes the policy by credentialHash (either kind's hash, the address read by position);
     * the continuing output's reference script is read first (tag only).
     */
    static void spendPreambleIsJulcsBoundary(String contract, String ak) {
        if (!java.util.regex.Pattern.compile("\\bspend\\(").matcher(ak).find()) return;   // statesAreBoundTypedFirst requires it
        assertTrue(ak.contains("  spend(\n    datum: Option<State>,\n") || ak.contains("spend(\n  datum: Option<State>,\n"), contract + ": datum argument");
        int sig = ak.indexOf("self: Transaction,\n", ak.indexOf("spend(\n"));
        String body = ak.substring(sig);
        int check = body.indexOf("let datum_argument: Data = datum\n");
        int ok = body.indexOf("expect instance.datum_option_ok(datum_argument)\n");
        int own = body.indexOf("expect Some(own) = ");
        int policy = body.indexOf("let policy = instance.credential_hash(own.output.address)\n");
        assertTrue(check >= 0 && ok > check && own > ok && policy > own, contract + ": the spend preamble\n" + body.substring(0, Math.min(800, body.length())));
        // Fable V21 on #238: JuLC's preamble computes inLovelace as a statement after the token, before the arm, on every
        // spend: Aiken reads it there and forces it at once, ahead of the own state's extraction and every arm.
        var lovelace = java.util.regex.Pattern.compile("\n *expect j__seq\\(id\\)\n *let in_lovelace = instance\\.ledger_lovelace\\(own\\.output\\.value\\)\n"
                + " *expect j__seq\\(in_lovelace\\)\n").matcher(body);
        assertTrue(lovelace.find() && lovelace.start() > policy, contract + ": in_lovelace read and forced in the preamble\n"
                + body.substring(0, Math.min(1200, body.length())));
        int current = body.indexOf("expect current: State = ");
        assertTrue(current < 0 || current > lovelace.end(), contract + ": in_lovelace before the own state");
        assertTrue(!ak.contains("payment_credential"), contract + ": no address read by Aiken's two-way match");
        assertTrue(!ak.contains("reference_script == None"), contract + ": the reference script read by tag");
    }
}
