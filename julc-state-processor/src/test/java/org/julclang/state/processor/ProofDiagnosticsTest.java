package org.julclang.state.processor;

import org.junit.jupiter.api.Test;

import java.nio.file.Files;

import static org.julclang.state.processor.ProcessorDiagnosticsTest.GOOD;
import static org.julclang.state.processor.ProcessorDiagnosticsTest.compile;
import static org.junit.jupiter.api.Assertions.*;

class ProofDiagnosticsTest {
    private static final String STATIC = "@ProofInvariant static boolean valid(S s) { return s.n().signum() >= 0; }";

    private static ProcessorDiagnosticsTest.Result check(String methods) {
        return compile(GOOD.replace("@View", methods + "\n    @View"));
    }

    private static void rejects(String methods, String diagnostic) {
        var r = check(methods);
        assertFalse(r.success(), methods);
        assertTrue(r.hasError(diagnostic), r.errors().toString());
    }

    @Test
    void proofOnlyEditsLeaveTheGeneratedFilesAlone() throws Exception {
        String runtime = "@Invariant static boolean safe(S s) { return s.n().compareTo(BigInteger.ZERO) >= 0; }";
        var without = check(runtime);
        var with = check("@VerifyInvariant " + runtime + "\n" + STATIC + """
                @Ensures(action="bump") static boolean exact(S old, BigInteger by, S next) {
                    return next.n().equals(old.n().add(by)) && next.n().compareTo(BigInteger.valueOf(-1)) >= 0;
                }
                """);
        assertTrue(without.success(), without.errors().toString());
        assertTrue(with.success(), with.errors().toString());
        for (String file : new String[]{"t/CValidator.java", "t/CClient.java", "META-INF/joust/t.C.json"}) {
            assertEquals(-1, Files.mismatch(without.out().toPath().resolve(file), with.out().toPath().resolve(file)), file);
        }
    }

    @Test
    void rolesAndSignaturesAreChecked() {
        rejects("@VerifyInvariant static boolean valid(S s) { return true; }", "one proof role");
        rejects("@Invariant " + STATIC, "one proof role");
        rejects("@View public " + STATIC, "proof methods cannot carry");
        rejects("@ProofInvariant boolean valid(S s) { return true; }", "static boolean");
        rejects("@ProofInvariant static Boolean valid(S s) { return true; }", "static boolean");
        rejects("@ProofInvariant static boolean valid(BigInteger s) { return true; }", "wrong proof parameters");
        rejects(STATIC + " static boolean valid() { return true; }", "overloaded");
        rejects("@Ensures(action=\"close\") static boolean safe(S old, S next) { return true; }", "direct @Action");
        rejects("@Ensures(action=\"bump\") static boolean safe(S old, S next, BigInteger by) { return true; }",
                "wrong proof parameters");
        rejects("@Ensures(action=\"bump\") static boolean safe(S old, BigInteger by, S next) { return true; }"
                + "static boolean bump() { return true; }", "unambiguous");
    }

    @Test
    void purityUsesResolvedSymbolsAndChecksQualifiers() {
        for (String expr : new String[]{"s.owner() == s.owner()", "s.n() == BigInteger.ONE",
                "s.n().divide(BigInteger.ZERO).signum() == 0", "touch().ONE.equals(s.n())",
                "touch().valueOf(1).equals(s.n())", "touch().signum() == 0", "(s = s).n().signum() == 0"}) {
            rejects("static BigInteger touch() { return BigInteger.ONE; }"
                    + "@ProofInvariant static boolean valid(S s) { return " + expr + "; }", "single pure return");
        }
        rejects("@ProofInvariant static boolean valid(S s) { var n = s.n(); return true; }", "single pure return");
        var custom = compile(GOOD.replace("byte[] owner) {}", "byte[] owner) { public BigInteger n() { return BigInteger.ZERO; } }")
                .replace("@View", STATIC + "\n    @View"));
        assertTrue(custom.hasError("single pure return"), custom.errors().toString());
    }

    @Test
    void helpersAndMethodReferencesCannotReachProofOnlyCode() {
        rejects(STATIC + " static boolean helper(S s) { return C.valid(s); }", "proof-only method");
        rejects(STATIC + " static java.util.function.Predicate<S> f = C::valid;", "proof-only method");
        var outside = compile(GOOD.replace("@View", STATIC + "\n    @View")
                + "class Helper { static boolean use(C.S s) { return C.valid(s); } }");
        assertTrue(outside.hasError("proof-only method"), outside.errors().toString());
        var misplaced = compile(GOOD + "class Helper { @ProofInvariant static boolean valid(C.S s) { return true; } }");
        assertTrue(misplaced.hasError("belong to a @StateContract"), misplaced.errors().toString());
    }
}
