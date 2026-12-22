package org.julclang.state.processor;

import org.julclang.core.Program;
import org.julclang.processor.JulcAnnotationProcessor;
import org.julclang.state.dsl.JscMain;

import javax.tools.JavaFileObject;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Real {@code .jsc} contracts built by both backends, with traces, for differential evaluation (ADR-0026 I2; review C2, C9
 * on #238): {@code JscMain} lowers them twice, once for JuLC and once with {@code --onchain aiken}, and the processor builds
 * each (the Aiken one with the pinned compiler). The validators' programs are returned by contract name, so a test runs
 * both on the same script contexts. ABI manifests are accepted on the fly (the contracts are test inputs, not committed).
 */
final class AikenDslDifferential {
    private AikenDslDifferential() {}

    /** The programs of each contract's validator, JuLC's and Aiken's. */
    record Built(Map<String, Program> julc, Map<String, Program> aiken, Map<String, org.julclang.state.processor.ir.ContractIR> irs,
                 Path work) {
        /** The OutputVerifier's script hash, as the built Aiken validators name it. */
        byte[] outputVerifier() throws Exception {
            try (var s = Files.walk(work)) {
                for (Path p : s.filter(p -> p.toString().endsWith(".ak") && p.toString().contains("validators")).toList()) {
                    var m = java.util.regex.Pattern.compile("const output_verifier: ByteArray =\\s+#\"([0-9a-f]+)\"").matcher(Files.readString(p));
                    if (m.find()) return java.util.HexFormat.of().parseHex(m.group(1));
                }
            }
            throw new AssertionError("no validator names the output verifier");
        }

        Program julc(String contract) {
            return julc.get(contract);
        }

        Program aiken(String contract) {
            return aiken.get(contract);
        }
    }

    /**
     * Builds the {@code .jsc} files {@code sources} (path under the source root, such as {@code t/dsl/Quorums.jsc}, to text;
     * an {@code .abi.json} entry is copied as it is) with both backends. {@code validators}: the contracts' fully qualified
     * names whose validators are loaded.
     */
    static Built build(Map<String, String> sources, List<String> validators) throws Exception {
        return build(sources, validators, true, List.of());
    }

    /** As {@link #build(Map, List)}; {@code traces} false: both backends' default (deployable) builds. */
    static Built build(Map<String, String> sources, List<String> validators, boolean traces) throws Exception {
        return build(sources, validators, traces, List.of());
    }

    /** As {@link #build(Map, List)}, with more processor options for both builds ({@code -Ajulc.blueprint=false} for vote and propose handlers). */
    static Built build(Map<String, String> sources, List<String> validators, List<String> options) throws Exception {
        return build(sources, validators, true, options);
    }

    /** The build: {@code traces} for both backends, and {@code options} added to both processors. */
    static Built build(Map<String, String> sources, List<String> validators, boolean traces, List<String> options) throws Exception {
        Path aiken = AikenTestSupport.aiken();
        Path dir = AikenTestSupport.tempDir("joust-aiken-dsl-diff-");
        Path src = dir.resolve("src");
        for (var e : sources.entrySet()) {
            Path f = src.resolve(e.getKey());
            Files.createDirectories(f.getParent());
            Files.writeString(f, e.getValue());
        }
        Path javaJ = dir.resolve("java-julc"), javaA = dir.resolve("java-aiken"), emitted = dir.resolve("aiken"), work = dir.resolve("work");
        Files.createDirectories(work);
        assertEquals(0, JscMain.run(new String[]{src.toString(), javaA.toString(), "--accept-abi", "--onchain", "aiken", "--aiken-out",
                emitted.toString()}), "jsc --onchain aiken");
        assertEquals(0, JscMain.run(new String[]{src.toString(), javaJ.toString()}), "jsc --onchain julc");
        var aOpts = new ArrayList<>(List.of("-Ajoust.onchain=aiken", "-Ajoust.aiken.emitted=" + emitted,
                "-Ajoust.aiken.compiler=" + aiken, "-Ajoust.aiken.work=" + work));
        if (traces) aOpts.add("-Ajoust.traces=true");
        aOpts.addAll(options);
        // #262 C305: the differential's programs are evaluated only, never deployed (some, such as the operand-order matrix,
        // are over the runtime's 15,000-byte reference-script limit in either build): the deploy refusal is lifted here.
        AikenContracts.DEPLOY_LIMIT_FOR_TESTS.set(Integer.MAX_VALUE);
        AikenTestSupport.Result a;
        try {
            a = AikenTestSupport.compile(javaSources(javaA), aOpts);
        } finally {
            AikenContracts.DEPLOY_LIMIT_FOR_TESTS.remove();
        }
        assertTrue(a.success(), String.join("\n", a.errors()));
        var jOpts = new ArrayList<String>(traces ? List.of("-Ajoust.traces=true") : List.of());
        jOpts.addAll(options);
        var j = AikenTestSupport.compile(javaSources(javaJ), jOpts,
                List.of(new JoustProcessor(), new JulcAnnotationProcessor()));
        assertTrue(j.success(), String.join("\n", j.errors()));
        var julc = new LinkedHashMap<String, Program>();
        var aik = new LinkedHashMap<String, Program>();
        for (String fqcn : validators) {
            String simple = fqcn.substring(fqcn.lastIndexOf('.') + 1);
            julc.put(simple, AikenEvaluationOrderTest.load(j.out(), fqcn + "Validator"));
            aik.put(simple, AikenEvaluationOrderTest.loadAiken(a.out(), fqcn + "Validator"));
        }
        return new Built(julc, aik, AikenTestSupport.irs(javaSources(javaJ)), work);
    }

    /** One contract of examples/dsl, with its committed ABI manifest. */
    static Map<String, String> example(String contract) throws Exception {
        var out = new LinkedHashMap<String, String>();
        Path dir = AikenDslCorpusTest.EXAMPLES;
        String base = "org/julclang/state/examples/dsl/" + contract;
        out.put(base + ".jsc", Files.readString(dir.resolve(contract + ".jsc")));
        if (Files.exists(dir.resolve(contract + ".abi.json"))) out.put(base + ".abi.json", Files.readString(dir.resolve(contract + ".abi.json")));
        return out;
    }

    private static List<JavaFileObject> javaSources(Path root) throws Exception {
        var out = new ArrayList<JavaFileObject>();
        try (Stream<Path> s = Files.walk(root)) {
            for (Path p : s.filter(p -> p.toString().endsWith(".java")).toList()) {
                out.add(AikenTestSupport.source(root.relativize(p).toString(), Files.readString(p)));
            }
        }
        return out;
    }
}
