package com.miniredis;

import com.miniredis.server.RedisServer;
import org.junit.jupiter.api.Test;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.io.PrintWriter;
import java.net.Socket;
import java.nio.charset.StandardCharsets;

import static org.junit.jupiter.api.Assertions.*;

class SocketServerTest {
    @Test
    void supportsCommandsOverTcp() throws Exception {
        RedisServer server = new RedisServer(0, 16, 32, 0);
        Thread serverThread = new Thread(() -> {
            try { server.start(); }
            catch (java.io.IOException e) { if (server.getPort() != 0) throw new RuntimeException(e); }
        }, "socket-server-test");
        serverThread.setDaemon(true);
        serverThread.start();
        try {
            long deadline = System.nanoTime() + 5_000_000_000L;
            while (server.getPort() == 0 && System.nanoTime() < deadline) Thread.sleep(10);
            assertNotEquals(0, server.getPort(), "server did not bind");
            try (Socket socket = new Socket("127.0.0.1", server.getPort());
                 BufferedReader in = new BufferedReader(new InputStreamReader(socket.getInputStream(), StandardCharsets.UTF_8));
                 PrintWriter out = new PrintWriter(socket.getOutputStream(), true, StandardCharsets.UTF_8)) {
                assertEquals("+PONG", command(out, in, "PING"));
                assertEquals("+OK", command(out, in, "SET key value"));
                assertEquals("value", command(out, in, "GET key"));
                assertEquals(":1", command(out, in, "DEL key"));
                assertEquals("+OK", command(out, in, "SET expiring soon"));
                assertEquals(":1", command(out, in, "EXPIRE expiring 1"));
                assertEquals("+OK", command(out, in, "SETEX session 1 token"));
                assertEquals("token", command(out, in, "GET session"));
            }
        } finally {
            server.stop();
            serverThread.join(2_000);
        }
    }

    private String command(PrintWriter out, BufferedReader in, String command) throws Exception {
        out.println(command);
        return in.readLine();
    }
}
