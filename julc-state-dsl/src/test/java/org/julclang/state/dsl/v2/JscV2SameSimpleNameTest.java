package org.julclang.state.dsl.v2;

import org.julclang.state.dsl.JscException;
import org.junit.jupiter.api.Test;

import java.util.LinkedHashMap;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

/**
 * ADR-0026 r28 (decision 6 on M4b's refusals): AikenContracts refuses a binding whose contract, imported contracts and
 * .jsc libraries share a simple class name ("two imported contracts named …", "two classes named … among a contract, its
 * imported contracts and its .jsc libraries"). Each such build is refused first by the checker, on both backends (the
 * JuLC lowering, {@link JscV2#lower}, and the Aiken one, {@link JscV2#lowerAiken}, with the same diagnostic), so that
 * refusal never decides anything JuLC builds. The cases, and the checker's code for each:
 * <ol>
 *   <li>two imported contracts named {@code Counter} (two packages): JSC0744, "the contract Counter is imported twice";</li>
 *   <li>a library whose class is the contract's ({@code main.jsc} in contract {@code Main}): JSC0709, "the library
 *       app/main.jsc is the class Main, the contract's name";</li>
 *   <li>a library whose class is an imported contract's ({@code counter.jsc} beside {@code import contract { Counter }}):
 *       JSC0744, "the imported contract Counter has the name of a library's class in this build";</li>
 *   <li>two libraries of one class in two packages ({@code x/fees.jsc}, {@code y/fees.jsc}): JSC0709, "… are both classes
 *       named Fees".</li>
 * </ol>
 */
class JscV2SameSimpleNameTest {

    static String counter(String pkg) {
        return """
                jsc 1
                package %s

                contract Counter {
                  state { owner: Key, n: Int }
                  init() { return { owner: caller, n: 0 } }
                  action bump() only owner { return { ...state, n: n + 1 } }
                }
                """.formatted(pkg);
    }

    static String library(String pkg) {
        return """
                jsc 1
                library %s

                fn twice(n: Int): Int = n * 2
                """.formatted(pkg);
    }

    static String main(String imports, String params, String body) {
        return """
                jsc 1
                package app

                %s

                contract Main {
                  %s
                  state { owner: Key, n: Int }
                  init() { return { owner: caller, n: 0 } }
                  action bump() only owner { return { ...state, n: %s } }
                }
                """.formatted(imports, params, body);
    }

    /** Refused on both backends with one diagnostic; returns it. */
    static JscException refusedOnBoth(Map<String, String> files) {
        String id = "app/Main.jsc";
        var julc = assertThrows(JscException.class, () -> JscV2.lower(files.get(id), "Main.jsc", id, JscModules.of(files)));
        var aiken = assertThrows(JscException.class, () -> JscV2.lowerAiken(files.get(id), "Main.jsc", id, JscModules.of(files), JavaLibraries.NONE));
        assertEquals(julc.format("Main.jsc"), aiken.format("Main.jsc"), "the same refusal on both backends");
        assertFalse(julc.code.startsWith("JSC14"), "a checker refusal, not the Aiken backend's: " + julc.format("Main.jsc"));
        return julc;
    }

    @Test
    void twoImportedContractsOfOneName_areRefusedByTheChecker() {
        var files = new LinkedHashMap<String, String>();
        files.put("app/a/Counter.jsc", counter("app.a"));
        files.put("app/b/Counter.jsc", counter("app.b"));
        files.put("app/Main.jsc", main("import contract { Counter } from \"./a/Counter.jsc\"\nimport contract { Counter } from \"./b/Counter.jsc\"",
                "params { one: Instance<Counter> }", "n + 1"));
        var e = refusedOnBoth(files);
        System.out.println("[same simple name] two imported contracts: " + e.format("Main.jsc"));
        assertEquals("JSC0744", e.code);
        assertTrue(e.getMessage().contains("the contract Counter is imported twice"), e.getMessage());
    }

    @Test
    void aLibraryWhoseClassIsTheContracts_isRefusedByTheChecker() {
        var files = new LinkedHashMap<String, String>();
        files.put("app/main.jsc", library("app"));
        files.put("app/Main.jsc", main("import { twice } from \"./main.jsc\"", "", "twice(n)"));
        var e = refusedOnBoth(files);
        System.out.println("[same simple name] a library named like the contract: " + e.format("Main.jsc"));
        assertEquals("JSC0709", e.code);
        assertTrue(e.getMessage().contains("is the class Main, the contract's name"), e.getMessage());
    }

    @Test
    void aLibraryWhoseClassIsAnImportedContracts_isRefusedByTheChecker() {
        var files = new LinkedHashMap<String, String>();
        files.put("app/c/Counter.jsc", counter("app.c"));
        files.put("app/counter.jsc", library("app"));
        files.put("app/Main.jsc", main("import contract { Counter } from \"./c/Counter.jsc\"\nimport { twice } from \"./counter.jsc\"",
                "params { one: Instance<Counter> }", "twice(n)"));
        var e = refusedOnBoth(files);
        System.out.println("[same simple name] a library named like an imported contract: " + e.format("Main.jsc"));
        assertEquals("JSC0744", e.code);
        assertTrue(e.getMessage().contains("the imported contract Counter has the name of a library's class"), e.getMessage());
    }

    @Test
    void twoLibrariesOfOneClass_areRefusedByTheChecker() {
        var files = new LinkedHashMap<String, String>();
        files.put("app/x/fees.jsc", library("app.x"));
        files.put("app/y/fees.jsc", library("app.y").replace("twice", "thrice").replace("n * 2", "n * 3"));
        files.put("app/Main.jsc", main("import { twice } from \"./x/fees.jsc\"\nimport { thrice } from \"./y/fees.jsc\"", "", "twice(thrice(n))"));
        var e = refusedOnBoth(files);
        System.out.println("[same simple name] two libraries of one class: " + e.format("Main.jsc"));
        assertEquals("JSC0709", e.code);
        assertTrue(e.getMessage().contains("are both classes named Fees"), e.getMessage());
    }
}
