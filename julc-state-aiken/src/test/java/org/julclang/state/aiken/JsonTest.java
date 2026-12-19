package org.julclang.state.aiken;

import org.junit.jupiter.api.Test;

import java.math.BigInteger;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class JsonTest {

    @Test
    void readsWhatItWrites() {
        var m = new LinkedHashMap<String, Object>();
        m.put("s", "a \"quoted\"\\ line\nand\ttab \u0001 é");
        m.put("n", new BigInteger("123456789012345678901234567890"));
        m.put("neg", BigInteger.valueOf(-5));
        m.put("b", true);
        m.put("z", null);
        m.put("l", List.of(BigInteger.ONE, "x", List.of(), Map.of()));
        String text = Json.write(m);
        assertThat(Json.parse(text)).isEqualTo(m);
        assertThat(text).endsWith("}\n").contains("\"s\": \"a \\\"quoted\\\"\\\\ line\\nand\\ttab \\u0001 é\"");
    }

    @Test
    void readsCip57AndEscapes() {
        var m = Json.object("{\"a\": [1, 2.5, -3e2, \"\\u00e9\\/\"], \"$ref\": \"#/definitions/joust~1context~1Ctx\"}");
        assertThat((List<?>) m.get("a")).hasSize(4).element(3).isEqualTo("é/");
        assertThat(m.get("$ref")).isEqualTo("#/definitions/joust~1context~1Ctx");
    }

    @Test
    void refusesMalformedText() {
        assertThatThrownBy(() -> Json.parse("{\"a\": 1,}")).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> Json.parse("[1] x")).hasMessageContaining("trailing");
        assertThatThrownBy(() -> Json.parse("{\"a\": 1, \"a\": 2}")).hasMessageContaining("duplicate");
        assertThatThrownBy(() -> Json.parse("\"open")).hasMessageContaining("unterminated");
        assertThatThrownBy(() -> Json.object("[]")).hasMessageContaining("not a JSON object");
    }
}
