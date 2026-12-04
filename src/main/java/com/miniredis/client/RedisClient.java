package com.miniredis.client;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.io.PrintWriter;
import java.net.Socket;
import java.nio.charset.StandardCharsets;

/**
 * Simple TCP client for Mini-Redis. Connects to the server over a Socket,
 * sends raw newline-delimited commands, and prints server responses.
 */
public class RedisClient implements AutoCloseable {

    private final Socket socket;
    private final BufferedReader in;
    private final PrintWriter out;

    public RedisClient(String host, int port) throws IOException {
        this.socket = new Socket(host, port);
        this.socket.setTcpNoDelay(true);
        this.in = new BufferedReader(
                new InputStreamReader(socket.getInputStream(), StandardCharsets.UTF_8));
        this.out = new PrintWriter(
                new OutputStreamWriter(socket.getOutputStream(), StandardCharsets.UTF_8), true);
    }

    /**
     * Sends a single raw command string and blocks for a one-line response.
     */
    public String sendCommand(String command) throws IOException {
        out.println(command);
        String response = in.readLine();
        if (response == null) {
            throw new IOException("Server closed the connection unexpectedly");
        }
        return response;
    }

    @Override
    public void close() throws IOException {
        socket.close();
    }

    public static void main(String[] args) {
        String host = args.length > 0 ? args[0] : "localhost";
        int port = args.length > 1 ? Integer.parseInt(args[1]) : 6379;

        try (
                RedisClient client = new RedisClient(host, port);
                BufferedReader console = new BufferedReader(new InputStreamReader(System.in, StandardCharsets.UTF_8))
        ) {
            System.out.printf("Connected to Mini-Redis at %s:%d%n", host, port);
            // Quick initial health check
            System.out.println("PING -> " + client.sendCommand("PING"));
            System.out.println("Type commands (e.g., PING) or QUIT to exit.");

            while (true) {
                System.out.print("mini-redis> ");
                String input = console.readLine();
                if (input == null) {
                    break;
                }
                String trimmed = input.trim();
                if (trimmed.isEmpty()) {
                    continue;
                }

                String response = client.sendCommand(trimmed);
                System.out.println(response);

                if ("QUIT".equalsIgnoreCase(trimmed)) {
                    break;
                }
            }
        } catch (IOException e) {
            System.err.printf("Client error: %s%n", e.getMessage());
        }
    }
}
