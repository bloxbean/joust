package org.julclang.state.processor;

import org.julclang.core.PlutusData;
import org.julclang.ledger.TxInInfo;
import org.julclang.testkit.ScriptContextTestBuilder;
import org.julclang.testkit.ValidatorTest;
import org.julclang.vm.EvalResult;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * Codex C35 on #238 (M1's D19 on #230): the Aiken lowering's Java imported {@code OnchainBinding}, so a contract of that
 * name was defined twice in its compilation unit and javac refused it. M1 round 6 (m1b ffeae161) writes the annotation
 * fully qualified with no import. Codex's contract, as written in the review, goes through the whole M2 path here (jsc,
 * both processors, both builds), and its bump is accepted and refused alike by both validators.
 */
class AikenContractNamedOnchainBindingTest {

    static final String CONTRACT = """
            jsc 1
            package t.dsl

            contract OnchainBinding {
              state { n: Int }

              init() { return { n: 0 } }

              action bump() open {
                return { ...state, n: n + 1 }
              }
            }
            """;

    static PlutusData bump(long from, long to) {
        PlutusData in = PlutusData.constr(0, PlutusData.integer(from)), out = PlutusData.constr(0, PlutusData.integer(to));
        var v = AikenDslReviewEvaluationTest.lovelace(AikenDslReviewEvaluationTest.IN);
        return ScriptContextTestBuilder.spending(AikenDslReviewEvaluationTest.OWN, in).redeemer(PlutusData.constr(0))
                .input(new TxInInfo(AikenDslReviewEvaluationTest.OWN, AikenDslReviewEvaluationTest.stateOut(in, v, AikenDslReviewEvaluationTest.ID)))
                .output(AikenDslReviewEvaluationTest.stateOut(out, v, AikenDslReviewEvaluationTest.ID))
                .buildPlutusData();
    }

    @Test
    void codexsContract_buildsWithBothBackends_andBothAgree() throws Exception {
        for (boolean traced : List.of(true, false)) {
            var built = AikenDslDifferential.build(Map.of("t/dsl/OnchainBinding.jsc", CONTRACT), List.of("t.dsl.OnchainBinding"), traced);
            for (var row : Map.of("n 4 -> 5", true, "n 4 -> 6", false).entrySet()) {
                PlutusData ctx = row.getKey().endsWith("5") ? bump(4, 5) : bump(4, 6);
                EvalResult j = ValidatorTest.evaluate(built.julc("OnchainBinding"), ctx), a = ValidatorTest.evaluate(built.aiken("OnchainBinding"), ctx);
                String w = (traced ? "traced" : "default") + ", " + row.getKey();
                assertEquals(row.getValue(), j.isSuccess(), w + ", JuLC: " + j);
                assertEquals(row.getValue(), a.isSuccess(), w + ", Aiken: " + a);
                assertEquals(j.traces() == null ? List.of() : j.traces(), a.traces() == null ? List.of() : a.traces(), w + ": traces");
            }
        }
    }
}
