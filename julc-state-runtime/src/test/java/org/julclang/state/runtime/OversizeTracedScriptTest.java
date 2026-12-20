package org.julclang.state.runtime;

import org.julclang.clientlib.JulcScriptAdapter;
import org.julclang.core.DefaultFun;
import org.julclang.core.Program;
import org.julclang.core.Term;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

/**
 * The reference-script bound and its test-only opt-in ({@code allowOversizeTracedScripts}, ADR-0026 D10): the default
 * refuses a script over 15,000 bytes; the opt-in lets only a traced build (one calling the Trace builtin) past the bound,
 * and refuses an untraced script outright, oversized or not.
 */
class OversizeTracedScriptTest {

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
    void theDefault_refusesAnOversizedScript_tracedOrNot() {
        for (boolean traced : new boolean[]{false, true}) {
            var e = assertThrows(JoustException.class, () -> StateContractHandle.scriptFor(spec(script(16_000, traced)), null));
            assertTrue(e.getMessage().contains("a reference script must fit"), e.getMessage());
        }
        assertNotNull(StateContractHandle.scriptFor(spec(script(1_000, false)), null));
    }

    @Test
    void theOptIn_refusesAnUntracedScript_oversizedOrNot() {
        for (int bytes : new int[]{1_000, 16_000}) {
            var e = assertThrows(JoustException.class, () -> StateContractHandle.scriptFor(spec(script(bytes, false)), null, true));
            assertTrue(e.getMessage().contains("allowOversizeTracedScripts is for traced"), e.getMessage());
        }
    }

    @Test
    void theOptIn_letsOnlyATracedBuildPastTheBound() {
        assertNotNull(StateContractHandle.scriptFor(spec(script(16_000, true)), null, true));
        assertTrue(StateContractHandle.traced(script(10, true)));
        assertFalse(StateContractHandle.traced(script(10, false)));
    }
}
