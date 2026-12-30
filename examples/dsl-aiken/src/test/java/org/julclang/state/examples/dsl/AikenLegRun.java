package org.julclang.state.examples.dsl;

import com.fasterxml.jackson.databind.JsonNode;

import java.io.IOException;
import java.lang.management.ManagementFactory;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.concurrent.TimeUnit;

/**
 * ADR-0026 M2: the mutants of the contracts whose scenarios are the toolchain's four-way tests, run by
 * {@code org.julclang.state.toolchain.AikenLegMutants} on the toolchain's test class path (examples/dsl's JuLC build is on
 * it, so it cannot be this module's). The four-way classes share their legs, so each JVM runs its mutants one at a time;
 * the mutants are split over several JVMs.
 */
final class AikenLegRun {
    private AikenLegRun() {}

    /** The JVMs: half the cores, at least 1 and at most 8 (each builds the four-way legs once, about 1 GB). */
    /**
     * The mutation test's deadline ({@link System#nanoTime}), set when it starts: the children wait until it. Unset, the
     * default is the test's whole budget from now.
     */
    static final java.util.concurrent.atomic.AtomicLong DEADLINE = new java.util.concurrent.atomic.AtomicLong(
            System.nanoTime() + TimeUnit.MINUTES.toNanos(AikenMutationTest.TEST_MINUTES - 5));

    static final int JVMS = Integer.getInteger("joust.aiken.leg.jvms", Math.max(1, Math.min(8, Runtime.getRuntime().availableProcessors() / 2)));
    /** Per contract: its four-way tests and the evaluations of their unmutated run (the first JVM's baseline). */
    static final Map<String, int[]> BASELINE = new TreeMap<>();

    /**
     * Runs {@code batch} (AikenLegMutants' input lines) and returns, per mutant id, {by (or null), broken runs}. The
     * baseline's problems (an unmutated disagreement or failure, a contract no test reaches) go to {@code broken}.
     */
    static Map<String, Object[]> run(List<String> batch, List<String> broken) throws IOException, InterruptedException {
        Path work = Files.createTempDirectory("joust-aiken-leg-mutants-");
        int n = Math.min(JVMS, batch.size());
        var procs = new ArrayList<Process>();
        var outs = new ArrayList<Path>();
        for (int k = 0; k < n; k++) {
            var part = new ArrayList<String>();
            for (int i = k; i < batch.size(); i += n) part.add(batch.get(i));
            Path in = work.resolve("in-" + k + ".jsonl"), out = work.resolve("out-" + k + ".jsonl");
            Files.write(in, part);
            outs.add(out);
            String java = Path.of(System.getProperty("java.home"), "bin", "java").toString();
            var cmd = new ArrayList<>(List.of(java, "-Xmx2g", "--enable-native-access=ALL-UNNAMED"));
            // #288 F61: the JIT choice the build made for this JVM (the root build.gradle's -XX:-UseJVMCICompiler on a GraalVM
            // JDK), for its children too.
            if (ManagementFactory.getRuntimeMXBean().getInputArguments().contains("-XX:-UseJVMCICompiler")) {
                cmd.add("-XX:-UseJVMCICompiler");
            }
            if (AikenMutationTest.M4) {
                // #262 r12: the M4 legs (the M3c observer over examples:dsl-aiken-m4's classes, AikenLegM4FourWayTest's classes),
                // as the toolchain's aikenLegM4Test sets them; joust.aiken.classes and joust.aiken.work are that module's here.
                cmd.add("-Djoust.aiken.leg.m4classes=" + AikenLegs.prop("joust.aiken.classes"));
                cmd.add("-Djoust.aiken.m3work=" + AikenLegs.prop("joust.aiken.work"));
                cmd.add("-Djoust.aiken.traces=" + AikenLegs.TRACES);
            } else {
                cmd.add("-Djoust.aiken.leg.classes=" + AikenLegs.prop("joust.aiken.classes"));
            }
            // #262 r13: the M4 run's class path also holds the M4 probe's JuLC build (examples:dsl-aiken-m4's probe classes).
            String cp = AikenLegs.prop("joust.aiken.leg.classpath")
                    + (AikenMutationTest.M4 ? System.getProperty("path.separator") + AikenLegs.prop("joust.aiken.m4.probe.classes") : "");
            cmd.addAll(List.of("-Djoust.mapStore=memory", "-Djoust.aiken.leg.traces=" + AikenLegs.TRACES,
                    "-cp", cp, "org.julclang.state.toolchain.AikenLegMutants",
                    in.toString(), out.toString(), "1"));
            var pb = new ProcessBuilder(cmd)
                    .directory(Path.of(AikenLegs.prop("joust.aiken.leg.dir")).toFile())
                    .redirectErrorStream(true).redirectOutput(work.resolve("log-" + k + ".txt").toFile());
            procs.add(pb.start());
        }
        for (int k = 0; k < n; k++) {
            Process p = procs.get(k);
            // #245 r3: the children share the mutation test's budget (AikenMutationTest.TEST_MINUTES): each waits until its
            // deadline, so the test's own limit and CI's allowance are the only ones (no separate, shorter per-child limit).
            long left = DEADLINE.get() - System.nanoTime();
            if (!p.waitFor(Math.max(0, left), TimeUnit.NANOSECONDS)) {
                procs.forEach(Process::destroyForcibly);
                throw new IllegalStateException("AikenLegMutants did not finish by the mutation test's deadline (" + work + ")");
            }
            if (p.exitValue() != 0) {
                throw new IllegalStateException("AikenLegMutants exited " + p.exitValue() + ": "
                        + String.join("\n", tail(Files.readAllLines(work.resolve("log-" + k + ".txt")), 30)));
            }
        }
        var results = new HashMap<String, Object[]>();
        for (int k = 0; k < n; k++) {
            for (String line : Files.readAllLines(outs.get(k))) {
                JsonNode r = AikenLegs.JSON.readTree(line);
                var b = new ArrayList<String>();
                r.get("broken").forEach(x -> b.add(x.asText()));
                if (r.get("id").asText().equals("#baseline")) {
                    broken.addAll(b.stream().map(x -> "the four-way baseline (JVM " + (results.size() + 1) + "): " + x).toList());
                    if (BASELINE.isEmpty()) {
                        r.get("tests").fields().forEachRemaining(e -> BASELINE.computeIfAbsent(e.getKey(), c -> new int[2])[0] = e.getValue().asInt());
                        r.get("evaluated").fields().forEachRemaining(e -> BASELINE.computeIfAbsent(e.getKey(), c -> new int[2])[1] = e.getValue().asInt());
                    }
                    continue;
                }
                // {by, broken, trace, traceDetail, confirmed group members (member -> vector), same-key refusal classes}
                var confirmed = new java.util.TreeMap<String, String>();
                r.path("confirmed").fields().forEachRemaining(e -> confirmed.put(e.getKey(), e.getValue().asText()));
                var sameKeys = new java.util.TreeSet<String>();
                r.path("sameKeys").forEach(x -> sameKeys.add(x.asText()));
                // #245 r2: the verdict differences behind a kill on the four-way tests (test and named vector), for the report.
                r.path("verdictDetail").forEach(x -> System.out.println("[aiken mutants]   leg verdict: " + r.get("id").asText() + ": " + x.asText()));
                results.put(r.get("id").asText(), new Object[]{r.get("by").isNull() ? null : r.get("by").asText(), b,
                        r.path("trace").isTextual() ? r.get("trace").asText() : null,
                        r.path("traceDetail").isTextual() ? r.get("traceDetail").asText() : null, confirmed, sameKeys});
            }
        }
        AikenMutationTest.deleteTree(work);
        return results;
    }

    static List<String> tail(List<String> lines, int n) {
        return lines.subList(Math.max(0, lines.size() - n), lines.size());
    }
}
