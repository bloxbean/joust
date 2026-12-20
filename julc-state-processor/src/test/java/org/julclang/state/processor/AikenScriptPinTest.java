package org.julclang.state.processor;

import com.bloxbean.cardano.client.util.HexUtil;
import org.julclang.processor.JulcAnnotationProcessor;
import org.julclang.state.runtime.ContractSpec;
import org.julclang.state.runtime.JoustException;
import org.julclang.state.runtime.StateContractHandle;
import org.julclang.state.runtime.ValidatorScripts;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.List;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * #230 review round 6, item 1 (the load-side guarantee): an Aiken contract's generated client says {@code onchain =
 * "aiken"}, and the runtime loads its script only when the pin its Aiken build wrote beside the holder
 * ({@code Counter2ValidatorAiken.SCRIPT_HASH}, from the holder's own location) names the hash of the script it read. A
 * JuLC-built holder, a stale class-path copy and a swapped script are refused; a JuLC contract loads as before.
 */
class AikenScriptPinTest {

    static Path aikenOut, julcOut;

    @BeforeAll
    static void build() {
        Path aiken = AikenTestSupport.aiken();
        Path emitted = AikenTestSupport.tempDir("joust-aiken-emitted-"), work = AikenTestSupport.tempDir("joust-aiken-work-");
        var a = AikenTestSupport.compile(List.of(AikenTestSupport.source("t/aiken/Counter2.java", AikenTestSupport.counter2(emitted))),
                List.of("-Ajoust.aiken.emitted=" + emitted, "-Ajoust.aiken.compiler=" + aiken, "-Ajoust.aiken.work=" + work));
        assertTrue(a.success(), a.errors().toString());
        assertFalse(a.warnings().stream().anyMatch(w -> w.contains("last round")), "the pin is not a last-round source: " + a.warnings());
        aikenOut = a.out();
        var j = AikenTestSupport.compile(List.of(AikenTestSupport.source("t/aiken/Counter2.java", AikenTestSupport.counter2Java(null))),
                List.of(), List.of(new JoustProcessor(), new JulcAnnotationProcessor()));
        assertTrue(j.success(), j.errors().toString());
        julcOut = j.out();
    }

    static URLClassLoader loader(Path... dirs) {
        try {
            URL[] urls = new URL[dirs.length];
            for (int i = 0; i < dirs.length; i++) urls[i] = dirs[i].toUri().toURL();
            return new URLClassLoader(urls, AikenScriptPinTest.class.getClassLoader());
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    static ContractSpec<?> spec(ClassLoader l) throws Exception {
        return (ContractSpec<?>) Class.forName("t.aiken.Counter2Client", true, l).getField("SPEC").get(null);
    }

    static String pin(ClassLoader l) throws Exception {
        return (String) Class.forName("t.aiken.Counter2ValidatorAiken", true, l).getField("SCRIPT_HASH").get(null);
    }

    static void copyTree(Path from, Path to) throws IOException {
        try (Stream<Path> s = Files.walk(from)) {
            for (Path p : s.toList()) {
                Path q = to.resolve(from.relativize(p).toString());
                if (Files.isDirectory(p)) Files.createDirectories(q);
                else Files.copy(p, q, StandardCopyOption.REPLACE_EXISTING);
            }
        }
    }

    @Test
    void theAikenBuildsPair_loads_andItsHashIsThePin() throws Exception {
        try (var l = loader(aikenOut)) {
            var spec = spec(l);
            assertTrue(spec.isAiken(), "the Aiken client's spec says onchain = aiken");
            String hash = HexUtil.encodeHexString(StateContractHandle.scriptFor(spec, null).getScriptHash());
            assertEquals(pin(l), hash);
            assertTrue(hash.matches("[0-9a-f]{56}"), hash);
            assertTrue(Files.readString(aikenOut.resolve("META-INF/joust/onchain/t.aiken.Counter2.json")).contains(hash), "the build record agrees");
        }
    }

    @Test
    void anAikenSpec_withAJulcBuiltHolder_isRefused() throws Exception {
        try (var l = loader(julcOut)) {
            var julc = spec(l);
            assertFalse(julc.isAiken());
            var e = assertThrows(JoustException.class, () -> StateContractHandle.scriptFor(julc.onchain("aiken"), null));
            assertTrue(e.getMessage().contains("no t.aiken.Counter2ValidatorAiken beside it"), e.getMessage());
        }
    }

    @Test
    void aStaleJulcHolderEarlierOnTheClassPath_isRefused() throws Exception {
        // The JuLC build's Counter2Validator (its classes and its script) ahead of the Aiken build on the class path: the
        // Aiken client loads that holder, and the pin, from the Aiken build's location, cannot vouch for it.
        Path stale = AikenTestSupport.tempDir("joust-stale-");
        try (Stream<Path> s = Files.list(julcOut.resolve("t/aiken"))) {
            Files.createDirectories(stale.resolve("t/aiken"));
            for (Path p : s.filter(p -> p.getFileName().toString().startsWith("Counter2Validator")).toList()) {
                Files.copy(p, stale.resolve("t/aiken").resolve(p.getFileName().toString()));
            }
        }
        Files.createDirectories(stale.resolve("META-INF/plutus"));
        Files.copy(julcOut.resolve("META-INF/plutus/Counter2Validator.plutus.json"), stale.resolve("META-INF/plutus/Counter2Validator.plutus.json"));
        try (var l = loader(stale, aikenOut)) {
            var spec = spec(l);
            assertTrue(spec.isAiken());
            var e = assertThrows(JoustException.class, () -> StateContractHandle.scriptFor(spec, null));
            assertTrue(e.getMessage().contains("t.aiken.Counter2ValidatorAiken comes from") && e.getMessage().contains("not from the validator's own location"),
                    e.getMessage());
        }
    }

    @Test
    void aSwappedScript_besideTheAikenHolder_isRefused() throws Exception {
        Path swapped = AikenTestSupport.tempDir("joust-swapped-");
        copyTree(aikenOut, swapped);
        String julcScript = Files.readString(julcOut.resolve("META-INF/plutus/Counter2Validator.plutus.json"));
        try (Stream<Path> s = Files.walk(swapped.resolve("META-INF/plutus"))) {
            for (Path p : s.filter(p -> p.getFileName().toString().equals("Counter2Validator.plutus.json")).toList()) {
                Files.writeString(p, julcScript);
            }
        }
        try (var l = loader(swapped)) {
            var spec = spec(l);
            var e = assertThrows(JoustException.class, () -> StateContractHandle.scriptFor(spec, null));
            assertTrue(e.getMessage().contains("the script beside it has the hash") && e.getMessage().contains(pin(l)), e.getMessage());
        }
    }

    @Test
    void aJulcSpec_isUnaffected_andAnAikenSpecTakesNoGivenScript() throws Exception {
        try (var l = loader(julcOut)) {
            var julc = spec(l);
            assertEquals(ValidatorScripts.load(julc.validatorClass()).getCborHex(), StateContractHandle.scriptFor(julc, null).getCborHex());
        }
        try (var l = loader(aikenOut)) {
            var spec = spec(l);
            String cbor = StateContractHandle.scriptFor(spec, null).getCborHex();
            var given = new ContractSpec<>(spec.name(), spec.validatorClass(), spec.stateClass(), spec.minAda(), spec.maxDatumBytes(),
                    spec.maxValidityMs(), spec.stakeSelf(), cbor).onchain("aiken");
            var e = assertThrows(JoustException.class, () -> StateContractHandle.scriptFor(given, null));
            assertTrue(e.getMessage().contains("never from a given script"), e.getMessage());
        }
    }

    @Test
    void theSharedUnappliedScript_isCheckedLikeScriptFor() throws Exception {
        // #230 r7 D31: the one operation that reads a contract's script for serving or advertising (scriptFor, the dev host).
        try (var l = loader(aikenOut)) {
            var spec = spec(l);
            assertEquals(pin(l), HexUtil.encodeHexString(StateContractHandle.unappliedScript(spec).getScriptHash()));
        }
        try (var l = loader(julcOut)) {
            var julc = spec(l);
            var e = assertThrows(JoustException.class, () -> StateContractHandle.unappliedScript(julc.onchain("aiken")));
            assertTrue(e.getMessage().contains("no t.aiken.Counter2ValidatorAiken beside it"), e.getMessage());
            assertEquals(ValidatorScripts.load(julc.validatorClass()).getCborHex(), StateContractHandle.unappliedScript(julc).getCborHex());
        }
    }
}
