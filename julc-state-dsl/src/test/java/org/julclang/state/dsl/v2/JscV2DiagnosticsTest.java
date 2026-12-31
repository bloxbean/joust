package org.julclang.state.dsl.v2;

import org.julclang.state.dsl.JscException;
import org.julclang.state.dsl.JscMain;
import org.junit.jupiter.api.Test;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.regex.Pattern;

import static org.junit.jupiter.api.Assertions.*;

/**
 * ADR-0018 D12 and J5: every {@code .jsc} 2 error and warning carries a stable code, and the catalogue
 * ({@code docs/reference/jsc-2-diagnostics.md}) lists exactly the codes the front end raises, each with one severity.
 */
class JscV2DiagnosticsTest {

    static final Path V2 = Path.of("src/main/java/org/julclang/state/dsl/v2");
    static final Pattern CODE = Pattern.compile("\"(JSC\\d{4})\"");

    static String source(String f) throws Exception {
        return Files.readString(V2.resolve(f));
    }

    @Test
    void everyDiagnosticHasACode_andTheCatalogueListsExactlyThem() throws Exception {
        var used = new TreeMap<String, String>();   // code -> severity
        var raisedIn = new TreeMap<String, java.util.Set<String>>();   // code -> source files (review r3: no code reused)
        for (String f : List.of("Lexer.java", "Parser.java", "Depth.java", "Checker.java", "ProofChecker.java", "JscV2.java", "AikenGate.java", "AikenNames.java",
                "AikenEmitter.java", "AikenStd.java", "AikenBinding.java")) {
            String s = source(f);
            // Every exception the front end builds goes through Pos.error(code, …) or the coded constructor.
            var bare = Pattern.compile("new JscException\\(([^\"]*?), \"(?!JSC)").matcher(s);
            while (bare.find()) {
                // A re-raise keeps the caught refusal's code: at its own position (e.line), or placed elsewhere with its code
                // (e.code: ADR-0026 M4, a library's refusal at the importer's import of that library).
                if (!bare.group(1).contains("e.line") && !bare.group(1).endsWith(", e.code")) fail(f + ": an exception without a code: " + bare.group());
            }
            var m = Pattern.compile("(\\.error\\(|new JscException\\([^,]+, [^,]+, |\\bwarn\\([^,]+, )\"(JSC\\d{4})\"").matcher(s);
            while (m.find()) {
                String sev = m.group(1).startsWith("warn") ? "warning" : "error";
                raisedIn.computeIfAbsent(m.group(2), k -> new java.util.TreeSet<>()).add(f);
                String prior = used.put(m.group(2), sev);
                assertTrue(prior == null || prior.equals(sev), m.group(2) + " is both an error and a warning");
            }
            int calls = count(s, "\\.error\\(") + count(s, "\\bwarn\\([^)]");
            int coded = count(s, "\\.error\\(\"JSC") + count(s, "\\bwarn\\([^,]+, \"JSC");
            assertEquals(calls - count(s, "void warn\\("), coded, f + ": every error(…) and warn(…) names its code");
        }
        // The build's own (JscMain): the ABI manifest check.
        for (String f : List.of("JscMain.java")) {
            String src = Files.readString(Path.of("src/main/java/org/julclang/state/dsl/" + f));
            var main = Pattern.compile("error\\[(JSC\\d{4})\\]|new JscException\\([^,]+, [^,]+, \"(JSC\\d{4})\"").matcher(src);
            while (main.find()) used.put(main.group(1) != null ? main.group(1) : main.group(2), "error");
            var warning = Pattern.compile("new Warning\\([^,]+, [^,]+, \"(JSC\\d{4})\"").matcher(src);
            while (warning.find()) used.put(warning.group(1), "warning");
        }
        // The toolchain's: the manifest checked against the processor's description.
        String toolchain = Files.readString(Path.of("../julc-state-toolchain/src/main/java/org/julclang/state/toolchain/Toolchain.java"));
        var tool = Pattern.compile("\"(JSC\\d{4})\"").matcher(toolchain);
        while (tool.find()) used.put(tool.group(1), "error");
        // M3 final pass: the toolchain's warnings (a Diagnostic of Severity.WARNING naming its code), JSC9015.
        var toolWarning = Pattern.compile("new Diagnostic\\(Severity\\.WARNING[^;]*?\"(JSC\\d{4})\"").matcher(toolchain);
        while (toolWarning.find()) used.put(toolWarning.group(1), "warning");
        // ADR-0026 §7: the Aiken backend's codes raised after generateJsc, by the processor and the toolchain (their own PRs of
        // the stack, which add their sources here when they land).
        for (String code : AIKEN_PENDING) used.putIfAbsent(code, "error");
        // One code, one rule: a code is raised from one file (JSC0930, nested patterns, is the parser's and the checker's).
        raisedIn.forEach((code, in) -> assertTrue(in.size() == 1 || code.equals("JSC0930"), code + " is raised in " + in));
        assertTrue(used.size() > 200, "codes found: " + used.size());
        String doc = Files.readString(Path.of("../docs/reference/jsc-2-diagnostics.md"));
        var listed = new TreeMap<String, String>();
        var row = Pattern.compile("^\\| (JSC\\d{4}) \\| (error|warning) \\|", Pattern.MULTILINE).matcher(doc);
        while (row.find()) assertNull(listed.put(row.group(1), row.group(2)), row.group(1) + " is listed twice");
        assertEquals(used, listed, "the catalogue lists exactly the codes the front end raises, with their severities");
    }

    /** ADR-0026 §7: codes of the Aiken backend raised outside this module (compiler, stdlib, compile errors, binding files). */
    static final List<String> AIKEN_PENDING = List.of("JSC1401", "JSC1403", "JSC1404", "JSC1405");

    static int count(String s, String regex) {
        var m = Pattern.compile(regex).matcher(s);
        int n = 0;
        while (m.find()) n++;
        return n;
    }

    @Test
    void codesReachTheMessages() {
        var e = assertThrows(JscException.class, () -> JscV2.lower("jsc 1\npackage t\ncontract C {\n  state { n: Int }\n"
                + "  init() { let x = 1\n return { n: 0 } }\n}\n", "C.jsc"));
        assertNotNull(e.code);
        assertTrue(e.format("C.jsc").startsWith("C.jsc:5:12: error[" + e.code + "]: values are immutable"), e.format("C.jsc"));
        var w = JscMain.lowerWithWarnings("jsc 1\npackage t\ncontract C {\n  state { owner: Key, last: Int }\n"
                + "  init() { return { owner: caller, last: 0 } }\n  action a() { return { ...state, last: validFrom } }\n}\n", "C.jsc");
        assertEquals(1, w.diagnostics().size());
        assertTrue(w.warnings().get(0).matches("C\\.jsc:6:41: warning\\[JSC9\\d{3}\\]: a stores a value of the validity window in last.*"),
                w.warnings().get(0));
    }

    @Test
    void theSameRuleHasTheSameCodeEverywhere() {
        var codes = new TreeSet<String>();
        for (String src : List.of("action a() { require(validFrom < deadline, \"x\")\n return state }",
                "action a() { require(xs.all(d => validFrom < d), \"x\")\n return state }",
                "action a() { require(validFrom == deadline, \"x\")\n return state }")) {
            var e = assertThrows(JscException.class, () -> JscV2.lower(JscV2CheckerTest.contract(src), "T.jsc"));
            codes.add(e.code);
        }
        assertEquals(1, codes.size(), codes.toString());
    }
}
