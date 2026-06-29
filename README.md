# Windows File Indexer

A production-quality, multithreaded **file system indexer and query server** for
Windows, written in Java. It watches a directory tree using native OS change
notifications, maintains an in-memory index (path, size, last-modified, SHA-256
checksum, file type), snapshots that index to an embedded SQLite database, and
exposes a non-blocking TCP query server speaking newline-delimited JSON.

It is built to demonstrate clean OOP, real concurrency, appropriate data
structures, database persistence, and Windows-platform scripting.

[![CI](https://github.com/paularezzonico1/windows-file-indexer/actions/workflows/ci.yml/badge.svg)](https://github.com/paularezzonico1/windows-file-indexer/actions/workflows/ci.yml)
![Java](https://img.shields.io/badge/Java-11%2B-blue)
![License](https://img.shields.io/badge/license-MIT-green)

## Highlights

- **~32,000 files/sec** indexing throughput with per-file SHA-256 (10,000 files, Apple M2; measured — see [`BENCHMARKS.md`](BENCHMARKS.md)).
- **4.6 ms p50 / 10 ms p99** query latency over the TCP + JSON server.
- **44 automated tests, ~78% line coverage** (JUnit 5), run on both Linux and Windows in CI.
- **Lock-free hot path:** producer/consumer over a `BlockingQueue`, `ConcurrentHashMap` index, `AtomicLong` counters, non-blocking NIO server — no locks on the per-event or per-query path.
- **Concurrent secondary index:** a `type → paths` index makes type-filtered queries O(matches) instead of O(total), kept consistent with the primary index via per-key `compute()` (no coarse lock) — see [`DESIGN.md`](DESIGN.md).
- **Design patterns with intent:** Strategy (ranking), Repository (persistence), plus immutable value objects.
- **Zero third-party runtime deps** beyond the SQLite JDBC driver — the JSON protocol and CLI parser are hand-written.

### Why I built this

This project is my way of taking everything from my object-oriented programming
class out of toy exercises and into something that actually runs end-to-end. In
class the big ideas — encapsulation, polymorphism, interfaces vs. implementations,
and the GoF design patterns — usually showed up one at a time in small examples. I
wanted to see whether I could make them earn their keep in a single real system, so
I deliberately wired them into a tool I'd genuinely use: something that watches my
files and lets me query them.

Concretely, the course concepts map onto the code like this:

- Encapsulation & immutability → `FileMetadata`/`FileEvent` are immutable value
  objects with value-based `equals`/`hashCode`; nothing outside a class can mutate
  its state, which is also what makes them safe to share across threads.
- Polymorphism & the Strategy pattern → result ranking is a `RankingStrategy`
  interface with `BySizeRanking` / `ByRecencyRanking` / `ByNameRanking`
  implementations, selected at runtime instead of with a giant `if/else`.
- Programming to an interface (Repository pattern) → the rest of the app talks
  to `FileRepository`, never to SQL; `SqliteFileRepository` is just one
  implementation, so the storage could be swapped without touching anything else.
- Separation of concerns / single responsibility → the watcher, indexer, query
  engine, persistence layer, and server are each one focused class, wired together
  by `IndexerApplication`.

The longer write-up of these decisions — *why* Strategy, *why* Repository, *why* a
non-blocking server, and how the concurrency fits in — is in [`DESIGN.md`](DESIGN.md).
Building it this way is what made the patterns finally click for me beyond the exam.

---

## Architecture

```
                          ┌───────────────────────────────────────────────┐
                          │                  IndexerApplication            │
                          │            (lifecycle / dependency wiring)     │
                          └───────────────────────────────────────────────┘
                                                 │
        produces                                 │ owns                       restores / snapshots
  ┌──────────────┐   FileEvent   ┌────────────────────────────┐   FileMetadata   ┌───────────────────────┐
  │ FileWatcher  │ ────────────▶ │   BlockingQueue<FileEvent> │ ───────────────▶ │  FileIndexer          │
  │ (producer)   │               └────────────────────────────┘   consumer pool  │  ConcurrentHashMap    │
  │ WatchService │                                                                │  <Path,FileMetadata>  │
  └──────────────┘                                                                └───────────┬───────────┘
        ▲                                                                                      │ snapshot()
        │ NTFS change journal (Windows)                                                        │
        │ inotify (Linux) / kqueue+polling (macOS)                       ┌──────────────────────▼─────────────┐
                                                                         │  QueryEngine                       │
  ┌──────────────────────┐        query (JSON/TCP)                       │  Strategy: size/recency/name       │
  │  QueryServer (NIO)    │ ◀──────────────────────────────────────────▶ │  glob / regex / range filters      │
  │  selector + handlers  │        results (JSON/TCP)                     └────────────────────────────────────┘
  └──────────────────────┘
        ▲                                                                ┌────────────────────────────────────┐
        │ newline-delimited JSON                                         │  FileRepository (Repository)        │
  curl / netcat / query.ps1 / `--query`                                  │  SqliteFileRepository (sqlite-jdbc) │
                                                                         └────────────────────────────────────┘
```

| Component             | Responsibility                                                                 |
| --------------------- | ------------------------------------------------------------------------------ |
| `FileWatcher`         | Producer. Recursively watches the tree via `WatchService`; emits `FileEvent`s. |
| `FileIndexer`         | Consumer pool. Maintains the `ConcurrentHashMap` index; hashes files.          |
| `QueryEngine`         | Filters + ranks the index (Strategy pattern for ranking).                      |
| `FileRepository`      | Repository abstraction; `SqliteFileRepository` persists snapshots.             |
| `QueryServer`         | Non-blocking NIO TCP server speaking newline-delimited JSON.                   |
| `IndexerApplication`  | Wires everything together and owns startup/shutdown.                            |
| `Main`                | CLI: daemon mode (`--watch`) and query-client mode (`--query`).                |

### Project layout

```
src/main/java/com/fileindexer/
├── model/        FileMetadata, FileEvent          (immutable value objects)
├── watcher/      FileWatcher                       (producer over WatchService)
├── index/        FileIndexer, IndexView, IndexStats (ConcurrentHashMap + type secondary index)
├── query/        QueryEngine, SearchQuery,         (filtering + Strategy ranking)
│                 RankingStrategy + By{Size,Recency,Name}Ranking
├── persistence/  FileRepository, SqliteFileRepository (Repository pattern)
├── server/       QueryServer, RequestHandler, QueryRequestHandler (NIO + JSON)
├── cli/          Main, ArgsParser, IndexerApplication (entry point + wiring)
├── util/         Json, Checksums                   (dependency-free helpers)
└── bench/        Benchmark                         (reproducible perf harness)
```

24 main classes, 10 test classes. See [`DESIGN.md`](DESIGN.md) for the rationale behind each.

---

## Build

Requires **JDK 11+** and **Maven 3.6+**.

```bash
mvn verify            # compile + run the full JUnit 5 suite
mvn -DskipTests package   # produce the fat JAR
# -> target/windows-file-indexer.jar  (includes sqlite-jdbc + native libs)
```

---

## Usage

### Start the indexer daemon

```bash
java -jar target/windows-file-indexer.jar --watch "C:\Users\me\Documents" --port 9099
```

| Flag             | Default          | Meaning                                  |
| ---------------- | ---------------- | ---------------------------------------- |
| `--watch <dir>`  | —                | Directory tree to index (daemon mode).   |
| `--port <n>`     | `9099`           | TCP port for the query server.           |
| `--db <path>`    | `fileindex.db`   | SQLite snapshot file.                    |
| `--query <pat>`  | —                | One-shot query against a running daemon. |
| `--regex`        | off              | Treat the query pattern as a regex.      |
| `--type <ext>`   | —                | Filter by file type/extension.           |
| `--rank <name>`  | `recency`        | Ranking: `size` \| `recency` \| `name`.  |
| `--limit <n>`    | unlimited        | Cap the number of results.               |
| `--host <host>`  | `localhost`      | Daemon host for query mode.              |

### Query it

The built-in client:

```bash
java -jar target/windows-file-indexer.jar --query "*.pdf" --rank size --limit 10
```

Or any TCP tool — the protocol is one JSON request per line, one JSON response per line:

```bash
# netcat
echo '{"action":"search","name":"*.pdf","rank":"size","limit":5}' | nc localhost 9099

# stats
echo '{"action":"stats"}' | nc localhost 9099

# liveness
echo '{"action":"ping"}' | nc localhost 9099
```

#### Query protocol

Request object keys (all optional except `action`):

| Key              | Type    | Notes                                         |
| ---------------- | ------- | --------------------------------------------- |
| `action`         | string  | `search` (default) \| `stats` \| `ping`.      |
| `name`           | string  | Glob (default) or regex if `regex` is true.   |
| `regex`          | bool    | Interpret `name` as a regular expression.     |
| `type`           | string  | File type/extension filter (e.g. `pdf`).      |
| `minSize`/`maxSize` | number | Inclusive size bounds in bytes.            |
| `modifiedAfter`/`modifiedBefore` | number | Inclusive epoch-millis bounds. |
| `rank`           | string  | `size` \| `recency` \| `name`.                |
| `limit`          | number  | Max results (`0`/omitted = unlimited).        |

Response: `{"status":"ok","count":N,"results":[{path,size,modifiedAt,checksum,type},...]}`
or `{"status":"error","message":"..."}`.

---

## Windows deployment

### One-step install (PowerShell, no admin required)

```powershell
mvn -DskipTests package
powershell -ExecutionPolicy Bypass -File scripts\install.ps1 -WatchDir "C:\Users\me\Documents" -Port 9099
```

`scripts/install.ps1`:

1. Creates the data directory at `%APPDATA%\WindowsFileIndexer` and copies the fat JAR there.
2. Registers a **PATH** entry (a `fileindexer.cmd` wrapper) so you can run `fileindexer` from any shell.
3. Creates a **Windows scheduled task** `WindowsFileIndexer` that starts the indexer **at logon**.

Start it immediately without logging out:

```powershell
Start-ScheduledTask -TaskName WindowsFileIndexer
```

### Querying from PowerShell (no netcat needed)

`scripts/query.ps1` wraps the TCP protocol with a native `TcpClient`:

```powershell
# Largest 10 PDFs
scripts\query.ps1 -Pattern '*.pdf' -Rank size -Limit 10

# Regex search
scripts\query.ps1 -Pattern '.*\.(docx|xlsx)$' -Regex

# Indexer statistics
scripts\query.ps1 -Stats

# Raw JSON object
scripts\query.ps1 -Pattern '*.log' -Raw
```

### Alternative launcher

```bat
scripts\start.bat "C:\Users\me\Documents" 9099
```

---

## Why `WatchService` uses NTFS change notifications on Windows

The directory watching is built on the JDK `java.nio.file.WatchService`. That API
is intentionally a thin, portable wrapper over each operating system's **native**
file-change-notification facility — it is *not* a generic polling loop on platforms
that provide a kernel mechanism:

| OS          | Native backend used by `WatchService`                                           | Mechanism      |
| ----------- | ------------------------------------------------------------------------------- | -------------- |
| **Windows** | **`ReadDirectoryChangesW`** over the **NTFS change journal**                     | event-driven   |
| Linux       | `inotify`                                                                        | event-driven   |
| macOS       | `kqueue`, falling back to a `PollingWatchService`                                | mostly polling |

On Windows, the JDK's `WindowsWatchService` calls `ReadDirectoryChangesW`, which is
serviced by the NTFS file system's change-tracking. The OS **pushes** create/modify/delete
notifications to the process as they happen, so the indexer is woken only when something
actually changes — there is no busy polling of the tree, and latency is effectively
immediate. This is the core efficiency claim: on Windows we ride the same change-journal
infrastructure that powers tools like the Windows Search indexer, rather than periodically
re-`stat`-ing every file.

> **Note on macOS:** the JDK ships only a polling `WatchService` on macOS, so newly created
> files can take a few seconds to be detected during local development on a Mac. This is a
> platform limitation of the JDK on macOS, **not** of this project — on the Windows target the
> same code is event-driven and near-instant. The CI matrix runs the suite on a real
> `windows-latest` runner to keep that path honest.

---

## Testing

```bash
mvn verify
```

The JUnit 5 suite covers:

- **`FileMetadata`** — value equality, hashing, normalization, type derivation.
- **`QueryEngine`** — glob & regex matching, all range filters, all three ranking strategies, limits.
- **`SqliteFileRepository`** — snapshot → restore → query round trips, upsert, delete.
- **`FileIndexer`** — concurrent multi-producer/multi-consumer load over the `BlockingQueue`,
  delete handling, and async large-file checksum computation.
- **`QueryServer`** — the JSON protocol exercised over real TCP sockets (ping, search, stats, errors,
  pipelined queries on one connection).
- **`Json`** — the dependency-free reader/writer.

See [`DESIGN.md`](DESIGN.md) for the OOP and concurrency rationale.
