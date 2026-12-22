package org.julclang.state.processor;

import org.julclang.core.PlutusData;
import org.julclang.core.Program;
import org.julclang.ledger.Address;
import org.julclang.ledger.Credential;
import org.julclang.ledger.OutputDatum;
import org.julclang.ledger.PolicyId;
import org.julclang.ledger.PubKeyHash;
import org.julclang.ledger.ScriptHash;
import org.julclang.ledger.ScriptPurpose;
import org.julclang.ledger.TxId;
import org.julclang.ledger.TxInInfo;
import org.julclang.ledger.TxOut;
import org.julclang.ledger.TxOutRef;
import org.julclang.ledger.Value;
import org.julclang.processor.JulcAnnotationProcessor;
import org.julclang.testkit.ScriptContextTestBuilder;
import org.julclang.testkit.ValidatorTest;
import org.julclang.vm.EvalResult;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.math.BigInteger;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.julclang.state.processor.AikenMigrationEvaluationTest.same;
import static org.julclang.state.processor.AikenOwnedEvaluationTest.b;
import static org.julclang.state.processor.AikenOwnedEvaluationTest.i;
import static org.julclang.state.processor.AikenOwnedEvaluationTest.ref;
import static org.julclang.state.processor.AikenOwnedEvaluationTest.token;
import static org.julclang.state.processor.AikenOwnedEvaluationTest.wallet;
import static org.julclang.state.processor.AikenOwnedEvaluationTest.window;

/**
 * ADR-0026 M3: the generated validators build under {@code aiken build -D} (warnings are errors) in the shapes that once
 * warned (#243's cross-branch run). (1) One batched action: IntentCall has one constructor, so the batch's dispatch is no
 * single-clause {@code when} (Jar, with and without an argument). (2) An owned init whose method reads no shared state:
 * JuLC still runs {@code sharedState} (the lookup and the inline datum, a cast that decodes nothing), so the Aiken twin
 * forces exactly that with {@code j__seq} instead of an unused typed {@code expect} (Tab). The processor builds with
 * {@code -D}; each project is also rebuilt here with {@code -D} by the pinned compiler, and the shapes are evaluated
 * against JuLC.
 */
class AikenDenyWarningsTest {

    static final byte[] POLICY = AikenOwnedEvaluationTest.POLICY;
    static final byte[] ADMIN = AikenEvaluationOrderTest.fill(28, 0x0A);
    static final byte[] BOB = AikenEvaluationOrderTest.fill(28, 0x0B);
    static final byte[] ALICE = AikenEvaluationOrderTest.fill(28, 0x0C);
    static final byte[] ID = AikenEvaluationOrderTest.fill(32, 0x1D);
    static final TxOutRef OWN = new TxOutRef(new TxId(AikenEvaluationOrderTest.fill(32, 0x3C)), BigInteger.ZERO);
    static final TxOutRef SEED = new TxOutRef(new TxId(AikenEvaluationOrderTest.fill(32, 0x5E)), BigInteger.ONE);
    static final TxOutRef TAB_REF = new TxOutRef(new TxId(AikenEvaluationOrderTest.fill(32, 0x2B)), BigInteger.ZERO);
    static final long IN = 7_000_000, DEPOSIT = 2_000_000, LIMIT = 5_000_000;
    static final BigInteger FROM = AikenEvaluationOrderTest.T0;
    static final BigInteger TO = AikenEvaluationOrderTest.T0.add(AikenEvaluationOrderTest.WINDOW);
    /** Jar's calls: Donate 0, Withdraw 1, Close 2, then Batch 3, InBatch 4, CancelIntent 5. */
    static final int BATCH = 3, IN_BATCH = 4;

    static final Map<String, AikenBackendEndToEndTest.Built> BUILT = new LinkedHashMap<>();
    static Program jarJulc, jarAiken, bareJulc, bareAiken, tabJulc, tabAiken;
    static long jarMinAda, bareMinAda, tabMinAda;

    /** Jar without the donation's memo: a batched action whose only arguments are the state and Ctx. */
    static String bare(String text) {
        return text.replace("BigInteger memo, Ctx ctx", "Ctx ctx").replace("        Require.that(memo.signum() >= 0, \"memo must not be negative\");\n", "")
                .replace("memo: Int, ctx: Ctx", "ctx: Ctx").replace("  expect or {\n      memo >= 0,\n      fail @\"memo must not be negative\",\n    }\n", "")
                .replace("                {\"java\": \"memo\", \"javaType\": \"BigInteger\", \"aiken\": \"memo\", \"type\": \"Int\", \"role\": \"arg\"},\n", "");
    }

    /** AikenBackendEndToEndTest.build, with the Java fixture edited too. */
    static AikenBackendEndToEndTest.Built build(String fixture, boolean traces, java.util.function.UnaryOperator<String> edit) {
        Path emitted = AikenTestSupport.tempDir("joust-aiken-emitted-");
        Path work = AikenTestSupport.tempDir("joust-aiken-work-");
        String java = edit.apply(AikenTestSupport.fixture(fixture, emitted, edit, s -> s, edit));
        String contract = Character.toUpperCase(fixture.charAt(0)) + fixture.substring(1);
        var options = new ArrayList<>(List.of("-Ajoust.onchain=aiken", "-Ajoust.aiken.emitted=" + emitted,
                "-Ajoust.aiken.compiler=" + AikenTestSupport.aiken(), "-Ajoust.aiken.work=" + work));
        if (traces) options.add("-Ajoust.traces=true");
        var r = AikenTestSupport.compile(List.of(AikenTestSupport.source("t/aiken/" + contract + ".java", java)), options);
        return new AikenBackendEndToEndTest.Built(r, work, emitted, java);
    }

    static Program julcOf(String fixture, java.util.function.UnaryOperator<String> edit) throws Exception {
        String contract = Character.toUpperCase(fixture.charAt(0)) + fixture.substring(1);
        String java = edit.apply(AikenTestSupport.marked(AikenTestSupport.resource("aiken/" + fixture + "/" + contract + ".java.txt"), null));
        var r = AikenTestSupport.compile(List.of(AikenTestSupport.source("t/aiken/" + contract + ".java", java)),
                List.of("-Ajoust.traces=true", "-Ajulc.blueprint=false"), List.of(new JoustProcessor(), new JulcAnnotationProcessor()));
        assertTrue(r.success(), r.errors().toString());
        return AikenEvaluationOrderTest.load(r.out(), "t.aiken." + contract + "Validator");
    }

    static long minAda(AikenBackendEndToEndTest.Built b, String fixture) throws Exception {
        var m = java.util.regex.Pattern.compile("const min_ada = (\\d+)").matcher(Files.readString(AikenTestSupport.validatorFile(b.project(), fixture)));
        assertTrue(m.find());
        return Long.parseLong(m.group(1));
    }

    @BeforeAll
    static void buildAll() throws Exception {
        for (boolean traces : new boolean[] {true, false}) {
            String t = traces ? " traced" : " silent";
            BUILT.put("jar" + t, build("jar", traces, s -> s));
            BUILT.put("jar (no argument)" + t, build("jar", traces, AikenDenyWarningsTest::bare));
            BUILT.put("tab" + t, build("tab", traces, s -> s));
        }
        for (var e : BUILT.entrySet()) {
            assertTrue(e.getValue().result().success(), e.getKey() + ": " + e.getValue().result().errors());
            String contract = e.getKey().startsWith("jar") ? "Jar" : "Tab";
            if (!e.getKey().contains("no argument")) AikenBackendEndToEndTest.assertCheckParity(e.getValue(), contract, e.getKey().endsWith("traced"));
        }
        var jar = BUILT.get("jar traced");
        jarAiken = AikenEvaluationOrderTest.loadAiken(jar.result().out(), "t.aiken.JarValidator");
        jarMinAda = minAda(jar, "jar");
        jarJulc = julcOf("jar", s -> s);
        var bareBuilt = BUILT.get("jar (no argument) traced");
        bareAiken = AikenEvaluationOrderTest.loadAiken(bareBuilt.result().out(), "t.aiken.JarValidator");
        bareMinAda = minAda(bareBuilt, "jar");
        bareJulc = julcOf("jar", AikenDenyWarningsTest::bare);
        var tab = BUILT.get("tab traced");
        tabAiken = AikenEvaluationOrderTest.loadAiken(tab.result().out(), "t.aiken.TabValidator");
        tabMinAda = minAda(tab, "tab");
        tabJulc = julcOf("tab", s -> s);
    }

    // ------------------------------------------------------------------ -D

    /** Each project, rebuilt by the pinned compiler with warnings as errors, at both trace levels. */
    @Test
    void everyProject_buildsWithWarningsAsErrors() throws Exception {
        for (var e : BUILT.entrySet()) {
            for (String level : List.of("silent", "compact", "verbose")) {
                var p = new ProcessBuilder(AikenTestSupport.aiken().toString(), "build", "-D", "-t", level)
                        .directory(e.getValue().project().toFile()).redirectErrorStream(true).start();
                String log = new String(p.getInputStream().readAllBytes());
                assertTrue(p.waitFor(300, TimeUnit.SECONDS), e.getKey());
                assertEquals(0, p.exitValue(), e.getKey() + " (" + level + "): " + log);
                assertFalse(log.contains("Warning") || log.contains("warning:"), e.getKey() + " (" + level + "): " + log);
            }
        }
    }

    @Test
    void theShapes_areTheWarningFreeTwins() throws Exception {
        String jar = Files.readString(AikenTestSupport.validatorFile(BUILT.get("jar traced").project(), "jar"));
        assertFalse(jar.contains("when call is"), jar);
        assertTrue(jar.contains("fn j__payable(_call: IntentCall) -> Bool {\n  True\n}"), jar);
        assertTrue(jar.contains("let Intent_Donate { memo: a__memo } = call\n"), jar);   // #262 C304: Intent_<V>
        String bare = Files.readString(AikenTestSupport.validatorFile(BUILT.get("jar (no argument) traced").project(), "jar"));
        assertFalse(bare.contains("when call is"), bare);
        assertTrue(bare.contains("fn j__step(s: State, _call: IntentCall, cx: Ctx)"), bare);
        String tab = Files.readString(AikenTestSupport.validatorFile(BUILT.get("tab traced").project(), "tab"));
        assertTrue(tab.contains("expect j__seq(objects.shared_state(self, policy, r__instance, False))"), tab);
        // The withdrawal reads the shared state: still the typed expect.
        assertTrue(tab.contains("expect shared: State = objects.shared_state(self, policy, held_instance, False)"), tab);
    }

    // ------------------------------------------------------------------ Jar: one batched action

    record Donation(int n, long received, long memo, BigInteger deadline) {
        TxOutRef ref() {
            return new TxOutRef(new TxId(AikenEvaluationOrderTest.fill(32, 0x80 + n)), BigInteger.valueOf(n));
        }

        byte[] id() {
            return AikenBatchEvaluationTest.intentId(ref());
        }

        PlutusData datum(boolean withMemo) {
            return PlutusData.constr(0, b(ID), b(BOB), wallet(BOB).toPlutusData(), PlutusData.integer(deadline), i(received),
                    withMemo ? PlutusData.constr(0, i(memo)) : PlutusData.constr(0));
        }

        TxOut out(boolean withMemo) {
            return AikenOwnedEvaluationTest.at(POLICY, id(), datum(withMemo), received + DEPOSIT);
        }
    }

    static PlutusData jarState(long donated) {
        return PlutusData.constr(0, b(ADMIN), i(donated), i(0), i(3_000_000), i(500_000));
    }

    /** The honest batch of {@code ds} (each intent's deposit refunded, its token burned); {@code tamper} edits it. */
    static PlutusData batch(List<Donation> ds, boolean withMemo, long minAda, java.util.function.Consumer<List<TxOut>> tamper) {
        var sb = ScriptContextTestBuilder.spending(OWN, jarState(0)).redeemer(PlutusData.constr(BATCH, PlutusData.integer(FROM), PlutusData.integer(TO)))
                .validRange(window()).signer(new PubKeyHash(ADMIN)).input(new TxInInfo(OWN, AikenOwnedEvaluationTest.at(POLICY, ID, jarState(0), IN)));
        long donated = 0;
        var ids = new ArrayList<byte[]>();
        for (Donation d : ds) {
            sb.input(new TxInInfo(d.ref(), d.out(withMemo)));
            sb.redeemerEntry(new ScriptPurpose.Spending(d.ref()), PlutusData.constr(IN_BATCH));
            donated += d.received();
            ids.add(d.id());
        }
        var outs = new ArrayList<TxOut>();
        outs.add(AikenOwnedEvaluationTest.at(POLICY, ID, jarState(donated), IN + donated));
        for (Donation d : ds) {
            outs.add(new TxOut(wallet(BOB), Value.lovelace(BigInteger.valueOf(DEPOSIT)), new OutputDatum.OutputDatumInline(PlutusData.constr(0, ref(d.ref()))),
                    Optional.empty()));
        }
        if (tamper != null) tamper.accept(outs);
        for (TxOut o : outs) sb.output(o);
        ids.sort((x, y) -> java.util.Arrays.compareUnsigned(y, x));
        Value burn = Value.zero();
        for (byte[] id : ids) burn = burn.merge(token(POLICY, id, -1));
        sb.mint(burn);
        return sb.buildPlutusData();
    }

    @Test
    void jar_aBatchOfItsOneAction_getsTheSameVerdicts() {
        for (boolean withMemo : new boolean[] {true, false}) {
            Program j = withMemo ? jarJulc : bareJulc, a = withMemo ? jarAiken : bareAiken;
            long m = withMemo ? jarMinAda : bareMinAda;
            for (int n = 1; n <= 3; n++) {
                var ds = new ArrayList<Donation>();
                for (int k = 0; k < n; k++) ds.add(new Donation(k, 1_500_000 + 100_000L * k, k, TO));
                same(j, a, null, batch(ds, withMemo, m, null), true, true);
                // Each step's refund and the continuing balance are still checked.
                same(j, a, null, batch(ds, withMemo, m, o -> o.set(1, new TxOut(wallet(ADMIN), o.get(1).value(), o.get(1).datum(), Optional.empty()))),
                        false, true);
                same(j, a, null, batch(ds, withMemo, m, o -> o.set(0, AikenOwnedEvaluationTest.at(POLICY, ID, jarState(0), IN))), false, true);
            }
            // The action's require, traced alike.
            EvalResult r = same(j, a, null, batch(List.of(new Donation(0, 500_000, 0, TO)), withMemo, m, null), false, true);
            assertTrue(r.traces().contains("donate at least 1 ADA"), r.traces().toString());
            // An intent past its deadline.
            same(j, a, null, batch(List.of(new Donation(0, 1_500_000, 0, TO.subtract(BigInteger.ONE))), withMemo, m, null), false, true);
        }
        // The memo is read from the call: a negative one fails the require.
        EvalResult r = same(jarJulc, jarAiken, null, batch(List.of(new Donation(0, 1_500_000, -1, TO)), true, jarMinAda, null), false, true);
        assertTrue(r.traces().contains("memo must not be negative"), r.traces().toString());
    }

    // ------------------------------------------------------------------ Tab: an owned init that reads no shared state

    static PlutusData tabState(boolean paused) {
        return PlutusData.constr(0, b(ADMIN), PlutusData.constr(paused ? 1 : 0), i(LIMIT));
    }

    static Address script() {
        return new Address(new Credential.ScriptCredential(new ScriptHash(POLICY)), Optional.empty());
    }

    /** Lifecycle.Open (constructor 2) under {@code instance}, the reference inputs {@code refs}. */
    static PlutusData open(byte[] instance, List<TxInInfo> refs) {
        long received = 3_000_000;
        byte[] objectId = AikenOwnedEvaluationTest.objectId(SEED);
        var sb = ScriptContextTestBuilder.minting(new PolicyId(POLICY))
                .redeemer(PlutusData.constr(2, ref(SEED), b(instance), AikenOwnedEvaluationTest.ctx(ALICE, received, 0))).validRange(window())
                .input(new TxInInfo(SEED, new TxOut(wallet(ALICE), Value.lovelace(BigInteger.valueOf(20_000_000)), new OutputDatum.NoOutputDatum(),
                        Optional.empty())))
                .mint(token(POLICY, objectId, 1))
                .output(AikenOwnedEvaluationTest.at(POLICY, objectId, PlutusData.constr(0, b(instance), PlutusData.constr(0, b(ALICE), i(received))),
                        tabMinAda + received))
                .signer(new PubKeyHash(ALICE));
        for (var r : refs) sb.referenceInput(r);
        return sb.buildPlutusData();
    }

    static TxInInfo shared(PlutusData datum) {
        return new TxInInfo(TAB_REF, AikenOwnedEvaluationTest.at(POLICY, ID, datum, tabMinAda));
    }

    @Test
    void tab_anInitThatReadsNoSharedState_stillLooksItUp() {
        same(tabJulc, tabAiken, null, open(ID, List.of(shared(tabState(false)))), true, true);
        // The method ignores the state, so a paused one opens too (Bank's open refuses it).
        same(tabJulc, tabAiken, null, open(ID, List.of(shared(tabState(true)))), true, true);
        // No reference input holds the instance: the lookup fails, untraced, before any check (JuLC's sharedState runs).
        same(tabJulc, tabAiken, null, open(ID, List.of()), false, true);
        // At another address, or under an object id: not the instance.
        same(tabJulc, tabAiken, null, open(ID, List.of(new TxInInfo(TAB_REF, new TxOut(wallet(ADMIN),
                Value.lovelace(BigInteger.valueOf(tabMinAda)).merge(token(POLICY, ID, 1)), new OutputDatum.OutputDatumInline(tabState(false)),
                Optional.empty())))), false, true);
        byte[] objectId = AikenOwnedEvaluationTest.objectId(SEED);
        same(tabJulc, tabAiken, null, open(objectId, List.of(shared(tabState(false)))), false, true);
        // The instance's output without an inline datum: both fail reading it (OutputLib.getInlineDatum, instance.inline_datum).
        same(tabJulc, tabAiken, null, open(ID, List.of(new TxInInfo(TAB_REF, new TxOut(script(),
                Value.lovelace(BigInteger.valueOf(tabMinAda)).merge(token(POLICY, ID, 1)), new OutputDatum.NoOutputDatum(), Optional.empty())))),
                false, true);
        // A datum of another shape: JuLC's cast decodes nothing and the method reads nothing, so both accept (no typed
        // expect where JuLC does not decode).
        for (PlutusData odd : List.of(i(5), PlutusData.constr(7), PlutusData.constr(0, b(ADMIN)), PlutusData.list())) {
            same(tabJulc, tabAiken, null, open(ID, List.of(shared(odd))), true, true);
        }
    }
}
