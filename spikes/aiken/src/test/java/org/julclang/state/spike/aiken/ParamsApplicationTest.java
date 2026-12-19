package org.julclang.state.spike.aiken;

import com.bloxbean.cardano.client.util.HexUtil;
import org.julclang.clientlib.JulcScriptAdapter;
import org.julclang.core.PlutusData;
import org.julclang.state.runtime.ContractSpec;
import org.julclang.state.runtime.StateContractHandle;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.util.regex.Pattern;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Deploy-time parameters (ADR-0009 D1) on an Aiken script: the runtime applies the {@code @Params} record as one Data
 * argument ({@code Program.applyParams}, StateContractHandle.scriptFor), which is what {@code aiken blueprint apply}
 * does for a validator with one parameter. The probe (src/test/resources/param-probe.ak, {@code validator param(params:
 * Params)}) was built with aiken v1.1.23 and applied with {@code aiken blueprint apply d8799f420a0b07ff} (Params {
 * admin: #"0a0b", fee: 7 }); param-probe.json holds both compiled codes and the applied hash.
 */
class ParamsApplicationTest {

    static String field(String json, String name) {
        var m = Pattern.compile("\"" + name + "\"\\s*:\\s*\"([0-9a-f]+)\"").matcher(json);
        assertTrue(m.find(), name);
        return m.group(1);
    }

    @Test
    void theRuntimeAppliesParamsAsAikenDoes() throws Exception {
        String json;
        try (var in = getClass().getResourceAsStream("/param-probe.json")) {
            json = new String(in.readAllBytes(), StandardCharsets.UTF_8);
        }
        String unapplied = AikenScripts.toCclCborHex(field(json, "unapplied"));
        PlutusData params = PlutusData.constr(0, PlutusData.bytes(new byte[]{0x0A, 0x0B}), PlutusData.integer(7));

        // The runtime's path for a described contract: scriptCborHex + params (StateContractHandle.scriptFor).
        var spec = new ContractSpec<>("Probe", null, PlutusData.class, 2_000_000L, 128, 3_600_000L, false, unapplied);
        String policy = StateContractHandle.policyIdFor(spec, params);
        String applied = HexUtil.encodeHexString(JulcScriptAdapter.fromProgram(
                JulcScriptAdapter.toProgram(unapplied).applyParams(params)).getScriptHash());
        System.out.println("[aiken spike] params: aiken " + field(json, "hash") + ", runtime " + policy);
        assertEquals(applied, policy);
        assertEquals(field(json, "hash"), policy, "aiken blueprint apply and Program.applyParams hash differently");
    }
}
