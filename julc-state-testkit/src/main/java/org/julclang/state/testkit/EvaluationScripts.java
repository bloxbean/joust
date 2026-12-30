package org.julclang.state.testkit;

import com.bloxbean.cardano.client.plutus.spec.PlutusV3Script;
import org.julclang.clientlib.JulcScriptAdapter;
import org.julclang.clientlib.PlutusDataAdapter;
import org.julclang.core.PlutusData;
import org.julclang.state.runtime.ContractSpec;
import org.julclang.state.runtime.ValidatorScripts;

/**
 * Test-only: a compiled script with its params applied, <b>for evaluation only</b>, never for deployment.
 *
 * <p>The runtime's {@code StateContractHandle.scriptFor} refuses any applied script over the reference-script bound
 * (15,000 bytes), always. A traced (debug) build of a contract can exceed that bound and still has to be evaluated by the
 * parity and mutation harnesses (ADR-0026 D10). This helper applies the params as the runtime does, without the bound. It
 * lives in the testkit, so no deploy path can reach it, and its callers use it only for traced builds: a default build is
 * still applied through the runtime and held to the bound.
 */
public final class EvaluationScripts {
    private EvaluationScripts() {}

    /**
     * {@code spec}'s script with {@code params} applied (null: none), as {@code StateContractHandle.scriptFor} applies them
     * (a compiled script in the spec, else the script beside the validator class), but with no size bound. For evaluating a
     * traced build only.
     */
    public static PlutusV3Script forEvaluationOnly(ContractSpec<?> spec, Object params) {
        if (spec.scriptCborHex() != null) {
            if (params == null) return PlutusV3Script.builder().cborHex(spec.scriptCborHex()).build();
            PlutusData data = params instanceof PlutusData d ? d : PlutusDataAdapter.fromClientLib(PlutusDataAdapter.convert(params));
            return JulcScriptAdapter.fromProgram(JulcScriptAdapter.toProgram(spec.scriptCborHex()).applyParams(data));
        }
        return params == null ? ValidatorScripts.load(spec.validatorClass())
                : ValidatorScripts.load(spec.validatorClass(), PlutusDataAdapter.convert(params));
    }
}
