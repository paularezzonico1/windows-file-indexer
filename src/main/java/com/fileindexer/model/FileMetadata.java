package com.fileindexer.model;

import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.Objects;

/**
 * Immutable snapshot of the indexed attributes of a single file.
 *
 * <p>Holds the canonical path, size in bytes, last-modified time (epoch millis),
 * a SHA-256 checksum of the file contents, and a coarse file-type classification
 * (the lower-cased extension, or {@code "<none>"} when the file has no extension).
 *
 * <p>Equality and hashing are value-based so instances can be deduplicated and
 * compared in tests and collections.
 */
public final class FileMetadata {

    /** Sentinel checksum used when the digest has not (yet) been computed. */
    public static final String NO_CHECKSUM = "";

    private final Path path;
    private final long size;
    private final long lastModifiedMillis;
    private final String checksum;
    private final String fileType;

    public FileMetadata(Path path, long size, long lastModifiedMillis, String checksum, String fileType) {
        this.path = Objects.requireNonNull(path, "path").toAbsolutePath().normalize();
        this.size = size;
        this.lastModifiedMillis = lastModifiedMillis;
        this.checksum = Objects.requireNonNull(checksum, "checksum");
        this.fileType = Objects.requireNonNull(fileType, "fileType");
    }

    /** Derives the coarse file type for a path: lower-cased extension or {@code "<none>"}. */
    public static String typeOf(Path path) {
        String name = path.getFileName() == null ? "" : path.getFileName().toString();
        int dot = name.lastIndexOf('.');
        if (dot <= 0 || dot == name.length() - 1) {
            return "<none>";
        }
        return name.substring(dot + 1).toLowerCase();
    }

    /** Returns a copy of this metadata with the checksum replaced. */
    public FileMetadata withChecksum(String newChecksum) {
        return new FileMetadata(path, size, lastModifiedMillis, newChecksum, fileType);
    }

    public Path path() {
        return path;
    }

    public long size() {
        return size;
    }

    public long lastModifiedMillis() {
        return lastModifiedMillis;
    }

    public String checksum() {
        return checksum;
    }

    public String fileType() {
        return fileType;
    }

    @Override
    public boolean equals(Object o) {
        if (this == o) {
            return true;
        }
        if (!(o instanceof FileMetadata)) {
            return false;
        }
        FileMetadata that = (FileMetadata) o;
        return size == that.size
                && lastModifiedMillis == that.lastModifiedMillis
                && path.equals(that.path)
                && checksum.equals(that.checksum)
                && fileType.equals(that.fileType);
    }

    @Override
    public int hashCode() {
        return Objects.hash(path, size, lastModifiedMillis, checksum, fileType);
    }

    @Override
    public String toString() {
        return "FileMetadata{path=" + path
                + ", size=" + size
                + ", lastModifiedMillis=" + lastModifiedMillis
                + ", checksum=" + checksum
                + ", fileType=" + fileType + '}';
    }

    /** Convenience factory used by tests and persistence restore. */
    public static FileMetadata of(String path, long size, long lastModifiedMillis, String checksum, String fileType) {
        return new FileMetadata(Paths.get(path), size, lastModifiedMillis, checksum, fileType);
    }
}
