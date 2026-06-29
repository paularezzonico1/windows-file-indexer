package com.fileindexer.model;

import java.nio.file.Path;
import java.util.Objects;

/**
 * A change emitted by the {@link com.fileindexer.watcher.FileWatcher} and consumed
 * by the {@link com.fileindexer.index.FileIndexer}.
 *
 * <p>Events flow producer-to-consumer over a {@link java.util.concurrent.BlockingQueue}.
 * A single special instance, {@link #POISON_PILL}, is used as a shutdown sentinel so
 * consumers can drain and terminate cleanly without an out-of-band signal.
 */
public final class FileEvent {

    public enum Type {
        CREATED,
        MODIFIED,
        DELETED,
        /** Sentinel type carried only by {@link #POISON_PILL}. */
        SHUTDOWN
    }

    /** Shutdown sentinel placed on the queue to unblock and stop consumer workers. */
    public static final FileEvent POISON_PILL = new FileEvent(Type.SHUTDOWN, null, 0L);

    private final Type type;
    private final Path path;
    private final long timestampMillis;

    public FileEvent(Type type, Path path, long timestampMillis) {
        this.type = Objects.requireNonNull(type, "type");
        // path is null only for the poison pill
        this.path = path;
        this.timestampMillis = timestampMillis;
    }

    public static FileEvent created(Path path) {
        return new FileEvent(Type.CREATED, path, System.currentTimeMillis());
    }

    public static FileEvent modified(Path path) {
        return new FileEvent(Type.MODIFIED, path, System.currentTimeMillis());
    }

    public static FileEvent deleted(Path path) {
        return new FileEvent(Type.DELETED, path, System.currentTimeMillis());
    }

    public boolean isPoisonPill() {
        return type == Type.SHUTDOWN;
    }

    public Type type() {
        return type;
    }

    public Path path() {
        return path;
    }

    public long timestampMillis() {
        return timestampMillis;
    }

    @Override
    public boolean equals(Object o) {
        if (this == o) {
            return true;
        }
        if (!(o instanceof FileEvent)) {
            return false;
        }
        FileEvent that = (FileEvent) o;
        return timestampMillis == that.timestampMillis
                && type == that.type
                && Objects.equals(path, that.path);
    }

    @Override
    public int hashCode() {
        return Objects.hash(type, path, timestampMillis);
    }

    @Override
    public String toString() {
        return "FileEvent{type=" + type + ", path=" + path + ", timestampMillis=" + timestampMillis + '}';
    }
}
