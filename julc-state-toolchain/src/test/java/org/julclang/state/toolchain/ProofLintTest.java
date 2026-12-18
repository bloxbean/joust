package org.julclang.state.toolchain;

import org.junit.jupiter.api.Test;

import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class ProofLintTest {
    @Test
    void embeddedCompilationChecksPredicatesAndCallersAcrossFiles() {
        var result = Toolchain.build(Map.of(
                "t/C.java", """
                        package t;
                        import java.math.BigInteger;
                        import org.julclang.state.api.*;
                        @StateContract
                        public class C {
                            public record State(BigInteger value) {}
                            @Init public static State init() { return new State(BigInteger.ZERO); }
                            @Action public static State keep(State old) { return old; }
                            @ProofInvariant static boolean valid(State state) {
                                return state.value().divide(BigInteger.ZERO).signum() > 0;
                            }
                        }
                        """,
                "t/Helper.java", """
                        package t;
                        public class Helper {
                            static boolean executable(C.State state) { return C.valid(state); }
                        }
                        """), Map.of());
        assertFalse(result.ok());
        for (String fragment : new String[]{"single pure return", "proof-only method"}) {
            assertTrue(result.diagnostics().stream().anyMatch(d -> d.source().equals("joust-lint")
                    && d.message().contains(fragment) && d.line() > 0), () -> result.diagnostics().toString());
        }
    }
}
