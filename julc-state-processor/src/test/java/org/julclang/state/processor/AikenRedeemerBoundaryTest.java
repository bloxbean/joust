package org.julclang.state.processor;

import org.julclang.core.PlutusData;
import org.julclang.core.Program;
import org.julclang.ledger.OutputDatum;
import org.julclang.ledger.PubKeyHash;
import org.julclang.ledger.TxInInfo;
import org.julclang.ledger.TxOut;
import org.julclang.processor.JulcAnnotationProcessor;
import org.julclang.testkit.ScriptContextTestBuilder;
import org.julclang.testkit.ValidatorTest;
import org.julclang.vm.EvalResult;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import java.util.List;
import java.util.Optional;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Review round 3 on #230 (Codex D4, the boundary of every purpose): a spend handler whose only call has no fields leaves
 * the redeemer unused, and Aiken drops an unused argument's cast (F30), while JuLC's compiler checks the redeemer against
 * its declared type (StrictBoundaryGenerator: the one constructor, tag 0, no fields) before the handler runs. Fixture
 * {@code bump} (one action without arguments), traces on; JuLC against Aiken on raw redeemers and datum arguments.
 */
class AikenRedeemerBoundaryTest {

    static final byte[] OWNER = AikenEvaluationOrderTest.fill(28, 0x0B);
    static final long LOVELACE = 5_000_000;

    static Program julc;
    static Program aiken;

    @BeforeAll
    static void build() throws Exception {
        var built = AikenBackendEndToEndTest.build("bump", true);
        assertTrue(built.result().success(), built.result().errors().toString());
        aiken = AikenEvaluationOrderTest.loadAiken(built.result().out(), "t.aiken.BumpValidator");
        String java = AikenTestSupport.marked(AikenTestSupport.resource("aiken/bump/Bump.java.txt"), null);
        // JuLC resolves explicit imports only (the fixture's wildcard serves the Aiken build).
        java = java.replace("import org.julclang.state.api.*;", "import org.julclang.state.api.Action;\n"
                + "import org.julclang.state.api.Init;\nimport org.julclang.state.api.SignedBy;\nimport org.julclang.state.api.StateContract;");
        var r = AikenTestSupport.compile(List.of(AikenTestSupport.source("t/aiken/Bump.java", java)), List.of("-Ajoust.traces=true"),
                List.of(new JoustProcessor(), new JulcAnnotationProcessor()));
        assertTrue(r.success(), r.errors().toString());
        julc = load(r.out());
    }

    static Program load(java.nio.file.Path out) throws Exception {
        try (var loader = new java.net.URLClassLoader(new java.net.URL[]{out.toUri().toURL()}, AikenRedeemerBoundaryTest.class.getClassLoader())) {
            var script = org.julclang.state.runtime.ValidatorScripts.load(loader.loadClass("t.aiken.BumpValidator"));
            return org.julclang.core.flat.UplcFlatDecoder.decodeProgram(
                    AikenEvaluationOrderTest.unwrapCbor(java.util.HexFormat.of().parseHex(script.getCborHex())));
        }
    }

    static PlutusData state(long n) {
        return PlutusData.constr(0, PlutusData.bytes(OWNER), PlutusData.integer(n));
    }

    static TxOut stateOut(PlutusData datum) {
        TxOut o = AikenEvaluationOrderTest.stateOut(datum, LOVELACE);
        return new TxOut(o.address(), o.value(), new OutputDatum.OutputDatumInline(datum), Optional.empty());
    }

    /** Step: the instance at n = 0 continues at n = 1, signed by the owner, with the redeemer {@code redeemer}. */
    static PlutusData step(PlutusData redeemer) {
        return ScriptContextTestBuilder.spending(AikenEvaluationOrderTest.OWN, state(0)).redeemer(redeemer)
                .input(new TxInInfo(AikenEvaluationOrderTest.OWN, stateOut(state(0))))
                .output(stateOut(state(1)))
                .signer(new PubKeyHash(OWNER))
                .buildPlutusData();
    }

    static EvalResult same(PlutusData ctx, boolean accepted) {
        EvalResult j = ValidatorTest.evaluate(julc, ctx), a = ValidatorTest.evaluate(aiken, ctx);
        assertEquals(accepted, j.isSuccess(), "JuLC: " + j);
        assertEquals(accepted, a.isSuccess(), "Aiken: " + a);
        assertEquals(j.traces(), a.traces(), "the Aiken validator traces as the JuLC one does: " + a);
        return j;
    }

    static final PlutusData I7 = PlutusData.integer(7);

    @Test
    void theOnlyCall_withoutFields_isAcceptedByBoth() {
        same(step(PlutusData.constr(0)), true);
    }

    @Test
    void anUnusedRedeemer_isStillCheckedAsJulcsBoundaryChecksIt() {
        for (PlutusData r : List.of(PlutusData.constr(0, I7), PlutusData.constr(1), PlutusData.constr(5, I7), I7,
                PlutusData.bytes(new byte[0]), PlutusData.list())) {
            same(step(r), false);
        }
    }

    @Test
    void theDatumArgument_isCheckedHereToo() {
        PlutusData base = step(PlutusData.constr(0));
        for (PlutusData d : List.of(I7, PlutusData.constr(0), PlutusData.constr(1, I7), PlutusData.constr(2), PlutusData.constr(0, I7, I7))) {
            same(AikenLedgerValueParityM1Test.withDatumArgument(base, d), false);
        }
        same(AikenLedgerValueParityM1Test.withDatumArgument(base, PlutusData.constr(0, I7)), true);
        same(AikenLedgerValueParityM1Test.withDatumArgument(base, PlutusData.constr(1)), true);
    }
}
