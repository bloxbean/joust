package org.julclang.state.aiken;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Collections;
import java.util.HexFormat;
import java.util.Map;
import java.util.SortedMap;
import java.util.TreeMap;
import java.util.stream.Stream;

/**
 * The Aiken sources this module ships (ADR-0026 D4, D5), read from its resources by their {@code index.txt}:
 * <ul>
 *   <li>the JOUST support library, {@code META-INF/joust/aiken/support/lib/joust/*.ak}, as paths {@code lib/joust/*.ak};</li>
 *   <li>the vendored stdlib, {@code META-INF/joust/aiken/stdlib/<version>/…}, as paths from the package root
 *       ({@code aiken.toml}, {@code lib/aiken/…}), checked against {@link AikenPins#STDLIB_TREE_HASH} (JSC1403).</li>
 * </ul>
 * File maps are sorted by path and hold the exact bytes.
 */
public final class AikenResources {
    private AikenResources() {}

    /** The root of this module's resources. */
    public static final String ROOT = "META-INF/joust/aiken/";
    /** The support library's resource directory. */
    public static final String SUPPORT = ROOT + "support/";
    /** The vendored stdlib's resource directory. */
    public static final String STDLIB = ROOT + "stdlib/" + AikenPins.STDLIB_VERSION + "/";

    /** The shipped resources as read once: private, never handed out (callers get copies), with their tree hashes. */
    private record Snapshot(SortedMap<String, byte[]> files, String treeHash) {}

    private static volatile Snapshot support;
    private static volatile Snapshot stdlib;

    private static Snapshot support() {
        var s = support;
        if (s == null) {
            var files = read(SUPPORT);
            support = s = new Snapshot(files, treeHash(files));
        }
        return s;
    }

    /**
     * The support library: {@code lib/joust/<module>.ak} to its bytes. A fresh copy on every call: changing it changes
     * neither the shipped library nor {@link #supportTreeHash()}.
     */
    public static SortedMap<String, byte[]> supportLibrary() {
        return copy(support().files());
    }

    /**
     * The vendored stdlib, checked against its pinned tree hash (JSC1403): path from the package root to bytes. A fresh
     * copy on every call.
     */
    public static SortedMap<String, byte[]> stdlib() {
        var s = stdlib;
        if (s == null) {
            var files = read(STDLIB);
            checkStdlib(files);
            stdlib = s = new Snapshot(files, AikenPins.STDLIB_TREE_HASH);
        }
        return copy(s.files());
    }

    /** A deep copy of {@code files} (each byte array copied). */
    static SortedMap<String, byte[]> copy(Map<String, byte[]> files) {
        var out = new TreeMap<String, byte[]>();
        files.forEach((p, b) -> out.put(p, b.clone()));
        return out;
    }

    /** Writes the support library under {@code dir} ({@code dir/lib/joust/*.ak}). */
    public static void extractSupportLibrary(Path dir) {
        write(dir, supportLibrary());
    }

    /** Writes the checked stdlib under {@code dir} ({@code dir/aiken.toml}, {@code dir/lib/…}). */
    public static void extractStdlib(Path dir) {
        write(dir, stdlib());
    }

    /** The shipped support library's tree hash (computed once from the resources as read), recorded in the build record. */
    public static String supportTreeHash() {
        return support().treeHash();
    }

    /** Refuses (JSC1403) a stdlib whose tree hash is not the pinned one. */
    public static void checkStdlib(Map<String, byte[]> files) {
        String actual = treeHash(files);
        if (!actual.equals(AikenPins.STDLIB_TREE_HASH)) {
            throw new AikenException(AikenException.STDLIB, "the vendored " + AikenPins.STDLIB_NAME + " " + AikenPins.STDLIB_VERSION
                    + " has tree hash " + actual + ", not the pinned " + AikenPins.STDLIB_TREE_HASH
                    + ": the julc-state-aiken jar is damaged or was modified; rebuild it, or re-vendor with scripts/vendor-aiken-stdlib.sh");
        }
    }

    /**
     * The tree hash of {@code files}: SHA-256 over the lines {@code "<path>\t<sha256 hex of the file>\n"} in path order
     * (as {@code scripts/vendor-aiken-stdlib.sh} computes it).
     */
    public static String treeHash(Map<String, byte[]> files) {
        var sorted = new TreeMap<>(files);
        MessageDigest all = sha256();
        for (var e : sorted.entrySet()) {
            String line = e.getKey() + "\t" + HexFormat.of().formatHex(sha256().digest(e.getValue())) + "\n";
            all.update(line.getBytes(StandardCharsets.UTF_8));
        }
        return HexFormat.of().formatHex(all.digest());
    }

    /** The tree hash of every regular file under {@code dir}. */
    public static String treeHash(Path dir) {
        return treeHash(readDir(dir));
    }

    /**
     * Every regular file under {@code dir}, by its path relative to {@code dir} with {@code /} separators. Refuses
     * ({@link IllegalArgumentException}) a symbolic link anywhere in the tree, {@code dir} itself included, and anything
     * that is neither a regular file nor a directory: what is hashed is exactly what the compiler reads, never a link's
     * target outside the tree (the vendoring script and the resource bundling refuse links too).
     */
    public static SortedMap<String, byte[]> readDir(Path dir) {
        var out = new TreeMap<String, byte[]>();
        if (Files.isSymbolicLink(dir)) throw new IllegalArgumentException("a symbolic link: " + dir);
        try (Stream<Path> s = Files.walk(dir)) {
            for (Path f : (Iterable<Path>) s::iterator) {
                if (Files.isSymbolicLink(f)) throw new IllegalArgumentException("a symbolic link: " + f);
                if (Files.isDirectory(f, LinkOption.NOFOLLOW_LINKS)) continue;
                if (!Files.isRegularFile(f, LinkOption.NOFOLLOW_LINKS)) throw new IllegalArgumentException("not a regular file: " + f);
                out.put(dir.relativize(f).toString().replace(f.getFileSystem().getSeparator(), "/"), Files.readAllBytes(f));
            }
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        return out;
    }

    /** Writes {@code files} under {@code dir}, creating directories. */
    public static void write(Path dir, Map<String, byte[]> files) {
        try {
            for (var e : files.entrySet()) {
                Path f = dir.resolve(e.getKey()).normalize();
                if (!f.startsWith(dir.normalize())) throw new IllegalArgumentException("path escapes the directory: " + e.getKey());
                Files.createDirectories(f.getParent());
                Files.write(f, e.getValue());
            }
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    /** SHA-256 of {@code bytes}, as lower-case hex. */
    public static String sha256Hex(byte[] bytes) {
        return HexFormat.of().formatHex(sha256().digest(bytes));
    }

    static MessageDigest sha256() {
        try {
            return MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    private static SortedMap<String, byte[]> read(String base) {
        ClassLoader loader = AikenResources.class.getClassLoader();
        byte[] index = resource(loader, base + "index.txt");
        var out = new TreeMap<String, byte[]>();
        for (String line : new String(index, StandardCharsets.UTF_8).split("\n")) {
            String p = line.strip();
            if (p.isEmpty()) continue;
            out.put(p, resource(loader, base + p));
        }
        return Collections.unmodifiableSortedMap(out);
    }

    private static byte[] resource(ClassLoader loader, String name) {
        var url = loader.getResource(name);
        if (url == null) throw new IllegalStateException("missing resource " + name + ": julc-state-aiken is not built or is damaged");
        try {
            var connection = url.openConnection();
            // A long-lived Gradle daemon may hold a stale cached JarFile for a rebuilt jar (CLAUDE.md): read afresh.
            connection.setUseCaches(false);
            try (InputStream in = connection.getInputStream()) {
                return in.readAllBytes();
            }
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
