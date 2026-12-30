package org.julclang.state.processor;

import org.julclang.state.testkit.RawKindCases;
import org.junit.jupiter.api.Test;

import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.*;

/**
 * #253 r7 C-kind, the gate's half: the processor gate's refuse-more position and its crossed-case position give the own
 * state's class-2 position only where the spent input's token kind is the arm's own kind (RawKindCases, on the real
 * descriptions the testkit copies).
 */
class AikenRawContextGateKindTest {
    static final Path DIR = Path.of("../julc-state-testkit/src/test/resources/raw-kind");

    @Test
    void refuseMore_theOwnStatesPosition_onlyWhereTheTokenKindIsTheArmsOwn() {
        var bad = RawKindCases.mismatches(RawKindCases.descriptions(DIR),
                (c, d) -> AikenRawContextGate.datumPosition(c.variant(), c.context(), d, null));
        assertTrue(bad.isEmpty(), String.join("\n", bad));
    }

    @Test
    void crossed_theOwnStatesPosition_onlyWhereTheTokenKindIsTheArmsOwn() {
        var bad = RawKindCases.mismatches(RawKindCases.descriptions(DIR), (c, d) -> {
            var p = AikenRawContextGate.crossedPosition(c.variant(), c.context(), d, null, null);
            return p == null ? null : p.description();
        });
        assertTrue(bad.isEmpty(), String.join("\n", bad));
    }
}
