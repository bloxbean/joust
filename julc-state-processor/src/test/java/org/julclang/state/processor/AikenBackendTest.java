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

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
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
                "ctxValid:0:fixed", "run:init", "datum", "datumFits", "exactValue:minAda+received"));
        expected.put("spend:Bump", List.of("ownInput", "instanceId", "kind:instance", "inlineDatum", "run:bump", "continues:in"));
        expected.put("spend:Close", List.of("ownInput", "instanceId", "kind:instance", "inlineDatum", "signed:owner", "ctxValid:in:fixed",
                "run:close", "allocated:in+received", "burned", "paid"));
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
        assertEquals(List.of("seedSpent", "mintsExactlyOne", "uniqueOutput", "stateAddress", "noRefScript", "ctxValid:0:payable",
                "run:init", "datum", "datumFits", "exactValue:minAda+received"), checks.get("mint:CreateInstance"));
        assertEquals(List.of("ownInput", "instanceId", "kind:instance", "inlineDatum", "after:start", "ctxValid:in-minAda:payable",
                "run:fund", "continues:in+received"), checks.get("spend:Fund"));
        assertEquals(List.of("ownInput", "instanceId", "kind:instance", "inlineDatum", "signed:owner", "before:end",
                "ctxValid:in-minAda:fixed", "run:skim", "payouts:result", "continues:in+received-payouts", "paid"), checks.get("spend:Skim"));
    }

    @Test
    void operands_abbreviateTheJulcExpressions_andKeepAnUnknownOneVerbatim() {
        assertEquals("0", ValidatorGenerator.operand("BigInteger.ZERO"));
        assertEquals("in-minAda", ValidatorGenerator.operand("inLovelace.subtract(MIN_ADA)"));
        assertEquals("minAda", ValidatorGenerator.operand("MIN_ADA.add(BigInteger.ZERO)"));
        assertEquals("minAda+received", ValidatorGenerator.operand("MIN_ADA.add(cr.ctx().received())"));
        assertEquals("in+received-payouts", ValidatorGenerator.operand("inLovelace.add(r.ctx().received()).subtract(Payouts.total(payouts))"));
        assertEquals("in-payouts", ValidatorGenerator.operand("inLovelace.add(BigInteger.ZERO).subtract(Payouts.total(payouts))"));
        // Review C15: anything else is outside the token namespace, and nothing collides with a token by normalisation.
        assertEquals("?inLovelace.multiply(TWO)", ValidatorGenerator.operand("inLovelace.multiply(TWO)"));
        assertEquals("?in", ValidatorGenerator.operand("in"));
        assertEquals("?inLovelace.add(received)", ValidatorGenerator.operand("inLovelace.add(received)"));
        assertEquals("?inLovelace.add(x.ctx().received())", ValidatorGenerator.operand("inLovelace.add(x.ctx().received())"));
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
    void recordedChecks_assetAwareArms_areInstrumentedCheckByCheck() {
        // ADR-0026 M2: an asset-aware contract's arms record each conjunct under its own identifier (no check:<local>),
        // the settlement as its parts.
        String src = COUNTER.replace("@Action public static S bump(S s, BigInteger by)",
                "@Action public static S bump(S s, BigInteger by, Ctx ctx, Funds funds)");
        var checks = ValidatorGenerator.checks(AikenTestSupport.ir("t/C.java", src));
        assertEquals(List.of("assets", "seedSpent", "mintsExactlyOne", "uniqueOutput", "stateAddress", "noRefScript",
                "ctxValid:0:fixed", "run:init", "datum", "datumFits", "valueExact:minAda+received"), checks.get("mint:CreateInstance"));
        assertEquals(List.of("ownInput", "lifecycleToken", "kind:instance", "inlineDatum", "assets", "ctxValid:in-minAda:fixed",
                "run:bump", "settle:continue:received", "payouts:none"), checks.get("spend:Bump"));
        assertTrue(checks.values().stream().flatMap(List::stream).noneMatch(s -> s.startsWith("check:")), checks.toString());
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

    /** The Counter2 fixture's IR and binding. */
    record Fixture(ContractIR ir, AikenBindingReader.Binding binding) {}

    static Fixture fixture(String name) throws Exception {
        Path emitted = AikenTestSupport.tempDir("joust-aiken-emitted-");
        String contract = Character.toUpperCase(name.charAt(0)) + name.substring(1);
        String java = AikenTestSupport.fixture(name, emitted, s -> s);
        ContractIR ir = AikenTestSupport.ir("t/aiken/" + contract + ".java", java);
        var binding = AikenBindingReader.parse(Files.readAllBytes(emitted.resolve(AikenBindingReader.path("t.aiken." + contract))));
        return new Fixture(ir, binding);
    }

    @Test
    void droppingAnyRecordedCheck_orArm_isRefused() throws Exception {
        // Review V1/C8 (I3's "no surviving mutant"): the core checks of every arm come from the State IR, not the recorder.
        for (String name : List.of("counter2", "timed", "single", "closing", "bump", "ranged", "board", "feed", "dex", "pot", "stall", "payee")) {
            Fixture f = fixture(name);
            var full = ValidatorGenerator.recorded(f.ir());
            AikenValidatorGenerator.generate(f.ir(), f.binding(), full, false);
            for (String arm : full.keySet()) {
                var noArm = new LinkedHashMap<>(full);
                noArm.remove(arm);
                assertThrows(IllegalStateException.class, () -> AikenValidatorGenerator.generate(f.ir(), f.binding(), noArm, false),
                        name + ": without " + arm);
                var empty = new LinkedHashMap<>(full);
                empty.put(arm, List.of());
                assertThrows(IllegalStateException.class, () -> AikenValidatorGenerator.generate(f.ir(), f.binding(), empty, false),
                        name + ": " + arm + " empty");
                for (int i = 0; i < full.get(arm).size(); i++) {
                    var cs = new ArrayList<>(full.get(arm));
                    var dropped = cs.remove(i);
                    var mutant = new LinkedHashMap<>(full);
                    mutant.put(arm, cs);
                    var e = assertThrows(IllegalStateException.class, () -> AikenValidatorGenerator.generate(f.ir(), f.binding(), mutant, false),
                            name + ": " + arm + " without " + dropped.id());
                    assertTrue(e.getMessage().contains(dropped.id()) || (cs.isEmpty() && e.getMessage().contains("records no checks")),
                            e.getMessage());
                }
            }
        }
    }

    @Test
    void aCheckWithOtherOperands_isRefused() throws Exception {
        // Review V5: an operand change in the JuLC validator changes the identifier, which the IR's core list then lacks.
        Fixture f = fixture("timed");
        var recorded = new LinkedHashMap<>(ValidatorGenerator.recorded(f.ir()));
        var fund = new ArrayList<ValidatorGenerator.Check>();
        for (var ch : recorded.get("spend:Fund")) {
            fund.add(ch.id().equals("ctxValid:in-minAda:payable") ? new ValidatorGenerator.Check("ctxValid:in:payable", ch.trace()) : ch);
        }
        recorded.put("spend:Fund", fund);
        var e = assertThrows(IllegalStateException.class, () -> AikenValidatorGenerator.generate(f.ir(), f.binding(), recorded, false));
        assertTrue(e.getMessage().contains("ctxValid:in-minAda:payable"), e.getMessage());
    }

    @Test
    void aConflictingExtraCheck_isRefused() throws Exception {
        // Review C14: with the required identifiers intact, an extra of a known role with other operands is refused.
        Fixture f = fixture("timed");
        for (String extra : List.of("ctxValid:in:payable", "ctxValid:in-minAda:fixed", "continues:in+received+received", "continues:in",
                "signed:start", "run:skim")) {
            var recorded = new LinkedHashMap<>(ValidatorGenerator.recorded(f.ir()));
            var fund = new ArrayList<>(recorded.get("spend:Fund"));
            fund.add(new ValidatorGenerator.Check(extra, null));
            recorded.put("spend:Fund", fund);
            var e = assertThrows(IllegalStateException.class, () -> AikenValidatorGenerator.generate(f.ir(), f.binding(), recorded, false), extra);
            assertTrue(e.getMessage().contains(extra) && e.getMessage().contains("does not call for"), e.getMessage());
        }
    }

    @Test
    void aConflictingExtraM2Check_isRefused() throws Exception {
        // ADR-0026 M2: the plain-path checks of ADR-0009 come from the State IR too; one it does not call for is refused.
        Fixture f = fixture("board");
        for (String[] extra : List.of(new String[]{"spend:Audit", "quorum:members"}, new String[]{"spend:Audit", "authorized:keeper"},
                new String[]{"spend:Close", "invariant:someone"}, new String[]{"spend:Close", "quorumShape:members,need"},
                new String[]{"spend:Audit", "events"}, new String[]{"mint:CreateInstance", "paramsQuorum:params.auditor,params.boardQuorum"},
                new String[]{"spend:Audit", "reads:got"})) {
            var recorded = new LinkedHashMap<>(ValidatorGenerator.recorded(f.ir()));
            var cs = new ArrayList<>(recorded.get(extra[0]));
            cs.add(new ValidatorGenerator.Check(extra[1], null));
            recorded.put(extra[0], cs);
            var e = assertThrows(IllegalStateException.class, () -> AikenValidatorGenerator.generate(f.ir(), f.binding(), recorded, false),
                    extra[1]);
            assertTrue(e.getMessage().contains(extra[1]) && e.getMessage().contains("does not call for"), e.getMessage());
        }
    }

    @Test
    void aConflictingExtraAssetCheck_isRefused() throws Exception {
        // ADR-0026 M2: the asset path's checks come from the State IR too; another operand or an extra part is refused.
        for (String[] extra : List.of(new String[]{"dex", "spend:AddLiquidity", "settle:continue:0"},
                new String[]{"dex", "spend:AddLiquidity", "sends:none"}, new String[]{"dex", "spend:Close", "mint:result"},
                new String[]{"dex", "spend:Close", "accepted:result"}, new String[]{"dex", "mint:CreateInstance", "valueExact:minAda"},
                new String[]{"dex", "mint:CreateInstance", "funds:offered"}, new String[]{"pot", "spend:HandOver", "receives:in"},
                new String[]{"pot", "spend:HandOver", "funds:depositsIn"}, new String[]{"stall", "spend:Sell", "deposits:none"},
                new String[]{"dex", "mint:ByAction", "lifecycleToken"})) {
            Fixture f = fixture(extra[0]);
            var recorded = new LinkedHashMap<>(ValidatorGenerator.recorded(f.ir()));
            var cs = new ArrayList<>(recorded.get(extra[1]));
            cs.add(new ValidatorGenerator.Check(extra[2], null));
            recorded.put(extra[1], cs);
            var e = assertThrows(IllegalStateException.class, () -> AikenValidatorGenerator.generate(f.ir(), f.binding(), recorded, false),
                    extra[2]);
            assertTrue(e.getMessage().contains(extra[2]) && e.getMessage().contains("does not call for"), e.getMessage());
        }
    }

    @Test
    void m2PlainPathChecks_areRecordedAsTheStateIrCallsForThem() throws Exception {
        Fixture f = fixture("board");
        var checks = ValidatorGenerator.checks(f.ir());
        assertTrue(checks.get("mint:CreateInstance").containsAll(List.of("invariant:withinCap", "invariant:someone",
                "quorumShape:members,need", "paramsQuorum:params.board,params.boardQuorum")), checks.toString());
        assertTrue(checks.get("spend:Spend").containsAll(List.of("quorum:params.board", "invariant:withinCap", "quorumShape:members,need",
                "events")), checks.toString());
        assertTrue(checks.get("spend:Stamp").contains("authorized:keeper"), checks.toString());
        assertTrue(checks.get("spend:Audit").contains("authorized:params.auditor"), checks.toString());
        assertTrue(checks.get("spend:Close").containsAll(List.of("payouts:result", "allocated:in+received", "burned", "paid", "events")),
                checks.toString());
        assertTrue(checks.values().stream().flatMap(List::stream).noneMatch(s -> s.startsWith("check:")), checks.toString());
    }

    @Test
    void theBumpFixture_hasAJulcTwin() {
        // Review V10: the fixture's action is not named like its contract, so its JuLC validator compiles too.
        var r = AikenTestSupport.compile(List.of(AikenTestSupport.source("t/aiken/Bump.java",
                AikenTestSupport.marked(AikenTestSupport.resource("aiken/bump/Bump.java.txt"), null))), List.of());
        assertTrue(r.success(), r.errors().toString());
    }

    @Test
    void aContractWithoutSpendArms_failsEverySpend() throws Exception {
        // Review C9 refused it (without a spend handler the state's type is not in the blueprint, so the wire check could
        // not see it). ADR-0026 r28 (M4b, item 7): its spend handler fails every spend, reading nothing, as JuLC's
        // dispatch does without a SPEND entrypoint; its datum keeps the state's type (AikenActionlessContractTest).
        Path emitted = AikenTestSupport.tempDir("joust-aiken-emitted-");
        String java = AikenTestSupport.counter2(emitted);
        String viewOnly = java.replaceAll("(?s)    // Counter2.jsc:1[0-9]:3\n    @Action.*?\n    }\n", "")
                .replaceAll("(?s)    // Counter2.jsc:[0-9]+:3\n    @Destroy.*?\n    }\n", "");
        ContractIR ir = AikenTestSupport.ir("t/aiken/Counter2.java", viewOnly);
        assertTrue(ir.spendTransitions().isEmpty(), viewOnly);
        var binding = AikenBindingReader.parse(Files.readAllBytes(emitted.resolve(AikenBindingReader.path("t.aiken.Counter2"))));
        String ak = AikenValidatorGenerator.generate(ir, binding, false).source();
        assertTrue(ak.contains("  spend(\n    _datum: Option<State>,\n    _redeemer: Data,\n"), ak);
        assertFalse(ak.contains("pub type Calls"), ak);
    }

    @Test
    void spendConstructors_arePrefixed_andACollisionIsRefused() throws Exception {
        // Review C7: an action called none, some or script must not become None, Some or Script.
        Fixture f = fixture("counter2");
        String ak = AikenValidatorGenerator.generate(f.ir(), f.binding(), false).source();
        assertTrue(ak.contains("  CallIncrement { by: Int }\n  CallReset\n  CallClose { ctx: Ctx }\n"), ak);
        assertTrue(ak.contains("CallReset -> {"), ak);
        var b = f.binding();
        var fields = new LinkedHashMap<>(b.fields());
        fields.put("CallReset", List.of());
        var clash = rebuilt(b, b.types(), fields);
        var e = assertThrows(AikenException.class, () -> AikenValidatorGenerator.generate(f.ir(), clash, false));
        assertTrue(e.getMessage().contains("CallReset") && e.getMessage().contains("collides"), e.getMessage());
    }

    @Test
    void singleSpendArms_destructureTheirOnlyConstructor() throws Exception {
        // Review C6: Aiken refuses a one-clause `when` under -D.
        String single = AikenValidatorGenerator.generate(fixture("single").ir(), fixture("single").binding(), false).source();
        assertEquals(1, single.split("when redeemer is", -1).length - 1, single);   // the mint handler's only
        assertTrue(single.contains("let CallSet { max_validity_ms: r__max_validity_ms } = redeemer"), single);
        // Review V6: the redeemer label max_validity_ms is not the constant, which nothing uses here.
        assertFalse(single.contains("const max_validity_ms"), single);
        String closing = AikenValidatorGenerator.generate(fixture("closing").ir(), fixture("closing").binding(), false).source();
        assertTrue(closing.contains("let CallClose { ctx } = redeemer"), closing);
        String bump = AikenValidatorGenerator.generate(fixture("bump").ir(), fixture("bump").binding(), false).source();
        assertTrue(bump.contains("_redeemer: Calls"), bump);
        assertEquals(1, bump.split("when redeemer is", -1).length - 1, bump);
    }

    @Test
    void theSpendDatumArgument_isCheckedFirst_andNeverCastToTheState() throws Exception {
        // Review D4 on #230: JuLC's boundary checks the Optional<PlutusData> datum argument before the handler. The check
        // gates the body (an unused argument's cast is dropped, F30), comes before the preamble, and reads the argument as
        // data: the blueprint keeps the state's schema, and no State decode happens (a later milestone's object, keyed or
        // intent datum reaches the same handler). AikenLedgerValueParityTest and AikenRedeemerBoundaryTest evaluate it.
        for (String name : List.of("counter2", "bump", "single")) {
            String ak = AikenValidatorGenerator.generate(fixture(name).ir(), fixture(name).binding(), false).source();
            int sig = ak.indexOf("datum: Option<State>,");
            int asData = ak.indexOf("let datum_argument: Data = datum\n", sig);
            int check = ak.indexOf("expect instance.datum_option_ok(datum_argument)\n", sig);
            int own = ak.indexOf("expect Some(own) = ", sig);
            assertTrue(sig >= 0 && sig < asData && asData < check && check < own, name + ":\n" + ak);
            assertEquals(1, ak.split("datum_argument", -1).length - 2, name + ": datum_argument is read once, by the check");
            assertFalse(ak.contains("Some(datum") || ak.contains("datum: Option<Data>"), ak);
        }
    }

    @Test
    void theCreateShape_isOneShortCircuitingConjunct_underBothIds() throws Exception {
        // Review D8 on #230: JuLC's create computes shapeOk = isStateAddress(...) && referenceScript().isEmpty() as one local
        // (recorded under stateAddress and noRefScript), so the reference script is read only at the state address. The
        // continuing output's noRefScript stays a separate local (JuLC's continues computes it before the join).
        for (String name : List.of("counter2", "bump", "single")) {
            var out = AikenValidatorGenerator.generate(fixture(name).ir(), fixture(name).binding(), true);
            String ak = out.source();
            String create = ak.substring(ak.indexOf("CreateInstance { seed"), ak.indexOf("BurnInstance ->"));
            assertTrue(create.contains("= instance.is_state_address(output.address, policy) && instance.has_no_reference_script(output)\n"),
                    name + ":\n" + create);
            assertEquals(1, create.split("has_no_reference_script", -1).length - 1, name + ": read once, after the address");
            assertTrue(out.emitted().get("mint:CreateInstance").containsAll(List.of("stateAddress", "noRefScript")), out.emitted().toString());
            // Traced: the one conjunct names JuLC's local, once.
            assertEquals(1, create.split("shapeOk\"", -1).length - 1, create);
        }
    }

    @Test
    void transitionResults_areTyped() throws Exception {
        // Review C2: the result of every transition is annotated, so a function returning another type fails to compile.
        String ak = AikenValidatorGenerator.generate(fixture("timed").ir(), fixture("timed").binding(), false).source();
        assertTrue(ak.contains("let initial: State = transitions.init(r__start, r__end, ctx)"), ak);
        assertTrue(ak.contains("let next: State = transitions.fund(current, ctx)"), ak);
        assertTrue(ak.contains("let result: Outcome = transitions.skim(current, r__amount, ctx)"), ak);
        assertTrue(ak.contains("let payouts: List<Payout> = transitions.close(current, ctx)"), ak);
        assertTrue(ak.contains("use t/aiken/timed/types.{Outcome, State}"), ak);
    }

    @Test
    void aMerkleMapComponent_isClassifiedSupported_sinceM4() {
        // MerkleMap state (BigMap) was refused here until ADR-0026 M4 (its twins: mapsOpened, mapsCommitted, joust/bigmap).
        String mapped = COUNTER.replace("public record S(BigInteger n, byte[] owner) {}",
                "public record S(BigInteger n, byte[] owner, MerkleMap m) {}")
                .replace("return new S(BigInteger.ZERO, ctx.caller());", "return new S(BigInteger.ZERO, ctx.caller(), MerkleMaps.empty());")
                .replace("return new S(s.n().add(by), s.owner());", "return new S(s.n().add(by), s.owner(), s.m());");
        assertDoesNotThrow(() -> AikenValidatorGenerator.classify(AikenTestSupport.ir("t/C.java", mapped)));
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
        assertTrue(r.hasError("error[JSC1405]") && r.hasError("is not annotated @OnchainBinding"), r.errors().toString());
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

    /**
     * ADR-0026 M4: a MerkleMap is built since M4, so a marked contract whose Java has one its binding does not declare (a
     * field added after lowering) is refused by the binding check, never built.
     */
    @Test
    void markedContract_withAMerkleMapItsBindingLacks_isRefused() {
        Path emitted = AikenTestSupport.tempDir("joust-aiken-emitted-");
        String java = AikenTestSupport.counter2(emitted)
                .replace("public record State(BigInteger count, byte[] owner) {}",
                        "public record State(BigInteger count, byte[] owner, org.julclang.state.api.MerkleMap m) {}")
                .replace("return new State(BigInteger.valueOf(0L), ctx.caller());",
                        "return new State(BigInteger.valueOf(0L), ctx.caller(), org.julclang.state.api.MerkleMaps.empty());")
                .replace("return new State(s__.count().add(by), s__.owner());", "return new State(s__.count().add(by), s__.owner(), s__.m());")
                .replace("return new State(BigInteger.valueOf(0L), s__.owner());", "return new State(BigInteger.valueOf(0L), s__.owner(), s__.m());");
        var r = compileCounter2(java, "-Ajoust.aiken.emitted=" + emitted, NO_COMPILER);
        assertTrue(r.hasError("JOUST internal error (ADR-0026 D3a)") && r.hasError("not [count, owner, m] in that order"), r.errors().toString());
    }

    @Test
    void aBindingWithoutAModuleHash_isJsc1405() {
        // Review C4/V3: both module hashes are required; a missing one never disables the stale-module check.
        Path emitted = AikenTestSupport.tempDir("joust-aiken-emitted-");
        String java = AikenTestSupport.counter2(emitted, s -> s.replaceAll(", \"transitions.ak\": \"[0-9a-f]{64}\"", ""));
        var r = compileCounter2(java, "-Ajoust.aiken.emitted=" + emitted, NO_COMPILER);
        assertTrue(r.hasError("error[JSC1405]") && r.hasError("files has no SHA-256 of transitions.ak"), r.errors().toString());
    }

    @Test
    void aMistypedBinding_isJsc1405_notACrash() {
        // Review V9.
        for (var edit : List.<java.util.function.UnaryOperator<String>>of(
                s -> s.replace("\"hasCtx\": false", "\"hasCtx\": \"no\""),
                s -> s.replace("\"BigInteger\": \"Int\"", "\"BigInteger\": 1"),
                s -> s.replaceFirst("\"files\": \\{[^}]*\\}", "\"files\": \"none\""),
                s -> s.replace("{\"name\": \"count\", \"aiken\": \"count\", \"type\": \"Int\"}", "\"count\""))) {
            Path emitted = AikenTestSupport.tempDir("joust-aiken-emitted-");
            String java = AikenTestSupport.counter2(emitted, edit);
            var r = compileCounter2(java, "-Ajoust.aiken.emitted=" + emitted, NO_COMPILER);
            assertTrue(r.hasError("error[JSC1405]"), r.errors().toString());
            assertFalse(r.errors().stream().anyMatch(e -> e.contains("Exception")), r.errors().toString());
        }
    }

    @Test
    void aBindingThatMapsTwoFieldsToOne_isJsc1405() {
        // Review C1: the fields section is a bijection.
        Path emitted = AikenTestSupport.tempDir("joust-aiken-emitted-");
        String java = AikenTestSupport.fixture("timed", emitted, s -> s.replace("{\"name\": \"end\", \"aiken\": \"end\"",
                "{\"name\": \"end\", \"aiken\": \"start\""));
        var r = AikenTestSupport.compile(List.of(AikenTestSupport.source("t/aiken/Timed.java", java)),
                List.of("-Ajoust.aiken.emitted=" + emitted, NO_COMPILER));
        assertTrue(r.hasError("error[JSC1405]") && r.hasError("maps two fields to start"), r.errors().toString());
    }

    @Test
    void bindingFields_areCheckedAgainstTheJavaRecordsByPosition() throws Exception {
        Fixture f = fixture("timed");
        AikenBindingReader.verifyFieldNames(f.binding(), f.ir(), AikenBackendTest::outcome);
        var b = f.binding();
        var swapped = new ArrayList<>(b.fields().get("State"));
        java.util.Collections.swap(swapped, 2, 3);
        var fields = new LinkedHashMap<>(b.fields());
        fields.put("State", swapped);
        var bad = rebuilt(b, b.types(), fields);
        var e = assertThrows(IllegalStateException.class, () -> AikenBindingReader.verifyFieldNames(bad, f.ir(), AikenBackendTest::outcome));
        assertTrue(e.getMessage().contains("[total, owner, end, start]"), e.getMessage());
        // A record other than the state is compared with its Java components.
        fields = new LinkedHashMap<>(b.fields());
        fields.put("Share", List.of(new AikenBindingReader.Field("to", "to", "ByteArray")));
        var types = new LinkedHashMap<>(b.types());
        types.put("Timed.Share", "Share");
        var withShare = rebuilt(b, types, fields);
        AikenBindingReader.verifyFieldNames(withShare, f.ir(), java -> java.equals("Timed.Share") ? List.of("to") : outcome(java));
        var e2 = assertThrows(IllegalStateException.class,
                () -> AikenBindingReader.verifyFieldNames(withShare, f.ir(), java -> java.equals("Timed.Share") ? List.of("bps") : outcome(java)));
        assertTrue(e2.getMessage().contains("Share"), e2.getMessage());
    }

    @Test
    void anUnmarkedJscContract_inAnAikenBuild_isJsc1405_butHandwrittenJavaBuildsWithJulc() {
        // Review C5/V8: stale output of a julc generateJsc never falls back to JuLC under -Ajoust.onchain=aiken.
        String lowered = AikenTestSupport.counter2Java(null);
        assertTrue(lowered.contains("GENERATED from Counter2.jsc by julc-state-dsl"), lowered);
        Path emitted = AikenTestSupport.tempDir("joust-aiken-emitted-");
        var r = compileCounter2(lowered, "-Ajoust.onchain=aiken", "-Ajoust.aiken.emitted=" + emitted, NO_COMPILER);
        assertTrue(r.hasError("error[JSC1405]") && r.hasError("without @OnchainBinding"), r.errors().toString());
        // Without -Ajoust.onchain=aiken, the same Java is a JuLC contract.
        var julc = compileCounter2(lowered);
        assertTrue(julc.success(), julc.errors().toString());
        var hand = AikenTestSupport.compile(List.of(AikenTestSupport.source("t/C.java", COUNTER)), List.of("-Ajoust.onchain=aiken", NO_COMPILER));
        assertTrue(hand.success(), hand.errors().toString());
    }

    @Test
    void theAnnotation_isTheDsls() throws Exception {
        // ADR-0026 D3a (r9): the dsl writes the annotation the processor reads.
        Class<?> dsl = Class.forName("org.julclang.state.dsl.v2.JscV2");
        assertEquals(OnchainBindings.ANNOTATION, dsl.getField("ONCHAIN_BINDING").get(null));
        assertEquals(OnchainBindings.ANNOTATION, Class.forName(OnchainBindings.ANNOTATION).getName());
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
        // M2: the processor reads /2 first; the dsl's emitter moves to /2 in its own M2 branch (until then: skipped).
        Assumptions.assumeFalse("joust.aiken.binding/1".equals(f.get(null)), "julc-state-dsl still writes joust.aiken.binding/1"
                + " (its M2 emitter, which writes /2, is not merged yet)");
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

    /** {@code b} with other {@code types} and {@code fields}. */
    static AikenBindingReader.Binding rebuilt(AikenBindingReader.Binding b, Map<String, String> types,
                                              Map<String, List<AikenBindingReader.Field>> fields) {
        return new AikenBindingReader.Binding(b.contract(), b.source(), b.module(), b.typesModule(), b.transitionsModule(), b.files(),
                types, b.variants(), b.methods(), fields, b.typeModules(), b.params(), b.events(), b.results(), b.invariants(), b.foreign(),
                b.owned());
    }

    /** Timed's result record's components (the only record of the fixtures besides the state). */
    static List<String> outcome(String java) {
        return java.equals("Timed.Outcome") ? List.of("state", "payouts") : null;
    }
}
