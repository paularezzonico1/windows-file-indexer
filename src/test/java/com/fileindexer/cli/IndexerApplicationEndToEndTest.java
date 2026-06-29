package com.fileindexer.cli;

import com.fileindexer.util.Json;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * End-to-end integration test of the whole application: it boots the real
 * {@link IndexerApplication} (watcher + indexer + persistence + NIO server) on an
 * ephemeral port, queries it over a real socket via {@link Main#sendRequest}, then
 * shuts down and restarts to prove the SQLite snapshot is restored on a cold start.
 */
class IndexerApplicationEndToEndTest {

    @TempDir
    Path watchDir;

    @TempDir
    Path dbDir;

    private Path writeFile(String name, String content) throws IOException {
        Path f = watchDir.resolve(name);
        Files.write(f, content.getBytes(StandardCharsets.UTF_8));
        return f;
    }

    @Test
    void bootstrapIndexesQueryRoundTripAndSnapshotRestore() throws Exception {
        writeFile("alpha.txt", "alpha contents");
        writeFile("beta.pdf", "%PDF beta");
        writeFile("gamma.pdf", "%PDF gamma");

        String dbPath = dbDir.resolve("it-index.db").toString();

        // ---- first boot: bootstrap-index the existing tree, query over TCP ----
        IndexerApplication app = new IndexerApplication(watchDir, 0, dbPath);
        app.start();
        try {
            waitFor(() -> app.indexer().size() >= 3);

            Map<String, Object> pdfResult = query(app.port(),
                    "{\"action\":\"search\",\"name\":\"*.pdf\",\"rank\":\"name\"}");
            assertEquals("ok", pdfResult.get("status"));
            assertEquals(2L, pdfResult.get("count"));

            Map<String, Object> stats = query(app.port(), "{\"action\":\"stats\"}");
            @SuppressWarnings("unchecked")
            Map<String, Object> statMap = (Map<String, Object>) stats.get("stats");
            assertEquals(3L, statMap.get("indexedFileCount"));
        } finally {
            app.shutdown(); // snapshots the index to SQLite
        }

        // ---- second boot: cold start must restore from the snapshot (no rescan needed) ----
        IndexerApplication restarted = new IndexerApplication(watchDir, 0, dbPath);
        restarted.start();
        try {
            // The restore happens synchronously during start(), before any watcher events.
            assertTrue(restarted.indexer().size() >= 3,
                    "expected restored index to contain the snapshotted files");

            Map<String, Object> result = query(restarted.port(),
                    "{\"action\":\"search\",\"type\":\"pdf\"}");
            assertEquals(2L, result.get("count"));
        } finally {
            restarted.shutdown();
        }
    }

    private static Map<String, Object> query(int port, String json) throws IOException {
        String response = Main.sendRequest("localhost", port, json);
        return Json.parseObject(response);
    }

    private static void waitFor(BooleanSupplier condition) throws InterruptedException {
        long deadline = System.currentTimeMillis() + 10_000;
        while (System.currentTimeMillis() < deadline) {
            if (condition.getAsBoolean()) {
                return;
            }
            Thread.sleep(10);
        }
        throw new AssertionError("condition not met within timeout");
    }

    @FunctionalInterface
    private interface BooleanSupplier {
        boolean getAsBoolean();
    }
}
