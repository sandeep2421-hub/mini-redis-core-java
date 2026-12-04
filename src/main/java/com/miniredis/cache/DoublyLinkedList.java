package com.miniredis.cache;

import java.util.ArrayList;
import java.util.List;

/**
 * Custom DoublyLinkedList using sentinel head and tail nodes.
 * Head's next points to the Most Recently Used (MRU) node, and
 * Tail's prev points to the Least Recently Used (LRU) node.
 */
public class DoublyLinkedList {

    private final Node head;
    private final Node tail;

    public DoublyLinkedList() {
        this.head = new Node(null, null);
        this.tail = new Node(null, null);
        this.head.next = this.tail;
        this.tail.prev = this.head;
    }

    /**
     * Inserts a node right after the sentinel head, marking it as Most Recently Used (MRU).
     * Time complexity: O(1).
     */
    public void addFirst(Node node) {
        Node firstReal = head.next;
        node.prev = head;
        node.next = firstReal;
        head.next = node;
        firstReal.prev = node;
    }

    /**
     * Unlinks any existing node from its current position in O(1) time.
     * Because we hold a direct reference to the node, no traversal is needed.
     */
    public void removeNode(Node node) {
        if (node == null || node == head || node == tail) {
            return;
        }
        Node prevNode = node.prev;
        Node nextNode = node.next;
        if (prevNode != null) {
            prevNode.next = nextNode;
        }
        if (nextNode != null) {
            nextNode.prev = prevNode;
        }
        node.prev = null;
        node.next = null;
    }

    /**
     * Removes and returns the node right before the sentinel tail (the Least Recently Used item).
     * Returns null if the list is empty.
     * Time complexity: O(1).
     */
    public Node removeLast() {
        if (tail.prev == head) {
            return null;
        }
        Node lruNode = tail.prev;
        removeNode(lruNode);
        return lruNode;
    }

    public boolean isEmpty() {
        return head.next == tail;
    }

    /**
     * Returns all nodes ordered from Most Recently Used (head.next) to
     * Least Recently Used (tail.prev). Caller must hold the appropriate cache lock.
     */
    public List<Node> toListMruToLru() {
        List<Node> result = new ArrayList<>();
        Node curr = head.next;
        while (curr != tail) {
            result.add(curr);
            curr = curr.next;
        }
        return result;
    }
}
