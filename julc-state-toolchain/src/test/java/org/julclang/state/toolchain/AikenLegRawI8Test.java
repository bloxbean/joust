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
import org.julclang.state.testkit.RawArm;
import org.julclang.state.testkit.RawContexts;
import org.julclang.state.testkit.RawI8;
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
 * #245 r4 C118-C120: both decided on the evaluated arm ({@link RawArm}): its read inputs, its governors, its output registry
 * and the lists it reads (outgoing claims by the claim's by, incoming deposits by the continuing output's index).
 */
class AikenLegRawI8Test {
    /** An inventory holding every trace these cases name: the position and sequence rules alone decide (#245 r5 C123). */
    static final RawI8.Inventory ALL = new RawI8.Inventory(java.util.Set.of("Stamp: continues", "Buy: fresh", "#params:mint0.0", "#arg:spend0.0",
            "#read:spend0.1", "#read:spend0.2", "#read:mint99.9", "Go: x"));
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

    static final PlutusData READ_REF = PlutusData.constr(0, PlutusData.bytes(StateHarness.fill(32, 0x01)), PlutusData.integer(1));
    static final PlutusData GOV_CRED = PlutusData.constr(1, PlutusData.bytes(GOV)), REG_CRED = PlutusData.constr(1, PlutusData.bytes(REG));

    /** The arm of {@link #context()}: a spend under constructor 0 reading the reference input as read 1. */
    static RawArm reader() {
        return new RawArm("spend0", List.of(READ_REF), List.of(), null, false, false, false, null, -1);
    }

    /** An arm of {@link #spend}: constructor 2, governed by GOV, its registry REG (sends, makes deposits, or receives). */
    static RawArm arm(boolean sends, boolean depositsOut, boolean receives) {
        return new RawArm("spend2", List.of(), List.of(GOV_CRED), REG_CRED, sends, depositsOut, receives,
                PlutusData.constr(0, PlutusData.bytes(new byte[32]), PlutusData.integer(0)), 0);
    }

    static List<AikenLeg.Nested> nested(PlutusData ctx) {
        return nested(ctx, arm(true, true, false));
    }

    static List<AikenLeg.Nested> nested(PlutusData ctx, RawArm arm) {
        return RawContexts.variants(ctx).stream().map(v -> AikenLeg.nestedCategory(v, ctx, arm)).filter(java.util.Objects::nonNull).toList();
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
        // An arm another script governs reads no such list.
        assertEquals(List.of(), nested(ctx, new RawArm("spend2", List.of(), List.of(PlutusData.constr(1, PlutusData.bytes(REG))), null,
                false, false, false, null, 0)));
    }

    @Test
    void aDecoyWithdrawal_carryingTheSameRedeemers_changesNoCount() {
        // #245 r4 C119 (Codex's case): a second withdrawn script with identical matching redeemers; the counts stay.
        var gov = new Credential.ScriptCredential(new ScriptHash(GOV));
        var reg = new Credential.ScriptCredential(new ScriptHash(REG));
        var decoy = new Credential.ScriptCredential(new ScriptHash(StateHarness.fill(28, 0x5D)));
        PlutusData approvals = PlutusData.constr(0, PlutusData.list(approval(OTHER_POLICY, ID, 2), approval(OWN, ID, 2)));
        PlutusData ownRef = PlutusData.constr(0, PlutusData.bytes(new byte[32]), PlutusData.integer(0));
        PlutusData claims = PlutusData.constr(0, PlutusData.list(PlutusData.constr(0, PlutusData.integer(1), ownRef)), PlutusData.list());
        PlutusData one = spend(b -> b.withdrawal(gov, BigInteger.ZERO).redeemerEntry(new ScriptPurpose.Rewarding(gov), approvals)
                .withdrawal(reg, BigInteger.ZERO).redeemerEntry(new ScriptPurpose.Rewarding(reg), claims));
        PlutusData two = spend(b -> b.withdrawal(gov, BigInteger.ZERO).redeemerEntry(new ScriptPurpose.Rewarding(gov), approvals)
                .withdrawal(reg, BigInteger.ZERO).redeemerEntry(new ScriptPurpose.Rewarding(reg), claims)
                .withdrawal(decoy, BigInteger.ZERO).redeemerEntry(new ScriptPurpose.Rewarding(decoy), approvals));
        PlutusData twoClaims = spend(b -> b.withdrawal(gov, BigInteger.ZERO).redeemerEntry(new ScriptPurpose.Rewarding(gov), approvals)
                .withdrawal(reg, BigInteger.ZERO).redeemerEntry(new ScriptPurpose.Rewarding(reg), claims)
                .withdrawal(decoy, BigInteger.ZERO).redeemerEntry(new ScriptPurpose.Rewarding(decoy), claims));
        var base = counts(nested(one));
        assertTrue(base.get("approvals")[0] > 0 && base.get("approvals")[1] > 0, "the legitimate approvals count");
        assertTrue(base.get("sends")[0] > 0, "the legitimate claims count");
        assertEquals(show(base), show(counts(nested(two))));
        assertEquals(show(base), show(counts(nested(twoClaims))));
    }

    static java.util.Map<String, int[]> counts(List<AikenLeg.Nested> ns) {
        var m = new java.util.TreeMap<String, int[]>();
        for (var n : ns) {
            int[] c = m.computeIfAbsent(n.category(), k -> new int[2]);
            c[0]++;
            if (n.afterMatch()) c[1]++;
        }
        return m;
    }

    static String show(java.util.Map<String, int[]> m) {
        var sb = new StringBuilder();
        m.forEach((k, v) -> sb.append(k).append('=').append(v[0]).append('/').append(v[1]).append(' '));
        return sb.toString();
    }

    @Test
    void anIncomingDeposit_matchesByTheContinuingOutput_notByItsDepositor() {
        // #245 r4 C120 (Codex's Tips.credit case): a receiving arm reads the deposit into its continuing output (field 0),
        // made by another input (field 1). The outgoing rule (by == own input) attributed none of its edits.
        var reg = new Credential.ScriptCredential(new ScriptHash(REG));
        PlutusData depositor = PlutusData.constr(0, PlutusData.bytes(StateHarness.fill(32, 0x02)), PlutusData.integer(0));
        PlutusData deposit = PlutusData.constr(0, PlutusData.integer(0), depositor, PlutusData.map(), PlutusData.bytes(new byte[0]));
        PlutusData elsewhere = PlutusData.constr(0, PlutusData.integer(3), depositor, PlutusData.map(), PlutusData.bytes(new byte[0]));
        PlutusData claims = PlutusData.constr(0, PlutusData.list(), PlutusData.list(elsewhere, deposit));
        PlutusData ctx = spend(b -> b.withdrawal(reg, BigInteger.ZERO).redeemerEntry(new ScriptPurpose.Rewarding(reg), claims));
        var in = nested(ctx, arm(false, false, true));
        assertFalse(in.isEmpty());
        assertTrue(in.stream().allMatch(n -> n.category().equals("deposits in")));
        assertEquals(2, in.stream().filter(AikenLeg.Nested::afterMatch).count(), "the match is element 1: insertions at 2 only");
        // The outgoing rule on the same list: no deposit by the own input, none attributed.
        assertEquals(List.of(), nested(ctx, arm(false, true, false)));
        // A receiving arm whose continuing output is another index: none.
        assertEquals(List.of(), nested(ctx, new RawArm("spend2", List.of(), List.of(), REG_CRED, false, false, true, null, 5)));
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
        assertTrue(ns.stream().allMatch(n -> n.category().equals("sends")));
        assertFalse(ns.isEmpty());
        // Claims list [0]: the match is element 1, so only the insertions at 2 are after it (the one at 1, between the
        // non-matching element and the match, is not). The empty deposits list [1] has no match: no coverage from it.
        assertEquals(2, ns.stream().filter(AikenLeg.Nested::afterMatch).count());
    }

    @Test
    void ownStateDatumEdit_classifiesOnlyAnUntracedEntryFailure() {
        var v = variant("inputs", "datum field replaced by its fields under constructor 1");
        assertEquals("D12 class 2: the own state's typed decode", String.valueOf(AikenLeg.refuseMoreClass(v, context(), reader())));
        assertNotNull(AikenLeg.i8Exception(v, context(), reader(), ALL, List.of(), List.of("Stamp: continues")));
        // Codex's case: the singleton Aiken trace #params:mint0.0 is another check, unrelated to the spending datum.
        assertNull(AikenLeg.i8Exception(v, context(), reader(), ALL, List.of("#params:mint0.0"), List.of("Stamp: continues")));
        assertNull(AikenLeg.i8Exception(v, context(), reader(), ALL, List.of("#read:spend0.1"), List.of("Stamp: continues")));
        assertNull(AikenLeg.i8Exception(v, context(), reader(), ALL, List.of(), List.of()), "JuLC names no later refusal");
        // #245 r4 C118: JuLC's later refusal must be this arm's: another arm's key is not.
        assertNull(AikenLeg.i8Exception(v, context(), reader(), ALL, List.of(), List.of("#params:mint0.0")));
        assertNotNull(AikenLeg.i8Exception(v, context(), reader(), ALL, List.of(), List.of("#arg:spend0.0")));
        assertNull(AikenLeg.refuseMoreClass(v, context(), RawArm.NONE), "no arm, no position");
    }

    @Test
    void readStateDatumEdit_classifiesUntracedOrItsOneReadKey() {
        var v = variant("reference inputs", "datum field replaced by its fields under constructor 1");
        assertEquals("D12 class 1/2: a read state decoded at entry", String.valueOf(AikenLeg.refuseMoreClass(v, context(), reader())));
        assertNotNull(AikenLeg.i8Exception(v, context(), reader(), ALL, List.of("#read:spend0.1"), List.of("Buy: fresh")));
        assertNotNull(AikenLeg.i8Exception(v, context(), reader(), ALL, List.of(), List.of("Buy: fresh")));
        assertNull(AikenLeg.i8Exception(v, context(), reader(), ALL, List.of("#params:mint0.0"), List.of("Buy: fresh")));
        assertNull(AikenLeg.i8Exception(v, context(), reader(), ALL, List.of("#read:spend0.1", "Buy: fresh"), List.of("Buy: fresh")));
        // #245 r4 C118, Codex's table rows 1 and 2: a read key of another arm (mint99, read 9), and JuLC refusing by another
        // arm's key, are no exception.
        assertNull(AikenLeg.i8Exception(v, context(), reader(), ALL, List.of("#read:mint99.9"), List.of("Buy: fresh")));
        assertNull(AikenLeg.i8Exception(v, context(), reader(), ALL, List.of(), List.of("#params:mint0.0")));
        // The arm's read 2 key is not read 1's entry; JuLC's later read (2) of this arm is a later check.
        assertNull(AikenLeg.i8Exception(v, context(), reader(), ALL, List.of("#read:spend0.2"), List.of("Buy: fresh")));
        assertNull(AikenLeg.i8Exception(v, context(), reader(), ALL, List.of(), List.of("#read:spend0.1")));
    }

    @Test
    void aReferenceInputNoReadResolvesTo_isNoPosition() {
        // #245 r4 C118: the reference input is not the one any read of the arm resolves to (an arm reading another out-ref,
        // or none): no refuse-more class and no I8 exception, whatever the traces.
        var v = variant("reference inputs", "datum field replaced by its fields under constructor 1");
        var other = new RawArm("spend0", List.of(PlutusData.constr(0, PlutusData.bytes(StateHarness.fill(32, 0x09)), PlutusData.integer(0))),
                List.of(), null, false, false, false, null, -1);
        assertNull(AikenLeg.refuseMoreClass(v, context(), other));
        assertNull(AikenLeg.refuseMoreClass(v, context(), new RawArm("spend0", List.of(), List.of(), null, false, false, false, null, -1)));
        assertNull(AikenLeg.i8Exception(v, context(), other, ALL, List.of(), List.of("Buy: fresh")));
    }

    @Test
    void aDepositShapedRedeemer_ofAnUnrelatedRewardingPurpose_isNoClass3() {
        // #245 r4 C118, Codex's table row 3: OutputClaims-shaped, a deposit at output 15 with a malformed by, under a
        // Rewarding purpose the transaction does not withdraw from (and that is not the arm's registry): no class 3.
        var unrelated = new Credential.ScriptCredential(new ScriptHash(StateHarness.fill(28, 0x44)));
        PlutusData ownRef = PlutusData.constr(0, PlutusData.bytes(new byte[32]), PlutusData.integer(0));
        PlutusData claims = PlutusData.constr(0, PlutusData.list(), PlutusData.list(PlutusData.constr(0, PlutusData.integer(15), ownRef,
                PlutusData.map(), PlutusData.bytes(new byte[0]))));
        PlutusData ctx = spend(b -> b.redeemerEntry(new ScriptPurpose.Rewarding(unrelated), claims));
        var bys = RawContexts.variants(ctx).stream().filter(x -> x.name().matches("^redeemer \\d+ list \\[1\\]: element 0 field 1 replaced by .*$")).toList();
        assertFalse(bys.isEmpty());
        for (var v : bys) {
            assertNull(AikenLeg.refuseMoreClass(v, ctx, arm(false, true, false)));
            assertNull(AikenLeg.i8Exception(v, ctx, arm(false, true, false), ALL, List.of(), List.of("#params:mint0.0")));
        }
        // Withdrawn from, but not the arm's registry: none either. The arm's registry, withdrawn from: class 3.
        PlutusData ctx2 = spend(b -> b.withdrawal(unrelated, BigInteger.ZERO).redeemerEntry(new ScriptPurpose.Rewarding(unrelated), claims));
        for (var v : RawContexts.variants(ctx2)) if (v.list().equals("redeemer values")) assertNull(AikenLeg.refuseMoreClass(v, ctx2, arm(false, true, false)), v.name());
        // #245 r5 C125: the arm's registry, withdrawn from, holding only a claim of output 15 (not the continuing output, 0):
        // its by is never decoded (deposits_into's keep_at passes over it), so no class 3, whether the arm receives, makes
        // deposits or reads none.
        var reg = new Credential.ScriptCredential(new ScriptHash(REG));
        PlutusData ctx3 = spend(b -> b.withdrawal(reg, BigInteger.ZERO).redeemerEntry(new ScriptPurpose.Rewarding(reg), claims));
        for (RawArm a : List.of(arm(false, true, false), arm(false, false, true), arm(false, false, false))) {
            assertTrue(RawContexts.variants(ctx3).stream().filter(v -> v.list().equals("redeemer values"))
                    .allMatch(v -> AikenLeg.refuseMoreClass(v, ctx3, a) == null), a.toString());
        }
    }

    @Test
    void class3_onlyTheClaimIntoTheContinuingOutput_onAReceivingArm() {
        // #245 r5 C125, Codex's two-claim control: a claim of output 15 ahead of the received claim of output 0 (the arm's
        // continuing output) in the arm's registry. Only the received claim's by is decoded (effects.deposits_into): its
        // edits are class 3; the other claim's are not, nor is either on an arm that only makes deposits (by compared as data).
        PlutusData ownRef = PlutusData.constr(0, PlutusData.bytes(new byte[32]), PlutusData.integer(0));
        PlutusData depositor = PlutusData.constr(0, PlutusData.bytes(StateHarness.fill(32, 0x05)), PlutusData.integer(1));
        PlutusData claims = PlutusData.constr(0, PlutusData.list(), PlutusData.list(
                PlutusData.constr(0, PlutusData.integer(15), ownRef, PlutusData.map(), PlutusData.bytes(new byte[0])),
                PlutusData.constr(0, PlutusData.integer(0), depositor, PlutusData.map(), PlutusData.bytes(new byte[0]))));
        var reg = new Credential.ScriptCredential(new ScriptHash(REG));
        PlutusData ctx = spend(b -> b.withdrawal(reg, BigInteger.ZERO).redeemerEntry(new ScriptPurpose.Rewarding(reg), claims));
        var bys = RawContexts.variants(ctx).stream().filter(v -> v.name().matches("^redeemer \\d+ list \\[1\\]: element \\d field 1 replaced by .*$")).toList();
        assertFalse(bys.isEmpty());
        for (var v : bys) {
            var c = AikenLeg.refuseMoreClass(v, ctx, arm(false, false, true));
            if (v.name().contains("element 1 field 1")) assertEquals("3", c == null ? null : c.klass(), v.name());
            else assertNull(c, v.name());
            assertNull(AikenLeg.refuseMoreClass(v, ctx, arm(false, true, false)), "an arm that only makes deposits: " + v.name());
        }
        assertTrue(bys.stream().anyMatch(v -> v.name().contains("element 1 field 1")));
        assertTrue(bys.stream().anyMatch(v -> v.name().contains("element 0 field 1")));
    }

    /** An owned call's context: the object spent, the instance at a reference input, a destination instance and an intent spent too. */
    static PlutusData objectCall(byte[] intoName) {
        return objectCall(intoName, null);
    }

    /**
     * An owned call: the object spent (its Holding names instance ID), the instance DEST at input 1, an intent at input 2,
     * the instance's state at the last reference input; {@code decoy}, when not null, a reference input before it (#253 r5
     * C196).
     */
    static PlutusData objectCall(byte[] intoName, TxOut decoy) {
        var objRef = new TxOutRef(new TxId(new byte[32]), BigInteger.ZERO);
        PlutusData state = PlutusData.constr(0, PlutusData.integer(7));
        PlutusData holding = PlutusData.constr(0, PlutusData.bytes(ID), PlutusData.integer(7));
        java.util.function.BiFunction<byte[], Integer, TxOut> at = (name, n) -> new TxOut(new Address(new Credential.ScriptCredential(new ScriptHash(OWN)),
                Optional.empty()), Value.lovelace(BigInteger.valueOf(2_000_000)).merge(Value.singleton(new PolicyId(OWN), new TokenName(name), BigInteger.ONE)),
                new OutputDatum.OutputDatumInline(state), Optional.empty());
        byte[] object = new byte[29], intent = new byte[29];
        object[0] = 0x4F;
        intent[0] = 0x49;
        TxOut spent = new TxOut(at.apply(object, 0).address(), at.apply(object, 0).value(), new OutputDatum.OutputDatumInline(holding), Optional.empty());
        var b = ScriptContextTestBuilder.spending(objRef, holding).redeemer(PlutusData.constr(1, PlutusData.bytes(intoName)))
                .input(new TxInInfo(objRef, spent))
                .input(new TxInInfo(new TxOutRef(new TxId(StateHarness.fill(32, 0x02)), BigInteger.ZERO), at.apply(DEST, 0)))
                .input(new TxInInfo(new TxOutRef(new TxId(StateHarness.fill(32, 0x03)), BigInteger.ZERO), at.apply(intent, 0)));
        if (decoy != null) b = b.referenceInput(new TxInInfo(new TxOutRef(new TxId(StateHarness.fill(32, 0x08)), BigInteger.ZERO), decoy));
        return b.referenceInput(new TxInInfo(new TxOutRef(new TxId(StateHarness.fill(32, 0x04)), BigInteger.ZERO), at.apply(ID, 0)))
                .output(spent).buildPlutusData();
    }

    /**
     * #253 r5 C192/C196: the arm of {@code ctx} as the leg resolves it ({@link RawArm#of}), from a description with an owned
     * call at spend 1 (policies {@code shared}, {@code into}), an owned creation at mint 2 reading the instance its
     * redeemer's field 1 names ({@code creation}; {@code instanceField} false: a creation naming none) and the batch at
     * spend 3 ({@code batch}).
     */
    static RawArm described(PlutusData ctx, boolean shared, boolean into, boolean creation, boolean batch, boolean instanceField) {
        String d = "{\"x-joust\": {\"stakeSelf\": false, \"views\": [], \"creations\": ["
                + (creation ? "{\"name\": \"open\", \"kind\": \"ownedInit\", \"redeemer\": {\"purpose\": \"mint\", \"index\": 2}, "
                        + "\"recipe\": {\"shared\": true, \"redeemerFields\": " + (instanceField ? "[\"seed\", \"instance\", \"ctx\"]" : "[\"seed\", \"ctx\"]") + "}}" : "")
                + "], \"actions\": [{\"name\": \"use\", \"redeemer\": {\"purpose\": \"spend\", \"index\": 1}, \"policies\": {\"shared\": " + shared
                + ", \"into\": " + into + "}}]" + (batch ? ", \"intents\": {\"batch\": {\"index\": 3}}" : "") + "}}";
        try {
            return RawArm.of(new com.fasterxml.jackson.databind.ObjectMapper().readTree(d), null, ctx, null);
        } catch (java.io.IOException e) {
            throw new java.io.UncheckedIOException(e);
        }
    }

    static final byte[] DEST = StateHarness.fill(32, 0x22);

    static RawArm m3(boolean shared, boolean into) {
        return new RawArm("spend1", List.of(), List.of(), null, false, false, false, null, -1, shared, into);
    }

    /** The owned call's arm as RawArm.of resolves it on {@code ctx} (its shared state's reference input included). */
    static RawArm m3(PlutusData ctx, boolean shared, boolean into) {
        return described(ctx, shared, into, false, false, true);
    }

    static RawContexts.Variant edit(PlutusData ctx, String name) {
        return RawContexts.variants(ctx).stream().filter(v -> v.name().equals(name)).findFirst().orElseThrow(() -> new AssertionError(name));
    }

    @Test
    void m3Positions_theSharedStateAndAMovesDestination_onlyOnTheirArms() {
        // #245 r4 (M3, D12 class 2): an owned call's shared state (the instance at the reference input, policies.shared), and
        // a move's destination (the input holding the instance the redeemer's field 0 names, policies.into). Exactly those.
        PlutusData ctx = objectCall(DEST);
        String shared = "reference inputs 0: resolved datum field replaced by its fields under constructor 1";
        String dest = "inputs 1: resolved datum field replaced by its fields under constructor 1";
        String intent = "inputs 2: resolved datum field replaced by its fields under constructor 1";
        assertEquals("2", AikenLeg.refuseMoreClass(edit(ctx, shared), ctx, m3(ctx, true, false)).klass());
        assertNull(AikenLeg.refuseMoreClass(edit(ctx, shared), ctx, m3(ctx, false, true)), "no shared policy");
        assertEquals("2", AikenLeg.refuseMoreClass(edit(ctx, dest), ctx, m3(ctx, false, true)).klass());
        assertNull(AikenLeg.refuseMoreClass(edit(ctx, dest), ctx, m3(ctx, true, false)), "no move");
        PlutusData other = objectCall(StateHarness.fill(32, 0x33));
        assertNull(AikenLeg.refuseMoreClass(edit(other, dest), other, m3(other, false, true)), "an instance the move does not name");
        // An intent's datum: only on the batch arm (below), never on an owned call.
        assertNull(AikenLeg.refuseMoreClass(edit(ctx, intent), ctx, m3(ctx, true, true)));
        assertNull(AikenLeg.i8Exception(edit(ctx, intent), ctx, m3(ctx, true, true), ALL, List.of(), List.of("Go: x")));
        // A creation's instance state is a mint's: a spend's reference instance without policies.shared is not classified.
        assertNull(AikenLeg.refuseMoreClass(edit(ctx, shared), ctx, described(ctx, false, false, false, true, true)));
        // #253 r5 C196 (Codex's Bank SPEND #3 case): the shared state is the reference input sharedState selects for the
        // instance the held object names: another instance's state at the same script before it, a copy holding 2, or a
        // second match after it is never the position; the selected input stays one.
        java.util.function.BiFunction<byte[], BigInteger, TxOut> own = (name, q) -> new TxOut(new Address(new Credential.ScriptCredential(new ScriptHash(OWN)),
                Optional.empty()), Value.lovelace(BigInteger.valueOf(2_000_000)).merge(Value.singleton(new PolicyId(OWN), new TokenName(name), q)),
                new OutputDatum.OutputDatumInline(PlutusData.constr(0, PlutusData.integer(7))), Optional.empty());
        String ref0 = "reference inputs 0: resolved datum field replaced by its fields under constructor 1";
        String ref1 = "reference inputs 1: resolved datum field replaced by its fields under constructor 1";
        PlutusData decoyFirst = objectCall(DEST, own.apply(StateHarness.fill(32, 0x99), BigInteger.ONE));
        assertNull(AikenLeg.refuseMoreClass(edit(decoyFirst, ref0), decoyFirst, m3(decoyFirst, true, false)), "another instance at the same script");
        assertEquals("2", AikenLeg.refuseMoreClass(edit(decoyFirst, ref1), decoyFirst, m3(decoyFirst, true, false)).klass());
        PlutusData twiceFirst = objectCall(DEST, own.apply(ID, BigInteger.TWO));
        assertNull(AikenLeg.refuseMoreClass(edit(twiceFirst, ref0), twiceFirst, m3(twiceFirst, true, false)), "the instance with quantity 2");
        assertEquals("2", AikenLeg.refuseMoreClass(edit(twiceFirst, ref1), twiceFirst, m3(twiceFirst, true, false)).klass());
        PlutusData duplicate = objectCall(DEST, own.apply(ID, BigInteger.ONE));
        assertEquals("2", AikenLeg.refuseMoreClass(edit(duplicate, ref0), duplicate, m3(duplicate, true, false)).klass(), "a duplicate: the first");
        assertNull(AikenLeg.refuseMoreClass(edit(duplicate, ref1), duplicate, m3(duplicate, true, false)), "a duplicate: never the second");
    }

    static RawArm m3arm(boolean creation, boolean batch, boolean shared) {
        // A creation's redeemer names its instance at field 1 (recipe.redeemerFields [seed, instance, ctx]).
        return new RawArm(creation ? "mint2" : "spend3", List.of(), List.of(), null, false, false, false, null, -1, shared, false, creation, batch,
                creation ? 1 : -1);
    }

    /** A creation's context: minting under OWN, the instance at reference input 0, another script's token-holding output at 1. */
    static PlutusData creation(byte[] refScript) {
        return creation(refScript, ID);
    }

    /** The same, the redeemer naming instance {@code named}. */
    static PlutusData creation(byte[] refScript, byte[] named) {
        PlutusData state = PlutusData.constr(0, PlutusData.integer(7));
        java.util.function.BiFunction<byte[], byte[], TxOut> at = (script, name) -> new TxOut(new Address(new Credential.ScriptCredential(new ScriptHash(script)),
                Optional.empty()), Value.lovelace(BigInteger.valueOf(2_000_000)).merge(Value.singleton(new PolicyId(OWN), new TokenName(name), BigInteger.ONE)),
                new OutputDatum.OutputDatumInline(state), Optional.empty());
        byte[] object = new byte[29];
        object[0] = 0x4F;
        return ScriptContextTestBuilder.minting(new PolicyId(OWN)).redeemer(PlutusData.constr(2, PlutusData.constr(0), PlutusData.bytes(named)))
                .input(new TxInInfo(new TxOutRef(new TxId(StateHarness.fill(32, 0x05)), BigInteger.ZERO), at.apply(StateHarness.fill(28, 0x77), new byte[] {9})))
                .referenceInput(new TxInInfo(new TxOutRef(new TxId(StateHarness.fill(32, 0x04)), BigInteger.ZERO), at.apply(refScript, ID)))
                .output(at.apply(OWN, object)).buildPlutusData();
    }

    @Test
    void m3Positions_aCreationsInstanceAndABatchsIntent_onlyOnTheirArms() {
        // #245 r4 (M3, D12 class 2, coordinator r30): (a) an owned or keyed creation's instance state, the reference input at
        // the own address holding the own instance token; (b) an intent's datum on the batch arm, an input at the own address
        // holding an own 0x49 token. Exactly those.
        String ref = "reference inputs 0: resolved datum field replaced by its fields under constructor 1";
        PlutusData mint = creation(OWN);
        assertEquals("2", AikenLeg.refuseMoreClass(edit(mint, ref), mint, described(mint, false, false, true, false, true)).klass());
        assertNull(AikenLeg.refuseMoreClass(edit(mint, ref), mint, described(mint, false, false, false, false, true)), "not a creation");
        assertNull(AikenLeg.refuseMoreClass(edit(mint, ref), mint, described(mint, true, false, false, false, true)), "shared is a spend's");
        PlutusData elsewhere = creation(StateHarness.fill(28, 0x66));
        assertNull(AikenLeg.refuseMoreClass(edit(elsewhere, ref), elsewhere, described(elsewhere, false, false, true, false, true)), "not at the own address");
        // Review F48: only the instance the redeemer names; a creation with no instance field is no position.
        PlutusData another = creation(OWN, StateHarness.fill(32, 0x44));
        assertNull(AikenLeg.refuseMoreClass(edit(another, ref), another, described(another, false, false, true, false, true)), "an own instance the redeemer does not name");
        assertNull(AikenLeg.refuseMoreClass(edit(mint, ref), mint, described(mint, false, false, true, false, false)), "a creation naming no instance");

        // (b) The batch: the instance spent, an intent of it at input 1, an own intent of another instance at input 2.
        PlutusData ctx = batch();
        String intent = "inputs 1: resolved datum field replaced by its fields under constructor 1";
        String foreign = "inputs 2: resolved datum field replaced by its fields under constructor 1";
        String self = "inputs 0: resolved datum field replaced by its fields under constructor 1";
        assertEquals("2", AikenLeg.refuseMoreClass(edit(ctx, intent), ctx, m3arm(false, true, false)).klass());
        assertNull(AikenLeg.refuseMoreClass(edit(ctx, intent), ctx, m3arm(false, false, false)), "not the batch");
        assertNull(AikenLeg.refuseMoreClass(edit(ctx, intent), ctx, m3arm(true, false, false)), "a creation's inputs");
        // Review F49: an own 0x49 intent of another instance is no position.
        assertNull(AikenLeg.refuseMoreClass(edit(ctx, foreign), ctx, m3arm(false, true, false)), "an intent of another instance");
        assertEquals("D12 class 2: the own state's typed decode", AikenLeg.refuseMoreClass(edit(ctx, self), ctx, m3arm(false, true, false)).description());
        // An owned call's intent input (objectCall's input 2, an intent whose field 0 is no instance): never.
        PlutusData call = objectCall(DEST);
        assertNull(AikenLeg.refuseMoreClass(edit(call, "inputs 2: resolved datum field replaced by its fields under constructor 1"), call,
                m3arm(false, true, false)));
    }

    @Test
    void m3Position_aMigratesPriorState_onlyTheAdoptedInput() throws Exception {
        // #253 (D12 class 2, a migrate's prior state): the input RawArm.of selects for the redeemer's seed. #253 r5 C192: the
        // last input under the seed's out-ref (spentOutput, purposes.spent_output), in either order; an earlier copy, another
        // input, or a last copy that is no state UTxO of the previous version is no position.
        byte[] prev = StateHarness.fill(28, 0xBB);
        var j = new com.fasterxml.jackson.databind.ObjectMapper().readTree("""
                {"definitions": {"C.P": {"anyOf": [{"dataType": "constructor", "index": 0, "fields": [{"title": "previous", "dataType": "bytes"}]}]}},
                 "x-joust": {"params": {"$ref": "#/definitions/C.P"}, "creations": [
                   {"name": "migrate", "kind": "migrate", "redeemer": {"purpose": "mint", "index": 2},
                    "recipe": {"redeemerFields": ["seed"], "reads": [{"name": "old", "params": "previous", "index": 0}]}}],
                 "actions": [], "views": []}}
                """);
        PlutusData params = PlutusData.constr(0, PlutusData.bytes(prev));
        var seed = new TxOutRef(new TxId(StateHarness.fill(32, 0x01)), BigInteger.ZERO);
        PlutusData state = PlutusData.constr(0, PlutusData.integer(3));
        java.util.function.Function<byte[], TxOut> at = script -> new TxOut(new Address(new Credential.ScriptCredential(new ScriptHash(script)),
                Optional.empty()), Value.lovelace(BigInteger.valueOf(2_000_000)).merge(Value.singleton(new PolicyId(prev), new TokenName(ID), BigInteger.ONE)),
                new OutputDatum.OutputDatumInline(state), Optional.empty());
        java.util.function.BiFunction<TxOut, TxOut, PlutusData> ctx = (first, last) -> {
            var b = ScriptContextTestBuilder.minting(new PolicyId(OWN)).redeemer(PlutusData.constr(2, seed.toPlutusData()))
                    .input(new TxInInfo(seed, first))
                    .input(new TxInInfo(new TxOutRef(new TxId(StateHarness.fill(32, 0x02)), BigInteger.ZERO), at.apply(OWN)));
            return (last == null ? b : b.input(new TxInInfo(seed, last))).buildPlutusData();
        };
        String in0 = "inputs 0: resolved datum field replaced by its fields under constructor 1";
        String in1 = "inputs 1: resolved datum field replaced by its fields under constructor 1";
        String in2 = "inputs 2: resolved datum field replaced by its fields under constructor 1";
        PlutusData one = ctx.apply(at.apply(prev), null);
        assertEquals("D12 class 2: a migrate's prior state (M3)", AikenLeg.refuseMoreClass(edit(one, in0), one, RawArm.of(j, params, one, null)).description());
        assertNull(AikenLeg.refuseMoreClass(edit(one, in1), one, RawArm.of(j, params, one, null)), "another input's datum");
        assertNull(AikenLeg.refuseMoreClass(edit(one, in0), one, m3arm(false, false, false)), "no adopted input");
        PlutusData both = ctx.apply(at.apply(prev), at.apply(prev));
        assertNull(AikenLeg.refuseMoreClass(edit(both, in0), both, RawArm.of(j, params, both, null)), "two copies: never the first");
        assertEquals("2", AikenLeg.refuseMoreClass(edit(both, in2), both, RawArm.of(j, params, both, null)).klass(), "two copies: the last");
        PlutusData lastValid = ctx.apply(at.apply(StateHarness.fill(28, 0x66)), at.apply(prev));
        assertNull(AikenLeg.refuseMoreClass(edit(lastValid, in0), lastValid, RawArm.of(j, params, lastValid, null)));
        assertEquals("2", AikenLeg.refuseMoreClass(edit(lastValid, in2), lastValid, RawArm.of(j, params, lastValid, null)).klass());
        PlutusData firstValid = ctx.apply(at.apply(prev), at.apply(StateHarness.fill(28, 0x66)));
        assertNull(AikenLeg.refuseMoreClass(edit(firstValid, in0), firstValid, RawArm.of(j, params, firstValid, null)), "the seed selects the last: invalid");
        assertNull(AikenLeg.refuseMoreClass(edit(firstValid, in2), firstValid, RawArm.of(j, params, firstValid, null)));
    }

    /** A batch: the instance ID spent (input 0), an intent of ID (input 1), an own intent of another instance (input 2). */
    static PlutusData batch() {
        var own = new TxOutRef(new TxId(new byte[32]), BigInteger.ZERO);
        PlutusData state = PlutusData.constr(0, PlutusData.integer(7));
        java.util.function.BiFunction<byte[], PlutusData, TxOut> at = (name, datum) -> new TxOut(new Address(new Credential.ScriptCredential(new ScriptHash(OWN)),
                Optional.empty()), Value.lovelace(BigInteger.valueOf(4_000_000)).merge(Value.singleton(new PolicyId(OWN), new TokenName(name), BigInteger.ONE)),
                new OutputDatum.OutputDatumInline(datum), Optional.empty());
        byte[] i1 = new byte[29], i2 = new byte[29];
        i1[0] = 0x49;
        i2[0] = 0x49;
        i2[1] = 2;
        PlutusData mine = PlutusData.constr(0, PlutusData.bytes(ID), PlutusData.bytes(new byte[28])), theirs = PlutusData.constr(0,
                PlutusData.bytes(StateHarness.fill(32, 0x55)), PlutusData.bytes(new byte[28]));
        return ScriptContextTestBuilder.spending(own, state).redeemer(PlutusData.constr(3))
                .input(new TxInInfo(own, at.apply(ID, state)))
                .input(new TxInInfo(new TxOutRef(new TxId(StateHarness.fill(32, 0x06)), BigInteger.ZERO), at.apply(i1, mine)))
                .input(new TxInInfo(new TxOutRef(new TxId(StateHarness.fill(32, 0x07)), BigInteger.ZERO), at.apply(i2, theirs)))
                .output(at.apply(ID, state)).buildPlutusData();
    }

    @Test
    void anEditAtNoRefuseMorePosition_neverClassifies() {
        var v = variant("outputs", "datum tag 3");
        assertNull(AikenLeg.refuseMoreClass(v, context(), reader()));
        assertNull(AikenLeg.i8Exception(v, context(), reader(), ALL, List.of(), List.of("Stamp: continues")));
    }

    /** A resource of examples/dsl's JuLC build (on this module's test class path), as text. */
    static String resource(String path) throws Exception {
        try (var in = AikenLegRawI8Test.class.getClassLoader().getResourceAsStream(path)) {
            assertNotNull(in, "examples/dsl's build has no " + path);
            return new String(in.readAllBytes(), java.nio.charset.StandardCharsets.UTF_8);
        }
    }

    /**
     * #245 r5 C123 (Codex's Kiosk rows): the inventory of Kiosk's buy arm ({@code spend0}, one read), from its real
     * description, message map and JuLC program, decides which JuLC refusals are a crossed case of the read's position:
     * another arm's conjunct ({@code Close: paid}), a read the arm does not make ({@code #read:spend0.99}) and a sequence
     * holding a foreign trace are none; the arm's own requires are.
     */
    @Test
    void kioskBuy_theArmsInventory_decidesTheCrossedCase() throws Exception {
        var json = new com.fasterxml.jackson.databind.ObjectMapper();
        var description = json.readTree(resource("META-INF/joust/org.julclang.state.examples.dsl.Kiosk.json"));
        var messages = json.readTree(resource("org/julclang/state/examples/dsl/Kiosk.jscmap.json")).path("messages");
        String hex = json.readTree(resource("META-INF/plutus/org/julclang/state/examples/dsl/KioskValidator.plutus.json")).get("cborHex").asText();
        var strings = RawI8.strings(org.julclang.clientlib.JulcScriptAdapter.toProgram(hex));
        var ref = new TxOutRef(new TxId(new byte[32]), BigInteger.ZERO);
        PlutusData ctx = ScriptContextTestBuilder.spending(ref, PlutusData.integer(0)).redeemer(PlutusData.constr(0, PlutusData.integer(1),
                PlutusData.integer(0))).buildPlutusData();
        var buy = RawI8.Inventory.of(description, ctx, messages, strings);
        assertTrue(buy.checks().containsAll(java.util.Set.of("#read:spend0.1", "stale price", "pay exactly qty * price")), buy.checks().toString());
        assertFalse(buy.checks().contains("#pay:spend1.1"), "close's key");
        var read = new RawI8.Position("1/2", "D12 class 1/2: a read state decoded at entry", "spend0", "#read:spend0.1", 1);
        // Codex's six rows: none is a crossed case.
        assertNull(RawI8.exception(read, buy, List.of("#read:mint99.9"), List.of("Buy: fresh")));
        assertNull(RawI8.exception(read, buy, List.of(), List.of("#params:mint0.0")));
        assertNull(RawI8.exception(read, buy, List.of(), List.of("Close: paid")));
        assertNull(RawI8.exception(read, buy, List.of("#read:spend0.1"), List.of("Close: paid")));
        assertNull(RawI8.exception(read, buy, List.of(), List.of("#read:spend0.99")));
        assertNull(RawI8.exception(read, buy, List.of(), List.of("#params:mint0.0", "Buy: continues")));
        // The arm's own later checks are.
        assertNotNull(RawI8.exception(read, buy, List.of(), List.of("stale price")));
        assertNotNull(RawI8.exception(read, buy, List.of("#read:spend0.1"), List.of("pay exactly qty * price")));
        // The close arm (spend1) has none of buy's.
        PlutusData close = ScriptContextTestBuilder.spending(ref, PlutusData.integer(0)).redeemer(PlutusData.constr(1)).buildPlutusData();
        var closeArm = RawI8.Inventory.of(description, close, messages, strings);
        assertFalse(closeArm.checks().contains("stale price"), closeArm.checks().toString());
        assertNull(RawI8.exception(new RawI8.Position("2", "D12 class 2: the own state's typed decode", "spend1", null, 0), closeArm, List.of(),
                List.of("stale price")));
    }
}
