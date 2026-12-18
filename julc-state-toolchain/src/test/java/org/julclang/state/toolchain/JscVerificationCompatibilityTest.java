package org.julclang.state.toolchain;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.math.BigInteger;
import org.julclang.state.examples.dsl.Counter2;
import org.julclang.state.examples.dsl.Counter2Client;
import org.julclang.state.examples.dsl.Counter2Validator;
import org.julclang.state.runtime.ContractSpec;
import org.julclang.state.testkit.StateHarness;
import org.junit.jupiter.api.Test;

/** ADR-0025 D1. Compile the same executable contract through javac, the processor and JuLC with different proof requests. */
class JscVerificationCompatibilityTest {
    private static final Path COUNTER = Path.of("../julc-state-proof/src/test/resources/verified/Counter.jsc");

    @Test
    void proofRequestsLeaveTheDeployedArtifactsUnchanged() throws Exception {
        String source = Files.readString(COUNTER);
        int start = source.indexOf("  verify invariant nonNegative");
        assertTrue(start > source.indexOf("  invariant nonNegative ="));
        String plain = source.substring(0, start).stripTrailing() + "\n}\n";
        var baseline = build(plain);
        assertCompatible(baseline, build(source));

        // Move executable source locations and ask for a false property. Neither affects a build.
        String edited = source.replace("  init()", "  verify invariant impossible = state.count < 0\n\n  init()")
                .replace("ensures grows = next.count > old.count", "ensures grows = next.count < old.count");
        assertNotEquals(source, edited);
        assertCompatible(baseline, build(edited));

        // A change to the actual transition must still change the validator.
        var changed = build(source.replace("count + by", "count + by + 1"));
        assertNotEquals(baseline.contracts().getFirst().scriptCborHex(), changed.contracts().getFirst().scriptCborHex());
    }

    /** One concrete validator witness, independent of the source implication and the unavailable JuLC proof. */
    @Test
    void removingTheOwnerGuardAllowsANonOwnerResetOnTheMutantScript() throws Exception {
        String id = "org/julclang/state/examples/dsl/Counter2.jsc";
        String src = Files.readString(Path.of("../examples/dsl/src/main/jsc").resolve(id));
        String requested = src.substring(0,src.lastIndexOf('}'))
                + "verify action reset { ensures authorized = signedBy(old.owner) }\n}";
        String mutant = requested.replace("reset() only owner", "reset()");
        assertNotEquals(requested,mutant);
        var base = Toolchain.build(Map.of(id,requested), Map.of());
        var changed = Toolchain.build(Map.of(id,mutant), Map.of());
        assertTrue(base.ok(),base.diagnostics()::toString);
        assertTrue(changed.ok(),changed.diagnostics()::toString);
        assertNotEquals(base.contracts().getFirst().scriptHash(),changed.contracts().getFirst().scriptHash());

        var spec = Counter2Client.SPEC;
        var state = new Counter2.State(BigInteger.ZERO,StateHarness.fill(28,0x11));
        var other = StateHarness.fill(28,0x22);
        for (var candidate : java.util.List.of(base,changed)) {
            var actual = new ContractSpec<>(spec.name(), null, Counter2.State.class, spec.minAda(),
                    spec.maxDatumBytes(),spec.maxValidityMs(),spec.stakeSelf(),candidate.contracts().getFirst().scriptCborHex());
            var harness = StateHarness.of(actual);
            var live = harness.live(state,BigInteger.ZERO);
            var tx = harness.act(live,new Counter2Validator.Reset(),Counter2.reset(state),other,null);
            if (candidate == base) harness.assertRejected(tx,"owner signature missing");
            else harness.assertAccepted(tx);
        }
    }

    private static Toolchain.Result build(String source) {
        var result = Toolchain.build(Map.of("demo/Counter.jsc", source), Map.of());
        assertTrue(result.ok(), () -> result.diagnostics().toString());
        assertEquals(1, result.contracts().size());
        assertEquals(1, result.generated().size());
        assertFalse(result.generated().getFirst().abiJson().isBlank());
        var contract = result.contracts().getFirst();
        assertFalse(contract.scriptCborHex().isBlank());
        assertFalse(contract.scriptHash().isBlank());
        assertFalse(contract.descriptionJson().isBlank());
        return result;
    }

    private static void assertCompatible(Toolchain.Result before, Toolchain.Result after) throws IOException {
        assertEquals(before.generated().getFirst().abiJson(), after.generated().getFirst().abiJson(), "ABI");
        var a = before.contracts().getFirst();
        var b = after.contracts().getFirst();
        assertEquals(a.descriptionJson(), b.descriptionJson(), "contract description");
        assertEquals(a.scriptHash(), b.scriptHash(), "script hash");
        assertEquals(a.scriptCborHex(), b.scriptCborHex(), "validator CBOR");
        assertEquals(a.transitions(), b.transitions(), "transition programs");
        assertEquals(stableManifest(a), stableManifest(b), "transition manifest");
    }

    private static JsonNode stableManifest(Toolchain.Contract contract) throws IOException {
        // D9 permits source digests to change. Generated Java contains source locations.
        var manifest = new ObjectMapper().readTree(contract.manifestJson());
        var libs = (ObjectNode) manifest.get("libraries");
        String name = contract.packageName() + "." + contract.name();
        assertTrue(libs.get(name).asText().matches("[0-9a-f]{64}"));
        libs.remove(name);
        return manifest;
    }
}
