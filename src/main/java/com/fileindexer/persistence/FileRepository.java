package com.fileindexer.persistence;

import com.fileindexer.model.FileMetadata;

import java.util.Collection;
import java.util.List;

/**
 * Repository abstraction over the persisted index (the Repository pattern).
 *
 * <p>Decouples the rest of the application from the storage technology: callers
 * snapshot and restore {@link FileMetadata} without knowing SQLite is underneath.
 * This keeps persistence swappable (e.g. for an in-memory fake in tests) and
 * confines all SQL to the implementation.
 */
public interface FileRepository extends AutoCloseable {

    /** Creates the schema and indexes if they do not already exist. */
    void initialize();

    /** Persists the given metadata, replacing any existing row for the same path. */
    void save(FileMetadata metadata);

    /**
     * Replaces the entire persisted index with the supplied collection in one
     * transaction. Used to snapshot the live index on shutdown.
     */
    void saveAll(Collection<FileMetadata> metadata);

    /** Loads every persisted metadata row. Used to restore the index on startup. */
    List<FileMetadata> loadAll();

    /** Removes the persisted row for the given path, if present. */
    void deleteByPath(String path);

    /** Number of persisted rows. */
    long count();

    @Override
    void close();
}
