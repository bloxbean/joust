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
 *       needs for itself (the prelude's, the stdlib's, the support library's, the validator's wire types) is written
 *       with {@code __} ({@code Payout__}; r27, {@link #own}). Only the name changes, never the data.</li>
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
     * F4: {@code Lifecycle}, {@code Calls}, {@code Holding}, {@code Intent}, {@code Link}). A declared type of one of these
     * names is written with {@code __} ({@link #own}); this is {@code AikenDeclarations.RESERVED} (derived there from the validator's
     * imports and the library types, #262 C316), exactly (AikenReservedTypesTest).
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
            // #262 V1000: the validator's other unqualified stdlib imports (the processor's AikenValidatorGenerator.IMPORTS)
            "Certificate", "Publishing", "Voting", "Proposing", "Withdrawing",
            // the support library
            "Ctx", "Payout", "Funds", "Send", "Deposit", "DepositClaim", "ForeignInstance",
            // the validator's wire types and their mint constructors (ADR-0026 D3)
            "Lifecycle", "Calls", "Holding", "Intent", "Link", "CreateInstance", "BurnInstance",
            // #262 C316: the stdlib types the generated Aiken names through another type (Address's PaymentCredential,
            // Credential's VerificationKeyHash and ScriptHash), and the rest of the processor's derived set (its other
            // unqualified imports and the library types' Aiken names; the checker refuses these as declared names too)
            "VerificationKeyHash", "ScriptHash", "PaymentCredential", "ScriptContext", "MerkleMap", "GovernanceActionId", "Vote",
            "Voter", "TxCert", "ProposalProcedure", "GovernanceAction", "Delegatee", "DRep", "ProtocolVersion", "Rational",
            "Constitution");
    // r27: the result records (Outcome, Received, Settled, Stepped, Created, Exchanged) are not here. The Aiken result records
    // are the Java lowering's, of the same names in the contract's class, so a declared type of one of those names beside the
    // generated record does not compile in Java either; and the generated record keeps its name (the processor's I1 pairs it
    // with the Java class of that name).

    private static final Pattern CAMEL = Pattern.compile("[a-z][a-z0-9]*([A-Z][a-z0-9]*)*");
    private static final Pattern PASCAL = Pattern.compile("[A-Z][a-z0-9]*([A-Z][a-z0-9]*)*");

    private final Ir.Program p;
    /** The methods' and the fns' names in the transitions module ({@code .jsc} name -> Aiken name): two namespaces. */
    private final Map<String, String> methods = new LinkedHashMap<>(), functions = new LinkedHashMap<>();
    /** Every top-level function name of the transitions module, as Aiken writes it. */
    private final Set<String> functionNames = new HashSet<>();
    /** Whether a library's fn is being written: its locals then need not avoid the importer's names (see {@link #local}). */
    private boolean inLibraryFn;

    /** Names {@code p}'s methods and fns, and checks its type names (a reserved one is renamed, {@link #own}). */
    AikenNames(Ir.Program p) {
        this.p = p;
        for (Ir.Method m : p.methods()) function(methods, m.name(), value(m.name()), m.pos());
        for (Ir.Fn f : p.fns()) function(functions, f.name(), value(f.name()), f.pos());
        // M4 (r27, F44): a .jsc library's fns are written into the contract's transitions module under a name derived from
        // the library's fqcn ({@link #libraryFn}), which no name of the importer can take: a library fn named like one of
        // the importer's methods (which JuLC builds: the two are members of two classes) is no clash. A build's fns share
        // one namespace (the checker's JSC0709), so the .jsc name still finds the fn. A refusal of one of a library's names
        // is the library's, placed by the gate at the importer's import of that library (F45 on ADR r26).
        for (Ir.Library l : p.libraries()) {
            inLibrary(l, () -> { for (Ir.Fn f : l.fns()) function(functions, f.name(), libraryFn(l.qualified(), f.name()), f.pos()); });
        }
        if (p.state() != null) type(p.state().name(), p.state().pos());
        for (Ir.RecordType r : p.records().values()) type(r.name(), r.pos());
        for (Ir.EnumType e : p.enums().values()) {
            type(e.name(), e.pos());
            for (Ir.RecordType v : e.variants().values()) type(v.name(), v.pos() != null ? v.pos() : e.pos());
        }
        for (Ir.Library l : p.libraries()) {
            inLibrary(l, () -> {
                for (Ir.RecordType r : l.records().values()) type(r.name(), r.pos());
                for (Ir.EnumType e : l.enums().values()) {
                    type(e.name(), e.pos());
                    for (Ir.RecordType v : e.variants().values()) type(v.name(), v.pos() != null ? v.pos() : e.pos());
                }
            });
        }
        modulePath(p.pkg(), p.name());
    }

    /** Runs {@code names}, {@code l}'s: a refusal there is the library's ({@link AikenGate.InLibrary}). */
    private static void inLibrary(Ir.Library l, Runnable names) {
        try {
            names.run();
        } catch (org.julclang.state.dsl.JscException e) {
            throw new AikenGate.InLibrary(l, e);
        }
    }

    private void function(Map<String, String> into, String name, String a, Pos pos) {
        // The checker keeps a contract's method and fn names apart (JSC0202) and a build's fns unique (JSC0709), and a
        // library fn's name is namespaced, so this is a defence only.
        if (into.containsKey(name) || !functionNames.add(a)) {
            throw AikenGate.name(pos, "a method and a fn both named '" + name + "' are", "Aiken has one namespace for both; rename one");
        }
        into.put(name, a);
    }

    /**
     * A library fn's Aiken name: {@code lib__}, the library's fqcn ({@code org.julclang.state.examples.dsl.Fees}) with
     * each dot as {@code _} and each capital as {@code _} and its lower case, {@code __}, and the fn's value name
     * ({@code lib__org_julclang_state_examples_dsl__fees__fee}). Deterministic and independent of the importer, so a
     * library's block is the same text in every importer (F47). No other name of the transitions module has the form:
     * a method's, a contract fn's or a local's ({@link #value}) has no {@code __}, and the emitter's own names start
     * {@code j__}, or end in a {@code __} suffix of their own ({@code check__}, {@code dec__}, …), never {@code lib__}.
     */
    static String libraryFn(String fqcn, String fnName) {
        var out = new StringBuilder("lib__");
        for (int i = 0; i < fqcn.length(); i++) {
            char c = fqcn.charAt(i);
            if (c == '.') out.append('_');
            else if (c >= 'A' && c <= 'Z') out.append('_').append(Character.toLowerCase(c));
            else if ((c >= 'a' && c <= 'z') || (c >= '0' && c <= '9') || c == '_') out.append(c);
            else out.append(String.format(java.util.Locale.ROOT, "x%04x", (int) c));
        }
        return out.append("__").append(value(fnName)).toString();
    }

    /** While {@code body} writes a library's fn ({@link #local}'s rule for its locals). */
    void inLibraryFn(Runnable body) {
        boolean was = inLibraryFn;
        inLibraryFn = true;
        try {
            body.run();
        } finally {
            inLibraryFn = was;
        }
    }

    /**
     * A type, enum or variant name, as Aiken writes it ({@link #own}). The checker already refuses a name that does not start
     * with a capital (JSC0205) or holds an underscore (JSC0206): these refusals are a defence only.
     */
    static String type(String name, Pos pos) {
        if (!Character.isUpperCase(name.charAt(0))) {
            throw AikenGate.name(pos, "the type name '" + name + "' is", "an Aiken type name starts with a capital; rename it");
        }
        // M2: the generated Aiken names an imported contract's types C_T (Tips_State) and the decoded deposits Deposit_T,
        // so a declared name with an underscore could meet one of them.
        if (name.indexOf('_') >= 0) {
            throw AikenGate.name(pos, "the type name '" + name + "' (an underscore) is", "the generated Aiken names other contracts' types"
                    + " C_T; rename it");
        }
        return own(name);
    }

    /**
     * A declared type's, enum's or variant's Aiken name (r27, the coordinator's decision on M4b): its own name, or, for one
     * the generated Aiken keeps for itself ({@link #RESERVED_TYPES}: {@code Payout}, {@code Ordering}, {@code Input}, …), that
     * name and {@code __} ({@code Payout__}). No declared name has an underscore (JSC0206), and the generated names with one
     * ({@code C_T}, {@code Deposit_T}) never end in one, so the renamed name is no other's. Only the name changes: an
     * Aiken type's data is its constructor's index and fields, so the wire is the same (I1 pairs the names by this rule,
     * {@code AikenBindingReader.ownTypeName}). The same holds for a name the processor's validator gives one of the
     * program's redeemer constructors ({@link #generatedCtors}: a type {@code CallBump} beside an action {@code bump}),
     * while the program is lowered ({@link #forProgram}).
     */
    static String own(String name) {
        if (LIBRARY_NAMES.get().contains(name)) return ownLibrary(name);
        return RESERVED_TYPES.contains(name) || GENERATED.get().contains(name) ? name + "__" : name;
    }

    /**
     * A .jsc library's type, enum or variant's Aiken name (#262 C303): the same in every importer, so the library's block
     * is the same text wherever it is inlined. A reserved name, or any name of the generated constructors' shape
     * ({@code Call<V>} or {@code Init<V>}, {@link #GENERATED_SHAPE}: one an importer's action or owned init could take), is
     * written with {@code __}, whatever the importer declares. The processor applies the same rule
     * ({@code AikenBindingReader.ownLibraryTypeName}).
     */
    static String ownLibrary(String name) {
        return RESERVED_TYPES.contains(name) || GENERATED_SHAPE.matcher(name).matches() ? name + "__" : name;
    }

    /** The shape of the generated redeemer constructors a declared name can have: {@code Call<V>}, {@code Init<V>}. */
    static final Pattern GENERATED_SHAPE = Pattern.compile("(Call|Init)[A-Z][A-Za-z0-9]*");

    /** The types, enums and variants of the libraries the program being lowered imports ({@link #forProgram}). */
    private static final ThreadLocal<Set<String>> LIBRARY_NAMES = ThreadLocal.withInitial(Set::of);

    /** The redeemer constructor names of the program being lowered ({@link #forProgram}); empty outside a lowering. */
    private static final ThreadLocal<Set<String>> GENERATED = ThreadLocal.withInitial(Set::of);

    /** {@code body}, run with {@code p}'s redeemer constructor names in force for {@link #own} (on this thread only). */
    static <T> T forProgram(Ir.Program p, java.util.function.Supplier<T> body) {
        Set<String> before = GENERATED.get(), libBefore = LIBRARY_NAMES.get();
        GENERATED.set(generatedCtors(p));
        var lib = new TreeSet<String>();
        for (Ir.Library l : p.libraries()) {
            lib.addAll(l.records().keySet());
            for (Ir.EnumType e : l.enums().values()) {
                lib.add(e.name());
                lib.addAll(e.variants().keySet());
            }
        }
        LIBRARY_NAMES.set(Set.copyOf(lib));
        try {
            return body.get();
        } finally {
            GENERATED.set(before);
            LIBRARY_NAMES.set(libBefore);
        }
    }

    /**
     * The names the processor's Aiken validator gives {@code p}'s redeemer constructors (AikenValidatorGenerator's
     * {@code ctor} and {@code initCtor}, from ContractReader's variant: the method's name, capitalised; {@code Adopt} for a
     * migrating init; {@code Insert_<m>} for a keyed type's init): {@code Call<Variant>} for an action or destroy (owned
     * or not) and a migrating init, {@code Init<Variant>} for an owned init. Names with an underscore are left out: no
     * declared name has one. The processor derives the same set from its IR ({@code AikenBindingReader.generatedCtors}).
     */
    static Set<String> generatedCtors(Ir.Program p) {
        var out = new TreeSet<String>();
        for (Ir.Method m : p.methods()) {
            String variant = Character.toUpperCase(m.name().charAt(0)) + m.name().substring(1);
            String ctor = switch (m.kind()) {
                case ACTION, DESTROY, OWNED_ACTION, OWNED_DESTROY -> "Call" + variant;
                case MIGRATE -> "CallAdopt";
                case OWNED_INIT -> m.owned() != null && p.keyedOf(m.owned().on()) != null ? null : "Init" + variant;
                case INIT, VIEW, WITHDRAW, CERTIFY, VOTE, PROPOSE -> null;
            };
            if (ctor != null && ctor.indexOf('_') < 0) out.add(ctor);
        }
        return Set.copyOf(out);
    }

    /**
     * The Aiken name of a type the program names: its own as {@link #own}; another contract's ({@code Tips.State},
     * M2c) {@code Tips_State}.
     */
    static String typeName(String name) {
        return name.indexOf('.') >= 0 ? name.replace('.', '_') : own(name);
    }

    /** A fn's name in the transitions module (the contract's, or a library's: {@link #libraryFn}). */
    String fn(String jscName) {
        String a = functions.get(jscName);
        if (a == null) throw new IllegalStateException("no function " + jscName);
        return a;
    }

    /** A method's name in the transitions module. */
    String method(String jscName) {
        String a = methods.get(jscName);
        if (a == null) throw new IllegalStateException("no method " + jscName);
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
        // A local never shadows a function the code around it may call. A library fn's body calls only library fns (each
        // a lib__ name, which no local takes) and the emitter's helpers, never the importer's methods or fns: there a local
        // keeps its value name whatever the importer declares, so the block does not depend on the importer (F47).
        if (!inLibraryFn && functionNames.contains(v)) v = hex(jscName);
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
