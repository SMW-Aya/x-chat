package com.xchat;

import java.util.Map;
import org.springframework.web.bind.annotation.*;

@RestController
class Presence {
    private final ChatCoordinator coordinator;
    Presence(ChatCoordinator coordinator) { this.coordinator = coordinator; }

    @GetMapping("/api/online")
    Map<String,Integer> count() { return Map.of("online", coordinator.online()); }
}
