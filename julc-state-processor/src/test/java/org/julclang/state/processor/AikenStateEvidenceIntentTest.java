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

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.julclang.state.processor.AikenBatchEvaluationTest.ADMIN;
import static org.julclang.state.processor.AikenBatchEvaluationTest.ID;
import static org.julclang.state.processor.AikenBatchEvaluationTest.IN;
import static org.julclang.state.processor.AikenBatchEvaluationTest.OWN;
import static org.julclang.state.processor.AikenBatchEvaluationTest.POOL;
import static org.julclang.state.processor.AikenBatchEvaluationTest.START;

@org.junit.jupiter.api.extension.ExtendWith(AikenRawContextGate.Ran.class)
class AikenStateEvidenceIntentTest {

    @BeforeAll
    static void build() throws Exception {
        AikenBatchEvaluationTest.build();
    }

    /**
     * The batch of the one intent {@code it}, whose input carries {@code intentDatum}. The continuing state, the refund and the
     * change are the hand-written {@link AikenBatchEvaluationTest#apply} (review r3 C21: never computed by the Aiken code
     * under test).
     */
    static PlutusData tx(AikenBatchEvaluationTest.Intent it, PlutusData intentDatum) {
        var b = new AikenBatchEvaluationTest.Batch(List.of(it));
        var sb = ScriptContextTestBuilder.spending(OWN, START.data()).redeemer(b.batch).validRange(b.range).signer(new PubKeyHash(ADMIN))
                .input(new TxInInfo(OWN, AikenOwnedEvaluationTest.at(POOL, ID, START.data(), IN)));
        sb.input(new TxInInfo(it.ref(), AikenOwnedEvaluationTest.at(POOL, it.id(), intentDatum, it.lovelace())));
        sb.redeemerEntry(new ScriptPurpose.Spending(it.ref()), b.redeemers.get(0));
        sb.output(b.next);
        for (TxOut o : b.refunds) sb.output(o);
        for (TxOut o : b.changes) if (o != null) sb.output(o);
        sb.mint(b.mint);
        return sb.buildPlutusData();
    }

    @Test
    void intents() {
        Program j = AikenBatchEvaluationTest.julc, a = AikenBatchEvaluationTest.aiken;
        var div = new ArrayList<String>();
        int vectors = 0, both = 0, aikenOnly = 0, accept = 0;
        // Review r3 C21: an accepted baseline for each call (the purchase pays 6 ADA at most 5 ADA for the price of 3 ADA, its
        // change 3 ADA); each must be accepted by both, and each must have mutations.
        for (var it : List.of(AikenBatchEvaluationTest.donation(0, 1_500_000), AikenBatchEvaluationTest.purchase(0, 6_000_000, 5_000_000))) {
            String call = it.maxPrice() == null ? "donate" : "buy";
            PlutusData honest = tx(it, it.datum());
            EvalResult hj = AikenRawContextGate.evaluate(j, honest), ha = AikenRawContextGate.evaluate(a, honest);
            System.out.println("[evidence] honest intent (" + call + "): JuLC " + hj.isSuccess() + " / Aiken " + ha.isSuccess());
            assertTrue(hj.isSuccess(), call + ": JuLC accepts the baseline: " + hj);
            assertTrue(ha.isSuccess(), call + ": Aiken accepts the baseline: " + ha);
            assertEquals(hj.traces(), ha.traces(), call);
            int mine = 0;
            for (var e : AikenStateEvidenceRichTest.deep(it.datum()).entrySet()) {
                vectors++;
                mine++;
                PlutusData tx = tx(it, e.getValue());
                boolean rj = AikenRawContextGate.evaluate(j, tx).isSuccess(), ra = AikenRawContextGate.evaluate(a, tx).isSuccess();
                if (ra && !rj) div.add(call + ": " + e.getKey() + " :: " + e.getValue());
                else if (ra) { accept++; System.out.println("[evidence] both accept: " + call + " intent " + e.getKey()); }
                else if (rj) { aikenOnly++; System.out.println("[evidence] Aiken refuses only: " + call + " intent " + e.getKey()); }
                else both++;
            }
            System.out.println("[evidence] " + call + ": " + mine + " vectors");
            assertTrue(mine > 0, call + ": no mutation of the intent's datum");
        }
        System.out.println("[evidence] intents: " + vectors + " vectors, both refuse " + both + ", Aiken refuses only " + aikenOnly + ", both accept " + accept
                + ", Aiken accepts only " + div.size());
        div.forEach(d -> System.out.println("[evidence] DIVERGENCE " + d));
        assertEquals(List.of(), div);
    }
}
