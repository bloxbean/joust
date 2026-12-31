package org.julclang.state.api;

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * Declares a proof-only postcondition for {@code joust verify}. The static boolean method takes
 * the input state, the action's declared user arguments in order and the returned state.
 * Its body must be one pure return expression. The validator does not enforce this method.
 */
@Retention(RetentionPolicy.SOURCE)
@Target(ElementType.METHOD)
public @interface Ensures {
    /** The name of the direct {@link Action} method to verify. */
    String action();
}
