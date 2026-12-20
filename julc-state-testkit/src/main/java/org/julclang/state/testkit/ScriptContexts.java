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
 *       when they hold the same bytes.</li>
 *   <li>{@link #ledgerOrdered}: every value in ledger order, policies ascending (lovelace's empty policy first) and each
 *       policy's token names ascending, as the ledger holds a value.</li>
 * </ul>
 */
public final class ScriptContexts {
    private ScriptContexts() {}

    /** {@code scriptContext} for the script whose hash is {@code to} instead of {@code from} (typed positions only). */
    public static PlutusData retarget(PlutusData scriptContext, byte[] from, byte[] to) {
        ConstrData sc = constr(scriptContext, 0, 3, "ScriptContext");
        return new ConstrData(0, List.of(txInfo(sc.fields().get(0), from, to), sc.fields().get(1), scriptInfo(sc.fields().get(2), from, to)));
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
        f.set(6, keys(f.get(6), k -> credential(k, from, to)));   // withdrawals
        f.set(9, keys(f.get(9), k -> purpose(k, from, to)));      // redeemers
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

    private static PlutusData staking(PlutusData d, byte[] from, byte[] to) {
        ConstrData s = (ConstrData) d;
        return s.tag() == 0 ? new ConstrData(0, List.of(credential(s.fields().get(0), from, to))) : s;   // StakingHash; a pointer has no hash
    }

    /** A credential: a script credential (tag 1) holding {@code from} becomes {@code to}. */
    private static PlutusData credential(PlutusData d, byte[] from, byte[] to) {
        ConstrData c = (ConstrData) d;
        return c.tag() == 1 ? new ConstrData(1, List.of(hash(c.fields().get(0), from, to))) : c;
    }

    /** A script purpose (the redeemer map's keys): minting (0) a policy, rewarding (2) a credential. */
    private static PlutusData purpose(PlutusData d, byte[] from, byte[] to) {
        ConstrData p = (ConstrData) d;
        return switch (p.tag()) {
            case 0 -> new ConstrData(0, List.of(hash(p.fields().get(0), from, to)));
            case 2 -> new ConstrData(2, List.of(credential(p.fields().get(0), from, to)));
            default -> p;
        };
    }

    /** The script info: minting (0) a policy, rewarding (2) a credential; spending names an input, not a hash. */
    private static PlutusData scriptInfo(PlutusData d, byte[] from, byte[] to) {
        ConstrData p = (ConstrData) d;
        return switch (p.tag()) {
            case 0 -> new ConstrData(0, List.of(hash(p.fields().get(0), from, to)));
            case 2 -> new ConstrData(2, List.of(credential(p.fields().get(0), from, to)));
            default -> p;
        };
    }

    /** A value with policy {@code from} renamed {@code to} and then in ledger order. */
    private static PlutusData value(PlutusData d, byte[] from, byte[] to) {
        MapData m = (MapData) d;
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
        return new ListData(((ListData) list).items().stream().map(f).toList());
    }

    private static PlutusData keys(PlutusData d, java.util.function.UnaryOperator<PlutusData> f) {
        var entries = new ArrayList<Pair>();
        for (Pair p : ((MapData) d).entries()) entries.add(new Pair(f.apply(p.key()), p.value()));
        return new MapData(entries);
    }

    /** An Optional (Some = constructor 0 with one field, None = constructor 1). */
    private static PlutusData maybe(PlutusData d, java.util.function.UnaryOperator<PlutusData> f) {
        ConstrData c = (ConstrData) d;
        return c.tag() == 0 ? new ConstrData(0, List.of(f.apply(c.fields().get(0)))) : c;
    }
}
