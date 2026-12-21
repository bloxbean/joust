package org.julclang.state.dsl.v2;

import org.julclang.state.dsl.v2.Syntax.Pos;

import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.regex.Pattern;

/**
 * How the Aiken backend names what a {@code .jsc} contract declares (ADR-0026 D3): one place, so the emitter, the binding
 * file and the gate agree, and so the mapping is <b>injective</b> (two {@code .jsc} names never become one Aiken name).
 * <ul>
 *   <li><b>Values</b> (fields, locals, parameters, fns, methods, module path segments): a camelCase name becomes
 *       snake_case ({@code lastBacker}: {@code last_backer}). A name that is not plain camelCase ({@code a_b}), an Aiken
 *       keyword, a module alias the generated code uses ({@code list}, {@code payout}, …), a prelude function or one of the
 *       emitter's fixed names ({@code state}, {@code ctx}) becomes {@code u_<hex of its UTF-8 bytes>}. A plain output's
 *       every {@code _} is followed by a letter, a hex name's {@code u_} by a digit (an ASCII name's first byte is
 *       0x41..0x7a), so the two families never meet, and each is injective on its own.</li>
 *   <li><b>Locals</b> as values, but a local whose name is a top-level function of the module (Aiken has one namespace
 *       for both, Java two) takes the hex form too; a local never read is written {@code _name}, which Aiken does not warn
 *       about ({@code aiken check -D} denies warnings).</li>
 *   <li><b>Temporaries and helpers</b> the emitter makes contain {@code __} ({@code j__amount3}, {@code check__key}),
 *       which no {@code .jsc} name has (JSC0210) and no mapped name has either.</li>
 *   <li><b>Types</b> (the state, records, enums and variants) keep their {@code .jsc} names; a name the generated Aiken
 *       needs for itself (the prelude's, the support library's, the validator's wire types, the result records) is
 *       refused with JSC1400.</li>
 * </ul>
 */
final class AikenNames {

    /** Aiken v1.1's keywords. */
    static final Set<String> KEYWORDS = Set.of("as", "and", "bench", "const", "else", "expect", "fail", "fn", "if", "is", "let",
            "once", "opaque", "or", "pub", "test", "todo", "trace", "type", "use", "validator", "via", "when");

    /**
     * Module aliases generated code may name ({@code list.map}, {@code payout.add}, {@code builtin.quotient_integer}, the
     * support library's modules, the stdlib's): a value of the same name would shadow the module. M3's aliases have
     * {@code __} in them ({@code j__certs}, {@code j__ledger}, {@code j__rat}), which no name of a .jsc becomes, so they
     * reserve nothing and an M1 or M2 contract's names stay as they were (review C5 on #243).
     */
    static final Set<String> MODULE_ALIASES = Set.of("builtin", "list", "jlist", "payout", "context", "bytes", "math", "crypto",
            "time", "debug", "instance", "checks", "types", "transitions", "option", "interval", "assets", "address", "transaction",
            "cbor", "dict", "pairs", "bytearray", "int", "string", "collection", "primitive", "aiken", "cardano", "joust", "certificate",
            "governance", "jvalue", "jfunds", "jaddr", "jmap", "jbits");

    /** The prelude's functions, and the names the emitter writes itself (the transitions' {@code state}, {@code ctx}). */
    static final Set<String> FIXED_VALUES = Set.of("always", "flip", "identity", "not", "fst", "snd", "state", "ctx", "self", "params",
            "funds");

    /**
     * Type and constructor names the generated Aiken uses for itself: the prelude's and the stdlib's types the generated
     * modules import, the support library's ({@code Ctx}, {@code Payout}), the validator-owned wire types (ADR-0026 D3,
     * F4: {@code Lifecycle}, {@code Calls}, {@code Holding}, {@code Intent}, {@code Link}) and the result records.
     */
    static final Set<String> RESERVED_TYPES = Set.of(
            // prelude
            "Int", "Bool", "ByteArray", "String", "Data", "List", "Option", "Some", "None", "Void", "Never", "Ordering", "Less",
            "Equal", "Greater", "True", "False", "Pair", "Pairs", "Fuzzer", "PRNG", "Seeded", "Replayed",
            // stdlib types a validator imports
            "OutputReference", "Transaction", "Input", "Output", "Value", "PolicyId", "AssetName", "Address", "Credential",
            "Script", "VerificationKey", "Datum", "InlineDatum", "NoDatum", "DatumHash", "Interval", "IntervalBound",
            "IntervalBoundType", "Finite", "PositiveInfinity", "NegativeInfinity", "ScriptPurpose", "Redeemer", "Hash",
            "Lovelace", "ValidityRange", "StakeCredential", "Referenced", "Inline", "Pointer", "Dict",
            // the support library
            "Ctx", "Payout", "Funds", "Send", "Deposit", "DepositClaim", "ForeignInstance",
            // the validator's wire types and their mint constructors (ADR-0026 D3)
            "Lifecycle", "Calls", "Holding", "Intent", "Link", "CreateInstance", "BurnInstance",
            // the result records (JavaEmitter's)
            "Outcome", "Received", "Settled", "Stepped", "Created", "Exchanged");

    private static final Pattern CAMEL = Pattern.compile("[a-z][a-z0-9]*([A-Z][a-z0-9]*)*");
    private static final Pattern PASCAL = Pattern.compile("[A-Z][a-z0-9]*([A-Z][a-z0-9]*)*");

    private final Ir.Program p;
    /** Top-level function names of the transitions module ({@code .jsc} name -> Aiken name). */
    private final Map<String, String> functions = new LinkedHashMap<>();
    private final Set<String> functionNames = new HashSet<>();

    /** Names {@code p}'s methods and fns, and checks its type names and module path (JSC1400 on a reserved one). */
    AikenNames(Ir.Program p) {
        this.p = p;
        for (Ir.Method m : p.methods()) function(m.name(), m.pos());
        for (Ir.Fn f : p.fns()) function(f.name(), f.pos());
        // M4: a .jsc library's fns and types are written into the contract's modules (AikenEmitter), under their own names
        // (unique in a build, as the checker resolves them).
        for (Ir.Library l : p.libraries()) for (Ir.Fn f : l.fns()) function(f.name(), f.pos());
        if (p.state() != null) type(p.state().name(), p.state().pos());
        for (Ir.RecordType r : p.records().values()) type(r.name(), r.pos());
        for (Ir.EnumType e : p.enums().values()) {
            type(e.name(), e.pos());
            for (Ir.RecordType v : e.variants().values()) type(v.name(), v.pos() != null ? v.pos() : e.pos());
        }
        for (Ir.Library l : p.libraries()) {
            for (Ir.RecordType r : l.records().values()) type(r.name(), r.pos());
            for (Ir.EnumType e : l.enums().values()) {
                type(e.name(), e.pos());
                for (Ir.RecordType v : e.variants().values()) type(v.name(), v.pos() != null ? v.pos() : e.pos());
            }
        }
        modulePath(p.pkg(), p.name());
    }

    private void function(String name, Pos pos) {
        String a = value(name);
        if (functions.containsKey(name) || !functionNames.add(a)) {
            throw AikenGate.name(pos, "a method and a fn both named '" + name + "' are", "Aiken has one namespace for both; rename one");
        }
        functions.put(name, a);
    }

    /** A type, enum or variant name, as Aiken writes it: the same, unless reserved (JSC1400). */
    static String type(String name, Pos pos) {
        if (RESERVED_TYPES.contains(name) || !Character.isUpperCase(name.charAt(0))) {
            throw AikenGate.name(pos, "the type name '" + name + "' is", "the generated Aiken uses it for itself; rename it");
        }
        // M2: the generated Aiken names an imported contract's types C_T (Tips_State) and the decoded deposits Deposit_T,
        // so a declared name with an underscore could meet one of them.
        if (name.indexOf('_') >= 0) {
            throw AikenGate.name(pos, "the type name '" + name + "' (an underscore) is", "the generated Aiken names other contracts' types"
                    + " C_T; rename it");
        }
        return name;
    }

    /**
     * The Aiken name of a type the program names: its own as {@link #type}; another contract's ({@code Tips.State},
     * M2c) {@code Tips_State}.
     */
    static String typeName(String name) {
        return name.replace('.', '_');
    }

    /** A method's or fn's name in the transitions module. */
    String fn(String jscName) {
        String a = functions.get(jscName);
        if (a == null) throw new IllegalStateException("no function " + jscName);
        return a;
    }

    /** A record field's name. */
    static String field(String jscName) {
        return value(jscName);
    }

    /**
     * A local's name ({@code used}: it is read somewhere): as a value, but never a top-level function's name, and
     * {@code _}-prefixed when it is never read.
     */
    String local(String jscName, boolean used) {
        String v = value(jscName);
        if (functionNames.contains(v)) v = hex(jscName);
        return used ? v : "_" + v;
    }

    /**
     * A value name: plain camelCase in snake_case; anything else ({@code a_b}, a keyword, a module alias, a fixed name)
     * {@code u_<hex>}.
     */
    static String value(String jscName) {
        String s = snake(jscName);
        if (s == null || KEYWORDS.contains(s) || MODULE_ALIASES.contains(s) || FIXED_VALUES.contains(s)) return hex(jscName);
        return s;
    }

    /** The snake_case of a plain camelCase name, or null when it is not one. */
    static String snake(String name) {
        if (!CAMEL.matcher(name).matches()) return null;
        var out = new StringBuilder();
        for (char c : name.toCharArray()) {
            if (Character.isUpperCase(c)) out.append('_').append(Character.toLowerCase(c));
            else out.append(c);
        }
        return out.toString();
    }

    /** {@code u_} and the lower-case hex of the name's UTF-8 bytes. */
    static String hex(String name) {
        var out = new StringBuilder("u_");
        for (byte b : name.getBytes(StandardCharsets.UTF_8)) out.append(String.format(java.util.Locale.ROOT, "%02x", b & 0xff));
        return out.toString();
    }

    /** Roots of modules the generated project holds besides the contract's: the stdlib's and the support library's. */
    static final Set<String> MODULE_ROOTS = Set.of("aiken", "cardano", "joust");

    /**
     * The contract's Aiken module path ({@code org/julclang/state/examples/dsl/counter2}): each package segment in
     * snake_case, the contract's PascalCase name in snake_case; a segment that is not plain, a keyword, or (first) a root
     * of the stdlib's or the support library's modules takes the hex form, so no contract module sits among theirs.
     */
    static String modulePath(String pkg, String contract) {
        var segs = new ArrayList<String>();
        if (pkg != null && !pkg.isEmpty()) for (String s : pkg.split("\\.")) segs.add(segment(s, segs.isEmpty()));
        // A PascalCase name that needs escaping (When: when is a keyword) takes the hex of its own spelling, not of the
        // lower-cased one, which a contract named when would also give (C9): the paths stay injective.
        String c = PASCAL.matcher(contract).matches() ? Character.toLowerCase(contract.charAt(0)) + contract.substring(1) : null;
        String v = c == null ? null : plain(c, segs.isEmpty());
        segs.add(v == null ? hex(contract) : v);
        return String.join("/", segs);
    }

    private static String segment(String s, boolean first) {
        String v = plain(s, first);
        return v == null ? hex(s) : v;
    }

    /** {@code s} in snake_case when that is a plain segment (not a keyword, not a root first), else null. */
    private static String plain(String s, boolean first) {
        String v = snake(s);
        if (v == null || KEYWORDS.contains(v) || first && MODULE_ROOTS.contains(v)) return null;
        return v;
    }

    Ir.Program program() {
        return p;
    }
}
