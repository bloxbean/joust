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
            if (!scope.test(base.points().get(i))) continue;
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
     * Review F21/F22: the group mutant of checks that mask each other (each named "arm: expression") must be killed by a
     * verdict difference on {@code vectors}; an equivalence reason may only lean on such a group.
     */
    static void assertGroupKilled(AikenBackendEndToEndTest.Built b, String contract, boolean traces, List<Vector> vectors,
                                  Set<String> group, String... others) throws Exception {
        assertGroupKilled(b, contract, traces, vectors, group, null, others);
    }

    /**
     * A DEAD check's group mutant (coordinator's D10 rule): the points of {@code group} removed and the masking statement
     * mutated by {@code statement} (a source edit of the mutated validator, which must change it), killed by a verdict.
     */
    static void assertGroupKilled(AikenBackendEndToEndTest.Built b, String contract, boolean traces, List<Vector> vectors,
                                  Set<String> group, java.util.function.UnaryOperator<String> statement, String... others) throws Exception {
        var sources = new ArrayList<javax.tools.JavaFileObject>(List.of(AikenTestSupport.source("t/aiken/" + contract + ".java", b.java())));
        for (String o : others) {
            String c = Character.toUpperCase(o.charAt(0)) + o.substring(1);
            sources.add(AikenTestSupport.source("t/aiken/" + c + ".java",
                    AikenTestSupport.marked(AikenTestSupport.resource("aiken/" + o + "/" + c + ".java.txt"), null)));
        }
        ContractIR ir = AikenTestSupport.irs(sources).get(contract);
        var binding = AikenBindingReader.parse(Files.readAllBytes(b.emitted().resolve(AikenBindingReader.path("t.aiken." + contract))));
        var base = AikenValidatorGenerator.mutant(ir, binding, traces, -1);
        var indices = new java.util.TreeSet<Integer>();
        for (String g : group) {
            int i = base.points().indexOf(g);
            assertTrue(i >= 0 && base.points().lastIndexOf(g) == i, contract + ": no single mutation point " + g);
            indices.add(i);
        }
        Path copy = AikenTestSupport.tempDir("joust-aiken-group-");
        AikenEvaluationOrderTest.copyTree(b.project(), copy);
        Program original = build(copy);
        var m = AikenValidatorGenerator.mutant(ir, binding, traces, indices);
        String source = m.output().source();
        if (statement != null) {
            String edited = statement.apply(source);
            assertTrue(!edited.equals(source), contract + ": the statement mutation of " + group + " changes nothing");
            source = edited;
        }
        Files.writeString(copy.resolve(m.output().path()), source);
        Program p = build(copy);
        boolean killed = false;
        for (int k = 0; k < vectors.size() && !killed; k++) killed = eval(p, vectors.get(k)) != eval(original, vectors.get(k));
        assertTrue(killed, contract + ": the group mutant " + group + " survives");
    }

    /**
     * A contract-masked DEAD check (coordinator, Guild's invariants): the contract code that masks it, mutated by
     * {@code library} in the module at {@code libPath} (project-relative), in both builds. (a) With the check intact, the
     * validator refuses every vector; (b) with the points of {@code group} dropped, it accepts every vector. That pair is
     * the check's kill: it catches exactly the change of contract code it is there for.
     */
    static void assertMaskBroken(AikenBackendEndToEndTest.Built b, String contract, boolean traces, Set<String> group, String libPath,
                                 java.util.function.UnaryOperator<String> library, List<Vector> vectors) throws Exception {
        assertTrue(!vectors.isEmpty(), contract + ": no vectors for " + group);
        ContractIR ir = AikenTestSupport.irs(List.of(AikenTestSupport.source("t/aiken/" + contract + ".java", b.java()))).get(contract);
        var binding = AikenBindingReader.parse(Files.readAllBytes(b.emitted().resolve(AikenBindingReader.path("t.aiken." + contract))));
        var base = AikenValidatorGenerator.mutant(ir, binding, traces, -1);
        var indices = new java.util.TreeSet<Integer>();
        for (String g : group) {
            int i = base.points().indexOf(g);
            assertTrue(i >= 0 && base.points().lastIndexOf(g) == i, contract + ": no single mutation point " + g);
            indices.add(i);
        }
        Path copy = AikenTestSupport.tempDir("joust-aiken-mask-");
        AikenEvaluationOrderTest.copyTree(b.project(), copy);
        Path lib = copy.resolve(libPath);
        String text = Files.readString(lib);
        String edited = library.apply(text);
        assertTrue(!edited.equals(text), contract + ": the contract-code mutation for " + group + " changes nothing");
        Files.writeString(lib, edited);
        Program intact = build(copy);
        var m = AikenValidatorGenerator.mutant(ir, binding, traces, indices);
        Files.writeString(copy.resolve(m.output().path()), m.output().source());
        Program dropped = build(copy);
        for (Vector v : vectors) {
            assertTrue(!eval(intact, v), contract + ": with the contract code mutated, the validator must refuse (" + group + ")");
            assertTrue(eval(dropped, v), contract + ": with " + group + " dropped too, the validator must accept");
        }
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
    static void assertNoSurvivor(AikenBackendEndToEndTest.Built b, String contract, boolean traces, List<Vector> vectors,
                                 java.util.function.Predicate<String> scope, Set<String> equivalent, String... others) throws Exception {
        var s = survivors(b, contract, traces, vectors, scope, others);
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
