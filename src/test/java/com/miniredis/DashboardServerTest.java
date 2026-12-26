package com.miniredis;

import com.miniredis.cache.LRUCache;
import com.miniredis.web.WebDashboardServer;
import org.junit.jupiter.api.Test;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;

import static org.junit.jupiter.api.Assertions.*;

class DashboardServerTest {
    @Test
    void servesInlineDashboardAndLiveState() throws Exception {
        WebDashboardServer dashboard = new WebDashboardServer(0, 6379, new LRUCache(10));
        dashboard.start();
        try {
            HttpClient client = HttpClient.newHttpClient();
            HttpResponse<String> page = client.send(HttpRequest.newBuilder(
                    URI.create("http://127.0.0.1:" + dashboard.getPort() + "/")).GET().build(),
                    HttpResponse.BodyHandlers.ofString());
            assertEquals(200, page.statusCode());
            assertTrue(page.headers().firstValue("Content-Type").orElse("").contains("text/html"));
            assertTrue(page.body().contains("<script>"));
            assertTrue(page.body().contains("/api/state"));

            HttpResponse<String> state = client.send(HttpRequest.newBuilder(
                    URI.create("http://127.0.0.1:" + dashboard.getPort() + "/api/state")).GET().build(),
                    HttpResponse.BodyHandlers.ofString());
            assertEquals(200, state.statusCode());
            assertTrue(state.body().contains("\"capacity\":10"));
        } finally {
            dashboard.stop();
        }
    }
}
