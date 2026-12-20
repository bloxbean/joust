package org.julclang.state.aiken;

import java.nio.charset.StandardCharsets;

/**
 * A blueprint ({@code plutus.json}) as the compiler wrote it, read once (review C31 on #242): its bytes, their SHA-256
 * and the blueprint parsed from those same bytes. Immutable: the bytes are copied in and out. Made by
 * {@link AikenCompiler#buildSnapshot} and {@link #of}.
 */
public final class BlueprintSnapshot {
    private final byte[] bytes;
    private final String sha256;
    private final Blueprint blueprint;

    private BlueprintSnapshot(byte[] bytes, Blueprint blueprint) {
        this.bytes = bytes;
        this.sha256 = AikenResources.sha256Hex(bytes);
        this.blueprint = blueprint;
    }

    /** The snapshot of {@code bytes} (copied), parsed; an {@link IllegalArgumentException} when they are not a blueprint. */
    public static BlueprintSnapshot of(byte[] bytes) {
        byte[] own = bytes.clone();
        return new BlueprintSnapshot(own, Blueprint.parse(new String(own, StandardCharsets.UTF_8)));
    }

    /** The bytes (a copy). */
    public byte[] bytes() {
        return bytes.clone();
    }

    /** The SHA-256 of the bytes, lower-case hex. */
    public String sha256() {
        return sha256;
    }

    /** The blueprint parsed from the bytes. */
    public Blueprint blueprint() {
        return blueprint;
    }
}
