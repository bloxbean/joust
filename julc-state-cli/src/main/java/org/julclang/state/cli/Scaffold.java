package org.julclang.state.cli;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

/**
 * {@code joust new} (ADR-0017 D3): Gradle projects from the templates in this binary, npm projects through
 * {@code create-joust}, run isolated from the working directory (I12). Nothing is written until every check passed (I9).
 */
final class Scaffold {

    static final List<String> TEMPLATES = List.of("gradle", "node", "web");
    static final List<String> LANGS = List.of("jsc", "java");
    /** ADR-0026 D1, D11: the on-chain backend; aiken builds .jsc contracts only (as create-joust's --onchain). */
    static final List<String> ONCHAINS = List.of("julc", "aiken");
    /**
     * The Aiken compiler the backend pins (ADR-0026 D5): AikenPins.COMPILER_VERSION without its 'v', and create-joust's
     * AIKEN_VERSION (ScaffoldTest checks both). The CLI only names it; the plugin and create-joust enforce it.
     */
    static final String AIKEN_VERSION = "1.1.23";
    /** What `joust new --onchain aiken` says once the project is written (as create-joust does). */
    static final String AIKEN_GRADLE = "the validator is built with Aiken: the build needs the pinned compiler, Aiken v"
            + AIKEN_VERSION + " (aikup install v" + AIKEN_VERSION + "),"
            + " found through -Pjoust.aiken=<path>, JOUST_AIKEN, aiken on PATH, then ~/.aiken/bin/aiken (README.md)";

    /** What `joust new -l jsc` says once the project is written (review r2 F4). */
    static final String LANGUAGE_PREVIEW = ".jsc is a language preview: the same file may compile to a different script hash in a later"
            + " JOUST, so use it on DevKit and testnets and don't deploy it to hold value (README.md)";
    static final String RELEASES = "https://repo.bloxbean.org/maven/releases";
    static final String SNAPSHOTS = "https://repo.bloxbean.org/maven/snapshots";
    static final Set<String> KEYWORDS = Set.of("abstract", "assert", "boolean", "break", "byte", "case", "catch",
            "char", "class", "const", "continue", "default", "do", "double", "else", "enum", "extends", "final",
            "finally", "float", "for", "goto", "if", "implements", "import", "instanceof", "int", "interface", "long",
            "native", "new", "package", "private", "protected", "public", "return", "short", "static", "strictfp",
            "super", "switch", "synchronized", "this", "throw", "throws", "transient", "try", "void", "volatile",
            "while", "true", "false", "null", "var", "yield", "record", "sealed", "permits", "non-sealed", "when",
            "module", "open", "exports", "requires", "uses", "provides", "to", "with", "opens", "transitive");
    /** A package segment Java and .jsc both accept: letters, digits and '_', not starting with a digit; no '$'. */
    static final Pattern IDENT = Pattern.compile("[A-Za-z_][A-Za-z0-9_]*");
    /** A local repository for CI: a file: URL with a plain path, nothing Groovy could read as code (PR #55 IS1). */
    static final Pattern REPOSITORY = Pattern.compile("file:(/|///)[A-Za-z0-9._~+-][A-Za-z0-9._~+/-]*");   // no host (IS9)
    static final Pattern EXACT_VERSION = Pattern.compile("create-joust@" + Locator.VERSION.pattern());

    /** What the user asked for, before any check. */
    record Request(String dir, String template, String lang, String onchain, String pkg, String createJoust,
                   String joustRepository) {
    }

    static final class Refused extends Exception {
        Refused(String message) {
            super(message);
        }
    }

    private final Sys sys;
    private final Versions versions;

    Scaffold(Sys sys, Versions versions) {
        this.sys = sys;
        this.versions = versions;
    }

    /** The defaults and every check of D3; the absolute target directory. */
    Path check(Request r) throws Refused {
        if (r.dir() == null || r.dir().isBlank()) throw new Refused("joust new needs a directory: joust new <dir>");
        if (r.dir().startsWith("-")) throw new Refused("a directory name cannot start with '-': " + r.dir());
        if (!TEMPLATES.contains(template(r))) {
            throw new Refused("unknown template '" + r.template() + "' (choose " + String.join(", ", TEMPLATES) + ")");
        }
        if (!LANGS.contains(lang(r))) throw new Refused("unknown language '" + r.lang() + "' (choose jsc or java)");
        if (!ONCHAINS.contains(onchain(r))) {
            throw new Refused("unknown on-chain backend '" + r.onchain() + "' (choose julc or aiken)");
        }
        // ADR-0026 D1: the Aiken backend builds .jsc contracts only (a Java contract keeps JuLC's validator).
        if (onchain(r).equals("aiken") && !lang(r).equals("jsc")) {
            throw new Refused("--onchain aiken builds .jsc contracts only: use -l jsc");
        }
        boolean gradle = template(r).equals("gradle");
        if (!gradle && r.pkg() != null) {
            throw new Refused("-p/--package is for -t gradle only (the npm templates use the package 'app')");
        }
        if (gradle && r.createJoust() != null) throw new Refused("--create-joust is for -t node|web only");
        if (!gradle && r.joustRepository() != null) throw new Refused("--joust-repository is for -t gradle only");
        if (gradle) checkPackage(pkg(r));
        if (r.createJoust() != null) checkCreateJoust(r.createJoust());
        if (r.createJoust() != null && onchain(r).equals("aiken")) checkCreateJoustOnchain(r.createJoust());
        if (r.joustRepository() != null && !REPOSITORY.matcher(r.joustRepository()).matches()) {
            throw new Refused("--joust-repository takes a file: URL of a local directory, made of letters, digits and"
                    + " . _ ~ + - / only (for CI)");
        }
        Path target = sys.cwd().resolve(r.dir()).normalize();
        if (Files.exists(target)) {
            if (!Files.isDirectory(target)) throw new Refused(target + " exists and is not a directory");
            try (Stream<Path> s = Files.list(target)) {
                if (s.findAny().isPresent()) throw new Refused(target + " is not empty");
            } catch (IOException e) {
                throw new Refused("cannot read " + target + ": " + e.getMessage());
            }
        }
        return target;
    }

    static String template(Request r) {
        return r.template() == null ? "gradle" : r.template();
    }

    /** .jsc for every template (as create-joust); -l java for a Java contract. */
    static String lang(Request r) {
        return r.lang() == null ? "jsc" : r.lang();
    }

    static String onchain(Request r) {
        return r.onchain() == null ? "julc" : r.onchain();
    }

    static String pkg(Request r) {
        return r.pkg() == null ? "app" : r.pkg();
    }

    static void checkPackage(String pkg) throws Refused {
        for (String seg : pkg.split("\\.", -1)) {
            if (!IDENT.matcher(seg).matches() || KEYWORDS.contains(seg) || seg.equals("_")) {   // '_' is reserved
                throw new Refused("'" + pkg + "' is not a Java package name (segments are identifiers, not keywords)");
            }
        }
    }

    static void checkCreateJoust(String spec) throws Refused {
        if (EXACT_VERSION.matcher(spec).matches()) return;
        Path p = Path.of(spec);
        if (p.isAbsolute() && spec.endsWith(".tgz") && Files.isRegularFile(p)) return;
        throw new Refused("--create-joust takes create-joust@<exact version> or an absolute path to a .tgz");
    }

    /**
     * The last create-joust without {@code --onchain} (ADR-0026 D11; PR #282 review F1). Every published version up to it
     * ignores the option or refuses it: pre1-rc7 and older read only the directory and write their one template.
     */
    static final String LAST_CREATE_JOUST_WITHOUT_ONCHAIN = "0.1.0-pre3";
    /** JOUST's version grammar, as .github/scripts/homebrew-formula.sh orders it. */
    static final Pattern JOUST_VERSION = Pattern.compile("[0-9]+\\.[0-9]+\\.[0-9]+(-[a-z]+[0-9]+)*");

    /** {@code --onchain aiken} with a pinned create-joust that predates it is refused before anything runs. */
    static void checkCreateJoustOnchain(String spec) throws Refused {
        if (!spec.startsWith("create-joust@")) return;   // a tarball: checked after it ran (checkAikenWritten)
        String v = spec.substring("create-joust@".length());
        // A version outside JOUST's grammar (0.0.9-beta.1) has no place in the order: it cannot be shown to have
        // --onchain, so it is refused too (PR #282 review F6).
        if (!JOUST_VERSION.matcher(v).matches()) {
            throw new Refused(spec + ": cannot tell whether this create-joust has --onchain (its version is not of JOUST's"
                    + " form X.Y.Z[-preN[-rcN]]): use a create-joust release newer than " + LAST_CREATE_JOUST_WITHOUT_ONCHAIN
                    + " or a .tgz for --onchain aiken");
        }
        if (compareVersions(v, LAST_CREATE_JOUST_WITHOUT_ONCHAIN) <= 0) {
            throw new Refused(spec + " predates --onchain (create-joust " + LAST_CREATE_JOUST_WITHOUT_ONCHAIN
                    + " and older have none): use a newer create-joust for --onchain aiken, or drop --onchain");
        }
    }

    /**
     * JOUST's version order (homebrew-formula.sh's): X.Y.Z numerically, then the parts one by one (letters as text, digits
     * as numbers); when one version's parts are a proper prefix of the other's, the shorter is later (0.1.0-pre1 is the
     * release of 0.1.0-pre1-rcN). Both in {@link #JOUST_VERSION}.
     */
    static int compareVersions(String a, String b) {
        String[] pa = a.split("-"), pb = b.split("-");
        String[] na = pa[0].split("\\."), nb = pb[0].split("\\.");
        for (int i = 0; i < 3; i++) {
            int c = new java.math.BigInteger(na[i]).compareTo(new java.math.BigInteger(nb[i]));
            if (c != 0) return Integer.signum(c);
        }
        for (int i = 1; i < Math.min(pa.length, pb.length); i++) {
            String la = pa[i].replaceAll("[0-9]+$", ""), lb = pb[i].replaceAll("[0-9]+$", "");
            int c = la.compareTo(lb);
            if (c != 0) return Integer.signum(c);
            c = new java.math.BigInteger(pa[i].substring(la.length())).compareTo(new java.math.BigInteger(pb[i].substring(lb.length())));
            if (c != 0) return Integer.signum(c);
        }
        return Integer.compare(pb.length, pa.length);   // the shorter is the release of the longer
    }

    /**
     * After create-joust exited 0 for {@code --onchain aiken}: the project must be what create-joust's
     * {@code --onchain aiken} writes for the template asked for, checked by a few of its marks (not a project validator):
     * {@code "onchain": "aiken"} in joust.config.json; the .jsc Counter (and no Java one) under its {@code contracts}
     * directory (default {@code contracts}, inside the project); {@code @julclang/joust-aiken} and the pinned
     * {@code @aiken-lang/aiken} in package.json's devDependencies; and the template's own files (node: {@code index.js}
     * and no page; web: {@code vite.config.js} and {@code page/index.html}). An initializer that ignores unknown arguments
     * (pre1-rc7) writes its own template and exits 0 (PR #282 reviews F1, F5). The project is left as written, as after
     * any create-joust failure.
     */
    static Optional<String> checkAikenWritten(Path target, String template) {
        Optional<String> wrong = aikenMismatch(target, template);
        return wrong.map(w -> "this create-joust ignored --onchain aiken: " + target + " " + w + " (it predates --onchain,"
                + " as create-joust " + LAST_CREATE_JOUST_WITHOUT_ONCHAIN + " and older do). The project it wrote is left"
                + " in place: remove it and run joust new again with a newer create-joust");
    }

    private static Optional<String> aikenMismatch(Path target, String template) {
        Optional<Map<String, Object>> config = Json.readSmall(target.resolve("joust.config.json"));
        if (config.isEmpty()) return Optional.of("has no readable joust.config.json");
        if (!"aiken".equals(config.get().get("onchain"))) return Optional.of("has no \"onchain\": \"aiken\" in joust.config.json");
        Object contracts = config.get().getOrDefault("contracts", "contracts");
        if (!(contracts instanceof String dir) || dir.isEmpty()) return Optional.of("has no contracts directory in joust.config.json");
        Path app;
        try {
            Path root = target.toAbsolutePath().normalize();
            Path c = root.resolve(dir).normalize();
            if (!c.startsWith(root)) return Optional.of("names a contracts directory outside the project (" + dir + ")");
            app = c.resolve("app");
        } catch (java.nio.file.InvalidPathException e) {
            return Optional.of("names a contracts directory that is not a path (" + dir + ")");
        }
        if (!Files.isRegularFile(app.resolve("Counter.jsc")) || Files.exists(app.resolve("Counter.java"))) {
            return Optional.of("has no .jsc Counter in its contracts directory (" + dir + "/app/Counter.jsc)");
        }
        if (!Files.isRegularFile(app.resolve("Counter.abi.json"))) {   // PR #282 review F10: the .jsc ABI manifest
            return Optional.of("has no Counter.abi.json beside its Counter (" + dir + "/app/Counter.abi.json)");
        }
        Optional<Map<String, Object>> pkg = Json.readSmall(target.resolve("package.json"));
        Object dev = pkg.map(m -> m.get("devDependencies")).orElse(null);
        if (!(dev instanceof Map<?, ?> d) || !d.containsKey("@julclang/joust-aiken")
                || !(AIKEN_VERSION.equals(d.get("@aiken-lang/aiken")))) {
            return Optional.of("has no @julclang/joust-aiken and @aiken-lang/aiken@" + AIKEN_VERSION
                    + " in package.json's devDependencies");
        }
        // PR #282 review F8: create-joust pins the Aiken engine at the project's @julclang/joust (locateEngine refuses
        // another version).
        Object deps = pkg.get().get("dependencies");
        Object joust = deps instanceof Map<?, ?> m ? m.get("@julclang/joust") : null;
        Object engine = d.get("@julclang/joust-aiken");
        if (!(engine instanceof String e) || e.isBlank() || !e.equals(joust)) {
            return Optional.of("has @julclang/joust-aiken at " + (engine instanceof String e2 ? "'" + e2 + "'" : "no version")
                    + ", not at its @julclang/joust's version (" + (joust instanceof String j ? j : "none") + ")");
        }
        boolean node = Files.isRegularFile(target.resolve("index.js")) && !Files.exists(target.resolve("vite.config.js"))
                && !Files.exists(target.resolve("page"));
        boolean web = Files.isRegularFile(target.resolve("vite.config.js")) && Files.isRegularFile(target.resolve("page/index.html"))
                && !Files.exists(target.resolve("index.js"));
        if (template.equals("node") ? !node : !web) return Optional.of("is not the " + template + " template");
        return Optional.empty();
    }

    /** The project name Gradle and the README use: the directory's name, made safe. */
    static String projectName(Path target) {
        String n = target.getFileName() == null ? "joust-app" : target.getFileName().toString();
        n = n.replaceAll("[^A-Za-z0-9._-]", "-");
        return n.isEmpty() || n.startsWith(".") ? "joust-app" : n;
    }

    // ---- Gradle

    /** The files of a Gradle project, path -> content, in writing order. */
    Map<String, byte[]> gradleFiles(Request r, Path target) {
        String pkg = pkg(r);
        String path = pkg.replace('.', '/');
        boolean jsc = lang(r).equals("jsc");
        boolean aiken = onchain(r).equals("aiken");
        String contract = (jsc ? "src/main/jsc/" : "src/main/java/") + path + "/Counter." + (jsc ? "jsc" : "java");
        Map<String, String> vars = new LinkedHashMap<>();
        vars.put("name", groovy(projectName(target)));
        vars.put("version", versions.cli());
        vars.put("package", pkg);
        vars.put("path", path);
        vars.put("contract", contract);
        vars.put("pluginRepositories", pluginRepositories(r));
        vars.put("repositories", repositories(r));
        // ADR-0018 D14: .jsc, as a preview, with its ABI manifest beside it (a first build fails without one: JSC0003).
        String jscNote = jsc ? "\n**The contract is written in `.jsc`, a language preview** (ADR-0018). The language and the compiler's"
                + "\noutput may change before it leaves preview, so the same `Counter.jsc` may compile to a different script hash in a later"
                + "\nJOUST (milestone M1e changed once the hash of every `.jsc` script with a generated check). Use it on DevKit and"
                + "\ntestnets, and don't deploy it to hold value; a deployed preview contract is rebuilt with the JOUST version it was"
                + "\nbuilt with (this project's plugin version). `Counter.abi.json` beside it records how the state and the calls are"
                + "\nencoded on chain: the build fails when the encoding changes (JSC0002), until you accept the change with"
                + "\n`./gradlew acceptJscAbi` and commit the new manifest."
                + "\nThe Java the build generates from it is in `build/generated/sources/jsc`.\n" : "";
        // ADR-0026 D1, D5: the Aiken backend, and the pinned compiler the build needs.
        String aikenNote = aiken ? "\n**The validator is built with Aiken** (`joust { onchain = 'aiken' }` in `build.gradle`, ADR-0026). The"
                + "\nbuild generates the contract's Aiken validator and compiles it with the pinned compiler, **Aiken v" + AIKEN_VERSION + "**:"
                + "\ninstall it with `aikup install v" + AIKEN_VERSION + "` (https://aiken-lang.org/installation-instructions). The build"
                + "\nlooks for it through `-Pjoust.aiken=<path>`, then `JOUST_AIKEN`, then `aiken` on `PATH`, then aikup's"
                + "\n`~/.aiken/bin/aiken`, and fails (JSC1401) without it or with another version. The Aiken project it compiled is"
                + "\nkept in `build/aiken/` for audit. Remove the `joust { }` block to build the validator with JuLC.\n" : "";
        vars.put("jscNote", jscNote + aikenNote);
        vars.put("onchain", aiken ? "\njoust {\n    onchain = 'aiken'    // ADR-0026: the .jsc validator built by the pinned Aiken compiler (README.md)\n}\n" : "");

        Map<String, byte[]> files = new LinkedHashMap<>();
        files.put("settings.gradle", text("settings.gradle", vars));
        files.put("build.gradle", text("build.gradle", vars));
        files.put("gradle.properties", text("gradle.properties", vars));
        files.put(".gitignore", text("gitignore", vars));
        files.put("README.md", text("README.md", vars));
        files.put(contract, text(jsc ? "Counter.jsc" : "Counter.java", vars));
        if (jsc) files.put(contract.replace(".jsc", ".abi.json"), text("Counter.abi.json", vars));
        files.put("src/main/java/" + path + "/CounterMain.java", text("CounterMain.java", vars));
        files.put("src/main/java/" + path + "/Devnet.java", text("Devnet.java", vars));
        files.put("src/test/java/" + path + "/CounterTest.java", text("CounterTest.java", vars));
        files.put("gradlew", resource("templates/wrapper/gradlew"));
        files.put("gradle/wrapper/gradle-wrapper.jar", resource("templates/wrapper/gradle-wrapper.jar"));
        files.put("gradle/wrapper/gradle-wrapper.properties", resource("templates/wrapper/gradle-wrapper.properties"));
        return files;
    }

    /**
     * {@code pluginManagement}'s one source: the BloxBean repository, exclusively, for the {@code org.julclang} groups.
     * With {@code --joust-repository} (CI), that repository instead, and nothing else: this commit's plugin, no
     * fallback to a published one (ADR-0017 D3, D8).
     */
    private String pluginRepositories(Request r) {
        List<String> repos = new ArrayList<>();
        if (r.joustRepository() != null) {
            repos.add(r.joustRepository());
        } else {
            repos.add(RELEASES);
            if (versions.snapshot()) repos.add(SNAPSHOTS);
        }
        List<String> lines = new ArrayList<>();
        for (String url : repos) lines.add("                maven { url = uri('" + groovy(url) + "') }");
        return "        exclusiveContent {\n"
                + "            forRepositories(\n" + String.join(",\n", lines) + "\n            )\n"
                + "            filter {\n"
                + "                includeGroupByRegex 'org\\\\.julclang(\\\\..*)?'\n"
                + "            }\n"
                + "        }";
    }

    private String repositories(Request r) {
        StringBuilder b = new StringBuilder();
        if (r.joustRepository() != null) {
            // CI only (ADR-0017 D8): this build's JOUST modules, and nothing else, come from the staged repository.
            b.append("    exclusiveContent {\n")
                    .append("        forRepository { maven { url = uri('").append(groovy(r.joustRepository())).append("') } }\n")
                    .append("        filter {\n")
                    .append("            includeGroup 'org.julclang.joust'\n")
                    .append("            includeModuleByRegex 'org\\\\.julclang', 'julc-state-.*'\n")
                    .append("        }\n")
                    .append("    }\n");
        }
        b.append("    maven {     // BloxBean: JOUST and JuLC releases\n")
                .append("        url = uri('").append(RELEASES).append("')\n")
                .append("        mavenContent { releasesOnly() }\n")
                .append("    }");
        if (versions.snapshot()) {
            b.append("\n    maven {     // BloxBean snapshots: this JOUST is a development build\n")
                    .append("        url = uri('").append(SNAPSHOTS).append("')\n")
                    .append("        mavenContent { snapshotsOnly() }\n")
                    .append("    }");
        }
        return b.toString();
    }

    static final Pattern VAR = Pattern.compile("@@([a-zA-Z]+)@@");

    /** {@code s} inside a single-quoted Groovy string: backslashes and quotes escaped, and no line breaks. */
    static String groovy(String s) {
        if (s.indexOf('\n') >= 0 || s.indexOf('\r') >= 0) throw new IllegalArgumentException("line break in " + s);
        return s.replace("\\", "\\\\").replace("'", "\\'");
    }

    private static byte[] text(String template, Map<String, String> vars) {
        String s = new String(resource("templates/gradle/" + template), StandardCharsets.UTF_8);
        Matcher m = VAR.matcher(s);
        StringBuilder b = new StringBuilder();
        while (m.find()) {
            String v = vars.get(m.group(1));
            if (v == null) throw new IllegalStateException("template " + template + ": no value for " + m.group());
            m.appendReplacement(b, Matcher.quoteReplacement(v));
        }
        m.appendTail(b);
        return b.toString().getBytes(StandardCharsets.UTF_8);
    }

    static byte[] resource(String name) {
        try (InputStream in = Scaffold.class.getResourceAsStream("/META-INF/joust/" + name)) {
            if (in == null) throw new IllegalStateException("missing resource META-INF/joust/" + name);
            return in.readAllBytes();
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    /** Writes a Gradle project (target checked by {@link #check}); the files written, relative to the target. */
    List<String> writeGradle(Request r, Path target) throws IOException {
        Map<String, byte[]> files = gradleFiles(r, target);
        Files.createDirectories(target);
        for (var e : files.entrySet()) {
            Path f = target.resolve(e.getKey());
            Files.createDirectories(f.getParent());
            Files.write(f, e.getValue());
        }
        Path gradlew = target.resolve("gradlew");
        try {
            Files.setPosixFilePermissions(gradlew, PosixFilePermissions.fromString("rwxr-xr-x"));
        } catch (UnsupportedOperationException e) {
            gradlew.toFile().setExecutable(true, false);
        }
        return new ArrayList<>(files.keySet());
    }

    // ---- npm

    /** The npm package spec create-joust runs at: this CLI's version, or {@code --create-joust}. */
    Optional<String> createJoustSpec(Request r) {
        if (r.createJoust() != null) return Optional.of(r.createJoust());
        if (versions.snapshot()) return Optional.empty();
        return Optional.of("create-joust@" + versions.cli());
    }

    /**
     * D3 step 3: npm only fetches the published tarball into the private directory (no scripts run). When {@code npm}
     * is a link to npm's JavaScript entry point (as installed by Node's packages and Homebrew), the CLI runs that file
     * with its own {@code node}, so no shebang chooses the interpreter (PR #55 IS7); otherwise it runs {@code npm}.
     * {@code --workspaces=false}: an ancestor package.json whose workspaces include tmp must not become the prefix.
     */
    static List<String> packCommand(Path node, Path npm, String spec) {
        return npmCommand(node, npm, List.of("pack", "--workspaces=false", "--loglevel=warn", spec));
    }

    /** npm with {@code args}, run as {@link #packCommand} runs it (its JavaScript entry point by our node when it is one). */
    static List<String> npmCommand(Path node, Path npm, List<String> args) {
        List<String> cmd = new ArrayList<>();
        Path js = null;
        try {
            Path real = npm.toRealPath();
            if (real.getFileName().toString().endsWith(".js")) js = real;
        } catch (IOException ignored) {
            // run npm itself
        }
        if (js != null) {
            cmd.add(node.toString());
            cmd.add(js.toString());
        } else {
            cmd.add(npm.toString());
        }
        cmd.addAll(args);
        return cmd;
    }

    /** D3 step 5: the extracted initializer, run by the {@code node} the CLI resolved (never via PATH or a shebang). */
    static List<String> createJoustCommand(Path node, Path bin, Path target, String template, String lang, String onchain) {
        List<String> cmd = new ArrayList<>(List.of(node.toString(), bin.toString(), target.toString(), "--template", template,
                "--lang", lang));
        // Only when asked: a create-joust from before ADR-0026 (--create-joust) has no --onchain and refuses unknown options.
        if (!onchain.equals("julc")) cmd.addAll(List.of("--onchain", onchain));
        return cmd;
    }

    /** The environment of every program the CLI starts: the user's, with {@code PATH} reduced to absolute entries. */
    static Map<String, String> childEnv(Map<String, String> env) {
        Map<String, String> e = new LinkedHashMap<>(env);
        e.put("PATH", Sys.safePath(env.getOrDefault("PATH", "")));
        e.remove("JOUST_DEFERRED");
        return e;
    }

    /** Runs create-joust isolated (D3): fetched by npm into a private local prefix, extracted here, run by our node. */
    int writeNpm(Request r, Path target, Path npm, Path node) throws IOException, Refused {
        String spec = createJoustSpec(r).orElseThrow(() -> new Refused("this joust (" + versions.cli()
                + ") is a development build: there is no create-joust of its version on npm; pass --create-joust"
                + " create-joust@<version> or an absolute path to a create-joust .tgz"));
        if (onchain(r).equals("aiken")) checkCreateJoustOnchain(spec);   // this CLI's own version too, before anything runs
        Path tmp = Files.createTempDirectory(tempBase(sys.env()), "joust-new-");
        try {
            try {
                Files.setPosixFilePermissions(tmp, PosixFilePermissions.fromString("rwx------"));
            } catch (UnsupportedOperationException ignored) {
                // not POSIX: the platform's temporary directory is per-user already
            }
            // Makes tmp npm's local prefix: its search for a project .npmrc stops here (F13).
            Files.writeString(tmp.resolve("package.json"), "{\"name\": \"joust-new\", \"private\": true}\n");
            Path tgz;
            if (spec.startsWith("create-joust@")) {
                int code = sys.run(packCommand(node, npm, spec), tmp, childEnv(sys.env()));
                if (code != 0) {
                    sys.err().println("joust new: npm pack " + spec + " failed (" + code + ")");
                    return code;
                }
                List<Path> tarballs;
                try (Stream<Path> files = Files.list(tmp)) {
                    tarballs = files.filter(f -> f.getFileName().toString().endsWith(".tgz")).toList();
                }
                if (tarballs.size() != 1) {
                    throw new Refused("npm pack " + spec + " wrote " + tarballs.size() + " tarballs, expected one");
                }
                tgz = tarballs.get(0);
            } else {
                tgz = Path.of(spec);
            }
            Path pkg = Tarball.extract(tgz, tmp.resolve("x")).resolve("package");
            Path bin = Tarball.bin(pkg, "create-joust");
            int code = sys.run(createJoustCommand(node, bin, target, template(r), lang(r), onchain(r)), tmp, childEnv(sys.env()));
            if (code == 0 && onchain(r).equals("aiken")) {
                Optional<String> wrong = checkAikenWritten(target, template(r));
                if (wrong.isPresent()) {
                    sys.err().println("joust new: " + wrong.get());
                    return 1;
                }
            }
            return code;
        } catch (Tarball.Bad e) {
            throw new Refused(e.getMessage());
        } finally {
            if (sys.env().get("JOUST_KEEP_NEW_TMP") != null) {
                sys.err().println("joust new: kept " + tmp);
            } else {
                deleteTree(tmp);
            }
        }
    }

    /** Where the private directory goes: {@code $TMPDIR} if it is an absolute directory, else Java's temporary directory. */
    static Path tempBase(Map<String, String> env) {
        String t = env.get("TMPDIR");
        if (t != null && !t.isBlank() && Path.of(t).isAbsolute() && Files.isDirectory(Path.of(t))) return Path.of(t);
        return Path.of(System.getProperty("java.io.tmpdir"));
    }

    static void deleteTree(Path dir) {
        try (Stream<Path> s = Files.walk(dir)) {
            s.sorted(Comparator.reverseOrder()).forEach(p -> {
                try {
                    Files.deleteIfExists(p);
                } catch (IOException ignored) {
                    // best effort: it is in the temporary directory
                }
            });
        } catch (IOException ignored) {
            // already gone
        }
    }
}
