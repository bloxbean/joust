package org.julclang.state.examples.dsl;

import org.julclang.state.aiken.AikenCompiler;
import org.julclang.state.aiken.Blueprint;
import org.julclang.state.aiken.ScriptHandOff;
import org.junit.jupiter.api.Order;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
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
 * project ({@code build/aiken/project}, the one the processor built) with one check switched off, rebuilt with the pinned
 * compiler in a temporary copy:
 * <ul>
 *   <li><b>conjunct</b>: one conjunct of a validator arm's {@code and { … }} (or a one-check arm, the burn) replaced by
 *       {@code True}: every check of ValidatorGenerator's recorded list, as the generator emitted it;</li>
 *   <li><b>support</b>: one check function of the support library ({@code lib/joust/{context,instance,payout}.ak}, every
 *       {@code pub fn … -> Bool}) with its body replaced by {@code True};</li>
 *   <li><b>require</b>: one {@code require} (or generated check, {@code #pay}, {@code #key}, …) of the emitted transitions
 *       whose condition is replaced by {@code True}.</li>
 * </ul>
 * The contract's scenarios ({@link Scenarios}, the copied tests and {@link M1VectorsAikenTest}) then run with the mutant
 * as the Aiken leg: the mutant is killed when a scenario fails or a verdict differs from the JuLC validator's. A mutant
 * that survives fails this test unless it is listed in {@link #EQUIVALENT} with the reason it cannot change a verdict.
 * {@code -PaikenMutants=false} leaves this test out of a quick run.
 */
@Order(Integer.MAX_VALUE)
class AikenMutationTest {

    static final Path PROJECT = Path.of(AikenLegs.prop("joust.aiken.work")).resolve("project");
    static final String PKG = "org.julclang.state.examples.dsl";

    /**
     * Mutants that cannot change a verdict on any transaction a ledger can hold, by the pattern of their id, with the
     * reason. Each was found by this test and checked by hand against the validator and the JuLC one.
     */
    static final List<Map.Entry<Pattern, String>> EQUIVALENT = List.of(
            Map.entry(Pattern.compile("(Counter2|Pledges|Vectors|Vault|Escrow|Oracle) (Close|Distribute|Release|Refund): "
                            + Pattern.quote("payout.total(payouts) == in_lovelace + ctx.received")),
                    "every M1 destroy pays exactly ctx.balance in total (one pay(_, balance); Pledges: the shares' parts and the"
                            + " remainder, or balance), and the arm's context.verify binds ctx.balance to the input's lovelace and"
                            + " ctx.received to 0 (a destroy is not payable): the sum equals in_lovelace + ctx.received whenever the"
                            + " transition returns"),
            Map.entry(Pattern.compile("(Counter2|Vectors|Guards|Branches) CreateInstance: " + Pattern.quote("instance.datum_fits(initial, max_datum_bytes)")),
                    "the init takes no argument: its state is fixed but for the caller, which context.verify binds to a required"
                            + " signer (a 28-byte key hash on any ledger), so the initial datum is under 50 bytes, far under the limit"
                            + " (128 or 512); the inits with unbounded arguments are killed (M1RefusalsAikenTest)"),
            Map.entry(Pattern.compile("context\\.ends_at_or_before"),
                    "used by the before modifier only, which no M1 example has (no validator here calls it); the processor's"
                            + " timed fixture (AikenBackendEndToEndTest) builds it"),
            Map.entry(Pattern.compile("\\w+ require #\\d+ \"#pay:[^\"]*\": j__amount\\d+ >= 0"),
                    "a generated #pay check refuses a negative amount, which the call then adds as a payout (only 0 is skipped);"
                            + " the arm's payout.paid refuses every payout that is not positive (as the JuLC validator's"
                            + " payoutsTagged does), so whatever the #pay check refuses, paid refuses too"));

    static String equivalent(String id) {
        for (var e : EQUIVALENT) if (e.getKey().matcher(id).matches()) return e.getValue();
        return null;
    }

    enum Kind { CONJUNCT, SUPPORT, REQUIRE }

    /** One mutant: what it switches off, the file it rewrites, and the contracts whose validator it can change. */
    record Mutant(Kind kind, String id, String file, String source, List<String> contracts) {}

    @Test
    void everyAikenCheckIsKilledBySomeScenario() throws Exception {
        assumeTrue(Boolean.parseBoolean(System.getProperty("joust.aiken.mutants", "true")), "-PaikenMutants=false");
        AikenCompiler cc = AikenCompiler.locate(Path.of(AikenLegs.prop("joust.aiken.compiler")));
        List<String> contracts = AikenParityTest.CONTRACTS;
        var mutants = enumerate(contracts);
        System.out.println("[aiken mutants] " + mutants.size() + " mutants: " + count(mutants, Kind.CONJUNCT) + " validator conjuncts, "
                + count(mutants, Kind.SUPPORT) + " support-library checks, " + count(mutants, Kind.REQUIRE) + " transition requires");

        // The unmutated scenarios pass on both legs (the baseline every kill is measured against).
        var baseline = Scenarios.run(contracts, true);
        assertEquals(List.of(), baseline.failures(), "the scenarios fail without a mutant");

        // Build every mutant first (in parallel: one compiler process per temporary project), then run the scenarios.
        var pool = Executors.newFixedThreadPool(Math.max(2, Math.min(6, Runtime.getRuntime().availableProcessors() / 2)));
        var builds = new ArrayList<Future<Map<String, String>>>();
        try {
            for (Mutant m : mutants) builds.add(pool.submit((Callable<Map<String, String>>) () -> build(cc, m)));
            var survivors = new ArrayList<String>();
            var stillborn = new ArrayList<String>();
            var killedBy = new TreeMap<String, Integer>();
            int killed = 0;
            for (int i = 0; i < mutants.size(); i++) {
                Mutant m = mutants.get(i);
                Map<String, String> scripts;
                try {
                    scripts = builds.get(i).get();
                } catch (java.util.concurrent.ExecutionException e) {
                    stillborn.add(m.id() + ": " + e.getCause().getMessage().lines().findFirst().orElse(""));
                    continue;
                }
                String by = kill(m, scripts);
                if (by == null) {
                    survivors.add(m.id());
                } else {
                    killed++;
                    killedBy.merge(m.kind() + " " + by, 1, Integer::sum);
                }
            }
            var unexplained = survivors.stream().filter(s -> equivalent(s) == null).toList();
            System.out.println("[aiken mutants] " + mutants.size() + " mutants, " + killed + " killed, " + survivors.size() + " survived ("
                    + (survivors.size() - unexplained.size()) + " equivalent), " + stillborn.size() + " did not compile");
            killedBy.forEach((k, n) -> System.out.println("[aiken mutants]   killed: " + k + " x" + n));
            survivors.forEach(s -> System.out.println("[aiken mutants]   SURVIVED: " + s + (equivalent(s) != null ? " (equivalent: "
                    + equivalent(s) + ")" : "")));
            stillborn.forEach(s -> System.out.println("[aiken mutants]   did not compile: " + s));
            assertEquals(List.of(), stillborn, "every mutant compiles");
            assertEquals(List.of(), unexplained, "surviving mutants (no scenario refuses what the mutant accepts)");
        } finally {
            pool.shutdownNow();
            AikenLegs.override = Map.of();
            AikenLegs.collect = false;
        }
    }

    static long count(List<Mutant> ms, Kind k) {
        return ms.stream().filter(m -> m.kind() == k).count();
    }

    /** The first contract whose scenarios kill {@code m} with {@code scripts} as its Aiken leg; null if none does. */
    static String kill(Mutant m, Map<String, String> scripts) {
        for (String c : m.contracts()) {
            int before = AikenLegs.MISMATCHES.size();
            AikenLegs.override = Map.of(c, scripts.get(c));
            AikenLegs.collect = true;
            Scenarios.Result r;
            try {
                r = Scenarios.run(List.of(c), true);
            } finally {
                AikenLegs.override = Map.of();
                AikenLegs.collect = false;
            }
            boolean mismatch = AikenLegs.MISMATCHES.size() > before;
            // The mismatches a mutant causes are its own: they are not the unmutated validators' (the summary ran before).
            while (AikenLegs.MISMATCHES.size() > before) AikenLegs.MISMATCHES.remove(AikenLegs.MISMATCHES.size() - 1);
            if (mismatch || !r.failures().isEmpty()) return c + (mismatch ? " (verdict)" : " (scenario)");
        }
        return null;
    }

    // ------------------------------------------------------------------ enumeration

    static String read(Path p) {
        try {
            return Files.readString(p);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    static List<Mutant> enumerate(List<String> contracts) {
        var out = new ArrayList<Mutant>();
        var validators = new LinkedHashMap<String, String>();
        for (String c : contracts) validators.put(c, read(PROJECT.resolve("validators/" + AikenParityTest.module(c) + ".ak")));

        // Validator conjuncts (and one-check arms).
        Pattern arm = Pattern.compile("^\\s*(?:(mint|spend)\\(|(\\w+)(?: \\{.*\\})? -> \\{?)");
        Pattern oneCheck = Pattern.compile("^(\\s*\\w+(?: \\{.*\\})? -> )(\\w[\\w.]*\\(.*\\))\\s*$");
        for (var e : validators.entrySet()) {
            String c = e.getKey(), file = "validators/" + AikenParityTest.module(c) + ".ak";
            String[] lines = e.getValue().split("\n", -1);
            String where = "?";
            boolean inside = false;
            for (int i = 0; i < lines.length; i++) {
                String s = lines[i].strip();
                Matcher a = arm.matcher(lines[i]);
                if (!inside && a.find()) where = a.group(1) != null ? a.group(1) : a.group(2);
                Matcher one = oneCheck.matcher(lines[i]);
                if (!inside && one.matches()) {
                    out.add(new Mutant(Kind.CONJUNCT, c + " " + where + ": " + one.group(2), file,
                            replaceLine(lines, i, one.group(1) + "True"), List.of(c)));
                    continue;
                }
                if (s.equals("and {")) {
                    inside = true;
                    continue;
                }
                if (inside && s.equals("}")) {
                    inside = false;
                    continue;
                }
                if (inside) {
                    if (!s.endsWith(",")) throw new IllegalStateException(file + ":" + (i + 1) + ": a conjunct over several lines: " + s);
                    String indent = lines[i].substring(0, lines[i].indexOf(s));
                    out.add(new Mutant(Kind.CONJUNCT, c + " " + where + ": " + s.substring(0, s.length() - 1), file,
                            replaceLine(lines, i, indent + "True,"), List.of(c)));
                }
            }
        }

        // Support-library checks: every pub fn returning Bool, in the modules the validators use.
        Pattern fn = Pattern.compile("(?m)^pub fn (\\w+)\\(([^)]*)\\)\\s*->\\s*Bool\\s*\\{");
        for (String module : List.of("context", "instance", "payout")) {
            String file = "lib/joust/" + module + ".ak";
            String text = read(PROJECT.resolve(file));
            Matcher m = fn.matcher(text);
            while (m.find()) {
                int open = m.end() - 1, close = matching(text, open);
                String mutated = text.substring(0, open + 1) + "\n  True\n" + text.substring(close);
                var users = new ArrayList<String>();
                for (var e : validators.entrySet()) if (e.getValue().contains("use joust/" + module)) users.add(e.getKey());
                // A check named in a validator is tried there first.
                users.sort((x, y) -> Boolean.compare(!validators.get(x).contains(module + "." + m.group(1) + "("),
                        !validators.get(y).contains(module + "." + m.group(1) + "(")));
                out.add(new Mutant(Kind.SUPPORT, module + "." + m.group(1), file, mutated, List.copyOf(users)));
            }
        }

        // The emitted transitions' requires: expect or { <cond>, fail @"<key>", }.
        Pattern req = Pattern.compile("(?m)^(\\s*)expect or \\{\\n(\\s*)(.+),\\n(\\s*)fail @\"([^\"]*)\",");
        for (String c : contracts) {
            String file;
            try (Stream<Path> s = Files.walk(PROJECT.resolve("lib"))) {
                file = s.filter(p -> p.endsWith(Path.of(AikenParityTest.module(c), "transitions.ak"))).findFirst()
                        .map(p -> PROJECT.relativize(p).toString().replace('\\', '/')).orElseThrow();
            } catch (IOException e) {
                throw new UncheckedIOException(e);
            }
            String text = read(PROJECT.resolve(file));
            Matcher m = req.matcher(text);
            int n = 0;
            while (m.find()) {
                n++;
                String mutated = text.substring(0, m.start(3)) + "True" + text.substring(m.end(3));
                out.add(new Mutant(Kind.REQUIRE, c + " require #" + n + " \"" + m.group(5) + "\": " + m.group(3), file, mutated, List.of(c)));
            }
        }
        return out;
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
        Files.writeString(dir.resolve(m.file()), m.source());
        // Without -D: a mutant may leave an argument unused (a warning), which is not what is being tested.
        var run = cc.run(dir, List.of("build", "-t", "silent"));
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

    static void deleteTree(Path root) throws IOException {
        try (Stream<Path> s = Files.walk(root)) {
            for (Path p : s.sorted(java.util.Comparator.reverseOrder()).toList()) Files.deleteIfExists(p);
        }
    }
}
