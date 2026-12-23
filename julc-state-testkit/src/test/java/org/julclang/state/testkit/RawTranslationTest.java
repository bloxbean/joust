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
}
