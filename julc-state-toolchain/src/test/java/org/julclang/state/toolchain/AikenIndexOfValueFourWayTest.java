package org.julclang.state.toolchain;

import org.julclang.core.PlutusData;
import org.julclang.core.PlutusData.BytesData;
import org.julclang.core.PlutusData.ConstrData;
import org.julclang.core.PlutusData.IntData;
import org.julclang.core.PlutusData.ListData;
import org.julclang.core.PlutusData.MapData;
import org.julclang.core.PlutusData.Pair;
import org.julclang.state.dsl.v2.Interpreter.Rec;
import org.julclang.state.dsl.v2.Interpreter.Tx;
import org.julclang.state.dsl.v2.Interpreter.ValueV;
import org.julclang.vm.EvalResult;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.math.BigInteger;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.function.UnaryOperator;

import static org.julclang.state.toolchain.FourWay.b;
import static org.julclang.state.toolchain.FourWay.rec;
import static org.junit.jupiter.api.Assertions.*;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/**
 * ADR-0026 M4, the coordinator's decision 2 on M4b: std/list's indexOf over a type holding a Value, built on both backends,
 * with every leg agreeing. JuLC's indexOf__ helper compares each element by the Java lowering's equality, a Value field as
 * {@code ValueAdapter.same(fromWire(a), fromWire(b))}: any token order is the same value, and fromWire fails on a zero
 * quantity, a repeated token name, policies out of order or an empty token map. A naive Value equality ({@code ==} on the
 * data, the support library's {@code index_of}) would differ on each. The Aiken backend writes a helper that compares as
 * JuLC does ({@code j__index_of__lot}, {@code eq__lot}).
 * <p>
 * Two kinds of vectors. The typed ones run on the four legs and the Aiken leg ({@link GeneratedContracts#build}, as the
 * five-way fuzz test builds its programs): lots of values with token names of unequal length (stored in the wire's
 * order, shorter name first), found by the redeemer's lot, by a lot rebuilt in code (a value made in ledger order, then
 * held in its wire form), with repeats (the first index) and misses. The edited ones are contexts both validators accept,
 * with the probe's value (in the redeemer) or a stored element's value (in the spent and the continuing datum alike)
 * rewritten in each way where the two equalities differ; both validators must give the same verdict on each.
 */
class AikenIndexOfValueFourWayTest {

    static final String DIR = JscGen.PKG.replace('.', '/') + "/";
    static final byte[] OWNER = fill(0x0A), ANN = fill(0xA1), BEN = fill(0xB1);
    static final BigInteger T0 = BigInteger.valueOf(1_800_000_000_000L);
    static final String POLICY = "11".repeat(28), OTHER_POLICY = "22".repeat(28);
    static final HexFormat HEX = HexFormat.of();

    static final String CONTRACT = """
            jsc 1
            package org.julclang.state.fuzz

            import { indexOf } from "std/list"
            import { withoutLovelace } from "std/value"

            type Lot = { who: Key, v: Value }

            contract Lots {
              state { owner: Key, lots: List<Lot>, found: Int }

              init() {
                return { owner: caller, lots: [], found: -2 }
              }

              // Keeps the caller's tokens, as a lot.
              action add() payable {
                accept(withoutLovelace(funds.received))
                return { ...state, lots: [Lot { who: caller, v: withoutLovelace(funds.received) }, ...lots] }
              }

              // Finds the caller's tokens among the lots: a value made in ledger order, then held in its wire form.
              action find() payable {
                accept(withoutLovelace(funds.received))
                return { ...state, found: indexOf(lots, Lot { who: caller, v: withoutLovelace(funds.received) }) ?? -1 }
              }

              // Refused unless the caller's tokens are the lot at i.
              action claim(i: Int) payable {
                accept(withoutLovelace(funds.received))
                require(indexOf(lots, Lot { who: caller, v: withoutLovelace(funds.received) }) == Some(i), "not that lot")
                return { ...state, found: i }
              }

              // Finds a lot of lovelace only.
              action findAda(who: Key, n: Int) {
                return { ...state, found: indexOf(lots, Lot { who, v: Value.lovelace(n) }) ?? -1 }
              }
            }
            """;

    static byte[] fill(int b) {
        byte[] x = new byte[28];
        Arrays.fill(x, (byte) b);
        return x;
    }

    static Tx at(byte[] caller) {
        return FourWay.tx(caller, 0, 0, T0, T0.add(BigInteger.valueOf(120_000)));
    }

    /** A value of {policy: {name: quantity}} triples (hex), as the interpreters hold it. */
    static ValueV value(Object... triples) {
        var m = new TreeMap<String, TreeMap<String, BigInteger>>();
        for (int i = 0; i < triples.length; i += 3) {
            m.computeIfAbsent((String) triples[i], k -> new TreeMap<>()).put((String) triples[i + 1], BigInteger.valueOf((Integer) triples[i + 2]));
        }
        return new ValueV(m);
    }

    static Rec lot(byte[] who, ValueV v) {
        return rec("Lot", b(who), v);
    }

    static Rec state(List<Object> lots, long found) {
        return rec("State", b(OWNER), lots, BigInteger.valueOf(found));
    }

    // Token names of unequal length (01, 00ff): the wire's order (shorter first) is not the ledger's (bytewise).
    static final ValueV TWO = value(POLICY, "01", 1, POLICY, "00ff", 2);
    static final ValueV TWO_MORE = value(POLICY, "01", 1, POLICY, "00ff", 3);
    static final ValueV BOTH = value(POLICY, "01", 1, OTHER_POLICY, "02", 4);
    static final ValueV ADA = value("", "", 5);

    @ParameterizedTest(name = "traces={0}")
    @ValueSource(booleans = {false, true})
    void indexOfOverLotsHoldingValues_agreesOnEveryLeg_andOnEveryEditWhereTheEqualitiesDiffer(boolean traces) throws Exception {
        assumeTrue(AikenTestCompiler.find() != null, "no pinned Aiken compiler (a failure under joust.aiken.required)");
        Map<String, String> options = traces ? Map.of("joust.traces", "true") : Map.of();
        var files = new LinkedHashMap<String, String>();
        files.put(DIR + "Lots.jsc", CONTRACT);
        var plan = new JscGen.Plan("Lots", files, DIR + "Lots.jsc", null, List.of(), List.of("indexOf over a type holding a Value"),
                Map.of("init", "init", "add", "action", "find", "action", "claim", "action", "findAda", "action"));
        var built = GeneratedContracts.build(plan, JscGen.PKG, options);
        String program = built.aikenProgram();
        assertNotNull(program, "the Aiken gate admits indexOf over a type holding a Value");
        FourWay legs = built.legs();

        // Typed vectors, on every leg.
        List<Object> lots = List.of(lot(ANN, TWO), lot(BEN, ADA), lot(ANN, TWO), lot(BEN, BOTH));
        AikenLeg.record(legs);
        assertTrue(legs.check("init", null, List.of(), at(OWNER), OWNER).startsWith("ok:"));
        var outcomes = new LinkedHashMap<String, String>();
        Rec s = state(lots, -2);
        outcomes.put("add", legs.check("add", state(List.of(), -2), List.of(), legs.funds(at(ANN), TWO, ValueV.NONE), ANN));
        for (ValueV offer : List.of(TWO, BOTH, TWO_MORE, value(POLICY, "01", 1))) {
            for (byte[] who : List.of(ANN, BEN)) {
                outcomes.put("find " + offer + " by " + HEX.formatHex(who, 0, 1), legs.check("find", s, List.of(), legs.funds(at(who), offer, ValueV.NONE), who));
            }
        }
        for (long n : List.of(5L, 6L)) outcomes.put("findAda " + n, legs.check("findAda", s, List.of(b(BEN), BigInteger.valueOf(n)), at(BEN), BEN));
        outcomes.put("findAda empty", legs.check("findAda", state(List.of(), 0), List.of(b(BEN), BigInteger.valueOf(5)), at(BEN), BEN));
        for (var e : outcomes.entrySet()) assertTrue(e.getValue().startsWith("ok:"), e.getKey() + ": " + e.getValue());
        // By hand: the first equal lot (a repeat is not the one found), and the owner of the tokens is part of the lot.
        for (Object[] c : new Object[][]{{ANN, TWO, 0L, "ok"}, {ANN, TWO, 2L, "refused"}, {BEN, TWO, 0L, "refused"}, {BEN, BOTH, 3L, "ok"},
                {BEN, BOTH, 0L, "refused"}, {ANN, TWO_MORE, 0L, "refused"}}) {
            String r = legs.check("claim", s, List.of(BigInteger.valueOf((Long) c[2])), legs.funds(at((byte[]) c[0]), (ValueV) c[1], ValueV.NONE), (byte[]) c[0]);
            assertTrue(r.startsWith((String) c[3]), "claim " + c[2] + " with " + c[1] + ": " + r);
        }
        // #262 C310: every typed context's whole trace list equal on both validators.
        try {
            AikenActionlessFourWayTest.sameTraces("Lots", legs, AikenLeg.SEEN.get(legs));
        } finally {
            AikenLeg.SEEN.remove(legs);
        }

        // Edited vectors: an accepted find, a stored lot's value rewritten. The probe is the caller's offer, which the
        // validator checks against the transaction, so the edits are of the stored lots, in the spent and the continuing
        // datum alike: the matching lot (the first equal one, not its repeat), and a lot after the match.
        var edits = new LinkedHashMap<String, java.util.function.Supplier<PlutusData>>();
        for (Object[] m : new Object[][]{{ANN, TWO, "two names of one policy"}, {BEN, BOTH, "two policies"}}) {
            PlutusData accepted = accepted(legs, s, (byte[]) m[0], (ValueV) m[1]);
            MapData stored = wire((ValueV) m[1]);
            for (var v : variants(stored).entrySet()) {
                edits.put("the matching lot's value " + v.getKey() + " (" + m[2] + ")", () -> datums(accepted, x -> replacedFirst(x, stored, v.getValue())));
            }
            if (m[1] == TWO) {
                // A malformed value after the match is never compared (JuLC's indexOf__ stops at the first equal element).
                for (var v : variants(wire(BOTH)).entrySet()) {
                    edits.put("a later lot's value " + v.getKey(), () -> datums(accepted, x -> replaced(x, wire(BOTH), v.getValue())));
                }
            }
        }
        int equal = 0, accepted2 = 0;
        var problems = new ArrayList<String>();
        var verdicts = new LinkedHashMap<String, String>();
        for (var e : edits.entrySet()) {
            PlutusData edited = e.getValue().get();
            EvalResult[] r = AikenLeg.both(legs, edited);
            boolean j = r[0].isSuccess(), a = r[1].isSuccess();
            verdicts.put(e.getKey(), (j ? "accepted" : "refused") + (j == a ? "" : ", Aiken " + (a ? "accepts" : "refuses")));
            // #262 C310: the malformed edits compared by verdict and whole trace list.
            if (j == a && r[0].traces().equals(r[1].traces())) equal++;
            else problems.add(e.getKey() + ": JuLC " + (j ? "accepts" : "refuses") + " " + r[0].traces() + ", Aiken " + (a ? "accepts" : "refuses")
                    + " " + r[1].traces());
            if (j && a) accepted2++;
        }
        verdicts.forEach((k, v) -> System.out.println("[aiken indexOf] " + k + ": " + v));
        assertEquals(List.of(), problems, "equal verdicts and trace lists on every edit");
        assertTrue(edits.size() > 0, "edits ran");
        // By hand: any token order is the same value (found, so accepted); a zero quantity, a repeated name, policies out
        // of order or an empty token map in the matching lot fails fromWire (refused, as JuLC's same(fromWire, fromWire)
        // fails); after the match, the same are never compared (accepted). A naive equality differs on each.
        verdicts.forEach((k, v) -> {
            String expected = k.startsWith("a later lot's") || k.contains("in the ledger's token order") ? "accepted" : "refused";
            assertEquals(expected, v, k);
        });
        assertTrue(verdicts.keySet().stream().anyMatch(k -> k.startsWith("the matching lot's value with its policies out of order")), verdicts.toString());
        assertEquals(List.of(), AikenLeg.MISMATCHES, "the Aiken validator disagrees with the JuLC validator");
        int[] tally = AikenLeg.BY_PROGRAM.get(program);
        System.out.println("[aiken indexOf] " + program + ": " + tally[0] + " contexts on both validators (" + tally[1] + " accepted, "
                + tally[2] + " refused); " + edits.size() + " edited contexts, " + equal + " equal verdicts (" + accepted2 + " accepted by both)");
    }

    /** The context of an accepted find of {@code offer} by {@code who} on {@code s}, as the observer saw it. */
    static PlutusData accepted(FourWay legs, Rec s, byte[] who, ValueV offer) throws Exception {
        AikenLeg.record(legs);
        try {
            assertTrue(legs.check("find", s, List.of(), legs.funds(at(who), offer, ValueV.NONE), who).startsWith("ok:"));
            for (PlutusData c : AikenLeg.SEEN.get(legs)) {
                if (AikenLeg.both(legs, c)[0].isSuccess() && contains(field(c, 0), wire(offer))) return c;
            }
            throw new AssertionError("no accepted find of " + offer);
        } finally {
            AikenLeg.SEEN.remove(legs);
        }
    }

    // ------------------------------------------------------------------ data

    /** {@code v} as data in its wire form (each policy's names shorter first, then bytewise), written here from the rule. */
    static MapData wire(ValueV v) {
        var ps = new ArrayList<Pair>();
        v.entries().forEach((p, ts) -> {
            var names = new ArrayList<>(ts.keySet());
            names.sort(java.util.Comparator.comparingInt(String::length).thenComparing(java.util.Comparator.naturalOrder()));
            var es = new ArrayList<Pair>();
            for (String n : names) es.add(new Pair(new BytesData(HEX.parseHex(n)), new IntData(ts.get(n))));
            ps.add(new Pair(new BytesData(HEX.parseHex(p)), new MapData(es)));
        });
        return new MapData(ps);
    }

    /** The rewritings of a value's data where a naive equality and JuLC's differ. */
    static Map<String, PlutusData> variants(MapData v) {
        var out = new LinkedHashMap<String, PlutusData>();
        var first = v.entries().get(0);
        var tokens = ((MapData) first.value()).entries();
        if (tokens.size() > 1) {
            out.put("in the ledger's token order", withTokens(v, 0, tokens.reversed()));
        }
        var zero = new ArrayList<>(tokens);
        zero.add(new Pair(new BytesData(HEX.parseHex("ee")), new IntData(BigInteger.ZERO)));
        out.put("with a zero quantity", withTokens(v, 0, zero));
        var repeated = new ArrayList<>(tokens);
        repeated.add(tokens.get(0));
        out.put("with a repeated token name", withTokens(v, 0, repeated));
        if (v.entries().size() > 1) out.put("with its policies out of order", new MapData(v.entries().reversed()));
        var empty = new ArrayList<>(v.entries());
        empty.add(new Pair(new BytesData(HEX.parseHex("ff".repeat(28))), new MapData(List.of())));
        out.put("with an empty token map", new MapData(empty));
        return out;
    }

    static MapData withTokens(MapData v, int policy, List<Pair> tokens) {
        var ps = new ArrayList<>(v.entries());
        ps.set(policy, new Pair(ps.get(policy).key(), new MapData(tokens)));
        return new MapData(ps);
    }

    static PlutusData field(PlutusData d, int i) {
        return ((ConstrData) d).fields().get(i);
    }

    static PlutusData withField(PlutusData d, int i, PlutusData v) {
        var c = (ConstrData) d;
        var fs = new ArrayList<>(c.fields());
        fs.set(i, v);
        return new ConstrData(c.tag(), fs);
    }

    /** The script context with its redeemer (field 1) edited. */
    static PlutusData redeemer(PlutusData c, UnaryOperator<PlutusData> edit) {
        return withField(c, 1, edit.apply(field(c, 1)));
    }

    /** The script context with the inputs' and the outputs' data (TxInfo fields 0 and 2) edited alike. */
    static PlutusData datums(PlutusData c, UnaryOperator<PlutusData> edit) {
        PlutusData info = field(c, 0);
        info = withField(info, 0, edit.apply(field(info, 0)));
        info = withField(info, 2, edit.apply(field(info, 2)));
        return withField(c, 0, info);
    }

    static boolean contains(PlutusData d, PlutusData x) {
        if (d.equals(x)) return true;
        return switch (d) {
            case ConstrData c -> c.fields().stream().anyMatch(f -> contains(f, x));
            case ListData l -> l.items().stream().anyMatch(f -> contains(f, x));
            case MapData m -> m.entries().stream().anyMatch(p -> contains(p.key(), x) || contains(p.value(), x));
            default -> false;
        };
    }

    /** {@code d} with every occurrence of {@code from} replaced by {@code to}. */
    static PlutusData replaced(PlutusData d, PlutusData from, PlutusData to) {
        if (d.equals(from)) return to;
        return switch (d) {
            case ConstrData c -> new ConstrData(c.tag(), c.fields().stream().map(f -> replaced(f, from, to)).toList());
            case ListData l -> new ListData(l.items().stream().map(f -> replaced(f, from, to)).toList());
            case MapData m -> new MapData(m.entries().stream().map(p -> new Pair(replaced(p.key(), from, to), replaced(p.value(), from, to))).toList());
            default -> d;
        };
    }

    /** {@code d} with the first occurrence of {@code from} in each list replaced (the first lot holding it, not its repeat). */
    static PlutusData replacedFirst(PlutusData d, PlutusData from, PlutusData to) {
        return switch (d) {
            case ConstrData c -> new ConstrData(c.tag(), c.fields().stream().map(f -> replacedFirst(f, from, to)).toList());
            case ListData l -> {
                var items = new ArrayList<PlutusData>();
                boolean done = false;
                for (PlutusData x : l.items()) {
                    if (!done && contains(x, from) && x instanceof ConstrData lot && lot.fields().contains(from)) {
                        items.add(replaced(x, from, to));
                        done = true;
                    } else {
                        items.add(replacedFirst(x, from, to));
                    }
                }
                yield new ListData(items);
            }
            case MapData m -> new MapData(m.entries().stream().map(p -> new Pair(p.key(), replacedFirst(p.value(), from, to))).toList());
            default -> d;
        };
    }
}
