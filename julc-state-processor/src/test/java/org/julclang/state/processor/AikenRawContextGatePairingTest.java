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
        var ref = new TxOutRef(new TxId(new byte[32]), BigInteger.ZERO);
        PlutusData datum = PlutusData.constr(0, PlutusData.integer(7));
        var own = new TxOut(new Address(new Credential.ScriptCredential(new ScriptHash(new byte[28])), Optional.empty()),
                Value.lovelace(BigInteger.valueOf(2_000_000)), new OutputDatum.OutputDatumInline(datum), Optional.empty());
        return ScriptContextTestBuilder.spending(ref, datum).redeemer(PlutusData.constr(0)).input(new TxInInfo(ref, own)).output(own).buildPlutusData();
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
