package com.fileindexer.cli;

import com.fileindexer.index.FileIndexer;
import com.fileindexer.model.FileEvent;
import com.fileindexer.model.FileMetadata;
import com.fileindexer.persistence.FileRepository;
import com.fileindexer.persistence.SqliteFileRepository;
import com.fileindexer.query.QueryEngine;
import com.fileindexer.server.QueryRequestHandler;
import com.fileindexer.server.QueryServer;
import com.fileindexer.watcher.FileWatcher;

import java.io.IOException;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.logging.Logger;

/**
 * Wires the full pipeline together and owns its lifecycle:
 * persistence restore → indexer consumers → watcher producer → query server.
 *
 * <p>On {@link #start()} the persisted index is restored (so a cold start avoids a
 * full re-scan), consumer threads begin draining the {@link BlockingQueue}, the
 * watcher bootstraps and begins emitting events, and the NIO query server binds.
 * On {@link #shutdown()} the watcher stops, a poison pill drains the consumers, the
 * live index is snapshotted back to SQLite, and the server is closed.
 */
public final class IndexerApplication implements AutoCloseable {

    private static final Logger LOG = Logger.getLogger(IndexerApplication.class.getName());

    private final Path watchRoot;
    private final int port;
    private final String dbPath;

    private final BlockingQueue<FileEvent> queue = new LinkedBlockingQueue<>();
    private FileIndexer indexer;
    private FileWatcher watcher;
    private Thread watcherThread;
    private QueryServer server;
    private FileRepository repository;

    public IndexerApplication(Path watchRoot, int port, String dbPath) {
        this.watchRoot = watchRoot;
        this.port = port;
        this.dbPath = dbPath;
    }

    /** Starts every component. Blocks only briefly; the pipeline runs on its own threads. */
    public void start() throws IOException {
        indexer = new FileIndexer(queue);

        repository = new SqliteFileRepository(dbPath);
        repository.initialize();
        restore();

        indexer.start();

        QueryEngine engine = new QueryEngine(indexer); // uses the type secondary index
        server = new QueryServer(port, new QueryRequestHandler(engine, indexer));
        server.start();

        watcher = new FileWatcher(watchRoot, queue);
        watcher.bootstrap();
        watcherThread = new Thread(watcher, "file-watcher");
        watcherThread.setDaemon(true);
        watcherThread.start();

        LOG.info("Indexer started: watching " + watchRoot + ", querying on port " + server.port()
                + ", db=" + dbPath);
    }

    private void restore() {
        List<FileMetadata> restored = repository.loadAll();
        for (FileMetadata meta : restored) {
            indexer.put(meta);
        }
        LOG.info("Restored " + restored.size() + " entries from " + dbPath);
    }

    /** Actual query server port (useful when an ephemeral port was requested). */
    public int port() {
        return server == null ? -1 : server.port();
    }

    public FileIndexer indexer() {
        return indexer;
    }

    /** Stops the pipeline cleanly and snapshots the index to SQLite. */
    public void shutdown() {
        LOG.info("Shutting down indexer...");
        if (watcher != null) {
            watcher.stop();
        }
        // Poison pill drains the consumer pool; consumers re-insert it for siblings.
        try {
            queue.put(FileEvent.POISON_PILL);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
        if (indexer != null) {
            indexer.shutdown(30, TimeUnit.SECONDS);
            snapshot();
        }
        if (server != null) {
            server.stop();
        }
        if (repository != null) {
            repository.close();
        }
        LOG.info("Shutdown complete.");
    }

    private void snapshot() {
        repository.saveAll(indexer.snapshot());
        LOG.info("Snapshotted " + indexer.size() + " entries to " + dbPath);
    }

    @Override
    public void close() {
        shutdown();
    }
}
