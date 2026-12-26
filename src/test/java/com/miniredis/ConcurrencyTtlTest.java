package com.miniredis;

import com.miniredis.cache.LRUCache;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;

class ConcurrencyTtlTest {
    @Test
    void concurrentReadsAndWritesPreserveCacheIntegrity() throws Exception {
        LRUCache cache = new LRUCache(128);
        for (int i = 0; i < 128; i++) cache.put("k" + i, "v" + i);
        int workers = 8;
        ExecutorService pool = Executors.newFixedThreadPool(workers);
        CountDownLatch ready = new CountDownLatch(workers);
        CountDownLatch start = new CountDownLatch(1);
        List<java.util.concurrent.Future<?>> futures = new ArrayList<>();
        for (int thread = 0; thread < workers; thread++) {
            final int id = thread;
            futures.add(pool.submit(() -> {
                ready.countDown();
                start.await();
                for (int i = 0; i < 2_000; i++) {
                    String key = "k" + ((i + id) % 128);
                    assertNotNull(cache.get(key));
                    if (i % 20 == 0) cache.put(key, "v" + (i + id));
                }
                return null;
            }));
        }
        assertTrue(ready.await(5, TimeUnit.SECONDS));
        start.countDown();
        for (var future : futures) future.get(10, TimeUnit.SECONDS);
        pool.shutdownNow();
        assertEquals(128, cache.size());
        assertEquals(128, cache.getSnapshot().entries().size());
    }

    @Test
    void expiresKeysOnReadAndWithExplicitSweep() throws Exception {
        LRUCache cache = new LRUCache(4);
        cache.setEx("lazy", 1, "value");
        cache.put("swept", "value");
        assertTrue(cache.expire("swept", 1));
        Thread.sleep(1_100);
        assertNull(cache.get("lazy"));
        assertEquals(1, cache.purgeExpiredKeys());
        assertNull(cache.get("swept"));
        assertEquals(0, cache.size());
    }
}
