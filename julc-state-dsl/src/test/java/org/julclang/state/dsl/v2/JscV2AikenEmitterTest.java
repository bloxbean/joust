package org.julclang.state.dsl.v2;

import org.julclang.state.aiken.AikenResources;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.TreeSet;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.*;

/**
 * ADR-0026 M1 (D3, D3a): the Aiken emitter's output for the M1 contracts (golden files), the binding file, the Java
 * marker, the message keys shared with the Java lowering (I8), and the JuLC lowering left unchanged.
 * {@code -Djsc.writeAikenGolden=true} rewrites the golden files (review the diff).
 */
class JscV2AikenEmitterTest {

    static final Path EXAMPLES = Path.of("../examples/dsl/src/main/jsc/org/julclang/state/examples/dsl");
    static final Path GOLDEN = Path.of("src/test/resources/aiken/golden");
    /**
     * The M1 contracts (ADR-0026 §8): the examples the Aiken backend builds at M1. StdMath is not one: it calls
     * std/math's expMod, which the backend refuses (JscV2AikenGateTest); the coverage contract StdMathRest keeps the rest.
     */
    static final List<String> M1 = List.of("Counter2", "Pledges", "Vectors", "Vault", "Escrow", "Oracle", "Guards", "Branches");

    /**
     * The M2 contracts (ADR-0026 §8): Shop is not one, it imports a {@code .jsc} library (moved to M4 with that feature,
     * JscV2AikenGateTest).
     */
    static final List<String> M2 = List.of("Crowdfund", "StdBytes", "Coins", "Wards", "Dex", "Pot", "Council", "Ratio", "Stash",
            "StashReader", "Tips", "Tipper", "Stall", "Kiosk");

    /**
     * Examples ADR-0026 §8 lists under M3 whose every feature is M2's, so the gate (feature-based) builds them now: Inbox
     * (a memo of every shape a decoder decides) and Treasury (quorum, authorized, events, an invariant). TwinReader stays
     * M3: the contract it imports (Twin, owned objects) is refused, so it is too (#236 r1).
     */
    static final List<String> M2_EARLY = List.of("Inbox", "Treasury");

    static List<String> m1() {
        return M1;
    }

    /** Every contract the backend builds so far: M1's and M2's. */
    static List<String> built() {
        var out = new java.util.ArrayList<>(M1);
        out.addAll(M2);
        out.addAll(M2_EARLY);
        return out;
    }

    static String source(String name) throws Exception {
        return Files.readString(EXAMPLES.resolve(name + ".jsc"));
    }

    /** The SHA-256 of {@code file}'s checked-in bytes, by the JDK alone (an implementation independent of the dsl's). */
    static String independentSha256(Path file) throws Exception {
        return java.util.HexFormat.of().formatHex(java.security.MessageDigest.getInstance("SHA-256").digest(Files.readAllBytes(file)));
    }

    /** The example {@code name}, lowered for Aiken as the build lowers it (its contract imports resolved in the examples). */
    static JscV2.AikenLowered aiken(String name) throws Exception {
        String id = Examples.DIR + name + ".jsc";
        return JscV2.lowerAiken(source(name), name + ".jsc", id, Examples.modules(), JavaLibraries.NONE);
    }

    /** The JuLC lowering of the example {@code name}, as the build lowers it. */
    static JscV2.Lowered julc(String name) throws Exception {
        return JscV2.lower(source(name), name + ".jsc", Examples.DIR + name + ".jsc", Examples.modules());
    }

    @ParameterizedTest
    @MethodSource("built")
    void theContractsMatchTheirGoldenModules(String name) throws Exception {
        var a = aiken(name);
        var files = Map.of("types.ak", a.typesAk(), "transitions.ak", a.transitionsAk(), a.contract() + ".aiken.json", a.bindingJson());
        Path dir = GOLDEN.resolve(name);
        if (Boolean.getBoolean("jsc.writeAikenGolden")) {
            Files.createDirectories(dir);
            for (var e : files.entrySet()) Files.writeString(dir.resolve(e.getKey()), e.getValue());
            return;
        }
        for (var e : files.entrySet()) {
            Path f = dir.resolve(e.getKey());
            assertTrue(Files.exists(f), f + " is missing: run with -Djsc.writeAikenGolden=true");
            assertEquals(Files.readString(f), e.getValue(), name + "'s " + e.getKey() + " changed: run with -Djsc.writeAikenGolden=true and review");
        }
    }

    @ParameterizedTest
    @MethodSource("built")
    void theJavaIsTheJulcLoweringPlusTheAnnotation(String name) throws Exception {
        var a = aiken(name);
        var julc = julc(name);
        // ADR-0026 D3a (r9): two lines differ from the JuLC lowering: the annotation on the class (fully qualified, no import:
        // #230 r5 D19), and the Javadoc's line for readers. The digest is the checked-in golden binding's SHA-256, computed
        // here with the JDK's MessageDigest, never through the production helper (#230 r5 D20).
        String sha = independentSha256(GOLDEN.resolve(name).resolve(a.contract() + ".aiken.json"));
        String note = " * Built with the Aiken on-chain backend (ADR-0026 D3a): see its @OnchainBinding.\n";
        String ann = "@org.julclang.state.api.OnchainBinding(backend = \"aiken\", sha256 = \"" + sha + "\")\n";
        String java = a.lowered().java();
        assertTrue(java.contains(note + " */\n" + ann), java);
        assertFalse(java.contains("import org.julclang.state.api.OnchainBinding"), "no import (D19)");
        assertEquals(julc.java(), java.replace(note, "").replace(ann, ""), "only those lines differ from the JuLC lowering");
        assertFalse(julc.java().contains("OnchainBinding"), "a JuLC build's Java is not annotated");
        assertEquals(sha, a.bindingSha256());
        assertTrue(a.bindingSha256().matches("[0-9a-f]{64}"));
        assertEquals(julc.abiJson(), a.lowered().abiJson());
        assertEquals(julc.irJson(), a.lowered().irJson());
        assertEquals(julc.messages(), a.lowered().messages());
    }

    /** I8: the Aiken code traces exactly the messages the Java lowering's script can (requires, keys, adapters' domains). */
    @ParameterizedTest
    @MethodSource("built")
    void theMessageKeysAreTheJavaLoweringsKeys(String name) throws Exception {
        var a = aiken(name);
        var java = a.lowered().messages().stream().map(JscV2.Site::message).collect(Collectors.toCollection(TreeSet::new));
        // Review r3 on #236: beyond the Java lowering's keys, only the entry decode's (#params: of a method that reads the
        // params, #read: of a read state): a malformed deployment input's trace class, an I8 exception for those inputs.
        var extra = new TreeSet<>(a.messages());
        extra.removeAll(java);
        assertTrue(new TreeSet<>(a.messages()).containsAll(java), name + ": " + java + " vs " + a.messages());
        assertTrue(extra.stream().allMatch(k -> k.startsWith("#params:") || k.startsWith("#read:")), name + ": " + extra);
        // And every one of them is in the Aiken source, as a literal or in a support function the source calls.
        for (String m : a.messages()) {
            // A require's literal, or (M2) a checked input's key handed to its decoder (#memo:).
            boolean literal = a.transitionsAk().contains("fail @" + AikenEmitter.str(m)) || a.transitionsAk().contains("(funds.deposits, @" + AikenEmitter.str(m) + ")")
                    || a.transitionsAk().contains(", @" + AikenEmitter.str(m) + ")");   // an entry decode's key
            boolean adapter = AikenStd.twins().stream().anyMatch(t -> t.messages().contains(m)
                    && a.transitionsAk().contains(t.function() + "("));
            assertTrue(literal || adapter, name + ": " + m);
        }
    }

    @Test
    void theBindingFileNamesEveryJavaTypeAndMethod() throws Exception {
        var a = aiken("Pledges");
        @SuppressWarnings("unchecked")
        var b = (Map<String, Object>) AbiCheck.Json.parseStrict(a.bindingJson());
        assertEquals(AikenBinding.SCHEMA, b.get("schema"));
        assertEquals("org.julclang.state.examples.dsl.Pledges", b.get("contract"));
        assertEquals("org/julclang/state/examples/dsl/pledges", b.get("module"));
        assertEquals("Pledges.jsc", b.get("source"));
        @SuppressWarnings("unchecked")
        var types = (Map<String, Object>) b.get("types");
        assertEquals("State", types.get("Pledges.State"));
        assertEquals("Share", types.get("Pledges.Share"));
        assertEquals("List<Share>", types.get("JulcList<Pledges.Share>"));
        assertEquals("Option<ByteArray>", types.get("Optional<byte[]>"));
        assertEquals("Int", types.get("BigInteger"));
        assertEquals("ByteArray", types.get("byte[]"));
        assertEquals("Ctx", types.get("Ctx"));
        assertEquals("List<Payout>", types.get("JulcList<Payout>"));
        @SuppressWarnings("unchecked")
        var files = (Map<String, Object>) b.get("files");
        assertEquals(AikenBinding.sha256(a.typesAk()), files.get("types.ak"));
        assertEquals(AikenBinding.sha256(a.transitionsAk()), files.get("transitions.ak"));
        @SuppressWarnings("unchecked")
        var methods = (List<Map<String, Object>>) b.get("methods");
        var ir = JscV2.check(source("Pledges"), "Pledges.jsc", null);
        assertEquals(ir.methods().stream().map(Ir.Method::name).toList(), methods.stream().map(m -> m.get("method")).toList());
        var shareOf = methods.stream().filter(m -> m.get("method").equals("shareOf")).findFirst().orElseThrow();
        assertEquals("share_of", shareOf.get("function"));
        assertEquals("view", shareOf.get("kind"));
        assertEquals(List.of(Map.of("java", "s__", "javaType", "Pledges.State", "aiken", "state", "type", "State", "role", "state"),
                Map.of("java", "who", "javaType", "byte[]", "aiken", "who", "type", "ByteArray", "role", "arg")), shareOf.get("params"));
        assertEquals(Map.of("kind", "value", "javaType", "BigInteger", "type", "Int"), shareOf.get("returns"));
        var distribute = methods.stream().filter(m -> m.get("method").equals("distribute")).findFirst().orElseThrow();
        assertEquals(Boolean.TRUE, distribute.get("hasCtx"));
        assertEquals(Map.of("kind", "payouts", "javaType", "JulcList<Payout>", "type", "List<Payout>"), distribute.get("returns"));
        // Every Aiken function the binding names is a pub fn of transitions.ak, with the parameters it lists.
        for (var m : methods) {
            @SuppressWarnings("unchecked")
            var params = (List<Map<String, Object>>) m.get("params");
            String sig = "pub fn " + m.get("function") + "(" + params.stream().map(x -> x.get("aiken") + ": " + x.get("type"))
                    .collect(Collectors.joining(", ")) + ") -> " + ((Map<?, ?>) m.get("returns")).get("type") + " {";
            assertTrue(a.transitionsAk().contains(sig), sig);
        }
    }

    @Test
    void theM2BindingNamesRolesRecordsParamsAndForeignTypes() throws Exception {
        // Binding /2 (ADR-0026 M2): each parameter's role, a record result's components, the params, the imported
        // contracts' types and the library types' modules; Council's events and invariants.
        @SuppressWarnings("unchecked")
        var b = (Map<String, Object>) AbiCheck.Json.parseStrict(aiken("Tipper").bindingJson());
        @SuppressWarnings("unchecked")
        var methods = (List<Map<String, Object>>) b.get("methods");
        var tip = methods.stream().filter(m -> m.get("method").equals("tip")).findFirst().orElseThrow();
        @SuppressWarnings("unchecked")
        var params = (List<Map<String, Object>>) tip.get("params");
        assertEquals(List.of("state", "params", "reads", "arg", "arg", "arg", "ctx", "funds"), params.stream().map(x -> x.get("role")).toList());
        assertEquals(Map.of("java", "jar", "javaType", "Tips.State", "aiken", "jar", "type", "Tips_State", "role", "reads", "reads", "jar",
                "contract", "Tips"), params.get(2));
        assertEquals(Map.of("kind", "record", "record", "Received", "javaType", "Tipper.Received", "type", "Received"), tip.get("returns"));
        assertEquals(Map.of("Received", List.of(Map.of("name", "state", "type", "State"), Map.of("name", "accepted", "type", "Value"),
                Map.of("name", "deposits", "type", "List<Deposit>")), "Outcome", List.of(Map.of("name", "state", "type", "State"),
                Map.of("name", "sends", "type", "List<Send>"))), b.get("results"));
        assertEquals(Map.of("java", "Tipper.Config", "type", "Config"), b.get("params"));
        assertEquals(List.of(Map.of("contract", "Tips", "fqcn", "org.julclang.state.examples.dsl.Tips", "state", "Tips_State")), b.get("foreign"));
        @SuppressWarnings("unchecked")
        var types = (Map<String, Object>) b.get("types");
        assertEquals("Tips_State", types.get("Tips.State"));
        assertEquals("Pairs<ByteArray, Int>", types.get("JulcMap<byte[], BigInteger>"));
        assertEquals("Option<Tips_Last>", types.get("Optional<Tips.Last>"));
        @SuppressWarnings("unchecked")
        var modules = (Map<String, Object>) b.get("typeModules");
        assertEquals("joust/value", modules.get("Value"));
        assertEquals("joust/funds", modules.get("Deposit"));
        assertEquals("joust/funds", modules.get("ForeignInstance"));
        @SuppressWarnings("unchecked")
        var fields = (Map<String, Object>) b.get("fields");
        assertTrue(fields.containsKey("Config") && fields.containsKey("Tips_State") && fields.containsKey("Received"), fields.keySet().toString());

        @SuppressWarnings("unchecked")
        var c = (Map<String, Object>) AbiCheck.Json.parseStrict(aiken("Council").bindingJson());
        assertEquals(Map.of("java", "Council.Event", "type", "Event"), c.get("events"));
        @SuppressWarnings("unchecked")
        var invariants = (List<Map<String, Object>>) c.get("invariants");
        assertEquals(List.of("withinCap", "someone"), invariants.stream().map(x -> x.get("name")).toList());
        assertEquals("invariant__within_cap", invariants.get(0).get("function"));
        assertEquals(2, ((List<?>) invariants.get(0).get("params")).size(), "withinCap reads the params");
        assertEquals(1, ((List<?>) invariants.get(1).get("params")).size());
        @SuppressWarnings("unchecked")
        var ctypes = (Map<String, Object>) c.get("types");
        assertEquals("List<Event>", ctypes.get("JulcList<Council.Event>"));
        assertTrue(aiken("Council").transitionsAk().contains("pub fn invariant__within_cap(state: State, params: Config) -> Bool {"));
    }

    @Test
    void anOutcomeAndEnumsAreBound() throws Exception {
        var a = JscV2.lowerAiken("""
                jsc 1
                package t
                enum Phase { Open, Closed { since: Int } }
                contract Shop {
                  state { owner: Key, phase: Phase }
                  init() { return { owner: caller, phase: Open } }
                  action sell(to: Key, n: Int) only owner {
                    pay(to, n)
                    return { ...state, phase: Closed { since: n } }
                  }
                  destroy close() only owner { pay(owner, balance) }
                }
                """, "Shop.jsc");
        @SuppressWarnings("unchecked")
        var b = (Map<String, Object>) AbiCheck.Json.parseStrict(a.bindingJson());
        assertEquals(List.of(Map.of("java", "Shop.Open", "type", "Phase", "constructor", "Open", "tag", 0L),
                Map.of("java", "Shop.Closed", "type", "Phase", "constructor", "Closed", "tag", 1L)), b.get("variants"));
        @SuppressWarnings("unchecked")
        var types = (Map<String, Object>) b.get("types");
        assertEquals("Outcome", types.get("Shop.Outcome"));
        assertEquals("Phase", types.get("Shop.Phase"));
        assertTrue(a.typesAk().contains("pub type Outcome {\n  state: State,\n  payouts: List<Payout>,\n}"), a.typesAk());
        assertTrue(a.typesAk().contains("pub type Phase {\n  Open\n  Closed { since: Int }\n}"), a.typesAk());
        assertTrue(a.transitionsAk().contains("pub fn sell(state: State, to: ByteArray, n: Int) -> Outcome {"), a.transitionsAk());
        assertEquals("t/shop", a.modulePath());
        assertEquals("lib/t/shop/types.ak", a.typesPath());
        assertEquals("bindings/t.Shop.aiken.json", a.bindingPath());
    }

    /**
     * Review r11 C34: the operands of a comparison run in JuLC's order. JavaEmitter lowers bytes {@code a > b} and
     * {@code a >= b} as {@code lessThan(b, a)} and {@code lessThanEquals(b, a)}, so JuLC runs the right operand first; Int
     * comparisons ({@code a.compareTo(b)}) and bytes {@code <} and {@code <=} run the left one first. Each operand here can
     * fail, so the Aiken code binds and forces each where it runs: the right operand's binding is written first exactly
     * for bytes {@code >} and {@code >=}. (AikenOperandOrderDifferentialTest, on m2b, runs every operator on both backends.)
     */
    @Test
    void aComparisonsOperands_runInJulcsOrder() {
        var src = new StringBuilder("""
                jsc 1
                package t
                fn lb(i: Int): Bytes {
                  require(i >= 0, "lhs")
                  #02
                }
                fn rb(i: Int): Bytes {
                  require(i >= 0, "rhs")
                  #01
                }
                fn li(i: Int): Int {
                  require(i >= 0, "lhs")
                  2
                }
                fn ri(i: Int): Int {
                  require(i >= 0, "rhs")
                  1
                }
                contract Cmp {
                  state { n: Int }
                  init() { return { n: 0 } }
                """);
        var ops = Map.of("lt", "<", "le", "<=", "gt", ">", "ge", ">=");
        for (var op : ops.entrySet()) {
            src.append("  action b").append(op.getKey()).append("() open {\n    require(lb(n) ").append(op.getValue())
                    .append(" rb(n), \"found\")\n    return state\n  }\n");
            src.append("  action i").append(op.getKey()).append("() open {\n    require(li(n) ").append(op.getValue())
                    .append(" ri(n), \"found\")\n    return state\n  }\n");
        }
        String t = JscV2.lowerAiken(src.append("}\n").toString(), "Cmp.jsc").transitionsAk();
        for (var op : ops.entrySet()) {
            for (String kind : List.of("b", "i")) {
                String name = kind + op.getKey();
                int at = t.indexOf("pub fn " + name + "(");
                assertTrue(at >= 0, name + "\n" + t);
                int end = t.indexOf("\npub fn ", at + 1);
                String body = t.substring(at, end < 0 ? t.length() : end);
                int l = body.indexOf(kind.equals("b") ? "lb(" : "li("), r = body.indexOf(kind.equals("b") ? "rb(" : "ri(");
                assertTrue(l > 0 && r > 0, name + "\n" + body);
                boolean rightFirst = kind.equals("b") && op.getValue().startsWith(">");
                assertEquals(rightFirst, r < l, name + ": the " + (rightFirst ? "right" : "left") + " operand runs first\n" + body);
            }
        }
    }

    @Test
    void aStrictBindingIsForcedWhereItIsBound() {
        // const q = 100 / d is read once, in a lazy arm: Aiken would inline it there, so it is forced where it is bound.
        var a = JscV2.lowerAiken("""
                jsc 1
                package t
                contract Lazy {
                  state { owner: Key, n: Int }
                  init() { return { owner: caller, n: 0 } }
                  action set(d: Int, c: Bool) {
                    const q = 100 / d
                    return { ...state, n: c ? q : 0 }
                  }
                }
                """, "Lazy.jsc");
        assertTrue(a.transitionsAk().contains("let q = math.quot(100, d)\n  expect j__seq(q)\n"), a.transitionsAk());
    }

    @Test
    void aSliceOfKnownBytesHidesItsIntegersFromConstantFolding() throws Exception {
        // Aiken v1.1.23 panics when it folds a sliceByteString of constants with an integer beyond 64 bits (even on the
        // branch the domain check never takes): every integer of a slice, take or drop goes through j__opaque unless it
        // is a literal that fits 64 bits (C3: no analysis of which bytes the optimizer may know, so a fn that ignores its
        // runtime argument is covered too). JscV2AikenCompileTest compiles and runs these.
        var src = Files.readString(Path.of("src/test/resources/aiken/stress/Constants.jsc.txt"));
        var t = JscV2.lowerAiken(src, "Constants.jsc").transitionsAk();
        assertTrue(t.contains("bytes.slice(#\"010203\", j__opaque(1267650600228229401496703205376), 1)"), t);
        assertTrue(t.contains("bytes.slice(#\"010203\", 1, j__opaque(1267650600228229401496703205376 * 3))"), t);
        assertTrue(t.contains("bytes.drop(#\"616263\", j__opaque(0 - 1267650600228229401496703205376))"), t);
        assertTrue(t.contains("bytes.take(b, j__opaque(n))"), t);
        assertTrue(t.matches("(?s).*bytes\\.take\\(j__v\\d+, j__opaque\\(1267650600228229401496703205376\\)\\).*"), t);
        assertEquals(1, t.split("fn j__opaque\\(", -1).length - 1, "one helper");
        // Without a slice there is no helper.
        assertFalse(aiken("Counter2").transitionsAk().contains("j__opaque"));
    }

    @Test
    void theOutputDoesNotDependOnTheJvmLocale() throws Exception {
        // C8: under tr-TR, "INIT".toLowerCase() is "ınıt": the binding (and the sha256 in the Java) once changed with it.
        var before = java.util.Locale.getDefault();
        String kitchen = Files.readString(Path.of("src/test/resources/aiken/stress/Kitchen.jsc.txt"));
        JscV2.AikenLowered root, turkish;
        try {
            java.util.Locale.setDefault(java.util.Locale.ROOT);
            root = JscV2.lowerAiken(kitchen, "Kitchen.jsc");
            java.util.Locale.setDefault(java.util.Locale.forLanguageTag("tr-TR"));
            turkish = JscV2.lowerAiken(kitchen, "Kitchen.jsc");
        } finally {
            java.util.Locale.setDefault(before);
        }
        assertEquals(root.bindingJson(), turkish.bindingJson());
        assertEquals(root.bindingSha256(), turkish.bindingSha256());
        assertEquals(root.lowered().java(), turkish.lowered().java());
        assertEquals(root.typesAk(), turkish.typesAk());
        assertEquals(root.transitionsAk(), turkish.transitionsAk());
        assertTrue(root.bindingJson().contains("\"kind\": \"init\""), root.bindingJson());
    }

    @Test
    void theBindingNamesEveryFieldInAiken() {
        // E8: the validator generator reads state.<field> by the binding's names, never by repeating AikenNames.
        var a = JscV2.lowerAiken("""
                jsc 1
                package t
                type Entry = { list: Int, fooBar: Bytes }
                enum Phase { Idle, Done { when: Int } }
                contract F {
                  state { owner: Key, list: List<Entry>, phase: Phase }
                  init() { return { owner: caller, list: [], phase: Idle } }
                }
                """, "F.jsc");
        String b = a.bindingJson();
        assertTrue(b.contains("""
                  "fields": {
                    "State": [{"name": "owner", "aiken": "owner", "type": "ByteArray"}, {"name": "list", "aiken": "%s", "type": "List<Entry>"}, {"name": "phase", "aiken": "phase", "type": "Phase"}],
                    "Entry": [{"name": "list", "aiken": "%1$s", "type": "Int"}, {"name": "fooBar", "aiken": "foo_bar", "type": "ByteArray"}],
                    "Idle": [],
                    "Done": [{"name": "when", "aiken": "%s", "type": "Int"}]
                  },
                """.formatted(AikenNames.hex("list"), AikenNames.hex("when"))), b);
        assertTrue(a.typesAk().contains(AikenNames.hex("list") + ": List<Entry>"), a.typesAk());
    }

    @Test
    void aSpreadAloneIsTheListItself() {
        // E3: Aiken does not parse [..xs] (it needs an element before a spread).
        var a = JscV2.lowerAiken("""
                jsc 1
                package t
                contract S {
                  state { owner: Key, xs: List<Int> }
                  init() { return { owner: caller, xs: [] } }
                  action copy(ys: List<Int>) { return { ...state, xs: [...ys] } }
                }
                """, "S.jsc");
        assertTrue(a.transitionsAk().contains("State { owner: state.owner, xs: ys }"), a.transitionsAk());
    }

    @Test
    void aMatchBindingAValue_isComputedWhereItIsWritten_notInsideContainsPredicate() {
        // Review r10 on #238 (Codex C30): the pattern's from_wire can fail, so the whole match is bound and forced at its
        // expression position, before list.any, which would never run its predicate on an empty list. JuLC evaluates
        // contains's argument (with the bound field's ValueAdapter.fromWire) before the call.
        var a = JscV2.lowerAiken(JscV2AikenRawDataTest.MATCHBOX, "MatchBox.jsc");
        String ak = a.transitionsAk();
        var bind = java.util.regex.Pattern.compile("let (j__v\\d+) = when state\\.t is \\{").matcher(ak);
        assertTrue(bind.find(), "the match is bound by a let\n" + ak);
        String v = bind.group(1);
        int forced = ak.indexOf("expect j__seq(" + v + ")", bind.end());
        int any = ak.indexOf("list.any(", bind.end());
        assertTrue(forced > 0 && any > forced, "forced before list.any\n" + ak);
        assertTrue(ak.substring(any, ak.indexOf('\n', any + 1) < 0 ? ak.length() : ak.length()).contains(v), "list.any compares the bound match\n" + ak);
        assertFalse(ak.substring(any).contains("from_wire(j__wire"), "no pattern conversion left inside the predicate\n" + ak);
    }

    /**
     * Review r10 on #238 (C30), over every generated transition module: a pattern's conversion ({@code let v =
     * jvalue.from_wire(j__wireN)}) sits in a match that is computed where it is written. Walking out from each conversion,
     * every enclosing {@code when} up to the nearest fn or lambda starts its line or is bound there ({@code let x = when},
     * {@code expect when}); a {@code when} in the middle of a line (an argument, a predicate's comparison) is the shape
     * C30 found. Returns the offending conversions; {@code counted[0]} gets the number checked.
     */
    static List<String> unforcedPatternConversions(String ak, int[] counted) {
        String[] lines = ak.split("\n", -1);
        var out = new java.util.ArrayList<String>();
        var conversion = java.util.regex.Pattern.compile("^\\s*let \\S+ = jvalue\\.from_wire\\(j__wire\\d+\\)$");
        var placed = java.util.regex.Pattern.compile("^(when |expect when |let [^=]+ = when |.* -> when ).*");
        for (int i = 0; i < lines.length; i++) {
            if (!conversion.matcher(lines[i]).matches()) continue;
            counted[0]++;
            int indent = indent(lines[i]);
            for (int j = i - 1; j >= 0 && indent > 0; j--) {
                if (lines[j].isBlank() || indent(lines[j]) >= indent) continue;
                indent = indent(lines[j]);
                String o = lines[j].strip();
                if (o.contains("when ") && !placed.matcher(o).matches()) {
                    out.add("line " + (i + 1) + " in a match placed mid-line at line " + (j + 1) + ": " + o);
                    break;
                }
                if (o.contains("fn(") || o.startsWith("pub fn ") || o.startsWith("fn ")) break;
            }
        }
        return out;
    }

    private static int indent(String line) {
        int n = 0;
        while (n < line.length() && line.charAt(n) == ' ') n++;
        return n;
    }

    @Test
    void everyPatternConversion_isInAMatchComputedWhereItIsWritten() throws Exception {
        // The check finds C30's shape (the r10 emission of MatchBox, as Codex quoted it).
        String r10 = """
                pub fn pick(state: State) -> State {
                  let j__v3 = list.any(state.xs, fn(j__x2) { eq__ticket(j__x2, when state.t is {
                    Pack { v: j__wire1 } -> {
                      let v = jvalue.from_wire(j__wire1)
                      expect j__seq(v)
                      Pack { v: jvalue.to_wire(v) }
                    }
                    Blank -> Blank
                  }) })
                  expect j__seq(j__v3)
                  state
                }
                """;
        assertEquals(1, unforcedPatternConversions(r10, new int[1]).size());
        // Every example the backend builds, MatchBox, and the random M2 programs.
        var modules = new java.util.LinkedHashMap<String, String>();
        for (String name : built()) modules.put(name, aiken(name).transitionsAk());
        modules.put("MatchBox", JscV2.lowerAiken(JscV2AikenRawDataTest.MATCHBOX, "MatchBox.jsc").transitionsAk());
        long seed = 20261220L + 2000;
        for (int i = 0; i < 60; i++) modules.put("H" + i, JscV2.lowerAiken(RandomJsc.programM2(seed + i, i), "H" + i + ".jsc").transitionsAk());
        int[] counted = new int[1];
        var problems = new java.util.ArrayList<String>();
        modules.forEach((n, ak) -> unforcedPatternConversions(ak, counted).forEach(x -> problems.add(n + ": " + x)));
        assertEquals(List.of(), problems);
        assertTrue(counted[0] >= 1, "MatchBox's conversion was checked");
    }

    @Test
    void theSupportLibraryHasEveryFunctionTheEmitterCalls() {
        // Without the compiler too: every support function AikenStd names is a pub fn of the shipped library (ADR-0026 D4).
        var lib = AikenResources.supportLibrary();
        for (String f : AikenStd.supportFunctions()) {
            String module = f.substring(0, f.indexOf('.')), fn = f.substring(f.indexOf('.') + 1);
            String file = "lib/joust/" + AikenStd.supportModule(module) + ".ak";
            assertNotNull(lib.get(file), file);
            assertTrue(new String(lib.get(file), StandardCharsets.UTF_8).contains("pub fn " + fn + "("), f + " in " + file);
        }
    }

    /**
     * #230 r5 D19 (C35): the mark is written fully qualified with no import, so a contract may be named OnchainBinding: its
     * Aiken lowering's Java compiles (javac alone here; the processor's Aiken build of it is julc-state-processor's
     * OnchainBindingTest).
     */
    @Test
    void aContractNamedOnchainBinding_compiles() throws Exception {
        String jsc = source("Counter2").replace("Counter2", "OnchainBinding");
        var a = JscV2.lowerAiken(jsc, "OnchainBinding.jsc");
        String java = a.lowered().java();
        assertTrue(java.contains("public class OnchainBinding") && java.contains("\n@org.julclang.state.api.OnchainBinding(backend = \"aiken\""), java);
        assertFalse(java.contains("import org.julclang.state.api.OnchainBinding"), java);
        Path dir = Files.createTempDirectory("jsc-onchainbinding-");
        Path src = dir.resolve(a.lowered().javaPath());
        Files.createDirectories(src.getParent());
        Files.writeString(src, java);
        var diags = new javax.tools.DiagnosticCollector<javax.tools.JavaFileObject>();
        var javac = javax.tools.ToolProvider.getSystemJavaCompiler();
        try (var fm = javac.getStandardFileManager(diags, null, null)) {
            boolean ok = javac.getTask(null, fm, diags, List.of("-proc:none", "-d", dir.resolve("classes").toString(),
                    "-classpath", System.getProperty("java.class.path")), null, fm.getJavaFileObjects(src)).call();
            assertTrue(ok, diags.getDiagnostics().toString());
        }
    }

    /** Counter2's source in package {@code pkg}, renamed {@code name}. */
    static String counter2As(String pkg, String name) throws Exception {
        return source("Counter2").replace("package org.julclang.state.examples.dsl", "package " + pkg).replace("Counter2", name);
    }

    /**
     * #230 r6 D28: a contract whose qualified name would shadow the fully qualified mark's first segments is refused by the
     * Aiken gate, located at its declaration: named {@code org}, or a prefix of {@code org.julclang.state.api.OnchainBinding}.
     * Its JuLC lowering stays legal (it carries no mark), and so does every other name.
     */
    @Test
    void aContractThatWouldShadowTheMarksPackage_isRefusedAtItsDeclaration() throws Exception {
        String[][] refused = {{"org.julclang.state.examples.dsl", "org"}, {"x", "org"}, {"org", "julclang"},
                {"org.julclang", "state"}, {"org.julclang.state", "api"}, {"org.julclang.state.api", "OnchainBinding"}};
        for (String[] c : refused) {
            String src = counter2As(c[0], c[1]);
            var e = assertThrows(org.julclang.state.dsl.JscException.class, () -> JscV2.lowerAiken(src, c[1] + ".jsc"), c[0] + "." + c[1]);
            String f = e.format(c[1] + ".jsc");
            assertTrue(f.startsWith(c[1] + ".jsc:5:1: error[JSC1400]: a contract named " + c[0] + "." + c[1]
                    + " cannot be built by the Aiken backend: its generated Java would shadow the package"), f);
            // A class named like one of the API's packages clashes with it under JuLC too: then only renaming is offered.
            boolean apiPackage = List.of("org.julclang", "org.julclang.state", "org.julclang.state.api").contains(c[0] + "." + c[1]);
            assertEquals(apiPackage, f.contains("rename it (its class would also clash with the package"), f);
            assertEquals(!apiPackage, f.contains("rename it, or build with onchain = julc"), f);
            assertDoesNotThrow(() -> JscV2.lower(src, c[1] + ".jsc"), "the JuLC lowering of " + c[0] + "." + c[1]);
        }
        // #230 r7 D37: located by the parser, not by a search of the text: a comment may sit between `contract` and the name.
        String commented = counter2As("x", "org").replaceFirst("contract org", "contract // a comment\n  org");
        assertTrue(commented.contains("contract // a comment\n  org"), commented);
        var located = assertThrows(org.julclang.state.dsl.JscException.class, () -> JscV2.lowerAiken(commented, "org.jsc"));
        assertTrue(located.format("org.jsc").startsWith("org.jsc:5:1: error[JSC1400]: a contract named x.org cannot be built"),
                located.format("org.jsc"));
        assertDoesNotThrow(() -> JscV2.lowerAiken(commented.replace("  org", "  orgs"), "orgs.jsc"));
        // Names that only resemble them build (their marked Java compiling is julc-state-processor's OnchainBindingTest).
        for (String[] c : new String[][]{{"ex", "orgs"}, {"org.foo", "Counter2"}, {"org.julclang", "Api"}, {"x.org", "state"}}) {
            assertDoesNotThrow(() -> JscV2.lowerAiken(counter2As(c[0], c[1]), c[1] + ".jsc"), c[0] + "." + c[1]);
        }
    }
}
