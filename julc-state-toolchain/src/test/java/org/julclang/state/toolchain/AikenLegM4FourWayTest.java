package org.julclang.state.toolchain;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.MethodOrderer;
import org.junit.jupiter.api.Order;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestMethodOrder;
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
import java.util.List;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;
import static org.junit.jupiter.api.Assumptions.assumeTrue;
import static org.junit.platform.engine.discovery.DiscoverySelectors.selectClass;

/**
 * ADR-0026 M4b: the four- and five-way tests of the M4 contracts (BigMap state, the .jsc library Shop imports), run with
 * the Aiken leg on, as {@link AikenLegM3FourWayTest} runs M3's: the task {@code aikenLegM4Test} sets
 * {@code joust.aiken.leg.m4classes} to examples:dsl-aiken-m4's classes, so {@link AikenLeg#M3} is {@link AikenLeg#M4} in its
 * JVM. Every context the validator leg evaluates for an M4 contract is also evaluated on its Aiken validator (the
 * MapVerifier's claims renamed to the Aiken policy, {@link AikenLeg#mapClaims}): equal verdicts, and on every refusal by
 * both equal whole trace lists, with no D12 or I8 exception. The task then runs {@link AikenLegM4NativeTest}.
 */
@TestMethodOrder(MethodOrderer.OrderAnnotation.class)
class AikenLegM4FourWayTest {

    /** The test classes that build the M4 contracts of examples/dsl, with the attack suites of those that have one. */
    static final List<Class<?>> CLASSES = List.of(JscV2M4PointsFourWayTest.class, JscV2M1aFourWayTest.class, JscV2M1cFourWayTest.class,
            JscV2M3a2FourWayTest.class, JscV2M3a3FourWayTest.class, JscV2M3MatrixTest.class, JscV2LibraryFiveWayTest.class,
            JscV2M2cFourWayTest.class, JscV2M3a2AttackTest.class, JscV2M3a3AttackTest.class, JscV2M4BurnLegTest.class,
            // #262 r12: the vectors the M4 mutation run's groups are killed on (ADR-0026 D10 on M4).
            JscV2M4KillVectorsTest.class,
            // #262 r13 C403 (TEST ONLY): the M4 probe's scenarios (examples:dsl-aiken-m4's Drawers).
            JscV2M4ProbeFourWayTest.class);

    /** Whether the four-way run below ran (rule 8's results are its by-products). */
    static volatile boolean ran;

    // A nested launcher, as AikenLegFourWayTest's: 205 s on CI under JuLC 0.1.0-pre22, and JuLC 0.1.0-pre24 (default
    // COMPACT) compiles about 2x slower, so it gets its own limit instead of the 10-minute default.
    @Test
    @Order(1)
    @Timeout(value = 30, unit = TimeUnit.MINUTES)
    void theFourWayVectorsOfTheM4ContractsAgreeWithTheAikenValidators() {
        if (Boolean.getBoolean("joust.aiken.required")) assertTrue(AikenLeg.onM4() && AikenLeg.onM3(), "-Pjoust.aiken.required: the M4 Aiken leg must run");
        assumeTrue(AikenLeg.onM4() && AikenLeg.onM3(), "the M4 Aiken leg runs in aikenLegM4Test (joust.aiken.leg.m4classes)");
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
        AikenLeg.clearRecords("julc.jsonl");
        LauncherFactory.create().execute(request.build(), summary, counts);
        ran = true;
        var observed = AikenLeg.OBSERVED.snapshot();
        var s = summary.getSummary();
        var failures = new ArrayList<String>();
        boolean traces = Boolean.getBoolean("joust.aiken.leg.traces");
        s.getFailures().forEach(f -> failures.add(f.getTestIdentifier().getDisplayName() + ": " + f.getException()));
        FourWay.OVER_BOUND.forEach((c, m) -> System.out.println("[aiken leg m4]   over the bound, evaluated for evaluation only: " + c + " (" + m[0] + ")"));
        System.out.println("[aiken leg m4] build: " + (traces ? "traced (-Pjoust.traces)" : "default") + "; " + s.getTestsSucceededCount()
                + " four-way tests passed, " + s.getTestsFailedCount() + " failed, " + s.getTestsAbortedCount() + " aborted, "
                + s.getTestsSkippedCount() + " skipped");
        perClass.forEach((c, t) -> System.out.println("[aiken leg m4]   " + c + ": " + t[0] + " passed, " + t[1] + " failed, " + t[2]
                + " aborted, " + t[3] + " skipped"));
        AikenLeg.tally().forEach((c, t) -> {
            if (!AikenLeg.M4.contains(c)) return;
            int[] tr = AikenLeg.M3_TRACED.getOrDefault(c, new int[3]);
            System.out.println("[aiken leg m4]   " + c + ": " + t[0] + " contexts on both validators (" + t[1] + " accepted, " + t[2]
                    + " refused; " + t[3] + " out of ledger order as observed, evaluated as observed); refusals with equal whole trace lists "
                    + tr[0] + " of " + t[2] + " (untraced on both " + tr[2] + "), mismatches "
                    + AikenLeg.MISMATCHES.stream().filter(m -> m.startsWith(c + " ")).count());
        });
        AikenLeg.M3_UNTRANSLATED.forEach((c, l) -> {
            synchronized (l) {
                l.forEach(x -> System.out.println("[aiken leg m4]     UNTRANSLATED " + c + " " + x));
            }
        });
        AikenLeg.RAW_UNTRANSLATED.forEach(x -> System.out.println("[aiken leg m4]     RAW UNTRANSLATED " + x));
        failures.forEach(f -> System.out.println("[aiken leg m4]   FAILED " + (f.length() > 1500 ? f.substring(0, 1500) + "..." : f)));
        AikenLeg.MISMATCHES.forEach(m -> System.out.println("[aiken leg m4]   MISMATCH " + m));
        AikenLeg.BROKEN.forEach(b -> System.out.println("[aiken leg m4]   BROKEN " + b));
        System.out.println("[aiken leg m4] observations: " + observed);
        // The JuLC scripts over the reference-script bound, applied for evaluation only (AikenLegM3FourWayTest.TRACED_OVER_BOUND:
        // Mix, an M3 contract JscV2M3MatrixTest builds beside MapInbox and MapVotes, until JuLC 0.1.0-pre24's COMPACT
        // scripts; none since); each refused by the deploy path with the exact message for its size. No M4 contract.
        assertEquals(traces ? AikenLegM3FourWayTest.TRACED_OVER_BOUND : Set.of(), FourWay.OVER_BOUND.keySet(),
                "the JuLC scripts over the reference-script bound");
        FourWay.OVER_BOUND.forEach((c, m) -> assertEquals(m[1], m[0], c + ": the deploy path's exact refusal"));
        // No skipped context.
        assertEquals(List.of(), AikenLeg.M3_EXPECTED_UNTRANSLATED, "M4 expects no skipped context");
        assertEquals(List.of(), AikenLeg.untranslatedProblems(AikenLeg.M3_UNTRANSLATED, AikenLeg.M3_EXPECTED_UNTRANSLATED),
                "the contexts the M4 leg skipped (none)");
        assertEquals(List.of(), AikenLeg.RAW_UNTRANSLATED.stream().filter(x -> AikenLeg.M4.contains(x.contract())).toList(),
                "the raw edits the M4 leg skipped as untranslated (none)");
        assertTrue(observed.sound(), "the JuLC run's observations are not evidence (started, completed, failed): " + observed);
        assertEquals(List.of(), AikenLeg.BROKEN, "observer processing failures (broken runs)");
        for (String c : AikenLeg.M4) assertEquals(AikenLeg.Authorizations.NONE, AikenLeg.authorizations(c), c + " declares no authorization");
        // M4 takes no D12 or I8 exception: every refusal by both is compared by its whole trace list.
        assertEquals(List.of(), AikenLeg.REFUSE_MORE, "D12 refuse-more on the M4 leg");
        assertEquals(List.of(), AikenLeg.UNTRACED, "I8 exceptions on the M4 leg");
        assertEquals(List.of(), AikenLeg.MISMATCHES, "the Aiken validator disagrees with the JuLC validator");
        assertEquals(List.of(), failures, "four-way tests with the M4 Aiken leg on");
        assertTrue(s.getTestsSucceededCount() > 0, "no four-way test ran");
        assertEquals(0, s.getTestsAbortedCount(), "four-way tests aborted (an assumption failed): " + perClass.keySet());
        assertEquals(0, s.getContainersFailedCount(), "containers failed");
        assertEquals(0, s.getContainersAbortedCount(), "containers aborted");
        assertEquals(0, s.getTestsSkippedCount(), "four-way tests skipped");
        for (Class<?> c : CLASSES) {
            int[] t = perClass.get(c.getSimpleName());
            assertNotNull(t, c.getSimpleName() + " ran no test");
            assertTrue(t[0] > 0, c.getSimpleName() + ": no test passed");
        }
        // Every M4 contract reaches the leg with accepted and refused contexts, every refusal compared by its trace list.
        for (String c : new TreeSet<>(AikenLeg.M4)) {
            int[] t = AikenLeg.tally().get(c);
            assertNotNull(t, c + " never reached the M4 Aiken leg");
            assertTrue(t[1] > 0 && t[2] > 0, c + ": accepted and refused contexts on the Aiken leg (" + t[1] + ", " + t[2] + ")");
            int[] tr = AikenLeg.M3_TRACED.get(c);
            assertNotNull(tr, c + ": no refusal compared by trace");
            assertEquals(t[2], tr[0], c + ": every refusal compared by its whole trace list");
        }
        System.out.println("[aiken leg m4] budgets (" + (traces ? "traced" : "default") + " build; per arm, each figure's maximum over the accepted contexts):");
        System.out.println("[aiken leg m4] | arm | JuLC CPU | Aiken CPU | ratio | JuLC mem | Aiken mem | ratio |");
        new TreeMap<>(AikenLeg.M3_BUDGETS).forEach((arm, b) -> System.out.printf("[aiken leg m4] | %s | %,d | %,d | %.2f | %,d | %,d | %.2f |%n",
                arm, b[0], b[1], (double) b[1] / b[0], b[2], b[3], (double) b[3] / b[2]));
        if (AikenLeg.RECORDS != null) {
            var export = AikenLeg.writeRecords("julc.jsonl", s);
            assertTrue(export.written(), "the JuLC run's records not exported: " + export.problems());
        }
    }

    /**
     * ADR-0026 D10 rule 8 over M4 (F42 on ADR r26; r34 since #262 r3): every distinct context of each M4 arm both validators
     * accept is a base (RawBases), edited (RawContexts, RawContextsExtra, and RawContextsMaps inside the map verifier's
     * {@code MapClaims}: the claims, the read and write proofs and their entries, before and after the match, and the claim
     * edits, {@link AikenLeg#rawM4Variants}), each pair a structural translation (RawTranslation: paired, vacuous, or
     * order-dependent and pinned per leg, contract and family in {@code aiken-unpaired.tsv}; none untranslated), and both
     * validators evaluate every pair ({@link org.julclang.state.testkit.RawVerdict}). The Aiken validator never accepts what
     * the JuLC one refuses; otherwise the verdicts and complete trace lists are equal, but in D12's refuse-more classes at
     * their entry (reported). Every M4 contract is edited, and every one with a BigMap inside its claims.
     */
    @Test
    @Order(2)
    void rule8_rawEdits_includingInsideTheMapClaimsRedeemer_agreeOnEveryM4Arm() {
        assumeTrue(ran && AikenLeg.onM4(), "after the four-way run of aikenLegM4Test");
        assertTrue(AikenLeg.RAW, "rule 8 is on (joust.aiken.leg.raw)");
        var perContract = new TreeMap<String, int[]>();
        AikenLeg.RAW_TALLY.forEach((k, t) -> {
            String c = k.substring(0, k.indexOf('\t'));
            if (!AikenLeg.M4.contains(c)) return;
            System.out.println("[aiken leg m4] rule 8: " + c + " / " + k.substring(k.indexOf('\t') + 1) + ": " + t[0] + " edits, " + t[1]
                    + " equal verdicts, " + t[2] + " Aiken alone accepts, " + t[3] + " Aiken alone refuses");
            int[] p = perContract.computeIfAbsent(c, x -> new int[3]);
            p[0] += t[0];
            if (k.endsWith("\t" + org.julclang.state.testkit.RawContextsMaps.LIST)) p[1] += t[0];
            p[2] += t[3];
        });
        AikenLeg.RAW_REFUSE_MORE.stream().sorted().forEach(x -> System.out.println("[aiken leg m4]   RAW REFUSE-MORE (D12): " + x));
        AikenLeg.RAW_PROBLEMS.stream().sorted().forEach(x -> System.out.println("[aiken leg m4]   RAW PROBLEM: " + x));
        // Both refuse, the Aiken validator earlier (untraced, at a datum D12 lets it decode at entry): an I8 exception.
        var earlier = AikenLeg.RAW_I8_EXCEPTIONS.stream().filter(x -> AikenLeg.M4.contains(x.split(" ")[0])).sorted().toList();
        earlier.forEach(x -> System.out.println("[aiken leg m4]   RAW BOTH REFUSE, AIKEN EARLIER (D12): " + x));
        System.out.println("[aiken leg m4] rule 8: " + earlier.size() + " edits both refuse, the Aiken validator untraced at"
                + " entry (D12 class 1/2 or 2)");
        // #262 V1005, r3 (after #253's merge): the exact set of both-refuse earlier refusals. The default build has none. The
        // traced build has exactly the crossed case of D12 class 2 (#253 r5) on the carried family: the spent state's inner
        // constructor retagged in the spent input and the equal continuing output (RawContextsExtra.spentAndContinuingRetagged,
        // "inputs 0: resolved datum inner constructor N"), which Aiken's typed decode refuses at entry, untraced, and JuLC
        // refuses later at the arm's own `continues` check. The spent-only family ("(the spent input only)", C319) stays
        // refuse-more in both builds: JuLC decodes the spent state lazily and accepts it. Pinned per arm, with JuLC's check,
        // for constructors 1 to 5, nothing else.
        boolean traced = Boolean.getBoolean("joust.aiken.leg.traces");
        var crossed = new java.util.TreeSet<String>();
        var outside = new ArrayList<String>();
        var crossedCase = java.util.regex.Pattern.compile("(\\S+ SPEND #\\d+) \\[inputs: inputs 0: resolved datum inner constructor ([1-5])\\] \\(a crossed case of D12 class 2:"
                + " the inner constructor of the own state \\(the spent input, carried into the continuing output\\); Aiken null, JuLC (\\S+: continues)\\)");
        for (String x : earlier) {
            var m = crossedCase.matcher(x);
            if (m.matches()) crossed.add(m.group(1) + " | " + m.group(2) + " | " + m.group(3));
            else outside.add(x);
        }
        assertEquals(List.of(), outside, "the both-refuse earlier refusals outside the carried family's crossed case (" + (traced ? "traced" : "default") + " build)");
        var expectedCrossed = new java.util.TreeSet<String>();
        if (traced) {
            java.util.Map.of("Armory SPEND #0", "SetOpen", "Ledger SPEND #2", "SetLimit", "Ledger SPEND #4", "Transfer", "Points SPEND #2", "Give",
                    "Shelf SPEND #1", "Remove", "Shop SPEND #0", "SetTier", "Token SPEND #1", "Transfer").forEach((arm, check) -> {
                for (int n = 1; n <= 5; n++) expectedCrossed.add(arm + " | " + n + " | " + check + ": continues");
            });
        }
        assertEquals(expectedCrossed, crossed, "the carried family's crossed cases (" + (traced ? "traced" : "default") + " build)");
        // #262 V1012 (Fable r3): the crossed case of D12 class 2 evaluated on every arm with a well-typed control: the spent
        // state under constructor 1 (the spent input alone) with the arm's wrong continuing state (AikenLeg.crossed). Traced:
        // Aiken refuses untraced, JuLC at a named check of the arm, an I8 exception; default: both refuse untraced. The exact set is
        // pinned per build in aiken-m4-crossed.tsv.
        String leg = AikenLeg.unpairedLeg("m4");
        var crossedActual = new TreeSet<String>();
        var crossedBad = new ArrayList<String>();
        AikenLeg.RAW_CROSSED.forEach((what, outcome) -> {
            if (!AikenLeg.M4.contains(what.split(" ")[0])) return;
            crossedActual.add(leg + "\t" + what + "\t" + outcome);
            boolean ok = traced ? outcome.matches("I8_EXCEPTION; JuLC refuses \\[.+\\]; Aiken refuses \\[\\]")
                    : outcome.equals("AGREE; JuLC refuses []; Aiken refuses []");
            if (!ok) crossedBad.add(what + ": " + outcome);
        });
        crossedActual.forEach(x -> System.out.println("[aiken leg m4]   CROSSED PIN\t" + x));
        System.out.println("[aiken leg m4] rule 8 crossed class 2 (V1012): " + crossedActual.size() + " evaluations over "
                + crossedActual.stream().map(x -> x.split("\t")[1].replaceAll(" \\[.*", "")).distinct().count() + " arms; F70 labels on the"
                + " crossed contexts: " + AikenLeg.CROSSED_LABELS[0].get() + " held, " + AikenLeg.CROSSED_LABELS[1].get() + " failed");
        // #262 r9: every relabelled twin of the crossed case had its label checked on the crossed context (none failed).
        assertEquals(0, AikenLeg.CROSSED_LABELS[1].get(), "the crossed contexts' F70 labels (RawInner.labelProblem)");
        assertEquals(crossedActual.stream().filter(x -> org.julclang.state.testkit.RawInner.INNER.matcher(x.split("\t")[1].replaceAll("^\\S+ \\S+ \\S+ \\[", "")
                .replace(" + the wrong continuing state]", "")).matches()).count(), (long) AikenLeg.CROSSED_LABELS[0].get(),
                "an F70 label check per crossed inner-constructor twin");
        assertEquals(List.of(), crossedBad, "the crossed class 2 cases: " + (traced ? "an I8 exception each (Aiken untraced, JuLC at a named check of the arm)" : "refused by both untraced"));
        var crossedPinned = new TreeSet<String>();
        try (var in = AikenLegM4FourWayTest.class.getResourceAsStream("/aiken-m4-crossed.tsv")) {
            if (in != null) {
                for (String line : new String(in.readAllBytes(), java.nio.charset.StandardCharsets.UTF_8).split("\n")) {
                    if (!line.isBlank() && !line.startsWith("#") && line.startsWith(leg + "\t")) crossedPinned.add(line);
                }
            }
        } catch (java.io.IOException e) {
            throw new java.io.UncheckedIOException(e);
        }
        assertFalse(crossedActual.isEmpty(), "the crossed class 2 cases are evaluated");
        assertEquals(crossedPinned, crossedActual, "the crossed class 2 cases (aiken-m4-crossed.tsv, leg " + leg + ")");
        AikenLeg.RAW_EARLIER_CONTROL.forEach((arm, r) -> System.out.println("[aiken leg m4] rule 8 D12 datum control: " + arm + ": " + r));
        assertTrue(AikenLeg.RAW_EARLIER_CONTROL.keySet().containsAll(Set.of("Armory SPEND #0", "Shop SPEND #0")), AikenLeg.RAW_EARLIER_CONTROL.keySet().toString());
        var badControls = new ArrayList<String>();
        AikenLeg.RAW_EARLIER_CONTROL.forEach((arm, r) -> {
            if (r.size() == 1) return;   // no output with an integer field to make wrong: reported above
            if (!r.get(0).equals("false") || !r.get(2).equals("false") || !r.get(1).equals(r.get(3))) badControls.add(arm + ": " + r);
        });
        assertEquals(List.of(), badControls, "the well-typed controls: refused by both, equal trace lists");
        for (String arm : List.of("Armory SPEND #0", "Shop SPEND #0")) {
            String check = arm.startsWith("Armory") ? "SetOpen: continues" : "SetTier: continues";
            assertEquals(List.of("false", traced ? "[" + check + "]" : "[]", "false", traced ? "[" + check + "]" : "[]"),
                    AikenLeg.RAW_EARLIER_CONTROL.get(arm), arm + ": the well-typed control");
        }
        System.out.println("[aiken leg m4] rule 8 pairs (V1007, C325): " + AikenLeg.RAW_COMMUTE[0].get() + " paired edits on a pure renaming, "
                + AikenLeg.RAW_COMMUTE[1].get() + " on a re-sorted translation; each a structural translation of the other (RawTranslation)");
        assertTrue(AikenLeg.RAW_COMMUTE[0].get() > 0, "edits paired on a pure renaming");
        // #262 r3 (ADR r34 F54-F59 over M4): every base, the unpaired set pinned, nothing untranslated, the vacuous edits counted.
        System.out.println("[aiken leg m4] " + AikenLeg.unpairedSummary());
        AikenLeg.unpairedPinLines(AikenLeg.unpairedLeg("m4")).forEach(x -> System.out.println("[aiken leg m4]   UNPAIRED PIN\t" + x));
        AikenLeg.VACUOUS.forEach((k, n) -> System.out.println("[aiken leg m4]   VACUOUS " + k.replace("\t", " | ") + ": " + n[0]));
        AikenLeg.TWINS.forEach((k, n) -> System.out.println("[aiken leg m4]   RULING B TWIN " + k + ": " + n[0] + " refused alike (" + n[1] + " with equal budgets)"));
        System.out.println("[aiken leg m4] " + AikenLeg.basesSummary(a -> AikenLeg.M4.contains(a.split(" ")[0])));
        System.out.println("[aiken leg m4] " + AikenLeg.legSummary("m4"));
        var unpaired = AikenLeg.unpairedProblems(AikenLeg.unpairedLeg("m4"));
        unpaired.forEach(x -> System.out.println("[aiken leg m4]   UNPAIRED PROBLEM: " + x));
        // #262 r4 (after #253 r7's merge): the M3 leg's pins over M4 as well. The learned renamings (aiken-learned.tsv); the
        // off-ledger bases (LedgerShape.unmintable), compared on verdicts only, pinned per leg and build (aiken-offledger.tsv);
        // every name an off-ledger base excludes proved unmintable on both builds (MintProof), the proofs pinned.
        AikenLeg.learnedPinLines(AikenLeg.unpairedLeg("m4")).forEach(x -> System.out.println("[aiken leg m4]   RAW LEARNED PIN\t" + x));
        AikenLeg.offLedgerRows("m4").forEach(r -> System.out.println("[aiken leg m4]   OFF-LEDGER PIN\t" + r));
        new TreeSet<>(AikenLeg.OFF_LEDGER_REFUSED).forEach(r -> System.out.println("[aiken leg m4]   OFF-LEDGER REFUSED " + r));
        // #262 r4: the write-of-nothing family per arm after its guard (AikenMapClaimEdits: only a write that changes its entry).
        AikenLeg.mapWriteLines().forEach(x -> System.out.println("[aiken leg m4]   MAP WRITE " + x));
        var pins = new ArrayList<String>(AikenLeg.learnedProblems(AikenLeg.unpairedLeg("m4")));
        pins.addAll(AikenLeg.mapWriteProblems());
        pins.addAll(AikenLeg.offLedgerProblems("m4"));
        // #262 r9 (after #253 r8's merge, F61): as the M3 leg, every evaluated off-ledger context of M4 (an edit that brings a
        // reason), its Aiken-only refusals and both-refuse trace differences pinned per occurrence (aiken-offledger-edits.tsv).
        AikenLeg.OFF_LEDGER_WHY.forEach((k, n) -> System.out.println("[aiken leg m4]   OFF-LEDGER WHY " + k + ": " + n[0]));
        new TreeSet<>(AikenLeg.OFF_LEDGER_CONTEXTS.evaluated().keySet()).forEach(k -> System.out.println("[aiken leg m4]   OFF-LEDGER ARM " + k + ": "
                + AikenLeg.OFF_LEDGER_CONTEXTS.evaluated().get(k)));
        pins.addAll(AikenLeg.offLedgerContextGate("m4", "[aiken leg m4]", System.out::println));
        pins.addAll(AikenLeg.mintProofs("m4", x -> System.out.println("[aiken leg m4]   " + x)));
        pins.forEach(x -> System.out.println("[aiken leg m4]   RULE 8 GATE: " + x));
        assertEquals(List.of(), unpaired, "rule 8 over M4: the unpaired set (aiken-unpaired.tsv, leg " + AikenLeg.unpairedLeg("m4") + ")");
        assertEquals(List.of(), pins, "rule 8 over M4: the learned renamings, the off-ledger bases and their mint proofs (as pinned)");
        assertEquals(List.of(), List.copyOf(AikenLeg.RAW_UNTRANSLATED), "rule 8 over M4: no edit left untranslated");
        int edits = perContract.values().stream().mapToInt(t -> t[0]).sum(), claims = perContract.values().stream().mapToInt(t -> t[1]).sum();
        System.out.println("[aiken leg m4] rule 8: " + edits + " edited contexts over " + AikenLeg.RAW_DONE.size() + " arms, " + claims
                + " of them inside MapClaims; " + AikenLeg.RAW_REFUSE_MORE.size() + " in a D12 refuse-more class; " + AikenLeg.RAW_PROBLEMS.size()
                + " problems");
        // #262 C307: every refusal by both compared by its whole trace list (no D12 or I8 exception on M4).
        AikenLeg.RAW_TRACED.forEach((c, t) -> {
            if (AikenLeg.M4.contains(c)) System.out.println("[aiken leg m4] rule 8: " + c + ": " + t[0] + " edits refused by both with equal whole"
                    + " trace lists (" + t[1] + " untraced on both)");
        });
        // D12 refuse-more, only at its positions on the evaluated arm (AikenLeg.refuseMoreClass, the testkit's exact-position
        // classifier, #262 C317): class 1/2, the reference input a read of the arm resolves to (the read instance's address and
        // token), decoded at entry, untraced; class 2, the own input (or an M3 position: the shared state, a creation's
        // instance state, a move's destination, an intent of the batched instance, ...), decoded at entry, untraced; class 3,
        // a deposit claim's `by` in the arm's output registry; class 4, the script info's argument or this voter's action
        // ids. Counted per class.
        var classes = new TreeMap<String, Integer>();
        for (String r : AikenLeg.RAW_REFUSE_MORE) {
            if (!AikenLeg.M4.contains(r.split(" ")[0])) continue;
            String k = r.substring(r.lastIndexOf("(D12 class") + 1, r.length() - 1);
            classes.merge(k, 1, Integer::sum);
        }
        classes.forEach((k, n) -> System.out.println("[aiken leg m4] rule 8 refuse-more: " + n + " edits in " + k));
        assertTrue(classes.keySet().stream().allMatch(k -> k.startsWith("D12 class 1/2: a read state decoded at entry")
                || k.startsWith("D12 class 2: ") || k.startsWith("D12 class 3: ") || k.startsWith("D12 class 4")), classes.toString());
        // The "a first input with ..." family (RawContextsExtra) on every edited arm, with both verdicts.
        new TreeMap<>(AikenLeg.RAW_FIRST_INPUT).forEach((arm, l) -> {
            if (AikenLeg.M4.contains(arm.split(" ")[0])) System.out.println("[aiken leg m4] rule 8 first-input family: " + arm + ": " + l);
        });
        for (String arm : AikenLeg.RAW_DONE) {
            if (!AikenLeg.M4.contains(arm.split(" ")[0])) continue;
            var l = AikenLeg.RAW_FIRST_INPUT.get(arm);
            // The three of #244 r3 (C14) and, since #253's merge, m3c's malformed copies of the first input (its resolved
            // output, its fields, the second input's): each with both verdicts.
            assertTrue(l != null && l.stream().anyMatch(x -> x.endsWith(" a first input with its out-ref only"))
                    && l.stream().anyMatch(x -> x.endsWith(" a first input whose resolved output is the integer -7"))
                    && l.stream().anyMatch(x -> x.endsWith(" a first input whose resolved output is Constr 87 []"))
                    && l.stream().allMatch(x -> x.matches("J[+-]A[+-] a first input .*")), arm + ": the first-input family ran (" + l + ")");
        }
        // #262 C308, C329: coverage against the complete arm inventory each M4 contract's description gives (independently
        // of the run; RawCoverage.inventoryAll, as M3's leg since ADR r34: every redeemer constructor, BurnInstance on the
        // contracts with no destroy (JscV2M4BurnLegTest) included, an arm whose redeemer is Unit resolved to its single
        // handler): every arm edited or excluded with a reason (RAW_EXCLUDED: none), every applicable list edited under every
        // arm kind.
        for (String c : new TreeSet<>(AikenLeg.M4)) {
            try {
                AikenLeg.RAW_COVERAGE.inventoryAll(c, Files.readString(AikenLeg.descriptionFile(c)));
            } catch (java.io.IOException e) {
                throw new java.io.UncheckedIOException(e);
            }
        }
        RAW_EXCLUDED.forEach(AikenLeg.RAW_COVERAGE::exclude);
        AikenLeg.RAW_COVERAGE.report("[aiken leg m4]", System.out::println);
        var coverage = AikenLeg.RAW_COVERAGE.problems();
        coverage.forEach(x -> System.out.println("[aiken leg m4]   RAW COVERAGE: " + x));
        assertEquals(List.of(), coverage, "ADR-0026 D10 rule 8 over M4 (coverage per arm and arm kind, against the inventory)");
        // #262 C329: the complete inventory of the eleven M4 descriptions is 64 arms (61 before C329, without BurnInstance on
        // Bounds, MapInbox and MapVotes), none excluded; #262 r13: 68 with the probe Drawers' four (CreateInstance,
        // BurnInstance, Open; Close).
        assertEquals(68, AikenLeg.RAW_COVERAGE.expectedArms(), "rule 8 over M4: the complete arm inventory of the M4 descriptions");
        assertEquals(AikenLeg.RAW_COVERAGE.expectedArms(), (int) AikenLeg.RAW_DONE.stream().filter(a -> AikenLeg.M4.contains(a.split(" ")[0])).count(),
                "rule 8 over M4: the edited arms are the inventory's");
        assertEquals(List.of(), AikenLeg.RAW_PROBLEMS.stream().sorted().toList(), "ADR-0026 D10 rule 8 (raw-context differential) over M4");
        for (String c : new TreeSet<>(AikenLeg.M4)) {
            int[] t = perContract.get(c);
            assertNotNull(t, c + ": no arm edited by rule 8");
            if (!c.equals("Shop")) assertTrue(t[1] > 0, c + " has a BigMap: rule 8 edits inside its MapClaims");
        }
    }

    /**
     * #262 C329: the arms of the M4 descriptions' complete inventory ({@link org.julclang.state.testkit.RawCoverage#allArms})
     * no accepted script evaluation can exist for, each with why. None: every M4 arm, BurnInstance on Bounds, MapInbox and
     * MapVotes included ({@link JscV2M4BurnLegTest}), is edited. An exclusion that is edited fails as stale.
     */
    static final java.util.Map<String, String> RAW_EXCLUDED = java.util.Map.of();

    /**
     * ADR-0026 D7, I9 (and the coordinator's M4 rule): both backends' script sizes for the M4 contracts, as deployed in a
     * reference script as the runtime measures it (the hand-off file's double CBOR byte string, {@link AikenLegM3FourWayTest#deployed}), unapplied, from
     * the two builds' hand-off files. A default build's Aiken script must fit the runtime's 15,000-byte reference-script
     * bound (the 16 KB transaction limit less room for the transaction), less 1,000 bytes for applied params when the
     * contract has params; JuLC's is reported beside it. A traced build is reported, not bounded.
     */
    @Test
    @Order(3)
    void sizesOnBothBackends() throws Exception {
        assumeTrue(AikenLeg.onM4(), "run by aikenLegM4Test (joust.aiken.leg.m4classes)");
        boolean traces = Boolean.getBoolean("joust.aiken.leg.traces");
        Path aiken = Path.of(AikenLeg.M4_CLASSES), julc = Path.of("../examples/dsl/build/classes/java/main");
        var json = new ObjectMapper();
        var over = new ArrayList<String>();
        System.out.println("[aiken size m4] " + (traces ? "traced" : "default") + " builds, unapplied, as deployed (bytes):");
        System.out.println("[aiken size m4] | contract | params | JuLC | Aiken | Aiken / JuLC | bound |");
        for (String c : new TreeSet<>(AikenLeg.M4)) {
            if (AikenLeg.M4_PROBES.contains(c)) continue;   // #262 r13: a test-only probe is never in the size table
            String rel = "META-INF/plutus/org/julclang/state/examples/dsl/" + c + "Validator.plutus.json";
            int a = AikenLegM3FourWayTest.deployed(json.readTree(Files.readString(aiken.resolve(rel))).get("cborHex").asText());
            int j = AikenLegM3FourWayTest.deployed(json.readTree(Files.readString(julc.resolve(rel))).get("cborHex").asText());
            var xj = json.readTree(Files.readString(aiken.resolve("META-INF/joust/org.julclang.state.examples.dsl." + c + ".json"))).path("x-joust");
            boolean params = xj.has("params") && !xj.get("params").isNull();
            int bound = 15_000 - (params ? 1_000 : 0);
            System.out.printf("[aiken size m4] | %s | %s | %,d | %,d | %.2f | %,d |%n", c, params ? "yes" : "no", j, a, (double) a / j, bound);
            if (!traces && a > bound) over.add(c + ": " + a + " bytes, over " + bound);
        }
        assertEquals(List.of(), over, "default Aiken builds over their bound");
    }
}
