package com.fileindexer.index;

import com.fileindexer.model.FileMetadata;

import java.util.Collection;

/**
 * Read-only view of the index exposed to the query layer.
 *
 * <p>Programming the {@link com.fileindexer.query.QueryEngine} to this interface
 * (rather than to {@link FileIndexer} directly) keeps querying decoupled from
 * indexing and lets the engine exploit secondary indexes when they exist —
 * {@link #byType(String)} returns only the candidates of a given file type,
 * avoiding a full scan for type-filtered queries.
 */
public interface IndexView {

    /** Every indexed file's metadata (weakly consistent snapshot). */
    Collection<FileMetadata> all();

    /**
     * Candidates of a single file type, served from the type secondary index.
     * The returned metadata is always re-read from the authoritative index, so it
     * never contains entries that have since been removed.
     *
     * @param type lower-cased file type (extension, or {@code "<none>"})
     */
    Collection<FileMetadata> byType(String type);
}
