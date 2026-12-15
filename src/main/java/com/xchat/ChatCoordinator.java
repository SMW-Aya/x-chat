package com.xchat;

import com.fasterxml.jackson.databind.JsonNode;
import jakarta.annotation.PreDestroy;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import org.springframework.web.socket.WebSocketSession;

@Component
class ChatCoordinator {
    private static final org.slf4j.Logger LOG = org.slf4j.LoggerFactory.getLogger(ChatCoordinator.class);
    private final Admission admission;
    private final Moderation moderation;
    private final Traffic traffic = new Traffic();
    private final Map<String,Long> reportTimes = new HashMap<>();
    private int rooms;
    private final ConnectionRegistry connections;
    private final Map<String, Client> clients = new HashMap<>();
    private final Set<Client> waiting = new LinkedHashSet<>();
    private final ScheduledExecutorService watchdog = Executors.newSingleThreadScheduledExecutor();
    private final long timeoutNanos;

    ChatCoordinator(ConnectionRegistry connections, Admission admission, Moderation moderation, @Value("${xchat.heartbeat-timeout-ms:45000}") long timeoutMillis) {
        if (timeoutMillis < 1) {
            throw new IllegalArgumentException("xchat.heartbeat-timeout-ms must be positive");
        }
        this.connections = connections;
        this.admission = admission;
        this.moderation = moderation;
        timeoutNanos = TimeUnit.MILLISECONDS.toNanos(timeoutMillis);
        long checkMillis = Math.max(1, Math.min(1000, timeoutMillis / 2));
        watchdog.scheduleWithFixedDelay(() -> {
            var snapshot = stats();
            LOG.info("chat online={} waiting={} rooms={} errors={} overflow={}", snapshot.get("online"),
                    snapshot.get("waiting"), snapshot.get("rooms"), snapshot.get("errors"), snapshot.get("overflow"));
        }, 1, 1, TimeUnit.MINUTES);
        watchdog.scheduleWithFixedDelay(this::expire, checkMillis, checkMillis, TimeUnit.MILLISECONDS);
    }

    synchronized boolean connect(WebSocketSession session) {
        Admission.Origin origin = admission.origin(session);
        if (origin == null || moderation.denied(moderation.fingerprint(origin.ip())) || !admission.reserve(origin)) {
            traffic.refused++;
            return false;
        }
        traffic.connections++;
        String id = session.getId();
        Client client = new Client(id, origin, admission.new Bucket(), connections.open(session, () -> fail(id)));
        clients.put(id, client);
        emit(client, Map.of("type", "connection.ready", "userId", id));
        return true;
    }

    synchronized int online() { return clients.size(); }

    synchronized Map<String,Object> stats() {
        return traffic.snapshot(clients.size(), waiting.size(), rooms, connections.overflowCount());
    }

    synchronized void evict(String target) {
        clients.values().stream().filter(c -> moderation.fingerprint(c.origin.ip()).equals(target))
                .map(c -> c.id).toList().forEach(this::fail);
    }

    void handle(String id, JsonNode event) {
        if ("chat.report".equals(field(event, "type"))) {
            report(id, field(event,"chatId"), field(event,"reason"));
        } else {
            process(id, event);
        }
    }

    // Capture the peer under lock. Persist outside it, then acknowledge only the original session.
    private void report(String id, String chatId, String reason) {
        Client sender;
        String target;
        synchronized (this) {
            sender = clients.get(id);
            if (sender == null) return;
            if (!currentChat(sender, chatId) || reason == null ||
                    !Set.of("spam","abuse","fraud","other").contains(reason)) {
                error(sender,"INVALID_REPORT",chatId,null);
                return;
            }
            long now = System.nanoTime();
            String source = moderation.fingerprint(sender.origin.ip());
            if (chatId.equals(sender.reportedChat) || reportTimes.getOrDefault(source,now) > now) {
                error(sender,"REPORT_LIMIT",chatId,null);
                return;
            }
            sender.reportedChat = chatId;
            reportTimes.put(source, now + TimeUnit.SECONDS.toNanos(30));
            target = moderation.fingerprint(sender.chat.peer(sender).origin.ip());
        }
        try {
            moderation.report(target, reason);
            LOG.info("report accepted category={}", reason);
            synchronized (this) {
                emit(sender, Map.of("type","report.received","chatId",chatId));
            }
        } catch (java.sql.SQLException ex) {
            LOG.error("report storage failure state={}", ex.getSQLState());
            synchronized (this) {
                if (chatId.equals(sender.reportedChat)) sender.reportedChat = null;
                error(sender,"REPORT_FAILED",chatId,null);
            }
        }
    }

    private synchronized void process(String id, JsonNode event) {
        Client client = clients.get(id);
        if (client == null) {
            return;
        }
        client.lastActivity = System.nanoTime();
        String type = field(event, "type");
        if (type == null) {
            error(client, "INVALID_EVENT", null, null);
            return;
        }
        String attempt = field(event, "attemptId");
        String chatId = field(event, "chatId");
        switch (type) {
            case "ping" -> emit(client, Map.of("type", "pong"));
            case "match.start" -> start(client, attempt);
            case "match.cancel" -> cancel(client, attempt);
            case "chat.leave" -> {
                if (currentChat(client, chatId)) {
                    end(client.chat, "LEFT", null);
                } else {
                    error(client, "STALE_CHAT", chatId, null);
                }
            }
            case "chat.next" -> next(client, chatId, attempt);
            case "chat.send" -> message(client, chatId, field(event, "text"));
            default -> error(client, "UNKNOWN_EVENT", chatId, attempt);
        }
    }

    private void start(Client client, String attempt) {
        if (attempt == null) {
            error(client, "INVALID_ATTEMPT", null, null);
        } else if (attempt.equals(client.attempt)) {
            return;
        } else if (client.usedAttempts.contains(attempt)) {
            error(client, "STALE_ATTEMPT", null, attempt);
        } else if (client.attempt != null || client.chat != null) {
            error(client, "STATE_CONFLICT", null, attempt);
        } else {
            enqueue(client, attempt);
        }
    }

    private void enqueue(Client client, String attempt) {
        client.attempt = attempt;
        client.usedAttempts.add(attempt);
        client.nextEligibleChat = null;
        client.queuedAt = System.nanoTime();
        waiting.add(client);
        if (waiting.size() < 2) {
            emit(client, Map.of("type", "match.waiting", "attemptId", attempt));
            return;
        }
        Client first = waiting.iterator().next();
        waiting.remove(first);
        waiting.remove(client);
        Chat chat = new Chat(UUID.randomUUID().toString(), first, client);
        rooms++;
        traffic.matches++;
        traffic.waitNanos += System.nanoTime() - first.queuedAt;
        first.chat = chat;
        client.chat = chat;
        boolean firstQueued = found(first, chat, client.origin.country());
        boolean secondQueued = found(client, chat, first.origin.country());
        if (!firstQueued) {
            fail(first.id);
        }
        if (!secondQueued) {
            fail(client.id);
        }
    }

    private boolean found(Client client, Chat chat, String country) {
        return client.connection.enqueue(Map.of("type", "match.found", "chatId", chat.id(),
                "attemptId", client.attempt, "peerCountryCode", country,
                "regionSource", country.isEmpty() ? "unknown" : "proxy"));
    }

    private void cancel(Client client, String attempt) {
        if (attempt == null || !attempt.equals(client.attempt)) {
            error(client, "STALE_ATTEMPT", null, attempt);
        } else if (client.chat != null) {
            end(client.chat, "CANCELLED", null);
        } else {
            waiting.remove(client);
            client.attempt = null;
            emit(client, Map.of("type", "match.cancelled", "attemptId", attempt));
        }
    }

    private void next(Client client, String chatId, String attempt) {
        if (attempt == null || client.usedAttempts.contains(attempt)) {
            error(client, "INVALID_ATTEMPT", chatId, attempt);
            return;
        }
        boolean active = currentChat(client, chatId);
        boolean otherAlreadyMoved = chatId != null && client.attempt == null
                && client.chat == null && chatId.equals(client.nextEligibleChat);
        if (!active && !otherAlreadyMoved) {
            error(client, "STALE_CHAT", chatId, attempt);
            return;
        }
        if (active) {
            end(client.chat, "NEXT", client);
        }
        if (clients.get(client.id) == client) {
            enqueue(client, attempt);
        }
    }

    private void end(Chat chat, String reason, Client moving) {
        Client first = chat.first();
        Client second = chat.second();
        rooms--;
        first.chat = null;
        second.chat = null;
        first.attempt = null;
        second.attempt = null;
        if (moving != null) {
            chat.peer(moving).nextEligibleChat = chat.id();
        }
        Map<String, String> event = Map.of("type", "chat.ended", "chatId", chat.id(), "reason", reason);
        emit(first, event);
        emit(second, event);
    }

    private void message(Client sender, String chatId, String text) {
        if (!sender.bucket.take(sender.lastActivity)) {
            error(sender, "RATE_LIMITED", chatId, null);
        } else if (!currentChat(sender, chatId)) {
            error(sender, "STALE_CHAT", chatId, null);
        } else if (text == null || text.length() > 4000) {
            error(sender, "INVALID_TEXT", chatId, null);
        } else {
            Chat chat = sender.chat;
            Map<String, String> event = Map.of("type", "chat.message", "chatId", chatId,
                    "senderId", sender.id, "text", text);
            emit(chat.peer(sender), event);
            if (sender.chat == chat) {
                traffic.sent();
                emit(sender, event);
            }
        }
    }

    synchronized void disconnect(String id) {
        remove(id, false);
    }

    synchronized void fail(String id) {
        remove(id, true);
    }

    private void remove(String id, boolean closeSocket) {
        Client client = clients.remove(id);
        if (client == null) {
            return;
        }
        waiting.remove(client);
        admission.release(client.origin);
        client.connection.stop(closeSocket);
        if (client.chat != null) {
            end(client.chat, "DISCONNECTED", null);
        }
    }

    private synchronized void expire() {
        long now = System.nanoTime();
        clients.values().stream().filter(client -> now - client.lastActivity >= timeoutNanos
                        || client.connection.sendTimedOut(now, timeoutNanos))
                .map(client -> client.id).toList().forEach(id -> { traffic.expired++; fail(id); });
        reportTimes.values().removeIf(deadline -> deadline <= now);
    }

    private void emit(Client client, Map<String, String> event) {
        if (clients.get(client.id) == client && !client.connection.enqueue(event)) {
            fail(client.id);
        }
    }

    private void error(Client client, String code, String chatId, String attempt) {
        traffic.errors++;
        if ("RATE_LIMITED".equals(code)) traffic.limited++;
        Map<String, String> event = new HashMap<>(Map.of("type", "error", "code", code));
        if (chatId != null) {
            event.put("chatId", chatId);
        }
        if (attempt != null) {
            event.put("attemptId", attempt);
        }
        emit(client, event);
    }

    private static String field(JsonNode event, String name) {
        JsonNode value = event == null ? null : event.get(name);
        return value != null && value.isTextual() && !value.textValue().isBlank() ? value.textValue() : null;
    }

    private static boolean currentChat(Client client, String chatId) {
        return client.chat != null && client.chat.id().equals(chatId);
    }

    @PreDestroy
    synchronized void shutdown() {
        watchdog.shutdownNow();
        clients.values().forEach(client -> client.connection.stop(false));
        clients.clear();
        waiting.clear();
    }

    private static final class Client {
        final String id;
        final Admission.Origin origin;
        final Admission.Bucket bucket;
        final ConnectionRegistry.Connection connection;
        final Set<String> usedAttempts = new HashSet<>();
        long queuedAt;
        String reportedChat;
        long lastActivity = System.nanoTime();
        String attempt;
        String nextEligibleChat;
        Chat chat;

        Client(String id, Admission.Origin origin, Admission.Bucket bucket, ConnectionRegistry.Connection connection) {
            this.origin = origin;
            this.bucket = bucket;
            this.id = id;
            this.connection = connection;
        }
    }

    private record Chat(String id, Client first, Client second) {
        Client peer(Client client) {
            return client == first ? second : first;
        }
    }
}
