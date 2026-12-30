package org.julclang.state.processor;

import org.julclang.core.PlutusData;
import org.julclang.core.Program;
import org.julclang.ledger.PubKeyHash;
import org.julclang.ledger.TxInInfo;
import org.julclang.testkit.ScriptContextTestBuilder;
import org.julclang.testkit.ValidatorTest;
import org.julclang.vm.EvalResult;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.function.UnaryOperator;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;

/**
 * Fable's review r8 on #238. Two values that JuLC computes as strict statements were left lazy on the Aiken side, so a
 * malformed value crossed with an earlier False check traced that check on Aiken while JuLC failed untraced (D12: eager
 * where JuLC is eager).
 * <ul>
 *   <li>V20: the continuing output's inline datum field. JuLC's {@code continues}/{@code continuesValue} bind
 *   {@code datumOk = equalsData(getInlineDatum(out), next)} beside {@code sameAddress} and {@code noRefScript}; the
 *   Aiken twins' {@code expect InlineDatum(actual)} checked only the tag. A datum {@code Constr 2 []} (no field) crossed
 *   with another address, a reference script or a restaked own input: 13 spend fixtures, three faults each.</li>
 *   <li>V21: {@code in_lovelace}, a statement of JuLC's spend preamble ({@code ValuesLib.lovelaceOf(ownOut.value())}).
 *   Views {@code bump} with {@code cap = 0} crossed with an own lovelace JuLC cannot read.</li>
 * </ul>
 * Each crossed row is refused by both, untraced; each fault alone is a control. The plain arms (Feed post, Views bump,
 * Quorums raise) and an asset arm (Effects put) are evaluated in the traced build and in the default (deployable) build.
 */
class AikenContinuingDatumTest {

    /** Both validators on a context: the same verdict and the same traces (asserted); JuLC's result. */
    interface Run {
        EvalResult run(PlutusData ctx, boolean accepted);
    }

    static AikenDslDifferential.Built dslDefault;

    @BeforeAll
    static void build() throws Exception {
        AikenAssetsEvaluationTest.build();
        AikenDepositsEvaluationTest.build();
        AikenReadsEvaluationTest.build();
        AikenPlainPathEvaluationTest.build();
        AikenDslReviewEvaluationTest.build();
        AikenBuildModesParityTest.build();
        var sources = new LinkedHashMap<String, String>();
        sources.put("t/dsl/Quorums.jsc", AikenDslReviewEvaluationTest.QUORUMS);
        sources.put("t/dsl/Effects.jsc", AikenDslReviewEvaluationTest.EFFECTS);
        sources.put("t/dsl/Views.jsc", AikenDslReviewEvaluationTest.VIEWS);
        dslDefault = AikenDslDifferential.build(sources, List.of("t.dsl.Quorums", "t.dsl.Effects", "t.dsl.Views"), false);
    }

    // ------------------------------------------------------------------ evaluation

    static List<String> traces(EvalResult r) {
        return r.traces() == null ? List.of() : r.traces();
    }

    static Run pair(Program julc, Program aiken, PlutusData params) {
        return (ctx, accepted) -> {
            EvalResult j = params == null ? ValidatorTest.evaluate(julc, ctx) : ValidatorTest.evaluate(julc, params, ctx);
            EvalResult a = params == null ? ValidatorTest.evaluate(aiken, ctx) : ValidatorTest.evaluate(aiken, params, ctx);
            assertEquals(accepted, j.isSuccess(), "JuLC: " + j);
            assertEquals(accepted, a.isSuccess(), "Aiken: " + a);
            assertEquals(traces(j), traces(a), "the Aiken validator traces as the JuLC one does: " + a);
            return j;
        };
    }

    static Run dsl(String contract, PlutusData params) {
        return (ctx, accepted) -> AikenDslReviewEvaluationTest.same(contract, params, ctx, accepted);
    }

    static Run dslDefault(String contract, PlutusData params) {
        return pair(dslDefault.julc(contract), dslDefault.aiken(contract), params);
    }

    static Run feed(AikenBuildModesParityTest.Mode m) {
        return (ctx, accepted) -> AikenBuildModesParityTest.same(m, ctx, accepted);
    }

    // ------------------------------------------------------------------ the context, edited as raw data

    static PlutusData.ConstrData constr(PlutusData d) {
        return (PlutusData.ConstrData) d;
    }

    static List<PlutusData> items(PlutusData ctx, int field) {
        return AikenLedgerValueParityTest.items(ctx, field);
    }

    static PlutusData withItems(PlutusData ctx, int field, List<PlutusData> items) {
        return AikenLedgerValueParityTest.withItems(ctx, field, items);
    }

    /** The spent reference of a spending context (its script info, {@code SpendingScript ref _}). */
    static PlutusData ownRef(PlutusData ctx) {
        var info = constr(constr(ctx).fields().get(2));
        assertEquals(1, info.constructorTag().intValue(), "a spending context");
        return info.fields().get(0);
    }

    static int ownInput(PlutusData ctx) {
        List<PlutusData> ins = items(ctx, 0);
        PlutusData ref = ownRef(ctx);
        int found = -1;
        for (int k = 0; k < ins.size(); k++) if (constr(ins.get(k)).fields().get(0).equals(ref)) found = k;
        if (found < 0) throw new AssertionError("no own input");
        return found;
    }

    static PlutusData ownAddress(PlutusData ctx) {
        return constr(constr(items(ctx, 0).get(ownInput(ctx))).fields().get(1)).fields().get(0);
    }

    /** The continuing output: the one output at the own input's address with an inline datum. */
    static int continuing(PlutusData ctx) {
        PlutusData address = ownAddress(ctx);
        List<PlutusData> outs = items(ctx, 2);
        int found = -1;
        for (int k = 0; k < outs.size(); k++) {
            var o = constr(outs.get(k));
            if (o.fields().get(0).equals(address) && constr(o.fields().get(2)).constructorTag().intValue() == 2) {
                if (found >= 0) throw new AssertionError("two outputs at the own address");
                found = k;
            }
        }
        if (found < 0) throw new AssertionError("no continuing output");
        return found;
    }

    static PlutusData withOutputField(PlutusData ctx, int index, int field, PlutusData replacement) {
        var outs = new ArrayList<>(items(ctx, 2));
        outs.set(index, AikenLedgerValueParityTest.with(constr(outs.get(index)), field, replacement));
        return withItems(ctx, 2, outs);
    }

    static final PlutusData H = PlutusData.bytes(AikenEvaluationOrderTest.fill(28, 0x5A));
    /** {@code Some(Inline(VerificationKey h))}: a stake part none of the fixtures carries. */
    static final PlutusData STAKED = PlutusData.constr(0, PlutusData.constr(0, PlutusData.constr(0, H)));

    static PlutusData restaked(PlutusData address) {
        return AikenLedgerValueParityTest.with(constr(address), 1, STAKED);
    }

    /** The continuing datum {@code Constr 2 []}: an inline datum without its field. */
    static PlutusData noField(PlutusData ctx) {
        return withOutputField(ctx, continuing(ctx), 2, PlutusData.constr(2));
    }

    /** (a) The continuing output at another address (its stake part). */
    static PlutusData otherAddress(PlutusData ctx) {
        int k = continuing(ctx);
        return withOutputField(ctx, k, 0, restaked(constr(items(ctx, 2).get(k)).fields().get(0)));
    }

    /** (b) The continuing output with a reference script. */
    static PlutusData refScript(PlutusData ctx) {
        return withOutputField(ctx, continuing(ctx), 3, PlutusData.constr(0, H));
    }

    /** (c) The own input restaked (so the continuing output is no longer at its address). */
    static PlutusData ownRestaked(PlutusData ctx) {
        int k = ownInput(ctx);
        var ins = new ArrayList<>(items(ctx, 0));
        var in = constr(ins.get(k));
        var out = constr(in.fields().get(1));
        ins.set(k, AikenLedgerValueParityTest.with(in, 1, AikenLedgerValueParityTest.with(out, 0, restaked(out.fields().get(0)))));
        return withItems(ctx, 0, ins);
    }

    static final List<UnaryOperator<PlutusData>> FAULTS = List.of(
            AikenContinuingDatumTest::otherAddress, AikenContinuingDatumTest::refScript, AikenContinuingDatumTest::ownRestaked);
    static final List<String> FAULT_NAMES = List.of("another address", "a reference script", "the own input restaked");

    /**
     * V20's rows on the accepted context {@code ok}: the datum without its field alone, each fault alone (the control:
     * refused, and traced in a traced build) and each fault crossed with it (refused untraced, as JuLC fails at its
     * strict datumOk). Every row asserts the same verdict and traces from both validators.
     */
    static void rows(String fixture, PlutusData ok, Run run, boolean traced) {
        run.run(ok, true);
        PlutusData bare = noField(ok);
        assertEquals(List.of(), traces(run.run(bare, false)), fixture + ": the datum without its field fails untraced");
        for (int f = 0; f < FAULTS.size(); f++) {
            String what = fixture + ", " + FAULT_NAMES.get(f);
            List<String> control = traces(run.run(FAULTS.get(f).apply(ok), false));
            if (traced) assertFalse(control.isEmpty(), what + ": the fault alone is traced");
            assertEquals(List.of(), traces(run.run(FAULTS.get(f).apply(bare), false)),
                    what + ", crossed with the datum without its field: JuLC fails at datumOk, untraced");
        }
    }

    // ------------------------------------------------------------------ fixtures

    static PlutusData boardSpend() {
        PlutusData s = AikenPlainPathEvaluationTest.state(AikenPlainPathEvaluationTest.keys(AikenPlainPathEvaluationTest.K1,
                AikenPlainPathEvaluationTest.K2), 2, 0);
        PlutusData next = AikenPlainPathEvaluationTest.state(AikenPlainPathEvaluationTest.keys(AikenPlainPathEvaluationTest.K1,
                AikenPlainPathEvaluationTest.K2), 2, 1_000_000);
        return AikenPlainPathEvaluationTest.spend(s, AikenPlainPathEvaluationTest.spendCall(AikenPlainPathEvaluationTest.K3,
                        1_000_000, AikenPlainPathEvaluationTest.spentEvents(AikenPlainPathEvaluationTest.K3, 1_000_000)), AikenPlainPathEvaluationTest.K1)
                .output(AikenPlainPathEvaluationTest.stateOut(next, AikenPlainPathEvaluationTest.IN - 1_000_000))
                .output(AikenPlainPathEvaluationTest.payout(AikenPlainPathEvaluationTest.K3, 1_000_000)).buildPlutusData();
    }

    static PlutusData boardSetMembers() {
        var keys = List.of(AikenPlainPathEvaluationTest.K1, AikenPlainPathEvaluationTest.K2, AikenPlainPathEvaluationTest.K3);
        PlutusData s = AikenPlainPathEvaluationTest.state(AikenPlainPathEvaluationTest.keys(keys.get(0), keys.get(1)), 2, 0);
        PlutusData next = AikenPlainPathEvaluationTest.state(AikenPlainPathEvaluationTest.keys(keys.get(0), keys.get(1), keys.get(2)), 2, 0);
        return AikenPlainPathEvaluationTest.spend(s, AikenPlainPathEvaluationTest.setMembers(
                        AikenPlainPathEvaluationTest.keys(keys.get(0), keys.get(1), keys.get(2)), 2), keys.get(0), keys.get(1))
                .output(AikenPlainPathEvaluationTest.stateOut(next, AikenPlainPathEvaluationTest.IN)).buildPlutusData();
    }

    static PlutusData quorumsRaise() {
        PlutusData before = AikenDslReviewEvaluationTest.quorumState(1, 2, 0);
        return ScriptContextTestBuilder.spending(AikenDslReviewEvaluationTest.OWN, before)
                .redeemer(PlutusData.constr(1, PlutusData.integer(1)))
                .input(new TxInInfo(AikenDslReviewEvaluationTest.OWN, AikenDslReviewEvaluationTest.stateOut(before,
                        AikenDslReviewEvaluationTest.lovelace(AikenDslReviewEvaluationTest.IN), AikenDslReviewEvaluationTest.ID)))
                .output(AikenDslReviewEvaluationTest.stateOut(AikenDslReviewEvaluationTest.quorumState(1, 1, 0),
                        AikenDslReviewEvaluationTest.lovelace(AikenDslReviewEvaluationTest.IN), AikenDslReviewEvaluationTest.ID))
                .signer(new PubKeyHash(AikenDslReviewEvaluationTest.K1)).signer(new PubKeyHash(AikenDslReviewEvaluationTest.K2))
                .buildPlutusData();
    }

    static final PlutusData QUORUM_PARAMS = AikenDslReviewEvaluationTest.quorumParams(1, 2);

    /** Views bump from {@code n} to {@code n + 1}. */
    static PlutusData viewsBump(long n) {
        PlutusData before = PlutusData.constr(0, PlutusData.integer(n));
        return ScriptContextTestBuilder.spending(AikenDslReviewEvaluationTest.OWN, before).redeemer(PlutusData.constr(0))
                .input(new TxInInfo(AikenDslReviewEvaluationTest.OWN, AikenDslReviewEvaluationTest.stateOut(before,
                        AikenDslReviewEvaluationTest.lovelace(AikenDslReviewEvaluationTest.IN), AikenDslReviewEvaluationTest.ID)))
                .output(AikenDslReviewEvaluationTest.stateOut(PlutusData.constr(0, PlutusData.integer(n + 1)),
                        AikenDslReviewEvaluationTest.lovelace(AikenDslReviewEvaluationTest.IN), AikenDslReviewEvaluationTest.ID))
                .buildPlutusData();
    }

    static PlutusData views(long cap) {
        return PlutusData.constr(0, PlutusData.integer(cap));
    }

    static PlutusData effectsPut() {
        return AikenDslReviewEvaluationTest.put(AikenDslReviewEvaluationTest.map(AikenDslReviewEvaluationTest.A, 1L,
                AikenDslReviewEvaluationTest.AB, 2L), AikenDslReviewEvaluationTest.A, 9, AikenDslReviewEvaluationTest.map(
                AikenDslReviewEvaluationTest.A, 9L, AikenDslReviewEvaluationTest.AB, 2L));
    }

    // ================================================================== V20: the continuing datum's field read where JuLC reads it

    @Test
    void v20_assetArms_readTheContinuingDatumWhereJulcDoes() {
        Run dex = (ctx, accepted) -> AikenAssetsEvaluationTest.same(ctx, accepted);
        rows("Dex addLiquidity", AikenLedgerValueParityTest.addLiquidity(), dex, true);
        rows("Dex swap", AikenLedgerValueParityTest.swap(), dex, true);
        rows("Stall sell", AikenDepositsEvaluationTest.sale(AikenDepositsEvaluationTest.registry(AikenDepositsEvaluationTest.MEMO), true),
                pair(AikenDepositsEvaluationTest.julcStall, AikenDepositsEvaluationTest.aikenStall, AikenDepositsEvaluationTest.PARAMS), true);
        rows("Pot collect", AikenDepositsEvaluationTest.collection(AikenDepositsEvaluationTest.collect(), AikenDepositsEvaluationTest.FEE,
                        AikenDepositsEvaluationTest.potState(AikenDepositsEvaluationTest.FEE, 1)),
                pair(AikenDepositsEvaluationTest.julcPot, AikenDepositsEvaluationTest.aikenPot, null), true);
        rows("Effects put", effectsPut(), dsl("Effects", null), true);
        rows("Effects pay2", AikenDslReviewEvaluationTest.pay2(AikenDslReviewEvaluationTest.registry(1, 2), 0), dsl("Effects", null), true);
    }

    @Test
    void v20_plainArms_readTheContinuingDatumWhereJulcDoes() {
        Run board = (ctx, accepted) -> AikenPlainPathEvaluationTest.same(AikenPlainPathEvaluationTest.PARAMS, ctx, accepted);
        rows("Board spend", boardSpend(), board, true);
        rows("Board setMembers", boardSetMembers(), board, true);
        rows("Feed post", AikenLedgerValueParityM1Test.post(), feed(AikenBuildModesParityTest.traced), true);
        rows("Reader peek", AikenReadsEvaluationTest.peek(AikenReadsEvaluationTest.at(AikenReadsEvaluationTest.FEED,
                        AikenReadsEvaluationTest.FEED, AikenReadsEvaluationTest.FEED_ID, AikenReadsEvaluationTest.feedState(42)), 42),
                (ctx, accepted) -> AikenReadsEvaluationTest.same(ctx, accepted), true);
        rows("Quorums raise", quorumsRaise(), dsl("Quorums", QUORUM_PARAMS), true);
        rows("Views bump", viewsBump(0), dsl("Views", views(2)), true);
        rows("Rdr look", AikenDslReviewEvaluationTest.read(0, AikenDslReviewEvaluationTest.goodSrc(), AikenDslReviewEvaluationTest.LOOKED),
                dsl("Rdr", AikenDslReviewEvaluationTest.RDR_PARAMS), true);
    }

    @Test
    void v20_theDefaultBuilds_agreeOnTheSameRows() {
        rows("Feed post (default)", AikenLedgerValueParityM1Test.post(), feed(AikenBuildModesParityTest.plain), false);
        rows("Views bump (default)", viewsBump(0), dslDefault("Views", views(2)), false);
        rows("Quorums raise (default)", quorumsRaise(), dslDefault("Quorums", QUORUM_PARAMS), false);
        rows("Effects put (default)", effectsPut(), dslDefault("Effects", null), false);
    }

    // ================================================================== V21: in_lovelace read in the preamble, as JuLC's statement

    /** Own values whose lovelace JuLC's lovelaceOf cannot read (the instance token beside it is well formed). */
    static List<PlutusData> malformedLovelace() {
        PlutusData empty = PlutusData.bytes(new byte[0]);
        PlutusData.Pair token = AikenLedgerValueParityTest.policy(AikenDslReviewEvaluationTest.POLICY,
                AikenLedgerValueParityTest.token(AikenDslReviewEvaluationTest.ID, 1));
        return List.of(
                PlutusData.map(new PlutusData.Pair(empty, PlutusData.map(new PlutusData.Pair(empty, PlutusData.bytes(new byte[]{1})))), token),
                PlutusData.map(new PlutusData.Pair(empty, PlutusData.integer(5)), token),
                PlutusData.map(new PlutusData.Pair(empty, PlutusData.map(new PlutusData.Pair(empty, PlutusData.list()))), token));
    }

    static void inLovelaceRows(Run atTheCap, Run underTheCap) {
        PlutusData ok = viewsBump(0);
        underTheCap.run(ok, true);
        assertEquals(List.of("at the cap"), traces(atTheCap.run(ok, false)), "the require alone");
        for (PlutusData v : malformedLovelace()) {
            PlutusData bad = AikenLedgerValueParityTest.withInputValue(ok, AikenDslReviewEvaluationTest.OWN, v);
            assertEquals(List.of(), traces(underTheCap.run(bad, false)), v + ": the lovelace alone fails untraced");
            assertEquals(List.of(), traces(atTheCap.run(bad, false)),
                    v + ", crossed with the require: JuLC's preamble fails first, untraced");
        }
    }

    @Test
    void v21_theOwnLovelace_isReadInThePreamble_beforeTheTransition() {
        inLovelaceRows(dsl("Views", views(0)), dsl("Views", views(2)));
    }

    @Test
    void v21_theDefaultBuilds_agreeToo() {
        // The require key survives the compact build, so this row differed in the deployable build as well.
        inLovelaceRows(dslDefault("Views", views(0)), dslDefault("Views", views(2)));
    }
}
