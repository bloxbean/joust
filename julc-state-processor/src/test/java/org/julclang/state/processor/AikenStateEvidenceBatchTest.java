package org.julclang.state.processor;

import org.julclang.core.PlutusData;
import org.julclang.core.Program;
import org.julclang.ledger.PubKeyHash;
import org.julclang.ledger.ScriptPurpose;
import org.julclang.ledger.TxInInfo;
import org.julclang.ledger.TxOut;
import org.julclang.testkit.ScriptContextTestBuilder;
import org.julclang.vm.EvalResult;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.math.BigInteger;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.julclang.state.processor.AikenBatchEvaluationTest.ADMIN;
import static org.julclang.state.processor.AikenBatchEvaluationTest.BOB;
import static org.julclang.state.processor.AikenBatchEvaluationTest.FROM;
import static org.julclang.state.processor.AikenBatchEvaluationTest.ID;
import static org.julclang.state.processor.AikenBatchEvaluationTest.IN;
import static org.julclang.state.processor.AikenBatchEvaluationTest.OWN;
import static org.julclang.state.processor.AikenBatchEvaluationTest.POOL;
import static org.julclang.state.processor.AikenBatchEvaluationTest.START;
import static org.julclang.state.processor.AikenBatchEvaluationTest.TO;

/**
 * Review C1 on #243 (Codex), the batched half: a batch's instance state ill-typed (each vector of the evidence generator)
 * while its intent is honest, against the composed validators of examples/pool's Pool (m3b's fixture). The continuing
 * state is the one the Aiken transition {@code donate} computes for the ill-typed state, so only the validator's own
 * checks (its {@code expect current: State} first) can refuse. Whatever Aiken's validator accepts, JuLC's must accept.
 */
@org.junit.jupiter.api.extension.ExtendWith(AikenRawContextGate.Ran.class)
class AikenStateEvidenceBatchTest {

    static Map<String, Program> probes;

    @BeforeAll
    static void build() throws Exception {
        AikenBatchEvaluationTest.build();
        var project = AikenBatchEvaluationTest.traced.project();
        var sigs = AikenStateEvidence.transitions(project, "t/aiken/pool/transitions");
        probes = AikenStateEvidence.probes(AikenTestSupport.aiken(), project, "t/aiken/pool/transitions", "t/aiken/pool/types", sigs);
    }

    static PlutusData tx(PlutusData state) {
        var it = AikenBatchEvaluationTest.donation(0, 1_500_000);
        var b = new AikenBatchEvaluationTest.Batch(List.of(it));
        long start = IN - AikenBatchEvaluationTest.minAda;
        PlutusData cx = PlutusData.constr(0, PlutusData.bytes(BOB), PlutusData.integer(it.received()), PlutusData.integer(start),
                PlutusData.integer(FROM), PlutusData.integer(TO));
        PlutusData next = AikenStateEvidence.call(probes, "donate", state, cx);
        PlutusData honestNext = AikenStateEvidence.call(probes, "donate", START.data(), cx);
        var sb = ScriptContextTestBuilder.spending(OWN, state).redeemer(b.batch).validRange(b.range).signer(new PubKeyHash(ADMIN))
                .input(new TxInInfo(OWN, AikenOwnedEvaluationTest.at(POOL, ID, state, IN)));
        sb.input(new TxInInfo(it.ref(), it.out()));
        sb.redeemerEntry(new ScriptPurpose.Spending(it.ref()), b.redeemers.get(0));
        sb.output(AikenOwnedEvaluationTest.at(POOL, ID, next != null ? next : honestNext, start + it.received() + AikenBatchEvaluationTest.minAda));
        for (TxOut o : b.refunds) sb.output(o);
        sb.mint(b.mint);
        return sb.buildPlutusData();
    }

    @Test
    void anIllTypedBatchInstanceState_isAcceptedByTheComposedAikenValidatorOnlyWhereJulcsAccepts() {
        Program j = AikenBatchEvaluationTest.julc, a = AikenBatchEvaluationTest.aiken;
        PlutusData honest = tx(START.data());
        EvalResult hj = AikenRawContextGate.evaluate(j, honest), ha = AikenRawContextGate.evaluate(a, honest);
        assertTrue(hj.isSuccess() && ha.isSuccess(), "the honest batch: JuLC " + hj + " / Aiken " + ha);
        var t = new AikenStateEvidence.Tally();
        var divergences = new ArrayList<String>();
        long start = IN - AikenBatchEvaluationTest.minAda;
        for (var e : AikenStateEvidence.illTyped(START.data()).entrySet()) {
            t.vectors++;
            PlutusData cx = PlutusData.constr(0, PlutusData.bytes(BOB), PlutusData.integer(1_500_000), PlutusData.integer(start),
                    PlutusData.integer(FROM), PlutusData.integer(TO));
            boolean alone = AikenStateEvidence.call(probes, "donate", e.getValue(), cx) != null;
            if (alone) t.transitionAccepts++;
            PlutusData tx = tx(e.getValue());
            boolean rj = AikenRawContextGate.evaluate(j, tx).isSuccess(), ra = AikenRawContextGate.evaluate(a, tx).isSuccess();
            if (alone && !ra) t.refusedAtEntry++;
            if (!ra && !rj) t.bothRefuse++;
            else if (!ra) t.aikenRefusesOnly++;
            else if (rj) {
                t.bothAccept++;
                System.out.println("[evidence] both accept: Pool batch, " + e.getKey());
            } else {
                t.aikenAcceptsOnly++;
                divergences.add("Pool batch (donate), " + e.getKey());
            }
        }
        System.out.println("[evidence] batched (Pool, m3b fixture): " + t.vectors + " vectors\n" + AikenStateEvidence.HEADER + "\n"
                + t.row("Pool batch: the instance state (C1, batched donate)"));
        assertEquals(List.of(), divergences);
        assertTrue(t.transitionAccepts > 0 && t.refusedAtEntry == t.transitionAccepts - t.bothAccept, t.row("Pool"));
    }
}
