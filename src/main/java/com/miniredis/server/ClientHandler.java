package com.miniredis.server;

import com.miniredis.cache.LRUCache;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.io.PrintWriter;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

/**
 * Handles the lifecycle of a single connected TCP client on a worker thread.
 * Reads newline-delimited commands from the socket and writes responses back.
 */
public class ClientHandler implements Runnable {

    private final Socket clientSocket;
    private final LRUCache cache;

    public ClientHandler(Socket clientSocket, LRUCache cache) {
        this.clientSocket = clientSocket;
        this.cache = cache;
    }

    @Override
    public void run() {
        String clientAddress = String.valueOf(clientSocket.getRemoteSocketAddress());
        try (
                Socket socket = this.clientSocket;
                BufferedReader in = new BufferedReader(
                        new InputStreamReader(socket.getInputStream(), StandardCharsets.UTF_8));
                PrintWriter out = new PrintWriter(
                        new OutputStreamWriter(socket.getOutputStream(), StandardCharsets.UTF_8), true)
        ) {
            String line;
            while ((line = in.readLine()) != null) {
                String trimmed = line.trim();
                if (trimmed.isEmpty()) {
                    continue;
                }

                List<String> tokens;
                try {
                    tokens = tokenize(trimmed);
                } catch (IllegalArgumentException e) {
                    out.println("-ERR syntax error: " + e.getMessage());
                    continue;
                }

                if (tokens.isEmpty()) {
                    continue;
                }

                String response = executeCommand(tokens);
                out.println(response);

                if ("QUIT".equalsIgnoreCase(tokens.get(0)) && tokens.size() == 1) {
                    break;
                }
            }
        } catch (IOException e) {
            System.err.printf("[%s] Connection error with client %s: %s%n",
                    Thread.currentThread().getName(), clientAddress, e.getMessage());
        } finally {
            System.out.printf("[%s] Disconnected client %s%n",
                    Thread.currentThread().getName(), clientAddress);
        }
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
