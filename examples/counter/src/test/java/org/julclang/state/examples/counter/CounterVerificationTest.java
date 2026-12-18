package org.julclang.state.examples.counter;

import org.julclang.state.api.RequireException;
import org.julclang.state.testkit.StateHarness;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import javax.tools.ToolProvider;
import java.math.BigInteger;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/** Replay the Counter verification examples directly against their JVM bodies. */
class CounterVerificationTest {
    @Test
    void replaySuccessfulWritesAndTheRejectedZeroIncrement() {
        var owner = StateHarness.fill(28, 0x11);
        var harness = StateHarness.of(CounterClient.SPEC);
        var state = Counter.init(harness.ctx(owner, BigInteger.ZERO, BigInteger.ZERO));
        assertTrue(Counter.nonNegative(state));
        for (var by : List.of(BigInteger.ONE, BigInteger.TEN, BigInteger.ONE.shiftLeft(80))) {
            var next = Counter.increment(state, by);
            assertTrue(Counter.exactDelta(state, by, next));
            assertTrue(Counter.grows(state, by, next));
            assertTrue(Counter.nonNegative(next));
            assertArrayEquals(owner, next.owner());
            state = next;
        }
        var reset = Counter.reset(state);
        assertTrue(Counter.clears(state, reset));
        assertTrue(Counter.nonNegative(reset));
        assertArrayEquals(owner, reset.owner());
        assertThrows(RequireException.class, () -> Counter.increment(reset, BigInteger.ZERO));
    }

    /** The guard mutant accepts the zero witness. Its arithmetic remains correct while strict growth fails. */
    @Test
    void replayZeroAgainstTheWeakenedGuard(@TempDir Path dir) throws Exception {
        var path = Path.of("src/main/java/org/julclang/state/examples/counter/Counter.java");
        String original = Files.readString(path);
        String changed = original.replace("by.compareTo(BigInteger.ZERO) > 0", "by.compareTo(BigInteger.ZERO) >= 0");
        assertNotEquals(original, changed);
        // An isolated package lets the mutant and the actual contract coexist in this test process.
        String mutant = changed.replace("package org.julclang.state.examples.counter;", "package mutant;");
        var source = Files.writeString(dir.resolve("Counter.java"), mutant);
        var replay = Files.writeString(dir.resolve("Replay.java"), """
                package mutant;
                import java.math.BigInteger;
                public class Replay {
                    public static boolean[] zero() {
                        var state = new Counter.State(BigInteger.ZERO, new byte[28]);
                        var next = Counter.increment(state, BigInteger.ZERO);
                        return new boolean[] { Counter.exactDelta(state, BigInteger.ZERO, next),
                                               Counter.grows(state, BigInteger.ZERO, next) };
                    }
                }
                """);
        var compiler = ToolProvider.getSystemJavaCompiler();
        assertEquals(0, compiler.run(null, null, null, "-proc:none", "-d", dir.toString(),
                "-classpath", System.getProperty("java.class.path"), source.toString(), replay.toString()));
        try (var loader = new URLClassLoader(new URL[] {dir.toUri().toURL()}, getClass().getClassLoader())) {
            var result = loader.loadClass("mutant.Replay").getMethod("zero").invoke(null);
            assertArrayEquals(new boolean[] {true, false}, (boolean[]) result);
        }
    }
}
