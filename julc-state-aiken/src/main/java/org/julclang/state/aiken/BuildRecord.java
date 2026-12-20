package org.julclang.state.aiken;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * The build record of an Aiken-built contract (ADR-0026 D6), {@code META-INF/joust/onchain/<pkg>.<Name>.json}: which
 * compiler, stdlib, support library and trace level produced which script. It lives outside the description namespace
 * ({@code META-INF/joust/*.json}, scanned non-recursively by description consumers, F18).
 * <pre>
 * {"backend": "aiken", "compiler": {"version", "sha256"}, "stdlib": {"version", "treeHash"},
 *  "supportLibrary": {"joustVersion", "treeHash"}, "traceLevel", "scriptHash"}
 * </pre>
 *
 * @param compilerVersion the version the compiler reported ({@code v1.1.23+8949565})
 * @param compilerSha256  the SHA-256 of the binary that ran
 * @param stdlibVersion   the vendored stdlib's tag
 * @param stdlibTreeHash  its tree hash
 * @param joustVersion    the JOUST version the support library came with
 * @param supportTreeHash the support library's tree hash (its {@code lib/joust/*.ak} files)
 * @param traceLevel      Aiken's trace level: {@code compact} for JOUST builds (traced or not: a traced build's generated
 *                        validator also names its checks, which its script hash records), {@code silent} in runner tests
 * @param scriptHash      Aiken's hash of the (unapplied) script
 */
public record BuildRecord(String compilerVersion, String compilerSha256, String stdlibVersion, String stdlibTreeHash,
                          String joustVersion, String supportTreeHash, String traceLevel, String scriptHash) {

    /** The value of {@code backend}. */
    public static final String BACKEND = "aiken";

    /** The resource the record of the contract {@code pkg.name} is written to. */
    public static String resourcePath(String pkg, String name) {
        return "META-INF/joust/onchain/" + (pkg == null || pkg.isEmpty() ? "" : pkg + ".") + name + ".json";
    }

    /** The record as JSON, in the field order above. */
    public String json() {
        var m = new LinkedHashMap<String, Object>();
        m.put("backend", BACKEND);
        m.put("compiler", ordered("version", compilerVersion, "sha256", compilerSha256));
        m.put("stdlib", ordered("version", stdlibVersion, "treeHash", stdlibTreeHash));
        m.put("supportLibrary", ordered("joustVersion", joustVersion, "treeHash", supportTreeHash));
        m.put("traceLevel", traceLevel);
        m.put("scriptHash", scriptHash);
        return Json.write(m);
    }

    /** Reads a record written by {@link #json()}; refuses another backend. */
    @SuppressWarnings("unchecked")
    public static BuildRecord parse(String json) {
        Map<String, Object> m = Json.object(json);
        if (!BACKEND.equals(m.get("backend"))) throw new IllegalArgumentException("not an Aiken build record: backend " + m.get("backend"));
        var c = (Map<String, Object>) m.get("compiler");
        var s = (Map<String, Object>) m.get("stdlib");
        var l = (Map<String, Object>) m.get("supportLibrary");
        return new BuildRecord((String) c.get("version"), (String) c.get("sha256"), (String) s.get("version"), (String) s.get("treeHash"),
                (String) l.get("joustVersion"), (String) l.get("treeHash"), (String) m.get("traceLevel"), (String) m.get("scriptHash"));
    }

    private static Map<String, Object> ordered(String k1, Object v1, String k2, Object v2) {
        var m = new LinkedHashMap<String, Object>();
        m.put(k1, v1);
        m.put(k2, v2);
        return m;
    }
}
