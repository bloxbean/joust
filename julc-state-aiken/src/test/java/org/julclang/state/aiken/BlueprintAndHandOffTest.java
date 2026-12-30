package org.julclang.state.aiken;

import org.julclang.clientlib.ValidatorOutput;
import org.junit.jupiter.api.Test;

import java.util.HexFormat;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** The blueprint reader and the hand-off's encoding, without a compiler. */
class BlueprintAndHandOffTest {

    /** The Plutus V3 hash of {@code code} (hex), as Aiken writes it. */
    static String h(String code) {
        return Blake2b.plutusV3ScriptHash(HexFormat.of().parseHex(code));
    }

    static String handler(String title, String code, String params) {
        return handler(title, code, h(code), params);
    }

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
        var bp = Blueprint.parse(blueprint(handler("x.x.mint", "4401020304", ""), handler("x.x.spend", "4401020304", ""),
                handler("x.x.else", "4401020304", ""), handler("y.y.spend", "4105", "")));
        assertThat(bp.compilerVersion()).isEqualTo("v1.1.23+8949565");
        assertThat(bp.validators().keySet()).containsExactly("x.x", "y.y");
        var x = bp.validator("x.x");
        assertThat(x.handlers()).containsExactly("mint", "spend", "else");
        assertThat(x.hash()).isEqualTo(h("4401020304"));
        assertThat(x.parameterized()).isFalse();
        assertThat(bp.definitions()).containsKey("x/types/State");
        assertThatThrownBy(() -> bp.validator("z.z")).hasMessageContaining("no validator z.z").hasMessageContaining("x.x");

        var split = Blueprint.parse(blueprint(handler("x.x.mint", "4401020304", ""), handler("x.x.spend", "4401020305", "")));
        assertThatThrownBy(() -> split.validator("x.x")).hasMessageContaining("not one script");
        var params = Blueprint.parse(blueprint(handler("p.p.spend", "4105", "\"parameters\": [{\"title\": \"params\"}], ")));
        assertThat(params.validator("p.p").parameterized()).isTrue();
    }

    @Test
    void theHandOffWrapsCompiledCodeOnceMore() {
        // Lengths across the CBOR length forms: 1-byte, 2-byte, 3-byte heads.
        for (int n : new int[]{3, 23, 24, 255, 256, 65535, 70000}) {
            byte[] flat = new byte[n];
            String compiled = HexFormat.of().formatHex(ScriptHandOff.cborBytes(flat));
            var ho = new ScriptHandOff("org.example.XValidator", compiled, h(compiled), false);
            assertThat(ho.sizeBytes()).isEqualTo(n);
            assertThat(ho.cborHex()).isEqualTo(HexFormat.of().formatHex(ScriptHandOff.cborBytes(ScriptHandOff.cborBytes(flat))));
        }
        assertThatThrownBy(() -> new ScriptHandOff("a.B", "0102", h("0102"), false)).hasMessageContaining("not a CBOR byte string");
        assertThatThrownBy(() -> new ScriptHandOff("a.B", "430102", h("430102"), false)).hasMessageContaining("length");
        assertThatThrownBy(() -> new ScriptHandOff("", "4100", h("4100"), false)).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void theHandOffIsJulcsTextForParameterizedValidatorsToo() {
        var ho = new ScriptHandOff("org.example.Outer$VaultValidator", "4100", h("4100"), true);
        assertThat(ho.simpleName()).isEqualTo("VaultValidator");
        assertThat(ho.json()).isEqualTo(new ValidatorOutput("PlutusScriptV3", "multi", "VaultValidator", ho.cborHex(), "",
                "PARAMS:PlutusData", 1, "org.example.Outer$VaultValidator").toJson());
        var out = ValidatorOutput.fromJson(ho.json());
        assertThat(out.paramList()).singleElement().satisfies(p -> {
            assertThat(p.name()).isEqualTo("PARAMS");
            assertThat(p.type()).isEqualTo("PlutusData");
        });
        assertThat(new ScriptHandOff("Top", "4100", h("4100"), false).resourcePaths()).containsExactly("META-INF/plutus/Top.plutus.json");
        var two = Blueprint.parse(blueprint(handler("p.p.spend", "4105", "\"parameters\": [{\"title\": \"a\"}, {\"title\": \"b\"}], ")));
        assertThatThrownBy(() -> ScriptHandOff.of("a.PValidator", two.validator("p.p"))).hasMessageContaining("at most one");
    }

    /** R7: the hash is the code's, recomputed here (BLAKE2b-224 of 0x03 ‖ compiledCode), never taken on trust. */
    @Test
    void theHashIsTheCodesHash() {
        // Against cardano-client-lib's BLAKE2b, across block boundaries.
        var random = new java.util.Random(7);
        for (int n : new int[]{0, 1, 27, 127, 128, 129, 255, 256, 257, 1000, 4096}) {
            byte[] b = new byte[n];
            random.nextBytes(b);
            assertThat(Blake2b.hash(28, b)).as("blake2b-224 of " + n + " bytes")
                    .isEqualTo(com.bloxbean.cardano.client.crypto.Blake2bUtil.blake2bHash224(b));
            assertThat(Blake2b.hash(32, b)).as("blake2b-256 of " + n + " bytes")
                    .isEqualTo(com.bloxbean.cardano.client.crypto.Blake2bUtil.blake2bHash256(b));
        }
        assertThatThrownBy(() -> new ScriptHandOff("a.B", "4100", "zz", false)).hasMessageContaining("56 lower-case hex");
        assertThatThrownBy(() -> new ScriptHandOff("a.B", "4100", h("4100").toUpperCase(java.util.Locale.ROOT), false))
                .hasMessageContaining("56 lower-case hex");
        assertThatThrownBy(() -> new ScriptHandOff("a.B", "4100", h("4101"), false)).hasMessageContaining("is not the code's");
        assertThatThrownBy(() -> Blueprint.parse(blueprint(handler("x.x.spend", "4100", h("4101"), ""))))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("x.x.spend").hasMessageContaining("is not the code's");
    }

    /** R8, C10: a malformed blueprint is an IllegalArgumentException (JSC1404 once wrapped), never a ClassCastException. */
    @Test
    void aMalformedBlueprintIsRefused() {
        assertThatThrownBy(() -> Blueprint.parse("{\"validators\":[1]}")).isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("not an object");
        assertThatThrownBy(() -> Blueprint.parse("{}")).isInstanceOf(IllegalArgumentException.class).hasMessageContaining("no validators");
        assertThatThrownBy(() -> Blueprint.parse(blueprint(handler("p.p.spend", "4105", "\"parameters\": \"x\", "))))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("parameters");
        assertThatThrownBy(() -> Blueprint.parse(blueprint(handler("p.p.spend", "4105", "\"parameters\": {}, "))))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("parameters");
        assertThatThrownBy(() -> Blueprint.parse(blueprint(handler("p.p.spend", "4105", "\"parameters\": [null], "))))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("parameters");
        assertThatThrownBy(() -> Blueprint.parse("{\"validators\": [], \"definitions\": []}"))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("definitions");
        assertThatThrownBy(() -> Blueprint.parse("{\"validators\": [{\"title\": \"x.x.spend\", \"compiledCode\": 1, \"hash\": \"\"}]}"))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("compiledCode");
    }

    /**
     * C11, r2 C17: the hand-off's text does not depend on the default locale. It is what JuLC's writer
     * ({@code ValidatorOutput.toJson}) writes under the root locale, with ASCII digits. JuLC's writer is itself
     * locale-dependent: under ar-EG it writes {@code "sizeBytes": ٢٧٣٢}, which is not JSON. JOUST deliberately writes the
     * root-locale text (reported upstream by the maintainers).
     */
    @Test
    void theHandOffIsTheSameTextInAnyLocale() {
        byte[] flat = new byte[1234];
        String code = HexFormat.of().formatHex(ScriptHandOff.cborBytes(flat));
        var ho = new ScriptHandOff("org.example.XValidator", code, h(code), false);
        java.util.Locale saved = java.util.Locale.getDefault();
        try {
            java.util.Locale.setDefault(java.util.Locale.ROOT);
            String reference = new ValidatorOutput("PlutusScriptV3", "multi", "XValidator", ho.cborHex(), h(code), "", 1234,
                    "org.example.XValidator").toJson();
            assertThat(ho.json()).as("root").isEqualTo(reference);
            for (String tag : new String[]{"ar-EG", "hi-IN-u-nu-deva", "th-TH-u-nu-thai", "fa-IR", "de-DE"}) {
                java.util.Locale.setDefault(java.util.Locale.forLanguageTag(tag));
                // Compared inside the locale: the text is the root-locale reference, byte for byte.
                assertThat(ho.json()).as(tag).isEqualTo(reference).contains("\"sizeBytes\": 1234");
                assertThat(Json.object(ho.json()).get("sizeBytes")).as(tag).isEqualTo(java.math.BigInteger.valueOf(1234));
                assertThat(Json.quote("\u0001")).as(tag).isEqualTo("\"\\u0001\"");
            }
        } finally {
            java.util.Locale.setDefault(saved);
        }
    }
}
