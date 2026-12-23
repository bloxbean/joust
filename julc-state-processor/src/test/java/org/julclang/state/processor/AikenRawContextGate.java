package org.julclang.state.processor;

import org.julclang.core.PlutusData;
import org.julclang.core.Program;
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
 *   <li>outside D12's refuse-more classes ({@link #refuseMoreClass}) the verdicts are equal: the calling test fails.</li>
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
            } else if (refuseMoreClass(v, ctx) != null) {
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
     * D12's refuse-more classes an edit of the transaction can reach (Aiken refuses, JuLC accepts), or null: a datum the
     * Aiken validator decodes at entry, by its typed {@code expect}, where JuLC reads fields on demand.
     * <ul>
     *   <li>a reference input's datum: a read or shared state (classes 1 and 2);</li>
     *   <li>the datum of an input at this script's own address: the own state, an owned object's or keyed node's Holding,
     *   an arriving object, a move's destination, an intent (class 2; refuse-more item 1 of #244). Every UTxO at the
     *   script address holding a token of the policy was written by this validator from typed values.</li>
     * </ul>
     */
    static String refuseMoreClass(RawContexts.Variant v, PlutusData context) {
        var sc0 = (PlutusData.ConstrData) context;
        // D12 class 4 (#244 r3 V105's positions): what the ledger builds for a Publish, Vote or Propose purpose, decoded by the
        // Aiken handler at entry where JuLC reads only what its method reads: the script info's argument (the certificate,
        // the voter, the proposal procedure) and this voter's action ids.
        var si = java.util.regex.Pattern.compile("^script info \\(purpose ([345])\\): field (\\d+) with a field more$").matcher(v.name());
        if (v.list().equals("script info") && si.matches()) {
            int purpose = Integer.parseInt(si.group(1)), field = Integer.parseInt(si.group(2));
            if (field == (purpose == 4 ? 0 : 1)) return "D12 class 4: the script info's argument, decoded at entry";
            return null;
        }
        var va = java.util.regex.Pattern.compile("^voter (\\d+)'s action id (\\d+) with a field more$").matcher(v.name());
        if (v.list().equals("votes") && va.matches()) {
            var info0 = (PlutusData.ConstrData) sc0.fields().get(0);
            var votes = (PlutusData.MapData) info0.fields().get(12);
            PlutusData voter = votes.entries().get(Integer.parseInt(va.group(1))).key();
            var scriptInfo = (PlutusData.ConstrData) sc0.fields().get(2);
            boolean own = scriptInfo.tag() == 4 && scriptInfo.fields().get(0).equals(voter);
            return own ? "D12 class 4: this voter's action ids, decoded at entry" : null;
        }
        var m = java.util.regex.Pattern.compile("^(inputs|reference inputs) (\\d+): resolved datum (tag \\d+|inner constructor \\d+(?: \\(the spent input only\\))?|field replaced by .*)$")
                .matcher(v.name());
        if (!m.matches()) return null;
        if (m.group(1).equals("reference inputs")) return "D12 class 1/2: a read state decoded at entry";
        var sc = (PlutusData.ConstrData) context;
        var info = (PlutusData.ConstrData) sc.fields().get(0);
        PlutusData in = ((PlutusData.ListData) info.fields().get(0)).items().get(Integer.parseInt(m.group(2)));
        PlutusData credential = field(field(field(in, 1), 0), 0);
        return ownScript(sc).equals(credential) ? "D12 class 2: a datum at this script's address, decoded at entry" : null;
    }

    /** The own script's payment credential: the spent input's (a spend), else the policy as a script credential. */
    private static PlutusData ownScript(PlutusData.ConstrData sc) {
        var purpose = (PlutusData.ConstrData) sc.fields().get(2);
        if (purpose.tag() == 0) return new PlutusData.ConstrData(1, List.of(purpose.fields().get(0)));
        if (purpose.tag() == 1) {
            PlutusData ref = purpose.fields().get(0);
            var info = (PlutusData.ConstrData) sc.fields().get(0);
            for (PlutusData in : ((PlutusData.ListData) info.fields().get(0)).items()) {
                if (field(in, 0).equals(ref)) return field(field(field(in, 1), 0), 0);
            }
        }
        return new PlutusData.ConstrData(99, List.of());
    }

    private static PlutusData field(PlutusData d, int i) {
        return d instanceof PlutusData.ConstrData c && c.fields().size() > i ? c.fields().get(i) : new PlutusData.ConstrData(99, List.of());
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
        }
    }
}
