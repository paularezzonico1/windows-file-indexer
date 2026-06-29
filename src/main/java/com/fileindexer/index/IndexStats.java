package com.fileindexer.index;

import java.util.LinkedHashMap;
import java.util.Map;

/** Immutable point-in-time snapshot of indexer counters, for status responses. */
public final class IndexStats {

    private final long eventsProcessed;
    private final long filesIndexed;
    private final long filesDeleted;
    private final long checksumsComputed;
    private final long indexedFileCount;
    private final long totalBytes;

    public IndexStats(long eventsProcessed, long filesIndexed, long filesDeleted,
                      long checksumsComputed, long indexedFileCount, long totalBytes) {
        this.eventsProcessed = eventsProcessed;
        this.filesIndexed = filesIndexed;
        this.filesDeleted = filesDeleted;
        this.checksumsComputed = checksumsComputed;
        this.indexedFileCount = indexedFileCount;
        this.totalBytes = totalBytes;
    }

    public long eventsProcessed() {
        return eventsProcessed;
    }

    public long filesIndexed() {
        return filesIndexed;
    }

    public long filesDeleted() {
        return filesDeleted;
    }

    public long checksumsComputed() {
        return checksumsComputed;
    }

    public long indexedFileCount() {
        return indexedFileCount;
    }

    public long totalBytes() {
        return totalBytes;
    }

    /** Renders the counters as an ordered map for JSON serialization. */
    public Map<String, Object> toMap() {
        Map<String, Object> map = new LinkedHashMap<>();
        map.put("eventsProcessed", eventsProcessed);
        map.put("filesIndexed", filesIndexed);
        map.put("filesDeleted", filesDeleted);
        map.put("checksumsComputed", checksumsComputed);
        map.put("indexedFileCount", indexedFileCount);
        map.put("totalBytes", totalBytes);
        return map;
    }

    @Override
    public String toString() {
        return toMap().toString();
    }
}
