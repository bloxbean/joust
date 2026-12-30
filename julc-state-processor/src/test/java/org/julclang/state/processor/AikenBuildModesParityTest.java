package org.julclang.state.processor;

import org.julclang.core.PlutusData;
import org.julclang.core.Program;
import org.julclang.processor.JulcAnnotationProcessor;
import org.julclang.state.aiken.BuildRecord;
import org.julclang.testkit.ValidatorTest;
import org.julclang.vm.EvalResult;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.nio.file.Files;
import java.util.List;

import static org.julclang.state.processor.AikenLedgerValueParityM1Test.I7;
import static org.julclang.state.processor.AikenLedgerValueParityM1Test.OTHER;
import static org.julclang.state.processor.AikenLedgerValueParityM1Test.SIGNATORIES;
import static org.julclang.state.processor.AikenLedgerValueParityM1Test.b;
import static org.julclang.state.processor.AikenLedgerValueParityM1Test.close;
import static org.julclang.state.processor.AikenLedgerValueParityM1Test.constr;
import static org.julclang.state.processor.AikenLedgerValueParityM1Test.create;
import static org.julclang.state.processor.AikenLedgerValueParityM1Test.post;
import static org.julclang.state.processor.AikenLedgerValueParityM1Test.txInfo;
import static org.julclang.state.processor.AikenLedgerValueParityM1Test.with;
import static org.julclang.state.processor.AikenLedgerValueParityM1Test.withContextField;
import static org.julclang.state.processor.AikenLedgerValueParityM1Test.withDatumArgument;
import static org.julclang.state.processor.AikenLedgerValueParityM1Test.withList;
import static org.julclang.state.processor.AikenLedgerValueParityM1Test.withOutputAddress;
import static org.julclang.state.processor.AikenLedgerValueParityM1Test.withOutputRefScript;
import static org.julclang.state.processor.AikenLedgerValueParityM1Test.withTxInfo;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * ADR-0026 I2 and I8 in both build modes (#230 review round 4): the default build, which JOUST deploys, and the traced one
 * ({@code -Pjoust.traces}). JuLC keeps a transition's {@code require} key in every build and names the failing validator
 * check only when traced; the Aiken backend builds both with {@code -t compact} (the keys kept) and calls
 * {@code debug.check} only when traced, so both builds of both backends leave the same traces (Codex D7: under
 * {@code -t silent} a well-typed refusal traced its key on JuLC and nothing on Aiken). The cases of round 4 (D8, D9, D10)
 * are evaluated in both modes, each on the same script context for both validators: Feed, built by both backends.
 */
class AikenBuildModesParityTest {

    /** A pair of programs of one build mode. */
    record Mode(String name, Program julc, Program aiken) {}

    static Mode plain;
    static Mode traced;
    static AikenBackendEndToEndTest.Built built;

    @BeforeAll
    static void build() throws Exception {
        AikenEvaluationOrderTest.build();
        traced = new Mode("traced", AikenEvaluationOrderTest.julc, AikenEvaluationOrderTest.aiken);
        built = AikenBackendEndToEndTest.build("feed", false);
        assertTrue(built.result().success(), built.result().errors().toString());
        Program aiken = AikenEvaluationOrderTest.loadAiken(built.result().out());
        String java = AikenTestSupport.marked(AikenTestSupport.resource("aiken/feed/Feed.java.txt"), null);
        var r = AikenTestSupport.compile(List.of(AikenTestSupport.source("t/aiken/Feed.java", java)), List.of(),
                List.of(new JoustProcessor(), new JulcAnnotationProcessor()));
        assertTrue(r.success(), r.errors().toString());
        plain = new Mode("default", AikenEvaluationOrderTest.load(r.out()), aiken);
    }

    static List<Mode> modes() {
        return List.of(plain, traced);
    }

    /** The same verdict and the same traces from both validators of {@code m}; JuLC's result. */
    static EvalResult same(Mode m, PlutusData ctx, boolean accepted) {
        EvalResult j = ValidatorTest.evaluate(m.julc(), ctx), a = ValidatorTest.evaluate(m.aiken(), ctx);
        assertEquals(accepted, j.isSuccess(), m.name() + ", JuLC: " + j);
        assertEquals(accepted, a.isSuccess(), m.name() + ", Aiken: " + a);
        assertEquals(j.traces(), a.traces(), m.name() + ": the Aiken validator traces as the JuLC one does: " + a);
        return j;
    }

    static List<String> traces(EvalResult r) {
        return r.traces() == null ? List.of() : r.traces();
    }

    // ------------------------------------------------------------------ D7: the default build keeps the require keys

    @Test
    void theDefaultBuild_isCompact_andNamesNoCheck() throws Exception {
        var record = BuildRecord.parse(Files.readString(built.result().out().resolve(BuildRecord.resourcePath("t.aiken", "Feed"))));
        assertEquals("compact", record.traceLevel());
        String ak = Files.readString(AikenTestSupport.validatorFile(built.project(), "feed"));
        assertFalse(ak.contains("debug.check"), ak);
    }

    @Test
    void aWellTypedRefusal_tracesItsRequireKey_inBothModes() {
        // Codex D7's case: an accepted Post with its new price 0, the context otherwise well typed and signed.
        PlutusData zero = withContextField(post(), 1, PlutusData.constr(0, PlutusData.integer(0)));
        PlutusData closeCtx = constr(constr(close(5_000_000)).fields().get(1)).fields().get(1);
        PlutusData closeZero = withContextField(close(5_000_000), 1, PlutusData.constr(1, PlutusData.integer(0), closeCtx));
        for (Mode m : modes()) {
            assertEquals(List.of("price must be positive"), traces(same(m, zero, false)), m.name());
            assertEquals(List.of("amount must be positive"), traces(same(m, closeZero, false)), m.name());
        }
    }

    @Test
    void aFailedCheck_isNamedOnlyInTheTracedBuild() {
        // A good price signed by a stranger: signed_publisher fails, no require does.
        PlutusData stranger = AikenEvaluationOrderTest.spend(PlutusData.constr(0, PlutusData.integer(5)), AikenEvaluationOrderTest.STRANGER);
        assertEquals(List.of(), traces(same(plain, stranger, false)));
        assertEquals(List.of("Post: signed_publisher"), traces(same(traced, stranger, false)));
    }

    // ------------------------------------------------------------------ D8: create's shape, one short-circuiting local

    @Test
    void theCreatedCarrier_atAnotherAddress_neverHasItsReferenceScriptRead() {
        // JuLC: shapeOk = isStateAddress(...) && out.referenceScript().isEmpty(). Codex D8's crossed case: another script's
        // address and a reference script that is not a constructor is refused by the address, the script unread.
        PlutusData moved = withOutputAddress(create(), 0, 0, PlutusData.constr(1, b(OTHER)));
        for (Mode m : modes()) {
            EvalResult crossed = same(m, withOutputRefScript(moved, 0, I7), false);
            same(m, withOutputRefScript(moved, 0, PlutusData.constr(1)), false);
            // At the state address the reference script is read: a non-constructor fails untraced on both.
            assertEquals(List.of(), traces(same(m, withOutputRefScript(create(), 0, I7), false)), m.name());
            if (m == traced) assertTrue(traces(crossed).stream().anyMatch(t -> t.endsWith("shapeOk")), traces(crossed).toString());
        }
    }

    // ------------------------------------------------------------------ D10: validity bounds, as JuLC's switch reads them

    static final int VALID_RANGE = 7;

    static PlutusData bound(PlutusData type, boolean inclusive) {
        return PlutusData.constr(0, type, PlutusData.constr(inclusive ? 1 : 0));
    }

    static PlutusData finite(java.math.BigInteger t) {
        return PlutusData.constr(1, PlutusData.integer(t));
    }

    static PlutusData withRange(PlutusData ctx, PlutusData range) {
        return withTxInfo(ctx, with(txInfo(ctx), VALID_RANGE, range));
    }

    static PlutusData range(PlutusData lower, PlutusData upper) {
        return PlutusData.constr(0, lower, upper);
    }

    @Test
    void aBoundTypeTheLedgerNeverWrites_failsAsJulcsSwitchFails() {
        var t0 = AikenEvaluationOrderTest.T0;
        var t1 = t0.add(AikenEvaluationOrderTest.WINDOW);
        PlutusData base = close(5_000_000);
        PlutusData upper = bound(finite(t1), false), lower = bound(finite(t0), true);
        PlutusData unknown = PlutusData.constr(9);
        PlutusData noSigner = withList(base, SIGNATORIES, List.of());
        for (Mode m : modes()) {
            same(m, withRange(base, range(lower, upper)), true);                               // as built
            // Codex D10: a lower bound type Constr 9 [] fails untraced on both (JuLC's switch), not `ctxOk`.
            assertEquals(List.of(), traces(same(m, withRange(base, range(bound(unknown, true), upper)), false)), m.name());
            assertEquals(List.of(), traces(same(m, withRange(base, range(lower, bound(unknown, false))), false)), m.name());
            // A missing signer and a validity range that is not an interval: JuLC computes signed, then reads the range.
            assertEquals(List.of(), traces(same(m, withRange(noSigner, I7), false)), m.name());
            // An unbounded lower bound (False) and a malformed upper one: JuLC computes toOk anyway, and fails.
            PlutusData negInf = bound(PlutusData.constr(0), true);
            assertEquals(List.of(), traces(same(m, withRange(base, range(negInf, bound(unknown, false))), false)), m.name());
            assertEquals(List.of(), traces(same(m, withRange(base, range(negInf, bound(I7, false))), false)), m.name());
            // Controls: the ledger's other tags answer False (ctxOk), and a Finite's extra field is not read.
            EvalResult posInf = same(m, withRange(base, range(bound(PlutusData.constr(2), true), upper)), false);
            if (m == traced) assertTrue(traces(posInf).stream().anyMatch(t -> t.endsWith("ctxOk")), traces(posInf).toString());
            same(m, withRange(base, range(bound(PlutusData.constr(1, PlutusData.integer(t0), I7), true), upper)), true);
            same(m, withRange(base, range(bound(PlutusData.constr(1), true), upper)), false);  // Finite without its time
        }
    }

    // ------------------------------------------------------------------ D12: an ill-typed own state, crossed with a refusal

    /** A Post of {@code newPrice} signed by {@code signer}, the spent state's price {@code B ""} (the publisher intact). */
    static PlutusData postOnABytesPrice(long newPrice, byte[] signer) {
        PlutusData datum = PlutusData.constr(0, PlutusData.bytes(AikenEvaluationOrderTest.PUBLISHER), PlutusData.bytes(new byte[0]));
        return org.julclang.testkit.ScriptContextTestBuilder.spending(AikenEvaluationOrderTest.OWN, datum)
                .redeemer(PlutusData.constr(0, PlutusData.integer(newPrice)))
                .input(new org.julclang.ledger.TxInInfo(AikenEvaluationOrderTest.OWN, AikenEvaluationOrderTest.stateOut(datum, AikenEvaluationOrderTest.LOVELACE)))
                .output(AikenEvaluationOrderTest.stateOut(AikenEvaluationOrderTest.state(java.math.BigInteger.valueOf(Math.max(newPrice, 1))),
                        AikenEvaluationOrderTest.LOVELACE))
                .signer(new org.julclang.ledger.PubKeyHash(signer))
                .buildPlutusData();
    }

    @Test
    void anIllTypedOwnState_crossedWithARefusal_isRefusedByBoth_tracedOnlyByJulc() {
        // #230 review round 5 (Codex D12), an I8 exception in ADR-0026 r7: the Aiken validator decodes the whole own state
        // before the transition (D12 class 2), and JuLC reaches the transition's refusal without reading the bad field.
        // Both refuse; JuLC traces the refusal, the Aiken validator fails at the decode, untraced. Pinned so that a change
        // on either side shows.
        for (Mode m : modes()) {
            EvalResult j = ValidatorTest.evaluate(m.julc(), postOnABytesPrice(0, AikenEvaluationOrderTest.PUBLISHER));
            EvalResult a = ValidatorTest.evaluate(m.aiken(), postOnABytesPrice(0, AikenEvaluationOrderTest.PUBLISHER));
            assertFalse(j.isSuccess(), m.name() + ", JuLC: " + j);
            assertFalse(a.isSuccess(), m.name() + ", Aiken: " + a);
            assertEquals(List.of("price must be positive"), traces(j), m.name());
            assertEquals(List.of(), traces(a), m.name());
        }
        // A missing signer (a good new price): JuLC names the check when traced; the Aiken validator fails at the decode.
        EvalResult j = ValidatorTest.evaluate(traced.julc(), postOnABytesPrice(5, AikenEvaluationOrderTest.STRANGER));
        EvalResult a = ValidatorTest.evaluate(traced.aiken(), postOnABytesPrice(5, AikenEvaluationOrderTest.STRANGER));
        assertFalse(j.isSuccess(), "JuLC: " + j);
        assertFalse(a.isSuccess(), "Aiken: " + a);
        assertEquals(List.of("Post: signed_publisher"), traces(j));
        assertEquals(List.of(), traces(a));
        // The same state well typed: both refuse a price of 0 with the same key (the exception is the decode's alone).
        for (Mode m : modes()) {
            assertEquals(List.of("price must be positive"),
                    traces(same(m, AikenEvaluationOrderTest.spend(PlutusData.constr(0, PlutusData.integer(0)), AikenEvaluationOrderTest.PUBLISHER), false)),
                    m.name());
        }
    }

    // ------------------------------------------------------------------ D9: two malformed boundary arguments

    @Test
    void twoMalformedBoundaryArguments_areRefusedUntracedByBoth_inBothModes() {
        // Codex D9: a datum argument Constr 0 [] and a Post redeemer whose price is bytes. JuLC nests the redeemer's
        // boundary check inside the datum's, so it fails at the datum (HeadList on an empty list); Aiken's validator
        // lowering casts the typed redeemer before the handler body, so it fails at the redeemer (UnIData). The datum
        // argument stays `Option<State>` (the blueprint keeps the state's schema, I1) and the redeemer `Calls` (its
        // schema): checking the datum first would need the redeemer typed `Data`, which the blueprint check refuses.
        // Both refuse, untraced, before the preamble: the order differs and nothing observable does.
        PlutusData ctx = withContextField(withDatumArgument(post(), PlutusData.constr(0)), 1, PlutusData.constr(0, b(new byte[0])));
        for (Mode m : modes()) {
            EvalResult j = ValidatorTest.evaluate(m.julc(), ctx), a = ValidatorTest.evaluate(m.aiken(), ctx);
            assertFalse(j.isSuccess(), m.name() + ", JuLC: " + j);
            assertFalse(a.isSuccess(), m.name() + ", Aiken: " + a);
            assertEquals(List.of(), traces(j), m.name());
            assertEquals(List.of(), traces(a), m.name());
            String je = j instanceof EvalResult.Failure f ? f.error() : j.toString();
            String ae = a instanceof EvalResult.Failure f ? f.error() : a.toString();
            System.out.println("[aiken D9] " + m.name() + ": JuLC fails at " + je + "; Aiken at " + ae);
            assertTrue(je.contains("HeadList"), "JuLC fails at the datum argument first: " + je);
            assertTrue(ae.contains("UnIData"), "Aiken fails at the redeemer first (its lowering casts it before the body): " + ae);
        }
        // Each malformed argument alone is refused by both, untraced (the order cannot change a verdict or a trace).
        for (Mode m : modes()) {
            assertEquals(List.of(), traces(same(m, withDatumArgument(post(), PlutusData.constr(0)), false)), m.name());
            assertEquals(List.of(), traces(same(m, withContextField(post(), 1, PlutusData.constr(0, b(new byte[0]))), false)), m.name());
        }
    }
}
