package org.julclang.state.aiken;

import java.nio.file.Path;
import java.util.TreeMap;

/**
 * One Aiken build of a JOUST contract (ADR-0026 D5, D6): assemble the project, check its stdlib, run the pinned compiler
 * ({@code aiken build -D -t <level>}), read the blueprint, and produce the script hand-off and the build record.
 * <p>
 * The project directory is kept whatever happens, so that a failure can be inspected and re-run by hand (JSC1404).
 */
public final class AikenBuild {
    private AikenBuild() {}

    /**
     * What a build produced.
     *
     * @param projectDir the project directory (kept)
     * @param blueprint  its {@code plutus.json}
     * @param validator  the contract's validator in it
     * @param handOff    the hand-off file ({@code META-INF/plutus/…plutus.json})
     * @param record     the build record ({@code META-INF/joust/onchain/<pkg>.<Name>.json})
     * @param snapshot   the blueprint as read once: its bytes, their SHA-256, and {@code blueprint} parsed from them
     */
    public record Result(Path projectDir, Blueprint blueprint, Blueprint.Validator validator, ScriptHandOff handOff,
                         BuildRecord record, BlueprintSnapshot snapshot) {}

    /**
     * Writes {@code project} into {@code dir} (absent or empty) and builds it.
     *
     * @param compiler       the pinned compiler ({@link AikenCompiler#locate})
     * @param project        the assembled project
     * @param dir            where to write it
     * @param validator      the validator's blueprint name, {@code <module>.<validator>} ({@code counter2.counter2})
     * @param validatorClass the binary name of the holder class the hand-off belongs to
     * @param level          the trace level ({@code compact} for every JOUST build, see {@link AikenCompiler.TraceLevel})
     */
    public static Result build(AikenCompiler compiler, AikenProject project, Path dir, String validator, String validatorClass,
                               AikenCompiler.TraceLevel level) {
        project.writeTo(dir);
        return compile(compiler, dir, validator, validatorClass, level);
    }

    /** Builds a project already written to {@code dir} (by {@link AikenProject#writeTo}); see {@link #build}. */
    public static Result compile(AikenCompiler compiler, Path dir, String validator, String validatorClass,
                                 AikenCompiler.TraceLevel level) {
        AikenProject.checkStdlib(dir);
        String support = supportTreeHash(dir);
        BlueprintSnapshot snapshot = compiler.buildSnapshot(dir, level);
        Blueprint blueprint = snapshot.blueprint();
        String wrote = blueprint.compilerVersion();
        if (wrote == null || !wrote.equals(compiler.version())) {
            throw new AikenException(AikenException.COMPILER, "the blueprint in " + dir + " was written by Aiken " + wrote + ", not by "
                    + compiler.version() + " (" + compiler.binary() + ")");
        }
        if (!AikenPins.PLUTUS.equals(plutusVersion(blueprint))) {
            throw new AikenException(AikenException.BUILD, "the blueprint in " + dir + " is for Plutus " + plutusVersion(blueprint)
                    + ", not " + AikenPins.PLUTUS);
        }
        // What is recorded is what was checked: the stdlib and the support library again, after the compiler ran.
        AikenProject.checkStdlib(dir);
        if (!supportTreeHash(dir).equals(support)) {
            throw new AikenException(AikenException.BUILD, "the support library in " + dir + " changed during the build");
        }
        Blueprint.Validator v;
        ScriptHandOff handOff;
        try {
            v = blueprint.validator(validator);
            handOff = ScriptHandOff.of(validatorClass, v);
        } catch (IllegalArgumentException e) {
            throw new AikenException(AikenException.BUILD, "the blueprint in " + dir + ": " + e.getMessage(), e);
        }
        var record = new BuildRecord(compiler.version(), compiler.sha256(), AikenPins.STDLIB_VERSION, AikenPins.STDLIB_TREE_HASH,
                AikenPins.joustVersion(), support, level.flag(), v.hash());
        return new Result(dir, blueprint, v, handOff, record, snapshot);
    }

    /**
     * The tree hash of the project's {@code lib/joust}, refused (JSC1404) unless it is the support library this module
     * ships: a build record pairs this JOUST version with exactly that library.
     */
    private static String supportTreeHash(Path dir) {
        var files = new TreeMap<String, byte[]>();
        try {
            AikenResources.readDir(dir.resolve("lib/joust")).forEach((p, b) -> files.put("lib/joust/" + p, b));
        } catch (IllegalArgumentException | java.io.UncheckedIOException e) {
            throw new AikenException(AikenException.BUILD, "the support library in " + dir + ": " + e.getMessage(), e);
        }
        String hash = AikenResources.treeHash(files);
        if (!hash.equals(AikenResources.supportTreeHash())) {
            throw new AikenException(AikenException.BUILD, "the support library in " + dir + " is not the one julc-state-aiken "
                    + AikenPins.joustVersion() + " ships (tree hash " + hash + ", expected " + AikenResources.supportTreeHash() + ")");
        }
        return hash;
    }

    private static String plutusVersion(Blueprint blueprint) {
        return blueprint.json().get("preamble") instanceof java.util.Map<?, ?> pre && pre.get("plutusVersion") instanceof String s ? s : null;
    }
}
