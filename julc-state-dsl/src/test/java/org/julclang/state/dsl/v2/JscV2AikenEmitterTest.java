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
     * {@link #M4}).
     */
    static final List<String> M2 = List.of("Crowdfund", "StdBytes", "Coins", "Wards", "Dex", "Pot", "Council", "Ratio", "Stash",
            "StashReader", "Tips", "Tipper", "Stall", "Kiosk");

    /**
     * Examples ADR-0026 §8 lists under M3 whose every feature is M2's, so the gate (feature-based) builds them now: Inbox
     * (a memo of every shape a decoder decides) and Treasury (quorum, authorized, events, an invariant). TwinReader stays
     * M3: the contract it imports (Twin, owned objects) is refused, so it is too (#236 r1).
     */
    static final List<String> M2_EARLY = List.of("Inbox", "Treasury");

    /**
     * The M3 contracts (ADR-0026 §8, less Inbox and Treasury, built at M2): owned objects (Bank, Market, Twin, Ferry,
     * Vouch, Keys, Members, Desk, Mix, Registry), migration (CounterV1/V2, TallyV1/V2, RelayV1/V2, StakedCounterV1/V2),
     * the purposes (Guardrail, Steward, the Staked ones, Mixed, OwnedIntents), batched actions (Jar, Pool, OwnedIntents),
     * keyed objects (Keys, Registry, Mixed) and TwinReader (it imports Twin). Guild and Studio are not in §8's list but
     * use only M3's features (owned objects: shared, into, admits; payable owned methods), so the gate builds them too.
     */
    static final List<String> M3 = List.of("Bank", "Market", "Twin", "Jar", "Pool", "Registry", "Ferry", "Vouch", "Keys", "Members",
            "CounterV1", "Guardrail", "OwnedIntents", "TallyV1", "TallyV2", "CounterV2", "Mix", "Mixed", "RelayV1", "RelayV2", "TwinReader",
            "Desk", "StakedCounterV1", "StakedCounterV2", "StakedDesk", "StakedQueue", "StakedVault", "Steward", "Guild", "Studio", "StakedMint");

    /**
     * The M4 contracts (ADR-0026 §8): BigMap state (Points, Token, Ledger, Shelf, Bounds; in owned objects: Locker, Safes,
     * Armory; with params and a read: MapInbox, MapVotes), and Shop, which imports the .jsc library fees.jsc.
     */
    static final List<String> M4 = List.of("Points", "Token", "Ledger", "Shelf", "Bounds", "Locker", "Safes", "Armory", "MapInbox",
            "MapVotes", "Shop");

    static List<String> m1() {
        return M1;
    }

    /** Every contract the backend builds so far: M1's, M2's, M3's and M4's. */
    static List<String> built() {
        var out = new java.util.ArrayList<>(M1);
        out.addAll(M2);
        out.addAll(M2_EARLY);
        out.addAll(M3);
        out.addAll(M4);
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
        // params, #read: of a read state, M3's #old: of a migrate's prior state): a malformed deployment input's trace
        // class, an I8 exception for those inputs. No #state: (review R2 on #243): an own state is read by the validator's
        // typed expect, not decoded again here.
        var extra = new TreeSet<>(a.messages());
        extra.removeAll(java);
        assertTrue(new TreeSet<>(a.messages()).containsAll(java), name + ": " + java + " vs " + a.messages());
        assertTrue(extra.stream().allMatch(k -> k.startsWith("#params:") || k.startsWith("#read:") || k.startsWith("#old:")),
                name + ": " + extra);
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

    /** A binding's JSON. */
    @SuppressWarnings("unchecked")
    static Map<String, Object> binding(String name) throws Exception {
        return (Map<String, Object>) AbiCheck.Json.parseStrict(aiken(name).bindingJson());
    }

    @SuppressWarnings("unchecked")
    static Map<String, Object> method(Map<String, Object> b, String name) {
        return ((List<Map<String, Object>>) b.get("methods")).stream().filter(m -> m.get("method").equals(name)).findFirst().orElseThrow();
    }

    @SuppressWarnings("unchecked")
    static List<String> roles(Map<String, Object> m) {
        return ((List<Map<String, Object>>) m.get("params")).stream().map(x -> (String) x.get("role")).toList();
    }

    @Test
    void anM1OrM2ContractKeepsBindingSchema2() throws Exception {
        // /3 only where an M3 feature is: the M1 and M2 goldens stay byte for byte (the processor reads both).
        for (String n : List.of("Pledges", "Tipper", "Inbox", "Treasury", "Council")) {
            var b = binding(n);
            assertEquals(AikenBinding.SCHEMA, b.get("schema"), n);
            assertFalse(b.containsKey("owned"), n);
        }
    }

    @Test
    void theM3BindingNamesOwnedRecordsKindsAndRoles() throws Exception {
        // Binding /3 (the M3 interface note): owned records in declaration order, the owned kinds, shared/into/arriving in
        // the Java method's order, an owned invariant's type.
        var b = binding("Ferry");
        assertEquals(AikenBinding.SCHEMA3, b.get("schema"));
        assertEquals(List.of(Map.of("java", "Ferry.Pass", "type", "Pass")), b.get("owned"));
        assertEquals("ownedInit", method(b, "issue").get("kind"));
        assertEquals(List.of("shared", "ctx"), roles(method(b, "issue")));
        assertEquals(Map.of("kind", "state", "javaType", "Ferry.Pass", "type", "Pass"), method(b, "issue").get("returns"));
        assertEquals("ownedAction", method(b, "lift").get("kind"));
        assertEquals(List.of("state", "into", "ctx"), roles(method(b, "lift")));
        assertEquals(List.of("state", "arg", "arriving", "ctx"), roles(method(b, "board")));
        assertEquals("ownedDestroy", method(b, "scrap").get("kind"));
        @SuppressWarnings("unchecked")
        var inv = ((List<Map<String, Object>>) b.get("invariants")).get(0);
        assertEquals("Pass", inv.get("owned"));
        assertTrue(aiken("Ferry").transitionsAk().contains("pub fn lift(state: Pass, to: State, _ctx: Ctx) -> Pass {"));
        assertTrue(aiken("Ferry").transitionsAk().contains("pub fn invariant__cap(state: Pass) -> Bool {"));
        // Several owned types: each in declaration order (the Holding tags).
        assertEquals(List.of(Map.of("java", "Keys.Badge", "type", "Badge"), Map.of("java", "Keys.Seat", "type", "Seat"),
                Map.of("java", "Keys.Pass", "type", "Pass")), binding("Keys").get("owned"));
        // An M3 contract without owned types writes an empty list.
        assertEquals(List.of(), binding("Jar").get("owned"));
    }

    /**
     * Review C5 on #243: M3 adds no reservation an M1 or M2 contract can meet. Its module aliases have {@code __} in them
     * ({@code j__ledger}, {@code j__certs}), which no .jsc name becomes, so a state field named {@code jledger} or
     * {@code jcerts} keeps its plain name, as on m2a; every M1/M2 golden is byte-identical to m2a's (checked at r1: 72 of 72).
     */
    @Test
    void anM1NameLikeAnM3ModuleKeepsItsPlainName() {
        assertEquals("jledger", AikenNames.value("jledger"));
        assertEquals("jcerts", AikenNames.value("jcerts"));
        var a = JscV2.lowerAiken("""
                jsc 1
                package t
                contract N {
                  state { owner: Key, jledger: Int, jcerts: Int }
                  init() { return { owner: caller, jledger: 0, jcerts: 0 } }
                  action bump() only owner { return { ...state, jledger: jledger + 1, jcerts: jcerts + 2 } }
                }
                """, "N.jsc");
        assertTrue(a.typesAk().contains("  jledger: Int,\n") && a.typesAk().contains("  jcerts: Int,\n"), a.typesAk());
        assertFalse(a.transitionsAk().contains("j__"), a.transitionsAk());
    }

    /**
     * Review C5 on #243: the imported contracts are emitted in name order. The checker holds them in {@code Map.copyOf},
     * whose iteration order changes from one JVM to the next, so with two or more imports m2a's output was not the same
     * bytes on every build; with one (every M1/M2 golden) the order is moot, and the output is m2a's.
     */
    @Test
    void importedContractsAreEmittedInNameOrderWhateverTheMapsOrder() throws Exception {
        String id = Examples.DIR + "Kiosk.jsc";
        Ir.Program p = JscV2.check(source("Kiosk"), "Kiosk.jsc", id, Examples.modules(), JavaLibraries.NONE, null);
        Ir.Foreign oracle = p.contracts().values().iterator().next();
        var twin = new Ir.Foreign("Aardvark", oracle.pkg(), oracle.state(), oracle.records(), oracle.enums(), oracle.timeFields(),
                oracle.receives(), oracle.bigMaps());
        var ab = new java.util.LinkedHashMap<String, Ir.Foreign>();
        ab.put(twin.name(), twin);
        ab.put(oracle.name(), oracle);
        var ba = new java.util.LinkedHashMap<String, Ir.Foreign>();
        ba.put(oracle.name(), oracle);
        ba.put(twin.name(), twin);
        var outs = new java.util.ArrayList<String>();
        for (var contracts : List.of(ab, ba)) {
            var q = new Ir.Program(p.pkg(), p.fileName(), p.name(), p.options(), p.records(), p.enums(), p.state(), p.methods(), p.fns(),
                    p.timeFields(), p.recursiveFns(), p.warnings(), p.params(), p.invariants(), contracts, p.library(), p.libraries(),
                    p.javaLibraries(), p.owned(), p.keyed());
            AikenEmitter.Emitted e = AikenEmitter.emit(q);
            outs.add(e.typesAk() + e.transitionsAk() + AikenBinding.json(q, e));
            assertEquals(List.of("Aardvark", oracle.name()), AikenEmitter.foreign(q).stream().map(Ir.Foreign::name).toList());
        }
        assertEquals(outs.get(0), outs.get(1));
    }

    /**
     * Review C12 on #243: the binding lists a ledger-bearing container that only a body builds, never a signature
     * ({@code const xs: List<Vote> = [choice]}), from the IR's typed locals and expressions.
     */
    @Test
    @SuppressWarnings("unchecked")
    void aLedgerContainerOnlyABodyBuildsIsInTheBinding() {
        var a = JscV2.lowerAiken("""
                jsc 1
                package t
                contract B {
                  params { gov: Credential }
                  state { owner: Key }
                  init() { return { owner: caller } }
                  vote vo(voter: Voter, action: GovernanceActionId, choice: Vote) authorized params.gov {
                    const xs: List<Vote> = [choice]
                    return xs.length == 1
                  }
                }
                """, "B.jsc");
        var b = org.julclang.state.aiken.Json.object(a.bindingJson());
        var types = (Map<String, Object>) b.get("types");
        assertEquals("List<Vote>", types.get("JulcList<Vote>"), types.toString());
        assertEquals("cardano/governance", ((Map<String, Object>) b.get("typeModules")).get("Vote"));
    }

    @Test
    void theM3BindingNamesThePurposesAndThePriorState() throws Exception {
        var b = binding("Steward");
        var take = method(b, "take");
        assertEquals("withdraw", take.get("kind"));
        assertEquals(List.of("params", "amount", "arg", "arg", "ctx"), roles(take));
        assertEquals(Map.of("kind", "sends", "javaType", "JulcList<Send>", "type", "List<Send>"), take.get("returns"));
        var cert = method(b, "anything");
        assertEquals("certify", cert.get("kind"));
        assertEquals(List.of("params", "cert"), roles(cert));
        @SuppressWarnings("unchecked")
        var certParam = ((List<Map<String, Object>>) cert.get("params")).get(1);
        assertEquals("TxCert", certParam.get("javaType"));
        assertEquals("TxCert", certParam.get("type"));
        assertEquals(Map.of("kind", "bool", "javaType", "boolean", "type", "Bool"), cert.get("returns"));
        assertEquals(List.of("params", "voter", "action", "vote"), roles(method(b, "judge")));
        @SuppressWarnings("unchecked")
        var modules = (Map<String, Object>) b.get("typeModules");
        // Review F19 on #226: a certificate is JOUST's own TxCert (joust/ledger: deposit and refund Option<Int>, as JuLC's).
        assertEquals("joust/ledger", modules.get("TxCert"));
        assertFalse(modules.containsKey("Certificate"));
        assertEquals("cardano/governance", modules.get("Voter"));
        assertEquals("cardano/governance", modules.get("GovernanceActionId"));
        assertEquals(List.of("params", "proposal"), roles(method(binding("Guardrail"), "rail")));
        // Review C4 on #243: the ledger types the bodies and helpers name too, not only the signatures'. Steward's
        // certificate arms read a delegation's Delegatee and its DRep; Guardrail's body matches the GovernanceAction,
        // reads a Rational and a ProtocolVersion, and its helper takes a LedgerMap<Credential, Int>.
        @SuppressWarnings("unchecked")
        var stewardTypes = (Map<String, Object>) b.get("types");
        for (String ty : List.of("TxCert", "Delegatee", "DRep")) {
            assertEquals(ty, stewardTypes.get(ty), ty);
            assertEquals("joust/ledger", modules.get(ty), ty);
        }
        var g = binding("Guardrail");
        @SuppressWarnings("unchecked")
        var gTypes = (Map<String, Object>) g.get("types");
        @SuppressWarnings("unchecked")
        var gModules = (Map<String, Object>) g.get("typeModules");
        for (String ty : List.of("ProposalProcedure", "GovernanceAction", "Rational", "ProtocolVersion", "Constitution", "GovernanceActionId")) {
            assertEquals(ty, gTypes.get(ty), ty);
        }
        assertEquals("Pairs<Credential, Int>", gTypes.get("JulcMap<Credential, BigInteger>"));
        assertEquals("joust/ledger", gModules.get("ProposalProcedure"));
        assertEquals("joust/ledger", gModules.get("GovernanceAction"));
        assertEquals("aiken/math/rational", gModules.get("Rational"));
        assertEquals("cardano/governance", gModules.get("ProtocolVersion"));
        assertEquals("cardano/address", gModules.get("Credential"));
        // The transitions name the stdlib's types by module; the certificate twins are the support library's joust/certs.
        String t = aiken("Steward").transitionsAk();
        assertTrue(t.contains("pub fn anything(params: Config, cert: j__ledger.TxCert) -> Bool {"), t);
        assertTrue(t.contains("use joust/ledger as j__ledger\n") && !t.contains("cardano/certificate"), t);
        assertTrue(t.contains("j__ledger.RegStaking { deposit, .. } ->"), t);
        assertTrue(t.contains("use joust/certs as j__certs\n") && t.contains("j__certs.delegates_only_to(cert, params.pool)"), t);

        // init migrate: params, then the prior state (role prior, with the params field and contract), as a read state.
        var c = binding("CounterV2");
        var migrate = method(c, "migrate");
        assertEquals("migrate", migrate.get("kind"));
        @SuppressWarnings("unchecked")
        var ps = (List<Map<String, Object>>) migrate.get("params");
        assertEquals(List.of("params", "prior"), ps.stream().map(x -> x.get("role")).toList());
        assertEquals("CounterV1", ps.get(1).get("contract"));
        assertEquals("CounterV1.State", ps.get(1).get("javaType"));
        assertEquals("CounterV1_State", ps.get(1).get("type"));
        assertEquals(List.of(Map.of("contract", "CounterV1", "fqcn", "org.julclang.state.examples.dsl.CounterV1", "state", "CounterV1_State")),
                c.get("foreign"));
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
