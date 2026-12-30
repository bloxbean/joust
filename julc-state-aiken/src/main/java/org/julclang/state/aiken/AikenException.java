package org.julclang.state.aiken;

/**
 * A refusal of the Aiken backend, with its diagnostic code (ADR-0026 §7; JSC1400–JSC1419 are reserved for the backend).
 * This module raises:
 * <ul>
 *   <li>{@link #COMPILER} JSC1401: the compiler is missing, not configured, or not the pinned version;</li>
 *   <li>{@link #STDLIB} JSC1403: the vendored stdlib does not match its pinned tree hash;</li>
 *   <li>{@link #BUILD} JSC1404: {@code aiken build}/{@code check}/{@code export} failed, or warned under {@code -D}. In
 *       generated code that is a JOUST bug, and the message says so.</li>
 * </ul>
 * The message starts with the code ({@code "JSC1401: …"}).
 */
public final class AikenException extends RuntimeException {
    /** The Aiken compiler is missing, not configured, or not the pinned version. */
    public static final String COMPILER = "JSC1401";
    /** The vendored stdlib does not match its pinned tree hash. */
    public static final String STDLIB = "JSC1403";
    /** An Aiken compile error or warning (with {@code -D}), or another failed run of the compiler. */
    public static final String BUILD = "JSC1404";

    private final String code;

    public AikenException(String code, String message) {
        super(code + ": " + message);
        this.code = code;
    }

    public AikenException(String code, String message, Throwable cause) {
        super(code + ": " + message, cause);
        this.code = code;
    }

    /** The diagnostic code, such as {@code JSC1401}. */
    public String code() {
        return code;
    }
}
