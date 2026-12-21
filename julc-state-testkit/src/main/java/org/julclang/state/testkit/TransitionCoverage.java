package org.julclang.state.testkit;

import org.julclang.core.PlutusData;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Counts declared mint and spend operations evaluated by {@link StateHarness} for one contract.
 * A transition is covered if the complete harness verdict was accepted at least once. These are
 * validator evaluations, not chain confirmations. Create one recorder per suite or test.
 */
public final class TransitionCoverage {
    /** A snapshot of the number of redeemers evaluated with each outcome. */
    public record Call(String kind, String name, long accepted, long rejected) {}

    private record Redeemer(String purpose, long index) {}

    private final String validator;
    private final Map<Redeemer, Call> calls = new LinkedHashMap<>();

    private TransitionCoverage(Class<?> contract) {
        var description = Descriptions.of(contract).required("x-joust");
        String pkg = description.path("package").asText("");
        validator = (pkg.isEmpty() ? "" : pkg + ".") + description.required("validator").asText();
        for (String group : List.of("creations", "actions")) {
            for (var method : description.required(group)) {
                var redeemer = method.required("redeemer");
                String purpose = redeemer.required("purpose").asText();
                if (!Set.of("spend", "mint").contains(purpose)) continue;
                long index = redeemer.required("index").asLong(-1);
                var call = new Call(method.required("kind").asText(), method.required("name").asText(), 0, 0);
                if (index < 0 || calls.putIfAbsent(new Redeemer(purpose, index), call) != null) {
                    throw new IllegalArgumentException("Ambiguous or invalid redeemer for " + call.name());
                }
            }
        }
    }

    /** Read the contract's generated description. Views and non-spending purposes are excluded. */
    public static TransitionCoverage of(Class<?> contract) {
        return new TransitionCoverage(contract);
    }

    void checkValidator(Class<?> actual) {
        if (actual == null || !actual.getName().equals(validator)) {
            throw new IllegalArgumentException("Coverage requires " + validator);
        }
    }

    synchronized void observe(String purpose, PlutusData data, boolean accepted) {
        // No declared transition has a tag outside an int (#234 r13 C194: tag() would refuse it with an exception).
        if (!(data instanceof PlutusData.ConstrData c) || c.constructorTag().bitLength() > 31) return;
        // A destroy's accompanying burn is not a second declared transition.
        calls.computeIfPresent(new Redeemer(purpose, c.tag()), (key, call) ->
                new Call(call.kind(), call.name(), call.accepted() + (accepted ? 1 : 0), call.rejected() + (accepted ? 0 : 1)));
    }

    /** Counts in declaration order, including every untouched transition. */
    public synchronized List<Call> calls() {
        return List.copyOf(calls.values());
    }

    /** Fail if fewer than the requested percentage of transitions have an accepted evaluation. */
    public void assertMinimum(int percent) {
        if (percent < 0 || percent > 100) throw new IllegalArgumentException("Expected a percentage from 0 to 100");
        var snapshot = calls();
        var missing = snapshot.stream().filter(c -> c.accepted() == 0).map(c -> c.kind() + ":" + c.name()).toList();
        int covered = snapshot.size() - missing.size();
        if (100L * covered < (long) percent * snapshot.size() || (snapshot.isEmpty() && percent > 0)) {
            throw new AssertionError(covered + "/" + snapshot.size() + " transitions covered, expected at least "
                    + percent + "%. Missing " + missing);
        }
    }
}
