package org.julclang.state.processor;

import org.julclang.core.PlutusData;
import org.julclang.core.Program;
import org.julclang.ledger.ScriptPurpose;
import org.julclang.ledger.TxInInfo;
import org.julclang.ledger.TxOut;
import org.julclang.vm.EvalResult;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;

/**
 * Review r3 C17 and C18 (#244): the M3 arms compute JuLC's locals in JuLC's order, strictly, before they combine them.
 * Each vector crosses two failures: one JuLC meets first (untraced), and one a lazier or reordered Aiken arm met first
 * (traced). Both validators refuse it with the same traces, in the traced builds and (where a suite has them) the default
 * builds.
 * <ul>
 *   <li>C17, an owned init: Bank's open under a paused bank, with a lower validity bound of no known constructor. JuLC's
 *   ctxOk fails before the method runs; the Aiken arm ran the method first and traced "the bank is paused".</li>
 *   <li>C17, a keyed insertion: Registry's cast while voting is closed, with its signatories not a list. JuLC computes
 *   ctxOk before the method; the Aiken arm traced "voting is closed".</li>
 *   <li>C18, a batch: the first donation spent with CancelIntent and its burn quantity a byte string, the second
 *   donation 500,000 lovelace. JuLC's step computes `burned` (and fails on the quantity) whatever `viaInBatch` says; the
 *   Aiken fold skipped it and traced "donate at least 1 ADA" on the next step.</li>
 *   <li>C18, a relink: the relinked head with a reference script and the anchor's lovelace a byte string. JuLC's relinked
 *   computes valueOk (and fails on the anchor's lovelace) whatever noRefScript says; the Aiken helper answered False.</li>
 * </ul>
 */
@org.junit.jupiter.api.extension.ExtendWith(AikenRawContextGate.Ran.class)
class AikenStrictLocalsM3Test {

    @BeforeAll
    static void build() throws Exception {
        AikenOwnedEvaluationTest.build();
        AikenKeyedEvaluationTest.build();
        AikenBatchEvaluationTest.build();
    }

    static EvalResult refusedAlike(Program julc, Program aiken, PlutusData ctx) {
        EvalResult j = AikenRawContextGate.evaluate(julc, ctx), a = AikenRawContextGate.evaluate(aiken, ctx);
        assertFalse(j.isSuccess(), "JuLC: " + j);
        assertFalse(a.isSuccess(), "Aiken: " + a);
        assertEquals(j.traces(), a.traces(), "the Aiken validator traces as the JuLC one does: " + a);
        return j;
    }

    /** Both accept {@code ctx}, with the same traces (the controls; each reaches the raw-context gate). */
    static void acceptedAlike(Program julc, Program aiken, PlutusData ctx) {
        EvalResult j = AikenRawContextGate.evaluate(julc, ctx), a = AikenRawContextGate.evaluate(aiken, ctx);
        assertEquals(true, j.isSuccess(), "JuLC: " + j);
        assertEquals(true, a.isSuccess(), "Aiken: " + a);
        assertEquals(j.traces(), a.traces());
    }

    /** {@code ctx} with its signatories not a list (I 0): JuLC's ctxOk fails reading them, untraced. */
    static PlutusData signatoriesNotAList(PlutusData ctx) {
        var info = AikenLedgerValueParityTest.txInfo(ctx);
        return AikenLedgerValueParityTest.withTxInfo(ctx, AikenLedgerValueParityTest.with(info, 8, PlutusData.integer(0)));
    }

    /** {@code ctx} with its lower validity bound's type a constructor no ledger writes (9), carrying the same time. */
    static PlutusData unknownLowerBound(PlutusData ctx) {
        var info = AikenLedgerValueParityTest.txInfo(ctx);
        var range = AikenLedgerValueParityTest.constr(info.fields().get(7));
        var lower = AikenLedgerValueParityTest.constr(range.fields().get(0));
        var type = AikenLedgerValueParityTest.constr(lower.fields().get(0));
        var bad = new PlutusData.ConstrData(9, type.fields());
        return AikenLedgerValueParityTest.withTxInfo(ctx, AikenLedgerValueParityTest.with(info, 7,
                AikenLedgerValueParityTest.with(range, 0, AikenLedgerValueParityTest.with(lower, 0, bad))));
    }

    @Test
    void anOwnedInit_checksTheContextBeforeItsMethod() {
        var ok = AikenOwnedEvaluationTest.opening(3_000_000);
        var paused = new AikenOwnedEvaluationTest.Opening(ok.redeemer(), true, true,
                List.of(AikenOwnedEvaluationTest.bank(AikenOwnedEvaluationTest.bankState(true, AikenOwnedEvaluationTest.LIMIT))), ok.out(), ok.signer());
        // Traced and default builds (#244 r4 C45: the crossed row held only in the traced build before).
        for (boolean traced : new boolean[]{true, false}) {
            Program j = traced ? AikenOwnedEvaluationTest.julc : AikenOwnedEvaluationTest.julcQuiet;
            Program a = traced ? AikenOwnedEvaluationTest.aiken : AikenOwnedEvaluationTest.aikenQuiet;
            acceptedAlike(j, a, AikenOwnedEvaluationTest.ctx(ok));
            // Each failure alone: the method's require (traced in the default build too), and the bound (untraced).
            assertEquals(List.of("the bank is paused"), refusedAlike(j, a, AikenOwnedEvaluationTest.ctx(paused)).traces());
            assertEquals(List.of(), refusedAlike(j, a, unknownLowerBound(AikenOwnedEvaluationTest.ctx(ok))).traces());
            // Crossed: JuLC's ctxOk fails first.
            assertEquals(List.of(), refusedAlike(j, a, unknownLowerBound(AikenOwnedEvaluationTest.ctx(paused))).traces());
        }
    }

    @Test
    void aKeyedInsertion_checksTheContextBeforeItsMethod() {
        var closed = AikenKeyedEvaluationTest.castTx().with(t -> {
            t.refs.clear();
            t.refs.add(new TxInInfo(AikenKeyedEvaluationTest.STATE_REF, AikenKeyedEvaluationTest.stateOut(false)));
        }).minting(AikenKeyedEvaluationTest.castOk());
        for (boolean traced : new boolean[]{true, false}) {
            Program j = traced ? AikenKeyedEvaluationTest.julc : AikenKeyedEvaluationTest.julcQuiet;
            Program a = traced ? AikenKeyedEvaluationTest.aiken : AikenKeyedEvaluationTest.aikenQuiet;
            // A require traces its message in the default build too (Require.that: trace, then error).
            assertEquals(List.of("voting is closed"), refusedAlike(j, a, closed).traces());
            // Crossed: the signatories not a list. JuLC's ctxOk reads them before the method runs (Fable's V104 row).
            assertEquals(List.of(), refusedAlike(j, a, signatoriesNotAList(closed)).traces());
        }
    }

    @Test
    void aBatchStep_computesEveryCheckBeforeTheNextStep() {
        var first = AikenBatchEvaluationTest.donation(0, 1_500_000);
        var second = AikenBatchEvaluationTest.donation(1, 500_000);
        var b = new AikenBatchEvaluationTest.Batch(List.of(first, second));
        b.redeemers.set(0, PlutusData.constr(AikenBatchEvaluationTest.CANCEL));
        PlutusData ctx = b.build();
        // The burn of the first intent's token a byte string (in the ledger's order: names ascending).
        var ids = new ArrayList<byte[]>(List.of(first.id(), second.id()));
        ids.sort(java.util.Arrays::compareUnsigned);
        var tokens = new ArrayList<PlutusData.Pair>();
        for (byte[] id : ids) {
            tokens.add(java.util.Arrays.equals(id, first.id()) ? new PlutusData.Pair(PlutusData.bytes(id), PlutusData.bytes(new byte[]{1}))
                    : AikenLedgerValueParityTest.token(id, -1));
        }
        PlutusData bad = AikenLedgerValueParityTest.withMint(ctx, AikenLedgerValueParityTest.value(
                AikenLedgerValueParityTest.policy(AikenBatchEvaluationTest.POOL, tokens.toArray(PlutusData.Pair[]::new))));
        for (boolean traced : new boolean[]{true, false}) {
            Program j = traced ? AikenBatchEvaluationTest.julc : AikenBatchEvaluationTest.julcQuiet;
            Program a = traced ? AikenBatchEvaluationTest.aiken : AikenBatchEvaluationTest.aikenQuiet;
            refusedAlike(j, a, ctx);
            assertEquals(List.of(), refusedAlike(j, a, bad).traces());
        }
    }

    @Test
    void aRelink_computesItsValueCheckWhateverItsReferenceScript() {
        var cast = AikenKeyedEvaluationTest.castTx().with(t -> {
            t.redeemers.put(new ScriptPurpose.Minting(AikenKeyedEvaluationTest.PID), AikenKeyedEvaluationTest.castOk());
            t.outputs.set(0, AikenKeyedEvaluationTest.withRefScript(t.outputs.get(0)));
        });
        PlutusData withScript = cast.minting(AikenKeyedEvaluationTest.castOk());
        // The anchor's lovelace a byte string, its token kept.
        PlutusData badAnchor = AikenKeyedEvaluationTest.withInputValue(withScript, 0, 0, AikenLedgerValueParityTest.value(
                new PlutusData.Pair(PlutusData.bytes(new byte[0]), PlutusData.map(new PlutusData.Pair(PlutusData.bytes(new byte[0]),
                        PlutusData.bytes(new byte[]{1})))),
                AikenLedgerValueParityTest.policy(AikenKeyedEvaluationTest.POLICY, AikenLedgerValueParityTest.token(AikenKeyedEvaluationTest.B_HEAD_TOK, 1))));
        for (boolean traced : new boolean[]{true, false}) {
            Program j = traced ? AikenKeyedEvaluationTest.julc : AikenKeyedEvaluationTest.julcQuiet;
            Program a = traced ? AikenKeyedEvaluationTest.aiken : AikenKeyedEvaluationTest.aikenQuiet;
            refusedAlike(j, a, withScript);
            assertEquals(List.of(), refusedAlike(j, a, badAnchor).traces());
        }
    }
}
