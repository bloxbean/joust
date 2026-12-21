package org.julclang.state.processor;

import org.julclang.core.PlutusData;
import org.julclang.core.Program;
import org.julclang.ledger.ScriptPurpose;
import org.julclang.ledger.TxOut;
import org.julclang.vm.EvalResult;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * Review r3 C16 (#244): the spend dispatch counts every constructor it emits, Link included. A contract whose only spend
 * method is one keyed type's retiring destroy has two Calls constructors (Leave, Link): the generator emitted the direct
 * arm without a {@code when} and a standalone {@code Link ->} clause beside it, which does not compile. This contract is
 * Registry's Ballot alone (examples' Registry less everything else, the same layouts and type id), built by both
 * backends; the Aiken build is {@code aiken build -D}. Both spends, the retiring Leave and the Link of the head an
 * insertion relinks, are accepted by both validators, and refused by both without a signature or the insertion.
 */
@org.junit.jupiter.api.extension.ExtendWith(AikenRawContextGate.Ran.class)
class AikenKeyedSingleSpendTest {

    static final String LONE = """
            jsc 1
            package t.m3

            contract Registry(maxDatumBytes = 384) {
              state { admin: Key, isOpen: Bool }

              owned Ballot keyed by voter (signed, maxKeyBytes = 28) { voter: Key, choice: Int }

              init() {
                return { admin: caller, isOpen: true }
              }

              owned init Ballot.cast(registry: shared, voter: Key, choice: Int) {
                require(registry.isOpen, "voting is closed")
                require(choice >= 0 && choice < 10, "choose 0 to 9")
                return { voter, choice }
              }

              owned destroy Ballot.leave() only voter retire {
                pay(voter, balance)
              }
            }
            """;

    /** Calls: Leave 0, Link 1. */
    static final int LEAVE = 0, LINK = 1;

    static AikenDslDifferential.Built built;
    static Program julc, aiken;

    @BeforeAll
    static void build() throws Exception {
        AikenKeyedEvaluationTest.build();
        built = AikenDslDifferential.build(Map.of("t/m3/Registry.jsc", LONE), List.of("t.m3.Registry"));
        julc = built.julc("Registry");
        aiken = built.aiken("Registry");
        assertEquals(AikenKeyedEvaluationTest.minAda, built.irs().get("Registry").minAda(), "Registry's layouts, so its fixtures apply");
    }

    static EvalResult same(PlutusData ctx, boolean accepted) {
        EvalResult j = AikenRawContextGate.evaluate(julc, ctx), a = AikenRawContextGate.evaluate(aiken, ctx);
        assertEquals(accepted, j.isSuccess(), "JuLC: " + j);
        assertEquals(accepted, a.isSuccess(), "Aiken: " + a);
        assertEquals(j.traces(), a.traces(), "the Aiken validator traces as the JuLC one does: " + a);
        return j;
    }

    @Test
    void leave_retiresTheBallot() {
        long minAda = AikenKeyedEvaluationTest.minAda;
        byte[] alice = AikenKeyedEvaluationTest.ALICE;
        TxOut in = AikenKeyedEvaluationTest.ballotIn(minAda + 1_000_000);
        PlutusData r = PlutusData.constr(LEAVE, AikenKeyedEvaluationTest.ctx(alice, 0, 1_000_000));
        byte[] tok = AikenKeyedEvaluationTest.keyId(AikenKeyedEvaluationTest.INSTANCE, AikenKeyedEvaluationTest.T_BALLOT, alice);
        var ok = AikenKeyedEvaluationTest.nodeTx(in, r).with(t -> {
            t.outputs.add(AikenKeyedEvaluationTest.at(tok, AikenKeyedEvaluationTest.retired(AikenKeyedEvaluationTest.B_RETIRED, new byte[0], 0,
                    alice), minAda));
            t.outputs.add(AikenKeyedEvaluationTest.payout(alice, 1_000_000, AikenKeyedEvaluationTest.NODE));
            t.signers.add(alice);
        });
        same(AikenKeyedEvaluationTest.spend(ok, in, r), true);
        EvalResult j = same(AikenKeyedEvaluationTest.spend(ok.with(t -> t.signers.clear()), in, r), false);
        assertEquals(List.of("Leave: signed_voter"), j.traces());
    }

    @Test
    void link_relinksTheHeadForAnInsertion() {
        var cast = AikenKeyedEvaluationTest.castTx().with(t -> t.redeemers.put(new ScriptPurpose.Spending(AikenKeyedEvaluationTest.ANCHOR),
                PlutusData.constr(LINK)));
        TxOut head = cast.inputs.get(0).resolved();
        var withRd = cast.with(t -> t.redeemers.put(new ScriptPurpose.Minting(AikenKeyedEvaluationTest.PID), AikenKeyedEvaluationTest.castOk()));
        same(AikenKeyedEvaluationTest.spendAt(AikenKeyedEvaluationTest.ANCHOR, withRd, head, PlutusData.constr(LINK)), true);
        same(AikenKeyedEvaluationTest.spendAt(AikenKeyedEvaluationTest.ANCHOR, cast, head, PlutusData.constr(LINK)), false);
        // The insertion itself, on the minting side.
        same(cast.minting(AikenKeyedEvaluationTest.castOk()), true);
    }
}
