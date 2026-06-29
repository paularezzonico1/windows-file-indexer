package com.fileindexer.query;

import com.fileindexer.model.FileMetadata;

import java.util.Comparator;

/** Ranks results alphabetically by file name (case-insensitive), then by full path. */
public final class ByNameRanking implements RankingStrategy {

    @Override
    public String name() {
        return "name";
    }

    @Override
    public Comparator<FileMetadata> comparator() {
        return Comparator
                .comparing((FileMetadata m) -> fileName(m), String.CASE_INSENSITIVE_ORDER)
                .thenComparing(m -> m.path().toString());
    }

    private static String fileName(FileMetadata m) {
        return m.path().getFileName() == null ? "" : m.path().getFileName().toString();
    }
}
