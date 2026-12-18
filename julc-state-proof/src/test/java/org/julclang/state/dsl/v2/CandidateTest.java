package org.julclang.state.dsl.v2;

import java.nio.file.*;
import java.util.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;
import static org.junit.jupiter.api.Assertions.*;

class CandidateTest {
    private static final String DESC = """
            {"preamble":{"title":"demo.Counter","plutusVersion":"v3"},
             "validators":[{"title":"CounterValidator.spend"}],
             "x-joust":{"contract":"Counter","package":"demo","validator":"CounterValidator",
              "actions":[{"name":"reset","redeemer":{"purpose":"spend","constructor":"Reset","index":1}}]}}
            """;
    private static final String CBOR = "424100";
    private static final String HASH = Candidate.scriptHash(HexFormat.of().parseHex(CBOR));

    private static Path stage(Path root) throws Exception {
        Path script = root.resolve("META-INF/plutus/demo/CounterValidator.plutus.json");
        Files.createDirectories(script.getParent());
        Files.createDirectories(root.resolve("META-INF/joust"));
        Files.writeString(root.resolve("META-INF/joust/demo.Counter.json"), DESC);
        return Files.writeString(script, """
                {"type":"PlutusScriptV3","purpose":"multi","validator":"demo.CounterValidator",
                 "params":"","hash":"%s","cborHex":"%s"}
                """.formatted(HASH, CBOR));
    }

    @Test void integrityAndPurposeChecks(@TempDir Path root) throws Exception {
        Path file = stage(root);
        String script = Files.readString(file);
        var c = Candidate.read(root,"Counter","demo",false);
        assertThrows(IllegalArgumentException.class, () -> c.dispatch(new HashMap<>(), "reset", true));
        assertThrows(IllegalArgumentException.class, () -> Candidate.read(root,"Counter","demo",true));
        for (var bad : List.of(script.replace("multi","mint"), script.replace(CBOR,"424101"), script.replace(HASH,""),
                script.replace(CBOR,"434100"), script.replace("demo.","other."))) {
            Files.writeString(file, bad);
            assertThrows(IllegalArgumentException.class, () -> Candidate.read(root,"Counter","demo",false));
        }
    }

    @Test @Tag("z3") void highCannotSucceedOnSourceAlone(@TempDir Path root) throws Exception {
        stage(root);
        Path out = root.resolve("out");
        assertFalse(ProofMain.run(List.of("--src","src/test/resources/verified","--out",out.toString(),
                "--assurance","high","--property","demo.Counter/action/reset/authorized","--artifacts",root.toString())));
        try (var dirs = Files.list(out)) {
            var report = ProofMain.JSON.readTree(dirs.findFirst().orElseThrow().resolve("report.json").toFile());
            assertEquals("MODEL-VALID",report.at("/results/0/status").asText());
            assertEquals("UNSUPPORTED",report.at("/results/1/status").asText());
            assertEquals("Reset",report.at("/results/1/dispatch/constructor").asText());
            assertFalse(report.get("passed").asBoolean());
        }
    }
}
