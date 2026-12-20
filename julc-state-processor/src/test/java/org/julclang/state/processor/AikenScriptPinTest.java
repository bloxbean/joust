package org.julclang.state.processor;

import com.bloxbean.cardano.client.util.HexUtil;
import org.julclang.processor.JulcAnnotationProcessor;
import org.julclang.state.runtime.ContractSpec;
import org.julclang.state.runtime.JoustException;
import org.julclang.state.runtime.StateContractHandle;
import org.julclang.state.runtime.ValidatorScripts;
import org.julclang.state.runtime.described.DescribedContract;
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

    // ------------------------------------------------------------------ #230 final pass D38: described contracts

    static final com.fasterxml.jackson.databind.ObjectMapper JSON = new com.fasterxml.jackson.databind.ObjectMapper();

    /** A runtime over an unreachable backend: these checks never reach the chain. */
    static org.julclang.state.runtime.StateRuntime runtime() {
        var backend = (com.bloxbean.cardano.client.backend.api.BackendService) java.lang.reflect.Proxy.newProxyInstance(
                AikenScriptPinTest.class.getClassLoader(), new Class<?>[]{com.bloxbean.cardano.client.backend.api.BackendService.class},
                (proxy, method, args) -> {
                    throw new UnsupportedOperationException("no chain in this test: " + method.getName());
                });
        return org.julclang.state.runtime.StateRuntime.builder(backend)
                .chainTime(new org.julclang.state.runtime.SlotChainTime(0, 0, 1000, backend)).build();
    }

    /** The description a build wrote for Counter2. */
    static com.fasterxml.jackson.databind.node.ObjectNode description(Path out) throws IOException {
        return (com.fasterxml.jackson.databind.node.ObjectNode) JSON.readTree(Files.readString(out.resolve("META-INF/joust/t.aiken.Counter2.json")));
    }

    /** The unapplied script a build wrote for Counter2 (the hand-off's cborHex). */
    static String script(Path out) throws IOException {
        return JSON.readTree(Files.readString(out.resolve("META-INF/plutus/t/aiken/Counter2Validator.plutus.json"))).get("cborHex").asText();
    }

    /**
     * #230 final pass D38: a description built by Aiken carries its script's hash ({@code x-joust.onchain.scriptHash}), and
     * a described contract keeps its backend: the genuine Aiken description with the Aiken script runs, with its JuLC twin's
     * script it is refused, and so is a description without the hash, through the described contract, the public handle
     * and policyIdFor alike.
     */
    @Test
    void anAikenDescription_runsOnlyWithTheScriptItsBuildHashed() throws Exception {
        String hash;
        try (var l = loader(aikenOut)) {
            hash = pin(l);
        }
        var aikenDesc = description(aikenOut);
        assertEquals("aiken", aikenDesc.at("/x-joust/onchain/backend").asText());
        assertEquals(hash, aikenDesc.at("/x-joust/onchain/scriptHash").asText());
        assertTrue(description(julcOut).at("/x-joust/onchain").isMissingNode(), "the JuLC twin's description names no backend");
        String aikenCbor = script(aikenOut), julcCbor = script(julcOut);
        assertFalse(aikenCbor.equals(julcCbor));

        // The genuine pair: the spec keeps the backend and the hash, and the script is the Aiken one.
        var genuine = new DescribedContract(aikenDesc, aikenCbor, null);
        assertEquals("aiken", genuine.spec().onchain());
        assertEquals(hash, genuine.spec().scriptHash());
        assertEquals(hash, genuine.handle(runtime()).policyId());
        assertEquals(hash, StateContractHandle.policyIdFor(genuine.spec(), null));

        // The Aiken description with the JuLC twin's script: refused before anything runs.
        var e = assertThrows(JoustException.class, () -> new DescribedContract(aikenDesc, julcCbor, null));
        assertTrue(e.getMessage().contains("is not that build's script") && e.getMessage().contains(hash), e.getMessage());

        // The same spec reached without the described contract: the public handle and policyIdFor refuse it too.
        var swapped = new ContractSpec<>(genuine.spec().name(), null, genuine.spec().stateClass(), genuine.spec().minAda(),
                genuine.spec().maxDatumBytes(), genuine.spec().maxValidityMs(), genuine.spec().stakeSelf(), julcCbor,
                genuine.spec().mapFields(), genuine.spec().keyed(), "aiken", hash);
        e = assertThrows(JoustException.class, () -> new StateContractHandle<>(runtime(), swapped));
        assertTrue(e.getMessage().contains("is not that build's script"), e.getMessage());
        e = assertThrows(JoustException.class, () -> StateContractHandle.policyIdFor(swapped, null));
        assertTrue(e.getMessage().contains("is not that build's script"), e.getMessage());

        // A description that names the backend but no hash: no script is paired with it, not even the Aiken one.
        var unhashed = aikenDesc.deepCopy();
        ((com.fasterxml.jackson.databind.node.ObjectNode) unhashed.at("/x-joust/onchain")).remove("scriptHash");
        for (String cbor : List.of(aikenCbor, julcCbor)) {
            e = assertThrows(JoustException.class, () -> new DescribedContract(unhashed, cbor, null));
            assertTrue(e.getMessage().contains("gives no script hash"), e.getMessage());
        }
        var bare = swapped.scriptHash(null);
        e = assertThrows(JoustException.class, () -> StateContractHandle.policyIdFor(bare, null));
        assertTrue(e.getMessage().contains("gives no script hash"), e.getMessage());

        // An entry that is not a backend, or a hash that is not one, is refused rather than read as JuLC.
        var nameless = aikenDesc.deepCopy();
        ((com.fasterxml.jackson.databind.node.ObjectNode) nameless.at("/x-joust/onchain")).remove("backend");
        var b = assertThrows(IllegalArgumentException.class, () -> new DescribedContract(nameless, julcCbor, null));
        assertTrue(b.getMessage().contains("names no backend"), b.getMessage());
        var odd = aikenDesc.deepCopy();
        ((com.fasterxml.jackson.databind.node.ObjectNode) odd.at("/x-joust/onchain")).put("scriptHash", hash.toUpperCase());
        b = assertThrows(IllegalArgumentException.class, () -> new DescribedContract(odd, aikenCbor, null));
        assertTrue(b.getMessage().contains("is not a script hash"), b.getMessage());
        var other = aikenDesc.deepCopy();
        ((com.fasterxml.jackson.databind.node.ObjectNode) other.at("/x-joust/onchain")).put("backend", "plutarch");
        e = assertThrows(JoustException.class, () -> new DescribedContract(other, julcCbor, null));
        assertTrue(e.getMessage().contains("unknown on-chain backend plutarch"), e.getMessage());

        // The JuLC twin's own description and script are unaffected.
        var julc = new DescribedContract(description(julcOut), julcCbor, null);
        assertEquals(null, julc.spec().onchain());
        assertEquals(StateContractHandle.policyIdFor(julc.spec(), null), julc.handle(runtime()).policyId());
    }
}
