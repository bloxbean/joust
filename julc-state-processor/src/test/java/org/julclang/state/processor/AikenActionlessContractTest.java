package org.julclang.state.processor;

import org.julclang.processor.JulcAnnotationProcessor;
import org.julclang.state.aiken.Blueprint;
import org.julclang.state.aiken.Json;
import org.julclang.state.dsl.v2.JscV2;
import org.julclang.state.processor.gen.AikenBindingReader;
import org.julclang.state.processor.gen.AikenValidatorGenerator;
import org.julclang.state.processor.gen.AikenWireCheck;
import org.julclang.state.processor.ir.ContractIR;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

/**
 * ADR-0026 r28 (M4b, the coordinator's decision on item 7): a {@code .jsc} contract with an init and views but no action
 * or destroy builds on both backends. Before r28 the Aiken validator generator refused it (JSC1400, "a contract without
 * actions or destroys": review C9 on #238, its state type would be in no blueprint handler, so the wire check I1 could not
 * see it).
 * <p>
 * JuLC's validator for it has no {@code Calls} and no SPEND entrypoint ({@code ValidatorGenerator.spendSection}), so its
 * multi-validator dispatch fails every spend at the script info's tag, with the dispatch's fallback {@code Error}:
 * untraced in either build, before the datum, the redeemer, the own input or its token is read. The Aiken validator's
 * spend handler does the same ({@code fail}, reading nothing); its datum argument keeps the state's type (uncast), so the
 * state is in the blueprint and I1 walks it against the description's {@code x-joust.state}. The toolchain's
 * AikenActionlessFourWayTest evaluates spends of both on well-typed and malformed datums and wrong token kinds, in both
 * builds, and reads the contract from another.
 */
class AikenActionlessContractTest {

    static final String JSC = """
            jsc 1
            package t.still

            contract Still {
              state { owner: Key, n: Int }

              init(n: Int) {
                return { owner: caller, n }
              }

              view value(): Int = n
            }
            """;

    @Test
    @SuppressWarnings("unchecked")
    void aContractWithoutActionsOrDestroys_buildsOnBothBackends() throws Exception {
        var lowered = JscV2.lowerAiken(JSC, "Still.jsc");   // the checker and the Aiken gate admit it
        String java = lowered.lowered().java();
        // JuLC builds it.
        var julc = AikenTestSupport.compile(List.of(AikenTestSupport.source("t/still/Still.java", JscV2.lower(JSC, "Still.jsc").java())),
                List.of(), List.of(new JoustProcessor(), new JulcAnnotationProcessor()));
        assertTrue(julc.success(), julc.errors().toString());
        assertTrue(Files.exists(julc.out().resolve("META-INF/plutus/t/still/StillValidator.plutus.json")), "its JuLC script");

        // The Aiken validator generator writes a spend handler that fails, reading nothing, and no Calls.
        ContractIR ir = AikenTestSupport.ir(lowered.lowered().javaPath(), java);
        assertTrue(ir.spendTransitions().isEmpty());
        var binding = AikenBindingReader.parse(lowered.bindingJson().getBytes(StandardCharsets.UTF_8));
        var out = AikenValidatorGenerator.generate(ir, binding, false);
        assertTrue(out.source().contains("  spend(\n    _datum: Option<State>,\n    _redeemer: Data,\n    _own_ref: OutputReference,\n"
                + "    _self: Transaction,\n  ) {\n"), out.source());
        assertTrue(out.source().contains("    fail\n  }\n"), out.source());
        assertFalse(out.source().contains("pub type Calls"), out.source());
        assertTrue(out.calls().isEmpty());

        // It builds with Aiken, the wire check (I1) included: the state is the spend handler's datum.
        Path aiken = AikenTestSupport.aiken();
        Path emitted = AikenTestSupport.tempDir("joust-aiken-emitted-"), work = AikenTestSupport.tempDir("joust-aiken-work-");
        AikenTestSupport.write(emitted.resolve(lowered.typesPath()), lowered.typesAk());
        AikenTestSupport.write(emitted.resolve(lowered.transitionsPath()), lowered.transitionsAk());
        AikenTestSupport.write(emitted.resolve(lowered.bindingPath()), lowered.bindingJson());
        var r = AikenTestSupport.compile(List.of(AikenTestSupport.source(lowered.lowered().javaPath(), java)),
                List.of("-Ajoust.aiken.emitted=" + emitted, "-Ajoust.aiken.compiler=" + aiken, "-Ajoust.aiken.work=" + work));
        assertTrue(r.success(), r.errors().toString());
        String script = Files.readString(r.out().resolve("META-INF/plutus/t/still/StillValidator.plutus.json"));
        assertTrue(script.contains("cborHex"), "its Aiken script");

        // I1 on it: the built outputs pass; a spend redeemer that is not opaque Data, a state of another shape in the
        // blueprint's datum, and a description without x-joust.state are each refused.
        Path plutus;
        try (var files = Files.walk(work)) {
            plutus = files.filter(f -> f.getFileName().toString().equals("plutus.json")).findFirst().orElseThrow();
        }
        String bp = Files.readString(plutus), desc = Files.readString(r.out().resolve("META-INF/joust/t.still.Still.json"));
        wireCheck(out, binding, bp, desc);
        Map<String, Object> redeemerState = Json.object(bp);
        String stateKey = ((Map<String, Object>) redeemerState.get("definitions")).keySet().stream().filter(k -> k.endsWith("/State"))
                .findFirst().orElseThrow();
        spendSchema(redeemerState, "redeemer").put("schema", Map.of("$ref", "#/definitions/" + stateKey.replace("~", "~0").replace("/", "~1")));
        var e1 = assertThrows(IllegalStateException.class, () -> wireCheck(out, binding, Json.write(redeemerState), desc));
        assertTrue(e1.getMessage().contains("spend redeemer is not opaque Data"), e1.getMessage());
        Map<String, Object> intDatum = Json.object(bp);
        spendSchema(intDatum, "datum").put("schema", Map.of("$ref", "#/definitions/Int"));
        assertThrows(IllegalStateException.class, () -> wireCheck(out, binding, Json.write(intDatum), desc));
        Map<String, Object> noState = Json.object(desc);
        ((Map<String, Object>) noState.get("x-joust")).remove("state");
        var e3 = assertThrows(IllegalStateException.class, () -> wireCheck(out, binding, bp, Json.write(noState)));
        assertTrue(e3.getMessage().contains("x-joust.state"), e3.getMessage());
    }

    static void wireCheck(AikenValidatorGenerator.Output out, AikenBindingReader.Binding binding, String bp, String desc) {
        AikenWireCheck.check(Blueprint.parse(bp), out.blueprintName(), desc, binding, out.lifecycle(), out.calls(), out.types(),
                out.generatedCtors());
    }

    @SuppressWarnings("unchecked")
    static Map<String, Object> spendSchema(Map<String, Object> bp, String which) {
        for (Object o : (List<Object>) bp.get("validators")) {
            var v = (Map<String, Object>) o;
            if (((String) v.get("title")).endsWith(".spend")) return (Map<String, Object>) v.get(which);
        }
        throw new AssertionError("no spend handler");
    }
}
