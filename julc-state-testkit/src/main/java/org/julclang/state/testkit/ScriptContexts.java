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

    /** {@code scriptContext} with every value (outputs, resolved inputs, reference inputs, mint) in ledger order. */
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
                maybe(out.fields().get(3), h -> hash(h, from, to))));
    }

    private static PlutusData address(PlutusData d, byte[] from, byte[] to) {
        ConstrData a = constr(d, 0, 2, "Address");
        return new ConstrData(0, List.of(credential(a.fields().get(0), from, to), maybe(a.fields().get(1), s -> staking(s, from, to))));
    }

    /**
     * A staking credential: a StakingHash (0) of a credential is renamed there ({@link #credential}), every other field kept;
     * a pointer (1) or another constructor is not renamed (#253 C132: naming the script there, it is refused).
     */
    private static PlutusData staking(PlutusData d, byte[] from, byte[] to) {
        PlutusData r = d instanceof ConstrData s && s.tag() == 0 ? at(d, 0, c -> credential(c, from, to)) : d;
        return residual(r, from, "a staking credential");
    }

    /**
     * A credential holding {@code from} becomes one holding {@code to}, under the same constructor (#253 V601: decided by
     * position: a key credential, 0, holding the script's hash is a vector's "own hash under the wrong constructor", and
     * stays that for the other script). #253 C132: only field 0 is rewritten, every other field kept (never rebuilt from
     * field 0); another constructor, or the hash anywhere else in it, is refused.
     */
    private static PlutusData credential(PlutusData d, byte[] from, byte[] to) {
        PlutusData r = d instanceof ConstrData c && (c.tag() == 0 || c.tag() == 1) ? at(d, 0, h -> hash(h, from, to)) : d;
        return residual(r, from, "a credential");
    }

    /**
     * A script purpose (the redeemer map's keys): minting (0) a policy, rewarding (2) a credential. #253 C132: each rewritten
     * at its field, every other field kept; the hash left anywhere else refuses.
     */
    private static PlutusData purpose(PlutusData d, byte[] from, byte[] to) {
        if (!(d instanceof ConstrData p)) return residual(d, from, "a purpose");
        PlutusData r = switch (p.tag()) {
            case 0 -> at(p, 0, h -> hash(h, from, to));
            case 2 -> at(p, 0, c -> credential(c, from, to));
            case 1 -> p;   // spending names an input
            default -> unsupported(p, from, "a certifying, voting or proposing purpose");
        };
        return residual(r, from, "a purpose");
    }

    /** The script info: as a purpose ({@link #purpose}), but spending (1) also carries the datum, which stays. */
    private static PlutusData scriptInfo(PlutusData d, byte[] from, byte[] to) {
        return d instanceof ConstrData p && p.tag() == 1 ? p : purpose(d, from, to);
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
        MapData m = (MapData) d;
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

    /** A value's policies ascending, and each policy's token names ascending (unsigned byte order, shorter first). */
    static PlutusData orderedValue(PlutusData d) {
        MapData m = (MapData) d;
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
            throw new IllegalArgumentException("not a V3 " + what + ": " + d);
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

    /** An Optional (Some = constructor 0 with one field, None = constructor 1). */
    private static PlutusData maybe(PlutusData d, java.util.function.UnaryOperator<PlutusData> f) {
        return d instanceof ConstrData c && c.tag() == 0 ? at(c, 0, f) : d;
    }
}
