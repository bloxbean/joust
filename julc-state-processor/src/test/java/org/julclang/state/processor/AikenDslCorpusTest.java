package org.julclang.state.processor;

import org.julclang.state.dsl.JscMain;
import org.julclang.state.processor.gen.AikenBindingReader;
import org.julclang.state.processor.gen.AikenValidatorGenerator;
import org.julclang.state.processor.gen.ValidatorGenerator;
import org.julclang.state.processor.ir.ContractIR;
import org.junit.jupiter.api.Test;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.TreeSet;
import java.util.regex.Pattern;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * ADR-0026 M2 end to end: the real {@code .jsc} contracts of examples/dsl the Aiken backend builds (M1's, M2's and the
 * early M3 ones), through {@code JscMain --onchain aiken} and then the processor with the Aiken compiler: every contract's
 * Aiken validator builds, and passes the wire check and I3.
 */
class AikenDslCorpusTest {

    static final Path EXAMPLES = Path.of("../examples/dsl/src/main/jsc/org/julclang/state/examples/dsl");
    static final Path GOLDEN = Path.of("../julc-state-dsl/src/test/resources/aiken/golden");
    static final List<String> CORPUS = List.of("Counter2", "Pledges", "Vectors", "Vault", "Escrow", "Oracle", "Guards", "Branches",
            "Crowdfund", "StdBytes", "Coins", "Wards", "Dex", "Pot", "Council", "Ratio", "Stash", "StashReader", "Tips", "Tipper",
            "Stall", "Kiosk", "Inbox", "Treasury");

    @Test
    void theCorpus_buildsWithAiken() throws Exception {
        Path aiken = AikenTestSupport.aiken();
        Path dir = AikenTestSupport.tempDir("joust-aiken-corpus-");
        Path src = dir.resolve("src/org/julclang/state/examples/dsl");
        Files.createDirectories(src);
        // Each contract with its committed ABI manifest.
        for (String c : CORPUS) {
            Files.copy(EXAMPLES.resolve(c + ".jsc"), src.resolve(c + ".jsc"));
            if (Files.exists(EXAMPLES.resolve(c + ".abi.json"))) Files.copy(EXAMPLES.resolve(c + ".abi.json"), src.resolve(c + ".abi.json"));
        }
        Path java = dir.resolve("java"), emitted = dir.resolve("aiken"), work = dir.resolve("work");
        Files.createDirectories(work);
        int rc = JscMain.run(new String[]{dir.resolve("src").toString(), java.toString(), "--onchain", "aiken", "--aiken-out", emitted.toString()});
        assertEquals(0, rc, "jsc --onchain aiken");
        var sources = new ArrayList<javax.tools.JavaFileObject>();
        try (Stream<Path> s = Files.walk(java)) {
            for (Path p : s.filter(p -> p.toString().endsWith(".java")).toList()) {
                sources.add(AikenTestSupport.source(java.relativize(p).toString(), Files.readString(p)));
            }
        }
        var r = AikenTestSupport.compile(sources, List.of("-Ajoust.onchain=aiken", "-Ajoust.aiken.emitted=" + emitted,
                "-Ajoust.aiken.compiler=" + aiken, "-Ajoust.aiken.work=" + work));
        assertTrue(r.success(), String.join("\n", r.errors()));
        // Every contract got its Aiken validator, and the generator's checks are the recorded ones (I3), per arm.
        var irs = AikenTestSupport.irs(sources);
        for (String c : CORPUS) {
            assertTrue(Files.exists(r.out().resolve("META-INF/plutus/" + c + "Validator.plutus.json")), c);
            ContractIR ir = irs.get(c);
            String fqcn = "org.julclang.state.examples.dsl." + c;
            var binding = AikenBindingReader.parse(Files.readAllBytes(emitted.resolve(AikenBindingReader.path(fqcn))));
            var gen = AikenValidatorGenerator.generate(ir, binding, false);
            var recorded = ValidatorGenerator.checks(ir);
            assertEquals(recorded.keySet(), gen.emitted().keySet(), c);
            for (var e : recorded.entrySet()) {
                assertEquals(new TreeSet<>(e.getValue()), new TreeSet<>(gen.emitted().get(e.getKey())), c + " " + e.getKey());
            }
            statesAreBoundTypedFirst(c, binding, gen.source());
            spendPreambleIsJulcsBoundary(c, gen.source());
        }
    }

    /**
     * #243 C8/R7: every contract of examples/dsl the Aiken backend lowers (the purpose contracts included), through
     * {@code JscMain --onchain aiken} and the processor: each binding passes the reader's structure check against the one
     * library-type table, and each composed validator builds with I3 per arm.
     */
    @Test
    void everyExample_buildsWithAiken() throws Exception {
        Path aiken = AikenTestSupport.aiken();
        Path dir = AikenTestSupport.tempDir("joust-aiken-all-");
        Path src = dir.resolve("src/org/julclang/state/examples/dsl");
        Files.createDirectories(src);
        // The contracts the Aiken backend lowers: the dsl's golden set (one directory per contract); the others need M4
        // (BigMap) or a Java library.
        var all = new ArrayList<String>();
        try (Stream<Path> s = Files.list(GOLDEN)) {
            s.filter(Files::isDirectory).map(p -> p.getFileName().toString()).sorted().forEach(all::add);
        }
        assertTrue(all.size() >= 54, "golden contracts: " + all.size());
        for (String c : all) {
            Files.copy(EXAMPLES.resolve(c + ".jsc"), src.resolve(c + ".jsc"));
            if (Files.exists(EXAMPLES.resolve(c + ".abi.json"))) Files.copy(EXAMPLES.resolve(c + ".abi.json"), src.resolve(c + ".abi.json"));
        }
        Path java = dir.resolve("java"), emitted = dir.resolve("aiken"), work = dir.resolve("work");
        Files.createDirectories(work);
        int rc = JscMain.run(new String[]{dir.resolve("src").toString(), java.toString(), "--onchain", "aiken", "--aiken-out", emitted.toString()});
        assertEquals(0, rc, "jsc --onchain aiken");
        var sources = new ArrayList<javax.tools.JavaFileObject>();
        try (Stream<Path> s = Files.walk(java)) {
            for (Path p : s.filter(p -> p.toString().endsWith(".java")).toList()) {
                sources.add(AikenTestSupport.source(java.relativize(p).toString(), Files.readString(p)));
            }
        }
        // -Ajulc.blueprint=false: contracts with vote and propose handlers (the CIP-57 vocabulary gap, ADR-0010).
        var r = AikenTestSupport.compile(sources, List.of("-Ajoust.onchain=aiken", "-Ajoust.aiken.emitted=" + emitted,
                "-Ajoust.aiken.compiler=" + aiken, "-Ajoust.aiken.work=" + work, "-Ajulc.blueprint=false"));
        assertTrue(r.success(), String.join("\n", r.errors()));
        var irs = AikenTestSupport.irs(sources);
        var bindings = new ArrayList<Path>();
        try (Stream<Path> s = Files.walk(emitted)) {
            s.filter(p -> p.toString().endsWith(".aiken.json")).sorted().forEach(bindings::add);
        }
        int purposes = 0;
        var untyped = new ArrayList<String>();
        int[] reads = {0};
        boolean sanity = false;
        for (Path f : bindings) {
            var binding = AikenBindingReader.parse(Files.readAllBytes(f));
            String c = binding.contract().substring(binding.contract().lastIndexOf('.') + 1);
            ContractIR ir = irs.get(c);
            assertTrue(ir != null, c);
            assertTrue(Files.exists(r.out().resolve("META-INF/plutus/" + c + "Validator.plutus.json")), c);
            if (!ir.purposes().isEmpty()) purposes++;
            var gen = AikenValidatorGenerator.generate(ir, binding, false);
            var recorded = ValidatorGenerator.checks(ir);
            assertEquals(recorded.keySet(), gen.emitted().keySet(), c);
            for (var e : recorded.entrySet()) {
                assertEquals(new TreeSet<>(e.getValue()), new TreeSet<>(gen.emitted().get(e.getKey())), c + " " + e.getKey());
            }
            // m2b's structural gates (#238 r7) on every M3 arm: typed state reads, JuLC's spend boundary, tag-only reads.
            statesAreBoundTypedFirst(c, binding, gen.source());
            spendPreambleIsJulcsBoundary(c, gen.source());
            // R6 (#243 r2): every state, purpose argument and intent a transition receives was read with a typed expect.
            for (String problem : AikenTypedReads.check(gen.source(), binding, reads)) untyped.add(c + ": " + problem);
            // The check bites: the same source with its first typed state read made an unchecked binding is refused.
            for (String typed : List.of("expect current: State = ", "expect held: Holding = ", "expect shared: State = ")) {
                if (gen.source().contains(typed)) {
                    String weakened = gen.source().replaceFirst(Pattern.quote(typed),
                            typed.replace("expect", "let").replaceAll(": \\w+ = ", ": Data = "));
                    assertTrue(!AikenTypedReads.check(weakened, binding, new int[1]).isEmpty(), c + ": the check misses a weakened " + typed);
                    sanity = true;
                }
            }
        }
        assertEquals(List.of(), untyped);
        assertTrue(sanity && reads[0] > 100, "typed reads checked: " + reads[0]);
        System.out.println("[aiken] typed reads: " + reads[0] + " transition arguments, each bound by its typed read");
        System.out.println("[aiken] every example: " + bindings.size() + " bindings, " + purposes + " with purpose handlers");
        assertEquals(all.size(), bindings.size(), "a binding per contract");
        assertTrue(purposes >= 11, purposes + " with purposes");
    }

    /**
     * Review R2 on #243: the transitions take the plain state with no entry decode of their own (AikenStateEvidencePlainTest
     * measures that), so the composed validator must bind every state it hands to a transition by a typed {@code expect}
     * first: the state argument of each {@code transitions.<fn>(..)} call is a name bound before it in the same handler by
     * {@code expect <name>: State = ..}, or the result of an earlier transition (typed by Aiken). A generator change that
     * passes the inline datum, a cast or an untyped local fails here.
     */
    static void statesAreBoundTypedFirst(String contract, AikenBindingReader.Binding b, String ak) {
        var withState = new java.util.LinkedHashMap<String, Integer>();
        for (var m : b.methods()) {
            for (int i = 0; i < m.params().size(); i++) if (m.params().get(i).role().equals("state")) withState.put(m.function(), i);
        }
        for (var inv : b.invariants()) withState.put(inv.function(), 0);
        int calls = 0;
        for (var e : withState.entrySet()) {
            var m = java.util.regex.Pattern.compile("transitions\\." + e.getKey() + "\\(").matcher(ak);
            while (m.find()) {
                List<String> args = arguments(ak, m.end());
                String arg = args.get(e.getValue());
                String where = contract + " " + e.getKey() + "(" + String.join(", ", args) + ")";
                assertTrue(arg.matches("[a-z_][a-z0-9_]*"), where + ": the state argument is a name");
                int handler = -1;
                for (String h : List.of("spend", "mint", "withdraw", "publish", "vote", "propose")) {
                    handler = Math.max(handler, ak.lastIndexOf("\n  " + h + "(", m.start()));
                }
                // ADR-0004: a batch step's state is its parameter; AikenTypedReads checks that each j__step call passes a
                // state read with `expect current: State` (and the intent with `expect it: Intent`).
                int step = ak.lastIndexOf("\nfn j__step(", m.start());
                boolean inStep = step > handler;
                if (inStep) handler = step;
                String before = ak.substring(Math.max(handler, 0), m.start());
                if (inStep && before.startsWith("\nfn j__step(" + arg + ": State,")) {
                    calls++;
                    continue;
                }
                // M3 (ADR-0003/0012/0016): an object's value is destructured from a Holding read with a typed expect.
                boolean typed = before.contains("expect " + arg + ": State = ")
                        || (before.contains("expect held: Holding = ")
                            && java.util.regex.Pattern.compile("\\b(?:value|object): " + arg + " \\} = held\\b").matcher(before).find());
                // A transition's result (M3: an object made by a create, typed by its own type, or its Step's state).
                boolean result = java.util.regex.Pattern.compile("\\blet " + arg + "(?:: [A-Z]\\w*)? = (?:transitions\\.|result\\.state\\b)")
                        .matcher(before).find()
                        || java.util.regex.Pattern.compile("\\blet " + arg + ": State = ").matcher(before).find();
                assertTrue(typed || result, where + ": the state is bound by a typed expect before the call\n" + before);
                calls++;
            }
        }
        if (b.methods().stream().anyMatch(m -> m.params().stream().anyMatch(p -> p.role().equals("state")))) {
            assertTrue(calls > 0, contract + ": a transition taking the state is called");
        }
    }

    /** The top-level arguments of a call whose opening parenthesis ends at {@code from}. */
    static List<String> arguments(String s, int from) {
        var out = new ArrayList<String>();
        int depth = 0, start = from;
        for (int i = from; i < s.length(); i++) {
            char ch = s.charAt(i);
            if (ch == '(' || ch == '[' || ch == '{') depth++;
            else if ((ch == ')' || ch == ']' || ch == '}') && depth > 0) depth--;
            else if (ch == ',' && depth == 0) { out.add(s.substring(start, i).strip()); start = i + 1; }
            else if (ch == ')') { if (!s.substring(start, i).isBlank()) out.add(s.substring(start, i).strip()); return out; }
        }
        throw new IllegalStateException("unclosed call at " + from);
    }

    /**
     * Codex D4 / review V13 (m1c 30092353, 331a1c71): the spend handler checks its datum argument's Option shape first, as
     * JuLC's boundary does, and takes the policy by credentialHash (either kind's hash, the address read by position);
     * the continuing output's reference script is read first (tag only).
     */
    static void spendPreambleIsJulcsBoundary(String contract, String ak) {
        if (!ak.contains("  spend(\n")) return;
        assertTrue(ak.contains("  spend(\n    datum: Option<State>,\n") || ak.contains("spend(\n  datum: Option<State>,\n"), contract + ": datum argument");
        int sig = ak.indexOf("self: Transaction,\n", ak.indexOf("spend(\n"));
        String body = ak.substring(sig);
        int check = body.indexOf("let datum_argument: Data = datum\n");
        int ok = body.indexOf("expect instance.datum_option_ok(datum_argument)\n");
        int own = body.indexOf("expect Some(own) = ");
        int policy = body.indexOf("let policy = instance.credential_hash(own.output.address)\n");
        assertTrue(check >= 0 && ok > check && own > ok && policy > own, contract + ": the spend preamble\n" + body.substring(0, Math.min(800, body.length())));
        assertTrue(!ak.contains("payment_credential"), contract + ": no address read by Aiken's two-way match");
        assertTrue(!ak.contains("reference_script == None"), contract + ": the reference script read by tag");
    }
}
