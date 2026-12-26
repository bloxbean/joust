package org.julclang.state.processor;

import org.julclang.core.PlutusData;
import org.julclang.core.Program;
import org.julclang.core.flat.UplcFlatDecoder;
import org.julclang.ledger.Address;
import org.julclang.ledger.Credential;
import org.julclang.ledger.Interval;
import org.julclang.ledger.IntervalBound;
import org.julclang.ledger.IntervalBoundType;
import org.julclang.ledger.OutputDatum;
import org.julclang.ledger.PolicyId;
import org.julclang.ledger.PubKeyHash;
import org.julclang.ledger.ScriptHash;
import org.julclang.ledger.TokenName;
import org.julclang.ledger.TxId;
import org.julclang.ledger.TxInInfo;
import org.julclang.ledger.TxOut;
import org.julclang.ledger.TxOutRef;
import org.julclang.ledger.Value;
import org.julclang.processor.JulcAnnotationProcessor;
import org.julclang.state.aiken.Json;
import org.julclang.state.runtime.ValidatorScripts;
import org.julclang.testkit.ScriptContextTestBuilder;
import org.julclang.testkit.ValidatorTest;
import org.julclang.vm.EvalResult;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.math.BigInteger;
import java.net.URLClassLoader;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.TimeUnit;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * I8 order (review of #230): the JuLC validator computes an arm's locals strictly, in order (the transition's result
 * before the conjunction of its checks), so when a transition's {@code require} and an earlier check both fail, it traces
 * the require. The Aiken validator forces each binding where it is written and must trace the same. The Feed fixture is
 * built by both backends with traces and evaluated on the same script contexts: Oracle's case (a price of 0, signed by a
 * stranger), the create arm (seed not spent) and a destroy (amount 0, signed by a stranger). A mutant without the forces
 * (Aiken then inlines the single-use transition into the last conjunct) traces the earlier check instead.
 */
class AikenEvaluationOrderTest {

    static final byte[] PUBLISHER = fill(28, 0x0A);
    static final byte[] STRANGER = fill(28, 0x5A);
    static final byte[] POLICY = fill(28, 0x77);
    static final byte[] ID = fill(32, 0x1D);
    static final TxOutRef OWN = new TxOutRef(new TxId(fill(32, 0x3C)), BigInteger.ZERO);
    static final long LOVELACE = 5_000_000;
    static final BigInteger T0 = BigInteger.valueOf(1_800_000_000_000L);
    static final BigInteger WINDOW = BigInteger.valueOf(120_000L);
    static final TxOutRef SEED = new TxOutRef(new TxId(fill(32, 0x5E)), BigInteger.ZERO);

    static Program julc;
    static Program aiken;
    static AikenBackendEndToEndTest.Built built;
    static Path julcOut;

    @BeforeAll
    static void build() throws Exception {
        built = AikenBackendEndToEndTest.build("feed", true);
        assertTrue(built.result().success(), built.result().errors().toString());
        aiken = loadAiken(built.result().out());

        String java = AikenTestSupport.marked(AikenTestSupport.resource("aiken/feed/Feed.java.txt"), null);
        var r = AikenTestSupport.compile(List.of(AikenTestSupport.source("t/aiken/Feed.java", java)), List.of("-Ajoust.traces=true"),
                List.of(new JoustProcessor(), new JulcAnnotationProcessor()));
        assertTrue(r.success(), r.errors().toString());
        julc = load(r.out());
        julcOut = r.out();
    }

    static Program load(Path out) throws Exception {
        return load(out, "t.aiken.FeedValidator");
    }

    /** JuLC's validator {@code validator} in {@code out}; its client's spec (when generated) is a JuLC one. */
    static Program load(Path out, String validator) throws Exception {
        try (var loader = new URLClassLoader(new java.net.URL[]{out.toUri().toURL()}, AikenEvaluationOrderTest.class.getClassLoader())) {
            Class<?> cls = loader.loadClass(validator);
            var spec = spec(loader, validator);
            assertTrue(spec == null || !spec.isAiken(), validator + " is an Aiken build: load it with loadAiken");
            // Unapplied: a parameterized validator's params are applied at evaluation (ValidatorTest.evaluate(p, params, ctx)).
            String hex = ValidatorScripts.output(cls).cborHex();
            Program p = UplcFlatDecoder.decodeProgram(unwrapCbor(HexFormat.of().parseHex(hex)));
            AikenRawContextGate.loaded(p, out, validator);   // ADR-0026 D10 rule 8 over the M3 suites: which backend built it
            return p;
        }
    }

    static Program loadAiken(Path out) throws Exception {
        return loadAiken(out, "t.aiken.FeedValidator");
    }

    /**
     * The Aiken build's validator {@code validator} in {@code out}, loaded as a client loads it (#230 r6, the pin at load):
     * through its generated client's spec, which says {@code onchain = "aiken"}: the program is
     * {@code StateContractHandle.unappliedScript(spec)}, and the spec goes through {@code scriptFor} too; both refuse the
     * script unless {@code <Holder>Aiken.SCRIPT_HASH}, beside the holder, names its hash. A parameterized
     * validator goes through scriptFor with a stand-in parameter (the pin is checked before applying); the program
     * returned is the unapplied script, whose params are applied at evaluation. Only scriptFor's size bound (a reference
     * script must fit 15,000 bytes) is not held against a traced build, whose pin unappliedScript has checked.
     */
    static Program loadAiken(Path out, String validator) throws Exception {
        try (var loader = new URLClassLoader(new java.net.URL[]{out.toUri().toURL()}, AikenEvaluationOrderTest.class.getClassLoader())) {
            Class<?> cls = loader.loadClass(validator);
            var spec = spec(loader, validator);
            assertTrue(spec != null, validator + ": no generated client");
            assertTrue(spec.isAiken() && spec.scriptCborHex() == null && spec.validatorClass() == cls, validator + ": not an Aiken spec: " + spec);
            var output = ValidatorScripts.output(cls);
            // The checked unapplied script (#230 r7 D31: the one read scriptFor and the dev host share) is what is evaluated.
            String hex = org.julclang.state.runtime.StateContractHandle.unappliedScript(spec).getCborHex();
            assertEquals(output.cborHex(), hex, validator + ": unappliedScript served another script");
            describedAsPinned(out, loader, cls, spec, hex);
            try {
                var script = org.julclang.state.runtime.StateContractHandle.scriptFor(spec,
                        output.isParameterized() ? BigInteger.ZERO : null);
                if (!output.isParameterized()) assertEquals(hex, script.getCborHex(), validator + ": scriptFor served another script");
            } catch (org.julclang.state.runtime.JoustException e) {
                if (!e.getMessage().contains("a reference script must fit")) throw e;   // pin already checked by unappliedScript
            }
            Program p = UplcFlatDecoder.decodeProgram(unwrapCbor(HexFormat.of().parseHex(hex)));
            AikenRawContextGate.loaded(p, out, validator);   // ADR-0026 D10 rule 8 over the M3 suites: which backend built it
            AikenMutants.named(p, validator);      // review r5 C48: every build of a validator shares its vectors
            return p;
        }
    }

    /**
     * The description the Aiken build wrote with the script (ADR-0026 r13 D6, M1 final pass): its
     * {@code x-joust.onchain.scriptHash} is the pin's {@code SCRIPT_HASH} and the hash of the unapplied script
     * {@code hex}, and the runtime's pairing check ({@code ScriptPairing}) accepts it with the client's spec.
     */
    static void describedAsPinned(Path out, ClassLoader loader, Class<?> holder, org.julclang.state.runtime.ContractSpec<?> spec,
                                  String hex) throws Exception {
        String fqcn = holder.getName().substring(0, holder.getName().length() - "Validator".length());
        Path file = out.resolve("META-INF/joust/" + fqcn + ".json");
        assertTrue(Files.exists(file), fqcn + ": no description");
        var x = new com.fasterxml.jackson.databind.ObjectMapper().readTree(Files.readString(file)).path("x-joust");
        var onchain = org.julclang.state.runtime.ScriptPairing.onchain(fqcn, x);
        assertEquals("aiken", onchain.backend(), fqcn);
        var f = Class.forName(holder.getName() + "Aiken", true, loader).getDeclaredField("SCRIPT_HASH");
        f.setAccessible(true);
        String pin = (String) f.get(null);
        assertEquals(pin, onchain.scriptHash(), fqcn + ": the description's script hash is not the pin's");
        String actual = HexFormat.of().formatHex(com.bloxbean.cardano.client.plutus.spec.PlutusV3Script.builder().cborHex(hex).build().getScriptHash());
        assertEquals(actual, onchain.scriptHash(), fqcn + ": the description's script hash is not the script's");
        org.julclang.state.runtime.ScriptPairing.check(fqcn, x, spec);
    }

    /** The spec of {@code validator}'s generated client (null: none generated). */
    static org.julclang.state.runtime.ContractSpec<?> spec(ClassLoader loader, String validator) throws Exception {
        String client = validator.substring(0, validator.length() - "Validator".length()) + "Client";
        try {
            return (org.julclang.state.runtime.ContractSpec<?>) Class.forName(client, true, loader).getField("SPEC").get(null);
        } catch (ClassNotFoundException e) {
            return null;
        }
    }

    // ------------------------------------------------------------------ script contexts

    static PlutusData state(BigInteger price) {
        return PlutusData.constr(0, PlutusData.bytes(PUBLISHER), PlutusData.integer(price));
    }

    static Address stateAddress() {
        return new Address(new Credential.ScriptCredential(new ScriptHash(POLICY)), Optional.empty());
    }

    static TxOut stateOut(PlutusData datum, long lovelace) {
        return new TxOut(stateAddress(), Value.lovelace(BigInteger.valueOf(lovelace))
                .merge(Value.singleton(new PolicyId(POLICY), new TokenName(ID), BigInteger.ONE)),
                new OutputDatum.OutputDatumInline(datum), Optional.empty());
    }

    /** Spends the Feed instance with {@code call} (a Calls constructor), signed by {@code signer}. */
    static PlutusData spend(PlutusData call, byte[] signer) {
        return spend(call, signer, stateOut(state(BigInteger.TEN), LOVELACE));
    }

    static PlutusData spend(PlutusData call, byte[] signer, TxOut continuing) {
        PlutusData datum = state(BigInteger.TEN);
        return ScriptContextTestBuilder.spending(OWN, datum).redeemer(call)
                .input(new TxInInfo(OWN, stateOut(datum, LOVELACE)))
                .output(continuing)
                .signer(new PubKeyHash(signer))
                .buildPlutusData();
    }

    /** The continuing output without a datum: the continues check fails (no inline datum) rather than answering False. */
    static TxOut noDatum(PlutusData unused) {
        return new TxOut(stateAddress(), Value.lovelace(BigInteger.valueOf(LOVELACE))
                .merge(Value.singleton(new PolicyId(POLICY), new TokenName(ID), BigInteger.ONE)),
                new OutputDatum.NoOutputDatum(), Optional.empty());
    }

    /** The create arm's min-ADA, from the generated validator. */
    static long minAda() throws IOException {
        var m = java.util.regex.Pattern.compile("const min_ada = (\\d+)").matcher(Files.readString(AikenTestSupport.validatorFile(built.project(), "feed")));
        assertTrue(m.find());
        return Long.parseLong(m.group(1));
    }

    /** A create with a price of {@code price}: seeded and minted when {@code seeded}; {@code datum} on the state output. */
    static PlutusData create(long price, boolean seeded, OutputDatum datum) throws IOException {
        PlutusData seed = PlutusData.constr(0, PlutusData.bytes(SEED.txId().hash()), PlutusData.integer(SEED.index()));
        Value token = Value.singleton(new PolicyId(POLICY), new TokenName(seededId()), BigInteger.ONE);
        var b = ScriptContextTestBuilder.minting(new PolicyId(POLICY))
                .redeemer(PlutusData.constr(0, seed, PlutusData.bytes(PUBLISHER), PlutusData.integer(price)))
                .output(new TxOut(stateAddress(), Value.lovelace(BigInteger.valueOf(minAda())).merge(token), datum, Optional.empty()));
        if (seeded) {
            b.input(new TxInInfo(SEED, new TxOut(new Address(new Credential.PubKeyCredential(new PubKeyHash(PUBLISHER)), Optional.empty()),
                    Value.lovelace(BigInteger.valueOf(10_000_000)), new OutputDatum.NoOutputDatum(), Optional.empty())));
            b.mint(token);
        }
        return b.buildPlutusData();
    }

    /** Creates an instance with a price of 0, its seed not spent (seedSpent fails before the init's require). */
    static PlutusData createUnseeded() {
        PlutusData seed = PlutusData.constr(0, PlutusData.bytes(SEED.txId().hash()), PlutusData.integer(SEED.index()));
        return ScriptContextTestBuilder.minting(new PolicyId(POLICY))
                .redeemer(PlutusData.constr(0, seed, PlutusData.bytes(PUBLISHER), PlutusData.integer(0)))
                .output(new TxOut(stateAddress(), Value.lovelace(BigInteger.valueOf(LOVELACE)).merge(Value.singleton(
                        new PolicyId(POLICY), new TokenName(seededId()), BigInteger.ONE)),
                        new OutputDatum.OutputDatumInline(state(BigInteger.ZERO)), Optional.empty()))
                .buildPlutusData();
    }

    /** The instance id the seed gives (the output the create arm finds, so its transition runs). */
    static byte[] seededId() {
        return HexFormat.of().parseHex(org.julclang.state.runtime.StateContractHandle.instanceIdOf(
                HexFormat.of().formatHex(SEED.txId().hash()), SEED.index().intValueExact()));
    }

    static EvalResult eval(Program p, PlutusData ctx) {
        return ValidatorTest.evaluate(p, ctx);
    }

    static void assertSameFailure(PlutusData ctx, String trace) {
        EvalResult j = eval(julc, ctx), a = eval(aiken, ctx);
        assertFalse(j.isSuccess(), j.toString());
        assertFalse(a.isSuccess(), a.toString());
        assertTrue(j.traces().contains(trace), "JuLC traces " + j.traces());
        assertEquals(j.traces(), a.traces(), "the Aiken validator traces as the JuLC one does");
    }

    // ------------------------------------------------------------------ the load path (#230 r6, the pin)

    /**
     * Every Aiken validator of these tests is loaded as a client loads it (loadAiken): without the pin beside the holder,
     * with another script beside it, or with a description naming another hash, it is refused; and the JuLC loader
     * refuses an Aiken build.
     */
    @Test
    void theAikenBuild_loadsOnlyThroughItsSpecAndPin() throws Exception {
        Path out = built.result().out();
        Path unpinned = AikenTestSupport.tempDir("joust-unpinned-");
        AikenScriptPinTest.copyTree(out, unpinned);
        Files.delete(unpinned.resolve("t/aiken/FeedValidatorAiken.class"));
        var e = org.junit.jupiter.api.Assertions.assertThrows(org.julclang.state.runtime.JoustException.class, () -> loadAiken(unpinned));
        assertTrue(e.getMessage().contains("no t.aiken.FeedValidatorAiken beside it"), e.getMessage());

        Path swapped = AikenTestSupport.tempDir("joust-swapped-");
        AikenScriptPinTest.copyTree(out, swapped);
        String julcScript = Files.readString(julcOut.resolve("META-INF/plutus/FeedValidator.plutus.json"));
        try (var s = Files.walk(swapped.resolve("META-INF/plutus"))) {
            for (Path p : s.filter(p -> p.getFileName().toString().equals("FeedValidator.plutus.json")).toList()) Files.writeString(p, julcScript);
        }
        e = org.junit.jupiter.api.Assertions.assertThrows(org.julclang.state.runtime.JoustException.class, () -> loadAiken(swapped));
        assertTrue(e.getMessage().contains("the script beside it has the hash"), e.getMessage());

        // A description whose script hash is not the build's (M1 final pass: the description carries the pin's hash).
        Path redescribed = AikenTestSupport.tempDir("joust-redescribed-");
        AikenScriptPinTest.copyTree(out, redescribed);
        Path desc = redescribed.resolve("META-INF/joust/t.aiken.Feed.json");
        String text = Files.readString(desc);
        var hm = java.util.regex.Pattern.compile("\"scriptHash\"\\s*:\\s*\"([0-9a-f]{56})\"").matcher(text);
        assertTrue(hm.find(), text);
        Files.writeString(desc, text.replace(hm.group(1), "0".repeat(56)));
        var stale = org.junit.jupiter.api.Assertions.assertThrows(AssertionError.class, () -> loadAiken(redescribed));
        assertTrue(stale.getMessage().contains("the description's script hash is not the pin's"), stale.getMessage());

        var wrong = org.junit.jupiter.api.Assertions.assertThrows(AssertionError.class, () -> load(out));
        assertTrue(wrong.getMessage().contains("is an Aiken build"), wrong.getMessage());
    }

    // ------------------------------------------------------------------ the cases

    @Test
    void oraclePost_aPriceOfZeroSignedByAStranger_tracesTheRequireOnBothBackends() {
        assertSameFailure(spend(PlutusData.constr(0, PlutusData.integer(0)), STRANGER), "price must be positive");
    }

    @Test
    void create_unseededWithAPriceOfZero_tracesTheRequireOnBothBackends() {
        assertSameFailure(createUnseeded(), "price must be positive");
    }

    @Test
    void destroy_anAmountOfZeroSignedByAStranger_tracesTheRequireOnBothBackends() {
        // A valid Ctx (the stranger calls, in the transaction's window): only signed_publisher and the require fail.
        PlutusData datum = state(BigInteger.TEN);
        PlutusData ctx = PlutusData.constr(0, PlutusData.bytes(STRANGER), PlutusData.integer(0), PlutusData.integer(LOVELACE),
                PlutusData.integer(T0), PlutusData.integer(T0.add(WINDOW)));
        PlutusData sc = ScriptContextTestBuilder.spending(OWN, datum).redeemer(PlutusData.constr(1, PlutusData.integer(0), ctx))
                .input(new TxInInfo(OWN, stateOut(datum, LOVELACE)))
                .validRange(new Interval(new IntervalBound(new IntervalBoundType.Finite(T0), true),
                        new IntervalBound(new IntervalBoundType.Finite(T0.add(WINDOW)), false)))
                .signer(new PubKeyHash(STRANGER))
                .buildPlutusData();
        assertSameFailure(sc, "amount must be positive");
    }

    @Test
    void post_aGoodPriceSignedByAStranger_tracesTheCheckOnBothBackends() {
        assertSameFailure(spend(PlutusData.constr(0, PlutusData.integer(5)), STRANGER), "Post: signed_publisher");
    }

    @Test
    void post_aGoodPriceSignedByAStranger_withoutAContinuingDatum_failsAlikeOnBothBackends() {
        // signed_publisher answers False, then continues fails (no inline datum): JuLC computes it before its conjunction.
        PlutusData ctx = spend(PlutusData.constr(0, PlutusData.integer(5)), STRANGER, noDatum(null));
        EvalResult j = eval(julc, ctx), a = eval(aiken, ctx);
        assertFalse(j.isSuccess());
        assertFalse(a.isSuccess());
        assertFalse(j.traces().contains("Post: signed_publisher"), "JuLC traces " + j.traces());
        assertEquals(j.traces(), a.traces());
    }

    @Test
    void create_unseededWithoutADatum_failsAlikeOnBothBackends() throws IOException {
        // seedSpent and mintOk answer False, then the datum check fails (no inline datum).
        PlutusData ctx = create(5, false, new OutputDatum.NoOutputDatum());
        EvalResult j = eval(julc, ctx), a = eval(aiken, ctx);
        assertFalse(j.isSuccess());
        assertFalse(a.isSuccess());
        assertFalse(j.traces().contains("create: seedSpent"), "JuLC traces " + j.traces());
        assertEquals(j.traces(), a.traces());
    }

    @Test
    void create_seeded_isAcceptedByBoth() throws IOException {
        PlutusData ctx = create(5, true, new OutputDatum.OutputDatumInline(state(BigInteger.valueOf(5))));
        EvalResult j = eval(julc, ctx), a = eval(aiken, ctx);
        assertTrue(j.isSuccess(), j.toString());
        assertTrue(a.isSuccess(), a.toString());
    }

    @Test
    void post_signedByThePublisher_isAcceptedByBoth() {
        PlutusData datum = state(BigInteger.TEN), next = state(BigInteger.valueOf(5));
        PlutusData ctx = ScriptContextTestBuilder.spending(OWN, datum).redeemer(PlutusData.constr(0, PlutusData.integer(5)))
                .input(new TxInInfo(OWN, stateOut(datum, LOVELACE)))
                .output(stateOut(next, LOVELACE))
                .signer(new PubKeyHash(PUBLISHER))
                .buildPlutusData();
        EvalResult j = eval(julc, ctx), a = eval(aiken, ctx);
        assertTrue(j.isSuccess(), j.toString());
        assertTrue(a.isSuccess(), a.toString());
    }

    /** The mutant: the Aiken validator without its forces traces the earlier check, so the forces are what fix I8. */
    @Test
    void withoutTheForces_theAikenValidatorTracesTheEarlierCheck() throws Exception {
        Path copy = AikenTestSupport.tempDir("joust-aiken-unforced-");
        copyTree(built.project(), copy);
        Path validator = AikenTestSupport.validatorFile(copy, "feed");
        String src = Files.readString(validator);
        String mutant = Arrays.stream(src.split("\n", -1)).filter(l -> !l.strip().startsWith("expect j__seq(")
                        && !l.strip().startsWith("expect j__bool(")).collect(Collectors.joining("\n"));
        assertNotEquals(src, mutant);
        Files.writeString(validator, mutant);
        // Without -D: the helper is now unused (a warning).
        var pb = new ProcessBuilder(AikenTestSupport.aiken().toString(), "build", "-t", "compact").directory(copy.toFile())
                .redirectErrorStream(true);
        Process p = pb.start();
        String log = new String(p.getInputStream().readAllBytes());
        assertTrue(p.waitFor(300, TimeUnit.SECONDS) && p.exitValue() == 0, log);
        Program unforced = spendProgram(copy.resolve("plutus.json"));

        PlutusData ctx = spend(PlutusData.constr(0, PlutusData.integer(0)), STRANGER);
        EvalResult m = eval(unforced, ctx);
        assertFalse(m.isSuccess(), m.toString());
        assertTrue(m.traces().contains("Post: signed_publisher"), "the mutant traces " + m.traces());
        assertNotEquals(eval(julc, ctx).traces(), m.traces());
        // And a check that fails (no continuing datum) after one that answers False.
        PlutusData noDatum = spend(PlutusData.constr(0, PlutusData.integer(5)), STRANGER, noDatum(null));
        EvalResult md = eval(unforced, noDatum);
        assertTrue(md.traces().contains("Post: signed_publisher"), "the mutant traces " + md.traces());
        assertNotEquals(eval(julc, noDatum).traces(), md.traces());
    }

    @SuppressWarnings("unchecked")
    static Program spendProgram(Path blueprint) throws IOException {
        Map<String, Object> bp = Json.object(Files.readString(blueprint));
        for (Object v : (List<Object>) bp.get("validators")) {
            var m = (Map<String, Object>) v;
            if (String.valueOf(m.get("title")).endsWith(".spend")) {
                return UplcFlatDecoder.decodeProgram(unwrapCbor(HexFormat.of().parseHex((String) m.get("compiledCode"))));
            }
        }
        throw new AssertionError("no spend validator in " + blueprint);
    }

    static void copyTree(Path from, Path to) throws IOException {
        try (var s = Files.walk(from)) {
            for (Path p : s.toList()) {
                Path t = to.resolve(from.relativize(p).toString());
                if (Files.isDirectory(p)) Files.createDirectories(t);
                else Files.copy(p, t);
            }
        }
    }

    static byte[] fill(int len, int b) {
        var a = new byte[len];
        Arrays.fill(a, (byte) b);
        return a;
    }

    /** The flat bytes of a CBOR-wrapped script (once or twice). */
    static byte[] unwrapCbor(byte[] b) {
        byte[] cur = b;
        for (int i = 0; i < 3; i++) {
            int major = (cur[0] & 0xFF) >> 5;
            if (major != 2) return cur;
            int info = cur[0] & 0x1F;
            int header;
            long len;
            if (info < 24) { header = 1; len = info; }
            else if (info == 24) { header = 2; len = cur[1] & 0xFF; }
            else if (info == 25) { header = 3; len = ((cur[1] & 0xFF) << 8) | (cur[2] & 0xFF); }
            else if (info == 26) { header = 5; len = ((long) (cur[1] & 0xFF) << 24) | ((cur[2] & 0xFF) << 16) | ((cur[3] & 0xFF) << 8) | (cur[4] & 0xFF); }
            else return cur;
            if (header + len != cur.length) return cur;
            cur = Arrays.copyOfRange(cur, header, cur.length);
        }
        return cur;
    }
}
