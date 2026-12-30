package org.julclang.state.testkit;

import org.julclang.core.PlutusData;
import org.julclang.core.PlutusData.ConstrData;
import org.julclang.core.PlutusData.IntData;
import org.julclang.core.PlutusData.ListData;
import org.julclang.core.PlutusData.MapData;
import org.julclang.ledger.PolicyId;
import org.julclang.testkit.ScriptContextTestBuilder;
import org.junit.jupiter.api.Test;

import java.math.BigInteger;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/**
 * #253 r5 (the coordinator's structural gate): the edited pair of a raw edit is a translation of each other, byte for
 * byte. The shape is CounterV1's BurnInstance on an upgrade: the own policy burns the old instance while another policy
 * (the successor's) mints its instance, and the renamed own policy sorts after the other one, so the mint is re-sorted.
 */
class RawTranslationTest {
    static final byte[] JULC = StateHarness.fill(28, 0x19), AIKEN = StateHarness.fill(28, 0xFA), OTHER = StateHarness.fill(28, 0xF0);
    static final byte[] OLD = StateHarness.fill(32, 0x03), NEW = StateHarness.fill(32, 0x36);

    /** CounterV1's BurnInstance context (JuLC's build): mint {JULC: {OLD: -1}, OTHER: {NEW: 1}}. */
    static PlutusData burnPlusOtherMint() {
        // In ledger order, as the ledger encodes a mint (Value.merge does not sort): JULC (0x19…) before OTHER (0xF0…).
        MapData mint = new MapData(List.of(
                new PlutusData.Pair(new PlutusData.BytesData(JULC), new MapData(List.of(new PlutusData.Pair(new PlutusData.BytesData(OLD), new IntData(BigInteger.ONE.negate()))))),
                new PlutusData.Pair(new PlutusData.BytesData(OTHER), new MapData(List.of(new PlutusData.Pair(new PlutusData.BytesData(NEW), new IntData(BigInteger.ONE)))))));
        assertTrue(ScriptContexts.inLedgerOrder(mint));
        return withMint(ScriptContextTestBuilder.minting(new PolicyId(JULC)).redeemer(new ConstrData(1, List.of())).buildPlutusData(), mint);
    }

    static MapData mintOf(PlutusData ctx) {
        return (MapData) ((ConstrData) ((ConstrData) ctx).fields().get(0)).fields().get(4);
    }

    @Test
    void theTranslation_renamesTheHash_andReSortsTheValue() {
        PlutusData j = burnPlusOtherMint(), a = RawTranslation.translated(j, JULC, AIKEN);
        var before = mintOf(j).entries().stream().map(e -> ((PlutusData.BytesData) e.key()).value()[0]).toList();
        var keys = mintOf(a).entries().stream().map(e -> ((PlutusData.BytesData) e.key()).value()[0]).toList();
        assertEquals(List.of((byte) 0x19, (byte) 0xF0), before);
        assertEquals(List.of((byte) 0xF0, (byte) 0xFA), keys, "the renamed own policy sorts after the other one");
        assertNull(RawTranslation.checkBase(j, a, JULC, AIKEN));
    }

    @Test
    void theRepeatedKeyFamily_asPortedFrom262_editsTranslations_orHasNoTranslation() {
        // #262's family on the shape: each token map's edits are translations (the acceptances' map among them); the mint's
        // own policy repeated has none (the repeated policy sorts on either side of the other one by the hash's bytes).
        PlutusData j = burnPlusOtherMint(), a = RawTranslation.translated(j, JULC, AIKEN);
        var rename = RawContexts.renaming(JULC, AIKEN);
        int translations = 0, none = 0;
        boolean ownBurnZero = false;
        for (var v : RawContextsExtra.variants(j)) {
            if (!v.list().equals("maps")) continue;
            PlutusData je = v.edit().apply(j, k -> k);
            String why = RawTranslation.check(j, a, je, v.edit().apply(a, rename), JULC, AIKEN);
            if (why == null) {
                translations++;
                var own = (MapData) mintOf(je).entries().get(0).value();
                if (v.name().endsWith("value 0") && own.entries().size() == 2) ownBurnZero = true;
            } else {
                assertTrue(why.startsWith("untranslatable: a map naming the script as a key out of order"), v.name() + ": " + why);
                assertEquals(3, mintOf(je).entries().size(), v.name());
                none++;
            }
        }
        assertTrue(ownBurnZero, "the own burn map's value-0 edit (the acceptances' edit) is a translation");
        assertTrue(translations >= 4 && none == 1, translations + " translations, " + none + " without one");
    }

    /** The pre-#262 family: the depth-first n-th map of whichever context it edits, its first key captured from the listed one. */
    static PlutusData misIndexed(PlutusData ctx, int n, PlutusData.Pair captured) {
        int[] seen = {0};
        return edit(ctx, n, seen, captured);
    }

    private static PlutusData edit(PlutusData d, int n, int[] seen, PlutusData.Pair captured) {
        return switch (d) {
            case MapData m -> {
                if (seen[0]++ == n) {
                    var es = new ArrayList<>(m.entries());
                    es.add(new PlutusData.Pair(captured.key(), new IntData(BigInteger.ZERO)));
                    yield new MapData(es);
                }
                var es = new ArrayList<PlutusData.Pair>();
                for (var e : m.entries()) {
                    PlutusData k = edit(e.key(), n, seen, captured);
                    es.add(new PlutusData.Pair(k, edit(e.value(), n, seen, captured)));
                }
                yield new MapData(es);
            }
            case ConstrData c -> {
                var fs = new ArrayList<PlutusData>();
                for (PlutusData f : c.fields()) fs.add(edit(f, n, seen, captured));
                yield new ConstrData(c.tag(), fs);
            }
            case ListData l -> {
                var xs = new ArrayList<PlutusData>();
                for (PlutusData x : l.items()) xs.add(edit(x, n, seen, captured));
                yield new ListData(xs);
            }
            default -> d;
        };
    }

    @Test
    void aMisIndexedFamily_onTheBurnPlusOtherMint_isUntranslated() {
        // The two acceptances' cause (CounterV1 and TallyV1 MINT #1): JuLC's own burn map {OLD: -1} gains {OLD: 0}, while the
        // Aiken edit puts {OLD: 0} in the other policy's map (the n-th map there), so the Aiken burn map is never edited.
        PlutusData j = burnPlusOtherMint(), a = RawTranslation.translated(j, JULC, AIKEN);
        MapData ownBurn = (MapData) mintOf(j).entries().get(0).value();
        int n = 0;
        var maps = new ArrayList<MapData>();
        collect(j, maps);
        for (int i = 0; i < maps.size(); i++) if (maps.get(i).entries().equals(ownBurn.entries())) n = i;
        var captured = ownBurn.entries().get(0);
        PlutusData je = misIndexed(j, n, captured), ae = misIndexed(a, n, captured);
        String why = RawTranslation.check(j, a, je, ae, JULC, AIKEN);
        assertNotNull(why, "a mis-indexed family's pair is refused");
        assertTrue(why.startsWith("untranslated"), why);
        // The right map (found by path) with its key captured from the listed context is refused too: the own burn map's
        // first token repeated with the other token's name.
        var otherToken = ((MapData) mintOf(j).entries().get(1).value()).entries().get(0);
        PlutusData jt = withMint(j, new MapData(List.of(new PlutusData.Pair(mintOf(j).entries().get(0).key(), appendTo(ownBurn, ownBurn.entries().get(0))),
                mintOf(j).entries().get(1))));
        PlutusData at = withMint(a, new MapData(List.of(mintOf(a).entries().get(0),
                new PlutusData.Pair(mintOf(a).entries().get(1).key(), appendTo(ownBurn, otherToken)))));
        assertNotNull(RawTranslation.checkEdit(jt, at, JULC, AIKEN));
        PlutusData right = withMint(a, new MapData(List.of(mintOf(a).entries().get(0),
                new PlutusData.Pair(mintOf(a).entries().get(1).key(), appendTo(ownBurn, ownBurn.entries().get(0))))));
        assertNull(RawTranslation.checkEdit(jt, right, JULC, AIKEN), "the same token repeated under the renamed policy: a translation");
    }

    private static MapData appendTo(MapData m, PlutusData.Pair p) {
        var es = new ArrayList<>(m.entries());
        es.add(p);
        return new MapData(es);
    }

    private static PlutusData withMint(PlutusData ctx, MapData mint) {
        var sc = (ConstrData) ctx;
        var info = (ConstrData) sc.fields().get(0);
        var fs = new ArrayList<>(info.fields());
        fs.set(4, mint);
        return new ConstrData(sc.tag(), List.of(new ConstrData(info.tag(), fs), sc.fields().get(1), sc.fields().get(2)));
    }

    private static void collect(PlutusData d, List<MapData> out) {
        switch (d) {
            case MapData m -> {
                out.add(m);
                for (var e : m.entries()) {
                    collect(e.key(), out);
                    collect(e.value(), out);
                }
            }
            case ConstrData c -> c.fields().forEach(f -> collect(f, out));
            case ListData l -> l.items().forEach(f -> collect(f, out));
            default -> { }
        }
    }

    @Test
    void anInPlaceEdit_ofAReSortedValue_isATranslation_andAPositionalOneIsNot() {
        // A quantity replaced in place (by the entry, renamed) is a translation; the same edit by the entry's position
        // (entry 0 of the mint in each context: the own policy in JuLC's, the other one in Aiken's) is not.
        PlutusData j = burnPlusOtherMint(), a = RawTranslation.translated(j, JULC, AIKEN);
        var jm = mintOf(j).entries();
        var am = mintOf(a).entries();
        PlutusData tag = new ConstrData(87, List.of());
        PlutusData je = withMint(j, new MapData(List.of(new PlutusData.Pair(jm.get(0).key(), new MapData(List.of(new PlutusData.Pair(new PlutusData.BytesData(OLD), tag))))
                , jm.get(1))));
        PlutusData ae = withMint(a, new MapData(List.of(am.get(0), new PlutusData.Pair(am.get(1).key(), new MapData(List.of(new PlutusData.Pair(new PlutusData.BytesData(OLD), tag)))))));
        assertNull(RawTranslation.checkEdit(je, ae, JULC, AIKEN));
        PlutusData positional = withMint(a, new MapData(List.of(new PlutusData.Pair(am.get(0).key(), new MapData(List.of(new PlutusData.Pair(new PlutusData.BytesData(NEW), tag)))),
                am.get(1))));
        assertNotNull(RawTranslation.checkEdit(je, positional, JULC, AIKEN));
    }

    @Test
    void aRepeatOrAMalformedEntry_isTranslated_whereTheOrderAllowsIt() {
        PlutusData j = burnPlusOtherMint(), a = RawTranslation.translated(j, JULC, AIKEN);
        var jm = mintOf(j).entries();
        var am = mintOf(a).entries();
        // The other policy repeated last: the renamed own policy keeps no order against it (0x19 < 0xF0 < 0xFA). The own
        // entry moves to its order point ([F0, F0, FA]), which is not the other build's edit of its base ([F0, FA, F0]).
        assertNotNull(RawTranslation.checkEdit(withMint(j, appendTo(mintOf(j), jm.get(1))), withMint(a, appendTo(mintOf(a), am.get(0))), JULC, AIKEN));
        // The own policy repeated last ([19, F0, 19]): its entries do not stand together, so there is no order point.
        assertTrue(RawTranslation.checkEdit(withMint(j, appendTo(mintOf(j), jm.get(0))), withMint(a, appendTo(mintOf(a), am.get(1))), JULC, AIKEN)
                .startsWith("untranslatable"));
        // With a policy that sorts alike against both hashes (0x05 < 0x19 and 0x05 < 0xFA), a repeat is renamed in place.
        byte[] low = StateHarness.fill(28, 0x05);
        var lowEntry = new PlutusData.Pair(new PlutusData.BytesData(low), new MapData(List.of()));
        PlutusData jl = withMint(j, new MapData(List.of(lowEntry, jm.get(0), lowEntry)));
        PlutusData al = withMint(a, new MapData(List.of(lowEntry, am.get(1), lowEntry)));
        assertNull(RawTranslation.checkEdit(jl, al, JULC, AIKEN));
        // A malformed entry first (an integer key): the byte-string keys re-sorted in their places, the malformed one first.
        var bad = new PlutusData.Pair(new IntData(BigInteger.valueOf(7)), new IntData(BigInteger.ONE));
        PlutusData jb = withMint(j, new MapData(List.of(bad, jm.get(0), jm.get(1))));
        assertNull(RawTranslation.checkEdit(jb, withMint(a, new MapData(List.of(bad, am.get(0), am.get(1)))), JULC, AIKEN));
        assertNotNull(RawTranslation.checkEdit(jb, withMint(a, new MapData(List.of(am.get(0), bad, am.get(1)))), JULC, AIKEN));
        // The own policy's key replaced by an integer: where it stands depends on the hash; the pair by position is refused.
        PlutusData jk = withMint(j, new MapData(List.of(bad, jm.get(1))));
        assertNotNull(RawTranslation.checkEdit(jk, withMint(a, new MapData(List.of(am.get(0), bad))), JULC, AIKEN));
    }

    @Test
    void theLegsOwnRenaming_isLearnedOnTheBasePair_andAnEditCarryingTheListedOne_isRefused() {
        // A governor's approval names a target, a hash of the own purpose (so of the script): the leg renames it besides the
        // hash. The renaming is learned on the base pair (never from a map's key), and an edit must be translated by it.
        byte[] tj = StateHarness.fill(28, 0x21), ta = StateHarness.fill(28, 0x22);
        PlutusData approvals = new ConstrData(0, List.of(new ListData(List.of(new ConstrData(0, List.of(new PlutusData.BytesData(JULC), new PlutusData.BytesData(tj)))))));
        PlutusData j = withRedeemer(burnPlusOtherMint(), approvals);
        PlutusData a = withRedeemer(RawTranslation.translated(burnPlusOtherMint(), JULC, AIKEN),
                new ConstrData(0, List.of(new ListData(List.of(new ConstrData(0, List.of(new PlutusData.BytesData(AIKEN), new PlutusData.BytesData(ta))))))));
        assertNotNull(RawTranslation.checkBase(j, a, RawTranslation.Renaming.of(JULC, AIKEN)), "by the hash alone the base pair differs");
        var r = RawTranslation.learn(j, a, JULC, AIKEN);
        assertEquals(2, r.pairs().size());
        assertNull(RawTranslation.checkBase(j, a, r));
        // The target moved into the mint's other token name: translated, the edit holds the renamed target.
        PlutusData je = withMint(j, new MapData(List.of(mintOf(j).entries().get(0), new PlutusData.Pair(mintOf(j).entries().get(1).key(),
                new MapData(List.of(new PlutusData.Pair(new PlutusData.BytesData(tj), new IntData(BigInteger.ONE))))))));
        PlutusData right = withMint(a, new MapData(List.of(new PlutusData.Pair(mintOf(a).entries().get(0).key(),
                new MapData(List.of(new PlutusData.Pair(new PlutusData.BytesData(ta), new IntData(BigInteger.ONE))))), mintOf(a).entries().get(1))));
        PlutusData captured = withMint(a, new MapData(List.of(new PlutusData.Pair(mintOf(a).entries().get(0).key(),
                new MapData(List.of(new PlutusData.Pair(new PlutusData.BytesData(tj), new IntData(BigInteger.ONE))))), mintOf(a).entries().get(1))));
        assertNull(RawTranslation.checkEdit(je, right, r));
        assertNotNull(RawTranslation.checkEdit(je, captured, r), "the listed context's target carried into the other edit");
        // A byte string the base pair renames two ways is not learned (the base check then fails).
        PlutusData twice = withRedeemer(a, new ConstrData(0, List.of(new ListData(List.of(new ConstrData(0, List.of(new PlutusData.BytesData(AIKEN), new PlutusData.BytesData(ta))),
                new ConstrData(0, List.of(new PlutusData.BytesData(AIKEN), new PlutusData.BytesData(OTHER))))))));
        PlutusData jTwice = withRedeemer(j, new ConstrData(0, List.of(new ListData(List.of(new ConstrData(0, List.of(new PlutusData.BytesData(JULC), new PlutusData.BytesData(tj))),
                new ConstrData(0, List.of(new PlutusData.BytesData(JULC), new PlutusData.BytesData(tj))))))));
        var r2 = RawTranslation.learn(jTwice, twice, JULC, AIKEN);
        assertEquals(1, r2.pairs().size());
        assertNotNull(RawTranslation.checkBase(jTwice, twice, r2));
        // r35, one-to-one: two values renamed to one are not learned, neither of them (the base check then fails).
        byte[] tk = StateHarness.fill(28, 0x23);
        PlutusData jTwo = withRedeemer(j, approvalsOf(JULC, tj, tk));
        PlutusData aTwo = withRedeemer(a, approvalsOf(AIKEN, ta, ta));
        var r3 = RawTranslation.learn(jTwo, aTwo, JULC, AIKEN);
        assertEquals(1, r3.pairs().size(), "neither of two values renamed to one is learned");
        assertNotNull(RawTranslation.checkBase(jTwo, aTwo, r3));
        // Nor a value renamed to one the JuLC base holds as itself (the identity keeps that one: two values would meet).
        PlutusData jHeld = withRedeemer(j, approvalsOf(JULC, tj, ta));
        PlutusData aHeld = withRedeemer(a, approvalsOf(AIKEN, ta, ta));
        var r4 = RawTranslation.learn(jHeld, aHeld, JULC, AIKEN);
        assertEquals(1, r4.pairs().size(), "a value renamed to one the JuLC base holds is not learned");
        assertNotNull(RawTranslation.checkBase(jHeld, aHeld, r4));
        // Nor a value renamed to the script's own hash (the hash's target).
        PlutusData jHash = withRedeemer(j, approvalsOf(JULC, tj, tk));
        PlutusData aHash = withRedeemer(a, approvalsOf(AIKEN, ta, AIKEN));
        var r5 = RawTranslation.learn(jHash, aHash, JULC, AIKEN);
        assertFalse(r5.renames(tk), "a value renamed to the hash's own target is not learned");
        assertNotNull(RawTranslation.checkBase(jHash, aHash, r5));
        // The one-to-one control: two values renamed to two values are both learned.
        PlutusData aBoth = withRedeemer(a, approvalsOf(AIKEN, ta, StateHarness.fill(28, 0x24)));
        var r6 = RawTranslation.learn(jTwo, aBoth, JULC, AIKEN);
        assertEquals(3, r6.pairs().size());
        assertNull(RawTranslation.checkBase(jTwo, aBoth, r6));
    }

    /** A governor's approvals naming {@code script} with two targets. */
    private static PlutusData approvalsOf(byte[] script, byte[] t1, byte[] t2) {
        return new ConstrData(0, List.of(new ListData(List.of(
                new ConstrData(0, List.of(new PlutusData.BytesData(script), new PlutusData.BytesData(t1))),
                new ConstrData(0, List.of(new PlutusData.BytesData(script), new PlutusData.BytesData(t2)))))));
    }

    private static PlutusData withRedeemer(PlutusData ctx, PlutusData redeemer) {
        var sc = (ConstrData) ctx;
        return new ConstrData(sc.tag(), List.of(sc.fields().get(0), redeemer, sc.fields().get(2)));
    }

    /** The variant of {@code ctx}'s raw edits named {@code name}. */
    static RawContexts.Variant variant(PlutusData ctx, String name) {
        var all = new ArrayList<>(RawContexts.variants(ctx));
        all.addAll(RawContextsExtra.variants(ctx));
        return all.stream().filter(v -> (v.list() + ": " + v.name()).equals(name)).findFirst()
                .orElseThrow(() -> new AssertionError("no variant " + name));
    }

    static RawTranslation.Verdict classified(PlutusData j, PlutusData a, RawContexts.Variant v) {
        var r = RawTranslation.learn(j, a, JULC, AIKEN);
        return RawTranslation.classify(j, RawTranslation.checkBase(j, a, r), v.edit().apply(j, k -> k), v.edit().apply(a, RawContexts.renaming(JULC, AIKEN)),
                r, JULC, v.edit());
    }

    @Test
    void onTheUpgradeShape_aRewrittenFamily_isPaired_andTheOrderDependentEdit_isUnpaired() {
        // CounterV1's upgrade shape: the own policy (0x19…, 0xFA… in the other build) on either side of the successor's (0xF0…).
        PlutusData j = burnPlusOtherMint(), a = RawTranslation.translated(j, JULC, AIKEN);
        String own = "mint: value: policy " + HexFormat.of().formatHex(JULC).substring(0, 8) + "…";
        // (b) the rewritten family: the own policy repeated next to itself, a translated pair.
        assertEquals(RawTranslation.Kind.PAIRED, classified(j, a, variant(j, own + " repeated next to itself")).kind());
        // The whole value reversed: descending in both builds, the own entry at its order point: a translated pair.
        assertEquals(RawTranslation.Kind.PAIRED, classified(j, a, variant(j, "mint: value: policies reversed")).kind());
        // The own policy repeated last, and its key replaced by an integer: where they stand depends on the hash: unpaired.
        assertEquals(RawTranslation.Kind.ORDER_DEPENDENT, classified(j, a, variant(j, own + " repeated")).kind());
        assertEquals(RawTranslation.Kind.ORDER_DEPENDENT, classified(j, a, variant(j, own + " key replaced by an integer")).kind());
    }

    /** {@code v} on {@code j}, against {@code other} (the other build's edited context, as the test builds it). */
    static RawTranslation.Verdict classifiedAgainst(PlutusData j, PlutusData a, RawContexts.Variant v, PlutusData other) {
        var r = RawTranslation.learn(j, a, JULC, AIKEN);
        return RawTranslation.classify(j, RawTranslation.checkBase(j, a, r), v.edit().apply(j, k -> k), other, r, JULC, v.edit());
    }

    /**
     * #253 r7 (the C212 regression, the coordinator's ruling): a key the renamed one crosses (OTHER, 0xF0…, between the
     * JuLC policy 0x19… and the other build's 0xFA…), itself edited in place (its key replaced by an integer), is the
     * same edit carried through the base pair's permutation: order-dependent (never a pair). Before the fix C212's
     * explanation by the edit failed (the edit map renames a key, but nothing it holds crosses it) and the edit was
     * untranslated. Negatives stay untranslated: the other build's edit at another place, with another value, with an
     * extra entry, a base where no key crosses the renamed one, and the replaced key's type changed (bytes of the same
     * number instead of the integer).
     */
    @Test
    void aKeyTheRenamedOneCrosses_editedInPlace_isOrderDependent_byTheBasesPermutation() {
        PlutusData j = burnPlusOtherMint(), a = RawTranslation.translated(j, JULC, AIKEN);
        var v = variant(j, "mint: value: policy " + HexFormat.of().formatHex(OTHER).substring(0, 8) + "… key replaced by an integer");
        PlutusData ok = v.edit().apply(a, RawContexts.renaming(JULC, AIKEN));
        MapData m = mintOf(ok);
        assertEquals(2, m.entries().size());
        assertInstanceOf(IntData.class, m.entries().get(0).key(), "the other build's edit: the integer first (OTHER sorts before AIKEN)");
        var verdict = classifiedAgainst(j, a, v, ok);
        assertEquals(RawTranslation.Kind.ORDER_DEPENDENT, verdict.kind(), verdict.why());

        var integer = m.entries().get(0);
        var aiken = m.entries().get(1);
        BigInteger n = ((IntData) integer.key()).value();
        // At another place: the other build replaced the AIKEN key instead (OTHER kept).
        var otherPlace = withMint(ok, new MapData(List.of(new PlutusData.Pair(new PlutusData.BytesData(OTHER), integer.value()),
                new PlutusData.Pair(new IntData(n), aiken.value()))));
        // Another value under the replaced key.
        var otherValue = withMint(ok, new MapData(List.of(new PlutusData.Pair(integer.key(), new MapData(List.of(
                new PlutusData.Pair(new PlutusData.BytesData(NEW), new IntData(BigInteger.TWO))))), aiken)));
        // An extra entry.
        var extra = withMint(ok, new MapData(List.of(integer, aiken, new PlutusData.Pair(new IntData(n.add(BigInteger.ONE)), integer.value()))));
        // The replaced key's type: bytes of the same number.
        var bytesKey = withMint(ok, new MapData(List.of(new PlutusData.Pair(new PlutusData.BytesData(n.toByteArray()), integer.value()), aiken)));
        for (var c : List.of(otherPlace, otherValue, extra, bytesKey)) {
            var w = classifiedAgainst(j, a, v, c);
            assertEquals(RawTranslation.Kind.UNTRANSLATED, w.kind(), mintOf(c) + ": " + w.why());
        }
        // A base where no key crosses the renamed one (a policy before both): the edit in place is a pair; the other build's
        // edit in another order is explained by nothing.
        byte[] low = StateHarness.fill(28, 0x05);
        MapData lowMint = new MapData(List.of(
                new PlutusData.Pair(new PlutusData.BytesData(low), new MapData(List.of(new PlutusData.Pair(new PlutusData.BytesData(NEW), new IntData(BigInteger.ONE))))),
                new PlutusData.Pair(new PlutusData.BytesData(JULC), new MapData(List.of(new PlutusData.Pair(new PlutusData.BytesData(OLD), new IntData(BigInteger.ONE.negate())))))));
        PlutusData jl = withMint(j, lowMint), al = RawTranslation.translated(jl, JULC, AIKEN);
        var vl = variant(jl, "mint: value: policy " + HexFormat.of().formatHex(low).substring(0, 8) + "… key replaced by an integer");
        PlutusData okl = vl.edit().apply(al, RawContexts.renaming(JULC, AIKEN));
        assertEquals(RawTranslation.Kind.PAIRED, classifiedAgainst(jl, al, vl, okl).kind(), "no key crosses: the edit in place is a pair");
        var ml = mintOf(okl).entries();
        var swapped = withMint(okl, new MapData(List.of(ml.get(1), ml.get(0))));
        var w = classifiedAgainst(jl, al, vl, swapped);
        assertEquals(RawTranslation.Kind.UNTRANSLATED, w.kind(), "no inversion in the base: " + w.why());
    }

    @Test
    void aMisIndexedFamily_isUntranslated_notOrderDependent() {
        // The pre-#262 family on the upgrade shape: the JuLC edit adds {OLD: 0} to the own burn map, the other build's to the
        // successor's map. The two mints hold different entries, not the same ones in another order: untranslated, never
        // order-dependent (so never the unpaired set).
        PlutusData j = burnPlusOtherMint(), a = RawTranslation.translated(j, JULC, AIKEN);
        MapData ownBurn = (MapData) mintOf(j).entries().get(0).value();
        var captured = ownBurn.entries().get(0);
        int n = -1;
        var maps = new ArrayList<MapData>();
        collect(j, maps);
        for (int i = 0; i < maps.size(); i++) if (maps.get(i) == ownBurn) n = i;
        int at = n;
        RawContexts.Edit misIndexed = (c, k) -> misIndexed(c, at, captured);
        var r = RawTranslation.learn(j, a, JULC, AIKEN);
        var verdict = RawTranslation.classify(j, null, misIndexed.apply(j, k -> k), misIndexed.apply(a, RawContexts.renaming(JULC, AIKEN)), r, JULC, misIndexed);
        assertEquals(RawTranslation.Kind.UNTRANSLATED, verdict.kind(), verdict.why());
    }

    // ---- #253 ADR r34 F54: a pair is two edits, each changing its own base at places that are each other's.

    private static PlutusData.Pair entry(byte[] k, long q) {
        return new PlutusData.Pair(new PlutusData.BytesData(k), new IntData(BigInteger.valueOf(q)));
    }

    private static MapData reversed(MapData m) {
        var es = new ArrayList<>(m.entries());
        java.util.Collections.reverse(es);
        return new MapData(es);
    }

    @Test
    void f54_aOneSidedNoOp_isNeverAPair_andTwoNoOps_areNoEdit() {
        PlutusData j = burnPlusOtherMint(), a = RawTranslation.translated(j, JULC, AIKEN);
        var r = RawTranslation.learn(j, a, JULC, AIKEN);
        String base = RawTranslation.checkBase(j, a, r);
        assertNull(base);
        // Fable's case: the JuLC edit swaps the policies ({OTHER, JULC}); the other build's "edit" leaves its base ({OTHER, AIKEN}).
        var oneSided = RawTranslation.classify(j, base, withMint(j, reversed(mintOf(j))), a, r, JULC, null);
        assertEquals(RawTranslation.Kind.UNTRANSLATED, oneSided.kind(), oneSided.why());
        assertTrue(oneSided.why().startsWith("vacuous on one side"), oneSided.why());
        // The other way round: the JuLC edit changes nothing, the other build's swaps.
        var otherSide = RawTranslation.classify(j, base, j, withMint(a, reversed(mintOf(a))), r, JULC, null);
        assertEquals(RawTranslation.Kind.UNTRANSLATED, otherSide.kind(), otherSide.why());
        // Neither changes anything: no edit at all (never evaluated, never coverage).
        assertEquals(RawTranslation.Kind.VACUOUS, RawTranslation.classify(j, base, j, a, r, JULC, null).kind());
        // Both swapped: a pair (the swap moves the own entry to its order point in both builds).
        assertEquals(RawTranslation.Kind.PAIRED, RawTranslation.classify(j, base, withMint(j, reversed(mintOf(j))), withMint(a, reversed(mintOf(a))),
                r, JULC, null).kind());
    }

    @Test
    void f54_aRealEdit_theTranslationErases_isNeverAPair() {
        // A renaming that is not one to one (two byte strings to one): the JuLC edit replaces the hash by the other, which
        // the translation maps where the hash goes, so the translation alone pairs it with the other build's no-op.
        byte[] x = StateHarness.fill(28, 0x22);
        var pairs = new java.util.LinkedHashMap<String, byte[]>();
        pairs.put(HexFormat.of().formatHex(JULC), AIKEN);
        pairs.put(HexFormat.of().formatHex(x), AIKEN);
        var r = new RawTranslation.Renaming(pairs);
        PlutusData jb = new ConstrData(0, List.of(new PlutusData.BytesData(JULC), new IntData(BigInteger.ONE)));
        PlutusData ob = RawTranslation.translated(jb, r);
        PlutusData jc = new ConstrData(0, List.of(new PlutusData.BytesData(x), new IntData(BigInteger.ONE)));
        assertNull(RawTranslation.checkEdit(jc, ob, r), "the translation alone pairs them");
        var v = RawTranslation.classify(jb, null, jc, ob, r, JULC, null);
        assertEquals(RawTranslation.Kind.UNTRANSLATED, v.kind(), v.why());
        assertTrue(v.why().startsWith("vacuous on one side"), v.why());
    }

    @Test
    void f54_aReorderedMap_isNeverTranslatedByReSorting() {
        // A base map out of order (descending: OTHER 0xF0… before JULC 0x19…; the other build's {AIKEN, OTHER}, placed in the
        // same orientation); the edit sorts it. The JuLC edit is ascending, so its translation re-sorts it, and the pair
        // compares equal; the map form is tied to the edit: a map the edit reordered is never re-sorted.
        PlutusData jb = new ConstrData(0, List.of(new MapData(List.of(entry(OTHER, 1), entry(JULC, 2)))));
        var r = RawTranslation.Renaming.of(JULC, AIKEN);
        PlutusData ob = RawTranslation.translated(jb, r);
        RawContexts.Edit sorted = (c, k) -> {
            var es = new ArrayList<>(((MapData) ((ConstrData) c).fields().get(0)).entries());
            es.sort((p, q) -> java.util.Arrays.compareUnsigned(((PlutusData.BytesData) p.key()).value(), ((PlutusData.BytesData) q.key()).value()));
            return new ConstrData(0, List.of(new MapData(es)));
        };
        PlutusData jc = sorted.apply(jb, k -> k), oc = sorted.apply(ob, k -> k);
        assertNull(RawTranslation.checkEdit(jc, oc, r), "the translation alone pairs them");
        var v = RawTranslation.classify(jb, null, jc, oc, r, JULC, sorted);
        assertEquals(RawTranslation.Kind.UNTRANSLATED, v.kind(), v.why());
        assertTrue(v.why().contains("re-sorting"), v.why());
    }

    @Test
    void f54_theR5Faults_areUntranslated() {
        PlutusData j = burnPlusOtherMint(), a = RawTranslation.translated(j, JULC, AIKEN);
        var r = RawTranslation.learn(j, a, JULC, AIKEN);
        // Captured fronts: a family that puts an entry of the listed (JuLC) context in front, in both builds.
        var front = mintOf(j).entries().get(0);
        RawContexts.Edit captured = (c, k) -> {
            var es = new ArrayList<PlutusData.Pair>();
            es.add(front);
            es.addAll(mintOf(c).entries());
            return withMint(c, new MapData(es));
        };
        // malformedCopies (C190): a malformed copy of the listed context's entry, in both builds.
        var copy = new PlutusData.Pair(front.key(), new MapData(List.of(new PlutusData.Pair(new PlutusData.BytesData(OLD), new PlutusData.BytesData(OLD)))));
        RawContexts.Edit malformed = (c, k) -> {
            var es = new ArrayList<PlutusData.Pair>();
            es.add(copy);
            es.addAll(mintOf(c).entries());
            return withMint(c, new MapData(es));
        };
        // repeatedKeys before #262: "map #n: its first key repeated last" by depth-first index, the n of the JuLC context.
        MapData ownBurn = (MapData) mintOf(j).entries().get(0).value();
        var maps = new ArrayList<MapData>();
        collect(j, maps);
        int n = -1;
        for (int i = 0; i < maps.size(); i++) if (maps.get(i) == ownBurn) n = i;
        int at = n;
        RawContexts.Edit byIndex = (c, k) -> misIndexed(c, at, ownBurn.entries().get(0));
        for (var e : List.of(captured, malformed, byIndex)) {
            var v = RawTranslation.classify(j, null, e.apply(j, k -> k), e.apply(a, RawContexts.renaming(JULC, AIKEN)), r, JULC, e);
            assertEquals(RawTranslation.Kind.UNTRANSLATED, v.kind(), v.why());
        }
    }

    // ---- #253 r6 C211, C212 (Codex): source-key identity and the order the translation explains.

    private static PlutusData.Pair at(byte[] k, long q) {
        return new PlutusData.Pair(new PlutusData.BytesData(k), new IntData(BigInteger.valueOf(q)));
    }

    private static PlutusData one(MapData m, long leaf) {
        return new ConstrData(0, List.of(m, new IntData(BigInteger.valueOf(leaf))));
    }

    private static MapData map(PlutusData.Pair... es) {
        return new MapData(List.of(es));
    }

    @Test
    void c211_aKeySubstitution_aRenamingMakesOne_isNeverVacuousNorAPair() {
        // Codex's case: 10 -> 30 and 11 -> 30 (two values to one; learn no longer learns it, see the r35 regressions).
        byte[] k10 = StateHarness.fill(28, 0x10), k11 = StateHarness.fill(28, 0x11), k30 = StateHarness.fill(28, 0x30);
        var pairs = new java.util.LinkedHashMap<String, byte[]>();
        pairs.put(HexFormat.of().formatHex(JULC), AIKEN);
        pairs.put(HexFormat.of().formatHex(k10), k30);
        pairs.put(HexFormat.of().formatHex(k11), k30);
        var r = new RawTranslation.Renaming(pairs);
        PlutusData jb = one(map(at(k10, 1)), 1), ob = RawTranslation.translated(jb, r);
        // The key replaced (10 by 11), the other build's edit none: once VACUOUS (the renamed keys compared).
        var v1 = RawTranslation.classify(jb, null, one(map(at(k11, 1)), 1), ob, r, JULC, null);
        assertEquals(RawTranslation.Kind.UNTRANSLATED, v1.kind(), v1.why());
        assertTrue(v1.why().startsWith("vacuous on one side"), v1.why());
        // The same replacement with a leaf edit beside it, the other build's the leaf edit only: once PAIRED.
        var v2 = RawTranslation.classify(jb, null, one(map(at(k11, 1)), 2), one(map(at(k30, 1)), 2), r, JULC, null);
        assertEquals(RawTranslation.Kind.UNTRANSLATED, v2.kind(), v2.why());
        assertTrue(v2.why().contains("not one to one"), v2.why());
        // The control: the leaf edit alone on both sides is a pair.
        assertEquals(RawTranslation.Kind.PAIRED, RawTranslation.classify(jb, null, one(map(at(k10, 1)), 2), one(map(at(k30, 1)), 2), r, JULC, null).kind());
    }

    @Test
    void c212_noActualPairInverts_isNeverOrderDependent() {
        // Codex's case: 5 -> 20 and 10 -> 30, base keys [5, 10] and [20, 30] (their order kept); edits [5, 10, 5] and
        // [20, 20, 30]: the same entries in another order, but no pair of the JuLC keys inverts: untranslated.
        byte[] k5 = StateHarness.fill(28, 0x05), k10 = StateHarness.fill(28, 0x10), k20 = StateHarness.fill(28, 0x20), k30 = StateHarness.fill(28, 0x30);
        var pairs = new java.util.LinkedHashMap<String, byte[]>();
        pairs.put(HexFormat.of().formatHex(k5), k20);
        pairs.put(HexFormat.of().formatHex(k10), k30);
        var r = new RawTranslation.Renaming(pairs);
        PlutusData jb = one(map(at(k5, 1), at(k10, 1)), 0), ob = RawTranslation.translated(jb, r);
        assertTrue(RawTranslation.same(ob, one(map(at(k20, 1), at(k30, 1)), 0)));
        var v = RawTranslation.classify(jb, null, one(map(at(k5, 1), at(k10, 1), at(k5, 1)), 0), one(map(at(k20, 1), at(k20, 1), at(k30, 1)), 0), r, k5, null);
        assertEquals(RawTranslation.Kind.UNTRANSLATED, v.kind(), v.why());
    }

    @Test
    void c212_aReplacedKey_keepsTheCorrespondenceOfTheEntryItReplaces() {
        // A flipped base: JULC (0x19) before M (0x80) and OTHER (0xF0); AIKEN (0xFA) sorts last: [M, OTHER, AIKEN].
        byte[] m = StateHarness.fill(28, 0x80);
        var r = RawTranslation.Renaming.of(JULC, AIKEN);
        PlutusData jb = one(map(at(JULC, 1), at(m, 3), at(OTHER, 2)), 0), ob = RawTranslation.translated(jb, r);
        assertTrue(RawTranslation.same(ob, one(map(at(m, 3), at(OTHER, 2), at(AIKEN, 1)), 0)));
        var integer = new PlutusData.Pair(new IntData(BigInteger.valueOf(7)), new IntData(BigInteger.ONE));
        PlutusData jc = one(new MapData(List.of(integer, at(m, 3), at(OTHER, 2))), 0);
        // The own key replaced in place by an integer in both builds: the entry keeps its place's correspondence.
        var right = RawTranslation.classify(jb, null, jc, one(new MapData(List.of(at(m, 3), at(OTHER, 2), integer)), 0), r, JULC, null);
        assertEquals(RawTranslation.Kind.ORDER_DEPENDENT, right.kind(), right.why());
        // The same entries, the replaced one elsewhere: no permutation of the translation's.
        var wrong = RawTranslation.classify(jb, null, jc, one(new MapData(List.of(at(m, 3), integer, at(OTHER, 2))), 0), r, JULC, null);
        assertEquals(RawTranslation.Kind.UNTRANSLATED, wrong.kind(), wrong.why());
        // Codex's case: the whole flipped map replaced by unrelated keys, in other orders: untranslated.
        byte[] k40 = StateHarness.fill(28, 0x40), k50 = StateHarness.fill(28, 0x50);
        PlutusData jb2 = one(map(at(JULC, 1), at(OTHER, 2)), 0), ob2 = RawTranslation.translated(jb2, r);
        var whole = RawTranslation.classify(jb2, null, one(map(at(k40, 1), at(k50, 2)), 0), one(map(at(k50, 2), at(k40, 1)), 0), r, JULC, null);
        assertEquals(RawTranslation.Kind.UNTRANSLATED, whole.kind(), whole.why());
        assertNotNull(ob2);
        // The own key repeated last: only the renamed entries move; the others keep their relative order.
        PlutusData rep = one(map(at(JULC, 1), at(m, 3), at(OTHER, 2), at(JULC, 1)), 0);
        var repeated = RawTranslation.classify(jb, null, rep, one(map(at(m, 3), at(OTHER, 2), at(AIKEN, 1), at(AIKEN, 1)), 0), r, JULC, null);
        assertEquals(RawTranslation.Kind.ORDER_DEPENDENT, repeated.kind(), repeated.why());
    }

    @Test
    void c212_aKeyBesideTheRenamedOne_replacedByAnInteger_isCarriedInPlace_notByTheTranslationsReSorting() {
        // The pins4 harvest's Coins shape (MINT #2, an output's value): lovelace, the own policy JULC (0x19), a policy M
        // (0x70) and OTHER (0xF0); AIKEN (0xFA) sorts last, so the base pair permutes [_, JULC, M, OTHER] to
        // [_, M, OTHER, AIKEN]. Each build replaces M by the integer -7 where M stands. The translation of the JuLC edit
        // re-sorts its byte-string keys in their slots ([_, OTHER, -7, AIKEN]: OTHER moved past the integer); the edit
        // renamed in place ([_, AIKEN, -7, OTHER]) carried through the base's permutation is the other build's edit.
        byte[] lovelace = new byte[0], m = StateHarness.fill(28, 0x70);
        var r = RawTranslation.Renaming.of(JULC, AIKEN);
        PlutusData jb = one(map(at(lovelace, 5), at(JULC, 1), at(m, 4), at(OTHER, 2)), 0);
        assertTrue(RawTranslation.same(RawTranslation.translated(jb, r), one(map(at(lovelace, 5), at(m, 4), at(OTHER, 2), at(AIKEN, 1)), 0)));
        var integer = new PlutusData.Pair(new IntData(BigInteger.valueOf(-7)), new IntData(BigInteger.valueOf(4)));
        PlutusData jc = one(new MapData(List.of(at(lovelace, 5), at(JULC, 1), integer, at(OTHER, 2))), 0);
        var right = RawTranslation.classify(jb, null, jc, one(new MapData(List.of(at(lovelace, 5), integer, at(OTHER, 2), at(AIKEN, 1))), 0), r, JULC, null);
        assertEquals(RawTranslation.Kind.ORDER_DEPENDENT, right.kind(), right.why());
        // The translation's own form (OTHER re-sorted past the integer) is a pair, as before.
        var translation = RawTranslation.classify(jb, null, jc, one(new MapData(List.of(at(lovelace, 5), at(OTHER, 2), integer, at(AIKEN, 1))), 0), r, JULC, null);
        assertEquals(RawTranslation.Kind.PAIRED, translation.kind(), translation.why());
        // The integer at another place (the entries the renaming does not touch in another relative order): no
        // permutation of the base pair's.
        for (var other : List.of(new MapData(List.of(at(lovelace, 5), at(AIKEN, 1), integer, at(OTHER, 2))),
                new MapData(List.of(integer, at(lovelace, 5), at(OTHER, 2), at(AIKEN, 1))))) {
            var wrong = RawTranslation.classify(jb, null, jc, one(other, 0), r, JULC, null);
            assertEquals(RawTranslation.Kind.UNTRANSLATED, wrong.kind(), other + ": " + wrong.why());
        }
        // Another value under the integer, or under the renamed key: no transport.
        var otherValue = new PlutusData.Pair(new IntData(BigInteger.valueOf(-7)), new IntData(BigInteger.valueOf(5)));
        var w1 = RawTranslation.classify(jb, null, jc, one(new MapData(List.of(at(lovelace, 5), otherValue, at(OTHER, 2), at(AIKEN, 1))), 0), r, JULC, null);
        assertEquals(RawTranslation.Kind.UNTRANSLATED, w1.kind(), w1.why());
        var w2 = RawTranslation.classify(jb, null, jc, one(new MapData(List.of(at(lovelace, 5), integer, at(OTHER, 2), at(AIKEN, 3))), 0), r, JULC, null);
        assertEquals(RawTranslation.Kind.UNTRANSLATED, w2.kind(), w2.why());
    }

    @Test
    void c337_theUnaffectedEntries_compareWithTheJulcEditRenamedInPlace() {
        // Codex r7's case beside the bisect regression: distinct 28-byte keys (by their repeated byte), quantities of one, the
        // renaming 10 -> 50. JuLC base [1,10,20,30], other base [1,20,30,50]; the JuLC edit replaces key 20 by the integer -7.
        byte[] k1 = StateHarness.fill(28, 0x01), k10 = StateHarness.fill(28, 0x10), k20 = StateHarness.fill(28, 0x20),
                k30 = StateHarness.fill(28, 0x30), k50 = StateHarness.fill(28, 0x50);
        var r = RawTranslation.Renaming.of(k10, k50);
        PlutusData jb = one(map(at(k1, 1), at(k10, 1), at(k20, 1), at(k30, 1)), 0);
        assertTrue(RawTranslation.same(RawTranslation.translated(jb, r), one(map(at(k1, 1), at(k20, 1), at(k30, 1), at(k50, 1)), 0)));
        assertNull(RawTranslation.checkBase(jb, RawTranslation.translated(jb, r), r));
        var integer = new PlutusData.Pair(new IntData(BigInteger.valueOf(-7)), new IntData(BigInteger.ONE));
        PlutusData jc = one(new MapData(List.of(at(k1, 1), at(k10, 1), integer, at(k30, 1))), 0);
        // [1,-7,30,50]: only the renamed entry moves: order-dependent.
        var moved = RawTranslation.classify(jb, null, jc, one(new MapData(List.of(at(k1, 1), integer, at(k30, 1), at(k50, 1))), 0), r, k10, null);
        assertEquals(RawTranslation.Kind.ORDER_DEPENDENT, moved.kind(), moved.why());
        // [1,30,-7,50]: the translation's own form: a pair.
        var translation = RawTranslation.classify(jb, null, jc, one(new MapData(List.of(at(k1, 1), at(k30, 1), integer, at(k50, 1))), 0), r, k10, null);
        assertEquals(RawTranslation.Kind.PAIRED, translation.kind(), translation.why());
        // [1,30,50,-7]: -7 and 30 in the other relative order, which neither the renamed key nor the base's permutation
        // explains: untranslated (it was order-dependent, compared with the re-sorted translation).
        var reversed = RawTranslation.classify(jb, null, jc, one(new MapData(List.of(at(k1, 1), at(k30, 1), at(k50, 1), integer)), 0), r, k10, null);
        assertEquals(RawTranslation.Kind.UNTRANSLATED, reversed.kind(), reversed.why());
    }

    @Test
    void c338_theInitialMapping_collidingWithAValueTheBaseHolds_rejectsTheBase() {
        // Codex r7's case: JuLC base [10,50], other base [50,50], edits [10] and [50], the renaming 10 -> 50 (the initial
        // mapping itself): two of the base's values translate to one. The base is rejected before any edit is classified.
        byte[] k10 = StateHarness.fill(28, 0x10), k50 = StateHarness.fill(28, 0x50);
        PlutusData jb = new PlutusData.ListData(List.of(new PlutusData.BytesData(k10), new PlutusData.BytesData(k50)));
        PlutusData ob = new PlutusData.ListData(List.of(new PlutusData.BytesData(k50), new PlutusData.BytesData(k50)));
        PlutusData jc = new PlutusData.ListData(List.of(new PlutusData.BytesData(k10)));
        PlutusData oc = new PlutusData.ListData(List.of(new PlutusData.BytesData(k50)));
        var r = RawTranslation.learn(jb, ob, k10, k50);
        String base = RawTranslation.checkBase(jb, ob, r);
        assertNotNull(base, "the base pair is no one-to-one translation");
        assertTrue(base.contains("not one to one on the base's byte strings"), base);
        var v = RawTranslation.classify(jb, base, jc, oc, r, k10, null);
        assertEquals(RawTranslation.Kind.UNTRANSLATED, v.kind(), v.why());
        // A learned mapping colliding with an unchanged value: rejected too.
        byte[] k20 = StateHarness.fill(28, 0x20), k60 = StateHarness.fill(28, 0x60);
        var learned = new java.util.LinkedHashMap<String, byte[]>();
        learned.put(java.util.HexFormat.of().formatHex(k10), k50);
        learned.put(java.util.HexFormat.of().formatHex(k20), k60);
        PlutusData held = new PlutusData.ListData(List.of(new PlutusData.BytesData(k10), new PlutusData.BytesData(k20), new PlutusData.BytesData(k60)));
        assertNotNull(RawTranslation.checkBase(held, RawTranslation.translated(held, new RawTranslation.Renaming(learned)), new RawTranslation.Renaming(learned)));
        // One to one: accepted.
        PlutusData fine = new PlutusData.ListData(List.of(new PlutusData.BytesData(k10), new PlutusData.BytesData(k20)));
        var rf = new RawTranslation.Renaming(learned);
        assertNull(RawTranslation.checkBase(fine, RawTranslation.translated(fine, rf), rf));
    }

    @Test
    void c221_aConstructorTagBeyondAnInt_isTranslated() {
        PlutusData big = new ConstrData(BigInteger.TWO.pow(33), List.of(new PlutusData.BytesData(JULC)));
        PlutusData t = RawTranslation.translated(big, JULC, AIKEN);
        assertEquals(BigInteger.TWO.pow(33), ((ConstrData) t).constructorTag());
        assertTrue(RawTranslation.same(((ConstrData) t).fields().get(0), new PlutusData.BytesData(AIKEN)));
    }

    @Test
    void f54_changes_nameMapEntriesByKey_soThatTheBuildsCompare() {
        PlutusData j = burnPlusOtherMint(), a = RawTranslation.translated(j, JULC, AIKEN);
        var r = RawTranslation.Renaming.of(JULC, AIKEN);
        // The own burn's quantity changed: one place, the same in both builds although the own entry moved.
        RawContexts.Edit burn2 = (c, k) -> {
            var es = new ArrayList<PlutusData.Pair>();
            for (var p : mintOf(c).entries()) {
                boolean own = p.key() instanceof PlutusData.BytesData b && (java.util.Arrays.equals(b.value(), JULC) || java.util.Arrays.equals(b.value(), AIKEN));
                es.add(own ? new PlutusData.Pair(p.key(), new MapData(List.of(new PlutusData.Pair(new PlutusData.BytesData(OLD), new IntData(BigInteger.TWO.negate())))))
                        : p);
            }
            return withMint(c, new MapData(es));
        };
        var cj = RawTranslation.changes(j, burn2.apply(j, k -> k), r, true);
        var co = RawTranslation.changes(a, burn2.apply(a, k -> k), r, false);
        assertEquals(1, cj.paths().size(), cj.paths().toString());
        assertEquals(cj.paths(), co.paths());
        assertEquals(RawTranslation.Kind.PAIRED, RawTranslation.classify(j, null, burn2.apply(j, k -> k), burn2.apply(a, k -> k), r, JULC, burn2).kind());
    }
}
