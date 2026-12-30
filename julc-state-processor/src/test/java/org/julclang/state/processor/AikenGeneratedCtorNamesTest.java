package org.julclang.state.processor;

import org.julclang.state.aiken.AikenException;
import org.julclang.state.dsl.v2.JscV2;
import org.julclang.state.processor.gen.AikenBindingReader;
import org.julclang.state.processor.gen.AikenValidatorGenerator;
import org.julclang.state.processor.ir.ContractIR;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

/**
 * ADR-0026 r28 (decision 4 on M4b's refusals): a declared type named like one of the redeemer constructors the Aiken
 * validator generates ({@code CallBump} beside the action {@code bump}, {@code InitOpen} beside the owned init
 * {@code Account.open}). JuLC builds such a contract (its redeemer variants are {@code Bump} and {@code Open}).
 * <ul>
 *   <li>Before r28 the dsl kept the declared names, and the validator generator refused the contract (JSC1400, "the Aiken
 *       redeemer constructor CallBump of bump collides with a type of Names"): shown here with the binding's names put back
 *       as they were.</li>
 *   <li>Now the dsl writes those types {@code CallBump__} and {@code InitOpen__}, the processor derives the same names
 *       ({@link AikenBindingReader#generatedCtors}), and the contract builds with Aiken, I1 included.</li>
 * </ul>
 * AikenGeneratedCtorNamesFourWayTest (toolchain) runs the same contract on every leg.
 */
class AikenGeneratedCtorNamesTest {

    static final String JSC = """
            jsc 1
            package t.names

            type CallBump = { by: Int }
            type InitOpen = { first: Int }
            enum Kind { CallDeposit, Plain }

            contract Names {
              state { admin: Key, n: Int, lastKind: Kind }

              owned Account { owner: Key, saved: Int, note: InitOpen }

              init() {
                return { admin: caller, n: 0, lastKind: Plain }
              }

              action bump(c: CallBump, k: Kind) only admin {
                require(c.by > 0, "a positive step")
                return { ...state, n: n + c.by, lastKind: k }
              }

              owned init Account.open(first: Int) {
                require(first >= 0, "a first note of at least 0")
                return { owner: caller, saved: 0, note: InitOpen { first } }
              }

              owned action Account.deposit(k: Kind) only owner {
                const add = match k { CallDeposit => 2, Plain => 1 }
                return { ...state, saved: saved + add }
              }

              // The escape hatch every owned type needs (ADR-0003 r2).
              owned destroy Account.close() only owner {
                pay(owner, balance)
              }
            }
            """;

    @Test
    void typesNamedLikeGeneratedRedeemerConstructors_wereRefused_andNowBuild() throws Exception {
        var lowered = JscV2.lowerAiken(JSC, "Names.jsc");
        assertTrue(lowered.typesAk().contains("pub type CallBump__ {") && lowered.typesAk().contains("pub type InitOpen__ {")
                && lowered.typesAk().contains("  CallDeposit__\n"), lowered.typesAk());
        String java = lowered.lowered().java();
        ContractIR ir = AikenTestSupport.ir(lowered.lowered().javaPath(), java);
        assertEquals(Set.of("CallBump", "CallClose", "CallDeposit", "InitOpen"), AikenBindingReader.generatedCtors(ir));
        assertEquals(AikenBindingReader.generatedCtors(ir), JscV2.aikenRedeemerCtors(Map.of("t/names/Names.jsc", JSC), "t/names/Names.jsc"));

        // Before r28: the declared names kept, which the generator refuses.
        String before = lowered.bindingJson().replace("CallBump__", "CallBump").replace("InitOpen__", "InitOpen")
                .replace("CallDeposit__", "CallDeposit");
        var old = AikenBindingReader.parse(before.getBytes(StandardCharsets.UTF_8));
        var e = assertThrows(AikenException.class, () -> AikenValidatorGenerator.generate(ir, old, false));
        assertEquals("JSC1400", e.code());
        assertTrue(e.getMessage().contains("collides with a type of Names"), e.getMessage());

        // Now: it builds with Aiken, the wire check (I1) included.
        Path aiken = AikenTestSupport.aiken();
        Path emitted = AikenTestSupport.tempDir("joust-aiken-emitted-"), work = AikenTestSupport.tempDir("joust-aiken-work-");
        AikenTestSupport.write(emitted.resolve(lowered.typesPath()), lowered.typesAk());
        AikenTestSupport.write(emitted.resolve(lowered.transitionsPath()), lowered.transitionsAk());
        AikenTestSupport.write(emitted.resolve(lowered.bindingPath()), lowered.bindingJson());
        var r = AikenTestSupport.compile(List.of(AikenTestSupport.source(lowered.lowered().javaPath(), java)),
                List.of("-Ajoust.aiken.emitted=" + emitted, "-Ajoust.aiken.compiler=" + aiken, "-Ajoust.aiken.work=" + work));
        assertTrue(r.success(), r.errors().toString());
        assertTrue(Files.exists(r.out().resolve("META-INF/plutus/t/names/NamesValidator.plutus.json")), "its Aiken script");
    }
}
