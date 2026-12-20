package org.julclang.state.examples.dsl;

import org.julclang.state.aiken.AikenCompiler;
import org.julclang.state.aiken.Blueprint;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/**
 * ADR-0026 D7: the size and budget of each M1 contract's two scripts. Sizes are the scripts as deployed (the flat program
 * in its CBOR byte string, the bytes a reference script holds); budgets are each call's recorded input (its first accepted
 * evaluation in its contract's first scenario class, by method name, or a named benchmark input), on both legs: the same
 * script context, the JuLC script's with its own hash; the input column names the test and the context's digest. Written to
 * {@code build/aiken-parity/measurements.md} (docs/research/aiken-backend-m1-measurements.md is a copy of a run).
 */
final class Measurements {
    private Measurements() {}

    static void write(List<AikenLegs.Run> runs) {
        var sb = new StringBuilder();
        sb.append("| Contract | JuLC bytes | Aiken bytes | Change |\n|---|---:|---:|---:|\n");
        long tj = 0, ta = 0;
        for (String c : AikenParityTest.CONTRACTS) {
            int j = size(AikenLegs.julcCborHex(c)), a = size(AikenLegs.aikenCborHex(c));
            tj += j;
            ta += a;
            sb.append("| %s | %,d | %,d | %s |%n".formatted(c, j, a, pct(j, a)));
        }
        sb.append("| **total** | %,d | %,d | %s |%n%n".formatted(tj, ta, pct(tj, ta)));
        // #230 review round 3 (Codex D6): each row is an explicit, recorded input, never "whichever ran first". A call's
        // input is its first accepted evaluation in its contract's first scenario class (Scenarios.BY_CONTRACT), by test
        // method name, then in the method's own order, which no test order changes; a call whose paths cost very
        // differently has one row per named input (BENCHMARKS). The input column names the test and the context's digest.
        sb.append("| Contract | Call | JuLC CPU | Aiken CPU | CPU | JuLC mem | Aiken mem | Mem | Input |\n"
                + "|---|---|---:|---:|---:|---:|---:|---:|---|\n");
        var rows = new TreeMap<String, AikenLegs.Run>();
        var accepted = runs.stream().filter(r -> r.aiken() && r.julc()).toList();
        for (AikenLegs.Run r : accepted) {
            String k = r.contract() + " " + r.call();
            if (BENCHMARKS.stream().anyMatch(b -> (b.contract() + " " + b.call()).equals(k))) continue;
            rows.merge(k, r, (x, y) -> ORDER.compare(x, y) <= 0 ? x : y);
        }
        for (Bench b : BENCHMARKS) {
            var r = accepted.stream().filter(x -> x.contract().equals(b.contract()) && x.call().equals(b.call()) && b.argument() == argument(x))
                    .min(ORDER).orElseThrow(() -> new IllegalStateException("no accepted evaluation for the benchmark " + b.label()));
            rows.put(b.contract() + " " + b.label(), r);
        }
        for (var e : rows.entrySet()) {
            AikenLegs.Run r = e.getValue();
            String call = e.getKey().substring(r.contract().length() + 1);
            sb.append("| %s | %s | %,d | %,d | %s | %,d | %,d | %s | %s · %s |%n".formatted(r.contract(), call, r.julcCpu(), r.aikenCpu(),
                    pct(r.julcCpu(), r.aikenCpu()), r.julcMem(), r.aikenMem(), pct(r.julcMem(), r.aikenMem()), r.source(), digest(r.context())));
        }
        if (!AikenLegs.TRACES) sb.append(requireKeyCost(rows));
        Path out = AikenLegs.AIKEN_CLASSES.getParent().getParent().getParent().resolve("aiken-parity/measurements.md");
        try {
            Files.createDirectories(out.getParent());
            Files.writeString(out, sb.toString());
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        System.out.println("[aiken parity] sizes and budgets (" + out + "):\n" + sb);
    }

    /**
     * #230 review round 4 (D7): what keeping the transition {@code require} keys costs the deployable script. The default
     * build ({@code -t compact}, no check names) against the same project built {@code -t silent} (every message dropped,
     * as the default build was before): each contract's size, and each budget row's input evaluated on the silent script
     * (the context retargeted to its hash; an accepted run takes no failing branch, so its budget differs only by how the
     * messages change the compiled code).
     */
    static String requireKeyCost(TreeMap<String, AikenLegs.Run> rows) {
        try {
            var cc = AikenCompiler.locate(Path.of(AikenLegs.prop("joust.aiken.compiler")));
            var built = new java.util.HashMap<AikenCompiler.TraceLevel, Blueprint>();
            for (var level : new AikenCompiler.TraceLevel[]{AikenCompiler.TraceLevel.COMPACT, AikenCompiler.TraceLevel.SILENT}) {
                Path dir = Files.createTempDirectory("joust-aiken-cost-").resolve("project");
                AikenParityTest.copyProject(AikenLegs.keptProject(), dir);
                built.put(level, cc.build(dir, level));
            }
            var sb = new StringBuilder("The cost of the require keys: the default build (`-t compact`, no check names) against"
                    + " `-t silent`.\n\n| Contract | Silent bytes | Default bytes | Change |\n|---|---:|---:|---:|\n");
            var silent = new java.util.HashMap<String, org.julclang.core.Program>();
            var silentHash = new java.util.HashMap<String, byte[]>();
            var defaultHash = new java.util.HashMap<String, byte[]>();
            long ts = 0, td = 0;
            for (String c : AikenParityTest.CONTRACTS) {
                String name = AikenParityTest.module(c) + "." + AikenParityTest.module(c);
                Blueprint.Validator d = built.get(AikenCompiler.TraceLevel.COMPACT).validator(name);
                Blueprint.Validator q = built.get(AikenCompiler.TraceLevel.SILENT).validator(name);
                if (!d.hash().equals(scriptHash(c))) {
                    throw new IllegalStateException(c + ": the default build of the kept project is not the recorded script");
                }
                int a = size(d.compiledCode()), b = size(q.compiledCode());
                ts += b;
                td += a;
                sb.append("| %s | %,d | %,d | %s |%n".formatted(c, b, a, pct(b, a)));
                silent.put(c, org.julclang.core.flat.UplcFlatDecoder.decodeProgram(AikenLegs.unwrap(HexFormat.of().parseHex(q.compiledCode()))));
                silentHash.put(c, HexFormat.of().parseHex(q.hash()));
                defaultHash.put(c, HexFormat.of().parseHex(d.hash()));
            }
            sb.append("| **total** | %,d | %,d | %s |%n%n".formatted(ts, td, pct(ts, td)));
            sb.append("| Contract | Call | Silent CPU | Default CPU | CPU | Silent mem | Default mem | Mem |\n"
                    + "|---|---|---:|---:|---:|---:|---:|---:|\n");
            for (var e : rows.entrySet()) {
                AikenLegs.Run r = e.getValue();
                if (!silent.containsKey(r.contract())) continue;
                var ctx = org.julclang.state.testkit.ScriptContexts.retarget(r.context(), defaultHash.get(r.contract()), silentHash.get(r.contract()));
                var q = org.julclang.testkit.ValidatorTest.evaluate(silent.get(r.contract()), ctx);
                if (!q.isSuccess()) throw new IllegalStateException(e.getKey() + ": the silent script refuses the input the default one accepts: " + q);
                String call = e.getKey().substring(r.contract().length() + 1);
                long cpu = q.budgetConsumed().cpuSteps(), mem = q.budgetConsumed().memoryUnits();
                sb.append("| %s | %s | %,d | %,d | %s | %,d | %,d | %s |%n".formatted(r.contract(), call, cpu, r.aikenCpu(), pct(cpu, r.aikenCpu()),
                        mem, r.aikenMem(), pct(mem, r.aikenMem())));
            }
            return sb.append("\n").toString();
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    /** The recorded (default build's) script hash of contract {@code c}. */
    static String scriptHash(String c) {
        try {
            return com.bloxbean.cardano.client.util.HexUtil.encodeHexString(com.bloxbean.cardano.client.plutus.spec.PlutusV3Script.builder()
                    .cborHex(AikenLegs.aikenCborHex(c)).build().getScriptHash());
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    /** A named input of a call whose paths cost very differently: the accepted evaluation whose first argument is {@code argument}. */
    record Bench(String contract, String call, String label, long argument) {}

    /** Branches.walk recurses once per step: its short and its long path (#230 review round 3, Codex D6). */
    static final List<Bench> BENCHMARKS = List.of(
            new Bench("Branches", "Walk", "Walk(0)", 0),
            new Bench("Branches", "Walk", "Walk(40)", 40));

    /** The rank of a run's source: its contract's scenario classes in Scenarios.BY_CONTRACT order, then the method, then its order. */
    static final java.util.Comparator<AikenLegs.Run> ORDER = java.util.Comparator
            .comparingInt((AikenLegs.Run r) -> rank(r))
            .thenComparing(AikenLegs.Run::source)
            .thenComparingLong(AikenLegs.Run::seq);

    static int rank(AikenLegs.Run r) {
        var classes = Scenarios.BY_CONTRACT.getOrDefault(r.contract(), List.of());
        String cls = r.source().contains("#") ? r.source().substring(0, r.source().indexOf('#')) : r.source();
        for (int i = 0; i < classes.size(); i++) if (classes.get(i).getKey().equals(cls)) return i;
        return classes.size();
    }

    /** The redeemer's first field as an integer, or Long.MIN_VALUE. */
    static long argument(AikenLegs.Run r) {
        if (r.context() instanceof org.julclang.core.PlutusData.ConstrData sc && sc.fields().size() > 1
                && sc.fields().get(1) instanceof org.julclang.core.PlutusData.ConstrData red && !red.fields().isEmpty()
                && red.fields().get(0) instanceof org.julclang.core.PlutusData.IntData i) {
            return i.value().longValueExact();
        }
        return Long.MIN_VALUE;
    }

    /** The first 6 bytes of the SHA-256 of the context's CBOR: which transaction a row measured. */
    static String digest(org.julclang.core.PlutusData context) {
        try {
            byte[] h = java.security.MessageDigest.getInstance("SHA-256").digest(org.julclang.core.cbor.PlutusDataCborEncoder.encode(context));
            return HexFormat.of().formatHex(h, 0, 6);
        } catch (java.security.NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    /** The deployed bytes: the program in one CBOR byte string (the .plutus.json cborHex wraps it once more). */
    static int size(String cborHex) {
        byte[] outer = HexFormat.of().parseHex(cborHex);
        byte[] flat = AikenLegs.unwrap(outer);
        int len = flat.length;
        return len + (len < 24 ? 1 : len < 256 ? 2 : len < 65536 ? 3 : 5);
    }

    static String pct(long julc, long aiken) {
        return julc == 0 ? "" : "%+.1f %%".formatted(100.0 * (aiken - julc) / julc);
    }
}
