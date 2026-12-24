package org.julclang.state.testkit;

import java.util.List;

/**
 * #262 C324: rule 8's verdict-and-trace decision on one paired edit (ADR-0026 D10 rule 8 r34, "Verdicts on pairs"),
 * shared by every rule 8 gate (julc-state-toolchain's AikenLeg on every leg and on generated programs, examples:dsl-aiken's
 * AikenLegs and the processor's AikenRawContextGate), as the position classifier is ({@link RawContextsD12}):
 * <ul>
 *   <li>both accept: their complete trace lists are equal (every trace whole, in order);</li>
 *   <li>both refuse: the same checks ({@link RawI8#same}), or an I8 exception D12 lists ({@link RawI8#exception}, on the
 *   edit's position and the arm's inventory);</li>
 *   <li>JuLC accepts and the Aiken validator refuses: only at an exact D12 position ({@link RawContextsD12#position}), and
 *   only with the failure of that position's entry ({@link #atEntry}: the typed decode fails untraced, or a read's entry
 *   check names that read alone). Class 4, the ledger-built purpose argument, is decoded by the handler before any check
 *   of the arm (#262 C307);</li>
 *   <li>the Aiken validator accepts what JuLC refuses: never.</li>
 * </ul>
 */
public final class RawVerdict {
    private RawVerdict() {}

    /** What a pair's verdicts are: agreeing, a refuse-more at a D12 position, an I8 exception, or a problem. */
    public enum Kind { AGREE, REFUSE_MORE, I8_EXCEPTION, PROBLEM }

    /** A decision: its kind, and its detail (the position or exception, or the problem as reported). */
    public record Decision(Kind kind, String detail) {}

    /**
     * The decision on the edit {@code what} (as reported), JuLC's verdict and complete trace list ({@code julcOk},
     * {@code julcTraces}), the Aiken validator's ({@code aikenOk}, {@code aikenTraces}), the edit's D12 position on the
     * evaluated arm ({@code position}, null: none) and the arm's check inventory ({@code inventory}).
     */
    public static Decision decide(String what, boolean julcOk, List<String> julcTraces, boolean aikenOk, List<String> aikenTraces,
                                  RawI8.Position position, RawI8.Inventory inventory) {
        List<String> j = julcTraces == null ? List.of() : julcTraces, a = aikenTraces == null ? List.of() : aikenTraces;
        if (julcOk && aikenOk) {
            return a.equals(j) ? new Decision(Kind.AGREE, null)
                    : new Decision(Kind.PROBLEM, what + ": both accept, with different trace lists (Aiken " + a + ", JuLC " + j + ")");
        }
        if (aikenOk) return new Decision(Kind.PROBLEM, what + ": the Aiken validator ACCEPTS what the JuLC validator refuses (JuLC traces " + j + ")");
        if (julcOk) {
            if (position == null) {
                return new Decision(Kind.PROBLEM, what + ": the Aiken validator refuses what the JuLC validator accepts (Aiken traces " + a + ")");
            }
            if (!atEntry(position, a)) {
                return new Decision(Kind.PROBLEM, what + ": the Aiken validator refuses what the JuLC validator accepts at " + position
                        + ", but traced (Aiken traces " + a + "): not the position's entry failure");
            }
            return new Decision(Kind.REFUSE_MORE, position.toString());
        }
        if (RawI8.same(a, j)) return new Decision(Kind.AGREE, null);
        String x = RawI8.exception(position, inventory, a, j);
        return x != null ? new Decision(Kind.I8_EXCEPTION, x)
                : new Decision(Kind.PROBLEM, what + ": both refuse, naming different checks (I8): Aiken " + a + ", JuLC " + j);
    }

    /**
     * #262 C307: a refusal at a datum position is the failure of its entry only when it is untraced, as a typed decode fails
     * (classes 2 and 3), or for a read state (class 1/2) untraced or with that read's own entry key alone, the entry
     * check's trace ({@link RawI8.Position#entryKey}, as {@link RawI8#exception} admits it). #262 V1010: class 4 (the
     * ledger-built purpose argument, whose typed decode refuses first) untraced too, as every class: a refusal at a named
     * check, on a context JuLC accepts, is no refuse-more.
     */
    public static boolean atEntry(RawI8.Position p, List<String> aikenTraces) {
        if (aikenTraces == null || aikenTraces.isEmpty()) return true;
        return p.klass().equals("1/2") && p.entryKey() != null && RawI8.classes(aikenTraces).equals(List.of(p.entryKey()));
    }
}
