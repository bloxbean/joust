package org.julclang.state.processor;

import org.julclang.state.dsl.v2.JscV2;
import org.julclang.state.processor.gen.AikenBindingReader;
import org.junit.jupiter.api.Test;

import java.util.TreeSet;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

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

    /**
     * #262 V1000: every name the validator imports unqualified (AikenValidatorGenerator.IMPORTS) is reserved (a declared
     * type or variant of the name is written {@code X__}) or refused by the checker, as a type and as a variant: a declared
     * one would otherwise meet the import in the validator module (Certificate, Publishing, Voting, Proposing and
     * Withdrawing did: JSC1404).
     */
    @Test
    void everyUnqualifiedImportOfTheValidator_isReservedOrRefusedByTheChecker() {
        var neither = new java.util.ArrayList<String>();
        int reserved = 0, refused = 0;
        for (var names : org.julclang.state.processor.gen.AikenValidatorGenerator.IMPORTS.values()) {
            for (String n : names) {
                if (AikenBindingReader.AIKEN_RESERVED_TYPES.contains(n)) {
                    reserved++;
                    continue;
                }
                for (boolean variant : java.util.List.of(false, true)) {
                    String decl = variant ? "enum Mode { " + n + ", Other }" : "type " + n + " = { a: Int }";
                    String src = "jsc 1\npackage t.v\n\n" + decl + "\n\ncontract C {\n  state { owner: Key, n: Int }\n"
                            + "  init() {\n    return { owner: caller, n: 0 }\n  }\n  destroy close() only owner {\n    pay(owner, balance)\n  }\n}\n";
                    // The same program with a neutral name lowers: a refusal is the name's.
                    JscV2.lowerAiken(src.replace(n + ",", "Zebra,").replace("type " + n + " ", "type Zebra "), "C.jsc");
                    try {
                        JscV2.lowerAiken(src, "C.jsc");
                        neither.add(n + (variant ? " (variant)" : " (type)"));
                    } catch (RuntimeException e) {
                        refused++;
                    }
                }
            }
        }
        assertEquals(java.util.List.of(), neither, "unqualified imports neither reserved nor refused");
        assertTrue(reserved > 0 && refused > 0, reserved + " reserved, " + refused + " refused");
        for (String n : java.util.List.of("Certificate", "Publishing", "Voting", "Proposing", "Withdrawing")) {
            assertTrue(AikenBindingReader.AIKEN_RESERVED_TYPES.contains(n), n);
        }
    }
}
