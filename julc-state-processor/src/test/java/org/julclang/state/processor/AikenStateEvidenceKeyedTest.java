package org.julclang.state.processor;

import org.julclang.core.PlutusData;
import org.julclang.ledger.TxOut;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.julclang.state.processor.AikenKeyedEvaluationTest.*;
import static org.julclang.state.processor.AikenStateEvidence.with;

/**
 * Review R6 on #243 r2: keyed objects' datums ill-typed at every node, through both composed validators (Registry): a keyed
 * action's Holding (Upgrade on an Entry, Change on a Ballot; Fable's probe), the keyed init's shared state (Insert_cast),
 * the retiring exit (Leave) and the removing destroy (Release). Whatever Aiken's validator accepts, JuLC's must accept.
 */
@org.junit.jupiter.api.extension.ExtendWith(AikenRawContextGate.Ran.class)
class AikenStateEvidenceKeyedTest {
    @BeforeAll
    static void build() throws Exception {
        AikenKeyedEvaluationTest.build();
    }

    static PlutusData i(long x) { return PlutusData.integer(x); }

    static PlutusData set(PlutusData holding, int f1, PlutusData v1, int f2, PlutusData v2, PlutusData fallback) {
        if (holding instanceof PlutusData.ConstrData h && h.fields().size() >= 4 && h.fields().get(3) instanceof PlutusData.ConstrData v
                && v.fields().size() > Math.max(f1, f2)) {
            PlutusData nv = with(v, f1, v1);
            if (f2 >= 0) nv = with(nv, f2, v2);
            return with(h, 3, nv);
        }
        return fallback;
    }

    @Test
    void keyedHoldings() {
        var div = new ArrayList<String>();
        int vectors = 0, aikenOnlyRefuses = 0, bothRefuse = 0, bothAccept = 0;
        // Upgrade (keyed action on Entry)
        {
            PlutusData hIn = node(E_NODE, new byte[0], 0, ALICE_ENTRY);
            PlutusData hOut = node(E_NODE, new byte[0], 0, entry(NAME, ALICE, 3_000_000, 3, List.of(BOB, CAROL), 2));
            PlutusData r = PlutusData.constr(UPGRADE, i(3), ctx(ALICE, 2_000_000, NODE_ADA - minAda));
            var vs = new java.util.LinkedHashMap<String, PlutusData>();
            vs.put("honest", hIn);
            vs.putAll(AikenStateEvidenceRichTest.deep(hIn));
            for (var e : vs.entrySet()) {
                for (PlutusData out : List.of(set(e.getValue(), 2, i(3_000_000), 3, i(3), hOut), hOut)) {
                    TxOut in = at(E_TOK, e.getValue(), NODE_ADA);
                    Tx tx = nodeTx(in, r).with(t -> {
                        t.outputs.add(at(E_TOK, out, NODE_ADA + 2_000_000));
                        t.signers.add(ALICE);
                    });
                    PlutusData ctx = tx.spending(NODE, e.getValue(), r);
                    boolean j = AikenRawContextGate.evaluate(julc, ctx).isSuccess(), a = AikenRawContextGate.evaluate(aiken, ctx).isSuccess();
                    if (e.getKey().equals("honest")) assertTrue(j && a, "honest upgrade");
                    vectors++;
                    if (a && !j) div.add("Upgrade " + e.getKey() + " :: " + e.getValue());
                    else if (a) bothAccept++;
                    else if (j) aikenOnlyRefuses++;
                    else bothRefuse++;
                }
            }
        }
        // Change (keyed action on Ballot)
        {
            PlutusData hIn = node(B_NODE, new byte[0], 0, ballot(ALICE, 3));
            PlutusData hOut = node(B_NODE, new byte[0], 0, ballot(ALICE, 7));
            PlutusData r = PlutusData.constr(CHANGE, i(7));
            byte[] tok = keyId(INSTANCE, T_BALLOT, ALICE);
            var vs = new java.util.LinkedHashMap<String, PlutusData>();
            vs.put("honest", hIn);
            vs.putAll(AikenStateEvidenceRichTest.deep(hIn));
            for (var e : vs.entrySet()) {
                for (PlutusData out : List.of(set(e.getValue(), 1, i(7), -1, null, hOut), hOut)) {
                    TxOut in = at(tok, e.getValue(), minAda + 2);
                    Tx tx = nodeTx(in, r).with(t -> {
                        t.outputs.add(at(tok, out, minAda + 2));
                        t.signers.add(ALICE);
                    });
                    PlutusData ctx = tx.spending(NODE, e.getValue(), r);
                    boolean j = AikenRawContextGate.evaluate(julc, ctx).isSuccess(), a = AikenRawContextGate.evaluate(aiken, ctx).isSuccess();
                    if (e.getKey().equals("honest")) assertTrue(j && a, "honest change");
                    vectors++;
                    if (a && !j) div.add("Change " + e.getKey() + " :: " + e.getValue());
                    else if (a) bothAccept++;
                    else if (j) aikenOnlyRefuses++;
                    else bothRefuse++;
                }
            }
        }
        // Positions nobody had run (R6 on #243 r2): the keyed init's shared state (Insert_cast reads the instance state as
        // @Shared), the retiring exit (Leave) and the removing destroy (Release), each datum mutated at every node.
        record Run(String name, PlutusData ctx, boolean honest) {}
        var runs = new ArrayList<Run>();
        {
            PlutusData shared = state(true);
            var vs = new java.util.LinkedHashMap<String, PlutusData>();
            vs.put("honest", shared);
            vs.putAll(AikenStateEvidenceRichTest.deep(shared));
            for (var e : vs.entrySet()) {
                PlutusData ctx = castTx().with(t -> t.refs.set(0, new org.julclang.ledger.TxInInfo(STATE_REF, at(INSTANCE, e.getValue(), minAda))))
                        .minting(castOk());
                runs.add(new Run("Insert_cast shared " + e.getKey(), ctx, e.getKey().equals("honest")));
            }
        }
        {
            PlutusData hIn = node(B_NODE, new byte[0], 0, ballot(ALICE, 3));
            byte[] tok = keyId(INSTANCE, T_BALLOT, ALICE);
            PlutusData r = PlutusData.constr(LEAVE, ctx(ALICE, 0, 1_000_000));
            var vs = new java.util.LinkedHashMap<String, PlutusData>();
            vs.put("honest", hIn);
            vs.putAll(AikenStateEvidenceRichTest.deep(hIn));
            for (var e : vs.entrySet()) {
                TxOut in = at(tok, e.getValue(), minAda + 1_000_000);
                Tx tx = nodeTx(in, r).with(t -> {
                    t.outputs.add(at(tok, retired(B_RETIRED, new byte[0], 0, ALICE), minAda));
                    t.outputs.add(payout(ALICE, 1_000_000, NODE));
                    t.signers.add(ALICE);
                });
                runs.add(new Run("Leave (retire) " + e.getKey(), tx.spending(NODE, e.getValue(), r), e.getKey().equals("honest")));
            }
        }
        {
            Tx base = removeTx();
            TxOut honestOut = base.inputs.get(1).resolved();
            PlutusData hIn = ((org.julclang.ledger.OutputDatum.OutputDatumInline) honestOut.datum()).datum();
            var vs = new java.util.LinkedHashMap<String, PlutusData>();
            vs.put("honest", hIn);
            vs.putAll(AikenStateEvidenceRichTest.deep(hIn));
            for (var e : vs.entrySet()) {
                TxOut in = new TxOut(honestOut.address(), honestOut.value(), new org.julclang.ledger.OutputDatum.OutputDatumInline(e.getValue()),
                        java.util.Optional.empty());
                Tx tx = removeTx().with(t -> t.inputs.set(1, new org.julclang.ledger.TxInInfo(NODE, in)));
                runs.add(new Run("Release (removing destroy) " + e.getKey(), tx.spending(NODE, e.getValue(), release()), e.getKey().equals("honest")));
            }
        }
        for (Run run : runs) {
            boolean j = AikenRawContextGate.evaluate(julc, run.ctx()).isSuccess(), a = AikenRawContextGate.evaluate(aiken, run.ctx()).isSuccess();
            if (run.honest()) assertTrue(j && a, run.name());
            vectors++;
            if (a && !j) div.add(run.name());
            else if (a) bothAccept++;
            else if (j) aikenOnlyRefuses++;
            else bothRefuse++;
        }
        System.out.println("[evidence] keyed: " + vectors + " vectors, both refuse " + bothRefuse + ", Aiken refuses only " + aikenOnlyRefuses
                + ", both accept " + bothAccept + ", Aiken accepts only " + div.size());
        div.forEach(d -> System.out.println("[evidence] DIVERGENCE " + d));
        assertEquals(List.of(), div);
    }
}
