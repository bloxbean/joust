package org.julclang.state.testkit;

import org.julclang.core.PlutusData;

import java.util.Collection;
import java.util.List;
import java.util.Set;
import java.util.SortedMap;
import java.util.TreeMap;
import java.util.concurrent.ConcurrentHashMap;

/**
 * ADR-0026 D10 rule 8's bases (#253 ADR r34 F56, the coordinator's ruling). The differential takes <b>every</b> distinct
 * jointly accepted ledger context of an arm as a base (exact duplicates folded, no caps), in every leg that runs it
 * unmutated: dsl-aiken (M1), the M1/M2 leg and the M3 leg, traced and untraced. An arm with none is never a base, so it
 * has no edit: RawCoverage reports it, and the gate fails unless it is excluded with a reason.
 */
public final class RawBases {
    private RawBases() {}

    /** The unmutated differential: every distinct jointly accepted context of an arm is a base. */
    public static final boolean EVERY_BASE = true;

    /**
     * The mutation runs (rules 1-4: the traced M1+M2 mutants, the M3 native pass) keep one base per arm for their rule-8
     * vectors. A mutant that survives for lack of a vector is an unexplained survivor, which fails the gate already, so
     * more bases there would add kills, not soundness, at a cost of hours.
     */
    public static final int MUTATION_BASES_PER_ARM = 1;

    /** One leg's taken bases: arm and context, exactly. */
    public static final class Taken {
        private final Set<List<Object>> taken = ConcurrentHashMap.newKeySet();

        /** Whether {@code context} is a new base of {@code arm} (with {@link #EVERY_BASE}; else whether the arm has none yet). */
        public boolean take(String arm, PlutusData context) {
            return taken.add(EVERY_BASE ? List.of(arm, DataKey.of(context)) : List.of(arm));
        }

        public int size() {
            return taken.size();
        }
    }

    /** Rule 8's refuse-more entries ({@code ... (D12 class n: position)}) counted by class and position. */
    public static SortedMap<String, Integer> byClass(Collection<String> refuseMore) {
        var out = new TreeMap<String, Integer>();
        for (String x : refuseMore) {
            int i = x.lastIndexOf("(D12 class ");
            out.merge(i < 0 || !x.endsWith(")") ? "(no class: " + x + ")" : x.substring(i + 1, x.length() - 1), 1, Integer::sum);
        }
        return out;
    }
}
