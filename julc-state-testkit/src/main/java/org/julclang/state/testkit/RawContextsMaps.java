package org.julclang.state.testkit;

import org.julclang.core.PlutusData;
import org.julclang.core.PlutusData.ConstrData;
import org.julclang.core.PlutusData.IntData;
import org.julclang.core.PlutusData.ListData;
import org.julclang.core.PlutusData.MapData;

import java.math.BigInteger;
import java.util.ArrayList;
import java.util.List;
import java.util.function.UnaryOperator;

/**
 * ADR-0026 D10 rule 8 for BigMap state (M4; F42 on ADR r26): edits inside the map verifier's redeemer, which
 * {@link RawContexts} treats as opaque (a redeemer may be any data). A contract that opens or commits a BigMap reads its
 * claims there ({@code MapClaims}, the Rewarding redeemer of the map verifier, ADR-0002 D9): {@code Constr 0 [claims]}, a
 * claim {@code Constr 0 [policy, owner, field, oldRoot, reads, writes, newRoot]}, a read proof {@code Constr 0 [entry,
 * steps]}, a write proof {@code Constr 0 [before, after, steps]} and an entry {@code Constr 0 [key, present, value]}.
 * <ul>
 *   <li>The claims: a malformed element at every position (before and after the match), each claim replaced, retagged,
 *   with a field more, and each of its fields replaced (its owner retagged).</li>
 *   <li>Each claim's read proofs and write proofs: a malformed element at every position, each proof replaced, retagged,
 *   with a field more, its steps replaced; each entry of a proof (a read's entry, a write's {@code before} and
 *   {@code after}) replaced, retagged, with a field more, and each of its fields replaced ({@code present} also as an
 *   unknown constructor and as {@code True} with a field).</li>
 * </ul>
 * Same contract as {@link RawContexts}: an edit of an accepted V3 script context, applied alike to both validators'
 * contexts, by position (the claims' policy, which differs between the two, is never compared, only replaced alike).
 */
public final class RawContextsMaps {
    private RawContextsMaps() {}

    /** The {@link RawContexts.Variant#list} of these edits. */
    public static final String LIST = "map claims";

    static final PlutusData J_INT = new IntData(BigInteger.valueOf(-7));
    static final PlutusData J_TAG = new ConstrData(87, List.of());

    /** The edits of the map verifier's redeemers in {@code scriptContext} (none when it has no claims). */
    public static List<RawContexts.Variant> variants(PlutusData scriptContext) {
        var out = new ArrayList<RawContexts.Variant>();
        if (!(scriptContext instanceof ConstrData sc) || sc.fields().size() != 3 || !(sc.fields().get(0) instanceof ConstrData info)
                || info.fields().size() <= 9 || !(info.fields().get(9) instanceof MapData redeemers)) return out;
        for (int r = 0; r < redeemers.entries().size(); r++) {
            PlutusData v = redeemers.entries().get(r).value();
            if (!isMapClaims(v)) continue;
            List<PlutusData> claims = ((ListData) ((ConstrData) v).fields().get(0)).items();
            String where = "redeemer " + r + "'s claims";
            int rr = r;
            list(out, where, claims.size(), rr, new int[]{0});
            for (int i = 0; i < claims.size(); i++) {
                String claim = where + "[" + i + "]";
                int[] at = {0, i};
                node(out, claim, rr, at, 7);
                edit(out, claim + " owner tag 1", rr, append(at, 1), x -> retag(x, 1));
                ConstrData c = (ConstrData) claims.get(i);
                List<PlutusData> reads = ((ListData) c.fields().get(4)).items(), writes = ((ListData) c.fields().get(5)).items();
                list(out, claim + " reads", reads.size(), rr, append(at, 4));
                for (int j = 0; j < reads.size(); j++) {
                    String read = claim + " read[" + j + "]";
                    int[] rp = append(append(at, 4), j);
                    node(out, read, rr, rp, 2);
                    entry(out, read + " entry", rr, append(rp, 0));
                }
                list(out, claim + " writes", writes.size(), rr, append(at, 5));
                for (int j = 0; j < writes.size(); j++) {
                    String write = claim + " write[" + j + "]";
                    int[] wp = append(append(at, 5), j);
                    node(out, write, rr, wp, 3);
                    entry(out, write + " before", rr, append(wp, 0));
                    entry(out, write + " after", rr, append(wp, 1));
                }
            }
        }
        return out;
    }

    /** {@code Constr 0 [List of Constr 0 [7 fields]]}: the map verifier's redeemer. */
    static boolean isMapClaims(PlutusData v) {
        if (!(v instanceof ConstrData c) || c.tag() != 0 || c.fields().size() != 1 || !(c.fields().get(0) instanceof ListData l)) return false;
        if (l.items().isEmpty()) return false;
        for (PlutusData x : l.items()) {
            if (!(x instanceof ConstrData cl) || cl.tag() != 0 || cl.fields().size() != 7) return false;
            if (!(cl.fields().get(4) instanceof ListData) || !(cl.fields().get(5) instanceof ListData)) return false;
        }
        return true;
    }

    /** A list of {@code n} elements at {@code path}: a malformed element at every position, each element replaced. */
    private static void list(List<RawContexts.Variant> out, String where, int n, int r, int[] path) {
        for (int i = 0; i <= n; i++) {
            int at = i;
            for (PlutusData j : List.of(J_INT, J_TAG)) {
                edit(out, where + ": malformed element " + RawContexts.describe(j) + " at " + at, r, path, l -> {
                    var xs = new ArrayList<>(((ListData) l).items());
                    xs.add(at, j);
                    return new ListData(xs);
                });
            }
        }
    }

    /** A constructor of {@code n} fields at {@code path}: replaced, retagged, a field more, each field replaced. */
    private static void node(List<RawContexts.Variant> out, String where, int r, int[] path, int n) {
        edit(out, where + " replaced by " + RawContexts.describe(J_INT), r, path, x -> J_INT);
        edit(out, where + " tag 1", r, path, x -> retag(x, 1));
        edit(out, where + " with a field more", r, path, RawContextsMaps::extra);
        for (int f = 0; f < n; f++) {
            for (PlutusData j : List.of(J_INT, J_TAG)) edit(out, where + " field " + f + " replaced by " + RawContexts.describe(j), r, append(path, f), x -> j);
        }
    }

    /** An entry at {@code path}: as {@link #node}, and its {@code present} as an unknown constructor and as True with a field. */
    private static void entry(List<RawContexts.Variant> out, String where, int r, int[] path) {
        node(out, where, r, path, 3);
        edit(out, where + " present tag 2", r, append(path, 1), x -> new ConstrData(2, List.of()));
        edit(out, where + " present tag 1 with a field", r, append(path, 1), x -> new ConstrData(1, List.of(J_INT)));
    }

    private static void edit(List<RawContexts.Variant> out, String name, int r, int[] path, UnaryOperator<PlutusData> f) {
        out.add(new RawContexts.Variant(LIST, name, (c, k) -> RawContextsExtra.info(c, 9, m -> {
            var es = new ArrayList<>(((MapData) m).entries());
            var e = es.get(r);
            es.set(r, new PlutusData.Pair(e.key(), at(e.value(), path, 0, f)));
            return new MapData(es);
        })));
    }

    /** {@code d} with the node at {@code path} (constructor fields and list items, from {@code i}) replaced by {@code f}'s. */
    static PlutusData at(PlutusData d, int[] path, int i, UnaryOperator<PlutusData> f) {
        if (i == path.length) return f.apply(d);
        int k = path[i];
        if (d instanceof ConstrData c) {
            var fs = new ArrayList<>(c.fields());
            fs.set(k, at(fs.get(k), path, i + 1, f));
            return new ConstrData(c.tag(), fs);
        }
        var xs = new ArrayList<>(((ListData) d).items());
        xs.set(k, at(xs.get(k), path, i + 1, f));
        return new ListData(xs);
    }

    static PlutusData retag(PlutusData d, int tag) {
        return d instanceof ConstrData c ? new ConstrData(tag, c.fields()) : d;
    }

    static PlutusData extra(PlutusData d) {
        if (!(d instanceof ConstrData c)) return d;
        var fs = new ArrayList<>(c.fields());
        fs.add(J_INT);
        return new ConstrData(c.tag(), fs);
    }

    private static int[] append(int[] path, int k) {
        int[] p = java.util.Arrays.copyOf(path, path.length + 1);
        p[path.length] = k;
        return p;
    }
}
