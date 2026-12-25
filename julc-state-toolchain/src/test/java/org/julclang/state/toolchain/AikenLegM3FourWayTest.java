package org.julclang.state.toolchain;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.platform.engine.TestExecutionResult;
import org.junit.platform.engine.support.descriptor.MethodSource;
import org.junit.platform.launcher.TestExecutionListener;
import org.junit.platform.launcher.TestIdentifier;
import org.junit.platform.launcher.core.LauncherDiscoveryRequestBuilder;
import org.junit.platform.launcher.core.LauncherFactory;
import org.junit.platform.launcher.listeners.SummaryGeneratingListener;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;
import static org.junit.jupiter.api.Assumptions.assumeTrue;
import static org.junit.platform.engine.discovery.DiscoverySelectors.selectClass;

/**
 * ADR-0026 M3c: the four- and five-way tests of the M3 contracts, run with the Aiken leg on ({@link AikenLeg#observeM3}).
 * The task {@code aikenLegM3Test} runs this class with {@code joust.aiken.leg.m3classes} set to examples:dsl-aiken-m3's
 * classes. Every context the validator leg evaluates for an M3 contract is also evaluated on its Aiken validator: the
 * verdicts must be equal, and on every refusal by both the two whole trace lists must be equal, in the build the task runs
 * (default, or traced with {@code -Pjoust.traces}: examples/dsl and examples:dsl-aiken-m3 are built alike). The per-arm
 * budgets and both backends' script sizes are reported (ADR-0026 D7).
 * <p>
 * The M3 attack suites and Jar's scenario run with the leg too (#253 C125): every M3 contract must reach the leg with
 * accepted and refused contexts, and every refusal must have been compared. The JVM's refusal key (I8 r22, #253 C122)
 * comes with #245's FourWay. Rule 8's raw edits, rule 9 and the mutation runs over M3 are not part of this class
 * (deferred until #245's harness is merged).
 * <p>
 * #253 V601: this run also records every evaluation of the JuLC builds ({@code julc.jsonl}); the task then runs
 * {@link AikenLegM3NativeTest}, the authoritative comparison, on the Aiken builds' own transactions.
 */
class AikenLegM3FourWayTest {

    /** #253 C122: the M3 calls refused by both validators before any require (I8 r22), by contract, key and how. */
    static final Set<String> EXPECTED_BEFORE_REQUIRE = new TreeSet<>(List.of(
            // examples/token's port (an M3 class's helper legs): the JVM's require; the validator refuses untraced first (as in
            // AikenLegFourWayTest's list), no Aiken build of Token.
            "Token: cannot burn that much [untraced, no Aiken leg]",
            "Token: insufficient balance [untraced, no Aiken leg]"));


    /**
     * The four-way test classes that build M3 contracts of examples/dsl, and (#253 C125) the M3 attack suites and Jar's
     * scenario, whose harnesses carry the leg too ({@link AikenLeg#of}; JscV2M3bAttackTest's through FourWay).
     */
    static final List<Class<?>> CLASSES = List.of(JscV2M3a1FourWayTest.class, JscV2M3a2FourWayTest.class, JscV2M3a3FourWayTest.class,
            JscV2M3bFourWayTest.class, JscV2M3cFourWayTest.class, JscV2M3MatrixTest.class, JscV2M1cFourWayTest.class,
            JscV2M3a1AttackTest.class, JscV2M3a2AttackTest.class, JscV2M3a3AttackTest.class, JscV2M3bAttackTest.class,
            JscV2M3cAttackTest.class, JscV2M3JarLegTest.class, JscV2M3IntentLegTest.class);
    /**
     * #253 C126: in the traced build, the JuLC scripts (examples/dsl's traced build) over the reference-script bound, which the
     * harness then applies for evaluation only ({@link FourWay#harnessFor}): each must be refused by the deploy path with the
     * exact message for its size, and still reach the leg. In the default build, none.
     */
    static final Set<String> TRACED_OVER_BOUND = Set.of("Mix");

    @Test
    @Timeout(value = 60, unit = TimeUnit.MINUTES)
    void theFourWayVectorsOfTheM3ContractsAgreeWithTheAikenValidators() {
        if (Boolean.getBoolean("joust.aiken.required")) assertTrue(AikenLeg.onM3(), "-Pjoust.aiken.required: the M3 Aiken leg must run");
        assumeTrue(AikenLeg.onM3(), "the M3 Aiken leg runs in aikenLegM3Test (joust.aiken.leg.m3classes)");
        var request = LauncherDiscoveryRequestBuilder.request();
        for (Class<?> c : CLASSES) request.selectors(selectClass(c));
        var summary = new SummaryGeneratingListener();
        var perClass = new TreeMap<String, int[]>();
        TestExecutionListener counts = new TestExecutionListener() {
            int[] of(TestIdentifier id) {
                String c = id.getSource().filter(MethodSource.class::isInstance).map(x -> ((MethodSource) x).getClassName())
                        .map(n -> n.substring(n.lastIndexOf('.') + 1)).orElse("?");
                return perClass.computeIfAbsent(c, k -> new int[4]);
            }

            @Override
            public void executionStarted(TestIdentifier id) {
                if (id.isTest()) AikenLeg.currentTest = id.getUniqueId();
            }

            @Override
            public void executionFinished(TestIdentifier id, TestExecutionResult r) {
                if (id.isTest()) of(id)[switch (r.getStatus()) { case SUCCESSFUL -> 0; case FAILED -> 1; case ABORTED -> 2; }]++;
            }

            @Override
            public void executionSkipped(TestIdentifier id, String reason) {
                if (id.isTest()) of(id)[3]++;
            }
        };
        AikenLeg.clearRecords("julc.jsonl");   // #253 r4: a run starts with none; only a clean summary writes them
        LauncherFactory.create().execute(request.build(), summary, counts);
        // #253 V601: the JuLC run's records, which aikenLegM3NativeTest compares with the Aiken build's native run.
        // Fail closed: the observations are counted once, here; the records are exported last, only by a clean summary.
        var observed = AikenLeg.OBSERVED.snapshot();
        var s = summary.getSummary();
        var failures = new ArrayList<String>();
        boolean traces = Boolean.getBoolean("joust.aiken.leg.traces");
        s.getFailures().forEach(f -> failures.add(f.getTestIdentifier().getDisplayName() + ": " + f.getException()));
        FourWay.OVER_BOUND.forEach((c, m) -> System.out.println("[aiken leg m3]   over the bound, evaluated for evaluation only: " + c + " (" + m[0] + ")"));
        assertEquals(traces ? TRACED_OVER_BOUND : Set.of(), FourWay.OVER_BOUND.keySet(), "the JuLC scripts over the reference-script bound");
        FourWay.OVER_BOUND.forEach((c, m) -> assertEquals(m[1], m[0], c + ": the deploy path's exact refusal"));
        System.out.println("[aiken leg m3] build: " + (traces ? "traced (-Pjoust.traces)" : "default") + "; " + s.getTestsSucceededCount()
                + " four-way tests passed, " + s.getTestsFailedCount() + " failed, " + s.getTestsAbortedCount() + " aborted, "
                + s.getTestsSkippedCount() + " skipped");
        perClass.forEach((c, t) -> System.out.println("[aiken leg m3]   " + c + ": " + t[0] + " passed, " + t[1] + " failed, " + t[2]
                + " aborted, " + t[3] + " skipped"));
        var covered = new TreeSet<>(AikenLeg.M3);
        AikenLeg.tally().forEach((c, t) -> {
            if (!AikenLeg.M3.contains(c)) return;
            int[] tr = AikenLeg.M3_TRACED.getOrDefault(c, new int[3]);
            System.out.println("[aiken leg m3]   " + c + ": " + t[0] + " contexts on both validators (" + t[1] + " accepted, " + t[2]
                    + " refused; " + t[3] + " out of ledger order as observed, evaluated as observed); refusals with equal whole trace lists "
                    + tr[0] + " of " + t[2] + " (untraced on both " + tr[2] + "; D12 refuse-more "
                    + AikenLeg.REFUSE_MORE.stream().filter(m -> m.startsWith(c + " ")).count() + ", I8 exceptions "
                    + AikenLeg.UNTRACED.stream().filter(m -> m.startsWith(c + " ")).count() + "), mismatches "
                    + AikenLeg.MISMATCHES.stream().filter(m -> m.startsWith(c + " ")).count());
        });
        // #253 C136: every context the leg skipped, each with its test, position, purpose and reason.
        AikenLeg.M3_UNTRANSLATED.forEach((c, l) -> {
            System.out.println("[aiken leg m3]   " + c + ": " + l.size() + " contexts the leg cannot translate (compared by the native pass only):");
            synchronized (l) {
                l.forEach(x -> System.out.println("[aiken leg m3]     UNTRANSLATED " + c + " " + x));
            }
        });
        failures.forEach(f -> System.out.println("[aiken leg m3]   FAILED " + (f.length() > 1500 ? f.substring(0, 1500) + "..." : f)));
        AikenLeg.MISMATCHES.forEach(m -> System.out.println("[aiken leg m3]   MISMATCH " + m));
        AikenLeg.BROKEN.forEach(b -> System.out.println("[aiken leg m3]   BROKEN " + b));
        System.out.println("[aiken leg m3] observations: " + observed);
        // #253 C180: the skipped contexts are exactly the pinned ones (a lost comparison fails even with coverage left).
        assertEquals(List.of(), AikenLeg.untranslatedProblems(AikenLeg.M3_UNTRANSLATED, AikenLeg.M3_EXPECTED_UNTRANSLATED),
                "the contexts the M3 leg skipped, against the pinned list");
        // #253 C133, C139: the governors the leg renames approvals for are the contracts' declared ones, each for its call:
        // Steward's params.gov for its withdraw (take) and publish (anything) handlers, Keys' Seat guard for Write only.
        assertEquals(List.of(new AikenLeg.ParamsField(new AikenLeg.Selector(2, 0, true), 0), new AikenLeg.ParamsField(new AikenLeg.Selector(3, 0, true), 0)),
                AikenLeg.authorizations("Steward").params(), "Steward: authorized params.gov");
        assertEquals(List.of(), AikenLeg.authorizations("Steward").datumFields());
        assertEquals(List.of(new AikenLeg.DatumField(new AikenLeg.Selector(1, 1, false), 2, 4, 3, 0, 4, 3)), AikenLeg.authorizations("Keys").datumFields(),
                "Keys: Seat.write's guard, field 3 of the Seat (constructor 0, 4 fields) in Keyed_Seat (constructor 2, 4 fields)");
        assertEquals(List.of(), AikenLeg.authorizations("Keys").params());
        // #253 (C143/C194): no observer failed while processing an evaluation.
        assertTrue(observed.sound(), "the JuLC run's observations are not evidence (started, completed, failed): " + observed);
        assertEquals(List.of(), AikenLeg.BROKEN, "observer processing failures (broken runs)");
        for (String c : AikenLeg.M3) {
            if (!Set.of("Steward", "Keys").contains(c)) assertEquals(AikenLeg.Authorizations.NONE, AikenLeg.authorizations(c), c + " declares no authorization");
        }
        AikenLeg.REFUSE_MORE.forEach(m -> System.out.println("[aiken leg m3]   REFUSE-MORE (D12, stated by the test) " + m));
        AikenLeg.UNTRACED.forEach(m -> System.out.println("[aiken leg m3]   I8 EXCEPTION (D12, stated by the test) " + m));
        assertEquals(List.of(), AikenLeg.MISMATCHES, "the Aiken validator disagrees with the JuLC validator");
        // #253, ADR-0026 D10 rule 8 over M3: every edit of each arm's every jointly accepted base (RawBases, F56), on both validators.
        var raw = new TreeMap<String, int[]>();
        AikenLeg.RAW_TALLY.forEach((k, t) -> {
            String c = k.substring(0, k.indexOf('\t'));
            if (!AikenLeg.M3.contains(c)) return;
            int[] r = raw.computeIfAbsent(c, x -> new int[4]);
            for (int i = 0; i < 4; i++) r[i] += t[i];
        });
        raw.forEach((c, r) -> System.out.println("[aiken leg m3]   rule 8 " + c + ": " + r[0] + " edits, " + r[1] + " equal, "
                + r[2] + " accepted by Aiken alone, " + r[3] + " refused by it alone"));
        int[] all = new int[4];
        raw.values().forEach(r -> { for (int i = 0; i < 4; i++) all[i] += r[i]; });
        System.out.println("[aiken leg m3] rule 8: " + all[0] + " edited contexts of " + raw.size() + " contracts, " + all[2]
                + " accepted by Aiken alone, " + all[3] + " refused by it alone in a refuse-more class");
        AikenLeg.RAW_REFUSE_MORE.stream().sorted().forEach(x -> System.out.println("[aiken leg m3]   rule 8 refuse-more: " + x));
        AikenLeg.RAW_I8_EXCEPTIONS.stream().sorted().forEach(x -> System.out.println("[aiken leg m3]   rule 8 I8 exception: " + x));
        AikenLeg.RAW_PROBLEMS.stream().sorted().forEach(x -> System.out.println("[aiken leg m3]   RULE 8 PROBLEM: " + x));
        // #253 C122 (ADR-0026 I8, #245 C85 and r22): the JVM's require key against both validators' refusals, every M3 call
        // the four-way classes and PurposeLegs make, in both builds; the calls refused before any require exactly the pinned.
        System.out.println("[aiken leg m3] I8 against the JVM: " + FourWay.JVM_KEY_CHECKS.get() + " calls refused by a require on the JVM, its"
                + " key traced by the JuLC validator; " + FourWay.JVM_KEY_CHECKS_AIKEN.get() + " of them by the Aiken validator too; "
                + FourWay.JVM_KEY_BEFORE.size() + " refused by both before any require");
        new TreeSet<>(FourWay.JVM_KEY_BEFORE).forEach(x -> System.out.println("[aiken leg m3]   refused before the require: " + x));
        assertEquals(EXPECTED_BEFORE_REQUIRE, new TreeSet<>(FourWay.JVM_KEY_BEFORE_IDS), "I8: the M3 calls refused before any require");
        assertTrue(FourWay.JVM_KEY_CHECKS_AIKEN.get() > 0, "I8: no JVM require key checked on the M3 Aiken validators");
        // #253 r5 C195, C197, V616: rule 8's gate over M3 (rawGate): no problem, no untranslated edit, no acceptance by
        // Aiken alone, every contract edited, and every arm of the descriptions' inventory edited or pinned as excluded.
        if (AikenLeg.RAW) {
            for (String c : AikenLeg.M3) {
                try {
                    AikenLeg.RAW_COVERAGE.inventoryAll(c, java.nio.file.Files.readString(AikenLeg.descriptionFile(c)));
                } catch (java.io.IOException e) {
                    throw new java.io.UncheckedIOException(e);
                }
            }
            RAW_EXCLUDED.forEach(AikenLeg.RAW_COVERAGE::exclude);
            AikenLeg.RAW_COVERAGE.report("[aiken leg m3]", System.out::println);
            AikenLeg.RAW_UNTRANSLATED.forEach(x -> System.out.println("[aiken leg m3]   RAW UNTRANSLATED: " + x));
            AikenLeg.learnedPinLines(AikenLeg.unpairedLeg("m3")).forEach(x -> System.out.println("[aiken leg m3]   RAW LEARNED PIN\t" + x));
            var gate = new java.util.ArrayList<>(rawGate(AikenLeg.RAW_COVERAGE, List.copyOf(AikenLeg.RAW_UNTRANSLATED), AikenLeg.RAW_PROBLEMS.stream().sorted().toList(),
                    all[2], AikenLeg.M3_RAW_CONTRACTS, AikenLeg.M3));
            // #253 r5: the order-dependent edits, on their own line, never rule-8 pairs (one way, pinned per contract and family).
            System.out.println("[aiken leg m3] " + AikenLeg.unpairedSummary());
            AikenLeg.unpairedPinLines(AikenLeg.unpairedLeg("m3")).forEach(x -> System.out.println("[aiken leg m3]   UNPAIRED PIN\t" + x));
            AikenLeg.VACUOUS.forEach((k, n) -> System.out.println("[aiken leg m3]   VACUOUS " + k.replace("\t", " | ") + ": " + n[0]));
            AikenLeg.TWINS.forEach((k, n) -> System.out.println("[aiken leg m3]   RULING B TWIN " + k + ": " + n[0] + " refused alike (" + n[1] + " with equal budgets)"));
            System.out.println("[aiken leg m3] " + AikenLeg.basesSummary(a -> true));
            System.out.println("[aiken leg m3] " + AikenLeg.legSummary("m3"));
            AikenLeg.SPENT_ONLY.forEach((k, n) -> System.out.println("[aiken leg m3]   INNER CONSTRUCTOR " + k.replace("\t", " | ") + ": " + n[0]));
            AikenLeg.RETIRED.forEach((k, n) -> System.out.println("[aiken leg m3]   INNER RETIRED " + k + ": " + n[0] + " alike, " + n[1] + " retagged more"));
            AikenLeg.VALUE_FAMILIES.forEach((k, n) -> System.out.println("[aiken leg m3]   VALUE FAMILY " + k.replace("\t", " | ") + ": " + n[0] + " paired, " + n[1] + " order-dependent"));
            gate.addAll(AikenLeg.unpairedProblems(AikenLeg.unpairedLeg("m3")));
            gate.addAll(AikenLeg.learnedProblems(AikenLeg.unpairedLeg("m3")));
            // #245 r7: the off-ledger bases (LedgerShape.unmintable), compared on verdicts only, pinned per leg and build.
            AikenLeg.offLedgerRows("m3").forEach(r -> System.out.println("[aiken leg m3]   OFF-LEDGER PIN\t" + r));
            new java.util.TreeSet<>(AikenLeg.OFF_LEDGER_REFUSED).forEach(r -> System.out.println("[aiken leg m3]   OFF-LEDGER REFUSED " + r));
            gate.addAll(AikenLeg.offLedgerProblems("m3"));
            // #253 r8 (ADR-0026 r36/r37 rule 8, F61, F63): every evaluated off-ledger context (each edit decided), its Aiken-only
            // refusals and both-refuse trace differences pinned per occurrence; the negative-quantity contexts' count pinned.
            System.out.println("[aiken leg m3] off-ledger contexts: " + AikenLeg.OFF_LEDGER_CONTEXTS.evaluated().values().stream().mapToInt(Integer::intValue).sum()
                    + " evaluated edits over " + AikenLeg.OFF_LEDGER_CONTEXTS.evaluated().size() + " arms, " + AikenLeg.OFF_LEDGER_CONTEXTS.size()
                    + " pinned occurrences; " + AikenLeg.OFF_LEDGER_LEDGER_EDITS.values().stream().mapToInt(Integer::intValue).sum()
                    + " edits of an off-ledger base judged as ledger contexts");
            AikenLeg.offLedgerEditRows("m3").forEach(r -> System.out.println("[aiken leg m3]   OFF-LEDGER CONTEXT PIN\t" + r));
            gate.addAll(AikenLeg.offLedgerEditProblems("m3"));
            System.out.println("[aiken leg m3] negative-quantity contexts: " + AikenLeg.NEGATIVE_QUANTITY.get("m3").size() + " (no base; F63)");
            if (AikenLeg.negativeQuantityProblem("m3") != null) gate.addAll(List.of(AikenLeg.negativeQuantityProblem("m3")));
            // #245 r7 (the coordinator's ruling): every excluded name proved unmintable on both builds, the proofs pinned.
            gate.addAll(AikenLeg.mintProofs("m3", x -> System.out.println("[aiken leg m3]   " + x)));
            gate.forEach(x -> System.out.println("[aiken leg m3]   RULE 8 GATE: " + x));
            assertEquals(List.of(), gate, "rule 8 over M3");
        }
        assertEquals(List.of(), AikenLeg.RAW_PROBLEMS.stream().sorted().toList(), "rule 8 over M3");
        assertEquals(0, all[2], "rule 8 over M3: the Aiken validator accepts an edit the JuLC validator refuses");
        assertEquals(List.of(), failures, "four-way tests with the M3 Aiken leg on");
        assertTrue(s.getTestsSucceededCount() > 0, "no four-way test ran");
        assertEquals(0, s.getTestsAbortedCount(), "four-way tests aborted (an assumption failed): " + perClass.keySet());
        // #253 (m1d C203, from the coordinator): containers count too; a failed or aborted class or container (its tests
        // never started) is not a run. Nothing is explained here: every failure above fails the summary.
        assertEquals(0, s.getContainersFailedCount(), "containers failed");
        assertEquals(0, s.getContainersAbortedCount(), "containers aborted");
        assertEquals(0, s.getTestsSkippedCount(), "four-way tests skipped");
        for (Class<?> c : CLASSES) {
            int[] t = perClass.get(c.getSimpleName());
            assertNotNull(t, c.getSimpleName() + " ran no test");
            assertTrue(t[0] > 0, c.getSimpleName() + ": no test passed");
        }
        // #253 C125, C121: every M3 contract reaches the leg with accepted and refused contexts, and every refusal was
        // compared by its whole trace list.
        for (String c : covered) {
            int[] t = AikenLeg.tally().get(c);
            assertNotNull(t, c + " never reached the M3 Aiken leg");
            assertTrue(t[1] > 0 && t[2] > 0, c + ": accepted and refused contexts on the Aiken leg (" + t[1] + ", " + t[2] + ")");
            int[] tr = AikenLeg.M3_TRACED.get(c);
            assertNotNull(tr, c + ": no refusal compared by trace");
            long more = AikenLeg.REFUSE_MORE.stream().filter(m -> m.startsWith(c + " ")).count();
            long untraced = AikenLeg.UNTRACED.stream().filter(m -> m.startsWith(c + " ")).count();
            assertEquals(t[2], tr[0] + more + untraced, c + ": every refusal compared by its whole trace list (or in a stated D12 class)");
        }
        // ADR-0026 D7: per arm, each figure's maximum over the accepted contexts, on both validators.
        System.out.println("[aiken leg m3] budgets (" + (traces ? "traced" : "default") + " build; per arm, each figure's maximum over the accepted contexts):");
        System.out.println("[aiken leg m3] | arm | JuLC CPU | Aiken CPU | ratio | JuLC mem | Aiken mem | ratio |");
        new TreeMap<>(AikenLeg.M3_BUDGETS).forEach((arm, b) -> System.out.printf("[aiken leg m3] | %s | %,d | %,d | %.2f | %,d | %,d | %.2f |%n",
                arm, b[0], b[1], (double) b[1] / b[0], b[2], b[3], (double) b[3] / b[2]));
        // #253 r4 (V601): the JuLC run's records, which aikenLegM3NativeTest pairs, exported last: only after every check
        // above passed, and only when the observations and every test and container outcome are clean (exportRecords).
        if (AikenLeg.RECORDS != null) {
            var export = AikenLeg.writeRecords("julc.jsonl", s);
            assertTrue(export.written(), "the JuLC run's records not exported: " + export.problems());
        }
    }

    /**
     * #253 r5 C195, C197, V616: rule 8's gate over M3, every problem: a raw problem; an edit left untranslated (skipped
     * before either validator evaluated it: its comparison is lost from the totals); an edit only the Aiken validator
     * accepts; a contract not edited; and the arm inventory's ({@link org.julclang.state.testkit.RawCoverage#problems}:
     * every arm of the descriptions edited or pinned in {@link #RAW_EXCLUDED}, no stale exclusion, every required list
     * edited under every arm kind).
     */
    static List<String> rawGate(org.julclang.state.testkit.RawCoverage coverage, List<org.julclang.state.testkit.Untranslated.Skip> untranslated,
                                List<String> problems, int acceptedAlone, Set<String> edited, Set<String> contracts) {
        var out = new java.util.ArrayList<String>(problems);
        untranslated.forEach(x -> out.add("a raw edit left untranslated (never evaluated): " + x));
        if (acceptedAlone != 0) out.add(acceptedAlone + " edits accepted by the Aiken validator alone");
        var missing = new TreeSet<>(contracts);
        missing.removeAll(edited);
        missing.forEach(c -> out.add("no edited context for the contract " + c));
        out.addAll(coverage.problems());
        if (coverage.expectedArms() == 0) out.add("no arm in the inventory");
        return out;
    }

    /**
     * #253 r5 C197, V616: the arms of the M3 descriptions no accepted context can exist for, each with why. Every other arm
     * of {@link org.julclang.state.testkit.RawCoverage#allArms} must be edited; an exclusion that is edited fails as stale.
     */
    // #253 r5 (ruling C, withdrawn): BurnInstance on the contracts with no destroy (Registry, StakedDesk, StakedMint) is
    // edited, not excluded: rule 8 edits per script evaluation, and the MINT script accepts a burn of the instance
    // (JscV2M3IntentLegTest#burnTheInstance).
    static final java.util.Map<String, String> RAW_EXCLUDED = java.util.Map.ofEntries();

    /**
     * Bytes of a deployed script as the runtime measures it (#262 C320): the hand-off file's {@code cborHex} decoded, the
     * double CBOR byte string StateContractHandle and the attach check ({@code ScriptHandOff.deployedBytes}) count, 6 bytes
     * over the flat program at these sizes. The ledger's transaction envelope around a reference script is not counted.
     */
    static int deployed(String cborHex) {
        return HexFormat.of().parseHex(cborHex).length;
    }

    /**
     * ADR-0026 D7, I9: both backends' script sizes for the M3 contracts, unapplied, from the two builds' hand-off files
     * (examples/dsl's JuLC build and examples:dsl-aiken-m3's Aiken build, read by path). A default build's Aiken script must
     * fit the runtime's 15,000-byte bound, less 1,000 bytes of room for applied params when the contract has params (as
     * AikenDslCorpusTest holds the processor's corpus); a traced build is reported, not bounded.
     */
    @Test
    void sizesOnBothBackends() throws Exception {
        assumeTrue(AikenLeg.onM3(), "run by aikenLegM3Test (joust.aiken.leg.m3classes)");
        boolean traces = Boolean.getBoolean("joust.aiken.leg.traces");
        Path aiken = Path.of(AikenLeg.M3_CLASSES), julc = Path.of("../examples/dsl/build/classes/java/main");
        var json = new ObjectMapper();
        var over = new ArrayList<String>();
        System.out.println("[aiken size m3] " + (traces ? "traced" : "default") + " builds, unapplied (bytes):");
        System.out.println("[aiken size m3] | contract | params | JuLC | Aiken | Aiken / JuLC | bound |");
        for (String c : new TreeSet<>(AikenLeg.M3)) {
            String rel = "META-INF/plutus/org/julclang/state/examples/dsl/" + c + "Validator.plutus.json";
            int a = deployed(json.readTree(Files.readString(aiken.resolve(rel))).get("cborHex").asText());
            int j = deployed(json.readTree(Files.readString(julc.resolve(rel))).get("cborHex").asText());
            var xj = json.readTree(Files.readString(aiken.resolve("META-INF/joust/org.julclang.state.examples.dsl." + c + ".json"))).path("x-joust");
            boolean params = xj.has("params") && !xj.get("params").isNull();
            int bound = 15_000 - (params ? 1_000 : 0);
            System.out.printf("[aiken size m3] | %s | %s | %,d | %,d | %.2f | %,d |%n", c, params ? "yes" : "no", j, a, (double) a / j, bound);
            if (!traces && a > bound) over.add(c + ": " + a + " bytes, over " + bound);
        }
        assertEquals(List.of(), over, "default Aiken builds over their bound");
    }
}
