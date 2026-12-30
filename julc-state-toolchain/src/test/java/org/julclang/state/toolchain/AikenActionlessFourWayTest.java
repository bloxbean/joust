package org.julclang.state.toolchain;

import org.julclang.core.PlutusData;
import org.julclang.core.PlutusData.BytesData;
import org.julclang.core.PlutusData.ConstrData;
import org.julclang.core.PlutusData.IntData;
import org.julclang.core.PlutusData.ListData;
import org.julclang.core.PlutusData.MapData;
import org.julclang.core.PlutusData.Pair;
import org.julclang.state.dsl.v2.Interpreter.Bytes;
import org.julclang.state.dsl.v2.Interpreter.InstV;
import org.julclang.state.dsl.v2.Interpreter.Rec;
import org.julclang.state.dsl.v2.Interpreter.Tx;
import org.julclang.vm.EvalResult;
import org.junit.jupiter.api.Test;

import java.math.BigInteger;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.julclang.state.toolchain.FourWay.rec;
import static org.junit.jupiter.api.Assertions.*;

/**
 * ADR-0026 r28 (M4b, the coordinator's decision on item 7): a contract with an init and views but no action or destroy
 * builds on both backends, and its two validators agree, in the default and the traced build.
 * <p>
 * JuLC's validator for it has no SPEND entrypoint ({@code ValidatorGenerator.spendSection} writes none without a call),
 * so its multi-validator dispatch fails a spend at the script info's tag with its fallback {@code Error}: untraced in both
 * builds, before the datum, the redeemer, the own input or its token is read. The Aiken validator's spend handler mirrors
 * it ({@code fail}, reading nothing). The vectors: the init (the mint handler, accepted and refused), then spends of the
 * instance the init made with a well-typed state datum, malformed datums (a wrong shape in the datum argument and the
 * inline datum, no datum argument), wrong token kinds (no instance token, an object's 0x4F token) and two redeemers.
 * Every verdict and every trace list is equal; every spend is refused, with no trace. The contract is also the
 * {@code reads} target of another ({@code Glance}), whose validators read its state from a reference input.
 */
class AikenActionlessFourWayTest {

    static final String DIR = JscGen.PKG.replace('.', '/') + "/";
    static final byte[] OWNER = fill(0x0A), ANN = fill(0xA1), EVE = fill(0xEE);
    static final byte[] STILL_POLICY = fill(0x5C), STILL_ID = bytes(32, 0x5D);
    static final BigInteger T0 = BigInteger.valueOf(1_800_000_000_000L);

    static final String STILL = """
            jsc 1
            package org.julclang.state.fuzz

            // An init and views, no action or destroy (ADR-0026 r28, item 7).
            contract Still {
              state { owner: Key, n: Int }

              init(n: Int) {
                require(n >= 0, "a count of at least 0")
                return { owner: caller, n }
              }

              view value(): Int = n

              view ownedBy(k: Key): Bool = owner == k
            }
            """;

    static final String GLANCE = """
            jsc 1
            package org.julclang.state.fuzz

            import contract { Still } from "./Still.jsc"

            // Reads a contract without actions (ADR-0026 r28, item 7): its state from a reference input.
            contract Glance {
              params { still: Instance<Still> }
              state { host: Key, seen: Int }

              init() {
                return { host: caller, seen: 0 }
              }

              action look(s: reads params.still) open {
                require(s.n > 0, "a positive count")
                return { ...state, seen: s.n }
              }

              destroy close() only host {
                pay(host, balance)
              }
            }
            """;

    static byte[] fill(int b) {
        return bytes(28, b);
    }

    static byte[] bytes(int n, int b) {
        byte[] x = new byte[n];
        Arrays.fill(x, (byte) b);
        return x;
    }

    static Tx at(byte[] caller) {
        return FourWay.tx(caller, 0, 0, T0, T0.add(BigInteger.valueOf(120_000)));
    }

    static Map<String, String> files() {
        var files = new LinkedHashMap<String, String>();
        files.put(DIR + "Still.jsc", STILL);
        files.put(DIR + "Glance.jsc", GLANCE);
        return files;
    }

    @Test
    void default_build() throws Exception {
        run(Map.of());
    }

    @Test
    void traced_build() throws Exception {
        run(Map.of("joust.traces", "true"));
    }

    void run(Map<String, String> options) throws Exception {
        String build = options.isEmpty() ? "default" : "traced";
        var still = GeneratedContracts.build(new JscGen.Plan("Still", files(), DIR + "Still.jsc", null, List.of(),
                List.of("init and views only"), Map.of("init", "init", "value", "view", "ownedBy", "view")), JscGen.PKG, options);
        var glance = GeneratedContracts.build(new JscGen.Plan("Glance", files(), DIR + "Glance.jsc",
                rec("Config", new InstV(Bytes.of(STILL_POLICY), Bytes.of(STILL_ID))), List.of(), List.of("reads a contract without actions"),
                Map.of("init", "init", "look", "action", "close", "destroy")), JscGen.PKG, options);
        if (AikenTestCompiler.find() == null) return;   // no pinned compiler, not required: the four legs only
        assertNotNull(still.aikenProgram(), "the Aiken backend builds Still and its leg is attached");
        assertNotNull(glance.aikenProgram(), "the Aiken backend builds Glance and its leg is attached");

        // The init (the mint handler) on every leg; the accepted one's context kept for the spends.
        FourWay legs = still.legs();
        var traced = new ArrayList<String>();
        AikenLeg.record(legs);
        PlutusData minted;
        try {
            assertTrue(legs.check("init", null, List.of(BigInteger.valueOf(5)), at(OWNER), OWNER).startsWith("ok:"));
            assertEquals("refused", legs.check("init", null, List.of(BigInteger.valueOf(-1)), at(OWNER), OWNER, rec("State", Bytes.of(OWNER),
                    BigInteger.valueOf(-1))));
            minted = AikenLeg.SEEN.get(legs).stream().filter(c -> AikenLeg.both(legs, c)[0].isSuccess()).findFirst()
                    .orElseThrow(() -> new AssertionError("no accepted init"));
            traced.addAll(sameTraces("Still", legs, AikenLeg.SEEN.get(legs)));
        } finally {
            AikenLeg.SEEN.remove(legs);
        }

        // Spends of the instance the init made.
        TxOutAt instance = instanceOutput(minted, legs.harness.policy());
        PlutusData state = inlineDatum(instance.out());
        var vectors = new LinkedHashMap<String, PlutusData>();
        PlutusData unit = new ConstrData(0, List.of()), zero = new IntData(BigInteger.ZERO);
        for (PlutusData redeemer : List.of(unit, zero)) {
            String r = redeemer == unit ? " (redeemer Constr 0 [])" : " (redeemer 0)";
            vectors.put("well-typed datum" + r, spend(minted, instance.out(), some(state), redeemer));
        }
        PlutusData seven = new IntData(BigInteger.valueOf(7)), shortState = new ConstrData(0, List.of(new BytesData(OWNER)));
        vectors.put("malformed datum: an Int", spend(minted, withDatum(instance.out(), seven), some(seven), unit));
        vectors.put("malformed datum: a state of one field", spend(minted, withDatum(instance.out(), shortState), some(shortState), unit));
        vectors.put("malformed datum: another constructor", spend(minted, withDatum(instance.out(), new ConstrData(3, List.of())),
                some(new ConstrData(3, List.of())), unit));
        vectors.put("no datum argument", spend(minted, instance.out(), new ConstrData(1, List.of()), unit));
        // The datum argument with no Option's shape: edited after the retargeting (which refuses to read it).
        var afterRetarget = new LinkedHashMap<String, java.util.function.UnaryOperator<PlutusData>>();
        for (PlutusData bad : List.of(new ConstrData(5, List.of(state)), new ConstrData(0, List.of()), new ConstrData(1, List.of(state)), seven)) {
            String k = "malformed datum argument: " + bad.getClass().getSimpleName() + (bad instanceof ConstrData c ? " " + c.tag() + "/"
                    + c.fields().size() : "");
            vectors.put(k, spend(minted, instance.out(), some(state), unit));
            afterRetarget.put(k, c -> withField(c, 2, withField(field(c, 2), 1, bad)));
        }
        vectors.put("wrong token kind: no instance token", spend(minted, withTokens(instance.out(), legs.harness.policy(), List.of()),
                some(state), unit));
        byte[] objectName = bytes(29, 0x4F);
        vectors.put("wrong token kind: an object's 0x4F token", spend(minted, withTokens(instance.out(), legs.harness.policy(),
                List.of(new Pair(new BytesData(objectName), new IntData(BigInteger.ONE)))), some(state), unit));
        var problems = new ArrayList<String>();
        for (var e : vectors.entrySet()) {
            var edit = afterRetarget.get(e.getKey());
            EvalResult[] r = edit == null ? AikenLeg.both(legs, e.getValue()) : AikenLeg.both(legs, e.getValue(), edit);
            if (r[0].isSuccess() || r[1].isSuccess()) {
                problems.add(e.getKey() + ": JuLC " + (r[0].isSuccess() ? "accepts" : "refuses") + ", Aiken " + (r[1].isSuccess() ? "accepts" : "refuses"));
            }
            if (!r[0].traces().equals(r[1].traces())) problems.add(e.getKey() + ": JuLC traces " + r[0].traces() + ", Aiken traces " + r[1].traces());
            if (!r[0].traces().isEmpty()) problems.add(e.getKey() + ": JuLC traces " + r[0].traces() + " (its dispatch fails untraced)");
        }
        assertEquals(List.of(), problems, "every spend refused by both, untraced on both (" + build + " build)");

        // The reader: Still's state from a reference input, on every leg.
        FourWay reader = glance.legs();
        Rec seen = rec("State", Bytes.of(ANN), BigInteger.ZERO);
        var outcomes = new ArrayList<String>();
        AikenLeg.record(reader);
        try {
        outcomes.add(reader.check("init", null, List.of(), at(ANN), ANN));
        for (long n : List.of(0L, 3L, 9L)) {
            outcomes.add(reader.check("look", seen, List.of(), at(EVE).withReads(Map.of("still", rec("Still.State", Bytes.of(OWNER),
                    BigInteger.valueOf(n)))), null));
        }
        outcomes.add(reader.check("close", seen, List.of(), FourWay.tx(ANN, 0, 2_000_000, T0, T0.add(BigInteger.valueOf(120_000))), ANN));
        outcomes.add(reader.check("close", seen, List.of(), FourWay.tx(EVE, 0, 2_000_000, T0, T0.add(BigInteger.valueOf(120_000))), EVE));
            traced.addAll(sameTraces("Glance", reader, AikenLeg.SEEN.get(reader)));
        } finally {
            AikenLeg.SEEN.remove(reader);
        }
        // Both builds trace a require's message; only the traced build traces the generated checks' keys (Close: signed_host).
        assertTrue(traced.contains("Still [a count of at least 0]") && traced.contains("Glance [a positive count]"), traced.toString());
        assertEquals(!options.isEmpty(), traced.contains("Glance [Close: signed_host]"), traced.toString());
        assertTrue(outcomes.get(0).startsWith("ok:") && outcomes.get(1).equals("refused") && outcomes.get(2).startsWith("ok:")
                && outcomes.get(3).startsWith("ok:") && outcomes.get(4).startsWith("ok:") && outcomes.get(5).equals("refused"), outcomes.toString());

        assertEquals(List.of(), AikenLeg.MISMATCHES, "the Aiken validator disagrees with the JuLC validator");
        for (var b : List.of(still, glance)) {
            int[] tally = AikenLeg.BY_PROGRAM.get(b.aikenProgram());
            assertNotNull(tally, "the Aiken validator of " + b.plan().name() + " ran");
            System.out.println("[aiken actionless, " + build + "] " + b.aikenProgram() + ": " + tally[0] + " contexts on both validators ("
                    + tally[1] + " accepted, " + tally[2] + " refused)");
        }
        System.out.println("[aiken actionless, " + build + "] Still: " + vectors.size() + " spends, each refused by both, untraced on both: "
                + vectors.keySet() + "; Glance outcomes " + outcomes + "; traces " + traced);
    }

    /** Every context in {@code seen} gives both validators the same verdict and trace list; returns the traced ones. */
    static List<String> sameTraces(String name, FourWay legs, List<PlutusData> seen) {
        var traced = new ArrayList<String>();
        var problems = new ArrayList<String>();
        for (PlutusData c : List.copyOf(seen)) {
            EvalResult[] r = AikenLeg.both(legs, c);
            if (r[0].isSuccess() != r[1].isSuccess() || !r[0].traces().equals(r[1].traces())) {
                problems.add(name + ": JuLC " + r[0].isSuccess() + " " + r[0].traces() + ", Aiken " + r[1].isSuccess() + " " + r[1].traces());
            }
            if (!r[0].traces().isEmpty()) traced.add(name + " " + r[0].traces());
        }
        assertEquals(List.of(), problems, "equal verdicts and traces");
        assertFalse(seen.isEmpty(), name + ": contexts seen");
        return traced;
    }

    // ------------------------------------------------------------------ the spend contexts

    /** An output of the minting transaction (TxInfo field 2) and its index. */
    record TxOutAt(int index, PlutusData out) {}

    /** The output holding the instance's state: an inline datum, a token of {@code policy}. */
    static TxOutAt instanceOutput(PlutusData context, byte[] policy) {
        var outputs = ((ListData) field(field(context, 0), 2)).items();
        for (int i = 0; i < outputs.size(); i++) {
            PlutusData o = outputs.get(i);
            if (((ConstrData) field(o, 2)).tag() == 2 && ((MapData) field(o, 1)).entries().stream()
                    .anyMatch(p -> p.key().equals(new BytesData(policy)))) {
                return new TxOutAt(i, o);
            }
        }
        throw new AssertionError("no instance output in the init's transaction");
    }

    static PlutusData inlineDatum(PlutusData out) {
        return field(field(out, 2), 0);
    }

    static PlutusData withDatum(PlutusData out, PlutusData datum) {
        return withField(out, 2, new ConstrData(2, List.of(datum)));
    }

    /** {@code out} with its tokens of {@code policy} replaced by {@code tokens} (none: the policy dropped). */
    static PlutusData withTokens(PlutusData out, byte[] policy, List<Pair> tokens) {
        var ps = new ArrayList<Pair>();
        for (Pair p : ((MapData) field(out, 1)).entries()) {
            if (!p.key().equals(new BytesData(policy))) ps.add(p);
            else if (!tokens.isEmpty()) ps.add(new Pair(p.key(), new MapData(tokens)));
        }
        return withField(out, 1, new MapData(ps));
    }

    static PlutusData some(PlutusData d) {
        return new ConstrData(0, List.of(d));
    }

    /**
     * The minting transaction turned into a spend of {@code own}: an input at a fresh reference resolving to it (first,
     * the others kept), the script info Spending that reference with {@code datumArgument}, and {@code redeemer}.
     */
    static PlutusData spend(PlutusData minted, PlutusData own, PlutusData datumArgument, PlutusData redeemer) {
        PlutusData ref = new ConstrData(0, List.of(new BytesData(bytes(32, 0x77)), new IntData(BigInteger.ZERO)));
        PlutusData info = field(minted, 0);
        var inputs = new ArrayList<PlutusData>(((ListData) field(info, 0)).items());
        inputs.add(0, new ConstrData(0, List.of(ref, own)));
        info = withField(info, 0, new ListData(inputs));
        return new ConstrData(0, List.of(info, redeemer, new ConstrData(1, List.of(ref, datumArgument))));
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
}
