package org.julclang.state.spike.aiken;

import org.julclang.core.Constant;
import org.julclang.core.PlutusData;
import org.julclang.core.Program;
import org.julclang.core.Term;
import org.julclang.core.types.JulcList;
import org.julclang.state.api.Ctx;
import org.julclang.state.api.Payout;
import org.julclang.state.api.RequireException;
import org.julclang.state.examples.dsl.Counter2;
import org.julclang.state.testkit.StateHarness;
import org.julclang.vm.EvalResult;
import org.julclang.vm.JulcVm;
import org.junit.jupiter.api.Test;

import java.math.BigInteger;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.function.Supplier;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Differential check of the transitions: each Aiken transition, exported with {@code aiken export} as a standalone UPLC
 * program, is evaluated with JuLC's UPLC VM and compared with the Java method the {@code .jsc} lowering generated (run
 * on the JVM), as Plutus data. Both must agree on every input: the same result, or both refuse.
 * <p>
 * An exported function takes every argument as Data (an {@code Int} too: the program applies {@code unIData}), but returns
 * its result in Aiken's internal representation: a record as Data, {@code Int} as a UPLC integer, {@code List<Payout>} as a
 * UPLC list of Data.
 */
class Counter2DifferentialTest {
    static final Path EXPORTS = Path.of(System.getProperty("aiken.counter2.exports"));
    static final JulcVm VM = JulcVm.create();

    static final BigInteger HUGE = BigInteger.ONE.shiftLeft(300);
    static final List<BigInteger> INTS = List.of(BigInteger.ZERO, BigInteger.ONE, BigInteger.valueOf(-1), BigInteger.valueOf(5),
            BigInteger.valueOf(2_200_000), BigInteger.valueOf(Long.MAX_VALUE), BigInteger.valueOf(Long.MIN_VALUE),
            HUGE, HUGE.negate());
    static final List<byte[]> KEYS = List.of(StateHarness.fill(28, 0x0A), new byte[0], StateHarness.fill(32, 0xFF),
            StateHarness.fill(1, 0x00));

    static Program program(String name) {
        return AikenScripts.program(AikenScripts.exportedCode(EXPORTS.resolve(name + ".json")));
    }

    static Term data(Object o) {
        return Term.const_(Constant.data(StateHarness.data(o)));
    }

    static Term integer(BigInteger i) {
        return Term.const_(Constant.data(PlutusData.integer(i)));
    }

    /** The exported program applied to {@code args}; null when it fails. */
    static PlutusData aiken(Program p, Term... args) {
        Term t = p.term();
        for (Term a : args) t = Term.apply(t, a);
        EvalResult r = VM.evaluate(Program.plutusV3(t));
        if (!(r instanceof EvalResult.Success s)) return null;
        return asData(((Term.Const) s.resultTerm()).value());
    }

    static PlutusData asData(Constant c) {
        return switch (c) {
            case Constant.DataConst d -> d.value();
            case Constant.IntegerConst i -> PlutusData.integer(i.value());
            case Constant.ListConst l -> PlutusData.list(l.values().stream().map(Counter2DifferentialTest::asData).toArray(PlutusData[]::new));
            default -> throw new IllegalStateException("unexpected result " + c);
        };
    }

    /** The Java method's result as data; null when it refuses (a RequireException). */
    static PlutusData java(Supplier<Object> call) {
        Object r;
        try {
            r = call.get();
        } catch (RequireException e) {
            return null;
        }
        if (r instanceof BigInteger i) return PlutusData.integer(i);
        if (r instanceof JulcList<?> list) {
            var items = new ArrayList<PlutusData>();
            for (Object o : list) items.add(StateHarness.data(o));
            return PlutusData.list(items.toArray(PlutusData[]::new));
        }
        return StateHarness.data(r);
    }

    static String show(PlutusData d) {
        return switch (d) {
            case null -> "REFUSED";
            case PlutusData.ConstrData c -> "C" + c.tag() + c.fields().stream().map(Counter2DifferentialTest::show).toList();
            case PlutusData.IntData i -> i.value().toString();
            case PlutusData.BytesData b -> "#" + HexFormat.of().formatHex(b.value());
            case PlutusData.ListData l -> l.items().stream().map(Counter2DifferentialTest::show).toList().toString();
            case PlutusData.MapData m -> m.entries().stream().map(e -> show(e.key()) + "=" + show(e.value())).toList().toString();
        };
    }

    int cases, refusals;

    void same(String what, PlutusData expected, PlutusData actual) {
        assertEquals(show(expected), show(actual), what);
        cases++;
        if (expected == null) refusals++;
    }

    static List<Counter2.State> states() {
        var out = new ArrayList<Counter2.State>();
        for (BigInteger c : INTS) for (byte[] k : KEYS) out.add(new Counter2.State(c, k));
        return out;
    }

    static List<Ctx> ctxs() {
        var out = new ArrayList<Ctx>();
        for (BigInteger b : INTS) {
            for (byte[] k : KEYS) out.add(new Ctx(k, BigInteger.ZERO, b, StateHarness.T0, StateHarness.T0.add(StateHarness.WINDOW_MS)));
        }
        out.add(new Ctx(KEYS.get(0), BigInteger.valueOf(7), BigInteger.ONE, BigInteger.valueOf(-5), HUGE));
        return out;
    }

    @Test
    void everyTransitionAgreesWithItsJavaTwin() {
        Program init = program("init"), increment = program("increment"), reset = program("reset"), close = program("close"),
                current = program("current");
        for (Ctx c : ctxs()) {
            same("init " + c, java(() -> Counter2.init(c)), aiken(init, data(c)));
        }
        for (Counter2.State s : states()) {
            for (BigInteger by : INTS) {
                same("increment " + s + " by " + by, java(() -> Counter2.increment(s, by)), aiken(increment, data(s), integer(by)));
            }
            same("reset " + s, java(() -> Counter2.reset(s)), aiken(reset, data(s)));
            same("current " + s, java(() -> Counter2.current(s)), aiken(current, data(s)));
            for (Ctx c : ctxs()) {
                same("close " + s + " " + c, java(() -> Counter2.close(s, c)), aiken(close, data(s), data(c)));
            }
        }
        System.out.println("[aiken spike] differential: " + cases + " cases agree (" + refusals + " refused on both sides)");
        assertTrue(refusals > 0 && cases > refusals);
    }

    /** The payout list's order and encoding match the JVM's: Payouts.add prepends on both sides. */
    @Test
    void closePaysThePayoutTheJvmBuilds() {
        var s = new Counter2.State(BigInteger.valueOf(4), StateHarness.fill(28, 0x0A));
        var c = new Ctx(s.owner(), BigInteger.ZERO, BigInteger.valueOf(2_200_000), StateHarness.T0, StateHarness.T0.add(StateHarness.WINDOW_MS));
        JulcList<Payout> jvm = Counter2.close(s, c);
        assertEquals(1, jvm.size());
        assertEquals(show(java(() -> jvm)), show(aiken(program("close"), data(s), data(c))));
    }
}
