package com.xchat;

import java.util.*;

// All writes and snapshots occur inside the coordinator's lock.
final class Traffic {
    private final long started = System.currentTimeMillis();
    private final TreeMap<Long, Long> hours = new TreeMap<>();
    long connections, matches, messages, errors, limited, refused, waitNanos, expired;
    private static long hour() { return System.currentTimeMillis() / 3600000; }

    void sent() {
        messages++;
        long current = hour();
        hours.headMap(current - 23).clear();
        hours.merge(current, 1L, Long::sum);
    }

    Map<String,Object> snapshot(int online, int waiting, int rooms, long overflow) {
        long current = hour();
        long[] series = new long[24];
        for (int i=0; i<24; i++) series[i] = hours.getOrDefault(current-23+i, 0L);
        return Map.ofEntries(Map.entry("started",started), Map.entry("hour",current), Map.entry("series",series),
                Map.entry("online",online), Map.entry("waiting",waiting), Map.entry("rooms",rooms),
                Map.entry("connections",connections), Map.entry("matches",matches), Map.entry("messages",messages),
                Map.entry("errors",errors), Map.entry("limited",limited), Map.entry("refused",refused),
                Map.entry("expired",expired), Map.entry("overflow",overflow),
                Map.entry("waitMs", matches==0 ? 0 : waitNanos / 1e6 / matches));
    }
}
