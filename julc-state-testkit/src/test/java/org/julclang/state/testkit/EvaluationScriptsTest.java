package org.julclang.state.testkit;

import org.julclang.clientlib.JulcScriptAdapter;
import org.julclang.core.Program;
import org.julclang.core.Term;
import org.julclang.state.runtime.ContractSpec;
import org.julclang.state.runtime.JoustException;
import org.julclang.state.runtime.StateContractHandle;
import org.junit.jupiter.api.Test;

import java.math.BigInteger;

import static org.junit.jupiter.api.Assertions.*;

/**
 * {@link EvaluationScripts}: params applied as the runtime applies them (the same script and hash under the bound), with
 * no size bound (an oversized script the runtime refuses is applied for evaluation).
 */
class EvaluationScriptsTest {

    /** A script taking one param and holding a {@code bytes}-byte constant. */
    static String script(int bytes) {
        Term big = new Term.Const(org.julclang.core.Constant.byteString(new byte[bytes]));
        return JulcScriptAdapter.fromProgram(Program.plutusV3(new Term.Lam("p", new Term.Lam("ctx", big)))).getCborHex();
    }

    static ContractSpec<Object> spec(String cborHex) {
        return new ContractSpec<>("Big", Object.class, Object.class, 2_000_000, 512, 3_600_000, false, cborHex, null);
    }

    @Test
    void underTheBound_theSameScriptAsTheRuntime() throws Exception {
        var spec = spec(script(1_000));
        var param = org.julclang.core.PlutusData.integer(BigInteger.valueOf(7));
        assertEquals(StateContractHandle.scriptFor(spec, param).getCborHex(), EvaluationScripts.forEvaluationOnly(spec, param).getCborHex());
        assertArrayEquals(StateContractHandle.scriptFor(spec, param).getScriptHash(), EvaluationScripts.forEvaluationOnly(spec, param).getScriptHash());
        assertEquals(StateContractHandle.scriptFor(spec, null).getCborHex(), EvaluationScripts.forEvaluationOnly(spec, null).getCborHex());
    }

    @Test
    void overTheBound_appliedForEvaluation_refusedByTheRuntime() {
        var spec = spec(script(16_000));
        var param = org.julclang.core.PlutusData.integer(BigInteger.ONE);
        assertThrows(JoustException.class, () -> StateContractHandle.scriptFor(spec, param));
        assertNotNull(EvaluationScripts.forEvaluationOnly(spec, param));
    }

    @Test
    void aSpecWithoutACompiledScript_isRefused() {
        assertThrows(IllegalArgumentException.class, () -> EvaluationScripts.forEvaluationOnly(spec(null), null));
    }
}
