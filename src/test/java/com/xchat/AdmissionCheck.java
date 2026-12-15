package com.xchat;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.WebSocket;
import java.util.concurrent.*;

public class AdmissionCheck implements WebSocket.Listener {
    private static final HttpClient HTTP = HttpClient.newHttpClient();
    private static final ObjectMapper JSON = new ObjectMapper();
    private final BlockingQueue<String> events = new LinkedBlockingQueue<>();
    private final WebSocket socket;

    AdmissionCheck(int port, String ip, String country) {
        socket = HTTP.newWebSocketBuilder().header("X-Real-IP", ip).header("X-Chat-Country", country)
            .buildAsync(URI.create("ws://127.0.0.1:" + port + "/ws"), this).join();
    }

    public CompletionStage<?> onText(WebSocket ws, CharSequence data, boolean last) {
        events.add(data.toString());
        ws.request(1);
        return null;
    }

    public CompletionStage<?> onClose(WebSocket ws, int code, String reason) {
        events.add("{\"type\":\"closed-" + code + "\"}");
        return null;
    }

    JsonNode expect(String name) throws Exception {
        String raw = events.poll(3, TimeUnit.SECONDS);
        if (raw == null) throw new AssertionError("Timeout: " + name);
        var event = JSON.readTree(raw);
        if (!name.equals(event.path("type").asText()) && !name.equals(event.path("code").asText()))
            throw new AssertionError(name + " got " + raw);
        return event;
    }

    void send(String text) {
        socket.sendText(text, true).join();
    }

    static String pair(AdmissionCheck a, AdmissionCheck b, String first, String second) throws Exception {
        String start = "{\"type\":\"match.start\",\"attemptId\":\"1\"}";
        a.send(start);
        a.expect("match.waiting");
        b.send(start);
        var x = a.expect("match.found");
        var y = b.expect("match.found");
        if (!x.get("peerCountryCode").asText().equals(second) || !y.get("peerCountryCode").asText().equals(first)
                || !y.path("regionSource").asText().equals(first.isEmpty() ? "unknown" : "proxy")
                || !x.get("chatId").equals(y.get("chatId"))) throw new AssertionError("Origin mismatch");
        return x.get("chatId").asText();
    }

    public static void main(String[] args) throws Exception {
        var a = new AdmissionCheck(18081, "192.0.2.1", "CN");
        a.expect("connection.ready");
        var b = new AdmissionCheck(18081, "192.0.2.2", "JP");
        b.expect("connection.ready");
        new AdmissionCheck(18081, "192.0.2.3", "GB").expect("closed-1008");
        String id = pair(a,b,"","");
        String msg = "{\"type\":\"chat.send\",\"chatId\":\"" + id + "\",\"text\":\"hello\"}";
        a.send(msg);
        a.expect("chat.message");
        b.expect("chat.message");
        a.send(msg);
        a.expect("RATE_LIMITED");
        Thread.sleep(1100);
        a.send(msg.replace("hello","recovered"));
        if (!b.expect("chat.message").get("text").asText().equals("recovered")) throw new AssertionError();
        a.expect("chat.message");
        a.socket.sendClose(1000,"").join();
        b.expect("chat.ended");
        var c = new AdmissionCheck(18081, "192.0.2.4", "JP");
        c.expect("connection.ready");
        System.out.println("PASS direct headers ignored, cap, release, burst rejection and recovery");
        c.send("x".repeat(40000));
        c.expect("closed-1009");
        System.out.println("PASS oversized frame");
        var x = new AdmissionCheck(18082, "192.0.2.1", "CN");
        x.expect("connection.ready");
        new AdmissionCheck(18082,"192.0.2.1","GB").expect("closed-1008");
        var y = new AdmissionCheck(18082, "192.0.2.2", "XX");
        y.expect("connection.ready");
        pair(x,y,"CN","");
        System.out.println("PASS proxy client IP separation, peer region and unknown fallback");
        for (var p : new AdmissionCheck[]{x,y,b}) p.socket.sendClose(1000,"").join();
    }
}
