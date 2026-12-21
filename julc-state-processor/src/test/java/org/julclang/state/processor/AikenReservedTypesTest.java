package org.julclang.state.processor;

import org.julclang.state.dsl.v2.JscV2;
import org.julclang.state.processor.gen.AikenBindingReader;
import org.junit.jupiter.api.Test;

import java.util.TreeSet;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * r27: the processor's I1 check pairs a declared type's Java name with its Aiken name by the dsl's rule (a name the
 * generated Aiken keeps for itself is written with {@code __}). The two modules hold the reserved set each (the dsl has no
 * project dependency), so they must be the same set.
 */
class AikenReservedTypesTest {

    @Test
    void theProcessorsReservedTypeNames_areTheDsls() {
        assertEquals(new TreeSet<>(JscV2.aikenReservedTypes()), new TreeSet<>(AikenBindingReader.AIKEN_RESERVED_TYPES));
        for (String n : JscV2.aikenReservedTypes()) assertEquals(n + "__", AikenBindingReader.ownTypeName(n, java.util.Set.of()), n);
        assertEquals("Line", AikenBindingReader.ownTypeName("Line", java.util.Set.of()));
        assertEquals("CallBump__", AikenBindingReader.ownTypeName("CallBump", java.util.Set.of("CallBump")));
        assertEquals("Deposit_Note", AikenBindingReader.ownTypeName("Deposit__Note", java.util.Set.of("Deposit__Note")));
    }
}
