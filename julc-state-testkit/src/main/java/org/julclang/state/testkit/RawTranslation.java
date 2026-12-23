package org.julclang.state.testkit;

import org.julclang.core.PlutusData;
import org.julclang.core.PlutusData.BytesData;
import org.julclang.core.PlutusData.ConstrData;
import org.julclang.core.PlutusData.ListData;
import org.julclang.core.PlutusData.MapData;
import org.julclang.core.cbor.PlutusDataCborEncoder;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * #253 r5 (the coordinator's structural gate): whether a raw edit's two contexts are translations of each other. Rule 8
 * edits the JuLC context and, with the same family, the other build's context; the two must differ only by the script's
 * hash. A family that edits by position (a depth-first index, an entry's place in a value the translation re-sorted) or
 * carries a constant of the listed context into the other edit (captured fronts, malformedCopies C190, repeatedKeys) makes
 * a pair that is not one, which the residual check sees only when a hash leaks.
 *
 * <p>{@link #translated} is the translation as data: every byte string equal to {@code from} renamed {@code to}; a map with
 * {@code from} as a key (a value's or the mint's policy) keeps its order where the renamed key compares with every other
 * byte-string key as before, else has its byte-string keys re-sorted in their places, as {@link ScriptContexts#retarget}
 * re-sorts a value. Where those keys are not strictly ascending (a policy repeated or unsorted) and the renamed key sorts
 * elsewhere, there is no translation (where it stands depends on the hash's bytes; retarget refuses it, #253 V602): such an
 * edit is untranslatable. {@link #check} requires the structural translation to reproduce the base pair (else
 * it is not the leg's translation on this context, and no edit of the arm is compared) and the edited pair, byte for byte.
 * The leg's own translation (retarget) is not applied to an edit: a raw edit is malformed on purpose, which retarget refuses.
 */
public final class RawTranslation {
    private RawTranslation() {}

    /**
     * The byte strings a translation renames: the script's hash ({@code from} to {@code to}) and those the leg's translation
     * renamed in the base pair besides it ({@link #learn}: a governor's approval of an own purpose names its target, a hash of
     * the purpose, which names the script). Hex to replacement.
     */
    public record Renaming(Map<String, byte[]> pairs) {
        public static Renaming of(byte[] from, byte[] to) {
            var m = new LinkedHashMap<String, byte[]>();
            m.put(HexFormat.of().formatHex(from), to.clone());
            return new Renaming(m);
        }

        byte[] apply(byte[] b) {
            byte[] r = pairs.get(HexFormat.of().formatHex(b));
            return r == null ? b : r;
        }

        boolean renames(byte[] b) {
            return pairs.containsKey(HexFormat.of().formatHex(b));
        }
    }

    /** {@code d} translated from the script {@code from} to {@code to}, as data (see the class comment). */
    public static PlutusData translated(PlutusData d, byte[] from, byte[] to) {
        return translated(d, Renaming.of(from, to));
    }

    /** {@code d} translated by {@code r}, as data (see the class comment). */
    public static PlutusData translated(PlutusData d, Renaming r) {
        return translated(d, r, false);
    }

    /**
     * {@link #translated}, or with {@code lenient} a map with no translation renamed in place instead of refused (for
     * {@link #classify}: an order-dependent edit's other build holds the same entries in another order).
     */
    private static PlutusData translated(PlutusData d, Renaming r, boolean lenient) {
        // Stack-safe (#253 r5: rule 8's edits of a 100,000-deep datum, AikenObserverOrderTest): an explicit post-order walk.
        var work = new java.util.ArrayDeque<Object[]>();   // {node, visited}
        var done = new java.util.ArrayDeque<PlutusData>();
        work.push(new Object[]{d, false});
        while (!work.isEmpty()) {
            Object[] top = work.pop();
            PlutusData n = (PlutusData) top[0];
            if (!(Boolean) top[1]) {
                switch (n) {
                    case ConstrData c -> {
                        work.push(new Object[]{n, true});
                        for (int i = c.fields().size() - 1; i >= 0; i--) work.push(new Object[]{c.fields().get(i), false});
                    }
                    case ListData l -> {
                        work.push(new Object[]{n, true});
                        for (int i = l.items().size() - 1; i >= 0; i--) work.push(new Object[]{l.items().get(i), false});
                    }
                    case MapData m -> {
                        work.push(new Object[]{n, true});
                        for (int i = m.entries().size() - 1; i >= 0; i--) {
                            work.push(new Object[]{m.entries().get(i).value(), false});
                            work.push(new Object[]{m.entries().get(i).key(), false});
                        }
                    }
                    case BytesData b -> done.push(r.renames(b.value()) ? new BytesData(r.apply(b.value()).clone()) : b);
                    default -> done.push(n);
                }
                continue;
            }
            switch (n) {
                case ConstrData c -> done.push(new ConstrData(c.tag(), popped(done, c.fields().size())));
                case ListData l -> done.push(new ListData(popped(done, l.items().size())));
                case MapData m -> {
                    List<PlutusData> kv = popped(done, 2 * m.entries().size());
                    var es = new ArrayList<PlutusData.Pair>(m.entries().size());
                    for (int i = 0; i < m.entries().size(); i++) es.add(new PlutusData.Pair(kv.get(2 * i), kv.get(2 * i + 1)));
                    done.push(translatedMap(m, es, r, lenient));
                }
                default -> throw new IllegalStateException("unreachable");
            }
        }
        return done.pop();
    }

    /** The last {@code n} results, in their order. */
    private static List<PlutusData> popped(java.util.ArrayDeque<PlutusData> done, int n) {
        var out = new ArrayList<PlutusData>(java.util.Collections.nCopies(n, (PlutusData) null));
        for (int i = n - 1; i >= 0; i--) out.set(i, done.pop());
        return out;
    }

    /** A map's translation, its entries {@code es} translated already (see the class comment). */
    private static PlutusData translatedMap(MapData m, ArrayList<PlutusData.Pair> es, Renaming r, boolean lenient) {
        if (!renamesAKey(m, r)) return new MapData(es);
        // A map with a renamed key (a value's or the mint's policy: the script's hash). Where the renaming keeps the
        // order of every two byte-string keys, the renaming in place is the translation, in order or not. Else,
        // with the byte-string keys strictly ascending, they are re-sorted in the places they hold (an entry under a
        // key of another kind keeps its place), as retarget re-sorts a value. Else (a key repeated or out of order)
        // no edit of the other context is its translation: where the renamed key stands depends on the hash's
        // bytes (retarget refuses such a value, #253 V602).
        if (orderKept(m, r)) return new MapData(es);
        if (!bytesKeysAscending(m)) {
            // #253 r5 (the coordinator's (b)): a map out of order where the renamed key's entries stand together at
            // its order point among the others (every other byte-string key before them on one side of it, every
            // one after on the other): they move to the renamed key's order point, in the same orientation.
            MapData placed = replaced(m, es, r);
            if (placed != null) return placed;
            if (lenient) return new MapData(es);
            throw new IllegalArgumentException("untranslatable: a map naming the script as a key out of order (repeated or"
                    + " unsorted), and the renamed key sorts elsewhere against another key (where it stands depends on the hash's bytes)");
        }
        var slots = new ArrayList<Integer>();
        var keyed = new ArrayList<PlutusData.Pair>();
        for (int i = 0; i < es.size(); i++) {
            if (es.get(i).key() instanceof BytesData) {
                slots.add(i);
                keyed.add(es.get(i));
            }
        }
        keyed.sort((x, y) -> Arrays.compareUnsigned(((BytesData) x.key()).value(), ((BytesData) y.key()).value()));
        for (int i = 0; i < slots.size(); i++) es.set(slots.get(i), keyed.get(i));
        return new MapData(es);
    }

    /**
     * The renaming the leg's translation made on the base pair: {@code from} to {@code to}, and each other byte string the
     * structural translation of {@code julcBase} holds where {@code otherBase} holds another of the same length, at the same
     * place (a field, an item or an entry's value under the same key; never a map's key, whose order may have moved). A byte
     * string seen renamed two ways, or a replacement that is itself renamed, is not learned (the base check then fails).
     */
    public static Renaming learn(PlutusData julcBase, PlutusData otherBase, byte[] from, byte[] to) {
        Renaming r = Renaming.of(from, to);
        PlutusData t;
        try {
            t = translated(julcBase, r);
        } catch (IllegalArgumentException e) {
            return r;
        }
        var seen = new LinkedHashMap<String, byte[]>();
        var conflicts = new java.util.HashSet<String>();
        walk(t, otherBase, seen, conflicts);
        var m = new LinkedHashMap<>(r.pairs());
        for (var e : seen.entrySet()) {
            if (conflicts.contains(e.getKey()) || m.containsKey(e.getKey())) continue;
            if (r.renames(e.getValue()) || seen.containsKey(HexFormat.of().formatHex(e.getValue()))) continue;
            m.put(e.getKey(), e.getValue());
        }
        return new Renaming(m);
    }

    private static void walk(PlutusData a0, PlutusData b0, Map<String, byte[]> seen, java.util.Set<String> conflicts) {
        var work = new java.util.ArrayDeque<PlutusData[]>();   // stack-safe; the same order as the recursion
        work.push(new PlutusData[]{a0, b0});
        while (!work.isEmpty()) {
            PlutusData[] p = work.pop();
            PlutusData a = p[0], b = p[1];
            switch (a) {
                case BytesData x when b instanceof BytesData y && x.value().length == y.value().length && !Arrays.equals(x.value(), y.value()) -> {
                    String k = HexFormat.of().formatHex(x.value());
                    byte[] prior = seen.putIfAbsent(k, y.value());
                    if (prior != null && !Arrays.equals(prior, y.value())) conflicts.add(k);
                }
                case ConstrData x when b instanceof ConstrData y && x.constructorTag().equals(y.constructorTag()) && x.fields().size() == y.fields().size() -> {
                    for (int i = x.fields().size() - 1; i >= 0; i--) work.push(new PlutusData[]{x.fields().get(i), y.fields().get(i)});
                }
                case ListData x when b instanceof ListData y && x.items().size() == y.items().size() -> {
                    for (int i = x.items().size() - 1; i >= 0; i--) work.push(new PlutusData[]{x.items().get(i), y.items().get(i)});
                }
                case MapData x when b instanceof MapData y && x.entries().size() == y.entries().size() -> {
                    for (int i = x.entries().size() - 1; i >= 0; i--) {
                        if (same(x.entries().get(i).key(), y.entries().get(i).key())) work.push(new PlutusData[]{x.entries().get(i).value(), y.entries().get(i).value()});
                    }
                }
                default -> { }
            }
        }
    }

    private static boolean renamesAKey(MapData m, Renaming r) {
        for (var e : m.entries()) if (e.key() instanceof BytesData b && r.renames(b.value())) return true;
        return false;
    }

    /** Whether renaming by {@code r} keeps the order of every two byte-string keys of {@code m}. */
    private static boolean orderKept(MapData m, Renaming r) {
        var keys = new ArrayList<byte[]>();
        for (var e : m.entries()) if (e.key() instanceof BytesData b) keys.add(b.value());
        for (int i = 0; i < keys.size(); i++) {
            for (int j = i + 1; j < keys.size(); j++) {
                int before = Integer.signum(Arrays.compareUnsigned(keys.get(i), keys.get(j)));
                int after = Integer.signum(Arrays.compareUnsigned(r.apply(keys.get(i)), r.apply(keys.get(j))));
                if (before != after) return false;
            }
        }
        return true;
    }

    /**
     * {@code m} (renamed: {@code es}) with the entries of its one renamed key moved to that key's order point, or null where
     * there is none. <b>Orientation</b> (#253 ADR r34 F54), in this code's terms: with {@code L} the byte-string keys of the
     * other entries in the order they stand and {@code p} the place of the renamed run among them, the run is
     * <i>ascending</i> at {@code p} when every key of {@code L} before {@code p} compares below {@code f} and every one
     * after compares above it ({@link Arrays#compareUnsigned}, {@link #sides} with {@code ascending}), and
     * <i>descending</i> when every one before compares above and every one after below. Exactly one must hold (none, or
     * both, as with no other byte-string key: null); the run then moves to the one place {@code p'} where {@code t} has
     * the same orientation (none or several: null). The entries under the renamed key {@code f} stand together at a place {@code p} of the others ({@code L}),
     * with every byte-string key of {@code L} before {@code p} on one side of {@code f} and every one after on the other (the
     * orientation: ascending or descending); the renamed {@code t} has a place {@code p'} in {@code L} of the same
     * orientation. The translation is {@code L} with those entries, renamed, at {@code p'}. Entries under keys of another
     * kind are part of {@code L} and never compared.
     */
    private static MapData replaced(MapData m, List<PlutusData.Pair> es, Renaming r) {
        byte[] f = null;
        int first = -1, last = -1;
        for (int i = 0; i < m.entries().size(); i++) {
            if (!(m.entries().get(i).key() instanceof BytesData b) || !r.renames(b.value())) continue;
            if (f != null && !Arrays.equals(f, b.value())) return null;   // two renamed keys: not one order point
            f = b.value();
            if (first < 0) first = i;
            last = i;
        }
        if (f == null) return null;
        for (int i = first; i <= last; i++) {
            if (!(m.entries().get(i).key() instanceof BytesData b) || !Arrays.equals(b.value(), f)) return null;   // not together
        }
        byte[] t = r.apply(f);
        var others = new ArrayList<PlutusData.Pair>();
        var renamed = new ArrayList<PlutusData.Pair>();
        for (int i = 0; i < es.size(); i++) (i >= first && i <= last ? renamed : others).add(es.get(i));
        var keys = new ArrayList<byte[]>();
        for (int i = 0; i < m.entries().size(); i++) {
            if (i >= first && i <= last) continue;
            keys.add(m.entries().get(i).key() instanceof BytesData b ? b.value() : null);
        }
        int p = first;
        Boolean ascending = null;
        if (sides(keys, p, f, true)) ascending = true;
        if (sides(keys, p, f, false)) {
            if (ascending != null) return null;   // both orientations: none to keep
            ascending = false;
        }
        if (ascending == null) return null;
        int at = -1;
        for (int q = 0; q <= keys.size(); q++) {
            if (sides(keys, q, t, ascending)) {
                if (at >= 0) return null;   // more than one place: none is its order point
                at = q;
            }
        }
        if (at < 0) return null;
        var out = new ArrayList<>(others);
        out.addAll(at, renamed);
        return new MapData(out);
    }

    /** Whether every byte-string key of {@code keys} before {@code p} is on one side of {@code k}, and every one after on the other. */
    private static boolean sides(List<byte[]> keys, int p, byte[] k, boolean ascending) {
        for (int i = 0; i < keys.size(); i++) {
            if (keys.get(i) == null) continue;
            int c = Integer.signum(Arrays.compareUnsigned(keys.get(i), k));
            if (c == 0) return false;
            boolean before = i < p;
            if (before != (ascending ? c < 0 : c > 0)) return false;
        }
        return true;
    }

    /** Whether {@code m}'s byte-string keys, in the order they stand, are strictly ascending. */
    private static boolean bytesKeysAscending(MapData m) {
        byte[] prev = null;
        for (var e : m.entries()) {
            if (!(e.key() instanceof BytesData b)) continue;
            if (prev != null && Arrays.compareUnsigned(prev, b.value()) >= 0) return false;
            prev = b.value();
        }
        return true;
    }

    /** Whether two data are the same bytes (PlutusData's equality does not compare a byte string's array by value). */
    public static boolean same(PlutusData a, PlutusData b) {
        return DataKey.of(a).equals(DataKey.of(b));   // exact and stack-safe (#234 r16 C204)
    }

    /**
     * Null when {@code otherEdited} is {@code julcEdited} translated from {@code from} to {@code to}; else why not: the base
     * pair is not reproduced by the structural translation (nothing of the arm can be checked), or the edit differs.
     */
    public static String check(PlutusData julcBase, PlutusData otherBase, PlutusData julcEdited, PlutusData otherEdited, byte[] from, byte[] to) {
        Renaming r = learn(julcBase, otherBase, from, to);
        String base = checkBase(julcBase, otherBase, r);
        return base != null ? base : checkEdit(julcEdited, otherEdited, r);
    }

    /** The base pair's half of {@link #check} (once per arm), with the renaming {@link #learn} found on it. */
    public static String checkBase(PlutusData julcBase, PlutusData otherBase, Renaming r) {
        PlutusData t;
        try {
            t = translated(julcBase, r);
        } catch (IllegalArgumentException e) {
            return e.getMessage() + " (the base contexts)";
        }
        if (same(t, otherBase)) return null;
        return "untranslated: the base contexts are not a structural translation of each other (the check cannot hold an edit to it;"
                + " first difference " + difference(t, otherBase, "") + ")";
    }

    /** The edited pair's half of {@link #check}. */
    public static String checkEdit(PlutusData julcEdited, PlutusData otherEdited, Renaming r) {
        PlutusData t;
        try {
            t = translated(julcEdited, r);
        } catch (IllegalArgumentException e) {
            return e.getMessage();
        }
        if (!same(t, otherEdited)) {
            return "untranslated: the edited contexts are not translations of each other (the family edited another position, or"
                    + " carried a value of the listed context; first difference " + difference(t, otherEdited, "") + ")";
        }
        return null;
    }

    /**
     * What a raw edit's pair is: a translation (paired), order-dependent (unpaired), vacuous (neither edit changes its own
     * base: no edit, never evaluated or counted), or untranslated (a failure).
     */
    public enum Kind { PAIRED, ORDER_DEPENDENT, VACUOUS, UNTRANSLATED }

    /** A pair's {@link Kind}, and why it is no translation (null when paired). */
    public record Verdict(Kind kind, String why) {}

    /**
     * #253 r5 (the coordinator's ruling on the edits with no translation): the pair of a raw edit, the JuLC edit {@code jc}
     * and the other build's {@code oc}, as {@link #check} finds it ({@code base}: the base pair's problem, null when it
     * reproduces). Where it is no translation, it is order-dependent only when the two edits hold the same data everywhere
     * but in maps that hold the same entries in another order, each naming the renamed hash with another key sorting on
     * the other side of it in the other build (the same semantic edit of each base: where the hash stands depends on its
     * bytes). Anything else is untranslated: a family that edited another position (a depth-first index), or carried a value
     * of the listed context, changes which entries a map holds, never only their order.
     */
    public static Verdict classify(PlutusData julcBase, String base, PlutusData jc, PlutusData oc, Renaming r, byte[] from,
                                   RawContexts.Edit edit) {
        if (base != null) return new Verdict(Kind.UNTRANSLATED, base);
        // #253 ADR r34 F54 (non-vacuity): each build's edit changes its own base, at places that are each other's
        // (changes: map entries named by their renamed key and occurrence, a map's order, a node's kind or size). A pair
        // where one edit changes nothing, or the two change other places, is no pair, however the translation compares
        // them (a translation that is not one to one would otherwise pair a real edit with a no-op).
        PlutusData ob;
        try {
            ob = translated(julcBase, r);
        } catch (IllegalArgumentException e) {
            return new Verdict(Kind.UNTRANSLATED, e.getMessage() + " (the base contexts)");
        }
        Changes cj = changes(julcBase, jc, r, true), co = changes(ob, oc, r, false);
        if (cj.paths().isEmpty() && co.paths().isEmpty()) return new Verdict(Kind.VACUOUS, "neither edit changes its own base");
        if (cj.paths().isEmpty() || co.paths().isEmpty()) {
            return new Verdict(Kind.UNTRANSLATED, "vacuous on one side: the " + (cj.paths().isEmpty() ? "JuLC" : "other build's")
                    + " edit changes nothing of its base, the other's changes " + brief(cj.paths().isEmpty() ? co.paths() : cj.paths()));
        }
        if (!cj.paths().equals(co.paths())) {
            return new Verdict(Kind.UNTRANSLATED, "the edits change other places of their bases: JuLC " + brief(cj.paths()) + ", the other build "
                    + brief(co.paths()));
        }
        // F54 (the map form tied to the edit): a map the JuLC edit reordered (the base map's entries in another order) is
        // never translated by re-sorting, which would put them back in order (orderKept, replaced: the order is kept).
        if (cj.reorderedResorted() != null) {
            return new Verdict(Kind.UNTRANSLATED, "a reordered map translated by re-sorting, at " + cj.reorderedResorted());
        }
        String why = checkEdit(jc, oc, r);
        if (why == null) return new Verdict(Kind.PAIRED, null);
        int[] permuted = {0};
        PlutusData tb;
        try {
            tb = translated(julcBase, r);
        } catch (IllegalArgumentException e) {
            tb = null;
        }
        if (onlyReordered(translated(jc, r, true), oc, tb, r, permuted) && permuted[0] > 0) return new Verdict(Kind.ORDER_DEPENDENT, why);
        return new Verdict(Kind.UNTRANSLATED, why);
    }

    /**
     * Whether {@code a} and {@code b} are the same data but in maps holding the same entries (by encoding, with their
     * multiplicities) in another order, each naming a renamed key's replacement with another byte-string key on the other
     * side of it than of the original, there or in the translated base at the same place ({@code base}, walked alongside
     * while its shape matches: a key replaced by the edit is named there); {@code permuted} counts them.
     */
    private static boolean onlyReordered(PlutusData a0, PlutusData b0, PlutusData base0, Renaming r, int[] permuted) {
        // Stack-safe: an explicit walk. Leaves compare by value; a map pair is accepted whole when equal, or (counted) when it
        // holds the same entries in another order with a key flipping side; otherwise its entries are walked.
        var work = new java.util.ArrayDeque<PlutusData[]>();
        work.push(new PlutusData[]{a0, b0, base0});
        while (!work.isEmpty()) {
            PlutusData[] p = work.pop();
            PlutusData a = p[0], b = p[1], base = p[2];
            if (a instanceof MapData x && b instanceof MapData y && x.entries().size() == y.entries().size()) {
                if (same(a, b)) continue;
                if ((flips(y, r) || base instanceof MapData bm && flips(bm, r)) && entryCounts(x).equals(entryCounts(y))) {
                    permuted[0]++;
                    continue;
                }
                var be = base instanceof MapData bm && bm.entries().size() == x.entries().size() ? bm.entries() : null;
                for (int i = x.entries().size() - 1; i >= 0; i--) {
                    work.push(new PlutusData[]{x.entries().get(i).value(), y.entries().get(i).value(), be == null ? null : be.get(i).value()});
                    work.push(new PlutusData[]{x.entries().get(i).key(), y.entries().get(i).key(), be == null ? null : be.get(i).key()});
                }
            } else if (a instanceof ConstrData x && b instanceof ConstrData y && x.constructorTag().equals(y.constructorTag()) && x.fields().size() == y.fields().size()) {
                var bf = base instanceof ConstrData bc && bc.fields().size() == x.fields().size() ? bc.fields() : null;
                for (int i = x.fields().size() - 1; i >= 0; i--) work.push(new PlutusData[]{x.fields().get(i), y.fields().get(i), bf == null ? null : bf.get(i)});
            } else if (a instanceof ListData x && b instanceof ListData y && x.items().size() == y.items().size()) {
                var bi = base instanceof ListData bl && bl.items().size() == x.items().size() ? bl.items() : null;
                for (int i = x.items().size() - 1; i >= 0; i--) work.push(new PlutusData[]{x.items().get(i), y.items().get(i), bi == null ? null : bi.get(i)});
            } else if (!same(a, b)) {
                return false;   // leaves (or shapes) that differ
            }
        }
        return true;
    }

    /** Whether {@code m} holds a renamed key's replacement with another byte-string key on the other side of it than of the original. */
    private static boolean flips(MapData m, Renaming r) {
        for (var e : r.pairs().entrySet()) {
            byte[] f = HexFormat.of().parseHex(e.getKey()), t = e.getValue();
            boolean holds = false;
            for (var p : m.entries()) holds |= p.key() instanceof BytesData b && Arrays.equals(b.value(), t);
            if (!holds) continue;
            for (var p : m.entries()) {
                if (!(p.key() instanceof BytesData b) || Arrays.equals(b.value(), t)) continue;
                if (Integer.signum(Arrays.compareUnsigned(f, b.value())) != Integer.signum(Arrays.compareUnsigned(t, b.value()))) return true;
            }
        }
        return false;
    }

    private static Map<DataKey, Integer> entryCounts(MapData m) {
        var out = new java.util.HashMap<DataKey, Integer>();
        for (var e : m.entries()) out.merge(DataKey.of(new ConstrData(0, List.of(e.key(), e.value()))), 1, Integer::sum);
        return out;
    }

    /** {@link #checkEdit} by the script's hash alone. */
    public static String checkEdit(PlutusData julcEdited, PlutusData otherEdited, byte[] from, byte[] to) {
        return checkEdit(julcEdited, otherEdited, Renaming.of(from, to));
    }

    /** {@link #checkBase} with the renaming learned on the pair. */
    public static String checkBase(PlutusData julcBase, PlutusData otherBase, byte[] from, byte[] to) {
        return checkBase(julcBase, otherBase, learn(julcBase, otherBase, from, to));
    }

    /** Where {@code a} and {@code b} first differ (a path of field, item and entry indices), with both nodes in brief. */
    public static String difference(PlutusData a0, PlutusData b0, String path0) {
        // Stack-safe: the first difference in pre-order (fields, items, then each entry's key and value), as the recursion found it.
        var work = new java.util.ArrayDeque<Frame>();
        work.push(new Frame(a0, b0, null, null));
        while (!work.isEmpty()) {
            Frame p = work.pop();
            PlutusData a = p.a(), b = p.b();
            if (a instanceof ConstrData x && b instanceof ConstrData y && x.constructorTag().equals(y.constructorTag()) && x.fields().size() == y.fields().size()) {
                for (int i = x.fields().size() - 1; i >= 0; i--) work.push(new Frame(x.fields().get(i), y.fields().get(i), p, "/f" + i));
            } else if (a instanceof ListData x && b instanceof ListData y && x.items().size() == y.items().size()) {
                for (int i = x.items().size() - 1; i >= 0; i--) work.push(new Frame(x.items().get(i), y.items().get(i), p, "/i" + i));
            } else if (a instanceof MapData x && b instanceof MapData y && x.entries().size() == y.entries().size()) {
                for (int i = x.entries().size() - 1; i >= 0; i--) {
                    work.push(new Frame(x.entries().get(i).value(), y.entries().get(i).value(), p, "/v" + i));
                    work.push(new Frame(x.entries().get(i).key(), y.entries().get(i).key(), p, "/k" + i));
                }
            } else if (!same(a, b)) {
                String path = path0 + p.path();
                return (path.isEmpty() ? "/" : path) + ": " + brief(a) + " against " + brief(b);
            }
        }
        return null;
    }

    private static String brief(PlutusData d) {
        if (deeperThan(d, 512)) return "(data nested over 512 deep)";
        String h = java.util.HexFormat.of().formatHex(PlutusDataCborEncoder.encode(d));
        return h.length() > 120 ? h.substring(0, 120) + "…" : h;
    }

    /** Whether {@code d} nests deeper than {@code bound} (an explicit walk). */
    private static boolean deeperThan(PlutusData d, int bound) {
        var work = new java.util.ArrayDeque<Object[]>();
        work.push(new Object[]{d, 0});
        while (!work.isEmpty()) {
            Object[] p = work.pop();
            int depth = (Integer) p[1];
            if (depth > bound) return true;
            switch ((PlutusData) p[0]) {
                case ConstrData c -> c.fields().forEach(f -> work.push(new Object[]{f, depth + 1}));
                case ListData l -> l.items().forEach(x -> work.push(new Object[]{x, depth + 1}));
                case MapData m -> m.entries().forEach(e -> {
                    work.push(new Object[]{e.key(), depth + 1});
                    work.push(new Object[]{e.value(), depth + 1});
                });
                default -> { }
            }
        }
        return false;
    }

    /**
     * #253 ADR r34 F54: where {@code edit} differs from {@code base}: field ({@code /f}), item ({@code /i}) and entry steps,
     * an entry named by its key (renamed by {@code r} when {@code renameKeys}, so that the two builds' paths compare) and
     * its occurrence among entries with that key ({@code /{key#n}}), with {@code /node} where a node's kind, tag or size
     * differs, {@code +}/{@code -} where an entry is only in the edit or only in the base, and {@code /order} where the
     * entries both hold stand in another order. {@code reorderedResorted}: the first such map that {@link #translatedMap}
     * would translate by re-sorting (JuLC's side only).
     */
    public record Changes(java.util.SortedSet<String> paths, String reorderedResorted) {}

    /** A pair of nodes on a walk, with its parent and the step to it: the path is written out on demand. */
    private record Frame(PlutusData a, PlutusData b, Frame parent, String step) {
        String path() {
            var steps = new ArrayList<String>();
            for (Frame f = this; f != null && f.step() != null; f = f.parent()) steps.add(f.step());
            var sb = new StringBuilder();
            for (int i = steps.size() - 1; i >= 0; i--) sb.append(steps.get(i));
            return sb.toString();
        }
    }

    public static Changes changes(PlutusData base, PlutusData edit, Renaming r, boolean renameKeys) {
        var out = new java.util.TreeSet<String>();
        String resorted = null;
        // Paths by parent pointers, written out only where a change is recorded (a 100,000-level datum: linear, not quadratic).
        var work = new java.util.ArrayDeque<Frame>();
        work.push(new Frame(base, edit, null, null));
        while (!work.isEmpty()) {
            Frame p = work.pop();
            PlutusData a = p.a(), b = p.b();
            if (a instanceof ConstrData x && b instanceof ConstrData y) {
                if (!x.constructorTag().equals(y.constructorTag()) || x.fields().size() != y.fields().size()) out.add(p.path() + "/node");
                else for (int i = 0; i < x.fields().size(); i++) work.push(new Frame(x.fields().get(i), y.fields().get(i), p, "/f" + i));
            } else if (a instanceof ListData x && b instanceof ListData y) {
                if (x.items().size() != y.items().size()) out.add(p.path() + "/node");
                else for (int i = 0; i < x.items().size(); i++) work.push(new Frame(x.items().get(i), y.items().get(i), p, "/i" + i));
            } else if (a instanceof MapData x && b instanceof MapData y) {
                List<String> ka = entryNames(x, r, renameKeys), kb = entryNames(y, r, renameKeys);
                var inA = new java.util.HashMap<String, Integer>();
                for (int i = 0; i < ka.size(); i++) inA.put(ka.get(i), i);
                var inB = new java.util.HashMap<String, Integer>();
                for (int i = 0; i < kb.size(); i++) inB.put(kb.get(i), i);
                var commonA = new ArrayList<String>();
                for (String k : ka) {
                    if (!inB.containsKey(k)) out.add(p.path() + "/{" + k + "}-");
                    else commonA.add(k);
                }
                var commonB = new ArrayList<String>();
                for (String k : kb) {
                    if (!inA.containsKey(k)) out.add(p.path() + "/{" + k + "}+");
                    else commonB.add(k);
                }
                if (!commonA.equals(commonB)) {
                    out.add(p.path() + "/order");
                    if (renameKeys && resorted == null && form(y, r) == Form.RESORTED) resorted = p.path().isEmpty() ? "/" : p.path();
                }
                for (String k : commonA) {
                    work.push(new Frame(x.entries().get(inA.get(k)).value(), y.entries().get(inB.get(k)).value(), p, "/{" + k + "}"));
                }
            } else if (a.getClass() != b.getClass() || !same(a, b)) {
                out.add(p.path() + "/node");
            }
        }
        return new Changes(out, resorted);
    }

    /** A map's entries named by key (renamed by {@code r} when {@code rename}) and occurrence: {@code <key hex>#n}. */
    private static List<String> entryNames(MapData m, Renaming r, boolean rename) {
        var seen = new java.util.HashMap<String, Integer>();
        var out = new ArrayList<String>(m.entries().size());
        for (var e : m.entries()) {
            PlutusData k = e.key();
            String label;
            if (deeperThan(k, 64)) {
                label = "(deep key " + Integer.toHexString(DataKey.of(rename ? translated(k, r, true) : k).hashCode()) + ")";
            } else {
                label = HexFormat.of().formatHex(PlutusDataCborEncoder.encode(rename ? translated(k, r, true) : k));
            }
            int n = seen.merge(label, 1, Integer::sum) - 1;
            out.add(label + "#" + n);
        }
        return out;
    }

    /** How {@link #translatedMap} translates a map (by its keys alone). */
    enum Form { NONE, KEPT, RESORTED, PLACED }

    static Form form(MapData m, Renaming r) {
        if (!renamesAKey(m, r)) return Form.NONE;
        if (orderKept(m, r)) return Form.KEPT;
        return bytesKeysAscending(m) ? Form.RESORTED : Form.PLACED;
    }

    private static String brief(java.util.SortedSet<String> paths) {
        String all = String.join(", ", paths);
        return paths.size() + " place(s) [" + (all.length() > 400 ? all.substring(0, 400) + "…" : all) + "]";
    }
}
