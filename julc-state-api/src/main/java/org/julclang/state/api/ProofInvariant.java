package org.julclang.state.api;

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * Declares a proof-only invariant for {@code joust verify}. Use a static boolean method whose
 * single argument is the contract state and whose body is one pure return expression.
 * The validator does not enforce this method. Use {@link Invariant} for runtime enforcement.
 */
@Retention(RetentionPolicy.SOURCE)
@Target(ElementType.METHOD)
public @interface ProofInvariant {
}
