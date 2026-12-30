package org.julclang.state.processor;

import org.julclang.core.PlutusData;
import org.julclang.core.Program;
import org.julclang.ledger.TxInInfo;
import org.julclang.testkit.ScriptContextTestBuilder;
import org.julclang.testkit.ValidatorTest;
import org.julclang.vm.EvalResult;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Codex C30 (P1) on #238, an I2 case: a match binding a stored Value as structural {@code contains}'s argument. JuLC
 * evaluates the argument (the bound field's {@code ValueAdapter.fromWire}) before the call, so it refuses a stored Value
 * it cannot make canonical whatever the list; the Aiken emitter had moved the whole match into {@code list.any}'s
 * predicate, which never runs on an empty list, and accepted. Codex's MatchBox, built by both backends, the composed
 * validators run on the same contexts in the traced and the default builds: empty and populated lists, valid and invalid
 * stored Values. The emitter's fix is m2a's (4a23d803).
 */
class AikenMatchBoxDifferentialTest {

    static final String MATCHBOX = """
            jsc 1
            package t.dsl

            enum Ticket { Pack { v: Value }, Blank }

            contract MatchBox {
              state { t: Ticket, xs: List<Ticket> }

              init() { return { t: Blank, xs: [] } }

              action pick() open {
                require(!xs.contains(match t {
                  Pack { v } => Pack { v },
                  Blank => Blank
                }), "found")
                return state
              }
            }
            """;

    static AikenDslDifferential.Built traced, plain;

    @BeforeAll
    static void build() throws Exception {
        traced = AikenDslDifferential.build(Map.of("t/dsl/MatchBox.jsc", MATCHBOX), List.of("t.dsl.MatchBox"), true);
        plain = AikenDslDifferential.build(Map.of("t/dsl/MatchBox.jsc", MATCHBOX), List.of("t.dsl.MatchBox"), false);
    }

    static PlutusData b(byte[] x) {
        return PlutusData.bytes(x);
    }

    static PlutusData i(long x) {
        return PlutusData.integer(x);
    }

    /** pick on the state {@code (t, xs)}, 20 ADA and the instance token, continued unchanged. */
    static PlutusData pick(PlutusData t, PlutusData xs) {
        PlutusData s = PlutusData.constr(0, t, xs);
        var v = AikenDslReviewEvaluationTest.lovelace(AikenDslReviewEvaluationTest.IN);
        return ScriptContextTestBuilder.spending(AikenDslReviewEvaluationTest.OWN, s).redeemer(PlutusData.constr(0))
                .input(new TxInInfo(AikenDslReviewEvaluationTest.OWN, AikenDslReviewEvaluationTest.stateOut(s, v, AikenDslReviewEvaluationTest.ID)))
                .output(AikenDslReviewEvaluationTest.stateOut(s, v, AikenDslReviewEvaluationTest.ID))
                .buildPlutusData();
    }

    static EvalResult agree(AikenDslDifferential.Built built, PlutusData ctx, boolean accepted, String what) {
        Program j = built.julc("MatchBox"), a = built.aiken("MatchBox");
        EvalResult rj = ValidatorTest.evaluate(j, ctx), ra = ValidatorTest.evaluate(a, ctx);
        assertEquals(accepted, rj.isSuccess(), what + ", JuLC: " + rj);
        assertEquals(accepted, ra.isSuccess(), what + ", Aiken: " + ra);
        assertEquals(rj.traces() == null ? List.of() : rj.traces(), ra.traces() == null ? List.of() : ra.traces(), what + ": traces");
        return rj;
    }

    @Test
    void aStoredValueJulcCannotMakeCanonical_isRefusedByBoth_whateverTheList() {
        PlutusData empty = b(new byte[0]);
        PlutusData none = PlutusData.map(), one = PlutusData.map(new PlutusData.Pair(empty, PlutusData.map(new PlutusData.Pair(empty, i(1)))));
        PlutusData zero = PlutusData.map(new PlutusData.Pair(empty, PlutusData.map(new PlutusData.Pair(empty, i(0)))));
        PlutusData noTokens = PlutusData.map(new PlutusData.Pair(b(AikenEvaluationOrderTest.fill(28, 0x70)), PlutusData.map()));
        PlutusData blank = PlutusData.constr(1);
        var lists = new LinkedHashMap<String, PlutusData>();
        lists.put("xs = []", PlutusData.list());
        lists.put("xs = [Blank]", PlutusData.list(blank));
        lists.put("xs = [Pack {}]", PlutusData.list(PlutusData.constr(0, none)));
        for (var build : List.of(Map.entry("traced", traced), Map.entry("default", plain))) {
            for (var xs : lists.entrySet()) {
                String w = build.getKey() + ", " + xs.getKey();
                boolean hasBlank = xs.getKey().contains("Blank"), hasNone = xs.getKey().contains("Pack {}");
                agree(build.getValue(), pick(blank, xs.getValue()), !hasBlank, w + ", Blank");
                agree(build.getValue(), pick(PlutusData.constr(0, none), xs.getValue()), !hasNone, w + ", Pack {}");
                agree(build.getValue(), pick(PlutusData.constr(0, one), xs.getValue()), true, w + ", Pack {\"\": 1}");
                // The I2 rows: JuLC refuses at fromWire, untraced, before contains runs.
                assertEquals(List.of(), traces(agree(build.getValue(), pick(PlutusData.constr(0, zero), xs.getValue()), false, w + ", Pack {\"\": 0}")));
                assertEquals(List.of(), traces(agree(build.getValue(), pick(PlutusData.constr(0, noTokens), xs.getValue()), false, w + ", Pack {TP: {}}")));
            }
            // Found: the require refuses, with its key in both builds.
            EvalResult found = agree(build.getValue(), pick(PlutusData.constr(0, one), PlutusData.list(PlutusData.constr(0, one))), false,
                    build.getKey() + ", found");
            assertTrue(traces(found).contains("found"), traces(found).toString());
        }
    }

    static List<String> traces(EvalResult r) {
        return r.traces() == null ? List.of() : r.traces();
    }
}
