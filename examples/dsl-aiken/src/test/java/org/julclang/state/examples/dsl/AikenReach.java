package org.julclang.state.examples.dsl;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

/**
 * #244 r12 C173: which functions of an Aiken project a validator reaches, across modules and import aliases. Every module
 * under {@code lib/} is read: its functions and constants, and its imports ({@code use a/b}, {@code use a/b as x},
 * {@code use a/b.{f, T}}). A definition reaches every function it names, called or passed as a value (a name, not only
 * {@code name(}), after a spread too ({@code ..f(a)}, C179), in its own module, through an alias ({@code x.f}) or by an
 * unqualified import ({@code f}); a root (a validator's or transitions module's text) reaches the closure.
 * <p>
 * Over-approximating is the safe direction (a function counted as reached loses a pin's exemption: the survivor fails).
 * What the reader cannot resolve, it refuses: an import of a project path with no module, or a qualified lower-case name
 * a project module does not define, throws (reachability not established: no exemption).
 */
final class AikenReach {

    /** Standard-library roots: their functions cannot name a project function (a project function passed to one is named here). */
    private static final List<String> STDLIB = List.of("aiken/", "cardano/");

    private static final Pattern START = Pattern.compile(
            "(?m)^(?:pub\\s+)?(?:opaque\\s+)?(fn|const|type|test|bench|validator|use)\\b[ \\t]*(\\w*)");
    private static final Pattern USE = Pattern.compile(
            "(?m)^use\\s+([\\w/]+)(?:\\.\\{([^}]*)\\})?(?:\\s+as\\s+(\\w+))?");
    private static final Pattern NAME = Pattern.compile("(?<![\\w.])([a-z_]\\w*)(?:\\s*\\.\\s*([a-z_]\\w*))?");

    /** A module's definitions (functions and constants: name -> body) and imports. */
    record Module(Map<String, String> defs, Map<String, String> aliases, Map<String, String> unqualified) {}

    private final Map<String, Module> modules;

    private AikenReach(Map<String, Module> modules) {
        this.modules = modules;
    }

    /** Every module under the project's {@code lib/}, by its path ({@code joust/instance}). */
    static AikenReach of(Path project) {
        var texts = new LinkedHashMap<String, String>();
        Path lib = project.resolve("lib");
        try (Stream<Path> s = Files.walk(lib)) {
            for (Path p : s.filter(f -> f.toString().endsWith(".ak")).sorted().toList()) {
                String rel = lib.relativize(p).toString().replace('\\', '/');
                texts.put(rel.substring(0, rel.length() - 3), Files.readString(p));
            }
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        return of(texts);
    }

    /** The modules' texts by path. */
    static AikenReach of(Map<String, String> texts) {
        var modules = new LinkedHashMap<String, Module>();
        for (var e : texts.entrySet()) modules.put(e.getKey(), parse(e.getKey(), e.getValue(), texts.keySet()));
        return new AikenReach(modules);
    }

    private static Module parse(String path, String text, Set<String> known) {
        String code = uncommented(text);
        var aliases = new HashMap<String, String>();
        var unqualified = new HashMap<String, String>();
        Matcher u = USE.matcher(code);
        while (u.find()) {
            String target = u.group(1);
            if (STDLIB.stream().anyMatch(target::startsWith)) continue;
            if (!known.contains(target)) {
                throw new IllegalStateException("reachability not established: " + path + " imports " + target + ", no module of the project");
            }
            aliases.put(u.group(3) != null ? u.group(3) : target.substring(target.lastIndexOf('/') + 1), target);
            if (u.group(2) != null) {
                for (String n : u.group(2).split(",")) {
                    String name = n.strip().split("\\s+as\\s+")[0].strip();
                    String local = n.strip().contains(" as ") ? n.strip().split("\\s+as\\s+")[1].strip() : name;
                    if (!name.isEmpty() && Character.isLowerCase(name.charAt(0))) unqualified.put(local, target + "." + name);
                }
            }
        }
        var defs = new LinkedHashMap<String, String>();
        Matcher d = START.matcher(code);
        var starts = new java.util.ArrayList<int[]>();
        var kinds = new java.util.ArrayList<String[]>();
        while (d.find()) {
            starts.add(new int[]{d.start(), d.end()});
            kinds.add(new String[]{d.group(1), d.group(2)});
        }
        for (int i = 0; i < starts.size(); i++) {
            String kind = kinds.get(i)[0];
            if (!kind.equals("fn") && !kind.equals("const")) continue;
            int end = i + 1 < starts.size() ? starts.get(i + 1)[0] : code.length();
            defs.put(kinds.get(i)[1], code.substring(starts.get(i)[1], end));
        }
        return new Module(defs, aliases, unqualified);
    }

    /** The text without comment lines (a doc comment above the next definition falls in this one's text). */
    private static String uncommented(String text) {
        return String.join("\n", text.lines().filter(l -> !l.strip().startsWith("//")).toList());
    }

    /**
     * Aiken's spread ({@code ..}: {@code [x, ..f(a)]}, {@code [a, ..rest]}, {@code T { ..base, f: v }}, {@code T { a, .. }})
     * is not a qualified name's dot: #244 r13 C179 (Codex r11) found a name after {@code ..} dropped. Each {@code ..} reads
     * as a separator, so the name after it is read like any other.
     */
    static String spreadApart(String body) {
        return body.replace("..", "  ");
    }

    /** The definitions ({@code module.fn}) a body of {@code module} names; a root's module is its importer's view. */
    private Set<String> named(Module m, String module, String body) {
        var out = new LinkedHashSet<String>();
        Matcher n = NAME.matcher(spreadApart(body));
        while (n.find()) {
            String a = n.group(1), b = n.group(2);
            if (b != null && m.aliases().containsKey(a)) {
                String target = m.aliases().get(a);
                if (!modules.get(target).defs().containsKey(b)) {
                    // #253 r5 C194: a local of the alias's name (let funds = ...; funds.deposits) shadows the module: a.b is
                    // the local's field. Only a let or expect binding of exactly that name in this body counts; anything else
                    // still refuses (fail closed). The module's own names a.f stay reached (over-approximating: safe).
                    if (bindsLocal(body, a)) continue;
                    throw new IllegalStateException("reachability not established: " + module + " names " + a + "." + b
                            + ", which " + target + " does not define");
                }
                out.add(target + "." + b);
                continue;
            }
            if (module != null && modules.containsKey(module) && modules.get(module).defs().containsKey(a)) out.add(module + "." + a);
            if (m.unqualified().containsKey(a)) out.add(m.unqualified().get(a));
            // A local helper of a root (a validator's own fn) is part of the root's text: named there already.
        }
        return out;
    }

    /**
     * Whether {@code body} binds a local named {@code name}: {@code let name} or {@code expect name} (optionally typed), or a
     * parameter of a function the body declares ({@code fn f(name: T)}, {@code fn f(label name: T)}, {@code fn(name)}), or
     * of the definition itself (a module definition's text starts at its parameter list), as the M2 transitions take
     * {@code funds: Funds}.
     */
    static boolean bindsLocal(String body, String name) {
        if (Pattern.compile("(?<![\\w.])(?:let|expect)\\s+" + Pattern.quote(name) + "\\s*[:=]").matcher(body).find()) return true;
        // A module's definition text starts at its parameter list (START ends after the name): that list, or a nested fn's.
        Matcher header = Pattern.compile("(?:\\A\\s*|(?<![\\w.])fn\\s*\\w*\\s*)\\(([^)]*)\\)").matcher(body);
        while (header.find()) {
            for (String p : header.group(1).split(",")) {
                String binder = p.split(":", 2)[0].strip();
                String[] words = binder.split("\\s+");
                if (words.length >= 1 && words.length <= 2 && words[words.length - 1].equals(name)) return true;
            }
        }
        return false;
    }

    /** The definitions the roots reach (each root a whole text, read with its own imports), as {@code module.fn}. */
    Set<String> from(List<String> roots) {
        var seen = new LinkedHashSet<String>();
        var queue = new ArrayDeque<String>();
        for (String root : roots) {
            Module m = parse("(root)", root, modules.keySet());
            Module own = new Module(m.defs(), m.aliases(), m.unqualified());
            for (String d : named(own, null, root)) if (seen.add(d)) queue.add(d);
        }
        while (!queue.isEmpty()) {
            String d = queue.poll();
            int dot = d.lastIndexOf('.');
            String module = d.substring(0, dot);
            Module m = modules.get(module);
            for (String next : named(m, module, m.defs().get(d.substring(dot + 1)))) if (seen.add(next)) queue.add(next);
        }
        return seen;
    }

    /** Whether the roots reach {@code module.fn}. */
    boolean reaches(List<String> roots, String module, String fn) {
        if (!modules.containsKey(module) || !modules.get(module).defs().containsKey(fn)) {
            throw new IllegalStateException("reachability not established: no function " + module + "." + fn);
        }
        return from(roots).contains(module + "." + fn);
    }
}
