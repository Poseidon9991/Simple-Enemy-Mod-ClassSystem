package com.poseidon.sem_classsystem.client;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

// Tracks client-side fast-rope visual window when the local player triggers helicopter rappel
// so lit 3D fast-rope ribbons render immediately on the helicopter's doors.
public final class ClientRappelState {

    private static final Map<Integer, Long> HELI_ROPE_UNTIL = new ConcurrentHashMap<>();

    private ClientRappelState() {}

    public static void markHeliRappelling(int heliEntityId, long untilGameTime) {
        HELI_ROPE_UNTIL.put(heliEntityId, untilGameTime);
    }

    public static boolean isHeliRappelling(int heliEntityId, long gameTime) {
        Long until = HELI_ROPE_UNTIL.get(heliEntityId);
        if (until == null) return false;
        if (gameTime > until) {
            HELI_ROPE_UNTIL.remove(heliEntityId);
            return false;
        }
        return true;
    }

    public static void clear() {
        HELI_ROPE_UNTIL.clear();
    }
}
