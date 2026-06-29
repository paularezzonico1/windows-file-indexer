package com.fileindexer.query;

import com.fileindexer.model.FileMetadata;

import java.nio.file.FileSystems;
import java.nio.file.Path;
import java.nio.file.PathMatcher;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Predicate;
import java.util.function.Supplier;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

/**
 * Searches the in-memory index. Criteria (name pattern, file type, size range,
 * modification-time range) are AND-combined into a predicate; matching results
 * are then ordered by the query's {@link RankingStrategy} and truncated to the
 * requested limit.
 *
 * <p>The engine reads from a {@link Supplier} of the current metadata snapshot,
 * decoupling it from the {@link com.fileindexer.index.FileIndexer} ownership of
 * the index and making it trivial to test against a fixed collection.
 */
public final class QueryEngine {

    private final Supplier<? extends Iterable<FileMetadata>> source;

    public QueryEngine(Supplier<? extends Iterable<FileMetadata>> source) {
        this.source = source;
    }

    /** Runs a query and returns ranked, limited results. */
    public List<FileMetadata> search(SearchQuery query) {
        Predicate<FileMetadata> predicate = buildPredicate(query);

        List<FileMetadata> matches = new ArrayList<>();
        for (FileMetadata meta : source.get()) {
            if (predicate.test(meta)) {
                matches.add(meta);
            }
        }

        matches.sort(query.ranking().comparator());

        int limit = query.limit();
        if (limit > 0 && matches.size() > limit) {
            return new ArrayList<>(matches.subList(0, limit));
        }
        return matches;
    }

    private Predicate<FileMetadata> buildPredicate(SearchQuery query) {
        List<Predicate<FileMetadata>> predicates = new ArrayList<>();

        if (query.namePattern() != null && !query.namePattern().isEmpty()) {
            predicates.add(nameMatcher(query.namePattern(), query.isRegex()));
        }
        if (query.fileType() != null && !query.fileType().isEmpty()) {
            String wanted = normalizeType(query.fileType());
            predicates.add(meta -> meta.fileType().equalsIgnoreCase(wanted));
        }
        if (query.minSize() > 0) {
            predicates.add(meta -> meta.size() >= query.minSize());
        }
        if (query.maxSize() < Long.MAX_VALUE) {
            predicates.add(meta -> meta.size() <= query.maxSize());
        }
        if (query.modifiedAfter() > Long.MIN_VALUE) {
            predicates.add(meta -> meta.lastModifiedMillis() >= query.modifiedAfter());
        }
        if (query.modifiedBefore() < Long.MAX_VALUE) {
            predicates.add(meta -> meta.lastModifiedMillis() <= query.modifiedBefore());
        }

        return predicates.stream().reduce(Predicate::and).orElse(m -> true);
    }

    private static String normalizeType(String type) {
        return type.startsWith(".") ? type.substring(1) : type;
    }

    /**
     * Builds a name predicate. When {@code regex} is true the pattern is matched
     * against the file name with {@link Pattern}; otherwise it is treated as a
     * glob via the platform {@link PathMatcher} ({@code glob:} syntax).
     */
    private static Predicate<FileMetadata> nameMatcher(String pattern, boolean regex) {
        if (regex) {
            Pattern compiled = Pattern.compile(pattern);
            return meta -> compiled.matcher(fileName(meta)).matches();
        }
        // Match the glob against the file name component only.
        PathMatcher matcher = FileSystems.getDefault().getPathMatcher("glob:" + pattern);
        return meta -> {
            Path name = meta.path().getFileName();
            return name != null && matcher.matches(name);
        };
    }

    private static String fileName(FileMetadata meta) {
        Path name = meta.path().getFileName();
        return name == null ? "" : name.toString();
    }

    /** Serializes results to a list of ordered maps for JSON responses. */
    public static List<Object> toResultList(List<FileMetadata> results) {
        return results.stream().map(meta -> {
            java.util.Map<String, Object> map = new java.util.LinkedHashMap<>();
            map.put("path", meta.path().toString());
            map.put("size", meta.size());
            map.put("modifiedAt", meta.lastModifiedMillis());
            map.put("checksum", meta.checksum());
            map.put("type", meta.fileType());
            return (Object) map;
        }).collect(Collectors.toList());
    }
}
