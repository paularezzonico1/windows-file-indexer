package com.fileindexer.query;

import com.fileindexer.model.FileMetadata;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class QueryEngineTest {

    private List<FileMetadata> data;
    private QueryEngine engine;

    @BeforeEach
    void setUp() {
        data = new ArrayList<>();
        data.add(FileMetadata.of("/docs/report.pdf", 5000, 3000, "c1", "pdf"));
        data.add(FileMetadata.of("/docs/notes.txt", 100, 1000, "c2", "txt"));
        data.add(FileMetadata.of("/docs/budget.xlsx", 20000, 2000, "c3", "xlsx"));
        data.add(FileMetadata.of("/docs/archive.pdf", 800, 5000, "c4", "pdf"));
        data.add(FileMetadata.of("/img/photo.PNG", 1500, 4000, "c5", "png"));
        engine = new QueryEngine(() -> data);
    }

    private List<String> names(List<FileMetadata> results) {
        return results.stream()
                .map(m -> m.path().getFileName().toString())
                .collect(Collectors.toList());
    }

    @Test
    void globMatchesByExtension() {
        SearchQuery q = SearchQuery.builder().namePattern("*.pdf").build();
        List<String> result = names(engine.search(q));
        assertTrue(result.contains("report.pdf"));
        assertTrue(result.contains("archive.pdf"));
        assertEquals(2, result.size());
    }

    @Test
    void regexMatchesByPattern() {
        SearchQuery q = SearchQuery.builder().namePattern(".*\\.(txt|xlsx)").regex(true).build();
        List<String> result = names(engine.search(q));
        assertTrue(result.contains("notes.txt"));
        assertTrue(result.contains("budget.xlsx"));
        assertEquals(2, result.size());
    }

    @Test
    void filterByFileTypeIsCaseInsensitiveAndDotTolerant() {
        SearchQuery q = SearchQuery.builder().fileType(".PDF").build();
        assertEquals(2, engine.search(q).size());
    }

    @Test
    void filterBySizeRange() {
        SearchQuery q = SearchQuery.builder().minSize(1000).maxSize(10000).build();
        List<String> result = names(engine.search(q));
        assertTrue(result.contains("report.pdf"));
        assertTrue(result.contains("photo.PNG"));
        assertEquals(2, result.size());
    }

    @Test
    void filterByModificationRange() {
        SearchQuery q = SearchQuery.builder().modifiedAfter(3500).build();
        List<String> result = names(engine.search(q));
        assertTrue(result.contains("archive.pdf"));
        assertTrue(result.contains("photo.PNG"));
        assertEquals(2, result.size());
    }

    @Test
    void rankBySizePlacesLargestFirst() {
        SearchQuery q = SearchQuery.builder().ranking(new BySizeRanking()).build();
        assertEquals("budget.xlsx", names(engine.search(q)).get(0));
    }

    @Test
    void rankByRecencyPlacesNewestFirst() {
        SearchQuery q = SearchQuery.builder().ranking(new ByRecencyRanking()).build();
        assertEquals("archive.pdf", names(engine.search(q)).get(0));
    }

    @Test
    void rankByNameIsAlphabetical() {
        SearchQuery q = SearchQuery.builder().ranking(new ByNameRanking()).build();
        assertEquals("archive.pdf", names(engine.search(q)).get(0));
    }

    @Test
    void limitTruncatesResults() {
        SearchQuery q = SearchQuery.builder().ranking(new BySizeRanking()).limit(2).build();
        List<String> result = names(engine.search(q));
        assertEquals(2, result.size());
        assertEquals("budget.xlsx", result.get(0));
        assertEquals("report.pdf", result.get(1));
    }

    @Test
    void combinedCriteriaAreAnded() {
        SearchQuery q = SearchQuery.builder()
                .namePattern("*.pdf")
                .minSize(1000)
                .ranking(new BySizeRanking())
                .build();
        List<String> result = names(engine.search(q));
        assertEquals(1, result.size());
        assertEquals("report.pdf", result.get(0));
    }

    @Test
    void strategyResolvesByName() {
        assertEquals("size", RankingStrategy.byName("size").name());
        assertEquals("name", RankingStrategy.byName("name").name());
        assertEquals("recency", RankingStrategy.byName("recent").name());
        assertEquals("recency", RankingStrategy.byName("unknown").name());
    }
}
