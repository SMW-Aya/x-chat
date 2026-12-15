package com.xchat;

import jakarta.annotation.PreDestroy;
import java.io.IOException;
import java.nio.file.*;
import java.nio.file.attribute.PosixFilePermissions;
import java.security.*;
import java.sql.*;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import static java.nio.charset.StandardCharsets.UTF_8;

@Component
final class Moderation {
    private final Connection db;
    private final Map<String, Long> blocked = new ConcurrentHashMap<>();
    private final byte[] salt;
    private final byte[] key;
    private static final SecureRandom RANDOM = new SecureRandom();

    static String token() {
        byte[] bytes = new byte[32];
        RANDOM.nextBytes(bytes);
        return HexFormat.of().formatHex(bytes);
    }

    private static byte[] secret(Path path) throws IOException {
        var mode = PosixFilePermissions.fromString("rw-------");
        if (!Files.exists(path, LinkOption.NOFOLLOW_LINKS)) {
            Files.createFile(path, PosixFilePermissions.asFileAttribute(mode));
            Files.writeString(path, token());
        }
        if (!Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS)
                || !Files.getPosixFilePermissions(path).equals(mode)) throw new IOException("Expected private file (0600)");
        String value = Files.readString(path).strip();
        if (!value.matches("[a-f0-9]{64}")) throw new IOException("Invalid private key");
        return value.getBytes(UTF_8);
    }

    Moderation(@Value("${xchat.data-dir:.xchat-private}") String data) throws Exception {
        Path dir = Path.of(data).toAbsolutePath().normalize();
        if (dir.toString().contains(";") || Files.isSymbolicLink(dir)) throw new IOException("Invalid data path");
        var mode = PosixFilePermissions.fromString("rwx------");
        Files.createDirectories(dir, PosixFilePermissions.asFileAttribute(mode));
        if (!Files.getPosixFilePermissions(dir).equals(mode)) throw new IOException("Expected private directory (0700)");
        key = secret(dir.resolve("owner.key"));
        salt = secret(dir.resolve("network.key"));
        db = DriverManager.getConnection("jdbc:h2:file:" + dir.resolve("reports") + ";TRACE_LEVEL_FILE=0;WRITE_DELAY=0");
        try (Statement s = db.createStatement()) {
            s.execute("CREATE TABLE IF NOT EXISTS reports(id BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY, created BIGINT, target VARCHAR(64), reason VARCHAR(20), state VARCHAR(16), updated BIGINT, expires BIGINT)");
            loadBans();
        }
    }

    boolean login(String input) {
        return MessageDigest.isEqual(key, input.getBytes(UTF_8));
    }

    String fingerprint(String ip) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(salt, "HmacSHA256"));
            return HexFormat.of().formatHex(mac.doFinal(ip.getBytes(UTF_8)));
        } catch (GeneralSecurityException e) { throw new IllegalStateException(e); }
    }

    boolean denied(String target) {
        return blocked.getOrDefault(target, 0L) > System.currentTimeMillis();
    }

    private void loadBans() throws SQLException {
        try (var s = db.createStatement();
             var rs = s.executeQuery("SELECT target, MAX(expires) FROM reports WHERE state='ban' GROUP BY target")) {
            while (rs.next()) blocked.put(rs.getString(1), rs.getLong(2));
        }
    }

    synchronized void report(String target, String reason) throws SQLException {
        try (var s = db.prepareStatement("INSERT INTO reports(created,target,reason,state,updated,expires) VALUES(?,?,?,'open',0,0)")) {
            s.setLong(1, System.currentTimeMillis());
            s.setString(2, target);
            s.setString(3, reason);
            s.executeUpdate();
        }
    }

    synchronized String decide(long id, String action) throws SQLException {
        long now = System.currentTimeMillis();
        boolean release = action.equals("release");
        if (!Set.of("dismiss", "ban", "release").contains(action)) return null;
        try (var get = db.prepareStatement("SELECT target,state,expires FROM reports WHERE id=?")) {
            get.setLong(1,id);
            try (var row = get.executeQuery()) {
                if (!row.next() || !row.getString(2).equals(release ? "ban" : "open")
                        || (release && row.getLong(3) <= now)) return null;
                String target = row.getString(1);
                long until = action.equals("ban") ? now + 86400000L : 0;
                if (until > 0 && denied(target)) return null;
                try (var update = db.prepareStatement("UPDATE reports SET state=?,updated=?,expires=? WHERE id=?")) {
                    update.setString(1, action);
                    update.setLong(2, now);
                    update.setLong(3, until);
                    update.setLong(4, id);
                    update.executeUpdate();
                }
                if (release) blocked.remove(target);
                if (until > 0) blocked.put(target, until);
                return target;
            }
        }
    }

    record Ticket(long id, long created, String target, String reason, String state, long updated, long expires) {}

    synchronized Map<String,Object> review(int page) throws SQLException {
        long now = System.currentTimeMillis();
        List<Ticket> tickets = new ArrayList<>();
        try (var s = db.prepareStatement("SELECT * FROM reports ORDER BY CASE WHEN state='open' THEN 0 WHEN state='ban' AND expires>? THEN 1 ELSE 2 END, id DESC LIMIT 30 OFFSET ?")) {
            s.setLong(1, now);
            s.setLong(2, page * 30L);
            try (var r = s.executeQuery()) {
                while (r.next()) tickets.add(new Ticket(r.getLong(1),r.getLong(2),r.getString(3).substring(0,10),
                        r.getString(4),r.getString(5),r.getLong(6),r.getLong(7)));
            }
        }
        try (var s = db.createStatement(); var rs = s.executeQuery("SELECT COUNT(*), COUNT(CASE WHEN state='open' THEN 1 END) FROM reports")) {
            rs.next();
            return Map.of("items",tickets,"total",rs.getLong(1),"pending",rs.getLong(2),
                    "bans",blocked.values().stream().filter(v -> v > now).count());
        }
    }

    @PreDestroy
    synchronized void close() throws SQLException { db.close(); }
}
