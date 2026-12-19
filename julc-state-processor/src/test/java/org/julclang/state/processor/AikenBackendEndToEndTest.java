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
        Path aiken = AikenTestSupport.aiken();
        Path emitted = AikenTestSupport.tempDir("joust-aiken-emitted-");
        Path work = AikenTestSupport.tempDir("joust-aiken-work-");
        String java = AikenTestSupport.fixture(fixture, emitted, s -> s);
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
}
