package org.julclang.state.examples.dsl;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.*;

/**
 * ADR-0026 D10 rule 9 (r6, the static reader allow-list). Every call of a stdlib module that can read transaction data
 * ({@code aiken/collection/list}, {@code pairs}, {@code dict}, and the {@code cardano/*} modules), and every comparison
 * with {@code []}, in the support library ({@code lib/joust/*.ak}, tests left out) and in the generated modules
 * (validators and transitions) of the kept project, must be on {@link #ALLOW}, each entry with its reason. An entry for
 * a known early-exit or ordered reader ({@code list.any/all/find/has/count/at/is_empty}, {@code pairs.get_first/has_key},
 * {@code transaction.find_input}, {@code assets.tokens/quantity_of/lovelace_of/policies}, {@code dict.*}) and for a
 * comparison with {@code []} must cite the JuLC line that reads the same way ({@code <File>.java:<line>}), or say that
 * what it reads is not transaction data. An entry that matches nothing fails (stale).
 *
 * <p>Keys: {@code <file>|<function>|<module.call>} for the support library ({@code <file>} relative to the project);
 * {@code validators|<function or handler>|<call>} for the generated validators (any contract; the call site's top-level function or
 * validator handler, #262 C321) and {@code transitions|*|<call>} for the generated transitions (any contract, any function).
 * A comparison is {@code <file>|<function>|[]:<the compared expression>}.
 */
class AikenReaderAllowListTest {

    static final Pattern EARLY = Pattern.compile("aiken/collection/list\\.(any|all|find|has|count|at|is_empty)|aiken/collection/pairs\\.(get_first|has_key)"
            + "|cardano/transaction\\.find_input|cardano/assets\\.(tokens|quantity_of|lovelace_of|policies)|aiken/collection/dict\\..*|\\[\\]:.*");
    static final Pattern CITATION = Pattern.compile("\\w+\\.java:\\d+|not transaction data");

    static final String VG = "ValidatorGenerator.java:";
    static final String JE = "JavaEmitter.java:";
    static final String JSC = "not transaction data: a transition reads its state, arguments, params and Ctx (the .jsc semantics' values), never"
            + " the transaction; ";

    static final String FIXTURE = "not transaction data: a private test fixture, called only by its module's tests: ";

    static final Map<String, String> ALLOW = new LinkedHashMap<>();

    static void allow(String key, String why) {
        assertNull(ALLOW.put(key, why), "twice: " + key);
    }

    static {
        // context.ak
        allow("lib/joust/context.ak|signed_by|aiken/collection/list.foldl", "ContextsLib.java:109 (julc-stdlib) signedBy reads every signatory; a fold");
        // instance.ak
        allow("lib/joust/instance.ak|only_burns|aiken/collection/list.foldl", VG + "2403 onlyBurns reads every token of the policy");
        allow("lib/joust/instance.ak|only_burns|[]:tokens != [] && all_burn", VG + "2403 a decoded token list tested for emptiness and folded"
                + " (all_burn) by the same code: its decode cannot be dropped (D12)");
        allow("lib/joust/instance.ak|seed_consumed|aiken/collection/list.foldl", VG + "2376 seedConsumed reads every input");
        allow("lib/joust/instance.ak|unique_output_with|aiken/collection/list.filter", VG + "2445 uniqueOutputWith reads every output's value");
        // The scanner resolves `address.x` to the module alias `address` (cardano/address) and fails closed: here the
        // parameter `address` shadows it, and the reference is a field of the Address argument, not a module function.
        allow("lib/joust/instance.ak|is_script_address|cardano/address.payment_credential", "not transaction data: a field of the Address"
                + " argument (the parameter `address` shadows the module alias; cardano/address has no such function)");
        allow("lib/joust/instance.ak|has_no_stake_credential|cardano/address.stake_credential", "not transaction data: a field of the Address"
                + " argument (the parameter `address` shadows the module alias; cardano/address has no such function)");
        // M3 (stakeSelf, ADR-0010 I36): the same shadowing. Not a reader: the two fields of the Address argument, then
        // `credential_is_script && credential_hash == policy && stake == self_stake`, short-circuit in that order, as its
        // JuLC twin ValidatorGenerator.java:2462 `isStateAddress(address, policy)` with stakeSelf (AddressLib's switch, then
        // `Builtins.equalsData` on the stake credential).
        allow("lib/joust/instance.ak|is_staked_state_address|cardano/address.payment_credential", "not transaction data: a field of the"
                + " Address argument (the parameter `address` shadows the module alias; cardano/address has no such function)");
        allow("lib/joust/instance.ak|is_staked_state_address|cardano/address.stake_credential", "not transaction data: a field of the"
                + " Address argument (the parameter `address` shadows the module alias; cardano/address has no such function)");
        // bigmap.ak (M4, F42 on ADR r26): the one transaction reader, the map verifier's redeemer by its purpose.
        allow("lib/joust/bigmap.ak|claims|aiken/collection/pairs.get_first", VG + "2366 claims: `tx.redeemers().get(purpose)` with the"
                + " purpose Rewarding(the map verifier's script credential), MapType.get, which returns the first entry with an equal key,"
                + " as pairs.get_first; the redeemers map has one entry per purpose (ledger), so first and only agree on chain");
        // payout.ak
        allow("lib/joust/payout.ak|paid|aiken/collection/list.foldl", VG + "2563 payoutsTagged reads every payout and every output");
        allow("lib/joust/payout.ak|total|aiken/collection/list.foldl", "not transaction data: the transition's payouts");
        // Private test fixtures (#234 final pass D54: the scan reads every declaration but the tests): not pub, defined
        // among the module's tests, called only by them; each builds a transaction or a value and reads none.
        allow("lib/joust/context.ak|signed|cardano/transaction.placeholder", FIXTURE + "a Transaction for the signature and interval tests");
        allow("lib/joust/instance.ak|holding|cardano/assets.from_lovelace", FIXTURE + "the state output's value for the lifecycle tests");
        allow("lib/joust/instance.ak|holding|cardano/assets.add", FIXTURE + "the state output's value for the lifecycle tests");
        allow("lib/joust/instance.ak|spending|cardano/transaction.placeholder", FIXTURE + "a Transaction spending the state for the lifecycle tests");
        allow("lib/joust/payout.ak|paying|cardano/assets.from_lovelace", FIXTURE + "a payout output for the paid tests");
        // generated validators
        allow("validators|spend|aiken/collection/list.foldl", VG + "493 ContextsLib.findOwnInput (julc-stdlib ContextsLib.java:145): every input read, the last match kept, as the fold");
        // #262 C309: the M4 project's generated validators (examples:dsl-aiken-m4).
        allow("validators|vote|aiken/collection/pairs.get_first", VG + "1136 a vote handler's `tx.votes().get(voter)`: MapType.get returns the"
                + " first entry with an equal key, as pairs.get_first; the ledger's votes map has one entry per voter");
        allow("validators|vote|[]:let ok__2 = mine != []", VG + "1137 `!mine.isEmpty()`: this voter's votes, one at least");
        allow("validators|vote|aiken/collection/list.all", VG + "1139 the loop `all = all && decide(...)` over this voter's votes: after the first"
                + " false neither build evaluates a later vote's decide (JuLC's && skips it, list.all stops), and the keys of a map's pairs"
                + " are read alike");
        allow("validators|j__settle|[]:let paid = payouts == [] || payout.paid(self.outputs, own.output_reference, payouts)", VG + "1896 `payouts.isEmpty()"
                + " || payoutsPaid(...)`: the payouts are the transition's result, not transaction data; the outputs are read by payout.paid");
        // generated transitions (.jsc bodies)
        allow("transitions|*|aiken/collection/list.all", JSC + JE + "1817 all is `body && rec`, which stops at the first false, as list.all");
        allow("transitions|*|aiken/collection/list.find", JSC + JE + "1818 find returns at the first match, as list.find");
        allow("transitions|*|aiken/collection/list.has", JSC + JE + "2172 has stops at the first equal element");
        allow("transitions|*|aiken/collection/list.foldl", JSC + "a fold over a .jsc list reads every element on both");
        allow("transitions|*|aiken/collection/list.reverse", JSC + "a list built by a .jsc loop, reversed");
        allow("transitions|*|aiken/collection/list.map", JSC + "a .jsc map reads every element on both");
        // #262 C309: a receiving action's deposits (MapInbox's credit): Funds, which the validator builds before the transition.
        allow("transitions|*|aiken/collection/list.is_empty", JE + "1723 `isEmpty()` (JulcList, a null test of the head), as list.is_empty"
                + " (the deposits, built by the validator from its claims)");
        allow("transitions|*|aiken/collection/list.length", JE + "1722 `size()` walks every element, as list.length (the deposits, built by"
                + " the validator from its claims)");
    }

    @Test
    void everyTransactionReader_isOnTheAllowList_withItsCitation() throws IOException {
        // #262 C309: the M1 kept project (examples:dsl-aiken) and the M4 one (examples:dsl-aiken-m4: its validators,
        // transitions and the .jsc library blocks they hold), each scanned, their modules asserted found.
        var m1 = sources(AikenLegs.keptProject());
        var m4 = sources(m4Project());
        for (String c : System.getProperty("joust.aiken.m4.contracts", "").split(",")) {
            if (c.isBlank()) continue;
            String dir = "org/julclang/state/examples/dsl/" + snake(c);
            assertTrue(m4.containsKey("validators/" + dir + "/script.ak"), "the M4 project's validator of " + c + " was scanned");
            assertTrue(m4.containsKey("lib/" + dir + "/transitions.ak"), "the M4 project's transitions of " + c + " were scanned");
        }
        assertTrue(m4.keySet().stream().filter(k -> k.startsWith("validators/")).count() >= 11, "the M4 validators: " + m4.keySet());
        // The library blocks: Shop's fees functions are in its transitions module.
        assertTrue(m4.getOrDefault("lib/org/julclang/state/examples/dsl/shop/transitions.ak", "").contains("pub fn lib__org_julclang_state_examples_dsl__fees__total("),
                "Shop's transitions hold the fees library block");
        // One support library for both: the M4 project's lib/joust is the M1 project's.
        m4.forEach((rel, text) -> {
            if (rel.startsWith("lib/joust/")) assertEquals(m1.get(rel), text, "the support module " + rel + " is the same in both projects");
        });
        // The M4 project's support modules are the M1 project's (asserted above): their scope is M1's plus joust/bigmap. The
        // support modules only M4 contracts reach (address, auth, effects, objects, purposes, reads, value: the M2/M3
        // modules) are audited by the M2 parity branch's rule-9 list (#245), not here.
        var problems = audit(List.of(m1), List.of(m4), REPORT);
        assertEquals(List.of(), problems, "ADR-0026 D10 rule 9 (static reader allow-list)");
    }

    /** #262 C309: a generated reader not on the allow-list fails the audit (here an ordered reader in a validator). */
    @Test
    void anUncitedGeneratedReader_failsTheAudit() throws IOException {
        var m1 = sources(AikenLegs.keptProject());
        var bad = new TreeMap<>(m1);
        bad.put("validators/org/julclang/state/examples/dsl/uncited/script.ak", """
                use cardano/assets
                use cardano/transaction.{Transaction}

                validator uncited {
                  mint(_redeemer: Data, policy: ByteArray, self: Transaction) {
                    assets.policies(self.mint) != []
                  }
                }
                """);
        var problems = audit(List.of(m1), List.of(bad));
        assertTrue(problems.stream().anyMatch(x -> x.startsWith("not on the allow-list: validators|mint|cardano/assets.policies")), problems.toString());
        assertTrue(problems.stream().anyMatch(x -> x.startsWith("not on the allow-list: validators|mint|[]:")), problems.toString());
        assertEquals(List.of(), audit(List.of(m1), List.of()).stream().filter(x -> !x.startsWith("stale allow-list entry")).toList(),
                "the M1 project alone has no unlisted reader");
    }

    /**
     * #262 C321: a reader already cited for one generated call site (the vote handler's {@code list.all} over this voter's
     * votes, and the spend handler's {@code list.foldl} over the inputs) fails the audit in an unrelated arm: here
     * {@code list.all} over the transaction's inputs in a mint handler and {@code list.foldl} in a top-level function. The
     * citations name a generated operation, never a reader anywhere in a validator.
     */
    @Test
    void aCitedReaderInAnUnrelatedArm_failsTheAudit() throws IOException {
        var m1 = sources(AikenLegs.keptProject());
        var m4 = sources(m4Project());
        var bad = new TreeMap<>(m4);
        bad.put("validators/org/julclang/state/examples/dsl/unrelated/script.ak", """
                use aiken/collection/list
                use cardano/assets.{PolicyId}
                use cardano/transaction.{Transaction}

                fn count(self: Transaction) -> Int {
                  list.foldl(self.inputs, 0, fn(_i, n) { n + 1 })
                }

                validator unrelated {
                  mint(_redeemer: Data, policy: PolicyId, self: Transaction) {
                    list.all(self.inputs, fn(i) { i.output.address.payment_credential != policy }) && count(self) > 0
                  }
                }
                """);
        var problems = audit(List.of(m1), List.of(bad));
        assertTrue(problems.stream().anyMatch(x -> x.startsWith("not on the allow-list: validators|mint|aiken/collection/list.all ")), problems.toString());
        assertTrue(problems.stream().anyMatch(x -> x.startsWith("not on the allow-list: validators|count|aiken/collection/list.foldl ")), problems.toString());
        // The control: the same projects without the unrelated validator pass.
        assertEquals(List.of(), audit(List.of(m1), List.of(m4)));
    }

    static Path m4Project() {
        Path work = Path.of(AikenLegs.prop("joust.aiken.m4.work"));
        try (var s = Files.list(work)) {
            var dirs = s.filter(p -> Files.isDirectory(p) && p.getFileName().toString().startsWith("project-")).toList();
            if (dirs.size() != 1) throw new IllegalStateException("expected one kept M4 project in " + work + ", found " + dirs);
            return dirs.get(0);
        } catch (IOException e) {
            throw new java.io.UncheckedIOException(e);
        }
    }

    static String snake(String c) {
        return c.replaceAll("([a-z0-9])([A-Z])", "$1_$2").toLowerCase(java.util.Locale.ROOT);
    }

    /** A kept project's {@code .ak} sources by path relative to it (its build directory left out). */
    static TreeMap<String, String> sources(Path project) throws IOException {
        var sources = new TreeMap<String, String>();
        try (Stream<Path> s = Files.walk(project)) {
            for (Path p : s.filter(x -> x.toString().endsWith(".ak") && !project.relativize(x).startsWith("build")).sorted().toList()) {
                sources.put(project.relativize(p).toString().replace('\\', '/'), Files.readString(p));
            }
        }
        assertFalse(sources.isEmpty(), "no sources in " + project);
        return sources;
    }

    /** Rule 9 over the kept projects: every reader site on the allow-list, every entry used, the early readers cited. */
    static List<String> audit(List<? extends Map<String, String>> projects, List<? extends Map<String, String>> generatedOnly) {
        return audit(projects, generatedOnly, PROBE);
    }

    /**
     * #262 C313: the prefix of the authoritative audit's lines, the one CI's parser reads (check-aiken-parity.py RULE9),
     * and of a negative probe's, which the parser never reads: only the positive test reports as {@link #REPORT}.
     */
    static final String REPORT = "[aiken parity]", PROBE = "[aiken parity probe]";

    static List<String> audit(List<? extends Map<String, String>> projects, List<? extends Map<String, String>> generatedOnly, String prefix) {
        var found = new TreeMap<String, TreeSet<String>>();   // key -> where
        var problems = new java.util.ArrayList<String>();
        for (var sources : generatedOnly) {
            int n = 0;
            for (var e : sources.entrySet()) {
                String rel = e.getKey();
                if (rel.startsWith("lib/joust/")) continue;
                scan(rel.startsWith("validators/") ? "validators" : "transitions", rel, e.getValue(), found, problems);
                n++;
            }
            assertTrue(n > 0, "no generated module scanned");
            System.out.println(prefix + " rule 9: " + n + " generated modules scanned (validators, transitions with their library blocks, types)");
        }
        for (var sources : projects) {
            // The support modules the contracts reach: those their validators and transitions use, and what those use, in
            // turn (as m2c 2296c019 scopes it). m2b's support library also ships the M2 modules (address, auth, effects,
            // reads, value); a module a contract reaches stays in scope here, with its entries and citations. The readers
            // of modules no contract reaches are audited in the M2 parity branch's rule-9 list (#245).
            var reached = new TreeSet<String>();
            var queue = new java.util.ArrayDeque<String>();
            sources.forEach((rel, text) -> {
                if (!rel.startsWith("lib/joust/")) queue.addAll(uses(text));
            });
            // M4 (F42 on ADR r26): joust/bigmap is in scope too, with what it uses.
            queue.add("bigmap");
            while (!queue.isEmpty()) {
                String m = queue.poll();
                String text = sources.get("lib/joust/" + m + ".ak");
                assertNotNull(text, "a used support module that is not in the project: joust/" + m);
                if (reached.add(m)) queue.addAll(uses(text));
            }
            assertTrue(reached.containsAll(List.of("context", "instance", "bigmap")), "the contracts reach the core modules: " + reached);
            System.out.println(prefix + " rule 9: support modules in scope " + reached);
            sources.forEach((rel, text) -> {
                if (rel.startsWith("lib/joust/") && !reached.contains(rel.substring("lib/joust/".length(), rel.length() - ".ak".length()))) return;
                String file = rel.startsWith("validators/") ? "validators" : rel.startsWith("lib/joust/") ? rel : "transitions";
                scan(file, rel, text, found, problems);
            });
        }
        found.forEach((k, where) -> {
            String why = ALLOW.get(k);
            if (why == null) problems.add("not on the allow-list: " + k + " (" + where + ")");
        });
        ALLOW.forEach((k, why) -> {
            if (!found.containsKey(k)) problems.add("stale allow-list entry: " + k);
            String call = k.substring(k.lastIndexOf('|') + 1);
            if (EARLY.matcher(call).matches() && !CITATION.matcher(why).find()) {
                problems.add("an early-exit or ordered reader without a JuLC citation: " + k);
            }
        });
        System.out.println(prefix + " rule 9: " + (projects.size() + generatedOnly.size()) + " kept project(s) scanned");
        System.out.println(prefix + " rule 9: " + found.size() + " reader sites, " + ALLOW.size() + " allow-list entries, " + problems.size()
                + " problems");
        problems.forEach(x -> System.out.println(prefix + "   RULE 9: " + x));
        return problems;
    }

    /** The support modules {@code text} uses ({@code use joust/<module>}, aliased or with an import list). */
    static List<String> uses(String text) {
        var out = new java.util.ArrayList<String>();
        Matcher m = Pattern.compile("(?m)^\\s*use\\s+joust/(\\w+)").matcher(text);
        while (m.find()) out.add(m.group(1));
        return out;
    }

    /** A token of an Aiken source: an identifier, a number, a string, or an operator or punctuation. */
    record Tok(String text, int line, char kind) {   // kind: 'i' identifier, 'n' number, 's' string, 'p' punctuation
        boolean is(String t) {
            return kind != 's' && text.equals(t);
        }
    }

    static final Pattern ITEM_NAME = Pattern.compile("[A-Za-z_][A-Za-z0-9_]*");
    static final Pattern MODULE_PART = Pattern.compile("[a-z][a-z0-9_]*");
    static final List<String> OPS = List.of("==", "!=", "|>", "->", "..", "<=", ">=", "&&", "||", "<-");

    /**
     * Aiken source as tokens (#234 final pass D54): line comments dropped, strings ({@code "…"}, {@code @"…"},
     * {@code #"…"}) kept whole, whitespace of any kind between tokens. An unterminated string is a problem.
     */
    static List<Tok> tokens(String rel, String text, List<String> problems) {
        var out = new java.util.ArrayList<Tok>();
        int line = 1, i = 0, n = text.length();
        while (i < n) {
            char c = text.charAt(i);
            if (c == '\n') { line++; i++; continue; }
            if (Character.isWhitespace(c)) { i++; continue; }
            if (c == '/' && i + 1 < n && text.charAt(i + 1) == '/') {
                while (i < n && text.charAt(i) != '\n') i++;
                continue;
            }
            if (c == '"' || (c == '@' || c == '#') && i + 1 < n && text.charAt(i + 1) == '"') {
                int s = i, l = line;
                i += c == '"' ? 1 : 2;
                while (i < n && text.charAt(i) != '"') {
                    if (text.charAt(i) == '\\') i++;
                    else if (text.charAt(i) == '\n') line++;
                    i++;
                }
                if (i >= n) {
                    problems.add("rule 9: an unterminated string the scanner does not read: " + rel + ":" + l);
                    return out;
                }
                i++;
                out.add(new Tok(text.substring(s, i), l, 's'));
                continue;
            }
            if (Character.isLetter(c) || c == '_') {
                int s = i;
                while (i < n && (Character.isLetterOrDigit(text.charAt(i)) || text.charAt(i) == '_')) i++;
                out.add(new Tok(text.substring(s, i), line, 'i'));
                continue;
            }
            if (Character.isDigit(c)) {
                int s = i;
                while (i < n && (Character.isLetterOrDigit(text.charAt(i)) || text.charAt(i) == '_')) i++;
                out.add(new Tok(text.substring(s, i), line, 'n'));
                continue;
            }
            String two = i + 1 < n ? text.substring(i, i + 2) : "";
            if (OPS.contains(two)) {
                out.add(new Tok(two, line, 'p'));
                i += 2;
                continue;
            }
            out.add(new Tok(String.valueOf(c), line, 'p'));
            i++;
        }
        return out;
    }

    /**
     * The reader sites of one Aiken file (#234 final pass D45, D54). The file is read as tokens; its top-level
     * declarations are scanned wherever they stand (a {@code test} or {@code bench} declaration is skipped as a whole,
     * structurally; a comment marks nothing). Imports are resolved to canonical {@code module.function} identities (a
     * module alias, an unqualified import and its {@code as} alias, an import over several lines, any whitespace), and
     * every reference to a reading function counts, called or not (a function passed as a value is read through it as
     * well), as does every comparison with {@code []} in either operand order. A form the scanner does not understand (an
     * import it cannot parse, a {@code use} inside a declaration, unbalanced brackets, an unterminated string) is a
     * problem: the scan fails closed.
     */
    static void scan(String file, String rel, String text, Map<String, TreeSet<String>> found, List<String> problems) {
        List<Tok> t = tokens(rel, text, problems);
        String[] lines = text.split("\n", -1);
        var modules = new LinkedHashMap<String, String>();   // module alias -> module
        var values = new LinkedHashMap<String, String>();    // unqualified local name -> module.function
        var skip = new java.util.BitSet(t.size());           // imports and test declarations
        // Pass 1: the top-level structure (bracket depth), imports and test declarations.
        int depth = 0;
        for (int i = 0; i < t.size(); i++) {
            Tok k = t.get(i);
            if (k.kind() == 'p' && "{([".contains(k.text())) depth++;
            else if (k.kind() == 'p' && "})]".contains(k.text())) {
                if (--depth < 0) {
                    problems.add("rule 9: an unbalanced " + k.text() + " the scanner does not read: " + rel + ":" + k.line());
                    return;
                }
            } else if (k.is("use") && k.kind() == 'i') {
                if (depth != 0) {
                    problems.add("rule 9: a use inside a declaration the scanner does not read: " + rel + ":" + k.line());
                    continue;
                }
                int j = use(rel, t, i, modules, values, problems);
                if (j < 0) return;
                skip.set(i, j);
                i = j - 1;
            } else if (depth == 0 && k.kind() == 'i' && (k.is("test") || k.is("bench")) && (i == 0 || !t.get(i - 1).is("."))) {
                // The declaration's body: the first { outside its parentheses, to its matching }.
                int j = i + 1, paren = 0;
                while (j < t.size() && !(paren == 0 && t.get(j).is("{"))) {
                    if (t.get(j).is("(") || t.get(j).is("[")) paren++;
                    if (t.get(j).is(")") || t.get(j).is("]")) paren--;
                    j++;
                }
                int d = 0;
                for (; j < t.size(); j++) {
                    if (t.get(j).is("{")) d++;
                    if (t.get(j).is("}") && --d == 0) break;
                }
                if (j >= t.size()) {
                    problems.add("rule 9: a test declaration without its body's closing brace: " + rel + ":" + k.line());
                    return;
                }
                skip.set(i, j + 1);
                i = j;
            }
        }
        if (depth != 0) {
            problems.add("rule 9: unbalanced brackets the scanner does not read: " + rel);
            return;
        }
        // Pass 2: the references in every declaration kept.
        String fn = "?";
        boolean inValidator = false;
        depth = 0;
        for (int i = 0; i < t.size(); i++) {
            if (skip.get(i)) continue;
            Tok k = t.get(i);
            if (k.kind() == 'p' && "{([".contains(k.text())) depth++;
            if (k.kind() == 'p' && "})]".contains(k.text())) depth--;
            if (depth == 0 && k.is("fn") && i + 1 < t.size() && t.get(i + 1).kind() == 'i') fn = t.get(i + 1).text();
            if (depth == 0 && k.is("validator")) inValidator = true;
            // #262 C321: a generated validator's readers are keyed by their call site, the top-level function or the
            // validator's handler (mint, spend, vote, ...) they stand in, so a citation covers that generated operation only.
            if (inValidator && depth == 1 && k.kind() == 'i' && i + 1 < t.size() && t.get(i + 1).is("(")) fn = k.text();
            String where = rel + ":" + k.line();
            String owner = file.startsWith("lib/joust/") || file.equals("validators") ? fn : "*";
            boolean afterDot = i > 0 && t.get(i - 1).is(".");
            if (k.kind() == 'i' && !afterDot && i + 2 < t.size() && t.get(i + 1).is(".") && t.get(i + 2).kind() == 'i') {
                String mod = modules.get(k.text());
                String member = t.get(i + 2).text();
                if (mod != null && reads(mod) && Character.isLowerCase(member.charAt(0)) || mod != null && reads(mod) && member.charAt(0) == '_') {
                    found.computeIfAbsent(file + "|" + owner + "|" + mod + "." + member, x -> new TreeSet<>()).add(where);
                }
            }
            if (k.kind() == 'i' && !afterDot && values.containsKey(k.text()) && !(i + 1 < t.size() && t.get(i + 1).is(":"))) {
                String canonical = values.get(k.text());
                if (reads(canonical.substring(0, canonical.lastIndexOf('.')))) {
                    found.computeIfAbsent(file + "|" + owner + "|" + canonical, x -> new TreeSet<>()).add(where);
                }
            }
            boolean cmp = k.is("==") || k.is("!=");
            boolean emptyAfter = cmp && i + 2 < t.size() && t.get(i + 1).is("[") && t.get(i + 2).is("]");
            boolean emptyBefore = cmp && i >= 2 && t.get(i - 2).is("[") && t.get(i - 1).is("]");
            if (emptyAfter || emptyBefore) {
                String code = k.line() - 1 < lines.length ? lines[k.line() - 1] : "";
                int comment = commentStart(code);
                found.computeIfAbsent(file + "|" + owner + "|[]:" + (comment < 0 ? code : code.substring(0, comment)).strip(),
                        x -> new TreeSet<>()).add(where);
            }
        }
    }

    /** The column a line comment starts at in {@code line}, outside strings, or -1. */
    static int commentStart(String line) {
        boolean str = false;
        for (int i = 0; i + 1 < line.length(); i++) {
            char c = line.charAt(i);
            if (str && c == '\\') i++;
            else if (c == '"') str = !str;
            else if (!str && c == '/' && line.charAt(i + 1) == '/') return i;
        }
        return -1;
    }

    /**
     * One {@code use} at token {@code i}: {@code use a/b/c}, then {@code .{items}} and {@code as alias}, each optional;
     * an item is {@code name} or {@code name as alias}, a trailing comma allowed. Returns the index after the statement,
     * or -1 (a problem recorded) when the form is not one of these.
     */
    static int use(String rel, List<Tok> t, int i, Map<String, String> modules, Map<String, String> values, List<String> problems) {
        int line = t.get(i).line(), j = i + 1;
        var mod = new StringBuilder();
        while (true) {
            if (j >= t.size() || !MODULE_PART.matcher(t.get(j).text()).matches() || t.get(j).kind() != 'i') return fail(rel, line, "a module path", problems);
            mod.append(t.get(j++).text());
            if (j < t.size() && t.get(j).is("/")) {
                mod.append('/');
                j++;
            } else break;
        }
        String module = mod.toString();
        var items = new java.util.ArrayList<String[]>();
        if (j < t.size() && t.get(j).is(".")) {
            if (j + 1 >= t.size() || !t.get(j + 1).is("{")) return fail(rel, line, "an import list", problems);
            j += 2;
            while (true) {
                if (j >= t.size()) return fail(rel, line, "an import list without its closing brace", problems);
                if (t.get(j).is("}")) { j++; break; }
                Tok name = t.get(j);
                if (name.kind() != 'i' || !ITEM_NAME.matcher(name.text()).matches()) return fail(rel, line, "an imported name", problems);
                String alias = null;
                j++;
                if (j < t.size() && t.get(j).is("as")) {
                    if (j + 1 >= t.size() || t.get(j + 1).kind() != 'i') return fail(rel, line, "an imported name's alias", problems);
                    alias = t.get(j + 1).text();
                    j += 2;
                }
                items.add(new String[]{name.text(), alias});
                if (j < t.size() && t.get(j).is(",")) j++;
                else if (!(j < t.size() && t.get(j).is("}"))) return fail(rel, line, "a separator in an import list", problems);
            }
        }
        String alias = module.substring(module.lastIndexOf('/') + 1);
        if (j < t.size() && t.get(j).is("as")) {
            if (j + 1 >= t.size() || t.get(j + 1).kind() != 'i' || !MODULE_PART.matcher(t.get(j + 1).text()).matches()) {
                return fail(rel, line, "a module alias", problems);
            }
            alias = t.get(j + 1).text();
            j += 2;
        }
        // The statement ends here: the next token starts another declaration, on a later line.
        if (j < t.size() && t.get(j).line() == t.get(j - 1).line()) return fail(rel, line, "the end of the import", problems);
        modules.put(alias, module);
        for (String[] it : items) {
            if (Character.isLowerCase(it[0].charAt(0)) || it[0].charAt(0) == '_') values.put(it[1] != null ? it[1] : it[0], module + "." + it[0]);
        }
        return j;
    }

    static int fail(String rel, int line, String what, List<String> problems) {
        problems.add("rule 9: an import form the scanner does not read (" + what + "): " + rel + ":" + line);
        return -1;
    }

    // ---- the scanner's own cases (#234 final pass D45): aliases, multiline imports, indirect references, fail closed

    static Map<String, TreeSet<String>> scanned(String text, List<String> problems) {
        var found = new TreeMap<String, TreeSet<String>>();
        scan("lib/joust/instance.ak", "lib/joust/instance.ak", text, found, problems);
        return found;
    }

    @Test
    void anAliasedUnqualifiedImport_isResolvedToItsFunction() {
        var problems = new java.util.ArrayList<String>();
        var found = scanned("""
                use aiken/collection/list.{any as some}

                pub fn check(xs: List<Int>) -> Bool {
                  some(xs, fn(x) { x > 0 })
                }
                """, problems);
        assertEquals(List.of(), problems);
        assertEquals(java.util.Set.of("lib/joust/instance.ak|check|aiken/collection/list.any"), found.keySet());
    }

    @Test
    void aMultilineImport_isRead() {
        var problems = new java.util.ArrayList<String>();
        var found = scanned("""
                use aiken/collection/list.{
                  any,
                  foldl,
                }

                pub fn check(xs: List<Int>) -> Bool {
                  any(xs, fn(x) { x > 0 })
                }
                """, problems);
        assertEquals(List.of(), problems);
        assertEquals(java.util.Set.of("lib/joust/instance.ak|check|aiken/collection/list.any"), found.keySet());
    }

    @Test
    void indirectReferences_andAModuleAlias_areReaderSites() {
        var problems = new java.util.ArrayList<String>();
        var found = scanned("""
                use aiken/collection/list as l
                use aiken/collection/pairs.{get_first as first}

                pub fn check(xs: List<Int>, ps: Pairs<Int, Int>) -> Bool {
                  let f = l.any
                  apply(first, ps) && f(xs, fn(x) { x > 0 })
                }
                """, problems);
        assertEquals(List.of(), problems);
        assertEquals(java.util.Set.of("lib/joust/instance.ak|check|aiken/collection/list.any",
                "lib/joust/instance.ak|check|aiken/collection/pairs.get_first"), found.keySet());
    }

    @Test
    void importFormsTheScannerDoesNotRead_failClosed() {
        for (String text : List.of("use aiken/collection/list.{any as}\n", "use aiken/collection/list.{any all}\n",
                "use aiken/collection/list.{\n  any,\n", "use aiken/collection/list.{any}.{all}\n", "use Aiken/List\n")) {
            var problems = new java.util.ArrayList<String>();
            scanned(text, problems);
            assertFalse(problems.isEmpty(), "not refused: " + text);
        }
    }

    @Test
    void aFunctionAfterTheTests_isScanned_andEachTestIsSkippedWhole() {
        // #234 final pass D54: no comment ends the scan; test declarations are skipped structurally, wherever they stand.
        var problems = new java.util.ArrayList<String>();
        var found = scanned("""
                use aiken/collection/list

                // ---- tests

                test reads_in_a_test() {
                  list.any([1], fn(x) { x > 0 })
                }

                test fails_with_braces() fail {
                  let f = fn(x) { list.all(x, fn(y) { y > 0 }) }
                  f([])
                }

                pub fn good(xs: List<Int>) -> Bool {
                  list.any(xs, fn(x) { x > 0 })
                }
                """, problems);
        assertEquals(List.of(), problems);
        assertEquals(java.util.Set.of("lib/joust/instance.ak|good|aiken/collection/list.any"), found.keySet());
    }

    @Test
    void anEmptyListComparison_isASite_inEitherOperandOrder() {
        var problems = new java.util.ArrayList<String>();
        var found = scanned("""
                pub fn left(xs: List<Int>) -> Bool {
                  [] == xs
                }

                pub fn right(xs: List<Int>) -> Bool {
                  xs != [] // a comment
                }
                """, problems);
        assertEquals(List.of(), problems);
        assertEquals(java.util.Set.of("lib/joust/instance.ak|left|[]:[] == xs", "lib/joust/instance.ak|right|[]:xs != []"), found.keySet());
    }

    @Test
    void importsAndReferences_areReadWhateverTheirWhitespace() {
        var problems = new java.util.ArrayList<String>();
        var found = scanned("use\taiken/collection/list\nuse aiken/collection/pairs . { get_first }\n\n"
                + "pub fn check(xs: List<Int>, ps: Pairs<Int, Int>) -> Bool {\n  list .any(xs, fn(x) { x > 0 }) && list.\n    all(xs, fn(x) { x > 0 })"
                + " && get_first(ps, 1) == Some(1)\n}\n", problems);
        assertEquals(List.of(), problems);
        assertEquals(java.util.Set.of("lib/joust/instance.ak|check|aiken/collection/list.any", "lib/joust/instance.ak|check|aiken/collection/list.all",
                "lib/joust/instance.ak|check|aiken/collection/pairs.get_first"), found.keySet());
    }

    @Test
    void aStringOrACommentHoldsNoSite() {
        var problems = new java.util.ArrayList<String>();
        var found = scanned("""
                use aiken/collection/list

                pub fn check() -> ByteArray {
                  // list.any(xs, f)
                  @"list.any [] == x // not code"
                }
                """, problems);
        assertEquals(List.of(), problems);
        assertEquals(java.util.Set.of(), found.keySet());
    }

    @Test
    void unbalancedSourceAndAnUnterminatedString_failClosed() {
        for (String text : List.of("pub fn f() {\n  [1, 2\n}\n", "pub fn f() {\n  @\"open\n}\n", "pub fn f() {\n  use aiken/collection/list\n}\n",
                "test t() {\n  True\n")) {
            var problems = new java.util.ArrayList<String>();
            scanned(text, problems);
            assertFalse(problems.isEmpty(), "not refused: " + text);
        }
    }

    /** A stdlib module whose functions can read transaction data. */
    static boolean reads(String module) {
        return module.equals("aiken/collection/list") || module.equals("aiken/collection/pairs") || module.equals("aiken/collection/dict")
                || module.startsWith("cardano/");
    }
}
