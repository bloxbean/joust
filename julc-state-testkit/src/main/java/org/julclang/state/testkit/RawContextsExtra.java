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
                    add(out, "outputs", "outputs " + at + ": datum Constr " + d.constructorTag() + " with a field more", c -> list(c, 2, xs -> {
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
            String kind = "script info (purpose " + si.constructorTag() + ")";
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
                        // #253 r6 C214 (D12 class 4, ADR-0026 line ~577: each of the voter's votes): the vote itself, with a
                        // field more and under an unknown constructor; and (r15, V111) a later vote under the same action id,
                        // malformed alike (each build reads the first under an id).
                        if (inner.entries().get(j).value() instanceof ConstrData) {
                            add(out, "votes", "voter " + at + "'s vote " + jj + " with a field more",
                                    c -> mapValue(c, 12, at, v -> mapValueOf((MapData) v, jj, RawContextsExtra::extra)));
                            add(out, "votes", "voter " + at + "'s vote " + jj + " under an unknown constructor 3",
                                    c -> mapValue(c, 12, at, v -> mapValueOf((MapData) v, jj, x -> new ConstrData(3, ((ConstrData) x).fields()))));
                            add(out, "votes", "voter " + at + "'s action id " + jj + " repeated after it, its vote with a field more",
                                    c -> mapValue(c, 12, at, v -> repeatedAfter((MapData) v, jj, RawContextsExtra::extra)));
                            add(out, "votes", "voter " + at + "'s action id " + jj + " repeated after it, its vote under an unknown constructor 3",
                                    c -> mapValue(c, 12, at, v -> repeatedAfter((MapData) v, jj, x -> new ConstrData(3, ((ConstrData) x).fields()))));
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
        var maps = new ArrayList<Located>();
        locateMaps(ctx, new ArrayList<>(), maps);
        for (int n = 0; n < maps.size(); n++) {
            MapData m = maps.get(n).map();
            if (m.entries().isEmpty()) continue;
            var first = m.entries().get(0);
            List<Step> path = maps.get(n).path();
            String where = "map #" + n + " (" + m.entries().size() + " entries)";
            // #262 r1 (the coordinator's correction) and r2 C319: nothing of the listed context is carried into the edit. The
            // map is found by its path in the edited context, a step into a map's entry by that entry's key passed through
            // the context's renaming (a value's or the mint's policies are renamed and re-sorted in the other script's
            // context, so neither a depth-first index nor an entry's position survives the translation), and the repeated
            // entry is the one under the first key so renamed, read from the edited map.
            PlutusData firstKey = first.key();
            out.add(new RawContexts.Variant("maps", where + ": its first key repeated last, same value", (c, k) -> editAt(c, path, 0, k,
                    x -> appended(x, entry(x, deep(firstKey, k))))));
            if (first.value() instanceof IntData q && q.value().signum() != 0) {
                out.add(new RawContexts.Variant("maps", where + ": its first key repeated last, value 0", (c, k) -> editAt(c, path, 0, k,
                        x -> appended(x, new PlutusData.Pair(entry(x, deep(firstKey, k)).key(), new IntData(BigInteger.ZERO))))));
            }
        }
    }

    /** One step from a node to a child: a constructor's field or a list's item by index, or a map entry's key or value by its key. */
    record Step(char kind, int index, PlutusData key) {}   // kind: 'f' field, 'i' item, 'k' an entry's key, 'v' an entry's value

    /** A map of the context and its path from the root. */
    record Located(List<Step> path, MapData map) {}

    private static void locateMaps(PlutusData d, List<Step> path, List<Located> out) {
        // Stack-safe (#253 F56: every base, a 100,000-level datum among them): an explicit pre-order walk in the order the
        // recursion took (each entry's key, then its value; fields and items in order), so the maps keep their numbers.
        record Frame(PlutusData d, Frame parent, Step step) {}
        var work = new java.util.ArrayDeque<Frame>();
        work.push(new Frame(d, null, null));
        while (!work.isEmpty()) {
            Frame f = work.pop();
            switch (f.d()) {
                case MapData m -> {
                    var at = new ArrayList<Step>(path);
                    var steps = new ArrayList<Step>();
                    for (Frame x = f; x.step() != null; x = x.parent()) steps.add(x.step());
                    java.util.Collections.reverse(steps);
                    at.addAll(steps);
                    out.add(new Located(List.copyOf(at), m));
                    for (int i = m.entries().size() - 1; i >= 0; i--) {
                        var e = m.entries().get(i);
                        work.push(new Frame(e.value(), f, new Step('v', -1, e.key())));
                        work.push(new Frame(e.key(), f, new Step('k', -1, e.key())));
                    }
                }
                case ConstrData c -> {
                    for (int i = c.fields().size() - 1; i >= 0; i--) work.push(new Frame(c.fields().get(i), f, new Step('f', i, null)));
                }
                case ListData l -> {
                    for (int i = l.items().size() - 1; i >= 0; i--) work.push(new Frame(l.items().get(i), f, new Step('i', i, null)));
                }
                default -> { }
            }
        }
    }

    /**
     * {@code key} renamed by {@code k} at every byte string it holds: a map's key may be a structure naming the script (a
     * redeemer's purpose, a withdrawal's credential), as well as a policy.
     */
    private static PlutusData deep(PlutusData key, UnaryOperator<PlutusData> k) {
        // #253 r6 C221: stack-safe (an explicit post-order walk) and the full constructor tag.
        var work = new java.util.ArrayDeque<Object[]>();   // {node, visited}
        var done = new java.util.ArrayDeque<PlutusData>();
        work.push(new Object[]{key, false});
        while (!work.isEmpty()) {
            Object[] top = work.pop();
            PlutusData n = (PlutusData) top[0];
            if (!(Boolean) top[1]) {
                switch (n) {
                    case BytesData b -> done.push(k.apply(b));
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
                    default -> done.push(n);
                }
                continue;
            }
            switch (n) {
                case ConstrData c -> done.push(new ConstrData(c.constructorTag(), lastOf(done, c.fields().size())));
                case ListData l -> done.push(new ListData(lastOf(done, l.items().size())));
                case MapData m -> {
                    List<PlutusData> kv = lastOf(done, 2 * m.entries().size());
                    var es = new ArrayList<PlutusData.Pair>(m.entries().size());
                    for (int i = 0; i < m.entries().size(); i++) es.add(new PlutusData.Pair(kv.get(2 * i), kv.get(2 * i + 1)));
                    done.push(new MapData(es));
                }
                default -> throw new IllegalStateException("unreachable");
            }
        }
        return done.pop();
    }

    /** #253 r6 C221: whether {@code c}'s constructor is {@code t} (the full tag: never narrowed to an int). */
    private static boolean tagIs(ConstrData c, int t) {
        return c.constructorTag().equals(java.math.BigInteger.valueOf(t));
    }

    /** The last {@code n} results, in their order. */
    private static List<PlutusData> lastOf(java.util.ArrayDeque<PlutusData> done, int n) {
        var out = new ArrayList<PlutusData>(java.util.Collections.nCopies(n, (PlutusData) null));
        for (int i = n - 1; i >= 0; i--) out.set(i, done.pop());
        return out;
    }

    /** The entry of {@code m} under {@code key} (its first), or a failure: the edited context lacks the listed map's key. */
    private static PlutusData.Pair entry(MapData m, PlutusData key) {
        for (var e : m.entries()) if (RawTranslation.same(e.key(), key)) return e;
        throw new IllegalStateException("the edited map has no entry " + key);
    }

    /** {@code d} with the map at {@code path} (from step {@code at}) replaced by {@code edit}, keys renamed by {@code k}. */
    private static PlutusData editAt(PlutusData d, List<Step> path, int at, UnaryOperator<PlutusData> k, UnaryOperator<MapData> edit) {
        // #253 r6 C221: stack-safe: down the path recording each node and the place taken, then rebuilt from the map up.
        var nodes = new ArrayList<PlutusData>();
        var places = new ArrayList<Integer>();   // the field, item or entry index taken at each step
        PlutusData n = d;
        for (int i = at; i < path.size(); i++) {
            Step s = path.get(i);
            nodes.add(n);
            switch (n) {
                case ConstrData c when s.kind() == 'f' && s.index() < c.fields().size() -> {
                    places.add(s.index());
                    n = c.fields().get(s.index());
                }
                case ListData l when s.kind() == 'i' && s.index() < l.items().size() -> {
                    places.add(s.index());
                    n = l.items().get(s.index());
                }
                case MapData m when s.kind() == 'k' || s.kind() == 'v' -> {
                    PlutusData key = deep(s.key(), k);
                    int hit = -1;
                    for (int j = 0; j < m.entries().size() && hit < 0; j++) if (RawTranslation.same(m.entries().get(j).key(), key)) hit = j;
                    if (hit < 0) throw new IllegalStateException("the edited context has no map entry " + key + " on the listed path");
                    places.add(hit);
                    n = s.kind() == 'k' ? m.entries().get(hit).key() : m.entries().get(hit).value();
                }
                default -> throw new IllegalStateException("the edited context does not have the listed path at step " + i + " (" + s + ")");
            }
        }
        if (!(n instanceof MapData target)) throw new IllegalStateException("the edited context has no map at the listed path");
        PlutusData out = edit.apply(target);
        for (int i = nodes.size() - 1; i >= 0; i--) {
            Step s = path.get(at + i);
            int p = places.get(i);
            switch (nodes.get(i)) {
                case ConstrData c -> {
                    var fs = new ArrayList<>(c.fields());
                    fs.set(p, out);
                    out = new ConstrData(c.constructorTag(), fs);
                }
                case ListData l -> {
                    var xs = new ArrayList<>(l.items());
                    xs.set(p, out);
                    out = new ListData(xs);
                }
                case MapData m -> {
                    var es = new ArrayList<>(m.entries());
                    var e = es.get(p);
                    es.set(p, s.kind() == 'k' ? new PlutusData.Pair(out, e.value()) : new PlutusData.Pair(e.key(), out));
                    out = new MapData(es);
                }
                default -> throw new IllegalStateException("unreachable");
            }
        }
        return out;
    }

    private static MapData appended(MapData m, PlutusData.Pair p) {
        var es = new ArrayList<>(m.entries());
        es.add(p);
        return new MapData(es);
    }

    /** The token kinds by name (ADR-0016's table): an instance 32 bytes; an object, intent or key 29 bytes after its tag byte. */
    static final String[] KINDS = {"an instance's", "an object's", "an intent's", "a key's"};

    static int kindOf(byte[] name) {
        // #245 r8: by the one table of token kinds (TokenNames).
        if (TokenNames.instance(name)) return 0;
        if (TokenNames.object(name)) return 1;
        if (TokenNames.intent(name)) return 2;
        if (TokenNames.keyedPrefix(name)) return 3;
        return -1;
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
     * datums, redeemers); and the spent output's inline datum under each other constructor 0..5, in the spent input and the
     * script info's datum argument, with and without the resolved continuing output's equal datum (ruling B).
     *
     * <p>#262 C319: only positions are taken here (the spent input's index, the own token's index among the own policy's
     * tokens, the datum's tag); the edit resolves the token name and the datum in the context it edits ({@link Spent#of}),
     * so a translated context (another policy, a datum holding the other script's hash) is edited as itself, and an
     * output or datum elsewhere that happens to equal the spent datum is left alone (only the resolved continuing output's,
     * in the family that carries the retag, ruling B).
     */
    private static void ownTokenAndDatum(List<RawContexts.Variant> out, ConstrData sc, ConstrData info) {
        Spent at = Spent.of(sc);
        if (at == null) return;
        for (int j = 0; j < at.ownTokens().size(); j++) {
            int own = kindOf(at.ownTokens().get(j));
            final int index = j;
            for (int k = 0; k < KINDS.length; k++) {
                if (k == own) continue;
                byte[] to = nameOfKind(k);
                add(out, "own token", "the own token as " + KINDS[k] + " (" + to.length + " bytes)", c -> {
                    Spent here = Spent.of((ConstrData) c);
                    if (here == null || here.ownTokens().size() <= index) throw new IllegalStateException("the edited context has no own token " + index);
                    return swap(c, here.ownTokens().get(index), to);
                });
            }
        }
        if (at.datum() != null) {
            for (int t = 0; t <= 5; t++) {
                if (tagIs(at.datum(), t)) continue;
                // #253 r5 (the coordinator's ruling on Guild SPEND #1): the spent datum retagged (and the script info's
                // datum argument), and the resolved continuing output's datum where it equals the spent one (the own state
                // carried through), read from the context the edit is applied to (#265 C190). No longer every equal datum:
                // which other datums equal the spent one is the fixture's coincidence, not a position.
                final int input = at.input(), tag = t;
                add(out, "inputs", "inputs " + input + ": resolved datum inner constructor " + t, c -> spentAndContinuingRetagged(c, input, tag));
                // The same retag of the spent input's datum only, the continuing output untouched; the script info's datum
                // argument alike where it is Some of that datum. #253 r8 F70: the label says what the edit does on this
                // context: "and its datum argument" where it sets the argument too, "only" where it cannot (the argument
                // is not that datum: such a context is off-ledger by (c), its base's own reason).
                String twin = argumentIsDatum(sc, input, at.datum()) ? SPENT_AND_ARGUMENT : SPENT_ONLY;
                add(out, "inputs", "inputs " + input + ": resolved datum inner constructor " + t + " (" + twin + ")", c -> spentRetagged(c, input, tag));
            }
        }
    }

    /**
     * The spend in a script context: the spent input's index (#253 r6 C215: the spent input as both validators resolve it,
     * the last under the out-ref, {@link RawArm#spentAt}), its own policy's token names in order (the policy is the spent
     * output's script credential), and its inline datum (or null); null when the context is no spend of a script output
     * with an inline datum or tokens to edit.
     */
    record Spent(int input, List<byte[]> ownTokens, ConstrData datum) {
        static Spent of(ConstrData sc) {
            if (sc.fields().size() < 3 || !(sc.fields().get(2) instanceof ConstrData si) || !tagIs(si, 1) || si.fields().isEmpty()) return null;
            if (!(sc.fields().get(0) instanceof ConstrData info) || info.fields().isEmpty() || !(info.fields().get(0) instanceof ListData ins)) return null;
            PlutusData ref = si.fields().get(0);
            int spent = RawArm.spentAt(sc);
            if (spent < 0 || spent >= ins.items().size()) return null;
            if (!(ins.items().get(spent) instanceof ConstrData in) || in.fields().size() != 2 || !RawTranslation.same(in.fields().get(0), ref)) return null;
            if (!(in.fields().get(1) instanceof ConstrData o) || o.fields().size() != 4) return null;
            if (!(o.fields().get(0) instanceof ConstrData address) || address.fields().isEmpty()
                    || !(address.fields().get(0) instanceof ConstrData cred) || !tagIs(cred, 1) || cred.fields().isEmpty()
                    || !(cred.fields().get(0) instanceof BytesData hash)) return null;
            var names = new java.util.ArrayList<byte[]>();
            if (o.fields().get(1) instanceof MapData value) {
                for (var e : value.entries()) {
                    if (!(e.key() instanceof BytesData policy) || !java.util.Arrays.equals(policy.value(), hash.value())
                            || !(e.value() instanceof MapData tokens)) continue;
                    for (var t : tokens.entries()) if (t.key() instanceof BytesData name) names.add(name.value());
                }
            }
            ConstrData datum = o.fields().get(2) instanceof ConstrData od && tagIs(od, 2) && od.fields().size() == 1
                    && od.fields().get(0) instanceof ConstrData d ? d : null;
            return new Spent(spent, List.copyOf(names), datum);
        }
    }

    /**
     * {@code c} with input {@code at}'s inline datum under constructor {@code tag} (its fields kept), and the spending script
     * info's datum argument with it; {@code c} itself when that input or datum is not there.
     */
    /** #253 r8 F70: the twin's labels (RawInner.INNER matches both). */
    public static final String SPENT_AND_ARGUMENT = "the spent input and its datum argument", SPENT_ONLY = "the spent input only";

    /** #253 r8 F70: whether {@link #spentRetagged} sets {@code c}'s datum argument too: a spend whose argument is Some({@code d}). */
    static boolean argumentIsDatum(PlutusData c, int at, PlutusData d) {
        return c instanceof ConstrData sc && sc.fields().size() == 3 && sc.fields().get(2) instanceof ConstrData p && tagIs(p, 1) && p.fields().size() == 2
                && p.fields().get(1) instanceof ConstrData sd && tagIs(sd, 0) && sd.fields().size() == 1 && RawTranslation.same(sd.fields().get(0), d);
    }

    static PlutusData spentRetagged(PlutusData c, int at, int tag) {
        if (!(c instanceof ConstrData sc) || sc.fields().size() != 3 || !(sc.fields().get(0) instanceof ConstrData info)
                || info.fields().isEmpty() || !(info.fields().get(0) instanceof ListData ins) || at >= ins.items().size()
                || !(ins.items().get(at) instanceof ConstrData in) || in.fields().size() != 2 || !(in.fields().get(1) instanceof ConstrData o)
                || o.fields().size() != 4 || !(o.fields().get(2) instanceof ConstrData od) || !tagIs(od, 2) || od.fields().size() != 1
                || !(od.fields().get(0) instanceof ConstrData d)) return c;
        PlutusData r = new ConstrData(tag, d.fields());
        var ofs = new java.util.ArrayList<>(o.fields());
        ofs.set(2, new ConstrData(2, List.of(r)));
        var items = new java.util.ArrayList<>(ins.items());
        items.set(at, new ConstrData(in.constructorTag(), List.of(in.fields().get(0), new ConstrData(o.constructorTag(), ofs))));
        var infs = new java.util.ArrayList<>(info.fields());
        infs.set(0, new ListData(items));
        PlutusData purpose = sc.fields().get(2);
        if (purpose instanceof ConstrData p && tagIs(p, 1) && p.fields().size() == 2 && p.fields().get(1) instanceof ConstrData sd
                && tagIs(sd, 0) && sd.fields().size() == 1 && RawTranslation.same(sd.fields().get(0), d)) {
            purpose = new ConstrData(1, List.of(p.fields().get(0), new ConstrData(0, List.of(r))));
        }
        return new ConstrData(sc.constructorTag(), List.of(new ConstrData(info.constructorTag(), infs), sc.fields().get(1), purpose));
    }

    /**
     * {@link #spentRetagged}, and the resolved continuing output's inline datum retagged too where it equals the spent
     * input's: the output {@link RawArm#indexWith} resolves (the unique output holding the spent input's instance token,
     * its exact name, at the own script; ValidatorGenerator's indexWith), read from {@code c}.
     */
    static PlutusData spentAndContinuingRetagged(PlutusData c, int at, int tag) {
        PlutusData spent = spentRetagged(c, at, tag);
        if (spent == c) return c;
        var info = (ConstrData) ((ConstrData) c).fields().get(0);
        var o = (ConstrData) ((ConstrData) ((ListData) info.fields().get(0)).items().get(at)).fields().get(1);
        byte[] hash = RawArm.scriptHash(o);
        byte[] name = hash == null ? null : RawArm.instanceName(o, hash);
        if (name == null || info.fields().size() < 3 || !(info.fields().get(2) instanceof ListData outs)) return spent;
        int k = RawArm.indexWith(outs.items(), hash, name);
        if (k < 0 || !(outs.items().get(k) instanceof ConstrData co) || co.fields().size() != 4
                || !(co.fields().get(2) instanceof ConstrData cd) || !tagIs(cd, 2) || cd.fields().size() != 1
                || !RawTranslation.same(cd.fields().get(0), ((ConstrData) o.fields().get(2)).fields().get(0))) return spent;
        var d = (ConstrData) cd.fields().get(0);
        var cfs = new java.util.ArrayList<>(co.fields());
        cfs.set(2, new ConstrData(2, List.of(new ConstrData(tag, d.fields()))));
        var items = new java.util.ArrayList<>(outs.items());
        items.set(k, new ConstrData(co.constructorTag(), cfs));
        var sc = (ConstrData) spent;
        var sinfo = (ConstrData) sc.fields().get(0);
        var fs = new java.util.ArrayList<>(sinfo.fields());
        fs.set(2, new ListData(items));
        return new ConstrData(sc.constructorTag(), List.of(new ConstrData(sinfo.constructorTag(), fs), sc.fields().get(1), sc.fields().get(2)));
    }

    /** The retired family's edit (#253 r5): every datum equal to input {@code at}'s retagged, for the coverage report only. */
    public static PlutusData everyEqualRetagged(PlutusData c, int at, int tag) {
        if (!(c instanceof ConstrData sc) || !(sc.fields().get(0) instanceof ConstrData info) || !(info.fields().get(0) instanceof ListData ins)
                || at >= ins.items().size() || !(ins.items().get(at) instanceof ConstrData in) || !(in.fields().get(1) instanceof ConstrData o)
                || o.fields().size() != 4 || !(o.fields().get(2) instanceof ConstrData od) || !tagIs(od, 2) || !(od.fields().get(0) instanceof ConstrData d)) return c;
        return replace(c, d, new ConstrData(tag, d.fields()));
    }

    /** {@code d} with every byte string equal to {@code from} replaced by {@code to}. */
    static PlutusData swap(PlutusData d, byte[] from, byte[] to) {
        return rebuilt(d, n -> n instanceof BytesData x && java.util.Arrays.equals(x.value(), from) ? new BytesData(to) : null);
    }

    /** {@code d} with every node equal to {@code from} replaced by {@code to}. */
    static PlutusData replace(PlutusData d, PlutusData from, PlutusData to) {
        DataKey key = DataKey.of(from);
        return rebuilt(d, n -> sameShape(n, from) && DataKey.of(n).equals(key) ? to : null);
    }

    /** A cheap test before the exact one: the same kind, and for a constructor the same tag and arity. */
    private static boolean sameShape(PlutusData n, PlutusData from) {
        if (n.getClass() != from.getClass()) return false;
        return !(n instanceof ConstrData a) || a.constructorTag().equals(((ConstrData) from).constructorTag()) && a.fields().size() == ((ConstrData) from).fields().size();
    }

    /**
     * {@code d} rebuilt, each node {@code at} answers for (non-null) replaced by the answer and not descended (stack-safe: an
     * explicit post-order walk).
     */
    private static PlutusData rebuilt(PlutusData d, java.util.function.Function<PlutusData, PlutusData> at) {
        var work = new java.util.ArrayDeque<Object[]>();
        var done = new java.util.ArrayDeque<PlutusData>();
        work.push(new Object[]{d, false});
        while (!work.isEmpty()) {
            Object[] top = work.pop();
            PlutusData n = (PlutusData) top[0];
            if (!(Boolean) top[1]) {
                PlutusData r = at.apply(n);
                if (r != null) {
                    done.push(r);
                    continue;
                }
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
                    default -> done.push(n);
                }
                continue;
            }
            switch (n) {
                case ConstrData c -> done.push(new ConstrData(c.constructorTag(), popped(done, c.fields().size())));
                case ListData l -> done.push(new ListData(popped(done, l.items().size())));
                case MapData m -> {
                    List<PlutusData> kv = popped(done, 2 * m.entries().size());
                    var es = new ArrayList<PlutusData.Pair>(m.entries().size());
                    for (int i = 0; i < m.entries().size(); i++) es.add(new PlutusData.Pair(kv.get(2 * i), kv.get(2 * i + 1)));
                    done.push(new MapData(es));
                }
                default -> throw new IllegalStateException("unreachable");
            }
        }
        return done.pop();
    }

    private static List<PlutusData> popped(java.util.ArrayDeque<PlutusData> done, int n) {
        var out = new ArrayList<PlutusData>(java.util.Collections.nCopies(n, (PlutusData) null));
        for (int i = n - 1; i >= 0; i--) out.set(i, done.pop());
        return out;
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
                        x -> new ConstrData(0, List.of(OTHER_REF, new ConstrData(x.constructorTag(), x.fields().subList(0, 3)))));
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
                    return set(xs, 0, new ConstrData(x.constructorTag(), x.fields().subList(0, 3)));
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
        return new ConstrData(c.constructorTag(), fs);
    }

    static PlutusData with(PlutusData d, int i, PlutusData v) {
        var c = (ConstrData) d;
        var fs = new ArrayList<>(c.fields());
        fs.set(i, v);
        return new ConstrData(c.constructorTag(), fs);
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

    /** {@code m} with entry {@code at}'s value as {@code f} of it. */
    static PlutusData mapValueOf(MapData m, int at, UnaryOperator<PlutusData> f) {
        var es = new ArrayList<>(m.entries());
        var e = es.get(at);
        es.set(at, new PlutusData.Pair(e.key(), f.apply(e.value())));
        return new MapData(es);
    }

    /** {@code m} with entry {@code at} repeated right after it, the repeat's value {@code f} of it (a later entry, same key). */
    static PlutusData repeatedAfter(MapData m, int at, UnaryOperator<PlutusData> f) {
        var es = new ArrayList<>(m.entries());
        var e = es.get(at);
        es.add(at + 1, new PlutusData.Pair(e.key(), f.apply(e.value())));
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
        return d instanceof IntData i ? "the integer " + i.value() : d instanceof ConstrData c ? "Constr " + c.constructorTag() + " []" : "a value";
    }

    static byte[] filled(int n, int b) {
        byte[] x = new byte[n];
        java.util.Arrays.fill(x, (byte) b);
        return x;
    }
}
