package org.julclang.state.examples.dsl;

import com.bloxbean.cardano.client.account.Account;
import com.bloxbean.cardano.client.util.HexUtil;
import org.julclang.ledger.Credential;
import org.julclang.ledger.PubKeyHash;
import org.julclang.state.api.Assets;
import org.julclang.state.api.ForeignInstance;
import org.julclang.state.api.RequireException;
import org.julclang.state.examples.devkit.DevKit;
import org.julclang.state.runtime.Authorization;
import org.julclang.state.runtime.Compose;
import org.julclang.state.runtime.ContractSpec;
import org.julclang.state.runtime.InstanceNotFoundException;
import org.julclang.state.runtime.Keys;
import org.julclang.state.runtime.StateContractHandle;
import org.julclang.core.types.JulcList;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

import java.math.BigInteger;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;

import static org.junit.jupiter.api.Assertions.*;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/**
 * ADR-0026 M2 "on a real ledger": the M2 contracts' Aiken validators on Yaci DevKit, one lifecycle per feature family,
 * through their generated clients (the DevKit node evaluates the Aiken scripts). Each instance's policy id is checked to
 * be the Aiken build's (params applied), never the JuLC one's.
 * <ul>
 *   <li>params, quorums, an authorizing credential and events: Treasury;</li>
 *   <li>maps and time: Crowdfund;</li>
 *   <li>native assets (a user token offered and sent back; own tokens minted, burnt and sent): Coins;</li>
 *   <li>a read of another contract's state: Kiosk reading Oracle;</li>
 *   <li>deposits (a composition): Stall depositing into Pot;</li>
 *   <li>quorums of the params and of the state, script-or-key authorization: Council.</li>
 * </ul>
 */
@Tag("devnet")
class AikenDevnetM2Test {
    static final BigInteger ADA = BigInteger.valueOf(1_000_000);

    @BeforeAll
    static void devkit() {
        assumeTrue(DevKit.isReachable(), "Yaci DevKit not reachable");
    }

    static BigInteger ada(long n) {
        return ADA.multiply(BigInteger.valueOf(n));
    }

    /** The instance runs on the Aiken script (its params applied), not on the JuLC one. */
    @SuppressWarnings({"rawtypes", "unchecked"})
    static void aiken(ContractSpec spec, Object params, String policyId) {
        assertEquals(StateContractHandle.policyIdFor(spec, params), policyId, spec.name());
        var julc = new ContractSpec<>(spec.name(), spec.validatorClass(), spec.stateClass(), spec.minAda(), spec.maxDatumBytes(),
                spec.maxValidityMs(), spec.stakeSelf(), AikenLegs.julcCborHex(spec.name()), spec.mapFields(), spec.keyed());
        assertNotEquals(StateContractHandle.policyIdFor(julc, params), policyId, spec.name() + ": the JuLC script");
        System.out.println("[aiken devnet m2] " + spec.name() + " policy id (the Aiken script's, params applied): " + policyId);
    }

    static void tx(String what, String hash) {
        assertNotNull(hash, what);
        System.out.println("[aiken devnet m2] " + what + ": " + hash);
    }

    /** Keys strictly ascending, as a quorum wants them. */
    static JulcList<byte[]> keys(Account... accounts) {
        byte[][] ks = Arrays.stream(accounts).map(Keys::pkh).toArray(byte[][]::new);
        Arrays.sort(ks, Arrays::compareUnsigned);
        JulcList<byte[]> out = JulcList.empty();
        for (int i = ks.length - 1; i >= 0; i--) out = out.prepend(ks[i]);
        return out;
    }

    static Credential keyCred(Account a) {
        return new Credential.PubKeyCredential(new PubKeyHash(Keys.pkh(a)));
    }

    @Test
    void treasury_paramsQuorumsAuthorizationAndEvents() {
        var runtime = DevKit.runtime();
        Account a = DevKit.fundedAccount(200), b = DevKit.fundedAccount(50), guardian = DevKit.fundedAccount(50);
        var params = new Treasury.Config(keyCred(guardian), ada(50));
        var t = TreasuryClient.deploy(runtime, params, a, keys(a, b), BigInteger.TWO, ada(20));
        aiken(TreasuryClient.SPEC, params, t.instance().contract().policyId());
        tx("Treasury fund(5 ADA)", t.fund(guardian, ada(5)).txHash());
        tx("Treasury pay(3 ADA), a quorum of 2", t.pay(a, Keys.pkh(guardian), ada(3), b).txHash());
        assertThrows(Exception.class, () -> t.pay(a, Keys.pkh(guardian), ada(3)), "one signer of a quorum of 2");
        assertThrows(Exception.class, () -> t.pay(a, Keys.pkh(guardian), ada(60), b), "over maxPayout");
        tx("Treasury freeze, by the guardian's key", t.freeze(guardian, true, Authorization.key(guardian)).txHash());
        assertThrows(Exception.class, () -> t.pay(a, Keys.pkh(guardian), ada(1), b), "frozen");
        tx("Treasury unfreeze", t.freeze(guardian, false, Authorization.key(guardian)).txHash());
        // #245 V501: rotate reads no Ctx, so its caller is not a required signer: the council's quorum signs as cosigners.
        tx("Treasury rotate to the guardian alone", t.rotate(a, keys(guardian), BigInteger.ONE, a, b).txHash());
        tx("Treasury close by the new council", t.close(guardian, Keys.pkh(a)).txHash());
        assertThrows(InstanceNotFoundException.class, t::state);
    }

    @Test
    void crowdfund_mapsAndTime() throws Exception {
        var runtime = DevKit.runtime();
        Account creator = DevKit.fundedAccount(100), b1 = DevKit.fundedAccount(100), b2 = DevKit.fundedAccount(100);
        long deadline = System.currentTimeMillis() + 60_000;
        var c = CrowdfundClient.deploy(runtime, creator, ada(5), BigInteger.valueOf(deadline), ada(2));
        aiken(CrowdfundClient.SPEC, null, c.instance().contract().policyId());
        tx("Crowdfund contribute(3 ADA)", c.contribute(b1, ada(3)).txHash());
        tx("Crowdfund contribute(4 ADA)", c.contribute(b2, ada(4)).txHash());
        tx("Crowdfund contribute(2 ADA) again", c.contribute(b1, ada(2)).txHash());
        assertEquals(ada(5), c.contributionOf(Keys.pkh(b1)));
        assertEquals(ada(4), c.contributionOf(Keys.pkh(b2)));
        assertThrows(RequireException.class, () -> c.contribute(b2, ADA), "below the minimum");
        assertThrows(RequireException.class, () -> c.claim(creator), "still running");
        while (System.currentTimeMillis() < deadline + 2_000) Thread.sleep(1_000);
        assertThrows(RequireException.class, () -> c.refund(b1), "the goal was reached");
        tx("Crowdfund claim", c.claim(creator).txHash());
        assertThrows(InstanceNotFoundException.class, c::state);
    }

    @Test
    void coins_nativeAssets() {
        var runtime = DevKit.runtime();
        Account owner = DevKit.fundedAccount(200), heir = DevKit.fundedAccount(10);
        // #245 V501: the beneficiary is another key than the caller's: redeem's send of the tokens to the caller's own
        // enterprise address meets QuickTx's change at that address ("Multiple outputs found with same change address").
        var beneficiary = new org.julclang.ledger.Address(keyCred(heir), java.util.Optional.empty());
        if (AikenParityTest.TRACES) {
            // #245 V501: the DevKit gate is about deployable builds. The traced compact Coins script, params applied, is over
            // the runtime's reference-script bound (unconditional since f93dfae4): its deploy is an expected refusal, pinned to
            // the runtime's message and the measured size, 15,831 bytes (#253, measured at 6f882211). It grew from 15,626 by
            // 205 bytes in the merge 96f28583, which brought f2f55924's stakeSelf change (ADR-0026 M3 phase 1) into Coins:
            // effects.by_action's staked flag (False here) and instance.is_state_address_of's `if staked` arm, compiled in
            // though dead on Coins (the three literal-False equivalents, D10Lists). The default build runs the flow.
            var refused = assertThrows(org.julclang.state.runtime.JoustException.class, () -> CoinsClient.deploy(runtime, owner, beneficiary));
            assertEquals("Coins: the applied script is 15831 bytes; a reference script must fit a 16 KB transaction (ADR-0009 r2)",
                    refused.getMessage());
            return;
        }
        var coins = CoinsClient.deploy(runtime, owner, beneficiary);
        aiken(CoinsClient.SPEC, null, coins.instance().contract().policyId());
        byte[] own = HexUtil.decodeHexString(coins.instance().contract().policyId());
        byte[] label = coins.state().label();
        // Own tokens: minted into the state, one sent out.
        byte[] t1 = "t1".getBytes(StandardCharsets.UTF_8);
        // #245 V501: a burn of 0 is refused (#mint), so the net mint of 5 is 6 minted and 1 burnt.
        tx("Coins forge(t1, 6, 1)", coins.forge(owner, t1, BigInteger.valueOf(6), BigInteger.ONE).txHash());
        tx("Coins give(t1, 2)", coins.give(owner, t1, BigInteger.TWO).txHash());
        assertEquals(BigInteger.valueOf(3), Assets.quantity(coins.fullValue(), own, t1));
        // A user token offered (lodge: receipts minted to the caller), then redeemed (receipts burnt, the tokens sent on).
        String policyHex = DevKit.mintToken(owner, "TOK", 100);
        byte[] policy = HexUtil.decodeHexString(policyHex), tok = "TOK".getBytes(StandardCharsets.UTF_8);
        tx("Coins lodge(10 TOK)", coins.lodge(owner, policy, tok, BigInteger.TEN, BigInteger.ZERO, Assets.of(policy, tok, BigInteger.TEN)).txHash());
        assertEquals(BigInteger.TEN, coins.state().minted());
        assertEquals(BigInteger.TEN, Assets.quantity(coins.fullValue(), policy, tok));
        DevKit.sweepEnterprise(owner);   // the receipts went to the caller's enterprise address
        tx("Coins redeem(10)", coins.redeem(owner, policy, tok, BigInteger.TEN, BigInteger.ZERO, Assets.of(own, label, BigInteger.TEN)).txHash());
        assertEquals(BigInteger.ZERO, coins.state().minted());
        assertEquals(BigInteger.ZERO, Assets.quantity(coins.fullValue(), policy, tok));
        tx("Coins close (the held t1 sent to the beneficiary)", coins.close(owner).txHash());
        assertThrows(InstanceNotFoundException.class, coins::state);
    }

    @Test
    void kiosk_readsTheOraclesState() {
        var runtime = DevKit.runtime();
        Account publisher = DevKit.fundedAccount(100), owner = DevKit.fundedAccount(100), buyer = DevKit.fundedAccount(100);
        var oracle = OracleClient.deploy(runtime, publisher, ada(3));
        var params = new Kiosk.Config(new ForeignInstance(HexUtil.decodeHexString(oracle.instance().contract().policyId()),
                HexUtil.decodeHexString(oracle.instanceId())), BigInteger.valueOf(600_000));
        var kiosk = KioskClient.deploy(runtime, params, owner);
        aiken(KioskClient.SPEC, params, kiosk.instance().contract().policyId());
        tx("Kiosk buy(2) at the oracle's 3 ADA", kiosk.buy(buyer, BigInteger.TWO, ada(6)).txHash());
        assertEquals(BigInteger.TWO, kiosk.state().sold());
        assertThrows(Exception.class, () -> kiosk.buy(buyer, BigInteger.ONE, ada(2)), "not qty * price");
        tx("Kiosk close", kiosk.close(owner).txHash());
        tx("Oracle close", oracle.close(publisher).txHash());
    }

    @Test
    void stall_depositsIntoThePot() {
        var runtime = DevKit.runtime();
        Account owner = DevKit.fundedAccount(200), buyer = DevKit.fundedAccount(200);
        var pot = PotClient.deploy(runtime, owner);
        aiken(PotClient.SPEC, null, pot.instance().contract().policyId());
        var params = new Stall.Config(new ForeignInstance(HexUtil.decodeHexString(pot.instance().contract().policyId()),
                HexUtil.decodeHexString(pot.instanceId())), BigInteger.valueOf(500));
        var stall = StallClient.deploy(runtime, params, owner);
        aiken(StallClient.SPEC, params, stall.instance().contract().policyId());
        BigInteger potBefore = pot.lovelace();
        Compose.of(runtime, buyer).allowSharedSigners()
                .add(() -> stall.sell(buyer, ada(10), ada(10)))
                .add(() -> pot.collect(buyer))
                .submit();
        System.out.println("[aiken devnet m2] Stall sell(10 ADA) + Pot collect, composed: submitted");
        assertEquals(ADA.divide(BigInteger.TWO), pot.state().collected(), "5% of 10 ADA");
        assertEquals(potBefore.add(ADA.divide(BigInteger.TWO)), pot.lovelace());
        tx("Stall close", stall.close(owner).txHash());
        tx("Pot close", pot.close(owner).txHash());
    }

    @Test
    void council_quorumsAndAuthorization() {
        var runtime = DevKit.runtime();
        Account owner = DevKit.fundedAccount(100), a = DevKit.fundedAccount(50), b = DevKit.fundedAccount(50), c = DevKit.fundedAccount(50);
        Account keeper = DevKit.fundedAccount(50), auditor = DevKit.fundedAccount(50);
        var params = new Council.Config(keys(a, b), BigInteger.TWO, keyCred(auditor), ada(50));
        var council = CouncilClient.deploy(runtime, params, owner, keys(a, b), BigInteger.ONE, keyCred(keeper));
        aiken(CouncilClient.SPEC, params, council.instance().contract().policyId());
        // #245 V501: spend and setMembers read no Ctx, so the caller is not a required signer: only the cosigners count.
        tx("Council spend([], 0), the board's quorum of 2", council.spend(a, JulcList.empty(), BigInteger.ZERO, a, b).txHash());
        assertThrows(Exception.class, () -> council.spend(a, JulcList.empty(), BigInteger.ZERO, a), "one board signer of 2");
        tx("Council stamp, the keeper's key", council.stamp(keeper, Authorization.key(keeper)).txHash());
        assertThrows(Exception.class, () -> council.stamp(c, Authorization.key(c)), "not the keeper");
        tx("Council audit, the auditor's key", council.audit(auditor, Authorization.key(auditor)).txHash());
        tx("Council setMembers(a, b, c; 2), a member's quorum of 1", council.setMembers(a, keys(a, b, c), BigInteger.TWO, a).txHash());
        assertThrows(Exception.class, () -> council.setMembers(a, keys(a), BigInteger.ONE, a), "now 2 members must sign");
        tx("Council close", council.close(owner).txHash());
        assertThrows(InstanceNotFoundException.class, council::state);
    }
}
