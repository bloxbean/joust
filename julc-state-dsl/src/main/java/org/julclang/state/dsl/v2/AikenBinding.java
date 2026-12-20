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
 * Schema {@value #SCHEMA} (a change to it is a new version):
 * <ul>
 *   <li>{@code schema}, {@code contract} (the fqcn), {@code source} (the {@code .jsc} file name), {@code module} (the
 *       Aiken module path of the contract, {@code lib/<module>/…}), {@code modules} ({@code types}, {@code transitions});</li>
 *   <li>{@code files}: the SHA-256 of {@code types.ak} and {@code transitions.ak}, so a stale module cannot pair with
 *       this binding;</li>
 *   <li>{@code types}: for every Java type text that appears in the contract's state, records, enums and method
 *       signatures, as the processor renders it ({@code ContractReader}'s {@code render}: nested types under the contract
 *       class, {@code Counter2.State}, library types by simple name, generics included:
 *       {@code JulcList<Counter2.Share>}, {@code Optional<byte[]>}, {@code BigInteger}, {@code byte[]}, {@code boolean},
 *       {@code Ctx}, {@code JulcList<Payout>}), its Aiken type expression;</li>
 *   <li>{@code variants}: each enum variant's Java record and its Aiken type, constructor and tag;</li>
 *   <li>{@code fields}: by Aiken type or constructor name ({@code State}, each record, each enum variant), the fields in
 *       declaration order (each one's index in its constructor): {@code name} (the {@code .jsc} field, the Java record
 *       component), {@code aiken} (the Aiken field name, which may be escaped: {@code list} is {@code u_6c697374}) and
 *       {@code type} (its Aiken type);</li>
 *   <li>{@code methods}: per init, action, destroy and view, in source order: the method, its kind, the Aiken function in
 *       {@code transitions}, its parameters by position ({@code java}: the Java parameter's name, {@code s__} for the
 *       state and {@code ctx} for the transaction facts; {@code javaType}; {@code aiken}: the Aiken parameter's name;
 *       {@code type}: its Aiken type), {@code hasCtx}, and {@code returns} ({@code kind}: {@code state}, {@code outcome},
 *       {@code payouts} or {@code value}; {@code javaType}; {@code type}).</li>
 * </ul>
 * The SHA-256 of the file's bytes is written on the generated contract class as {@code @OnchainBinding(backend =
 * "aiken", sha256 = ...)} ({@link JscV2#ONCHAIN_BINDING}), only when the Aiken backend is selected (JuLC builds stay
 * byte-identical).
 */
final class AikenBinding {
    private AikenBinding() {}

    static final String SCHEMA = "joust.aiken.binding/1";

    /** The binding of {@code p} (emitted as {@code e}). */
    static String json(Ir.Program p, AikenEmitter.Emitted e) {
        String c = p.name();
        var types = new TreeMap<String, String>();
        for (Ir.RecordType r : allRecords(p)) {
            types.put(javaType(c, r == p.state() ? Ty.STATE : new Ty.Rec(r.name()), false), r == p.state() ? "State" : r.name());
            r.fields().values().forEach(t -> addType(types, c, t));
        }
        for (Ir.EnumType en : p.enums().values()) {
            types.put(javaType(c, new Ty.EnumT(en.name()), false), en.name());
            for (Ir.RecordType v : en.variants().values()) v.fields().values().forEach(t -> addType(types, c, t));
        }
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
            for (AikenEmitter.Param prm : f.params()) {
                String jt = prm.type() == null ? "Ctx" : javaType(c, prm.type(), false);
                String at = prm.type() == null ? "Ctx" : AikenEmitter.type(prm.type());
                types.put(jt, at);
                if (prm.type() != null) addType(types, c, prm.type());
                params.add("{\"java\": " + q(prm.java()) + ", \"javaType\": " + q(jt) + ", \"aiken\": " + q(prm.aiken()) + ", \"type\": " + q(at) + "}");
            }
            String rj, ra;
            switch (f.returns()) {
                case "outcome" -> {
                    rj = c + ".Outcome";
                    ra = "Outcome";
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
            if (f.returns().equals("outcome")) types.put("JulcList<Payout>", "List<Payout>");
            methods.add("    {\"method\": " + q(f.method()) + ", \"kind\": " + q(f.kind().name().toLowerCase(java.util.Locale.ROOT)) + ", \"function\": "
                    + q(f.function()) + ",\n     \"params\": [" + String.join(", ", params) + "],\n     \"hasCtx\": " + f.hasCtx()
                    + ", \"returns\": {\"kind\": " + q(f.returns()) + ", \"javaType\": " + q(rj) + ", \"type\": " + q(ra) + "}}");
        }
        var ts = new ArrayList<String>();
        types.forEach((k, v) -> ts.add("    " + q(k) + ": " + q(v)));
        out.append("  \"types\": {\n").append(String.join(",\n", ts)).append("\n  },\n");
        var vs = new ArrayList<String>();
        for (Ir.EnumType en : p.enums().values()) {
            int tag = 0;
            for (Ir.RecordType v : en.variants().values()) {
                vs.add("    {\"java\": " + q(c + "." + v.name()) + ", \"type\": " + q(en.name()) + ", \"constructor\": " + q(v.name())
                        + ", \"tag\": " + (tag++) + "}");
            }
        }
        out.append("  \"variants\": [").append(vs.isEmpty() ? "" : "\n" + String.join(",\n", vs) + "\n  ").append("],\n");
        // E8: each record's (and variant's) fields, so the validator generator reads state.<field> without repeating
        // AikenNames: the .jsc name, the Aiken field name and type, in declaration order (the constructor's field index).
        var fs = new ArrayList<String>();
        var shapes = new LinkedHashMap<String, Ir.RecordType>();
        shapes.put("State", p.state());
        for (Ir.RecordType r : p.records().values()) shapes.put(r.name(), r);
        for (Ir.EnumType en : p.enums().values()) for (Ir.RecordType v : en.variants().values()) shapes.put(v.name(), v);
        shapes.forEach((name, r) -> {
            var list = new ArrayList<String>();
            r.fields().forEach((f, t) -> list.add("{\"name\": " + q(f) + ", \"aiken\": " + q(AikenNames.field(f)) + ", \"type\": "
                    + q(AikenEmitter.type(t)) + "}"));
            fs.add("    " + q(name) + ": [" + String.join(", ", list) + "]");
        });
        out.append("  \"fields\": {\n").append(String.join(",\n", fs)).append("\n  },\n");
        out.append("  \"methods\": [\n").append(String.join(",\n", methods)).append("\n  ]\n}\n");
        return out.toString();
    }

    private static List<Ir.RecordType> allRecords(Ir.Program p) {
        var out = new ArrayList<Ir.RecordType>();
        out.add(p.state());
        out.addAll(p.records().values());
        return out;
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
            case Ty.Rec r -> contract + "." + r.name();
            case Ty.EnumT e -> contract + "." + e.name();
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
