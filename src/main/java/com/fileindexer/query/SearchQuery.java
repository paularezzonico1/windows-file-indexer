package com.fileindexer.query;

import java.util.Map;

/**
 * Immutable bundle of search criteria, built via {@link Builder}.
 *
 * <p>All criteria are optional and AND-combined. A name pattern may be a glob
 * (default) or a regular expression; size and modification-time ranges are
 * inclusive bounds. {@code limit <= 0} means "no limit".
 */
public final class SearchQuery {

    private final String namePattern;
    private final boolean regex;
    private final String fileType;
    private final long minSize;
    private final long maxSize;
    private final long modifiedAfter;
    private final long modifiedBefore;
    private final RankingStrategy ranking;
    private final int limit;

    private SearchQuery(Builder b) {
        this.namePattern = b.namePattern;
        this.regex = b.regex;
        this.fileType = b.fileType;
        this.minSize = b.minSize;
        this.maxSize = b.maxSize;
        this.modifiedAfter = b.modifiedAfter;
        this.modifiedBefore = b.modifiedBefore;
        this.ranking = b.ranking == null ? new ByRecencyRanking() : b.ranking;
        this.limit = b.limit;
    }

    public String namePattern() {
        return namePattern;
    }

    public boolean isRegex() {
        return regex;
    }

    public String fileType() {
        return fileType;
    }

    public long minSize() {
        return minSize;
    }

    public long maxSize() {
        return maxSize;
    }

    public long modifiedAfter() {
        return modifiedAfter;
    }

    public long modifiedBefore() {
        return modifiedBefore;
    }

    public RankingStrategy ranking() {
        return ranking;
    }

    public int limit() {
        return limit;
    }

    public static Builder builder() {
        return new Builder();
    }

    /**
     * Builds a query from a parsed JSON request object. Recognized keys:
     * {@code name}, {@code regex} (bool), {@code type}, {@code minSize},
     * {@code maxSize}, {@code modifiedAfter}, {@code modifiedBefore},
     * {@code rank}, {@code limit}.
     */
    public static SearchQuery fromMap(Map<String, Object> req) {
        Builder b = builder();
        if (req.get("name") != null) {
            b.namePattern(req.get("name").toString());
        }
        if (Boolean.TRUE.equals(req.get("regex"))) {
            b.regex(true);
        }
        if (req.get("type") != null) {
            b.fileType(req.get("type").toString());
        }
        if (req.get("minSize") != null) {
            b.minSize(asLong(req.get("minSize")));
        }
        if (req.get("maxSize") != null) {
            b.maxSize(asLong(req.get("maxSize")));
        }
        if (req.get("modifiedAfter") != null) {
            b.modifiedAfter(asLong(req.get("modifiedAfter")));
        }
        if (req.get("modifiedBefore") != null) {
            b.modifiedBefore(asLong(req.get("modifiedBefore")));
        }
        if (req.get("rank") != null) {
            b.ranking(RankingStrategy.byName(req.get("rank").toString()));
        }
        if (req.get("limit") != null) {
            b.limit((int) asLong(req.get("limit")));
        }
        return b.build();
    }

    private static long asLong(Object o) {
        if (o instanceof Number) {
            return ((Number) o).longValue();
        }
        return Long.parseLong(o.toString());
    }

    public static final class Builder {
        private String namePattern;
        private boolean regex;
        private String fileType;
        private long minSize = 0;
        private long maxSize = Long.MAX_VALUE;
        private long modifiedAfter = Long.MIN_VALUE;
        private long modifiedBefore = Long.MAX_VALUE;
        private RankingStrategy ranking;
        private int limit = 0;

        public Builder namePattern(String namePattern) {
            this.namePattern = namePattern;
            return this;
        }

        public Builder regex(boolean regex) {
            this.regex = regex;
            return this;
        }

        public Builder fileType(String fileType) {
            this.fileType = fileType;
            return this;
        }

        public Builder minSize(long minSize) {
            this.minSize = minSize;
            return this;
        }

        public Builder maxSize(long maxSize) {
            this.maxSize = maxSize;
            return this;
        }

        public Builder modifiedAfter(long modifiedAfter) {
            this.modifiedAfter = modifiedAfter;
            return this;
        }

        public Builder modifiedBefore(long modifiedBefore) {
            this.modifiedBefore = modifiedBefore;
            return this;
        }

        public Builder ranking(RankingStrategy ranking) {
            this.ranking = ranking;
            return this;
        }

        public Builder limit(int limit) {
            this.limit = limit;
            return this;
        }

        public SearchQuery build() {
            return new SearchQuery(this);
        }
    }
}
