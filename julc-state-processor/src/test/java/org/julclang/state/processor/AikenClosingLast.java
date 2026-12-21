package org.julclang.state.processor;

import org.junit.jupiter.api.ClassDescriptor;
import org.junit.jupiter.api.ClassOrderer;
import org.junit.jupiter.api.ClassOrdererContext;

import java.util.Comparator;

/**
 * #244 r6 C70: the class order of this module's tests. {@link AikenMutationClosingTest} runs last (after every suite that
 * records vectors); the others keep the order they were given in (a stable sort).
 */
public final class AikenClosingLast implements ClassOrderer {

    @Override
    public void orderClasses(ClassOrdererContext context) {
        context.getClassDescriptors().sort(Comparator.comparingInt((ClassDescriptor d) ->
                d.getTestClass() == AikenMutationClosingTest.class ? 1 : 0));
    }
}
