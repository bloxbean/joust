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

    /**
     * Builds a project already written to {@code dir} (by {@link AikenProject#writeTo}); see {@link #build}. The checks are
     * {@link ProjectChecks}' (the npm build's too, ADR-0026 D11 r24), on the files read from {@code dir} before and after the
     * compiler runs.
     */
    public static Result compile(AikenCompiler compiler, Path dir, String validator, String validatorClass,
                                 AikenCompiler.TraceLevel level) {
        String where = dir.toString();
        String support = ProjectChecks.before(where, checkedTree(dir));
        BlueprintSnapshot snapshot = compiler.buildSnapshot(dir, level);
        ProjectChecks.Checked c = ProjectChecks.after(where, checkedTree(dir), support, snapshot, compiler.version(), compiler.sha256(),
                validator, validatorClass, level, compiler.binary().toString());
        return new Result(dir, c.blueprint(), c.validator(), c.handOff(), c.record(), c.snapshot());
    }

    /**
     * The files of {@code dir} the checks read: the stdlib (refused, JSC1403, when its directory is missing or holds a
     * symbolic link) and the support library (JSC1404 when it cannot be read).
     */
    private static TreeMap<String, byte[]> checkedTree(Path dir) {
        var tree = new TreeMap<String, byte[]>();
        Path std = dir.resolve(AikenProject.STDLIB_DIR);
        if (!java.nio.file.Files.isDirectory(std)) {
            throw new AikenException(AikenException.STDLIB, "no vendored stdlib in " + std);
        }
        try {
            AikenResources.readDir(std).forEach((p, b) -> tree.put(AikenProject.STDLIB_DIR + p, b));
        } catch (IllegalArgumentException e) {
            throw new AikenException(AikenException.STDLIB, "the stdlib in " + std + ": " + e.getMessage());
        }
        // The stdlib first (JSC1403), as before the shared checks: a wrong stdlib is named even when lib/joust is unreadable.
        ProjectChecks.checkStdlib(dir.toString(), ProjectChecks.stdlib(tree));
        try {
            AikenResources.readDir(dir.resolve("lib/joust")).forEach((p, b) -> tree.put("lib/joust/" + p, b));
        } catch (IllegalArgumentException | java.io.UncheckedIOException e) {
            throw new AikenException(AikenException.BUILD, "the support library in " + dir + ": " + e.getMessage(), e);
        }
        return tree;
    }
}
