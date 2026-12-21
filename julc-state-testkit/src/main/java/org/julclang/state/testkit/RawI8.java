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
 * exception: an I8 problem.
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
     * The crossed case of D12 the difference between the two refusals is, or null. {@code refuseMoreClass} is the edit's
     * refuse-more position as each leg's {@code refuseMoreClass} names it ({@code "D12 class 2: ..."}, {@code "D12 class
     * 1/2: ..."}, {@code "D12 class 3: ..."}), null when the edit is at none.
     */
    public static String exception(String refuseMoreClass, List<String> aikenTraces, List<String> julcTraces) {
        if (refuseMoreClass == null) return null;
        List<String> a = classes(aikenTraces), j = classes(julcTraces);
        if (a.equals(j) || j.isEmpty()) return null;   // no difference; or JuLC names no later check
        boolean entry;
        if (refuseMoreClass.startsWith("D12 class 2:") || refuseMoreClass.startsWith("D12 class 3:")) {
            entry = a.isEmpty();
        } else if (refuseMoreClass.startsWith("D12 class 1/2:")) {
            entry = a.isEmpty() || a.size() == 1 && a.get(0).startsWith("#read:") && !j.contains(a.get(0));
        } else {
            entry = false;
        }
        return entry ? "a crossed case of " + refuseMoreClass : null;
    }
}
