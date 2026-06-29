# Benchmarks

These numbers come from the bundled, reproducible harness
[`com.fileindexer.bench.Benchmark`](src/main/java/com/fileindexer/bench/Benchmark.java),
which exercises the **real** pipeline — directory walk, multi-threaded consumer pool,
per-file SHA-256, and the live non-blocking NIO/TCP/JSON query server. Nothing is mocked.

## What is measured

- **Bootstrap scan + index throughput** — wall-clock time from the start of the recursive
  directory walk until every file is present in the index *with its SHA-256 checksum
  computed*. Reported as files/sec and MB/s.
- **Query latency** — end-to-end client round-trip over a warm TCP connection
  (`send JSON → server parses → linear scan + rank of the full index → JSON response → read`).
  The first 30 queries are discarded as JIT warmup; the next *N* are measured and reported
  as p50 / p90 / p99.

## How to run

### Windows (PowerShell)

```powershell
# build + single run
powershell -ExecutionPolicy Bypass -File scripts\benchmark.ps1

# 7 trials, prints the median files/sec, p50, p99 (recommended for citable numbers)
powershell -ExecutionPolicy Bypass -File scripts\benchmark.ps1 -Files 10000 -Queries 100 -Trials 7
```

### Any platform (direct)

```bash
mvn -DskipTests package
java -cp target/windows-file-indexer.jar com.fileindexer.bench.Benchmark 10000 100
```

Arguments: `[fileCount] [queryCount] [dir]`. Files are created in a temp directory and
deleted afterwards.

## Reference results

> Numbers depend on CPU, disk, and OS file-change backend. Run the harness on your own
> machine for figures to cite. Because the total runtime is sub-second, report the
> **median across several trials** (the script does this with `-Trials`).

| Environment | Files | Index throughput (median) | Query p50 | Query p99 |
| ----------- | -----:| -------------------------:| ---------:| ---------:|
| Apple M2, 8 cores, macOS 14.5, OpenJDK 11, SSD | 10,000 (~2.2 KB avg) | ~32,000 files/sec | 4.6 ms | 10.0 ms |
| _Windows (fill in from your run)_ | 10,000 | _… files/sec_ | _… ms_ | _… ms_ |

Each run verifies correctness as part of the measurement: it asserts all 10,000 files are
indexed and prints `checksums computed: 10,000`, so the throughput number always reflects
fully-hashed files, not a partial index.

## Notes on cross-platform comparison

Indexing throughput is CPU/disk bound and should be broadly comparable across platforms.
*Live* change-detection latency is not measured here, but differs sharply by OS: Windows is
event-driven via the NTFS change journal (`ReadDirectoryChangesW`), Linux via `inotify`, and
macOS falls back to a polling `WatchService` (seconds of latency). See the README for detail.
