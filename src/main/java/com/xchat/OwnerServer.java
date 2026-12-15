package com.xchat;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.*;
import jakarta.annotation.PreDestroy;
import java.io.*;
import java.net.InetSocketAddress;
import java.security.MessageDigest;
import java.util.Map;
import java.util.concurrent.*;
import org.slf4j.*;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;
import static java.nio.charset.StandardCharsets.UTF_8;

@Component
final class OwnerServer {
    private static final Logger LOG = LoggerFactory.getLogger(OwnerServer.class);
    private final ChatCoordinator chat;
    private final Moderation store;
    private final ObjectMapper json;
    private final int port;
    private final ExecutorService pool = Executors.newFixedThreadPool(3);
    private HttpServer server;
    private String token;
    private long expires, nextAttempt;

    OwnerServer(ChatCoordinator chat, Moderation store, ObjectMapper json,
                @Value("${xchat.owner-port:19090}") int port) {
        this.chat = chat;
        this.store = store;
        this.json = json;
        this.port = port;
    }

    @EventListener(ApplicationReadyEvent.class)
    void listen() throws IOException {
        if (port == 0) return;
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", port), 16);
        server.createContext("/", this::serve);
        server.setExecutor(pool);
        server.start();
        LOG.info("Local owner console http://127.0.0.1:{}/", port);
    }

    private void reply(HttpExchange x, int status, Object data) throws IOException {
        x.getResponseHeaders().set("Content-Type","application/json; charset=utf-8");
        write(x, status, json.writeValueAsBytes(data));
    }

    private void write(HttpExchange x, int status, byte[] data) throws IOException {
        x.sendResponseHeaders(status, data.length);
        x.getResponseBody().write(data);
    }

    private void serve(HttpExchange x) throws IOException {
        try (x) {
            var headers = x.getResponseHeaders();
            headers.set("Cache-Control","no-store");
            headers.set("X-Content-Type-Options","nosniff");
            headers.set("Content-Security-Policy","default-src 'self'; frame-ancestors 'none'; base-uri 'none'; form-action 'none'; object-src 'none'");
            String host = "127.0.0.1:" + port;
            var request = x.getRequestHeaders();
            String origin = request.getFirst("Origin");
            if (!host.equals(request.getFirst("Host")) || (origin != null && !origin.equals("http://" + host))
                    || request.containsKey("Forwarded") || request.containsKey("X-Forwarded-For")) {
                reply(x,403,false);
                return;
            }
            String path = x.getRequestURI().getPath();
            String asset = switch (path) {
                case "/" -> "index.html";
                case "/owner.js" -> "owner.js";
                case "/owner.css" -> "owner.css";
                default -> null;
            };
            if (asset != null && x.getRequestMethod().equals("GET")) {
                headers.set("Content-Type", (asset.endsWith("js") ? "text/javascript" :
                        asset.endsWith("css") ? "text/css" : "text/html") + "; charset=utf-8");
                try (var stream = getClass().getResourceAsStream("/owner/" + asset)) {
                    write(x,200,stream.readAllBytes());
                }
                return;
            }
            if (!x.getRequestMethod().equals("POST") || !"application/json".equals(request.getFirst("Content-Type"))) {
                reply(x,405,false);
                return;
            }
            byte[] body = x.getRequestBody().readNBytes(1025);
            if (body.length > 1024) { reply(x,413,false); return; }
            try {
                var data = json.readTree(body);
                if (data == null || !data.isObject()) { reply(x,400,false); return; }
                synchronized (this) {
                    long now = System.currentTimeMillis();
                    if (path.equals("/login")) {
                        if (now < nextAttempt) { reply(x,429,false); return; }
                        if (!store.login(data.path("key").asText(""))) {
                            nextAttempt = now + 2000;
                            reply(x,401,false);
                            return;
                        }
                        token = Moderation.token();
                        expires = now + 1800000;
                        reply(x,200,Map.of("token",token,"expires",expires));
                        return;
                    }
                    if (token == null || now >= expires || !MessageDigest.isEqual(("Bearer " + token).getBytes(UTF_8),
                            String.valueOf(request.getFirst("Authorization")).getBytes(UTF_8))) {
                        reply(x,401,false);
                        return;
                    }
                    switch (path) {
                        case "/logout" -> { token = null; reply(x,200,true); }
                        case "/stats" -> reply(x,200,Map.of("traffic",chat.stats(),
                                "review",store.review(Math.max(0,data.path("page").asInt()))));
                        case "/decide" -> {
                            long id = data.path("id").asLong();
                            String action = data.path("action").asText();
                            String target = store.decide(id,action);
                            if (target == null) { reply(x,409,false); return; }
                            if ("ban".equals(action)) chat.evict(target);
                            LOG.info("owner decision report={} action={}",id,action);
                            reply(x,200,true);
                        }
                        default -> reply(x,404,false);
                    }
                }
            } catch (com.fasterxml.jackson.core.JsonProcessingException invalid) {
                reply(x,400,false);
            } catch (java.sql.SQLException failure) {
                LOG.error("moderation database error state={}",failure.getSQLState());
                reply(x,503,false);
            }
        }
    }

    @PreDestroy
    void close() {
        if (server != null) server.stop(0);
        pool.shutdownNow();
    }
}
