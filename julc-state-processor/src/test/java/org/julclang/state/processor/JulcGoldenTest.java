package org.julclang.state.processor;

import org.julclang.state.processor.gen.ValidatorGenerator;
import org.julclang.state.processor.ir.ContractIR;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.HexFormat;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * ADR-0026 D3a, review C10: the check-list recording added to {@link ValidatorGenerator} leaves the JuLC validator
 * byte-identical. {@code julc-golden/hashes.txt} pins, for 20 example contracts ({@code julc-golden/*.java.txt}, frozen
 * copies), the SHA-256 of the validator the generator wrote <i>before</i> the Aiken backend (the base of the stack,
 * {@code feat/aiken-m1a-module} @ 1e317092), without and with traces. Under JuLC 0.1.0-pre24 the ten that embed the
 * verifiers' script hashes (Armory, Dex, Locker, Market, Pot, Safes, StakedVault, Stall, Token, Treasury) were pinned
 * again: with pre22's MapVerifier and OutputVerifier hashes in place of pre24's, each validator is that base, byte for byte.
 */
class JulcGoldenTest {

    @Test
    void julcValidators_areTheBasesInBothTraceModes() throws Exception {
        var lines = AikenTestSupport.resource("julc-golden/hashes.txt").strip().split("\n");
        assertEquals(20, lines.length);
        var diffs = new ArrayList<String>();
        for (String line : lines) {
            String[] f = line.split(" ");
            ContractIR ir = AikenTestSupport.ir(f[0] + ".java", AikenTestSupport.resource("julc-golden/" + f[0] + ".java.txt"));
            ValidatorGenerator.recorded(ir);   // recording first must not change what is generated after
            if (!sha(ValidatorGenerator.generate(ir)).equals(f[1])) diffs.add(f[0] + " (no traces)");
            if (!sha(ValidatorGenerator.generate(ir, true)).equals(f[2])) diffs.add(f[0] + " (traces)");
        }
        assertTrue(diffs.isEmpty(), "the JuLC validator changed for " + diffs);
    }

    private static String sha(String s) throws Exception {
        return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(s.getBytes(StandardCharsets.UTF_8)));
    }
}
