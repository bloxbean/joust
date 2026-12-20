package org.julclang.state.processor;

import org.julclang.core.PlutusData;
import org.julclang.ledger.TxOut;
import org.julclang.vm.EvalResult;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.util.LinkedHashMap;
import java.util.List;

import static org.julclang.state.processor.AikenMigrationEvaluationTest.ADMIN;
import static org.julclang.state.processor.AikenMigrationEvaluationTest.ELDER;
import static org.julclang.state.processor.AikenMigrationEvaluationTest.IN;
import static org.julclang.state.processor.AikenMigrationEvaluationTest.SEED;
import static org.julclang.state.processor.AikenMigrationEvaluationTest.adopt;
import static org.julclang.state.processor.AikenMigrationEvaluationTest.adopted;
import static org.julclang.state.processor.AikenMigrationEvaluationTest.prior;
import static org.julclang.state.processor.AikenOwnedEvaluationTest.b;
import static org.julclang.state.processor.AikenOwnedEvaluationTest.i;
import static org.julclang.state.processor.AikenOwnedEvaluationTest.ref;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Review r3 V107 (#244, Fable) and C24 (Codex): the {@code #old:} entry check pinned through an <em>emitted</em> migrate, behind
 * the generated adopt arm of both composed validators. examples/dsl's CounterV2 ({@code init migrate from params.previous(old:
 * CounterV1.State)}) is built from {@code .jsc} by both backends, traced and default, and runs on Adopt contexts whose prior
 * (CounterV1's state at the previous script) is:
 * <ul>
 *   <li>well typed: both accept (the control);</li>
 *   <li>well typed in shape, with a 27-byte admin: both refuse at the same {@code #old:} key (the value-level rule that is
 *   what {@code #old:} still checks, the same exception as {@code #read:});</li>
 *   <li>ill typed ({@code admin = I 1}): both refuse, with the same traces (observed: none; JuLC's migrate fails reading
 *   the admin as bytes, untraced, before any {@code #old:} check, as Aiken's typed {@code expect prior__} does).</li>
 * </ul>
 */
@org.junit.jupiter.api.extension.ExtendWith(AikenRawContextGate.Ran.class)
class AikenEmittedMigrateTest {

    static final String V2 = "org.julclang.state.examples.dsl.CounterV2";
    static AikenDslDifferential.Built traced, quiet;

    @BeforeAll
    static void build() throws Exception {
        var sources = new LinkedHashMap<String, String>(AikenDslDifferential.example("CounterV1"));
        sources.putAll(AikenDslDifferential.example("CounterV2"));
        traced = AikenDslDifferential.build(sources, List.of(V2), true);
        quiet = AikenDslDifferential.build(sources, List.of(V2), false);
    }

    static final PlutusData PARAMS = PlutusData.constr(0, b(ELDER));

    /** CounterV1.State {admin, successor, count}. */
    static PlutusData v1(PlutusData admin, long count) {
        return PlutusData.constr(0, admin, b(new byte[0]), i(count));
    }

    /** CounterV2.State {admin, count, step}: what migrate returns. */
    static PlutusData v2(PlutusData admin, long count) {
        return PlutusData.constr(0, admin, i(count), i(1));
    }

    /** Lifecycle 2: Adopt(seed). The adopt arm checks no signer: ADMIN signs, unread. */
    static PlutusData adopting(PlutusData admin) {
        TxOut p = prior(v1(admin, 4));
        return adopt(PlutusData.constr(2, ref(SEED)), p, 1, -1, adopted(v2(admin, 4), IN), ADMIN);
    }

    record Pair(EvalResult julc, EvalResult aiken) {}

    static Pair run(AikenDslDifferential.Built built, PlutusData ctx) {
        return new Pair(AikenRawContextGate.evaluate(built.julc("CounterV2"), PARAMS, ctx),
                AikenRawContextGate.evaluate(built.aiken("CounterV2"), PARAMS, ctx));
    }

    @Test
    void aWellTypedPrior_isAdoptedByBoth() {
        for (var built : List.of(traced, quiet)) {
            Pair p = run(built, adopting(b(ADMIN)));
            assertTrue(p.julc().isSuccess(), "JuLC: " + p.julc());
            assertTrue(p.aiken().isSuccess(), "Aiken: " + p.aiken());
            assertEquals(p.julc().traces(), p.aiken().traces());
        }
    }

    @Test
    void aPriorWithA27ByteAdmin_isRefusedByBoth_atTheSameOldKey() {
        PlutusData ctx = adopting(b(AikenEvaluationOrderTest.fill(27, 0x0A)));
        for (var built : List.of(traced, quiet)) {
            Pair p = run(built, ctx);
            assertFalse(p.julc().isSuccess(), "JuLC: " + p.julc());
            assertFalse(p.aiken().isSuccess(), "Aiken: " + p.aiken());
            assertEquals(1, p.julc().traces().size(), "JuLC: " + p.julc().traces());
            assertTrue(p.julc().traces().get(0).startsWith("#old:"), "JuLC: " + p.julc().traces());
            assertEquals(p.julc().traces(), p.aiken().traces(), "the same #old: key: " + p.aiken());
            System.out.println("[V107] 27-byte admin: " + p.julc().traces());
        }
    }

    @Test
    void anIllTypedPrior_isRefusedByBoth_withTheSameTraces() {
        PlutusData ctx = adopting(i(1));
        for (var built : List.of(traced, quiet)) {
            Pair p = run(built, ctx);
            assertFalse(p.julc().isSuccess(), "JuLC: " + p.julc());
            assertFalse(p.aiken().isSuccess(), "Aiken: " + p.aiken());
            assertEquals(p.julc().traces(), p.aiken().traces(), "the same traces: JuLC " + p.julc() + " / Aiken " + p.aiken());
            System.out.println("[V107] admin = I 1: JuLC " + p.julc().traces() + " / Aiken " + p.aiken().traces());
        }
    }
}
