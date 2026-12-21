package org.julclang.state.toolchain;

import org.julclang.state.aiken.AikenException;
import org.julclang.state.aiken.AikenVersion;
import org.julclang.state.processor.AikenContracts;

import java.util.HashMap;
import java.util.Map;
import java.util.SortedMap;

/**
 * The Aiken backend's two phases for a caller that runs the pinned compiler itself (ADR-0026 D11 r24): the npm build,
 * whose Node-only toolchain engine ({@code JoustToolchainAikenWasm}) exposes these as {@code joust.aikenPhaseOne} and
 * {@code joust.aikenAttach}. Phase one ({@link #phaseOne}) is {@link AikenToolchain}'s, its {@link AikenToolchain.Built}
 * kept here behind a single-use handle, so the caller holds only the handle and the project's files; the caller writes the
 * files, runs the compiler, reads the files and the blueprint back and calls {@link #attach} with the handle, which checks
 * what it reports as the JVM checks its own run ({@link AikenContracts#compiled}, the shared
 * {@link org.julclang.state.aiken.ProjectChecks}) and attaches the scripts ({@link AikenToolchain#attachScripts}: the
 * static wire check, the final descriptions with their script hash, the manifests).
 * <p>
 * No process runs here and no file is read: the image that holds this class has no process (its
 * {@code -H:AbortOnTypeReachable} list) and the base engine has no Aiken class at all (Q5).
 */
public final class AikenEngine {

    /** Phase one's result, the handle of its {@link AikenToolchain.Built} (null when there is nothing to compile), and the project's files. */
    public record PhaseOne(Toolchain.Result result, String handle, String traceLevel, SortedMap<String, byte[]> projectFiles) {}

    /**
     * What the caller's compiler run reports: the project directory's label ({@code where}, for messages); the project's
     * files before and after the compiler ran (by path in the project); the blueprint's bytes as read once after the
     * build; {@code aiken --version}'s exit code and output; and the SHA-256 of the binary that ran.
     */
    public record Run(String where, Map<String, byte[]> before, Map<String, byte[]> after, byte[] blueprint, int versionExit,
                      String versionOutput, String binary, String compilerSha256) {}

    private final Map<String, AikenToolchain.Built> handles = new HashMap<>();
    /** #254 C149: handles are opaque (128 random bits), so one cannot be guessed or carried from another engine. */
    private final java.security.SecureRandom random = new java.security.SecureRandom();

    /**
     * Phase one over {@code files} ({@link AikenToolchain#buildForNpm}: the npm build checks the committed ABI manifests
     * itself); a build that prepared a contract for Aiken gets a handle and its project's files.
     */
    public synchronized PhaseOne phaseOne(Map<String, String> files, Map<String, String> options, Map<String, String> javaLibrarySources,
                                          Map<String, String> packages) {
        AikenToolchain.Built built = AikenToolchain.buildForNpm(files, options, javaLibrarySources, packages);
        if (!built.ok() || built.pending().isEmpty() || built.project() == null) {
            return new PhaseOne(built.result(), null, built.traceLevel().flag(), new java.util.TreeMap<>());
        }
        String handle;
        do {
            byte[] id = new byte[16];
            random.nextBytes(id);
            handle = "aiken-" + java.util.HexFormat.of().formatHex(id);
        } while (handles.containsKey(handle));
        handles.put(handle, built);
        return new PhaseOne(built.result(), handle, built.traceLevel().flag(), built.project().files());
    }

    /**
     * Phase two for the build behind {@code handle} (which this call consumes: a handle attaches once). An unknown handle,
     * a compiler that is not the pin (JSC1401), and any check the JVM's own build would fail (JSC1403, JSC1404) refuse the
     * build with nothing attached.
     */
    public synchronized AikenToolchain.Attached attach(String handle, Run run) {
        return attach(handle, () -> run);
    }

    /**
     * {@link #attach(String, Run)} with the report decoded only after the handle is consumed (#254 C149): a report that
     * cannot be decoded ({@code report} throws) refuses the build (JSC1404), and the handle is spent like any other.
     */
    public synchronized AikenToolchain.Attached attach(String handle, java.util.function.Supplier<Run> report) {
        AikenToolchain.Built built = handle == null ? null : handles.remove(handle);
        if (built == null) {
            return new AikenToolchain.Attached(new Toolchain.Result(false, java.util.List.of(), java.util.List.of(),
                    java.util.List.of(new Toolchain.Diagnostic(Toolchain.Severity.ERROR, AikenException.BUILD + ": no phase one is waiting"
                            + " under the handle " + handle + " (each attaches once)", null, -1, -1, "aiken", AikenException.BUILD)),
                    java.util.List.of(), java.util.List.of()));
        }
        AikenToolchain.Compiled compiled;
        Run run;
        try {
            run = report.get();
        } catch (RuntimeException e) {
            return AikenToolchain.refused(built, new AikenException(AikenException.BUILD, "the Aiken build's report cannot be read: " + e, e));
        }
        try {
            String version = AikenVersion.check(run.binary(), run.versionExit(), run.versionOutput() == null ? "" : run.versionOutput());
            compiled = AikenToolchain.compiled(built, new AikenContracts.CompilerRun(run.where(), run.before(), run.after(),
                    run.blueprint(), version, run.compilerSha256()));
        } catch (AikenException e) {
            return AikenToolchain.refused(built, e);
        } catch (RuntimeException e) {
            return AikenToolchain.refused(built, new AikenException(AikenException.BUILD, "the Aiken build's report cannot be checked: " + e, e));
        }
        return AikenToolchain.attachScripts(built, compiled);
    }

    /** Forgets the build behind {@code handle} without attaching anything (the caller's compile failed before it could report). */
    public synchronized void discard(String handle) {
        if (handle != null) handles.remove(handle);
    }

    /** How many phase ones wait for their attachment (tests). */
    synchronized int waiting() {
        return handles.size();
    }
}
