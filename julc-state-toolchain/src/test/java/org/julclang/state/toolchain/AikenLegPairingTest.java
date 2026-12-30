package org.julclang.state.toolchain;

import com.bloxbean.cardano.client.plutus.spec.PlutusV3Script;
import com.bloxbean.cardano.client.util.HexUtil;
import org.junit.jupiter.api.Test;

import java.nio.file.Files;

import static org.junit.jupiter.api.Assertions.*;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/**
 * #234 D65 (ADR-0026 D6): the four-way Aiken leg pairs the script it loads with the Aiken description its coverage reads
 * ({@link AikenLeg#pairedHash}) before any params or caching: a crossed script, a missing hash and a JuLC description are refused.
 */
class AikenLegPairingTest {

    static final String A = "4401020304", B = "4405060708";

    static String hash(String cborHex) throws Exception {
        return HexUtil.encodeHexString(PlutusV3Script.builder().cborHex(cborHex).build().getScriptHash());
    }

    static String description(String onchain) {
        return "{\"title\":\"X\",\"x-joust\":{" + (onchain == null ? "" : "\"onchain\":" + onchain) + "}}";
    }

    @Test
    void theDescriptionsScript_isPaired_andReturnsItsHash() throws Exception {
        String d = description("{\"backend\":\"aiken\",\"scriptHash\":\"" + hash(A) + "\"}");
        assertEquals(hash(A), AikenLeg.pairedHash("X", d, A));
    }

    @Test
    void aCrossedScript_aMissingHash_andAJulcDescription_areRefused() throws Exception {
        String d = description("{\"backend\":\"aiken\",\"scriptHash\":\"" + hash(A) + "\"}");
        var crossed = assertThrows(RuntimeException.class, () -> AikenLeg.pairedHash("X", d, B));
        assertTrue(crossed.getMessage().contains("not one build"), crossed.getMessage());
        assertThrows(RuntimeException.class, () -> AikenLeg.pairedHash("X", description("{\"backend\":\"aiken\"}"), A));
        assertThrows(RuntimeException.class, () -> AikenLeg.pairedHash("X", description(null), A));
        assertThrows(RuntimeException.class, () -> AikenLeg.pairedHash("X", "{\"title\":\"X\"}", A));
    }

    @Test
    void theBuiltDescriptions_pairWithTheirOwnScripts_andRefuseAnotherContracts() throws Exception {
        // With examples:dsl-aiken's classes (aikenLegTest): Counter2's description with its own script, then with Vault's.
        assumeTrue(AikenLeg.on(), "the Aiken leg is off (no examples:dsl-aiken classes)");
        String counter2 = cbor("Counter2"), vault = cbor("Vault");
        String d = Files.readString(AikenLeg.descriptionFile("Counter2"));
        assertEquals(hash(counter2), AikenLeg.pairedHash("Counter2", d, counter2));
        var crossed = assertThrows(RuntimeException.class, () -> AikenLeg.pairedHash("Counter2", d, vault));
        assertTrue(crossed.getMessage().contains("not one build"), crossed.getMessage());
    }

    static String cbor(String contract) throws Exception {
        return new com.fasterxml.jackson.databind.ObjectMapper().readTree(Files.readString(AikenLeg.scriptFile(contract))).get("cborHex").asText();
    }
}
