package org.julclang.state.processor;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.ClassDescriptor;
import org.junit.jupiter.api.ClassOrderer;
import org.junit.jupiter.api.ClassOrdererContext;

import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.Arrays;
import java.util.Comparator;

/**
 * #244 r6 C70: the class order of this module's tests. {@link AikenMutationClosingTest} runs last (after every suite that
 * records vectors); the others keep the order they were given in (a stable sort).
 * <p>
 * #244 r10: the classes with mutation runs (a static {@code @AfterAll} method named {@code noSurvivingMutant}) run after
 * every other class and before the closing step, so the vectors other suites record on their validators are there when
 * the mutation runs take their snapshot: the closing step's replays (which re-run a fixture's mutation runs on vectors
 * recorded later) remain the check, not the usual path. The checks are the same in any order.
 */
public final class AikenClosingLast implements ClassOrderer {

    @Override
    public void orderClasses(ClassOrdererContext context) {
        context.getClassDescriptors().sort(Comparator.comparingInt(AikenClosingLast::rank));
    }

    private static int rank(ClassDescriptor d) {
        Class<?> c = d.getTestClass();
        if (c == AikenMutationClosingTest.class) return 2;
        return mutationRuns(c) ? 1 : 0;
    }

    static boolean mutationRuns(Class<?> c) {
        return Arrays.stream(c.getDeclaredMethods()).anyMatch((Method m) -> m.getName().equals("noSurvivingMutant")
                && Modifier.isStatic(m.getModifiers()) && m.isAnnotationPresent(AfterAll.class));
    }
}
