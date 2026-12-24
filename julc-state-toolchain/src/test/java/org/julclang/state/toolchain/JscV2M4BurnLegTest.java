package org.julclang.state.toolchain;

import org.julclang.state.dsl.v2.Interpreter.BigMapV;
import org.julclang.state.dsl.v2.Interpreter.Bytes;
import org.julclang.state.dsl.v2.Interpreter.Rec;
import org.julclang.state.dsl.v2.JscModules;
import org.julclang.state.testkit.StateHarness;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.nio.file.Files;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.julclang.state.toolchain.FourWay.rec;
import static org.julclang.state.toolchain.JscV2M1aFourWayTest.DSL;
import static org.julclang.state.toolchain.FourWay.b;
import static org.julclang.state.toolchain.JscV2M1aFourWayTest.n;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * #262 C329 (ADR-0026 D10 rule 8 over M4, the complete arm inventory, {@code RawCoverage.inventoryAll}): BurnInstance on
 * the M4 contracts with no destroy (Bounds, MapInbox, MapVotes), as {@link JscV2M3IntentLegTest#burnTheInstance} runs it
 * on M3's. Each contract's MINT script accepts a context burning the instance token (-1) under BurnInstance, while the
 * state input's spend is refused (no arm continues nothing); burning two is refused by the MINT script. Rule 8 edits each
 * arm's first context both validators accept (per script evaluation), so {@code MINT #1} is edited. The validator leg is
 * the four-way test's harness ({@link FourWay#harness}): with the M4 Aiken leg attached in aikenLegM4Test, the Aiken build's
 * in aikenLegM4NativeTest, plain JuLC otherwise.
 */
class JscV2M4BurnLegTest {

    static final Map<String, Toolchain.Contract> BUILT = new LinkedHashMap<>();
    static final Map<String, String> SOURCES = new LinkedHashMap<>();
    static JscModules MODULES;
    static final byte[] A = JscV2M3MatrixTest.A, B = JscV2M3MatrixTest.B, C = JscV2M3MatrixTest.C;

    @BeforeAll
    static void build() throws Exception {
        org.julclang.stdlib.Builtins.setCryptoProvider(new org.julclang.state.runtime.CclCryptoProvider());
        if (!BUILT.isEmpty()) return;
        var files = new LinkedHashMap<String, String>();
        var byFile = new LinkedHashMap<String, String>();
        for (String c : List.of("Bounds", "MapVotes", "MapInbox")) SOURCES.put(c, Files.readString(DSL.resolve(c + ".jsc")));
        SOURCES.forEach((c, src) -> byFile.put(c + ".jsc", src));
        byFile.put("Oracle.jsc", Files.readString(DSL.resolve("Oracle.jsc")));
        byFile.forEach((f, src) -> files.put("org/julclang/state/examples/dsl/" + f, src));
        MODULES = JscModules.of(byFile);
        var r = Toolchain.build(files, Map.of());
        assertTrue(r.ok(), r.diagnostics().toString());
        for (var k : r.contracts()) if (SOURCES.containsKey(k.name())) BUILT.put(k.name(), k);
        assertEquals(SOURCES.keySet(), BUILT.keySet());
    }

    /** {@code name}'s BurnInstance (Lifecycle constructor 1 of its description) on its four-way harness, over {@code state}. */
    static void burn(String name, FourWay f, Rec state) throws Exception {
        Object redeemer = f.load("org.julclang.state.examples.dsl." + name + "Validator$BurnInstance").getDeclaredConstructor().newInstance();
        assertEquals(org.julclang.core.PlutusData.constr(1), StateHarness.data(redeemer), name + ": BurnInstance is Lifecycle constructor 1");
        JscV2M3IntentLegTest.burnTheInstance(f.harness, f.java(state), redeemer);
    }

    @Test
    void bounds_burnInstance() throws Exception {
        // As JscV2M1aFourWayTest builds it (no params, no module id).
        var f = new FourWay("Bounds", SOURCES.get("Bounds"), BUILT.get("Bounds").transitions());
        burn("Bounds", f, rec("State", b(JscV2M1aFourWayTest.OWNER), BigMapV.of(Map.of())));
    }

    @Test
    void mapVotes_burnInstance() throws Exception {
        // As JscV2M3MatrixTest builds it.
        var f = new FourWay("MapVotes", SOURCES.get("MapVotes"), BUILT.get("MapVotes").transitions(),
                rec("Config", JscV2M3cFourWayTest.keys(A, B, C), n(2)), MODULES);
        burn("MapVotes", f, rec("State", Bytes.of(A), BigMapV.of(Map.of(Bytes.of(B), n(4)))));
    }

    @Test
    void mapInbox_burnInstance() throws Exception {
        var f = new FourWay("MapInbox", SOURCES.get("MapInbox"), BUILT.get("MapInbox").transitions(), rec("Config", JscV2M3MatrixTest.FEED), MODULES);
        burn("MapInbox", f, rec("State", Bytes.of(A), n(0), BigMapV.of(Map.of(Bytes.of(B), n(2)))));
    }
}
