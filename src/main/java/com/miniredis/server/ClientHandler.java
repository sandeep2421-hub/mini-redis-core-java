package com.miniredis.server;

import com.miniredis.cache.LRUCache;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.io.PrintWriter;
import java.net.Socket;
import java.nio.charset.StandardCharsets;

/**
 * Handles the lifecycle of a single connected TCP client on a worker thread.
 * Reads newline-delimited commands from the socket and delegates execution to CommandProcessor.
 */
public class ClientHandler implements Runnable {

    private final Socket clientSocket;
    private final CommandProcessor processor;

    public ClientHandler(Socket clientSocket, LRUCache cache) {
        this.clientSocket = clientSocket;
        this.processor = new CommandProcessor(cache);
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
                CommandProcessor.Result result = processor.process(line);
                if (result.response().isEmpty()) {
                    continue;
                }
                out.println(result.response());
                if (result.shouldCloseConnection()) {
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
}
