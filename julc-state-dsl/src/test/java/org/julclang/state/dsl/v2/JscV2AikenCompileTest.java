package org.julclang.state.dsl.v2;

import org.julclang.state.aiken.AikenCompiler;
import org.julclang.state.aiken.AikenException;
import org.julclang.state.aiken.AikenPins;
import org.julclang.state.aiken.AikenProject;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.math.BigInteger;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;
import java.util.concurrent.TimeUnit;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.*;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/**
 * ADR-0026 M1 and M2 with the pinned compiler (Aiken v1.1.23; skipped when it is absent): the generated modules of the
 * M1 and M2 contracts, of the coverage contracts and of random programs compile with {@code aiken check -D} (no error, no warning: JSC1404 would be a JOUST
 * bug), and every transition agrees with the reference interpreter ({@link Interpreter#transition}, what the Java method
 * computes) on random calls: the same value, or a refusal on both sides. Each call is an Aiken {@code test}: an equality
 * with the interpreter's result, or a {@code fail} test when the interpreter refuses.
 * <p>
 * The projects are julc-state-aiken's ({@link AikenProject}: its support library and vendored stdlib v3.0.0), compiled
 * offline with its runner ({@link AikenCompiler}). Without the pinned compiler the tests are skipped, and fail instead
 * under {@code -Pjoust.aiken.required=true}.
 */
class JscV2AikenCompileTest {

    /**
     * Coverage contracts, {@code <Name>.jsc.txt}: not {@code .jsc} files, so the repository's corpus (both parsers'
     * shapes, JscCorpusTest) does not take them in.
     */
    static final Path STRESS = Path.of("src/test/resources/aiken/stress");

    static String jscName(Path f) {
        return f.getFileName().toString().replace(".jsc.txt", ".jsc");
    }
    static final boolean REQUIRED = Boolean.getBoolean("joust.aiken.required");
    static AikenCompiler aiken;

    /**
     * The pinned compiler, found as julc-state-aiken's tests find it: {@code -Pjoust.aiken} (system property
     * {@code joust.aiken}), else {@code JOUST_AIKEN}, else {@code aiken} on PATH; only when none of these is configured,
     * aikup's {@code ~/.aiken/bin/aiken}. Absent or not v1.1.23: skipped, or a failure under {@code joust.aiken.required}.
     */
    @BeforeAll
    static void compiler() {
        // -Pjoust.quick (gradle/joust-quick.gradle): the backend is off, whatever compiler is installed.
        if (Boolean.getBoolean("joust.aiken.off")) {
            if (REQUIRED) fail("the pinned Aiken compiler is required (joust.aiken.required=true), but joust.aiken.off is set");
            System.out.println("[aiken] SKIPPED: the Aiken backend is off (-Pjoust.quick)");
            assumeTrue(false, "the Aiken backend is off (-Pjoust.quick)");
        }
        String explicit = System.getProperty("joust.aiken");
        AikenException missing;
        try {
            aiken = AikenCompiler.locate(explicit == null || explicit.isBlank() ? null : Path.of(explicit));
            return;
        } catch (AikenException e) {
            missing = e;
        }
        Path aikup = Path.of(System.getProperty("user.home"), ".aiken", "bin", "aiken");
        String env = System.getenv("JOUST_AIKEN");
        if (explicit == null && (env == null || env.isBlank()) && Files.isExecutable(aikup)) {
            try {
                aiken = AikenCompiler.at(aikup);
                return;
            } catch (AikenException e) {
                missing = e;
            }
        }
        if (REQUIRED) fail("the pinned Aiken compiler is required (joust.aiken.required=true): " + missing.getMessage(), missing);
        System.out.println("[aiken] SKIPPED: " + missing.getMessage() + " (set -Pjoust.aiken.required=true to fail instead)");
        assumeTrue(false, "Aiken " + AikenPins.COMPILER_VERSION + " is not available: " + missing.getMessage());
    }

    /**
     * The contracts' modules (and {@code extra} files) in a hermetic project ({@link AikenProject}: the shipped support
     * library and the vendored, tree-hash-checked stdlib), written to {@code dir}.
     */
    static void project(Path dir, List<JscV2.AikenLowered> contracts, Map<String, String> extra) {
        var b = AikenProject.builder("joust/emitted");
        for (var c : contracts) {
            b.file(c.typesPath(), c.typesAk());
            b.file(c.transitionsPath(), c.transitionsAk());
        }
        extra.forEach(b::file);
        b.build().writeTo(dir);
    }

    /**
     * {@code aiken check <flags>} in {@code dir}, which must succeed (exit 0): its JSON report, empty under {@code
     * --skip-tests}. With {@code testsMayFail} (never with {@code -D}), a run whose only failure is failing tests (exit 1
     * with a report naming at least one) returns its report too, and the caller reads each test's status. Anything else
     * fails with the compiler's diagnostics (C13: v1.1.23 writes a report also when {@code -D} turns warnings into the
     * failure, so the report alone proves nothing).
     */
    static Map<String, Object> check(Path dir, boolean testsMayFail, String... flags) {
        var args = new ArrayList<>(List.of("check"));
        args.addAll(List.of(flags));
        boolean denies = args.contains("-D");
        assertFalse(testsMayFail && denies, "-D runs must pass outright");
        var r = aiken.run(dir, args);
        if (r.exitCode() == 0 && r.stdout().isBlank()) return Map.of();   // --skip-tests prints no report
        Map<String, Object> report = null;
        if (r.stdout().strip().startsWith("{")) {
            @SuppressWarnings("unchecked")
            var parsed = (Map<String, Object>) AbiCheck.Json.parse(r.stdout());
            if (parsed.get("modules") != null) report = parsed;
        }
        if (report != null && (r.exitCode() == 0 || testsMayFail && r.exitCode() == 1 && failing(report) > 0)) return report;
        try {
            aiken.check(dir);
        } catch (AikenException e) {
            fail("aiken " + String.join(" ", args) + " failed (exit " + r.exitCode() + "):\n" + e.getMessage());
        }
        fail("aiken " + String.join(" ", args) + " failed (exit " + r.exitCode() + ") in " + dir + ": " + r.stderr() + "\n" + r.stdout());
        return Map.of();
    }

    /** The failing tests of a report. */
    @SuppressWarnings("unchecked")
    static int failing(Map<String, Object> report) {
        int n = 0;
        for (var m : (List<Map<String, Object>>) report.get("modules"))
            for (var t : (List<Map<String, Object>>) m.get("tests")) if (!"pass".equals(t.get("status"))) n++;
        return n;
    }

    /**
     * Every generated module, twice. {@code aiken check -D --skip-tests} must pass (exit 0): the modules type-check
     * without a warning (C13). Then a test per transition (E5): Aiken generates code (where v1.1.23's constant-folding
     * panic lives) only for what a test or validator reaches, so each function is called once with values the optimizer
     * cannot see. The tests' verdicts are not the point here (the differential tests check them): the report must come,
     * so every function compiles to UPLC.
     */
    @Test
    void theGeneratedModulesCompileWithoutWarnings(@TempDir Path dir) throws Exception {
        var lowered = new ArrayList<JscV2.AikenLowered>();
        var tests = new LinkedHashMap<String, String>();
        var sources = sources();
        sources.putAll(m2Sources());
        sources.putAll(m3Sources());
        for (int i = 0; i < 10; i++) sources.put("G" + i + ".jsc", RandomJsc.program(7 + i, i));
        for (int i = 0; i < 10; i++) sources.put("H" + i + ".jsc", RandomJsc.programM2(70 + i, i));
        for (int i = 0; i < 6; i++) sources.putAll(RandomJsc.programM3(700 + i, 100 + i));
        int n = 0;
        for (var src : sources.entrySet()) {
            var a = lowerAiken(src.getKey(), src.getValue(), sources);
            lowered.add(a);
            Ir.Program p = checked(src.getKey(), src.getValue(), sources);
            var emitted = AikenEmitter.emit(p);
            var gen = new Gen(p, new Random(1));
            var body = new StringBuilder("use ").append(a.modulePath()).append("/transitions as t\n\n").append(OPAQUE);
            for (AikenEmitter.Function f : emitted.functions()) {
                Ir.Method m = p.method(f.method());
                Interpreter.Tx tx = gen.tx(m);
                Interpreter.Rec params = p.params() == null ? null : (Interpreter.Rec) gen.value(new Ty.Rec(Ir.PARAMS), 1);
                var call = new ArrayList<String>();
                for (AikenEmitter.Param prm : f.params()) call.add(gen.arg(prm, m, (Interpreter.Rec) gen.trusted(Ty.STATE, 1), List.of(), params, tx, 1));
                body.append("test g").append(++n).append("() {\n  let r = t.").append(f.function()).append("(")
                        .append(String.join(", ", call.stream().map(c -> "o(" + c + ")").toList())).append(")\n  r == r\n}\n\n");
            }
            for (AikenEmitter.InvariantFn inv : emitted.invariants()) {
                var call = new ArrayList<String>();
                Interpreter.Rec params = p.params() == null ? null : (Interpreter.Rec) gen.value(new Ty.Rec(Ir.PARAMS), 1);
                for (AikenEmitter.Param prm : inv.params()) call.add(gen.arg(prm, null, (Interpreter.Rec) gen.trusted(Ty.STATE, 1), List.of(), params, null, 1));
                body.append("test g").append(++n).append("() {\n  let r = t.").append(inv.function()).append("(")
                        .append(String.join(", ", call.stream().map(c -> "o(" + c + ")").toList())).append(")\n  r == r\n}\n\n");
            }
            // The test module's own imports (-D: none unused), read from its text, which is only literals and calls.
            var used = new TreeSet<String>();
            for (String c : gen.typeNames(emitted)) if (java.util.regex.Pattern.compile("\\b" + c + " \\{|\\b" + c + "\\b(?! *:)").matcher(body).find()) used.add(c);
            if (!used.isEmpty()) body.insert(0, "use " + a.modulePath() + "/types.{" + String.join(", ", used) + "}\n");
            if (body.indexOf("Ctx {") >= 0) body.insert(0, "use joust/context.{Ctx}\n");
            for (var lib : Gen.LIBS.entrySet()) if (body.indexOf(lib.getKey() + ".") >= 0) body.insert(0, "use " + lib.getValue() + " as " + lib.getKey() + "\n");
            tests.put("lib/codegen/" + a.modulePath().replace('/', '_') + ".ak", body.toString());
        }
        project(dir, lowered, tests);
        assertEquals(Map.of(), check(dir, false, "-D", "--skip-tests"));
        var report = check(dir, true);
        @SuppressWarnings("unchecked")
        var modules = (List<Map<String, Object>>) report.get("modules");
        assertNotNull(modules, "aiken check wrote no report");
        int ran = 0;
        for (var m : modules) {
            if (!((String) m.get("name")).startsWith("codegen/")) continue;
            ran += ((List<?>) m.get("tests")).size();
        }
        assertEquals(n, ran, "a test per transition ran");
    }

    /**
     * C19, C25, C26 (reviews r3 and r4 on #229): the largest programs the gate allows (JscV2AikenGateTest#atTheLimits:
     * nesting 128, a flat and a mixed chain of 200 branches, 250 statements of checks and of payouts) compile under a full
     * {@code aiken check -D} (the support library's tests too, as the compile test runs it) and run, and a validator
     * calling each builds. The limits are at most a quarter of the measured crash points of Aiken v1.1.23.
     */
    @Test
    void theLargestProgramsTheGateAllowsCompileAndRun(@TempDir Path dir) throws Exception {
        var lowered = new ArrayList<JscV2.AikenLowered>();
        String key = "#\"" + "ab".repeat(28) + "\"";
        var tests = new StringBuilder(OPAQUE);
        var validators = new StringBuilder("use cardano/transaction.{OutputReference, Transaction}\n");
        var uses = new StringBuilder();
        var vuses = new StringBuilder();
        int n = 0;
        for (var e : JscV2AikenGateTest.atTheLimits().entrySet()) {
            var a = JscV2.lowerAiken(e.getValue(), e.getKey());
            lowered.add(a);
            String alias = "m" + ++n;
            uses.append("use ").append(a.modulePath()).append("/transitions as ").append(alias).append("\n")
                    .append("use ").append(a.modulePath()).append("/types as ").append(alias).append("t\n");
            vuses.append("use ").append(a.modulePath()).append("/transitions as ").append(alias).append("\n")
                    .append("use ").append(a.modulePath()).append("/types as ").append(alias).append("t\n");
            String state = alias + "t.State { owner: " + key + ", n: 7 }";
            tests.append("test ").append(alias).append("_past_every_check() {\n  let r = ").append(alias).append(".go(o(").append(state)
                    .append("), o(1000000))\n  r == r\n}\n\n");
            validators.append("\nvalidator v").append(n).append(" {\n  spend(_d: Option<Data>, r: Int, _o: OutputReference, _t: Transaction) {\n")
                    .append("    let s = ").append(alias).append(".go(").append(state).append(", r)\n    s == s\n  }\n\n  else(_) {\n    fail\n  }\n}\n");
        }
        project(dir, lowered, Map.of("lib/limittest.ak", uses + "\n" + tests, "validators/limits.ak", vuses + validators.toString()));
        var report = check(dir, false, "-D");
        int ran = 0;
        @SuppressWarnings("unchecked")
        var modules = (List<Map<String, Object>>) report.get("modules");
        for (var m : modules) if ("limittest".equals(m.get("name"))) ran = ((List<?>) m.get("tests")).size();
        assertEquals(n, ran);
        var build = aiken.run(dir, List.of("build"));
        assertEquals(0, build.exitCode(), build.stderr() + build.stdout());
    }

    /**
     * #262 C312, opt-in ({@code -Djoust.aiken.shapeProbe=true}): the compile points AikenEmitter's limits are measured
     * against, each a raw Aiken function under a full {@code aiken check -D} with the pinned compiler: 1,000 checks in a row
     * (MAX_STATEMENTS 250 is a quarter), a flat chain of 1,000 branches (MAX_BRANCHES 200 is a fifth) and 400 nested
     * conditionals that can fail (MAX_DEPTH 128 is under a third) compile and their tests pass. The crash points on the
     * constants (1,100 checks, 1,250 branches, 600 levels) were measured on a test worker thread's stack; the CLI's own
     * thread compiles them too (measured on 2026-12-22 with v1.1.23 on macOS), so they are records, not asserted here.
     */
    @Test
    void theMeasuredCompilePoints_compile_optIn(@TempDir Path dir) throws Exception {
        assumeTrue(Boolean.getBoolean("joust.aiken.shapeProbe"), "the shape probe is opt-in (-Djoust.aiken.shapeProbe=true)");
        var src = new StringBuilder();
        src.append("pub fn checks(x: Int) -> Int {\n");
        for (int k = 0; k < 1000; k++) src.append("  expect x + ").append(k).append(" > 0\n");
        src.append("  x\n}\n\npub fn branches(x: Int) -> Int {\n  if x == 0 {\n    0\n  }");
        for (int k = 1; k < 1000; k++) src.append(" else if x == ").append(k).append(" {\n    ").append(k).append("\n  }");
        src.append(" else {\n    0 - 1\n  }\n}\n\npub fn depth(x: Int) -> Int {\n  ");
        String nested = "x";
        for (int k = 0; k < 400; k++) nested = "if x / " + (k + 1) + " >= 0 { " + nested + " } else { 0 }";
        src.append(nested).append("\n}\n\n");
        src.append("test probe_checks() {\n  checks(5) == 5\n}\n\ntest probe_branches() {\n  branches(999) == 999\n}\n\n")
                .append("test probe_depth() {\n  depth(5) == 5\n}\n");
        project(dir, List.of(), Map.of("lib/shapeprobe.ak", src.toString()));
        var report = check(dir, false, "-D");
        int ran = 0;
        @SuppressWarnings("unchecked")
        var modules = (List<Map<String, Object>>) report.get("modules");
        for (var m : modules) if ("shapeprobe".equals(m.get("name"))) ran = ((List<?>) m.get("tests")).size();
        assertEquals(3, ran, "the three probes ran");
    }

    /**
     * E9 (review r2 on #229): forcing a value costs a constant amount, whatever its size. {@code expect t == t} walked the
     * value, so a recursion over a list was quadratic ({@code build(400)} went from 0.55 G to 23.6 G CPU, over the 10 G
     * per-transaction limit). The same module without its forces (they are what keep the evaluation order, and the
     * differential tests fail without them) is the baseline: a 400-deep list recursion and a paying {@code if} inside an
     * 80-step loop each stay within 2.5x of it (built: 1.03 G against 0.55 G, two forces a step; quadratic would be 40x).
     */
    @Test
    void forcingCostsAConstantAmount(@TempDir Path dir) throws Exception {
        String src = """
                jsc 1
                package t.cost
                fn build(k: Int): List<Int> = k <= 0 ? [] : [k, ...build(k - 1)]
                contract Cost {
                  state { owner: Key, n: Int }
                  init() { return { owner: caller, n: 0 } }
                  view built(k: Int): Int = build(k).length
                  action spread(to: Key) only owner {
                    for (const i of range(0, 80)) {
                      if i % 2 == 0 { pay(to, 1) }
                    }
                    return { ...state, n: state.n + 1 }
                  }
                }
                """;
        var forced = JscV2.lowerAiken(src, "Cost.jsc");
        String ak = forced.transitionsAk();
        String bare = ak.replaceAll("(?m)^ *expect j__seq\\(j__\\w+\\)\n", "");
        assertTrue(ak.split("expect j__seq\\(", -1).length - 1 >= 4 && !bare.contains("expect j__seq("), ak);
        String key = "#\"" + "ab".repeat(28) + "\"";
        String tests = "use " + forced.modulePath() + "/transitions as t\nuse " + forced.modulePath() + "/types.{State}\n\n" + OPAQUE
                + "test built() {\n  t.built(o(State { owner: " + key + ", n: 0 }), o(400)) == 400\n}\n\n"
                + "test spread() {\n  let r = t.spread(o(State { owner: " + key + ", n: 0 }), o(" + key + "))\n  r == r\n}\n";
        var cost = new LinkedHashMap<String, long[]>();
        for (var variant : List.of(forced, new JscV2.AikenLowered(forced.lowered(), forced.contract(), forced.modulePath(),
                forced.typesAk(), bare, forced.bindingJson(), forced.bindingSha256(), forced.messages()))) {
            Path d = Files.createDirectories(dir.resolve(variant == forced ? "forced" : "bare"));
            project(d, List.of(variant), Map.of("lib/costtest.ak", tests));
            var report = check(d, false);
            @SuppressWarnings("unchecked")
            var modules = (List<Map<String, Object>>) report.get("modules");
            for (var m : modules) {
                if (!"costtest".equals(m.get("name"))) continue;
                @SuppressWarnings("unchecked")
                var ts = (List<Map<String, Object>>) m.get("tests");
                for (var t : ts) {
                    @SuppressWarnings("unchecked")
                    var units = (Map<String, Object>) t.get("execution_units");
                    cost.computeIfAbsent((String) t.get("title"), k -> new long[2])[variant == forced ? 0 : 1] = ((Number) units.get("cpu")).longValue();
                }
            }
        }
        for (var e : cost.entrySet()) {
            long f = e.getValue()[0], b = e.getValue()[1];
            System.out.printf("[aiken] cost %s: forced %,d cpu, unforced %,d cpu (%.2fx)%n", e.getKey(), f, b, (double) f / b);
            assertTrue(b > 0 && f <= b * 2.5, e.getKey() + ": forced " + f + " vs unforced " + b);
        }
        assertEquals(Set.of("built", "spread"), cost.keySet());
    }


    // ------------------------------------------------------------------ the differential test

    /** {@code text} (the file {@code name}) lowered for Aiken: an example with the examples' modules, else on its own. */
    static JscV2.AikenLowered lowerAiken(String name, String text) {
        return lowerAiken(name, text, Map.of());
    }

    /**
     * M3 (RandomJsc's M3 programs, whose files import each other): a source named by its module id ({@code t/gen3/…})
     * is lowered under the modules of {@code sources} named so; any other as {@link #lowerAiken(String, String)} lowers it.
     */
    static JscV2.AikenLowered lowerAiken(String name, String text, Map<String, String> sources) {
        if (name.contains("/")) return JscV2.lowerAiken(text, base(name), name, modulesOf(sources), JavaLibraries.NONE);
        String id = Examples.DIR + name;
        if (text.equals(Examples.files().get(id))) return JscV2.lowerAiken(text, name, id, Examples.modules(), JavaLibraries.NONE);
        return JscV2.lowerAiken(text, name);
    }

    /** {@code text} (the file {@code name}) checked, as {@link #lowerAiken(String, String)} lowers it. */
    static Ir.Program checked(String name, String text) {
        return checked(name, text, Map.of());
    }

    static Ir.Program checked(String name, String text, Map<String, String> sources) {
        if (name.contains("/")) return JscV2.check(text, base(name), name, modulesOf(sources), JavaLibraries.NONE, null);
        String id = Examples.DIR + name;
        if (text.equals(Examples.files().get(id))) return JscV2.check(text, name, id, Examples.modules(), JavaLibraries.NONE, null);
        return JscV2.check(text, name, null);
    }

    private static String base(String id) {
        return id.substring(id.lastIndexOf('/') + 1);
    }

    /** The sources named by a module id. */
    private static JscModules modulesOf(Map<String, String> sources) {
        var files = new LinkedHashMap<String, String>();
        sources.forEach((k, v) -> {
            if (k.contains("/")) files.put(k, v);
        });
        return JscModules.of(files);
    }

    /** The M2 examples (and the M3-listed ones whose features are all M2's), for the differential test. */
    static Map<String, String> m2Sources() throws Exception {
        var out = new LinkedHashMap<String, String>();
        for (String n : JscV2AikenEmitterTest.M2) out.put(n + ".jsc", JscV2AikenEmitterTest.source(n));
        for (String n : JscV2AikenEmitterTest.M2_EARLY) out.put(n + ".jsc", JscV2AikenEmitterTest.source(n));
        return out;
    }

    /** M3: the examples with owned objects, migration, the purposes, batched actions and keyed objects. */
    static Map<String, String> m3Sources() throws Exception {
        var out = new LinkedHashMap<String, String>();
        for (String n : JscV2AikenEmitterTest.M3) out.put(n + ".jsc", JscV2AikenEmitterTest.source(n));
        return out;
    }

    /**
     * M4's library example: Shop, whose fees.jsc the examples' modules resolve (its fns are emitted into Shop's transitions).
     * The BigMap examples are compared on the validators instead (the four-way tests' Aiken leg and native pass,
     * aikenLegM4Test): a transition takes a map as the validator gives it, opened by the claim it proves.
     */
    static Map<String, String> m4Sources() throws Exception {
        var out = new LinkedHashMap<String, String>();
        out.put("Shop.jsc", JscV2AikenEmitterTest.source("Shop"));
        return out;
    }

    /** The source of every contract the differential test runs: the M1 examples and the coverage contracts. */
    static Map<String, String> sources() throws Exception {
        var out = new LinkedHashMap<String, String>();
        for (String n : JscV2AikenEmitterTest.M1) out.put(n + ".jsc", JscV2AikenEmitterTest.source(n));
        try (Stream<Path> s = Files.list(STRESS)) {
            for (Path f : s.filter(f -> f.toString().endsWith(".jsc.txt")).sorted().toList()) out.put(jscName(f), Files.readString(f));
        }
        return out;
    }

    static final int CASES = Integer.getInteger("jsc.aikenCases", 30);
    static final int SLOW_MS = Integer.getInteger("jsc.aikenSlowMs", 60);
    static final java.util.concurrent.ExecutorService POOL = java.util.concurrent.Executors.newCachedThreadPool(r -> {
        var t = new Thread(r, "interpreter");
        t.setDaemon(true);
        return t;
    });

    /**
     * ADR-0026 I8 over the M1 examples and the coverage contracts: the same refusal message, or the same value. The
     * oracle is the interpreter, which evaluates operands in source order, as this backend does. The Java lowering
     * departs from source order in two places, issue #231: a byte {@code >}/{@code >=} evaluates its right operand
     * first, and a list with a spread evaluates the spread before its items, the items right to left. Where two such
     * operands both fail, Java names the other check until #231 is fixed (E10, review r2 on #229).
     */
    @Test
    void everyTransitionAgreesWithTheInterpreter(@TempDir Path dir) throws Exception {
        var report = differential(keep(dir, "examples"), sources(), CASES);
        report.print("M1 examples and coverage contracts");
        report.assertAgreement();
        assertTrue(report.refused > 50 && report.calls - report.refused > 300, report.toString());
    }

    /**
     * ADR-0026 I8 over the M2 examples (values, effects, params, reads, deposits, events, inline maps): the same refusal
     * message (the effects' keys #send:, #mint:, #accept:, #deposit:, #funds:, the inputs' #params:, #read:, #memo:), or
     * the same value, with the same result record (payouts, sends, mint, accepted, deposits, events in source order).
     */
    @Test
    void theM2ExamplesAgreeWithTheInterpreter(@TempDir Path dir) throws Exception {
        var report = differential(keep(dir, "m2examples"), m2Sources(), CASES);
        report.print("M2 examples");
        report.assertAgreement();
        assertTrue(report.refused > 50 && report.calls - report.refused > 150, report.toString());
    }

    /**
     * ADR-0026 I8 over the M3 examples: owned methods (the object, the shared state, a move's destination, an admitted
     * object), init migrate (the prior state, a checked input: #old:), the purposes' handlers (a withdrawal's sends, a
     * certificate, a voter's vote, a proposal: the ledger's values decoded by the stdlib's types), batched and keyed
     * objects' methods: the same refusal message, or the same value. {@link #refusalTracesAgreeOnRandomM3Programs} runs
     * random bodies in the same methods.
     */
    @Test
    void theM3ExamplesAgreeWithTheInterpreter(@TempDir Path dir) throws Exception {
        var report = differential(keep(dir, "m3examples"), m3Sources(), CASES);
        report.print("M3 examples");
        report.assertAgreement();
        assertTrue(report.refused > 50 && report.calls - report.refused > 300, report.toString());
    }

    /**
     * ADR-0026 I8 over M4's library example: Shop's transitions, the library's records and enums in their arguments and
     * the library's fns (requires, values, payouts, self-recursion) in their bodies: the same refusal message, or the same
     * value.
     */
    @Test
    void theM4LibraryExampleAgreesWithTheInterpreter(@TempDir Path dir) throws Exception {
        var report = differential(keep(dir, "m4examples"), m4Sources(), CASES);
        report.print("M4 library example");
        report.assertAgreement();
        assertTrue(report.refused > 5 && report.calls - report.refused > 30, report.toString());
    }

    /**
     * ADR-0026 I8 on random M2 programs ({@link RandomJsc#programM2}): inline maps (keys of every length, a Map argument
     * out of canonical order or with a key over 64 bytes), Value arithmetic (quantities out of range, negative under
     * covers) and stored values, and emit, mint, send beside pay in arms and loops.
     */
    @Test
    void refusalTracesAgreeOnRandomM2Programs(@TempDir Path dir) throws Exception {
        var sources = new LinkedHashMap<String, String>();
        long seed = Long.getLong("jsc.aikenSeed", 20261220L) + 2000;
        for (int i = 0; i < PROGRAMS; i++) sources.put("H" + i + ".jsc", RandomJsc.programM2(seed + i, i));
        var report = differential(keep(dir, "random2"), sources, PROGRAM_CASES);
        report.print(PROGRAMS + " random M2 programs (seed " + seed + ")");
        report.assertAgreement();
        assertTrue(report.refused >= 500 && report.calls - report.refused >= 150, report.toString());
        for (String k : List.of("#input:*", "#mint:*", "#send:*", "Map.set: a key has at most 64 bytes", ""))
            assertTrue(report.byMessage.containsKey(k), k + " never compared: " + report);
    }

    /**
     * ADR-0026 I8 on random M3 programs ({@link RandomJsc#programM3}, the coordinator's decision 3): RandomJsc's bodies in
     * owned methods (reading the shared state, a move's destination, an admitted object), an owned destroy, keyed
     * objects' methods or a batched action, certify, vote and propose handlers (divisions by zero, std/certs), a
     * withdraw handler's sends and an init migrate's prior state (#old:), each against the interpreter.
     */
    @Test
    void refusalTracesAgreeOnRandomM3Programs(@TempDir Path dir) throws Exception {
        var sources = new LinkedHashMap<String, String>();
        long seed = Long.getLong("jsc.aikenSeed", 20261220L) + 3000;
        for (int i = 0; i < PROGRAMS / 3; i++) sources.putAll(RandomJsc.programM3(seed + i, i));
        var report = differential(keep(dir, "random3"), sources, PROGRAM_CASES);
        report.print(PROGRAMS / 3 + " random M3 programs (seed " + seed + ")");
        report.assertAgreement();
        assertTrue(report.refused >= 500 && report.calls - report.refused >= 150, report.toString());
        // A withdrawal's sends carry no #send: check in the transition: its validator checks them (lovelace only, totalling
        // the amount), as the Java lowering's does (M3c, ADR-0010 D1).
        for (String k : List.of("#old:*", ""))
            assertTrue(report.byMessage.containsKey(k), k + " never compared: " + report);
    }

    static final int PROGRAMS = Integer.getInteger("jsc.aikenPrograms", 60);
    static final int PROGRAM_CASES = Integer.getInteger("jsc.aikenProgramCases", 14);

    /**
     * ADR-0026 I8 on random programs (review r1 on #229, C1, C4, C5): each call refuses on both sides with the same
     * message (the first check that fails, in Java's evaluation order), or agrees on the value. {@link RandomJsc}'s
     * contracts fail in many positions; {@code -Djsc.aikenPrograms=<n>} and {@code -Djsc.aikenProgramCases=<n>} scale it.
     * The oracle is the interpreter (source order); see {@link #everyTransitionAgreesWithTheInterpreter} and issue #231
     * for the two places the Java lowering's order differs.
     */
    @Test
    void refusalTracesAgreeOnRandomPrograms(@TempDir Path dir) throws Exception {
        var sources = new LinkedHashMap<String, String>();
        long seed = Long.getLong("jsc.aikenSeed", 20261220L);
        for (int i = 0; i < PROGRAMS; i++) sources.put("G" + i + ".jsc", RandomJsc.program(seed + i, i));
        var report = differential(keep(dir, "random"), sources, PROGRAM_CASES);
        report.print(PROGRAMS + " random programs (seed " + seed + ")");
        report.assertAgreement();
        assertTrue(report.refused >= 1000 && report.byMessage.size() >= 20, report.toString());
    }

    /**
     * The forcing under {@code -t silent} (review r3 note): with no traces, Aiken's optimizer has the most freedom to
     * drop or move a binding, so the verdicts of the random programs must still agree (refusal messages are not traced).
     */
    @Test
    void verdictsAgreeUnderSilentTraces(@TempDir Path dir) throws Exception {
        var sources = new LinkedHashMap<String, String>();
        long seed = Long.getLong("jsc.aikenSeed", 20261220L) + 1000;
        for (int i = 0; i < PROGRAMS / 2; i++) sources.put("S" + i + ".jsc", RandomJsc.program(seed + i, i));
        var report = differential(keep(dir, "silent"), sources, PROGRAM_CASES, "silent");
        report.print(PROGRAMS / 2 + " random programs under -t silent (seed " + seed + ")");
        report.assertAgreement();
        assertTrue(report.refused >= 500, report.toString());
    }

    private static Path keep(Path dir, String name) throws IOException {
        String k = System.getProperty("jsc.aikenKeep");
        return k == null ? dir : Files.createDirectories(Path.of(k, name));
    }

    /** What a differential run found: calls, refusals, refusals whose message was compared, and the disagreements. */
    static final class Report {
        int calls, refused, compared, entryDecode;
        final Map<String, Integer> byKind = new TreeMap<>();
        final Map<String, Integer> byMessage = new TreeMap<>();
        final List<String> failures = new ArrayList<>();

        void print(String what) {
            System.out.println("[aiken differential] " + what + ": " + this);
        }

        void assertAgreement() {
            assertTrue(failures.isEmpty(), failures.size() + " of " + calls + " calls disagree:\n"
                    + String.join("\n", failures.subList(0, Math.min(Integer.getInteger("jsc.aikenShow", 20), failures.size()))));
            // Review r4 on #236 (Fable): the calls are typed Aiken literals, so honest data: an entry decode that refuses
            // one is a decoder refusing honest data.
            assertEquals(0, entryDecode, "calls refused at the entry decode (honest typed data)");
        }

        @Override
        public String toString() {
            return calls + " calls, " + refused + " refused (" + compared + " refusal messages compared, " + byMessage.size()
                    + " distinct; " + entryDecode + " refused by both, Aiken at its entry decode), by kind " + byKind;
        }
    }

    /**
     * The Aiken traces (compact) a refusal must leave: the require's message, a support function's message (the
     * interpreter's domain message), the check's key ({@code #pay:}, {@code #input:}: the interpreter names no position,
     * so a prefix), or nothing for a builtin's own failure (a division by zero).
     */
    static String expectedTrace(Interpreter.Refused r, Ir.Method m) {
        String k = r.refusal();
        if (k.equals("domain:/") || k.equals("domain:%")) return "";
        if (k.equals("domain:pay")) return "#pay:*";
        // M2: the effects' keys, and the inputs' (the params of an init, a read state, a deposit's memo).
        if (k.equals("domain:send")) return "#send:*";
        if (k.equals("domain:deposit")) return "#deposit:*";
        if (k.equals("domain:accepted")) return "#funds:*";
        // A quantity out of the 128-bit range (a mint's net, a sum of accepts, Value's operations, covers of a negative
        // quantity) is a builtin's failure in JuLC (insertCoin, unionValue, valueContains): no message, as in Aiken.
        if (r.getMessage().contains("a quantity out of the 128-bit range") || r.getMessage().contains("a token name over 32 bytes")
                || k.equals("domain:covers")) return "";
        if (k.equals("domain:mint")) return "#mint:*";
        if (k.equals("domain:accept")) return "#accept:*";
        if (k.equals("input:params")) return "#params:*";
        if (k.equals("input:deposits")) return "#memo:*";
        if (k.startsWith("input:") && m != null && m.reads().stream().anyMatch(rd -> rd.local().name.equals(k.substring("input:".length()))))
            return "#read:*";
        // M3: an init migrate's prior state, a checked input of its own key.
        if (k.startsWith("input:") && m != null && m.migration() != null && m.migration().old().name.equals(k.substring("input:".length())))
            return "#old:*";
        if (k.startsWith("input:")) return "#input:*";
        // The interpreter names the row (byteAt:); the message on chain is BytesAdapter.at's (Std's table), on both backends.
        if (k.equals("domain:byteAt")) return r.getMessage().replaceFirst("^byteAt: ", "at: ");
        // Likewise asKey/asHash: the interpreter's message is generic, the Java lowering's (and Aiken's) names the hash.
        if (k.equals("domain:asKey")) return "asKey: not a 28-byte key hash";
        if (k.equals("domain:asHash")) return "asHash: not a 28-byte script hash";
        return r.getMessage();
    }

    /**
     * Review r3 on #236: both refuse, the Aiken code at its entry decode of the params or a read state (a malformed field
     * the Java lowering never reads before its own refusal). The trace class of a malformed deployment input is the
     * entry decode's by design (an I8 exception for those inputs only).
     */
    static boolean entryDecode(String expected, List<String> traces) {
        return !expected.isEmpty() && traces != null && traces.size() == 1
                && (traces.get(0).startsWith("#params:") || traces.get(0).startsWith("#read:") || traces.get(0).startsWith("#old:"));
    }

    static boolean traceMatches(String expected, List<String> traces) {
        if (expected.isEmpty()) return traces == null || traces.isEmpty();
        if (traces == null || traces.size() != 1) return false;
        return expected.endsWith("*") ? traces.get(0).startsWith(expected.substring(0, expected.length() - 1)) : traces.get(0).equals(expected);
    }

    /**
     * Every transition of {@code sources} on {@code cases} random calls each, against the reference interpreter
     * ({@link Interpreter#transition}): an Aiken test per call, run with compact traces, that equals the interpreter's
     * value, or (a {@code fail} test) refuses with the interpreter's message.
     */
    static Report differential(Path dir, Map<String, String> sources, int cases) throws Exception {
        return differential(dir, sources, cases, "compact");
    }

    /** The differential run under trace level {@code traces}; under {@code silent} only verdicts and values are compared. */
    static Report differential(Path dir, Map<String, String> sources, int cases, String traces0) throws Exception {
        var report = new Report();
        var lowered = new ArrayList<JscV2.AikenLowered>();
        var tests = new LinkedHashMap<String, String>();
        var cases0 = new LinkedHashMap<String, String>();   // "module.test" -> what it checks, for the failure message
        var traces = new LinkedHashMap<String, String>();   // "module.test" -> the trace a refusal must leave
        int n = 0;
        for (var src : sources.entrySet()) {
            var a = lowerAiken(src.getKey(), src.getValue(), sources);
            lowered.add(a);
            Ir.Program p = checked(src.getKey(), src.getValue(), sources);
            var interp0 = new Interpreter(p, Interpreter.JDK_HASHES);
            var emitted = AikenEmitter.emit(p);
            var gen = new Gen(p, new Random(src.getKey().hashCode() ^ src.getValue().hashCode()));
            var body = new StringBuilder();
            String mod = "difftest/" + a.modulePath().replace('/', '_');
            var names = gen.typeNames(emitted);
            body.append("use joust/context.{Ctx}\nuse joust/payout.{Payout}\nuse ").append(a.modulePath()).append("/transitions as t\nuse ")
                    .append(a.modulePath()).append("/types.{").append(String.join(", ", names)).append("}\n");
            Gen.LIBS.forEach((alias, module) -> body.append("use ").append(module).append(" as ").append(alias).append("\n"));
            body.append("\n").append(OPAQUE);
            for (AikenEmitter.Function f : emitted.functions()) {
                Ir.Method m = p.method(f.method());
                for (int k = 0; k < cases; k++) {
                    // M3: an owned method's input is an object of its type; a purpose's handler has none.
                    Interpreter.Rec state = m.kind().creates() || m.kind().purpose() ? null
                            : (Interpreter.Rec) gen.trusted(m.on() != null ? new Ty.Rec(m.on()) : Ty.STATE, 2);
                    var args = new ArrayList<Object>();
                    for (Ir.Local l : m.params()) args.add(gen.value(l.type, 2));
                    directed(m, args, k);
                    // M3c: the interpreter calls a vote handler with the voter and its votes; the transition is called per vote.
                    List<Object> iargs = m.kind() == Ir.Kind.VOTE ? List.of(args.get(0), List.of(List.of(args.get(1), args.get(2)))) : args;
                    Interpreter.Tx tx = m.kind() == Ir.Kind.VIEW ? null : gen.tx(m);
                    // The params a call is made under: checked by an init (#params:), the deployment's otherwise.
                    Interpreter.Rec params = p.params() == null ? null
                            : (Interpreter.Rec) (m.kind().createsInstance() ? gen.value(new Ty.Rec(Ir.PARAMS), 2) : gen.decoded(new Ty.Rec(Ir.PARAMS), 2));
                    var interp = params == null ? interp0 : interp0.withParams(params);
                    String expected;
                    Interpreter.Refused refusal = null;
                    try {
                        Interpreter.Rec st = state;
                        var call0 = POOL.submit(() -> interp.transition(m.name(), st, iargs, tx));
                        Interpreter.Outcome o;
                        try {
                            o = call0.get(SLOW_MS, TimeUnit.MILLISECONDS);
                        } catch (java.util.concurrent.TimeoutException slow) {
                            // A long range or a deep recursion: Aiken's test machine is far slower than the interpreter,
                            // and such a call would not fit a transaction's budget anyway. Left out.
                            call0.cancel(true);
                            continue;
                        } catch (java.util.concurrent.ExecutionException x) {
                            if (x.getCause() instanceof RuntimeException re) throw re;
                            throw x;
                        }
                        expected = switch (f.returns()) {
                            case "state" -> gen.lit(o.value(), f.result());
                            case "record" -> gen.result(emitted, f.record(), o);
                            case "payouts" -> payouts(gen, o.payouts());
                            case "sends" -> gen.sends(o.sends());
                            default -> gen.lit(o.value(), f.result());
                        };
                    } catch (Interpreter.Refused r) {
                        expected = r.getMessage();
                        refusal = r;
                    } catch (Interpreter.Limit | Interpreter.Cancelled | UnsupportedOperationException | IllegalArgumentException skip) {
                        continue;   // no answer (a stack limit, blake2b without a provider): nothing to compare
                    }
                    var call = new ArrayList<String>();
                    for (AikenEmitter.Param prm : f.params()) call.add(gen.arg(prm, m, state, args, params, tx, 2));
                    // Each argument through o(): a validator passes runtime values, never constants the optimizer folds
                    // into the body (see OPAQUE).
                    String invocation = "t." + f.function() + "(" + String.join(", ", call.stream().map(c -> "o(" + c + ")").toList()) + ")";
                    if (invocation.length() + expected.length() > 6000) continue;   // too large to compile quickly
                    String title = "c" + (++n);
                    if (refusal != null) {
                        report.refused++;
                        report.byKind.merge(refusal.refusal().replaceAll(":.*", ""), 1, Integer::sum);
                        traces.put(mod + "." + title, expectedTrace(refusal, m));
                        body.append("test ").append(title).append("() fail {\n  let r = ").append(invocation).append("\n  r == r\n}\n\n");
                    } else {
                        body.append("test ").append(title).append("() {\n  ").append(invocation).append(" == ").append(expected).append("\n}\n\n");
                    }
                    cases0.put(mod + "." + title, src.getKey() + " " + m.name() + ": " + invocation + (refusal != null ? " refused: " + expected : " == " + expected));
                }
            }
            tests.put("lib/" + mod + ".ak", body.toString());
        }
        project(dir, lowered, tests);
        var json = check(dir, true, "-t", traces0);
        @SuppressWarnings("unchecked")
        var modules = (List<Map<String, Object>>) json.get("modules");
        for (var m : modules) {
            String name = (String) m.get("name");
            if (!name.startsWith("difftest/")) continue;
            @SuppressWarnings("unchecked")
            var ts = (List<Map<String, Object>>) m.get("tests");
            for (var t : ts) {
                report.calls++;
                String key = name + "." + t.get("title");
                if (!"pass".equals(t.get("status"))) {
                    report.failures.add(cases0.get(key));
                    continue;
                }
                String want = traces.get(key);
                if (want == null || traces0.equals("silent")) continue;
                @SuppressWarnings("unchecked")
                var got = (List<String>) t.get("traces");
                report.compared++;
                report.byMessage.merge(want, 1, Integer::sum);
                if (traceMatches(want, got)) continue;
                if (entryDecode(want, got)) {
                    report.entryDecode++;
                    continue;
                }
                report.failures.add(cases0.get(key) + " -- but Aiken traced " + got);
            }
        }
        assertEquals(n, report.calls, "every generated test ran");
        return report;
    }

    /**
     * {@code o(x)}: x, out of reach of Aiken's constant folding (a recursive function is never evaluated at compile
     * time), so that a test calls a transition as the validator does, with values the compiler does not know. Aiken
     * v1.1.23 panics (TryFromBigIntError) when it folds a sliceByteString whose arguments are all constants with an
     * integer beyond 64 bits: generated code never lets it (the emitter's j__opaque), and these tests must not either.
     */
    static final String OPAQUE = """
            fn o(x: a) -> a {
              if x == x {
                x
              } else {
                o(x)
              }
            }

            """;

    /**
     * Directed vectors first (E5): call 0 with every Int parameter 0 and every Bool true, call 1 with them 0 and false,
     * then each Int parameter 0 in turn (the others random), so a failing value in each lazy position is a tested
     * property, not a sampled one.
     */
    static void directed(Ir.Method m, List<Object> args, int k) {
        var ps = m.params();
        if (k < 2) {
            for (int i = 0; i < ps.size(); i++) {
                if (ps.get(i).type.equals(Ty.INT)) args.set(i, BigInteger.ZERO);
                else if (ps.get(i).type.equals(Ty.BOOL)) args.set(i, k == 0);
            }
            return;
        }
        var ints = new ArrayList<Integer>();
        for (int i = 0; i < ps.size(); i++) if (ps.get(i).type.equals(Ty.INT)) ints.add(i);
        if (k - 2 < ints.size()) args.set(ints.get(k - 2), BigInteger.ZERO);
    }

    static String payouts(Gen g, List<Interpreter.Payment> ps) {
        var out = new ArrayList<String>();
        for (var p : ps) out.add("Payout { to: " + g.bytes(p.to()) + ", lovelace: " + p.lovelace() + " }");
        return "[" + String.join(", ", out) + "]";
    }

    /** Random values of a contract's types, the interpreter's representation, and their Aiken literals. */
    static final class Gen {
        final Ir.Program p;
        final Random r;
        final Interpreter.Bytes caller;
        /** The contract's policy and the instance's id (M2: funds.policy, funds.self). */
        final Interpreter.Bytes policy, self;
        /** While true, values are as a state holds them: canonical maps (a state is not a checked input). */
        private boolean trusted;

        /**
         * Review R3 on #243: whether the value being generated is one the transition decodes at entry beyond what JuLC
         * checks (the deployment's params a method reads, #params:, which refuse a Key or credential hash of 27 bytes and
         * a pointer address: a mis-deployment, pinned by JscV2AikenM3RawDataTest). Only there are such values left out;
         * states and every other input keep them, so both sides meet them.
         */
        private boolean decoded;
        static final long[] INTS = {-1, 0, 1, 2, 3, 5, 7, 10, 28, 31, 64, 99, 100, 1000, 10000, 1_000_000, 2_000_000, -7, -100};

        /** The library modules a test module's literals name, by the alias they are written with. */
        static final Map<String, String> LIBS = new java.util.LinkedHashMap<>(Map.of("jf", "joust/funds", "caddr", "cardano/address",
                "ctx", "cardano/transaction", "bi", "aiken/builtin", "j__ledger", "joust/ledger", "governance", "cardano/governance",
                "cb", "aiken/cbor"));

        Gen(Ir.Program p, Random r) {
            this.p = p;
            this.r = r;
            this.caller = key();
            this.policy = key();
            byte[] id = new byte[32];
            r.nextBytes(id);
            this.self = Interpreter.Bytes.of(id);
        }

        /** Edge values (E5): about a third of the draws, 0 the most often. */
        static final long[] EDGES = {0, 0, 0, 0, 1, -1, 2, 3, -5, 28, 31, 32, 2147483647L, 2147483648L, -2147483648L};

        BigInteger integer() {
            if (r.nextInt(3) == 0) return BigInteger.valueOf(EDGES[r.nextInt(EDGES.length)]);
            int k = r.nextInt(10);
            if (k < 6) return BigInteger.valueOf(INTS[r.nextInt(INTS.length)]);
            if (k < 9) return BigInteger.valueOf(r.nextInt(2001) - 300);
            return BigInteger.TWO.pow(70 + r.nextInt(60)).multiply(BigInteger.valueOf(r.nextBoolean() ? 1 : -1));
        }

        Interpreter.Bytes key() {
            byte[] b = new byte[28];
            r.nextBytes(b);
            return Interpreter.Bytes.of(b);
        }

        Interpreter.Bytes bytesValue() {
            int[] lengths = {0, 1, 2, 3, 8, 28, 28, 32, 33};
            byte[] b = new byte[lengths[r.nextInt(lengths.length)]];
            r.nextBytes(b);
            return Interpreter.Bytes.of(b);
        }

        /** {@code t}'s value as the entry decode of the params accepts it (no 27-byte Key or credential, no pointer). */
        Object decoded(Ty t, int depth) {
            boolean before = decoded;
            decoded = true;
            try {
                return trusted(t, depth);
            } finally {
                decoded = before;
            }
        }

        /** {@code t}'s value as a state holds it (canonical maps). */
        Object trusted(Ty t, int depth) {
            boolean before = trusted;
            trusted = true;
            try {
                return value(t, depth);
            } finally {
                trusted = before;
            }
        }

        Object value(Ty t, int depth) {
            return switch (t) {
                case Ty.Prim pr -> switch (pr.name()) {
                    case "Int" -> integer();
                    case "Bool" -> r.nextBoolean();
                    case "Bytes" -> !trusted && r.nextInt(20) == 0 ? Interpreter.Bytes.of(new byte[65]) : bytesValue();
                    // A key of 27 bytes anywhere but in the params a method decodes at entry (R3 on #243: a mis-deployment,
                    // refused there by design, review r3 on #236; R1 pins the class).
                    default -> !decoded && r.nextInt(12) == 0 ? Interpreter.Bytes.of(new byte[27]) : (r.nextInt(4) == 0 ? caller : key());
                };
                case Ty.ListT l -> {
                    int len = depth <= 0 ? 0 : r.nextInt(4);
                    var out = new ArrayList<Object>();
                    for (int i = 0; i < len; i++) out.add(value(l.elem(), depth - 1));
                    yield out;
                }
                case Ty.OptT o -> r.nextInt(3) == 0 || depth <= 0 ? Interpreter.Opt.NONE : Interpreter.Opt.some(value(o.elem(), depth - 1));
                case Ty.Rec rec -> {
                    Ir.RecordType rt = p.record(rec.name());
                    var fs = new ArrayList<Object>();
                    for (Ty ft : rt.fields().values()) fs.add(value(ft, depth - 1));
                    yield new Interpreter.Rec(rec.name(), fs);
                }
                case Ty.EnumT e -> {
                    var vs = new ArrayList<>(p.enumType(e.name()).variants().values());
                    Ir.RecordType v = vs.get(r.nextInt(vs.size()));
                    var fs = new ArrayList<Object>();
                    for (Ty ft : v.fields().values()) fs.add(value(ft, depth - 1));
                    yield new Interpreter.Rec(v.name(), fs);
                }
                // M2
                case Ty.Ledger l when l.equals(Ty.VALUE) -> valueV();
                case Ty.Ledger l when l.equals(Ty.CREDENTIAL) -> cred();
                case Ty.Ledger l -> addr();
                case Ty.MapT m -> map(m, depth);
                case Ty.Instance i -> new Interpreter.InstV(key(), self);
                // M3c
                case Ty.Gov g -> gov(t, depth);
                case Ty.LedgerMapT m -> {
                    int n = depth <= 0 ? 0 : r.nextInt(4);
                    var ks = new ArrayList<Object>();
                    var vs = new ArrayList<Object>();
                    for (int i = 0; i < n; i++) {
                        ks.add(i > 0 && r.nextInt(4) == 0 ? ks.get(0) : value(m.key(), 0));   // the ledger's order, duplicates now and then
                        vs.add(value(m.val(), depth - 1));
                    }
                    yield new Interpreter.LedgerMapV(ks, vs);
                }
                default -> throw new IllegalStateException("not generated: " + Ty.show(t));
            };
        }

        static final Interpreter.Bytes P1 = Interpreter.Bytes.of(HexFormat.of().parseHex("01".repeat(28))),
                P2 = Interpreter.Bytes.of(HexFormat.of().parseHex("fe".repeat(28)));

        /**
         * A well-formed value (the decoder's domain: policies lovelace's or 28 bytes, names at most 32 bytes, quantities in
         * the signed 128-bit range, none zero): lovelace or not, up to two policies (RandomJsc's, the contract's own, a
         * random one), names of several lengths, quantities near the range's edges now and then (so a sum overflows).
         */
        Interpreter.ValueV valueV() {
            return valueV(false);
        }

        /**
         * {@code ledger}: a value as the ledger has one (funds received, held, a deposit's): every quantity positive; held
         * without lovelace or the contract's own policy (ADR-0007 D1).
         */
        Interpreter.ValueV valueV(boolean ledger) {
            // Never a token name other than "" under the empty policy (issue #237): there the interpreter (the JVM adapter)
            // and on-chain JuLC disagree on withoutLovelace, and the Aiken twin follows on-chain JuLC, the validator whose
            // verdict it must equal (review r1 on #236, C2). JscV2AikenReviewR1Test pins that shape against on-chain JuLC.
            var m = new java.util.TreeMap<String, java.util.TreeMap<String, BigInteger>>();
            if (r.nextBoolean()) m.put("", new java.util.TreeMap<>(Map.of("", ledger ? quantity().abs() : quantity())));
            int policies = r.nextInt(3);
            for (int i = 0; i < policies; i++) {
                Interpreter.Bytes pol = switch (r.nextInt(4)) {
                    case 0 -> P1;
                    case 1 -> P2;
                    case 2 -> policy;
                    default -> key();
                };
                var ts = m.computeIfAbsent(HexFormat.of().formatHex(pol.bytes()), x -> new java.util.TreeMap<>());
                int names = 1 + r.nextInt(2);
                for (int j = 0; j < names; j++) {
                    String[] pool = {"", "00", "01", "ab", "0001", "ff00", "00".repeat(32), "ab".repeat(29)};
                    ts.put(pool[r.nextInt(pool.length)], ledger ? quantity().abs() : quantity());
                }
            }
            return new Interpreter.ValueV(m);
        }

        /** What an instance holds besides lovelace and its own token (funds.held). */
        Interpreter.ValueV held() {
            var v = valueV(true);
            var m = new java.util.TreeMap<>(v.entries());
            m.remove("");
            m.remove(HexFormat.of().formatHex(policy.bytes()));
            return new Interpreter.ValueV(m);
        }

        BigInteger quantity() {
            BigInteger q = integer();
            if (r.nextInt(12) == 0) q = BigInteger.TWO.pow(126).add(BigInteger.valueOf(r.nextInt(5)));
            if (q.bitLength() > 126) q = BigInteger.TWO.pow(126).subtract(BigInteger.ONE).multiply(BigInteger.valueOf(q.signum()));
            return q.signum() == 0 ? BigInteger.ONE : q;
        }

        /** A credential; its hash of 27 bytes now and then, but in the params a method decodes at entry (R3 on #243). */
        Interpreter.CredV cred() {
            return new Interpreter.CredV(r.nextBoolean(), !decoded && r.nextInt(12) == 0 ? Interpreter.Bytes.of(new byte[27]) : key());
        }

        /** An address: a staking hash, a pointer (but in the params a method decodes at entry, R3 on #243) or none. */
        Interpreter.AddrV addr() {
            int k = decoded ? r.nextInt(7) : r.nextInt(8);
            Interpreter.Opt stake = k < 4 ? Interpreter.Opt.NONE : k < 7 ? Interpreter.Opt.some(new Interpreter.StakeHash(cred()))
                    : Interpreter.Opt.some(new Interpreter.StakePtr(BigInteger.valueOf(r.nextInt(100)), BigInteger.ONE, BigInteger.TWO));
            return new Interpreter.AddrV(cred(), stake);
        }

        /**
         * An inline map: canonical (shorter key first, then bytewise) as a state holds it; as an argument, now and then out
         * of order (bytewise but not by length, or two equal keys), so the checked input's order rule decides.
         */
        Interpreter.MapV map(Ty.MapT t, int depth) {
            int n = depth <= 0 ? 0 : r.nextInt(4);
            var entries = new java.util.LinkedHashMap<Interpreter.Bytes, Object>();
            for (int i = 0; i < n; i++) entries.put((Interpreter.Bytes) value(t.key(), 0), value(t.val(), depth - 1));
            Interpreter.MapV m = Interpreter.MapV.of(entries);
            if (trusted || m.keys().size() < 2 || r.nextInt(4) != 0) return m;
            var ks = new ArrayList<>(m.keys());
            var vs = new ArrayList<>(m.values());
            if (r.nextBoolean()) {
                java.util.Collections.reverse(ks);
                java.util.Collections.reverse(vs);
            } else {
                ks.set(1, ks.get(0));
            }
            return new Interpreter.MapV(ks, vs);
        }

        Interpreter.Tx tx() {
            BigInteger from = BigInteger.valueOf(r.nextInt(3) == 0 ? INTS[r.nextInt(INTS.length)] : r.nextInt(2000));
            BigInteger to = from.add(BigInteger.valueOf(r.nextInt(1000)));
            BigInteger received = r.nextInt(3) == 0 ? BigInteger.ZERO : BigInteger.valueOf(r.nextInt(3_000_000));
            BigInteger balance = r.nextInt(5) == 0 ? BigInteger.ZERO : BigInteger.valueOf(r.nextInt(5_000_000));
            return new Interpreter.Tx(caller, received, balance, from, to);
        }

        /**
         * M2: the transaction of a call of {@code m}: the funds (received, held, the deposits claimed on its output, each
         * memo of the action's memo type, now and then not well formed), and each state it reads (the same).
         */
        Interpreter.Tx tx(Ir.Method m) {
            Interpreter.Tx tx = tx();
            var deposits = new ArrayList<Interpreter.DepositV>();
            Ir.Mod rv = m.receives();
            if (rv != null) {
                int n = r.nextInt(4);
                for (int i = 0; i < n; i++) deposits.add(new Interpreter.DepositV(valueV(true), rv.type() == null ? null : value(rv.type(), 2)));
            }
            Interpreter.ValueV received = r.nextInt(3) == 0 ? Interpreter.ValueV.NONE : valueV(true);
            tx = tx.withFunds(new Interpreter.FundsV(received, r.nextInt(3) == 0 ? Interpreter.ValueV.NONE : held(), policy, self, deposits));
            if (!m.reads().isEmpty()) {
                var reads = new java.util.LinkedHashMap<String, Object>();
                for (Ir.Read rd : m.reads()) reads.put(rd.field(), value(rd.local().type, 2));
                tx = tx.withReads(reads);
            }
            // M3a: the instance's state an owned method reads, a move's destination, an admitted object: this contract's
            // datums, as its validator wrote them (trusted, as the input state is).
            Ir.Owned ow = m.owned();
            if (ow != null && ow.shared() != null) tx = tx.withShared((Interpreter.Rec) trusted(ow.shared().type, 2));
            if (ow != null && ow.into() != null) tx = tx.withInto((Interpreter.Rec) trusted(ow.into().type, 2));
            if (ow != null && ow.arriving() != null) tx = tx.withArriving((Interpreter.Rec) trusted(ow.arriving().type, 2));
            // M3c: the previous version's state an init migrate adopts: another contract's datum, a checked input (#old:).
            if (m.migration() != null) tx = tx.withPrior(new Interpreter.PriorV(key(), (Interpreter.Rec) value(m.migration().old().type, 2)));
            return tx;
        }

        /** The literal of a generated function's parameter, by its role (binding /2). */
        String arg(AikenEmitter.Param prm, Ir.Method m, Interpreter.Rec state, List<Object> args, Interpreter.Rec params, Interpreter.Tx tx,
                   int depth) {
            return switch (prm.role()) {
                // M3a: an owned method's (or an owned invariant's) object is of its type.
                case "state" -> lit(state != null && prm.type() instanceof Ty.Rec rt && rt.name().equals(state.type()) ? state
                        : trusted(prm.type(), depth), prm.type());
                case "params" -> lit(params, prm.type());
                case "reads" -> lit(tx.reads().get(prm.reads()), prm.type());
                case "shared" -> lit(tx == null || tx.shared() == null ? trusted(prm.type(), depth) : tx.shared(), prm.type());
                case "into" -> lit(tx == null || tx.into() == null ? trusted(prm.type(), depth) : tx.into(), prm.type());
                case "arriving" -> lit(tx == null || tx.arriving() == null ? trusted(prm.type(), depth) : tx.arriving(), prm.type());
                case "prior" -> lit(tx == null || tx.prior() == null ? value(prm.type(), depth) : tx.prior().state(), prm.type());
                case "ctx" -> ctx(tx == null ? tx() : tx);
                case "funds" -> funds(tx.funds(), m);
                default -> lit(args.isEmpty() ? value(prm.type(), depth)
                        : args.get(m.params().stream().map(l -> l.name).toList().indexOf(prm.java())), prm.type());
            };
        }

        /** The contract's own type and constructor names a test module may name (imported unqualified). */
        TreeSet<String> typeNames(AikenEmitter.Emitted emitted) {
            var names = new TreeSet<String>(List.of("State"));
            names.addAll(p.records().keySet());
            for (Ir.EnumType e : p.enums().values()) {
                names.add(e.name());
                names.addAll(e.variants().keySet());
            }
            for (AikenEmitter.ResultRecord rr : emitted.records()) names.add(rr.name());
            if (p.params() != null) names.add(Ir.PARAMS);
            // M4: a .jsc library's records and enums, written into the contract's types module under their own names.
            for (Ir.Library l : p.libraries()) {
                names.addAll(l.records().keySet());
                for (Ir.EnumType e : l.enums().values()) {
                    names.add(e.name());
                    names.addAll(e.variants().keySet());
                }
            }
            for (Ir.Foreign f : p.contracts().values()) {
                names.add(AikenNames.typeName(f.state().name()));
                f.records().keySet().forEach(n -> names.add(AikenNames.typeName(n)));
                for (Ir.EnumType e : f.enums().values()) {
                    names.add(AikenNames.typeName(e.name()));
                    e.variants().keySet().forEach(n -> names.add(AikenNames.typeName(n)));
                }
            }
            return names;
        }

        String bytes(Interpreter.Bytes b) {
            var out = new StringBuilder("#\"");
            for (byte x : b.bytes()) out.append(String.format("%02x", x & 0xff));
            return out.append('"').toString();
        }

        String ctx(Interpreter.Tx tx) {
            return "Ctx { caller: " + bytes(tx.caller()) + ", received: " + tx.received() + ", balance: " + tx.balance() + ", valid_from: "
                    + tx.validFrom() + ", valid_to: " + tx.validTo() + " }";
        }

        /** The funds of a call of {@code m}: each deposit's memo as data, of the action's memo type (any data when untyped). */
        String funds(Interpreter.FundsV f, Ir.Method m) {
            var ds = new ArrayList<String>();
            int i = 0;
            for (Interpreter.DepositV d : f.deposits()) {
                String memo = d.memo() == null ? "0" : dataLit(d.memo(), m.receives().type());
                ds.add("jf.DepositClaim { output: " + i + ", by: ctx.OutputReference { transaction_id: #\"" + "00".repeat(32)
                        + "\", output_index: " + i + " }, value: " + valueLit(d.value(), false) + ", memo: " + memo + " }");
                i++;
            }
            return "jf.Funds { policy: " + bytes(f.policy()) + ", self: " + bytes(f.self()) + ", received: " + valueLit(f.received(), false)
                    + ", held: " + valueLit(f.held(), false) + ", deposits: [" + String.join(", ", ds) + "] }";
        }

        /**
         * A value's literal: canonical (policies, then names, bytewise), or in its wire form (names by length, then
         * bytewise: cardano-client-lib's order, as a record holds a Value field, D5).
         */
        String valueLit(Interpreter.ValueV v, boolean wire) {
            var ps = new ArrayList<String>();
            v.entries().forEach((pol, ts) -> {
                var names = new ArrayList<>(ts.keySet());
                if (wire) names.sort(java.util.Comparator.comparingInt(String::length).thenComparing(java.util.Comparator.naturalOrder()));
                var ns = new ArrayList<String>();
                for (String n : names) ns.add("Pair(#\"" + n + "\", " + ts.get(n) + ")");
                ps.add("Pair(#\"" + pol + "\", [" + String.join(", ", ns) + "])");
            });
            return "[" + String.join(", ", ps) + "]";
        }

        String credLit(Interpreter.CredV c) {
            return (c.script() ? "caddr.Script(" : "caddr.VerificationKey(") + bytes(c.hash()) + ")";
        }

        String addrLit(Interpreter.AddrV a) {
            String stake;
            if (!a.stake().present()) stake = "None";
            else if (a.stake().value() instanceof Interpreter.StakeHash h) stake = "Some(caddr.Inline(" + credLit(h.credential()) + "))";
            else {
                var ptr = (Interpreter.StakePtr) a.stake().value();
                stake = "Some(caddr.Pointer { slot_number: " + ptr.slot() + ", transaction_index: " + ptr.txIndex() + ", certificate_index: "
                        + ptr.certIndex() + " })";
            }
            return "caddr.Address { payment_credential: " + credLit(a.payment()) + ", stake_credential: " + stake + " }";
        }

        /**
         * A literal in a Data position (a memo, a datum): an empty Value or Map is written as map data, as Aiken would
         * otherwise read {@code []} as an empty list (list data).
         */
        String dataLit(Object v, Ty t) {
            // A Value as data is in its wire form, as the generated code encodes one (jvalue.data(jvalue.to_wire(v))).
            String l = t.equals(Ty.VALUE) ? valueLit((Interpreter.ValueV) v, true) : lit(v, t);
            return (t.equals(Ty.VALUE) || t instanceof Ty.MapT) && l.equals("[]") ? "bi.map_data([])" : l;
        }

        String lit(Object v, Ty t) {
            return switch (t) {
                case Ty.Prim pr -> switch (pr.name()) {
                    case "Int" -> v.toString();
                    case "Bool" -> (Boolean) v ? "True" : "False";
                    default -> bytes((Interpreter.Bytes) v);
                };
                case Ty.ListT l -> {
                    var out = new ArrayList<String>();
                    for (Object x : (Iterable<?>) v) out.add(lit(x, l.elem()));
                    yield "[" + String.join(", ", out) + "]";
                }
                case Ty.OptT o -> {
                    var opt = (Interpreter.Opt) v;
                    yield opt.present() ? "Some(" + lit(opt.value(), o.elem()) + ")" : "None";
                }
                case Ty.Rec rec -> record((Interpreter.Rec) v, p.record(rec.name()), rec.name());
                case Ty.EnumT e -> {
                    var rv = (Interpreter.Rec) v;
                    yield record(rv, p.enumType(e.name()).variants().get(rv.type()), rv.type());
                }
                case Ty.Ledger l when l.equals(Ty.VALUE) -> valueLit((Interpreter.ValueV) v, false);
                case Ty.Ledger l when l.equals(Ty.CREDENTIAL) -> credLit((Interpreter.CredV) v);
                case Ty.Ledger l -> addrLit((Interpreter.AddrV) v);
                case Ty.MapT m -> {
                    var x = (Interpreter.MapV) v;
                    var out = new ArrayList<String>();
                    for (int i = 0; i < x.keys().size(); i++) out.add("Pair(" + bytes(x.keys().get(i)) + ", " + lit(x.values().get(i), m.val()) + ")");
                    yield "[" + String.join(", ", out) + "]";
                }
                case Ty.Instance i -> {
                    var x = (Interpreter.InstV) v;
                    yield "jf.ForeignInstance { policy: " + bytes(x.policy()) + ", instance: " + bytes(x.id()) + " }";
                }
                // M3c: decoded from the ledger's data by the stdlib's type, as the validator's script context is.
                case Ty.Gov g -> "(fn(d: Data) -> " + AikenEmitter.type(t, true) + " {\n    expect x: " + AikenEmitter.type(t, true)
                        + " = d\n    x\n  })(" + govData(v, t) + ")";
                case Ty.LedgerMapT m -> "(fn(d: Data) -> " + AikenEmitter.type(t, true) + " {\n    expect x: " + AikenEmitter.type(t, true)
                        + " = d\n    x\n  })(" + govData(v, t) + ")";
                default -> throw new IllegalStateException("not generated: " + Ty.show(t));
            };
        }

        /** A list of sends' literal (an Outcome's, a withdrawal's). */
        String sends(List<Interpreter.SendV> sends) {
            var out = new ArrayList<String>();
            for (Interpreter.SendV sd : sends) {
                String datum = sd.datum() == null ? "ctx.NoDatum" : "ctx.InlineDatum(" + dataLit(sd.datum(), sd.datumType()) + ")";
                out.add("jf.Send { to: " + addrLit(sd.to()) + ", value: " + valueLit(sd.value(), false) + ", datum: " + datum + " }");
            }
            return "[" + String.join(", ", out) + "]";
        }

        /**
         * M3c: a purposes' ledger value as the script context's data (the ledger's encoding: a constructor's index, its
         * fields in order), which a test decodes with its Aiken type ({@link #lit}: a certificate as joust/ledger's TxCert,
         * the governance types as the stdlib's).
         */
        String govData(Object v, Ty t) {
            return switch (t) {
                case Ty.Prim pr -> switch (pr.name()) {
                    case "Int" -> "bi.i_data(" + v + ")";
                    case "Bool" -> "bi.constr_data(" + ((Boolean) v ? 1 : 0) + ", [])";
                    default -> "bi.b_data(" + bytes((Interpreter.Bytes) v) + ")";
                };
                case Ty.Ledger l when l.equals(Ty.CREDENTIAL) -> {
                    var c = (Interpreter.CredV) v;
                    yield "bi.constr_data(" + (c.script() ? 1 : 0) + ", [bi.b_data(" + bytes(c.hash()) + ")])";
                }
                case Ty.OptT o -> {
                    var opt = (Interpreter.Opt) v;
                    yield opt.present() ? "bi.constr_data(0, [" + govData(opt.value(), o.elem()) + "])" : "bi.constr_data(1, [])";
                }
                case Ty.ListT l -> {
                    var out = new ArrayList<String>();
                    for (Object x : (Iterable<?>) v) out.add(govData(x, l.elem()));
                    yield "bi.list_data([" + String.join(", ", out) + "])";
                }
                case Ty.LedgerMapT m -> {
                    var x = (Interpreter.LedgerMapV) v;
                    var out = new ArrayList<String>();
                    for (int i = 0; i < x.keys().size(); i++) out.add("Pair(" + govData(x.keys().get(i), m.key()) + ", " + govData(x.values().get(i), m.val()) + ")");
                    yield "bi.map_data([" + String.join(", ", out) + "])";
                }
                // Review C3 on #243: the opaque field's own data (a ParameterChange's parameters), whatever it is.
                case Ty.Gov g when g.equals(Gov.DATA) -> "(fn() -> Data {\n    expect Some(x) = cb.deserialise(#\"" + ((Interpreter.DataV) v).cborHex()
                        + "\")\n    x\n  })()";
                case Ty.Gov g -> {
                    var x = (Interpreter.GovV) v;
                    Gov.Ctor c = Gov.isSum(t) ? Gov.ctor(g.name(), x.ctor()) : Gov.RECORDS.get(g.name());
                    var out = new ArrayList<String>();
                    for (int i = 0; i < c.fields().size(); i++) out.add(govData(x.fields().get(i), c.fields().get(i).type()));
                    yield "bi.constr_data(" + c.tag() + ", [" + String.join(", ", out) + "])";
                }
                default -> throw new IllegalStateException("not a ledger field: " + Ty.show(t));
            };
        }

        /**
         * M3c: a purposes' ledger value: a ledger type's or a LedgerMap's, as the ledger has one; a registration's deposit
         * and an unregistration's refund Some or None (Some from protocol version 10 on, review F19 on #226).
         */
        Object gov(Ty t, int depth) {
            // An opaque field's data: a map, a constructor (the FourWay vector's d87980), an integer (review C3 on #243).
            if (t.equals(Gov.DATA)) return new Interpreter.DataV(List.of("a0", "d87980", "a10102", "01").get(r.nextInt(4)));
            var g = (Ty.Gov) t;
            Gov.Ctor c;
            if (Gov.isSum(t)) {
                var cs = Gov.SUMS.get(g.name());
                c = cs.get(r.nextInt(cs.size()));
            } else {
                c = Gov.RECORDS.get(g.name());
            }
            var fs = new ArrayList<Object>();
            for (Gov.Field f : c.fields()) {
                fs.add(trusted(f.type(), Math.max(depth - 1, 1)));
            }
            return new Interpreter.GovV(g.name(), c.name(), fs);
        }

        /** A record's literal; a Value field in its wire form (D5), as the generated code builds it. */
        String record(Interpreter.Rec v, Ir.RecordType rt, String name) {
            String an = rt == p.state() ? "State" : AikenNames.typeName(name);
            if (rt.fields().isEmpty()) return an;
            var parts = new ArrayList<String>();
            int i = 0;
            for (var f : rt.fields().entrySet()) {
                Object x = v.fields().get(i++);
                String l = f.getValue().equals(Ty.VALUE) ? valueLit((Interpreter.ValueV) x, true) : lit(x, f.getValue());
                parts.add(AikenNames.field(f.getKey()) + ": " + l);
            }
            return an + " { " + String.join(", ", parts) + " }";
        }

        /** A result record's literal (M2): its components, from the interpreter's outcome, in the record's order. */
        String result(AikenEmitter.Emitted emitted, String record, Interpreter.Outcome o) {
            AikenEmitter.ResultRecord rr = emitted.records().stream().filter(x -> x.name().equals(record)).findFirst().orElseThrow();
            var parts = new ArrayList<String>();
            for (var c : rr.components()) {
                String v = switch (c.getKey()) {
                    // M3a: an owned method's record holds its object.
                    case "state" -> lit(o.value(), new Ty.Rec(((Interpreter.Rec) o.value()).type()));
                    case "payouts" -> payouts(this, o.payouts());
                    case "sends" -> sends(o.sends());
                    case "mint" -> valueLit(o.mint(), false);
                    case "accepted" -> valueLit(o.accepted(), false);
                    case "deposits" -> {
                        var out = new ArrayList<String>();
                        for (Interpreter.DepositOut d : o.deposits()) {
                            out.add("jf.Deposit { policy: " + bytes(d.target().policy()) + ", instance: " + bytes(d.target().id()) + ", value: "
                                    + valueLit(d.value(), false) + ", memo: " + dataLit(d.memo(), d.memoType()) + " }");
                        }
                        yield "[" + String.join(", ", out) + "]";
                    }
                    case "events" -> {
                        var out = new ArrayList<String>();
                        for (Object e : o.events()) out.add(lit(e, new Ty.EnumT(Ir.EVENT)));
                        yield "[" + String.join(", ", out) + "]";
                    }
                    default -> throw new IllegalStateException(c.getKey());
                };
                parts.add(c.getKey() + ": " + v);
            }
            return record + " { " + String.join(", ", parts) + " }";
        }
    }
}
