package com.fileindexer.query;

import com.fileindexer.model.FileMetadata;

import java.util.Comparator;

/**
 * Strategy for ordering query results (the GoF Strategy pattern).
 *
 * <p>Each strategy supplies a {@link Comparator} that defines the ranking and a
 * stable {@code name} used to select it over the wire / CLI. New ranking schemes
 * can be added without touching {@link QueryEngine}.
 */
public interface RankingStrategy {

    /** Wire/CLI identifier for this strategy (e.g. {@code "size"}, {@code "recency"}). */
    String name();

    /** Comparator placing higher-ranked (better) results first. */
    Comparator<FileMetadata> comparator();

    /** Resolves a strategy by name, defaulting to recency for unknown/blank input. */
    static RankingStrategy byName(String name) {
        if (name == null) {
            return new ByRecencyRanking();
        }
        switch (name.trim().toLowerCase()) {
            case "size":
                return new BySizeRanking();
            case "name":
                return new ByNameRanking();
            case "recency":
            case "recent":
            case "modified":
                return new ByRecencyRanking();
            default:
                return new ByRecencyRanking();
        }
    }
}
