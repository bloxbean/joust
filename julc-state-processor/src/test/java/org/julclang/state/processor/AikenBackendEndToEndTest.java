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

    record Built(AikenTestSupport.Result result, Path work, Path emitted, String java) {}

    static Built build(boolean traces) {
        return build("counter2", traces);
    }

    static Built build(String fixture, boolean traces) {
        return build(fixture, traces, s -> s, s -> s, s -> s, null);
    }

    static Built build(String fixture, boolean traces, java.util.function.UnaryOperator<String> editBinding,
                       java.util.function.UnaryOperator<String> editTypes, java.util.function.UnaryOperator<String> editTransitions,
                       Path workDir) {
        Path aiken = AikenTestSupport.aiken();
        Path emitted = AikenTestSupport.tempDir("joust-aiken-emitted-");
        Path work = workDir != null ? workDir : AikenTestSupport.tempDir("joust-aiken-work-");
        String java = AikenTestSupport.fixture(fixture, emitted, editBinding, editTypes, editTransitions);
        String contract = Character.toUpperCase(fixture.charAt(0)) + fixture.substring(1);
        var options = new java.util.ArrayList<>(List.of("-Ajoust.onchain=aiken", "-Ajoust.aiken.emitted=" + emitted,
                "-Ajoust.aiken.compiler=" + aiken, "-Ajoust.aiken.work=" + work));
        if (traces) options.add("-Ajoust.traces=true");
        var r = AikenTestSupport.compile(List.of(AikenTestSupport.source("t/aiken/" + contract + ".java", java)), options);
        return new Built(r, work, emitted, java);
    }

    /** I3 over a built fixture: the generator's emitted checks equal the recorded ones, as sets, per arm. */
    static void assertCheckParity(Built b, String contract) throws Exception {
        ContractIR ir = AikenTestSupport.ir("t/aiken/" + contract + ".java", b.java());
        var binding = AikenBindingReader.parse(Files.readAllBytes(b.emitted().resolve(AikenBindingReader.path("t.aiken." + contract))));
        var gen = AikenValidatorGenerator.generate(ir, binding, false);
        var recorded = ValidatorGenerator.checks(ir);
        assertEquals(recorded.keySet(), gen.emitted().keySet());
        for (var e : recorded.entrySet()) {
            assertEquals(new TreeSet<>(e.getValue()), new TreeSet<>(gen.emitted().get(e.getKey())), e.getKey());
        }
        assertEquals(gen.source(), Files.readString(b.work().resolve("project/" + gen.path())));
    }

    @Test
    void timed_payableTimeWindowAndPayingAction_buildWithAiken() throws Exception {
        Built b = build("timed", false);
        assertTrue(b.result().success(), b.result().errors().toString());
        assertTrue(Files.exists(b.result().out().resolve("META-INF/plutus/TimedValidator.plutus.json")));
        String ak = Files.readString(b.work().resolve("project/validators/timed.ak"));
        assertTrue(ak.contains("context.starts_at_or_after(self.validity_range, current.start)"), ak);
        assertTrue(ak.contains("context.ends_at_or_before(self.validity_range, current.end)"), ak);
        assertTrue(ak.contains("context.verify(ctx, self, in_lovelace - min_ada, True, max_validity_ms)"), ak);
        assertTrue(ak.contains("in_lovelace + ctx.received - payout.total(payouts)"), ak);
        assertTrue(ak.contains("instance.exact_value(output.value, policy, id, min_ada + ctx.received)"), ak);
        assertCheckParity(b, "Timed");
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
        assertEquals("silent", record.traceLevel());

        // The script loads through ValidatorScripts, and its hash is the blueprint's.
        var blueprint = Blueprint.parse(Files.readString(b.work().resolve("project/plutus.json")));
        var v = blueprint.validator("counter2.counter2");
        assertEquals(v.hash(), record.scriptHash());
        try (var loader = new URLClassLoader(new java.net.URL[]{out.toUri().toURL()}, getClass().getClassLoader())) {
            Class<?> cls = loader.loadClass("t.aiken.Counter2Validator");
            PlutusV3Script script = ValidatorScripts.load(cls);
            assertEquals(v.hash(), java.util.HexFormat.of().formatHex(script.getScriptHash()));
        }

        // The description says which backend built the script, and nothing about the script itself.
        Map<String, Object> desc = Json.object(Files.readString(out.resolve("META-INF/joust/t.aiken.Counter2.json")));
        @SuppressWarnings("unchecked") var xj = (Map<String, Object>) desc.get("x-joust");
        assertEquals(Map.of("backend", "aiken"), xj.get("onchain"));

        // I3: the checks the Aiken validator emits equal, as sets, those the JuLC validator records, arm by arm.
        assertCheckParity(b, "Counter2");
    }

    @Test
    void counter2_withTraces_namesEachCheckAsJulcDoes() throws Exception {
        Built b = build(true);
        assertTrue(b.result().success(), b.result().errors().toString());
        String ak = Files.readString(b.work().resolve("project/validators/counter2.ak"));
        assertTrue(ak.contains("debug.check(instance.seed_consumed(self.inputs, seed), @\"create: seedSpent\")"), ak);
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
        assertTrue(b.result().hasError("has the fields [total, owner, start, end] in the blueprint"), b.result().errors().toString());
        assertFalse(Files.exists(b.result().out().resolve("META-INF/plutus/TimedValidator.plutus.json")));
    }

    @Test
    void typesWhoseFieldsAreSwapped_areRefusedByTheBlueprintCheck() {
        // Review C1: two Int fields swapped in types.ak (the binding's hashes updated) keep every shape the same.
        Built b = build("timed", false, s -> s, s -> s.replace("  start: Int,\n  end: Int,\n", "  end: Int,\n  start: Int,\n"), s -> s, null);
        assertFalse(b.result().success());
        assertTrue(b.result().hasError("has the fields [total, owner, end, start] in the blueprint"), b.result().errors().toString());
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
    void aWorkDirectoryJoustDidNotMake_isNeverDeleted() throws Exception {
        // Review C3.
        Path work = AikenTestSupport.tempDir("joust-aiken-work-");
        Path mine = work.resolve("project/notes.txt");
        Files.createDirectories(mine.getParent());
        Files.writeString(mine, "mine");
        Built b = build("counter2", false, s -> s, s -> s, s -> s, work);
        assertFalse(b.result().success());
        assertTrue(b.result().hasError("was not made by JOUST"), b.result().errors().toString());
        assertEquals("mine", Files.readString(mine));
        // A project JOUST made is replaced on the next build.
        Files.delete(mine);
        Files.delete(mine.getParent());
        assertTrue(build("counter2", false, s -> s, s -> s, s -> s, work).result().success());
        assertTrue(Files.exists(work.resolve(AikenBackend.OWNER)));
        Built again = build("counter2", false, s -> s, s -> s, s -> s, work);
        assertTrue(again.result().success(), again.result().errors().toString());
    }
}
