package org.julclang.state.processor;

import org.julclang.core.PlutusData;
import org.julclang.core.Program;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Function;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Review R6 on #243 r2, the positions nobody had run through the composed validators:
 * <ul>
 *   <li>a sealed Holding with several owned types (Guild: {@code Holding_Hero}, {@code Holding_Item}), the object of LevelUp
 *   and of Enchant;</li>
 *   <li>a migrate's prior state (Heir adopting an Elder instance), at the validator level.</li>
 * </ul>
 * Every node of the datum is mutated ({@link AikenStateEvidenceRichTest#deep}). Each vector runs twice: with the honest
 * continuing output, and with the output the transition computes from the mutated datum where its fields can be read
 * (so only the validator's own reads can refuse). Whatever Aiken's validator accepts, JuLC's must accept, and some vector
 * the transition would accept is refused by the validator in each position.
 */
@org.junit.jupiter.api.extension.ExtendWith(AikenRawContextGate.Ran.class)
class AikenStateEvidenceSealedAndPriorTest {

    @BeforeAll
    static void build() throws Exception {
        AikenGuildEvaluationTest.build();
        AikenMigrationEvaluationTest.build();
    }

    record Position(String name, Program julc, Program aiken, PlutusData params, PlutusData honest,
                    Function<PlutusData, List<PlutusData>> contexts, Function<PlutusData, Boolean> readable) {}

    /** {@code d}'s field {@code k} if {@code d} is a constructor with it. */
    static PlutusData field(PlutusData d, int k) {
        return d instanceof PlutusData.ConstrData c && c.fields().size() > k ? c.fields().get(k) : null;
    }

    /** The Holding's object value with its field 1 (level or power) raised by {@code by}, or null if not readable that way. */
    static PlutusData raised(PlutusData holding, long by) {
        PlutusData v = field(holding, 1);
        if (!(v instanceof PlutusData.ConstrData vc) || vc.fields().size() < 2 || !(vc.fields().get(1) instanceof PlutusData.IntData n)) return null;
        PlutusData nv = AikenStateEvidence.with(vc, 1, PlutusData.integer(n.value().add(java.math.BigInteger.valueOf(by))));
        return AikenStateEvidence.with((PlutusData.ConstrData) holding, 1, nv);
    }

    static List<Position> positions() {
        var out = new ArrayList<Position>();
        byte[] id = AikenGuildEvaluationTest.heroId;
        long ada = AikenGuildEvaluationTest.minAda;
        PlutusData hero = AikenGuildEvaluationTest.hero(AikenGuildEvaluationTest.GUILD_A, AikenGuildEvaluationTest.ALICE, 1);
        out.add(new Position("Guild LevelUp: a sealed Holding_Hero", AikenGuildEvaluationTest.julc, AikenGuildEvaluationTest.aiken, null, hero,
                d -> {
                    var cs = new ArrayList<PlutusData>();
                    cs.add(AikenGuildEvaluationTest.spendObject(PlutusData.constr(3), d,
                            AikenGuildEvaluationTest.at(id, AikenGuildEvaluationTest.hero(AikenGuildEvaluationTest.GUILD_A, AikenGuildEvaluationTest.ALICE, 2), ada),
                            AikenGuildEvaluationTest.ALICE));
                    PlutusData next = raised(d, 1);
                    if (next != null) cs.add(AikenGuildEvaluationTest.spendObject(PlutusData.constr(3), d, AikenGuildEvaluationTest.at(id, next, ada),
                            AikenGuildEvaluationTest.ALICE));
                    return cs;
                }, d -> raised(d, 1) != null));
        PlutusData item = AikenGuildEvaluationTest.item(AikenGuildEvaluationTest.GUILD_A, AikenGuildEvaluationTest.ALICE, 7);
        out.add(new Position("Guild Enchant: a sealed Holding_Item", AikenGuildEvaluationTest.julc, AikenGuildEvaluationTest.aiken, null, item,
                d -> {
                    var cs = new ArrayList<PlutusData>();
                    cs.add(AikenGuildEvaluationTest.spendObject(PlutusData.constr(5, PlutusData.integer(3)), d,
                            AikenGuildEvaluationTest.at(id, AikenGuildEvaluationTest.item(AikenGuildEvaluationTest.GUILD_A, AikenGuildEvaluationTest.ALICE, 10), ada),
                            AikenGuildEvaluationTest.ALICE));
                    PlutusData next = raised(d, 3);
                    if (next != null) cs.add(AikenGuildEvaluationTest.spendObject(PlutusData.constr(5, PlutusData.integer(3)), d,
                            AikenGuildEvaluationTest.at(id, next, ada), AikenGuildEvaluationTest.ALICE));
                    return cs;
                }, d -> raised(d, 3) != null));
        byte[] admin = AikenMigrationEvaluationTest.ADMIN;
        PlutusData prior = AikenMigrationEvaluationTest.elderState(AikenMigrationEvaluationTest.HEIR, 3);
        long in = AikenMigrationEvaluationTest.IN;
        out.add(new Position("Heir Adopt: the prior (Elder) state", AikenMigrationEvaluationTest.heirJulc, AikenMigrationEvaluationTest.heirAiken,
                AikenMigrationEvaluationTest.heirParams(1), prior,
                d -> {
                    var cs = new ArrayList<PlutusData>();
                    PlutusData r = AikenMigrationEvaluationTest.adoptRedeemer(5, admin);
                    cs.add(AikenMigrationEvaluationTest.adopt(r, AikenMigrationEvaluationTest.prior(d), 1, -1,
                            AikenMigrationEvaluationTest.adopted(AikenMigrationEvaluationTest.heirState(admin, 3, 5), in), admin));
                    // The transition reads old.admin (field 0) and old.count (field 2).
                    if (field(d, 0) instanceof PlutusData.BytesData a && field(d, 2) instanceof PlutusData.IntData n) {
                        PlutusData next = PlutusData.constr(0, a, n, PlutusData.integer(5));
                        cs.add(AikenMigrationEvaluationTest.adopt(r, AikenMigrationEvaluationTest.prior(d), 1, -1,
                                AikenMigrationEvaluationTest.adopted(next, in), admin));
                    }
                    return cs;
                }, d -> field(d, 0) instanceof PlutusData.BytesData a && java.util.Arrays.equals(a.value(), admin) && field(d, 2) instanceof PlutusData.IntData));
        return out;
    }

    static boolean ok(Program p, PlutusData params, PlutusData ctx) {
        return (params == null ? AikenRawContextGate.evaluate(p, ctx) : AikenRawContextGate.evaluate(p, params, ctx)).isSuccess();
    }

    @Test
    void sealedHoldingsAndAPrior_illTypedAtEveryNode_areAcceptedByAikenOnlyWhereJulcAccepts() {
        var all = new ArrayList<String>();
        var rows = new ArrayList<String>();
        for (Position p : positions()) {
            for (PlutusData ctx : p.contexts().apply(p.honest())) {
                assertTrue(ok(p.julc(), p.params(), ctx) && ok(p.aiken(), p.params(), ctx), p.name() + ": the honest transaction");
            }
            Map<String, PlutusData> vs = new LinkedHashMap<>(AikenStateEvidenceRichTest.deep(p.honest()));
            int vectors = 0, bothRefuse = 0, aikenOnly = 0, bothAccept = 0, readableRefused = 0;
            for (var e : vs.entrySet()) {
                boolean readable = p.readable().apply(e.getValue());
                for (PlutusData ctx : p.contexts().apply(e.getValue())) {
                    vectors++;
                    boolean j = ok(p.julc(), p.params(), ctx), a = ok(p.aiken(), p.params(), ctx);
                    if (a && !j) all.add(p.name() + ", " + e.getKey() + " :: " + e.getValue());
                    else if (a) bothAccept++;
                    else if (j) aikenOnly++;
                    else bothRefuse++;
                    if (readable && !a) readableRefused++;
                }
            }
            rows.add("| " + p.name() + " | " + vectors + " | " + bothRefuse + " | " + aikenOnly + " | " + bothAccept + " |");
            // The validator's typed read refuses vectors whose fields the transition would read (the decode, not the logic).
            assertTrue(readableRefused > 0, p.name() + ": no readable vector refused");
        }
        System.out.println("[evidence] sealed Holdings and a prior: | position | vectors | both refuse | Aiken refuses only | both accept |\n"
                + String.join("\n", rows));
        assertEquals(List.of(), all);
    }
}
