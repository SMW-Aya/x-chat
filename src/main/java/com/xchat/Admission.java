package com.xchat;

import java.net.InetAddress;
import java.net.UnknownHostException;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import org.springframework.web.socket.WebSocketSession;

// Accessed only under the ChatCoordinator monitor.
@Component
final class Admission {
    record Origin(String ip, String country) {}
    private static final Set<String> COUNTRIES = Set.of(Locale.getISOCountries());
    private final Map<String, Integer> counts = new HashMap<>();
    private final int limit;
    private final String proxy;
    private final int burst;
    private final int perSecond;

    Admission(@Value("${xchat.max-connections-per-ip:8}") int limit,
              @Value("${xchat.trusted-proxy:}") String proxy,
              @Value("${xchat.chat-burst:8}") int burst,
              @Value("${xchat.chat-per-second:3}") int perSecond) {
        if (limit < 1 || burst < 1 || perSecond < 1) throw new IllegalArgumentException("Invalid chat limits");
        this.limit = limit;
        this.proxy = proxy.isBlank() ? "" : address(proxy);
        this.burst = burst;
        this.perSecond = perSecond;
    }

    // Only numeric literals. Never resolve user-provided host names.
    private static String address(String ip) {
        if (ip != null && ip.length() <= 45 && (ip.matches("[0-9]{1,3}([.][0-9]{1,3}){3}")
                || (ip.contains(":") && ip.matches("[a-fA-F0-9:.]+")))) {
            try {
                return InetAddress.getByName(ip).getHostAddress();
            } catch (UnknownHostException ignored) {}
        }
        throw new IllegalArgumentException("Invalid IP literal");
    }

    Origin origin(WebSocketSession session) {
        var remote = session.getRemoteAddress();
        if (remote == null || remote.getAddress() == null) return null;
        String ip = remote.getAddress().getHostAddress();
        if (!proxy.equals(ip)) return new Origin(ip, "");
        var headers = session.getHandshakeHeaders();
        try {
            ip = address(headers.getFirst("X-Real-IP"));
        } catch (IllegalArgumentException invalid) {
            return null;
        }
        String code = headers.getFirst("X-Chat-Country");
        return new Origin(ip, code != null && COUNTRIES.contains(code) ? code : "");
    }

    boolean reserve(Origin origin) {
        if (origin == null || counts.getOrDefault(origin.ip(), 0) >= limit) return false;
        counts.merge(origin.ip(), 1, Integer::sum);
        return true;
    }

    void release(Origin origin) {
        counts.computeIfPresent(origin.ip(), (ip, n) -> n == 1 ? null : n - 1);
    }

    final class Bucket {
        private double available = burst;
        private long last = System.nanoTime();

        boolean take(long now) {
            available = Math.min(burst, available + (now - last) / 1e9 * perSecond);
            last = now;
            if (available < 1) return false;
            available--;
            return true;
        }
    }
}
