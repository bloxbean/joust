package org.julclang.state.toolchain;

import org.junit.jupiter.api.Test;
import org.junit.platform.launcher.core.LauncherDiscoveryRequestBuilder;
import org.junit.platform.launcher.core.LauncherFactory;
import org.junit.platform.launcher.listeners.SummaryGeneratingListener;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;
import static org.junit.platform.engine.discovery.DiscoverySelectors.selectClass;

/**
 * #253 r7 (the coordinator's ruling on the C212 regression): rule 8's classification on generated programs does not
 * depend on which tests ran before it in the JVM. {@link AikenLegGeneratedRawTest} (two programs, each order inside it)
 * runs in one JVM before the other rule-8 classes and again after them; every run passes. CI runs the class alone too
 * (its own Gradle invocation), so both conditions hold: with and without other classes before it.
 */
class AikenLegGeneratedRawOrderTest {
    /** Rule-8 classes that share the leg's static records (bases, taken arms, plans, the learned renamings). */
    static final List<Class<?>> OTHERS = List.of(AikenLegRawI8Test.class, RawContextsResidualTest.class, AikenLegM3RawGateTest.class);

    @Test
    void theGeneratedProgramsClassification_holdsBeforeAndAfterTheOtherRule8Classes() {
        // #253 r7 C342: each invocation must discover and run every test its class declares (the intervening classes'
        // included), each succeeding; a skip or an abort fails where the Aiken compiler is required. Without it (not
        // required), the generated class aborting is the one reason to skip, and only when nothing else failed.
        var failures = new ArrayList<String>();
        var aborted = new ArrayList<String>();
        run(AikenLegGeneratedRawTest.class, failures, aborted, "first");
        for (Class<?> c : OTHERS) run(c, failures, aborted, "between");
        run(AikenLegGeneratedRawTest.class, failures, aborted, "after the others");
        assertEquals(List.of(), failures, "AikenLegGeneratedRawTest before and after the other rule-8 classes, in one JVM");
        if (AikenTestCompiler.REQUIRED) {
            assertEquals(List.of(), aborted, "-Pjoust.aiken.required: no invocation may skip or abort");
        } else {
            org.junit.jupiter.api.Assumptions.assumeTrue(aborted.isEmpty(), "the generated programs did not build here (no Aiken compiler): " + aborted);
        }
    }

    /** The {@code @Test} methods {@code c} declares: what one invocation of it must discover and run. */
    static long declared(Class<?> c) {
        return java.util.Arrays.stream(c.getDeclaredMethods()).filter(m -> m.isAnnotationPresent(Test.class)).count();
    }

    /**
     * Runs {@code c} alone in this JVM: its failures into {@code failures} (a test failed, a container failed, fewer or more
     * tests discovered than it declares, or fewer succeeding); its skips and aborts (tests and containers) into
     * {@code aborted}.
     */
    static void run(Class<?> c, List<String> failures, List<String> aborted, String when) {
        var request = LauncherDiscoveryRequestBuilder.request().selectors(selectClass(c));
        var summary = new SummaryGeneratingListener();
        LauncherFactory.create().execute(request.build(), summary);
        var s = summary.getSummary();
        String who = when + " " + c.getSimpleName();
        s.getFailures().forEach(f -> failures.add(who + ": " + f.getTestIdentifier().getDisplayName() + ": " + f.getException()));
        if (s.getContainersFailedCount() > 0 && s.getFailures().isEmpty()) failures.add(who + ": a container failed");
        long skippedOrAborted = s.getTestsSkippedCount() + s.getTestsAbortedCount() + s.getContainersSkippedCount() + s.getContainersAbortedCount();
        if (skippedOrAborted > 0) {
            aborted.add(who + ": " + s.getTestsSkippedCount() + " tests skipped, " + s.getTestsAbortedCount() + " aborted, "
                    + s.getContainersSkippedCount() + " containers skipped, " + s.getContainersAbortedCount() + " aborted");
            return;
        }
        long expected = declared(c);
        if (expected == 0 || s.getTestsFoundCount() != expected) failures.add(who + ": " + s.getTestsFoundCount() + " tests discovered, " + expected + " declared");
        if (s.getTestsSucceededCount() != expected) failures.add(who + ": " + s.getTestsSucceededCount() + " of " + expected + " tests succeeded");
    }
}
