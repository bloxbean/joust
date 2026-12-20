package org.julclang.state.aiken;

import java.io.File;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.regex.Pattern;

/**
 * The pinned Aiken compiler (ADR-0026 D5): found, version-checked and run offline, with warnings denied.
 * <ul>
 *   <li><b>Found</b> as the explicit path the build gives ({@code -Pjoust.aiken=<path>}), else the {@code JOUST_AIKEN}
 *       environment variable, else {@code aiken} on {@code PATH}; none is JSC1401.</li>
 *   <li><b>Checked:</b> {@code aiken --version} must report {@link AikenPins#COMPILER_VERSION}; another version is JSC1401,
 *       with the install instructions. The SHA-256 of the binary is computed for the build record (digests are not
 *       pinned, ADR-0026 §2).</li>
 *   <li><b>Run</b> with every proxy variable pointed at a closed port ({@code http://127.0.0.1:9}), so that a fetch the
 *       build should never make fails instead of succeeding silently, and with {@code -D} on {@code build} and
 *       {@code check}. The compiler prints diagnostics only to a terminal (F16): on a failure the command is re-run
 *       under a pseudo-terminal ({@code script}, on macOS and Linux) to capture them; elsewhere the JSC1404 message
 *       names the kept project directory and the command to re-run in a terminal.</li>
 * </ul>
 */
public final class AikenCompiler {

    /**
     * Aiken's trace levels. Every JOUST build uses {@code compact} (#230 review round 4, D7): it keeps the {@code fail @"key"}
     * messages (a transition's {@code require} keys, which JuLC keeps in every build) and traces nothing for a failing
     * {@code expect}; the default build's generated validator calls no {@code debug.check}, the traced one
     * ({@code -Pjoust.traces}) names each failing check, as JuLC's two builds do. {@code silent} drops the keys too, so
     * a refusal would name nothing where JuLC names its key; it is kept for tests of the runner.
     */
    public enum TraceLevel {
        SILENT, COMPACT, VERBOSE;

        /** The value of {@code --trace-level}. */
        public String flag() {
            return name().toLowerCase(Locale.ROOT);
        }
    }

    /** What a run of the compiler printed and returned. */
    public record Run(List<String> command, int exitCode, String stdout, String stderr) {}

    /** The proxy address every run uses: a closed port, so that any network access fails. */
    public static final String CLOSED_PROXY = "http://127.0.0.1:9";

    private static final List<String> PROXY_VARIABLES = List.of("HTTP_PROXY", "HTTPS_PROXY", "ALL_PROXY", "http_proxy",
            "https_proxy", "all_proxy");
    /**
     * The whole of what {@code aiken --version} prints (stripped): the release and at most a {@code +commit} build tag.
     * Anything else (a pre-release such as {@code v1.1.23-alpha}, a fourth component, extra text) is not the pin.
     */
    private static final Pattern VERSION = Pattern.compile("aiken (v\\d+\\.\\d+\\.\\d+)(\\+[0-9A-Za-z]+)?");
    /** How long {@code aiken --version} may take. */
    static final Duration VERSION_TIMEOUT = Duration.ofSeconds(60);
    /** How long a build, check or export may take. */
    static final Duration RUN_TIMEOUT = Duration.ofSeconds(600);

    private final Path binary;
    private final String version;
    private final String sha256;
    private final Duration timeout;

    private AikenCompiler(Path binary, String version, String sha256, Duration timeout) {
        this.binary = binary;
        this.version = version;
        this.sha256 = sha256;
        this.timeout = timeout;
    }

    /** This compiler with another limit on each run (tests). */
    AikenCompiler withTimeout(Duration limit) {
        return new AikenCompiler(binary, version, sha256, limit);
    }

    /** The compiler at {@code explicit} if given, else {@code JOUST_AIKEN}, else {@code aiken} on {@code PATH}. */
    public static AikenCompiler locate(Path explicit) {
        return locate(explicit, System.getenv());
    }

    /** {@link #locate(Path)} with the environment given (for tests). */
    public static AikenCompiler locate(Path explicit, Map<String, String> env) {
        return at(find(explicit, env));
    }

    /**
     * The compiler at {@code binary} (made absolute, not normalised: the compiler runs in the project directory), after checking that
     * it is the pinned version (JSC1401): {@code aiken --version} must exit 0 within {@link #VERSION_TIMEOUT} and print
     * exactly {@code aiken v1.1.23} or {@code aiken v1.1.23+<commit>}.
     */
    public static AikenCompiler at(Path binary) {
        return at(binary, VERSION_TIMEOUT);
    }

    /** {@link #at(Path)} with another limit on {@code --version} (tests). */
    static AikenCompiler at(Path binary, Duration versionTimeout) {
        // Absolute (the compiler runs in the project directory) but not normalised: removing ".." lexically before the OS
        // resolves a preceding symbolic link could name another file.
        binary = binary.toAbsolutePath();
        if (!Files.isRegularFile(binary) || !Files.isExecutable(binary)) {
            throw new AikenException(AikenException.COMPILER, "the Aiken compiler " + binary + " is not an executable file. " + installHint());
        }
        Run r;
        try {
            r = exec(binary.getParent(), List.of(binary.toString(), "--version"), Map.of(), versionTimeout);
        } catch (AikenException e) {
            throw new AikenException(AikenException.COMPILER, e.getMessage().substring(e.code().length() + 2) + ". " + installHint(), e);
        }
        String out = (r.stdout() + r.stderr()).strip();
        if (r.exitCode() != 0) {
            throw new AikenException(AikenException.COMPILER, binary + " --version exited with " + r.exitCode() + " (\"" + out
                    + "\"). " + installHint());
        }
        String version = parseVersion(out);
        if (version == null || !release(version).equals(AikenPins.COMPILER_VERSION)) {
            throw new AikenException(AikenException.COMPILER, binary + " reports \"" + out + "\", but JOUST runs only Aiken "
                    + AikenPins.COMPILER_VERSION + " (ADR-0026 D5: every version gives other script hashes). " + installHint());
        }
        try {
            return new AikenCompiler(binary, version, AikenResources.sha256Hex(Files.readAllBytes(binary)), RUN_TIMEOUT);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    /**
     * The full version {@code aiken --version} printed, such as {@code v1.1.23+8949565}; null unless the whole output
     * (stripped) is {@code aiken v<major>.<minor>.<patch>} with at most a {@code +<commit>} tag.
     */
    public static String parseVersion(String versionOutput) {
        var m = VERSION.matcher(versionOutput.strip());
        if (!m.matches()) return null;
        return m.group(1) + (m.group(2) == null ? "" : m.group(2));
    }

    /** {@code version} without its {@code +commit} suffix. */
    static String release(String version) {
        int plus = version.indexOf('+');
        return plus < 0 ? version : version.substring(0, plus);
    }

    /** Where the compiler is, as an absolute path (a relative one would resolve against the project directory). */
    static Path find(Path explicit, Map<String, String> env) {
        if (explicit != null) return explicit.toAbsolutePath();
        String fromEnv = env.get("JOUST_AIKEN");
        if (fromEnv != null && !fromEnv.isBlank()) return Path.of(fromEnv).toAbsolutePath();
        String path = env.get("PATH");
        if (path != null) {
            boolean windows = System.getProperty("os.name", "").toLowerCase(Locale.ROOT).startsWith("windows");
            for (String dir : path.split(Pattern.quote(File.pathSeparator))) {
                if (dir.isBlank()) continue;
                Path candidate = Path.of(dir, windows ? "aiken.exe" : "aiken");
                if (Files.isRegularFile(candidate) && Files.isExecutable(candidate)) return candidate.toAbsolutePath();
            }
        }
        throw new AikenException(AikenException.COMPILER, "no Aiken compiler found: give its path with -Pjoust.aiken=<path> or the"
                + " JOUST_AIKEN environment variable, or put aiken on PATH. " + installHint());
    }

    /** How to install the pinned compiler. */
    public static String installHint() {
        return "Install Aiken " + AikenPins.COMPILER_VERSION + " with aikup (`aikup install " + AikenPins.COMPILER_VERSION
                + "`) or npm (`npm i -D " + AikenPins.COMPILER_NPM + "`, then node_modules/.bin/aiken).";
    }

    /** The binary that runs. */
    public Path binary() {
        return binary;
    }

    /** The full version it reported, such as {@code v1.1.23+8949565}. */
    public String version() {
        return version;
    }

    /** The SHA-256 of the binary, as lower-case hex (recorded in the build record). */
    public String sha256() {
        return sha256;
    }

    /**
     * {@code aiken build -D -t <level>} in {@code project}; returns its blueprint ({@code plutus.json}). A failure (an
     * error, or a warning under {@code -D}) is JSC1404 with the diagnostics.
     */
    public Blueprint build(Path project, TraceLevel level) {
        return buildSnapshot(project, level).blueprint();
    }

    /**
     * As {@link #build}, with the blueprint's bytes: {@code plutus.json} is read once, and the blueprint parsed from the
     * bytes read (review C31 on #242), so that a caller hashes what was parsed.
     */
    public BlueprintSnapshot buildSnapshot(Path project, TraceLevel level) {
        Path out = project.resolve("plutus.json");
        try {
            Files.deleteIfExists(out);   // never read a blueprint left by an earlier or a failed run
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        runOrFail(project, List.of("build", "-D", "-t", level.flag()));
        byte[] bytes;
        try {
            bytes = Files.readAllBytes(out);
        } catch (IOException e) {
            throw new AikenException(AikenException.BUILD, "aiken build succeeded in " + project + " but wrote no plutus.json", e);
        }
        try {
            return BlueprintSnapshot.of(bytes);
        } catch (IllegalArgumentException e) {
            throw new AikenException(AikenException.BUILD, "the blueprint aiken build wrote in " + project + " is malformed: " + e.getMessage(), e);
        }
    }

    /** {@code aiken check -D} in {@code project}; returns its JSON report (stdout). A failing test or a warning is JSC1404. */
    public String check(Path project) {
        return runOrFail(project, List.of("check", "-D")).stdout();
    }

    /**
     * {@code aiken export --module <module> --name <name> -t <level>} in {@code project}: one function as a standalone
     * UPLC program, as JSON ({@code compiledCode} is the program, flat in one CBOR byte string). For tests and
     * differential use.
     */
    public String export(Path project, String module, String name, TraceLevel level) {
        return runOrFail(project, List.of("export", "--module", module, "--name", name, "-t", level.flag())).stdout();
    }

    /** Runs {@code aiken <args>} in {@code dir}, offline; returns what it printed, whatever its exit code. */
    public Run run(Path dir, List<String> args) {
        return run(dir, args, Map.of());
    }

    /** {@link #run(Path, List)} with extra environment variables (tests: an empty {@code HOME}, so no package cache). */
    Run run(Path dir, List<String> args, Map<String, String> extraEnv) {
        var command = new ArrayList<String>();
        command.add(binary.toString());
        command.addAll(args);
        return exec(dir, command, extraEnv, timeout);
    }

    private Run runOrFail(Path dir, List<String> args) {
        Run r = run(dir, args);
        if (r.exitCode() == 0) return r;
        String shown = "aiken " + String.join(" ", args);
        String diagnostics = underTerminal(dir, r.command(), timeout);
        var msg = new StringBuilder("`" + shown + "` failed (exit " + r.exitCode() + ") in " + dir + ". A compile error or warning in"
                + " generated Aiken is a JOUST bug: please report it with the project directory, which is kept.");
        if (diagnostics != null && !diagnostics.isBlank()) {
            msg.append("\n").append(diagnostics.strip());
        } else {
            if (!r.stderr().isBlank()) msg.append("\n").append(r.stderr().strip());
            msg.append("\nThe compiler prints its diagnostics only to a terminal: run `cd ").append(dir).append(" && ")
                    .append(binary).append(' ').append(String.join(" ", args)).append("` in one to see them.");
        }
        throw new AikenException(AikenException.BUILD, msg.toString());
    }

    /**
     * The output of {@code command} re-run under a pseudo-terminal ({@code script}), where the platform has one: macOS
     * {@code script -q /dev/null cmd…}, Linux {@code script -qec "cmd…" /dev/null}. Null elsewhere or when it fails.
     */
    private static String underTerminal(Path dir, List<String> command, Duration timeout) {
        String os = System.getProperty("os.name", "").toLowerCase(Locale.ROOT);
        Path script = Path.of("/usr/bin/script");
        if (!Files.isExecutable(script)) return null;
        List<String> wrapped;
        if (os.contains("mac")) {
            wrapped = new ArrayList<>(List.of(script.toString(), "-q", "/dev/null"));
            wrapped.addAll(command);
        } else if (os.contains("linux")) {
            var quoted = new StringBuilder();
            for (String c : command) quoted.append(quoted.isEmpty() ? "" : " ").append(shellQuote(c));
            wrapped = List.of(script.toString(), "-qec", quoted.toString(), "/dev/null");
        } else {
            return null;
        }
        try {
            Run r = exec(dir, wrapped, Map.of(), timeout);
            return clean(r.stdout() + r.stderr());
        } catch (RuntimeException e) {
            return null;
        }
    }

    private static String shellQuote(String s) {
        return "'" + s.replace("'", "'\\''") + "'";
    }

    /** Drops what a pseudo-terminal adds: carriage returns, control characters and colour escapes. */
    static String clean(String s) {
        String noAnsi = s.replaceAll("\u001B\\[[0-9;?]*[A-Za-z]", "");
        var sb = new StringBuilder();
        for (int k = 0; k < noAnsi.length(); k++) {
            char c = noAnsi.charAt(k);
            if (c == '\b') {
                // A terminal's echo of an end of input is "^D" and two backspaces: apply backspaces.
                if (!sb.isEmpty() && sb.charAt(sb.length() - 1) != '\n') sb.setLength(sb.length() - 1);
            } else if (c == '\n' || c == '\t' || c >= 0x20) {
                sb.append(c);
            }
        }
        return sb.toString();
    }

    /**
     * Runs {@code command} in {@code dir}, offline, with stdin from the null device and stdout and stderr to temporary
     * files (so that the limit applies however much the process prints, and whether or not it closes its streams). On
     * the limit the process and its descendants ({@code script} leaves one) are killed and reaped: JSC1404.
     */
    static Run exec(Path dir, List<String> command, Map<String, String> extraEnv, Duration limit) {
        Path out = null, err = null;
        Process p = null;
        try {
            out = Files.createTempFile("joust-aiken", ".out");
            err = Files.createTempFile("joust-aiken", ".err");
            var pb = new ProcessBuilder(command).directory(dir.toFile())
                    .redirectInput(ProcessBuilder.Redirect.from(nullFile()))
                    .redirectOutput(out.toFile())
                    .redirectError(err.toFile());
            Map<String, String> env = pb.environment();
            env.remove("NO_PROXY");
            env.remove("no_proxy");
            for (String v : PROXY_VARIABLES) env.put(v, CLOSED_PROXY);
            env.put("NO_COLOR", "1");
            env.putAll(extraEnv);
            p = pb.start();
            if (!p.waitFor(limit.toMillis(), TimeUnit.MILLISECONDS)) {
                kill(p);
                p = null;
                throw new AikenException(AikenException.BUILD, String.join(" ", command) + " did not finish in "
                        + limit.toSeconds() + " s");
            }
            return new Run(List.copyOf(command), p.exitValue(), Files.readString(out, StandardCharsets.UTF_8),
                    Files.readString(err, StandardCharsets.UTF_8));
        } catch (IOException e) {
            throw new AikenException(AikenException.BUILD, "cannot run " + String.join(" ", command) + ": " + e.getMessage(), e);
        } catch (InterruptedException e) {
            if (p != null) kill(p);
            Thread.currentThread().interrupt();
            throw new AikenException(AikenException.BUILD, "interrupted while running " + String.join(" ", command));
        } finally {
            delete(out);
            delete(err);
        }
    }

    /**
     * Kills {@code p} and, best effort, its descendants, then waits for them (briefly). Listing the descendants may be
     * refused (a sandbox that forbids the process table): then only {@code p} itself is killed, and the caller still
     * reports its timeout. {@code p} is always destroyed and waited for.
     */
    static void kill(Process p) {
        kill(p, q -> q.descendants().toList());
    }

    /** {@link #kill(Process)} with the descendants listed by {@code descendants} (tests: a listing that is refused). */
    static void kill(Process p, java.util.function.Function<Process, List<ProcessHandle>> descendants) {
        List<ProcessHandle> family = List.of();
        try {
            family = descendants.apply(p);
        } catch (RuntimeException listingRefused) {
            // best effort: the direct process is still killed below
        }
        for (ProcessHandle h : family) {
            try {
                h.destroyForcibly();
            } catch (RuntimeException ignored) {
                // best effort
            }
        }
        p.destroyForcibly();
        try {
            p.waitFor(10, TimeUnit.SECONDS);
            for (ProcessHandle h : family) h.onExit().get(10, TimeUnit.SECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        } catch (java.util.concurrent.ExecutionException | java.util.concurrent.TimeoutException | RuntimeException ignored) {
            // killed forcibly; nothing more to do
        }
    }

    private static void delete(Path p) {
        if (p == null) return;
        try {
            Files.deleteIfExists(p);
        } catch (IOException ignored) {
            // a temp file
        }
    }

    private static File nullFile() {
        return new File(System.getProperty("os.name", "").toLowerCase(Locale.ROOT).startsWith("windows") ? "NUL" : "/dev/null");
    }
}
