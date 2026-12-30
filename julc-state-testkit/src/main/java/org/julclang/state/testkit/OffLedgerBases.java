package org.julclang.state.testkit;

import org.julclang.core.PlutusData;

import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentSkipListSet;
import java.util.function.Predicate;

/**
 * #245 r8 (Codex C234; the legs' one record of it): a leg's off-ledger bases ({@link LedgerShape#unmintable}): every
 * distinct off-ledger context of an arm is one of its bases (no dedup by arm: a second base with another excluded name is
 * compared and proved too), and every name any off-ledger context excludes is collected per contract, whether or not its
 * context is taken, for {@link MintProof}. Pin rows: {@code leg, build, arm, off-ledger bases, their Aiken-only refusals,
 * whether the arm has a ledger-shaped base too, why} (each distinct reason, sorted, "; "-joined).
 */
public final class OffLedgerBases {
    private final Map<String, Set<DataKey>> taken = new ConcurrentHashMap<>();
    private final Map<String, Set<String>> reasons = new ConcurrentHashMap<>();
    private final Map<String, Set<String>> names = new ConcurrentHashMap<>();

    /**
     * Records the off-ledger context {@code context} of {@code arm} (contract {@code contract}, excluding {@code excluded}:
     * hex names) and whether it is new: a distinct context, to be compared on verdicts. Every excluded name is collected.
     */
    public boolean take(String contract, String arm, PlutusData context, String why, Collection<String> excluded) {
        exclude(contract, excluded);
        boolean fresh = taken.computeIfAbsent(arm, k -> ConcurrentHashMap.newKeySet()).add(DataKey.of(context));
        if (fresh) reasons.computeIfAbsent(arm, k -> new ConcurrentSkipListSet<>()).add(why);
        return fresh;
    }

    /** Collects the names an off-ledger context of {@code contract} excludes, whether or not the context is taken. */
    public void exclude(String contract, Collection<String> excluded) {
        names.computeIfAbsent(contract, k -> new ConcurrentSkipListSet<>()).addAll(excluded);
    }

    /** Every name an off-ledger context excluded, per contract (hex, sorted). */
    public Map<String, Set<String>> names() {
        var out = new java.util.TreeMap<String, Set<String>>();
        names.forEach((c, n) -> out.put(c, new TreeSet<>(n)));
        return out;
    }

    /** The arms with an off-ledger base. */
    public Set<String> arms() {
        return new TreeSet<>(taken.keySet());
    }

    /** The number of distinct off-ledger bases of {@code arm}. */
    public int count(String arm) {
        var t = taken.get(arm);
        return t == null ? 0 : t.size();
    }

    /** This run's pin rows for {@code leg} and {@code build}, sorted. */
    public List<String> rows(String leg, String build, Map<String, Integer> refusals, Predicate<String> ledgerBaseToo) {
        var rows = new TreeSet<String>();
        for (String arm : arms()) {
            rows.add(leg + "\t" + build + "\t" + arm + "\t" + count(arm) + "\t" + refusals.getOrDefault(arm, 0) + "\t"
                    + (ledgerBaseToo.test(arm) ? "a ledger base too" : "no ledger base") + "\t" + String.join("; ", reasons.getOrDefault(arm, Set.of())));
        }
        return List.copyOf(rows);
    }

    /**
     * The problems of {@code rows} against the pins in {@code tsv} for {@code leg} and {@code build}: exactly the pinned
     * rows (a new base, a changed count or reason, a pinned row gone: each fails until reviewed). Mint-proof rows are
     * {@link MintProof#pinProblems}'.
     */
    public static List<String> problems(String tsv, String leg, String build, List<String> rows) {
        var pinned = new TreeSet<String>();
        for (String line : tsv.split("\n")) {
            if (!line.isBlank() && !line.startsWith("#") && line.startsWith(leg + "\t" + build + "\t")) pinned.add(line);
        }
        var actual = new TreeSet<>(rows);
        var out = new ArrayList<String>();
        for (String r : actual) if (!pinned.contains(r)) out.add("an off-ledger base not pinned: " + r.replace('\t', ' '));
        for (String r : pinned) if (!actual.contains(r)) out.add("a pinned off-ledger base not seen: " + r.replace('\t', ' '));
        return out;
    }
}
