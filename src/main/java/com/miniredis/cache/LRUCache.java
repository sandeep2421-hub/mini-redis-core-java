package com.miniredis.cache;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.locks.Lock;
import java.util.concurrent.locks.ReentrantReadWriteLock;

/**
 * Thread-safe in-memory Least Recently Used (LRU) Cache with O(1) get, put, del,
 * and hybrid lazy + active TTL expiration.
 * Combines a HashMap for O(1) key-to-node lookup, a custom DoublyLinkedList
 * for O(1) recency tracking and tail eviction, and a monotonic nanoTime TTL map,
 * all guarded by a ReentrantReadWriteLock.
 */
public class LRUCache {

    private final int capacity;
    private final Map<String, Node> cache;
    private final Map<String, Long> expirations;
    private final DoublyLinkedList usageOrder;
    private final ReentrantReadWriteLock rwLock;
    private final Lock readLock;
    private final Lock writeLock;
    private final AtomicLong hits = new AtomicLong(0);
    private final AtomicLong misses = new AtomicLong(0);
    private final AtomicLong evictions = new AtomicLong(0);
    private final AtomicLong expiredPurged = new AtomicLong(0);

    public record EntrySnapshot(String key, String value, Long ttlSecondsRemaining) {}

    public record CacheSnapshot(
            int capacity,
            int size,
            long hits,
            long misses,
            long evictions,
            long expiredPurged,
            List<EntrySnapshot> entries
    ) {}

    public LRUCache(int capacity) {
        if (capacity <= 0) {
            throw new IllegalArgumentException("Cache capacity must be greater than 0");
        }
        this.capacity = capacity;
        this.cache = new HashMap<>(capacity);
        this.expirations = new HashMap<>();
        this.usageOrder = new DoublyLinkedList();
        this.rwLock = new ReentrantReadWriteLock();
        this.readLock = rwLock.readLock();
        this.writeLock = rwLock.writeLock();
    }

    /**
     * Retrieves the value for the given key in O(1) time and promotes the entry
     * to Most Recently Used (front of the list).
     * Performs lazy expiration: if the key has passed its TTL, it is deleted and
     * null is returned. Because ReentrantReadWriteLock forbids upgrading readLock
     * to writeLock, lazy deletion releases readLock and re-checks under writeLock.
     *
     * @return the cached value, or null if the key is missing or expired
     */
    public String get(String key) {
        if (key == null) {
            misses.incrementAndGet();
            return null;
        }

        boolean needsLazyEvict = false;
        readLock.lock();
        try {
            Node node = cache.get(key);
            if (node == null) {
                misses.incrementAndGet();
                return null;
            }
            Long expiresAt = expirations.get(key);
            if (expiresAt != null && isExpired(expiresAt)) {
                needsLazyEvict = true;
            } else {
                // Multiple threads may hold readLock simultaneously; guard only the
                // 4-pointer list update so concurrent GET hits cannot corrupt prev/next links.
                synchronized (usageOrder) {
                    moveToFront(node);
                    hits.incrementAndGet();
                    return node.value;
                }
            }
        } finally {
            readLock.unlock();
        }

        if (needsLazyEvict) {
            writeLock.lock();
            try {
                Node node = cache.get(key);
                if (node == null) {
                    misses.incrementAndGet();
                    return null;
                }
                Long expiresAt = expirations.get(key);
                if (expiresAt != null && isExpired(expiresAt)) {
                    removeEntry(key, node);
                    expiredPurged.incrementAndGet();
                    misses.incrementAndGet();
                    return null;
                }
                // Another writer refreshed the key between readLock.unlock() and writeLock.lock()
                moveToFront(node);
                hits.incrementAndGet();
                return node.value;
            } finally {
                writeLock.unlock();
            }
        }

        misses.incrementAndGet();
        return null;
    }

    /**
     * Inserts or updates a key-value pair in O(1) time under an exclusive Write Lock
     * without an expiration (clears any previous TTL on the key, matching Redis SET).
     */
    public void put(String key, String value) {
        if (key == null || value == null) {
            throw new IllegalArgumentException("Key and value must not be null");
        }

        writeLock.lock();
        try {
            putInternal(key, value);
            expirations.remove(key);
        } finally {
            writeLock.unlock();
        }
    }

    /**
     * Inserts or updates a key-value pair with a Time-To-Live in seconds (SETEX).
     */
    public void setEx(String key, long ttlSeconds, String value) {
        if (key == null || value == null) {
            throw new IllegalArgumentException("Key and value must not be null");
        }
        if (ttlSeconds <= 0) {
            throw new IllegalArgumentException("invalid expire time in 'SETEX' command");
        }

        long expiresAtNanos = System.nanoTime() + TimeUnit.SECONDS.toNanos(ttlSeconds);
        writeLock.lock();
        try {
            putInternal(key, value);
            expirations.put(key, expiresAtNanos);
        } finally {
            writeLock.unlock();
        }
    }

    /**
     * Sets a TTL (in seconds) on an existing, non-expired key.
     * If ttlSeconds <= 0 and the key exists, removes it immediately (matching Redis EXPIRE).
     *
     * @return true if the key exists and the timeout was applied, false otherwise
     */
    public boolean expire(String key, long ttlSeconds) {
        if (key == null) {
            return false;
        }

        writeLock.lock();
        try {
            Node node = cache.get(key);
            if (node == null) {
                return false;
            }
            Long existingExpiry = expirations.get(key);
            if (existingExpiry != null && isExpired(existingExpiry)) {
                removeEntry(key, node);
                return false;
            }

            if (ttlSeconds <= 0) {
                removeEntry(key, node);
                return true;
            }

            expirations.put(key, System.nanoTime() + TimeUnit.SECONDS.toNanos(ttlSeconds));
            return true;
        } finally {
            writeLock.unlock();
        }
    }

    /**
     * Removes a specific key from the HashMap, DoublyLinkedList, and expiration map
     * in O(1) time under an exclusive Write Lock.
     *
     * @return true if the key existed and was removed, false otherwise
     */
    public boolean del(String key) {
        if (key == null) {
            return false;
        }

        writeLock.lock();
        try {
            Node removed = cache.remove(key);
            expirations.remove(key);
            if (removed == null) {
                return false;
            }
            usageOrder.removeNode(removed);
            return true;
        } finally {
            writeLock.unlock();
        }
    }

    /**
     * Actively sweeps and removes expired keys from both the HashMap and DoublyLinkedList.
     * First scans under readLock so non-expired workloads avoid blocking readers with writeLock.
     *
     * @return number of expired entries purged
     */
    public int purgeExpiredKeys() {
        List<String> expiredKeys = null;

        readLock.lock();
        try {
            if (expirations.isEmpty()) {
                return 0;
            }
            long now = System.nanoTime();
            for (Map.Entry<String, Long> entry : expirations.entrySet()) {
                if (now - entry.getValue() >= 0) {
                    if (expiredKeys == null) {
                        expiredKeys = new ArrayList<>();
                    }
                    expiredKeys.add(entry.getKey());
                }
            }
        } finally {
            readLock.unlock();
        }

        if (expiredKeys == null) {
            return 0;
        }

        int purged = 0;
        writeLock.lock();
        try {
            long now = System.nanoTime();
            for (String key : expiredKeys) {
                Long expiresAt = expirations.get(key);
                if (expiresAt != null && now - expiresAt >= 0) {
                    Node node = cache.get(key);
                    removeEntry(key, node);
                    purged++;
                }
            }
            if (purged > 0) {
                expiredPurged.addAndGet(purged);
            }
        } finally {
            writeLock.unlock();
        }
        return purged;
    }

    public int size() {
        readLock.lock();
        try {
            return cache.size();
        } finally {
            readLock.unlock();
        }
    }

    public int getCapacity() {
        return capacity;
    }

    /**
     * Returns a thread-safe snapshot of cache metrics and entries ordered MRU -> LRU
     * for monitoring and the HTTP dashboard.
     */
    public CacheSnapshot getSnapshot() {
        readLock.lock();
        try {
            List<Node> nodes;
            synchronized (usageOrder) {
                nodes = usageOrder.toListMruToLru();
            }
            long now = System.nanoTime();
            List<EntrySnapshot> entries = new ArrayList<>(nodes.size());
            for (Node node : nodes) {
                Long expiresAt = expirations.get(node.key);
                Long remainingSeconds = null;
                if (expiresAt != null) {
                    long remainingNanos = expiresAt - now;
                    if (remainingNanos <= 0) {
                        continue;
                    }
                    remainingSeconds = (remainingNanos + 999_999_999L) / 1_000_000_000L;
                }
                entries.add(new EntrySnapshot(node.key, node.value, remainingSeconds));
            }
            return new CacheSnapshot(
                    capacity,
                    entries.size(),
                    hits.get(),
                    misses.get(),
                    evictions.get(),
                    expiredPurged.get(),
                    entries
            );
        } finally {
            readLock.unlock();
        }
    }

    private void putInternal(String key, String value) {
        Node existing = cache.get(key);
        if (existing != null) {
            existing.value = value;
            moveToFront(existing);
            return;
        }

        if (cache.size() >= capacity) {
            Node evicted = usageOrder.removeLast();
            if (evicted != null) {
                cache.remove(evicted.key);
                expirations.remove(evicted.key);
                evictions.incrementAndGet();
            }
        }

        Node newNode = new Node(key, value);
        usageOrder.addFirst(newNode);
        cache.put(key, newNode);
    }

    private void removeEntry(String key, Node node) {
        cache.remove(key);
        expirations.remove(key);
        if (node != null) {
            usageOrder.removeNode(node);
        }
    }

    private boolean isExpired(long expiresAtNanos) {
        return System.nanoTime() - expiresAtNanos >= 0;
    }

    private void moveToFront(Node node) {
        usageOrder.removeNode(node);
        usageOrder.addFirst(node);
    }
}
