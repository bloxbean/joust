package org.julclang.state.processor;

import org.julclang.core.PlutusData;
import org.julclang.core.Program;
import org.julclang.ledger.OutputDatum;
import org.julclang.ledger.PolicyId;
import org.julclang.ledger.PubKeyHash;
import org.julclang.ledger.TxId;
import org.julclang.ledger.TxInInfo;
import org.julclang.ledger.TxOut;
import org.julclang.ledger.TxOutRef;
import org.julclang.ledger.Value;
import org.julclang.processor.JulcAnnotationProcessor;
import org.julclang.testkit.ScriptContextTestBuilder;
import org.julclang.vm.EvalResult;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.math.BigInteger;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.julclang.state.processor.AikenOwnedEvaluationTest.at;
import static org.julclang.state.processor.AikenOwnedEvaluationTest.b;
import static org.julclang.state.processor.AikenOwnedEvaluationTest.ctx;
import static org.julclang.state.processor.AikenOwnedEvaluationTest.i;
import static org.julclang.state.processor.AikenOwnedEvaluationTest.ref;
import static org.julclang.state.processor.AikenOwnedEvaluationTest.token;
import static org.julclang.state.processor.AikenOwnedEvaluationTest.wallet;
import static org.julclang.state.processor.AikenOwnedEvaluationTest.window;

/**
 * ADR-0026 M3, migration evaluated (ADR-0011 D4, I41): the Elder fixture (examples/upgrade's CounterV1, a migrating destroy)
 * and the Heir fixture (CounterV2 with TallyV2's checks: an Adopt with an argument, the transaction, an invariant and a
 * params quorum), each built by both backends (traces on) and run on the same contexts: the same verdict and traces. A
 * malformed prior state (another field count) is refused by both, with traces that may differ (the typed decode, the
 * refuse-more list of the M3 notes).
 */
@org.junit.jupiter.api.extension.ExtendWith(AikenRawContextGate.Ran.class)
class AikenMigrationEvaluationTest {

    static final byte[] ELDER = AikenEvaluationOrderTest.fill(28, 0xE1);
    static final byte[] HEIR = AikenEvaluationOrderTest.fill(28, 0xE2);
    static final byte[] ADMIN = AikenEvaluationOrderTest.fill(28, 0x0A);
    static final byte[] BOB = AikenEvaluationOrderTest.fill(28, 0x0B);
    static final byte[] K1 = AikenEvaluationOrderTest.fill(28, 0x11);
    static final byte[] K2 = AikenEvaluationOrderTest.fill(28, 0x12);
    static final byte[] PRIOR_ID = AikenEvaluationOrderTest.fill(32, 0x1E);
    static final TxOutRef OWN = new TxOutRef(new TxId(AikenEvaluationOrderTest.fill(32, 0x3C)), BigInteger.ZERO);
    static final TxOutRef SEED = new TxOutRef(new TxId(AikenEvaluationOrderTest.fill(32, 0x5E)), BigInteger.ONE);
    static final long IN = 7_000_000;

    static final byte[] DRIFTER = AikenEvaluationOrderTest.fill(28, 0xD1);
    static final byte[] SETTLER = AikenEvaluationOrderTest.fill(28, 0xD2);

    static Program elderJulc, elderAiken, heirJulc, heirAiken, drifterJulc, drifterAiken, settlerJulc, settlerAiken;
    static long elderMinAda, heirMinAda;
    static Program heirJulcQuiet, heirAikenQuiet;

    @BeforeAll
    static void build() throws Exception {
        elder = AikenBackendEndToEndTest.build("elder", true);
        assertTrue(elder.result().success(), elder.result().errors().toString());
        AikenBackendEndToEndTest.assertCheckParity(elder, "Elder", true);
        elderAiken = AikenEvaluationOrderTest.loadAiken(elder.result().out(), "t.aiken.ElderValidator");
        elderMinAda = minAda(elder, "elder");
        heir = AikenBackendEndToEndTest.buildWith("heir", true, "elder");
        assertTrue(heir.result().success(), heir.result().errors().toString());
        AikenBackendEndToEndTest.assertCheckParity(heir, "Heir", true, "elder");
        heirAiken = AikenEvaluationOrderTest.loadAiken(heir.result().out(), "t.aiken.HeirValidator");
        heirMinAda = minAda(heir, "heir");
        var sources = List.of(
                AikenTestSupport.source("t/aiken/Heir.java", AikenTestSupport.marked(AikenTestSupport.resource("aiken/heir/Heir.java.txt"), null)),
                AikenTestSupport.source("t/aiken/Elder.java", AikenTestSupport.marked(AikenTestSupport.resource("aiken/elder/Elder.java.txt"), null)));
        var r = AikenTestSupport.compile(sources, List.of("-Ajoust.traces=true", "-Ajulc.blueprint=false"),
                List.of(new JoustProcessor(), new JulcAnnotationProcessor()));
        assertTrue(r.success(), r.errors().toString());
        elderJulc = AikenEvaluationOrderTest.load(r.out(), "t.aiken.ElderValidator");
        heirJulc = AikenEvaluationOrderTest.load(r.out(), "t.aiken.HeirValidator");
        // The default builds of Heir (#244 r4 V109: the adopt arm's order pinned with traces off too).
        var heirQuiet = AikenBackendEndToEndTest.buildWith("heir", false, "elder");
        assertTrue(heirQuiet.result().success(), heirQuiet.result().errors().toString());
        AikenBackendEndToEndTest.assertCheckParity(heirQuiet, "Heir", false, "elder");
        heirAikenQuiet = AikenEvaluationOrderTest.loadAiken(heirQuiet.result().out(), "t.aiken.HeirValidator");
        var rq = AikenTestSupport.compile(sources, List.of("-Ajulc.blueprint=false"), List.of(new JoustProcessor(), new JulcAnnotationProcessor()));
        assertTrue(rq.success(), rq.errors().toString());
        heirJulcQuiet = AikenEvaluationOrderTest.load(rq.out(), "t.aiken.HeirValidator");

        drifter = AikenBackendEndToEndTest.build("drifter", true);
        assertTrue(drifter.result().success(), drifter.result().errors().toString());
        AikenBackendEndToEndTest.assertCheckParity(drifter, "Drifter", true);
        drifterAiken = AikenEvaluationOrderTest.loadAiken(drifter.result().out(), "t.aiken.DrifterValidator");
        settler = AikenBackendEndToEndTest.buildWith("settler", true, "drifter");
        assertTrue(settler.result().success(), settler.result().errors().toString());
        AikenBackendEndToEndTest.assertCheckParity(settler, "Settler", true, "drifter");
        settlerAiken = AikenEvaluationOrderTest.loadAiken(settler.result().out(), "t.aiken.SettlerValidator");
        settlerMinAda = minAda(settler, "settler");
        var staked = List.of(
                AikenTestSupport.source("t/aiken/Settler.java", AikenTestSupport.marked(AikenTestSupport.resource("aiken/settler/Settler.java.txt"), null)),
                AikenTestSupport.source("t/aiken/Drifter.java", AikenTestSupport.marked(AikenTestSupport.resource("aiken/drifter/Drifter.java.txt"), null)));
        var rs = AikenTestSupport.compile(staked, List.of("-Ajoust.traces=true", "-Ajulc.blueprint=false"),
                List.of(new JoustProcessor(), new JulcAnnotationProcessor()));
        assertTrue(rs.success(), rs.errors().toString());
        drifterJulc = AikenEvaluationOrderTest.load(rs.out(), "t.aiken.DrifterValidator");
        settlerJulc = AikenEvaluationOrderTest.load(rs.out(), "t.aiken.SettlerValidator");
    }

    static long settlerMinAda;
    static AikenBackendEndToEndTest.Built elder, heir, drifter, settler;

    /** D10: every generated conjunct of the four validators is killed by a vector above. */
    @AfterAll
    static void noSurvivingMutant() throws Exception {
        // The migration arms: Adopt, the migrating destroy (and the spend's kind guard), and seedNotPrior in the create arm, by
        // its stable id (review r3 C20: its point is a forced local, ok__N, which a text match never selected).
        var scope = AikenMutants.arms("mint:Adopt", "spend:Upgrade").or(p -> p.equals("mint:CreateInstance: seedNotPrior"));
        // ADR r12: each spend's instance-kind guard, killed by a spend whose state token is 29 bytes (an object's length):
        // Elder's upgrade, Heir's bump, Drifter's upgrade, Settler's increment.
        AikenMutants.assertKinds(elder, "Elder", true, AikenMutants.vectors(elderAiken), java.util.Map.of(), List.of());
        AikenMutants.assertKinds(heir, "Heir", true, AikenMutants.vectors(heirAiken), java.util.Map.of(), List.of(), "elder");
        AikenMutants.assertKinds(drifter, "Drifter", true, AikenMutants.vectors(drifterAiken), java.util.Map.of(), List.of());
        AikenMutants.assertKinds(settler, "Settler", true, AikenMutants.vectors(settlerAiken), java.util.Map.of(), List.of(), "drifter");
        AikenMutants.assertKilled(heir, "Heir", true, AikenMutants.vectors(heirAiken), java.util.Set.of("mint:CreateInstance: seedNotPrior"), "elder");
        AikenMutants.assertKilled(settler, "Settler", true, AikenMutants.vectors(settlerAiken), java.util.Set.of("mint:CreateInstance: seedNotPrior"),
                "drifter");
        // Upgrade pays nothing (Payouts.none()), so its payouts are paid in every context.
        AikenMutants.assertNoSurvivor(elder, "Elder", true, AikenMutants.vectors(elderAiken), scope,
                java.util.Set.of("spend:Upgrade: ok__5"));
        // ok__2 is shapeOk (constructor 0, the field count; ok__1 is priorOk, strict since its credential can fail): the typed expect of the prior state checks both again, so
        // dropping it changes no verdict (a malformed prior still fails there; the traces differ, refuse-more item 6).
        AikenMutants.assertNoSurvivor(heir, "Heir", true, AikenMutants.vectors(heirAiken), scope, java.util.Set.of("mint:Adopt: ok__2"), "elder");
        AikenMutants.assertNoSurvivor(drifter, "Drifter", true, AikenMutants.vectors(drifterAiken), scope,
                java.util.Set.of("spend:Upgrade: ok__5"));
        AikenMutants.assertNoSurvivor(settler, "Settler", true, AikenMutants.vectors(settlerAiken), scope, java.util.Set.of("mint:Adopt: ok__2"),
                "drifter");
        // F33: Upgrade's paid is contract-masked (upgrade pays nothing): upgrade paying a lovelace, the successor holding a
        // lovelace less (so allocated holds), is refused by paid and accepted without it.
        String pay = "  payout.add(payout.none(), #\"abababababababababababababababababababababababababababab\", 1)";
        AikenMutants.assertMaskBroken(elder, "Elder", true, java.util.Set.of("spend:Upgrade: ok__5"),
                "lib/t/aiken/elder/transitions.ak", AikenMutants.inFn("upgrade", "  []", pay), AikenMutants.vectors(elderAiken));
        AikenMutants.assertMaskBroken(drifter, "Drifter", true, java.util.Set.of("spend:Upgrade: ok__5"),
                "lib/t/aiken/drifter/transitions.ak", AikenMutants.inFn("upgrade", "  []", pay), AikenMutants.vectors(drifterAiken));
        // REDECODE (r6): Adopt's shapeOk is checked again by the typed decode of the prior state: on a prior of another
        // constructor the validator and the mutant refuse alike, with the same traces.
        var h = AikenMutants.assertRedecode(heir, "Heir", true, "mint:Adopt: ok__2", new AikenMutants.Vector(heirParams(1),
                adopt(adoptRedeemer(5, ADMIN), prior(PlutusData.constr(1, b(ADMIN), b(HEIR), i(3))), 1, -1, adopted(heirState(ADMIN, 3, 5), IN), ADMIN)),
                "elder");
        assertEquals(h.get(0), h.get(1));
        var st = AikenMutants.assertRedecode(settler, "Settler", true, "mint:Adopt: ok__2", new AikenMutants.Vector(SETTLER_PARAMS,
                settle(stakedAt(DRIFTER, PRIOR_ID, PlutusData.constr(1, b(ADMIN), b(SETTLER), i(3)), IN), -1,
                        stakedAt(SETTLER, SETTLED_ID, PlutusData.constr(0, b(ADMIN), i(3)), IN))), "drifter");
        assertEquals(st.get(0), st.get(1));
    }

    static long minAda(AikenBackendEndToEndTest.Built b, String name) throws Exception {
        var m = java.util.regex.Pattern.compile("const min_ada = (\\d+)").matcher(Files.readString(b.project().resolve("validators/" + name + ".ak")));
        return m.find() ? Long.parseLong(m.group(1)) : 2_000_000L;
    }

    static byte[] instanceId(TxOutRef r) {
        return HexFormat.of().parseHex(org.julclang.state.runtime.StateContractHandle.instanceIdOf(
                HexFormat.of().formatHex(r.txId().hash()), r.index().intValueExact()));
    }

    static EvalResult same(Program julc, Program aiken, PlutusData params, PlutusData ctx, boolean accepted, boolean sameTraces) {
        EvalResult j = params == null ? AikenRawContextGate.evaluate(julc, ctx) : AikenRawContextGate.evaluate(julc, params, ctx);
        EvalResult a = params == null ? AikenRawContextGate.evaluate(aiken, ctx) : AikenRawContextGate.evaluate(aiken, params, ctx);
        AikenMutants.record(aiken, params, ctx);
        assertEquals(accepted, j.isSuccess(), "JuLC: " + j);
        assertEquals(accepted, a.isSuccess(), "Aiken: " + a);
        if (sameTraces) assertEquals(j.traces(), a.traces(), "the Aiken validator traces as the JuLC one does: " + a);
        return j;
    }

    static void refused(Program julc, Program aiken, PlutusData params, PlutusData ctx, String trace) {
        EvalResult j = same(julc, aiken, params, ctx, false, true);
        if (trace != null) assertTrue(j.traces().contains(trace), "JuLC traces " + j.traces());
    }

    // ------------------------------------------------------------------ Elder: the migrating destroy (Calls 2: Upgrade)

    static PlutusData elderState(byte[] successor, long count) {
        return PlutusData.constr(0, b(ADMIN), b(successor), i(count));
    }

    /** Upgrade, spending Elder's instance at OWN into {@code successorOut}, minting {@code successorMint}, burning {@code burn}. */
    static PlutusData upgrade(byte[] successor, TxOut successorOut, long successorMint, long burn, byte[] signer) {
        return upgrade(successor, successorOut, successorMint, burn, signer, ctx(ADMIN, 0, IN));
    }

    static PlutusData upgrade(byte[] successor, TxOut successorOut, long successorMint, long burn, byte[] signer, PlutusData ctx) {
        PlutusData s = elderState(successor, 3);
        var sb = ScriptContextTestBuilder.spending(OWN, s).redeemer(PlutusData.constr(2, ctx)).validRange(window())
                .input(new TxInInfo(OWN, at(ELDER, PRIOR_ID, s, IN)))
                .signer(new PubKeyHash(signer));
        Value mint = Value.zero();
        if (successorMint != 0) mint = mint.merge(token(successor, instanceId(OWN), successorMint));
        if (burn != 0) mint = mint.merge(token(ELDER, PRIOR_ID, burn));
        if (!mint.isEmpty()) sb.mint(mint);
        if (successorOut != null) sb.output(successorOut);
        return sb.buildPlutusData();
    }

    static TxOut successorOut(byte[] script, long lovelace) {
        return at(script, instanceId(OWN), PlutusData.constr(0, b(ADMIN), i(3), i(1)), lovelace);
    }

    @Test
    void upgrade_movesTheInstanceIntoItsSuccessor() {
        same(elderJulc, elderAiken, null, upgrade(HEIR, successorOut(HEIR, IN), 1, -1, ADMIN), true, true);
        // More lovelace than the instance held is still allocated.
        same(elderJulc, elderAiken, null, upgrade(HEIR, successorOut(HEIR, IN + 1), 1, -1, ADMIN), true, true);
        // Review r3 C20: the same upgrade with the state token 29 bytes long wherever it is named: not an instance (I21).
        same(elderJulc, elderAiken, null, AikenMutants.swap(upgrade(HEIR, successorOut(HEIR, IN), 1, -1, ADMIN), PRIOR_ID,
                AikenEvaluationOrderTest.fill(29, 0x4F)), false, true);
        refused(elderJulc, elderAiken, null, upgrade(HEIR, successorOut(HEIR, IN), 1, -1, BOB), "Upgrade: signed_admin");
        // Only the signature (the caller is the signer), or only the Ctx (another balance), is wrong.
        refused(elderJulc, elderAiken, null, upgrade(HEIR, successorOut(HEIR, IN), 1, -1, BOB, ctx(BOB, 0, IN)), "Upgrade: signed_admin");
        refused(elderJulc, elderAiken, null, upgrade(HEIR, successorOut(HEIR, IN), 1, -1, ADMIN, ctx(ADMIN, 0, IN - 1)), "Upgrade: ctxOk");
        refused(elderJulc, elderAiken, null, upgrade(HEIR, successorOut(HEIR, IN - 1), 1, -1, ADMIN), "Upgrade: allocated");
        // The successor's token not minted (the output carries it anyway), or minted twice.
        refused(elderJulc, elderAiken, null, upgrade(HEIR, successorOut(HEIR, IN), 0, -1, ADMIN), "Upgrade: allocated");
        refused(elderJulc, elderAiken, null, upgrade(HEIR, successorOut(HEIR, IN), 2, -1, ADMIN), "Upgrade: allocated");
        // The successor's output at another script (holding its token).
        TxOut elsewhere = successorOut(HEIR, IN);
        refused(elderJulc, elderAiken, null, upgrade(HEIR, new TxOut(at(ELDER, PRIOR_ID, PlutusData.integer(0), IN).address(),
                elsewhere.value(), elsewhere.datum(), Optional.empty()), 1, -1, ADMIN), "Upgrade: allocated");
        // No successor output: fails (unique output), untraced.
        refused(elderJulc, elderAiken, null, upgrade(HEIR, null, 1, -1, ADMIN), null);
        // The own token not burned.
        refused(elderJulc, elderAiken, null, upgrade(HEIR, successorOut(HEIR, IN), 1, 0, ADMIN), "Upgrade: burned");
        // No successor named yet (empty): nothing can carry its token.
        refused(elderJulc, elderAiken, null, upgrade(new byte[0], successorOut(HEIR, IN), 1, -1, ADMIN), null);
    }

    // ------------------------------------------------------------------ Heir: Adopt (Lifecycle 2) and its creation

    static PlutusData heirParams(long needed) {
        return PlutusData.constr(0, b(ELDER), PlutusData.list(b(K1), b(K2)), i(needed));
    }

    static PlutusData heirState(byte[] admin, long count, long bonus) {
        return PlutusData.constr(0, b(admin), i(count), i(bonus));
    }

    static final byte[] NEW_ID = instanceId(SEED);

    /** Adopt Elder's instance at SEED ({@code prior}), minting Heir's token, burning Elder's ({@code burn}). */
    static PlutusData adopt(PlutusData redeemer, TxOut prior, long mint, long burn, TxOut out, byte[] signer) {
        var sb = ScriptContextTestBuilder.minting(new PolicyId(HEIR)).redeemer(redeemer).validRange(window())
                .signer(new PubKeyHash(signer));
        if (prior != null) sb.input(new TxInInfo(SEED, prior));
        Value m = Value.zero();
        if (mint != 0) m = m.merge(token(HEIR, NEW_ID, mint));
        if (burn != 0) m = m.merge(token(ELDER, PRIOR_ID, burn));
        if (!m.isEmpty()) sb.mint(m);
        if (out != null) sb.output(out);
        return sb.buildPlutusData();
    }

    static PlutusData adoptRedeemer(long bonus, byte[] caller) {
        return PlutusData.constr(2, ref(SEED), i(bonus), ctx(caller, 0, 0));
    }

    static TxOut prior(PlutusData datum) {
        return at(ELDER, PRIOR_ID, datum, IN);
    }

    static TxOut adopted(PlutusData datum, long lovelace) {
        return at(HEIR, NEW_ID, datum, lovelace);
    }

    void adoptCase(long needed, PlutusData redeemer, TxOut prior, long mint, long burn, TxOut out, byte[] signer, boolean ok, String trace) {
        if (ok) same(heirJulc, heirAiken, heirParams(needed), adopt(redeemer, prior, mint, burn, out, signer), true, true);
        else refused(heirJulc, heirAiken, heirParams(needed), adopt(redeemer, prior, mint, burn, out, signer), trace);
    }

    /** Quorum params of {@code previous}, malformed at one position per row (#244 r3 V105, r4 C41 and V105). */
    static java.util.LinkedHashMap<String, PlutusData> malformedQuorums(byte[] previous) {
        byte[] short27 = AikenEvaluationOrderTest.fill(27, 0x12);
        var rows = new java.util.LinkedHashMap<String, PlutusData>();
        rows.put("a key an integer", PlutusData.constr(0, b(previous), PlutusData.list(b(K1), i(0)), i(1)));
        rows.put("a key of 27 bytes", PlutusData.constr(0, b(previous), PlutusData.list(b(K1), b(short27)), i(1)));
        rows.put("a key of 27 bytes, then an integer", PlutusData.constr(0, b(previous), PlutusData.list(b(short27), i(0)), i(1)));
        rows.put("a key of 33 bytes, then Constr 0 []", PlutusData.constr(0, b(previous),
                PlutusData.list(b(AikenEvaluationOrderTest.fill(33, 0x12)), PlutusData.constr(0)), i(1)));
        rows.put("the keys descending, then an integer", PlutusData.constr(0, b(previous), PlutusData.list(b(K2), b(K1), i(0)), i(1)));
        rows.put("the keys descending", PlutusData.constr(0, b(previous), PlutusData.list(b(K2), b(K1)), i(1)));
        rows.put("a key twice", PlutusData.constr(0, b(previous), PlutusData.list(b(K1), b(K1)), i(1)));
        rows.put("the quorum zero", PlutusData.constr(0, b(previous), PlutusData.list(b(K1), b(K2)), i(0)));
        rows.put("the quorum above the keys", PlutusData.constr(0, b(previous), PlutusData.list(b(K1), b(K2)), i(3)));
        rows.put("the keys not a list", PlutusData.constr(0, b(previous), i(0), i(1)));
        return rows;
    }

    /**
     * #244 r3 V105, r4 C41 and V105: Heir's and Settler's params with a malformed quorum, one position per row, at an
     * adoption and at a creation: both refuse with the same traces. A short key then an ill-typed one ({@code [B(27), I(0)]},
     * {@code [B(33), Constr 0 []]}): JuLC's quorumWellFormed reads every key and fails on the ill-typed one, untraced;
     * Aiken's quorum_well_formed (joust/auth, shared by every create and adopt arm) reads every key too (before r5 it stopped
     * at the short key and answered {@code adopt: paramsQuorum_0}).
     */
    @Test
    void adoptAndCreate_paramsWithAMalformedQuorum_sameVerdictsAndTraces() {
        TxOut p = prior(elderState(HEIR, 3));
        TxOut good = adopted(heirState(ADMIN, 3, 5), IN);
        PlutusData adoption = adopt(adoptRedeemer(5, ADMIN), p, 1, -1, good, ADMIN);
        TxOut funds = new TxOut(wallet(ADMIN), Value.lovelace(BigInteger.valueOf(20_000_000)), new OutputDatum.NoOutputDatum(), Optional.empty());
        PlutusData creation = create(funds, ADMIN);
        same(heirJulc, heirAiken, heirParams(1), adoption, true, true);
        same(heirJulc, heirAiken, heirParams(1), creation, true, true);
        for (var e : malformedQuorums(ELDER).entrySet()) {
            EvalResult ja = same(heirJulc, heirAiken, e.getValue(), adoption, false, true);
            EvalResult jc = same(heirJulc, heirAiken, e.getValue(), creation, false, true);
            System.out.println("[C41] Heir, " + e.getKey() + ": adopt " + ja.traces() + ", create " + jc.traces());
        }
        PlutusData settled = settle(stakedAt(DRIFTER, PRIOR_ID, elderState(SETTLER, 3), IN), -1,
                stakedAt(SETTLER, SETTLED_ID, PlutusData.constr(0, b(ADMIN), i(3)), IN));
        PlutusData settlerCreation = settlerCreate(funds);
        same(settlerJulc, settlerAiken, SETTLER_PARAMS, settled, true, true);
        same(settlerJulc, settlerAiken, SETTLER_PARAMS, settlerCreation, true, true);
        for (var e : malformedQuorums(DRIFTER).entrySet()) {
            EvalResult ja = same(settlerJulc, settlerAiken, e.getValue(), settled, false, true);
            EvalResult jc = same(settlerJulc, settlerAiken, e.getValue(), settlerCreation, false, true);
            System.out.println("[C41] Settler, " + e.getKey() + ": adopt " + ja.traces() + ", create " + jc.traces());
        }
    }

    /** {@code ctx} with input {@code i}'s address replaced by {@code address}. */
    static PlutusData withInputAddress(PlutusData ctx, int i, PlutusData address) {
        var info = AikenLedgerValueParityTest.txInfo(ctx);
        var ins = (PlutusData.ListData) info.fields().get(0);
        var in = AikenLedgerValueParityTest.constr(ins.items().get(i));
        var out = AikenLedgerValueParityTest.constr(in.fields().get(1));
        var items = new ArrayList<PlutusData>(ins.items());
        items.set(i, AikenLedgerValueParityTest.with(in, 1, AikenLedgerValueParityTest.with(out, 0, address)));
        return AikenLedgerValueParityTest.withTxInfo(ctx, AikenLedgerValueParityTest.with(info, 0, new PlutusData.ListData(items)));
    }

    /** Prior token names that are no instance's (27 and 28 bytes), and addresses that are not a constructor. */
    static final List<byte[]> SHORT_NAMES = List.of(AikenEvaluationOrderTest.fill(27, 0x1E), AikenEvaluationOrderTest.fill(28, 0x1E));
    static final List<PlutusData> NOT_ADDRESSES = List.of(i(0), b(new byte[0]));

    /**
     * #244 r4 V109: adopt's priorOk reads the prior's address only behind its length test, as JuLC's {@code &&} does. The
     * prior holds no 32-byte token of the previous policy and its address is not a constructor: JuLC answers priorOk
     * False without reading the address ({@code adopt: priorOk} traced); the Aiken arm read the credential first and failed
     * untraced. Heir in both builds, Settler traced (CounterV2's emitted migrate: AikenEmittedMigrateTest), each with its
     * control (the same transaction with the address kept) accepted by both.
     */
    @Test
    void adopt_aPriorWithoutAnInstanceToken_atNoAddress_failsPriorOkFirst() {
        TxOut good = adopted(heirState(ADMIN, 3, 5), IN);
        for (boolean traced : new boolean[]{true, false}) {
            Program jp = traced ? heirJulc : heirJulcQuiet, ap = traced ? heirAiken : heirAikenQuiet;
            same(jp, ap, heirParams(1), adopt(adoptRedeemer(5, ADMIN), prior(elderState(HEIR, 3)), 1, -1, good, ADMIN), true, true);
            for (byte[] name : SHORT_NAMES) {
                PlutusData ctx = adopt(adoptRedeemer(5, ADMIN), at(ELDER, name, elderState(HEIR, 3), IN), 1, -1, good, ADMIN);
                for (PlutusData address : NOT_ADDRESSES) {
                    EvalResult j = same(jp, ap, heirParams(1), withInputAddress(ctx, 0, address), false, true);
                    assertEquals(traced ? List.of("adopt: priorOk") : List.of(), j.traces(), "Heir, " + name.length + " bytes at " + address);
                }
            }
        }
        PlutusData adopted = PlutusData.constr(0, b(ADMIN), i(3));
        same(settlerJulc, settlerAiken, SETTLER_PARAMS, settle(stakedAt(DRIFTER, PRIOR_ID, elderState(SETTLER, 3), IN), -1,
                stakedAt(SETTLER, SETTLED_ID, adopted, IN)), true, true);
        for (byte[] name : SHORT_NAMES) {
            PlutusData ctx = settle(stakedAt(DRIFTER, name, elderState(SETTLER, 3), IN), -1, stakedAt(SETTLER, SETTLED_ID, adopted, IN));
            for (PlutusData address : NOT_ADDRESSES) {
                EvalResult j = same(settlerJulc, settlerAiken, SETTLER_PARAMS, withInputAddress(ctx, 0, address), false, true);
                assertEquals(List.of("adopt: priorOk"), j.traces(), "Settler, " + name.length + " bytes at " + address);
            }
        }
    }

    @Test
    void adopt_takesOverAnElderInstance() {
        TxOut p = prior(elderState(HEIR, 3));
        TxOut good = adopted(heirState(ADMIN, 3, 5), IN);
        adoptCase(1, adoptRedeemer(5, ADMIN), p, 1, -1, good, ADMIN, true, null);
        // The transition's require (the admin adopts) wins over every check.
        adoptCase(1, adoptRedeemer(5, BOB), p, 1, -1, good, BOB, false, "the admin adopts");
        adoptCase(1, adoptRedeemer(5, ADMIN), p, 1, 0, good, ADMIN, false, "adopt: priorBurned");
        // Only the Ctx is wrong (a balance where an adoption has none).
        adoptCase(1, PlutusData.constr(2, ref(SEED), i(5), ctx(ADMIN, 0, 1)), p, 1, -1, good, ADMIN, false, "adopt: ctxOk");
        adoptCase(1, adoptRedeemer(5, ADMIN), p, 0, -1, good, ADMIN, false, "adopt: mintOk");
        adoptCase(1, adoptRedeemer(5, ADMIN), p, 1, -1, adopted(heirState(ADMIN, 4, 5), IN), ADMIN, false, "adopt: datumOk");
        adoptCase(1, adoptRedeemer(5, ADMIN), p, 1, -1, adopted(heirState(ADMIN, 3, 5), IN + 1), ADMIN, false, "adopt: valueOk");
        // The adopted state's invariant, and the params' quorum (checked as at a creation).
        adoptCase(1, adoptRedeemer(101, ADMIN), p, 1, -1, adopted(heirState(ADMIN, 3, 101), IN), ADMIN, false, "adopt: invariant_0");
        adoptCase(3, adoptRedeemer(5, ADMIN), p, 1, -1, good, ADMIN, false, "adopt: paramsQuorum_0");
        // A prior below the deposit: kept exactly, but refused.
        adoptCase(1, adoptRedeemer(5, ADMIN), at(ELDER, PRIOR_ID, elderState(HEIR, 3), heirMinAda - 1), 1, -1,
                adopted(heirState(ADMIN, 3, 5), heirMinAda - 1), ADMIN, false, "adopt: valueOk");
        // The prior at a wallet (holding Elder's token), or holding a second Elder token.
        adoptCase(1, adoptRedeemer(5, ADMIN), new TxOut(wallet(ADMIN), p.value(), p.datum(), Optional.empty()), 1, -1, good, ADMIN, false,
                "adopt: priorOk");
        adoptCase(1, adoptRedeemer(5, ADMIN), new TxOut(p.address(), p.value().merge(token(ELDER, AikenEvaluationOrderTest.fill(32, 2), 1)),
                p.datum(), Optional.empty()), 1, -1, good, ADMIN, false, null);
        // An Elder object (29 bytes), not an instance.
        adoptCase(1, adoptRedeemer(5, ADMIN), at(ELDER, AikenEvaluationOrderTest.fill(29, 0x4F), elderState(HEIR, 3), IN), 1, 0, good,
                ADMIN, false, "adopt: priorOk");
        // No input at the seed; the prior without an inline datum.
        adoptCase(1, adoptRedeemer(5, ADMIN), null, 1, -1, good, ADMIN, false, null);
        adoptCase(1, adoptRedeemer(5, ADMIN), new TxOut(p.address(), p.value(), new OutputDatum.NoOutputDatum(), Optional.empty()), 1, -1,
                good, ADMIN, false, null);
        // The new output at a staked address.
        adoptCase(1, adoptRedeemer(5, ADMIN), p, 1, -1, new TxOut(new org.julclang.ledger.Address(good.address().credential(),
                Optional.of(new org.julclang.ledger.StakingCredential.StakingHash(new org.julclang.ledger.Credential.PubKeyCredential(
                        new PubKeyHash(ADMIN))))), good.value(), good.datum(), Optional.empty()), ADMIN, false, "adopt: addressOk");
    }

    /**
     * Another constructor, a field more or fewer, not a constructor: both refuse. Review r5 C50: the crossed class-2 rows on a
     * migrate's prior state (ADR r15/r18) are listed with JuLC's exact key per build (JuLC's shapeOk, traced; Aiken's typed
     * decode refuses first, untraced); every other row and build has equal traces.
     */
    @Test
    void adopt_aMalformedPriorState_isRefusedByBoth() {
        var rows = new java.util.LinkedHashMap<String, PlutusData>();
        rows.put("constructor 1", PlutusData.constr(1, b(ADMIN), b(HEIR), i(3)));
        rows.put("a field more", PlutusData.constr(0, b(ADMIN), b(HEIR), i(3), i(4)));
        rows.put("a field fewer", PlutusData.constr(0, b(ADMIN), b(HEIR)));
        rows.put("not a constructor", PlutusData.integer(3));
        var crossedRows = java.util.Map.of(
                "traced|constructor 1", List.of("adopt: shapeOk"),
                "traced|a field more", List.of("adopt: shapeOk"));
        // A field fewer: Heir's migrate reads the missing count, so JuLC fails untraced before its conjunction, as Aiken's
        // typed decode does: equal traces (none).
        var seen = new java.util.TreeSet<String>();
        for (boolean traced : new boolean[]{true, false}) {
            Program jp = traced ? heirJulc : heirJulcQuiet, ap = traced ? heirAiken : heirAikenQuiet;
            for (var e : rows.entrySet()) {
                PlutusData ctx = adopt(adoptRedeemer(5, ADMIN), prior(e.getValue()), 1, -1, adopted(heirState(ADMIN, 3, 5), IN), ADMIN);
                String row = (traced ? "traced" : "default") + "|" + e.getKey();
                var key = crossedRows.get(row);
                if (key == null) {
                    same(jp, ap, heirParams(1), ctx, false, true);
                    continue;
                }
                EvalResult j = AikenRawContextGate.evaluate(jp, heirParams(1), ctx), a = AikenRawContextGate.evaluate(ap, heirParams(1), ctx);
                assertFalse(j.isSuccess(), row + ": JuLC " + j);
                assertFalse(a.isSuccess(), row + ": Aiken " + a);
                assertEquals(key, j.traces(), row + ": JuLC's key");
                assertEquals(List.of(), a.traces(), row + ": Aiken untraced");
                seen.add(row);
            }
        }
        assertEquals(new java.util.TreeSet<>(crossedRows.keySet()), seen);
    }

    /** CreateInstance { seed, ctx }: an ordinary creation, whose seed is {@code seedOut}. */
    static PlutusData create(TxOut seedOut, byte[] caller) {
        return ScriptContextTestBuilder.minting(new PolicyId(HEIR)).redeemer(PlutusData.constr(0, ref(SEED), ctx(caller, 0, 0)))
                .validRange(window()).input(new TxInInfo(SEED, seedOut)).mint(token(HEIR, NEW_ID, 1))
                .output(adopted(heirState(caller, 0, 0), heirMinAda)).signer(new PubKeyHash(caller)).buildPlutusData();
    }

    @Test
    void create_neverSpendsAnElder() {
        TxOut funds = new TxOut(wallet(ADMIN), Value.lovelace(BigInteger.valueOf(20_000_000)), new OutputDatum.NoOutputDatum(), Optional.empty());
        same(heirJulc, heirAiken, heirParams(1), create(funds, ADMIN), true, true);
        // The seed is Elder's state UTxO, or a wallet output holding an Elder token (I41: only Adopt's).
        refused(heirJulc, heirAiken, heirParams(1), create(prior(elderState(HEIR, 3)), ADMIN), "create: seedNotPrior");
        refused(heirJulc, heirAiken, heirParams(1), create(new TxOut(wallet(ADMIN), funds.value().merge(token(ELDER, PRIOR_ID, 1)),
                new OutputDatum.NoOutputDatum(), Optional.empty()), ADMIN), "create: seedNotPrior");
        // seedNotPrior comes before the params quorum in JuLC's conjunction (both false: the first traced).
        refused(heirJulc, heirAiken, heirParams(3), create(prior(elderState(HEIR, 3)), ADMIN), "create: seedNotPrior");
    }

    /**
     * Migration reads ledger values by key, as JuLC does (#238 F20 / F9): out-of-order values give both validators the
     * same verdict. A seed holding an Elder token after a larger policy (seedNotPrior), and the upgrade's and the
     * adoption's mints with a larger policy first.
     */
    @Test
    void migration_ledgerValuesOutOfOrder_sameVerdicts() {
        var high = AikenLedgerValueParityTest.policy(AikenLedgerValueParityTest.HIGH, AikenLedgerValueParityTest.token(new byte[]{0x68}, 1));
        TxOut funds = new TxOut(wallet(ADMIN), Value.lovelace(BigInteger.valueOf(20_000_000)), new OutputDatum.NoOutputDatum(), Optional.empty());
        PlutusData seeded = AikenKeyedEvaluationTest.withInputValue(create(funds, ADMIN), 0, 0, AikenLedgerValueParityTest.value(AikenLedgerValueParityTest.ada(20_000_000), high,
                AikenLedgerValueParityTest.policy(ELDER, AikenLedgerValueParityTest.token(PRIOR_ID, 1))));
        refused(heirJulc, heirAiken, heirParams(1), seeded, "create: seedNotPrior");
        PlutusData up = AikenLedgerValueParityTest.withMint(upgrade(HEIR, successorOut(HEIR, IN), 1, -1, ADMIN), AikenLedgerValueParityTest.value(high,
                AikenLedgerValueParityTest.policy(HEIR, AikenLedgerValueParityTest.token(instanceId(OWN), 1)), AikenLedgerValueParityTest.policy(ELDER, AikenLedgerValueParityTest.token(PRIOR_ID, -1))));
        same(elderJulc, elderAiken, null, up, true, true);
        PlutusData ad = AikenLedgerValueParityTest.withMint(adopt(adoptRedeemer(5, ADMIN), prior(elderState(HEIR, 3)), 1, -1, adopted(heirState(ADMIN, 3, 5), IN),
                ADMIN), AikenLedgerValueParityTest.value(high, AikenLedgerValueParityTest.policy(HEIR, AikenLedgerValueParityTest.token(NEW_ID, 1)), AikenLedgerValueParityTest.policy(ELDER, AikenLedgerValueParityTest.token(PRIOR_ID, -1))));
        same(heirJulc, heirAiken, heirParams(1), ad, true, true);
    }

    /**
     * #238 review r5: seed_of_previous reads the seed's address and value both (JuLC's atPrevious and holdsPrevious locals),
     * never stopping at the address; and every input's out-ref, after the seed and before it.
     */
    @Test
    void seedOfPrevious_readsAddressAndValue_andEveryInput() {
        PlutusData atElder = create(prior(elderState(HEIR, 3)), ADMIN);
        refused(heirJulc, heirAiken, heirParams(1), atElder, "create: seedNotPrior");
        same(heirJulc, heirAiken, heirParams(1), AikenKeyedEvaluationTest.withInputValue(atElder, 0, 0, PlutusData.integer(0)), false, true);
        TxOut funds = new TxOut(wallet(ADMIN), Value.lovelace(BigInteger.valueOf(20_000_000)), new OutputDatum.NoOutputDatum(), Optional.empty());
        PlutusData ok = create(funds, ADMIN);
        same(heirJulc, heirAiken, heirParams(1), AikenKeyedEvaluationTest.insertInput(ok, 0, -1, AikenKeyedEvaluationTest.MALFORMED), false, true);
        same(heirJulc, heirAiken, heirParams(1), AikenKeyedEvaluationTest.insertInput(ok, 0, 0, AikenKeyedEvaluationTest.MALFORMED), false, true);
    }

    /**
     * The credentials JuLC decodes by switch (AddressLib.isScriptAddress / credentialHash: the tag picks the arm, another
     * tag fails, the arm's hash is decoded as bytes, extra fields are not read), in every raw shape, with equal verdicts
     * and traces: the seed's address in seedOfPrevious (Heir create, with and without a prior token), the successor's
     * output in migrationAllocated (Drifter upgrade), the prior's address in Adopt's priorOk and the adopted output's
     * staked state address (Settler adopt).
     */
    @Test
    void credentialsOfEveryShape_sameVerdictsAndTraces() {
        PlutusData atElder = create(prior(elderState(HEIR, 3)), ADMIN);
        TxOut funds = new TxOut(wallet(ADMIN), Value.lovelace(BigInteger.valueOf(20_000_000)), new OutputDatum.NoOutputDatum(), Optional.empty());
        PlutusData ok = create(funds, ADMIN);
        PlutusData up = drift(stakedAt(SETTLER, instanceId(OWN), PlutusData.constr(0, b(ADMIN), i(3)), IN), 1, -1, ADMIN);
        PlutusData adopt = settle(stakedAt(DRIFTER, PRIOR_ID, elderState(SETTLER, 3), IN), -1,
                stakedAt(SETTLER, SETTLED_ID, PlutusData.constr(0, b(ADMIN), i(3)), IN));
        var lines = new ArrayList<String>();
        var accepted = new java.util.TreeSet<String>();
        java.util.function.BiConsumer<String, Object[]> check = (name, a) -> {
            Program jp = (Program) a[0], ap = (Program) a[1];
            PlutusData params = (PlutusData) a[2], ctx = (PlutusData) a[3];
            EvalResult j = AikenRawContextGate.evaluate(jp, params, ctx), r = AikenRawContextGate.evaluate(ap, params, ctx);
            lines.add(name + ": JuLC " + j.isSuccess() + j.traces() + " / Aiken " + r.isSuccess() + r.traces());
            assertEquals(j.isSuccess(), r.isSuccess(), name + ": JuLC " + j + " / Aiken " + r);
            assertEquals(j.traces(), r.traces(), name + ": the Aiken validator traces as the JuLC one does");
            if (j.isSuccess()) accepted.add(name);
            AikenMutants.record(ap, params, ctx);
        };
        for (var e : AikenKeyedEvaluationTest.credentialShapes(ELDER).entrySet()) {
            check.accept("seedOfPrevious (prior token) " + e.getKey(), new Object[] {heirJulc, heirAiken, heirParams(1),
                    AikenKeyedEvaluationTest.withInputCredential(atElder, 0, 0, e.getValue())});
            check.accept("seedOfPrevious (no prior token) " + e.getKey(), new Object[] {heirJulc, heirAiken, heirParams(1),
                    AikenKeyedEvaluationTest.withInputCredential(ok, 0, 0, e.getValue())});
        }
        for (var e : AikenKeyedEvaluationTest.credentialShapes(SETTLER).entrySet()) {
            check.accept("migrated " + e.getKey(), new Object[] {drifterJulc, drifterAiken, DRIFTER_PARAMS,
                    AikenKeyedEvaluationTest.withOutputCredential(up, 0, e.getValue())});
            check.accept("adopted at " + e.getKey(), new Object[] {settlerJulc, settlerAiken, SETTLER_PARAMS,
                    AikenKeyedEvaluationTest.withOutputCredential(adopt, 0, e.getValue())});
        }
        for (var e : AikenKeyedEvaluationTest.credentialShapes(DRIFTER).entrySet()) {
            check.accept("priorOk " + e.getKey(), new Object[] {settlerJulc, settlerAiken, SETTLER_PARAMS,
                    AikenKeyedEvaluationTest.withInputCredential(adopt, 0, 0, e.getValue())});
        }
        System.out.println("CRED\n" + String.join("\n", lines));
        // What JuLC accepts: a script credential with an extra field everywhere it is a script; a key (or a key with an
        // extra field) where no prior token decides seedOfPrevious.
        assertEquals(new java.util.TreeSet<>(List.of("adopted at script", "adopted at script, extra field", "migrated script",
                "migrated script, extra field", "priorOk script", "priorOk script, extra field", "seedOfPrevious (no prior token) key",
                "seedOfPrevious (no prior token) key, extra field")), accepted);
    }

    // ------------------------------------------------------------------ asset-aware (a withdraw handler): Drifter and Settler

    static org.julclang.ledger.Address staked(byte[] script) {
        var c = new org.julclang.ledger.Credential.ScriptCredential(new org.julclang.ledger.ScriptHash(script));
        return new org.julclang.ledger.Address(c, Optional.of(new org.julclang.ledger.StakingCredential.StakingHash(c)));
    }

    static TxOut stakedAt(byte[] script, byte[] name, PlutusData datum, long lovelace) {
        return new TxOut(staked(script), Value.lovelace(BigInteger.valueOf(lovelace)).merge(token(script, name, 1)),
                new OutputDatum.OutputDatumInline(datum), Optional.empty());
    }

    static final PlutusData DRIFTER_PARAMS = PlutusData.constr(0, b(ADMIN), PlutusData.list(b(K1), b(K2)), i(2));
    static final PlutusData SETTLER_PARAMS = PlutusData.constr(0, b(DRIFTER), PlutusData.list(b(K1), b(K2)), i(2));

    /** Drifter's Upgrade (Calls 1): its instance at OWN into Settler. */
    static PlutusData drift(TxOut successorOut, long successorMint, long burn, byte[] signer) {
        return drift(successorOut, successorMint, burn, signer, ctx(ADMIN, 0, IN));
    }

    static PlutusData drift(TxOut successorOut, long successorMint, long burn, byte[] signer, PlutusData ctx) {
        PlutusData s = elderState(SETTLER, 3);
        var sb = ScriptContextTestBuilder.spending(OWN, s).redeemer(PlutusData.constr(1, ctx)).validRange(window())
                .input(new TxInInfo(OWN, stakedAt(DRIFTER, PRIOR_ID, s, IN))).signer(new PubKeyHash(signer));
        Value mint = Value.zero();
        if (successorMint != 0) mint = mint.merge(token(SETTLER, instanceId(OWN), successorMint));
        if (burn != 0) mint = mint.merge(token(DRIFTER, PRIOR_ID, burn));
        if (!mint.isEmpty()) sb.mint(mint);
        if (successorOut != null) sb.output(successorOut);
        return sb.buildPlutusData();
    }

    /**
     * ADR r12 (review r3 C20): Heir's, Drifter's and Settler's spends check the instance kind first, as JuLC's
     * {@code isInstanceToken(id) && on<Call>(…)}: each accepted spend, its state token 29 bytes long wherever it is named
     * (an object's length), refused by both.
     */
    @Test
    void eachSpend_takesOnlyAnInstanceToken() {
        byte[] id = instanceId(OWN);
        byte[] asObject = AikenEvaluationOrderTest.fill(29, 0x4F);
        PlutusData hs = heirState(ADMIN, 3, 5);
        PlutusData bump = ScriptContextTestBuilder.spending(OWN, hs).redeemer(PlutusData.constr(0)).validRange(window())
                .input(new TxInInfo(OWN, at(HEIR, id, hs, IN))).output(at(HEIR, id, heirState(ADMIN, 4, 5), IN))
                .signer(new PubKeyHash(ADMIN)).buildPlutusData();
        same(heirJulc, heirAiken, heirParams(1), bump, true, true);
        same(heirJulc, heirAiken, heirParams(1), AikenMutants.swap(bump, id, asObject), false, true);
        PlutusData next = PlutusData.constr(0, b(ADMIN), i(3));
        PlutusData drifted = drift(stakedAt(SETTLER, id, next, IN), 1, -1, ADMIN);
        same(drifterJulc, drifterAiken, DRIFTER_PARAMS, AikenMutants.swap(drifted, PRIOR_ID, asObject), false, true);
        PlutusData ss = PlutusData.constr(0, b(ADMIN), i(3));
        PlutusData inc = ScriptContextTestBuilder.spending(OWN, ss).redeemer(PlutusData.constr(0)).validRange(window())
                .input(new TxInInfo(OWN, stakedAt(SETTLER, id, ss, IN))).output(stakedAt(SETTLER, id, PlutusData.constr(0, b(ADMIN), i(4)), IN))
                .buildPlutusData();
        same(settlerJulc, settlerAiken, SETTLER_PARAMS, inc, true, true);
        same(settlerJulc, settlerAiken, SETTLER_PARAMS, AikenMutants.swap(inc, id, asObject), false, true);
    }

    @Test
    void drifterUpgrade_migratesWithoutASettlement() {
        PlutusData next = PlutusData.constr(0, b(ADMIN), i(3));
        TxOut good = stakedAt(SETTLER, instanceId(OWN), next, IN);
        same(drifterJulc, drifterAiken, DRIFTER_PARAMS, drift(good, 1, -1, ADMIN), true, true);
        refused(drifterJulc, drifterAiken, DRIFTER_PARAMS, drift(good, 1, -1, BOB), "Upgrade: signed_admin");
        refused(drifterJulc, drifterAiken, DRIFTER_PARAMS, drift(good, 1, -1, BOB, ctx(BOB, 0, IN)), "Upgrade: signed_admin");
        refused(drifterJulc, drifterAiken, DRIFTER_PARAMS, drift(good, 1, -1, ADMIN, ctx(ADMIN, 0, IN - 1)), "Upgrade: ctxOk");
        refused(drifterJulc, drifterAiken, DRIFTER_PARAMS, drift(stakedAt(SETTLER, instanceId(OWN), next, IN - 1), 1, -1, ADMIN),
                "Upgrade: allocated");
        refused(drifterJulc, drifterAiken, DRIFTER_PARAMS, drift(good, 0, -1, ADMIN), "Upgrade: allocated");
        refused(drifterJulc, drifterAiken, DRIFTER_PARAMS, drift(good, 1, 0, ADMIN), "Upgrade: burned");
        refused(drifterJulc, drifterAiken, DRIFTER_PARAMS, drift(null, 1, -1, ADMIN), null);
    }

    static final byte[] SETTLED_ID = instanceId(SEED);

    static PlutusData settle(TxOut prior, long burn, TxOut out) {
        return settle(prior, 1, burn, out);
    }

    static PlutusData settle(TxOut prior, long mint, long burn, TxOut out) {
        var sb = ScriptContextTestBuilder.minting(new PolicyId(SETTLER)).redeemer(PlutusData.constr(2, ref(SEED))).validRange(window())
                .signer(new PubKeyHash(ADMIN)).input(new TxInInfo(SEED, prior));
        Value m = token(SETTLER, SETTLED_ID, mint);
        if (burn != 0) m = m.merge(token(DRIFTER, PRIOR_ID, burn));
        return sb.mint(m).output(out).buildPlutusData();
    }

    /**
     * The accepted-assets differential at an adoption in an asset-aware contract (ADR-0026 M3; migration holds no native
     * assets, JSC1334): native tokens on the prior, on the adopted output, or both, and an extra own-policy token; each with
     * JuLC's verdict and traces from both. The adopted output must hold exactly the lovelace and its token; the prior's
     * tokens are not the adoption's to place (the transaction balances them elsewhere).
     */
    @Test
    void settlerAdopt_withNativeAssets_sameVerdicts() {
        byte[] tp = AikenEvaluationOrderTest.fill(28, 0x7A);
        byte[] tn = {0x74};
        PlutusData adopted = PlutusData.constr(0, b(ADMIN), i(3));
        TxOut prior = stakedAt(DRIFTER, PRIOR_ID, elderState(SETTLER, 3), IN);
        TxOut out = stakedAt(SETTLER, SETTLED_ID, adopted, IN);
        TxOut priorWithTokens = new TxOut(prior.address(), token(tp, tn, 5).merge(prior.value()), prior.datum(), Optional.empty());
        TxOut outWithTokens = new TxOut(out.address(), token(tp, tn, 5).merge(out.value()), out.datum(), Optional.empty());
        TxOut outWithOwn = new TxOut(out.address(), out.value().merge(token(SETTLER, new byte[] {0x01}, 1)), out.datum(), Optional.empty());
        var cases = new java.util.LinkedHashMap<String, PlutusData>();
        cases.put("tokens on the adopted output", settle(prior, -1, outWithTokens));
        cases.put("tokens on the prior only", settle(priorWithTokens, -1, out));
        cases.put("tokens on both", settle(priorWithTokens, -1, outWithTokens));
        cases.put("an own-policy token on the adopted output", settle(prior, -1, outWithOwn));
        for (var e : cases.entrySet()) {
            boolean julcAccepts = AikenRawContextGate.evaluate(settlerJulc, SETTLER_PARAMS, e.getValue()).isSuccess();
            System.out.println("ADOPT-ASSETS " + e.getKey() + ": JuLC " + (julcAccepts ? "accepts" : "refuses"));
            same(settlerJulc, settlerAiken, SETTLER_PARAMS, e.getValue(), julcAccepts, true);
        }
    }

    @Test
    void settlerAdopt_atItsStakedAddress() {
        TxOut prior = stakedAt(DRIFTER, PRIOR_ID, elderState(SETTLER, 3), IN);
        PlutusData adopted = PlutusData.constr(0, b(ADMIN), i(3));
        same(settlerJulc, settlerAiken, SETTLER_PARAMS, settle(prior, -1, stakedAt(SETTLER, SETTLED_ID, adopted, IN)), true, true);
        // Not at the staked state address (stakeSelf).
        refused(settlerJulc, settlerAiken, SETTLER_PARAMS, settle(prior, -1, at(SETTLER, SETTLED_ID, adopted, IN)), "adopt: addressOk");
        refused(settlerJulc, settlerAiken, SETTLER_PARAMS, settle(prior, 0, stakedAt(SETTLER, SETTLED_ID, adopted, IN)), "adopt: priorBurned");
        refused(settlerJulc, settlerAiken, SETTLER_PARAMS, settle(prior, 2, -1, stakedAt(SETTLER, SETTLED_ID, adopted, IN)), "adopt: mintOk");
        refused(settlerJulc, settlerAiken, SETTLER_PARAMS, settle(prior, -1, stakedAt(SETTLER, SETTLED_ID, adopted, IN + 1)), "adopt: valueOk");
        refused(settlerJulc, settlerAiken, SETTLER_PARAMS, settle(prior, -1, stakedAt(SETTLER, SETTLED_ID, PlutusData.constr(0, b(ADMIN), i(4)), IN)),
                "adopt: datumOk");
        refused(settlerJulc, settlerAiken, SETTLER_PARAMS, settle(new TxOut(wallet(ADMIN), prior.value(), prior.datum(), Optional.empty()), -1,
                stakedAt(SETTLER, SETTLED_ID, adopted, IN)), "adopt: priorOk");
        refused(settlerJulc, settlerAiken, PlutusData.constr(0, b(DRIFTER), PlutusData.list(b(K1), b(K2)), i(3)),
                settle(prior, -1, stakedAt(SETTLER, SETTLED_ID, adopted, IN)), null);
    }

    @Test
    void settlerCreate_assetAware_neverSpendsADrifter() {
        TxOut funds = new TxOut(wallet(ADMIN), Value.lovelace(BigInteger.valueOf(20_000_000)), new OutputDatum.NoOutputDatum(), Optional.empty());
        java.util.function.Function<TxOut, PlutusData> create = AikenMigrationEvaluationTest::settlerCreate;
        same(settlerJulc, settlerAiken, SETTLER_PARAMS, create.apply(funds), true, true);
        refused(settlerJulc, settlerAiken, SETTLER_PARAMS, create.apply(stakedAt(DRIFTER, PRIOR_ID, elderState(SETTLER, 3), IN)),
                "create: seedNotPrior");
    }

    /** Settler's CreateInstance at SEED ({@code seed}), by ADMIN. */
    static PlutusData settlerCreate(TxOut seed) {
        return ScriptContextTestBuilder.minting(new PolicyId(SETTLER))
                .redeemer(PlutusData.constr(0, ref(SEED), ctx(ADMIN, 0, 0))).validRange(window()).input(new TxInInfo(SEED, seed))
                .mint(token(SETTLER, SETTLED_ID, 1)).output(stakedAt(SETTLER, SETTLED_ID, PlutusData.constr(0, b(ADMIN), i(0)), settlerMinAda))
                .signer(new PubKeyHash(ADMIN)).buildPlutusData();
    }
}
