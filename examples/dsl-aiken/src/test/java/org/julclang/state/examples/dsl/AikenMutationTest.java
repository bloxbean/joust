package org.julclang.state.examples.dsl;

import org.julclang.state.aiken.AikenCompiler;
import org.julclang.state.aiken.Blueprint;
import org.julclang.state.aiken.ScriptHandOff;
import org.julclang.state.processor.AikenCheckIds;
import org.junit.jupiter.api.Order;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.io.PrintStream;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.concurrent.Callable;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.*;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/**
 * ADR-0026 D10/I7, "no surviving mutant", for the M1 contracts' Aiken validators. Each mutant is the kept generated
 * project ({@code build/aiken/project-<random>}, the one the processor built) with one check switched off, rebuilt with the pinned
 * compiler in a temporary copy:
 * <ul>
 *   <li><b>conjunct</b>: one validator check switched off where it is computed (its forced {@code let ok__N = <check>}
 *       becomes {@code = True}): every check of ValidatorGenerator's recorded list the generator emitted as a check, named
 *       by its identifier ({@code Vault spend:Close allocated:in+received}; {@link AikenCheckIds}), and the spend
 *       dispatch's kind test ({@code if instance.is_instance_token(id)} becomes {@code if True}). The arm's other
 *       recorded checks are its bindings ({@code ownInput}, {@code instanceId}, {@code inlineDatum}, {@code uniqueOutput},
 *       {@code run:*}, {@code payouts:result}: an {@code expect} or a failing {@code let}), not mutated here;</li>
 *   <li><b>support</b>: one check inside the support library ({@code lib/joust/{context,instance,payout,time}.ak}, #234
 *       review D1, C7): every conjunct of an {@code and { … }}, every operand of an {@code &&}, each branch of a
 *       conjunct {@code if}, a {@code when} arm's condition, the condition of an {@code if} comparing (==) inside a check,
 *       and a one-expression check's body, each replaced by {@code True}; and a few rewrites that weaken a check rather
 *       than drop it ({@link #REWRITES}, {@link #OWED}: a sum taken as one term, {@code ==} as {@code >=}, an exact list
 *       pattern as a prefix);</li>
 *   <li><b>require</b>: one {@code require} (or generated check, {@code #pay}, {@code #key}, …) of the emitted transitions
 *       whose condition is replaced by {@code True}.</li>
 * </ul>
 * The contract's scenarios ({@link Scenarios}: the copied tests, {@link M1VectorsAikenTest}, {@link M1RefusalsAikenTest}
 * and, for the test-only {@code Probe}, {@link ProbeAikenTest}) then run with the mutant as the Aiken leg. The mutant is
 * killed only by a verdict that differs from the JuLC validator's on that contract (#234 review C6). A scenario that
 * fails without one, or a contract none of whose transactions reached the legs, fails this test separately: it is a
 * broken run, not a kill. In a traced run (-Pjoust.traces) the mutants are the traced validators built at the traced
 * level ({@code -t compact}), as the legs they replace (#234 review C3), and a mutant whose only difference is a
 * refusal's trace class is killed by its trace (I8). A support-library mutant no scenario kills is run against the
 * support library's unit tests (a boundary kill). A mutant that survives all of these fails this test unless {@link D10}
 * lists its exact id with the reason it cannot change a verdict on a ledger; D10 also checks every check kind is killed,
 * the citations, stale entries and the group mutants (#226 F21, F22). D10 is decided on the traced run (CI's).
 * {@code -PaikenMutants=false} leaves this test out of a quick run.
 */
@Order(Integer.MAX_VALUE)
class AikenMutationTest {

    static final Path PROJECT = AikenLegs.keptProject();
    static final String PKG = "org.julclang.state.examples.dsl";

    static String equivalent(String id) {
        var e = D10.equivalent(id, M2);
        return e == null ? null : e.reason();
    }

    /** The repository (the test runs in examples/dsl-aiken). */
    static final Path ROOT = Path.of(System.getProperty("user.dir")).toAbsolutePath().getParent().getParent();

    enum Kind { CONJUNCT, SUPPORT, REQUIRE, GROUP }

    /**
     * One mutant: what it switches off, the file it rewrites, and the contracts whose validator it can change. {@code allBut},
     * for a group mutant (ADR-0026 D10 rule 3, r6): per member, the sources with every other member removed and this one
     * kept (the member's confirmation compares that build with the group's on one vector).
     */
    record Mutant(Kind kind, String id, String file, String source, List<String> contracts, String text, Map<String, String> sources,
                  Map<String, Map<String, String>> allBut) {
        Mutant(Kind kind, String id, String file, String source, List<String> contracts, String text) {
            this(kind, id, file, source, contracts, text, Map.of(file, source));
        }

        Mutant(Kind kind, String id, String file, String source, List<String> contracts, String text, Map<String, String> sources) {
            this(kind, id, file, source, contracts, text, sources, Map.of());
        }

        Mutant withContracts(List<String> cs) {
            return new Mutant(kind, id, file, source, cs, text, sources, allBut);
        }

        Mutant(Kind kind, String id, String file, String source, List<String> contracts) {
            this(kind, id, file, source, contracts, null);
        }
    }

    /** The recorded checks an arm emits as bindings (an expect or a failing let), not as conjuncts. */
    static final Pattern BINDINGS = Pattern.compile("ownInput|instanceId|inlineDatum|uniqueOutput|run:\\w+|payouts:result"
            // ADR-0026 M2: the asset path's bindings (the lifecycle token, the Funds record, what was offered or deposited,
            // a cross-contract read).
            + "|lifecycleToken|assets|funds:\\w+|reads:.+");
    /** The recorded checks one {@code j__settle(...)} conjunct of the asset path covers, after its {@code settle:} id. */
    static final Pattern SETTLED = Pattern.compile("(payouts|sends|mint|accepted|deposits|receives):.*");

    /** The ids with each {@code settle:} id and the ids it covers made one check ({@code settle:...+sends:...}). */
    static List<String> settled(List<String> ids) {
        var out = new ArrayList<String>();
        for (String id : ids) {
            int last = out.size() - 1;
            if (last >= 0 && out.get(last).startsWith("settle:") && SETTLED.matcher(id).matches()) out.set(last, out.get(last) + "+" + id);
            else out.add(id);
        }
        return out;
    }

    /** A check's forced binding (#230's I8 order): {@code let ok__N = <the check>}, then {@code expect j__seq(ok__N)}. */
    static final Pattern CHECK = Pattern.compile("^(\\s*let (ok__\\d+) = )(.+)$");
    /** The dispatch's kind test, once for every spend arm, before the datum is read. */
    static final Pattern KIND = Pattern.compile("^(\\s*if )instance\\.is_instance_token\\(id\\)( \\{)$");

    /** Per arm (as {@link #armOf} names them), each forced check's binding name and its trace name in a traced source. */
    static Map<String, Map<String, String>> traceNames(String traced) {
        var out = new LinkedHashMap<String, Map<String, String>>();
        // A forced check's name is keyed by its local (ok__N); a check in the conjunction as it is, by its expression (m2b's
        // generator leaves a check that cannot fail in place, #230 V11).
        Pattern name = Pattern.compile("debug\\.check\\((.+), @\"([^\"]*)\"\\),?$");
        String[] where = {"?", "?"};
        for (String l : traced.split("\n", -1)) {
            armOf(l, where);
            Matcher m = name.matcher(l);
            if (m.find()) out.computeIfAbsent(where[1], k -> new LinkedHashMap<>()).put(m.group(1), m.group(2));
        }
        return out;
    }

    /**
     * A validator check: its line, its key in the traced names (the forced local, or the expression), the check's
     * expression, and the line with the check switched off.
     */
    record Site(int line, String key, String expr, String off) {}

    /** Arms whose checks do not pair with the recorded ones (all listed at once; the enumeration then fails). */
    static final List<String> SHAPE = java.util.Collections.synchronizedList(new ArrayList<>());

    static final Pattern FORCED = Pattern.compile("ok__\\d+");
    static final Pattern TRACED_CHECK = Pattern.compile("^(\\s*debug\\.check\\()(.+)(, @\"[^\"]*\"\\),?)$");

    /**
     * Each arm's checks, in the order of its result: a conjunction {@code and { ... }} or a single expression. A check
     * that can fail is a forced local ({@code let ok__N = e}, named in the conjunction), switched off where it is
     * computed; a check that cannot fail sits in the conjunction as it is (#230 V11), and is switched off there. Traced,
     * each entry is wrapped as {@code debug.check(e, @"name")}.
     */
    static Map<String, List<Site>> sites(String[] lines, String contract) {
        var out = new LinkedHashMap<String, List<Site>>();
        String[] where = {"?", "?"};
        var lets = new HashMap<String, Integer>();
        int armIndent = -1;
        // A contract with one call of no fields binds nothing: its arm is the spend dispatch's instance branch.
        var calls = new ArrayList<String>();
        for (int i = 0; i < lines.length; i++) {
            if (!lines[i].equals("pub type Calls {")) continue;
            for (int j = i + 1; j < lines.length && !lines[j].equals("}"); j++) calls.add(lines[j].strip().split("[ {]")[0]);
        }
        for (int i = 0; i < lines.length; i++) {
            String line = lines[i];
            String before = where[1];
            armOf(line, where);
            int indent = line.length() - line.stripLeading().length();
            if (KIND.matcher(line).matches() && calls.size() == 1 && where[0].equals("spend")) {
                where[1] = "spend:" + calls.get(0).replaceFirst("^Call", "");
                armIndent = indent;
                lets.clear();
                continue;
            }
            if (!where[1].equals(before) || (ARM.matcher(line).find() && line.strip().endsWith("-> {"))) {
                // An arm `X { .. } -> {`; a single-call contract binds its one call (`let CallX { .. } = redeemer`) at the
                // arm body's indentation.
                armIndent = line.strip().endsWith("-> {") ? indent : line.strip().endsWith("= redeemer") ? indent - 2 : -1;
                lets.clear();
                continue;
            }
            if (armIndent < 0 || indent != armIndent + 2) continue;
            String t = line.strip();
            Matcher let = CHECK.matcher(line);
            if (let.matches()) {
                lets.put(let.group(2), i);
                continue;
            }
            if (t.startsWith("let ") || t.startsWith("expect ") || t.equals("}")) continue;
            var entries = new ArrayList<Integer>();
            if (t.equals("and {")) {
                int j = i + 1;
                for (; j < lines.length && !lines[j].strip().equals("}"); j++) entries.add(j);
                i = j;
            } else if (i + 1 < lines.length && lines[i + 1].strip().startsWith("}")
                    && lines[i + 1].length() - lines[i + 1].stripLeading().length() == armIndent) {
                entries.add(i);
            } else {
                continue;
            }
            var arm = out.computeIfAbsent(where[1], k -> new ArrayList<>());
            for (int j : entries) {
                String entry = lines[j];
                String lead = entry.substring(0, entry.length() - entry.stripLeading().length());
                String body = entry.strip();
                String tail = "";
                Matcher tr = TRACED_CHECK.matcher(entry);
                if (tr.matches()) {
                    lead = tr.group(1);
                    body = tr.group(2);
                    tail = tr.group(3);
                } else if (body.endsWith(",")) {
                    body = body.substring(0, body.length() - 1);
                    tail = ",";
                }
                if (body.equals("True")) continue;
                if (FORCED.matcher(body).matches()) {
                    Integer at = lets.get(body);
                    assertNotNull(at, contract + " " + where[1] + ": " + body + " is not computed in the arm");
                    Matcher m = CHECK.matcher(lines[at]);
                    assertTrue(m.matches());
                    arm.add(new Site(at, body, m.group(3), m.group(1) + "True"));
                } else {
                    arm.add(new Site(j, body, body, lead + "True" + tail));
                }
            }
            armIndent = -1;
        }
        return out;
    }

    static final Pattern ARM = Pattern.compile("^\\s*(?:(mint|spend)\\(|(?:let )?(\\w+)(?: \\{.*\\})?(?: -> \\{| = redeemer)$)");

    /** Tracks the section (where[0]) and the arm (where[1], {@code mint:CreateInstance}, {@code spend:Increment}). */
    static void armOf(String line, String[] where) {
        Matcher a = ARM.matcher(line);
        if (!a.find()) return;
        if (a.group(1) != null) where[0] = a.group(1);
        else where[1] = where[0] + ":" + (where[0].equals("spend") && a.group(2).startsWith("Call") ? a.group(2).substring(4) : a.group(2));
    }

    /**
     * #234 review D13: builds and scenario runs share the machine's cores (a 4-core runner: about 4 times the 2-compiler
     * sequential run), and the test has its own time limit, sized for the CI runner rather than the build's 10-minute
     * default for a hung test.
     */
    /**
     * #245 r3: the workflow's traced mutation step allows at least {@link #TEST_MINUTES} plus {@link #CI_STEP_MARGIN_MINUTES},
     * and its job more than the step: the inner limits always fire first, as a test failure with its diagnostics.
     */
    @Test
    void theCiAllowance_coversTheInnerLimits() throws Exception {
        Path wf = Path.of(AikenLegs.prop("joust.aiken.leg.dir")).resolve("../.github/workflows/build.yml").normalize();
        List<String> lines = java.nio.file.Files.readAllLines(wf);
        int step = -1, job = -1;
        for (int i = 0; i < lines.size(); i++) {
            String l = lines.get(i).strip();
            if (l.startsWith("- name: Test the M1 and M2 contracts traced, with their mutants")) {
                for (int k = i + 1; k < lines.size() && !lines.get(k).strip().startsWith("- name:"); k++) {
                    String x = lines.get(k).strip();
                    if (x.startsWith("timeout-minutes:")) step = Integer.parseInt(x.substring(16).strip());
                }
                for (int k = i - 1; k >= 0 && job < 0; k--) {
                    String x = lines.get(k).strip();
                    if (x.startsWith("timeout-minutes:") && lines.get(k).indexOf('t') == 4) job = Integer.parseInt(x.substring(16).strip());
                }
            }
        }
        assertTrue(step >= TEST_MINUTES + CI_STEP_MARGIN_MINUTES, wf + ": the traced mutation step allows " + step + " minutes, the test "
                + TEST_MINUTES + " plus " + CI_STEP_MARGIN_MINUTES);
        assertTrue(job > step, wf + ": the job allows " + job + " minutes, the step " + step);
    }

    private static final Object STILLBORN = new Object();
    static final int PARALLEL = Math.max(2, Runtime.getRuntime().availableProcessors());

    /**
     * #245 r3 (Codex's timeout note): one budget for the mutation run, inside CI's. The workflow's traced step allows 240
     * minutes (the job 330); the test gets 210 of them (the step's builds and the module's other tests keep 30), and the
     * toolchain leg's child JVMs wait until the test's own deadline less 5 minutes ({@link AikenLegRun#DEADLINE}), never a
     * separate per-child limit. {@link #theCiAllowance_coversTheInnerLimits} reads the workflow and holds this.
     */
    static final int TEST_MINUTES = 210;
    static final int CI_STEP_MARGIN_MINUTES = 30;

    @Test
    @org.junit.jupiter.api.Timeout(value = TEST_MINUTES, unit = java.util.concurrent.TimeUnit.MINUTES)
    void everyAikenCheckIsKilledBySomeScenario() throws Exception {
        assumeTrue(Boolean.parseBoolean(System.getProperty("joust.aiken.mutants", "true")), "-PaikenMutants=false");
        AikenLegRun.DEADLINE.set(System.nanoTime() + java.util.concurrent.TimeUnit.MINUTES.toNanos(TEST_MINUTES - 5));
        AikenCompiler cc = AikenCompiler.locate(Path.of(AikenLegs.prop("joust.aiken.compiler")));
        var contracts = new ArrayList<>(AikenParityTest.SCENARIOS);
        contracts.addAll(AikenLegs.PROBES);
        // ADR-0026 M2: the contracts whose scenarios are the toolchain's four-way tests (AikenLegMutants, in its own JVMs).
        // TEST ONLY: the M2 probes (#245) are mutated with them, on the same four-way tests.
        var legContracts = M2 ? java.util.stream.Stream.concat(AikenParityTest.CONTRACTS.stream().filter(c -> !contracts.contains(c)),
                AikenLegs.LEG_PROBES.stream()).toList() : List.<String>of();
        var all = new ArrayList<>(contracts);
        all.addAll(legContracts);
        var mutants = enumerate(all);
        var singles = mutants.stream().map(Mutant::id).toList();
        // Debugging only (-PaikenInventory=<file>): the inventory, one mutant a line (kind, id, file, the contracts it runs on,
        // sorted), and no run: a merge's before and after compare by it (#253: the m3b merge is lossless).
        String inventory = System.getProperty("joust.aiken.inventory");
        if (inventory != null) {
            var lines = new ArrayList<String>();
            for (var m : java.util.stream.Stream.concat(mutants.stream(), groups(mutants).stream()).toList()) lines.add(m.kind() + "\t" + m.id() + "\t" + m.file() + "\t" + new java.util.TreeSet<>(m.contracts()));
            lines.add("#unreached\t" + new java.util.TreeSet<>(UNREACHED));
            lines.add("#m3only-reached\t" + new java.util.TreeSet<>(M3_ONLY_REACHED.keySet()));
            int n = lines.size() - 2;
            java.util.Collections.sort(lines);
            Files.write(Path.of(inventory), lines);
            System.out.println("[aiken mutants] inventory: " + n + " mutants written to " + inventory + "; none run");
            return;
        }
        // #245 r2 C92: an unreached adapter check has a disposition; value.from_ledger's valid is reached (via effects.ledger).
        // #253 r5 V618: in the M1 run (no -Pjoust.aiken.mutantsM2), the adapter functions only the M2 corpus reaches are
        // unreached here and tried in the M2 run (UNREACHED_IN_M1); each must be unreached here (no stale entry), and the
        // M2 run's adapterReachability_crossesSupportModules requires each reached there.
        assertEquals(List.of(), UNREACHED.stream().filter(id -> !UNREACHED_WHY.containsKey(id.substring(0, id.indexOf(':')))
                && (M2 || !UNREACHED_IN_M1.containsKey(id.substring(0, id.indexOf(':'))))).toList(),
                "adapter checks unreached without a disposition (UNREACHED_WHY" + (M2 ? "" : ", UNREACHED_IN_M1") + ")");
        if (!M2) {
            var unreachedFns = new java.util.TreeSet<String>();
            UNREACHED.forEach(id -> unreachedFns.add(id.substring(0, id.indexOf(':'))));
            assertTrue(unreachedFns.containsAll(UNREACHED_IN_M1.keySet()), "UNREACHED_IN_M1 names a function the M1 run reaches: "
                    + new java.util.TreeSet<>(UNREACHED_IN_M1.keySet()) + " against " + unreachedFns);
        }
        if (M2) assertTrue(singles.contains("value.from_ledger: expect valid(r)"), "value.from_ledger's valid is a mutant (C92)");
        mutants.addAll(groups(mutants));
        // Debugging only (-PaikenMutantFilter=<regex>): the mutants whose id matches; the run then fails at its end.
        String filter = System.getProperty("joust.aiken.mutantFilter");
        if (filter != null) mutants.removeIf(m -> !java.util.regex.Pattern.compile(filter).matcher(m.id()).find());
        // The scope, for .github/ci/check-aiken-parity.py --m2 (the M2 run must not pass as an M1 one).
        System.out.println("[aiken mutants] scope: " + (M2 ? "M1+M2" : "M1") + ", " + all.size() + " contracts ("
                + legContracts.size() + " on the toolchain's four-way tests), " + SUPPORT_MODULES.size() + " support modules");
        System.out.println("[aiken mutants] " + mutants.size() + " mutants: " + count(mutants, Kind.CONJUNCT) + " validator checks, "
                + count(mutants, Kind.SUPPORT) + " support-library checks, " + count(mutants, Kind.REQUIRE) + " transition requires"
                + (AikenLegs.TRACES ? " (traced validators, -t compact)" : ""));

        // The unmutated scenarios pass on both legs (the baseline every kill is measured against).
        // #234 r12 C191: the baseline's own skips are captured (not left in the parity summary's global record, which has
        // already been gated), reported in the mutation report and gated here, before any mutant runs.
        var baselineSkips = new org.julclang.state.testkit.Untranslated();
        AikenLegs.CAPTURE.set(baselineSkips);
        Scenarios.Result baseline;
        try {
            baseline = Scenarios.run(contracts, true);   // the four-way tests' baseline runs in AikenLegMutants (its skips break it)
        } finally {
            AikenLegs.CAPTURE.remove();
        }
        System.out.println("[aiken mutants] baseline untranslated: " + baselineSkips.size() + " contexts skipped in the unmutated run (retarget refuses them)");
        baselineSkips.all().forEach(s -> {
            System.out.println("[aiken mutants]   baseline untranslated " + s);
            MUTANT_UNTRANSLATED.add("#baseline: " + s);
        });
        assertEquals(List.of(), org.julclang.state.testkit.Untranslated.problems(baselineSkips.all(), AikenLegs.EXPECTED_UNTRANSLATED),
                "contexts the unmutated mutation baseline could not compare (the retargeting refuses them)");
        assertEquals(List.of(), baseline.failures(), "the scenarios fail without a mutant");
        assertEquals(List.of(), AikenLegs.OBSERVER_ERRORS, "the Aiken leg's observer failed in the unmutated baseline (#234 r13 C194)");
        assertEquals(List.of(), AikenLegs.ORDER_MISMATCHES, "the unmutated validators evaluate a context otherwise out of ledger order");

        // Each mutant is built (one compiler process per temporary project) and then run (its scenarios, on the thread that
        // built it: AikenLegs.MUTANT is per thread), PARALLEL at a time; the results are read in the mutants' order.
        // #253 C135: the unmutated scripts, against which a pinned M3-only mutant's build is compared (a mutant that changes
        // an M1 contract's compiled script is reached by it, whatever the call graph says).
        // #253 (r5): over every contract a pinned mutant is built for (`all`: the M2 leg contracts too). Built over the scenario
        // contracts only, every M2 contract's script was missing from the baseline and so reported as changed.
        Map<String, String> baselineScripts = M3_ONLY_SEEN.isEmpty() ? Map.of()
                : build(cc, new Mutant(Kind.SUPPORT, "baseline", "lib/joust/instance.ak", null, List.copyOf(all), null, Map.of()));
        var pool = Executors.newFixedThreadPool(PARALLEL);
        var results = new ArrayList<Future<Object[]>>();   // {by (or null), broken notes, order notes}, or a build failure
        PrintStream out = System.out;
        System.setOut(new PrintStream(java.io.OutputStream.nullOutputStream()));   // the scenarios' own output, once for all
        try {
            for (Mutant m : mutants) {
                results.add(pool.submit((Callable<Object[]>) () -> {
                    Map<String, String> scripts;
                    var allBut = new LinkedHashMap<String, String>();   // a group's member -> its "all but" script (its one contract)
                    try {
                        scripts = build(cc, m);
                        for (var e : m.allBut().entrySet()) {
                            allBut.put(e.getKey(), build(cc, new Mutant(Kind.GROUP, m.id() + " but " + e.getKey(), m.file(), null, m.contracts(), null,
                                    e.getValue())).get(m.contracts().get(0)));
                        }
                    } catch (Exception e) {   // did not compile: a stillborn mutant, never run
                        return new Object[]{STILLBORN, String.valueOf(e.getMessage()).lines().findFirst().orElse("")};
                    }
                    if (M3_ONLY.containsKey(m.id())) {
                        var changed = new ArrayList<String>();
                        for (var e : scripts.entrySet()) if (!e.getValue().equals(baselineScripts.get(e.getKey()))) changed.add(e.getKey());
                        if (!changed.isEmpty()) M3_ONLY_REACHED.merge(m.id(), "changes the compiled script of " + changed, (x, y) -> x + "; " + y);
                        M3_ONLY_CHANGED.computeIfAbsent(m.id(), k -> new java.util.concurrent.ConcurrentSkipListSet<>()).addAll(changed);   // #253 r5 C193
                    }
                    var broken = new ArrayList<String>();
                    var notes = new ArrayList<String>();
                    var confirmed = new TreeMap<String, String>();
                    var sameKeys = new java.util.TreeSet<String>();
                    var here = m.contracts().stream().filter(contracts::contains).toList();
                    String by = here.isEmpty() ? null : kill(m.withContracts(here), scripts, allBut, broken, notes, confirmed, sameKeys);
                    // Not killed here by a verdict: the four-way tests try its other contracts (deferred, in AikenLegMutants); a
                    // verdict there outranks a trace kill here (a group mutant needs one; a citation names verdict kills). A group
                    // whose members are not all confirmed here tries there too; and a mutant whose kind may be REDECODE (its
                    // same-key refusals are collected on both).
                    var later = m.contracts().stream().filter(legContracts::contains).toList();
                    boolean verdictHere = by != null && !by.endsWith(TRACE);
                    boolean more = !verdictHere || confirmed.size() < allBut.size() || D10.redecode(m.id(), M2);
                    return new Object[]{by, broken, notes, more && !later.isEmpty() ? deferred(m, later, scripts, allBut) : null, confirmed, sameKeys};
                }));
            }
            var survivors = new ArrayList<String>();
            var stillborn = new ArrayList<String>();
            var broken = new ArrayList<String>();
            var texts = new java.util.HashMap<String, String>();
            var killedBy = new TreeMap<String, Integer>();
            int killed = 0;
            var verdictKilled = new java.util.HashSet<String>();
            var traceKilled = new java.util.HashSet<String>();
            var groupVerdicts = new TreeMap<String, Boolean>();
            var groupConfirmed = new TreeMap<String, java.util.Set<String>>();
            var sameKeys = new TreeMap<String, java.util.Set<String>>();
            var outcomes = new ArrayList<String>();
            var batch = new ArrayList<String>();
            var rows = new ArrayList<Object[]>();
            for (int i = 0; i < mutants.size(); i++) {
                Object[] r = results.get(i).get();   // a run that throws fails the test (its cause attached)
                rows.add(r);
                if (r[0] != STILLBORN && r[3] != null) batch.add((String) r[3]);
            }
            Map<String, Object[]> legResults = batch.isEmpty() ? Map.of() : AikenLegRun.run(batch, broken);
            if (!batch.isEmpty()) {
                var line = new StringBuilder("[aiken mutants] four-way scenarios (toolchain), unmutated: ");
                AikenLegRun.BASELINE.forEach((c, t) -> line.append(c).append(' ').append(t[0]).append(" tests/").append(t[1]).append(" evaluations; "));
                out.println(line);
                for (String c : legContracts) {
                    int[] t = AikenLegRun.BASELINE.get(c);
                    if (t == null || t[0] == 0 || t[1] == 0) broken.add(c + ": no four-way test reaches its Aiken leg unmutated");
                }
            }
            for (int i = 0; i < mutants.size(); i++) {
                Mutant m = mutants.get(i);
                Object[] r = rows.get(i);
                if (r[0] == STILLBORN) {
                    stillborn.add(m.id() + ": " + r[1]);
                    continue;
                }
                if (r[3] != null) {
                    Object[] leg = legResults.get(m.id());
                    assertNotNull(leg, m.id() + ": no result from the four-way tests");
                    // A verdict on the four-way tests; else the trace kill here (r[0]); else a trace kill there.
                    if (leg[0] == null && r[0] == null && leg[3] != null) TRACE_DETAIL.put(m.id(), (String) leg[3]);
                    @SuppressWarnings("unchecked") var cf = new TreeMap<String, String>((Map<String, String>) r[4]);
                    @SuppressWarnings("unchecked") var lc = (Map<String, String>) leg[4];
                    lc.forEach(cf::putIfAbsent);
                    @SuppressWarnings("unchecked") var sk = new java.util.TreeSet<String>((java.util.Set<String>) r[5]);
                    @SuppressWarnings("unchecked") var ls = (java.util.Set<String>) leg[5];
                    sk.addAll(ls);
                    r = new Object[]{leg[0] != null ? leg[0] : r[0] != null ? r[0] : leg[2] != null ? leg[2] + TRACE : null,
                            concat((List<?>) r[1], (List<?>) leg[1]), r[2], null, cf, sk};
                }
                String by = (String) r[0];
                @SuppressWarnings("unchecked") var sameKeysOf = (java.util.Set<String>) r[5];
                if (!sameKeysOf.isEmpty()) sameKeys.put(m.id(), sameKeysOf);
                // A trace kill counts for a single mutant; a group mutant needs a verdict (D10 groups).
                if (m.kind() == Kind.GROUP) {
                    String gname = m.id().substring("group ".length());
                    groupVerdicts.put(gname, by != null && !by.endsWith(TRACE));
                    @SuppressWarnings("unchecked") var cf = (Map<String, String>) r[4];
                    groupConfirmed.put(gname, cf.keySet());
                    var unconfirmed = m.allBut().keySet().stream().filter(x -> !cf.containsKey(x)).toList();
                    outcomes.add("[aiken mutants]   outcome " + (by == null ? "survived" : by.endsWith(TRACE) ? "trace only" : "verdict")
                            + ": " + m.id() + (by == null ? "" : " on " + by) + detail(m.id(), by) + "; members confirmed " + cf.size() + " of "
                            + m.allBut().size() + (unconfirmed.isEmpty() ? "" : ", unconfirmed " + unconfirmed));   // printed with the others (System.out is off here)
                    cf.forEach((member, vector) -> outcomes.add("[aiken mutants]     confirmed: " + gname + " / " + member + " by " + vector));
                    @SuppressWarnings("unchecked") var gb = (List<String>) r[1];
                    broken.addAll(gb);
                    continue;
                }
                if (by != null && by.endsWith(TRACE)) traceKilled.add(m.id());
                else if (by != null) verdictKilled.add(m.id());
                outcomes.add("[aiken mutants]   outcome " + (by == null ? "survived" : by.endsWith(TRACE) ? "trace" : "verdict") + ": " + m.id()
                        + (by == null ? "" : " on " + by) + detail(m.id(), by));
                @SuppressWarnings("unchecked") var b = (List<String>) r[1];
                @SuppressWarnings("unchecked") var n = (List<String>) r[2];
                broken.addAll(b);
                ORDER_NOTED.addAll(n);
                if (by == null) {
                    survivors.add(m.id());
                    texts.put(m.id(), m.text());
                } else {
                    killed++;
                    killedBy.merge(m.kind() + " " + by + " (verdict)", 1, Integer::sum);
                }
            }
            System.setOut(out);
            // Boundary kills (#226 F21: "a check redundant on every arm needs a boundary vector"): a support-library mutant
            // no scenario kills is run against the support library's own unit tests; one failing is a kill, reported apart.
            var boundaryKilled = new java.util.HashSet<String>();
            var supportSurvivors = mutants.stream().filter(m -> m.kind() == Kind.SUPPORT && survivors.contains(m.id())).toList();
            if (!supportSurvivors.isEmpty()) {
                var baselineCheck = unitTests(cc, Map.of(), null);
                assertNull(baselineCheck, "the support library's unit tests fail unmutated: " + baselineCheck);
                var checks = new ArrayList<Future<String>>();
                for (Mutant m : supportSurvivors) checks.add(pool.submit(() -> unitTests(cc, m.sources(), m.file())));
                for (int i = 0; i < supportSurvivors.size(); i++) {
                    String failed = checks.get(i).get();
                    Mutant m = supportSurvivors.get(i);
                    if (failed == null) continue;
                    boundaryKilled.add(m.id());
                    survivors.remove(m.id());
                    killed++;
                    killedBy.merge(m.kind() + " " + m.file() + " (boundary)", 1, Integer::sum);
                    outcomes.replaceAll(o -> o.equals("[aiken mutants]   outcome survived: " + m.id()) ? "[aiken mutants]   outcome boundary: " + m.id()
                            + " by " + failed : o);
                }
            }
            // #253 C137: survivors are equivalent (D10's list, with its explanation), deferred (a pinned M3-only mutant no M1
            // contract reaches, killed by aikenLegM3NativeTest), or unexplained (a failure).
            var equivalentSurvivors = survivors.stream().filter(s -> equivalent(s) != null).toList();
            var deferred = survivors.stream().filter(s -> equivalent(s) == null && pinnedM3Only(s)).toList();
            var unexplained = survivors.stream().filter(s -> equivalent(s) == null && !pinnedM3Only(s)).toList();
            M3_ONLY.forEach((id, why) -> System.out.println("[aiken mutants] pinned M3-only mutant (" + why + "): " + id + ": "
                    + (!M3_ONLY_SEEN.contains(id) ? "NOT GENERATED" : M3_ONLY_REACHED.containsKey(id) ? "REACHED BY M1 (" + M3_ONLY_REACHED.get(id) + ")"
                    : "unreached by M1 (no call from any module, no M1 script changed)") + ", " + (survivors.contains(id) ? "survived" : "killed")));
            assertEquals(M3_ONLY.keySet(), M3_ONLY_SEEN, "the pinned M3-only mutants are generated (stale pin otherwise)");
            // #253 (coordinator, r5): a reached pin that survives is relieved only as a listed D10 equivalent (D10Lists, scope
            // M2) whose proof the run re-establishes: every M1 contract that reaches it does so only through
            // effects.by_action(..., False) (LITERAL_FALSE_ONLY), and these are exactly the contracts the entry names.
            System.out.println("[aiken mutants] pinned M3-only mutants reached only under the literal False of effects.by_action: " + LITERAL_FALSE_ONLY);
            assertEquals(List.of(), M3_ONLY_REACHED.keySet().stream().filter(survivors::contains).filter(id -> !deadUnderLiteralFalse(id)).toList(),
                    "pinned M3-only mutants that an M1 contract reaches and that still survive");
            System.out.println("[aiken mutants] D10: " + verdictKilled.size() + " killed by a verdict, " + traceKilled.size()
                    + " by a trace class alone (I8), " + boundaryKilled.size() + " by a support-library unit test alone (F21 boundary); "
                    + groupVerdicts.size() + " group mutants, "
                    + groupVerdicts.values().stream().filter(x -> x).count() + " killed by a verdict");
            outcomes.forEach(System.out::println);
            var d10report = new ArrayList<String>();
            var d10 = D10.problems(singles, verdictKilled, traceKilled, boundaryKilled, groupVerdicts, groupConfirmed, sameKeys, M2, ROOT, d10report);
            // #253: a pinned M3-only mutant no M1 contract reaches has no kill here by construction (its kind is its id).
            d10.removeIf(x -> M3_ONLY.keySet().stream().anyMatch(id -> pinnedM3Only(id) && x.equals("F21: the kind " + id + " has no kill (1 mutants)")));
            // #253 (r5): so has one dead under the literal False (a listed equivalent, re-proved above); M3 native kills it.
            d10.removeIf(x -> M3_ONLY.keySet().stream().anyMatch(id -> deadUnderLiteralFalse(id) && survivors.contains(id)
                    && x.equals("F21: the kind " + id + " has no kill (1 mutants)")));
            MISSING_GROUPS.forEach(g -> d10.add("group not generated: " + g));
            d10report.forEach(x -> System.out.println("[aiken mutants]   kind " + x));
            d10.forEach(x -> System.out.println("[aiken mutants]   D10 PROBLEM: " + x));
            assertNull(filter, "a run filtered by -PaikenMutantFilter (debugging only) is never a mutation run's evidence");
            // Single mutants here (killed + survived + did not compile); the group mutants are counted in the D10 line.
            System.out.println("[aiken mutants] " + (mutants.size() - groupVerdicts.size()) + " mutants, " + killed + " killed, " + survivors.size() + " survived ("
                    + equivalentSurvivors.size() + " equivalent, " + deferred.size() + " deferred to aikenLegM3NativeTest as pinned M3-only, "
                    + unexplained.size() + " unexplained), " + stillborn.size() + " did not compile, " + broken.size() + " broken runs");
            System.out.println("[aiken mutants] " + ORDER_NOTED.size() + " killed mutants also met out-of-order contexts that they evaluate"
                    + " otherwise as built (the mutant's own difference, on contexts no ledger admits; the kill is on the ordered context)");
            ORDER_NOTED.forEach(n -> System.out.println("[aiken mutants]   order: " + n));
            System.out.println("[aiken mutants] " + notMade().size() + " support-library candidates not made, each with its reviewed reason"
                    + " (#245 C81): " + notMade());
            System.out.println("[aiken mutants] " + UNREACHED.size() + " adapter checks in functions no built contract reaches (not run): " + UNREACHED);
            System.out.println("[aiken mutants] " + SETTLE_DEAD.size() + " settlement checks true by construction on their contract (not made, #245 C81):");
            new java.util.TreeSet<>(SETTLE_DEAD).forEach(x -> System.out.println("[aiken mutants]   settle dead: " + x));
            killedBy.forEach((k, n) -> System.out.println("[aiken mutants]   killed: " + k + " x" + n));
            survivors.forEach(s -> {
                String why = equivalent(s);
                System.out.println("[aiken mutants]   SURVIVED: " + s + (texts.get(s) == null ? "" : " [" + texts.get(s) + "]")
                        + (why != null ? " (equivalent: " + why + ")" : pinnedM3Only(s) ? " (deferred: pinned M3-only, " + M3_ONLY.get(s) + ")"
                        : " (UNEXPLAINED)"));
            });
            stillborn.forEach(s -> System.out.println("[aiken mutants]   did not compile: " + s));
            System.out.println("[aiken mutants] untranslated: " + MUTANT_UNTRANSLATED.size() + " contexts skipped in the baseline and mutant runs (retarget refuses them)");
            System.out.println("[aiken mutants] non-injective bases: " + MUTANT_NON_INJECTIVE.get()
                    + " contexts skipped in the mutant runs (C338: no rule-8 base; never a broken run)");
            MUTANT_UNTRANSLATED.forEach(s -> System.out.println("[aiken mutants]   untranslated " + s));
            broken.forEach(s -> System.out.println("[aiken mutants]   BROKEN RUN: " + s));
            assertEquals(List.of(), stillborn, "every mutant compiles");
            assertEquals(List.of(), broken, "mutant runs that failed without a verdict difference, or evaluated nothing");
            assertEquals(List.of(), unexplained, "surviving mutants (no scenario refuses what the mutant accepts)");
            assertEquals(List.of(), d10, "ADR-0026 D10 (#226 F21, F22): kinds, citations, stale entries, groups");
            // #234 final pass D43: the raw baseline's warm cache gives what a cold evaluation gives (verdicts and traces).
            System.out.println("[aiken mutants] raw baseline: " + AikenLegs.RAW_RECHECKED.size() + " cached outcomes evaluated again from cold, "
                    + AikenLegs.RAW_CACHE_MISMATCHES.size() + " differ");
            AikenLegs.RAW_CACHE_MISMATCHES.forEach(x -> System.out.println("[aiken mutants]   RAW CACHE MISMATCH: " + x));
            assertEquals(List.of(), List.copyOf(AikenLegs.RAW_CACHE_MISMATCHES), "the raw baseline cache: warm = cold");
        } finally {
            System.setOut(out);
            pool.shutdownNow();
        }
    }

    /**
     * ADR-0026 D10: a DEAD exemption for a support function that no validator calls ("no validator calls" in its reason)
     * holds only while nothing calls it. That means no validator, no transitions module, and no library function outside
     * the set of such functions (test blocks aside). Once something calls it, the exemption fails here instead of hiding
     * a survivor.
     */
    @Test
    void deadUncalledHelpers_areCalledByNothing() throws java.io.IOException {
        var uncalled = new java.util.TreeSet<String>();   // module.fn
        for (var x : D10.EXEMPT) {
            if (x.why() == D10.Exempt.DEAD && x.reason().contains("no validator calls")) uncalled.add(x.kind().substring(0, x.kind().indexOf(':')));
        }
        var calls = new ArrayList<String>();
        List<Path> files;
        try (var w = java.nio.file.Files.walk(PROJECT)) {
            files = w.filter(p -> p.toString().endsWith(".ak") && !PROJECT.relativize(p).toString().replace('\\', '/').startsWith("build/")).sorted().toList();
        }
        Pattern def = Pattern.compile("^(?:pub )?fn (\\w+)\\(");
        for (Path p : files) {
            String rel = PROJECT.relativize(p).toString();
            String module = rel.startsWith("lib/joust/") ? rel.substring("lib/joust/".length(), rel.length() - 3) : null;
            String enclosing = null;
            boolean inTest = false;
            var lines = read(p).split("\n", -1);
            for (int i = 0; i < lines.length; i++) {
                String line = lines[i];
                if (line.startsWith("test ")) inTest = true;
                else if (inTest && line.equals("}")) {
                    inTest = false;
                    continue;
                }
                if (inTest) continue;
                Matcher d = def.matcher(line);
                boolean isDef = d.find();
                if (isDef) enclosing = d.group(1);
                for (String u : uncalled) {
                    String m = u.substring(0, u.indexOf('.')), fn = u.substring(u.indexOf('.') + 1);
                    boolean own = m.equals(module);
                    if (!Pattern.compile((own ? "(?<![\\w.])" : "\\b" + Pattern.quote(m) + "\\.") + Pattern.quote(fn) + "\\(").matcher(line).find()) continue;
                    if (own && (isDef && fn.equals(enclosing) || uncalled.contains(m + "." + enclosing))) continue;
                    calls.add(rel + ":" + (i + 1) + " calls " + u);
                }
            }
        }
        assertEquals(List.of(), calls, "DEAD (no validator calls) helpers that something calls");
        System.out.println("[aiken mutants] DEAD uncalled helpers: " + uncalled + ", called by nothing");
    }

    /**
     * #245 r2 (D10): the DEAD entries of joust/address's constructor and arity checks (same_credential_data, same_staking,
     * decoded, address_ok, stake_data, paid_to) rest on every address and credential they read being decoded by Aiken first:
     * a field of a handler's typed redeemer or of a state read with {@code expect}, never params. These are all the calls of
     * the helpers that reach them, outside joust/address, each argument reviewed as such; a new call fails here until it is.
     * (address.credential_ok is not among them: params reach it, and its check is killed by a verdict.)
     */
    static final List<String> TYPED_ONLY_CALLS = List.of(
            "lib/org/julclang/state/examples/dsl/addrs/transitions.ak: jaddr.address_ok(a)",
            "lib/org/julclang/state/examples/dsl/addrs/transitions.ak: jaddr.address_ok(b)",
            "lib/org/julclang/state/examples/dsl/addrs/transitions.ak: jaddr.same_address(state.a, state.b)",
            "lib/org/julclang/state/examples/dsl/addrs/transitions.ak: jaddr.same_address(state.a, state.b)",
            "lib/org/julclang/state/examples/dsl/coins/transitions.ak: jaddr.address_ok(beneficiary)",
            "lib/org/julclang/state/examples/dsl/coins/transitions.ak: jaddr.payment_script(beneficiary)",
            "lib/org/julclang/state/examples/dsl/coins/transitions.ak: jaddr.payment_script(beneficiary)",
            "lib/org/julclang/state/examples/dsl/wards/transitions.ak: jaddr.address_ok(beneficiary)",
            // check__share(v): called only by check__list__share(shares), spread's typed argument.
            "lib/org/julclang/state/examples/dsl/wards/transitions.ak: jaddr.address_ok(builtin.head_list(builtin.snd_pair(builtin.un_constr_data(v))))",
            "lib/org/julclang/state/examples/dsl/wards/transitions.ak: jaddr.address_ok(to)",
            "lib/org/julclang/state/examples/dsl/wards/transitions.ak: jaddr.credential_cases(state.guard)",
            "lib/org/julclang/state/examples/dsl/wards/transitions.ak: jaddr.credential_cases(state.guard)",
            "lib/org/julclang/state/examples/dsl/wards/transitions.ak: jaddr.payment_key(state.beneficiary)",
            "lib/org/julclang/state/examples/dsl/wards/transitions.ak: jaddr.payment_script(to)",
            "lib/org/julclang/state/examples/dsl/wards/transitions.ak: jaddr.payment_script(to)",
            "lib/org/julclang/state/examples/dsl/wards/transitions.ak: jaddr.same_address(s.to, state.beneficiary)",
            "lib/org/julclang/state/examples/dsl/wards/transitions.ak: jaddr.same_address(to, state.beneficiary)",
            "lib/org/julclang/state/examples/dsl/wards/transitions.ak: jaddr.same_credential(g, jaddr.script_cred(j__v18))",
            "lib/org/julclang/state/examples/dsl/wards/transitions.ak: jaddr.same_credential(g, state.guard)");

    @Test
    void typedOnlyAddressHelpers_takeOnlyDecodedInputs() throws java.io.IOException {
        assumeTrue(M2, "the M2 contracts call the address helpers");
        List<Path> files;
        try (var w = java.nio.file.Files.walk(PROJECT)) {
            files = w.filter(p -> p.toString().endsWith(".ak") && !PROJECT.relativize(p).toString().replace('\\', '/').startsWith("build/")).sorted().toList();
        }
        // #245 r3 C110: resolved as reachability resolves them (refs): any qualifier or alias of joust/address, an imported
        // name or its alias, a call or a function value. A function value cannot be reviewed by its arguments: it is listed
        // as such, and fails the comparison until reviewed.
        var helpers = java.util.Set.of("address_ok", "same_address", "same_credential", "payment_key", "payment_script", "credential_cases", "hash_of");
        var modules = supportModuleTexts();
        var bodies = new LinkedHashMap<String, String>();
        for (var m : modules.entrySet()) functionBodies(m.getValue()).forEach((fn, body) -> bodies.put(m.getKey() + "." + fn, body));
        var found = new ArrayList<String>();
        for (Path p : files) {
            String rel = PROJECT.relativize(p).toString().replace('\\', '/');
            if (rel.equals("lib/joust/address.ak")) continue;
            // The module's code with its test blocks and comment lines blanked (positions kept).
            String[] lines = read(p).split("\n", -1);
            boolean inTest = false;
            for (int i = 0; i < lines.length; i++) {
                String line = lines[i];
                boolean blank = inTest || line.startsWith("test ") || line.strip().startsWith("//");
                if (line.startsWith("test ")) inTest = true;
                else if (inTest && line.equals("}")) inTest = false;
                if (blank) lines[i] = " ".repeat(line.length());
            }
            String code = String.join("\n", lines);
            for (Ref r : refs(names(modules.keySet(), bodies, read(p)), bodies, code, null)) {
                if (!r.fn().startsWith("address.") || !helpers.contains(r.fn().substring("address.".length()))) continue;
                if (!r.call()) {
                    found.add(rel + ": a function value " + code.substring(r.start(), r.end()) + " (" + r.fn() + ")");
                    continue;
                }
                int depth = 0, end = code.indexOf('(', r.end());
                for (; end < code.length(); end++) {
                    if (code.charAt(end) == '(') depth++;
                    else if (code.charAt(end) == ')' && --depth == 0) break;
                }
                found.add(rel + ": " + code.substring(r.start(), Math.min(end + 1, code.length())).replaceAll("\\s*\n\\s*", ""));
            }
        }
        java.util.Collections.sort(found);
        assertTrue(files.size() > 10, "the kept project's modules: " + files.size());
        assertEquals(TYPED_ONLY_CALLS.stream().sorted().toList(), found, "the address helpers' calls (TYPED_ONLY_CALLS): review a new one");
        System.out.println("[aiken mutants] address helpers called on decoded inputs only: " + found.size() + " calls reviewed");
    }

    /**
     * #245 C81: every asset contract's settlement checks (inside fn j__settle) are mutants, or hold by construction on the
     * contract (every call's literals), listed; every forced binding of the function is one or the other.
     */
    @Test
    void settleMutants_areTheChecksInsideTheSettlement() {
        var ids = new java.util.TreeSet<String>();
        int withSettle = 0;
        var all = new java.util.LinkedHashSet<>(AikenParityTest.CONTRACTS);
        all.addAll(AikenLegs.PROBES);
        all.addAll(AikenLegs.LEG_PROBES);
        for (String c : all) {
            Path f = PROJECT.resolve("validators/" + AikenParityTest.module(c) + ".ak");
            if (!Files.exists(f)) continue;
            String text = read(f);
            if (text.contains("\nfn j__settle(")) withSettle++;
            settleMutants(c, "validators/" + AikenParityTest.module(c) + ".ak", text).forEach(m -> ids.add(m.id()));
        }
        System.out.println("[aiken mutants] settlement mutants (" + ids.size() + ", " + withSettle + " contracts with a settlement):");
        ids.forEach(id -> System.out.println("[aiken mutants]   " + id));
        new java.util.TreeSet<>(SETTLE_DEAD).forEach(x -> System.out.println("[aiken mutants]   settle dead: " + x));
        if (M2) {
            assertTrue(withSettle >= 10, "the M2 asset contracts have settlements: " + withSettle);
            assertTrue(ids.contains("Coins spend settle:paid") && ids.contains("Dex spend settle:minted"), "known settlement checks: " + ids);
            assertTrue(SETTLE_DEAD.stream().anyMatch(x -> x.startsWith("Booth spend settle:paid:")), "Booth never pays: " + SETTLE_DEAD);
        }
    }

    /**
     * #234 review D1, C7: the support-library mutants are the checks inside the functions (Fable's single-conjunct list,
     * among them), and the time predicates are among them.
     */
    /**
     * #253 C135: a pinned mutant's function is reached through calls in other support modules too: effects.ak's caller of
     * {@code instance.is_state_address_of} reaches it, and so does a function calling that caller (unqualified, in its own
     * module); a function of the same name in another module, or a call to a similarly named function, does not.
     */
    @Test
    void reachingAcross_followsCallsThroughOtherModules() {
        var modules = new TreeMap<String, String>();
        modules.put("instance", """
                pub fn is_state_address_of(address, policy, staked) {
                  if staked { is_staked_state_address(address, policy) } else { is_state_address(address, policy) }
                }

                pub fn is_staked_state_address(address, policy) {
                  True
                }

                pub fn is_state_address(address, policy) {
                  True
                }
                """);
        modules.put("effects", """
                fn find_by(inputs, by, policy, staked) {
                  if !found && instance.is_state_address_of(i.output.address, policy, staked) { True } else { False }
                }

                pub fn sends_ok(inputs, by, policy) {
                  find_by(inputs, by, policy, False)
                }

                pub fn unrelated(x) {
                  instance.is_state_address_of_none(x) && is_state_address_of(x)
                }
                """);
        var reached = reachingAcross(modules, "instance", "is_staked_state_address");
        assertEquals(java.util.Set.of("instance.is_staked_state_address", "instance.is_state_address_of", "effects.find_by", "effects.sends_ok"),
                reached, "the indirect callers, across modules");
        String validator = "validator v { spend(d, r, o, tx) { effects.sends_ok(tx.inputs, by, policy) } }";
        assertTrue(reached.stream().anyMatch(q -> validator.contains(q + "(")), "a validator calling effects.sends_ok reaches the mutant");
        assertFalse(reached.contains("effects.unrelated"), "a similarly named call, or an unqualified call to another module's function");
        // The old, same-module reachability misses the indirect caller: the reason for C135.
        assertFalse(reaching(modules.get("instance"), "is_staked_state_address").contains("sends_ok"));
    }

    @Test
    void supportMutants_areTheChecksInsideTheFunctions() {
        var ids = new java.util.TreeSet<String>();
        for (String module : SUPPORT_MODULES) {
            for (var sm : supportMutants(module, read(PROJECT.resolve("lib/joust/" + module + ".ak")))) ids.add(sm.id());
        }
        System.out.println("[aiken mutants] support-library mutants (" + ids.size() + "):");
        ids.forEach(id -> System.out.println("[aiken mutants]   " + id));
        System.out.println("[aiken mutants] not made (#245 C81): " + notMade());
        for (String id : List.of("context.verify: signed", "context.verify: from_ok", "context.verify: to_ok",
                "context.starts_at: finite_time(c) == t", "context.ends_at: finite_time(c) == t",
                "context.verify: ctx.received >= 0",
                "context.verify: ctx.received == 0", "context.verify: ctx.balance == balance",
                "context.verify: ctx.valid_to - ctx.valid_from <= max_validity_ms", "context.starts_at: range.lower_bound.is_inclusive",
                "context.ends_at: !range.upper_bound.is_inclusive", "context.ends_at_or_before: finite_time(c) <= t",
                "instance.continues: datum_fits(next, max_datum_bytes)", "instance.continues: lovelace >= min_ada",
                "instance.only_burns: tokens != []", "payout.paid: received >= owed",
                "payout.paid: owed = the sum of the key's payouts -> this payout", "payout.paid: tagged_with(o, tag)",
                "time.after: ctx.valid_from >= t", "time.before: ctx.valid_to <= t", "instance.exact_value: actual == wanted",
                "instance.is_state_address_data: credential_is(builtin.head_list(fields), 1, policy)",
                "instance.is_state_address_data: is_none_data(builtin.head_list(builtin.tail_list(fields)))",
                "instance.continues: has_no_reference_script(output)",
                // #234 review C12: the adapters' refusal guards.
                "bytes.as_key: guard builtin.length_of_bytearray(b) == 28", "bytes.slice: guard start < 0", "bytes.slice: guard start >= two_31",
                "bytes.slice: guard n < 0", "bytes.slice: guard n >= two_31", "math.pow: guard e < 0", "math.pow: guard e > 1024",
                "list.take: guard n < 0", "crypto.verify_ed25519: guard builtin.length_of_bytearray(key) != 32",
                // r2 D10, D11: the boundaries in both directions.
                "context.verify: ctx.received == 0 -> ctx.received <= 0", "context.starts_at_or_after: finite_time(c) >= t -> finite_time(c) > t",
                "time.after: ctx.valid_from >= t -> ctx.valid_from > t", "time.before: ctx.valid_to <= t -> ctx.valid_to < t",
                "instance.datum_fits: <= max_datum_bytes -> < max_datum_bytes",
                // r3 D14.
                "context.verify: ctx.received >= 0 -> ctx.received >= -1",
                "instance.seed_consumed: let o: Data = input.output_reference"
                        + " -> let o: Data = OutputReference { ..input.output_reference, output_index: seed.output_index }",
                "instance.mints_exactly_one: ledger_tokens_data(mint, policy) == builtin.map_data(one) -> list.map(builtin.un_map_data(ledger_tokens_data(mint, policy)), builtin.fst_pair) == list.map(one, builtin.fst_pair)")) {
            assertTrue(ids.contains(id), "no support mutant " + id);
        }
        // #245 r2 C91: the Boolean expects and the accumulated checks of M2's modules, each a mutant of its own.
        if (M2) {
            for (String id : List.of("reads.foreign_state: bytearray.length(instance) == 32", "reads.foreign_state: builtin.fst_pair(shape) == 0",
                    "reads.foreign_state: list.length(builtin.snd_pair(shape)) == fields", "reads.holds_instance: expect tag == 0 || tag == 1",
                    "auth.authorized: expect tag == 0 || tag == 1", "effects.lifecycle_token_of: builtin.un_i_data(builtin.snd_pair(t)) == 1",
                    "effects.lifecycle_token_of: guard ok", "effects.lifecycle_token_of: guard entries == 1",
                    // #245 r3 C103: Boolean results inside a branch.
                    "address.same_credential_data: ta == tb", "address.same_stake: tb == 1",
                    // #245 r4 C114: qualified Boolean branch results, and Bool names (a parameter, a fold's accumulator).
                    "effects.mint_matches: list.is_empty(declared)", "bits.read_bit: builtin.read_bit(b, i)", "address.decoded: r",
                    "effects.by_action: found", "effects.only_burns_reserved: ok", "effects.send_matches: acc")) {
                assertTrue(ids.contains(id), "no support mutant " + id);
            }
            System.out.println("[aiken mutants] branch results (#245 r3 C103): " + new java.util.TreeSet<>(BRANCH_RESULTS));
            System.out.println("[aiken mutants] branch results not made (none a Bool; #245 r4 C114): " + new java.util.TreeSet<>(BRANCH_NOT_MADE));
            assertEquals(new java.util.TreeSet<>(BRANCH_NOT_MADE_WHY.keySet()), new java.util.TreeSet<>(BRANCH_NOT_MADE),
                    "#245 r4 C114: every branch result not made has a disposition (and every disposition names one)");
            System.out.println("[aiken mutants] identical rewrites, run once (#245 r3): " + new java.util.TreeMap<>(SAME_SOURCE));
            assertEquals(java.util.Set.of(), EXPECT_AND_UNREWRITTEN, "expect and entries not rewritten");
        }
    }

    /**
     * #245 r2 C92: adapter reachability follows calls through the other support modules and their aliases, from every
     * generated contract (validator and transitions). value.from_ledger is reached through effects.ledger; every adapter
     * check whose function no contract reaches has a disposition in {@link #UNREACHED_WHY}, and no disposition names a
     * reached function.
     */
    @Test
    void literalFalseProof_holdsOnCoinsAndDex_andOnNothingElse() {
        // #253 (r5): the proof behind the three literal-False equivalents (D10Lists), on the kept project: the library
        // forwards by_action's staked flag to is_state_address_of's `if staked` arm, and Coins and Dex reach it only through
        // effects.by_action(..., False). A True there, a direct call of is_state_address_of, or a library change voids it.
        var modules = libModules(PROJECT);
        assertTrue(libraryForwardsStaked(modules), "the library half");
        var reaching = reachingAcross(modules, "instance", "is_staked_state_address");
        for (String c : LITERAL_FALSE_CONTRACTS) {
            String v = read(PROJECT.resolve("validators/" + AikenParityTest.module(c) + ".ak")), t = read(PROJECT.resolve(transitionsFile(c)));
            assertTrue(onlyByActionFalse(reaching, "is_staked_state_address", v, t), c);
            assertFalse(onlyByActionFalse(reaching, "is_staked_state_address", v.replace("], False)", "], True)"), t), c + " with True");
            assertFalse(onlyByActionFalse(reaching, "is_staked_state_address", v + "\nfn x(a, p) { instance.is_state_address_of(a, p, False) }", t),
                    c + " calling is_state_address_of directly");
            for (String q : reaching) {
                if (q.equals("effects.by_action")) continue;
                assertFalse(onlyByActionFalse(reaching, "is_staked_state_address", v, t + "\nfn x(a, p) { " + q + "(a, p) }"), c + " reaching it through " + q);
            }
        }
        var forwarded = new LinkedHashMap<>(modules);
        forwarded.put("effects", modules.get("effects").replace("policy,\n        staked,\n      )", "policy,\n        True,\n      )"));
        assertFalse(libraryForwardsStaked(forwarded), "by_action passing True");
        var twice = new LinkedHashMap<>(modules);
        // Before the module's tests (a test's call is not the validators' code, so functionBodies leaves the tests out).
        twice.put("instance", modules.get("instance").replace("\n// ---- tests", "\npub fn y(a, p) { is_staked_state_address(a, p) }\n\n// ---- tests"));
        assertNotEquals(modules.get("instance"), twice.get("instance"));
        assertFalse(libraryForwardsStaked(twice), "a second call");
        // #253 r5 V619 (C193's probes): a second is_state_address_of call inside by_action, passing True; by_action naming it
        // as a value; a contract passing a reaching function as a value, or by_action itself.
        var second = new LinkedHashMap<>(modules);
        second.put("effects", modules.get("effects").replace("instance.is_state_address_of(\n", "instance.is_state_address_of(i.output.address, policy, True) && instance.is_state_address_of(\n"));
        assertNotEquals(modules.get("effects"), second.get("effects"));
        assertFalse(libraryForwardsStaked(second), "a second call inside by_action");
        // #253 r6 C210 (Codex's probes): the flag rebound to True before the forwarding call; the target bound to a local
        // inside by_action and called through it; is_state_address_of passed as a value by another library function.
        var rebound = new LinkedHashMap<>(modules);
        rebound.put("effects", modules.get("effects").replace("      if !found && i.output_reference == by && instance.is_state_address_of(",
                "      let staked = True\n      if !found && i.output_reference == by && instance.is_state_address_of("));
        assertNotEquals(modules.get("effects"), rebound.get("effects"));
        assertFalse(libraryForwardsStaked(rebound), "let staked = True before the forwarding call");
        var aliased = new LinkedHashMap<>(modules);
        aliased.put("effects", modules.get("effects").replace("        let tok = lifecycle_token_of(i.output.value, policy)\n",
                "        let f = instance.is_staked_state_address\n        expect f(i.output.address, policy)\n        let tok = lifecycle_token_of(i.output.value, policy)\n"));
        assertNotEquals(modules.get("effects"), aliased.get("effects"));
        assertFalse(libraryForwardsStaked(aliased), "the target through a local inside by_action");
        var valued = new LinkedHashMap<>(modules);
        valued.put("objects", modules.get("objects").replace("\n// ---- tests",
                "\npub fn z(xs, p) { list.any(xs, fn(a) { let g = instance.is_state_address_of\n g(a, p, True) }) }\n\n// ---- tests"));
        assertNotEquals(modules.get("objects"), valued.get("objects"));
        assertFalse(libraryForwardsStaked(valued), "is_state_address_of bound to a local by another library function");
        // #253 r7 C336 (Codex's probe): in effects.mint_matches (whose by_action parameter is a local of that name), a local
        // named is_state_address_of bound to the qualified function and called with True. The forwarding proof fails (a
        // qualified value reference), and the caller analysis reaches mint_matches (so a contract naming it is no
        // literal-False caller).
        var probe = new LinkedHashMap<>(modules);
        probe.put("effects", modules.get("effects").replace("  let minted = instance.ledger_tokens_data(self.mint, policy)\n",
                "  let is_state_address_of = instance.is_state_address_of\n  expect [i, ..] = self.inputs\n"
                        + "  expect is_state_address_of(i.output.address, policy, True)\n  let minted = instance.ledger_tokens_data(self.mint, policy)\n"));
        assertNotEquals(modules.get("effects"), probe.get("effects"));
        assertFalse(libraryForwardsStaked(probe), "Codex's probe: is_state_address_of bound to a same-name local and called with True");
        var probeReaching = reachingAcross(probe, "instance", "is_staked_state_address");
        assertTrue(probeReaching.contains("effects.mint_matches"), "the caller analysis follows the qualified value: " + probeReaching);
        assertFalse(reaching.contains("effects.mint_matches"), "the kept library's mint_matches does not reach the target: " + reaching);
        for (String c : LITERAL_FALSE_CONTRACTS) {
            String v = read(PROJECT.resolve("validators/" + AikenParityTest.module(c) + ".ak")), t = read(PROJECT.resolve(transitionsFile(c)));
            if ((v + t).contains("effects.mint_matches(")) {
                assertFalse(onlyByActionFalse(probeReaching, "is_staked_state_address", v, t), c + ": calls the probed mint_matches");
            }
        }
        // #253 r8 C344 (Codex's probes). (1) An aliased unqualified import (use joust/instance.{is_state_address_of as
        // check_dest}) called with True in mint_matches: resolved to its canonical function, so the caller analysis reaches
        // mint_matches and Coins and Dex are no literal-False callers.
        var renamed = new LinkedHashMap<>(modules);
        renamed.put("effects", modules.get("effects").replace("use joust/instance\n", "use joust/instance.{is_state_address_of as check_dest}\n")
                .replace("  let minted = instance.ledger_tokens_data(self.mint, policy)\n",
                        "  expect [i, ..] = self.inputs\n  expect check_dest(i.output.address, policy, True)\n  let minted = instance.ledger_tokens_data(self.mint, policy)\n"));
        assertEquals(2, count(renamed.get("effects"), "check_dest"), "the probe applied");
        var renamedReaching = reachingAcross(renamed, "instance", "is_staked_state_address");
        assertTrue(renamedReaching.contains("effects.mint_matches"), "an aliased import resolves to its canonical function: " + renamedReaching);
        String rm = functionBodies(renamed.get("effects")).get("mint_matches");
        assertEquals(List.of(true), references(rm.substring(rm.indexOf('(')), "is_state_address_of", "effects", "instance", imports(renamed.get("effects"))));
        assertEquals("instance.is_state_address_of", imports(renamed.get("effects")).unqualified().get("check_dest"));
        int reachedBy = 0;
        for (String c : LITERAL_FALSE_CONTRACTS) {
            String v = read(PROJECT.resolve("validators/" + AikenParityTest.module(c) + ".ak")), t = read(PROJECT.resolve(transitionsFile(c)));
            if (!(v + t).contains("effects.mint_matches(")) continue;
            reachedBy++;
            assertFalse(onlyByActionFalse(renamedReaching, "is_staked_state_address", v, t), c + ": calls mint_matches, which calls check_dest");
        }
        assertEquals(LITERAL_FALSE_CONTRACTS.size(), reachedBy, "Coins and Dex call mint_matches");
        // #253 r9 C362 (Codex's reproductions). (1) The aliased import with a comment inside its list; (2) the alias bound by a
        // same-name local whose right-hand side is a multiline if/else calling the alias with True. Both reach mint_matches,
        // so Coins and Dex are no literal-False callers.
        String mintCall = "  let minted = instance.ledger_tokens_data(self.mint, policy)\n";
        var commented = new LinkedHashMap<>(modules);
        commented.put("effects", modules.get("effects").replace("use joust/instance\n", "use joust/instance.{\n  // destination check\n  is_state_address_of as check_dest,\n}\n")
                .replace(mintCall, "  expect [i, ..] = self.inputs\n  expect check_dest(i.output.address, policy, True)\n" + mintCall));
        var multiline = new LinkedHashMap<>(modules);
        multiline.put("effects", modules.get("effects").replace("use joust/instance\n", "use joust/instance.{is_state_address_of as check_dest}\n")
                .replace(mintCall, "  expect [i, ..] = self.inputs\n  let check_dest = if destroy { True }\n    else { check_dest(i.output.address, policy, True) }\n"
                        + "  expect check_dest\n" + mintCall));
        for (var probed : List.of(Map.entry("a comment inside the import list", commented), Map.entry("a multiline if/else binder", multiline))) {
            var m = probed.getValue();
            assertNotEquals(modules.get("effects"), m.get("effects"), probed.getKey() + ": the probe applied");
            assertEquals("instance.is_state_address_of", imports(m.get("effects")).unqualified().get("check_dest"), probed.getKey());
            String body = functionBodies(m.get("effects")).get("mint_matches");
            assertEquals(List.of(true), references(body.substring(body.indexOf('(')), "is_state_address_of", "effects", "instance", imports(m.get("effects"))),
                    probed.getKey() + ": the call with True is the function's");
            var r = reachingAcross(m, "instance", "is_staked_state_address");
            assertTrue(r.contains("effects.mint_matches"), probed.getKey() + ": " + r);
            for (String c : LITERAL_FALSE_CONTRACTS) {
                String v = read(PROJECT.resolve("validators/" + AikenParityTest.module(c) + ".ak")), t = read(PROJECT.resolve(transitionsFile(c)));
                assertFalse(onlyByActionFalse(r, "is_staked_state_address", v, t), c + ": " + probed.getKey());
            }
        }
        // Fail closed: an import entry of another form, a binder's right-hand side followed by a line opening a bracket, and
        // an unterminated literal are not proved (the proof fails, nothing is guessed); a `//` inside a literal is no comment.
        var odd = new LinkedHashMap<>(modules);
        odd.put("effects", modules.get("effects").replace("use joust/instance\n", "use joust/instance.{is_state_address_of as}\n"));
        assertThrows(Unprovable.class, () -> imports(odd.get("effects")));
        assertFalse(libraryForwardsStaked(odd), "an import entry of another form");
        assertThrows(Unprovable.class, () -> references("(x) -> Bool {\n  let f = g\n  (x)\n  f\n}", "f", "m", "m", imports("")));
        assertThrows(Unprovable.class, () -> code("fn x() { trace @\"open\n }"));
        assertEquals(List.of(true), references("(x) -> Bool {\n  let f = if a { True }\n    else { f(x) }\n  f\n}", "f", "m", "m", imports("")),
                "the else line is the right-hand side's: the call is the function's, the last f the local");
        assertEquals(List.of(), references("(x) -> Bool { trace @\"f(1)\" // f(2)\n True }", "f", "m", "m", imports("")), "in a literal or a comment: none");
        for (String c : LITERAL_FALSE_CONTRACTS) {
            String v = read(PROJECT.resolve("validators/" + AikenParityTest.module(c) + ".ak")), t = read(PROJECT.resolve(transitionsFile(c)));
            assertFalse(onlyByActionFalse(reaching, "is_staked_state_address", v + "\nfn x(a, p) { trace @\"//\" instance.is_state_address_of(a, p, False) }", t),
                    c + ": a call after a literal holding //");
        }
        // (2) A same-name unqualified binding on its own right-hand side: the occurrence in the right-hand side is the function
        // (the binder's scope starts after it), the later one the local.
        var own = new LinkedHashMap<>(modules);
        own.put("instance", modules.get("instance").replace("\n// ---- tests",
                "\npub fn w(a, p) {\n  let is_state_address_of = is_state_address_of(a, p, True)\n  is_state_address_of\n}\n\n// ---- tests"));
        assertNotEquals(modules.get("instance"), own.get("instance"));
        String wb = functionBodies(own.get("instance")).get("w");
        assertEquals(List.of(true), references(wb.substring(wb.indexOf('(')), "is_state_address_of", "instance", "instance", imports(own.get("instance"))));
        assertTrue(reachingAcross(own, "instance", "is_staked_state_address").contains("instance.w"), "the right-hand side's call reaches the target");
        var none0 = imports("");
        assertEquals(List.of(true), references("(x) -> Bool {\n  let f = f(x)\n  f\n}", "f", "m", "m", none0), "its own right-hand side");
        assertEquals(List.of(false), references("(x) -> Bool {\n  let f =\n    g(f)\n  f\n}", "f", "m", "m", none0), "a right-hand side on the next line");
        assertEquals(List.of(true), references("(x) -> Bool {\n  let f = a\n    && f(x)\n  f\n}", "f", "m", "m", none0), "a continued right-hand side");
        assertEquals(List.of(true, true), references("(x) -> Bool { g(1) && n.f(2) }", "f", "m", "n", imports("use joust/n.{f as g}")),
                "an aliased import and the qualified name");
        assertEquals(List.of(), references("(x) -> Bool { f(1) }", "f", "m", "n", imports("use joust/n.{f as g}")), "the original spelling is not imported");
        // The same-name local stays a local: mint_matches' by_action parameter (an Int) is no reference to effects.by_action,
        // and the probe's local after its binding is none either; the qualified value is.
        String mm = functionBodies(probe.get("effects")).get("mint_matches");
        assertEquals(List.of(false), references(mm.substring(mm.indexOf('(')), "is_state_address_of", "effects", "instance", imports(probe.get("effects"))));
        // A local's scope is its block: a nested fn's parameter, or a let in an inner block, shadows only there.
        var none = imports("");
        assertEquals(List.of(true), references("(x) -> Bool { list.any(x, fn(f) { f(1) }) && f(2) }", "f", "m", "m", none));
        assertEquals(List.of(false), references("(x) -> Bool { let y = { let f = 1\n f } && g(f) }", "f", "m", "m", none));
        assertEquals(List.of(), references("(f: Int) -> Bool { f == 1 }", "f", "m", "m", none), "the definition's own parameter");
        assertEquals(List.of(true, false), references("(x) -> Bool { i.f(1) && list.any(x, i.f) && j.f }", "f", "m", "n",
                imports("use joust/n as i\nuse joust/k as j")), "through the alias only, called and as a value");
        assertEquals(List.of(true), references("(x) -> Bool { f(1) }", "f", "m", "n", imports("use joust/n.{f}")), "imported unqualified");
        String km = functionBodies(modules.get("effects")).get("mint_matches");
        assertEquals(List.of(), references(km.substring(km.indexOf('(')), "by_action", "effects", "effects", imports(modules.get("effects"))));
        for (String c : LITERAL_FALSE_CONTRACTS) {
            String v = read(PROJECT.resolve("validators/" + AikenParityTest.module(c) + ".ak")), t = read(PROJECT.resolve(transitionsFile(c)));
            assertFalse(onlyByActionFalse(reaching, "is_staked_state_address", v + "\nfn x(a, p) { let f = instance.is_state_address_of\n f(a, p, True) }", t),
                    c + ": is_state_address_of through a local function value");
            assertFalse(onlyByActionFalse(reaching, "is_staked_state_address", v + "\nfn x(xs) { list.any(xs, effects.by_action) }", t),
                    c + ": by_action passed as a value");
        }
        // No other contract of the run reaches the function through by_action's flag.
        for (String c : AikenParityTest.CONTRACTS) {
            if (LITERAL_FALSE_CONTRACTS.contains(c)) continue;
            String v = read(PROJECT.resolve("validators/" + AikenParityTest.module(c) + ".ak"));
            assertFalse(v.contains("effects.by_action("), c + " calls effects.by_action: the equivalents' contracts are Coins and Dex");
        }
    }

    @Test
    void adapterReachability_crossesSupportModules() {
        assumeTrue(M2, "M2's support modules");
        var modules = supportModuleTexts();
        var contracts = new java.util.LinkedHashSet<String>(AikenParityTest.SCENARIOS);
        contracts.addAll(AikenLegs.PROBES);
        contracts.addAll(AikenParityTest.CONTRACTS);
        contracts.addAll(AikenLegs.LEG_PROBES);
        var reached = new java.util.TreeSet<String>();
        for (String c : contracts) {
            reached.addAll(reachable(modules, read(PROJECT.resolve("validators/" + AikenParityTest.module(c) + ".ak")) + "\n"
                    + read(PROJECT.resolve(transitionsFile(c)))));
        }
        assertTrue(reached.contains("effects.ledger"), "effects.ledger is called by the asset validators");
        assertTrue(reached.contains("value.from_ledger"), "value.from_ledger is reached through effects.ledger");
        // An alias (reads: use joust/instance as joust_instance) resolves to its module.
        assertTrue(reachable(modules, "use joust/reads\nfn f() { reads.foreign_state(a, b, c, d) }").contains("instance.ledger_tokens_data"));
        // #245 r3 C110: an imported function's alias and a qualified function value resolve to their canonical functions;
        // an unsupported import fails closed.
        var viaQualifier = reachable(modules, "use joust/address as jaddr\nfn f() { jaddr.same_address(a, b) }");
        assertTrue(viaQualifier.contains("address.same_address") && viaQualifier.size() > 1, viaQualifier.toString());
        assertEquals(viaQualifier, reachable(modules, "use joust/address.{same_address as eq}\nfn f() { eq(a, b) }"), "an imported alias");
        assertEquals(viaQualifier, reachable(modules, "use joust/address.{same_address}\nfn f() { list.any(xs, same_address) }"), "an imported function value");
        var value = reachable(modules, "use joust/value as jv\nfn f() { list.map(xs, jv.from_ledger) }");
        assertTrue(value.contains("value.from_ledger"), "a qualified function value: " + value);
        assertThrows(IllegalStateException.class, () -> reachable(modules, "use joust/address.{no_such_fn}\nfn f() { no_such_fn(a) }"));
        var unreached = new java.util.TreeSet<String>();
        for (String module : ADAPTERS) {
            for (var sm : supportMutants(module, modules.get(module))) {
                if (!reached.contains(module + "." + sm.fn())) unreached.add(module + "." + sm.fn());
            }
        }
        System.out.println("[aiken mutants] adapter functions no generated contract reaches (" + unreached.size() + "): " + unreached);
        assertEquals(new java.util.TreeSet<>(UNREACHED_WHY.keySet()), unreached, "UNREACHED_WHY: exactly the unreached adapter functions");
        // #253 r5 V618: what the M1 run leaves to this one is reached here.
        assertTrue(reached.containsAll(UNREACHED_IN_M1.keySet()), "UNREACHED_IN_M1: reached by the M1+M2 corpus " + UNREACHED_IN_M1.keySet());
    }

    /**
     * #245 C80: a require whose condition spans several lines (Wards' "the sum or difference", an if expression) is
     * mutated as one, and a literal failure site the parse does not take fails the enumeration.
     */
    @Test
    void requires_overSeveralLines_areMutated_andEveryFailureSiteIsOne() {
        String text = String.join("\n",
                "fn t(n: Int, m: Int, add: Bool) -> Int {",
                "  expect or {",
                "      n > 0,",
                "      fail @\"positive\",",
                "    }",
                "  expect or {",
                "      n == (if add {",
                "    n + m",
                "  } else {",
                "    n - m",
                "  }),",
                "      fail @\"the sum or difference\",",
                "    }",
                "  n",
                "}");
        var rs = requires(text);
        assertEquals(List.of("positive", "the sum or difference"), rs.stream().map(Require::key).toList());
        assertEquals("n == (if add { n + m } else { n - m })", rs.get(1).condition());
        assertTrue(rs.get(1).mutated().contains("  expect or {\n      True,\n      fail @\"the sum or difference\","), rs.get(1).mutated());
        assertFalse(rs.get(1).mutated().contains("n - m"), rs.get(1).mutated());
        assertTrue(rs.get(0).mutated().contains("n - m") && rs.get(0).mutated().contains("      True,\n      fail @\"positive\","));
        // A failure site that is no require's (a fail inside an if branch): never dropped silently.
        String stray = "fn u(n: Int) -> Int {\n  if n > 0 {\n    n\n  } else {\n    fail @\"stray\",\n  }\n}";
        assertThrows(org.opentest4j.AssertionFailedError.class, () -> requires(stray));
    }

    static long count(List<Mutant> ms, Kind k) {
        return ms.stream().filter(m -> m.kind() == k).count();
    }

    /**
     * The first contract on which {@code m} (with {@code scripts} as its Aiken leg) makes a verdict differ from the JuLC
     * validator's; null if none does. A contract whose scenarios fail without a verdict difference, or evaluate nothing on
     * the legs, is added to {@code broken} (#234 review C6).
     */
    /** A deferred mutant's line for AikenLegMutants: its id, its four-way contracts in order, and their mutated scripts. */
    static String deferred(Mutant m, List<String> later, Map<String, String> scripts, Map<String, String> allBut) {
        var o = AikenLegs.JSON.createObjectNode().put("id", m.id());
        var cs = o.putArray("contracts");
        later.forEach(cs::add);
        var sc = o.putObject("scripts");
        for (String c : later) sc.put(c, scripts.get(c));
        var ab = o.putObject("allBut");
        allBut.forEach(ab::put);
        return o.toString();
    }

    @SuppressWarnings("unchecked")
    static List<String> concat(List<?> a, List<?> b) {
        var out = new ArrayList<String>((List<String>) a);
        out.addAll((List<String>) b);
        return out;
    }

    /**
     * The first contract on which {@code m} makes a verdict differ ({@code c}); failing that, the first on which only a
     * refusal's trace class differs ({@code c + TRACE}, traced runs; I8); null if neither.
     */
    static String kill(Mutant m, Map<String, String> scripts, Map<String, String> allBut, List<String> broken, List<String> orderNoted,
                       Map<String, String> confirmed, java.util.Set<String> sameKeys) {
        String traced = null;
        for (String c : m.contracts()) {
            // The mutant's evaluations and mismatches are its own (a sink on this thread; the summary reads the unmutated ones).
            var sink = new AikenLegs.Sink();
            AikenLegs.MUTANT.set(new AikenLegs.Mutant(c, scripts.get(c), sink, allBut));
            Scenarios.Result r;
            try {
                // #234 r16 C202: a scenario's failure is explained only by a verdict assertion naming an evaluation of this
                // contract whose verdicts differed in this run.
                r = Scenarios.run(List.of(c), false, id -> id > 0 && sink.runs().stream()
                        .anyMatch(x -> x.contract().equals(c) && !x.agree() && x.observation() == id));
            } finally {
                AikenLegs.MUTANT.remove();
            }
            // #234 review C11: the kill is read from the runs themselves, a disagreement of the two legs on the targeted
            // contract's ledger-ordered context; an out-of-order context evaluating otherwise as built is a broken run.
            // Rule 8's edits as vectors (ADR-0026 D10, r6), when the scenarios did not decide the mutant.
            if (!(sink.runs().stream().anyMatch(x -> x.contract().equals(c) && !x.agree()) && sink.confirmed().size() == allBut.size())) sink.runRaw();
            long evaluated = sink.runs().stream().filter(x -> x.contract().equals(c)).count();
            boolean verdict = sink.runs().stream().anyMatch(x -> x.contract().equals(c) && !x.agree());
            List<String> order = sink.orders();
            // #234 r11 C185, C186, r12 C192, r15 C198: the run is evidence only if every observation it started completed,
            // no context was refused by the retargeting, no translation failed, no observer failure was recorded, and no
            // scenario failed. Decided once, here, before anything is exported: no verdict or trace kill is read from a run
            // that is not evidence, and none of its confirmations or same-key vectors counts.
            boolean evidence = evidence(sink, r);
            var skips = sink.untranslated().all();
            for (var skip : skips) {
                MUTANT_UNTRANSLATED.add(m.id() + " on " + c + ": " + skip);
                broken.add(m.id() + " on " + c + ": a context the retargeting refuses: " + skip);
            }
            sink.translationErrors().forEach(x -> broken.add(m.id() + " on " + c + ": a translation failed: " + x));
            // #253 r7 C338 (b'): the contexts no rule-8 base the run skipped (no edit, no slot taken): counted, never broken.
            MUTANT_NON_INJECTIVE.addAndGet(sink.nonInjective().get());
            // #234 r13 C194: the observer's own failures too, whatever the verdicts (never explained by a difference).
            sink.observerErrors().forEach(x -> broken.add(m.id() + " on " + c + ": the observer failed: " + x));
            // r15: an observation that did not complete, whether or not its failure could be recorded.
            if (!sink.complete()) {
                broken.add(m.id() + " on " + c + ": " + (sink.started().get() - sink.completed().get()) + " of " + sink.started().get()
                        + " observations did not complete");
            }
            if (evidence) {
                sink.confirmed().forEach(confirmed::putIfAbsent);
                sameKeys.addAll(sink.sameKeys());
            }
            if (evaluated == 0) broken.add(m.id() + " on " + c + ": no transaction reached the legs (" + r.failures() + ")");
            // #234 review C23: recorded whether or not the mutant is killed. With a kill (an ordered disagreement) the
            // as-built difference is the mutant's own, on a context no ledger admits: listed; without one it breaks the run.
            if (!order.isEmpty()) {
                String note = m.id() + " on " + c + ": " + order.size() + " context(s) out of ledger order evaluate otherwise as built, first: "
                        + order.get(0);
                if (verdict) orderNoted.add(note);
                else broken.add(note);
            }
            // #245 C90: a scenario that fails without a verdict difference of its own, aborts or is skipped breaks the run,
            // whether or not another scenario differs (a kill is never read from a run with an unexplained failure). A
            // scenario failing after its own verdict difference (an assertion seeing the mutant accept) is the kill.
            if (!r.failures().isEmpty()) {
                broken.add(m.id() + " on " + c + ": " + r.failures().size() + " scenario failures without a verdict difference of their own"
                        + (verdict ? " (another scenario differs)" : "") + ", first: " + r.failures().get(0));
            }
            if (!evidence) continue;
            if (verdict) return c;
            if (traced == null && order.isEmpty() && sink.traces().stream().anyMatch(x -> x.startsWith(c + " "))) {
                traced = c + TRACE;
                TRACE_DETAIL.put(m.id(), sink.traces().stream().filter(x -> x.startsWith(c + " ")).findFirst().orElse(""));
            }
        }
        return traced;
    }

    /**
     * Whether a mutant's run on one contract is evidence (#234 r15 C198): every observation completed, no context refused by
     * the retargeting, no translation or observer failure, and no scenario failure (one explained by its own verdict
     * difference is no failure).
     */
    static boolean evidence(AikenLegs.Sink sink, Scenarios.Result r) {
        return !sink.uncompared() && r.failures().isEmpty();
    }

    /** The contexts the retargeting refused in mutant runs (#234 r11 C185): each a broken run, reported at the run's end. */
    static final List<String> MUTANT_UNTRANSLATED = java.util.Collections.synchronizedList(new ArrayList<>());

    /** #253 r7 C338 (b'): the jointly accepted contexts no rule-8 base the mutant runs skipped (no edit, no slot; never a broken run). */
    static final java.util.concurrent.atomic.AtomicLong MUTANT_NON_INJECTIVE = new java.util.concurrent.atomic.AtomicLong();

    /** The suffix of a trace kill's contract ({@link #kill}). */
    static final String TRACE = " (trace)";

    /** A trace kill's first difference (the checks the two validators named), by mutant id, for its outcome line. */
    static final Map<String, String> TRACE_DETAIL = new java.util.concurrent.ConcurrentHashMap<>();

    static String detail(String id, String by) {
        String d = by != null && by.endsWith(TRACE) ? TRACE_DETAIL.get(id) : null;
        return d == null ? "" : " [" + (d.length() > 300 ? d.substring(0, 300) + "..." : d) + "]";
    }

    // ------------------------------------------------------------------ enumeration

    static String read(Path p) {
        try {
            return Files.readString(p);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    /**
     * D10's group mutants in scope ({@link D10#GROUPS}): every member's rewrite applied together, per file. A member's
     * rewrite is one contiguous region of its file (a line, a require's condition, a support conjunct); regions of one
     * file are applied from the end. A group whose member is not generated is reported (not run).
     */
    static List<Mutant> groups(List<Mutant> mutants) {
        var byId = new LinkedHashMap<String, Mutant>();
        for (Mutant m : mutants) byId.put(m.id(), m);
        var out = new ArrayList<Mutant>();
        for (var g : D10.GROUPS) {
            if (!D10.inScope(g.scope(), M2)) continue;
            // A member "rewrite:<file>|<old>|<new>" is a rewrite of its own (a check no single mutant names, such as a
            // construct over several lines); <old> occurs once in <file>.
            var members = g.members().stream().map(x -> x.startsWith("rewrite:") ? rewrite(x) : byId.get(x)).toList();
            if (members.contains(null)) {
                MISSING_GROUPS.add(g.name() + ": " + g.members().stream().filter(x -> x.startsWith("rewrite:") ? rewrite(x) == null
                        : !byId.containsKey(x)).toList());
                continue;
            }
            var regions = new LinkedHashMap<String, List<int[]>>();   // file -> {start, end in the original, index of the member}
            var texts = new LinkedHashMap<String, List<String>>();
            for (int i = 0; i < members.size(); i++) {
                Mutant m = members.get(i);
                String original = read(PROJECT.resolve(m.file())), mutated = m.source();
                int a = 0;
                while (a < original.length() && a < mutated.length() && original.charAt(a) == mutated.charAt(a)) a++;
                int b = 0;
                while (b < original.length() - a && b < mutated.length() - a
                        && original.charAt(original.length() - 1 - b) == mutated.charAt(mutated.length() - 1 - b)) b++;
                regions.computeIfAbsent(m.file(), k -> new ArrayList<>()).add(new int[]{a, original.length() - b});
                texts.computeIfAbsent(m.file(), k -> new ArrayList<>()).add(mutated.substring(a, mutated.length() - b));
            }
            // The member index of each region (a member rewrites one region of one file).
            var owner = new LinkedHashMap<String, List<Integer>>();
            for (int i = 0; i < members.size(); i++) owner.computeIfAbsent(members.get(i).file(), k -> new ArrayList<>()).add(i);
            var sources = applied(g.name(), regions, texts, owner, -1);
            // ADR-0026 D10 rule 3 (r6): one contract per group, and per member the build with every other member removed.
            var contracts = new java.util.LinkedHashSet<String>();
            members.forEach(m -> contracts.addAll(m.contracts()));
            if (g.contract() == null || !contracts.contains(g.contract())) {
                MISSING_GROUPS.add(g.name() + ": its contract " + g.contract() + " is not one its members run on " + contracts);
                continue;
            }
            var allBut = new LinkedHashMap<String, Map<String, String>>();
            for (int i = 0; i < members.size(); i++) allBut.put(g.members().get(i), applied(g.name(), regions, texts, owner, i));
            String first = sources.keySet().iterator().next();
            out.add(new Mutant(Kind.GROUP, "group " + g.name(), first, sources.get(first), List.of(g.contract()), null, sources, allBut));
        }
        return out;
    }

    static final List<String> MISSING_GROUPS = new ArrayList<>();

    /** The group's rewrites applied per file, from the end; {@code keep}: the member left unmutated (-1: none). */
    static Map<String, String> applied(String group, Map<String, List<int[]>> regions, Map<String, List<String>> texts,
                                       Map<String, List<Integer>> owner, int keep) {
        var sources = new LinkedHashMap<String, String>();
        for (var f : regions.entrySet()) {
            var rs = f.getValue();
            var ts = texts.get(f.getKey());
            var who = owner.get(f.getKey());
            var order = new ArrayList<Integer>();
            for (int i = 0; i < rs.size(); i++) order.add(i);
            order.sort((x, y) -> Integer.compare(rs.get(y)[0], rs.get(x)[0]));
            var sb = new StringBuilder(read(PROJECT.resolve(f.getKey())));
            int last = Integer.MAX_VALUE;
            for (int i : order) {
                assertTrue(rs.get(i)[1] <= last, group + ": two members rewrite overlapping text of " + f.getKey());
                if (who.get(i) != keep) sb.replace(rs.get(i)[0], rs.get(i)[1], ts.get(i));
                last = rs.get(i)[0];
            }
            sources.put(f.getKey(), sb.toString());
        }
        return sources;
    }

    static Mutant rewrite(String member) {
        String[] p = member.substring("rewrite:".length()).split("\\|", 3);
        String text = read(PROJECT.resolve(p[0]));
        int at = text.indexOf(p[1]);
        if (at < 0 || text.indexOf(p[1], at + 1) >= 0) return null;
        return new Mutant(Kind.SUPPORT, member, p[0], text.substring(0, at) + p[2] + text.substring(at + p[1].length()), List.of(), null);
    }

    static List<Mutant> enumerate(List<String> contracts) {
        var out = new ArrayList<Mutant>();
        var validators = new LinkedHashMap<String, String>();
        for (String c : contracts) validators.put(c, read(PROJECT.resolve("validators/" + AikenParityTest.module(c) + ".ak")));

        // Validator checks, named by their check identifiers: each arm's forced `let ok__N = <check>` becomes `= True`
        // (the check switched off where it is computed), in the order of the arm's emitted identifiers less its bindings,
        // the dispatch's kind test and the empty conjunct (regenerated here from the generated Java and the binding, and
        // required to be the kept validator), cross-checked against the traced build's names; and the dispatch's kind
        // test, `if instance.is_instance_token(id)`, becomes `if True`.
        var generated = AikenCheckIds.generate(Path.of(AikenLegs.prop("joust.aiken.jsc")), Path.of(AikenLegs.prop("joust.aiken.emitted")));
        for (var e : validators.entrySet()) {
            String c = e.getKey(), file = "validators/" + AikenParityTest.module(c) + ".ak";
            var g = generated.get(c);
            assertNotNull(g, c + ": AikenCheckIds found no contract");
            assertEquals(e.getValue(), AikenLegs.TRACES ? g.traced() : g.source(), c + ": the regenerated validator is the kept one");
            String[] lines = e.getValue().split("\n", -1);
            int kindLine = -1;
            for (int i = 0; i < lines.length; i++) {
                if (KIND.matcher(lines[i]).matches()) {
                    assertEquals(-1, kindLine, c + ": one kind test");
                    kindLine = i;
                }
            }
            var checks = sites(lines, c);   // arm -> its checks, in the conjunction's order
            if (!g.emitted().keySet().equals(checks.keySet())) {
                SHAPE.add(c + ": the arms " + g.emitted().keySet() + ", with checks " + checks.keySet());
                continue;
            }
            var traced = traceNames(g.traced());
            boolean spends = false;
            for (var armLines : checks.entrySet()) {
                String arm = armLines.getKey();
                spends |= arm.startsWith("spend:");
                // The recorded checks emitted as checks: less the bindings, the dispatch's kind test and the empty conjunct.
                List<String> ids = new ArrayList<>(settled(g.emitted().get(arm).stream()
                        .filter(id -> !BINDINGS.matcher(id).matches() && !id.equals("kind:instance") && !id.equals("true")).toList()));
                // #230 review round 4 (D8): create's shape is JuLC's one local shapeOk, one forced conjunct for both ids.
                int address = ids.indexOf("stateAddress"), refScript = ids.indexOf("noRefScript");
                if (arm.equals("mint:CreateInstance") && address >= 0 && refScript == address + 1) {
                    ids.set(address, "stateAddress&&noRefScript");
                    ids.remove(refScript);
                }
                // #238 review r8 (m2b 5d81ce05): the output's datum and its size are JuLC's one local datumOk, one forced
                // conjunct for both ids.
                int datum = ids.indexOf("datum"), fits = ids.indexOf("datumFits");
                if (datum >= 0 && fits == datum + 1) {
                    ids.set(datum, "datum&&datumFits");
                    ids.remove(fits);
                }
                if (ids.size() != armLines.getValue().size()) {
                    SHAPE.add(c + " " + arm + ": " + armLines.getValue().size() + " checks " + armLines.getValue().stream().map(Site::expr).toList()
                            + " for the recorded checks " + ids);
                    continue;
                }
                for (int k = 0; k < ids.size(); k++) {
                    Site site = armLines.getValue().get(k);
                    String id = c + " " + arm + " " + ids.get(k);
                    // The traced build names the same check (traces are per JuLC local, which may cover several checks).
                    String byName = traced.getOrDefault(arm, Map.of()).get(site.key());
                    if (byName != null) assertNotNull(g.idByTrace().get(arm).get(byName),
                            id + ": the traced build's name " + byName + " is not recorded for the arm");
                    out.add(new Mutant(Kind.CONJUNCT, id, file, replaceLine(lines, site.line(), site.off()), List.of(c), site.expr()));
                }
            }
            if (spends) {
                assertTrue(kindLine >= 0, c + ": the spend dispatch tests the kind");
                Matcher m = KIND.matcher(lines[kindLine]);
                assertTrue(m.matches());
                out.add(new Mutant(Kind.CONJUNCT, c + " spend kind:instance", file, replaceLine(lines, kindLine, m.group(1) + "True" + m.group(2)),
                        List.of(c), "instance.is_instance_token(id)"));
            }
        }

        // #245 C81 (the M3 agent's addition): the asset path's settlement checks inside fn j__settle.
        for (var e : validators.entrySet()) {
            String c = e.getKey();
            out.addAll(settleMutants(c, "validators/" + AikenParityTest.module(c) + ".ak", e.getValue()));
        }

        assertEquals(List.of(), SHAPE, "validator arms whose checks do not pair with the recorded checks");
        // Support-library checks, inside each check function (#234 review D1, C7).
        var transitions = new LinkedHashMap<String, String>();
        for (String c : contracts) transitions.put(c, read(PROJECT.resolve(transitionsFile(c))));
        var libModules = libModules(PROJECT);
        // #245 r2 C92: reachability across the support modules, from each generated contract (its validator and its
        // transitions), through every module's imports and aliases (effects.ledger reaches value.from_ledger).
        var moduleTexts = supportModuleTexts();
        var reach = new LinkedHashMap<String, java.util.Set<String>>();
        for (String c : contracts) {
            // #245 r4 C121: each source file resolved on its own (one alias may name two modules in two files), unioned
            // with the concatenation's (never fewer functions than before).
            var r = reachable(moduleTexts, validators.get(c) + "\n" + transitions.get(c));
            r.addAll(reachable(moduleTexts, validators.get(c)));
            r.addAll(reachable(moduleTexts, transitions.get(c)));
            reach.put(c, r);
        }
        // #253 (the m3b merge): m3b's AikenReach (#244 r12 C173: modules, aliases, values passed, spreads) as a cross-check
        // only. What it reaches in a support module, m2d's reachability must too; anything it adds is added (a function
        // counted as reached gains callers and loses a pin's exemption: never a mutant dropped).
        var crossReach = AikenReach.of(PROJECT);
        REACH_ADDED.clear();
        REACH_UNRESOLVED.clear();
        for (String c : contracts) {
            java.util.Set<String> cross;
            try {
                cross = crossReach.from(List.of(validators.get(c), transitions.get(c)));
            } catch (IllegalStateException e) {
                // #253 r5 C194 (fail closed): reachability must be established for every contract before any exemption is
                // granted or an adapter function declared unreached; what AikenReach cannot resolve fails the run.
                throw new IllegalStateException(c + ": " + e.getMessage(), e);
            }
            for (String q : cross) {
                if (!q.startsWith("joust/")) continue;
                String local = q.substring("joust/".length());
                if (local.contains("/") || !SUPPORT_MODULES.contains(local.substring(0, local.indexOf('.')))) continue;
                if (reach.get(c).add(local)) REACH_ADDED.add(c + ": " + local);
            }
        }
        System.out.println("[aiken mutants] AikenReach cross-check: " + (contracts.size() - REACH_UNRESOLVED.size()) + " of " + contracts.size()
                + " contracts resolved" + (REACH_UNRESOLVED.isEmpty() ? "" : " (unresolved: " + REACH_UNRESOLVED + ")"));
        System.out.println("[aiken mutants] AikenReach cross-check: " + REACH_ADDED.size() + " functions reached that m2d's reachability missed"
                + (REACH_ADDED.isEmpty() ? "" : " (added): " + REACH_ADDED));
        REACHED.clear();
        reach.values().forEach(REACHED::addAll);
        for (String module : SUPPORT_MODULES) {
            String file = "lib/joust/" + module + ".ak";
            String text = read(PROJECT.resolve(file));
            var users = new ArrayList<String>();
            for (String c : contracts) {
                if (validators.get(c).contains("use joust/" + module) || transitions.get(c).contains("use joust/" + module)) users.add(c);
            }
            if (!ADAPTERS.contains(module)) assertFalse(users.isEmpty(), module + " is used by no contract");
            for (var sm : supportMutants(module, text)) {
                if (ADAPTERS.contains(module)) {
                    // An adapter's check is tried on the contracts calling its function; one no contract calls is unreached.
                    // A contract calls the function when it names it or a function of the module that reaches it (keys_from
                    // reaches before): tried on every contract that can reach it.
                    // #245 r2 C92: a contract reaching it through another support module calls it too (any contract, whether
                    // or not it imports this module).
                    var callers = contracts.stream().filter(c -> reach.get(c).contains(module + "." + sm.fn())).toList();
                    if (callers.isEmpty()) {
                        UNREACHED.add(sm.id());
                        continue;
                    }
                    out.add(new Mutant(Kind.SUPPORT, sm.id(), file, sm.source(), callers, null));
                    continue;
                }
                if (M3_ONLY.containsKey(sm.id())) {
                    // A pinned M3-only mutant: recorded whether an M1 contract reaches its function (it is still run). #253
                    // C135: through calls in any support module (effects.ak's is_state_address_of call, say), by every
                    // contract; and, after the build, whether the mutant changes an M1 contract's compiled script at all.
                    M3_ONLY_SEEN.add(sm.id());
                    // #253 r9 C362: a reach the scanner cannot prove counts as reached by every contract (no exemption, no relief).
                    java.util.Set<String> proved;
                    try {
                        proved = reachingAcross(libModules, module, sm.fn());
                    } catch (Unprovable e) {
                        proved = null;
                        System.out.println("[aiken mutants] C362: the reach of " + sm.id() + " is not proved (" + e.getMessage() + "): reached by every contract");
                    }
                    var reaching = proved;
                    var reachedBy = reaching == null ? List.copyOf(contracts) : contracts.stream().filter(c -> reaching.stream().anyMatch(q -> validators.get(c).contains(q + "(")
                            || transitions.get(c).contains(q + "("))).toList();
                    if (!reachedBy.isEmpty()) M3_ONLY_REACHED.put(sm.id(), "called by " + reachedBy);
                    // #253 (r5): whether each contract reaching it does so only through effects.by_action's literal False.
                    if (reaching != null && !reachedBy.isEmpty() && libraryForwardsStaked(libModules)
                            && reachedBy.stream().allMatch(c -> onlyByActionFalse(reaching, sm.fn(), validators.get(c), transitions.get(c)))) {
                        LITERAL_FALSE_ONLY.put(sm.id(), List.copyOf(reachedBy));
                    }
                    // The m3b merge: AikenReach's verdict too (reached by either: no exemption).
                    var crossBy = contracts.stream().filter(c -> reach.get(c).contains(module + "." + sm.fn())).toList();
                    if (!crossBy.isEmpty()) M3_ONLY_REACHED.putIfAbsent(sm.id(), "reached by " + crossBy);
                    // #253 r5 C193: the callers of both analyses, kept structurally (the union must be the approved scope).
                    var callers = new java.util.TreeSet<String>(reachedBy);
                    callers.addAll(crossBy);
                    M3_ONLY_CALLERS.put(sm.id(), callers);
                    out.add(new Mutant(Kind.SUPPORT, sm.id(), file, sm.source(), List.copyOf(contracts), null));
                    continue;
                }
                // A contract naming the function is tried first.
                var order = new ArrayList<>(users);
                order.sort((x, y) -> Boolean.compare(!names(validators.get(x), transitions.get(x), module, sm.fn()),
                        !names(validators.get(y), transitions.get(y), module, sm.fn())));
                out.add(new Mutant(Kind.SUPPORT, sm.id(), file, sm.source(), List.copyOf(order), null));
            }
        }

        // The emitted transitions' requires: expect or { <cond>, fail @"<key>", }, the condition over one line or several.
        for (String c : contracts) {
            String file = transitionsFile(c);
            String text = read(PROJECT.resolve(file));
            // Named by the refusal key (I8: the key both validators trace), numbered only when a key repeats.
            var seen = new java.util.HashMap<String, Integer>();
            for (Require r : requires(text)) {
                int n = seen.merge(r.key(), 1, Integer::sum);
                out.add(new Mutant(Kind.REQUIRE, c + " require \"" + r.key() + "\"" + (n > 1 ? " #" + n : ""), file, r.mutated(), List.of(c),
                        r.condition()));
            }
        }
        return out;
    }

    /** A transition's require: its refusal key, its condition (on one line) and the module with the condition as True. */
    record Require(String key, String condition, String mutated) {}

    /** A literal failure site of a transitions module: {@code fail @"<key>"}. */
    static final Pattern FAIL_SITE = Pattern.compile("(?m)^\\s*fail @\"([^\"]*)\",?$");

    /**
     * The requires of a transitions module, in order (#245 C80): each {@code expect or {} whose first entry, a condition
     * over one line or several (balanced), is followed by {@code fail @"<key>",} at the condition's indentation. Every
     * literal failure site of the module must be one (reconciled here: a site the parse misses fails the enumeration,
     * never a silent gap in the inventory).
     */
    static List<Require> requires(String text) {
        String[] lines = text.split("\n", -1);
        var out = new ArrayList<Require>();
        for (int i = 0; i + 2 < lines.length; i++) {
            if (!lines[i].strip().equals("expect or {")) continue;
            String first = lines[i + 1];
            String indent = first.substring(0, first.length() - first.stripLeading().length());
            int end = -1;
            for (int j = i + 2; j < lines.length; j++) {
                Matcher f = FAIL_SITE.matcher(lines[j]);
                if (f.matches() && lines[j].startsWith(indent) && !Character.isWhitespace(lines[j].charAt(indent.length()))) {
                    end = j;
                    break;
                }
                if (lines[j].strip().equals("}") && lines[j].length() - lines[j].stripLeading().length() < indent.length()) break;
            }
            if (end < 0) continue;
            String joined = String.join("\n", java.util.Arrays.copyOfRange(lines, i + 1, end)).strip();
            if (!joined.endsWith(",") || !balanced(joined)) continue;
            String cond = joined.substring(0, joined.length() - 1);
            Matcher f = FAIL_SITE.matcher(lines[end]);
            if (!f.matches()) continue;
            var copy = new ArrayList<String>(List.of(lines).subList(0, i + 1));
            copy.add(indent + "True,");
            copy.addAll(List.of(lines).subList(end, lines.length));
            out.add(new Require(f.group(1), cond.replaceAll("\\s*\\n\\s*", " "), String.join("\n", copy)));
        }
        var sites = new ArrayList<String>();
        Matcher f = FAIL_SITE.matcher(text);
        while (f.find()) sites.add(f.group(1));
        assertEquals(sites, out.stream().map(Require::key).toList(),
                "#245 C80: every literal failure site of a transitions module is a require the enumeration mutates");
        return out;
    }

    /**
     * The support modules whose checks are mutated: the validator's (context, instance, payout) for every contract using
     * them, and the .jsc adapters (time, bytes, math, crypto, list) for the contracts calling each function (#234 review
     * C12: their refusal guards are checks a transaction reaches).
     */
    /**
     * ADR-0026 M2: the M2 contracts' mutants (on the toolchain's four-way tests) and the M2 support modules, with
     * {@code -Pjoust.aiken.mutantsM2}. Off by default until every survivor is killed or explained (the M1 run is unchanged).
     */
    static final boolean M2 = Boolean.getBoolean("joust.aiken.mutants.m2");
    /** M1's support modules: every line-wise rewrite of theirs compiles (the review rounds of #234 checked them). */
    static final java.util.Set<String> M1_MODULES = java.util.Set.of("context", "instance", "payout", "time", "bytes", "math", "crypto", "list");
    static final List<String> SUPPORT_MODULES = M2 ? List.of("context", "instance", "payout", "time", "bytes", "math", "crypto", "list",
            // The asset path (effects, funds), authorisation and quorum (auth), cross-contract reads (reads), and the
            // transitions' Value, address, map and bit adapters.
            "effects", "funds", "auth", "reads", "value", "address", "map", "bits")
            : List.of("context", "instance", "payout", "time", "bytes", "math", "crypto", "list");
    static final java.util.Set<String> ADAPTERS = java.util.Set.of("time", "bytes", "math", "crypto", "list", "value", "address", "map", "bits");

    /** Killed mutants whose run also met out-of-order contexts evaluating otherwise as built (C23: listed, never lost). */
    static final List<String> ORDER_NOTED = new ArrayList<>();

    /**
     * #253: support mutants in functions only M3 contracts reach (three only stakeSelf ones, ADR-0010 I36; the fourth, M3
     * contracts staked or not), pinned by exact id with a reason (V608: the shared list). A survivor here is not a failure
     * while no M1 contract reaches its function (C135: by a call through any support module, or by a changed compiled script);
     * any other survivor still fails, and so does one of these once an M1 contract reaches it. Each is killed on the M3
     * native contexts by julc-state-toolchain's aikenLegM3NativeTest (AikenLeg.PINNED_M3_MUTANTS, checked against the same
     * list). The pin goes when the M3 mutation runs land (#245).
     */
    static final Map<String, String> M3_ONLY = pinned();

    /**
     * #253 V608: the pinned M3-only mutants' one list ({@code examples/dsl-aiken/src/test/resources/pinned-m3-only-mutants.tsv}:
     * id, tab, reason), which julc-state-toolchain's AikenLeg reads too.
     */
    private static Map<String, String> pinned() {
        return readPins(ROOT.resolve("examples/dsl-aiken/src/test/resources/pinned-m3-only-mutants.tsv"));
    }

    static Map<String, String> readPins(Path file) {
        try {
            var m = new LinkedHashMap<String, String>();
            for (String line : Files.readAllLines(file)) {
                if (line.isBlank() || line.startsWith("#")) continue;
                String[] f = line.split("\t", -1);
                if (f.length != 2 || m.put(f[0], f[1]) != null) throw new IllegalStateException(file + ": not <id><TAB><reason> once: " + line);
            }
            return java.util.Collections.unmodifiableMap(m);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    static final java.util.Set<String> M3_ONLY_SEEN = new java.util.TreeSet<>();
    /** The pinned mutants an M1 contract reaches: by a call (any module), or by a changed compiled script (#253 C135). */
    static final Map<String, String> M3_ONLY_REACHED = new java.util.concurrent.ConcurrentSkipListMap<>();

    /** A survivor that is a pinned M3-only mutant no M1 contract reaches. */
    static boolean pinnedM3Only(String id) {
        return pinnedM3Only(id, M3_ONLY.keySet(), M3_ONLY_SEEN, M3_ONLY_REACHED.keySet());
    }

    /**
     * #253 (r5, the coordinator's decision): the pinned mutants inside {@code instance.is_staked_state_address} that M1 contracts
     * reach, by id, with the contracts each reaches exactly when the run's proof holds ({@link #onlyByActionFalse}).
     */
    static final Map<String, List<String>> LITERAL_FALSE_ONLY = new java.util.concurrent.ConcurrentSkipListMap<>();

    /** The contracts the D10 equivalents of the literal-False pins are confirmed on (their reason names them). */
    static final List<String> LITERAL_FALSE_CONTRACTS = List.of("Coins", "Dex");

    /**
     * A reached pin relieved as a listed equivalent: listed (D10Lists, in scope), its function is
     * {@code is_staked_state_address}, the run proved that only {@code effects.by_action(..., False)} reaches it, and only
     * from {@link #LITERAL_FALSE_CONTRACTS}; a script changed for any other contract voids it.
     */
    static boolean deadUnderLiteralFalse(String id) {
        var by = LITERAL_FALSE_ONLY.get(id);
        if (by == null || equivalent(id) == null || !id.startsWith("instance.is_staked_state_address: ")) return false;
        var scope = new java.util.TreeSet<>(LITERAL_FALSE_CONTRACTS);
        if (!new java.util.TreeSet<>(by).equals(scope)) return false;
        // #253 r5 C193: the union of both analyses' callers is exactly the approved scope, and every contract whose compiled
        // script the mutant changes is in it (both sets structural, not parsed back from the report's text).
        if (!scope.equals(M3_ONLY_CALLERS.get(id))) return false;
        return scope.containsAll(M3_ONLY_CHANGED.getOrDefault(id, java.util.Set.of()));
    }

    /** #253 r5 C193: per pinned M3-only mutant, the contracts reaching its function by either analysis (m2d's and AikenReach). */
    static final Map<String, java.util.Set<String>> M3_ONLY_CALLERS = new java.util.concurrent.ConcurrentSkipListMap<>();
    /** #253 r5 C193: per pinned M3-only mutant, the contracts whose compiled script it changes. */
    static final Map<String, java.util.Set<String>> M3_ONLY_CHANGED = new java.util.concurrent.ConcurrentSkipListMap<>();

    /**
     * #253 (r5): whether a contract's generated code reaches {@code fn} (in {@code instance}) only through
     * {@code effects.by_action} with the literal {@code False} as its staked flag: of the functions reaching it
     * ({@code reaching}, across modules), the contract calls none but {@code effects.by_action}, and each of its calls
     * of it ends in {@code , False)}. With {@code is_state_address_of}'s staked arm the only call of {@code fn}
     * (the pinned text {@code if staked { is_staked_state_address(address, policy) } else {...}}), that arm never runs.
     */
    static boolean onlyByActionFalse(java.util.Set<String> reaching, String fn, String validator, String transitions) {
        try {
            return onlyByFalse(reaching, fn, validator, transitions);
        } catch (Unprovable e) {
            return false;   // #253 r9 C362: not proved, not claimed
        }
    }

    private static boolean onlyByFalse(java.util.Set<String> reaching, String fn, String validator, String transitions) {
        if (!fn.equals("is_staked_state_address")) return false;
        // Comments left out (a comment naming a function is no reference).
        String code = code(validator + "\n" + transitions);   // #253 r9 C362: lexically, a `//` inside a literal is none
        // #253 r5 V619 (C193's probes): no occurrence at all of a reaching name but by_action's, called or not (a function
        // passed as a value, or bound to a local, reaches it as surely as a call), qualified or imported unqualified.
        for (String q : reaching) {
            if (q.equals("effects.by_action")) continue;
            String name = q.substring(q.indexOf('.') + 1);
            if (Pattern.compile("(?<![\\w])" + Pattern.quote(name) + "(?![\\w])").matcher(code).find()) return false;
        }
        var call = Pattern.compile("effects\\.by_action\\(([^()]*(?:\\([^()]*\\)[^()]*)*)\\)").matcher(code);
        int calls = 0;
        while (call.find()) {
            calls++;
            if (!call.group(1).strip().endsWith(", False")) return false;
        }
        // Every occurrence of by_action is one of those calls (none passed as a value, none called unqualified).
        return calls > 0 && calls == Pattern.compile("(?<![\\w])by_action(?![\\w])").matcher(code).results().count();
    }

    /**
     * #253 (r5): the library half of the literal-False proof. {@code is_staked_state_address} is called once in the support
     * library, in {@code is_state_address_of}'s {@code if staked} arm, and {@code effects.by_action} passes its own
     * {@code staked} parameter there (so its literal argument decides the arm).
     */
    static boolean libraryForwardsStaked(Map<String, String> modules) {
        try {
            return forwardsStaked(modules);
        } catch (Unprovable e) {
            return false;   // #253 r9 C362: not proved, not claimed
        }
    }

    private static boolean forwardsStaked(Map<String, String> modules) {
        // #253 r6 C210: the two forwarding bodies pinned whole (normalized: whitespace and comment lines left out), so the
        // flag's binding is established through both (a `let staked = True` before the call, or any other change, voids it).
        String of = functionBodies(modules.getOrDefault("instance", "")).getOrDefault("is_state_address_of", "").replaceAll("\\s+", "");
        String by = functionBodies(modules.getOrDefault("effects", "")).getOrDefault("by_action", "").replaceAll("\\s+", "");
        if (!of.equals(PINNED_IS_STATE_ADDRESS_OF) || !by.equals(PINNED_BY_ACTION)) return false;
        // The target named exactly twice in the whole library: its definition and is_state_address_of's call (an alias, a
        // value or another call names it a third time).
        int target = 0;
        for (String text : modules.values()) {
            for (String body : functionBodies(text).values()) {
                target += (int) Pattern.compile("(?<![\\w])is_staked_state_address(?![\\w])").matcher(body).results().count();
            }
        }
        if (target != 2) return false;
        // #253 r8 C344: and through the one resolution (an aliased or unqualified import, a value): exactly one reference in
        // the whole library, is_state_address_of's call.
        int resolved = 0;
        for (var m : modules.entrySet()) {
            Imports im = imports(m.getValue());
            for (var fb : functionBodies(m.getValue()).entrySet()) {
                var refs = references(fb.getValue().substring(fb.getValue().indexOf('(')), "is_staked_state_address", m.getKey(), "instance", im);
                if (!refs.isEmpty() && !(m.getKey().equals("instance") && fb.getKey().equals("is_state_address_of") && refs.equals(List.of(true)))) return false;
                resolved += refs.size();
            }
        }
        if (resolved != 1) return false;
        // The forwarding functions are only defined and called, never referenced as values (a function binding one of them
        // to a local, or passing it, could reach the target with any flag). #253 r7 C336: resolved per occurrence
        // ({@link #references}): a qualified reference through the module's alias is the function whatever the body binds; an
        // unqualified one is a local where a binder of the name is in scope before it, else the function. Every reference to
        // the function must be a call.
        for (var f : Map.of("is_state_address_of", "instance", "by_action", "effects").entrySet()) {
            for (var m : modules.entrySet()) {
                Imports im = imports(m.getValue());
                for (String body : functionBodies(m.getValue()).values()) {
                    if (references(body.substring(body.indexOf('(')), f.getKey(), m.getKey(), f.getValue(), im).contains(false)) return false;
                }
            }
        }
        return true;
    }

    /** #253 r7 C336: the end of the block {@code from} is in: its closing brace's index (the text's length if none). */
    static int blockEnd(String body, int from) {
        int depth = 0;
        for (int i = from; i < body.length(); i++) {
            char c = body.charAt(i);
            if (c == '{') depth++;
            else if (c == '}' && depth-- == 0) return i;
        }
        return body.length();
    }

    /**
     * #253 r7 C336: a module's imports of the support library: alias to module, and (#253 r8 C344) a name imported
     * unqualified, by the local name it is bound to ({@code f} or the {@code g} of {@code f as g}), to its canonical
     * {@code module.fn}.
     */
    record Imports(Map<String, String> aliases, Map<String, String> unqualified) { }

    static Imports imports(String text) {
        var aliases = new java.util.HashMap<String, String>();
        var unqualified = new java.util.HashMap<String, String>();
        // #253 r9 C362: on the code alone (comments and literal contents blanked lexically, offsets kept), so a comment inside
        // an import list hides no entry; an entry of any other form than `name` or `name as alias` fails the proof closed.
        String code = code(text);
        Matcher u = Pattern.compile("(?m)^use\\s+joust/(\\w+)(?:\\.\\{([^}]*)\\})?(?:\\s+as\\s+(\\w+))?").matcher(code);
        while (u.find()) {
            aliases.put(u.group(3) != null ? u.group(3) : u.group(1), u.group(1));
            if (u.group(2) != null) {
                for (String n : u.group(2).split(",")) {
                    String entry = n.strip();
                    if (entry.isEmpty()) continue;   // a trailing comma
                    Matcher e = Pattern.compile("([A-Za-z_]\\w*)(?:\\s+as\\s+([A-Za-z_]\\w*))?").matcher(entry);
                    if (!e.matches()) throw new Unprovable("an import entry of another form: " + entry);
                    if (Character.isLowerCase(e.group(1).charAt(0)) || e.group(1).charAt(0) == '_') {
                        unqualified.put(e.group(2) != null ? e.group(2) : e.group(1), u.group(1) + "." + e.group(1));
                    }
                }
            }
        }
        // Any other mention of the support library in a use statement (another form): not proved.
        long uses = Pattern.compile("(?m)^\\s*use\\s+joust/").matcher(code).results().count();
        if (uses != Pattern.compile("(?m)^use\\s+joust/(\\w+)(?:\\.\\{([^}]*)\\})?(?:\\s+as\\s+(\\w+))?").matcher(code).results().count()) {
            throw new Unprovable("a use of the support library of another form");
        }
        return new Imports(aliases, unqualified);
    }

    /**
     * #253 r9 C362 (the coordinator's ruling: fail closed): the scanner met a construct where it cannot establish a name's
     * resolution or a binder's scope; the literal-False proof fails and its equivalents are not claimed.
     */
    static final class Unprovable extends RuntimeException {
        Unprovable(String why) {
            super(why);
        }
    }

    /**
     * #253 r9 C362: {@code text} with its Aiken comments ({@code //} to the line end) and the contents of its string and byte
     * array literals ({@code @"…"}, {@code "…"}, {@code #"…"}, escapes kept inside) blanked to spaces, lexically (a
     * {@code //} inside a literal is no comment; quotes inside a comment open nothing); offsets and line ends kept. An
     * unterminated literal is not proved.
     */
    static String code(String text) {
        var out = new StringBuilder(text);
        int i = 0, n = text.length();
        while (i < n) {
            char c = text.charAt(i);
            if (c == '/' && i + 1 < n && text.charAt(i + 1) == '/') {
                while (i < n && text.charAt(i) != '\n') out.setCharAt(i++, ' ');
            } else if (c == '"') {
                int j = i + 1;
                while (j < n && text.charAt(j) != '"') {
                    if (text.charAt(j) == '\n') throw new Unprovable("an unterminated literal");
                    if (text.charAt(j) == '\\') j++;
                    j++;
                }
                if (j >= n) throw new Unprovable("an unterminated literal");
                for (int k = i + 1; k < j; k++) out.setCharAt(k, ' ');
                i = j + 1;
            } else {
                i++;
            }
        }
        return out.toString();
    }

    /**
     * #253 r7 C336, r8 C344: the occurrences in {@code body} (a definition's text from its parameter list, in module
     * {@code own} with imports {@code im}) that refer to the function {@code target.name}, each as whether it is a call;
     * the one resolution of the literal-False proof's forwarding half ({@link #libraryForwardsStaked}) and its caller
     * analysis ({@link #reachingAcross}). Per occurrence:
     * <ul>
     *   <li>qualified ({@code q.name}): the function where {@code q} is an alias of {@code target} (or its own name where no
     *   import rebinds it), called or a value, whatever the body binds; after another qualifier, a field (none);</li>
     *   <li>unqualified: the function by any local name bound to it, {@code name} itself in {@code target}'s own module or
     *   where {@code own} imports it so, and (C344) the {@code g} of an aliased import {@code target.{name as g}}, resolved
     *   to its canonical module and function; unless a binder of that local name is in scope there. A binder's scope
     *   (C344) starts after its right-hand side, which runs to the next {@code let} or {@code expect} of its block (an
     *   over-approximation: an occurrence up to there counts as the function), and ends with its block; a {@code fn}'s
     *   parameters are in scope in its body, the definition's in the whole body.</li>
     * </ul>
     */
    static List<Boolean> references(String text, String name, String own, String target, Imports im) {
        String body = code(text);   // #253 r9 C362: names in comments or literals are none
        String canonical = target + "." + name;
        // The unqualified spellings of the target in this module.
        var spellings = new java.util.TreeSet<String>();
        if (own.equals(target) && !im.unqualified().containsKey(name) || canonical.equals(im.unqualified().get(name))) spellings.add(name);
        im.unqualified().forEach((local, fn) -> {
            if (fn.equals(canonical)) spellings.add(local);
        });
        var out = new java.util.ArrayList<Boolean>();
        // The qualified occurrences: always the target's own name.
        Matcher o = Pattern.compile("(?<![\\w])" + Pattern.quote(name) + "(?![\\w])").matcher(body);
        var counted = new java.util.HashSet<Integer>();
        while (o.find()) {
            int at = o.start();
            int i = at - 1;
            while (i >= 0 && Character.isWhitespace(body.charAt(i))) i--;
            if (!(i >= 0 && body.charAt(i) == '.' && !(i > 0 && body.charAt(i - 1) == '.'))) continue;
            int e = i - 1;
            while (e >= 0 && Character.isWhitespace(body.charAt(e))) e--;
            int b = e;
            while (b >= 0 && (Character.isLetterOrDigit(body.charAt(b)) || body.charAt(b) == '_')) b--;
            // An alias of the target, or the target's own name where no import rebinds it (over-approximating: safe).
            String qualifier = body.substring(b + 1, e + 1);
            if (target.equals(im.aliases().get(qualifier)) || qualifier.equals(target) && !im.aliases().containsKey(qualifier)) {
                counted.add(at);
                out.add(callAfter(body, o.end()));
            }
        }
        // The unqualified occurrences of each spelling, a binder of that spelling in scope excepted.
        for (String local : spellings) {
            String q = Pattern.quote(local);
            var binders = new java.util.ArrayList<int[]>();   // {the binder's position, its scope's start, its scope's end}
            // #253 r9 C362: `expect f == x` binds nothing (an `=` of `==`).
            Matcher let = Pattern.compile("(?<![\\w.])(?:let|expect)\\s+(" + q + ")\\s*(?::|=(?!=))").matcher(body);
            while (let.find()) binders.add(new int[]{let.start(1), rhsEnd(body, let.end()), blockEnd(body, let.start(1))});
            Matcher header = Pattern.compile("(?:\\A\\s*|(?<![\\w.])fn\\s*\\w*\\s*)\\(([^)]*)\\)").matcher(body);
            while (header.find()) {
                // The definition's own parameters: the whole body; a nested fn's: its body's block.
                int open = body.indexOf('{', header.end());
                int end = header.start() == 0 ? body.length() : open < 0 ? header.end() : blockEnd(body, open + 1);
                // #253 r9 C362: a parameter list cut at a nested parenthesis cannot be read: not proved where it names the spelling.
                if (header.group(1).contains("(") && Pattern.compile("(?<![\\w])" + q + "(?![\\w])")
                        .matcher(body.substring(header.start(), open < 0 ? body.length() : open)).find()) {
                    throw new Unprovable("a parameter list the scanner cannot read names " + local);
                }
                Matcher p = Pattern.compile("(?:^|,)\\s*(?:[a-z_]\\w*\\s+)?(" + q + ")\\s*(?=:|,|$)").matcher(header.group(1));
                while (p.find()) binders.add(new int[]{header.start(1) + p.start(1), header.start(), end});
            }
            Matcher u = Pattern.compile("(?<![\\w])" + q + "(?![\\w])").matcher(body);
            while (u.find()) {
                int at = u.start();
                if (counted.contains(at) || binders.stream().anyMatch(b -> b[0] == at)) continue;
                int i = at - 1;
                while (i >= 0 && Character.isWhitespace(body.charAt(i))) i--;
                if (i >= 0 && body.charAt(i) == '.' && !(i > 0 && body.charAt(i - 1) == '.')) continue;   // a qualified name: above
                if (binders.stream().anyMatch(b -> b[1] <= at && at < b[2])) continue;   // a local in scope
                out.add(callAfter(body, u.end()));
            }
        }
        return out;
    }

    /** Whether the name ending at {@code at} is called (an opening parenthesis next, after whitespace). */
    static boolean callAfter(String body, int at) {
        int j = at;
        while (j < body.length() && Character.isWhitespace(body.charAt(j))) j++;
        return j < body.length() && body.charAt(j) == '(';
    }

    /**
     * #253 r8 C344: where the right-hand side of a binder ending at {@code from} (after its {@code =} or {@code :}) ends, for
     * its scope's start: at the binder's own nesting depth, the first line end where the expression is complete (the line
     * does not end in an operator, a comma or an opening bracket, and the next does not begin with an operator), the next
     * {@code let} or {@code expect}, or its block's end. Never before the expression's end (an occurrence up to there
     * counts as the function).
     */
    static int rhsEnd(String body, int from) {
        int depth = 0;
        Matcher kw = Pattern.compile("(?<![\\w.])(?:let|expect)(?![\\w])").matcher(body);
        for (int i = from; i < body.length(); i++) {
            char c = body.charAt(i);
            if (c == '{' || c == '(' || c == '[') depth++;
            else if (c == '}' || c == ')' || c == ']') {
                if (depth-- == 0) return i;
            } else if (depth == 0 && c == '\n') {
                String before = body.substring(from, i).strip();
                int j = i + 1;
                while (j < body.length() && Character.isWhitespace(body.charAt(j))) j++;
                boolean open = before.isEmpty() || "=&|+-*/<>,.?!(".indexOf(before.charAt(before.length() - 1)) >= 0;
                boolean continues = j < body.length() && "=&|+-*/<>.?".indexOf(body.charAt(j)) >= 0;
                // #253 r9 C362: an if's `else` (and a when's `is`) on the next line continues the expression; a next line
                // opening a bracket may continue it or start the next one: not proved.
                Matcher word = Pattern.compile("(else|is)(?![\\w])").matcher(body).region(j, body.length());
                if (j < body.length() && word.lookingAt()) continues = true;
                if (!open && !continues && j < body.length() && "([{".indexOf(body.charAt(j)) >= 0) {
                    throw new Unprovable("a binder's right-hand side followed by a line opening a bracket");
                }
                if (!open && !continues) return i;
            } else if (depth == 0 && (c == 'l' || c == 'e') && kw.find(i) && kw.start() == i) return i;
        }
        return body.length();
    }

    /** #253 r6 C210: {@code instance.is_state_address_of}, normalized: the staked arm is the target's one call. */
    static final String PINNED_IS_STATE_ADDRESS_OF = "pubfnis_state_address_of(address:Address,policy:PolicyId,staked:Bool,)->Bool{ifstaked"
            + "{is_staked_state_address(address,policy)}else{is_state_address(address,policy)}}";
    /** #253 r6 C210: {@code effects.by_action}, normalized: its {@code staked} parameter passed straight to is_state_address_of. */
    static final String PINNED_BY_ACTION = "pubfnby_action(self:Transaction,policy:PolicyId,by:OutputReference,tags:List<Int>,staked:Bool,)->Bool"
            + "{list.foldl(self.inputs,False,fn(i,found){if!found&&i.output_reference==by&&instance.is_state_address_of(i.output.address,policy,"
            + "staked,){lettok=lifecycle_token_of(i.output.value,policy)expectseq(tok)expectSome(rd)=pairs.get_first(self.redeemers,"
            + "Spend(i.output_reference),)lettag=builtin.fst_pair(builtin.un_constr_data(rd))builtin.length_of_bytearray(tok)>0&&list.has(tags,tag)}"
            + "else{found}},)}";

    static int count(String text, String what) {
        int n = 0;
        for (int i = text.indexOf(what); i >= 0; i = text.indexOf(what, i + 1)) n++;
        return n;
    }

    /** A survivor exempt as pinned: pinned, generated and reached by no M1 contract (m3b's AikenReachTest regression). */
    static boolean pinnedM3Only(String id, java.util.Set<String> pinned, java.util.Set<String> seen, java.util.Set<String> reached) {
        return pinned.contains(id) && seen.contains(id) && !reached.contains(id);
    }

    /** The m3b merge's cross-check: functions AikenReach reaches that m2d's reachability did not (added), {@code contract: module.fn}. */
    static final java.util.Set<String> REACH_ADDED = new java.util.TreeSet<>();
    /** The contracts AikenReach cannot resolve (it refuses), with why: no cross-check for them. */
    static final java.util.Set<String> REACH_UNRESOLVED = new java.util.TreeSet<>();

    /** The support modules' texts ({@code lib/joust/<module>.ak}), by module name. */
    static Map<String, String> libModules(Path project) {
        try (Stream<Path> s = Files.list(project.resolve("lib/joust"))) {
            var out = new TreeMap<String, String>();
            for (Path f : s.filter(x -> x.toString().endsWith(".ak")).toList()) out.put(f.getFileName().toString().replace(".ak", ""), read(f));
            return out;
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    /**
     * #253 C135: the functions ({@code module.fn}) of any support module that reach {@code module.fn} (itself included),
     * through calls inside a module (unqualified) and across modules ({@code other.fn(}, as the support modules call each
     * other: effects.ak's {@code instance.is_state_address_of(...)}).
     */
    static java.util.Set<String> reachingAcross(Map<String, String> modules, String module, String fn) {
        var bodies = new LinkedHashMap<String, Map<String, String>>();
        modules.forEach((m, text) -> bodies.put(m, functionBodies(text)));
        var imports = new LinkedHashMap<String, Imports>();
        modules.forEach((m, text) -> imports.put(m, imports(text)));
        var out = new java.util.LinkedHashSet<String>(List.of(module + "." + fn));
        boolean grew = true;
        while (grew) {
            grew = false;
            for (var mod : bodies.entrySet()) {
                for (var e : mod.getValue().entrySet()) {
                    String q = mod.getKey() + "." + e.getKey();
                    if (out.contains(q)) continue;
                    // #253 r7 C336: per occurrence ({@link #references}), called or a value, through an alias, an unqualified
                    // import or the own module, a same-name local excepted where it is in scope.
                    String body = e.getValue().substring(e.getValue().indexOf('('));
                    boolean calls = out.stream().anyMatch(f -> {
                        String m = f.substring(0, f.indexOf('.')), name = f.substring(f.indexOf('.') + 1);
                        return !references(body, name, mod.getKey(), m, imports.get(mod.getKey())).isEmpty();
                    });
                    if (calls) {
                        out.add(q);
                        grew = true;
                    }
                }
            }
        }
        return out;
    }

    /** Adapter mutants in functions no M1 contract calls (listed, not run). */
    static final java.util.Set<String> UNREACHED = new java.util.TreeSet<>();

    /** A contract's emitted transitions module, relative to the project. */
    static String transitionsFile(String c) {
        try (Stream<Path> s = Files.walk(PROJECT.resolve("lib"))) {
            return s.filter(p -> p.endsWith(Path.of(AikenParityTest.module(c), "transitions.ak"))).findFirst()
                    .map(p -> PROJECT.relativize(p).toString().replace('\\', '/')).orElseThrow();
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    /** The functions of a module's text that reach {@code fn} (itself included), through calls inside the module. */
    static java.util.Set<String> reaching(String text, String fn) {
        var bodies = functionBodies(text);
        var out = new java.util.LinkedHashSet<String>(List.of(fn));
        boolean grew = true;
        while (grew) {
            grew = false;
            for (var e : bodies.entrySet()) {
                if (out.contains(e.getKey())) continue;
                String body = e.getValue().substring(e.getValue().indexOf('(') + 1);
                if (out.stream().anyMatch(f -> Pattern.compile("(?<![\\w.])" + Pattern.quote(f) + "\\(").matcher(body).find())) {
                    out.add(e.getKey());
                    grew = true;
                }
            }
        }
        return out;
    }

    /** Every module of the emitted support library ({@code lib/joust/<m>.ak}): its name and its text. */
    static Map<String, String> supportModuleTexts() {
        var out = new LinkedHashMap<String, String>();
        try (Stream<Path> ls = Files.list(PROJECT.resolve("lib/joust"))) {
            for (Path pth : ls.filter(x -> x.toString().endsWith(".ak")).sorted().toList()) {
                String name = pth.getFileName().toString();
                out.put(name.substring(0, name.length() - 3), read(pth));
            }
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        return out;
    }

    /**
     * #245 r2 C92: the adapter functions no generated contract reaches (through any chain of support modules), each with
     * why: their checks are listed as unreached and never run. The generation fails when an adapter check is unreached
     * without a disposition here, and {@link #adapterReachability_crossesSupportModules} when one listed here is reached.
     */
    static final Map<String, String> UNREACHED_WHY = Map.ofEntries(
            // #245 r2 C92: no generated contract of the M1+M2 corpus reaches these (validators and transitions, through
            // every support module, imports and aliases resolved); adapterReachability_crossesSupportModules pins the set.
            Map.entry("bytes.less_or_equal", "std/bytes lessOrEqual: no .jsc contract of the corpus compares bytes by order"),
            Map.entry("bytes.less_than", "std/bytes lessThan: no .jsc contract of the corpus compares bytes by order"),
            Map.entry("list.drop", "List.drop: no contract of the corpus drops list elements"),
            Map.entry("list.nth", "List.nth: no contract of the corpus indexes a list"),
            Map.entry("list.range_all", "List range all (a counted loop): no contract of the corpus uses it"),
            Map.entry("list.range_any", "List range any (a counted loop): no contract of the corpus uses it"),
            Map.entry("list.take", "List.take: no contract of the corpus takes list elements"),
            Map.entry("map.keys_from", "the key-order recursion of the typed keys_ok: reached only through map.keys_ok, which nothing reaches"),
            Map.entry("map.keys_ok", "the checked-input rule of a typed map's keys: the corpus checks its map inputs as data, through keys_ok_data, never this typed twin"),
            Map.entry("math.div", "std/math div (floor division with a zero check): no contract of the corpus divides through it"),
            Map.entry("math.mod", "std/math mod: no contract of the corpus takes a remainder through it"),
            Map.entry("value.checked", "UnValueData on a typed Value: the generated code decodes values through from_ledger and from_wire, never this"),
            Map.entry("value.insert_coin", "std/value insertCoin: no contract of the corpus calls it"),
            Map.entry("value.lookup_coin", "std/value lookupCoin: no contract of the corpus calls it"),
            Map.entry("value.union_value", "std/value unionValue (checked): the generated Value + is value.add"),
            Map.entry("value.value_contains", "std/value valueContains: no contract of the corpus calls it"));

    /**
     * #253 r5 V618: the adapter functions only the M2 corpus reaches. The M1 run (no {@code -Pjoust.aiken.mutantsM2}, as in
     * {@code ./gradlew build}) cannot try their checks; the M2 run does, and requires them reached. Since #245 r2
     * (e4a7d803: the UNREACHED_WHY assertion over the M1+M2 corpus's dispositions) the M1 run failed on them.
     */
    static final Map<String, String> UNREACHED_IN_M1 = Map.ofEntries(
            Map.entry("bytes.drop", "std/bytes drop: reached only by M2 contracts; tried in the M2 run"),
            Map.entry("bytes.take", "std/bytes take: reached only by M2 contracts; tried in the M2 run"),
            Map.entry("crypto.verify_ed25519", "std/crypto verifyEd25519: reached only by M2 contracts; tried in the M2 run"));

    /** The support functions ({@code module.fn}) the generated contracts reach, filled by the generation (#245 r2 C92). */
    static final java.util.Set<String> REACHED = new java.util.TreeSet<>();

    /**
     * The support functions ({@code module.fn}) that {@code root} (a contract's validator and transitions) reaches: the
     * functions it calls by a module's qualifier (its name or the alias of a {@code use joust/<m> as <alias>}) or by an
     * unqualified import ({@code use joust/<m>.{f}}), and transitively the functions those call, inside their module (an
     * unqualified call of a function of the same module) and through the module's own imports. #245 r2 C92.
     */
    static java.util.Set<String> reachable(Map<String, String> modules, String root) {
        var bodies = new LinkedHashMap<String, String>();   // module.fn -> body (comments and tests left out)
        for (var m : modules.entrySet()) functionBodies(m.getValue()).forEach((fn, body) -> bodies.put(m.getKey() + "." + fn, body));
        var out = new java.util.TreeSet<String>();
        var work = new java.util.ArrayDeque<String>(calls(modules.keySet(), bodies, root, root, null));
        while (!work.isEmpty()) {
            String f = work.pop();
            if (!out.add(f)) continue;
            String module = f.substring(0, f.indexOf('.'));
            work.addAll(calls(modules.keySet(), bodies, modules.get(module), bodies.get(f), module).stream().filter(x -> !out.contains(x)).toList());
        }
        return out;
    }

    /**
     * The support functions {@code code} refers to ({@link #refs}: calls and function values): {@code imports} is the text
     * whose {@code use} lines resolve qualifiers and imported names; {@code self}, when not null, is the support module
     * {@code code} is a function of, whose unqualified references to the module's own functions count too.
     */
    static java.util.Set<String> calls(java.util.Set<String> modules, Map<String, String> bodies, String imports, String code, String self) {
        var out = new java.util.TreeSet<String>();
        for (Ref r : refs(names(modules, bodies, imports), bodies, code, self)) out.add(r.fn());
        return out;
    }

    /**
     * #245 r3 C110: the names by which a module's {@code use joust/<m>} lines refer to support functions: {@code qualifiers}
     * (a module's name, or its {@code as} alias) to the module; {@code functions} (an imported name, or its {@code as}
     * alias: {@code use joust/address.{same_address as eq}}) to the canonical {@code module.fn}.
     */
    record Names(Map<String, String> qualifiers, Map<String, String> functions) {}

    static Names names(java.util.Set<String> modules, Map<String, String> bodies, String imports) {
        var qualifiers = new java.util.HashMap<String, String>();
        var functions = new java.util.HashMap<String, String>();
        Matcher u = Pattern.compile("(?m)^use joust/(\\w+)(?:\\.\\{([^}]*)\\})?(?:\\s+as\\s+(\\w+))?").matcher(imports);
        while (u.find()) {
            String m = u.group(1);
            if (!modules.contains(m)) continue;
            qualifiers.put(u.group(3) != null ? u.group(3) : m, m);
            if (u.group(2) == null) continue;
            for (String item : u.group(2).split(",")) {
                String t = item.strip();
                if (t.isEmpty() || Character.isUpperCase(t.charAt(0))) continue;   // a type, or a constructor
                Matcher a = Pattern.compile("^(\\w+)(?:\\s+as\\s+(\\w+))?$").matcher(t);
                // Fail closed (C110): an import of another form, or of a lowercase name that is no function or constant of
                // the module, is not resolved by guesswork.
                if (!a.matches()) throw new IllegalStateException("use joust/" + m + ": an import of an unsupported form: " + t);
                String fn = m + "." + a.group(1);
                if (bodies.containsKey(fn)) functions.put(a.group(2) != null ? a.group(2) : a.group(1), fn);
                else if (!constOf(m, a.group(1))) throw new IllegalStateException("use joust/" + m + ": " + t + " is no function or constant of the module");
            }
        }
        return new Names(qualifiers, functions);
    }

    /** Whether support module {@code m} defines the constant {@code name}. */
    static boolean constOf(String m, String name) {
        Path p = PROJECT.resolve("lib/joust/" + m + ".ak");
        return java.nio.file.Files.exists(p) && Pattern.compile("(?m)^(?:pub )?const " + Pattern.quote(name) + "\\b").matcher(read(p)).find();
    }

    /** #245 r3 C110: one reference to a support function in a text: the canonical {@code module.fn}, where its name is. */
    record Ref(String fn, int start, int end, boolean call) {}

    /**
     * Every reference of {@code code} to a support function: a call or a function value (passed by name: {@code
     * list.map(xs, jv.from_ledger)}), by a qualifier ({@code jaddr.same_address}), by an imported name or its alias
     * ({@code eq} for {@code same_address as eq}), or, inside support module {@code self}, by the module's own function
     * names. (An import that cannot be resolved fails closed in {@link #names}.)
     */
    static List<Ref> refs(Names n, Map<String, String> bodies, String code, String self) {
        var out = new ArrayList<Ref>();
        Matcher q = Pattern.compile("(?<![\\w.])(\\w+)\\.(\\w+)\\b(?!\\.)").matcher(code);
        var qualified = new java.util.HashSet<Integer>();
        while (q.find()) {
            String m = n.qualifiers().get(q.group(1));
            if (m == null || !Character.isLowerCase(q.group(2).charAt(0))) continue;
            qualified.add(q.start(2));
            String fn = m + "." + q.group(2);
            // Not a function of the module: a constant, or a field of a local that shares the module's name (funds.policy):
            // no support function is referred to.
            if (bodies.containsKey(fn)) out.add(new Ref(fn, q.start(), q.end(), callAt(code, q.end())));
        }
        Matcher b = Pattern.compile("(?<![\\w.])(\\w+)\\b").matcher(code);
        while (b.find()) {
            String name = b.group(1);
            if (qualified.contains(b.start(1))) continue;
            String fn = n.functions().get(name);
            if (fn == null && self != null && bodies.containsKey(self + "." + name)) fn = self + "." + name;
            if (fn != null) out.add(new Ref(fn, b.start(), b.end(), callAt(code, b.end())));
        }
        return out;
    }

    /** Whether the name ending at {@code at} is called ({@code (} next, after spaces). */
    static boolean callAt(String code, int at) {
        int i = at;
        while (i < code.length() && code.charAt(i) == ' ') i++;
        return i < code.length() && code.charAt(i) == '(';
    }

    /** A module's functions and their bodies, each up to the next function (its tests and comments left out). */
    static Map<String, String> functionBodies(String text) {
        var bodies = new LinkedHashMap<String, String>();
        int end = text.indexOf("\n// ---- tests");
        String code = end < 0 ? text : text.substring(0, end);
        Matcher d = Pattern.compile("(?m)^(?:pub )?fn (\\w+)\\(").matcher(code);
        var starts = new ArrayList<Integer>();
        var names = new ArrayList<String>();
        while (d.find()) {
            starts.add(d.start());
            names.add(d.group(1));
        }
        for (int i = 0; i < names.size(); i++) {
            int stop = i + 1 < names.size() ? starts.get(i + 1) : code.length();
            String body = code.substring(starts.get(i), stop);
            int t = body.indexOf("\ntest ");
            bodies.put(names.get(i), java.util.Arrays.stream((t < 0 ? body : body.substring(0, t)).split("\n", -1))
                    .filter(l -> !l.strip().startsWith("//")).collect(java.util.stream.Collectors.joining("\n")));
        }
        return bodies;
    }

    static boolean names(String validator, String transitions, String module, String fn) {
        String call = module + "." + fn + "(";
        return validator.contains(call) || transitions.contains(call);
    }

    /** A support-library mutant: the function it is in, its id ({@code module.fn: <what is switched off>}), the module's text. */
    record SupportMutant(String fn, String id, String source) {}

    /**
     * Rewrites that weaken a check instead of dropping it: module, function, the text and its replacement, named
     * {@code module.fn: <text> -> <replacement>}.
     */
    static final List<String[]> REWRITES = List.of(
            new String[]{"context", "verify", "ctx.valid_to - ctx.valid_from <= max_validity_ms", "ctx.valid_to - ctx.valid_from < max_validity_ms"},
            // #234 review r2 D10/D11: each boundary decided in both directions.
            new String[]{"context", "verify", "ctx.received == 0", "ctx.received <= 0"},
            new String[]{"context", "verify", "ctx.received >= 0", "ctx.received > 0"},
            // #234 review D14.
            new String[]{"context", "verify", "ctx.received >= 0", "ctx.received >= -1"},
            // The seed matched by its transaction id only (the index taken from the seed itself).
            new String[]{"instance", "seed_consumed", "let o: Data = input.output_reference",
                    "let o: Data = OutputReference { ..input.output_reference, output_index: seed.output_index }"},
            // The minted names compared, not their quantities.
            new String[]{"instance", "mints_exactly_one", "ledger_tokens_data(mint, policy) == builtin.map_data(one)",
                    "list.map(builtin.un_map_data(ledger_tokens_data(mint, policy)), builtin.fst_pair) == list.map(one, builtin.fst_pair)"},
            new String[]{"context", "starts_at_or_after", "finite_time(c) >= t", "finite_time(c) > t"},
            new String[]{"context", "ends_at_or_before", "finite_time(c) <= t", "finite_time(c) < t"},
            new String[]{"time", "after", "ctx.valid_from >= t", "ctx.valid_from > t"},
            new String[]{"time", "before", "ctx.valid_to <= t", "ctx.valid_to < t"},
            new String[]{"instance", "datum_fits", "<= max_datum_bytes", "< max_datum_bytes"},
            new String[]{"instance", "is_instance_token", "bytearray.length(id) == 32", "bytearray.length(id) >= 30"},
            new String[]{"instance", "id_of", "builtin.un_i_data(builtin.snd_pair(t)) == 1", "builtin.un_i_data(builtin.snd_pair(t)) >= 1"},
            new String[]{"instance", "burns_one", "builtin.un_i_data(builtin.snd_pair(t)) == -1", "builtin.un_i_data(builtin.snd_pair(t)) < 0"},
            new String[]{"instance", "unique_output_with", "[output]", "[output, ..]"},
            // m2b r5 writes holds_instance's conjuncts over several lines: each is switched off by a rewrite of its own
            // line (the script hash, then the token map compared as data, which becomes an always-true comparison).
            new String[]{"reads", "holds_instance", "hash == policy && joust_instance", "True && joust_instance"},
            // #245 C81: the quorum key's length, a || operand of the bad-key test (its other operand is a conjunct, rewritten).
            new String[]{"auth", "quorum_well_formed", "bytearray.length(key) != 28 ||", "False ||"},
            new String[]{"reads", "holds_instance", "joust_instance.ledger_tokens_data(output.value, policy) == builtin.map_data(",
                    "builtin.map_data([]) != builtin.map_data("});
    /** A guard line: {@code if <cond> {} or {@code } else if <cond> {}. */
    static final Pattern GUARD = Pattern.compile("^(\\s*(?:\\} else )?if )(.+)( \\{)$");
    /** payout.paid: what a key is owed, taken as this payout instead of the sum of the key's payouts. */
    static final String OWED = "let owed = list.foldl(";

    /** The support-library mutants of {@code module} (its text {@code text}), in order. */
    /** Support-library checks on lines of a construct over several lines: not rewritten line-wise (listed in the summary). */
    static final java.util.Set<String> MULTILINE = java.util.concurrent.ConcurrentHashMap.newKeySet();

    static boolean balanced(String line) {
        String code = line.replaceAll("@?\"(?:[^\"\\\\]|\\\\.)*\"", "\"\"");   // string literals out
        return count(code, '(') == count(code, ')') && count(code, '{') == count(code, '}') && count(code, '[') == count(code, ']');
    }

    /**
     * #245 C81: the support-library candidates that are not made, each with its reviewed reason. Any other candidate the
     * enumeration cannot rewrite fails it (a check is never dropped silently), and an entry no candidate needs is stale.
     */
    static final Map<String, String> NOT_MADE = Map.of(
            "auth.approves: let approvals = builtin.un_list_data(builtin.head_list(builtin.snd_pair(builtin.un_constr_data(redeemer))))",
            "a decode of the redeemer's approvals list, which the fold then reads (its three comparisons are mutated): no condition",
            "effects.by_action: expect Some(rd) = pairs.get_first(self.redeemers, Spend(i.output_reference))",
            "a binding (rd is read on the next line), not a Boolean check: the lookup fails where JuLC's tx.redeemers().get(Spending(..)) fails",
            "instance.exact_value: let expected: Pairs<ByteArray, Pairs<ByteArray, Int>> = [Pair(#\"\", [Pair(#\"\", lovelace)]), Pair(policy, [Pair(id, 1)])]",
            "the value the check compares with (actual == wanted, mutated): a construction, no condition");

    /** The candidates not made in this run, with their reasons; fails on one without a reviewed reason. */
    static java.util.TreeMap<String, String> notMade() {
        var all = new java.util.TreeSet<String>();
        all.addAll(MULTILINE);
        all.addAll(GUARDS_ELSE);
        all.addAll(SPANS_UNREWRITTEN);
        var out = new java.util.TreeMap<String, String>();
        var unreviewed = new java.util.TreeSet<String>();
        for (String c : all) {
            if (NOT_MADE.containsKey(c)) out.put(c, NOT_MADE.get(c));
            else unreviewed.add(c);
        }
        assertEquals(java.util.Set.of(), unreviewed, "#245 C81: support-library candidates neither made nor listed in NOT_MADE");
        if (M2) {
            var stale = new java.util.TreeSet<>(NOT_MADE.keySet());
            stale.removeAll(all);
            assertEquals(java.util.Set.of(), stale, "#245 C81: stale NOT_MADE entries");
        }
        return out;
    }

    /** An expect of a Boolean call: {@code expect valid(v)} (no binding, no pattern). */
    /** #245 r2 C91: an {@code expect <condition>} statement (no pattern: checked by the caller). */
    static final Pattern EXPECT_CONDITION = Pattern.compile("^(\\s*expect )(.+)$");
    /** #245 r2 C91: entries of an {@code expect and} block that are no single balanced line (listed, must stay empty). */
    static final java.util.Set<String> EXPECT_AND_UNREWRITTEN = new java.util.TreeSet<>();
    static final Pattern EXPECT_CHECK = Pattern.compile("^(\\s*expect )([a-z_][\\w.]*\\(.*\\))$");
    /** The forcing calls an expect makes (a value computed where it is), not checks. */
    static final Pattern FORCING = Pattern.compile("(?:\\w+\\.)?(?:(?:seq|seq_bool|forced|j__seq)\\(|if_then_else\\([^,]+, True, True\\)$"
            + "|choose_data\\([^,]+, True, True, True, True, True\\)$)");

    /** A guard's first line whose condition continues on the next ({@code if <cond...}, {@code } else if <cond...}). */
    static final Pattern GUARD_START = Pattern.compile("^(\\s*(?:\\} else )?if )(.+)$");
    /** Guards over several lines whose else branch, not the then branch, fails: listed (none is rewritten yet). */
    static final java.util.Set<String> GUARDS_ELSE = java.util.concurrent.ConcurrentHashMap.newKeySet();
    /** Expressions over several lines with no conjunct, not a result or an arm: listed. */
    static final java.util.Set<String> SPANS_UNREWRITTEN = java.util.concurrent.ConcurrentHashMap.newKeySet();

    /** {@code line}'s brackets with each matched pair cancelled (string literals and a line comment out). */
    static String unmatched(String line) {
        String code = line.replaceAll("@?\"(?:[^\"\\\\]|\\\\.)*\"", "\"\"");
        int c = code.indexOf("//");
        if (c >= 0) code = code.substring(0, c);
        var st = new StringBuilder();
        for (char ch : code.toCharArray()) {
            int o = "([{".indexOf(ch), x = ")]}".indexOf(ch);
            if (o >= 0) st.append(ch);
            else if (x >= 0) {
                if (st.length() > 0 && st.charAt(st.length() - 1) == "([{".charAt(x)) st.setLength(st.length() - 1);
                else st.append(ch);
            }
        }
        return st.toString();
    }

    /**
     * The last line of the expression starting at {@code k}: {@code k} itself unless the line leaves only parentheses or
     * brackets open, closed by a later line before {@code close} with no line in between opening or closing a block.
     */
    static int expressionEnd(String[] lines, int k, int close) {
        String u = unmatched(lines[k]);
        if (u.isEmpty() || !u.matches("[(\\[]+") || lines[k].strip().startsWith("//")) return k;
        String acc = lines[k];
        for (int e = k + 1; e < close; e++) {
            String ue = unmatched(lines[e]);
            if (ue.contains("{") || ue.contains("}")) return k;
            acc = acc + " " + lines[e].strip();
            String ua = unmatched(acc);
            if (ua.isEmpty()) return e;
            if (!ua.matches("[(\\[]+")) return k;
        }
        return k;
    }

    /** Lines {@code k..last} as one line (the first line's indentation kept, the others stripped). */
    static String joined(String[] lines, int k, int last) {
        var b = new StringBuilder(lines[k].stripTrailing());
        for (int e = k + 1; e <= last; e++) {
            String x = lines[e].strip();
            if (x.isEmpty()) continue;
            boolean tight = b.length() > 0 && "([".indexOf(b.charAt(b.length() - 1)) >= 0 || x.startsWith(")") || x.startsWith("]") || x.startsWith(",");
            b.append(tight ? "" : " ").append(x);
        }
        return b.toString().replace(",)", ")").replace(",]", "]");
    }

    /** {@code lines} with lines {@code k+1..last} emptied (a rewrite of a span writes its one line at {@code k}). */
    static String[] span(String[] lines, int k, int last) {
        String[] copy = lines.clone();
        for (int e = k + 1; e <= last; e++) copy[e] = "";
        return copy;
    }

    /**
     * The operands ([start, end) spans, trimmed) of every chain of {@code op} ({@code &&} or {@code ||}) in {@code s}, at any
     * bracket depth: an operand runs, at its own depth, to the next operator of its chain or of lower precedence, a comma, a
     * brace, an assignment, an arrow or the enclosing bracket. String literals are opaque.
     */
    static List<int[]> operands(String s, String op) {
        char[] m = s.toCharArray();
        boolean in = false;
        for (int i = 0; i < m.length; i++) {
            if (m[i] == '"') in = !in;
            else if (in) m[i] = 'x';
        }
        String t = new String(m);
        String pat = " " + op + " ";
        var stops = op.equals("&&") ? List.of(" && ", " || ") : List.of(" || ");
        var spans = new java.util.LinkedHashMap<String, int[]>();
        for (int p = t.indexOf(pat); p >= 0; p = t.indexOf(pat, p + 1)) {
            int[] left = {operandStart(t, p, stops), p};
            int[] right = {p + pat.length(), operandEnd(t, p + pat.length(), stops)};
            for (int[] x : List.of(left, right)) {
                while (x[0] < x[1] && t.charAt(x[0]) == ' ') x[0]++;
                while (x[1] > x[0] && t.charAt(x[1] - 1) == ' ') x[1]--;
                // #245 C81: an operand that is a when's subject (`a && when e is {`) is not a Bool: its arms follow in the
                // block, and their checks are operands of their own (switching the subject off would be a syntax error).
                if (x[1] > x[0] && t.startsWith("when ", x[0])) continue;
                if (x[1] > x[0]) spans.putIfAbsent(x[0] + ":" + x[1], x);
            }
        }
        return new ArrayList<>(spans.values());
    }

    static final List<String> BOUNDS = List.of(" = ", " -> ", "if ", "else ", " is ");

    private static int operandStart(String t, int p, List<String> stops) {
        int d = 0;
        for (int i = p - 1; i >= 0; i--) {
            char c = t.charAt(i);
            if (")]}".indexOf(c) >= 0) d++;
            else if ("([{".indexOf(c) >= 0) {
                if (d == 0) return i + 1;
                d--;
            } else if (d == 0 && c == ',') return i + 1;
            if (d == 0) {
                for (String x : stops) if (t.startsWith(x, i) && i + x.length() <= p) return i + x.length();
                for (String x : BOUNDS) if (t.startsWith(x, i) && i + x.length() <= p && !(x.equals(" = ") && i > 0 && "=!<>".indexOf(t.charAt(i)) >= 0)) return i + x.length();
            }
        }
        return 0;
    }

    private static int operandEnd(String t, int q, List<String> stops) {
        int d = 0;
        for (int i = q; i < t.length(); i++) {
            char c = t.charAt(i);
            if ("([{".indexOf(c) >= 0) {
                if (d == 0 && c == '{' && i > 0 && t.charAt(i - 1) == ' ') return i;   // an if's or a when's block
                d++;
            } else if (")]}".indexOf(c) >= 0) {
                if (d == 0) return i;
                d--;
            } else if (d == 0 && c == ',') return i;
            if (d == 0) {
                for (String x : stops) if (t.startsWith(x, i)) return i;
                if (t.startsWith(" -> ", i)) return i;
            }
        }
        return t.length();
    }

    static List<SupportMutant> supportMutants(String module, String text) {
        int end = text.indexOf("\n// ---- tests");
        if (end < 0) end = text.length();
        String[] lines = text.split("\n", -1);
        int codeLines = (int) text.substring(0, end).chars().filter(ch -> ch == '\n').count();
        var out = new ArrayList<SupportMutant>();
        var seen = new java.util.HashMap<String, Integer>();
        var sources = new java.util.HashMap<String, String>();
        boolean[] written = {false};
        int[] aliased = {0};   // #245 r3: identical rewrites recorded as aliases (made, though run once)   // a REWRITES entry: written for its line by hand, so made even on an unbalanced line
        java.util.function.BiConsumer<String[], String> add = (copy, label) -> {
            // A line-wise rewrite of a line that is part of a construct over several lines (an unbalanced line) is not a
            // check switched off but a syntax error: listed, not made (ADR-0026 M2's support modules have such lines).
            // A REWRITES entry that does not compile fails the run ("did not compile"), so it needs no such filter.
            for (int k = 0; k < lines.length && !M1_MODULES.contains(module) && !written[0]; k++) {
                if (copy[k].equals(lines[k])) continue;
                // #245 C81: a rewrite keeps the line's unmatched brackets (an `if <cond> {` line keeps its brace, a conjunct
                // of a call over several lines its open parenthesis); one that does not is not made, and must be listed.
                if (!unmatched(lines[k]).equals(unmatched(copy[k]))) {
                    MULTILINE.add(label);
                    return;
                }
                break;
            }
            String source = String.join("\n", copy);
            // #245 r3: a rewrite identical to an earlier one of the module is the same mutation (a guard and the plain
            // condition of one `if`, say): never run twice, recorded as an alias of the first (SAME_SOURCE).
            // Each occurrence of a label is numbered, an alias's too: every id is the one it had before identical rewrites were
            // merged, and two aliases of one label never share a key.
            int n = seen.merge(label, 1, Integer::sum);
            String id = label + (n > 1 ? " #" + n : "");
            String earlier = sources.get(source);
            if (earlier != null) {
                aliased[0]++;
                String prior = SAME_SOURCE.putIfAbsent(id, earlier);   // the same on every enumeration of the module
                if (prior != null && !prior.equals(earlier)) throw new IllegalStateException("an alias id of two rewrites: " + id);
                return;
            }
            sources.put(source, id);
            out.add(new SupportMutant(label.substring(label.indexOf('.') + 1, label.indexOf(':')), id, source));
        };
        Pattern header = Pattern.compile("^(?:pub )?fn (\\w+)\\(");
        // M2's modules also bind a conjunction (let shape = a && b) and match lists ([] -> ok && ..., [x, ..rest] -> ...): the
        // binding or the pattern is kept (M1's modules keep the pattern they were reviewed with).
        Pattern arm = M1_MODULES.contains(module) ? Pattern.compile("^(\\s*)(if |[A-Z]\\w*(?:\\(.*?\\))? -> |_ -> )?(.*?)( \\{)?(,?)$")
                : Pattern.compile("^(\\s*)(if |let \\w+ = |\\[[^\\]]*\\] -> |[A-Z]\\w*(?:\\(.*?\\))? -> |_ -> )?(.*?)( \\{)?(,?)$");
        for (int i = 0; i < codeLines; i++) {
            Matcher h = header.matcher(lines[i]);
            if (!h.find()) continue;
            String fn = h.group(1);
            // The signature may span lines: the body opens at the first line ending with "{" from here.
            int open = i;
            while (!lines[open].stripTrailing().endsWith("{")) open++;
            String signature = String.join(" ", java.util.Arrays.copyOfRange(lines, i, open + 1));
            int close = open, depth = 0;
            for (int k = open; k < lines.length; k++) {
                depth += count(lines[k], '{') - count(lines[k], '}');
                if (depth == 0) { close = k; break; }
            }
            String label = module + "." + fn + ": ";
            for (String[] r : REWRITES) {
                if (!r[0].equals(module) || !r[1].equals(fn)) continue;
                int at = -1;
                for (int k = open; k <= close; k++) {
                    if (lines[k].contains(r[2])) {
                        assertEquals(-1, at, label + r[2] + " twice");
                        at = k;
                    }
                }
                assertTrue(at >= 0, label + "no " + r[2]);
                String[] copy = lines.clone();
                copy[at] = lines[at].replace(r[2], r[3]);
                written[0] = true;
                add.accept(copy, label + r[2] + " -> " + r[3]);
                written[0] = false;
            }
            if (module.equals("payout") && fn.equals("paid")) {
                int at = -1;
                for (int k = open; k <= close; k++) if (lines[k].contains(OWED)) at = k;
                assertTrue(at >= 0, "payout.paid: no " + OWED);
                int stop = at, d = 0;
                for (int k = at; k <= close; k++) {
                    d += count(lines[k], '(') - count(lines[k], ')');
                    if (d == 0) { stop = k; break; }
                }
                String[] copy = lines.clone();
                copy[at] = lines[at].substring(0, lines[at].indexOf(OWED)) + "let owed = p.lovelace";
                for (int k = at + 1; k <= stop; k++) copy[k] = "";
                add.accept(copy, label + "owed = the sum of the key's payouts -> this payout");
            }
            // Refusal guards, in every function (#234 review C12): an `if <cond> {` (or `} else if`) whose branch is a fail:
            // each `||` operand of the condition as False; an `if <cond> {` whose else branch is the fail: the condition as
            // True (as_key, as_hash).
            for (int k = open + 1; k < close; k++) {
                // #245 r2 C91 (M2's modules; M1's keep the patterns they were reviewed with): Boolean expects in a function of
                // any result type. An `expect and {` block's entries, each as True (reads.foreign_state's instance length,
                // constructor and field count); an `expect <condition>` that is no pattern and no call (reads.holds_instance's
                // and auth.authorized's `tag == 0 || tag == 1`), the condition as True, and each && operand as True.
                if (!M1_MODULES.contains(module) && lines[k].strip().equals("expect and {")) {
                    int ad = 1, j = k + 1;
                    for (; j < close && ad > 0; j++) {
                        String sj = lines[j].strip();
                        if (ad == 1 && sj.endsWith(",") && unmatched(sj).isEmpty()) {
                            String[] copy = lines.clone();
                            copy[j] = lines[j].substring(0, lines[j].indexOf(sj)) + "True,";
                            add.accept(copy, label + sj.substring(0, sj.length() - 1));
                        } else if (ad == 1 && !sj.equals("}") && !sj.isEmpty()) {
                            EXPECT_AND_UNREWRITTEN.add(label + sj);
                        }
                        ad += count(lines[j], '{') - count(lines[j], '}');
                    }
                    k = j - 1;
                    continue;
                }
                Matcher bx = EXPECT_CONDITION.matcher(lines[k]);
                if (!M1_MODULES.contains(module) && bx.matches() && unmatched(bx.group(2)).isEmpty() && !EXPECT_CHECK.matcher(lines[k]).matches()
                        && !bx.group(2).replace("==", "").replace("!=", "").replace("<=", "").replace(">=", "").contains("=")) {
                    String cond = bx.group(2);
                    String[] copy = lines.clone();
                    copy[k] = bx.group(1) + "True";
                    add.accept(copy, label + "expect " + cond);
                    var ands = operands(cond, "&&");
                    if (ands.size() > 1) {
                        for (int[] op : ands) {
                            String[] c2 = lines.clone();
                            c2[k] = bx.group(1) + cond.substring(0, op[0]) + "True" + cond.substring(op[1]);
                            add.accept(c2, label + "expect " + cond.substring(op[0], op[1]));
                        }
                    }
                    continue;
                }
                // #245 C81: an `expect <check>(...)` statement (value's expect valid(v), address's expect credential_ok(pay)):
                // the check as True. The forcing statements (seq, seq_bool, forced, if_then_else, choose_data) are not checks.
                Matcher ex = EXPECT_CHECK.matcher(lines[k]);
                if (ex.matches() && unmatched(ex.group(2)).isEmpty() && !FORCING.matcher(ex.group(2)).lookingAt()) {
                    String[] copy = lines.clone();
                    copy[k] = ex.group(1) + "True";
                    add.accept(copy, label + "expect " + ex.group(2));
                    continue;
                }
                Matcher g = GUARD.matcher(lines[k]);
                if (!g.matches()) {
                    // #245 C81: a guard whose condition runs over several lines (to the line ending in " {" that closes its
                    // brackets): each || operand at its top level as False, as one rewrite of the lines it spans.
                    Matcher gs = GUARD_START.matcher(lines[k]);
                    String head = lines[k].replaceFirst("^\\s*\\} else ", "");
                    if (!gs.matches() || !unmatched(head).matches("[(\\[]+")) continue;
                    int e = k;
                    String joined = lines[k];
                    while (e + 1 < close && !(joined.endsWith(" {") && unmatched(joined.replaceFirst("^\\s*\\} else ", "")).equals("{"))) {
                        e++;
                        joined = joined + " " + lines[e].strip();
                    }
                    Matcher gj = GUARD.matcher(joined);
                    if (gj.matches() && !lines[e + 1].strip().startsWith("fail")) {
                        // Its else branch fails: the condition as True.
                        boolean made = false;
                        int dd = 1;
                        for (int j = e + 1; j < close; j++) {
                            String sj = lines[j].strip();
                            if (dd == 1 && sj.equals("} else {")) {
                                if (lines[j + 1].strip().startsWith("fail")) {
                                    String[] copy = span(lines, k, e);
                                    copy[k] = gj.group(1) + "True" + gj.group(3);
                                    written[0] = true;
                                    add.accept(copy, label + "guard " + gj.group(2));
                                    written[0] = false;
                                    made = true;
                                }
                                break;
                            }
                            dd += count(lines[j], '{') - count(lines[j], '}');
                            if (dd <= 0) break;
                        }
                        if (!made) {
                            // A Boolean if over several lines (no fail): its condition's operands, each switched off the way
                            // that weakens it: an || operand as False when the then branch is False (only_burns_reserved),
                            // else an && operand as True (by_action's input selection).
                            boolean thenFalse = lines[e + 1].strip().equals("False");
                            String jc = gj.group(2);
                            var ops = operands(jc, thenFalse ? "||" : "&&");
                            for (int[] op : ops) {
                                String[] copy = span(lines, k, e);
                                copy[k] = gj.group(1) + jc.substring(0, op[0]) + (thenFalse ? "False" : "True") + jc.substring(op[1]) + gj.group(3);
                                written[0] = true;
                                add.accept(copy, label + jc.substring(op[0], op[1]));
                                written[0] = false;
                            }
                            if (ops.isEmpty()) GUARDS_ELSE.add(label + "guard " + jc);
                        }
                        k = e;
                        continue;
                    }
                    if (!gj.matches()) {
                        GUARDS_ELSE.add(label + "guard " + joined.strip());
                        k = e;
                        continue;
                    }
                    String jc = gj.group(2);
                    for (int[] op : operands(jc, "||")) {
                        String[] copy = span(lines, k, e);
                        copy[k] = gj.group(1) + jc.substring(0, op[0]) + "False" + jc.substring(op[1]) + gj.group(3);
                        written[0] = true;
                        add.accept(copy, label + "guard " + jc.substring(op[0], op[1]));
                        written[0] = false;
                    }
                    k = e;
                    continue;
                }
                String cond = g.group(2);
                if (lines[k + 1].strip().startsWith("fail")) {
                    String[] ops = cond.split(" \\|\\| ");
                    if (java.util.Arrays.stream(ops).anyMatch(x -> !unmatched(x).isEmpty())) {
                        // #245 C81: an || inside brackets (fold_policies' guard): each operand of each chain, at its depth.
                        for (int[] op : operands(cond, "||")) {
                            String[] copy = lines.clone();
                            copy[k] = g.group(1) + cond.substring(0, op[0]) + "False" + cond.substring(op[1]) + g.group(3);
                            add.accept(copy, label + "guard " + cond.substring(op[0], op[1]));
                        }
                        continue;
                    }
                    for (int o = 0; o < ops.length; o++) {
                        String[] parts = ops.clone();
                        parts[o] = "False";
                        String[] copy = lines.clone();
                        copy[k] = g.group(1) + String.join(" || ", parts) + g.group(3);
                        add.accept(copy, label + "guard " + ops[o]);
                    }
                    continue;
                }
                int d = 1;
                for (int j = k + 1; j < close; j++) {
                    String st = lines[j].strip();
                    if (d == 1 && st.equals("} else {")) {
                        if (lines[j + 1].strip().startsWith("fail")) {
                            String[] copy = lines.clone();
                            copy[k] = g.group(1) + "True" + g.group(3);
                            add.accept(copy, label + "guard " + cond);
                            // #245 r2 C91 (M2's modules): each && operand of the condition as True too, so that each
                            // protection is a mutant of its own (effects.lifecycle_token_of's `ok && entries == 1`).
                            var ands = operands(cond, "&&");
                            if (!M1_MODULES.contains(module) && ands.size() > 1) {
                                for (int[] op : ands) {
                                    String[] c2 = lines.clone();
                                    c2[k] = g.group(1) + cond.substring(0, op[0]) + "True" + cond.substring(op[1]) + g.group(3);
                                    add.accept(c2, label + "guard " + cond.substring(op[0], op[1]));
                                }
                            }
                        }
                        break;
                    }
                    d += count(lines[j], '{') - count(lines[j], '}');
                    if (d <= 0) break;
                }
            }
            // #245 C81: a function returning a tuple with a Bool (made_all's (Int, Bool)) has its Boolean accumulators'
            // conjuncts rewritten too (only those: its results are not Bool).
            boolean tupleFn = signature.matches(".*\\)\\s*->\\s*\\(.*\\bBool\\b.*\\)\\s*\\{\\s*$");
            if (!signature.matches(".*\\)\\s*->\\s*Bool\\s*\\{\\s*$") && !tupleFn) {
                // #245 r2 C91 (M2's modules): a function of another result type still accumulates Boolean checks in a fold
                // (effects.lifecycle_token_of's `(e + 1, n, good && <quantity> == 1)`): each && operand of a tuple line
                // as True, but the accumulator itself (a bare name: a reset, no check).
                if (!M1_MODULES.contains(module)) {
                    for (int k = open + 1; k < close; k++) {
                        String st = lines[k].strip();
                        if (!(st.startsWith("(") && (st.endsWith(")") || st.endsWith("),")) && unmatched(st).isEmpty())) continue;
                        for (int[] op : operands(lines[k], "&&")) {
                            String operand = lines[k].substring(op[0], op[1]);
                            if (operand.matches("\\(?\\w+")) continue;
                            String[] copy = lines.clone();
                            copy[k] = lines[k].substring(0, op[0]) + "True" + lines[k].substring(op[1]);
                            add.accept(copy, label + operand);
                        }
                    }
                }
                i = close;
                continue;
            }
            int mutantsBefore = out.size(), aliasedBefore = aliased[0];
            int branchMade = 0;   // #245 r3 C103: branch-result mutants of this function (they replace none of the others)
            var body = new ArrayList<Integer>();
            for (int k = open + 1; k < close; k++) if (!lines[k].isBlank() && !lines[k].strip().startsWith("//")) body.add(k);
            int andDepth = -1, d = 0;
            boolean branchy = false;
            for (int k = open + 1; k < close; k++) {
                // #245 C81: an expression over several lines (a line leaving a parenthesis or bracket open, closed on a later
                // line, with no block opened or closed in between) is read as one line, and rewritten as one.
                Matcher gsk = GUARD_START.matcher(lines[k]);
                if (gsk.matches() && unmatched(lines[k].replaceFirst("^\\s*\\} else ", "")).matches("[(\\[]+")) {
                    // An if whose condition runs over several lines: the guard pass rewrites it; its block is read here.
                    d += count(lines[k], '{') - count(lines[k], '}');
                    continue;
                }
                int last = expressionEnd(lines, k, close);
                String l = last == k ? lines[k] : joined(lines, k, last), st = l.strip();
                if (last > k) {
                    int beforeSpan = d;
                    if (!tupleFn && andDepth >= 0 && beforeSpan == andDepth && st.endsWith(",")) {
                        // An entry of an `and { }` over several lines: the entry as True.
                        String[] copy = span(lines, k, last);
                        copy[k] = l.substring(0, l.indexOf(st)) + "True,";
                        written[0] = true;
                        add.accept(copy, label + st.substring(0, st.length() - 1));
                        written[0] = false;
                    }
                    for (int[] op : operands(l, "&&")) {
                        String[] copy = span(lines, k, last);
                        copy[k] = l.substring(0, op[0]) + "True" + l.substring(op[1]);
                        written[0] = true;
                        add.accept(copy, label + l.substring(op[0], op[1]));
                        written[0] = false;
                    }
                    d += count(l, '{') - count(l, '}');
                    if (!tupleFn && andDepth < 0 && d == 0 && last == body.get(body.size() - 1) && !st.startsWith("let ") && !st.startsWith("expect ")
                            && operands(l, "&&").isEmpty() && !st.startsWith("}")) {
                        // The body's result over several lines, with no conjunct: the whole result.
                        String[] copy = span(lines, k, last);
                        copy[k] = l.substring(0, l.indexOf(st)) + "True";
                        written[0] = true;
                        add.accept(copy, label + st);
                        written[0] = false;
                    } else if (lines[k - 1].strip().equals("expect") && !FORCING.matcher(st).lookingAt()) {
                        // The formatter's `expect` on a line of its own, the check below it.
                        String[] copy = span(lines, k, last);
                        copy[k] = l.substring(0, l.indexOf(st)) + "True";
                        written[0] = true;
                        add.accept(copy, label + "expect " + st);
                        written[0] = false;
                    } else if (EXPECT_CHECK.matcher(l).matches() && !FORCING.matcher(EXPECT_CHECK.matcher(l).replaceFirst("$2")).lookingAt()) {
                        // An expect of a check over several lines (is_tag's choose_data(..., False, ..., True)): as True.
                        Matcher ex = EXPECT_CHECK.matcher(l);
                        ex.matches();
                        String[] copy = span(lines, k, last);
                        copy[k] = ex.group(1) + "True";
                        written[0] = true;
                        add.accept(copy, label + "expect " + ex.group(2));
                        written[0] = false;
                    } else if (!tupleFn && operands(l, "&&").isEmpty() && !(andDepth >= 0 && beforeSpan == andDepth && st.endsWith(","))) {
                        Matcher m = arm.matcher(l);
                        if (m.matches() && m.group(2) != null && m.group(2).endsWith("-> ") && !m.group(2).startsWith("_") && m.group(5).isEmpty()
                                && m.group(4) == null) {
                            String[] copy = span(lines, k, last);
                            copy[k] = m.group(1) + m.group(2) + "True";
                            written[0] = true;
                            add.accept(copy, label + m.group(3));
                            written[0] = false;
                        } else {
                            SPANS_UNREWRITTEN.add(label + st);
                        }
                    }
                    k = last;
                    continue;
                }
                if (tupleFn) {
                    // A tuple-returning helper: only conjunct lines, each operand as True.
                    d += count(l, '{') - count(l, '}');
                    if (st.startsWith("//")) continue;
                    Matcher m = arm.matcher(l);
                    if (m.matches() && m.group(3).contains(" && ")) {
                        for (int[] op : operands(l, "&&")) {
                            String[] copy = lines.clone();
                            copy[k] = l.substring(0, op[0]) + "True" + l.substring(op[1]);
                            add.accept(copy, label + l.substring(op[0], op[1]));
                        }
                    }
                    continue;
                }
                int before = d;
                d += count(l, '{') - count(l, '}');
                if (st.isEmpty() || st.startsWith("//")) continue;
                if (st.equals("and {")) { andDepth = d; continue; }
                if (andDepth >= 0 && d < andDepth) { andDepth = -1; continue; }
                String indent = l.substring(0, l.indexOf(st));
                if (andDepth >= 0 && before == andDepth) {
                    if (st.endsWith(",") && count(st, '{') == count(st, '}') && count(st, '(') == count(st, ')')) {
                        String[] copy = lines.clone();
                        copy[k] = indent + "True,";
                        add.accept(copy, label + st.substring(0, st.length() - 1));
                        continue;
                    }
                    if (st.startsWith("if ") && st.endsWith("{")) { branchy = true; continue; }
                }
                if (andDepth >= 0 && branchy && before == andDepth + 1 && !st.startsWith("}")) {
                    String[] copy = lines.clone();
                    copy[k] = indent + "True";
                    add.accept(copy, label + st);
                    continue;
                }
                if (st.startsWith("}")) {
                    if (d <= andDepth) branchy = false;
                    continue;
                }
                if (st.matches("[)\\]},]+")) continue;   // the end of a call or a list over several lines
                // #245 r3 C103 (M2's modules): a Boolean result standing alone in an if/else branch (the line after the
                // branch's `{`, the line before its `}`), other than the body's last line: as True, each its own mutant
                // (same_credential_data's `ta == tb`, same_stake's `tb == 1`).
                if (!M1_MODULES.contains(module) && before > 0 && k != body.get(body.size() - 1) && branchResult(lines, k, close)
                        && !boolResult(text, lines, open, k, st)) {
                    BRANCH_NOT_MADE.add(label + st);
                } else if (!M1_MODULES.contains(module) && before > 0 && k != body.get(body.size() - 1) && branchResult(lines, k, close)) {
                    // In addition to the line's other mutants (each && operand, below), never instead of them.
                    String[] copy = lines.clone();
                    copy[k] = indent + "True";
                    int had = out.size();
                    add.accept(copy, label + st);
                    branchMade += out.size() - had;
                    BRANCH_RESULTS.add(label + st);
                }
                Matcher m = arm.matcher(l);
                if (!m.matches()) continue;
                String prefix = m.group(2) == null ? "" : m.group(2), core = m.group(3), suffix = m.group(4) == null ? "" : m.group(4);
                String comma = m.group(5);
                if (core.equals("False") || core.equals("True") || core.isEmpty() || core.equals("{")) continue;   // "{": a block arm, its checks rewritten inside
                if (core.contains(" && ") && java.util.Arrays.stream(core.split(" && ")).anyMatch(x -> !unmatched(x).isEmpty())) {
                    // #245 C81: an && inside brackets (tokens_ok's !(own && reserved(n))): each operand of each chain.
                    for (int[] op : operands(l, "&&")) {
                        String[] copy = lines.clone();
                        copy[k] = l.substring(0, op[0]) + "True" + l.substring(op[1]);
                        add.accept(copy, label + l.substring(op[0], op[1]));
                    }
                } else if (core.contains(" && ")) {
                    String[] ops = core.split(" && ");
                    for (int o = 0; o < ops.length; o++) {
                        // #245 C81: a when's subject (`let by_own = any && when e is {`) is not a Bool operand: its arms
                        // follow in the block, each rewritten on its own line.
                        if (ops[o].startsWith("when ")) continue;
                        String[] parts = ops.clone();
                        parts[o] = "True";
                        String[] copy = lines.clone();
                        copy[k] = m.group(1) + prefix + String.join(" && ", parts) + suffix + comma;
                        add.accept(copy, label + ops[o]);
                    }
                } else if (prefix.equals("if ") && core.contains(" == ")) {
                    String[] copy = lines.clone();
                    copy[k] = m.group(1) + prefix + "True" + suffix + comma;
                    add.accept(copy, label + core);
                } else if (prefix.endsWith("-> ") && !prefix.startsWith("_")) {
                    String[] copy = lines.clone();
                    copy[k] = m.group(1) + prefix + "True" + suffix + comma;
                    add.accept(copy, label + core);
                } else if (andDepth < 0 && before == 0 && k == body.get(body.size() - 1) && !st.startsWith("let ") && !st.startsWith("expect ")) {
                    // The body's result: its only line, or its last one after the lets.
                    String[] copy = lines.clone();
                    copy[k] = indent + "True";
                    add.accept(copy, label + st);
                }
            }
            // The whole body only when no line of it was made (an alias was made: it is run as its first).
            if (out.size() - branchMade == mutantsBefore && aliased[0] == aliasedBefore && !tupleFn) {
                // A one-expression body over several lines (is_state_address): the whole body.
                String[] copy = lines.clone();
                String all = String.join(" ", body.stream().map(x -> lines[x].strip()).toList());
                for (int k = open + 1; k < close; k++) copy[k] = "";
                copy[open + 1] = "  True";
                written[0] = true;   // #245 C81: the whole body replaced: no line-wise structure to keep
                add.accept(copy, label + all);
                written[0] = false;
            }
            i = close;
        }
        return out;
    }

    /** #245 r3: support mutants whose rewritten source equals an earlier mutant's of the module: alias -> the mutant run. */
    static final Map<String, String> SAME_SOURCE = new java.util.concurrent.ConcurrentHashMap<>();

    /** #245 r3 C103: the Boolean branch results made a mutant of their own (reported, and pinned by the inventory test). */
    static final java.util.Set<String> BRANCH_RESULTS = java.util.concurrent.ConcurrentHashMap.newKeySet();

    /**
     * #245 r3 C103: whether line {@code k} is a branch's whole result: the nearest code line above opens an if/else branch
     * ({@code if <c> {}, {@code } else if <c> {}, {@code } else {}; not a {@code let x = if}), the nearest below closes it,
     * and the line is one balanced expression that is no literal, fail, binding or block.
     */
    /**
     * #245 r3 C103, r4 C114: branch results not made (not a Bool: each has a disposition in {@link #BRANCH_NOT_MADE_WHY}).
     */
    static final java.util.Set<String> BRANCH_NOT_MADE = java.util.concurrent.ConcurrentHashMap.newKeySet();

    /**
     * #245 r4 C114: every branch result not made, with why: none is a Bool, so none decides a check (a True there would not
     * compile). The generation's test requires this map to equal {@link #BRANCH_NOT_MADE}: a new result not made (an
     * unknown call, a name not typed here) fails until it is made or given a disposition.
     */
    static final Map<String, String> BRANCH_NOT_MADE_WHY = Map.of(
            "effects.mint_matches: declared", "a Value (joust/value), the else branch of `let expected = if destroy`: the expected mint, not a check",
            "effects.deposits_made: n", "an Int, the fold counting the claims by `by` (its else branch): compared afterwards by `mine == made`, a mutant of its own",
            "effects.deposits_made: n + 1", "an Int, the same fold's count of a claim by `by`: compared afterwards by `mine == made`, a mutant of its own");

    /**
     * #245 r4 C114: the Aiken standard library's functions (by their import alias) that return a Bool. A qualified call of
     * another of its functions is no Bool result here (it is recorded as not made, and needs a disposition).
     */
    static final java.util.Set<String> STDLIB_BOOL = java.util.Set.of("list.is_empty", "list.any", "list.all", "list.has",
            "pairs.has_key", "dict.has_key", "bytearray.is_empty", "option.is_some", "option.is_none", "interval.contains",
            "interval.is_entirely_after", "interval.is_entirely_before", "interval.is_empty", "builtin.null_list",
            "builtin.read_bit", "builtin.equals_integer", "builtin.equals_bytearray", "builtin.equals_data",
            "builtin.equals_string", "builtin.less_than_integer", "builtin.less_than_equals_integer", "builtin.less_than_bytearray",
            "builtin.less_than_equals_bytearray", "builtin.verify_ed25519_signature", "builtin.verify_ecdsa_secp256k1_signature",
            "builtin.verify_schnorr_secp256k1_signature");

    /**
     * #245 r3 C103, r4 C114: whether a branch result is a Bool (so it decides a check): a comparison at its top level; one
     * call (negated or not) of a function declared {@code -> Bool}, of this module, of another support module by its
     * import alias ({@code use joust/instance}, {@code as x}), or of the standard library ({@link #STDLIB_BOOL}); or a name
     * typed Bool in its function (a parameter {@code name: Bool}, or a fold's accumulator whose initial value is True or
     * False: {@code True, fn(i, acc)}). {@code lines[open]} opens the function, {@code k} is the result's line.
     */
    static boolean boolResult(String module, String[] lines, int open, int k, String st) {
        for (String op : List.of(" == ", " != ", " <= ", " >= ", " < ", " > ")) {
            int at = st.indexOf(op);
            if (at > 0 && unmatched(st.substring(0, at)).isEmpty()) return true;
        }
        String core = st.startsWith("!") ? st.substring(1) : st;
        Matcher call = Pattern.compile("^(?:(\\w+)\\.)?(\\w+)(\\(.*\\))$").matcher(core);
        if (call.matches() && oneGroup(call.group(3))) {
            if (call.group(1) == null) {
                return Pattern.compile("(?m)^(?:pub )?fn " + call.group(2) + "\\([^{]*\\)\\s*->\\s*Bool\\s*\\{").matcher(module).find();
            }
            String alias = call.group(1), fn = call.group(2);
            Matcher use = Pattern.compile("(?m)^use joust/(\\w+)(?:\\.\\{[^}]*\\})?(?: as (\\w+))?\\s*$").matcher(module);
            while (use.find()) {
                String as = use.group(2) == null ? use.group(1) : use.group(2);
                if (!as.equals(alias)) continue;
                String other = supportModuleTexts().get(use.group(1));
                return other != null && Pattern.compile("(?m)^pub fn " + fn + "\\([^{]*\\)\\s*->\\s*Bool\\s*\\{").matcher(other).find();
            }
            return STDLIB_BOOL.contains(alias + "." + fn);
        }
        if (core.matches("\\w+")) {
            String scope = String.join("\n", java.util.Arrays.asList(lines).subList(open, k));
            return Pattern.compile("[(,]\\s*" + core + ": Bool\\b").matcher(scope).find()
                    || Pattern.compile("\\b(?:True|False),\\s*fn\\(\\w+, " + core + "\\)").matcher(scope).find();
        }
        return false;
    }

    /** Whether {@code s} (starting with an open parenthesis) is one balanced group, closed at its last character. */
    static boolean oneGroup(String s) {
        int d = 0;
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c == '(' || c == '[' || c == '{') d++;
            else if (c == ')' || c == ']' || c == '}') d--;
            if (d == 0 && i < s.length() - 1) return false;
        }
        return d == 0;
    }

    static boolean branchResult(String[] lines, int k, int close) {
        String st = lines[k].strip();
        if (st.isEmpty() || st.equals("True") || st.equals("False") || st.endsWith("{") || st.endsWith(",") || !unmatched(st).isEmpty()) return false;
        if (st.matches("^(fail|let|expect|when|if|trace|todo|and|or)\\b.*") || st.startsWith("//") || st.startsWith("}")) return false;
        int p = k - 1;
        while (p > 0 && (lines[p].isBlank() || lines[p].strip().startsWith("//"))) p--;
        String prev = lines[p].strip();
        boolean opens = (prev.startsWith("if ") || prev.startsWith("} else")) && prev.endsWith("{");
        if (!opens) return false;
        int n = k + 1;
        while (n < close && (lines[n].isBlank() || lines[n].strip().startsWith("//"))) n++;
        return n <= close && lines[n].strip().startsWith("}");
    }

    static int count(String s, char c) {
        return (int) s.chars().filter(x -> x == c).count();
    }

    /**
     * #245 C81: the settlement's checks that hold by construction on a contract, never made (every call of the contract's
     * j__settle passes literals that make the check's shortcut True, or never reaches the branch): {@code <id>: why}.
     */
    static final java.util.Set<String> SETTLE_DEAD = java.util.concurrent.ConcurrentHashMap.newKeySet();
    /** A forced settlement check: {@code let <name> = <expr>}, then {@code expect j__bool(<name>)}. */
    static final Pattern SETTLE_LET = Pattern.compile("^(  let ([a-z_]+) = )(.+)$");

    /**
     * #245 C81: the checks of {@code fn j__settle} (the asset path's settlement, which each spend arm calls as one conjunct,
     * {@code settle:...}), each switched off where it is computed: {@code let <check> = True}, its id {@code <C> spend
     * settle:<check>}. {@code value_ok} is mutated per branch ({@code if destroy}: the value and the burn, each operand;
     * else the continuing output). Every forced binding of the function is one of these or fails the enumeration. A check
     * whose shortcut operand ({@code payouts == []}, {@code !accepts}, {@code !mints}, {@code destroy}, {@code receiving}) is
     * True on every call of the contract, as the calls' literal arguments show, or a branch no call takes, holds by
     * construction: not made, listed in {@link #SETTLE_DEAD} with the calls' literals.
     */
    static List<Mutant> settleMutants(String c, String file, String text) {
        var out = new ArrayList<Mutant>();
        int def = text.indexOf("\nfn j__settle(");
        if (def < 0) {
            assertFalse(text.contains("j__settle("), c + ": j__settle called but not defined");
            return out;
        }
        int sigEnd = text.indexOf(") -> Bool {", def);
        var params = new ArrayList<String>();
        for (String p : text.substring(text.indexOf('(', def) + 1, sigEnd).split(",")) {
            if (!p.isBlank()) params.add(p.strip().split(":")[0].strip());
        }
        // Every call's arguments, by parameter.
        var calls = new ArrayList<Map<String, String>>();
        for (int at = text.indexOf("j__settle("); at >= 0; at = text.indexOf("j__settle(", at + 1)) {
            if (at == def + 4) continue;   // the definition
            int open = at + "j__settle".length(), depth = 0, start = open + 1;
            var args = new ArrayList<String>();
            for (int i = open; i < text.length(); i++) {
                char ch = text.charAt(i);
                if ("([{".indexOf(ch) >= 0) depth++;
                else if (")]}".indexOf(ch) >= 0 && --depth == 0) {
                    args.add(text.substring(start, i).strip());
                    break;
                } else if (ch == ',' && depth == 1) {
                    args.add(text.substring(start, i).strip());
                    start = i + 1;
                }
            }
            if (!args.isEmpty() && args.get(args.size() - 1).isEmpty()) args.remove(args.size() - 1);
            assertEquals(params.size(), args.size(), c + ": a j__settle call's arguments " + args + " for " + params);
            var m = new LinkedHashMap<String, String>();
            for (int k = 0; k < params.size(); k++) m.put(params.get(k), args.get(k));
            calls.add(m);
        }
        assertFalse(calls.isEmpty(), c + ": j__settle is never called");
        String[] lines = text.split("\n", -1);
        int first = (int) text.substring(0, def + 1).chars().filter(ch -> ch == '\n').count();
        int last = first;
        while (!lines[last].equals("}")) last++;
        var forced = new java.util.LinkedHashSet<String>();
        for (int i = first; i < last; i++) {
            Matcher x = Pattern.compile("^  expect j__bool\\(([a-z_]+)\\)$").matcher(lines[i]);
            if (x.matches()) forced.add(x.group(1));
        }
        // The settlement's result: and { <check>, ... } (traced: debug.check(<check>, @"settle: <name>")), its last lines.
        var checks = new java.util.LinkedHashSet<String>();
        int conj = last - 1;
        while (!lines[conj].equals("  and {")) conj--;
        assertEquals("  }", lines[last - 1], c + ": the settlement ends with its conjunction");
        for (int i = conj + 1; i < last - 1; i++) {
            Matcher x = Pattern.compile("^    (?:debug\\.check\\()?([a-z_]+)(?:, @\"settle: ([A-Za-z]+)\"\\))?,$").matcher(lines[i]);
            assertTrue(x.matches(), c + ": a settlement conjunct of another shape: " + lines[i]);
            if (x.group(2) != null) assertEquals(camel(x.group(1)), x.group(2), c + ": the traced name");
            checks.add(x.group(1));
        }
        assertTrue(checks.containsAll(forced), c + ": a forced binding " + forced + " outside the conjunction " + checks);
        var made = new java.util.HashSet<String>();
        for (int i = first; i < last; i++) {
            Matcher l = SETTLE_LET.matcher(lines[i]);
            if (!l.matches() || !checks.contains(l.group(2))) continue;
            String name = l.group(2), check = camel(name), expr = l.group(3);
            made.add(name);
            String id = c + " spend settle:" + check;
            if (name.equals("value_ok")) {
                // if destroy { <value> && <burn ...> } else { <continues> }, the burn over several lines.
                assertEquals("if destroy {", expr, id + ": the shape");
                int elseAt = i + 1;
                while (!lines[elseAt].equals("  } else {")) elseAt++;
                assertEquals("  }", lines[elseAt + 2], id + ": the continuing branch is one line");
                String destroyText = String.join("\n", Arrays.copyOfRange(lines, i + 1, elseAt));
                int and = destroyText.indexOf(" && ");
                assertTrue(and > 0 && destroyText.indexOf(" && ", and + 1) < 0, id + ": the destroy branch is two operands");
                String ind = "    ";
                boolean destroys = calls.stream().anyMatch(m -> !m.get("destroy").equals("False"));
                boolean continues = calls.stream().anyMatch(m -> !m.get("destroy").equals("True"));
                String[] variants = {
                        ind + "True && " + destroyText.substring(and + 4),
                        destroyText.substring(0, and) + " && True"};
                String[] ids = {id + ":destroyValue", id + ":destroyBurn"};
                for (int v = 0; v < 2; v++) {
                    if (!destroys) {
                        SETTLE_DEAD.add(ids[v] + ": no call destroys (destroy " + calls.stream().map(m -> m.get("destroy")).distinct().toList() + ")");
                        continue;
                    }
                    var copy = new ArrayList<String>(Arrays.asList(lines).subList(0, i + 1));
                    copy.add(variants[v]);
                    copy.addAll(Arrays.asList(lines).subList(elseAt, lines.length));
                    out.add(new Mutant(Kind.CONJUNCT, ids[v], file, String.join("\n", copy), List.of(c),
                            v == 0 ? destroyText.substring(0, and).strip() : destroyText.substring(and + 4).strip()));
                }
                if (!continues) SETTLE_DEAD.add(id + ":continue: every call destroys");
                else out.add(new Mutant(Kind.CONJUNCT, id + ":continue", file, replaceLine(lines, elseAt + 1, ind + "True"), List.of(c),
                        lines[elseAt + 1].strip()));
                continue;
            }
            assertTrue(balanced(expr), id + ": a check on one line: " + expr);
            // A shortcut operand True on every call: the check holds by construction there.
            var shortcuts = new ArrayList<String>();
            for (int[] op : operands(expr, "||")) {
                String o = expr.substring(op[0], op[1]);
                if (o.matches("!?[a-z_]+|[a-z_]+ == \\[\\]")) shortcuts.add(o);
            }
            String always = null;
            for (var m : calls) {
                String hit = null;
                for (String o : shortcuts) {
                    String p = o.replaceAll("^!| == \\[\\]$", "");
                    String a = m.get(p);
                    assertNotNull(a, id + ": the shortcut " + o + " names no parameter");
                    if (o.startsWith("!") ? a.equals("False") : o.endsWith("== []") ? a.equals("[]") : a.equals("True")) hit = o + " (" + p + " = " + a + ")";
                }
                if (hit == null) {
                    always = null;
                    break;
                }
                always = always == null ? hit : always;
            }
            if (always != null) {
                SETTLE_DEAD.add(id + ": True by construction on every call of " + calls.size() + " (e.g. " + always + "): " + expr);
                continue;
            }
            out.add(new Mutant(Kind.CONJUNCT, id, file, replaceLine(lines, i, l.group(1) + "True"), List.of(c), expr));
        }
        assertEquals(checks, made, c + ": every conjunct of j__settle is a settlement check this enumeration knows");
        return out;
    }

    /** {@code value_ok} as {@code valueOk}. */
    static String camel(String snake) {
        var b = new StringBuilder();
        boolean up = false;
        for (char ch : snake.toCharArray()) {
            if (ch == '_') up = true;
            else {
                b.append(up ? Character.toUpperCase(ch) : ch);
                up = false;
            }
        }
        return b.toString();
    }

    static String replaceLine(String[] lines, int i, String with) {
        String[] copy = lines.clone();
        copy[i] = with;
        return String.join("\n", copy);
    }

    /** The index of the brace closing the one at {@code open}. */
    static int matching(String text, int open) {
        int depth = 0;
        for (int i = open; i < text.length(); i++) {
            char ch = text.charAt(i);
            if (ch == '{') depth++;
            else if (ch == '}' && --depth == 0) return i;
        }
        throw new IllegalStateException("unbalanced braces");
    }

    // ------------------------------------------------------------------ building

    /** Builds {@code m} in a fresh copy of the project; returns each affected contract's mutant script (CBOR hex). */
    static Map<String, String> build(AikenCompiler cc, Mutant m) throws IOException {
        Path dir = Files.createTempDirectory("joust-aiken-mutant-").resolve("project");
        AikenParityTest.copyProject(PROJECT, dir);
        // Only the validators the mutant can change are built.
        try (Stream<Path> s = Files.list(dir.resolve("validators"))) {
            for (Path p : s.toList()) {
                String name = p.getFileName().toString().replace(".ak", "");
                if (m.contracts().stream().noneMatch(c -> AikenParityTest.module(c).equals(name))) Files.delete(p);
            }
        }
        for (var f : m.sources().entrySet()) Files.writeString(dir.resolve(f.getKey()), f.getValue());
        // Without -D: a mutant may leave an argument unused (a warning), which is not what is being tested. At the builds'
        // trace level, compact (#230 review round 4, D7): a mutant traces as the validator it replaces (#234 review C3);
        // the traced project's validators name their checks, the default one's do not.
        var run = cc.run(dir, List.of("build", "-t", "compact"));
        if (run.exitCode() != 0) throw new IllegalStateException("aiken build failed (exit " + run.exitCode() + ") in " + dir + "\n" + run.stderr());
        Blueprint bp = Blueprint.parse(Files.readString(dir.resolve("plutus.json")));
        var out = new LinkedHashMap<String, String>();
        for (String c : m.contracts()) {
            String mod = AikenParityTest.module(c);
            out.put(c, ScriptHandOff.of(PKG + "." + c + "Validator", bp.validator(mod + "." + mod)).cborHex());
        }
        deleteTree(dir.getParent());
        return out;
    }

    /**
     * Runs the support library's unit tests of {@code file}'s module ({@code lib/joust/x.ak}: {@code -m joust/x}) with
     * {@code sources} written over a copy of the project (the validators left out); all modules when {@code file} is null.
     * Null if they pass, else the first failing test's name.
     */
    static String unitTests(AikenCompiler cc, Map<String, String> sources, String file) throws IOException {
        Path dir = Files.createTempDirectory("joust-aiken-unit-").resolve("project");
        AikenParityTest.copyProject(PROJECT, dir);
        try (Stream<Path> s = Files.list(dir.resolve("validators"))) {
            for (Path p : s.toList()) Files.delete(p);
        }
        for (var f : sources.entrySet()) Files.writeString(dir.resolve(f.getKey()), f.getValue());
        var args = new ArrayList<>(List.of("check", "--seed", "1"));
        if (file != null) args.addAll(List.of("-m", file.replaceFirst("^lib/", "").replaceFirst("\\.ak$", "")));
        var run = cc.run(dir, args);
        deleteTree(dir.getParent());
        if (run.exitCode() == 0) return null;
        String all = run.stdout() + "\n" + run.stderr();
        // Without a terminal, aiken check reports in JSON: {"title": <test>, "status": "fail", ...}.
        Matcher m = Pattern.compile("\"title\"\\s*:\\s*\"(\\w+)\",\\s*\"status\"\\s*:\\s*\"fail\"").matcher(all);
        if (m.find()) return m.group(1);
        // Not a failing test: a build error is not a kill.
        throw new IllegalStateException("aiken check failed without a failing test (exit " + run.exitCode() + ")\n" + all);
    }

    static void deleteTree(Path root) throws IOException {
        try (Stream<Path> s = Files.walk(root)) {
            for (Path p : s.sorted(java.util.Comparator.reverseOrder()).toList()) Files.deleteIfExists(p);
        }
    }
}
