package com.fileindexer.watcher;

import com.fileindexer.model.FileEvent;

import java.io.IOException;
import java.nio.file.ClosedWatchServiceException;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.StandardWatchEventKinds;
import java.nio.file.WatchEvent;
import java.nio.file.WatchKey;
import java.nio.file.WatchService;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.BlockingQueue;
import java.util.logging.Level;
import java.util.logging.Logger;

/**
 * Producer side of the pipeline. Recursively watches a directory tree using the
 * JDK {@link WatchService} and publishes {@link FileEvent}s onto a
 * {@link BlockingQueue} for the indexer to consume.
 *
 * <p><b>Platform note.</b> {@link WatchService} is a thin wrapper over the host
 * OS's native change-notification facility. On Windows that is the NTFS change
 * journal exposed via {@code ReadDirectoryChangesW}, on Linux it is {@code inotify},
 * and on macOS it falls back to the {@code kqueue}/polling implementation. The
 * Windows path is event-driven (no polling), which is the efficiency claim made
 * in the README.
 *
 * <p>The watcher is a {@link Runnable} so it can be driven by its own producer
 * thread. It registers a {@link WatchKey} per directory and re-registers newly
 * created sub-directories so the whole tree stays covered as it grows.
 */
public final class FileWatcher implements Runnable {

    private static final Logger LOG = Logger.getLogger(FileWatcher.class.getName());

    private final Path root;
    private final BlockingQueue<FileEvent> queue;
    private final WatchService watchService;
    private final Map<WatchKey, Path> keys = new HashMap<>();

    private volatile boolean running = true;

    public FileWatcher(Path root, BlockingQueue<FileEvent> queue) throws IOException {
        this.root = root.toAbsolutePath().normalize();
        this.queue = queue;
        this.watchService = this.root.getFileSystem().newWatchService();
    }

    /**
     * Performs the initial recursive scan: registers every directory with the
     * watch service and emits a CREATED event for every existing file so the
     * index is seeded with the current tree state.
     */
    public void bootstrap() throws IOException {
        Files.walkFileTree(root, new SimpleFileVisitor<Path>() {
            @Override
            public FileVisitResult preVisitDirectory(Path dir, BasicFileAttributes attrs) throws IOException {
                register(dir);
                return FileVisitResult.CONTINUE;
            }

            @Override
            public FileVisitResult visitFile(Path file, BasicFileAttributes attrs) {
                publish(FileEvent.created(file));
                return FileVisitResult.CONTINUE;
            }
        });
    }

    private void register(Path dir) throws IOException {
        WatchKey key = dir.register(
                watchService,
                StandardWatchEventKinds.ENTRY_CREATE,
                StandardWatchEventKinds.ENTRY_MODIFY,
                StandardWatchEventKinds.ENTRY_DELETE);
        keys.put(key, dir);
    }

    @Override
    public void run() {
        try {
            while (running) {
                WatchKey key;
                try {
                    key = watchService.take();
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    break;
                } catch (ClosedWatchServiceException e) {
                    // stop() closed the service; this is the normal shutdown path.
                    break;
                }

                Path dir = keys.get(key);
                if (dir == null) {
                    key.pollEvents();
                    key.reset();
                    continue;
                }

                for (WatchEvent<?> event : key.pollEvents()) {
                    WatchEvent.Kind<?> kind = event.kind();
                    if (kind == StandardWatchEventKinds.OVERFLOW) {
                        LOG.warning("WatchService overflow under " + dir + "; some events may have been lost");
                        continue;
                    }
                    @SuppressWarnings("unchecked")
                    WatchEvent<Path> ev = (WatchEvent<Path>) event;
                    Path child = dir.resolve(ev.context());
                    dispatch(kind, child);
                }

                boolean valid = key.reset();
                if (!valid) {
                    keys.remove(key);
                    if (keys.isEmpty()) {
                        break;
                    }
                }
            }
        } finally {
            close();
        }
    }

    private void dispatch(WatchEvent.Kind<?> kind, Path child) {
        if (kind == StandardWatchEventKinds.ENTRY_CREATE) {
            // A newly created directory must be registered so its contents are watched too.
            if (Files.isDirectory(child)) {
                try {
                    registerTreeAndSeed(child);
                } catch (IOException e) {
                    LOG.log(Level.WARNING, "Failed to register new directory " + child, e);
                }
            } else {
                publish(FileEvent.created(child));
            }
        } else if (kind == StandardWatchEventKinds.ENTRY_MODIFY) {
            if (!Files.isDirectory(child)) {
                publish(FileEvent.modified(child));
            }
        } else if (kind == StandardWatchEventKinds.ENTRY_DELETE) {
            // We cannot tell after the fact whether the deleted entry was a file
            // or directory; emit a DELETE and let the indexer reconcile by path.
            publish(FileEvent.deleted(child));
        }
    }

    private void registerTreeAndSeed(Path dir) throws IOException {
        Files.walkFileTree(dir, new SimpleFileVisitor<Path>() {
            @Override
            public FileVisitResult preVisitDirectory(Path d, BasicFileAttributes attrs) throws IOException {
                register(d);
                return FileVisitResult.CONTINUE;
            }

            @Override
            public FileVisitResult visitFile(Path file, BasicFileAttributes attrs) {
                publish(FileEvent.created(file));
                return FileVisitResult.CONTINUE;
            }
        });
    }

    private void publish(FileEvent event) {
        try {
            queue.put(event);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            running = false;
        }
    }

    /** Signals the watch loop to stop; safe to call from another thread. */
    public void stop() {
        running = false;
        try {
            watchService.close();
        } catch (IOException e) {
            LOG.log(Level.FINE, "Error closing watch service", e);
        }
    }

    private void close() {
        try {
            watchService.close();
        } catch (IOException e) {
            LOG.log(Level.FINE, "Error closing watch service", e);
        }
    }

    public Path root() {
        return root;
    }
}
