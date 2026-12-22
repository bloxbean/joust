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
 *   <li>#244 r14 (the families of rule 8 over M3, m3c's RawContexts.extra): in front of the real inputs, a copy of each
 *   input's resolved output in a malformed shape (short of its reference script, at payment credential constructor 2,
 *   with datum constructor 3) or the input itself with a field more: a copy of a holder is found by a state walk and one
 *   of another's is passed over, so each input is copied; each input and reference input copied after it and before it
 *   (another out-ref) at payment credential constructor 2 or with datum constructor 3; each output copied after it
 *   likewise; the head output short of its reference script or with a field more.</li>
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
        malformedCopies(out, info);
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
        ownTokenAndDatum(out, sc, info);
        repeatedKeys(out, sc);
        return out;
    }

    /**
     * #244 Fable r5 V112: one key repeated in each map of the context (every MapData node, in depth-first order): the first
     * entry's key again at the end, once with its own value and once with an integer value zeroed (a reader that sums
     * every entry and one that reads each key's first match then differ). A ledger map never repeats a key; JuLC's
     * {@code get} reads the first match, so a validator must read as it does on any data (D12).
     */
    private static void repeatedKeys(List<RawContexts.Variant> out, PlutusData ctx) {
        var maps = new ArrayList<MapData>();
        collectMaps(ctx, maps);
        for (int n = 0; n < maps.size(); n++) {
            MapData m = maps.get(n);
            if (m.entries().isEmpty()) continue;
            var first = m.entries().get(0);
            int at = n;
            String where = "map #" + n + " (" + m.entries().size() + " entries)";
            add(out, "maps", where + ": its first key repeated last, same value", c -> editMap(c, at, new int[1],
                    x -> appended(x, new PlutusData.Pair(first.key(), first.value()))));
            if (first.value() instanceof IntData q && q.value().signum() != 0) {
                add(out, "maps", where + ": its first key repeated last, value 0", c -> editMap(c, at, new int[1],
                        x -> appended(x, new PlutusData.Pair(first.key(), new IntData(BigInteger.ZERO)))));
            }
        }
    }

    private static MapData appended(MapData m, PlutusData.Pair p) {
        var es = new ArrayList<>(m.entries());
        es.add(p);
        return new MapData(es);
    }

    private static void collectMaps(PlutusData d, List<MapData> out) {
        switch (d) {
            case MapData m -> {
                out.add(m);
                for (var e : m.entries()) {
                    collectMaps(e.key(), out);
                    collectMaps(e.value(), out);
                }
            }
            case ConstrData c -> c.fields().forEach(f -> collectMaps(f, out));
            case ListData l -> l.items().forEach(f -> collectMaps(f, out));
            default -> { }
        }
    }

    /** {@code d} with its {@code target}-th map (depth-first, as {@link #collectMaps} counts) replaced by {@code edit}. */
    private static PlutusData editMap(PlutusData d, int target, int[] seen, UnaryOperator<MapData> edit) {
        return switch (d) {
            case MapData m -> {
                if (seen[0]++ == target) yield edit.apply(m);
                var es = new ArrayList<PlutusData.Pair>();
                for (var e : m.entries()) {
                    PlutusData k = editMap(e.key(), target, seen, edit);
                    es.add(new PlutusData.Pair(k, editMap(e.value(), target, seen, edit)));
                }
                yield new MapData(es);
            }
            case ConstrData c -> {
                var fs = new ArrayList<PlutusData>();
                for (PlutusData f : c.fields()) fs.add(editMap(f, target, seen, edit));
                yield new ConstrData(c.tag(), fs);
            }
            case ListData l -> {
                var xs = new ArrayList<PlutusData>();
                for (PlutusData f : l.items()) xs.add(editMap(f, target, seen, edit));
                yield new ListData(xs);
            }
            default -> d;
        };
    }

    /** The token kinds by name (ADR-0016's table): an instance 32 bytes; an object, intent or key 29 bytes after its tag byte. */
    static final String[] KINDS = {"an instance's", "an object's", "an intent's", "a key's"};

    static int kindOf(byte[] name) {
        if (name.length == 32) return 0;
        if (name.length != 29) return -1;
        return switch (name[0]) {
            case 0x4F -> 1;
            case 0x49 -> 2;
            case 0x4B -> 3;
            default -> -1;
        };
    }

    static byte[] nameOfKind(int k) {
        if (k == 0) return filled(32, 0x77);
        byte[] n = filled(29, 0x77);
        n[0] = (byte) (k == 1 ? 0x4F : k == 2 ? 0x49 : 0x4B);
        return n;
    }

    /**
     * #244 r4 C42 (D10: every kind guard and tag check on every arm): on a spend, the own token (each token of the own policy
     * in the spent output) as a token of each other kind, every byte string equal to its name replaced (values, mints,
     * datums, redeemers); and the spent output's inline datum under each other constructor 0..5, wherever it occurs (the
     * input and the script info's datum).
     */
    private static void ownTokenAndDatum(List<RawContexts.Variant> out, ConstrData sc, ConstrData info) {
        if (!(sc.fields().get(2) instanceof ConstrData si) || si.tag() != 1 || si.fields().isEmpty()) return;
        if (info.fields().isEmpty() || !(info.fields().get(0) instanceof ListData ins)) return;
        PlutusData ref = si.fields().get(0);
        for (int i = 0; i < ins.items().size(); i++) {
            if (!(ins.items().get(i) instanceof ConstrData in) || in.fields().size() != 2 || !in.fields().get(0).equals(ref)) continue;
            if (!(in.fields().get(1) instanceof ConstrData o) || o.fields().size() != 4) return;
            if (!(o.fields().get(0) instanceof ConstrData address) || address.fields().isEmpty()
                    || !(address.fields().get(0) instanceof ConstrData cred) || cred.tag() != 1 || cred.fields().isEmpty()
                    || !(cred.fields().get(0) instanceof BytesData hash)) return;
            if (o.fields().get(1) instanceof MapData value) {
                for (var e : value.entries()) {
                    if (!(e.key() instanceof BytesData policy) || !java.util.Arrays.equals(policy.value(), hash.value())
                            || !(e.value() instanceof MapData tokens)) continue;
                    for (var t : tokens.entries()) {
                        if (!(t.key() instanceof BytesData name)) continue;
                        int own = kindOf(name.value());
                        for (int k = 0; k < KINDS.length; k++) {
                            if (k == own) continue;
                            byte[] to = nameOfKind(k);
                            add(out, "own token", "the own token as " + KINDS[k] + " (" + to.length + " bytes)", c -> swap(c, name.value(), to));
                        }
                    }
                }
            }
            if (o.fields().get(2) instanceof ConstrData od && od.tag() == 2 && od.fields().size() == 1 && od.fields().get(0) instanceof ConstrData d) {
                for (int t = 0; t <= 5; t++) {
                    if (t == d.tag()) continue;
                    PlutusData retagged = new ConstrData(t, d.fields());
                    add(out, "inputs", "inputs " + i + ": resolved datum inner constructor " + t, c -> replace(c, d, retagged));
                }
            }
            return;
        }
    }

    /** {@code d} with every byte string equal to {@code from} replaced by {@code to}. */
    static PlutusData swap(PlutusData d, byte[] from, byte[] to) {
        return switch (d) {
            case BytesData x -> java.util.Arrays.equals(x.value(), from) ? new BytesData(to) : x;
            case ConstrData c -> new ConstrData(c.tag(), c.fields().stream().map(f -> swap(f, from, to)).toList());
            case ListData l -> new ListData(l.items().stream().map(f -> swap(f, from, to)).toList());
            case MapData m -> new MapData(m.entries().stream().map(e -> new PlutusData.Pair(swap(e.key(), from, to), swap(e.value(), from, to))).toList());
            default -> d;
        };
    }

    /** {@code d} with every node equal to {@code from} replaced by {@code to}. */
    static PlutusData replace(PlutusData d, PlutusData from, PlutusData to) {
        if (d.equals(from)) return to;
        return switch (d) {
            case ConstrData c -> new ConstrData(c.tag(), c.fields().stream().map(f -> replace(f, from, to)).toList());
            case ListData l -> new ListData(l.items().stream().map(f -> replace(f, from, to)).toList());
            case MapData m -> new MapData(m.entries().stream().map(e -> new PlutusData.Pair(replace(e.key(), from, to), replace(e.value(), from, to))).toList());
            default -> d;
        };
    }

    /**
     * #244 r14: the shapes of rule 8 over M3 (m3c's RawContexts.extra, Codex #245 r3 C104) the gate lacked. Each copy is
     * built from this context's own entries, and the gate evaluates one edited context on both validators, so the copy
     * names the script both read (m3c's fronts were the JuLC context's, prepended untranslated to the Aiken one: a copy
     * at another script, which the Aiken walk rightly passed over; #244 r14).
     */
    private static void malformedCopies(List<RawContexts.Variant> out, ConstrData info) {
        // #265 C190: every copy is built from the context the edit is applied to (the list it edits, at apply time), never
        // from the context the variants were listed on: applied to a translated context, it carries that context's data.
        int n = info.fields().size();
        // In front of the real inputs, a copy of each input's resolved output (which input comes first depends on the
        // out-refs: a copy of a holder is found by a walk, a copy of a wallet's is passed over, and only that walk meets
        // what follows the match).
        if (n > 0 && info.fields().get(0) instanceof ListData ins) {
            for (int i = 0; i < ins.items().size(); i++) {
                if (!(ins.items().get(i) instanceof ConstrData in) || in.fields().size() != 2 || !(in.fields().get(1) instanceof ConstrData r)
                        || r.fields().size() != 4) continue;
                int at = i;
                String of = i == 0 ? "" : " (inputs " + i + "'s)";
                var fronts = new java.util.LinkedHashMap<String, java.util.function.UnaryOperator<ConstrData>>();
                fronts.put("a resolved output short of its reference script" + of,
                        x -> new ConstrData(0, List.of(OTHER_REF, new ConstrData(x.tag(), x.fields().subList(0, 3)))));
                fronts.put("a resolved output with payment credential tag 2" + of, x -> new ConstrData(0, List.of(OTHER_REF, credentialTag2(x))));
                fronts.put("a resolved output with datum Constr 3 [32 bytes]" + of, x -> new ConstrData(0, List.of(OTHER_REF, datumTag3(x))));
                fronts.put("a field more (its resolved output kept)" + of, x -> new ConstrData(0, List.of(OTHER_REF, x, J_INT)));
                fronts.forEach((what, make) -> add(out, "inputs", "a first input with " + what,
                        c -> list(c, 0, xs -> prepend(xs, make.apply(resolvedAt(xs, at))))));
            }
        }
        for (int field : new int[]{0, 1}) {
            if (n <= field || !(info.fields().get(field) instanceof ListData l)) continue;
            String list = field == 0 ? "inputs" : "reference inputs";
            for (int i = 0; i < l.items().size(); i++) {
                if (!(l.items().get(i) instanceof ConstrData in) || in.fields().size() != 2 || !(in.fields().get(1) instanceof ConstrData o)
                        || o.fields().size() != 4) continue;
                int at = i;
                PlutusData ref = new ConstrData(0, List.of(new BytesData(filled(32, 0xEE)), new IntData(BigInteger.valueOf(900 + at))));
                java.util.function.Function<List<PlutusData>, PlutusData> tag2 = xs -> new ConstrData(0, List.of(ref, credentialTag2(resolvedAt(xs, at))));
                java.util.function.Function<List<PlutusData>, PlutusData> datum3 = xs -> new ConstrData(0, List.of(ref, datumTag3(resolvedAt(xs, at))));
                add(out, list, list + " " + at + " copied after it (another out-ref) with payment credential tag 2",
                        c -> list(c, field, xs -> insert(xs, at + 1, tag2.apply(xs))));
                add(out, list, list + " " + at + " copied after it (another out-ref) with datum Constr 3 [32 bytes]",
                        c -> list(c, field, xs -> insert(xs, at + 1, datum3.apply(xs))));
                add(out, list, list + " " + at + " copied before it (another out-ref) with payment credential tag 2",
                        c -> list(c, field, xs -> insert(xs, at, tag2.apply(xs))));
                add(out, list, list + " " + at + " copied before it (another out-ref) with datum Constr 3 [32 bytes]",
                        c -> list(c, field, xs -> insert(xs, at, datum3.apply(xs))));
            }
        }
        if (n > 2 && info.fields().get(2) instanceof ListData outs) {
            for (int i = 0; i < outs.items().size(); i++) {
                if (!(outs.items().get(i) instanceof ConstrData o) || o.fields().size() != 4) continue;
                int at = i;
                add(out, "outputs", "outputs " + at + " copied after it with payment credential tag 2",
                        c -> list(c, 2, xs -> insert(xs, at + 1, credentialTag2((ConstrData) xs.get(at)))));
                add(out, "outputs", "outputs " + at + " copied after it with datum Constr 3 [32 bytes]",
                        c -> list(c, 2, xs -> insert(xs, at + 1, datumTag3((ConstrData) xs.get(at)))));
            }
            if (!outs.items().isEmpty() && outs.items().get(0) instanceof ConstrData h && h.fields().size() == 4) {
                add(out, "outputs", "outputs 0 short of its reference script", c -> list(c, 2, xs -> {
                    var x = (ConstrData) xs.get(0);
                    return set(xs, 0, new ConstrData(x.tag(), x.fields().subList(0, 3)));
                }));
                add(out, "outputs", "outputs 0 with a field more", c -> list(c, 2, xs -> set(xs, 0, extra(xs.get(0)))));
            }
        }
    }

    /** The resolved output of the TxInInfo at {@code at} of {@code xs} (the list being edited). */
    private static ConstrData resolvedAt(List<PlutusData> xs, int at) {
        return (ConstrData) ((ConstrData) xs.get(at)).fields().get(1);
    }

    /** A TxOut whose address's payment credential is under constructor 2 (its hash kept). */
    static PlutusData credentialTag2(ConstrData o) {
        var address = (ConstrData) o.fields().get(0);
        var credential = (ConstrData) address.fields().get(0);
        return with(o, 0, with(address, 0, new ConstrData(2, credential.fields())));
    }

    /** A TxOut whose datum is {@code Constr 3 [32 bytes]}. */
    static PlutusData datumTag3(ConstrData o) {
        return with(o, 2, new ConstrData(3, List.of(new BytesData(new byte[32]))));
    }

    private static List<PlutusData> insert(List<PlutusData> xs, int at, PlutusData x) {
        xs.add(at, x);
        return xs;
    }

    private static List<PlutusData> set(List<PlutusData> xs, int at, PlutusData x) {
        xs.set(at, x);
        return xs;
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
