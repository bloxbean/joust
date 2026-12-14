package org.julclang.state.dsl;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;

import static org.junit.jupiter.api.Assertions.*;
import static org.junit.jupiter.api.Assumptions.assumeFalse;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

class JscCleanupTest {
    @Test
    void removesStaleSourcesAndPerContractLibraryManifests(@TempDir Path dir) throws Exception {
        var out = dir.resolve("out");
        var src = Files.createDirectory(dir.resolve("src"));
        var pkg = Files.createDirectories(out.resolve("pkg"));
        Files.writeString(pkg.resolve("Counter.java"), "stale");
        var manifests = Files.createDirectories(dir.resolve("META-INF/joust/java-libraries"));
        Files.writeString(manifests.resolve("pkg.Counter.json"), "{}");
        assertEquals(0, JscMain.run(new String[]{src.toString(), out.toString()}));
        assertTrue(Files.isDirectory(out));
        assertFalse(Files.exists(pkg));
        assertEquals(0, JscMain.libraryManifest(out, dir));
        assertFalse(Files.exists(manifests));
    }

    @Test
    void refusesAFileWhereTheGeneratedDirectoryShouldBe(@TempDir Path dir) throws Exception {
        var src = Files.createDirectory(dir.resolve("src"));
        var out = Files.writeString(dir.resolve("out"), "keep");
        var ex = assertThrows(IOException.class, () -> JscMain.run(new String[]{src.toString(), out.toString()}));
        assertTrue(ex.getMessage().contains(out.toString()), ex::getMessage);
        assertEquals("keep", Files.readString(out));
    }

    @Test
    void reportsTheFileItCannotDelete(@TempDir Path dir) throws Exception {
        assumeTrue(Files.getFileStore(dir).supportsFileAttributeView("posix"));
        var out = dir.resolve("out");
        var src = Files.createDirectory(dir.resolve("src"));
        var pkg = Files.createDirectories(out.resolve("pkg"));
        var stale = Files.writeString(pkg.resolve("Counter.java"), "stale");
        var original = Files.getPosixFilePermissions(pkg);
        try {
            Files.setPosixFilePermissions(pkg, PosixFilePermissions.fromString("r-xr-xr-x"));
            assumeFalse(Files.isWritable(pkg), "this user can write read-only directories");
            var ex = assertThrows(IOException.class, () -> JscMain.run(new String[]{src.toString(), out.toString()}));
            assertTrue(ex.getMessage().contains(stale.toString()), ex::getMessage);
        } finally {
            Files.setPosixFilePermissions(pkg, original);
        }
    }
}
