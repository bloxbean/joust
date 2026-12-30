package org.julclang.state.dsl.v2;

import java.nio.file.*;
import java.util.*;
import org.junit.jupiter.api.*;
import static org.junit.jupiter.api.Assertions.*;

/** Recount direct source writers in the example corpus, including every creation route.
 * The true predicate only exercises translation, call feasibility and both replays. */
@Tag("z3")
class ExampleCoverageTest {
    @Test void supportedRoutesHaveConcreteCalls() throws Exception {
        Path root = Path.of("../examples/dsl/src/main/jsc");
        var files = new TreeMap<String, String>();
        try (var paths = Files.walk(root)) {
            for (var file : paths.filter(p -> p.toString().endsWith(".jsc")).toList())
                files.put(root.relativize(file).toString(), Files.readString(file));
        }
        var modules = JscModules.of(files);
        int contracts = 0, routes = 0, complete = 0;
        var modeled = new TreeSet<String>();
        var failures = new ArrayList<String>();
        for (var entry : files.entrySet()) {
            String id = entry.getKey(), text = entry.getValue();
            String name = Path.of(id).getFileName().toString();
            // Guarded imports an external Java library unavailable to the standalone checker.
            if (JscV2.isLibrary(text) || name.equals("Guarded.jsc")) continue;
            var p = JscV2.check(text, name, id, modules, JavaLibraries.NONE, null);
            contracts++;
            boolean all = true;
            for (var m : p.methods()) {
                if (!m.kind().createsInstance() && m.kind() != Ir.Kind.ACTION) continue;
                routes++;
                String label = p.name() + "." + m.name();
                try {
                    var s = new Symbolic(p, m);
                    s.execute();
                    s.outputFilters();
                } catch (Symbolic.Unsupported u) {
                    all = false;
                    System.out.println(label + " excluded: " + u.getMessage());
                    continue;
                }
                modeled.add(label);
                var probe = new Obligations.Claim("coverage", null, m.pos(), false, null,
                        new Ir.Proof("coverage", null, new Ir.Lit(true, Ty.BOOL, m.pos()), m.pos()));
                var row = new Obligations().check(p, probe, m, IrJson.sourceHash(text));
                if (!"MODEL-VALID".equals(row.get("status"))) {
                    failures.add(label + " " + row.get("status") + " " + row.get("reason"));
                } else if (!System.getenv().getOrDefault("JOUST_JSC_RUN_VECTORS", "").isBlank()) {
                    assertEquals("matched", ((Map<?,?>) row.get("successReplay")).get("javascript"), label);
                }
            }
            if (all) complete++;
        }
        System.out.printf("%d/%d routes modeled, all routes for %d/%d contracts%n", modeled.size(), routes, complete, contracts);
        System.out.println("Modeled " + modeled);
        assertTrue(failures.isEmpty(), failures::toString);
        assertTrue(routes >= 224 && modeled.size() >= 108 && complete >= 20);
    }
}
