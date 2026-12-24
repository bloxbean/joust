package org.julclang.state.processor;

import org.julclang.core.PlutusData;
import org.julclang.core.Program;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.julclang.state.testkit.RawArm;
import org.julclang.state.testkit.RawContexts;
import org.julclang.state.testkit.RawContextsExtra;
import org.julclang.testkit.ValidatorTest;
import org.julclang.vm.EvalResult;
import org.junit.jupiter.api.extension.AfterAllCallback;
import org.junit.jupiter.api.extension.BeforeAllCallback;
import org.junit.jupiter.api.extension.BeforeEachCallback;
import org.junit.jupiter.api.extension.ExtensionContext;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * ADR-0026 D10 rule 8, the raw-context differential (m2d's {@link RawContexts}, the same file), over the M3 evaluation
 * suites. Every evaluation of these suites goes through {@link #evaluate}. When a JuLC validator and an Aiken validator
 * (as {@link #loaded} registered them) evaluate the same context with the same params one after the other and both
 * accept, that arm's first accepted context (per program pair, purpose and redeemer constructor) is edited by
 * RawContexts, and both validators evaluate every edit:
 * <ul>
 *   <li>the Aiken validator never accepts what the JuLC one refuses (I2): the calling test fails at once;</li>
 *   <li>outside D12's refuse-more classes ({@link #refuseMoreClass}: the testkit's exact-position classifier on the evaluated
 *   arm, {@link RawArm}, read from the contract's description; #262 V1006) the verdicts are equal: the calling test
 *   fails.</li>
 * </ul>
 * A class annotated {@code @ExtendWith(AikenRawContextGate.Ran.class)} fails after its tests unless the gate edited at
 * least one of its arms, so a suite cannot drop out of the gate silently.
 */
final class AikenRawContextGate {
    private AikenRawContextGate() {}

    private static final Set<Program> AIKEN = Collections.synchronizedSet(Collections.newSetFromMap(new IdentityHashMap<>()));
    private static final Set<Program> JULC = Collections.synchronizedSet(Collections.newSetFromMap(new IdentityHashMap<>()));
    private static final Set<String> DONE = ConcurrentHashMap.newKeySet();
    /** Per test class: arms edited, edits, equal verdicts, refused by Aiken alone in a refuse-more class. */
    static final Map<String, int[]> TALLY = new ConcurrentHashMap<>();

    private record Last(Program program, PlutusData params, PlutusData ctx, boolean ok) {}

    private static final ThreadLocal<Last> LAST = new ThreadLocal<>();
    private static final ThreadLocal<Boolean> GATING = ThreadLocal.withInitial(() -> false);

    /** Registers a validator loaded from a processor's class output: Aiken's when the build record is there. */
    static void loaded(Program p, Path out) {
        (Files.isDirectory(out.resolve("META-INF/joust/onchain")) ? AIKEN : JULC).add(p);
    }

    /** Each registered validator's description (its contract's arms, reads and params), by program. */
    private static final Map<Program, JsonNode> DESCRIPTIONS = Collections.synchronizedMap(new IdentityHashMap<>());

    /**
     * {@link #loaded(Program, Path)}, and the description the processor wrote beside {@code validator} (the holder's name,
     * {@code <package>.<Contract>Validator}): {@code META-INF/joust/<package>.<Contract>.json}. #262 V1006: the gate
     * classifies each edit on the evaluated arm the description lists ({@link RawArm}).
     */
    static void loaded(Program p, Path out, String validator) {
        loaded(p, out);
        String contract = validator.endsWith("Validator") ? validator.substring(0, validator.length() - "Validator".length()) : validator;
        Path d = out.resolve("META-INF/joust/" + contract + ".json");
        if (!Files.isRegularFile(d)) return;
        try {
            DESCRIPTIONS.put(p, new ObjectMapper().readTree(Files.readString(d)));
        } catch (java.io.IOException e) {
            throw new java.io.UncheckedIOException(e);
        }
    }

    static EvalResult evaluate(Program p, PlutusData ctx) {
        return evaluate(p, null, ctx);
    }

    static EvalResult evaluate(Program p, PlutusData params, PlutusData ctx) {
        EvalResult r = params == null ? ValidatorTest.evaluate(p, ctx) : ValidatorTest.evaluate(p, params, ctx);
        if (GATING.get()) return r;
        Last prev = LAST.get();
        LAST.set(new Last(p, params, ctx, r.isSuccess()));
        if (prev == null || prev.program() == p || !prev.ok() || !r.isSuccess()) return r;
        if (!prev.ctx().equals(ctx) || !Objects.equals(prev.params(), params)) return r;
        Program julc, aiken;
        if (JULC.contains(prev.program()) && AIKEN.contains(p)) {
            julc = prev.program();
            aiken = p;
        } else if (AIKEN.contains(prev.program()) && JULC.contains(p)) {
            julc = p;
            aiken = prev.program();
        } else {
            return r;
        }
        GATING.set(true);
        try {
            gate(julc, aiken, params, ctx);
        } finally {
            GATING.set(false);
        }
        return r;
    }

    /** The test class running on this thread, as {@link Ran} last set it (the fallback when the stack names none). */
    private static final ThreadLocal<String> CURRENT = new ThreadLocal<>();

    /**
     * The test class whose test method is running: the outermost class on the stack named {@code *Test} (a test calls
     * other suites' helpers, so the innermost may be another suite's).
     */
    private static String testClass() {
        List<String> tests = StackWalker.getInstance().walk(s -> s.map(StackWalker.StackFrame::getClassName)
                .filter(n -> n.endsWith("Test") && !n.contains("$")).toList());
        if (!tests.isEmpty()) return tests.get(tests.size() - 1);
        String c = CURRENT.get();
        return c != null ? c : "?";
    }

    /** The shape of {@code d}: constructor tags, lists and maps empty or not (their first element's shape), leaves kinds. */
    static String skeleton(PlutusData d) {
        return switch (d) {
            case PlutusData.ConstrData c -> {
                var sb = new StringBuilder("C").append(c.tag()).append('(');
                for (PlutusData f : c.fields()) sb.append(skeleton(f)).append(',');
                yield sb.append(')').toString();
            }
            case PlutusData.ListData l -> l.items().isEmpty() ? "L0" : "L[" + skeleton(l.items().get(0)) + "]";
            case PlutusData.MapData m -> m.entries().isEmpty() ? "M0"
                    : "M[" + skeleton(m.entries().get(0).key()) + ":" + skeleton(m.entries().get(0).value()) + "]";
            case PlutusData.IntData x -> "i";
            case PlutusData.BytesData x -> "b";
            default -> "?";
        };
    }

    static String arm(PlutusData ctx) {
        var sc = (PlutusData.ConstrData) ctx;
        PlutusData r = sc.fields().get(1);
        var purpose = (PlutusData.ConstrData) sc.fields().get(2);
        String[] kinds = {"mint", "spend", "withdraw", "publish", "vote", "propose"};
        return (purpose.tag() < kinds.length ? kinds[purpose.tag()] : "purpose " + purpose.tag()) + " "
                + (r instanceof PlutusData.ConstrData c ? "#" + c.tag() : "?");
    }

    private static void gate(Program julc, Program aiken, PlutusData params, PlutusData ctx) {
        String test = testClass();
        String arm = arm(ctx);
        // Once per pair, params and arm: params decide which checks run (a governor's script credential hashes the script
        // info, a key's signature does not; review r3 C15 went unreached when only the first params of an arm were edited).
        // And per shape of the purpose's argument (#244 Fable r5 V112: Staked's propose was edited only on its first
        // accepted proposal, an InfoAction, so a treasury withdrawal's map was never edited): constructors by tag, lists
        // and maps empty or not.
        String shape = skeleton(((PlutusData.ConstrData) ctx).fields().get(2));
        if (!DONE.add(System.identityHashCode(julc) + "/" + System.identityHashCode(aiken) + " " + Objects.hashCode(params) + " " + arm + " " + shape)) return;
        int[] t = TALLY.computeIfAbsent(test, k -> new int[6]);
        var problems = new ArrayList<String>();
        int edits = 0, equal = 0, refuseMore = 0, aikenAccepts = 0, unclassified = 0;   // #265 C191: both directions counted
        var variants = new ArrayList<>(RawContexts.variants(ctx));
        variants.addAll(RawContextsExtra.variants(ctx));   // the families #244's review r3 found unreached (C14, C15)
        // #262 V1006: the evaluated arm, from the Aiken build's description (else the JuLC build's). #262 C323 (fail closed):
        // with neither, an arm without a word, which has no position.
        JsonNode description = DESCRIPTIONS.getOrDefault(aiken, DESCRIPTIONS.get(julc));
        RawArm armFacts = RawArm.of(description, params, ctx, null);
        boolean fungible = org.julclang.state.testkit.RawContextsD12.fungibleKind(description);
        // #262 r3 (the coordinator's ruling (a)): a rule 8 base is ledger-shaped (offLedger): a base the ledger never writes
        // (a script info with a field more, a spend whose datum argument is not the spent input's) has no D12 position. Its
        // edits are still evaluated on both validators and an acceptance by Aiken alone fails (I2); an Aiken-only refusal
        // there is counted apart (OFF_LEDGER), never a refuse-more.
        String offLedger = offLedger(ctx);
        if (offLedger != null && !OFF_LEDGER_PINNED.containsKey(test.replaceAll(".*\\.", ""))) {
            // A class with no reviewed off-ledger base fails at its first one (whether or not it runs Ran's check).
            throw new AssertionError("ADR-0026 D10 rule 8 (raw contexts): " + test + " [" + arm + "]: an off-ledger base (" + offLedger
                    + "), not pinned in AikenRawContextGate.OFF_LEDGER_PINNED");
        }
        if (offLedger != null) {
            int[] o = OFF_LEDGER.computeIfAbsent(test + " [" + arm + "] " + offLedger, k -> new int[3]);
            synchronized (o) {
                o[0]++;
            }
        }
        for (RawContexts.Variant v : variants) {
            PlutusData e = v.edit().apply(ctx, k -> k);
            EvalResult jr = params == null ? ValidatorTest.evaluate(julc, e) : ValidatorTest.evaluate(julc, params, e);
            boolean j = jr.isSuccess();
            EvalResult ar = params == null ? ValidatorTest.evaluate(aiken, e) : ValidatorTest.evaluate(aiken, params, e);
            boolean a = ar.isSuccess();
            // D10 rule 8 (#244 r4 C43): every edited context is a vector of the mutation run on this validator and params.
            AikenMutants.recordRaw(aiken, params, e, v.name());
            edits++;
            String what = test.replaceAll(".*\\.", "") + " [" + arm + "] [" + v.list() + ": " + v.name() + "]";
            if (j == a) {
                equal++;
            } else if (a) {
                aikenAccepts++;
                problems.add(what + ": the Aiken validator ACCEPTS what the JuLC validator refuses (I2; JuLC: "
                        + (jr instanceof EvalResult.Failure f ? f.error() + ", traces " + f.traces() : jr) + ")");
            } else if (offLedger != null) {
                int[] o = OFF_LEDGER.get(test + " [" + arm + "] " + offLedger);
                synchronized (o) {
                    o[1]++;
                }
            } else if (org.julclang.state.testkit.RawContextsD12.position(v, ctx, armFacts, fungible) != null) {
                refuseMore++;
            } else {
                unclassified++;
                problems.add(what + ": the Aiken validator refuses what the JuLC validator accepts, outside D12's refuse-more"
                        + " classes (Aiken traces " + ar.traces() + ")");
            }
        }
        synchronized (t) {
            t[0]++;
            t[1] += edits;
            t[2] += equal;
            t[3] += refuseMore;
            t[4] += aikenAccepts;
            t[5] += unclassified;
        }
        if (!problems.isEmpty()) throw new AssertionError("ADR-0026 D10 rule 8 (raw contexts): " + problems.size() + " problems\n  "
                + String.join("\n  ", problems));
    }

    /**
     * #262 r3 (ruling (a)): per test, arm and reason, the off-ledger bases the gate edited ({@link #offLedger}): {bases,
     * edits Aiken alone refused}. Printed after the suite by {@link Ran}.
     */
    static final Map<String, int[]> OFF_LEDGER = new java.util.concurrent.ConcurrentSkipListMap<>();

    /**
     * The off-ledger bases each class edits, and the edits Aiken alone refuses on them, reviewed: Governors' widened script
     * infos (one per governed purpose; the vote's field more is the voter's typed decode), Boundary's spends whose datum
     * argument is not the spent input's (the boundary checks on the datum argument). Every other class: none.
     */
    static final Map<String, int[]> OFF_LEDGER_PINNED = Map.of(
            "AikenPurposeGovernorsEvaluationTest", new int[] {3, 1},
            "AikenSpendBoundaryM3Test", new int[] {21, 66});

    /** The script info's arity the ledger writes, by purpose (Minting, Spending, Rewarding, Certifying, Voting, Proposing). */
    private static final int[] LEDGER_ARITY = {1, 2, 1, 2, 1, 2};

    /**
     * Why {@code ctx} is not a context the ledger writes, or null: the script info at another arity than its purpose's, or
     * a spend whose datum argument is not the spent input's inline datum (Some(d) for an inline datum d).
     */
    static String offLedger(PlutusData ctx) {
        var sc = (PlutusData.ConstrData) ctx;
        if (!(sc.fields().get(2) instanceof PlutusData.ConstrData si)) return "the script info is not a constructor";
        int tag = si.tag();
        if (tag >= LEDGER_ARITY.length || si.fields().size() != LEDGER_ARITY[tag]) {
            return "the script info (purpose " + tag + ") has " + si.fields().size() + " fields";
        }
        if (tag != 1) return null;
        var info = (PlutusData.ConstrData) sc.fields().get(0);
        for (PlutusData in : ((PlutusData.ListData) info.fields().get(0)).items()) {
            if (!(in instanceof PlutusData.ConstrData i) || !i.fields().get(0).equals(si.fields().get(0))) continue;
            if (!(i.fields().get(1) instanceof PlutusData.ConstrData o) || o.fields().size() != 4) return "the spent output is not a TxOut";
            if (o.fields().get(2) instanceof PlutusData.ConstrData od && od.tag() == 2 && od.fields().size() == 1) {
                PlutusData some = new PlutusData.ConstrData(0, List.of(od.fields().get(0)));
                return some.equals(si.fields().get(1)) ? null : "the spend's datum argument is not the spent input's inline datum";
            }
            return null;   // a datum hash or none: the argument is the witness's (not checked here)
        }
        return "the spent input is not among the inputs";
    }

    /**
     * D12's refuse-more classes: the testkit's one definition, m3c's exact-position classifier on the evaluated arm
     * ({@link org.julclang.state.testkit.RawContextsD12#position}, #262 C317, V1006).
     */
    static org.julclang.state.testkit.RawI8.Position refuseMoreClass(RawContexts.Variant v, PlutusData context, RawArm arm) {
        return org.julclang.state.testkit.RawContextsD12.position(v, context, arm);
    }

    /** The class's tests reached the gate: at least one arm edited. */
    static final class Ran implements BeforeAllCallback, BeforeEachCallback, AfterAllCallback {
        @Override
        public void beforeAll(ExtensionContext context) {
            CURRENT.set(context.getRequiredTestClass().getName());
        }

        @Override
        public void beforeEach(ExtensionContext context) {
            CURRENT.set(context.getRequiredTestClass().getName());
        }

        @Override
        public void afterAll(ExtensionContext context) {
            CURRENT.remove();
            String name = context.getRequiredTestClass().getName();
            int[] t = TALLY.get(name);
            if (t == null || t[0] == 0) {
                // #244 r9: without the pinned compiler (not required) the class's tests skipped, and so does this check
                // (AikenTestSupport.aiken() aborts); required and missing, that call fails. With the compiler, a failure.
                AikenTestSupport.aiken();
                throw new AssertionError(name + ": no arm reached the raw-context gate (ADR-0026 D10 rule 8)");
            }
            System.out.println("[aiken raw] " + name.replaceAll(".*\\.", "") + ": " + t[1] + " edited contexts over " + t[0]
                    + " arms; " + t[2] + " equal, " + t[3] + " refused by Aiken alone in a D12 refuse-more class, " + t[5]
                    + " refused by it alone outside them, " + t[4] + " accepted by it alone");
            int[] off = new int[2];
            OFF_LEDGER.forEach((k, o) -> {
                if (!k.startsWith(name + " ")) return;
                off[0] += o[0];
                off[1] += o[1];
                System.out.println("[aiken raw]   off-ledger base (no D12 position, I2 still checked): "
                        + k.substring(name.lastIndexOf('.') + 1) + ": " + o[0] + " bases, " + o[1] + " edits refused by Aiken alone");
            });
            // #262 r3 (the coordinator's ruling on (a)): pinned exactly per class, so that a new off-ledger base, or a new
            // Aiken-only refusal on one, fails until reviewed.
            int[] pinned = OFF_LEDGER_PINNED.getOrDefault(name.replaceAll(".*\\.", ""), new int[2]);
            if (off[0] != pinned[0] || off[1] != pinned[1]) {
                throw new AssertionError(name + ": off-ledger bases " + off[0] + ", edits refused by Aiken alone on them " + off[1]
                        + "; pinned " + pinned[0] + " and " + pinned[1] + " (AikenRawContextGate.OFF_LEDGER_PINNED)");
            }
        }
    }
}
