package org.julclang.state.dsl.v2;

import java.nio.file.*;
import java.util.*;
import org.junit.jupiter.api.*;
import static org.junit.jupiter.api.Assertions.*;

class JavaProofsTest {
    private static String example() throws Exception {
        return Files.readString(Path.of("../examples/counter/src/main/java/org/julclang/state/examples/counter/Counter.java"));
    }

    private static Ir.Program lower(String source) throws Exception {
        var programs = new ArrayList<Ir.Program>();
        JavaProofs.analyze(Map.of("Counter.java",source),System.getProperty("proof.test.classpath"),Set.of(),
                (id,program) -> programs.add(program));
        return programs.getFirst();
    }

    private static Map<String,Object> row(Ir.Program p, String suffix, String method) {
        var claim = Obligations.claims(p).stream().filter(c -> c.id().endsWith("/" + suffix)).findFirst().orElseThrow();
        return new Obligations().check(p,claim,p.method(method),null);
    }

    @Test @Tag("z3") void counterAndMutations() throws Exception {
        String source = example();
        var p = lower(source);
        int count = 0;
        for (var claim : Obligations.claims(p)) for (var route : Obligations.routes(p,claim)) {
            var r = new Obligations().check(p,claim,route,null);
            assertEquals("MODEL-VALID", r.get("status"), r::toString);
            count++;
        }
        assertEquals(6,count);
        var weak = lower(source.replace("compareTo(BigInteger.ZERO) > 0","compareTo(BigInteger.ZERO) >= 0"));
        var refuted = row(weak,"grows","increment");
        assertEquals("REFUTED",refuted.get("status"),refuted::toString);
        assertEquals("accepted",((Map<?,?>)refuted.get("replay")).get("call"));
        assertEquals("MODEL-VALID",row(weak,"exactDelta","increment").get("status"));
        var runtime = lower(source.replace("@ProofInvariant","@org.julclang.state.api.VerifyInvariant @org.julclang.state.api.Invariant")
                .replace("s.count().add(by)","s.count().subtract(by)"));
        var bad = row(runtime,"nonNegative","increment");
        assertEquals("REFUTED",bad.get("status"),bad::toString);
        assertEquals("invariant:nonNegative",((Map<?,?>)bad.get("replay")).get("call"));
    }

    @Test @Tag("z3") void signedMinimumNegationWrapsBeforeLifting() throws Exception {
        for (var literal : List.of("-0x80000000", "-0x8000000000000000L")) {
            var p = lower(example().replace("by.compareTo(BigInteger.ZERO) > 0",
                    "by.signum() > " + literal + " || by.signum() == 1"));
            var r = row(p,"grows","increment");
            assertEquals("REFUTED",r.get("status"),r::toString);
        }
    }

    @Test void attributionRejectsUnmodeledJava() throws Exception {
        String source = example();
        for (String bad : List.of(
                source.replace("return next.count().equals(old.count().add(by));","return next.owner() == old.owner();"),
                source.replace("return next.count().equals(old.count().add(by));","return next.count().equals(0);"),
                source.replace("s.count().add(by)", "s.count().divide(by)"),
                source.replace("byte[] owner) {}", "byte[] owner) { public State { count = BigInteger.ZERO; } }"),
                source.replace("byte[] owner) {}", "byte[] owner) { public BigInteger count() { return BigInteger.ONE; } }"),
                source.replace("Require.that(", "fake(").replace("class Counter {",
                        "class Counter { static void fake(boolean b, String s) { throw new Error(); }"))) {
            assertNotEquals(source, bad);
            var result = row(lower(bad),"exactDelta","increment");
            assertEquals("UNSUPPORTED",result.get("status"),result::toString);
        }
    }

    @Test void inputCannotReplaceTrustedGuard() throws Exception {
        String source = example();
        assertThrows(IllegalArgumentException.class, () -> JavaProofs.analyze(Map.of("Counter.java",source,
                "Require.java","package org.julclang.state.api; public class Require { public static void that(boolean b, String s) {} }"),
                System.getProperty("proof.test.classpath"),Set.of(),(id,program) -> fail()));
    }

    @Test void modifiersAreIndependentOfTheBody() throws Exception {
        var p = lower(example().replace("@OnlyOwner","@org.julclang.state.api.SignedBy(\"owner\")"));
        assertEquals(List.of(new Ir.Mod("only","owner")),p.method("reset").mods());
        assertTrue(p.method("increment").mods().isEmpty());
    }
}
