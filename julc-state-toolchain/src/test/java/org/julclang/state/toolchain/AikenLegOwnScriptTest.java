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
 * value built from the harness's policy: each at its position in the value it encoded; #245 r3 C106). Any other mention,
 * or one in a map key, is refused, never translated; payloads of any depth are walked iteratively (C107).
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

    /** One reference: {@code value}'s occurrences at {@code paths}. */
    static AikenLeg.OwnRefs refs(PlutusData value, int[]... paths) {
        return new AikenLeg.OwnRefs(List.of(new AikenLeg.OwnRef(value, List.of(paths))));
    }

    static AikenLeg.OwnRefs refs(AikenLeg.OwnRef... rs) {
        return new AikenLeg.OwnRefs(List.of(rs));
    }

    @Test
    void declaredOccurrences_areRenamedInThePayloads_andNothingElse() {
        PlutusData redeemer = PlutusData.constr(0, PlutusData.bytes(A));
        // The typed encoder's references: the redeemer's bytes argument, and the datum's bytes field and credential.
        var refs = refs(new AikenLeg.OwnRef(redeemer, List.of(new int[]{0})), new AikenLeg.OwnRef(datum(), List.of(new int[]{0}, new int[]{1, 0, 0})));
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
        var onlyTheCredential = refs(datum(), new int[]{1, 0, 0});
        var e = assertThrows(IllegalArgumentException.class, () -> AikenLeg.forBuild(context(redeemer), A, B, onlyTheCredential));
        assertTrue(e.getMessage().contains("no such reference encoded"), e.getMessage());
        // The datum fully declared, the redeemer's argument not: still refused (the argument).
        var theDatum = refs(datum(), new int[]{0}, new int[]{1, 0, 0});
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
        var datumRef = new AikenLeg.OwnRef(datum(), List.of(new int[]{0}, new int[]{1, 0, 0}));
        var credentialOnly = refs(datumRef, new AikenLeg.OwnRef(credential(A), List.of(new int[]{0})));
        var e = assertThrows(IllegalArgumentException.class, () -> AikenLeg.forBuild(context(redeemer), A, B, credentialOnly));
        assertTrue(e.getMessage().contains("[1]"), "the opaque argument (field 1) is refused: " + e.getMessage());
        var both = refs(datumRef, new AikenLeg.OwnRef(redeemer, List.of(new int[]{0, 0}, new int[]{1})));
        PlutusData moved = AikenLeg.forBuild(context(redeemer), A, B, both);
        assertTrue(payloads(moved).contains(PlutusData.constr(0, credential(B), PlutusData.bytes(B))), "both occurrences renamed");
        var elsewhere = refs(datumRef, new AikenLeg.OwnRef(PlutusData.constr(7, credential(A)), List.of(new int[]{0, 0})));
        assertThrows(IllegalArgumentException.class, () -> AikenLeg.forBuild(context(redeemer), A, B, elsewhere));
        assertEquals(0, count(((PlutusData.ConstrData) AikenLeg.forBuild(context(plain), A, B, refs(datumRef))).fields().get(1), A),
                "a redeemer with no mention needs no declaration");
    }

    /**
     * #245 r3 C106: consecutive calls. The references of one evaluation are not inherited by the next: the scope a FourWay
     * holds is captured by the observer and cleared when the evaluation ends, so the next call's payload with the same
     * value, in an opaque position, is refused.
     */
    @Test
    void consecutiveCalls_doNotInheritReferences() {
        var scope = new AikenLeg.OwnScope();
        PlutusData first = PlutusData.constr(0, credential(A));
        var datumRef = new AikenLeg.OwnRef(datum(), List.of(new int[]{0}, new int[]{1, 0, 0}));
        scope.declare(datum(), List.of(new int[]{0}, new int[]{1, 0, 0}));
        scope.declare(first, List.of(new int[]{0, 0}));
        var call1 = scope.captured();
        assertEquals(2, call1.refs().size());
        AikenLeg.forBuild(context(first), A, B, call1);   // renamed
        scope.clear();                                  // the evaluation ended
        assertEquals(List.of(), scope.captured().refs());
        scope.declare(datum(), List.of(new int[]{0}, new int[]{1, 0, 0}));   // the second call's own state
        var call2 = scope.captured();
        var e = assertThrows(IllegalArgumentException.class, () -> AikenLeg.forBuild(context(first), A, B, call2));
        assertTrue(e.getMessage().contains("no such reference encoded"), e.getMessage());
        // The captured references are a snapshot: a later declaration does not reach an earlier capture.
        scope.declare(first, List.of(new int[]{0, 0}));
        assertEquals(1, call2.refs().size());
        assertEquals(refs(datumRef).refs().size(), call2.refs().size());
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
        f.raw(List.of(new org.julclang.state.dsl.v2.Interpreter.AddrV(JscV2M2FourWayTest.scriptCred(own), org.julclang.state.dsl.v2.Interpreter.Opt.NONE),
                Bytes.of(own), JscV2M2FourWayTest.keyCred(own), JscV2M2FourWayTest.scriptCred(OTHER)));
        var r = f.own.captured().refs();
        assertEquals(1, r.size(), "one top-level value");
        assertEquals(List.of("[0, 0, 0]", "[1]"), r.get(0).paths().stream().map(java.util.Arrays::toString).toList());
        f.java(Bytes.of(own));   // a top-level Java value declares by its D5 encoding
        assertEquals(2, f.own.captured().refs().size());
        Object ben = JscV2M2FourWayTest.wallet(JscV2M1aFourWayTest.BEN);
        // init(ben, a script guard of the own hash): its argument declares the hash; the call ends with no reference left.
        f.check("init", null, List.of(ben, JscV2M2FourWayTest.scriptCred(own)), JscV2M1aFourWayTest.at(JscV2M1aFourWayTest.OWNER, 0, 0),
                JscV2M1aFourWayTest.OWNER);
        assertEquals(List.of(), f.own.captured().refs(), "a call leaves no reference behind");
    }

    /** #245 r2 C101 (kept): with no declaration, a payload mention is refused. */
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
                refs(new AikenLeg.OwnRef(datum(), List.of(new int[]{0}, new int[]{1, 0, 0})), new AikenLeg.OwnRef(keyed, List.of(new int[]{0, 0})))));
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
        var leafParent = refs(PlutusData.constr(0, PlutusData.bytes(A)), new int[]{0});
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
     * ScriptContextsTest's runtime vectors through the observer's path: the runtime's wire value is renamed (the
     * retargeting's); a bytes argument or a token name equal to the hash, which this test did not encode as a reference, is
     * refused (never renamed).
     */
    @Test
    void scriptContextsVectors_throughTheObserverPath() {
        PlutusData wire = new PlutusData.MapData(List.of(new PlutusData.Pair(PlutusData.bytes(A),
                new PlutusData.MapData(List.of(new PlutusData.Pair(PlutusData.bytes(new byte[]{1}), PlutusData.integer(3)))))));
        PlutusData plain = ScriptContextTestBuilder.minting(new PolicyId(A)).redeemer(PlutusData.constr(1, PlutusData.integer(3), wire)).buildPlutusData();
        var r = (PlutusData.ConstrData) ((PlutusData.ConstrData) AikenLeg.forBuild(plain, A, B, AikenLeg.OwnRefs.NONE)).fields().get(1);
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
