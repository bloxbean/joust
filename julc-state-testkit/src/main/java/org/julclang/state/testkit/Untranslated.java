package org.julclang.state.testkit;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * The contexts a parity leg could not compare because {@link ScriptContexts} refused to translate them for the other
 * script (#234 review r11, C180 and C185). A leg skips such a context (no run, never counted as equal) and records each
 * occurrence here, with its test, call, run identity and reason, without deduplicating. A gate then fails unless the
 * occurrences are exactly an expected list: a skip must never leave parity green because the remaining comparisons still
 * meet a coverage minimum.
 */
public final class Untranslated {
    /** One skipped context: where it was evaluated ({@code test}, {@code call}), which evaluation ({@code run}), and why. */
    public record Skip(String contract, String test, String call, long run, String reason) {
        /** The identity an expected list names: everything but the run, which numbers evaluations of one JVM. */
        public String stable() {
            return contract + " | " + test + " | " + call + " | " + reason;
        }

        @Override
        public String toString() {
            return stable() + " | run " + run;
        }
    }

    private final List<Skip> skips = Collections.synchronizedList(new ArrayList<>());

    /** Records one occurrence (every one, never merged with an equal one). */
    public void add(Skip skip) {
        skips.add(skip);
    }

    /** The occurrences, in the order recorded. */
    public List<Skip> all() {
        synchronized (skips) {
            return List.copyOf(skips);
        }
    }

    public int size() {
        return skips.size();
    }

    /**
     * The gate's problems: each occurrence not on {@code expected} (by {@link Skip#stable()}, counted: an expected entry
     * covers one occurrence), and each expected entry no occurrence matched (a stale entry). Empty when the occurrences are
     * exactly the expected list.
     */
    public static List<String> problems(List<Skip> seen, List<String> expected) {
        var left = new ArrayList<>(expected);
        var problems = new ArrayList<String>();
        for (Skip s : seen) {
            if (!left.remove(s.stable())) problems.add("a context the retargeting refuses, not on the expected list: " + s);
        }
        for (String e : left) problems.add("an expected untranslated context that did not occur: " + e);
        return problems;
    }
}
