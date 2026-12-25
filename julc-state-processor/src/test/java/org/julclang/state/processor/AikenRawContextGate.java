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
    /** #253 r7 C332: a program's identity for {@link #DONE}: a number per program object, never reused. */
    private static final Map<Program, Integer> IDS = Collections.synchronizedMap(new IdentityHashMap<>());

    private static int id(Program p) {
        synchronized (IDS) {
            return IDS.computeIfAbsent(p, k -> IDS.size());
        }
    }
    /** Per test class: arms edited, edits, equal verdicts, refused by Aiken alone in a refuse-more class. */
    static final Map<String, int[]> TALLY = new ConcurrentHashMap<>();

    private record Last(Program program, PlutusData params, PlutusData ctx, boolean ok) {}

    /**
     * #253 r6 (the coordinator's ruling): the last evaluation per build identity (its trace mode, as the test chose it when
     * it compiled), on this thread. A JuLC and an Aiken evaluation pair only within one identity, so a suite evaluating a
     * quiet and a traced build one after the other never pairs a quiet JuLC with a traced Aiken.
     */
    private static final ThreadLocal<Map<Boolean, Last>> LAST = ThreadLocal.withInitial(java.util.HashMap::new);

    /** #253 r6: each class output's trace setting, recorded when the test compiled it ({@link #compiled}). */
    private static final Map<Path, Boolean> TRACED = new ConcurrentHashMap<>();

    /** #253 r7 (2a): each build's Aiken emitted directory ({@code -Ajoust.aiken.emitted}: the generated {@code lib/**.ak}). */
    private static final Map<Path, Path> EMITTED = new ConcurrentHashMap<>();

    /** #253 r6: the pairs formed (JuLC, Aiken), for the gate's own regression. */
    static final List<Program[]> PAIRS = Collections.synchronizedList(new ArrayList<>());

    /**
     * #253 r6: records a class output's build identity: the processor's {@code -Ajoust.traces} as the test passed it
     * ({@code options}: the last such option, parsed as the processor parses it; absent: false).
     */
    static void compiled(Path out, List<String> options) {
        boolean traced = false;
        for (String o : options) if (o.startsWith("-Ajoust.traces=")) traced = Boolean.parseBoolean(o.substring("-Ajoust.traces=".length()));
        TRACED.put(out.toAbsolutePath().normalize(), traced);
        for (String o : options) {
            if (o.startsWith("-Ajoust.aiken.emitted=")) EMITTED.put(out.toAbsolutePath().normalize(), Path.of(o.substring("-Ajoust.aiken.emitted=".length())));
        }
    }

    /** A registered program's trace mode, or null when its build identity is unknown. */
    static Boolean tracedOf(Program p) {
        Origin o = ORIGIN.get(p);
        return o == null ? null : TRACED.get(o.out().toAbsolutePath().normalize());
    }
    private static final ThreadLocal<Boolean> GATING = ThreadLocal.withInitial(() -> false);

    /** Registers a validator loaded from a processor's class output: Aiken's when the build record is there. */
    static void loaded(Program p, Path out) {
        (Files.isDirectory(out.resolve("META-INF/joust/onchain")) ? AIKEN : JULC).add(p);
    }

    /** Where a program came from: its class output and validator class (the arm inventory's description and source). */
    record Origin(Path out, String validator) {}

    private static final Map<Program, Origin> ORIGIN = Collections.synchronizedMap(new IdentityHashMap<>());

    /**
     * #253 r6 (the coordinator's ruling A): {@link #loaded(Program, Path)}, and the program's origin, for the arm inventory
     * of a crossed case ({@link #crossed}).
     */
    static void loaded(Program p, Path out, String validator) {
        loaded(p, out);
        ORIGIN.put(p, new Origin(out, validator));
    }

    /**
     * #253 r6 (the coordinator's ruling A, as the toolchain's legs build it): the JuLC program's arm inventory:
     * {@code Inventory.of} over the contract's description ({@code META-INF/joust/<pkg>.<Contract>.json} in its class
     * output), the program's strings and the purpose handlers' conjuncts of its generated validator source (beside it, the
     * processor's {@code -s}). No origin, description or source: {@link org.julclang.state.testkit.RawI8.Inventory#NONE}.
     */
    static org.julclang.state.testkit.RawI8.Inventory inventory(Program julc, PlutusData ctx) {
        var d = description(julc);
        Origin o = ORIGIN.get(julc);
        if (d == null || o == null) return org.julclang.state.testkit.RawI8.Inventory.NONE;
        Path src = o.out().resolve(o.validator().replace('.', '/') + ".java");
        try {
            var conjuncts = org.julclang.state.testkit.RawI8.purposeConjuncts(Files.readString(src));
            return org.julclang.state.testkit.RawI8.Inventory.of(d, ctx, null, org.julclang.state.testkit.RawI8.strings(julc), conjuncts);
        } catch (java.io.IOException | RuntimeException e) {
            return org.julclang.state.testkit.RawI8.Inventory.NONE;   // fail closed: no exception
        }
    }

    /** The contract's description beside {@code julc}'s validator, or null. */
    static com.fasterxml.jackson.databind.JsonNode description(Program julc) {
        Origin o = ORIGIN.get(julc);
        if (o == null || !o.validator().endsWith("Validator")) return null;
        String contract = o.validator().substring(0, o.validator().length() - "Validator".length());
        Path f = o.out().resolve("META-INF/joust/" + contract + ".json");
        try {
            return Files.isRegularFile(f) ? new com.fasterxml.jackson.databind.ObjectMapper().readTree(f.toFile()) : null;
        } catch (java.io.IOException e) {
            return null;
        }
    }

    /**
     * #253 r6 (the coordinator's ruling A): a both-refuse trace difference admitted as D12's crossed case, or null: the
     * position as the toolchain's legs establish it on the evaluated arm (RawArm.of over the description): class 2 the own
     * state at the resolved spent input ({@code RawArm.ownStateAt}) or a migrate's adopted prior ({@code migratedAt});
     * class 1/2 a read's reference input (its entry key); class 4 this gate's exact purpose positions. Admitted only through
     * {@code RawI8.exception} with the arm's inventory and the complete trace lists.
     */
    static String crossed(RawContexts.Variant v, PlutusData ctx, Program julc, PlutusData params, String klass, List<String> aikenTraces, List<String> julcTraces) {
        return crossed(v, ctx, julc, null, params, klass, aikenTraces, julcTraces);
    }

    /**
     * The same, with the Aiken program of the pair ({@code aiken}, null: none): #253 r7 (2a; confirmed by ADR r36 review F65) its
     * generated purpose handler's own require keys ({@link #handlerKeys}) join the inventory for class 4's crossed case.
     */
    static String crossed(RawContexts.Variant v, PlutusData ctx, Program julc, Program aiken, PlutusData params, String klass,
                          List<String> aikenTraces, List<String> julcTraces) {
        var d = description(julc);
        var p = crossedPosition(v, ctx, d, params, klass);
        if (p == null) return null;
        var inv = inventory(julc, ctx);
        if ("4".equals(p.klass()) && aiken != null) inv = inv.withHandlerKeys(handlerKeys(aiken, d, p.word()), org.julclang.state.testkit.RawI8.strings(julc));
        return org.julclang.state.testkit.RawI8.exception(p, inv, aikenTraces, julcTraces);
    }

    /**
     * #253 r7 (2a; confirmed by ADR r36 review F65): the require keys of the purpose handler the arm {@code word} runs ({@code vote0}:
     * the description's handler for the purpose and index, {@code x-joust.purposes}), from the generated program: the
     * {@code fail @"..."} messages inside its function ({@code pub fn <name>(}, the method's name or its snake case) in the
     * Aiken build's emitted sources ({@code -Ajoust.aiken.emitted}, {@code lib/**.ak}). The function found more than once, or
     * not at all, or no emitted directory: none (fail closed).
     */
    static Set<String> handlerKeys(Program aiken, com.fasterxml.jackson.databind.JsonNode d, String word) {
        Origin o = ORIGIN.get(aiken);
        Path emitted = o == null ? null : EMITTED.get(o.out().toAbsolutePath().normalize());
        if (emitted == null || d == null || word == null || !Files.isDirectory(emitted)) return Set.of();
        String pw = word.replaceAll("\\d+$", ""), index = word.substring(pw.length());
        String dp = pw.equals("certify") ? "publish" : pw;
        String name = null;
        int handlers = 0;
        for (var h : d.path("x-joust").path("purposes")) {
            var rd = h.path("redeemer");
            if (!rd.path("purpose").asText().equals(dp)) continue;
            handlers++;
            if (rd.path("index").asText().equals(index)) name = h.path("name").asText(null);
        }
        if (name == null || handlers == 0) return Set.of();
        var texts = new ArrayList<String>();
        try (var files = Files.walk(emitted)) {
            for (Path f : files.filter(x -> x.toString().endsWith(".ak")).sorted().toList()) texts.add(Files.readString(f));
        } catch (java.io.IOException e) {
            return Set.of();
        }
        return handlerKeysIn(texts, name);
    }

    /**
     * #253 r8 C347: the require keys of the handler {@code name} (or its snake case) in the Aiken sources {@code texts}: the
     * executable {@code fail @"..."} sites inside its one {@code pub fn}, read on the source with its comments and the
     * contents of its string and byte-array literals blanked ({@link #code}), so a commented-out failure or the text of a
     * string is never a require site. The function found more than once, or not at all: none (fail closed).
     */
    static Set<String> handlerKeysIn(List<String> texts, String name) {
        String snake = name.replaceAll("([a-z0-9])([A-Z])", "$1_$2").toLowerCase(java.util.Locale.ROOT);
        var fn = java.util.regex.Pattern.compile("(?m)^pub fn (" + java.util.regex.Pattern.quote(name) + "|" + java.util.regex.Pattern.quote(snake) + ")\\(");
        var end = java.util.regex.Pattern.compile("(?m)^(?:pub |fn |type |const |validator |test |use )");
        var fail = java.util.regex.Pattern.compile("\\bfail\\s*@\"");
        String body = null, code = null;
        int found = 0;
        for (String text : texts) {
            String c = code(text);
            var m = fn.matcher(c);
            while (m.find()) {
                found++;
                var e = end.matcher(c);
                int stop = e.find(m.end()) ? e.start() : c.length();
                body = text.substring(m.start(), stop);
                code = c.substring(m.start(), stop);
            }
        }
        if (found != 1) return Set.of();
        var keys = new java.util.LinkedHashSet<String>();
        var m = fail.matcher(code);
        while (m.find()) {
            // The literal's text is the source's, at the same positions (code() keeps every offset).
            int open = m.end() - 1, close = literalEnd(body, open);
            if (close < 0) return Set.of();
            keys.add(body.substring(open + 1, close).replace("\\\"", "\"").replace("\\\\", "\\"));
        }
        return keys;
    }

    /**
     * #253 r8 C347: {@code text} with every comment ({@code //} to the end of its line, doc comments included) blanked and
     * the contents of every string and byte-array literal ({@code "..."}, {@code #"..."}) blanked, its quotes kept: the
     * executable code, at the source's offsets.
     */
    static String code(String text) {
        var out = text.toCharArray();
        int i = 0, n = out.length;
        while (i < n) {
            char ch = text.charAt(i);
            if (ch == '/' && i + 1 < n && text.charAt(i + 1) == '/') {
                while (i < n && text.charAt(i) != '\n') out[i++] = ' ';
            } else if (ch == '"') {
                int close = literalEnd(text, i);
                if (close < 0) close = n;
                for (int k = i + 1; k < close && k < n; k++) if (out[k] != '\n') out[k] = ' ';
                i = close + 1;
            } else {
                i++;
            }
        }
        return new String(out);
    }

    /** The offset of the quote closing the literal opened at {@code open} in {@code text} (escapes skipped), or -1. */
    private static int literalEnd(String text, int open) {
        for (int k = open + 1; k < text.length(); k++) {
            char c = text.charAt(k);
            if (c == '\\') k++;
            else if (c == '"') return k;
        }
        return -1;
    }

    /** The position {@link #crossed} admits a both-refuse difference at, on the arm {@code d} names (null: none). */
    static org.julclang.state.testkit.RawI8.Position crossedPosition(RawContexts.Variant v, PlutusData ctx, com.fasterxml.jackson.databind.JsonNode d,
                                                                     PlutusData params, String klass) {
        if (klass == null) klass = "D12 class 2: an input's datum";   // only an input position below can take it
        if (d == null) return null;
        org.julclang.state.testkit.RawArm arm;
        try {
            arm = org.julclang.state.testkit.RawArm.of(d, params, ctx, null);
        } catch (RuntimeException e) {
            return null;
        }
        if (arm == null || arm.word() == null) return null;
        if (klass.startsWith("D12 class 4") && !v.name().startsWith("inputs")) {
            return new org.julclang.state.testkit.RawI8.Position("4", klass, arm.word(), null, 0);
        }
        // #253 r7 (the coordinator's ruling (A)): an input's or reference input's position is the legs' one decision
        // (RawPositions: C231's payload and identity checks; the inner constructor by RawInner), never a coarser one.
        return org.julclang.state.testkit.RawPositions.datum(v, ctx, arm, kinds(d));
    }

    /**
     * What the description's policy mints (#245 r8 C237: {@link org.julclang.state.testkit.LedgerShape.Mintable#of}, the
     * legs' one reading: its fungible kind, and a 0x4B name reserved only where it has a keyed type), none when unknown.
     */
    static org.julclang.state.testkit.LedgerShape.Mintable kinds(com.fasterxml.jackson.databind.JsonNode d) {
        var k = org.julclang.state.testkit.LedgerShape.Mintable.of(d);
        return k == null ? org.julclang.state.testkit.LedgerShape.Mintable.NONE : k;
    }

    static EvalResult evaluate(Program p, PlutusData ctx) {
        return evaluate(p, null, ctx);
    }

    static EvalResult evaluate(Program p, PlutusData params, PlutusData ctx) {
        EvalResult r = params == null ? ValidatorTest.evaluate(p, ctx) : ValidatorTest.evaluate(p, params, ctx);
        if (GATING.get()) return r;
        if (!JULC.contains(p) && !AIKEN.contains(p)) return r;
        Boolean mode = tracedOf(p);
        // Fail closed: a registered program without a build identity cannot be paired soundly.
        if (mode == null) throw new AssertionError("ADR-0026 D10 rule 8 (raw contexts): a validator with no recorded build identity "
                + "(class output and trace setting): " + ORIGIN.get(p));
        Last prev = LAST.get().get(mode);
        LAST.get().put(mode, new Last(p, params, ctx, r.isSuccess()));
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
        PAIRS.add(new Program[]{julc, aiken});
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
        // #253 r7 C332 (the coordinator's ruling): once per exact base and params (their full digests), scoped to the
        // reporting class and the program pair (by identity, never a hash code). A coarser key (the purpose's skeleton) let
        // an off-ledger base stand in for a ledger-shaped one of the same shape, which then escaped trace comparison.
        String paramsKey = params == null ? "-" : org.julclang.state.testkit.DataKey.digest(params);
        if (!DONE.add(test + " " + id(julc) + "/" + id(aiken) + " " + paramsKey + " " + org.julclang.state.testkit.DataKey.digest(ctx))) return;
        int[] t = TALLY.computeIfAbsent(test, k -> new int[8]);
        var problems = new ArrayList<String>();
        int edits = 0, equal = 0, refuseMore = 0, aikenAccepts = 0, unclassified = 0;   // #265 C191: both directions counted
        int crossedCases = 0, offLedgerRefusals = 0, offLedgerTraces = 0;
        // #253 r6 (the coordinator's ruling): rule 8's trace comparison needs a ledger-shaped base (the script info at the
        // ledger's arity; a spend's datum argument the spent input's datum). Another base is counted and printed, and its
        // edits keep the verdict comparison only.
        String offLedger = offLedger(ctx, julc);
        // The pair is of one build identity ({@link #LAST}): its traces compare.
        boolean baseTraces = offLedger == null;
        int[] tt = TRACE_TALLY.computeIfAbsent(test, k -> new int[3]);
        synchronized (tt) {
            if (baseTraces) tt[0]++; else tt[1]++;
        }
        if (offLedger != null) OFF_LEDGER.add(test.replaceAll(".*\\.", "") + " [" + arm + "]: " + offLedger);
        // The base's identity (its full digest) and build (the pair's trace setting), for the off-ledger refusal pins.
        String base = org.julclang.state.testkit.DataKey.digest(ctx);
        Boolean tracedBuild = tracedOf(julc);
        String build = Boolean.TRUE.equals(tracedBuild) ? "traced" : "default";
        {
            // #253 r8 (ADR-0026 r36/r37 rule 8, F61): the base's complete traces are compared on a ledger base, and on an
            // off-ledger one where both accept (an off-ledger base both refuse with other traces is pinned below, per edit).
            EvalResult jb = params == null ? ValidatorTest.evaluate(julc, ctx) : ValidatorTest.evaluate(julc, params, ctx);
            EvalResult ab = params == null ? ValidatorTest.evaluate(aiken, ctx) : ValidatorTest.evaluate(aiken, params, ctx);
            String d = baseTraces || jb.isSuccess() && ab.isSuccess() ? traceDifference(jb, ab) : null;
            if (d != null) problems.add(test.replaceAll(".*\\.", "") + " [" + arm + "] [base]: " + d + (baseTraces ? "" : " (an off-ledger base: " + offLedger + ")"));
        }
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
            // #253 r8 (ADR-0026 r36/r37 rule 8, F61): off-ledger is decided on every evaluated context (the closed list): an
            // edit of an off-ledger base that removes its reason is judged as a ledger context, an edit that brings one is an
            // off-ledger context. On one, the verdicts are compared, and the complete traces where both accept; an Aiken-only
            // refusal and a both-refuse trace difference are pinned per occurrence, never classified.
            // #253 r8 F70: a spent-input twin's label says what its edit did to the datum argument, on this very context.
            String label = org.julclang.state.testkit.RawInner.labelProblem(v.name(), ctx, e);
            if (label != null) problems.add(what + ": " + label);
            if (label == null && org.julclang.state.testkit.RawInner.INNER.matcher(v.name()).matches() && v.name().endsWith(")")) LABELS_CHECKED.add(test + "\t" + v.name().replaceAll(".*\\(", "("));
            String offEdit = offLedger(e, julc);
            boolean traces = offEdit == null;
            if (offEdit != null) {
                if (j && a) {
                    String d = traceDifference(jr, ar);
                    if (d != null) problems.add(what + ": " + d + " (an off-ledger context: " + offEdit + ")");
                    equal++;
                } else if (a) {
                    aikenAccepts++;
                    problems.add(what + ": the Aiken validator ACCEPTS what the JuLC validator refuses (I2, on an off-ledger context: " + offEdit + "; JuLC: "
                            + (jr instanceof EvalResult.Failure f ? f.error() + ", traces " + f.traces() : jr) + ")");
                } else if (j) {
                    offLedgerRefusals++;
                    OFF_LEDGER_REFUSALS.add(String.join("\t", test.replaceAll(".*\\.", ""), build, arm, base, v.list() + ": " + v.name()));
                } else {
                    equal++;
                    if (traceDifference(jr, ar) != null) {
                        offLedgerTraces++;
                        OFF_LEDGER_REFUSALS.add(String.join("\t", test.replaceAll(".*\\.", ""), build, arm, base, v.list() + ": " + v.name(),
                                org.julclang.state.testkit.OffLedgerEdits.TRACES, String.valueOf(ar.traces()), String.valueOf(jr.traces())));
                    }
                }
                continue;
            }
            if (j == a) {
                equal++;
                // #253 r6 (#262 C324): equal verdicts need equal complete ordered trace lists, accepted or refused.
                String d = traces ? traceDifference(jr, ar) : null;
                String x = d == null || j ? null : crossed(v, ctx, julc, aiken, params, refuseMoreClass(v, ctx, julc, params), ar.traces(), jr.traces());
                if (x != null && x.endsWith(org.julclang.state.testkit.RawI8.HANDLER_REQUIRE)) {
                    // #253 r7 (2a; confirmed by ADR r36 review F65): a crossed case through the handler's own require: pinned per occurrence.
                    CROSSED_REQUIRE.add(String.join("\t", test.replaceAll(".*\\.", ""), build, arm, base, v.list() + ": " + v.name(), String.valueOf(jr.traces())));
                }
                if (x != null) {
                    crossedCases++;
                    synchronized (tt) {
                        tt[2]++;
                    }
                    CROSSED.add(what + " (" + x + ")");
                } else if (d != null) {
                    problems.add(what + ": " + d);
                }
            } else if (a) {
                aikenAccepts++;
                problems.add(what + ": the Aiken validator ACCEPTS what the JuLC validator refuses (I2" + (offLedger == null ? "" : ", an edit of an off-ledger base")
                        + "; JuLC: " + (jr instanceof EvalResult.Failure f ? f.error() + ", traces " + f.traces() : jr) + ")");
            } else if (refuseMoreClass(v, ctx, julc, params) != null && refusedAtEntry(v, ctx, julc, params, refuseMoreClass(v, ctx, julc, params), ar.traces())) {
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
            t[6] += offLedgerRefusals;
            t[7] += offLedgerTraces;
        }
        if (problems.isEmpty()) return;
        // #253 r7 (the coordinator's ruling (A), item 4): in a class the gate reports on (Ran), every base is processed and
        // the class fails after its tests with every problem listed; elsewhere (no report follows) the call fails at once.
        if (RAN.contains(test)) {
            PROBLEMS.computeIfAbsent(test, k -> Collections.synchronizedList(new ArrayList<>())).addAll(problems);
            return;
        }
        throw new AssertionError("ADR-0026 D10 rule 8 (raw contexts): " + problems.size() + " problems\n  " + String.join("\n  ", problems));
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
    /**
     * #245 r8: {@link #refuseMoreClass(RawContexts.Variant, PlutusData)}, with the inner constructor of the own state judged
     * by the legs' one position (ruling 4 and ruling B, {@link org.julclang.state.testkit.RawInner#position}) on the arm
     * {@code julc}'s description names: the spent input as resolved, holding the own state's token, the edit exactly that
     * input's datum retagged (with the script info's datum argument) and at most the arm's continuing output alike. No
     * description, no arm: no position.
     */
    static String refuseMoreClass(RawContexts.Variant v, PlutusData context, Program julc, PlutusData params) {
        String purpose = purposePosition(v, context);
        if (purpose != null) return purpose;
        return datumPosition(v, context, description(julc), params);
    }

    /** The datum position of {@link #refuseMoreClass(RawContexts.Variant, PlutusData, Program, PlutusData)} on the arm {@code d} names. */
    static String datumPosition(RawContexts.Variant v, PlutusData context, com.fasterxml.jackson.databind.JsonNode d, PlutusData params) {
        if (d == null) return null;
        try {
            var arm = org.julclang.state.testkit.RawArm.of(d, params, context, null);
            if (arm == null || arm.word() == null) return null;
            var p = org.julclang.state.testkit.RawPositions.datum(v, context, arm, kinds(d));
            return p == null ? null : p.description();
        } catch (RuntimeException e) {
            return null;   // fail closed: no position
        }
    }

    static String purposePosition(RawContexts.Variant v, PlutusData context) {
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
        // #253 r6 C214 (the coordinator's ruling; D12 class 4, ADR-0026 line ~577): this voter's action ids and each of its
        // votes (a field more, an unknown constructor), a later duplicate-id entry's vote too; another voter's: none.
        var va = java.util.regex.Pattern.compile("^voter (\\d+)'s (?:action id \\d+ with a field more|vote \\d+ (?:with a field more|under an unknown constructor 3)"
                + "|action id \\d+ repeated after it, its vote (?:with a field more|under an unknown constructor 3))$").matcher(v.name());
        if (v.list().equals("votes") && va.matches()) {
            var info0 = (PlutusData.ConstrData) sc0.fields().get(0);
            var votes = (PlutusData.MapData) info0.fields().get(12);
            PlutusData voter = votes.entries().get(Integer.parseInt(va.group(1))).key();
            var scriptInfo = (PlutusData.ConstrData) sc0.fields().get(2);
            boolean own = scriptInfo.tag() == 4 && scriptInfo.fields().get(0).equals(voter);
            return own ? "D12 class 4: this voter's action ids and votes, decoded at entry" : null;
        }
        // #253 r7 (the coordinator's ruling (A)): no datum position here. The coarse class 2 ("a datum at this script's
        // address", with no token or arm check) and class 1/2 (any reference input's payload) are gone: datum positions
        // come only from RawPositions on the arm a description names ({@link #refuseMoreClass(RawContexts.Variant,
        // PlutusData, Program, PlutusData)}).
        return null;
    }

    /**
     * #253 r6 (#262 C324): the difference between two equal verdicts' complete ordered trace lists, or null. Both accept or
     * both refuse: the lists must be equal, string for string (no first-line class).
     */
    static String traceDifference(EvalResult j, EvalResult a) {
        List<String> jt = j.traces() == null ? List.of() : List.copyOf(j.traces()), at = a.traces() == null ? List.of() : List.copyOf(a.traces());
        if (jt.equals(at)) return null;
        return (j.isSuccess() ? "both accept" : "both refuse") + " with different complete trace lists: JuLC " + jt + ", Aiken " + at;
    }

    /** #253 r6: per test class, bases trace-compared, off-ledger bases (verdicts only), crossed cases admitted. */
    static final Map<String, int[]> TRACE_TALLY = new ConcurrentHashMap<>();

    /**
     * #253 r6 (the coordinator's ruling): the off-ledger bases per test class, exactly (a class not listed has none). A base
     * that is not ledger-shaped keeps the verdict comparison only, so its count is pinned: a new one fails until reviewed.
     */
    static final Map<String, Integer> OFF_LEDGER_PINS = Map.of(
            // wider(): the script info with a field more, the governors' own edge case (at no ledger arity)
            "AikenPurposeGovernorsEvaluationTest", 3,
            // spend #1's boundary contexts: a datum argument other than the spent input's datum (the boundary under test)
            "AikenSpendBoundaryM3Test", 21);

    /** #253 r6: the off-ledger bases (verdicts only), for the report. */
    static final List<String> OFF_LEDGER = Collections.synchronizedList(new ArrayList<>());

    /**
     * #253 r7 (the coordinator's ruling (A)), r8 (ADR-0026 r36/r37 rule 8, F61): every Aiken-only refusal on an off-ledger
     * context (each edit decided), one row per occurrence: test, build, arm, the base's digest ({@code DataKey.digest}), the
     * edit; and every both-refuse trace difference on one, the same with the kind and both trace lists (Aiken's, JuLC's).
     * Pinned exactly (a multiset) in {@code aiken-gate-offledger.tsv}.
     */
    static final List<String> OFF_LEDGER_REFUSALS = Collections.synchronizedList(new ArrayList<>());

    /** #253 r8 F70: the spent-input twins whose label was checked against their edit, by test and label. */
    static final Set<String> LABELS_CHECKED = ConcurrentHashMap.newKeySet();

    /** #253 r7: the problems of a class the gate reports on (Ran), listed together after its tests. */
    static final Map<String, List<String>> PROBLEMS = new ConcurrentHashMap<>();

    /** #253 r7: the classes annotated with {@link Ran} (their problems wait for the class's report). */
    static final Set<String> RAN = ConcurrentHashMap.newKeySet();

    /** The pinned off-ledger refusal rows of {@code test} (simple name), in the pin file's order. */
    static List<String> offLedgerRefusalPins(String test) {
        try (var in = AikenRawContextGate.class.getResourceAsStream("/aiken-gate-offledger.tsv")) {
            if (in == null) throw new AssertionError("no aiken-gate-offledger.tsv on the test class path");
            var out = new ArrayList<String>();
            for (String line : new String(in.readAllBytes(), java.nio.charset.StandardCharsets.UTF_8).split("\n")) {
                if (line.isBlank() || line.startsWith("#")) continue;
                if (line.startsWith(test + "\t")) out.add(line);
            }
            return out;
        } catch (java.io.IOException e) {
            throw new java.io.UncheckedIOException(e);
        }
    }

    /**
     * #253 r7: the difference between this run's off-ledger refusal rows of {@code test} and its pinned rows, compared as
     * multisets (every occurrence counts), or an empty list.
     */
    static List<String> offLedgerRefusalProblems(String test, List<String> rows, List<String> pinned) {
        var have = new java.util.TreeMap<String, Integer>();
        for (String r : rows) have.merge(r, 1, Integer::sum);
        var want = new java.util.TreeMap<String, Integer>();
        for (String r : pinned) want.merge(r, 1, Integer::sum);
        var out = new ArrayList<String>();
        var keys = new java.util.TreeSet<String>(have.keySet());
        keys.addAll(want.keySet());
        for (String k : keys) {
            int h = have.getOrDefault(k, 0), w = want.getOrDefault(k, 0);
            if (h != w) out.add(test + ": off-ledger refusal " + k.replace("\t", " | ") + ": " + h + " seen, " + w + " pinned");
        }
        return out;
    }

    /**
     * #253 r6 (the coordinator's ruling), #245 r7: why the base {@code ctx} of {@code julc} is no ledger-shaped one, or null:
     * the legs' one predicate ({@link org.julclang.state.testkit.LedgerShape}): the script info at the ledger's arity with a
     * spend's datum argument the spent input's datum ({@code scriptInfo}), and no own-policy token the policy cannot mint,
     * by the build's description ({@code unmintable}; without a description, not judged).
     */
    static String offLedger(PlutusData ctx, Program julc) {
        String shape = org.julclang.state.testkit.LedgerShape.scriptInfo(ctx);
        // The legs' predicate (LedgerShape.offLedger: the attack under evaluation attributed), after the script info's shape.
        return shape != null ? shape : org.julclang.state.testkit.LedgerShape.offLedger(description(julc), ctx);
    }

    /**
     * #253 r7 (2a; confirmed by ADR r36 review F65): every crossed case admitted through a purpose handler's own require key, one row
     * per occurrence: test, build, arm, the base's digest, the edit, JuLC's traces. Pinned exactly (a multiset) in
     * {@code aiken-gate-crossed-require.tsv}.
     */
    static final List<String> CROSSED_REQUIRE = Collections.synchronizedList(new ArrayList<>());

    /** The pinned rows of {@code test} (simple name) in the pin file {@code resource}. */
    static List<String> pins(String resource, String test) {
        try (var in = AikenRawContextGate.class.getResourceAsStream(resource)) {
            if (in == null) throw new AssertionError("no " + resource + " on the test class path");
            var out = new ArrayList<String>();
            for (String line : new String(in.readAllBytes(), java.nio.charset.StandardCharsets.UTF_8).split("\n")) {
                if (line.isBlank() || line.startsWith("#")) continue;
                if (line.startsWith(test + "\t")) out.add(line);
            }
            return out;
        } catch (java.io.IOException e) {
            throw new java.io.UncheckedIOException(e);
        }
    }

    /** #253 r6: the crossed cases admitted (RawI8.exception), for the report. */
    static final List<String> CROSSED = Collections.synchronizedList(new ArrayList<>());

    /**
     * #262 V1010/V1011 (the refuse-more entry condition, as RawI8.refuseMore in the legs): the Aiken validator refuses at
     * the position's entry: untraced for every class; for a read state (class 1/2) also its one entry key alone
     * ({@code #read:<word>.<n>}). A traced downstream Aiken refusal at an otherwise eligible position is no refuse-more.
     */
    static boolean refusedAtEntry(RawContexts.Variant v, PlutusData ctx, Program julc, PlutusData params, String klass, List<String> aikenTraces) {
        // RawI8.refuseMore, the legs' one decision: the position's class, and for a read (class 1/2) its entry key as the
        // evaluated arm names it (RawArm over the build's description; without one, no key: untraced only).
        String k = klass.startsWith("D12 class 1/2") ? "1/2" : klass.startsWith("D12 class 4") ? "4" : "2";
        String word = arm(ctx), entry = null;
        int n = 0;
        var m = java.util.regex.Pattern.compile("^reference inputs (\\d+): .*$").matcher(v.name());
        var d = description(julc);
        if (k.equals("1/2") && m.matches() && d != null) {
            try {
                var a = org.julclang.state.testkit.RawArm.of(d, params, ctx, null);
                // #245 r7 C231: the read's identity, as the legs establish it (RawArm.readAt).
                n = a.word() == null ? 0 : org.julclang.state.testkit.RawArm.readAt(ctx, Integer.parseInt(m.group(1)), a);
                if (n > 0) {
                    word = a.word();
                    entry = "#read:" + word + "." + n;
                }
            } catch (RuntimeException e) {
                entry = null;   // no key: untraced only
            }
        }
        var p = new org.julclang.state.testkit.RawI8.Position(k, klass, word, entry, n);
        return org.julclang.state.testkit.RawI8.refuseMore(p, aikenTraces) != null;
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
            RAN.add(context.getRequiredTestClass().getName());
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
                    + " refused by it alone outside them, " + t[4] + " accepted by it alone, " + t[6]
                    + " refused by it alone on off-ledger contexts (pinned), " + t[7] + " both-refuse trace differences on off-ledger contexts (pinned)");
            int[] tt = TRACE_TALLY.getOrDefault(name, new int[3]);
            System.out.println("[aiken raw] " + name.replaceAll(".*\\.", "") + ": complete trace lists compared on " + tt[0] + " ledger-shaped bases ("
                    + tt[1] + " off-ledger bases, verdicts only); " + tt[2] + " both-refuse differences admitted as D12 crossed cases (RawI8.exception)");
            String simple = name.replaceAll(".*\\.", "");
            synchronized (OFF_LEDGER) {
                OFF_LEDGER.stream().filter(x -> x.startsWith(simple + " ")).forEach(x -> System.out.println("[aiken raw]   OFF-LEDGER BASE " + x));
            }
            var failures = new ArrayList<String>(PROBLEMS.getOrDefault(name, List.of()));
            // #253 r6 (the coordinator's ruling): the off-ledger bases pinned exactly per test class.
            int pinned = OFF_LEDGER_PINS.getOrDefault(simple, 0);
            if (tt[1] != pinned) failures.add(name + ": " + tt[1] + " off-ledger rule-8 bases, " + pinned + " pinned (AikenRawContextGate.OFF_LEDGER_PINS)");
            // #253 r7 (the coordinator's ruling (A)): the Aiken-only refusals on them, every occurrence, pinned exactly.
            List<String> rows;
            synchronized (OFF_LEDGER_REFUSALS) {
                rows = OFF_LEDGER_REFUSALS.stream().filter(x -> x.startsWith(simple + "\t")).sorted().toList();
            }
            rows.forEach(x -> System.out.println("[aiken raw]   OFF-LEDGER REFUSAL PIN\t" + x));
            new java.util.TreeSet<>(LABELS_CHECKED).stream().filter(x -> x.startsWith(name + "\t"))
                    .forEach(x -> System.out.println("[aiken raw]   F70 LABEL CHECKED " + x.substring(name.length() + 1)));
            failures.addAll(offLedgerRefusalProblems(simple, rows, offLedgerRefusalPins(simple)));
            // #253 r7 (2a; confirmed by ADR r36 review F65): class 4's crossed cases through a handler's require, every occurrence pinned.
            List<String> required;
            synchronized (CROSSED_REQUIRE) {
                required = CROSSED_REQUIRE.stream().filter(x -> x.startsWith(simple + "\t")).sorted().toList();
            }
            required.forEach(x -> System.out.println("[aiken raw]   CROSSED REQUIRE PIN\t" + x));
            for (String p0 : offLedgerRefusalProblems(simple, required, pins("/aiken-gate-crossed-require.tsv", simple))) {
                failures.add(p0.replace(": off-ledger refusal ", ": crossed case through a handler's require "));
            }
            if (!failures.isEmpty()) {
                throw new AssertionError("ADR-0026 D10 rule 8 (raw contexts): " + failures.size() + " problems\n  " + String.join("\n  ", failures));
            }
        }
    }
}
