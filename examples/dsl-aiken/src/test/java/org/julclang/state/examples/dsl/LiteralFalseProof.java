package org.julclang.state.examples.dsl;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

/**
 * #253 r10 C367 (the coordinator's ruling): the literal-False proof, over-approximating by construction. It resolves no
 * scope and parses no expression:
 * <ul>
 *   <li><b>Files.</b> Every {@code .ak} file under the kept project's root, recursively, in any directory but the root's
 *   {@code build/} (Aiken also compiles {@code env/}, #253 r11 C380), must be a pinned one ({@link #SUPPORT_FILES}, and
 *   each built contract's validator, {@code types.ak} and {@code transitions.ak}, {@link #CONTRACT_MODULES}); any other
 *   file, a missing one or a symbolic link anywhere fails the proof. {@code aiken.toml} must be the pinned one
 *   ({@link #PINNED_TOML}), so no field of it can add a source or change what is compiled; so must {@code aiken.lock}
 *   ({@link #PINNED_LOCK}). {@code build/packages} holds exactly the pinned {@code packages.toml} and the vendored
 *   stdlib, by its tree hash (#253 r12 C381: a stdlib module may import a project module; {@link #packagesProblem}).</li>
 *   <li><b>Regions.</b> Each file's code (comments and literal contents blanked, {@link AikenMutationTest#code}) is cut
 *   into its top-level regions at every line that starts with a top-level keyword ({@code use}, {@code fn},
 *   {@code const}, {@code type}, {@code test}, {@code bench}, {@code validator}, after {@code pub}/{@code opaque}):
 *   constants, code after the tests marker and {@code types.ak} included. Code before a file's first region fails the
 *   proof.</li>
 *   <li><b>References.</b> Every textual occurrence of a tracked identifier, as a whole word, anywhere in a region is a
 *   reference (a same-name local, a field or a type variable too: shadowing only adds references).</li>
 *   <li><b>Propagation.</b> The tracked set starts at the target and closes over every region whose text holds a tracked
 *   name: every name such a region declares ({@code fn NAME}, {@code const NAME}, {@code as NAME}) becomes tracked,
 *   in every file, except a name a validator module declares, which is tracked in its own file only ({@link #scopeOf}).
 *   That is sound only under a guard that fails closed ({@link #validatorImport}): Aiken lets a validator module import
 *   another validator module and call its {@code pub fn} (the coordinator's probe, Aiken v1.1.23), and a reference to
 *   another module needs a {@code use}; so no {@code use} in any file may name a module under {@code validators/}, else
 *   nothing is proved (no relief, and every mutant's reach is every contract's).</li>
 *   <li><b>Relief</b> ({@link #reliefProblem}): every region holding a tracked name is a site. The support library's
 *   sites must be exactly the pinned, reviewed set ({@link #PINNED_LIBRARY_SITES}), each with the SHA-256 of its blanked
 *   text. The contracts with a site must be exactly Coins and Dex, their sites the pinned ones, and every tracked
 *   occurrence there must be the name of a call {@code effects.by_action(…, False)} (its last argument the literal
 *   {@code False}) or {@code effects.mint_matches(…)} (tracked only through its {@code by_action: Int} parameter; its
 *   pinned text calls neither function), or a name of the validator file's own (its region is a site checked the same
 *   way; its own by the guard above). Anything else claims no relief.</li>
 * </ul>
 */
final class LiteralFalseProof {
    private LiteralFalseProof() {
    }

    /** The proof's target: the function whose three conjuncts are the standing equivalents. */
    static final String TARGET = "is_staked_state_address";

    /** The support library's files ({@code lib/joust/}), pinned: a file more or less fails the proof. */
    // #262 (the merge of #253 r12): bigmap, M4b's map support (MerkleMap claims), is a support module of this branch's project.
    static final List<String> SUPPORT_FILES = List.of("address", "auth", "bigmap", "bits", "bytes", "certs", "context", "crypto", "debug", "effects",
            "funds", "instance", "intents", "keyed", "ledger", "list", "map", "math", "objects", "payout", "purposes", "reads", "time", "value");

    /**
     * The built contracts' modules (each with its validator, {@code <VALIDATORS_DIR>/<m>/script.ak}, and
     * {@code <CONTRACTS_DIR>/<m>/types.ak, transitions.ak}), pinned.
     */
    static final List<String> CONTRACT_MODULES = List.of("addrs", "booth", "branches", "coins", "council", "counter2", "crowdfund", "dex",
            "escrow", "guards", "inbox", "kiosk", "oracle", "pledges", "pot", "probe", "ratio", "settle", "stall", "stash_reader", "stash",
            "std_bytes", "tipper", "tips", "treasury", "vault", "vectors", "wards");
    static final String CONTRACTS_DIR = "lib/org/julclang/state/examples/dsl";
    /** #262 (r28's module layout, Binding.validatorModule): the validators' directory, {@code validators/<package path>}. */
    static final String VALIDATORS_DIR = "validators/org/julclang/state/examples/dsl";

    /** The contracts' modules the relief is for (Coins and Dex). */
    static final Set<String> SCOPE = new TreeSet<>(AikenMutationTest.LITERAL_FALSE_CONTRACTS.stream().map(AikenParityTest::module).toList());

    /**
     * The reviewed sites of the support library ({@code file :: region}) holding a tracked name, each with the SHA-256 of
     * its blanked text, blank lines and trailing blanks left out ({@link #digest}; the same in both builds). A site more, a site less or a changed text fails the proof: review,
     * then re-pin. #253 r10 review: {@code effects.by_action} passes its own {@code staked} parameter, unchanged, to
     * {@code instance.is_state_address_of}, whose {@code if staked} arm holds the target's only call;
     * {@code effects.mint_matches} is tracked only through its {@code by_action: Int} parameter and calls neither
     * function; the objects, keyed and intents functions and the six tests are tracked, but no contract site names them.
     */
    static final Map<String, String> PINNED_LIBRARY_SITES = new TreeMap<>(Map.ofEntries(
            Map.entry("lib/joust/effects.ak :: fn by_action", "0b067109e0011c998fdfd30cc612fe8a4c22696264b8cbdb1fdea1fb73f756d7"),
            Map.entry("lib/joust/effects.ak :: fn mint_matches", "03b7baadd5b3bcec45002e1cf8d01c5890f09121a2522f8c32de6a28c7ca11ee"),
            Map.entry("lib/joust/effects.ak :: test mint_matches_fails_without_its_mint_redeemer", "d1b56bc4aff90ab66c6d82aa4699f0fe5e7d113c2ae7970fff6e74dd37790ab1"),
            Map.entry("lib/joust/instance.ak :: fn is_staked_state_address", "7c0e224a8b15f4de2d6557d620fa083a02a4362953c9dca3b98048b33c2d1ce7"),
            Map.entry("lib/joust/instance.ak :: fn is_state_address_of", "bce93a23b8dbb82feb394890d388b7aa5ce052629ed7f714840081a0c49edc73"),
            Map.entry("lib/joust/intents.ak :: fn in_batch", "6b0674ab5f6f1524db3dae3dc3a82e50f37588642e57e6dae6bec9109fd159e4"),
            Map.entry("lib/joust/keyed.ak :: fn head_created", "3ad6ce7132fbc65ef4e39203457ecd2c7d0c38885125a84c71ddbff697e7a33c"),
            Map.entry("lib/joust/keyed.ak :: fn neighbour", "7969ec09e36c8c4765b297142cffe4ce8e70e74ae145ebbd10a7b5fea0f30186"),
            Map.entry("lib/joust/objects.ak :: fn admitted_by", "a70520cb34d60f7d72950968de3964df43e59551421d225f03c3434b7c27c96b"),
            Map.entry("lib/joust/objects.ak :: fn arrives_here", "f14a836e63b75a8537d4db9b5bb3b6cc88dd59eda103240a94a86622a461fc73"),
            Map.entry("lib/joust/objects.ak :: fn arriving_value", "d4e2f3de19ab13e42afb8e069e41354b14d0ceaf5694e0f610af56d920290476"),
            Map.entry("lib/joust/objects.ak :: fn first_holding", "9fccac2f5b5fad873275043497995d345fea0be6383f672e011cd7b56e6c70ed"),
            Map.entry("lib/joust/objects.ak :: fn holds_one", "0a3e9c782a7047543e3019a8e79121ff4a106791521da3130f85a25d086166f3"),
            Map.entry("lib/joust/objects.ak :: fn shared_state", "82556acdd874777f73bac3c6819f47de4450e659109500a12c7a274bb0b5a2f8"),
            Map.entry("lib/joust/objects.ak :: test shared_state_fails_for_an_object_id", "115c73cb1fa93a5284e195bc3ed0f20be39fd88e537555eec26daca8b63d9c1b"),
            Map.entry("lib/joust/objects.ak :: test shared_state_fails_without_outputs", "072a1902856b778f65969b67d0ced46c1a9f2122a5e84d3e410716acd56704be"),
            Map.entry("lib/joust/objects.ak :: test shared_state_fails_without_the_instance", "e21298bdaa6ce7c545dd9085d69d8703725fd12038697c003e3e3c8b87f40a35"),
            Map.entry("lib/joust/objects.ak :: test shared_state_reads_the_reference_input_of_the_instance", "1dc6f41e341cfd863588e149bf0d9236df8f1e7ba718303bd1a6528e20aeac23")));

    /** The contracts' reviewed sites ({@code file :: region}): only these may hold a tracked name, as the allowed calls. */
    static final Set<String> PINNED_CONTRACT_SITES = new TreeSet<>(Set.of(VALIDATORS_DIR + "/coins/script.ak :: fn j__settle",
            VALIDATORS_DIR + "/coins/script.ak :: validator coins", VALIDATORS_DIR + "/dex/script.ak :: fn j__settle",
            VALIDATORS_DIR + "/dex/script.ak :: validator dex"));

    /** A top-level region of a file: its kind and name, the names it declares, and its blanked text. */
    record Region(String file, String key, Set<String> declares, String text) {
        String site() {
            return file + " :: " + key;
        }
    }

    static final Pattern START = Pattern.compile("(?m)^(?:pub\\s+)?(?:opaque\\s+)?(use|fn|const|type|test|bench|validator)\\b[ \\t]*([^\\s({=:<]*)");
    static final Pattern DECLARES = Pattern.compile("(?<![\\w.])(?:fn|const|as)\\s+([a-z_][\\w]*)");
    static final Pattern WORD = Pattern.compile("[A-Za-z_][\\w]*");

    /** The project's {@code .ak} files under {@code lib/} and {@code validators/}, by relative path, recursively. */
    static Map<String, String> files(Path project) {
        // #253 r11 C380: the whole project root (Aiken compiles env/ too), but the root's build output; a symbolic link is
        // an entry of its own (never followed), which no pinned set holds; aiken.toml is an entry too.
        var out = new TreeMap<String, String>();
        Path build = project.resolve("build");
        try (Stream<Path> s = Files.walk(project)) {
            for (Path f : s.filter(p -> !p.equals(project) && !p.startsWith(build)).toList()) {
                String rel = project.relativize(f).toString().replace('\\', '/');
                if (Files.isSymbolicLink(f)) out.put(SYMLINK + rel, "");
                else if (Files.isRegularFile(f) && (rel.endsWith(".ak") || rel.equals(TOML) || rel.equals(LOCK))) out.put(rel, Files.readString(f, StandardCharsets.UTF_8));
            }
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        // #253 r12 C381: build/packages is compiled too (a stdlib module may import a project module): its state is an entry.
        String packages = packagesProblem(project);
        out.put(PACKAGES, packages == null ? "ok" : packages);
        // #262 (#254 C141 on this branch): aiken.toml's version names the project's tree hash; it must be this project's.
        String version = versionProblem(project);
        out.put(VERSION, version == null ? "ok" : version);
        return out;
    }

    /** The entry of {@link #files} for aiken.toml's version: {@code ok}, or why it is not the project's own tree hash. */
    static final String VERSION = "<aiken.toml version>";

    /** The version line of the generated aiken.toml (#254 C141): {@code 0.0.0+<the project's tree hash>}. */
    static final Pattern VERSION_LINE = Pattern.compile("(?m)^version = \"0\\.0\\.0\\+([0-9a-f]{64})\"$");

    /**
     * #262: why {@code project}'s aiken.toml version is not {@code 0.0.0+<tree hash>} of the project as AikenProject
     * assembled it, or null: every regular file but the build output (plutus.json, and build/ outside build/packages),
     * aiken.toml with the version's placeholder ({@code AikenProject.build}). The version changes nothing compiled (Aiken
     * copies it into the blueprint's preamble), so the pinned aiken.toml leaves its hash out ({@link #tomlPinned}); this
     * check keeps it exact: it names the very files the proof reads.
     */
    static String versionProblem(Path project) {
        try {
            String toml = Files.readString(project.resolve(TOML), StandardCharsets.UTF_8);
            Matcher m = VERSION_LINE.matcher(toml);
            if (!m.find()) return "aiken.toml has no version 0.0.0+<tree hash>";
            var tree = new TreeMap<String, byte[]>();
            org.julclang.state.aiken.AikenResources.readDir(project).forEach((rel, bytes) -> {
                if (rel.equals("plutus.json") || (rel.startsWith("build/") && !rel.startsWith("build/packages/"))) return;
                tree.put(rel, bytes);
            });
            tree.put(TOML, (toml.substring(0, m.start(1)) + "0".repeat(64) + toml.substring(m.end(1))).getBytes(StandardCharsets.UTF_8));
            String hash = org.julclang.state.aiken.AikenResources.treeHash(tree);
            return hash.equals(m.group(1)) ? null : "aiken.toml's version " + m.group(1) + " is not the project's tree hash " + hash;
        } catch (IOException e) {
            return "aiken.toml cannot be read: " + e.getMessage();
        } catch (RuntimeException e) {
            return "the project's tree hash: " + e.getMessage();
        }
    }

    /** aiken.toml's text as pinned ({@link #toml}), the version's tree hash replaced by {@code <tree hash>} ({@link #versionProblem}). */
    static String tomlPinned(String text) {
        return VERSION_LINE.matcher(toml(text)).replaceFirst("version = \"0.0.0+<tree hash>\"");
    }

    /** The entry of {@link #files} for the build's packages: {@code ok}, or why they are not the pinned ones. */
    static final String PACKAGES = "<build/packages>";
    static final String LOCK = "aiken.lock";

    /** The generated build/packages/packages.toml, its whole-line comments and blank lines left out ({@link #toml}). */
    static final String PINNED_PACKAGES_TOML = String.join("\n", "[[packages]]", "name = \"aiken-lang/stdlib\"", "version = \"v3.0.0\"",
            "source = \"github\"");

    /** The generated aiken.lock, its whole-line comments and blank lines left out ({@link #toml}). */
    static final String PINNED_LOCK = String.join("\n", "[[requirements]]", "name = \"aiken-lang/stdlib\"", "version = \"v3.0.0\"",
            "source = \"github\"", "[[packages]]", "name = \"aiken-lang/stdlib\"", "version = \"v3.0.0\"", "requirements = []",
            "source = \"github\"", "[etags]");

    /**
     * #253 r12 C381: why {@code project}'s {@code build/packages} is not the pinned one, or null. It holds exactly
     * {@code packages.toml} (the pinned text) and the stdlib directory, no link, and the stdlib is the vendored one
     * ({@link org.julclang.state.aiken.AikenProject#checkStdlib}: the tree hash of every file in it, so no module more,
     * less or changed). Also run before each mutant's build (AikenMutationTest), whose project is a copy of this one.
     */
    static String packagesProblem(Path project) {
        Path dir = project.resolve("build/packages");
        try {
            if (Files.isSymbolicLink(project.resolve("build")) || Files.isSymbolicLink(dir) || !Files.isDirectory(dir, java.nio.file.LinkOption.NOFOLLOW_LINKS)) {
                return "build/packages is not a directory of its own";
            }
            var names = new TreeSet<String>();
            try (Stream<Path> s = Files.list(dir)) {
                for (Path p : s.toList()) {
                    if (Files.isSymbolicLink(p)) return "build/packages holds a symbolic link: " + p.getFileName();
                    names.add(p.getFileName().toString());
                }
            }
            if (!names.equals(new TreeSet<>(List.of("packages.toml", "aiken-lang-stdlib")))) return "build/packages holds " + names + ", not [aiken-lang-stdlib, packages.toml]";
            if (!Files.isRegularFile(dir.resolve("packages.toml"), java.nio.file.LinkOption.NOFOLLOW_LINKS)
                    || !toml(Files.readString(dir.resolve("packages.toml"), StandardCharsets.UTF_8)).equals(PINNED_PACKAGES_TOML)) {
                return "build/packages/packages.toml is not the pinned one";
            }
            org.julclang.state.aiken.AikenProject.checkStdlib(project);
            return null;
        } catch (IOException e) {
            return "build/packages cannot be read: " + e.getMessage();
        } catch (RuntimeException e) {
            return "build/packages: " + e.getMessage();
        }
    }

    /** The marker of a symbolic link among {@link #files} (no pinned file starts with it). */
    static final String SYMLINK = "<symlink> ";
    static final String TOML = "aiken.toml";

    /**
     * The generated aiken.toml, its whole-line comments and blank lines left out (the same in both builds; the trace
     * level is a command-line flag). Any other text (a field, a dependency or a source more or changed) fails the proof.
     */
    static final String PINNED_TOML = String.join("\n", "name = \"joust/contracts\"", "version = \"0.0.0+<tree hash>\"", "compiler = \"v1.1.23\"",
            "plutus = \"v3\"", "[[dependencies]]", "name = \"aiken-lang/stdlib\"", "version = \"v3.0.0\"", "source = \"github\"", "[config]");

    static String toml(String text) {
        var out = new ArrayList<String>();
        for (String line : text.split("\n", -1)) {
            String t = line.strip();
            if (!t.isEmpty() && !t.startsWith("#")) out.add(t);
        }
        return String.join("\n", out);
    }

    /**
     * #253 r11 C380: why {@code files} is not the pinned project (its file set, its aiken.toml), or null. {@link #provedReach}
     * and {@link #reliefProblem} prove nothing on any other.
     */
    static String projectProblem(Map<String, String> files) {
        var expected = expectedFiles();
        if (!files.keySet().equals(expected)) {
            var more = new TreeSet<>(files.keySet());
            more.removeAll(expected);
            var less = new TreeSet<>(expected);
            less.removeAll(files.keySet());
            return "the files are not the pinned ones (more " + more + ", missing " + less + ")";
        }
        if (!tomlPinned(files.get(TOML)).equals(PINNED_TOML)) return "aiken.toml is not the pinned one: " + tomlPinned(files.get(TOML)).replace("\n", " | ");
        if (!toml(files.get(LOCK)).equals(PINNED_LOCK)) return "aiken.lock is not the pinned one: " + toml(files.get(LOCK)).replace("\n", " | ");
        if (!"ok".equals(files.get(PACKAGES))) return files.get(PACKAGES);
        if (!"ok".equals(files.get(VERSION))) return files.get(VERSION);
        return null;
    }

    /** {@link #reach} on the pinned project only: on any other, nothing is proved. */
    static Reach provedReach(Map<String, String> files, String target) {
        String why = projectProblem(files);
        if (why != null) throw new AikenMutationTest.Unprovable(why);
        return reach(files, target);
    }

    /** The files a built contract's module owns: its validator, and its types and transitions. */
    static List<String> contractFiles(String module) {
        return List.of(validatorFile(module), CONTRACTS_DIR + "/" + module + "/types.ak", CONTRACTS_DIR + "/" + module + "/transitions.ak");
    }

    /** A built contract's validator file (r28's layout): {@code <VALIDATORS_DIR>/<module>/script.ak}. */
    static String validatorFile(String module) {
        return VALIDATORS_DIR + "/" + module + "/script.ak";
    }

    /** The pinned file set: the support files and every built contract's own. */
    static Set<String> expectedFiles() {
        var out = new TreeSet<String>();
        for (String f : SUPPORT_FILES) out.add("lib/joust/" + f + ".ak");
        for (String m : CONTRACT_MODULES) out.addAll(contractFiles(m));
        out.add(TOML);
        out.add(LOCK);
        out.add(PACKAGES);
        out.add(VERSION);
        return out;
    }

    /**
     * The scope of a name {@code file} declares: its own file for a validator module, else every file ({@code *}: a
     * library module, the contracts' types and transitions included, may be imported by any other). A validator module's
     * names are its own only because {@link #reach} first proves that no {@code use} names a validator module
     * ({@link #validatorImport}): Aiken itself allows one validator module to import another.
     */
    static String scopeOf(String file) {
        return file.startsWith("validators/") ? file : "*";
    }

    /** A file's top-level regions (its code before the first one must be blank). */
    static List<Region> regions(String file, String text) {
        String code = AikenMutationTest.code(text);
        Matcher m = START.matcher(code);
        var starts = new ArrayList<int[]>();
        var keys = new ArrayList<String>();
        while (m.find()) {
            starts.add(new int[]{m.start()});
            keys.add(m.group(1) + " " + m.group(2));
        }
        if (!(starts.isEmpty() ? code : code.substring(0, starts.get(0)[0])).isBlank()) {
            throw new AikenMutationTest.Unprovable(file + ": code before its first top-level item");
        }
        var out = new ArrayList<Region>();
        var seen = new java.util.HashSet<String>();
        for (int i = 0; i < starts.size(); i++) {
            int from = starts.get(i)[0], to = i + 1 < starts.size() ? starts.get(i + 1)[0] : code.length();
            String body = code.substring(from, to);
            String key = keys.get(i);
            // Two regions under one key (tests or uses may repeat a name): numbered, in order.
            String unique = key;
            for (int n = 2; !seen.add(unique); n++) unique = key + " #" + n;
            var declares = new LinkedHashSet<String>();
            Matcher d = DECLARES.matcher(body);
            while (d.find()) declares.add(d.group(1));
            out.add(new Region(file, unique, declares, body));
        }
        return out;
    }

    /** The words of a region's text. */
    static Set<String> words(String text) {
        var out = new java.util.HashSet<String>();
        Matcher w = WORD.matcher(text);
        while (w.find()) out.add(w.group());
        return out;
    }

    /** A {@code use} item's module path ({@code use} is a keyword in Aiken: no identifier is spelled so). */
    static final Pattern USE = Pattern.compile("(?<![\\w.])use\\s+([A-Za-z_][\\w/]*)");

    /**
     * #253 r10 (the coordinator's ruling): why some file imports a validator module, or null. Every {@code use} in every
     * file's code (comments and literals blanked; wherever it stands, indented or not) is read, and a module path that is
     * any validator module's ({@code validators/<path>.ak}) is one, whatever it then names: the guard is absolute.
     */
    static String validatorImport(Map<String, String> files) {
        var modules = new TreeSet<String>();
        for (String f : files.keySet()) if (f.startsWith("validators/") && f.endsWith(".ak")) modules.add(f.substring("validators/".length(), f.length() - 3));
        for (var e : files.entrySet()) {
            if (!e.getKey().endsWith(".ak")) continue;
            Matcher m = USE.matcher(AikenMutationTest.code(e.getValue()));
            while (m.find()) {
                if (modules.contains(m.group(1))) return e.getKey() + " imports the validator module " + m.group(1)
                        + " (a validator module's names are its own only while no use names one)";
            }
        }
        return null;
    }

    /**
     * The tracked names from {@code target} ({@code scope|name}, {@link #scopeOf}), and the sites (regions holding one):
     * the closure over every region.
     */
    record Reach(Set<String> names, List<Region> sites) {
        /** Whether {@code word}, in {@code file}, is a tracked name there. */
        boolean tracked(String file, String word) {
            return names.contains("*|" + word) || names.contains(file + "|" + word);
        }

        /** The contracts' modules with a site in one of their files. */
        Set<String> reachedBy() {
            var files = new java.util.HashSet<String>();
            for (Region r : sites) files.add(r.file());
            var out = new TreeSet<String>();
            for (String m : CONTRACT_MODULES) if (contractFiles(m).stream().anyMatch(files::contains)) out.add(m);
            return out;
        }
    }

    static Reach reach(Map<String, String> files, String target) {
        String imported = validatorImport(files);
        if (imported != null) throw new AikenMutationTest.Unprovable(imported);
        var all = new ArrayList<Region>();
        files.forEach((f, t) -> {
            if (f.endsWith(".ak")) all.addAll(regions(f, t));
        });
        var names = new TreeSet<String>(List.of("*|" + target));
        var words = new LinkedHashMap<Region, Set<String>>();
        for (Region r : all) words.put(r, words(r.text()));
        var probe = new Reach(names, List.of());
        boolean grew = true;
        while (grew) {
            grew = false;
            for (Region r : all) {
                if (words.get(r).stream().noneMatch(w -> probe.tracked(r.file(), w))) continue;
                for (String n : r.declares()) grew |= names.add(scopeOf(r.file()) + "|" + n);
            }
        }
        var sites = all.stream().filter(r -> words.get(r).stream().anyMatch(w -> probe.tracked(r.file(), w))).toList();
        return new Reach(names, sites);
    }

    /** The SHA-256 of a region's blanked text, hex. */
    static String digest(Region r) {
        // Every code token and line kept; only what blanking leaves of a comment goes (trailing blanks, blank lines).
        var code = new StringBuilder();
        for (String line : r.text().split("\n", -1)) {
            String kept = line.stripTrailing();
            if (!kept.isEmpty()) code.append(kept).append('\n');
        }
        try {
            return HexFormat.of().formatHex(java.security.MessageDigest.getInstance("SHA-256").digest(code.toString().getBytes(StandardCharsets.UTF_8)));
        } catch (java.security.NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    /** The support library's sites with their digests (for the pins), from {@code reach}. */
    static Map<String, String> librarySites(Reach reach) {
        var out = new TreeMap<String, String>();
        for (Region r : reach.sites()) if (r.file().startsWith("lib/joust/")) out.put(r.site(), digest(r));
        return out;
    }

    /** The contracts' sites, from {@code reach}. */
    static Set<String> contractSites(Reach reach) {
        var out = new TreeSet<String>();
        for (Region r : reach.sites()) if (!r.file().startsWith("lib/joust/")) out.add(r.site());
        return out;
    }

    /**
     * Why the relief does not hold on the project's {@code files}, or null when it holds. Never throws: what cannot be proved is a reason.
     */
    static String reliefProblem(Map<String, String> files) {
        try {
            String project = projectProblem(files);
            if (project != null) return project;
            Reach reach = reach(files, TARGET);
            var lib = librarySites(reach);
            if (!lib.equals(PINNED_LIBRARY_SITES)) return "the support library's sites are not the pinned ones: " + diff(PINNED_LIBRARY_SITES, lib);
            var by = reach.reachedBy();
            if (!by.equals(SCOPE)) return "the contracts reaching the target are " + by + ", not " + SCOPE;
            var sites = contractSites(reach);
            if (!sites.equals(PINNED_CONTRACT_SITES)) return "the contracts' sites are not the pinned ones: " + diff(PINNED_CONTRACT_SITES, sites);
            for (Region r : reach.sites()) {
                if (r.file().startsWith("lib/joust/")) continue;
                String bad = disallowed(r, reach);
                if (bad != null) return r.site() + ": " + bad;
            }
            return null;
        } catch (AikenMutationTest.Unprovable e) {
            return "not proved: " + e.getMessage();
        }
    }

    static String diff(Map<String, String> pinned, Map<String, String> actual) {
        var out = new ArrayList<String>();
        for (var e : actual.entrySet()) {
            String p = pinned.get(e.getKey());
            if (p == null) out.add("new " + e.getKey() + " " + e.getValue());
            else if (!p.equals(e.getValue())) out.add("changed " + e.getKey() + " " + e.getValue());
        }
        for (String k : pinned.keySet()) if (!actual.containsKey(k)) out.add("gone " + k);
        return out.toString();
    }

    static String diff(Set<String> pinned, Set<String> actual) {
        var more = new TreeSet<>(actual);
        more.removeAll(pinned);
        var less = new TreeSet<>(pinned);
        less.removeAll(actual);
        return "new " + more + ", gone " + less;
    }

    /**
     * The first tracked occurrence in a contract's site that is not an allowed call, or null: {@code effects.by_action(}
     * whose last top-level argument is the literal {@code False}, or {@code effects.mint_matches(}.
     */
    static String disallowed(Region r, Reach reach) {
        String t = r.text();
        Matcher w = WORD.matcher(t);
        while (w.find()) {
            String name = w.group();
            if (!reach.tracked(r.file(), name)) continue;
            // A name of this validator file's own (no library name of that spelling is tracked): its declaration and its
            // uses; its region is a site of its own, checked here too.
            if (!reach.names().contains("*|" + name)) continue;
            int at = w.start();
            int q = at - "effects.".length();
            boolean qualified = q >= 0 && t.startsWith("effects.", q)
                    && (q == 0 || !(Character.isLetterOrDigit(t.charAt(q - 1)) || t.charAt(q - 1) == '_' || t.charAt(q - 1) == '.'));
            if (!qualified || !(name.equals("by_action") || name.equals("mint_matches"))) return "a reference to " + name + " other than an allowed call";
            if (w.end() >= t.length() || t.charAt(w.end()) != '(') return name + " not called";
            List<String> args = arguments(t, w.end());
            if (args == null) return name + ": an argument list the proof cannot read";
            if (name.equals("by_action") && (args.isEmpty() || !args.get(args.size() - 1).equals("False"))) {
                return "effects.by_action whose staked argument is not the literal False: " + args;
            }
        }
        return null;
    }

    /** The top-level arguments of the call whose parenthesis opens at {@code open}, stripped (a trailing comma dropped), or null. */
    static List<String> arguments(String t, int open) {
        var out = new ArrayList<String>();
        int depth = 0, from = open + 1;
        for (int i = open; i < t.length(); i++) {
            char c = t.charAt(i);
            if (c == '(' || c == '[' || c == '{') depth++;
            else if (c == ')' || c == ']' || c == '}') {
                depth--;
                if (depth == 0) {
                    String last = t.substring(from, i).strip();
                    if (!last.isEmpty()) out.add(last);
                    return out;
                }
            } else if (c == ',' && depth == 1) {
                out.add(t.substring(from, i).strip());
                from = i + 1;
            }
        }
        return null;
    }
}
