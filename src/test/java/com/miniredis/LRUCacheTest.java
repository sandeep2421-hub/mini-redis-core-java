package com.miniredis;

import com.miniredis.cache.LRUCache;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class LRUCacheTest {
    @Test
    void evictsLeastRecentlyUsedEntryAtCapacity() {
        LRUCache cache = new LRUCache(2);
        cache.put("a", "1");
        cache.put("b", "2");
        cache.put("c", "3");
        assertNull(cache.get("a"));
        assertEquals("2", cache.get("b"));
        assertEquals("3", cache.get("c"));
        assertEquals(1, cache.getSnapshot().evictions());
    }

    @Test
    void getPromotesEntryToMostRecentlyUsed() {
        LRUCache cache = new LRUCache(2);
        cache.put("a", "1");
        cache.put("b", "2");
        assertEquals("1", cache.get("a"));
        cache.put("c", "3");
        assertEquals("1", cache.get("a"));
        assertNull(cache.get("b"));
    }

    @Test
    void updatingExistingKeyReplacesValueWithoutGrowingCache() {
        LRUCache cache = new LRUCache(2);
        cache.put("a", "old");
        cache.put("a", "new");
        assertEquals("new", cache.get("a"));
        assertEquals(1, cache.size());
        assertEquals(0, cache.getSnapshot().evictions());
    }
}
