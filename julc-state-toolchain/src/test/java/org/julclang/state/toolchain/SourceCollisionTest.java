package org.julclang.state.toolchain;

import org.junit.jupiter.api.Test;

import java.util.LinkedHashMap;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class SourceCollisionTest {
    private static final String JSC = """
            jsc 1
            package app
            contract Counter {
              state { owner: Key }
              init() { return { owner: caller } }
              destroy close() only owner { pay(owner, balance) }
            }
            """;

    @Test
    void refusesOverlappingSourcesInEitherOrder() {
        for (var path : new String[]{"app/Counter.java", "app\\Counter.java", "./app/Counter.java"}) {
            var inputs = new LinkedHashMap<String, String>();
            inputs.put(path, "package app; public class Counter {}");
            inputs.put("app/Counter.jsc", JSC);
            for (var order : java.util.List.of(inputs, inputs.reversed())) {
                var result = Toolchain.build(order, Map.of());
                assertFalse(result.ok(), order.keySet()::toString);
                assertTrue(result.contracts().isEmpty());
                assertTrue(result.diagnostics().stream().anyMatch(d ->
                        d.message().contains(path) && d.message().contains("app/Counter.jsc")), result.diagnostics()::toString);
            }
        }
    }

    @Test
    void keepsSameBasenameInAnotherDirectory() {
        var result = Toolchain.build(Map.of("app/Counter.jsc", JSC, "other/Counter.java",
                "package other; public class Counter {}"), Map.of());
        assertTrue(result.ok(), result.diagnostics()::toString);
        assertEquals(1, result.contracts().size());
    }
}
