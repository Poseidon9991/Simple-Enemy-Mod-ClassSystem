// Compat package - alliance and auto-turret target-filtering helpers for PMC/BHQ/VDF/friendly faction units
package com.poseidon.sem_classsystem.compat;

import com.poseidon.sem_classsystem.entity.VdfUnitEntity;
import com.poseidon.sem_classsystem.world.DepotSavedData;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.OwnableEntity;
import net.minecraft.world.entity.TraceableEntity;
import net.minecraft.world.entity.monster.Enemy;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.level.Level;
import net.minecraft.world.scores.Team;
import net.nekoyuni.SimpleEnemyMod.config.common.FactionsConfig;
import net.nekoyuni.SimpleEnemyMod.entity.unit.PmcUnitEntity;
import net.nekoyuni.SimpleEnemyMod.entity.unit.RUunitEntity;
import net.nekoyuni.SimpleEnemyMod.entity.unit.USunitEntity;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

// PmcUnitEntity (and BhqUnitEntity, which extends it), USunitEntity, and RUunitEntity inherit
// from Monster -> Enemy, causing auto-turrets, radars, and SAMs in Superb Warfare, Ultima Ratio,
// and SBW Helldivers to treat friendly units (and their vehicles/missiles) as hostile mobs.
// Kept free of soft-dep imports so it safely loads whether or not those mods are installed.
public final class TurretAllyCompat {

    public static final String NBT_ATTACK_VEHICLE_ID = "semcs_attack_vehicle_id";

    private static final class OwnerOrderCache {
        final int levelIdentity;
        final long tickBucket;
        final int[] targetIds;
        final int[] vehicleIds;

        OwnerOrderCache(int levelIdentity, long tickBucket, int[] targetIds, int[] vehicleIds) {
            this.levelIdentity = levelIdentity;
            this.tickBucket = tickBucket;
            this.targetIds = targetIds;
            this.vehicleIds = vehicleIds;
        }
    }

    private static final Map<Integer, OwnerOrderCache> OWNER_ORDER_CACHE = new ConcurrentHashMap<>();

    private TurretAllyCompat() {
    }

    // True when attacker (a PMC unit, its vehicle/crew, or a projectile owned by it) has an
    // explicit commander attack order targeting victim (or victim's vehicle / crewmate).
    public static boolean isExplicitAttackTarget(@Nullable Entity attacker, @Nullable Entity victim) {
        if (attacker == null || victim == null || attacker == victim) {
            return false;
        }
        if (attacker.getVehicle() != null && attacker.getVehicle() == victim.getVehicle()) {
            return false;
        }
        return isExplicitAttackTargetDepth(attacker, victim, 0);
    }

    private static boolean isExplicitAttackTargetDepth(Entity attacker, Entity victim, int depth) {
        if (depth > 3) return false;
        if (attacker instanceof PmcUnitEntity pmc) {
            return pmcTargetsEntity(pmc, victim);
        }
        if (attacker instanceof Player player) {
            return playerOrderedAttackOn(player, victim);
        }
        if (attacker instanceof TraceableEntity proj) {
            Entity owner = proj.getOwner();
            if (owner != null && owner != attacker) {
                return isExplicitAttackTargetDepth(owner, victim, depth + 1);
            }
        }
        if (!attacker.getPassengers().isEmpty()) {
            for (Entity p : attacker.getPassengers()) {
                if (p instanceof PmcUnitEntity pmc && pmcTargetsEntity(pmc, victim)) {
                    return true;
                }
                if (p instanceof Player player && playerOrderedAttackOn(player, victim)) {
                    return true;
                }
            }
        }
        if (attacker.getVehicle() != null && attacker.getVehicle() != victim) {
            for (Entity p : attacker.getVehicle().getPassengers()) {
                if (p != attacker && p instanceof PmcUnitEntity pmc && pmcTargetsEntity(pmc, victim)) {
                    return true;
                }
                if (p != attacker && p instanceof Player player && playerOrderedAttackOn(player, victim)) {
                    return true;
                }
            }
        }
        return false;
    }

    // Allows the commanding player (e.g. sitting in a Mamba / AA / fighter) to lock and engage an
    // allied target while one of their own PMC units has an active ATTACK_THAT_TARGET order on it.
    // Works on both server and client because PmcUnitEntity syncs OWNER_UUID, ORDER_TYPE_ID, and ATTACK_TARGET_ID.
    private static boolean playerOrderedAttackOn(Player player, Entity victim) {
        Level level = player.level();
        if (level == null) return false;
        if (player.getVehicle() != null && (victim == player.getVehicle() || victim.getVehicle() == player.getVehicle())) {
            return false;
        }
        int levelId = System.identityHashCode(level);
        long bucket = level.getGameTime() / 10L;
        OwnerOrderCache cache = OWNER_ORDER_CACHE.get(player.getId());
        if (cache == null || cache.levelIdentity != levelId || cache.tickBucket != bucket) {
            if (OWNER_ORDER_CACHE.size() > 64) {
                OWNER_ORDER_CACHE.clear();
            }
            UUID playerUuid = player.getUUID();
            List<Integer> tids = new ArrayList<>(4);
            List<Integer> vids = new ArrayList<>(4);
            for (PmcUnitEntity pmc : level.getEntitiesOfClass(
                    PmcUnitEntity.class, player.getBoundingBox().inflate(512.0D),
                    u -> u.isAlive() && playerUuid.equals(u.getOwnerUUID()))) {
                if (pmc.getOrder() == net.nekoyuni.SimpleEnemyMod.entity.ai.orders.OrderType.ATTACK_THAT_TARGET) {
                    int tid = pmc.getAttackTargetId();
                    if (tid >= 0) tids.add(tid);
                }
                if (!level.isClientSide && pmc.getPersistentData().contains(NBT_ATTACK_VEHICLE_ID)) {
                    int vid = pmc.getPersistentData().getInt(NBT_ATTACK_VEHICLE_ID);
                    if (vid >= 0) vids.add(vid);
                }
            }
            int[] tArr = new int[tids.size()];
            for (int i = 0; i < tids.size(); i++) tArr[i] = tids.get(i);
            int[] vArr = new int[vids.size()];
            for (int i = 0; i < vids.size(); i++) vArr[i] = vids.get(i);
            cache = new OwnerOrderCache(levelId, bucket, tArr, vArr);
            OWNER_ORDER_CACHE.put(player.getId(), cache);
        }
        if (cache.targetIds.length == 0 && cache.vehicleIds.length == 0) {
            return false;
        }
        for (int tid : cache.targetIds) {
            if (entityOrPassengersOrVehicleMatches(victim, tid)) return true;
        }
        for (int vid : cache.vehicleIds) {
            if (matchesId(victim, vid)) return true;
            if (victim.getVehicle() != null && matchesId(victim.getVehicle(), vid)) return true;
        }
        return false;
    }

    private static boolean entityOrPassengersOrVehicleMatches(Entity victim, int id) {
        if (matchesId(victim, id)) return true;
        Entity victimVeh = victim.getVehicle();
        if (victimVeh != null) {
            if (matchesId(victimVeh, id)) return true;
            for (Entity mate : victimVeh.getPassengers()) {
                if (matchesId(mate, id)) return true;
            }
        }
        if (!victim.getPassengers().isEmpty()) {
            for (Entity p : victim.getPassengers()) {
                if (matchesId(p, id)) return true;
            }
        }
        return false;
    }

    private static boolean pmcTargetsEntity(PmcUnitEntity pmc, Entity victim) {
        if (!pmc.isAlive()) return false;
        if (pmc.getVehicle() != null && (victim == pmc.getVehicle() || victim.getVehicle() == pmc.getVehicle())) {
            return false;
        }
        int targetId = -1;
        if (pmc.getOrder() == net.nekoyuni.SimpleEnemyMod.entity.ai.orders.OrderType.ATTACK_THAT_TARGET) {
            targetId = pmc.getAttackTargetId();
        }
        int targetVehId = pmc.getPersistentData().contains(NBT_ATTACK_VEHICLE_ID)
                ? pmc.getPersistentData().getInt(NBT_ATTACK_VEHICLE_ID)
                : -1;
        if (targetId < 0 && targetVehId < 0) return false;
        if (matchesId(victim, targetId) || matchesId(victim, targetVehId)) {
            return true;
        }
        Entity victimVeh = victim.getVehicle();
        if (victimVeh != null) {
            if (matchesId(victimVeh, targetId) || matchesId(victimVeh, targetVehId)) {
                return true;
            }
            for (Entity mate : victimVeh.getPassengers()) {
                if (matchesId(mate, targetId)) {
                    return true;
                }
            }
        }
        if (!victim.getPassengers().isEmpty()) {
            for (Entity p : victim.getPassengers()) {
                if (matchesId(p, targetId)) {
                    return true;
                }
            }
        }
        return false;
    }

    private static boolean matchesId(Entity e, int id) {
        return id >= 0 && e.getId() == id;
    }

    public static boolean isFriendlyConfigUnit(@Nullable Entity entity) {
        if (entity instanceof VdfUnitEntity) return true;
        if (entity instanceof USunitEntity) {
            try {
                return Boolean.TRUE.equals(FactionsConfig.US_UNITS_FRIENDLY.get());
            } catch (Throwable ignored) {
                return false;
            }
        }
        if (entity instanceof RUunitEntity) {
            try {
                return Boolean.TRUE.equals(FactionsConfig.RU_UNITS_FRIENDLY.get());
            } catch (Throwable ignored) {
                return false;
            }
        }
        return false;
    }

    // Symmetric alliance check injected into Entity#isAlliedTo(Entity).
    // Never calls Entity#isAlliedTo to avoid recursion; only compares owners and scoreboard Teams.
    public static boolean isAlliedPair(@Nullable Entity a, @Nullable Entity b) {
        if (a == null || b == null || a == b) {
            return false;
        }
        if (isExplicitAttackTarget(a, b) || isExplicitAttackTarget(b, a)) {
            return false;
        }
        if (a instanceof PmcUnitEntity unit) {
            return isUnitAlliedTo(unit, b);
        }
        if (b instanceof PmcUnitEntity unit) {
            return isUnitAlliedTo(unit, a);
        }
        if (isFriendlyConfigUnit(a)) {
            return b instanceof Player || isFriendlyConfigUnit(b);
        }
        if (isFriendlyConfigUnit(b)) {
            return a instanceof Player || isFriendlyConfigUnit(a);
        }
        return false;
    }

    // Checks whether target (a unit, player, vehicle carrying friendly crew, or projectile fired by one)
    // is friendly to a player/team identified by ownerUuid / ownerTeam.
    public static boolean isFriendlyToOwner(@Nullable Level level, @Nullable UUID ownerUuid,
                                            @Nullable Team ownerTeam, @Nullable Entity target) {
        if (target == null) return false;
        if (target instanceof Player p) {
            if (ownerUuid != null && ownerUuid.equals(p.getUUID())) return true;
            if (ownerUuid != null && level instanceof ServerLevel sl
                    && DepotSavedData.canAccess(sl, ownerUuid, p.getUUID())) {
                return true;
            }
            return ownerTeam != null && p.getTeam() != null && ownerTeam.isAlliedTo(p.getTeam());
        }
        if (target instanceof PmcUnitEntity unit) {
            return areOwnersCompatible(unit, ownerUuid, ownerTeam);
        }
        if (isFriendlyConfigUnit(target)) {
            return true;
        }
        if (target instanceof TraceableEntity traceable) {
            Entity projOwner = traceable.getOwner();
            if (projOwner != null && projOwner != target
                    && isFriendlyToOwner(level, ownerUuid, ownerTeam, projOwner)) {
                return true;
            }
        }
        if (target instanceof OwnableEntity ownable && !(target instanceof Enemy)) {
            UUID ownId = ownable.getOwnerUUID();
            if (ownId != null) {
                if (ownerUuid != null && ownerUuid.equals(ownId)) return true;
                if (ownerUuid != null && level instanceof ServerLevel sl
                        && DepotSavedData.canAccess(sl, ownerUuid, ownId)) {
                    return true;
                }
            }
        }
        if (!target.getPassengers().isEmpty()) {
            for (Entity p : target.getPassengers()) {
                if (isFriendlyToOwner(level, ownerUuid, ownerTeam, p)) {
                    return true;
                }
            }
        }
        return false;
    }

    // Returns true if an auto-turret / autonomous stratagem (or its owner) should not target entity.
    public static boolean shouldTurretIgnore(@Nullable Entity turretOrOwner, @Nullable Entity target) {
        if (target == null) return false;
        if (isExplicitAttackTarget(turretOrOwner, target)) return false;
        if (target instanceof PmcUnitEntity unit) {
            return shouldTurretIgnoreUnit(turretOrOwner, unit);
        }
        if (isFriendlyConfigUnit(target)) {
            if (turretOrOwner == null) return true;
            if (turretOrOwner instanceof Player || turretOrOwner instanceof PmcUnitEntity
                    || isFriendlyConfigUnit(turretOrOwner)
                    || (turretOrOwner instanceof OwnableEntity && !(turretOrOwner instanceof Enemy))) {
                return true;
            }
            return true;
        }
        if (!target.getPassengers().isEmpty()) {
            for (Entity p : target.getPassengers()) {
                if (p instanceof PmcUnitEntity unit && shouldTurretIgnoreUnit(turretOrOwner, unit)) {
                    return true;
                }
                if (isFriendlyConfigUnit(p)) {
                    return true;
                }
            }
        }
        if (target instanceof TraceableEntity traceable) {
            Entity projOwner = traceable.getOwner();
            if (projOwner != null && projOwner != target
                    && shouldTurretIgnore(turretOrOwner, projOwner)) {
                return true;
            }
        }
        return false;
    }

    private static boolean shouldTurretIgnoreUnit(@Nullable Entity turretOrOwner, PmcUnitEntity unit) {
        if (turretOrOwner == null) {
            return true;
        }
        if (turretOrOwner instanceof Player
                || turretOrOwner instanceof OwnableEntity
                || turretOrOwner instanceof PmcUnitEntity
                || isFriendlyConfigUnit(turretOrOwner)) {
            return isUnitAlliedTo(unit, turretOrOwner);
        }
        Team otherTeam = turretOrOwner.getTeam();
        if (otherTeam != null) {
            Team unitTeam = resolveUnitTeam(unit);
            if (unitTeam != null) {
                return unitTeam.isAlliedTo(otherTeam);
            }
        }
        return true;
    }

    private static boolean isUnitAlliedTo(PmcUnitEntity unit, Entity other) {
        if (other instanceof PmcUnitEntity otherUnit) {
            return areOwnersCompatible(unit, otherUnit.getOwnerUUID(), resolveUnitTeam(otherUnit));
        }
        if (isFriendlyConfigUnit(other)) {
            return true;
        }
        if (other instanceof Player player) {
            return areOwnersCompatible(unit, player.getUUID(), player.getTeam());
        }
        if (other instanceof OwnableEntity ownable && !(other instanceof Enemy)) {
            UUID otherOwnerId = ownable.getOwnerUUID();
            Team otherTeam = other.getTeam();
            if (otherTeam == null && otherOwnerId != null && unit.level() != null) {
                Player otherOwner = unit.level().getPlayerByUUID(otherOwnerId);
                if (otherOwner != null) {
                    otherTeam = otherOwner.getTeam();
                }
            }
            return areOwnersCompatible(unit, otherOwnerId, otherTeam);
        }
        return false;
    }

    private static boolean areOwnersCompatible(PmcUnitEntity unit,
                                               @Nullable UUID otherOwnerId,
                                               @Nullable Team otherTeam) {
        UUID unitOwnerId = unit.getOwnerUUID();
        if (unitOwnerId == null || otherOwnerId == null) {
            return true;
        }
        if (unitOwnerId.equals(otherOwnerId)) {
            return true;
        }
        if (unit.level() instanceof ServerLevel sl
                && DepotSavedData.canAccess(sl, unitOwnerId, otherOwnerId)) {
            return true;
        }
        Team unitTeam = resolveUnitTeam(unit);
        if (unitTeam != null && otherTeam != null) {
            return unitTeam.isAlliedTo(otherTeam);
        }
        // Unrelated players with no scoreboard team still default-allow unless opposing teams
        return unitTeam == null || otherTeam == null;
    }

    private static @Nullable Team resolveUnitTeam(PmcUnitEntity unit) {
        Team team = unit.getTeam();
        if (team != null) {
            return team;
        }
        UUID ownerId = unit.getOwnerUUID();
        if (ownerId == null || unit.level() == null) {
            return null;
        }
        Player owner = unit.level().getPlayerByUUID(ownerId);
        return owner != null ? owner.getTeam() : null;
    }
}
