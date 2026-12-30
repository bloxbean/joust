package org.julclang.state.processor;

import org.julclang.core.PlutusData;
import org.julclang.ledger.Address;
import org.julclang.ledger.Credential;
import org.julclang.ledger.OutputDatum;
import org.julclang.ledger.PolicyId;
import org.julclang.ledger.ScriptHash;
import org.julclang.ledger.TokenName;
import org.julclang.ledger.TxId;
import org.julclang.ledger.TxInInfo;
import org.julclang.ledger.TxOut;
import org.julclang.ledger.TxOutRef;
import org.julclang.ledger.Value;
import org.julclang.state.testkit.RawContexts;
import org.julclang.state.testkit.RawContextsExtra;
import org.julclang.state.testkit.RawInner;
import org.julclang.state.testkit.StateHarness;
import org.julclang.testkit.ScriptContextTestBuilder;
import org.junit.jupiter.api.Test;

import java.math.BigInteger;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.julclang.core.Program;
import org.julclang.core.text.UplcParser;
import org.julclang.core.text.UplcPrettyPrinter;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;

/**
 * #253 r7 (the coordinator's condition on RawInner, the gate's half): the processor gate gives the inner-constructor
 * family a position only through RawInner (RawInnerTest pins what that position covers), and only on the arm a
 * description names (none here: fail closed); the OutputDatum wrapper's tag ({@code resolved datum tag N}) is no
 * position in the gate, by either overload.
 */
class AikenRawContextGateInnerTest {
    static final byte[] OWN = StateHarness.fill(28, 0x3C), ID = StateHarness.fill(32, 0x11);

    static PlutusData spend() {
        PlutusData state = PlutusData.constr(0, PlutusData.bytes(ID), PlutusData.integer(7));
        var at = new Address(new Credential.ScriptCredential(new ScriptHash(OWN)), Optional.empty());
        Value v = Value.lovelace(BigInteger.valueOf(2_000_000)).merge(Value.singleton(new PolicyId(OWN), new TokenName(ID), BigInteger.ONE));
        var ref = new TxOutRef(new TxId(StateHarness.fill(32, 0x05)), BigInteger.ZERO);
        return ScriptContextTestBuilder.spending(ref, state).redeemer(PlutusData.constr(0))
                .input(new TxInInfo(ref, new TxOut(at, v, new OutputDatum.OutputDatumInline(state), Optional.empty())))
                .output(new TxOut(at, v, new OutputDatum.OutputDatumInline(state), Optional.empty())).buildPlutusData();
    }

    @Test
    void theWrappersTag_isNoPosition_andTheInnerFamilyNeedsTheDescribedArm() {
        PlutusData ctx = spend();
        var tags = RawContexts.variants(ctx).stream().filter(v -> v.list().equals("inputs") && v.name().matches("inputs 0: resolved datum tag \\d+")).toList();
        assertFalse(tags.isEmpty());
        for (var v : tags) {
            assertNull(AikenRawContextGate.purposePosition(v, ctx), v.name());
            assertNull(AikenRawContextGate.refuseMoreClass(v, ctx, null, null), v.name());
        }
        // The inner family: judged by RawInner on the described arm only; without a description, no position.
        var inner = RawContextsExtra.variants(ctx).stream().filter(v -> RawInner.INNER.matcher(v.name()).matches()).toList();
        assertFalse(inner.isEmpty());
        for (var v : inner) assertNull(AikenRawContextGate.refuseMoreClass(v, ctx, null, null), v.name());
    }

    /** A spend whose script info's datum argument is not the spent input's datum (LedgerShape.scriptInfo: off-ledger). */
    static PlutusData offLedger() {
        PlutusData ctx = spend();
        var sc = (PlutusData.ConstrData) ctx;
        var si = (PlutusData.ConstrData) sc.fields().get(2);
        var info = new PlutusData.ConstrData(1, List.of(si.fields().get(0), PlutusData.constr(0, PlutusData.constr(1))));
        return new PlutusData.ConstrData(0, List.of(sc.fields().get(0), sc.fields().get(1), info));
    }

    /** Accepts exactly {@code ctx} (equalsData), refusing every other context, untraced. */
    static Program acceptingOnly(PlutusData ctx) {
        String data = UplcPrettyPrinter.print(new Program(1, 1, 0, new org.julclang.core.Term.Const(new org.julclang.core.Constant.DataConst(ctx)))).text().strip();
        String literal = data.substring(data.indexOf("(con data"), data.lastIndexOf(')'));
        return UplcParser.parseProgram("(program 1.1.0 (lam ctx (force [(force (builtin ifThenElse)) [(builtin equalsData) ctx " + literal
                + "] (delay (con unit ())) (delay (error))])))");
    }

    static Program acceptingAll() {
        return UplcParser.parseProgram("(program 1.1.0 (lam ctx (con unit ())))");
    }

    static Path out(boolean aiken) throws Exception {
        Path out = Files.createTempDirectory("joust-gate-offledger-");
        Files.createDirectories(out.resolve("META-INF/joust"));
        if (aiken) Files.createDirectories(out.resolve("META-INF/joust/onchain"));
        AikenRawContextGate.compiled(out, List.of());
        return out;
    }

    @Test
    void onAnOffLedgerBase_anAikenOnlyAcceptanceFailsTheGate() throws Exception {
        PlutusData base = offLedger();
        assertNotNull(org.julclang.state.testkit.LedgerShape.scriptInfo(base), "the base is off-ledger");
        Program j = acceptingOnly(base), a = acceptingAll();
        assertTrue(org.julclang.testkit.ValidatorTest.evaluate(j, base).isSuccess(), "JuLC accepts its base");
        AikenRawContextGate.loaded(j, out(false), "t.OffAcceptValidator");
        AikenRawContextGate.loaded(a, out(true), "t.OffAcceptValidator");
        AikenRawContextGate.evaluate(j, base);
        var e = assertThrows(AssertionError.class, () -> AikenRawContextGate.evaluate(a, base));
        assertTrue(e.getMessage().contains("ACCEPTS what the JuLC validator refuses (I2, on an off-ledger context"), e.getMessage());
    }

    @Test
    void onAnOffLedgerBase_anAikenOnlyRefusalIsCountedPerOccurrence_neverClassified() throws Exception {
        PlutusData base = offLedger();
        Program j = acceptingAll(), a = acceptingOnly(base);
        AikenRawContextGate.loaded(j, out(false), "t.OffRefuseValidator");
        AikenRawContextGate.loaded(a, out(true), "t.OffRefuseValidator");
        int before = AikenRawContextGate.OFF_LEDGER_REFUSALS.size();
        AikenRawContextGate.evaluate(j, base);
        AikenRawContextGate.evaluate(a, base);   // every edit refused by Aiken alone: pinned rows, no problem
        List<String> rows;
        synchronized (AikenRawContextGate.OFF_LEDGER_REFUSALS) {
            rows = List.copyOf(AikenRawContextGate.OFF_LEDGER_REFUSALS.subList(before, AikenRawContextGate.OFF_LEDGER_REFUSALS.size()));
        }
        assertFalse(rows.isEmpty());
        String digest = org.julclang.state.testkit.DataKey.digest(base);
        for (String r : rows) {
            String[] f = r.split("\t");
            assertEquals(5, f.length, r);
            assertEquals("AikenRawContextGateInnerTest", f[0]);
            assertEquals("default", f[1]);
            assertEquals(digest, f[3], "the base's identity");
        }
        // Compared as a multiset: one occurrence fewer, or one more, is a problem; the same rows are none.
        assertEquals(List.of(), AikenRawContextGate.offLedgerRefusalProblems("T", rows, rows));
        var fewer = rows.subList(1, rows.size());
        assertEquals(1, AikenRawContextGate.offLedgerRefusalProblems("T", rows, fewer).size());
        var twice = new java.util.ArrayList<>(rows);
        twice.add(rows.get(0));
        var p = AikenRawContextGate.offLedgerRefusalProblems("T", twice, rows);
        assertEquals(1, p.size());
        assertTrue(p.get(0).contains(digest) && p.get(0).contains("2 seen, 1 pinned"), p.get(0));
    }
}
