package com.miniredis.server;

import com.miniredis.cache.LRUCache;

import java.util.ArrayList;
import java.util.List;

/**
 * Shared quote-aware command parser and dispatcher used by both the raw TCP
 * ClientHandler and the HTTP WebDashboardServer.
 */
public class CommandProcessor {

    private final LRUCache cache;

    public CommandProcessor(LRUCache cache) {
        this.cache = cache;
    }

    public record Result(String response, boolean shouldCloseConnection) {}

    /**
     * Parses and executes a single raw command string against the shared LRUCache.
     */
    public Result process(String rawLine) {
        if (rawLine == null) {
            return new Result("-ERR empty command", false);
        }

        String line = rawLine;
        if (!line.isEmpty() && line.charAt(0) == '\uFEFF') {
            line = line.substring(1);
        }

        String trimmed = line.trim();
        if (trimmed.isEmpty()) {
            return new Result("", false);
        }

        List<String> tokens;
        try {
            tokens = tokenize(trimmed);
        } catch (IllegalArgumentException e) {
            return new Result("-ERR syntax error: " + e.getMessage(), false);
        }

        if (tokens.isEmpty()) {
            return new Result("", false);
        }

        String response = executeCommand(tokens);
        boolean close = "QUIT".equalsIgnoreCase(tokens.get(0)) && tokens.size() == 1;
        return new Result(response, close);
    }

    private String executeCommand(List<String> tokens) {
        String verb = tokens.get(0).toUpperCase();

        try {
            switch (verb) {
                case "PING":
                    if (tokens.size() != 1) {
                        return "-ERR syntax error: wrong number of arguments for 'PING'";
                    }
                    return "+PONG";
                case "QUIT":
                    if (tokens.size() != 1) {
                        return "-ERR syntax error: wrong number of arguments for 'QUIT'";
                    }
                    return "+OK";
                case "SET":
                    if (tokens.size() != 3) {
                        return "-ERR syntax error: wrong number of arguments for 'SET' (usage: SET key value)";
                    }
                    cache.put(tokens.get(1), tokens.get(2));
                    return "+OK";
                case "GET":
                    if (tokens.size() != 2) {
                        return "-ERR syntax error: wrong number of arguments for 'GET' (usage: GET key)";
                    }
                    String value = cache.get(tokens.get(1));
                    return value != null ? value : "(nil)";
                case "DEL":
                    if (tokens.size() != 2) {
                        return "-ERR syntax error: wrong number of arguments for 'DEL' (usage: DEL key)";
                    }
                    boolean deleted = cache.del(tokens.get(1));
                    return deleted ? ":1" : ":0";
                case "EXPIRE":
                    if (tokens.size() != 3) {
                        return "-ERR syntax error: wrong number of arguments for 'EXPIRE' (usage: EXPIRE key seconds)";
                    }
                    long expireSeconds = parseLong(tokens.get(2));
                    boolean updated = cache.expire(tokens.get(1), expireSeconds);
                    return updated ? ":1" : ":0";
                case "SETEX":
                    if (tokens.size() != 4) {
                        return "-ERR syntax error: wrong number of arguments for 'SETEX' (usage: SETEX key seconds value)";
                    }
                    long setexSeconds = parseLong(tokens.get(2));
                    cache.setEx(tokens.get(1), setexSeconds, tokens.get(3));
                    return "+OK";
                default:
                    return "-ERR unknown command '" + tokens.get(0) + "'";
            }
        } catch (RuntimeException e) {
            return "-ERR " + e.getMessage();
        }
    }

    private long parseLong(String raw) {
        try {
            return Long.parseLong(raw);
        } catch (NumberFormatException e) {
            throw new IllegalArgumentException("value is not an integer or out of range");
        }
    }

    /**
     * Parses a raw command line into tokens, preserving spaces inside single or
     * double quotes (e.g., SET name "Kota Sandeep") and supporting \" escapes.
     */
    private List<String> tokenize(String input) {
        List<String> tokens = new ArrayList<>();
        StringBuilder current = new StringBuilder();
        boolean inQuotes = false;
        char quoteChar = 0;
        boolean tokenStarted = false;

        for (int i = 0; i < input.length(); i++) {
            char c = input.charAt(i);

            if (inQuotes) {
                if (c == '\\' && i + 1 < input.length()) {
                    char next = input.charAt(i + 1);
                    if (next == quoteChar || next == '\\') {
                        current.append(next);
                        i++;
                        continue;
                    }
                }
                if (c == quoteChar) {
                    inQuotes = false;
                } else {
                    current.append(c);
                }
            } else {
                if (c == '"' || c == '\'') {
                    inQuotes = true;
                    quoteChar = c;
                    tokenStarted = true;
                } else if (Character.isWhitespace(c)) {
                    if (tokenStarted) {
                        tokens.add(current.toString());
                        current.setLength(0);
                        tokenStarted = false;
                    }
                } else {
                    current.append(c);
                    tokenStarted = true;
                }
            }
        }

        if (inQuotes) {
            throw new IllegalArgumentException("unterminated quote");
        }
        if (tokenStarted) {
            tokens.add(current.toString());
        }

        return tokens;
    }
}
