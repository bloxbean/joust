package org.julclang.state.processor.inventoryfixtures;

import java.util.List;
import java.util.stream.Stream;

/**
 * #244 r12 C171: test classes for TestInventoryTest only (julc-state-processor's test task excludes this package, and
 * TestInventory's package scan leaves it out). Each declares tests a source reader could miss.
 */
public final class Fixtures {

    private Fixtures() {}

    /** A fully qualified @Test (a regex reader of "@Test" missed it). */
    public static class Qualified {
        @org.junit.jupiter.api.Test
        void qualified() {
        }

        @org.junit.jupiter.api.Test
        @org.junit.jupiter.api.Order(2)
        public void qualifiedWithOrder() {
        }
    }

    /** A test inherited from an interface's default method. */
    public interface WithDefault {
        @org.junit.jupiter.api.Test
        default void inheritedDefault() {
        }
    }

    public static class Inheriting implements WithDefault {
        @org.junit.jupiter.api.Test
        void own() {
        }
    }

    /** A qualified @TestFactory: its dynamic tests are known only at run time (refused). */
    public static class Factory {
        @org.junit.jupiter.api.TestFactory
        Stream<org.junit.jupiter.api.DynamicTest> dynamic() {
            return Stream.of(org.junit.jupiter.api.DynamicTest.dynamicTest("d", () -> {}));
        }

        @org.junit.jupiter.api.Test
        void plain() {
        }
    }

    /** A parameterized test (refused). */
    public static class Parameterized {
        @org.junit.jupiter.params.ParameterizedTest
        @org.junit.jupiter.params.provider.ValueSource(ints = {1, 2})
        void each(int i) {
        }
    }

    /** A nested class (refused). */
    public static class Outer {
        @org.junit.jupiter.api.Nested
        class Inner {
            @org.junit.jupiter.api.Test
            void inner() {
            }
        }
    }

    static List<Class<?>> all() {
        return List.of(Qualified.class, Inheriting.class, Factory.class, Parameterized.class, Outer.class);
    }
}
