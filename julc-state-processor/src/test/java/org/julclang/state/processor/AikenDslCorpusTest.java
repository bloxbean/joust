package org.julclang.state.processor;

import org.julclang.state.dsl.JscMain;
import org.julclang.state.processor.gen.AikenBindingReader;
import org.julclang.state.processor.gen.AikenValidatorGenerator;
import org.julclang.state.processor.gen.ValidatorGenerator;
import org.julclang.state.processor.ir.ContractIR;
import org.junit.jupiter.api.Test;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.TreeSet;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * ADR-0026 M2 end to end: the real {@code .jsc} contracts of examples/dsl the Aiken backend builds (M1's, M2's and the
 * early M3 ones), through {@code JscMain --onchain aiken} and then the processor with the Aiken compiler: every contract's
 * Aiken validator builds, and passes the wire check and I3.
 */
class AikenDslCorpusTest {

    static final Path EXAMPLES = Path.of("../examples/dsl/src/main/jsc/org/julclang/state/examples/dsl");
    static final List<String> CORPUS = List.of("Counter2", "Pledges", "Vectors", "Vault", "Escrow", "Oracle", "Guards", "Branches",
            "Crowdfund", "StdBytes", "Coins", "Wards", "Dex", "Pot", "Council", "Ratio", "Stash", "StashReader", "Tips", "Tipper",
            "Stall", "Kiosk", "Inbox", "Treasury");

    @Test
    void theCorpus_buildsWithAiken() throws Exception {
        Path aiken = AikenTestSupport.aiken();
        Path dir = AikenTestSupport.tempDir("joust-aiken-corpus-");
        Path src = dir.resolve("src/org/julclang/state/examples/dsl");
        Files.createDirectories(src);
        // Each contract with its committed ABI manifest.
        for (String c : CORPUS) {
            Files.copy(EXAMPLES.resolve(c + ".jsc"), src.resolve(c + ".jsc"));
            if (Files.exists(EXAMPLES.resolve(c + ".abi.json"))) Files.copy(EXAMPLES.resolve(c + ".abi.json"), src.resolve(c + ".abi.json"));
        }
        Path java = dir.resolve("java"), emitted = dir.resolve("aiken"), work = dir.resolve("work");
        Files.createDirectories(work);
        int rc = JscMain.run(new String[]{dir.resolve("src").toString(), java.toString(), "--onchain", "aiken", "--aiken-out", emitted.toString()});
        assertEquals(0, rc, "jsc --onchain aiken");
        var sources = new ArrayList<javax.tools.JavaFileObject>();
        try (Stream<Path> s = Files.walk(java)) {
            for (Path p : s.filter(p -> p.toString().endsWith(".java")).toList()) {
                sources.add(AikenTestSupport.source(java.relativize(p).toString(), Files.readString(p)));
            }
        }
        var r = AikenTestSupport.compile(sources, List.of("-Ajoust.onchain=aiken", "-Ajoust.aiken.emitted=" + emitted,
                "-Ajoust.aiken.compiler=" + aiken, "-Ajoust.aiken.work=" + work));
        assertTrue(r.success(), String.join("\n", r.errors()));
        // Every contract got its Aiken validator, and the generator's checks are the recorded ones (I3), per arm.
        var irs = AikenTestSupport.irs(sources);
        for (String c : CORPUS) {
            assertTrue(Files.exists(r.out().resolve("META-INF/plutus/" + c + "Validator.plutus.json")), c);
            ContractIR ir = irs.get(c);
            String fqcn = "org.julclang.state.examples.dsl." + c;
            var binding = AikenBindingReader.parse(Files.readAllBytes(emitted.resolve(AikenBindingReader.path(fqcn))));
            var gen = AikenValidatorGenerator.generate(ir, binding, false);
            var recorded = ValidatorGenerator.checks(ir);
            assertEquals(recorded.keySet(), gen.emitted().keySet(), c);
            for (var e : recorded.entrySet()) {
                assertEquals(new TreeSet<>(e.getValue()), new TreeSet<>(gen.emitted().get(e.getKey())), c + " " + e.getKey());
            }
        }
    }
}
