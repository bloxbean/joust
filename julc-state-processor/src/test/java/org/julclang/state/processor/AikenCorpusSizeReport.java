package org.julclang.state.processor;

import org.julclang.processor.JulcAnnotationProcessor;
import org.julclang.state.dsl.JscMain;
import org.julclang.state.runtime.ValidatorScripts;
import org.junit.jupiter.api.Test;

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
 * Not a check: the script sizes of the .jsc corpus (examples/dsl), each validator as a blueprint's compiled code (bytes),
 * built three ways: JuLC by default, Aiken by default (the deployable build) and Aiken traced. Run with
 * {@code -Djoust.sizes=true}; prints a table.
 */
class AikenCorpusSizeReport {

    @Test
    void sizes() throws Exception {
        org.junit.jupiter.api.Assumptions.assumeTrue(Boolean.getBoolean("joust.sizes"), "-Djoust.sizes=true");
        Path aiken = AikenTestSupport.aiken();
        Path dir = AikenTestSupport.tempDir("joust-aiken-sizes-");
        Path src = dir.resolve("src/org/julclang/state/examples/dsl");
        Files.createDirectories(src);
        for (String c : AikenDslCorpusTest.CORPUS) {
            Files.copy(AikenDslCorpusTest.EXAMPLES.resolve(c + ".jsc"), src.resolve(c + ".jsc"));
            Path abi = AikenDslCorpusTest.EXAMPLES.resolve(c + ".abi.json");
            if (Files.exists(abi)) Files.copy(abi, src.resolve(c + ".abi.json"));
        }
        Path javaA = dir.resolve("java-aiken"), javaJ = dir.resolve("java-julc"), emitted = dir.resolve("aiken");
        assertEquals(0, JscMain.run(new String[]{dir.resolve("src").toString(), javaA.toString(), "--onchain", "aiken", "--aiken-out",
                emitted.toString()}));
        assertEquals(0, JscMain.run(new String[]{dir.resolve("src").toString(), javaJ.toString()}));
        Map<String, Integer> julc = sizes(AikenTestSupport.compile(sources(javaJ), List.of(),
                List.of(new JoustProcessor(), new JulcAnnotationProcessor())));
        Map<String, Integer> plain = aikenSizes(aikenBuild(javaA, emitted, aiken, dir.resolve("work-default"), false));
        Map<String, Integer> traced = aikenSizes(aikenBuild(javaA, emitted, aiken, dir.resolve("work-traced"), true));
        var sb = new StringBuilder("[aiken] corpus sizes (bytes)\n| contract | JuLC default | Aiken default | Aiken traced |\n|---|---:|---:|---:|\n");
        for (String c : AikenDslCorpusTest.CORPUS) {
            sb.append("| ").append(c).append(" | ").append(julc.get(c)).append(" | ").append(plain.get(c)).append(" | ")
                    .append(traced.get(c)).append(" |\n");
        }
        System.out.println(sb);
        String out = System.getProperty("joust.sizes.out");
        if (out != null) {
            Files.writeString(Path.of(out), sb.toString());
            // The generated default projects beside the table, for reading what the sizes are made of.
            Path keep = Path.of(out + ".work");
            try (Stream<Path> s = Files.walk(dir.resolve("work-default"))) {
                for (Path p : s.filter(p -> p.toString().endsWith(".ak") && !p.toString().contains("/build/packages/")).toList()) {
                    Path to = keep.resolve(dir.resolve("work-default").relativize(p).toString());
                    Files.createDirectories(to.getParent());
                    Files.copy(p, to, java.nio.file.StandardCopyOption.REPLACE_EXISTING);
                }
            }
        }
    }

    static AikenTestSupport.Result aikenBuild(Path java, Path emitted, Path aiken, Path work, boolean traces) throws Exception {
        Files.createDirectories(work);
        var opts = new ArrayList<>(List.of("-Ajoust.onchain=aiken", "-Ajoust.aiken.emitted=" + emitted, "-Ajoust.aiken.compiler=" + aiken,
                "-Ajoust.aiken.work=" + work));
        if (traces) opts.add("-Ajoust.traces=true");
        var r = AikenTestSupport.compile(sources(java), opts);
        assertTrue(r.success(), String.join("\n", r.errors()));
        return r;
    }

    static List<javax.tools.JavaFileObject> sources(Path java) throws Exception {
        var out = new ArrayList<javax.tools.JavaFileObject>();
        try (Stream<Path> s = Files.walk(java)) {
            for (Path p : s.filter(p -> p.toString().endsWith(".java")).toList()) {
                out.add(AikenTestSupport.source(java.relativize(p).toString(), Files.readString(p)));
            }
        }
        return out;
    }

    /**
     * An Aiken build's sizes ({@link #sizes}), each contract first loaded as a client loads it, through its spec and
     * scriptFor, which checks the pin of the Aiken build (#230 r6).
     */
    static Map<String, Integer> aikenSizes(AikenTestSupport.Result r) throws Exception {
        return aikenSizes(r, AikenDslCorpusTest.CORPUS);
    }

    /** {@link #aikenSizes(AikenTestSupport.Result)} of the contracts {@code contracts} (review r3 C23: the whole M3 corpus). */
    static Map<String, Integer> aikenSizes(AikenTestSupport.Result r, List<String> contracts) throws Exception {
        assertTrue(r.success(), String.join("\n", r.errors()));
        for (String c : contracts) AikenEvaluationOrderTest.loadAiken(r.out(), "org.julclang.state.examples.dsl." + c + "Validator");
        return sizes(r, contracts);
    }

    /** Each contract's validator: its script's CBOR (as ValidatorScripts serves it), in bytes. */
    static Map<String, Integer> sizes(AikenTestSupport.Result r) throws Exception {
        return sizes(r, AikenDslCorpusTest.CORPUS);
    }

    static Map<String, Integer> sizes(AikenTestSupport.Result r, List<String> contracts) throws Exception {
        assertTrue(r.success(), String.join("\n", r.errors()));
        var out = new LinkedHashMap<String, Integer>();
        try (var loader = new java.net.URLClassLoader(new java.net.URL[]{r.out().toUri().toURL()}, AikenCorpusSizeReport.class.getClassLoader())) {
            for (String c : contracts) {
                String hex = ValidatorScripts.output(loader.loadClass("org.julclang.state.examples.dsl." + c + "Validator")).cborHex();
                out.put(c, hex.length() / 2);
            }
        }
        return out;
    }
}
