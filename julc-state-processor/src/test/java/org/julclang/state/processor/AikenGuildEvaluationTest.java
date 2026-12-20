package org.julclang.state.processor;

import org.julclang.core.PlutusData;
import org.julclang.core.Program;
import org.julclang.ledger.OutputDatum;
import org.julclang.ledger.PolicyId;
import org.julclang.ledger.PubKeyHash;
import org.julclang.ledger.ScriptPurpose;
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
import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.julclang.state.processor.AikenOwnedEvaluationTest.b;
import static org.julclang.state.processor.AikenOwnedEvaluationTest.ctx;
import static org.julclang.state.processor.AikenOwnedEvaluationTest.i;
import static org.julclang.state.processor.AikenOwnedEvaluationTest.objectId;
import static org.julclang.state.processor.AikenOwnedEvaluationTest.ref;
import static org.julclang.state.processor.AikenOwnedEvaluationTest.wallet;
import static org.julclang.state.processor.AikenOwnedEvaluationTest.window;

/**
 * ADR-0026 M3, owned objects of two types evaluated (ADR-0012): the Guild fixture (examples/guild) built by both backends
 * (traces on). A sealed Holding (a tag per type, I42), moves between two guilds (the destination admits the hero in the
 * same transaction, I43; the arriving hero's level read from its input), the invariants of each type, each run on the
 * same contexts with the same verdict and traces.
 */
@org.junit.jupiter.api.extension.ExtendWith(AikenRawContextGate.Ran.class)
class AikenGuildEvaluationTest {

    static final byte[] POLICY = AikenEvaluationOrderTest.fill(28, 0x6C);
    static final byte[] MASTER = AikenEvaluationOrderTest.fill(28, 0x0A);
    static final byte[] ALICE = AikenEvaluationOrderTest.fill(28, 0x0C);
    static final byte[] BOB = AikenEvaluationOrderTest.fill(28, 0x0B);
    static final byte[] GUILD_A = AikenEvaluationOrderTest.fill(32, 0x1A);
    static final byte[] GUILD_B = AikenEvaluationOrderTest.fill(32, 0x1B);
    static final TxOutRef SEED = new TxOutRef(new TxId(AikenEvaluationOrderTest.fill(32, 0x5E)), BigInteger.TWO);
    static final TxOutRef A_REF = new TxOutRef(new TxId(AikenEvaluationOrderTest.fill(32, 0x2A)), BigInteger.ZERO);
    static final TxOutRef B_REF = new TxOutRef(new TxId(AikenEvaluationOrderTest.fill(32, 0x2B)), BigInteger.ZERO);
    static final TxOutRef OBJ_REF = new TxOutRef(new TxId(AikenEvaluationOrderTest.fill(32, 0x3C)), BigInteger.ONE);

    static Program julc, aiken;
    static long minAda;
    static byte[] heroId;

    static AikenBackendEndToEndTest.Built built;

    /** D10: every generated conjunct of Guild's validator is killed by a vector here, but the listed DEAD/equivalent ones. */
    @AfterAll
    static void noSurvivingMutant() throws Exception {
        var dead = java.util.Set.of("mint:Recruit: ok__3",
                "mint:Forge: ok__3");
        var listed = new java.util.HashSet<>(dead);
        listed.addAll(java.util.Set.of(
                // DEAD (contract-masked; coordinator's class): an invariant no context can falsify while the contract code
                // stands. Recruit returns Hero(caller, 1) (level above 0); forge requires power 1..10 (at most 100);
                // transfer requires level 2 or more and keeps it (above 0). Boundary vectors: recruitAndForge_eachCheckAlone
                // (forge 10 accepted, 11 refused by the require), movesAndAdmits_eachCheckAlone (level 2 moves, 1 refused).
                // Kill: the mask broken in transitions.ak, with the conjunct refusing and without it accepting (below).
                "mint:Recruit: ok__8",
                "mint:Forge: ok__8",
                "spend:Transfer: ok__5",
                // Equivalent: retire/scrap return Payouts.of(owner, ctx.balance()), whose total is ctx.balance(); ctxOk
                // already requires balance == in_lovelace (and received 0, not payable), so allocated holds whenever ctxOk
                // does. Its group with ctxOk is killed below.
                "spend:Retire: ok__3",
                "spend:Scrap: ok__3"));
        AikenMutants.assertNoSurvivor(built, "Guild", true, AikenMutants.vectors(aiken), p -> true, listed);
        // ADR r12: the instance and object kinds killed on SetOpen and LevelUp (aTokenOfAnotherKind_isRefusedByTheKindGuard);
        // the Holding tag is REDECODE: dropped, LevelUp's `expect Holding_Hero` still refuses an item.
        AikenMutants.assertKinds(built, "Guild", true, AikenMutants.vectors(aiken), java.util.Set.of(
                "kind:spend:SetOpen: kind.instance", "kind:spend:LevelUp: kind.object"), java.util.Set.of("kind:spend:LevelUp: kind.holding"),
                List.of(new AikenMutants.Vector(null, spendObject(PlutusData.constr(3), item(GUILD_A, ALICE, 1),
                        at(heroId, item(GUILD_A, ALICE, 1), minAda), ALICE))));
        // The contract-masked invariants: each mask broken in the transitions module (recruit makes level 0; forge drops
        // its power bound; transfer drops its level-2 require), (a) refused with the conjunct, (b) accepted without it.
        String lib = "lib/t/aiken/guild/transitions.ak";
        Value one = AikenOwnedEvaluationTest.token(POLICY, heroId, 1);
        AikenMutants.assertMaskBroken(built, "Guild", true, java.util.Set.of("mint:Recruit: ok__8"), lib,
                t -> t.replace("Hero { owner: ctx.caller, level: 1 }", "Hero { owner: ctx.caller, level: 0 }"),
                List.of(new AikenMutants.Vector(null, make(PlutusData.constr(2, ref(SEED), b(GUILD_A), ctx(ALICE, 0, 0)), true, one,
                        at(heroId, hero(GUILD_A, ALICE, 0), minAda), ALICE))));
        AikenMutants.assertMaskBroken(built, "Guild", true, java.util.Set.of("mint:Forge: ok__8"), lib,
                t -> t.replace("power > 0 && power <= 10,", "power > 0,"),
                List.of(new AikenMutants.Vector(null, make(PlutusData.constr(3, ref(SEED), b(GUILD_A), i(101), ctx(ALICE, 0, 0)), true, one,
                        at(heroId, item(GUILD_A, ALICE, 101), minAda), ALICE))));
        AikenMutants.assertMaskBroken(built, "Guild", true, java.util.Set.of("spend:Transfer: ok__5"), lib,
                t -> t.replace("      s__.level >= 2,\n", "      True,\n"),
                List.of(new AikenMutants.Vector(null, moveWith(true, transfer(GUILD_B), admit(heroId), hero(GUILD_A, ALICE, 0),
                        at(heroId, hero(GUILD_B, ALICE, 0), minAda), GUILD_B, guild(true, 0, 2), at(GUILD_B, guild(true, 1, 2), minAda), ALICE, true))));
        for (String arm : List.of("Retire", "Scrap")) {
            AikenMutants.assertGroupKilled(built, "Guild", true, AikenMutants.vectors(aiken), java.util.Set.of(
                    "spend:" + arm + ": ok__3",
                    "spend:" + arm + ": ok__2"));
            // F33: the contract code that masks allocated (it pays ctx.balance), mutated to leave a lovelace unallocated.
            AikenMutants.assertMaskBroken(built, "Guild", true, java.util.Set.of("spend:" + arm + ": ok__3"),
                    lib, AikenMutants.inFn(arm.toLowerCase(), "s__.owner, ctx.balance)", "s__.owner, ctx.balance - 1)"), AikenMutants.vectors(aiken));
        }
        // underInstance is DEAD (pr-notes): its group, both checks removed and objects.shared_state made lenient on the id's
        // length (statement:mint:Recruit/Forge: objects.shared_state lenient), is killed by a verdict on a boundary vector.
        AikenMutants.assertGroupKilled(built, "Guild", true, AikenMutants.vectors(aiken), dead, AikenMutants::lenientSharedState);
    }

    @BeforeAll
    static void build() throws Exception {
        built = AikenBackendEndToEndTest.build("guild", true);
        assertTrue(built.result().success(), built.result().errors().toString());
        AikenBackendEndToEndTest.assertCheckParity(built, "Guild", true);
        aiken = AikenEvaluationOrderTest.loadAiken(built.result().out(), "t.aiken.GuildValidator");
        var m = java.util.regex.Pattern.compile("const min_ada = (\\d+)").matcher(Files.readString(built.project().resolve("validators/guild.ak")));
        assertTrue(m.find());
        minAda = Long.parseLong(m.group(1));
        String java = AikenTestSupport.marked(AikenTestSupport.resource("aiken/guild/Guild.java.txt"), null);
        var r = AikenTestSupport.compile(List.of(AikenTestSupport.source("t/aiken/Guild.java", java)),
                List.of("-Ajoust.traces=true", "-Ajulc.blueprint=false"), List.of(new JoustProcessor(), new JulcAnnotationProcessor()));
        assertTrue(r.success(), r.errors().toString());
        julc = AikenEvaluationOrderTest.load(r.out(), "t.aiken.GuildValidator");
        heroId = objectId(SEED);
    }

    static PlutusData guild(boolean open, long arrivals, long minLevel) {
        return PlutusData.constr(0, b(MASTER), PlutusData.constr(open ? 1 : 0), i(arrivals), i(minLevel));
    }

    /** Holding_Hero (tag 0) / Holding_Item (tag 1). */
    static PlutusData hero(byte[] instance, byte[] owner, long level) {
        return PlutusData.constr(0, b(instance), PlutusData.constr(0, b(owner), i(level)));
    }

    static PlutusData item(byte[] instance, byte[] owner, long power) {
        return PlutusData.constr(1, b(instance), PlutusData.constr(0, b(owner), i(power)));
    }

    static TxOut at(byte[] name, PlutusData datum, long lovelace) {
        return AikenOwnedEvaluationTest.at(POLICY, name, datum, lovelace);
    }

    static EvalResult same(PlutusData ctx, boolean accepted) {
        EvalResult j = AikenRawContextGate.evaluate(julc, ctx), a = AikenRawContextGate.evaluate(aiken, ctx);
        AikenMutants.record(aiken, null, ctx);
        assertEquals(accepted, j.isSuccess(), "JuLC: " + j);
        assertEquals(accepted, a.isSuccess(), "Aiken: " + a);
        assertEquals(j.traces(), a.traces(), "the Aiken validator traces as the JuLC one does: " + a);
        return j;
    }

    static void refused(PlutusData ctx, String trace) {
        EvalResult j = same(ctx, false);
        if (trace != null) assertTrue(j.traces().contains(trace), "JuLC traces " + j.traces());
    }

    // ------------------------------------------------------------------ recruit and forge (Lifecycle 2 and 3)

    static PlutusData create(int tag, PlutusData redeemer, PlutusData datum, long lovelace, PlutusData guildState) {
        return ScriptContextTestBuilder.minting(new PolicyId(POLICY)).redeemer(redeemer).validRange(window())
                .input(new TxInInfo(SEED, new TxOut(wallet(ALICE), Value.lovelace(BigInteger.valueOf(20_000_000)),
                        new OutputDatum.NoOutputDatum(), Optional.empty())))
                .referenceInput(new TxInInfo(A_REF, at(GUILD_A, guildState, minAda)))
                .mint(AikenOwnedEvaluationTest.token(POLICY, heroId, 1))
                .output(at(heroId, datum, lovelace)).signer(new PubKeyHash(ALICE)).buildPlutusData();
    }

    /**
     * Boundary vectors for underInstance (DEAD): a hero or item made under an instance id of 31 or 33 bytes, with a
     * reference input holding that token at the state address and an open guild's datum. Both validators refuse.
     */
    @Test
    void recruitAndForge_underAnInstanceIdOfAnotherLength_areRefusedByBoth() {
        for (int len : new int[] {31, 33}) {
            byte[] x = AikenEvaluationOrderTest.fill(len, 0x1A);
            for (boolean hero : new boolean[] {true, false}) {
                PlutusData redeemer = hero ? PlutusData.constr(2, ref(SEED), b(x), ctx(ALICE, 0, 0))
                        : PlutusData.constr(3, ref(SEED), b(x), i(7), ctx(ALICE, 0, 0));
                PlutusData datum = hero ? hero(x, ALICE, 1) : item(x, ALICE, 7);
                PlutusData ctx = ScriptContextTestBuilder.minting(new PolicyId(POLICY)).redeemer(redeemer).validRange(window())
                        .input(new TxInInfo(SEED, new TxOut(wallet(ALICE), Value.lovelace(BigInteger.valueOf(20_000_000)),
                                new OutputDatum.NoOutputDatum(), Optional.empty())))
                        .referenceInput(new TxInInfo(A_REF, at(x, guild(true, 0, 1), minAda)))
                        .mint(AikenOwnedEvaluationTest.token(POLICY, heroId, 1))
                        .output(at(heroId, datum, minAda)).signer(new PubKeyHash(ALICE)).buildPlutusData();
                refused(ctx, null);
            }
        }
    }

    @Test
    void recruitAndForge_makeObjectsOfTheirType() {
        PlutusData recruit = PlutusData.constr(2, ref(SEED), b(GUILD_A), ctx(ALICE, 0, 0));
        same(create(2, recruit, hero(GUILD_A, ALICE, 1), minAda, guild(true, 0, 1)), true);
        refused(create(2, recruit, hero(GUILD_A, ALICE, 1), minAda, guild(false, 0, 1)), "the guild is closed");
        // A hero's creation with an item's Holding (the other tag).
        refused(create(2, recruit, item(GUILD_A, ALICE, 1), minAda, guild(true, 0, 1)), "createRecruit: datumOk");
        PlutusData forge = PlutusData.constr(3, ref(SEED), b(GUILD_A), i(7), ctx(ALICE, 0, 0));
        same(create(3, forge, item(GUILD_A, ALICE, 7), minAda, guild(true, 0, 1)), true);
        refused(create(3, PlutusData.constr(3, ref(SEED), b(GUILD_A), i(11), ctx(ALICE, 0, 0)), item(GUILD_A, ALICE, 11), minAda,
                guild(true, 0, 1)), "a new item has power 1 to 10");
    }

    // ------------------------------------------------------------------ owned actions on each type

    /** Calls: SetOpen 0, Admit 1, AdmitItem 2, LevelUp 3, Transfer 4, Enchant 5, Carry 6, Retire 7, Scrap 8. */
    static PlutusData spendObject(PlutusData call, PlutusData held, TxOut out, byte[] signer) {
        return ScriptContextTestBuilder.spending(OBJ_REF, held).redeemer(call).validRange(window())
                .input(new TxInInfo(OBJ_REF, at(heroId, held, minAda)))
                .output(out).signer(new PubKeyHash(signer)).buildPlutusData();
    }

    @Test
    void levelUpAndEnchant_runOnlyOnTheirType_andKeepTheirInvariants() {
        same(spendObject(PlutusData.constr(3), hero(GUILD_A, ALICE, 1), at(heroId, hero(GUILD_A, ALICE, 2), minAda), ALICE), true);
        refused(spendObject(PlutusData.constr(3), hero(GUILD_A, ALICE, 1), at(heroId, hero(GUILD_A, ALICE, 2), minAda), BOB),
                "LevelUp: signed_owner");
        // LevelUp on an item: its Holding's tag is not the hero's (I42), so the arm answers False.
        refused(spendObject(PlutusData.constr(3), item(GUILD_A, ALICE, 1), at(heroId, item(GUILD_A, ALICE, 1), minAda), ALICE), null);
        same(spendObject(PlutusData.constr(5, i(3)), item(GUILD_A, ALICE, 7), at(heroId, item(GUILD_A, ALICE, 10), minAda), ALICE), true);
        // The item's invariant (power at most 100) on the continuing item.
        refused(spendObject(PlutusData.constr(5, i(94)), item(GUILD_A, ALICE, 7), at(heroId, item(GUILD_A, ALICE, 101), minAda), ALICE),
                "Enchant: invariant_0");
        // Enchant on a hero.
        refused(spendObject(PlutusData.constr(5, i(3)), hero(GUILD_A, ALICE, 7), at(heroId, hero(GUILD_A, ALICE, 7), minAda), ALICE), null);
    }

    // ------------------------------------------------------------------ moves: transfer + admit, carry + admitItem

    /**
     * The hero (in guild A) moves to guild B, which admits it in the same transaction; the spend evaluated is the hero's
     * ({@code heroSide}) or guild B's.
     */
    static PlutusData move(boolean heroSide, PlutusData transfer, PlutusData admit, PlutusData heroIn, TxOut heroOut, PlutusData bIn,
                           TxOut bOut, boolean withSource) {
        var sb = (heroSide ? ScriptContextTestBuilder.spending(OBJ_REF, heroIn).redeemer(transfer)
                : ScriptContextTestBuilder.spending(B_REF, bIn).redeemer(admit)).validRange(window())
                .input(new TxInInfo(OBJ_REF, at(heroId, heroIn, minAda)))
                .input(new TxInInfo(B_REF, at(GUILD_B, bIn, minAda)))
                .output(heroOut).output(bOut).signer(new PubKeyHash(ALICE));
        if (heroSide) sb.redeemerEntry(new ScriptPurpose.Spending(B_REF), admit);
        else sb.redeemerEntry(new ScriptPurpose.Spending(OBJ_REF), transfer);
        if (withSource) sb.referenceInput(new TxInInfo(A_REF, at(GUILD_A, guild(true, 0, 1), minAda)));
        return sb.buildPlutusData();
    }

    static PlutusData transfer(byte[] into) {
        return PlutusData.constr(4, b(into), ctx(ALICE, 0, 0));
    }

    static PlutusData admit(byte[] object) {
        return PlutusData.constr(1, b(object), ctx(ALICE, 0, 0));
    }

    @Test
    void transfer_andAdmit_acceptTheSameMove() {
        PlutusData heroIn = hero(GUILD_A, ALICE, 3);
        TxOut heroOut = at(heroId, hero(GUILD_B, ALICE, 3), minAda);
        PlutusData bIn = guild(true, 0, 2);
        TxOut bOut = at(GUILD_B, guild(true, 1, 2), minAda);
        same(move(true, transfer(GUILD_B), admit(heroId), heroIn, heroOut, bIn, bOut, true), true);
        same(move(false, transfer(GUILD_B), admit(heroId), heroIn, heroOut, bIn, bOut, true), true);
        // The hero side: the continuing Holding names guild A, not the destination.
        refused(move(true, transfer(GUILD_B), admit(heroId), heroIn, at(heroId, hero(GUILD_A, ALICE, 3), minAda), bIn, bOut, true),
                "Transfer: continues");
        // Into its own guild (intoOk).
        refused(move(true, transfer(GUILD_A), admit(heroId), heroIn, at(heroId, hero(GUILD_A, ALICE, 3), minAda), bIn, bOut, true), null);
        // The destination admits another object: no admitting input (fails, untraced).
        refused(move(true, transfer(GUILD_B), admit(GUILD_A), heroIn, heroOut, bIn, bOut, true), null);
        // No source guild among the reference inputs (the hero's @Shared state).
        refused(move(true, transfer(GUILD_B), admit(heroId), heroIn, heroOut, bIn, bOut, false), null);
        // Level 1 may not move (the method's require); guild B refuses heroes under its level.
        refused(move(true, transfer(GUILD_B), admit(heroId), hero(GUILD_A, ALICE, 1), at(heroId, hero(GUILD_B, ALICE, 1), minAda), bIn,
                bOut, true), "a hero moves from level 2");
        refused(move(false, transfer(GUILD_B), admit(heroId), heroIn, heroOut, guild(true, 0, 5), at(GUILD_B, guild(true, 1, 5), minAda),
                true), "the hero's level is too low for this guild");
        // No redeemer for the other input in the context (the ledger always gives one): both fail on the lookup.
        var bare = ScriptContextTestBuilder.spending(OBJ_REF, heroIn).redeemer(transfer(GUILD_B)).validRange(window())
                .input(new TxInInfo(OBJ_REF, at(heroId, heroIn, minAda))).input(new TxInInfo(B_REF, at(GUILD_B, bIn, minAda)))
                .referenceInput(new TxInInfo(A_REF, at(GUILD_A, guild(true, 0, 1), minAda)))
                .output(heroOut).output(bOut).signer(new PubKeyHash(ALICE)).buildPlutusData();
        refused(bare, null);
        // An Admit naming the hero, but guild B spent with SetOpen (a constructor that admits nothing).
        refused(move(true, transfer(GUILD_B), PlutusData.constr(0, PlutusData.constr(1)), heroIn, heroOut, bIn, bOut, true), null);
        // Guild B's side: the hero is moved elsewhere (its transfer names guild A).
        refused(move(false, transfer(GUILD_A), admit(heroId), heroIn, heroOut, bIn, bOut, true), "Admit: arrives");
    }

    /**
     * #238 review r5: the move lookups (objects.admitted_by on the hero's side; arrives_here and arriving_value on the
     * destination's) and the @Shared state (objects.shared_state) read every input's resolved output, as JuLC's loops do: an
     * input with no output after the match, or before it, fails both.
     */
    @Test
    void moves_malformedInputs_beforeAndAfterTheMatch_sameVerdicts() {
        PlutusData heroIn = hero(GUILD_A, ALICE, 3);
        TxOut heroOut = at(heroId, hero(GUILD_B, ALICE, 3), minAda);
        PlutusData bIn = guild(true, 0, 2);
        TxOut bOut = at(GUILD_B, guild(true, 1, 2), minAda);
        for (boolean heroSide : new boolean[] {true, false}) {
            PlutusData ctx = move(heroSide, transfer(GUILD_B), admit(heroId), heroIn, heroOut, bIn, bOut, true);
            PlutusData odd = AikenKeyedEvaluationTest.oneField(ctx);
            for (int[] c : new int[][] {{0, -1}, {0, 0}, {1, -1}, {1, 0}}) {
                PlutusData probe = AikenKeyedEvaluationTest.insertInput(ctx, c[0], c[1], odd);
                // JuLC's verdict: guild B's side reads no reference input (no @Shared state there), so both accept that one.
                same(probe, AikenRawContextGate.evaluate(julc, probe).isSuccess());
            }
        }
    }

    // ------------------------------------------------------------------ D10: each check alone

    static final TxOutRef CSEED = new TxOutRef(new TxId(AikenEvaluationOrderTest.fill(32, 0x5D)), BigInteger.ZERO);

    static PlutusData ctxAt(byte[] caller, long received, long balance, boolean off) {
        return off ? AikenOwnedEvaluationTest.ctxOff(caller, received, balance) : ctx(caller, received, balance);
    }

    /** CreateInstance (Lifecycle 0): the seed, the minimum level, the ctx; the output and mint as given. */
    static PlutusData createInstance(boolean seeded, Value mint, TxOut out, byte[] signer, PlutusData minLevel, PlutusData ctx) {
        var sb = ScriptContextTestBuilder.minting(new PolicyId(POLICY)).redeemer(PlutusData.constr(0, ref(CSEED), minLevel, ctx)).validRange(window());
        if (seeded) {
            sb.input(new TxInInfo(CSEED, new TxOut(wallet(MASTER), Value.lovelace(BigInteger.valueOf(20_000_000)), new OutputDatum.NoOutputDatum(),
                    Optional.empty())));
        }
        if (mint != null) sb.mint(mint);
        if (out != null) sb.output(out);
        if (signer != null) sb.signer(new PubKeyHash(signer));
        return sb.buildPlutusData();
    }

    @Test
    void createInstance_andBurn_eachCheckAlone() {
        byte[] id = AikenMigrationEvaluationTest.instanceId(CSEED);
        Value one = AikenOwnedEvaluationTest.token(POLICY, id, 1);
        TxOut out = at(id, guild(true, 0, 2), minAda);
        PlutusData c = ctx(MASTER, 0, 0);
        same(createInstance(true, one, out, MASTER, i(2), c), true);
        refused(createInstance(false, one, out, MASTER, i(2), c), "create: seedSpent");
        refused(createInstance(true, one.merge(AikenOwnedEvaluationTest.token(POLICY, new byte[] {0x01}, 1)), out, MASTER, i(2), c), "create: mintOk");
        refused(createInstance(true, one, new TxOut(wallet(MASTER), out.value(), out.datum(), Optional.empty()), MASTER, i(2), c), "create: shapeOk");
        refused(createInstance(true, one, new TxOut(out.address(), out.value(), out.datum(),
                Optional.of(new org.julclang.ledger.ScriptHash(AikenEvaluationOrderTest.fill(28, 0x99)))), MASTER, i(2), c), "create: shapeOk");
        refused(createInstance(true, one, out, MASTER, i(2), ctxAt(MASTER, 0, 0, true)), "create: ctxOk");
        refused(createInstance(true, one, out, ALICE, i(2), c), "create: ctxOk");
        refused(createInstance(true, one, at(id, guild(true, 0, 3), minAda), MASTER, i(2), c), "create: datumOk");
        refused(createInstance(true, one, at(id, guild(true, 0, 2), minAda + 1), MASTER, i(2), c), "create: valueOk");
        // A minimum level whose state is over maxDatumBytes (160): datumFits alone.
        BigInteger huge = BigInteger.ONE.shiftLeft(8 * 200);
        TxOut big = at(id, PlutusData.constr(0, b(MASTER), PlutusData.constr(1), i(0), PlutusData.integer(huge)), minAda);
        refused(createInstance(true, one, big, MASTER, PlutusData.integer(huge), c), "create: datumOk");
        // The burn: only the instance's own tokens, burned.
        same(ScriptContextTestBuilder.minting(new PolicyId(POLICY)).redeemer(PlutusData.constr(1))
                .mint(AikenOwnedEvaluationTest.token(POLICY, id, -1)).buildPlutusData(), true);
        refused(ScriptContextTestBuilder.minting(new PolicyId(POLICY)).redeemer(PlutusData.constr(1))
                .mint(AikenOwnedEvaluationTest.token(POLICY, id, 1)).buildPlutusData(), null);
    }

    /** Recruit (2) or Forge (3) under guild A, every part editable. */
    static PlutusData make(PlutusData redeemer, boolean seeded, Value mint, TxOut out, byte[] signer) {
        var sb = ScriptContextTestBuilder.minting(new PolicyId(POLICY)).redeemer(redeemer).validRange(window())
                .referenceInput(new TxInInfo(A_REF, at(GUILD_A, guild(true, 0, 1), minAda)));
        if (seeded) {
            sb.input(new TxInInfo(SEED, new TxOut(wallet(ALICE), Value.lovelace(BigInteger.valueOf(20_000_000)), new OutputDatum.NoOutputDatum(),
                    Optional.empty())));
        }
        if (mint != null) sb.mint(mint);
        if (out != null) sb.output(out);
        if (signer != null) sb.signer(new PubKeyHash(signer));
        return sb.buildPlutusData();
    }

    @Test
    void recruitAndForge_eachCheckAlone() {
        Value one = AikenOwnedEvaluationTest.token(POLICY, heroId, 1);
        for (boolean hero : new boolean[] {true, false}) {
            String arm = hero ? "createRecruit" : "createForge";
            java.util.function.Function<PlutusData, PlutusData> r = cx -> hero ? PlutusData.constr(2, ref(SEED), b(GUILD_A), cx)
                    : PlutusData.constr(3, ref(SEED), b(GUILD_A), i(7), cx);
            PlutusData datum = hero ? hero(GUILD_A, ALICE, 1) : item(GUILD_A, ALICE, 7);
            PlutusData c = ctx(ALICE, 0, 0);
            TxOut out = at(heroId, datum, minAda);
            same(make(r.apply(c), true, one, out, ALICE), true);
            refused(make(r.apply(c), false, one, out, ALICE), arm + ": seedSpent");
            refused(make(r.apply(c), true, one.merge(AikenOwnedEvaluationTest.token(POLICY, new byte[] {0x02}, 1)), out, ALICE), arm + ": mintOk");
            refused(make(r.apply(c), true, one, new TxOut(wallet(ALICE), out.value(), out.datum(), Optional.empty()), ALICE), arm + ": shapeOk");
            refused(make(r.apply(c), true, one, out, BOB), arm + ": ctxOk");
            refused(make(r.apply(ctxAt(ALICE, 0, 0, true)), true, one, out, ALICE), arm + ": ctxOk");
            refused(make(r.apply(c), true, one, at(heroId, hero ? hero(GUILD_A, BOB, 1) : item(GUILD_A, BOB, 7), minAda), ALICE), arm + ": datumOk");
            refused(make(r.apply(c), true, one, at(heroId, datum, minAda + 1), ALICE), arm + ": valueOk");
        }
        // Forge's require bounds the power at 10, so the item's invariant (at most 100) holds whenever forge returns: the
        // boundary, 10 accepted and 11 refused by the require (DEAD-tautology, noSurvivingMutant).
        same(make(PlutusData.constr(3, ref(SEED), b(GUILD_A), i(10), ctx(ALICE, 0, 0)), true, one, at(heroId, item(GUILD_A, ALICE, 10), minAda),
                ALICE), true);
        refused(make(PlutusData.constr(3, ref(SEED), b(GUILD_A), i(11), ctx(ALICE, 0, 0)), true, one, at(heroId, item(GUILD_A, ALICE, 11), minAda),
                ALICE), "a new item has power 1 to 10");
    }

    /** Spends {@code held} (at OBJ_REF, the object token {@code heroId}, {@code in} lovelace) with {@code call}. */
    static PlutusData spendHeld(PlutusData call, PlutusData held, long in, List<TxOut> outs, byte[] signer, Value mint) {
        var sb = ScriptContextTestBuilder.spending(OBJ_REF, held).redeemer(call).validRange(window())
                .input(new TxInInfo(OBJ_REF, at(heroId, held, in)));
        for (TxOut o : outs) sb.output(o);
        if (signer != null) sb.signer(new PubKeyHash(signer));
        if (mint != null) sb.mint(mint);
        return sb.buildPlutusData();
    }

    /** Spends guild A's state (the instance, minAda) with {@code call}. */
    static PlutusData spendGuild(PlutusData call, PlutusData state, TxOut out, byte[] signer) {
        var sb = ScriptContextTestBuilder.spending(A_REF, state).redeemer(call).validRange(window())
                .input(new TxInInfo(A_REF, at(GUILD_A, state, minAda))).output(out);
        if (signer != null) sb.signer(new PubKeyHash(signer));
        return sb.buildPlutusData();
    }

    /**
     * ADR r12 (review r3 C20): a token of another kind where the right one was: the instance's token 29 bytes long under
     * SetOpen, the hero's 32 bytes long under LevelUp. Both refuse; each kind guard's mutant accepts (noSurvivingMutant).
     */
    @Test
    void aTokenOfAnotherKind_isRefusedByTheKindGuard() {
        PlutusData setOpen = spendGuild(PlutusData.constr(0, PlutusData.constr(0)), guild(true, 0, 1), at(GUILD_A, guild(false, 0, 1), minAda), MASTER);
        refused(AikenMutants.swap(setOpen, GUILD_A, AikenEvaluationOrderTest.fill(29, 0x4F)), null);
        PlutusData levelUp = spendObject(PlutusData.constr(3), hero(GUILD_A, ALICE, 1), at(heroId, hero(GUILD_A, ALICE, 2), minAda), ALICE);
        refused(AikenMutants.swap(levelUp, heroId, AikenEvaluationOrderTest.fill(32, 0x77)), null);
    }

    @Test
    void setOpen_levelUp_andEnchant_eachCheckAlone() {
        same(spendGuild(PlutusData.constr(0, PlutusData.constr(0)), guild(true, 0, 1), at(GUILD_A, guild(false, 0, 1), minAda), MASTER), true);
        refused(spendGuild(PlutusData.constr(0, PlutusData.constr(0)), guild(true, 0, 1), at(GUILD_A, guild(false, 0, 1), minAda), ALICE),
                "SetOpen: signed_master");
        refused(spendGuild(PlutusData.constr(0, PlutusData.constr(0)), guild(true, 0, 1), at(GUILD_A, guild(true, 0, 1), minAda), MASTER),
                "SetOpen: continues");
        // LevelUp: the continuing hero, and its invariant alone (a hero held at level -5 continues at -4).
        refused(spendHeld(PlutusData.constr(3), hero(GUILD_A, ALICE, 1), minAda, List.of(at(heroId, hero(GUILD_A, ALICE, 3), minAda)), ALICE, null),
                "LevelUp: continues");
        refused(spendHeld(PlutusData.constr(3), hero(GUILD_A, ALICE, -5), minAda, List.of(at(heroId, hero(GUILD_A, ALICE, -4), minAda)), ALICE, null),
                "LevelUp: invariant_0");
        // Enchant: the owner's signature and the continuing item.
        refused(spendHeld(PlutusData.constr(5, i(3)), item(GUILD_A, ALICE, 7), minAda, List.of(at(heroId, item(GUILD_A, ALICE, 10), minAda)), BOB, null),
                "Enchant: signed_owner");
        refused(spendHeld(PlutusData.constr(5, i(3)), item(GUILD_A, ALICE, 7), minAda, List.of(at(heroId, item(GUILD_A, ALICE, 9), minAda)), ALICE, null),
                "Enchant: continues");
    }

    /** The object (in guild A, {@code objIn}) moves to guild B (admitting it), every part editable. */
    static PlutusData moveWith(boolean objSide, PlutusData move, PlutusData admit, PlutusData objIn, TxOut objOut, byte[] bName, PlutusData bIn,
                               TxOut bOut, byte[] signer, boolean withSource) {
        var sb = (objSide ? ScriptContextTestBuilder.spending(OBJ_REF, objIn).redeemer(move)
                : ScriptContextTestBuilder.spending(B_REF, bIn).redeemer(admit)).validRange(window())
                .input(new TxInInfo(OBJ_REF, at(heroId, objIn, minAda)))
                .input(new TxInInfo(B_REF, at(bName, bIn, minAda)))
                .output(objOut).output(bOut).signer(new PubKeyHash(signer));
        if (objSide) sb.redeemerEntry(new ScriptPurpose.Spending(B_REF), admit);
        else sb.redeemerEntry(new ScriptPurpose.Spending(OBJ_REF), move);
        if (withSource) sb.referenceInput(new TxInInfo(A_REF, at(GUILD_A, guild(true, 0, 1), minAda)));
        return sb.buildPlutusData();
    }

    @Test
    void movesAndAdmits_eachCheckAlone() {
        PlutusData heroIn = hero(GUILD_A, ALICE, 3);
        TxOut heroOut = at(heroId, hero(GUILD_B, ALICE, 3), minAda);
        PlutusData bIn = guild(true, 0, 2);
        TxOut bOut = at(GUILD_B, guild(true, 1, 2), minAda);
        PlutusData tr = transfer(GUILD_B), ad = admit(heroId);
        same(moveWith(true, tr, ad, heroIn, heroOut, GUILD_B, bIn, bOut, ALICE, true), true);
        // A hero owned by BOB, moved by the caller ALICE (who signs): only signed_owner refuses.
        refused(moveWith(true, tr, ad, hero(GUILD_A, BOB, 3), at(heroId, hero(GUILD_B, BOB, 3), minAda), GUILD_B, bIn, bOut, ALICE, true),
                "Transfer: signed_owner");
        refused(moveWith(true, PlutusData.constr(4, b(GUILD_B), ctxAt(ALICE, 0, 0, true)), ad, heroIn, heroOut, GUILD_B, bIn, bOut, ALICE, true),
                "Transfer: ctxOk");
        // Into the hero's own guild, which admits it in the same transaction: only intoOk refuses.
        refused(moveWith(true, transfer(GUILD_A), ad, heroIn, at(heroId, hero(GUILD_A, ALICE, 3), minAda), GUILD_A, bIn,
                at(GUILD_A, guild(true, 1, 2), minAda), ALICE, true), "Transfer: intoOk");
        // Guild B's side: its ctx, and the continuing guild.
        refused(moveWith(false, tr, PlutusData.constr(1, b(heroId), ctxAt(ALICE, 0, 0, true)), heroIn, heroOut, GUILD_B, bIn, bOut, ALICE, true),
                "Admit: ctxOk");
        refused(moveWith(false, tr, ad, heroIn, heroOut, GUILD_B, bIn, at(GUILD_B, guild(true, 2, 2), minAda), ALICE, true), "Admit: continues");
        // Items: carry + admitItem.
        PlutusData itemIn = item(GUILD_A, ALICE, 7);
        TxOut itemOut = at(heroId, item(GUILD_B, ALICE, 7), minAda);
        TxOut bSame = at(GUILD_B, bIn, minAda);
        PlutusData carry = PlutusData.constr(6, b(GUILD_B), ctx(ALICE, 0, 0)), adItem = PlutusData.constr(2, b(heroId), ctx(ALICE, 0, 0));
        same(moveWith(true, carry, adItem, itemIn, itemOut, GUILD_B, bIn, bSame, ALICE, false), true);
        same(moveWith(false, carry, adItem, itemIn, itemOut, GUILD_B, bIn, bSame, ALICE, false), true);
        refused(moveWith(true, carry, adItem, item(GUILD_A, BOB, 7), at(heroId, item(GUILD_B, BOB, 7), minAda), GUILD_B, bIn, bSame, ALICE, false),
                "Carry: signed_owner");
        refused(moveWith(true, PlutusData.constr(6, b(GUILD_B), ctxAt(ALICE, 0, 0, true)), adItem, itemIn, itemOut, GUILD_B, bIn, bSame, ALICE, false),
                "Carry: ctxOk");
        refused(moveWith(true, PlutusData.constr(6, b(GUILD_A), ctx(ALICE, 0, 0)), adItem, itemIn, at(heroId, item(GUILD_A, ALICE, 7), minAda), GUILD_A,
                bIn, at(GUILD_A, bIn, minAda), ALICE, false), "Carry: intoOk");
        refused(moveWith(true, carry, adItem, itemIn, at(heroId, item(GUILD_A, ALICE, 7), minAda), GUILD_B, bIn, bSame, ALICE, false),
                "Carry: continues");
        // The item's invariant alone: an item held at power 150 carried unchanged.
        refused(moveWith(true, carry, adItem, item(GUILD_A, ALICE, 150), at(heroId, item(GUILD_B, ALICE, 150), minAda), GUILD_B, bIn, bSame, ALICE,
                false), "Carry: invariant_0");
        refused(moveWith(false, carry, PlutusData.constr(2, b(heroId), ctxAt(ALICE, 0, 0, true)), itemIn, itemOut, GUILD_B, bIn, bSame, ALICE, false),
                "AdmitItem: ctxOk");
        refused(moveWith(false, PlutusData.constr(6, b(GUILD_A), ctx(ALICE, 0, 0)), adItem, itemIn, itemOut, GUILD_B, bIn, bSame, ALICE, false),
                "AdmitItem: arrives");
        refused(moveWith(false, carry, adItem, itemIn, itemOut, GUILD_B, bIn, at(GUILD_B, guild(false, 0, 2), minAda), ALICE, false),
                "AdmitItem: continues");
        // Transfer's require (level 2 at least) keeps the hero's invariant (level above 0): the boundary, level 2 moves and
        // level 1 is refused by the require (DEAD-tautology, noSurvivingMutant).
        same(moveWith(true, tr, ad, hero(GUILD_A, ALICE, 2), at(heroId, hero(GUILD_B, ALICE, 2), minAda), GUILD_B, bIn, bOut, ALICE, true), true);
    }

    @Test
    void retireAndScrap_eachCheckAlone() {
        long in = minAda + 2_000_000;
        Value burn = AikenOwnedEvaluationTest.token(POLICY, heroId, -1);
        for (boolean hero : new boolean[] {true, false}) {
            String arm = hero ? "Retire" : "Scrap";
            int call = hero ? 7 : 8;
            PlutusData held = hero ? hero(GUILD_A, ALICE, 3) : item(GUILD_A, ALICE, 7);
            TxOut pay = new TxOut(wallet(ALICE), Value.lovelace(BigInteger.valueOf(in)), new OutputDatum.OutputDatumInline(ref(OBJ_REF)), Optional.empty());
            same(spendHeld(PlutusData.constr(call, ctx(ALICE, 0, in)), held, in, List.of(pay), ALICE, burn), true);
            refused(spendHeld(PlutusData.constr(call, ctx(BOB, 0, in)), held, in, List.of(pay), BOB, burn), arm + ": signed_owner");
            refused(spendHeld(PlutusData.constr(call, ctxAt(ALICE, 0, in, true)), held, in, List.of(pay), ALICE, burn), arm + ": ctxOk");
            refused(spendHeld(PlutusData.constr(call, ctx(ALICE, 0, in)), held, in, List.of(pay), ALICE, null), arm + ": burned");
            refused(spendHeld(PlutusData.constr(call, ctx(ALICE, 0, in)), held, in, List.of(), ALICE, burn), arm + ": paid");
            // Another balance in the ctx, paid in full: ctxOk and allocated both false, the rest true (allocated's group with
            // ctxOk, noSurvivingMutant).
            TxOut less = new TxOut(wallet(ALICE), Value.lovelace(BigInteger.valueOf(in - 1)), new OutputDatum.OutputDatumInline(ref(OBJ_REF)),
                    Optional.empty());
            refused(spendHeld(PlutusData.constr(call, ctx(ALICE, 0, in - 1)), held, in, List.of(less), ALICE, burn), arm + ": ctxOk");
            // The ctx's balance right, a lovelace short: paid alone (allocated's contract-code group, noSurvivingMutant).
            refused(spendHeld(PlutusData.constr(call, ctx(ALICE, 0, in)), held, in, List.of(less), ALICE, burn), arm + ": paid");
        }
    }
}
