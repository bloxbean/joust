package org.julclang.state.testkit;

import org.julclang.core.PlutusData;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * #253 r8 (ADR-0026 r36/r37 D10 rule 8, F61; the legs' one record of it): the off-ledger contexts a leg evaluated, decided on
 * every evaluated context ({@link LedgerShape#offLedger}: the closed list (a)-(c)), a base or an edit of one, in both builds.
 * On such a context the verdicts are compared, and the complete traces where both accept (a difference is a problem, as an
 * Aiken-only acceptance is: I2). The rest is pinned per occurrence and never classified: each Aiken-only refusal, and each
 * pair of refusals whose complete trace lists differ. Pin rows: {@code leg, build, arm, the base's digest (DataKey.digest),
 * the edit, the kind, why (the reason), Aiken's traces, JuLC's traces}, compared as a multiset.
 */
public final class OffLedgerEdits {
    /** An Aiken-only refusal on an off-ledger context. */
    public static final String REFUSES = "Aiken refuses, JuLC accepts";
    /** Both refuse on an off-ledger context, with different complete trace lists. */
    public static final String TRACES = "both refuse, the traces differ";

    private final Map<String, AtomicInteger> rows = new ConcurrentHashMap<>();
    private final Map<String, AtomicInteger> evaluated = new ConcurrentHashMap<>();

    /** Counts one evaluated off-ledger edit of {@code arm} (compared on verdicts and accepted traces). */
    public void evaluated(String arm) {
        evaluated.computeIfAbsent(arm, k -> new AtomicInteger()).incrementAndGet();
    }

    /** Records one occurrence: {@code kind} ({@link #REFUSES} or {@link #TRACES}) of the edit {@code edit} of {@code base} on {@code arm}. */
    public void record(String arm, PlutusData base, String edit, String kind, String why, List<String> aikenTraces, List<String> julcTraces) {
        String row = arm + "\t" + DataKey.digest(base) + "\t" + edit + "\t" + kind + "\t" + why + "\t" + RawI8.complete(aikenTraces) + "\t"
                + RawI8.complete(julcTraces);
        rows.computeIfAbsent(row, k -> new AtomicInteger()).incrementAndGet();
    }

    /** The number of off-ledger edits evaluated, per arm (sorted). */
    public Map<String, Integer> evaluated() {
        var out = new TreeMap<String, Integer>();
        evaluated.forEach((a, n) -> out.put(a, n.get()));
        return out;
    }

    /** The number of recorded occurrences. */
    public int size() {
        return rows.values().stream().mapToInt(AtomicInteger::get).sum();
    }

    /** This run's pin rows for {@code leg} and {@code build}, one per occurrence, sorted. */
    public List<String> rows(String leg, String build) {
        var out = new ArrayList<String>();
        new TreeMap<>(rows).forEach((r, n) -> {
            for (int i = 0; i < n.get(); i++) out.add(leg + "\t" + build + "\t" + r);
        });
        return out;
    }

    /** The problems of {@code rows} against the pins in {@code tsv} for {@code leg} and {@code build}: exactly the pinned multiset. */
    public static List<String> problems(String tsv, String leg, String build, List<String> rows) {
        var pinned = new TreeMap<String, Integer>();
        for (String line : tsv.split("\n")) {
            if (!line.isBlank() && !line.startsWith("#") && line.startsWith(leg + "\t" + build + "\t")) pinned.merge(line, 1, Integer::sum);
        }
        var actual = new TreeMap<String, Integer>();
        for (String r : rows) actual.merge(r, 1, Integer::sum);
        var out = new ArrayList<String>();
        actual.forEach((r, n) -> {
            int p = pinned.getOrDefault(r, 0);
            if (n > p) out.add("an off-ledger edit not pinned (ADR-0026 rule 8: reviewed before it is pinned)" + (n - p > 1 ? " x" + (n - p) : "") + ": "
                    + r.replace('\t', ' '));
        });
        pinned.forEach((r, n) -> {
            int a = actual.getOrDefault(r, 0);
            if (n > a) out.add("a pinned off-ledger edit not seen" + (n - a > 1 ? " x" + (n - a) : "") + ": " + r.replace('\t', ' '));
        });
        return out;
    }
}
