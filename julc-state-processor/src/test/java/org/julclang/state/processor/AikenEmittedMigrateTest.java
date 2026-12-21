package org.julclang.state.processor;

import org.julclang.core.PlutusData;
import org.julclang.ledger.TxOut;
import org.julclang.vm.EvalResult;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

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

    /**
     * #244 r4 C45 and V111 (ADR-0026 r15): the successor held canonical (CounterV2's state of ADMIN, count 4), the prior
     * alone varied, one position per row, in both builds. Each row is one of:
     * <ul>
     *   <li>the same verdict and traces from both (an {@code #old:} key on both sides counted);</li>
     *   <li>crossed class 2 on a migrate's prior state (D12's I8, r15): JuLC refuses with a key (its {@code #old:} entry
     *   check, or shapeOk), Aiken's typed {@code expect prior__} refuses first, untraced;</li>
     *   <li>refuse-more item 6: an ill-typed field the migrate never reads (the successor an integer), accepted by JuLC,
     *   refused by Aiken untraced.</li>
     * </ul>
     * Any other difference fails, and so does any {@code #old:} trace from Aiken that JuLC does not give (r15 withdrew the
     * {@code #old:} exception).
     */
    @Test
    void thePriorAloneVaried_theSuccessorCanonical_sameVerdictsAndTraces() {
        var rows = new LinkedHashMap<String, PlutusData>();
        PlutusData empty = b(new byte[0]);
        rows.put("admin 27 bytes", PlutusData.constr(0, b(AikenEvaluationOrderTest.fill(27, 0x0A)), empty, i(4)));
        rows.put("admin 29 bytes", PlutusData.constr(0, b(AikenEvaluationOrderTest.fill(29, 0x0A)), empty, i(4)));
        rows.put("admin empty", PlutusData.constr(0, empty, empty, i(4)));
        rows.put("admin an integer", PlutusData.constr(0, i(1), empty, i(4)));
        rows.put("admin a list", PlutusData.constr(0, PlutusData.list(b(ADMIN)), empty, i(4)));
        rows.put("successor 27 bytes", PlutusData.constr(0, b(ADMIN), b(AikenEvaluationOrderTest.fill(27, 0x0B)), i(4)));
        rows.put("successor 28 bytes", PlutusData.constr(0, b(ADMIN), b(AikenEvaluationOrderTest.fill(28, 0x0B)), i(4)));
        rows.put("successor an integer", PlutusData.constr(0, b(ADMIN), i(0), i(4)));
        rows.put("count bytes", PlutusData.constr(0, b(ADMIN), empty, b(new byte[]{4})));
        rows.put("count another", PlutusData.constr(0, b(ADMIN), empty, i(5)));
        rows.put("the first field dropped", PlutusData.constr(0, empty, i(4)));
        rows.put("the last field dropped", PlutusData.constr(0, b(ADMIN), empty));
        rows.put("a field more", PlutusData.constr(0, b(ADMIN), empty, i(4), i(0)));
        rows.put("constructor 1", PlutusData.constr(1, b(ADMIN), empty, i(4)));
        rows.put("not a constructor", i(0));
        var refuseMore = java.util.Set.of("successor an integer");
        // Review r5 C50: the crossed class-2 rows, each with JuLC's exact key per build (ADR r15/r18: `#old:` or
        // `adopt: shapeOk` against Aiken untraced); every other row has equal traces.
        var crossedRows = Map.of(
                "traced|the first field dropped", List.of("#old:mint2.1"),
                "traced|a field more", List.of("adopt: shapeOk"),
                "traced|constructor 1", List.of("adopt: shapeOk"),
                "default|the first field dropped", List.of("#old:mint2.1"));
        var seen = new java.util.TreeSet<String>();
        int old = 0, crossed = 0;
        for (var built : List.of(traced, quiet)) {
            String build = built == traced ? "traced" : "default";
            for (var e : rows.entrySet()) {
                TxOut p = prior(e.getValue());
                PlutusData ctx = adopt(PlutusData.constr(2, ref(SEED)), p, 1, -1, adopted(v2(b(ADMIN), 4), IN), ADMIN);
                Pair r = run(built, ctx);
                String both = e.getKey() + " (" + build + "): JuLC " + r.julc() + " / Aiken " + r.aiken();
                assertFalse(r.aiken().traces().stream().anyMatch(t -> t.startsWith("#old:")) && !r.aiken().traces().equals(r.julc().traces()),
                        "an #old: trace from Aiken alone: " + both);
                if (refuseMore.contains(e.getKey())) {
                    assertTrue(r.julc().isSuccess(), both);
                    assertTrue(!r.aiken().isSuccess() && r.aiken().traces().isEmpty(), both);
                    System.out.println("[C45] " + build + ", prior " + e.getKey() + ": JuLC accepts, Aiken refuses untraced (refuse-more 6)");
                    continue;
                }
                assertEquals(r.julc().isSuccess(), r.aiken().isSuccess(), both);
                var key = crossedRows.get(build + "|" + e.getKey());
                if (key != null) {
                    assertFalse(r.julc().isSuccess(), both);
                    assertEquals(key, r.julc().traces(), "JuLC's key: " + both);
                    assertEquals(List.of(), r.aiken().traces(), "Aiken untraced: " + both);
                    seen.add(build + "|" + e.getKey());
                    crossed++;
                    System.out.println("[C45] " + build + ", prior " + e.getKey() + ": crossed class 2, JuLC " + r.julc().traces() + " / Aiken []");
                    continue;
                }
                assertEquals(r.julc().traces(), r.aiken().traces(), "the same traces: " + both);
                if (r.julc().traces().stream().anyMatch(t -> t.startsWith("#old:"))) old++;
                System.out.println("[C45] " + build + ", prior " + e.getKey() + ": " + r.julc().isSuccess() + r.julc().traces());
            }
        }
        assertEquals(new java.util.TreeSet<>(crossedRows.keySet()), seen, "every listed crossed row met");
        System.out.println("[C45] rows tracing an #old: key (the same on both sides): " + old + "; crossed class 2: " + crossed);
    }

    /**
     * #244 r4 V111 (ADR-0026 r15, the crossed class-2 case named for a migrate's prior state): the prior with its first
     * field dropped ({@code [B "", I 4]}): JuLC refuses with its entry check's {@code #old:mint2.1}, in both builds; Aiken's
     * typed {@code expect prior__} refuses first, untraced. The control: the well-typed prior, accepted by both.
     */
    @Test
    void aPriorWithItsFirstFieldDropped_julcOldKey_aikenUntraced() {
        PlutusData dropped = adopt(PlutusData.constr(2, ref(SEED)), prior(PlutusData.constr(0, b(new byte[0]), i(4))), 1, -1,
                adopted(v2(b(ADMIN), 4), IN), ADMIN);
        for (var built : List.of(traced, quiet)) {
            Pair control = run(built, adopting(b(ADMIN)));
            assertTrue(control.julc().isSuccess() && control.aiken().isSuccess(), "the control: JuLC " + control.julc() + " / Aiken " + control.aiken());
            assertEquals(control.julc().traces(), control.aiken().traces());
            Pair p = run(built, dropped);
            assertFalse(p.julc().isSuccess(), "JuLC: " + p.julc());
            assertFalse(p.aiken().isSuccess(), "Aiken: " + p.aiken());
            assertEquals(List.of("#old:mint2.1"), p.julc().traces(), "JuLC: " + p.julc());
            assertEquals(List.of(), p.aiken().traces(), "Aiken: " + p.aiken());
            System.out.println("[V111] the first field dropped (" + (built == traced ? "traced" : "default") + "): JuLC " + p.julc().traces() + " / Aiken []");
        }
    }

    /**
     * #244 r4 V109: CounterV2's adopt, the prior holding no 32-byte token of the previous policy at an address that is not a
     * constructor: JuLC answers priorOk False before reading the address, and so does the Aiken arm now. Both builds.
     */
    @Test
    void aPriorWithoutAnInstanceToken_atNoAddress_failsPriorOkFirst() {
        for (var built : List.of(traced, quiet)) {
            for (byte[] name : AikenMigrationEvaluationTest.SHORT_NAMES) {
                PlutusData ctx = adopt(PlutusData.constr(2, ref(SEED)), AikenOwnedEvaluationTest.at(ELDER, name, v1(b(ADMIN), 4), IN), 1, -1,
                        adopted(v2(b(ADMIN), 4), IN), ADMIN);
                for (PlutusData address : AikenMigrationEvaluationTest.NOT_ADDRESSES) {
                    Pair p = run(built, AikenMigrationEvaluationTest.withInputAddress(ctx, 0, address));
                    assertFalse(p.julc().isSuccess(), "JuLC: " + p.julc());
                    assertFalse(p.aiken().isSuccess(), "Aiken: " + p.aiken());
                    assertEquals(built == traced ? List.of("adopt: priorOk") : List.of(), p.julc().traces(), "JuLC: " + p.julc());
                    assertEquals(p.julc().traces(), p.aiken().traces(), "Aiken: " + p.aiken());
                }
            }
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
