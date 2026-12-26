package com.miniredis.web;

import com.miniredis.cache.LRUCache;
import com.miniredis.server.CommandProcessor;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;

import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.concurrent.Executors;

/**
 * Lightweight Core Java HTTP server (com.sun.net.httpserver.HttpServer)
 * providing a browser dashboard at http://localhost:8080 to run commands and
 * visualize the LRUCache (MRU -> LRU order, metrics, and live TTL countdowns).
 */
public class WebDashboardServer {

    private final int httpPort;
    private final int tcpPort;
    private final LRUCache cache;
    private final CommandProcessor processor;
    private HttpServer httpServer;

    public WebDashboardServer(int httpPort, int tcpPort, LRUCache cache) {
        this.httpPort = httpPort;
        this.tcpPort = tcpPort;
        this.cache = cache;
        this.processor = new CommandProcessor(cache);
    }

    public void start() throws IOException {
        httpServer = HttpServer.create(new InetSocketAddress(httpPort), 0);
        httpServer.createContext("/", this::handleDashboard);
        httpServer.createContext("/api/state", this::handleState);
        httpServer.createContext("/api/command", this::handleCommand);
        httpServer.setExecutor(Executors.newFixedThreadPool(4, runnable -> {
            Thread thread = new Thread(runnable, "mini-redis-http");
            thread.setDaemon(true);
            return thread;
        }));
        httpServer.start();
    }

    public void stop() {
        if (httpServer != null) {
            httpServer.stop(1);
        }
    }

    /** Returns the listening port, including the OS-assigned port for port 0. */
    public int getPort() {
        return httpServer == null ? httpPort : httpServer.getAddress().getPort();
    }

    private void handleDashboard(HttpExchange exchange) throws IOException {
        if (!"GET".equalsIgnoreCase(exchange.getRequestMethod())) {
            sendText(exchange, 405, "text/plain; charset=utf-8", "Method Not Allowed");
            return;
        }
        sendText(exchange, 200, "text/html; charset=utf-8", buildHtml());
    }

    private void handleState(HttpExchange exchange) throws IOException {
        if (!"GET".equalsIgnoreCase(exchange.getRequestMethod())) {
            sendText(exchange, 405, "application/json; charset=utf-8", "{\"error\":\"Method Not Allowed\"}");
            return;
        }
        LRUCache.CacheSnapshot snapshot = cache.getSnapshot();
        sendText(exchange, 200, "application/json; charset=utf-8", snapshotToJson(snapshot));
    }

    private void handleCommand(HttpExchange exchange) throws IOException {
        if (!"POST".equalsIgnoreCase(exchange.getRequestMethod())) {
            sendText(exchange, 405, "application/json; charset=utf-8", "{\"error\":\"Method Not Allowed\"}");
            return;
        }
        String body = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8).trim();
        String command = extractCommand(body);
        if (command.isEmpty()) {
            sendText(exchange, 400, "application/json; charset=utf-8",
                    "{\"command\":\"\",\"response\":\"-ERR empty command\"}");
            return;
        }
        CommandProcessor.Result result = processor.process(command);
        String json = "{\"command\":\"" + escapeJson(command)
                + "\",\"response\":\"" + escapeJson(result.response()) + "\"}";
        sendText(exchange, 200, "application/json; charset=utf-8", json);
    }

    private String extractCommand(String body) {
        if (!body.startsWith("{")) {
            return body;
        }
        int keyIdx = body.indexOf("\"command\"");
        if (keyIdx < 0) {
            return "";
        }
        int colonIdx = body.indexOf(':', keyIdx);
        if (colonIdx < 0) {
            return "";
        }
        int firstQuote = body.indexOf('"', colonIdx + 1);
        if (firstQuote < 0) {
            return "";
        }
        StringBuilder sb = new StringBuilder();
        for (int i = firstQuote + 1; i < body.length(); i++) {
            char c = body.charAt(i);
            if (c == '\\' && i + 1 < body.length()) {
                char next = body.charAt(i + 1);
                if (next == '"' || next == '\\' || next == '/') {
                    sb.append(next);
                    i++;
                    continue;
                } else if (next == 'n') {
                    sb.append('\n');
                    i++;
                    continue;
                } else if (next == 't') {
                    sb.append('\t');
                    i++;
                    continue;
                }
            }
            if (c == '"') {
                break;
            }
            sb.append(c);
        }
        return sb.toString().trim();
    }

    private String snapshotToJson(LRUCache.CacheSnapshot s) {
        StringBuilder sb = new StringBuilder();
        sb.append("{");
        sb.append("\"tcpPort\":").append(tcpPort).append(",");
        sb.append("\"httpPort\":").append(httpPort).append(",");
        sb.append("\"capacity\":").append(s.capacity()).append(",");
        sb.append("\"size\":").append(s.size()).append(",");
        sb.append("\"hits\":").append(s.hits()).append(",");
        sb.append("\"misses\":").append(s.misses()).append(",");
        sb.append("\"evictions\":").append(s.evictions()).append(",");
        sb.append("\"expiredPurged\":").append(s.expiredPurged()).append(",");
        sb.append("\"entries\":[");
        List<LRUCache.EntrySnapshot> entries = s.entries();
        for (int i = 0; i < entries.size(); i++) {
            if (i > 0) {
                sb.append(',');
            }
            LRUCache.EntrySnapshot e = entries.get(i);
            sb.append("{");
            sb.append("\"key\":\"").append(escapeJson(e.key())).append("\",");
            sb.append("\"value\":\"").append(escapeJson(e.value())).append("\",");
            sb.append("\"ttlSeconds\":").append(e.ttlSecondsRemaining() == null ? "null" : e.ttlSecondsRemaining());
            sb.append("}");
        }
        sb.append("]}");
        return sb.toString();
    }

    private String escapeJson(String value) {
        if (value == null) {
            return "";
        }
        StringBuilder sb = new StringBuilder(value.length());
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            switch (c) {
                case '"' -> sb.append("\\\"");
                case '\\' -> sb.append("\\\\");
                case '\n' -> sb.append("\\n");
                case '\r' -> sb.append("\\r");
                case '\t' -> sb.append("\\t");
                default -> {
                    if (c < 0x20) {
                        sb.append(String.format("\\u%04x", (int) c));
                    } else {
                        sb.append(c);
                    }
                }
            }
        }
        return sb.toString();
    }

    private void sendText(HttpExchange exchange, int status, String contentType, String body) throws IOException {
        byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().set("Content-Type", contentType);
        exchange.getResponseHeaders().set("Cache-Control", "no-store");
        exchange.sendResponseHeaders(status, bytes.length);
        try (OutputStream os = exchange.getResponseBody()) {
            os.write(bytes);
        }
    }

    private String buildHtml() {
        return """
                <!DOCTYPE html>
                <html lang="en">
                <head>
                  <meta charset="UTF-8" />
                  <meta name="viewport" content="width=device-width, initial-scale=1.0" />
                  <title>Mini-Redis Console &amp; LRU Inspector</title>
                  <style>
                    :root {
                      --bg: #0b1020;
                      --panel: #131b2e;
                      --panel-2: #19233c;
                      --border: #283556;
                      --text: #e6edf7;
                      --muted: #93a4c7;
                      --accent: #ef4444;
                      --green: #22c55e;
                      --amber: #f59e0b;
                      --blue: #38bdf8;
                    }
                    * { box-sizing: border-box; }
                    body {
                      margin: 0;
                      font-family: -apple-system, BlinkMacSystemFont, "Segoe UI", Roboto, sans-serif;
                      background: var(--bg);
                      color: var(--text);
                      padding: 24px;
                    }
                    .wrap { max-width: 1100px; margin: 0 auto; }
                    header {
                      display: flex; flex-wrap: wrap; justify-content: space-between;
                      align-items: center; gap: 12px; margin-bottom: 20px;
                    }
                    h1 { margin: 0; font-size: 1.5rem; display: flex; align-items: center; gap: 10px; }
                    .badge {
                      font-size: 0.78rem; padding: 4px 10px; border-radius: 999px;
                      background: rgba(34, 197, 94, 0.14); color: #86efac;
                      border: 1px solid rgba(34, 197, 94, 0.35);
                    }
                    .sub { color: var(--muted); font-size: 0.9rem; margin-top: 4px; }
                    .metrics {
                      display: grid; grid-template-columns: repeat(auto-fit, minmax(170px, 1fr));
                      gap: 12px; margin-bottom: 20px;
                    }
                    .card {
                      background: var(--panel); border: 1px solid var(--border);
                      border-radius: 12px; padding: 14px 16px;
                    }
                    .card .label { color: var(--muted); font-size: 0.8rem; }
                    .card .val { font-size: 1.5rem; font-weight: 700; margin-top: 6px; }
                    .grid { display: grid; grid-template-columns: 1.05fr 1fr; gap: 16px; }
                    @media (max-width: 860px) { .grid { grid-template-columns: 1fr; } }
                    .cmd-row { display: flex; gap: 8px; }
                    input[type="text"] {
                      flex: 1; background: var(--panel-2); color: var(--text);
                      border: 1px solid var(--border); border-radius: 8px;
                      padding: 10px 12px; font-family: ui-monospace, Consolas, monospace; font-size: 0.95rem;
                    }
                    button {
                      background: var(--accent); color: white; border: none; border-radius: 8px;
                      padding: 10px 16px; font-weight: 600; cursor: pointer;
                    }
                    button:hover { opacity: 0.92; }
                    .presets { display: flex; flex-wrap: wrap; gap: 6px; margin-top: 10px; }
                    .chip {
                      background: var(--panel-2); color: var(--muted); border: 1px solid var(--border);
                      border-radius: 6px; padding: 5px 9px; font-size: 0.78rem;
                      font-family: ui-monospace, Consolas, monospace; cursor: pointer;
                    }
                    .chip:hover { color: var(--text); border-color: var(--blue); }
                    .console {
                      margin-top: 12px; background: #070b16; border: 1px solid var(--border);
                      border-radius: 8px; padding: 12px; height: 290px; overflow-y: auto;
                      font-family: ui-monospace, Consolas, monospace; font-size: 0.86rem; line-height: 1.5;
                    }
                    .log-cmd { color: var(--blue); }
                    .log-ok { color: #86efac; }
                    .log-err { color: #fca5a5; }
                    table { width: 100%; border-collapse: collapse; margin-top: 10px; font-size: 0.9rem; }
                    th, td { text-align: left; padding: 9px 8px; border-bottom: 1px solid var(--border); }
                    th { color: var(--muted); font-weight: 600; font-size: 0.8rem; }
                    .mono { font-family: ui-monospace, Consolas, monospace; }
                    .tag {
                      font-size: 0.72rem; padding: 2px 7px; border-radius: 6px;
                      background: var(--panel-2); border: 1px solid var(--border); color: var(--muted);
                    }
                    .tag.mru { color: #93c5fd; border-color: rgba(56, 189, 248, 0.4); }
                    .tag.lru { color: #fcd34d; border-color: rgba(245, 158, 11, 0.4); }
                    .tag.ttl { color: #fca5a5; border-color: rgba(239, 68, 68, 0.4); }
                  </style>
                </head>
                <body>
                  <div class="wrap">
                    <header>
                      <div>
                        <h1>Mini-Redis Console <span class="badge" id="statusBadge">Connected</span></h1>
                        <div class="sub">Core Java 17 • TCP Server :<span id="tcpPort">6379</span> • O(1) HashMap + DoublyLinkedList LRU • ReentrantReadWriteLock • TTL Sweeper</div>
                      </div>
                    </header>

                    <section class="metrics">
                      <div class="card"><div class="label">Cache Usage</div><div class="val" id="usage">0 / 0</div></div>
                      <div class="card"><div class="label">Cache Hits</div><div class="val" id="hits">0</div></div>
                      <div class="card"><div class="label">Cache Misses</div><div class="val" id="misses">0</div></div>
                      <div class="card"><div class="label">LRU Evictions</div><div class="val" id="evictions">0</div></div>
                      <div class="card"><div class="label">TTL Purged</div><div class="val" id="purged">0</div></div>
                    </section>

                    <div class="grid">
                      <section class="card">
                        <h3 style="margin:0 0 10px 0;">Command Console</h3>
                        <form id="cmdForm" class="cmd-row">
                          <input id="cmdInput" type="text" placeholder='e.g. SET name "Kota Sandeep"' autocomplete="off" />
                          <button type="submit">Run</button>
                        </form>
                        <div class="presets">
                          <button type="button" class="chip" data-cmd="PING">PING</button>
                          <button type="button" class="chip" data-cmd='SET name "Kota Sandeep"'>SET name "Kota Sandeep"</button>
                          <button type="button" class="chip" data-cmd="GET name">GET name</button>
                          <button type="button" class="chip" data-cmd="SETEX otp 10 9942">SETEX otp 10 9942</button>
                          <button type="button" class="chip" data-cmd="EXPIRE name 15">EXPIRE name 15</button>
                          <button type="button" class="chip" data-cmd="DEL name">DEL name</button>
                        </div>
                        <div class="console" id="consoleLog"></div>
                      </section>

                      <section class="card">
                        <div style="display:flex;justify-content:space-between;align-items:center;">
                          <h3 style="margin:0;">Live Cache (MRU &rarr; LRU)</h3>
                          <span class="sub">Auto-refreshes every 1s</span>
                        </div>
                        <table>
                          <thead>
                            <tr><th>Order</th><th>Key</th><th>Value</th><th>TTL</th></tr>
                          </thead>
                          <tbody id="cacheRows">
                            <tr><td colspan="4" style="color:var(--muted);">Cache is empty</td></tr>
                          </tbody>
                        </table>
                      </section>
                    </div>
                  </div>

                  <script>
                    const cmdForm = document.getElementById('cmdForm');
                    const cmdInput = document.getElementById('cmdInput');
                    const consoleLog = document.getElementById('consoleLog');
                    const cacheRows = document.getElementById('cacheRows');

                    function appendLog(cmd, resp) {
                      const row = document.createElement('div');
                      const isErr = resp.startsWith('-ERR');
                      row.innerHTML = `<span class="log-cmd">&gt; ${escapeHtml(cmd)}</span><br><span class="${isErr ? 'log-err' : 'log-ok'}">${escapeHtml(resp)}</span>`;
                      consoleLog.appendChild(row);
                      consoleLog.scrollTop = consoleLog.scrollHeight;
                    }

                    function escapeHtml(str) {
                      return str.replace(/&/g,'&amp;').replace(/</g,'&lt;').replace(/>/g,'&gt;');
                    }

                    async function runCommand(cmd) {
                      if (!cmd.trim()) return;
                      const res = await fetch('/api/command', {
                        method: 'POST',
                        headers: { 'Content-Type': 'application/json' },
                        body: JSON.stringify({ command: cmd })
                      });
                      const data = await res.json();
                      appendLog(data.command, data.response);
                      await refreshState();
                    }

                    async function refreshState() {
                      try {
                        const res = await fetch('/api/state');
                        const s = await res.json();
                        document.getElementById('tcpPort').textContent = s.tcpPort;
                        document.getElementById('usage').textContent = `${s.size} / ${s.capacity}`;
                        document.getElementById('hits').textContent = s.hits;
                        document.getElementById('misses').textContent = s.misses;
                        document.getElementById('evictions').textContent = s.evictions;
                        document.getElementById('purged').textContent = s.expiredPurged;

                        if (!s.entries.length) {
                          cacheRows.innerHTML = '<tr><td colspan="4" style="color:var(--muted);">Cache is empty</td></tr>';
                          return;
                        }
                        cacheRows.innerHTML = s.entries.map((e, idx) => {
                          let role = `<span class="tag">#${idx + 1}</span>`;
                          if (idx === 0) role = '<span class="tag mru">MRU</span>';
                          else if (idx === s.entries.length - 1) role = '<span class="tag lru">LRU</span>';
                          const ttl = e.ttlSeconds === null
                            ? '<span class="tag">No TTL</span>'
                            : `<span class="tag ttl">${e.ttlSeconds}s</span>`;
                          return `<tr>
                            <td>${role}</td>
                            <td class="mono">${escapeHtml(e.key)}</td>
                            <td class="mono">${escapeHtml(e.value)}</td>
                            <td>${ttl}</td>
                          </tr>`;
                        }).join('');
                      } catch (err) {
                        document.getElementById('statusBadge').textContent = 'Offline';
                      }
                    }

                    cmdForm.addEventListener('submit', (e) => {
                      e.preventDefault();
                      const cmd = cmdInput.value;
                      cmdInput.value = '';
                      runCommand(cmd);
                    });

                    document.querySelectorAll('.chip').forEach(btn => {
                      btn.addEventListener('click', () => runCommand(btn.dataset.cmd));
                    });

                    refreshState();
                    setInterval(refreshState, 1000);
                  </script>
                </body>
                </html>
                """;
    }
}
