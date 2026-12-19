package org.julclang.state.spike.aiken;

import org.julclang.core.types.JulcList;
import org.julclang.state.api.Ctx;
import org.julclang.state.api.Payout;
import org.julclang.state.examples.dsl.Counter2;
import org.julclang.state.examples.dsl.Counter2Client;
import org.julclang.state.examples.dsl.Counter2Validator;
import org.julclang.state.runtime.ContractSpec;
import org.julclang.state.runtime.StateContractHandle;
import org.julclang.state.runtime.ValidatorScripts;
import org.julclang.state.testkit.Attacks;
import org.julclang.state.testkit.StateHarness;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.math.BigInteger;
import java.nio.file.Path;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

/**
 * The Aiken backend spike: Counter2.jsc's validator, hand-written in Aiken as a generator would emit it
 * (spikes/aiken/counter2), runs under the JOUST test kit exactly as the JuLC validator does. The spec is the generated
 * one with only {@code scriptCborHex} swapped, so the redeemers, datums and transactions are the ones the generated
 * Java client builds: the wire encodings must agree byte for byte.
 */
class Counter2AikenTest {
    static final byte[] OWNER = StateHarness.fill(28, 0x0A);
    static final byte[] ANN = StateHarness.fill(28, 0xA1);
    static final Path PLUTUS = Path.of(System.getProperty("aiken.counter2.plutus"));

    static final ContractSpec<Counter2.State> JULC = Counter2Client.SPEC;
    static final ContractSpec<Counter2.State> AIKEN = new ContractSpec<>(JULC.name(), JULC.validatorClass(), JULC.stateClass(),
            JULC.minAda(), JULC.maxDatumBytes(), JULC.maxValidityMs(), JULC.stakeSelf(),
            AikenScripts.toCclCborHex(AikenScripts.compiledCode(PLUTUS)));

    @BeforeAll
    static void crypto() {
        org.julclang.stdlib.Builtins.setCryptoProvider(new org.julclang.state.runtime.CclCryptoProvider());
    }

    static BigInteger n(long n) {
        return BigInteger.valueOf(n);
    }

    /** The script cardano-client-lib builds from the Aiken output hashes to Aiken's own hash: same policy id and address. */
    @Test
    void theRuntimeHashesTheAikenScriptAsAikenDoes() {
        String policy = StateContractHandle.policyIdFor(AIKEN, null);
        assertEquals(AikenScripts.hash(PLUTUS), policy);
        assertNotEquals(StateContractHandle.policyIdFor(JULC, null), policy);
    }

    /** Dsl2Test's Counter2 scenario, on both scripts: every happy path accepted, every attack and wrong call refused. */
    @Test
    void theJulcScenariosPassOnTheAikenScript() {
        var julc = scenario(StateHarness.of(JULC), "julc");
        var aiken = scenario(StateHarness.of(AIKEN), "aiken");
        assertEquals(julc.keySet(), aiken.keySet());
        report(julc, aiken);
    }

    /**
     * Malformed redeemers (not something the generated client builds): how strictly each script decodes them. Printed,
     * not asserted: the spike reports the difference (docs/research/aiken-backend-spike.md, encodings).
     */
    @Test
    void malformedRedeemers() {
        for (var spec : java.util.List.of(JULC, AIKEN)) {
            var h = StateHarness.of(spec);
            var live = h.live(new Counter2.State(n(4), OWNER), BigInteger.ZERO);
            var next = new Counter2.State(n(9), OWNER);
            var cases = new LinkedHashMap<String, org.julclang.core.PlutusData>();
            cases.put("Increment with an extra field", org.julclang.core.PlutusData.constr(0, org.julclang.core.PlutusData.integer(5),
                    org.julclang.core.PlutusData.integer(99)));
            cases.put("constructor 7 (no such call)", org.julclang.core.PlutusData.constr(7, org.julclang.core.PlutusData.integer(5)));
            cases.put("Reset with a field", org.julclang.core.PlutusData.constr(1, org.julclang.core.PlutusData.integer(5)));
            var line = new StringBuilder("[aiken spike] malformed redeemers, " + (spec == JULC ? "julc " : "aiken") + ":");
            for (var e : cases.entrySet()) {
                var tx = h.act(live, e.getValue(), e.getKey().startsWith("Reset") ? new Counter2.State(BigInteger.ZERO, OWNER) : next,
                        OWNER, null);
                line.append("  ").append(e.getKey()).append(" -> ").append(h.evaluate(tx).accepted() ? "ACCEPTED" : "refused");
            }
            System.out.println(line);
        }
    }

    record Budget(long cpu, long mem, int attacks) {}

    static Map<String, Budget> scenario(StateHarness<Counter2.State> h, String label) {
        var budgets = new LinkedHashMap<String, Budget>();
        Ctx c0 = h.ctx(OWNER, BigInteger.ZERO, BigInteger.ZERO);
        var s0 = Counter2.init(c0);
        var create = h.create(new Counter2Validator.CreateInstance(h.seed(), c0), s0, c0);
        record(budgets, "init (MINT)", h.assertAccepted(create), Attacks.assertAllRejected(h, create));
        // The init state must be the one init computes: another count or owner is refused.
        h.assertRejected(h.create(new Counter2Validator.CreateInstance(h.seed(), c0), new Counter2.State(n(1), OWNER), c0), "init count 1");
        h.assertRejected(h.create(new Counter2Validator.CreateInstance(h.seed(), c0), new Counter2.State(n(0), ANN), c0), "init owner not the caller");

        var s = new Counter2.State(n(4), OWNER);
        var live = h.live(s, BigInteger.ZERO);
        var inc = h.act(live, new Counter2Validator.Increment(n(5)), new Counter2.State(n(9), OWNER), null, null);
        record(budgets, "increment (SPEND)", h.assertAccepted(inc), Attacks.assertAllRejected(h, inc));
        h.assertRejected(h.act(live, new Counter2Validator.Increment(n(5)), new Counter2.State(n(10), OWNER), null, null),
                "a next state other than 4 + 5");
        h.assertRejected(h.act(live, new Counter2Validator.Increment(BigInteger.ZERO), s, null, null), "by = 0");
        h.assertRejected(h.act(live, new Counter2Validator.Increment(n(-3)), new Counter2.State(n(1), OWNER), null, null), "by = -3");
        // A big increment: integers are unbounded on both sides (the datum cap still holds).
        BigInteger big = BigInteger.ONE.shiftLeft(200);
        h.assertAccepted(h.act(live, new Counter2Validator.Increment(big), new Counter2.State(n(4).add(big), OWNER), null, null));

        var reset = h.act(live, new Counter2Validator.Reset(), new Counter2.State(BigInteger.ZERO, OWNER), OWNER, null);
        record(budgets, "reset (SPEND)", h.assertAccepted(reset), Attacks.assertAllRejected(h, reset));
        h.assertRejected(h.act(live, new Counter2Validator.Reset(), new Counter2.State(BigInteger.ZERO, OWNER), ANN, null),
                "reset by someone else");
        h.assertRejected(h.act(live, new Counter2Validator.Reset(), new Counter2.State(BigInteger.ZERO, ANN), OWNER, null),
                "reset that changes the owner");

        Ctx cl = h.ctx(OWNER, BigInteger.ZERO, live.lovelace());
        JulcList<Payout> out = Counter2.close(s, cl);
        var close = h.destroy(live, new Counter2Validator.Close(cl), new Counter2Validator.BurnInstance(), out, OWNER, cl);
        record(budgets, "close (SPEND + MINT)", h.assertAccepted(close), Attacks.assertAllRejected(h, close));
        h.assertRejected(h.destroy(live, new Counter2Validator.Close(cl), new Counter2Validator.BurnInstance(), out, ANN, cl),
                "close by someone else");
        Ctx lying = h.ctx(OWNER, BigInteger.ZERO, live.lovelace().subtract(BigInteger.ONE));
        h.assertRejected(h.destroy(live, new Counter2Validator.Close(lying), new Counter2Validator.BurnInstance(),
                Counter2.close(s, lying), OWNER, lying), "close with a Ctx balance one short");
        return budgets;
    }

    static void record(Map<String, Budget> budgets, String name, StateHarness.Verdict v, int attacks) {
        long cpu = 0, mem = 0;
        for (var r : v.results().values()) {
            cpu += r.budgetConsumed().cpuSteps();
            mem += r.budgetConsumed().memoryUnits();
        }
        budgets.put(name, new Budget(cpu, mem, attacks));
    }

    static void report(Map<String, Budget> julc, Map<String, Budget> aiken) {
        int julcSize = AikenScripts.flat(HexFormat.of().parseHex(ValidatorScripts.load(Counter2Validator.class).getCborHex())).length;
        int aikenSize = AikenScripts.flat(HexFormat.of().parseHex(AIKEN.scriptCborHex())).length;
        // The script as the ledger counts it (and hashes it): the flat bytes in one CBOR byte string.
        int julcScript = AikenScripts.cborBytes(new byte[julcSize]).length;
        int aikenScript = HexFormat.of().parseHex(AikenScripts.compiledCode(PLUTUS)).length;
        var sb = new StringBuilder("\n[aiken spike] Counter2\n");
        sb.append(String.format("| %-22s | %14s | %14s | %12s | %12s | %7s |%n", "", "JuLC cpu", "Aiken cpu", "JuLC mem", "Aiken mem", "attacks"));
        sb.append(String.format("| %-22s | %14d | %14d | %12s | %12s | %7s |%n", "script bytes (flat)", julcSize, aikenSize, "", "", ""));
        sb.append(String.format("| %-22s | %14d | %14d | %12s | %12s | %7s |%n", "script bytes (on chain)", julcScript, aikenScript, "", "", ""));
        for (var e : julc.entrySet()) {
            var a = aiken.get(e.getKey());
            sb.append(String.format("| %-22s | %14d | %14d | %12d | %12d | %3d/%-3d |%n", e.getKey(), e.getValue().cpu(), a.cpu(),
                    e.getValue().mem(), a.mem(), e.getValue().attacks(), a.attacks()));
        }
        System.out.println(sb);
    }
}
