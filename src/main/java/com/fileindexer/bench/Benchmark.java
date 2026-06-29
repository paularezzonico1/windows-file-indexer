package com.fileindexer.bench;

import com.fileindexer.index.FileIndexer;
import com.fileindexer.model.FileEvent;
import com.fileindexer.query.QueryEngine;
import com.fileindexer.server.QueryRequestHandler;
import com.fileindexer.server.QueryServer;
import com.fileindexer.watcher.FileWatcher;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.Arrays;
import java.util.Comparator;
import java.util.Random;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.stream.Stream;

/**
 * Self-contained benchmark for the indexing and query paths. Runs the <em>real</em>
 * pipeline (directory walk, multi-threaded consumer pool, per-file SHA-256, live
 * NIO/TCP/JSON query server) so the numbers reflect production behavior, not a mock.
 *
 * <p>Run from the fat JAR (works identically on Windows, Linux, macOS):
 * <pre>
 *   java -cp target/windows-file-indexer.jar com.fileindexer.bench.Benchmark [files] [queries] [dir]
 * </pre>
 * Defaults: {@code 10000} files, {@code 100} queries, a temp directory under
 * {@code java.io.tmpdir}. The directory is deleted afterwards.
 */
public final class Benchmark {

    private static final String[] EXTS = {"txt", "log", "dat", "pdf", "csv"};

    private Benchmark() {
    }

    public static void main(String[] args) throws Exception {
        int fileCount = args.length > 0 ? Integer.parseInt(args[0]) : 10_000;
        int queryCount = args.length > 1 ? Integer.parseInt(args[1]) : 100;
        Path root = args.length > 2
                ? Paths.get(args[2])
                : Paths.get(System.getProperty("java.io.tmpdir"), "wfi-bench-" + System.nanoTime());

        System.out.println("Windows File Indexer — benchmark");
        System.out.printf("OS=%s arch=%s  CPUs=%d  JVM=%s%n",
                System.getProperty("os.name"),
                System.getProperty("os.arch"),
                Runtime.getRuntime().availableProcessors(),
                System.getProperty("java.version"));
        System.out.printf("Config: files=%,d queries=%,d dir=%s%n%n", fileCount, queryCount, root);

        try {
            long totalBytes = createFiles(root, fileCount);
            benchmarkIndexAndQuery(root, fileCount, queryCount, totalBytes);
        } finally {
            deleteRecursively(root);
        }
    }

    private static long createFiles(Path root, int fileCount) throws IOException {
        Random rnd = new Random(42);
        Files.createDirectories(root);
        long totalBytes = 0;
        long start = System.nanoTime();
        byte[] buf = new byte[4096];
        for (int i = 0; i < fileCount; i++) {
            String ext = EXTS[i % EXTS.length];
            int size = 256 + rnd.nextInt(3840); // ~256B .. ~4KB so checksum work is non-trivial
            rnd.nextBytes(buf);
            Files.write(root.resolve("file-" + i + "." + ext), Arrays.copyOf(buf, size));
            totalBytes += size;
        }
        double secs = (System.nanoTime() - start) / 1e9;
        System.out.printf("Created %,d files (avg %,d bytes) in %.2fs%n",
                fileCount, totalBytes / fileCount, secs);
        return totalBytes;
    }

    private static void benchmarkIndexAndQuery(Path root, int fileCount, int queryCount, long totalBytes)
            throws Exception {
        // ---- bootstrap scan + full index (with real SHA-256 per file) ----
        BlockingQueue<FileEvent> queue = new LinkedBlockingQueue<>();
        FileIndexer indexer = new FileIndexer(queue);
        indexer.start();
        FileWatcher watcher = new FileWatcher(root, queue);

        long t0 = System.nanoTime();
        watcher.bootstrap();
        while (indexer.size() < fileCount) {
            Thread.sleep(2);
        }
        double indexSecs = (System.nanoTime() - t0) / 1e9;
        System.out.printf("Bootstrap scan + index of %,d files: %.3fs  ->  %,.0f files/sec  (%.1f MB/s)%n",
                fileCount, indexSecs, fileCount / indexSecs, (totalBytes / 1e6) / indexSecs);
        System.out.printf("Index size: %,d   checksums computed: %,d%n",
                indexer.size(), indexer.stats().checksumsComputed());

        // ---- query latency over the live TCP/JSON server -----------------
        QueryEngine engine = new QueryEngine(indexer); // type-accelerated via secondary index
        QueryServer server = new QueryServer(0, new QueryRequestHandler(engine, indexer));
        server.start();

        String[] queries = {
            "{\"action\":\"search\",\"name\":\"*.pdf\",\"rank\":\"size\",\"limit\":50}",
            "{\"action\":\"search\",\"name\":\"*.log\",\"rank\":\"recency\",\"limit\":25}",
            "{\"action\":\"search\",\"type\":\"csv\",\"rank\":\"name\",\"limit\":100}",
            "{\"action\":\"search\",\"name\":\"file-1*\",\"limit\":50}",
            "{\"action\":\"search\",\"minSize\":1000,\"maxSize\":3000,\"rank\":\"size\",\"limit\":50}",
        };

        try (Socket socket = new Socket("localhost", server.port())) {
            OutputStream out = socket.getOutputStream();
            BufferedReader in = new BufferedReader(
                    new InputStreamReader(socket.getInputStream(), StandardCharsets.UTF_8));

            for (int i = 0; i < 30; i++) { // warmup (JIT); not measured
                send(out, in, queries[i % queries.length]);
            }

            long[] latencies = new long[queryCount];
            for (int i = 0; i < queryCount; i++) {
                long s = System.nanoTime();
                send(out, in, queries[i % queries.length]);
                latencies[i] = System.nanoTime() - s;
            }
            report(latencies, queryCount);
        }

        server.stop();
        queue.put(FileEvent.POISON_PILL);
        indexer.shutdown(10, TimeUnit.SECONDS);
    }

    private static void send(OutputStream out, BufferedReader in, String query) throws IOException {
        out.write((query + "\n").getBytes(StandardCharsets.UTF_8));
        out.flush();
        in.readLine();
    }

    private static void report(long[] latencies, int queryCount) {
        Arrays.sort(latencies);
        System.out.printf("%nQuery round-trip latency over %,d queries (TCP + JSON, warm connection):%n", queryCount);
        System.out.printf("  p50  = %.3f ms%n", ms(percentile(latencies, 50)));
        System.out.printf("  p90  = %.3f ms%n", ms(percentile(latencies, 90)));
        System.out.printf("  p99  = %.3f ms%n", ms(percentile(latencies, 99)));
        System.out.printf("  min  = %.3f ms   max = %.3f ms   mean = %.3f ms%n",
                ms(latencies[0]), ms(latencies[latencies.length - 1]), ms(mean(latencies)));
    }

    private static long percentile(long[] sorted, int p) {
        int rank = (int) Math.ceil(p / 100.0 * sorted.length);
        return sorted[Math.min(sorted.length - 1, Math.max(0, rank - 1))];
    }

    private static double mean(long[] a) {
        long sum = 0;
        for (long v : a) {
            sum += v;
        }
        return (double) sum / a.length;
    }

    private static double ms(double ns) {
        return ns / 1e6;
    }

    private static void deleteRecursively(Path root) {
        if (!Files.exists(root)) {
            return;
        }
        try (Stream<Path> walk = Files.walk(root)) {
            walk.sorted(Comparator.reverseOrder()).forEach(p -> {
                try {
                    Files.deleteIfExists(p);
                } catch (IOException ignored) {
                    // best effort cleanup
                }
            });
        } catch (IOException ignored) {
            // best effort cleanup
        }
    }
}
