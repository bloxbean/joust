package org.julclang.state.dsl.v2;

import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.julclang.state.dsl.JscException;
import java.io.IOException;
import java.nio.file.*;
import java.util.*;

/** JVM-only runner. Uses the matching DSL version on the same classpath. */
public final class ProofMain {
    static final ObjectMapper JSON = new ObjectMapper()
            .enable(JsonParser.Feature.STRICT_DUPLICATE_DETECTION)
            .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS);
    private final List<Path> roots = new ArrayList<>();
    private final Set<String> selected = new LinkedHashSet<>();
    private final Map<String, Object> report = new LinkedHashMap<>();
    private final Map<String, List<String>> inventory = new TreeMap<>();
    private final Map<String, String> hashes = new TreeMap<>();
    private final Map<String,List<String>> excluded = new TreeMap<>();
    private final Map<String, Map<String,String>> coverage = new TreeMap<>();
    private String solverVersion;
    private final Set<String> contracts = new TreeSet<>();
    private final Map<String,Object> candidates = new TreeMap<>();
    private final List<Map<String,Object>> rows = new ArrayList<>();
    private final Map<String,String> files = new TreeMap<>();
    private Path out = Path.of("build/joust/verification"), expected, artifacts, irRoot, lock, builtSources;
    private String classpath = System.getProperty("java.class.path");
    private boolean high;

    private ProofMain(List<String> args) {
        var seen = new HashSet<String>();
        var it = args.iterator();
        while (it.hasNext()) {
            String flag = it.next();
            if (!it.hasNext()) throw new IllegalArgumentException("missing value for " + flag);
            String value = it.next();
            if (!seen.add(flag) && !flag.equals("--src") && !flag.equals("--property"))
                throw new IllegalArgumentException("duplicate option " + flag);
            switch (flag) {
                case "--src" -> roots.add(Path.of(value));
                case "--out" -> out = Path.of(value);
                case "--expected" -> expected = Path.of(value);
                case "--artifacts" -> artifacts = Path.of(value);
                case "--built-sources" -> builtSources = Path.of(value);
                case "--ir-root" -> irRoot = Path.of(value);
                case "--lock" -> lock = Path.of(value);
                case "--classpath" -> classpath = value;
                case "--property" -> {
                    if (!selected.add(value)) throw new IllegalArgumentException("duplicate selection " + value);
                }
                case "--assurance" -> {
                    if (!value.equals("high")) throw new IllegalArgumentException("expected --assurance high");
                    high = true;
                }
                case "--backend" -> {
                    if (!value.equals("z3")) throw new IllegalArgumentException("expected --backend z3");
                }
                default -> throw new IllegalArgumentException("unknown option " + flag);
            }
        }
        if (roots.isEmpty()) roots.add(Path.of("contracts"));
        report.put("schema", 2);
        report.put("routeCoverage", coverage);
        report.put("javaFeature", Runtime.version().feature());
        report.put("jdk", Runtime.version().toString());
        report.put("runner", Objects.toString(ProofMain.class.getPackage().getImplementationVersion(), "workspace"));
        report.put("candidates", candidates);
        report.put("selected", selected);
        report.put("selection", selected.isEmpty() ? "declared" : "filtered");
        report.put("assurance", high ? "high" : "source");
        report.put("sources", hashes);
        report.put("contracts", contracts);
        report.put("inventory", inventory);
        report.put("excludedRoutes", excluded);
        report.put("reachability", "arbitrary typed inputs, no reachability or ledger acceptance claim");
        report.put("results", rows);
        report.put("domain", "JSC and attributed Java direct calls, typed inputs, mathematical integers, content keys, pre-output-check transitions");
        report.put("environment", "28-byte keys, declared payouts only, route assumptions listed per source obligation");
        report.put("limits", Map.of("solverMs",5000,"memoryMiB",256,"wallMs",10000,"queryBytes",1048576));
    }

    public static void main(String[] args) {
        try {
            if (!run(List.of(args))) System.exit(1);
        } catch (Exception e) {
            System.err.println("joust verify: " + e.getMessage());
            System.exit(2);
        }
    }

    static boolean run(List<String> args) throws IOException {
        return new ProofMain(args).verify();
    }

    private void read(Path src) throws IOException {
        if (!Files.isDirectory(src)) throw new IllegalArgumentException("missing source directory " + src);
        try (var walk = Files.walk(src)) {
            for (Path path : walk.sorted().toList()) {
                if (Files.isSymbolicLink(path)) throw new IllegalArgumentException("symbolic link in verification inputs " + path);
                if (!Files.isRegularFile(path)) continue;
                String id = src.relativize(path).toString().replace('\\','/');
                if (!id.endsWith(".jsc") && !id.endsWith(".java") && !id.endsWith(".abi.json") && !id.equals("joust.lock")) continue;
                String text = Files.readString(path);
                if (files.put(id, text) != null) throw new IllegalStateException("duplicate source " + id);
                hashes.put(id, IrJson.sourceHash(text));
            }
        }
    }

    // Translation coverage is independent of property selection and solver verdicts.
    private static Map<String,String> routes(Ir.Program p) {
        var routes = new TreeMap<String,String>();
        for (var m : p.methods()) {
            if (!m.kind().createsInstance() && m.kind() != Ir.Kind.ACTION) continue;
            try {
                var s = new Symbolic(p, m);
                s.execute();
                s.outputFilters();
                routes.put(m.name(), "modeled");
            } catch (Symbolic.Unsupported e) {
                routes.put(m.name(), "unsupported: " + e.getMessage());
            }
        }
        return routes;
    }

    private void check(String id, Ir.Program p) {
        String name = p.pkg() + "." + p.name();
        if (!contracts.add(name)) throw new IllegalStateException("duplicate contract " + name);
        excluded.put(name, p.methods().stream().filter(m -> !m.kind().createsInstance() && m.kind() != Ir.Kind.ACTION)
                .map(m -> m.kind() + " " + m.name()).toList());
        Candidate candidate = null;
        String error = null;
        boolean attempted = false;
        for (var claim : Obligations.claims(p)) {
            var routes = Obligations.routes(p, claim);
            if (inventory.put(claim.id(), routes.stream().map(Ir.Method::name).toList()) != null)
                throw new IllegalStateException("duplicate property " + claim.id());
            if (selected.isEmpty() ? !claim.explicit() : !selected.contains(claim.id())) continue;
            coverage.computeIfAbsent(name, ignored -> routes(p));
            if (!attempted && artifacts != null) {
                attempted = true;
                try {
                    candidate = Candidate.read(artifacts, p.name(), p.pkg(), p.params() != null, p.libraries());
                    candidates.put(name, candidate.identity());
                } catch (IOException | RuntimeException failure) {
                    error = failure.toString();
                    candidates.put(name, Map.of("error", error));
                    report.put("error", "invalid candidate for " + name + ": " + error);
                }
            }
            for (var route : routes) {
                var row = new Obligations(solverVersion).check(p, claim, route, hashes.get(id));
                row.put("file", id);
                row.put("frontend", id.endsWith(".java") ? "javac" : "jsc");
                row.put("replaySubject", id.endsWith(".java") ? "attributed Java projection" : "JSC interpreter");
                rows.add(row);
                if (high) {
                    var exact = new LinkedHashMap<String,Object>();
                    for (String key : List.of("id","file","line","column","route","routeLine")) exact.put(key, row.get(key));
                    exact.put("subject", "artifact");
                    exact.put("backend", candidate == null ? "unknown" : candidate.identity().get("backend"));
                    boolean mint = route.kind().createsInstance();
                    exact.put("goal", mint ? "creation" : claim.action() == null ? "output enforcement" : "accepted spend");
                    exact.put("status", "UNSUPPORTED");
                    exact.put("reason", "aiken".equals(exact.get("backend")) ? "no reviewed Aiken validator proof"
                            : p.params() != null ? "unapplied template" : mint ? "no reviewed mint mapping"
                            : "no reviewed spend proof for this validator and source property");
                    try {
                        if (candidate == null) throw new IllegalArgumentException(error == null ? "missing build artifacts" : error);
                        candidate.dispatch(exact, route.name(), mint);
                    } catch (RuntimeException failure) {
                        exact.put("status", "ERROR");
                        exact.put("reason", failure.toString());
                    }
                    rows.add(exact);
                }
            }
        }
    }

    // A successful normal build may rely on a Java or package library unavailable in the proof
    // runtime. Index such files for a partial run, but never solve against an unchecked body.
    private void indexOnly(String name, Syntax.Contract c) {
        if (!contracts.add(name)) throw new IllegalStateException("duplicate contract " + name);
        var writers = c.methods().stream().filter(m -> switch (m.kind()) {
            case INIT, MIGRATE, ACTION -> true;
            default -> false;
        }).map(Syntax.Method::name).toList();
        for (var inv : c.invariants())
            if (inv.on() == null) inventory.put(name + "/invariant/" + inv.name(), writers);
        for (var proof : c.proofs()) {
            if (proof.action() == null) inventory.put(name + "/invariant/" + proof.name(), writers);
            else inventory.put(name + "/action/" + proof.action() + "/" + proof.name(), List.of(proof.action()));
        }
        excluded.put(name, List.of("outside selection, declarations only"));
    }

    private void checkBuildInputs() throws IOException {
        if (builtSources == null) return;
        var compiled = new TreeMap<String,String>();
        for (String kind : irRoot == null ? List.of("java") : List.of("java", "jsc")) {
            for (String line : Files.readAllLines(builtSources.resolve(kind + ".sha256"))) {
                String[] parts = line.split(" ", 2);
                String id = new String(Base64.getDecoder().decode(parts[1]), java.nio.charset.StandardCharsets.UTF_8);
                if (compiled.put(id, parts[0]) != null) throw new IllegalStateException("duplicate compiled input " + id);
            }
        }
        var ids = new TreeSet<>(compiled.keySet());
        ids.addAll(hashes.keySet());
        for (String id : ids) if (!Objects.equals(compiled.get(id), hashes.get(id)))
            throw new IllegalStateException("source differs from compiled inputs: " + id + ". Rebuild before verifying.");
    }

    private void analyze() throws IOException {
        try (var version = ProofMain.class.getResourceAsStream("proof-julc-version.txt")) {
            if (version == null) throw new IOException("missing proof runner version metadata");
            report.put("julc", new String(version.readAllBytes(), java.nio.charset.StandardCharsets.UTF_8).strip());
        }
        solverVersion = Z3.version();
        report.put("z3", solverVersion);
        for (Path root : roots) read(root);
        if (lock != null) {
            if (Files.isSymbolicLink(lock) || hashes.putIfAbsent("joust.lock", IrJson.sourceHash(Files.readString(lock))) != null)
                throw new IllegalStateException("ambiguous library lock");
        }
        // From here onward both frontends use only the checked, in-memory text.
        checkBuildInputs();
        var modules = JscModules.of(files);
        for (var file : files.entrySet()) {
            String id = file.getKey(), text = file.getValue();
            if (!id.endsWith(".jsc")) continue;
            try {
                if (JscV2.isLibrary(text)) continue;
                var header = Parser.header(text);
                String name = header.pkg() + "." + header.contract();
                if (irRoot != null) {
                    var exported = irRoot.resolve(name.replace('.', '/') + ".ir.json");
                    if (!hashes.get(id).equals(IrJson.sourceHashOf(Files.readString(exported))))
                        throw new IllegalStateException("source differs from compiled JSC: " + id);
                }
                Ir.Program checked;
                try {
                    checked = JscV2.check(text, Path.of(id).getFileName().toString(), id, modules, JavaLibraries.NONE, null);
                } catch (JscException unsupported) {
                    var parsed = Parser.parse(text);
                    if (parsed.imports().isEmpty() || (selected.isEmpty() ? !parsed.contract().proofs().isEmpty()
                            : selected.stream().anyMatch(k -> k.startsWith(name + "/")))) throw unsupported;
                    indexOnly(name, parsed.contract());
                    continue;
                }
                if (irRoot != null) {
                    var exported = JSON.readTree(irRoot.resolve(name.replace('.', '/') + ".ir.json").toFile());
                    var current = JSON.readTree(IrJson.write(checked, hashes.get(id)));
                    if (!exported.path("libraries").equals(current.path("libraries")))
                        throw new IllegalStateException("imported libraries differ from compiled JSC: " + id);
                }
                check(id, checked);
            } catch (JscException e) {
                throw new IllegalArgumentException(e.format(id), e);
            }
        }
        String cp = artifacts == null ? classpath : classpath + java.io.File.pathSeparator + artifacts;
        JavaProofs.analyze(files, cp, selected, this::check);
        for (String key : selected)
            if (!inventory.containsKey(key)) throw new IllegalArgumentException("unknown property " + key);
        if (rows.isEmpty()) throw new IllegalArgumentException("no verification requests selected");
    }

    private void evidence(Path run) throws IOException {
        var policy = new TreeMap<String,Object>();
        for (String key : List.of("schema","javaFeature","julc","candidates","inventory","excludedRoutes","routeCoverage","domain","environment","limits","assurance","sources","z3","selection","selected"))
            policy.put(key, report.get(key));
        var checks = new ArrayList<Object>();
        for (var row : rows) {
            var key = new TreeMap<String,Object>();
            for (String field : List.of("id","route","subject","goal","backend","status")) key.put(field, row.get(field));
            if (row.containsKey("queries")) {
                String hash = IrJson.sourceHash(JSON.writeValueAsString(row.get("queries")));
                row.put("querySha256", hash);
                key.put("querySha256", hash);
                key.put("assumptions", row.get("assumptions"));
            } else {
                key.put("purpose", row.get("purpose"));
                key.put("dispatch", row.get("dispatch"));
            }
            checks.add(key);
        }
        policy.put("checks", checks);
        // Review and copy separately. A verification invocation never updates the expected file.
        JSON.writerWithDefaultPrettyPrinter().writeValue(run.resolve("inventory.json").toFile(), policy);
        if (expected != null && !JSON.readTree(expected.toFile()).equals(JSON.valueToTree(policy)))
            throw new IllegalStateException("verification inventory differs from " + expected);
    }

    private boolean verify() throws IOException {
        Files.createDirectories(out);
        var run = Files.createTempDirectory(out, "run-");
        long start = System.nanoTime();
        try {
            analyze();
            evidence(run);
        } catch (RuntimeException | IOException e) {
            report.put("error", e.toString());
            System.err.println("joust verify: " + e);
        }
        boolean ok = !report.containsKey("error") && !rows.isEmpty();
        var properties = new TreeMap<String,Boolean>();
        for (var r : rows) {
            boolean pass = "source".equals(r.get("subject")) && "MODEL-VALID".equals(r.get("status"));
            properties.merge((String)r.get("id"), pass, Boolean::logicalAnd);
            ok &= pass;
            System.out.printf("%s:%s %s %s [%s] %s/%s %s%n", r.get("file"), r.get("line"), r.get("status"),
                    r.get("id"), r.get("route"), r.get("subject"), r.get("goal"), r.getOrDefault("reason", ""));
            if (r.get("assumptions") instanceof List<?> facts) System.out.println("  Assumes " + String.join(", ",
                    facts.stream().map(Object::toString).toList()));
            if (r.get("witness") instanceof Map<?,?> values) {
                values.forEach((name,value) -> System.out.println("  " + name + " = " + value));
                if (r.get("replay") instanceof Map<?,?> replay) System.out.println("  Full call " + replay.get("call"));
            }
        }
        System.out.println("Source-model preview (" + (selected.isEmpty() ? "declared properties" : "partial selection")
                + "). No proof of compiled validators or ledger acceptance.");
        coverage.forEach((name, routes) -> {
            long count = routes.values().stream().filter("modeled"::equals).count();
            System.out.printf("%s: %d/%d direct routes modeled (translation only)%n", name, count, routes.size());
            routes.forEach((route, reason) -> {
                if (!reason.equals("modeled")) System.out.println("  " + route + " " + reason);
            });
            if (!excluded.get(name).isEmpty()) System.out.println("  Excluded: " + String.join(", ", excluded.get(name)));
        });
        report.put("propertyPassed", properties);
        report.put("passed", ok);
        report.put("elapsedMs", (System.nanoTime() - start) / 1000000);
        Path tmp = run.resolve("pending.json"), done = run.resolve("report.json");
        JSON.writerWithDefaultPrettyPrinter().writeValue(tmp.toFile(), report);
        Files.move(tmp, done, StandardCopyOption.ATOMIC_MOVE);
        System.out.println("Verification report " + done);
        return ok;
    }
}
