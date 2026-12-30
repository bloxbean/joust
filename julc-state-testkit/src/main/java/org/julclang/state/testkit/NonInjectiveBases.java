package org.julclang.state.testkit;

import org.julclang.core.PlutusData;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;
import java.util.concurrent.ConcurrentHashMap;

/**
 * #253 r7 C338 (b', the coordinator's ruling; ADR r35's "Bases"): a jointly accepted context on which the translation's
 * renaming is not one to one over the base pair's byte strings is no rule-8 base. Its own data holds the value the
 * renaming targets (the other build's hash, say), so two of its values would translate to one. Membership is the
 * computed predicate ({@link RawTranslation#nonInjectiveBase}, the C338 check on the base pair before any edit), never a
 * list. Such a base generates no edits, is never evaluated and is no coverage. The set a leg meets is pinned exactly, per
 * leg and build, by base digest, with its arm and the colliding value: a new one fails until it is reviewed, and a
 * pinned one that no longer occurs fails too. Pin rows: {@code leg, build, arm, base digest, colliding value (hex)}.
 */
public final class NonInjectiveBases {
    private final Set<String> found = ConcurrentHashMap.newKeySet();

    /**
     * Whether the base pair ({@code julcBase} of {@code arm}, the other build's {@code otherBase}, the script hash
     * {@code from} renamed {@code to}) is no rule-8 base; records it when it is not one.
     */
    public boolean excluded(String arm, PlutusData julcBase, PlutusData otherBase, byte[] from, byte[] to) {
        var c = RawTranslation.nonInjectiveBase(julcBase, otherBase, from, to);
        if (c == null) return false;
        found.add(arm + "\t" + DataKey.digest(julcBase) + "\t" + c.image());
        return true;
    }

    /** The number of distinct bases recorded. */
    public int size() {
        return found.size();
    }

    /** This run's pin rows for {@code leg} and {@code build}, sorted. */
    public List<String> rows(String leg, String build) {
        var out = new TreeSet<String>();
        for (String r : found) out.add(leg + "\t" + build + "\t" + r);
        return List.copyOf(out);
    }

    /**
     * The problems of {@code rows} against the pins in {@code tsv} for {@code leg} and {@code build}: exactly the pinned
     * set (a new base fails until it is reviewed; a pinned base that did not occur fails too).
     */
    public static List<String> problems(String tsv, String leg, String build, List<String> rows) {
        var pinned = new TreeSet<String>();
        for (String line : tsv.split("\n")) {
            if (!line.isBlank() && !line.startsWith("#") && line.startsWith(leg + "\t" + build + "\t")) pinned.add(line);
        }
        var actual = new TreeSet<>(rows);
        var out = new ArrayList<String>();
        for (String r : actual) if (!pinned.contains(r)) out.add("a non-injective base not pinned (C338: no rule-8 base until reviewed): " + r.replace('\t', ' '));
        for (String r : pinned) if (!actual.contains(r)) out.add("a pinned non-injective base not seen: " + r.replace('\t', ' '));
        return out;
    }
}
