package com.fileindexer.server;

import com.fileindexer.index.FileIndexer;
import com.fileindexer.model.FileEvent;
import com.fileindexer.model.FileMetadata;
import com.fileindexer.query.QueryEngine;
import com.fileindexer.util.Json;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.LinkedBlockingQueue;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class QueryServerTest {

    private QueryServer server;
    private FileIndexer indexer;

    @BeforeEach
    void setUp() throws IOException {
        indexer = new FileIndexer(new LinkedBlockingQueue<FileEvent>(), 1, FileIndexer.DEFAULT_LARGE_FILE_THRESHOLD);
        indexer.put(FileMetadata.of("/docs/report.pdf", 5000, 3000, "c1", "pdf"));
        indexer.put(FileMetadata.of("/docs/notes.txt", 100, 1000, "c2", "txt"));
        indexer.put(FileMetadata.of("/docs/archive.pdf", 800, 5000, "c4", "pdf"));

        QueryEngine engine = new QueryEngine(indexer::snapshot);
        server = new QueryServer(0, new QueryRequestHandler(engine, indexer));
        server.start();
    }

    @AfterEach
    void tearDown() {
        if (server != null) {
            server.stop();
        }
    }

    private Map<String, Object> roundTrip(String json) throws IOException {
        try (Socket socket = new Socket("localhost", server.port())) {
            OutputStream out = socket.getOutputStream();
            out.write((json + "\n").getBytes(StandardCharsets.UTF_8));
            out.flush();
            BufferedReader reader = new BufferedReader(
                    new InputStreamReader(socket.getInputStream(), StandardCharsets.UTF_8));
            String line = reader.readLine();
            assertNotNull(line, "server returned no response");
            return Json.parseObject(line);
        }
    }

    @Test
    void pingReturnsPong() throws IOException {
        Map<String, Object> response = roundTrip("{\"action\":\"ping\"}");
        assertEquals("ok", response.get("status"));
        assertEquals(Boolean.TRUE, response.get("pong"));
    }

    @Test
    @SuppressWarnings("unchecked")
    void searchByGlobReturnsRankedResults() throws IOException {
        Map<String, Object> response = roundTrip("{\"action\":\"search\",\"name\":\"*.pdf\",\"rank\":\"size\"}");
        assertEquals("ok", response.get("status"));
        assertEquals(2L, response.get("count"));

        List<Object> results = (List<Object>) response.get("results");
        Map<String, Object> first = (Map<String, Object>) results.get(0);
        assertEquals("pdf", first.get("type"));
        assertTrue(first.get("path").toString().endsWith("report.pdf"));
    }

    @Test
    @SuppressWarnings("unchecked")
    void searchByTypeFilters() throws IOException {
        Map<String, Object> response = roundTrip("{\"action\":\"search\",\"type\":\"txt\"}");
        assertEquals(1L, response.get("count"));
        List<Object> results = (List<Object>) response.get("results");
        Map<String, Object> only = (Map<String, Object>) results.get(0);
        assertTrue(only.get("path").toString().endsWith("notes.txt"));
    }

    @Test
    @SuppressWarnings("unchecked")
    void statsReturnsCounters() throws IOException {
        Map<String, Object> response = roundTrip("{\"action\":\"stats\"}");
        assertEquals("ok", response.get("status"));
        Map<String, Object> stats = (Map<String, Object>) response.get("stats");
        assertEquals(3L, stats.get("indexedFileCount"));
    }

    @Test
    void malformedJsonReturnsError() throws IOException {
        Map<String, Object> response = roundTrip("{not valid json");
        assertEquals("error", response.get("status"));
        assertNotNull(response.get("message"));
    }

    @Test
    void unknownActionReturnsError() throws IOException {
        Map<String, Object> response = roundTrip("{\"action\":\"frobnicate\"}");
        assertEquals("error", response.get("status"));
    }

    @Test
    void multipleSequentialQueriesOnOneConnectionSucceed() throws IOException {
        try (Socket socket = new Socket("localhost", server.port())) {
            OutputStream out = socket.getOutputStream();
            BufferedReader reader = new BufferedReader(
                    new InputStreamReader(socket.getInputStream(), StandardCharsets.UTF_8));

            List<String> responses = new ArrayList<>();
            for (int i = 0; i < 3; i++) {
                out.write("{\"action\":\"ping\"}\n".getBytes(StandardCharsets.UTF_8));
                out.flush();
                responses.add(reader.readLine());
            }
            assertEquals(3, responses.size());
            for (String r : responses) {
                assertTrue(r.contains("\"pong\":true"));
            }
        }
    }
}
