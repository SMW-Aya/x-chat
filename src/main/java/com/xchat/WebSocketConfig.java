package com.xchat;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.annotation.Configuration;
import org.springframework.web.socket.TextMessage;
import org.springframework.web.socket.CloseStatus;
import org.springframework.web.socket.WebSocketSession;
import org.springframework.web.socket.config.annotation.EnableWebSocket;
import org.springframework.web.socket.config.annotation.WebSocketConfigurer;
import org.springframework.web.socket.config.annotation.WebSocketHandlerRegistry;
import org.springframework.web.socket.handler.TextWebSocketHandler;

@Configuration
@EnableWebSocket
public class WebSocketConfig implements WebSocketConfigurer {
    private static final Logger log = LoggerFactory.getLogger(WebSocketConfig.class);
    private final ObjectMapper objectMapper;
    private final Map<String, WebSocketSession> waiting = new LinkedHashMap<>();
    private final Map<String, Chat> chatsBySession = new LinkedHashMap<>();

    public WebSocketConfig(ObjectMapper objectMapper) {
        this.objectMapper = objectMapper;
    }

    @Override
    public void registerWebSocketHandlers(WebSocketHandlerRegistry registry) {
        registry.addHandler(new TextWebSocketHandler() {
            @Override
            public void afterConnectionEstablished(WebSocketSession session) {
                log.info("WebSocket connected, sessionId={}", session.getId());
            }

            @Override
            protected void handleTextMessage(WebSocketSession session, TextMessage message) throws Exception {
                log.info("WebSocket text received, sessionId={}, bytes={}", session.getId(), message.getPayloadLength());
                JsonNode event = readEvent(message.getPayload());
                String type = event == null ? "" : event.path("type").asText();
                if ("chat.send".equals(type)) {
                    forwardChatMessage(session, event);
                    return;
                }
                if ("match.start".equals(type)) {
                    Chat chat = joinMatching(session);
                    if (chat != null) {
                        notifyPair(chat);
                    }
                }
                send(session, message);
                log.info("WebSocket echo sent, sessionId={}", session.getId());
            }

            @Override
            public void afterConnectionClosed(WebSocketSession session, CloseStatus status) {
                removeConnection(session.getId());
            }
        }, "/ws");
    }

    private synchronized Chat joinMatching(WebSocketSession session) {
        String sessionId = session.getId();
        if (!session.isOpen() || chatsBySession.containsKey(sessionId)) {
            return null;
        }
        waiting.values().removeIf(candidate -> !candidate.isOpen());
        boolean added = waiting.putIfAbsent(sessionId, session) == null;
        log.info("匹配入队，sessionId={}, added={}, queueSize={}", sessionId, added, waiting.size());
        if (!added || waiting.size() < 2) {
            return null;
        }

        WebSocketSession first = waiting.values().iterator().next();
        waiting.remove(first.getId());
        waiting.remove(sessionId);
        Chat chat = new Chat(UUID.randomUUID().toString(), first, session);
        chatsBySession.put(first.getId(), chat);
        chatsBySession.put(sessionId, chat);
        log.info("匹配成功，chatId={}, queueSize={}", chat.id(), waiting.size());
        return chat;
    }

    private void notifyPair(Chat chat) throws IOException {
        try {
            // Fixed examples for the exercise: first participant CN, second participant JP.
            sendEvent(chat.first(), Map.of(
                    "type", "match.found", "chatId", chat.id(), "peerCountryCode", "JP"));
            sendEvent(chat.second(), Map.of(
                    "type", "match.found", "chatId", chat.id(), "peerCountryCode", "CN"));
        } catch (IOException | IllegalStateException exception) {
            synchronized (this) {
                chatsBySession.remove(chat.first().getId(), chat);
                chatsBySession.remove(chat.second().getId(), chat);
            }
            throw exception;
        }
    }

    private void send(WebSocketSession session, TextMessage message) throws IOException {
        synchronized (session) {
            session.sendMessage(message);
        }
    }

    private synchronized void removeConnection(String sessionId) {
        if (waiting.remove(sessionId) != null) {
            log.info("等待连接已离开，sessionId={}, queueSize={}", sessionId, waiting.size());
        }
        Chat chat = chatsBySession.get(sessionId);
        if (chat != null) {
            chatsBySession.remove(chat.first().getId(), chat);
            chatsBySession.remove(chat.second().getId(), chat);
        }
    }

    private record Chat(String id, WebSocketSession first, WebSocketSession second) {}

    private void forwardChatMessage(WebSocketSession sender, JsonNode event) throws IOException {
        String chatId = event.path("chatId").asText();
        JsonNode text = event.path("text");
        WebSocketSession peer = findPeer(sender.getId(), chatId);
        if (peer == null || !peer.isOpen()) {
            sendEvent(sender, Map.of("type", "error", "code", "STALE_CHAT", "chatId", chatId));
            return;
        }
        if (!text.isTextual() || text.textValue().isBlank()) {
            sendEvent(sender, Map.of("type", "error", "code", "INVALID_TEXT", "chatId", chatId));
            return;
        }
        Map<String, String> message = Map.of(
                "type", "chat.message", "chatId", chatId, "senderId", sender.getId(), "text", text.textValue());
        sendEvent(peer, message);
        sendEvent(sender, message);
    }

    private synchronized WebSocketSession findPeer(String senderId, String chatId) {
        Chat chat = chatsBySession.get(senderId);
        if (chat == null || !chat.id().equals(chatId)) {
            return null;
        }
        return chat.first().getId().equals(senderId) ? chat.second() : chat.first();
    }

    private void sendEvent(WebSocketSession session, Map<String, String> event) throws IOException {
        send(session, new TextMessage(objectMapper.writeValueAsString(event)));
    }

    private JsonNode readEvent(String text) {
        try {
            return objectMapper.readTree(text);
        } catch (JsonProcessingException exception) {
            return null;
        }
    }
}
