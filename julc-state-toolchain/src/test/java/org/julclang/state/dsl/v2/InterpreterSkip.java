package org.julclang.state.dsl.v2;

import java.util.List;
import java.util.function.Predicate;

/**
 * TEST ONLY (#245 V502): julc-state-toolchain's access to the reference interpreter's skip hook, which is private to the
 * interpreter and reached through its package-private {@code Interpreter.skipping}. FourWay uses it only to compute a
 * refused call's would-be outcome on the Aiken leg (ADR-0026 D10's documented opt-ins); no main source can reach it.
 */
public final class InterpreterSkip {
    private InterpreterSkip() {}

    /** {@code interp.transition(...)} with the checks {@code skip} takes passing. */
    public static Interpreter.Outcome transition(Interpreter interp, Predicate<String> skip, String method, Interpreter.Rec state,
                                                 List<Object> args, Interpreter.Tx t) {
        return Interpreter.skipping(skip, () -> interp.transition(method, state, args, t));
    }
}
