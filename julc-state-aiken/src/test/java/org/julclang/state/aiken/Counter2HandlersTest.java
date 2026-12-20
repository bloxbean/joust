package org.julclang.state.aiken;

import org.julclang.core.PlutusData;
import org.julclang.core.Program;
import org.julclang.core.flat.UplcFlatDecoder;
import org.julclang.ledger.Address;
import org.julclang.ledger.Credential;
import org.julclang.ledger.DatumHash;
import org.julclang.ledger.Interval;
import org.julclang.ledger.IntervalBound;
import org.julclang.ledger.IntervalBoundType;
import org.julclang.ledger.OutputDatum;
import org.julclang.ledger.PolicyId;
import org.julclang.ledger.PubKeyHash;
import org.julclang.ledger.ScriptHash;
import org.julclang.ledger.StakingCredential;
import org.julclang.ledger.TokenName;
import org.julclang.ledger.TxId;
import org.julclang.ledger.TxInInfo;
import org.julclang.ledger.TxOut;
import org.julclang.ledger.TxOutRef;
import org.julclang.ledger.Value;
import org.julclang.state.aiken.AikenCompiler.TraceLevel;
import org.julclang.state.runtime.StateContractHandle;
import org.julclang.testkit.ScriptContextTestBuilder;
import org.julclang.testkit.ValidatorTest;
import org.julclang.vm.EvalResult;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.math.BigInteger;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HexFormat;
import java.util.List;
import java.util.Optional;
import java.util.function.Consumer;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * The Counter2 fixture's handlers evaluated on JuLC's VM with full script contexts: the accepted call of each handler,
 * and one rejected variant per check (ADR-0026 D10; r1 R2, C7). The contexts are built with JuLC's testkit, as
 * {@code StateHarness} builds them for JuLC validators.
 */
class Counter2HandlersTest {

    @TempDir
    static Path tmp;
    static Program program;
    static byte[] policy;

    static final BigInteger MIN_ADA = BigInteger.valueOf(2_200_000), T0 = BigInteger.valueOf(1_800_000_000_000L),
            T1 = T0.add(BigInteger.valueOf(120_000));
    static final byte[] OWNER = fill(28, 0x0A), OTHER = fill(28, 0x0B);
    static final TxOutRef SEED = new TxOutRef(new TxId(fill(32, 0x5E)), BigInteger.valueOf(3));
    static final TxOutRef LIVE = new TxOutRef(new TxId(fill(32, 0x7A)), BigInteger.ONE);

    @BeforeAll
    static void build() {
        var result = AikenBuildTest.buildCounter2(tmp.resolve("counter2"), TraceLevel.SILENT);
        String code = result.validator().compiledCode();
        byte[] cbor = HexFormat.of().parseHex(code);
        int flat = ScriptHandOff.flatSize(code);
        program = UplcFlatDecoder.decodeProgram(Arrays.copyOfRange(cbor, cbor.length - flat, cbor.length));
        policy = HexFormat.of().parseHex(result.validator().hash());
    }

    // ---- data -------------------------------------------------------------------------------------------------------

    static byte[] fill(int n, int v) {
        byte[] b = new byte[n];
        Arrays.fill(b, (byte) v);
        return b;
    }

    static PlutusData i(BigInteger v) {
        return PlutusData.integer(v);
    }

    static PlutusData i(long v) {
        return PlutusData.integer(BigInteger.valueOf(v));
    }

    static PlutusData state(long count, byte[] owner) {
        return PlutusData.constr(0, i(count), PlutusData.bytes(owner));
    }

    static PlutusData ctx(byte[] caller, BigInteger received, BigInteger balance) {
        return PlutusData.constr(0, PlutusData.bytes(caller), i(received), i(balance), i(T0), i(T1));
    }

    static PlutusData ref(TxOutRef r) {
        return PlutusData.constr(0, PlutusData.bytes(r.txId().hash()), i(r.index()));
    }

    static byte[] instanceId() {
        return HexFormat.of().parseHex(StateContractHandle.instanceIdOf(HexFormat.of().formatHex(SEED.txId().hash()),
                SEED.index().intValueExact()));
    }

    static Value token(long qty) {
        return Value.singleton(new PolicyId(policy), new TokenName(instanceId()), BigInteger.valueOf(qty));
    }

    static Address stateAddress() {
        return new Address(new Credential.ScriptCredential(new ScriptHash(policy)), Optional.empty());
    }

    static Address keyAddress(byte[] key) {
        return new Address(new Credential.PubKeyCredential(new PubKeyHash(key)), Optional.empty());
    }

    static TxOut stateOut(OutputDatum datum, BigInteger lovelace) {
        return new TxOut(stateAddress(), Value.lovelace(lovelace).merge(token(1)), datum, Optional.empty());
    }

    static OutputDatum inline(PlutusData d) {
        return new OutputDatum.OutputDatumInline(d);
    }

    static Interval window() {
        return new Interval(new IntervalBound(new IntervalBoundType.Finite(T0), true),
                new IntervalBound(new IntervalBoundType.Finite(T1), false));
    }

    // ---- transactions -----------------------------------------------------------------------------------------------

    /** A mutable transaction, evaluated once per script purpose it involves. */
    static final class Tx {
        final List<TxInInfo> inputs = new ArrayList<>();
        final List<TxOut> outputs = new ArrayList<>();
        final List<byte[]> signers = new ArrayList<>();
        Value mint = Value.zero();
        Interval range = window();
        PlutusData spendRedeemer, mintRedeemer, spendDatum;
        TxOutRef spending;
        DatumHash witnessed;
        PlutusData witness;

        Tx with(Consumer<Tx> change) {
            change.accept(this);
            return this;
        }

        ScriptContextTestBuilder fill(ScriptContextTestBuilder b) {
            inputs.forEach(b::input);
            outputs.forEach(b::output);
            signers.forEach(b::signer);
            b.mint(mint);
            b.validRange(range);
            if (witnessed != null) b.datum(witnessed, witness);
            return b;
        }

        /** The spend handler accepts (true when nothing is spent). */
        boolean spendAccepted() {
            if (spending == null) return true;
            var b = spendDatum == null ? ScriptContextTestBuilder.spending(spending)
                    : ScriptContextTestBuilder.spending(spending, spendDatum);
            return ValidatorTest.evaluate(program, fill(b.redeemer(spendRedeemer)).buildPlutusData()) instanceof EvalResult.Success;
        }

        /** The mint handler accepts (true when nothing is minted). */
        boolean mintAccepted() {
            if (mintRedeemer == null) return true;
            var b = ScriptContextTestBuilder.minting(new PolicyId(policy)).redeemer(mintRedeemer);
            return ValidatorTest.evaluate(program, fill(b).buildPlutusData()) instanceof EvalResult.Success;
        }

        /** Every script purpose of this transaction accepts. */
        boolean accepted() {
            return spendAccepted() && mintAccepted();
        }
    }

    static Tx create() {
        var tx = new Tx();
        tx.inputs.add(new TxInInfo(SEED, new TxOut(keyAddress(OWNER), Value.lovelace(BigInteger.valueOf(10_000_000)),
                new OutputDatum.NoOutputDatum(), Optional.empty())));
        tx.outputs.add(stateOut(inline(state(0, OWNER)), MIN_ADA));
        tx.mint = token(1);
        tx.signers.add(OWNER);
        tx.mintRedeemer = PlutusData.constr(0, ref(SEED), ctx(OWNER, BigInteger.ZERO, BigInteger.ZERO));
        return tx;
    }

    /** An action on the live instance (count 4): its input, its redeemer and its continuing output. */
    static Tx act(PlutusData redeemer, PlutusData next) {
        var tx = new Tx();
        tx.inputs.add(new TxInInfo(LIVE, stateOut(inline(state(4, OWNER)), MIN_ADA)));
        tx.outputs.add(stateOut(inline(next), MIN_ADA));
        tx.spending = LIVE;
        tx.spendDatum = state(4, OWNER);
        tx.spendRedeemer = redeemer;
        return tx;
    }

    static PlutusData increment(long by) {
        return PlutusData.constr(0, i(by));
    }

    static final PlutusData RESET = PlutusData.constr(1);

    static Tx close() {
        var tx = new Tx();
        tx.inputs.add(new TxInInfo(LIVE, stateOut(inline(state(4, OWNER)), MIN_ADA)));
        tx.outputs.add(new TxOut(keyAddress(OWNER), Value.lovelace(MIN_ADA), inline(ref(LIVE)), Optional.empty()));
        tx.mint = token(-1);
        tx.signers.add(OWNER);
        tx.spending = LIVE;
        tx.spendDatum = state(4, OWNER);
        tx.spendRedeemer = PlutusData.constr(2, ctx(OWNER, BigInteger.ZERO, MIN_ADA));
        tx.mintRedeemer = PlutusData.constr(1);
        return tx;
    }

    static void rejected(String what, Tx tx) {
        assertThat(tx.accepted()).as("rejected: " + what).isFalse();
    }

    // ---- create (mint: CreateInstance) ------------------------------------------------------------------------------

    @Test
    void createAcceptsAndRefusesEachBrokenCheck() {
        assertThat(create().accepted()).as("create").isTrue();
        rejected("the seed is not spent", create().with(t -> t.inputs.clear()));
        rejected("two tokens minted", create().with(t -> {
            t.mint = token(2);
            t.outputs.set(0, new TxOut(stateAddress(), Value.lovelace(MIN_ADA).merge(token(2)), inline(state(0, OWNER)), Optional.empty()));
        }));
        rejected("an extra token minted under the policy", create().with(t -> t.mint = token(1)
                .merge(Value.singleton(new PolicyId(policy), new TokenName(new byte[]{1}), BigInteger.ONE))));
        rejected("no state output", create().with(t -> t.outputs.clear()));
        rejected("the state output has a stake credential", create().with(t -> t.outputs.set(0, new TxOut(
                new Address(new Credential.ScriptCredential(new ScriptHash(policy)),
                        Optional.of(new StakingCredential.StakingHash(new Credential.PubKeyCredential(new PubKeyHash(OWNER))))),
                Value.lovelace(MIN_ADA).merge(token(1)), inline(state(0, OWNER)), Optional.empty()))));
        rejected("a reference script", create().with(t -> t.outputs.set(0, new TxOut(stateAddress(),
                Value.lovelace(MIN_ADA).merge(token(1)), inline(state(0, OWNER)), Optional.of(new ScriptHash(policy))))));
        rejected("the caller has not signed", create().with(t -> t.signers.clear()));
        rejected("an unbounded validity range", create().with(t -> t.range = Interval.always()));
        rejected("the initial state is not init's", create().with(t -> t.outputs.set(0, stateOut(inline(state(1, OWNER)), MIN_ADA))));
        rejected("the initial state is behind a datum hash", create().with(t ->
                t.outputs.set(0, stateOut(new OutputDatum.OutputDatumHash(new DatumHash(fill(32, 1))), MIN_ADA))));
        rejected("no datum", create().with(t -> t.outputs.set(0, stateOut(new OutputDatum.NoOutputDatum(), MIN_ADA))));
        rejected("one lovelace more than the deposit", create().with(t ->
                t.outputs.set(0, stateOut(inline(state(0, OWNER)), MIN_ADA.add(BigInteger.ONE)))));
    }

    // ---- actions (spend: Increment, Reset) --------------------------------------------------------------------------

    @Test
    void incrementAcceptsAndRefusesEachBrokenCheck() {
        assertThat(act(increment(5), state(9, OWNER)).accepted()).as("increment").isTrue();
        rejected("increment by 0 (the transition's require)", act(increment(0), state(4, OWNER)));
        rejected("a next state that is not the transition's", act(increment(5), state(10, OWNER)));
        rejected("the continuing datum behind a hash", act(increment(5), state(9, OWNER)).with(t ->
                t.outputs.set(0, stateOut(new OutputDatum.OutputDatumHash(new DatumHash(fill(32, 1))), MIN_ADA))));
        rejected("lovelace skimmed", act(increment(5), state(9, OWNER)).with(t ->
                t.outputs.set(0, stateOut(inline(state(9, OWNER)), MIN_ADA.subtract(BigInteger.ONE)))));
        rejected("the token leaves the address", act(increment(5), state(9, OWNER)).with(t -> t.outputs.set(0,
                new TxOut(keyAddress(OWNER), Value.lovelace(MIN_ADA).merge(token(1)), inline(state(9, OWNER)), Optional.empty()))));
        rejected("two continuing outputs", act(increment(5), state(9, OWNER)).with(t ->
                t.outputs.add(stateOut(inline(state(9, OWNER)), MIN_ADA))));
        rejected("junk without the token", act(increment(5), state(9, OWNER)).with(t -> t.inputs.set(0, new TxInInfo(LIVE,
                new TxOut(stateAddress(), Value.lovelace(MIN_ADA), inline(state(4, OWNER)), Optional.empty())))));
    }

    /**
     * C7: the state is the own output's inline datum, as JuLC reads it. A state UTxO whose datum is a hash (witnessed
     * in the transaction, so the ledger passes it as the datum argument) is refused, and the datum argument never
     * replaces the inline datum.
     */
    @Test
    void theStateIsTheInlineDatumNeverTheDatumArgument() {
        rejected("a witnessed datum hash on the spent state UTxO", act(increment(5), state(9, OWNER)).with(t -> {
            DatumHash h = new DatumHash(fill(32, 0x44));
            t.inputs.set(0, new TxInInfo(LIVE, stateOut(new OutputDatum.OutputDatumHash(h), MIN_ADA)));
            t.witnessed = h;
            t.witness = state(4, OWNER);
        }));
        rejected("no datum on the spent state UTxO", act(increment(5), state(9, OWNER)).with(t -> {
            t.inputs.set(0, new TxInInfo(LIVE, stateOut(new OutputDatum.NoOutputDatum(), MIN_ADA)));
            t.spendDatum = null;
        }));
        // The inline datum (count 4) decides, whatever the argument says (count 100).
        assertThat(act(increment(5), state(9, OWNER)).with(t -> t.spendDatum = state(100, OWNER)).accepted())
                .as("the inline datum decides").isTrue();
        rejected("the argument's state is not used", act(increment(5), state(105, OWNER)).with(t -> t.spendDatum = state(100, OWNER)));
    }

    @Test
    void resetNeedsTheOwnersSignature() {
        assertThat(act(RESET, state(0, OWNER)).with(t -> t.signers.add(OWNER)).accepted()).as("reset").isTrue();
        rejected("reset unsigned", act(RESET, state(0, OWNER)));
        rejected("reset signed by another key", act(RESET, state(0, OWNER)).with(t -> t.signers.add(OTHER)));
        rejected("reset to another state", act(RESET, state(1, OWNER)).with(t -> t.signers.add(OWNER)));
    }

    // ---- destroy (spend: Close; mint: BurnInstance) -----------------------------------------------------------------

    @Test
    void closeAcceptsAndRefusesEachBrokenCheck() {
        assertThat(close().accepted()).as("close").isTrue();
        rejected("close unsigned", close().with(t -> t.signers.clear()));
        rejected("the token is not burnt", close().with(t -> t.mint = Value.zero()));
        rejected("the payout is not tagged with the instance's input", close().with(t -> t.outputs.set(0,
                new TxOut(keyAddress(OWNER), Value.lovelace(MIN_ADA), new OutputDatum.NoOutputDatum(), Optional.empty()))));
        rejected("the payout is short", close().with(t -> t.outputs.set(0,
                new TxOut(keyAddress(OWNER), Value.lovelace(MIN_ADA.subtract(BigInteger.ONE)), inline(ref(LIVE)), Optional.empty()))));
        rejected("the payout goes to another key", close().with(t -> t.outputs.set(0,
                new TxOut(keyAddress(OTHER), Value.lovelace(MIN_ADA), inline(ref(LIVE)), Optional.empty()))));
        rejected("the ctx balance is not the instance's", close().with(t ->
                t.spendRedeemer = PlutusData.constr(2, ctx(OWNER, BigInteger.ZERO, MIN_ADA.subtract(BigInteger.ONE)))));
        rejected("a ctx that says it received lovelace", close().with(t ->
                t.spendRedeemer = PlutusData.constr(2, ctx(OWNER, BigInteger.ONE, MIN_ADA))));
        // r2 C20: the burn handler itself refuses. The instance's token is burnt (so the spend accepts), and another name
        // is minted under the policy: only BurnInstance's only_burns can refuse it.
        Tx alsoMints = close().with(t -> t.mint = token(-1)
                .merge(Value.singleton(new PolicyId(policy), new TokenName(new byte[]{1}), BigInteger.ONE)));
        assertThat(alsoMints.spendAccepted()).as("the spend accepts (the instance's token is burnt)").isTrue();
        assertThat(alsoMints.mintAccepted()).as("BurnInstance refuses a mint under the policy").isFalse();
        Tx burnsTwo = close().with(t -> t.mint = token(-1)
                .merge(Value.singleton(new PolicyId(policy), new TokenName(new byte[]{1}), BigInteger.valueOf(-2))));
        assertThat(burnsTwo.spendAccepted()).as("the spend accepts").isTrue();
        assertThat(burnsTwo.mintAccepted()).as("BurnInstance refuses burning 2 of a name").isFalse();
        assertThat(close().mintAccepted()).as("BurnInstance accepts the instance's burn").isTrue();
    }
}
