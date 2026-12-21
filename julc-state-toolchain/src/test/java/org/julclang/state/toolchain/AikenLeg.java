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
        return contract + " " + key.replaceAll(" .*", "") + " " + (r instanceof PlutusData.ConstrData c ? "#" + c.tag() : "?");
    }

    /** D12's refuse-more classes an edit can reach: the own state's or a read state's datum decoded at entry. */
    static String refuseMoreClass(RawContexts.Variant v, PlutusData context) {
        var m = java.util.regex.Pattern.compile("^(inputs|reference inputs) (\\d+): resolved datum (tag 3|field replaced by .*)$").matcher(v.name());
        if (!m.matches()) return null;
        if (m.group(1).equals("reference inputs")) return "D12 class 1/2: a read state decoded at entry";
        var sc = (PlutusData.ConstrData) context;
        var info = (PlutusData.ConstrData) sc.fields().get(0);
        var purpose = (PlutusData.ConstrData) sc.fields().get(2);
        if (purpose.tag() != 1) return null;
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
        Script aiken = script(f.spec, f.params == null ? null : f.java(f.params));
        byte[] julcPolicy = f.harness.policy();
        if (Arrays.equals(julcPolicy, aiken.policy())) {
            throw new IllegalStateException(f.name + ": the Aiken and the JuLC script have the same hash: the leg is not the Aiken build");
        }
        String contract = f.name;
        f.harness.observer((key, context, result) -> {
            // The same transaction for both scripts (#234 review C4, C5): values in ledger order, and only the typed
            // script-hash positions retargeted ({@link ScriptContexts}), never a redeemer or a datum.
            // #234 r11 C184: the structural checks come first, inside the skip-and-report boundary: ledgerOrdered refuses a
            // malformed value (never repairing it), and only a well-formed value merely out of order is put in ledger order
            // (the ledger holds no other; such a vector is re-evaluated in order below and its difference reported).
            long run = RUN.incrementAndGet();
            PlutusData julcContext, aikenContext;
            try {
                julcContext = ScriptContexts.ledgerOrdered(context);
                aikenContext = ScriptContexts.retarget(julcContext, julcPolicy, aiken.policy());
            } catch (IllegalArgumentException | ClassCastException | IndexOutOfBoundsException untranslatable) {
                // #234 r10 (#253 C132, V602): a context retarget refuses (the script's hash at a position it does not rename, a
                // malformed position, a value out of ledger order naming it) is not guessed: skipped, never counted, and listed.
                String call;
                try {
                    call = arm(contract, key, context);
                } catch (RuntimeException e) {
                    call = key + " (no arm: " + e.getMessage() + ")";
                }
                LEG_UNTRANSLATED.add(new org.julclang.state.testkit.Untranslated.Skip(contract, testName(), call, run,
                        String.valueOf(untranslatable.getMessage())));
                return;
            }
            boolean ordered = julcContext.equals(context);
            EvalResult j = ordered ? result : ValidatorTest.evaluate(f.harness.program(), julcContext);
            EvalResult a = ValidatorTest.evaluate(aiken.program(), aikenContext);
            int[] t = TALLY.computeIfAbsent(contract, k -> new int[4]);
            synchronized (t) {
                t[0]++;
                t[a.isSuccess() ? 1 : 2]++;
                if (!ordered) t[3]++;
            }
            String problem = null;
            if (!ordered && j.isSuccess() != result.isSuccess()) {
                problem = contract + " " + key + ": the vector's transaction is not in ledger order, and in ledger order the JuLC validator "
                        + (j.isSuccess() ? "accepts" : "refuses") + " it";
            } else if (a.isSuccess() != j.isSuccess()) {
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
        });
    }

    @SuppressWarnings({"rawtypes", "unchecked"})
    private static Script script(ContractSpec spec, Object params) {
        String key = spec.name() + (params == null ? "" : "|" + StateHarness.data(params));
        return SCRIPTS.computeIfAbsent(key, k -> {
            try {
                String cborHex = new ObjectMapper().readTree(Files.readString(scriptFile(spec.name()))).get("cborHex").asText();
                // #234 D65: the hand-off's script paired with the Aiken description the leg's coverage reads, before any
                // params or caching; the spec then carries the description's hash (StateContractHandle checks it again).
                String hash = pairedHash(spec.name(), Files.readString(descriptionFile(spec.name())), cborHex);
                var aikenSpec = new ContractSpec<>(spec.name(), spec.validatorClass(), spec.stateClass(), spec.minAda(), spec.maxDatumBytes(),
                        spec.maxValidityMs(), spec.stakeSelf(), cborHex, spec.mapFields(), spec.keyed()).scriptHash(hash);
                var s = StateContractHandle.scriptFor(aikenSpec, params);
                return new Script(UplcFlatDecoder.decodeProgram(unwrap(HexFormat.of().parseHex(s.getCborHex()))), s.getScriptHash());
            } catch (IOException e) {
                throw new UncheckedIOException(e);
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
