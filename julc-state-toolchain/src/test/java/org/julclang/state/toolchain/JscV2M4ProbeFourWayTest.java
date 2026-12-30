package org.julclang.state.toolchain;

import org.julclang.state.dsl.v2.Interpreter.BigMapV;
import org.julclang.state.dsl.v2.Interpreter.Bytes;
import org.julclang.state.dsl.v2.Interpreter.Rec;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.math.BigInteger;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.julclang.state.toolchain.FourWay.rec;
import static org.julclang.state.toolchain.JscV2M1aFourWayTest.at;
import static org.julclang.state.toolchain.JscV2M1aFourWayTest.fill;
import static org.julclang.state.toolchain.JscV2M1aFourWayTest.n;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * TEST ONLY (ADR-0026 D10 on M4, #262 r13 C403): the four-way scenarios of examples:dsl-aiken-m4's probe {@code Drawers}
 * (its {@code src/probe/jsc}; never an example, never shipped, never in the size table). Its destroy reads {@code isEmpty}
 * on a BigMap written in the same destroy, through the field of a constructed owned record, which the checker allows: the
 * call is refused by the interpreter, the JVM, the JuLC validator and (with the M4 leg on) the Aiken validator alike, with
 * the same trace list, and bigmap.is_empty's writes conjunct decides it by a verdict in the M4 mutation run.
 */
class JscV2M4ProbeFourWayTest {

    /** The probe's source (examples:dsl-aiken-m4's probe source set). */
    static final Path PROBES = Path.of("../examples/dsl-aiken-m4/src/probe/jsc/org/julclang/state/examples/dsl");
    static final byte[] KEEPER = fill(0xAD), ANN = fill(0xA1), EVE = fill(0xEE);
    static final Map<String, FourWay> LEGS = new LinkedHashMap<>();

    @BeforeAll
    static void build() throws Exception {
        org.julclang.stdlib.Builtins.setCryptoProvider(new org.julclang.state.runtime.CclCryptoProvider());
        if (!LEGS.isEmpty()) return;
        Map<String, String> files = new LinkedHashMap<>();
        files.put("org/julclang/state/examples/dsl/Drawers.jsc", Files.readString(PROBES.resolve("Drawers.jsc")));
        var r = Toolchain.build(files, Map.of());
        assertTrue(r.ok(), r.diagnostics().toString());
        for (var c : r.contracts()) {
            System.out.println("[M4 probe] " + c.name() + ": " + c.scriptSizeBytes() + " bytes (test only)");
            LEGS.put(c.name(), new FourWay(c.name(), files.get("org/julclang/state/examples/dsl/" + c.name() + ".jsc"), c.transitions()));
        }
    }

    static Rec drawer(BigMapV m) {
        return rec("Drawer", Bytes.of(ANN), m);
    }

    static BigMapV map(Object... kv) {
        var m = new LinkedHashMap<Bytes, Object>();
        for (int i = 0; i < kv.length; i += 2) m.put(Bytes.of((byte[]) kv[i]), BigInteger.valueOf(((Number) kv[i + 1]).longValue()));
        return BigMapV.of(m);
    }

    static String ok(String outcome) {
        assertTrue(outcome.startsWith("ok:"), outcome);
        return outcome;
    }

    /**
     * C403: close(true) on an empty drawer is refused with "not empty" by every leg (the write makes the map nonempty);
     * close(false) closes it. bigmap.is_empty's mutant without {@code null_list(m.writes)} answers by the root alone (empty)
     * and accepts close(true): the M4 mutation run's verdict kill of that conjunct.
     */
    @Test
    void drawers_isEmptyOfAMapWrittenInTheDestroy() throws Exception {
        var f = LEGS.get("Drawers");
        Rec keeper = rec("State", Bytes.of(KEEPER));
        f.defaultShared = keeper;
        ok(f.check("init", null, List.of(), at(KEEPER, 0, 0), KEEPER));
        ok(f.check("open", null, List.of(), at(ANN, 0, 0), ANN));
        Rec empty = drawer(map()), some = drawer(map(ANN, 1));
        ok(f.check("close", empty, List.of(false), at(ANN, 0, f.harness.minAda()), ANN));
        ok(f.check("close", some, List.of(false), at(ANN, 0, f.harness.minAda()), ANN));
        assertEquals("refused", f.check("close", empty, List.of(true), at(ANN, 0, f.harness.minAda()), ANN), "close(true) of an empty drawer");
        assertEquals("refused", f.check("close", some, List.of(true), at(ANN, 0, f.harness.minAda()), ANN), "close(true) of a drawer with an entry");
        f.modifierRefused("close", empty, List.of(false), at(EVE, 0, f.harness.minAda()), EVE);
        f.mutants("open", null, List.of(), at(ANN, 0, 0), ANN);
        f.mutants("close", empty, List.of(false), at(ANN, 0, f.harness.minAda()), ANN);
    }

    /**
     * The probe's own instances of the M4 kinds every owned destroy and creation carries, with the vectors their groups cite
     * (as Armory's, JscV2M4KillVectorsTest.armory_closeVault and armory_openVaultUnderA31ByteInstance):
     * <ul>
     *   <li>pay-Drawers-close: a close of a drawer holding -5 ADA (a context the ledger refuses and the harness allows) makes
     *       the payout negative; #pay and payout.paid's positive-amount check each refuse it alone;</li>
     *   <li>alloc-Drawers-close: a close paying the balance less one lovelace (FourWay's payout mutants, at a funded
     *       balance);</li>
     *   <li>underInstance-Drawers: an open naming a 31-byte instance whose reference input holds the policy's token of that
     *       name (JscV2M4KillVectorsTest.underShortInstance).</li>
     * </ul>
     */
    @Test
    void drawers_destroyAndCreationVectors() throws Exception {
        var f = LEGS.get("Drawers");
        f.defaultShared = rec("State", Bytes.of(KEEPER));
        Rec empty = drawer(map()), some = drawer(map(ANN, 1));
        long held = f.harness.minAda() + 5_000_000L;
        ok(f.check("close", some, List.of(false), at(ANN, 0, held), ANN));
        assertEquals("refused", f.check("close", some, List.of(false), at(ANN, 0, -5_000_000L), ANN), "a close of a drawer holding -5 ADA");
        assertEquals("refused", f.check("close", empty, List.of(false), at(ANN, 0, -5_000_000L), ANN), "a close of an empty drawer holding -5 ADA");
        f.mutants("close", some, List.of(false), at(ANN, 0, held), ANN);

        var t = at(ANN, 0, 0);
        var o = f.interp.transition("open", null, List.of(), t);
        var honest = f.ownedTx("open", null, List.of(), t, ANN, true, f.java(o.value()), org.julclang.core.types.JulcList.empty(), o, null);
        byte[] instance = f.harness.instanceId();
        java.util.function.Function<byte[], org.julclang.state.testkit.TxModel> open = id -> {
            var tx = honest.copy();
            if (java.util.Arrays.equals(id, instance)) return tx;
            var r = (org.julclang.core.PlutusData.ConstrData) tx.mintRedeemer;
            var rf = new java.util.ArrayList<>(r.fields());
            assertEquals(org.julclang.core.PlutusData.bytes(instance), rf.get(1), "open's redeemer names the instance at field 1");
            rf.set(1, org.julclang.core.PlutusData.bytes(id));
            tx.mintRedeemer = new org.julclang.core.PlutusData.ConstrData(r.tag(), rf);
            var out = tx.outputs.get(tx.stateOutput);
            var d = (org.julclang.core.PlutusData.ConstrData) ((org.julclang.ledger.OutputDatum.OutputDatumInline) out.datum()).datum();
            var df = new java.util.ArrayList<>(d.fields());
            assertEquals(org.julclang.core.PlutusData.bytes(instance), df.get(0), "the Holding names the instance at field 0");
            df.set(0, org.julclang.core.PlutusData.bytes(id));
            tx.outputs.set(tx.stateOutput, new org.julclang.ledger.TxOut(out.address(), out.value(),
                    new org.julclang.ledger.OutputDatum.OutputDatumInline(new org.julclang.core.PlutusData.ConstrData(d.tag(), df)), out.referenceScript()));
            return tx;
        };
        assertTrue(f.evaluate("open", open.apply(instance)).accepted(), "the honest open");
        var v = f.evaluate("open", JscV2M4KillVectorsTest.underShortInstance(f.harness, open));
        assertTrue(!v.accepted(), "a drawer under a 31-byte instance\n" + v);
    }
}
