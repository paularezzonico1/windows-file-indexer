package com.fileindexer.cli;

import com.fileindexer.util.Json;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.ConnectException;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.CountDownLatch;

/**
 * Command-line entry point.
 *
 * <pre>
 *   --watch &lt;dir&gt;     start the indexer daemon watching &lt;dir&gt;
 *   --query &lt;pattern&gt; run a one-shot query against a running daemon and exit
 *   --regex          treat the query pattern as a regex (default: glob)
 *   --type &lt;ext&gt;      filter by file type/extension
 *   --rank &lt;name&gt;     ranking strategy: size | recency | name
 *   --limit &lt;n&gt;       cap the number of results
 *   --host &lt;host&gt;     query host (default: localhost)
 *   --port &lt;n&gt;        server port (default: 9099)
 *   --db &lt;path&gt;       SQLite snapshot path (default: ./fileindex.db)
 * </pre>
 */
public final class Main {

    public static final int DEFAULT_PORT = 9099;
    public static final String DEFAULT_DB = "fileindex.db";

    private Main() {
    }

    public static void main(String[] args) throws Exception {
        ArgsParser parser = ArgsParser.parse(args);

        if (parser.has("help") || args.length == 0) {
            printUsage();
            return;
        }

        int port = parser.getInt("port", DEFAULT_PORT);

        if (parser.has("query")) {
            System.exit(runQuery(parser, port));
            return;
        }

        if (parser.has("watch")) {
            System.exit(runDaemon(parser, port));
            return;
        }

        printUsage();
    }

    private static int runDaemon(ArgsParser parser, int port) throws IOException {
        Path watchRoot = Paths.get(parser.get("watch")).toAbsolutePath().normalize();
        String dbPath = parser.get("db", DEFAULT_DB);

        if (!Files.isDirectory(watchRoot)) {
            System.err.println("error: --watch path is not an existing directory: " + watchRoot);
            return 2;
        }

        IndexerApplication app = new IndexerApplication(watchRoot, port, dbPath);
        app.start();

        CountDownLatch latch = new CountDownLatch(1);
        Runtime.getRuntime().addShutdownHook(new Thread(() -> {
            app.shutdown();
            latch.countDown();
        }, "shutdown-hook"));

        System.out.println("Indexer running. Watching " + watchRoot
                + " on port " + app.port() + ". Press Ctrl+C to stop.");
        try {
            latch.await();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
        return 0;
    }

    private static int runQuery(ArgsParser parser, int port) {
        String host = parser.get("host", "localhost");

        Map<String, Object> request = new LinkedHashMap<>();
        request.put("action", "search");
        request.put("name", parser.get("query"));
        if (parser.getBool("regex")) {
            request.put("regex", Boolean.TRUE);
        }
        if (parser.has("type")) {
            request.put("type", parser.get("type"));
        }
        if (parser.has("rank")) {
            request.put("rank", parser.get("rank"));
        }
        if (parser.has("limit")) {
            request.put("limit", (long) parser.getInt("limit", 0));
        }

        try {
            System.out.println(sendRequest(host, port, Json.write(request)));
            return 0;
        } catch (ConnectException e) {
            System.err.println("error: could not connect to indexer at " + host + ":" + port
                    + " — is the daemon running? Start it with --watch <dir>.");
            return 1;
        } catch (IOException e) {
            System.err.println("error: query failed: " + e.getMessage());
            return 1;
        }
    }

    /** Opens a socket, sends one newline-delimited JSON request, returns the reply line. */
    static String sendRequest(String host, int port, String jsonRequest) throws IOException {
        try (Socket socket = new Socket(host, port)) {
            OutputStream out = socket.getOutputStream();
            out.write((jsonRequest + "\n").getBytes(StandardCharsets.UTF_8));
            out.flush();
            BufferedReader reader = new BufferedReader(
                    new InputStreamReader(socket.getInputStream(), StandardCharsets.UTF_8));
            String line = reader.readLine();
            return line == null ? "" : line;
        }
    }

    private static void printUsage() {
        System.out.println("Windows File Indexer\n"
                + "\nUsage:\n"
                + "  Start daemon:  --watch <dir> [--port <n>] [--db <path>]\n"
                + "  Run a query:   --query <pattern> [--regex] [--type <ext>] [--rank size|recency|name]\n"
                + "                 [--limit <n>] [--host <host>] [--port <n>]\n"
                + "\nExamples:\n"
                + "  java -jar windows-file-indexer.jar --watch C:\\Users\\me\\Documents --port 9099\n"
                + "  java -jar windows-file-indexer.jar --query \"*.pdf\" --rank size --limit 10\n");
    }
}
