package org.julclang.state.toolchain;

import org.julclang.core.PlutusData;
import org.julclang.core.PlutusData.BytesData;
import org.julclang.core.PlutusData.ConstrData;
import org.julclang.core.PlutusData.IntData;
import org.julclang.core.PlutusData.ListData;
import org.julclang.core.PlutusData.MapData;
import org.julclang.state.testkit.RawContexts;

import java.math.BigInteger;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.function.UnaryOperator;

/**
 * #262 V1001 (Fable r1): semantic edits of the map verifier's {@code MapClaims}, beside RawContextsMaps' structural ones
 * (malformed elements, retags, fields replaced by junk). Each is a well-typed redeemer that says something else:
 * <ul>
 *   <li>the claims: each one missing, duplicated (in place and at the end), reversed and each adjacent pair swapped; of
 *       two claims, their owners, fields and roots swapped (distinct roots of a two-map state);</li>
 *   <li>each claim for another policy, another owner (another index, another transaction), another field (one more, one
 *       less), its old root set to its new root and its new root to its old;</li>
 *   <li>each claim's reads: one missing, duplicated, its entry's {@code present} flipped, its value replaced, its key
 *       changed; each claim's writes, so that they do not net: one missing, duplicated, adjacent ones swapped, a write's
 *       {@code after} equal to its {@code before} (a write of nothing; only on a write that changes its entry), its {@code after} value replaced, its
 *       {@code before}'s {@code present} flipped, its key changed in {@code before} and {@code after}.</li>
 * </ul>
 * Applied alike to both validators' contexts, by position, after or before the policy renaming ({@link AikenLeg#mapClaims}):
 * the claims at another policy name a policy neither script has.
 */
final class AikenMapClaimEdits {
    private AikenMapClaimEdits() {}

    static final String LIST = "map claims (semantic)";
    static final byte[] OTHER_POLICY = filled(28, 0xC1);

    static byte[] filled(int n, int b) {
        byte[] x = new byte[n];
        Arrays.fill(x, (byte) b);
        return x;
    }

    /** The semantic edits of every MapClaims redeemer of {@code scriptContext} (none without claims). */
    static List<RawContexts.Variant> variants(PlutusData scriptContext) {
        var out = new ArrayList<RawContexts.Variant>();
        if (!(scriptContext instanceof ConstrData sc) || sc.fields().size() != 3 || !(sc.fields().get(0) instanceof ConstrData info)
                || info.fields().size() <= 9 || !(info.fields().get(9) instanceof MapData redeemers)) return out;
        for (int r = 0; r < redeemers.entries().size(); r++) {
            PlutusData v = redeemers.entries().get(r).value();
            if (!isMapClaims(v)) continue;
            List<PlutusData> claims = ((ListData) ((ConstrData) v).fields().get(0)).items();
            int n = claims.size(), rr = r;
            String w = "redeemer " + r + "'s claims";
            for (int i = 0; i < n; i++) {
                int at = i;
                claims(out, w + ": claim " + i + " missing", rr, xs -> {
                    xs.remove(at);
                    return xs;
                });
                claims(out, w + ": claim " + i + " duplicated in place", rr, xs -> {
                    xs.add(at, xs.get(at));
                    return xs;
                });
                claims(out, w + ": claim " + i + " duplicated at the end", rr, xs -> {
                    xs.add(xs.get(at));
                    return xs;
                });
            }
            if (n >= 2) {
                claims(out, w + " reversed", rr, xs -> {
                    Collections.reverse(xs);
                    return xs;
                });
                for (int i = 0; i + 1 < n; i++) {
                    int a = i, b = i + 1;
                    claims(out, w + ": claims " + a + " and " + b + " swapped", rr, xs -> {
                        Collections.swap(xs, a, b);
                        return xs;
                    });
                    claims(out, w + ": the owners of claims " + a + " and " + b + " swapped", rr, xs -> swapFields(xs, a, b, 1));
                    claims(out, w + ": the fields of claims " + a + " and " + b + " swapped", rr, xs -> swapFields(xs, a, b, 2));
                    claims(out, w + ": the roots of claims " + a + " and " + b + " swapped", rr, xs -> swapFields(swapFields(xs, a, b, 3), a, b, 6));
                }
            }
            for (int i = 0; i < n; i++) {
                ConstrData c = (ConstrData) claims.get(i);
                String claim = w + "[" + i + "]";
                int ci = i;
                field(out, claim + " for another policy", rr, ci, 0, x -> new BytesData(OTHER_POLICY.clone()));
                field(out, claim + " for another owner (index + 1)", rr, ci, 1, x -> outRef(x, false));
                field(out, claim + " for another owner (another transaction)", rr, ci, 1, x -> outRef(x, true));
                field(out, claim + " for the next field", rr, ci, 2, x -> new IntData(((IntData) x).value().add(BigInteger.ONE)));
                field(out, claim + " for the previous field", rr, ci, 2, x -> new IntData(((IntData) x).value().subtract(BigInteger.ONE)));
                PlutusData oldRoot = c.fields().get(3), newRoot = c.fields().get(6);
                if (!oldRoot.equals(newRoot)) {
                    // #262 r2: the other root is read from the claim being edited, never carried from the listed context.
                    claims(out, claim + " old root = its new root", rr, xs -> {
                        var c0 = (ConstrData) xs.get(ci);
                        xs.set(ci, withField(c0, 3, c0.fields().get(6)));
                        return xs;
                    });
                    claims(out, claim + " new root = its old root", rr, xs -> {
                        var c0 = (ConstrData) xs.get(ci);
                        xs.set(ci, withField(c0, 6, c0.fields().get(3)));
                        return xs;
                    });
                } else {
                    field(out, claim + " new root changed", rr, ci, 6, AikenMapClaimEdits::otherBytes);
                }
                List<PlutusData> reads = ((ListData) c.fields().get(4)).items(), writes = ((ListData) c.fields().get(5)).items();
                for (int j = 0; j < reads.size(); j++) {
                    int rj = j;
                    String read = claim + " read " + j;
                    proofs(out, read + " missing", rr, ci, 4, xs -> {
                        xs.remove(rj);
                        return xs;
                    });
                    proofs(out, read + " duplicated", rr, ci, 4, xs -> {
                        xs.add(rj, xs.get(rj));
                        return xs;
                    });
                    proofs(out, read + "'s present flipped", rr, ci, 4, xs -> entry(xs, rj, 0, e -> withField(e, 1, flip(field(e, 1)))));
                    proofs(out, read + "'s value replaced", rr, ci, 4, xs -> entry(xs, rj, 0, e -> withField(e, 2, otherValue(field(e, 2)))));
                    proofs(out, read + "'s key changed", rr, ci, 4, xs -> entry(xs, rj, 0, e -> withField(e, 0, otherBytes(field(e, 0)))));
                }
                for (int j = 0; j < writes.size(); j++) {
                    int wj = j;
                    String write = claim + " write " + j;
                    proofs(out, write + " missing", rr, ci, 5, xs -> {
                        xs.remove(wj);
                        return xs;
                    });
                    proofs(out, write + " duplicated", rr, ci, 5, xs -> {
                        xs.add(wj, xs.get(wj));
                        return xs;
                    });
                    if (wj + 1 < writes.size()) {
                        proofs(out, claim + " writes " + j + " and " + (j + 1) + " swapped", rr, ci, 5, xs -> {
                            Collections.swap(xs, wj, wj + 1);
                            return xs;
                        });
                    }
                    // #262 r4 (after #253 r6 V643): only where the base's write changes its entry (as the roots' edits are, above);
                    // on a write that already writes nothing, the edit would change neither base (a vacuous edit: a problem).
                    if (!field(writes.get(wj), 0).equals(field(writes.get(wj), 1))) {
                        proofs(out, write + "'s after = its before (a write of nothing)", rr, ci, 5,
                                xs -> set(xs, wj, p -> withField(p, 1, field(p, 0))));
                    }
                    proofs(out, write + "'s after value replaced", rr, ci, 5, xs -> entry(xs, wj, 1, e -> withField(e, 2, otherValue(field(e, 2)))));
                    proofs(out, write + "'s after present flipped", rr, ci, 5, xs -> entry(xs, wj, 1, e -> withField(e, 1, flip(field(e, 1)))));
                    proofs(out, write + "'s before present flipped", rr, ci, 5, xs -> entry(xs, wj, 0, e -> withField(e, 1, flip(field(e, 1)))));
                    proofs(out, write + "'s key changed (before and after)", rr, ci, 5,
                            xs -> entry(entry(xs, wj, 0, e -> withField(e, 0, otherBytes(field(e, 0)))), wj, 1, e -> withField(e, 0, otherBytes(field(e, 0)))));
                }
            }
        }
        return out;
    }

    /**
     * #262 r5 C349: the writes of every MapClaims redeemer of {@code scriptContext}, named as {@link #variants} names their
     * edits ("redeemer r's claims[i] write j"), read from the context alone; with {@code changing}, only the writes whose
     * after differs from their before (those that carry "a write of nothing").
     */
    static List<String> writes(PlutusData scriptContext, boolean changing) {
        var out = new ArrayList<String>();
        if (!(scriptContext instanceof ConstrData sc) || sc.fields().size() != 3 || !(sc.fields().get(0) instanceof ConstrData info)
                || info.fields().size() <= 9 || !(info.fields().get(9) instanceof MapData redeemers)) return out;
        for (int r = 0; r < redeemers.entries().size(); r++) {
            PlutusData v = redeemers.entries().get(r).value();
            if (!isMapClaims(v)) continue;
            List<PlutusData> claims = ((ListData) ((ConstrData) v).fields().get(0)).items();
            for (int i = 0; i < claims.size(); i++) {
                List<PlutusData> ws = ((ListData) ((ConstrData) claims.get(i)).fields().get(5)).items();
                for (int j = 0; j < ws.size(); j++) {
                    if (!changing || !field(ws.get(j), 0).equals(field(ws.get(j), 1))) out.add("redeemer " + r + "'s claims[" + i + "] write " + j);
                }
            }
        }
        return out;
    }

    static boolean isMapClaims(PlutusData v) {
        if (!(v instanceof ConstrData c) || c.tag() != 0 || c.fields().size() != 1 || !(c.fields().get(0) instanceof ListData l)) return false;
        if (l.items().isEmpty()) return false;
        for (PlutusData x : l.items()) {
            if (!(x instanceof ConstrData cl) || cl.tag() != 0 || cl.fields().size() != 7) return false;
            if (!(cl.fields().get(4) instanceof ListData) || !(cl.fields().get(5) instanceof ListData)) return false;
            if (!(cl.fields().get(2) instanceof IntData) || !(cl.fields().get(1) instanceof ConstrData)) return false;
        }
        return true;
    }

    // ------------------------------------------------------------------ edits

    private static void claims(List<RawContexts.Variant> out, String name, int r, UnaryOperator<List<PlutusData>> f) {
        out.add(new RawContexts.Variant(LIST, name, (c, k) -> redeemer(c, r, v -> {
            var cf = (ConstrData) v;
            var xs = new ArrayList<>(((ListData) cf.fields().get(0)).items());
            return new ConstrData(cf.tag(), List.of(new ListData(f.apply(xs))));
        })));
    }

    private static void field(List<RawContexts.Variant> out, String name, int r, int claim, int field, UnaryOperator<PlutusData> f) {
        claims(out, name, r, xs -> {
            xs.set(claim, withField(xs.get(claim), field, f.apply(field(xs.get(claim), field))));
            return xs;
        });
    }

    private static void proofs(List<RawContexts.Variant> out, String name, int r, int claim, int field, UnaryOperator<List<PlutusData>> f) {
        field(out, name, r, claim, field, l -> new ListData(f.apply(new ArrayList<>(((ListData) l).items()))));
    }

    private static List<PlutusData> swapFields(List<PlutusData> xs, int a, int b, int field) {
        PlutusData fa = field(xs.get(a), field), fb = field(xs.get(b), field);
        xs.set(a, withField(xs.get(a), field, fb));
        xs.set(b, withField(xs.get(b), field, fa));
        return xs;
    }

    /** A proof list with proof {@code j}'s entry {@code e} (a read's 0; a write's 0 before, 1 after) replaced. */
    private static List<PlutusData> entry(List<PlutusData> xs, int j, int e, UnaryOperator<PlutusData> f) {
        return set(xs, j, p -> withField(p, e, f.apply(field(p, e))));
    }

    private static List<PlutusData> set(List<PlutusData> xs, int j, UnaryOperator<PlutusData> f) {
        xs.set(j, f.apply(xs.get(j)));
        return xs;
    }

    private static PlutusData redeemer(PlutusData c, int r, UnaryOperator<PlutusData> f) {
        var sc = (ConstrData) c;
        var info = (ConstrData) sc.fields().get(0);
        var es = new ArrayList<>(((MapData) info.fields().get(9)).entries());
        es.set(r, new PlutusData.Pair(es.get(r).key(), f.apply(es.get(r).value())));
        var fs = new ArrayList<>(info.fields());
        fs.set(9, new MapData(es));
        return new ConstrData(sc.tag(), List.of(new ConstrData(info.tag(), fs), sc.fields().get(1), sc.fields().get(2)));
    }

    static PlutusData field(PlutusData d, int i) {
        return ((ConstrData) d).fields().get(i);
    }

    static PlutusData withField(PlutusData d, int i, PlutusData v) {
        var c = (ConstrData) d;
        var fs = new ArrayList<>(c.fields());
        fs.set(i, v);
        return new ConstrData(c.tag(), fs);
    }

    /** An out-ref ({@code Constr 0 [B txid, I index]}) with its index one more, or its transaction id's first byte flipped. */
    private static PlutusData outRef(PlutusData x, boolean tx) {
        var c = (ConstrData) x;
        if (c.fields().size() != 2 || !(c.fields().get(0) instanceof BytesData id) || !(c.fields().get(1) instanceof IntData ix)) {
            return new ConstrData(c.tag() + 1, c.fields());
        }
        if (!tx) return new ConstrData(c.tag(), List.of(id, new IntData(ix.value().add(BigInteger.ONE))));
        return new ConstrData(c.tag(), List.of(otherBytes(id), ix));
    }

    /** A Bool flipped ({@code Constr 0 []} and {@code Constr 1 []}); anything else as it is. */
    private static PlutusData flip(PlutusData b) {
        if (b instanceof ConstrData c && c.fields().isEmpty() && (c.tag() == 0 || c.tag() == 1)) return new ConstrData(1 - c.tag(), List.of());
        return b;
    }

    /** Bytes with their first byte flipped (one byte when empty). */
    static PlutusData otherBytes(PlutusData x) {
        if (!(x instanceof BytesData b)) return x;
        byte[] v = b.value().clone();
        if (v.length == 0) return new BytesData(new byte[]{0x5A});
        v[0] ^= (byte) 0xFF;
        return new BytesData(v);
    }

    /** A value of the same kind, changed: an integer plus one, bytes changed, other data wrapped. */
    private static PlutusData otherValue(PlutusData x) {
        if (x instanceof IntData i) return new IntData(i.value().add(BigInteger.ONE));
        if (x instanceof BytesData) return otherBytes(x);
        if (x instanceof ConstrData c) return new ConstrData(c.tag() + 1, c.fields());
        return new IntData(BigInteger.valueOf(7));
    }
}
