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
import java.util.Map;
import java.util.Set;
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
        return context(Value.lovelace(BigInteger.valueOf(2_000_000)).merge(Value.singleton(new PolicyId(OWN), new TokenName(ID), BigInteger.ONE)), false);
    }

    /** The read state's value: its instance token (a 32-byte name under its own script's policy, READ). */
    static Value readValue() {
        return Value.lovelace(BigInteger.valueOf(2_000_000)).merge(Value.singleton(new PolicyId(READ), new TokenName(READ_ID), BigInteger.ONE));
    }

    static final byte[] READ_ID = StateHarness.fill(32, 0x21);

    /** The same, the read state holding its instance token ({@link #readValue}). */
    static PlutusData context(Value value, boolean duplicate) {
        return context(value, readValue(), duplicate);
    }

    /** The same, without a duplicate. */
    static PlutusData context(Value value, Value read) {
        return context(value, read, false);
    }

    /**
     * A spend of the own input holding {@code value} (#245 r7 C231, #253 r6 C215: the own state holds its instance token,
     * ID), reading a reference input holding {@code read} (the read state's instance token); {@code duplicate}: an earlier
     * input under the same out-ref before it.
     */
    static PlutusData context(Value value, Value read, boolean duplicate) {
        var ownRef = new TxOutRef(new TxId(new byte[32]), BigInteger.ZERO);
        var readRef = new TxOutRef(new TxId(StateHarness.fill(32, 0x01)), BigInteger.ONE);
        PlutusData state = PlutusData.constr(0, PlutusData.integer(7));
        // #262 C323: the own state is the spent input at the own script holding exactly one own instance token.
        var own = new TxOut(new Address(new Credential.ScriptCredential(new ScriptHash(OWN)), Optional.empty()),
                value, new OutputDatum.OutputDatumInline(state), Optional.empty());
        var r = new TxOut(new Address(new Credential.ScriptCredential(new ScriptHash(READ)), Optional.empty()),
                read, new OutputDatum.OutputDatumInline(state), Optional.empty());
        if (duplicate) {
            var earlier = new TxOut(new Address(new Credential.ScriptCredential(new ScriptHash(OWN)), Optional.empty()),
                    Value.lovelace(BigInteger.valueOf(2_000_000)).merge(Value.singleton(new PolicyId(OWN), new TokenName(ID), BigInteger.ONE)),
                    new OutputDatum.OutputDatumInline(state), Optional.empty());
            return ScriptContextTestBuilder.spending(ownRef, state).redeemer(PlutusData.constr(0)).input(new TxInInfo(ownRef, earlier))
                    .input(new TxInInfo(ownRef, own)).referenceInput(new TxInInfo(readRef, r)).output(own).buildPlutusData();
        }
        return ScriptContextTestBuilder.spending(ownRef, state).redeemer(PlutusData.constr(0)).input(new TxInInfo(ownRef, own))
                .referenceInput(new TxInInfo(readRef, r)).output(own).buildPlutusData();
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

    /**
     * The arm of {@link #context()}: a spend under constructor 0 reading the reference input as read 1, an instance-kind
     * arm (#253 r7 C-kind: RawArm.of takes the kind from the description's call; a hand-built arm states it).
     */
    static RawArm reader() {
        return new RawArm("spend0", List.of(READ_REF), List.of(), null, false, false, false, null, -1).withSpent("own state", -1);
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
    void parity_comparesCompleteTraceStrings_whetherBothAcceptOrBothRefuse() {
        // #253 r6 C217 (#262 r3 C324): an acceptance's lists and a refusal's baseline are compared as complete strings.
        assertNull(AikenLeg.acceptedTraces("x", List.of("a\nb"), List.of("a\nb")));
        assertNotNull(AikenLeg.acceptedTraces("x", List.of("same\nfirst"), List.of("same\nsecond")));
        assertNotNull(AikenLeg.acceptedTraces("x", List.of("a"), List.of()));
        assertNotNull(AikenLeg.acceptedTraces("x", List.of("a", "b"), List.of("b", "a")));
        var differ = new AikenLeg.RawBase(false, false, "k", List.of("k\nfirst"), List.of("k\nsecond"));
        assertFalse(differ.sameRefusal(), "a refusal's baseline: the complete strings");
        assertTrue(new AikenLeg.RawBase(false, false, "k", List.of("k\nfirst"), List.of("k\nfirst")).sameRefusal());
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
    void c215_theOwnStatesTypedDecode_onlyAtTheResolvedSpentInput_holdingTheOwnStatesToken() {
        // #253 r6 C215 (Codex): class 2's own-state position needs the spent input as both validators resolve it (the last
        // under the out-ref), its own policy's state token (one instance or object token, quantity 1), and only its datum edited.
        String family = "datum field replaced by its fields under constructor 1";
        java.util.function.Function<PlutusData, RawContexts.Variant> at = ctx -> RawContexts.variants(ctx).stream()
                .filter(v -> v.list().equals("inputs") && v.name().startsWith("inputs 0: ") && v.name().endsWith(family)).findFirst().orElse(null);
        Value ada = Value.lovelace(BigInteger.valueOf(2_000_000));
        java.util.function.BiFunction<byte[], BigInteger, Value> own = (name, q) -> ada.merge(Value.singleton(new PolicyId(OWN), new TokenName(name), q));
        // The positive control: the instance token, quantity 1; an object token (0x4F, 29 bytes).
        assertEquals("2", AikenLeg.refuseMoreClass(at.apply(context()), context(), reader()).klass());
        byte[] object = StateHarness.fill(29, 0x4F);
        var holding = context(own.apply(object, BigInteger.ONE), false);
        assertEquals("2", AikenLeg.refuseMoreClass(at.apply(holding), holding, reader().withSpent("Holding", -1)).klass());
        // #253 r7 C-kind: the token kind must be the arm's own: an object token on an instance-kind arm, the instance on a
        // Holding arm, either on an arm with no spent kind: no position.
        assertNull(AikenLeg.refuseMoreClass(at.apply(holding), holding, reader()), "a Holding token on an instance-kind arm");
        assertNull(AikenLeg.refuseMoreClass(at.apply(context()), context(), reader().withSpent("Holding", -1)), "the instance on a Holding arm");
        assertNull(AikenLeg.refuseMoreClass(at.apply(context()), context(), reader().withSpent(null, -1)), "no spent kind");
        // Negatives: lovelace only; the instance token with quantity 2; names of length 28, 29 (an intent's 0x49) and 32 (quantity 2).
        var cases = new java.util.LinkedHashMap<String, Value>();
        cases.put("lovelace only", ada);
        cases.put("the instance token, quantity 2", own.apply(ID, BigInteger.TWO));
        cases.put("a 28-byte name", own.apply(StateHarness.fill(28, 0x12), BigInteger.ONE));
        cases.put("a 28-byte name, quantity 2", own.apply(StateHarness.fill(28, 0x12), BigInteger.TWO));
        cases.put("a 29-byte intent name", own.apply(StateHarness.fill(29, 0x49), BigInteger.ONE));
        cases.put("a 29-byte object name, quantity 2", own.apply(object, BigInteger.TWO));
        cases.put("a 32-byte name, quantity 2", own.apply(StateHarness.fill(32, 0x13), BigInteger.TWO));
        cases.put("another policy's instance token", ada.merge(Value.singleton(new PolicyId(OTHER_POLICY), new TokenName(ID), BigInteger.ONE)));
        cases.put("the instance token beside a 28-byte own token (no fungible kind)", own.apply(ID, BigInteger.ONE)
                .merge(Value.singleton(new PolicyId(OWN), new TokenName(StateHarness.fill(28, 0x12)), BigInteger.ONE)));
        cases.forEach((what, value) -> {
            var ctx = context(value, false);
            assertNull(AikenLeg.refuseMoreClass(at.apply(ctx), ctx, reader()), what);
        });
        // Duplicate out-refs: the earlier input under the same out-ref is not the resolved one; the last is.
        var dup = context(own.apply(ID, BigInteger.ONE), true);
        var first = RawContexts.variants(dup).stream().filter(v -> v.list().equals("inputs") && v.name().startsWith("inputs 0: ") && v.name().endsWith(family)).findFirst().orElseThrow();
        var last = RawContexts.variants(dup).stream().filter(v -> v.list().equals("inputs") && v.name().startsWith("inputs 1: ") && v.name().endsWith(family)).findFirst().orElseThrow();
        assertEquals(1, RawArm.spentAt(dup));
        assertNull(AikenLeg.refuseMoreClass(first, dup, reader()), "an earlier input under the spent out-ref");
        assertEquals("2", AikenLeg.refuseMoreClass(last, dup, reader()).klass(), "the resolved spent input");
        // Only the datum edited: the same datum edit with the input's value changed too is no position.
        var v = at.apply(context());
        var more = new RawContexts.Variant(v.list(), v.name(), (c, k) -> {
            var e = (PlutusData.ConstrData) v.edit().apply(c, k);
            var info = (PlutusData.ConstrData) e.fields().get(0);
            var ins = new java.util.ArrayList<>(((PlutusData.ListData) info.fields().get(0)).items());
            var in = (PlutusData.ConstrData) ins.get(0);
            var o = (PlutusData.ConstrData) in.fields().get(1);
            var ofs = new java.util.ArrayList<>(o.fields());
            ofs.set(3, PlutusData.constr(0, PlutusData.bytes(StateHarness.fill(28, 0x77))));   // a reference script too
            ins.set(0, PlutusData.constr(0, in.fields().get(0), new PlutusData.ConstrData(o.constructorTag(), ofs)));
            var fs = new java.util.ArrayList<>(info.fields());
            fs.set(0, new PlutusData.ListData(ins));
            return new PlutusData.ConstrData(e.constructorTag(), List.of(new PlutusData.ConstrData(info.constructorTag(), fs), e.fields().get(1), e.fields().get(2)));
        });
        assertNull(AikenLeg.refuseMoreClass(more, context(), reader()), "the datum and another field of the input edited");
        assertTrue(RawArm.onlyInlinePayload(context(), v.edit().apply(context(), k -> k), 0, 0));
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
        // #253 r7 C340: the destination input is spent with the admit (spend 5, the moved type's @Admits) naming the object.
        var destRef = new TxOutRef(new TxId(StateHarness.fill(32, 0x02)), BigInteger.ZERO);
        var b = ScriptContextTestBuilder.spending(objRef, holding).redeemer(PlutusData.constr(1, PlutusData.bytes(intoName)))
                .input(new TxInInfo(objRef, spent))
                .input(new TxInInfo(destRef, at.apply(DEST, 0)))
                .redeemerEntry(new org.julclang.ledger.ScriptPurpose.Spending(destRef), PlutusData.constr(5, PlutusData.bytes(object)))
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
                + "], \"actions\": [{\"name\": \"use\", \"kind\": \"ownedAction\", \"owned\": \"p.C.T\", \"redeemer\": {\"purpose\": \"spend\", \"index\": 1}, \"policies\": {\"shared\": " + shared
                + ", \"into\": " + into + "}}, {\"name\": \"take\", \"kind\": \"action\", \"redeemer\": {\"purpose\": \"spend\", \"index\": 5}, "
                + "\"policies\": {\"admits\": \"T\"}}]" + (batch ? ", \"intents\": {\"batch\": {\"index\": 3}}" : "") + "}}";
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
        // #253 r7 C-kind: the batch arm spends the instance (as RawArm.of gives x-joust.intents.batch's Batch); others: no kind.
        return new RawArm(creation ? "mint2" : "spend3", List.of(), List.of(), null, false, false, false, null, -1, shared, false, creation, batch,
                creation ? 1 : -1).withSpent(batch ? "own state" : null, -1);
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
        // #253 r7 C-kind: the batch arm spends the instance ("own state"; RawArm.of: x-joust.intents.batch's Batch).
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

    /**
     * #245 r7 C231 (Codex): D12's datum positions are edits inside the inline state payload, at the input's identity. The
     * OutputDatum wrapper's edit ({@code resolved datum tag 3}: the payload untouched) is no position for the spent input
     * (class 2) or a read's reference input (class 1/2); nor is a payload edit at an input without the state's token (the
     * spent input lovelace only, the read's reference input without its instance token); the positive controls classify.
     */
    @Test
    void c231_onlyAnEditInsideTheInlinePayload_atTheInputsIdentity() {
        String payload = "datum field replaced by its fields under constructor 1";
        assertEquals("2", AikenLeg.refuseMoreClass(variant("inputs", payload), context(), reader()).klass());
        assertEquals("1/2", AikenLeg.refuseMoreClass(variant("reference inputs", payload), context(), reader()).klass());
        // The wrapper only: OutputDatum's constructor 3, its payload kept.
        for (String list : List.of("inputs", "reference inputs")) {
            var v = variant(list, "resolved datum tag 3");
            assertNull(AikenLeg.refuseMoreClass(v, context(), reader()), list + ": a wrapper edit");
            assertNull(AikenLeg.i8Exception(v, context(), reader(), ALL, List.of(), List.of("Stamp: continues")), list + ": a wrapper edit");
            assertFalse(RawArm.onlyInlinePayload(context(), v.edit().apply(context(), k -> k), list.equals("inputs") ? 0 : 1, 0), list);
        }
        // A missing token: the spent input lovelace only; the read's reference input without its instance token.
        Value ada = Value.lovelace(BigInteger.valueOf(2_000_000));
        var noOwn = context(ada, readValue());
        var noRead = context(ada.merge(Value.singleton(new PolicyId(OWN), new TokenName(ID), BigInteger.ONE)), ada);
        java.util.function.BiFunction<PlutusData, String, RawContexts.Variant> in = (ctx, list) -> RawContexts.variants(ctx).stream()
                .filter(v -> v.list().equals(list) && v.name().endsWith(payload)).findFirst().orElseThrow();
        assertNull(AikenLeg.refuseMoreClass(in.apply(noOwn, "inputs"), noOwn, reader()), "the spent input holds no own state token");
        assertNull(AikenLeg.refuseMoreClass(in.apply(noRead, "reference inputs"), noRead, reader()), "the read's input holds no instance token");
        assertEquals("1/2", AikenLeg.refuseMoreClass(in.apply(noOwn, "reference inputs"), noOwn, reader()).klass(), "the read still classifies");
        assertEquals("2", AikenLeg.refuseMoreClass(in.apply(noRead, "inputs"), noRead, reader()).klass(), "the own state still classifies");
        // A payload edit with more of the context changed (the input's value too) is no position.
        var v = variant("inputs", payload);
        var more = new RawContexts.Variant(v.list(), v.name(), (c, k) -> {
            var e = (PlutusData.ConstrData) v.edit().apply(c, k);
            return AikenLeg.with(e, 1, PlutusData.constr(9));
        });
        assertNull(AikenLeg.refuseMoreClass(more, context(), reader()), "the redeemer edited too");
    }

    @Test
    void anEditAtNoRefuseMorePosition_neverClassifies() {
        var v = variant("outputs", "datum tag 3");
        assertNull(AikenLeg.refuseMoreClass(v, context(), reader()));
        assertNull(AikenLeg.i8Exception(v, context(), reader(), ALL, List.of(), List.of("Stamp: continues")));
    }

    /**
     * #253 r7 (the coordinator, on C216): the M3 leg reads a purpose arm's conjuncts from examples/dsl's generated JuLC
     * validator; a source without a handler the description lists (one removed; the Aiken build's holder class, which
     * has none) throws instead of giving the arm an empty inventory.
     */
    @Test
    void c216_thePurposeConjuncts_comeFromTheJulcValidator_aMissingListedHandlerThrows() throws Exception {
        var description = new com.fasterxml.jackson.databind.ObjectMapper().readTree(resource("META-INF/joust/org.julclang.state.examples.dsl.Steward.json"));
        String src = java.nio.file.Files.readString(AikenLeg.JULC_GENERATED.resolve("StewardValidator.java"));
        var found = AikenLeg.purposeConjunctsOf("Steward", src, description);
        assertEquals(java.util.Set.of("certify: authorized_0", "certify: allowed"), found.get("certify"));
        assertTrue(found.containsKey("withdraw") && found.containsKey("vote"), found.toString());
        for (String handler : List.of("withdraw", "certify", "vote")) {
            String removed = src.replace("public static boolean " + handler + "(", "public static boolean " + handler + "Removed(");
            assertNotEquals(src, removed, handler);
            var e = assertThrows(IllegalStateException.class, () -> AikenLeg.purposeConjunctsOf("Steward", removed, description), handler);
            assertTrue(e.getMessage().contains("no " + handler + " handler"), e.getMessage());
        }
        String holder = "public class StewardValidator {\n    public record Close(PlutusData ctx) {}\n}\n";
        assertThrows(IllegalStateException.class, () -> AikenLeg.purposeConjunctsOf("Steward", holder, description), "the Aiken build's holder class");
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

    // ------------------------------------------------------------------ #253 r5, the coordinator's rulings 1-4

    /** {@code ctx} with the script info {@code si}, the redeemer {@code redeemer} and the TxInfo's votes {@code votes} (null: kept). */
    static PlutusData withPurpose(PlutusData ctx, PlutusData si, PlutusData redeemer, PlutusData votes) {
        var sc = (PlutusData.ConstrData) ctx;
        var info = (PlutusData.ConstrData) sc.fields().get(0);
        var fs = new java.util.ArrayList<>(info.fields());
        if (votes != null) fs.set(12, votes);
        return new PlutusData.ConstrData(0, List.of(new PlutusData.ConstrData(0, fs), redeemer, si));
    }

    /** A description with the purpose handlers {@code purposes} (JSON), each a Unit redeemer. */
    static RawArm purposeArm(PlutusData ctx, String purposes) {
        String d = "{\"x-joust\": {\"views\": [], \"creations\": [], \"actions\": [], \"purposes\": [" + purposes + "]}}";
        try {
            return RawArm.of(new com.fasterxml.jackson.databind.ObjectMapper().readTree(d), null, ctx, null);
        } catch (java.io.IOException e) {
            throw new java.io.UncheckedIOException(e);
        }
    }

    static String unitHandler(String purpose, int index) {
        return "{\"name\": \"h" + index + "\", \"purpose\": \"" + purpose + "\", \"redeemer\": {\"purpose\": \"" + purpose
                + "\", \"constructor\": \"Unit\", \"index\": " + index + "}}";
    }

    static RawContexts.Variant extra(PlutusData ctx, String name) {
        return org.julclang.state.testkit.RawContextsExtra.variants(ctx).stream().filter(v -> v.name().equals(name)).findFirst()
                .orElseThrow(() -> new AssertionError("no variant " + name));
    }

    static final PlutusData CRED = PlutusData.constr(1, PlutusData.bytes(OWN));

    @Test
    void ruling1_aCertificateWithAFieldMore_onlyThePublishingPurposesField1_onItsOneHandler() {
        PlutusData cert = PlutusData.constr(0, CRED);   // a registration of the script's credential
        PlutusData ctx = withPurpose(context(), PlutusData.constr(3, PlutusData.integer(0), cert), PlutusData.integer(5), null);
        RawArm arm = purposeArm(ctx, unitHandler("publish", 0));
        assertEquals("certify0", arm.word(), "a Unit redeemer, never decoded: the purpose's one handler");
        var c = AikenLeg.refuseMoreClass(extra(ctx, "script info (purpose 3): field 1 with a field more"), ctx, arm);
        assertNotNull(c);
        assertEquals("4", c.klass());
        // Neighbouring positions: the whole script info with a field more, or under another constructor: no position.
        assertNull(AikenLeg.refuseMoreClass(extra(ctx, "script info (purpose 3) with a field more"), ctx, arm));
        assertNull(AikenLeg.refuseMoreClass(extra(ctx, "script info (purpose 3) under an unknown constructor 9"), ctx, arm));
        // Two handlers of the purpose: no arm (the redeemer names none), so no position.
        RawArm two = purposeArm(ctx, unitHandler("publish", 0) + ", " + unitHandler("publish", 1));
        assertNull(two.word());
        assertNull(AikenLeg.refuseMoreClass(extra(ctx, "script info (purpose 3): field 1 with a field more"), ctx, two));
        // The certificate's field more on another arm (a vote's word): no position.
        RawArm voteArm = new RawArm("vote0", List.of(), List.of(), null, false, false, false, null, -1);
        assertNull(AikenLeg.refuseMoreClass(extra(ctx, "script info (purpose 3): field 1 with a field more"), ctx, voteArm));
    }

    @Test
    void classFourCrossedCase_aCertificateWithAFieldMore_JulcRefusingLaterByItsPurposeConjunct() {
        // #253 r5 (the coordinator's ruling: ADR-0026 D12's class-4 crossed case, r12/r29): Steward CERTIFY's shape. Aiken's
        // typed decode of the certificate refuses untraced; JuLC refuses later, by the purpose's own conjunct.
        PlutusData cert = PlutusData.constr(0, CRED);
        PlutusData ctx = withPurpose(context(), PlutusData.constr(3, PlutusData.integer(0), cert), PlutusData.integer(5), null);
        String handlers = unitHandler("publish", 0);
        RawArm arm = purposeArm(ctx, handlers);
        // The Unit arm's inventory: the program's "certify: ..." strings only (no method message, no helper, no other arm's).
        var strings = java.util.Set.of("certify: authorized_0", "certify: allowed", "withdraw: authorized_0", "Tip: settle(tx)",
                "settle: valueOk", "#memo:spend0.1");
        // #253 r6 C216: the generated handler's conjuncts (its return), intersected with the program's strings.
        var generated = RawI8.purposeConjuncts("public static boolean certify(PlutusData redeemer, ScriptContext ctx) {\n"
                + "    boolean allowed = Steward.anything(params, cert);\n    return check(authorized_0, \"certify: authorized_0\") && check(allowed, \"certify: allowed\");\n}\n");
        assertEquals(java.util.Map.of("certify", java.util.Set.of("certify: authorized_0", "certify: allowed")), generated);
        assertEquals(generated, RawI8.purposeConjuncts("public static boolean certify(PlutusData redeemer, ScriptContext ctx) {\n    return authorized_0 && allowed;\n}\n"),
                "the untraced build's return names the same conjuncts");
        assertThrows(IllegalStateException.class, () -> RawI8.purposeConjuncts("public static boolean certify(PlutusData r, ScriptContext c) {\n    return a || b;\n}\n"));
        // A handler returning its method's call alone (the unauthorized propose) has no conjunct; the others keep theirs.
        assertEquals(java.util.Map.of("propose", java.util.Set.of(), "vote", java.util.Set.of("vote: any", "vote: all")),
                RawI8.purposeConjuncts("public static boolean vote(PlutusData redeemer, ScriptContext ctx) {\n    return check(any, \"vote: any\") && check(all, \"vote: all\");\n}\n"
                        + "public static boolean propose(PlutusData redeemer, ScriptContext ctx) {\n    return Staked.proposal(params, pi.procedure());\n}\n"));
        assertThrows(IllegalStateException.class, () -> RawI8.purposeConjuncts("public static boolean propose(PlutusData r, ScriptContext c) {\n    return Staked.proposal(p) && x.y();\n}\n"));
        var withMessage = new java.util.HashSet<>(strings);
        withMessage.add("certify: ordinary message");   // Codex's case: a same-prefix string of the program, no conjunct
        RawI8.Inventory inventory = RawI8.Inventory.of(description(handlers), ctx, null, withMessage, generated);
        assertEquals(java.util.Set.of("certify: authorized_0", "certify: allowed"), inventory.checks());
        assertNull(AikenLeg.i8Exception(extra(ctx, "script info (purpose 3): field 1 with a field more"), ctx, arm, inventory, List.of(),
                List.of("certify: ordinary message")), "a same-prefix message that is no generated conjunct");
        assertEquals(java.util.Set.of(), RawI8.Inventory.of(description(handlers), ctx, null, withMessage).checks(), "no generated conjuncts: none");
        var edit = extra(ctx, "script info (purpose 3): field 1 with a field more");
        PlutusData edited = ctx;   // the leg classifies on the base (AikenLeg.raw: i8Exception(v, julcContext, ...))
        // Admitted: the exact class-4 position, Aiken untraced, every JuLC trace the purpose's conjunct.
        assertNotNull(AikenLeg.i8Exception(edit, edited, arm, inventory, List.of(), List.of("certify: authorized_0")));
        assertNotNull(AikenLeg.i8Exception(edit, edited, arm, inventory, List.of(), List.of("certify: allowed", "certify: authorized_0")));
        // A JuLC key outside the purpose's inventory: another purpose's conjunct, a helper's, a message key.
        assertNull(AikenLeg.i8Exception(edit, edited, arm, inventory, List.of(), List.of("withdraw: authorized_0")));
        assertNull(AikenLeg.i8Exception(edit, edited, arm, inventory, List.of(), List.of("settle: valueOk")));
        assertNull(AikenLeg.i8Exception(edit, edited, arm, inventory, List.of(), List.of("certify: authorized_0", "#memo:spend0.1")));
        assertNull(AikenLeg.i8Exception(edit, edited, arm, inventory, List.of(), List.of("certify: not in the program")));
        // Even in the inventory, a trace that is not the purpose's conjunct is refused (the class-4 rule's own check).
        var wide = new RawI8.Inventory(java.util.Set.of("certify: authorized_0", "Tip: settle(tx)"));
        assertNull(AikenLeg.i8Exception(edit, edited, arm, wide, List.of(), List.of("Tip: settle(tx)")));
        // Aiken refusing traced: refused.
        assertNull(AikenLeg.i8Exception(edit, edited, arm, inventory, List.of("certify: authorized_0"), List.of("certify: allowed")));
        assertNull(AikenLeg.i8Exception(edit, edited, arm, inventory, List.of("#memo:spend0.1"), List.of("certify: authorized_0")));
        // JuLC untraced: refused.
        assertNull(AikenLeg.i8Exception(edit, edited, arm, inventory, List.of(), List.of()));
        // The same edit at a non-class-4 position (a vote's arm: no position), and another family at this arm: refused.
        RawArm voteArm = new RawArm("vote0", List.of(), List.of(), null, false, false, false, null, -1);
        assertNull(AikenLeg.i8Exception(edit, edited, voteArm, inventory, List.of(), List.of("certify: authorized_0")));
        var whole = extra(ctx, "script info (purpose 3) with a field more");
        assertNull(AikenLeg.i8Exception(whole, ctx, arm, inventory, List.of(), List.of("certify: authorized_0")));
        // The Unit arm's inventory serves class 4 alone: the same traces at a class-2 position are no exception.
        var own = new RawI8.Position("2", "D12 class 2: the own state's typed decode", "certify0", null, 0);
        assertNull(RawI8.exception(own, inventory, List.of(), List.of("certify: authorized_0")));
        // Two handlers of the purpose: no Unit arm, no inventory.
        assertEquals(java.util.Set.of(), RawI8.Inventory.of(description(handlers + ", " + unitHandler("publish", 1)), ctx, null, strings, generated).checks());
        // The well-typed control: an edit that leaves the certificate well typed (a signatory's) is at no position; and
        // refusals alike are no difference.
        var control = RawContexts.variants(ctx).stream().filter(v -> v.list().equals("signatories")).findFirst().orElseThrow();
        assertNull(AikenLeg.refuseMoreClass(control, ctx, arm));
        assertNull(AikenLeg.i8Exception(control, ctx, arm, inventory, List.of(), List.of("certify: authorized_0")));
        assertNull(AikenLeg.i8Exception(edit, edited, arm, inventory, List.of("certify: authorized_0"), List.of("certify: authorized_0")));
    }

    @Test
    void classFourCrossedCase_onADecodedRedeemerPurposeArm_usesTheGeneralInventory_ofExactConjuncts() {
        // #253 r6 V645 (Fable): class 4's crossed case is not restricted to Unit arms (ADR-0026 D12 is general; ADR r35). A
        // purpose arm whose redeemer decodes (a constructor) takes the general inventory, which for a purpose handler holds
        // its generated conjuncts exactly (C216: never a same-prefix program string), as the Unit arm's does.
        PlutusData cert = PlutusData.constr(0, CRED);
        PlutusData ctx = withPurpose(context(), PlutusData.constr(3, PlutusData.integer(0), cert), PlutusData.constr(0, PlutusData.integer(1)), null);
        String handlers = unitHandler("publish", 0);
        RawArm arm = purposeArm(ctx, handlers);
        assertEquals("certify0", arm.word(), "the decoded redeemer's constructor names the arm");
        var generated = RawI8.purposeConjuncts("public static boolean certify(PlutusData redeemer, ScriptContext ctx) {\n"
                + "    return check(authorized_0, \"certify: authorized_0\") && check(allowed, \"certify: allowed\");\n}\n");
        var strings = java.util.Set.of("certify: authorized_0", "certify: allowed", "certify: ordinary message", "withdraw: authorized_0",
                "settle: valueOk", "#memo:spend0.1");
        RawI8.Inventory inventory = RawI8.Inventory.of(description(handlers), ctx, null, strings, generated);
        assertFalse(inventory.unitPurpose(), "the general inventory");
        assertEquals(java.util.Set.of("certify: authorized_0", "certify: allowed"), inventory.checks(), "the handler's conjuncts exactly");
        var edit = extra(ctx, "script info (purpose 3): field 1 with a field more");
        var c = AikenLeg.refuseMoreClass(edit, ctx, arm);
        assertNotNull(c, "the certificate's field more is class 4's position on the decoded arm too");
        assertEquals("4", c.klass());
        assertNotNull(AikenLeg.i8Exception(edit, ctx, arm, inventory, List.of(), List.of("certify: authorized_0")));
        assertNotNull(AikenLeg.i8Exception(edit, ctx, arm, inventory, List.of(), List.of("certify: allowed", "certify: authorized_0")));
        // Exact strings: a same-prefix message, another purpose's conjunct, a helper's, a key: no exception.
        assertNull(AikenLeg.i8Exception(edit, ctx, arm, inventory, List.of(), List.of("certify: ordinary message")));
        assertNull(AikenLeg.i8Exception(edit, ctx, arm, inventory, List.of(), List.of("withdraw: authorized_0")));
        assertNull(AikenLeg.i8Exception(edit, ctx, arm, inventory, List.of(), List.of("settle: valueOk")));
        assertNull(AikenLeg.i8Exception(edit, ctx, arm, inventory, List.of(), List.of("certify: authorized_0", "#memo:spend0.1")));
        // A conjunct with more after it (a second line or a trailing space) is not the conjunct (complete strings, C217).
        assertNull(AikenLeg.i8Exception(edit, ctx, arm, inventory, List.of(), List.of("certify: authorized_0\nmore")));
        assertNull(AikenLeg.i8Exception(edit, ctx, arm, inventory, List.of(), List.of("certify: authorized_0 ")));
        // Aiken traced, or JuLC untraced: no exception.
        assertNull(AikenLeg.i8Exception(edit, ctx, arm, inventory, List.of("certify: allowed"), List.of("certify: authorized_0")));
        assertNull(AikenLeg.i8Exception(edit, ctx, arm, inventory, List.of(), List.of()));
    }

    static com.fasterxml.jackson.databind.JsonNode description(String purposes) {
        try {
            return new com.fasterxml.jackson.databind.ObjectMapper().readTree(
                    "{\"x-joust\": {\"views\": [], \"creations\": [], \"actions\": [], \"purposes\": [" + purposes + "]}}");
        } catch (java.io.IOException e) {
            throw new java.io.UncheckedIOException(e);
        }
    }

    @Test
    void ruling2_aProposalWithAFieldMore_onlyTheProposingPurposesField1() {
        PlutusData proposal = PlutusData.constr(0, PlutusData.integer(0), PlutusData.constr(0, CRED), PlutusData.constr(6));
        PlutusData ctx = withPurpose(context(), PlutusData.constr(5, PlutusData.integer(0), proposal), PlutusData.integer(5), null);
        RawArm arm = purposeArm(ctx, unitHandler("propose", 0));
        assertEquals("propose0", arm.word());
        assertEquals("4", AikenLeg.refuseMoreClass(extra(ctx, "script info (purpose 5): field 1 with a field more"), ctx, arm).klass());
        assertNull(AikenLeg.refuseMoreClass(extra(ctx, "script info (purpose 5) with a field more"), ctx, arm));
        // On a certify arm, the same edit's text never matches (purpose 5 is no Publishing).
        RawArm certArm = new RawArm("certify0", List.of(), List.of(), null, false, false, false, null, -1);
        assertNull(AikenLeg.refuseMoreClass(extra(ctx, "script info (purpose 5): field 1 with a field more"), ctx, certArm));
    }

    @Test
    void ruling3_anActionIdWithAFieldMore_onlyTheVotingVotersEntry_resolvedByValue() {
        PlutusData me = PlutusData.constr(1, PlutusData.bytes(OWN)), other = PlutusData.constr(1, PlutusData.bytes(OTHER_POLICY));
        PlutusData action = PlutusData.constr(0, PlutusData.bytes(StateHarness.fill(32, 0x44)), PlutusData.integer(0));
        PlutusData yes = PlutusData.constr(1);
        // The voting voter second in the votes map (the map's order), the other voter first: the position is found by value.
        PlutusData votes = new PlutusData.MapData(List.of(new PlutusData.Pair(other, new PlutusData.MapData(List.of(new PlutusData.Pair(action, yes)))),
                new PlutusData.Pair(me, new PlutusData.MapData(List.of(new PlutusData.Pair(action, yes))))));
        PlutusData ctx = withPurpose(context(), PlutusData.constr(4, me), PlutusData.integer(5), votes);
        RawArm arm = purposeArm(ctx, unitHandler("vote", 0));
        assertEquals("vote0", arm.word());
        assertEquals("4", AikenLeg.refuseMoreClass(extra(ctx, "voter 1's action id 0 with a field more"), ctx, arm).klass());
        assertNull(AikenLeg.refuseMoreClass(extra(ctx, "voter 0's action id 0 with a field more"), ctx, arm), "another voter's entry");
        assertNull(AikenLeg.refuseMoreClass(extra(ctx, "voter 1 with a field more"), ctx, arm), "the voter itself: no position");
    }

    @Test
    void c214_eachOfTheVotersVotes_withAFieldMoreOrAnUnknownConstructor_aLaterDuplicateToo_onlyTheVotingVoter() {
        // #253 r6 C214 (the coordinator's ruling; D12 class 4 at ADR-0026 line ~577): each vote of the voter the Voting
        // purpose names (by value), with a field more or under an unknown constructor, and a later (duplicate-id) entry's
        // vote (V111). Another voter's votes and a vote edit on a non-voting handler are no position.
        PlutusData me = PlutusData.constr(1, PlutusData.bytes(OWN)), other = PlutusData.constr(1, PlutusData.bytes(OTHER_POLICY));
        PlutusData a0 = PlutusData.constr(0, PlutusData.bytes(StateHarness.fill(32, 0x44)), PlutusData.integer(0));
        PlutusData a1 = PlutusData.constr(0, PlutusData.bytes(StateHarness.fill(32, 0x45)), PlutusData.integer(1));
        PlutusData yes = PlutusData.constr(1), no = PlutusData.constr(0);
        PlutusData mine = new PlutusData.MapData(List.of(new PlutusData.Pair(a0, yes), new PlutusData.Pair(a1, no)));
        PlutusData votes = new PlutusData.MapData(List.of(new PlutusData.Pair(other, new PlutusData.MapData(List.of(new PlutusData.Pair(a0, yes)))),
                new PlutusData.Pair(me, mine)));
        PlutusData ctx = withPurpose(context(), PlutusData.constr(4, me), PlutusData.integer(5), votes);
        RawArm arm = purposeArm(ctx, unitHandler("vote", 0));
        assertEquals("vote0", arm.word());
        for (int j = 0; j < 2; j++) {
            for (String shape : List.of("voter 1's vote %d with a field more", "voter 1's vote %d under an unknown constructor 3",
                    "voter 1's action id %d repeated after it, its vote with a field more",
                    "voter 1's action id %d repeated after it, its vote under an unknown constructor 3")) {
                String name = String.format(java.util.Locale.ROOT, shape, j);
                var v = extra(ctx, name);
                var c = AikenLeg.refuseMoreClass(v, ctx, arm);
                assertNotNull(c, name);
                assertEquals("4", c.klass(), name);
                // The edit changes exactly the voter's inner map: that vote (or a later entry under its id), nothing else.
                var edited = (PlutusData.ConstrData) v.edit().apply(ctx, k -> k);
                var ev = (PlutusData.MapData) ((PlutusData.ConstrData) edited.fields().get(0)).fields().get(12);
                assertEquals(((PlutusData.MapData) votes).entries().get(0), ev.entries().get(0), name + ": the other voter's entry unchanged");
                assertTrue(org.julclang.state.testkit.RawTranslation.same(ev.entries().get(1).key(), me), name);
                var inner = (PlutusData.MapData) ev.entries().get(1).value();
                if (name.contains("repeated after it")) {
                    // The duplicate follows the original, which keeps its well-typed vote (first-match readers see it first).
                    assertEquals(3, inner.entries().size(), name);
                    int first = -1, later = -1;
                    for (int k = 0; k < inner.entries().size(); k++) {
                        if (!org.julclang.state.testkit.RawTranslation.same(inner.entries().get(k).key(), j == 0 ? a0 : a1)) continue;
                        if (first < 0) first = k; else later = k;
                    }
                    assertTrue(first >= 0 && later > first, name + ": a later entry under the same id");
                    assertEquals(((PlutusData.MapData) mine).entries().get(j).value(), inner.entries().get(first).value(), name);
                } else {
                    assertEquals(2, inner.entries().size(), name);
                    assertNotEquals(((PlutusData.MapData) mine).entries().get(j).value(), inner.entries().get(j).value(), name);
                    assertEquals(((PlutusData.MapData) mine).entries().get(1 - j), inner.entries().get(1 - j), name + ": the other vote unchanged");
                }
            }
        }
        // Another voter's vote (each shape): not admitted (unclassified, the gate fails on a difference).
        for (String name : List.of("voter 0's vote 0 with a field more", "voter 0's vote 0 under an unknown constructor 3",
                "voter 0's action id 0 repeated after it, its vote with a field more", "voter 0's action id 0 repeated after it, its vote under an unknown constructor 3")) {
            assertNull(AikenLeg.refuseMoreClass(extra(ctx, name), ctx, arm), "another voter's vote: " + name);
        }
        // A vote edit on a non-voting handler (a certify arm, a withdraw arm): not admitted.
        RawArm certify = new RawArm("certify0", List.of(), List.of(), null, false, false, false, null, -1);
        RawArm withdraw = new RawArm("withdraw0", List.of(), List.of(), null, false, false, false, null, -1);
        for (RawArm off : List.of(certify, withdraw)) {
            assertNull(AikenLeg.refuseMoreClass(extra(ctx, "voter 1's vote 0 with a field more"), ctx, off), off.word());
            assertNull(AikenLeg.refuseMoreClass(extra(ctx, "voter 1's action id 0 repeated after it, its vote with a field more"), ctx, off), off.word());
        }
        // The nested coverage gate: every shape of every vote of the voting voter, paired; one missing is named.
        var all = new java.util.HashSet<String>();
        for (var v : org.julclang.state.testkit.RawContextsExtra.variants(ctx)) all.add(v.list() + ": " + v.name());
        assertEquals(List.of(), AikenLeg.voteCoverage(ctx, arm, all));
        all.remove("votes: voter 1's vote 1 under an unknown constructor 3");
        assertEquals(List.of("votes: voter 1's vote 1 under an unknown constructor 3"), AikenLeg.voteCoverage(ctx, arm, all));
        assertEquals(List.of(), AikenLeg.voteCoverage(ctx, certify, java.util.Set.of()), "off a vote arm: no requirement");
    }

    /** A spend of an object (its Holding) or the instance ({@code name}, quantity {@code q}); the continuing output's datum {@code out}. */
    static PlutusData ownSpend(byte[] name, BigInteger q, PlutusData out) {
        var ref = new TxOutRef(new TxId(StateHarness.fill(32, 0x05)), BigInteger.ZERO);
        PlutusData datum = PlutusData.constr(0, PlutusData.bytes(ID), PlutusData.integer(7));
        Address at = new Address(new Credential.ScriptCredential(new ScriptHash(OWN)), Optional.empty());
        Value v = Value.lovelace(BigInteger.valueOf(2_000_000)).merge(Value.singleton(new PolicyId(OWN), new TokenName(name), q));
        TxOut spent = new TxOut(at, v, new OutputDatum.OutputDatumInline(datum), Optional.empty());
        return ScriptContextTestBuilder.spending(ref, datum).redeemer(PlutusData.constr(0))
                .input(new TxInInfo(new TxOutRef(new TxId(StateHarness.fill(32, 0x01)), BigInteger.ZERO),
                        new TxOut(new Address(new Credential.PubKeyCredential(new org.julclang.ledger.PubKeyHash(StateHarness.fill(28, 0x0A))), Optional.empty()),
                                Value.lovelace(BigInteger.valueOf(5_000_000)), new OutputDatum.OutputDatumInline(datum), Optional.empty())))
                .input(new TxInInfo(ref, spent))
                .output(new TxOut(at, v, new OutputDatum.OutputDatumInline(out), Optional.empty())).buildPlutusData();
    }

    @Test
    void ruling4_theResolvedDatumsInnerConstructor_onlyAtTheSpentOwnStateOrHolding() {
        byte[] object = new byte[29];
        object[0] = 0x4F;
        PlutusData next = PlutusData.constr(0, PlutusData.bytes(ID), PlutusData.integer(8));
        RawArm arm = new RawArm("spend0", List.of(), List.of(), null, false, false, false, null, -1).withSpent("own state", -1);
        // The spent input is input 1 (a wallet's input 0 holds an equal datum). The family leaves it (#253 r5: the spent datum
        // and the continuing output's only); an edit retagging it too (the retired every-equal family's) is no position.
        for (byte[] name : List.of(object, ID)) {
            PlutusData ctx = ownSpend(name, BigInteger.ONE, next);
            String kind = name.length == 32 ? "own state" : "Holding";
            assertNotNull(AikenLeg.refuseMoreClass(extra(ctx, "inputs 1: resolved datum inner constructor 1"), ctx, arm.withSpent(kind, -1)), kind);
            assertNull(AikenLeg.refuseMoreClass(everyEqual(1, 1), ctx, arm.withSpent(kind, -1)), kind + ": an equal datum elsewhere retagged too");
            // #253 r7 C-kind: on an arm of the other kind, no position.
            assertNull(AikenLeg.refuseMoreClass(extra(ctx, "inputs 1: resolved datum inner constructor 1"), ctx,
                    arm.withSpent(name.length == 32 ? "Holding" : "own state", -1)), kind + " on an arm of the other kind");
        }
        // Without the equal datum elsewhere: the spent input's datum and the script info's datum only.
        for (byte[] name : List.of(object, ID)) {
            PlutusData ctx = withoutWalletDatum(ownSpend(name, BigInteger.ONE, next));
            var c = AikenLeg.refuseMoreClass(extra(ctx, "inputs 1: resolved datum inner constructor 1"), ctx,
                    arm.withSpent(name.length == 32 ? "own state" : "Holding", -1));
            assertNotNull(c, name.length + " bytes");
            assertEquals("2", c.klass());
            assertTrue(c.description().contains(name.length == 32 ? "own state" : "Holding"), c.description());
        }
        // The token with quantity 2, an intent's token, or the continuing output holding the same datum: no position.
        assertNull(AikenLeg.refuseMoreClass(extra(withoutWalletDatum(ownSpend(ID, BigInteger.TWO, next)), "inputs 1: resolved datum inner constructor 1"),
                withoutWalletDatum(ownSpend(ID, BigInteger.TWO, next)), arm));
        byte[] intent = new byte[29];
        intent[0] = 0x49;
        PlutusData ic = withoutWalletDatum(ownSpend(intent, BigInteger.ONE, next));
        assertNull(AikenLeg.refuseMoreClass(extra(ic, "inputs 1: resolved datum inner constructor 1"), ic, arm), "an intent's datum");
        PlutusData same = withoutWalletDatum(ownSpend(ID, BigInteger.ONE, PlutusData.constr(0, PlutusData.bytes(ID), PlutusData.integer(7))));
        assertNull(AikenLeg.refuseMoreClass(extra(same, "inputs 1: resolved datum inner constructor 1"), same, arm), "the continuing output's equal datum");
    }

    /** {@code ctx} with input 0's datum removed (no datum). */
    static PlutusData withoutWalletDatum(PlutusData ctx) {
        var sc = (PlutusData.ConstrData) ctx;
        var info = (PlutusData.ConstrData) sc.fields().get(0);
        var ins = new java.util.ArrayList<>(((PlutusData.ListData) info.fields().get(0)).items());
        var in = (PlutusData.ConstrData) ins.get(0);
        var o = (PlutusData.ConstrData) in.fields().get(1);
        var of = new java.util.ArrayList<>(o.fields());
        of.set(2, PlutusData.constr(0));
        ins.set(0, new PlutusData.ConstrData(0, List.of(in.fields().get(0), new PlutusData.ConstrData(0, of))));
        var fs = new java.util.ArrayList<>(info.fields());
        fs.set(0, new PlutusData.ListData(ins));
        return new PlutusData.ConstrData(0, List.of(new PlutusData.ConstrData(0, fs), sc.fields().get(1), sc.fields().get(2)));
    }

    /** A spend of {@code v} at the own script (input 1, a wallet's input 0 without a datum), continuing {@code v} with {@code out}. */
    static PlutusData ownSpendHolding(Value v, PlutusData out) {
        var ref = new TxOutRef(new TxId(StateHarness.fill(32, 0x05)), BigInteger.ZERO);
        PlutusData datum = PlutusData.constr(0, PlutusData.bytes(ID), PlutusData.integer(7));
        Address at = new Address(new Credential.ScriptCredential(new ScriptHash(OWN)), Optional.empty());
        TxOut spent = new TxOut(at, v, new OutputDatum.OutputDatumInline(datum), Optional.empty());
        return withoutWalletDatum(ScriptContextTestBuilder.spending(ref, datum).redeemer(PlutusData.constr(0))
                .input(new TxInInfo(new TxOutRef(new TxId(StateHarness.fill(32, 0x01)), BigInteger.ZERO),
                        new TxOut(new Address(new Credential.PubKeyCredential(new org.julclang.ledger.PubKeyHash(StateHarness.fill(28, 0x0A))), Optional.empty()),
                                Value.lovelace(BigInteger.valueOf(5_000_000)), new OutputDatum.OutputDatumInline(datum), Optional.empty())))
                .input(new TxInInfo(ref, spent))
                .output(new TxOut(at, v, new OutputDatum.OutputDatumInline(out), Optional.empty())).buildPlutusData());
    }

    static Value own(byte[] name, long q) {
        return Value.singleton(new PolicyId(OWN), new TokenName(name), BigInteger.valueOf(q));
    }

    static byte[] named(int length, int first) {
        byte[] b = new byte[length];
        b[0] = (byte) first;
        return b;
    }

    @Test
    void rulingA_theInstanceBesideTheContractsFungibleTokens_isTheOwnState_noOtherReservedKind() {
        PlutusData next = PlutusData.constr(0, PlutusData.bytes(ID), PlutusData.integer(8));
        RawArm arm = new RawArm("spend1", List.of(), List.of(), null, false, false, false, null, -1).withSpent("own state", -1);
        String name = "inputs 1: resolved datum inner constructor 1";
        Value lovelace = Value.lovelace(BigInteger.valueOf(2_000_000));
        // Positive: the instance plus a fungible token (4 bytes, quantity 10), on a contract with a fungible kind.
        PlutusData gold = ownSpendHolding(lovelace.merge(own(ID, 1)).merge(own("GOLD".getBytes(), 10)), next);
        var fungible = new org.julclang.state.testkit.LedgerShape.Mintable(false, false, false, true);
        var keyedFungible = new org.julclang.state.testkit.LedgerShape.Mintable(false, false, true, true);
        var c = AikenLeg.refuseMoreClass(extra(gold, name), gold, arm, fungible);
        assertNotNull(c);
        assertEquals("2", c.klass());
        assertTrue(c.description().contains("own state"), c.description());
        // The same without a fungible kind (no ByAction): no position.
        assertNull(AikenLeg.refuseMoreClass(extra(gold, name), gold, arm, org.julclang.state.testkit.LedgerShape.Mintable.NONE), "no fungible kind");
        assertNull(AikenLeg.refuseMoreClass(extra(gold, name), gold, arm), "the default: no fungible kind");
        // Negative: a second 32-byte token; an object (0x4F) or intent (0x49) token beside the instance; a keyed (0x4B)
        // token in a contract with a keyed type (#245 r8 C237: reserved there only).
        for (byte[] other : List.of(StateHarness.fill(32, 0x77), named(29, 0x4F), named(29, 0x49), named(29, 0x4B))) {
            PlutusData ctx = ownSpendHolding(lovelace.merge(own(ID, 1)).merge(own(other, 1)), next);
            assertNull(AikenLeg.refuseMoreClass(extra(ctx, name), ctx, arm, keyedFungible), other.length + " bytes, 0x" + Integer.toHexString(other[0] & 0xff));
            if (other[0] != 0x4B) {
                assertNull(AikenLeg.refuseMoreClass(extra(ctx, name), ctx, arm, fungible), other.length + " bytes, 0x" + Integer.toHexString(other[0] & 0xff));
            }
        }
        // #245 r8 C237: a 0x4B name beside the instance is a fungible kind's in a contract without a keyed type.
        PlutusData k4b = ownSpendHolding(lovelace.merge(own(ID, 1)).merge(own(named(29, 0x4B), 1)), next);
        assertEquals("2", AikenLeg.refuseMoreClass(extra(k4b, name), k4b, arm, fungible).klass(), "a fungible 0x4B name");
        // An object token beside a fungible token: the extension is the instance's only.
        PlutusData obj = ownSpendHolding(lovelace.merge(own(named(29, 0x4F), 1)).merge(own("GOLD".getBytes(), 10)), next);
        assertNull(AikenLeg.refuseMoreClass(extra(obj, name), obj, arm, fungible), "an object beside a fungible token");
    }

    @Test
    void rulingB_theRetagCarriedIntoTheResolvedContinuingOutput_atTheSamePath_only() {
        PlutusData spentDatum = PlutusData.constr(0, PlutusData.bytes(ID), PlutusData.integer(7));
        Value v = Value.lovelace(BigInteger.valueOf(2_000_000)).merge(own(ID, 1));
        PlutusData carried = ownSpendHolding(v, spentDatum);   // the continuing output's datum is the spent one
        String name = "inputs 1: resolved datum inner constructor 1";
        RawArm continuing = new RawArm("spend0", List.of(), List.of(), null, false, false, false, null, 0).withSpent("own state", -1);
        var c = AikenLeg.refuseMoreClass(extra(carried, name), carried, continuing);
        assertNotNull(c, "the continuing output (index 0) retagged alike");
        assertEquals("2", c.klass());
        assertTrue(c.description().contains("carried into the continuing output"), c.description());
        // The arm resolves no continuing output, or another index: no position.
        assertNull(AikenLeg.refuseMoreClass(extra(carried, name), carried, new RawArm("spend0", List.of(), List.of(), null, false, false, false, null, -1).withSpent("own state", -1)));
        assertNull(AikenLeg.refuseMoreClass(extra(carried, name), carried, new RawArm("spend0", List.of(), List.of(), null, false, false, false, null, 1).withSpent("own state", -1)));
        // The equal datum inside the continuing output's datum (another path): the family leaves it (the spent datum only,
        // no carry); an edit retagging it there is no position.
        PlutusData nested = ownSpendHolding(v, PlutusData.constr(0, spentDatum));
        var n = AikenLeg.refuseMoreClass(extra(nested, name), nested, continuing);
        assertNotNull(n);
        assertFalse(n.description().contains("carried"), n.description());
        assertNull(AikenLeg.refuseMoreClass(everyEqual(1, 1), nested, continuing), "the retag at another path");
        // The equal datum at a wallet's input too: the family leaves it; an edit retagging it is no position.
        PlutusData wallet = ownSpend(ID, BigInteger.ONE, spentDatum);
        var wc = AikenLeg.refuseMoreClass(extra(wallet, name), wallet, continuing);
        assertNotNull(wc);
        assertTrue(wc.description().contains("carried"), wc.description());
        assertNull(AikenLeg.refuseMoreClass(everyEqual(1, 1), wallet, continuing), "an equal datum at another input");
        // The input-only variant: the spent input's datum (and the script info's) only, with or without a continuing output.
        String only = name + " (the spent input and its datum argument)";
        var o = AikenLeg.refuseMoreClass(extra(carried, only), carried, continuing);
        assertNotNull(o);
        assertFalse(o.description().contains("carried"), o.description());
        PlutusData edited = extra(wallet, only).edit().apply(wallet, k -> k);
        var ins = ((PlutusData.ListData) ((PlutusData.ConstrData) ((PlutusData.ConstrData) edited).fields().get(0)).fields().get(0)).items();
        var base = ((PlutusData.ListData) ((PlutusData.ConstrData) ((PlutusData.ConstrData) wallet).fields().get(0)).fields().get(0)).items();
        assertEquals(base.get(0), ins.get(0), "the wallet's equal datum is left");
        assertNotNull(AikenLeg.refuseMoreClass(extra(wallet, only), wallet, continuing), "the spent input and its datum argument: class 2");
    }

    /** The retired every-equal family's edit (#253 r5), under the family's name: for the classifier's negative positions. */
    static RawContexts.Variant everyEqual(int at, int tag) {
        return new RawContexts.Variant("inputs", "inputs " + at + ": resolved datum inner constructor " + tag,
                (c, k) -> org.julclang.state.testkit.RawContextsExtra.everyEqualRetagged(c, at, tag));
    }

    // #253 r7 C-kind (the legs' half): the own state's class-2 position, through AikenLeg's refuse-more position and its
    // ill-typed vectors' position, only where the spent input's token kind is the arm's own kind (RawKindCases).
    static final java.nio.file.Path KIND_DIR = java.nio.file.Path.of("../julc-state-testkit/src/test/resources/raw-kind");

    @Test
    void cKind_theLegsOwnStatePosition_onlyWhereTheTokenKindIsTheArmsOwn() {
        var d = org.julclang.state.testkit.RawKindCases.descriptions(KIND_DIR);
        var refuseMore = org.julclang.state.testkit.RawKindCases.mismatches(d, (c, x) -> {
            var arm = org.julclang.state.testkit.RawArm.of(x, null, c.context(), null);
            var p = AikenLeg.refuseMoreClass(c.variant(), c.context(), arm, org.julclang.state.testkit.LedgerShape.Mintable.of(x));
            return p == null ? null : p.description();
        });
        var illTyped = org.julclang.state.testkit.RawKindCases.mismatches(d, (c, x) -> {
            var arm = org.julclang.state.testkit.RawArm.of(x, null, c.context(), null);
            var p = AikenLeg.illTypedPosition("spent datum " + c.variant().name(), c.context(), c.variant().edit().apply(c.context(), k -> k),
                    arm, org.julclang.state.testkit.LedgerShape.Mintable.of(x));
            return p == null ? null : p.description();
        }, org.julclang.state.testkit.RawKindCases.SPENT_INPUT);
        assertTrue(refuseMore.isEmpty() && illTyped.isEmpty(), "refuse-more:\n" + String.join("\n", refuseMore) + "\nill-typed:\n" + String.join("\n", illTyped));
    }

    /** The descriptions RawKindCases is judged on are the JuLC build's (examples:dsl), not stale copies. */
    @Test
    void cKind_theCopiedDescriptions_areTheBuildsOwn() throws Exception {
        var m = new com.fasterxml.jackson.databind.ObjectMapper();
        for (String c : java.util.List.of("Bank", "Counter2", "Coins", "Guild", "Keys", "Pool")) {
            var built = java.nio.file.Path.of("../examples/dsl/build/classes/java/main/META-INF/joust/org.julclang.state.examples.dsl." + c + ".json");
            assertEquals(m.readTree(built.toFile()), m.readTree(KIND_DIR.resolve(c + ".json").toFile()),
                    c + ": julc-state-testkit/src/test/resources/raw-kind/" + c + ".json is stale; copy it from " + built);
        }
    }

    // #253 r7 C334/C335 (the pinned replay's rule-8 vectors): the arms are the descriptions' (independent of the
    // evaluations); a base is one the four-way leg edited; only its eligible paired edits are vectors, each verified.
    static final org.julclang.core.Program ACCEPTS = org.julclang.core.text.UplcParser.parseProgram("(program 1.1.0 (lam ctx (con unit ())))");

    static java.util.function.BiFunction<AikenLeg.StakedEvaluation, PlutusData, String> digestId() {
        return (b, edited) -> org.julclang.state.testkit.DataKey.digest(edited);
    }

    /** The base's edits (RawContexts, RawContextsExtra) as the four-way leg would carry them: every one but the first, accepted. */
    static List<Map<String, Object>> inventoryOf(PlutusData base) {
        var variants = new java.util.ArrayList<>(RawContexts.variants(base));
        variants.addAll(org.julclang.state.testkit.RawContextsExtra.variants(base));
        var out = new java.util.ArrayList<Map<String, Object>>();
        for (var v : variants.subList(1, variants.size())) {
            PlutusData e = v.edit().apply(base, k -> k);
            if (org.julclang.state.testkit.RawTranslation.same(e, base)) continue;
            var x = new java.util.LinkedHashMap<String, Object>();
            x.put("edit", v.list() + ": " + v.name());
            x.put("id", org.julclang.state.testkit.DataKey.digest(e));
            x.put("accepted", true);
            x.put("traces", List.of());
            out.add(x);
        }
        return out;
    }

    /**
     * #253 r8 C346: {@code eligible} as a complete export of {@code base}: every variant it does not list excluded (as
     * refuse-more), counted so (the accounting identity holds).
     */
    static AikenLeg.RawInventory complete(PlutusData base, byte[] policy, List<Map<String, Object>> eligible) {
        var left = new java.util.HashMap<String, Integer>();
        for (var v : RawContexts.variants(base)) left.merge(v.list() + ": " + v.name(), 1, Integer::sum);
        for (var v : org.julclang.state.testkit.RawContextsExtra.variants(base)) left.merge(v.list() + ": " + v.name(), 1, Integer::sum);
        for (var x : eligible) left.merge((String) x.get("edit"), -1, Integer::sum);
        var excluded = new java.util.ArrayList<Map<String, Object>>();
        left.forEach((n, c) -> {
            for (int i = 0; i < c; i++) excluded.add(Map.of("edit", n, "kind", "refuse-more"));
        });
        return new AikenLeg.RawInventory(base, policy, eligible, Map.of("unpaired", 0, "untranslated", 0, "vacuous", 0, "refuse-more", excluded.size()),
                Set.of(), excluded);
    }

    /**
     * #253 r8 C346 (Codex's regression, here on a synthetic base; AikenLegM3NativeTest on the real largest inventory): an
     * inventory cut to its first entry, its exclusions unchanged, is an unexplained omission and breaks the accounting
     * identity; a complete one reconciles; an excluded edit of another kind, a count unlike its list, and unpaired names
     * unlike the excluded unpaired edits are problems.
     */
    @Test
    void c346_aPartiallyLostInventory_failsTheReconciliation() {
        PlutusData ctx = ownSpend(ID, BigInteger.ONE, PlutusData.constr(0, PlutusData.bytes(ID), PlutusData.integer(8)));
        var variants = new java.util.ArrayList<>(RawContexts.variants(ctx));
        variants.addAll(org.julclang.state.testkit.RawContextsExtra.variants(ctx));
        var full = complete(ctx, OWN, inventoryOf(ctx));
        assertEquals(List.of(), AikenLeg.reconcile("X", variants, full));
        var cut = new AikenLeg.RawInventory(ctx, OWN, full.eligible().subList(0, 1), full.left(), full.unpaired(), full.excluded());
        var p = AikenLeg.reconcile("X", variants, cut);
        assertTrue(p.stream().anyMatch(x -> x.contains("unexplained omission")) && p.stream().anyMatch(x -> x.contains("accounting identity")), p.toString());
        var odd = new java.util.ArrayList<>(full.excluded());
        odd.set(0, Map.of("edit", (String) odd.get(0).get("edit"), "kind", "other"));
        assertFalse(AikenLeg.reconcile("X", variants, new AikenLeg.RawInventory(ctx, OWN, full.eligible(), full.left(), Set.of(), odd)).isEmpty(), "an unknown kind");
        var more = new java.util.HashMap<>(full.left());
        more.merge("vacuous", 1, Integer::sum);
        assertFalse(AikenLeg.reconcile("X", variants, new AikenLeg.RawInventory(ctx, OWN, full.eligible(), more, Set.of(), full.excluded())).isEmpty(), "a count unlike its list");
        assertFalse(AikenLeg.reconcile("X", variants, new AikenLeg.RawInventory(ctx, OWN, full.eligible(), full.left(), Set.of("inputs: x"), full.excluded())).isEmpty(),
                "unpaired names unlike the excluded unpaired edits");
        assertFalse(AikenLeg.reconcile("X", variants, new AikenLeg.RawInventory(ctx, OWN, full.eligible(), full.left(), Set.of(), null)).isEmpty(), "no excluded inventory");
    }

    /** The replay of {@code inventory} made on the native bases themselves (the JuLC base is the native one, one hash: OWN). */
    static AikenLeg.RawVectors vectors(List<AikenLeg.StakedEvaluation> evals, Map<String, List<Map<String, Object>>> inventory, Set<String> julcAccepted,
                                       Set<String> untranslated, java.util.SortedSet<String> expected) {
        var sources = new java.util.HashMap<String, AikenLeg.RawInventory>();
        for (var e : evals) if (inventory.containsKey(e.at())) sources.put(e.at(), complete(e.context(), OWN, inventory.get(e.at())));
        return AikenLeg.rawVectors(evals, sources, julcAccepted, untranslated, e -> ACCEPTS, expected, a -> a, e -> OWN, digestId());
    }

    @Test
    void c334_onlyTheFourWayLegsEligiblePairedEdits_areVectors_eachVerified() {
        PlutusData ctx = ownSpend(ID, BigInteger.ONE, PlutusData.constr(0, PlutusData.bytes(ID), PlutusData.integer(8)));
        var b = new AikenLeg.StakedEvaluation("t", 3, "X", "SPEND", null, ctx, true, List.of());
        String arm = AikenLeg.arm("X", "SPEND", ctx);
        var expected = new java.util.TreeSet<>(Set.of(arm));
        var inv = inventoryOf(ctx);
        var r = vectors(List.of(b), Map.of(b.at(), inv), Set.of(b.at()), Set.of(), expected);
        assertEquals(List.of(), r.problems());
        assertEquals(inv.size(), r.vectors().size(), "every eligible edit, and nothing else");
        assertEquals(Map.of(arm, inv.size()), r.perArm());
        assertTrue(r.excluded() >= 1, "the edit the inventory leaves out (unpaired, refuse-more, ...) is no vector");
        // A vector id that is not the four-way leg's (an order-dependent edit, say): a problem.
        var wrongId = new java.util.ArrayList<>(inv);
        var w = new java.util.LinkedHashMap<>(wrongId.get(0));
        w.put("id", "0".repeat(64));
        wrongId.set(0, w);
        assertTrue(vectors(List.of(b), Map.of(b.at(), wrongId), Set.of(b.at()), Set.of(), expected).problems().stream()
                .anyMatch(x -> x.contains("not the four-way leg's paired one")));
        // An outcome that is not the four-way leg's Aiken outcome: a problem.
        var wrongOutcome = new java.util.ArrayList<>(inv);
        var o = new java.util.LinkedHashMap<>(wrongOutcome.get(0));
        o.put("traces", List.of("check: other"));
        wrongOutcome.set(0, o);
        assertTrue(vectors(List.of(b), Map.of(b.at(), wrongOutcome), Set.of(b.at()), Set.of(), expected).problems().stream()
                .anyMatch(x -> x.contains("is not the four-way leg's Aiken outcome")));
        // An eligible edit the native base does not produce: a problem.
        var extra = new java.util.ArrayList<>(inv);
        var e = new java.util.LinkedHashMap<>(inv.get(0));
        e.put("edit", "inputs: no such edit");
        extra.add(e);
        assertTrue(vectors(List.of(b), Map.of(b.at(), extra), Set.of(b.at()), Set.of(), expected).problems().stream()
                .anyMatch(x -> x.contains("no variant of the JuLC base makes")));
        // No eligible edit at all: a problem (a positive count per arm).
        assertTrue(vectors(List.of(b), Map.of(b.at(), List.of()), Set.of(b.at()), Set.of(), expected).problems().stream()
                .anyMatch(x -> x.contains("no eligible paired vector")));
        // A base the four-way leg did not edit, one the JuLC run refused, or one it left untranslated: no base.
        assertFalse(vectors(List.of(b), Map.of(), Set.of(b.at()), Set.of(), expected).problems().isEmpty(), "not edited by the four-way leg");
        assertFalse(vectors(List.of(b), Map.of(b.at(), inv), Set.of(), Set.of(), expected).problems().isEmpty(), "not jointly accepted");
        assertFalse(vectors(List.of(b), Map.of(b.at(), inv), Set.of(b.at()), Set.of(b.at()), expected).problems().isEmpty(), "untranslated");
    }

    /**
     * #253 r7 C334 (the r7m2 failure): the four-way leg makes its edits from the JuLC base's variants (named with the JuLC
     * build's short key, a map numbered in the order the JuLC hash sorts), the native base is the Aiken build's. Its own
     * variants named none of the inventory's edits; the replay makes each eligible edit as the leg made its Aiken edit:
     * the JuLC base's variant applied to the native base under the hash's renaming, each verified by its vector id.
     */
    @Test
    void c334_theEligibleEdits_areMadeOnTheNativeBase_asTheFourWayLegMadeItsAikenEdits() {
        PlutusData jc = ownSpend(ID, BigInteger.ONE, PlutusData.constr(0, PlutusData.bytes(ID), PlutusData.integer(8)));
        byte[] aiken = StateHarness.fill(28, 0xE7);
        PlutusData ac = org.julclang.state.testkit.RawTranslation.translated(jc, OWN, aiken);
        var b = new AikenLeg.StakedEvaluation("t", 3, "X", "SPEND", null, ac, true, List.of());
        String arm = AikenLeg.arm("X", "SPEND", ac);
        var jv = new java.util.ArrayList<>(RawContexts.variants(jc));
        jv.addAll(org.julclang.state.testkit.RawContextsExtra.variants(jc));
        var nativeNames = new java.util.HashSet<String>();
        for (var v : RawContexts.variants(ac)) nativeNames.add(v.list() + ": " + v.name());
        for (var v : org.julclang.state.testkit.RawContextsExtra.variants(ac)) nativeNames.add(v.list() + ": " + v.name());
        var rename = RawContexts.renaming(OWN, aiken);
        var inv = new java.util.ArrayList<Map<String, Object>>();
        int renamed = 0;
        for (var v : jv.subList(1, jv.size())) {
            PlutusData e = v.edit().apply(ac, rename);   // the four-way leg's Aiken edit
            if (org.julclang.state.testkit.RawTranslation.same(e, ac)) continue;
            String name = v.list() + ": " + v.name();
            if (!nativeNames.contains(name)) renamed++;
            var x = new java.util.LinkedHashMap<String, Object>();
            x.put("edit", name);
            x.put("id", org.julclang.state.testkit.DataKey.digest(e));
            x.put("accepted", true);
            x.put("traces", List.of());
            inv.add(x);
        }
        assertTrue(renamed > 0, "some names carry the JuLC policy's short key (d0d0d0d0\u2026), which the native base's variants never name");
        var expected = new java.util.TreeSet<>(Set.of(arm));
        var source = Map.of(b.at(), complete(jc, OWN, inv));
        var r = AikenLeg.rawVectors(List.of(b), source, Set.of(b.at()), Set.of(), e -> ACCEPTS, expected, a -> a, e -> aiken, digestId());
        assertEquals(List.of(), r.problems());
        assertEquals(inv.size(), r.vectors().size(), "every eligible edit, each once");
        assertTrue(r.excluded() >= 1, "the variant the inventory leaves out is no vector");
        // The native base's own variants (the r7m2 replay): not the inventory's edits.
        var own = AikenLeg.rawVectors(List.of(b), Map.of(b.at(), complete(ac, aiken, inv)), Set.of(b.at()), Set.of(), e -> ACCEPTS,
                expected, a -> a, e -> aiken, digestId());
        assertFalse(own.problems().isEmpty(), "named and made on the native base, the inventory is not reproduced");
        // The JuLC hash not renamed to the native base's: no entry's id is reproduced.
        var unrenamed = AikenLeg.rawVectors(List.of(b), source, Set.of(b.at()), Set.of(), e -> ACCEPTS, expected, a -> a, e -> OWN, digestId());
        assertFalse(unrenamed.problems().isEmpty(), "the edits under the wrong hash are not the four-way leg's");
        // An edit the leg found unpaired (order-dependent) never in the inventory: a problem if it is.
        String first = (String) inv.get(0).get("edit");
        var unpaired = AikenLeg.rawVectors(List.of(b), Map.of(b.at(), new AikenLeg.RawInventory(jc, OWN, inv, Map.of("unpaired", 1), Set.of(first), List.of())),
                Set.of(b.at()), Set.of(), e -> ACCEPTS, expected, a -> a, e -> aiken, digestId());
        assertTrue(unpaired.problems().stream().anyMatch(x -> x.contains("found unpaired is in its inventory")), unpaired.problems().toString());
        assertEquals(Map.of("unpaired", 1), unpaired.left());
        // An entry listed twice: made once; the second is a problem.
        var twice = new java.util.ArrayList<>(inv);
        twice.add(inv.get(0));
        assertTrue(AikenLeg.rawVectors(List.of(b), Map.of(b.at(), complete(jc, OWN, twice)), Set.of(b.at()), Set.of(), e -> ACCEPTS,
                expected, a -> a, e -> aiken, digestId()).problems().stream().anyMatch(x -> x.contains("no variant of the JuLC base makes")));
    }

    @Test
    void c335_theArmsAreTheDescriptions_aMissingDescribedArmIsAProblem_anUndescribedRefusedOneIsListed() {
        PlutusData ctx = PlutusData.constr(0, PlutusData.constr(0), PlutusData.constr(1, PlutusData.integer(74)), PlutusData.constr(2));
        var refused = new AikenLeg.StakedEvaluation("t", 0, "X", "WITHDRAW", null, ctx, false, List.of());
        // Codex's case: the description names WITHDRAW #0, the only evaluation is the refused WITHDRAW #1.
        var r = vectors(List.of(refused), Map.of(), Set.of(), Set.of(), new java.util.TreeSet<>(Set.of("X WITHDRAW #0")));
        assertEquals(List.of("X WITHDRAW #1"), r.undescribed());
        assertEquals(1, r.problems().size(), r.problems().toString());
        assertTrue(r.problems().get(0).startsWith("X WITHDRAW #0: no jointly accepted native base"), r.problems().toString());
        // A described arm never evaluated at all: a problem too.
        assertEquals(1, vectors(List.of(), Map.of(), Set.of(), Set.of(), new java.util.TreeSet<>(Set.of("X WITHDRAW #0"))).problems().size());
        // No expected arm: a problem.
        assertEquals(1, vectors(List.of(refused), Map.of(), Set.of(), Set.of(), new java.util.TreeSet<>()).problems().size());
        // Undescribed and accepted (by Aiken, or by the JuLC run): a problem.
        var accepted = new AikenLeg.StakedEvaluation("t", 0, "X", "WITHDRAW", null, ctx, true, List.of());
        assertTrue(vectors(List.of(accepted), Map.of(), Set.of(), Set.of(), new java.util.TreeSet<>(Set.of("X WITHDRAW #0"))).problems().stream()
                .anyMatch(x -> x.startsWith("X WITHDRAW #1: evaluated, accepted")));
        assertTrue(vectors(List.of(refused), Map.of(), Set.of(refused.at()), Set.of(), new java.util.TreeSet<>(Set.of("X WITHDRAW #0"))).problems().stream()
                .anyMatch(x -> x.startsWith("X WITHDRAW #1: evaluated, accepted")));
    }

    @Test
    void c335_theExpectedArms_areReadFromTheStakeSelfDescriptionsAlone() throws Exception {
        var dir = java.nio.file.Files.createTempDirectory("staked-descriptions");
        var kind = KIND_DIR.resolve("Counter2.json");
        String counter = java.nio.file.Files.readString(kind);
        var m = new com.fasterxml.jackson.databind.ObjectMapper();
        var staked = (com.fasterxml.jackson.databind.node.ObjectNode) m.readTree(counter);
        ((com.fasterxml.jackson.databind.node.ObjectNode) staked.get("x-joust")).put("stakeSelf", true);
        java.nio.file.Files.writeString(dir.resolve("org.julclang.state.examples.dsl.Staked.json"), m.writeValueAsString(staked));
        java.nio.file.Files.writeString(dir.resolve("org.julclang.state.examples.dsl.Plain.json"), counter);
        var arms = AikenLeg.stakeSelfArms(dir);
        var want = new java.util.TreeSet<String>();
        for (String a : org.julclang.state.testkit.RawCoverage.allArms(counter)) want.add("Staked " + a);
        assertEquals(want, arms, "the stakeSelf description's every arm, and no other contract's");
        assertFalse(arms.isEmpty());
    }

    // #253 r7: the native pass's JuLC records, missing or empty, fail (never skip).
    @Test
    void theNativePass_failsWithoutTheJulcRunsRecords() throws Exception {
        var dir = java.nio.file.Files.createTempDirectory("julc-records");
        var f = dir.resolve("julc.jsonl");
        assertTrue(assertThrows(IllegalStateException.class, () -> AikenLeg.julcRecords(f)).getMessage().contains("missing"));
        assertThrows(IllegalStateException.class, () -> AikenLeg.julcRecords(null));
        java.nio.file.Files.writeString(f, "\n  \n");
        assertTrue(assertThrows(IllegalStateException.class, () -> AikenLeg.julcRecords(f)).getMessage().contains("no record"));
        java.nio.file.Files.writeString(f, "{\"test\": \"t\"}\n\n");
        assertEquals(1, AikenLeg.julcRecords(f).size());
    }
}
