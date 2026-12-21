package org.julclang.state.examples.dsl;

import com.bloxbean.cardano.client.account.Account;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.julclang.core.types.JulcList;
import org.julclang.state.api.RequireException;
import org.julclang.state.examples.devkit.DevKit;
import org.julclang.state.runtime.ContractSpec;
import org.julclang.state.runtime.InstanceNotFoundException;
import org.julclang.state.runtime.Keys;
import org.julclang.state.runtime.StateContractHandle;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

import java.math.BigInteger;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.*;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/**
 * ADR-0026 M4 "on a real ledger" (D10): the M4 contracts' Aiken validators on Yaci DevKit, one run per feature family,
 * through their generated clients (the DevKit node evaluates the Aiken scripts with its own evaluator and cost model, and
 * the shared MapVerifier, a JuLC script, checks every claim the Aiken scripts read):
 * <ul>
 *   <li>a BigMap in the state (reads, writes, a removal, an empty map at close): Points;</li>
 *   <li>a BigMap in an owned object (created empty, written, read, removed, closed): Armory;</li>
 *   <li>a {@code .jsc} library (its record and enum in the state and the redeemers, its fns in requires, values and
 *   payouts): Shop with fees.jsc.</li>
 * </ul>
 * The same class runs twice: {@code test} on this module's Aiken scripts, {@code julcTwinTest} on examples/dsl's JuLC
 * scripts ({@code joust.m4.backend}). Each instance's policy id is checked to be the build's.
 */
@Tag("devnet")
class AikenDevnetM4Test {
    static final BigInteger ADA = BigInteger.valueOf(1_000_000);
    static final boolean AIKEN = "aiken".equals(System.getProperty("joust.m4.backend"));
    static final Path JULC_CLASSES = Path.of(prop("joust.julc.classes"));
    static final Path AIKEN_CLASSES = Path.of(prop("joust.aiken.classes"));

    static String prop(String name) {
        String v = System.getProperty(name);
        if (v == null) throw new IllegalStateException("system property " + name + " is not set (examples/dsl-aiken-m4/build.gradle sets it)");
        return v;
    }

    @BeforeAll
    static void devkit() {
        assertNotNull(System.getProperty("joust.m4.backend"), "joust.m4.backend (aiken or julc)");
        if (Boolean.getBoolean("joust.devnet.required")) {
            assertTrue(DevKit.isReachable(), "Yaci DevKit not reachable, and this DevKit run is required (joust.devnet.required)");
        }
        assumeTrue(DevKit.isReachable(), "Yaci DevKit not reachable");
    }

    static BigInteger ada(long n) {
        return ADA.multiply(BigInteger.valueOf(n));
    }

    static BigInteger n(long v) {
        return BigInteger.valueOf(v);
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
        System.out.println("[devnet m4 " + (AIKEN ? "aiken" : "julc") + "] " + spec.name() + " policy id: " + policyId);
    }

    static void tx(String what, String hash) {
        assertNotNull(hash, what);
        System.out.println("[devnet m4 " + (AIKEN ? "aiken" : "julc") + "] " + what + ": " + hash);
    }

    // ------------------------------------------------------------------ a BigMap in the state

    @Test
    void points_bigMapState_awardGiveSpendClose() {
        var runtime = DevKit.runtime();
        Account admin = DevKit.fundedAccount(200);
        Account ann = DevKit.fundedAccount(50);
        Account ben = DevKit.fundedAccount(50);

        var points = PointsClient.deploy(runtime, admin);
        backend(PointsClient.SPEC, null, points.instance().contract().policyId());
        tx("Points.award(ann, 30)", points.award(admin, Keys.pkh(ann), n(30)).txHash());
        tx("Points.give(ben, 10)", points.give(ann, Keys.pkh(ben), n(10)).txHash());
        assertEquals(n(20), points.pointsOf(Keys.pkh(ann)));
        assertEquals(n(10), points.pointsOf(Keys.pkh(ben)));
        assertThrows(RequireException.class, () -> points.award(ann, Keys.pkh(ann), n(5)), "only admin");
        tx("Points.spend(10) by ben: removed", points.spend(ben, n(10)).txHash());
        tx("Points.spend(5) by ann", points.spend(ann, n(5)).txHash());
        assertEquals(BigInteger.ZERO, points.pointsOf(Keys.pkh(ben)));
        assertEquals(n(15), points.state().supply());
        assertThrows(RequireException.class, () -> points.close(admin), "points are still out");
        points.spend(ann, n(15));
        tx("Points.close", points.close(admin).txHash());
    }

    // ------------------------------------------------------------------ a BigMap in an owned object

    @Test
    void armory_bigMapInAnOwnedObject() {
        var runtime = DevKit.runtime();
        Account keeper = DevKit.fundedAccount(200);
        Account ann = DevKit.fundedAccount(100);
        var armory = ArmoryClient.deploy(runtime, keeper);
        backend(ArmoryClient.SPEC, null, armory.instance().contract().policyId());
        var vault = armory.openVault(ann);
        byte[] sword = "sword".getBytes(StandardCharsets.UTF_8), shield = "shield".getBytes(StandardCharsets.UTF_8);
        tx("Armory Vault.stash(sword, 3)", vault.stash(ann, sword, n(3)).txHash());
        tx("Armory Vault.stash(shield, 1)", vault.stash(ann, shield, n(1)).txHash());
        tx("Armory Vault.stash(sword, 2)", vault.stash(ann, sword, n(2)).txHash());
        assertEquals(n(2), vault.value().kinds());
        assertThrows(RequireException.class, () -> vault.take(ann, sword, n(6)), "not that many in the vault");
        assertThrows(RequireException.class, () -> vault.closeVault(ann), "empty the vault first");
        tx("Armory Vault.take(sword, 5)", vault.take(ann, sword, n(5)).txHash());
        tx("Armory Vault.take(shield, 1)", vault.take(ann, shield, n(1)).txHash());
        assertEquals(BigInteger.ZERO, vault.value().kinds());
        tx("Armory Vault.closeVault", vault.closeVault(ann).txHash());
        assertThrows(InstanceNotFoundException.class, vault::value);
        tx("Armory.setOpen(false)", armory.setOpen(keeper, false).txHash());
        assertThrows(RequireException.class, () -> armory.openVault(ann), "the armory is closed");
    }

    // ------------------------------------------------------------------ a .jsc library

    @Test
    void shop_aJscLibrarysTypesAndFns() {
        var runtime = DevKit.runtime();
        Account owner = DevKit.fundedAccount(200);
        Account buyer = DevKit.fundedAccount(200);
        Account partner = DevKit.fundedAccount(20);
        var lines = JulcList.of(new Fees.Line(Keys.pkh(partner), n(1_000)));
        var shop = ShopClient.deploy(runtime, owner, ada(10), lines, "shop".getBytes(StandardCharsets.UTF_8));
        backend(ShopClient.SPEC, null, shop.instance().contract().policyId());
        BigInteger basic = shop.feeOn(ada(10));
        assertEquals(ada(10).divide(n(100)), basic, "Basic: 100 bps");
        assertThrows(RequireException.class, () -> shop.buy(buyer, ada(10)), "pay the price and the fee");
        tx("Shop.buy (Basic)", shop.buy(buyer, ada(10).add(basic)).txHash());
        tx("Shop.setTier(Gold 0)", shop.setTier(owner, new Fees.Gold(BigInteger.ZERO)).txHash());
        BigInteger fee = shop.feeOn(ada(10));
        assertEquals(ada(10).divide(n(200)), fee, "Gold before ten sales: 50 bps");
        tx("Shop.buy (Gold)", shop.buy(buyer, ada(10).add(fee)).txHash());
        assertEquals(n(2), shop.state().sold());
        assertTrue(shop.state().tier() instanceof Fees.Gold g && g.since().equals(BigInteger.ONE), shop.state().tier().toString());
        assertThrows(RequireException.class, () -> shop.addLine(owner, new Fees.Line(Keys.pkh(owner), n(9_500))), "the lines exceed 100%");
        tx("Shop.addLine(500 bps)", shop.addLine(owner, new Fees.Line(Keys.pkh(buyer), n(500))).txHash());
        assertEquals(n(1), shop.soldDigits());
        var closed = shop.close(owner);
        tx("Shop.close", closed.txHash());
        assertEquals(3, closed.payouts().size(), "two lines and the owner: " + closed.payouts());
    }
}
