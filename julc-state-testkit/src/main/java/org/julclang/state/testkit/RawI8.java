package org.julclang.state.testkit;

import java.util.List;

/**
 * #245 r3 C108: the I8 gate of a raw edit both validators refuse (ADR-0026 D10 rule 8, D12), shared by the two Aiken legs
 * (julc-state-toolchain's AikenLeg and examples:dsl-aiken's AikenLegs). Two refusals agree when they name the same checks
 * in the same order (the complete ordered lists of trace classes, never only the last); otherwise the difference is
 * allowed only as one of D12's crossed cases, decided by the edit's refuse-more position and both lists:
 * <ul>
 *   <li>class 2 (the own state's datum, edited in the own input): the Aiken validator's typed decode of its own state fails
 *       at entry, untraced (an empty list: a {@code #params:} or any other trace is another check), and JuLC refuses later,
 *       naming a check (a non-empty list);</li>
 *   <li>class 1/2 (a read state's datum, edited in a reference input): the Aiken validator refuses at the read's entry,
 *       untraced or with that read's one {@code #read:} trace alone, and JuLC refuses later, naming another check;</li>
 *   <li>class 3 (a deposit claim's {@code by}, edited in the output registry): the claim's typed decode fails first,
 *       untraced, and JuLC refuses later, naming a check.</li>
 * </ul>
 * Anything else (an unrelated prefix, a trace among others, JuLC untraced, an edit at no refuse-more position) is no
 * exception: an I8 problem. #245 r4 C118: the position is established on the evaluated arm ({@link Position}, from
 * {@link RawArm}), and JuLC's later refusal must be attributable to that arm.
 */
public final class RawI8 {
    private RawI8() {
    }

    /** A trace's class: its first line, stripped (the check it names). */
    public static String traceClass(String trace) {
        String t = trace.strip();
        int nl = t.indexOf('\n');
        return nl < 0 ? t : t.substring(0, nl);
    }

    /** A trace list as the checks it names, in order; null is empty. */
    public static List<String> classes(List<String> traces) {
        return traces == null ? List.of() : traces.stream().map(RawI8::traceClass).toList();
    }

    /** Whether two refusals name the same checks in the same order (the complete lists). */
    public static boolean same(List<String> aikenTraces, List<String> julcTraces) {
        return classes(aikenTraces).equals(classes(julcTraces));
    }

    /**
     * #245 r4 C118: an edit's refuse-more position, established on the evaluated arm ({@link RawArm}): {@code klass}
     * ({@code "2"}: the own state's datum in the own input; {@code "1/2"}: the datum of the reference input read n of the arm
     * resolves to; {@code "3"}: a deposit claim's {@code by} in the output registry the arm reads), its {@code description}
     * (as reported), the arm's key {@code word} ({@code spend0}), and for a read its {@code readNo} (n) and the one key its
     * entry failure may name, {@code entryKey} ({@code #read:spend0.n}).
     */
    public record Position(String klass, String description, String word, String entryKey, int readNo) {
        public Position {
            if (word == null) throw new IllegalArgumentException("a refuse-more position needs the evaluated arm");
        }

        @Override
        public String toString() {
            return description;
        }
    }

    private static final java.util.regex.Pattern KEY = java.util.regex.Pattern.compile("^#(\\w+):(\\w+)\\.(\\d+)$");

    /**
     * The crossed case of D12 the difference between the two refusals is, or null (#245 r3 C108, r4 C118). The Aiken
     * validator fails at the position's entry: untraced (classes 2 and 3), or untraced or with the read's own entry key
     * alone (class 1/2); and JuLC refuses later, by a check attributable to that arm: its last trace is a check's message
     * (no {@code #} key), or a key of the same arm ({@code #<kind>:<word>.<n>}; for a read, only a later read's,
     * {@code n > readNo}). A key of another arm (a {@code #params:mint0.0} on a spend), an unrelated prefix, JuLC untraced, or
     * no position is no exception.
     */
    public static String exception(Position p, List<String> aikenTraces, List<String> julcTraces) {
        if (p == null) return null;
        List<String> a = classes(aikenTraces), j = classes(julcTraces);
        if (a.equals(j) || j.isEmpty()) return null;   // no difference; or JuLC names no later check
        boolean entry = switch (p.klass()) {
            case "2", "3" -> a.isEmpty();
            case "1/2" -> (a.isEmpty() || a.equals(List.of(p.entryKey()))) && !j.contains(p.entryKey());   // JuLC passed that read
            default -> false;
        };
        return entry && laterOnArm(p, j.get(j.size() - 1)) ? "a crossed case of " + p.description() : null;
    }

    /** Whether JuLC's last refusal {@code key} is a check of {@code p}'s arm after the position's entry. */
    static boolean laterOnArm(Position p, String key) {
        var m = KEY.matcher(key);
        if (!m.matches()) return !key.startsWith("#");   // a check's message (a require of the arm's code)
        if (!m.group(2).equals(p.word())) return false;   // another arm's key
        if (p.klass().equals("1/2")) return m.group(1).equals("read") && Integer.parseInt(m.group(3)) > p.readNo();
        return true;
    }
}
