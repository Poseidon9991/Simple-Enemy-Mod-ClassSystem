// Entity.ai package - owned units automatically rally to clear active raids
package com.poseidon.sem_classsystem.entity.ai;

import com.poseidon.sem_classsystem.faction.WeaponClass;
import com.poseidon.sem_classsystem.faction.WeaponClassSupport;
import com.poseidon.sem_classsystem.world.RaidSavedData;
import com.poseidon.sem_classsystem.world.RaidSavedData.RaidRecord;
import net.minecraft.core.BlockPos;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.ai.goal.Goal;
import net.minecraft.world.entity.raid.Raid;
import net.minecraft.world.entity.raid.Raider;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import net.nekoyuni.SimpleEnemyMod.entity.ai.orders.OrderType;
import net.nekoyuni.SimpleEnemyMod.entity.unit.AbstractUnit;
import net.nekoyuni.SimpleEnemyMod.entity.unit.PmcUnitEntity;
import net.nekoyuni.SimpleEnemyMod.entity.unit.util.SoldierState;

import javax.annotation.Nullable;
import java.util.EnumSet;
import java.util.List;
import java.util.Map;
import java.util.UUID;

// Autonomous raid response for owned units (PMC & BHQ):
// While a Night Raid (RaidSavedData) or vanilla Pillager Raid is active near
// the owner's base, owned units automatically acquire the nearest raider and
// advance (via 24-block intermediate waypoints so long-range pathing never
// stalls) to wipe them out without requiring player orders.
//
// Once a unit closes within weapon range with clear line of sight, this goal
// yields Flag.MOVE so SEM's tactical combat / melee / cover AI takes over, and
// immediately re-engages if the raider hides, dies, or moves out of range.
// Duty NBT (Guard Post, Patrol, Route, Fly Patrol) and OrderType are NEVER
// overwritten, so units return to their previous posts once the raid ends.
public class UnitRaidDefenseGoal extends Goal {

    private static final double NIGHT_RAID_RALLY_RANGE_SQ = 192.0D * 192.0D;
    private static final double VANILLA_RAID_RALLY_RANGE_SQ = 160.0D * 160.0D;
    private static final double VANILLA_RAIDER_SCAN_RADIUS = 96.0D;
    private static final double IMMEDIATE_THREAT_RANGE_SQ = 10.0D * 10.0D;
    private static final double MOVE_SPEED = 1.18D;

    private final PmcUnitEntity unit;
    @Nullable
    private LivingEntity targetRaider;
    @Nullable
    private Vec3 targetPos;
    private int scanCooldown = 0;
    private int repathCooldown = 0;

    public UnitRaidDefenseGoal(PmcUnitEntity unit) {
        this.unit = unit;
        this.setFlags(EnumSet.of(Flag.MOVE));
    }

    /**
     * Lightweight check used by UnitChunkDutyGoal, UnitSleepGoal, and TanyaFlightEvents
     * to know whether this owned unit should pause routine duties/sleep for raid defense.
     */
    public static boolean isRaidActiveFor(PmcUnitEntity unit) {
        if (unit.level().isClientSide || !unit.isAlive()) {
            return false;
        }
        UUID ownerId = unit.getOwnerUUID();
        if (ownerId == null || unit.getOrder() == OrderType.CEASE_FIRE) {
            return false;
        }
        if (!(unit.level() instanceof ServerLevel level)) {
            return false;
        }
        if (findRelevantNightRaid(level, unit, ownerId) != null) {
            return true;
        }
        return findRelevantVanillaRaid(level, unit, ownerId) != null;
    }

    /**
     * Returns the nearest active raider (or tracked raider position) for aerial mage units
     * to scramble toward when raiders are outside normal sensing range.
     */
    @Nullable
    public static Vec3 activeRaidRallyPos(PmcUnitEntity unit) {
        if (!isRaidActiveFor(unit) || !(unit.level() instanceof ServerLevel level)) {
            return null;
        }
        if (unit.getHealth() < unit.getMaxHealth() * 0.30F) {
            return null;
        }
        RaidTarget found = resolveRaidTarget(level, unit, unit.getOwnerUUID());
        return found == null ? null : found.pos;
    }

    @Override
    public boolean canUse() {
        if (this.unit.level().isClientSide || !this.unit.isAlive() || this.unit.isPassenger()) {
            return false;
        }
        UUID ownerId = this.unit.getOwnerUUID();
        OrderType ord = this.unit.getOrder();
        if (ownerId == null || ord == OrderType.CEASE_FIRE
                || ord == OrderType.HOLD_POSITION || ord == OrderType.MOVE_TO_POSITION) {
            return false;
        }
        // Let UnitWoundedGoal / medics handle critically wounded units.
        if (this.unit.getHealth() < this.unit.getMaxHealth() * 0.30F) {
            return false;
        }
        if (--this.scanCooldown > 0) {
            return false;
        }
        this.scanCooldown = 10;

        if (!(this.unit.level() instanceof ServerLevel level)) {
            return false;
        }
        RaidTarget found = resolveRaidTarget(level, this.unit, ownerId);
        if (found == null) {
            return false;
        }

        if (this.unit.isSleeping()) {
            this.unit.stopSleeping();
        }

        // Acquire the raider even if we're already close enough to shoot from here.
        assignTargetIfAppropriate(found.entity);

        // If we already have line of sight to a live raider within weapon range,
        // yield Flag.MOVE so SEM's normal gun/melee/tactical movement runs freely.
        LivingEntity curTarget = this.unit.getTarget();
        if (curTarget != null && curTarget.isAlive() && isRaiderEntity(curTarget, level, ownerId)) {
            double engageDistSq = engageDistanceSq(this.unit);
            if (this.unit.distanceToSqr(curTarget) <= engageDistSq
                    && this.unit.getSensing().hasLineOfSight(curTarget)) {
                return false;
            }
        }

        this.targetRaider = found.entity;
        this.targetPos = found.pos;
        return true;
    }

    @Override
    public boolean canContinueToUse() {
        OrderType ord = this.unit.getOrder();
        if (!this.unit.isAlive() || this.unit.isPassenger() || ord == OrderType.CEASE_FIRE
                || ord == OrderType.HOLD_POSITION || ord == OrderType.MOVE_TO_POSITION) {
            return false;
        }
        if (this.unit.getHealth() < this.unit.getMaxHealth() * 0.30F) {
            return false;
        }
        if (!(this.unit.level() instanceof ServerLevel level)) {
            return false;
        }
        UUID ownerId = this.unit.getOwnerUUID();
        if (ownerId == null) {
            return false;
        }

        // Refresh target periodically to track moving raiders or switch when one dies.
        if (--this.scanCooldown <= 0 || (this.targetRaider != null && !this.targetRaider.isAlive())) {
            this.scanCooldown = 10;
            RaidTarget found = resolveRaidTarget(level, this.unit, ownerId);
            if (found == null) {
                return false;
            }
            this.targetRaider = found.entity;
            this.targetPos = found.pos;
            assignTargetIfAppropriate(this.targetRaider);
        }

        if (this.targetRaider != null && this.targetRaider.isAlive()) {
            this.targetPos = this.targetRaider.position();
            double engageDistSq = engageDistanceSq(this.unit);
            if (this.unit.distanceToSqr(this.targetRaider) <= engageDistSq
                    && this.unit.getSensing().hasLineOfSight(this.targetRaider)) {
                // In clean firing position: release MOVE so tactical combat AI fights freely.
                return false;
            }
        }
        return this.targetPos != null;
    }

    @Override
    public void start() {
        this.repathCooldown = 0;
        if (this.unit.isSleeping()) {
            this.unit.stopSleeping();
        }
        assignTargetIfAppropriate(this.targetRaider);
    }

    @Override
    public void stop() {
        this.targetRaider = null;
        this.targetPos = null;
        this.repathCooldown = 0;
    }

    @Override
    public void tick() {
        if (this.targetPos == null) {
            return;
        }
        if (this.targetRaider != null && this.targetRaider.isAlive()) {
            this.targetPos = this.targetRaider.position();
            if (this.unit.tickCount % 10 == 0) {
                assignTargetIfAppropriate(this.targetRaider);
            }
        }

        // Push out of static cover locks while advancing from afar.
        double distSq = this.unit.distanceToSqr(this.targetPos);
        if (this.unit.isMovementLockedByManager() && distSq > 144.0D) {
            this.unit.releaseMovementLock();
        }
        SoldierState st = this.unit.getSoldierState();
        if ((st == SoldierState.SEEK_COVER || st == SoldierState.HOLD_COVER)
                && this.unit.getHealth() > this.unit.getMaxHealth() * 0.35F) {
            this.unit.setSoldierState(SoldierState.TACTICAL_MOV);
        }

        if (--this.repathCooldown <= 0 || this.unit.getNavigation().isDone()) {
            this.repathCooldown = 15;
            double dist = Math.sqrt(distSq);
            if (dist > 26.0D) {
                // Step in 24-block hops so vanilla's ~32-block pathfinder never stalls on distant raiders.
                double dx = (this.targetPos.x - this.unit.getX()) / dist;
                double dz = (this.targetPos.z - this.unit.getZ()) / dist;
                double wx = this.unit.getX() + dx * 24.0D;
                double wz = this.unit.getZ() + dz * 24.0D;
                int wy = this.unit.level().getHeight(
                        Heightmap.Types.MOTION_BLOCKING_NO_LEAVES,
                        (int) Math.floor(wx), (int) Math.floor(wz));
                this.unit.getNavigation().moveTo(wx, wy, wz, MOVE_SPEED);
            } else if (this.targetRaider != null && this.targetRaider.isAlive()) {
                this.unit.getNavigation().moveTo(this.targetRaider, MOVE_SPEED);
            } else {
                this.unit.getNavigation().moveTo(this.targetPos.x, this.targetPos.y, this.targetPos.z, MOVE_SPEED);
            }
        }
    }

    private void assignTargetIfAppropriate(@Nullable LivingEntity raider) {
        if (raider == null || !raider.isAlive() || raider == this.unit) {
            return;
        }
        LivingEntity cur = this.unit.getTarget();
        if (cur != null && cur.isAlive()) {
            // Don't rip aim off an enemy hugging our face (< 10 blocks) or an already-targeted raider with LOS.
            if (this.unit.distanceToSqr(cur) <= IMMEDIATE_THREAT_RANGE_SQ) {
                return;
            }
            if (cur == raider) {
                return;
            }
        }
        this.unit.setTarget(raider);
        this.unit.getEntityData().set(AbstractUnit.IS_IN_COMBAT, true);
    }

    private static double engageDistanceSq(PmcUnitEntity unit) {
        WeaponClass cls = WeaponClassSupport.getEffective(unit);
        double range = switch (cls) {
            case SNIPER -> 58.0D;
            case SHOTGUN -> 11.0D;
            case SMG, PISTOL -> 18.0D;
            default -> 24.0D;
        };
        return range * range;
    }

    // ---- Raid lookup helpers ------------------------------------------------

    private record RaidTarget(@Nullable LivingEntity entity, Vec3 pos) {
    }

    @Nullable
    private static RaidRecord findRelevantNightRaid(ServerLevel level, PmcUnitEntity unit, UUID ownerId) {
        MinecraftServer server = level.getServer();
        RaidSavedData data = RaidSavedData.getOrNull(server);
        if (data == null || data.raids().isEmpty()) {
            return null;
        }
        String dim = level.dimension().location().toString();
        for (RaidRecord raid : data.raids().values()) {
            if (!ownerId.equals(raid.playerId) || !dim.equals(raid.dimension)) {
                continue;
            }
            if (raid.aliveRaiders.isEmpty()) {
                continue;
            }
            if (unit.blockPosition().distSqr(raid.anchorPos) <= NIGHT_RAID_RALLY_RANGE_SQ) {
                return raid;
            }
            for (BlockPos rPos : raid.aliveRaiders.values()) {
                if (unit.blockPosition().distSqr(rPos) <= NIGHT_RAID_RALLY_RANGE_SQ) {
                    return raid;
                }
            }
        }
        return null;
    }

    @Nullable
    private static Raid findRelevantVanillaRaid(ServerLevel level, PmcUnitEntity unit, UUID ownerId) {
        Raid raid = level.getRaidAt(unit.blockPosition());
        if (raid == null || !raid.isActive()) {
            ServerPlayer owner = level.getServer().getPlayerList().getPlayer(ownerId);
            if (owner != null && owner.level() == level) {
                Raid ownerRaid = level.getRaidAt(owner.blockPosition());
                if (ownerRaid != null && ownerRaid.isActive()
                        && unit.blockPosition().distSqr(ownerRaid.getCenter()) <= VANILLA_RAID_RALLY_RANGE_SQ) {
                    raid = ownerRaid;
                }
            }
        }
        return (raid != null && raid.isActive()) ? raid : null;
    }

    @Nullable
    private static RaidTarget resolveRaidTarget(ServerLevel level, PmcUnitEntity unit, UUID ownerId) {
        // 1. Priority: Night Raid hostile units targeting our owner
        RaidRecord nightRaid = findRelevantNightRaid(level, unit, ownerId);
        if (nightRaid != null) {
            LivingEntity bestEntity = null;
            double bestEntityDistSq = Double.MAX_VALUE;
            BlockPos bestPos = null;
            double bestPosDistSq = Double.MAX_VALUE;

            for (Map.Entry<UUID, BlockPos> entry : nightRaid.aliveRaiders.entrySet()) {
                Entity ent = level.getEntity(entry.getKey());
                if (ent instanceof LivingEntity living && living.isAlive()) {
                    double d2 = unit.distanceToSqr(living);
                    if (d2 < bestEntityDistSq) {
                        bestEntityDistSq = d2;
                        bestEntity = living;
                    }
                } else {
                    BlockPos p = entry.getValue();
                    double d2 = unit.blockPosition().distSqr(p);
                    if (d2 < bestPosDistSq) {
                        bestPosDistSq = d2;
                        bestPos = p;
                    }
                }
            }
            if (bestEntity != null) {
                return new RaidTarget(bestEntity, bestEntity.position());
            }
            if (bestPos != null) {
                return new RaidTarget(null, Vec3.atCenterOf(bestPos));
            }
        }

        // 2. Vanilla Pillager Raid near unit or owner
        Raid vanillaRaid = findRelevantVanillaRaid(level, unit, ownerId);
        if (vanillaRaid != null) {
            BlockPos center = vanillaRaid.getCenter();
            AABB box = new AABB(center).inflate(VANILLA_RAIDER_SCAN_RADIUS);
            List<Raider> raiders = level.getEntitiesOfClass(Raider.class, box, Raider::isAlive);
            Raider nearest = null;
            double bestD2 = Double.MAX_VALUE;
            for (Raider r : raiders) {
                double d2 = unit.distanceToSqr(r);
                if (d2 < bestD2) {
                    bestD2 = d2;
                    nearest = r;
                }
            }
            if (nearest != null) {
                return new RaidTarget(nearest, nearest.position());
            }
            return new RaidTarget(null, Vec3.atCenterOf(center));
        }

        return null;
    }

    private static boolean isRaiderEntity(LivingEntity entity, ServerLevel level, UUID ownerId) {
        if (entity instanceof Raider) {
            return true;
        }
        if (entity.getPersistentData().hasUUID(com.poseidon.sem_classsystem.event.NightRaidEvents.RAID_ID_KEY)) {
            return true;
        }
        RaidSavedData data = RaidSavedData.getOrNull(level.getServer());
        if (data != null && !data.raids().isEmpty()) {
            String dim = level.dimension().location().toString();
            for (RaidRecord raid : data.raids().values()) {
                if (ownerId.equals(raid.playerId) && dim.equals(raid.dimension)
                        && raid.aliveRaiders.containsKey(entity.getUUID())) {
                    return true;
                }
            }
        }
        return false;
    }
}
