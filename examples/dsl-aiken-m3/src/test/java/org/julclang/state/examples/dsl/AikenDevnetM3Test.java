package org.julclang.state.examples.dsl;

import com.bloxbean.cardano.client.account.Account;
import com.bloxbean.cardano.client.util.HexUtil;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.julclang.core.types.JulcList;
import org.julclang.state.api.RequireException;
import org.julclang.state.examples.counter.CounterClient;
import org.julclang.state.examples.devkit.DevKit;
import org.julclang.state.runtime.Compose;
import org.julclang.state.runtime.ContractSpec;
import org.julclang.state.runtime.InstanceNotFoundException;
import org.julclang.state.runtime.IntentHandle;
import org.julclang.state.runtime.JoustException;
import org.julclang.state.runtime.Keys;
import org.julclang.state.runtime.StateContractHandle;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

import java.math.BigInteger;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;

import static org.junit.jupiter.api.Assertions.*;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/**
 * ADR-0026 M3 "on a real ledger" (D10): the M3 contracts' Aiken validators on Yaci DevKit, one run per feature family,
 * through their generated clients (the DevKit node evaluates the Aiken scripts with its own evaluator and cost model):
 * <ul>
 *   <li>owned objects with moves and admits (a move composed with the destination's admit, and nested in an outer
 *   composition): Guild; owned objects alone: Bank;</li>
 *   <li>keyed objects (signed and unsigned keys, a retiring and a removing exit): Registry;</li>
 *   <li>batched intents (intents locked, one cancelled, an expired one skipped, a batch): Pool;</li>
 *   <li>purpose handlers and stakeSelf (the state at the base address staked to its own script; registration and a
 *   delegation through the certify handler, a reward withdrawal through the withdraw handler, by quorum): StakedVault;</li>
 *   <li>migration (CounterV1 hands over to CounterV2, which adopts it in the same transaction): CounterV1, CounterV2;</li>
 *   <li>cross-backend Compose (ADR-0026 D8, D10): a Guild move on the Aiken script and a call of examples/counter's
 *   Counter on its JuLC script, in one transaction.</li>
 * </ul>
 * Not run on DevKit: the vote and propose handlers (the runtime builds no voting or proposing transaction, and a
 * proposing script runs only as the constitution's guardrail, which DevKit's genesis does not name); they are covered by
 * the four-way tests (AikenLegM3FourWayTest) and the processor's purpose evaluation tests.
 * <p>
 * The same class runs twice: {@code test} on this module's Aiken scripts, {@code julcTwinTest} on examples/dsl's JuLC
 * scripts ({@code joust.m3.backend}). Each instance's policy id is checked to be the build's: the Aiken script's (params
 * applied) and never the JuLC one's in the Aiken run, the JuLC script's in the twin.
 */
@Tag("devnet")
class AikenDevnetM3Test {
    static final BigInteger ADA = BigInteger.valueOf(1_000_000);
    static final boolean AIKEN = "aiken".equals(System.getProperty("joust.m3.backend"));
    static final Path JULC_CLASSES = Path.of(prop("joust.julc.classes"));
    static final Path AIKEN_CLASSES = Path.of(prop("joust.aiken.classes"));

    static String prop(String name) {
        String v = System.getProperty(name);
        if (v == null) throw new IllegalStateException("system property " + name + " is not set (examples/dsl-aiken-m3/build.gradle sets it)");
        return v;
    }

    @BeforeAll
    static void devkit() {
        assertNotNull(System.getProperty("joust.m3.backend"), "joust.m3.backend (aiken or julc)");
        // #253 C127: in CI's required DevKit run (-PdevnetOnly, or -Pjoust.devnet.required), an unreachable DevKit fails;
        // a local run without DevKit skips.
        if (Boolean.getBoolean("joust.devnet.required")) {
            assertTrue(DevKit.isReachable(), "Yaci DevKit not reachable, and this DevKit run is required (joust.devnet.required)");
        }
        assumeTrue(DevKit.isReachable(), "Yaci DevKit not reachable");
    }

    static BigInteger ada(long n) {
        return ADA.multiply(BigInteger.valueOf(n));
    }

    static String cborHex(Path classes, String contract) {
        try {
            return new ObjectMapper().readTree(Files.readString(classes.resolve("META-INF/plutus/org/julclang/state/examples/dsl/" + contract
                    + "Validator.plutus.json"))).get("cborHex").asText();
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    @SuppressWarnings({"rawtypes", "unchecked"})
    static ContractSpec withScript(ContractSpec spec, String cborHex) {
        return new ContractSpec<>(spec.name(), spec.validatorClass(), spec.stateClass(), spec.minAda(), spec.maxDatumBytes(),
                spec.maxValidityMs(), spec.stakeSelf(), cborHex, spec.mapFields(), spec.keyed());
    }

    /** The instance runs on this run's build of the contract: the Aiken script in the Aiken run, never the JuLC one. */
    @SuppressWarnings({"rawtypes", "unchecked"})
    static void backend(ContractSpec spec, Object params, String policyId) {
        String julc = StateContractHandle.policyIdFor(withScript(spec, cborHex(JULC_CLASSES, spec.name())), params);
        if (AIKEN) {
            assertEquals(StateContractHandle.policyIdFor(withScript(spec, cborHex(AIKEN_CLASSES, spec.name())), params), policyId,
                    spec.name() + ": the Aiken script's policy id");
            assertNotEquals(julc, policyId, spec.name() + ": not the JuLC script");
        } else {
            assertEquals(julc, policyId, spec.name() + ": the JuLC script's policy id");
        }
        System.out.println("[devnet m3 " + (AIKEN ? "aiken" : "julc") + "] " + spec.name() + " policy id: " + policyId);
    }

    static void tx(String what, String hash) {
        assertNotNull(hash, what);
        System.out.println("[devnet m3 " + (AIKEN ? "aiken" : "julc") + "] " + what + ": " + hash);
    }

    // ------------------------------------------------------------------ owned objects, moves and admits

    @Test
    void guild_ownedObjects_movesAdmits_andNestedCompose() {
        var runtime = DevKit.runtime();
        var master = DevKit.fundedAccount(300);
        var other = DevKit.fundedAccount(300);
        var ann = DevKit.fundedAccount(300);
        var a = GuildClient.deploy(runtime, master, BigInteger.ONE);
        var b = GuildClient.deploy(runtime, other, BigInteger.TWO);
        backend(GuildClient.SPEC, null, a.instance().contract().policyId());

        var hero = a.recruit(ann);
        var sword = a.forge(ann, BigInteger.valueOf(7));
        tx("Guild Hero.levelUp", hero.levelUp(ann).txHash());
        tx("Guild Item.enchant(20)", sword.enchant(ann, BigInteger.valueOf(20)).txHash());
        assertEquals(BigInteger.TWO, hero.value().level());
        assertEquals(BigInteger.valueOf(27), sword.value().power());
        assertThrows(RequireException.class, () -> sword.enchant(ann, BigInteger.valueOf(80)), "the itemPower invariant");

        // A move needs the destination's consent in the same transaction.
        assertThrows(JoustException.class, () -> hero.transfer(ann, b));
        var moved = hero.transferAdmitted(ann, b);
        assertEquals(BigInteger.ONE, b.state().arrivals());
        assertEquals(BigInteger.TWO, moved.value().level());
        tx("Guild Hero.levelUp after the move", hero.levelUp(ann).txHash());
        assertEquals(BigInteger.valueOf(3), moved.value().level());

        // The move-and-admit nested in an outer composition with another owned call, in one transaction.
        var c = GuildClient.deploy(runtime, other, BigInteger.valueOf(3));
        tx("Guild Compose(transferAdmitted, enchant)", Compose.of(runtime, ann).allowSharedSigners()
                .add(() -> moved.transferAdmitted(ann, c))
                .add(() -> sword.enchant(ann, BigInteger.ONE))
                .submit());
        assertEquals(BigInteger.ONE, c.state().arrivals());
        assertEquals(BigInteger.valueOf(28), sword.value().power());

        var second = a.recruit(ann);
        second.levelUp(ann);
        assertThrows(RequireException.class, () -> second.transferAdmitted(ann, c), "the hero's level is too low");
        a.setOpen(master, false);
        assertThrows(RequireException.class, () -> second.transferAdmitted(ann, b), "the source is closed");
        tx("Guild Hero.retire", second.retire(ann).txHash());
        tx("Guild Hero.retire (moved)", moved.retire(ann).txHash());
        tx("Guild Item.scrap", sword.scrap(ann).txHash());
        assertThrows(InstanceNotFoundException.class, moved::value);
        assertThrows(InstanceNotFoundException.class, sword::value);
    }

    @Test
    void bank_ownedObjects() {
        var runtime = DevKit.runtime();
        var admin = DevKit.fundedAccount(300);
        var ann = DevKit.fundedAccount(200);
        var bank = BankClient.deploy(runtime, admin, ada(20));
        backend(BankClient.SPEC, null, bank.instance().contract().policyId());
        var acct = bank.open(ann, ada(30));
        tx("Bank Account.deposit(5)", acct.deposit(ann, ada(5)).txHash());
        tx("Bank Account.withdraw(10)", acct.withdraw(ann, ada(10)).txHash());
        assertEquals(ada(25), acct.value().saved());
        tx("Bank setPaused", bank.setPaused(admin, true).txHash());
        assertThrows(RequireException.class, () -> acct.withdraw(ann, ADA), "paused");
        var closed = acct.close(ann);
        assertEquals(ada(25).add(BigInteger.valueOf(BankClient.SPEC.minAda())), closed.payouts().get(0).lovelace());
        assertThrows(InstanceNotFoundException.class, acct::value);
    }

    // ------------------------------------------------------------------ keyed objects

    @Test
    void registry_keyedObjects() {
        var runtime = DevKit.runtime();
        var admin = DevKit.fundedAccount(500);
        var ann = DevKit.fundedAccount(300);
        var reg = RegistryClient.deploy(runtime, admin);
        backend(RegistryClient.SPEC, null, reg.instance().contract().policyId());
        var ballot = reg.cast(ann, Keys.pkh(ann), BigInteger.TWO);
        assertEquals(BigInteger.TWO, ballot.value().choice());
        tx("Registry Ballot.change(3)", ballot.change(ann, BigInteger.valueOf(3)).txHash());
        var entry = reg.claim(ann, new byte[]{0x62}, BigInteger.ONE, JulcList.<byte[]>empty().prepend(Keys.pkh(ann)), BigInteger.ONE, ada(5));
        assertTrue(reg.entryExists(new byte[]{0x62}));
        tx("Registry Entry.upgrade(2)", entry.upgrade(ann, BigInteger.TWO, ADA).txHash());
        assertEquals(BigInteger.TWO, entry.value().tier());
        tx("Registry Entry.withdraw(2)", entry.withdraw(ann, ada(2)).txHash());
        assertThrows(RequireException.class, () -> entry.upgrade(ann, BigInteger.valueOf(4), ADA), "the tierInRange invariant");
        var granted = reg.grant(admin, new byte[]{0x61}, Keys.pkh(ann));
        assertTrue(reg.entryExists(new byte[]{0x61}));
        tx("Registry Entry.release", entry.release(ann).txHash());
        assertFalse(reg.entryExists(new byte[]{0x62}));
        tx("Registry Entry.retire (granted)", granted.retire(ann).txHash());
        tx("Registry Ballot.leave", ballot.leave(ann).txHash());
        assertTrue(reg.ballot(Keys.pkh(ann)).retired());
    }

    // ------------------------------------------------------------------ batched intents

    @Test
    void pool_batchedIntents() {
        var runtime = DevKit.runtime();
        var admin = DevKit.fundedAccount(300);
        var batcher = DevKit.fundedAccount(100);
        var users = new ArrayList<Account>();
        for (int i = 0; i < 4; i++) users.add(DevKit.fundedAccount(60));
        var pool = PoolClient.deploy(runtime, admin, ada(10), ada(1));
        backend(PoolClient.SPEC, null, pool.instance().contract().policyId());
        Instant later = Instant.now().plus(Duration.ofMinutes(30));
        var intents = new ArrayList<IntentHandle<Pool.State>>();
        intents.add(pool.donateIntent(users.get(0), ada(5), later));
        intents.add(pool.donateIntent(users.get(1), ada(6), later));
        intents.add(pool.buyIntent(users.get(2), ada(20), ada(20), later));
        intents.add(pool.donateIntent(users.get(3), ada(3), Instant.now().plus(Duration.ofSeconds(5))));
        assertEquals(4, pool.pendingIntents().size());
        intents.get(1).cancel(users.get(1));
        assertFalse(intents.get(1).isPending());
        var result = pool.batch(batcher, 8);
        tx("Pool batch (" + result.applied().size() + " applied, skipped " + result.skipped().keySet() + ")", result.txHash());
        assertEquals(2, result.applied().size(), "one donation and one buy");
        assertTrue(result.skipped().get(intents.get(3).intentId()).contains("deadline"));
        Pool.State s = pool.state();
        assertEquals(ada(5), s.donated());
        assertEquals(BigInteger.ONE, s.sold());
        assertTrue(intents.get(3).isPending());
        intents.get(3).cancel(users.get(3));
        assertTrue(pool.pendingIntents().isEmpty());
        tx("Pool withdraw(5)", pool.withdraw(admin, ada(5)).txHash());
    }

    // ------------------------------------------------------------------ purposes and stakeSelf

    @Test
    void stakedVault_stakeSelf_certifyAndWithdrawHandlers() {
        var runtime = DevKit.runtime();
        Account[] council = {DevKit.fundedAccount(300), DevKit.fundedAccount(300), DevKit.fundedAccount(300)};
        Arrays.sort(council, Comparator.comparing(x -> HexUtil.encodeHexString(Keys.pkh(x))));
        var payee = DevKit.fundedAccount(5);
        JulcList<byte[]> keys = JulcList.empty();
        for (int i = council.length - 1; i >= 0; i--) keys = keys.prepend(Keys.pkh(council[i]));
        String pool = DevKit.poolId();
        var cfg = new StakedVault.Config(keys, BigInteger.TWO, HexUtil.decodeHexString(pool), Keys.pkh(payee), ada(1000));
        var vault = StakedVaultClient.deploy(runtime, cfg, council[0], ada(100));
        backend(StakedVaultClient.SPEC, cfg, vault.instance().contract().policyId());
        String address = vault.instance().contract().address();
        assertTrue(address.startsWith("addr_test1x"), "a base address staked to the script: " + address);
        tx("StakedVault deposit(20)", vault.deposit(council[1], ada(20)).txHash());
        var handle = StakedVaultClient.contract(runtime, cfg);
        handle.registerStake(council[0]);
        tx("StakedVault delegateTo (certify handler, quorum)", handle.delegateTo(pool, council[0], council[1]));
        assertThrows(RuntimeException.class, () -> handle.delegateTo(pool, council[2]), "one signature is not a quorum");
        tx("StakedVault collect (withdraw handler, quorum)", StakedVaultClient.collect(runtime, cfg, council[0], council[2]));
        tx("StakedVault close (quorum)", vault.close(council[1], council[2]).txHash());
        assertThrows(InstanceNotFoundException.class, vault::state);
    }

    // ------------------------------------------------------------------ migration

    @Test
    void counterV1_migratesToCounterV2() {
        var runtime = DevKit.runtime();
        var admin = DevKit.fundedAccount(200);
        var v1 = CounterV1Client.deploy(runtime, admin, ada(10));
        backend(CounterV1Client.SPEC, null, v1.instance().contract().policyId());
        tx("CounterV1 increment", v1.increment(admin).txHash());
        tx("CounterV1 increment", v1.increment(admin).txHash());
        BigInteger lovelace = v1.lovelace();
        var cfg = new CounterV2.Config(HexUtil.decodeHexString(v1.instance().contract().policyId()));
        String v2Policy = CounterV2Client.policyIdFor(cfg);
        backend(CounterV2Client.SPEC, cfg, v2Policy);
        tx("CounterV1 setSuccessor", v1.setSuccessor(admin, HexUtil.decodeHexString(v2Policy)).txHash());
        var adopted = new CounterV2Client[1];
        tx("Compose(CounterV1 upgrade, CounterV2 migrate)", Compose.of(runtime, admin)
                .add(() -> v1.upgrade(admin))
                .add(() -> adopted[0] = CounterV2Client.migrate(runtime, cfg, admin, v1.instance()))
                .submit());
        var v2 = CounterV2Client.at(runtime, cfg, adopted[0].instanceId());
        assertEquals(BigInteger.TWO, v2.state().count(), "the count moved");
        assertEquals(lovelace, v2.lovelace(), "the funds moved");
        assertThrows(InstanceNotFoundException.class, v1::state, "v1 ended");
        tx("CounterV2 increment", v2.increment(admin).txHash());
        assertEquals(BigInteger.valueOf(3), v2.state().count());
    }

    // ------------------------------------------------------------------ cross-backend Compose

    @Test
    void crossBackendCompose_aGuildMoveAndAJulcCounterCall_inOneTransaction() {
        var runtime = DevKit.runtime();
        var master = DevKit.fundedAccount(300);
        var ann = DevKit.fundedAccount(300);
        var from = GuildClient.deploy(runtime, master, BigInteger.ONE);
        var to = GuildClient.deploy(runtime, master, BigInteger.ONE);
        backend(GuildClient.SPEC, null, from.instance().contract().policyId());
        var counter = CounterClient.deploy(runtime, ann);
        // examples/counter's Counter is a Java contract: always its JuLC script, in both runs.
        String counterPolicy = counter.instance().contract().policyId();
        assertEquals(StateContractHandle.policyIdFor(CounterClient.SPEC, null), counterPolicy);
        System.out.println("[devnet m3 " + (AIKEN ? "aiken" : "julc") + "] Counter (JuLC) policy id: " + counterPolicy);
        var hero = from.recruit(ann);
        tx("Guild Hero.levelUp", hero.levelUp(ann).txHash());
        BigInteger before = counter.count();
        tx("Compose(Guild transferAdmitted, Counter increment)", Compose.of(runtime, ann).allowSharedSigners()
                .add(() -> hero.transferAdmitted(ann, to))
                .add(() -> counter.increment(ann, BigInteger.valueOf(5)))
                .submit());
        assertEquals(BigInteger.ONE, to.state().arrivals());
        assertEquals(before.add(BigInteger.valueOf(5)), counter.count());
        // And the other order: the JuLC call first.
        var item = to.forge(ann, BigInteger.valueOf(3));
        tx("Compose(Counter increment, Guild Item.enchant)", Compose.of(runtime, ann).allowSharedSigners()
                .add(() -> counter.increment(ann, BigInteger.ONE))
                .add(() -> item.enchant(ann, BigInteger.TWO))
                .submit());
        assertEquals(BigInteger.valueOf(5), item.value().power());
        assertEquals(before.add(BigInteger.valueOf(6)), counter.count());
        tx("Guild Item.scrap", item.scrap(ann).txHash());
        tx("Guild Hero.retire", hero.retire(ann).txHash());
        tx("Counter close", counter.close(ann).txHash());
    }

    /** The JuLC twin's classes are examples/dsl's; the Aiken run's are this module's (never both on one class path). */
    @Test
    void theRunsScriptsAreItsBuilds() throws Exception {
        String script = StateContractHandle.scriptFor(GuildClient.SPEC, null).getCborHex();
        String expected = cborHex(AIKEN ? AIKEN_CLASSES : JULC_CLASSES, "Guild");
        assertEquals(StateContractHandle.policyIdFor(withScript(GuildClient.SPEC, expected), null),
                StateContractHandle.policyIdFor(GuildClient.SPEC, null), "the class path's Guild script is the " + (AIKEN ? "Aiken" : "JuLC") + " build's");
        assertEquals(expected, script, "the class path's script, unapplied");
    }
}
