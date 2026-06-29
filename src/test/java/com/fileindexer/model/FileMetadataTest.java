package com.fileindexer.model;

import org.junit.jupiter.api.Test;

import java.nio.file.Paths;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class FileMetadataTest {

    @Test
    void equalInstancesAreEqualAndShareHashCode() {
        FileMetadata a = FileMetadata.of("/tmp/a.txt", 10, 1000, "abc", "txt");
        FileMetadata b = FileMetadata.of("/tmp/a.txt", 10, 1000, "abc", "txt");

        assertEquals(a, b);
        assertEquals(a.hashCode(), b.hashCode());
    }

    @Test
    void differingFieldsBreakEquality() {
        FileMetadata base = FileMetadata.of("/tmp/a.txt", 10, 1000, "abc", "txt");

        assertNotEquals(base, FileMetadata.of("/tmp/b.txt", 10, 1000, "abc", "txt"));
        assertNotEquals(base, FileMetadata.of("/tmp/a.txt", 11, 1000, "abc", "txt"));
        assertNotEquals(base, FileMetadata.of("/tmp/a.txt", 10, 2000, "abc", "txt"));
        assertNotEquals(base, FileMetadata.of("/tmp/a.txt", 10, 1000, "xyz", "txt"));
    }

    @Test
    void pathIsNormalizedToAbsolute() {
        FileMetadata meta = new FileMetadata(Paths.get("a/../a.txt"), 1, 1, "", "txt");
        assertTrue(meta.path().isAbsolute());
        assertTrue(meta.path().toString().endsWith("a.txt"));
    }

    @Test
    void withChecksumReplacesOnlyChecksum() {
        FileMetadata original = FileMetadata.of("/tmp/a.txt", 10, 1000, FileMetadata.NO_CHECKSUM, "txt");
        FileMetadata updated = original.withChecksum("deadbeef");

        assertEquals("deadbeef", updated.checksum());
        assertEquals(original.size(), updated.size());
        assertEquals(original.path(), updated.path());
        assertEquals(original.lastModifiedMillis(), updated.lastModifiedMillis());
        assertEquals(original.fileType(), updated.fileType());
    }

    @Test
    void typeOfDerivesLowerCasedExtension() {
        assertEquals("pdf", FileMetadata.typeOf(Paths.get("Report.PDF")));
        assertEquals("gz", FileMetadata.typeOf(Paths.get("archive.tar.gz")));
        assertEquals("<none>", FileMetadata.typeOf(Paths.get("README")));
        assertEquals("<none>", FileMetadata.typeOf(Paths.get(".gitignore")));
        assertEquals("<none>", FileMetadata.typeOf(Paths.get("trailingdot.")));
    }
}
