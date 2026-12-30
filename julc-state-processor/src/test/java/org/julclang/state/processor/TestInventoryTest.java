package org.julclang.state.processor;

import org.julclang.state.processor.inventoryfixtures.Fixtures;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** #244 r12 C171: the CI test inventory comes from JUnit's discovery: qualified, inherited and dynamic tests included. */
class TestInventoryTest {

    private static List<String> names(TestInventory.Inventory inv, Class<?> c) {
        return inv.tests().stream().filter(e -> e.className().equals(c.getName())).map(TestInventory.Entry::name).sorted().toList();
    }

    @Test
    void qualifiedAndInheritedTests_areInTheInventory() {
        var inv = TestInventory.discover(List.of(Fixtures.Qualified.class, Fixtures.Inheriting.class));
        assertEquals(List.of("qualified()", "qualifiedWithOrder()"), names(inv, Fixtures.Qualified.class));
        // The interface's default method is a test of the implementing class (its XML testcase is under that class).
        assertEquals(List.of("inheritedDefault()", "own()"), names(inv, Fixtures.Inheriting.class));
        assertEquals(List.of(), inv.refused());
    }

    @Test
    void factoryParameterizedAndNestedTests_areRefused() {
        var inv = TestInventory.discover(List.of(Fixtures.Factory.class, Fixtures.Parameterized.class, Fixtures.Outer.class));
        assertEquals(List.of("plain()"), names(inv, Fixtures.Factory.class));
        assertEquals(3, inv.refused().size(), inv.refused().toString());
        assertTrue(inv.refused().stream().anyMatch(r -> r.endsWith("(test-factory)")), inv.refused().toString());
        assertTrue(inv.refused().stream().anyMatch(r -> r.endsWith("(test-template)")), inv.refused().toString());
        assertTrue(inv.refused().stream().anyMatch(r -> r.endsWith("(nested-class)")), inv.refused().toString());
    }

    @Test
    void theModulesOwnInventory_hasThisClass_andNoFixture() {
        var inv = TestInventory.discover(org.junit.platform.launcher.core.LauncherDiscoveryRequestBuilder.request()
                .selectors(org.junit.platform.engine.discovery.DiscoverySelectors.selectPackage("org.julclang.state.processor"))
                .filters(org.junit.platform.engine.discovery.ClassNameFilter.excludeClassNamePatterns(
                        java.util.regex.Pattern.quote("org.julclang.state.processor.inventoryfixtures.") + ".*"))
                .build());
        assertEquals(List.of("factoryParameterizedAndNestedTests_areRefused()", "qualifiedAndInheritedTests_areInTheInventory()",
                "theJson_isEscaped()", "theModulesOwnInventory_hasThisClass_andNoFixture()"), names(inv, TestInventoryTest.class));
        assertTrue(inv.tests().stream().noneMatch(e -> e.className().contains("inventoryfixtures")));
        assertEquals(List.of(), inv.refused());
    }

    @Test
    void theJson_isEscaped() {
        String j = TestInventory.json(new TestInventory.Inventory(List.of(new TestInventory.Entry("a.B", "m", "m()", "[x:\"y\\z\"]")), List.of()));
        assertTrue(j.contains("\"uniqueId\": \"[x:\\\"y\\\\z\\\"]\""), j);
    }
}
