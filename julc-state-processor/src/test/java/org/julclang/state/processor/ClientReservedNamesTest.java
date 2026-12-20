package org.julclang.state.processor;

import org.julclang.state.dsl.v2.JavaLibraries;
import org.julclang.state.dsl.v2.JscModules;
import org.julclang.state.dsl.v2.JscV2;
import org.junit.jupiter.api.Test;

import javax.tools.DiagnosticCollector;
import javax.tools.JavaFileObject;
import javax.tools.ToolProvider;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The generated client's own locals and lambda parameters carry the reserved prefix {@code j$}, so a contract's parameter
 * can have any name: an @Admits action whose arriving object is named {@code s} (the take's local, which the .jsc check
 * JSC0216 does not cover) collided with the run lambda's {@code s} ("variable s already defined"). A Java contract has no
 * such check at all.
 */
class ClientReservedNamesTest {

    static final String C = """
            jsc 1
            package app

            contract C {
              state { owner: Key, seats: Int }
              owned Seat { owner: Key, level: Int }

              init() { return { owner: caller, seats: 0 } }

              owned init Seat.issue(f: shared, lv: Int) {
                return { owner: caller, level: lv + f.seats }
              }

              owned action Seat.raise(to: into, by: Int) only owner {
                return { ...state, level: level + by + to.seats }
              }

              action take(id: Bytes, s: Seat) admits Seat {
                return { ...state, seats: seats + s.level }
              }

              owned destroy Seat.leave() only owner {
                pay(owner, balance)
              }
            }
            """;

    @Test
    void parametersNamedAsTheClientsLocals_compile() throws Exception {
        String java = JscV2.lower(C, "C.jsc", "app/C.jsc", JscModules.NONE, JavaLibraries.of(Map.of())).java();
        Path out = Files.createTempDirectory("joust-reserved-client");
        var diags = new DiagnosticCollector<JavaFileObject>();
        var task = ToolProvider.getSystemJavaCompiler().getTask(null, null, diags, List.of("-d", out.toString(), "-s", out.toString(),
                "-classpath", System.getProperty("java.class.path")), null, List.of(JavaLibrariesClientTest.source("app/C.java", java)));
        task.setProcessors(List.of(new JoustProcessor()));
        assertTrue(task.call(), diags.getDiagnostics().toString());
        String client = Files.readString(out.resolve("app/CClient.java"));
        // The arriving object keeps the contract's name; the lambdas use the reserved ones.
        assertTrue(client.contains(" s = seat("), client);
        assertTrue(client.contains("(j$s, j$ctx) ->"), client);
        assertTrue(!client.contains("(s, ctx) ->") && !client.contains("var r = "), client);
    }
}
