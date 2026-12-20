package org.julclang.state.processor;

import org.julclang.core.PlutusData;
import org.julclang.core.Program;
import org.julclang.state.processor.gen.AikenBindingReader;
import org.julclang.state.processor.gen.AikenValidatorGenerator;
import org.julclang.state.processor.ir.ContractIR;
import org.julclang.testkit.ValidatorTest;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * ADR-0026 D10, "no surviving mutant", for the Aiken leg: every generated conjunct of a fixture's validator is dropped in
 * turn ({@link AikenValidatorGenerator#mutant}, the conjunct replaced by {@code True}), the mutant is built with the pinned
 * Aiken, and the vectors the evaluation tests ran on the validator are run on it. A mutant is killed when some vector
 * the validator refuses is accepted by it (or the reverse). A survivor must be named, with its reason, as equivalent.
 * A scope selects the arms a test covers (the arms new in a milestone); the generator-level I3 tests cover the rest.
 */
final class AikenMutants {

    private AikenMutants() {
    }

    /** A vector: the params (null for none) and the script context. */
    record Vector(PlutusData params, PlutusData ctx) {}

    private static final Map<Program, List<Vector>> VECTORS = Collections.synchronizedMap(new IdentityHashMap<>());

    /** Notes a vector evaluated on the Aiken program {@code aiken}. */
    static void record(Program aiken, PlutusData params, PlutusData ctx) {
        VECTORS.computeIfAbsent(aiken, k -> Collections.synchronizedList(new ArrayList<>())).add(new Vector(params, ctx));
    }

    static List<Vector> vectors(Program aiken) {
        return List.copyOf(VECTORS.getOrDefault(aiken, List.of()));
    }

    /**
     * Builds every mutant of {@code contract}'s validator (built as {@code b}, {@code traces} as it was) and runs
     * {@code vectors}: returns the survivors' mutation points ("arm: expression").
     */
    static List<String> survivors(AikenBackendEndToEndTest.Built b, String contract, boolean traces, List<Vector> vectors,
                                  java.util.function.Predicate<String> scope, String... others) throws Exception {
        assertTrue(!vectors.isEmpty(), contract + ": no vectors were recorded");
        var sources = new ArrayList<javax.tools.JavaFileObject>(List.of(AikenTestSupport.source("t/aiken/" + contract + ".java", b.java())));
        for (String o : others) {
            String c = Character.toUpperCase(o.charAt(0)) + o.substring(1);
            sources.add(AikenTestSupport.source("t/aiken/" + c + ".java",
                    AikenTestSupport.marked(AikenTestSupport.resource("aiken/" + o + "/" + c + ".java.txt"), null)));
        }
        ContractIR ir = AikenTestSupport.irs(sources).get(contract);
        var binding = AikenBindingReader.parse(Files.readAllBytes(b.emitted().resolve(AikenBindingReader.path("t.aiken." + contract))));
        var base = AikenValidatorGenerator.mutant(ir, binding, traces, -1);
        Path project = b.project();
        assertEquals(base.output().source(), Files.readString(project.resolve(base.output().path())), "the built validator is the base");
        Path copy = AikenTestSupport.tempDir("joust-aiken-mutants-");
        AikenEvaluationOrderTest.copyTree(project, copy);
        Program original = build(copy);
        var verdicts = new ArrayList<Boolean>();
        for (Vector v : vectors) verdicts.add(eval(original, v));
        var survivors = new ArrayList<String>();
        int built = 0;
        for (int i = 0; i < base.points().size(); i++) {
            // A scope selects by the point or by its stable semantic id (review r3 C20).
            if (!scope.test(base.points().get(i)) && !scope.test(base.ids().get(i))) continue;
            built++;
            var m = AikenValidatorGenerator.mutant(ir, binding, traces, i);
            Files.writeString(copy.resolve(m.output().path()), m.output().source());
            Program p = build(copy);
            boolean killed = false;
            for (int k = 0; k < vectors.size() && !killed; k++) killed = eval(p, vectors.get(k)) != verdicts.get(k);
            if (!killed) survivors.add(base.points().get(i));
        }
        assertTrue(built > 0, contract + ": no mutation point in scope");
        return survivors;
    }

    /**
     * A member of a D10 group that is code, not a mutation point: a source edit of the validator ({@code path} null, applied
     * after the points are dropped) or of a module of the project ({@code path} project-relative, e.g. the contract's
     * {@code lib/t/aiken/<c>/transitions.ak}: the contract code that masks a check).
     */
    record Edit(String path, java.util.function.UnaryOperator<String> f) {}

    static void assertGroupKilled(AikenBackendEndToEndTest.Built b, String contract, boolean traces, List<Vector> vectors,
                                  Set<String> group, String... others) throws Exception {
        assertGroup(b, contract, traces, vectors, group, List.of(), others);
    }

    /** {@link #assertGroup} with the validator statement {@code statement} (a source edit; null for none) as a member. */
    static void assertGroupKilled(AikenBackendEndToEndTest.Built b, String contract, boolean traces, List<Vector> vectors,
                                  Set<String> group, java.util.function.UnaryOperator<String> statement, String... others) throws Exception {
        assertGroup(b, contract, traces, vectors, group, statement == null ? List.of() : List.of(new Edit(null, statement)), others);
    }

    /**
     * A contract-masked check (Guild's invariants and the like): {@link #assertGroup} with the contract code that masks
     * it, mutated by {@code library} in the module at {@code libPath}, as a member. Its member-by-member confirmation is
     * the pair: (a) the contract code mutated, the check intact, refuses; (b) both, accepts; and the check dropped with
     * the contract code as it is refuses too.
     */
    static void assertMaskBroken(AikenBackendEndToEndTest.Built b, String contract, boolean traces, Set<String> group, String libPath,
                                 java.util.function.UnaryOperator<String> library, List<Vector> vectors, String... others) throws Exception {
        assertGroup(b, contract, traces, vectors, group, List.of(new Edit(libPath, library)), others);
    }

    /**
     * ADR-0026 D10 (r6) group rule, for one contract: the members are the mutation points {@code points} (each dropped,
     * replaced by True) and the code {@code edits}. The group mutant (every member applied) is killed by a verdict: some
     * vector the validator refuses and it accepts. And it is confirmed member by member: for each member m, some vector
     * on which the mutant applying every member except m still refuses, while the group mutant accepts (so no member is
     * idle in the group). Each member's vector is printed.
     */
    static void assertGroup(AikenBackendEndToEndTest.Built b, String contract, boolean traces, List<Vector> vectors,
                            Set<String> points, List<Edit> edits, String... others) throws Exception {
        var sources = new ArrayList<javax.tools.JavaFileObject>(List.of(AikenTestSupport.source("t/aiken/" + contract + ".java", b.java())));
        for (String o : others) {
            String c = Character.toUpperCase(o.charAt(0)) + o.substring(1);
            sources.add(AikenTestSupport.source("t/aiken/" + c + ".java",
                    AikenTestSupport.marked(AikenTestSupport.resource("aiken/" + o + "/" + c + ".java.txt"), null)));
        }
        ContractIR ir = AikenTestSupport.irs(sources).get(contract);
        var binding = AikenBindingReader.parse(Files.readAllBytes(b.emitted().resolve(AikenBindingReader.path("t.aiken." + contract))));
        var base = AikenValidatorGenerator.mutant(ir, binding, traces, -1);
        var members = new ArrayList<String>();
        var index = new java.util.HashMap<String, Integer>();
        for (String g : new TreeSet<>(points)) {
            int i = base.points().indexOf(g);
            assertTrue(i >= 0 && base.points().lastIndexOf(g) == i, contract + ": no single mutation point " + g + " in " + base.points());
            index.put(g, i);
            members.add(g);
        }
        for (int e = 0; e < edits.size(); e++) {
            Edit ed = edits.get(e);
            String text = ed.path() == null ? base.output().source() : Files.readString(b.project().resolve(ed.path()));
            assertTrue(!ed.f().apply(text).equals(text), contract + ": edit " + e + " (" + ed.path() + ") changes nothing");
            members.add("edit " + e + (ed.path() == null ? " (validator)" : " (" + ed.path() + ")"));
        }
        assertTrue(!members.isEmpty(), contract + ": an empty group");
        Path copy = AikenTestSupport.tempDir("joust-aiken-group-");
        AikenEvaluationOrderTest.copyTree(b.project(), copy);
        String label = contract + " group " + members;
        Program original = variant(b, copy, ir, binding, traces, index, edits, members, Set.of());
        Program full = variant(b, copy, ir, binding, traces, index, edits, members, new java.util.HashSet<>(members));
        var candidates = new ArrayList<Integer>();
        for (int k = 0; k < vectors.size(); k++) if (!eval(original, vectors.get(k)) && eval(full, vectors.get(k))) candidates.add(k);
        if (candidates.isEmpty()) {
            for (int k = 0; k < Math.min(3, vectors.size()); k++) {
                System.out.println("D10 " + label + " vector #" + k + ": validator " + run(original, vectors.get(k)).isSuccess()
                        + run(original, vectors.get(k)).traces() + " / group " + run(full, vectors.get(k)).isSuccess() + run(full, vectors.get(k)).traces());
            }
        }
        assertTrue(!candidates.isEmpty(), label + ": the group mutant survives (no vector the validator refuses and it accepts)");
        var lines = new ArrayList<String>();
        for (String m : members) {
            var applied = new java.util.HashSet<>(members);
            applied.remove(m);
            Program others1 = variant(b, copy, ir, binding, traces, index, edits, members, applied);
            Integer hit = null;
            for (int k : candidates) if (!eval(others1, vectors.get(k))) { hit = k; break; }
            assertTrue(hit != null, label + ": member " + m + " is idle (every vector the group accepts is accepted without it too)");
            lines.add(m + ": vector #" + hit);
        }
        System.out.println("D10 " + label + " confirmed member by member:\n  " + String.join("\n  ", lines));
    }

    /** Builds the variant of the validator with the members in {@code applied} applied (points dropped, edits made). */
    private static Program variant(AikenBackendEndToEndTest.Built b, Path copy, ContractIR ir, AikenBindingReader.Binding binding, boolean traces,
                                   java.util.Map<String, Integer> index, List<Edit> edits, List<String> members, Set<String> applied)
            throws Exception {
        var dropped = new TreeSet<Integer>();
        for (var e : index.entrySet()) if (applied.contains(e.getKey())) dropped.add(e.getValue());
        var m = dropped.isEmpty() ? AikenValidatorGenerator.mutant(ir, binding, traces, -1) : AikenValidatorGenerator.mutant(ir, binding, traces, dropped);
        String validator = m.output().source();
        var libs = new java.util.LinkedHashMap<String, String>();
        for (Edit ed : edits) if (ed.path() != null) libs.putIfAbsent(ed.path(), Files.readString(b.project().resolve(ed.path())));
        int first = index.size();
        for (int e = 0; e < edits.size(); e++) {
            if (!applied.contains(members.get(first + e))) continue;
            Edit ed = edits.get(e);
            if (ed.path() == null) validator = ed.f().apply(validator);
            else libs.put(ed.path(), ed.f().apply(libs.get(ed.path())));
        }
        Files.writeString(copy.resolve(m.output().path()), validator);
        for (var l : libs.entrySet()) Files.writeString(copy.resolve(l.getKey()), l.getValue());
        return build(copy);
    }

    /** A contract-code edit inside {@code pub fn <fn>(...)} only: {@code from} (which must occur there) becomes {@code to}. */
    static java.util.function.UnaryOperator<String> inFn(String fn, String from, String to) {
        return text -> {
            int at = text.indexOf("pub fn " + fn + "(");
            assertTrue(at >= 0, "no fn " + fn);
            int end = text.indexOf("\n}\n", at);
            String body = text.substring(at, end);
            assertTrue(body.contains(from), "fn " + fn + " has no " + from);
            return text.substring(0, at) + body.replace(from, to) + text.substring(end);
        };
    }

    /**
     * The contract-masked pair alone, for a check whose masking contract code has no other reader (its member-by-member
     * confirmation cannot hold: with the check dropped, the code is read by nothing). (a) The contract code mutated by
     * {@code library}, the check intact: refused; (b) the check dropped too: accepted; on every vector.
     */
    static void assertMaskPair(AikenBackendEndToEndTest.Built b, String contract, boolean traces, String point, String libPath,
                               java.util.function.UnaryOperator<String> library, List<Vector> vectors, String... others) throws Exception {
        var sources = new ArrayList<javax.tools.JavaFileObject>(List.of(AikenTestSupport.source("t/aiken/" + contract + ".java", b.java())));
        for (String o : others) {
            String c = Character.toUpperCase(o.charAt(0)) + o.substring(1);
            sources.add(AikenTestSupport.source("t/aiken/" + c + ".java",
                    AikenTestSupport.marked(AikenTestSupport.resource("aiken/" + o + "/" + c + ".java.txt"), null)));
        }
        ContractIR ir = AikenTestSupport.irs(sources).get(contract);
        var binding = AikenBindingReader.parse(Files.readAllBytes(b.emitted().resolve(AikenBindingReader.path("t.aiken." + contract))));
        var base = AikenValidatorGenerator.mutant(ir, binding, traces, -1);
        int i = base.points().indexOf(point);
        assertTrue(i >= 0 && base.points().lastIndexOf(point) == i, contract + ": no single mutation point " + point + " in " + base.points());
        Path copy = AikenTestSupport.tempDir("joust-aiken-pair-");
        AikenEvaluationOrderTest.copyTree(b.project(), copy);
        Path lib = copy.resolve(libPath);
        String text = Files.readString(lib);
        String edited = library.apply(text);
        assertTrue(!edited.equals(text), contract + ": the contract-code mutation changes nothing");
        Files.writeString(lib, edited);
        Program intact = build(copy);
        var m = AikenValidatorGenerator.mutant(ir, binding, traces, i);
        Files.writeString(copy.resolve(m.output().path()), m.output().source());
        Program dropped = build(copy);
        assertTrue(!vectors.isEmpty(), contract + ": no vectors");
        for (Vector v : vectors) {
            assertTrue(!eval(intact, v), contract + ": (a) with the contract code mutated, the validator must refuse (" + point + ")");
            assertTrue(eval(dropped, v), contract + ": (b) with " + point + " dropped too, the validator must accept");
        }
        System.out.println("D10 " + contract + " mask pair " + point + ": (a) refused, (b) accepted on " + vectors.size() + " vector(s)");
    }

    /**
     * REDECODE (ADR-0026 D10 r6): a check that a later decode of the same input repeats. Its mutant survives because both
     * the validator and the mutant refuse that input: shown on {@code vector}, where both refuse; returns both trace lists.
     */
    static List<List<String>> assertRedecode(AikenBackendEndToEndTest.Built b, String contract, boolean traces, String point, Vector vector,
                                             String... others) throws Exception {
        var sources = new ArrayList<javax.tools.JavaFileObject>(List.of(AikenTestSupport.source("t/aiken/" + contract + ".java", b.java())));
        for (String o : others) {
            String c = Character.toUpperCase(o.charAt(0)) + o.substring(1);
            sources.add(AikenTestSupport.source("t/aiken/" + c + ".java",
                    AikenTestSupport.marked(AikenTestSupport.resource("aiken/" + o + "/" + c + ".java.txt"), null)));
        }
        ContractIR ir = AikenTestSupport.irs(sources).get(contract);
        var binding = AikenBindingReader.parse(Files.readAllBytes(b.emitted().resolve(AikenBindingReader.path("t.aiken." + contract))));
        var base = AikenValidatorGenerator.mutant(ir, binding, traces, -1);
        int i = base.points().indexOf(point);
        assertTrue(i >= 0 && base.points().lastIndexOf(point) == i, contract + ": no single mutation point " + point + " in " + base.points());
        Path copy = AikenTestSupport.tempDir("joust-aiken-redecode-");
        AikenEvaluationOrderTest.copyTree(b.project(), copy);
        Program original = build(copy);
        var m = AikenValidatorGenerator.mutant(ir, binding, traces, i);
        Files.writeString(copy.resolve(m.output().path()), m.output().source());
        Program mutant = build(copy);
        var o = run(original, vector);
        var r = run(mutant, vector);
        assertTrue(!o.isSuccess() && !r.isSuccess(), contract + ": REDECODE " + point + ": both must refuse the vector");
        System.out.println("D10 " + contract + " REDECODE " + point + ": validator " + o.traces() + " / mutant " + r.traces());
        return List.of(o.traces(), r.traces());
    }

    private static org.julclang.vm.EvalResult run(Program p, Vector v) {
        return v.params() == null ? ValidatorTest.evaluate(p, v.ctx()) : ValidatorTest.evaluate(p, v.params(), v.ctx());
    }

    /**
     * The statement mutation that masks underInstance (DEAD): {@code objects.shared_state} on an owned init's instance,
     * replaced by its loop without the 32-byte failure (the first reference input holding the token at the state address).
     * Mutant id: {@code statement:<arm>: objects.shared_state lenient}.
     */
    static String lenientSharedState(String source) {
        return java.util.regex.Pattern.compile("expect shared: State = objects\\.shared_state\\(self, policy, r__instance, (True|False)\\)")
                .matcher(source).replaceAll(m -> java.util.regex.Matcher.quoteReplacement(
                        "expect Some(lenient__) =\n    list.foldl(self.reference_inputs, None, fn(i, r) { when r is { None -> if "
                        + "instance.ledger_quantity(i.output.value, policy, r__instance) == 1 && instance.is_state_address_of(i.output.address, "
                        + "policy, " + m.group(1) + ") { Some(i) } else { None }\n _ -> r } })\n  expect shared: State = instance.inline_datum(lenient__.output)"));
    }

    /** {@link #lenientSharedState} in the one arm whose pattern starts with {@code arm} (e.g. {@code "InitJot {"}). */
    static java.util.function.UnaryOperator<String> lenientSharedStateIn(String arm) {
        return source -> {
            int at = source.indexOf("      " + arm);
            assertTrue(at >= 0, "no arm " + arm);
            int end = source.indexOf("\n      }\n", at);
            return source.substring(0, at) + lenientSharedState(source.substring(at, end)) + source.substring(end);
        };
    }

    /** A scope: the mutation points of these arms ("mint:Adopt", "spend:Batch", ...). */
    static java.util.function.Predicate<String> arms(String... arms) {
        return p -> {
            for (String a : arms) if (p.startsWith(a + ": ")) return true;
            return false;
        };
    }

    /** {@link #survivors}, which must all be among {@code equivalent} (each listed with its reason in the M3 notes). */
    /**
     * Review r3 C20, D10's per-kind accounting: each stable semantic id of {@code ids} ("arm: check id", see
     * {@link AikenValidatorGenerator.Mutant}) names exactly one mutation point of the validator, and that point's mutant is
     * killed by {@code vectors}. Prints each id with its point.
     */
    static void assertKilled(AikenBackendEndToEndTest.Built b, String contract, boolean traces, List<Vector> vectors, Set<String> ids,
                             String... others) throws Exception {
        var sources = new ArrayList<javax.tools.JavaFileObject>(List.of(AikenTestSupport.source("t/aiken/" + contract + ".java", b.java())));
        for (String o : others) {
            String c = Character.toUpperCase(o.charAt(0)) + o.substring(1);
            sources.add(AikenTestSupport.source("t/aiken/" + c + ".java",
                    AikenTestSupport.marked(AikenTestSupport.resource("aiken/" + o + "/" + c + ".java.txt"), null)));
        }
        ContractIR ir = AikenTestSupport.irs(sources).get(contract);
        var binding = AikenBindingReader.parse(Files.readAllBytes(b.emitted().resolve(AikenBindingReader.path("t.aiken." + contract))));
        var base = AikenValidatorGenerator.mutant(ir, binding, traces, -1);
        var points = new TreeSet<String>();
        for (String id : ids) {
            int i = base.ids().indexOf(id);
            assertTrue(i >= 0 && base.ids().lastIndexOf(id) == i, contract + ": no single mutation point with the id " + id + " in " + base.ids());
            points.add(base.points().get(i));
            System.out.println("D10 " + contract + " " + id + " = " + base.points().get(i));
        }
        var s = survivors(b, contract, traces, vectors, points::contains, others);
        assertTrue(s.isEmpty(), contract + ": the checks " + ids + " have surviving mutants " + s);
    }

    /** The token kinds a spend arm's guard checks ("kind:<arm>: kind.<k>"); a Holding or node tag may be re-decoded. */
    private static final Set<String> TAGS = Set.of("kind.holding", "kind.node");

    /**
     * Review r3 C20, ADR-0026 r12: a token-kind check is one D12 requires on any data, so every kind a contract's guards
     * check has a verdict kill: on one designated arm per kind ({@code killed}: "kind:<arm>: kind.<k>"), a token of
     * another kind standing where the right one was, refused by the validator and accepted by the mutant without that
     * guard. A Holding or node tag may instead be REDECODE ({@code redecoded}): its guard dropped, the sealed
     * {@code expect} still refuses each of {@code tagged} (a datum of another constructor under the arm, refused by the
     * validator), and the mutant gives the validator's verdict on every recorded vector. Fails when a kind the contract
     * checks has neither.
     */
    static void assertKinds(AikenBackendEndToEndTest.Built b, String contract, boolean traces, List<Vector> vectors, Set<String> killed,
                            Set<String> redecoded, List<Vector> tagged, String... others) throws Exception {
        var sources = new ArrayList<javax.tools.JavaFileObject>(List.of(AikenTestSupport.source("t/aiken/" + contract + ".java", b.java())));
        for (String o : others) {
            String c = Character.toUpperCase(o.charAt(0)) + o.substring(1);
            sources.add(AikenTestSupport.source("t/aiken/" + c + ".java",
                    AikenTestSupport.marked(AikenTestSupport.resource("aiken/" + o + "/" + c + ".java.txt"), null)));
        }
        ContractIR ir = AikenTestSupport.irs(sources).get(contract);
        var binding = AikenBindingReader.parse(Files.readAllBytes(b.emitted().resolve(AikenBindingReader.path("t.aiken." + contract))));
        var base = AikenValidatorGenerator.mutant(ir, binding, traces, -1);
        var kinds = new TreeSet<String>();
        for (String id : base.ids()) if (id.startsWith("kind:")) kinds.add(id.substring(id.lastIndexOf(": ") + 2));
        assertTrue(!kinds.isEmpty(), contract + ": no kind guard");
        for (String k : kinds) {
            boolean kill = killed.stream().anyMatch(i -> i.endsWith(": " + k));
            boolean redecode = TAGS.contains(k) && redecoded.stream().anyMatch(i -> i.endsWith(": " + k));
            assertTrue(kill || redecode, contract + ": the kind " + k + " has no designated kill" + (TAGS.contains(k) ? " or re-decode pin" : "")
                    + " (its guards: " + base.ids().stream().filter(i -> i.startsWith("kind:") && i.endsWith(": " + k)).toList() + ")");
        }
        for (String r : redecoded) {
            assertTrue(TAGS.contains(r.substring(r.lastIndexOf(": ") + 2)), contract + ": only a Holding or node tag may be REDECODE: " + r);
        }
        System.out.println("D10 " + contract + " kinds " + kinds + ": killed " + new TreeSet<>(killed) + ", REDECODE " + new TreeSet<>(redecoded));
        if (!killed.isEmpty()) assertKilled(b, contract, traces, vectors, killed, others);
        if (redecoded.isEmpty()) return;
        assertTrue(!tagged.isEmpty(), contract + ": REDECODE without a vector of another constructor");
        Path copy = AikenTestSupport.tempDir("joust-aiken-redecode-");
        AikenEvaluationOrderTest.copyTree(b.project(), copy);
        Program original = build(copy);
        for (Vector v : tagged) assertTrue(!eval(original, v), contract + ": the validator accepts a vector of another constructor");
        var verdicts = new ArrayList<Boolean>();
        for (Vector v : vectors) verdicts.add(eval(original, v));
        for (String id : redecoded) {
            int i = base.ids().indexOf(id);
            assertTrue(i >= 0 && base.ids().lastIndexOf(id) == i, contract + ": no single mutation point with the id " + id + " in " + base.ids());
            var m = AikenValidatorGenerator.mutant(ir, binding, traces, i);
            Files.writeString(copy.resolve(m.output().path()), m.output().source());
            Program p = build(copy);
            for (Vector v : tagged) assertTrue(!eval(p, v), contract + ": " + id + " dropped, the sealed expect accepts a datum of another constructor");
            for (int k = 0; k < vectors.size(); k++) {
                assertEquals(verdicts.get(k), eval(p, vectors.get(k)), contract + ": " + id + " dropped changes the verdict on vector #" + k);
            }
            System.out.println("D10 " + contract + " " + id + " = " + base.points().get(i) + ": REDECODE (" + tagged.size() + " vectors of another constructor)");
        }
    }

    /**
     * {@code d} with every byte string equal to {@code from} replaced by {@code to}: a token's name changed wherever the
     * context names it (values, mints, datums), so a token of one kind stands where another kind's was (review r3 C20's
     * kind-guard kills).
     */
    static PlutusData swap(PlutusData d, byte[] from, byte[] to) {
        return switch (d) {
            case PlutusData.BytesData x -> java.util.Arrays.equals(x.value(), from) ? new PlutusData.BytesData(to) : x;
            case PlutusData.ConstrData c -> new PlutusData.ConstrData(c.tag(), c.fields().stream().map(f -> swap(f, from, to)).toList());
            case PlutusData.ListData l -> new PlutusData.ListData(l.items().stream().map(f -> swap(f, from, to)).toList());
            case PlutusData.MapData m -> new PlutusData.MapData(m.entries().stream()
                    .map(e -> new PlutusData.Pair(swap(e.key(), from, to), swap(e.value(), from, to))).toList());
            default -> d;
        };
    }

    /**
     * The generic scope: every point but the kind guards ("kind:..."), which are counted per kind by {@link #assertKilled}
     * on a designated arm each, with a token of another kind (review r3 C20). The guard of every arm of a kind is emitted by
     * the same generator branch; the per-kind kill establishes it bites.
     */
    static void assertNoSurvivor(AikenBackendEndToEndTest.Built b, String contract, boolean traces, List<Vector> vectors,
                                 java.util.function.Predicate<String> scope, Set<String> equivalent, String... others) throws Exception {
        java.util.function.Predicate<String> notKind = p -> !p.startsWith("kind:");
        var s = survivors(b, contract, traces, vectors, notKind.and(scope), others);
        System.out.println("D10 " + contract + " survivors (" + s.size() + "):\n  " + String.join("\n  ", s));
        var unexpected = new TreeSet<>(s);
        unexpected.removeAll(equivalent);
        assertTrue(unexpected.isEmpty(), contract + ": surviving mutants " + unexpected);
        var stale = new TreeSet<>(equivalent);
        stale.removeAll(s);
        assertTrue(stale.isEmpty(), contract + ": listed as equivalent or pending but killed " + stale);
    }

    /**
     * The fixture's open survivors ({@code aiken/<fixture>/d10-pending.txt}): mutants no vector kills yet, which are not
     * equivalent. {@link #assertNoSurvivor} fails when one of them is killed, so the list only shrinks.
     */
    static Set<String> pending(String fixture) {
        var out = new TreeSet<String>();
        for (String l : AikenTestSupport.resource("aiken/" + fixture + "/d10-pending.txt").split("\n")) {
            if (!l.isBlank() && !l.startsWith("#")) out.add(l.strip());
        }
        return out;
    }

    private static boolean eval(Program p, Vector v) {
        return (v.params() == null ? ValidatorTest.evaluate(p, v.ctx()) : ValidatorTest.evaluate(p, v.params(), v.ctx())).isSuccess();
    }

    /** {@code aiken build} (no -D: a mutant may leave a binding unused) and the validator's script. */
    private static Program build(Path project) throws Exception {
        var pb = new ProcessBuilder(AikenTestSupport.aiken().toString(), "build", "-t", "compact").directory(project.toFile())
                .redirectErrorStream(true);
        Process proc = pb.start();
        String log = new String(proc.getInputStream().readAllBytes());
        assertTrue(proc.waitFor(300, TimeUnit.SECONDS) && proc.exitValue() == 0, log);
        return AikenEvaluationOrderTest.spendProgram(project.resolve("plutus.json"));
    }
}
