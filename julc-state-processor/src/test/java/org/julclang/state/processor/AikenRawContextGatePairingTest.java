package org.julclang.state.processor;

import org.julclang.core.PlutusData;
import org.julclang.core.Program;
import org.julclang.core.text.UplcParser;
import org.julclang.ledger.Address;
import org.julclang.ledger.Credential;
import org.julclang.ledger.OutputDatum;
import org.julclang.ledger.ScriptHash;
import org.julclang.ledger.TxId;
import org.julclang.ledger.TxInInfo;
import org.julclang.ledger.TxOut;
import org.julclang.ledger.TxOutRef;
import org.julclang.ledger.Value;
import org.julclang.testkit.ScriptContextTestBuilder;
import org.junit.jupiter.api.Test;

import java.math.BigInteger;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;

/**
 * #253 r6 (the coordinator's ruling): the raw-context gate pairs a JuLC and an Aiken evaluation only within one build
 * identity (the class output's trace setting, recorded when the test compiled it). A suite that evaluates a traced and a
 * quiet build one after the other forms the traced pair and the quiet pair, never the quiet JuLC with the traced Aiken; a
 * validator with no recorded identity fails the gate.
 */
class AikenRawContextGatePairingTest {
    /** Accepts, tracing {@code t} when given (a traced build's accepting run names its checks alike on both backends). */
    static Program accepting(String trace) {
        return UplcParser.parseProgram(trace == null ? "(program 1.1.0 (lam ctx (con unit ())))"
                : "(program 1.1.0 (lam ctx [(force (builtin trace)) (con string \"" + trace + "\") (con unit ())]))");
    }

    static Path out(boolean aiken) throws Exception {
        Path out = Files.createTempDirectory("joust-gate-pairing-");
        Files.createDirectories(out.resolve("META-INF/joust"));
        if (aiken) Files.createDirectories(out.resolve("META-INF/joust/onchain"));
        return out;
    }

    static PlutusData context() {
        return context(7, 7);
    }

    /**
     * A spend of an input holding {@code held}, with the script info's datum argument {@code argument}: ledger-shaped when
     * they are equal, else off-ledger (a datum argument other than the spent input's datum).
     */
    static PlutusData context(int argument, int held) {
        var ref = new TxOutRef(new TxId(new byte[32]), BigInteger.ZERO);
        PlutusData datum = PlutusData.constr(0, PlutusData.integer(held));
        var own = new TxOut(new Address(new Credential.ScriptCredential(new ScriptHash(new byte[28])), Optional.empty()),
                Value.lovelace(BigInteger.valueOf(2_000_000)), new OutputDatum.OutputDatumInline(datum), Optional.empty());
        return ScriptContextTestBuilder.spending(ref, PlutusData.constr(0, PlutusData.integer(argument))).redeemer(PlutusData.constr(0))
                .input(new TxInInfo(ref, own)).output(own).buildPlutusData();
    }

    /** A JuLC and an Aiken program of one quiet build, registered under {@code name}. */
    static Program[] pair(String name, String julcTrace, String aikenTrace) throws Exception {
        Program j = accepting(julcTrace), a = accepting(aikenTrace);
        Path jo = out(false), ao = out(true);
        AikenRawContextGate.compiled(jo, List.of());
        AikenRawContextGate.compiled(ao, List.of("-Ajoust.onchain=aiken"));
        AikenRawContextGate.loaded(j, jo, "t." + name + "Validator");
        AikenRawContextGate.loaded(a, ao, "t." + name + "Validator");
        return new Program[]{j, a};
    }

    static void spend(Program[] p, PlutusData ctx) {
        AikenRawContextGate.evaluate(p[0], ctx);
        AikenRawContextGate.evaluate(p[1], ctx);
    }

    static int[] traceTally() {
        int[] t = AikenRawContextGate.TRACE_TALLY.getOrDefault(AikenRawContextGatePairingTest.class.getName(), new int[3]);
        synchronized (t) {
            return t.clone();
        }
    }

    @Test
    void anOffLedgerBase_neverStandsInForALedgerShapedOne_ofTheSameShape() throws Exception {
        // #253 r7 C332 (Codex's reproduction): two accepting validators whose traces differ, a dishonest spend (the datum
        // argument 8, the input holding 7: off-ledger) and then an honest one (7, 7). The honest base has the same purpose
        // skeleton: it must still be trace-compared, and so fail. #253 r8 (ADR-0026 r36/r37 rule 8, F61): an off-ledger
        // context's complete traces are compared where both accept too, so the dishonest base fails as well.
        Program[] p = pair("Dedup", "check: ok", "check: other");
        var off = assertThrows(AssertionError.class, () -> spend(p, context(8, 7)));
        assertTrue(off.getMessage().contains("[base]: both accept with different complete trace lists") && off.getMessage().contains("an off-ledger base"),
                off.getMessage());
        var e = assertThrows(AssertionError.class, () -> spend(p, context(7, 7)));
        assertTrue(e.getMessage().contains("[base]: both accept with different complete trace lists"), e.getMessage());
    }

    @Test
    void bothOrders_checkEachExactBaseOnce() throws Exception {
        // #253 r7 C332: either order, each exact base counted once in its kind (ledger-shaped, off-ledger), and the same
        // base again not at all.
        for (boolean dishonestFirst : new boolean[]{true, false}) {
            Program[] p = pair("Order" + dishonestFirst, "check: ok", "check: ok");
            int[] before = traceTally();
            PlutusData off = context(8, 7), on = context(7, 7);
            spend(p, dishonestFirst ? off : on);
            spend(p, dishonestFirst ? on : off);
            spend(p, on);
            spend(p, off);
            int[] after = traceTally();
            assertEquals(1, after[0] - before[0], "ledger-shaped bases, dishonest first: " + dishonestFirst);
            assertEquals(1, after[1] - before[1], "off-ledger bases, dishonest first: " + dishonestFirst);
        }
    }

    @Test
    void twoBuildsEvaluatedOneAfterTheOther_pairWithinTheirBuildIdentity_only() throws Exception {
        Program tj = accepting("check: ok"), ta = accepting("check: ok"), qj = accepting(null), qa = accepting(null);
        Path tjo = out(false), tao = out(true), qjo = out(false), qao = out(true);
        AikenRawContextGate.compiled(tjo, List.of("-Ajoust.traces=true"));
        AikenRawContextGate.compiled(tao, List.of("-Ajoust.onchain=aiken", "-Ajoust.traces=true"));
        AikenRawContextGate.compiled(qjo, List.of());
        AikenRawContextGate.compiled(qao, List.of("-Ajoust.onchain=aiken"));
        AikenRawContextGate.loaded(tj, tjo, "t.Pairing" + "Validator");
        AikenRawContextGate.loaded(ta, tao, "t.Pairing" + "Validator");
        AikenRawContextGate.loaded(qj, qjo, "t.Pairing" + "Validator");
        AikenRawContextGate.loaded(qa, qao, "t.Pairing" + "Validator");
        PlutusData ctx = context();
        int before = AikenRawContextGate.PAIRS.size();
        // The suite's order: each build's JuLC, then each build's Aiken (the order that once paired quiet JuLC with traced
        // Aiken). Every pair formed compares complete traces; a cross-mode pair would differ on the base and fail here.
        assertDoesNotThrow(() -> {
            AikenRawContextGate.evaluate(tj, ctx);
            AikenRawContextGate.evaluate(qj, ctx);
            AikenRawContextGate.evaluate(ta, ctx);
            AikenRawContextGate.evaluate(qa, ctx);
        });
        var formed = AikenRawContextGate.PAIRS.subList(before, AikenRawContextGate.PAIRS.size());
        assertEquals(2, formed.size(), "the traced pair and the quiet pair");
        assertSame(tj, formed.get(0)[0]);
        assertSame(ta, formed.get(0)[1]);
        assertSame(qj, formed.get(1)[0]);
        assertSame(qa, formed.get(1)[1]);
    }

    @Test
    void aTracedPairWhoseTracesDiffer_failsTheGate() throws Exception {
        Program j = accepting("check: ok"), a = accepting("check: other");
        Path jo = out(false), ao = out(true);
        AikenRawContextGate.compiled(jo, List.of("-Ajoust.traces=true"));
        AikenRawContextGate.compiled(ao, List.of("-Ajoust.traces=true"));
        AikenRawContextGate.loaded(j, jo, "t.Differ" + "Validator");
        AikenRawContextGate.loaded(a, ao, "t.Differ" + "Validator");
        PlutusData ctx = context();
        AikenRawContextGate.evaluate(j, ctx);
        var e = assertThrows(AssertionError.class, () -> AikenRawContextGate.evaluate(a, ctx));
        assertTrue(e.getMessage().contains("both accept with different complete trace lists"), e.getMessage());
    }

    @Test
    void aValidatorWithNoBuildIdentity_failsClosed() throws Exception {
        Program j = accepting(null);
        Path jo = out(false);   // never compiled through AikenTestSupport: no trace setting recorded
        AikenRawContextGate.loaded(j, jo, "t.Unknown" + "Validator");
        var e = assertThrows(AssertionError.class, () -> AikenRawContextGate.evaluate(j, context()));
        assertTrue(e.getMessage().contains("no recorded build identity"), e.getMessage());
    }
}
