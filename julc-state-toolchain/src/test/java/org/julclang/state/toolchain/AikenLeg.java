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
    /** The M2 contracts examples:dsl-aiken builds (ADR-0026 §8; Shop is M4's, TwinReader M3's; Inbox and Treasury use only M2 features). */
    static final Set<String> M2 = Set.of("Crowdfund", "StdBytes", "Coins", "Wards", "Dex", "Pot", "Council", "Ratio", "Stash",
            "StashReader", "Tips", "Tipper", "Stall", "Kiosk", "Inbox", "Treasury");
    /** Every contract with an Aiken leg. */
    static final Set<String> BUILT = union(M1, M2);

    private static Set<String> union(Set<String> a, Set<String> b) {
        var u = new java.util.HashSet<>(a);
        u.addAll(b);
        return Set.copyOf(u);
    }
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
        if (!on() || !FourWay.PKG.equals(f.pkg) || !BUILT.contains(f.name)) return;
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
            PlutusData julcContext = ScriptContexts.ledgerOrdered(context);
            boolean ordered = julcContext.equals(context);
            EvalResult j = ordered ? result : ValidatorTest.evaluate(f.harness.program(), julcContext);
            EvalResult a = ValidatorTest.evaluate(aiken.program(), ScriptContexts.retargetWithRuntime(julcContext, julcPolicy, aiken.policy()));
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
        });
    }

    @SuppressWarnings({"rawtypes", "unchecked"})
    private static Script script(ContractSpec spec, Object params) {
        String key = spec.name() + (params == null ? "" : "|" + StateHarness.data(params));
        return SCRIPTS.computeIfAbsent(key, k -> {
            try {
                String cborHex = new ObjectMapper().readTree(Files.readString(scriptFile(spec.name()))).get("cborHex").asText();
                var aikenSpec = new ContractSpec<>(spec.name(), spec.validatorClass(), spec.stateClass(), spec.minAda(), spec.maxDatumBytes(),
                        spec.maxValidityMs(), spec.stakeSelf(), cborHex, spec.mapFields(), spec.keyed());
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
