package com.fileindexer.index;

import com.fileindexer.model.FileEvent;
import com.fileindexer.model.FileMetadata;
import com.fileindexer.query.QueryEngine;
import com.fileindexer.query.SearchQuery;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Verifies the {@code type -> paths} secondary index stays consistent with the main
 * index and that {@link QueryEngine} returns identical results whether it scans the
 * full index or uses the type accelerator.
 */
class TypeIndexTest {

    @TempDir
    Path dir;

    private Path file(String name, String content) throws Exception {
        Path f = dir.resolve(name);
        Files.write(f, content.getBytes(StandardCharsets.UTF_8));
        return f;
    }

    @Test
    void byTypeReturnsOnlyMatchingEntries() {
        FileIndexer indexer = new FileIndexer(new LinkedBlockingQueue<>(), 1, FileIndexer.DEFAULT_LARGE_FILE_THRESHOLD);
        indexer.put(FileMetadata.of("/a/report.pdf", 10, 1, "h1", "pdf"));
        indexer.put(FileMetadata.of("/a/notes.txt", 10, 1, "h2", "txt"));
        indexer.put(FileMetadata.of("/a/slides.pdf", 10, 1, "h3", "pdf"));

        Set<String> pdfPaths = indexer.byType("pdf").stream()
                .map(m -> m.path().toString()).collect(Collectors.toSet());
        assertEquals(2, pdfPaths.size());
        assertTrue(pdfPaths.stream().allMatch(p -> p.endsWith(".pdf")));
        assertEquals(1, indexer.byType("txt").size());
        assertTrue(indexer.byType("docx").isEmpty());
    }

    @Test
    void deleteRemovesFromTypeIndex() throws Exception {
        Path pdf = file("doc.pdf", "x");
        BlockingQueue<FileEvent> queue = new LinkedBlockingQueue<>();
        FileIndexer indexer = new FileIndexer(queue, 1, FileIndexer.DEFAULT_LARGE_FILE_THRESHOLD);
        indexer.start();
        queue.put(FileEvent.created(pdf));
        waitUntil(() -> indexer.get(pdf) != null);
        assertEquals(1, indexer.byType("pdf").size());

        queue.put(FileEvent.deleted(pdf));
        waitUntil(() -> indexer.byType("pdf").isEmpty());

        queue.put(FileEvent.POISON_PILL);
        indexer.shutdown(10, TimeUnit.SECONDS);
        assertTrue(indexer.byType("pdf").isEmpty());
    }

    @Test
    void typeAcceleratedQueryMatchesFullScan() {
        FileIndexer indexer = new FileIndexer(new LinkedBlockingQueue<>(), 1, FileIndexer.DEFAULT_LARGE_FILE_THRESHOLD);
        for (int i = 0; i < 200; i++) {
            String ext = (i % 3 == 0) ? "pdf" : (i % 3 == 1) ? "txt" : "log";
            indexer.put(FileMetadata.of("/d/f" + i + "." + ext, i, i, "h" + i, ext));
        }

        SearchQuery q = SearchQuery.builder().fileType("pdf").build();
        QueryEngine accelerated = new QueryEngine(indexer);          // uses byType()
        QueryEngine fullScan = new QueryEngine(indexer::snapshot);   // scans all

        Set<String> a = accelerated.search(q).stream().map(m -> m.path().toString()).collect(Collectors.toSet());
        Set<String> b = fullScan.search(q).stream().map(m -> m.path().toString()).collect(Collectors.toSet());
        assertEquals(b, a);
        assertEquals(67, a.size()); // ceil(200/3)
    }

    @Test
    void secondaryIndexStaysConsistentUnderConcurrentLoad() throws Exception {
        int producers = 4;
        int perProducer = 200;
        int total = producers * perProducer;

        // Pre-create files with deterministic, type-spread names.
        for (int i = 0; i < total; i++) {
            String ext = (i % 2 == 0) ? "csv" : "dat";
            file("f" + i + "." + ext, "c" + i);
        }

        BlockingQueue<FileEvent> queue = new LinkedBlockingQueue<>();
        FileIndexer indexer = new FileIndexer(queue, 4, FileIndexer.DEFAULT_LARGE_FILE_THRESHOLD);
        indexer.start();

        CountDownLatch gate = new CountDownLatch(1);
        for (int p = 0; p < producers; p++) {
            final int base = p * perProducer;
            Thread t = new Thread(() -> {
                try {
                    gate.await();
                    for (int i = 0; i < perProducer; i++) {
                        int idx = base + i;
                        String ext = (idx % 2 == 0) ? "csv" : "dat";
                        queue.put(FileEvent.created(dir.resolve("f" + idx + "." + ext)));
                    }
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
            });
            t.start();
        }
        gate.countDown();

        waitUntil(() -> indexer.size() == total);
        queue.put(FileEvent.POISON_PILL);
        indexer.shutdown(30, TimeUnit.SECONDS);

        // Every type bucket must agree with the main index, and the buckets must
        // partition the whole index with no duplicates or omissions.
        List<FileMetadata> csv = new java.util.ArrayList<>(indexer.byType("csv"));
        List<FileMetadata> dat = new java.util.ArrayList<>(indexer.byType("dat"));
        assertEquals(total / 2, csv.size());
        assertEquals(total / 2, dat.size());

        Set<Path> union = new HashSet<>();
        csv.forEach(m -> union.add(m.path()));
        dat.forEach(m -> union.add(m.path()));
        assertEquals(total, union.size(), "buckets must cover every indexed path exactly once");
        assertTrue(csv.stream().allMatch(m -> m.fileType().equals("csv")));
        assertTrue(dat.stream().allMatch(m -> m.fileType().equals("dat")));
    }

    private static void waitUntil(BooleanSupplier condition) throws InterruptedException {
        long deadline = System.currentTimeMillis() + 15_000;
        while (System.currentTimeMillis() < deadline) {
            if (condition.getAsBoolean()) {
                return;
            }
            Thread.sleep(5);
        }
        throw new AssertionError("condition not met within timeout");
    }

    @FunctionalInterface
    private interface BooleanSupplier {
        boolean getAsBoolean();
    }
}
