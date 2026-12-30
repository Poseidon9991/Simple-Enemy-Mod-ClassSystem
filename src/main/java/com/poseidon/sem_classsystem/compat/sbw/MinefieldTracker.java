package com.poseidon.sem_classsystem.compat.sbw;

import com.atsuishio.superbwarfare.entity.projectile.Blu43Entity;
import com.atsuishio.superbwarfare.entity.projectile.ClaymoreEntity;
import com.atsuishio.superbwarfare.entity.projectile.Ptkm1rEntity;
import com.atsuishio.superbwarfare.entity.projectile.Tm62Entity;
import com.poseidon.sem_classsystem.faction.UnitClass;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.OwnableEntity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.level.Level;

import javax.annotation.Nullable;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

// Tracks active SBW mines per dimension (both AI-laid and player-placed) so allied
// ground vehicles route around friendly AT mines while hostile armor drives into them.
public final class MinefieldTracker {

    public static final int VEHICLE_AVOID_RADIUS = 4;
    public static final int INFANTRY_AVOID_RADIUS = 2;

    public record MineRecord(int x, int y, int z,
                             @Nullable UUID ownerUuid,
                             @Nullable String factionName,
                             boolean antiTank,
                             long placedAtTick) {}

    private static final Map<ResourceKey<Level>, Map<UUID, MineRecord>> MINES = new ConcurrentHashMap<>();

    private MinefieldTracker() {}

    public static boolean isSbwMine(@Nullable Entity entity) {
        return entity instanceof Tm62Entity
                || entity instanceof Ptkm1rEntity
                || entity instanceof Blu43Entity
                || entity instanceof ClaymoreEntity;
    }

    public static boolean isAntiTankMine(@Nullable Entity entity) {
        return entity instanceof Tm62Entity || entity instanceof Ptkm1rEntity;
    }

    public static void registerMine(Level level, Entity mine, @Nullable UUID ownerUuid,
                                    @Nullable UnitClass faction, boolean antiTank) {
        if (level == null || level.isClientSide() || mine == null) return;
        Map<UUID, MineRecord> dimMap = MINES.computeIfAbsent(level.dimension(), k -> new ConcurrentHashMap<>());
        dimMap.put(mine.getUUID(), new MineRecord(
                mine.getBlockX(), mine.getBlockY(), mine.getBlockZ(),
                ownerUuid, faction != null ? faction.name() : null,
                antiTank, level.getGameTime()));
    }

    // Reconciles live SBW mine entities from the shared per-level snapshot so
    // player-placed mines are tracked and detonated/picked-up mines are pruned.
    public static void syncLevelMines(ServerLevel level, List<Entity> liveMines) {
        ResourceKey<Level> dim = level.dimension();
        if (liveMines == null || liveMines.isEmpty()) {
            MINES.remove(dim);
            return;
        }
        Map<UUID, MineRecord> dimMap = MINES.computeIfAbsent(dim, k -> new ConcurrentHashMap<>());
        Set<UUID> aliveIds = new HashSet<>(liveMines.size() * 2);
        long now = level.getGameTime();
        for (Entity m : liveMines) {
            if (!m.isAlive()) continue;
            UUID id = m.getUUID();
            aliveIds.add(id);
            MineRecord existing = dimMap.get(id);
            if (existing != null
                    && existing.x == m.getBlockX()
                    && existing.y == m.getBlockY()
                    && existing.z == m.getBlockZ()) {
                continue;
            }
            UUID ownerUuid = existing != null ? existing.ownerUuid : null;
            String faction = existing != null ? existing.factionName : null;
            if (ownerUuid == null && m instanceof OwnableEntity ownable) {
                ownerUuid = ownable.getOwnerUUID();
                if (ownerUuid != null) {
                    Entity ownerEnt = level.getEntity(ownerUuid);
                    if (ownerEnt instanceof Player) {
                        faction = UnitClass.PMC_UNIT.name();
                    } else if (ownerEnt instanceof Mob ownerMob) {
                        UUID mobOwner = UnitCrewAdapter.getOwnerUuid(ownerMob);
                        if (mobOwner != null) ownerUuid = mobOwner;
                        UnitClass fc = UnitClass.of(ownerMob);
                        if (fc != null) faction = fc.name();
                    }
                }
            }
            dimMap.put(id, new MineRecord(
                    m.getBlockX(), m.getBlockY(), m.getBlockZ(),
                    ownerUuid, faction, isAntiTankMine(m), now));
        }
        dimMap.keySet().removeIf(id -> !aliveIds.contains(id));
    }

    public static boolean isFriendlyMineNear(Level level, int x, int y, int z,
                                             @Nullable UUID viewerOwnerUuid,
                                             @Nullable UnitClass viewerFaction,
                                             boolean forVehicle) {
        if (level == null) return false;
        Map<UUID, MineRecord> dimMap = MINES.get(level.dimension());
        if (dimMap == null || dimMap.isEmpty()) return false;
        String factionName = viewerFaction != null ? viewerFaction.name() : null;
        for (MineRecord rec : dimMap.values()) {
            if (isFriendlyMine(rec, viewerOwnerUuid, factionName, forVehicle)
                    && isWithinAvoidRadius(rec, x, y, z, forVehicle)) {
                return true;
            }
        }
        return false;
    }

    // Pure team-matching logic (JUnit-testable).
    public static boolean isFriendlyMine(MineRecord rec,
                                         @Nullable UUID viewerOwnerUuid,
                                         @Nullable String viewerFaction,
                                         boolean forVehicle) {
        if (rec == null) return false;
        if (forVehicle && !rec.antiTank) return false;
        if (rec.ownerUuid != null && viewerOwnerUuid != null) {
            return rec.ownerUuid.equals(viewerOwnerUuid);
        }
        if (rec.factionName != null && viewerFaction != null && rec.factionName.equals(viewerFaction)) {
            return true;
        }
        boolean mineFriendlySide = rec.ownerUuid != null || isAlliedPlayerSide(rec.factionName);
        boolean viewerFriendlySide = viewerOwnerUuid != null || isAlliedPlayerSide(viewerFaction);
        return mineFriendlySide && viewerFriendlySide;
    }

    private static boolean isAlliedPlayerSide(@Nullable String factionName) {
        return "PMC_UNIT".equals(factionName)
                || "BHQ_UNIT".equals(factionName)
                || "VDF_UNIT".equals(factionName);
    }

    // Pure spatial check (JUnit-testable).
    public static boolean isWithinAvoidRadius(MineRecord rec, int x, int y, int z, boolean forVehicle) {
        if (rec == null) return false;
        if (Math.abs(y - rec.y) > 2) return false;
        int r = forVehicle ? VEHICLE_AVOID_RADIUS : INFANTRY_AVOID_RADIUS;
        int dx = x - rec.x;
        int dz = z - rec.z;
        return dx * dx + dz * dz <= r * r;
    }

    public static void clearAll() {
        MINES.clear();
    }
}
