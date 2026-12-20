package org.julclang.state.api;

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * ADR-0026 D3a (r9): the contract was lowered for another on-chain backend, and this is the SHA-256 of its binding file.
 * julc-state-dsl writes it on the contract class it generates for the Aiken backend:
 * {@code @OnchainBinding(backend = "aiken", sha256 = "<64 lower-case hex>")}. Nothing else selects that backend: the
 * processor reads this annotation through javac's model (never the Javadoc), builds the contract's Aiken validator
 * from the binding file whose bytes have this SHA-256, and refuses (JSC1405) another backend, a digest that is not
 * exactly 64 lower-case hex characters, a repeated annotation, and every JuLC build of an annotated contract.
 * <p>
 * Source-retained: it never reaches a class file, and the scripts do not depend on it.
 */
@Retention(RetentionPolicy.SOURCE)
@Target(ElementType.TYPE)
public @interface OnchainBinding {
    /** The on-chain backend the contract was lowered for: {@code "aiken"}. */
    String backend();

    /** The SHA-256 of the contract's binding file ({@code bindings/<fqcn>.aiken.json}), 64 lower-case hex characters. */
    String sha256();
}
