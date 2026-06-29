package com.fileindexer.persistence;

import com.fileindexer.model.FileMetadata;
import com.fileindexer.query.QueryEngine;
import com.fileindexer.query.SearchQuery;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class SqliteFileRepositoryTest {

    @TempDir
    Path tempDir;

    private String dbPath() {
        return tempDir.resolve("test-index.db").toString();
    }

    @Test
    void snapshotRestoreRoundTripPreservesMetadata() {
        String db = dbPath();
        List<FileMetadata> original = new ArrayList<>();
        original.add(FileMetadata.of("/docs/a.pdf", 100, 1000, "sum-a", "pdf"));
        original.add(FileMetadata.of("/docs/b.txt", 200, 2000, "sum-b", "txt"));

        try (FileRepository repo = new SqliteFileRepository(db)) {
            repo.initialize();
            repo.saveAll(original);
        }

        List<FileMetadata> restored;
        try (FileRepository repo = new SqliteFileRepository(db)) {
            repo.initialize();
            restored = repo.loadAll();
        }

        assertEquals(2, restored.size());
        assertTrue(restored.containsAll(original));
    }

    @Test
    void restoredIndexIsQueryable() {
        String db = dbPath();
        try (FileRepository repo = new SqliteFileRepository(db)) {
            repo.initialize();
            List<FileMetadata> data = new ArrayList<>();
            data.add(FileMetadata.of("/docs/report.pdf", 5000, 3000, "c1", "pdf"));
            data.add(FileMetadata.of("/docs/notes.txt", 100, 1000, "c2", "txt"));
            repo.saveAll(data);
        }

        try (FileRepository repo = new SqliteFileRepository(db)) {
            repo.initialize();
            List<FileMetadata> restored = repo.loadAll();
            QueryEngine engine = new QueryEngine(() -> restored);

            List<FileMetadata> pdfs = engine.search(SearchQuery.builder().fileType("pdf").build());
            assertEquals(1, pdfs.size());
            assertEquals("c1", pdfs.get(0).checksum());
        }
    }

    @Test
    void saveReplacesExistingRowForSamePath() {
        String db = dbPath();
        try (FileRepository repo = new SqliteFileRepository(db)) {
            repo.initialize();
            repo.save(FileMetadata.of("/docs/a.pdf", 100, 1000, "old", "pdf"));
            repo.save(FileMetadata.of("/docs/a.pdf", 150, 1500, "new", "pdf"));

            assertEquals(1, repo.count());
            assertEquals("new", repo.loadAll().get(0).checksum());
        }
    }

    @Test
    void deleteRemovesRow() {
        String db = dbPath();
        try (FileRepository repo = new SqliteFileRepository(db)) {
            repo.initialize();
            FileMetadata meta = FileMetadata.of("/docs/a.pdf", 100, 1000, "x", "pdf");
            repo.save(meta);
            assertEquals(1, repo.count());

            repo.deleteByPath(meta.path().toString());
            assertEquals(0, repo.count());
        }
    }

    @Test
    void saveAllReplacesWholeSnapshotTransactionally() {
        String db = dbPath();
        try (FileRepository repo = new SqliteFileRepository(db)) {
            repo.initialize();
            List<FileMetadata> first = new ArrayList<>();
            first.add(FileMetadata.of("/a", 1, 1, "h", "<none>"));
            repo.saveAll(first);

            List<FileMetadata> second = new ArrayList<>();
            second.add(FileMetadata.of("/a", 2, 2, "h2", "<none>"));
            second.add(FileMetadata.of("/b", 3, 3, "h3", "<none>"));
            repo.saveAll(second);

            assertEquals(2, repo.count());
        }
    }
}
