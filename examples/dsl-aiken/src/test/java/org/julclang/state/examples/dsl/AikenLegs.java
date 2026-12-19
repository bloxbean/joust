package org.julclang.state.examples.dsl;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.julclang.core.PlutusData;
import org.julclang.core.Program;
import org.julclang.core.flat.UplcFlatDecoder;
import org.julclang.state.runtime.ContractSpec;
import org.julclang.state.runtime.StateContractHandle;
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
import java.util.TreeMap;
import java.util.concurrent.ConcurrentHashMap;

/**
 * ADR-0026 D10's two legs: every transaction a test evaluates on a contract's Aiken validator (this module's build) is
 * also evaluated on its JuLC validator (examples/dsl's build, read by path), and the verdicts must be equal.
 * <p>
 * {@link #of} is {@code StateHarness.of} for the scenario tests this module copies from examples/dsl and the Java examples
 * (build.gradle's {@code copyScenarios}): the harness it returns evaluates the Aiken script, and its observer runs the JuLC
 * script on the same script context with the script's own hash (policy id, address credential, purpose) replaced by the
 * JuLC script's. That is the only difference between the two transactions: everything else, the redeemers, datums, the
 * other inputs and outputs, is the same bytes. Equal verdicts per script evaluation (each spend and the mint), and with
 * traces on both sides, the same failing check or {@code require} key.
 * <p>
 * Mutation runs ({@link AikenMutationTest}) set {@link #override} to a mutant Aiken script and {@link #collect}, so that a
 * mismatch is recorded rather than thrown (some scenario tests catch nothing, others assert).
 */
public final class AikenLegs {
    private AikenLegs() {}

    static final Path JULC_CLASSES = Path.of(prop("joust.julc.classes"));
    static final Path AIKEN_CLASSES = Path.of(prop("joust.aiken.classes"));
    static final ObjectMapper JSON = new ObjectMapper();

    /**
     * The project the processor built and kept (ADR-0026 D5): {@code <work>/project-<random>}, one per build. The build
     * empties the work directory before each compile, so there is exactly one.
     */
    static java.nio.file.Path keptProject() {
        java.nio.file.Path work = java.nio.file.Path.of(prop("joust.aiken.work"));
        try (var s = java.nio.file.Files.list(work)) {
            var dirs = s.filter(p -> java.nio.file.Files.isDirectory(p) && p.getFileName().toString().startsWith("project-")).toList();
            if (dirs.size() != 1) throw new IllegalStateException("expected one kept project in " + work + ", found " + dirs);
            return dirs.get(0);
        } catch (java.io.IOException e) {
            throw new java.io.UncheckedIOException(e);
        }
    }

    static String prop(String name) {
        String v = System.getProperty(name);
        if (v == null) throw new IllegalStateException("system property " + name + " is not set (examples/dsl-aiken/build.gradle sets it)");
        return v;
    }

    /** One script evaluation on both legs. */
    public record Run(String contract, String key, String call, boolean aiken, boolean julc, String aikenTrace, String julcTrace,
                      long aikenCpu, long aikenMem, long julcCpu, long julcMem) {
        boolean agree() {
            return aiken == julc;
        }

        boolean tracesCompared() {
            return !aiken && !julc && aikenTrace != null && julcTrace != null;
        }
    }

    /** Every evaluation of this JVM, in order (a test reads its own slice of it). */
    public static final List<Run> RUNS = java.util.Collections.synchronizedList(new ArrayList<>());
    /** The verdict mismatches; in a normal run, every one also failed its test. */
    public static final List<String> MISMATCHES = java.util.Collections.synchronizedList(new ArrayList<>());

    /** Mutation runs: the contract (simple name) whose Aiken script is replaced, and the replacement (CBOR hex). */
    static volatile Map<String, String> override = Map.of();
    /** Mutation runs: record mismatches instead of throwing. */
    static volatile boolean collect = false;

    private record Leg(Program program, byte[] policy) {}

    private static final Map<String, Leg> JULC = new ConcurrentHashMap<>();

    public static <S> StateHarness<S> of(ContractSpec<S> spec) {
        return of(spec, null);
    }

    public static <S> StateHarness<S> of(ContractSpec<S> spec, Object params) {
        ContractSpec<S> aikenSpec = spec;
        String mutant = override.get(spec.name());
        if (mutant != null) aikenSpec = withScript(spec, mutant);
        StateHarness<S> h = params == null ? StateHarness.of(aikenSpec) : StateHarness.of(aikenSpec, params);
        Leg julc = julcLeg(spec, params);
        byte[] aikenPolicy = h.policy();
        if (Arrays.equals(aikenPolicy, julc.policy())) {
            throw new IllegalStateException(spec.name() + ": the Aiken and the JuLC script have the same hash: the Aiken leg is not the Aiken build");
        }
        String contract = spec.name();
        h.observer((key, context, result) -> {
            EvalResult j = ValidatorTest.evaluate(julc.program(), substitute(context, aikenPolicy, julc.policy()));
            Run run = new Run(contract, key, call(spec.validatorClass(), key, context), result.isSuccess(), j.isSuccess(), lastTrace(result), lastTrace(j),
                    result.budgetConsumed().cpuSteps(), result.budgetConsumed().memoryUnits(), j.budgetConsumed().cpuSteps(), j.budgetConsumed().memoryUnits());
            RUNS.add(run);
            String problem = null;
            if (!run.agree()) {
                problem = contract + " " + key + ": the Aiken validator " + (run.aiken() ? "ACCEPTS" : "refuses") + " what the JuLC validator "
                        + (run.julc() ? "accepts" : "refuses") + " (Aiken: " + describe(result) + "; JuLC: " + describe(j) + ")";
            } else if (run.tracesCompared() && !traceClass(run.aikenTrace()).equals(traceClass(run.julcTrace()))) {
                problem = contract + " " + key + ": both refuse, with different checks: Aiken traces \"" + run.aikenTrace()
                        + "\", JuLC \"" + run.julcTrace() + "\"";
            }
            if (problem != null) {
                MISMATCHES.add(problem);
                if (!collect) throw new AssertionError("ADR-0026 verdict equality: " + problem);
            }
        });
        return h;
    }

    /**
     * The call a script evaluation is: the redeemer's constructor, named by the validator's {@code Lifecycle} (mint) or
     * {@code Calls} (spend) variant in declaration order ({@code CreateInstance}, {@code Increment}, …).
     */
    static String call(Class<?> validator, String key, PlutusData context) {
        if (!(context instanceof PlutusData.ConstrData sc) || sc.fields().size() < 2 || !(sc.fields().get(1) instanceof PlutusData.ConstrData r)) {
            return key;
        }
        String family = key.equals("MINT") ? "Lifecycle" : key.startsWith("SPEND") ? "Calls" : null;
        if (family == null) return key;
        for (Class<?> n : validator.getDeclaredClasses()) {
            if (n.getSimpleName().equals(family) && n.isSealed()) {
                Class<?>[] variants = n.getPermittedSubclasses();
                return r.tag() < variants.length ? variants[r.tag()].getSimpleName() : family + "#" + r.tag();
            }
        }
        return family + "#" + r.tag();
    }

    /** {@code spec} with its script given (as a described contract's is), for a mutant. */
    static <S> ContractSpec<S> withScript(ContractSpec<S> spec, String cborHex) {
        return new ContractSpec<>(spec.name(), spec.validatorClass(), spec.stateClass(), spec.minAda(), spec.maxDatumBytes(),
                spec.maxValidityMs(), spec.stakeSelf(), cborHex, spec.mapFields(), spec.keyed());
    }

    /** examples/dsl's JuLC script for {@code spec}'s contract, with {@code params} applied. */
    private static Leg julcLeg(ContractSpec<?> spec, Object params) {
        String key = spec.name() + (params == null ? "" : "|" + StateHarness.data(params));
        return JULC.computeIfAbsent(key, k -> {
            var julcSpec = withScript(spec, julcCborHex(spec.name()));
            var script = StateContractHandle.scriptFor(julcSpec, params);
            try {
                return new Leg(UplcFlatDecoder.decodeProgram(unwrap(HexFormat.of().parseHex(script.getCborHex()))), script.getScriptHash());
            } catch (Exception e) {
                throw new IllegalStateException(e);
            }
        });
    }

    /** The JuLC validator's {@code .plutus.json} {@code cborHex} for contract {@code name}, from examples/dsl's classes. */
    static String julcCborHex(String name) {
        return cborHex(JULC_CLASSES, name);
    }

    /** The Aiken validator's (this module's classes). */
    static String aikenCborHex(String name) {
        return cborHex(AIKEN_CLASSES, name);
    }

    static String cborHex(Path classes, String name) {
        Path f = classes.resolve("META-INF/plutus/org/julclang/state/examples/dsl/" + name + "Validator.plutus.json");
        try {
            return JSON.readTree(Files.readString(f)).get("cborHex").asText();
        } catch (IOException e) {
            throw new UncheckedIOException("no script " + f, e);
        }
    }

    /** The flat program inside the double CBOR byte-string wrapping of a {@code .plutus.json} {@code cborHex}. */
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

    /**
     * {@code d} with every byte string equal to {@code from} replaced by {@code to}. A map whose keys were in ascending
     * order (a ledger Value, the redeemer map) is sorted again afterwards, as the ledger would hold it.
     */
    static PlutusData substitute(PlutusData d, byte[] from, byte[] to) {
        return switch (d) {
            case PlutusData.BytesData b -> Arrays.equals(b.value(), from) ? new PlutusData.BytesData(to.clone()) : b;
            case PlutusData.IntData i -> i;
            case PlutusData.ListData l -> new PlutusData.ListData(l.items().stream().map(x -> substitute(x, from, to)).toList());
            case PlutusData.ConstrData c -> new PlutusData.ConstrData(c.tag(), c.fields().stream().map(x -> substitute(x, from, to)).toList());
            case PlutusData.MapData m -> {
                boolean sorted = ascending(m.entries());
                var entries = new ArrayList<PlutusData.Pair>();
                boolean changed = false;
                for (var p : m.entries()) {
                    var k = substitute(p.key(), from, to);
                    changed |= k != p.key();
                    entries.add(new PlutusData.Pair(k, substitute(p.value(), from, to)));
                }
                if (sorted && changed) entries.sort((x, y) -> compareKeys(x.key(), y.key()));
                yield new PlutusData.MapData(entries);
            }
        };
    }

    private static boolean ascending(List<PlutusData.Pair> entries) {
        for (int i = 1; i < entries.size(); i++) {
            if (!(entries.get(i - 1).key() instanceof PlutusData.BytesData) || !(entries.get(i).key() instanceof PlutusData.BytesData)) return false;
            if (compareKeys(entries.get(i - 1).key(), entries.get(i).key()) >= 0) return false;
        }
        return !entries.isEmpty();
    }

    private static int compareKeys(PlutusData a, PlutusData b) {
        if (a instanceof PlutusData.BytesData x && b instanceof PlutusData.BytesData y) return Arrays.compareUnsigned(x.value(), y.value());
        return 0;
    }

    static String lastTrace(EvalResult r) {
        List<String> t = r.traces();
        return t == null || t.isEmpty() ? null : t.get(t.size() - 1);
    }

    /**
     * What a refusal trace names: a {@code require} key or message, or a validator check's name. JuLC's traced checks and
     * Aiken's {@code debug.check} trace the bare name; a {@code require} traces its key on both sides.
     */
    static String traceClass(String trace) {
        String t = trace.strip();
        int nl = t.indexOf('\n');
        return nl < 0 ? t : t.substring(0, nl);
    }

    static String describe(EvalResult r) {
        String s = r.isSuccess() ? "accepted" : (r instanceof EvalResult.Failure f ? "refused: " + f.error() : "refused: " + r.getClass().getSimpleName());
        String t = lastTrace(r);
        return t == null ? s : s + ", trace \"" + t + "\"";
    }

    /** Runs per contract, accepted/refused/traces compared, for the reports. */
    static Map<String, int[]> tally(List<Run> runs) {
        var out = new TreeMap<String, int[]>();
        for (Run r : runs) {
            int[] t = out.computeIfAbsent(r.contract(), k -> new int[4]);
            t[0]++;
            if (r.aiken()) t[1]++;
            else t[2]++;
            if (r.tracesCompared()) t[3]++;
        }
        return out;
    }
}
