package org.julclang.state.dsl.v2;

import java.nio.file.*;
import java.util.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;
import static org.junit.jupiter.api.Assertions.*;

@org.junit.jupiter.api.Tag("z3")
class ObligationsTest {
    private String source = Files.readString(Path.of("src/test/resources/Tally.jsc"));
    ObligationsTest() throws Exception {}

    private Map<String,Object> check(String invariant, String route) {
        var p = JscV2.check(source, "Tally.jsc", null);
        var c = Obligations.claims(p).stream().filter(i -> i.id().endsWith("/" + invariant)).findFirst().orElseThrow();
        return new Obligations().check(p, c, p.method(route), IrJson.sourceHash(source));
    }

    @Test void selectSeveral(@TempDir Path root) throws Exception {
        Files.writeString(root.resolve("Tally.jsc"), source);
        var args = List.of("--src",root.toString(),"--out",root.resolve("out").toString());
        assertFalse(ProofMain.run(args));
        var selected = new ArrayList<>(args);
        selected.addAll(List.of("--property","demo.Tally/invariant/nonNegative","--property","demo.Tally/invariant/frozenEmpty"));
        assertTrue(ProofMain.run(selected));
        selected.addAll(List.of("--property","demo.Tally/invariant/missing"));
        assertFalse(ProofMain.run(selected));
    }

    @Test void outputCheckCannotHideViolation() {
        source = source.replace("count + by", "count - by");
        var result = check("nonNegative", "add");
        assertEquals("REFUTED", result.get("status"), result::toString);
        assertTrue(result.get("replay").toString().contains("invariant:nonNegative"));
    }

    @Test void baseMustHold() {
        source = source.replace("count: 0,", "count: -1,");
        assertEquals("REFUTED", check("nonNegative", "init").get("status"));
    }

    @Test void contradictoryGuard() {
        source = source.replace("by > 0", "by > 0 && by <= 0");
        assertEquals("VACUOUS", check("nonNegative", "add").get("status"));
    }

    @Test void unsupportedWriter() {
        source = source.replace("count + by", "count / by");
        assertEquals("UNSUPPORTED", check("nonNegative", "add").get("status"));
    }

    @Test void guardIsLocalToBranch() {
        source = source.replace("require(by > 0, \"positive\")", "if by > 0 { require(by > 9, \"large\") }");
        assertEquals("REFUTED", check("nonNegative", "add").get("status"));
    }
}
