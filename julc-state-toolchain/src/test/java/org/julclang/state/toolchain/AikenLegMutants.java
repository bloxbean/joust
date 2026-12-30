package org.julclang.state.toolchain;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.junit.platform.engine.DiscoverySelector;
import org.junit.platform.engine.TestExecutionResult;
import org.junit.platform.engine.discovery.DiscoverySelectors;
import org.junit.platform.launcher.LauncherDiscoveryRequest;
import org.junit.platform.launcher.TestExecutionListener;
import org.junit.platform.launcher.TestIdentifier;
import org.junit.platform.launcher.core.LauncherDiscoveryRequestBuilder;
import org.junit.platform.launcher.core.LauncherFactory;
import org.junit.platform.launcher.listeners.SummaryGeneratingListener;

import java.io.OutputStream;
import java.io.PrintStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

/**
 * ADR-0026 M2: the four-way tests as the scenarios of examples:dsl-aiken's mutation run, for the contracts whose scenarios
 * are those tests (the M2 contracts). examples:dsl-aiken builds each mutant and starts this program once, on the
 * toolchain's test class path (which holds examples/dsl's JuLC build, so it cannot be dsl-aiken's own).
 * <p>
 * First the four-way classes run unmutated: each test's contracts are recorded (the tests that are a contract's
 * scenarios), and no evaluation may disagree. Then, per mutant and per contract in its order, the contract's tests run
 * with the mutated script as that contract's Aiken leg ({@link AikenLeg#MUTANT}): killed when an evaluation of that
 * contract disagrees with the JuLC validator. A test that fails, or a contract that reaches no evaluation, is a broken
 * run.
 * <p>
 * Arguments: the mutants (JSON lines: {@code {"id", "contracts": [...], "scripts": {contract: cborHex}}}), the result
 * file (JSON lines: {@code {"id", "by", "broken": [...]}}), the threads. The first result line is the baseline's
 * ({@code "id": "#baseline"}, with each contract's tests and evaluations, and its failures as broken).
 */
public final class AikenLegMutants {
    private AikenLegMutants() {}

    static final ObjectMapper JSON = new ObjectMapper();

    /** A transition require's mutant id: {@code C require "message"( #n)? [condition]}. */
    static final java.util.regex.Pattern REQUIRE = java.util.regex.Pattern.compile("^\\w+ require \"([^\"]*)\"( #\\d+)? \\[.*");

    /**
     * The refusals a refused call's would-be transaction skips for the mutant {@code id} (null: not a require's mutant):
     * every refusal of the check it removes, by message for a require and by kind for a generated check (#accept,
     * #mint, ...). Skipping more than the one removed is sound: a kill is a transaction the mutant accepts and the
     * validator refuses, however it was built.
     */
    static java.util.function.Predicate<String> skip(String id) {
        // A group mutant (D10): every check removed together, so every refusal is skipped (sound, as above).
        if (id.startsWith("group ")) return r -> true;
        // An arm's invariant or quorum-shape check: the interpreter's invariant refusal of that name (the id has no text).
        var inv = java.util.regex.Pattern.compile("^\\w+ \\S+ (invariant|quorumShape):(\\S+)$").matcher(id);
        if (inv.matches()) {
            String name = inv.group(2);
            return inv.group(1).equals("invariant") ? r -> r.equals("invariant:" + name) : r -> r.startsWith("invariant:quorum " + name + " ");
        }
        var m = REQUIRE.matcher(id);
        if (!m.matches()) return null;
        String msg = m.group(1);
        if (!msg.startsWith("#")) return r -> r.startsWith("require:") && r.endsWith(":" + msg);
        String kind = msg.substring(1, msg.indexOf(':') < 0 ? msg.length() : msg.indexOf(':'));
        return switch (kind) {
            case "accept", "mint", "send", "pay", "deposit" -> r -> r.equals("domain:" + kind);
            case "funds" -> r -> r.equals("domain:accepted");
            case "input", "read" -> r -> r.startsWith("input:");
            case "params" -> r -> r.equals("input:params");
            default -> null;
        };
    }

    /** The four-way classes whose tests are the scenarios: M4's in a JVM with the M4 legs on (#262 r12), else M2's. */
    static List<Class<?>> classes() {
        return AikenLeg.onM4() ? AikenLegM4FourWayTest.CLASSES : AikenLegFourWayTest.CLASSES;
    }

    /**
     * The exclusions of this JVM's run: {@link #INAPPLICABLE}; in an M4 run (#262 r12) those of its entries whose class the
     * run selects, and {@link #INAPPLICABLE_M4}.
     */
    static Set<String> inapplicable() {
        if (!AikenLeg.onM4()) return INAPPLICABLE;
        var all = new TreeSet<String>();
        for (String x : INAPPLICABLE) {
            String cls = x.substring(0, x.indexOf('#'));
            if (classes().stream().anyMatch(c -> c.getSimpleName().equals(cls))) all.add(x);
        }
        all.addAll(INAPPLICABLE_M4);
        return all;
    }

    public static void main(String[] args) throws Exception {
        Path in = Path.of(args[0]), out = Path.of(args[1]);
        int threads = Integer.parseInt(args[2]);
        // #262 r12: the M4 contracts' mutants run on the M4 legs (joust.aiken.leg.m4classes: AikenLegM4FourWayTest's classes,
        // the M3c observer); the M2 contracts' on the M1/M2 leg (joust.aiken.leg.classes). Never both in one JVM.
        if (AikenLeg.on() == AikenLeg.onM4()) {
            throw new IllegalStateException("exactly one of joust.aiken.leg.classes (M2) and joust.aiken.leg.m4classes (M4) must be set");
        }
        // The mutation run's one harness option (FourWay.MUTATION_RUN): a negative payout gets no output, so the validators,
        // not the ledger rule, decide a mutant's would-be transaction that pays one; the baseline runs with it too.
        FourWay.MUTATION_RUN = true;
        PrintStream stdout = System.out;
        System.setOut(new PrintStream(OutputStream.nullOutputStream()));   // the tests' own output
        var lines = new ArrayList<String>();
        try {
            // The baseline: each test's contracts, and no disagreement.
            var byContract = new TreeMap<String, Set<String>>();
            var baseline = new AikenLeg.Mutant(Map.of());
            var passed = ConcurrentHashMap.<String>newKeySet();
            var failures = runStructured(classes().stream().map(DiscoverySelectors::selectClass).map(s -> (DiscoverySelector) s).toList(),
                    baseline, byContract, passed);
            ObjectNode b = JSON.createObjectNode().put("id", "#baseline");
            var tests = b.putObject("tests");
            byContract.forEach((c, ids) -> tests.put(c, ids.size()));
            var evaluated = b.putObject("evaluated");
            baseline.evaluated().forEach((c, n) -> evaluated.put(c, n[0]));
            var broken = b.putArray("broken");
            // #245 r2 C100: the baseline is complete or the run is broken: every test that does not pass (failed, aborted,
            // skipped, unfinished) and every container problem breaks it, by its recorded status, never by its text. The
            // tests intentionally inapplicable here (the JavaScript leg's) are excluded before discovery (run's filter).
            baselineBroken(failures).forEach(broken::add);
            // #245 r3 C112: reconciled against the applicable method inventory before any mutant runs.
            inventoryProblems(classes(), passed).forEach(x -> broken.add("baseline inventory: " + x));
            for (String x : inapplicable()) {
                if (classes().stream().noneMatch(c -> c.getSimpleName().equals(x.substring(0, x.indexOf('#'))))) {
                    broken.add("baseline inventory: an exclusion of a class the run does not select: " + x);
                }
            }
            baseline.mismatches().forEach(m -> broken.add("an unmutated disagreement: " + m));
            baseline.traces().forEach(m -> broken.add("an unmutated trace difference (I8): " + m));
            // #234 r11 C185, C186: a context the retargeting refused, or a translation that failed, breaks the run.
            baseline.untranslated().all().forEach(x -> broken.add("an unmutated context the retargeting refuses: " + x));
            baseline.translationErrors().forEach(x -> broken.add("an unmutated translation failed: " + x));
            baseline.observerErrors().forEach(x -> broken.add("the observer failed in an unmutated run: " + x));
            if (!baseline.complete()) {
                broken.add((baseline.started().get() - baseline.completed().get()) + " observations of the unmutated run did not complete");
            }
            lines.add(JSON.writeValueAsString(b));
            // #245 r2 C100: no mutant runs against an incomplete or disagreeing baseline (the consumer reports it broken and
            // fails on the mutants without a result).
            if (!broken.isEmpty()) return;

            ExecutorService pool = Executors.newFixedThreadPool(threads);   // 1: the four-way classes share their legs (not thread-safe)
            try {
                var results = new ArrayList<Future<String>>();
                for (String line : Files.readAllLines(in)) {
                    if (line.isBlank()) continue;
                    JsonNode m = JSON.readTree(line);
                    results.add(pool.submit(() -> kill(m, byContract)));
                }
                for (var r : results) lines.add(r.get());
            } finally {
                pool.shutdownNow();
            }
        } finally {
            System.setOut(stdout);
            Files.write(out, lines);
        }
    }

    /** The mutant's result line: the contract whose tests killed it (or null), and its broken runs. */
    static String kill(JsonNode m, Map<String, Set<String>> byContract) throws Exception {
        var broken = new ArrayList<String>();
        String by = null, traceBy = null, traceDetail = null;
        var confirmed = new TreeMap<String, String>();
        var sameKeys = new TreeSet<String>();
        var verdictDetail = new ArrayList<String>();
        for (JsonNode cn : m.get("contracts")) {
            String c = cn.asText();
            var ids = byContract.get(c);
            if (ids == null || ids.isEmpty()) {
                broken.add(m.get("id").asText() + " on " + c + ": no four-way test reaches its Aiken leg");
                continue;
            }
            JsonNode script = m.get("scripts").get(c);
            // A group mutant (one contract) carries each member's "all but this member" script (ADR-0026 D10 rule 3, r6).
            var allBut = new java.util.LinkedHashMap<String, String>();
            m.path("allBut").fields().forEachRemaining(e -> allBut.put(e.getKey(), e.getValue().asText()));
            var mutant = new AikenLeg.Mutant(script == null ? Map.of() : Map.of(c, script.asText()), skip(m.get("id").asText()), allBut);
            var failures = run(ids.stream().map(DiscoverySelectors::selectUniqueId).map(s -> (DiscoverySelector) s).toList(), mutant, null);
            boolean decided = mutant.mismatches().stream().anyMatch(x -> x.startsWith(c + " ")) && mutant.confirmed().size() == allBut.size();
            if (!decided) mutant.runRaw();   // rule 8's edits as vectors (ADR-0026 D10, r6)
            int[] evaluated = mutant.evaluated().get(c);
            boolean verdict = mutant.mismatches().stream().anyMatch(x -> x.startsWith(c + " "));
            // #234 r12 C192, r15 C198 (carried to M2): the run is evidence only if every observation it started completed,
            // no context was refused by the retargeting, no translation or observer failure was recorded, and no selected
            // test failed. Decided once, here, before anything is exported: no verdict or trace kill is read from a run that
            // is not evidence, and none of its confirmations or same-key vectors counts.
            boolean evidence = evidence(mutant, failures);
            if (evidence) {
                mutant.confirmed().forEach(confirmed::putIfAbsent);
                sameKeys.addAll(mutant.sameKeys());
            }
            if (evaluated == null || evaluated[0] == 0) broken.add(m.get("id").asText() + " on " + c + ": no evaluation reached the leg");
            // #245 C90: a selected test that fails, aborts, is skipped or never finishes breaks the run, with or without a
            // verdict difference (a kill is never read from a run that did not complete).
            if (!failures.isEmpty()) {
                broken.add(m.get("id").asText() + " on " + c + ": " + failures.size() + " test failures" + (verdict ? " (with a verdict difference)" : "")
                        + ", first: " + failures.get(0));
            }
            // #234 r11 C185, C186: a context the retargeting refused in the mutant's run, or a translation that failed while
            // confirming a group member, breaks the run; neither is ever a kill.
            for (var x : mutant.untranslated().all()) broken.add(m.get("id").asText() + " on " + c + ": a context the retargeting refuses: " + x);
            mutant.translationErrors().forEach(x -> broken.add(m.get("id").asText() + " on " + c + ": a translation failed: " + x));
            mutant.observerErrors().forEach(x -> broken.add(m.get("id").asText() + " on " + c + ": the observer failed: " + x));
            if (!mutant.complete()) {
                broken.add(m.get("id").asText() + " on " + c + ": " + (mutant.started().get() - mutant.completed().get()) + " of "
                        + mutant.started().get() + " observations did not complete");
            }
            if (!evidence) continue;
            if (verdict) {
                by = c;
                mutant.mismatches().stream().filter(x -> x.startsWith(c + " ")).forEach(verdictDetail::add);
                break;
            }
            if (traceBy == null && mutant.traces().stream().anyMatch(x -> x.startsWith(c + " "))) {
                traceBy = c;
                traceDetail = mutant.traces().stream().filter(x -> x.startsWith(c + " ")).findFirst().orElse("");
            }
        }
        ObjectNode r = JSON.createObjectNode().put("id", m.get("id").asText());
        if (by == null) r.putNull("by");
        else r.put("by", by);
        if (traceBy == null) r.putNull("trace");
        else r.put("trace", traceBy);
        // The first trace difference on that contract (for the report: which checks the two validators named).
        if (traceBy != null) r.put("traceDetail", traceDetail);
        // #245 r2: the verdict differences behind a kill (the first few, each with its test and named vector), for the report.
        var vd = r.putArray("verdictDetail");
        verdictDetail.stream().limit(5).forEach(vd::add);
        var cf = r.putObject("confirmed");
        confirmed.forEach(cf::put);
        var sk = r.putArray("sameKeys");
        sameKeys.forEach(sk::add);
        var b = r.putArray("broken");
        broken.forEach(b::add);
        return JSON.writeValueAsString(r);
    }

    /**
     * Whether a mutant's run on one contract is evidence (#234 r15 C198): every observation completed, nothing refused by the
     * retargeting, no translation or observer failure, and no selected test failed (one failing after its own verdict
     * difference is no failure).
     */
    static boolean evidence(AikenLeg.Mutant mutant, List<String> failures) {
        return !mutant.uncompared() && failures.isEmpty();
    }

    /**
     * Whether {@code x} is a verdict assertion attributable to a recorded verdict difference (#234 r16 C202, r17 C206/C207,
     * on M2): exactly a {@link org.julclang.state.testkit.StateHarness.VerdictAssertion} issued during the running test,
     * whose ids are those of the results it judged, unwrapped (no cause, nothing suppressed), naming
     * an evaluation {@code disagreed} accepts.
     */
    static boolean attributed(Throwable x, java.util.function.LongPredicate disagreed) {
        if (x == null || x.getClass() != org.julclang.state.testkit.StateHarness.VerdictAssertion.class) return false;
        // #234 r17 C207: the exact instance a verdict check issued during the running test (by identity, on its thread).
        if (!org.julclang.state.testkit.StateHarness.VerdictAssertion.issued(x)) return false;
        if (x.getCause() != null || x.getSuppressed().length > 0) return false;
        for (long id : ((org.julclang.state.testkit.StateHarness.VerdictAssertion) x).observations()) if (disagreed.test(id)) return true;
        return false;
    }

    /** A throwable's description, best-effort: never its toString; a constant when describing it fails (#234 r15 C196). */
    static String describe(Throwable e) {
        try {
            return e.getClass().getName() + ": " + e.getMessage();
        } catch (Throwable f) {
            return AikenLeg.UNDESCRIBED;
        }
    }

    /**
     * Runs {@code selectors} on this thread (timeouts off) with {@code mutant} as the Aiken leg's; records each test's
     * contracts in {@code byContract} when given; returns the failures.
     */
    static List<String> run(List<DiscoverySelector> selectors, AikenLeg.Mutant mutant, Map<String, Set<String>> byContract) {
        return runStructured(selectors, mutant, byContract).stream().map(Failure::what).toList();
    }

    /** How a test or container did not pass (#245 r2 C100): recorded where JUnit reports it, never parsed from text. */
    enum Status { FAILED, ABORTED, SKIPPED, CONTAINER_ABORTED, CONTAINER_SKIPPED, CONTAINER_UNFINISHED, NOT_COUNTED, NEVER_FINISHED }

    /** A test or container that did not pass: its status and its description. */
    record Failure(Status status, String what) {}

    /** What breaks the baseline (#245 r2 C100): every failure, whatever its status or its text. */
    static List<String> baselineBroken(List<Failure> failures) {
        return failures.stream().map(f -> f.status() + ": " + f.what()).toList();
    }

    /** {@link #run}, each failure with its status. */
    static List<Failure> runStructured(List<DiscoverySelector> selectors, AikenLeg.Mutant mutant, Map<String, Set<String>> byContract) {
        return runStructured(selectors, mutant, byContract, null);
    }

    /**
     * #245 r3 C112: the tests intentionally inapplicable to a mutation run (they need the JavaScript leg), each by its exact
     * class and method ({@code SimpleName#method}); nothing else is excluded.
     */
    static final Set<String> INAPPLICABLE = Set.of(
            "JscV2FourWayTest#fiveWay_theJavaScriptInterpreterAgrees",
            "JscV2M1aFourWayTest#fiveWay_theJavaScriptInterpreterAgrees",
            "JscV2M1cFourWayTest#fiveWay_theJavaScriptInterpreterAgrees",
            "JscV2M2FourWayTest#fiveWay_theJavaScriptInterpreterAgrees",
            "JscV2M2bFourWayTest#fiveWay_theJavaScriptInterpreterAgrees",
            "JscV2M1eR2BuildTest#elseIfChains_onAllFourLegs");

    /**
     * #262 r12: the M4 run's own exclusions beyond {@link #INAPPLICABLE} (its classes are AikenLegM4FourWayTest's), each by
     * exact class and method, as INAPPLICABLE's.
     */
    static final Set<String> INAPPLICABLE_M4 = Set.of(
            // The JavaScript leg's check of Shop and its fees.jsc library (JsLeg: the .jsc interpreter's calls), as
            // INAPPLICABLE's fiveWay_theJavaScriptInterpreterAgrees entries: a mutant changes no JavaScript.
            "JscV2LibraryFiveWayTest#fiveWay_theJavaScriptInterpreterAgrees");

    /** A method source as {@code SimpleName#method} (a nested class by its own simple name). */
    static String methodKey(org.junit.platform.engine.support.descriptor.MethodSource ms) {
        String c = ms.getClassName();
        return c.substring(Math.max(c.lastIndexOf('.'), c.lastIndexOf('$')) + 1) + "#" + ms.getMethodName();
    }

    /**
     * #245 r3 C112: the test methods of {@code classes} a run must pass: every {@code @Test} method declared by each class,
     * but the {@link #INAPPLICABLE} ones; and every inapplicable entry of one of these classes must name a test method of it
     * (a stale exclusion is a problem). Returns the problems of {@code passed} (the methods that finished successfully) against it.
     */
    static List<String> inventoryProblems(List<Class<?>> classes, Set<String> passed) {
        var expected = new TreeSet<String>();
        var all = new TreeSet<String>();
        for (Class<?> c : classes) {
            for (var m : c.getDeclaredMethods()) {
                if (!m.isAnnotationPresent(org.junit.jupiter.api.Test.class)) continue;
                String key = c.getSimpleName() + "#" + m.getName();
                all.add(key);
                if (!inapplicable().contains(key)) expected.add(key);
            }
        }
        var problems = new ArrayList<String>();
        var names = new TreeSet<String>();
        for (Class<?> c : classes) names.add(c.getSimpleName());
        for (String x : new TreeSet<>(inapplicable())) {
            if (names.contains(x.substring(0, x.indexOf('#'))) && !all.contains(x)) problems.add("an exclusion naming no test method: " + x);
        }
        for (String x : expected) if (!passed.contains(x)) problems.add("an applicable test that did not pass: " + x);
        for (String x : new TreeSet<>(passed)) if (!expected.contains(x)) problems.add("a test outside the applicable inventory ran: " + x);
        return problems;
    }

    /** {@link #runStructured}, recording in {@code passed} (when given) each test method that finished successfully. */
    static List<Failure> runStructured(List<DiscoverySelector> selectors, AikenLeg.Mutant mutant, Map<String, Set<String>> byContract,
                                       Set<String> passed) {
        // The tests that need the JavaScript leg (skipped in a mutation run) are not the Aiken leg's scenarios here: excluded
        // by exact class and method (#245 r3 C112).
        LauncherDiscoveryRequest request = LauncherDiscoveryRequestBuilder.request().selectors(selectors)
                .filters((org.junit.platform.launcher.PostDiscoveryFilter) d -> org.junit.platform.engine.FilterResult.includedIf(
                        !(d.getSource().orElse(null) instanceof org.junit.platform.engine.support.descriptor.MethodSource ms
                                && inapplicable().contains(methodKey(ms)))))
                .configurationParameter("junit.jupiter.execution.timeout.mode", "disabled").build();
        var summary = new SummaryGeneratingListener();
        Map<String, Set<String>> seen = new ConcurrentHashMap<>();
        // #245 C90: every test that does not finish successfully (failed, aborted, skipped), each recorded.
        var notPassed = java.util.Collections.synchronizedList(new ArrayList<Failure>());
        var finished = ConcurrentHashMap.<String>newKeySet();
        var failedCount = new java.util.concurrent.atomic.AtomicLong();
        var explainedCount = new java.util.concurrent.atomic.AtomicLong();
        TestExecutionListener record = new TestExecutionListener() {
            @Override
            public void executionStarted(TestIdentifier t) {
                if (t.isTest()) AikenLeg.ATTACHED.set(new HashSet<>());
                // #234 r17 C207 (on M2): a test boundary: only verdict assertions issued from here on explain this test's failure.
                if (t.isTest()) org.julclang.state.testkit.StateHarness.VerdictAssertion.startTest();
            }

            @Override
            public void executionSkipped(TestIdentifier t, String reason) {
                notPassed.add(new Failure(Status.SKIPPED, t.getDisplayName() + ": skipped (" + reason + ")"));
            }

            @Override
            public void executionFinished(TestIdentifier t, TestExecutionResult result) {
                if (result.getStatus() == TestExecutionResult.Status.ABORTED) {
                    notPassed.add(new Failure(Status.ABORTED, t.getDisplayName() + ": aborted (" + result.getThrowable().map(AikenLegMutants::describe).orElse("") + ")"));
                }
                // #245 C90, #234 r16 C202 (on M2): a failure is the run's unless explicitly attributed: the test's own
                // throwable is exactly the harness's verdict assertion (StateHarness.VerdictAssertion), unwrapped, naming an
                // evaluation whose verdicts differed in this run (AikenLeg.Mutant#disagreements). Anything else (another
                // assertion or exception, a wrapped or chained VirtualMachineError) breaks the run. Counted first, described
                // best-effort (never the throwable's toString).
                if (result.getStatus() == TestExecutionResult.Status.FAILED) {
                    boolean isExplained = t.isTest() && result.getThrowable().filter(x -> attributed(x, mutant.disagreements()::contains)).isPresent();
                    (isExplained ? explainedCount : failedCount).incrementAndGet();
                    if (!isExplained) notPassed.add(new Failure(Status.FAILED, t.getDisplayName() + ": " + result.getThrowable().map(AikenLegMutants::describe).orElse("failed")));
                }
                if (!t.isTest()) return;
                finished.add(t.getUniqueId());
                if (passed != null && result.getStatus() == TestExecutionResult.Status.SUCCESSFUL
                        && t.getSource().orElse(null) instanceof org.junit.platform.engine.support.descriptor.MethodSource ms) {
                    passed.add(methodKey(ms));
                }
                Set<String> attached = AikenLeg.ATTACHED.get();
                AikenLeg.ATTACHED.remove();
                if (byContract != null && attached != null && result.getStatus() == TestExecutionResult.Status.SUCCESSFUL) {
                    for (String c : attached) seen.computeIfAbsent(c, k -> new TreeSet<>()).add(t.getUniqueId());
                }
            }
        };
        AikenLeg.MUTANT.set(mutant);
        try {
            LauncherFactory.create().execute(request, summary, record);
        } finally {
            AikenLeg.MUTANT.remove();
        }
        if (byContract != null) byContract.putAll(seen);
        var failures = new ArrayList<Failure>(notPassed);
        var s = summary.getSummary();
        // #234 r16 C203 (on M2): an aborted, skipped or unfinished container (a class cleanup that aborts after its tests
        // finished) is a failure of a mutant's run too (the baseline drops skipped and aborted entries, as for tests: they are
        // no contract's scenarios there). And every failure the summary reports must have been counted (fail-closed).
        if (s.getContainersAbortedCount() > 0) failures.add(new Failure(Status.CONTAINER_ABORTED, "containers: aborted (" + s.getContainersAbortedCount() + ")"));
        if (s.getContainersSkippedCount() > 0) failures.add(new Failure(Status.CONTAINER_SKIPPED, "containers: skipped (" + s.getContainersSkippedCount() + ")"));
        long containersUnfinished = s.getContainersFoundCount() - s.getContainersSucceededCount() - s.getContainersFailedCount()
                - s.getContainersAbortedCount() - s.getContainersSkippedCount();
        if (containersUnfinished > 0) failures.add(new Failure(Status.CONTAINER_UNFINISHED, containersUnfinished + " container(s) found but never finished"));
        long reported = s.getTestsFailedCount() + s.getContainersFailedCount(), counted = failedCount.get() + explainedCount.get();
        if (reported != counted) failures.add(new Failure(Status.NOT_COUNTED, (reported - counted) + " failure(s) not counted (" + reported + " reported, " + counted + " counted)"));
        // A selected test (a unique id from the baseline) that never ran to its end: discovery lost it, or a container failed.
        for (DiscoverySelector sel : selectors) {
            if (sel instanceof org.junit.platform.engine.discovery.UniqueIdSelector u && !finished.contains(u.getUniqueId().toString())) {
                failures.add(new Failure(Status.NEVER_FINISHED, u.getUniqueId() + ": selected, never finished"));
            }
        }
        return failures;
    }

    /** For a report: each contract's tests. */
    static Map<String, Integer> counts(Map<String, Set<String>> byContract) {
        var out = new LinkedHashMap<String, Integer>();
        byContract.forEach((c, s) -> out.put(c, s.size()));
        return out;
    }
}
