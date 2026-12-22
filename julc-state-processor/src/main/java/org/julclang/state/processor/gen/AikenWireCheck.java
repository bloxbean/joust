package org.julclang.state.processor.gen;

import org.julclang.state.aiken.AikenException;
import org.julclang.state.aiken.Blueprint;
import org.julclang.state.aiken.Json;

import java.math.BigInteger;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * The static wire check of the Aiken backend (ADR-0026 I1, D10; reviews C1, C11, C12). From the three roots (the mint
 * redeemer, the spend redeemer, the state), it walks the JOUST description's schema (the Java types, as the off-chain
 * code encodes them) and Aiken's blueprint ({@code plutus.json}) <b>together</b>, through records, enums, {@code Option},
 * {@code Bool}, lists and maps, and at every node requires:
 * <ul>
 *   <li>a supported form on both sides (review C19: integer, bytes, a list, a map, a sum of constructors with explicit
 *       integer indices 0..n-1 and {@code fields} lists, or unconstrained {@code Data}; any other key or form is refused);</li>
 *   <li>the kind decided by the description (review C17): a named type through the mapping below, else the built-ins
 *       {@code Bool} and {@code Option} by their exact shape (never by constructor titles alone), lists, maps, integers,
 *       bytes and {@code Data}, with the blueprint's node of the same kind;</li>
 *   <li>for a contract record: the Aiken type the dsl derives from its Java name (its own name; the state's is
 *       {@code State}; review N1 on #238 r3), which the binding must map it to, at the blueprint key of that type in the
 *       contract's types module; a complete {@code fields} entry; the same arity; and at every position the Java component
 *       (the description's field title), the binding's Aiken field and the blueprint's field title in agreement, the
 *       binding's declared field type equal to the blueprint's, and the two field schemas checked in turn;</li>
 *   <li>for a contract enum: for every variant, Java's permits order (the description's index) = the binding's tag = the
 *       blueprint's constructor index, with the constructor name derived from Java's variant there (the binding's must be
 *       the same), no tag missing, duplicated or out of
 *       range, and each variant's fields checked as a record's;</li>
 *   <li>for the validator's own types ({@code Lifecycle}, {@code Calls}) and the library types ({@code Ctx},
 *       {@code TxOutRef}, {@code Payout}): their fixed Java-to-Aiken names, field by field.</li>
 * </ul>
 * A missing or incomplete mapping in the binding is refused as JSC1405; a disagreement between the binding, the
 * description and the blueprint is a JOUST bug (IllegalStateException, "ADR-0026 I1"). Nothing is skipped.
 */
public final class AikenWireCheck {

    /** A field of a validator-owned constructor: its Java name, Aiken label and declared Aiken type. */
    public record OwnedField(String java, String aiken, String type) {}

    /** A constructor of a validator-owned type ({@code Lifecycle}, {@code Calls}): Java and Aiken names, fields in order. */
    public record OwnedCtor(String java, String aiken, List<OwnedField> fields) {}

    /** A binding problem (JSC1405). */
    static final String BINDING = "JSC1405";

    private static final String REF = "#/definitions/";
    private static final java.util.regex.Pattern TOKEN = java.util.regex.Pattern.compile("(?:[^/~]|~[01])+");
    private static final Set<String> ANNOTATIONS = Set.of("title", "description");
    private static final Set<String> REFERENCE = Set.of("$ref", "title", "description");
    private static final Set<String> SCALAR = Set.of("dataType", "title", "description");
    private static final Set<String> LIST = Set.of("dataType", "items", "title", "description");
    private static final Set<String> MAP = Set.of("dataType", "keys", "values", "title", "description");
    private static final Set<String> SUM = Set.of("anyOf", "title", "description");
    private static final Set<String> CONSTRUCTOR = Set.of("dataType", "index", "fields", "title", "description");

    /**
     * A library type: its blueprint keys and constructors (Java, Aiken names; fields, Java and Aiken, in order). A type
     * has more than one key where the stdlib aliases it: a ledger Credential is {@code cardano/address/Credential}, or
     * {@code cardano/address/PaymentCredential} as an address's payment part (the same constructors).
     */
    private record Library(Set<String> keys, List<OwnedCtor> ctors) {
        Library(String key, List<OwnedCtor> ctors) {
            this(Set.of(key), ctors);
        }

        Library(String key, String java, String aiken, List<OwnedField> fields) {
            this(Set.of(key), List.of(new OwnedCtor(java, aiken, fields)));
        }
    }

    private static final Map<String, Library> LIBRARY = Map.of(
            "org.julclang.state.api.Ctx", new Library("joust/context/Ctx", "Ctx", "Ctx", List.of(
                    new OwnedField("caller", "caller", "ByteArray"), new OwnedField("received", "received", "Int"),
                    new OwnedField("balance", "balance", "Int"), new OwnedField("validFrom", "valid_from", "Int"),
                    new OwnedField("validTo", "valid_to", "Int"))),
            "org.julclang.ledger.TxOutRef", new Library("cardano/transaction/OutputReference", "TxOutRef", "OutputReference", List.of(
                    new OwnedField("txId", "transaction_id", null), new OwnedField("index", "output_index", "Int"))),
            "org.julclang.state.api.Payout", new Library("joust/payout/Payout", "Payout", "Payout", List.of(
                    new OwnedField("to", "to", "ByteArray"), new OwnedField("lovelace", "lovelace", "Int"))),
            // ADR-0011 D2: an instance of another JOUST contract (@Reads), joust/funds in the support library.
            "org.julclang.state.api.ForeignInstance", new Library("joust/funds/ForeignInstance", "ForeignInstance", "ForeignInstance",
                    List.of(new OwnedField("policy", "policy", "ByteArray"), new OwnedField("instance", "instance", "ByteArray"))),
            // A ledger credential (@AuthorizedBy, params): the stdlib's, whose constructors' fields are positional (untitled).
            "org.julclang.ledger.Credential", new Library(Set.of("cardano/address/Credential", "cardano/address/PaymentCredential"), List.of(
                    new OwnedCtor("PubKeyCredential", "VerificationKey", List.of(new OwnedField("hash", "", null))),
                    new OwnedCtor("ScriptCredential", "Script", List.of(new OwnedField("hash", "", null))))),
            // A ledger address (ADR-0026 M2: params, state, arguments): the stdlib's Address, its stake part an Option.
            "org.julclang.ledger.Address", new Library("cardano/address/Address", "Address", "Address", List.of(
                    new OwnedField("credential", "payment_credential", null), new OwnedField("stakingCredential", "stake_credential", null))),
            // ADR-0026 M4: a BigMap's on-chain form (ADR-0002), joust/bigmap; its reads and writes are the one Data exception
            // (DATA_ITEMS below).
            "org.julclang.state.api.MerkleMap", new Library("joust/bigmap/MerkleMap", "MerkleMap", "MerkleMap", List.of(
                    new OwnedField("root", "root", "ByteArray"), new OwnedField("reads", "reads", "List<Data>"),
                    new OwnedField("writes", "writes", "List<Data>"))),
            "org.julclang.ledger.StakingCredential", new Library("cardano/address/StakeCredential", List.of(
                    new OwnedCtor("StakingHash", "Inline", List.of(new OwnedField("credential", "", null))),
                    new OwnedCtor("StakingPtr", "Pointer", List.of(new OwnedField("slot", "slot_number", "Int"),
                            new OwnedField("txIndex", "transaction_index", "Int"), new OwnedField("certIndex", "certificate_index", "Int"))))));

    /**
     * The one place where a description node that is not {@code Data} may meet unconstrained {@code Data} in the blueprint
     * (ADR-0026 M4, I1; JuLC reads these lazily, so joust/bigmap keeps them undecoded and never refuses more): the items of
     * the library type MerkleMap's {@code reads} and {@code writes} lists, which must be {@code List<Data>} in Aiken and, in
     * the description, lists of exactly the library MapEntry {@code (key: bytes, present: Bool, value: bytes)}, so the datum
     * bytes are the same on both sides. Any other field typed {@code Data} in Aiken and not {@code Data} in the description is
     * refused, as before.
     */
    public static final String MERKLE_MAP = "org.julclang.state.api.MerkleMap";
    public static final String MAP_ENTRY = "org.julclang.state.api.MapEntry";
    private static final Set<String> DATA_ITEMS = Set.of("reads", "writes");

    private final AikenBindingReader.Binding binding;
    private final String validatorModule;
    private final Map<String, Object> descDefs;
    private final Map<String, Object> bpDefs;
    private final String javaPackage;
    private final Map<String, List<OwnedCtor>> owned = new LinkedHashMap<>();
    private final Map<Object, Map<Object, Set<String>>> visited = new IdentityHashMap<>();
    /** The description key of the state record (the spend datum's), whose Aiken type is State whatever its Java name. */
    private String stateJavaKey;
    /** The validator's redeemer constructor names, which a declared type of the same name gives way to (r28). */
    private Set<String> generatedCtors = Set.of();

    private AikenWireCheck(AikenBindingReader.Binding binding, String validatorModule, Map<String, Object> descDefs,
                           Map<String, Object> bpDefs) {
        this.binding = binding;
        this.validatorModule = validatorModule;
        this.descDefs = descDefs;
        // Mutable: an owned record the blueprint omits is added from the checked declarations (declared(), #262 C302).
        this.bpDefs = new LinkedHashMap<>(bpDefs);
        String fqcn = binding.contract();
        this.javaPackage = fqcn.contains(".") ? fqcn.substring(0, fqcn.lastIndexOf('.') + 1) : "";
    }

    /**
     * Checks the validator {@code validator} ({@code <module>.<name>}) of {@code blueprint} against the description
     * {@code descriptionJson} (validators titled {@code <Name>Validator.mint} and {@code .spend}), the binding, and the
     * validator-owned constructors the generator declared ({@link AikenValidatorGenerator.Output}): {@code Lifecycle},
     * {@code Calls} and the other own types ({@code types}: ADR-0004's {@code Intent}, {@code IntentCall}). Every caller
     * passes all three (#253 C128: no overload that would default {@code types} to none), and the generator's redeemer
     * constructor names ({@code generatedCtors}, by which the declared types' Aiken names are derived).
     */
    @SuppressWarnings("unchecked")
    public static void check(Blueprint blueprint, String validator, String descriptionJson, AikenBindingReader.Binding binding,
                             List<OwnedCtor> lifecycle, List<OwnedCtor> calls, Map<String, List<OwnedCtor>> types,
                             Set<String> generatedCtors) {
        Map<String, Object> desc = Json.object(descriptionJson);
        var w = new AikenWireCheck(binding, validator.substring(0, validator.indexOf('.')),
                (Map<String, Object>) desc.getOrDefault("definitions", Map.of()), blueprint.definitions());
        w.generatedCtors = Set.copyOf(generatedCtors);
        w.owned.put("Lifecycle", lifecycle);
        w.owned.put("Calls", calls);
        types.forEach(w.owned::put);
        var descHandlers = new LinkedHashMap<String, Map<String, Object>>();
        for (Object o : (List<Object>) desc.get("validators")) {
            var v = (Map<String, Object>) o;
            String title = (String) v.get("title");
            // One entry per handler (review C8 on #238): a later duplicate must never replace the one checked.
            if (descHandlers.put(title.substring(title.lastIndexOf('.') + 1), v) != null) throw mismatch(title, "is twice in the description");
        }
        var bpHandlers = new LinkedHashMap<String, Map<String, Object>>();
        for (Blueprint.Handler h : blueprint.handlers()) {
            if (h.title().startsWith(validator + ".") && bpHandlers.put(h.title().substring(validator.length() + 1), h.entry()) != null) {
                throw mismatch(h.title(), "is twice in the Aiken blueprint");
            }
        }
        if (descHandlers.get("spend") != null) w.stateJavaKey = refKey(node("state", schema(descHandlers.get("spend"), "datum"), "description"));
        if (descHandlers.get("spend") == null && calls.isEmpty() && bpHandlers.get("spend") != null) {
            // ADR-0026 r28 (M4b, item 7): a contract without actions or destroys. Its description has no spend handler (JuLC's
            // validator has no SPEND entrypoint); the Aiken one fails every spend and reads nothing, its redeemer opaque Data,
            // its datum the state, walked against the description's x-joust.state.
            var a = bpHandlers.get("spend");
            Object xj = desc.get("x-joust");
            Object state = xj instanceof Map<?, ?> m ? m.get("state") : null;
            if (state == null) throw mismatch("state", "is not in the description (x-joust.state)");
            w.stateJavaKey = refKey(node("state", state, "description"));
            if (w.stateJavaKey == null) throw mismatch("state", "is not a reference in the description (x-joust.state)");
            Map<String, Object> r = node("spend redeemer", schema(a, "redeemer"), "Aiken blueprint");
            if (!form("spend redeemer", resolve("spend redeemer", r, w.bpDefs, "Aiken blueprint"), "Aiken blueprint").equals("data")) {
                throw mismatch("spend redeemer", "is not opaque Data in the Aiken blueprint, where the contract has no spend call");
            }
            w.params("spend", desc, a);
            w.walk("state", state, w.unwrapOption(state, schema(a, "datum")));
        }
        for (String handler : List.of("mint", "spend")) {
            var d = descHandlers.get(handler);
            if (handler.equals("spend") && d == null && calls.isEmpty() && bpHandlers.get("spend") != null) continue;   // just above
            var a = bpHandlers.get(handler);
            if (d == null || a == null) {
                throw mismatch(handler, "is " + (d == null ? "not in the description" : "not in the Aiken blueprint"));
            }
            w.walk(handler + " redeemer", schema(d, "redeemer"), schema(a, "redeemer"));
            w.params(handler, desc, a);
            if (handler.equals("spend") && !binding.owned().isEmpty()) {
                // ADR-0003: the datum is the state (instance tokens) or an object's Holding (0x4F tokens). The state is walked
                // as without objects; the Holding is the processor's own type (validators/<c>.ak), checked here against the
                // description's: each constructor at its tag, an instance (bytes) and the owned record named by the binding.
                var alts = w.datumAlternatives(schema(d, "datum"));
                w.walk("state", alts.get(0), w.unwrapOption(alts.get(0), schema(a, "datum")));
                if (w.owned.containsKey("Holding")) w.keyedHolding(alts.subList(1, alts.size()));
                else w.holding(alts.subList(1, alts.size()));
            } else if (handler.equals("spend")) {
                w.walk("state", schema(d, "datum"), w.unwrapOption(schema(d, "datum"), schema(a, "datum")));
            }
        }
    }

    /**
     * The validator parameter (ADR-0009 D1, deploy-time params): with {@code @Params}, each handler of the blueprint has
     * exactly one parameter, whose schema is the description's {@code x-joust.params}; without, none.
     */
    @SuppressWarnings("unchecked")
    private void params(String handler, Map<String, Object> desc, Map<String, Object> bpHandler) {
        Object ps = bpHandler.get("parameters");
        List<Object> list = ps == null ? List.of() : ps instanceof List<?> l ? (List<Object>) l : null;
        if (list == null) throw mismatch(handler + " parameters", "is not a list in the Aiken blueprint");
        Object xj = desc.get("x-joust");
        Object want = xj instanceof Map<?, ?> m ? m.get("params") : null;
        if (binding.params() == null) {
            if (want != null) throw mismatch(handler + " parameters", "are in the description but the binding has no params");
            if (!list.isEmpty()) throw mismatch(handler + " parameters", "are " + list.size() + " in the Aiken blueprint, where the contract has none");
            return;
        }
        if (want == null) throw mismatch(handler + " parameters", "are not in the description, but the binding has params");
        if (list.size() != 1 || !(list.get(0) instanceof Map<?, ?> p0) || !p0.containsKey("schema")) {
            throw mismatch(handler + " parameters", "are not exactly one parameter with a schema in the Aiken blueprint");
        }
        walk(handler + " params", want, ((Map<String, Object>) p0).get("schema"));
    }

    // ------------------------------------------------------------------ the walk

    /**
     * Walks a description node and a blueprint node together (review C17): the node's kind comes from the description
     * (the Java side) first: a named type (a {@code $ref}: the validator's, a library or a contract type, through the
     * binding), else a built-in ({@code Bool}, {@code Option}, a list, a map, an integer, bytes, {@code Data}); the blueprint
     * must then have the matching shape. Bool and Option are never inferred from constructor titles alone.
     */
    private void walk(String path, Object d, Object a) {
        Map<String, Object> dn = node(path, d, "description");
        Map<String, Object> an = node(path, a, "Aiken blueprint");
        String dKey = refKey(dn);
        String aKey = refKey(an);
        Map<String, Object> ds = resolve(path, dn, descDefs, "description");
        Map<String, Object> as = resolve(path, an, bpDefs, "Aiken blueprint");
        // Review C21: every (description, blueprint) pair of resolved nodes once, inline nodes included; review C23:
        // once per pair of reference names too, so a later alias of a visited node still has its names checked.
        if (!visited.computeIfAbsent(ds, k -> new IdentityHashMap<>()).computeIfAbsent(as, k -> new HashSet<>())
                .add(dKey + "\u0000" + aKey)) return;
        String dk = form(path, ds, "description");
        String ak = form(path, as, "Aiken blueprint");
        if (!dk.equals(ak)) throw mismatch(path, "is " + dk + " in the description but " + ak + " in the Aiken blueprint");
        if (dKey != null) {
            if (!dk.equals("sum")) throw mismatch(path, "names the definition " + dKey + ", which is not a constructor type, in the description");
            named(path, dKey, ctors(path, ds, "description"), aKey, ctors(path, as, "Aiken blueprint"));
            return;
        }
        switch (dk) {
            case "list" -> walk(path + "[]", ds.get("items"), as.get("items"));
            case "map" -> {
                walk(path + "{key}", ds.get("keys"), as.get("keys"));
                walk(path + "{value}", ds.get("values"), as.get("values"));
            }
            case "sum" -> builtin(path, ctors(path, ds, "description"), aKey, ctors(path, as, "Aiken blueprint"));
            default -> { }   // integer, bytes, Data: the forms are already equal and allow nothing more
        }
    }

    /** An inline sum in the description: {@code Bool} or {@code Option} by its exact shape, nothing else. */
    private void builtin(String path, List<Ctor> dc, String aKey, List<Ctor> ac) {
        if (isBool(dc)) {
            requireKey(path, aKey, "Bool");
            if (!isBool(ac)) throw mismatch(path, "is a Bool of another shape in the Aiken blueprint: " + shape(ac));
            return;
        }
        if (isOption(dc)) {
            if (aKey == null || !aKey.startsWith("Option<") || !aKey.endsWith(">")) {
                throw mismatch(path, "is an Option in the description but the Aiken type " + aKey);
            }
            if (!isOption(ac)) throw mismatch(path, "is an Option of another shape in the Aiken blueprint: " + shape(ac));
            walk(path + "?", dc.get(0).fields().get(0), ac.get(0).fields().get(0));
            return;
        }
        throw mismatch(path, "is an anonymous sum type " + shape(dc) + " in the description");
    }

    private void named(String path, String dKey, List<Ctor> dc, String aKey, List<Ctor> ac) {
        if (dc.size() != ac.size()) {
            throw mismatch(path, "has " + dc.size() + " constructors in the description but " + ac.size() + " in the Aiken blueprint");
        }
        // The validator's own types.
        for (var e : owned.entrySet()) {
            if (dKey.equals(javaPackage + simpleContract() + "Validator." + e.getKey())) {
                requireKey(path, aKey, validatorModule + "/" + e.getKey());
                var cs = e.getValue();
                if (cs.size() != dc.size()) throw mismatch(path, "has " + dc.size() + " constructors, the generator declared " + cs.size());
                for (int i = 0; i < cs.size(); i++) {
                    record(path, dc.get(i), ac.get(i), cs.get(i).java(), cs.get(i).aiken(), cs.get(i).fields());
                }
                return;
            }
        }
        // The library types.
        Library lib = LIBRARY.get(dKey);
        if (lib != null) {
            if (!lib.keys().contains(aKey)) {
                throw mismatch(path, "is the Aiken type " + aKey + " where " + String.join(" or ", new java.util.TreeSet<>(lib.keys())) + " was expected");
            }
            if (dc.size() != lib.ctors().size()) {
                throw mismatch(path, "is the library type " + lib.ctors().get(0).java() + " with " + dc.size() + " constructors");
            }
            for (int i = 0; i < dc.size(); i++) {
                var lc = lib.ctors().get(i);
                record(path, dc.get(i), ac.get(i), lc.java(), lc.aiken(), lc.fields(), dKey.equals(MERKLE_MAP) ? DATA_ITEMS : Set.of());
            }
            return;
        }
        // The contract's records and enums, and (M4) those of the .jsc libraries it imports, which its types module declares
        // under their own names: the Java text is the declaring class's simple name and the type (Fees.Line).
        String java = null;
        for (var l : binding.libraries()) {
            if (dKey.startsWith(l.fqcn() + ".")) java = simpleName(l.fqcn()) + dKey.substring(l.fqcn().length());
        }
        // #262 C303: a library's names follow the library's rule, the same in every importer.
        boolean library = java != null;
        if (java == null) {
            if (!dKey.startsWith(javaPackage + simpleContract() + ".")) {
                throw mismatch(path, "has the type " + dKey + ", which is neither the contract's, a .jsc library's, the validator's nor"
                        + " a library type");
            }
            java = dKey.substring(javaPackage.length());
        }
        // The Aiken names are derived from the Java names by the dsl's rules (review N1 on #238 r3: the contract's types and
        // variants keep their names), never taken from the binding's aliases; the binding must say the same.
        if (java.indexOf('.') != java.lastIndexOf('.')) throw mismatch(path, "has the type " + dKey + ", nested below the contract's types");
        String aikenType = dKey.equals(stateJavaKey) ? "State" : library ? AikenBindingReader.ownLibraryTypeName(simpleName(java))
                : AikenBindingReader.ownTypeName(simpleName(java), generatedCtors);
        String mapped = binding.aikenType(java);
        if (mapped == null) throw binding(path, "maps no Aiken type to " + java);
        if (!mapped.equals(aikenType)) throw mismatch(path, "maps " + java + " to " + mapped + ", but the dsl names it " + aikenType);
        requireKey(path, aKey, binding.typesModule() + "/" + aikenType);
        var variants = new ArrayList<AikenBindingReader.Variant>();
        for (var v : binding.variants()) if (v.type().equals(aikenType)) variants.add(v);
        if (variants.isEmpty()) {
            if (dc.size() != 1) throw binding(path, "has no variants for the enum " + java + " (" + aikenType + ")");
            record(path, dc.get(0), ac.get(0), simpleName(java), aikenType, recordFields(path, aikenType));
            return;
        }
        // An enum: permits order = tag = blueprint index, for every variant.
        if (variants.size() != dc.size()) {
            throw binding(path, "has " + variants.size() + " variants of " + aikenType + ", but " + java + " has " + dc.size());
        }
        var byTag = new LinkedHashMap<Integer, AikenBindingReader.Variant>();
        for (var v : variants) {
            if (v.tag() < 0 || v.tag() >= dc.size()) throw binding(path, "gives the variant " + v.java() + " the tag " + v.tag() + ", out of range");
            if (byTag.put(v.tag(), v) != null) throw binding(path, "gives two variants of " + aikenType + " the tag " + v.tag());
        }
        String owner = java.substring(0, java.indexOf('.') + 1);
        for (int i = 0; i < dc.size(); i++) {
            var v = byTag.get(i);
            String javaVariant = owner + dc.get(i).title();
            if (!v.java().equals(javaVariant)) {
                throw binding(path, "gives the tag " + i + " to " + v.java() + ", but Java's variant " + i + " of " + java + " is " + javaVariant);
            }
            String ctor = library ? AikenBindingReader.ownLibraryTypeName(dc.get(i).title())
                    : AikenBindingReader.ownTypeName(dc.get(i).title(), generatedCtors);
            if (!v.constructor().equals(ctor)) {
                throw mismatch(path, "gives Java's variant " + i + " of " + java + " (" + javaVariant + ") the constructor " + v.constructor()
                        + ", but the dsl names it " + ctor);
            }
            record(path, dc.get(i), ac.get(i), dc.get(i).title(), ctor, recordFields(path, ctor));
        }
    }

    private List<OwnedField> recordFields(String path, String aikenCtor) {
        var fs = binding.fields().get(aikenCtor);
        if (fs == null) throw binding(path, "has no fields entry for " + aikenCtor);
        var out = new ArrayList<OwnedField>();
        for (var f : fs) out.add(new OwnedField(f.name(), f.aiken(), f.type()));
        return out;
    }

    /** One constructor: names, then every field by position (Java name, Aiken name, declared type, schema). */
    private void record(String path, Ctor d, Ctor a, String javaCtor, String aikenCtor, List<OwnedField> fs) {
        record(path, d, a, javaCtor, aikenCtor, fs, Set.of());
    }

    /** {@code dataItems}: the fields (Java names) whose list items are the MapEntry/Data exception ({@link #MERKLE_MAP}). */
    private void record(String path, Ctor d, Ctor a, String javaCtor, String aikenCtor, List<OwnedField> fs, Set<String> dataItems) {
        if (!d.title().equals(javaCtor)) throw mismatch(path, "has the Java constructor " + d.title() + " where " + javaCtor + " was expected");
        if (!a.title().equals(aikenCtor)) {
            throw mismatch(path, "has the Aiken constructor " + a.title() + " at index " + a.index() + " where the binding puts " + aikenCtor);
        }
        if (d.index() != a.index()) throw mismatch(path, aikenCtor + " has the index " + d.index() + " in Java but " + a.index() + " in Aiken");
        List<Object> df = d.fields();
        List<Object> af = a.fields();
        if (fs.size() != df.size()) {
            throw binding(path, "maps " + fs.size() + " fields of " + aikenCtor + ", but " + javaCtor + " has " + df.size());
        }
        if (af.size() != df.size()) throw mismatch(path, aikenCtor + " has " + af.size() + " fields in Aiken but " + df.size() + " in Java");
        var javaNames = new ArrayList<String>();
        var aikenNames = new ArrayList<String>();
        for (int j = 0; j < df.size(); j++) {
            javaNames.add(fieldTitle(df.get(j)));
            aikenNames.add(fieldTitle(af.get(j)));
        }
        for (int j = 0; j < df.size(); j++) {
            OwnedField f = fs.get(j);
            String here = path + "." + aikenCtor + "." + f.aiken();
            if (!f.java().equals(javaNames.get(j))) {
                throw binding(here, "maps the Java field " + f.java() + " at position " + j + " of " + javaCtor + ", whose fields are " + javaNames);
            }
            if (!f.aiken().equals(aikenNames.get(j))) {
                throw mismatch(here, "is wrong: " + aikenCtor + " has the fields " + aikenNames + " in the blueprint, but the binding maps"
                        + " the Java components " + javaNames + " to " + fs.stream().map(OwnedField::aiken).toList() + " in that order");
            }
            if (f.type() != null) {
                String declared = f.type().replaceAll("\\s+", "");
                String actual = render(af.get(j));
                if (!declared.equals(actual)) throw mismatch(here, "is declared " + declared + " in the binding but is " + actual + " in the blueprint");
            }
            if (dataItems.contains(f.java())) mapEntries(here, df.get(j), af.get(j));
            else walk(here, df.get(j), af.get(j));
        }
    }

    /**
     * A MerkleMap's {@code reads} or {@code writes} ({@link #MERKLE_MAP}): a list of the library MapEntry in the description
     * (exactly one constructor at index 0 with the fields key: bytes, present: Bool, value: bytes) and a list of
     * unconstrained {@code Data} in the blueprint. Nothing else meets Data this way.
     */
    private void mapEntries(String path, Object d, Object a) {
        Map<String, Object> ds = resolve(path, node(path, d, "description"), descDefs, "description");
        Map<String, Object> as = resolve(path, node(path, a, "Aiken blueprint"), bpDefs, "Aiken blueprint");
        if (!form(path, ds, "description").equals("list")) throw mismatch(path, "is not a list in the description");
        if (!form(path, as, "Aiken blueprint").equals("list")) throw mismatch(path, "is not a list in the Aiken blueprint");
        String item = path + "[]";
        Object di = ds.get("items");
        if (!MAP_ENTRY.equals(refKey(node(item, di, "description")))) {
            throw mismatch(item, "is " + refKey(di) + " in the description, where the library MapEntry was expected");
        }
        Map<String, Object> ai = resolve(item, node(item, as.get("items"), "Aiken blueprint"), bpDefs, "Aiken blueprint");
        if (!form(item, ai, "Aiken blueprint").equals("data")) throw mismatch(item, "is not unconstrained Data in the Aiken blueprint");
        Map<String, Object> entry = resolve(item, node(item, di, "description"), descDefs, "description");
        if (!form(item, entry, "description").equals("sum")) throw mismatch(item, "MapEntry is not a constructor type in the description");
        var cs = ctors(item, entry, "description");
        if (cs.size() != 1 || cs.get(0).index() != 0 || !cs.get(0).title().equals("MapEntry") || cs.get(0).fields().size() != 3) {
            throw mismatch(item, "MapEntry is not one constructor MapEntry at index 0 with three fields in the description");
        }
        var fs = cs.get(0).fields();
        String[] titles = {"key", "present", "value"};
        for (int j = 0; j < 3; j++) {
            String fp = item + ".MapEntry." + titles[j];
            if (!fieldTitle(fs.get(j)).equals(titles[j])) throw mismatch(fp, "is " + fieldTitle(fs.get(j)) + " in the description");
            Map<String, Object> n = resolve(fp, node(fp, fs.get(j), "description"), descDefs, "description");
            if (j == 1) {
                if (refKey(fs.get(j)) != null || !form(fp, n, "description").equals("sum") || !isBool(ctors(fp, n, "description"))) {
                    throw mismatch(fp, "is not a Bool in the description");
                }
            } else if (!form(fp, n, "description").equals("bytes")) {
                throw mismatch(fp, "is not bytes in the description");
            }
        }
    }

    // ------------------------------------------------------------------ schema helpers

    private String simpleContract() {
        String fqcn = binding.contract();
        return fqcn.substring(fqcn.lastIndexOf('.') + 1);
    }

    private static String simpleName(String java) {
        return java.substring(java.lastIndexOf('.') + 1);
    }

    /** The Aiken type of a blueprint field: its definition key without module paths ({@code List<Share>}). */
    private String render(Object field) {
        String key = refKey(field);
        if (key != null) return key.replaceAll("[a-z][a-z0-9_]*(/[a-z][a-z0-9_]*)*/(?=[A-Z])", "");
        if (!(field instanceof Map<?, ?>)) return "Data";
        Map<String, Object> s = asMap(field);
        Object dt = s.get("dataType");
        if ("integer".equals(dt)) return "Int";
        if ("bytes".equals(dt)) return "ByteArray";
        if ("list".equals(dt) && s.get("items") instanceof Map<?, ?>) return "List<" + render(s.get("items")) + ">";
        return "Data";
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> asMap(Object o) {
        if (!(o instanceof Map<?, ?> m)) throw mismatch("?", "a schema is not an object");
        return (Map<String, Object>) m;
    }

    /**
     * The definition key a reference names (review C22): {@code #/definitions/} and exactly one RFC 6901 reference token
     * (no raw {@code /}, every {@code ~} escaped as {@code ~0} or {@code ~1}), decoded {@code ~1} then {@code ~0}.
     */
    private static String refKey(Object schema) {
        if (schema instanceof Map<?, ?> m && m.get("$ref") instanceof String ref) {
            if (!ref.startsWith(REF) || !TOKEN.matcher(ref.substring(REF.length())).matches()) {
                throw mismatch("?", "has the malformed reference " + ref + " (expected #/definitions/ and one escaped key)");
            }
            return ref.substring(REF.length()).replace("~1", "/").replace("~0", "~");
        }
        return null;
    }

    /** A schema node; a reference carries only {@code $ref} and annotations, and names a local definition (C19). */
    private static Map<String, Object> node(String path, Object o, String side) {
        if (!(o instanceof Map<?, ?>)) throw mismatch(path, "is not a schema object in the " + side);
        Map<String, Object> m = asMap(o);
        if (m.containsKey("$ref")) {
            if (!(m.get("$ref") instanceof String ref) || !ref.startsWith(REF) || !TOKEN.matcher(ref.substring(REF.length())).matches()) {
                throw mismatch(path, "has the malformed reference " + m.get("$ref") + " in the " + side
                        + " (expected #/definitions/ and one escaped key)");
            }
            allow(path, m, REFERENCE, side);
        }
        return m;
    }

    /**
     * An owned contract's datum in the description: exactly {@code anyOf [State, Holding]} (one owned type) or
     * {@code anyOf [State, Holding_<T>…]} (one per owned type, in the binding's order), all references.
     */
    private List<Object> datumAlternatives(Object datum) {
        Map<String, Object> n = node("state", datum, "description");
        // ADR-0016 D2: in a keyed contract, one datum per Holding constructor (a keyed type's head, node and retired node).
        int want = 1 + (owned.containsKey("Holding") ? owned.get("Holding").size() : binding.owned().size() == 1 ? 1 : binding.owned().size());
        if (!(n.get("anyOf") instanceof List<?> l) || l.size() != want) throw mismatch("state", "is not the state or a Holding in the description");
        for (Object o : l) if (refKey(o) == null) throw mismatch("state", "is not the state or a Holding in the description");
        allow("state", n, SUM, "description");
        return List.copyOf(l);
    }

    /**
     * The description's Holding: one constructor per owned record, in the binding's order, at its tag, with the fields
     * {@code instance} (bytes) and {@code value} (a reference to the owned record's Java type). One owned type: a type
     * {@code Holding} with that constructor; several: a type {@code Holding_<T>} each, with its constructor at its tag.
     */
    private void holding(List<Object> alternatives) {
        boolean sealed = binding.owned().size() > 1;
        int ctorsSeen = 0;
        for (int k = 0; k < alternatives.size(); k++) {
            Object desc = alternatives.get(k);
            String key = refKey(desc);
            String simple = binding.owned().get(sealed ? k : 0).java();
            simple = simple.substring(simple.lastIndexOf('.') + 1);
            String suffix = sealed ? ".Holding_" + simple : ".Holding";
            if (key == null || !key.startsWith(javaPackage) || !key.endsWith(suffix)) throw mismatch("Holding", "is " + key + ", not the validator's " + suffix.substring(1));
            Map<String, Object> s = resolve("Holding", node("Holding", desc, "description"), descDefs, "description");
            if (!form("Holding", s, "description").equals("sum")) throw mismatch("Holding", "is not a constructor type in the description");
            var cs = ctors("Holding", s, "description", binding.owned().size());
            if (cs.size() != (sealed ? 1 : binding.owned().size())) throw mismatch("Holding", "has " + cs.size() + " constructors");
            for (var ctor : cs) {
                int i = sealed ? k : ctorsSeen;
                ctorsSeen++;
                String path = "Holding." + i;
                if (ctor.index() != i || ctor.fields().size() != 2) throw mismatch(path, "is not constructor " + i + " with two fields");
                if (!fieldTitle(ctor.fields().get(0)).equals("instance") || !fieldTitle(ctor.fields().get(1)).equals("value")) {
                    throw mismatch(path, "does not have the fields instance and value");
                }
                Map<String, Object> inst = resolve(path + ".instance", node(path, ctor.fields().get(0), "description"), descDefs, "description");
                if (!form(path + ".instance", inst, "description").equals("bytes")) throw mismatch(path + ".instance", "is not bytes");
                String v = refKey(ctor.fields().get(1));
                String want = javaPackage + binding.owned().get(i).java();
                if (!want.equals(v)) throw mismatch(path + ".value", "is " + v + ", not the owned record " + want);
                // #262 C302: the owned record itself, its whole graph (a BigMap's MapEntry exception included), against the
                // Aiken declarations: the blueprint omits it (the spend datum is the state's type).
                walk(path + ".value", ctor.fields().get(1), declared(ownedAikenType(binding.owned().get(i).java())));
            }
        }
        if (ctorsSeen != binding.owned().size()) throw mismatch("Holding", "has " + ctorsSeen + " constructors, not " + binding.owned().size());
    }

    /**
     * A keyed contract's datums in the description (ADR-0016 D2, DescriptionWriter): each plain owned type's Holding_T,
     * then each keyed type's Head_T, Keyed_T and Retired_T, each a type of one constructor at its tag in the generator's
     * Holding ({@code owned.get("Holding")}, tag order), with its fields: bytes, integers, or the owned record.
     */
    @SuppressWarnings("unchecked")
    private void keyedHolding(List<Object> alternatives) {
        var spec = owned.get("Holding");
        var seen = new HashSet<Integer>();
        for (Object desc : alternatives) {
            String key = refKey(desc);
            int tag = -1;
            for (int i = 0; i < spec.size(); i++) {
                if (key != null && key.startsWith(javaPackage) && key.endsWith("Validator." + spec.get(i).java())) tag = i;
            }
            if (tag < 0 || !seen.add(tag)) throw mismatch("Holding", "is " + key + ", not one of the validator's Holding constructors");
            var want = spec.get(tag);
            String path = "Holding." + tag;
            Map<String, Object> s = resolve(path, node(path, desc, "description"), descDefs, "description");
            if (!form(path, s, "description").equals("sum")) throw mismatch(path, "is not a constructor type in the description");
            var cs = ctors(path, s, "description", spec.size());
            if (cs.size() != 1 || cs.get(0).index() != tag || cs.get(0).fields().size() != want.fields().size()) {
                throw mismatch(path, "is not constructor " + tag + " with " + want.fields().size() + " fields");
            }
            for (int f = 0; f < want.fields().size(); f++) {
                var wf = want.fields().get(f);
                Object df = cs.get(0).fields().get(f);
                String fp = path + "." + wf.java();
                if (!fieldTitle(df).equals(wf.java())) throw mismatch(fp, "is " + fieldTitle(df) + " in the description");
                switch (wf.type()) {
                    case "ByteArray", "Int" -> {
                        Map<String, Object> n = resolve(fp, node(fp, df, "description"), descDefs, "description");
                        String expected = wf.type().equals("Int") ? "integer" : "bytes";
                        if (!form(fp, n, "description").equals(expected)) throw mismatch(fp, "is not " + expected);
                    }
                    default -> {
                        String v = refKey(df);
                        if (!(javaPackage + wf.type()).equals(v)) throw mismatch(fp, "is " + v + ", not the owned record " + javaPackage + wf.type());
                        walk(fp, df, declared(ownedAikenType(wf.type())));   // #262 C302, as holding()
                    }
                }
            }
        }
        if (seen.size() != spec.size()) throw mismatch("Holding", "has " + seen.size() + " constructors, not " + spec.size());
    }

    // ------------------------------------------------------------------ declarations the blueprint omits (#262 C302)

    /** An owned record's Aiken type: the binding's owned entry for its Java type (verified against the types module). */
    private String ownedAikenType(String java) {
        for (var o : binding.owned()) if (o.java().equals(java)) return o.type();
        throw binding(java, "has no owned entry for " + java);
    }

    /**
     * A reference to the Aiken type {@code aikenType} (a binding type text, such as {@code Vault}, {@code List<Int>} or
     * {@code MerkleMap}) for {@link #walk}. Where the blueprint has its definition, that one; otherwise the definition is
     * added from the declarations already checked: a contract or .jsc library type from the binding's fields and variants
     * (which {@link AikenBindingReader} verifies against the types module and against javac's components), a support
     * library or stdlib type from its pinned declaration (the support library and stdlib are tree-hash pinned), and the
     * builtins in Aiken v1.1.23's blueprint forms. Used for the owned records, which no handler's signature names, so that
     * I1 walks an owned datum's whole graph, a BigMap's MapEntry exception included.
     */
    private Map<String, Object> declared(String aikenType) {
        return ref(declare(aikenType.replaceAll("\\s+", "")));
    }

    private static Map<String, Object> ref(String key) {
        return Map.of("$ref", REF + key.replace("~", "~0").replace("/", "~1"));
    }

    private static Map<String, Object> ctorDef(String title, int index, List<Object> fields) {
        var m = new LinkedHashMap<String, Object>();
        m.put("title", title);
        m.put("dataType", "constructor");
        m.put("index", index);
        m.put("fields", fields);
        return m;
    }

    private static Map<String, Object> field(String title, Map<String, Object> schema) {
        var m = new LinkedHashMap<String, Object>(schema);
        if (!title.isEmpty()) m.put("title", title);
        return m;
    }

    private static Map<String, Object> sumDef(String title, List<Object> ctors) {
        var m = new LinkedHashMap<String, Object>();
        m.put("title", title);
        m.put("anyOf", ctors);
        return m;
    }

    /** The definition key of {@code t}, its definition added when the blueprint has none. */
    private String declare(String t) {
        String key;
        Map<String, Object> def;
        if (t.startsWith("List<") && t.endsWith(">")) {
            String item = declare(t.substring(5, t.length() - 1));
            key = "List<" + item + ">";
            def = new LinkedHashMap<>(Map.of("dataType", "list", "items", ref(item)));
        } else if (t.startsWith("Option<") && t.endsWith(">")) {
            String inner = declare(t.substring(7, t.length() - 1));
            key = "Option<" + inner + ">";
            def = sumDef("Option", List.of(ctorDef("Some", 0, List.of(ref(inner))), ctorDef("None", 1, List.of())));
        } else if (t.startsWith("Pairs<") && t.endsWith(">")) {
            String inner = t.substring(6, t.length() - 1);
            int depth = 0, comma = -1;
            for (int i = 0; i < inner.length() && comma < 0; i++) {
                char ch = inner.charAt(i);
                if (ch == '<') depth++;
                else if (ch == '>') depth--;
                else if (ch == ',' && depth == 0) comma = i;
            }
            if (comma < 0) throw binding(t, "is a Pairs type without a key and a value");
            String k = declare(inner.substring(0, comma)), v = declare(inner.substring(comma + 1));
            key = "Pairs<" + k + "," + v + ">";
            def = new LinkedHashMap<>(Map.of("dataType", "map", "keys", ref(k), "values", ref(v)));
        } else {
            switch (t) {
                case "Int" -> { key = "Int"; def = new LinkedHashMap<>(Map.of("dataType", "integer")); }
                case "ByteArray" -> { key = "ByteArray"; def = new LinkedHashMap<>(Map.of("dataType", "bytes")); }
                case "Data" -> { key = "Data"; def = new LinkedHashMap<>(Map.of("title", "Data")); }
                case "Bool" -> { key = "Bool"; def = sumDef("Bool", List.of(ctorDef("False", 0, List.of()), ctorDef("True", 1, List.of()))); }
                case "MerkleMap" -> {
                    key = "joust/bigmap/MerkleMap";
                    def = sumDef("MerkleMap", List.of(ctorDef("MerkleMap", 0, List.of(field("root", declared("ByteArray")),
                            field("reads", declared("List<Data>")), field("writes", declared("List<Data>"))))));
                }
                case "Value" -> {
                    key = "joust/value/Value";
                    def = new LinkedHashMap<>(Map.of("title", "Value", "dataType", "map", "keys", declared("ByteArray"),
                            "values", declared("Pairs<ByteArray,Int>")));
                }
                case "Ctx", "Payout", "ForeignInstance" -> {
                    Library lib = LIBRARY.get(t.equals("Ctx") ? "org.julclang.state.api.Ctx" : "org.julclang.state.api." + t);
                    key = lib.keys().iterator().next();
                    var fs = new ArrayList<Object>();
                    for (var f : lib.ctors().get(0).fields()) fs.add(field(f.aiken(), declared(f.type())));
                    def = sumDef(t, List.of(ctorDef(t, 0, fs)));
                }
                case "VerificationKeyHash", "ScriptHash" -> {
                    key = "aiken/crypto/" + t;
                    def = new LinkedHashMap<>(Map.of("title", t, "dataType", "bytes"));
                }
                case "Credential", "PaymentCredential" -> {
                    key = "cardano/address/" + t;
                    def = sumDef(t, List.of(ctorDef("VerificationKey", 0, List.of(declared("VerificationKeyHash"))),
                            ctorDef("Script", 1, List.of(declared("ScriptHash")))));
                }
                case "StakeCredential" -> {
                    key = "cardano/address/StakeCredential";
                    def = sumDef(t, List.of(ctorDef("Inline", 0, List.of(declared("Credential"))), ctorDef("Pointer", 1, List.of(
                            field("slot_number", declared("Int")), field("transaction_index", declared("Int")),
                            field("certificate_index", declared("Int"))))));
                }
                case "Address" -> {
                    key = "cardano/address/Address";
                    def = sumDef(t, List.of(ctorDef("Address", 0, List.of(field("payment_credential", declared("PaymentCredential")),
                            field("stake_credential", declared("Option<StakeCredential>"))))));
                }
                case "OutputReference" -> {
                    key = "cardano/transaction/OutputReference";
                    def = sumDef(t, List.of(ctorDef("OutputReference", 0, List.of(field("transaction_id", declared("ByteArray")),
                            field("output_index", declared("Int"))))));
                }
                default -> {
                    // A contract or .jsc library type of the types module: a record (its fields entry) or an enum (its variants).
                    key = binding.typesModule() + "/" + t;
                    if (bpDefs.containsKey(key)) return key;
                    var variants = new ArrayList<AikenBindingReader.Variant>();
                    for (var v : binding.variants()) if (v.type().equals(t)) variants.add(v);
                    variants.sort(java.util.Comparator.comparingInt(AikenBindingReader.Variant::tag));
                    var ctors = new ArrayList<Object>();
                    if (variants.isEmpty()) {
                        var fs = binding.fields().get(t);
                        if (fs == null) throw binding(t, "declares no type " + t + ", which an owned record names");
                        bpDefs.put(key, Map.of("title", t));   // a placeholder while its fields are declared (a recursive type)
                        ctors.add(ctorDef(t, 0, declaredFields(fs)));
                    } else {
                        bpDefs.put(key, Map.of("title", t));
                        for (var v : variants) {
                            var fs = binding.fields().get(v.constructor());
                            ctors.add(ctorDef(v.constructor(), v.tag(), fs == null ? List.of() : declaredFields(fs)));
                        }
                    }
                    def = sumDef(t, ctors);
                    bpDefs.put(key, def);
                    return key;
                }
            }
        }
        bpDefs.putIfAbsent(key, def);
        return key;
    }

    private List<Object> declaredFields(List<AikenBindingReader.Field> fs) {
        var out = new ArrayList<Object>();
        for (var f : fs) out.add(field(f.aiken(), declared(f.type())));
        return out;
    }

    /** The blueprint key of the state's Aiken type, {@code State} (the description's datum is a contract type the binding maps to it). */
    private String stateKey(Object descDatum) {
        String dKey = refKey(node("state", descDatum, "description"));
        if (dKey == null || !dKey.startsWith(javaPackage)) throw mismatch("state", "is not a contract type in the description");
        String java = dKey.substring(javaPackage.length());
        String aikenType = binding.aikenType(java);
        if (aikenType == null) throw binding("state", "maps no Aiken type to " + java);
        if (!aikenType.equals("State")) throw mismatch("state", "maps " + java + " to " + aikenType + ", not State");
        return binding.typesModule() + "/State";
    }

    private static Map<String, Object> resolve(String path, Map<String, Object> s, Map<String, Object> defs, String side) {
        int guard = 0;
        while (refKey(s) != null) {
            String key = refKey(s);
            Object d = defs.get(key);
            if (d == null) throw mismatch(path, "names the missing definition " + key + " in the " + side);
            if (guard++ > 64) throw mismatch(path, "is a reference cycle at " + key + " in the " + side);
            s = node(path, d, side);
        }
        return s;
    }

    /**
     * The form of a resolved node, from an allow-list (review C19): {@code integer} and {@code bytes} (dataType only),
     * {@code list} (one {@code items} schema), {@code map} ({@code keys} and {@code values}), {@code sum} (an {@code anyOf}
     * list of constructors), and {@code data} (an unconstrained node: annotations only). Every other key or dataType
     * ({@code oneOf}, pairs, tuples, a lone constructor, items on an integer, …) is refused.
     */
    private static String form(String path, Map<String, Object> s, String side) {
        if (s.containsKey("anyOf")) {
            if (!(s.get("anyOf") instanceof List<?>)) throw mismatch(path, "has an anyOf that is not a list in the " + side);
            allow(path, s, SUM, side);
            return "sum";
        }
        if (s.containsKey("dataType")) {
            if (!(s.get("dataType") instanceof String dt)) throw mismatch(path, "has the dataType " + s.get("dataType") + " in the " + side);
            switch (dt) {
                case "integer", "bytes" -> allow(path, s, SCALAR, side);
                case "list" -> {
                    allow(path, s, LIST, side);
                    if (!(s.get("items") instanceof Map<?, ?>)) throw mismatch(path, "is a list without one items schema in the " + side);
                }
                case "map" -> {
                    allow(path, s, MAP, side);
                    if (!(s.get("keys") instanceof Map<?, ?>) || !(s.get("values") instanceof Map<?, ?>)) {
                        throw mismatch(path, "is a map without keys and values schemas in the " + side);
                    }
                }
                default -> throw mismatch(path, "has the unsupported dataType " + dt + " in the " + side);
            }
            return dt;
        }
        allow(path, s, ANNOTATIONS, side);
        return "data";
    }

    private static void allow(String path, Map<String, Object> s, Set<String> keys, String side) {
        for (String k : s.keySet()) {
            if (!keys.contains(k)) throw mismatch(path, "has the unsupported key " + k + " (keys " + s.keySet() + ") in the " + side);
        }
    }

    /** A constructor of a sum, its index checked (an explicit JSON integer, in range, once). */
    private record Ctor(int index, String title, List<Object> fields) {}

    /**
     * The constructors of a sum, by index (review C18): every alternative a constructor ({@code dataType} "constructor")
     * with a title, an explicit integer index and a {@code fields} list; the indices exactly 0..n-1.
     */
    @SuppressWarnings("unchecked")
    private static List<Ctor> ctors(String path, Map<String, Object> s, String side) {
        return ctors(path, s, side, ((List<?>) s.get("anyOf")).size());
    }

    /** {@link #ctors(String, Map, String)}, with indices below {@code bound} (a sealed Holding's one constructor sits at its tag). */
    private static List<Ctor> ctors(String path, Map<String, Object> s, String side, int bound) {
        List<?> alts = (List<?>) s.get("anyOf");
        if (alts.isEmpty()) throw mismatch(path, "is a sum without constructors in the " + side);
        var out = new ArrayList<Ctor>();
        var seen = new HashSet<Integer>();
        for (Object o : alts) {
            if (!(o instanceof Map<?, ?>)) throw mismatch(path, "has an alternative that is not an object in the " + side);
            Map<String, Object> c = asMap(o);
            allow(path, c, CONSTRUCTOR, side);
            if (!"constructor".equals(c.get("dataType"))) {
                throw mismatch(path, "has an alternative of the dataType " + c.get("dataType") + ", not a constructor, in the " + side);
            }
            if (!(c.get("title") instanceof String title)) throw mismatch(path, "has an alternative without a title in the " + side);
            if (!(c.get("fields") instanceof List<?> fields)) {
                throw mismatch(path, "has the constructor " + title + " without a fields list in the " + side);
            }
            Object raw = c.get("index");
            if (!(raw instanceof BigInteger || raw instanceof Integer || raw instanceof Long)) {
                throw mismatch(path, "has the constructor " + title + " with the index " + raw + ", not an integer, in the " + side);
            }
            var index = new BigInteger(raw.toString());
            if (index.signum() < 0 || index.compareTo(BigInteger.valueOf(bound)) >= 0) {
                throw mismatch(path, "has the constructor " + title + " at the index " + raw + ", outside 0.." + (bound - 1)
                        + ", in the " + side);
            }
            if (!seen.add(index.intValueExact())) throw mismatch(path, "has two constructors at the index " + raw + " in the " + side);
            out.add(new Ctor(index.intValueExact(), title, (List<Object>) fields));
        }
        out.sort(Comparator.comparingInt(Ctor::index));
        return out;
    }

    private static boolean isBool(List<Ctor> cs) {
        return cs.size() == 2 && cs.get(0).title().equals("False") && cs.get(0).fields().isEmpty()
                && cs.get(1).title().equals("True") && cs.get(1).fields().isEmpty();
    }

    private static boolean isOption(List<Ctor> cs) {
        return cs.size() == 2 && cs.get(0).title().equals("Some") && cs.get(0).fields().size() == 1
                && cs.get(1).title().equals("None") && cs.get(1).fields().isEmpty();
    }

    private static String shape(List<Ctor> cs) {
        return cs.stream().map(c -> c.title() + "@" + c.index() + "/" + c.fields().size()).toList().toString();
    }

    private static String fieldTitle(Object f) {
        return f instanceof Map<?, ?> m && m.get("title") instanceof String t ? t : "";
    }

    private static void requireKey(String path, String actual, String want) {
        if (!want.equals(actual)) throw mismatch(path, "is the Aiken type " + actual + " where " + want + " was expected");
    }

    /**
     * The spend datum (review F11, C20): the bare state, or {@code Option<State>} exactly: {@code Some} at index 0 with one
     * field and {@code None} at index 1 with none. Any other Option-like datum is refused.
     */
    private Object unwrapOption(Object descDatum, Object schema) {
        Map<String, Object> n = node("state", schema, "Aiken blueprint");
        String key = refKey(n);
        Map<String, Object> s = resolve("state", n, bpDefs, "Aiken blueprint");
        boolean option = (key != null && key.startsWith("Option<")) || "Option".equals(s.get("title"));
        if (!option) return schema;
        if (key != null) {
            // Review C24: a referenced wrapper is exactly Option<the state's definition key>.
            String want = "Option<" + stateKey(descDatum) + ">";
            if (!key.equals(want)) throw mismatch("state", "is the Aiken type " + key + " where " + want + " (or the bare state) was expected");
        }
        if (!form("state", s, "Aiken blueprint").equals("sum")) throw mismatch("state", "is an Option that is not a sum in the Aiken blueprint");
        var cs = ctors("state", s, "Aiken blueprint");
        if (!isOption(cs)) {
            throw mismatch("state", "is an Option of another shape in the Aiken blueprint: " + shape(cs)
                    + ", not Some at 0 with one field and None at 1 with none");
        }
        return cs.get(0).fields().get(0);
    }

    @SuppressWarnings("unchecked")
    private static Object schema(Map<String, Object> handler, String which) {
        Object w = handler.get(which);
        if (!(w instanceof Map<?, ?> m) || !m.containsKey("schema")) throw mismatch(which, "has no schema in " + handler.get("title"));
        return ((Map<String, Object>) m).get("schema");
    }

    private static IllegalStateException mismatch(String path, String what) {
        return new IllegalStateException("JOUST internal error (ADR-0026 I1): on the wire, " + path + " " + what);
    }

    private AikenException binding(String path, String what) {
        return new AikenException(BINDING, "the binding of " + binding.contract() + " (at " + path + ") " + what
                + "; regenerate it with generateJsc");
    }
}
