# Mini-Redis (Core Java In-Memory Key-Value Store)

A multi-threaded, in-memory key-value store built from scratch in **pure Core Java 17** (no Spring Boot or external runtime libraries) using raw TCP sockets, an `ExecutorService` thread pool, a custom `O(1)` LRU cache engine, and `ReentrantReadWriteLock` concurrency control.

---

## Project Structure

```text
.
├── pom.xml
├── README.md
├── run.bat
└── src
    └── main
        └── java
            └── com
                └── miniredis
                    ├── cache
                    │   ├── DoublyLinkedList.java
                    │   ├── LRUCache.java
                    │   └── Node.java
                    ├── client
                    │   └── RedisClient.java
                    ├── server
                    │   ├── ClientHandler.java
                    │   ├── CommandProcessor.java
                    │   └── RedisServer.java
                    └── web
                        └── WebDashboardServer.java
```

---

## Build Configuration (`pom.xml`)

- **Group / Artifact:** `com.miniredis:mini-redis:1.0.0-SNAPSHOT` (`jar` packaging)
- **Java Version:** Java 17 (`maven.compiler.source` and `maven.compiler.target` set to `17`)
- **Encoding:** `UTF-8`
- **Plugins:** `maven-compiler-plugin` (`3.13.0`)
- **Dependencies:** None (100% Core Java standard library)

---

## What Has Been Built (Phases 1–4)

### Phase 1: TCP Server & Client Foundation

#### 1. `RedisServer` (`src/main/java/com/miniredis/server/RedisServer.java`)
- **Defaults:**
  - `DEFAULT_PORT = 6379` (TCP)
  - `DEFAULT_HTTP_PORT = 8080` (Web Dashboard)
  - `DEFAULT_CACHE_CAPACITY = 100`
  - `DEFAULT_THREAD_POOL_SIZE = 16`
- **Constructors & Validation:**
  - `RedisServer()` uses default port `6379`, `16` worker threads, and cache capacity `100`.
  - `RedisServer(int port, int threadPoolSize, int cacheCapacity)` validates `port` (`1..65535`) and `threadPoolSize >= 1`.
  - CLI entrypoint `main(String[] args)` accepts optional `[port] [capacity]` arguments.
- **Connection Accept Loop (`start()`):**
  - Opens a `ServerSocket` on the configured port.
  - Blocks in `serverSocket.accept()` on the main acceptor thread until a client completes the TCP 3-way handshake.
  - Calls `clientSocket.setTcpNoDelay(true)` to disable Nagle's algorithm so small command/response packets are sent immediately without buffering delays.
  - Immediately delegates each accepted `Socket` to `clientPool.execute(new ClientHandler(clientSocket, cache))`, keeping the acceptor thread free to accept the next incoming connection.
- **Worker Thread Pool:**
  - Backed by `Executors.newFixedThreadPool(threadPoolSize, new WorkerThreadFactory())`.
  - `WorkerThreadFactory` names threads `mini-redis-worker-1`, `mini-redis-worker-2`, etc. (non-daemon) for clean diagnostics in logs and thread dumps.
- **Graceful Shutdown (`stop()`):**
  - Registered via `Runtime.getRuntime().addShutdownHook(...)` on thread `mini-redis-shutdown`.
  - Sets `running = false`, closes `ServerSocket` (breaking `accept()` cleanly), and drains both `ttlSweeper` and `clientPool` via `shutdown()`, `awaitTermination(5, TimeUnit.SECONDS)`, and `shutdownNow()` fallback.

#### 2. `RedisClient` (`src/main/java/com/miniredis/client/RedisClient.java`)
- Implements `AutoCloseable` around a TCP `Socket` with `setTcpNoDelay(true)` and UTF-8 `BufferedReader` / auto-flushing `PrintWriter`.
- `sendCommand(String command)` writes a newline-delimited command and blocks for a one-line server response (throwing `IOException` if the server closes unexpectedly).
- `main(String[] args)` accepts optional `[host] [port]` (defaulting to `localhost:6379`), runs an initial `PING` check, and opens an interactive `mini-redis> ` prompt until `QUIT` or EOF.

---

### Phase 2: Custom `O(1)` LRU Cache Engine

#### 1. `Node` (`src/main/java/com/miniredis/cache/Node.java`)
- Doubly-linked node storing:
  - `String key`
  - `String value`
  - `Node prev`
  - `Node next`
- Storing `key` inside `Node` is essential so that when the LRU tail node is evicted, the cache can remove `evicted.key` from the `HashMap` in `O(1)` time without scanning.

#### 2. `DoublyLinkedList` (`src/main/java/com/miniredis/cache/DoublyLinkedList.java`)
- Custom implementation (does **not** use `java.util.LinkedList` or `LinkedHashMap`).
- Uses permanent sentinel `head` and `tail` dummy nodes (`head <-> ... <-> tail`) to eliminate null/boundary special cases.
  - `head.next` is always the **Most Recently Used (MRU)** item.
  - `tail.prev` is always the **Least Recently Used (LRU)** item.
- **Methods:**
  - `addFirst(Node node)` — Inserts `node` right after `head` in `O(1)`.
  - `removeNode(Node node)` — Unlinks any given `Node` directly via `node.prev` and `node.next` in `O(1)` (ignoring `null`, `head`, or `tail`) and clears `node.prev` / `node.next` to aid GC.
  - `removeLast()` — Evicts and returns `tail.prev` in `O(1)` (or `null` if empty).
  - `isEmpty()` — Checks `head.next == tail`.

#### 3. `LRUCache` (`src/main/java/com/miniredis/cache/LRUCache.java`)
- Validates `capacity > 0` in the constructor.
- Combines:
  - `Map<String, Node> cache = new HashMap<>(capacity)` for `O(1)` average key-to-node lookup.
  - `DoublyLinkedList usageOrder` for `O(1)` recency promotion and tail eviction.
- **Why `O(1)` works:**
  - `get(key)` hashes `key` in `HashMap` (`O(1)`), unlinks `node` using its direct reference (`O(1)`), and inserts it at `head.next` (`O(1)`).
  - `put(key, value)` either updates an existing `Node` and promotes it (`O(1)`), or if `cache.size() >= capacity`, calls `usageOrder.removeLast()` (`O(1)`), deletes `evicted.key` from `cache` (`O(1)`), and inserts the new `Node` at the front (`O(1)`).
  - `del(key)` removes the entry from `cache` (`O(1)`) and unlinks the returned `Node` from `usageOrder` (`O(1)`).

---

### Phase 3: Quote-Aware Command Parser & Concurrency Safety

#### 1. Thread Safety in `LRUCache` (`ReentrantReadWriteLock`)
- Uses `ReentrantReadWriteLock` (`readLock` and `writeLock`):
  - **`get(String key)`** acquires `readLock`, allowing multiple reader threads to look up keys concurrently.
    - Because a cache hit in an LRU cache mutates `usageOrder` (`moveToFront(node)`), the brief 4-pointer relink is guarded by `synchronized (usageOrder)`.
    - Lock ordering is strictly `rwLock -> usageOrder`, preventing deadlocks and avoiding illegal `readLock -> writeLock` upgrades while protecting linked-list pointers when two `GET` hits occur simultaneously.
  - **`put(String key, String value)`** acquires the exclusive `writeLock` to update/insert/evict atomically.
  - **`del(String key)`** acquires the exclusive `writeLock`, removes the key from `cache`, and unlinks its `Node` from `usageOrder`.
  - **`size()`** acquires `readLock` before returning `cache.size()`.
- **How `GET` vs `SET` races are prevented:**
  - If Thread B holds `writeLock` during `SET` (`put`), Thread A calling `GET` blocks on `readLock.lock()` until Thread B finishes mutating both `HashMap` and `DoublyLinkedList` and calls `writeLock.unlock()`, ensuring mutual exclusion and happens-before memory visibility.

#### 2. Command Parser & Error Handling (`src/main/java/com/miniredis/server/ClientHandler.java`)
- **`tokenize(String input)`:**
  - Splits whitespace-separated tokens while preserving spaces inside single (`'...'`) or double (`"..."`) quotes (e.g., `SET name "Kota Sandeep"` -> `["SET", "name", "Kota Sandeep"]`).
  - Supports escaped quotes/backslashes inside quoted strings (`\"`, `\\`) and empty quoted strings (`""`).
  - Throws `IllegalArgumentException("unterminated quote")` on unclosed quotes.
- **Supported Commands (`executeCommand`):**
  - `PING` (1 token) -> `+PONG`
  - `QUIT` (1 token) -> `+OK` and closes the client socket cleanly
  - `SET key value` (3 tokens) -> stores/updates key in `LRUCache`, returns `+OK`
  - `GET key` (2 tokens) -> returns cached value or `(nil)` if missing or expired
  - `DEL key` (2 tokens) -> returns `:1` if removed or `:0` if key did not exist
  - `EXPIRE key seconds` (3 tokens) -> sets a TTL on an existing key (`:1` if updated, `:0` if missing/expired)
  - `SETEX key seconds value` (4 tokens) -> atomically sets key, value, and TTL in seconds (`+OK`)
- **Graceful Error Handling:**
  - Wrong argument counts, unterminated quotes, unknown commands, or `RuntimeException`s return `-ERR ...` messages directly to the client without crashing the worker thread or dropping the connection.

---

## How to Build and Run

### Quick Start (1 Command on Windows)
Compiles the project, starts the TCP server (`6379`) + Web Dashboard (`8080`), and opens `http://localhost:8080` in your browser:
```powershell
.\run.bat
```
*(Optional: run `.\run.bat client` in a second terminal to open the interactive CLI client, or pass custom arguments `.\run.bat [tcpPort] [capacity] [httpPort]`.)*

### Manual Maven / Java Commands

#### 1. Compile with Maven
```bash
mvn compile
```

#### 2. Start the Server
Default (`tcpPort = 6379`, `capacity = 100`, `httpPort = 8080`):
```bash
java -cp target/classes com.miniredis.server.RedisServer
```

Custom port and capacity (e.g., TCP port `6379`, capacity `3`, HTTP port `8080` for testing LRU eviction):
```bash
java -cp target/classes com.miniredis.server.RedisServer 6379 3 8080
```

#### 3. Start One or More CLI Clients (Optional)
```bash
java -cp target/classes com.miniredis.client.RedisClient
```
*(Or open **`http://localhost:8080`** in any browser to use the interactive Web Dashboard.)*

### 4. Example Session
```text
mini-redis> PING
+PONG
mini-redis> SET name "Kota Sandeep"
+OK
mini-redis> GET name
Kota Sandeep
mini-redis> DEL name
:1
mini-redis> GET name
(nil)
mini-redis> SETEX session 5 "token-abc"
+OK
mini-redis> GET session
token-abc
mini-redis> GET
-ERR syntax error: wrong number of arguments for 'GET' (usage: GET key)
mini-redis> QUIT
+OK
```

---

### Phase 4: Hybrid TTL Expiration & Background Sweeper

- **Monotonic Expiration Tracking (`LRUCache.expirations`):**
  - Tracks per-key deadlines using `System.nanoTime() + TimeUnit.SECONDS.toNanos(ttlSeconds)` so expiration is immune to OS wall-clock jumps.
  - `put(key, value)` clears any existing TTL (matching Redis `SET`), while `del(key)` and LRU tail eviction clean up `expirations` in sync.
- **Lazy Expiration on `GET`:**
  - `get(key)` checks expiration under `readLock`. If expired, it releases `readLock` (preventing illegal lock-upgrade deadlocks), acquires `writeLock`, and double-checks expiration before deleting the node—eliminating TOCTOU races if another thread refreshed the key in between.
- **Active Background Sweeper (`RedisServer.ttlSweeper`):**
  - `ScheduledExecutorService` (`Executors.newSingleThreadScheduledExecutor` on thread `mini-redis-ttl-sweeper`) runs `purgeExpiredKeys()` every `2` seconds via `scheduleAtFixedRate`.
  - `purgeExpiredKeys()` scans `expirations` under `readLock` first so readers are never blocked when nothing is expired, then acquires `writeLock` only when expired keys need removal, wrapped in `try/catch` so unexpected exceptions cannot halt scheduled runs.

---

### Core Java Web Dashboard (`http://localhost:8080`)

- **`WebDashboardServer` (`src/main/java/com/miniredis/web/WebDashboardServer.java`):**
  - Uses the JDK's built-in `com.sun.net.httpserver.HttpServer` (zero external dependencies) to serve an interactive console and live LRU/TTL inspector at `http://localhost:8080`.
  - Shares `CommandProcessor` with `ClientHandler` so commands run via the browser (`POST /api/command`) and TCP clients (`localhost:6379`) mutate the exact same `LRUCache`.
  - Polls `GET /api/state` every second to show live hits, misses, LRU evictions, TTL purges, and entries ordered from `MRU` -> `LRU`.
