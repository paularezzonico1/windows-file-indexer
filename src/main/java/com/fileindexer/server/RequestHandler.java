package com.fileindexer.server;

import java.util.Map;

/**
 * Handles one decoded JSON request and produces a JSON-serializable response map.
 *
 * <p>Implementations run on the server's handler thread pool, never on the NIO
 * selector thread, so they may perform potentially slow work (querying the index)
 * without stalling I/O for other connections.
 */
@FunctionalInterface
public interface RequestHandler {

    /**
     * @param request the parsed request object
     * @return a response object to serialize back to the client (one JSON line)
     */
    Map<String, Object> handle(Map<String, Object> request);
}
