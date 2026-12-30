// Client-only - synchronized Type-95 Imperial Aerial Mage barrier,
// flight, spell-bullet, and Explosion Formula state.
package com.poseidon.sem_classsystem.client;

import com.poseidon.sem_classsystem.SemClassSystem;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.client.event.ClientPlayerNetworkEvent;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.fml.common.Mod;

import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;

@Mod.EventBusSubscriber(modid = SemClassSystem.MODID, bus = Mod.EventBusSubscriber.Bus.FORGE, value = Dist.CLIENT)
public final class ClientTanyaState {

    public static final class BarrierImpact {
        public final float dirX;
        public final float dirY;
        public final float dirZ;
        public final float intensity;
        public final long startMs;

        public BarrierImpact(float dirX, float dirY, float dirZ, float intensity, long startMs) {
            this.dirX = dirX;
            this.dirY = dirY;
            this.dirZ = dirZ;
            this.intensity = intensity;
            this.startMs = startMs;
        }
    }

    public static final class Entry {
        public boolean barrierActive;
        public boolean infusionActive;
        public boolean flying;
        public boolean boostActive;
        public int manaTicks;
        public int maxManaTicks;
        public long lastHitTimeMs;
        public final List<BarrierImpact> barrierImpacts = new CopyOnWriteArrayList<>();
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

    public static void addBarrierImpact(int entityId, float dirX, float dirY, float dirZ, float intensity) {
        Entry e = STATES.get(entityId);
        if (e == null) {
            return;
        }
        long now = System.currentTimeMillis();
        float lenSq = dirX * dirX + dirY * dirY + dirZ * dirZ;
        if (lenSq > 1.0E-5F) {
            float inv = (float) (1.0D / Math.sqrt(lenSq));
            dirX *= inv;
            dirY *= inv;
            dirZ *= inv;
        } else {
            dirX = 0.0F;
            dirY = 0.25F;
            dirZ = 0.97F;
        }
        e.lastHitTimeMs = now;
        e.barrierImpacts.removeIf(imp -> now - imp.startMs > 680L);
        while (e.barrierImpacts.size() >= 10) {
            e.barrierImpacts.remove(0);
        }
        e.barrierImpacts.add(new BarrierImpact(dirX, dirY, dirZ, intensity, now));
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

    // Fast render-thread check: true only if at least one entity has active casting,
    // mana-bullet infusion, or an unexpired barrier impact flash.
    public static boolean hasAnyWorldVisual(long nowMs) {
        if (anyActiveCaster) {
            return true;
        }
        if (STATES.isEmpty()) {
            return false;
        }
        for (Entry e : STATES.values()) {
            if (e.barrierActive && e.manaTicks > 0 && !e.barrierImpacts.isEmpty()) {
                for (BarrierImpact imp : e.barrierImpacts) {
                    if (nowMs - imp.startMs <= 650L) {
                        return true;
                    }
                }
            }
        }
        return false;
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
