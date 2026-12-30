package com.poseidon.sem_classsystem.world;

import com.poseidon.sem_classsystem.compat.SemcsCurios;
import com.poseidon.sem_classsystem.item.NvgMode;
import com.poseidon.sem_classsystem.network.PacketToggleNvg;
import com.poseidon.sem_classsystem.registry.SemcsRegistries;
import net.minecraft.resources.ResourceKey;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.Vec3;
import net.minecraftforge.fml.ModList;

import javax.annotation.Nullable;
import java.util.Iterator;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

// Tracks active tactical smoke clouds (SBW M18 grenades, vehicle smoke decoys,
// Medic tactical smoke) per dimension and evaluates ray-vs-sphere LoS occlusion.
// Pure core class (zero SBW imports) so soft-dep isolation stays intact.
public final class SmokeVision {

    private static final int MAX_CLOUDS_PER_DIM = 64;
    // Point-blank contact inside or right next to smoke stays visible.
    public static final double POINT_BLANK_DIST_SQ = 4.0D * 4.0D;

    public record SmokeCloud(double x, double y, double z, double radiusSq, long expiresAtTick) {
        public boolean isExpired(long now) {
            return now > this.expiresAtTick;
        }
    }

    private static final Map<ResourceKey<Level>, Map<String, SmokeCloud>> CLOUDS = new ConcurrentHashMap<>();

    private SmokeVision() {}

    public static void registerCloud(Level level, String key, Vec3 center, double radius, int durationTicks) {
        if (level == null || level.isClientSide() || key == null || center == null || radius <= 0.0D || durationTicks <= 0) {
            return;
        }
        long now = level.getGameTime();
        Map<String, SmokeCloud> dimMap = CLOUDS.computeIfAbsent(level.dimension(), k -> new ConcurrentHashMap<>());
        if (dimMap.size() >= MAX_CLOUDS_PER_DIM && !dimMap.containsKey(key)) {
            pruneExpired(dimMap, now);
            if (dimMap.size() >= MAX_CLOUDS_PER_DIM) {
                evictOldest(dimMap);
            }
        }
        dimMap.put(key, new SmokeCloud(center.x, center.y, center.z, radius * radius, now + durationTicks));
    }

    public static boolean isBlockedBySmoke(Level level, Vec3 from, Vec3 to) {
        if (level == null || from == null || to == null) return false;
        if (from.distanceToSqr(to) <= POINT_BLANK_DIST_SQ) return false;
        Map<String, SmokeCloud> dimMap = CLOUDS.get(level.dimension());
        if (dimMap == null || dimMap.isEmpty()) return false;
        long now = level.getGameTime();
        boolean blocked = false;
        Iterator<Map.Entry<String, SmokeCloud>> it = dimMap.entrySet().iterator();
        while (it.hasNext()) {
            SmokeCloud c = it.next().getValue();
            if (c.isExpired(now)) {
                it.remove();
                continue;
            }
            if (!blocked && segmentIntersectsSphere(
                    from.x, from.y, from.z, to.x, to.y, to.z,
                    c.x, c.y, c.z, c.radiusSq)) {
                blocked = true;
            }
        }
        return blocked;
    }

    // Convenience check: returns true if smoke blocks viewer from seeing target
    // (bypassed when viewer has active FLIR Infrared or Smart Tactical optics).
    public static boolean isVisionBlocked(@Nullable LivingEntity viewer, @Nullable LivingEntity target) {
        if (viewer == null || target == null || viewer.level().isClientSide()) return false;
        if (hasThermalSight(viewer)) return false;
        return isBlockedBySmoke(viewer.level(), viewer.getEyePosition(), target.getEyePosition());
    }

    public static boolean hasThermalSight(@Nullable LivingEntity viewer) {
        if (viewer == null) return false;
        if (viewer.getPersistentData().getBoolean(PacketToggleNvg.TAG_NVG_OFF)) {
            return false;
        }
        ItemStack head = viewer.getItemBySlot(EquipmentSlot.HEAD);
        if (isThermalOpticStack(head)) {
            return true;
        }
        if (ModList.get() != null && ModList.get().isLoaded("curios")) {
            NvgMode mode = SemcsCurios.getEquippedNvgMode(viewer);
            return mode == NvgMode.INFRARED || mode == NvgMode.SMART;
        }
        return false;
    }

    private static boolean isThermalOpticStack(ItemStack stack) {
        if (stack.isEmpty()) return false;
        return stack.is(SemcsRegistries.NVG_INFRARED.get())
                || stack.is(SemcsRegistries.NVG_SMART.get());
    }

    // Pure 3D line-segment vs sphere intersection (distance from sphere center C to closest point on AB <= R).
    public static boolean segmentIntersectsSphere(double ax, double ay, double az,
                                                  double bx, double by, double bz,
                                                  double cx, double cy, double cz,
                                                  double radiusSq) {
        if (radiusSq <= 0.0D) return false;
        double dx = bx - ax;
        double dy = by - ay;
        double dz = bz - az;
        double lenSq = dx * dx + dy * dy + dz * dz;
        double t;
        if (lenSq <= 1.0E-9D) {
            t = 0.0D;
        } else {
            t = ((cx - ax) * dx + (cy - ay) * dy + (cz - az) * dz) / lenSq;
            if (t < 0.0D) t = 0.0D;
            else if (t > 1.0D) t = 1.0D;
        }
        double px = (ax + t * dx) - cx;
        double py = (ay + t * dy) - cy;
        double pz = (az + t * dz) - cz;
        return (px * px + py * py + pz * pz) <= radiusSq;
    }

    public static void clearAll() {
        CLOUDS.clear();
    }

    private static void pruneExpired(Map<String, SmokeCloud> dimMap, long now) {
        dimMap.entrySet().removeIf(e -> e.getValue().isExpired(now));
    }

    private static void evictOldest(Map<String, SmokeCloud> dimMap) {
        String oldestKey = null;
        long oldestExpiry = Long.MAX_VALUE;
        for (Map.Entry<String, SmokeCloud> e : dimMap.entrySet()) {
            if (e.getValue().expiresAtTick < oldestExpiry) {
                oldestExpiry = e.getValue().expiresAtTick;
                oldestKey = e.getKey();
            }
        }
        if (oldestKey != null) {
            dimMap.remove(oldestKey);
        }
    }
}
