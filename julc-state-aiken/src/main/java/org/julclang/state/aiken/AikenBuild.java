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
     */
    public record Result(Path projectDir, Blueprint blueprint, Blueprint.Validator validator, ScriptHandOff handOff,
                         BuildRecord record) {}

    /**
     * Writes {@code project} into {@code dir} (absent or empty) and builds it.
     *
     * @param compiler       the pinned compiler ({@link AikenCompiler#locate})
     * @param project        the assembled project
     * @param dir            where to write it
     * @param validator      the validator's blueprint name, {@code <module>.<validator>} ({@code counter2.counter2})
     * @param validatorClass the binary name of the holder class the hand-off belongs to
     * @param level          the trace level ({@code silent} to deploy)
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
        Blueprint blueprint = compiler.build(dir, level);
        String wrote = blueprint.compilerVersion();
        if (wrote != null && !wrote.equals(compiler.version())) {
            throw new AikenException(AikenException.COMPILER, "the blueprint in " + dir + " was written by Aiken " + wrote + ", not by "
                    + compiler.version() + " (" + compiler.binary() + ")");
        }
        Blueprint.Validator v = blueprint.validator(validator);
        ScriptHandOff handOff = ScriptHandOff.of(validatorClass, v);
        var support = new TreeMap<>(AikenResources.readDir(dir.resolve("lib/joust")));
        var supportFiles = new TreeMap<String, byte[]>();
        support.forEach((p, b) -> supportFiles.put("lib/joust/" + p, b));
        var record = new BuildRecord(compiler.version(), compiler.sha256(), AikenPins.STDLIB_VERSION,
                AikenResources.treeHash(dir.resolve(AikenProject.STDLIB_DIR)), AikenPins.joustVersion(),
                AikenResources.treeHash(supportFiles), level.flag(), v.hash());
        return new Result(dir, blueprint, v, handOff, record);
    }
}
