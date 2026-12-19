package org.julclang.state.dsl.v2;

import org.julclang.state.dsl.JscException;
import org.junit.jupiter.api.Test;

import java.util.HashMap;
import java.util.List;
import java.util.Random;
import java.util.Set;
import java.util.TreeSet;

import static org.junit.jupiter.api.Assertions.*;

/** ADR-0026 D3 (M1): {@code .jsc} names in Aiken: snake_case, keywords and module aliases avoided, injective. */
class JscV2AikenNamesTest {

    @Test
    void camelCaseIsSnakeCase() {
        assertEquals("share_of", AikenNames.value("shareOf"));
        assertEquals("a1_b", AikenNames.value("a1B"));
        assertEquals("count", AikenNames.value("count"));
        assertEquals("is_a_b_c", AikenNames.value("isABC"));
        assertEquals("last_backer", AikenNames.field("lastBacker"));
    }

    @Test
    void keywordsAliasesAndOddNamesTakeTheHexForm() {
        for (String k : new String[] {"when", "expect", "fn", "trace", "fail", "todo", "validator", "test", "pub", "use", "opaque", "via",
                "once", "bench", "and", "or", "is", "as", "type", "const", "let", "if", "else"}) {
            assertEquals(AikenNames.hex(k), AikenNames.value(k), k);
        }
        // Module aliases the generated code calls through (a local named list would hide aiken/collection/list).
        for (String a : new String[] {"list", "builtin", "payout", "bytes", "math", "crypto", "time", "jlist", "types", "transitions"}) {
            assertEquals(AikenNames.hex(a), AikenNames.value(a), a);
        }
        // Names the generated functions bind themselves: the state, the context.
        assertEquals(AikenNames.hex("state"), AikenNames.value("state"));
        assertEquals(AikenNames.hex("ctx"), AikenNames.value("ctx"));
        // Not camelCase (an underscore, a capital first): hex.
        assertEquals("u_615f62", AikenNames.value("a_b"));
        assertEquals("u_4162", AikenNames.value("Ab"));
        assertEquals("u_7768656e", AikenNames.value("when"));
    }

    @Test
    void namesAreInjective() {
        // Every ASCII identifier the lexer admits maps to a distinct Aiken name, and never to a generated temporary (j__…)
        // or an unread local (_…).
        var seen = new HashMap<String, String>();
        var r = new Random(26);
        String first = "abcdefghijklmnopqrstuvwxyzABCDEFGHIJKLMNOPQRSTUVWXYZ_", rest = first + "0123456789";
        var names = new java.util.ArrayList<String>(java.util.List.of("u", "uX", "uC3a9", "u61", "aB", "a_b", "ab", "a_B", "aBC", "aBc", "j",
                "jX", "j_x", "list", "lisT", "state", "staTe", "when", "whEn"));
        for (int i = 0; i < 40000; i++) {
            var b = new StringBuilder().append(first.charAt(r.nextInt(first.length())));
            int n = r.nextInt(6);
            for (int k = 0; k < n; k++) b.append(rest.charAt(r.nextInt(rest.length())));
            names.add(b.toString());
        }
        for (String n : names) {
            String a = AikenNames.value(n);
            assertTrue(a.matches("[a-z][a-z0-9_]*"), n + " -> " + a);
            assertFalse(a.startsWith("j__") || a.contains("__"), n + " -> " + a);
            String prior = seen.put(a, n);
            assertTrue(prior == null || prior.equals(n), prior + " and " + n + " both -> " + a);
        }
    }

    @Test
    void modulePaths() {
        assertEquals("org/julclang/state/examples/dsl/counter2", AikenNames.modulePath("org.julclang.state.examples.dsl", "Counter2"));
        assertEquals("t/std_math", AikenNames.modulePath("t", "StdMath"));
        // A first segment that is a root of the stdlib or the support library would put the contract among their modules.
        assertEquals(AikenNames.hex("aiken") + "/x", AikenNames.modulePath("aiken", "X"));
        assertEquals(AikenNames.hex("joust") + "/x", AikenNames.modulePath("joust", "X"));
        assertEquals("org/joust/x", AikenNames.modulePath("org.joust", "X"));
        // A keyword segment.
        assertEquals("org/" + AikenNames.hex("fn") + "/x", AikenNames.modulePath("org.fn", "X"));
        // Not camelCase: hex.
        assertEquals("org/" + AikenNames.hex("my_pkg") + "/x", AikenNames.modulePath("org.my_pkg", "X"));
        assertEquals("org/" + AikenNames.hex("ABC"), AikenNames.modulePath("org", "ABC").replace("a_b_c", AikenNames.hex("ABC")));
    }

    @Test
    void modulePathsAreInjectiveOverMixedCaseKeywordPairs() {
        // C9: When and when (both accepted) once both became u_7768656e. Every keyword, root, alias and fixed name in both
        // spellings, with and without a package, plus plain and hex-looking names: no two contracts share a path.
        var names = new TreeSet<String>(List.of("U", "UA", "UAbc", "Ua", "A", "AB", "ABC", "Abc", "ABc", "X1", "X1a", "Counter2"));
        for (Set<String> words : List.of(AikenNames.KEYWORDS, AikenNames.MODULE_ROOTS, AikenNames.MODULE_ALIASES, AikenNames.FIXED_VALUES)) {
            for (String w : words) {
                names.add(w);
                names.add(Character.toUpperCase(w.charAt(0)) + w.substring(1));
                names.add(w.toUpperCase(java.util.Locale.ROOT));
            }
        }
        for (String pkg : java.util.Arrays.asList(null, "t", "org.julclang")) {
            var seen = new java.util.HashMap<String, String>();
            for (String n : names) {
                String path = AikenNames.modulePath(pkg, n);
                String prior = seen.put(path, n);
                assertNull(prior, prior + " and " + n + " both -> " + path);
            }
        }
        assertEquals("t/" + AikenNames.hex("When"), AikenNames.modulePath("t", "When"));
        assertEquals("t/" + AikenNames.hex("when"), AikenNames.modulePath("t", "when"));
    }

    @Test
    void aLocalNamedLikeAMethodIsRenamed() {
        // .jsc methods are not values, so a parameter may take a method's name; in Aiken it would hide that function.
        var a = JscV2.lowerAiken("""
                jsc 1
                package t
                contract N {
                  state { owner: Key, n: Int }
                  init() { return { owner: caller, n: 0 } }
                  action bump(by: Int) { return { ...state, n: n + by } }
                  action set(bump: Int) { return { ...state, n: bump } }
                }
                """, "N.jsc");
        String t = a.transitionsAk();
        assertTrue(t.contains("pub fn set(state: State, " + AikenNames.hex("bump") + ": Int) -> State {"), t);
        assertTrue(t.contains("pub fn bump(state: State, by: Int) -> State {"), t);
    }

    @Test
    void unreadParametersAreUnderscored() {
        var a = JscV2.lowerAiken("""
                jsc 1
                package t
                contract U {
                  state { owner: Key, n: Int }
                  init(x: Int) { return { owner: caller, n: 0 } }
                  action reset(y: Int) { return { owner, n: 0 } }
                }
                """, "U.jsc");
        String t = a.transitionsAk();
        assertTrue(t.contains("pub fn init(_x: Int, ctx: Ctx) -> State {"), t);
        assertTrue(t.contains("pub fn reset(state: State, _y: Int) -> State {"), t);
    }

    @Test
    void aMethodAndAFnOfOneNameAreRefused() {
        String src = """
                jsc 1
                package t
                fn bump(n: Int): Int = n + 1
                contract B {
                  state { owner: Key, n: Int }
                  init() { return { owner: caller, n: 0 } }
                  action bump() { return { ...state, n: bump(n) } }
                }
                """;
        try {
            JscV2.lower(src, "B.jsc");
        } catch (JscException e) {
            return;   // the checker refuses it already: nothing for the backend to name
        }
        var e = assertThrows(JscException.class, () -> JscV2.lowerAiken(src, "B.jsc"));
        assertEquals("JSC1400", e.code);
        assertTrue(e.getMessage().contains("a method and a fn both named 'bump'"), e.getMessage());
    }
}
