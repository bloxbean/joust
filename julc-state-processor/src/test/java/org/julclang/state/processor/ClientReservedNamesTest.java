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

    /**
     * A Java contract's parameters named as the client's fields and former locals ({@code instance}, {@code result},
     * {@code handle}, {@code sends}, {@code object_id}, {@code read_x}): the client reads its fields through {@code this} and
     * names its locals with {@code j$}, so they compile and mean the contract's values.
     */
    @Test
    void javaParametersNamedAsTheClientsFieldsAndLocals_compile() throws Exception {
        String body = """
                @StateContract
                public class C {
                    public record S(BigInteger n, byte[] owner) {}
                    @Init public static S init(BigInteger result, Ctx ctx) { return new S(result, ctx.caller()); }
                    @Action public static S bump(S s, BigInteger instance, BigInteger result, BigInteger handle, BigInteger sends,
                            BigInteger object_id) {
                        return new S(s.n().add(instance).add(result).add(handle).add(sends).add(object_id), s.owner());
                    }
                    @Destroy @OnlyOwner public static JulcList<Payout> close(S s, Ctx ctx) { return Payouts.of(s.owner(), ctx.balance()); }
                    @View public static BigInteger plus(S s, BigInteger instance) { return s.n().add(instance); }
                }
                """;
        var r = ProcessorDiagnosticsTest.compile(body);
        assertTrue(r.success(), r.errors().toString());
        String client = Files.readString(r.out().toPath().resolve("t/CClient.java"));
        assertTrue(client.contains("this.instance.view(j$s -> C.plus(j$s, instance))"), client);
        assertTrue(client.contains("this.instance.call("), client);
        assertTrue(client.contains("var j$result = ") && !client.contains("var result = "), client);
    }

    /**
     * The client's public parameter names are refused as a contract's parameter names, with a diagnostic, rather than
     * shadowed: {@code params} would hide the deployment's params field (a view or action would read the caller's value),
     * the others would clash with the call's own parameters. In Java directly and through a {@code .jsc} contract.
     */
    @Test
    void theClientsParameterNames_areRefusedWithADiagnostic() throws Exception {
        for (String name : List.of("params", "callerAccount", "payLovelace", "payAssets", "runtime", "authorization", "cosigners")) {
            var r = ProcessorDiagnosticsTest.compile(ProcessorDiagnosticsTest.GOOD.replace("BigInteger by)", "BigInteger " + name + ")")
                    .replace("add(by)", "add(" + name + ")"));
            assertTrue(r.hasError("parameter name \"" + name + "\" is used by the generated client"), name + ": " + r.errors());
        }
        // A @Params contract: an action parameter named params would shadow the deployment's params field.
        String withParams = """
                @StateContract
                public class C {
                    @Params public record P(BigInteger cap) {}
                    public record S(BigInteger n, byte[] owner) {}
                    @Init public static S init(Ctx ctx) { return new S(BigInteger.ZERO, ctx.caller()); }
                    @Action public static S bump(S s, P p, BigInteger params) { return new S(s.n().add(params).add(p.cap()), s.owner()); }
                    @Destroy @OnlyOwner public static JulcList<Payout> close(S s, Ctx ctx) { return Payouts.of(s.owner(), ctx.balance()); }
                }
                """;
        assertTrue(ProcessorDiagnosticsTest.compile(withParams).hasError("parameter name \"params\" is used by the generated client"));
        // .jsc: the same name refused (the lowering keeps the parameter's name).
        String jsc = """
                jsc 1
                package app

                contract D {
                  params { cap: Int }
                  state { owner: Key, n: Int }

                  init() { return { owner: caller, n: 0 } }

                  action bump(params: Int) { return { ...state, n: n + params } }

                  destroy close() only owner { pay(owner, balance) }
                }
                """;
        boolean refused;
        String why;
        try {
            String java = JscV2.lower(jsc, "D.jsc", "app/D.jsc", JscModules.NONE, JavaLibraries.of(Map.of())).java();
            Path out = Files.createTempDirectory("joust-reserved-jsc");
            var diags = new DiagnosticCollector<JavaFileObject>();
            var task = ToolProvider.getSystemJavaCompiler().getTask(null, null, diags, List.of("-d", out.toString(), "-s", out.toString(),
                    "-classpath", System.getProperty("java.class.path")), null, List.of(JavaLibrariesClientTest.source("app/D.java", java)));
            task.setProcessors(List.of(new JoustProcessor()));
            refused = !task.call();
            why = diags.getDiagnostics().toString();
            assertTrue(why.contains("parameter name \"params\" is used by the generated client"), why);
        } catch (org.julclang.state.dsl.JscException e) {
            refused = true;
            why = e.getMessage();
        }
        assertTrue(refused, why);
    }

    /** {@code deadline} in a batched action and {@code prior} in a migration are the client's own parameters there. */
    @Test
    void deadlineInABatchedAction_andPriorInAMigration_areRefused() {
        String batched = ProcessorDiagnosticsTest.GOOD.replace("@Action public static S bump(S s, BigInteger by) { return new S(s.n().add(by), s.owner()); }",
                "@Batched @Action public static S bump(S s, BigInteger deadline, Ctx ctx) { return new S(s.n().add(deadline), s.owner()); }");
        var r = ProcessorDiagnosticsTest.compile(batched);
        assertTrue(r.hasError("parameter name \"deadline\" is used by the generated client"), r.errors().toString());
        var m = ProcessorDiagnosticsTest.compile(CompositionDiagnosticsTest.contract(
                "@Migrate(from = \"params.previous\") public static S adopt(P p, S old, BigInteger prior) { return old; }"));
        assertTrue(m.hasError("parameter name \"prior\" is used by the generated client"), m.errors().toString());
        var ok = ProcessorDiagnosticsTest.compile(CompositionDiagnosticsTest.contract(
                "@Migrate(from = \"params.previous\") public static S adopt(P p, S old, BigInteger result) { return old; }"));
        assertTrue(ok.success(), ok.errors().toString());
    }
}
