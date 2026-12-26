# Mini-Redis

Mini-Redis is a Java 17 in-memory key-value server that provides Redis-style commands over TCP with bounded LRU storage and TTL expiration.

## Architecture

```text
TCP clients ──> ServerSocket ──> 16-worker pool ──> ClientHandler ─┐
                                                                  ├─> CommandProcessor ─> LRUCache
HTTP browser ──> JDK HttpServer ──────────────────────────────────┘       │
                                          TTL sweeper ────────────────────┘
```

The dashboard serves inline HTML, CSS, and JavaScript. TCP and HTTP commands share the same processor and cache; `/api/state` exposes cache metrics and entries.

## Guarantees & Engineering Decisions

- A `HashMap` and custom doubly linked list provide average O(1) lookup, recency promotion, and tail eviction.
- `ReentrantReadWriteLock` protects cache state; concurrent `GET` calls share the read lock, with linked-list promotions synchronized.
- TTL uses monotonic `System.nanoTime()` deadlines, lazy expiry on reads, and periodic background purging.
- Command errors return `-ERR` responses; malformed commands do not terminate the client worker.
- Shutdown closes the listening socket and waits up to 5 seconds for worker and sweeper executors before forcing shutdown.

## Measured Results / Tests

`mvn -s .mvn/settings.xml clean test` and `mvn -s .mvn/settings.xml clean package` succeeded. JUnit reported 7 tests, 0 failures, 0 errors, and 0 skipped. Tests cover LRU eviction and promotion, updates, concurrent cache access, TTL expiration, TCP commands, and dashboard HTTP responses.

Benchmark command: `java -cp target/classes com.miniredis.benchmark.BenchmarkRunner`.
Each measurement runs for approximately one second; TCP measurements use 16 concurrent client threads. Exact stdout:

```text
direct_reads.operations=13366497
direct_reads.elapsed_ms=1000
direct_reads.ops_per_sec=13365376.98
direct_reads.errors=0
tcp_reads_16_clients.operations=72274
tcp_reads_16_clients.elapsed_ms=1069
tcp_reads_16_clients.ops_per_sec=67607.97
tcp_reads_16_clients.errors=0
tcp_mixed_set_get_16_clients.operations=71468
tcp_mixed_set_get_16_clients.elapsed_ms=1005
tcp_mixed_set_get_16_clients.ops_per_sec=71068.98
tcp_mixed_set_get_16_clients.errors=0
```

## How to Run

Compile:

```bash
mvn -s .mvn/settings.xml compile
```

Start the server with the default TCP port `6379`, cache capacity `100`, and dashboard port `8080`:

```bash
java -cp target/classes com.miniredis.server.RedisServer
```

Open the dashboard at `http://localhost:8080`. Start the interactive client in another terminal:

```bash
java -cp target/classes com.miniredis.client.RedisClient
```

Run tests, package, or benchmark:

```bash
mvn -s .mvn/settings.xml clean test
mvn -s .mvn/settings.xml clean package
java -cp target/classes com.miniredis.benchmark.BenchmarkRunner
```

## Tech Stack

- Java 17 and JDK standard library
- Maven, JUnit 5, and Maven Surefire
- TCP sockets and `ExecutorService`
- `HashMap`, custom doubly linked list, and `ReentrantReadWriteLock`
- JDK `HttpServer` with inline dashboard assets
- No external runtime dependencies
