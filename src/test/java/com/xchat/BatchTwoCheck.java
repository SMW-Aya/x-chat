package com.xchat;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.lang.reflect.Proxy;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import org.springframework.web.socket.CloseStatus;
import org.springframework.web.socket.TextMessage;
import org.springframework.web.socket.WebSocketSession;

public class BatchTwoCheck {
    private static final ObjectMapper JSON = new ObjectMapper();

    private static final class Peer {
        final LinkedBlockingQueue<JsonNode> events = new LinkedBlockingQueue<>();
        final CountDownLatch closed = new CountDownLatch(1);
        final WebSocketSession socket;
        volatile CountDownLatch blocked;
        volatile boolean failSend;

        Peer(String id) {
            socket = (WebSocketSession) Proxy.newProxyInstance(WebSocketSession.class.getClassLoader(),
                    new Class<?>[]{WebSocketSession.class}, (proxy, method, args) -> switch (method.getName()) {
                        case "getId" -> id;
                        case "getRemoteAddress" -> new java.net.InetSocketAddress("127.0.0.1", 12345);
                        case "setTextMessageSizeLimit" -> null;
                        case "close" -> { closed.countDown(); yield null; }
                        case "sendMessage" -> {
                            if (failSend) throw new IOException("simulated write failure");
                            if (blocked != null && !blocked.await(3, TimeUnit.SECONDS)) {
                                throw new IOException("simulated blocked write");
                            }
                            events.add(JSON.readTree(((TextMessage) args[0]).getPayload()));
                            yield null;
                        }
                        default -> throw new UnsupportedOperationException(method.getName());
                    });
        }

        JsonNode expect(String value) throws Exception {
            JsonNode event = events.poll(2, TimeUnit.SECONDS);
            require(event != null && (value.equals(event.path("type").asText())
                    || value.equals(event.path("code").asText())), "expected " + value + ", received " + event);
            return event;
        }
    }

    private static void require(boolean ok, String message) {
        if (!ok) throw new AssertionError(message);
    }

    private static Peer connect(ChatWebSocketHandler handler, String id) throws Exception {
        Peer peer = new Peer(id);
        handler.afterConnectionEstablished(peer.socket);
        peer.expect("connection.ready");
        return peer;
    }

    private static void send(ChatWebSocketHandler handler, Peer peer, String type, String... fields) throws Exception {
        var event = JSON.createObjectNode().put("type", type);
        for (int i = 0; i < fields.length; i += 2) event.put(fields[i], fields[i + 1]);
        handler.handleMessage(peer.socket, new TextMessage(event.toString()));
    }

    public static void main(String[] args) throws Exception {
        ConnectionRegistry registry = new ConnectionRegistry(JSON, 4);
        ChatCoordinator coordinator = new ChatCoordinator(registry, new Admission(8, "", 8, 3), 45000);
        ChatWebSocketHandler handler = new ChatWebSocketHandler(JSON, coordinator);
        try {
            Peer a = connect(handler, "A");
            Peer b = connect(handler, "B");
            Peer c = connect(handler, "C");
            handler.handleMessage(a.socket, new TextMessage("{oops"));
            a.expect("INVALID_EVENT");
            send(handler, a, "match.start", "attemptId", "a1");
            a.expect("match.waiting");
            send(handler, a, "match.start", "attemptId", "a1");
            send(handler, a, "match.cancel", "attemptId", "a1");
            a.expect("match.cancelled");
            send(handler, b, "match.start", "attemptId", "b1");
            b.expect("match.waiting");
            send(handler, a, "match.start", "attemptId", "a1");
            a.expect("STALE_ATTEMPT");
            send(handler, a, "match.start", "attemptId", "a2");
            send(handler, b, "match.cancel", "attemptId", "b1");
            String chat = a.expect("match.found").path("chatId").asText();
            require(chat.equals(b.expect("match.found").path("chatId").asText()), "shared chat");
            a.expect("chat.ended");
            b.expect("chat.ended");
            send(handler, a, "match.start", "attemptId", "a3");
            a.expect("match.waiting");
            send(handler, b, "match.start", "attemptId", "b2");
            chat = a.expect("match.found").path("chatId").asText();
            b.expect("match.found");
            send(handler, c, "chat.send", "chatId", chat, "text", "outside");
            c.expect("STALE_CHAT");
            send(handler, a, "chat.send", "chatId", chat, "text", "hello");
            a.expect("chat.message");
            require("hello".equals(b.expect("chat.message").path("text").asText()), "message text");
            send(handler, a, "chat.next", "chatId", chat, "attemptId", "a4");
            a.expect("chat.ended");
            a.expect("match.waiting");
            b.expect("chat.ended");
            send(handler, b, "chat.next", "chatId", chat, "attemptId", "b3");
            String next = a.expect("match.found").path("chatId").asText();
            b.expect("match.found");
            require(!chat.equals(next), "new chat ID");
            send(handler, a, "chat.send", "chatId", chat, "text", "old");
            a.expect("STALE_CHAT");
            send(handler, a, "chat.leave", "chatId", next);
            a.expect("chat.ended");
            b.expect("chat.ended");
            send(handler, a, "match.start", "attemptId", "a5");
            a.expect("match.waiting");
            handler.afterConnectionClosed(a.socket, CloseStatus.NORMAL);
            send(handler, b, "match.start", "attemptId", "b4");
            b.expect("match.waiting");
            send(handler, c, "match.start", "attemptId", "c1");
            b.expect("match.found");
            c.expect("match.found");
            c.blocked = new CountDownLatch(1);
            send(handler, c, "ping");
            Peer d = connect(handler, "D");
            Peer e = connect(handler, "E");
            send(handler, d, "match.start", "attemptId", "d1");
            d.expect("match.waiting");
            send(handler, e, "match.start", "attemptId", "e1");
            d.expect("match.found");
            e.expect("match.found");
            for (int i = 0; i < 6; i++) send(handler, c, "ping");
            b.expect("chat.ended");
            require(c.closed.await(2, TimeUnit.SECONDS), "overflow closes socket");
            c.blocked.countDown();
            e.failSend = true;
            send(handler, e, "ping");
            d.expect("chat.ended");
            System.out.println("PASS protocol, cancellation orders, deduplication, next, leave, routing, close, slow client and send failure");
        } finally {
            coordinator.shutdown();
            registry.shutdown();
        }

        registry = new ConnectionRegistry(JSON, 4);
        coordinator = new ChatCoordinator(registry, new Admission(8, "", 8, 3), 350);
        handler = new ChatWebSocketHandler(JSON, coordinator);
        try {
            Peer a = connect(handler, "idle");
            Peer b = connect(handler, "active");
            send(handler, a, "match.start", "attemptId", "a1");
            a.expect("match.waiting");
            send(handler, b, "match.start", "attemptId", "b1");
            a.expect("match.found");
            b.expect("match.found");
            for (int i = 0; i < 10 && a.closed.getCount() != 0; i++) {
                send(handler, b, "ping");
                b.expect("pong");
                a.closed.await(60, TimeUnit.MILLISECONDS);
            }
            require(a.closed.getCount() == 0, "heartbeat must expire");
            b.expect("chat.ended");
            System.out.println("PASS heartbeat expiry and peer notification");
        } finally {
            coordinator.shutdown();
            registry.shutdown();
        }
    }
}
