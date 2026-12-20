package org.julclang.state.testkit;

import org.julclang.core.PlutusData;
import org.julclang.core.PlutusData.BytesData;
import org.julclang.core.PlutusData.ConstrData;
import org.julclang.core.PlutusData.IntData;
import org.julclang.core.PlutusData.ListData;
import org.julclang.core.PlutusData.MapData;

import java.math.BigInteger;
import java.util.ArrayList;
import java.util.List;
import java.util.function.UnaryOperator;

/**
 * More edit families for ADR-0026 D10 rule 8, beside {@link RawContexts} (kept byte-identical with m2d's): the shapes
 * #244's review r3 found unreached (C14, C15). Same contract as RawContexts: an edit of an accepted Plutus V3 script
 * context, applied alike to both validators' contexts.
 * <ul>
 *   <li>The inputs: a first input whose resolved output is missing, malformed or of an unknown constructor, in front of
 *   the real inputs, its out-ref another than any (JuLC's lookups read {@code inputs.head().resolved()} first).</li>
 *   <li>The outputs: an empty list, and a malformed head (JuLC's {@code tx.outputs().head()}); each output's datum with a
 *   field more, in place (an inline datum's first field is what JuLC reads).</li>
 *   <li>The script info: a field more, and an unknown constructor with the same fields; each of its constructor fields
 *   (a certificate, a voter, a credential, an out-ref) with a field more. Every purpose kind gets them.</li>
 *   <li>The redeemers map: each key (a script purpose) with a field more, and with an unknown constructor.</li>
 *   <li>The certificates: each with a field more. The votes: each voter, and each of its action ids, with a field more.
 *   The proposal procedures: each with a field more.</li>
 * </ul>
 */
public final class RawContextsExtra {
    private RawContextsExtra() {}

    static final PlutusData J_INT = new IntData(BigInteger.valueOf(-7));
    static final PlutusData J_TAG = new ConstrData(87, List.of());
    /** An out-ref no context of the suites holds. */
    static final PlutusData OTHER_REF = new ConstrData(0, List.of(new BytesData(filled(32, 0xEE)), new IntData(BigInteger.valueOf(99))));

    /** The edits of {@code scriptContext} (a V3 context whose TxInfo has the ledger's shape). */
    public static List<RawContexts.Variant> variants(PlutusData scriptContext) {
        var out = new ArrayList<RawContexts.Variant>();
        if (!(scriptContext instanceof ConstrData sc) || sc.fields().size() != 3 || !(sc.fields().get(0) instanceof ConstrData info)) return out;
        int n = info.fields().size();
        // The inputs' head (C14).
        if (n > 0 && info.fields().get(0) instanceof ListData) {
            add(out, "inputs", "a first input with its out-ref only", c -> list(c, 0, xs -> prepend(xs, new ConstrData(0, List.of(OTHER_REF)))));
            add(out, "inputs", "a first input whose resolved output is " + describe(J_INT),
                    c -> list(c, 0, xs -> prepend(xs, new ConstrData(0, List.of(OTHER_REF, J_INT)))));
            add(out, "inputs", "a first input whose resolved output is " + describe(J_TAG),
                    c -> list(c, 0, xs -> prepend(xs, new ConstrData(0, List.of(OTHER_REF, J_TAG)))));
        }
        // The outputs' head (C14).
        if (n > 2 && info.fields().get(2) instanceof ListData outs) {
            add(out, "outputs", "no outputs", c -> list(c, 2, xs -> new ArrayList<>()));
            // Each output's datum (a constructor) with a field more, in place (review r3 V100's mirror): JuLC's taggedWith
            // reads an inline datum's first field only.
            for (int i = 0; i < outs.items().size(); i++) {
                int at = i;
                if (outs.items().get(i) instanceof ConstrData o && o.fields().size() == 4 && o.fields().get(2) instanceof ConstrData d
                        && !d.fields().isEmpty()) {
                    add(out, "outputs", "outputs " + at + ": datum Constr " + d.tag() + " with a field more", c -> list(c, 2, xs -> {
                        xs.set(at, with(xs.get(at), 2, extra(((ConstrData) xs.get(at)).fields().get(2))));
                        return xs;
                    }));
                }
            }
            if (!outs.items().isEmpty()) {
                add(out, "outputs", "the head output replaced by " + describe(J_INT), c -> list(c, 2, xs -> {
                    xs.set(0, J_INT);
                    return xs;
                }));
                add(out, "outputs", "the head output replaced by " + describe(J_TAG), c -> list(c, 2, xs -> {
                    xs.set(0, J_TAG);
                    return xs;
                }));
            }
        }
        // The script info (C15), for whatever purpose this context has.
        if (sc.fields().get(2) instanceof ConstrData si) {
            String kind = "script info (purpose " + si.tag() + ")";
            add(out, "script info", kind + " with a field more", c -> top(c, 2, x -> extra(x)));
            add(out, "script info", kind + " under an unknown constructor 9", c -> top(c, 2, x -> new ConstrData(9, ((ConstrData) x).fields())));
            for (int i = 0; i < si.fields().size(); i++) {
                if (!(si.fields().get(i) instanceof ConstrData)) continue;
                int at = i;
                add(out, "script info", kind + ": field " + at + " with a field more",
                        c -> top(c, 2, x -> with(x, at, extra(((ConstrData) x).fields().get(at)))));
            }
        }
        // The redeemers' keys (C15: a governor reads the redeemer of its own purpose).
        if (n > 9 && info.fields().get(9) instanceof MapData m) {
            for (int i = 0; i < m.entries().size(); i++) {
                int at = i;
                if (!(m.entries().get(i).key() instanceof ConstrData)) continue;
                add(out, "redeemers", "redeemer " + at + "'s purpose with a field more", c -> mapKey(c, 9, at, RawContextsExtra::extra));
                add(out, "redeemers", "redeemer " + at + "'s purpose under an unknown constructor 9",
                        c -> mapKey(c, 9, at, k -> new ConstrData(9, ((ConstrData) k).fields())));
            }
        }
        // The certificates, the voters and their action ids, the proposal procedures: a field more.
        if (n > 5 && info.fields().get(5) instanceof ListData certs) {
            for (int i = 0; i < certs.items().size(); i++) {
                int at = i;
                if (certs.items().get(i) instanceof ConstrData) add(out, "certificates", "certificate " + at + " with a field more", c -> list(c, 5, xs -> {
                    xs.set(at, extra(xs.get(at)));
                    return xs;
                }));
            }
        }
        if (n > 12 && info.fields().get(12) instanceof MapData votes) {
            for (int i = 0; i < votes.entries().size(); i++) {
                int at = i;
                var e = votes.entries().get(i);
                if (e.key() instanceof ConstrData) add(out, "votes", "voter " + at + " with a field more", c -> mapKey(c, 12, at, RawContextsExtra::extra));
                if (e.value() instanceof MapData inner) {
                    for (int j = 0; j < inner.entries().size(); j++) {
                        int jj = j;
                        if (inner.entries().get(j).key() instanceof ConstrData) {
                            add(out, "votes", "voter " + at + "'s action id " + jj + " with a field more",
                                    c -> mapValue(c, 12, at, v -> mapKeyOf((MapData) v, jj, RawContextsExtra::extra)));
                        }
                    }
                }
            }
        }
        if (n > 13 && info.fields().get(13) instanceof ListData props) {
            for (int i = 0; i < props.items().size(); i++) {
                int at = i;
                if (props.items().get(i) instanceof ConstrData) add(out, "proposal procedures", "proposal " + at + " with a field more",
                        c -> list(c, 13, xs -> {
                            xs.set(at, extra(xs.get(at)));
                            return xs;
                        }));
            }
        }
        return out;
    }

    // ------------------------------------------------------------------ data

    private static void add(List<RawContexts.Variant> out, String list, String name, UnaryOperator<PlutusData> edit) {
        out.add(new RawContexts.Variant(list, name, (c, k) -> edit.apply(c)));
    }

    private static List<PlutusData> prepend(List<PlutusData> xs, PlutusData x) {
        xs.add(0, x);
        return xs;
    }

    /** {@code d} (a constructor) with {@link #J_INT} appended to its fields. */
    static PlutusData extra(PlutusData d) {
        var c = (ConstrData) d;
        var fs = new ArrayList<>(c.fields());
        fs.add(J_INT);
        return new ConstrData(c.tag(), fs);
    }

    static PlutusData with(PlutusData d, int i, PlutusData v) {
        var c = (ConstrData) d;
        var fs = new ArrayList<>(c.fields());
        fs.set(i, v);
        return new ConstrData(c.tag(), fs);
    }

    /** The script context with its field {@code i} (0 TxInfo, 1 redeemer, 2 script info) edited. */
    static PlutusData top(PlutusData c, int i, UnaryOperator<PlutusData> f) {
        return with(c, i, f.apply(((ConstrData) c).fields().get(i)));
    }

    static PlutusData info(PlutusData c, int field, UnaryOperator<PlutusData> f) {
        return top(c, 0, info -> with(info, field, f.apply(((ConstrData) info).fields().get(field))));
    }

    static PlutusData list(PlutusData c, int field, UnaryOperator<List<PlutusData>> f) {
        return info(c, field, l -> new ListData(f.apply(new ArrayList<>(((ListData) l).items()))));
    }

    static PlutusData mapKey(PlutusData c, int field, int at, UnaryOperator<PlutusData> f) {
        return info(c, field, m -> mapKeyOf((MapData) m, at, f));
    }

    static PlutusData mapKeyOf(MapData m, int at, UnaryOperator<PlutusData> f) {
        var es = new ArrayList<>(m.entries());
        var e = es.get(at);
        es.set(at, new PlutusData.Pair(f.apply(e.key()), e.value()));
        return new MapData(es);
    }

    static PlutusData mapValue(PlutusData c, int field, int at, UnaryOperator<PlutusData> f) {
        return info(c, field, m -> {
            var es = new ArrayList<>(((MapData) m).entries());
            var e = es.get(at);
            es.set(at, new PlutusData.Pair(e.key(), f.apply(e.value())));
            return new MapData(es);
        });
    }

    static String describe(PlutusData d) {
        return d instanceof IntData i ? "the integer " + i.value() : d instanceof ConstrData c ? "Constr " + c.tag() + " []" : "a value";
    }

    static byte[] filled(int n, int b) {
        byte[] x = new byte[n];
        java.util.Arrays.fill(x, (byte) b);
        return x;
    }
}
