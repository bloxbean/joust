package org.julclang.state.dsl.v2;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * The Aiken twin of every {@code .jsc} standard-library row and built-in operation the Aiken backend ports (ADR-0026
 * D4): one table, so the names the emitter writes are aligned with the JOUST Aiken support library ({@code lib/joust/*},
 * module {@code julc-state-aiken}) in one place.
 * <p>
 * A {@code std} row is keyed by its {@code .jsc} identity {@code (module, name)} only, never by its Java target (F2): the
 * Java target is the JuLC lowering's business. Every twin has <b>JOUST's</b> semantics, not Aiken's defaults: the
 * adapters check the same domains and fail with the same messages as the Java adapters ({@link Std#MESSAGES}), so a
 * refusal names the same message on both backends (ADR-0026 I8); {@code /} and {@code %} truncate
 * ({@code quotient_integer}/{@code remainder_integer}), never Aiken's flooring {@code /}.
 * <p>
 * A row the table does not hold is not ported: the gate ({@link AikenGate}) refuses it (JSC1400).
 */
final class AikenStd {
    private AikenStd() {}

    /** Support-library and stdlib modules the emitted Aiken may import: the alias it calls them by, and the module path. */
    static final Map<String, String> MODULES = Map.ofEntries(
            Map.entry("builtin", "aiken/builtin"),
            Map.entry("list", "aiken/collection/list"),
            Map.entry("jlist", "joust/list as jlist"),
            Map.entry("payout", "joust/payout"),
            Map.entry("bytes", "joust/bytes"),
            Map.entry("math", "joust/math"),
            Map.entry("crypto", "joust/crypto"),
            Map.entry("time", "joust/time"),
            // M2: values, effects, addresses, inline maps and bits (aliased: a .jsc local may be named value or map)
            Map.entry("jvalue", "joust/value as jvalue"),
            Map.entry("jfunds", "joust/funds as jfunds"),
            Map.entry("jaddr", "joust/address as jaddr"),
            Map.entry("jmap", "joust/map as jmap"),
            Map.entry("jbits", "joust/bits as jbits"),
            // M3: the certs twins (std/certs), the ledger's governance types (constructors qualified, so no name of the
            // contract's own can meet one), LedgerMap reads, and the opaque Rational's accessors.
            Map.entry("j__certs", "joust/certs as j__certs"),
            // M3 (review F19 on #226): JOUST's own certificate types, JuLC's TxCert (the processor's module).
            Map.entry("j__ledger", "joust/ledger as j__ledger"),
            Map.entry("governance", "cardano/governance"),
            Map.entry("pairs", "aiken/collection/pairs"),
            Map.entry("j__rat", "aiken/math/rational as j__rat"),
            // M4: BigMap state (julc-state-api's MerkleMaps), aliased like the M3 modules (no .jsc name starts with j__).
            Map.entry("j__bigmap", "joust/bigmap as j__bigmap"));

    /** The support-library module of an alias ({@code jvalue}: {@code value}), for the alignment test. */
    static String supportModule(String alias) {
        return switch (alias) {
            case "jlist" -> "list";
            case "jvalue" -> "value";
            case "jfunds" -> "funds";
            case "jaddr" -> "address";
            case "jmap" -> "map";
            case "jbits" -> "bits";
            case "j__certs" -> "certs";
            case "j__bigmap" -> "bigmap";
            default -> alias;
        };
    }

    /**
     * A twin: the call's alias-qualified function ({@code bytes.slice}); {@code ctx}: it takes the transaction facts
     * ({@code Ctx}) first; {@code mayFail}: it can fail on a value of its parameter types (a domain check), so the emitter
     * evaluates its arguments strictly before the call; {@code messages}: what it can trace when it fails (the Java
     * adapter's, verbatim).
     */
    record Twin(String function, boolean ctx, boolean mayFail, List<String> messages) {
        String alias() {
            return function.substring(0, function.indexOf('.'));
        }
    }

    /** A {@code std} row's identity. */
    record Id(String module, String name) {}

    /** The {@code std} rows, by {@code (module, name)}. */
    static final Map<Id, Twin> ROWS = new LinkedHashMap<>();

    /** The prelude's operations ({@code Ir.Prelude}), by op. */
    static final Map<String, Twin> PRELUDE = new LinkedHashMap<>();

    /** The language's list operations that have a JOUST domain or no stdlib twin, by op ({@code take}, {@code sum}, …). */
    static final Map<String, Twin> LISTS = new LinkedHashMap<>();

    static {
        // ---- std/bytes (BytesAdapter's domains for slice, take, drop and byteAt)
        row("std/bytes", "length", "bytes.length", false, false);
        row("std/bytes", "concat", "bytes.concat", false, false);
        row("std/bytes", "slice", "bytes.slice", false, true);
        row("std/bytes", "take", "bytes.take", false, true);
        row("std/bytes", "drop", "bytes.drop", false, true);
        row("std/bytes", "byteAt", "bytes.byte_at", false, true);
        row("std/bytes", "toInt", "bytes.to_int", false, false);
        row("std/bytes", "toHex", "bytes.to_hex", false, false);
        // ---- std/math (MathAdapter's). No expMod: Aiken v1.1.23 has no ExpModInteger builtin (F10), and a loop cannot
        //      match its cost, so the gate refuses it (AikenGate.NOT_PORTABLE).
        row("std/math", "div", "math.div", false, true);
        row("std/math", "mod", "math.mod", false, true);
        row("std/math", "pow", "math.pow", false, true);
        row("std/math", "sign", "math.sign", false, false);
        // ---- std/crypto
        row("std/crypto", "sha2_256", "crypto.sha2_256", false, false);
        row("std/crypto", "sha3_256", "crypto.sha3_256", false, false);
        row("std/crypto", "blake2b_256", "crypto.blake2b_256", false, false);
        row("std/crypto", "blake2b_224", "crypto.blake2b_224", false, false);
        row("std/crypto", "verifyEd25519", "crypto.verify_ed25519", false, true);
        // ---- std/list (generic; equality is Aiken's structural ==, which is D6's on well-typed values)
        row("std/list", "last", "jlist.last", false, false);
        row("std/list", "nth", "jlist.nth", false, true, "nth: a negative index");
        row("std/list", "indexOf", "jlist.index_of", false, false);
        // ---- std/time (D11's window helpers: they read the transaction facts)
        row("std/time", "elapsedSince", "time.elapsed_since", true, false);
        row("std/time", "elapsedSinceAtMost", "time.elapsed_since_at_most", true, false);
        row("std/time", "windowStart", "time.window_start", true, false);
        row("std/time", "windowEnd", "time.window_end", true, false);

        // ---- std/bits (BitsAdapter's domains for readBit, shift and rotate; the builtins for the rest)
        row("std/bits", "andBytes", "jbits.and_bytes", false, false);
        row("std/bits", "orBytes", "jbits.or_bytes", false, false);
        row("std/bits", "xorBytes", "jbits.xor_bytes", false, false);
        row("std/bits", "complement", "jbits.complement", false, false);
        row("std/bits", "readBit", "jbits.read_bit", false, true);
        row("std/bits", "shift", "jbits.shift", false, true);
        row("std/bits", "rotate", "jbits.rotate", false, true);
        row("std/bits", "countSetBits", "jbits.count_set_bits", false, false);
        row("std/bits", "findFirstSetBit", "jbits.find_first_set_bit", false, false);
        // ---- std/value (M2). JuLC's ValueAdapter decodes its arguments with unValueData for withoutLovelace and scale, so
        //      both can fail (scale also on a product out of range); isEmpty reads the data (nullList) and cannot.
        row("std/value", "isEmpty", "jvalue.is_empty", false, false);
        row("std/value", "withoutLovelace", "jvalue.without_lovelace", false, true);
        row("std/value", "scale", "jvalue.scale", false, true);
        // ---- std/address (M2)
        row("std/address", "paymentKey", "jaddr.payment_key", false, false);
        row("std/address", "paymentScript", "jaddr.payment_script", false, false);
        // ---- std/certs (M3): julc-state-api's Certs, each testing one constructor exactly (the dsl's joust/certs).
        row("std/certs", "isRegistration", "j__certs.is_registration", false, false);
        row("std/certs", "delegatesOnlyTo", "j__certs.delegates_only_to", false, false);
        row("std/certs", "isDRepLifecycle", "j__certs.is_drep_lifecycle", false, false);

        // ---- the prelude
        PRELUDE.put("min", new Twin("math.min", false, false, List.of()));
        PRELUDE.put("max", new Twin("math.max", false, false, List.of()));
        PRELUDE.put("abs", new Twin("math.abs", false, false, List.of()));
        PRELUDE.put("asKey", new Twin("bytes.as_key", false, true, List.of("asKey: not a 28-byte key hash")));
        PRELUDE.put("asHash", new Twin("bytes.as_hash", false, true, List.of("asHash: not a 28-byte script hash")));
        // after(t) / before(t): Clock's (validFrom >= t, validTo <= t)
        PRELUDE.put("after", new Twin("time.after", true, false, List.of()));
        PRELUDE.put("before", new Twin("time.before", true, false, List.of()));

        // ---- list operations with a JOUST domain (D7: a negative count fails on both sides) or no stdlib twin
        LISTS.put("take", new Twin("jlist.take", false, true, List.of("take: a negative count")));
        LISTS.put("drop", new Twin("jlist.drop", false, true, List.of("drop: a negative count")));
    }

    /**
     * The ledger operations ({@link Ir.LedgerOp}, M2): the support function, and whether it can fail. A Value operation
     * that JuLC's ValueAdapter runs through unValueData (insertCoin, unionValue, …) fails where that builtin does: on a
     * quantity out of range, a name over 32 bytes, a malformed value. Credentials and addresses cannot fail.
     */
    static final Map<String, Twin> LEDGER = new LinkedHashMap<>();

    static {
        ledger("none", "jvalue.none", false);
        ledger("lovelace", "jvalue.lovelace", true);
        ledger("asset", "jvalue.asset", true);
        ledger("add", "jvalue.add", true);
        ledger("sub", "jvalue.subtract", true);
        ledger("lovelaceOf", "jvalue.lovelace_of", true);
        ledger("of", "jvalue.quantity", true);
        ledger("covers", "jvalue.covers", true);
        ledger("keyCred", "jaddr.key_cred", false);
        ledger("scriptCred", "jaddr.script_cred", false);
        ledger("wallet", "jaddr.wallet", false);
        ledger("walletStaked", "jaddr.wallet_staked", false);
        ledger("script", "jaddr.script", false);
        ledger("scriptStaked", "jaddr.script_staked", false);
        ledger("payment", "jaddr.payment", false);
    }

    private static void ledger(String op, String function, boolean mayFail) {
        LEDGER.put(op, new Twin(function, false, mayFail, List.of()));
    }

    /**
     * The support functions the effects, wire conversions, checked inputs and inline maps call (M2), besides the rows'
     * and the ledger operations': listed for the alignment with the support library.
     */
    static final List<String> M2_FUNCTIONS = List.of("jvalue.from_wire", "jvalue.to_wire", "jvalue.from_data", "jvalue.data",
            "jvalue.same", "jvalue.sendable", "jvalue.acceptable", "jvalue.acceptable_asset", "jvalue.mintable", "jvalue.mint_add",
            "jvalue.depositable", "jfunds.add_send", "jfunds.add_deposit", "jfunds.no_datum", "jfunds.inline", "jaddr.not_own_script",
            "jaddr.credential_ok", "jaddr.address_ok", "jaddr.credential_from_data", "jaddr.address_from_data", "jaddr.same_credential",
            "jaddr.same_address", "jaddr.credential_cases", "jmap.get", "jmap.has",
            "jmap.delete", "jmap.set", "jmap.size", "jmap.is_empty", "jmap.keys", "jmap.values", "jmap.keys_ok", "jmap.keys_ok_data", "jmap.before");

    /**
     * M4: the BigMap operations the transitions call (JavaEmitter.bigOp's MerkleMaps calls and helpers), listed for the
     * alignment with the support library.
     */
    static final List<String> M4_FUNCTIONS = List.of("j__bigmap.empty", "j__bigmap.is_empty", "j__bigmap.contains", "j__bigmap.get_int",
            "j__bigmap.get_option", "j__bigmap.get_option_int", "j__bigmap.put", "j__bigmap.put_key", "j__bigmap.set_int",
            "j__bigmap.set_int_key", "j__bigmap.remove", "j__bigmap.remove_key");

    /** M4: the BigMap writes' messages (MerkleMaps.setInt's Require; JavaEmitter.bigOp's bigSet__*, bigDelete__ helpers). */
    static final String BIG_SET_NEGATIVE = "BigMap.set: a value cannot be negative", BIG_SET_KEY = "BigMap.set: a key has at most 64 bytes",
            BIG_DELETE_KEY = "BigMap.delete: a key has at most 64 bytes";

    /** The message of {@code Map.set} on a key over 64 bytes (JavaEmitter's mapSet; the support library's {@code jmap.set}). */
    static final String MAP_SET = "Map.set: a key has at most 64 bytes";

    /** The integer operators' twins: truncating division and remainder (D6; the support library's, over the builtins). */
    static final String QUOTIENT = "math.quot", REMAINDER = "math.rem";

    /** Unsigned lexicographic comparison of byte strings (§3.3; the support library's, over the builtins). */
    static final String BYTES_LESS = "bytes.less_than", BYTES_LESS_EQ = "bytes.less_or_equal";

    private static void row(String module, String name, String function, boolean ctx, boolean mayFail, String... extra) {
        var messages = new java.util.ArrayList<>(Std.MESSAGES.getOrDefault(name, List.of()));
        messages.addAll(List.of(extra));
        if (ROWS.put(new Id(module, name), new Twin(function, ctx, mayFail, List.copyOf(messages))) != null) {
            throw new IllegalStateException("two twins of " + module + "." + name);
        }
    }

    /** The twin of a {@code std} row, or null when the row is not ported. */
    static Twin row(Std.Binding b) {
        return ROWS.get(new Id(b.module(), b.name()));
    }

    /** Every twin of the table: the std rows', the prelude's and the list operations'. */
    static List<Twin> twins() {
        var out = new java.util.ArrayList<Twin>(ROWS.values());
        out.addAll(PRELUDE.values());
        out.addAll(LISTS.values());
        out.addAll(LEDGER.values());
        // M2: Map.set's key limit is traced by the support function (the Java lowering's mapSet require).
        out.add(new Twin("jmap.set", false, true, List.of(MAP_SET)));
        // M4: the BigMap writes' messages, traced by the support functions (the Java lowering's requires).
        out.add(new Twin("j__bigmap.set_int", false, true, List.of(BIG_SET_NEGATIVE)));
        out.add(new Twin("j__bigmap.set_int_key", false, true, List.of(BIG_SET_KEY, BIG_SET_NEGATIVE)));
        out.add(new Twin("j__bigmap.put_key", false, true, List.of(BIG_SET_KEY)));
        out.add(new Twin("j__bigmap.remove_key", false, true, List.of(BIG_DELETE_KEY)));
        return out;
    }

    /** Every support-library function the table names ({@code joust/…}), for the alignment with the support library. */
    static List<String> supportFunctions() {
        var out = new java.util.TreeSet<String>();
        for (Twin t : ROWS.values()) out.add(t.function());
        for (Twin t : PRELUDE.values()) out.add(t.function());
        for (Twin t : LISTS.values()) out.add(t.function());
        for (Twin t : LEDGER.values()) out.add(t.function());
        out.addAll(M2_FUNCTIONS);
        out.addAll(M4_FUNCTIONS);
        out.add("payout.add");
        out.addAll(List.of(QUOTIENT, REMAINDER, BYTES_LESS, BYTES_LESS_EQ));
        for (String k : List.of("any", "all", "fold", "filter", "map")) out.add("jlist.range_" + k);
        out.removeIf(f -> f.startsWith("builtin.") || f.startsWith("list.") || f.startsWith("pairs.") || f.startsWith("j__rat.") || f.startsWith("j__ledger.")
                || f.startsWith("governance."));
        return List.copyOf(out);
    }
}
