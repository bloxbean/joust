package org.julclang.state.aiken;

import java.util.Map;
import java.util.SortedMap;
import java.util.TreeMap;

/**
 * The checks of one Aiken build of a JOUST project (ADR-0026 D5, D6), on the project's files as bytes: no process, no
 * directory. {@link AikenBuild#compile} (the JVM: the processor and the toolchain's JVM caller) reads the project
 * directory into a file map before and after it runs the compiler and calls these; the npm build (D11 r24) runs the
 * compiler from JavaScript, reads the same files back and hands them to the toolchain engine, which calls these too. So
 * both paths refuse the same builds, with the same codes and words.
 * <p>
 * A project tree is a map from paths relative to the project directory ({@code /}-separated) to bytes; the checks read
 * the stdlib under {@link AikenProject#STDLIB_DIR} and the support library under {@code lib/joust/}, and ignore the
 * rest.
 */
public final class ProjectChecks {
    private ProjectChecks() {}

    /**
     * What a checked build produced.
     *
     * @param blueprint the blueprint parsed from {@code snapshot}
     * @param validator the contract's validator in it
     * @param handOff   the hand-off file ({@code META-INF/plutus/…plutus.json})
     * @param record    the build record ({@code META-INF/joust/onchain/<pkg>.<Name>.json})
     * @param snapshot  the blueprint as read once: its bytes, their SHA-256, and {@code blueprint} parsed from them
     */
    public record Checked(Blueprint blueprint, Blueprint.Validator validator, ScriptHandOff handOff, BuildRecord record,
                          BlueprintSnapshot snapshot) {}

    /**
     * Before the compiler runs, on the project as it is then: the stdlib is the pinned one (JSC1403) and the support
     * library is the one this module ships (JSC1404). Returns the support library's tree hash, which {@link #after}
     * requires again. {@code where} names the project in messages.
     */
    public static String before(String where, Map<String, byte[]> tree) {
        checkStdlib(where, stdlib(tree));
        return supportTreeHash(where, support(tree));
    }

    /**
     * After the compiler ran, on the project as it is now and the blueprint it wrote ({@code snapshot}, read once): the
     * blueprint was written by {@code compilerVersion} (the version the pinned compiler reported) for the pinned Plutus
     * version; the stdlib and the support library are still the ones checked before ({@code supportBefore}); the
     * blueprint has the validator {@code validator} ({@code <module>.<name>}), whose hand-off belongs to
     * {@code validatorClass}. Returns the hand-off and the build record (with {@code compilerSha256}, the binary's digest,
     * and {@code level}).
     */
    public static Checked after(String where, Map<String, byte[]> tree, String supportBefore, BlueprintSnapshot snapshot,
                                String compilerVersion, String compilerSha256, String validator, String validatorClass,
                                AikenCompiler.TraceLevel level) {
        return after(where, tree, supportBefore, snapshot, compilerVersion, compilerSha256, validator, validatorClass, level, null);
    }

    /**
     * {@link #after} naming the compiler's binary ({@code binary}, null: none) in the refusal of a blueprint another
     * version wrote, as the JVM build has always named it.
     */
    public static Checked after(String where, Map<String, byte[]> tree, String supportBefore, BlueprintSnapshot snapshot,
                                String compilerVersion, String compilerSha256, String validator, String validatorClass,
                                AikenCompiler.TraceLevel level, String binary) {
        Blueprint blueprint = snapshot.blueprint();
        String wrote = blueprint.compilerVersion();
        if (wrote == null || !wrote.equals(compilerVersion)) {
            throw new AikenException(AikenException.COMPILER, "the blueprint in " + where + " was written by Aiken " + wrote + ", not by "
                    + compilerVersion + (binary == null ? "" : " (" + binary + ")"));
        }
        // #254 V705: the binary's digest goes into the build record as given: it is one.
        if (compilerSha256 == null || !compilerSha256.matches("[0-9a-f]{64}")) {
            throw new AikenException(AikenException.BUILD, "the compiler's SHA-256 is not 64 lower-case hex digits: " + compilerSha256);
        }
        if (!AikenPins.PLUTUS.equals(plutusVersion(blueprint))) {
            throw new AikenException(AikenException.BUILD, "the blueprint in " + where + " is for Plutus " + plutusVersion(blueprint)
                    + ", not " + AikenPins.PLUTUS);
        }
        // What is recorded is what was checked: the stdlib and the support library again, after the compiler ran.
        checkStdlib(where, stdlib(tree));
        if (!supportTreeHash(where, support(tree)).equals(supportBefore)) {
            throw new AikenException(AikenException.BUILD, "the support library in " + where + " changed during the build");
        }
        Blueprint.Validator v;
        ScriptHandOff handOff;
        try {
            v = blueprint.validator(validator);
            handOff = ScriptHandOff.of(validatorClass, v);
        } catch (IllegalArgumentException e) {
            throw new AikenException(AikenException.BUILD, "the blueprint in " + where + ": " + e.getMessage(), e);
        }
        var record = new BuildRecord(compilerVersion, compilerSha256, AikenPins.STDLIB_VERSION, AikenPins.STDLIB_TREE_HASH,
                AikenPins.joustVersion(), supportBefore, level.flag(), v.hash());
        return new Checked(blueprint, v, handOff, record, snapshot);
    }

    /** The stdlib's files in {@code tree}, by their paths inside the stdlib. */
    public static SortedMap<String, byte[]> stdlib(Map<String, byte[]> tree) {
        var out = new TreeMap<String, byte[]>();
        tree.forEach((p, b) -> {
            if (p.startsWith(AikenProject.STDLIB_DIR)) out.put(p.substring(AikenProject.STDLIB_DIR.length()), b);
        });
        return out;
    }

    /** The support library's files in {@code tree}, by their project paths ({@code lib/joust/…}). */
    public static SortedMap<String, byte[]> support(Map<String, byte[]> tree) {
        var out = new TreeMap<String, byte[]>();
        tree.forEach((p, b) -> {
            if (p.startsWith("lib/joust/")) out.put(p, b);
        });
        return out;
    }

    /** Refuses (JSC1403) a stdlib whose tree hash is not the pinned one, or no stdlib at all. */
    static void checkStdlib(String where, Map<String, byte[]> stdlib) {
        String dir = where + "/" + AikenProject.STDLIB_DIR.substring(0, AikenProject.STDLIB_DIR.length() - 1);
        if (stdlib.isEmpty()) throw new AikenException(AikenException.STDLIB, "no vendored stdlib in " + dir);
        try {
            AikenResources.checkStdlib(stdlib);
        } catch (AikenException e) {
            throw new AikenException(AikenException.STDLIB, "the stdlib in " + dir + ": " + e.getMessage().substring(e.code().length() + 2));
        }
    }

    /**
     * The tree hash of the support library's files, refused (JSC1404) unless it is the support library this module ships: a
     * build record pairs this JOUST version with exactly that library.
     */
    static String supportTreeHash(String where, Map<String, byte[]> support) {
        String hash = AikenResources.treeHash(support);
        if (!hash.equals(AikenResources.supportTreeHash())) {
            throw new AikenException(AikenException.BUILD, "the support library in " + where + " is not the one julc-state-aiken "
                    + AikenPins.joustVersion() + " ships (tree hash " + hash + ", expected " + AikenResources.supportTreeHash() + ")");
        }
        return hash;
    }

    private static String plutusVersion(Blueprint blueprint) {
        return blueprint.json().get("preamble") instanceof Map<?, ?> pre && pre.get("plutusVersion") instanceof String s ? s : null;
    }
}
