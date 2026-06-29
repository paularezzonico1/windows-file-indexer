package com.fileindexer.query;

import com.fileindexer.model.FileMetadata;

import java.util.Comparator;

/** Ranks larger files first, breaking ties by path for determinism. */
public final class BySizeRanking implements RankingStrategy {

    @Override
    public String name() {
        return "size";
    }

    @Override
    public Comparator<FileMetadata> comparator() {
        return Comparator.comparingLong(FileMetadata::size).reversed()
                .thenComparing(m -> m.path().toString());
    }
}
