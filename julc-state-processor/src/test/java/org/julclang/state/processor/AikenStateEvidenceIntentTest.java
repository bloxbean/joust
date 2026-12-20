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

@org.junit.jupiter.api.extension.ExtendWith(AikenRawContextGate.Ran.class)
class AikenStateEvidenceIntentTest {
    static Map<String, Program> probes;

    @BeforeAll
    static void build() throws Exception {
        AikenBatchEvaluationTest.build();
        var project = AikenBatchEvaluationTest.traced.project();
        var sigs = AikenStateEvidence.transitions(project, "t/aiken/pool/transitions");
        probes = AikenStateEvidence.probes(AikenTestSupport.aiken(), project, "t/aiken/pool/transitions", "t/aiken/pool/types", sigs);
    }

    static PlutusData tx(AikenBatchEvaluationTest.Intent it, PlutusData intentDatum) {
        var b = new AikenBatchEvaluationTest.Batch(List.of(it));
        long start = IN - AikenBatchEvaluationTest.minAda;
        PlutusData cx = PlutusData.constr(0, PlutusData.bytes(BOB), PlutusData.integer(it.received()), PlutusData.integer(start),
                PlutusData.integer(FROM), PlutusData.integer(TO));
        PlutusData next = it.maxPrice() == null ? AikenStateEvidence.call(probes, "donate", START.data(), cx) : null;
        var sb = ScriptContextTestBuilder.spending(OWN, START.data()).redeemer(b.batch).validRange(b.range).signer(new PubKeyHash(ADMIN))
                .input(new TxInInfo(OWN, AikenOwnedEvaluationTest.at(POOL, ID, START.data(), IN)));
        sb.input(new TxInInfo(it.ref(), AikenOwnedEvaluationTest.at(POOL, it.id(), intentDatum, it.lovelace())));
        sb.redeemerEntry(new ScriptPurpose.Spending(it.ref()), b.redeemers.get(0));
        sb.output(next != null ? AikenOwnedEvaluationTest.at(POOL, ID, next, start + it.received() + AikenBatchEvaluationTest.minAda) : b.next);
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
        for (var it : List.of(AikenBatchEvaluationTest.donation(0, 1_500_000), AikenBatchEvaluationTest.purchase(0, 3_000_000, 2_500_000))) {
            PlutusData honest = tx(it, it.datum());
            EvalResult hj = AikenRawContextGate.evaluate(j, honest), ha = AikenRawContextGate.evaluate(a, honest);
            System.out.println("[evidence] honest intent (" + (it.maxPrice() == null ? "donate" : "buy") + "): JuLC " + hj.isSuccess() + " / Aiken " + ha.isSuccess());
            if (!(hj.isSuccess() && ha.isSuccess())) continue;
            for (var e : AikenStateEvidenceRichTest.deep(it.datum()).entrySet()) {
                vectors++;
                PlutusData tx = tx(it, e.getValue());
                boolean rj = AikenRawContextGate.evaluate(j, tx).isSuccess(), ra = AikenRawContextGate.evaluate(a, tx).isSuccess();
                if (ra && !rj) div.add(e.getKey() + " :: " + e.getValue());
                else if (ra) { accept++; System.out.println("[evidence] both accept: intent " + e.getKey()); }
                else if (rj) { aikenOnly++; System.out.println("[evidence] Aiken refuses only: intent " + e.getKey()); }
                else both++;
            }
        }
        System.out.println("[evidence] intents: " + vectors + " vectors, both refuse " + both + ", Aiken refuses only " + aikenOnly + ", both accept " + accept
                + ", Aiken accepts only " + div.size());
        div.forEach(d -> System.out.println("[evidence] DIVERGENCE " + d));
        assertEquals(List.of(), div);
    }
}
