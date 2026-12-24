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
        var failures = new ArrayList<String>();
        long ran = run(List.of(AikenLegGeneratedRawTest.class), failures, "first");
        for (Class<?> c : OTHERS) run(List.of(c), failures, "between");
        ran += run(List.of(AikenLegGeneratedRawTest.class), failures, "after the others");
        assertEquals(List.of(), failures, "AikenLegGeneratedRawTest before and after the other rule-8 classes, in one JVM");
        org.junit.jupiter.api.Assumptions.assumeTrue(ran > 0, "the generated programs did not build here (no Aiken compiler)");
    }

    /** Runs {@code classes} in this JVM; their failures into {@code failures}; the tests that succeeded. */
    static long run(List<Class<?>> classes, List<String> failures, String when) {
        var request = LauncherDiscoveryRequestBuilder.request();
        for (Class<?> c : classes) request.selectors(selectClass(c));
        var summary = new SummaryGeneratingListener();
        LauncherFactory.create().execute(request.build(), summary);
        var s = summary.getSummary();
        s.getFailures().forEach(f -> failures.add(when + ": " + f.getTestIdentifier().getDisplayName() + ": " + f.getException()));
        if (s.getContainersFailedCount() > 0 && s.getFailures().isEmpty()) failures.add(when + ": a container failed in " + classes);
        return s.getTestsSucceededCount();
    }
}
