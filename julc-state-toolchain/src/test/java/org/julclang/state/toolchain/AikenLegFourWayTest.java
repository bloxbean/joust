package org.julclang.state.toolchain;

import org.junit.jupiter.api.Test;
import org.junit.platform.engine.TestExecutionResult;
import org.junit.platform.launcher.TestExecutionListener;
import org.junit.platform.launcher.TestIdentifier;
import org.junit.platform.engine.support.descriptor.MethodSource;
import org.junit.platform.launcher.core.LauncherDiscoveryRequestBuilder;
import org.junit.platform.launcher.core.LauncherFactory;
import org.junit.platform.launcher.listeners.SummaryGeneratingListener;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Timeout;

import static org.junit.jupiter.api.Assertions.*;
import static org.junit.jupiter.api.Assumptions.assumeTrue;
import static org.junit.platform.engine.discovery.DiscoverySelectors.selectClass;

/**
 * ADR-0026 M1: the four- and five-way tests of the M1 contracts, run with the Aiken leg on ({@link AikenLeg}). The task
 * {@code aikenLegTest} runs this class with {@code joust.aiken.leg.classes} set to examples:dsl-aiken's classes. Every
 * context the validator leg evaluates for Counter2, Pledges, Vectors, Vault, Escrow, Oracle or Branches is then also
 * evaluated on the Aiken validator, and the verdicts must be equal. Guards has no four-way test here; examples:dsl-aiken
 * covers it. Without the pinned Aiken compiler the task is skipped with examples:dsl-aiken, unless
 * {@code -Pjoust.aiken.required=true}.
 */
class AikenLegFourWayTest {

    /** The four-way test classes that build M1 contracts of examples/dsl. */
    static final List<Class<?>> CLASSES = List.of(JscV2FourWayTest.class, JscV2M1cFourWayTest.class, JscV2M2cFourWayTest.class,
            JscV2M1eR2BuildTest.class, JscV2M1aFourWayTest.class, JscV2M2FourWayTest.class, JscV2M2bFourWayTest.class,
            JscV2M2HostileInputTest.class, JscV2M2cHostileInputTest.class, JscV2M2ForcingGuardTest.class,
            AikenProbeFourWayTest.class);   // TEST ONLY: examples:dsl-aiken's M2 probes (#245)
    /**
     * #234 review C21: the test methods that must pass, named here independently of discovery (a method that loses its
     * {@code @Test} is missing, not silently absent).
     */
    static final java.util.Map<String, Set<String>> REQUIRED_METHODS = java.util.Map.of(
            "JscV2FourWayTest", Set.of("counter2", "pledges", "vectors_bytesBindingsAtTheirDomainEdges", "vectors_integerSigns",
                    "vectors_booleanCollections_andDestroy", "vectors_payEvaluatesItsRecipient_evenForZero", "fiveWay_theJavaScriptInterpreterAgrees"),
            "JscV2M1cFourWayTest", Set.of("vault", "escrow", "crowdfund", "token", "pool", "fiveWay_theJavaScriptInterpreterAgrees"),
            "JscV2M2cFourWayTest", Set.of("oracle", "kiosk", "pot", "stall", "tips", "tipper", "aReceiverOfEveryMemoTypeBuilds", "inbox",
                    "stashParams_areCheckedAtInit_andEveryStateItMakesIsReadable"),
            "JscV2M1eR2BuildTest", Set.of("everyStringALinkedScriptTraces_isInItsMessageMap", "actualRefusalTraces_areExplainedAtTheirSites",
                    "elseIfChains_onAllFourLegs"),
            // ADR-0026 M2: the forcing guards (a checked input decoded only to be refused, malformed, on both validators).
            "JscV2M2ForcingGuardTest", Set.of("anIntParamsField_decodedOnlyToBeChecked_refusesItsCall",
                    "anInstanceHashOrValueParamsField_decodedOnlyToBeChecked_refusesItsCall",
                    "aReadStateOfAnotherShape_whoseDecodedValueIsUnused_refusesItsCall",
                    "aCredentialParamsField_ofAnotherConstructor_refusesTheInit", "aReadInstanceOfAnotherLength_isRefusedByTheRead",
                    "anAuthorizedParamsCredential_ofAnotherConstructor_isRefusedByAuthorized"),
            "AikenProbeFourWayTest", AikenProbeFourWayTest.REQUIRED);
    /** The least contexts each contract's Aiken leg evaluates (the vectors at this revision; more is fine, fewer is not). */
    static final java.util.Map<String, Integer> MIN_CONTEXTS = java.util.Map.of("Branches", 48, "Counter2", 22, "Escrow", 264, "Oracle", 75,
            "Pledges", 86, "Vault", 180, "Vectors", 292);
    /** The M1 contracts those classes cover (each must reach the Aiken leg). */
    static final Set<String> COVERED = Set.of("Counter2", "Pledges", "Vectors", "Vault", "Escrow", "Oracle", "Branches",
            "Crowdfund", "StdBytes", "Coins", "Wards", "Dex", "Pot", "Council", "Ratio", "Stash", "StashReader", "Tips", "Tipper",
            "Stall", "Kiosk", "Inbox", "Treasury", "Settle", "Booth", "Addrs");

    // Runs the eleven classes above in one launcher. Under JuLC 0.1.0-pre24 (default COMPACT, about 2x slower compiles
    // than pre22) this takes about 5 minutes locally and ran past 10 on CI (525 s there on pre22, traced), so it gets its
    // own limit instead of the 10-minute default (AikenLegM3FourWayTest has 60).
    @Test
    @Timeout(value = 30, unit = TimeUnit.MINUTES)
    void theFourWayVectorsOfTheM1ContractsAgreeWithTheAikenValidators() {
        if (Boolean.getBoolean("joust.aiken.required")) assertTrue(AikenLeg.on(), "-Pjoust.aiken.required: the Aiken leg must run");
        assumeTrue(AikenLeg.on(), "the Aiken leg runs in aikenLegTest (joust.aiken.leg.classes)");
        var request = LauncherDiscoveryRequestBuilder.request();
        for (Class<?> c : CLASSES) request.selectors(selectClass(c));
        var summary = new SummaryGeneratingListener();
        // #234 review C13: per class, the tests that passed, failed, were aborted or skipped (none may be skipped or
        // aborted: a four-way test that does not run says nothing about the Aiken leg).
        var perClass = new TreeMap<String, int[]>();
        var passed = new java.util.concurrent.ConcurrentHashMap<String, Set<String>>();
        TestExecutionListener counts = new TestExecutionListener() {
            int[] of(TestIdentifier id) {
                String c = id.getSource().filter(MethodSource.class::isInstance).map(x -> ((MethodSource) x).getClassName())
                        .map(n -> n.substring(n.lastIndexOf('.') + 1)).orElse("?");
                return perClass.computeIfAbsent(c, k -> new int[4]);
            }

            @Override
            public void executionFinished(TestIdentifier id, TestExecutionResult r) {
                if (!id.isTest()) return;
                of(id)[switch (r.getStatus()) { case SUCCESSFUL -> 0; case FAILED -> 1; case ABORTED -> 2; }]++;
                if (r.getStatus() == TestExecutionResult.Status.SUCCESSFUL) {
                    id.getSource().filter(MethodSource.class::isInstance).map(x -> (MethodSource) x).ifPresent(m -> passed
                            .computeIfAbsent(m.getClassName().substring(m.getClassName().lastIndexOf('.') + 1), k -> java.util.concurrent.ConcurrentHashMap.newKeySet())
                            .add(m.getMethodName()));
                }
            }

            @Override
            public void executionSkipped(TestIdentifier id, String reason) {
                if (id.isTest()) of(id)[3]++;
            }
        };
        LauncherFactory.create().execute(request.build(), summary, counts);
        var s = summary.getSummary();
        var failures = new ArrayList<String>();
        s.getFailures().forEach(f -> {
            failures.add(f.getTestIdentifier().getDisplayName() + ": " + f.getException());
            // Where it failed: the test's own frames (the nested launcher's report is otherwise only the message).
            System.out.println("[aiken leg] FAILED " + f.getTestIdentifier().getUniqueId() + ": " + f.getException());
            java.util.Arrays.stream(f.getException().getStackTrace()).filter(e -> e.getClassName().startsWith("org.julclang.state.toolchain"))
                    .limit(8).forEach(e -> System.out.println("[aiken leg]     at " + e));
        });
        System.out.println("[aiken leg] " + s.getTestsSucceededCount() + " four-way tests passed, " + s.getTestsFailedCount() + " failed, "
                + s.getTestsAbortedCount() + " aborted, " + s.getTestsSkippedCount() + " skipped");
        perClass.forEach((c, t) -> System.out.println("[aiken leg]   " + c + ": " + t[0] + " passed, " + t[1] + " failed, " + t[2] + " aborted, "
                + t[3] + " skipped"));
        AikenLeg.tally().forEach((c, t) -> System.out.println("[aiken leg]   " + c + ": " + t[0] + " contexts, each on both validators ("
                + t[1] + " accepted, " + t[2] + " refused; " + t[3] + " out of ledger order, evaluated as given), mismatches "
                + AikenLeg.MISMATCHES.stream().filter(m -> m.startsWith(c + " ")).count()));
        // #234 r10, r11 (C180, C185): the contexts the retargeting refuses, skipped, each occurrence listed (never counted as
        // equal), and gated: any not on the expected list (none at M1) fails, whatever the remaining coverage.
        var skips = AikenLeg.LEG_UNTRANSLATED.all();
        System.out.println("[aiken leg] untranslated: " + skips.size() + " contexts skipped (retarget refuses them)");
        skips.forEach(x -> System.out.println("[aiken leg]   untranslated " + x));
        assertEquals(List.of(), org.julclang.state.testkit.Untranslated.problems(skips, AikenLeg.EXPECTED_UNTRANSLATED),
                "contexts the leg could not compare (the retargeting refuses them)");
        if (AikenLeg.TRACES) {
            int compared = AikenLeg.TRACED.values().stream().mapToInt(c -> c[0]).sum();
            System.out.println("[aiken leg] traced: " + compared + " trace classes compared, over " + AikenLeg.TRACED.size() + " contracts "
                    + new TreeMap<>(AikenLeg.TRACED.entrySet().stream().collect(java.util.stream.Collectors.toMap(Map.Entry::getKey, e -> e.getValue()[0]))));
            assertTrue(compared > 0, "a traced leg compared no trace class (-Pjoust.traces)");
        }
        measurements();
        if (AikenLeg.RAW) raw();
        assertEquals(List.of(), AikenLeg.MISMATCHES, "the Aiken validator disagrees with the JuLC validator");
        assertEquals(List.of(), failures, "four-way tests with the Aiken leg on");
        assertTrue(s.getTestsSucceededCount() > 0, "no four-way test ran");
        assertEquals(0, s.getTestsAbortedCount(), "four-way tests aborted (an assumption failed): " + perClass.keySet());
        assertEquals(0, s.getTestsSkippedCount(), "four-way tests skipped");
        for (Class<?> c : CLASSES) {
            int[] t = perClass.get(c.getSimpleName());
            assertNotNull(t, c.getSimpleName() + " ran no test");
            assertTrue(t[0] > 0, c.getSimpleName() + ": no test passed");
        }
        REQUIRED_METHODS.forEach((c, methods) -> {
            var missing = new java.util.TreeSet<>(methods);
            missing.removeAll(passed.getOrDefault(c, Set.of()));
            assertEquals(Set.of(), missing, c + ": required four-way tests that did not run and pass");
        });
        for (String c : COVERED) {
            int[] t = AikenLeg.tally().get(c);
            assertNotNull(t, c + " never reached the Aiken leg");
            assertTrue(t[1] > 0 && t[2] > 0, c + ": accepted and refused contexts on the Aiken leg");
            assertTrue(t[0] >= MIN_CONTEXTS.getOrDefault(c, 1), c + ": " + t[0] + " contexts, fewer than " + MIN_CONTEXTS.get(c));
        }
    }

    /** The lists and maps rule 8 must cover with a non-zero count (ADR-0026 D10 rule 8, r6). */
    /** The lists rule 8 must edit on this leg: the shared ones and (#245 r2 C97) the nested redeemer lists of the M2 arms. */
    static final List<String> RAW_REQUIRED = java.util.stream.Stream.concat(org.julclang.state.testkit.RawCoverage.REQUIRED.stream(),
            java.util.stream.Stream.of("redeemer values")).toList();

    /**
     * #245 r2 V507: the four-way calls the JVM refuses at a require while the transaction is refused before any require
     * (ADR-0026 r22): the ledger refuses the proposed transaction (a negative output), or the JuLC validator refuses it
     * untraced where no Aiken leg runs (M1c's Java ports).
     */
    static final java.util.Set<String> EXPECTED_BEFORE_REQUIRE = new java.util.TreeSet<>(List.of(
            "Coins: not enough held [ledger]",
            "Dex: slippage: output below minOut [ledger]",
            "Ledger: insufficient balance [untraced, no Aiken leg]",
            "Ledger: over the holder's limit [untraced, no Aiken leg]",
            "Shelf: no such note [untraced, no Aiken leg]",
            "Token: cannot burn that much [untraced, no Aiken leg]",
            "Token: insufficient balance [untraced, no Aiken leg]",
            "Treasury: not enough funds [ledger]"));

    /** ADR-0026 D10 rule 8: the raw-context differential's report and gate ({@link AikenLeg#raw}). */
    static void raw() {
        var perList = new TreeMap<String, int[]>();
        var perContract = new TreeMap<String, int[]>();
        AikenLeg.RAW_TALLY.forEach((k, t) -> {
            String[] cl = k.split("\t");
            for (var m : List.of(perList.computeIfAbsent(cl[1], x -> new int[4]), perContract.computeIfAbsent(cl[0], x -> new int[4]))) {
                for (int i = 0; i < 4; i++) m[i] += t[i];
            }
        });
        int total = perList.values().stream().mapToInt(t -> t[0]).sum();
        int aikenOnly = perList.values().stream().mapToInt(t -> t[2]).sum();
        var allArms = new java.util.TreeSet<>(AikenLeg.RAW_DONE);
        long arms = allArms.size();
        System.out.println("[aiken leg] raw: " + total + " edited contexts over " + arms + " arms of " + perContract.size() + " contracts; "
                + aikenOnly + " accepted by the Aiken validator alone; " + AikenLeg.RAW_REFUSE_MORE.size() + " refused by it alone in a D12"
                + " refuse-more class; " + AikenLeg.RAW_PROBLEMS.size() + " problems");
        perList.forEach((l, t) -> System.out.println("[aiken leg]   raw list " + l + ": " + t[0] + " edits, " + t[1] + " equal, " + t[2]
                + " accepted by Aiken alone, " + t[3] + " refused by Aiken alone"));
        // #245 r3 C104: a reference input of payment credential constructor 2 ahead of the read instance's holder (another
        // out-ref, the holder kept after it): both validators refuse it on every reading contract (reads.holds_instance's
        // constructor check, JuLC's isScriptAddress switch), never skipped over to the holder.
        new TreeMap<>(AikenLeg.RAW_BEFORE).forEach((k, b) -> System.out.println("[aiken leg]   raw malformed copy before (" + k.replace('\t', ' ')
                + "): " + b[0] + " both refuse, " + b[1] + " both accept, " + b[2] + " differ"));
        for (String reader : List.of("Kiosk", "Tipper", "StashReader")) {
            int[] b = AikenLeg.RAW_BEFORE.get(reader + "\treference inputs");
            assertTrue(b != null && b[0] > 0, reader + ": no reference input of constructor 2 ahead of the holder, refused by both");
            assertEquals(0, b[2], reader + ": a malformed copy ahead of a reference input decided differently");
        }
        new TreeMap<>(AikenLeg.RAW_ARMS).forEach((k, t) -> System.out.println("[aiken leg]   raw arm kind " + k + ": " + t[0] + " edits"));
        perContract.forEach((c, t) -> System.out.println("[aiken leg]   raw contract " + c + ": " + t[0] + " edits, " + t[1] + " equal"));
        AikenLeg.RAW_REFUSE_MORE.stream().sorted().forEach(x -> System.out.println("[aiken leg]   raw refuse-more: " + x));
        System.out.println("[aiken leg] I8 against the JVM (#245 C85, " + (AikenLeg.TRACES ? "traced" : "default") + " build): "
                + FourWay.JVM_KEY_CHECKS.get() + " calls refused by a require on the JVM, its key traced by the JuLC validator; "
                + FourWay.JVM_KEY_CHECKS_AIKEN.get() + " of them by the Aiken validator too; " + FourWay.JVM_KEY_BEFORE.size()
                + " refused by both before any require (the proposed transaction refused by a check of the transaction)");
        new java.util.TreeSet<>(FourWay.JVM_KEY_BEFORE).forEach(x -> System.out.println("[aiken leg]   refused before the require: " + x));
        // #245 r2 V507: the calls refused before any require are exactly the expected ones (a change moving more calls there
        // fails here), and the JVM's key is checked on the Aiken validator for some call.
        assertEquals(EXPECTED_BEFORE_REQUIRE, new java.util.TreeSet<>(FourWay.JVM_KEY_BEFORE_IDS), "I8: the calls refused before any require");
        assertTrue(FourWay.JVM_KEY_CHECKS_AIKEN.get() > 0, "I8: no JVM require key checked on the Aiken validator");
        System.out.println("[aiken leg] raw I8 (#245 C86): " + AikenLeg.RAW_SAME_REFUSAL.get() + " edits both refuse naming the same check, "
                + AikenLeg.RAW_I8_EXCEPTIONS.size() + " a D12 I8 exception");
        AikenLeg.RAW_I8_EXCEPTIONS.stream().sorted().forEach(x -> System.out.println("[aiken leg]   raw I8 exception: " + x));
        // #245 r7: the off-ledger bases (LedgerShape.unmintable: compared on verdicts only), each pinned exactly per build.
        AikenLeg.offLedgerRows("m1m2").forEach(r -> System.out.println("[aiken leg]   OFF-LEDGER PIN\t" + r));
        new java.util.TreeSet<>(AikenLeg.OFF_LEDGER_REFUSED).forEach(r -> System.out.println("[aiken leg]   OFF-LEDGER REFUSED " + r));
        AikenLeg.offLedgerProblems("m1m2").forEach(AikenLeg::rawProblem);
        java.util.function.Consumer<List<String>> rawProblems = xs -> xs.forEach(AikenLeg::rawProblem);
        // #253 r8 (ADR-0026 r36/r37 rule 8, F61, F63): every evaluated off-ledger context (each edit decided), its Aiken-only
        // refusals and both-refuse trace differences pinned per occurrence; the negative-quantity contexts' count pinned.
        System.out.println("[aiken leg] off-ledger contexts: " + AikenLeg.OFF_LEDGER_CONTEXTS.evaluated().values().stream().mapToInt(Integer::intValue).sum()
                + " evaluated edits over " + AikenLeg.OFF_LEDGER_CONTEXTS.evaluated().size() + " arms, " + AikenLeg.OFF_LEDGER_CONTEXTS.size()
                + " pinned occurrences; " + AikenLeg.OFF_LEDGER_LEDGER_EDITS.values().stream().mapToInt(Integer::intValue).sum()
                + " edits of an off-ledger base judged as ledger contexts");
        AikenLeg.offLedgerEditRows("m1m2").forEach(r -> System.out.println("[aiken leg]   OFF-LEDGER CONTEXT PIN\t" + r));
        rawProblems.accept(AikenLeg.offLedgerEditProblems("m1m2"));
        System.out.println("[aiken leg] negative-quantity contexts: " + AikenLeg.NEGATIVE_QUANTITY.get("m1m2").size() + " (no base; F63)");
        if (AikenLeg.negativeQuantityProblem("m1m2") != null) rawProblems.accept(List.of(AikenLeg.negativeQuantityProblem("m1m2")));
        // #245 r7: every name an off-ledger base excludes, proved unmintable on every MINT arm of its contract, both builds.
        AikenLeg.mintProofs("m1m2", x -> System.out.println("[aiken leg]   " + x)).forEach(AikenLeg::rawProblem);
        AikenLeg.RAW_PROBLEMS.stream().sorted().forEach(x -> System.out.println("[aiken leg]   RAW PROBLEM: " + x));
        for (String l : RAW_REQUIRED) {
            int[] t = perList.get(l);
            assertTrue(t != null && t[0] > 0, "rule 8: no edited context for " + l);
        }
        for (String c : COVERED) assertTrue(perContract.containsKey(c), "rule 8: no edited context for " + c);
        // #234 final pass D44: the arms each contract has, from its description (not from the run), each with edits, and every
        // required list edited under every arm kind.
        for (String c : COVERED) {
            try {
                AikenLeg.RAW_COVERAGE.inventoryAll(c, java.nio.file.Files.readString(AikenLeg.descriptionFile(c)));
            } catch (java.io.IOException e) {
                throw new java.io.UncheckedIOException(e);
            }
        }
        AikenLeg.RAW_COVERAGE.report("[aiken leg]", System.out::println);
        System.out.println(AikenLeg.RAW_COVERAGE.nestedReport("[aiken leg]"));
        // #245 r4 C120 (Codex's Tips.credit case): the receiving call's incoming deposit list is attributed to it, by the
        // continuing output's index, with malformed elements after its match.
        new TreeMap<>(AikenLeg.RAW_NESTED_ARMS).forEach((k, n) -> System.out.println("[aiken leg]   raw nested " + k.replace('\t', ' ') + ": "
                + n[0] + " edits (" + n[1] + " after the match)"));
        int[] credit = AikenLeg.RAW_NESTED_ARMS.get("Tips SPEND #0\tdeposits in");
        assertTrue(credit != null && credit[0] > 0 && credit[1] > 0, "Tips.credit's incoming deposits: " + java.util.Arrays.toString(credit));
        System.out.println("[aiken leg] own script (#245 r2 C101, V506): " + AikenLeg.OWN_RENAMED.get() + " translations renamed a typed"
                + " own-script reference in a payload; an undeclared or map-key mention is refused (untranslated, gated)");
        System.out.println("[aiken leg] a mint removed, its tokens supplied by another input (#245 r4 C114): " + new java.util.TreeSet<>(FourWay.MINT_SUPPLIED));
        assertTrue(FourWay.MINT_SUPPLIED.contains("Coins"), "#245 r4 C114: Coins.forge's mint-removed attack was made");
        var coverage = new ArrayList<>(AikenLeg.RAW_COVERAGE.problems());
        coverage.addAll(AikenLeg.RAW_COVERAGE.nestedProblems());   // #245 r2 C97: the M2 arms take approvals and claims
        coverage.forEach(x -> System.out.println("[aiken leg]   RAW COVERAGE: " + x));
        assertEquals(List.of(), coverage, "ADR-0026 D10 rule 8 (coverage per arm and arm kind)");
        assertEquals(AikenLeg.RAW_COVERAGE.expectedArms(), (int) arms, "rule 8: the edited arms are the inventory's");
        AikenLeg.RAW_UNTRANSLATED.forEach(x -> System.out.println("[aiken leg]   RAW UNTRANSLATED: " + x));
        // #253 r5: the order-dependent edits, on their own line, never rule-8 pairs (one way, pinned per contract and family).
        System.out.println("[aiken leg] " + AikenLeg.unpairedSummary());
        AikenLeg.unpairedPinLines(AikenLeg.unpairedLeg("m1m2")).forEach(x -> System.out.println("[aiken leg]   UNPAIRED PIN\t" + x));
        AikenLeg.VACUOUS.forEach((k, n) -> System.out.println("[aiken leg]   VACUOUS " + k.replace("\t", " | ") + ": " + n[0]));
        System.out.println("[aiken leg] " + AikenLeg.basesSummary(a -> true));
        System.out.println("[aiken leg] " + AikenLeg.legSummary("m1m2"));
        AikenLeg.VALUE_FAMILIES.forEach((k, n) -> System.out.println("[aiken leg]   VALUE FAMILY " + k.replace("\t", " | ") + ": " + n[0] + " paired, " + n[1] + " order-dependent"));
        AikenLeg.learnedPinLines(AikenLeg.unpairedLeg("m1m2")).forEach(x -> System.out.println("[aiken leg]   RAW LEARNED PIN\t" + x));
        var unpaired = new ArrayList<>(AikenLeg.unpairedProblems(AikenLeg.unpairedLeg("m1m2")));
        unpaired.addAll(AikenLeg.learnedProblems(AikenLeg.unpairedLeg("m1m2")));
        unpaired.forEach(x -> System.out.println("[aiken leg]   UNPAIRED PROBLEM: " + x));
        assertEquals(List.of(), unpaired, "#253 r5: the order-dependent edits (one way, pinned)");
        assertEquals(List.of(), List.copyOf(AikenLeg.RAW_UNTRANSLATED), "#245 r4, #253 r5: a raw edit left untranslated (a leaked hash, or edited contexts that are no translation of each other)");
        assertEquals(List.of(), AikenLeg.RAW_PROBLEMS.stream().sorted().toList(), "ADR-0026 D10 rule 8 (raw-context differential)");
    }

    /**
     * ADR-0026 D7 for the contracts with an Aiken leg: each contract's two scripts as deployed (params applied), and each
     * call's first evaluation both accept (the same context; the script's own spend or mint), JuLC beside Aiken. Written
     * to build/aiken-leg/measurements.md.
     */
    static void measurements() {
        var sb = new StringBuilder("| Contract | JuLC bytes | Aiken bytes | Change |\n|---|---:|---:|---:|\n");
        long tj = 0, ta = 0;
        for (var e : new TreeMap<>(AikenLeg.SIZES).entrySet()) {
            long j = e.getValue()[0], a = e.getValue()[1];
            tj += j;
            ta += a;
            sb.append("| %s | %,d | %,d | %s |%n".formatted(e.getKey(), j, a, pct(j, a)));
        }
        sb.append("| **total** | %,d | %,d | %s |%n%n".formatted(tj, ta, pct(tj, ta)));
        sb.append("| Call | JuLC CPU | Aiken CPU | CPU | JuLC mem | Aiken mem | Mem |\n|---|---:|---:|---:|---:|---:|---:|\n");
        for (var e : new TreeMap<>(AikenLeg.BUDGETS).entrySet()) {
            long[] b = e.getValue();
            sb.append("| %s | %,d | %,d | %s | %,d | %,d | %s |%n".formatted(e.getKey(), b[0], b[1], pct(b[0], b[1]), b[2], b[3], pct(b[2], b[3])));
        }
        var out = java.nio.file.Path.of("build/aiken-leg/measurements.md");
        try {
            java.nio.file.Files.createDirectories(out.getParent());
            java.nio.file.Files.writeString(out, sb.toString());
        } catch (java.io.IOException e) {
            throw new java.io.UncheckedIOException(e);
        }
        System.out.println("[aiken leg] sizes and budgets (" + out.toAbsolutePath() + "):\n" + sb);
    }

    static String pct(long julc, long aiken) {
        return julc == 0 ? "n/a" : "%+.1f%%".formatted(100.0 * (aiken - julc) / julc);
    }
}
