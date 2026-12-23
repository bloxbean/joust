package org.julclang.state.toolchain;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.julclang.core.PlutusData;
import org.julclang.core.Program;
import org.julclang.core.flat.UplcFlatDecoder;
import org.julclang.state.runtime.ContractSpec;
import org.julclang.state.runtime.ScriptPairing;
import org.julclang.state.runtime.StateContractHandle;
import org.julclang.state.testkit.RawContexts;
import org.julclang.state.testkit.ScriptContexts;
import org.julclang.state.testkit.StateHarness;
import org.julclang.testkit.ValidatorTest;
import org.julclang.vm.EvalResult;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.concurrent.ConcurrentHashMap;

/**
 * ADR-0026 M1: the Aiken leg of the four- and five-way differential ({@link FourWay}). The validator leg evaluates
 * examples/dsl's JuLC validator. For an M1 contract, every script context it evaluates is also evaluated on the
 * contract's Aiken validator, examples:dsl-aiken's build, read by path and never put on this class path. Both contexts
 * are in ledger order, and they differ only at the typed positions of the script's own hash ({@link ScriptContexts}).
 * The verdicts must be equal.
 * The other legs already agree with the JuLC validator, so equal verdicts put the Aiken validator in agreement with the
 * reference interpreters, the JVM and the transition program on every vector. Every evaluation of the validator leg is
 * evaluated on the Aiken script once: per contract the two scripts see the same number of contexts.
 * <p>
 * The leg is on only when {@code joust.aiken.leg.classes} names dsl-aiken's classes directory (the {@code aikenLegTest}
 * task, {@link AikenLegFourWayTest}). It is off in {@code test}, so mutants ({@link FourWay#useScript}) never meet it.
 */
final class AikenLeg {
    private AikenLeg() {}

    /** The M1 contracts examples:dsl-aiken builds. */
    static final Set<String> M1 = Set.of("Counter2", "Pledges", "Vectors", "Vault", "Escrow", "Oracle", "Guards", "Branches");
    static final String CLASSES = System.getProperty("joust.aiken.leg.classes");

    /** Per contract: evaluations, Aiken accepted, Aiken refused. */
    static final Map<String, int[]> TALLY = new ConcurrentHashMap<>();
    /**
     * The contexts {@link ScriptContexts} refuses to translate (#234 r10, after #253 C132): the leg skips them (never counted
     * as equal), records every occurrence with its test, call, run and reason (#234 r11 C185), and the summary gates them
     * against {@link #EXPECTED_UNTRANSLATED} (C180).
     */
    static final org.julclang.state.testkit.Untranslated LEG_UNTRANSLATED = new org.julclang.state.testkit.Untranslated();
    /**
     * #242 r10 C167: where this thread's skips go instead of {@link #LEG_UNTRANSLATED} (a five-way plan's run, which gates
     * its own skips before it ends, so a saved case replayed alone is gated too).
     */
    static final ThreadLocal<org.julclang.state.testkit.Untranslated> CAPTURE = new ThreadLocal<>();
    /** A regression's edit of the observed contexts (FiveWayRegressionTest makes one malformed); none otherwise. */
    static final ThreadLocal<java.util.function.UnaryOperator<PlutusData>> TAMPER = new ThreadLocal<>();
    /** The untranslated contexts expected ({@link org.julclang.state.testkit.Untranslated.Skip#stable}): none at M1. */
    static final List<String> EXPECTED_UNTRANSLATED = List.of();
    /** The leg's evaluations, numbered (the run identity of a skipped context). */
    static final java.util.concurrent.atomic.AtomicLong RUN = new java.util.concurrent.atomic.AtomicLong();

    /** The test method evaluating now ({@code Class#method}), from the stack: the innermost frame of a @Test method. */
    static String testName() {
        return StackWalker.getInstance(StackWalker.Option.RETAIN_CLASS_REFERENCE).walk(frames -> frames
                .filter(fr -> {
                    for (var m : fr.getDeclaringClass().getDeclaredMethods()) {
                        if (m.getName().equals(fr.getMethodName()) && m.isAnnotationPresent(org.junit.jupiter.api.Test.class)) return true;
                    }
                    return false;
                })
                .map(fr -> fr.getDeclaringClass().getSimpleName() + "#" + fr.getMethodName())
                .findFirst().orElse("?"));
    }
    static final List<String> MISMATCHES = java.util.Collections.synchronizedList(new ArrayList<>());

    private record Script(Program program, byte[] policy) {}

    /**
     * ADR-0026 D10 rule 8 (r6, the raw-context differential; on unless {@code -Djoust.aiken.leg.raw=false}): each arm's first
     * context both validators accept is edited ({@link RawContexts}: malformed elements before and after the match in every
     * list and map a helper reads, constructor tags out of range, value keys reordered and repeated) and both evaluate every
     * edit. The Aiken validator must never accept what the JuLC one refuses; otherwise the verdicts must be equal, but in
     * D12's refuse-more classes.
     */
    static final boolean RAW = !"false".equals(System.getProperty("joust.aiken.leg.raw", "true"));
    static final Set<String> RAW_DONE = ConcurrentHashMap.newKeySet();
    /** Per contract and list: edits, equal verdicts, Aiken alone accepts, Aiken alone refuses. */
    static final Map<String, int[]> RAW_TALLY = new ConcurrentHashMap<>();
    /** Per arm kind (purpose): edits. */
    static final Map<String, int[]> RAW_ARMS = new ConcurrentHashMap<>();
    static final List<String> RAW_PROBLEMS = java.util.Collections.synchronizedList(new ArrayList<>());
    static final List<String> RAW_REFUSE_MORE = java.util.Collections.synchronizedList(new ArrayList<>());
    /** Rule 8's coverage per arm and arm kind, against the contracts' arm inventory (#234 final pass D44). */
    static final org.julclang.state.testkit.RawCoverage RAW_COVERAGE = new org.julclang.state.testkit.RawCoverage();

    /** The description of {@code contract}'s Aiken build (its arm inventory), beside its script in dsl-aiken's classes. */
    static Path descriptionFile(String contract) {
        return Path.of(CLASSES).resolve("META-INF/joust/org.julclang.state.examples.dsl." + contract + ".json");
    }

    /** The arm of a context: contract, purpose (the key's first word) and the redeemer's constructor. */
    static String arm(String contract, String key, PlutusData context) {
        PlutusData r = ((PlutusData.ConstrData) context).fields().get(1);
        // The full tag (#234 r13 C194): a redeemer is opaque data, of any tag; tag() refuses one outside an int.
        return contract + " " + key.replaceAll(" .*", "") + " " + (r instanceof PlutusData.ConstrData c ? "#" + c.constructorTag() : "?");
    }

    /** D12's refuse-more classes an edit can reach: the own state's or a read state's datum decoded at entry. */
    static String refuseMoreClass(RawContexts.Variant v, PlutusData context) {
        var m = java.util.regex.Pattern.compile("^(inputs|reference inputs) (\\d+): resolved datum (tag 3|field replaced by .*)$").matcher(v.name());
        if (!m.matches()) return null;
        if (m.group(1).equals("reference inputs")) return "D12 class 1/2: a read state decoded at entry";
        var sc = (PlutusData.ConstrData) context;
        var info = (PlutusData.ConstrData) sc.fields().get(0);
        var purpose = (PlutusData.ConstrData) sc.fields().get(2);
        if (!purpose.constructorTag().equals(java.math.BigInteger.ONE)) return null;
        PlutusData in = ((PlutusData.ListData) info.fields().get(0)).items().get(Integer.parseInt(m.group(2)));
        return ((PlutusData.ConstrData) in).fields().get(0).equals(purpose.fields().get(0)) ? "D12 class 2: the own state's typed decode" : null;
    }

    private static void raw(String contract, String arm, Script aiken, Program julc, PlutusData julcContext, byte[] julcPolicy) {
        PlutusData aikenContext = ScriptContexts.retarget(julcContext, julcPolicy, aiken.policy());
        var rename = RawContexts.renaming(julcPolicy, aiken.policy());
        for (RawContexts.Variant v : RawContexts.variants(julcContext)) {
            PlutusData jc, ac;
            try {
                jc = v.edit().apply(julcContext, k -> k);
                ac = v.edit().apply(aikenContext, rename);
            } catch (RuntimeException e) {
                throw new IllegalStateException(arm + ": raw edit " + v.list() + " / " + v.name() + " failed", e);
            }
            EvalResult j = ValidatorTest.evaluate(julc, jc), a = ValidatorTest.evaluate(aiken.program(), ac);
            int[] t = RAW_TALLY.computeIfAbsent(contract + "\t" + v.list(), k -> new int[4]);
            int[] ak = RAW_ARMS.computeIfAbsent(arm.split(" ")[1], k -> new int[1]);
            synchronized (t) {
                t[0]++;
                if (j.isSuccess() == a.isSuccess()) t[1]++;
                else t[a.isSuccess() ? 2 : 3]++;
            }
            synchronized (ak) {
                ak[0]++;
            }
            RAW_COVERAGE.edit(arm, v.list());
            String what = arm + " [" + v.list() + ": " + v.name() + "]";
            if (a.isSuccess() && !j.isSuccess()) {
                RAW_PROBLEMS.add(what + ": the Aiken validator ACCEPTS what the JuLC validator refuses (JuLC traces " + j.traces() + ")");
            } else if (!a.isSuccess() && j.isSuccess()) {
                String c = refuseMoreClass(v, julcContext);
                if (c == null) RAW_PROBLEMS.add(what + ": the Aiken validator refuses what the JuLC validator accepts (Aiken traces " + a.traces() + ")");
                else RAW_REFUSE_MORE.add(what + " (" + c + ")");
            }
        }
    }

    private static final Map<String, Script> SCRIPTS = new ConcurrentHashMap<>();

    /**
     * #234 D65 (ADR-0026 D6): the Aiken description {@code descriptionJson} of {@code contract} paired with the unapplied
     * script {@code cborHex} the leg loads ({@link ScriptPairing#check}): the description names the Aiken backend and the
     * script's hash. Returns that hash; a JuLC description, a missing or malformed hash, or another script's is refused.
     */
    static String pairedHash(String contract, String descriptionJson, String cborHex) throws IOException {
        var x = new ObjectMapper().readTree(descriptionJson).path("x-joust");
        var o = ScriptPairing.onchain(contract, x.isMissingNode() ? null : x);
        if (!ContractSpec.AIKEN.equals(o.backend())) {
            throw new IllegalStateException(contract + ": the leg's description is not the Aiken build's (no x-joust.onchain): "
                    + descriptionFile(contract));
        }
        ScriptPairing.check(contract, x, cborHex);
        return o.scriptHash();
    }

    static boolean on() {
        return CLASSES != null && !CLASSES.isBlank();
    }

    /** The contract's Aiken script ({@code .plutus.json} beside its holder in dsl-aiken's classes), or null without one. */
    static Path scriptFile(String contract) {
        return Path.of(CLASSES).resolve("META-INF/plutus/org/julclang/state/examples/dsl/" + contract + "Validator.plutus.json");
    }

    /** Attaches the leg to {@code f}'s validator harness, when it is on and {@code f} is an M1 contract of examples/dsl. */
    static void attach(FourWay f) {
        if (!on() || !FourWay.PKG.equals(f.pkg) || !M1.contains(f.name)) return;
        if (!Files.exists(scriptFile(f.name))) {
            throw new IllegalStateException("ADR-0026 Aiken leg: no Aiken script for " + f.name + " at " + scriptFile(f.name)
                    + " (examples:dsl-aiken was not built)");
        }
        String cborHex;
        try {
            cborHex = new ObjectMapper().readTree(Files.readString(scriptFile(f.name))).get("cborHex").asText();
            // #234 D65: the hand-off's script paired with the Aiken description the leg's coverage reads, before any params
            // or caching (a generated program's script, built by the toolchain, has no hand-off to pair).
            pairedHash(f.name, Files.readString(descriptionFile(f.name)), cborHex);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        observe(f, cborHex, f.name, null);
    }

    /** Per generated program's leg, all programs together: contexts, Aiken accepted, Aiken refused, (unused). */
    static final String GENERATED = "generated";

    /**
     * #242 r13 C200: one plan run's contexts of its generated program (its key, {@link GeneratedContracts#aikenProgram})
     * evaluated on both validators, those the Aiken validator accepted, and those it refused (review C9 on #242: coverage
     * per program). It belongs to the thread that runs the plan ({@link #PAIRED}, opened by {@link #beginPaired} and
     * removed by {@link #endPaired} in a {@code finally}), and only that thread's observations count in it: another run of
     * the same program, overlapping on another thread, keeps its own. {@link FiveWayFuzzTest} merges it into the seed or
     * the saved-case aggregate. (r12 read a JVM-wide counter before and after a run: an overlapping run's contexts leaked
     * into the difference.)
     */
    static final class Paired {
        final String program;
        long contexts, accepted, refused;

        Paired(String program) {
            this.program = program;
        }

        /** Contexts on both validators, Aiken accepted, Aiken refused. */
        long[] counts() {
            return new long[]{contexts, accepted, refused};
        }
    }

    /** The plan run open on this thread ({@link Paired}), or none. */
    static final ThreadLocal<Paired> PAIRED = new ThreadLocal<>();

    /**
     * Contexts of a generated program observed on a thread with no open run of that program (C200): compared like any other
     * (a disagreement is still a mismatch), but nobody's coverage.
     */
    static final java.util.concurrent.atomic.AtomicLong PAIRED_UNSCOPED = new java.util.concurrent.atomic.AtomicLong();

    /** Opens this thread's run of {@code program} ({@link Paired}); one at a time per thread. */
    static Paired beginPaired(String program) {
        Paired open = PAIRED.get();
        if (open != null) throw new IllegalStateException("a run of " + open.program + " is already open on this thread");
        Paired p = new Paired(program);
        PAIRED.set(p);
        return p;
    }

    /** Closes this thread's run {@code p} (in a {@code finally}). */
    static void endPaired(Paired p) {
        if (PAIRED.get() != p) throw new IllegalStateException("the run of " + p.program + " is not the one open on this thread");
        PAIRED.remove();
    }

    /** One context of {@code program} on both validators: counted in this thread's run of it, else unscoped. */
    static void countPaired(String program, boolean aikenAccepted) {
        Paired p = PAIRED.get();
        if (p == null || !p.program.equals(program)) {
            PAIRED_UNSCOPED.incrementAndGet();
            return;
        }
        p.contexts++;
        if (aikenAccepted) p.accepted++;
        else p.refused++;
    }

    /**
     * ADR-0026 M2c: a generated program's Aiken leg in the five-way test ({@link FiveWayFuzzTest}): its Aiken script, built
     * by the toolchain's two phases ({@link AikenToolchain}), evaluated on every context the JuLC validator is, verdicts
     * equal; and on each context the JuLC validator accepts, the ill-typed vectors ({@link #illTyped}). {@code program}
     * names the program its contexts count for ({@link #countPaired}).
     */
    static void attachGenerated(FourWay f, String cborHex, String program) {
        observe(f, cborHex, GENERATED, program);
    }

    /**
     * The ill-typed vectors' tally (I2: Aiken accepts ⇒ JuLC accepts): both refuse; JuLC accepts and Aiken refuses (Aiken
     * decides the shape, JuLC reads only what it uses: allowed); both accept; Aiken accepts and JuLC refuses (a violation,
     * also in {@link #MISMATCHES}).
     */
    static final Map<String, Integer> ILL_TYPED = new ConcurrentHashMap<>();

    /**
     * #242 r12 C171: set only while {@link FiveWayFuzzTest}'s target runs a generated seed's program. {@link #ILL_TYPED},
     * {@link #ILL_TYPED_BY_PLACE} and {@link #FIELDS_VARIED} count only those vectors (the five-way report's generated-seed
     * coverage); every other vector (a saved case's replay, any other test of the JVM) counts in {@link #ILL_TYPED_OTHER},
     * so it can never stand in for that coverage. An I2 violation is a mismatch wherever it happens.
     */
    static final ThreadLocal<Boolean> SEEDED = ThreadLocal.withInitial(() -> false);

    /** The ill-typed vectors outside a generated seed's run ({@link #SEEDED}), by outcome. */
    static final Map<String, Integer> ILL_TYPED_OTHER = new ConcurrentHashMap<>();

    /** The same vectors by place (redeemer, spent datum, output datum, params), nesting depth and outcome. */
    static final Map<String, Integer> ILL_TYPED_BY_PLACE = new ConcurrentHashMap<>();

    private static void observe(FourWay f, String cborHex, String contract, String program) {
        boolean illTyped = program != null;
        Script aiken = script(f.spec, f.params == null ? null : f.java(f.params), cborHex);
        byte[] julcPolicy = f.harness.policy();
        if (Arrays.equals(julcPolicy, aiken.policy())) {
            throw new IllegalStateException(f.name + ": the Aiken and the JuLC script have the same hash: the leg is not the Aiken build");
        }
        f.harness.observer((key, observed, result) -> {
            // The same transaction for both scripts (#234 review C4, C5): only the typed script-hash positions retargeted
            // ({@link ScriptContexts}), never a redeemer or a datum. #234 r12 C187: the context is retargeted as it was
            // observed, never repaired: the harness orders an ordinary transaction's values where it builds it
            // (StateHarness.built); a context a test supplies as data stays as it is, validated whole by retarget, and is
            // evaluated as given by both validators (counted out of ledger order in the tally) when retarget keeps it.
            var tamper = TAMPER.get();
            PlutusData context = tamper == null ? observed : tamper.apply(observed);
            long run = RUN.incrementAndGet();
            PlutusData julcContext = context, aikenContext;
            boolean ordered;
            try {
                aikenContext = ScriptContexts.retarget(context, julcPolicy, aiken.policy());
                ordered = ScriptContexts.valuesInLedgerOrder(context);   // #234 r14: the values only, never the payloads
            } catch (IllegalArgumentException | ClassCastException | IndexOutOfBoundsException untranslatable) {
                // #234 r10 (#253 C132, V602): a context retarget refuses (the script's hash at a position it does not rename, a
                // malformed position, a value out of ledger order naming it) is not guessed: skipped, never counted, and listed.
                String call;
                try {
                    call = arm(contract, key, context);
                } catch (RuntimeException e) {
                    call = key + " (no arm: " + e.getMessage() + ")";
                }
                var capture = CAPTURE.get();
                (capture != null ? capture : LEG_UNTRANSLATED).add(new org.julclang.state.testkit.Untranslated.Skip(contract, testName(), call, run,
                        String.valueOf(untranslatable.getMessage())));
                return;
            }
            EvalResult j = result;
            EvalResult a = ValidatorTest.evaluate(aiken.program(), aikenContext);
            int[] t = TALLY.computeIfAbsent(contract, k -> new int[4]);
            synchronized (t) {
                t[0]++;
                t[a.isSuccess() ? 1 : 2]++;
                if (!ordered) t[3]++;
            }
            if (program != null) countPaired(program, a.isSuccess());   // C200: this thread's run only
            String problem = null;
            if (a.isSuccess() != j.isSuccess()) {
                problem = contract + " " + key + ": the Aiken validator " + (a.isSuccess() ? "ACCEPTS" : "refuses")
                        + " what the JuLC validator " + (j.isSuccess() ? "accepts" : "refuses") + " (Aiken traces " + a.traces()
                        + ", JuLC traces " + j.traces() + ")";
            }
            if (problem == null && RAW && a.isSuccess() && j.isSuccess()) {
                String arm = arm(contract, key, julcContext);
                if (RAW_DONE.add(arm)) raw(contract, arm, aiken, f.harness.program(), julcContext, julcPolicy);
            }
            if (problem != null) {
                MISMATCHES.add(problem);
                throw new AssertionError("ADR-0026 verdict equality (four-way Aiken leg): " + problem);
            }
            if (illTyped && j.isSuccess()) illTyped(f, contract + " " + key, julcContext, f.harness.program(), aiken, julcPolicy, cborHex);
        });
    }

    // ------------------------------------------------------------------ ill-typed vectors (ADR-0026 I2, M2c)

    /** How deep the ill-typed variants go into a value (review C10/R7 on #242: nested positions, three levels). */
    static final int DEPTH = 3;

    /**
     * The ill-typed vectors of an accepted context ({@link #variants}, to {@link #DEPTH} levels): its redeemer; the datum
     * it spends, in the spending input only (the script info's datum and the resolved input's inline datum, never another
     * output that happens to hold an equal datum; review C5 on #242); each output's inline datum; and, for a contract with
     * params, the params both scripts are applied to (review C10/R7). The rule is I2's: whenever the Aiken validator
     * accepts a vector, the JuLC validator accepts it too (a .jsc contract's Aiken script decides the whole shape it
     * decodes; JuLC's reads what it uses). Reads' reference inputs are not varied: the generator makes no read (#105).
     */
    private static void illTyped(FourWay f, String key, PlutusData context, Program julc, Script aiken, byte[] julcPolicy, String aikenHex) {
        var c = (PlutusData.ConstrData) context;
        var fs = c.fields();
        var vectors = new java.util.LinkedHashMap<String, PlutusData>();
        // The redeemer (field 1).
        for (var w : variants(fs.get(1), DEPTH).entrySet()) vectors.put("redeemer" + w.getKey(), with(context, 1, w.getValue()));
        // The spent datum: the script info Spending (Constr 1 [ref, Some(datum)]) and the spending input's own datum.
        if (fs.get(2) instanceof PlutusData.ConstrData si && is(si, 1) && si.fields().get(1) instanceof PlutusData.ConstrData some
                && is(some, 0) && !some.fields().isEmpty()) {
            PlutusData ref = si.fields().get(0), datum = some.fields().get(0);
            var ws = variants(datum, DEPTH);
            for (var w : ws.entrySet()) vectors.put("spent datum" + w.getKey(), spent(context, ref, datum, w.getValue()));
            fieldCoverage(datum, ws.keySet());
        }
        // Each output's inline datum (TxOut Constr 0 [address, value, Constr 2 [d], script]) in the tx info's outputs (field 2).
        var info = (PlutusData.ConstrData) fs.get(0);
        var outs = ((PlutusData.ListData) info.fields().get(2)).items();
        for (int i = 0; i < outs.size(); i++) {
            if (!(outs.get(i) instanceof PlutusData.ConstrData o && o.fields().get(2) instanceof PlutusData.ConstrData od && is(od, 2))) continue;
            for (var w : variants(od.fields().get(0), DEPTH).entrySet()) {
                var newOuts = new ArrayList<>(outs);
                newOuts.set(i, with(o, 2, new PlutusData.ConstrData(2, List.of(w.getValue()))));
                vectors.put("output " + i + " datum" + w.getKey(), with(context, 0, with(info, 2, new PlutusData.ListData(newOuts))));
            }
        }
        for (var v : vectors.entrySet()) {
            EvalResult a = ValidatorTest.evaluate(aiken.program(), ScriptContexts.retarget(v.getValue(), julcPolicy, aiken.policy()));
            judge(key, v.getKey(), a, () -> ValidatorTest.evaluate(julc, v.getValue()));
        }
        // The params: both scripts applied to the same ill-typed params, the context retargeted to each applied hash.
        if (f.params != null) {
            for (ParamsVector pv : paramsVectors(f, aikenHex, julcPolicy)) {
                EvalResult a = ValidatorTest.evaluate(pv.aiken().program(), ScriptContexts.retarget(context, julcPolicy, pv.aiken().policy()));
                judge(key, "params" + pv.label(), a,
                        () -> ValidatorTest.evaluate(pv.julc().program(), ScriptContexts.retarget(context, julcPolicy, pv.julc().policy())));
            }
        }
    }

    /** Tallies one vector's verdicts; an Aiken acceptance with a JuLC refusal is an I2 violation (thrown). */
    private static void judge(String key, String label, EvalResult a, java.util.function.Supplier<EvalResult> julc) {
        EvalResult j = julc.get();
        String outcome = a.isSuccess() ? (j.isSuccess() ? "both accept" : "Aiken accepts, JuLC refuses (I2 violated)")
                : (j.isSuccess() ? "JuLC accepts, Aiken refuses" : "both refuse");
        if (SEEDED.get()) {
            ILL_TYPED.merge(outcome, 1, Integer::sum);
            ILL_TYPED_BY_PLACE.merge(place(label) + ": " + outcome, 1, Integer::sum);
        } else {
            ILL_TYPED_OTHER.merge(outcome, 1, Integer::sum);
        }
        if (a.isSuccess() && !j.isSuccess()) {
            String problem = key + ": the " + label + " vector: the Aiken validator ACCEPTS what the JuLC validator refuses (I2; JuLC traces "
                    + j.traces() + ")";
            MISMATCHES.add(problem);
            throw new AssertionError("ADR-0026 I2 (ill-typed vectors): " + problem);
        }
    }

    /** A vector label's place and depth: {@code redeemer}, {@code spent datum}, {@code output datum} or {@code params}. */
    static String place(String label) {
        String where = label.startsWith("output ") ? "output datum" : label.startsWith("spent datum") ? "spent datum"
                : label.startsWith("params") ? "params" : "redeemer";
        int depth = 0;
        int at = label.indexOf(':');
        if (at >= 0) for (char ch : label.substring(at).toCharArray()) if (ch == '.' || ch == '[' || ch == '{') depth++;
        return where + " depth " + depth;
    }

    /**
     * {@code context} with the datum the spending input holds ({@code from}) replaced by {@code to} in exactly two places:
     * the script info's {@code Some(datum)} and the inline datum of the transaction input whose reference is {@code ref}
     * (the input being spent; review C5 on #242). Every other datum, an equal continuing output's included, is unchanged.
     * The spending input must be among the inputs with that inline datum: anything else is a harness bug, never a vector.
     */
    static PlutusData spent(PlutusData context, PlutusData ref, PlutusData from, PlutusData to) {
        var c = (PlutusData.ConstrData) context;
        var info = (PlutusData.ConstrData) c.fields().get(0);
        var inputs = ((PlutusData.ListData) info.fields().get(0)).items();
        var newInputs = new ArrayList<>(inputs);
        int found = 0;
        for (int i = 0; i < inputs.size(); i++) {
            if (!(inputs.get(i) instanceof PlutusData.ConstrData in) || !in.fields().get(0).equals(ref)) continue;
            var out = (PlutusData.ConstrData) in.fields().get(1);
            if (!(out.fields().get(2) instanceof PlutusData.ConstrData od && is(od, 2) && od.fields().get(0).equals(from))) {
                throw new IllegalStateException("ADR-0026 ill-typed vectors: the spending input " + ref + " does not hold the spent datum inline");
            }
            newInputs.set(i, with(in, 1, with(out, 2, new PlutusData.ConstrData(2, List.of(to)))));
            found++;
        }
        if (found != 1) throw new IllegalStateException("ADR-0026 ill-typed vectors: " + found + " inputs spend " + ref);
        var si = (PlutusData.ConstrData) c.fields().get(2);
        PlutusData withInputs = with(context, 0, with(info, 0, new PlutusData.ListData(newInputs)));
        return with(withInputs, 2, with(si, 1, new PlutusData.ConstrData(0, List.of(to))));
    }

    /**
     * A value's ill-typed variants, by label ({@code ": <path> <variant>"}): the value of another kind; a constructor with
     * a trailing field, of an unknown constructor, or short of its last field; a non-empty list with an item of another
     * kind than its first (an empty list's element type is unknown here, and {@code [0]} may be of it: no vector; review
     * C16 on #242); and, {@code depth} levels down, the same in every field of a constructor (the generated state's later
     * fields too, C16), a list's first two items and a map's first two values (and each of those keys of another kind).
     */
    static Map<String, PlutusData> variants(PlutusData x, int depth) {
        var out = new java.util.LinkedHashMap<String, PlutusData>();
        variants(x, depth, ":", out::put);
        return out;
    }

    private static void variants(PlutusData x, int depth, String path, java.util.function.BiConsumer<String, PlutusData> out) {
        out.accept(path + " of another kind", otherKind(x));
        if (x instanceof PlutusData.ConstrData c) {
            var trailing = new ArrayList<>(c.fields());
            trailing.add(PlutusData.integer(java.math.BigInteger.ZERO));
            // By the full tag (#234 r13 C194, on M2c): a datum or a redeemer may carry any constructor tag.
            out.accept(path + " with a trailing field", new PlutusData.ConstrData(c.constructorTag(), trailing));
            out.accept(path + " of an unknown constructor", new PlutusData.ConstrData(c.constructorTag().add(java.math.BigInteger.valueOf(17)), c.fields()));
            if (!c.fields().isEmpty()) out.accept(path + " short of its last field", new PlutusData.ConstrData(c.constructorTag(), c.fields().subList(0, c.fields().size() - 1)));
            if (depth > 0) {
                for (int i = 0; i < c.fields().size(); i++) {
                    int at = i;
                    variants(c.fields().get(i), depth - 1, path + "." + i, (k, v) -> out.accept(k, with(c, at, v)));
                }
            }
        } else if (x instanceof PlutusData.ListData l) {
            if (!l.items().isEmpty()) {
                var more = new ArrayList<>(l.items());
                more.add(otherKind(l.items().get(0)));
                out.accept(path + " with an item of another kind", new PlutusData.ListData(more));
            }
            if (depth > 0) {
                for (int i = 0; i < Math.min(2, l.items().size()); i++) {
                    int at = i;
                    variants(l.items().get(i), depth - 1, path + "[" + i + "]", (k, v) -> {
                        var items = new ArrayList<>(l.items());
                        items.set(at, v);
                        out.accept(k, new PlutusData.ListData(items));
                    });
                }
            }
        } else if (x instanceof PlutusData.MapData m && depth > 0) {
            for (int i = 0; i < Math.min(2, m.entries().size()); i++) {
                int at = i;
                var en = m.entries().get(i);
                variants(en.value(), depth - 1, path + "{" + i + "}", (k, v) -> {
                    var es = new ArrayList<>(m.entries());
                    es.set(at, new PlutusData.Pair(en.key(), v));
                    out.accept(k, new PlutusData.MapData(es));
                });
                var es = new ArrayList<>(m.entries());
                es.set(at, new PlutusData.Pair(otherKind(en.key()), en.value()));
                out.accept(path + "{" + i + "} key of another kind", new PlutusData.MapData(es));
            }
        }
    }

    /**
     * Per datum arity (the spent state's number of fields), the top-level fields the ill-typed vectors varied (review C16
     * on #242): {@link FiveWayFuzzTest} requires every field of every arity seen to be varied. Generated seeds only (C171).
     */
    static final Map<Integer, java.util.Set<Integer>> FIELDS_VARIED = new ConcurrentHashMap<>();

    private static void fieldCoverage(PlutusData datum, java.util.Set<String> labels) {
        if (!(datum instanceof PlutusData.ConstrData c) || !SEEDED.get()) return;   // C171: a generated seed's only
        var varied = FIELDS_VARIED.computeIfAbsent(c.fields().size(), k -> ConcurrentHashMap.newKeySet());
        var m = java.util.regex.Pattern.compile("^:\\.(\\d+)[ .\\[{]");
        for (String l : labels) {
            var x = m.matcher(l);
            if (x.find()) varied.add(Integer.parseInt(x.group(1)));
        }
    }

    /** The fields of {@link #FIELDS_VARIED} that no vector varied, by arity; empty when every field was. */
    static Map<Integer, java.util.Set<Integer>> fieldsNotVaried() {
        var out = new java.util.TreeMap<Integer, java.util.Set<Integer>>();
        FIELDS_VARIED.forEach((arity, varied) -> {
            var missing = new java.util.TreeSet<Integer>();
            for (int i = 0; i < arity; i++) if (!varied.contains(i)) missing.add(i);
            if (!missing.isEmpty()) out.put(arity, missing);
        });
        return out;
    }

    /** A params vector: its label, and the JuLC and the Aiken script applied to the same ill-typed params. */
    private record ParamsVector(String label, Script julc, Script aiken) {}

    private static final Map<String, List<ParamsVector>> PARAMS_VECTORS = new ConcurrentHashMap<>();

    /**
     * The params vectors of {@code f}'s program (two levels of {@link #variants} of its params' data), each script applied
     * to them once and kept. The JuLC script applied to the good params must be the harness's (its hash), so that the
     * vectors vary the params and nothing else.
     */
    @SuppressWarnings({"rawtypes", "unchecked"})
    private static List<ParamsVector> paramsVectors(FourWay f, String aikenHex, byte[] julcPolicy) {
        PlutusData good = StateHarness.data(f.java(f.params));
        String julcHex = org.julclang.state.runtime.ValidatorScripts.output(f.spec.validatorClass()).cborHex();
        return PARAMS_VECTORS.computeIfAbsent(julcHex + "|" + aikenHex + "|" + good, k -> {
            Script julcGood = applied(f.spec, julcHex, good);
            if (!Arrays.equals(julcGood.policy(), julcPolicy)) {
                throw new IllegalStateException(f.name + ": the JuLC script applied to its params is not the harness's script");
            }
            var out = new ArrayList<ParamsVector>();
            for (var w : variants(good, 2).entrySet()) {
                out.add(new ParamsVector(w.getKey(), applied(f.spec, julcHex, w.getValue()), applied(f.spec, aikenHex, w.getValue())));
            }
            return List.copyOf(out);
        });
    }

    /** {@code cborHex} (an unapplied script) applied to the params {@code data}, decoded, with its hash. */
    @SuppressWarnings({"rawtypes", "unchecked"})
    private static Script applied(ContractSpec spec, String cborHex, PlutusData data) {
        try {
            var s = new ContractSpec<>(spec.name(), spec.validatorClass(), spec.stateClass(), spec.minAda(), spec.maxDatumBytes(),
                    spec.maxValidityMs(), spec.stakeSelf(), cborHex, spec.mapFields(), spec.keyed());
            var applied = StateContractHandle.scriptFor(s, data);
            return new Script(UplcFlatDecoder.decodeProgram(unwrap(HexFormat.of().parseHex(applied.getCborHex()))), applied.getScriptHash());
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    static PlutusData otherKind(PlutusData x) {
        return x instanceof PlutusData.IntData ? PlutusData.bytes(new byte[0]) : PlutusData.integer(java.math.BigInteger.ZERO);
    }

    static PlutusData with(PlutusData c, int i, PlutusData x) {
        var cc = (PlutusData.ConstrData) c;
        var fs = new ArrayList<>(cc.fields());
        fs.set(i, x);
        return new PlutusData.ConstrData(cc.constructorTag(), fs);
    }

    /** Whether {@code c}'s constructor tag is {@code tag}, by the full tag (#234 r13 C194: tag() refuses one outside an int). */
    static boolean is(PlutusData.ConstrData c, int tag) {
        return c.constructorTag().equals(java.math.BigInteger.valueOf(tag));
    }

    @SuppressWarnings({"rawtypes", "unchecked"})
    private static Script script(ContractSpec spec, Object params, String cborHex) {
        String key = spec.name() + "|" + cborHex + (params == null ? "" : "|" + StateHarness.data(params));
        return SCRIPTS.computeIfAbsent(key, k -> {
            try {
                var aikenSpec = new ContractSpec<>(spec.name(), spec.validatorClass(), spec.stateClass(), spec.minAda(), spec.maxDatumBytes(),
                        spec.maxValidityMs(), spec.stakeSelf(), cborHex, spec.mapFields(), spec.keyed());
                var s = StateContractHandle.scriptFor(aikenSpec, params);
                return new Script(UplcFlatDecoder.decodeProgram(unwrap(HexFormat.of().parseHex(s.getCborHex()))), s.getScriptHash());
            } catch (Exception e) {
                throw new IllegalStateException(e);
            }
        });
    }

    /** The per-contract tally, for the report. */
    static Map<String, int[]> tally() {
        return new TreeMap<>(TALLY);
    }

    /** The flat program inside the (double) CBOR byte-string wrapping of a {@code .plutus.json} {@code cborHex}. */
    static byte[] unwrap(byte[] cbor) {
        byte[] once = unwrapOne(cbor);
        try {
            return unwrapOne(once);
        } catch (IllegalArgumentException single) {
            return once;
        }
    }

    private static byte[] unwrapOne(byte[] b) {
        int major = (b[0] & 0xff) >> 5, info = b[0] & 0x1f;
        if (major != 2) throw new IllegalArgumentException("not a CBOR byte string");
        int off;
        long len;
        if (info < 24) { len = info; off = 1; }
        else if (info == 24) { len = b[1] & 0xff; off = 2; }
        else if (info == 25) { len = ((b[1] & 0xff) << 8) | (b[2] & 0xff); off = 3; }
        else if (info == 26) { len = ((long) (b[1] & 0xff) << 24) | ((b[2] & 0xff) << 16) | ((b[3] & 0xff) << 8) | (b[4] & 0xff); off = 5; }
        else throw new IllegalArgumentException("unsupported CBOR length");
        if (off + len != b.length) throw new IllegalArgumentException("trailing bytes");
        return Arrays.copyOfRange(b, off, b.length);
    }
}
