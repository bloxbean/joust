package org.julclang.state.toolchain;

import org.julclang.core.PlutusData;
import org.julclang.state.dsl.v2.Interpreter.Bytes;
import org.julclang.state.dsl.v2.Interpreter.MapV;
import org.julclang.state.dsl.v2.Interpreter.Opt;
import org.julclang.state.dsl.v2.Interpreter.Rec;
import org.julclang.state.dsl.v2.Interpreter.Tx;
import org.julclang.state.dsl.v2.Interpreter.ValueV;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Callable;

import static org.julclang.core.PlutusData.bytes;
import static org.julclang.core.PlutusData.constr;
import static org.julclang.core.PlutusData.integer;
import static org.julclang.state.toolchain.FourWay.*;
import static org.julclang.state.toolchain.JscV2M1aFourWayTest.*;
import static org.julclang.state.toolchain.JscV2M2cFourWayTest.*;
import static org.julclang.state.toolchain.JscV2M2FourWayTest.vv;
import static org.julclang.state.toolchain.JscV2M2bFourWayTest.council;
import static org.julclang.state.toolchain.JscV2M2bFourWayTest.keyCred;
import static org.julclang.state.toolchain.JscV2M2bFourWayTest.keys;
import static org.julclang.state.toolchain.JscV2M2bFourWayTest.treasury;
import static org.junit.jupiter.api.Assertions.*;

/**
 * ADR-0026 M2, the forcing guards. The dsl's Aiken emitter decodes some checked inputs only to refuse them: a binding
 * {@code let x = dec(...)} kept by {@code expect j__seq(x)} and never used again (a params field the body reads through
 * its typed record, a read state the body reads by field). Nothing but that forcing refuses such an input when it is
 * malformed, so an emitter change or an Aiken optimiser change that dropped the forcing would accept what the JuLC
 * validator refuses (I2). Each class of such site gets a vector here with the forced value malformed and otherwise unused:
 * the call the interpreters accept, its transaction evaluated on validators applied to (or reading) the malformed data,
 * refused by both (the Aiken leg, in aikenLegTest, checks Aiken's verdict and trace class against JuLC's on each one).
 * Each class also has an honest control on the same raw path, accepted. The sites, as the M2 contracts emit them:
 * <ul>
 *   <li>an Int params field ({@code j__int(params.f)}): Treasury.pay (maxPayout), Council's withinCap invariant (cap),
 *   Stall.init and sell (feeBps), Tipper.tip (cap), Kiosk.buy (maxAgeMs);</li>
 *   <li>an Instance params field ({@code dec__instance(params.f)}): Stall.sell (pot), Tipper.tip (jar);</li>
 *   <li>a Hash and a Value params field ({@code dec__key}, {@code to_wire}): Stash.init (h, v);</li>
 *   <li>a read state ({@code dec__<C>__state(read)}): Kiosk.buy (Oracle's, also in JscV2M2cHostileInputTest), Tipper.tip
 *   (Tips'), StashReader.peek (Stash's): another constructor tag, a missing and an extra field.</li>
 * </ul>
 * What could drop a forcing: Aiken's optimiser removes a cast round trip ({@code i_data(un_i_data(d))} becomes {@code d},
 * so the decode checks nothing), and would remove an unused binding of a term it took for pure. Every decoder above tests
 * the constructor itself before it unwraps ({@code j__int}, {@code j__bytes}, {@code dec__*}), and Aiken applies an
 * argument before the body, so {@code j__seq}'s argument is evaluated where it stands; these vectors pin that down per
 * site. The support library's own forcing sites (lib/joust/effects.ak's seq, seq_bool) have unit tests of the same
 * property (seq_keeps_a_failing_value_evaluated, seq_bool_keeps_a_failing_value_evaluated) and are argued in D10Lists.
 */
class JscV2M2ForcingGuardTest {

    @BeforeAll
    static void build() throws Exception {
        JscV2M2bFourWayTest.build();
        JscV2M2cFourWayTest.build();
    }

    static final PlutusData NOT_AN_INT = bytes(new byte[]{1});

    static PlutusData with(PlutusData c, int i, PlutusData x) {
        return JscV2M2cHostileInputTest.with(c, i, x);
    }

    static PlutusData without(PlutusData c, int i) {
        var fs = new ArrayList<>(((PlutusData.ConstrData) c).fields());
        fs.remove(i);
        return new PlutusData.ConstrData(((PlutusData.ConstrData) c).constructorTag(), fs);
    }

    static PlutusData plus(PlutusData c, PlutusData x) {
        var fs = new ArrayList<>(((PlutusData.ConstrData) c).fields());
        fs.add(x);
        return new PlutusData.ConstrData(((PlutusData.ConstrData) c).constructorTag(), fs);
    }

    static PlutusData retag(PlutusData c, int tag) {
        return new PlutusData.ConstrData(tag, ((PlutusData.ConstrData) c).fields());
    }

    /** The params malformed at field {@code i} (to {@code x}) refuse {@code call}; the honest params, on the same path, accept it. */
    static int paramsGuard(FourWay f, String what, int i, PlutusData x, Callable<String> call) throws Exception {
        PlutusData honest = f.raw(f.params);
        f.rawExpectRefusal = false;
        String ok = f.withRawParams(honest, call);
        assertTrue(ok.startsWith("ok:"), f.name + ": the honest params on the raw path: " + ok + " " + f.lastVerdict);
        f.rawExpectRefusal = true;
        try {
            f.withRawParams(with(honest, i, x), () -> {
                String out = call.call();
                assertFalse(f.lastVerdict.accepted(), f.name + ": " + what + " accepted (" + out + ")");
                return out;
            });
        } finally {
            f.rawExpectRefusal = false;
        }
        System.out.println("[M2 forcing guard] " + f.name + ": " + what + " refused; the honest params accepted on the same path");
        return 1;
    }

    @Test
    void anIntParamsField_decodedOnlyToBeChecked_refusesItsCall() throws Exception {
        int n = 0;
        var t = JscV2M2bFourWayTest.LEGS.get("Treasury");
        Rec council = treasury(keys(JscV2M2bFourWayTest.A, JscV2M2bFourWayTest.B, JscV2M2bFourWayTest.C), 2, false);
        n += paramsGuard(t, "Treasury.pay with a maxPayout that is not an Int", 1, NOT_AN_INT, () -> t.as(List.of(JscV2M2bFourWayTest.A, JscV2M2bFourWayTest.C), null).rawCall("pay", council,
                List.of(Bytes.of(JscV2M2bFourWayTest.BOB), JscV2M2bFourWayTest.ada(10)), at(JscV2M2bFourWayTest.A, 0, 500_000_000), JscV2M2bFourWayTest.A));
        var c = JscV2M2bFourWayTest.LEGS.get("Council");
        Rec s = council(keyCred(JscV2M2bFourWayTest.KEEPER), keys(JscV2M2bFourWayTest.A,
                JscV2M2bFourWayTest.B), 1, n(0));
        n += paramsGuard(c, "Council.spend with a cap that is not an Int (the withinCap invariant)", 3, NOT_AN_INT, () -> c.as(List.of(JscV2M2bFourWayTest.K1, JscV2M2bFourWayTest.K3), null).rawCall("spend", s,
                List.of(keys(JscV2M2bFourWayTest.BOB), JscV2M2bFourWayTest.ada(10)), at(JscV2M2bFourWayTest.K1, 0, 100_000_000),
                JscV2M2bFourWayTest.K1));
        var st = JscV2M2cFourWayTest.LEGS.get("Stall");
        Rec stall = rec("State", Bytes.of(fill(0x0A)), n(0));
        n += paramsGuard(st, "Stall.init with a feeBps that is not an Int", 1, NOT_AN_INT, () -> st.rawCall("init", null, List.of(),
                at(fill(0x0A), 0, 0), fill(0x0A)));
        n += paramsGuard(st, "Stall.sell with a feeBps that is not an Int", 1, NOT_AN_INT, () -> st.rawCall("sell", stall,
                List.of(ada(10)), at(BUYER, 10_000_000, 0), BUYER));
        var tp = JscV2M2cFourWayTest.LEGS.get("Tipper");
        Rec tipper = rec("State", Bytes.of(fill(0x0A)), ada(5), Bytes.hex("00"));
        Rec emptyJar = rec("Tips.State", Bytes.of(fill(0x0A)), MapV.EMPTY, ValueV.NONE, Opt.NONE);
        n += paramsGuard(tp, "Tipper.tip with a cap that is not an Int", 1, NOT_AN_INT, () -> tp.rawCall("tip", tipper,
                List.of(Bytes.of(B), Bytes.hex(""), ada(2)), jar(funds(tp, at(BUYER, 2_000_000, 5_000_000), ValueV.NONE, ValueV.NONE), emptyJar), BUYER));
        var k = JscV2M2cFourWayTest.LEGS.get("Kiosk");
        Rec shop = rec("State", Bytes.of(fill(0x0A)), n(0));
        Rec fresh = rec("Oracle.State", Bytes.of(PUB), n(3_000_000), T0.subtract(n(60_000)));
        n += paramsGuard(k, "Kiosk.buy with a maxAgeMs that is not an Int", 1, NOT_AN_INT, () -> k.rawCall("buy", shop,
                List.of(n(2)), reading(at(BUYER, 6_000_000, 0), fresh), BUYER));
        assertEquals(6, n);
    }

    @Test
    void anInstanceHashOrValueParamsField_decodedOnlyToBeChecked_refusesItsCall() throws Exception {
        int n = 0;
        PlutusData shortInstance = constr(0, bytes(new byte[28]), bytes(new byte[31]));
        var st = JscV2M2cFourWayTest.LEGS.get("Stall");
        Rec stall = rec("State", Bytes.of(fill(0x0A)), n(0));
        n += paramsGuard(st, "Stall.sell with a pot of a 31-byte instance", 0, shortInstance, () -> st.rawCall("sell", stall,
                List.of(ada(10)), at(BUYER, 10_000_000, 0), BUYER));
        var tp = JscV2M2cFourWayTest.LEGS.get("Tipper");
        Rec tipper = rec("State", Bytes.of(fill(0x0A)), ada(5), Bytes.hex("00"));
        Rec emptyJar = rec("Tips.State", Bytes.of(fill(0x0A)), MapV.EMPTY, ValueV.NONE, Opt.NONE);
        n += paramsGuard(tp, "Tipper.tip with a jar of a 31-byte instance", 0, shortInstance, () -> tp.rawCall("tip", tipper,
                List.of(Bytes.of(B), Bytes.hex(""), ada(2)), jar(funds(tp, at(BUYER, 2_000_000, 5_000_000), ValueV.NONE, ValueV.NONE), emptyJar), BUYER));
        var sh = JscV2M2cFourWayTest.LEGS.get("Stash");
        n += paramsGuard(sh, "Stash.init with a 27-byte h", 1, bytes(new byte[27]), () -> sh.rawCall("init", null, List.of(),
                at(fill(0x0A), 0, 0), fill(0x0A)));
        n += paramsGuard(sh, "Stash.init with a v that is not a Value", 0, integer(1), () -> sh.rawCall("init", null, List.of(),
                at(fill(0x0A), 0, 0), fill(0x0A)));
        assertEquals(4, n);
    }

    /**
     * #245 r2 (D10, address.credential_data's constructor check): Aiken does not decode a validator's params (its handlers'
     * redeemers and the states it reads are decoded in full), so the generated params check is the only refusal of a
     * Credential params field of another constructor with a 28-byte hash: Treasury's guardian and Council's auditor, each
     * at the init (check__config, "#params:mint0.0"). The JuLC validator's AddressAdapter.credentialOk refuses it alike.
     */
    @Test
    void aCredentialParamsField_ofAnotherConstructor_refusesTheInit() throws Exception {
        int n = 0;
        PlutusData tag2 = constr(2, bytes(fill(0x6A)));
        var t = JscV2M2bFourWayTest.LEGS.get("Treasury");
        n += paramsGuard(t, "Treasury.init with a guardian of constructor 2", 0, tag2, () -> t.rawCall("init", null,
                List.of(keys(JscV2M2bFourWayTest.A, JscV2M2bFourWayTest.B), n(1)), at(JscV2M2bFourWayTest.A, 500_000_000, 0), JscV2M2bFourWayTest.A));
        var c = JscV2M2bFourWayTest.LEGS.get("Council");
        n += paramsGuard(c, "Council.init with an auditor of constructor 2", 2, tag2, () -> c.rawCall("init", null,
                List.of(keys(JscV2M2bFourWayTest.A, JscV2M2bFourWayTest.B), n(1), keyCred(JscV2M2bFourWayTest.KEEPER)),
                at(OWNER, 0, 0), OWNER));
        assertEquals(2, n);
    }

    /**
     * #245 r3 C105: auth.authorized's constructor check, on the paths that reach it with an undecoded credential (Aiken does
     * not decode a validator's params). Treasury.freeze with a guardian of constructor 2 over the guardian's own 28-byte
     * hash (not the contract's script, not a verifier), the guardian's constructor-1 twin withdrawn from: no withdrawal key
     * is that credential. Council.audit with an auditor of constructor 2 over the auditor's key hash, the auditor signing.
     * Both validators refuse each (Aiken's expect tag == 0 || tag == 1; JuLC's authorized switch), the honest params, on
     * the same path, are accepted. Each refusal also kills the D10 groups auth-tag2-Treasury and auth-tag2-Council: without
     * the constructor check, Aiken's two-way when takes the credential for Script(hash) and refuses only through withdrawn.
     */
    @Test
    void anAuthorizedParamsCredential_ofAnotherConstructor_isRefusedByAuthorized() throws Exception {
        int n = 0;
        var t = JscV2M2bFourWayTest.LEGS.get("Treasury");
        Rec board = treasury(keys(JscV2M2bFourWayTest.A, JscV2M2bFourWayTest.B, JscV2M2bFourWayTest.C), 2, false);
        n += paramsGuard(t, "Treasury.freeze with a guardian of constructor 2 (its tag-1 twin withdrawn from)", 0,
                constr(2, bytes(JscV2M2bFourWayTest.GUARDIAN)), () -> t.as(List.of(), List.of(JscV2M2bFourWayTest.GUARDIAN))
                        .rawCall("freeze", board, List.of(true), null, JscV2M2bFourWayTest.A));
        var c = JscV2M2bFourWayTest.LEGS.get("Council");
        Rec s = council(keyCred(JscV2M2bFourWayTest.KEEPER), keys(JscV2M2bFourWayTest.A, JscV2M2bFourWayTest.B), 1,
                JscV2M2bFourWayTest.ada(20));
        n += paramsGuard(c, "Council.audit with an auditor of constructor 2 (the auditor signing)", 2,
                constr(2, bytes(JscV2M2bFourWayTest.AUDITOR)), () -> c.as(null, null).rawCall("audit", s, List.of(), null,
                        JscV2M2bFourWayTest.AUDITOR));
        assertEquals(2, n);
    }

    /**
     * #245 r2 (D10, reads.foreign_state's instance length): Kiosk's oracle params field with a 31-byte instance, and the
     * reference input holding a token of that 31-byte name under the oracle's policy (no Oracle validator mints one: the
     * transaction is the harness's). foreign_state's length check is its only refusal (Kiosk.buy decodes no Instance
     * params field); JuLC's foreignState refuses it alike. The honest params, on the same path, are accepted.
     */
    @Test
    void aReadInstanceOfAnotherLength_isRefusedByTheRead() throws Exception {
        var k = JscV2M2cFourWayTest.LEGS.get("Kiosk");
        Rec shop = rec("State", Bytes.of(fill(0x0A)), n(0));
        Rec fresh = rec("Oracle.State", Bytes.of(PUB), n(3_000_000), T0.subtract(n(60_000)));
        byte[] id31 = JscV2M2FourWayTest.bytes(31, 0x0D);
        PlutusData short31 = constr(0, bytes(ORACLE_POLICY), bytes(id31));
        // Only on the malformed params (the honest control reads the honest oracle).
        k.txTweak = tx -> tx.referenceInputs.replaceAll(in -> {
            if (k.rawParams == null || !k.rawParams.equals(with(k.raw(k.params), 0, short31))) return in;
            var o = in.resolved();
            if (org.julclang.state.api.Assets.quantity(o.value(), ORACLE_POLICY, ORACLE_ID).signum() == 0) return in;
            var v = org.julclang.state.api.Assets.add(org.julclang.state.api.Assets.lovelace(org.julclang.state.api.Assets.lovelaceOf(o.value())),
                    org.julclang.state.api.Assets.of(ORACLE_POLICY, id31, java.math.BigInteger.ONE));
            return new org.julclang.ledger.TxInInfo(in.outRef(), new org.julclang.ledger.TxOut(o.address(), v, o.datum(), o.referenceScript()));
        });
        try {
            int n = paramsGuard(k, "Kiosk.buy reading an oracle of a 31-byte instance", 0, short31,
                    () -> k.rawCall("buy", shop, List.of(n(2)), reading(at(BUYER, 6_000_000, 0), fresh), BUYER));
            assertEquals(1, n);
        } finally {
            k.txTweak = null;
        }
    }

    /** Malformed shapes of the honest read-state data {@code honest}: another tag, a missing field, an extra field. */
    static Map<String, PlutusData> shapes(PlutusData honest) {
        var m = new LinkedHashMap<String, PlutusData>();
        m.put("a read state of tag 1", retag(honest, 1));
        m.put("a read state missing its last field", without(honest, ((PlutusData.ConstrData) honest).fields().size() - 1));
        m.put("a read state with an extra field", plus(honest, integer(0)));
        return m;
    }

    @Test
    void aReadStateOfAnotherShape_whoseDecodedValueIsUnused_refusesItsCall() throws Exception {
        int refused = 0;
        // Tipper.tip reads Tips' state (only credits.size).
        var tp = JscV2M2cFourWayTest.LEGS.get("Tipper");
        Rec tipper = rec("State", Bytes.of(fill(0x0A)), ada(5), Bytes.hex("00"));
        Rec emptyJar = rec("Tips.State", Bytes.of(fill(0x0A)), MapV.EMPTY, ValueV.NONE, Opt.NONE);
        Tx t = jar(funds(tp, at(BUYER, 2_000_000, 5_000_000), ValueV.NONE, ValueV.NONE), emptyJar);
        List<Object> args = List.of(Bytes.of(B), Bytes.hex(""), ada(2));
        PlutusData jar = tp.memoData(emptyJar);
        assertTrue(tp.readerRaw("tip", tipper, args, t, "jar", jar, BUYER), "Tipper: the honest read state " + tp.lastVerdict);
        for (var e : shapes(jar).entrySet()) {
            assertFalse(tp.readerRaw("tip", tipper, args, t, "jar", e.getValue(), BUYER), "Tipper: " + e.getKey() + " " + tp.lastVerdict);
            refused++;
        }
        // StashReader.peek reads Stash's state (only n).
        var r = JscV2M2cFourWayTest.LEGS.get("StashReader");
        Rec reader = rec("State", n(0));
        Rec made = rec("Stash.State", n(7), vv(TOKEN_POLICY, N01, n(1), fill(0x71), N01, n(1)));
        Tx p = at(BUYER, 0, 0).withReads(Map.of("stash", made));
        PlutusData stash = r.memoData(made);
        assertTrue(r.readerRaw("peek", reader, List.of(), p, "stash", stash, null), "StashReader: the honest read state " + r.lastVerdict);
        var bad = shapes(stash);
        bad.put("a read state whose unread Value is an integer", with(stash, 1, integer(1)));
        for (var e : bad.entrySet()) {
            assertFalse(r.readerRaw("peek", reader, List.of(), p, "stash", e.getValue(), null), "StashReader: " + e.getKey() + " " + r.lastVerdict);
            refused++;
        }
        assertEquals(7, refused);
        System.out.println("[M2 forcing guard] Tipper.tip, StashReader.peek: " + refused + " read states of another shape refused (their decoded"
                + " value unused); the honest ones accepted");
    }
}
