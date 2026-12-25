package org.julclang.state.testkit;

import org.julclang.core.PlutusData;
import org.junit.jupiter.api.Test;

import java.math.BigInteger;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/**
 * #253 r7 (2c, the coordinator's approval of the crash fix): LedgerShape judges a context holding a malformed input (a
 * one-field TxInInfo with no resolved output, as AikenGuildEvaluationTest's moves_malformedInputs inserts, or an element
 * that is no constructor) without a crash: the malformed entry holds no token to judge, so the verdict is the well-formed
 * entries' (the base is then compared as any ledger-shaped one, never excluded for it).
 */
class LedgerShapeMalformedTest {
    static final Path DIR = Path.of("src/test/resources/raw-kind");

    /** {@code ctx} with {@code element} inserted into its inputs at {@code at} (-1: last). */
    static PlutusData insertInput(PlutusData ctx, int at, PlutusData element) {
        var sc = (PlutusData.ConstrData) ctx;
        var info = (PlutusData.ConstrData) sc.fields().get(0);
        var ins = new ArrayList<>(((PlutusData.ListData) info.fields().get(0)).items());
        ins.add(at < 0 ? ins.size() : at, element);
        var fs = new ArrayList<>(info.fields());
        fs.set(0, new PlutusData.ListData(ins));
        var scf = new ArrayList<>(sc.fields());
        scf.set(0, new PlutusData.ConstrData(info.constructorTag(), fs));
        return new PlutusData.ConstrData(sc.constructorTag(), scf);
    }

    @Test
    void aOneFieldTxInInfo_isSkipped_neverACrash() {
        var d = RawKindCases.descriptions(DIR).apply("Guild");
        var held = org.julclang.ledger.Value.lovelace(BigInteger.valueOf(2_000_000)).merge(org.julclang.ledger.Value.singleton(
                new org.julclang.ledger.PolicyId(RawKindCases.OWN), new org.julclang.ledger.TokenName(RawKindCases.OBJECT), BigInteger.ONE));
        PlutusData base = RawKindCases.spend(4, held, RawKindCases.holding(0));
        var in0 = (PlutusData.ConstrData) ((PlutusData.ListData) ((PlutusData.ConstrData) ((PlutusData.ConstrData) base).fields().get(0)).fields().get(0)).items().get(0);
        // The one-field TxInInfo: another out-ref, no resolved output.
        var ref = (PlutusData.ConstrData) in0.fields().get(0);
        PlutusData oneField = new PlutusData.ConstrData(0, List.of(new PlutusData.ConstrData(ref.constructorTag(), List.of(ref.fields().get(0), PlutusData.integer(99)))));
        assertNull(LedgerShape.unmintable(d, base), "the honest base");
        for (PlutusData odd : List.of(oneField, PlutusData.integer(0))) {
            for (int at : new int[] {0, -1}) {
                PlutusData probe = insertInput(base, at, odd);
                assertDoesNotThrow(() -> LedgerShape.offLedger(d, probe), odd + " at " + at);
                assertNull(LedgerShape.unmintable(d, probe), "the malformed entry holds no token: " + odd + " at " + at);
                assertEquals(List.of(), LedgerShape.unmintableNames(d, probe));
                assertArrayEquals(RawKindCases.OWN, LedgerShape.ownPolicy(probe), "the spent input is still resolved: " + odd + " at " + at);
            }
        }
        // A token the policy cannot mint is still found beside a malformed entry.
        var bad = org.julclang.ledger.Value.lovelace(BigInteger.valueOf(2_000_000)).merge(org.julclang.ledger.Value.singleton(
                new org.julclang.ledger.PolicyId(RawKindCases.OWN), new org.julclang.ledger.TokenName(StateHarness.fill(5, 0x77)), BigInteger.ONE));
        PlutusData unmintable = insertInput(RawKindCases.spend(4, bad, RawKindCases.holding(0)), -1, oneField);
        assertNotNull(LedgerShape.unmintable(d, unmintable), "an unmintable token beside a malformed entry");
    }
}
