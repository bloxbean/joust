package org.julclang.state.processor;

import org.julclang.state.aiken.AikenException;
import org.julclang.state.processor.gen.AikenBindingReader;
import org.junit.jupiter.api.Test;

import javax.annotation.processing.AbstractProcessor;
import javax.annotation.processing.RoundEnvironment;
import javax.lang.model.SourceVersion;
import javax.lang.model.element.TypeElement;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.function.Function;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Review C4/R4 on #242: {@link AikenContracts#prepare} (through the public {@link AikenContracts#generate}) and
 * {@link AikenContracts#project} enforce the dsl's modules themselves, whatever a host passes: both modules present,
 * nothing else, each the one the binding was written with. A null, incomplete, padded or stale map is refused (JSC1405),
 * never a contract prepared without its module checks.
 */
class AikenContractsModulesTest {

    /** The marked Counter2 fixture: its Java, its binding (bytes and parsed) and its two modules, as generateJsc writes them. */
    record Fixture(String java, byte[] bindingBytes, AikenBindingReader.Binding binding, Map<String, byte[]> modules) {}

    static Fixture fixture() throws Exception {
        return fixture(s -> s, s -> s);
    }

    /** The fixture with its Java and its transitions module edited by {@code java} and {@code transitions} (consistently). */
    static Fixture fixture(java.util.function.UnaryOperator<String> java, java.util.function.UnaryOperator<String> transitions) throws Exception {
        Path emitted = AikenTestSupport.tempDir("joust-aiken-modules-");
        String text = java.apply(AikenTestSupport.fixture("counter2", emitted, b -> b, t -> t, transitions));
        byte[] bytes = Files.readAllBytes(emitted.resolve(AikenBindingReader.path("t.aiken.Counter2")));
        var binding = AikenBindingReader.parse(bytes);
        var modules = new TreeMap<String, byte[]>();
        for (String p : List.of(binding.typesPath(), binding.transitionsPath())) modules.put(p, Files.readAllBytes(emitted.resolve(p)));
        return new Fixture(text, bytes, binding, modules);
    }

    /**
     * Runs {@link AikenContracts#generate} on the fixture's contract inside javac with each map of {@code maps}, and
     * returns what each did: "ok" or the refusal's code and message.
     */
    static Map<String, String> generate(Fixture f, Map<String, Function<Map<String, byte[]>, Map<String, byte[]>>> maps) {
        return generate(f.java(), f.bindingBytes(), f.modules(), maps);
    }

    /** As above, for {@code java} with the binding {@code bindingBytes} and the modules {@code modules}. */
    static Map<String, String> generate(String java, byte[] bindingBytes, Map<String, byte[]> modules,
                                        Map<String, Function<Map<String, byte[]>, Map<String, byte[]>>> maps) {
        var out = new LinkedHashMap<String, String>();
        var capture = new AbstractProcessor() {
            @Override
            public Set<String> getSupportedAnnotationTypes() {
                return Set.of(ContractReader.STATE_CONTRACT);
            }

            @Override
            public SourceVersion getSupportedSourceVersion() {
                return SourceVersion.latestSupported();
            }

            @Override
            public boolean process(Set<? extends TypeElement> annotations, RoundEnvironment round) {
                for (TypeElement a : annotations) {
                    for (var e : round.getElementsAnnotatedWith(a)) {
                        if (!(e instanceof TypeElement t)) continue;
                        var options = JoustGenerators.Options.of(processingEnv);
                        maps.forEach((name, edit) -> {
                            try {
                                var vb = AikenContracts.verifyBinding(processingEnv, t, bindingBytes, "binding.json");
                                var p = AikenContracts.generate(processingEnv, t, options, vb, edit.apply(copy(modules)));
                                out.put(name, p.isPresent() ? "ok" : "empty");
                            } catch (AikenException x) {
                                out.put(name, x.code() + " " + x.getMessage());
                            }
                        });
                    }
                }
                return false;
            }
        };
        var r = AikenTestSupport.compile(List.of(AikenTestSupport.source("t/aiken/Counter2.java", java)), List.of("-proc:only"),
                List.of(capture));
        assertTrue(r.success(), r.errors().toString());
        return out;
    }

    static Map<String, byte[]> copy(Map<String, byte[]> m) {
        var c = new TreeMap<String, byte[]>();
        m.forEach((k, v) -> c.put(k, v.clone()));
        return c;
    }

    @Test
    void generate_refusesNullIncompletePaddedAndStaleModules() throws Exception {
        Fixture f = fixture();
        String types = f.binding().typesPath(), transitions = f.binding().transitionsPath();
        var maps = new LinkedHashMap<String, Function<Map<String, byte[]>, Map<String, byte[]>>>();
        maps.put("both modules", m -> m);
        maps.put("null", m -> null);
        maps.put("empty", m -> new TreeMap<>());
        maps.put("no transitions module", m -> {
            m.remove(transitions);
            return m;
        });
        maps.put("no types module", m -> {
            m.remove(types);
            return m;
        });
        maps.put("another file beside them", m -> {
            m.put("lib/joust/instance.ak", "pub fn mints_exactly_one(_m, _p, _i) { True }\n".getBytes(StandardCharsets.UTF_8));
            return m;
        });
        maps.put("a stale types module", m -> {
            m.put(types, "pub type State {\n  count: Int,\n}\n".getBytes(StandardCharsets.UTF_8));
            return m;
        });
        maps.put("a stale transitions module", m -> {
            m.put(transitions, (new String(m.get(transitions), StandardCharsets.UTF_8) + "\n// edited\n").getBytes(StandardCharsets.UTF_8));
            return m;
        });
        maps.put("a null module", m -> {
            var withNull = new java.util.HashMap<String, byte[]>(m);
            withNull.put(transitions, null);
            return withNull;
        });
        var got = generate(f, maps);
        assertEquals("ok", got.get("both modules"), got.toString());
        for (var e : got.entrySet()) {
            if (e.getKey().equals("both modules")) continue;
            assertTrue(e.getValue().startsWith("JSC1405 "), e.getKey() + ": " + e.getValue());
        }
        assertTrue(got.get("null").contains("no Aiken modules"), got.get("null"));
        assertTrue(got.get("no transitions module").contains("no " + transitions), got.get("no transitions module"));
        assertTrue(got.get("another file beside them").contains("other files lib/joust/instance.ak"), got.get("another file beside them"));
        assertTrue(got.get("a stale types module").contains("is not the one the binding"), got.get("a stale types module"));
        assertTrue(got.get("a stale transitions module").contains("is not the one the binding"), got.get("a stale transitions module"));
    }

    /**
     * Review C13 on #242: the shared boundary proves the binding is the attributed contract's. Counter2 with another guard
     * (its Java and its transitions module both changed, so its binding and marker change too) with the binding and modules
     * of the original: refused (JSC1405), though the modules do belong to that binding. The original pair and the edited
     * pair each prepare.
     */
    @Test
    void generate_refusesTheBindingAndModulesOfAnotherVersionOfTheContract() throws Exception {
        Fixture old = fixture();
        Fixture edited = fixture(j -> j.replace("BigInteger.valueOf(0L)) > 0)", "BigInteger.valueOf(1000L)) > 0)"),
                t -> t.replace("by > 0,", "by > 1000,"));
        assertNotEquals(new String(old.bindingBytes(), StandardCharsets.UTF_8), new String(edited.bindingBytes(), StandardCharsets.UTF_8));
        assertNotEquals(old.java(), edited.java());
        Function<Map<String, byte[]>, Map<String, byte[]>> same = m -> m;
        assertEquals("ok", generate(old, Map.of("own", same)).get("own"));
        assertEquals("ok", generate(edited, Map.of("own", same)).get("own"));
        String stale = generate(edited.java(), old.bindingBytes(), old.modules(), Map.of("stale", same)).get("stale");
        assertTrue(stale.startsWith("JSC1405 ") && stale.contains("is not the one the generated Java of t.aiken.Counter2 was written with"), stale);
        String newerJava = generate(old.java(), edited.bindingBytes(), edited.modules(), Map.of("newer", same)).get("newer");
        assertTrue(newerJava.startsWith("JSC1405 "), newerJava);
        // Reviews C26/C27 (ADR-0026 r9): the mark is @OnchainBinding, read through javac's model. A digest that is not
        // exactly 64 lower-case hex characters (the original's with something glued to it, upper case, an invisible
        // character, a second backend) is refused (JSC1405) with either binding.
        String oldSha = AikenTestSupport.sha(new String(old.bindingBytes(), StandardCharsets.UTF_8));
        String newSha = AikenTestSupport.sha(new String(edited.bindingBytes(), StandardCharsets.UTF_8));
        String newMark = "@org.julclang.state.api.OnchainBinding(backend = \"aiken\", sha256 = \"" + newSha + "\")";
        assertTrue(edited.java().contains(newMark), "the edited Java's own mark");
        for (String mark : List.of(
                "@org.julclang.state.api.OnchainBinding(backend = \"aiken\", sha256 = \"" + oldSha + "x\")",
                "@org.julclang.state.api.OnchainBinding(backend = \"aiken\", sha256 = \"" + oldSha + "\u00e9\")",
                "@org.julclang.state.api.OnchainBinding(backend = \"aiken\", sha256 = \"" + oldSha + "\u200bx\")",
                "@org.julclang.state.api.OnchainBinding(backend = \"aiken\", sha256 = \"" + oldSha + "-extra\")",
                "@org.julclang.state.api.OnchainBinding(backend = \"aiken\", sha256 = \"" + oldSha.toUpperCase(java.util.Locale.ROOT) + "\")",
                "@org.julclang.state.api.OnchainBinding(backend = \"julc\", sha256 = \"" + oldSha + "\")")) {
            String java = edited.java().replace(newMark, mark);
            for (Fixture f : List.of(old, edited)) {
                String r = generate(java, f.bindingBytes(), f.modules(), Map.of("malformed", same)).get("malformed");
                assertTrue(r.startsWith("JSC1405 ") && r.contains("@OnchainBinding of t.aiken.Counter2"), mark + ": " + r);
            }
        }
        // The Javadoc no longer counts: the old text marker naming the original's binding, formatted in any way (HTML
        // entities, inline tags, a zero-width space; Codex's C26 cases) or plain, changes nothing. The edited pair still
        // prepares, and the original's binding is still refused.
        String oldText = "Built with the Aiken on-chain backend (ADR-0026 D3a), binding sha256: " + oldSha;
        int doc = edited.java().indexOf("/**");
        for (String text : List.of(oldText, oldText.replace("Built with", "Built&#32;with").replace("binding sha256", "binding&#32;sha256"),
                oldText.replace("Built with", "{@code Built} with").replace("binding sha256", "{@code binding} sha256"),
                oldText.replace("Built with", "Built\u200b with").replace("binding sha256", "binding\u200b sha256"))) {
            String java = edited.java().substring(0, doc + 3) + "\n * " + text + "\n *" + edited.java().substring(doc + 3);
            assertEquals("ok", generate(java, edited.bindingBytes(), edited.modules(), Map.of("doc", same)).get("doc"), text);
            assertTrue(generate(java, old.bindingBytes(), old.modules(), Map.of("stale", same)).get("stale").startsWith("JSC1405 "), text);
        }
        // Unmarked Java has no binding at all.
        String unmarked = generate(AikenTestSupport.marked(AikenTestSupport.resource("aiken/counter2/Counter2.java.txt"), null),
                old.bindingBytes(), old.modules(), Map.of("unmarked", same)).get("unmarked");
        assertTrue(unmarked.startsWith("JSC1405 ") && unmarked.contains("is not annotated @OnchainBinding"), unmarked);
    }

    @Test
    void project_checksEachPreparedContractsModulesAgain() throws Exception {
        Fixture f = fixture();
        var prepared = new ArrayList<AikenContracts.Prepared>();
        var capture = new AbstractProcessor() {
            @Override
            public Set<String> getSupportedAnnotationTypes() {
                return Set.of(ContractReader.STATE_CONTRACT);
            }

            @Override
            public SourceVersion getSupportedSourceVersion() {
                return SourceVersion.latestSupported();
            }

            @Override
            public boolean process(Set<? extends TypeElement> annotations, RoundEnvironment round) {
                for (TypeElement a : annotations) {
                    for (var e : round.getElementsAnnotatedWith(a)) {
                        if (e instanceof TypeElement t) {
                            AikenContracts.generate(processingEnv, t, JoustGenerators.Options.of(processingEnv),
                                    AikenContracts.verifyBinding(processingEnv, t, f.bindingBytes(), "binding.json"), f.modules())
                                    .ifPresent(prepared::add);
                        }
                    }
                }
                return false;
            }
        };
        var r = AikenTestSupport.compile(List.of(AikenTestSupport.source("t/aiken/Counter2.java", f.java())), List.of("-proc:only"),
                List.of(capture));
        assertTrue(r.success(), r.errors().toString());
        assertEquals(1, prepared.size());
        AikenContracts.Prepared p = prepared.get(0);
        // The prepared contract's own modules assemble.
        var project = AikenContracts.project(List.of(p));
        assertArrayEquals(f.modules().get(f.binding().typesPath()), project.aikenProject().files().get(f.binding().typesPath()));
        // A Prepared built by hand with a stale module, or a file of its own, never reaches the project.
        var stale = copy(p.libFiles());
        stale.put(f.binding().typesPath(), "pub type State {\n  count: Int,\n}\n".getBytes(StandardCharsets.UTF_8));
        var handStale = new AikenContracts.Prepared(p.packageName(), p.name(), p.holder(), p.generated(), p.binding(), stale, p.validator());
        var e = assertThrows(AikenException.class, () -> AikenContracts.project(List.of(handStale)));
        assertEquals("JSC1405", e.code(), e.getMessage());
        var padded = copy(p.libFiles());
        padded.put("lib/joust/instance.ak", "pub fn x() { True }\n".getBytes(StandardCharsets.UTF_8));
        var handPadded = new AikenContracts.Prepared(p.packageName(), p.name(), p.holder(), p.generated(), p.binding(), padded, p.validator());
        e = assertThrows(AikenException.class, () -> AikenContracts.project(List.of(handPadded)));
        assertEquals("JSC1405", e.code(), e.getMessage());
        // The modules a Prepared holds are the checked copy: changing the caller's map afterwards changes nothing.
        var mine = copy(f.modules());
        p.libFiles().put("x", new byte[0]);
        p.libFiles().values().forEach(b -> java.util.Arrays.fill(b, (byte) 0));
        mine.clear();
        assertEquals(2, p.libFiles().size());
        assertArrayEquals(f.modules().get(f.binding().typesPath()), p.libFiles().get(f.binding().typesPath()));
    }
}
