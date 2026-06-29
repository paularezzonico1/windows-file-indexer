package com.fileindexer.index;

import com.fileindexer.model.FileEvent;
import com.fileindexer.model.FileMetadata;
import com.fileindexer.util.Checksums;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.List;
import java.util.Set;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import java.util.logging.Level;
import java.util.logging.Logger;

/**
 * Consumer side of the pipeline. Drains {@link FileEvent}s from the shared
 * {@link BlockingQueue} using a pool of consumer threads and maintains an
 * in-memory index keyed by absolute path.
 *
 * <p><b>Concurrency.</b> The index is a {@link ConcurrentHashMap} so reads from
 * query threads never block writers and vice-versa; counters are {@link AtomicLong}s.
 * No coarse {@code synchronized} blocks are needed for the shared state.
 *
 * <p><b>Secondary index.</b> A {@code type -> set of paths} secondary index
 * ({@link #typeIndex}) lets type-filtered queries skip a full scan (see
 * {@link IndexView#byType(String)}). Both maps are kept consistent without a lock:
 * every per-path mutation runs inside {@link ConcurrentHashMap#compute} on the main
 * index, which locks that key's bin, so the main-map update and the matching
 * secondary-index update are serialized for any given path while different paths
 * proceed concurrently.
 *
 * <p><b>Checksums.</b> Small files are hashed inline on the consumer thread.
 * Files at or above {@link #largeFileThresholdBytes} are first indexed with an
 * empty checksum and then submitted to a dedicated {@link ExecutorService} so
 * expensive hashing of large files runs in parallel and does not stall the
 * consumer loop.
 */
public final class FileIndexer implements IndexView {

    private static final Logger LOG = Logger.getLogger(FileIndexer.class.getName());

    /** Files at or above this size are hashed asynchronously on the checksum pool. */
    public static final long DEFAULT_LARGE_FILE_THRESHOLD = 8L * 1024 * 1024; // 8 MiB

    private final BlockingQueue<FileEvent> queue;
    private final ConcurrentHashMap<Path, FileMetadata> index = new ConcurrentHashMap<>();
    /** Secondary index: file type -> set of paths of that type. */
    private final ConcurrentHashMap<String, Set<Path>> typeIndex = new ConcurrentHashMap<>();
    private final long largeFileThresholdBytes;

    private final ExecutorService consumerPool;
    private final ExecutorService checksumPool;
    private final int consumerThreads;

    private final AtomicLong eventsProcessed = new AtomicLong();
    private final AtomicLong filesIndexed = new AtomicLong();
    private final AtomicLong filesDeleted = new AtomicLong();
    private final AtomicLong checksumsComputed = new AtomicLong();

    private volatile boolean started;

    public FileIndexer(BlockingQueue<FileEvent> queue) {
        this(queue, Math.max(2, Runtime.getRuntime().availableProcessors()), DEFAULT_LARGE_FILE_THRESHOLD);
    }

    public FileIndexer(BlockingQueue<FileEvent> queue, int consumerThreads, long largeFileThresholdBytes) {
        this.queue = queue;
        this.consumerThreads = consumerThreads;
        this.largeFileThresholdBytes = largeFileThresholdBytes;
        this.consumerPool = Executors.newFixedThreadPool(consumerThreads, named("indexer-consumer"));
        this.checksumPool = Executors.newFixedThreadPool(
                Math.max(2, Runtime.getRuntime().availableProcessors()), named("indexer-checksum"));
    }

    private static ThreadFactory named(String prefix) {
        AtomicLong counter = new AtomicLong();
        return r -> {
            Thread t = new Thread(r, prefix + "-" + counter.incrementAndGet());
            t.setDaemon(true);
            return t;
        };
    }

    /** Starts the consumer threads draining the queue. Idempotent. */
    public synchronized void start() {
        if (started) {
            return;
        }
        started = true;
        for (int i = 0; i < consumerThreads; i++) {
            consumerPool.submit(this::consumeLoop);
        }
    }

    private void consumeLoop() {
        while (true) {
            FileEvent event;
            try {
                event = queue.take();
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return;
            }
            if (event.isPoisonPill()) {
                // Re-insert so sibling consumers also observe the shutdown sentinel.
                try {
                    queue.put(FileEvent.POISON_PILL);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
                return;
            }
            try {
                process(event);
            } catch (RuntimeException e) {
                LOG.log(Level.WARNING, "Failed to process " + event, e);
            } finally {
                eventsProcessed.incrementAndGet();
            }
        }
    }

    /**
     * Applies a single event to the index. Exposed (package-private would suffice,
     * but public aids testing) so unit tests can drive the indexer deterministically
     * without spinning up the consumer threads.
     */
    public void process(FileEvent event) {
        switch (event.type()) {
            case CREATED:
            case MODIFIED:
                indexFile(event.path());
                break;
            case DELETED:
                removeFile(event.path());
                break;
            case SHUTDOWN:
            default:
                break;
        }
    }

    private void indexFile(Path path) {
        BasicFileAttributes attrs;
        try {
            // Skip directories and vanished files; the watcher may race with deletion.
            if (!Files.exists(path) || Files.isDirectory(path)) {
                return;
            }
            attrs = Files.readAttributes(path, BasicFileAttributes.class);
        } catch (IOException e) {
            LOG.log(Level.FINE, "Could not stat " + path, e);
            return;
        }

        long size = attrs.size();
        long modified = attrs.lastModifiedTime().toMillis();
        String type = FileMetadata.typeOf(path);

        if (size >= largeFileThresholdBytes) {
            // Index immediately without a checksum; hash on the checksum pool.
            FileMetadata pending = new FileMetadata(path, size, modified, FileMetadata.NO_CHECKSUM, type);
            store(pending);
            filesIndexed.incrementAndGet();
            checksumPool.submit(() -> computeChecksumAsync(pending));
        } else {
            String checksum;
            try {
                checksum = Checksums.sha256(path);
                checksumsComputed.incrementAndGet();
            } catch (IOException e) {
                checksum = FileMetadata.NO_CHECKSUM;
            }
            FileMetadata meta = new FileMetadata(path, size, modified, checksum, type);
            store(meta);
            filesIndexed.incrementAndGet();
        }
    }

    /**
     * Inserts/replaces metadata in the main index and keeps the type secondary
     * index consistent. The whole update runs inside {@code index.compute}, which
     * locks the key's bin, so the two maps stay consistent for this path without an
     * external lock. The remapping function touches only {@link #typeIndex}, never
     * the main index it is computing on.
     */
    private void store(FileMetadata meta) {
        index.compute(meta.path(), (p, old) -> {
            if (old != null && !old.fileType().equals(meta.fileType())) {
                removeFromTypeIndex(old.fileType(), p);
            }
            typeIndex.computeIfAbsent(meta.fileType(), k -> ConcurrentHashMap.newKeySet()).add(p);
            return meta;
        });
    }

    private void removeFromTypeIndex(String type, Path path) {
        Set<Path> paths = typeIndex.get(type);
        if (paths != null) {
            paths.remove(path);
        }
    }

    private void computeChecksumAsync(FileMetadata pending) {
        try {
            String checksum = Checksums.sha256(pending.path());
            // Only update if the entry is still the same pending one (no newer event won the race).
            index.computeIfPresent(pending.path(), (p, current) -> {
                if (current.size() == pending.size()
                        && current.lastModifiedMillis() == pending.lastModifiedMillis()) {
                    return current.withChecksum(checksum);
                }
                return current;
            });
            checksumsComputed.incrementAndGet();
        } catch (IOException e) {
            LOG.log(Level.FINE, "Async checksum failed for " + pending.path(), e);
        }
    }

    private void removeFile(Path path) {
        Path key = path.toAbsolutePath().normalize();
        // compute() locks the bin so removal from both maps is serialized per path.
        index.compute(key, (p, old) -> {
            if (old != null) {
                removeFromTypeIndex(old.fileType(), p);
                filesDeleted.incrementAndGet();
            }
            return null; // returning null removes the mapping
        });
    }

    /** Directly inserts metadata (used when restoring from persistence). */
    public void put(FileMetadata metadata) {
        store(metadata);
    }

    /** Live, read-only view of the indexed metadata. */
    public Collection<FileMetadata> snapshot() {
        return Collections.unmodifiableCollection(index.values());
    }

    @Override
    public Collection<FileMetadata> all() {
        return Collections.unmodifiableCollection(index.values());
    }

    @Override
    public Collection<FileMetadata> byType(String type) {
        Set<Path> paths = typeIndex.get(type);
        if (paths == null || paths.isEmpty()) {
            return Collections.emptyList();
        }
        // Re-read each path from the authoritative index so removed entries are
        // never returned even if the secondary index lags briefly.
        List<FileMetadata> out = new ArrayList<>(paths.size());
        for (Path p : paths) {
            FileMetadata m = index.get(p);
            if (m != null) {
                out.add(m);
            }
        }
        return out;
    }

    public FileMetadata get(Path path) {
        return index.get(path.toAbsolutePath().normalize());
    }

    public int size() {
        return index.size();
    }

    public IndexStats stats() {
        long totalBytes = index.values().stream().mapToLong(FileMetadata::size).sum();
        return new IndexStats(
                eventsProcessed.get(),
                filesIndexed.get(),
                filesDeleted.get(),
                checksumsComputed.get(),
                index.size(),
                totalBytes);
    }

    /**
     * Gracefully shuts down the consumer and checksum pools, waiting up to the
     * given timeout for in-flight work (notably async checksums) to finish.
     */
    public void shutdown(long timeout, TimeUnit unit) {
        consumerPool.shutdown();
        checksumPool.shutdown();
        try {
            consumerPool.awaitTermination(timeout, unit);
            checksumPool.awaitTermination(timeout, unit);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
        consumerPool.shutdownNow();
        checksumPool.shutdownNow();
    }
}
