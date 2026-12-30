package org.julclang.state.aiken;

import org.julclang.clientlib.PlutusDataAdapter;
import org.julclang.state.api.MapEntry;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.util.HexFormat;
import java.util.regex.Pattern;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * ADR-0026 M4 (F43 on ADR r26): the entry shape Aiken writes for a BigMap's writes is the JVM's. With {@code List<Data>}
 * reads and writes, the Aiken type {@code MapEntry} is not in the blueprint, so the static wire check (I1) does not see it.
 * {@code joust/bigmap}'s test {@code entry_is_the_jvm_map_entrys_encoding} pins {@code entry()} against raw data and two
 * CBOR strings; this test reads those strings from the module as shipped and compares them with the JVM's encoding of
 * {@code new MapEntry(key, present, value)}, so the two sides cannot drift apart.
 */
class BigMapEntryEncodingTest {

    static final byte[] KEY = "key".getBytes(StandardCharsets.UTF_8);
    static final byte[] VALUE = "value".getBytes(StandardCharsets.UTF_8);

    static String jvm(MapEntry e) {
        return PlutusDataAdapter.convert(e).serializeToHex();
    }

    @Test
    void theCborBigmapPinsEntriesTo_isTheJvmsEncodingOfMapEntry() {
        String bigmap = AikenResources.supportLibrary().entrySet().stream().filter(e -> e.getKey().endsWith("joust/bigmap.ak")).findFirst()
                .map(e -> new String(e.getValue(), StandardCharsets.UTF_8)).orElseThrow();
        var test = Pattern.compile("(?ms)^test entry_is_the_jvm_map_entrys_encoding\\(\\) \\{\\n(.*?)\\n\\}\\n").matcher(bigmap);
        assertThat(test.find()).as("bigmap.ak pins the entry shape").isTrue();
        String body = test.group(1);
        assertThat(body).contains("let key = #\"" + HexFormat.of().formatHex(KEY) + "\"", "let value = #\"" + HexFormat.of().formatHex(VALUE) + "\"");
        var present = Pattern.compile("serialise_data\\(entry\\(key, True, value\\)\\) == #\"([0-9a-f]+)\"").matcher(body);
        var absent = Pattern.compile("serialise_data\\(entry\\(key, False, #\"\"\\)\\) == #\"([0-9a-f]+)\"").matcher(body);
        assertThat(present.find() && absent.find()).as(body).isTrue();
        assertThat(present.group(1)).isEqualTo(jvm(new MapEntry(KEY, true, VALUE)));
        assertThat(absent.group(1)).isEqualTo(jvm(new MapEntry(KEY, false, new byte[0])));
    }
}
