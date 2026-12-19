package org.julclang.state.aiken;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.util.Properties;

/**
 * The versions an Aiken build is pinned to (ADR-0026 D5). Moving any of them moves every Aiken-backed script hash: it is
 * a deliberate JOUST change, recorded in the release notes and the fixtures.
 */
public final class AikenPins {
    private AikenPins() {}

    /** The only compiler version JOUST runs, as {@code aiken --version} prints it (without the {@code +commit}). */
    public static final String COMPILER_VERSION = "v1.1.23";

    /** The npm package that installs the pinned compiler (ADR-0026 D11, F12). */
    public static final String COMPILER_NPM = "@aiken-lang/aiken@1.1.23";

    /** The stdlib package name, as {@code aiken.toml} and {@code aiken.lock} write it. */
    public static final String STDLIB_NAME = "aiken-lang/stdlib";

    /** The vendored stdlib's tag. */
    public static final String STDLIB_VERSION = "v3.0.0";

    /** The commit the stdlib tag pointed to when it was vendored (scripts/vendor-aiken-stdlib.sh). */
    public static final String STDLIB_COMMIT = "95e58c6c400eaf38ed213728c92f8e545e49967e";

    /**
     * The vendored stdlib's tree hash: SHA-256 over the lines {@code "<path>\t<sha256 of the file>\n"}, sorted by path
     * ({@link AikenResources#treeHash}). Checked before every build (JSC1403).
     */
    public static final String STDLIB_TREE_HASH = "605a75e3cf24fcebb498a00b9d081209ab9bd52ac102f444be3350fdc2d0c26f";

    /** The Plutus version every generated project targets. */
    public static final String PLUTUS = "v3";

    private static volatile String joustVersion;

    /** This build's effective JOUST version (commit-qualified for snapshots), which versions the support library. */
    public static String joustVersion() {
        String v = joustVersion;
        if (v == null) {
            var p = new Properties();
            try (InputStream in = AikenPins.class.getClassLoader().getResourceAsStream(AikenResources.ROOT + "pins.properties")) {
                if (in == null) throw new IllegalStateException("no " + AikenResources.ROOT + "pins.properties: julc-state-aiken is not built");
                p.load(in);
            } catch (IOException e) {
                throw new UncheckedIOException(e);
            }
            v = p.getProperty("joustVersion");
            joustVersion = v;
        }
        return v;
    }
}
