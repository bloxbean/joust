package org.julclang.state.aiken;

import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.Map;
import java.util.Properties;
import java.util.TreeMap;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** The shipped resources: the stdlib's pinned tree hash (D5) and a fresh support-library index (D4). No compiler needed. */
class AikenResourcesTest {

    @Test
    void theVendoredStdlibHasThePinnedTreeHashCommitAndVersion() throws Exception {
        var stdlib = AikenResources.stdlib();
        assertThat(AikenResources.treeHash(stdlib)).isEqualTo(AikenPins.STDLIB_TREE_HASH);
        assertThat(stdlib).containsKeys("aiken.toml", "LICENSE", "README.md", "lib/aiken/collection/list.ak", "lib/cardano/transaction.ak");
        var record = new Properties();
        record.load(new java.io.StringReader(TestAiken.text(AikenResources.ROOT + "stdlib/STDLIB.sha256")));
        assertThat(record.getProperty("version")).isEqualTo(AikenPins.STDLIB_VERSION);
        assertThat(record.getProperty("commit")).isEqualTo(AikenPins.STDLIB_COMMIT);
        assertThat(record.getProperty("treeHash")).isEqualTo(AikenPins.STDLIB_TREE_HASH);
        assertThat(new String(stdlib.get("aiken.toml"), StandardCharsets.UTF_8)).contains("name = \"aiken-lang/stdlib\"");
    }

    @Test
    void aTamperedStdlibIsJsc1403() {
        var tampered = new TreeMap<>(AikenResources.stdlib());
        tampered.put("lib/aiken/math.ak", "pub fn evil() { True }".getBytes(StandardCharsets.UTF_8));
        assertThatThrownBy(() -> AikenResources.checkStdlib(tampered))
                .isInstanceOfSatisfying(AikenException.class, e -> assertThat(e.code()).isEqualTo("JSC1403"))
                .hasMessageContaining(AikenPins.STDLIB_TREE_HASH);
        var extra = new TreeMap<>(AikenResources.stdlib());
        extra.put("lib/aiken/extra.ak", new byte[0]);
        assertThatThrownBy(() -> AikenResources.checkStdlib(extra)).hasMessageStartingWith("JSC1403");
    }

    @Test
    void theSupportLibraryResourcesAreItsSources() {
        Path sources = Path.of(System.getProperty("joust.aiken.supportSources"));
        var onDisk = new TreeMap<String, byte[]>();
        AikenResources.readDir(sources.resolve("lib")).forEach((p, b) -> onDisk.put("lib/" + p, b));
        var shipped = AikenResources.supportLibrary();
        assertThat(shipped.keySet()).containsExactlyElementsOf(onDisk.keySet());
        assertThat(AikenResources.treeHash(shipped)).isEqualTo(AikenResources.treeHash(onDisk));
        assertThat(shipped.keySet()).contains("lib/joust/context.ak", "lib/joust/instance.ak", "lib/joust/payout.ak",
                "lib/joust/debug.ak", "lib/joust/bytes.ak", "lib/joust/math.ak", "lib/joust/crypto.ak", "lib/joust/list.ak",
                "lib/joust/time.ak", "lib/joust/value.ak", "lib/joust/funds.ak", "lib/joust/address.ak", "lib/joust/map.ak",
                "lib/joust/bits.ak");
        assertThat(AikenResources.supportTreeHash()).hasSize(64);
    }

    /** The tree hash's line format, checked by hand: sha256("a\t<sha256('x')>\nb/c\t<sha256('')>\n"). */
    @Test
    void theTreeHashIsOverSortedPathAndDigestLines() {
        var files = new TreeMap<String, byte[]>();
        files.put("b/c", new byte[0]);
        files.put("a", "x".getBytes(StandardCharsets.UTF_8));
        String lines = "a\t" + AikenResources.sha256Hex("x".getBytes(StandardCharsets.UTF_8)) + "\n"
                + "b/c\t" + AikenResources.sha256Hex(new byte[0]) + "\n";
        assertThat(AikenResources.treeHash(files)).isEqualTo(AikenResources.sha256Hex(lines.getBytes(StandardCharsets.UTF_8)));
        assertThat(AikenResources.treeHash(Map.of("a", "x".getBytes(StandardCharsets.UTF_8), "b/c", new byte[0])))
                .isEqualTo(AikenResources.treeHash(files));
    }

    @Test
    void extractedTreesHashAsShipped(@org.junit.jupiter.api.io.TempDir Path tmp) {
        AikenResources.extractStdlib(tmp.resolve("std"));
        assertThat(AikenResources.treeHash(tmp.resolve("std"))).isEqualTo(AikenPins.STDLIB_TREE_HASH);
        AikenResources.extractSupportLibrary(tmp.resolve("sup"));
        assertThat(AikenResources.treeHash(tmp.resolve("sup"))).isEqualTo(AikenResources.supportTreeHash());
    }

    @Test
    void thePinsAreTheAdrs() {
        assertThat(AikenPins.COMPILER_VERSION).isEqualTo("v1.1.23");
        assertThat(AikenPins.STDLIB_VERSION).isEqualTo("v3.0.0");
        assertThat(AikenPins.joustVersion()).isNotBlank();
    }
}
