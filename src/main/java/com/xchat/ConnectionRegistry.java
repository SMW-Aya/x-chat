package com.xchat;

import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.annotation.PreDestroy;
import java.io.IOException;
import java.util.Map;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import org.springframework.web.socket.CloseStatus;
import org.springframework.web.socket.TextMessage;
import org.springframework.web.socket.WebSocketSession;

@Component
class ConnectionRegistry {
    private final ObjectMapper mapper;
    private final java.util.concurrent.atomic.LongAdder overflow = new java.util.concurrent.atomic.LongAdder();
    long overflowCount() { return overflow.sum(); }
    private final int capacity;
    private final ExecutorService workers = Executors.newCachedThreadPool();

    ConnectionRegistry(ObjectMapper mapper, @Value("${xchat.outbound-capacity:64}") int capacity) {
        if (capacity < 1) {
            throw new IllegalArgumentException("xchat.outbound-capacity must be positive");
        }
        this.mapper = mapper;
        this.capacity = capacity;
    }

    Connection open(WebSocketSession session, Runnable onFailure) {
        return new Connection(session, onFailure);
    }

    @PreDestroy
    void shutdown() {
        workers.shutdownNow();
    }

    final class Connection {
        private final WebSocketSession session;
        private final Runnable onFailure;
        private final ArrayBlockingQueue<Map<String, String>> outbound = new ArrayBlockingQueue<>(capacity);
        private final AtomicBoolean draining = new AtomicBoolean();
        private volatile boolean closed;
        private volatile long sendStartedAt;

        Connection(WebSocketSession session, Runnable onFailure) {
            this.session = session;
            this.onFailure = onFailure;
        }

        // Called under the coordinator lock. No socket I/O on this thread.
        boolean enqueue(Map<String, String> event) {
            if (closed) return false;
            if (!outbound.offer(event)) {
                overflow.increment();
                return false;
            }
            if (draining.compareAndSet(false, true)) {
                workers.execute(this::drain);
            }
            return true;
        }

        private void drain() {
            try {
                Map<String, String> event;
                while (!closed && (event = outbound.poll()) != null) {
                    sendStartedAt = System.nanoTime();
                    try {
                        session.sendMessage(new TextMessage(mapper.writeValueAsString(event)));
                    } finally {
                        sendStartedAt = 0;
                    }
                }
            } catch (IOException | RuntimeException exception) {
                onFailure.run();
            } finally {
                draining.set(false);
                if (!closed && !outbound.isEmpty() && draining.compareAndSet(false, true)) {
                    workers.execute(this::drain);
                }
            }
        }

        boolean sendTimedOut(long now, long timeoutNanos) {
            long started = sendStartedAt;
            return started != 0 && now - started >= timeoutNanos;
        }

        void stop(boolean closeSocket) {
            closed = true;
            outbound.clear();
            if (closeSocket) {
                workers.execute(() -> {
                    try {
                        session.close(CloseStatus.POLICY_VIOLATION);
                    } catch (IOException | RuntimeException ignored) {
                        // State has already been removed by the coordinator.
                    }
                });
            }
        }
    }
}
