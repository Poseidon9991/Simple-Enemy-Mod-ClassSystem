package com.poseidon.sem_classsystem.world;

import net.minecraft.server.level.ServerLevel;

import javax.annotation.Nullable;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

// Lightweight in-memory tactical alert ring buffer per player (base threats, winchester/low fuel,
// SSBN evasion, radar air locks). Deduplicated per key so repeated checks never spam the feed.
public final class AlertFeed {

    private static final int MAX_ALERTS = 16;
    private static final Map<UUID, Deque<String>> ALERTS = new ConcurrentHashMap<>();
    private static final Map<String, Long> COOLDOWNS = new ConcurrentHashMap<>();

    private AlertFeed() {}

    public static void push(@Nullable ServerLevel level, @Nullable UUID owner,
                            String dedupeKey, long cooldownTicks, String text) {
        if (owner == null || DepotSavedData.PUBLIC_OWNER.equals(owner) || text == null || text.isBlank()) {
            return;
        }
        long now = level != null ? level.getGameTime() : 0L;
        if (dedupeKey != null && !dedupeKey.isEmpty() && cooldownTicks > 0L) {
            String fullKey = owner + "|" + dedupeKey;
            Long until = COOLDOWNS.get(fullKey);
            if (until != null && now < until) {
                return;
            }
            COOLDOWNS.put(fullKey, now + cooldownTicks);
            if (COOLDOWNS.size() > 2048) {
                COOLDOWNS.entrySet().removeIf(e -> now >= e.getValue());
            }
        }
        String stamped = text.length() > 88 ? text.substring(0, 88) : text;
        Deque<String> q = ALERTS.computeIfAbsent(owner, k -> new ArrayDeque<>());
        synchronized (q) {
            q.addLast(stamped);
            while (q.size() > MAX_ALERTS) {
                q.removeFirst();
            }
        }
    }

    public static List<String> snapshot(UUID owner) {
        Deque<String> q = ALERTS.get(owner);
        if (q == null) return List.of();
        synchronized (q) {
            return q.isEmpty() ? List.of() : new ArrayList<>(q);
        }
    }

    public static void removePlayer(UUID owner) {
        ALERTS.remove(owner);
        String prefix = owner + "|";
        COOLDOWNS.keySet().removeIf(k -> k.startsWith(prefix));
    }

    public static void clearAll() {
        ALERTS.clear();
        COOLDOWNS.clear();
    }
}
