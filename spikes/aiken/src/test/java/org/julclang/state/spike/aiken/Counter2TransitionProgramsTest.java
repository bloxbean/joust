package org.julclang.state.spike.aiken;

import org.julclang.core.Constant;
import org.julclang.core.PlutusData;
import org.julclang.core.Program;
import org.julclang.core.Term;
import org.julclang.state.api.Ctx;
import org.julclang.state.examples.dsl.Counter2;
import org.julclang.state.testkit.StateHarness;
import org.julclang.state.toolchain.Toolchain;
import org.julclang.vm.EvalResult;
import org.julclang.vm.JulcVm;
import org.junit.jupiter.api.Test;

import java.math.BigInteger;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

/**
 * The engine's transition programs (ADR-0015 D3): TransitionsGenerator's, compiled by JuLC from the Java lowering (as
 * the toolchain builds them), against Aiken's (lib/counter2/programs.ak, exported). Same ABI (four Data arguments, a
 * {@code Constr 0 [next, payouts]} result): an Aiken-backed contract could ship Aiken transition programs, so the engine
 * runs the chain's code. They must agree on every input, and the budgets are compared.
 */
class Counter2TransitionProgramsTest {
    static final Path EXPORTS = Path.of(System.getProperty("aiken.counter2.exports"), "programs");
    static final JulcVm VM = JulcVm.create();

    static PlutusData data(Object o) {
        return StateHarness.data(o);
    }

    record Run(PlutusData result, long cpu, long mem) {}

    static Run run(Program p, PlutusData... args) {
        // As the runtime runs a transition program (UplcTransitions): PV11 (JuLC's programs case on builtin constants).
        EvalResult r = VM.evaluateWithArgs(p, org.julclang.vm.LedgerEvaluationTarget.pv11(org.julclang.vm.PlutusLanguage.PLUTUS_V3),
                List.of(args), new org.julclang.vm.ExBudget(10_000_000_000L, 14_000_000L), org.julclang.vm.EvalOptions.DEFAULT);
        if (!(r instanceof EvalResult.Success s)) {
            if (Boolean.getBoolean("spike.debug")) System.out.println("FAIL " + r);
            return new Run(null, 0, 0);
        }
        return new Run(((Constant.DataConst) ((Term.Const) s.resultTerm()).value()).value(), r.budgetConsumed().cpuSteps(),
                r.budgetConsumed().memoryUnits());
    }

    @Test
    void aikenTransitionProgramsAgreeWithJulcs() throws Exception {
        org.julclang.stdlib.Builtins.setCryptoProvider(new org.julclang.state.runtime.CclCryptoProvider());
        String jsc = Files.readString(Path.of(System.getProperty("aiken.counter2.jsc")));
        var built = Toolchain.build(Map.of("org/julclang/state/examples/dsl/Counter2.jsc", jsc), Map.of());
        assertTrue(built.ok(), built.diagnostics().toString());
        Map<String, String> julcPrograms = built.contracts().getFirst().transitions();
        assertEquals(List.of("close", "increment", "init", "reset"), julcPrograms.keySet().stream().sorted().toList());

        PlutusData unit = PlutusData.constr(0);
        var states = new ArrayList<Counter2.State>();
        for (long c : new long[]{0, 4, -7}) states.add(new Counter2.State(BigInteger.valueOf(c), StateHarness.fill(28, 0x0A)));
        states.add(new Counter2.State(BigInteger.ONE.shiftLeft(200), new byte[0]));
        var ctxs = new ArrayList<Ctx>();
        for (long b : new long[]{0, 1, 2_200_000, -1}) {
            ctxs.add(new Ctx(StateHarness.fill(28, 0x0A), BigInteger.ZERO, BigInteger.valueOf(b), StateHarness.T0,
                    StateHarness.T0.add(StateHarness.WINDOW_MS)));
        }
        PlutusData unusedCtx = unit;   // "any Data when unused" (TransitionsGenerator)
        int cases = 0, refused = 0;
        long[] julcCpu = new long[4], aikenCpu = new long[4];
        String[] names = {"init", "increment", "reset", "close"};
        for (int i = 0; i < names.length; i++) {
            String m = names[i];
            Program julc = AikenScripts.program(julcPrograms.get(m));
            Program aiken = AikenScripts.program(AikenScripts.exportedCode(EXPORTS.resolve(m + ".json")));
            var calls = new ArrayList<PlutusData[]>();
            switch (m) {
                case "init" -> { for (Ctx c : ctxs) calls.add(new PlutusData[]{unit, unit, unit, data(c)}); }
                case "increment" -> {
                    for (var s : states) for (long by : new long[]{1, 5, 0, -1}) {
                        calls.add(new PlutusData[]{data(s), unit, PlutusData.constr(0, PlutusData.integer(by)), unusedCtx});
                    }
                }
                case "reset" -> { for (var s : states) calls.add(new PlutusData[]{data(s), unit, unit, unusedCtx}); }
                default -> { for (var s : states) for (Ctx c : ctxs) calls.add(new PlutusData[]{data(s), unit, unit, data(c)}); }
            }
            for (PlutusData[] args : calls) {
                Run j = run(julc, args), a = run(aiken, args);
                assertEquals(Counter2DifferentialTest.show(j.result()), Counter2DifferentialTest.show(a.result()), m + " " + List.of(args));
                cases++;
                if (j.result() == null) refused++;
                julcCpu[i] = Math.max(julcCpu[i], j.cpu());
                aikenCpu[i] = Math.max(aikenCpu[i], a.cpu());
            }
        }
        var sb = new StringBuilder("[aiken spike] transition programs: " + cases + " calls agree (" + refused + " refused on both)\n");
        for (int i = 0; i < names.length; i++) {
            int js = AikenScripts.flat(java.util.HexFormat.of().parseHex(julcPrograms.get(names[i]))).length;
            int as = AikenScripts.flat(java.util.HexFormat.of().parseHex(AikenScripts.exportedCode(EXPORTS.resolve(names[i] + ".json")))).length;
            sb.append(String.format("    %-9s  bytes JuLC %5d / Aiken %5d   max cpu JuLC %9d / Aiken %9d%n", names[i], js, as, julcCpu[i], aikenCpu[i]));
        }
        System.out.println(sb);
        assertTrue(refused > 0 && cases > refused);
    }
}
