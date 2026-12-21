package org.julclang.state.dsl.v2;

import org.julclang.state.dsl.JscException;
import org.julclang.state.dsl.v2.Syntax.Pos;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

import java.math.BigInteger;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

/**
 * ADR-0026 D9 (M1 to M3): the Aiken backend's gate. Every feature outside M1 to M3 is refused with JSC1400 at its site,
 * naming the milestone that ports it; a {@code java:} import is JSC1402; nothing is ever built with JuLC instead (I7).
 */
class JscV2AikenGateTest {

    static JscException refusal(String fileName) {
        String id = Examples.DIR + fileName;
        String text = Examples.files().get(id);
        assertNotNull(text, id);
        return assertThrows(JscException.class, () -> JscV2.lowerAiken(text, fileName, id, Examples.modules(), JavaLibraries.NONE));
    }

    /**
     * ADR-0026 M4: the examples M4 ports (BigMap state, the .jsc library Shop imports) lower for the Aiken backend; fees.jsc,
     * a library, lowers to no Aiken files of its own (its records, enums and fns are emitted into each importer's modules).
     */
    @ParameterizedTest
    @ValueSource(strings = {"Armory.jsc", "Bounds.jsc", "Token.jsc", "Points.jsc", "Ledger.jsc", "Shelf.jsc", "Locker.jsc", "Safes.jsc",
            "MapInbox.jsc", "MapVotes.jsc", "Shop.jsc"})
    void theM4ExamplesLower(String file) {
        String id = Examples.DIR + file;
        var a = JscV2.lowerAiken(Examples.files().get(id), file, id, Examples.modules(), JavaLibraries.NONE);
        assertFalse(a.library(), file);
        assertNotNull(a.bindingJson(), file);
    }

    @Test
    void aLibraryLowersToNoAikenFilesOfItsOwn() {
        String id = Examples.DIR + "fees.jsc";
        var a = JscV2.lowerAiken(Examples.files().get(id), "fees.jsc", id, Examples.modules(), JavaLibraries.NONE);
        assertTrue(a.library());
        assertNull(a.bindingJson());
    }

    /**
     * ADR-0026 M4: Shop's binding names fees.jsc with the SHA-256 of the file as written, so an edit of the library changes
     * the binding, and with it the contract's mark; its records and enums are bound under their own names (Fees.Line).
     */
    @Test
    void anImportersBinding_namesItsLibraryFile_andChangesWithIt() throws Exception {
        String id = Examples.DIR + "Shop.jsc";
        String fees = Examples.files().get(Examples.DIR + "fees.jsc");
        var a = JscV2.lowerAiken(Examples.files().get(id), "Shop.jsc", id, Examples.modules(), JavaLibraries.NONE);
        String sha = java.util.HexFormat.of().formatHex(java.security.MessageDigest.getInstance("SHA-256")
                .digest(fees.getBytes(java.nio.charset.StandardCharsets.UTF_8)));
        assertTrue(a.bindingJson().contains("{\"fqcn\": \"org.julclang.state.examples.dsl.Fees\", \"source\": \"fees.jsc\", \"sha256\": \""
                + sha + "\"}"), a.bindingJson());
        assertTrue(a.bindingJson().contains("\"Fees.Line\": \"Line\""), a.bindingJson());
        var files = new java.util.LinkedHashMap<>(Examples.files());
        files.put(Examples.DIR + "fees.jsc", fees + "\n// an edit\n");
        var edited = JscV2.lowerAiken(Examples.files().get(id), "Shop.jsc", id, org.julclang.state.dsl.v2.JscModules.of(files), JavaLibraries.NONE);
        assertNotEquals(a.bindingJson(), edited.bindingJson());
        assertEquals(a.typesAk(), edited.typesAk(), "a comment changes no code");
    }

    /** A library with code the backend refuses: fees.jsc's fee through expMod, from {@code basis} when given. */
    private static java.util.Map<String, String> feesWithExpMod(boolean viaBasis) {
        var files = new java.util.LinkedHashMap<>(Examples.files());
        String fees = files.get(Examples.DIR + "fees.jsc");
        String feeFn = "fn fee(amount: Int, bps: Int): Int = amount * bps / 10_000";
        assertTrue(fees.contains(feeFn) && fees.contains("import { slice } from \"std/bytes\"\n"), fees);
        if (viaBasis) {
            files.put(Examples.DIR + "fees.jsc", fees.replace("import { slice } from \"std/bytes\"\n",
                    "import { slice } from \"std/bytes\"\nimport { half } from \"./basis.jsc\"\n").replace(feeFn,
                    "fn fee(amount: Int, bps: Int): Int = half(amount * bps * 2) / 10_000"));
            files.put(Examples.DIR + "basis.jsc", "jsc 1\nlibrary org.julclang.state.examples.dsl\n\nimport { expMod } from \"std/math\"\n\n"
                    + "fn half(n: Int): Int = expMod(n, 1, 1_000_000_007) / 2\n");
        } else {
            files.put(Examples.DIR + "fees.jsc", fees.replace("import { slice } from \"std/bytes\"\n",
                    "import { slice } from \"std/bytes\"\nimport { expMod } from \"std/math\"\n").replace(feeFn,
                    "fn fee(amount: Int, bps: Int): Int = expMod(amount * bps, 1, 1_000_000_007) / 10_000"));
        }
        return files;
    }

    /**
     * #229 final pass D55, ADR-0026 M4: a refusal inside a library is placed at the import that brings it in, naming the
     * library's own position. With a supported std/ import first, Shop's import of fees.jsc is the one reported (line 5).
     */
    @Test
    void aRefusalInALibrary_isPlacedAtItsImport_notAnEarlierStdImport() {
        String id = Examples.DIR + "Shop.jsc";
        String marker = "import { Line, Tier,";
        String mixed = Examples.files().get(id).replace(marker, "import { sign } from \"std/math\"\n" + marker);
        var modules = org.julclang.state.dsl.v2.JscModules.of(feesWithExpMod(false));
        var e = assertThrows(JscException.class, () -> JscV2.lowerAiken(mixed, "Shop.jsc", id, modules, JavaLibraries.NONE));
        String f = e.format("Shop.jsc");
        assertTrue(f.startsWith("Shop.jsc:5:1: error[JSC1400]: the imported library fees.jsc cannot be built by the Aiken backend (fees.jsc:"), f);
        assertTrue(f.contains("expMod is not supported by the Aiken backend") && f.contains("so neither can a contract that imports it"), f);
    }

    /**
     * #229 D60: the program lists its libraries dependency-first, so with Shop importing fees and fees importing basis its
     * first library is basis, which Shop never names. A refusal in basis stays at the import that brings it in (5:1,
     * fees.jsc, after a std/ import), never at 1:1, and names basis.
     */
    @Test
    void aTransitiveLibrarysRefusal_isPlacedAtTheMainSourcesImport() {
        String id = Examples.DIR + "Shop.jsc";
        String marker = "import { Line, Tier,";
        String mixed = Examples.files().get(id).replace(marker, "import { sign } from \"std/math\"\n" + marker);
        var modules = org.julclang.state.dsl.v2.JscModules.of(feesWithExpMod(true));
        var program = Checker.check(mixed, "Shop.jsc", id, modules);
        assertEquals(List.of("basis.jsc", "fees.jsc"), program.libraries().stream().map(Ir.Library::fileName).toList());
        var e = assertThrows(JscException.class, () -> JscV2.lowerAiken(mixed, "Shop.jsc", id, modules, JavaLibraries.NONE));
        assertTrue(e.format("Shop.jsc").startsWith("Shop.jsc:5:1: error[JSC1400]: the imported library basis.jsc cannot be built by the Aiken"
                + " backend (basis.jsc:6:"), e.format("Shop.jsc"));
    }

    @Test
    void expModIsRefusedWhateverTheMilestone() {
        // The support library has no exp_mod: Aiken v1.1.23 has no ExpModInteger builtin (coordinator decision, R11).
        var e = refusal("StdMath.jsc");
        assertEquals("JSC1400", e.code, e.format("StdMath.jsc"));
        assertTrue(e.format("StdMath.jsc").startsWith("StdMath.jsc:25:27: error[JSC1400]: expMod is not supported by the Aiken backend:"
                + " Aiken v1.1.23 has no ExpModInteger builtin, and a loop cannot match its cost; build with onchain = julc"), e.format("StdMath.jsc"));
    }

    static JscException refused(String members) {
        return assertThrows(JscException.class, () -> JscV2.lowerAiken(JscV2CheckerTest.contract(members), "T.jsc"));
    }

    @Test
    void anEventIsBuilt() {
        // M2: an emit joins the call's events; the declarations are the Event sum type.
        var a = JscV2.lowerAiken(JscV2CheckerTest.contract("  action a() {\n    emit(Tipped { by: caller })\n    return state\n  }\n  event Tipped { by: Key }"), "T.jsc");
        assertTrue(a.typesAk().contains("pub type Event {\n  Tipped { by: ByteArray }\n}"), a.typesAk());
        assertTrue(a.transitionsAk().contains("let j__events1 = [Tipped { by: ctx.caller }]"), a.transitionsAk());
    }

    /**
     * M3 (the coordinator's decision 4): ctx in a certify, vote or propose handler fails closed. The checker already
     * refuses each source route (caller, the window's names, funds: ADR-0010 D1) and never marks those handlers as
     * using ctx; the gate refuses any such handler that would reach it anyway (JSC1400 at the handler, naming it), so a
     * later change to the checker cannot build a handler without the Ctx the Java lowering reads.
     */
    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {
            "certify | certify c(cert: TxCert) authorized params.gov = caller == params.pool | caller is not available in a certify handler",
            "vote    | vote v(voter: Voter, a: GovernanceActionId, x: Vote) authorized params.gov = validTo > 5 | validTo is not available in a vote handler",
            "propose | propose p(pp: ProposalProcedure) = received > 0 | received is not available in a propose handler"})
    void ctxInACertifyVoteOrProposeHandlerIsRefused(String kind, String handler, String checker) {
        String src = """
                jsc 1
                package t
                contract H {
                  params { pool: Key, gov: Credential }
                  state { owner: Key }
                  init() { return { owner: caller } }
                  %s
                }
                """.formatted(handler);
        // The source route: refused by the checker, for either backend.
        var e = assertThrows(JscException.class, () -> JscV2.lowerAiken(src, "H.jsc"));
        assertTrue(e.format("H.jsc").contains(checker), e.format("H.jsc"));
        assertThrows(JscException.class, () -> JscV2.lower(src, "H.jsc"));
        // Without ctx the handler builds; the same IR with ctx marked used is refused by the gate.
        String plain = src.replace("caller == params.pool", "true").replace("validTo > 5", "true").replace("received > 0", "pp.deposit > 0");
        assertNotNull(JscV2.lowerAiken(plain, "H.jsc"), plain);
        Ir.Program p = JscV2.check(plain, "H.jsc", null);
        var methods = new ArrayList<Ir.Method>();
        for (Ir.Method m : p.methods()) {
            methods.add(m.kind().name().equalsIgnoreCase(kind) ? new Ir.Method(m.kind(), m.name(), m.params(), m.mods(), m.checked(), true,
                    m.pays(), m.body(), m.resultType(), m.pos(), m.reads(), m.owned(), m.migration()) : m);
        }
        var forced = new Ir.Program(p.pkg(), p.fileName(), p.name(), p.options(), p.records(), p.enums(), p.state(), methods, p.fns(),
                p.timeFields(), p.recursiveFns(), p.warnings(), p.params(), p.invariants(), p.contracts(), p.library(), p.libraries(),
                p.javaLibraries(), p.owned(), p.keyed());
        var g = assertThrows(JscException.class, () -> AikenGate.check(forced));
        String f = g.format("H.jsc");
        assertEquals("JSC1400", g.code, f);
        assertTrue(f.startsWith("H.jsc:7:3: error[JSC1400]: the " + kind + " handler "), f);
        assertTrue(f.contains("uses ctx") && f.contains("build with onchain = julc"), f);
    }

    /**
     * Review C7 on #243: the gate allows only the ledger types the emitter declares. An IR with a governance type the
     * emitter has no declaration for (the checker never makes one today) is refused at the type's position, not at emission.
     */
    @Test
    void aLedgerTypeTheEmitterDoesNotDeclareIsRefused() {
        String src = """
                jsc 1
                package t
                fn fresh(x: Option<GovernanceActionId>): Bool = match x { None => true, _ => false }
                contract F {
                  params { cap: Int }
                  state { owner: Key }
                  init() { return { owner: caller } }
                  propose rail(p: ProposalProcedure) = fresh(None) && p.deposit <= params.cap
                }
                """;
        assertNotNull(JscV2.lowerAiken(src, "F.jsc"));
        Ir.Program p = JscV2.check(src, "F.jsc", null);
        var fns = new ArrayList<Ir.Fn>();
        for (Ir.Fn f : p.fns()) {
            var params = new ArrayList<Ir.Local>();
            for (Ir.Local l : f.params()) {
                params.add(new Ir.Local(l.name, new Ty.OptT(new Ty.Gov("FutureType")), l.taint, l.pos, l.seq, l.fieldTaints));
            }
            fns.add(new Ir.Fn(f.name(), params, f.ret(), f.body(), f.pos()));
        }
        var forced = new Ir.Program(p.pkg(), p.fileName(), p.name(), p.options(), p.records(), p.enums(), p.state(), p.methods(), fns,
                p.timeFields(), p.recursiveFns(), p.warnings(), p.params(), p.invariants(), p.contracts(), p.library(), p.libraries(),
                p.javaLibraries(), p.owned(), p.keyed());
        var g = assertThrows(JscException.class, () -> AikenGate.check(forced));
        String f = g.format("F.jsc");
        assertEquals("JSC1400", g.code, f);
        assertTrue(f.contains("the ledger type FutureType") && f.contains("build with onchain = julc"), f);
        assertTrue(f.startsWith("F.jsc:3:"), "at the helper's parameter: " + f);
    }

    @Test
    void indexOfOverATypeHoldingAValueIsRefused() {
        // std/list's index_of compares by structural equality; D6 compares a record's Values made canonical.
        String src = """
                jsc 1
                package t
                import { indexOf } from "std/list"
                type Lot = { v: Value, n: Int }
                contract I {
                  state { owner: Key, n: Int, lots: List<Lot> }
                  init() { return { owner: caller, n: 0, lots: [] } }
                  action a(k: Int) { return { ...state, n: indexOf(lots, Lot { v: Value.lovelace(k), n: k }) ?? 0 } }
                }
                """;
        var e = assertThrows(JscException.class, () -> JscV2.lowerAiken(src, "I.jsc"));
        assertEquals("JSC1400", e.code, e.format("I.jsc"));
        assertTrue(e.format("I.jsc").contains("std/list's indexOf over a type holding a Value is not supported by the Aiken backend yet (ADR-0026 M4)"),
                e.format("I.jsc"));
        assertNotNull(JscV2.lower(src, "I.jsc").java(), "JuLC builds it");
    }

    @Test
    void importingAContractWithABigMapIsRefused() {
        var files = Map.of("t/Big.jsc", """
                jsc 1
                package t
                contract Big {
                  state { owner: Key, m: BigMap<Key, Int> }
                  init() { return { owner: caller, m: BigMap.empty() } }
                  action take() receives { return state }
                }
                """, "t/Reader.jsc", """
                jsc 1
                package t
                import contract { Big } from "./Big.jsc"
                contract Reader {
                  params { big: Instance<Big> }
                  state { n: Int }
                  init() { return { n: 0 } }
                  action give() open {
                    deposit(params.big, Value.lovelace(2000000), 0)
                    return state
                  }
                }
                """);
        var e = assertThrows(JscException.class, () -> JscV2.lowerAiken(files.get("t/Reader.jsc"), "Reader.jsc", "t/Reader.jsc",
                JscModules.of(files), JavaLibraries.NONE));
        assertEquals("JSC1400", e.code, e.format("Reader.jsc"));
        assertTrue(e.format("Reader.jsc").contains("importing a contract with a BigMap (import contract { Big }) is not supported by the Aiken backend yet (ADR-0026 M4)"),
                e.format("Reader.jsc"));
        // #229 final pass D46: at the import.
        assertTrue(e.format("Reader.jsc").startsWith("Reader.jsc:3:1: "), e.format("Reader.jsc"));
    }

    // ------------------------------------------------------------------ size and depth (C19, C25, C26, C27)

    /** A contract {@code name} in package {@code t.lim} whose action {@code go(z)} has {@code body} (open when it pays). */
    static String contract(String name, List<String> body, boolean open) {
        var src = new StringBuilder("jsc 1\npackage t.lim\ncontract ").append(name).append(" {\n")
                .append("  state { owner: Key, n: Int }\n  init() { return { owner: caller, n: 0 } }\n")
                .append("  action go(z: Int)").append(open ? " open" : "").append(" {\n");
        for (String l : body) src.append("    ").append(l).append("\n");
        return src.append("    return { ...state, n: z }\n  }\n}\n").toString();
    }

    /** {@code if z == 0} and {@code n} else-ifs; every {@code every}-th condition (from the first) divides by z (0: none). */
    static String chain(String name, int n, int every) {
        var b = new ArrayList<String>(List.of("if z == 0 { require(true, \"zero\") }"));
        for (int i = 0; i < n; i++)
            b.add("else if " + (every > 0 && i % every == 0 ? "1 / z == " : "z == ") + (i + 2) + " { require(true, \"ok\") }");
        b.add("else { require(true, \"none\") }");
        return contract(name, b, false);
    }

    /** {@code z - (z - (… z))}, {@code parens} deep. */
    static String nested(int parens) {
        String e = "z";
        for (int i = 0; i < parens; i++) e = "z - (" + e + ")";
        return e;
    }

    /**
     * A chain of {@code levels} dividing conditions with empty arms (each nests one level, with two statements), whose
     * last arm checks {@link #nested} ({@code parens} deep).
     */
    static String deep(String name, int levels, int parens) {
        var b = new ArrayList<String>(List.of("if z == 0 { require(true, \"zero\") }"));
        for (int i = 0; i < levels; i++) b.add("else if 1 / z == " + (i + 2) + " { }");
        b.add("else { require(" + nested(parens) + " != 7, \"p\") }");
        return contract(name, b, false);
    }

    /** {@code n} checks in a row. */
    static String requires(String name, int n) {
        var b = new ArrayList<String>();
        for (int i = 0; i < n; i++) b.add("require(z != " + i + ", \"test\")");
        return contract(name, b, false);
    }

    /** {@code n} payouts in a row (two statements each). */
    static String pays(String name, int n) {
        return contract(name, java.util.Collections.nCopies(n, "pay(state.owner, z)"), true);
    }

    /** The largest program at each limit: the generated function is exactly at it (JscV2AikenCompileTest runs them). */
    static Map<String, String> atTheLimits() {
        var m = new LinkedHashMap<String, String>();
        m.put("Deep.jsc", deep("Deep", 113, AikenEmitter.MAX_GROUPING));                  // depth 128, 12 parentheses
        m.put("Flat.jsc", chain("Flat", AikenEmitter.MAX_BRANCHES - 1, 0));             // 200 branches
        m.put("Mixed.jsc", chain("Mixed", AikenEmitter.MAX_BRANCHES - 1, 20));          // 200 branches, 10 dividing
        m.put("Reqs.jsc", requires("Reqs", AikenEmitter.MAX_STATEMENTS));                // 250 statements
        m.put("Pays.jsc", pays("Pays", AikenEmitter.MAX_STATEMENTS / 2));               // 250 statements
        m.put("Nested.jsc", nestedChains("Nested", 5, AikenEmitter.MAX_BRANCHES / 5));  // 200 branches over 5 nested chains
        return m;
    }

    static JscException tooBig(String src) {
        return assertThrows(JscException.class, () -> JscV2.lowerAiken(src, "Lim.jsc"));
    }

    static int line(JscException e) {
        return Integer.parseInt(e.format("Lim.jsc").split(":")[1]);
    }

    @Test
    void programsAtTheLimitsLower() {
        atTheLimits().forEach((f, src) -> assertDoesNotThrow(() -> JscV2.lowerAiken(src, f), f));
    }

    @Test
    void nestingDeeperThanTheLimitIsRefusedWhereItIsFirstCrossed() {
        // C19: Aiken v1.1.23 overflows its stack on deep nesting (603 levels), so the backend refuses deeper than 128.
        var e = tooBig(deep("Lim", 114, AikenEmitter.MAX_GROUPING));
        assertEquals("JSC1400", e.code);
        assertTrue(e.format("Lim.jsc").contains("error[JSC1400]: nesting too deep for the Aiken backend: 129 > 128"), e.format("Lim.jsc"));
        // C27: at the statement where the limit is first crossed, not one after it: 150 dividing levels and then a check
        // on another line; the 126th level's condition is on line 7 + 126.
        String src = chain("Lim", 150, 1).replace("    return { ...state", "    require(z != 5, \"late\")\n    return { ...state");
        e = tooBig(src);
        assertTrue(e.format("Lim.jsc").contains("nesting too deep"), e.format("Lim.jsc"));
        assertTrue(line(e) > 7 && line(e) <= 7 + 128, e.format("Lim.jsc"));
    }

    @Test
    void parenthesesDeeperThanTheLimitAreRefused() {
        // Aiken v1.1.23 parses nested parentheses in exponential time (20 levels: 28.6 s); a one-operator chain stays flat.
        var e = tooBig(contract("Lim", List.of("require(" + nested(AikenEmitter.MAX_GROUPING + 1) + " != 7, \"p\")"), false));
        String f = e.format("Lim.jsc");
        assertEquals("JSC1400", e.code, f);
        assertTrue(f.contains("too large for the Aiken backend: " + (AikenEmitter.MAX_GROUPING + 1) + " levels of parentheses in one expression > "
                + AikenEmitter.MAX_GROUPING), f);
        var terms = new ArrayList<String>();
        for (int i = 0; i < 500; i++) terms.add("z != " + i);
        assertDoesNotThrow(() -> JscV2.lowerAiken(contract("Lim", List.of("require(" + String.join(" && ", terms) + ", \"b\")",
                "require(" + String.join(" + ", java.util.Collections.nCopies(500, "z")) + " != 7, \"a\")"), false), "Lim.jsc"));
    }

    @Test
    void aChainLongerThanTheLimitIsRefusedAtItsFirstBranchPastIt() {
        // C25: Aiken folds a flat chain into nested conditionals (crashes from 1,250 branches; mixed from 1,000).
        for (String src : List.of(chain("Lim", AikenEmitter.MAX_BRANCHES, 0), chain("Lim", AikenEmitter.MAX_BRANCHES, 20), chain("Lim", 6000, 1))) {
            var e = tooBig(src);
            String f = e.format("Lim.jsc");
            assertEquals("JSC1400", e.code, f);
            assertTrue(f.contains("if/else-if branches in one function > " + AikenEmitter.MAX_BRANCHES), f);
            assertEquals(7 + AikenEmitter.MAX_BRANCHES, line(e), f);
        }
        // E13 (review r5): the budget is the function's, its chains summed: five nested chains of 199 (995 branches)
        // are refused in the second chain (which starts on line 7 + 199), at its second branch: the 201st.
        var e = tooBig(nestedChains("Lim", 5, 199));
        String f = e.format("Lim.jsc");
        assertTrue(f.contains("if/else-if branches in one function > " + AikenEmitter.MAX_BRANCHES), f);
        assertEquals(7 + 199 + 1, line(e), f);
        assertDoesNotThrow(() -> JscV2.lowerAiken(nestedChains("Lim", 5, 40), "Lim.jsc"));
    }

    /**
     * {@code levels} chains, each of {@code n} branches, each in the last arm of the one before (one branch per line: the
     * outer chain's branches on lines 7…, then the next chain's).
     */
    static String nestedChains(String name, int levels, int n) {
        var b = new ArrayList<String>();
        for (int l = 0; l < levels; l++) {
            int base = 1000 * l;
            b.add((l == 0 ? "" : "else { ") + "if z == " + base + " { require(true, \"c" + l + "\") }");
            for (int i = 1; i < n; i++) b.add("else if z == " + (base + i) + " { require(true, \"c" + l + "\") }");
        }
        b.add("else { require(true, \"none\") }" + " }".repeat(levels - 1));
        return contract(name, b, false);
    }

    @Test
    void aFunctionWithMoreStatementsThanTheLimitIsRefused() {
        // C26: a run of checks (crashes from 1,100) or payouts (from 750, two statements each) overflows Aiken's stack.
        var e = tooBig(requires("Lim", AikenEmitter.MAX_STATEMENTS + 1));
        String f = e.format("Lim.jsc");
        assertEquals("JSC1400", e.code, f);
        assertTrue(f.contains("too large for the Aiken backend: " + (AikenEmitter.MAX_STATEMENTS + 1) + " statements in one function > "
                + AikenEmitter.MAX_STATEMENTS), f);
        assertEquals(7 + AikenEmitter.MAX_STATEMENTS, line(e), f);
        e = tooBig(pays("Lim", AikenEmitter.MAX_STATEMENTS / 2 + 1));
        assertTrue(e.format("Lim.jsc").contains("statements in one function > " + AikenEmitter.MAX_STATEMENTS), e.format("Lim.jsc"));
    }

    @Test
    void anEventDeclarationWithoutAnEmitIsBuilt() {
        // C10 (M1) refused declared events without an emit; M2 builds them: the Event sum type, held in the state here.
        String src = """
                jsc 1
                package t
                contract Probe {
                  state { n: Int, ev: Event }
                  event Ping { i: Int }
                  init() { return { n: 0, ev: Ping { i: 0 } } }
                  action add(z: Int) { return { n: z, ev: Ping { i: z } } }
                }
                """;
        var a = JscV2.lowerAiken(src, "Probe.jsc");
        assertTrue(a.typesAk().contains("pub type Event {\n  Ping { i: Int }\n}"), a.typesAk());
        // No method emits, so no result carries events: the binding's events are null, as the processor reads the Java
        // results (the M2c five-way Aiken leg found the binding naming them); the Event type itself is still bound.
        assertTrue(a.bindingJson().contains("\"events\": null"), a.bindingJson());
        assertTrue(a.bindingJson().contains("\"Probe.Event\": \"Event\""), a.bindingJson());
    }

    @Test
    void aDeclaredEnumNamedEventIsNotAnEvent() {
        // Without events, a contract may declare its own enum Event: an ordinary enum, built by the Aiken backend.
        var a = JscV2.lowerAiken("""
                jsc 1
                package t
                enum Event { Ping { i: Int }, Pong }
                contract Probe {
                  state { n: Int, ev: Event }
                  init() { return { n: 0, ev: Pong } }
                  action add(z: Int) { return { n: z, ev: Ping { i: z } } }
                }
                """, "Probe.jsc");
        assertTrue(a.typesAk().contains("pub type Event {"), a.typesAk());
    }

    @Test
    void aQuorumIsTheValidatorsAlone() {
        String src = """
                jsc 1
                package t
                contract Q {
                  state { members: List<Key>, need: Int, n: Int }
                  init(members: List<Key>) { return { members, need: 1, n: 0 } }
                  action a() quorum members need { return { ...state, n: n + 1 } }
                }
                """;
        // M2: the transition is the body's alone (the validator checks the quorum, D3a), as the Java method is.
        var a = JscV2.lowerAiken(src, "Q.jsc");
        assertTrue(a.transitionsAk().contains("pub fn a(state: State) -> State {"), a.transitionsAk());
    }

    @Test
    void aJavaImportIsJsc1402AtItsCall() {
        String src = """
                jsc 1
                package t
                import { twice } from "java:com.acme.L"
                contract J {
                  state { owner: Key, n: Int }
                  init() { return { owner: caller, n: 0 } }
                  action a(x: Int) { return { ...state, n: twice(x) } }
                }
                """;
        var e = assertThrows(JscException.class, () -> JscV2.lowerAiken(src, "J.jsc", null, JscModules.NONE, Examples.JAVA));
        assertEquals("JSC1402", e.code, e.format("J.jsc"));
        assertTrue(e.format("J.jsc").startsWith("J.jsc:7:"), e.format("J.jsc"));
        assertTrue(e.getMessage().contains("java: library's Java body has no Aiken twin (ADR-0026 D8)"), e.getMessage());
        // The JuLC lowering of the same file is unaffected.
        assertNotNull(JscV2.lower(src, "J.jsc", null, JscModules.NONE, Examples.JAVA).java());
    }

    @Test
    void anUncalledJavaImportIsJsc1402AtTheImport() {
        String src = """
                jsc 1
                package t
                import { twice } from "java:com.acme.L"
                contract J {
                  state { owner: Key, n: Int }
                  init() { return { owner: caller, n: 0 } }
                }
                """;
        var e = assertThrows(JscException.class, () -> JscV2.lowerAiken(src, "J.jsc", null, JscModules.NONE, Examples.JAVA));
        assertEquals("JSC1402", e.code);
        // #229 final pass D46: at the import, as the parser records it.
        assertTrue(e.format("J.jsc").startsWith("J.jsc:3:1: error[JSC1402]: the java: import of com.acme.L"), e.format("J.jsc"));
    }

    @Test
    void aReservedTypeNameIsRefused() {
        String src = """
                jsc 1
                package t
                type Redeemer = { n: Int }
                contract T {
                  state { owner: Key, l: Redeemer }
                  init() { return { owner: caller, l: Redeemer { n: 0 } } }
                }
                """;
        var e = assertThrows(JscException.class, () -> JscV2.lowerAiken(src, "T.jsc"));
        assertEquals("JSC1400", e.code);
        assertTrue(e.getMessage().contains("the type name 'Redeemer'"), e.getMessage());
        assertNotNull(JscV2.lower(src, "T.jsc").java(), "JuLC builds it");
    }

    /**
     * Review r1 on #236 (M3): the nodes whose operation or field is a name pass the gate only when the emitter implements
     * it. The checker makes no other today, so each refusal is of a node built here, as a later checker or an IR read
     * from JSON could make it; and every operation the checker can make today is on the allow-lists.
     */
    @Test
    void operationsTheEmitterDoesNotImplementAreRefused() {
        Ir.Program p = JscV2.check("""
                jsc 1
                package t.gate

                contract G {
                  state { owner: Key, m: Map<Bytes, Int> }
                  init() { return { owner: caller, m: Map.empty() } }
                }
                """, "G.jsc", (Spans) null);
        Pos at = new Pos(3, 7);
        var m = new Ir.MapEmpty(new Ty.MapT(Ty.BYTES, Ty.INT), at);
        var cases = new LinkedHashMap<String, Ir.Expr>();
        cases.put("the ledger operation stakeOf", new Ir.LedgerOp("stakeOf", List.of(), Ty.VALUE, 0, at));
        cases.put("funds.locked", new Ir.FundsRef("locked", Ty.VALUE, at));
        cases.put("the map operation entries", new Ir.MapOp("entries", m, List.of(), Ty.INT, 0, at));
        cases.put("a deposit's by", new Ir.DepositField(m, "by", Ty.INT, 0, at));
        for (var e : cases.entrySet()) {
            var x = assertThrows(JscException.class, () -> AikenGate.expr(p, e.getValue()), e.getKey());
            assertEquals("JSC1400", x.code, e.getKey());
            assertTrue(x.format("G.jsc").startsWith("G.jsc:3:7: error[JSC1400]: " + e.getKey()), x.format("G.jsc"));
        }
        // Everything the checker can make today passes.
        for (String op : Ir.LEDGER_OPS.keySet()) assertNotNull(AikenStd.LEDGER.get(op), "the ledger operation " + op);
        AikenGate.expr(p, new Ir.LedgerOp("lovelace", List.of(new Ir.Lit(BigInteger.ONE, Ty.INT, at)), Ty.VALUE, 0, at));
        for (String f : AikenGate.FUNDS) AikenGate.expr(p, new Ir.FundsRef(f, Ty.VALUE, at));
        for (String o : AikenGate.MAP_OPS) AikenGate.expr(p, new Ir.MapOp(o, m, List.of(), Ty.INT, 0, at));
    }

    @Test
    void theBuiltContractsPass() throws Exception {
        for (String n : JscV2AikenEmitterTest.built()) {
            String id = Examples.DIR + n + ".jsc";
            assertNotNull(JscV2.lowerAiken(Examples.files().get(id), n + ".jsc", id, Examples.modules(), JavaLibraries.NONE), n);
        }
    }

    /** Exactly the built contracts of the examples pass the gate; every other one is refused with a JSC14xx code. */
    @Test
    void everyOtherExampleIsRefusedWithABackendCode() {
        int refused = 0;
        for (var e : Examples.files().entrySet()) {
            String file = e.getKey().substring(e.getKey().lastIndexOf('/') + 1);
            String name = file.replace(".jsc", "");
            if (JscV2AikenEmitterTest.built().contains(name)) continue;
            if (Examples.importsJava(e.getValue())) continue;   // needs the certifier: aJavaImportIsJsc1402AtItsCall
            var x = assertThrows(JscException.class, () -> JscV2.lowerAiken(e.getValue(), file, e.getKey(), Examples.modules(), JavaLibraries.NONE),
                    file);
            assertTrue(x.code.startsWith("JSC14"), x.format(file));
            refused++;
        }
        // M3: what is left is M4's (BigMaps, .jsc libraries) and expMod.
        assertTrue(refused >= 13, "refused: " + refused);
    }
}
