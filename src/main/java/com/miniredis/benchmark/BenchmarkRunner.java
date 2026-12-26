package com.miniredis.benchmark;

import com.miniredis.cache.LRUCache;
import com.miniredis.server.RedisServer;

import java.io.BufferedReader;
import java.io.OutputStream;
import java.io.PrintStream;
import java.io.InputStreamReader;
import java.io.PrintWriter;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;

/** Small fixed-duration throughput probe for the in-memory cache and TCP server. */
public final class BenchmarkRunner {
    private static final int CLIENTS = 16;
    private static final int WARM_KEYS = 1_024;
    private static final long DURATION_NANOS = TimeUnit.SECONDS.toNanos(1);

    private BenchmarkRunner() {}

    public static void main(String[] args) throws Exception {
        LRUCache cache = new LRUCache(WARM_KEYS);
        for (int i = 0; i < WARM_KEYS; i++) cache.put("key" + i, "value" + i);
        long directStart = System.nanoTime();
        long directOps = 0;
        while (System.nanoTime() - directStart < DURATION_NANOS) {
            cache.get("key" + (directOps % WARM_KEYS));
            directOps++;
        }
        long directElapsed = System.nanoTime() - directStart;
        Measurement direct = new Measurement(directOps, directElapsed, 0);

        RedisServer server = new RedisServer(0, CLIENTS, 2_048, 0);
        PrintStream originalOut = System.out;
        Measurement tcpReads;
        Measurement tcpMixed;
        System.setOut(new PrintStream(OutputStream.nullOutputStream()));
        Thread serverThread = new Thread(() -> {
            try { server.start(); }
            catch (Exception e) { if (!Thread.currentThread().isInterrupted()) e.printStackTrace(System.err); }
        }, "benchmark-redis-server");
        serverThread.setDaemon(true);
        serverThread.start();
        try {
            waitUntilBound(server);
            tcpReads = runTcpMeasurement(server.getPort(), false);
            tcpMixed = runTcpMeasurement(server.getPort(), true);
        } finally {
            server.stop();
            serverThread.join(2_000);
            System.setOut(originalOut);
        }
        printResult("direct_reads", direct.operations(), direct.elapsedNanos(), direct.errors());
        printResult("tcp_reads_16_clients", tcpReads.operations(), tcpReads.elapsedNanos(), tcpReads.errors());
        printResult("tcp_mixed_set_get_16_clients", tcpMixed.operations(), tcpMixed.elapsedNanos(), tcpMixed.errors());
    }

    private static Measurement runTcpMeasurement(int port, boolean mixed) throws Exception {
        ExecutorService pool = Executors.newFixedThreadPool(CLIENTS);
        CountDownLatch ready = new CountDownLatch(CLIENTS);
        CountDownLatch start = new CountDownLatch(1);
        AtomicLong operations = new AtomicLong();
        AtomicLong errors = new AtomicLong();
        List<java.util.concurrent.Future<?>> tasks = new ArrayList<>();
        for (int client = 0; client < CLIENTS; client++) {
            tasks.add(pool.submit(() -> {
                try (Socket socket = new Socket("127.0.0.1", port);
                     BufferedReader in = new BufferedReader(new InputStreamReader(socket.getInputStream(), StandardCharsets.UTF_8));
                     PrintWriter out = new PrintWriter(socket.getOutputStream(), true, StandardCharsets.UTF_8)) {
                    socket.setTcpNoDelay(true);
                    ready.countDown();
                    start.await();
                    long local = 0;
                    long deadline = System.nanoTime() + DURATION_NANOS;
                    while (System.nanoTime() < deadline) {
                        if (mixed) {
                            if (!"+OK".equals(request(out, in, "SET bench value"))) { errors.incrementAndGet(); continue; }
                            local++;
                            if (!"value".equals(request(out, in, "GET bench"))) { errors.incrementAndGet(); continue; }
                            local++;
                        } else {
                            if ("value".equals(request(out, in, "GET bench"))) local++;
                            else errors.incrementAndGet();
                        }
                    }
                    operations.addAndGet(local);
                } catch (Exception e) {
                    errors.incrementAndGet();
                }
                return null;
            }));
        }
        try (Socket setup = new Socket("127.0.0.1", port);
             BufferedReader in = new BufferedReader(new InputStreamReader(setup.getInputStream(), StandardCharsets.UTF_8));
             PrintWriter out = new PrintWriter(setup.getOutputStream(), true, StandardCharsets.UTF_8)) {
            request(out, in, "SET bench value");
        }
        if (!ready.await(10, TimeUnit.SECONDS)) throw new IllegalStateException("clients did not become ready");
        long started = System.nanoTime();
        start.countDown();
        for (var task : tasks) task.get(15, TimeUnit.SECONDS);
        long elapsed = System.nanoTime() - started;
        pool.shutdownNow();
        return new Measurement(operations.get(), elapsed, errors.get());
    }

    private static String request(PrintWriter out, BufferedReader in, String command) throws Exception {
        out.println(command);
        String response = in.readLine();
        if (response == null) throw new IllegalStateException("server closed connection");
        return response;
    }

    private static void waitUntilBound(RedisServer server) throws InterruptedException {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
        while (server.getPort() == 0 && System.nanoTime() < deadline) Thread.sleep(5);
        if (server.getPort() == 0) throw new IllegalStateException("server did not bind");
    }

    private static void printResult(String name, long operations, long elapsedNanos, long errors) {
        long elapsedMs = TimeUnit.NANOSECONDS.toMillis(elapsedNanos);
        double perSecond = operations * 1_000_000_000.0 / elapsedNanos;
        System.out.printf("%s.operations=%d%n", name, operations);
        System.out.printf("%s.elapsed_ms=%d%n", name, elapsedMs);
        System.out.printf("%s.ops_per_sec=%.2f%n", name, perSecond);
        System.out.printf("%s.errors=%d%n", name, errors);
    }

    private record Measurement(long operations, long elapsedNanos, long errors) {}
}
