package org.julclang.state.toolchain;

import org.julclang.core.types.JulcList;
import org.julclang.ledger.Address;
import org.julclang.ledger.Credential;
import org.julclang.ledger.OutputDatum;
import org.julclang.ledger.PolicyId;
import org.julclang.ledger.PubKeyHash;
import org.julclang.ledger.StakingCredential;
import org.julclang.ledger.TokenName;
import org.julclang.ledger.TxId;
import org.julclang.ledger.TxInInfo;
import org.julclang.ledger.TxOut;
import org.julclang.ledger.TxOutRef;
import org.julclang.ledger.Value;
import org.julclang.state.api.ForeignInstance;
import org.julclang.state.examples.dsl.Jar;
import org.julclang.state.examples.dsl.JarClient;
import org.julclang.state.examples.dsl.JarValidator;
import org.julclang.state.examples.dsl.OwnedIntents;
import org.julclang.state.examples.dsl.OwnedIntentsClient;
import org.julclang.state.examples.dsl.OwnedIntentsValidator;
import org.julclang.state.examples.dsl.Pool;
import org.julclang.state.examples.dsl.PoolClient;
import org.julclang.state.examples.dsl.PoolValidator;
import org.julclang.state.examples.dsl.RelayV1;
import org.julclang.state.examples.dsl.RelayV1Client;
import org.julclang.state.examples.dsl.RelayV1Validator;
import org.julclang.state.examples.dsl.RelayV2;
import org.julclang.state.examples.dsl.RelayV2Client;
import org.julclang.state.examples.dsl.RelayV2Validator;
import org.julclang.state.examples.dsl.StakedMint;
import org.julclang.state.examples.dsl.StakedMintClient;
import org.julclang.state.examples.dsl.StakedQueue;
import org.julclang.state.examples.dsl.StakedQueueClient;
import org.julclang.state.examples.dsl.StakedQueueValidator;
import org.julclang.state.runtime.IntentCodec;
import org.julclang.state.testkit.Attacks;
import org.julclang.state.testkit.StateHarness;
import org.julclang.state.testkit.TxModel;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.math.BigInteger;
import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * ADR-0026 M3c (#253 r5 V616): the intent arms no four-way test builds, on harnesses with the M3 Aiken leg attached
 * ({@link AikenLeg#of}): for each contract with a batched action (Jar, OwnedIntents, Pool, RelayV1, RelayV2, StakedQueue),
 * an intent's creation (MINT CreateIntent), its cancel (SPEND CancelIntent, MINT BurnInstance) and a batch of two (SPEND
 * Batch and InBatch), each accepted transaction with the attack suite ({@link Attacks}); and BurnInstance on the contracts
 * with no destroy (Registry, StakedDesk, StakedMint; {@link #burnTheInstance}). Rule 8 edits each accepted context. Without the leg, plain JuLC harness tests.
 */
class JscV2M3IntentLegTest {
    static final byte[] ADMIN = StateHarness.fill(28, 0xAD), ANN = StateHarness.fill(28, 0xA1), BOB = StateHarness.fill(28, 0xB0),
            A = StateHarness.fill(28, 0x11), B = StateHarness.fill(28, 0x22), C = StateHarness.fill(28, 0x33),
            POOL = StateHarness.fill(28, 0x90), PAYEE = StateHarness.fill(28, 0x9A);
    static final BigInteger ADA = BigInteger.valueOf(1_000_000), DEPOSIT = ADA.multiply(BigInteger.TWO);
    static final BigInteger LATER = StateHarness.T0.add(BigInteger.valueOf(3_600_000));
    static final ForeignInstance FEED = new ForeignInstance(StateHarness.fill(28, 0x0F), StateHarness.fill(32, 0xF0));

    static BigInteger ada(long n) {
        return ADA.multiply(BigInteger.valueOf(n));
    }

    @BeforeAll
    static void crypto() {
        org.julclang.stdlib.Builtins.setCryptoProvider(new org.julclang.state.runtime.CclCryptoProvider());
    }

    static JulcList<byte[]> keys(byte[]... ks) {
        JulcList<byte[]> l = JulcList.empty();
        for (int i = ks.length - 1; i >= 0; i--) l = l.prepend(ks[i]);
        return l;
    }

    /** A base address: the owner's payment key plus a stake key (the batcher keeps it). */
    static Address base(byte[] pkh) {
        return new Address(new Credential.PubKeyCredential(new PubKeyHash(pkh)), Optional.of(new StakingCredential.StakingHash(
                new Credential.PubKeyCredential(new PubKeyHash(StateHarness.fill(28, pkh[0] ^ 0x55))))));
    }

    /** The intent arms of one contract: create, cancel, and a batch of two over {@code state}, each with its attacks. */
    static <S> void intents(StateHarness<S> h, IntentCodec<S> codec, S state, Object call, BigInteger received) {
        Object ann = codec.intent(h.instanceId(), ANN, base(ANN), LATER, received, call);
        Object bob = codec.intent(h.instanceId(), BOB, base(BOB), LATER, received, call);
        BigInteger lovelace = received.add(DEPOSIT);
        var create = h.createIntent(codec, ann, lovelace);
        h.assertAccepted(create);
        Attacks.assertAllRejected(h, create);
        var it1 = h.liveIntent(1, ann, lovelace);
        var cancel = h.cancelIntent(codec, it1, ANN);
        h.assertAccepted(cancel);
        Attacks.assertAllRejected(h, cancel);
        var b = h.batch(h.live(state, ada(3)), codec, List.of(it1, h.liveIntent(2, bob, lovelace)));
        assertEquals(2, b.plan().applied().size(), "skipped: " + b.plan().skipped());
        h.assertAccepted(b.tx());
        Attacks.assertAllRejected(h, b.tx());
    }

    @Test
    void jar() {
        var h = AikenLeg.of(JarClient.SPEC);
        intents(h, JarClient.INTENTS, new Jar.State(ADMIN, ada(100), ada(8), BigInteger.ONE), new JarValidator.TipIntent(), ada(2));
    }

    @Test
    void ownedIntents() {
        var h = AikenLeg.of(OwnedIntentsClient.SPEC, new OwnedIntents.Config(keys(A), BigInteger.ONE));
        intents(h, OwnedIntentsClient.INTENTS, new OwnedIntents.State(ADMIN, BigInteger.ZERO), new OwnedIntentsValidator.TickIntent(), BigInteger.ZERO);
    }

    @Test
    void pool() {
        var h = AikenLeg.of(PoolClient.SPEC);
        intents(h, PoolClient.INTENTS, new Pool.State(ADMIN, BigInteger.ZERO, BigInteger.ZERO, ada(10), ADA), new PoolValidator.DonateIntent(), ada(5));
    }

    @Test
    void relayV1() {
        var h = AikenLeg.of(RelayV1Client.SPEC, new RelayV1.Config(FEED, keys(A, B, C), BigInteger.TWO));
        intents(h, RelayV1Client.INTENTS, new RelayV1.State(ADMIN, new byte[0], BigInteger.ZERO), new RelayV1Validator.TickIntent(), BigInteger.ZERO);
    }

    @Test
    void relayV2() {
        var h = AikenLeg.of(RelayV2Client.SPEC, new RelayV2.Config(StateHarness.fill(28, 0x5D), FEED));
        intents(h, RelayV2Client.INTENTS, new RelayV2.State(ADMIN, new byte[0], BigInteger.ZERO), new RelayV2Validator.TickIntent(), BigInteger.ZERO);
    }

    @Test
    void stakedQueue() {
        var h = AikenLeg.of(StakedQueueClient.SPEC, new StakedQueue.Config(keys(A, B, C), BigInteger.TWO, POOL, PAYEE));
        intents(h, StakedQueueClient.INTENTS, new StakedQueue.State(ADMIN, BigInteger.ZERO), new StakedQueueValidator.TickIntent(), BigInteger.ZERO);
    }

    /**
     * BurnInstance (onlyBurns) on a contract with no destroy: the MINT script accepts a context burning the instance token
     * (-1), while the state input's spend (any redeemer: no arm continues nothing) is refused. Rule 8 edits each arm's
     * first context both validators accept (per script evaluation), so the MINT context is edited.
     */
    static <S> void burnTheInstance(StateHarness<S> h, S state, Object burnInstance) {
        var live = h.live(state, ada(3));
        var tx = new TxModel(TxModel.Kind.DESTROY);
        tx.token = h.instanceId();
        tx.inputs.add(new TxInInfo(live.ref(), h.stateOut(state, live.lovelace())));
        tx.spendRedeemers.put(live.ref(), org.julclang.core.PlutusData.constr(0));
        var policy = new PolicyId(h.policy());
        tx.mint = Value.singleton(policy, new TokenName(h.instanceId()), BigInteger.ONE.negate());
        tx.mintRedeemer = StateHarness.data(burnInstance);
        tx.outputs.add(new TxOut(StateHarness.pkhAddress(ADMIN), Value.lovelace(live.lovelace()), new OutputDatum.NoOutputDatum(), Optional.empty()));
        tx.signers.add(ADMIN);
        var v = h.evaluate(tx);
        assertTrue(v.results().get("MINT").isSuccess(), "the burn alone: " + v);
        assertFalse(v.spend(live.ref()).isSuccess(), "the spend: " + v);
        // Burning two, or minting one, under BurnInstance: refused by the MINT script.
        var two = tx.copy();
        two.mint = Value.singleton(policy, new TokenName(h.instanceId()), BigInteger.TWO.negate());
        assertFalse(h.evaluate(two).results().get("MINT").isSuccess());
    }

    @Test
    void registry_burnInstance() {
        burnTheInstance(AikenLeg.of(org.julclang.state.examples.dsl.RegistryClient.SPEC), new org.julclang.state.examples.dsl.Registry.State(ADMIN, true),
                new org.julclang.state.examples.dsl.RegistryValidator.BurnInstance());
    }

    @Test
    void stakedDesk_burnInstance() {
        var h = AikenLeg.of(org.julclang.state.examples.dsl.StakedDeskClient.SPEC,
                new org.julclang.state.examples.dsl.StakedDesk.Config(FEED, keys(A, B, C), BigInteger.TWO, POOL, PAYEE));
        burnTheInstance(h, new org.julclang.state.examples.dsl.StakedDesk.State(ADMIN, BigInteger.ZERO, ADA),
                new org.julclang.state.examples.dsl.StakedDeskValidator.BurnInstance());
    }

    @Test
    void stakedMint_burnInstance() {
        var h = AikenLeg.of(StakedMintClient.SPEC, new StakedMint.Config(keys(A, B, C), BigInteger.TWO, POOL, PAYEE));
        burnTheInstance(h, new StakedMint.State(ADMIN, BigInteger.ZERO), new org.julclang.state.examples.dsl.StakedMintValidator.BurnInstance());
    }
}
