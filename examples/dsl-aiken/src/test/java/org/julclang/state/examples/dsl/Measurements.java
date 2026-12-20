package org.julclang.state.examples.dsl;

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
        Path out = AikenLegs.AIKEN_CLASSES.getParent().getParent().getParent().resolve("aiken-parity/measurements.md");
        try {
            Files.createDirectories(out.getParent());
            Files.writeString(out, sb.toString());
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        System.out.println("[aiken parity] sizes and budgets (" + out + "):\n" + sb);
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
