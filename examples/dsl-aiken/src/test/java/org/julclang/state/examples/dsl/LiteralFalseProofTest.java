package org.julclang.state.examples.dsl;

import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.TreeMap;

import static org.junit.jupiter.api.Assertions.*;

/**
 * #253 r10 C367: the parts of {@link LiteralFalseProof}. Its proof on the kept project and the probes are
 * {@link AikenMutationTest#literalFalseProof_holdsOnCoinsAndDex_andOnNothingElse}.
 */
class LiteralFalseProofTest {
    /** #253 r11 C380: the walk takes every .ak file under the root but build/, in any directory, and marks every link. */
    @Test
    void files_walkTheWholeRoot_butItsBuildOutput(@org.junit.jupiter.api.io.TempDir java.nio.file.Path root) throws Exception {
        for (String f : List.of("lib/a.ak", "env/default.ak", "notes/deep/n.ak", "validators/v.ak", "build/packages/x/lib/s.ak", "aiken.toml", "README.md")) {
            var p = root.resolve(f);
            java.nio.file.Files.createDirectories(p.getParent());
            java.nio.file.Files.writeString(p, "pub fn f() { True }\n");
        }
        java.nio.file.Files.createSymbolicLink(root.resolve("lib/l.ak"), root.resolve("lib/a.ak"));
        java.nio.file.Files.createSymbolicLink(root.resolve("linked"), root.resolve("notes"));
        assertEquals(List.of("<aiken.toml version>", "<build/packages>", "<symlink> lib/l.ak", "<symlink> linked", "aiken.toml", "env/default.ak", "lib/a.ak", "notes/deep/n.ak", "validators/v.ak"),
                List.copyOf(LiteralFalseProof.files(root).keySet()));
        assertThrows(AikenMutationTest.Unprovable.class, () -> LiteralFalseProof.provedReach(LiteralFalseProof.files(root), "f"), "not the pinned project");
        assertTrue(LiteralFalseProof.files(root).get(LiteralFalseProof.PACKAGES).startsWith("build/packages"), "no stdlib: not the pinned packages");
    }

    /**
     * #262 (#254 C141 on this branch): aiken.toml's version is {@code 0.0.0+<tree hash>} of the project as assembled
     * (every file but plutus.json and build/ outside build/packages; aiken.toml with the placeholder): any other version,
     * or a file changed after it, fails.
     */
    @Test
    void theVersion_isTheProjectsOwnTreeHash(@org.junit.jupiter.api.io.TempDir java.nio.file.Path root) throws Exception {
        var files = new TreeMap<String, String>(Map.of("lib/a.ak", "pub fn f() { True }\n", "build/packages/packages.toml", "x\n",
                "aiken.lock", "y\n"));
        String placeholder = "name = \"p/q\"\nversion = \"0.0.0+" + "0".repeat(64) + "\"\n";
        var hashed = new TreeMap<String, byte[]>();
        files.forEach((k, v) -> hashed.put(k, v.getBytes(java.nio.charset.StandardCharsets.UTF_8)));
        hashed.put("aiken.toml", placeholder.getBytes(java.nio.charset.StandardCharsets.UTF_8));
        String hash = org.julclang.state.aiken.AikenResources.treeHash(hashed);
        for (var e : files.entrySet()) {
            java.nio.file.Files.createDirectories(root.resolve(e.getKey()).getParent());
            java.nio.file.Files.writeString(root.resolve(e.getKey()), e.getValue());
        }
        java.nio.file.Files.writeString(root.resolve("aiken.toml"), placeholder.replace("0".repeat(64), hash));
        // The build output is no part of it.
        java.nio.file.Files.writeString(root.resolve("plutus.json"), "{}\n");
        java.nio.file.Files.writeString(root.resolve("build/aiken-compile.lock"), "");
        assertNull(LiteralFalseProof.versionProblem(root));
        assertEquals("version = \"0.0.0+<tree hash>\"", LiteralFalseProof.tomlPinned(placeholder.replace("0".repeat(64), hash)).lines().toList().get(1));
        java.nio.file.Files.writeString(root.resolve("lib/a.ak"), "pub fn f() { False }\n");
        assertNotNull(LiteralFalseProof.versionProblem(root), "a file changed after the version");
        java.nio.file.Files.writeString(root.resolve("lib/a.ak"), files.get("lib/a.ak"));
        java.nio.file.Files.writeString(root.resolve("build/packages/extra.ak"), "pub fn g() { True }\n");
        assertNotNull(LiteralFalseProof.versionProblem(root), "a package file more");
        java.nio.file.Files.delete(root.resolve("build/packages/extra.ak"));
        assertNull(LiteralFalseProof.versionProblem(root));
        java.nio.file.Files.writeString(root.resolve("aiken.toml"), placeholder.replace("0".repeat(64), "1".repeat(64)));
        assertNotNull(LiteralFalseProof.versionProblem(root), "another hash");
        java.nio.file.Files.writeString(root.resolve("aiken.toml"), "name = \"p/q\"\nversion = \"0.0.0\"\n");
        assertNotNull(LiteralFalseProof.versionProblem(root), "no hash");
    }

    @Test
    void regions_areEveryTopLevelItem_constantsAndCodeAfterTheTestsMarkerIncluded() {
        String text = "use joust/instance\n\nconst c = instance.f\n\n/// doc\npub fn g() {\n  c(1)\n}\n\n// ---- tests\n\npub fn h() { g() }\n\ntest t() { h() }\n";
        var keys = LiteralFalseProof.regions("lib/joust/m.ak", text).stream().map(LiteralFalseProof.Region::key).toList();
        assertEquals(List.of("use joust/instance", "const c", "fn g", "fn h", "test t"), keys);
        assertThrows(AikenMutationTest.Unprovable.class, () -> LiteralFalseProof.regions("lib/joust/m.ak", "x\nfn g() { 1 }\n"), "code before the first item");
        assertEquals(List.of("fn g"), LiteralFalseProof.regions("lib/joust/m.ak", "// a comment\nfn g() { 1 }\n").stream().map(LiteralFalseProof.Region::key).toList());
    }

    @Test
    void references_areEveryWord_shadowingAndNamesInLiteralsOrCommentsAside() {
        var files = new TreeMap<String, String>(Map.of(
                "lib/joust/a.ak", "pub fn target() { True }\n\npub fn local_shadow(target: Int) { target + 1 }\n\npub fn quoted() { trace @\"target\" // target\n True }\n",
                "lib/joust/b.ak", "use joust/a.{local_shadow as ls}\n\npub fn via_alias() { ls(1) }\n"));
        var reach = LiteralFalseProof.reach(files, "target");
        assertTrue(reach.tracked("lib/joust/b.ak", "local_shadow"), "a parameter named like the target makes its function a reference: the safe direction");
        assertTrue(reach.tracked("lib/joust/b.ak", "ls") && reach.tracked("lib/joust/b.ak", "via_alias"), "through the alias");
        assertFalse(reach.tracked("lib/joust/b.ak", "quoted"), "a name in a literal or a comment is none");
    }

    @Test
    void aValidatorsOwnName_isTrackedInItsFileOnly_aLibraryModulesEverywhere() {
        var files = new TreeMap<String, String>(Map.of(
                "lib/joust/a.ak", "pub fn target() { True }\n",
                "validators/x.ak", "fn helper() { a.target() }\n\nvalidator x {\n  spend(d, r, o, tx) { helper() }\n}\n",
                "validators/y.ak", "fn helper() { True }\n\nvalidator y {\n  spend(d, r, o, tx) { helper() }\n}\n",
                "lib/org/julclang/state/examples/dsl/x/transitions.ak", "pub fn shared() { a.target() }\n",
                "validators/z.ak", "validator z {\n  spend(d, r, o, tx) { transitions.shared() }\n}\n"));
        var reach = LiteralFalseProof.reach(files, "target");
        assertTrue(reach.tracked("validators/x.ak", "helper"));
        assertFalse(reach.tracked("validators/y.ak", "helper"), "y's helper is its own: no use names a validator module");
        assertTrue(reach.tracked("validators/z.ak", "shared"), "a library module's name is tracked everywhere");
        assertTrue(reach.sites().stream().anyMatch(r -> r.file().equals("validators/z.ak")));
        assertTrue(reach.sites().stream().noneMatch(r -> r.file().equals("validators/y.ak")));
    }

    /** #253 r10: Aiken lets a validator module import another; any use naming one proves nothing, however it is written. */
    @Test
    void aUseNamingAValidatorModule_provesNothing() {
        for (String use : List.of("use x", "use x as c", "use x.{helper}", "  use x.{\n  helper,\n}", "pub use x")) {
            var files = new TreeMap<String, String>(Map.of(
                    "lib/joust/a.ak", "pub fn target() { True }\n",
                    "validators/x.ak", "pub fn helper() { a.target() }\n\nvalidator x {\n  spend(d, r, o, tx) { helper() }\n}\n",
                    "validators/y.ak", use + "\n\nvalidator y {\n  spend(d, r, o, tx) { True }\n}\n"));
            assertThrows(AikenMutationTest.Unprovable.class, () -> LiteralFalseProof.reach(files, "target"), use);
        }
        var fine = new TreeMap<String, String>(Map.of("lib/joust/a.ak", "pub fn target() { True }\n",
                "validators/y.ak", "use joust/a\n// use x\nvalidator y {\n  spend(d, r, o, tx) { trace @\"use x\"\n a.target() }\n}\n",
                "validators/x.ak", "validator x {\n  spend(d, r, o, tx) { True }\n}\n", "validators/xs.ak", "validator xs {\n  spend(d, r, o, tx) { True }\n}\n"));
        assertDoesNotThrow(() -> LiteralFalseProof.reach(fine, "target"), "a library module, a comment and a literal name none");
    }

    @Test
    void aContractsOccurrence_isAnAllowedCallOnly() {
        var files = new TreeMap<String, String>(Map.of(
                "lib/joust/effects.ak", "pub fn by_action(a, staked) { instance.is_state_address_of(a, staked) }\n\npub fn mint_matches(by_action: Int) { True }\n",
                "lib/joust/instance.ak", "pub fn is_state_address_of(a, staked) { if staked { is_staked_state_address(a) } else { True } }\n\npub fn is_staked_state_address(a) { True }\n"));
        java.util.function.Function<String, String> judge = code -> {
            var f = new TreeMap<>(files);
            f.put("validators/coins.ak", "fn j__settle(t) {\n  " + code + "\n}\n\nvalidator coins {\n  spend(d, r, o, tx) { j__settle(tx) }\n}\n");
            var reach = LiteralFalseProof.reach(f, LiteralFalseProof.TARGET);
            return reach.sites().stream().filter(r -> r.file().startsWith("validators/")).map(r -> LiteralFalseProof.disallowed(r, reach))
                    .filter(java.util.Objects::nonNull).findFirst().orElse(null);
        };
        assertNull(judge.apply("effects.by_action(t, [0, 1],\n    False,\n  ) && effects.mint_matches(t, 2)"));
        assertNotNull(judge.apply("effects.by_action(t, [0, 1], True)"), "True");
        assertNotNull(judge.apply("effects.by_action(t, [0, 1], flag)"), "a variable");
        assertNotNull(judge.apply("by_action(t, [0, 1], False)"), "unqualified");
        assertNotNull(judge.apply("list.any(t, effects.by_action)"), "a value");
        assertNotNull(judge.apply("instance.is_state_address_of(t, False)"), "another tracked function");
        assertNotNull(judge.apply("xeffects.by_action(t, False)"), "another qualifier");
    }

    /** The kept project's sites and digests, printed (for review and the pins). */
    @Test
    void printsTheKeptProjectsSites() {
        var reach = LiteralFalseProof.reach(LiteralFalseProof.files(AikenMutationTest.PROJECT), LiteralFalseProof.TARGET);
        LiteralFalseProof.librarySites(reach).forEach((k, v) -> System.out.println("[literal-false] LIB\t" + k + "\t" + v));
        LiteralFalseProof.contractSites(reach).forEach(k -> System.out.println("[literal-false] CONTRACT\t" + k));
    }
}
