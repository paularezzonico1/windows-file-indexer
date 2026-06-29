# Design notes

This document records the design decisions behind the indexer: the OOP patterns,
the concurrency model, and the trade-offs taken. It is the "why" companion to the
"what" in [`README.md`](README.md).

---

## OOP decisions

### Strategy pattern for result ranking

`QueryEngine` never hard-codes how results are ordered. Instead a `RankingStrategy`
supplies a `Comparator<FileMetadata>`:

```java
public interface RankingStrategy {
    String name();
    Comparator<FileMetadata> comparator();
}
```

with `BySizeRanking`, `ByRecencyRanking`, and `ByNameRanking` implementations and a
`RankingStrategy.byName(String)` resolver for the wire/CLI.

**Why Strategy.** Ranking is the one part of querying that genuinely varies, and it
varies independently of *filtering*. Encoding each ordering as an interchangeable
object means:

- New rankings (e.g. "by checksum collision count") drop in without editing `QueryEngine`
  — it stays closed for modification, open for extension (OCP).
- The choice is data-driven: the protocol passes `"rank":"size"`, the resolver maps it
  to an object, and the engine just calls `.comparator()`. No `switch` on ranking type
  is scattered through the query path.
- Each strategy is trivially unit-testable in isolation.

A plain `Comparator` field would have worked mechanically, but naming the abstraction
(`RankingStrategy`) and giving each strategy an identity (`name()`) is what lets the
server, CLI, and tests all refer to rankings by a stable token.

### Repository pattern for persistence

`FileRepository` is a storage-agnostic interface (`save`, `saveAll`, `loadAll`,
`deleteByPath`, `count`); `SqliteFileRepository` is the only implementation today.

**Why Repository.** It confines *all* SQL and JDBC to one class. The rest of the
application — `IndexerApplication`, tests — speaks in `FileMetadata`, never in
`ResultSet`s. That yields:

- **Swappability.** Moving to a different store (Postgres, a flat file, an in-memory
  fake for tests) means writing one new implementation; nothing else changes.
- **Testability.** Persistence tests target the interface and use a `@TempDir` SQLite
  file; consumers could be tested against a hand-rolled in-memory `FileRepository`.
- **A clean unchecked error boundary.** `SQLException` is wrapped in
  `PersistenceException` so callers are not forced to handle checked SQL exceptions or
  leak storage concerns upward.

### NIO for the query server

`QueryServer` uses a single `Selector` thread for all socket I/O plus a small handler
thread pool for request processing, rather than a thread-per-connection blocking server.

**Why NIO / non-blocking.** An indexer may be polled by many short-lived clients
(scripts, dashboards, `query.ps1` invocations). Thread-per-connection couples the
connection count to the thread count and lets one slow client tie up a thread. With a
selector:

- One I/O thread multiplexes arbitrarily many connections; memory and scheduling stay flat.
- **I/O is separated from work.** The selector only reads/writes bytes and frames
  newline-delimited JSON; the potentially slow part (querying the index) runs on the
  handler pool, so a slow query never stalls I/O for other clients.
- Back-pressure is explicit: outbound buffers are queued per connection and `OP_WRITE`
  interest is toggled only while there is something to flush.

The cost is more intricate code (interest-op juggling, partial-read framing), which is
why the framing and write-readiness logic is centralized and well-commented in one class.

### Other deliberate choices

- **Immutable value objects.** `FileMetadata` and `FileEvent` are immutable with
  value-based `equals`/`hashCode`. Immutability makes them safe to share across the
  producer, consumer, query, and persistence threads without defensive copying.
- **`withChecksum` copy-on-write.** The deferred large-file checksum updates the index
  via `computeIfPresent` with a fresh `FileMetadata`, never by mutating a shared object.
- **Dependency-free `Json` and `ArgsParser`.** The wire format and CLI deliberately
  avoid external libraries so the protocol and argument handling have no third-party
  surface; the only runtime dependency is the SQLite JDBC driver.

---

## Concurrency model

```
 FileWatcher ──put──▶ BlockingQueue<FileEvent> ──take──▶ FileIndexer consumer pool
 (1 producer thread)                                     (N worker threads)
                                                              │
                                                              ├─ small file: hash inline
                                                              └─ large file: submit to checksum pool
 QueryServer selector thread ──dispatch──▶ handler pool ──read──▶ ConcurrentHashMap index
```

### Why a `BlockingQueue` over a raw shared collection

The watcher (producer) and indexer workers (consumers) are decoupled by a
`LinkedBlockingQueue<FileEvent>`. A raw shared `List` guarded by locks would force us to
hand-roll the hard parts: consumers busy-waiting or `wait()/notify()` when empty,
producers signalling, and correct handover under contention.

`BlockingQueue` gives us, correctly and for free:

- **Blocking handover.** `take()` parks idle consumers until work arrives — no spinning,
  no missed-signal bugs.
- **Natural back-pressure** (and the option of a bounded queue if memory must be capped).
- **A clean shutdown primitive.** A single `POISON_PILL` sentinel is `put` on the queue;
  each consumer that draws it re-inserts it for its siblings and exits. Combined with
  `ExecutorService.awaitTermination`, shutdown is deterministic and lossless — every
  already-enqueued event is processed before the workers stop.

### Why `ConcurrentHashMap` over a synchronized `HashMap`

The index is read by query threads and written by indexer/checksum threads
simultaneously and constantly. A `Collections.synchronizedMap(HashMap)` serializes
*every* access on one lock, so a burst of writes would block all queries and vice-versa.

`ConcurrentHashMap` instead:

- Uses lock striping / CAS so concurrent readers never block and writers contend only on
  the same bucket — query throughput is unaffected by indexing load.
- Provides the **atomic compound operations** this design relies on:
  `computeIfPresent` is used to apply an async checksum *only if* the entry has not been
  superseded by a newer event (it compares size + mtime inside the atomic update),
  closing the read-modify-write race without an external lock.
- Lets `snapshot()` hand the query engine a live, weakly-consistent view of `values()`
  without copying or locking the whole map.

### The type secondary index (and how it stays consistent without a lock)

The primary index answers "give me the metadata for this path" in O(1). But a
type-filtered query ("all PDFs") over a primary index alone is an O(n) scan of every
file. To make those queries O(*matches*), `FileIndexer` maintains a **secondary index**:
`ConcurrentHashMap<String, Set<Path>>` mapping a file type to the set of paths of that
type (the sets are `ConcurrentHashMap.newKeySet()`). `QueryEngine` programs to an
`IndexView` interface and, when a query carries a type filter, pulls candidates from
`byType(type)` instead of scanning everything.

The interesting part is keeping two maps consistent under concurrency **without a coarse
lock**. The invariant is: for any path, the main-index entry and its membership in the
type buckets must agree. The technique is to route *every* per-path mutation through
`ConcurrentHashMap.compute(path, …)` on the **main** index. `compute` locks that key's
bin for the duration of the remapping function, so for a given path the main-map write
and the matching secondary-index write happen as one serialized step; different paths
still proceed fully in parallel (different bins). Crucially, the remapping function only
ever touches the *secondary* map, never the main map it is computing on — which is the one
thing `ConcurrentHashMap.compute` forbids.

Two further safeguards make the secondary index safe to be even briefly stale:

- `byType` re-reads each candidate path from the authoritative main index and drops any
  that have vanished, so it can never return a deleted entry.
- `QueryEngine` still applies the type predicate to the candidates, so correctness does
  not depend on the bucket being exact — the secondary index is a pure accelerator, and a
  miss would at worst fall back to filtering, never return a wrong result.

A concurrency test drives four producers and asserts the buckets exactly partition the
index (no duplicates, no omissions) after the dust settles.

### Counters and shared stats

All cross-thread counters (`eventsProcessed`, `filesIndexed`, `filesDeleted`,
`checksumsComputed`) are `AtomicLong`. They are incremented from many worker threads and
read from query threads; atomics avoid both lost updates and a lock around the hot path.
`IndexStats` is an immutable snapshot assembled on demand, so a stats response is always
internally consistent at the moment it is taken.

### Two pools, not one

`FileIndexer` owns **two** `ExecutorService`s with distinct roles:

1. A **consumer pool** that drains the queue and applies events.
2. A **checksum pool** that hashes large files (≥ 8 MiB by default).

Separating them keeps an expensive hash of a multi-gigabyte file from occupying a
consumer thread and starving event processing: large files are indexed immediately
(size, mtime, type) with an empty checksum, and the digest is filled in asynchronously.
Small files are hashed inline, since the overhead of a hand-off would exceed the hashing
cost. Both pools use daemon threads and are shut down with `awaitTermination` so in-flight
checksums complete before the final SQLite snapshot is written.

### The `synchronized` we *did* keep

The brief was "no raw `synchronized` except where necessary." The two places it remains
are `FileIndexer.start()` and the server lifecycle — guarding **one-time start-up state
transitions**, not the hot data path. Idempotent start is naturally expressed as a short
critical section and is not performance-sensitive; using an atomic flag there would be
cleverness without benefit. Everything on the per-event and per-query path is lock-free
(concurrent collections + atomics).

---

## Trade-offs and limitations

- **Index lives in memory; SQLite is a snapshot, not a live mirror.** The DB is written
  on shutdown and read on startup so cold starts skip a full re-scan. Between snapshots
  the source of truth is the `ConcurrentHashMap`. A crash loses changes since the last
  snapshot — acceptable for an index that can always be rebuilt from the file system, and
  far cheaper than writing through to SQLite on every event.
- **macOS detection latency.** As noted in the README, the JDK ships only a polling
  `WatchService` on macOS, so local Mac development sees multi-second detection latency.
  The Windows target (and the Linux CI runner) are event-driven.
- **Deletes are reconciled by path.** After an `ENTRY_DELETE` the entry is gone, so the
  watcher cannot tell whether it was a file or directory; the indexer simply removes any
  index entry under that path. Directory deletes are handled because their contained files
  were individually indexed by absolute path.
