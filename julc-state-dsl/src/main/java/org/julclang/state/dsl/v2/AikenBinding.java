package org.julclang.state.dsl.v2;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.*;

/**
 * The binding file of a contract built with the Aiken backend (ADR-0026 D3a): {@code <fqcn>.aiken.json}, written by
 * {@code generateJsc} beside the Aiken modules and read by the processor's {@code AikenValidatorGenerator}, which takes the
 * contract's <i>shape</i> from its State IR and every <i>Aiken type and function name</i> from here, so the processor
 * never parses Java type text.
 * <p>
 * Schema {@value #SCHEMA} (a change to it is a new version; /2 is M2's):
 * <ul>
 *   <li>{@code schema}, {@code contract} (the fqcn), {@code source} (the {@code .jsc} file name), {@code module} (the
 *       Aiken module path of the contract, {@code lib/<module>/…}), {@code modules} ({@code types}, {@code transitions});</li>
 *   <li>{@code files}: the SHA-256 of {@code types.ak} and {@code transitions.ak}, so a stale module cannot pair with
 *       this binding;</li>
 *   <li>{@code types}: for every Java type text that appears in the contract's state, records, enums, params, imported
 *       contracts' types and method signatures, as the processor renders it ({@code ContractReader}'s {@code render}:
 *       nested types under the contract class, {@code Counter2.State}, an imported contract's under its class,
 *       {@code Tips.State}, library types by simple name, generics included: {@code JulcList<Counter2.Share>},
 *       {@code Optional<byte[]>}, {@code JulcMap<byte[], BigInteger>}, {@code BigInteger}, {@code byte[]},
 *       {@code boolean}, {@code Value}, {@code Address}, {@code Ctx}, {@code Funds}, {@code JulcList<Payout>}), its
 *       Aiken type expression;</li>
 *   <li>{@code typeModules}: for each support-library or stdlib type the {@code types} name ({@code Value},
 *       {@code Address}, {@code Funds}, {@code Payout}, …), the module that defines it, so the processor writes its
 *       {@code use} lines from data;</li>
 *   <li>{@code variants}: each enum variant's Java record and its Aiken type, constructor and tag (the events' too, and an
 *       imported contract's, as {@code Tips_Open});</li>
 *   <li>{@code fields}: by Aiken type or constructor name ({@code State}, each record, each enum variant, {@code Config},
 *       each imported contract's type, each result record), the fields in declaration order (each one's index in its
 *       constructor): {@code name} (the {@code .jsc} field, the Java record component), {@code aiken} (the Aiken field
 *       name, which may be escaped: {@code list} is {@code u_6c697374}) and {@code type} (its Aiken type);</li>
 *   <li>{@code params} and {@code events}: null, or the Java type and the Aiken type of the params ({@code Config}) and of
 *       the events ({@code Event});</li>
 *   <li>{@code results}: each result record the methods return ({@code Outcome}, {@code Received}, {@code Settled},
 *       {@code Created}), its components in order ({@code state}, then {@code payouts}, {@code sends}, {@code mint},
 *       {@code accepted}, {@code deposits}, {@code events} as it holds them);</li>
 *   <li>{@code methods}: per init, action, destroy and view, in source order: the method, its kind, the Aiken function in
 *       {@code transitions}, its parameters by position ({@code java}: the Java parameter's name, {@code s__} for the
 *       state, {@code params__}, a read state's local, {@code ctx}, {@code funds}; {@code javaType}; {@code aiken}: the
 *       Aiken parameter's name; {@code type}: its Aiken type; {@code role}: {@code state}, {@code params},
 *       {@code reads} (with {@code reads}, the params field naming the instance, and {@code contract}), {@code arg},
 *       {@code ctx} or {@code funds}), {@code hasCtx}, and {@code returns} ({@code kind}: {@code state},
 *       {@code record} (with {@code record}: its name in {@code results}), {@code payouts} or {@code value};
 *       {@code javaType}; {@code type});</li>
 *   <li>{@code invariants}: per invariant, in source order: its name, its Aiken function and its parameters (the state,
 *       and the params when it reads them), as {@code methods}' parameters; the result is a Bool;</li>
 *   <li>{@code foreign}: per imported contract, its name, its fqcn and the Aiken type of its state.</li>
 * </ul>
 * The SHA-256 of the file's bytes is written on the generated contract class as {@code @OnchainBinding(backend =
 * "aiken", sha256 = ...)} ({@link JscV2#ONCHAIN_BINDING}), only when the Aiken backend is selected (JuLC builds stay
 * byte-identical).
 */
final class AikenBinding {
    private AikenBinding() {}

    static final String SCHEMA = "joust.aiken.binding/2";

    /**
     * Schema /3 (ADR-0026 M3, the M3 interface note), written for a contract that uses an M3 feature ({@link #m3}); an M1
     * or M2 contract keeps /2, byte for byte (the processor reads both). /3 is /2 plus: {@code owned} (each owned record,
     * {@code {"java", "type"}}, in declaration order: the Holding tags; always present, empty when none); the method kinds
     * {@code ownedInit}, {@code ownedAction}, {@code ownedDestroy}, {@code migrate}, {@code withdraw}, {@code certify},
     * {@code vote}, {@code propose}; the roles {@code shared}, {@code into}, {@code arriving}, {@code prior} (with
     * {@code reads} and {@code contract}, as a read state), {@code amount}, {@code cert}, {@code voter}, {@code action},
     * {@code vote}, {@code proposal}; the result kinds {@code sends} (a withdraw's) and {@code bool} (certify, vote,
     * propose); each invariant's {@code owned} (null, or the owned record's Aiken type); the purposes' ledger types in
     * {@code types} and {@code typeModules}, those of the signatures, the bodies and the helpers (a certificate's types
     * are joust/ledger's, JuLC's names, review F19 on #226; the governance types are the stdlib's, cardano/governance).
     * <p>
     * <b>Precondition for the processor (review R6 on #243; ADR-0026 I2):</b> every argument of role {@code state},
     * {@code shared}, {@code into}, {@code arriving} or {@code prior}, and an intent's datum, is a value the caller bound
     * with a typed {@code expect} of the binding's type before the transition runs. The transitions do not decode the
     * contract's own states again; Aiken's typed expect walks the whole datum, which is what keeps them from accepting an
     * own state JuLC refuses. Passing a cast, or a {@code Data} the caller did not decode, breaks I2. A purpose handler's
     * ledger values ({@code cert}, {@code voter}, {@code action}, {@code vote}, {@code proposal}) should be decoded at the
     * boundary as well (joust/ledger's {@code tx_cert}, {@code proposal}; the stdlib's types for votes): an unknown
     * constructor index reaching a transition's wildcard arm would be accepted (review C10).
     */
    static final String SCHEMA3 = "joust.aiken.binding/3";

    /** Whether {@code p} uses a feature of M3: owned or keyed types, a purpose's handler, a migration, a batched action, stakeSelf. */
    static boolean m3(Ir.Program p) {
        if (!p.owned().isEmpty() || !p.keyed().isEmpty()) return true;
        if (p.options().stream().anyMatch(o -> o.name().equals("stakeSelf"))) return true;
        if (p.invariants().stream().anyMatch(i -> i.on() != null)) return true;
        for (Ir.Method m : p.methods()) {
            if (m.kind().owned() || m.kind().purpose() || m.kind() == Ir.Kind.MIGRATE || m.owned() != null || m.migration() != null) return true;
            for (Ir.Mod mod : m.mods()) if (java.util.Set.of("batched", "admits", "migrates", "retire").contains(mod.name())) return true;
        }
        return false;
    }

    /** The binding's name of a method kind ({@code ownedInit}, …; /2's are lower case). */
    static String kind(Ir.Kind k) {
        return switch (k) {
            case INIT -> "init";
            case ACTION -> "action";
            case DESTROY -> "destroy";
            case VIEW -> "view";
            case OWNED_INIT -> "ownedInit";
            case OWNED_ACTION -> "ownedAction";
            case OWNED_DESTROY -> "ownedDestroy";
            case WITHDRAW -> "withdraw";
            case CERTIFY -> "certify";
            case VOTE -> "vote";
            case PROPOSE -> "propose";
            case MIGRATE -> "migrate";
        };
    }

    /** The program whose binding is being written: {@link #javaType} names a .jsc library's types by its class (M4). */
    private static final ThreadLocal<Ir.Program> PROGRAM = new ThreadLocal<>();

    /** The binding of {@code p} (emitted as {@code e}). */
    static String json(Ir.Program p, AikenEmitter.Emitted e) {
        return AikenNames.forProgram(p, () -> jsonOf(p, e));
    }

    private static String jsonOf(Ir.Program p, AikenEmitter.Emitted e) {
        Ir.Program before = PROGRAM.get();
        PROGRAM.set(p);
        try {
            return write(p, e);
        } finally {
            if (before == null) PROGRAM.remove();
            else PROGRAM.set(before);
        }
    }

    /** The class that declares the type or variant {@code name} of the program: a .jsc library's (Fees), else the contract. */
    private static String owner(String contract, String name) {
        Ir.Program p = PROGRAM.get();
        Ir.Library l = p == null ? null : p.libraryOf(name);
        return l == null ? contract : l.simpleName();
    }

    private static String write(Ir.Program p, AikenEmitter.Emitted e) {
        String c = p.name();
        boolean v3 = m3(p);
        var types = new TreeMap<String, String>();
        // Every named shape: the state, records, enums' variants, the params, the imported contracts' types.
        var shapes = new LinkedHashMap<String, Ir.RecordType>();
        shapes.put("State", p.state());
        for (Ir.RecordType r : p.records().values()) shapes.put(AikenNames.own(r.name()), r);
        for (Ir.EnumType en : p.enums().values()) for (Ir.RecordType v : en.variants().values()) shapes.put(AikenNames.own(v.name()), v);
        if (p.params() != null) shapes.put(Ir.PARAMS, p.params());
        // M4: the .jsc libraries' records and variants, declared in the contract's types module under their own names.
        for (Ir.Library l : p.libraries()) {
            for (Ir.RecordType r : l.records().values()) shapes.put(AikenNames.own(r.name()), r);
            for (Ir.EnumType en : l.enums().values()) for (Ir.RecordType v : en.variants().values()) shapes.put(AikenNames.own(v.name()), v);
        }
        for (Ir.Foreign f : AikenEmitter.foreign(p)) {
            shapes.put(AikenNames.typeName(f.state().name()), f.state());
            for (Ir.RecordType r : f.records().values()) shapes.put(AikenNames.typeName(r.name()), r);
            for (Ir.EnumType en : f.enums().values()) for (Ir.RecordType v : en.variants().values()) shapes.put(AikenNames.typeName(v.name()), v);
        }
        types.put(javaType(c, Ty.STATE, false), "State");
        for (Ir.RecordType r : p.records().values()) types.put(javaType(c, new Ty.Rec(r.name()), false), AikenNames.own(r.name()));
        if (p.params() != null) types.put(javaType(c, new Ty.Rec(Ir.PARAMS), false), Ir.PARAMS);
        for (Ir.Foreign f : AikenEmitter.foreign(p)) {
            types.put(javaType(c, new Ty.Rec(f.state().name()), false), AikenNames.typeName(f.state().name()));
            for (Ir.RecordType r : f.records().values()) types.put(javaType(c, new Ty.Rec(r.name()), false), AikenNames.typeName(r.name()));
            for (Ir.EnumType en : f.enums().values()) types.put(javaType(c, new Ty.EnumT(en.name()), false), AikenNames.typeName(en.name()));
        }
        for (Ir.EnumType en : p.enums().values()) types.put(javaType(c, new Ty.EnumT(en.name()), false), AikenNames.own(en.name()));
        for (Ir.Library l : p.libraries()) {
            for (Ir.RecordType r : l.records().values()) types.put(javaType(c, new Ty.Rec(r.name()), false), AikenNames.own(r.name()));
            for (Ir.EnumType en : l.enums().values()) types.put(javaType(c, new Ty.EnumT(en.name()), false), AikenNames.own(en.name()));
        }
        shapes.values().forEach(r -> r.fields().values().forEach(t -> addType(types, c, t)));
        var out = new StringBuilder("{\n");
        field(out, "schema", v3 ? SCHEMA3 : SCHEMA, true);
        field(out, "contract", p.pkg() + "." + c, true);
        field(out, "source", p.fileName(), true);
        field(out, "module", e.modulePath(), true);
        out.append("  \"modules\": {\"types\": ").append(q(e.modulePath() + "/types")).append(", \"transitions\": ")
                .append(q(e.modulePath() + "/transitions")).append("},\n");
        out.append("  \"files\": {\"types.ak\": ").append(q(sha256(e.typesAk()))).append(", \"transitions.ak\": ")
                .append(q(sha256(e.transitionsAk()))).append("},\n");
        var methods = new ArrayList<String>();
        for (AikenEmitter.Function f : e.functions()) {
            var params = new ArrayList<String>();
            for (AikenEmitter.Param prm : f.params()) params.add(param(types, c, p, prm));
            String rj, ra;
            switch (f.returns()) {
                case "record" -> {
                    rj = c + "." + f.record();
                    ra = f.record();
                }
                case "payouts" -> {
                    rj = "JulcList<Payout>";
                    ra = "List<Payout>";
                }
                case "sends" -> {
                    rj = "JulcList<Send>";
                    ra = "List<Send>";
                }
                default -> {
                    rj = javaType(c, f.result(), false);
                    ra = AikenEmitter.type(f.result());
                    addType(types, c, f.result());
                }
            }
            types.put(rj, ra);
            methods.add("    {\"method\": " + q(f.method()) + ", \"kind\": " + q(kind(f.kind())) + ", \"function\": "
                    + q(f.function()) + ",\n     \"params\": [" + String.join(", ", params) + "],\n     \"hasCtx\": " + f.hasCtx()
                    + ", \"returns\": {\"kind\": " + q(f.returns()) + (f.record() != null ? ", \"record\": " + q(f.record()) : "")
                    + ", \"javaType\": " + q(rj) + ", \"type\": " + q(ra) + "}}");
        }
        // The result records' components (their Java texts too: JulcList<Send>, Value, …).
        var results = new ArrayList<String>();
        for (AikenEmitter.ResultRecord r : e.records()) {
            types.put(c + "." + r.name(), r.name());
            var comps = new ArrayList<String>();
            for (var comp : r.components()) {
                comps.add("{\"name\": " + q(comp.getKey()) + ", \"type\": " + q(comp.getValue()) + "}");
                String jt = switch (comp.getKey()) {
                    // M3a: an owned method's record holds its object (AccountOutcome's state is an Account). The Java
                    // record is the declared type's (Effects.stateOf), never one spelled from its Aiken name, which may be
                    // renamed (#262 C301: an owned Input is Input__ in Aiken, Safes.Input in Java).
                    case "state" -> c + "." + Effects.stateOf(p, r.name());
                    case "payouts" -> "JulcList<Payout>";
                    case "sends" -> "JulcList<Send>";
                    case "deposits" -> "JulcList<Deposit>";
                    case "events" -> "JulcList<" + c + "." + Ir.EVENT + ">";
                    default -> "Value";
                };
                types.put(jt, comp.getValue());
            }
            results.add("    " + q(r.name()) + ": [" + String.join(", ", comps) + "]");
        }
        var invariants = new ArrayList<String>();
        for (AikenEmitter.InvariantFn inv : e.invariants()) {
            var params = new ArrayList<String>();
            for (AikenEmitter.Param prm : inv.params()) params.add(param(types, c, p, prm));
            invariants.add("    {\"name\": " + q(inv.name()) + ", \"function\": " + q(inv.function()) + ", \"params\": [" + String.join(", ", params) + "]"
                    + (v3 ? ", \"owned\": " + (inv.owned() == null ? "null" : q(inv.owned())) : "") + "}");
        }
        // M3 (review C4 on #243): every ledger type the handlers and helpers can name, not only their signatures': a body
        // reaches a ledger value only through a signature's fields (p.governanceAction, its Rational, a LedgerMap and its
        // Credential, a delegation's Delegatee and DRep), so the closure over the methods' and helpers' signatures holds
        // each type a body or helper names. M1 and M2 contracts have none: their bindings are unchanged.
        var ledger = new LinkedHashSet<Ty>();
        if (v3) {
            for (AikenEmitter.Function f : e.functions()) {
                for (AikenEmitter.Param prm : f.params()) if (prm.type() != null) ledgerTypes(prm.type(), false, ledger);
                if (f.result() != null) ledgerTypes(f.result(), false, ledger);
            }
            for (Ir.Fn f : p.fns()) {
                for (Ir.Local l : f.params()) ledgerTypes(l.type, false, ledger);
                ledgerTypes(f.ret(), false, ledger);
            }
            // Review C12 on #243: and every type a body names (locals, match bindings, expressions).
            for (Ty t : AikenGate.types(p)) ledgerTypes(t, false, ledger);
            for (Ty t : ledger) addType(types, c, t);
        }
        var ts = new ArrayList<String>();
        types.forEach((k, v) -> ts.add("    " + q(k) + ": " + q(v)));
        out.append("  \"types\": {\n").append(String.join(",\n", ts)).append("\n  },\n");
        // The modules of the library types the types name.
        var modules = new TreeMap<String, String>();
        for (String v : types.values()) {
            AikenEmitter.LIB_TYPES.forEach((t, m) -> {
                if (java.util.regex.Pattern.compile("\\b" + t + "\\b").matcher(v).find()) modules.put(t, m);
            });
        }
        // M3: the purposes' ledger types the methods name, by their stdlib modules (from the types, never by text).
        for (AikenEmitter.Function f : e.functions()) for (AikenEmitter.Param prm : f.params()) if (prm.type() != null) govModules(prm.type(), modules);
        for (Ty t : ledger) govModules(t, modules);
        var tm = new ArrayList<String>();
        modules.forEach((k, v) -> tm.add(q(k) + ": " + q(v)));
        out.append("  \"typeModules\": {").append(String.join(", ", tm)).append("},\n");
        var vs = new ArrayList<String>();
        for (Ir.EnumType en : p.enums().values()) {
            int tag = 0;
            for (Ir.RecordType v : en.variants().values()) {
                vs.add("    {\"java\": " + q(c + "." + v.name()) + ", \"type\": " + q(AikenNames.own(en.name())) + ", \"constructor\": " + q(AikenNames.own(v.name()))
                        + ", \"tag\": " + (tag++) + "}");
            }
        }
        for (Ir.Library l : p.libraries()) {
            for (Ir.EnumType en : l.enums().values()) {
                int tag = 0;
                for (Ir.RecordType v : en.variants().values()) {
                    vs.add("    {\"java\": " + q(l.simpleName() + "." + v.name()) + ", \"type\": " + q(AikenNames.own(en.name())) + ", \"constructor\": "
                            + q(AikenNames.own(v.name())) + ", \"tag\": " + (tag++) + "}");
                }
            }
        }
        for (Ir.Foreign f : AikenEmitter.foreign(p)) {
            for (Ir.EnumType en : f.enums().values()) {
                int tag = 0;
                for (Ir.RecordType v : en.variants().values()) {
                    vs.add("    {\"java\": " + q(v.name()) + ", \"type\": " + q(AikenNames.typeName(en.name())) + ", \"constructor\": "
                            + q(AikenNames.typeName(v.name())) + ", \"tag\": " + (tag++) + "}");
                }
            }
        }
        out.append("  \"variants\": [").append(vs.isEmpty() ? "" : "\n" + String.join(",\n", vs) + "\n  ").append("],\n");
        // E8: each record's (and variant's) fields, so the validator generator reads state.<field> without repeating
        // AikenNames: the .jsc name, the Aiken field name and type, in declaration order (the constructor's field index).
        var fs = new ArrayList<String>();
        shapes.forEach((name, r) -> {
            var list = new ArrayList<String>();
            r.fields().forEach((f, t) -> list.add("{\"name\": " + q(f) + ", \"aiken\": " + q(AikenNames.field(f)) + ", \"type\": "
                    + q(AikenEmitter.type(t)) + "}"));
            fs.add("    " + q(name) + ": [" + String.join(", ", list) + "]");
        });
        for (AikenEmitter.ResultRecord r : e.records()) {
            var list = new ArrayList<String>();
            for (var comp : r.components()) list.add("{\"name\": " + q(comp.getKey()) + ", \"aiken\": " + q(comp.getKey()) + ", \"type\": " + q(comp.getValue()) + "}");
            fs.add("    " + q(r.name()) + ": [" + String.join(", ", list) + "]");
        }
        out.append("  \"fields\": {\n").append(String.join(",\n", fs)).append("\n  },\n");
        out.append("  \"params\": ").append(p.params() == null ? "null" : "{\"java\": " + q(c + "." + Ir.PARAMS) + ", \"type\": " + q(Ir.PARAMS) + "}")
                .append(",\n");
        // The events' type when a method's result carries them (an emit), as the processor reads it from the Java results:
        // a contract that declares an event and never emits it has none (the M2c five-way Aiken leg).
        boolean events = e.records().stream().anyMatch(r -> r.components().stream().anyMatch(comp -> comp.getKey().equals("events")));
        out.append("  \"events\": ").append(events ? "{\"java\": " + q(c + "." + Ir.EVENT) + ", \"type\": " + q(Ir.EVENT) + "}" : "null").append(",\n");
        out.append("  \"results\": {").append(results.isEmpty() ? "" : "\n" + String.join(",\n", results) + "\n  ").append("},\n");
        out.append("  \"methods\": [\n").append(String.join(",\n", methods)).append("\n  ],\n");
        out.append("  \"invariants\": [").append(invariants.isEmpty() ? "" : "\n" + String.join(",\n", invariants) + "\n  ").append("],\n");
        // M4: the .jsc libraries (dependency-first), each with the SHA-256 of its file as written: an edit of a library changes
        // the binding, so the contract's mark (and the manifest naming its Java as written) and its build record. Only with
        // libraries: the bindings of contracts without one are unchanged.
        if (!p.libraries().isEmpty()) {
            var libs = new ArrayList<String>();
            for (Ir.Library l : p.libraries()) {
                if (l.sourceSha256() == null || !l.sourceSha256().matches("[0-9a-f]{64}")) {
                    throw new IllegalStateException("the .jsc library " + l.fileName() + " has no SHA-256 of its source");
                }
                libs.add("    {\"fqcn\": " + q(l.qualified()) + ", \"source\": " + q(l.fileName()) + ", \"sha256\": " + q(l.sourceSha256()) + "}");
            }
            out.append("  \"libraries\": [\n").append(String.join(",\n", libs)).append("\n  ],\n");
        }
        var foreign = new ArrayList<String>();
        for (Ir.Foreign f : AikenEmitter.foreign(p)) {
            foreign.add("    {\"contract\": " + q(f.name()) + ", \"fqcn\": " + q(f.pkg() + "." + f.name()) + ", \"state\": "
                    + q(AikenNames.typeName(f.state().name())) + "}");
        }
        out.append("  \"foreign\": [").append(foreign.isEmpty() ? "" : "\n" + String.join(",\n", foreign) + "\n  ").append("]").append(v3 ? ",\n" : "\n");
        if (v3) {
            // M3: the owned records, in declaration order (the Holding tags, ContractIR.owned).
            var owned = new ArrayList<String>();
            for (String o : p.owned()) owned.add("{\"java\": " + q(javaType(c, new Ty.Rec(o), false)) + ", \"type\": " + q(AikenNames.typeName(o)) + "}");
            out.append("  \"owned\": [").append(String.join(", ", owned)).append("]\n");
        }
        out.append("}\n");
        return out.toString();
    }

    /** A parameter's entry, its types recorded. */
    private static String param(Map<String, String> types, String c, Ir.Program p, AikenEmitter.Param prm) {
        String jt, at;
        switch (prm.role()) {
            case "ctx" -> {
                jt = "Ctx";
                at = "Ctx";
            }
            case "funds" -> {
                jt = "Funds";
                at = "Funds";
            }
            default -> {
                jt = javaType(c, prm.type(), false);
                at = AikenEmitter.type(prm.type());
                addType(types, c, prm.type());
            }
        }
        types.put(jt, at);
        String extra = "";
        if (prm.role().equals("reads") || prm.role().equals("prior")) {
            String contract = ((Ty.Rec) prm.type()).name();
            extra = ", \"reads\": " + q(prm.reads()) + ", \"contract\": " + q(contract.substring(0, contract.indexOf('.')));
        }
        return "{\"java\": " + q(prm.java()) + ", \"javaType\": " + q(jt) + ", \"aiken\": " + q(prm.aiken()) + ", \"type\": " + q(at)
                + ", \"role\": " + q(prm.role()) + extra + "}";
    }

    /** Adds {@code t} and every type it contains. */
    private static void addType(Map<String, String> types, String c, Ty t) {
        types.put(javaType(c, t, false), AikenEmitter.type(t));
        switch (t) {
            case Ty.ListT l -> {
                types.put(javaType(c, l.elem(), true), AikenEmitter.type(l.elem()));
                addType(types, c, l.elem());
            }
            case Ty.OptT o -> {
                types.put(javaType(c, o.elem(), true), AikenEmitter.type(o.elem()));
                addType(types, c, o.elem());
            }
            case Ty.MapT m -> {
                types.put(javaType(c, m.val(), true), AikenEmitter.type(m.val()));
                addType(types, c, m.val());
            }
            case Ty.LedgerMapT m -> {
                types.put(javaType(c, m.key(), true), AikenEmitter.type(m.key()));
                types.put(javaType(c, m.val(), true), AikenEmitter.type(m.val()));
            }
            default -> { }
        }
    }

    /**
     * Adds to {@code into} each type in {@code t} that is or holds a ledger type, and, transitively, the types of every
     * ledger type's fields (its constructors' for a sum); {@code inside}: {@code t} is such a field, so it is added as
     * well (a ProposalProcedure's Credential, a ProtocolVersion's Int). Whether {@code t} holds a ledger type.
     */
    private static boolean ledgerTypes(Ty t, boolean inside, Set<Ty> into) {
        boolean holds = switch (t) {
            case Ty.Gov g when g.equals(Gov.DATA) -> false;
            case Ty.Gov g -> {
                if (!into.contains(t)) {
                    into.add(t);
                    var ctors = new ArrayList<Gov.Ctor>();
                    if (Gov.SUMS.containsKey(g.name())) ctors.addAll(Gov.SUMS.get(g.name()));
                    if (Gov.RECORDS.containsKey(g.name())) ctors.add(Gov.RECORDS.get(g.name()));
                    for (Gov.Ctor k : ctors) for (Gov.Field f : k.fields()) ledgerTypes(f.type(), true, into);
                }
                yield true;
            }
            case Ty.LedgerMapT m -> {
                ledgerTypes(m.key(), true, into);
                ledgerTypes(m.val(), true, into);
                yield true;
            }
            case Ty.ListT l -> ledgerTypes(l.elem(), inside, into);
            case Ty.OptT o -> ledgerTypes(o.elem(), inside, into);
            default -> false;
        };
        // The opaque PlutusData field (ParameterChange.parameters) is no binding type: no body binds it (JSC1320), review R7.
        if (holds || inside && !(t instanceof Ty.Prim) && !t.equals(Gov.DATA)) into.add(t);
        return holds;
    }

    /** The schema of {@link #libraryTypesJson}. */
    static final String LIBRARY_TYPES_SCHEMA = "joust.aiken.library-types/1";

    /**
     * Every type a binding may place outside the contract's types module, each with its Java class, its Aiken name and
     * its module (review C8/R7 on #243): {@link AikenEmitter#LIB_TYPES} and {@link AikenGov}'s ledger types, the single
     * source. Written to julc-state-aiken's {@code META-INF/joust/aiken/library-types.json}, which the processor's reader
     * consumes ({@code org.julclang.state.aiken.LibraryTypes}); JscV2AikenLibraryTypesTest fails when that file is stale.
     */
    static String libraryTypesJson() {
        var rows = new TreeMap<String, String[]>();
        AikenEmitter.LIB_TYPES.forEach((aiken, module) -> rows.put(JavaEmitter.TYPES.get(aiken), new String[]{aiken, module}));
        for (String julc : AikenGov.TYPES.keySet()) {
            rows.put("org.julclang.ledger." + julc, new String[]{AikenGov.name(julc), AikenGov.module(julc)});
        }
        var out = new StringBuilder("{\n");
        out.append("  \"schema\": ").append(q(LIBRARY_TYPES_SCHEMA)).append(",\n");
        out.append("  \"source\": \"julc-state-dsl: AikenEmitter.LIB_TYPES and AikenGov.TYPES (AikenBinding.libraryTypesJson). Generated: run ")
                .append("JscV2AikenLibraryTypesTest with -Djsc.writeAikenGolden=true\",\n");
        out.append("  \"types\": [\n");
        var lines = new ArrayList<String>();
        rows.forEach((java, r) -> lines.add("    {\"java\": " + q(java) + ", \"aiken\": " + q(r[0]) + ", \"module\": " + q(r[1]) + "}"));
        out.append(String.join(",\n", lines)).append("\n  ]\n}\n");
        return out.toString();
    }

    /** The stdlib modules of the purposes' ledger types in {@code t} (M3). */
    private static void govModules(Ty t, Map<String, String> into) {
        switch (t) {
            case Ty.Gov g -> {
                if (!g.equals(Gov.DATA)) into.put(AikenGov.name(g.name()), AikenGov.module(g.name()));
            }
            case Ty.ListT l -> govModules(l.elem(), into);
            case Ty.OptT o -> govModules(o.elem(), into);
            case Ty.LedgerMapT m -> {
                govModules(m.key(), into);
                govModules(m.val(), into);
            }
            default -> { }
        }
    }

    /** The Java type text the processor renders for a {@code .jsc} type ({@code boxed} in a type argument). */
    static String javaType(String contract, Ty t, boolean boxed) {
        return switch (t) {
            case Ty.Prim pr -> switch (pr.name()) {
                case "Int" -> "BigInteger";
                case "Bool" -> boxed ? "Boolean" : "boolean";
                default -> "byte[]";
            };
            case Ty.ListT l -> "JulcList<" + javaType(contract, l.elem(), true) + ">";
            case Ty.OptT o -> "Optional<" + javaType(contract, o.elem(), true) + ">";
            // An imported contract's type is nested in its own class (Tips.State).
            // M4: a .jsc library's type is nested in its @OnchainLibrary class (Fees.Line).
            case Ty.Rec r -> Ty.foreign(r.name()) ? r.name() : owner(contract, r.name()) + "." + r.name();
            case Ty.EnumT e -> Ty.foreign(e.name()) ? e.name() : owner(contract, e.name()) + "." + e.name();
            case Ty.MapT m -> "JulcMap<byte[], " + javaType(contract, m.val(), true) + ">";
            case Ty.Ledger l -> l.name();
            case Ty.Instance i -> "ForeignInstance";
            case Ty.DepositT d -> d.memo() == null ? "DepositClaim" : contract + ".Deposit__" + Ty.mangle(d.memo());
            // M3: JuLC's ledger types by simple name (org.julclang.ledger), a LedgerMap as JuLC's JulcMap.
            case Ty.Gov g -> g.equals(Gov.DATA) ? "PlutusData" : g.name();
            case Ty.LedgerMapT m -> "JulcMap<" + javaType(contract, m.key(), true) + ", " + javaType(contract, m.val(), true) + ">";
            // M4: a BigMap is julc-state-api's MerkleMap whatever its key and value types (JavaEmitter's lowering).
            case Ty.BigMapT m -> "MerkleMap";
            default -> throw new IllegalStateException("not ported: " + Ty.show(t));
        };
    }

    private static void field(StringBuilder out, String k, String v, boolean comma) {
        out.append("  ").append(q(k)).append(": ").append(q(v)).append(comma ? ",\n" : "\n");
    }

    /** A JSON string. */
    static String q(String s) {
        var out = new StringBuilder("\"");
        for (char ch : s.toCharArray()) {
            switch (ch) {
                case '"' -> out.append("\\\"");
                case '\\' -> out.append("\\\\");
                case '\n' -> out.append("\\n");
                default -> {
                    if (ch < 0x20) out.append(String.format(java.util.Locale.ROOT, "\\u%04x", (int) ch));
                    else out.append(ch);
                }
            }
        }
        return out.append('"').toString();
    }

    /** The lower-case hex SHA-256 of a text's UTF-8 bytes. */
    static String sha256(String text) {
        try {
            byte[] h = MessageDigest.getInstance("SHA-256").digest(text.getBytes(StandardCharsets.UTF_8));
            var out = new StringBuilder();
            for (byte b : h) out.append(String.format(java.util.Locale.ROOT, "%02x", b & 0xff));
            return out.toString();
        } catch (java.security.NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}
