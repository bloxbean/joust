package org.julclang.state.testkit;

import java.util.List;

/**
 * #262 C324: rule 8's verdict-and-trace decision on one paired edit (ADR-0026 D10 rule 8 r34, "Verdicts on pairs"), on
 * the edit's D12 position as the leg's classifier gives it (julc-state-toolchain's {@code AikenLeg.refuseMoreClass}: class 3
 * and 4 there, the datum positions {@link RawPositions#datum}, the inner constructor {@link RawInner#position}). Every
 * comparison is {@link RawI8}'s, the decisions every rule 8 gate shares (#253 r7, #262 r4 C330):
 * <ul>
 *   <li>both accept: their complete trace lists are equal ({@link RawI8#same});</li>
 *   <li>both refuse: the same complete trace lists ({@link RawI8#same}), or an I8 exception D12 lists
 *   ({@link RawI8#exception}, on the edit's position and the arm's inventory);</li>
 *   <li>JuLC accepts and the Aiken validator refuses: only at an exact D12 position, and only with that position's entry
 *   failure ({@link RawI8#refuseMore}: untraced, or for a read state its exact entry key alone);</li>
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
            return RawI8.same(a, j) ? new Decision(Kind.AGREE, null)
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
     * Whether an Aiken refusal at {@code p} is the failure of its entry: {@link RawI8#refuseMore} (#262 r4 C330: the
     * complete trace list, untraced, or for a read state exactly {@code [p.entryKey()]}; never a trace's first line).
     */
    public static boolean atEntry(RawI8.Position p, List<String> aikenTraces) {
        return RawI8.refuseMore(p, aikenTraces) != null;
    }
}
