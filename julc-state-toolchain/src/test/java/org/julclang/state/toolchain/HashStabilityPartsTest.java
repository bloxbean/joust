package org.julclang.state.toolchain;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.TreeSet;
import org.junit.jupiter.api.Test;

/**
 * The parts of {@link HashStabilityPart} cover every example exactly once: a class per part, {@code HashStabilityPart0Test}
 * to {@code HashStabilityPart<PARTS-1>Test} and no other, each returning its own index, and the parts' examples together
 * are examples() with none twice. Runs in the module's test task (cheap: it builds nothing).
 */
class HashStabilityPartsTest {

    @Test
    void thePartsCoverEveryExampleOnce() throws Exception {
        for (int k = 0; k < HashStabilityPart.PARTS; k++) {
            var c = Class.forName("org.julclang.state.toolchain.HashStabilityPart" + k + "Test");
            var ctor = c.getDeclaredConstructor();
            ctor.setAccessible(true);
            assertEquals(k, ((HashStabilityPart) ctor.newInstance()).part(), c.getSimpleName());
        }
        assertTrue(classMissing("org.julclang.state.toolchain.HashStabilityPart" + HashStabilityPart.PARTS + "Test"), "a part beyond PARTS");
        List<Path> all = JscV2HashStabilityTest.examples();
        var seen = new ArrayList<Path>();
        for (int k = 0; k < HashStabilityPart.PARTS; k++) seen.addAll(HashStabilityPart.of(all, k, HashStabilityPart.PARTS));
        assertEquals(all.size(), seen.size(), "an example in two parts, or in none");
        assertEquals(new TreeSet<>(all), new TreeSet<>(seen));
        assertTrue(all.size() >= 9, all.size() + " examples");
    }

    private static boolean classMissing(String name) {
        try {
            Class.forName(name);
            return false;
        } catch (ClassNotFoundException e) {
            return true;
        }
    }
}
