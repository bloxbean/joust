package org.julclang.state.examples.dsl;

import org.julclang.state.aiken.AikenBuild;
import org.julclang.state.aiken.AikenCompiler;
import org.julclang.state.aiken.AikenPins;
import org.julclang.state.aiken.BuildRecord;
import org.julclang.state.processor.AikenCheckIds;
import org.junit.jupiter.api.Test;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.TreeMap;

import static org.junit.jupiter.api.Assertions.*;

/**
 * ADR-0026 D5/I4: the Aiken script hashes of the M1 contracts are pinned, for both builds, in
 * {@code fixtures/aiken/m1.json}, so any change that alters a script is visible in review. That covers the emitter, the
 * validator generator, the support library, the stdlib and the compiler pin. Both builds are {@code -t compact}, which
 * keeps the transition {@code require} keys, as JuLC keeps them in every build (#230 review round 4, D7):
 * <ul>
 *   <li><b>default</b>: the deployable scripts, as a default build makes them (no check is named);</li>
 *   <li><b>traced</b>: the scripts of a {@code -Pjoust.traces} build, where each check is wrapped in {@code debug.check}.</li>
 * </ul>
 * Both are built offline from copies of the kept project. Each copy's validators are regenerated for that build by
 * {@link AikenCheckIds}, the processor's generator. The build this run made must give the hashes the build record
 * states. Rewrite the fixture with {@code -Djoust.aiken.writeFixtures=true} and commit it.
 */
class AikenHashFixtureTest {

    static final Path FIXTURE = Path.of(AikenLegs.prop("joust.aiken.fixture"));

    // #245 (CI, job 156529086412): over the suite's 10-minute default on the CI runner when it ran `aiken build` once per
    // contract. Each build now runs the compiler once (`aiken build` compiles every validator of the project; each hash is
    // read from that one checked blueprint), and the bound is explicit: 20 minutes, which fits the runner (the aiken job
    // allows 150). A build that does not finish in it still fails the test, as any other failure does.
    @org.junit.jupiter.api.Timeout(value = 20, unit = java.util.concurrent.TimeUnit.MINUTES)
    @Test
    void theScriptHashesOfBothBuildsAreTheFixtures() throws Exception {
        AikenCompiler cc = AikenCompiler.locate(Path.of(AikenLegs.prop("joust.aiken.compiler")));
        var generated = AikenCheckIds.generate(Path.of(AikenLegs.prop("joust.aiken.jsc")), Path.of(AikenLegs.prop("joust.aiken.emitted")));
        var levels = new LinkedHashMap<String, Map<String, String>>();
        // Both builds at -t compact (#230 review round 4, D7: the require keys kept, as JuLC keeps them); the traced one
        // also calls debug.check.
        var level = AikenCompiler.TraceLevel.COMPACT;
        for (boolean traced : new boolean[]{false, true}) {
            Path dir = Files.createTempDirectory("joust-aiken-hashes-").resolve("project");
            AikenParityTest.copyProject(AikenLegs.keptProject(), dir);
            for (var g : generated.values()) Files.writeString(dir.resolve("validators/" + g.name() + ".ak"), traced ? g.traced() : g.source());
            var hashes = new TreeMap<String, String>();
            // One compiler run per build (it compiles every validator, with the pins and the support library checked), each
            // contract's hash read from that blueprint.
            String first = AikenParityTest.CONTRACTS.get(0), fm = AikenParityTest.module(first);
            var r = AikenBuild.compile(cc, dir, fm + "." + fm, AikenParityTest.PKG + "." + first + "Validator", level);
            for (String c : AikenParityTest.CONTRACTS) {
                String m = AikenParityTest.module(c);
                hashes.put(c, r.blueprint().validator(m + "." + m).hash());
            }
            levels.put(traced ? "traced" : "default", hashes);
        }
        // The level of this build: what the processor built and recorded.
        String built = AikenParityTest.TRACES ? "traced" : "default";
        for (String c : AikenParityTest.CONTRACTS) {
            var rec = BuildRecord.parse(AikenParityTest.read(AikenLegs.AIKEN_CLASSES.resolve(BuildRecord.resourcePath(AikenParityTest.PKG, c))));
            assertEquals("compact", rec.traceLevel(), c);
            assertEquals(rec.scriptHash(), levels.get(built).get(c), c + ": the " + built + " build, regenerated offline");
        }
        assertNotEquals(levels.get("default"), levels.get("traced"), "the traced build's checks change the scripts");

        var m = new LinkedHashMap<String, Object>();
        m.put("compiler", AikenPins.COMPILER_VERSION);
        m.put("stdlib", AikenPins.STDLIB_VERSION);
        m.put("traceLevel", "compact");
        m.put("scriptHashes", levels);
        String json = AikenLegs.JSON.writerWithDefaultPrettyPrinter().writeValueAsString(m) + "\n";
        if (Boolean.getBoolean("joust.aiken.writeFixtures")) {
            Files.createDirectories(FIXTURE.getParent());
            Files.writeString(FIXTURE, json);
        }
        assertTrue(Files.exists(FIXTURE), FIXTURE + " is missing: run with -Djoust.aiken.writeFixtures=true and commit it");
        assertEquals(AikenParityTest.read(FIXTURE), json, "the Aiken script hashes moved (D5, I4): if deliberately (an emitter,"
                + " generator, support-library, stdlib or pin change), rewrite " + FIXTURE + " with -Djoust.aiken.writeFixtures=true"
                + " and commit it");
        System.out.println("[aiken hashes] " + levels);
    }
}
