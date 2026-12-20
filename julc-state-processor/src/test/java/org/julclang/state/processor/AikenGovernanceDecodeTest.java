package org.julclang.state.processor;

import org.julclang.core.PlutusData;
import org.julclang.core.Program;
import org.julclang.ledger.Credential;
import org.julclang.ledger.GovernanceAction;
import org.julclang.ledger.ProposalProcedure;
import org.julclang.ledger.PubKeyHash;
import org.julclang.ledger.Voter;
import org.julclang.testkit.ScriptContextTestBuilder;
import org.julclang.vm.EvalResult;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.math.BigInteger;
import java.util.LinkedHashMap;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * #243 r2 C9-C11: the purpose arguments Aiken binds with {@code let}, unchecked (a proposal, a voter, each action id and vote),
 * are decoded by the composed validator before the transition reads them, and a vote is the first of its id, as JuLC's
 * {@code mine.get(id)} reads it.
 * <ul>
 *   <li>C9: Guardrail compares a proposal's return credential and tests a constitution script against {@code None} as whole
 *   values. A credential with a field more, or {@code Constr 1 [I 0]} for the script, is read by JuLC's switches as the
 *   payee and as absent: JuLC refuses. Without the decode Aiken's whole-value comparisons said otherwise and accepted.</li>
 *   <li>C10: a vote handler with an accepting wildcard. JuLC's exhaustive switch fails on a vote of tag 3; the decode refuses
 *   it before the wildcard can accept it.</li>
 *   <li>C11: duplicate action ids. JuLC evaluates the first vote of the id once per key, so {@code [(id, Yes), (id, No)]} is
 *   accepted and {@code [(id, No), (id, Yes)]} refused; a malformed second vote is never read.</li>
 * </ul>
 * The ledger writes none of these shapes (unique action ids, three vote tags, well-formed procedures): where the decode makes
 * Aiken refuse a context JuLC accepts, that is refuse-more item 12 in the PR. A refusal by the decode is untraced.
 */
@org.junit.jupiter.api.extension.ExtendWith(AikenRawContextGate.Ran.class)
class AikenGovernanceDecodeTest {

    static final String W = """
            jsc 1
            package t.gov

            contract W {
              params { council: List<Key>, quorum: Int }
              state { owner: Key }

              init() {
                return { owner: caller }
              }

              destroy close() only owner {
                pay(owner, balance)
              }

              vote decide(voter: Voter, action: GovernanceActionId, choice: Vote) quorum params.council params.quorum = match choice {
                VoteNo => false,
                _ => true
              }
            }
            """;

    static final byte[] K1 = AikenEvaluationOrderTest.fill(28, 0x01);
    static final byte[] PAYEE = AikenEvaluationOrderTest.fill(28, 0x0E);
    static final byte[] OTHER = AikenEvaluationOrderTest.fill(28, 0x0D);
    static final byte[] SCRIPT = AikenEvaluationOrderTest.fill(28, 0x5D);
    static final PlutusData W_PARAMS = PlutusData.constr(0, PlutusData.list(b(K1)), i(1));
    static final PlutusData G_PARAMS = PlutusData.constr(0, b(PAYEE), i(100));

    static AikenDslDifferential.Built built;

    @BeforeAll
    static void build() throws Exception {
        var s = new LinkedHashMap<String, String>();
        s.put("t/gov/W.jsc", W);
        s.putAll(AikenDslDifferential.example("Guardrail"));
        built = AikenDslDifferential.build(s, List.of("t.gov.W", "org.julclang.state.examples.dsl.Guardrail"), List.of("-Ajulc.blueprint=false"));
        AikenPurposesEvaluationTest.build();
    }

    static PlutusData b(byte[] x) {
        return PlutusData.bytes(x);
    }

    static PlutusData i(long x) {
        return PlutusData.integer(x);
    }

    record Verdicts(EvalResult julc, EvalResult aiken) {
        @Override
        public String toString() {
            return "JuLC " + julc + " / Aiken " + aiken;
        }
    }

    static Verdicts run(Program j, Program a, PlutusData params, PlutusData ctx) {
        return new Verdicts(AikenRawContextGate.evaluate(j, params, ctx), AikenRawContextGate.evaluate(a, params, ctx));
    }

    static void both(Verdicts v, boolean accepted) {
        assertEquals(accepted, v.julc().isSuccess(), "JuLC: " + v);
        assertEquals(accepted, v.aiken().isSuccess(), "Aiken: " + v);
    }

    // ------------------------------------------------------------------ C9: proposals (Guardrail)

    /** A proposing context whose procedure is {@code procedure} as it is (ScriptInfo Proposing, tag 5). */
    static PlutusData proposing(PlutusData procedure) {
        var p = new ProposalProcedure(BigInteger.ONE, new Credential.PubKeyCredential(new PubKeyHash(OTHER)), new GovernanceAction.InfoAction());
        PlutusData ctx = ScriptContextTestBuilder.proposing(BigInteger.ZERO, p).redeemer(PlutusData.UNIT).buildPlutusData();
        return AikenPurposeGovernorsEvaluationTest.withScriptInfo(ctx, PlutusData.constr(5, i(0), procedure));
    }

    static PlutusData procedure(PlutusData credential, PlutusData action) {
        return PlutusData.constr(0, i(100_000_000_000L), credential, action);
    }

    static final PlutusData INFO = PlutusData.constr(6);

    static PlutusData parameterChange(PlutusData script) {
        return PlutusData.constr(0, PlutusData.constr(1), PlutusData.map(new PlutusData.Pair(i(0), i(44))), script);
    }

    static Verdicts guardrail(PlutusData procedure) {
        return run(built.julc("Guardrail"), built.aiken("Guardrail"), G_PARAMS, proposing(procedure));
    }

    @Test
    void c9_theProposalIsDecodedBeforeTheGuardrailComparesIt() {
        // Honest: an info action returning to someone else, a parameter change with a guardrail script.
        both(guardrail(procedure(PlutusData.constr(0, b(OTHER)), INFO)), true);
        both(guardrail(procedure(PlutusData.constr(0, b(PAYEE)), INFO)), false);
        both(guardrail(procedure(PlutusData.constr(0, b(OTHER)), parameterChange(PlutusData.constr(0, b(SCRIPT))))), true);
        both(guardrail(procedure(PlutusData.constr(0, b(OTHER)), parameterChange(PlutusData.constr(1)))), false);
        // The payee's credential with a field more: JuLC's sameCredential reads the payee and refuses; so does Aiken's decode.
        both(guardrail(procedure(PlutusData.constr(0, b(PAYEE), i(0)), INFO)), false);
        // A constitution script Constr 1 [I 0]: JuLC's switch reads None and refuses; so does Aiken's decode.
        both(guardrail(procedure(PlutusData.constr(0, b(OTHER)), parameterChange(PlutusData.constr(1, i(0))))), false);
        // The opaque parameters stay Data: any shape there is read by neither.
        PlutusData odd = PlutusData.constr(0, PlutusData.constr(1), PlutusData.constr(9, b(OTHER)), PlutusData.constr(0, b(SCRIPT)));
        both(guardrail(procedure(PlutusData.constr(0, b(OTHER)), odd)), true);
    }

    @Test
    void c9_aProposalTheLedgerNeverWrites_isRefusedByTheDecode_whereJulcNeverReadsIt() {
        // Staked's proposal handler reads only the action: JuLC accepts a malformed return credential; Aiken's decode refuses
        // it (refuse-more 12: the ledger writes a procedure's credential as a Credential).
        PlutusData ctx = proposing(procedure(PlutusData.constr(0, b(PAYEE), i(0)), INFO));
        var v = run(AikenPurposesEvaluationTest.julc, AikenPurposesEvaluationTest.aiken, AikenPurposesEvaluationTest.PARAMS, ctx);
        assertTrue(v.julc().isSuccess() && !v.aiken().isSuccess(), v.toString());
        PlutusData honest = proposing(procedure(PlutusData.constr(0, b(PAYEE)), INFO));
        both(run(AikenPurposesEvaluationTest.julc, AikenPurposesEvaluationTest.aiken, AikenPurposesEvaluationTest.PARAMS, honest), true);
    }

    // ------------------------------------------------------------------ C10: an unknown vote tag (W's wildcard)

    static final Voter DREP = new Voter.DRepVoter(new Credential.ScriptCredential(new org.julclang.ledger.ScriptHash(SCRIPT)));
    static final PlutusData NO = PlutusData.constr(0), YES = PlutusData.constr(1), ABSTAIN = PlutusData.constr(2);

    static PlutusData id(int n) {
        return AikenPurposesEvaluationTest.actionId(n);
    }

    static PlutusData voting(PlutusData... votes) {
        PlutusData ctx = ScriptContextTestBuilder.voting(DREP).redeemer(PlutusData.UNIT).signer(new PubKeyHash(K1)).buildPlutusData();
        var pairs = new java.util.ArrayList<PlutusData.Pair>();
        for (int k = 0; k + 1 < votes.length; k += 2) pairs.add(new PlutusData.Pair(votes[k], votes[k + 1]));
        PlutusData all = PlutusData.map(new PlutusData.Pair(DREP.toPlutusData(), PlutusData.map(pairs.toArray(PlutusData.Pair[]::new))));
        return AikenPurposesEvaluationTest.withTxInfoField(ctx, 12, all);
    }

    static Verdicts w(PlutusData ctx) {
        return run(built.julc("W"), built.aiken("W"), W_PARAMS, ctx);
    }

    @Test
    void c10_aVoteOfAnUnknownTag_neverReachesTheAcceptingWildcard() {
        both(w(voting(id(1), YES)), true);
        both(w(voting(id(1), ABSTAIN)), true);
        both(w(voting(id(1), NO)), false);
        // Tag 3: JuLC's exhaustive switch fails; the wildcard would accept it, the decode refuses it first.
        both(w(voting(id(1), PlutusData.constr(3))), false);
        both(w(voting(id(1), YES, id(2), PlutusData.constr(3))), false);
        // Not a constructor at all, and an action id of another shape.
        both(w(voting(id(1), i(1))), false);
        var v = w(voting(PlutusData.constr(0, i(1), i(0)), YES));
        assertFalse(v.aiken().isSuccess(), "an action id of another shape: " + v);
    }

    // ------------------------------------------------------------------ C11: duplicate action ids (Staked: only Yes)

    static Verdicts staked(PlutusData... votes) {
        PlutusData ctx = AikenPurposesEvaluationTest.voting(AikenPurposesEvaluationTest.drep(), true, votes);
        return run(AikenPurposesEvaluationTest.julc, AikenPurposesEvaluationTest.aiken, AikenPurposesEvaluationTest.PARAMS, ctx);
    }

    @Test
    void c11_aDuplicateId_seesItsFirstVote_inBothOrders() {
        both(staked(id(1), YES, id(1), NO), true);
        both(staked(id(1), NO, id(1), YES), false);
        both(staked(id(1), YES, id(1), ABSTAIN), true);
        both(staked(id(2), YES, id(1), NO, id(1), YES), false);
        // The second vote of an id is never read: neither decodes it.
        both(staked(id(1), YES, id(1), PlutusData.constr(3)), true);
        both(w(voting(id(1), YES, id(1), PlutusData.constr(3))), true);
        both(w(voting(id(1), NO, id(1), YES)), false);
        both(w(voting(id(1), YES, id(1), NO)), true);
    }
}
