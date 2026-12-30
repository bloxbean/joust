package org.julclang.state.dsl.v2;

import org.junit.jupiter.api.Test;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

@org.junit.jupiter.api.Tag("z3")
class Z3Test {
    private static final String BASE = """
            (set-logic QF_LIA)
            (declare-const v1 Int)
            (declare-const v2 Bool)
            (define-fun v3 () Int (+ v1 1))
            """;

    @Test
    void boundedWorkerPreservesUnboundedNegativeIntegersAndBooleanValues() {
        assertTrue(Z3.version().matches("[0-9]+(\\.[0-9]+){2,3}"));
        String n = "12345678901234567890123456789012345678912345678901234567890";
        var answer = Z3.solve(BASE + "(assert (= v3 (- " + n + ")))\n(assert v2)", List.of("v2", "v3"));
        assertEquals("sat", answer.status());
        assertEquals(Map.of("v2", "true", "v3", "-" + n), answer.values());
        assertEquals("sat", Z3.solve(BASE, List.of()).status());
        assertEquals("unsat", Z3.solve(BASE + "(assert (= v1 v3))", List.of("v1")).status());
    }

    @Test
    void malformedSolverInputIsNeverAProof() {
        assertThrows(IllegalStateException.class, () -> Z3.solve(BASE + "(assert (+ v1 v2))", List.of()));
        assertThrows(IllegalStateException.class, () -> Z3.solve(BASE, List.of("v9")));
        assertThrows(IllegalStateException.class, () -> Z3.solve(BASE + "(check-sat)", List.of()));
        assertThrows(IllegalStateException.class, () -> Z3.solve(BASE + "(exit)", List.of()));
        assertThrows(IllegalStateException.class, () -> Z3.solve(BASE, List.of("v1)(exit")));
        assertThrows(IllegalStateException.class, () -> Z3.solve(BASE, List.of("v1", "v1")));
        assertThrows(IllegalStateException.class, () -> Z3.solve(BASE.repeat(20_000), List.of()));
    }

    @Test
    void everyQueryMustMatchDiscoveryEvenWithoutAnEnvironmentPin() {
        var ex = assertThrows(IllegalStateException.class, () ->
                Z3.run(worker("other"), BASE, List.of(), 5000, "0.0.1"));
        assertTrue(ex.getMessage().contains("changed during verification"));
    }

    @Test
    void stalledWorkerHasAnIndependentWallDeadline() {
        assertEquals("timeout", Z3.run(worker("stall"), BASE, List.of(), 200).status());
    }

    @Test
    void workerMustExitCleanlyAndReturnExactlyTheRequestedBindings() {
        for (String mode : List.of("extra", "badExit", "badModel", "wrongSort", "oversized", "missing")) {
            assertThrows(IllegalStateException.class, () -> Z3.run(worker(mode), BASE, List.of("v1"), 5_000), mode);
        }
    }

    @Test
    void reasonUnknownDistinguishesSolverTimeout() {
        assertEquals("timeout", Z3.run(worker("timeout"), BASE, List.of(), 5_000).status());
        assertEquals("unknown", Z3.run(worker("other"), BASE, List.of(), 5_000).status());
    }

    private static ProcessBuilder worker(String mode) {
        return new ProcessBuilder(Path.of(System.getProperty("java.home"), "bin", "java").toString(),
                "-cp", System.getProperty("java.class.path"), Worker.class.getName(), mode);
    }

    /** A subprocess speaking just enough of the Z3 protocol to test error handling. */
    public static class Worker {
        private static void await(BufferedReader in, String command) throws Exception {
            String line;
            while ((line = in.readLine()) != null) if (line.equals(command)) return;
            throw new AssertionError("missing " + command);
        }

        public static void main(String[] args) throws Exception {
            var in = new BufferedReader(new InputStreamReader(System.in));
            if (args[0].equals("stall")) Thread.sleep(10_000);
            if (args[0].equals("missing")) return;
            in.readLine();
            String version = System.getenv().getOrDefault("JOUST_Z3_VERSION", "4.13.0");
            System.out.println("(:version \"" + version + "\")");
            await(in, "(check-sat)");
            switch (args[0]) {
                case "extra", "badExit" -> System.out.println("unsat");
                case "timeout", "other" -> System.out.println("unknown");
                default -> System.out.println("sat");
            }
            await(in, "(exit)");
            switch (args[0]) {
                case "extra" -> System.out.println("sat");
                case "badExit" -> System.exit(1);
                case "badModel" -> System.out.println("((v1 1) (v1 1))");
                case "wrongSort" -> System.out.println("((v1 true))");
                case "oversized" -> System.out.println(" ".repeat((1 << 20) + 1));
                case "timeout", "other" -> System.out.println("(:reason-unknown \"" + args[0] + "\")");
            }
        }
    }
}
