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
 * ADR-0026 M1 with the pinned compiler (Aiken v1.1.23; skipped when it is absent): the generated modules of the M1
 * contracts and of a coverage contract compile with {@code aiken check -D} (no error, no warning: JSC1404 would be a JOUST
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
        for (int i = 0; i < 10; i++) sources.put("G" + i + ".jsc", RandomJsc.program(7 + i, i));
        int n = 0;
        for (var src : sources.entrySet()) {
            var a = JscV2.lowerAiken(src.getValue(), src.getKey());
            lowered.add(a);
            Ir.Program p = JscV2.check(src.getValue(), src.getKey(), null);
            var emitted = AikenEmitter.emit(p);
            var gen = new Gen(p, new Random(1));
            var body = new StringBuilder("use ").append(a.modulePath()).append("/transitions as t\n\n").append(OPAQUE);
            for (AikenEmitter.Function f : emitted.functions()) {
                Ir.Method m = p.method(f.method());
                var call = new ArrayList<String>();
                for (AikenEmitter.Param prm : f.params()) {
                    if (prm.type() == null) call.add(gen.ctx(gen.tx()));
                    else if (prm.java().equals("s__")) call.add(gen.lit(gen.value(Ty.STATE, 1), Ty.STATE));
                    else call.add(gen.lit(gen.value(prm.type(), 1), prm.type()));
                }
                body.append("test g").append(++n).append("() {\n  let r = t.").append(f.function()).append("(")
                        .append(String.join(", ", call.stream().map(c -> "o(" + c + ")").toList())).append(")\n  r == r\n}\n\n");
            }
            // The test module's own imports (-D: none unused), read from its text, which is only literals and calls.
            var used = new TreeSet<String>();
            var candidates = new ArrayList<String>(List.of("State"));
            candidates.addAll(p.records().keySet());
            for (Ir.EnumType e : p.enums().values()) candidates.addAll(e.variants().keySet());
            for (String c : candidates) if (java.util.regex.Pattern.compile("\\b" + c + " \\{|\\b" + c + "\\b(?! *:)").matcher(body).find()) used.add(c);
            if (!used.isEmpty()) body.insert(0, "use " + a.modulePath() + "/types.{" + String.join(", ", used) + "}\n");
            if (body.indexOf("Ctx {") >= 0) body.insert(0, "use joust/context.{Ctx}\n");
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
        int calls, refused, compared;
        final Map<String, Integer> byKind = new TreeMap<>();
        final Map<String, Integer> byMessage = new TreeMap<>();
        final List<String> failures = new ArrayList<>();

        void print(String what) {
            System.out.println("[aiken differential] " + what + ": " + this);
        }

        void assertAgreement() {
            assertTrue(failures.isEmpty(), failures.size() + " of " + calls + " calls disagree:\n"
                    + String.join("\n", failures.subList(0, Math.min(Integer.getInteger("jsc.aikenShow", 20), failures.size()))));
        }

        @Override
        public String toString() {
            return calls + " calls, " + refused + " refused (" + compared + " refusal messages compared, " + byMessage.size()
                    + " distinct), by kind " + byKind;
        }
    }

    /**
     * The Aiken traces (compact) a refusal must leave: the require's message, a support function's message (the
     * interpreter's domain message), the check's key ({@code #pay:}, {@code #input:}: the interpreter names no position,
     * so a prefix), or nothing for a builtin's own failure (a division by zero).
     */
    static String expectedTrace(Interpreter.Refused r) {
        String k = r.refusal();
        if (k.equals("domain:/") || k.equals("domain:%")) return "";
        if (k.equals("domain:pay")) return "#pay:*";
        if (k.startsWith("input:")) return "#input:*";
        // The interpreter names the row (byteAt:); the message on chain is BytesAdapter.at's (Std's table), on both backends.
        if (k.equals("domain:byteAt")) return r.getMessage().replaceFirst("^byteAt: ", "at: ");
        // Likewise asKey/asHash: the interpreter's message is generic, the Java lowering's (and Aiken's) names the hash.
        if (k.equals("domain:asKey")) return "asKey: not a 28-byte key hash";
        if (k.equals("domain:asHash")) return "asHash: not a 28-byte script hash";
        return r.getMessage();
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
            var a = JscV2.lowerAiken(src.getValue(), src.getKey());
            lowered.add(a);
            Ir.Program p = JscV2.check(src.getValue(), src.getKey(), null);
            var interp = new Interpreter(p, Interpreter.JDK_HASHES);
            var emitted = AikenEmitter.emit(p);
            var gen = new Gen(p, new Random(src.getKey().hashCode() ^ src.getValue().hashCode()));
            var body = new StringBuilder();
            String mod = "difftest/" + a.modulePath().replace('/', '_');
            var names = new TreeSet<String>(List.of("State"));
            names.addAll(p.records().keySet());
            for (Ir.EnumType e : p.enums().values()) {
                names.add(e.name());
                names.addAll(e.variants().keySet());
            }
            if (emitted.outcome()) names.add("Outcome");
            body.append("use joust/context.{Ctx}\nuse joust/payout.{Payout}\nuse ").append(a.modulePath()).append("/transitions as t\nuse ")
                    .append(a.modulePath()).append("/types.{").append(String.join(", ", names)).append("}\n\n")
                    .append(OPAQUE);
            for (AikenEmitter.Function f : emitted.functions()) {
                Ir.Method m = p.method(f.method());
                for (int k = 0; k < cases; k++) {
                    Interpreter.Rec state = m.kind().creates() ? null : (Interpreter.Rec) gen.value(Ty.STATE, 2);
                    var args = new ArrayList<Object>();
                    for (Ir.Local l : m.params()) args.add(gen.value(l.type, 2));
                    directed(m, args, k);
                    Interpreter.Tx tx = m.kind() == Ir.Kind.VIEW ? null : gen.tx();
                    String expected;
                    Interpreter.Refused refusal = null;
                    try {
                        Interpreter.Rec st = state;
                        var call0 = POOL.submit(() -> interp.transition(m.name(), st, args, tx));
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
                            case "state" -> gen.lit(o.value(), Ty.STATE);
                            case "outcome" -> "Outcome { state: " + gen.lit(o.value(), Ty.STATE) + ", payouts: " + payouts(gen, o.payouts()) + " }";
                            case "payouts" -> payouts(gen, o.payouts());
                            default -> gen.lit(o.value(), f.result());
                        };
                    } catch (Interpreter.Refused r) {
                        expected = r.getMessage();
                        refusal = r;
                    } catch (Interpreter.Limit | Interpreter.Cancelled | UnsupportedOperationException | IllegalArgumentException skip) {
                        continue;   // no answer (a stack limit, blake2b without a provider): nothing to compare
                    }
                    var call = new ArrayList<String>();
                    for (AikenEmitter.Param prm : f.params()) {
                        if (prm.type() == null) call.add(gen.ctx(tx));
                        else if (prm.java().equals("s__")) call.add(gen.lit(state, Ty.STATE));
                        else call.add(gen.lit(args.get(m.params().stream().map(l -> l.name).toList().indexOf(prm.java())), prm.type()));
                    }
                    // Each argument through o(): a validator passes runtime values, never constants the optimizer folds
                    // into the body (see OPAQUE).
                    String invocation = "t." + f.function() + "(" + String.join(", ", call.stream().map(c -> "o(" + c + ")").toList()) + ")";
                    if (invocation.length() + expected.length() > 6000) continue;   // too large to compile quickly
                    String title = "c" + (++n);
                    if (refusal != null) {
                        report.refused++;
                        report.byKind.merge(refusal.refusal().replaceAll(":.*", ""), 1, Integer::sum);
                        traces.put(mod + "." + title, expectedTrace(refusal));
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
                if (!traceMatches(want, got)) report.failures.add(cases0.get(key) + " -- but Aiken traced " + got);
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
        static final long[] INTS = {-1, 0, 1, 2, 3, 5, 7, 10, 28, 31, 64, 99, 100, 1000, 10000, 1_000_000, 2_000_000, -7, -100};

        Gen(Ir.Program p, Random r) {
            this.p = p;
            this.r = r;
            this.caller = key();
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

        Object value(Ty t, int depth) {
            return switch (t) {
                case Ty.Prim pr -> switch (pr.name()) {
                    case "Int" -> integer();
                    case "Bool" -> r.nextBoolean();
                    case "Bytes" -> bytesValue();
                    default -> r.nextInt(12) == 0 ? Interpreter.Bytes.of(new byte[27]) : (r.nextInt(4) == 0 ? caller : key());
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
                default -> throw new IllegalStateException("not M1: " + Ty.show(t));
            };
        }

        Interpreter.Tx tx() {
            BigInteger from = BigInteger.valueOf(r.nextInt(3) == 0 ? INTS[r.nextInt(INTS.length)] : r.nextInt(2000));
            BigInteger to = from.add(BigInteger.valueOf(r.nextInt(1000)));
            BigInteger received = r.nextInt(3) == 0 ? BigInteger.ZERO : BigInteger.valueOf(r.nextInt(3_000_000));
            BigInteger balance = r.nextInt(5) == 0 ? BigInteger.ZERO : BigInteger.valueOf(r.nextInt(5_000_000));
            return new Interpreter.Tx(caller, received, balance, from, to);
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
                case Ty.Rec rec -> record((Interpreter.Rec) v, p.record(rec.name()));
                case Ty.EnumT e -> {
                    var rv = (Interpreter.Rec) v;
                    yield record(rv, p.enumType(e.name()).variants().get(rv.type()));
                }
                default -> throw new IllegalStateException("not M1: " + Ty.show(t));
            };
        }

        String record(Interpreter.Rec v, Ir.RecordType rt) {
            if (rt.fields().isEmpty()) return rt.name();
            var parts = new ArrayList<String>();
            int i = 0;
            for (var f : rt.fields().entrySet()) parts.add(AikenNames.field(f.getKey()) + ": " + lit(v.fields().get(i++), f.getValue()));
            return (rt == p.state() ? "State" : rt.name()) + " { " + String.join(", ", parts) + " }";
        }
    }
}
