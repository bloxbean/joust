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
        // An action id of another shape (a field more; review r3 C19), JuLC's verdict pinned too: W's method never reads the
        // id, and JuLC keys its votes loop on it with equalsData only, so it accepts; Aiken decodes this voter's action ids
        // (D12 class 4, unreachable: the ledger writes a GovernanceActionId) and refuses untraced.
        var v = w(voting(PlutusData.constr(0, i(1), i(0)), YES));
        assertTrue(v.julc().isSuccess(), "JuLC never reads the action id: " + v);
        assertFalse(v.aiken().isSuccess(), "an action id of another shape: " + v);
        assertEquals(List.of(), v.aiken().traces(), "Aiken's decode refuses untraced: " + v);
    }

    // ------------------------------------------------------------------ V106: malformed params on emitted handlers

    /**
     * Review r3 V106 (Fable): the hand-written purpose fixtures (Rewarder, Staked) have no {@code #params:} entry check, so their
     * Aiken twins trace a check name where JuLC fails untraced. On {@code .jsc}-built handlers (Guardrail's propose, W's vote)
     * the emitted entry decode answers first: a malformed field the branch reads is refused by both with the same traces; one
     * it never reads is refused by Aiken alone (D12 class 5), each such row named.
     */
    @Test
    void v106_malformedParams_onEmittedHandlers_sameVerdictsAndTraces() {
        PlutusData okG = proposing(procedure(PlutusData.constr(0, b(OTHER)), INFO));
        PlutusData okW = voting(id(1), YES);
        both(run(built.julc("Guardrail"), built.aiken("Guardrail"), G_PARAMS, okG), true);
        both(run(built.julc("W"), built.aiken("W"), W_PARAMS, okW), true);
        var rows = new java.util.LinkedHashMap<String, Object[]>();
        rows.put("Guardrail payee = I 2000000", new Object[]{"Guardrail", PlutusData.constr(0, i(2_000_000), i(100)), okG});
        rows.put("Guardrail cap bytes", new Object[]{"Guardrail", PlutusData.constr(0, b(PAYEE), b(PAYEE)), okG});
        rows.put("Guardrail field 1 dropped", new Object[]{"Guardrail", PlutusData.constr(0, b(PAYEE)), okG});
        rows.put("Guardrail a field more", new Object[]{"Guardrail", PlutusData.constr(0, b(PAYEE), i(100), i(0)), okG});
        rows.put("Guardrail params I 0", new Object[]{"Guardrail", i(0), okG});
        rows.put("W council I 0", new Object[]{"W", PlutusData.constr(0, i(0), i(1)), okW});
        rows.put("W council with a junk key", new Object[]{"W", PlutusData.constr(0, PlutusData.list(b(K1), i(5)), i(1)), okW});
        rows.put("W quorum bytes", new Object[]{"W", PlutusData.constr(0, PlutusData.list(b(K1)), b(K1)), okW});
        rows.put("W field 1 dropped", new Object[]{"W", PlutusData.constr(0, PlutusData.list(b(K1))), okW});
        // D12 class 5 (refuse-more): a params field the branch never reads, malformed. JuLC's handler has no params entry check,
        // so it accepts; Aiken's emitted entry decode of the params refuses (untraced, or #params: for a Key's length).
        // Only fields this vector's branch does not read may be here (Guardrail's info action reads the payee only).
        var unread = java.util.Set.of("Guardrail cap bytes", "Guardrail field 1 dropped", "Guardrail a field more");
        var lines = new java.util.ArrayList<String>();
        var classFive = new java.util.TreeSet<String>();
        for (var e : rows.entrySet()) {
            String contract = (String) e.getValue()[0];
            Verdicts v = run(built.julc(contract), built.aiken(contract), (PlutusData) e.getValue()[1], (PlutusData) e.getValue()[2]);
            if (v.aiken().isSuccess()) {
                // A field more: both decodes read the fields they know (Aiken's params decode keeps the record's arity open).
                assertTrue(v.julc().isSuccess(), e.getKey() + ": Aiken accepts alone (I2): " + v);
                assertEquals(v.julc().traces(), v.aiken().traces(), e.getKey());
                lines.add(e.getKey() + ": both accept");
            } else if (v.julc().isSuccess()) {
                assertTrue(unread.contains(e.getKey()), e.getKey() + ": JuLC accepts a malformed field its branch reads: " + v);
                classFive.add(e.getKey());
                lines.add(e.getKey() + ": JuLC accepts / Aiken refuses " + v.aiken().traces() + " (class 5)");
            } else {
                assertEquals(v.julc().traces(), v.aiken().traces(), e.getKey() + ": the same traces: " + v);
                lines.add(e.getKey() + ": both refuse " + v.julc().traces());
            }
        }
        System.out.println("[V106]\n" + String.join("\n", lines));
        assertTrue(classFive.contains("Guardrail cap bytes"), "the class-5 witness: " + classFive);
    }

    /**
     * Review r3 C24 (Codex), class 5 on compiled validators, one malformed position per vector: Guardrail's params with a
     * 27-byte payee (a Key), on otherwise canonical proposals. A hard fork never reads the payee; an info action reads it
     * (and compares it with the return credential as data, unequal). JuLC accepts both: its handler has no params entry
     * check. Aiken's emitted entry check refuses both with {@code #params:propose0.0} (D12 class 5: a deployment's params,
     * checked when the handler starts; the Key's length is a value rule of the params type). Pinned.
     */
    @Test
    void c24_aShortParamsKey_isCheckedAtEntry_byAiken_whateverTheBranchReads() {
        PlutusData shortPayee = PlutusData.constr(0, b(AikenEvaluationOrderTest.fill(27, 0x0E)), i(100));
        PlutusData hardFork = PlutusData.constr(1, PlutusData.constr(1), PlutusData.constr(0, i(10), i(0)));
        PlutusData fork = proposing(procedure(PlutusData.constr(0, b(OTHER)), hardFork));
        PlutusData info = proposing(procedure(PlutusData.constr(0, b(OTHER)), INFO));
        Program j = built.julc("Guardrail"), a = built.aiken("Guardrail");
        both(run(j, a, G_PARAMS, fork), true);
        both(run(j, a, G_PARAMS, info), true);
        var rows = new java.util.LinkedHashMap<String, PlutusData>();
        rows.put("a hard fork (payee unread)", fork);
        rows.put("an info action (payee read)", info);
        for (var row : rows.entrySet()) {
            Verdicts v = run(j, a, shortPayee, row.getValue());
            assertTrue(v.julc().isSuccess(), row.getKey() + ": " + v);
            assertEquals(List.of(), v.julc().traces(), row.getKey());
            assertFalse(v.aiken().isSuccess(), row.getKey() + ": " + v);
            assertEquals(List.of("#params:propose0.0"), v.aiken().traces(), row.getKey() + ": " + v);
            System.out.println("[C24 class 5] " + row.getKey() + ": JuLC accepts / Aiken " + v.aiken().traces());
        }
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
