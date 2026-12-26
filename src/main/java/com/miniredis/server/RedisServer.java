package com.miniredis.server;

import com.miniredis.cache.LRUCache;
import com.miniredis.web.WebDashboardServer;

import java.io.IOException;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.SocketException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Multi-threaded TCP server for Mini-Redis listening on port 6379 by default.
 * Accepts incoming client connections on the main acceptor thread, offloads
 * socket I/O handling to a fixed-size worker thread pool, and runs a periodic
 * ScheduledExecutorService sweeper to purge expired TTL keys.
 */
public class RedisServer {

    public static final int DEFAULT_PORT = 6379;
    public static final int DEFAULT_HTTP_PORT = 8080;
    public static final int DEFAULT_CACHE_CAPACITY = 100;
    private static final int DEFAULT_THREAD_POOL_SIZE = 16;
    private static final long TTL_SWEEP_INTERVAL_SECONDS = 2;

    private final int port;
    private final int httpPort;
    private final ExecutorService clientPool;
    private final ScheduledExecutorService ttlSweeper;
    private final LRUCache cache;
    private final WebDashboardServer webDashboard;
    private volatile boolean running;
    private volatile ServerSocket serverSocket;

    public RedisServer() {
        this(DEFAULT_PORT, DEFAULT_THREAD_POOL_SIZE, DEFAULT_CACHE_CAPACITY, DEFAULT_HTTP_PORT);
    }

    public RedisServer(int port, int threadPoolSize, int cacheCapacity) {
        this(port, threadPoolSize, cacheCapacity, DEFAULT_HTTP_PORT);
    }

    public RedisServer(int port, int threadPoolSize, int cacheCapacity, int httpPort) {
        if (port < 0 || port > 65535) {
            throw new IllegalArgumentException("Port must be between 0 and 65535");
        }
        if (httpPort < 0 || httpPort > 65535) {
            throw new IllegalArgumentException("HTTP port must be between 0 and 65535");
        }
        if (threadPoolSize < 1) {
            throw new IllegalArgumentException("Thread pool size must be at least 1");
        }
        this.port = port;
        this.httpPort = httpPort;
        this.clientPool = Executors.newFixedThreadPool(threadPoolSize, new WorkerThreadFactory());
        this.ttlSweeper = Executors.newSingleThreadScheduledExecutor(runnable -> {
            Thread thread = new Thread(runnable, "mini-redis-ttl-sweeper");
            thread.setDaemon(true);
            return thread;
        });
        this.cache = new LRUCache(cacheCapacity);
        this.webDashboard = httpPort > 0 ? new WebDashboardServer(httpPort, port, cache) : null;
    }

    /**
     * Binds the ServerSocket to the configured port, schedules the TTL sweeper,
     * starts the optional HTTP Web Dashboard, and enters the blocking accept loop.
     */
    public void start() throws IOException {
        serverSocket = new ServerSocket(port);
        running = true;

        if (webDashboard != null) {
            webDashboard.start();
            System.out.printf("[Mini-Redis] Web Dashboard available at http://localhost:%d%n", httpPort);
        }

        ttlSweeper.scheduleAtFixedRate(
                this::runTtlSweep,
                TTL_SWEEP_INTERVAL_SECONDS,
                TTL_SWEEP_INTERVAL_SECONDS,
                TimeUnit.SECONDS
        );

        System.out.printf(
                "[Mini-Redis] Server started on TCP port %d (worker threads: %d, cache capacity: %d, TTL sweep: %ds)%n",
                getPort(), DEFAULT_THREAD_POOL_SIZE, cache.getCapacity(), TTL_SWEEP_INTERVAL_SECONDS);

        while (running) {
            try {
                // Blocks until a client completes the TCP 3-way handshake
                Socket clientSocket = serverSocket.accept();
                // Disable Nagle's algorithm for low-latency request/response packets
                clientSocket.setTcpNoDelay(true);

                System.out.printf("[Mini-Redis] Accepted connection from %s%n",
                        clientSocket.getRemoteSocketAddress());

                // Offload blocking client I/O to the thread pool so the acceptor thread
                // immediately returns to accept() the next incoming connection.
                clientPool.execute(new ClientHandler(clientSocket, cache));
            } catch (SocketException e) {
                if (!running) {
                    // Expected when serverSocket.close() interrupts accept() during shutdown
                    break;
                }
                System.err.printf("[Mini-Redis] Socket error in accept loop: %s%n", e.getMessage());
            }
        }
    }

    /**
     * Gracefully stops the accept loop, closes the ServerSocket, and drains both
     * the worker pool and the TTL background sweeper.
     */
    public void stop() {
        running = false;
        if (serverSocket != null && !serverSocket.isClosed()) {
            try {
                serverSocket.close();
            } catch (IOException e) {
                System.err.printf("[Mini-Redis] Error closing ServerSocket: %s%n", e.getMessage());
            }
        }

        if (webDashboard != null) {
            webDashboard.stop();
        }
        shutdownExecutor(ttlSweeper);
        shutdownExecutor(clientPool);
        System.out.println("[Mini-Redis] Server stopped.");
    }

    /** Returns the bound TCP port, including the OS-assigned port when configured with 0. */
    public int getPort() {
        return serverSocket == null ? port : serverSocket.getLocalPort();
    }

    private void runTtlSweep() {
        try {
            int purged = cache.purgeExpiredKeys();
            if (purged > 0) {
                System.out.printf("[%s] Purged %d expired key(s)%n",
                        Thread.currentThread().getName(), purged);
            }
        } catch (Exception e) {
            // Catch all exceptions so ScheduledExecutorService does not suppress future runs
            System.err.printf("[%s] TTL sweep error: %s%n",
                    Thread.currentThread().getName(), e.getMessage());
        }
    }

    private void shutdownExecutor(ExecutorService executor) {
        executor.shutdown();
        try {
            if (!executor.awaitTermination(5, TimeUnit.SECONDS)) {
                executor.shutdownNow();
            }
        } catch (InterruptedException e) {
            executor.shutdownNow();
            Thread.currentThread().interrupt();
        }
    }

    public static void main(String[] args) {
        int port = DEFAULT_PORT;
        int capacity = DEFAULT_CACHE_CAPACITY;
        int httpPort = DEFAULT_HTTP_PORT;
        if (args.length > 0) {
            port = Integer.parseInt(args[0]);
        }
        if (args.length > 1) {
            capacity = Integer.parseInt(args[1]);
        }
        if (args.length > 2) {
            httpPort = Integer.parseInt(args[2]);
        }

        RedisServer server = new RedisServer(port, DEFAULT_THREAD_POOL_SIZE, capacity, httpPort);
        Runtime.getRuntime().addShutdownHook(new Thread(server::stop, "mini-redis-shutdown"));

        try {
            server.start();
        } catch (IOException e) {
            System.err.printf("[Mini-Redis] Failed to start server on port %d: %s%n", port, e.getMessage());
        }
    }

    /**
     * Names worker threads clearly for observability in thread dumps and logs.
     */
    private static final class WorkerThreadFactory implements ThreadFactory {
        private final AtomicInteger threadCounter = new AtomicInteger(1);

        @Override
        public Thread newThread(Runnable runnable) {
            Thread thread = new Thread(runnable, "mini-redis-worker-" + threadCounter.getAndIncrement());
            thread.setDaemon(false);
            return thread;
        }
    }
}
