package com.miniredis.cache;

/**
 * Represents a single entry in the doubly linked list backing the LRU cache.
 * Stores both the key and value so that when the tail node is evicted,
 * we can immediately remove its corresponding entry from the HashMap in O(1) time.
 */
public class Node {

    String key;
    String value;
    Node prev;
    Node next;

    public Node(String key, String value) {
        this.key = key;
        this.value = value;
    }

    public String getKey() {
        return key;
    }

    public String getValue() {
        return value;
    }
}
