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
            "booth_aFeeThatRoundsToZero_andADepositOfAnyAmount", "stashParams_aLaterPolicyOfAnotherLength_isRefused");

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
        for (String c : List.of("Settle", "Booth")) srcs.put(c + ".jsc", Files.readString(PROBES.resolve(c + ".jsc")));
        for (String c : List.of("Pot", "Stash")) srcs.put(c + ".jsc", Files.readString(JscV2FourWayTest.DSL.resolve(c + ".jsc")));
        Map<String, String> files = new LinkedHashMap<>();
        srcs.forEach((n, t) -> files.put("org/julclang/state/examples/dsl/" + n, t));
        var r = Toolchain.build(files, Map.of());
        assertTrue(r.ok(), r.diagnostics().toString());
        MODULES = JscModules.of(srcs);
        SOURCES = srcs;
        var params = Map.of(
                "Booth", rec("Config", JscV2M2cFourWayTest.inst(JscV2M2cFourWayTest.POT_POLICY, JscV2M2cFourWayTest.POT_ID), n(500)));
        for (var c : r.contracts()) {
            TRANSITIONS.put(c.name(), c.transitions());
            if (!List.of("Settle", "Booth").contains(c.name())) continue;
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
        refused(f, "take", s, List.of(p, q, A, B, n(1)), with(f, CALLER, 0, 0, offered, none), CALLER, "domain:accept");
        refused(f, "take", s, List.of(p, q, A, B, n(-1)), with(f, CALLER, 0, 0, offered, none), CALLER, "domain:accept");
        // ADR-0026 r14 (#234 V208): offered less than the two accepts, refused by take's #funds check alone and by the settle
        // alone (group funds-Settle-take).
        refused(f, "take", s, List.of(p, q, A, B, n(0)), with(f, CALLER, 0, 0, vv(P, A, n(1)), none), CALLER, "domain:accepted");

        // One accept: #accept (a negative quantity) and #funds, value.same's (offered nothing), each with the settle (groups
        // settle-take1 and same-take1).
        ok(f.check("take1", s, List.of(p, A, n(1)), with(f, CALLER, 0, 0, vv(P, A, n(1)), none), CALLER));
        refused(f, "take1", s, List.of(p, A, n(-1)), with(f, CALLER, 0, 0, none, none), CALLER, "domain:accept");
        refused(f, "take1", s, List.of(p, A, n(1)), with(f, CALLER, 0, 0, none, none), CALLER, "domain:accepted");
        // A reserved name of the own policy, offered as accepted: refused by #accept alone and by the settle alone
        // (method_value mode 1); #funds holds (accepted == offered).
        byte[] ownPolicy = f.harness.policy();
        Bytes reserved = Bytes.of(prefixed(29, 0x4F));
        refused(f, "take1", s, List.of(Bytes.of(ownPolicy), reserved, n(1)), with(f, CALLER, 0, 0, vv(ownPolicy, reserved, n(1)), none),
                CALLER, "domain:accept");

        // One send of the own policy's token: a reserved name, a negative quantity (groups settle-give and sendable-give).
        byte[] own = f.harness.policy();
        ValueV ownHeld = vv(own, COIN, n(5));
        ok(f.check("give", s, List.of(COIN, n(3)), with(f, CALLER, 0, 3_000_000, none, ownHeld), CALLER));
        for (List<Object> bad : List.<List<Object>>of(List.of(Bytes.of(prefixed(29, 0x4F)), n(1)), List.of(Bytes.of(f.harness.instanceId()), n(1)),
                List.of(COIN, n(-1)))) {
            refused(f, "give", s, bad, with(f, CALLER, 0, 3_000_000, none, ownHeld), CALLER, "domain:send");
        }

        f.mutants("init", null, List.of(p, q, A, B, n(1)), with(f, OWNER, 0, 0, none, none), OWNER);
        f.mutants("covers", s, List.of(p, q, A, B, n(1)), with(f, CALLER, 0, 0, none, none), null);
        f.mutants("holds", s, List.of(p, A), with(f, CALLER, 0, 0, none, none), null);
        f.mutants("take", s, List.of(p, q, A, B, n(0)), with(f, CALLER, 0, 0, offered, none), CALLER);
        f.mutants("take1", s, List.of(p, A, n(1)), with(f, CALLER, 0, 0, vv(P, A, n(1)), none), CALLER);
        f.mutants("give", s, List.of(COIN, n(3)), with(f, CALLER, 0, 3_000_000, none, ownHeld), CALLER);
        JscV2M2FourWayTest.report(f);
    }

    // ------------------------------------------------------------------ Booth: a fee that rounds to zero

    @Test
    void booth_aFeeThatRoundsToZero_andADepositOfAnyAmount() throws Exception {
        var f = LEGS.get("Booth");
        Rec booth = rec("State", Bytes.of(OWNER), n(0));
        ok(f.check("init", null, List.of(), at(OWNER, 0, 0), OWNER));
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
                    rec("Config", JscV2M2cFourWayTest.inst(JscV2M2cFourWayTest.POT_POLICY, JscV2M2cFourWayTest.POT_ID), n(bps)), MODULES);
            refused(g, "init", null, List.of(), at(OWNER, 0, 0), OWNER, "fee in (0, 100%)");
        }
        f.mutants("sell", booth, List.of(n(10_000_000)), at(CALLER, 10_000_000, 0), CALLER);
        f.mutants("tip", booth, List.of(n(1_000)), at(CALLER, 1_000, 0), CALLER);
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
