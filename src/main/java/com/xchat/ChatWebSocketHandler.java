package com.xchat;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.stereotype.Component;
import org.springframework.web.socket.CloseStatus;
import org.springframework.web.socket.TextMessage;
import org.springframework.web.socket.WebSocketSession;
import org.springframework.web.socket.handler.TextWebSocketHandler;

@Component
public class ChatWebSocketHandler extends TextWebSocketHandler {
    private final ObjectMapper mapper;
    private final ChatCoordinator coordinator;

    public ChatWebSocketHandler(ObjectMapper mapper, ChatCoordinator coordinator) {
        this.mapper = mapper;
        this.coordinator = coordinator;
    }

    @Override
    public void afterConnectionEstablished(WebSocketSession session) throws java.io.IOException {
        session.setTextMessageSizeLimit(32768);
        if (!coordinator.connect(session)) {
            session.close(new CloseStatus(1008, "ADMISSION_DENIED"));
        }
    }

    @Override
    protected void handleTextMessage(WebSocketSession session, TextMessage message) {
        JsonNode event = null;
        try {
            event = mapper.reader().with(com.fasterxml.jackson.databind.DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
                    .readTree(message.getPayload());
        } catch (JsonProcessingException ignored) {
            // The coordinator returns a protocol error.
        }
        coordinator.handle(session.getId(), event);
    }

    @Override
    public void afterConnectionClosed(WebSocketSession session, CloseStatus status) {
        coordinator.disconnect(session.getId());
    }

    @Override
    public void handleTransportError(WebSocketSession session, Throwable exception) {
        coordinator.fail(session.getId());
    }
}
