package org.julclang.state.testkit;

import org.julclang.core.PlutusData;
import org.julclang.core.PlutusData.BytesData;
import org.julclang.core.PlutusData.ConstrData;
import org.julclang.core.PlutusData.ListData;
import org.julclang.core.PlutusData.MapData;
import org.julclang.core.PlutusData.Pair;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/**
 * Typed edits of a Plutus V3 script context, as {@link StateHarness} encodes it, for running one transaction against two
 * builds of the same contract. ADR-0026 D10 uses them to compare the Aiken and the JuLC validator.
 * <ul>
 *   <li>{@link #retarget}: the context of the same transaction for a script with another hash. Only the positions the
 *       ledger fills with a script hash are rewritten: value policy ids (outputs, resolved inputs, mint), script
 *       credentials (payment and staking parts of addresses, withdrawals), reference-script hashes, and the purposes
 *       (the redeemer map's keys, the script info). Redeemers, datums and every other byte string stay as they are, even
 *       when they hold the same bytes. Two cases are refused rather than guessed (IllegalArgumentException): a map that
 *       already has {@code to} beside {@code from} (a value, the mint, the withdrawals, the redeemers: the ledger would
 *       hold one entry), and {@code from} in a certificate, a vote or a proposal, in their purposes or in the script
 *       info. Certifying, voting and proposing purposes are not retargeted yet: M1's contracts have none (ADR-0026 M3
 *       brings them). As #253 settled for M3c (V601, V602): a credential position is decided by position, not by
 *       constructor (a key credential holding {@code from} becomes {@code to} too); a value out of ledger order (policies
 *       or names not strictly ascending) is not re-sorted: one naming {@code from} as a policy is refused, and one that
 *       does not is kept as it is.</li>
 *   <li>{@link #ledgerOrdered}: every value in ledger order, policies ascending (lovelace's empty policy first) and each
 *       policy's token names ascending, as the ledger holds a value.</li>
 * </ul>
 */
public final class ScriptContexts {
    private ScriptContexts() {}

    /** {@code scriptContext} for the script whose hash is {@code to} instead of {@code from} (typed positions only). */
    public static PlutusData retarget(PlutusData scriptContext, byte[] from, byte[] to) {
        ConstrData sc = constr(scriptContext, 0, 3, "ScriptContext");
        if (Arrays.equals(from, to)) return scriptContext;   // the identity (#234 review C24): nothing is renamed, nothing is left over
        try {
            return new ConstrData(0, List.of(txInfo(sc.fields().get(0), from, to), sc.fields().get(1), scriptInfo(sc.fields().get(2), from, to)));
        } catch (ClassCastException | IndexOutOfBoundsException malformed) {
            // #253 C132: a shape no position expects is refused as untranslatable, never passed on half-renamed.
            throw new IllegalArgumentException("not retargeted: a malformed position (" + malformed.getMessage() + ")", malformed);
        }
    }

    /**
     * {@link #retarget}, and the positions in redeemers that JOUST's runtime fills with the script's hash (ADR-0026 M2): a
     * call redeemer's wire values (a top-level field shaped as a Value, such as {@code assetsIn}: the own policy renamed
     * and the value put in ledger order, as the runtime would build it for the other script; as in {@link #retarget}, a
     * wire value out of ledger order is never re-sorted: naming the script as a policy it is refused, else it stays), and a withdrawal redeemer
     * shaped as {@code Approvals} (each approval's policy). The script's own redeemer and the redeemer map are both
     * rewritten. A bytes argument or a datum that merely holds the same bytes is left alone (as in {@link #retarget}).
     */
    public static PlutusData retargetWithRuntime(PlutusData scriptContext, byte[] from, byte[] to) {
        ConstrData sc = constr(retarget(scriptContext, from, to), 0, 3, "ScriptContext");
        if (Arrays.equals(from, to)) return sc;
        ConstrData info = constr(sc.fields().get(0), 0, -1, "TxInfo");
        var f = new ArrayList<>(info.fields());
        var entries = new ArrayList<Pair>();
        for (Pair p : ((MapData) f.get(9)).entries()) entries.add(new Pair(p.key(), runtimeRedeemer(p.value(), from, to)));
        f.set(9, new MapData(entries));
        return new ConstrData(0, List.of(new ConstrData(0, f), runtimeRedeemer(sc.fields().get(1), from, to), sc.fields().get(2)));
    }

    /** A redeemer with its Approvals (the whole redeemer) or its top-level wire values retargeted. */
    static PlutusData runtimeRedeemer(PlutusData r, byte[] from, byte[] to) {
        if (!(r instanceof ConstrData c)) return r;
        if (isApprovals(c)) {
            var approvals = new ArrayList<PlutusData>();
            for (PlutusData a : ((ListData) c.fields().get(0)).items()) {
                ConstrData x = (ConstrData) a;
                approvals.add(new ConstrData(0, List.of(hash(x.fields().get(0), from, to), x.fields().get(1), x.fields().get(2))));
            }
            return new ConstrData(0, List.of(new ListData(approvals)));
        }
        var fields = new ArrayList<PlutusData>();
        boolean changed = false;
        for (PlutusData x : c.fields()) {
            PlutusData y = isWireValue(x) && mentions(x, from) ? value(x, from, to) : x;
            changed |= y != x;
            fields.add(y);
        }
        return changed ? new ConstrData(c.tag(), fields) : r;
    }

    /** A map of policy to a map of name to quantity. */
    static boolean isWireValue(PlutusData d) {
        return d instanceof MapData m && m.entries().stream().allMatch(e -> e.key() instanceof BytesData
                && e.value() instanceof MapData inner && inner.entries().stream()
                .allMatch(n -> n.key() instanceof BytesData && n.value() instanceof PlutusData.IntData));
    }

    /** Approvals([Approval(policy, target, action)]). */
    static boolean isApprovals(ConstrData c) {
        return c.tag() == 0 && c.fields().size() == 1 && c.fields().get(0) instanceof ListData l && !l.items().isEmpty()
                && l.items().stream().allMatch(a -> a instanceof ConstrData x && x.tag() == 0 && x.fields().size() == 3
                && x.fields().get(0) instanceof BytesData && x.fields().get(1) instanceof BytesData
                && x.fields().get(2) instanceof PlutusData.IntData);
    }

    /**
     * {@code scriptContext} with every value (outputs, resolved inputs, reference inputs, mint) in ledger order. Only the order
     * is normalised: a value of another shape (a policy or a name that is no byte string, tokens that are no map, a quantity
     * that is no integer) is refused ("not retargeted: ..."), never repaired (#234 r11 C183, C184).
     */
    public static PlutusData ledgerOrdered(PlutusData scriptContext) {
        ConstrData sc = constr(scriptContext, 0, 3, "ScriptContext");
        ConstrData info = constr(sc.fields().get(0), 0, -1, "TxInfo");
        var f = new ArrayList<>(info.fields());
        f.set(0, map(f.get(0), ScriptContexts::orderedInput));
        f.set(1, map(f.get(1), ScriptContexts::orderedInput));
        f.set(2, map(f.get(2), ScriptContexts::orderedOutput));
        f.set(4, orderedValue(f.get(4)));
        return new ConstrData(0, List.of(new ConstrData(0, f), sc.fields().get(1), sc.fields().get(2)));
    }

    // ------------------------------------------------------------------ retarget

    private static PlutusData txInfo(PlutusData d, byte[] from, byte[] to) {
        ConstrData info = constr(d, 0, -1, "TxInfo");
        var f = new ArrayList<>(info.fields());
        f.set(0, map(f.get(0), x -> input(x, from, to)));     // inputs
        f.set(1, map(f.get(1), x -> input(x, from, to)));     // reference inputs
        f.set(2, map(f.get(2), x -> output(x, from, to)));    // outputs
        f.set(4, value(f.get(4), from, to));                  // mint
        f.set(6, keys(f.get(6), k -> credential(k, from, to), from, to, "the withdrawals"));   // withdrawals
        f.set(9, keys(f.get(9), k -> purpose(k, from, to), from, to, "the redeemers"));      // redeemers
        // Not retargeted (M3): certificates (5), votes (12) and proposal procedures (13) must not name the script. (V3
        // TxInfo: 10 is the datum map and 11 the transaction id, user data that may hold the same bytes.)
        for (int i : new int[]{5, 12, 13}) {
            if (i < f.size() && mentions(f.get(i), from)) {
                throw new IllegalArgumentException("not retargeted: TxInfo field " + i + " (certificates, votes or proposals) names the script");
            }
        }
        return new ConstrData(0, f);
    }

    private static PlutusData input(PlutusData d, byte[] from, byte[] to) {
        ConstrData in = constr(d, 0, 2, "TxInInfo");
        return new ConstrData(0, List.of(in.fields().get(0), output(in.fields().get(1), from, to)));
    }

    private static PlutusData output(PlutusData d, byte[] from, byte[] to) {
        ConstrData out = constr(d, 0, 4, "TxOut");
        return new ConstrData(0, List.of(address(out.fields().get(0), from, to), value(out.fields().get(1), from, to), out.fields().get(2),
                maybe(out.fields().get(3), from, "a reference script", h -> hash(bytes(h, "a reference script hash"), from, to))));
    }

    private static PlutusData address(PlutusData d, byte[] from, byte[] to) {
        ConstrData a = constr(d, 0, 2, "Address");
        return new ConstrData(0, List.of(credential(a.fields().get(0), from, to),
                maybe(a.fields().get(1), from, "an address's staking part", s -> staking(s, from, to))));
    }

    /**
     * A staking credential: a StakingHash (0) of a credential is renamed there ({@link #credential}), every other field kept;
     * a pointer (1) is not renamed (#253 C132: naming the script there, it is refused). #234 r11 C183: another constructor, a
     * StakingHash without its credential, or a pointer without its three integers is refused as malformed.
     */
    private static PlutusData staking(PlutusData d, byte[] from, byte[] to) {
        ConstrData s = shape(d, "a staking credential", 1, 0, 1);
        if (s.tag() == 1) {
            if (s.fields().size() < 3) throw malformed("a staking pointer without its slot, transaction and certificate indexes: " + d);
            for (int i = 0; i < 3; i++) if (!(s.fields().get(i) instanceof PlutusData.IntData)) throw malformed("a staking pointer's index is no integer: " + d);
            return residual(s, from, "a staking credential");
        }
        return residual(at(s, 0, c -> credential(c, from, to)), from, "a staking credential");
    }

    /**
     * A credential holding {@code from} becomes one holding {@code to}, under the same constructor (#253 V601: decided by
     * position: a key credential, 0, holding the script's hash is a vector's "own hash under the wrong constructor", and
     * stays that for the other script). #253 C132: only field 0 is rewritten, every other field kept (never rebuilt from
     * field 0); another constructor, or the hash anywhere else in it, is refused. #234 r11 C183: a credential that is no
     * constructor 0 or 1, or whose field 0 is missing or no byte string, is refused as malformed.
     */
    private static PlutusData credential(PlutusData d, byte[] from, byte[] to) {
        ConstrData c = shape(d, "a credential", 1, 0, 1);
        bytes(c.fields().get(0), "a credential's hash");
        return residual(at(c, 0, h -> hash(h, from, to)), from, "a credential");
    }

    /**
     * A script purpose (the redeemer map's keys): minting (0) a policy, rewarding (2) a credential. #253 C132: each rewritten
     * at its field, every other field kept; the hash left anywhere else refuses.
     */
    private static PlutusData purpose(PlutusData d, byte[] from, byte[] to) {
        // #234 r11 C183: a purpose that is no constructor 0-5, or lacks the field its kind names, is refused as malformed.
        ConstrData p = shape(d, "a purpose", 1, 0, 1, 2, 3, 4, 5);
        PlutusData r = switch (p.tag()) {
            case 0 -> at(p, 0, h -> hash(bytes(h, "a minting purpose's policy"), from, to));
            case 2 -> at(p, 0, c -> credential(c, from, to));
            case 1 -> outRef(p);   // spending names an input
            default -> unsupported(p, from, "a certifying, voting or proposing purpose");
        };
        return residual(r, from, "a purpose");
    }

    /**
     * The script info: as a purpose ({@link #purpose}), but spending (1) also carries the datum, which stays opaque. #234 r11
     * C182: the rest of a spending script info (its input and any trailing field) is checked for the script's hash.
     */
    private static PlutusData scriptInfo(PlutusData d, byte[] from, byte[] to) {
        if (!(d instanceof ConstrData p) || p.tag() != 1) return purpose(d, from, to);
        if (p.fields().size() < 2) throw malformed("a spending script info without its input and datum: " + d);
        outRef(p);
        shape(p.fields().get(1), "a spending script info's optional datum", 0, 0, 1);
        for (int i = 0; i < p.fields().size(); i++) {
            if (i != 1 && mentions(p.fields().get(i), from)) {
                throw new IllegalArgumentException("not retargeted: a spending script info naming the script at a position not retargeted (field " + i + ")");
            }
        }
        return p;
    }

    /** {@code p} after checking that its field 0 is a TxOutRef: a constructor 0 with a byte-string id and an integer index. */
    private static ConstrData outRef(ConstrData p) {
        ConstrData ref = shape(p.fields().get(0), "an input reference", 2, 0);
        bytes(ref.fields().get(0), "an input reference's transaction id");
        if (!(ref.fields().get(1) instanceof PlutusData.IntData)) throw malformed("an input reference's index is no integer: " + ref);
        return p;
    }

    /**
     * {@code d} as a constructor with one of {@code tags} and at least {@code minFields} fields (#234 r11 C183: the shape a
     * position needs, checked explicitly), else refused as malformed.
     */
    private static ConstrData shape(PlutusData d, String what, int minFields, int... tags) {
        if (!(d instanceof ConstrData c) || Arrays.stream(tags).noneMatch(t -> t == c.tag()) || c.fields().size() < minFields) {
            throw malformed(what + " of another shape: " + d);
        }
        return c;
    }

    /** {@code d} when it is a byte string, else refused as malformed. */
    private static BytesData bytes(PlutusData d, String what) {
        if (!(d instanceof BytesData b)) throw malformed(what + " is no byte string: " + d);
        return b;
    }

    private static IllegalArgumentException malformed(String what) {
        return new IllegalArgumentException("not retargeted: malformed: " + what);
    }

    /** {@code renamed}, unless it still names {@code from} somewhere (#253 V605, C132: a position not renamed is refused). */
    private static PlutusData residual(PlutusData renamed, byte[] from, String what) {
        if (mentions(renamed, from)) throw new IllegalArgumentException("not retargeted: " + what + " naming the script at a position not retargeted");
        return renamed;
    }

    /**
     * {@code d} with its field {@code i} replaced by {@code f} of it, every other field kept (#253 C132: never rebuilt from
     * field 0); {@code d} itself when it is no constructor or has no field {@code i} (a residual check then decides).
     */
    private static PlutusData at(PlutusData d, int i, java.util.function.UnaryOperator<PlutusData> f) {
        if (!(d instanceof ConstrData c) || c.fields().size() <= i) return d;
        var fs = new ArrayList<>(c.fields());
        fs.set(i, f.apply(fs.get(i)));
        return new ConstrData(c.tag(), fs);
    }

    private static PlutusData unsupported(ConstrData p, byte[] from, String what) {
        if (mentions(p, from)) throw new IllegalArgumentException("not retargeted: " + what + " naming the script (tag " + p.tag() + ")");
        return p;
    }

    /** Whether {@code d} holds the bytes {@code h} anywhere. */
    static boolean mentions(PlutusData d, byte[] h) {
        return switch (d) {
            case BytesData b -> Arrays.equals(b.value(), h);
            case ConstrData c -> c.fields().stream().anyMatch(x -> mentions(x, h));
            case ListData l -> l.items().stream().anyMatch(x -> mentions(x, h));
            case MapData m -> m.entries().stream().anyMatch(e -> mentions(e.key(), h) || mentions(e.value(), h));
            default -> false;
        };
    }

    /**
     * A value with policy {@code from} renamed {@code to} and then in ledger order. #253 V602: a value out of ledger order is
     * never re-sorted (that would repair a malformation for one script only): naming {@code from} as a policy, it is refused
     * (its order depends on the hash's bytes); else it stays as it is.
     */
    private static PlutusData value(PlutusData d, byte[] from, byte[] to) {
        // #234 r11 C183: a value of another shape is malformed, refused; only a well-formed value can be out of order.
        MapData m = valueShape(d);
        if (!inLedgerOrder(m)) {
            for (Pair p : m.entries()) {
                if (p.key() instanceof BytesData b && Arrays.equals(b.value(), from)) {
                    throw new IllegalArgumentException("not retargeted: a value out of ledger order naming the script as a policy (whether"
                            + " it is in order depends on the hash's bytes; #253 V602)");
                }
            }
            return m;
        }
        collision(m, from, to, "a value");
        var entries = new ArrayList<Pair>();
        for (Pair p : m.entries()) entries.add(new Pair(hash(p.key(), from, to), p.value()));
        return orderedValue(new MapData(entries));
    }

    private static PlutusData hash(PlutusData d, byte[] from, byte[] to) {
        return d instanceof BytesData b && Arrays.equals(b.value(), from) ? new BytesData(to.clone()) : d;
    }

    // ------------------------------------------------------------------ ledger order

    private static PlutusData orderedInput(PlutusData d) {
        ConstrData in = constr(d, 0, 2, "TxInInfo");
        return new ConstrData(0, List.of(in.fields().get(0), orderedOutput(in.fields().get(1))));
    }

    private static PlutusData orderedOutput(PlutusData d) {
        ConstrData out = constr(d, 0, 4, "TxOut");
        var f = new ArrayList<>(out.fields());
        f.set(1, orderedValue(f.get(1)));
        return new ConstrData(0, f);
    }

    /** Whether {@code m} is a value in ledger order: byte-string policies and names, each strictly ascending. */
    public static boolean inLedgerOrder(MapData m) {
        PlutusData prev = null;
        for (Pair p : m.entries()) {
            if (!(p.key() instanceof BytesData) || !(p.value() instanceof MapData tokens)) return false;
            if (prev != null && compare(prev, p.key()) >= 0) return false;
            prev = p.key();
            PlutusData prevName = null;
            for (Pair t : tokens.entries()) {
                if (!(t.key() instanceof BytesData)) return false;
                if (prevName != null && compare(prevName, t.key()) >= 0) return false;
                prevName = t.key();
            }
        }
        return true;
    }

    /**
     * {@code d} as a value: a map of byte-string policies to maps of byte-string names to integers (#234 r11 C183), else
     * refused as malformed (never read as an ordering problem, never repaired).
     */
    static MapData valueShape(PlutusData d) {
        if (!(d instanceof MapData m)) throw malformed("a value that is no map: " + d);
        for (Pair p : m.entries()) {
            if (!(p.key() instanceof BytesData)) throw malformed("a value's policy is no byte string: " + p.key());
            if (!(p.value() instanceof MapData tokens)) throw malformed("a value's tokens are no map: " + p.value());
            for (Pair t : tokens.entries()) {
                if (!(t.key() instanceof BytesData)) throw malformed("a value's token name is no byte string: " + t.key());
                if (!(t.value() instanceof PlutusData.IntData)) throw malformed("a value's quantity is no integer: " + t.value());
            }
        }
        return m;
    }

    /** A value's policies ascending, and each policy's token names ascending (unsigned byte order, shorter first). */
    static PlutusData orderedValue(PlutusData d) {
        MapData m = valueShape(d);
        var entries = new ArrayList<Pair>();
        for (Pair p : m.entries()) {
            var tokens = new ArrayList<>(((MapData) p.value()).entries());
            tokens.sort((x, y) -> compare(x.key(), y.key()));
            entries.add(new Pair(p.key(), new MapData(tokens)));
        }
        entries.sort((x, y) -> compare(x.key(), y.key()));
        return new MapData(entries);
    }

    private static int compare(PlutusData a, PlutusData b) {
        return Arrays.compareUnsigned(((BytesData) a).value(), ((BytesData) b).value());
    }

    // ------------------------------------------------------------------ structure

    private static ConstrData constr(PlutusData d, int tag, int fields, String what) {
        if (!(d instanceof ConstrData c) || c.tag() != tag || (fields >= 0 && c.fields().size() != fields)) {
            throw new IllegalArgumentException("not retargeted: not a V3 " + what + ": " + d);
        }
        return c;
    }

    private static PlutusData map(PlutusData list, java.util.function.UnaryOperator<PlutusData> f) {
        if (!(list instanceof ListData)) throw new IllegalArgumentException("not retargeted: not a list: " + list);
        return new ListData(((ListData) list).items().stream().map(f).toList());
    }

    private static PlutusData keys(PlutusData d, java.util.function.UnaryOperator<PlutusData> f, byte[] from, byte[] to, String what) {
        if (!(d instanceof MapData)) throw new IllegalArgumentException("not retargeted: " + what + " is not a map");
        var entries = new ArrayList<Pair>();
        for (Pair p : ((MapData) d).entries()) entries.add(new Pair(f.apply(p.key()), p.value()));
        var seen = new java.util.HashSet<String>();   // by encoding: a BytesData's array is not compared by value
        for (Pair p : entries) {
            if (!seen.add(java.util.HexFormat.of().formatHex(org.julclang.core.cbor.PlutusDataCborEncoder.encode(p.key())))) {
                throw new IllegalArgumentException("not retargeted: " + what + " would hold " + p.key() + " twice");
            }
        }
        return new MapData(entries);
    }

    /** Refuses a map holding both {@code from} and {@code to} as keys: renamed, it would hold {@code to} twice. */
    private static void collision(MapData m, byte[] from, byte[] to, String what) {
        if (Arrays.equals(from, to)) return;   // retargeting to itself renames nothing (#234 review C24)
        boolean f = false, t = false;
        for (Pair p : m.entries()) {
            if (p.key() instanceof BytesData b) {
                f |= Arrays.equals(b.value(), from);
                t |= Arrays.equals(b.value(), to);
            }
        }
        if (f && t) throw new IllegalArgumentException("not retargeted: " + what + " holds both policies");
    }

    /**
     * An Optional (Some = constructor 0 with its value at field 0, None = constructor 1): Some's value rewritten by {@code f}.
     * #234 r11 C181: the whole rewritten optional is then checked, so the script's hash left in a trailing field (a
     * {@code Some(A, A)}) or in a None refuses; another constructor, or a Some without its value, is malformed (C183).
     */
    private static PlutusData maybe(PlutusData d, byte[] from, String what, java.util.function.UnaryOperator<PlutusData> f) {
        ConstrData c = shape(d, what, 0, 0, 1);
        if (c.tag() == 0 && c.fields().isEmpty()) throw malformed(what + ": a Some without its value: " + d);
        return residual(c.tag() == 0 ? at(c, 0, f) : c, from, what);
    }
}
