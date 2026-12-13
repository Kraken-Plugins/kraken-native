package com.kraken.api;

import com.kraken.api.mapping.Mapping;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashSet;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The error for a client without a mapping: the versions there are mappings for, and whether the client is older than
 * them, in which case it's the client that needs updating.
 */
class UnsupportedBuildExceptionTest {

    private static final String SHA256 = "e470c533a26e7879" + "0".repeat(48);

    private static ClientBuild build(String version) {
        return new ClientBuild(version, SHA256);
    }

    @Test
    void aClientOlderThanTheNewestMappingIsOutdated() {
        UnsupportedBuildException e = new UnsupportedBuildException(build("243.1"), "no 243.1.json", List.of("243.2"));
        assertTrue(e.outdated());
        assertEquals("No mapping for client 243.1 (build e470c533a26e7879): no 243.1.json (mappings for 243.2); "
                + "the client is out of date, update it through the Jagex Launcher", e.getMessage());
    }

    @Test
    void aClientNewerThanEveryMappingIsNotOutdated() {
        UnsupportedBuildException e = new UnsupportedBuildException(build("243.3"), "no 243.3.json", List.of("243.2"));
        assertFalse(e.outdated());
        assertEquals("No mapping for client 243.3 (build e470c533a26e7879): no 243.3.json (mappings for 243.2)",
                e.getMessage());
    }

    @Test
    void keepsOnlyVersionsInNumberOrder() {
        UnsupportedBuildException e = new UnsupportedBuildException(build("243.9"), "no 243.9.json",
                List.of("243.10", "notes", "243.2", "242.11", "243.2"));
        assertEquals(List.of("242.11", "243.2", "243.10"), e.supported());
        assertTrue(e.outdated(), "243.10 is newer than 243.9");
    }

    @Test
    void aMappingFromAnotherBinaryDoesNotSayWhichIsNewer() {
        UnsupportedBuildException e = new UnsupportedBuildException(build("243.2"), "made from a different binary");
        assertEquals(List.of(), e.supported());
        assertFalse(e.outdated());
        assertEquals("No mapping for client 243.2 (build e470c533a26e7879): made from a different binary",
                e.getMessage());
    }

    @Test
    void aVersionWithoutABundledMappingNamesTheBundledVersions() throws IOException {
        UnsupportedBuildException e = assertThrows(UnsupportedBuildException.class,
                () -> GameSession.mappingFor(build("1.0")));
        assertFalse(e.supported().isEmpty(), "the build lists the bundled mappings");
        assertEquals(new HashSet<>(Mapping.bundledVersions()), new HashSet<>(e.supported()));
        assertTrue(e.outdated(), "every bundled mapping is newer than client 1.0");
    }

    @Test
    void aFolderWithoutTheVersionNamesTheVersionsItHas(@TempDir Path dir) throws IOException {
        Files.writeString(dir.resolve("243.2.json"), "{}");
        Files.writeString(dir.resolve("243.3.txt"), "");
        UnsupportedBuildException e = assertThrows(UnsupportedBuildException.class,
                () -> GameSession.mappingFor(build("243.1"), dir));
        assertEquals(List.of("243.2"), e.supported());
        assertTrue(e.outdated());
    }

    @Test
    void aMissingFolderHasNoVersions(@TempDir Path dir) {
        UnsupportedBuildException e = assertThrows(UnsupportedBuildException.class,
                () -> GameSession.mappingFor(build("243.1"), dir.resolve("missing")));
        assertEquals(List.of(), e.supported());
        assertFalse(e.outdated());
    }
}
