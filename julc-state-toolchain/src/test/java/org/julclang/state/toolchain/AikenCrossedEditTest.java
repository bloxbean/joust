package org.julclang.state.toolchain;

import org.julclang.state.testkit.RawContextsExtra;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * #262 r9 (after #253 r8 F70's merge): the crossed case of D12 class 2 ({@link AikenLeg#CROSSED_EDIT}) takes both of F70's
 * spent-input twin labels. The merge had left it matching only "(the spent input only)", so the twins F70 relabelled
 * "(the spent input and its datum argument)" silently left the crossed case.
 */
class AikenCrossedEditTest {

    @Test
    void theCrossedCase_takesBothF70TwinLabels_andTheFieldFamily() {
        for (String twin : new String[]{RawContextsExtra.SPENT_ONLY, RawContextsExtra.SPENT_AND_ARGUMENT}) {
            String name = "inputs 0: resolved datum inner constructor 1 (" + twin + ")";
            assertTrue(AikenLeg.CROSSED_EDIT.matcher(name).matches(), name);
        }
        assertTrue(AikenLeg.CROSSED_EDIT.matcher("inputs 3: resolved datum field replaced by its fields under constructor 1").matches());
    }

    @Test
    void theCrossedCase_takesNothingElse() {
        for (String name : new String[]{
                "inputs 0: resolved datum inner constructor 1",                                    // the carried family (no twin label)
                "inputs 0: resolved datum inner constructor 2 (" + RawContextsExtra.SPENT_ONLY + ")",   // constructor 1 only
                "inputs 0: resolved datum inner constructor 1 (the spent input)",
                "inputs 0: resolved datum inner constructor 1 (" + RawContextsExtra.SPENT_AND_ARGUMENT + ") ",
                "outputs 0: resolved datum inner constructor 1 (" + RawContextsExtra.SPENT_ONLY + ")"}) {
            assertFalse(AikenLeg.CROSSED_EDIT.matcher(name).matches(), name);
        }
    }
}
