package org.julclang.state.toolchain;

import org.julclang.state.dsl.v2.Interpreter.AddrV;
import org.julclang.state.dsl.v2.Interpreter.Bytes;
import org.julclang.state.dsl.v2.Interpreter.Opt;
import org.julclang.state.dsl.v2.Interpreter.Rec;
import org.julclang.state.dsl.v2.Interpreter.ValueV;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.nio.file.Files;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

import static org.julclang.state.toolchain.FourWay.*;
import static org.julclang.state.toolchain.JscV2M1aFourWayTest.*;
import static org.julclang.state.toolchain.JscV2M2FourWayTest.TOKEN;
import static org.julclang.state.toolchain.JscV2M2FourWayTest.TOKEN_POLICY;
import static org.julclang.state.toolchain.JscV2M2FourWayTest.keyCred;
import static org.julclang.state.toolchain.JscV2M2FourWayTest.tokens;
import static org.julclang.state.toolchain.JscV2M2FourWayTest.wallet;
import static org.junit.jupiter.api.Assertions.*;

/**
 * #245 r5 C126/C127: a generated program's rule-8 edits in the five-way runner, through the runner's own path
 * ({@link AikenLeg#attachGenerated} with the program's Aiken script and description, built as {@link GeneratedContracts}
 * builds one). Wards and Coins of examples/dsl stand for two generated programs (each a spend arm with constructor 0).
 * <ul>
 *   <li>C126: a raw edit whose edited context still names the other build's script is the active plan's skip
 *   ({@link AikenLeg#CAPTURE}), and a raw comparison problem the plan's ({@link AikenLeg#PLAN_RAW}): the plan's gate
 *   ({@link FiveWayFuzzTest#gate}) fails on either, never the aggregate alone.</li>
 *   <li>C127: two programs with the same purpose and constructor each reach rule 8, in either order (the raw arms are keyed
 *   by the program's identity).</li>
 * </ul>
 */
class AikenLegGeneratedRawTest {
    record Program(FourWay f, String cborHex, byte[] aikenPolicy) {
    }

    static final Map<String, Program> PROGRAMS = new LinkedHashMap<>();
    static final AtomicInteger IDS = new AtomicInteger();

    @BeforeAll
    static void build() throws Exception {
        org.julclang.stdlib.Builtins.setCryptoProvider(new org.julclang.state.runtime.CclCryptoProvider());
        var compiler = AikenTestCompiler.find();
        if (compiler == null && AikenTestCompiler.REQUIRED) fail("joust.aiken.required, and no pinned Aiken compiler");
        Assumptions.assumeTrue(compiler != null, "no pinned Aiken compiler");
        Map<String, String> files = new LinkedHashMap<>();
        for (String c : List.of("Coins", "Wards")) files.put("org/julclang/state/examples/dsl/" + c + ".jsc", Files.readString(DSL.resolve(c + ".jsc")));
        var r = Toolchain.build(files, Map.of());
        assertTrue(r.ok(), r.diagnostics().toString());
        AikenToolchain.Built built = AikenToolchain.buildGeneratedForTests(files, Map.of());
        assertTrue(built.ok(), built.result().diagnostics().toString());
        var dir = Files.createTempDirectory(Files.createDirectories(GeneratedContracts.OUT.resolve("aiken")), "c126-");
        var attached = AikenToolchain.compileAndAttach(built, compiler, dir);
        assertTrue(attached.result().ok(), attached.result().diagnostics().toString());
        for (var c : r.contracts()) {
            var f = new FourWay(c.name(), files.get("org/julclang/state/examples/dsl/" + c.name() + ".jsc"), c.transitions());
            var a = attached.result().contracts().stream().filter(x -> x.name().equals(c.name())).findFirst().orElseThrow();
            f.aikenDescription = a.descriptionJson();
            PROGRAMS.put(c.name(), new Program(f, a.scriptCborHex(), AikenLeg.script(f.spec, null, a.scriptCborHex()).policy()));
        }
    }

    /** The plan's records while {@code run} runs a program's calls (as {@link FiveWayFuzzTest#run} sets them). */
    record Plan(org.julclang.state.testkit.Untranslated skips, AikenLeg.PlanRaw raw) {
    }

    static Plan plan(String contract, ThrowingConsumer<FourWay> run) throws Exception {
        var p = PROGRAMS.get(contract);
        // A fresh identity per run (#253 r9 C364: rule 8 takes each exact context of a program's arm once, in the run's own plan).
        AikenLeg.attachGenerated(p.f(), p.cborHex(), contract + ":c126-" + IDS.incrementAndGet());
        var plan = new Plan(new org.julclang.state.testkit.Untranslated(), new AikenLeg.PlanRaw());
        AikenLeg.CAPTURE.set(plan.skips());
        AikenLeg.PLAN_RAW.set(plan.raw());
        int untranslated = AikenLeg.RAW_UNTRANSLATED.size(), problems = AikenLeg.RAW_PROBLEMS.size();
        try {
            run.accept(p.f());
        } finally {
            AikenLeg.CAPTURE.remove();
            AikenLeg.PLAN_RAW.remove();
        }
        assertEquals(untranslated, AikenLeg.RAW_UNTRANSLATED.size(), "a plan's raw skips never go to the aggregate alone");
        assertEquals(problems, AikenLeg.RAW_PROBLEMS.size(), "a plan's raw problems never go to the aggregate alone");
        return plan;
    }

    interface ThrowingConsumer<T> {
        void accept(T t) throws Exception;
    }

    /** Wards' tip (its spend arm with constructor 0), the guard a key: accepted. */
    static void tip(FourWay f, AddrV beneficiary) throws Exception {
        Rec s0 = rec("State", b(OWNER), beneficiary, keyCred(OWNER));
        String out = f.check("tip", s0, List.of(n(5_000_000)), f.funds(at(OWNER, 0, 10_000_000), ValueV.NONE, ValueV.NONE), OWNER);
        assertTrue(out.startsWith("ok:"), out);
    }

    /** Coins' lodge (its spend arm with constructor 0): accepted. */
    static void lodge(FourWay f) throws Exception {
        Rec s0 = new JscV2M2FourWayTest().coins(f, wallet(BEN), 0);
        String out = f.check("lodge", s0, List.of(Bytes.of(TOKEN_POLICY), TOKEN, n(4)), f.funds(at(ANN, 0, 0), tokens(4), ValueV.NONE), ANN);
        assertTrue(out.startsWith("ok:"), out);
    }

    /**
     * C126 (Codex's case): the Aiken policy in Wards' ordinary beneficiary field. Every raw edit's JuLC context then names
     * the other build's script: each is the plan's skip, none evaluated, and the plan's gate fails. The control (an
     * ordinary beneficiary) evaluates its edits, with no skip, and passes the gate.
     */
    @Test
    void aGeneratedProgramsRawSkips_failItsPlan() throws Exception {
        byte[] aiken = PROGRAMS.get("Wards").aikenPolicy();
        var leaking = plan("Wards", f -> tip(f, new AddrV(keyCred(aiken), Opt.NONE)));
        assertEquals(0, leaking.raw().edits.get(), "no raw edit is evaluated");
        assertFalse(leaking.skips().all().isEmpty(), "the raw edits are the plan's skips");
        assertTrue(leaking.skips().all().stream().allMatch(s -> s.call().contains(" raw [") && s.reason().contains("still names the other build's script")),
                leaking.skips().all().toString());
        assertThrows(AssertionError.class, () -> FiveWayFuzzTest.gate(leaking.skips(), leaking.raw()), "the plan fails on its raw skips");

        var control = plan("Wards", f -> tip(f, wallet(BEN)));
        assertTrue(control.raw().edits.get() > 0, "the control evaluates its raw edits");
        assertEquals(List.of(), control.skips().all());
        FiveWayFuzzTest.gate(control.skips(), control.raw());
    }

    /** C126: a raw comparison problem while a plan is active is the plan's (its gate fails), never the aggregate's alone. */
    @Test
    void aRawProblem_isThePlansOwn() {
        var raw = new AikenLeg.PlanRaw();
        int before = AikenLeg.RAW_PROBLEMS.size();
        AikenLeg.PLAN_RAW.set(raw);
        try {
            AikenLeg.rawProblem("a problem");
        } finally {
            AikenLeg.PLAN_RAW.remove();
        }
        assertEquals(List.of("a problem"), List.copyOf(raw.problems));
        assertEquals(before, AikenLeg.RAW_PROBLEMS.size());
        assertThrows(AssertionError.class, () -> FiveWayFuzzTest.gate(new org.julclang.state.testkit.Untranslated(), raw));
    }

    /**
     * C127 (Codex's case): two generated programs, each evaluated on its spend arm with constructor 0, both reach rule 8,
     * in either order: each plan evaluates edits of its own (before the fix the second program's arm was the first's key,
     * {@code generated SPEND #0}, and its edits were suppressed).
     */
    @Test
    void twoGeneratedPrograms_withTheSameArm_eachReachRule8_inEitherOrder() throws Exception {
        for (boolean wardsFirst : List.of(true, false)) {
            Plan first = wardsFirst ? plan("Wards", f -> tip(f, wallet(BEN))) : plan("Coins", f -> lodge(f));
            Plan second = wardsFirst ? plan("Coins", f -> lodge(f)) : plan("Wards", f -> tip(f, wallet(BEN)));
            assertTrue(first.raw().edits.get() > 0, "the first program's raw edits (" + (wardsFirst ? "Wards" : "Coins") + ")");
            assertTrue(second.raw().edits.get() > 0, "the second program's raw edits (" + (wardsFirst ? "Coins" : "Wards") + ")");
            FiveWayFuzzTest.gate(first.skips(), first.raw());
            FiveWayFuzzTest.gate(second.skips(), second.raw());
        }
        // Both programs' spend arms have constructor 0 (the same purpose and constructor), each keyed by its program.
        var spends = AikenLeg.RAW_DONE.stream().filter(a -> a.matches("generated:(Wards|Coins):c126-\\d+ SPEND #0")).toList();
        assertTrue(spends.stream().anyMatch(a -> a.startsWith("generated:Wards:")) && spends.stream().anyMatch(a -> a.startsWith("generated:Coins:")), spends.toString());
    }

    /**
     * #253 r9 C364 (Codex's case): rule 8 takes every distinct jointly accepted context of a generated program's arm in its
     * plan, by program, arm and exact data, never only the arm's first. Two beneficiaries in one plan, in both orders: each
     * context's edits are evaluated; the same context twice folds; and C126's leaking beneficiary after a successful context
     * (or before it) still fails the plan's gate on its skips.
     */
    @Test
    void c364_everyDistinctContextOfAnArm_inItsPlan_inEitherOrder() throws Exception {
        int one = plan("Wards", f -> tip(f, wallet(BEN))).raw().edits.get();
        assertTrue(one > 0, "one context's raw edits");
        for (boolean benFirst : List.of(true, false)) {
            var both = plan("Wards", f -> {
                tip(f, wallet(benFirst ? BEN : ANN));
                tip(f, wallet(benFirst ? ANN : BEN));
            });
            assertEquals(2 * one, both.raw().edits.get(), "both contexts' edits (" + (benFirst ? "BEN, ANN" : "ANN, BEN") + ")");
            FiveWayFuzzTest.gate(both.skips(), both.raw());
        }
        var twice = plan("Wards", f -> {
            tip(f, wallet(BEN));
            tip(f, wallet(BEN));
        });
        assertEquals(one, twice.raw().edits.get(), "an exact duplicate folds");
        byte[] aiken = PROGRAMS.get("Wards").aikenPolicy();
        for (boolean successFirst : List.of(true, false)) {
            var leaking = plan("Wards", f -> {
                if (successFirst) tip(f, wallet(BEN));
                tip(f, new AddrV(keyCred(aiken), Opt.NONE));
                if (!successFirst) tip(f, wallet(BEN));
            });
            assertEquals(one, leaking.raw().edits.get(), "the ordinary context's edits only");
            assertFalse(leaking.skips().all().isEmpty(), "the leaking context's raw edits are the plan's skips (" + (successFirst ? "after" : "before") + " a success)");
            assertThrows(AssertionError.class, () -> FiveWayFuzzTest.gate(leaking.skips(), leaking.raw()),
                    "C126 fails the plan " + (successFirst ? "after" : "before") + " a successful context");
        }
    }

    /**
     * #262 r10 V713 (Fable's final pass): outside a five-way plan, as the seven generated-program suites run (asserting
     * {@link AikenLeg#MISMATCHES} only, with no pin file), an off-ledger context's Aiken-only refusal or both-refuse trace
     * difference is a problem {@code raw()} returns, so it is the program's mismatch (C318). Each is forced on every
     * off-ledger context of Wards' tip ({@link AikenLeg#OFF_LEDGER_FORCED}); the agreeing control and the unforced run add
     * none. Before the fix both forced runs passed (the occurrence was only recorded).
     */
    @Test
    void v713_anOffLedgerOccurrence_isAGeneratedProgramsMismatch_outsideAPlan() throws Exception {
        var cases = new LinkedHashMap<String, org.julclang.vm.EvalResult[]>();
        cases.put("Aiken refuses alone", new org.julclang.vm.EvalResult[]{FiveWayRegressionTest.refuses(), FiveWayRegressionTest.accepts()});
        cases.put("both refuse, other traces", new org.julclang.vm.EvalResult[]{FiveWayRegressionTest.refuses("Go: x"), FiveWayRegressionTest.refuses("Go: y")});
        cases.put("the control: both refuse alike", new org.julclang.vm.EvalResult[]{FiveWayRegressionTest.refuses("Go: x"), FiveWayRegressionTest.refuses("Go: x")});
        cases.put("the control: unforced", null);
        List<String> mismatches = List.copyOf(AikenLeg.MISMATCHES), problems = List.copyOf(AikenLeg.RAW_PROBLEMS);
        var found = new LinkedHashMap<String, List<String>>();
        var failed = new LinkedHashMap<String, String>();
        try {
            for (var c : cases.entrySet()) {
                var p = PROGRAMS.get("Wards");
                AikenLeg.attachGenerated(p.f(), p.cborHex(), "Wards:v713-" + IDS.incrementAndGet());   // a fresh identity: rule 8 again
                int before = AikenLeg.MISMATCHES.size();
                long contexts = AikenLeg.offLedgerContexts();
                if (c.getValue() != null) AikenLeg.OFF_LEDGER_FORCED.set(c.getValue());
                String thrown = null;
                try {
                    assertNull(AikenLeg.PLAN_RAW.get(), "outside a plan");
                    Rec s0 = rec("State", b(OWNER), wallet(BEN), keyCred(OWNER));
                    p.f().check("tip", s0, List.of(n(5_000_000)), p.f().funds(at(OWNER, 0, 10_000_000), ValueV.NONE, ValueV.NONE), OWNER);
                } catch (AssertionError e) {
                    thrown = String.valueOf(e.getMessage());   // the four-way run fails on the program's mismatch
                } finally {
                    AikenLeg.OFF_LEDGER_FORCED.remove();
                }
                failed.put(c.getKey(), thrown);
                assertTrue(AikenLeg.offLedgerContexts() > contexts, c.getKey() + ": the tip's edits reach off-ledger contexts");
                synchronized (AikenLeg.MISMATCHES) {
                    found.put(c.getKey(), List.copyOf(AikenLeg.MISMATCHES.subList(before, AikenLeg.MISMATCHES.size())));
                }
            }
        } finally {
            synchronized (AikenLeg.MISMATCHES) {
                AikenLeg.MISMATCHES.clear();
                AikenLeg.MISMATCHES.addAll(mismatches);
            }
            synchronized (AikenLeg.RAW_PROBLEMS) {
                AikenLeg.RAW_PROBLEMS.clear();
                AikenLeg.RAW_PROBLEMS.addAll(problems);
            }
        }
        for (String k : List.of("Aiken refuses alone", "both refuse, other traces")) {
            String kind = k.startsWith("Aiken") ? org.julclang.state.testkit.OffLedgerEdits.REFUSES : org.julclang.state.testkit.OffLedgerEdits.TRACES;
            assertFalse(found.get(k).isEmpty(), k + ": the program's mismatch");
            assertTrue(failed.get(k) != null && failed.get(k).contains(kind + " on an off-ledger context of a generated program"),
                    k + ": the suite's four-way run fails on it: " + failed.get(k));
            assertTrue(found.get(k).stream().allMatch(x -> x.startsWith("rule 8 (raw edits): ")
                    && x.contains(kind + " on an off-ledger context of a generated program")), k + ": " + found.get(k));
        }
        for (String k : List.of("the control: both refuse alike", "the control: unforced")) {
            assertEquals(List.of(), found.get(k), k);
            assertNull(failed.get(k), k);
        }
    }
}
