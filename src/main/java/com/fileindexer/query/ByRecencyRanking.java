package com.fileindexer.query;

import com.fileindexer.model.FileMetadata;

import java.util.Comparator;

/** Ranks more recently modified files first, breaking ties by path. */
public final class ByRecencyRanking implements RankingStrategy {

    @Override
    public String name() {
        return "recency";
    }

    @Override
    public Comparator<FileMetadata> comparator() {
        return Comparator.comparingLong(FileMetadata::lastModifiedMillis).reversed()
                .thenComparing(m -> m.path().toString());
    }
}
