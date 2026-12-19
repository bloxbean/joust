package org.julclang.state.processor;

import org.julclang.state.aiken.AikenException;
import org.julclang.state.processor.gen.AikenBindingReader;
import org.julclang.state.processor.gen.AikenValidatorGenerator;
import org.julclang.state.processor.gen.ClientGenerator;
import org.julclang.state.processor.gen.ValidatorGenerator;
import org.julclang.state.processor.ir.ContractIR;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * ADR-0026 M1, the processor side without the compiler: the holder, the recorded check list, the check-map refusal
 * (JSC1400), the selector's refusals (JSC1405), a missing compiler (JSC1401), and the marker kept equal to the dsl's.
 */
class AikenBackendTest {

    static final String COUNTER = """
            package t;
            import java.math.BigInteger;
            import org.julclang.core.types.JulcList;
            import org.julclang.state.api.*;
            @StateContract
            public class C {
                public record S(BigInteger n, byte[] owner) {}
                @Init public static S init(Ctx ctx) { return new S(BigInteger.ZERO, ctx.caller()); }
                @Action public static S bump(S s, BigInteger by) { return new S(s.n().add(by), s.owner()); }
                @Destroy @OnlyOwner public static JulcList<Payout> close(S s, Ctx ctx) { return Payouts.of(s.owner(), ctx.balance()); }
                @View public static BigInteger n(S s) { return s.n(); }
            }
            """;

    static final String TIMED = AikenTestSupport.marked(AikenTestSupport.resource("aiken/timed/Timed.java.txt"), null);

    // ------------------------------------------------------------------ the holder

    @Test
    void holder_hasTheDeclarationsAndNoValidator_andTheClientCompilesAgainstIt() {
        ContractIR ir = AikenTestSupport.ir("t/C.java", COUNTER);
        String holder = ValidatorGenerator.holder(ir);
        String julc = ValidatorGenerator.generate(ir);
        assertFalse(holder.contains("@MultiValidator") || holder.contains("@Entrypoint") || holder.contains("static boolean"), holder);
        assertTrue(holder.contains("The Aiken backend's holder (ADR-0026 D3)"), holder);
        // The same declarations and constants as the JuLC validator, in the same order.
        for (String line : julc.lines().filter(l -> l.startsWith("    public record ") || l.startsWith("    public sealed interface ")
                || l.startsWith("    static final ")).toList()) {
            assertTrue(holder.contains(line + "\n"), "holder lacks: " + line);
        }
        String client = ClientGenerator.generate(ir);
        var r = AikenTestSupport.compile(List.of(AikenTestSupport.source("t/C.java", COUNTER),
                AikenTestSupport.source("t/CValidator.java", holder), AikenTestSupport.source("t/CClient.java", client)), List.of(), List.of());
        assertTrue(r.success(), r.errors().toString());
        assertTrue(Files.exists(r.out().resolve("t/CClient.class")));
    }

    // ------------------------------------------------------------------ the recorded check list (D3a)

    @Test
    void recordedChecks_forACounter() {
        var checks = ValidatorGenerator.checks(AikenTestSupport.ir("t/C.java", COUNTER));
        var expected = new LinkedHashMap<String, List<String>>();
        expected.put("mint:BurnInstance", List.of("onlyBurns"));
        expected.put("mint:CreateInstance", List.of("seedSpent", "mintsExactlyOne", "uniqueOutput", "stateAddress", "noRefScript",
                "ctxValid", "run:init", "datum", "datumFits", "exactValue"));
        expected.put("spend:Bump", List.of("ownInput", "instanceId", "kind:instance", "inlineDatum", "run:bump", "continues"));
        expected.put("spend:Close", List.of("ownInput", "instanceId", "kind:instance", "inlineDatum", "signed:owner", "ctxValid",
                "run:close", "allocated", "burned", "paid"));
        assertEquals(expected, checks);
    }

    @Test
    void recordedChecks_carryJulcsTraceNames() {
        var rec = ValidatorGenerator.recorded(AikenTestSupport.ir("t/C.java", COUNTER));
        var create = names(rec.get("mint:CreateInstance"));
        assertEquals("create: shapeOk", create.get("stateAddress"));
        assertEquals("create: shapeOk", create.get("noRefScript"));
        assertEquals("create: datumOk", create.get("datumFits"));
        assertEquals(null, create.get("uniqueOutput"));   // a statement, not a traced conjunct
        assertEquals("Close: signed_owner", names(rec.get("spend:Close")).get("signed:owner"));
        assertEquals(null, names(rec.get("spend:Close")).get("kind:instance"));
    }

    private static Map<String, String> names(List<ValidatorGenerator.Check> cs) {
        var m = new LinkedHashMap<String, String>();
        for (var c : cs) m.put(c.id(), c.trace());
        return m;
    }

    @Test
    void recordedChecks_timeWindowPayableAndAPayingAction() {
        var checks = ValidatorGenerator.checks(AikenTestSupport.ir("t/aiken/Timed.java", TIMED));
        assertEquals(List.of("seedSpent", "mintsExactlyOne", "uniqueOutput", "stateAddress", "noRefScript", "ctxValid", "run:init",
                "datum", "datumFits", "exactValue"), checks.get("mint:CreateInstance"));
        assertEquals(List.of("ownInput", "instanceId", "kind:instance", "inlineDatum", "after:start", "ctxValid", "run:fund",
                "continues"), checks.get("spend:Fund"));
        assertEquals(List.of("ownInput", "instanceId", "kind:instance", "inlineDatum", "signed:owner", "before:end", "ctxValid",
                "run:skim", "payouts:result", "continues:paying", "paid"), checks.get("spend:Skim"));
    }

    @Test
    void recordedChecks_initWithoutCtx_recordsItsConstantConjunct() {
        String src = COUNTER.replace("@Init public static S init(Ctx ctx) { return new S(BigInteger.ZERO, ctx.caller()); }",
                "@Init public static S init(byte[] owner) { return new S(BigInteger.ZERO, owner); }");
        var create = ValidatorGenerator.checks(AikenTestSupport.ir("t/C.java", src)).get("mint:CreateInstance");
        assertTrue(create.contains("true") && !create.contains("ctxValid"), create.toString());
    }

    @Test
    void recordedChecks_unportedFeatures_keepTheirOwnIdentifiers() {
        String src = COUNTER.replace("@View public static BigInteger n(S s)",
                "@Invariant public static boolean nonNegative(S s) { return s.n().compareTo(BigInteger.ZERO) >= 0; }\n"
                        + "    @View public static BigInteger n(S s)");
        var checks = ValidatorGenerator.checks(AikenTestSupport.ir("t/C.java", src));
        assertTrue(checks.get("mint:CreateInstance").contains("invariant:nonNegative"), checks.toString());
        assertTrue(checks.get("spend:Bump").contains("invariant:nonNegative"), checks.toString());
    }

    @Test
    void recordedChecks_aConjunctNothingRecords_isKeptAsCheckLocal() {
        // An asset-aware contract's arms are not instrumented check by check (M2): their conjuncts are kept as check:<local>.
        String src = COUNTER.replace("@Action public static S bump(S s, BigInteger by)",
                "@Action public static S bump(S s, BigInteger by, Ctx ctx, Funds funds)");
        var checks = ValidatorGenerator.checks(AikenTestSupport.ir("t/C.java", src));
        assertTrue(checks.get("mint:CreateInstance").contains("assets"), checks.toString());
        assertTrue(checks.get("mint:CreateInstance").stream().anyMatch(s -> s.startsWith("check:")), checks.toString());
    }

    @Test
    void recordingDoesNotChangeTheJulcValidator() {
        ContractIR ir = AikenTestSupport.ir("t/C.java", COUNTER);
        String before = ValidatorGenerator.generate(ir);
        ValidatorGenerator.checks(ir);
        assertEquals(before, ValidatorGenerator.generate(ir));
        assertEquals(ValidatorGenerator.generate(ir, true), ValidatorGenerator.generate(ir, true));
    }

    // ------------------------------------------------------------------ the check map and the classification (JSC1400)

    @Test
    void anIdentifierWithNoTwin_isRefusedNamingIt() throws Exception {
        Path emitted = AikenTestSupport.tempDir("joust-aiken-emitted-");
        String java = AikenTestSupport.counter2(emitted);
        ContractIR ir = AikenTestSupport.ir("t/aiken/Counter2.java", java);
        var binding = AikenBindingReader.parse(Files.readAllBytes(emitted.resolve(AikenBindingReader.path("t.aiken.Counter2"))));
        var recorded = new LinkedHashMap<>(ValidatorGenerator.recorded(ir));
        var close = new ArrayList<>(recorded.get("spend:Close"));
        close.add(new ValidatorGenerator.Check("check:mystery", "Close: mystery"));
        recorded.put("spend:Close", close);
        var e = assertThrows(AikenException.class, () -> AikenValidatorGenerator.generate(ir, binding, recorded, false));
        assertEquals("JSC1400", e.code());
        assertTrue(e.getMessage().contains("check:mystery") && e.getMessage().contains("spend:Close"), e.getMessage());

        // An arm the generator has no twin for at all (a lifecycle redeemer of a later milestone) is refused too.
        var other = new LinkedHashMap<>(ValidatorGenerator.recorded(ir));
        other.put("mint:CreateIntent", List.of(new ValidatorGenerator.Check("createIntent", null)));
        var e2 = assertThrows(AikenException.class, () -> AikenValidatorGenerator.generate(ir, binding, other, false));
        assertTrue(e2.getMessage().contains("mint:CreateIntent"), e2.getMessage());
    }

    @Test
    void aRefusedComponent_isJsc1400NamingIt() {
        String src = COUNTER.replace("@View public static BigInteger n(S s)",
                "@Invariant public static boolean nonNegative(S s) { return s.n().compareTo(BigInteger.ZERO) >= 0; }\n"
                        + "    @View public static BigInteger n(S s)");
        var e = assertThrows(AikenException.class, () -> AikenValidatorGenerator.classify(AikenTestSupport.ir("t/C.java", src)));
        assertEquals("JSC1400", e.code());
        assertTrue(e.getMessage().contains("ContractIR.invariants") && e.getMessage().contains("not supported by the Aiken backend yet"),
                e.getMessage());

        String timeless = COUNTER.replace("@Action public static S bump(S s, BigInteger by)",
                "@Action public static S bump(S s, BigInteger by, Ctx ctx, Funds funds)");
        var e2 = assertThrows(AikenException.class, () -> AikenValidatorGenerator.classify(AikenTestSupport.ir("t/C.java", timeless)));
        assertTrue(e2.getMessage().contains("TransitionIR.hasFunds of C.bump"), e2.getMessage());
    }

    @Test
    void m1Contracts_areClassifiedSupported() {
        AikenValidatorGenerator.classify(AikenTestSupport.ir("t/C.java", COUNTER));
        AikenValidatorGenerator.classify(AikenTestSupport.ir("t/aiken/Timed.java", TIMED));
    }

    // ------------------------------------------------------------------ the selector (JSC1405) and the compiler (JSC1401)

    static final String NO_COMPILER = "-Ajoust.aiken.compiler=/nonexistent/joust-test/aiken";

    static AikenTestSupport.Result compileCounter2(String java, String... options) {
        return AikenTestSupport.compile(List.of(AikenTestSupport.source("t/aiken/Counter2.java", java)), List.of(options));
    }

    @Test
    void markedContract_withoutABindingFile_isJsc1405() {
        Path emitted = AikenTestSupport.tempDir("joust-aiken-emitted-");
        var r = compileCounter2(AikenTestSupport.counter2Java("ab".repeat(32)), "-Ajoust.aiken.emitted=" + emitted, NO_COMPILER);
        assertTrue(r.hasError("error[JSC1405]") && r.hasError("no binding file for t.aiken.Counter2"), r.errors().toString());
        // Holder and client are still written, so the rest of the build reports only the refusal.
        assertTrue(Files.exists(r.out().resolve("t/aiken/Counter2Validator.java")));
    }

    @Test
    void markedContract_whoseBindingChanged_isJsc1405() throws Exception {
        Path emitted = AikenTestSupport.tempDir("joust-aiken-emitted-");
        String java = AikenTestSupport.counter2(emitted);
        Path binding = emitted.resolve(AikenBindingReader.path("t.aiken.Counter2"));
        Files.writeString(binding, Files.readString(binding).replace("\"function\": \"reset\"", "\"function\": \"reset2\""));
        var r = compileCounter2(java, "-Ajoust.aiken.emitted=" + emitted, NO_COMPILER);
        assertTrue(r.hasError("error[JSC1405]") && r.hasError("stale output of an earlier generateJsc"), r.errors().toString());
    }

    @Test
    void markedContract_whoseModuleChanged_isJsc1405() throws Exception {
        Path emitted = AikenTestSupport.tempDir("joust-aiken-emitted-");
        String java = AikenTestSupport.counter2(emitted);
        Files.writeString(emitted.resolve("lib/t/aiken/counter2/types.ak"), "pub type State {\n  count: Int,\n}\n");
        var r = compileCounter2(java, "-Ajoust.aiken.emitted=" + emitted, NO_COMPILER);
        assertTrue(r.hasError("error[JSC1405]") && r.hasError("types.ak is not the one the binding"), r.errors().toString());
    }

    @Test
    void aBindingForAnUnmarkedContract_isJsc1405() {
        Path emitted = AikenTestSupport.tempDir("joust-aiken-emitted-");
        AikenTestSupport.counter2(emitted);
        var r = compileCounter2(AikenTestSupport.counter2Java(null), "-Ajoust.aiken.emitted=" + emitted);
        assertTrue(r.hasError("error[JSC1405]") && r.hasError("has no Aiken marker"), r.errors().toString());
        // The unmarked contract is a JuLC one: its validator is generated as always.
        assertTrue(r.out().resolve("t/aiken/Counter2Validator.java").toFile().exists());
    }

    @Test
    void markedContract_withoutTheEmittedOption_isJsc1405_andWithoutACompiler_Jsc1401() {
        var r = compileCounter2(AikenTestSupport.counter2Java("ab".repeat(32)), NO_COMPILER);
        assertTrue(r.hasError("error[JSC1405]") && r.hasError("no binding directory"), r.errors().toString());
        assertTrue(r.hasError("error[JSC1401]"), r.errors().toString());
    }

    @Test
    void markedContract_inAJulcBuild_isJsc1405() {
        Path emitted = AikenTestSupport.tempDir("joust-aiken-emitted-");
        String java = AikenTestSupport.counter2(emitted);
        var r = compileCounter2(java, "-Ajoust.onchain=julc", "-Ajoust.aiken.emitted=" + emitted, NO_COMPILER);
        assertTrue(r.hasError("error[JSC1405]") && r.hasError("chose -Ajoust.onchain=julc"), r.errors().toString());
    }

    @Test
    void markedContract_withNoCompiler_isJsc1401() {
        Path emitted = AikenTestSupport.tempDir("joust-aiken-emitted-");
        String java = AikenTestSupport.counter2(emitted);
        var r = compileCounter2(java, "-Ajoust.aiken.emitted=" + emitted, NO_COMPILER);
        assertTrue(r.hasError("error[JSC1401]") && r.hasError("/nonexistent/joust-test/aiken"), r.errors().toString());
        assertFalse(r.hasError("JSC1405") || r.hasError("JSC1400"), r.errors().toString());
        assertFalse(Files.exists(r.out().resolve("META-INF/plutus/Counter2Validator.plutus.json")));
    }

    @Test
    void markedContract_withAnUnsupportedFeature_isJsc1400() {
        Path emitted = AikenTestSupport.tempDir("joust-aiken-emitted-");
        String java = AikenTestSupport.counter2(emitted).replace("    // Counter2.jsc:25:3",
                "    @Invariant public static boolean nonNegative(State s) { return s.count().compareTo(BigInteger.ZERO) >= 0; }\n\n"
                        + "    // Counter2.jsc:25:3").replace("import org.julclang.state.api.Init;",
                "import org.julclang.state.api.Init;\nimport org.julclang.state.api.Invariant;");
        var r = compileCounter2(java, "-Ajoust.aiken.emitted=" + emitted, NO_COMPILER);
        assertTrue(r.hasError("error[JSC1400]") && r.hasError("invariants"), r.errors().toString());
    }

    @Test
    void theMarker_isTheDsls() throws Exception {
        Class<?> dsl = Class.forName("org.julclang.state.dsl.v2.JscV2");
        java.lang.reflect.Field f;
        try {
            f = dsl.getField("AIKEN_MARKER");
        } catch (NoSuchFieldException e) {
            Assumptions.abort("julc-state-dsl has no AIKEN_MARKER yet (ADR-0026 M1 dsl PR not merged)");
            return;
        }
        assertEquals(f.get(null), AikenBackend.AIKEN_MARKER);
    }

    @Test
    void theBindingsSchema_isTheDsls() throws Exception {
        Class<?> binding;
        try {
            binding = Class.forName("org.julclang.state.dsl.v2.AikenBinding");
        } catch (ClassNotFoundException e) {
            Assumptions.abort("julc-state-dsl has no AikenBinding yet (ADR-0026 M1 dsl PR not merged)");
            return;
        }
        var f = binding.getDeclaredField("SCHEMA");
        f.setAccessible(true);
        assertEquals(f.get(null), AikenBindingReader.SCHEMA);
    }

    @Test
    void bindingReader_refusesAnotherSchema() {
        var e = assertThrows(IllegalArgumentException.class, () -> AikenBindingReader.parse(
                "{\"schema\": \"joust.aiken.binding/9\"}".getBytes(StandardCharsets.UTF_8)));
        assertTrue(e.getMessage().contains("joust.aiken.binding/9"), e.getMessage());
    }

    @Test
    void bindingReader_checksTheBindingAgainstTheStateIr() throws Exception {
        Path emitted = AikenTestSupport.tempDir("joust-aiken-emitted-");
        String java = AikenTestSupport.counter2(emitted, s -> s.replace("{\"java\": \"by\"", "{\"java\": \"amount\""));
        ContractIR ir = AikenTestSupport.ir("t/aiken/Counter2.java", java);
        var b = AikenBindingReader.parse(Files.readAllBytes(emitted.resolve(AikenBindingReader.path("t.aiken.Counter2"))));
        var e = assertThrows(IllegalStateException.class, () -> AikenBindingReader.verify(b, ir));
        assertTrue(e.getMessage().contains("increment") && e.getMessage().contains("internal error"), e.getMessage());
    }
}
