package org.julclang.state.processor;

import org.julclang.core.PlutusData;
import org.julclang.core.Program;
import org.julclang.vm.EvalResult;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * M1 round 3's D4/D5 (m1c 30092353, through m2b dfaeb965) on every M3 arm.
 * <ul>
 *   <li>D4: the spend handler checks its datum argument's Option shape first, as JuLC's boundary does, and never decodes
 *   its field. The spend arms of every kind share the one handler: an instance of an M3 contract, an owned object
 *   (a {@code Holding}, and a sealed {@code Holding_T}), a keyed node (a continuing and a retiring one), and an intent
 *   (cancelled, and taken in a batch). Some of data that is not the arm's datum is accepted by both validators. Malformed
 *   options are refused by both.</li>
 *   <li>D5: a continuing or created output's reference script is read by its tag only (JuLC's
 *   {@code referenceScript().isEmpty()}), strictly where JuLC computes it as a local. This covers the owned
 *   continue, the keyed continue, retire and relink, the created node, the created object, and a migrate's new
 *   instance.</li>
 * </ul>
 * V20 (#238): a continuing or created output's inline datum field is read where JuLC's strict datumOk reads it.
 * Each vector checks equal verdicts and equal traces (traced builds).
 */
@org.junit.jupiter.api.extension.ExtendWith(AikenRawContextGate.Ran.class)
class AikenSpendBoundaryM3Test {

    @BeforeAll
    static void build() throws Exception {
        AikenOwnedEvaluationTest.build();
        AikenGuildEvaluationTest.build();
        AikenKeyedEvaluationTest.build();
        AikenBatchEvaluationTest.build();
        AikenMigrationEvaluationTest.build();
    }

    record Case(String name, Program julc, Program aiken, PlutusData params, PlutusData ctx, boolean spend, int output) {}

    static List<Case> cases() {
        var out = new ArrayList<Case>();
        {
            // Bank (owned objects): an instance call, and a deposit on a Holding.
            long ada = AikenOwnedEvaluationTest.minAda;
            byte[] inst = AikenOwnedEvaluationTest.INSTANCE, obj = AikenOwnedEvaluationTest.objectId;
            PlutusData state = AikenOwnedEvaluationTest.bankState(false, AikenOwnedEvaluationTest.LIMIT);
            out.add(new Case("Bank SetLimit (an instance of an M3 contract)", AikenOwnedEvaluationTest.julc, AikenOwnedEvaluationTest.aiken, null,
                    AikenOwnedEvaluationTest.instanceCall(PlutusData.constr(1, PlutusData.integer(7_000_000)), state,
                            AikenOwnedEvaluationTest.at(inst, AikenOwnedEvaluationTest.bankState(false, 7_000_000), ada), AikenOwnedEvaluationTest.ADMIN),
                    true, 0));
            long bal = AikenOwnedEvaluationTest.BAL, in = ada + bal;
            PlutusData held = AikenOwnedEvaluationTest.holding(inst, AikenOwnedEvaluationTest.account(AikenOwnedEvaluationTest.ALICE, bal));
            PlutusData call = PlutusData.constr(2, AikenOwnedEvaluationTest.ctx(AikenOwnedEvaluationTest.ALICE, 1_000_000, bal));
            out.add(new Case("Bank Deposit (a Holding)", AikenOwnedEvaluationTest.julc, AikenOwnedEvaluationTest.aiken, null,
                    AikenOwnedEvaluationTest.spendAccount(call, held, in, AikenOwnedEvaluationTest.at(obj,
                            AikenOwnedEvaluationTest.holding(inst, AikenOwnedEvaluationTest.account(AikenOwnedEvaluationTest.ALICE, bal + 1_000_000)),
                            in + 1_000_000), false, AikenOwnedEvaluationTest.ALICE, 0),
                    true, 0));
        }
        {
            // Guild (a sealed Holding of two owned types): LevelUp on a hero; a hero's creation.
            byte[] id = AikenGuildEvaluationTest.heroId, a = AikenGuildEvaluationTest.GUILD_A, alice = AikenGuildEvaluationTest.ALICE;
            long ada = AikenGuildEvaluationTest.minAda;
            out.add(new Case("Guild LevelUp (a sealed Holding_Hero)", AikenGuildEvaluationTest.julc, AikenGuildEvaluationTest.aiken, null,
                    AikenGuildEvaluationTest.spendObject(PlutusData.constr(3), AikenGuildEvaluationTest.hero(a, alice, 1),
                            AikenGuildEvaluationTest.at(id, AikenGuildEvaluationTest.hero(a, alice, 2), ada), alice),
                    true, 0));
            PlutusData recruit = PlutusData.constr(2, AikenOwnedEvaluationTest.ref(AikenGuildEvaluationTest.SEED), PlutusData.bytes(a),
                    AikenOwnedEvaluationTest.ctx(alice, 0, 0));
            out.add(new Case("Guild recruit (the created Holding_Hero)", AikenGuildEvaluationTest.julc, AikenGuildEvaluationTest.aiken, null,
                    AikenGuildEvaluationTest.create(2, recruit, AikenGuildEvaluationTest.hero(a, alice, 1), ada, AikenGuildEvaluationTest.guild(true, 0, 1)),
                    false, 0));
        }
        {
            // Registry (keyed objects): Change continues a ballot, Leave retires it, cast relinks the head and creates a node.
            long ada = AikenKeyedEvaluationTest.minAda;
            byte[] alice = AikenKeyedEvaluationTest.ALICE;
            var in = AikenKeyedEvaluationTest.ballotIn(ada + 2);
            PlutusData r = PlutusData.constr(AikenKeyedEvaluationTest.CHANGE, PlutusData.integer(7));
            var change = AikenKeyedEvaluationTest.nodeTx(in, r).with(t -> {
                t.outputs.add(AikenKeyedEvaluationTest.ballotOut(new byte[0], 0, alice, 7, ada + 2));
                t.signers.add(alice);
            });
            out.add(new Case("Registry Change (a keyed node continues)", AikenKeyedEvaluationTest.julc, AikenKeyedEvaluationTest.aiken, null,
                    AikenKeyedEvaluationTest.spend(change, in, r), true, 0));
            var lin = AikenKeyedEvaluationTest.ballotIn(ada + 1_000_000);
            PlutusData lr = PlutusData.constr(AikenKeyedEvaluationTest.LEAVE, AikenKeyedEvaluationTest.ctx(alice, 0, 1_000_000));
            byte[] tok = AikenKeyedEvaluationTest.keyId(AikenKeyedEvaluationTest.INSTANCE, AikenKeyedEvaluationTest.T_BALLOT, alice);
            var leave = AikenKeyedEvaluationTest.nodeTx(lin, lr).with(t -> {
                t.outputs.add(AikenKeyedEvaluationTest.at(tok, AikenKeyedEvaluationTest.retired(AikenKeyedEvaluationTest.B_RETIRED, new byte[0], 0, alice), ada));
                t.outputs.add(AikenKeyedEvaluationTest.payout(alice, 1_000_000, AikenKeyedEvaluationTest.NODE));
                t.signers.add(alice);
            });
            out.add(new Case("Registry Leave (a keyed node retires)", AikenKeyedEvaluationTest.julc, AikenKeyedEvaluationTest.aiken, null,
                    AikenKeyedEvaluationTest.spend(leave, lin, lr), true, 0));
            PlutusData cast = AikenKeyedEvaluationTest.castTx().minting(AikenKeyedEvaluationTest.castOk());
            out.add(new Case("Registry cast (the relinked head)", AikenKeyedEvaluationTest.julc, AikenKeyedEvaluationTest.aiken, null, cast, false, 0));
            out.add(new Case("Registry cast (the created node)", AikenKeyedEvaluationTest.julc, AikenKeyedEvaluationTest.aiken, null, cast, false, 1));
            PlutusData made = AikenKeyedEvaluationTest.createTx().minting(AikenKeyedEvaluationTest.create());
            out.add(new Case("Registry create (the created Ballot head)", AikenKeyedEvaluationTest.julc, AikenKeyedEvaluationTest.aiken, null, made,
                    false, 1));
            out.add(new Case("Registry create (the created Entry head)", AikenKeyedEvaluationTest.julc, AikenKeyedEvaluationTest.aiken, null, made,
                    false, 2));
        }
        {
            // Pool (batched intents): an intent cancelled by its owner, and one taken in a batch.
            var it = AikenBatchEvaluationTest.donation(0, 1_500_000);
            out.add(new Case("Pool CancelIntent (an intent)", AikenBatchEvaluationTest.julc, AikenBatchEvaluationTest.aiken, null,
                    AikenBatchEvaluationTest.cancel(it, AikenBatchEvaluationTest.BOB, -1), true, -1));
            PlutusData batch = PlutusData.constr(AikenBatchEvaluationTest.BATCH, PlutusData.integer(AikenBatchEvaluationTest.FROM),
                    PlutusData.integer(AikenBatchEvaluationTest.TO));
            out.add(new Case("Pool InBatch (an intent)", AikenBatchEvaluationTest.julc, AikenBatchEvaluationTest.aiken, null,
                    AikenBatchEvaluationTest.inBatch(it, batch, true), true, -1));
        }
        {
            // Heir adopts an Elder instance: the new instance's output.
            byte[] admin = AikenMigrationEvaluationTest.ADMIN;
            out.add(new Case("Heir adopt (the migrated instance)", AikenMigrationEvaluationTest.heirJulc, AikenMigrationEvaluationTest.heirAiken,
                    AikenMigrationEvaluationTest.heirParams(1),
                    AikenMigrationEvaluationTest.adopt(AikenMigrationEvaluationTest.adoptRedeemer(5, admin),
                            AikenMigrationEvaluationTest.prior(AikenMigrationEvaluationTest.elderState(AikenMigrationEvaluationTest.HEIR, 3)), 1, -1,
                            AikenMigrationEvaluationTest.adopted(AikenMigrationEvaluationTest.heirState(admin, 3, 5), AikenMigrationEvaluationTest.IN), admin),
                    false, 0));
        }
        return out;
    }

    static EvalResult eval(Program p, PlutusData params, PlutusData ctx) {
        return params == null ? AikenRawContextGate.evaluate(p, ctx) : AikenRawContextGate.evaluate(p, params, ctx);
    }

    /** Both verdicts equal {@code accepted}, and the traces are equal. */
    static void same(Case c, String what, PlutusData ctx, Boolean accepted, List<String> problems) {
        EvalResult j = eval(c.julc(), c.params(), ctx), a = eval(c.aiken(), c.params(), ctx);
        AikenMutants.record(c.aiken(), c.params(), ctx);
        if (j.isSuccess() != a.isSuccess() || !j.traces().equals(a.traces()) || (accepted != null && accepted != j.isSuccess())) {
            problems.add(c.name() + ", " + what + ": JuLC " + j.isSuccess() + " " + j.traces() + " / Aiken " + a.isSuccess() + " " + a.traces()
                    + (accepted == null ? "" : " (expected " + accepted + ")"));
        }
    }

    static PlutusData.ConstrData constr(PlutusData d) {
        return (PlutusData.ConstrData) d;
    }

    /** {@code ctx} with the spending script info's datum argument (field 1) replaced. */
    static PlutusData withDatumArgument(PlutusData ctx, PlutusData datum) {
        var info = constr(constr(ctx).fields().get(2));
        return AikenStateEvidence.with(ctx, 2, AikenStateEvidence.with(info, 1, datum));
    }

    /** The spending script info's datum argument. */
    static PlutusData datumArgument(PlutusData ctx) {
        return constr(constr(constr(ctx).fields().get(2))).fields().get(1);
    }

    /** {@code ctx} with output {@code index}'s reference-script field (3) replaced (raw). */
    static PlutusData withOutputRefScript(PlutusData ctx, int index, PlutusData replacement) {
        return withOutputField(ctx, index, 3, replacement);
    }

    /** {@code ctx} with field {@code field} of output {@code index} replaced (raw: 0 address, 1 value, 2 datum, 3 script). */
    static PlutusData withOutputField(PlutusData ctx, int index, int field, PlutusData replacement) {
        var info = constr(constr(ctx).fields().get(0));
        var outputs = new ArrayList<>(((PlutusData.ListData) info.fields().get(2)).items());
        outputs.set(index, AikenStateEvidence.with(outputs.get(index), field, replacement));
        return AikenStateEvidence.with(ctx, 0, AikenStateEvidence.with(info, 2, PlutusData.list(outputs.toArray(PlutusData[]::new))));
    }

    /** Output {@code index}'s field {@code field} (raw). */
    static PlutusData outputField(PlutusData ctx, int index, int field) {
        var info = constr(constr(ctx).fields().get(0));
        return constr(((PlutusData.ListData) info.fields().get(2)).items().get(index)).fields().get(field);
    }

    static final PlutusData I7 = PlutusData.integer(7);

    @Test
    void theDatumArgument_isCheckedAsJulcsBoundaryChecksIt_onEveryM3SpendKind() {
        var problems = new ArrayList<String>();
        var refused = List.of(I7, PlutusData.constr(0), PlutusData.constr(1, I7), PlutusData.constr(2), PlutusData.constr(0, I7, I7),
                PlutusData.bytes(new byte[0]));
        int kinds = 0;
        for (Case c : cases()) {
            if (!c.spend()) continue;
            kinds++;
            same(c, "honest", c.ctx(), true, problems);
            PlutusData own = datumArgument(c.ctx());
            assertTrue(own instanceof PlutusData.ConstrData o && o.tag() == 0 && o.fields().size() == 1, c.name() + ": Some(datum) " + own);
            // Some(data that is not this arm's datum): the field is never decoded; the arm reads its own input's datum.
            var accepted = List.of(PlutusData.constr(0, I7), PlutusData.constr(1),
                    PlutusData.constr(0, PlutusData.constr(5, PlutusData.bytes(new byte[] {1, 2}))), own);
            for (PlutusData d : accepted) same(c, "datum argument " + d, withDatumArgument(c.ctx(), d), true, problems);
            for (PlutusData d : refused) same(c, "datum argument " + d, withDatumArgument(c.ctx(), d), false, problems);
        }
        assertEquals(List.of(), problems);
        assertEquals(7, kinds);
    }

    @Test
    void theReferenceScript_isReadByItsTagOnly_onEveryM3OutputCheck() {
        var problems = new ArrayList<String>();
        int checked = 0;
        for (Case c : cases()) {
            if (c.output() < 0) continue;
            checked++;
            same(c, "honest", c.ctx(), true, problems);
            // None with a field: JuLC reads the tag only, so both accept.
            same(c, "None with a field", withOutputRefScript(c.ctx(), c.output(), PlutusData.constr(1, PlutusData.integer(9))), true, problems);
            // Not a constructor (fails, untraced, on both), Some, another tag.
            same(c, "an Int", withOutputRefScript(c.ctx(), c.output(), PlutusData.integer(3)), false, problems);
            same(c, "bytes", withOutputRefScript(c.ctx(), c.output(), PlutusData.bytes(new byte[0])), false, problems);
            same(c, "Some", withOutputRefScript(c.ctx(), c.output(), PlutusData.constr(0, PlutusData.bytes(new byte[28]))), false, problems);
            same(c, "tag 2", withOutputRefScript(c.ctx(), c.output(), PlutusData.constr(2)), false, problems);
        }
        assertEquals(List.of(), problems);
        assertEquals(11, checked);
    }

    /**
     * Review V20 on #238 (Fable): JuLC's datumOk is a strict local that reads the continuing (or created) output's inline
     * datum field ({@code getInlineDatum}) whatever the other checks answer, so an InlineDatum constructor without its
     * field fails there even when the address, the reference script or the value is wrong too. The Aiken twins force the
     * field right after their {@code expect InlineDatum(..)} ({@code instance.continues}, {@code keyed.relinked},
     * {@code keyed.head_created}) or compare it in a forced conjunct (the object create, the keyed continue and retire,
     * the created node, the adopted instance). Crossed rows: the missing field alone and with each earlier check failing.
     */
    @Test
    void theInlineDatumField_isReadWhereJulcReadsIt_onEveryM3OutputCheck() {
        var problems = new ArrayList<String>();
        PlutusData wallet = PlutusData.constr(0, PlutusData.constr(0, PlutusData.bytes(new byte[28])), PlutusData.constr(1));
        PlutusData some = PlutusData.constr(0, PlutusData.bytes(new byte[28]));
        PlutusData noField = PlutusData.constr(2);
        int checked = 0;
        for (Case c : cases()) {
            if (c.output() < 0) continue;
            checked++;
            int o = c.output();
            PlutusData honest = outputField(c.ctx(), o, 2);
            assertTrue(honest instanceof PlutusData.ConstrData d && d.tag() == 2 && d.fields().size() == 1, c.name() + ": inline " + honest);
            PlutusData bare = withOutputField(c.ctx(), o, 2, noField);
            same(c, "InlineDatum without its field", bare, false, problems);
            same(c, "InlineDatum without its field, at a wallet address", withOutputField(bare, o, 0, wallet), false, problems);
            same(c, "InlineDatum without its field, with a reference script", withOutputField(bare, o, 3, some), false, problems);
            same(c, "InlineDatum without its field, the value without its lovelace", withOutputField(bare, o, 1, PlutusData.map()),
                    false, problems);
            same(c, "InlineDatum of another state (an Int), at a wallet address",
                    withOutputField(withOutputField(c.ctx(), o, 2, PlutusData.constr(2, I7)), o, 0, wallet), false, problems);
            // JuLC reads field 0 only: a second field is never read.
            same(c, "InlineDatum with a second field", withOutputField(c.ctx(), o, 2, PlutusData.constr(2,
                    constr(honest).fields().get(0), I7)), null, problems);
            same(c, "a datum hash, at a wallet address", withOutputField(withOutputField(c.ctx(), o, 2, PlutusData.constr(1,
                    PlutusData.bytes(new byte[32]))), o, 0, wallet), false, problems);
            same(c, "no datum, with a reference script", withOutputField(withOutputField(c.ctx(), o, 2, PlutusData.constr(0)), o, 3, some),
                    false, problems);
        }
        assertEquals(List.of(), problems);
        assertEquals(11, checked);
    }
}
