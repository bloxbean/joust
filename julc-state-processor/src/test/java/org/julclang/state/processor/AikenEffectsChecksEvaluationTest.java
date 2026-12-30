package org.julclang.state.processor;

import org.julclang.core.PlutusData;
import org.julclang.ledger.Address;
import org.julclang.ledger.Credential;
import org.julclang.ledger.DatumHash;
import org.julclang.ledger.OutputDatum;
import org.julclang.ledger.PolicyId;
import org.julclang.ledger.PubKeyHash;
import org.julclang.ledger.ScriptHash;
import org.julclang.ledger.ScriptPurpose;
import org.julclang.ledger.StakingCredential;
import org.julclang.ledger.TxInInfo;
import org.julclang.ledger.TxOut;
import org.julclang.ledger.Value;
import org.julclang.testkit.ScriptContextTestBuilder;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.math.BigInteger;
import java.util.Optional;

import static org.julclang.state.processor.AikenAssetsEvaluationTest.*;

/**
 * ADR-0026 M2, review V3 on #238: each check of {@code joust/effects} pinned by one accepted and one refused context on
 * the Dex fixture, with the same verdict and traces from both backends (JuLC the oracle). The checks: a send delivered
 * (a claim for the own input, none left over, the address, the datum, no reference script, at least its value, never a
 * JOUST tag); the policy's mint equal to the declared mint; ByAction naming an input at the state address; the
 * continuing output's address and reference script. The contexts come in part from the reviewer's probes.
 */
class AikenEffectsChecksEvaluationTest {

    @BeforeAll
    static void build() throws Exception {
        AikenAssetsEvaluationTest.build();
    }

    static PlutusData claim(long index, PlutusData by) {
        return PlutusData.constr(0, i(index), by);
    }

    static PlutusData reg(PlutusData... claims) {
        return PlutusData.constr(0, PlutusData.list(claims), PlutusData.list());
    }

    static Value lp(long q) {
        return token(POLICY, LP, q);
    }

    static final Value KEPT = token(TP, TN, 50);
    static final TxOut SEND = send(USER, lp(2_000_000));
    static final PlutusData OTHER = PlutusData.constr(0, b(AikenEvaluationOrderTest.fill(32, 0x11)), i(3));

    static TxOut continuing() {
        return stateOut(pool(LP, 2_000_000), lovelace(IN + 2_000_000).merge(KEPT));
    }

    /** addLiquidity: the continuing output {@code cont}, the sends {@code outs}, the registry and the mint. */
    static PlutusData add(TxOut cont, PlutusData registry, PlutusData mintRedeemer, Value mint, TxOut... outs) {
        PlutusData before = pool(LP, 0);
        PlutusData call = PlutusData.constr(0, i(50), ctx(USER, 2_000_000, IN - minAda), assets(TP, TN, 50));
        var sb = spend(before, Value.lovelace(BigInteger.ZERO), call, USER).output(cont);
        for (TxOut o : outs) sb.output(o);
        sb.mint(mint);
        if (mintRedeemer != null) sb.redeemerEntry(new ScriptPurpose.Minting(new PolicyId(POLICY)), mintRedeemer);
        if (registry != null) sb.redeemerEntry(verifier(), registry);
        return sb.buildPlutusData();
    }

    static PlutusData add(PlutusData registry, Value mint, TxOut... outs) {
        return add(continuing(), registry, byAction(), mint, outs);
    }

    static TxOut sendWith(Address to, Value v, OutputDatum d, Optional<ScriptHash> script) {
        return new TxOut(to, lovelace(2_000_000).merge(v), d, script);
    }

    @Test
    void theBaseContext_isAccepted() {
        same(add(reg(claim(1, ref(OWN))), lp(2_000_000), SEND), true);
        // A claim for another input beside the own one, and a claim of the second of two outputs: still accepted.
        same(add(reg(claim(9, OTHER), claim(1, ref(OWN)), claim(0, OTHER)), lp(2_000_000), SEND), true);
        same(add(reg(claim(2, ref(OWN))), lp(2_000_000), send(ADMIN, lp(0)), SEND), true);
    }

    @Test
    void aSendLeftUndelivered_isRefused() {
        // A: no claim for the own input (only another input's), or no claim at all.
        refused(add(reg(claim(1, OTHER)), lp(2_000_000), SEND), "settle: sent");
        refused(add(reg(), lp(2_000_000), SEND), "settle: sent");
    }

    @Test
    void aSurplusClaimForTheOwnInput_isRefused() {
        // B: two claims for one send.
        refused(add(reg(claim(1, ref(OWN)), claim(1, ref(OWN))), lp(2_000_000), SEND), "settle: sent");
    }

    @Test
    void aSendOutputOfAnotherShape_isRefused() {
        Address user = wallet(USER);
        // D: a reference script.
        refused(add(reg(claim(1, ref(OWN))), lp(2_000_000),
                sendWith(user, lp(2_000_000), new OutputDatum.NoOutputDatum(), Optional.of(new ScriptHash(AikenEvaluationOrderTest.fill(28, 2))))),
                "settle: sent");
        // Another address (another key, or the same key with a stake credential), or a datum hash.
        refused(add(reg(claim(1, ref(OWN))), lp(2_000_000), send(ADMIN, lp(2_000_000))), "settle: sent");
        refused(add(reg(claim(1, ref(OWN))), lp(2_000_000), sendWith(new Address(new Credential.PubKeyCredential(new PubKeyHash(USER)),
                Optional.of(new StakingCredential.StakingHash(new Credential.PubKeyCredential(new PubKeyHash(USER))))), lp(2_000_000),
                new OutputDatum.NoOutputDatum(), Optional.empty())), "settle: sent");
        refused(add(reg(claim(1, ref(OWN))), lp(2_000_000), sendWith(user, lp(2_000_000),
                new OutputDatum.OutputDatumHash(new DatumHash(AikenEvaluationOrderTest.fill(32, 1))), Optional.empty())), "settle: sent");
    }

    @Test
    void aSendOutputHoldingLess_isRefused_andMore_isAccepted() {
        // N: less than the send; more is allowed.
        refused(add(reg(claim(1, ref(OWN))), lp(2_000_000), send(USER, lp(1_999_999))), "settle: sent");
        refused(add(reg(claim(1, ref(OWN))), lp(2_000_000), send(USER, Value.lovelace(BigInteger.ZERO))), "settle: sent");
        same(add(reg(claim(1, ref(OWN))), lp(2_000_000), send(USER, lp(2_000_000).merge(token(TP, TN, 3)))), true);
    }

    @Test
    void aSendOutputCarryingAJoustTag_isRefused() {
        // R: the own input's reference as the inline datum (a payout tag), bare or wrapped. Dex asks for no datum, so these fail
        // on the datum shape first (F7 on #238 r2); the tag check itself, with the datum the method asks for, is isolated by
        // AikenDslReviewEvaluationTest's payTag (bare) and payWrapped (wrapped).
        refused(add(reg(claim(1, ref(OWN))), lp(2_000_000), sendWith(wallet(USER), lp(2_000_000),
                new OutputDatum.OutputDatumInline(ref(OWN)), Optional.empty())), "settle: sent");
        refused(add(reg(claim(1, ref(OWN))), lp(2_000_000), sendWith(wallet(USER), lp(2_000_000),
                new OutputDatum.OutputDatumInline(PlutusData.constr(0, ref(OWN))), Optional.empty())), "settle: sent");
    }

    @Test
    void aMintOtherThanTheDeclaredOne_isRefused() {
        // E: one more than declared, an extra name, an extra reserved name; another policy's mint beside it is fine.
        refused(add(reg(claim(1, ref(OWN))), lp(2_000_001), SEND), null);
        refused(add(reg(claim(1, ref(OWN))), lp(2_000_000).merge(token(POLICY, new byte[]{1}, 1)), SEND), null);
        refused(add(reg(claim(1, ref(OWN))), lp(1_999_999), SEND), null);
        same(add(reg(claim(1, ref(OWN))), token(TP, TN, 7).merge(lp(2_000_000)), SEND), true);
    }

    @Test
    void theContinuingOutputElsewhere_orWithAScript_isRefused() {
        TxOut c = continuing();
        // M: another address (the same script with a stake credential; another script).
        refused(add(new TxOut(new Address(new Credential.ScriptCredential(new ScriptHash(POLICY)),
                Optional.of(new StakingCredential.StakingHash(new Credential.PubKeyCredential(new PubKeyHash(USER))))), c.value(), c.datum(),
                Optional.empty()), reg(claim(1, ref(OWN))), byAction(), lp(2_000_000), SEND), null);
        refused(add(new TxOut(new Address(new Credential.ScriptCredential(new ScriptHash(AikenEvaluationOrderTest.fill(28, 0x31))),
                Optional.empty()), c.value(), c.datum(), Optional.empty()), reg(claim(1, ref(OWN))), byAction(), lp(2_000_000), SEND), null);
        // L: a reference script.
        refused(add(new TxOut(c.address(), c.value(), c.datum(), Optional.of(new ScriptHash(AikenEvaluationOrderTest.fill(28, 2)))),
                reg(claim(1, ref(OWN))), byAction(), lp(2_000_000), SEND), null);
    }

    // ------------------------------------------------------------------ the mint purpose: ByAction

    static PlutusData mintCtx(PlutusData mintRedeemer, TxOut in) {
        PlutusData call = PlutusData.constr(0, i(1), ctx(USER, 1, 1), assets(TP, TN, 1));
        return ScriptContextTestBuilder.minting(new PolicyId(POLICY)).redeemer(mintRedeemer).input(new TxInInfo(OWN, in))
                .redeemerEntry(new ScriptPurpose.Spending(OWN), call).mint(lp(10)).buildPlutusData();
    }

    @Test
    void byAction_namingTheStateInput_isAccepted_andAnInputElsewhere_isRefused() {
        PlutusData datum = pool(LP, 0);
        same(mintCtx(byAction(), stateOut(datum, lovelace(IN))), true);
        // F: the named input at a wallet, at the script with a stake credential, or at another script, with the token.
        refused(mintCtx(byAction(), new TxOut(wallet(USER), lovelace(IN).merge(token(POLICY, ID, 1)), new OutputDatum.NoOutputDatum(),
                Optional.empty())), null);
        refused(mintCtx(byAction(), new TxOut(new Address(new Credential.ScriptCredential(new ScriptHash(POLICY)),
                Optional.of(new StakingCredential.StakingHash(new Credential.PubKeyCredential(new PubKeyHash(USER))))),
                lovelace(IN).merge(token(POLICY, ID, 1)), new OutputDatum.OutputDatumInline(datum), Optional.empty())), null);
        refused(mintCtx(byAction(), new TxOut(new Address(new Credential.ScriptCredential(new ScriptHash(AikenEvaluationOrderTest.fill(28, 0x31))),
                Optional.empty()), lovelace(IN).merge(token(POLICY, ID, 1)), new OutputDatum.OutputDatumInline(datum), Optional.empty())), null);
        // Without the instance token, or naming another input.
        refused(mintCtx(byAction(), new TxOut(script(), lovelace(IN), new OutputDatum.OutputDatumInline(datum), Optional.empty())), null);
        refused(mintCtx(PlutusData.constr(2, OTHER), stateOut(datum, lovelace(IN))), null);
    }
}
