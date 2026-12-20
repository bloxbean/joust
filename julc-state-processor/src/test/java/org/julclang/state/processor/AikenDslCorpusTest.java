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
import java.util.Map;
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
            ownValueBeforeFunds(c, gen.source());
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
     * Review R2 on #243, tightened by review r7 on #238 (C22): the transitions take the plain state with no entry decode
     * of their own (AikenStateEvidencePlainTest measures that), so the composed validator must bind every state it hands
     * to a transition by a typed decode first. The state argument of each {@code transitions.<fn>(..)} call (a method or an
     * invariant taking the state) is a name whose most recent binding visible from the call (same handler, same arm or an
     * enclosing block) is one of:
     * <ul>
     *   <li>the own state's typed extraction, exactly {@code expect <x>: State = instance.inline_datum(own.output)};</li>
     *   <li>a transition's result, {@code let <x>[: T] = transitions.<fn>(..)};</li>
     *   <li>the state of a transition's result record, {@code let <x>: State = <r>.state}, where {@code r} is itself bound
     *   to a transition's result.</li>
     * </ul>
     * A contract with spend methods (an action or destroy taking the state) must have a spend handler.
     */
    static void statesAreBoundTypedFirst(String contract, AikenBindingReader.Binding b, String ak) {
        var withState = new java.util.LinkedHashMap<String, Integer>();
        boolean spends = false;
        for (var m : b.methods()) {
            for (int i = 0; i < m.params().size(); i++) {
                if (m.params().get(i).role().equals("state")) {
                    withState.put(m.function(), i);
                    if (!m.kind().equals("view")) spends = true;
                }
            }
        }
        for (var inv : b.invariants()) withState.put(inv.function(), 0);
        if (spends) assertTrue(java.util.regex.Pattern.compile("\\bspend\\(").matcher(ak).find(), contract + ": spend methods need a spend handler");
        int calls = statesBound(contract, withState, ak);
        if (spends) assertTrue(calls > 0, contract + ": a transition taking the state is called");
        var spendFns = new java.util.LinkedHashMap<String, Integer>();
        for (var m : b.methods()) {
            if (m.kind().equals("view")) continue;
            for (int i = 0; i < m.params().size(); i++) if (m.params().get(i).role().equals("state")) spendFns.put(m.function(), i);
        }
        spendStatesAreTheOwnState(contract, spendFns, ak);
        protectedNamesAreBoundOnlyTheirWay(contract, ak);
        statesHandedOnAreTyped(contract, ak);
    }

    /**
     * Codex C28: in an asset-aware spend arm the own value is decoded (and forced) before the funds' inputs, the offer
     * and the deposits in, as JuLC computes {@code inValue} before {@code fundsLocal}.
     */
    static void ownValueBeforeFunds(String contract, String ak) {
        String code = withoutComments(ak);
        var arm = java.util.regex.Pattern.compile("(?m)^        Call\\w+ .*-> \\{$").matcher(code);
        var starts = new ArrayList<Integer>();
        while (arm.find()) starts.add(arm.start());
        starts.add(code.length());
        for (int k = 0; k + 1 < starts.size(); k++) {
            String body = code.substring(starts.get(k), starts.get(k + 1));
            int own = body.indexOf("let in_value = effects.ledger(own.output.value)\n");
            for (String funds : List.of("let offered_in", "let deposits_in")) {
                int f = body.indexOf(funds);
                if (f < 0) continue;
                assertTrue(own >= 0 && own < f, contract + ": the own value is decoded before `" + funds + "`\n" + body);
                assertTrue(java.util.regex.Pattern.compile("let in_value = effects\\.ledger\\(own\\.output\\.value\\)\n\\s*expect j__seq\\(in_value\\)\n")
                        .matcher(body).find(), contract + ": in_value forced at once\n" + body);
            }
        }
    }

    /** The own state's typed extraction: the one way the spend handler binds {@code current}. */
    static final String OWN_STATE = "expect current: State = instance.inline_datum(own.output)";

    /**
     * Codex C27 on #238: each spend transition (an action or destroy taking the state) gets the own state itself: its
     * state argument is {@code current}, whose most recent visible binding is the typed extraction of the own input's
     * inline datum (never an initializer's result, a projection or the handler's datum argument).
     */
    static void spendStatesAreTheOwnState(String contract, Map<String, Integer> spendFns, String ak) {
        String code = withoutComments(ak);
        int[] block = blocks(code);
        int[] parent = parents(code);
        for (var e : spendFns.entrySet()) {
            var m = java.util.regex.Pattern.compile("\\btransitions\\." + e.getKey() + "\\(").matcher(code);
            while (m.find()) {
                List<String> args = arguments(code, m.end());
                String where = contract + " " + e.getKey() + "(" + String.join(", ", args) + ")";
                String arg = args.get(e.getValue());
                // M3: a batch step's state is j__step's `s: State`, the fold's state from j__batch's `current: State`,
                // which the Batch arm passes from OWN_STATE (AikenTypedReads checks the j__batch call).
                int step = code.lastIndexOf("\nfn j__step(", m.start());
                if (arg.equals("s") && step >= 0 && code.indexOf("\n}\n", step) > m.start() && code.startsWith("\nfn j__step(s: State,", step)) {
                    continue;
                }
                assertEquals("current", arg, where + ": a spend transition takes the own state");
                // M3: an owned object's or a keyed node's own state is the value of its typed Holding (m3StateBinding).
                if (m3StateBinding(code, block, parent, "current", m.start())) continue;
                assertEquals(OWN_STATE, visibleBinding(code, block, parent, "current", m.start()),
                        where + ": the own state is its typed extraction");
            }
        }
    }

    /** M3: an object's or a keyed node's state destructured from the arm's typed Holding. */
    static final String HELD_STATE = "(let|expect) (Holding(_[A-Z]\\w*)?|Keyed_[A-Z]\\w*) \\{ instance: (held_instance|_), "
            + "(next: _, linked_at: _, )?value: current \\} = held";

    /** The names a state, or the result a state is projected from, is bound to. */
    static final List<String> PROTECTED = List.of("current", "next", "initial", "result");

    /**
     * Codex C27: a protected name is bound only in the generator's typed forms, and never by a pattern (a destructuring
     * such as {@code expect Some(current) = datum} would shadow the typed binding without naming it plainly). Each
     * {@code let} or {@code expect} whose pattern mentions a protected name must be exactly one of: the own state's
     * extraction ({@code current}); a transition's result or its {@code .state} ({@code next}, {@code initial}); a
     * transition's result ({@code result}).
     */
    static void protectedNamesAreBoundOnlyTheirWay(String contract, String ak) {
        String code = withoutComments(ak);
        var lines = java.util.regex.Pattern.compile("(?m)^\\s*((let|expect)\\s+(.+?)\\s+=\\s+(.*))$").matcher(code);
        while (lines.find()) {
            String line = lines.group(1).strip(), pattern = lines.group(3);
            String plain = pattern.replaceAll("^([a-z_][a-z0-9_]*)\\s*:.*$", "$1");   // `x: Type` binds x
            var names = new ArrayList<String>();
            var id = java.util.regex.Pattern.compile("(?<![A-Za-z0-9_.])([a-z_][a-z0-9_]*)\\b(?!\\s*:)").matcher(
                    plain.equals(pattern) ? pattern : plain);
            while (id.find()) names.add(id.group(1));
            for (String name : PROTECTED) {
                if (!names.contains(name)) continue;
                String where = contract + ": `" + line + "`";
                // M3: an owned object's or a keyed node's state, destructured from the arm's typed Holding (`held`, whose
                // binding m3StateBinding checks at each transition call): the one pattern that may bind `current`.
                if (name.equals("current") && line.matches(HELD_STATE)) continue;
                assertEquals(name, plain, where + " binds " + name + " by a pattern");
                boolean ok = switch (name) {
                    case "current" -> line.equals(OWN_STATE);
                    // M3: an owned object's next state has its own type.
                    case "next" -> line.matches("let next: (State|[A-Z]\\w*) = (transitions\\.\\w+\\(.*|result\\.state)");
                    case "initial" -> line.matches("let " + name + ": State = (transitions\\.\\w+\\(.*|result\\.state)");
                    default -> line.matches("let result(: [A-Za-z_][\\w.]*)? = transitions\\.\\w+\\(.*");
                };
                assertTrue(ok, where + " binds " + name + " only in its typed form");
            }
        }
    }

    /**
     * Fable V16 on #238: the states the arm checks against the outputs are typed too. Every binding of {@code current},
     * {@code next} and {@code initial} is one of the generator's typed forms (the own state's typed extraction; a
     * transition's result, or the state of one), and every state handed to {@code instance.continues} or
     * {@code j__settle} is the arm's {@code next}, whose most recent visible binding is typed.
     */
    static void statesHandedOnAreTyped(String contract, String ak) {
        String code = withoutComments(ak);
        int[] block = blocks(code);
        int[] parent = parents(code);
        var bindings = java.util.regex.Pattern.compile("(?m)^\\s*((?:let|expect) (current|next|initial)\\b.*)$").matcher(code);
        while (bindings.find()) {
            String line = bindings.group(1).strip(), name = bindings.group(2);
            assertTrue(acceptedStateBinding(code, block, parent, line, name, bindings.start(1)),
                    contract + ": `" + line + "` binds a state by its typed decode or a transition");
        }
        var handed = java.util.regex.Pattern.compile("\\b(instance\\.continues|j__settle)\\(").matcher(code);
        while (handed.find()) {
            List<String> args = arguments(code, handed.end());
            if (args.get(0).equals("self: Transaction")) continue;   // j__settle's definition
            String arg = args.get(handed.group(1).equals("j__settle") ? 5 : 4);
            if (handed.group(1).equals("j__settle") && arg.equals("0")) continue;   // a destroy: no next state
            String where = contract + " " + handed.group(1) + "(" + String.join(", ", args) + ")";
            // M3: an object continues as its Holding built from the arm's next (the instance kept, or a move's destination).
            var holding = java.util.regex.Pattern.compile("[A-Z]\\w* \\{ instance: [a-z_]+, value: (\\w+) \\}").matcher(arg);
            if (holding.matches()) arg = holding.group(1);
            // ADR-0004: a batch continues with its fold's state, typed by the fold (j__batch's `current: State`, each step's
            // State result); the arm hands j__batch the state read by `expect current: State` (AikenTypedReads).
            int batch = code.lastIndexOf("\nfn j__batch(", handed.start());
            if (arg.equals("state") && batch >= 0 && code.indexOf("\n}\n", batch) > handed.start()
                    && code.substring(batch, handed.start()).contains("  current: State,\n")
                    && code.substring(batch, handed.start()).contains("let (state, balance, applied, ok) =\n")) continue;
            assertEquals("next", arg, where + ": the state handed on is the arm's next");
            String binding = visibleBinding(code, block, parent, arg, handed.start());
            assertTrue(binding != null && acceptedStateBinding(code, block, parent, binding, arg, handed.start()),
                    where + ": next is bound by a transition, not `" + binding + "`");
        }
    }

    /** The check of {@link #statesAreBoundTypedFirst} on {@code ak}, given each function's state position; returns the calls seen. */
    static int statesBound(String contract, Map<String, Integer> withState, String ak) {
        String code = withoutComments(ak);
        int[] block = blocks(code);
        int[] parent = parents(code);
        int calls = 0;
        for (var e : withState.entrySet()) {
            var m = java.util.regex.Pattern.compile("\\btransitions\\." + e.getKey() + "\\(").matcher(code);
            while (m.find()) {
                List<String> args = arguments(code, m.end());
                String arg = args.get(e.getValue());
                String where = contract + " " + e.getKey() + "(" + String.join(", ", args) + ")";
                assertTrue(arg.matches("[a-z_][a-z0-9_]*"), where + ": the state argument is a name");
                // M3: an object's value destructured from its typed Holding, or a batch step's typed parameter.
                if (m3StateBinding(code, block, parent, arg, m.start())) {
                    calls++;
                    continue;
                }
                String binding = visibleBinding(code, block, parent, arg, m.start());
                assertTrue(binding != null, where + ": " + arg + " is bound before the call");
                assertTrue(acceptedStateBinding(code, block, parent, binding, arg, m.start()),
                        where + ": the state is bound by its typed decode or a transition, not `" + binding + "`");
                calls++;
            }
        }
        return calls;
    }

    static boolean acceptedStateBinding(String code, int[] block, int[] parent, String binding, String arg, int at) {
        if (binding.equals("expect " + arg + ": State = instance.inline_datum(own.output)")) return true;
        if (binding.matches("let " + arg + "(: [A-Za-z_][\\w.]*)? = transitions\\.\\w+\\(.*")) return true;
        // The state of a transition's result record: the contract's State, or (M3) an owned object's own type.
        var record = java.util.regex.Pattern.compile("let " + arg + ": [A-Z]\\w* = ([a-z_][a-z0-9_]*)\\.state").matcher(binding);
        if (record.matches()) {
            String r = visibleBinding(code, block, parent, record.group(1), at);
            return r != null && r.matches("let " + record.group(1) + "(: [A-Za-z_][\\w.]*)? = transitions\\.\\w+\\(.*");
        }
        return false;
    }

    /**
     * M3 (ADR-0003/0012/0016, ADR-0004): {@code name}'s most recent visible binding before {@code at} is a destructuring of
     * the arm's Holding ({@code expect|let <Holding ctor> { .., value: <name> } = held}, after
     * {@code expect held: Holding = instance.inline_datum(own.output)}, and later than any plain binding of the name), or
     * {@code name} is the {@code State} parameter of the batch step {@code j__step} the call is in (AikenTypedReads checks
     * that every j__step call passes a state read by {@code expect current: State} and an intent by {@code expect it: Intent}).
     */
    static boolean m3StateBinding(String code, int[] block, int[] parent, String name, int at) {
        int step = code.lastIndexOf("\nfn j__step(", at);
        if (step >= 0 && code.indexOf("\n}\n", step) > at && code.startsWith("\nfn j__step(" + name + ": State,", step)) return true;
        var visible = new java.util.HashSet<Integer>();
        for (int k = block[at]; k >= 0; k = parent[k]) visible.add(k);
        var d = java.util.regex.Pattern.compile("(?m)^\\s*(?:let|expect) [A-Z]\\w* \\{[^}\n]*\\bvalue: " + name + " \\} = held$").matcher(code);
        int found = -1;
        while (d.find() && d.start() < at) if (visible.contains(block[d.start()])) found = d.start();
        if (found < 0) return false;
        var plain = java.util.regex.Pattern.compile("(?m)^\\s*(?:let|expect) " + name + "(?::[^=]+)? = ").matcher(code);
        while (plain.find() && plain.start() < at) if (visible.contains(block[plain.start()]) && plain.start() > found) return false;
        String held = visibleBinding(code, block, parent, "held", found);
        return "expect held: Holding = instance.inline_datum(own.output)".equals(held);
    }

    /** The most recent binding of {@code name} ({@code let} or {@code expect}, one line) before {@code at} visible from it. */
    static String visibleBinding(String code, int[] block, int[] parent, String name, int at) {
        var visible = new java.util.HashSet<Integer>();
        for (int k = block[at]; k >= 0; k = parent[k]) visible.add(k);
        var m = java.util.regex.Pattern.compile("(?m)^\\s*((?:let|expect) " + name + "(?::[^=]+)? = .*)$").matcher(code);
        String last = null;
        while (m.find() && m.start(1) < at) {
            if (visible.contains(block[m.start(1)])) last = m.group(1).strip();
        }
        return last;
    }

    /** {@code ak} with each comment replaced by spaces (positions kept). */
    static String withoutComments(String ak) {
        var sb = new StringBuilder(ak);
        var m = java.util.regex.Pattern.compile("//[^\\n]*").matcher(ak);
        while (m.find()) for (int k = m.start(); k < m.end(); k++) sb.setCharAt(k, ' ');
        return sb.toString();
    }

    /** For each position, the innermost {@code { }} block holding it (-1: top level); blocks numbered by their opening brace. */
    static int[] blocks(String code) {
        int[] out = new int[code.length() + 1];
        var stack = new java.util.ArrayDeque<Integer>();
        int n = 0;
        for (int k = 0; k < code.length(); k++) {
            char ch = code.charAt(k);
            if (ch == '{') stack.push(n++);
            out[k] = stack.isEmpty() ? -1 : stack.peek();
            if (ch == '}' && !stack.isEmpty()) stack.pop();
        }
        out[code.length()] = -1;
        return out;
    }

    /** Each block's enclosing block (-1: top level). */
    static int[] parents(String code) {
        var parent = new ArrayList<Integer>();
        var stack = new java.util.ArrayDeque<Integer>();
        for (int k = 0; k < code.length(); k++) {
            char ch = code.charAt(k);
            if (ch == '{') {
                parent.add(stack.isEmpty() ? -1 : stack.peek());
                stack.push(parent.size() - 1);
            } else if (ch == '}' && !stack.isEmpty()) {
                stack.pop();
            }
        }
        return parent.stream().mapToInt(Integer::intValue).toArray();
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

    // ---- C22: the structural checks refuse a validator that hands a state to a transition without its typed decode

    static final String ARMS = """
            validator v {
              spend(
                datum: Option<State>,
                redeemer: Calls,
                own_ref: OutputReference,
                self: Transaction,
              ) {
                let datum_argument: Data = datum
                expect instance.datum_option_ok(datum_argument)
                expect Some(own) = list.foldl(self.inputs, None, fn(i, r) { if i.output_reference == own_ref { Some(i) } else { r } })
                let policy = instance.credential_hash(own.output.address)
                %STATE%
                when redeemer is {
                  Bump -> {
                    %ARM%
                    let next: State = transitions.bump(current)
                    expect j__seq(next)
                    True
                  }
                  Close -> {
                    let after = transitions.close(%CLOSE%)
                    True
                  }
                }
              }
            }
            """;

    static final Map<String, Integer> ARM_FNS = Map.of("bump", 0, "close", 0);

    static String arms(String state, String arm, String close) {
        return ARMS.replace("%STATE%", state).replace("%ARM%", arm).replace("%CLOSE%", close);
    }

    @Test
    void theStructuralCheck_acceptsTheTypedDecodeAndTransitionResults() {
        assertEquals(2, statesBound("ok", ARM_FNS, arms("expect current: State = instance.inline_datum(own.output)", "", "current")));
        // A transition's result handed on.
        assertEquals(3, statesBound("ok", ARM_FNS, arms("expect current: State = instance.inline_datum(own.output)",
                "let mid = transitions.bump(current)", "current")));
    }

    @Test
    void theStructuralCheck_refusesAConstructedState() {
        // Codex's C22 mutation: the own state built, not decoded.
        AssertionError e = org.junit.jupiter.api.Assertions.assertThrows(AssertionError.class,
                () -> statesBound("mutated", ARM_FNS, arms("let current: State = State { n: 0 }", "", "current")));
        assertTrue(e.getMessage().contains("typed decode"), e.getMessage());
        // A typed `let` of something else, or an untyped local.
        org.junit.jupiter.api.Assertions.assertThrows(AssertionError.class,
                () -> statesBound("mutated", ARM_FNS, arms("let current: State = own.output.datum", "", "current")));
        org.junit.jupiter.api.Assertions.assertThrows(AssertionError.class,
                () -> statesBound("mutated", ARM_FNS, arms("let current = instance.inline_datum(own.output)", "", "current")));
        // A later rebinding shadows the decode: the most recent binding counts.
        org.junit.jupiter.api.Assertions.assertThrows(AssertionError.class,
                () -> statesBound("mutated", ARM_FNS, arms("expect current: State = instance.inline_datum(own.output)",
                        "let current: State = State { n: 0 }", "current")));
    }

    static final String HANDED = """
            validator v {
              spend(datum: Option<State>, redeemer: Calls, own_ref: OutputReference, self: Transaction) {
                expect current: State = instance.inline_datum(own.output)
                %EXTRA%
                when redeemer is {
                  Bump -> {
                    let next: State = transitions.bump(current)
                    instance.continues(self, own, policy, id, next, in_lovelace, min_ada, max_datum_bytes)
                  }
                  Take -> {
                    let result: Outcome = transitions.take(current)
                    %NEXT%
                    j__settle(self, own, policy, id, in_value, next, False, 0, [])
                  }
                }
              }
            }
            """;

    static String handed(String extra, String next) {
        return HANDED.replace("%EXTRA%", extra).replace("%NEXT%", next);
    }

    @Test
    void theStructuralCheck_refusesAStateHandedOnUntyped() {
        statesHandedOnAreTyped("ok", handed("", "let next: State = result.state"));
        // Fable's V16 mutations: the Take arm's next taken raw (the Bump arm's typed next does not reach it) ...
        org.junit.jupiter.api.Assertions.assertThrows(AssertionError.class,
                () -> statesHandedOnAreTyped("mutated", handed("", "let next = j__raw(result)")));
        org.junit.jupiter.api.Assertions.assertThrows(AssertionError.class,
                () -> statesHandedOnAreTyped("mutated", handed("", "")));
        // ... and a second binding of current after the typed one.
        org.junit.jupiter.api.Assertions.assertThrows(AssertionError.class,
                () -> statesHandedOnAreTyped("mutated", handed("let current = datum", "let next: State = result.state")));
        org.junit.jupiter.api.Assertions.assertThrows(AssertionError.class,
                () -> statesBound("mutated", Map.of("take", 0, "bump", 0), handed("let current = datum", "let next: State = result.state")));
    }

    @Test
    void theStructuralCheck_refusesAnInitializerOrTheDatumArgumentAsTheOwnState() {
        // Codex C27's two mutations of a generated validator.
        String ok = arms("expect current: State = instance.inline_datum(own.output)", "", "current");
        Map<String, Integer> spend = Map.of("bump", 0, "close", 0);
        spendStatesAreTheOwnState("ok", spend, ok);
        protectedNamesAreBoundOnlyTheirWay("ok", ok);
        String init = arms("let current: State = transitions.init(params)", "", "current");
        org.junit.jupiter.api.Assertions.assertThrows(AssertionError.class, () -> spendStatesAreTheOwnState("mutated", spend, init));
        org.junit.jupiter.api.Assertions.assertThrows(AssertionError.class, () -> protectedNamesAreBoundOnlyTheirWay("mutated", init));
        String shadowed = arms("expect current: State = instance.inline_datum(own.output)\n    expect Some(current) = datum", "", "current");
        org.junit.jupiter.api.Assertions.assertThrows(AssertionError.class, () -> protectedNamesAreBoundOnlyTheirWay("mutated", shadowed));
        // A projection handed to a spend transition, and a destructured result.
        String projected = arms("expect current: State = instance.inline_datum(own.output)", "", "next");
        org.junit.jupiter.api.Assertions.assertThrows(AssertionError.class, () -> spendStatesAreTheOwnState("mutated", spend, projected));
        String destructured = arms("expect current: State = instance.inline_datum(own.output)\n    let (result, x) = (datum, 1)", "", "current");
        org.junit.jupiter.api.Assertions.assertThrows(AssertionError.class, () -> protectedNamesAreBoundOnlyTheirWay("mutated", destructured));
    }

    @Test
    void theStructuralCheck_respectsArmScope() {
        // The decode in the Bump arm does not reach the Close arm.
        org.junit.jupiter.api.Assertions.assertThrows(AssertionError.class,
                () -> statesBound("scoped", ARM_FNS, arms("", "expect current: State = instance.inline_datum(own.output)", "current")));
        // Nor does a transition's result bound in another arm.
        org.junit.jupiter.api.Assertions.assertThrows(AssertionError.class,
                () -> statesBound("scoped", ARM_FNS, arms("expect current: State = instance.inline_datum(own.output)", "", "next")));
    }

    /**
     * Codex D4 / review V13 (m1c 30092353, 331a1c71): the spend handler checks its datum argument's Option shape first, as
     * JuLC's boundary does, and takes the policy by credentialHash (either kind's hash, the address read by position);
     * the continuing output's reference script is read first (tag only).
     */
    static void spendPreambleIsJulcsBoundary(String contract, String ak) {
        if (!java.util.regex.Pattern.compile("\\bspend\\(").matcher(ak).find()) return;   // statesAreBoundTypedFirst requires it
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
