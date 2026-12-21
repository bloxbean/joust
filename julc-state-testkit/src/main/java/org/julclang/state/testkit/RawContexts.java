package org.julclang.state.testkit;

import org.julclang.core.PlutusData;
import org.julclang.core.PlutusData.BytesData;
import org.julclang.core.PlutusData.ConstrData;
import org.julclang.core.PlutusData.IntData;
import org.julclang.core.PlutusData.ListData;
import org.julclang.core.PlutusData.MapData;
import org.julclang.core.PlutusData.Pair;

import java.math.BigInteger;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.function.UnaryOperator;

/**
 * ADR-0026 D10 rule 8 (the raw-context differential): edits of an accepted Plutus V3 script context that put malformed
 * data where a validator reads the transaction. Two validators of one contract are compared on each edited context:
 * the Aiken one must never accept what the JuLC one refuses, and outside D12's refuse-more classes their verdicts must
 * be equal.
 *
 * <p>Every list and map of the TxInfo is edited: inputs, reference inputs, outputs, certificates, signatories, proposal
 * procedures (lists); mint, withdrawals, redeemers, datums, votes (maps); and the scalar fields (fee, validity range,
 * transaction id, treasury fields). For a list: a malformed element inserted at every position (before and after any
 * match), and each element replaced. For a TxInInfo or TxOut: each field replaced, the out-ref's, address's,
 * credentials', datum's and reference script's constructor tags put out of range, and the value's keys reordered and
 * repeated; a finite validity bound's type replaced by a constructor that is not Finite but carries the same time;
 * and an output paying a key, copied after itself with no datum, with a datum hash (a ledger admits both: their
 * verdicts must be equal), with an unknown datum constructor and with an unknown payment credential constructor. For a map: a malformed entry first and last, each key
 * and each value replaced, each entry repeated, the order reversed.
 *
 * <p>The same edit is applied to both validators' contexts. They differ only in the script's own hash (and so, in a
 * value, in where the own policy sorts): lists and the non-value maps are edited by position, a value's entries by key,
 * through {@code key}, which maps a policy of the first context to the same policy in the other.
 */
public final class RawContexts {
    private RawContexts() {}

    /** An edit of a script context: {@code key} maps a value key read from the context the variants came from. */
    @FunctionalInterface
    public interface Edit {
        PlutusData apply(PlutusData scriptContext, UnaryOperator<PlutusData> key);
    }

    /** One edited context: the TxInfo list or map it edits ({@link #LISTS}), what it does, and the edit. */
    public record Variant(String list, String name, Edit edit) {}

    /** The TxInfo positions edited, by name (V3 field order), then the script info (the spend's datum argument). */
    public static final List<String> LISTS = List.of("inputs", "reference inputs", "outputs", "fee", "mint", "certificates",
            "withdrawals", "validity range", "signatories", "redeemers", "datums", "transaction id", "votes",
            "proposal procedures", "treasury", "script info", "redeemer values");

    /** How deep {@link #redeemerLists} looks into a redeemer's value for a list (a field's list's element's field's list). */
    static final int REDEEMER_DEPTH = 4;

    static final PlutusData J_INT = new IntData(BigInteger.valueOf(-7));
    static final PlutusData J_TAG = new ConstrData(87, List.of());
    static final PlutusData J_SHORT = new BytesData(new byte[27]);

    /** The edits of {@code scriptContext} (a V3 context whose TxInfo has the ledger's shape). */
    public static List<Variant> variants(PlutusData scriptContext) {
        ConstrData info = txInfo(scriptContext);
        var out = new ArrayList<Variant>();
        int n = info.fields().size();
        for (int field : new int[]{0, 1, 2, 5, 8, 13}) {
            if (field >= n || !(info.fields().get(field) instanceof ListData l)) continue;
            String list = LISTS.get(field);
            List<PlutusData> junk = field == 8 ? List.of(J_INT, J_TAG, J_SHORT) : List.of(J_INT, J_TAG);
            for (int i = 0; i <= l.items().size(); i++) {
                for (PlutusData j : junk) {
                    int at = i;
                    out.add(new Variant(list, "malformed element " + describe(j) + " at " + at, (c, k) -> editList(c, field, xs -> {
                        xs.add(at, j);
                        return xs;
                    })));
                }
            }
            for (int i = 0; i < l.items().size(); i++) {
                int at = i;
                for (PlutusData j : junk) {
                    out.add(new Variant(list, "element " + at + " replaced by " + describe(j), (c, k) -> editList(c, field, xs -> {
                        xs.set(at, j);
                        return xs;
                    })));
                }
                PlutusData e = l.items().get(i);
                if (field == 0 || field == 1) inInfo(out, list, field, at, e);
                if (field == 2) txOut(out, list + " " + at, e, (c, f) -> editList(c, field, xs -> {
                    xs.set(at, f.apply(xs.get(at)));
                    return xs;
                }));
                if (field == 2) keyOutputCopies(out, at, e);
            }
        }
        if (n > 4) value(out, "mint", "", info.fields().get(4), (c, f) -> editField(c, 4, f));
        if (n > 7) bounds(out, info.fields().get(7));
        // A spend's datum argument as None (the own input still holding its inline datum): no ledger passes it, and a
        // validator that reads the state from its own input must answer it as JuLC's boundary check does.
        if (scriptContext instanceof ConstrData sc && sc.fields().size() == 3 && sc.fields().get(2) instanceof ConstrData si
                && is(si, 1) && si.fields().size() == 2 && si.fields().get(1) instanceof ConstrData d && is(d, 0)) {
            out.add(new Variant("script info", "the datum argument None", (c, k) -> {
                var cs = (ConstrData) c;
                var info2 = (ConstrData) cs.fields().get(2);
                return withField(c, 2, withField(info2, 1, new ConstrData(1, List.of())));
            }));
        }
        for (int field : new int[]{6, 9, 10, 12}) {
            if (field >= n || !(info.fields().get(field) instanceof MapData m)) continue;
            map(out, LISTS.get(field), field, m);
        }
        if (n > 9 && info.fields().get(9) instanceof MapData rs) redeemerLists(out, rs);
        for (int field : new int[]{3, 7, 11, 14, 15}) {
            if (field >= n) continue;
            String list = field >= 14 ? "treasury" : LISTS.get(field);
            for (PlutusData j : List.of(J_INT, J_TAG)) {
                if (j.equals(info.fields().get(field))) continue;
                out.add(new Variant(list, "field " + field + " replaced by " + describe(j), (c, k) -> editField(c, field, x -> j)));
            }
        }
        return out;
    }

    /**
     * An output paying a key, copied right after itself with no datum and with a datum hash (an extra payment to the same
     * key, which a helper reading the outputs by datum must pass over: well formed, a ledger admits both), and with a datum
     * constructor no ledger writes, 3, holding a hash, and with a payment credential constructor no ledger writes, 2 (a
     * helper dispatching on either must fail on it, as JuLC's switch does, and not pass it over). D12: the verdicts must
     * be equal.
     */
    private static void keyOutputCopies(List<Variant> out, int at, PlutusData o) {
        if (!(o instanceof ConstrData t) || t.fields().size() != 4) return;
        if (!(field(field(t, 0), 0) instanceof ConstrData pc) || !is(pc, 0)) return;
        PlutusData none = new ConstrData(0, List.of());
        PlutusData hash = new ConstrData(1, List.of(new BytesData(new byte[32])));
        PlutusData unknown = new ConstrData(3, List.of(new BytesData(new byte[32])));
        for (PlutusData d : List.of(none, hash, unknown)) {
            out.add(new Variant("outputs", "outputs " + at + " copied after it with " + (d == none ? "no datum" : d == hash ? "a datum hash"
                    : "datum Constr 3 [32 bytes]"),
                    (c, k) -> editList(c, 2, xs -> {
                        xs.add(at + 1, withField(xs.get(at), 2, d));
                        return xs;
                    })));
        }
        out.add(new Variant("outputs", "outputs " + at + " copied after it with payment credential tag 2", (c, k) -> editList(c, 2, xs -> {
            PlutusData x = xs.get(at);
            xs.add(at + 1, withField(x, 0, withField(field(x, 0), 0, retag(field(field(x, 0), 0), 2))));
            return xs;
        })));
    }

    /**
     * The validity range's bounds (#230 review round 5, D15): a finite bound's type replaced by a constructor that is not
     * Finite but carries the same time (NegativeInfinity and PositiveInfinity with a time field, an unknown constructor 9
     * with and without it), the inclusive flag kept. A reader that takes the time without dispatching on the type would
     * accept these. Also a Finite bound with an extra field after its time, and one without its time (no signatory).
     */
    private static void bounds(List<Variant> out, PlutusData range) {
        if (!(range instanceof ConstrData r) || r.fields().size() != 2) return;
        for (int b = 0; b < 2; b++) {
            if (!(field(r, b) instanceof ConstrData bound) || bound.fields().size() != 2) continue;
            if (!(field(bound, 0) instanceof ConstrData type) || !is(type, 1) || type.fields().size() != 1) continue;
            PlutusData time = type.fields().get(0);
            String which = b == 0 ? "lower" : "upper";
            int bb = b;
            for (PlutusData t : List.of(new ConstrData(0, List.of(time)), new ConstrData(2, List.of(time)), new ConstrData(9, List.of(time)),
                    new ConstrData(9, List.of()))) {
                var ct = (ConstrData) t;
                out.add(new Variant("validity range", which + " bound type replaced by Constr " + ct.constructorTag() + (ct.fields().isEmpty() ? " []" : " [its time]"),
                        (c, k) -> editField(c, 7, x -> withField(x, bb, withField(field(x, bb), 0, t)))));
            }
            // A Finite bound with a field after its time (ADR-0026 D10 rule 4): both readers take the first field and
            // dispatch on the constructor alone, so the verdicts must be equal (no reader may treat it as infinite).
            PlutusData extra = new ConstrData(1, List.of(time, J_INT));
            out.add(new Variant("validity range", which + " bound type Constr 1 [its time, an extra field]",
                    (c, k) -> editField(c, 7, x -> withField(x, bb, withField(field(x, bb), 0, extra)))));
            // A Finite bound without its time, and no signatory: JuLC computes every conjunct of the context check, so the
            // bound's read fails even though the signature check is already False (the forced reads, #230 review round 4).
            PlutusData noTime = new ConstrData(1, List.of());
            out.add(new Variant("validity range", which + " bound type Constr 1 [] and no signatory",
                    (c, k) -> editField(editField(c, 7, x -> withField(x, bb, withField(field(x, bb), 0, noTime))), 8, x -> new ListData(List.of()))));
        }
    }

    /** A TxInInfo at {@code at} of list {@code field}: its out-ref and its resolved output. */
    private static void inInfo(List<Variant> out, String list, int field, int at, PlutusData e) {
        if (!(e instanceof ConstrData in) || in.fields().size() != 2) return;
        String where = list + " " + at;
        TxOutEdit self = (c, f) -> editList(c, field, xs -> {
            xs.set(at, f.apply(xs.get(at)));
            return xs;
        });
        out.add(new Variant(list, where + ": out-ref replaced by " + describe(J_INT), (c, k) -> self.apply(c, x -> withField(x, 0, J_INT))));
        out.add(new Variant(list, where + ": out-ref tag 1", (c, k) -> self.apply(c, x -> withField(x, 0, retag(field(x, 0), 1)))));
        out.add(new Variant(list, where + ": out-ref id replaced by " + describe(J_INT),
                (c, k) -> self.apply(c, x -> withField(x, 0, withField(field(x, 0), 0, J_INT)))));
        out.add(new Variant(list, where + ": out-ref index replaced by " + describe(J_SHORT),
                (c, k) -> self.apply(c, x -> withField(x, 0, withField(field(x, 0), 1, J_SHORT)))));
        out.add(new Variant(list, where + ": resolved output replaced by " + describe(J_INT), (c, k) -> self.apply(c, x -> withField(x, 1, J_INT))));
        txOut(out, where + ": resolved", in.fields().get(1), (c, f) -> self.apply(c, x -> withField(x, 1, f.apply(field(x, 1)))));
    }

    @FunctionalInterface
    private interface TxOutEdit {
        PlutusData apply(PlutusData scriptContext, UnaryOperator<PlutusData> edit);
    }

    /** A TxOut, reached through {@code at}: its fields, tags and value. */
    private static void txOut(List<Variant> out, String where, PlutusData o, TxOutEdit at) {
        if (!(o instanceof ConstrData t) || t.fields().size() != 4) return;
        String list = where.startsWith("outputs") ? "outputs" : where.startsWith("reference inputs") ? "reference inputs" : "inputs";
        for (int f = 0; f < 4; f++) {
            int ff = f;
            out.add(new Variant(list, where + " output field " + f + " replaced by " + describe(J_INT), (c, k) -> at.apply(c, x -> withField(x, ff, J_INT))));
        }
        out.add(new Variant(list, where + " address tag 1", (c, k) -> at.apply(c, x -> withField(x, 0, retag(field(x, 0), 1)))));
        out.add(new Variant(list, where + " payment credential tag 2",
                (c, k) -> at.apply(c, x -> withField(x, 0, withField(field(x, 0), 0, retag(field(field(x, 0), 0), 2))))));
        out.add(new Variant(list, where + " payment credential hash replaced by " + describe(J_INT),
                (c, k) -> at.apply(c, x -> withField(x, 0, withField(field(x, 0), 0, withField(field(field(x, 0), 0), 0, J_INT))))));
        out.add(new Variant(list, where + " payment credential hash replaced by " + describe(J_SHORT),
                (c, k) -> at.apply(c, x -> withField(x, 0, withField(field(x, 0), 0, withField(field(field(x, 0), 0), 0, J_SHORT))))));
        out.add(new Variant(list, where + " stake credential tag 2", (c, k) -> at.apply(c, x -> withField(x, 0, withField(field(x, 0), 1, retag(field(field(x, 0), 1), 2))))));
        PlutusData stake = field(field(t, 0), 1);
        if (stake instanceof ConstrData s && is(s, 0) && !s.fields().isEmpty()) {
            out.add(new Variant(list, where + " staking part tag 2", (c, k) -> at.apply(c, x -> withField(x, 0, withField(field(x, 0), 1,
                    withField(field(field(x, 0), 1), 0, retag(field(field(field(x, 0), 1), 0), 2)))))));
        }
        out.add(new Variant(list, where + " datum tag 3", (c, k) -> at.apply(c, x -> withField(x, 2, retag(field(x, 2), 3)))));
        if (field(t, 2) instanceof ConstrData d && !d.fields().isEmpty()) {
            for (PlutusData j : List.of(J_INT, J_TAG)) {
                if (is(d, 2) && j == J_INT) continue;   // an inline datum may be any data: J_INT is a well-formed datum
                out.add(new Variant(list, where + " datum field replaced by " + describe(j), (c, k) -> at.apply(c, x -> withField(x, 2, withField(field(x, 2), 0, j)))));
            }
            // An inline datum's own constructor retagged, its fields kept (ADR-0026 D10, REDECODE): a reader that checks the
            // fields by position and decodes the constructor later refuses it at the decode, with the decode's key.
            if (is(d, 2) && d.fields().get(0) instanceof ConstrData inner) {
                // The datum's own constructor is opaque data: any tag, kept whole (#234 r13 C194: never narrowed to an int).
                BigInteger tag = inner.constructorTag().add(BigInteger.ONE);
                out.add(new Variant(list, where + " datum field replaced by its fields under constructor " + tag,
                        (c, k) -> at.apply(c, x -> withField(x, 2, withField(field(x, 2), 0, retag(field(field(x, 2), 0), tag))))));
            }
        }
        out.add(new Variant(list, where + " reference script tag 2", (c, k) -> at.apply(c, x -> withField(x, 3, retag(field(x, 3), 2)))));
        value(out, list, where + " ", t.fields().get(1), (c, f) -> at.apply(c, x -> withField(x, 1, f.apply(field(x, 1)))));
    }

    /** A value (a TxOut's or the mint), reached through {@code at}: its entries by key, reordered and repeated. */
    private static void value(List<Variant> out, String list, String where, PlutusData v, TxOutEdit at) {
        if (!(v instanceof MapData m)) return;
        out.add(new Variant(list, where + "value: malformed entry first", (c, k) -> at.apply(c, x -> mapEdit(x, es -> {
            es.add(0, new Pair(J_TAG, J_INT));
            return es;
        }))));
        out.add(new Variant(list, where + "value: malformed entry last", (c, k) -> at.apply(c, x -> mapEdit(x, es -> {
            es.add(new Pair(J_TAG, J_INT));
            return es;
        }))));
        if (m.entries().size() > 1) {
            out.add(new Variant(list, where + "value: policies reversed", (c, k) -> at.apply(c, x -> mapEdit(x, es -> {
                Collections.reverse(es);
                return es;
            }))));
        }
        for (Pair p : m.entries()) {
            PlutusData key = p.key();
            String name = where + "value: policy " + shortKey(key);
            out.add(new Variant(list, name + " repeated", (c, k) -> at.apply(c, x -> mapEdit(x, es -> {
                int i = indexOf(es, k.apply(key));
                if (i >= 0) es.add(es.get(i));
                return es;
            }))));
            out.add(new Variant(list, name + " key replaced by " + describe(J_INT), (c, k) -> at.apply(c, x -> mapEdit(x, es -> {
                int i = indexOf(es, k.apply(key));
                if (i >= 0) es.set(i, new Pair(J_INT, es.get(i).value()));
                return es;
            }))));
            out.add(new Variant(list, name + " tokens replaced by " + describe(J_INT), (c, k) -> at.apply(c, x -> mapEdit(x, es -> {
                int i = indexOf(es, k.apply(key));
                if (i >= 0) es.set(i, new Pair(es.get(i).key(), J_INT));
                return es;
            }))));
            if (!(p.value() instanceof MapData tokens) || tokens.entries().isEmpty()) continue;
            // A malformed token entry before and after the policy's tokens (a reader stopping at its match must still read it).
            for (boolean first : new boolean[]{true, false}) {
                out.add(new Variant(list, name + " malformed token entry " + (first ? "first" : "last"), (c, k) -> at.apply(c, x -> mapEdit(x, es -> {
                    int i = indexOf(es, k.apply(key));
                    if (i >= 0) es.set(i, new Pair(es.get(i).key(), mapEdit(es.get(i).value(), ts -> {
                        if (first) ts.add(0, new Pair(J_INT, J_INT));
                        else ts.add(new Pair(J_INT, J_INT));
                        return ts;
                    })));
                    return es;
                }))));
            }
            // Every token entry of the policy (#234 final pass D44: not only the first): repeated, its quantity malformed,
            // negated and zero, its name malformed.
            for (int ti = 0; ti < tokens.entries().size(); ti++) {
                int t = ti;
                String tok = name + " token " + t;
                out.add(new Variant(list, tok + " repeated", (c, k) -> at.apply(c, x -> mapEdit(x, es -> {
                    int i = indexOf(es, k.apply(key));
                    if (i >= 0) es.set(i, new Pair(es.get(i).key(), mapEdit(es.get(i).value(), ts -> {
                        ts.add(t + 1, ts.get(t));
                        return ts;
                    })));
                    return es;
                }))));
                out.add(new Variant(list, tok + " quantity replaced by " + describe(J_SHORT), (c, k) -> at.apply(c, x -> mapEdit(x, es -> {
                    int i = indexOf(es, k.apply(key));
                    if (i >= 0) es.set(i, new Pair(es.get(i).key(), mapEdit(es.get(i).value(), ts -> {
                        ts.set(t, new Pair(ts.get(t).key(), J_SHORT));
                        return ts;
                    })));
                    return es;
                }))));
                // Out-of-range quantities (D12: equal on any data): negated, and zero (a ledger value holds neither).
                if (tokens.entries().get(t).value() instanceof IntData q && q.value().signum() != 0) {
                    for (var nq : List.of(q.value().negate(), java.math.BigInteger.ZERO)) {
                        out.add(new Variant(list, tok + " quantity " + (nq.signum() == 0 ? "zero" : "negated"), (c, k) -> at.apply(c, x -> mapEdit(x, es -> {
                            int i = indexOf(es, k.apply(key));
                            if (i >= 0) es.set(i, new Pair(es.get(i).key(), mapEdit(es.get(i).value(), ts -> {
                                ts.set(t, new Pair(ts.get(t).key(), new IntData(nq)));
                                return ts;
                            })));
                            return es;
                        }))));
                    }
                }
                out.add(new Variant(list, tok + " name replaced by " + describe(J_INT), (c, k) -> at.apply(c, x -> mapEdit(x, es -> {
                    int i = indexOf(es, k.apply(key));
                    if (i >= 0) es.set(i, new Pair(es.get(i).key(), mapEdit(es.get(i).value(), ts -> {
                        ts.set(t, new Pair(J_INT, ts.get(t).value()));
                        return ts;
                    })));
                    return es;
                }))));
            }
            if (tokens.entries().size() > 1) {
                out.add(new Variant(list, name + " tokens reversed", (c, k) -> at.apply(c, x -> mapEdit(x, es -> {
                    int i = indexOf(es, k.apply(key));
                    if (i >= 0) es.set(i, new Pair(es.get(i).key(), mapEdit(es.get(i).value(), ts -> {
                        Collections.reverse(ts);
                        return ts;
                    })));
                    return es;
                }))));
            }
        }
    }

    /** A map of the TxInfo other than a value: by position. */
    private static void map(List<Variant> out, String list, int field, MapData m) {
        TxOutEdit at = (c, f) -> editField(c, field, f);
        out.add(new Variant(list, "malformed entry first", (c, k) -> at.apply(c, x -> mapEdit(x, es -> {
            es.add(0, new Pair(J_TAG, J_INT));
            return es;
        }))));
        out.add(new Variant(list, "malformed entry last", (c, k) -> at.apply(c, x -> mapEdit(x, es -> {
            es.add(new Pair(J_TAG, J_INT));
            return es;
        }))));
        if (m.entries().size() > 1) {
            out.add(new Variant(list, "entries reversed", (c, k) -> at.apply(c, x -> mapEdit(x, es -> {
                Collections.reverse(es);
                return es;
            }))));
        }
        for (int i = 0; i < m.entries().size(); i++) {
            int ii = i;
            out.add(new Variant(list, "entry " + i + " repeated", (c, k) -> at.apply(c, x -> mapEdit(x, es -> {
                es.add(ii + 1, es.get(ii));
                return es;
            }))));
            out.add(new Variant(list, "key " + i + " replaced by " + describe(J_TAG), (c, k) -> at.apply(c, x -> mapEdit(x, es -> {
                es.set(ii, new Pair(J_TAG, es.get(ii).value()));
                return es;
            }))));
            if (m.entries().get(i).key() instanceof ConstrData) {
                out.add(new Variant(list, "key " + i + " tag 7", (c, k) -> at.apply(c, x -> mapEdit(x, es -> {
                    es.set(ii, new Pair(retag(es.get(ii).key(), 7), es.get(ii).value()));
                    return es;
                }))));
            }
            // A redeemer or a datum may be any data: only the withdrawals' amounts and the votes have a type to break.
            if (field == 6 || field == 12) {
                out.add(new Variant(list, "value " + i + " replaced by " + describe(field == 6 ? J_TAG : J_INT), (c, k) -> at.apply(c, x -> mapEdit(x, es -> {
                    es.set(ii, new Pair(es.get(ii).key(), field == 6 ? J_TAG : J_INT));
                    return es;
                }))));
            }
        }
    }

    /**
     * The lists inside each redeemer's value (#245 C87), which helpers read as transaction data (a quorum's approvals, the
     * output registry's claims): for every list within {@link #REDEEMER_DEPTH} levels of a value's constructor fields and
     * list items, a malformed element inserted at every position (before and after any match), each element replaced,
     * and each field of an element that is a constructor replaced. Reported as the list {@code redeemer values}.
     */
    private static void redeemerLists(List<Variant> out, MapData rs) {
        for (int i = 0; i < rs.entries().size(); i++) {
            var paths = new ArrayList<List<Integer>>();
            listsIn(rs.entries().get(i).value(), new ArrayList<>(), paths, 0);
            for (List<Integer> path : paths) {
                ListData l = (ListData) at(rs.entries().get(i).value(), path);
                int entry = i;
                String where = "redeemer " + i + " list " + path;
                for (int k = 0; k <= l.items().size(); k++) {
                    for (PlutusData j : List.of(J_INT, J_TAG)) {
                        int kk = k;
                        out.add(new Variant("redeemer values", where + ": malformed element " + describe(j) + " at " + k,
                                (c, key) -> editRedeemerList(c, entry, path, xs -> {
                                    xs.add(kk, j);
                                    return xs;
                                })));
                    }
                }
                for (int k = 0; k < l.items().size(); k++) {
                    int kk = k;
                    out.add(new Variant("redeemer values", where + ": element " + k + " replaced by " + describe(J_INT),
                            (c, key) -> editRedeemerList(c, entry, path, xs -> {
                                xs.set(kk, J_INT);
                                return xs;
                            })));
                    if (l.items().get(k) instanceof ConstrData e) {
                        for (int f = 0; f < e.fields().size(); f++) {
                            int ff = f;
                            PlutusData j = e.fields().get(f) instanceof ConstrData ? J_INT : J_TAG;
                            out.add(new Variant("redeemer values", where + ": element " + k + " field " + f + " replaced by " + describe(j),
                                    (c, key) -> editRedeemerList(c, entry, path, xs -> {
                                        xs.set(kk, withField(xs.get(kk), ff, j));
                                        return xs;
                                    })));
                        }
                    }
                }
            }
        }
    }

    /** The paths (constructor field or list item indices) of the lists in {@code d}, to {@link #REDEEMER_DEPTH} levels. */
    private static void listsIn(PlutusData d, List<Integer> path, List<List<Integer>> out, int depth) {
        if (depth > REDEEMER_DEPTH) return;
        List<PlutusData> kids = d instanceof ConstrData c ? c.fields() : d instanceof ListData l ? l.items() : List.of();
        if (d instanceof ListData) out.add(List.copyOf(path));
        for (int i = 0; i < kids.size(); i++) {
            path.add(i);
            listsIn(kids.get(i), path, out, depth + 1);
            path.remove(path.size() - 1);
        }
    }

    private static PlutusData at(PlutusData d, List<Integer> path) {
        for (int i : path) d = d instanceof ConstrData c ? c.fields().get(i) : ((ListData) d).items().get(i);
        return d;
    }

    private static PlutusData update(PlutusData d, List<Integer> path, int from, UnaryOperator<PlutusData> f) {
        if (from == path.size()) return f.apply(d);
        int i = path.get(from);
        if (d instanceof ConstrData c) return withField(c, i, update(c.fields().get(i), path, from + 1, f));
        var xs = new ArrayList<>(((ListData) d).items());
        xs.set(i, update(xs.get(i), path, from + 1, f));
        return new ListData(xs);
    }

    /** {@code c} with the list at {@code path} in redeemer {@code entry}'s value edited by {@code f}. */
    private static PlutusData editRedeemerList(PlutusData c, int entry, List<Integer> path,
                                               java.util.function.Function<List<PlutusData>, List<PlutusData>> f) {
        return editField(c, 9, m -> mapEdit(m, es -> {
            Pair p = es.get(entry);
            es.set(entry, new Pair(p.key(), update(p.value(), path, 0, x -> new ListData(f.apply(new ArrayList<>(((ListData) x).items()))))));
            return es;
        }));
    }

    // ---- data helpers ----------------------------------------------------------------------------------------------

    static ConstrData txInfo(PlutusData scriptContext) {
        return (ConstrData) ((ConstrData) scriptContext).fields().get(0);
    }

    static PlutusData editField(PlutusData scriptContext, int field, UnaryOperator<PlutusData> f) {
        ConstrData sc = (ConstrData) scriptContext;
        ConstrData info = txInfo(sc);
        var fs = new ArrayList<>(info.fields());
        fs.set(field, f.apply(fs.get(field)));
        var top = new ArrayList<>(sc.fields());
        top.set(0, new ConstrData(info.constructorTag(), fs));
        return new ConstrData(sc.constructorTag(), top);
    }

    static PlutusData editList(PlutusData scriptContext, int field, UnaryOperator<List<PlutusData>> f) {
        return editField(scriptContext, field, l -> new ListData(f.apply(new ArrayList<>(((ListData) l).items()))));
    }

    static PlutusData mapEdit(PlutusData m, UnaryOperator<List<Pair>> f) {
        if (!(m instanceof MapData map)) return m;
        return new MapData(f.apply(new ArrayList<>(map.entries())));
    }

    static PlutusData field(PlutusData d, int i) {
        return d instanceof ConstrData c && i < c.fields().size() ? c.fields().get(i) : J_INT;
    }

    static PlutusData withField(PlutusData d, int i, PlutusData x) {
        if (!(d instanceof ConstrData c) || i >= c.fields().size()) return d;
        var fs = new ArrayList<>(c.fields());
        fs.set(i, x);
        return new ConstrData(c.constructorTag(), fs);
    }

    static PlutusData retag(PlutusData d, int tag) {
        return retag(d, BigInteger.valueOf(tag));
    }

    static PlutusData retag(PlutusData d, BigInteger tag) {
        return d instanceof ConstrData c ? new ConstrData(tag, c.fields()) : d;
    }

    /**
     * Whether {@code c}'s constructor tag is {@code tag}, by the full tag (#234 r13 C194: a context's data may carry any tag,
     * and {@code tag()} refuses one outside an int with an ArithmeticException).
     */
    static boolean is(ConstrData c, int tag) {
        return c.constructorTag().equals(BigInteger.valueOf(tag));
    }

    static int indexOf(List<Pair> es, PlutusData key) {
        for (int i = 0; i < es.size(); i++) if (es.get(i).key().equals(key)) return i;
        return -1;
    }

    static String describe(PlutusData j) {
        return j == J_INT ? "an integer" : j == J_TAG ? "an unknown constructor" : j == J_SHORT ? "27 bytes" : "data";
    }

    static String shortKey(PlutusData key) {
        if (key instanceof BytesData b) {
            String hex = java.util.HexFormat.of().formatHex(b.value());
            return hex.isEmpty() ? "(lovelace)" : hex.length() > 8 ? hex.substring(0, 8) + "…" : hex;
        }
        return "?";
    }

    /** {@code key} for the other context: {@code from} renamed {@code to}, every other key as it is. */
    public static UnaryOperator<PlutusData> renaming(byte[] from, byte[] to) {
        return k -> k instanceof BytesData b && java.util.Arrays.equals(b.value(), from) ? new BytesData(to.clone()) : k;
    }
}
