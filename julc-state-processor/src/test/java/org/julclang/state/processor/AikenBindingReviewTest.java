package org.julclang.state.processor;

import org.julclang.state.aiken.Json;
import org.julclang.state.aiken.Blueprint;
import org.julclang.state.processor.gen.AikenBindingReader;
import org.julclang.state.processor.gen.AikenDeclarations;
import org.julclang.state.processor.ir.ContractIR;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.UnaryOperator;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * ADR-0026 M2, review r1 on #238 (Codex C3-C5, C8): the binding fails closed. A duplicate method entry, a method or an
 * invariant mapped to another function, a read whose imported contract is unresolved or whose declaration is missing,
 * and parameter, result or component types that contradict the Java are each refused; so is a blueprint with two
 * handlers of one name.
 */
class AikenBindingReviewTest {

    private static final String SHA = "0".repeat(64);

    private static String board() {
        return AikenTestSupport.resource("aiken/board/binding.json.txt").replace("@TYPES@", SHA).replace("@TRANSITIONS@", SHA);
    }

    private static String reader() {
        return AikenTestSupport.resource("aiken/reader/binding.json.txt").replace("@TYPES@", SHA).replace("@TRANSITIONS@", SHA);
    }

    private static AikenBindingReader.Binding parse(String text) {
        return AikenBindingReader.parse(text.getBytes(StandardCharsets.UTF_8));
    }

    private static ContractIR boardIr() {
        return AikenTestSupport.ir("t/aiken/Board.java", AikenTestSupport.marked(AikenTestSupport.resource("aiken/board/Board.java.txt"), null));
    }

    private static void refusedByTheIr(String binding, UnaryOperator<String> edit, ContractIR ir, String fragment) {
        String edited = edit.apply(binding);
        assertFalse(edited.equals(binding), "the edit applies");
        var b = parse(edited);
        var e = assertThrows(IllegalStateException.class, () -> AikenBindingReader.verify(b, ir));
        assertTrue(e.getMessage().contains(fragment), e.getMessage());
    }

    @Test
    void theBoardFixture_verifies() {
        AikenBindingReader.verify(parse(board()), boardIr());
    }

    @Test
    void aDuplicateMethodEntry_isRefused() {
        // C3: a second "spend" entry, first, targeting stamp's function: a lookup by name would pick it.
        String dup = "{\"method\": \"spend\", \"kind\": \"action\", \"function\": \"stamp\",\n"
                + "     \"params\": [{\"java\": \"s__\", \"javaType\": \"Board.State\", \"aiken\": \"state\", \"type\": \"State\", \"role\": \"state\"}],\n"
                + "     \"hasCtx\": false, \"returns\": {\"kind\": \"state\", \"javaType\": \"Board.State\", \"type\": \"State\"}},\n    ";
        String text = board().replace("{\"method\": \"spend\",", dup + "{\"method\": \"spend\",");
        var e = assertThrows(IllegalArgumentException.class, () -> parse(text));
        assertTrue(e.getMessage().contains("methods names spend twice"), e.getMessage());
    }

    @Test
    void aMethodOrInvariantMappedToAnotherFunction_isRefused() {
        // C3: an alias, two swapped functions, and an invariant redirected to the other invariant's predicate.
        refusedByTheIr(board(), s -> s.replace("\"function\": \"stamp\"", "\"function\": \"audit\""), boardIr(),
                "gives stamp the function audit");
        refusedByTheIr(board(), s -> s.replace("\"function\": \"set_members\"", "\"function\": \"setmembers\""), boardIr(),
                "gives setMembers the function setmembers");
        refusedByTheIr(board(), s -> s.replace("\"function\": \"invariant__within_cap\"", "\"function\": \"invariant__someone\""), boardIr(),
                "gives invariant withinCap the function invariant__someone");
        // The hex form of the same name is the same symbol.
        AikenBindingReader.verify(parse(board().replace("\"function\": \"stamp\"", "\"function\": \"u_7374616d70\"")), boardIr());
    }

    @Test
    void contradictoryParameterAndResultTypes_areRefused() {
        // C5: names and order kept, types changed (Codex's mutations of the Board binding).
        refusedByTheIr(board(), s -> s.replaceFirst("\"javaType\": \"Board.Config\", \"aiken\": \"_params\"",
                "\"javaType\": \"BigInteger\", \"aiken\": \"_params\""), boardIr(), "the types BigInteger -> Config, not Board.Config -> Config");
        refusedByTheIr(board(), s -> s.replaceFirst("\"aiken\": \"_params\", \"type\": \"Config\"", "\"aiken\": \"_params\", \"type\": \"Int\""),
                boardIr(), "-> Int, not Board.Config -> Config");
        refusedByTheIr(board(), s -> s.replace("{\"java\": \"amount\", \"javaType\": \"BigInteger\", \"aiken\": \"amount\", \"type\": \"Int\"",
                "{\"java\": \"amount\", \"javaType\": \"BigInteger\", \"aiken\": \"amount\", \"type\": \"ByteArray\""), boardIr(),
                "gives amount of spend the types BigInteger -> ByteArray");
        refusedByTheIr(board(), s -> s.replaceFirst("\"returns\": \\{\"kind\": \"state\", \"javaType\": \"Board.State\", \"type\": \"State\"\\}",
                "\"returns\": {\"kind\": \"state\", \"javaType\": \"Board.State\", \"type\": \"Int\"}"), boardIr(), "gives the result of");
        // A result record's component retyped: refused against the Java record's components.
        var b = parse(board().replace("\"Outcome\": [{\"name\": \"state\", \"type\": \"State\"}, {\"name\": \"payouts\", \"type\": \"List<Payout>\"}",
                "\"Outcome\": [{\"name\": \"state\", \"type\": \"State\"}, {\"name\": \"payouts\", \"type\": \"Int\"}"));
        var e = assertThrows(IllegalStateException.class, () -> AikenBindingReader.verifyFields(b, boardIr(),
                java -> java.equals("Board.Outcome") ? List.of(new AikenBindingReader.JavaComponent("state", "Board.State"),
                        new AikenBindingReader.JavaComponent("payouts", "JulcList<Payout>"),
                        new AikenBindingReader.JavaComponent("events", "JulcList<Board.Event>")) : names(b, java)));
        assertTrue(e.getMessage().contains("gives the component payouts of the result Outcome the type Int, not List<Payout>"), e.getMessage());
    }

    /** The binding's own field names of the record or variant the binding maps {@code java} to (types not compared). */
    private static List<AikenBindingReader.JavaComponent> names(AikenBindingReader.Binding b, String java) {
        String key = b.aikenType(java);
        for (var v : b.variants()) if (v.java().equals(java)) key = v.constructor();
        var fs = key == null ? null : b.fields().get(key);
        if (fs == null) {
            var rs = key == null ? null : b.results().get(key);
            return rs == null ? null : rs.stream().map(r -> new AikenBindingReader.JavaComponent(r.name(), null)).toList();
        }
        return fs.stream().map(f -> new AikenBindingReader.JavaComponent(f.name(), null)).toList();
    }

    @Test
    void aReadWithoutItsDeclaration_orRetyped_isRefused() {
        ContractIR readerIr = AikenTestSupport.irs(List.of(
                AikenTestSupport.source("t/aiken/Reader.java", AikenTestSupport.marked(AikenTestSupport.resource("aiken/reader/Reader.java.txt"), null)),
                AikenTestSupport.source("t/aiken/Feed.java", AikenTestSupport.marked(AikenTestSupport.resource("aiken/feed/Feed.java.txt"), null))))
                .get("Reader");
        AikenBindingReader.verify(parse(reader()), readerIr);
        // C4: the foreign state's fields removed: refused when parsed.
        var e = assertThrows(IllegalArgumentException.class, () -> parse(reader().replaceFirst(
                "\"Feed_State\": \\[\\{\"name\": \"publisher\", \"aiken\": \"publisher\", \"type\": \"ByteArray\"\\}, "
                        + "\\{\"name\": \"price\", \"aiken\": \"price\", \"type\": \"Int\"\\}\\]", "\"Other\": []")));
        assertTrue(e.getMessage().contains("fields has no Feed_State"), e.getMessage());
        // A second declaration of the same contract.
        var d = assertThrows(IllegalArgumentException.class, () -> parse(reader().replace(
                "\"foreign\": [{\"contract\": \"Feed\", \"fqcn\": \"t.aiken.Feed\", \"state\": \"Feed_State\"}]",
                "\"foreign\": [{\"contract\": \"Feed\", \"fqcn\": \"t.aiken.Feed\", \"state\": \"Feed_State\"}, "
                        + "{\"contract\": \"Feed\", \"fqcn\": \"t.aiken.Feed\", \"state\": \"Feed_State\"}]")));
        assertTrue(d.getMessage().contains("foreign declares Feed twice"), d.getMessage());
        // The read's Java type is not the IR's.
        refusedByTheIr(reader(), s -> s.replace("{\"java\": \"got\", \"javaType\": \"Feed.State\"", "{\"java\": \"got\", \"javaType\": \"Feed.Last\""),
                readerIr, "gives the read got of");
    }

    @Test
    void anUnresolvedImportedContract_isAnError() {
        // C4: the foreign class is not in the build: an error, never skipped.
        var built = AikenBackendEndToEndTest.build("reader", false, s -> s.replace("\"fqcn\": \"t.aiken.Feed\"", "\"fqcn\": \"absent.Feed\""),
                s -> s, s -> s, null, List.of(AikenTestSupport.source("t/aiken/Feed.java",
                        AikenTestSupport.marked(AikenTestSupport.resource("aiken/feed/Feed.java.txt"), null))));
        assertFalse(built.result().success());
        assertTrue(built.result().hasError("imports Feed as absent.Feed, which this build does not have"), built.result().errors().toString());
    }

    @Test
    void anImportedContractOfTheSameSimpleNameInAnotherPackage_isRefused() {
        // F3 (#238 r2): other.Feed exists, with its state's fields reversed, but the read's parameter is t.aiken.Feed.State;
        // classes are told apart by their fully qualified names.
        String feed = AikenTestSupport.marked(AikenTestSupport.resource("aiken/feed/Feed.java.txt"), null);
        String other = feed.replace("package t.aiken;", "package other;")
                .replace("public record State(byte[] publisher, BigInteger price) {}", "public record State(BigInteger price, byte[] publisher) {}")
                .replace("return new State(publisher, price);", "return new State(price, publisher);")
                .replace("return new State(s__.publisher(), newPrice);", "return new State(newPrice, s__.publisher());");
        for (String edit : List.of("package other;", "State(BigInteger price, byte[] publisher)", "new State(price, publisher)",
                "new State(newPrice, s__.publisher())")) {
            assertTrue(other.contains(edit), "the edit applies: " + edit);
        }
        var built = AikenBackendEndToEndTest.build("reader", false, s -> s.replace("\"fqcn\": \"t.aiken.Feed\"", "\"fqcn\": \"other.Feed\""),
                s -> s, s -> s, null, List.of(AikenTestSupport.source("t/aiken/Feed.java", feed), AikenTestSupport.source("other/Feed.java", other)));
        assertFalse(built.result().success());
        assertTrue(built.result().hasError("gives the read got of peek the contract other.Feed, but its parameter's type is a member of t.aiken.Feed"),
                built.result().errors().toString());
    }

    /** Feed with a nested record in its state (Fable's r2 probe, V6). */
    private static String feedWithInner() {
        String j = AikenTestSupport.marked(AikenTestSupport.resource("aiken/feed/Feed.java.txt"), null);
        String k = j.replace("public record State(byte[] publisher, BigInteger price) {}",
                        "public record Inner(BigInteger a, BigInteger b) {}\n    public record State(byte[] publisher, BigInteger price, Inner inner) {}")
                .replace("return new State(publisher, price);", "return new State(publisher, price, new Inner(price, price));")
                .replace("return new State(s__.publisher(), newPrice);", "return new State(s__.publisher(), newPrice, s__.inner());");
        assertFalse(k.equals(j), "the edit applies");
        return k;
    }

    private static AikenBackendEndToEndTest.Built nestedRead(boolean withEntry, boolean swapped) {
        UnaryOperator<String> types = t -> {
            String r = t.replace("  publisher: ByteArray,\n  price: Int,\n}", "  publisher: ByteArray,\n  price: Int,\n  inner: Feed_Inner,\n}\n\npub type Feed_Inner {\n"
                    + (swapped ? "  b: Int,\n  a: Int,\n" : "  a: Int,\n  b: Int,\n") + "}");
            assertFalse(r.equals(t), "the types edit applies");
            return r;
        };
        UnaryOperator<String> binding = b -> {
            String r = b.replace("\"Feed.State\": \"Feed_State\",", "\"Feed.State\": \"Feed_State\",\n    \"Feed.Inner\": \"Feed_Inner\",")
                    .replace("{\"name\": \"price\", \"aiken\": \"price\", \"type\": \"Int\"}]",
                            "{\"name\": \"price\", \"aiken\": \"price\", \"type\": \"Int\"}, {\"name\": \"inner\", \"aiken\": \"inner\", \"type\": \"Feed_Inner\"}]"
                                    + (withEntry ? ",\n    \"Feed_Inner\": [{\"name\": \"a\", \"aiken\": \"a\", \"type\": \"Int\"}, {\"name\": \"b\", \"aiken\": \"b\", \"type\": \"Int\"}]" : ""));
            assertFalse(r.equals(b), "the binding edit applies");
            return r;
        };
        return AikenBackendEndToEndTest.build("reader", false, binding, types, s -> s, null,
                List.of(AikenTestSupport.source("t/aiken/Feed.java", feedWithInner())));
    }

    @Test
    void aNestedRecordOfAReadState_isDeclaredAsTheJavaHasIt() {
        // V6 (#238 r2, Fable's ProbeNestedReadTest): the control builds; a swapped declaration is refused with or without a
        // fields entry (the reached record is required, not only the listed ones).
        var control = nestedRead(true, false);
        assertTrue(control.result().success(), control.result().errors().toString());
        var swapped = nestedRead(true, true);
        assertFalse(swapped.result().success());
        assertTrue(swapped.result().hasError("gives Feed_Inner the fields [a: Int, b: Int], but its types module declares [b: Int, a: Int]"),
                swapped.result().errors().toString());
        var noEntry = nestedRead(false, true);
        assertFalse(noEntry.result().success());
        assertTrue(noEntry.result().hasError("has Feed_Inner declare b: Int where Feed.Inner has a"), noEntry.result().errors().toString());
        var noEntryInOrder = nestedRead(false, false);
        assertFalse(noEntryInOrder.result().success());
        assertTrue(noEntryInOrder.result().hasError("gives Feed_Inner (Feed.Inner) the fields null"), noEntryInOrder.result().errors().toString());
    }

    @Test
    void aTypeOfTheTypesModuleRedirectedToAnotherModule_isRefused() {
        // V6 (#238 r2): a type with a fields entry is the types module's; typeModules may not place it elsewhere.
        var built = AikenBackendEndToEndTest.build("reader", false,
                s -> s.replace("\"typeModules\": {", "\"typeModules\": {\"Feed_State\": \"t/aiken/feed/types\", "), s -> s, s -> s, null,
                List.of(AikenTestSupport.source("t/aiken/Feed.java", AikenTestSupport.marked(AikenTestSupport.resource("aiken/feed/Feed.java.txt"), null))));
        assertFalse(built.result().success());
        assertTrue(built.result().hasError("places Feed_State in t/aiken/feed/types, but its types module declares it"), built.result().errors().toString());
    }

    @Test
    void anEnumDeclaredWithItsConstructorsInAnotherOrder_isRefused() {
        // F5 (#238 r2): the constructors of an enum the contract reaches are its variants' in permitted order. The walk is the
        // same for an imported contract's types (a read state, in no blueprint) as for the contract's own.
        var built = AikenBackendEndToEndTest.build("board", false, s -> s,
                t -> t.replace("  Spent { to: ByteArray, amount: Int }\n  Stamped { at: Int }\n", "  Stamped { at: Int }\n  Spent { to: ByteArray, amount: Int }\n"),
                s -> s, null);
        assertFalse(built.result().success());
        assertTrue(built.result().hasError("has the enum Event with the constructors [Stamped, Spent], but Board.Event permits [Spent, Stamped]"),
                built.result().errors().toString());
    }

    @Test
    void aTypesModuleDeclaringATypeTwice_isRefused() {
        // F4 (#238 r2): a second declaration never overrides the first.
        var e = assertThrows(IllegalArgumentException.class, () -> AikenDeclarations.types("pub type A { x: Int }\ntype A { y: Int }\n"));
        assertTrue(e.getMessage().contains("declared twice"), e.getMessage());
        assertEquals(List.of(new AikenDeclarations.Decl("x", "Int")),
                AikenDeclarations.parse("// type B { z: Int }\npub type A { x: Int }\nconst s = @\"type C { w: Int }\"\n").get("A"));
        assertFalse(AikenDeclarations.parse("const s = @\"pub type C { w: Int }\"\n").containsKey("C"));
    }

    @Test
    void aReadStateDeclaredInAnotherOrder_isRefused() {
        // V2: Feed_State's two fields swapped in types.ak, the binding left alone (and rehashed): every other static check
        // passed this; the declaration check refuses it before the Aiken build.
        var built = AikenBackendEndToEndTest.build("reader", false, s -> s,
                t -> t.replace("  publisher: ByteArray,\n  price: Int,\n", "  price: Int,\n  publisher: ByteArray,\n"), s -> s, null,
                List.of(AikenTestSupport.source("t/aiken/Feed.java", AikenTestSupport.marked(AikenTestSupport.resource("aiken/feed/Feed.java.txt"), null))));
        assertFalse(built.result().success());
        assertTrue(built.result().errors().toString().contains("gives Feed_State the fields"), built.result().errors().toString());
    }

    @Test
    void theDeclarationsOfATypesModule_areReadInOrder() {
        var d = AikenDeclarations.parse("""
                //// header
                use joust/funds.{ForeignInstance}

                /// The state.
                pub type State {
                  last: Int,
                  // a comment
                  source: ForeignInstance,
                  m: Pairs<ByteArray, List<Int>>,
                }

                pub type Event {
                  Spent { to: ByteArray, amount: Int }
                  Joined {
                    member: ByteArray,
                  }
                  Closed
                }
                """);
        assertEquals(List.of(new AikenDeclarations.Decl("last", "Int"), new AikenDeclarations.Decl("source", "ForeignInstance"),
                new AikenDeclarations.Decl("m", "Pairs<ByteArray,List<Int>>")), d.get("State"));
        assertEquals(List.of(new AikenDeclarations.Decl("to", "ByteArray"), new AikenDeclarations.Decl("amount", "Int")), d.get("Spent"));
        assertEquals(List.of(new AikenDeclarations.Decl("member", "ByteArray")), d.get("Joined"));
        assertEquals(List.of(), d.get("Closed"));
        // R1 (#238 r4): an alias is refused (a local one may shadow the prelude's List).
        var e = assertThrows(IllegalArgumentException.class, () -> AikenDeclarations.parse("pub type Alias = Int\n"));
        assertTrue(e.getMessage().contains("the type alias Alias"), e.getMessage());
    }

    @Test
    void aTypesModuleBeyondTheDslsForm_isRefused() {
        // R1 (#238 r4): only use lines of the library modules (names they offer, no `as`) and records or enums, none of a
        // reserved name.
        var uses = Map.<String, java.util.Set<String>>of("joust/funds", java.util.Set.of("ForeignInstance", "Send"), "joust/value", java.util.Set.of("Value"));
        AikenDeclarations.verifyModule("//// doc\nuse joust/funds.{ForeignInstance, Send}\n\n/// x\npub type State {\n  v: List<Int>,\n}\n"
                + "pub type Mode {\n  First\n  Second { n: Int }\n}\n", uses);
        for (var c : List.of(
                List.of("pub type List<a> = List<Int>\n", "the type alias List"),
                List.of("pub type ByteArray { Wrong }\n", "declares the type ByteArray"),
                List.of("pub type Mode { Some }\n", "declares the constructor Some"),
                List.of("use t/feed/types.{Other as ByteArray}\n", "it imports t/feed/types"),
                List.of("use joust/funds.{Send as ByteArray}\n", "it imports Send as ByteArray from joust/funds"),
                List.of("use joust/funds.{Deposit}\n", "it imports Deposit from joust/funds"),
                List.of("use joust/funds\n", "it imports joust/funds without a list of names"),
                List.of("pub const x = 1\n", "an unexpected const"),
                List.of("pub fn f() { 1 }\n", "an unexpected fn"))) {
            var e = assertThrows(IllegalArgumentException.class, () -> AikenDeclarations.verifyModule(c.get(0), uses), c.get(0));
            assertTrue(e.getMessage().contains(c.get(1)), c.get(0) + ": " + e.getMessage());
        }
    }

    @Test
    @SuppressWarnings("unchecked")
    void aBlueprintWithTwoHandlersOfOneName_isRefused() {
        // C8: both orders (the duplicate first or last).
        var handler = new LinkedHashMap<String, Object>(Map.of("title", "board.board.mint", "compiledCode", "4100", "hash", "4a3a920b351d616471143f01c6f03bd506ac15ff3e76faaf6cbc0439"));
        var other = new LinkedHashMap<String, Object>(Map.of("title", "board.board.spend", "compiledCode", "4100", "hash", "4a3a920b351d616471143f01c6f03bd506ac15ff3e76faaf6cbc0439"));
        for (var order : List.of(List.of(handler, handler, other), List.of(other, handler, handler))) {
            var bp = new LinkedHashMap<String, Object>(Map.of("preamble", Map.of("title", "joust/contracts", "plutusVersion", "v3"),
                    "validators", new ArrayList<>(order), "definitions", Map.of()));
            var e = assertThrows(IllegalArgumentException.class, () -> Blueprint.parse(Json.write(bp)).validator("board.board"));
            assertTrue(e.getMessage().contains("has two handlers board.board.mint"), e.getMessage());
        }
    }
}
