package org.julclang.state.toolchain;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

/**
 * The two whole-corpus script-hash checks (JscV2HashStabilityTest's behaviour-neutral edits, JscFormatHashTest's
 * formatting and layouts), each split into {@link #PARTS} parts that run in test JVMs of their own (the hashTest task,
 * {@code maxParallelForks}): part k builds the examples whose index in {@link JscV2HashStabilityTest#examples()} is k
 * modulo {@link #PARTS}. Every example is built in exactly one part, with the same edits and layouts one whole run gives
 * it; {@link HashStabilityPartsTest} checks that the parts are {@code HashStabilityPart0Test} to
 * {@code HashStabilityPart<PARTS-1>Test}.
 */
abstract class HashStabilityPart {

    static final int PARTS = 3;

    abstract int part();

    /** The elements of {@code all} whose index is {@code part} modulo {@code parts}. */
    static List<Path> of(List<Path> all, int part, int parts) {
        if (parts < 1 || part < 0 || part >= parts) throw new IllegalArgumentException(part + " of " + parts);
        var out = new ArrayList<Path>();
        for (int i = part; i < all.size(); i += parts) out.add(all.get(i));
        return out;
    }

    // A part builds about a third of the examples (11 builds each, then 6): limits as the whole checks had.
    @Test
    @Timeout(value = 60, unit = TimeUnit.MINUTES)
    void behaviourNeutralEdits_leaveEveryScriptHash() throws Exception {
        JscV2HashStabilityTest.behaviourNeutralEdits(part(), PARTS);
    }

    @Test
    @Timeout(value = 40, unit = TimeUnit.MINUTES)
    void formattingAndLayouts_leaveEveryScriptHash() throws Exception {
        JscFormatHashTest.formattingAndLayouts(part(), PARTS);
    }
}
