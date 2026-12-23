package org.julclang.state.testkit;

import org.junit.jupiter.api.Test;

import java.util.concurrent.CompletableFuture;

import static org.junit.jupiter.api.Assertions.*;

/**
 * #234 r17 C207: a verdict assertion counts as issued only as the exact instance a verdict check created on this thread
 * since its test started; a mutation run's parallel threads keep their own registries.
 */
class VerdictAssertionTest {

    @Test
    void issued_isTheExactInstance_sinceThisThreadsTestStarted_andPerThread() throws Exception {
        StateHarness.VerdictAssertion.startTest();
        var a = StateHarness.verdictFailure("a", new long[]{1});
        assertTrue(StateHarness.VerdictAssertion.issued(a));
        assertFalse(StateHarness.VerdictAssertion.issued(new AssertionError("another throwable")));
        // Another thread's test boundary (a parallel mutant run) forgets nothing of this thread's.
        var other = CompletableFuture.supplyAsync(() -> {
            StateHarness.VerdictAssertion.startTest();
            var b = StateHarness.verdictFailure("b", new long[]{2});
            return StateHarness.VerdictAssertion.issued(b) && !StateHarness.VerdictAssertion.issued(a);
        }).get();
        assertTrue(other, "the other thread sees its own instance, never this thread's");
        assertTrue(StateHarness.VerdictAssertion.issued(a), "still issued on this thread");
        // This thread's next test forgets it.
        StateHarness.VerdictAssertion.startTest();
        assertFalse(StateHarness.VerdictAssertion.issued(a), "an instance from an earlier test");
    }
}
