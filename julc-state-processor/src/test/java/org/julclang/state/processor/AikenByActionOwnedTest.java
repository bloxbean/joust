package org.julclang.state.processor;

import org.julclang.core.PlutusData;
import org.julclang.core.Program;
import org.julclang.ledger.PolicyId;
import org.julclang.ledger.PubKeyHash;
import org.julclang.ledger.ScriptPurpose;
import org.julclang.ledger.TxId;
import org.julclang.ledger.TxInInfo;
import org.julclang.ledger.TxOutRef;
import org.julclang.state.processor.ir.TransitionIR;
import org.julclang.testkit.ScriptContextTestBuilder;
import org.julclang.vm.EvalResult;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.math.BigInteger;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.TreeSet;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Review r3 C12 (#244, Codex): the mint redeemer ByAction names a state input spent with a method that may mint, and JuLC's
 * byAction lists every Calls constructor whose method mints, owned spend transitions included, in Calls order. Two
 * {@code .jsc} contracts built by both backends:
 * <ul>
 *   <li>Badges: only an owned action mints (owned-only);</li>
 *   <li>Prizes: an instance action and an owned action mint (mixed).</li>
 * </ul>
 * Each runs a ByAction mint whose named input (an object token at the state address) is spent with each Calls tag in turn,
 * 0 to past the last: the same verdict and traces from both, the minting methods' tags accepted, every other tag (a
 * non-minting owned action or destroy, a non-minting instance action, a tag past the last: the negative controls) refused.
 */
@org.junit.jupiter.api.extension.ExtendWith(AikenRawContextGate.Ran.class)
class AikenByActionOwnedTest {

    static final String BADGES = """
            jsc 1
            package t.m3

            contract Badges(maxDatumBytes = 256, assetSlots = 2) {
              state { admin: Key }

              owned Card { holder: Key, n: Int }

              init() {
                return { admin: caller }
              }

              action rename(next: Key) only admin {
                return { admin: next }
              }

              owned init Card.make() {
                return { holder: caller, n: 0 }
              }

              owned action Card.stamp() only holder {
                mint(#6261646765, 1)
                return { ...state, n: n + 1 }
              }

              owned action Card.touch() only holder {
                return state
              }

              owned destroy Card.drop() only holder {
                pay(holder, balance)
              }
            }
            """;

    static final String PRIZES = """
            jsc 1
            package t.m3

            contract Prizes(maxDatumBytes = 256, assetSlots = 2) {
              state { admin: Key }

              owned Card { holder: Key, n: Int }

              init() {
                return { admin: caller }
              }

              action award() only admin {
                mint(#7072697a65, 1)
                return state
              }


              owned init Card.make() {
                return { holder: caller, n: 0 }
              }

              owned action Card.stamp() only holder {
                mint(#6261646765, 1)
                return { ...state, n: n + 1 }
              }

              owned action Card.touch() only holder {
                return state
              }

              owned destroy Card.drop() only holder {
                pay(holder, balance)
              }
            }
            """;

    static AikenDslDifferential.Built built;

    @BeforeAll
    static void build() throws Exception {
        var s = new LinkedHashMap<String, String>();
        s.put("t/m3/Badges.jsc", BADGES);
        s.put("t/m3/Prizes.jsc", PRIZES);
        built = AikenDslDifferential.build(s, List.of("t.m3.Badges", "t.m3.Prizes"));
    }

    static final byte[] POLICY = AikenEvaluationOrderTest.fill(28, 0xB7);
    static final byte[] ADMIN = AikenEvaluationOrderTest.fill(28, 0x0A);
    static final TxOutRef BY = new TxOutRef(new TxId(AikenEvaluationOrderTest.fill(32, 0xB1)), BigInteger.ZERO);

    /**
     * The Calls tags of the methods named {@code minting} (written by hand, not read from the IR's mint flags), in JuLC's Calls
     * order: the spend transitions, then the owned spend transitions.
     */
    static TreeSet<Integer> tagsOf(String contract, java.util.Set<String> minting) {
        var ir = built.irs().get(contract);
        var order = new ArrayList<TransitionIR>(ir.spendTransitions());
        order.addAll(ir.ownedSpendTransitions());
        var out = new TreeSet<Integer>();
        for (int k = 0; k < order.size(); k++) if (minting.contains(order.get(k).method())) out.add(k);
        assertEquals(minting.size(), out.size(), contract + ": " + order.stream().map(TransitionIR::method).toList());
        return out;
    }

    /** A ByAction mint naming {@code BY}: an object token at the state address, spent with Calls tag {@code tag}. */
    static PlutusData byAction(int byActionTag, int tag) {
        byte[] object = AikenOwnedEvaluationTest.objectId(BY);
        return ScriptContextTestBuilder.minting(new PolicyId(POLICY)).redeemer(PlutusData.constr(byActionTag, AikenOwnedEvaluationTest.ref(BY)))
                .input(new TxInInfo(BY, AikenOwnedEvaluationTest.at(POLICY, object, PlutusData.constr(0, PlutusData.bytes(ADMIN)), 5_000_000)))
                .redeemerEntry(new ScriptPurpose.Spending(BY), PlutusData.constr(tag))
                .mint(AikenOwnedEvaluationTest.token(POLICY, new byte[]{0x62, 0x61, 0x64, 0x67, 0x65}, 1))
                .signer(new PubKeyHash(ADMIN)).buildPlutusData();
    }

    void differential(String contract, int byActionTag, int calls, TreeSet<Integer> expected) {
        Program j = built.julc(contract), a = built.aiken(contract);
        var accepted = new TreeSet<Integer>();
        for (int tag = 0; tag <= calls + 1; tag++) {
            PlutusData ctx = byAction(byActionTag, tag);
            EvalResult rj = AikenRawContextGate.evaluate(j, ctx), ra = AikenRawContextGate.evaluate(a, ctx);
            assertEquals(rj.isSuccess(), ra.isSuccess(), contract + " tag " + tag + ": JuLC " + rj + " / Aiken " + ra);
            assertEquals(rj.traces(), ra.traces(), contract + " tag " + tag);
            if (rj.isSuccess()) accepted.add(tag);
        }
        System.out.println("[C12] " + contract + ": ByAction accepts Calls tags " + accepted + " of 0.." + (calls + 1));
        assertEquals(expected, accepted, contract + ": the minting methods' tags");
        assertTrue(accepted.size() < calls + 2, contract + ": a negative control");
    }

    @Test
    void ownedOnly_theOwnedMintingActionIsNamed() {
        var ir = built.irs().get("Badges");
        int calls = ir.spendTransitions().size() + ir.ownedSpendTransitions().size();
        assertEquals(4, calls, "Badges: rename, stamp, touch, drop");
        var tags = tagsOf("Badges", java.util.Set.of("stamp"));
        // CreateInstance, BurnInstance, Make, ByAction.
        differential("Badges", 3, calls, tags);
    }

    @Test
    void mixed_theInstanceAndTheOwnedMintingActionsAreNamed() {
        var ir = built.irs().get("Prizes");
        int calls = ir.spendTransitions().size() + ir.ownedSpendTransitions().size();
        assertEquals(4, calls, "Prizes: award, stamp, touch, drop");
        var tags = tagsOf("Prizes", java.util.Set.of("award", "stamp"));
        differential("Prizes", 3, calls, tags);
    }
}
