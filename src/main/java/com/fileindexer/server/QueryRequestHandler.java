package com.fileindexer.server;

import com.fileindexer.index.FileIndexer;
import com.fileindexer.query.QueryEngine;
import com.fileindexer.query.SearchQuery;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Default {@link RequestHandler} implementing the wire protocol.
 *
 * <p>Supported {@code action}s:
 * <ul>
 *   <li>{@code "ping"} → {@code {"status":"ok","pong":true}}</li>
 *   <li>{@code "stats"} → indexer counters</li>
 *   <li>{@code "search"} (default) → ranked results for the supplied criteria</li>
 * </ul>
 * Any failure is reported as {@code {"status":"error","message":...}}.
 */
public final class QueryRequestHandler implements RequestHandler {

    private final QueryEngine engine;
    private final FileIndexer indexer;

    public QueryRequestHandler(QueryEngine engine, FileIndexer indexer) {
        this.engine = engine;
        this.indexer = indexer;
    }

    @Override
    public Map<String, Object> handle(Map<String, Object> request) {
        String action = request.get("action") == null ? "search" : request.get("action").toString();
        switch (action) {
            case "ping":
                return ok(map("pong", Boolean.TRUE));
            case "stats":
                return ok(map("stats", indexer.stats().toMap()));
            case "search":
                return search(request);
            default:
                return error("Unknown action: " + action);
        }
    }

    private Map<String, Object> search(Map<String, Object> request) {
        SearchQuery query = SearchQuery.fromMap(request);
        List<Object> results = QueryEngine.toResultList(engine.search(query));
        Map<String, Object> response = new LinkedHashMap<>();
        response.put("status", "ok");
        response.put("count", results.size());
        response.put("results", results);
        return response;
    }

    private static Map<String, Object> ok(Map<String, Object> extra) {
        Map<String, Object> response = new LinkedHashMap<>();
        response.put("status", "ok");
        response.putAll(extra);
        return response;
    }

    private static Map<String, Object> error(String message) {
        Map<String, Object> response = new LinkedHashMap<>();
        response.put("status", "error");
        response.put("message", message);
        return response;
    }

    private static Map<String, Object> map(String key, Object value) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put(key, value);
        return m;
    }
}
