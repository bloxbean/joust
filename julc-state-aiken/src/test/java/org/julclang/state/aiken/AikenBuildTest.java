package org.julclang.state.aiken;

import com.bloxbean.cardano.client.plutus.spec.PlutusV3Script;
import com.bloxbean.cardano.client.util.HexUtil;
import org.julclang.clientlib.JulcScriptAdapter;
import org.julclang.clientlib.ValidatorOutput;
import org.julclang.core.PlutusData;
import org.julclang.state.aiken.AikenCompiler.TraceLevel;
import org.julclang.state.aiken.fixture.Counter2Validator;
import org.julclang.state.aiken.fixture.ParamProbeValidator;
import org.julclang.state.runtime.ValidatorScripts;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.net.URL;
import java.net.URLClassLoader;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Whole builds with the pinned compiler (D5, D6; I4, I5): offline and reproducible, the hand-off in JuLC's schema read
 * by the runtime's own reader, CCL's hash equal to Aiken's, parameters, trace levels, the build record.
 */
class AikenBuildTest {

    /**
     * Counter2's script hash under {@code -t silent}, with this support library and stdlib (I4). It moves only when the
     * support library, the fixture, the stdlib or the compiler changes; update it deliberately.
     */
    static final String COUNTER2_SILENT = "79cbfc14ebef106efeb939384d6080750ddac0675b9e0358c9ef4c06";

    static AikenBuild.Result buildCounter2(Path dir, TraceLevel level) {
        var project = AikenProject.builder("joust/counter2").files(TestAiken.counter2()).build();
        return AikenBuild.build(TestAiken.compiler(), project, dir, "counter2.counter2", Counter2Validator.class.getName(), level);
    }

    @Test
    void anOfflineBuildIsReproducibleAcrossCleanDirectoriesAndNames(@TempDir Path tmp) {
        var a = buildCounter2(tmp.resolve("a"), TraceLevel.SILENT);
        // Another directory and another project name: the same script (F11, I4).
        var other = AikenProject.builder("someone/else").files(TestAiken.counter2()).build();
        var b = AikenBuild.build(TestAiken.compiler(), other, tmp.resolve("deeper/b"), "counter2.counter2",
                Counter2Validator.class.getName(), TraceLevel.SILENT);
        assertThat(a.validator().hash()).isEqualTo(b.validator().hash()).isEqualTo(COUNTER2_SILENT);
        assertThat(a.validator().compiledCode()).isEqualTo(b.validator().compiledCode());
        assertThat(a.validator().handlers()).containsExactly("mint", "spend", "else");
        assertThat(a.record()).isEqualTo(b.record());
        System.out.println("[aiken] Counter2 " + a.validator().hash() + ", " + a.handOff().sizeBytes() + " bytes (silent)");
    }

    @Test
    void theHandOffIsJulcsSchemaAndCclHashesItAsAikenDoes(@TempDir Path tmp) throws Exception {
        var r = buildCounter2(tmp.resolve("p"), TraceLevel.SILENT);
        ScriptHandOff h = r.handOff();
        // F14: CCL's script hash of the double-wrapped cborHex is Aiken's hash.
        var script = PlutusV3Script.builder().cborHex(h.cborHex()).build();
        assertThat(HexUtil.encodeHexString(script.getScriptHash())).isEqualTo(r.validator().hash());
        assertThat(JulcScriptAdapter.scriptHash(JulcScriptAdapter.toProgram(h.cborHex()))).isEqualTo(r.validator().hash());
        // JuLC's own writer would write exactly this text for this script.
        assertThat(h.json()).isEqualTo(new ValidatorOutput("PlutusScriptV3", "multi", "Counter2Validator", h.cborHex(),
                r.validator().hash(), "", h.sizeBytes(), Counter2Validator.class.getName()).toJson());
        var parsed = ValidatorOutput.fromJson(h.json());
        assertThat(parsed.isParameterized()).isFalse();
        assertThat(parsed.hash()).isEqualTo(r.validator().hash());
        assertThat(parsed.validator()).isEqualTo(Counter2Validator.class.getName());
        assertThat(h.resourcePaths()).containsExactly("META-INF/plutus/org/julclang/state/aiken/fixture/Counter2Validator.plutus.json",
                "META-INF/plutus/Counter2Validator.plutus.json");

        // The runtime's reader, beside the holder class (ValidatorScripts' location rule, F5).
        try (var loader = besideHolder(tmp.resolve("classes"), Counter2Validator.class, h)) {
            Class<?> holder = loader.loadClass(Counter2Validator.class.getName());
            assertThat(holder.getClassLoader()).isSameAs(loader);
            PlutusV3Script loaded = ValidatorScripts.load(holder);
            assertThat(loaded.getCborHex()).isEqualTo(h.cborHex());
            assertThat(HexUtil.encodeHexString(loaded.getScriptHash())).isEqualTo(COUNTER2_SILENT);
            assertThatThrownBy(() -> ValidatorScripts.load(holder, com.bloxbean.cardano.client.plutus.spec.BigIntPlutusData.of(1)))
                    .hasMessageContaining("is not parameterized");
        }
    }

    @Test
    void aParameterizedValidatorHandsOffItsParamsAsJulcDoes(@TempDir Path tmp) throws Exception {
        var project = AikenProject.builder("joust/params").files(TestAiken.fixture("params", "validators/param_probe.ak")).build();
        var r = AikenBuild.build(TestAiken.compiler(), project, tmp.resolve("p"), "param_probe.param",
                ParamProbeValidator.class.getName(), TraceLevel.SILENT);
        var spike = Json.object(TestAiken.text("fixtures/params/param-probe.json"));
        // The spike recorded the same unapplied code and `aiken blueprint apply`'s hash for Params { #"0a0b", 7 }.
        assertThat(r.validator().compiledCode()).isEqualTo(spike.get("unapplied"));
        assertThat(r.validator().parameterized()).isTrue();
        ScriptHandOff h = r.handOff();
        assertThat(h.parameterized()).isTrue();
        var parsed = ValidatorOutput.fromJson(h.json());
        assertThat(parsed.params()).isEqualTo("PARAMS:PlutusData");
        assertThat(parsed.hash()).isEmpty();
        assertThat(r.record().scriptHash()).isEqualTo(r.validator().hash());
        assertThat(h.json()).isEqualTo(new ValidatorOutput("PlutusScriptV3", "multi", "ParamProbeValidator", h.cborHex(), "",
                "PARAMS:PlutusData", h.sizeBytes(), ParamProbeValidator.class.getName()).toJson());

        var params = com.bloxbean.cardano.client.plutus.spec.ConstrPlutusData.of(0,
                com.bloxbean.cardano.client.plutus.spec.BytesPlutusData.of(new byte[]{0x0A, 0x0B}),
                com.bloxbean.cardano.client.plutus.spec.BigIntPlutusData.of(7));
        try (var loader = besideHolder(tmp.resolve("classes"), ParamProbeValidator.class, h)) {
            Class<?> holder = loader.loadClass(ParamProbeValidator.class.getName());
            assertThatThrownBy(() -> ValidatorScripts.load(holder)).hasMessageContaining("is parameterized");
            PlutusV3Script applied = ValidatorScripts.load(holder, params);
            assertThat(HexUtil.encodeHexString(applied.getScriptHash())).isEqualTo(spike.get("hash"));
        }
        // Program.applyParams on the unapplied hand-off gives aiken blueprint apply's script.
        var program = JulcScriptAdapter.toProgram(h.cborHex()).applyParams(
                PlutusData.constr(0, PlutusData.bytes(new byte[]{0x0A, 0x0B}), PlutusData.integer(7)));
        assertThat(JulcScriptAdapter.scriptHash(program)).isEqualTo(spike.get("hash"));
    }

    @Test
    void traceLevelsGiveOtherHashesAndAreRecorded(@TempDir Path tmp) {
        var silent = buildCounter2(tmp.resolve("s"), TraceLevel.SILENT);
        var compact = buildCounter2(tmp.resolve("c"), TraceLevel.COMPACT);
        assertThat(compact.validator().hash()).isNotEqualTo(silent.validator().hash());
        assertThat(compact.record().traceLevel()).isEqualTo("compact");
        assertThat(silent.record().traceLevel()).isEqualTo("silent");
        // A compact build keeps the require keys as trace messages (the same keys the Java lowering uses, D5).
        assertThat(compact.validator().compiledCode()).contains(HexUtil.encodeHexString("increment must be positive".getBytes()));
        assertThat(silent.validator().compiledCode()).doesNotContain(HexUtil.encodeHexString("increment must be positive".getBytes()));
    }

    @Test
    void theBuildRecordNamesEveryInput(@TempDir Path tmp) {
        var r = buildCounter2(tmp.resolve("p"), TraceLevel.SILENT);
        BuildRecord rec = r.record();
        assertThat(rec.compilerVersion()).startsWith(AikenPins.COMPILER_VERSION);
        assertThat(rec.compilerSha256()).isEqualTo(TestAiken.compiler().sha256()).hasSize(64);
        assertThat(rec.stdlibVersion()).isEqualTo("v3.0.0");
        assertThat(rec.stdlibTreeHash()).isEqualTo(AikenPins.STDLIB_TREE_HASH);
        assertThat(rec.supportTreeHash()).isEqualTo(AikenResources.supportTreeHash());
        assertThat(rec.joustVersion()).isEqualTo(AikenPins.joustVersion());
        assertThat(rec.scriptHash()).isEqualTo(COUNTER2_SILENT);
        String json = rec.json();
        assertThat(BuildRecord.parse(json)).isEqualTo(rec);
        assertThat(json).startsWith("{\n  \"backend\": \"aiken\",\n  \"compiler\": {");
        var m = Json.object(json);
        assertThat(m.keySet()).containsExactly("backend", "compiler", "stdlib", "supportLibrary", "traceLevel", "scriptHash");
        assertThat(BuildRecord.resourcePath("org.example", "Counter2")).isEqualTo("META-INF/joust/onchain/org.example.Counter2.json");
        // The project is kept and builds again by hand with plain `aiken build` (hermetic).
        assertThat(Files.exists(r.projectDir().resolve("plutus.json"))).isTrue();
        assertThat(TestAiken.compiler().run(r.projectDir(), java.util.List.of("build", "-D")).exitCode()).isZero();
    }

    /** A class directory holding the holder's class file and the hand-off at its resource paths, loaded on its own. */
    static URLClassLoader besideHolder(Path root, Class<?> holder, ScriptHandOff h) throws Exception {
        String classFile = holder.getName().replace('.', '/') + ".class";
        Path target = root.resolve(classFile);
        Files.createDirectories(target.getParent());
        try (var in = holder.getClassLoader().getResourceAsStream(classFile)) {
            Files.write(target, in.readAllBytes());
        }
        for (String p : h.resourcePaths()) {
            Path f = root.resolve(p);
            Files.createDirectories(f.getParent());
            Files.writeString(f, h.json());
        }
        return new URLClassLoader(new URL[]{root.toUri().toURL()}, ClassLoader.getPlatformClassLoader());
    }
}
