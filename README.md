# Mini-Redis

Mini-Redis is a Java 17 in-memory key-value server that provides Redis-style commands over TCP with bounded LRU storage and TTL expiration.

## Problem Statement

Provide a small, Core Java key-value service that accepts concurrent TCP clients, bounds in-memory storage with LRU eviction, expires keys with TTLs, and exposes an HTTP dashboard for viewing and issuing commands.

## Architecture

```text
TCP clients ──> ServerSocket ──> 16-thread ExecutorService ──> ClientHandler ──┐
                                                                             ├─> CommandProcessor ──> LRUCache
HTTP browser ──> JDK HttpServer (WebDashboardServer) ────────────────────────┘
TTL sweeper ─────────────────────────────────────────────────────────────────> LRUCache
```

- `RedisServer` accepts TCP connections with `ServerSocket` and dispatches client handlers to a fixed 16-thread `ExecutorService`.
- `CommandProcessor` handles commands from TCP and the dashboard against the shared cache.
- `LRUCache` uses a `HashMap` and a sentinel-based doubly linked list for O(1) lookup, recency promotion, and tail eviction.
- `ReentrantReadWriteLock` protects cache state. Concurrent `GET` calls share the read lock; list promotions are synchronized.
- A scheduled TTL sweeper purges expired keys every 2 seconds. TTL deadlines use monotonic `System.nanoTime()` values, with lazy expiration on reads as well.
- `WebDashboardServer` uses the JDK `HttpServer`, serves inline HTML, CSS, and JavaScript, and provides `/api/state` for cache metrics and entries.

## Guarantees & Engineering Decisions

- Cache capacity is bounded; inserting beyond capacity evicts the least recently used entry.
- The map and sentinel doubly linked list support average O(1) lookup, promotion, and eviction.
- Cache state is guarded by `ReentrantReadWriteLock`; linked-list promotions are synchronized to keep concurrent `GET` hits from corrupting list links.
- TTL expiration uses monotonic deadlines, lazy checks on reads, and periodic background purging.
- Command errors return `-ERR` responses; malformed commands do not terminate the client worker.
- Shutdown closes the listening socket and waits up to 5 seconds for worker and sweeper executors before forcing shutdown.
- The dashboard and TCP server share one command processor and cache.

## Verified Tests & Measured Results

The test source tree contains exactly 7 JUnit `@Test` methods. `mvn -s .mvn/settings.xml clean test` passed: 7 tests, 0 failures, 0 errors, and 0 skipped. `mvn -s .mvn/settings.xml clean package` also passed. Coverage includes LRU eviction and promotion, updates, concurrent cache access, TTL expiration, TCP commands, and dashboard HTTP responses.

Benchmark command: `java -cp target/classes com.miniredis.benchmark.BenchmarkRunner`. TCP measurements use 16 clients. Benchmark output:

```text
direct_reads.operations=13578494, elapsed_ms=1000, ops_per_sec=13577573.44, errors=0
tcp_reads.operations=119407, elapsed_ms=2022, ops_per_sec=59036.95, errors=0 (16 clients)
tcp_mixed_set_get.operations=93844, elapsed_ms=1316, ops_per_sec=71262.02, errors=0 (16 clients)
```

## How to Run

Run tests and compile:

```bash
mvn clean test
mvn compile
mvn -s .mvn/settings.xml clean package
```

Start the server with default TCP port `6379`, cache capacity `100`, and dashboard port `8080`:

```bash
java -cp target/classes com.miniredis.server.RedisServer
```

Open the dashboard at `http://localhost:8080`. In another terminal, start the interactive client (it connects to TCP port `6379` by default):

```bash
java -cp target/classes com.miniredis.client.RedisClient
```

Run the benchmark:

```bash
java -cp target/classes com.miniredis.benchmark.BenchmarkRunner
```

## Tech Stack

- Java 17 and JDK standard library
- Maven, JUnit 5, and Maven Surefire
- TCP sockets and `ExecutorService`
- `HashMap`, sentinel-based doubly linked list, and `ReentrantReadWriteLock`
- JDK `HttpServer` with inline dashboard assets
- No external runtime dependencies
