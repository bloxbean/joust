package org.julclang.state.aiken;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.TreeMap;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** Project assembly (D4, D5): the layout, the aiken.toml JOUST writes, the stdlib check. No compiler needed. */
class AikenProjectTest {

    @Test
    void theProjectHoldsTheTomlLockStdlibSupportLibraryAndCallerFiles() {
        var project = AikenProject.builder("joust/counter2").files(TestAiken.counter2()).build();
        var files = project.files();
        assertThat(files).containsKeys("aiken.toml", "aiken.lock", "build/packages/packages.toml",
                "build/packages/aiken-lang-stdlib/aiken.toml", "build/packages/aiken-lang-stdlib/lib/aiken/collection/list.ak",
                "lib/joust/context.ak", "lib/joust/instance.ak", "lib/counter2/types.ak", "validators/counter2.ak");
        String toml = new String(files.get("aiken.toml"), StandardCharsets.UTF_8);
        assertThat(toml).contains("name = \"joust/counter2\"", "compiler = \"v1.1.23\"", "plutus = \"v3\"",
                "name = \"aiken-lang/stdlib\"", "version = \"v3.0.0\"");
        AikenProject.checkCompilerField(toml);
        assertThat(project.sources().keySet()).noneMatch(p -> p.startsWith("build/"));
        assertThat(new String(files.get("aiken.lock"), StandardCharsets.UTF_8)).contains("[[packages]]", "v3.0.0");
    }

    /** #254 C141: the version names every other file of the project, so a blueprint (preamble.version) names its project. */
    @Test
    void theVersionIsTheTreeHashOfTheRestOfTheProject() {
        var project = AikenProject.builder("joust/counter2").files(TestAiken.counter2()).build();
        var rest = project.files();
        String toml = new String(rest.remove("aiken.toml"), StandardCharsets.UTF_8);
        // #254 C161: aiken.toml is hashed too, with a placeholder for the version.
        var hashed = new TreeMap<>(rest);
        hashed.put("aiken.toml", AikenProject.aikenToml("joust/counter2", AikenProject.VERSION_PLACEHOLDER).getBytes(StandardCharsets.UTF_8));
        assertThat(project.version()).isEqualTo("0.0.0+" + AikenResources.treeHash(hashed));
        assertThat(toml).isEqualTo(AikenProject.aikenToml("joust/counter2", project.version()));
        // Two otherwise identical projects with other names: other versions.
        assertThat(AikenProject.builder("joust/other").files(TestAiken.counter2()).build().version()).isNotEqualTo(project.version());
        var other = new TreeMap<>(TestAiken.counter2());
        String v = other.keySet().stream().filter(p -> p.startsWith("validators/")).findFirst().orElseThrow();
        other.put(v, (new String(other.get(v), StandardCharsets.UTF_8) + "\n// another body\n").getBytes(StandardCharsets.UTF_8));
        assertThat(AikenProject.builder("joust/counter2").files(other).build().version()).isNotEqualTo(project.version());
        assertThatThrownBy(() -> AikenProject.aikenToml("joust/x", "1.0.0")).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void aCompilerFieldOtherThanThePinIsRefused() {
        String toml = AikenProject.aikenToml("joust/x");
        assertThatThrownBy(() -> AikenProject.checkCompilerField(toml.replace("v1.1.23", "v1.1.24")))
                .hasMessageContaining("not the pin v1.1.23");
        assertThatThrownBy(() -> AikenProject.checkCompilerField(toml.replace("compiler = \"v1.1.23\"\n", "")))
                .hasMessageContaining("compiler field is null");
        assertThatThrownBy(() -> AikenProject.checkCompilerField(toml + "compiler = \"v1.1.23\"\n"))
                .isInstanceOf(IllegalStateException.class);
    }

    @Test
    void callerFilesStayInTheirPlaces() {
        var b = AikenProject.builder("joust/x");
        assertThatThrownBy(() -> b.file("lib/joust/context.ak", "")).hasMessageContaining("lib/joust being JOUST's");
        assertThatThrownBy(() -> b.file("aiken.toml", "")).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> b.file("build/packages/aiken-lang-stdlib/lib/aiken/math.ak", "")).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> b.file("lib/../validators/x.ak", "")).isInstanceOf(IllegalArgumentException.class);
        // r28: a validator module may be nested (validators/<package path>/<contract>/script.ak), in lowercase segments only.
        b.file("validators/org/acme/counter/script.ak", "");
        assertThatThrownBy(() -> b.file("validators/Sub/x.ak", "")).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> b.file("validators/sub//x.ak", "")).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> b.file("validators/sub/../x.ak", "")).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> b.file("validators/9sub/x.ak", "")).isInstanceOf(IllegalArgumentException.class);
        b.file("lib/vault/types.ak", "");
        assertThatThrownBy(() -> b.file("lib/vault/types.ak", "")).hasMessageContaining("two files");
        assertThatThrownBy(() -> AikenProject.builder("Counter2")).hasMessageContaining("owner/project");
    }

    @Test
    void aTamperedStdlibOverrideIsJsc1403() {
        var tampered = new TreeMap<>(AikenResources.stdlib());
        tampered.put("lib/aiken/math.ak", new byte[]{1});
        assertThatThrownBy(() -> AikenProject.builder("joust/x").stdlib(tampered).build()).hasMessageStartingWith("JSC1403");
    }

    @Test
    void aProjectIsWrittenOnlyIntoAnEmptyDirectoryAndItsStdlibIsCheckedThere(@TempDir Path tmp) throws Exception {
        var project = AikenProject.builder("joust/counter2").files(TestAiken.counter2()).build();
        Path dir = project.writeTo(tmp.resolve("p"));
        assertThat(AikenResources.readDir(dir).keySet()).containsExactlyElementsOf(project.files().keySet());
        AikenProject.checkStdlib(dir);
        assertThatThrownBy(() -> project.writeTo(dir)).hasMessageContaining("not an empty directory");

        Files.writeString(dir.resolve("build/packages/aiken-lang-stdlib/lib/aiken/math.ak"), "// changed\n", java.nio.file.StandardOpenOption.APPEND);
        assertThatThrownBy(() -> AikenProject.checkStdlib(dir))
                .isInstanceOfSatisfying(AikenException.class, e -> assertThat(e.code()).isEqualTo("JSC1403"))
                .hasMessageContaining("aiken-lang-stdlib");
    }
}
