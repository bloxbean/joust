package org.julclang.state.dsl.v2;

import java.nio.file.*;
import java.util.*;
import org.julclang.state.dsl.JscException;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;
import static org.junit.jupiter.api.Assertions.*;

class ProofDslTest {
    private static String example() throws Exception {
        return Files.readString(Path.of("src/test/resources/verified/Counter.jsc"));
    }

    @Test void badDeclarationsFailAtCompileTime() throws Exception {
        String source = example();
        for (String bad : List.of("verify invariant missing", "verify invariant nonNegative",
                "verify invariant nonNegative = true", "verify invariant invalid = state.owner",
                "verify invariant invalid = next.count > 0", "verify invariant invalid = state.count / 2 > 0",
                "verify action close { ensures invalid = true }", "verify action reset { ensures duplicate = true }")) {
            String variant = source.substring(0, source.lastIndexOf('}')) + bad + "\n}";
            assertThrows(JscException.class, () -> JscV2.lower(variant, "Counter.jsc"), bad);
        }
        for (String expr : List.of("args.other", "count", "state.count", "old.count", "signedBy(old.count)", "next.fake"))
            assertThrows(JscException.class, () -> JscV2.lower(source.replace("signedBy(old.owner)", expr), "Counter.jsc"), expr);
    }

    @Test @Tag("z3") void reviewedSelectionAndMutation(@TempDir Path dir) throws Exception {
        Path src = Files.createDirectory(dir.resolve("src")), out = dir.resolve("out");
        Path file = src.resolve("Counter.jsc");
        Files.writeString(file, example().replace("verify invariant nonNegative","verify invariant bounded = state.count >= 0"));
        var args = new ArrayList<>(List.of("--src",src.toString(),"--out",out.toString()));
        assertTrue(ProofMain.run(args));
        Path run;
        try (var results = Files.list(out)) { run = results.findFirst().orElseThrow(); }
        var report = ProofMain.JSON.readTree(run.resolve("report.json").toFile());
        assertEquals(8, report.path("results").size());
        assertEquals(7, report.path("inventory").size());
        args.addAll(List.of("--expected", run.resolve("inventory.json").toString()));
        assertTrue(ProofMain.run(args));
        Path policy = run.resolve("inventory.json");
        String reviewed = Files.readString(policy);
        String julc = report.path("julc").asText();
        assertFalse(julc.isBlank());
        Files.writeString(policy, reviewed.replace(julc, "different-compiler"));
        assertFalse(ProofMain.run(args));
        Files.writeString(policy, reviewed);
        Files.writeString(file, example());
        assertFalse(ProofMain.run(args));
    }

    @Test @Tag("z3") void rejectSourceChangedAfterBuild(@TempDir Path root) throws Exception {
        Path ir = Files.createDirectories(root.resolve("ir/demo")).resolve("Counter.ir.json");
        Path src = Files.createDirectories(root.resolve("src"));
        Path file = Files.writeString(src.resolve("Counter.jsc"),example());
        Files.writeString(ir,JscV2.lower(example(),"Counter.jsc").irJson());
        var args = List.of("--src",src.toString(),"--ir-root",root.resolve("ir").toString(),
                "--out",root.resolve("out").toString(),"--property","demo.Counter/action/increment/grows");
        assertTrue(ProofMain.run(args));
        Files.writeString(file,example().replace("next.count > old.count","true"));
        assertFalse(ProofMain.run(args));
    }

    @Test @Tag("z3") void rejectChangedImportedHelperEvenWhenTheContractMatches(@TempDir Path root) throws Exception {
        String source = example().replace("package demo", "package demo\nimport { step } from \"./steps.jsc\"")
                .replace("count: count + by", "count: step(count, by)");
        String lib = "jsc 1\nlibrary demo\nfn step(n: Int, b: Int): Int = n - b\n";
        Path src = Files.createDirectory(root.resolve("src"));
        Files.writeString(src.resolve("Counter.jsc"), source);
        Path helper = Files.writeString(src.resolve("steps.jsc"), lib);
        var modules = JscModules.of(Map.of("Counter.jsc", source, "steps.jsc", lib));
        var checked = JscV2.check(source, "Counter.jsc", "Counter.jsc", modules, JavaLibraries.NONE, null);
        Path ir = Files.createDirectories(root.resolve("ir/demo"));
        Files.writeString(ir.resolve("Counter.ir.json"), IrJson.write(checked, IrJson.sourceHash(source)));
        Files.writeString(helper, lib.replace("n - b", "n + b"));
        var args = List.of("--src", src.toString(), "--ir-root", ir.getParent().toString(),
                "--out", root.resolve("out").toString(), "--property", "demo.Counter/action/increment/grows");
        assertFalse(ProofMain.run(args));
        try (var runs = Files.list(root.resolve("out"))) {
            var report = ProofMain.JSON.readTree(runs.findFirst().orElseThrow().resolve("report.json").toFile());
            assertTrue(report.path("error").asText().contains("imported libraries differ"), report::toString);
            assertTrue(report.path("results").isEmpty());
        }
    }

    @Test @Tag("z3") void guardAndSignerControls() throws Exception {
        String mutant = example().replace("by > 0","by >= 0").replace("reset() only owner","reset()");
        var p = JscV2.check(mutant, "Counter.jsc", null);
        for (var claim : Obligations.claims(p)) {
            if (claim.action() == null) continue;
            var row = new Obligations().check(p, claim, p.method(claim.action()), IrJson.sourceHash(mutant));
            boolean broken = claim.id().endsWith("/grows") || claim.id().endsWith("/authorized");
            assertEquals(broken ? "REFUTED" : "MODEL-VALID", row.get("status"), row::toString);
            if (claim.id().endsWith("/grows"))
                assertEquals("0", ((Map<?,?>)row.get("witness")).get("args.by"));
            if (broken) assertEquals("accepted", ((Map<?,?>)row.get("replay")).get("call"));
        }
    }
}
