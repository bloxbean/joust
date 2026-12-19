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
    static final Map<String, String> MODULES = Map.of(
            "builtin", "aiken/builtin",
            "list", "aiken/collection/list",
            "jlist", "joust/list as jlist",
            "payout", "joust/payout",
            "bytes", "joust/bytes",
            "math", "joust/math",
            "crypto", "joust/crypto",
            "time", "joust/time");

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
        return out;
    }

    /** Every support-library function the table names ({@code joust/…}), for the alignment with the support library. */
    static List<String> supportFunctions() {
        var out = new java.util.TreeSet<String>();
        for (Twin t : ROWS.values()) out.add(t.function());
        for (Twin t : PRELUDE.values()) out.add(t.function());
        for (Twin t : LISTS.values()) out.add(t.function());
        out.add("payout.add");
        out.addAll(List.of(QUOTIENT, REMAINDER, BYTES_LESS, BYTES_LESS_EQ));
        for (String k : List.of("any", "all", "fold", "filter", "map")) out.add("jlist.range_" + k);
        out.removeIf(f -> f.startsWith("builtin.") || f.startsWith("list."));
        return List.copyOf(out);
    }
}
