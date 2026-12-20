package org.julclang.state.processor;

import org.julclang.core.PlutusData;
import org.julclang.core.Program;
import org.julclang.ledger.Address;
import org.julclang.ledger.Credential;
import org.julclang.ledger.OutputDatum;
import org.julclang.ledger.PubKeyHash;
import org.julclang.ledger.ScriptHash;
import org.julclang.ledger.TxId;
import org.julclang.ledger.TxInInfo;
import org.julclang.ledger.TxOut;
import org.julclang.ledger.TxOutRef;
import org.julclang.ledger.Value;
import org.julclang.testkit.ScriptContextTestBuilder;
import org.julclang.vm.EvalResult;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.math.BigInteger;
import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * Review r3 C14 (#244): JuLC's lookups start from a strict local before their loop, and the Aiken validator reads the same
 * element first.
 * <ul>
 *   <li>{@code spentOutput}/{@code keyedInput}: {@code TxOut hit = inputs.head().resolved()}. A first input without its
 *   output fails there, whatever input the lookup then finds (purposes.spent_output: a migration's prior state, a keyed
 *   insertion's or removal's neighbours).</li>
 *   <li>{@code sharedState}, {@code admittedBy_T}, {@code arrivingValue_T}: {@code TxOut hit = tx.outputs().head()}. A
 *   transaction without outputs fails there (objects.shared_state, admitted_by, arriving_value): Studio's {@code Seat.tip}
 *   pays nothing when nothing was received and its seat holds no lovelace, so it is accepted with one unrelated output and
 *   refused by both without any.</li>
 * </ul>
 * Before, the Aiken validator folded from {@code None} and accepted those contexts (an I2 acceptance).
 */
@org.junit.jupiter.api.extension.ExtendWith(AikenRawContextGate.Ran.class)
class AikenStrictFirstReadsTest {

    static AikenDslDifferential.Built studio;

    @BeforeAll
    static void build() throws Exception {
        AikenMigrationEvaluationTest.build();
        AikenKeyedEvaluationTest.build();
        studio = AikenDslDifferential.build(AikenDslDifferential.example("Studio"), List.of("org.julclang.state.examples.dsl.Studio"));
    }

    static EvalResult same(Program julc, Program aiken, PlutusData params, PlutusData ctx, boolean accepted) {
        EvalResult j = params == null ? AikenRawContextGate.evaluate(julc, ctx) : AikenRawContextGate.evaluate(julc, params, ctx);
        EvalResult a = params == null ? AikenRawContextGate.evaluate(aiken, ctx) : AikenRawContextGate.evaluate(aiken, params, ctx);
        assertEquals(accepted, j.isSuccess(), "JuLC: " + j);
        assertEquals(accepted, a.isSuccess(), "Aiken: " + a);
        assertEquals(j.traces(), a.traces(), "the Aiken validator traces as the JuLC one does: " + a);
        return j;
    }

    // ------------------------------------------------------------------ inputs.head().resolved()

    @Test
    void aMigrationsPriorState_readsTheFirstInputsOutputFirst() {
        PlutusData ok = AikenMigrationEvaluationTest.adopt(AikenMigrationEvaluationTest.adoptRedeemer(5, AikenMigrationEvaluationTest.ADMIN),
                AikenMigrationEvaluationTest.prior(AikenMigrationEvaluationTest.elderState(AikenMigrationEvaluationTest.HEIR, 3)), 1, -1,
                AikenMigrationEvaluationTest.adopted(AikenMigrationEvaluationTest.heirState(AikenMigrationEvaluationTest.ADMIN, 3, 5),
                        AikenMigrationEvaluationTest.IN), AikenMigrationEvaluationTest.ADMIN);
        PlutusData params = AikenMigrationEvaluationTest.heirParams(1);
        Program j = AikenMigrationEvaluationTest.heirJulc, a = AikenMigrationEvaluationTest.heirAiken;
        same(j, a, params, ok, true);
        // A first input with its out-ref only (another than the prior state's): JuLC fails reading its output.
        same(j, a, params, AikenKeyedEvaluationTest.insertInput(ok, 0, 0, AikenKeyedEvaluationTest.oneField(ok)), false);
    }

    @Test
    void aKeyedInsertionsAndRemovalsNeighbours_readTheFirstInputsOutputFirst() {
        Program j = AikenKeyedEvaluationTest.julc, a = AikenKeyedEvaluationTest.aiken;
        PlutusData cast = AikenKeyedEvaluationTest.castTx().minting(AikenKeyedEvaluationTest.castOk());
        same(j, a, null, cast, true);
        same(j, a, null, AikenKeyedEvaluationTest.insertInput(cast, 0, 0, AikenKeyedEvaluationTest.oneField(cast)), false);
        PlutusData rm = AikenKeyedEvaluationTest.removeTx().minting(AikenKeyedEvaluationTest.remove(AikenKeyedEvaluationTest.ANCHOR,
                AikenKeyedEvaluationTest.NODE));
        same(j, a, null, rm, true);
        same(j, a, null, AikenKeyedEvaluationTest.insertInput(rm, 0, 0, AikenKeyedEvaluationTest.oneField(rm)), false);
    }

    // ------------------------------------------------------------------ tx.outputs().head()

    static final byte[] POLICY = AikenEvaluationOrderTest.fill(28, 0x5D);
    static final byte[] HOST = AikenEvaluationOrderTest.fill(28, 0x0A);
    static final byte[] ALICE = AikenEvaluationOrderTest.fill(28, 0x0C);
    static final byte[] INSTANCE = AikenEvaluationOrderTest.fill(32, 0x1D);
    static final TxOutRef STUDIO_REF = new TxOutRef(new TxId(AikenEvaluationOrderTest.fill(32, 0x2B)), BigInteger.ZERO);
    static final TxOutRef SEAT_REF = new TxOutRef(new TxId(AikenEvaluationOrderTest.fill(32, 0x3C)), BigInteger.ZERO);
    static final TxOutRef SEED = new TxOutRef(new TxId(AikenEvaluationOrderTest.fill(32, 0x5E)), BigInteger.ONE);
    /** Studio's Calls: SetOpen, Change, Raise, Release, Leave, Surrender, Tip. */
    static final int TIP = 6;

    static Address script() {
        return new Address(new Credential.ScriptCredential(new ScriptHash(POLICY)), Optional.empty());
    }

    static TxOut at(byte[] name, PlutusData datum, long lovelace) {
        return new TxOut(script(), Value.lovelace(BigInteger.valueOf(lovelace)).merge(AikenOwnedEvaluationTest.token(POLICY, name, 1)),
                new OutputDatum.OutputDatumInline(datum), Optional.empty());
    }

    /** Seat.tip of a seat holding no lovelace, nothing received: it pays the host nothing; {@code outputs} as given. */
    static PlutusData tip(TxOut... outputs) {
        byte[] seat = AikenOwnedEvaluationTest.objectId(SEED);
        PlutusData held = PlutusData.constr(0, PlutusData.bytes(INSTANCE), PlutusData.constr(0, PlutusData.bytes(ALICE), PlutusData.integer(1)));
        PlutusData state = PlutusData.constr(0, PlutusData.bytes(HOST), PlutusData.constr(1), PlutusData.integer(2_000_000));
        var sb = ScriptContextTestBuilder.spending(SEAT_REF, held).redeemer(PlutusData.constr(TIP, AikenOwnedEvaluationTest.ctx(ALICE, 0, 0)))
                .validRange(AikenOwnedEvaluationTest.window())
                .input(new TxInInfo(SEAT_REF, at(seat, held, 0)))
                .referenceInput(new TxInInfo(STUDIO_REF, at(INSTANCE, state, 2_000_000)))
                .mint(AikenOwnedEvaluationTest.token(POLICY, seat, -1))
                .signer(new PubKeyHash(ALICE));
        for (TxOut o : outputs) sb.output(o);
        return sb.buildPlutusData();
    }

    @Test
    void aSharedRead_readsTheFirstOutputFirst() {
        Program j = studio.julc("Studio"), a = studio.aiken("Studio");
        TxOut change = new TxOut(new Address(new Credential.PubKeyCredential(new PubKeyHash(ALICE)), Optional.empty()),
                Value.lovelace(BigInteger.valueOf(2_000_000)), new OutputDatum.NoOutputDatum(), Optional.empty());
        same(j, a, null, tip(change), true);
        same(j, a, null, tip(), false);
    }
}
