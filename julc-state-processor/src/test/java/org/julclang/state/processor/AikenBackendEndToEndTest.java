package org.julclang.state.processor;

import com.bloxbean.cardano.client.plutus.spec.PlutusV3Script;
import org.julclang.state.aiken.Blueprint;
import org.julclang.state.aiken.BuildRecord;
import org.julclang.state.aiken.Json;
import org.julclang.state.processor.gen.AikenBindingReader;
import org.julclang.state.processor.gen.AikenValidatorGenerator;
import org.julclang.state.processor.gen.ValidatorGenerator;
import org.julclang.state.processor.ir.ContractIR;
import org.julclang.state.runtime.ValidatorScripts;
import org.junit.jupiter.api.Test;

import java.net.URLClassLoader;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.TreeSet;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * ADR-0026 M1, end to end through the processor: a marked {@code @StateContract} (Counter2 as generateJsc writes it), its
 * hand-made binding and Aiken modules; the processor writes the holder, builds the Aiken validator in its last round with
 * the pinned compiler, and the script lands in {@code CLASS_OUTPUT}, where {@code ValidatorScripts} loads it. Skipped
 * without Aiken v1.1.23 (fails instead under {@code joust.aiken.required=true}).
 */
class AikenBackendEndToEndTest {

    record Built(AikenTestSupport.Result result, Path work, Path emitted, String java) {
        /** The build's project: the one {@code project-<random>} directory under the work directory. */
        Path project() throws java.io.IOException {
            try (var s = Files.list(work)) {
                var ps = s.filter(p -> p.getFileName().toString().startsWith("project-")).toList();
                assertEquals(1, ps.size(), ps.toString());
                return ps.get(0);
            }
        }
    }

    static Built build(boolean traces) {
        return build("counter2", traces);
    }

    static Built build(String fixture, boolean traces) {
        return build(fixture, traces, s -> s, s -> s, s -> s, null);
    }

    static Built build(String fixture, boolean traces, java.util.function.UnaryOperator<String> editBinding,
                       java.util.function.UnaryOperator<String> editTypes, java.util.function.UnaryOperator<String> editTransitions,
                       Path workDir) {
        return build(fixture, traces, editBinding, editTypes, editTransitions, workDir, List.of());
    }

    /** A fixture that imports other contracts ({@code others}: fixture names, compiled alongside for JuLC). */
    static Built buildWith(String fixture, boolean traces, String... others) {
        var extra = new java.util.ArrayList<javax.tools.JavaFileObject>();
        for (String o : others) {
            String c = Character.toUpperCase(o.charAt(0)) + o.substring(1);
            extra.add(AikenTestSupport.source("t/aiken/" + c + ".java",
                    AikenTestSupport.marked(AikenTestSupport.resource("aiken/" + o + "/" + c + ".java.txt"), null)));
        }
        return build(fixture, traces, s -> s, s -> s, s -> s, null, extra);
    }

    static Built build(String fixture, boolean traces, java.util.function.UnaryOperator<String> editBinding,
                       java.util.function.UnaryOperator<String> editTypes, java.util.function.UnaryOperator<String> editTransitions,
                       Path workDir, List<javax.tools.JavaFileObject> others) {
        Path aiken = AikenTestSupport.aiken();
        Path emitted = AikenTestSupport.tempDir("joust-aiken-emitted-");
        Path work = workDir != null ? workDir : AikenTestSupport.tempDir("joust-aiken-work-");
        String java = AikenTestSupport.fixture(fixture, emitted, editBinding, editTypes, editTransitions);
        String contract = Character.toUpperCase(fixture.charAt(0)) + fixture.substring(1);
        var options = new java.util.ArrayList<>(List.of("-Ajoust.onchain=aiken", "-Ajoust.aiken.emitted=" + emitted,
                "-Ajoust.aiken.compiler=" + aiken, "-Ajoust.aiken.work=" + work));
        if (traces) options.add("-Ajoust.traces=true");
        var sources = new java.util.ArrayList<javax.tools.JavaFileObject>(List.of(AikenTestSupport.source("t/aiken/" + contract + ".java", java)));
        sources.addAll(others);
        var r = AikenTestSupport.compile(sources, options);
        return new Built(r, work, emitted, java);
    }

    /** I3 over a built fixture: the generator's emitted checks equal the recorded ones, as sets, per arm. */
    static void assertCheckParity(Built b, String contract) throws Exception {
        assertCheckParity(b, contract, false);
    }

    static void assertCheckParity(Built b, String contract, boolean traces, String... others) throws Exception {
        var sources = new java.util.ArrayList<javax.tools.JavaFileObject>(List.of(AikenTestSupport.source("t/aiken/" + contract + ".java", b.java())));
        for (String o : others) {
            String c = Character.toUpperCase(o.charAt(0)) + o.substring(1);
            sources.add(AikenTestSupport.source("t/aiken/" + c + ".java",
                    AikenTestSupport.marked(AikenTestSupport.resource("aiken/" + o + "/" + c + ".java.txt"), null)));
        }
        ContractIR ir = AikenTestSupport.irs(sources).get(contract);
        var binding = AikenBindingReader.parse(Files.readAllBytes(b.emitted().resolve(AikenBindingReader.path("t.aiken." + contract))));
        var gen = AikenValidatorGenerator.generate(ir, binding, traces);
        var recorded = ValidatorGenerator.checks(ir);
        assertEquals(recorded.keySet(), gen.emitted().keySet());
        for (var e : recorded.entrySet()) {
            assertEquals(new TreeSet<>(e.getValue()), new TreeSet<>(gen.emitted().get(e.getKey())), e.getKey());
        }
        assertEquals(gen.source(), Files.readString(b.project().resolve(gen.path())));
    }

    @Test
    void timed_payableTimeWindowAndPayingAction_buildWithAiken() throws Exception {
        Built b = build("timed", false);
        assertTrue(b.result().success(), b.result().errors().toString());
        assertTrue(Files.exists(b.result().out().resolve("META-INF/plutus/TimedValidator.plutus.json")));
        String ak = Files.readString(AikenTestSupport.validatorFile(b.project(), "timed"));
        assertTrue(ak.contains("context.starts_at_or_after(self.validity_range, current.start)"), ak);
        assertTrue(ak.contains("context.ends_at_or_before(self.validity_range, current.end)"), ak);
        assertTrue(ak.contains("context.verify(ctx, self, in_lovelace - min_ada, True, max_validity_ms)"), ak);
        assertTrue(ak.contains("in_lovelace + ctx.received - payout.total(payouts)"), ak);
        assertTrue(ak.contains("instance.exact_value(output.value, policy, id, min_ada + ctx.received)"), ak);
        assertCheckParity(b, "Timed");
    }

    @Test
    void board_paramsQuorumAuthorizedEventsAndInvariants_buildWithAiken() throws Exception {
        for (boolean traces : List.of(false, true)) {
            Built b = build("board", traces);
            assertTrue(b.result().success(), b.result().errors().toString());
            String ak = Files.readString(AikenTestSupport.validatorFile(b.project(), "board"));
            assertTrue(ak.contains("validator board(params: Config) {"), ak);
            assertTrue(ak.contains("auth.quorum_of(self, params.board, params.board_quorum)"), ak);
            assertTrue(ak.contains("auth.quorum_of(self, current.members, current.need)"), ak);
            assertTrue(ak.contains("auth.quorum_well_formed(params.board, params.board_quorum)"), ak);
            assertTrue(ak.contains("auth.quorum_well_formed(next.members, next.need)"), ak);
            assertTrue(ak.contains("auth.quorum_well_formed(initial.members, initial.need)"), ak);
            assertTrue(ak.contains("auth.authorized(self, current.keeper, policy, id, 2, joust_verifiers)"), ak);
            assertTrue(ak.contains("auth.authorized(self, params.auditor, policy, id, 3, joust_verifiers)"), ak);
            assertTrue(ak.contains("transitions.invariant__within_cap(next, params)"), ak);
            assertTrue(ak.contains("transitions.invariant__someone(initial)"), ak);
            assertTrue(ak.contains("r__events == result.events"), ak);
            assertTrue(ak.contains("CallSpend { to: r__to, amount: r__amount, events: List<Event> }")
                    || ak.contains("CallSpend { to: ByteArray, amount: Int, events: List<Event> }"), ak);
            assertCheckParity(b, "Board", traces);
        }
    }

    @Test
    void dex_fundsSendsMintsAcceptedAndASettlingDestroy_buildWithAiken() throws Exception {
        for (boolean traces : List.of(false, true)) {
            Built b = build("dex", traces);
            assertTrue(b.result().success(), b.result().errors().toString());
            String ak = Files.readString(AikenTestSupport.validatorFile(b.project(), "dex"));
            assertTrue(ak.contains("let id = effects.lifecycle_token_of(own.output.value, policy)"), ak);
            assertTrue(ak.contains("ByAction { by } -> {"), ak);
            assertTrue(ak.contains("effects.by_action(self, policy, by, [0, 1, 2], False)"), ak);
            assertTrue(ak.contains("effects.only_burns_reserved(self.mint, policy)"), ak);
            assertTrue(ak.contains("fn j__settle("), ak);
            assertTrue(ak.contains("effects.sends_claimed(self, own.output_reference, sends, sent_each, output_verifier)"), ak);
            assertCheckParity(b, "Dex", traces);
        }
    }

    @Test
    void payee_addressesAndAMapOnTheWire_buildWithAiken() throws Exception {
        // ADR-0026 M2, the wire walk: an Address (with its Option<StakeCredential>) in the params, the state and a
        // redeemer, and Pairs in the state, checked against the JuLC description.
        Built b = build("payee", false);
        assertTrue(b.result().success(), b.result().errors().toString());
        assertCheckParity(b, "Payee", false);
    }

    @Test
    void potAndStall_depositsMadeAndReceived_buildWithAiken() throws Exception {
        for (boolean traces : List.of(false, true)) {
            Built pot = build("pot", traces);
            assertTrue(pot.result().success(), pot.result().errors().toString());
            String ak = Files.readString(AikenTestSupport.validatorFile(pot.project(), "pot"));
            assertTrue(ak.contains("effects.deposits_into(self, policy, id, output_verifier)"), ak);
            assertTrue(ak.contains("effects.no_deposits_at(self, policy, id, output_verifier)"), ak);
            assertCheckParity(pot, "Pot", traces);
            Built stall = build("stall", traces);
            assertTrue(stall.result().success(), stall.result().errors().toString());
            ak = Files.readString(AikenTestSupport.validatorFile(stall.project(), "stall"));
            assertTrue(ak.contains("effects.deposits_made(self, own.output_reference, deposits, policy, id, output_verifier)"), ak);
            assertCheckParity(stall, "Stall", traces);
        }
    }

    @Test
    void reader_readsAForeignInstanceNamedByTheParams_buildsWithAiken() throws Exception {
        for (boolean traces : List.of(false, true)) {
            Built b = buildWith("reader", traces, "feed");
            assertTrue(b.result().success(), b.result().errors().toString());
            String ak = Files.readString(AikenTestSupport.validatorFile(b.project(), "reader"));
            assertTrue(ak.contains("validator reader(params: Config) {"), ak);
            assertTrue(ak.contains("expect rd__got: Feed_State = reads.foreign_state(self, params.feed.policy, params.feed.instance, 2)"), ak);
            assertTrue(ak.contains("transitions.peek(current, params, rd__got)"), ak);
            assertTrue(ak.contains("transitions.copy(current, params, rd__got, r__bump)"), ak);
        }
    }

    @Test
    void counter2_buildsWithAiken_andTheScriptLoadsThroughValidatorScripts() throws Exception {
        Built b = build(false);
        var r = b.result();
        assertTrue(r.success(), r.errors().toString());
        Path out = r.out();

        // The holder, not a JuLC validator; the client compiled against it.
        String holder = Files.readString(out.resolve("t/aiken/Counter2Validator.java"));
        assertFalse(holder.contains("@MultiValidator"), holder);
        assertFalse(holder.contains("@Entrypoint"), holder);
        assertTrue(holder.contains("public record Increment(BigInteger by) implements Calls {}"), holder);
        assertTrue(Files.exists(out.resolve("t/aiken/Counter2Client.class")));

        // The hand-off at both of JuLC's paths, and the build record.
        Path simple = out.resolve("META-INF/plutus/Counter2Validator.plutus.json");
        Path qualified = out.resolve("META-INF/plutus/t/aiken/Counter2Validator.plutus.json");
        assertTrue(Files.exists(simple) && Files.exists(qualified));
        assertEquals(Files.readString(simple), Files.readString(qualified));
        var record = BuildRecord.parse(Files.readString(out.resolve(BuildRecord.resourcePath("t.aiken", "Counter2"))));
        assertEquals("compact", record.traceLevel());

        // The script loads through ValidatorScripts, and its hash is the blueprint's.
        var blueprint = Blueprint.parse(Files.readString(b.project().resolve("plutus.json")));
        var v = blueprint.validator("t/aiken/counter2/script.counter2");
        assertEquals(v.hash(), record.scriptHash());
        try (var loader = new URLClassLoader(new java.net.URL[]{out.toUri().toURL()}, getClass().getClassLoader())) {
            Class<?> cls = loader.loadClass("t.aiken.Counter2Validator");
            PlutusV3Script script = ValidatorScripts.load(cls);
            assertEquals(v.hash(), java.util.HexFormat.of().formatHex(script.getScriptHash()));
        }

        // The description says which backend built the script, and the hash of the unapplied script it built (#230 final
        // pass D38): a runtime given the description and a script uses the script only when it has that hash.
        Map<String, Object> desc = Json.object(Files.readString(out.resolve("META-INF/joust/t.aiken.Counter2.json")));
        @SuppressWarnings("unchecked") var xj = (Map<String, Object>) desc.get("x-joust");
        assertEquals(Map.of("backend", "aiken", "scriptHash", v.hash()), xj.get("onchain"));

        // I3: the checks the Aiken validator emits equal, as sets, those the JuLC validator records, arm by arm.
        assertCheckParity(b, "Counter2");
    }

    /**
     * #262 C305: the processor path refuses a script over the runtime's reference-script bound with JSC1400 (an error,
     * nothing handed off), measured as deployed (StateContractHandle's measure, the hand-off's double-wrapped cborHex),
     * as the toolchain's phase two does (AikenToolchainPhasesTest). The bound is lowered on this thread (javac runs the
     * processors on it) to Counter2's own deployed size: at it the build passes; one byte under it, it fails.
     */
    @Test
    void counter2_overTheDeployBound_isRefusedWithJsc1400_atTheBound_builds() throws Exception {
        Built b = build(false);
        assertTrue(b.result().success(), b.result().errors().toString());
        String json = Files.readString(b.result().out().resolve("META-INF/plutus/t/aiken/Counter2Validator.plutus.json"));
        var m = java.util.regex.Pattern.compile("\"cborHex\"\\s*:\\s*\"([0-9a-f]+)\"").matcher(json);
        assertTrue(m.find(), json);
        int deployed = m.group(1).length() / 2;
        for (int limit : List.of(deployed, deployed - 1)) {
            AikenContracts.DEPLOY_LIMIT_FOR_TESTS.set(limit);
            Built r;
            try {
                r = build(false);
            } finally {
                AikenContracts.DEPLOY_LIMIT_FOR_TESTS.remove();
            }
            if (limit == deployed) {
                assertTrue(r.result().success(), "at the bound: " + r.result().errors());
                continue;
            }
            assertFalse(r.result().success(), "over the bound by one byte");
            String errors = r.result().errors().toString();
            assertTrue(errors.contains("JSC1400") && errors.contains(deployed + " bytes as deployed") && errors.contains(limit + "-byte"), errors);
            assertFalse(Files.exists(r.result().out().resolve("META-INF/plutus/t/aiken/Counter2Validator.plutus.json")), "nothing handed off");
        }
    }

    @Test
    void counter2_withTraces_namesEachCheckAsJulcDoes() throws Exception {
        Built b = build(true);
        assertTrue(b.result().success(), b.result().errors().toString());
        String ak = Files.readString(AikenTestSupport.validatorFile(b.project(), "counter2"));
        // Every check of the create is a local JuLC computes in order (review r7 on #238, C20; m1c's Arm.conj): bound and
        // forced at its position, then traced in the conjunction.
        assertTrue(ak.contains("let ok__1 = instance.seed_consumed(self.inputs, seed)\n        expect j__bool(ok__1)\n"), ak);
        assertTrue(ak.contains("debug.check(ok__1, @\"create: seedSpent\")"), ak);
        // JuLC's one `datumOk = equalsData(..) && datumFits(..)` local (Codex C29): one forced conjunct, one name.
        var datum = java.util.regex.Pattern.compile("let (ok__\\d+) = instance\\.inline_datum\\(output\\) == initial_data && "
                + "instance\\.datum_fits\\(initial, max_datum_bytes\\)\n        expect j__bool\\(\\1\\)\n").matcher(ak);
        assertTrue(datum.find(), ak);
        assertTrue(ak.contains("debug.check(" + datum.group(1) + ", @\"create: datumOk\")"), ak);
        assertEquals(1, ak.split("@\"create: datumOk\"", -1).length - 1, ak);
        assertTrue(ak.contains("@\"Reset: signed_owner\""), ak);
        assertTrue(ak.contains("@\"Close: paid\""), ak);
        var record = BuildRecord.parse(Files.readString(b.result().out().resolve(BuildRecord.resourcePath("t.aiken", "Counter2"))));
        assertEquals("compact", record.traceLevel());
    }

    @Test
    void oneActionOnly_andOneDestroyOnly_buildWithAiken() throws Exception {
        // Review C6 (a single-constructor Calls) and V6 (a redeemer label named like an unused constant).
        for (String f : List.of("single", "closing", "bump")) {
            Built b = build(f, false);
            assertTrue(b.result().success(), f + ": " + b.result().errors());
            String contract = Character.toUpperCase(f.charAt(0)) + f.substring(1);
            assertCheckParity(b, contract);
        }
    }

    @Test
    void aBindingThatSwapsTwoFields_isRefusedByTheBlueprintCheck() {
        // Review C1: a bijection that maps start to end and end to start passes the reader, and is refused against the
        // blueprint's field positions (so after:start can never read the end).
        Built b = build("timed", false, s -> s.replace("{\"name\": \"start\", \"aiken\": \"start\"", "{\"name\": \"start\", \"aiken\": \"@\"")
                .replace("{\"name\": \"end\", \"aiken\": \"end\"", "{\"name\": \"end\", \"aiken\": \"start\"")
                .replace("\"aiken\": \"@\"", "\"aiken\": \"end\""), s -> s, s -> s, null);
        assertFalse(b.result().success());
        // Refused before the build since review V2 on #238 (the binding's fields against the types module's declarations);
        // the blueprint check (I1) stays behind it (AikenWireCheckTest).
        assertTrue(b.result().hasError("gives State the fields [total: Int, owner: ByteArray, end: Int, start: Int]"),
                b.result().errors().toString());
        assertFalse(Files.exists(b.result().out().resolve("META-INF/plutus/TimedValidator.plutus.json")));
    }

    @Test
    void typesWhoseFieldsAreSwapped_areRefusedByTheBlueprintCheck() {
        // Review C1: two Int fields swapped in types.ak (the binding's hashes updated) keep every shape the same.
        Built b = build("timed", false, s -> s, s -> s.replace("  start: Int,\n  end: Int,\n", "  end: Int,\n  start: Int,\n"), s -> s, null);
        assertFalse(b.result().success());
        // Refused before the build since review V2 on #238 (the binding's fields against the types module's declarations);
        // the blueprint check (I1) stays behind it (AikenWireCheckTest).
        assertTrue(b.result().hasError("but its types module declares [total: Int, owner: ByteArray, end: Int, start: Int]"),
                b.result().errors().toString());
    }

    @Test
    void aTransitionReturningAnotherType_failsToCompile() {
        // Review C2: increment returning the count (an Int) instead of the state.
        Built b = build("counter2", false, s -> s, s -> s, s -> s.replace("pub fn increment(state: State, by: Int) -> State {",
                "pub fn increment(state: State, by: Int) -> Int {").replace("  State { ..state, count: state.count + by }\n}",
                "  state.count + by\n}"), null);
        assertFalse(b.result().success());
        assertTrue(b.result().hasError("JSC1404"), b.result().errors().toString());
    }

    @Test
    void eachBuild_getsAFreshProjectDirectory_andDeletesNothing() throws Exception {
        // Reviews C3, C13: nothing under -Ajoust.aiken.work that this run did not create is deleted or overwritten.
        Path work = AikenTestSupport.tempDir("joust-aiken-work-");
        Path mine = work.resolve("project/notes.txt");
        Files.createDirectories(mine.getParent());
        Files.writeString(mine, "mine");
        Path other = work.resolve(".joust-aiken-project");
        Files.writeString(other, "also mine");
        Built first = build("counter2", false, s -> s, s -> s, s -> s, work);
        assertTrue(first.result().success(), first.result().errors().toString());
        Built second = build("counter2", false, s -> s, s -> s, s -> s, work);
        assertTrue(second.result().success(), second.result().errors().toString());
        assertEquals("mine", Files.readString(mine));
        assertEquals("also mine", Files.readString(other));
        try (var dirs = Files.list(work)) {
            var projects = dirs.map(p -> p.getFileName().toString()).filter(n -> n.startsWith("project-")).toList();
            assertEquals(2, projects.size(), projects.toString());
        }
    }

    @Test
    void aWorkDirectoryThatIsASymbolicLink_isRefused() throws Exception {
        Path target = AikenTestSupport.tempDir("joust-aiken-target-");
        Path link = AikenTestSupport.tempDir("joust-aiken-links-").resolve("work");
        Files.createSymbolicLink(link, target);
        Built b = build("counter2", false, s -> s, s -> s, s -> s, link);
        assertFalse(b.result().success());
        assertTrue(b.result().hasError("symbolic"), b.result().errors().toString());
        try (var in = Files.list(target)) {
            assertEquals(0, in.count());
        }
    }

    @Test
    void aRecordAndAnEnumOnTheWire_buildWithAiken() throws Exception {
        Built b = build("ranged", false);
        assertTrue(b.result().success(), b.result().errors().toString());
        assertCheckParity(b, "Ranged");
    }

    // ---- review C11/C12: generated outputs that disagree (hashes and marker consistent) are refused

    // Since review F1-F5 on #238 r2 the types module is checked from the Java side before the build (verifyStructure), so
    // these are refused there; the blueprint check (I1) stays behind it (AikenWireCheckTest covers its diagnostics).

    @Test
    void aNestedRecordWithoutAFieldsEntry_andASwappedDeclaration_isRefused() {
        Built b = build("ranged", false, s -> s.replace("    \"Bounds\": [{\"name\": \"lo\", \"aiken\": \"lo\", \"type\": \"Int\"},"
                + " {\"name\": \"hi\", \"aiken\": \"hi\", \"type\": \"Int\"}],\n", ""),
                s -> s.replace("  lo: Int,\n  hi: Int,\n", "  hi: Int,\n  lo: Int,\n"), s -> s, null);
        assertFalse(b.result().success());
        assertTrue(b.result().hasError("has Bounds declare hi: Int where Ranged.Bounds has lo"), b.result().errors().toString());
    }

    @Test
    void aNestedRecordWithoutAFieldsEntry_isRefused() {
        // F1: the declaration as Java has it, but no fields entry (the reached record is required, not only listed ones).
        Built b = build("ranged", false, s -> s.replace("    \"Bounds\": [{\"name\": \"lo\", \"aiken\": \"lo\", \"type\": \"Int\"},"
                + " {\"name\": \"hi\", \"aiken\": \"hi\", \"type\": \"Int\"}],\n", ""), s -> s, s -> s, null);
        assertFalse(b.result().success());
        assertTrue(b.result().hasError("gives Bounds (Ranged.Bounds) the fields null"), b.result().errors().toString());
    }

    @Test
    void swappedAliasesWithASwappedDeclaration_areRefused() {
        // F2: the binding's Aiken names swapped together with the declaration; the names derive from the Java ones.
        Built b = build("ranged", false, s -> s.replace("{\"name\": \"lo\", \"aiken\": \"lo\", \"type\": \"Int\"},"
                + " {\"name\": \"hi\", \"aiken\": \"hi\", \"type\": \"Int\"}", "{\"name\": \"lo\", \"aiken\": \"hi\", \"type\": \"Int\"},"
                + " {\"name\": \"hi\", \"aiken\": \"lo\", \"type\": \"Int\"}"),
                s -> s.replace("  lo: Int,\n  hi: Int,\n", "  hi: Int,\n  lo: Int,\n"), s -> s, null);
        assertFalse(b.result().success());
        assertTrue(b.result().hasError("has Bounds declare hi: Int where Ranged.Bounds has lo"), b.result().errors().toString());
    }

    @Test
    void aDeclarationInsideAString_isNotRead() {
        // F4: a constant whose text is the expected declaration does not hide the swapped real one.
        Built b = build("ranged", false, s -> s, s -> s.replace("  lo: Int,\n  hi: Int,\n", "  hi: Int,\n  lo: Int,\n")
                + "\npub const decoy = @\"pub type Bounds { lo: Int, hi: Int }\"\n", s -> s, null);
        assertFalse(b.result().success());
        assertTrue(b.result().hasError("but its types module declares [hi: Int, lo: Int]"), b.result().errors().toString());
    }

    @Test
    void aNestedRecordWhoseFieldsAreSwapped_isRefused() {
        Built b = build("ranged", false, s -> s, s -> s.replace("  lo: Int,\n  hi: Int,\n", "  hi: Int,\n  lo: Int,\n"), s -> s, null);
        assertFalse(b.result().success());
        // Refused before the build since review V2 on #238 (the binding's fields against the types module's declarations);
        // the blueprint check (I1) stays behind it (AikenWireCheckTest).
        assertTrue(b.result().hasError("gives Bounds the fields [lo: Int, hi: Int], but its types module declares [hi: Int, lo: Int]"), b.result().errors().toString());
    }

    @Test
    void aParameterTypedWithAnotherRecord_isRefused() {
        // The binding still maps Ranged.Bounds to Bounds, but the parameter is declared (and built) as Limits(hi, lo).
        Built b = build("ranged", false, s -> s.replace("\"aiken\": \"b\", \"type\": \"Bounds\"", "\"aiken\": \"b\", \"type\": \"Limits\""),
                s -> s + "\n/// Another range.\npub type Limits {\n  hi: Int,\n  lo: Int,\n}\n",
                s -> s.replace("use t/aiken/ranged/types.{Bounds, First, Pick, Second, State}", "use t/aiken/ranged/types.{First, Limits, Pick, Second, State}")
                        .replace("pub fn set(state: State, b: Bounds) -> State {", "pub fn set(state: State, b: Limits) -> State {"), null);
        assertFalse(b.result().success(), b.result().errors().toString());
        // Refused before the build since review C5 on #238: the binding's parameter type is not the one its types map gives
        // Ranged.Bounds (the wire check, I1, would refuse it after the build).
        assertTrue(b.result().hasError("gives b of set the types Ranged.Bounds -> Limits, not Ranged.Bounds -> Bounds"),
                b.result().errors().toString());
    }

    @Test
    void aStateFieldDeclaredWithAnotherType_isRefused() {
        Built b = build("ranged", false, s -> s.replace("{\"name\": \"n\", \"aiken\": \"n\", \"type\": \"Int\"}",
                "{\"name\": \"n\", \"aiken\": \"n\", \"type\": \"ByteArray\"}"), s -> s, s -> s, null);
        assertFalse(b.result().success());
        // Refused before the build since review C5 on #238 (the field's Java type is BigInteger); the wire check would refuse
        // it after the build.
        assertTrue(b.result().hasError("gives the field n of State (Ranged.State) the type ByteArray, not Int (BigInteger)"),
                b.result().errors().toString());
    }

    @Test
    void swappedNullaryVariants_areRefused() {
        Built b = build("ranged", false, s -> s, s -> s.replace("  First\n  Second\n", "  Second\n  First\n"), s -> s, null);
        assertFalse(b.result().success());
        assertTrue(b.result().hasError("has the enum Pick with the constructors [Second, First], but Ranged.Pick permits [First, Second]"),
                b.result().errors().toString());
    }

    @Test
    void aBindingWhoseTagsDisagreeWithJava_isRefused() {
        Built b = build("ranged", false, s -> s.replace("\"constructor\": \"First\", \"tag\": 0", "\"constructor\": \"First\", \"tag\": 1")
                .replace("\"constructor\": \"Second\", \"tag\": 1", "\"constructor\": \"Second\", \"tag\": 0"), s -> s, s -> s, null);
        assertFalse(b.result().success());
        assertTrue(b.result().hasError("gives the variant Ranged.First of Ranged.Pick Pick.First at tag 1, not Pick.First at tag 0"),
                b.result().errors().toString());
    }

    // ---- review C17/C18: the wire walk decides kinds from the Java side; tags are explicit and in range

    @Test
    void anEnumWithVariantsNamedFalseAndTrue_isRefusedBeforeTheBuild() {
        // Review C17 built Choice { False { n: Int }, True } as the contract's enum, not a Bool. Since review R1 on #238 r4
        // a types module may not declare a prelude name (False and True shadow Bool's constructors). Since r28 (decision 3)
        // the dsl writes such a variant False__ (AikenNames.own), and the processor derives the same name, so this
        // hand-written binding, which keeps False, is refused first, before the build (D3a); the wire walk's kind-by-shape
        // rule stays covered by AikenWireCheckTest (aContractEnumTitledFalseTrue_takesTheContractPath).
        Built b = build("chooser", false);
        assertFalse(b.result().success());
        assertTrue(b.result().hasError("gives the variant Chooser.False of Chooser.Choice Choice.False at tag 0, not Choice.False__ at tag 0"),
                b.result().errors().toString());
    }

    @Test
    void aBindingGivingTwoVariantsTheSameTag_isRefused() {
        Built b = build("ranged", false, s -> s.replace("\"constructor\": \"First\", \"tag\": 0", "\"constructor\": \"First\", \"tag\": 1"),
                s -> s, s -> s, null);
        assertFalse(b.result().success());
        assertTrue(b.result().hasError("gives the variant Ranged.First of Ranged.Pick Pick.First at tag 1, not Pick.First at tag 0"),
                b.result().errors().toString());
    }

    @Test
    void aBindingTagBeyondInt_isRefusedBeforeItIsNarrowed() {
        // Review C18: 4294967296 narrowed to an int is 0, First's tag; it must be refused as it stands.
        Built b = build("ranged", false, s -> s.replace("\"constructor\": \"First\", \"tag\": 0", "\"constructor\": \"First\", \"tag\": 4294967296"),
                s -> s, s -> s, null);
        assertFalse(b.result().success());
        assertTrue(b.result().hasError("variant tag 4294967296 is not a natural number in range"), b.result().errors().toString());
    }

    @Test
    void aBuildFailure_keepsTheTemporaryProjectItNames() throws Exception {
        // Review C16: without a work option, the project named in the diagnostic still exists after the compile. (A failed
        // Aiken build: the swapped enum this used is refused before the build since review F5 on #238 r2.)
        Path aiken = AikenTestSupport.aiken();
        Path emitted = AikenTestSupport.tempDir("joust-aiken-emitted-");
        String src = AikenTestSupport.fixture("ranged", emitted, s -> s, s -> s, s -> s + "\npub fn broken() -> Int {\n  #\"00\"\n}\n");
        var r = AikenTestSupport.compile(List.of(AikenTestSupport.source("t/aiken/Ranged.java", src)),
                List.of("-Ajoust.aiken.emitted=" + emitted, "-Ajoust.aiken.compiler=" + aiken));
        assertFalse(r.success());
        String error = r.errors().stream().filter(e -> e.contains("project kept in ")).findFirst().orElseThrow();
        String kept = error.substring(error.indexOf("project kept in ") + "project kept in ".length(), error.lastIndexOf(')'));
        assertTrue(Files.isDirectory(Path.of(kept)), kept);
        assertTrue(Files.isDirectory(Path.of(kept, "validators")), kept);
        try (var t = Files.walk(Path.of(kept).getParent())) {
            for (Path x : t.sorted(java.util.Comparator.reverseOrder()).toList()) Files.delete(x);
        }
    }
}
