package org.julclang.state.api;

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * Selects an existing {@link Invariant} for {@code joust verify}. The method must take just
 * the contract state and return a primitive boolean in a single pure return expression.
 * This annotation preserves the existing validator check.
 */
@Retention(RetentionPolicy.SOURCE)
@Target(ElementType.METHOD)
public @interface VerifyInvariant {
}
