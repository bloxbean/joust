package org.julclang.state.testkit;

import org.julclang.clientlib.PlutusDataAdapter;
import org.julclang.core.PlutusData;
import org.julclang.core.Program;
import org.julclang.core.flat.UplcFlatDecoder;
import org.julclang.core.types.JulcList;
import org.julclang.ledger.Address;
import org.julclang.ledger.Credential;
import org.julclang.ledger.Interval;
import org.julclang.ledger.IntervalBound;
import org.julclang.ledger.IntervalBoundType;
import org.julclang.ledger.OutputDatum;
import org.julclang.ledger.PolicyId;
import org.julclang.ledger.PubKeyHash;
import org.julclang.ledger.ScriptHash;
import org.julclang.ledger.TokenName;
import org.julclang.ledger.TxId;
import org.julclang.ledger.TxInInfo;
import org.julclang.ledger.TxOut;
import org.julclang.ledger.TxOutRef;
import org.julclang.ledger.Value;
import org.julclang.state.api.Ctx;
import org.julclang.state.api.Payout;
import org.julclang.state.runtime.ContractSpec;
import org.julclang.state.runtime.StateContractHandle;
import org.julclang.testkit.ScriptContextTestBuilder;
import org.julclang.testkit.ValidatorTest;
import org.julclang.vm.EvalResult;

import java.math.BigInteger;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.fail;

/**
 * Evaluates a generated validator, as compiled by the build (META-INF/plutus), against transactions shaped like
 * the ones {@code julc-state-runtime} submits (ADR-0001 D15). A transaction is accepted when every script it
 * triggers accepts: SPEND for each state input, MINT if it mints or burns under the policy.
 *
 * <pre>{@code
 * var h = StateHarness.of(CounterClient.SPEC);
 * Ctx ctx = h.ctx(ALICE, BigInteger.ZERO, BigInteger.ZERO);
 * TxModel create = h.create(new CounterValidator.CreateInstance(h.seed(), ctx), Counter.init(ctx), ctx);
 * h.assertAccepted(create);
 * Attacks.assertAllRejected(h, create);
 * }</pre>
 */
public final class StateHarness<S> {

    /** Start of the validity window every harness Ctx uses (POSIX ms), and its length. */
    public static final BigInteger T0 = BigInteger.valueOf(1_800_000_000_000L);
    public static final BigInteger WINDOW_MS = BigInteger.valueOf(120_000L);

    private final ContractSpec<S> spec;
    private final Program program;
    private final byte[] policy;
    private final TxOutRef seed;
    private final Program verifier;
    private final byte[] verifierHash;
    private final Program outputVerifier;
    private final byte[] outputVerifierHash;

    /** Where {@link #live} instances sit: the owner of their map claims. */
    public static final TxOutRef LIVE_REF = new TxOutRef(new TxId(fill(32, 0x7A)), BigInteger.ONE);

    private StateHarness(ContractSpec<S> spec) {
        this(spec, null);
    }

    private StateHarness(ContractSpec<S> spec, Object params) {
        this(spec, params, false);
    }

    private StateHarness(ContractSpec<S> spec, Object params, boolean evaluationOnly) {
        this.spec = spec;
        org.julclang.stdlib.Builtins.setCryptoProvider(new org.julclang.state.runtime.CclCryptoProvider());   // contracts may hash
        var script = evaluationOnly ? EvaluationScripts.forEvaluationOnly(spec, params)
                : org.julclang.state.runtime.StateContractHandle.scriptFor(spec, params);
        this.program = UplcFlatDecoder.decodeProgram(unwrapCbor(HexFormat.of().parseHex(script.getCborHex())));
        try {
            this.policy = script.getScriptHash();
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
        this.seed = new TxOutRef(new TxId(fill(32, 0x5E)), BigInteger.ZERO);
        var ov = org.julclang.state.runtime.ValidatorScripts.load(org.julclang.state.verifier.OutputVerifier.class);
        this.outputVerifier = UplcFlatDecoder.decodeProgram(unwrapCbor(HexFormat.of().parseHex(ov.getCborHex())));
        try {
            this.outputVerifierHash = ov.getScriptHash();
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
        var v = org.julclang.state.runtime.ValidatorScripts.load(org.julclang.state.verifier.MapVerifier.class);
        this.verifier = UplcFlatDecoder.decodeProgram(unwrapCbor(HexFormat.of().parseHex(v.getCborHex())));
        try {
            this.verifierHash = v.getScriptHash();
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    /** Attaches the map verifier's claims to {@code tx} (its zero withdrawal and redeemer), as the runtime does. */
    public TxModel withClaims(TxModel tx, java.util.List<org.julclang.state.api.mpf.MapClaim> claims) {
        tx.mapClaims = claims;
        return tx;
    }

    public static <S> StateHarness<S> of(ContractSpec<S> spec) {
        return new StateHarness<>(spec);
    }

    /** A harness for a contract with deploy-time parameters (ADR-0009 D1): the validator with {@code params} applied. */
    public static <S> StateHarness<S> of(ContractSpec<S> spec, Object params) {
        return new StateHarness<>(spec, params);
    }

    /**
     * Test-only, <b>for evaluation only</b>: as {@link #of(ContractSpec, Object)} ({@code params} null: none), but the script
     * applied through {@link EvaluationScripts#forEvaluationOnly}, with no size bound, so that a traced (debug) build over
     * the reference-script bound can still be evaluated by a parity harness (ADR-0026 D10; #253 C126). Never a deployment's
     * script: {@link #of} keeps the bound.
     */
    public static <S> StateHarness<S> forEvaluationOnly(ContractSpec<S> spec, Object params) {
        return new StateHarness<>(spec, params, true);
    }

    public ContractSpec<S> spec() { return spec; }
    /** The applied validator, as evaluated (for {@link Ledger#register}). */
    public Program program() { return program; }
    public byte[] policy() { return policy.clone(); }

    /** #245 r4 C118/C119: the output registry's script hash (its OutputVerifier), or null without one. */
    public byte[] outputVerifierHash() { return outputVerifierHash == null ? null : outputVerifierHash.clone(); }
    public long minAda() { return spec.minAda(); }

    /** The seed UTxO every harness deploy consumes. */
    public TxOutRef seed() { return seed; }

    /** The instance id the harness seed produces. */
    public byte[] instanceId() {
        return HexFormat.of().parseHex(StateContractHandle.instanceIdOf(HexFormat.of().formatHex(seed.txId().hash()),
                seed.index().intValueExact()));
    }

    /** The enterprise script address every instance lives at. */
    public Address stateAddress() {
        Credential own = new Credential.ScriptCredential(new ScriptHash(policy));
        return spec.stakeSelf()
                ? new Address(own, Optional.of(new org.julclang.ledger.StakingCredential.StakingHash(own)))
                : new Address(own, Optional.empty());
    }

    // ------------------------------------------------------------------ other purposes (ADR-0010)

    /** This script's own credential (its stake credential, DRep or committee credential). */
    public Credential ownCredential() {
        return new Credential.ScriptCredential(new ScriptHash(policy));
    }

    /** The claimant of reward sends in the output registry: TxOutRef(blake2b_256(own), -1). */
    public TxOutRef rewardRef() {
        return new TxOutRef(new TxId(com.bloxbean.cardano.client.crypto.Blake2bUtil.blake2bHash256(policy)), BigInteger.valueOf(-1));
    }

    /**
     * A reward withdrawal of {@code amount} with the {@code Rewards} redeemer: {@code sends} become outputs claimed by
     * {@link #rewardRef()}. Returns the transaction; evaluate it with {@link #evaluateWithdraw}.
     */
    public TxModel withdrawTx(java.util.List<org.julclang.state.api.Send> sends, byte[]... signers) {
        var tx = new TxModel(TxModel.Kind.ACTION);
        tx.inputs.add(new TxInInfo(new TxOutRef(new TxId(fill(32, 0x33)), BigInteger.ZERO),
                walletOut(signers.length == 0 ? fill(28, 0xFE) : signers[0], BigInteger.valueOf(50_000_000))));
        for (byte[] sgn : signers) tx.signers.add(sgn);
        if (!sends.isEmpty()) {
            tx.outputClaims = new ArrayList<>();
            for (var snd : sends) {
                tx.outputs.add(new TxOut(snd.to(), snd.value(), snd.datum(), Optional.empty()));
                tx.sendOutputs.add(tx.outputs.size() - 1);
                tx.outputClaims.add(new org.julclang.state.api.OutputClaim(BigInteger.valueOf(tx.outputs.size() - 1), rewardRef()));
            }
        }
        return tx;
    }

    public Verdict evaluateWithdraw(TxModel tx, Object rewards, BigInteger amount) {
        var results = new LinkedHashMap<String, EvalResult>();
        PlutusData rd = data(rewards);
        var b = ScriptContextTestBuilder.rewarding(ownCredential()).redeemer(rd);
        b.withdrawal(ownCredential(), amount);
        b.redeemerEntry(new org.julclang.ledger.ScriptPurpose.Rewarding(ownCredential()), rd);
        results.put("WITHDRAW", run("WITHDRAW", built(fill(b, tx))));
        if (tx.outputClaims != null || tx.depositClaims != null) {
            var v = ScriptContextTestBuilder.rewarding(outputVerifierCredential()).redeemer(outputClaimsData(tx));
            v.withdrawal(ownCredential(), amount);
            results.put("OUTPUT VERIFIER", ValidatorTest.evaluate(outputVerifier, built(fill(v, tx))));
        }
        return new Verdict(results);
    }

    public Verdict evaluateCertify(TxModel tx, org.julclang.ledger.TxCert cert) {
        return evaluateContext("CERTIFY", certifyContext(tx, cert));
    }

    /** The CERTIFY purpose's script context for {@code cert} in the transaction (ADR-0018 M3c: to tamper with as data). */
    public PlutusData certifyContext(TxModel tx, org.julclang.ledger.TxCert cert) {
        var b = ScriptContextTestBuilder.certifying(BigInteger.ZERO, cert).redeemer(PlutusData.integer(0));
        b.certificate(cert);
        return built(fill(b, tx));
    }

    /** Evaluates the contract's script on a script context given as data (ADR-0018 M3c: a context no ledger type can build). */
    public Verdict evaluateContext(String label, PlutusData ctx) {
        var results = new LinkedHashMap<String, EvalResult>();
        results.put(label, run(label, ctx));
        return new Verdict(results);
    }

    /** Evaluates the VOTE purpose for {@code voter} casting {@code votes} (action id -> vote) in the transaction. */
    public Verdict evaluateVote(TxModel tx, org.julclang.ledger.Voter voter,
                                java.util.Map<org.julclang.ledger.GovernanceActionId, org.julclang.ledger.Vote> votes) {
        var all = new LinkedHashMap<org.julclang.ledger.Voter, java.util.Map<org.julclang.ledger.GovernanceActionId, org.julclang.ledger.Vote>>();
        all.put(voter, votes);
        return evaluateVotes(tx, voter, all);
    }

    /**
     * ADR-0018 M3c (K44): evaluates the VOTE purpose for {@code voter}, the transaction holding {@code votes}: every voter's
     * votes in the given order (another voter's too, or none of {@code voter}'s).
     */
    public Verdict evaluateVotes(TxModel tx, org.julclang.ledger.Voter voter,
                                 java.util.Map<org.julclang.ledger.Voter, java.util.Map<org.julclang.ledger.GovernanceActionId, org.julclang.ledger.Vote>> votes) {
        var b = ScriptContextTestBuilder.voting(voter).redeemer(PlutusData.integer(0));
        PlutusData ctx = built(fill(b, tx));
        // The builder has no votes: put them in TxInfo field 12 (votes: Map Voter (Map GovernanceActionId Vote)).
        var outer = new ArrayList<PlutusData.Pair>();
        votes.forEach((who, vs) -> {
            var inner = new ArrayList<PlutusData.Pair>();
            vs.forEach((id, v) -> inner.add(new PlutusData.Pair(data(id), data(v))));
            outer.add(new PlutusData.Pair(data(who), new PlutusData.MapData(inner)));
        });
        var votesMap = new PlutusData.MapData(outer);
        var sc = (PlutusData.ConstrData) ctx;
        var info = (PlutusData.ConstrData) sc.fields().get(0);
        var fields = new ArrayList<>(info.fields());
        fields.set(12, votesMap);
        var newInfo = new PlutusData.ConstrData(info.tag(), fields);
        var newCtx = new PlutusData.ConstrData(sc.tag(), List.of(newInfo, sc.fields().get(1), sc.fields().get(2)));
        var results = new LinkedHashMap<String, EvalResult>();
        results.put("VOTE", run("VOTE", newCtx));
        return new Verdict(results);
    }

    public Verdict evaluatePropose(TxModel tx, org.julclang.ledger.ProposalProcedure procedure) {
        var b = ScriptContextTestBuilder.proposing(BigInteger.ZERO, procedure).redeemer(PlutusData.integer(0));
        var results = new LinkedHashMap<String, EvalResult>();
        results.put("PROPOSE", run("PROPOSE", built(fill(b, tx))));
        return new Verdict(results);
    }

    /** A Ctx over the harness window {@code [T0, T0 + WINDOW_MS)}. */
    public Ctx ctx(byte[] caller, BigInteger received, BigInteger balance) {
        return new Ctx(caller, received, balance, T0, T0.add(WINDOW_MS));
    }

    public static Interval window(BigInteger from, BigInteger to) {
        return new Interval(new IntervalBound(new IntervalBoundType.Finite(from), true),
                new IntervalBound(new IntervalBoundType.Finite(to), false));
    }

    // ------------------------------------------------------------------ live instances

    /** An instance as it sits on chain: its UTxO reference, state and lovelace (deposit included). */
    public record Live<S>(TxOutRef ref, S state, BigInteger lovelace) {}

    /** An instance holding {@code funds} lovelace on top of the deposit. */
    public Live<S> live(S state, BigInteger funds) {
        return new Live<>(LIVE_REF, state, BigInteger.valueOf(spec.minAda()).add(funds));
    }

    // ------------------------------------------------------------------ transactions shaped like the runtime's

    /** A deploy: consumes the seed, mints the thread token, locks the initial state (runtime: StateContractHandle.deploy). */
    public TxModel create(Object createRedeemer, S initial, Ctx ctx) {
        var tx = new TxModel(TxModel.Kind.CREATE);
        byte[] caller = ctx == null ? fill(28, 0xCA) : ctx.caller();
        tx.inputs.add(new TxInInfo(seed, walletOut(caller, BigInteger.valueOf(50_000_000))));
        BigInteger received = ctx == null ? BigInteger.ZERO : ctx.received();
        tx.outputs.add(stateOut(initial, BigInteger.valueOf(spec.minAda()).add(received)));
        tx.stateOutput = 0;
        tx.mint = token(BigInteger.ONE);
        tx.mintRedeemer = data(createRedeemer);
        if (ctx != null) {
            tx.signers.add(caller);
            tx.range = window(ctx.validFrom(), ctx.validTo());
        }
        return tx;
    }

    /**
     * An action: spends the state, continues with {@code next}, pays {@code payouts} (runtime: StateInstance.call).
     *
     * @param signer the caller's key when the call needs a signature (Ctx or {@code @SignedBy}), else null
     * @param ctx    the Ctx if the method declares one, else null
     */
    public TxModel act(Live<S> live, Object spendRedeemer, S next, JulcList<Payout> payouts, byte[] signer, Ctx ctx) {
        var tx = spend(TxModel.Kind.ACTION, live, spendRedeemer, signer, ctx);
        BigInteger received = ctx == null ? BigInteger.ZERO : ctx.received();
        tx.outputs.add(stateOut(next, live.lovelace().add(received).subtract(total(payouts))));
        tx.stateOutput = tx.outputs.size() - 1;
        addPayouts(tx, live, payouts);
        return tx;
    }

    /** Same as {@link #act} without payouts. */
    public TxModel act(Live<S> live, Object spendRedeemer, S next, byte[] signer, Ctx ctx) {
        return act(live, spendRedeemer, next, JulcList.empty(), signer, ctx);
    }

    /** A destroy: spends the state, burns the token, pays out everything (runtime: StateInstance.call). */
    public TxModel destroy(Live<S> live, Object spendRedeemer, Object burnRedeemer, JulcList<Payout> payouts,
                           byte[] signer, Ctx ctx) {
        var tx = spend(TxModel.Kind.DESTROY, live, spendRedeemer, signer, ctx);
        tx.mint = token(BigInteger.ONE.negate());
        tx.mintRedeemer = data(burnRedeemer);
        addPayouts(tx, live, payouts);
        return tx;
    }

    private TxModel spend(TxModel.Kind kind, Live<S> live, Object spendRedeemer, byte[] signer, Ctx ctx) {
        var tx = new TxModel(kind);
        tx.inputs.add(new TxInInfo(live.ref(), stateOut(live.state(), live.lovelace())));
        tx.inputs.add(new TxInInfo(new TxOutRef(new TxId(fill(32, 0x33)), BigInteger.ZERO),
                walletOut(signer == null ? fill(28, 0xFE) : signer, BigInteger.valueOf(50_000_000))));
        tx.spendRedeemers.put(live.ref(), data(spendRedeemer));
        if (signer != null) tx.signers.add(signer);
        if (ctx != null) tx.range = window(ctx.validFrom(), ctx.validTo());
        return tx;
    }

    private void addPayouts(TxModel tx, Live<S> live, JulcList<Payout> payouts) {
        Map<String, BigInteger> owed = new LinkedHashMap<>();
        for (Payout p : payouts) owed.merge(HexFormat.of().formatHex(p.to()), p.lovelace(), BigInteger::add);
        PlutusData tag = data(live.ref());
        for (var e : owed.entrySet()) {
            if (unpaidNegativePayouts && e.getValue().signum() < 0) continue;   // opt-in only: see unpaidNegativePayouts(boolean)
            tx.outputs.add(new TxOut(pkhAddress(HexFormat.of().parseHex(e.getKey())), Value.lovelace(e.getValue()),
                    new OutputDatum.OutputDatumInline(tag), Optional.empty()));
            tx.payoutOutputs.add(tx.outputs.size() - 1);
        }
    }

    // ------------------------------------------------------------------ evaluation

    /** Per-script results of one transaction. */
    public record Verdict(Map<String, EvalResult> results) {
        private static String spendKey(TxOutRef ref) {
            return "SPEND " + ref.index() + "@" + HexFormat.of().formatHex(ref.txId().hash());
        }

        /** The result for the exact input reference. Fails if the harness did not evaluate this spend. */
        public EvalResult spend(TxOutRef ref) {
            var key = spendKey(ref);
            var result = results.get(key);
            if (result == null) throw new IllegalArgumentException("No result for " + key + " in " + results.keySet());
            return result;
        }

        public boolean accepted() {
            return !results.isEmpty() && results.values().stream().allMatch(EvalResult::isSuccess);
        }

        @Override
        public String toString() {
            var sb = new StringBuilder();
            results.forEach((k, r) -> sb.append(k).append(": ").append(r.isSuccess() ? "ok" : "REJECTED")
                    .append(" cpu=").append(r.budgetConsumed().cpuSteps())
                    .append(" mem=").append(r.budgetConsumed().memoryUnits())
                    .append(r.isSuccess() ? "" : " traces=" + r.traces())
                    .append(r instanceof org.julclang.vm.EvalResult.Failure f ? " error=" + f.error() + (Boolean.getBoolean("joust.failedTerm") && f.failedTerm() != null ? " term=" + String.valueOf(f.failedTerm()).substring(0, Math.min(1500, String.valueOf(f.failedTerm()).length())) : "") : "").append('\n'));
            return sb.toString();
        }
    }

    /** The largest quantity a transaction output may hold (the ledger's Word64). */
    public static final BigInteger MAX_OUTPUT_QUANTITY = BigInteger.ONE.shiftLeft(64).subtract(BigInteger.ONE);
    /** The range of a mint entry (the ledger's Int64). */
    public static final BigInteger MIN_MINT = BigInteger.ONE.shiftLeft(63).negate(), MAX_MINT = BigInteger.ONE.shiftLeft(63).subtract(BigInteger.ONE);

    /**
     * What the ledger refuses in a transaction's values before any script runs (implementation review r1, S2 and F1): an
     * output holding a negative quantity or one above 2^64 - 1, a mint entry of zero or outside Int64. A script sees such
     * a transaction (its value equation may even balance: a send of more than the instance holds leaves a negative
     * continuing output), but no such transaction exists, so the harness refuses it as the ledger would. Null when the
     * values are well formed. The ledger's other rules (the minimum lovelace of an output, fees, balance) are not modelled.
     */
    public static String ledgerProblem(TxModel tx) {
        for (int i = 0; i < tx.outputs.size(); i++) {
            for (var p : org.julclang.state.api.Assets.read(tx.outputs.get(i).value()).entrySet()) {
                for (var t : p.getValue().entrySet()) {
                    BigInteger q = t.getValue();
                    if (q.signum() < 0) return "output " + i + " holds a negative quantity of " + p.getKey() + "." + t.getKey() + ": " + q;
                    if (q.compareTo(MAX_OUTPUT_QUANTITY) > 0) {
                        return "output " + i + " holds more than 2^64 - 1 of " + p.getKey() + "." + t.getKey() + ": " + q;
                    }
                }
            }
        }
        for (var e : tx.mint.toPlutusData().entries()) {
            for (var t : ((PlutusData.MapData) e.value()).entries()) {
                BigInteger q = ((PlutusData.IntData) t.value()).value();
                if (q.signum() == 0 || q.compareTo(MIN_MINT) < 0 || q.compareTo(MAX_MINT) > 0) return "a mint entry of zero or outside Int64: " + q;
            }
        }
        return null;
    }

    private boolean ledgerRules = true;

    /**
     * Whether {@link #evaluate} refuses what {@link #ledgerProblem} names (on by default). A budget measurement at quantities
     * no ledger holds (the worst case of the scripts' integer costs) turns it off; nothing else should.
     */
    public StateHarness<S> ledgerRules(boolean on) {
        this.ledgerRules = on;
        return this;
    }

    private boolean unpaidNegativePayouts = false;

    /**
     * Off by default, and nothing but a mutation or parity test should turn it on (ADR-0026 D10 rule 3: the pay pair). On, a
     * payout list that nets a negative amount to an address gets no output for that address: a would-be transaction of a
     * mutant whose {@code #pay} checks are gone then stays one the ledger accepts, so the validators decide it
     * ({@code payout.paid} refuses a non-positive payout) instead of the ledger rule on negative quantities. Off (the
     * default), every owed address gets its output, a negative one included, and {@link #evaluate} refuses that transaction
     * as the ledger does ({@link #ledgerProblem}).
     */
    public StateHarness<S> unpaidNegativePayouts(boolean on) {
        this.unpaidNegativePayouts = on;
        return this;
    }

    private boolean unsentNegativeSends = false;

    /**
     * Off by default, and nothing but a mutation or parity test should turn it on (ADR-0026 D10 rule 3, #234 V208: the send
     * groups). The sends' twin of {@link #unpaidNegativePayouts}: on, a send whose value holds a negative quantity gets no
     * output (the continuing output keeps what it would have sent), so a would-be transaction of a mutant whose
     * {@code #send} checks are gone is no longer refused by the harness's rule on negative quantities, and the validators
     * decide it (the settle's {@code method_value} refuses a non-positive quantity). The harness does not model balance: for a
     * native asset the continuing output then keeps more than the input held, so the transaction is a mutation vector, not
     * one a ledger would necessarily accept (#245 V503). Off (the default), every send gets
     * its output and {@link #evaluate} refuses a negative one as the ledger does ({@link #ledgerProblem}).
     */
    public StateHarness<S> unsentNegativeSends(boolean on) {
        this.unsentNegativeSends = on;
        return this;
    }

    private static boolean negative(Value v) {
        for (var p : org.julclang.state.api.Assets.read(v).values()) {
            for (BigInteger q : p.values()) if (q.signum() < 0) return true;
        }
        return false;
    }

    private TransitionCoverage coverage;

    /** Record subsequent evaluations against this validator's declared transitions. */
    public StateHarness<S> coverage(TransitionCoverage recorder) {
        recorder.checkValidator(spec.validatorClass());
        coverage = recorder;
        return this;
    }

    /**
     * Observes every evaluation of this harness's own validator (each spend of one of its inputs, its mint, and the purposes): the
     * script context it ran on and the result. ADR-0026 D10 uses it to evaluate a second build of the same contract (the
     * other on-chain backend) on exactly the transactions a test evaluates, and to require equal verdicts.
     */
    @FunctionalInterface
    public interface EvaluationObserver {
        /** {@code key}: {@code "SPEND <index>@<txid>"}, {@code "MINT"} or the purpose, as in {@link Verdict#results()}. */
        void observe(String key, PlutusData scriptContext, EvalResult result);
    }

    private EvaluationObserver observer;

    /** Calls {@code o} after each evaluation of this harness's validator (null: none). */
    public StateHarness<S> observer(EvaluationObserver o) {
        observer = o;
        return this;
    }

    /**
     * #253 C187: build every script context in ledger order (each value's policies and names ascending), where it is built.
     * Since #234 r12 C187 (merged from m1d through m2d) every context the harness builds is in ledger order
     * ({@link #built(ScriptContextTestBuilder)}), so this is always the case; M3c's Aiken runs still call it, as their
     * pairing test requires, to say so where the leg attaches.
     */
    public StateHarness<S> buildInLedgerOrder() {
        return this;
    }

    private EvalResult run(String key, PlutusData scriptContext) {
        return run(key, scriptContext, null);
    }

    /**
     * Evaluates this harness's validator on {@code scriptContext}. #234 r16 C202, r17 C206: every evaluation has an id (this
     * JVM's), told to the observer while it observes, and added to {@code ids} (the verdict this result makes up; null: none)
     * before the observer runs. The ids travel with the results, never through thread state: an observer's own (nested)
     * evaluations, on this or another harness, never join the enclosing verdict's.
     */
    private EvalResult run(String key, PlutusData scriptContext, List<Long> ids) {
        EvalResult r = ValidatorTest.evaluate(program, scriptContext);
        long id = OBSERVATIONS.incrementAndGet();
        if (ids != null) ids.add(id);
        if (observer != null) {
            Long before = OBSERVING.get();
            OBSERVING.set(id);
            try {
                observer.observe(key, scriptContext, r);
            } finally {
                if (before == null) OBSERVING.remove();
                else OBSERVING.set(before);
            }
        }
        return r;
    }

    private static final java.util.concurrent.atomic.AtomicLong OBSERVATIONS = new java.util.concurrent.atomic.AtomicLong();
    private static final ThreadLocal<Long> OBSERVING = new ThreadLocal<>();

    /** The id of the evaluation being observed on this thread (inside an {@link EvaluationObserver}), or 0 outside one. */
    public static long observation() {
        Long id = OBSERVING.get();
        return id == null ? 0 : id;
    }

    /** A verdict and the ids of exactly the evaluations of this harness's validator whose results make it up (#234 r17 C206). */
    record Judged(Verdict verdict, long[] ids) {}

    /**
     * #234 r16 C202, r17 C207: the failure of a verdict assertion ({@link #assertAccepted}, {@link #assertRejected},
     * {@link Attacks#assertAllRejected}), created only there ({@link #verdictFailure}), carrying the ids of the evaluations
     * whose results the assertion judged. A second backend's mutation run explains a scenario's failure by a recorded verdict
     * difference only when the failure is exactly an instance issued during that test ({@link #issued}), unwrapped, naming
     * an evaluation whose verdicts differed. Provenance against honest mistakes (a saved assertion rethrown by a later test, a
     * copy): test code is trusted, so a deliberately forged or replayed marker is out of scope.
     */
    public static final class VerdictAssertion extends org.opentest4j.AssertionFailedError {
        private final long[] observations;

        /**
         * The instances issued on this thread since its current test started ({@link #startTest}); null: no run tracks them.
         * Per thread: a mutation run executes mutants' scenarios on parallel threads, each test (and its listener's events)
         * on one thread, so one run's test boundary never forgets another's instances.
         */
        private static final ThreadLocal<java.util.Set<VerdictAssertion>> issuedInTest = new ThreadLocal<>();

        private VerdictAssertion(String message, long[] observations) {
            super(message);
            this.observations = observations.clone();
        }

        /** The ids of the evaluations whose verdicts the assertion judged. */
        public long[] observations() {
            return observations.clone();
        }

        /** A test boundary of a run that attributes failures (on the test's thread): forgets every instance issued before it. */
        public static void startTest() {
            issuedInTest.set(java.util.Collections.newSetFromMap(new java.util.IdentityHashMap<>()));
        }

        /** Whether {@code x} is exactly an instance a verdict check issued on this thread since its last {@link #startTest} (by identity). */
        public static boolean issued(Throwable x) {
            var s = issuedInTest.get();
            return x instanceof VerdictAssertion && s != null && s.contains(x);
        }
    }

    /** Creates (and registers for the running test) a verdict check's failure (#234 r17 C207); only verdict checks call it. */
    static VerdictAssertion verdictFailure(String message, long[] judged) {
        var a = new VerdictAssertion(message, judged);
        var s = VerdictAssertion.issuedInTest.get();
        if (s != null) s.add(a);
        return a;
    }

    public Verdict evaluate(TxModel tx) {
        return judge(tx).verdict();
    }

    /** {@link #evaluate}, with the ids of the evaluations whose results make up the verdict (#234 r17 C206). */
    Judged judge(TxModel tx) {
        var results = new LinkedHashMap<String, EvalResult>();
        var ids = new ArrayList<Long>();
        String ledger = ledgerRules ? ledgerProblem(tx) : null;
        if (ledger != null) {
            results.put("LEDGER", new EvalResult.Failure("the ledger refuses this transaction: " + ledger, new org.julclang.vm.ExBudget(0, 0), List.of()));
            return new Judged(new Verdict(results), new long[0]);
        }
        var spending = coverage == null ? null : new ArrayList<PlutusData>();
        for (var e : tx.spendRedeemers.entrySet()) {
            TxInInfo in = tx.inputs.stream().filter(i -> i.outRef().equals(e.getKey())).findFirst()
                    .orElseThrow(() -> new IllegalStateException("spend redeemer for a missing input"));
            // Another contract's input in the same transaction (ADR-0011 composition) is that contract's harness's job.
            if (in.resolved().address().credential() instanceof Credential.ScriptCredential sc
                    && !java.util.Arrays.equals(sc.hash().hash(), policy)) continue;
            if (spending != null && in.resolved().address().credential() instanceof Credential.ScriptCredential) {
                spending.add(e.getValue());
            }
            PlutusData datum = in.resolved().datum() instanceof OutputDatum.OutputDatumInline d ? d.datum() : null;
            var b = ScriptContextTestBuilder.spending(e.getKey(), datum).redeemer(e.getValue());
            results.put(Verdict.spendKey(e.getKey()), run(Verdict.spendKey(e.getKey()), built(fill(b, tx)), ids));
        }
        if (tx.mintRedeemer != null) {
            var b = ScriptContextTestBuilder.minting(new PolicyId(policy)).redeemer(tx.mintRedeemer);
            results.put("MINT", run("MINT", built(fill(b, tx)), ids));
        }
        if (tx.mapClaims != null) {
            var b = ScriptContextTestBuilder.rewarding(verifierCredential()).redeemer(claimsData(tx));
            results.put("MAP VERIFIER", ValidatorTest.evaluate(verifier, built(fill(b, tx))));
        }
        if (tx.outputClaims != null || tx.depositClaims != null) {
            var b = ScriptContextTestBuilder.rewarding(outputVerifierCredential()).redeemer(outputClaimsData(tx));
            results.put("OUTPUT VERIFIER", ValidatorTest.evaluate(outputVerifier, built(fill(b, tx))));
        }
        var verdict = new Verdict(results);
        if (spending != null) {
            boolean accepted = verdict.accepted();
            for (var redeemer : spending) coverage.observe("spend", redeemer, accepted);
            if (tx.mintRedeemer != null) coverage.observe("mint", tx.mintRedeemer, accepted);
        }
        return new Judged(verdict, ids.stream().mapToLong(Long::longValue).toArray());
    }

    public Verdict assertAccepted(TxModel tx) {
        Judged j = judge(tx);
        Verdict v = j.verdict();
        if (!v.accepted()) throw verdictFailure("expected the transaction to be accepted:\n" + v, j.ids());
        return v;
    }

    public void assertRejected(TxModel tx, String what) {
        Judged j = judge(tx);
        Verdict v = j.verdict();
        if (v.accepted()) throw verdictFailure("expected rejection (" + what + ") but every script accepted:\n" + v, j.ids());
    }

    private Credential verifierCredential() {
        return new Credential.ScriptCredential(new org.julclang.ledger.ScriptHash(verifierHash));
    }

    private static PlutusData claimsData(TxModel tx) {
        org.julclang.core.types.JulcList<org.julclang.state.api.mpf.MapClaim> list =
                org.julclang.core.types.JulcList.empty();
        for (int i = tx.mapClaims.size() - 1; i >= 0; i--) list = list.prepend(tx.mapClaims.get(i));
        return data(new org.julclang.state.api.mpf.MapClaims(list));
    }

    private Credential outputVerifierCredential() {
        return new Credential.ScriptCredential(new org.julclang.ledger.ScriptHash(outputVerifierHash));
    }

    private static PlutusData outputClaimsData(TxModel tx) {
        JulcList<org.julclang.state.api.OutputClaim> list = JulcList.empty();
        if (tx.outputClaims != null) {
            for (int i = tx.outputClaims.size() - 1; i >= 0; i--) list = list.prepend(tx.outputClaims.get(i));
        }
        JulcList<org.julclang.state.api.DepositClaim> deps = JulcList.empty();
        if (tx.depositClaims != null) {
            for (int i = tx.depositClaims.size() - 1; i >= 0; i--) deps = deps.prepend(tx.depositClaims.get(i));
        }
        return data(new org.julclang.state.api.OutputClaims(list, deps));
    }

    /**
     * The script context of a transaction the harness builds, as the ledger holds it (#234 r12 C187): every value in ledger
     * order ({@link ScriptContexts#ledgerOrdered}), applied here, where the transaction is built, so a validator and an
     * {@link EvaluationObserver} see the same ordinary context. A context a test supplies as data ({@link #evaluateContext},
     * a malformed vector) is evaluated as given, never repaired.
     */
    static PlutusData built(ScriptContextTestBuilder b) {
        return ScriptContexts.ledgerOrdered(b.buildPlutusData());
    }

    private ScriptContextTestBuilder fill(ScriptContextTestBuilder b, TxModel tx) {
        tx.withdrawals.forEach((cred, rd) -> {
            b.withdrawal(cred, BigInteger.ZERO);
            if (rd != null) b.redeemerEntry(new org.julclang.ledger.ScriptPurpose.Rewarding(cred), rd);
        });
        if (tx.outputClaims != null || tx.depositClaims != null) {
            b.withdrawal(outputVerifierCredential(), BigInteger.ZERO);
            b.redeemerEntry(new org.julclang.ledger.ScriptPurpose.Rewarding(outputVerifierCredential()), outputClaimsData(tx));
        }
        if (tx.mapClaims != null) {
            b.withdrawal(verifierCredential(), BigInteger.ZERO);
            b.redeemerEntry(new org.julclang.ledger.ScriptPurpose.Rewarding(verifierCredential()), claimsData(tx));
        }
        // The redeemer map, as the ledger builds it: scripts can look up each other's redeemers (ADR-0004 InBatch).
        tx.spendRedeemers.forEach((ref, r) -> b.redeemerEntry(new org.julclang.ledger.ScriptPurpose.Spending(ref), r));
        if (tx.mintRedeemer != null) {
            b.redeemerEntry(new org.julclang.ledger.ScriptPurpose.Minting(new PolicyId(policy)), tx.mintRedeemer);
        }
        tx.inputs.forEach(b::input);
        tx.referenceInputs.forEach(b::referenceInput);
        tx.outputs.forEach(b::output);
        tx.signers.forEach(s -> b.signer(new PubKeyHash(s)));
        b.mint(tx.mint);
        b.validRange(tx.range);
        return b;
    }

    // ------------------------------------------------------------------ building blocks

    public TxOut stateOut(Object state, BigInteger lovelace) {
        return new TxOut(stateAddress(), Value.lovelace(lovelace).merge(token(BigInteger.ONE)),
                new OutputDatum.OutputDatumInline(data(state)), Optional.empty());
    }

    /** A state output of another instance of this contract, {@code id} (ADR-0012 moves between instances). */
    public TxOut instanceOut(byte[] id, Object state, BigInteger lovelace) {
        return new TxOut(stateAddress(), Value.lovelace(lovelace).merge(Value.singleton(new PolicyId(policy), new TokenName(id),
                BigInteger.ONE)), new OutputDatum.OutputDatumInline(data(state)), Optional.empty());
    }

    /**
     * Adds another instance {@code id} of this contract to {@code tx}: spent at {@code ref} with {@code redeemer}, holding
     * {@code state}, continuing with {@code next} (same lovelace). How a move's destination admits the object (ADR-0012 D3).
     */
    public TxModel withInstance(TxModel tx, byte[] id, TxOutRef ref, Object state, Object redeemer, Object next,
                                BigInteger lovelace) {
        var c = tx.copy();
        c.inputs.add(new TxInInfo(ref, instanceOut(id, state, lovelace)));
        c.spendRedeemers.put(ref, data(redeemer));
        c.outputs.add(instanceOut(id, next, lovelace));
        return c;
    }

    public Value token(BigInteger qty) {
        return Value.singleton(new PolicyId(policy), new TokenName(instanceId()), qty);
    }

    /** {@code qty} of the token {@code tx} works on (its instance's, or its object's). */
    public Value token(TxModel tx, BigInteger qty) {
        byte[] name = tx.token != null ? tx.token : instanceId();
        return Value.singleton(new PolicyId(policy), new TokenName(name), qty);
    }

    // ------------------------------------------------------------------ owned objects (ADR-0003)

    /** The object id the harness seed produces: 0x4F ++ blake2b_224(seed ref). */
    public byte[] objectId() {
        return HexFormat.of().parseHex(org.julclang.state.runtime.OwnedObject.objectIdOf(
                HexFormat.of().formatHex(seed.txId().hash()), seed.index().intValueExact()));
    }

    /** Where {@link #liveObject} objects sit. */
    public static final TxOutRef OBJECT_REF = new TxOutRef(new TxId(fill(32, 0x0B)), BigInteger.TWO);

    /** An object at {@link #OBJECT_REF} holding {@code holding} (the generated Holding) and {@code funds} on top of the deposit. */
    public record LiveObject(TxOutRef ref, Object holding, BigInteger lovelace) {}

    public LiveObject liveObject(Object holding, BigInteger funds) {
        return new LiveObject(OBJECT_REF, holding, BigInteger.valueOf(spec.minAda()).add(funds));
    }

    /** The instance UTxO with {@code shared} as a reference input (how objects read @Shared state). */
    public TxInInfo instanceReference(Object shared) {
        return new TxInInfo(LIVE_REF, stateOut(shared, BigInteger.valueOf(spec.minAda())));
    }

    private TxOut objectOut(Object holding, BigInteger lovelace) {
        return new TxOut(stateAddress(), Value.lovelace(lovelace).merge(Value.singleton(new PolicyId(policy),
                new TokenName(objectId()), BigInteger.ONE)), new OutputDatum.OutputDatumInline(data(holding)), Optional.empty());
    }

    /** Creating an object: seed, the instance as a reference input, the object token minted, the object output. */
    public TxModel createObject(Object redeemer, Object holding, Object shared, Ctx ctx) {
        var tx = new TxModel(TxModel.Kind.CREATE);
        tx.token = objectId();
        byte[] caller = ctx == null ? fill(28, 0xCA) : ctx.caller();
        tx.inputs.add(new TxInInfo(seed, walletOut(caller, BigInteger.valueOf(50_000_000))));
        tx.referenceInputs.add(instanceReference(shared));
        BigInteger received = ctx == null ? BigInteger.ZERO : ctx.received();
        tx.outputs.add(objectOut(holding, BigInteger.valueOf(spec.minAda()).add(received)));
        tx.stateOutput = 0;
        tx.mint = Value.singleton(new PolicyId(policy), new TokenName(objectId()), BigInteger.ONE);
        tx.mintRedeemer = data(redeemer);
        if (ctx != null) {
            tx.signers.add(caller);
            tx.range = window(ctx.validFrom(), ctx.validTo());
        }
        return tx;
    }

    /** An owned action: spends the object only (plus the instance by reference when {@code shared} is given). */
    public TxModel actObject(LiveObject obj, Object redeemer, Object nextHolding, JulcList<Payout> payouts, byte[] signer,
                             Ctx ctx, Object shared) {
        var tx = spendObject(TxModel.Kind.ACTION, obj, redeemer, signer, ctx, shared);
        BigInteger received = ctx == null ? BigInteger.ZERO : ctx.received();
        tx.outputs.add(objectOut(nextHolding, obj.lovelace().add(received).subtract(total(payouts))));
        tx.stateOutput = tx.outputs.size() - 1;
        addPayoutsFor(tx, obj.ref(), payouts);
        return tx;
    }

    /** An owned destroy: spends the object, burns its token, pays out everything. */
    public TxModel destroyObject(LiveObject obj, Object redeemer, Object burnRedeemer, JulcList<Payout> payouts,
                                 byte[] signer, Ctx ctx) {
        var tx = spendObject(TxModel.Kind.DESTROY, obj, redeemer, signer, ctx, null);
        tx.mint = Value.singleton(new PolicyId(policy), new TokenName(objectId()), BigInteger.ONE.negate());
        tx.mintRedeemer = data(burnRedeemer);
        addPayoutsFor(tx, obj.ref(), payouts);
        return tx;
    }

    private TxModel spendObject(TxModel.Kind kind, LiveObject obj, Object redeemer, byte[] signer, Ctx ctx, Object shared) {
        var tx = new TxModel(kind);
        tx.token = objectId();
        tx.inputs.add(new TxInInfo(obj.ref(), objectOut(obj.holding(), obj.lovelace())));
        tx.inputs.add(new TxInInfo(new TxOutRef(new TxId(fill(32, 0x33)), BigInteger.ZERO),
                walletOut(signer == null ? fill(28, 0xFE) : signer, BigInteger.valueOf(50_000_000))));
        if (shared != null) tx.referenceInputs.add(instanceReference(shared));
        tx.spendRedeemers.put(obj.ref(), data(redeemer));
        if (signer != null) tx.signers.add(signer);
        if (ctx != null) tx.range = window(ctx.validFrom(), ctx.validTo());
        return tx;
    }

    private void addPayoutsFor(TxModel tx, TxOutRef ref, JulcList<Payout> payouts) {
        Map<String, BigInteger> owed = new LinkedHashMap<>();
        for (Payout p : payouts) owed.merge(HexFormat.of().formatHex(p.to()), p.lovelace(), BigInteger::add);
        PlutusData tag = data(ref);
        for (var e : owed.entrySet()) {
            if (unpaidNegativePayouts && e.getValue().signum() < 0) continue;   // opt-in only: see unpaidNegativePayouts(boolean)
            tx.outputs.add(new TxOut(pkhAddress(HexFormat.of().parseHex(e.getKey())), Value.lovelace(e.getValue()),
                    new OutputDatum.OutputDatumInline(tag), Optional.empty()));
            tx.payoutOutputs.add(tx.outputs.size() - 1);
        }
    }

    // ------------------------------------------------------------------ native assets (ADR-0007)

    /**
     * A UTxO of an asset-aware contract as it sits on chain: its reference, its datum (the state, or the Holding of an
     * object), its full value (lovelace, its own token, native assets) and its token name.
     */
    public record Held(TxOutRef ref, Object datum, Value value, byte[] token) {
        public BigInteger lovelace() {
            return org.julclang.state.api.Assets.lovelaceOf(value);
        }
    }

    /** An instance at {@link #LIVE_REF} holding {@code funds} lovelace on top of the deposit and {@code assets}. */
    public Held held(S state, BigInteger funds, Value assets) {
        return new Held(LIVE_REF, state, ownedValue(instanceId(), funds, assets), instanceId());
    }

    /** An object at {@link #OBJECT_REF} with datum {@code holding}, {@code funds} lovelace and {@code assets}. */
    public Held heldObject(Object holding, BigInteger funds, Value assets) {
        return new Held(OBJECT_REF, holding, ownedValue(objectId(), funds, assets), objectId());
    }

    private Value ownedValue(byte[] token, BigInteger funds, Value assets) {
        return org.julclang.state.api.Assets.add(org.julclang.state.api.Assets.add(
                org.julclang.state.api.Assets.lovelace(BigInteger.valueOf(spec.minAda()).add(funds)),
                org.julclang.state.api.Assets.of(policy, token, BigInteger.ONE)), assets);
    }

    /** The Funds a method sees for {@code h}, with {@code received} offered by the caller. */
    public org.julclang.state.api.Funds funds(Held h, Value received) {
        Value v = org.julclang.state.api.Assets.withoutLovelace(h.value());
        Value held = org.julclang.state.api.Assets.subtract(v, org.julclang.state.api.Assets.of(policy, h.token(), BigInteger.ONE));
        return new org.julclang.state.api.Funds(policy, h.token(), received, held, JulcList.empty());
    }

    /** The Funds of a {@code @Receives} call: as {@link #funds}, plus the deposits claimed on its output (ADR-0011 D3). */
    public org.julclang.state.api.Funds funds(Held h, Value received, JulcList<org.julclang.state.api.DepositClaim> deposits) {
        var f = funds(h, received);
        return new org.julclang.state.api.Funds(f.policy(), f.self(), f.received(), f.held(), deposits);
    }

    /** The Funds of a creation (instance or object): nothing held yet. */
    public org.julclang.state.api.Funds createFunds(boolean object, Value received) {
        return new org.julclang.state.api.Funds(policy, object ? objectId() : instanceId(), received,
                org.julclang.state.api.Assets.none(), JulcList.empty());
    }

    /**
     * A creation in an asset-aware contract (runtime: StateContractHandle.deploy / OwnedObject.create): the output holds
     * the deposit, {@code ctx.received()}, the token and {@code accepted}.
     *
     * @param object create an owned object (the instance {@code shared} is then a reference input)
     */
    public TxModel createWith(Object createRedeemer, Object datum, Ctx ctx, Value accepted, boolean object, Object shared) {
        var tx = new TxModel(TxModel.Kind.CREATE);
        byte[] token = object ? objectId() : instanceId();
        tx.token = token;
        byte[] caller = ctx == null ? fill(28, 0xCA) : ctx.caller();
        tx.inputs.add(new TxInInfo(seed, walletOut(caller, BigInteger.valueOf(50_000_000))));
        if (object) tx.referenceInputs.add(instanceReference(shared));
        BigInteger received = ctx == null ? BigInteger.ZERO : ctx.received();
        tx.outputs.add(new TxOut(stateAddress(), ownedValue(token, received, accepted),
                new OutputDatum.OutputDatumInline(data(datum)), Optional.empty()));
        tx.stateOutput = 0;
        tx.mint = org.julclang.state.api.Assets.of(policy, token, BigInteger.ONE);
        tx.mintRedeemer = data(createRedeemer);
        if (ctx != null) {
            tx.signers.add(caller);
            tx.range = window(ctx.validFrom(), ctx.validTo());
        }
        return tx;
    }

    /**
     * A call in an asset-aware contract (runtime: StateInstance / OwnedObject asset paths): spends {@code h}, continues
     * with {@code nextDatum} (null for a destroy) holding {@code in + received + accepted + mint - payouts - sends}, pays
     * the payouts (tagged), adds each send as an output claimed for {@code h} in the output registry, and mints
     * {@code t.mint()} (plus the burn of the token for a destroy) under {@code mintRedeemer}.
     */
    public TxModel stepWith(Held h, Object spendRedeemer, Object mintRedeemer, org.julclang.state.runtime.Transition<?> t,
                            Object nextDatum, byte[] signer, Ctx ctx, Object shared) {
        boolean destroy = nextDatum == null;
        var tx = new TxModel(destroy ? TxModel.Kind.DESTROY : TxModel.Kind.ACTION);
        tx.token = h.token();
        tx.inputs.add(new TxInInfo(h.ref(), new TxOut(stateAddress(), h.value(),
                new OutputDatum.OutputDatumInline(data(h.datum())), Optional.empty())));
        tx.inputs.add(new TxInInfo(new TxOutRef(new TxId(fill(32, 0x33)), BigInteger.ZERO),
                walletOut(signer == null ? fill(28, 0xFE) : signer, BigInteger.valueOf(50_000_000))));
        if (shared != null) tx.referenceInputs.add(instanceReference(shared));
        tx.spendRedeemers.put(h.ref(), data(spendRedeemer));
        if (signer != null) tx.signers.add(signer);
        if (ctx != null) tx.range = window(ctx.validFrom(), ctx.validTo());

        BigInteger received = ctx == null ? BigInteger.ZERO : ctx.received();
        Value sent = org.julclang.state.api.Assets.none();
        for (var snd : t.sends()) sent = org.julclang.state.api.Assets.add(sent, snd.value());
        for (var dep : t.deposits()) sent = org.julclang.state.api.Assets.add(sent, dep.value());   // ADR-0011 D3
        Value next = org.julclang.state.api.Assets.add(org.julclang.state.api.Assets.add(h.value(),
                org.julclang.state.api.Assets.lovelace(received.subtract(total(t.payouts())))),
                org.julclang.state.api.Assets.add(t.accepted(), t.mint()));
        next = org.julclang.state.api.Assets.subtract(next, sent);
        if (!destroy) {
            tx.outputs.add(new TxOut(stateAddress(), next, new OutputDatum.OutputDatumInline(data(nextDatum)), Optional.empty()));
            tx.stateOutput = tx.outputs.size() - 1;
        }
        addPayoutsFor(tx, h.ref(), t.payouts());
        if (!t.sends().isEmpty()) {
            tx.outputClaims = new ArrayList<>();
            for (var snd : t.sends()) {
                if (unsentNegativeSends && negative(snd.value())) continue;   // opt-in only: see unsentNegativeSends(boolean)
                tx.outputs.add(new TxOut(snd.to(), snd.value(), snd.datum(), Optional.empty()));
                tx.sendOutputs.add(tx.outputs.size() - 1);
                tx.outputClaims.add(new org.julclang.state.api.OutputClaim(BigInteger.valueOf(tx.outputs.size() - 1), h.ref()));
            }
        }
        Value mint = t.mint();
        if (destroy) mint = org.julclang.state.api.Assets.add(mint, org.julclang.state.api.Assets.of(policy, h.token(),
                BigInteger.ONE.negate()));
        if (!org.julclang.state.api.Assets.isEmpty(mint)) {
            tx.mint = mint;
            tx.mintRedeemer = data(mintRedeemer);
        }
        return tx;
    }

    // ------------------------------------------------------------------ intents and batches (ADR-0004)

    /** An intent as it sits on chain: its UTxO reference, generated Intent record, lovelace and token name. */
    public record LiveIntent(TxOutRef ref, Object intent, BigInteger lovelace, byte[] token) {}

    /** The intent id a seed produces: 0x49 ++ blake2b_224(seed ref). */
    public static byte[] intentId(TxOutRef seed) {
        return HexFormat.of().parseHex(org.julclang.state.runtime.IntentHandle.intentIdOf(
                HexFormat.of().formatHex(seed.txId().hash()), seed.index().intValueExact()));
    }

    /** The {@code n}-th test intent's UTxO reference; their transaction ids sort by {@code n} (ledger order). */
    public static TxOutRef intentRef(int n) {
        return new TxOutRef(new TxId(fill(32, 0x40 + n)), BigInteger.valueOf(n));
    }

    /** An intent at {@link #intentRef(int) intentRef(n)}, minted from seed {@code fill(32, 0x20 + n)#0}. */
    public LiveIntent liveIntent(int n, Object intent, BigInteger lovelace) {
        byte[] token = intentId(new TxOutRef(new TxId(fill(32, 0x20 + n)), BigInteger.ZERO));
        return new LiveIntent(intentRef(n), intent, lovelace, token);
    }

    public TxOut intentOut(Object intent, BigInteger lovelace, byte[] token) {
        return new TxOut(stateAddress(), Value.lovelace(lovelace).merge(Value.singleton(new PolicyId(policy),
                new TokenName(token), BigInteger.ONE)), new OutputDatum.OutputDatumInline(data(intent)), Optional.empty());
    }

    /** Creating an intent (runtime: IntentHandle.create): seed, token minted, intent output, owner signs. */
    public TxModel createIntent(org.julclang.state.runtime.IntentCodec<S> codec, Object intent, BigInteger lovelace) {
        var tx = new TxModel(TxModel.Kind.CREATE);
        tx.token = intentId(seed);
        byte[] owner = codec.read(intent).owner();
        tx.inputs.add(new TxInInfo(seed, walletOut(owner, BigInteger.valueOf(50_000_000))));
        tx.outputs.add(intentOut(intent, lovelace, tx.token));
        tx.stateOutput = 0;
        tx.mint = Value.singleton(new PolicyId(policy), new TokenName(tx.token), BigInteger.ONE);
        tx.mintRedeemer = data(codec.create(seed, intent));
        tx.signers.add(owner);
        return tx;
    }

    /** Cancelling an intent (runtime: IntentHandle.cancel): owner signs, token burned, funds back to the owner. */
    public TxModel cancelIntent(org.julclang.state.runtime.IntentCodec<S> codec, LiveIntent it, byte[] signer) {
        var tx = new TxModel(TxModel.Kind.DESTROY);
        tx.token = it.token();
        tx.inputs.add(new TxInInfo(it.ref(), intentOut(it.intent(), it.lovelace(), it.token())));
        tx.spendRedeemers.put(it.ref(), data(codec.cancel()));
        tx.mint = Value.singleton(new PolicyId(policy), new TokenName(it.token()), BigInteger.ONE.negate());
        tx.mintRedeemer = data(codec.burn());
        tx.outputs.add(walletOut(signer, it.lovelace()));
        tx.signers.add(signer);
        return tx;
    }

    /** A batch and the JVM fold that produced it. */
    public record Batch<S>(TxModel tx, org.julclang.state.runtime.Batcher.Plan<S> plan) {}

    /**
     * A batch (runtime: Batcher.run) over the harness window: folds {@code intents} on the JVM in ledger order, then
     * spends the instance with Batch and each applied intent with InBatch, burns their tokens, pays refunds
     * (tagged IntentRefund(intentRef)) and payouts (tagged with the intent's input), and continues the state.
     */
    public Batch<S> batch(Live<S> live, org.julclang.state.runtime.IntentCodec<S> codec, List<LiveIntent> intents) {
        var pending = new ArrayList<org.julclang.state.runtime.Batcher.Pending>();
        for (LiveIntent it : intents) {
            pending.add(new org.julclang.state.runtime.Batcher.Pending(it.ref(), codec.read(it.intent()), it.lovelace(),
                    HexFormat.of().formatHex(it.token()), null));
        }
        BigInteger to = T0.add(WINDOW_MS);
        var plan = org.julclang.state.runtime.Batcher.fold(codec, live.state(),
                live.lovelace().subtract(BigInteger.valueOf(spec.minAda())), pending, T0, to, Integer.MAX_VALUE);
        return batch(live, codec, intents, plan);
    }

    /**
     * A batch transaction for a given {@code plan} rather than the JVM's fold: the plan's applied intents (each one of
     * {@code intents}), their payouts, and its final state and balance. A test states the outcome it expects (from an
     * independent oracle, ADR-0018 J3) or a wrong one, and the validator judges it.
     */
    public Batch<S> batch(Live<S> live, org.julclang.state.runtime.IntentCodec<S> codec, List<LiveIntent> intents,
                          org.julclang.state.runtime.Batcher.Plan<S> plan) {
        BigInteger to = T0.add(WINDOW_MS);
        var tx = new TxModel(TxModel.Kind.ACTION);
        var inputs = new ArrayList<TxInInfo>();
        inputs.add(new TxInInfo(live.ref(), stateOut(live.state(), live.lovelace())));
        inputs.add(new TxInInfo(new TxOutRef(new TxId(fill(32, 0x33)), BigInteger.ZERO),
                walletOut(fill(28, 0xBA), BigInteger.valueOf(50_000_000))));
        tx.spendRedeemers.put(live.ref(), data(codec.batch(T0, to)));
        Value burns = Value.zero();
        for (int i = 0; i < plan.applied().size(); i++) {
            var p = plan.applied().get(i);
            LiveIntent it = intents.stream().filter(x -> x.ref().equals(p.ref())).findFirst().orElseThrow();
            inputs.add(new TxInInfo(it.ref(), intentOut(it.intent(), it.lovelace(), it.token())));
            tx.spendRedeemers.put(it.ref(), data(codec.inBatch()));
            burns = burns.merge(Value.singleton(new PolicyId(policy), new TokenName(it.token()), BigInteger.ONE.negate()));
            tx.outputs.add(new TxOut(p.data().refund(), Value.lovelace(it.lovelace().subtract(p.data().received())),
                    new OutputDatum.OutputDatumInline(data(codec.refundTag(it.ref()))), Optional.empty()));
            tx.payoutOutputs.add(tx.outputs.size() - 1);
            JulcList<Payout> owed = JulcList.empty();
            for (Payout po : plan.payouts().get(i)) owed = owed.prepend(po);
            addPayoutsFor(tx, it.ref(), owed);
        }
        inputs.sort(java.util.Comparator.comparing(TxInInfo::outRef, org.julclang.state.runtime.Batcher.LEDGER_ORDER));
        tx.inputs.addAll(inputs);
        tx.mint = burns;
        tx.mintRedeemer = data(codec.burn());
        tx.outputs.add(stateOut(plan.state(), plan.balance().add(BigInteger.valueOf(spec.minAda()))));
        tx.stateOutput = tx.outputs.size() - 1;
        tx.range = window(T0, to);
        return new Batch<>(tx, plan);
    }

    public static TxOut walletOut(byte[] pkh, BigInteger lovelace) {
        return new TxOut(pkhAddress(pkh), Value.lovelace(lovelace), new OutputDatum.NoOutputDatum(), Optional.empty());
    }

    public static Address pkhAddress(byte[] pkh) {
        return new Address(new Credential.PubKeyCredential(new PubKeyHash(pkh)), Optional.empty());
    }

    /**
     * Record (or ledger value) to on-chain data, the same path the runtime uses: PlutusDataAdapter, then the canonical
     * CBOR that cardano-client-lib writes (which sorts map keys), then back. So a state whose maps are not in
     * canonical order is seen here exactly as it would land on chain.
     */
    public static PlutusData data(Object o) {
        if (o instanceof PlutusData d) return d;
        if (o instanceof org.julclang.ledger.TxOutRef r) return r.toPlutusData();
        try {
            var ccl = PlutusDataAdapter.convert(o);
            byte[] onChain = com.bloxbean.cardano.client.common.cbor.CborSerializationUtil.serialize(ccl.serialize(), true);
            return PlutusDataAdapter.fromClientLib(com.bloxbean.cardano.client.plutus.spec.PlutusData.deserialize(onChain));
        } catch (Exception e) {
            throw new IllegalStateException("cannot encode " + o, e);
        }
    }

    public static BigInteger total(JulcList<Payout> payouts) {
        BigInteger t = BigInteger.ZERO;
        for (Payout p : payouts) t = t.add(p.lovelace());
        return t;
    }

    public static byte[] fill(int len, int b) {
        var a = new byte[len];
        Arrays.fill(a, (byte) b);
        return a;
    }

    /** Strips CBOR byte-string headers (scripts are CBOR-wrapped flat, sometimes twice). */
    static byte[] unwrapCbor(byte[] b) {
        byte[] cur = b;
        for (int i = 0; i < 3; i++) {
            int major = (cur[0] & 0xFF) >> 5;
            if (major != 2) return cur;
            int info = cur[0] & 0x1F;
            int header;
            long len;
            if (info < 24) { header = 1; len = info; }
            else if (info == 24) { header = 2; len = cur[1] & 0xFF; }
            else if (info == 25) { header = 3; len = ((cur[1] & 0xFF) << 8) | (cur[2] & 0xFF); }
            else if (info == 26) { header = 5; len = ((long) (cur[1] & 0xFF) << 24) | ((cur[2] & 0xFF) << 16) | ((cur[3] & 0xFF) << 8) | (cur[4] & 0xFF); }
            else return cur;
            if (header + len != cur.length) return cur;
            cur = Arrays.copyOfRange(cur, header, cur.length);
        }
        return cur;
    }

    @SuppressWarnings("unused")
    private static List<String> list(String... s) {
        return new ArrayList<>(List.of(s));
    }
}
