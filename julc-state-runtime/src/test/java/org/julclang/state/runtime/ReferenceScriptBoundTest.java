package org.julclang.state.runtime;

import org.julclang.clientlib.JulcScriptAdapter;
import org.julclang.core.DefaultFun;
import org.julclang.core.Program;
import org.julclang.core.Term;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

/**
 * The reference-script bound holds whatever the script: the runtime refuses an applied script over 15,000 bytes, traced
 * (it calls the Trace builtin, as every JOUST build does for its require keys) or not. There is no opt-in: a traced build
 * that the parity harnesses must evaluate past the bound is applied by the testkit's {@code EvaluationScripts}.
 */
class ReferenceScriptBoundTest {

    /** A script holding a {@code bytes}-byte constant, traced (it calls Trace) or not. */
    static String script(int bytes, boolean traced) {
        Term big = new Term.Const(org.julclang.core.Constant.byteString(new byte[bytes]));
        Term body = traced
                ? new Term.Apply(new Term.Apply(new Term.Force(new Term.Builtin(DefaultFun.Trace)), new Term.Const(org.julclang.core.Constant.string("t"))), big)
                : big;
        return JulcScriptAdapter.fromProgram(Program.plutusV3(new Term.Lam("ctx", body))).getCborHex();
    }

    static ContractSpec<Object> spec(String cborHex) {
        return new ContractSpec<>("Big", Object.class, Object.class, 2_000_000, 512, 3_600_000, false, cborHex, null);
    }

    @Test
    void anOversizedScript_isRefused_tracedOrNot() {
        for (boolean traced : new boolean[]{false, true}) {
            var e = assertThrows(JoustException.class, () -> StateContractHandle.scriptFor(spec(script(16_000, traced)), null));
            assertTrue(e.getMessage().contains("a reference script must fit"), e.getMessage());
        }
        assertNotNull(StateContractHandle.scriptFor(spec(script(1_000, false)), null));
        assertNotNull(StateContractHandle.scriptFor(spec(script(1_000, true)), null));
    }

    @Test
    void theRuntime_offersNoWayPastTheBound() {
        for (var m : StateContractHandle.class.getDeclaredMethods()) {
            if (m.getName().equals("scriptFor")) {
                assertEquals(2, m.getParameterCount(), "scriptFor takes the spec and the params only: " + m);
            }
        }
    }
}
