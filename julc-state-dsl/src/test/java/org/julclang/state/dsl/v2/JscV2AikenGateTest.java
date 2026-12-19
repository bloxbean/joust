package org.julclang.state.dsl.v2;

import org.julclang.state.dsl.JscException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import static org.junit.jupiter.api.Assertions.*;

/**
 * ADR-0026 D9 (M1): the Aiken backend's gate. Every feature outside M1 is refused with JSC1400 at its site, naming the
 * milestone that ports it; a {@code java:} import is JSC1402; nothing is ever built with JuLC instead (I7).
 */
class JscV2AikenGateTest {

    static JscException refusal(String fileName) {
        String id = Examples.DIR + fileName;
        String text = Examples.files().get(id);
        assertNotNull(text, id);
        return assertThrows(JscException.class, () -> JscV2.lowerAiken(text, fileName, id, Examples.modules(), JavaLibraries.NONE));
    }

    /** The examples outside M1, each refused at the first feature the gate meets (file:line:col, the feature, the milestone). */
    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {
            "Armory.jsc     | 11:9  | an owned type (Vault)                        | M3",
            "Bounds.jsc     | 9:1   | a BigMap (BigMap<Bytes, Int>)                | M4",
            "Coins.jsc      | 10:1  | the contract option assetSlots               | M2",
            "Council.jsc    | 8:3   | params (Config)                              | M2",
            "CounterV1.jsc  | 23:3  | the modifier migrates (on upgrade)           | M3",
            "CounterV2.jsc  | 1:1   | importing a contract                         | M2",
            "Crowdfund.jsc  | 8:1   | an inline Map (Map<Key, Int>)                | M2",
            "fees.jsc       | 1:1   | a .jsc library                               | M4",
            "Shop.jsc       | 1:1   | importing a .jsc library (fees.jsc)          | M4",
            "Ferry.jsc      | 53:3  | an invariant (cap)                           | M2",
            "Inbox.jsc      | 14:1  | the ledger type Address                      | M2",
            "Jar.jsc        | 13:3  | the modifier batched (on tip)                | M3",
            "Pot.jsc        | 15:3  | the modifier receives (on collect)           | M2",
            "StakedQueue.jsc| 8:1   | the contract option stakeSelf                | M3",
            "StdBytes.jsc   | 38:37 | std/bits's andBytes                          | M2",
            "Keys.jsc       | 77:3  | an invariant (fewUses)                       | M2",
    })
    void featuresOutsideM1AreRefusedAtTheirSite(String file, String at, String feature, String milestone) {
        var e = refusal(file);
        assertEquals("JSC1400", e.code, e.format(file));
        String f = e.format(file);
        assertTrue(f.startsWith(file + ":" + at + ": error[JSC1400]: " + feature), f);
        assertTrue(f.contains("is not supported by the Aiken backend yet (ADR-0026 " + milestone + "); build with onchain = julc"), f);
    }

    @Test
    void expModIsRefusedWhateverTheMilestone() {
        // The support library has no exp_mod: Aiken v1.1.23 has no ExpModInteger builtin (coordinator decision, R11).
        var e = refusal("StdMath.jsc");
        assertEquals("JSC1400", e.code, e.format("StdMath.jsc"));
        assertTrue(e.format("StdMath.jsc").startsWith("StdMath.jsc:25:27: error[JSC1400]: expMod is not supported by the Aiken backend:"
                + " Aiken v1.1.23 has no ExpModInteger builtin, and a loop cannot match its cost; build with onchain = julc"), e.format("StdMath.jsc"));
    }

    static JscException refused(String members) {
        return assertThrows(JscException.class, () -> JscV2.lowerAiken(JscV2CheckerTest.contract(members), "T.jsc"));
    }

    @Test
    void anEventIsRefused() {
        var e = refused("  action a() {\n    emit(Tipped { by: caller })\n    return state\n  }\n  event Tipped { by: Key }");
        assertEquals("JSC1400", e.code, e.format("T.jsc"));
        assertTrue(e.getMessage().contains("(ADR-0026 M2)"), e.getMessage());
    }

    /**
     * A contract whose action has an {@code if} and then {@code n} {@code else if}s whose conditions can fail (a division
     * by the argument): each nests one level deeper in Aiken (C14, C19).
     */
    static String chain(int n) {
        var src = new StringBuilder("""
                jsc 1
                package t.deep
                contract Deep {
                  state { owner: Key, n: Int }
                  init() { return { owner: caller, n: 0 } }
                  action go(z: Int) {
                    if z == 0 { require(true, "zero") }
                """);
        for (int i = 0; i < n; i++) src.append("    else if 1 / z == ").append(i + 2).append(" { require(true, \"ok\") }\n");
        src.append("    else { require(true, \"none\") }\n    return { ...state, n: z }\n  }\n}\n");
        return src.toString();
    }

    /** The longest such chain inside {@link AikenEmitter#MAX_DEPTH} (the function body and the {@code expect if} add three). */
    static final int DEEPEST = AikenEmitter.MAX_DEPTH - 3;

    @Test
    void nestingDeeperThanTheLimitIsRefused() {
        // C19 (review r3 on #229): Aiken v1.1.23 overflows its stack on deep nesting (600 levels), so the backend refuses
        // a function nested deeper than MAX_DEPTH, at the statement where the limit is crossed. 6,000 branches lower
        // without a StackOverflowError (C14) to this refusal.
        assertDoesNotThrow(() -> JscV2.lowerAiken(chain(DEEPEST), "Deep.jsc"));
        for (int n : new int[] {DEEPEST + 1, 6000}) {
            var e = assertThrows(JscException.class, () -> JscV2.lowerAiken(chain(n), "Deep.jsc"));
            String f = e.format("Deep.jsc");
            assertEquals("JSC1400", e.code, f);
            // At the statement where the limit is crossed: around the 126th branch, whatever follows it.
            int line = Integer.parseInt(f.split(":")[1]);
            assertTrue(f.startsWith("Deep.jsc:") && line > 7 && line <= 8 + AikenEmitter.MAX_DEPTH, f);
            assertTrue(f.contains("error[JSC1400]: nesting too deep for the Aiken backend: " + (n + 3) + " > " + AikenEmitter.MAX_DEPTH), f);
        }
    }

    @Test
    void anEventDeclarationIsRefusedWithoutAnEmit() {
        // C10: declared events are the checker's Event enum; with no emit statement they once passed the gate.
        String src = """
                jsc 1
                package t
                contract Probe {
                  state { n: Int, ev: Event }
                  event Ping { i: Int }
                  init() { return { n: 0, ev: Ping { i: 0 } } }
                  action add(z: Int) { return { n: z, ev: Ping { i: z } } }
                }
                """;
        var e = assertThrows(JscException.class, () -> JscV2.lowerAiken(src, "Probe.jsc"));
        assertEquals("JSC1400", e.code, e.format("Probe.jsc"));
        assertTrue(e.format("Probe.jsc").startsWith("Probe.jsc:5:9: error[JSC1400]: events (event Ping) is not supported by the Aiken backend yet (ADR-0026 M2)"),
                e.format("Probe.jsc"));
    }

    @Test
    void aDeclaredEnumNamedEventIsNotAnEvent() {
        // Without events, a contract may declare its own enum Event: an ordinary enum, built by the Aiken backend.
        var a = JscV2.lowerAiken("""
                jsc 1
                package t
                enum Event { Ping { i: Int }, Pong }
                contract Probe {
                  state { n: Int, ev: Event }
                  init() { return { n: 0, ev: Pong } }
                  action add(z: Int) { return { n: z, ev: Ping { i: z } } }
                }
                """, "Probe.jsc");
        assertTrue(a.typesAk().contains("pub type Event {"), a.typesAk());
    }

    @Test
    void aQuorumIsRefusedAtItsMethod() {
        String src = """
                jsc 1
                package t
                contract Q {
                  state { members: List<Key>, need: Int, n: Int }
                  init(members: List<Key>) { return { members, need: 1, n: 0 } }
                  action a() quorum members need { return { ...state, n: n + 1 } }
                }
                """;
        var e = assertThrows(JscException.class, () -> JscV2.lowerAiken(src, "Q.jsc"));
        assertEquals("JSC1400", e.code, e.format("Q.jsc"));
        assertTrue(e.format("Q.jsc").startsWith("Q.jsc:6:3: error[JSC1400]: the modifier quorum (on a)"), e.format("Q.jsc"));
        assertTrue(e.getMessage().contains("(ADR-0026 M2)"), e.getMessage());
    }

    @Test
    void aJavaImportIsJsc1402AtItsCall() {
        String src = """
                jsc 1
                package t
                import { twice } from "java:com.acme.L"
                contract J {
                  state { owner: Key, n: Int }
                  init() { return { owner: caller, n: 0 } }
                  action a(x: Int) { return { ...state, n: twice(x) } }
                }
                """;
        var e = assertThrows(JscException.class, () -> JscV2.lowerAiken(src, "J.jsc", null, JscModules.NONE, Examples.JAVA));
        assertEquals("JSC1402", e.code, e.format("J.jsc"));
        assertTrue(e.format("J.jsc").startsWith("J.jsc:7:"), e.format("J.jsc"));
        assertTrue(e.getMessage().contains("java: library's Java body has no Aiken twin (ADR-0026 D8)"), e.getMessage());
        // The JuLC lowering of the same file is unaffected.
        assertNotNull(JscV2.lower(src, "J.jsc", null, JscModules.NONE, Examples.JAVA).java());
    }

    @Test
    void anUncalledJavaImportIsJsc1402AtTheFileStart() {
        String src = """
                jsc 1
                package t
                import { twice } from "java:com.acme.L"
                contract J {
                  state { owner: Key, n: Int }
                  init() { return { owner: caller, n: twice(1) } }
                }
                """;
        var e = assertThrows(JscException.class, () -> JscV2.lowerAiken(src, "J.jsc", null, JscModules.NONE, Examples.JAVA));
        assertEquals("JSC1402", e.code);
    }

    @Test
    void aReservedTypeNameIsRefused() {
        String src = """
                jsc 1
                package t
                type Redeemer = { n: Int }
                contract T {
                  state { owner: Key, l: Redeemer }
                  init() { return { owner: caller, l: Redeemer { n: 0 } } }
                }
                """;
        var e = assertThrows(JscException.class, () -> JscV2.lowerAiken(src, "T.jsc"));
        assertEquals("JSC1400", e.code);
        assertTrue(e.getMessage().contains("the type name 'Redeemer'"), e.getMessage());
        assertNotNull(JscV2.lower(src, "T.jsc").java(), "JuLC builds it");
    }

    @Test
    void theM1ContractsPass() throws Exception {
        for (String n : JscV2AikenEmitterTest.M1) {
            String id = Examples.DIR + n + ".jsc";
            assertNotNull(JscV2.lowerAiken(Examples.files().get(id), n + ".jsc", id, Examples.modules(), JavaLibraries.NONE), n);
        }
    }

    /** Exactly the M1 contracts of the examples pass the gate; every other one is refused with a JSC14xx code. */
    @Test
    void everyOtherExampleIsRefusedWithABackendCode() {
        int refused = 0;
        for (var e : Examples.files().entrySet()) {
            String file = e.getKey().substring(e.getKey().lastIndexOf('/') + 1);
            String name = file.replace(".jsc", "");
            if (JscV2AikenEmitterTest.M1.contains(name)) continue;
            if (Examples.importsJava(e.getValue())) continue;   // needs the certifier: aJavaImportIsJsc1402AtItsCall
            var x = assertThrows(JscException.class, () -> JscV2.lowerAiken(e.getValue(), file, e.getKey(), Examples.modules(), JavaLibraries.NONE),
                    file);
            assertTrue(x.code.startsWith("JSC14"), x.format(file));
            refused++;
        }
        assertTrue(refused > 50, "refused: " + refused);
    }
}
