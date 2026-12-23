package org.julclang.state.toolchain;

import org.julclang.core.PlutusData;
import org.julclang.state.testkit.RawContexts;
import org.julclang.state.testkit.ScriptContexts;
import org.junit.jupiter.api.Test;

import java.math.BigInteger;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/**
 * #245 r4 (the m3b finding on rule 8 over M3): a raw edit must be built from the context it edits. One that captured a
 * constant from the context the variants were computed from (RawContexts' "a first input with ..." fronts did) carries the
 * first build's script address and policy into the other build's context, where the other validator rightly passes over
 * a UTxO at another script: a false verdict. The leg's residual check (AikenLeg.residual, and dsl-aiken's AikenLegs.leak)
 * refuses such an edited context as untranslated.
 */
class RawContextsResidualTest {
    static final byte[] A = AikenLegOwnScriptTest.A, B = AikenLegOwnScriptTest.B;

    @Test
    void everyVariant_isBuiltFromTheContextItEdits() {
        PlutusData julc = AikenLegOwnScriptTest.context(PlutusData.constr(0, PlutusData.integer(1)));
        PlutusData aiken = AikenLeg.forBuild(julc, A, B, new AikenLeg.OwnRefs(List.of(AikenLegOwnScriptTest.datumRefs())));
        AikenLeg.residual(aiken, A, "the translated context");
        var leaks = new ArrayList<String>();
        for (var v : RawContexts.variants(julc)) {
            try {
                AikenLeg.residual(v.edit().apply(aiken, RawContexts.renaming(A, B)), A, v.name());
            } catch (IllegalArgumentException e) {
                leaks.add(v.list() + ": " + v.name());
            }
        }
        assertEquals(List.of(), leaks, "edits that carried the JuLC script's hash into the Aiken context");
    }

    /**
     * #265 C190: RawContextsExtra's malformed copies (m3b's families) are built from the context they edit too. Every one
     * applied to the two-policy translated context leaves no JuLC hash in it; and the copy as it was built before (the
     * JuLC context's resolved output, captured when the variants were listed) is refused by the residual check.
     */
    @Test
    void rawContextsExtra_everyCopy_isBuiltFromTheContextItEdits() {
        PlutusData julc = AikenLegOwnScriptTest.context(PlutusData.constr(0, PlutusData.integer(1)));
        PlutusData aiken = AikenLeg.forBuild(julc, A, B, new AikenLeg.OwnRefs(List.of(AikenLegOwnScriptTest.datumRefs())));
        var leaks = new ArrayList<String>();
        int copies = 0;
        for (var v : org.julclang.state.testkit.RawContextsExtra.variants(julc)) {
            if (v.name().contains("copied") || v.name().startsWith("a first input with") || v.name().startsWith("outputs 0 ")) copies++;
            try {
                AikenLeg.residual(v.edit().apply(aiken, RawContexts.renaming(A, B)), A, v.name());
            } catch (IllegalArgumentException e) {
                leaks.add(v.list() + ": " + v.name());
            }
        }
        assertTrue(copies > 0, "the copy families are listed");
        assertEquals(List.of(), leaks, "RawContextsExtra edits that carried the JuLC script's hash into the Aiken context");
        // The old copy: the JuLC context's input 0 inserted after itself in the Aiken context, under another out-ref.
        var ins = (PlutusData.ListData) ((PlutusData.ConstrData) ((PlutusData.ConstrData) julc).fields().get(0)).fields().get(0);
        PlutusData captured = ((PlutusData.ConstrData) ins.items().get(0)).fields().get(1);
        byte[] id = new byte[32];
        java.util.Arrays.fill(id, (byte) 0xEE);
        var sc = (PlutusData.ConstrData) aiken;
        var info = (PlutusData.ConstrData) sc.fields().get(0);
        var fs = new ArrayList<>(info.fields());
        var xs = new ArrayList<>(((PlutusData.ListData) fs.get(0)).items());
        xs.add(1, PlutusData.constr(0, PlutusData.constr(0, PlutusData.bytes(id), PlutusData.integer(900)), captured));
        fs.set(0, new PlutusData.ListData(xs));
        PlutusData edited = new PlutusData.ConstrData(sc.constructorTag(), List.of(new PlutusData.ConstrData(info.constructorTag(), fs),
                sc.fields().get(1), sc.fields().get(2)));
        var e = assertThrows(IllegalArgumentException.class, () -> AikenLeg.residual(edited, A, "the edited Aiken context"));
        assertTrue(e.getMessage().startsWith("untranslated"), e.getMessage());
    }

    /** The bug reintroduced: a front built once from the JuLC context's first input, prepended to the Aiken context. */
    @Test
    void aCapturedConstant_isRefusedAsUntranslated() {
        PlutusData julc = AikenLegOwnScriptTest.context(PlutusData.constr(0, PlutusData.integer(1)));
        PlutusData aiken = AikenLeg.forBuild(julc, A, B, new AikenLeg.OwnRefs(List.of(AikenLegOwnScriptTest.datumRefs())));
        var ins = (PlutusData.ListData) ((PlutusData.ConstrData) ((PlutusData.ConstrData) julc).fields().get(0)).fields().get(0);
        PlutusData resolved = ((PlutusData.ConstrData) ins.items().get(0)).fields().get(1);   // captured from the JuLC context
        byte[] id = new byte[32];
        java.util.Arrays.fill(id, (byte) 0xEE);
        PlutusData front = PlutusData.constr(0, PlutusData.constr(0, PlutusData.bytes(id), PlutusData.integer(BigInteger.ZERO)), resolved,
                PlutusData.integer(-7));
        var sc = (PlutusData.ConstrData) aiken;
        var info = (PlutusData.ConstrData) sc.fields().get(0);
        var fs = new ArrayList<>(info.fields());
        var xs = new ArrayList<>(((PlutusData.ListData) fs.get(0)).items());
        xs.add(0, front);
        fs.set(0, new PlutusData.ListData(xs));
        PlutusData edited = new PlutusData.ConstrData(sc.constructorTag(), List.of(new PlutusData.ConstrData(info.constructorTag(), fs),
                sc.fields().get(1), sc.fields().get(2)));
        var e = assertThrows(IllegalArgumentException.class, () -> AikenLeg.residual(edited, A, "the edited Aiken context"));
        assertTrue(e.getMessage().startsWith("untranslated"), e.getMessage());
    }
}
