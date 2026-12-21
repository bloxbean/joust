package org.julclang.state.processor;

import org.julclang.core.PlutusData;
import org.julclang.core.Program;
import org.julclang.state.processor.gen.AikenBindingReader;
import org.julclang.state.processor.gen.AikenValidatorGenerator;
import org.julclang.state.processor.ir.ContractIR;
import org.julclang.testkit.ValidatorTest;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * ADR-0026 D10, "no surviving mutant", for the Aiken leg: every generated conjunct of a fixture's validator is dropped in
 * turn ({@link AikenValidatorGenerator#mutant}, the conjunct replaced by {@code True}), the mutant is built with the pinned
 * Aiken, and the vectors the evaluation tests ran on the validator are run on it. A mutant is killed when some vector
 * the validator refuses is accepted by it (or the reverse). A survivor must be named, with its reason, as equivalent.
 * A scope selects the arms a test covers (the arms new in a milestone); the generator-level I3 tests cover the rest.
 */
final class AikenMutants {

    private AikenMutants() {
    }

    /** A vector: the params (null for none) and the script context. */
    record Vector(PlutusData params, PlutusData ctx) {}

    /**
     * The vectors by validator (review r5 C48): every build of a fixture's validator (traced, default, rebuilt by another
     * suite) shares one set, keyed by its validator class; identical vectors (the same params and context) count once.
     * Any context is a sound vector for a mutation run (a kill is a verdict that differs from the validator's own on it).
     */
    private static final Map<String, java.util.LinkedHashSet<Vector>> VECTORS = new java.util.HashMap<>();

    /** The validator class each loaded Aiken program was built for. */
    private static final Map<Program, String> NAMES = Collections.synchronizedMap(new IdentityHashMap<>());

    /** Names {@code aiken} as a build of {@code validator} (a validator class, e.g. t.aiken.PoolValidator). */
    static void named(Program aiken, String validator) {
        NAMES.put(aiken, validator);
    }

    private static String key(Program aiken) {
        String n = NAMES.get(aiken);
        return n != null ? n : "program@" + System.identityHashCode(aiken);
    }

    /**
     * #244 r10: the test classes that recorded vectors of each validator (the outermost test class on the recording
     * thread's stack). A validator's recorders must run in the test JVM of its mutation runs: CI shards the processor
     * suite (.github/ci/processor-aiken-shards.txt), and the closing step fails on a mutation-tested validator with
     * vectors and no mutation run in its JVM.
     */
    private static final Map<String, TreeSet<String>> RECORDERS = new java.util.HashMap<>();

    /**
     * The validators the M3 fixtures mutation-test (their fixtures' {@code @AfterAll}): wherever vectors of one are
     * recorded, its mutation runs must run in the same JVM (#244 r10, the processor shards).
     */
    static final Set<String> MUTATED = Set.of("Bank", "Desk", "Drifter", "Elder", "Guild", "Heir", "Keys", "Pool", "Registry",
            "Rewarder", "Settler", "Staked").stream().map(n -> "t.aiken." + n + "Validator").collect(java.util.stream.Collectors.toSet());

    static String recorder() {
        String pkg = AikenMutants.class.getPackageName();
        return StackWalker.getInstance(StackWalker.Option.RETAIN_CLASS_REFERENCE).walk(s -> s
                .map(StackWalker.StackFrame::getDeclaringClass)
                .filter(c -> c.getPackageName().equals(pkg) && c.getSimpleName().endsWith("Test"))
                .map(Class::getSimpleName)
                .reduce((inner, outer) -> outer))
                .orElse("(a thread without a test class on its stack)");
    }

    private static void add(Program aiken, Vector v) {
        String key = key(aiken);
        String by = recorder();
        synchronized (VECTORS) {
            RECORDERS.computeIfAbsent(key, k -> new TreeSet<>()).add(by);
            boolean fresh = VECTORS.computeIfAbsent(key, k -> new java.util.LinkedHashSet<>()).add(v);
            // #244 r6 C70: once the closing step has run, a new vector of a mutation-tested validator could never be
            // consumed: the test recording it fails.
            if (fresh && CLOSED.contains(key) && OWNERS.containsKey(key)) {
                throw new AssertionError(key + ": a vector recorded after the closing step (AikenMutationClosingTest) ran: "
                        + "no mutation run will consume it (D10 rule 8)");
            }
        }
    }

    /** The vectors each validator's mutation runs consumed (#244 r6 C70), by validator class. */
    private static final Map<String, java.util.Set<Vector>> CONSUMED = new java.util.HashMap<>();

    /** The mutation runs of each validator: a replay re-runs them on every vector recorded by then. */
    private static final Map<String, java.util.LinkedHashMap<String, Replay>> OWNERS = new java.util.HashMap<>();

    /** Every mutation point of each validator, and those some mutation assertion took in scope (#244 r7). */
    private static final Map<String, TreeSet<String>> POINTS = new java.util.HashMap<>();
    private static final Map<String, TreeSet<String>> SCOPED = new java.util.HashMap<>();

    /**
     * #244 r8 (C101's class): the vectors each point's own mutant ran on, by validator and point. A group or a mask
     * confirmation takes points in scope without running each one alone over the recorded vectors, so it cannot see a
     * broken verdict (the validator accepts, the dropped conjunct refuses) on another vector: the closing step requires
     * every point's own mutant to have run on every vector recorded.
     */
    private static final Map<String, Map<String, java.util.Set<Vector>>> ALONE = new java.util.HashMap<>();

    /**
     * #244 r7: the points of {@code contract}'s validator that no mutation assertion has taken in scope yet (a snapshot):
     * a fixture's last assertion over "the rest", so every point is in some scope (the closing step checks it).
     */
    static java.util.function.Predicate<String> rest(String contract) {
        TreeSet<String> done;
        synchronized (VECTORS) {
            // The first snapshot is kept: a replay (the closing step) re-runs the fixture with every point scoped by then,
            // and its "rest" must be the same points.
            String v = "t.aiken." + contract + "Validator";
            done = REST.computeIfAbsent(v, k -> new TreeSet<>(SCOPED.getOrDefault(k, new TreeSet<>())));
        }
        return p -> !done.contains(p);
    }

    private static final Map<String, TreeSet<String>> REST = new java.util.HashMap<>();

    /**
     * #244 r7: the reason of a {@code settle: paid} equivalent, checked: every call of the settlement in the validator
     * {@code validators/<name>.ak} passes the literal {@code []} as its payouts (its ninth argument), so
     * {@code paid = payouts == [] || ...} is True in every arm, as JuLC's {@code payoutsPaid(.., [])} is (the class ADR
     * r6a allows for Keys' Touch/Rename). The kind is killed alone elsewhere (Staked, Desk).
     */
    static void assertSettlePaysNothing(AikenBackendEndToEndTest.Built b, String name) throws Exception {
        built(b, name);
        String src = Files.readString(b.project().resolve("validators/" + name + ".ak"));
        int calls = 0;
        for (int at = src.indexOf("j__settle("); at >= 0; at = src.indexOf("j__settle(", at + 1)) {
            if (src.startsWith("fn ", at - 3)) continue;
            var args = new ArrayList<String>();
            int depth = 0, start = at + "j__settle(".length();
            for (int i = start; ; i++) {
                char ch = src.charAt(i);
                if (ch == '(' || ch == '[' || ch == '{') depth++;
                else if ((ch == ')' || ch == ']' || ch == '}') && depth > 0) depth--;
                else if ((ch == ',' || ch == ')') && depth == 0) {
                    args.add(src.substring(start, i).strip());
                    start = i + 1;
                    if (ch == ')') break;
                }
            }
            assertEquals("[]", args.get(8), name + ": a settlement call that passes payouts: " + args);
            calls++;
        }
        assertTrue(calls > 0, name + ": no settlement call");
    }

    static void scoped(String validator, String point) {
        synchronized (VECTORS) {
            SCOPED.computeIfAbsent(validator, k -> new TreeSet<>()).add(point);
        }
    }

    /**
     * #244 r9: the build a mutation assertion runs on. A fixture's {@code @AfterAll} still runs when its {@code @BeforeAll}
     * built nothing. Without the pinned compiler and with {@code joust.aiken.required} false, the assertion skips, as the
     * evaluation tests do ({@link AikenTestSupport#aiken()} aborts). With the compiler required and missing, that call
     * fails. With the compiler there, a missing build is a failure that names the fixture, never a NullPointerException.
     */
    static AikenBackendEndToEndTest.Built built(AikenBackendEndToEndTest.Built b, String contract) {
        if (b != null) return b;
        AikenTestSupport.aiken();
        throw new AssertionError(contract + ": the fixture's @BeforeAll built no validator (its failure is reported with the class);"
                + " the mutation assertions cannot run");
    }

    /**
     * #244 r10: the timeout of each fixture's mutation runs ({@code noSurvivingMutant}, an {@code @AfterAll}), in minutes,
     * in place of the module's 10-minute default (build.gradle). Measured at ef5baceb on CI's ubuntu-24.04 runner (4
     * cores), the whole suite in one JVM: Batch 7.9, Desk 6.4, Owned 5.3, Purposes 4.5, PurposeGovernors 3.3 minutes, and
     * Guild, Keyed, Keys and Migration past the 10 minutes. On 16 cores the same classes take 0.6 to 2.3 minutes, and CI
     * took 5 to 11 times as long, so the slowest (Keyed, 2.3 minutes here) needs about 25 minutes there: 45 leaves room
     * for a loaded runner. A timeout fails the class; it never skips.
     */
    static final long MUTATION_RUN_MINUTES = 45;

    /** The validators whose closing step has run. */
    private static final java.util.Set<String> CLOSED = new java.util.HashSet<>();

    /** A mutation run to re-run: its fixture's {@code @AfterAll} method (named, for the report). */
    interface Replay {
        void run() throws Exception;
    }

    /**
     * #244 r8 C102: set when the closing step begins (process-wide). From then on, a validator's first mutation run fails:
     * a validator with no owner when closing begins is never closed, so its vectors would escape reconciliation. Replays of
     * validators already owned still register.
     */
    private static boolean CLOSING;

    /** The closing step begins (AikenMutationClosingTest): no validator takes its first mutation run after this. */
    static void closingBegins() {
        synchronized (VECTORS) {
            CLOSING = true;
        }
    }

    /** Test support: sets whether the closing step has begun; returns the previous state (the probe regressions restore it). */
    static boolean closing(boolean begun) {
        synchronized (VECTORS) {
            boolean was = CLOSING;
            CLOSING = begun;
            return was;
        }
    }

    /** Notes that a mutation run of {@code validator} consumed {@code vectors}; {@code replay} re-runs it. */
    static void consumed(String validator, java.util.Collection<Vector> vectors, String run, Replay replay) {
        synchronized (VECTORS) {
            if (CLOSING && !OWNERS.containsKey(validator)) {
                throw new AssertionError(validator + ": its first mutation run (" + run + ") came after the closing step began "
                        + "(AikenMutationClosingTest must run last, AikenClosingLast): its vectors would escape reconciliation (D10 rule 8)");
            }
            CONSUMED.computeIfAbsent(validator, k -> new java.util.HashSet<>()).addAll(vectors);
            OWNERS.computeIfAbsent(validator, k -> new java.util.LinkedHashMap<>()).putIfAbsent(run, replay);
        }
    }

    /**
     * The mutation run calling: the innermost frame on the stack that is a fixture's {@code @AfterAll} method (every
     * mutation run is one, D10). Its replay invokes that method again.
     */
    private static java.util.Map.Entry<String, Replay> caller() {
        return StackWalker.getInstance(StackWalker.Option.RETAIN_CLASS_REFERENCE).walk(s -> s
                .filter(f -> {
                    try {
                        var m = f.getDeclaringClass().getDeclaredMethod(f.getMethodName());
                        return java.lang.reflect.Modifier.isStatic(m.getModifiers())
                                && m.isAnnotationPresent(org.junit.jupiter.api.AfterAll.class);
                    } catch (NoSuchMethodException e) {
                        return false;
                    }
                })
                .findFirst()
                .map(f -> {
                    Class<?> c = f.getDeclaringClass();
                    String name = f.getMethodName();
                    Replay r = () -> {
                        var m = c.getDeclaredMethod(name);
                        m.setAccessible(true);
                        try {
                            m.invoke(null);
                        } catch (java.lang.reflect.InvocationTargetException e) {
                            if (e.getCause() instanceof Exception x) throw x;
                            if (e.getCause() instanceof Error x) throw x;
                            throw e;
                        }
                    };
                    return java.util.Map.entry(c.getSimpleName() + "." + name, r);
                })
                .orElseThrow(() -> new AssertionError("a mutation run outside a fixture's @AfterAll method")));
    }

    /**
     * #244 r6 C70, D10 rule 8: the closing step for {@code validator}, after every suite has run. Each vector recorded on any
     * build of it (params included; the raw-context gate's edits among them) must be among those its mutation runs
     * consumed. Suites that run after the fixture (another build of the validator, e.g. AikenSpendBoundaryM3Test's Pool)
     * add vectors: with {@code replay}, the mutation runs are run again on every vector recorded, and the sets must then
     * be equal; without it, any vector missing fails. Returns a line for the report. A validator closed takes no new vector.
     */
    static String close(String validator, boolean replay) throws Exception {
        java.util.List<Replay> runs;
        java.util.Set<Vector> missing;
        String names;
        synchronized (VECTORS) {
            var owners = OWNERS.get(validator);
            assertTrue(owners != null, validator + ": no mutation run");
            runs = List.copyOf(owners.values());
            names = String.join(", ", owners.keySet());
            missing = missing(validator);
        }
        int late = missing.size();
        if (late > 0) {
            assertTrue(replay, validator + ": " + late + " vectors recorded after its mutation runs (" + names + ") and not consumed (D10 rule 8)");
            for (Replay r : runs) r.run();
            synchronized (VECTORS) {
                missing = missing(validator);
            }
            assertEquals(0, missing.size(), validator + ": " + missing.size() + " vectors still not consumed after replaying " + names);
        }
        int total;
        synchronized (VECTORS) {
            // #244 r7 (#245 C81's class): no point of the validator escapes every mutation assertion's scope.
            var unscoped = new TreeSet<>(POINTS.getOrDefault(validator, new TreeSet<>()));
            unscoped.removeAll(SCOPED.getOrDefault(validator, new TreeSet<>()));
            assertEquals(java.util.Set.of(), unscoped, validator + ": mutation points no assertion took in scope");
            // #244 r8 (C101's class): and each point's own mutant ran on every vector recorded (broken verdicts included).
            var all = VECTORS.getOrDefault(validator, new java.util.LinkedHashSet<>());
            var alone = ALONE.getOrDefault(validator, Map.of());
            var short1 = new TreeSet<String>();
            for (String p : POINTS.getOrDefault(validator, new TreeSet<>())) {
                if (!alone.getOrDefault(p, java.util.Set.of()).containsAll(all)) short1.add(p);
            }
            assertEquals(java.util.Set.of(), short1, validator + ": mutation points whose own mutant did not run on every recorded vector");
            CLOSED.add(validator);
            total = VECTORS.get(validator).size();
            assertTrue(CONSUMED.get(validator).containsAll(VECTORS.get(validator)), validator + ": a vector recorded and not consumed");
        }
        return validator + ": " + total + " vectors recorded, all consumed" + (late == 0 ? "" : " (" + late + " recorded after "
                + names + ", replayed)") + "; " + POINTS.getOrDefault(validator, new TreeSet<>()).size()
                + " mutation points, all in scope, each run alone on every vector";
    }

    private static java.util.Set<Vector> missing(String validator) {
        var m = new java.util.LinkedHashSet<>(VECTORS.getOrDefault(validator, new java.util.LinkedHashSet<>()));
        m.removeAll(CONSUMED.getOrDefault(validator, java.util.Set.of()));
        return m;
    }

    /** The validators with a mutation run, and those with vectors but none (keys, sorted). */
    static List<String> owned() {
        synchronized (VECTORS) {
            return new TreeSet<>(OWNERS.keySet()).stream().toList();
        }
    }

    /** The mutation points of {@code validator} recorded by its mutation runs (sorted). */
    static List<String> points(String validator) {
        synchronized (VECTORS) {
            return List.copyOf(POINTS.getOrDefault(validator, new TreeSet<>()));
        }
    }

    /** Of {@code unowned} (validators with vectors and no mutation run in this JVM), the mutation-tested ones (#244 r10). */
    static List<String> strays(java.util.Collection<String> unowned) {
        return unowned.stream().filter(MUTATED::contains).sorted().toList();
    }

    /** The test classes that recorded vectors of {@code validator} (sorted). */
    static List<String> recorders(String validator) {
        synchronized (VECTORS) {
            return List.copyOf(RECORDERS.getOrDefault(validator, new TreeSet<>()));
        }
    }

    static List<String> unowned() {
        synchronized (VECTORS) {
            var s = new TreeSet<>(VECTORS.keySet());
            s.removeAll(OWNERS.keySet());
            return List.copyOf(s);
        }
    }

    /** Test support: forgets {@code validator} (the closing step's own regression uses a probe validator). */
    static void forget(String validator) {
        synchronized (VECTORS) {
            VECTORS.remove(validator);
            RAW_BY.remove(validator);
            CONSUMED.remove(validator);
            OWNERS.remove(validator);
            POINTS.remove(validator);
            SCOPED.remove(validator);
            ALONE.remove(validator);
            REST.remove(validator);
            CLOSED.remove(validator);
            RECORDERS.remove(validator);
        }
    }

    /** Notes a vector evaluated on the Aiken program {@code aiken}. */
    static void record(Program aiken, PlutusData params, PlutusData ctx) {
        add(aiken, new Vector(params, ctx));
    }

    /** The vectors the raw-context gate recorded (D10 rule 8), with their edit's name: a mutation run must consume them. */
    private static final Map<Vector, String> RAW = Collections.synchronizedMap(new java.util.HashMap<>());

    /** The raw vectors recorded per validator, deduplicated. */
    private static final Map<String, java.util.LinkedHashSet<Vector>> RAW_BY = new java.util.HashMap<>();

    /** Notes an edited context of the raw-context gate (the edit {@code name}) as a vector of {@code aiken} (#244 r4 C43). */
    static void recordRaw(Program aiken, PlutusData params, PlutusData ctx, String name) {
        var v = new Vector(params, ctx);
        RAW.putIfAbsent(v, name);
        add(aiken, v);
        synchronized (VECTORS) {
            RAW_BY.computeIfAbsent(key(aiken), k -> new java.util.LinkedHashSet<>()).add(v);
        }
    }

    /** Every vector recorded on any build of {@code aiken}'s validator, each once. */
    static List<Vector> vectors(Program aiken) {
        synchronized (VECTORS) {
            return List.copyOf(VECTORS.getOrDefault(key(aiken), new java.util.LinkedHashSet<>()));
        }
    }

    /**
     * Builds every mutant of {@code contract}'s validator (built as {@code b}, {@code traces} as it was) and runs
     * {@code vectors}: returns the survivors' mutation points ("arm: expression").
     */
    static List<String> survivors(AikenBackendEndToEndTest.Built b, String contract, boolean traces, List<Vector> vectors,
                                  java.util.function.Predicate<String> scope, String... others) throws Exception {
        built(b, contract);
        assertTrue(!vectors.isEmpty(), contract + ": no vectors were recorded");
        var sources = new ArrayList<javax.tools.JavaFileObject>(List.of(AikenTestSupport.source("t/aiken/" + contract + ".java", b.java())));
        for (String o : others) {
            String c = Character.toUpperCase(o.charAt(0)) + o.substring(1);
            sources.add(AikenTestSupport.source("t/aiken/" + c + ".java",
                    AikenTestSupport.marked(AikenTestSupport.resource("aiken/" + o + "/" + c + ".java.txt"), null)));
        }
        ContractIR ir = AikenTestSupport.irs(sources).get(contract);
        var binding = AikenBindingReader.parse(Files.readAllBytes(b.emitted().resolve(AikenBindingReader.path("t.aiken." + contract))));
        var base = AikenValidatorGenerator.mutant(ir, binding, traces, -1);
        Path project = b.project();
        assertEquals(base.output().source(), Files.readString(project.resolve(base.output().path())), "the built validator is the base");
        Path copy = AikenTestSupport.tempDir("joust-aiken-mutants-");
        AikenEvaluationOrderTest.copyTree(project, copy);
        Program original = build(copy);
        var verdicts = new ArrayList<Boolean>();
        for (Vector v : vectors) verdicts.add(eval(original, v));
        // D10 rule 8 (#244 r4 C43, r5 C48): every edited context the raw-context gate recorded on any build of this
        // validator (deduplicated) is among the vectors every mutant runs.
        var consumed = new java.util.HashSet<>(vectors);
        java.util.Set<Vector> recorded;
        synchronized (VECTORS) {
            recorded = new java.util.LinkedHashSet<>(RAW_BY.getOrDefault("t.aiken." + contract + "Validator", new java.util.LinkedHashSet<>()));
        }
        long raw = vectors.stream().filter(RAW::containsKey).count();
        long missing = recorded.stream().filter(v -> !consumed.contains(v)).count();
        assertTrue(!recorded.isEmpty(), contract + ": the raw-context gate recorded no edited context for this validator");
        assertEquals(0, missing, contract + ": raw-context edits recorded but not run (" + recorded.size() + " recorded)");
        var run = caller();
        consumed("t.aiken." + contract + "Validator", vectors, run.getKey(), run.getValue());
        System.out.println("D10 " + contract + ": " + vectors.size() + " vectors (deduplicated), " + raw + " of them the raw-context gate's edits; "
                + recorded.size() + " recorded on its builds, all consumed");
        var survivors = new ArrayList<String>();
        var broken = new ArrayList<String>();
        String validator = "t.aiken." + contract + "Validator";
        assertInventory(contract, base, ir, binding, traces);
        synchronized (VECTORS) {
            POINTS.computeIfAbsent(validator, k -> new TreeSet<>()).addAll(base.points());
        }
        int built = 0;
        for (int i = 0; i < base.points().size(); i++) {
            // A scope selects by the point or by its stable semantic id (review r3 C20).
            if (!scope.test(base.points().get(i)) && !scope.test(base.ids().get(i))) continue;
            built++;
            scoped(validator, base.points().get(i));
            scoped(validator, base.ids().get(i));
            var m = AikenValidatorGenerator.mutant(ir, binding, traces, i);
            Files.writeString(copy.resolve(m.output().path()), m.output().source());
            Program p = build(copy);
            // #244 r7 (#245 C90's class): every vector runs on every mutant, and a kill is decided after all of them. A kill
            // is a vector the validator refuses and the mutant accepts. Dropping a conjunct (True in its place) can only
            // accept more, so a vector the validator accepts and the mutant refuses is a broken run, which fails (D10), for
            // kind guards too (#244 r8 C100: each guards one body with an else False).
            boolean[] accepts = new boolean[vectors.size()];
            java.util.stream.IntStream.range(0, vectors.size()).parallel().forEach(k -> accepts[k] = eval(p, vectors.get(k)));
            synchronized (VECTORS) {
                ALONE.computeIfAbsent(validator, k -> new java.util.HashMap<>())
                        .computeIfAbsent(base.points().get(i), k -> new java.util.HashSet<>()).addAll(vectors);
            }
            if (!killed(base.points().get(i), verdicts, accepts, broken)) {
                survivors.add(base.points().get(i));
                System.out.println("D10 " + contract + " survivor " + base.points().get(i) + " = " + base.ids().get(i));
            }
        }
        assertTrue(built > 0, contract + ": no mutation point in scope");
        assertEquals(List.of(), broken, contract + ": broken mutant runs (a dropped conjunct cannot refuse what the validator accepts)");
        return survivors;
    }

    /**
     * The kill decision of one mutant over every vector (#244 r7): killed when some vector is refused by the validator and
     * accepted by the mutant; a vector the validator accepts and the mutant refuses is a broken run (added to
     * {@code broken}), for every point. #244 r8 C100: kind guards ("kind:…") have no exception. Each generated kind guard
     * ({@code if <kind> { body } else { False }}, in a clause the redeemer's constructor already selected) protects one
     * body with a refusing fallback: no guard dispatches between two clauses that could both accept, so its True only
     * lets more tokens into the same body and can never refuse what the validator accepts.
     */
    static boolean killed(String point, List<Boolean> validator, boolean[] mutant, List<String> broken) {
        assertEquals(validator.size(), mutant.length, point + ": a verdict per vector");
        boolean killed = false;
        for (int k = 0; k < mutant.length; k++) {
            if (!validator.get(k) && mutant[k]) killed = true;
            else if (validator.get(k) && !mutant[k]) broken.add(point + " (vector #" + k + ": the validator accepts, the mutant refuses)");
        }
        return killed;
    }

    /**
     * #244 r7 (#245 C80/C81's class): the mutation inventory reconciled with the validator's text, independently of the
     * generator's point list. Each point's mutant is generated and diffed against the validator, line by line; every
     * check site of the text must lie in some mutant's changed region: each {@code debug.check(} (a traced check), and
     * each conjunct of an {@code and { ... }} block (each item line one indent deeper than the block). A check emitted
     * without a mutation point (in a generated helper, a multiline conjunct the points miss) fails. Each mutant must
     * change the text (no silent no-op point).
     */
    static void assertInventory(String contract, AikenValidatorGenerator.Mutant base, ContractIR ir, AikenBindingReader.Binding binding,
                                boolean traces) {
        String[] bl = base.output().source().split("\n", -1);
        boolean[] hit = new boolean[bl.length];
        for (int j = 0; j < base.points().size(); j++) {
            String[] ml = AikenValidatorGenerator.mutant(ir, binding, traces, j).output().source().split("\n", -1);
            int a = 0;
            while (a < bl.length && a < ml.length && bl[a].equals(ml[a])) a++;
            assertTrue(a < bl.length || a < ml.length, contract + ": the mutant of " + base.points().get(j) + " changes nothing");
            int e = 0;
            while (e < bl.length - a && e < ml.length - a && bl[bl.length - 1 - e].equals(ml[ml.length - 1 - e])) e++;
            // #244 r8 V117: only the lines the mutant changes (a line diff of the region between the common prefix and
            // suffix): a mutant changing two lines far apart marks those two, not the checks between them.
            for (int x : changedLines(bl, ml, a, e)) hit[x] = true;
        }
        var unmutated = new ArrayList<String>();
        var andIndents = new java.util.ArrayDeque<Integer>();
        int sites = 0;
        for (int x = 0; x < bl.length; x++) {
            String line = bl[x];
            int indent = line.length() - line.stripLeading().length();
            String t = line.strip();
            while (!andIndents.isEmpty() && !t.isEmpty() && indent <= andIndents.peek()) {
                andIndents.pop();
            }
            boolean item = !andIndents.isEmpty() && indent == andIndents.peek() + 2 && !t.isEmpty() && !t.equals("}");
            if (item || t.contains("debug.check(")) {
                sites++;
                if (!hit[x]) unmutated.add("line " + (x + 1) + ": " + t);
            }
            if (t.endsWith("and {")) andIndents.push(indent);
        }
        System.out.println("D10 inventory " + contract + (traces ? " (traced)" : "") + ": " + base.points().size() + " points, " + sites
                + " check sites in the text, " + unmutated.size() + " without a mutant");
        assertEquals(List.of(), unmutated, contract + ": check sites with no mutation point");
    }

    /**
     * The lines of {@code base} that {@code mutant} changes, within the region after their common prefix ({@code a} lines)
     * and before their common suffix ({@code e} lines): the base lines outside a longest common subsequence of the region.
     */
    static List<Integer> changedLines(String[] base, String[] mutant, int a, int e) {
        int n = base.length - e - a, m = mutant.length - e - a;
        int[][] lcs = new int[n + 1][m + 1];
        for (int i = n - 1; i >= 0; i--) {
            for (int j = m - 1; j >= 0; j--) {
                lcs[i][j] = base[a + i].equals(mutant[a + j]) ? lcs[i + 1][j + 1] + 1 : Math.max(lcs[i + 1][j], lcs[i][j + 1]);
            }
        }
        var out = new ArrayList<Integer>();
        int i = 0, j = 0;
        while (i < n) {
            if (j < m && base[a + i].equals(mutant[a + j]) && lcs[i][j] == lcs[i + 1][j + 1] + 1) {
                i++;
                j++;
            } else if (j >= m || lcs[i + 1][j] >= lcs[i][j + 1]) {
                out.add(a + i);
                i++;
            } else {
                j++;
            }
        }
        return out;
    }

    /**
     * A member of a D10 group that is code, not a mutation point: a source edit of the validator ({@code path} null, applied
     * after the points are dropped) or of a module of the project ({@code path} project-relative, e.g. the contract's
     * {@code lib/t/aiken/<c>/transitions.ak}: the contract code that masks a check).
     */
    record Edit(String path, java.util.function.UnaryOperator<String> f) {}

    static void assertGroupKilled(AikenBackendEndToEndTest.Built b, String contract, boolean traces, List<Vector> vectors,
                                  Set<String> group, String... others) throws Exception {
        assertGroup(b, contract, traces, vectors, group, List.of(), others);
    }

    /** {@link #assertGroup} with the validator statement {@code statement} (a source edit; null for none) as a member. */
    static void assertGroupKilled(AikenBackendEndToEndTest.Built b, String contract, boolean traces, List<Vector> vectors,
                                  Set<String> group, java.util.function.UnaryOperator<String> statement, String... others) throws Exception {
        assertGroup(b, contract, traces, vectors, group, statement == null ? List.of() : List.of(new Edit(null, statement)), others);
    }

    /**
     * A contract-masked check (Guild's invariants and the like): {@link #assertGroup} with the contract code that masks
     * it, mutated by {@code library} in the module at {@code libPath}, as a member. Its member-by-member confirmation is
     * the pair: (a) the contract code mutated, the check intact, refuses; (b) both, accepts; and the check dropped with
     * the contract code as it is refuses too.
     */
    static void assertMaskBroken(AikenBackendEndToEndTest.Built b, String contract, boolean traces, Set<String> group, String libPath,
                                 java.util.function.UnaryOperator<String> library, List<Vector> vectors, String... others) throws Exception {
        assertGroup(b, contract, traces, vectors, group, List.of(new Edit(libPath, library)), others);
    }

    /**
     * ADR-0026 D10 (r6) group rule, for one contract: the members are the mutation points {@code points} (each dropped,
     * replaced by True) and the code {@code edits}. The group mutant (every member applied) is killed by a verdict: some
     * vector the validator refuses and it accepts. And it is confirmed member by member: for each member m, some vector
     * on which the mutant applying every member except m still refuses, while the group mutant accepts (so no member is
     * idle in the group). Each member's vector is printed.
     */
    static void assertGroup(AikenBackendEndToEndTest.Built b, String contract, boolean traces, List<Vector> vectors,
                            Set<String> points, List<Edit> edits, String... others) throws Exception {
        built(b, contract);
        var sources = new ArrayList<javax.tools.JavaFileObject>(List.of(AikenTestSupport.source("t/aiken/" + contract + ".java", b.java())));
        for (String o : others) {
            String c = Character.toUpperCase(o.charAt(0)) + o.substring(1);
            sources.add(AikenTestSupport.source("t/aiken/" + c + ".java",
                    AikenTestSupport.marked(AikenTestSupport.resource("aiken/" + o + "/" + c + ".java.txt"), null)));
        }
        ContractIR ir = AikenTestSupport.irs(sources).get(contract);
        var binding = AikenBindingReader.parse(Files.readAllBytes(b.emitted().resolve(AikenBindingReader.path("t.aiken." + contract))));
        var base = AikenValidatorGenerator.mutant(ir, binding, traces, -1);
        var members = new ArrayList<String>();
        var index = new java.util.HashMap<String, Integer>();
        for (String g : new TreeSet<>(points)) {
            int i = base.points().indexOf(g);
            assertTrue(i >= 0 && base.points().lastIndexOf(g) == i, contract + ": no single mutation point " + g + " in " + base.points());
            index.put(g, i);
            members.add(g);
        }
        for (int e = 0; e < edits.size(); e++) {
            Edit ed = edits.get(e);
            String text = ed.path() == null ? base.output().source() : Files.readString(b.project().resolve(ed.path()));
            assertTrue(!ed.f().apply(text).equals(text), contract + ": edit " + e + " (" + ed.path() + ") changes nothing");
            members.add("edit " + e + (ed.path() == null ? " (validator)" : " (" + ed.path() + ")"));
        }
        assertTrue(!members.isEmpty(), contract + ": an empty group");
        Path copy = AikenTestSupport.tempDir("joust-aiken-group-");
        AikenEvaluationOrderTest.copyTree(b.project(), copy);
        String label = contract + " group " + members;
        Program original = variant(b, copy, ir, binding, traces, index, edits, members, Set.of());
        Program full = variant(b, copy, ir, binding, traces, index, edits, members, new java.util.HashSet<>(members));
        var candidates = new ArrayList<Integer>();
        for (int k = 0; k < vectors.size(); k++) if (!eval(original, vectors.get(k)) && eval(full, vectors.get(k))) candidates.add(k);
        if (candidates.isEmpty()) {
            for (int k = 0; k < Math.min(3, vectors.size()); k++) {
                System.out.println("D10 " + label + " vector #" + k + ": validator " + run(original, vectors.get(k)).isSuccess()
                        + run(original, vectors.get(k)).traces() + " / group " + run(full, vectors.get(k)).isSuccess() + run(full, vectors.get(k)).traces());
            }
        }
        assertTrue(!candidates.isEmpty(), label + ": the group mutant survives (no vector the validator refuses and it accepts)");
        var lines = new ArrayList<String>();
        for (String m : members) {
            var applied = new java.util.HashSet<>(members);
            applied.remove(m);
            Program others1 = variant(b, copy, ir, binding, traces, index, edits, members, applied);
            Integer hit = null;
            for (int k : candidates) if (!eval(others1, vectors.get(k))) { hit = k; break; }
            assertTrue(hit != null, label + ": member " + m + " is idle (every vector the group accepts is accepted without it too)");
            lines.add(m + ": vector #" + hit);
        }
        System.out.println("D10 " + label + " confirmed member by member:\n  " + String.join("\n  ", lines));
        for (String g : points) {
            scoped("t.aiken." + contract + "Validator", g);
            scoped("t.aiken." + contract + "Validator", base.ids().get(index.get(g)));
        }
    }

    /** Builds the variant of the validator with the members in {@code applied} applied (points dropped, edits made). */
    private static Program variant(AikenBackendEndToEndTest.Built b, Path copy, ContractIR ir, AikenBindingReader.Binding binding, boolean traces,
                                   java.util.Map<String, Integer> index, List<Edit> edits, List<String> members, Set<String> applied)
            throws Exception {
        var dropped = new TreeSet<Integer>();
        for (var e : index.entrySet()) if (applied.contains(e.getKey())) dropped.add(e.getValue());
        var m = dropped.isEmpty() ? AikenValidatorGenerator.mutant(ir, binding, traces, -1) : AikenValidatorGenerator.mutant(ir, binding, traces, dropped);
        String validator = m.output().source();
        var libs = new java.util.LinkedHashMap<String, String>();
        for (Edit ed : edits) if (ed.path() != null) libs.putIfAbsent(ed.path(), Files.readString(b.project().resolve(ed.path())));
        int first = index.size();
        for (int e = 0; e < edits.size(); e++) {
            if (!applied.contains(members.get(first + e))) continue;
            Edit ed = edits.get(e);
            if (ed.path() == null) validator = ed.f().apply(validator);
            else libs.put(ed.path(), ed.f().apply(libs.get(ed.path())));
        }
        Files.writeString(copy.resolve(m.output().path()), validator);
        for (var l : libs.entrySet()) Files.writeString(copy.resolve(l.getKey()), l.getValue());
        return build(copy);
    }

    /** A contract-code edit inside {@code pub fn <fn>(...)} only: {@code from} (which must occur there) becomes {@code to}. */
    static java.util.function.UnaryOperator<String> inFn(String fn, String from, String to) {
        return text -> {
            int at = text.indexOf("pub fn " + fn + "(");
            assertTrue(at >= 0, "no fn " + fn);
            int end = text.indexOf("\n}\n", at);
            String body = text.substring(at, end);
            assertTrue(body.contains(from), "fn " + fn + " has no " + from);
            return text.substring(0, at) + body.replace(from, to) + text.substring(end);
        };
    }

    /**
     * The contract-masked pair alone, for a check whose masking contract code has no other reader (its member-by-member
     * confirmation cannot hold: with the check dropped, the code is read by nothing). (a) The contract code mutated by
     * {@code library}, the check intact: refused; (b) the check dropped too: accepted; on every vector.
     */
    static void assertMaskPair(AikenBackendEndToEndTest.Built b, String contract, boolean traces, String point, String libPath,
                               java.util.function.UnaryOperator<String> library, List<Vector> vectors, String... others) throws Exception {
        built(b, contract);
        var sources = new ArrayList<javax.tools.JavaFileObject>(List.of(AikenTestSupport.source("t/aiken/" + contract + ".java", b.java())));
        for (String o : others) {
            String c = Character.toUpperCase(o.charAt(0)) + o.substring(1);
            sources.add(AikenTestSupport.source("t/aiken/" + c + ".java",
                    AikenTestSupport.marked(AikenTestSupport.resource("aiken/" + o + "/" + c + ".java.txt"), null)));
        }
        ContractIR ir = AikenTestSupport.irs(sources).get(contract);
        var binding = AikenBindingReader.parse(Files.readAllBytes(b.emitted().resolve(AikenBindingReader.path("t.aiken." + contract))));
        var base = AikenValidatorGenerator.mutant(ir, binding, traces, -1);
        int i = base.points().indexOf(point);
        assertTrue(i >= 0 && base.points().lastIndexOf(point) == i, contract + ": no single mutation point " + point + " in " + base.points());
        Path copy = AikenTestSupport.tempDir("joust-aiken-pair-");
        AikenEvaluationOrderTest.copyTree(b.project(), copy);
        Path lib = copy.resolve(libPath);
        String text = Files.readString(lib);
        String edited = library.apply(text);
        assertTrue(!edited.equals(text), contract + ": the contract-code mutation changes nothing");
        Files.writeString(lib, edited);
        Program intact = build(copy);
        var m = AikenValidatorGenerator.mutant(ir, binding, traces, i);
        Files.writeString(copy.resolve(m.output().path()), m.output().source());
        Program dropped = build(copy);
        assertTrue(!vectors.isEmpty(), contract + ": no vectors");
        for (Vector v : vectors) {
            assertTrue(!eval(intact, v), contract + ": (a) with the contract code mutated, the validator must refuse (" + point + ")");
            assertTrue(eval(dropped, v), contract + ": (b) with " + point + " dropped too, the validator must accept");
        }
        System.out.println("D10 " + contract + " mask pair " + point + ": (a) refused, (b) accepted on " + vectors.size() + " vector(s)");
        scoped("t.aiken." + contract + "Validator", point);
        scoped("t.aiken." + contract + "Validator", base.ids().get(i));
    }

    /**
     * REDECODE (ADR-0026 D10 r6): a check that a later decode of the same input repeats. Its mutant survives because both
     * the validator and the mutant refuse that input: shown on {@code vector}, where both refuse; returns both trace lists.
     */
    static List<List<String>> assertRedecode(AikenBackendEndToEndTest.Built b, String contract, boolean traces, String point, Vector vector,
                                             String... others) throws Exception {
        built(b, contract);
        var sources = new ArrayList<javax.tools.JavaFileObject>(List.of(AikenTestSupport.source("t/aiken/" + contract + ".java", b.java())));
        for (String o : others) {
            String c = Character.toUpperCase(o.charAt(0)) + o.substring(1);
            sources.add(AikenTestSupport.source("t/aiken/" + c + ".java",
                    AikenTestSupport.marked(AikenTestSupport.resource("aiken/" + o + "/" + c + ".java.txt"), null)));
        }
        ContractIR ir = AikenTestSupport.irs(sources).get(contract);
        var binding = AikenBindingReader.parse(Files.readAllBytes(b.emitted().resolve(AikenBindingReader.path("t.aiken." + contract))));
        var base = AikenValidatorGenerator.mutant(ir, binding, traces, -1);
        int i = base.points().indexOf(point);
        assertTrue(i >= 0 && base.points().lastIndexOf(point) == i, contract + ": no single mutation point " + point + " in " + base.points());
        Path copy = AikenTestSupport.tempDir("joust-aiken-redecode-");
        AikenEvaluationOrderTest.copyTree(b.project(), copy);
        Program original = build(copy);
        var m = AikenValidatorGenerator.mutant(ir, binding, traces, i);
        Files.writeString(copy.resolve(m.output().path()), m.output().source());
        Program mutant = build(copy);
        var o = run(original, vector);
        var r = run(mutant, vector);
        assertTrue(!o.isSuccess() && !r.isSuccess(), contract + ": REDECODE " + point + ": both must refuse the vector");
        System.out.println("D10 " + contract + " REDECODE " + point + ": validator " + o.traces() + " / mutant " + r.traces());
        scoped("t.aiken." + contract + "Validator", point);
        scoped("t.aiken." + contract + "Validator", base.ids().get(i));
        return List.of(o.traces(), r.traces());
    }

    private static org.julclang.vm.EvalResult run(Program p, Vector v) {
        return v.params() == null ? ValidatorTest.evaluate(p, v.ctx()) : ValidatorTest.evaluate(p, v.params(), v.ctx());
    }

    /**
     * The statement mutation that masks underInstance (DEAD): {@code objects.shared_state} on an owned init's instance,
     * replaced by its loop without the 32-byte failure (the first reference input holding the token at the state address).
     * Mutant id: {@code statement:<arm>: objects.shared_state lenient}.
     */
    static String lenientSharedState(String source) {
        return java.util.regex.Pattern.compile("expect shared: State = objects\\.shared_state\\(self, policy, r__instance, (True|False)\\)")
                .matcher(source).replaceAll(m -> java.util.regex.Matcher.quoteReplacement(
                        "expect Some(lenient__) =\n    list.foldl(self.reference_inputs, None, fn(i, r) { when r is { None -> if "
                        + "instance.ledger_quantity(i.output.value, policy, r__instance) == 1 && instance.is_state_address_of(i.output.address, "
                        + "policy, " + m.group(1) + ") { Some(i) } else { None }\n _ -> r } })\n  expect shared: State = instance.inline_datum(lenient__.output)"));
    }

    /** {@link #lenientSharedState} in the one arm whose pattern starts with {@code arm} (e.g. {@code "InitJot {"}). */
    static java.util.function.UnaryOperator<String> lenientSharedStateIn(String arm) {
        return source -> {
            int at = source.indexOf("      " + arm);
            assertTrue(at >= 0, "no arm " + arm);
            int end = source.indexOf("\n      }\n", at);
            return source.substring(0, at) + lenientSharedState(source.substring(at, end)) + source.substring(end);
        };
    }

    /** A scope: the mutation points of these arms ("mint:Adopt", "spend:Batch", ...). */
    static java.util.function.Predicate<String> arms(String... arms) {
        return p -> {
            for (String a : arms) if (p.startsWith(a + ": ")) return true;
            return false;
        };
    }

    /** {@link #survivors}, which must all be among {@code equivalent} (each listed with its reason in the M3 notes). */
    /**
     * Review r3 C20, D10's per-kind accounting: each stable semantic id of {@code ids} ("arm: check id", see
     * {@link AikenValidatorGenerator.Mutant}) names exactly one mutation point of the validator, and that point's mutant is
     * killed by {@code vectors}. Prints each id with its point.
     */
    static void assertKilled(AikenBackendEndToEndTest.Built b, String contract, boolean traces, List<Vector> vectors, Set<String> ids,
                             String... others) throws Exception {
        built(b, contract);
        var sources = new ArrayList<javax.tools.JavaFileObject>(List.of(AikenTestSupport.source("t/aiken/" + contract + ".java", b.java())));
        for (String o : others) {
            String c = Character.toUpperCase(o.charAt(0)) + o.substring(1);
            sources.add(AikenTestSupport.source("t/aiken/" + c + ".java",
                    AikenTestSupport.marked(AikenTestSupport.resource("aiken/" + o + "/" + c + ".java.txt"), null)));
        }
        ContractIR ir = AikenTestSupport.irs(sources).get(contract);
        var binding = AikenBindingReader.parse(Files.readAllBytes(b.emitted().resolve(AikenBindingReader.path("t.aiken." + contract))));
        var base = AikenValidatorGenerator.mutant(ir, binding, traces, -1);
        var points = new TreeSet<String>();
        for (String id : ids) {
            int i = base.ids().indexOf(id);
            assertTrue(i >= 0 && base.ids().lastIndexOf(id) == i, contract + ": no single mutation point with the id " + id + " in " + base.ids());
            points.add(base.points().get(i));
            System.out.println("D10 " + contract + " " + id + " = " + base.points().get(i));
        }
        var s = survivors(b, contract, traces, vectors, points::contains, others);
        assertTrue(s.isEmpty(), contract + ": the checks " + ids + " have surviving mutants " + s);
    }

    /** The constructor index of {@code arm} ("spend:Name") in the emitted Calls type of {@code project}. */
    static int callsTag(Path project, String arm) throws java.io.IOException {
        String name = arm.substring(arm.indexOf(':') + 1);
        try (var files = Files.walk(project)) {
            for (Path f : files.filter(x -> x.toString().endsWith(".ak") && !x.toString().contains("/build/")).toList()) {
                String s = Files.readString(f);
                int at = s.indexOf("pub type Calls {\n");
                if (at < 0) continue;
                String body = s.substring(at + "pub type Calls {\n".length(), s.indexOf("\n}", at));
                int k = 0, depth = 0;
                for (String line : body.split("\n")) {
                    String t = line.trim();
                    if (t.isEmpty() || t.startsWith("//")) continue;
                    if (depth == 0) {
                        String ctor = t.split("[ {(]", 2)[0];
                        if (ctor.equals(name) || ctor.equals("Call" + name)) return k;   // Call<Variant>; Batch, InBatch, CancelIntent, Link bare
                        k++;
                    }
                    depth += t.chars().filter(c -> c == '{' || c == '(').count() - t.chars().filter(c -> c == '}' || c == ')').count();
                }
                throw new AssertionError("no " + name + " in the Calls of " + f);
            }
        }
        throw new AssertionError("no Calls type under " + project);
    }

    /**
     * The constructor of the own spent input's inline datum (a spend: the script info's out-ref among the inputs, its
     * OutputDatum the inline one), or -1.
     */
    static int ownInnerTag(PlutusData ctx) {
        if (!(ctx instanceof PlutusData.ConstrData sc) || sc.fields().size() < 3) return -1;
        if (!(sc.fields().get(2) instanceof PlutusData.ConstrData si) || si.tag() != 1 || si.fields().isEmpty()) return -1;
        if (!(sc.fields().get(0) instanceof PlutusData.ConstrData info) || !(info.fields().get(0) instanceof PlutusData.ListData ins)) return -1;
        for (PlutusData x : ins.items()) {
            if (x instanceof PlutusData.ConstrData in && in.fields().size() == 2 && in.fields().get(0).equals(si.fields().get(0))
                    && in.fields().get(1) instanceof PlutusData.ConstrData o && o.fields().size() == 4
                    && o.fields().get(2) instanceof PlutusData.ConstrData od && od.tag() == 2 && od.fields().size() == 1
                    && od.fields().get(0) instanceof PlutusData.ConstrData d) {
                return (int) d.tag();
            }
        }
        return -1;
    }

    /** The redeemer's constructor tag of a script context, or -1. */
    static int redeemerTag(PlutusData ctx) {
        if (ctx instanceof PlutusData.ConstrData sc && sc.fields().size() > 1 && sc.fields().get(1) instanceof PlutusData.ConstrData r) return (int) r.tag();
        return -1;
    }

    /** The token kinds a spend arm's guard checks ("kind:<arm>: kind.<k>"); a Holding or node tag may be re-decoded. */
    private static final Set<String> TAGS = Set.of("kind.holding", "kind.node");

    private static String kindOf(String id) {
        return id.substring(id.lastIndexOf(": ") + 2);
    }

    /**
     * Review r3 C20 and r4 C42, ADR-0026 r12: a token-kind check is one D12 requires on any data, so every generated guard
     * instance ("kind:<arm>: kind.<k>", every arm) is accounted for alone:
     * <ul>
     *   <li>killed by a verdict on the recorded vectors (the raw-context gate's own-token family puts a token of every
     *   other kind where each arm's was, so every arm with an accepted context gets one);</li>
     *   <li>or, a Holding or node tag only, REDECODE: its mutant gives the validator's verdict and traces on every recorded
     *   vector (the gate's own-datum family retags each arm's datum), and on each of {@code tagged} (a datum of another
     *   constructor, refused by the validator) both trace lists are equal;</li>
     *   <li>or exempt, exactly as {@code exempt} names it: the guard with the checks that imply it (each "arm: id" or a
     *   point), a D10 group killed by a verdict and confirmed member by member.</li>
     * </ul>
     * And per kind: each token kind the contract checks has at least one guard killed by a verdict alone.
     */
    static void assertKinds(AikenBackendEndToEndTest.Built b, String contract, boolean traces, List<Vector> vectors,
                            Map<String, Set<String>> exempt, List<Vector> tagged, String... others) throws Exception {
        built(b, contract);
        var sources = new ArrayList<javax.tools.JavaFileObject>(List.of(AikenTestSupport.source("t/aiken/" + contract + ".java", b.java())));
        for (String o : others) {
            String c = Character.toUpperCase(o.charAt(0)) + o.substring(1);
            sources.add(AikenTestSupport.source("t/aiken/" + c + ".java",
                    AikenTestSupport.marked(AikenTestSupport.resource("aiken/" + o + "/" + c + ".java.txt"), null)));
        }
        ContractIR ir = AikenTestSupport.irs(sources).get(contract);
        var binding = AikenBindingReader.parse(Files.readAllBytes(b.emitted().resolve(AikenBindingReader.path("t.aiken." + contract))));
        var base = AikenValidatorGenerator.mutant(ir, binding, traces, -1);
        var guards = new TreeSet<String>();
        for (String id : base.ids()) if (id.startsWith("kind:")) guards.add(id);
        assertTrue(!guards.isEmpty(), contract + ": no kind guard");
        for (String id : guards) assertEquals(base.ids().indexOf(id), base.ids().lastIndexOf(id), contract + ": the guard id " + id + " twice");
        var pointToId = new java.util.HashMap<String, String>();
        for (int i = 0; i < base.ids().size(); i++) pointToId.put(base.points().get(i), base.ids().get(i));
        // Every guard instance, alone.
        var survived = new TreeSet<String>();
        for (String p : survivors(b, contract, traces, vectors, x -> x.startsWith("kind:"), others)) survived.add(pointToId.get(p));
        var killed = new TreeSet<>(guards);
        killed.removeAll(survived);
        // The per-kind minimum.
        var kinds = new TreeSet<String>();
        for (String g : guards) kinds.add(kindOf(g));
        for (String k : kinds) {
            if (TAGS.contains(k)) continue;
            assertTrue(killed.stream().anyMatch(g -> kindOf(g).equals(k)), contract + ": no guard of the kind " + k + " is killed alone");
        }
        var redecoded = new TreeSet<String>();
        var unaccounted = new TreeSet<String>();
        for (String g : survived) {
            if (exempt.containsKey(g)) continue;
            if (TAGS.contains(kindOf(g))) redecoded.add(g);
            else unaccounted.add(g);
        }
        assertTrue(unaccounted.isEmpty(), contract + ": guards neither killed nor exempt " + unaccounted);
        var staleExempt = new TreeSet<>(exempt.keySet());
        staleExempt.removeAll(survived);
        assertTrue(staleExempt.isEmpty(), contract + ": exempt but killed alone (or no such guard) " + staleExempt);
        System.out.println("D10 " + contract + " kind guards: " + guards.size() + " (kinds " + kinds + "), killed alone " + killed.size()
                + ", REDECODE " + redecoded + ", exempt " + new TreeSet<>(exempt.keySet()));
        // Exempt: the guard with the checks that imply it, a group killed by a verdict, member by member.
        for (var e : exempt.entrySet()) {
            var group = new TreeSet<String>();
            group.add(base.points().get(base.ids().indexOf(e.getKey())));
            for (String m : e.getValue()) {
                int i = base.ids().indexOf(m);
                group.add(i >= 0 ? base.points().get(i) : m);
            }
            assertGroup(b, contract, traces, vectors, group, List.of(), others);
        }
        if (redecoded.isEmpty()) return;
        // REDECODE: the same verdicts and traces as the validator on every vector; both trace lists equal on each tagged one.
        assertTrue(!tagged.isEmpty(), contract + ": REDECODE without a vector of another constructor");
        Path copy = AikenTestSupport.tempDir("joust-aiken-redecode-");
        AikenEvaluationOrderTest.copyTree(b.project(), copy);
        Program original = build(copy);
        var results = new ArrayList<org.julclang.vm.EvalResult>();
        for (Vector v : vectors) results.add(run(original, v));
        for (String id : redecoded) {
            int i = base.ids().indexOf(id);
            var m = AikenValidatorGenerator.mutant(ir, binding, traces, i);
            Files.writeString(copy.resolve(m.output().path()), m.output().source());
            Program p = build(copy);
            for (int k = 0; k < vectors.size(); k++) {
                var r = run(p, vectors.get(k));
                assertEquals(results.get(k).isSuccess(), r.isSuccess(), contract + ": " + id + " dropped changes the verdict on vector #" + k);
                assertEquals(results.get(k).traces(), r.traces(), contract + ": " + id + " dropped changes the traces on vector #" + k);
            }
            for (Vector v : tagged) {
                var o = run(original, v);
                var r = run(p, v);
                assertTrue(!o.isSuccess() && !r.isSuccess(), contract + ": REDECODE " + id + ": both must refuse a datum of another constructor");
                assertEquals(o.traces(), r.traces(), contract + ": REDECODE " + id + ": the same traces");
            }
            // On its own arm (#244 r4 V110): the gate's edits retagging a spent datum under this arm's redeemer, refused by
            // the validator; the mutant gave the same verdict and traces on each (above).
            String arm = id.substring("kind:".length(), id.lastIndexOf(": "));
            int tag = callsTag(b.project(), arm);
            // Review r5 C51: only the gate's inner-datum retag of the own spent input counts (not an outer OutputDatum
            // constructor, not another input), on a spend under this arm's redeemer, its inner constructor not the guard's.
            var expected = java.util.regex.Pattern.compile("== (\\d+)$").matcher(base.points().get(i));
            assertTrue(expected.find(), contract + ": the tag of " + base.points().get(i));
            int want = Integer.parseInt(expected.group(1));
            int own = 0;
            for (int k = 0; k < vectors.size(); k++) {
                String name = RAW.get(vectors.get(k));
                if (name == null || !name.matches("inputs \\d+: resolved datum inner constructor \\d+")) continue;
                PlutusData ctx = vectors.get(k).ctx();
                int inner = ownInnerTag(ctx);
                if (redeemerTag(ctx) == tag && inner >= 0 && inner != want && !results.get(k).isSuccess()) own++;
            }
            assertTrue(own > 0, contract + ": REDECODE " + id + ": no vector of another constructor on its own arm (" + arm + ")");
            System.out.println("D10 " + contract + " " + id + " = " + base.points().get(i) + ": REDECODE (" + vectors.size()
                    + " vectors alike, " + own + " on its arm of another constructor, " + tagged.size() + " designated, the same traces)");
        }
        Files.writeString(copy.resolve(base.output().path()), base.output().source());
    }

    /**
     * {@code d} with every byte string equal to {@code from} replaced by {@code to}: a token's name changed wherever the
     * context names it (values, mints, datums), so a token of one kind stands where another kind's was (review r3 C20's
     * kind-guard kills).
     */
    static PlutusData swap(PlutusData d, byte[] from, byte[] to) {
        return switch (d) {
            case PlutusData.BytesData x -> java.util.Arrays.equals(x.value(), from) ? new PlutusData.BytesData(to) : x;
            case PlutusData.ConstrData c -> new PlutusData.ConstrData(c.tag(), c.fields().stream().map(f -> swap(f, from, to)).toList());
            case PlutusData.ListData l -> new PlutusData.ListData(l.items().stream().map(f -> swap(f, from, to)).toList());
            case PlutusData.MapData m -> new PlutusData.MapData(m.entries().stream()
                    .map(e -> new PlutusData.Pair(swap(e.key(), from, to), swap(e.value(), from, to))).toList());
            default -> d;
        };
    }

    /**
     * The generic scope: every point but the kind guards ("kind:..."), which are counted per kind by {@link #assertKilled}
     * on a designated arm each, with a token of another kind (review r3 C20). The guard of every arm of a kind is emitted by
     * the same generator branch; the per-kind kill establishes it bites.
     */
    static void assertNoSurvivor(AikenBackendEndToEndTest.Built b, String contract, boolean traces, List<Vector> vectors,
                                 java.util.function.Predicate<String> scope, Set<String> equivalent, String... others) throws Exception {
        built(b, contract);
        java.util.function.Predicate<String> notKind = p -> !p.startsWith("kind:");
        var s = survivors(b, contract, traces, vectors, notKind.and(scope), others);
        System.out.println("D10 " + contract + " survivors (" + s.size() + "):\n  " + String.join("\n  ", s));
        var unexpected = new TreeSet<>(s);
        unexpected.removeAll(equivalent);
        assertTrue(unexpected.isEmpty(), contract + ": surviving mutants " + unexpected);
        var stale = new TreeSet<>(equivalent);
        stale.removeAll(s);
        assertTrue(stale.isEmpty(), contract + ": listed as equivalent or pending but killed " + stale);
    }

    /**
     * The fixture's open survivors ({@code aiken/<fixture>/d10-pending.txt}): mutants no vector kills yet, which are not
     * equivalent. {@link #assertNoSurvivor} fails when one of them is killed, so the list only shrinks.
     */
    static Set<String> pending(String fixture) {
        var out = new TreeSet<String>();
        for (String l : AikenTestSupport.resource("aiken/" + fixture + "/d10-pending.txt").split("\n")) {
            if (!l.isBlank() && !l.startsWith("#")) out.add(l.strip());
        }
        return out;
    }

    private static boolean eval(Program p, Vector v) {
        return (v.params() == null ? ValidatorTest.evaluate(p, v.ctx()) : ValidatorTest.evaluate(p, v.params(), v.ctx())).isSuccess();
    }

    /** {@code aiken build} (no -D: a mutant may leave a binding unused) and the validator's script. */
    private static Program build(Path project) throws Exception {
        var pb = new ProcessBuilder(AikenTestSupport.aiken().toString(), "build", "-t", "compact").directory(project.toFile())
                .redirectErrorStream(true);
        Process proc = pb.start();
        String log = new String(proc.getInputStream().readAllBytes());
        assertTrue(proc.waitFor(300, TimeUnit.SECONDS) && proc.exitValue() == 0, log);
        return AikenEvaluationOrderTest.spendProgram(project.resolve("plutus.json"));
    }
}
