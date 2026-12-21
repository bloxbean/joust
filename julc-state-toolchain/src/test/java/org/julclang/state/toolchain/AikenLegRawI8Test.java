package org.julclang.state.toolchain;

import org.julclang.core.PlutusData;
import org.julclang.ledger.Address;
import org.julclang.ledger.Credential;
import org.julclang.ledger.OutputDatum;
import org.julclang.ledger.PolicyId;
import org.julclang.ledger.ScriptHash;
import org.julclang.ledger.ScriptPurpose;
import org.julclang.ledger.TokenName;
import org.julclang.ledger.TxId;
import org.julclang.ledger.TxInInfo;
import org.julclang.ledger.TxOut;
import org.julclang.ledger.TxOutRef;
import org.julclang.ledger.Value;
import org.julclang.state.testkit.RawContexts;
import org.julclang.state.testkit.StateHarness;
import org.julclang.testkit.ScriptContextTestBuilder;
import org.junit.jupiter.api.Test;

import java.math.BigInteger;
import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;

/**
 * #245 r3 C108: the leg's raw I8 gate on actual {@link RawContexts} edits: an edit of the own input's datum (D12 class 2)
 * or of a reference input's (class 1/2) is a crossed case only with the applicable entry failure (untraced; a read's one
 * {@code #read:} key) and a later JuLC refusal. Unrelated prefixes and an edit at no refuse-more position never classify.
 * #245 r3 C109: nested coverage only for the governor's (or registry's) list naming the evaluated call, and an insertion
 * strictly after the matched element.
 */
class AikenLegRawI8Test {
    static final byte[] OWN = StateHarness.fill(28, 0xD0), READ = StateHarness.fill(28, 0xBB), OTHER_POLICY = StateHarness.fill(28, 0x33);

    static PlutusData context() {
        var ownRef = new TxOutRef(new TxId(new byte[32]), BigInteger.ZERO);
        var readRef = new TxOutRef(new TxId(StateHarness.fill(32, 0x01)), BigInteger.ONE);
        PlutusData state = PlutusData.constr(0, PlutusData.integer(7));
        var own = new TxOut(new Address(new Credential.ScriptCredential(new ScriptHash(OWN)), Optional.empty()),
                Value.lovelace(BigInteger.valueOf(2_000_000)), new OutputDatum.OutputDatumInline(state), Optional.empty());
        var read = new TxOut(new Address(new Credential.ScriptCredential(new ScriptHash(READ)), Optional.empty()),
                Value.lovelace(BigInteger.valueOf(2_000_000)), new OutputDatum.OutputDatumInline(state), Optional.empty());
        return ScriptContextTestBuilder.spending(ownRef, state).redeemer(PlutusData.constr(0)).input(new TxInInfo(ownRef, own))
                .referenceInput(new TxInInfo(readRef, read)).output(own).buildPlutusData();
    }

    static RawContexts.Variant variant(String list, String nameEnd) {
        return RawContexts.variants(context()).stream().filter(v -> v.list().equals(list) && v.name().endsWith(nameEnd)).findFirst()
                .orElseThrow(() -> new AssertionError("no " + list + " edit ending " + nameEnd));
    }

    static final byte[] GOV = StateHarness.fill(28, 0x6A), REG = StateHarness.fill(28, 0x7E), ID = StateHarness.fill(32, 0x11);

    static PlutusData approval(byte[] policy, byte[] target, int action) {
        return PlutusData.constr(0, PlutusData.bytes(policy), PlutusData.bytes(target), PlutusData.integer(action));
    }

    /** A spend of the own input (holding the instance token ID) under redeemer constructor 2, with extra redeemer entries. */
    static PlutusData spend(java.util.function.UnaryOperator<ScriptContextTestBuilder> extra) {
        var ownRef = new TxOutRef(new TxId(new byte[32]), BigInteger.ZERO);
        PlutusData state = PlutusData.constr(0, PlutusData.integer(7));
        Value v = Value.lovelace(BigInteger.valueOf(2_000_000)).merge(Value.singleton(new PolicyId(OWN), new TokenName(ID), BigInteger.ONE));
        var own = new TxOut(new Address(new Credential.ScriptCredential(new ScriptHash(OWN)), Optional.empty()), v,
                new OutputDatum.OutputDatumInline(state), Optional.empty());
        return extra.apply(ScriptContextTestBuilder.spending(ownRef, state).redeemer(PlutusData.constr(2)).input(new TxInInfo(ownRef, own))
                .output(own)).buildPlutusData();
    }

    static List<AikenLeg.Nested> nested(PlutusData ctx) {
        return RawContexts.variants(ctx).stream().map(v -> AikenLeg.nestedCategory(v, ctx)).filter(java.util.Objects::nonNull).toList();
    }

    @Test
    void approvals_ofTheWithdrawnGovernor_namingThisCall_countAfterTheMatchOnly() {
        var gov = new Credential.ScriptCredential(new ScriptHash(GOV));
        PlutusData approvals = PlutusData.constr(0, PlutusData.list(approval(OTHER_POLICY, ID, 2), approval(OWN, ID, 2)));
        PlutusData ctx = spend(b -> b.withdrawal(gov, BigInteger.ZERO).redeemerEntry(new ScriptPurpose.Rewarding(gov), approvals));
        var ns = nested(ctx);
        assertFalse(ns.isEmpty());
        assertTrue(ns.stream().allMatch(n -> n.category().equals("approvals")));
        // The match is element 1: malformed insertions at 2 (two kinds) only are after it; at 0 and 1 they land before it.
        assertEquals(2, ns.stream().filter(AikenLeg.Nested::afterMatch).count());
    }

    @Test
    void aLookAlikeMintingRedeemer_isNoApprovals() {
        // Codex's case: Constr 0 [[Constr 0 [B, B, I]]] under a Minting purpose, no governor withdrawn from.
        PlutusData lookAlike = PlutusData.constr(0, PlutusData.list(approval(OWN, ID, 2), approval(OWN, ID, 2)));
        PlutusData ctx = spend(b -> b.redeemerEntry(new ScriptPurpose.Minting(new PolicyId(GOV)), lookAlike));
        assertEquals(List.of(), nested(ctx));
        // A Rewarding redeemer of a script the transaction does not withdraw from: none either.
        var gov = new Credential.ScriptCredential(new ScriptHash(GOV));
        PlutusData ctx2 = spend(b -> b.redeemerEntry(new ScriptPurpose.Rewarding(gov), lookAlike));
        assertEquals(List.of(), nested(ctx2));
        // Withdrawn from, but no element names this call (another action): none.
        PlutusData other = PlutusData.constr(0, PlutusData.list(approval(OWN, ID, 3)));
        PlutusData ctx3 = spend(b -> b.withdrawal(gov, BigInteger.ZERO).redeemerEntry(new ScriptPurpose.Rewarding(gov), other));
        assertEquals(List.of(), nested(ctx3));
    }

    @Test
    void claims_anInsertionBeforeALaterMatch_isNotAfterTheMatch() {
        var reg = new Credential.ScriptCredential(new ScriptHash(REG));
        PlutusData ownRef = PlutusData.constr(0, PlutusData.bytes(new byte[32]), PlutusData.integer(0));
        PlutusData otherRef = PlutusData.constr(0, PlutusData.bytes(StateHarness.fill(32, 0x02)), PlutusData.integer(0));
        PlutusData claims = PlutusData.constr(0, PlutusData.list(PlutusData.constr(0, PlutusData.integer(0), otherRef),
                PlutusData.constr(0, PlutusData.integer(1), ownRef)), PlutusData.list());
        PlutusData ctx = spend(b -> b.withdrawal(reg, BigInteger.ZERO).redeemerEntry(new ScriptPurpose.Rewarding(reg), claims));
        var ns = nested(ctx);
        assertTrue(ns.stream().allMatch(n -> n.category().equals("claims")));
        assertFalse(ns.isEmpty());
        // Claims list [0]: the match is element 1, so only the insertions at 2 are after it (the one at 1, between the
        // non-matching element and the match, is not). The empty deposits list [1] has no match: no coverage from it.
        assertEquals(2, ns.stream().filter(AikenLeg.Nested::afterMatch).count());
    }

    @Test
    void ownStateDatumEdit_classifiesOnlyAnUntracedEntryFailure() {
        var v = variant("inputs", "datum field replaced by its fields under constructor 1");
        assertEquals("D12 class 2: the own state's typed decode", AikenLeg.refuseMoreClass(v, context()));
        assertNotNull(AikenLeg.i8Exception(v, context(), List.of(), List.of("Stamp: continues")));
        // Codex's case: the singleton Aiken trace #params:mint0.0 is another check, unrelated to the spending datum.
        assertNull(AikenLeg.i8Exception(v, context(), List.of("#params:mint0.0"), List.of("Stamp: continues")));
        assertNull(AikenLeg.i8Exception(v, context(), List.of("#read:spend0.1"), List.of("Stamp: continues")));
        assertNull(AikenLeg.i8Exception(v, context(), List.of(), List.of()), "JuLC names no later refusal");
    }

    @Test
    void readStateDatumEdit_classifiesUntracedOrItsOneReadKey() {
        var v = variant("reference inputs", "datum field replaced by its fields under constructor 1");
        assertEquals("D12 class 1/2: a read state decoded at entry", AikenLeg.refuseMoreClass(v, context()));
        assertNotNull(AikenLeg.i8Exception(v, context(), List.of("#read:spend0.1"), List.of("Buy: fresh")));
        assertNotNull(AikenLeg.i8Exception(v, context(), List.of(), List.of("Buy: fresh")));
        assertNull(AikenLeg.i8Exception(v, context(), List.of("#params:mint0.0"), List.of("Buy: fresh")));
        assertNull(AikenLeg.i8Exception(v, context(), List.of("#read:spend0.1", "Buy: fresh"), List.of("Buy: fresh")));
    }

    @Test
    void anEditAtNoRefuseMorePosition_neverClassifies() {
        var v = variant("outputs", "datum tag 3");
        assertNull(AikenLeg.refuseMoreClass(v, context()));
        assertNull(AikenLeg.i8Exception(v, context(), List.of(), List.of("Stamp: continues")));
    }
}
