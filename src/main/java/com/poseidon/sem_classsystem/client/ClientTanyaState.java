// Client-only - synchronized Type-95 Imperial Aerial Mage barrier,
// flight, spell-bullet, and Explosion Formula state.
package com.poseidon.sem_classsystem.client;

import com.poseidon.sem_classsystem.SemClassSystem;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.client.event.ClientPlayerNetworkEvent;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.fml.common.Mod;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

@Mod.EventBusSubscriber(modid = SemClassSystem.MODID, bus = Mod.EventBusSubscriber.Bus.FORGE, value = Dist.CLIENT)
public final class ClientTanyaState {

    public static final class Entry {
        public boolean barrierActive;
        public boolean infusionActive;
        public boolean flying;
        public boolean boostActive;
        public int manaTicks;
        public int maxManaTicks;
        public long lastHitTimeMs;
        public int artilleryCastTicks;
        public int artilleryCastMax = 60;
        public boolean artilleryArmed;
        public int artilleryCooldownTicks;
        public long lastSyncTimeMs;
        public long lastArmedTimeMs;
        // Client-side render smoothing so 3rd-person casting mandalas never snap or jitter
        public float smoothFwdX;
        public float smoothFwdY;
        public float smoothFwdZ;
        public boolean hasSmoothFwd;
        public long lastRenderMs;
        public float lastCastProgress;
    }

    private static final Map<Integer, Entry> STATES = new ConcurrentHashMap<>();
    private static volatile boolean anyActiveCaster = false;
    private static volatile boolean anyFlyer = false;

    private ClientTanyaState() {
    }

    public static void update(int entityId, boolean barrierActive, boolean infusionActive,
                              boolean flying, boolean boostActive, int manaTicks, int maxManaTicks, boolean hitFlash,
                              int artilleryCastTicks, int artilleryCastMax,
                              boolean artilleryArmed, int artilleryCooldownTicks) {
        boolean inactive = !barrierActive && !infusionActive && !flying && !boostActive
                && artilleryCastTicks <= 0 && !artilleryArmed && artilleryCooldownTicks <= 0;
        if (inactive) {
            STATES.remove(entityId);
            recomputeFlags();
            return;
        }
        Entry e = STATES.computeIfAbsent(entityId, id -> new Entry());
        boolean wasArmed = e.artilleryArmed;
        int prevCast = e.artilleryCastTicks;
        e.barrierActive = barrierActive;
        e.infusionActive = infusionActive;
        e.flying = flying;
        e.boostActive = boostActive;
        e.manaTicks = Math.max(0, manaTicks);
        e.maxManaTicks = Math.max(1, maxManaTicks);
        e.artilleryCastTicks = Math.max(0, artilleryCastTicks);
        e.artilleryCastMax = Math.max(1, artilleryCastMax);
        e.artilleryArmed = artilleryArmed;
        e.artilleryCooldownTicks = Math.max(0, artilleryCooldownTicks);
        e.lastSyncTimeMs = System.currentTimeMillis();
        if (e.artilleryCastTicks <= 0 || e.artilleryCastTicks > prevCast + 4) {
            e.lastCastProgress = 0.0F;
        }
        if (!e.artilleryArmed && e.artilleryCastTicks <= 0) {
            e.hasSmoothFwd = false;
        }
        if (!wasArmed && artilleryArmed) {
            e.lastArmedTimeMs = e.lastSyncTimeMs;
        }
        if (hitFlash) {
            e.lastHitTimeMs = System.currentTimeMillis();
        }
        recomputeFlags();
    }

    private static void recomputeFlags() {
        boolean caster = false;
        boolean flyer = false;
        for (Entry s : STATES.values()) {
            if (s.flying) {
                flyer = true;
            }
            if ((s.infusionActive && s.manaTicks > 0) || s.artilleryArmed || s.artilleryCastTicks > 0) {
                caster = true;
            }
            if (caster && flyer) {
                break;
            }
        }
        anyActiveCaster = caster;
        anyFlyer = flyer;
    }

    public static boolean hasAnyState() {
        return !STATES.isEmpty();
    }

    public static boolean hasAnyActiveCaster() {
        return anyActiveCaster;
    }

    public static boolean hasAnyFlyer() {
        return anyFlyer;
    }

    public static boolean isCasterActive(int entityId) {
        if (!anyActiveCaster) {
            return false;
        }
        Entry e = STATES.get(entityId);
        return e != null && ((e.infusionActive && e.manaTicks > 0)
                || e.artilleryArmed || e.artilleryCastTicks > 0);
    }

    public static Entry get(int entityId) {
        return STATES.get(entityId);
    }

    public static boolean isBarrierActive(int entityId) {
        Entry e = STATES.get(entityId);
        return e != null && e.barrierActive && e.manaTicks > 0;
    }

    public static boolean isInfusionActive(int entityId) {
        Entry e = STATES.get(entityId);
        return e != null && e.infusionActive && e.manaTicks > 0;
    }

    public static boolean isFlying(int entityId) {
        Entry e = STATES.get(entityId);
        return e != null && e.flying;
    }

    public static boolean isBoostActive(int entityId) {
        Entry e = STATES.get(entityId);
        return e != null && e.boostActive;
    }

    @SubscribeEvent
    public static void onClientLogout(ClientPlayerNetworkEvent.LoggingOut event) {
        STATES.clear();
        anyActiveCaster = false;
        anyFlyer = false;
    }
}
