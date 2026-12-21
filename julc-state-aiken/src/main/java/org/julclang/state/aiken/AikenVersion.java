package org.julclang.state.aiken;

import java.util.regex.Pattern;

/**
 * The pinned compiler's version check (ADR-0026 D5), as text: what {@code aiken --version} printed and its exit code. No
 * process and no file: the JVM's runner ({@link AikenCompiler#at}) and the npm build (which runs the compiler from
 * JavaScript and hands its output to the toolchain engine, D11 r24) both decide here, with the same words.
 */
public final class AikenVersion {
    private AikenVersion() {}

    /**
     * The whole of what {@code aiken --version} prints (stripped): the release and at most a {@code +commit} build tag.
     * Anything else (a pre-release such as {@code v1.1.23-alpha}, a fourth component, extra text) is not the pin.
     */
    private static final Pattern VERSION = Pattern.compile("aiken (v\\d+\\.\\d+\\.\\d+)(\\+[0-9A-Za-z]+)?");

    /**
     * The full version {@code aiken --version} printed, such as {@code v1.1.23+8949565}; null unless the whole output
     * (stripped) is {@code aiken v<major>.<minor>.<patch>} with at most a {@code +<commit>} tag.
     */
    public static String parse(String versionOutput) {
        var m = VERSION.matcher(versionOutput.strip());
        if (!m.matches()) return null;
        return m.group(1) + (m.group(2) == null ? "" : m.group(2));
    }

    /** {@code version} without its {@code +commit} suffix. */
    public static String release(String version) {
        int plus = version.indexOf('+');
        return plus < 0 ? version : version.substring(0, plus);
    }

    /**
     * The full version of the compiler {@code binary} (a label for messages), from its {@code --version} run: the exit code
     * and what it printed (stdout and stderr). Refuses (JSC1401) a non-zero exit and any output but the pinned release.
     */
    public static String check(String binary, int exitCode, String output) {
        String out = output.strip();
        if (exitCode != 0) {
            throw new AikenException(AikenException.COMPILER, binary + " --version exited with " + exitCode + " (\"" + out
                    + "\"). " + installHint());
        }
        String version = parse(out);
        if (version == null || !release(version).equals(AikenPins.COMPILER_VERSION)) {
            throw new AikenException(AikenException.COMPILER, binary + " reports \"" + out + "\", but JOUST runs only Aiken "
                    + AikenPins.COMPILER_VERSION + " (ADR-0026 D5: every version gives other script hashes). " + installHint());
        }
        return version;
    }

    /** How to install the pinned compiler. */
    public static String installHint() {
        return "Install Aiken " + AikenPins.COMPILER_VERSION + " with aikup (`aikup install " + AikenPins.COMPILER_VERSION
                + "`) or npm (`npm i -D " + AikenPins.COMPILER_NPM + "`: JOUST runs the binary its install script puts at"
                + " node_modules/@aiken-lang/aiken/node_modules/.bin_real/aiken, never node_modules/.bin/aiken, the launcher).";
    }
}
