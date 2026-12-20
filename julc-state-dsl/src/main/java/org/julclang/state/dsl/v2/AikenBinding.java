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

    /** The binding of {@code p} (emitted as {@code e}). */
    static String json(Ir.Program p, AikenEmitter.Emitted e) {
        String c = p.name();
        var types = new TreeMap<String, String>();
        // Every named shape: the state, records, enums' variants, the params, the imported contracts' types.
        var shapes = new LinkedHashMap<String, Ir.RecordType>();
        shapes.put("State", p.state());
        for (Ir.RecordType r : p.records().values()) shapes.put(r.name(), r);
        for (Ir.EnumType en : p.enums().values()) for (Ir.RecordType v : en.variants().values()) shapes.put(v.name(), v);
        if (p.params() != null) shapes.put(Ir.PARAMS, p.params());
        for (Ir.Foreign f : p.contracts().values()) {
            shapes.put(AikenNames.typeName(f.state().name()), f.state());
            for (Ir.RecordType r : f.records().values()) shapes.put(AikenNames.typeName(r.name()), r);
            for (Ir.EnumType en : f.enums().values()) for (Ir.RecordType v : en.variants().values()) shapes.put(AikenNames.typeName(v.name()), v);
        }
        types.put(javaType(c, Ty.STATE, false), "State");
        for (Ir.RecordType r : p.records().values()) types.put(javaType(c, new Ty.Rec(r.name()), false), r.name());
        if (p.params() != null) types.put(javaType(c, new Ty.Rec(Ir.PARAMS), false), Ir.PARAMS);
        for (Ir.Foreign f : p.contracts().values()) {
            types.put(javaType(c, new Ty.Rec(f.state().name()), false), AikenNames.typeName(f.state().name()));
            for (Ir.RecordType r : f.records().values()) types.put(javaType(c, new Ty.Rec(r.name()), false), AikenNames.typeName(r.name()));
            for (Ir.EnumType en : f.enums().values()) types.put(javaType(c, new Ty.EnumT(en.name()), false), AikenNames.typeName(en.name()));
        }
        for (Ir.EnumType en : p.enums().values()) types.put(javaType(c, new Ty.EnumT(en.name()), false), en.name());
        shapes.values().forEach(r -> r.fields().values().forEach(t -> addType(types, c, t)));
        var out = new StringBuilder("{\n");
        field(out, "schema", SCHEMA, true);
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
                default -> {
                    rj = javaType(c, f.result(), false);
                    ra = AikenEmitter.type(f.result());
                    addType(types, c, f.result());
                }
            }
            types.put(rj, ra);
            methods.add("    {\"method\": " + q(f.method()) + ", \"kind\": " + q(f.kind().name().toLowerCase(java.util.Locale.ROOT)) + ", \"function\": "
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
                    case "state" -> c + ".State";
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
            invariants.add("    {\"name\": " + q(inv.name()) + ", \"function\": " + q(inv.function()) + ", \"params\": [" + String.join(", ", params) + "]}");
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
        var tm = new ArrayList<String>();
        modules.forEach((k, v) -> tm.add(q(k) + ": " + q(v)));
        out.append("  \"typeModules\": {").append(String.join(", ", tm)).append("},\n");
        var vs = new ArrayList<String>();
        for (Ir.EnumType en : p.enums().values()) {
            int tag = 0;
            for (Ir.RecordType v : en.variants().values()) {
                vs.add("    {\"java\": " + q(c + "." + v.name()) + ", \"type\": " + q(en.name()) + ", \"constructor\": " + q(v.name())
                        + ", \"tag\": " + (tag++) + "}");
            }
        }
        for (Ir.Foreign f : p.contracts().values()) {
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
        var foreign = new ArrayList<String>();
        for (Ir.Foreign f : p.contracts().values()) {
            foreign.add("    {\"contract\": " + q(f.name()) + ", \"fqcn\": " + q(f.pkg() + "." + f.name()) + ", \"state\": "
                    + q(AikenNames.typeName(f.state().name())) + "}");
        }
        out.append("  \"foreign\": [").append(foreign.isEmpty() ? "" : "\n" + String.join(",\n", foreign) + "\n  ").append("]\n}\n");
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
        if (prm.role().equals("reads")) {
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
            case Ty.Rec r -> Ty.foreign(r.name()) ? r.name() : contract + "." + r.name();
            case Ty.EnumT e -> Ty.foreign(e.name()) ? e.name() : contract + "." + e.name();
            case Ty.MapT m -> "JulcMap<byte[], " + javaType(contract, m.val(), true) + ">";
            case Ty.Ledger l -> l.name();
            case Ty.Instance i -> "ForeignInstance";
            case Ty.DepositT d -> d.memo() == null ? "DepositClaim" : contract + ".Deposit__" + Ty.mangle(d.memo());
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
