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
    static final Path GOLDEN = Path.of("../julc-state-dsl/src/test/resources/aiken/golden");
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

    /**
     * #243 C8/R7: every contract of examples/dsl the Aiken backend lowers (the purpose contracts included), through
     * {@code JscMain --onchain aiken} and the processor: each binding passes the reader's structure check against the one
     * library-type table, and each composed validator builds with I3 per arm.
     */
    @Test
    void everyExample_buildsWithAiken() throws Exception {
        Path aiken = AikenTestSupport.aiken();
        Path dir = AikenTestSupport.tempDir("joust-aiken-all-");
        Path src = dir.resolve("src/org/julclang/state/examples/dsl");
        Files.createDirectories(src);
        // The contracts the Aiken backend lowers: the dsl's golden set (one directory per contract); the others need M4
        // (BigMap) or a Java library.
        var all = new ArrayList<String>();
        try (Stream<Path> s = Files.list(GOLDEN)) {
            s.filter(Files::isDirectory).map(p -> p.getFileName().toString()).sorted().forEach(all::add);
        }
        assertTrue(all.size() >= 54, "golden contracts: " + all.size());
        for (String c : all) {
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
        // -Ajulc.blueprint=false: contracts with vote and propose handlers (the CIP-57 vocabulary gap, ADR-0010).
        var r = AikenTestSupport.compile(sources, List.of("-Ajoust.onchain=aiken", "-Ajoust.aiken.emitted=" + emitted,
                "-Ajoust.aiken.compiler=" + aiken, "-Ajoust.aiken.work=" + work, "-Ajulc.blueprint=false"));
        assertTrue(r.success(), String.join("\n", r.errors()));
        var irs = AikenTestSupport.irs(sources);
        var bindings = new ArrayList<Path>();
        try (Stream<Path> s = Files.walk(emitted)) {
            s.filter(p -> p.toString().endsWith(".aiken.json")).sorted().forEach(bindings::add);
        }
        int purposes = 0;
        for (Path f : bindings) {
            var binding = AikenBindingReader.parse(Files.readAllBytes(f));
            String c = binding.contract().substring(binding.contract().lastIndexOf('.') + 1);
            ContractIR ir = irs.get(c);
            assertTrue(ir != null, c);
            assertTrue(Files.exists(r.out().resolve("META-INF/plutus/" + c + "Validator.plutus.json")), c);
            if (!ir.purposes().isEmpty()) purposes++;
            var gen = AikenValidatorGenerator.generate(ir, binding, false);
            var recorded = ValidatorGenerator.checks(ir);
            assertEquals(recorded.keySet(), gen.emitted().keySet(), c);
            for (var e : recorded.entrySet()) {
                assertEquals(new TreeSet<>(e.getValue()), new TreeSet<>(gen.emitted().get(e.getKey())), c + " " + e.getKey());
            }
        }
        System.out.println("[aiken] every example: " + bindings.size() + " bindings, " + purposes + " with purpose handlers");
        assertEquals(all.size(), bindings.size(), "a binding per contract");
        assertTrue(purposes >= 11, purposes + " with purposes");
    }
}
