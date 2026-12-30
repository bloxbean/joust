package org.julclang.state.testkit;

import org.julclang.core.PlutusData;
import org.julclang.core.PlutusData.BytesData;
import org.julclang.core.PlutusData.ConstrData;
import org.julclang.core.PlutusData.IntData;
import org.julclang.core.PlutusData.ListData;
import org.julclang.core.PlutusData.MapData;
import org.julclang.core.PlutusData.Pair;
import org.junit.jupiter.api.Test;

import java.math.BigInteger;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/**
 * #262 C319: RawContextsExtra's edits are built from positions and resolve what they edit in the context they are applied
 * to. Each edit is listed from one script's context and applied to that context and to the other script's translation of
 * it (its hash renamed, its values re-sorted, its datums its own), so nothing read from the listed context may be carried
 * into, or matched against, the edited one.
 */
class RawContextsExtraTest {

    static final byte[] JULC = fill(28, 0x10), OTHER = fill(28, 0x20), AIKEN = fill(28, 0x30);

    static byte[] fill(int n, int b) {
        byte[] x = new byte[n];
        Arrays.fill(x, (byte) b);
        return x;
    }

    static IntData n(long v) {
        return new IntData(BigInteger.valueOf(v));
    }

    static ConstrData c(int tag, PlutusData... fs) {
        return new ConstrData(tag, List.of(fs));
    }

    /** A value: lovelace, then each (policy, one 32-byte token, quantity 1) in the order given. */
    static MapData value(byte[]... policies) {
        var es = new ArrayList<Pair>();
        es.add(new Pair(new BytesData(new byte[0]), new MapData(List.of(new Pair(new BytesData(new byte[0]), n(2_000_000))))));
        for (byte[] p : policies) es.add(new Pair(new BytesData(p), new MapData(List.of(new Pair(new BytesData(fill(32, 0x55)), n(1))))));
        return new MapData(es);
    }

    static ConstrData scriptOut(byte[] script, MapData value, PlutusData datum) {
        return c(0, c(0, c(1, new BytesData(script)), c(1)), value, c(2, datum), c(1));
    }

    /**
     * A spend of the script {@code script}'s output holding {@code spentDatum}, with one continuing output holding
     * {@code nextDatum}; the spent value's policies in the order given (a translation re-sorts them).
     */
    static PlutusData spend(byte[] script, PlutusData spentDatum, PlutusData nextDatum, byte[]... policies) {
        var ref = c(0, new BytesData(fill(32, 0x44)), n(0));
        var in = c(0, ref, scriptOut(script, value(policies), spentDatum));
        var fields = new ArrayList<PlutusData>();
        fields.add(new ListData(List.of(in)));
        fields.add(new ListData(List.of()));
        fields.add(new ListData(List.of(scriptOut(script, value(policies), nextDatum))));
        fields.add(n(200_000));
        fields.add(new MapData(List.of()));
        for (int i = 5; i < 16; i++) fields.add(i == 7 ? c(0, c(0, c(0), c(1)), c(0, c(2), c(1))) : i == 11 ? new BytesData(fill(32, 1))
                : i == 6 || i == 9 || i == 10 || i == 12 ? new MapData(List.of()) : i == 14 ? c(1) : i == 15 ? c(1) : new ListData(List.of()));
        return c(0, new ConstrData(0, fields), c(0), c(1, ref, c(0, spentDatum)));
    }

    static RawContexts.Variant variant(PlutusData listed, String name) {
        return RawContextsExtra.variants(listed).stream().filter(v -> v.name().equals(name)).findFirst()
                .orElseThrow(() -> new AssertionError("no variant " + name));
    }

    static ConstrData info(PlutusData sc) {
        return (ConstrData) ((ConstrData) sc).fields().get(0);
    }

    static ConstrData spentOut(PlutusData sc) {
        return (ConstrData) ((ConstrData) ((ListData) info(sc).fields().get(0)).items().get(0)).fields().get(1);
    }

    static ConstrData nextOut(PlutusData sc) {
        return (ConstrData) ((ListData) info(sc).fields().get(2)).items().get(0);
    }

    static PlutusData inlineDatum(ConstrData out) {
        return ((ConstrData) out.fields().get(2)).fields().get(0);
    }

    static PlutusData datumArgument(PlutusData sc) {
        return ((ConstrData) ((ConstrData) ((ConstrData) sc).fields().get(2)).fields().get(1)).fields().get(0);
    }

    /**
     * A continuing state equal to the spent one (Armory's first setOpen vector): the spent-only family retags the spent
     * datum alone; the other (#253 ruling B) carries the retag into the resolved continuing output, and no further.
     */
    @Test
    void theSpentDatumEdit_leavesAnEqualContinuingDatumAlone() {
        var state = c(0, n(1), new BytesData(fill(4, 9)));
        PlutusData sc = spend(JULC, state, state, JULC);
        PlutusData edited = variant(sc, "inputs 0: resolved datum inner constructor 1 (" + RawContextsExtra.SPENT_AND_ARGUMENT + ")").edit().apply(sc, k -> k);
        assertEquals(c(1, n(1), new BytesData(fill(4, 9))), inlineDatum(spentOut(edited)));
        assertEquals(c(1, n(1), new BytesData(fill(4, 9))), datumArgument(edited));
        assertEquals(state, inlineDatum(nextOut(edited)), "the continuing output's equal datum is not the spent input's");
        PlutusData carried = variant(sc, "inputs 0: resolved datum inner constructor 1").edit().apply(sc, k -> k);
        assertEquals(c(1, n(1), new BytesData(fill(4, 9))), inlineDatum(spentOut(carried)));
        assertEquals(c(1, n(1), new BytesData(fill(4, 9))), inlineDatum(nextOut(carried)), "ruling B: the continuing output's equal datum");
    }

    /**
     * The translated context's spent datum differs from the listed one (it names the other script's hash): the edit
     * retags the datum the edited context spends, read there, in its input and its datum argument.
     */
    @Test
    void theSpentDatumEdit_retagsTheTranslatedDatum() {
        PlutusData listed = spend(JULC, c(0, new BytesData(JULC)), c(0, new BytesData(JULC)), JULC);
        PlutusData translated = spend(AIKEN, c(0, new BytesData(AIKEN)), c(0, new BytesData(AIKEN)), AIKEN);
        PlutusData edited = variant(listed, "inputs 0: resolved datum inner constructor 3 (" + RawContextsExtra.SPENT_AND_ARGUMENT + ")").edit()
                .apply(translated, RawContexts.renaming(JULC, AIKEN));
        assertEquals(c(3, new BytesData(AIKEN)), inlineDatum(spentOut(edited)));
        assertEquals(c(3, new BytesData(AIKEN)), datumArgument(edited));
        assertEquals(c(0, new BytesData(AIKEN)), inlineDatum(nextOut(edited)));
    }

    /** The own token's name is read from the edited context's spent output, under its own policy. */
    @Test
    void theOwnTokenEdit_resolvesTheTokenInTheEditedContext() {
        PlutusData listed = spend(JULC, c(0), c(0), JULC);
        PlutusData translated = spend(AIKEN, c(0), c(0), AIKEN);
        PlutusData edited = variant(listed, "the own token as an object's (29 bytes)").edit().apply(translated, RawContexts.renaming(JULC, AIKEN));
        var tokens = (MapData) ((MapData) spentOut(edited).fields().get(1)).entries().get(1).value();
        assertEquals(29, ((BytesData) tokens.entries().get(0).key()).value().length);
        assertEquals(0x4F, ((BytesData) tokens.entries().get(0).key()).value()[0]);
    }

    /**
     * The repeated-key edit over a value whose policies are re-sorted by the translation (the JuLC policy before the other
     * one, the Aiken policy after it): the map is found by its path of renamed keys and the repeated entry is the one under
     * the renamed first key, read from the edited map, never the edited map's entry at the listed position.
     */
    @Test
    void theRepeatedKeyEdit_followsRenamedKeys_throughAReSortedValue() {
        PlutusData listed = spend(JULC, c(0), c(0), JULC, OTHER);
        PlutusData translated = spend(AIKEN, c(0), c(0), OTHER, AIKEN);
        var rename = RawContexts.renaming(JULC, AIKEN);
        // The spent output's value (the first map listed) has lovelace first in both; its token map under the JULC policy
        // is found under AIKEN in the translation, wherever it sits.
        int tried = 0;
        for (var v : RawContextsExtra.variants(listed)) {
            if (!v.list().equals("maps")) continue;
            PlutusData j = v.edit().apply(listed, k -> k), a = v.edit().apply(translated, rename);
            assertNotEquals(translated, a, v.name());
            assertEquals(rename(j, JULC, AIKEN), sortValues(a, j), v.name() + ": the same edit on both, up to the translation");
            tried++;
        }
        assertTrue(tried >= 4, "edits over the value maps: " + tried);
    }

    /** {@code d} with every byte string equal to {@code from} replaced by {@code to}. */
    static PlutusData rename(PlutusData d, byte[] from, byte[] to) {
        return switch (d) {
            case BytesData b -> Arrays.equals(b.value(), from) ? new BytesData(to) : b;
            case ConstrData x -> new ConstrData(x.tag(), x.fields().stream().map(f -> rename(f, from, to)).toList());
            case ListData l -> new ListData(l.items().stream().map(f -> rename(f, from, to)).toList());
            case MapData m -> new MapData(m.entries().stream().map(e -> new Pair(rename(e.key(), from, to), rename(e.value(), from, to))).toList());
            default -> d;
        };
    }

    /**
     * {@code a} with each map's entries in the order of the matching map of {@code j} (renamed): the translation's re-sort
     * undone, an appended (repeated) entry kept last.
     */
    static PlutusData sortValues(PlutusData a, PlutusData j) {
        PlutusData jr = rename(j, JULC, AIKEN);
        return reorder(a, jr);
    }

    static PlutusData reorder(PlutusData a, PlutusData like) {
        return switch (a) {
            case ConstrData x when like instanceof ConstrData y && x.fields().size() == y.fields().size() -> {
                var fs = new ArrayList<PlutusData>();
                for (int i = 0; i < x.fields().size(); i++) fs.add(reorder(x.fields().get(i), y.fields().get(i)));
                yield new ConstrData(x.tag(), fs);
            }
            case ListData l when like instanceof ListData m && l.items().size() == m.items().size() -> {
                var xs = new ArrayList<PlutusData>();
                for (int i = 0; i < l.items().size(); i++) xs.add(reorder(l.items().get(i), m.items().get(i)));
                yield new ListData(xs);
            }
            case MapData m when like instanceof MapData n && m.entries().size() == n.entries().size() -> {
                var left = new ArrayList<>(m.entries());
                var out = new ArrayList<Pair>();
                for (var want : n.entries()) {
                    int at = -1;
                    for (int i = 0; i < left.size(); i++) if (left.get(i).key().equals(want.key())) { at = i; break; }
                    if (at < 0) yield m;
                    var e = left.remove(at);
                    out.add(new Pair(e.key(), reorder(e.value(), want.value())));
                }
                yield new MapData(out);
            }
            default -> a;
        };
    }
}
