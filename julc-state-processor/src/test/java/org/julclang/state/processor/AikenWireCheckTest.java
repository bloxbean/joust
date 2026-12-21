package org.julclang.state.processor;

import org.julclang.state.aiken.Blueprint;
import org.julclang.state.aiken.Json;
import org.julclang.state.processor.gen.AikenBindingReader;
import org.julclang.state.processor.gen.AikenValidatorGenerator;
import org.julclang.state.processor.gen.AikenWireCheck;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.math.BigInteger;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * ADR-0026 I1, the static wire check as a strict allow-list (review r3, C17-C21): Ranged is built once with Aiken, then
 * its blueprint, description and binding are changed one probe at a time and handed to {@link AikenWireCheck#check}.
 * Skipped without Aiken v1.1.23 (fails instead under {@code joust.aiken.required=true}).
 */
class AikenWireCheckTest {

    private static final String BP_PICK = "t/aiken/ranged/types/Pick";
    private static final String BP_STATE = "t/aiken/ranged/types/State";
    private static final String BP_BOUNDS = "t/aiken/ranged/types/Bounds";
    private static final String D_PICK = "t.aiken.Ranged.Pick";
    private static final String D_STATE = "t.aiken.Ranged.State";
    private static final String D_BOUNDS = "t.aiken.Ranged.Bounds";
    private static final String N_INT = "{\"name\": \"n\", \"aiken\": \"n\", \"type\": \"Int\"}";
    private static final String LO_INT = "{\"name\": \"lo\", \"aiken\": \"lo\", \"type\": \"Int\"}";

    private static String blueprint;
    private static String description;
    private static String binding;
    private static AikenValidatorGenerator.Output output;

    @BeforeAll
    static void build() throws Exception {
        var b = AikenBackendEndToEndTest.build("ranged", false);
        assertTrue(b.result().success(), b.result().errors().toString());
        blueprint = Files.readString(b.project().resolve("plutus.json"));
        description = Files.readString(b.result().out().resolve("META-INF/joust/t.aiken.Ranged.json"));
        binding = Files.readString(b.emitted().resolve(AikenBindingReader.path("t.aiken.Ranged")));
        output = AikenValidatorGenerator.generate(AikenTestSupport.ir("t/aiken/Ranged.java", b.java()),
                AikenBindingReader.parse(binding.getBytes(StandardCharsets.UTF_8)), false);
    }

    // ------------------------------------------------------------------ helpers

    private record Probe(Map<String, Object> bp, Map<String, Object> desc) {}

    private static Probe probe() {
        return new Probe(Json.object(blueprint), Json.object(description));
    }

    private static void check(Probe p, String bindingText) {
        AikenWireCheck.check(Blueprint.parse(Json.write(p.bp())), output.blueprintName(), Json.write(p.desc()),
                AikenBindingReader.parse(bindingText.getBytes(StandardCharsets.UTF_8)), output.lifecycle(), output.calls(), output.types(), output.generatedCtors());
    }

    private static void passes(Probe p, String bindingText) {
        assertTimeoutPreemptively(Duration.ofSeconds(10), () -> assertDoesNotThrow(() -> check(p, bindingText)));
    }

    private static void refused(Probe p, String bindingText, String fragment) {
        var e = assertTimeoutPreemptively(Duration.ofSeconds(10), () -> assertThrows(IllegalStateException.class, () -> check(p, bindingText)));
        assertTrue(e.getMessage().startsWith("JOUST internal error (ADR-0026 I1)"), e.getMessage());
        assertTrue(e.getMessage().contains(fragment), e.getMessage());
    }

    private static void refused(Probe p, String fragment) {
        refused(p, binding, fragment);
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> defs(Map<String, Object> json) {
        return (Map<String, Object>) json.get("definitions");
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> def(Map<String, Object> json, String key) {
        var d = (Map<String, Object>) defs(json).get(key);
        if (d == null) throw new AssertionError("no definition " + key + " in " + defs(json).keySet());
        return d;
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> ctor(Map<String, Object> json, String key, String title) {
        for (Object o : (List<Object>) def(json, key).get("anyOf")) {
            var c = (Map<String, Object>) o;
            if (title.equals(c.get("title"))) return c;
        }
        throw new AssertionError("no constructor " + title + " in " + key);
    }

    /** Replaces the field {@code title} of the record {@code key}'s only constructor. */
    @SuppressWarnings("unchecked")
    private static void field(Map<String, Object> json, String key, String title, Object schema) {
        var c = (Map<String, Object>) ((List<Object>) def(json, key).get("anyOf")).get(0);
        var fs = (List<Object>) c.get("fields");
        for (int i = 0; i < fs.size(); i++) {
            if (title.equals(((Map<String, Object>) fs.get(i)).get("title"))) {
                fs.set(i, schema);
                return;
            }
        }
        throw new AssertionError("no field " + title + " in " + key);
    }

    /** Replaces the field {@code title} of the constructor {@code ctorTitle} of the sum {@code key}. */
    @SuppressWarnings("unchecked")
    private static void field(Map<String, Object> json, String key, String ctorTitle, String title, Object schema) {
        var fs = (List<Object>) ctor(json, key, ctorTitle).get("fields");
        for (int i = 0; i < fs.size(); i++) {
            if (title.equals(((Map<String, Object>) fs.get(i)).get("title"))) {
                fs.set(i, schema);
                return;
            }
        }
        throw new AssertionError("no field " + title + " in " + key + "." + ctorTitle);
    }

    private static Map<String, Object> json(String text) {
        return Json.object(text);
    }

    private static String ref(String key) {
        return "#/definitions/" + key.replace("~", "~0").replace("/", "~1");
    }

    /** State.n declared {@code type} in the binding (so the declared-type check lets the probe reach the walk). */
    private static String nTyped(String type) {
        return binding.replace(N_INT, N_INT.replace("\"Int\"", "\"" + type + "\""));
    }

    private static String loTyped(String type) {
        return binding.replace(LO_INT, LO_INT.replace("\"Int\"", "\"" + type + "\""));
    }

    private static Probe with(Consumer<Probe> edit) {
        var p = probe();
        edit.accept(p);
        return p;
    }

    @SuppressWarnings("unchecked")
    private static void spendDatum(Map<String, Object> bp, Object schema) {
        for (Object o : (List<Object>) bp.get("validators")) {
            var v = (Map<String, Object>) o;
            if (((String) v.get("title")).endsWith(".spend")) {
                ((Map<String, Object>) v.get("datum")).put("schema", schema);
                return;
            }
        }
        throw new AssertionError("no spend handler");
    }

    // ------------------------------------------------------------------ the baseline

    @Test
    void theBuiltOutputs_pass() {
        passes(probe(), binding);
    }

    // ------------------------------------------------------------------ C18: indices and alternatives

    @Test
    void aFractionalIndex_isRefused() {
        refused(with(p -> ctor(p.bp(), BP_PICK, "First").put("index", new BigDecimal("0.5"))), "the index 0.5, not an integer");
    }

    @Test
    void anIndexBeyondInt_isRefusedBeforeItIsNarrowed() {
        refused(with(p -> ctor(p.bp(), BP_PICK, "First").put("index", new BigInteger("4294967296"))), "at the index 4294967296, outside 0..1");
    }

    @Test
    void aStringIndex_isRefused() {
        refused(with(p -> ctor(p.bp(), BP_PICK, "First").put("index", "0")), "the index 0, not an integer");
    }

    @Test
    void anOmittedIndex_isRefused() {
        refused(with(p -> ctor(p.bp(), BP_PICK, "First").remove("index")), "the index null, not an integer");
    }

    @Test
    void anAlternativeOfAnotherKind_isRefused() {
        refused(with(p -> ctor(p.bp(), BP_PICK, "First").put("dataType", "integer")), "of the dataType integer, not a constructor");
    }

    @Test
    void fieldsThatAreAnObject_areRefused() {
        refused(with(p -> ctor(p.bp(), BP_PICK, "First").put("fields", new LinkedHashMap<>())), "First without a fields list");
    }

    @Test
    void aFractionalIndexInTheDescription_isRefused() {
        refused(with(p -> ctor(p.desc(), D_PICK, "First").put("index", new BigDecimal("0.5"))), "not an integer, in the description");
    }

    // ------------------------------------------------------------------ C19: the allow-list of forms

    @Test
    void matchingPairKinds_areRefused() {
        for (String kind : List.of("pair", "#pair")) {
            refused(with(p -> {
                field(p.desc(), D_STATE, "n", json("{\"title\": \"n\", \"dataType\": \"" + kind + "\", \"left\": {\"dataType\": \"integer\"}, \"right\": {\"dataType\": \"bytes\"}}"));
                field(p.bp(), BP_STATE, "n", json("{\"title\": \"n\", \"dataType\": \"" + kind + "\", \"left\": {\"dataType\": \"bytes\"}, \"right\": {\"dataType\": \"integer\"}}"));
            }), nTyped("Data"), "unsupported dataType " + kind);
        }
    }

    @Test
    void anUnknownKindWithDifferentItems_isRefused() {
        refused(with(p -> {
            field(p.desc(), D_STATE, "n", json("{\"title\": \"n\", \"dataType\": \"weird\", \"items\": {\"dataType\": \"integer\"}}"));
            field(p.bp(), BP_STATE, "n", json("{\"title\": \"n\", \"dataType\": \"weird\", \"items\": {\"dataType\": \"bytes\"}}"));
        }), nTyped("Data"), "unsupported dataType weird");
    }

    private static Consumer<Probe> dataN(String dataDef) {
        return p -> {
            field(p.desc(), D_STATE, "n", json("{\"title\": \"n\", \"description\": \"Any Plutus data.\"}"));
            field(p.bp(), BP_STATE, "n", json("{\"title\": \"n\", \"$ref\": \"#/definitions/Data\"}"));
            defs(p.bp()).put("Data", json(dataDef));
        };
    }

    @Test
    void unconstrainedData_onBothSides_passes() {
        passes(with(dataN("{\"title\": \"Data\", \"description\": \"Any Plutus data.\"}")), nTyped("Data"));
    }

    @Test
    void aDataDefinitionWithOneOf_isRefused() {
        refused(with(dataN("{\"title\": \"Data\", \"oneOf\": [{\"dataType\": \"integer\"}]}")), nTyped("Data"), "unsupported key oneOf");
    }

    @Test
    void anOpaqueNodeWithItems_isRefused() {
        refused(with(dataN("{\"title\": \"Data\", \"items\": {\"dataType\": \"integer\"}}")), nTyped("Data"), "unsupported key items");
        refused(with(p -> field(p.bp(), BP_STATE, "n", json("{\"title\": \"n\", \"dataType\": \"integer\", \"items\": {\"dataType\": \"bytes\"}}"))),
                "unsupported key items");
    }

    @Test
    void anAnyOfThatIsNotAList_isRefused() {
        refused(with(p -> def(p.bp(), BP_PICK).put("anyOf", ctor(p.bp(), BP_PICK, "First"))), "anyOf that is not a list");
    }

    @Test
    void aTupleList_isRefused() {
        refused(with(p -> {
            field(p.desc(), D_STATE, "n", json("{\"title\": \"n\", \"dataType\": \"list\", \"items\": {\"dataType\": \"integer\"}}"));
            field(p.bp(), BP_STATE, "n", json("{\"title\": \"n\", \"dataType\": \"list\", \"items\": [{\"dataType\": \"integer\"}]}"));
        }), nTyped("Data"), "is a list without one items schema");
    }

    // ------------------------------------------------------------------ C17: kinds from the Java side

    private static final String BOOL = "{\"title\": \"Bool\", \"anyOf\": [{\"title\": \"False\", \"dataType\": \"constructor\", \"index\": 0, \"fields\": []},"
            + " {\"title\": \"True\", \"dataType\": \"constructor\", \"index\": 1, \"fields\": []}]}";

    @Test
    void anInlineBool_matchesAikensBool() {
        passes(with(p -> {
            field(p.desc(), D_STATE, "n", json(BOOL.replace("\"title\": \"Bool\"", "\"title\": \"n\"")));
            field(p.bp(), BP_STATE, "n", json("{\"title\": \"n\", \"$ref\": \"#/definitions/Bool\"}"));
            defs(p.bp()).put("Bool", json(BOOL));
        }), nTyped("Bool"));
    }

    @Test
    void anInlineBool_againstAContractTypeOfTheSameShape_isRefused() {
        refused(with(p -> {
            field(p.desc(), D_STATE, "n", json(BOOL.replace("\"title\": \"Bool\"", "\"title\": \"n\"")));
            field(p.bp(), BP_STATE, "n", json("{\"title\": \"n\", \"$ref\": \"" + ref("t/aiken/ranged/types/B") + "\"}"));
            defs(p.bp()).put("t/aiken/ranged/types/B", json(BOOL.replace("\"title\": \"Bool\"", "\"title\": \"B\"")));
        }), nTyped("B"), "is the Aiken type t/aiken/ranged/types/B where Bool was expected");
    }

    @Test
    void aBoolOfAnotherShapeInAiken_isRefused() {
        refused(with(p -> {
            field(p.desc(), D_STATE, "n", json(BOOL.replace("\"title\": \"Bool\"", "\"title\": \"n\"")));
            field(p.bp(), BP_STATE, "n", json("{\"title\": \"n\", \"$ref\": \"#/definitions/Bool\"}"));
            defs(p.bp()).put("Bool", json(BOOL.replace("\"index\": 0, \"fields\": []", "\"index\": 0, \"fields\": [{\"$ref\": \"#/definitions/Int\"}]")));
        }), nTyped("Bool"), "is a Bool of another shape");
    }

    @Test
    void anInlineSumTitledFalseTrueWithAField_isNotABool() {
        refused(with(p -> {
            field(p.desc(), D_STATE, "n", json(BOOL.replace("\"title\": \"Bool\"", "\"title\": \"n\"")
                    .replace("\"index\": 0, \"fields\": []", "\"index\": 0, \"fields\": [{\"title\": \"n\", \"dataType\": \"integer\"}]")));
            field(p.bp(), BP_STATE, "n", json("{\"title\": \"n\", \"$ref\": \"#/definitions/Bool\"}"));
            defs(p.bp()).put("Bool", json(BOOL));
        }), nTyped("Bool"), "is an anonymous sum type");
    }

    @Test
    void aContractEnumTitledFalseTrue_takesTheContractPath() {
        // The description names Pick (a $ref) whose variants are now titled False/True: it is checked through the
        // binding (Java variant Ranged.False is not the binding's Ranged.First), never as a Bool.
        var e = assertThrows(org.julclang.state.aiken.AikenException.class, () -> check(with(p -> {
            ctor(p.desc(), D_PICK, "First").put("title", "False");
            ctor(p.desc(), D_PICK, "Second").put("title", "True");
        }), binding));
        assertTrue(e.getMessage().contains("but Java's variant 0 of Ranged.Pick is Ranged.False"), e.getMessage());
    }

    @Test
    void enumConstructorAliasesSwappedInTheBindingAndTheBlueprint_areRefused() {
        // N1 (#238 r3): First and Second swapped in the binding's variants and in the blueprint's constructor titles, Java
        // names and tags kept; the expected constructor is derived from Java's variant, never from the binding's alias.
        String swapped = binding.replace("\"constructor\": \"First\", \"tag\": 0", "\"constructor\": \"Second\", \"tag\": 0")
                .replace("\"constructor\": \"Second\", \"tag\": 1", "\"constructor\": \"First\", \"tag\": 1");
        assertFalse(swapped.equals(binding), "the edit applies");
        refused(with(p -> {
            var first = ctor(p.bp(), BP_PICK, "First");
            var second = ctor(p.bp(), BP_PICK, "Second");
            first.put("title", "Second");
            second.put("title", "First");
        }), swapped, "gives Java's variant 0 of Ranged.Pick (Ranged.First) the constructor Second, but the dsl names it First");
    }

    private static final String OPTION_INT = "{\"title\": \"Option\", \"anyOf\": [{\"title\": \"Some\", \"description\": \"An optional value.\","
            + " \"dataType\": \"constructor\", \"index\": 0, \"fields\": [{\"$ref\": \"#/definitions/Int\"}]}, {\"title\": \"None\","
            + " \"description\": \"Nothing.\", \"dataType\": \"constructor\", \"index\": 1, \"fields\": []}]}";

    private static Consumer<Probe> optionalN(String optionDef) {
        return p -> {
            field(p.desc(), D_STATE, "n", json("{\"title\": \"n\", \"anyOf\": [{\"title\": \"Some\", \"dataType\": \"constructor\", \"index\": 0,"
                    + " \"fields\": [{\"title\": \"value\", \"dataType\": \"integer\"}]}, {\"title\": \"None\", \"dataType\": \"constructor\","
                    + " \"index\": 1, \"fields\": []}]}"));
            field(p.bp(), BP_STATE, "n", json("{\"title\": \"n\", \"$ref\": \"#/definitions/Option<Int>\"}"));
            defs(p.bp()).put("Option<Int>", json(optionDef));
        };
    }

    @Test
    void anInlineOptional_matchesAikensOption() {
        passes(with(optionalN(OPTION_INT)), nTyped("Option<Int>"));
    }

    @Test
    void anOptionWithSwappedIndices_isRefused() {
        refused(with(optionalN(OPTION_INT.replace("\"index\": 0", "\"index\": 9").replace("\"index\": 1", "\"index\": 0").replace("\"index\": 9", "\"index\": 1"))),
                nTyped("Option<Int>"), "is an Option of another shape");
    }

    // ------------------------------------------------------------------ C20: the spend datum

    private static final String OPTION_STATE_KEY = "Option<t/aiken/ranged/types/State>";

    private static Consumer<Probe> datumOption(String some, String none) {
        return p -> {
            spendDatum(p.bp(), json("{\"$ref\": \"" + ref(OPTION_STATE_KEY) + "\"}"));
            defs(p.bp()).put(OPTION_STATE_KEY, json("{\"title\": \"Option\", \"anyOf\": [" + some + ", " + none + "]}"));
        };
    }

    private static final String SOME_0 = "{\"title\": \"Some\", \"dataType\": \"constructor\", \"index\": 0, \"fields\": [{\"$ref\": \"" + ref(BP_STATE) + "\"}]}";
    private static final String NONE_1 = "{\"title\": \"None\", \"dataType\": \"constructor\", \"index\": 1, \"fields\": []}";

    @Test
    void anOptionStateDatum_passes() {
        passes(with(datumOption(SOME_0, NONE_1)), binding);
    }

    @Test
    void anOptionDatumWithSomeAt1AndNoneAt0_isRefused() {
        refused(with(datumOption(SOME_0.replace("\"index\": 0", "\"index\": 1"), NONE_1.replace("\"index\": 1", "\"index\": 0"))),
                "is an Option of another shape in the Aiken blueprint");
    }

    @Test
    void anOptionDatumWithSomeAndAnotherAtIndex7_isRefused() {
        refused(with(datumOption(SOME_0.replace("\"index\": 0", "\"index\": 7"),
                "{\"title\": \"Other\", \"dataType\": \"constructor\", \"index\": 7, \"fields\": [{\"$ref\": \"#/definitions/Int\"}]}")),
                "at the index 7, outside 0..1");
    }

    @Test
    void anOptionDatumUnderAnIncompleteOrWrongKey_isRefused() {
        // Review C24: the same valid Some(State)/None body, under keys that do not name Option<State>.
        for (String key : List.of("Option<", "Option<Int>", "other/Wrapper")) {
            refused(with(p -> {
                spendDatum(p.bp(), json("{\"$ref\": \"" + ref(key) + "\"}"));
                defs(p.bp()).put(key, json("{\"title\": \"Option\", \"anyOf\": [" + SOME_0 + ", " + NONE_1 + "]}"));
            }), "is the Aiken type " + key + " where Option<" + BP_STATE + "> (or the bare state) was expected");
        }
    }

    @Test
    void aBareStateDatumUnderAnotherKey_isRefused() {
        refused(with(p -> {
            spendDatum(p.bp(), json("{\"$ref\": \"" + ref("t/aiken/ranged/types/Other") + "\"}"));
            defs(p.bp()).put("t/aiken/ranged/types/Other", def(p.bp(), BP_STATE));
        }), "is the Aiken type t/aiken/ranged/types/Other where t/aiken/ranged/types/State was expected");
    }

    // ------------------------------------------------------------------ C22: references are one escaped key

    @Test
    void aReferenceWithRawSlashes_isRefused_evenWithANestedTarget() {
        String raw = "#/definitions/" + BP_STATE;
        refused(with(p -> spendDatum(p.bp(), json("{\"$ref\": \"" + raw + "\"}"))), "malformed reference " + raw);
        refused(with(p -> {
            spendDatum(p.bp(), json("{\"$ref\": \"" + raw + "\"}"));
            defs(p.bp()).put("t", json("{\"aiken\": {\"ranged\": {\"types\": {\"State\": {\"dataType\": \"integer\"}}}}}"));
        }), "malformed reference " + raw);
    }

    @Test
    void aReferenceWithAnInvalidTildeEscape_isRefused() {
        refused(with(p -> field(p.bp(), BP_STATE, "n", json("{\"title\": \"n\", \"$ref\": \"#/definitions/In~2t\"}"))), nTyped("Data"),
                "malformed reference #/definitions/In~2t");
    }

    @Test
    void aReferenceToAMissingDefinition_isRefused() {
        refused(with(p -> field(p.bp(), BP_STATE, "n", json("{\"title\": \"n\", \"$ref\": \"#/definitions/Nope\"}"))), nTyped("Nope"),
                "names the missing definition Nope");
    }

    // ------------------------------------------------------------------ C23: names are checked on every visit

    @Test
    void aLaterAliasOfAVisitedType_isStillRefused() {
        // Pick is first reached through Bounds.lo (CallSet), then through an alias other/Pick at CallChoose.p.
        refused(with(p -> {
            field(p.desc(), D_BOUNDS, "lo", json("{\"title\": \"lo\", \"$ref\": \"" + ref(D_PICK) + "\"}"));
            field(p.bp(), BP_BOUNDS, "lo", json("{\"title\": \"lo\", \"$ref\": \"" + ref(BP_PICK) + "\"}"));
            defs(p.bp()).put("other/Pick", json("{\"$ref\": \"" + ref(BP_PICK) + "\"}"));
            field(p.bp(), output.name() + "/Calls", "CallChoose", "p", json("{\"title\": \"p\", \"$ref\": \"" + ref("other/Pick") + "\"}"));
        }), loTyped("Pick"), "is the Aiken type other/Pick where t/aiken/ranged/types/Pick was expected");
    }

    @Test
    void aTypeReachedTwiceUnderItsOwnName_passes() {
        passes(with(p -> {
            field(p.desc(), D_BOUNDS, "lo", json("{\"title\": \"lo\", \"$ref\": \"" + ref(D_PICK) + "\"}"));
            field(p.bp(), BP_BOUNDS, "lo", json("{\"title\": \"lo\", \"$ref\": \"" + ref(BP_PICK) + "\"}"));
        }), loTyped("Pick"));
    }

    // ------------------------------------------------------------------ C21: recursion terminates

    @Test
    void aRecursiveRecordThroughInlineAndReferencedLists_terminatesAndPasses() {
        passes(with(p -> {
            field(p.desc(), D_BOUNDS, "lo", json("{\"title\": \"lo\", \"dataType\": \"list\", \"items\": {\"dataType\": \"list\", \"items\": {\"$ref\": \""
                    + ref(D_BOUNDS) + "\"}}}"));
            field(p.bp(), BP_BOUNDS, "lo", json("{\"title\": \"lo\", \"$ref\": \"" + ref("List<List<" + BP_BOUNDS + ">>") + "\"}"));
            defs(p.bp()).put("List<List<" + BP_BOUNDS + ">>", json("{\"dataType\": \"list\", \"items\": {\"$ref\": \"" + ref("List<" + BP_BOUNDS + ">") + "\"}}"));
            defs(p.bp()).put("List<" + BP_BOUNDS + ">", json("{\"dataType\": \"list\", \"items\": {\"$ref\": \"" + ref(BP_BOUNDS) + "\"}}"));
        }), loTyped("List<List<Bounds>>"));
    }

    @Test
    void aListAliasCycle_DListListD_vsA_isRefusedAndTerminates() {
        // D = List<List<D>> (a referenced list with an inline list inside) against A = List<List<A>> (references only).
        refused(with(p -> {
            defs(p.desc()).put("t.aiken.Ranged.D", json("{\"dataType\": \"list\", \"items\": {\"dataType\": \"list\", \"items\": {\"$ref\": \""
                    + ref("t.aiken.Ranged.D") + "\"}}}"));
            field(p.desc(), D_BOUNDS, "lo", json("{\"title\": \"lo\", \"$ref\": \"" + ref("t.aiken.Ranged.D") + "\"}"));
            defs(p.bp()).put("t/aiken/ranged/types/A", json("{\"dataType\": \"list\", \"items\": {\"$ref\": \"" + ref("List<t/aiken/ranged/types/A>") + "\"}}"));
            defs(p.bp()).put("List<t/aiken/ranged/types/A>", json("{\"dataType\": \"list\", \"items\": {\"$ref\": \"" + ref("t/aiken/ranged/types/A") + "\"}}"));
            field(p.bp(), BP_BOUNDS, "lo", json("{\"title\": \"lo\", \"$ref\": \"" + ref("t/aiken/ranged/types/A") + "\"}"));
        }), loTyped("A"), "names the definition t.aiken.Ranged.D, which is not a constructor type");
    }

    @Test
    void anInlineListCycleAgainstAReferenceCycle_isRefusedAndTerminates() {
        // The description's list of lists of Bounds inline; Aiken's A = List<List<A>> through references.
        refused(with(p -> {
            field(p.desc(), D_BOUNDS, "lo", json("{\"title\": \"lo\", \"dataType\": \"list\", \"items\": {\"dataType\": \"list\", \"items\": {\"$ref\": \""
                    + ref(D_BOUNDS) + "\"}}}"));
            defs(p.bp()).put("t/aiken/ranged/types/A", json("{\"dataType\": \"list\", \"items\": {\"$ref\": \"" + ref("List<t/aiken/ranged/types/A>") + "\"}}"));
            defs(p.bp()).put("List<t/aiken/ranged/types/A>", json("{\"dataType\": \"list\", \"items\": {\"$ref\": \"" + ref("t/aiken/ranged/types/A") + "\"}}"));
            field(p.bp(), BP_BOUNDS, "lo", json("{\"title\": \"lo\", \"$ref\": \"" + ref("t/aiken/ranged/types/A") + "\"}"));
        }), loTyped("A"), "is sum in the description but list in the Aiken blueprint");
    }

    @Test
    void aRecursiveMapWithAMismatchedValue_isRefusedAndTerminates() {
        refused(with(p -> {
            field(p.desc(), D_BOUNDS, "lo", json("{\"title\": \"lo\", \"dataType\": \"map\", \"keys\": {\"dataType\": \"integer\"}, \"values\": {\"$ref\": \""
                    + ref(D_BOUNDS) + "\"}}"));
            defs(p.bp()).put("t/aiken/ranged/types/M", json("{\"dataType\": \"map\", \"keys\": {\"$ref\": \"#/definitions/Int\"}, \"values\": {\"$ref\": \""
                    + ref("t/aiken/ranged/types/M") + "\"}}"));
            field(p.bp(), BP_BOUNDS, "lo", json("{\"title\": \"lo\", \"dataType\": \"map\", \"keys\": {\"$ref\": \"#/definitions/Int\"}, \"values\": {\"$ref\": \""
                    + ref("t/aiken/ranged/types/M") + "\"}}"));
        }), loTyped("Data"), "is sum in the description but map in the Aiken blueprint");
    }

    @Test
    void aSelfReferenceCycle_isRefusedAndTerminates() {
        refused(with(p -> {
            defs(p.bp()).put("t/aiken/ranged/types/Loop", json("{\"$ref\": \"" + ref("t/aiken/ranged/types/Loop") + "\"}"));
            field(p.bp(), BP_STATE, "n", json("{\"title\": \"n\", \"$ref\": \"" + ref("t/aiken/ranged/types/Loop") + "\"}"));
        }), nTyped("Loop"), "reference cycle");
    }
}
