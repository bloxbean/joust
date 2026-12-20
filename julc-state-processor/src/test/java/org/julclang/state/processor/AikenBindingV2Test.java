package org.julclang.state.processor;

import org.julclang.state.processor.gen.AikenBindingReader;
import org.julclang.state.processor.ir.ContractIR;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.function.UnaryOperator;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * ADR-0026 M2: the binding schema {@code joust.aiken.binding/2} (the dsl's interface note): parameter roles, result records,
 * params, events, invariants and imported contracts, read strictly and checked against the State IR. Needs no compiler.
 */
class AikenBindingV2Test {

    private static final String SHA = "0".repeat(64);

    private static String timed() {
        return AikenTestSupport.resource("aiken/timed/binding.json.txt").replace("@TYPES@", SHA).replace("@TRANSITIONS@", SHA);
    }

    private static AikenBindingReader.Binding parse(String text) {
        return AikenBindingReader.parse(text.getBytes(StandardCharsets.UTF_8));
    }

    private static ContractIR timedIr() {
        return AikenTestSupport.ir("t/aiken/Timed.java", AikenTestSupport.marked(AikenTestSupport.resource("aiken/timed/Timed.java.txt"), null));
    }

    private static void refusedToParse(UnaryOperator<String> edit, String fragment) {
        var e = assertThrows(IllegalArgumentException.class, () -> parse(edit.apply(timed())));
        assertTrue(e.getMessage().contains(fragment), e.getMessage());
    }

    private static void refusedByTheIr(UnaryOperator<String> edit, String fragment) {
        var b = parse(edit.apply(timed()));
        var e = assertThrows(IllegalStateException.class, () -> AikenBindingReader.verify(b, timedIr()));
        assertTrue(e.getMessage().contains(fragment), e.getMessage());
    }

    @Test
    void theV2Fixture_parsesWithRolesAndARecordResult() {
        var b = parse(timed());
        AikenBindingReader.verify(b, timedIr());
        AikenBindingReader.verifyFieldNames(b, timedIr(), AikenBackendTest::outcome);
        var skim = b.method("skim");
        assertEquals(List.of("state", "arg", "ctx"), skim.params().stream().map(AikenBindingReader.Param::role).toList());
        assertEquals("record", skim.returns().kind());
        assertEquals("Outcome", skim.returns().record());
        assertEquals(List.of("state", "payouts"), b.results().get("Outcome").stream().map(AikenBindingReader.Component::name).toList());
        assertEquals("joust/context", b.typeModules().get("Ctx"));
        assertNull(b.params());
        assertNull(b.events());
        assertTrue(b.invariants().isEmpty() && b.foreign().isEmpty());
    }

    // ---- parse: the schema and its keys

    @Test
    void theV1Schema_isRefused() {
        refusedToParse(s -> s.replace("joust.aiken.binding/2", "joust.aiken.binding/1"), "schema joust.aiken.binding/1, not joust.aiken.binding/2");
    }

    @Test
    void everyNewKey_isRequired() {
        refusedToParse(s -> s.replace("  \"typeModules\": {\"Ctx\": \"joust/context\", \"Payout\": \"joust/payout\"},\n", ""), "no typeModules");
        refusedToParse(s -> s.replace("  \"params\": null,\n", ""), "no params");
        refusedToParse(s -> s.replace("  \"events\": null,\n", ""), "no events");
        refusedToParse(s -> s.replace("  \"invariants\": [],\n", ""), "no invariants");
        refusedToParse(s -> s.replace("  \"foreign\": [],\n", ""), "no foreign");
    }

    @Test
    void anUnknownRole_orAMissingRole_isRefused() {
        refusedToParse(s -> s.replace("\"role\": \"arg\"}", "\"role\": \"argument\"}"), "the role argument");
        refusedToParse(s -> s.replaceFirst(", \"role\": \"arg\"", ""), "no role");
    }

    @Test
    void aReadsRole_needsItsFieldAndContract_andOnlyIt() {
        refusedToParse(s -> s.replaceFirst("\"role\": \"arg\"}", "\"role\": \"reads\"}"), "reads and contract go with the roles reads and prior");
        refusedToParse(s -> s.replaceFirst("\"role\": \"arg\"}", "\"role\": \"arg\", \"reads\": \"jar\", \"contract\": \"Tips\"}"),
                "reads and contract go with the roles reads and prior");
    }

    @Test
    void theOutcomeKind_isGone_andARecordNeedsItsResults() {
        refusedToParse(s -> s.replace("\"kind\": \"record\", \"javaType\": \"Timed.Outcome\", \"type\": \"Outcome\", \"record\": \"Outcome\"",
                "\"kind\": \"outcome\", \"javaType\": \"Timed.Outcome\", \"type\": \"Outcome\""), "the result kind outcome");
        refusedToParse(s -> s.replace("\"results\": {\"Outcome\": [{\"name\": \"state\", \"type\": \"State\"}, {\"name\": \"payouts\", \"type\": \"List<Payout>\"}]}",
                "\"results\": {}"), "results has no Outcome");
        refusedToParse(s -> s.replace("{\"name\": \"payouts\", \"type\": \"List<Payout>\"}", "{\"name\": \"refunds\", \"type\": \"List<Payout>\"}"),
                "results.Outcome: refunds");
        refusedToParse(s -> s.replace("\"returns\": {\"kind\": \"state\", \"javaType\": \"Timed.State\", \"type\": \"State\"}},\n    {\"method\": \"skim\"",
                "\"returns\": {\"kind\": \"state\", \"javaType\": \"Timed.State\", \"type\": \"State\", \"record\": \"Outcome\"}},\n    {\"method\": \"skim\""),
                "a record named for the state result of fund");
    }

    @Test
    void anInvariant_takesTheStateThenMaybeTheParams() {
        String inv = "\"invariants\": [{\"name\": \"ok\", \"function\": \"ok\", \"params\": [%s]}],";
        String state = "{\"java\": \"s__\", \"javaType\": \"Timed.State\", \"aiken\": \"state\", \"type\": \"State\", \"role\": \"state\"}";
        String params = "{\"java\": \"params__\", \"javaType\": \"Timed.Config\", \"aiken\": \"params\", \"type\": \"Config\", \"role\": \"params\"}";
        refusedToParse(s -> s.replace("\"invariants\": [],", inv.formatted(params)), "takes [params], not [state] or [state, params]");
        refusedToParse(s -> s.replace("\"invariants\": [],", inv.formatted(params + ", " + state)), "takes [params, state]");
        // Well formed, but the contract has no invariant: the State IR refuses it.
        refusedByTheIr(s -> s.replace("\"invariants\": [],", inv.formatted(state)), "has 1 invariants, not 0");
    }

    // ---- verify: against the State IR

    @Test
    void rolesOutOfTheJavaOrder_areRefused() {
        refusedByTheIr(s -> s.replace("{\"java\": \"ctx\", \"javaType\": \"Ctx\", \"aiken\": \"_ctx\", \"type\": \"Ctx\", \"role\": \"ctx\"}",
                "{\"java\": \"ctx\", \"javaType\": \"Ctx\", \"aiken\": \"_ctx\", \"type\": \"Ctx\", \"role\": \"arg\"}"), "gives skim the parameters");
    }

    @Test
    void paramsOrEventsTheContractDoesNotHave_areRefused() {
        refusedByTheIr(s -> s.replace("\"params\": null,", "\"params\": {\"java\": \"Timed.Config\", \"type\": \"Config\"},"), "gives the params");
        refusedByTheIr(s -> s.replace("\"events\": null,", "\"events\": {\"java\": \"Timed.Event\", \"type\": \"Event\"},"), "gives the events");
    }

    @Test
    void anotherResultRecord_isRefused() {
        refusedByTheIr(s -> s.replace("\"record\": \"Outcome\"", "\"record\": \"Settled\"")
                .replace("\"results\": {\"Outcome\"", "\"results\": {\"Settled\": [{\"name\": \"payouts\", \"type\": \"List<Payout>\"}], \"Outcome\""),
                "gives skim the result record Settled, not Outcome");
    }

    @Test
    void resultComponents_areComparedWithTheJavaRecord() {
        var b = parse(timed());
        var e = assertThrows(IllegalStateException.class,
                () -> AikenBindingReader.verifyFieldNames(b, timedIr(), java -> java.equals("Timed.Outcome") ? List.of("payouts", "state") : null));
        assertTrue(e.getMessage().contains("gives the result Outcome (Timed.Outcome) the components [state, payouts], not [payouts, state]"),
                e.getMessage());
    }
}
