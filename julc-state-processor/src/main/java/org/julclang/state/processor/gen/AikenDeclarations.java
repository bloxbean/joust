package org.julclang.state.processor.gen;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * The types an Aiken module declares, with their constructors and fields in declaration order: {@code type X { a: T, ... }}
 * (a record: one constructor named {@code X}) and each {@code C { a: T, ... }}, {@code C(T)} or {@code C} of a
 * {@code type X { C { ... } D }} (an enum), {@code pub} and {@code opaque} or not. It reads the dsl's {@code types.ak}
 * (ADR-0026 D3a) so that the binding's {@code fields} and the Java records can be compared with what the module really
 * declares, field by field and in order (review V2 on #238: a swapped declaration passed every other static check, and
 * a read state is in no blueprint for the wire check to see).
 *
 * <p>The source is tokenized first (review F4 on #238 r2): comments and string literals ({@code "…"}, {@code @"…"},
 * {@code #"…"}) are dropped, so text inside them never reads as a declaration; only declarations at the top level count;
 * a type or constructor declared twice is refused. A type alias ({@code type A = B}) is refused (review R1 on #238 r4: a
 * local alias may shadow the prelude's {@code List}); the dsl writes only records and enums. {@link #verifyModule} checks
 * the rest of a generated types module: nothing but {@code use} lines of the library types and type declarations at its
 * top level, and no declaration of a name the generated Aiken takes from the prelude, the stdlib or the support library.
 */
public final class AikenDeclarations {

    private AikenDeclarations() {
    }

    /** A declared field: its Aiken name and its type, written without spaces. */
    public record Decl(String name, String type) {
        @Override
        public String toString() {
            return name + ": " + type;
        }
    }

    /** A constructor: its name and its fields (none for {@code C}; those of a positional {@code C(T)} are named ""). */
    public record Ctor(String name, List<Decl> fields) {}

    /** A declared type: its name and its constructors in order (a record: one, named as the type). */
    public record TypeDecl(String name, List<Ctor> ctors) {
        /** Whether it is written as a record: one constructor of the type's own name. */
        public boolean record() {
            return ctors.size() == 1 && ctors.get(0).name().equals(name);
        }
    }

    /** Every record constructor of {@code source}: the record's name (or the enum constructor's) to its fields. */
    public static Map<String, List<Decl>> parse(String source) {
        var out = new LinkedHashMap<String, List<Decl>>();
        for (TypeDecl t : types(source).values()) {
            for (Ctor c : t.ctors()) {
                if (out.put(c.name(), c.fields()) != null) throw new IllegalArgumentException("the constructor " + c.name() + " is declared twice");
            }
        }
        return out;
    }

    /** Every type {@code source} declares at its top level, by name, in declaration order. */
    public static Map<String, TypeDecl> types(String source) {
        String s = clean(source);
        var out = new LinkedHashMap<String, TypeDecl>();
        int depth = 0;
        int i = 0;
        while (i < s.length()) {
            char ch = s.charAt(i);
            if (ch == '{' || ch == '(' || ch == '[') {
                depth++;
                i++;
                continue;
            }
            if (ch == '}' || ch == ')' || ch == ']') {
                depth--;
                if (depth < 0) throw new IllegalArgumentException("an unbalanced " + ch);
                i++;
                continue;
            }
            if (!Character.isLetter(ch) && ch != '_') {
                i++;
                continue;
            }
            int start = i;
            while (i < s.length() && (Character.isLetterOrDigit(s.charAt(i)) || s.charAt(i) == '_')) i++;
            String word = s.substring(start, i);
            if (depth != 0 || !word.equals("type")) continue;
            // `type Name<generics> {` or `type Name<generics> = …`
            int j = skipSpace(s, i);
            int nameStart = j;
            while (j < s.length() && (Character.isLetterOrDigit(s.charAt(j)) || s.charAt(j) == '_')) j++;
            String name = s.substring(nameStart, j);
            if (name.isEmpty()) throw new IllegalArgumentException("a type without a name");
            j = skipSpace(s, j);
            if (j < s.length() && s.charAt(j) == '<') j = skipSpace(s, close(s, j, '<', '>') + 1);
            if (j < s.length() && s.charAt(j) == '=') {
                throw new IllegalArgumentException("the type alias " + name + " (the dsl writes only records and enums; an alias may shadow"
                        + " a prelude type)");
            }
            if (j >= s.length() || s.charAt(j) != '{') throw new IllegalArgumentException("the type " + name + " has no body");
            int end = close(s, j, '{', '}');
            String body = s.substring(j + 1, end).trim();
            List<Ctor> ctors = !body.isEmpty() && Character.isLowerCase(body.charAt(0))
                    ? List.of(new Ctor(name, fields(body)))
                    : constructors(body);
            if (out.put(name, new TypeDecl(name, ctors)) != null) throw new IllegalArgumentException("the type " + name + " is declared twice");
            i = end + 1;
        }
        if (depth != 0) throw new IllegalArgumentException("an unclosed bracket");
        return out;
    }

    // IMPORTS first: RESERVED is derived from it (static initialisation order).
    /**
     * The modules a validator may import and, for each, the names it imports unqualified when the code names them
     * (AikenValidatorGenerator.imports). A declared type or constructor of one of these names would meet the import in the validator
     * module, so each is in {@link #RESERVED} (written {@code X__}) or refused by the checker
     * (#262 V1000: AikenReservedTypesTest checks every one).
     */
    public static final Map<String, List<String>> IMPORTS;

    static {
        var m = new LinkedHashMap<String, List<String>>();
        m.put("aiken/builtin", List.of());
        m.put("aiken/collection/list", List.of());
        m.put("aiken/collection/pairs", List.of());
        m.put("aiken/crypto", List.of());
        m.put("cardano/address", List.of("Address", "Credential", "Script"));
        m.put("cardano/assets", List.of("PolicyId"));
        m.put("cardano/certificate", List.of("Certificate"));
        m.put("cardano/governance", List.of("GovernanceActionId", "Vote", "Voter"));
        m.put("cardano/script_context", List.of("Proposing", "Publishing", "ScriptContext", "Voting", "Withdrawing"));
        m.put("cardano/transaction", List.of("InlineDatum", "Input", "Output", "OutputReference", "Transaction"));
        m.put("joust/auth", List.of());
        m.put("joust/bigmap", List.of("MerkleMap"));
        m.put("joust/context", List.of("Ctx"));
        m.put("joust/debug", List.of());
        m.put("joust/effects", List.of());
        m.put("joust/funds", List.of("Deposit", "DepositClaim", "Funds", "Send"));
        m.put("joust/instance", List.of());
        m.put("joust/intents", List.of());
        m.put("joust/keyed", List.of());
        m.put("joust/ledger", List.of("TxCert", "ProposalProcedure"));
        m.put("joust/objects", List.of());
        m.put("joust/payout", List.of("Payout"));
        m.put("joust/purposes", List.of());
        m.put("joust/reads", List.of());
        m.put("joust/value", List.of("Value"));
        IMPORTS = java.util.Collections.unmodifiableMap(m);
    }

    /**
     * The names a generated types module may never declare (review R1 on #238 r4): the prelude's types and constructors,
     * the stdlib's and the support library's types the generated Aiken names, and the validator's own wire types. The dsl
     * writes a {@code .jsc} type of one of these names with {@code __} (r27; AikenNames.RESERVED_TYPES, the same set;
     * {@link AikenBindingReader#AIKEN_RESERVED_TYPES}).
     *
     * <p>#262 C316: derived, not kept by hand: {@link #BASE} (the prelude, the stdlib types the generated Aiken names
     * qualified or through another type, the wire types), every name {@link #IMPORTS} imports unqualified, and every
     * library type's Aiken name a binding may import from its module ({@link org.julclang.state.aiken.LibraryTypes}).
     */
    public static final java.util.Set<String> RESERVED;

    /** The names of {@link #RESERVED} no import list holds. */
    public static final java.util.Set<String> BASE = java.util.Set.of(
            // prelude
            "Int", "Bool", "ByteArray", "String", "Data", "List", "Option", "Some", "None", "Void", "Never", "Ordering", "Less",
            "Equal", "Greater", "True", "False", "Pair", "Pairs", "Fuzzer", "PRNG", "Seeded", "Replayed",
            // stdlib types the generated Aiken names (qualified, or as another type's field: Address's PaymentCredential,
            // Credential's VerificationKeyHash and ScriptHash, which AikenWireCheck synthesizes by name, #262 C316)
            "Value", "AssetName", "VerificationKey", "VerificationKeyHash", "ScriptHash", "PaymentCredential", "Datum", "NoDatum",
            "DatumHash", "Interval", "IntervalBound", "IntervalBoundType", "Finite", "PositiveInfinity", "NegativeInfinity",
            "ScriptPurpose", "Redeemer", "Hash", "Lovelace", "ValidityRange", "StakeCredential", "Referenced", "Inline",
            "Pointer", "Dict",
            // the validator's wire types and their mint constructors (ADR-0026 D3)
            "Lifecycle", "Calls", "Holding", "Intent", "Link", "CreateInstance", "BurnInstance");

    static {
        var all = new java.util.TreeSet<String>(BASE);
        IMPORTS.values().forEach(all::addAll);
        for (var t : org.julclang.state.aiken.LibraryTypes.all()) all.add(t.aiken());
        RESERVED = java.util.Collections.unmodifiableSet(all);
    }

    /**
     * Checks a generated types module as a whole (review R1 on #238 r4): at its top level only {@code use} lines and type
     * declarations ({@code pub type}); each {@code use} names a module of {@code uses} and, in braces, only names that module
     * offers ({@code use m.{A, B}}, no {@code as}); no type or constructor is declared under a {@link #RESERVED} name (no
     * alias, by {@link #types}). Throws IllegalArgumentException.
     */
    public static void verifyModule(String source, Map<String, java.util.Set<String>> uses) {
        for (TypeDecl t : types(source).values()) {
            if (RESERVED.contains(t.name())) throw new IllegalArgumentException("it declares the type " + t.name() + ", which shadows the one the generated Aiken uses");
            for (Ctor c : t.ctors()) {
                if (RESERVED.contains(c.name())) throw new IllegalArgumentException("it declares the constructor " + c.name() + ", which shadows the one the generated Aiken uses");
            }
        }
        String s = clean(source);
        int depth = 0;
        int i = 0;
        boolean afterType = false;
        while (i < s.length()) {
            char ch = s.charAt(i);
            if (ch == '{' || ch == '(' || ch == '[' || ch == '<') depth++;
            if (ch == '}' || ch == ')' || ch == ']' || ch == '>') depth--;
            if (!Character.isLetter(ch) && ch != '_') {
                if (depth == 0 && !Character.isWhitespace(ch) && "{}()[]<>".indexOf(ch) < 0) {
                    throw new IllegalArgumentException("an unexpected " + ch + " at its top level");
                }
                i++;
                continue;
            }
            int start = i;
            while (i < s.length() && (Character.isLetterOrDigit(s.charAt(i)) || s.charAt(i) == '_')) i++;
            if (depth != 0) continue;
            String word = s.substring(start, i);
            if (afterType) {   // the type's name; its generics and body are skipped by depth
                afterType = false;
                continue;
            }
            switch (word) {
                case "pub" -> { }
                case "type" -> afterType = true;
                case "use" -> i = use(s, i, uses);
                default -> throw new IllegalArgumentException("an unexpected " + word + " at its top level (only use lines and type declarations)");
            }
        }
    }

    /** Reads {@code use path.{A, B}} from {@code i} (after {@code use}); returns where it ends. */
    private static int use(String s, int i, Map<String, java.util.Set<String>> uses) {
        int j = skipSpace(s, i);
        int start = j;
        while (j < s.length() && (Character.isLetterOrDigit(s.charAt(j)) || s.charAt(j) == '_' || s.charAt(j) == '/')) j++;
        String module = s.substring(start, j);
        var offered = uses.get(module);
        if (offered == null) throw new IllegalArgumentException("it imports " + (module.isEmpty() ? "nothing" : module) + ", which is not a library module of its types");
        if (j + 1 >= s.length() || s.charAt(j) != '.' || s.charAt(j + 1) != '{') throw new IllegalArgumentException("it imports " + module + " without a list of names");
        int end = close(s, j + 1, '{', '}');
        for (String n : split(s.substring(j + 2, end))) {
            if (!offered.contains(n)) throw new IllegalArgumentException("it imports " + n + " from " + module + ", which offers only " + new java.util.TreeSet<>(offered));
        }
        return end + 1;
    }

    private static List<Ctor> constructors(String body) {
        var out = new ArrayList<Ctor>();
        int i = 0;
        while (i < body.length()) {
            while (i < body.length() && Character.isWhitespace(body.charAt(i))) i++;
            if (i >= body.length()) break;
            int start = i;
            while (i < body.length() && (Character.isLetterOrDigit(body.charAt(i)) || body.charAt(i) == '_')) i++;
            if (start == i) throw new IllegalArgumentException("an unexpected " + body.charAt(i) + " among constructors");
            String ctor = body.substring(start, i);
            if (!Character.isUpperCase(ctor.charAt(0))) throw new IllegalArgumentException("a constructor " + ctor + " not in PascalCase");
            int j = skipSpace(body, i);
            if (j < body.length() && body.charAt(j) == '{') {
                int end = close(body, j, '{', '}');
                out.add(new Ctor(ctor, fields(body.substring(j + 1, end))));
                i = end + 1;
            } else if (j < body.length() && body.charAt(j) == '(') {
                int end = close(body, j, '(', ')');
                var fs = new ArrayList<Decl>();
                for (String t : split(body.substring(j + 1, end))) fs.add(new Decl("", t.replaceAll("\\s+", "")));
                out.add(new Ctor(ctor, fs));
                i = end + 1;
            } else {
                out.add(new Ctor(ctor, List.of()));
                i = j;
            }
        }
        return out;
    }

    private static List<Decl> fields(String body) {
        var out = new ArrayList<Decl>();
        for (String f : split(body)) {
            int colon = f.indexOf(':');
            if (colon < 0) throw new IllegalArgumentException("a field without a type: " + f);
            out.add(new Decl(f.substring(0, colon).trim(), f.substring(colon + 1).replaceAll("\\s+", "")));
        }
        return out;
    }

    /** The comma-separated parts of {@code body} at its own level, trimmed, empty ones (a trailing comma) dropped. */
    private static List<String> split(String body) {
        var out = new ArrayList<String>();
        int depth = 0, start = 0;
        for (int i = 0; i <= body.length(); i++) {
            char ch = i < body.length() ? body.charAt(i) : ',';
            if (ch == '<' || ch == '(' || ch == '{' || ch == '[') depth++;
            if (ch == '>' || ch == ')' || ch == '}' || ch == ']') depth--;
            if (ch == ',' && depth == 0) {
                String f = body.substring(start, i).trim();
                start = i + 1;
                if (!f.isEmpty()) out.add(f);
            }
        }
        return out;
    }

    private static int skipSpace(String s, int i) {
        while (i < s.length() && Character.isWhitespace(s.charAt(i))) i++;
        return i;
    }

    private static int close(String s, int open, char o, char c) {
        int depth = 0;
        for (int i = open; i < s.length(); i++) {
            if (s.charAt(i) == o) depth++;
            if (s.charAt(i) == c && --depth == 0) return i;
        }
        throw new IllegalArgumentException("an unclosed " + o);
    }

    /** The source without comments, and with every string literal emptied ({@code ""}). */
    static String clean(String s) {
        var b = new StringBuilder(s.length());
        int i = 0;
        while (i < s.length()) {
            char ch = s.charAt(i);
            if (ch == '/' && i + 1 < s.length() && s.charAt(i + 1) == '/') {
                while (i < s.length() && s.charAt(i) != '\n') i++;
                continue;
            }
            if (ch == '"') {
                i++;
                while (i < s.length() && s.charAt(i) != '"') {
                    if (s.charAt(i) == '\\') i++;
                    i++;
                }
                if (i >= s.length()) throw new IllegalArgumentException("an unterminated string");
                i++;
                b.append("\"\"");
                continue;
            }
            b.append(ch);
            i++;
        }
        return b.toString();
    }
}
