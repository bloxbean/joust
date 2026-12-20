package org.julclang.state.runtime;

import com.bloxbean.cardano.client.address.AddressProvider;
import com.bloxbean.cardano.client.address.Credential;
import com.bloxbean.cardano.client.api.MinAdaCalculator;
import com.bloxbean.cardano.client.api.model.Amount;
import com.bloxbean.cardano.client.api.model.ProtocolParams;
import com.bloxbean.cardano.client.api.model.Utxo;
import com.bloxbean.cardano.client.account.Account;
import com.bloxbean.cardano.client.crypto.Blake2bUtil;
import com.bloxbean.cardano.client.plutus.spec.PlutusData;
import com.bloxbean.cardano.client.plutus.spec.PlutusV3Script;
import com.bloxbean.cardano.client.quicktx.Tx;
import com.bloxbean.cardano.client.transaction.spec.Asset;
import com.bloxbean.cardano.client.transaction.spec.TransactionOutput;
import com.bloxbean.cardano.client.transaction.spec.Value;
import com.bloxbean.cardano.client.util.HexUtil;
import org.julclang.clientlib.PlutusDataAdapter;
import org.julclang.ledger.TxId;
import org.julclang.ledger.TxOutRef;
import org.julclang.state.api.Ctx;
import org.julclang.state.api.RequireException;

import java.math.BigInteger;
import java.util.List;

/**
 * One contract type on one network: its script, policy id and the (enterprise) address every instance lives at.
 * Creates instances ({@link #deploy}) and reconnects to existing ones ({@link #at}).
 */
public final class StateContractHandle<S> {

    final StateRuntime runtime;
    final ContractSpec<S> spec;
    final PlutusV3Script script;
    final String policyId;
    final String address;

    final Object params;
    final String rewardAddress;

    private static byte[] hashOf(PlutusV3Script s) {
        try {
            return s.getScriptHash();
        } catch (Exception e) {
            throw new JoustException("cannot hash a script", e);
        }
    }

    /** The reward address of this script's stake credential (ADR-0010). */
    public String rewardAddress() { return rewardAddress; }

    /** Registers this script's stake credential (legacy registration: no script witness; anyone may). */
    public void registerStake(Account payer) {
        var tx = new com.bloxbean.cardano.client.quicktx.Tx().registerStakeAddress(rewardAddress).from(payer.baseAddress());
        new TxRunner(runtime).submitPlain(tx, payer, "register the " + spec.name() + " stake credential");
    }

    /**
     * Delegates this script's stake to {@code poolId} (bech32 or hex): runs the contract's {@code @Certify} handler,
     * signed by {@code caller} and {@code cosigners} ({@code @Quorum}; ADR-0010).
     */
    public String delegateTo(String poolId, Account caller, Account... cosigners) {
        Utxo ref = ensureReferenceScript(caller);
        var tx = TxRunner.newTx().readFrom(ref)   // a composition's shared transaction, if inside one (ADR-0013 D1)
                .delegateTo(new com.bloxbean.cardano.client.address.Address(rewardAddress), poolId,
                        com.bloxbean.cardano.client.plutus.spec.ConstrPlutusData.of(0));
        return submitPurpose(tx, caller, cosigners, "delegate the " + spec.name() + " stake");
    }

    /** The rewards withdrawable from this script's stake credential. */
    public BigInteger rewardBalance() {
        try {
            var r = runtime.backend().getAccountService().getAccountInformation(rewardAddress);
            if (!r.isSuccessful() || r.getValue() == null || r.getValue().getWithdrawableAmount() == null) return BigInteger.ZERO;
            return new BigInteger(r.getValue().getWithdrawableAmount());
        } catch (Exception e) {
            return BigInteger.ZERO;
        }
    }

    /**
     * Withdraws {@code amount} rewards with the {@code @Withdraw} redeemer, sending them as the handler returned:
     * each send claimed in the output registry by RewardRef (ADR-0010 r2).
     */
    public String withdrawRewards(Object rewardsRedeemer, BigInteger amount, org.julclang.core.types.JulcList<org.julclang.state.api.Send> sends,
                                  Account caller, Account... cosigners) {
        Utxo ref = ensureReferenceScript(caller);
        var tx = TxRunner.newTx().readFrom(ref).withdraw(rewardAddress, amount,
                rewardsRedeemer instanceof com.bloxbean.cardano.client.plutus.spec.PlutusData d ? d : PlutusDataAdapter.convert(rewardsRedeemer));
        byte[] h = hashOf(script);
        var by = new TxOutRef(new TxId(com.bloxbean.cardano.client.crypto.Blake2bUtil.blake2bHash256(h)), BigInteger.valueOf(-1));
        var claims = new java.util.ArrayList<org.julclang.state.api.OutputClaim>();
        var expected = new java.util.ArrayList<TxRunner.ExpectedSend>();
        var cap = TxRunner.capture();
        int index = TxRunner.outputOffset();   // inside a composition, after the outputs before this call
        for (var snd : sends) {
            String addr = LedgerAddresses.toBech32(snd.to(), runtime.network());
            var amounts = AssetTx.amounts(snd.value());
            tx.payToAddress(addr, amounts);
            claims.add(new org.julclang.state.api.OutputClaim(BigInteger.valueOf(index), by));
            expected.add(new TxRunner.ExpectedSend(index, addr, null, null, snd.value()));
            index++;
        }
        if (!claims.isEmpty()) {
            org.julclang.core.types.JulcList<org.julclang.state.api.OutputClaim> list = org.julclang.core.types.JulcList.empty();
            for (int i = claims.size() - 1; i >= 0; i--) list = list.prepend(claims.get(i));
            // In a composition (a wallet's prepare), the composition attaches every call's claims in one redeemer.
            if (cap != null) cap.claims.addAll(claims);
            else runtime.outputVerifier().attachRedeemer(tx, new org.julclang.state.api.OutputClaims(list, org.julclang.core.types.JulcList.empty()), caller);
        }
        var signers = new java.util.ArrayList<byte[]>();
        signers.add(Keys.pkh(caller));
        for (Account a : cosigners) signers.add(Keys.pkh(a));
        var scripts = new java.util.ArrayList<com.bloxbean.cardano.client.plutus.spec.PlutusScript>(List.of(script));
        if (!claims.isEmpty()) scripts.add(runtime.outputVerifier().script());
        return new TxRunner(runtime, List.of(cosigners)).submit(tx, caller, null, signers.toArray(new byte[0][]), null,
                List.of(), expected, scripts.toArray(new com.bloxbean.cardano.client.plutus.spec.PlutusScript[0]),
                "withdraw " + spec.name() + " rewards");
    }

    private String submitPurpose(Tx tx, Account caller, Account[] cosigners, String what) {
        var signers = new java.util.ArrayList<byte[]>();
        signers.add(Keys.pkh(caller));
        for (Account a : cosigners) signers.add(Keys.pkh(a));
        return new TxRunner(runtime, List.of(cosigners)).submit(tx, caller, null, signers.toArray(new byte[0][]), null,
                List.of(), List.of(), new com.bloxbean.cardano.client.plutus.spec.PlutusScript[]{script}, what);
    }

    public StateContractHandle(StateRuntime runtime, ContractSpec<S> spec) {
        this(runtime, spec, null);
    }

    /**
     * A contract with deploy-time parameters (ADR-0009 D1): the script is the validator with {@code params} applied, so
     * its policy id and address belong to this parameter set.
     */
    public StateContractHandle(StateRuntime runtime, ContractSpec<S> spec, Object params) {
        this.runtime = runtime;
        this.spec = spec;
        this.params = params;
        this.script = scriptFor(spec, params);
        try {
            this.policyId = HexUtil.encodeHexString(script.getScriptHash());
        } catch (Exception e) {
            // Issue #73: the cause's message is the reason (a parameter refusal, say): say it, not only that hashing failed.
            throw new JoustException("cannot hash the " + spec.name() + " script: " + e.getMessage(), e);
        }
        this.address = spec.stakeSelf()
                ? AddressProvider.getBaseAddress(Credential.fromScript(hashOf(script)), Credential.fromScript(hashOf(script)),
                        runtime.network()).toBech32()
                : AddressProvider.getEntAddress(script, runtime.network()).toBech32();
        this.rewardAddress = AddressProvider.getRewardAddress(script, runtime.network()).toBech32();
        if (spec.hasKeyed()) checkWindows();
    }

    /**
     * ADR-0016 D1/D7: refuses a keyed type whose link window {@code W} is shorter than two slots of this network, and
     * warns when it is longer than a page's window limit in this network's slots.
     */
    private void checkWindows() {
        long slot = runtime.chainTime().slotLengthMs();
        long[] page = runtime.pageLimits();
        for (KeyedType<?> k : spec.keyed()) {
            if (k.windowMs() < 2 * slot) {
                throw new JoustException(spec.name() + "." + k.name() + ": linkWindowMs " + k.windowMs() + " is shorter than two "
                        + slot + " ms slots of this network; no relink could fit it (ADR-0016 D1)");
            }
            if (page != null && k.windowMs() > page[1] * slot) {
                runtime.log("warning: " + spec.name() + "." + k.name() + ": linkWindowMs " + k.windowMs() + " exceeds the page's"
                        + " limit of " + page[1] + " slots (" + page[1] * slot + " ms); pages will use shorter windows (ADR-0016 D7)");
            }
        }
    }

    /**
     * The unapplied script of {@code spec}, checked: the one place a contract's script is read for serving or advertising
     * (ADR-0026 D3a layer 1, r11; #230 r7 D31). An Aiken contract's script comes only from its build, vouched for by the pin
     * beside its validator class ({@link ValidatorScripts#checkAikenPin}); a JuLC contract's is its given script, else the one
     * beside its validator class (M1c S1). For a contract with {@code @Params} it is the template, before any parameter is
     * applied: never a deployment's hash. {@link #scriptFor} and the dev host's catalogue both read scripts through this.
     */
    public static PlutusV3Script unappliedScript(ContractSpec<?> spec) {
        checkBackend(spec);
        String cbor = spec.scriptCborHex() != null ? spec.scriptCborHex() : ValidatorScripts.output(spec.validatorClass()).cborHex();
        PlutusV3Script script = PlutusV3Script.builder().cborHex(cbor).build();
        if (spec.scriptHash() != null) checkScriptHash(spec, script);
        return script;
    }

    /**
     * ADR-0026 D3a (#230 r6, final pass D38): refuses an Aiken spec whose script its build does not vouch for, and an unknown
     * backend. A generated client's script is vouched for by the pin beside its validator class; a described contract's
     * given script by the hash its description carries ({@code x-joust.onchain.scriptHash}), checked against it in
     * {@link #checkScriptHash}.
     */
    private static void checkBackend(ContractSpec<?> spec) {
        if (spec.onchain() == null) return;
        if (!spec.isAiken()) throw new JoustException(spec.name() + ": unknown on-chain backend " + spec.onchain());
        if (spec.scriptCborHex() != null && spec.validatorClass() == null) {
            // A described contract (ADR-0015 D4): only with the hash its build gave the script, compared once it is read.
            if (spec.scriptHash() == null) {
                throw new JoustException(spec.name() + " was built by the Aiken backend, but its description gives no script hash"
                        + " (x-joust.onchain.scriptHash): the script given with it cannot be paired with that build, and is refused"
                        + " (ADR-0026 D3a)");
            }
            return;
        }
        if (spec.scriptCborHex() != null || spec.validatorClass() == null) {
            throw new JoustException(spec.name() + " was built by the Aiken backend: its script is loaded only from its build"
                    + " (the validator class and the pin beside it, or a description with the script's hash), never from a given"
                    + " script alone");
        }
        ValidatorScripts.checkAikenPin(spec.validatorClass());
    }

    /** Refuses {@code script} unless its hash is the one {@code spec} names ({@link ContractSpec#scriptHash}). */
    private static void checkScriptHash(ContractSpec<?> spec, PlutusV3Script script) {
        String actual;
        try {
            actual = HexUtil.encodeHexString(script.getScriptHash());
        } catch (Exception e) {
            throw new JoustException(spec.name() + ": the given script cannot be read: " + e.getMessage(), e);
        }
        if (!spec.scriptHash().equals(actual)) {
            throw new JoustException(spec.name() + ": the given script has the hash " + actual + ", but its build gave "
                    + spec.scriptHash() + (spec.isAiken() ? " (x-joust.onchain.scriptHash)" : "") + ": it is not that build's"
                    + " script, and is refused (ADR-0026 D3a)");
        }
    }

    /** The applied script of {@code spec} for {@code params} (null: none); refuses one too large to publish by reference. */
    public static PlutusV3Script scriptFor(ContractSpec<?> spec, Object params) {
        PlutusV3Script unapplied = unappliedScript(spec);   // checked (D3a layer 1); applied below as before
        PlutusV3Script s = spec.scriptCborHex() != null && params != null
                // A described contract (ADR-0015 D4): its compiled script with the params (Data) applied.
                ? org.julclang.clientlib.JulcScriptAdapter.fromProgram(org.julclang.clientlib.JulcScriptAdapter
                        .toProgram(spec.scriptCborHex()).applyParams(params instanceof org.julclang.core.PlutusData d ? d
                                : PlutusDataAdapter.fromClientLib(PlutusDataAdapter.convert(params))))
                : spec.scriptCborHex() != null ? unapplied
                // The script beside the validator class, never another validator's of the same simple name (M1c S1).
                : params == null ? ValidatorScripts.load(spec.validatorClass())
                : ValidatorScripts.load(spec.validatorClass(), PlutusDataAdapter.convert(params));
        int size = HexUtil.decodeHexString(s.getCborHex()).length;
        if (size > 15_000) {
            throw new JoustException(spec.name() + ": the applied script is " + size + " bytes; a reference script must fit a"
                    + " 16 KB transaction (ADR-0009 r2)");
        }
        return s;
    }

    /** The policy id (script hash) of {@code spec} with {@code params} applied: pin it to tell deployments apart. */
    public static String policyIdFor(ContractSpec<?> spec, Object params) {
        try {
            return HexUtil.encodeHexString(scriptFor(spec, params).getScriptHash());
        } catch (JoustException e) {
            throw e;
        } catch (Exception e) {
            // Issue #73: the cause's message is the reason (a parameter refusal, say): say it, not only that hashing failed.
            throw new JoustException("cannot hash the " + spec.name() + " script: " + e.getMessage(), e);
        }
    }

    /** The deploy-time parameters, or null. */
    public Object params() { return params; }

    /** The reference-script UTxO the contract's transactions read the script from (null until found or created). */
    private volatile Utxo referenceScript;

    public String policyId() { return policyId; }
    public String address() { return address; }
    public PlutusV3Script script() { return script; }
    public ContractSpec<S> spec() { return spec; }
    public StateRuntime runtime() { return runtime; }

    /**
     * The UTxO holding this contract's script as a reference script (CIP-33), at the contract's own address without a
     * thread token: the validator never lets it be spent (I10), so it stays available. Found on chain, or null.
     */
    public Utxo findReferenceScript() {
        if (runtime.hostedCall()) return runtime.hostedReference(address, policyId);
        // As VerifierHandle.find: a scoped call neither reads nor fills the cross-call cache (ADR-0022 D8).
        boolean scoped = runtime.callScope() != null;
        if (!scoped && referenceScript != null) return referenceScript;
        var pinned = runtime.referenceScript(policyId);
        if (pinned != null && (pinned.getAddress() == null || !pinned.getAddress().equals(address))) pinned = null;
        if (pinned != null && !scoped) {
            referenceScript = pinned;
            return pinned;
        }
        // A scoped call trusts only this call's answers: a pin is used once the answer shows it (a rollback may have
        // removed it since the runtime was built; #145 Codex review), else the answer's own reference script.
        Utxo first = null;
        try {
            // Unscoped, 19 pages, as always; a scoped call, or one looking for a pin, every page until the answer runs out:
            // absence must be the answer's, not a page cut (#145 Codex).
            // Scoped, a failed page is a failed read, not the end of the answer: absence would publish a copy (Pages).
            var walk = new Pages(runtime, address, 100, scoped || pinned != null ? VerifierHandle.PIN_PAGES : 19);
            for (var list = walk.next(); list != null; list = walk.next()) {
                for (Utxo u : list) {
                    if (!policyId.equalsIgnoreCase(u.getReferenceScriptHash())) continue;
                    if (pinned == null) {
                        if (!scoped) referenceScript = u;
                        return u;
                    }
                    if (Designation.ref(u).equals(Designation.ref(pinned))) return u;
                    if (first == null) first = u;
                }
            }
        } catch (Exception e) {
            throw new JoustException("cannot look up the " + spec.name() + " reference script", e);
        }
        return first;
    }

    /**
     * Publishes the script as a reference script, paid by {@code payer}, unless it is already on chain. Its min-ADA
     * deposit (about 4.3 lovelace per script byte) stays locked with it.
     */
    public Utxo ensureReferenceScript(Account payer) {
        Utxo existing = findReferenceScript();
        if (existing != null) return existing;
        if (runtime.hostedCall()) throw new CallScope.Refusal("prerequisite", "missing reference script at " + address);
        var tx = new com.bloxbean.cardano.client.quicktx.Tx()
                .payToAddress(address, List.of(Amount.lovelace(referenceScriptDeposit())), script)
                .from(payer.baseAddress());
        String txHash = new TxRunner(runtime).submitPlain(tx, payer, "publish the " + spec.name() + " reference script");
        for (int i = 0; i < 60 && findReferenceScript() == null; i++) TxRunner.sleep(500);
        Utxo published = findReferenceScript();
        if (published == null) throw new PendingTransactionException(txHash, "reference script not visible yet");
        runtime.log("published the " + spec.name() + " reference script in " + txHash);
        return published;
    }

    /**
     * The transaction publishing this contract's reference script, unsigned, paid from {@code payerAddress} (a wallet
     * signs it; ADR-0015 D5: the engine submits nothing), or null when the script is already on chain.
     */
    public com.bloxbean.cardano.client.transaction.spec.Transaction prepareReferenceScript(String payerAddress) {
        if (findReferenceScript() != null) return null;
        var tx = new com.bloxbean.cardano.client.quicktx.Tx()
                .payToAddress(address, List.of(Amount.lovelace(referenceScriptDeposit())), script)
                .from(payerAddress);
        try {
            var ctx = Designation.builder(runtime, null).compose(tx)
                    .feePayer(payerAddress)
                    .additionalSignersCount(1);
            // Claimed for a while: a wallet signs and submits it later, and it has no validity bound (F63).
            var claimed = Designation.build(runtime.claimStore(), payerAddress, null, ctx::build);
            return TxRunner.exportPrepared(runtime, "publish the " + spec.name() + " reference script", claimed);
        } catch (ReservedInputException e) {
            throw e;
        } catch (BodyBalance.UnbalancedException e) {
            throw e;   // the runtime refused its own body: not a build failure (R4)
        } catch (Exception e) {
            throw new SubmitException("publish the " + spec.name() + " reference script: could not build the transaction: "
                    + e.getMessage(), e);
        }
    }

    /** Bounded wallet publication using the complete holder answer for this call (ADR-0022 D14). */
    public PreparedTx prepareReferenceScript(String payerAddress, long validTo, List<Utxo> holderOutputs) {
        if (Publication.present(holderOutputs, address, policyId)) return null;
        var tx = new com.bloxbean.cardano.client.quicktx.Tx()
                .payToAddress(address, List.of(Amount.lovelace(referenceScriptDeposit())), script);
        return Publication.build(runtime, payerAddress, validTo, tx);
    }

    /** Pure registration of this contract's withdrawal credential. */
    public PreparedTx prepareStakeRegistration(String payerAddress, long validTo) {
        return Publication.build(runtime, payerAddress, validTo,
                new com.bloxbean.cardano.client.quicktx.Tx().registerStakeAddress(rewardAddress));
    }

    private BigInteger referenceScriptDeposit() {
        try {
            ProtocolParams pp = runtime.backend().getEpochService().getProtocolParameters().getValue();
            var out = TransactionOutput.builder()
                    .address(address)
                    .value(Value.builder().coin(BigInteger.valueOf(2_000_000)).build())
                    .scriptRef(script)
                    .build();
            return new MinAdaCalculator(pp).calculateMinAda(out).add(BigInteger.valueOf(1_000_000));
        } catch (Exception e) {
            throw new JoustException("cannot compute the reference script deposit", e);
        }
    }

    /** Reconnects to an existing instance by its id (hex thread-token name). */
    public StateInstance<S> at(String instanceId) {
        return new StateInstance<>(this, instanceId);
    }

    /** The instance id a seed UTxO produces: {@code blake2b_256(txId ++ I2OSP(index, 2))}, hex. */
    public static String instanceIdOf(String seedTxHash, int seedIndex) {
        if (seedIndex < 0 || seedIndex > 0xFFFF) throw new IllegalArgumentException("seed index out of range");
        byte[] tx = HexUtil.decodeHexString(seedTxHash);
        byte[] buf = new byte[tx.length + 2];
        System.arraycopy(tx, 0, buf, 0, tx.length);
        buf[tx.length] = (byte) (seedIndex >> 8);
        buf[tx.length + 1] = (byte) seedIndex;
        return HexUtil.encodeHexString(Blake2bUtil.blake2bHash256(buf));
    }

    /** Creates a new instance: consumes a seed UTxO of the caller, mints the thread token, locks the initial state. */
    public DeployResult<S> deploy(Deploy<S> d) {
        // The seed is picked and claimed in this scope, released once the deployment was built (or failed; F71).
        try (var picks = Designation.scope()) {
            return deployInScope(d);
        }
    }

    private DeployResult<S> deployInScope(Deploy<S> d) {
        if (spec.hasKeyed() && TxRunner.capture() != null) TxRunner.capture().keyedCreation = true;   // R-G1
        Account caller = d.caller();
        byte[] callerPkh = Keys.pkh(caller);
        // Publish reference scripts first: doing so spends the caller's UTxOs, so the seed is picked afterwards.
        Utxo ref = ensureReferenceScript(caller);
        boolean maps = spec.layout().hasMaps();
        if (maps) runtime.mapVerifier().ensure(caller);
        Utxo seed = pickSeed(caller);
        String instanceId = instanceIdOf(seed.getTxHash(), seed.getOutputIndex());
        var instance = new StateInstance<>(this, instanceId);

        Window window = d.usesCtx() ? Window.open(runtime, spec, List.of(), List.of(), null, "deploy") : null;
        Ctx ctx = window == null
                ? new Ctx(callerPkh, d.received(), BigInteger.ZERO, BigInteger.ZERO, BigInteger.ZERO)
                : new Ctx(callerPkh, d.received(), BigInteger.ZERO, window.fromMs(), window.toMs());
        if (d.assetRun() != null) return deployAssets(d, ref, seed, instance, ctx, window, callerPkh);
        MerkleSupport merkle = maps ? new MerkleSupport(runtime.mapProver()) : null;
        // The developer's @Init, on the JVM; a .jsc 2 refusal names its .jsc sites (D12).
        S made = JscMessages.run(spec, () -> maps ? merkle.run(() -> d.run().apply(ctx)) : d.run().apply(ctx));
        var seedOwner = new TxOutRef(new TxId(HexUtil.decodeHexString(seed.getTxHash())),
                BigInteger.valueOf(seed.getOutputIndex()));
        java.util.List<org.julclang.state.api.mpf.MapClaim> claims = java.util.List.of();
        S initial = made;
        if (maps) {
            var prepared = merkle.prepareCreation(HexUtil.decodeHexString(policyId), spec.layout(), made, seedOwner);
            claims = prepared.claims();
            initial = prepared.stored();
        }
        PlutusData datum = PlutusDataAdapter.convert(initial);
        Datums.checkSize(spec, datum, "deploy");
        Datums.checkCanonical(spec, datum, "deploy");

        var seedRef = new TxOutRef(new TxId(HexUtil.decodeHexString(seed.getTxHash())),
                BigInteger.valueOf(seed.getOutputIndex()));
        PlutusData redeemer = PlutusDataAdapter.convert(d.redeemer().make(seedRef, ctx));
        BigInteger lovelace = BigInteger.valueOf(spec.minAda()).add(d.received());
        if (spec.hasKeyed()) checkInitArguments(redeemer, d.usesCtx());

        var tx = TxRunner.collect(TxRunner.newTx(), seed, null)
                .readFrom(ref);
        var minted = new java.util.ArrayList<Asset>(List.of(new Asset("0x" + instanceId, BigInteger.ONE)));
        var heads = spec.hasKeyed() ? headOutputs(instanceId, minted) : java.util.List.<TxRunner.ExpectedState>of();
        TxRunner.mint(tx, policyId, minted, redeemer);
        tx.payToContract(address, List.of(Amount.lovelace(lovelace), new Amount(instance.unit(), BigInteger.ONE)), datum);
        for (var h : heads) {
            tx.payToContract(address, List.of(Amount.lovelace(h.lovelace()), new Amount(h.unit(), BigInteger.ONE)), h.datum());
        }
        if (maps) runtime.mapVerifier().attach(tx, claims, caller);

        var expected = new TxRunner.ExpectedState(instance.unit(), lovelace, datum);
        var runner = new TxRunner(runtime);
        runner.extraExpected = heads;
        String txHash = runner.submit(tx, caller, window, d.usesCtx() ? new byte[][]{callerPkh} : new byte[0][],
                expected, List.of(), maps ? new com.bloxbean.cardano.client.plutus.spec.PlutusScript[]{script,
                        runtime.mapVerifier().script()} : new com.bloxbean.cardano.client.plutus.spec.PlutusScript[]{script},
                "deploy " + spec.name());
        instance.awaitState(txHash);
        return new DeployResult<>(instance, txHash, initial);
    }

    /** Deploys an asset-aware contract (ADR-0007): the init may take native assets in. */
    private DeployResult<S> deployAssets(Deploy<S> d, Utxo ref, Utxo seed, StateInstance<S> instance, Ctx ctx, Window window,
                                         byte[] callerPkh) {
        String what = "deploy " + spec.name();
        org.julclang.state.api.Assets.check(d.receivedAssets(), what + ": received assets");
        byte[] policy = HexUtil.decodeHexString(policyId);
        byte[] id = HexUtil.decodeHexString(instance.instanceId());
        var funds = new org.julclang.state.api.Funds(policy, id, d.receivedAssets(), org.julclang.state.api.Assets.none(),
                org.julclang.core.types.JulcList.empty());
        boolean maps = spec.layout().hasMaps();
        MerkleSupport merkle = maps ? new MerkleSupport(runtime.mapProver()) : null;
        Transition<S> t = maps ? merkle.run(() -> d.assetRun().apply(ctx, funds)) : d.assetRun().apply(ctx, funds);
        var seedRef = new TxOutRef(new TxId(HexUtil.decodeHexString(seed.getTxHash())), BigInteger.valueOf(seed.getOutputIndex()));
        S stored = t.next();
        java.util.List<org.julclang.state.api.mpf.MapClaim> claims = java.util.List.of();
        if (maps) {
            var prepared = merkle.prepareCreation(policy, spec.layout(), t.next(), seedRef);
            claims = prepared.claims();
            stored = prepared.stored();
        }
        PlutusData datum = PlutusDataAdapter.convert(stored);
        Object redeemer = d.redeemer().make(seedRef, ctx);
        var tx = TxRunner.collect(TxRunner.newTx(), seed, null).readFrom(ref);
        var inValue = org.julclang.state.api.Assets.add(org.julclang.state.api.Assets.lovelace(BigInteger.valueOf(spec.minAda())),
                org.julclang.state.api.Assets.of(policy, id, BigInteger.ONE));
        var applied = AssetTx.apply(tx, this, d.caller(), what, null, inValue, d.received(), d.receivedAssets(), t,
                instance.unit(), id, datum, redeemer, null, true, seed);
        if (maps) runtime.mapVerifier().attach(tx, claims, d.caller());
        String txHash = new TxRunner(runtime).submit(tx, d.caller(), window, d.usesCtx() ? new byte[][]{callerPkh} : new byte[0][],
                applied.expected(), List.of(), List.of(), maps
                        ? new com.bloxbean.cardano.client.plutus.spec.PlutusScript[]{script, runtime.mapVerifier().script()}
                        : new com.bloxbean.cardano.client.plutus.spec.PlutusScript[]{script}, what);
        instance.awaitState(txHash);
        return new DeployResult<>(instance, txHash, stored);
    }

    /**
     * Adopts {@code prior}, an instance of the previous version, as an instance of this contract (ADR-0011 D4). Runs
     * only inside a {@link Compose} that also runs the old instance's {@code @MigrateTo} destroy: the old state UTxO is
     * the seed (already spent there), its token burns, and the new instance holds exactly its lovelace.
     */
    public DeployResult<S> adopt(Deploy<S> d, Utxo prior) {
        if (TxRunner.capture() == null) {
            throw new JoustException("adopt runs inside a Compose, together with the old instance's migrating destroy");
        }
        Account caller = d.caller();
        byte[] callerPkh = Keys.pkh(caller);
        Utxo ref = ensureReferenceScript(caller);
        String instanceId = instanceIdOf(prior.getTxHash(), prior.getOutputIndex());
        var instance = new StateInstance<>(this, instanceId);
        Window window = d.usesCtx() ? Window.open(runtime, spec, List.of(), List.of(), null, "adopt") : null;
        Ctx ctx = window == null
                ? new Ctx(callerPkh, BigInteger.ZERO, BigInteger.ZERO, BigInteger.ZERO, BigInteger.ZERO)
                : new Ctx(callerPkh, BigInteger.ZERO, BigInteger.ZERO, window.fromMs(), window.toMs());
        S initial = d.run().apply(ctx);
        PlutusData datum = PlutusDataAdapter.convert(initial);
        Datums.checkSize(spec, datum, "adopt");
        var seedRef = new TxOutRef(new TxId(HexUtil.decodeHexString(prior.getTxHash())), BigInteger.valueOf(prior.getOutputIndex()));
        PlutusData redeemer = PlutusDataAdapter.convert(d.redeemer().make(seedRef, ctx));
        BigInteger lovelace = prior.getAmount().stream().filter(a -> a.getUnit().equals("lovelace"))
                .map(Amount::getQuantity).findFirst().orElse(BigInteger.ZERO);
        var tx = TxRunner.newTx().readFrom(ref);
        TxRunner.mint(tx, policyId, List.of(new Asset("0x" + instanceId, BigInteger.ONE)), redeemer);
        tx.payToContract(address, List.of(Amount.lovelace(lovelace), new Amount(instance.unit(), BigInteger.ONE)), datum);
        String txHash = new TxRunner(runtime).submit(tx, caller, window, d.usesCtx() ? new byte[][]{callerPkh} : new byte[0][],
                new TxRunner.ExpectedState(instance.unit(), lovelace, datum), List.of(),
                new com.bloxbean.cardano.client.plutus.spec.PlutusScript[]{script}, "adopt " + spec.name());
        return new DeployResult<>(instance, txHash, initial);
    }

    /** Result of {@link #deploy}. */
    public record DeployResult<S>(StateInstance<S> instance, String txHash, S state) {}

    /**
     * ADR-0016 D3: one head per keyed type, minted with the instance, at the state address with
     * {@code Head_T(instance, "", 0)}, funded with {@code max(minAda, ledgerMin(head))}. Adds the head tokens to
     * {@code minted} and returns each head output.
     */
    private java.util.List<TxRunner.ExpectedState> headOutputs(String instanceId, java.util.List<Asset> minted) {
        var out = new java.util.ArrayList<TxRunner.ExpectedState>();
        byte[] instance = HexUtil.decodeHexString(instanceId);
        for (KeyedType<?> k : spec.keyed()) {
            String hid = HexUtil.encodeHexString(k.keyId(instance, new byte[0]));
            minted.add(new Asset("0x" + hid, BigInteger.ONE));
            PlutusData head = k.head(instance, new byte[0], BigInteger.ZERO);
            String unit = policyId + hid;
            BigInteger lovelace = KeyedObjects.topUp(runtime, BigInteger.valueOf(spec.minAda()),
                    minUtxoFor(address, head, List.of(Amount.lovelace(BigInteger.valueOf(spec.minAda())), new Amount(unit, BigInteger.ONE))),
                    "deploy " + spec.name(), "the " + k.name() + " head");
            out.add(new TxRunner.ExpectedState(unit, lovelace, head));
        }
        return out;
    }

    /** ADR-0016 D4c: a keyed contract's {@code @Init} arguments are at most 4,096 serialised bytes. */
    private void checkInitArguments(PlutusData redeemer, boolean usesCtx) {
        var fields = ((com.bloxbean.cardano.client.plutus.spec.ConstrPlutusData) redeemer).getData().getPlutusDataList();
        int size = KeyedObjects.argumentBytes(fields.subList(1, fields.size() - (usesCtx ? 1 : 0)));
        if (size > KeyedType.MAX_ARGUMENT_BYTES) {
            throw new RequireException("deploy " + spec.name() + ": the @Init arguments take " + size + " serialised bytes; a contract"
                    + " with keyed types allows at most " + KeyedType.MAX_ARGUMENT_BYTES + " (ADR-0016 D4c)");
        }
    }

    Utxo pickSeedFor(Account caller) {
        return pickSeed(caller);
    }

    /**
     * A seed of {@code caller}: picked and claimed under the caller's lock, so no keyed operation designates it before
     * the transaction spending it is built (F63, R-E4).
     */
    private Utxo pickSeed(Account caller) {
        return Designation.pick(runtime.claimStore(), caller.baseAddress(), TxRunner.PICK_CLAIM_MS, () -> seedFrom(caller));
    }

    /** A bound on the pages of one listing read: a provider that never ends is refused, not followed forever. */
    static final int MAX_PAGES = 10_000;

    private Utxo seedFrom(Account caller) {
        try {
            // Prefer a pure-ADA UTxO; any UTxO works, but never a keyed operation's designated input (ADR-0016 D7).
            var own = TxRunner.currentOperation();
            // A wallet's prepared creation in a keyed contract: the page's designated input is the seed (ADR-0016 D11).
            if (own != null && own.given() && own.address().equals(caller.baseAddress())) return own.utxo();
            var store = runtime.claimStore();
            var cap = TxRunner.capture();
            Utxo first = null;
            // Every page until a pure-ADA seed or the listing's end (#165 Codex rounds 4, 5): the first ones may all be
            // excluded. A page the provider fails to answer is an error, not the end; a repeated page (a provider that
            // ignores the page) is the end (Pages). One rule for every claim store, over the eligible inputs in provider
            // order across pages: the seed (and the instance id and bytes) does not depend on where inputs a session
            // store (the dev host) reserves fall (#145 Codex review 5).
            var walk = new Pages(runtime, caller.baseAddress(), 50, MAX_PAGES)
                    .toEnd((page, response) -> "deploy: cannot read page " + page + " of the caller's UTxOs: " + response,
                            "deploy: the caller's listing has more than " + MAX_PAGES + " pages");
            boolean any = false;
            for (var list = walk.next(); list != null; list = walk.next()) {
                any = true;
                for (Utxo u : list) {
                    // Never one carrying a reference script (#165 Codex round 3): spending it would consume a script.
                    if (u.getReferenceScriptHash() != null || !Designation.pickable(store, u, own)) continue;
                    // Not an input the composition spends already (an earlier call's asset input; R2).
                    if (cap != null && cap.inputs.contains(Designation.ref(u))) continue;
                    if (u.getAmount().size() == 1) return u;
                    if (first == null) first = u;
                }
            }
            if (!any) throw new JoustException("deploy: the caller's address has no UTxO to use as seed"
                    + (walk.unanswered() ? " (or the provider did not answer its listing)" : ""));
            // F-W3: a creation after a call that paid assets from the caller's only UTxO finds none; in the other order
            // the seed is counted for the payment (alreadyIn). Refused with the remedy rather than reusing the input.
            if (first == null) throw new JoustException("deploy: every UTxO of the caller carries a reference script, is"
                    + " designated by a keyed operation" + (store instanceof JvmClaimStore ? "" : ", reserved by a pending"
                    + " transaction") + " or spent by the composition; put the creation before a call that pays"
                    + " assets from the same wallet, or give the wallet another UTxO");
            return first;
        } catch (JoustException e) {
            throw e;
        } catch (Exception e) {
            throw new JoustException("deploy: cannot read the caller's UTxOs", e);
        }
    }

    /**
     * The address a payout to {@code pkh} goes to. Never the fee payer's address: QuickTx treats an output there as
     * change and takes the fee out of it, which would under-pay the payout. So a payout to the caller goes to the
     * caller's enterprise address (same payment key); others go to their address-book address, else enterprise.
     */
    String payoutAddress(byte[] pkh, Account caller) {
        if (java.util.Arrays.equals(pkh, Keys.pkh(caller))) {
            // A wallet caller is paid at the address its wallet shows (ADR-0013 D1); a key-holding caller at its
            // enterprise address, so QuickTx never takes the fee out of a payout at the fee payer's address.
            return caller instanceof WalletAccount w ? w.address() : caller.enterpriseAddress();
        }
        String known = runtime.addressOf(pkh);
        if (known != null && !known.equals(caller.baseAddress())) return known;
        return AddressProvider.getEntAddress(Credential.fromKey(pkh), runtime.network()).toBech32();
    }

    /** Ledger minimum for an output of {@code lovelace} at {@code addr} with an inline datum. */
    BigInteger minUtxo(String addr, PlutusData datum, BigInteger lovelace) {
        try {
            ProtocolParams pp = runtime.backend().getEpochService().getProtocolParameters().getValue();
            var out = TransactionOutput.builder()
                    .address(addr)
                    .value(Value.builder().coin(lovelace).build())
                    .inlineDatum(datum)
                    .build();
            return new MinAdaCalculator(pp).calculateMinAda(out);
        } catch (Exception e) {
            throw new JoustException("cannot compute the minimum UTxO for a payout", e);
        }
    }

    /** Ledger minimum for an output of {@code amounts} at {@code addr}, with an inline datum if not null. */
    BigInteger minUtxoFor(String addr, PlutusData datum, List<Amount> amounts) {
        try {
            ProtocolParams pp = runtime.backend().getEpochService().getProtocolParameters().getValue();
            var multi = new java.util.ArrayList<com.bloxbean.cardano.client.transaction.spec.MultiAsset>();
            BigInteger coin = BigInteger.ZERO;
            for (Amount a : amounts) {
                if (a.getUnit().equals("lovelace")) {
                    coin = a.getQuantity();
                } else {
                    String unit = a.getUnit();
                    var ma = new com.bloxbean.cardano.client.transaction.spec.MultiAsset(unit.substring(0, 56),
                            new java.util.ArrayList<>(List.of(new Asset("0x" + unit.substring(56), a.getQuantity()))));
                    multi.add(ma);
                }
            }
            var b = TransactionOutput.builder().address(addr)
                    .value(Value.builder().coin(coin.max(BigInteger.ONE)).multiAssets(multi).build());
            if (datum != null) b.inlineDatum(datum);
            return new MinAdaCalculator(pp).calculateMinAda(b.build());
        } catch (Exception e) {
            throw new JoustException("cannot compute the minimum UTxO for an output", e);
        }
    }

    static void require(boolean ok, String message) {
        if (!ok) throw new RequireException(message);
    }
}
