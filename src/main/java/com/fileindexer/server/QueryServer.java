package com.fileindexer.server;

import com.fileindexer.util.Json;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.ByteBuffer;
import java.nio.channels.SelectionKey;
import java.nio.channels.Selector;
import java.nio.channels.ServerSocketChannel;
import java.nio.channels.SocketChannel;
import java.nio.charset.StandardCharsets;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.atomic.AtomicLong;
import java.util.logging.Level;
import java.util.logging.Logger;

/**
 * Non-blocking TCP query server (Java NIO).
 *
 * <p>A single selector thread accepts connections and performs all socket reads
 * and writes; it never blocks on a slow client or a slow query. Requests are
 * newline-delimited JSON: each complete line is dispatched to a handler thread
 * pool, which computes a response and enqueues it for the selector to write back
 * as a single newline-terminated JSON line. This cleanly separates I/O (selector)
 * from request processing (handler pool).
 */
public final class QueryServer implements AutoCloseable {

    private static final Logger LOG = Logger.getLogger(QueryServer.class.getName());

    private final int requestedPort;
    private final RequestHandler handler;
    private final ExecutorService handlerPool;

    private Selector selector;
    private ServerSocketChannel serverChannel;
    private Thread selectorThread;
    private volatile boolean running;
    private volatile int boundPort = -1;

    public QueryServer(int port, RequestHandler handler) {
        this(port, handler, Math.max(2, Runtime.getRuntime().availableProcessors()));
    }

    public QueryServer(int port, RequestHandler handler, int handlerThreads) {
        this.requestedPort = port;
        this.handler = handler;
        this.handlerPool = Executors.newFixedThreadPool(handlerThreads, named("query-handler"));
    }

    private static ThreadFactory named(String prefix) {
        AtomicLong counter = new AtomicLong();
        return r -> {
            Thread t = new Thread(r, prefix + "-" + counter.incrementAndGet());
            t.setDaemon(true);
            return t;
        };
    }

    /** Binds the listening socket and starts the selector loop on its own thread. */
    public void start() throws IOException {
        selector = Selector.open();
        serverChannel = ServerSocketChannel.open();
        serverChannel.configureBlocking(false);
        serverChannel.bind(new InetSocketAddress(requestedPort));
        serverChannel.register(selector, SelectionKey.OP_ACCEPT);
        boundPort = serverChannel.socket().getLocalPort();

        running = true;
        selectorThread = new Thread(this::eventLoop, "query-selector");
        selectorThread.setDaemon(true);
        selectorThread.start();
        LOG.info("QueryServer listening on port " + boundPort);
    }

    /** Actual bound port; useful when {@code port == 0} was requested (ephemeral). */
    public int port() {
        return boundPort;
    }

    private void eventLoop() {
        while (running) {
            try {
                selector.select(500);
            } catch (IOException e) {
                if (running) {
                    LOG.log(Level.WARNING, "Selector error", e);
                }
                continue;
            }
            if (!running) {
                break;
            }
            Iterator<SelectionKey> it = selector.selectedKeys().iterator();
            while (it.hasNext()) {
                SelectionKey key = it.next();
                it.remove();
                if (!key.isValid()) {
                    continue;
                }
                try {
                    if (key.isAcceptable()) {
                        accept();
                    } else if (key.isReadable()) {
                        read(key);
                    } else if (key.isWritable()) {
                        write(key);
                    }
                } catch (IOException e) {
                    LOG.log(Level.FINE, "Dropping connection after I/O error", e);
                    cancel(key);
                }
            }
        }
        cleanup();
    }

    private void accept() throws IOException {
        SocketChannel client = serverChannel.accept();
        if (client == null) {
            return;
        }
        client.configureBlocking(false);
        client.register(selector, SelectionKey.OP_READ, new Connection());
    }

    private void read(SelectionKey key) throws IOException {
        SocketChannel channel = (SocketChannel) key.channel();
        Connection conn = (Connection) key.attachment();
        ByteBuffer buffer = ByteBuffer.allocate(4096);
        int read = channel.read(buffer);
        if (read == -1) {
            cancel(key);
            return;
        }
        buffer.flip();
        conn.inbound.append(StandardCharsets.UTF_8.decode(buffer));

        int newline;
        while ((newline = indexOf(conn.inbound, '\n')) >= 0) {
            String line = conn.inbound.substring(0, newline).trim();
            conn.inbound.delete(0, newline + 1);
            if (!line.isEmpty()) {
                dispatch(key, conn, line);
            }
        }
    }

    private void dispatch(SelectionKey key, Connection conn, String line) {
        handlerPool.submit(() -> {
            String response = process(line);
            conn.outbound.add(ByteBuffer.wrap((response + "\n").getBytes(StandardCharsets.UTF_8)));
            // Ask the selector to write; interestOps may be touched from this worker
            // thread, so wake the selector to re-evaluate immediately.
            if (key.isValid()) {
                key.interestOps(SelectionKey.OP_READ | SelectionKey.OP_WRITE);
                selector.wakeup();
            }
        });
    }

    private String process(String line) {
        try {
            Map<String, Object> request = Json.parseObject(line);
            Map<String, Object> response = handler.handle(request);
            return Json.write(response);
        } catch (RuntimeException e) {
            Map<String, Object> error = new LinkedHashMap<>();
            error.put("status", "error");
            error.put("message", e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage());
            return Json.write(error);
        }
    }

    private void write(SelectionKey key) throws IOException {
        SocketChannel channel = (SocketChannel) key.channel();
        Connection conn = (Connection) key.attachment();
        ByteBuffer buffer;
        while ((buffer = conn.outbound.peek()) != null) {
            channel.write(buffer);
            if (buffer.hasRemaining()) {
                // Socket buffer full; keep OP_WRITE and resume later.
                return;
            }
            conn.outbound.poll();
        }
        // Nothing left to write: stop listening for writability.
        if (key.isValid()) {
            key.interestOps(SelectionKey.OP_READ);
        }
    }

    private void cancel(SelectionKey key) {
        key.cancel();
        try {
            key.channel().close();
        } catch (IOException ignored) {
            // best effort
        }
    }

    private static int indexOf(CharSequence cs, char c) {
        for (int i = 0; i < cs.length(); i++) {
            if (cs.charAt(i) == c) {
                return i;
            }
        }
        return -1;
    }

    /** Stops the server and releases the listening socket and handler pool. */
    public void stop() {
        running = false;
        if (selector != null) {
            selector.wakeup();
        }
        if (selectorThread != null) {
            try {
                selectorThread.join(2000);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        }
        handlerPool.shutdownNow();
    }

    private void cleanup() {
        try {
            if (serverChannel != null) {
                serverChannel.close();
            }
            if (selector != null) {
                selector.close();
            }
        } catch (IOException e) {
            LOG.log(Level.FINE, "Error during server cleanup", e);
        }
    }

    @Override
    public void close() {
        stop();
    }

    /** Per-connection state held as the selection key attachment. */
    private static final class Connection {
        final StringBuilder inbound = new StringBuilder();
        final ConcurrentLinkedQueue<ByteBuffer> outbound = new ConcurrentLinkedQueue<>();
    }
}
