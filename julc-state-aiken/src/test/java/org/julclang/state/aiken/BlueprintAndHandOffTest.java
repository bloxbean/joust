package org.julclang.state.aiken;

import org.julclang.clientlib.ValidatorOutput;
import org.junit.jupiter.api.Test;

import java.util.HexFormat;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** The blueprint reader and the hand-off's encoding, without a compiler. */
class BlueprintAndHandOffTest {

    static String handler(String title, String code, String hash, String params) {
        return "{\"title\": \"" + title + "\", \"redeemer\": {\"schema\": {\"$ref\": \"#/definitions/Data\"}}, " + params
                + "\"compiledCode\": \"" + code + "\", \"hash\": \"" + hash + "\"}";
    }

    static String blueprint(String... handlers) {
        return "{\"preamble\": {\"title\": \"joust/x\", \"plutusVersion\": \"v3\", \"compiler\": {\"name\": \"Aiken\", \"version\": \"v1.1.23+8949565\"}},"
                + " \"validators\": [" + String.join(", ", handlers) + "],"
                + " \"definitions\": {\"x/types/State\": {\"title\": \"State\", \"anyOf\": [{\"dataType\": \"constructor\", \"index\": 0, \"fields\": []}]}}}";
    }

    @Test
    void handlersOfOneValidatorAreOneScript() {
        var bp = Blueprint.parse(blueprint(handler("x.x.mint", "4401020304", "aa", ""), handler("x.x.spend", "4401020304", "aa", ""),
                handler("x.x.else", "4401020304", "aa", ""), handler("y.y.spend", "4105", "bb", "")));
        assertThat(bp.compilerVersion()).isEqualTo("v1.1.23+8949565");
        assertThat(bp.validators().keySet()).containsExactly("x.x", "y.y");
        var x = bp.validator("x.x");
        assertThat(x.handlers()).containsExactly("mint", "spend", "else");
        assertThat(x.hash()).isEqualTo("aa");
        assertThat(x.parameterized()).isFalse();
        assertThat(bp.definitions()).containsKey("x/types/State");
        assertThatThrownBy(() -> bp.validator("z.z")).hasMessageContaining("no validator z.z").hasMessageContaining("x.x");

        var split = Blueprint.parse(blueprint(handler("x.x.mint", "4401020304", "aa", ""), handler("x.x.spend", "4401020305", "ab", "")));
        assertThatThrownBy(() -> split.validator("x.x")).hasMessageContaining("not one script");
        var params = Blueprint.parse(blueprint(handler("p.p.spend", "4105", "cc", "\"parameters\": [{\"title\": \"params\"}], ")));
        assertThat(params.validator("p.p").parameterized()).isTrue();
    }

    @Test
    void theHandOffWrapsCompiledCodeOnceMore() {
        // Lengths across the CBOR length forms: 1-byte, 2-byte, 3-byte heads.
        for (int n : new int[]{3, 23, 24, 255, 256, 65535, 70000}) {
            byte[] flat = new byte[n];
            String compiled = HexFormat.of().formatHex(ScriptHandOff.cborBytes(flat));
            var h = new ScriptHandOff("org.example.XValidator", compiled, "ab", false);
            assertThat(h.sizeBytes()).isEqualTo(n);
            assertThat(h.cborHex()).isEqualTo(HexFormat.of().formatHex(ScriptHandOff.cborBytes(ScriptHandOff.cborBytes(flat))));
        }
        assertThatThrownBy(() -> new ScriptHandOff("a.B", "0102", "ab", false)).hasMessageContaining("not a CBOR byte string");
        assertThatThrownBy(() -> new ScriptHandOff("a.B", "430102", "ab", false)).hasMessageContaining("length");
        assertThatThrownBy(() -> new ScriptHandOff("", "4100", "ab", false)).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void theHandOffIsJulcsTextForParameterizedValidatorsToo() {
        var h = new ScriptHandOff("org.example.Outer$VaultValidator", "4100", "abcd", true);
        assertThat(h.simpleName()).isEqualTo("VaultValidator");
        assertThat(h.json()).isEqualTo(new ValidatorOutput("PlutusScriptV3", "multi", "VaultValidator", h.cborHex(), "",
                "PARAMS:PlutusData", 1, "org.example.Outer$VaultValidator").toJson());
        var out = ValidatorOutput.fromJson(h.json());
        assertThat(out.paramList()).singleElement().satisfies(p -> {
            assertThat(p.name()).isEqualTo("PARAMS");
            assertThat(p.type()).isEqualTo("PlutusData");
        });
        assertThat(new ScriptHandOff("Top", "4100", "ab", false).resourcePaths()).containsExactly("META-INF/plutus/Top.plutus.json");
        var two = Blueprint.parse(blueprint(handler("p.p.spend", "4105", "cc", "\"parameters\": [{\"title\": \"a\"}, {\"title\": \"b\"}], ")));
        assertThatThrownBy(() -> ScriptHandOff.of("a.PValidator", two.validator("p.p"))).hasMessageContaining("at most one");
    }
}
