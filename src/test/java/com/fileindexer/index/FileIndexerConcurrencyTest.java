package com.fileindexer.index;

import com.fileindexer.model.FileEvent;
import com.fileindexer.util.Checksums;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class FileIndexerConcurrencyTest {

    @TempDir
    Path tempDir;

    @Test
    void multipleProducersAndConsumersIndexAllFiles() throws Exception {
        int producerCount = 4;
        int filesPerProducer = 250;
        int totalFiles = producerCount * filesPerProducer;

        // Pre-create the files so the indexer can stat and hash them.
        List<Path> files = new ArrayList<>();
        for (int i = 0; i < totalFiles; i++) {
            Path f = tempDir.resolve("file-" + i + ".dat");
            Files.write(f, ("content-" + i).getBytes(StandardCharsets.UTF_8));
            files.add(f);
        }

        BlockingQueue<FileEvent> queue = new LinkedBlockingQueue<>();
        FileIndexer indexer = new FileIndexer(queue, 4, FileIndexer.DEFAULT_LARGE_FILE_THRESHOLD);
        indexer.start();

        // Concurrent producers push CREATED events.
        CountDownLatch startGate = new CountDownLatch(1);
        List<Thread> producers = new ArrayList<>();
        for (int p = 0; p < producerCount; p++) {
            final int base = p * filesPerProducer;
            Thread producer = new Thread(() -> {
                awaitQuietly(startGate);
                for (int i = 0; i < filesPerProducer; i++) {
                    try {
                        queue.put(FileEvent.created(files.get(base + i)));
                    } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                        return;
                    }
                }
            });
            producers.add(producer);
            producer.start();
        }

        startGate.countDown();
        for (Thread producer : producers) {
            producer.join();
        }

        // Drain and shut down deterministically via the poison pill.
        queue.put(FileEvent.POISON_PILL);
        indexer.shutdown(30, TimeUnit.SECONDS);

        assertEquals(totalFiles, indexer.size());
        assertEquals(totalFiles, indexer.stats().filesIndexed());

        // Every small file should have a real checksum computed inline.
        for (Path f : files) {
            var meta = indexer.get(f);
            assertNotNull(meta, "missing index entry for " + f);
            assertEquals(Checksums.sha256(f), meta.checksum());
        }
    }

    @Test
    void deleteEventsRemoveEntries() throws Exception {
        Path file = tempDir.resolve("temp.txt");
        Files.write(file, "hello".getBytes(StandardCharsets.UTF_8));

        BlockingQueue<FileEvent> queue = new LinkedBlockingQueue<>();
        FileIndexer indexer = new FileIndexer(queue, 2, FileIndexer.DEFAULT_LARGE_FILE_THRESHOLD);
        indexer.start();

        queue.put(FileEvent.created(file));
        waitFor(() -> indexer.get(file) != null);
        assertEquals(1, indexer.size());

        queue.put(FileEvent.deleted(file));
        waitFor(() -> indexer.get(file) == null);

        queue.put(FileEvent.POISON_PILL);
        indexer.shutdown(10, TimeUnit.SECONDS);

        assertEquals(0, indexer.size());
        assertEquals(1, indexer.stats().filesDeleted());
    }

    @Test
    void largeFileIsIndexedThenChecksummedAsynchronously() throws Exception {
        // Threshold of 1 byte forces the async checksum path.
        Path big = tempDir.resolve("big.bin");
        byte[] payload = new byte[64 * 1024];
        Files.write(big, payload);

        BlockingQueue<FileEvent> queue = new LinkedBlockingQueue<>();
        FileIndexer indexer = new FileIndexer(queue, 2, 1);
        indexer.start();

        queue.put(FileEvent.created(big));
        waitFor(() -> {
            var m = indexer.get(big);
            return m != null && !m.checksum().isEmpty();
        });

        queue.put(FileEvent.POISON_PILL);
        indexer.shutdown(10, TimeUnit.SECONDS);

        assertEquals(Checksums.sha256(big), indexer.get(big).checksum());
        assertTrue(indexer.stats().checksumsComputed() >= 1);
    }

    private static void awaitQuietly(CountDownLatch latch) {
        try {
            latch.await();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    private static void waitFor(BooleanSupplierWithException condition) throws Exception {
        long deadline = System.currentTimeMillis() + 10_000;
        AtomicBoolean met = new AtomicBoolean(false);
        while (System.currentTimeMillis() < deadline) {
            if (condition.getAsBoolean()) {
                met.set(true);
                break;
            }
            Thread.sleep(10);
        }
        assertTrue(met.get(), "condition not met within timeout");
    }

    @FunctionalInterface
    private interface BooleanSupplierWithException {
        boolean getAsBoolean() throws IOException;
    }
}
