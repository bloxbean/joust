package org.julclang.state.examples.dsl;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * ADR-0026 D10, as tightened by #226 F21 and F22: how the mutation run's survivors are explained.
 *
 * <ul>
 *   <li><b>Kinds (F21.1).</b> Every check kind is killed at least once in the run: a recorded check id without its
 *   name ({@code invariant:X} is {@code invariant}), a generated require by its {@code #kind}, a user require as
 *   {@code require}, and each support-library conjunct on its own. A kind with no kill fails the run, unless it is
 *   {@link #EXEMPT}: a ledger rule, an identical builtin failure, or a defence-in-depth conjunct dead by construction,
 *   each naming the boundary vector that decides it (checked to exist).</li>
 *   <li><b>Equivalents (F22).</b> {@link #EQUIVALENT} names exact mutant ids, each with its scope (the milestone whose
 *   contracts it was confirmed on), its reason, and what the reason relies on. An entry in scope that matches no surviving
 *   mutant fails the run (stale).</li>
 *   <li><b>Citations (F21.2).</b> A reason may rely on another check only if that check's own mutant is killed by a
 *   verdict, alone, in the same run; never on a listed equivalent. A citation is an exact mutant id, or a
 *   {@code ledger:}, {@code builtin:} or {@code bound:} note (a ledger rule, a builtin's own refusal, a bounded input), or
 *   {@code group:<name>}, a group killed by a verdict. A check killed only by its trace or by a support-library unit test
 *   (a boundary kill) may be cited when a group holding it is killed by a verdict.</li>
 *   <li><b>Groups.</b> Checks that mask one another (each one's mutant is killed only by its trace, I8) are also
 *   removed together, as one {@link #GROUPS group mutant}, which must be killed by a verdict: a trace kill proves a check
 *   runs first, not that the protection is still there once the whole group is gone. A dead-by-construction exemption's
 *   group is the dead conjunct with the check that makes it dead.</li>
 * </ul>
 *
 * Trace kills (a refusal both validators make, naming different checks; traced builds) are reported apart from verdict
 * kills, and count as kills of their kind.
 */
final class D10 {
    private D10() {}

    /**
     * LEDGER (a ledger rule; never for a check D12 requires on any data), BUILTIN (a builtin fails on the same inputs),
     * DEAD (dead on every contract by construction of the generator or the support library; its group confirmed as in rule
     * 3), REDECODE (r5/r6: a later generated decode refuses the same input with the same key; a vector on which the mutant
     * and the validator both refuse with that key, recorded by the run, is required for each of the kind's mutants).
     */
    enum Exempt { LEDGER, BUILTIN, DEAD, REDECODE }

    /** An exact mutant id that survives without changing a verdict on any ledger transaction. */
    record Equivalent(String id, String scope, String reason, List<String> cites) {}

    /**
     * A kind exempt from F21.1, the boundary vector deciding it ({@code ak:<file>#<test>} or {@code java:<class>#<method>}),
     * and (LEDGER and BUILTIN, ADR-0026 r21, #245 C84) what masks the condition once the check is gone: {@code ledger:<rule>}
     * or {@code builtin:<builtin>}, which relieve rule 3, or {@code check:<what>}, a generated or library check, under which
     * the kind is not relieved: its checks form a group under rule 3, confirmed member by member.
     */
    record Exemption(String kind, String scope, Exempt why, String reason, String boundary, String mask) {
        Exemption(String kind, String scope, Exempt why, String reason, String boundary) {
            this(kind, scope, why, reason, boundary, null);
        }

        /** r21: a LEDGER or BUILTIN exemption whose recorded mask is a generated or library check relieves nothing. */
        boolean masksByCheck() {
            return (why == Exempt.LEDGER || why == Exempt.BUILTIN) && mask != null && mask.startsWith("check:");
        }
    }

    /**
     * Mutants removed together (exact ids), on one contract (r6), killed by a verdict, each member confirmed: a vector on
     * which the build without the other members refuses and the group accepts.
     */
    record Group(String name, String scope, String contract, List<String> members, String why) {}

    static final List<Equivalent> EQUIVALENT = D10Lists.EQUIVALENT;
    static final List<Exemption> EXEMPT = D10Lists.EXEMPT;
    static final List<Group> GROUPS = D10Lists.GROUPS;

    private static final Pattern NAMED = Pattern.compile("(invariant|quorumShape):.*");
    private static final Pattern REQUIRE = Pattern.compile("\\w+ require \"(#\\w+):.*");
    private static final Pattern USER_REQUIRE = Pattern.compile("\\w+ require \".*");
    /**
     * ADR-0026 r23 (#245 C83): the REDECODE checks named individually as unable to raise their key; each needs its
     * equivalent's r23 vector recorded by the run. No pattern, no kind-wide entry.
     */
    static final Set<String> R23 = Set.of("StashReader require \"#read:spend0.1\"");

    /** A require mutant's own refusal key: {@code <C> require "<key>"} (a repeated key numbered after it). */
    private static final Pattern OWN_KEY = Pattern.compile("\\w+ require \"(.*)\"(?: #\\d+)?");
    /** #262 r12: M4's purpose arms are named {@code purpose:<PURPOSE>} (AikenMutationTest.PURPOSE_ARMS), their checks kinds alike. */
    private static final Pattern CONJUNCT = Pattern.compile("\\w+ (mint|spend|withdraw|publish|vote|propose|purpose)(:\\w+)? (.+)");

    /** The kind of a mutant id (F21.1). */
    /**
     * Whether {@code id} is named individually as a check no group can exist for (#234 D63): a listed equivalent of exactly
     * this check, or {@code x}, its kind's exemption, when the kind is this one check (a support conjunct), with the entry's
     * reason saying "no group can exist". An exemption of a kind with other instances (a #pay, a #send) relieves none.
     */
    static boolean noGroupCanExist(List<Equivalent> equivalents, String id, Exemption x, boolean m2) {
        Equivalent q = equivalentIn(equivalents, id, m2);
        if (q != null && q.reason().contains("no group can exist")) return true;
        return x != null && x.kind().equals(id) && x.reason().contains("no group can exist");
    }

    static String kind(String id) {
        Matcher r = REQUIRE.matcher(id);
        if (r.matches()) return r.group(1);
        if (USER_REQUIRE.matcher(id).matches()) return "require";
        Matcher c = CONJUNCT.matcher(id);
        if (c.matches()) {
            String check = c.group(3);
            Matcher n = NAMED.matcher(check);
            return n.matches() ? n.group(1) : check;
        }
        return id;   // a support-library conjunct: its own kind
    }

    /**
     * #262 r12: whether this JVM runs the M4 mutants (examples:dsl-aiken's task aikenMutantsM4): its contracts and support
     * module are M4's alone, so the entries in scope are M4's alone ({@link #inScope}); the M1 and M2 runs never see them.
     */
    static final boolean M4 = Boolean.getBoolean("joust.aiken.mutants.m4");

    static boolean inScope(String scope, boolean m2) {
        return inScope(scope, m2, M4);
    }

    /**
     * An entry's scope against a run: the M4 run takes the M4 entries only (its mutants are the M4 contracts' and bigmap's,
     * none of an M1 or M2 entry's); the M1 run the M1 entries; the M1+M2 run both of those.
     */
    static boolean inScope(String scope, boolean m2, boolean m4) {
        if (m4) return scope.equals("M4");
        return scope.equals("M1") || m2 && scope.equals("M2");
    }

    /** Whether {@code id}'s kind is exempt as REDECODE in scope (its same-key refusals are collected). */
    static boolean redecode(String id, boolean m2) {
        for (var x : EXEMPT) if (x.why() == Exempt.REDECODE && inScope(x.scope(), m2) && x.kind().equals(kind(id))) return true;
        return false;
    }

    static Equivalent equivalent(String id, boolean m2) {
        return equivalentIn(EQUIVALENT, id, m2);
    }

    static Equivalent equivalentIn(List<Equivalent> list, String id, boolean m2) {
        for (var e : list) if (e.id().equals(id) && inScope(e.scope(), m2)) return e;
        return null;
    }

    /**
     * The D10 problems of a run: {@code all} every mutant id run (groups excluded), {@code verdict} and {@code trace} the
     * ids killed by each, {@code groups} each group's verdict (true: killed by a verdict), {@code root} the repository.
     */
    static List<String> problems(List<String> all, Set<String> verdict, Set<String> trace, Set<String> boundary,
                                 Map<String, Boolean> groups, Map<String, Set<String>> confirmed, Map<String, Set<String>> sameKeys,
                                 boolean m2, Path root, List<String> report) {
        return problems(EQUIVALENT, EXEMPT, GROUPS, all, verdict, trace, boundary, groups, confirmed, sameKeys, m2, root, report);
    }

    /**
     * Rule 4's pair (r6, #234 final pass D42): a group of exactly two members, a check and a transition mutant (a
     * {@code rewrite:} of a generated transitions module) that breaks the contract-code mask, killed by a verdict with both
     * members confirmed (the transition mutant refused with the check, accepted without it). Only such a pair counts as
     * its check kind's rule-1 kill; an ordinary group confirms its own members and nothing else.
     */
    static boolean transitionPair(Group g) {
        return g.members().size() == 2 && g.members().stream().filter(D10::transitionMutant).count() == 1;
    }

    static boolean transitionMutant(String member) {
        return member.startsWith("rewrite:") && member.substring("rewrite:".length()).split("\\|", 2)[0].endsWith("/transitions.ak");
    }

    /** {@link #problems} over the given lists (the checker's own tests pass synthetic ones). */
    static List<String> problems(List<Equivalent> EQUIVALENT, List<Exemption> EXEMPT, List<Group> GROUPS, List<String> all, Set<String> verdict,
                                 Set<String> trace, Set<String> boundary, Map<String, Boolean> groups, Map<String, Set<String>> confirmed,
                                 Map<String, Set<String>> sameKeys, boolean m2, Path root, List<String> report) {
        var problems = new ArrayList<String>();
        var kinds = new TreeMap<String, int[]>();   // kind -> {mutants, verdict kills, trace kills, boundary kills}
        for (String id : all) {
            int[] k = kinds.computeIfAbsent(kind(id), x -> new int[4]);
            k[0]++;
            if (verdict.contains(id)) k[1]++;
            else if (trace.contains(id)) k[2]++;
            else if (boundary.contains(id)) k[3]++;
        }
        var exempt = new LinkedHashMap<String, Exemption>();
        for (var x : EXEMPT) if (inScope(x.scope(), m2)) exempt.put(x.kind(), x);
        // ADR-0026 r21 (#245 C84): a LEDGER or BUILTIN exemption names what masks the condition; one masked by a generated
        // or library check relieves no instance (rule 3 applies to its kind as to an unexempt one).
        for (var x : exempt.values()) {
            if ((x.why() == Exempt.LEDGER || x.why() == Exempt.BUILTIN)
                    && (x.mask() == null || !(x.mask().startsWith("ledger:") || x.mask().startsWith("builtin:") || x.mask().startsWith("check:")))) {
                problems.add("r21: the " + x.why() + " exemption of " + x.kind() + " records no mask (ledger:, builtin: or check:)");
            }
        }
        kinds.forEach((k, n) -> report.add(k + ": " + n[0] + " mutants, " + n[1] + " killed by a verdict, " + n[2] + " by a trace, " + n[3] + " by a unit test"
                + (exempt.containsKey(k) ? " (exempt: " + exempt.get(k).why() + ")" : "")));
        // Rule 3 (r6): a member is confirmed when its group is killed by a verdict and the member's pair was recorded.
        var confirmedMembers = new java.util.HashSet<String>();
        var pairKilled = new java.util.HashSet<String>();   // the checks of rule-4 pairs, verdict-killed, both halves confirmed
        for (var g : GROUPS) {
            if (!inScope(g.scope(), m2) || !Boolean.TRUE.equals(groups.get(g.name()))) continue;
            Set<String> c = confirmed.getOrDefault(g.name(), Set.of());
            confirmedMembers.addAll(c);
            if (transitionPair(g) && c.containsAll(g.members())) {
                g.members().stream().filter(mm -> !transitionMutant(mm)).forEach(pairKilled::add);
            }
        }
        for (var e : kinds.entrySet()) {
            int[] n = e.getValue();
            Exemption listed = exempt.get(e.getKey());
            Exemption x = listed != null && listed.masksByCheck() ? null : listed;   // r21: masked by a check, rule 3 applies
            // A kind whose kills are all trace or boundary kills counts as killed only when each of its mutants is a
            // confirmed member of a group killed by a verdict (rule 3, r6): every mutant of the kind, the surviving ones
            // (listed equivalents) included, not only the ones a trace or a unit test killed (#234 final pass D53).
            boolean weak = n[1] == 0 && n[2] + n[3] > 0;
            var inventory = all.stream().filter(id -> kind(id).equals(e.getKey())).toList();
            // The instances that need a group (ADR-0026 r14/r15, #234 D63): every one but a check named individually, with its
            // entry stating that no group can exist (a check that holds by construction, or one no validator calls: no
            // vector refuses it, so none confirms it; rule 7's review). Named individually: a listed equivalent of exactly
            // that check, or the exemption of a kind that is that one check (a support conjunct is its own kind). A kind's
            // exemption never relieves another instance, whatever its reason says.
            var needs = inventory.stream().filter(id -> !noGroupCanExist(EQUIVALENT, id, x, m2)).toList();
            // A kind is also killed by rule 4's pair (a transition mutant breaking the contract-code mask, refused with the
            // check and accepted without it, both halves confirmed): the pair is the kind's rule-1 kill. Membership of an
            // ordinary group is not: it confirms that mutant alone (#234 final pass D42).
            boolean paired = inventory.stream().anyMatch(pairKilled::contains);
            boolean killed = n[1] > 0 || paired || (weak && !needs.isEmpty() && confirmedMembers.containsAll(needs));
            if (!killed && x == null) {
                if (n[2] + n[3] == 0) problems.add("F21: the kind " + e.getKey() + " has no kill (" + n[0] + " mutants)");
                else problems.add("rule 3: the kind " + e.getKey() + " is killed only by trace or boundary kills, and these of its mutants are"
                        + " not confirmed members of a group killed by a verdict: " + needs.stream().filter(id -> !confirmedMembers.contains(id)).toList());
            }
            if (x != null && killed) problems.add("F22: the exemption of " + e.getKey() + " is stale: the kind is killed");
            if (x != null && x.why() == Exempt.REDECODE) {
                for (String id : all) {
                    if (!kind(id).equals(e.getKey())) continue;
                    // Rule 4 (r20; #245 C83): a vector on which the mutant and the validator both refuse with this check's
                    // own key, exactly (another check of the kind does not stand for it); no citation replaces the vector.
                    Matcher own = OWN_KEY.matcher(id);
                    String key = own.matches() ? own.group(1) : null;
                    boolean same = key != null && sameKeys.getOrDefault(id, Set.of()).contains(key);
                    // r23: a check that cannot raise its key (True or an untraced failure, every failure repeated by the later
                    // decode on the same value), named individually: its equivalent cites the vector (r23:<name>) on which
                    // the check's own failure occurs and the mutant and the unmutated validator both refuse untraced.
                    Equivalent eq = equivalentIn(EQUIVALENT, id, m2);
                    var r23 = eq == null ? List.<String>of() : eq.cites().stream().filter(c -> c.startsWith("r23:")).toList();
                    if (!same && !r23.isEmpty()) {
                        if (!R23.contains(id)) problems.add("r23: " + id + " is not a check named individually for r23");
                        else if (r23.stream().noneMatch(c -> sameKeys.getOrDefault(id, Set.of()).contains("(untraced) " + c.substring(4)))) {
                            problems.add("r23: no recorded vector " + r23 + " on which " + id + " and the validator both refuse untraced");
                        }
                        continue;
                    }
                    if (!same) problems.add("REDECODE " + e.getKey() + ": no vector on which " + id + " and the validator both refuse with "
                            + (key == null ? "its key" : key) + " (a run records it)");
                }
            }
            if (x != null && x.why() == Exempt.DEAD) {
                // A DEAD entry's group: one holding a mutant of the kind, killed by a verdict, every member confirmed.
                var gs = GROUPS.stream().filter(g -> inScope(g.scope(), m2) && g.members().stream().anyMatch(mm -> kind(mm).equals(e.getKey()))).toList();
                if (gs.isEmpty() && !needs.isEmpty()) problems.add("DEAD " + e.getKey() + ": no group (rule 3)");
                for (var g : gs) {
                    if (!Boolean.TRUE.equals(groups.get(g.name())) || !confirmed.getOrDefault(g.name(), Set.of()).containsAll(g.members())) {
                        problems.add("DEAD " + e.getKey() + ": its group " + g.name() + " is not killed by a verdict with every member confirmed");
                    }
                }
                // ADR-0026 r14 (#234 V208, D63): a DEAD exemption of a kind relieves no instance; each of its mutants, killed by
                // a trace, a unit test or nothing, is a confirmed member of a group killed by a verdict, unless that check is
                // named individually as one no group can exist for ({@code needs}).
                var alone = needs.stream().filter(id -> !confirmedMembers.contains(id)).toList();
                if (!alone.isEmpty()) {
                    problems.add("DEAD " + e.getKey() + ": these of its mutants are not confirmed members of a group killed by a verdict"
                            + " (r14): " + alone);
                }
            }
        }
        for (var x : exempt.values()) {
            if (!kinds.containsKey(x.kind())) {
                problems.add("F22: stale exemption (no mutant of the kind): " + x.kind());
                continue;
            }
            String b = boundary(x.boundary(), root);
            if (b != null) problems.add("F21: " + x.kind() + "'s boundary vector " + x.boundary() + ": " + b);
        }
        var survivors = new java.util.HashSet<String>();
        for (String id : all) if (!verdict.contains(id) && !trace.contains(id) && !boundary.contains(id)) survivors.add(id);
        // A check killed only by its trace or a unit test may be relied on when a group holding it is killed by a verdict
        // (the protection is shown on a ledger transaction once its masks are gone too).
        var grouped = confirmedMembers;   // r6: a confirmed member of a group killed by a verdict
        for (String id : survivors) {
            Equivalent e = equivalentIn(EQUIVALENT, id, m2);
            if (e == null) continue;   // unexplained: the caller lists those
            for (String cite : e.cites()) {
                if (cite.startsWith("ledger:") || cite.startsWith("builtin:") || cite.startsWith("bound:") || cite.startsWith("r23:")) continue;
                if (cite.startsWith("group:")) {
                    String gn = cite.substring(6);
                    var g = GROUPS.stream().filter(x -> x.name().equals(gn)).findFirst().orElse(null);
                    if (!Boolean.TRUE.equals(groups.get(gn))) problems.add("F21: " + id + " relies on " + cite + ", not killed by a verdict");
                    else if (g == null || !confirmed.getOrDefault(gn, Set.of()).containsAll(g.members())) {
                        problems.add("F21: " + id + " relies on " + cite + ", whose members are not all confirmed (rule 3)");
                    }
                    continue;
                }
                if (equivalentIn(EQUIVALENT, cite, m2) != null) problems.add("F21: " + id + " relies on a listed equivalent, " + cite);
                else if (!verdict.contains(cite) && !((trace.contains(cite) || boundary.contains(cite)) && grouped.contains(cite))) {
                    problems.add("F21: " + id + " relies on " + cite + ", whose mutant is not killed by a verdict in this run"
                            + (trace.contains(cite) || boundary.contains(cite) ? " (only by a trace or a unit test, in no group killed by a verdict)"
                            : all.contains(cite) ? " (it survives)" : " (no such mutant)"));
                }
            }
        }
        for (var e : EQUIVALENT) {
            if (inScope(e.scope(), m2) && !survivors.contains(e.id())) {
                problems.add("F22: stale equivalent (matches no surviving mutant): " + e.id());
            }
        }
        for (var g : GROUPS) {
            if (!inScope(g.scope(), m2)) continue;
            for (String mm : g.members()) {
                // A contract's own check names its contract first; a support conjunct runs on the group's contract.
                Matcher own = Pattern.compile("^(\\w+) (require|mint|spend|withdraw|publish|vote|propose)").matcher(mm);
                if (own.find() && !own.group(1).equals(g.contract())) {
                    problems.add("group " + g.name() + ": member " + mm + " is not of its contract " + g.contract() + " (a group spans one contract)");
                }
            }
            Boolean killed = groups.get(g.name());
            if (killed == null) problems.add("group " + g.name() + ": not run (a member is not generated)");
            else if (!killed) problems.add("group " + g.name() + ": not killed by a verdict (" + g.members() + ")");
            else {
                var missing = g.members().stream().filter(mm -> !confirmed.getOrDefault(g.name(), Set.of()).contains(mm)).toList();
                if (!missing.isEmpty()) {
                    problems.add("rule 3: group " + g.name() + ": members not confirmed (no vector on which the build without the other members"
                            + " refuses and the group accepts): " + missing);
                }
            }
        }
        return problems;
    }

    /** Null if the boundary vector exists, else why not. */
    static String boundary(String ref, Path root) {
        int hash = ref.indexOf('#');
        if (hash < 0) return "no #";
        String where = ref.substring(0, hash), name = ref.substring(hash + 1);
        try {
            if (where.startsWith("ak:")) {
                Path f = root.resolve(where.substring(3));
                if (!Files.exists(f)) return "no file " + f;
                return Pattern.compile("(?m)^test " + Pattern.quote(name) + "\\(").matcher(Files.readString(f)).find() ? null
                        : "no test " + name + " in " + f;
            }
            if (where.startsWith("java:")) {
                // A test class of this module (by reflection), or of another module of the repository (by its source).
                String fqcn = where.substring(5);
                try {
                    Class<?> c = Class.forName(fqcn);
                    for (var m : c.getDeclaredMethods()) if (m.getName().equals(name)) return null;
                    return "no method " + name + " in " + c.getName();
                } catch (ClassNotFoundException e) {
                    String rel = "src/test/java/" + fqcn.replace('.', '/') + ".java";
                    try (var s = Files.walk(root, 3)) {
                        for (Path module : s.filter(Files::isDirectory).toList()) {
                            Path f = module.resolve(rel);
                            if (Files.exists(f)) {
                                return Pattern.compile("void " + Pattern.quote(name) + "\\(").matcher(Files.readString(f)).find() ? null
                                        : "no method " + name + " in " + f;
                            }
                        }
                    }
                    return "no class " + fqcn;
                }
            }
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        return "neither ak: nor java:";
    }
}
