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
 * {@code validators|*|<call>} and {@code transitions|*|<call>} for the generated modules (any contract, any function).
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

    static final Map<String, String> ALLOW = new LinkedHashMap<>();

    static void allow(String key, String why) {
        assertNull(ALLOW.put(key, why), "twice: " + key);
    }

    static {
        // auth.ak
        allow("lib/joust/auth.ak|approves|aiken/collection/list.foldl", VG + "1476 approves folds every approval of the governor's redeemer");
        allow("lib/joust/auth.ak|authorized|aiken/collection/list.has", "not transaction data: verifiers is the generated list of the"
                + " contract's verifier hashes (a constant)");
        allow("lib/joust/auth.ak|authorized|aiken/collection/pairs.get_first", VG + "1473 tx.redeemers().containsKey(purpose) / get(purpose):"
                + " JuLC's map get stops at the first matching key, as get_first does");
        allow("lib/joust/auth.ak|authorized|aiken/collection/pairs.has_key", VG + "1470 tx.withdrawals().containsKey(c): the first matching key,"
                + " as has_key");
        allow("lib/joust/auth.ak|quorum_of|aiken/collection/list.count", VG + "1425 for (var sig : tx.signatories()): every signatory read;"
                + " list.count reads every element too");
        allow("lib/joust/auth.ak|quorum_of|aiken/collection/list.foldl", VG + "1425 the inner loop compares every key with each signatory");
        allow("lib/joust/auth.ak|quorum_well_formed|aiken/collection/list.length", "not transaction data: the quorum keys of the params or state");
        // context.ak
        allow("lib/joust/context.ak|signed_by|aiken/collection/list.foldl", "ContextsLib.java:109 (julc-stdlib) signedBy reads every signatory; a fold");
        // effects.ak
        allow("lib/joust/effects.ak|by_action|aiken/collection/list.foldl", VG + "1657 for (var in : tx.inputs()): every input");
        allow("lib/joust/effects.ak|by_action|aiken/collection/list.has", "not transaction data: tags is the generated list of the"
                + " constructors of the methods that may mint (a constant)");
        allow("lib/joust/effects.ak|by_action|aiken/collection/pairs.get_first", VG + "1660 tx.redeemers().get(Spending(in.outRef())): the first"
                + " matching key");
        allow("lib/joust/effects.ak|claimed_all|aiken/collection/list.is_empty", "not transaction data: rest is the transition's sends");
        allow("lib/joust/effects.ak|deposits_into|aiken/collection/list.map", VG + "2169 ValueAdapter.claimsFromWire(keepAt(...)) maps every kept"
                + " claim");
        allow("lib/joust/effects.ak|deposits_made|aiken/collection/list.foldl", VG + "2222 depositsMade counts every claim of the registry");
        allow("lib/joust/effects.ak|deposits_made|aiken/collection/list.is_empty", "not transaction data: deposits is the transition's result");
        allow("lib/joust/effects.ak|fold_policies|aiken/collection/list.is_empty", "not transaction data: a method value (the transition's)");
        allow("lib/joust/effects.ak|index_with|aiken/collection/list.foldl", VG + "2143 indexWith reads every output");
        allow("lib/joust/effects.ak|keep_at|aiken/collection/list.filter", VG + "2176 keepAt recurses over every claim");
        allow("lib/joust/effects.ak|lifecycle_token_of|aiken/collection/list.foldl", VG + "1914 lifecycleTokenOf reads every token of the policy");
        allow("lib/joust/effects.ak|made_all|aiken/collection/list.any", "not transaction data: more is the rest of the transition's deposits");
        allow("lib/joust/effects.ak|made_all|aiken/collection/list.foldl", VG + "2222 depositsMade's loops read every input and every claim");
        allow("lib/joust/effects.ak|mint_matches|aiken/collection/list.is_empty", "not transaction data: declared is the method's mint value");
        allow("lib/joust/effects.ak|mint_matches|aiken/collection/pairs.get_first", VG + "2122 tx.redeemers().get(Minting(policy)): the first"
                + " matching key");
        allow("lib/joust/effects.ak|no_deposits_at|aiken/collection/list.is_empty", VG + "2192 keepAt(...).isEmpty(): keep_at has read every claim"
                + " (a filter) before the test");
        allow("lib/joust/effects.ak|only_burns_reserved|aiken/collection/list.foldl", VG + "2395 every token of the policy read");
        allow("lib/joust/effects.ak|output_at|aiken/collection/list.at", VG + "2038 outputAt walks the outputs to the index without decoding an"
                + " element (assigning one decodes nothing); list.at decodes none either: the element at the index is read by the caller on both");
        allow("lib/joust/effects.ak|registry|aiken/collection/pairs.get_first", VG + "2140 tx.redeemers().get(purpose): the first matching key");
        allow("lib/joust/effects.ak|send_matches|aiken/collection/list.foldl", VG + "2079 sendMatches reads every input (its for loop): a strict fold, an"
                + " input after a disqualifying one still read (#238 r8, C21)");
        // instance.ak
        allow("lib/joust/instance.ak|only_burns|aiken/collection/list.foldl", VG + "2395 onlyBurns reads every token of the policy");
        allow("lib/joust/instance.ak|only_burns|[]:tokens != [] && all_burn", VG + "2395 a decoded token list tested for emptiness and folded"
                + " (all_burn) by the same code: its decode cannot be dropped (D12)");
        allow("lib/joust/instance.ak|seed_consumed|aiken/collection/list.foldl", VG + "2368 seedConsumed reads every input");
        allow("lib/joust/instance.ak|unique_output_with|aiken/collection/list.filter", VG + "2437 uniqueOutputWith reads every output's value");
        // The scanner resolves `address.x` to the module alias `address` (cardano/address) and fails closed: here the
        // parameter `address` shadows it, and the reference is a field of the Address argument, not a module function.
        allow("lib/joust/instance.ak|is_script_address|cardano/address.payment_credential", "not transaction data: a field of the Address"
                + " argument (the parameter `address` shadows the module alias; cardano/address has no such function)");
        allow("lib/joust/instance.ak|has_no_stake_credential|cardano/address.stake_credential", "not transaction data: a field of the Address"
                + " argument (the parameter `address` shadows the module alias; cardano/address has no such function)");
        // payout.ak
        allow("lib/joust/payout.ak|paid|aiken/collection/list.foldl", VG + "2555 payoutsTagged reads every payout and every output");
        allow("lib/joust/payout.ak|total|aiken/collection/list.foldl", "not transaction data: the transition's payouts");
        // reads.ak
        allow("lib/joust/reads.ak|foreign_state|aiken/collection/list.foldl", VG + "1210 foreignState reads every reference input (ref.resolved()"
                + " on each, C16/V11)");
        allow("lib/joust/reads.ak|foreign_state|aiken/collection/list.length", VG + "1219 the datum's fields counted in full");
        // address.ak, value.ak
        allow("lib/joust/address.ak|stake_data|[]:fields == []", "AddressAdapter.java:190 stakeData: Builtins.nullList(fields) for a"
                + " Constr 1: the same emptiness test of the same field list, no element decoded on either");
        allow("lib/joust/value.ak|wire_policies|[]:if ( first || builtin.less_than_bytearray(prev, p) ) && ts != [] {", "ValueAdapter's wire"
                + " check: a policy's token list is non-empty and is folded by check_tokens in the same branch (consumed)");
        // generated validators
        allow("validators|*|aiken/collection/list.foldl", VG + "493 ContextsLib.findOwnInput (julc-stdlib ContextsLib.java:145): every input read, the last match kept, as the fold");
        allow("validators|*|[]:let paid = payouts == [] || payout.paid(self.outputs, own.output_reference, payouts)", VG + "1888 payouts.isEmpty()"
                + " || payoutsPaid(...): payouts is the transition's result, not transaction data");
        // generated transitions (.jsc bodies)
        allow("transitions|*|aiken/collection/list.any", JSC + JE + "1816 any is `body || rec`, which stops at the first true, as list.any");
        allow("transitions|*|aiken/collection/list.all", JSC + JE + "1817 all is `body && rec`, which stops at the first false, as list.all");
        allow("transitions|*|aiken/collection/list.find", JSC + JE + "1818 find returns at the first match, as list.find");
        allow("transitions|*|aiken/collection/list.has", JSC + JE + "2172 has stops at the first equal element");
        allow("transitions|*|aiken/collection/list.length", JSC + JE + "1722 length is size()");
        allow("transitions|*|aiken/collection/list.is_empty", JSC + JE + "1723 isEmpty()");
        allow("transitions|*|aiken/collection/list.foldl", JSC + "a fold over a .jsc list reads every element on both");
        allow("transitions|*|aiken/collection/list.reverse", JSC + "a list built by a .jsc loop, reversed");
        allow("transitions|*|aiken/collection/list.map", JSC + "a .jsc map reads every element on both");
    }

    @Test
    void everyTransactionReader_isOnTheAllowList_withItsCitation() throws IOException {
        Path project = AikenLegs.keptProject();
        var found = new TreeMap<String, TreeSet<String>>();   // key -> where
        var problems = new java.util.ArrayList<String>();
        try (Stream<Path> s = Files.walk(project)) {
            for (Path p : s.filter(x -> x.toString().endsWith(".ak") && !project.relativize(x).startsWith("build")).sorted().toList()) {
                String rel = project.relativize(p).toString().replace('\\', '/');
                String file = rel.startsWith("validators/") ? "validators" : rel.startsWith("lib/joust/") ? rel : "transitions";
                scan(file, rel, Files.readString(p), found, problems);
            }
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
        System.out.println("[aiken parity] rule 9: " + found.size() + " reader sites, " + ALLOW.size() + " allow-list entries, " + problems.size()
                + " problems");
        problems.forEach(x -> System.out.println("[aiken parity]   RULE 9: " + x));
        assertEquals(List.of(), problems, "ADR-0026 D10 rule 9 (static reader allow-list)");
    }

    static final Pattern USE = Pattern.compile("^use\\s+([a-z0-9_]+(?:/[a-z0-9_]+)*)(?:\\.\\{([^{}]*)\\})?(?:\\s+as\\s+([a-z_][a-z0-9_]*))?\\s*$");
    static final Pattern ITEM = Pattern.compile("^([A-Za-z_][A-Za-z0-9_]*)(?:\\s+as\\s+([A-Za-z_][A-Za-z0-9_]*))?$");
    static final Pattern QUALIFIED = Pattern.compile("(?<![\\w.])([a-z_][a-z0-9_]*)\\.([a-z_][a-z0-9_]*)\\b");

    /**
     * The reader sites of one Aiken file (#234 final pass D45): imports resolved to canonical {@code module.function}
     * identities (a module alias, an unqualified import and its {@code as} alias, an import over several lines), and every
     * reference to a reading function, called or not (a function passed as a value is read through it as well). A form the
     * scanner does not understand (an import it cannot parse, an indented {@code use}, an unclosed import list) is a
     * problem: the scan fails closed.
     */
    static void scan(String file, String rel, String text, Map<String, TreeSet<String>> found, List<String> problems) {
        String[] lines = text.split("\n", -1);
        var modules = new LinkedHashMap<String, String>();   // module alias -> module
        var values = new LinkedHashMap<String, String>();    // unqualified local name -> module.function
        var useLines = new java.util.HashSet<Integer>();
        for (int i = 0; i < lines.length; i++) {
            String l = lines[i].replaceAll("//.*", "");
            if (!l.strip().startsWith("use ")) continue;
            if (!l.startsWith("use ")) {
                problems.add("rule 9: an indented use the scanner does not read: " + rel + ":" + (i + 1));
                continue;
            }
            int start = i;
            var stmt = new StringBuilder(l.strip());
            if (l.contains("{") && !l.contains("}")) {
                while (++i < lines.length && !lines[i].contains("}")) stmt.append(' ').append(lines[i].replaceAll("//.*", "").strip());
                if (i >= lines.length) {
                    problems.add("rule 9: an import list without its closing brace: " + rel + ":" + (start + 1));
                    break;
                }
                stmt.append(' ').append(lines[i].replaceAll("//.*", "").strip());
            }
            for (int k = start; k <= i; k++) useLines.add(k);
            Matcher m = USE.matcher(stmt.toString().replaceAll("\\s+", " ").replace("{ ", "{").replace(" }", "}"));
            if (!m.matches()) {
                problems.add("rule 9: an import form the scanner does not read: " + rel + ":" + (start + 1) + " (" + stmt + ")");
                continue;
            }
            String mod = m.group(1);
            modules.put(m.group(3) != null ? m.group(3) : mod.substring(mod.lastIndexOf('/') + 1), mod);
            if (m.group(2) != null) {
                for (String item : m.group(2).split(",")) {
                    item = item.strip();
                    if (item.isEmpty()) continue;
                    Matcher it = ITEM.matcher(item);
                    if (!it.matches()) {
                        problems.add("rule 9: an imported name the scanner does not read: " + rel + ":" + (start + 1) + " (" + item + ")");
                        continue;
                    }
                    if (Character.isLowerCase(it.group(1).charAt(0)) || it.group(1).charAt(0) == '_') {
                        values.put(it.group(2) != null ? it.group(2) : it.group(1), mod + "." + it.group(1));
                    }
                }
            }
        }
        boolean test = false;
        String fn = "?";
        for (int i = 0; i < lines.length; i++) {
            String l = lines[i];
            if (l.startsWith("// ---- tests")) break;
            if (useLines.contains(i)) continue;
            if (l.startsWith("test ")) test = true;
            if (test) {
                if (l.equals("}")) test = false;
                continue;
            }
            Matcher f = Pattern.compile("^(?:pub )?fn (\\w+)").matcher(l);
            if (f.find()) fn = f.group(1);
            String code = l.replaceAll("//.*", "");
            String where = rel + ":" + (i + 1);
            String owner = file.startsWith("lib/joust/") ? fn : "*";
            Matcher c = QUALIFIED.matcher(code);
            while (c.find()) {
                String mod = modules.get(c.group(1));
                if (mod != null && reads(mod)) found.computeIfAbsent(file + "|" + owner + "|" + mod + "." + c.group(2), k -> new TreeSet<>()).add(where);
            }
            for (var e : values.entrySet()) {
                String canonical = e.getValue();
                if (!reads(canonical.substring(0, canonical.lastIndexOf('.')))) continue;
                if (Pattern.compile("(?<![\\w.])" + Pattern.quote(e.getKey()) + "\\b(?!\\s*:)").matcher(code).find()) {
                    found.computeIfAbsent(file + "|" + owner + "|" + canonical, k -> new TreeSet<>()).add(where);
                }
            }
            if (Pattern.compile("(==|!=)\\s*\\[\\]").matcher(code).find()) {
                found.computeIfAbsent(file + "|" + owner + "|[]:" + code.strip(), k -> new TreeSet<>()).add(where);
            }
        }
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
        for (String text : List.of("use aiken/collection/list.{any as}\n", "  use aiken/collection/list\n",
                "use aiken/collection/list.{\n  any,\n", "use aiken/collection/list.{any}.{all}\n", "use Aiken/List\n")) {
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
