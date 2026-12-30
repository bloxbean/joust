package org.julclang.state.examples.dsl;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/**
 * #262 r12 (ADR-0026 D10 on M4): the M4 run's entries, scope "M4", read from two pinned lists in the TSV style of the other
 * milestones' pins, so that the reviewers confirm (rule 7) exactly what the run reads:
 * <ul>
 *   <li>{@code d10-m4-equivalents.tsv}: {@code <mutant id> TAB <reason> TAB <citations, " ;; " between>};</li>
 *   <li>{@code d10-m4-groups.tsv}: {@code <group> TAB <contract> TAB <members, " ;; " between> TAB <why>};</li>
 *   <li>{@code d10-m4-exemptions.tsv}: {@code <kind> TAB <LEDGER|BUILTIN|DEAD|REDECODE> TAB <reason> TAB <boundary vector>
 *   TAB <mask, or empty>}: entries of the existing categories (D10.Exempt) only;</li>
 *   <li>{@code d10-m4-identities.tsv} (#262 r13 V718): {@code <point> TAB <row> TAB <contracts, ","> TAB <reason>}: the
 *   reviewed identity points ({@link AikenMutationTest#identityProblems}).</li>
 * </ul>
 * Blank lines, a lone {@code #} and lines starting with {@code "# "} are comments (a row may start with a generated kind, {@code #read}). The M1 and M2 runs never take these entries (D10.inScope),
 * nor the M4 run theirs.
 */
final class D10ListsM4 {
    private D10ListsM4() {}

    static final String SEP = " ;; ";
    static final String EQUIVALENTS_FILE = "d10-m4-equivalents.tsv", GROUPS_FILE = "d10-m4-groups.tsv", EXEMPTIONS_FILE = "d10-m4-exemptions.tsv",
            IDENTITIES_FILE = "d10-m4-identities.tsv";

    /** #262 r13 V718: a reviewed identity point: its row, the exact contracts it is identical on, and why. */
    record Identity(String point, String row, List<String> contracts, String reason) {}

    static final List<Identity> IDENTITIES = read(IDENTITIES_FILE, 4).stream()
            .map(r -> new Identity(r[0], r[1], Arrays.stream(r[2].split(",")).map(String::strip).toList(), r[3])).toList();

    static final List<D10.Equivalent> EQUIVALENT = read(EQUIVALENTS_FILE, 3).stream()
            .map(r -> new D10.Equivalent(r[0], "M4", r[1], split(r[2]))).toList();
    static final List<D10.Group> GROUPS = read(GROUPS_FILE, 4).stream()
            .map(r -> new D10.Group(r[0], "M4", r[1], split(r[2]), r[3])).toList();

    static final List<D10.Exemption> EXEMPT = read(EXEMPTIONS_FILE, 5).stream()
            .map(r -> new D10.Exemption(r[0], "M4", D10.Exempt.valueOf(r[1]), r[2], r[3], r[4].isBlank() ? null : r[4])).toList();

    static <T> List<T> with(List<T> m4, List<T> others) {
        var out = new ArrayList<T>(others);
        out.addAll(m4);
        return List.copyOf(out);
    }

    static List<String> split(String s) {
        return s.isBlank() ? List.of() : Arrays.stream(s.split(java.util.regex.Pattern.quote(SEP))).map(String::strip).toList();
    }

    /** The rows of {@code file} (a test resource), each with exactly {@code columns} tab-separated columns. */
    static List<String[]> read(String file, int columns) {
        var in = D10ListsM4.class.getClassLoader().getResourceAsStream(file);
        if (in == null) throw new IllegalStateException("no " + file + " on the test classpath");
        var out = new ArrayList<String[]>();
        try (var r = new BufferedReader(new InputStreamReader(in, StandardCharsets.UTF_8))) {
            String line;
            int n = 0;
            while ((line = r.readLine()) != null) {
                n++;
                // A comment is "# ..." (a row's first column may be a generated kind, #read, #pay: never a comment).
                if (line.isBlank() || line.equals("#") || line.startsWith("# ")) continue;
                String[] cols = line.split("\t", -1);
                if (cols.length != columns) throw new IllegalStateException(file + ":" + n + ": " + cols.length + " columns, not " + columns);
                out.add(cols);
            }
        } catch (IOException e) {
            throw new IllegalStateException(file, e);
        }
        return out;
    }
}
