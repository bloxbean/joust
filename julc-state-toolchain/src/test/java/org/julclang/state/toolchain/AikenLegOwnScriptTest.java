package org.julclang.state.toolchain;

import org.julclang.core.PlutusData;
import org.julclang.ledger.Address;
import org.julclang.ledger.Credential;
import org.julclang.ledger.OutputDatum;
import org.julclang.ledger.PolicyId;
import org.julclang.ledger.ScriptHash;
import org.julclang.ledger.TokenName;
import org.julclang.ledger.TxId;
import org.julclang.ledger.TxInInfo;
import org.julclang.ledger.TxOut;
import org.julclang.ledger.TxOutRef;
import org.julclang.ledger.Value;
import org.julclang.state.dsl.v2.Interpreter.Bytes;
import org.julclang.state.testkit.StateHarness;
import org.julclang.testkit.ScriptContextTestBuilder;
import org.junit.jupiter.api.Test;

import java.math.BigInteger;
import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;

/**
 * #245 r2 C101: the leg's translation of a context to another build ({@link AikenLeg#forBuild}, the one path every leg
 * evaluation takes) renames the script's hash at the ledger's typed positions and the runtime's (retargetWithRuntime), and
 * in the opaque payloads only at the occurrences the evaluation's typed encoder declared (a script credential's hash, a
 * value built as the harness's policy: each at its position in the value it encoded; #245 r3 C106), each bound to the
 * place in the transaction where that value sits (#245 r4 C115). Any other mention (an equal value or subtree elsewhere,
 * another payload), or one in a map key, is refused, never translated; payloads of any depth are walked iteratively (C107).
 */
class AikenLegOwnScriptTest {
    static final byte[] A = StateHarness.fill(28, 0xD0), B = StateHarness.fill(28, 0x99), OTHER = StateHarness.fill(28, 0x55);

    static PlutusData credential(byte[] h) {
        return PlutusData.constr(1, PlutusData.bytes(h));
    }

    /** A datum: a bytes field holding the hash, and an address whose payment credential is the script (Coins' beneficiary). */
    static PlutusData datum() {
        return PlutusData.constr(0, PlutusData.bytes(A), PlutusData.constr(0, credential(A), PlutusData.constr(1)));
    }

    /** A spend of the script's own UTxO: the datum in the input and the output, a foreign token named by B. */
    static PlutusData context(PlutusData redeemer) {
        return context(redeemer, B);
    }

    static PlutusData context(PlutusData redeemer, byte[] tokenName) {
        Value foreign = Value.lovelace(BigInteger.valueOf(2_000_000))
                .merge(Value.singleton(new PolicyId(OTHER), new TokenName(tokenName), BigInteger.ONE));
        var ref = new TxOutRef(new TxId(new byte[32]), BigInteger.ZERO);
        var own = new TxOut(new Address(new Credential.ScriptCredential(new ScriptHash(A)), Optional.empty()), foreign,
                new OutputDatum.OutputDatumInline(datum()), Optional.empty());
        return ScriptContextTestBuilder.spending(ref, datum()).redeemer(redeemer).input(new TxInInfo(ref, own)).output(own).buildPlutusData();
    }

    /** {@link #context} with the spend's redeemer in the redeemer map too (as the ledger builds it). */
    static PlutusData contextWithEntry(PlutusData redeemer) {
        Value foreign = Value.lovelace(BigInteger.valueOf(2_000_000));
        var ref = new TxOutRef(new TxId(new byte[32]), BigInteger.ZERO);
        var own = new TxOut(new Address(new Credential.ScriptCredential(new ScriptHash(A)), Optional.empty()), foreign,
                new OutputDatum.OutputDatumInline(datum()), Optional.empty());
        return ScriptContextTestBuilder.spending(ref, datum()).redeemer(redeemer).redeemerEntry(new org.julclang.ledger.ScriptPurpose.Spending(ref), redeemer)
                .input(new TxInInfo(ref, own)).output(own).buildPlutusData();
    }

    static List<PlutusData> payloads(PlutusData ctx) {
        var out = new java.util.ArrayList<PlutusData>();
        AikenLeg.mapOpaque(ctx, d -> {
            out.add(d);
            return d;
        });
        return out;
    }

    static long count(PlutusData d, byte[] x) {
        return switch (d) {
            case PlutusData.BytesData b -> java.util.Arrays.equals(b.value(), x) ? 1 : 0;
            case PlutusData.ConstrData c -> c.fields().stream().mapToLong(f -> count(f, x)).sum();
            case PlutusData.ListData l -> l.items().stream().mapToLong(f -> count(f, x)).sum();
            case PlutusData.MapData m -> m.entries().stream().mapToLong(e -> count(e.key(), x) + count(e.value(), x)).sum();
            default -> 0;
        };
    }

    /** The spent input's out-ref (as {@link #context} builds it), as data. */
    static final PlutusData REF = new TxOutRef(new TxId(new byte[32]), BigInteger.ZERO).toPlutusData();

    static AikenLeg.Site spend(int... root) {
        return new AikenLeg.Site(AikenLeg.Site.SPEND, REF, root);
    }

    /** The datum's references, in the spent input (and so the spending datum) and in output 0. */
    static AikenLeg.OwnRef[] datumRefs() {
        List<int[]> ps = List.of(new int[]{0}, new int[]{1, 0, 0});
        return new AikenLeg.OwnRef[]{new AikenLeg.OwnRef(datum(), ps, new AikenLeg.Site(AikenLeg.Site.INPUT, REF, new int[0])),
                new AikenLeg.OwnRef(datum(), ps, new AikenLeg.Site(AikenLeg.Site.OUTPUT, PlutusData.integer(0), new int[0]))};
    }

    static AikenLeg.OwnRefs withDatum(AikenLeg.OwnRef... rs) {
        var all = new java.util.ArrayList<>(List.of(datumRefs()));
        all.addAll(List.of(rs));
        return new AikenLeg.OwnRefs(all);
    }

    /** One reference: {@code value}'s occurrences at {@code paths}, its root at {@code site}. */
    static AikenLeg.OwnRefs refs(PlutusData value, AikenLeg.Site site, int[]... paths) {
        return new AikenLeg.OwnRefs(List.of(new AikenLeg.OwnRef(value, List.of(paths), site)));
    }

    static AikenLeg.OwnRefs refs(AikenLeg.OwnRef... rs) {
        return new AikenLeg.OwnRefs(List.of(rs));
    }

    @Test
    void declaredOccurrences_areRenamedInThePayloads_andNothingElse() {
        PlutusData redeemer = PlutusData.constr(0, PlutusData.bytes(A));
        // The typed encoder's references: the redeemer's bytes argument, and the datum's bytes field and credential.
        var refs = withDatum(new AikenLeg.OwnRef(redeemer, List.of(new int[]{0}), spend()));
        PlutusData moved = AikenLeg.forBuild(context(redeemer), A, B, refs);
        var payloads = payloads(moved);
        assertFalse(payloads.isEmpty());
        PlutusData expected = PlutusData.constr(0, PlutusData.bytes(B), PlutusData.constr(0, credential(B), PlutusData.constr(1)));
        assertTrue(payloads.contains(PlutusData.constr(0, PlutusData.bytes(B))), "the redeemer's reference renamed");
        for (PlutusData p : payloads) if (!p.equals(PlutusData.constr(0, PlutusData.bytes(B)))) assertEquals(expected, p, "a datum's references renamed");
        // Outside the payloads only the retargeting acts: a foreign token named B stays.
        var info = (PlutusData.ConstrData) ((PlutusData.ConstrData) moved).fields().get(0);
        var outs = (PlutusData.ListData) info.fields().get(2);
        var value = (PlutusData.MapData) ((PlutusData.ConstrData) outs.items().get(0)).fields().get(1);
        var tokens = value.entries().stream().filter(e -> e.key().equals(PlutusData.bytes(OTHER))).findFirst().orElseThrow();
        assertEquals(List.of(PlutusData.bytes(B)), ((PlutusData.MapData) tokens.value()).entries().stream().map(PlutusData.Pair::key).toList());
        // A foreign token named by the script's own hash is refused by the retargeting (never renamed): no duplicate name
        // can appear on one leg alone (C101's case).
        var e = assertThrows(IllegalArgumentException.class, () -> AikenLeg.forBuild(context(redeemer, A), A, B, refs));
        assertTrue(e.getMessage().contains("not retargeted"), e.getMessage());
    }

    /**
     * #245 r3 C106 (the reversal of r2's expectation): a declared credential authorizes its own occurrence only. Declaring
     * the datum's credential leaves its bytes field, and the redeemer's bytes argument, undeclared: refused, never renamed.
     */
    @Test
    void aDeclaredCredential_authorizesItsOccurrenceOnly() {
        PlutusData redeemer = PlutusData.constr(0, PlutusData.bytes(A));
        var onlyTheCredential = new AikenLeg.OwnRefs(java.util.Arrays.stream(datumRefs())
                .map(r -> new AikenLeg.OwnRef(r.value(), List.of(new int[]{1, 0, 0}), r.site())).toList());
        var e = assertThrows(IllegalArgumentException.class, () -> AikenLeg.forBuild(context(redeemer), A, B, onlyTheCredential));
        assertTrue(e.getMessage().contains("no such reference encoded"), e.getMessage());
        // The datum fully declared, the redeemer's argument not: still refused (the argument).
        var theDatum = withDatum();
        e = assertThrows(IllegalArgumentException.class, () -> AikenLeg.forBuild(context(redeemer), A, B, theDatum));
        assertTrue(e.getMessage().contains("[0]"), "the redeemer's argument is the undeclared one: " + e.getMessage());
    }

    /**
     * #245 r3 C106: mixed positions in one payload, a script credential and an opaque bytes argument with the same hash.
     * The credential declared alone: the argument is refused. Both declared: both renamed. A credential declared elsewhere
     * (another value) authorizes neither.
     */
    @Test
    void mixedPositions_aCredentialAndAnOpaqueBytesArgument_ofTheSameHash() {
        PlutusData redeemer = PlutusData.constr(0, credential(A), PlutusData.bytes(A));
        PlutusData plain = PlutusData.constr(0, PlutusData.integer(0));
        // The datum's references declared, so only the redeemer decides.
        var credentialOnly = withDatum(new AikenLeg.OwnRef(credential(A), List.of(new int[]{0}), spend(0)));
        var e = assertThrows(IllegalArgumentException.class, () -> AikenLeg.forBuild(context(redeemer), A, B, credentialOnly));
        assertTrue(e.getMessage().contains("[1]"), "the opaque argument (field 1) is refused: " + e.getMessage());
        var both = withDatum(new AikenLeg.OwnRef(redeemer, List.of(new int[]{0, 0}, new int[]{1}), spend()));
        PlutusData moved = AikenLeg.forBuild(context(redeemer), A, B, both);
        assertTrue(payloads(moved).contains(PlutusData.constr(0, credential(B), PlutusData.bytes(B))), "both occurrences renamed");
        var elsewhere = withDatum(new AikenLeg.OwnRef(PlutusData.constr(7, credential(A)), List.of(new int[]{0, 0}), spend()));
        assertThrows(IllegalArgumentException.class, () -> AikenLeg.forBuild(context(redeemer), A, B, elsewhere));
        assertEquals(0, count(((PlutusData.ConstrData) AikenLeg.forBuild(context(plain), A, B, withDatum())).fields().get(1), A),
                "a redeemer with no mention needs no declaration");
    }

    /**
     * #245 r4 C115: two equal credentials in one redeemer, built separately; one bound to field 0 authorizes field 0 only
     * (field 1 is refused). A byte string bound at an empty path authorizes its own position only: every other equal leaf
     * of the payloads is refused.
     */
    @Test
    void anEqualSubtree_orAnEqualLeaf_isNotAuthorizedByAnotherOccurrence() {
        PlutusData redeemer = PlutusData.constr(0, credential(A), credential(A));
        var first = withDatum(new AikenLeg.OwnRef(credential(A), List.of(new int[]{0}), spend(0)));
        var e = assertThrows(IllegalArgumentException.class, () -> AikenLeg.forBuild(context(redeemer), A, B, first));
        assertTrue(e.getMessage().contains("[1, 0]"), "the second credential is refused: " + e.getMessage());
        var bothBound = withDatum(new AikenLeg.OwnRef(credential(A), List.of(new int[]{0}), spend(0)),
                new AikenLeg.OwnRef(credential(A), List.of(new int[]{0}), spend(1)));
        assertTrue(payloads(AikenLeg.forBuild(context(redeemer), A, B, bothBound)).contains(PlutusData.constr(0, credential(B), credential(B))));

        PlutusData leaves = PlutusData.constr(0, PlutusData.bytes(A), PlutusData.bytes(A));
        var leaf = withDatum(new AikenLeg.OwnRef(PlutusData.bytes(A), List.of(new int[0]), spend(0)));
        e = assertThrows(IllegalArgumentException.class, () -> AikenLeg.forBuild(context(leaves), A, B, leaf));
        assertTrue(e.getMessage().contains("[1]"), "the other equal leaf is refused: " + e.getMessage());
        // A leaf bound at the payload's root names no leaf at all (the root is no byte string): everything refused.
        var atRoot = withDatum(new AikenLeg.OwnRef(PlutusData.bytes(A), List.of(new int[0]), spend()));
        assertThrows(IllegalArgumentException.class, () -> AikenLeg.forBuild(context(leaves), A, B, atRoot));
    }

    /**
     * #245 r4 C115: the ledger's duplicates of one slot: a spend redeemer is the script's redeemer and the redeemer map's
     * entry (one binding renames both); the spent input's datum is also the spending datum (one binding renames both), but
     * an output's datum is its own slot (refused until bound). A binding to another input's slot authorizes nothing here.
     */
    @Test
    void aSlotsLedgerDuplicates_areRenamedTogether_andNoOtherSlot() {
        PlutusData redeemer = PlutusData.constr(0, PlutusData.bytes(A));
        var all = withDatum(new AikenLeg.OwnRef(redeemer, List.of(new int[]{0}), spend()));
        var moved = (PlutusData.ConstrData) AikenLeg.forBuild(contextWithEntry(redeemer), A, B, all);
        assertEquals(PlutusData.constr(0, PlutusData.bytes(B)), moved.fields().get(1), "the script's redeemer");
        var rs = (PlutusData.MapData) ((PlutusData.ConstrData) moved.fields().get(0)).fields().get(9);
        assertFalse(rs.entries().isEmpty(), "the redeemer map holds the spend's entry");
        for (var en : rs.entries()) assertEquals(0, count(en.value(), A), "the map's entry renamed with it");
        // Only the input's datum bound: output 0's datum is refused.
        var inputOnly = new AikenLeg.OwnRefs(List.of(datumRefs()[0], new AikenLeg.OwnRef(redeemer, List.of(new int[]{0}), spend())));
        var e = assertThrows(IllegalArgumentException.class, () -> AikenLeg.forBuild(contextWithEntry(redeemer), A, B, inputOnly));
        assertTrue(e.getMessage().contains("no such reference"), e.getMessage());
        // The redeemer bound to another input's spend: refused.
        var otherRef = new TxOutRef(new TxId(StateHarness.fill(32, 0x11)), BigInteger.ZERO).toPlutusData();
        var other = withDatum(new AikenLeg.OwnRef(redeemer, List.of(new int[]{0}), new AikenLeg.Site(AikenLeg.Site.SPEND, otherRef, new int[0])));
        assertThrows(IllegalArgumentException.class, () -> AikenLeg.forBuild(contextWithEntry(redeemer), A, B, other));
    }

    /**
     * #245 r4 C115/C116: the scope binds an encoding where its data object sits in the transaction (by identity): an equal
     * value built otherwise is not bound; a state only in an own-address datum; nothing is active outside an evaluation,
     * and a cleared scope binds nothing.
     */
    @Test
    void theScope_bindsEncodingsByIdentity_inTheirTransactionOnly() {
        var scope = new AikenLeg.OwnScope();
        PlutusData encodedArg = PlutusData.constr(0, credential(A));
        scope.encoded(encodedArg, List.of(new int[]{0, 0}));
        var ref = new TxOutRef(new TxId(new byte[32]), BigInteger.ZERO);
        var tx = new org.julclang.state.testkit.TxModel(org.julclang.state.testkit.TxModel.Kind.ACTION);
        tx.spendRedeemers.put(ref, PlutusData.constr(0, encodedArg, PlutusData.constr(0, credential(A))));
        var placed = scope.place(tx, List.of(), A);
        assertEquals(1, placed.refs().size(), "the encoded object only, not its equal twin");
        assertEquals("[0]", java.util.Arrays.toString(placed.refs().get(0).site().root()));
        assertEquals(AikenLeg.OwnRefs.NONE, scope.active(), "nothing active outside an evaluation");
        assertEquals(1, (int) scope.within(placed, () -> scope.active().refs().size()));
        assertEquals(AikenLeg.OwnRefs.NONE, scope.active(), "restored after it");
        // A state: bound in the datum of an own-address output holding a thread token (#245 r5 C122), not in another address's.
        scope.state(datum(), List.of(new int[]{0}, new int[]{1, 0, 0}), List.of());
        var t2 = new org.julclang.state.testkit.TxModel(org.julclang.state.testkit.TxModel.Kind.ACTION);
        t2.outputs.add(slot(datum()));
        t2.outputs.add(new TxOut(new Address(new Credential.ScriptCredential(new ScriptHash(OTHER)), Optional.empty()), Value.lovelace(BigInteger.TWO),
                new OutputDatum.OutputDatumInline(datum()), Optional.empty()));
        var states = scope.place(t2, List.of(), A).refs();
        assertEquals(List.of(PlutusData.integer(0)), states.stream().map(r -> r.site().key()).toList(), "output 0 only");
        scope.clear();
        assertEquals(0, scope.pending());
        assertEquals(AikenLeg.OwnRefs.NONE, scope.place(tx, List.of(), A));
    }

    /**
     * #245 r3 C106: FourWay's encoder declares each reference at its position (a script credential's hash, a bytes value
     * equal to the policy) and nothing else (a key credential of the same bytes, another script); a call starts and ends
     * with an empty scope, so a later call inherits nothing.
     */
    @Test
    void fourWay_declaresEachReferenceAtItsPosition_andScopesThemToTheCall() throws Exception {
        JscV2M2FourWayTest.build();
        var f = JscV2M2FourWayTest.LEGS.get("Wards");
        byte[] own = f.harness.policy();
        f.own.clear();
        var tx = new org.julclang.state.testkit.TxModel(org.julclang.state.testkit.TxModel.Kind.ACTION);
        PlutusData arg = f.raw(List.of(new org.julclang.state.dsl.v2.Interpreter.AddrV(JscV2M2FourWayTest.scriptCred(own), org.julclang.state.dsl.v2.Interpreter.Opt.NONE),
                f.ownPolicy(), Bytes.of(own), JscV2M2FourWayTest.keyCred(own), JscV2M2FourWayTest.scriptCred(OTHER)));
        tx.mintRedeemer = PlutusData.constr(0, arg);
        var r = f.own.place(tx, List.of(), own).refs();
        assertEquals(1, r.size(), "one top-level value");
        // #245 r4 C115: the provenance-marked byte string is a reference; an equal one built with Bytes.of is not.
        assertEquals(List.of("[0, 0, 0]", "[1]"), r.get(0).paths().stream().map(java.util.Arrays::toString).toList());
        assertEquals("[0]", java.util.Arrays.toString(r.get(0).site().root()));
        f.java(Bytes.of(own));   // not a record: declares nothing
        f.java(f.ownPolicy());
        assertEquals(1, f.own.pending());
        Object ben = JscV2M2FourWayTest.wallet(JscV2M1aFourWayTest.BEN);
        // init(ben, a script guard of the own hash): its argument declares the hash; the call ends with no encoding left.
        f.check("init", null, List.of(ben, JscV2M2FourWayTest.scriptCred(own)), JscV2M1aFourWayTest.at(JscV2M1aFourWayTest.OWNER, 0, 0),
                JscV2M1aFourWayTest.OWNER);
        assertEquals(0, f.own.pending(), "a call leaves no encoding behind");
    }

    /**
     * #245 r4 C116 (Codex's consecutive validatorRaw case): each raw call is a scope of its own. The control: a check whose
     * argument is the provenance-marked policy is translated (renamed). Then a validatorRaw whose honest argument is that
     * policy, and one whose honest argument is ordinary with the policy's bytes only in the raw replacement: the second is
     * untranslated (the first's encodings are gone, and a raw replacement is never an encoding).
     */
    @Test
    void consecutiveRawCalls_doNotInheritEncodings() throws Exception {
        JscV2M2FourWayTest.build();
        var f = JscV2M2FourWayTest.LEGS.get("Coins");
        byte[] own = f.harness.policy();
        var outcomes = new java.util.ArrayList<String>();
        var observerField = org.julclang.state.testkit.StateHarness.class.getDeclaredField("observer");
        observerField.setAccessible(true);
        Object before = observerField.get(f.harness);
        f.harness.observer((key, ctx, res) -> {
            try {
                AikenLeg.forBuild(ctx, own, B, f.own.active());
                outcomes.add("translated");
            } catch (IllegalArgumentException e) {
                outcomes.add("untranslated");
            }
        });
        try {
            var test = new JscV2M2FourWayTest();
            var s0 = test.coins(f, JscV2M2FourWayTest.wallet(JscV2M1aFourWayTest.BEN), 0);
            var none = org.julclang.state.dsl.v2.Interpreter.ValueV.NONE;
            var t = test.with(f, JscV2M1aFourWayTest.ANN, 0, 0, none, none);
            Bytes coin = Bytes.of("coin".getBytes(java.nio.charset.StandardCharsets.UTF_8));
            var n5 = JscV2M1aFourWayTest.n(5);
            var n2 = JscV2M1aFourWayTest.n(2);
            byte[] ann = JscV2M1aFourWayTest.ANN;
            // The control: lodge's policy argument is the marked policy, through the typed encoder: translated, renamed.
            int renamedBefore = AikenLeg.OWN_RENAMED.get();
            f.check("lodge", s0, List.of(f.ownPolicy(), Bytes.of(JscV2M2FourWayTest.bytes(32, 3)), n2),
                    test.with(f, ann, 0, 0, JscV2M2FourWayTest.vv(own, JscV2M2FourWayTest.bytes(32, 3), n2), none), ann);
            assertFalse(outcomes.isEmpty());
            assertFalse(outcomes.contains("untranslated"), "the control: " + outcomes);
            assertTrue(AikenLeg.OWN_RENAMED.get() > renamedBefore, "the control renamed the marked policy");
            assertEquals(0, f.own.pending());
            // validatorRaw with nothing moved (the next state given), so only the redeemer can mention the policy.
            // First raw call: the honest argument is the marked policy; its raw replacement mentions nothing.
            outcomes.clear();
            f.validatorRaw("forge", s0, List.of(f.ownPolicy(), n5, n2), List.of(PlutusData.integer(0), PlutusData.integer(5), PlutusData.integer(2)),
                    t, ann, f.raw(s0));
            assertEquals(List.of("translated"), List.copyOf(new java.util.LinkedHashSet<>(outcomes)), "first call");
            assertEquals(0, f.own.pending(), "the first raw call leaves no encoding");
            // Second raw call: an ordinary honest argument; the policy's bytes only in the raw replacement: untranslated.
            outcomes.clear();
            f.validatorRaw("forge", s0, List.of(coin, n5, n2), List.of(PlutusData.bytes(own), PlutusData.integer(5), PlutusData.integer(2)), t, ann, f.raw(s0));
            assertTrue(outcomes.contains("untranslated"), "the raw replacement is not renamed: " + outcomes);
            assertEquals(0, f.own.pending());
            // Its control: the same call with an ordinary replacement is translated.
            outcomes.clear();
            f.validatorRaw("forge", s0, List.of(coin, n5, n2), List.of(PlutusData.bytes(coin.bytes()), PlutusData.integer(5), PlutusData.integer(2)), t, ann, f.raw(s0));
            assertEquals(List.of("translated"), List.copyOf(new java.util.LinkedHashSet<>(outcomes)), "the second call's control");
            // In one call too: a replacement equal to the honest encoding is not that encoding (it is the test's data).
            outcomes.clear();
            f.validatorRaw("forge", s0, List.of(f.ownPolicy(), n5, n2), List.of(PlutusData.bytes(own), PlutusData.integer(5), PlutusData.integer(2)), t, ann, f.raw(s0));
            assertTrue(outcomes.contains("untranslated"), "an equal replacement: " + outcomes);
            assertEquals(0, f.own.pending());
        } finally {
            observerField.set(f.harness, before);
        }
    }

    /** An output at the script's own address (A) holding its thread token (a 32-byte instance name), with {@code datum}. */
    static TxOut slot(PlutusData datum) {
        return new TxOut(new Address(new Credential.ScriptCredential(new ScriptHash(A)), Optional.empty()),
                Value.lovelace(BigInteger.TWO).merge(Value.singleton(new PolicyId(A), new TokenName(StateHarness.fill(32, 0x11)), BigInteger.ONE)),
                new OutputDatum.OutputDatumInline(datum), Optional.empty());
    }

    /** An output at the script's own address with no thread token, with {@code datum}. */
    static TxOut bare(PlutusData datum) {
        return new TxOut(new Address(new Credential.ScriptCredential(new ScriptHash(A)), Optional.empty()), Value.lovelace(BigInteger.TWO),
                new OutputDatum.OutputDatumInline(datum), Optional.empty());
    }

    /**
     * #245 r5 C122 (Codex's cases): a declared state is bound only as the whole datum of its slot (an own-address UTxO
     * holding a thread token), never as an equal subtree inside a datum ({@code Constr 87 [state, state]}), nor in an
     * own-address output with no thread token (the accepted spread with an extra output holding the state's copies); an
     * explicit wrapper (an object's Holding) is declared as a state of its own, the inner positions under its field.
     */
    @Test
    void aState_isBoundOnlyAsItsSlotsWholeDatum() {
        var scope = new AikenLeg.OwnScope();
        List<int[]> ps = List.of(new int[]{0}, new int[]{1, 0, 0});
        scope.state(datum(), ps, List.of());
        PlutusData twice = PlutusData.constr(87, datum(), datum());
        var tx = new org.julclang.state.testkit.TxModel(org.julclang.state.testkit.TxModel.Kind.ACTION);
        tx.outputs.add(slot(twice));                                                       // 0: the continuing output, malformed
        tx.outputs.add(bare(PlutusData.constr(0, datum(), datum())));                       // 1: no thread token, two copies
        tx.outputs.add(bare(datum()));                                                      // 2: no thread token, the state itself
        tx.outputs.add(slot(datum()));                                                      // 3: a slot holding the state
        var refs = scope.place(tx, List.of(), A).refs();
        assertEquals(List.of("output " + PlutusData.integer(3) + " []"), refs.stream().map(r -> r.site().slot() + " " + r.site().key() + " "
                + java.util.Arrays.toString(r.site().root())).toList(), "the slot holding the state, at its root only");

        // The malformed continuing output's mentions are refused, never renamed.
        var ref = new TxOutRef(new TxId(new byte[32]), BigInteger.ZERO);
        PlutusData ctx = ScriptContextTestBuilder.spending(ref, datum()).redeemer(PlutusData.integer(0)).input(new TxInInfo(ref, slot(datum())))
                .output(slot(twice)).buildPlutusData();
        var placed = new AikenLeg.OwnRefs(List.of(datumRefs()[0]));
        var e = assertThrows(IllegalArgumentException.class, () -> AikenLeg.forBuild(ctx, A, B, placed));
        assertTrue(e.getMessage().contains("untranslated") || e.getMessage().contains("no such reference"), e.getMessage());
        // Its control: the well-formed continuing output bound at its root is renamed.
        PlutusData good = ScriptContextTestBuilder.spending(ref, datum()).redeemer(PlutusData.integer(0)).input(new TxInInfo(ref, slot(datum())))
                .output(slot(datum())).buildPlutusData();
        assertEquals(0, payloads(AikenLeg.forBuild(good, A, B, withDatum())).stream().mapToLong(d -> count(d, A)).sum());

        // A Holding wrapper (instance, state): declared with the state's positions under field 1, bound at the root.
        PlutusData holding = PlutusData.constr(0, PlutusData.bytes(StateHarness.fill(32, 0x11)), datum());
        scope.wrapped(datum(), holding, 1);
        var tw = new org.julclang.state.testkit.TxModel(org.julclang.state.testkit.TxModel.Kind.ACTION);
        tw.outputs.add(slot(holding));
        var wrapped = scope.place(tw, List.of(), A).refs();
        assertEquals(1, wrapped.size(), "the Holding at its root (not the state inside it)");
        assertEquals(List.of("[1, 0]", "[1, 1, 0, 0]"), wrapped.get(0).paths().stream().map(java.util.Arrays::toString).toList());
        assertEquals("[]", java.util.Arrays.toString(wrapped.get(0).site().root()));
        // An undeclared inner value declares no wrapper.
        scope.wrapped(PlutusData.integer(5), PlutusData.constr(0, PlutusData.integer(5)), 0);
        assertEquals(2, scope.pending(), "the state and its Holding; nothing for an undeclared inner value");
    }

    /**
     * #245 r5 C122 (Codex's Wards case, through the four-way's own encoder): Wards' state with a beneficiary at the own
     * script, the raw next datum {@code Constr 87 [state, state]} of separately built copies: untranslated (the copies are no
     * state's slot). The control, the harness's own next datum (the honest outcome), is translated.
     */
    @Test
    void wards_aRawNextDatumHoldingTwoStates_isUntranslated() throws Exception {
        JscV2M2FourWayTest.build();
        var f = JscV2M2FourWayTest.LEGS.get("Wards");
        byte[] own = f.harness.policy();
        var outcomes = new java.util.ArrayList<String>();
        var observerField = StateHarness.class.getDeclaredField("observer");
        observerField.setAccessible(true);
        Object before = observerField.get(f.harness);
        f.harness.observer((key, ctx, res) -> {
            try {
                AikenLeg.forBuild(ctx, own, B, f.own.active());
                outcomes.add("translated");
            } catch (IllegalArgumentException e) {
                outcomes.add("untranslated");
            }
        });
        try {
            var test = new JscV2M2FourWayTest();
            // The own hash in the state: a beneficiary at the own script (the guard a key: tip pays it).
            var s = test.wards(new org.julclang.state.dsl.v2.Interpreter.AddrV(JscV2M2FourWayTest.scriptCred(own), org.julclang.state.dsl.v2.Interpreter.Opt.NONE),
                    JscV2M2FourWayTest.keyCred(JscV2M1aFourWayTest.OWNER));
            var t = f.funds(JscV2M1aFourWayTest.at(JscV2M1aFourWayTest.OWNER, 0, 10_000_000), org.julclang.state.dsl.v2.Interpreter.ValueV.NONE,
                    org.julclang.state.dsl.v2.Interpreter.ValueV.NONE);
            var n0 = JscV2M1aFourWayTest.n(5_000_000);
            // The control: the honest outcome's datum (the state, built by the harness): translated.
            f.validatorRaw("tip", s, List.of(n0), List.of(PlutusData.integer(5_000_000)), t, JscV2M1aFourWayTest.OWNER, null);
            assertFalse(outcomes.isEmpty());
            assertEquals(List.of("translated"), List.copyOf(new java.util.LinkedHashSet<>(outcomes)), "the control");
            outcomes.clear();
            PlutusData copy1 = StateHarness.data(f.java(s)), copy2 = StateHarness.data(f.java(s));
            f.validatorRaw("tip", s, List.of(n0), List.of(PlutusData.integer(5_000_000)), t, JscV2M1aFourWayTest.OWNER, PlutusData.constr(87, copy1, copy2));
            assertTrue(outcomes.contains("untranslated"), "Constr 87 [state, state]: " + outcomes);
            assertEquals(0, f.own.pending());
        } finally {
            observerField.set(f.harness, before);
        }
    }

    /** #245 r2 C101 (kept): with no declaration, a payload mention is refused. */
    /**
     * #245 r4 C117: the runtime's positions are declared too, never inferred from a shape: an Approvals' policy renamed only at
     * the governor's withdrawal redeemer it is bound to (a Minting look-alike carrying it, declared or not, is refused); a
     * wire value renamed whole (its policy, then ledger order) only where declared, and a token name naming the script inside
     * it refused.
     */
    @Test
    void approvalsAndWireValues_areRenamedOnlyAtTheirDeclaredRole() {
        PlutusData approvals = PlutusData.constr(0, new PlutusData.ListData(List.of(
                PlutusData.constr(0, PlutusData.bytes(A), PlutusData.bytes(new byte[32]), PlutusData.integer(3)))));
        var gov = new Credential.ScriptCredential(new ScriptHash(OTHER));
        var ref = new TxOutRef(new TxId(new byte[32]), BigInteger.ZERO);
        var own = new TxOut(new Address(new Credential.ScriptCredential(new ScriptHash(A)), Optional.empty()),
                Value.lovelace(BigInteger.valueOf(2_000_000)), new OutputDatum.OutputDatumInline(datum()), Optional.empty());
        java.util.function.UnaryOperator<ScriptContextTestBuilder> base = b -> b.redeemer(PlutusData.constr(0)).input(new TxInInfo(ref, own)).output(own);
        PlutusData approving = base.apply(ScriptContextTestBuilder.spending(ref, datum())).withdrawal(gov, BigInteger.ZERO)
                .redeemerEntry(new org.julclang.ledger.ScriptPurpose.Rewarding(gov), approvals).buildPlutusData();
        var atGovernor = refs(new AikenLeg.OwnRef(approvals, List.of(new int[]{0, 0, 0}),
                new AikenLeg.Site(AikenLeg.Site.WITHDRAWAL, credential(OTHER), new int[0])));
        var all = new java.util.ArrayList<>(List.of(datumRefs()));
        all.addAll(atGovernor.refs());
        PlutusData moved = AikenLeg.forBuild(approving, A, B, new AikenLeg.OwnRefs(all));
        assertEquals(0, count(moved, A));
        // Codex's case: the same Approvals under a Minting purpose (no governor withdrawn from): refused, declared or not.
        PlutusData lookAlike = base.apply(ScriptContextTestBuilder.spending(ref, datum()))
                .redeemerEntry(new org.julclang.ledger.ScriptPurpose.Minting(new PolicyId(OTHER)), approvals).buildPlutusData();
        assertThrows(IllegalArgumentException.class, () -> AikenLeg.forBuild(lookAlike, A, B, new AikenLeg.OwnRefs(all)));
        var mintSite = new java.util.ArrayList<>(List.of(datumRefs()));
        mintSite.add(new AikenLeg.OwnRef(approvals, List.of(new int[]{0, 0, 0}), new AikenLeg.Site(AikenLeg.Site.MINT, null, new int[0])));
        assertThrows(IllegalArgumentException.class, () -> AikenLeg.forBuild(lookAlike, A, B, new AikenLeg.OwnRefs(mintSite)),
                "bound to another minting policy's redeemer than the evaluated one: no such site");
        assertThrows(IllegalArgumentException.class, () -> AikenLeg.forBuild(approving, A, B, withDatum()), "undeclared");

        // A wire value (assetsIn) at the redeemer's field 0: renamed whole where declared, refused where not.
        PlutusData one = new PlutusData.MapData(List.of(new PlutusData.Pair(PlutusData.bytes(new byte[]{1}), PlutusData.integer(3))));
        PlutusData low = PlutusData.bytes(StateHarness.fill(28, 0x01));
        PlutusData wire = new PlutusData.MapData(List.of(new PlutusData.Pair(low, one), new PlutusData.Pair(PlutusData.bytes(A), one)));
        PlutusData call = PlutusData.constr(0, wire);
        var wired = withDatum(new AikenLeg.OwnRef(call, List.of(), List.of(new int[]{0}), spend()));
        PlutusData m = AikenLeg.forBuild(context(call), A, B, wired);
        var r = (PlutusData.ConstrData) ((PlutusData.ConstrData) m).fields().get(1);
        assertEquals(new PlutusData.MapData(List.of(new PlutusData.Pair(low, one), new PlutusData.Pair(PlutusData.bytes(B), one))), r.fields().get(0),
                "the policy renamed, in ledger order");
        assertThrows(IllegalArgumentException.class, () -> AikenLeg.forBuild(context(call), A, B, withDatum()), "an undeclared wire value");
        PlutusData named = new PlutusData.MapData(List.of(new PlutusData.Pair(low, new PlutusData.MapData(List.of(
                new PlutusData.Pair(PlutusData.bytes(A), PlutusData.integer(1)))))));
        PlutusData nameCall = PlutusData.constr(0, named);
        assertThrows(IllegalArgumentException.class, () -> AikenLeg.forBuild(context(nameCall), A, B,
                withDatum(new AikenLeg.OwnRef(nameCall, List.of(), List.of(new int[]{0}), spend()))), "a token name naming the script");
    }

    @Test
    void anUndeclaredMention_isRefused_neverRenamed() {
        var e = assertThrows(IllegalArgumentException.class, () -> AikenLeg.forBuild(context(PlutusData.constr(0, PlutusData.integer(0))), A, B,
                AikenLeg.OwnRefs.NONE));
        assertTrue(e.getMessage().contains("no such reference encoded"), e.getMessage());
    }

    /** #245 r2 V506: a mention in a map key of a payload is refused (its place among the keys could change), even declared. */
    @Test
    void aMentionInAMapKey_isRefused() {
        PlutusData keyed = new PlutusData.MapData(List.of(new PlutusData.Pair(credential(A), PlutusData.integer(1))));
        var e = assertThrows(IllegalArgumentException.class, () -> AikenLeg.forBuild(context(PlutusData.constr(0, keyed)), A, B,
                withDatum(new AikenLeg.OwnRef(keyed, List.of(new int[]{0, 0}), spend(0)))));
        assertTrue(e.getMessage().contains("map key"), e.getMessage());
    }

    /**
     * #245 r3 C107: ScriptContextsTest's 100,000-level opaque payloads through the observer's path: a minting redeemer with
     * an integer leaf (no mention: kept), a spending context whose redeemer, inline datum and spending datum are that deep
     * around the script's hash (undeclared: refused; declared at the leaf's parent: renamed). Never a stack overflow.
     */
    @Test
    void deepOpaquePayloads_throughForBuild_neverAStackOverflow() {
        PlutusData deepInt = ScriptContextsTestNested.nested(100_000, PlutusData.integer(0));
        PlutusData mint = ScriptContextTestBuilder.minting(new PolicyId(A)).redeemer(deepInt).buildPlutusData();
        PlutusData moved = assertDoesNotThrow(() -> AikenLeg.forBuild(mint, A, B, AikenLeg.OwnRefs.NONE));
        assertSame(deepInt, ((PlutusData.ConstrData) moved).fields().get(1), "no mention: the payload kept, never rebuilt");

        PlutusData deepHash = ScriptContextsTestNested.nested(100_000, PlutusData.bytes(A));
        PlutusData spend = ScriptContextTestBuilder.minting(new PolicyId(A)).redeemer(deepHash).buildPlutusData();
        var e = assertThrows(IllegalArgumentException.class, () -> AikenLeg.forBuild(spend, A, B, AikenLeg.OwnRefs.NONE));
        assertTrue(e.getMessage().contains("no such reference encoded"), e.getMessage().substring(0, 200));
        int[] parent = new int[99_999];   // the leaf's parent: 99,999 first fields down the minting redeemer
        var leafParent = refs(PlutusData.constr(0, PlutusData.bytes(A)), new AikenLeg.Site(AikenLeg.Site.MINT, null, parent), new int[]{0});
        PlutusData renamed = assertDoesNotThrow(() -> AikenLeg.forBuild(spend, A, B, leafParent));
        PlutusData d = ((PlutusData.ConstrData) renamed).fields().get(1);
        int depth = 0;
        while (d instanceof PlutusData.ConstrData c) {
            d = c.fields().get(0);
            depth++;
        }
        assertEquals(100_000, depth);
        assertEquals(PlutusData.bytes(B), d, "the declared leaf renamed, 100,000 levels down");
        PlutusData datumCtx = context(PlutusData.constr(0, PlutusData.integer(0)));
        assertThrows(IllegalArgumentException.class, () -> AikenLeg.forBuild(datumCtx, A, B, AikenLeg.OwnRefs.NONE));
    }

    /** {@code n} constructors nested around {@code leaf}, built without recursion (ScriptContextsTest's helper). */
    static final class ScriptContextsTestNested {
        static PlutusData nested(int n, PlutusData leaf) {
            PlutusData d = leaf;
            for (int i = 0; i < n; i++) d = new PlutusData.ConstrData(0, List.of(d));
            return d;
        }
    }

    /**
     * ScriptContextsTest's runtime vectors through the observer's path: the runtime's wire value is renamed where the encoder
     * declared it (#245 r4 C117: never inferred from its shape, so undeclared it is refused); a bytes argument or a token name
     * equal to the hash, which this test did not encode as a reference, is refused (never renamed).
     */
    @Test
    void scriptContextsVectors_throughTheObserverPath() {
        PlutusData wire = new PlutusData.MapData(List.of(new PlutusData.Pair(PlutusData.bytes(A),
                new PlutusData.MapData(List.of(new PlutusData.Pair(PlutusData.bytes(new byte[]{1}), PlutusData.integer(3)))))));
        PlutusData plainCall = PlutusData.constr(1, PlutusData.integer(3), wire);
        PlutusData plain = ScriptContextTestBuilder.minting(new PolicyId(A)).redeemer(plainCall).buildPlutusData();
        assertThrows(IllegalArgumentException.class, () -> AikenLeg.forBuild(plain, A, B, AikenLeg.OwnRefs.NONE), "an undeclared wire value");
        var declared = refs(new AikenLeg.OwnRef(plainCall, List.of(), List.of(new int[]{1}), new AikenLeg.Site(AikenLeg.Site.MINT, null, new int[0])));
        var r = (PlutusData.ConstrData) ((PlutusData.ConstrData) AikenLeg.forBuild(plain, A, B, declared)).fields().get(1);
        assertEquals(0, count(r, A));
        assertEquals(1, count(r, B));
        PlutusData call = PlutusData.constr(1, PlutusData.bytes(A), PlutusData.integer(3), wire);
        PlutusData ctx = ScriptContextTestBuilder.minting(new PolicyId(A)).redeemer(call).buildPlutusData();
        assertThrows(IllegalArgumentException.class, () -> AikenLeg.forBuild(ctx, A, B, AikenLeg.OwnRefs.NONE), "an undeclared bytes argument");

        PlutusData one = new PlutusData.MapData(List.of(new PlutusData.Pair(PlutusData.bytes(new byte[]{1}), PlutusData.integer(1))));
        byte[] high = StateHarness.fill(28, 0xFF);
        PlutusData nameA = new PlutusData.MapData(List.of(new PlutusData.Pair(PlutusData.bytes(A), PlutusData.integer(1))));
        PlutusData unsortedNameOnly = new PlutusData.MapData(List.of(new PlutusData.Pair(PlutusData.bytes(high), nameA),
                new PlutusData.Pair(PlutusData.bytes(OTHER), one)));
        PlutusData ctxName = ScriptContextTestBuilder.minting(new PolicyId(A)).redeemer(PlutusData.constr(1, PlutusData.integer(3), unsortedNameOnly)).buildPlutusData();
        assertThrows(IllegalArgumentException.class, () -> AikenLeg.forBuild(ctxName, A, B, AikenLeg.OwnRefs.NONE), "a token name naming the script");
        assertEquals(ctx, AikenLeg.forBuild(ctx, A, A.clone(), AikenLeg.OwnRefs.NONE), "to itself is the identity");
    }
}
