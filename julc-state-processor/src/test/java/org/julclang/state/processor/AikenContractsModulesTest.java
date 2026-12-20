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

    /** The marked Counter2 fixture, its binding and its two modules, as generateJsc writes them. */
    record Fixture(String java, AikenBindingReader.Binding binding, Map<String, byte[]> modules) {}

    static Fixture fixture() throws Exception {
        Path emitted = AikenTestSupport.tempDir("joust-aiken-modules-");
        String java = AikenTestSupport.counter2(emitted);
        var binding = AikenBindingReader.parse(Files.readAllBytes(emitted.resolve(AikenBindingReader.path("t.aiken.Counter2"))));
        var modules = new TreeMap<String, byte[]>();
        for (String p : List.of(binding.typesPath(), binding.transitionsPath())) modules.put(p, Files.readAllBytes(emitted.resolve(p)));
        return new Fixture(java, binding, modules);
    }

    /**
     * Runs {@link AikenContracts#generate} on the fixture's contract inside javac with each map of {@code maps}, and
     * returns what each did: "ok" or the refusal's code and message.
     */
    static Map<String, String> generate(Fixture f, Map<String, Function<Map<String, byte[]>, Map<String, byte[]>>> maps) {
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
                                var p = AikenContracts.generate(processingEnv, t, options, f.binding(), edit.apply(copy(f.modules())));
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
        var r = AikenTestSupport.compile(List.of(AikenTestSupport.source("t/aiken/Counter2.java", f.java())), List.of("-proc:only"),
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
                            AikenContracts.generate(processingEnv, t, JoustGenerators.Options.of(processingEnv), f.binding(), f.modules())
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
        assertArrayEquals(f.modules().get(f.binding().typesPath()), project.files().get(f.binding().typesPath()));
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
        assertThrows(UnsupportedOperationException.class, () -> p.libFiles().put("x", new byte[0]));
        mine.clear();
        assertEquals(2, p.libFiles().size());
    }
}
