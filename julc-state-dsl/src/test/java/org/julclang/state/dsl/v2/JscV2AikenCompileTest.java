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
     * {@code aiken check <flags>} in {@code dir}: its JSON report (empty under {@code --skip-tests}); also the report of a
     * run whose tests fail (the caller reads each test's status). A compile error or warning fails with the compiler's
     * diagnostics ({@link AikenCompiler#check}, which reruns it under a terminal).
     */
    static Map<String, Object> check(Path dir, String... flags) {
        var args = new ArrayList<>(List.of("check"));
        args.addAll(List.of(flags));
        var r = aiken.run(dir, args);
        if (r.exitCode() == 0 && r.stdout().isBlank()) return Map.of();   // --skip-tests prints no report
        if (r.stdout().strip().startsWith("{")) {
            @SuppressWarnings("unchecked")
            var report = (Map<String, Object>) AbiCheck.Json.parse(r.stdout());
            if (report.get("modules") != null) return report;
        }
        try {
            aiken.check(dir);
        } catch (AikenException e) {
            fail("aiken " + String.join(" ", args) + " failed (exit " + r.exitCode() + "):\n" + e.getMessage());
        }
        fail("aiken " + String.join(" ", args) + " failed (exit " + r.exitCode() + ") in " + dir + ": " + r.stderr());
        return Map.of();
    }

    static List<JscV2.AikenLowered> contracts() throws Exception {
        var out = new ArrayList<JscV2.AikenLowered>();
        for (String n : JscV2AikenEmitterTest.M1) out.add(JscV2AikenEmitterTest.aiken(n));
        try (Stream<Path> s = Files.list(STRESS)) {
            for (Path f : s.filter(f -> f.toString().endsWith(".jsc.txt")).sorted().toList()) {
                out.add(JscV2.lowerAiken(Files.readString(f), jscName(f)));
            }
        }
        return out;
    }

    @Test
    void theGeneratedModulesCompileWithoutWarnings(@TempDir Path dir) throws Exception {
        project(dir, contracts(), Map.of());
        check(dir, "-D", "--skip-tests");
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

    @Test
    void everyTransitionAgreesWithTheInterpreter(@TempDir Path dir) throws Exception {
        var lowered = new ArrayList<JscV2.AikenLowered>();
        var tests = new LinkedHashMap<String, String>();
        var cases = new LinkedHashMap<String, String>();   // "module.test" -> what it checks, for the failure message
        int n = 0, refusals = 0;
        for (var src : sources().entrySet()) {
            var a = JscV2.lowerAiken(src.getValue(), src.getKey());
            lowered.add(a);
            Ir.Program p = JscV2.check(src.getValue(), src.getKey(), null);
            var interp = new Interpreter(p, Interpreter.JDK_HASHES);
            var emitted = AikenEmitter.emit(p);
            var gen = new Gen(p, new Random(src.getKey().hashCode()));
            var body = new StringBuilder();
            String mod = "difftest/" + a.modulePath().substring(a.modulePath().lastIndexOf('/') + 1);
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
                for (int k = 0; k < CASES; k++) {
                    Interpreter.Rec state = m.kind().creates() ? null : (Interpreter.Rec) gen.value(Ty.STATE, 2);
                    var args = new ArrayList<Object>();
                    for (Ir.Local l : m.params()) args.add(gen.value(l.type, 2));
                    Interpreter.Tx tx = m.kind() == Ir.Kind.VIEW ? null : gen.tx();
                    String expected;
                    boolean refused = false;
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
                        refused = true;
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
                    if (refused) {
                        refusals++;
                        body.append("test ").append(title).append("() fail {\n  let r = ").append(invocation).append("\n  r == r\n}\n\n");
                    } else {
                        body.append("test ").append(title).append("() {\n  ").append(invocation).append(" == ").append(expected).append("\n}\n\n");
                    }
                    cases.put(mod + "." + title, src.getKey() + " " + m.name() + ": " + invocation + (refused ? " refused: " + expected : " == " + expected));
                }
            }
            tests.put("lib/" + mod + ".ak", body.toString());
        }
        if (System.getProperty("jsc.aikenKeep") != null) dir = Files.createDirectories(Path.of(System.getProperty("jsc.aikenKeep")));
        project(dir, lowered, tests);
        var json = check(dir);
        @SuppressWarnings("unchecked")
        var modules = (List<Map<String, Object>>) json.get("modules");
        var failures = new ArrayList<String>();
        int ran = 0;
        for (var m : modules) {
            String name = (String) m.get("name");
            if (!name.startsWith("difftest/")) continue;
            @SuppressWarnings("unchecked")
            var ts = (List<Map<String, Object>>) m.get("tests");
            for (var t : ts) {
                ran++;
                if (!"pass".equals(t.get("status"))) failures.add(cases.get(name + "." + t.get("title")));
            }
        }
        assertEquals(n, ran, "every generated test ran");
        assertTrue(failures.isEmpty(), failures.size() + " of " + n + " calls disagree:\n" + String.join("\n", failures.subList(0, Math.min(20, failures.size()))));
        assertTrue(refusals > 50 && n - refusals > 300, "calls " + n + ", refused " + refusals);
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

        BigInteger integer() {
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
