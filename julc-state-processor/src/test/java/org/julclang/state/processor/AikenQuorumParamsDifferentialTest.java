package org.julclang.state.processor;

import org.julclang.core.PlutusData;
import org.julclang.vm.EvalResult;
import org.julclang.testkit.ValidatorTest;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Codex C41 on #244, ported to M2: {@code joust/auth.quorum_well_formed} reads every key, as JuLC's
 * {@code quorumWellFormed} loop does, so a malformed key followed by an ill-typed one fails both validators alike. Before,
 * Aiken stopped at the first short key and refused with {@code create: paramsQuorum_0}, while JuLC read the next key and
 * failed untraced.
 * <p>
 * On M2 this showed on the Java path: Board (aiken/board), whose create checks its params quorum first, differed on six of
 * these rows in the traced build ({@code [B 27, I 0]} among them). Quorums ({@code .jsc}) did not: its init's
 * {@code #params} check reads every key first, in both validators. Each is created under ten malformed params quorums, in
 * the traced and the default build: equal verdicts and equal traces, every row, so no I8 exception remains for
 * {@code create: paramsQuorum_<i>}.
 */
class AikenQuorumParamsDifferentialTest {

    static Map<Boolean, AikenDslDifferential.Built> builds = new LinkedHashMap<>();
    /** Board (the Java path, aiken/board): per build, JuLC's and Aiken's validators. */
    static Map<Boolean, org.julclang.core.Program[]> boards = new LinkedHashMap<>();

    @BeforeAll
    static void build() throws Exception {
        for (boolean traced : List.of(true, false)) {
            builds.put(traced, AikenDslDifferential.build(Map.of("t/dsl/Quorums.jsc", AikenDslReviewEvaluationTest.QUORUMS),
                    List.of("t.dsl.Quorums"), traced));
            var built = AikenBackendEndToEndTest.build("board", traced);
            assertTrue(built.result().success(), built.result().errors().toString());
            var aiken = AikenEvaluationOrderTest.loadAiken(built.result().out(), "t.aiken.BoardValidator");
            String java = AikenTestSupport.marked(AikenTestSupport.resource("aiken/board/Board.java.txt"), null);
            var r = AikenTestSupport.compile(List.of(AikenTestSupport.source("t/aiken/Board.java", java)),
                    traced ? List.of("-Ajoust.traces=true") : List.of(),
                    List.of(new JoustProcessor(), new org.julclang.processor.JulcAnnotationProcessor()));
            assertTrue(r.success(), r.errors().toString());
            boards.put(traced, new org.julclang.core.Program[]{AikenEvaluationOrderTest.load(r.out(), "t.aiken.BoardValidator"), aiken});
        }
    }

    /** Board's params with the board's keys {@code keys} and quorum {@code q}. */
    static PlutusData board(PlutusData keys, long q) {
        return PlutusData.constr(0, keys, i(q), AikenPlainPathEvaluationTest.key(AikenPlainPathEvaluationTest.K3), i(AikenPlainPathEvaluationTest.CAP));
    }

    /** Board's malformed params quorums. */
    static Map<String, PlutusData> boardRows() {
        byte[] k1 = AikenPlainPathEvaluationTest.K1, k2 = AikenPlainPathEvaluationTest.K2;
        var rows = new LinkedHashMap<String, PlutusData>();
        rows.put("[B 27, I 0] (C41)", board(PlutusData.list(b(27, 0x11), i(0)), 1));
        rows.put("[B 33, Constr 0 []]", board(PlutusData.list(b(33, 0x11), PlutusData.constr(0)), 1));
        rows.put("[B 27, B 28]", board(PlutusData.list(b(27, 0x11), PlutusData.bytes(k2)), 1));
        rows.put("[k2, k1, I 0]", board(PlutusData.list(PlutusData.bytes(k2), PlutusData.bytes(k1), i(0)), 1));
        rows.put("[k1, B 27, I 0]", board(PlutusData.list(PlutusData.bytes(k1), b(27, 0x22), i(0)), 1));
        rows.put("[k1, k1, I 0]", board(PlutusData.list(PlutusData.bytes(k1), PlutusData.bytes(k1), i(0)), 1));
        rows.put("[B 27, I 0], quorum 0", board(PlutusData.list(b(27, 0x11), i(0)), 0));
        rows.put("[k2, k1]", board(PlutusData.list(PlutusData.bytes(k2), PlutusData.bytes(k1)), 1));
        rows.put("[B 27, k2]", board(PlutusData.list(b(27, 0x11), PlutusData.bytes(k2)), 1));
        rows.put("[k1, k2], quorum 3", board(PlutusData.list(PlutusData.bytes(k1), PlutusData.bytes(k2)), 3));
        return rows;
    }

    /** C41's row on the Java path: Board's create under each malformed params quorum, both builds, equal verdicts and traces. */
    @Test
    void aMalformedBoardQuorum_isRefusedAlike_withEqualTraces_inBothBuilds() {
        var differ = new ArrayList<String>();
        var seen = new ArrayList<String>();
        PlutusData ctx = AikenPlainPathEvaluationTest.create(AikenPlainPathEvaluationTest.keys(AikenPlainPathEvaluationTest.K1,
                AikenPlainPathEvaluationTest.K2), 2);
        for (var build : boards.entrySet()) {
            for (var row : boardRows().entrySet()) {
                EvalResult j = ValidatorTest.evaluate(build.getValue()[0], row.getValue(), ctx);
                EvalResult a = ValidatorTest.evaluate(build.getValue()[1], row.getValue(), ctx);
                String what = (build.getKey() ? "traced " : "default ") + row.getKey();
                seen.add(what + ": JuLC " + j.traces() + " / Aiken " + a.traces());
                assertFalse(j.isSuccess(), what + ": JuLC accepted");
                if (j.isSuccess() != a.isSuccess() || !j.traces().equals(a.traces())) {
                    differ.add(what + ": JuLC " + j.isSuccess() + " " + j.traces() + " / Aiken " + a.isSuccess() + " " + a.traces());
                }
            }
        }
        assertEquals(List.of(), differ, String.join("\n", seen));
        assertEquals(2 * boardRows().size(), seen.size());
    }

    /** Quorums' create with need 1 and high 2 over [k1, k2] (AikenDslReviewEvaluationTest.createQuorums, on this build). */
    static PlutusData create(AikenDslDifferential.Built built) {
        byte[] id = AikenEvaluationOrderTest.seededId();
        var thread = AikenDslReviewEvaluationTest.token(AikenDslReviewEvaluationTest.POLICY, id, 1);
        var state = PlutusData.constr(0, AikenDslReviewEvaluationTest.keys(AikenDslReviewEvaluationTest.K1, AikenDslReviewEvaluationTest.K2),
                i(1), i(2), i(0));
        return org.julclang.testkit.ScriptContextTestBuilder.minting(new org.julclang.ledger.PolicyId(AikenDslReviewEvaluationTest.POLICY))
                .redeemer(PlutusData.constr(0, AikenDslReviewEvaluationTest.ref(AikenDslReviewEvaluationTest.SEED),
                        AikenDslReviewEvaluationTest.keys(AikenDslReviewEvaluationTest.K1, AikenDslReviewEvaluationTest.K2), i(1), i(2)))
                .input(new org.julclang.ledger.TxInInfo(AikenDslReviewEvaluationTest.SEED, new org.julclang.ledger.TxOut(
                        AikenDslReviewEvaluationTest.wallet(AikenDslReviewEvaluationTest.OWNER), AikenDslReviewEvaluationTest.lovelace(50_000_000),
                        new org.julclang.ledger.OutputDatum.NoOutputDatum(), java.util.Optional.empty())))
                .mint(thread)
                .output(new org.julclang.ledger.TxOut(AikenDslReviewEvaluationTest.script(),
                        AikenDslReviewEvaluationTest.lovelace(built.irs().get("Quorums").minAda()).merge(thread),
                        new org.julclang.ledger.OutputDatum.OutputDatumInline(state), java.util.Optional.empty()))
                .buildPlutusData();
    }

    static PlutusData b(int n, int fill) {
        return PlutusData.bytes(AikenEvaluationOrderTest.fill(n, fill));
    }

    static PlutusData i(long x) {
        return PlutusData.integer(x);
    }

    static PlutusData params(PlutusData keys, long low, long top) {
        return PlutusData.constr(0, keys, i(low), i(top));
    }

    /** The malformed params quorums: each row's keys, low and top. */
    static Map<String, PlutusData> rows() {
        byte[] k1 = AikenDslReviewEvaluationTest.K1, k2 = AikenDslReviewEvaluationTest.K2;
        var rows = new LinkedHashMap<String, PlutusData>();
        rows.put("[B 27, I 0] (C41)", params(PlutusData.list(b(27, 0x11), i(0)), 1, 2));
        rows.put("[B 33, Constr 0 []]", params(PlutusData.list(b(33, 0x11), PlutusData.constr(0)), 1, 2));
        rows.put("[B 27, B 28]", params(PlutusData.list(b(27, 0x11), PlutusData.bytes(k2)), 1, 2));
        rows.put("[k2, k1, I 0] (misordered, then ill-typed)", params(PlutusData.list(PlutusData.bytes(k2), PlutusData.bytes(k1), i(0)), 1, 2));
        rows.put("[k1, B 27, I 0]", params(PlutusData.list(PlutusData.bytes(k1), b(27, 0x22), i(0)), 1, 2));
        rows.put("[k1, k1, I 0] (duplicate, then ill-typed)", params(PlutusData.list(PlutusData.bytes(k1), PlutusData.bytes(k1), i(0)), 1, 2));
        rows.put("[B 27, I 0], low 0", params(PlutusData.list(b(27, 0x11), i(0)), 0, 2));
        rows.put("[k2, k1] (misordered, readable)", params(PlutusData.list(PlutusData.bytes(k2), PlutusData.bytes(k1)), 1, 2));
        rows.put("[B 27, k2] (short, readable)", params(PlutusData.list(b(27, 0x11), PlutusData.bytes(k2)), 1, 2));
        rows.put("[k1, k2], top 3 (unreachable)", params(PlutusData.list(PlutusData.bytes(k1), PlutusData.bytes(k2)), 1, 3));
        return rows;
    }

    @Test
    void aMalformedParamsQuorum_isRefusedAlike_withEqualTraces_inBothBuilds() {
        var differ = new ArrayList<String>();
        var seen = new ArrayList<String>();
        for (var build : builds.entrySet()) {
            var built = build.getValue();
            for (var row : rows().entrySet()) {
                PlutusData ctx = create(built);
                EvalResult j = ValidatorTest.evaluate(built.julc("Quorums"), row.getValue(), ctx);
                EvalResult a = ValidatorTest.evaluate(built.aiken("Quorums"), row.getValue(), ctx);
                String what = (build.getKey() ? "traced " : "default ") + row.getKey();
                seen.add(what + ": JuLC " + j.traces() + " / Aiken " + a.traces());
                assertFalse(j.isSuccess(), what + ": JuLC accepted");
                if (j.isSuccess() != a.isSuccess() || !j.traces().equals(a.traces())) {
                    differ.add(what + ": JuLC " + j.isSuccess() + " " + j.traces() + " / Aiken " + a.isSuccess() + " " + a.traces());
                }
            }
        }
        assertEquals(List.of(), differ, String.join("\n", seen));
        assertEquals(2 * rows().size(), seen.size());
    }

    /** A well-formed params quorum is accepted by both (the control). */
    @Test
    void aWellFormedParamsQuorum_isAcceptedByBoth() {
        for (var built : builds.values()) {
            PlutusData p = params(AikenDslReviewEvaluationTest.keys(AikenDslReviewEvaluationTest.K1, AikenDslReviewEvaluationTest.K2), 1, 2);
            PlutusData ctx = create(built);
            EvalResult j = ValidatorTest.evaluate(built.julc("Quorums"), p, ctx);
            EvalResult a = ValidatorTest.evaluate(built.aiken("Quorums"), p, ctx);
            assertTrue(j.isSuccess() && a.isSuccess(), j + " / " + a);
            assertEquals(j.traces(), a.traces());
        }
    }
}
