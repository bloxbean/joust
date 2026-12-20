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
import org.julclang.testkit.ValidatorTest;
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

    /** D10: every generated conjunct of Guild's validator is killed by a vector here, but the open ones (d10-pending.txt). */
    @AfterAll
    static void noSurvivingMutant() throws Exception {
        var dead = java.util.Set.of("mint:Recruit: builtin.length_of_bytearray(r__instance) == 32",
                "mint:Forge: builtin.length_of_bytearray(r__instance) == 32");
        var listed = new java.util.HashSet<>(AikenMutants.pending("guild"));
        listed.addAll(dead);
        AikenMutants.assertNoSurvivor(built, "Guild", true, AikenMutants.vectors(aiken), p -> true, listed);
        // underInstance is DEAD (pr-notes): its group, both checks removed and objects.shared_state made lenient on the id's
        // length (statement:mint:Recruit/Forge: objects.shared_state lenient), is killed by a verdict on a boundary vector.
        AikenMutants.assertGroupKilled(built, "Guild", true, AikenMutants.vectors(aiken), dead, AikenMutants::lenientSharedState);
    }

    @BeforeAll
    static void build() throws Exception {
        built = AikenBackendEndToEndTest.build("guild", true);
        assertTrue(built.result().success(), built.result().errors().toString());
        AikenBackendEndToEndTest.assertCheckParity(built, "Guild", true);
        aiken = AikenEvaluationOrderTest.load(built.result().out(), "t.aiken.GuildValidator");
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
        EvalResult j = ValidatorTest.evaluate(julc, ctx), a = ValidatorTest.evaluate(aiken, ctx);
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
                same(probe, ValidatorTest.evaluate(julc, probe).isSuccess());
            }
        }
    }
}
