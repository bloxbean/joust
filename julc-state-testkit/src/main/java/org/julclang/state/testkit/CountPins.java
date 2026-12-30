package org.julclang.state.testkit;

/**
 * #253 r8 (ADR-0026 r36 F63): a count a leg prints and pins per build: rows {@code leg, build, what, n}. A count that differs
 * from its pin, or has none, fails until reviewed.
 */
public final class CountPins {
    private CountPins() {
    }

    /** The row for {@code leg}, {@code build} and {@code what} with count {@code n}. */
    public static String row(String leg, String build, String what, int n) {
        return leg + "\t" + build + "\t" + what + "\t" + n;
    }

    /** The problem of count {@code n} against {@code tsv}'s pin for {@code leg}, {@code build} and {@code what}, or null (as pinned). */
    public static String problem(String tsv, String leg, String build, String what, int n) {
        Integer pinned = null;
        for (String line : tsv.split("\n")) {
            String[] f = line.split("\t");
            if (line.isBlank() || line.startsWith("#") || f.length != 4 || !f[0].equals(leg) || !f[1].equals(build) || !f[2].equals(what)) continue;
            if (pinned != null) return "a count pinned twice: " + leg + " " + build + " " + what;
            pinned = Integer.parseInt(f[3]);
        }
        if (pinned == null) return "a count not pinned (reviewed before it is pinned): " + row(leg, build, what, n).replace('\t', ' ');
        return pinned == n ? null : what + " (" + leg + ", " + build + "): " + n + ", pinned " + pinned;
    }
}
