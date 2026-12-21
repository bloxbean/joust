package org.julclang.state.gradle;

import org.gradle.api.provider.Property;

/** {@code joust { }}: the plugin's switches. */
public abstract class JoustExtension {

    /** Add {@code cardano-client-backend-blockfrost} (Yaci Store on DevKit, or Blockfrost). Default {@code true}. */
    public abstract Property<Boolean> getBlockfrost();

    /**
     * The on-chain backend of the build's {@code .jsc} contracts (ADR-0026 D1): {@code julc} (the default) or {@code aiken}.
     * Under {@code aiken} every {@code .jsc} contract's validator is built by the pinned Aiken compiler (found through
     * {@code -Pjoust.aiken=<path>}, {@code JOUST_AIKEN}, {@code aiken} on {@code PATH}, then aikup's
     * {@code ~/.aiken/bin/aiken}); Java {@code @StateContract}s keep JuLC. Convention: {@code -Pjoust.onchain}, else
     * {@code julc}. A missing or wrong compiler fails the build (I7); nothing falls back to JuLC.
     */
    public abstract Property<String> getOnchain();
}
