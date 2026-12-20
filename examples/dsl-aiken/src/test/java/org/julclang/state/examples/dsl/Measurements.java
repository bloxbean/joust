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
 * in its CBOR byte string, the bytes a reference script holds); budgets are each call's first accepted evaluation in the
 * scenarios (its happy path), on both legs: the same script context, the JuLC script's with its own hash. Written to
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
        sb.append("| Contract | Call | JuLC CPU | Aiken CPU | CPU | JuLC mem | Aiken mem | Mem |\n|---|---|---:|---:|---:|---:|---:|---:|\n");
        Map<String, AikenLegs.Run> first = new LinkedHashMap<>();
        for (AikenLegs.Run r : runs) {
            if (r.aiken() && r.julc()) first.putIfAbsent(r.contract() + " " + r.call(), r);
        }
        var sorted = new TreeMap<String, AikenLegs.Run>(first);
        for (AikenLegs.Run r : sorted.values()) {
            sb.append("| %s | %s | %,d | %,d | %s | %,d | %,d | %s |%n".formatted(r.contract(), r.call(), r.julcCpu(), r.aikenCpu(),
                    pct(r.julcCpu(), r.aikenCpu()), r.julcMem(), r.aikenMem(), pct(r.julcMem(), r.aikenMem())));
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
