package org.julclang.state.toolchain;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.julclang.core.PlutusData;
import org.julclang.core.Program;
import org.julclang.core.flat.UplcFlatDecoder;
import org.julclang.state.runtime.ContractSpec;
import org.julclang.state.runtime.StateContractHandle;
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
    static final List<String> MISMATCHES = java.util.Collections.synchronizedList(new ArrayList<>());

    private record Script(Program program, byte[] policy) {}

    private static final Map<String, Script> SCRIPTS = new ConcurrentHashMap<>();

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
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        observe(f, cborHex, f.name, false);
    }

    /** Per generated program's leg: contexts, Aiken accepted, Aiken refused, (unused). */
    static final String GENERATED = "generated";

    /**
     * ADR-0026 M2c: a generated program's Aiken leg in the five-way test ({@link FiveWayFuzzTest}): its Aiken script, built
     * by the toolchain's two phases ({@link AikenToolchain}), evaluated on every context the JuLC validator is, verdicts
     * equal; and on each context the JuLC validator accepts, the ill-typed vectors ({@link #illTyped}).
     */
    static void attachGenerated(FourWay f, String cborHex) {
        observe(f, cborHex, GENERATED, true);
    }

    /**
     * The ill-typed vectors' tally (I2: Aiken accepts ⇒ JuLC accepts): both refuse; JuLC accepts and Aiken refuses (Aiken
     * decides the shape, JuLC reads only what it uses: allowed); both accept; Aiken accepts and JuLC refuses (a violation,
     * also in {@link #MISMATCHES}).
     */
    static final Map<String, Integer> ILL_TYPED = new ConcurrentHashMap<>();

    private static void observe(FourWay f, String cborHex, String contract, boolean illTyped) {
        Script aiken = script(f.spec, f.params == null ? null : f.java(f.params), cborHex);
        byte[] julcPolicy = f.harness.policy();
        if (Arrays.equals(julcPolicy, aiken.policy())) {
            throw new IllegalStateException(f.name + ": the Aiken and the JuLC script have the same hash: the leg is not the Aiken build");
        }
        f.harness.observer((key, context, result) -> {
            // The same transaction for both scripts (#234 review C4, C5): values in ledger order, and only the typed
            // script-hash positions retargeted ({@link ScriptContexts}), never a redeemer or a datum.
            PlutusData julcContext = ScriptContexts.ledgerOrdered(context);
            boolean ordered = julcContext.equals(context);
            EvalResult j = ordered ? result : ValidatorTest.evaluate(f.harness.program(), julcContext);
            EvalResult a = ValidatorTest.evaluate(aiken.program(), ScriptContexts.retarget(julcContext, julcPolicy, aiken.policy()));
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
            if (problem != null) {
                MISMATCHES.add(problem);
                throw new AssertionError("ADR-0026 verdict equality (four-way Aiken leg): " + problem);
            }
            if (illTyped && j.isSuccess()) illTyped(f, contract + " " + key, julcContext, f.harness.program(), aiken, julcPolicy);
        });
    }

    // ------------------------------------------------------------------ ill-typed vectors (ADR-0026 I2, M2c)

    /**
     * The ill-typed vectors of an accepted context: its redeemer, the datum it spends (wherever the context holds it: the
     * script info and the spent input) and each output's inline datum, each with a trailing field, an unknown constructor,
     * and one field of another kind (the first four fields in turn). The rule is I2's: whenever the Aiken validator accepts
     * a vector, the JuLC validator accepts it too (a .jsc contract's Aiken script decides the whole shape it decodes; JuLC's
     * reads what it uses).
     */
    private static void illTyped(FourWay f, String key, PlutusData context, Program julc, Script aiken, byte[] julcPolicy) {
        var c = (PlutusData.ConstrData) context;
        var fs = c.fields();
        var vectors = new java.util.LinkedHashMap<String, PlutusData>();
        // The redeemer (field 1).
        for (var w : wrongs(fs.get(1)).entrySet()) vectors.put("redeemer " + w.getKey(), with(context, 1, w.getValue()));
        // The spent datum: the script info Spending (Constr 1 [ref, Some(datum)]), replaced wherever it occurs as an inline datum.
        if (fs.get(2) instanceof PlutusData.ConstrData si && si.tag() == 1 && si.fields().get(1) instanceof PlutusData.ConstrData some
                && some.tag() == 0 && !some.fields().isEmpty()) {
            PlutusData datum = some.fields().get(0);
            for (var w : wrongs(datum).entrySet()) vectors.put("spent datum " + w.getKey(), replace(context, datum, w.getValue()));
        }
        // Each output's inline datum (TxOut Constr 0 [address, value, Constr 2 [d], script]) in the tx info's outputs (field 2).
        var info = (PlutusData.ConstrData) fs.get(0);
        var outs = ((PlutusData.ListData) info.fields().get(2)).items();
        for (int i = 0; i < outs.size(); i++) {
            if (!(outs.get(i) instanceof PlutusData.ConstrData o && o.fields().get(2) instanceof PlutusData.ConstrData od && od.tag() == 2)) continue;
            for (var w : wrongs(od.fields().get(0)).entrySet()) {
                var newOuts = new ArrayList<>(outs);
                newOuts.set(i, with(o, 2, new PlutusData.ConstrData(2, List.of(w.getValue()))));
                vectors.put("output " + i + " datum " + w.getKey(), with(context, 0, with(info, 2, new PlutusData.ListData(newOuts))));
            }
        }
        for (var v : vectors.entrySet()) {
            EvalResult a = ValidatorTest.evaluate(aiken.program(), ScriptContexts.retarget(v.getValue(), julcPolicy, aiken.policy()));
            if (!a.isSuccess()) {
                // Only an Aiken acceptance obliges the JuLC verdict; JuLC's is still tallied (stricter or not).
                ILL_TYPED.merge(ValidatorTest.evaluate(julc, v.getValue()).isSuccess() ? "JuLC accepts, Aiken refuses" : "both refuse", 1, Integer::sum);
                continue;
            }
            EvalResult j = ValidatorTest.evaluate(julc, v.getValue());
            if (j.isSuccess()) {
                ILL_TYPED.merge("both accept", 1, Integer::sum);
            } else {
                ILL_TYPED.merge("Aiken accepts, JuLC refuses (I2 violated)", 1, Integer::sum);
                String problem = key + ": the " + v.getKey() + " vector: the Aiken validator ACCEPTS what the JuLC validator refuses (I2; JuLC traces "
                        + j.traces() + ")";
                MISMATCHES.add(problem);
                throw new AssertionError("ADR-0026 I2 (ill-typed vectors): " + problem);
            }
        }
    }

    /** A constructor's ill-typed variants: a trailing field, an unknown constructor, each of its first four fields of another kind. */
    static Map<String, PlutusData> wrongs(PlutusData d) {
        var out = new java.util.LinkedHashMap<String, PlutusData>();
        if (!(d instanceof PlutusData.ConstrData c)) return out;
        var trailing = new ArrayList<>(c.fields());
        trailing.add(PlutusData.integer(java.math.BigInteger.ZERO));
        out.put("with a trailing field", new PlutusData.ConstrData(c.tag(), trailing));
        out.put("of an unknown constructor", new PlutusData.ConstrData(c.tag() + 17, c.fields()));
        for (int i = 0; i < Math.min(4, c.fields().size()); i++) out.put("with field " + i + " of another kind", with(c, i, otherKind(c.fields().get(i))));
        return out;
    }

    static PlutusData otherKind(PlutusData x) {
        return x instanceof PlutusData.IntData ? PlutusData.bytes(new byte[0]) : PlutusData.integer(java.math.BigInteger.ZERO);
    }

    static PlutusData with(PlutusData c, int i, PlutusData x) {
        var cc = (PlutusData.ConstrData) c;
        var fs = new ArrayList<>(cc.fields());
        fs.set(i, x);
        return new PlutusData.ConstrData(cc.tag(), fs);
    }

    /** {@code d} with every occurrence of {@code from} replaced by {@code to}. */
    static PlutusData replace(PlutusData d, PlutusData from, PlutusData to) {
        if (d.equals(from)) return to;
        return switch (d) {
            case PlutusData.ConstrData c -> new PlutusData.ConstrData(c.tag(), c.fields().stream().map(x -> replace(x, from, to)).toList());
            case PlutusData.ListData l -> new PlutusData.ListData(l.items().stream().map(x -> replace(x, from, to)).toList());
            case PlutusData.MapData m -> new PlutusData.MapData(m.entries().stream()
                    .map(e -> new PlutusData.Pair(replace(e.key(), from, to), replace(e.value(), from, to))).toList());
            default -> d;
        };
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
