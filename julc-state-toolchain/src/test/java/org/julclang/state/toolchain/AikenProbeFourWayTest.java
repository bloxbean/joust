package org.julclang.state.toolchain;

import org.julclang.state.dsl.v2.Interpreter.Bytes;
import org.julclang.state.dsl.v2.Interpreter.Rec;
import org.julclang.state.dsl.v2.Interpreter.Tx;
import org.julclang.state.dsl.v2.Interpreter.ValueV;
import org.julclang.state.dsl.v2.JscModules;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.julclang.state.toolchain.FourWay.rec;
import static org.julclang.state.toolchain.JscV2M1aFourWayTest.at;
import static org.julclang.state.toolchain.JscV2M1aFourWayTest.fill;
import static org.julclang.state.toolchain.JscV2M1aFourWayTest.n;
import static org.julclang.state.toolchain.JscV2M2FourWayTest.ok;
import static org.julclang.state.toolchain.JscV2M2FourWayTest.prefixed;
import static org.julclang.state.toolchain.JscV2M2FourWayTest.vv;
import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * TEST ONLY (ADR-0026 D10, #245): the four-way scenarios of examples:dsl-aiken's M2 probes, {@code Settle} and {@code Booth}
 * (its {@code src/probe/jsc}; never examples, never shipped, never in the size table). Each call below is one on which a
 * single check of the Aiken value library, or a single generated effect check, is the only check that refuses, so the
 * mutation run ({@link AikenLegMutants}) decides that check by a verdict: alone, or as a confirmed member of a D10 group.
 * The values have two policies (P before Q) and two names under Q (A before B), so a check that recurses meets the failing
 * entry in a later policy, at a later name.
 * <p>
 * The JuLC leg is the probes' JuLC build (examples:dsl-aiken's probe source set), on the class path in {@code aikenLegTest}
 * only, so this class runs there (in {@link AikenLegFourWayTest}) and never in {@code test}.
 */
class AikenProbeFourWayTest {

    /** The probes' sources (examples:dsl-aiken's probe source set) and examples/dsl's, for the contracts they import. */
    static final Path PROBES = Path.of("../examples/dsl-aiken/src/probe/jsc/org/julclang/state/examples/dsl");

    /** The test methods {@link AikenLegFourWayTest} requires to run and pass (#234 review C21). */
    static final Set<String> REQUIRED = Set.of("settle_eachValueCheckIsTheOnlyRefusalOfSomeCall",
            "booth_aFeeThatRoundsToZero_andADepositOfAnyAmount", "stashParams_aLaterPolicyOfAnotherLength_isRefused",
            "addrs_storedAddressesCompare_pointerBranchesIncluded");

    static final Map<String, FourWay> LEGS = new LinkedHashMap<>();
    static Map<String, String> SOURCES;
    static Map<String, Map<String, String>> TRANSITIONS = new LinkedHashMap<>();
    static JscModules MODULES;

    static final byte[] OWNER = fill(0x0A), CALLER = fill(0xB0);
    /** P sorts before Q, A before B (unsigned bytewise). */
    static final byte[] P = fill(0x21), Q = fill(0x42);
    static final Bytes A = Bytes.hex("0a"), B = Bytes.hex("0b");
    static final Bytes COIN = Bytes.hex("636f696e");

    @BeforeAll
    static void build() throws Exception {
        org.julclang.stdlib.Builtins.setCryptoProvider(new org.julclang.state.runtime.CclCryptoProvider());
        if (!LEGS.isEmpty()) return;
        var srcs = new LinkedHashMap<String, String>();
        for (String c : List.of("Settle", "Booth", "Addrs")) srcs.put(c + ".jsc", Files.readString(PROBES.resolve(c + ".jsc")));
        for (String c : List.of("Pot", "Stash")) srcs.put(c + ".jsc", Files.readString(JscV2FourWayTest.DSL.resolve(c + ".jsc")));
        Map<String, String> files = new LinkedHashMap<>();
        srcs.forEach((n, t) -> files.put("org/julclang/state/examples/dsl/" + n, t));
        var r = Toolchain.build(files, Map.of());
        assertTrue(r.ok(), r.diagnostics().toString());
        MODULES = JscModules.of(srcs);
        SOURCES = srcs;
        var params = Map.of(
                "Booth", boothConfig(JscV2M2cFourWayTest.inst(JscV2M2cFourWayTest.POT_POLICY, JscV2M2cFourWayTest.POT_ID), POT2, 500));
        for (var c : r.contracts()) {
            TRANSITIONS.put(c.name(), c.transitions());
            if (!List.of("Settle", "Booth", "Addrs").contains(c.name())) continue;
            System.out.println("[probes] " + c.name() + ": " + c.scriptSizeBytes() + " bytes (test only)");
            LEGS.put(c.name(), new FourWay(c.name(), srcs.get(c.name() + ".jsc"), c.transitions(), params.get(c.name()), MODULES));
        }
    }

    static Tx with(FourWay f, byte[] caller, long received, long balance, ValueV offered, ValueV held) {
        return f.funds(at(caller, received, balance), offered, held);
    }

    static String refused(FourWay f, String method, Rec state, List<Object> args, Tx t, byte[] signer, String refusal) throws Exception {
        String outcome = f.check(method, state, args, t, signer);
        assertEquals("refused", outcome, method + args);
        assertTrue(f.lastRefusal.equals(refusal) || f.lastRefusal.endsWith(":" + refusal), method + args + ": " + f.lastRefusal);
        return outcome;
    }

    // ------------------------------------------------------------------ Settle: the value library and the effect checks

    /** A spend redeemer whose last field (assets_in) holds two policies, those policies in descending order. */
    static org.julclang.core.PlutusData descendingAssetsIn(org.julclang.core.PlutusData r) {
        var c = (org.julclang.core.PlutusData.ConstrData) r;
        var fields = new java.util.ArrayList<>(c.fields());
        var m = (org.julclang.core.PlutusData.MapData) fields.get(fields.size() - 1);
        assertEquals(2, m.entries().size(), "the offered value's policies: " + m);
        var es = new java.util.ArrayList<>(m.entries());
        java.util.Collections.reverse(es);
        fields.set(fields.size() - 1, new org.julclang.core.PlutusData.MapData(es));
        return new org.julclang.core.PlutusData.ConstrData(c.constructorTag(), fields);
    }

    /** A spend redeemer whose last field (assets_in) holds one policy with one name, that name's entry repeated. */
    static org.julclang.core.PlutusData repeatedName(org.julclang.core.PlutusData r) {
        var c = (org.julclang.core.PlutusData.ConstrData) r;
        var fields = new java.util.ArrayList<>(c.fields());
        var m = (org.julclang.core.PlutusData.MapData) fields.get(fields.size() - 1);
        assertEquals(1, m.entries().size(), "the offered value's policies: " + m);
        var policy = m.entries().get(0);
        var tokens = (org.julclang.core.PlutusData.MapData) policy.value();
        assertEquals(1, tokens.entries().size(), "the offered value's names: " + tokens);
        var twice = new org.julclang.core.PlutusData.MapData(List.of(tokens.entries().get(0), tokens.entries().get(0)));
        fields.set(fields.size() - 1, new org.julclang.core.PlutusData.MapData(List.of(new org.julclang.core.PlutusData.Pair(policy.key(), twice))));
        return new org.julclang.core.PlutusData.ConstrData(c.constructorTag(), fields);
    }

    static Rec settle(ValueV kept) {
        return rec("State", Bytes.of(OWNER), kept);
    }

    @Test
    void settle_eachValueCheckIsTheOnlyRefusalOfSomeCall() throws Exception {
        var f = LEGS.get("Settle");
        ValueV none = ValueV.NONE;
        Bytes p = Bytes.of(P), q = Bytes.of(Q);
        ValueV kept = vv(P, A, n(1), Q, A, n(1), Q, B, n(1));
        Rec s = settle(kept);
        // #253 r6 C219: BurnInstance (MINT #1: no destroy, so onlyBurns), an arm of the all-constructor inventory.
        f.burnTheInstance(s, OWNER);

        // init stores {p: {a: 1}, q: {a: 1, b: x}}, a negative x too.
        ok(f.check("init", null, List.of(p, q, A, B, n(1)), with(f, OWNER, 0, 0, none, none), OWNER));
        ok(f.check("init", null, List.of(p, q, A, B, n(-1)), with(f, OWNER, 0, 0, none, none), OWNER));

        // Checked inputs: a Hash of 27 or 29 bytes is refused by its #input check alone (the value operations take a policy
        // of up to 32 bytes). The lengths keep each Value in the same order bytewise and in canonical CBOR (shorter keys
        // first), so a validator without the check computes the datum or the verdict the transaction carries.
        Bytes p27 = Bytes.of(java.util.Arrays.copyOf(P, 27)), q29 = Bytes.of(JscV2M2FourWayTest.bytes(29, 0x42));
        refused(f, "init", null, List.of(p27, q, A, B, n(1)), with(f, OWNER, 0, 0, none, none), OWNER, "input:p");
        refused(f, "init", null, List.of(p, q29, A, B, n(1)), with(f, OWNER, 0, 0, none, none), OWNER, "input:q");
        refused(f, "covers", s, List.of(p27, q, A, B, n(1)), with(f, CALLER, 0, 0, none, none), null, "input:p");
        refused(f, "covers", s, List.of(p, q29, A, B, n(1)), with(f, CALLER, 0, 0, none, none), null, "input:q");
        refused(f, "holds", settle(vv(p27.value(), A, n(1), Q, A, n(1))), List.of(p27, A), with(f, CALLER, 0, 0, none, none), null,
                "input:p");

        // value.covers' recursions: the shortfall at the later name of the later policy (k = 2).
        ok(f.check("covers", s, List.of(p, q, A, B, n(1)), with(f, CALLER, 0, 0, none, none), null));
        refused(f, "covers", s, List.of(p, q, A, B, n(2)), with(f, CALLER, 0, 0, none, none), null, "not covered");

        // value.non_negative_tokens' recursion: the stored value's negative quantity at the later name of the later policy.
        ok(f.check("holds", s, List.of(p, A), with(f, CALLER, 0, 0, none, none), null));
        refused(f, "holds", s, List.of(p, B), with(f, CALLER, 0, 0, none, none), null, "not held");
        assertEquals("refused", f.check("holds", settle(vv(P, A, n(1), Q, A, n(1), Q, B, n(-1))), List.of(p, A),
                with(f, CALLER, 0, 0, none, none), null));

        // value.acceptable and value.tokens_ok: two accepts that cancel at (q, b); the call is offered {p: {a: 1}, q: {a: 1}}.
        ValueV offered = vv(P, A, n(1), Q, A, n(1));
        ok(f.check("take", s, List.of(p, q, A, B, n(0)), with(f, CALLER, 0, 0, offered, none), CALLER));
        // #245 r2 (D10, value.wire_policies' order operand): the same call with the redeemer's offered value (assets_in, the
        // redeemer's last field) holding its two policies in descending order. from_wire refuses it (JuLC's
        // ValueAdapter.fromWire alike); a from_wire without the order check rebuilds the canonical value and accepts the call.
        f.txTweak = tx -> tx.spendRedeemers.replaceAll((ref, r) -> descendingAssetsIn(r));
        try {
            f.transactionLevel("take", s, List.of(p, q, A, B, n(0)), with(f, CALLER, 0, 0, offered, none), CALLER);
        } finally {
            f.txTweak = null;
        }
        refused(f, "take", s, List.of(p, q, A, B, n(1)), with(f, CALLER, 0, 0, offered, none), CALLER, "domain:accept");
        refused(f, "take", s, List.of(p, q, A, B, n(-1)), with(f, CALLER, 0, 0, offered, none), CALLER, "domain:accept");
        // ADR-0026 r14 (#234 V208): offered less than the two accepts, refused by take's #funds check alone and by the settle
        // alone (group funds-Settle-take).
        refused(f, "take", s, List.of(p, q, A, B, n(0)), with(f, CALLER, 0, 0, vv(P, A, n(1)), none), CALLER, "domain:accepted");

        // One accept: #accept (a negative quantity) and #funds, value.same's (offered nothing), each with the settle (groups
        // settle-take1 and same-take1).
        ok(f.check("take1", s, List.of(p, A, n(1)), with(f, CALLER, 0, 0, vv(P, A, n(1)), none), CALLER));
        // #245 r2 (D10, value.wire_tokens' repeated-name operand): the same call with the redeemer's offered value holding
        // its one name twice, {p: [(a, 1), (a, 1)]}. from_wire refuses it (JuLC's ValueAdapter.fromWire alike); a from_wire
        // without the lookup puts the name once, rebuilding the honest {p: {a: 1}}, and accepts the call.
        f.txTweak = tx -> tx.spendRedeemers.replaceAll((ref, r) -> repeatedName(r));
        try {
            f.transactionLevel("take1", s, List.of(p, A, n(1)), with(f, CALLER, 0, 0, vv(P, A, n(1)), none), CALLER);
        } finally {
            f.txTweak = null;
        }
        refused(f, "take1", s, List.of(p, A, n(-1)), with(f, CALLER, 0, 0, none, none), CALLER, "domain:accept");
        refused(f, "take1", s, List.of(p, A, n(1)), with(f, CALLER, 0, 0, none, none), CALLER, "domain:accepted");
        // A reserved name of the own policy, offered as accepted: refused by #accept alone and by the settle alone
        // (method_value mode 1); #funds holds (accepted == offered).
        byte[] ownPolicy = f.harness.policy();
        Bytes reserved = Bytes.of(prefixed(29, 0x4F));
        refused(f, "take1", s, List.of(f.ownPolicy(), reserved, n(1)), with(f, CALLER, 0, 0, vv(ownPolicy, reserved, n(1)), none),
                CALLER, "domain:accept");

        // One send of the own policy's token: a reserved name, a negative quantity (groups settle-give and sendable-give).
        byte[] own = f.harness.policy();
        ValueV ownHeld = vv(own, COIN, n(5));
        ok(f.check("give", s, List.of(COIN, n(3)), with(f, CALLER, 0, 3_000_000, none, ownHeld), CALLER));
        // #245 r7 (the coordinator's ruling): give's ledger-shaped base. Settle's policy mints nothing but its instance, so
        // the instance can hold none of its own tokens: a give of 0 (value.asset of a zero quantity is the empty value) is
        // the one give the ledger admits.
        ok(f.check("give", s, List.of(COIN, n(0)), with(f, CALLER, 0, 3_000_000, none, none), CALLER));
        for (List<Object> bad : List.<List<Object>>of(List.of(Bytes.of(prefixed(29, 0x4F)), n(1)), List.of(Bytes.of(f.harness.instanceId()), n(1)),
                List.of(COIN, n(-1)))) {
            refused(f, "give", s, bad, with(f, CALLER, 0, 3_000_000, none, ownHeld), CALLER, "domain:send");
        }

        // #245 C81: the value library's checks at their edges, each the only refusal of some call, alone or in a D10 group
        // with what masks it. value.contains_raw's sign check on b: covering a negative quantity (ValueContains refuses it).
        refused(f, "covers", s, List.of(p, q, A, B, n(-1)), with(f, CALLER, 0, 0, none, none), null, "domain:covers");
        // A 33-byte name, refused by insert_raw's key check alone and by valid's (covers' operands) alone (group name33-covers).
        assertEquals("refused", f.check("covers", s, List.of(p, q, Bytes.of(JscV2M2FourWayTest.bytes(33, 0x0A)), B, n(1)),
                with(f, CALLER, 0, 0, none, none), null));
        // A 33-byte policy: covers' #input check, insert_raw's and valid's policy checks (group policy33-covers).
        refused(f, "covers", s, List.of(Bytes.of(JscV2M2FourWayTest.bytes(33, 0x01)), q, A, B, n(1)), with(f, CALLER, 0, 0, none, none),
                null, "input:p");
        // value.reserved's length: a one-byte name of the own policy starting with 0x4F is no reserved kind, sent.
        byte[] oh = new byte[]{0x4F};
        ok(f.check("give", s, List.of(Bytes.of(oh), n(1)), with(f, CALLER, 0, 3_000_000, none, vv(own, oh, n(5))), CALLER));
        // value.acceptable_asset's and value.tokens_ok's own-policy condition: a 32-byte name under another policy is accepted.
        byte[] n32 = JscV2M2FourWayTest.bytes(32, 0x33);
        ok(f.check("take1", s, List.of(p, Bytes.of(n32), n(1)), with(f, CALLER, 0, 0, vv(P, n32, n(1)), none), CALLER));
        ok(f.check("take", s, List.of(p, q, Bytes.of(n32), B, n(0)), with(f, CALLER, 0, 0, vv(P, n32, n(1), Q, n32, n(1)), none), CALLER));
        // value.tokens_ok's reserved check and method_value's (group accept-reserved-take): take accepting, as a computed
        // value, a reserved name of the own policy, offered.
        Bytes res29 = Bytes.of(prefixed(29, 0x4F));
        refused(f, "take", s, List.of(f.ownPolicy(), q, res29, B, n(0)), with(f, CALLER, 0, 0, vv(own, res29.value(), n(1), Q, res29.value(), n(1)), none),
                CALLER, "domain:accept");
        // value.acceptable_asset's q > 0 and method_value's (group accept-negative-take1): take1 accepting -1, offered -1,
        // the instance holding 1 (a withdrawal by a negative accept).
        refused(f, "take1", s, List.of(p, A, n(-1)), with(f, CALLER, 0, 0, vv(P, A, n(-1)), vv(P, A, n(1))), CALLER, "domain:accept");
        // value.acceptable_asset's policy length, take1's #input check and method_value's lovelace check (group
        // accept-ada-take1): take1 accepting lovelace.
        refused(f, "take1", s, List.of(Bytes.of(new byte[0]), Bytes.of(new byte[0]), n(1)), with(f, CALLER, 0, 0, vv(new byte[0], new byte[0], n(1)), none),
                CALLER, "input:p");
        // Each value operation's own check of its operands (groups site-<k>): honest, then a 33-byte policy.
        for (int k = 0; k < 10; k++) {
            ok(f.check("site", s, List.of(p, A, n(k)), with(f, CALLER, 0, 0, none, none), null));
            refused(f, "site", s, List.of(Bytes.of(JscV2M2FourWayTest.bytes(33, 0x01)), A, n(k)), with(f, CALLER, 0, 0, none, none), null, "input:p");
        }

        f.mutants("init", null, List.of(p, q, A, B, n(1)), with(f, OWNER, 0, 0, none, none), OWNER);
        f.mutants("covers", s, List.of(p, q, A, B, n(1)), with(f, CALLER, 0, 0, none, none), null);
        f.mutants("holds", s, List.of(p, A), with(f, CALLER, 0, 0, none, none), null);
        f.mutants("take", s, List.of(p, q, A, B, n(0)), with(f, CALLER, 0, 0, offered, none), CALLER);
        f.mutants("take1", s, List.of(p, A, n(1)), with(f, CALLER, 0, 0, vv(P, A, n(1)), none), CALLER);
        f.mutants("give", s, List.of(COIN, n(3)), with(f, CALLER, 0, 3_000_000, none, ownHeld), CALLER);
        f.mutants("site", s, List.of(p, A, n(4)), with(f, CALLER, 0, 0, none, none), null);
        JscV2M2FourWayTest.report(f);
    }

    // ------------------------------------------------------------------ Booth: a fee that rounds to zero

    /** #245 C81: another pot instance (the pot's policy, another name), Booth's pot2. */
    static final org.julclang.state.dsl.v2.Interpreter.InstV POT2 = JscV2M2cFourWayTest.inst(JscV2M2cFourWayTest.POT_POLICY,
            JscV2M2FourWayTest.bytes(32, 0x5A));

    static Rec boothConfig(Object pot, Object pot2, int bps) {
        return rec("Config", pot, pot2, n(bps));
    }

    // ------------------------------------------------------------------ Addrs: address equality with staking pointers

    static org.julclang.state.dsl.v2.Interpreter.AddrV pointer(long slot, long tx, long cert) {
        return new org.julclang.state.dsl.v2.Interpreter.AddrV(new org.julclang.state.dsl.v2.Interpreter.CredV(false, Bytes.of(OWNER)),
                org.julclang.state.dsl.v2.Interpreter.Opt.some(new org.julclang.state.dsl.v2.Interpreter.StakePtr(java.math.BigInteger.valueOf(slot),
                        java.math.BigInteger.valueOf(tx), java.math.BigInteger.valueOf(cert))));
    }

    static org.julclang.state.dsl.v2.Interpreter.AddrV staked(byte[] stake) {
        return new org.julclang.state.dsl.v2.Interpreter.AddrV(new org.julclang.state.dsl.v2.Interpreter.CredV(false, Bytes.of(OWNER)),
                org.julclang.state.dsl.v2.Interpreter.Opt.some(new org.julclang.state.dsl.v2.Interpreter.StakeHash(
                        new org.julclang.state.dsl.v2.Interpreter.CredV(false, Bytes.of(stake)))));
    }

    static Rec addrs(Object a, Object b) {
        return rec("State", Bytes.of(OWNER), a, b);
    }

    /**
     * #245 r2 (D10): address.same_address's pointer branches, each the only check that decides some call. A stored state is
     * not a checked input, so a staking pointer reaches the comparison here (on Wards every compared address is a checked
     * input, and address_ok refuses a pointer).
     */
    @Test
    void addrs_storedAddressesCompare_pointerBranchesIncluded() throws Exception {
        var f = LEGS.get("Addrs");
        var p123 = pointer(1, 2, 3);
        var p124 = pointer(1, 2, 4);
        var hashed = staked(CALLER);
        // The init's arguments are checked inputs: a pointer is refused there.
        ok(f.check("init", null, List.of(hashed, hashed), at(OWNER, 0, 0), OWNER));
        // #253 r6 C219: BurnInstance (MINT #1: no destroy, so onlyBurns), an arm of the all-constructor inventory.
        f.burnTheInstance(addrs(hashed, hashed), OWNER);
        refused(f, "init", null, List.of(p123, hashed), at(OWNER, 0, 0), OWNER, "input:a");
        refused(f, "init", null, List.of(hashed, p123), at(OWNER, 0, 0), OWNER, "input:b");
        // Two pointers: equal (same_pointer, true), and different at the certificate index (same_pointer, false).
        ok(f.check("same", addrs(p123, p123), List.of(), at(CALLER, 0, 0), null));
        refused(f, "same", addrs(p123, p124), List.of(), at(CALLER, 0, 0), null, "different");
        refused(f, "differ", addrs(p123, p123), List.of(), at(CALLER, 0, 0), null, "the same");
        ok(f.check("differ", addrs(p123, p124), List.of(), at(CALLER, 0, 0), null));
        // A staking hash against a pointer, and a pointer against a staking hash: different (no credential compared).
        ok(f.check("differ", addrs(hashed, p123), List.of(), at(CALLER, 0, 0), null));
        ok(f.check("differ", addrs(p123, hashed), List.of(), at(CALLER, 0, 0), null));
        refused(f, "same", addrs(hashed, p123), List.of(), at(CALLER, 0, 0), null, "different");
        // Two staking hashes, the same and different.
        ok(f.check("same", addrs(hashed, hashed), List.of(), at(CALLER, 0, 0), null));
        ok(f.check("differ", addrs(hashed, staked(OWNER)), List.of(), at(CALLER, 0, 0), null));
        // #245 r3 C103: a key and a script credential of the same hash bytes are different payment credentials
        // (same_credential_data's ta == tb decides it alone), in both orders, with their differ controls.
        var keyed = new org.julclang.state.dsl.v2.Interpreter.AddrV(new org.julclang.state.dsl.v2.Interpreter.CredV(false, Bytes.of(OWNER)),
                org.julclang.state.dsl.v2.Interpreter.Opt.NONE);
        var scripted = new org.julclang.state.dsl.v2.Interpreter.AddrV(new org.julclang.state.dsl.v2.Interpreter.CredV(true, Bytes.of(OWNER)),
                org.julclang.state.dsl.v2.Interpreter.Opt.NONE);
        refused(f, "same", addrs(keyed, scripted), List.of(), at(CALLER, 0, 0), null, "different");
        refused(f, "same", addrs(scripted, keyed), List.of(), at(CALLER, 0, 0), null, "different");
        ok(f.check("differ", addrs(keyed, scripted), List.of(), at(CALLER, 0, 0), null));
        ok(f.check("differ", addrs(scripted, keyed), List.of(), at(CALLER, 0, 0), null));
        ok(f.check("same", addrs(scripted, scripted), List.of(), at(CALLER, 0, 0), null));
        // #245 r3 C103: an enterprise address against one with a staking hash, the same payment credential: different
        // (same_stake's tb == 1 decides the enterprise-first order alone; the staked-first order its other branch).
        refused(f, "same", addrs(keyed, hashed), List.of(), at(CALLER, 0, 0), null, "different");
        refused(f, "same", addrs(hashed, keyed), List.of(), at(CALLER, 0, 0), null, "different");
        ok(f.check("differ", addrs(keyed, hashed), List.of(), at(CALLER, 0, 0), null));
        ok(f.check("differ", addrs(hashed, keyed), List.of(), at(CALLER, 0, 0), null));
        ok(f.check("same", addrs(keyed, keyed), List.of(), at(CALLER, 0, 0), null));
        f.mutants("init", null, List.of(hashed, hashed), at(OWNER, 0, 0), OWNER);
        f.mutants("same", addrs(p123, p123), List.of(), at(CALLER, 0, 0), null);
        f.mutants("differ", addrs(p123, p124), List.of(), at(CALLER, 0, 0), null);
        JscV2M2FourWayTest.report(f);
    }

    @Test
    void booth_aFeeThatRoundsToZero_andADepositOfAnyAmount() throws Exception {
        var f = LEGS.get("Booth");
        Rec booth = rec("State", Bytes.of(OWNER), n(0));
        ok(f.check("init", null, List.of(), at(OWNER, 0, 0), OWNER));
        // #253 r6 C219: BurnInstance (MINT #1: no destroy, so onlyBurns), an arm of the all-constructor inventory.
        f.burnTheInstance(booth, OWNER);
        // feeBps 500: a price of 20 or more pays a fee of at least 1; under 20 the fee rounds to 0.
        ok(f.check("sell", booth, List.of(n(10_000_000)), at(CALLER, 10_000_000, 0), CALLER));
        ok(f.check("sell", booth, List.of(n(20)), at(CALLER, 20, 0), CALLER));
        refused(f, "sell", booth, List.of(n(19)), at(CALLER, 19, 0), CALLER, "the fee rounds to zero");
        refused(f, "sell", booth, List.of(n(10)), at(CALLER, 10, 0), CALLER, "the fee rounds to zero");
        refused(f, "sell", booth, List.of(n(10_000_000)), at(CALLER, 9_999_999, 0), CALLER, "pay exactly the price");
        // tip: the deposit's own checks alone (a zero deposit is not depositable; a negative one neither).
        ok(f.check("tip", booth, List.of(n(1_000)), at(CALLER, 1_000, 0), CALLER));
        refused(f, "tip", booth, List.of(n(0)), at(CALLER, 0, 0), CALLER, "domain:deposit");
        refused(f, "tip", booth, List.of(n(-5)), at(CALLER, 0, 0), CALLER, "domain:deposit");
        // feeBps 0 and 10000 are refused by the init's require alone (a Booth leg per params).
        for (int bps : new int[]{0, 10_000}) {
            var g = new FourWay("Booth", SOURCES.get("Booth.jsc"), TRANSITIONS.get("Booth"),
                    boothConfig(JscV2M2cFourWayTest.inst(JscV2M2cFourWayTest.POT_POLICY, JscV2M2cFourWayTest.POT_ID), POT2, bps), MODULES);
            refused(g, "init", null, List.of(), at(OWNER, 0, 0), OWNER, "fee in (0, 100%)");
        }
        f.mutants("sell", booth, List.of(n(10_000_000)), at(CALLER, 10_000_000, 0), CALLER);
        f.mutants("tip", booth, List.of(n(1_000)), at(CALLER, 1_000, 0), CALLER);
        // #245 C88 and C81: tip2, two deposits in one call, into the pot and pot2 (another instance of the pot's policy).
        ok(f.check("tip2", booth, List.of(n(1_000), n(2_000)), at(CALLER, 3_000, 0), CALLER));
        refused(f, "tip2", booth, List.of(n(0), n(2_000)), at(CALLER, 2_000, 0), CALLER, "domain:deposit");
        refused(f, "tip2", booth, List.of(n(1_000), n(0)), at(CALLER, 1_000, 0), CALLER, "domain:deposit");
        refused(f, "tip2", booth, List.of(n(-5), n(2_000)), at(CALLER, 0, 0), CALLER, "domain:deposit");
        refused(f, "tip2", booth, List.of(n(1_000), n(-5)), at(CALLER, 0, 0), CALLER, "domain:deposit");
        f.mutants("tip2", booth, List.of(n(1_000), n(2_000)), at(CALLER, 3_000, 0), CALLER);
        // Booth legs whose params make one of made_all's checks the only refusal (or the only difference) of a call.
        var pot = JscV2M2cFourWayTest.inst(JscV2M2cFourWayTest.POT_POLICY, JscV2M2cFourWayTest.POT_ID);
        // The differential row of made_all's distinct (#245 C88): pot2 is the pot, so tip2 deposits into it twice, which both
        // interpreters compute and both validators refuse (the Aiken leg compares the verdicts and the refusals' traces, in
        // both builds).
        var g = new FourWay("Booth", SOURCES.get("Booth.jsc"), TRANSITIONS.get("Booth"), boothConfig(pot, pot, 500), MODULES);
        g.transactionLevel("tip2", booth, List.of(n(1_000), n(2_000)), at(CALLER, 3_000, 0), CALLER);
        // pot2 is the pot's instance name under another policy (distinct's policy comparison): accepted.
        g = new FourWay("Booth", SOURCES.get("Booth.jsc"), TRANSITIONS.get("Booth"),
                boothConfig(pot, JscV2M2cFourWayTest.inst(JscV2M2FourWayTest.bytes(28, 0x5B), JscV2M2cFourWayTest.POT_ID), 500), MODULES);
        ok(g.check("tip2", booth, List.of(n(1_000), n(2_000)), at(CALLER, 3_000, 0), CALLER));
        // The pot named as the booth's own instance, under the pot's policy (not_self's policy comparison): accepted.
        g = new FourWay("Booth", SOURCES.get("Booth.jsc"), TRANSITIONS.get("Booth"),
                boothConfig(JscV2M2cFourWayTest.inst(JscV2M2cFourWayTest.POT_POLICY, f.harness.instanceId()), POT2, 500), MODULES);
        assertArrayEquals(f.harness.instanceId(), g.harness.instanceId(), "every Booth leg makes the same instance");
        ok(g.check("tip", booth, List.of(n(1_000)), at(CALLER, 1_000, 0), CALLER));
        // A pot whose instance name has 31 bytes (no init checks it; made_all's length check alone refuses the deposit).
        g = new FourWay("Booth", SOURCES.get("Booth.jsc"), TRANSITIONS.get("Booth"),
                boothConfig(JscV2M2cFourWayTest.inst(JscV2M2cFourWayTest.POT_POLICY, JscV2M2FourWayTest.bytes(31, 0x1D)), POT2, 500), MODULES);
        g.transactionLevel("tip", booth, List.of(n(1_000)), at(CALLER, 1_000, 0), CALLER);
        // made_all's not_self, under a counterfactual own hash (AikenLeg.OWN_AS: both validators read this contract's own
        // hash as the pot's policy), which no ledger can hold: a params field naming the contract's own policy. A tip into
        // the pot (another instance name under that policy) is accepted by both, which d.instance == id decides; a tip into
        // the booth itself (the pot named as the booth, under that policy) is refused by both, which not_self decides.
        var seen = new java.util.ArrayList<Boolean>();
        AikenLeg.OWN_AS.set(JscV2M2cFourWayTest.POT_POLICY);
        AikenLeg.OWN_AS_JULC.set(seen);
        try {
            ok(f.check("tip", booth, List.of(n(1_000)), at(CALLER, 1_000, 0), CALLER));
            assertTrue(seen.isEmpty() || seen.getFirst(), "under the pot's policy as its own, the JuLC validator accepts a tip into the pot: " + seen);
            seen.clear();
            g = new FourWay("Booth", SOURCES.get("Booth.jsc"), TRANSITIONS.get("Booth"),
                    boothConfig(JscV2M2cFourWayTest.inst(JscV2M2cFourWayTest.POT_POLICY, f.harness.instanceId()), POT2, 500), MODULES);
            g.transactionLevel("tip", booth, List.of(n(1_000)), at(CALLER, 1_000, 0), CALLER);
            assertTrue(!seen.contains(true), "under the pot's policy as its own, the JuLC validator refuses a tip into itself: " + seen);
        } finally {
            AikenLeg.OWN_AS.remove();
            AikenLeg.OWN_AS_JULC.remove();
        }
        JscV2M2FourWayTest.report(f);
    }

    // ------------------------------------------------------------------ value.ledger_policies' recursion (Stash's params)

    @Test
    void stashParams_aLaterPolicyOfAnotherLength_isRefused() throws Exception {
        // examples/dsl's Stash, whose params hold a Value: a Value whose later policy is 29 bytes long is refused by the init
        // (input:params) on every leg, and the validators refuse the state its init would make without the check (the first
        // policy of another length is JscV2M2cFourWayTest's). The policies are chosen so that the state's held Value is in
        // the same order bytewise (the Value's) and in canonical CBOR (the inline datum's, shorter keys first): h (28 bytes
        // of 0x6F), then 28 bytes of 0x70, then 29 bytes of 0x71. So only the policy-length walk (ledger_policies' recursion)
        // refuses it: a validator without that walk computes the very datum the output carries (D10, #245).
        byte[] h = fill(0x6F);
        byte[] later = JscV2M2FourWayTest.bytes(29, 0x71);
        Rec params = JscV2M2cFourWayTest.stashParams(vv(JscV2M2cFourWayTest.TOKEN_POLICY, JscV2M2cFourWayTest.N01, n(1),
                later, JscV2M2cFourWayTest.N01, n(1)), h);
        Rec unchecked = rec("State", n(7), vv(h, JscV2M2cFourWayTest.N01, n(1), JscV2M2cFourWayTest.TOKEN_POLICY,
                JscV2M2cFourWayTest.N01, n(1), later, JscV2M2cFourWayTest.N01, n(1)));
        var w = new FourWay("Stash", SOURCES.get("Stash.jsc"), TRANSITIONS.get("Stash"), params, MODULES);
        int runs = w.validatorRuns;
        assertEquals("refused", w.check("init", null, List.of(), at(fill(0x0A), 0, 0), fill(0x0A), unchecked));
        assertEquals("input:params", w.lastRefusal);
        assertEquals(runs + 1, w.validatorRuns, "the mint validator ran on the unchecked writer's output");
    }
}
