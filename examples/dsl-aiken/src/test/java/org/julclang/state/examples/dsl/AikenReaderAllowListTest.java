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
        // context.ak
        allow("lib/joust/context.ak|signed_by|aiken/collection/list.foldl", "ContextsLib.java:109 (julc-stdlib) signedBy reads every signatory; a fold");
        // instance.ak
        allow("lib/joust/instance.ak|only_burns|aiken/collection/list.foldl", VG + "2395 onlyBurns reads every token of the policy");
        allow("lib/joust/instance.ak|only_burns|[]:tokens != [] && all_burn", VG + "2395 a decoded token list tested for emptiness and folded"
                + " (all_burn) by the same code: its decode cannot be dropped (D12)");
        allow("lib/joust/instance.ak|seed_consumed|aiken/collection/list.foldl", VG + "2368 seedConsumed reads every input");
        allow("lib/joust/instance.ak|unique_output_with|aiken/collection/list.filter", VG + "2437 uniqueOutputWith reads every output's value");
        // payout.ak
        allow("lib/joust/payout.ak|paid|aiken/collection/list.foldl", VG + "2555 payoutsTagged reads every payout and every output");
        allow("lib/joust/payout.ak|total|aiken/collection/list.foldl", "not transaction data: the transition's payouts");
        // generated validators
        allow("validators|*|aiken/collection/list.foldl", VG + "493 ContextsLib.findOwnInput (julc-stdlib ContextsLib.java:145): every input read, the last match kept, as the fold");
        // generated transitions (.jsc bodies)
        allow("transitions|*|aiken/collection/list.all", JSC + JE + "1817 all is `body && rec`, which stops at the first false, as list.all");
        allow("transitions|*|aiken/collection/list.find", JSC + JE + "1818 find returns at the first match, as list.find");
        allow("transitions|*|aiken/collection/list.has", JSC + JE + "2172 has stops at the first equal element");
        allow("transitions|*|aiken/collection/list.foldl", JSC + "a fold over a .jsc list reads every element on both");
        allow("transitions|*|aiken/collection/list.reverse", JSC + "a list built by a .jsc loop, reversed");
        allow("transitions|*|aiken/collection/list.map", JSC + "a .jsc map reads every element on both");
    }

    @Test
    void everyTransactionReader_isOnTheAllowList_withItsCitation() throws IOException {
        Path project = AikenLegs.keptProject();
        var found = new TreeMap<String, TreeSet<String>>();   // key -> where
        var sources = new TreeMap<String, String>();
        try (Stream<Path> s = Files.walk(project)) {
            for (Path p : s.filter(x -> x.toString().endsWith(".ak") && !project.relativize(x).startsWith("build")).sorted().toList()) {
                sources.put(project.relativize(p).toString().replace('\\', '/'), Files.readString(p));
            }
        }
        // The support modules the M1 contracts reach: those their validators and transitions use, and what those use
        // (m2c: the support library also holds the M2 modules, which no M1 contract reaches; their readers are the M2
        // parity suite's).
        var reached = new TreeSet<String>();
        var queue = new java.util.ArrayDeque<String>();
        sources.forEach((rel, text) -> {
            if (!rel.startsWith("lib/joust/")) queue.addAll(uses(text));
        });
        while (!queue.isEmpty()) {
            String m = queue.poll();
            String text = sources.get("lib/joust/" + m + ".ak");
            if (text != null && reached.add(m)) queue.addAll(uses(text));
        }
        sources.forEach((rel, text) -> {
            String file = rel.startsWith("validators/") ? "validators" : rel.startsWith("lib/joust/") ? rel : "transitions";
            if (rel.startsWith("lib/joust/") && !reached.contains(rel.substring("lib/joust/".length(), rel.length() - 3))) return;
            scan(file, rel, text, found);
        });
        var problems = new java.util.ArrayList<String>();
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

    /** The support modules {@code text} uses ({@code use joust/<module>}). */
    static List<String> uses(String text) {
        var out = new java.util.ArrayList<String>();
        Matcher m = Pattern.compile("(?m)^use joust/(\\w+)").matcher(text);
        while (m.find()) out.add(m.group(1));
        return out;
    }

    static void scan(String file, String rel, String text, Map<String, TreeSet<String>> found) {
        String[] lines = text.split("\n", -1);
        var alias = new LinkedHashMap<String, String>();
        Pattern use = Pattern.compile("^use ([\\w/]+)(?:\\.\\{([^}]*)\\})?(?: as (\\w+))?");
        for (String l : lines) {
            Matcher m = use.matcher(l);
            if (!m.find()) continue;
            String mod = m.group(1);
            alias.put(m.group(3) != null ? m.group(3) : mod.substring(mod.lastIndexOf('/') + 1), mod);
            if (m.group(2) != null) {
                for (String n : m.group(2).split(",")) {
                    n = n.strip();
                    if (!n.isEmpty() && Character.isLowerCase(n.charAt(0))) alias.put("@" + n, mod);
                }
            }
        }
        boolean test = false;
        String fn = "?";
        Pattern call = Pattern.compile("\\b(\\w+)\\.(\\w+)\\(");
        for (int i = 0; i < lines.length; i++) {
            String l = lines[i];
            if (l.startsWith("// ---- tests")) break;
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
            Matcher c = call.matcher(code);
            while (c.find()) {
                String mod = alias.get(c.group(1));
                if (mod != null && reads(mod)) found.computeIfAbsent(file + "|" + owner + "|" + mod + "." + c.group(2), k -> new TreeSet<>()).add(where);
            }
            for (var e : alias.entrySet()) {
                if (e.getKey().startsWith("@") && reads(e.getValue()) && Pattern.compile("\\b" + e.getKey().substring(1) + "\\(").matcher(code).find()) {
                    found.computeIfAbsent(file + "|" + owner + "|" + e.getValue() + "." + e.getKey().substring(1), k -> new TreeSet<>()).add(where);
                }
            }
            if (Pattern.compile("(==|!=)\\s*\\[\\]").matcher(code).find()) {
                found.computeIfAbsent(file + "|" + owner + "|[]:" + code.strip(), k -> new TreeSet<>()).add(where);
            }
        }
    }

    /** A stdlib module whose functions can read transaction data. */
    static boolean reads(String module) {
        return module.equals("aiken/collection/list") || module.equals("aiken/collection/pairs") || module.equals("aiken/collection/dict")
                || module.startsWith("cardano/");
    }
}
