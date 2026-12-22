package com.poseidon.sem_classsystem.compat.sbw.ground;

import com.atsuishio.superbwarfare.data.vehicle.subdata.VehicleType;
import com.atsuishio.superbwarfare.entity.vehicle.base.VehicleEntity;
import com.poseidon.sem_classsystem.compat.sbw.FcpCompat;
import com.poseidon.sem_classsystem.compat.sbw.HullClassifier;
import com.poseidon.sem_classsystem.compat.sbw.MortarSupport;
import com.poseidon.sem_classsystem.compat.sbw.UnitCrewAdapter;
import com.poseidon.sem_classsystem.compat.sbw.VehicleWeapons;
import com.poseidon.sem_classsystem.config.ClassSystemConfig;
import com.poseidon.sem_classsystem.entity.ai.UnitChunkDutyGoal;
import com.poseidon.sem_classsystem.faction.WeaponClass;
import com.poseidon.sem_classsystem.registry.SemcsRegistries;
import com.poseidon.sem_classsystem.world.DepotSavedData;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.ai.goal.Goal;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import net.nekoyuni.SimpleEnemyMod.entity.ai.orders.OrderType;
import net.nekoyuni.SimpleEnemyMod.entity.unit.PmcUnitEntity;

import javax.annotation.Nullable;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.Iterator;
import java.util.List;
import java.util.UUID;

// Driver seat (seat 0) AI for ground vehicles:
// - Uses GroundVehicleNavigator (hull A*, cave/pit rejection, breadcrumb reverse).
// - Tank: 28-55m standoff with ~28 deg front-armor angling.
// - IFV/APC: closes to ~24m, dismounts SMG/SHOTGUN/HEAVY passengers, re-boards after combat.
// - SPAA: prioritizes airborne threats up to aaEngageRange.
// - Starts FCP 2.0+ engines automatically and drives SBW turret/weapon aim.
public class DriveVehicleGoal extends Goal {

    private static final int RECALL_IDLE_TICKS = 100;
    public static final double ARTY_MIN_RANGE = 55.0D;

    private final Mob unit;
    private final GroundVehicleNavigator navigator = new GroundVehicleNavigator();
    private final List<UUID> dismountedAssaulters = new ArrayList<>();

    private int scanCooldown = 0;
    private int closeThreatCooldown = 0;
    private LivingEntity cachedCloseThreat = null;
    private Entity cachedAirTarget = null;
    private int idleTicks = 0;
    private int parkDwellTicks = 0;
    private int depotTotalTicks = 0;
    private float lastDepotHp = -1.0F;
    private int lastDepotEnergy = -1;
    private int lastDepotAmmo = -1;
    private int dutyRouteIdx = 0;
    private boolean dismountedForFight = false;

    public DriveVehicleGoal(Mob unit) {
        this.unit = unit;
        this.setFlags(EnumSet.of(Flag.MOVE, Flag.LOOK));
    }

    private static void setDriverTurretTarget(VehicleEntity vehicle, String uuid) {
        if (vehicle.hasTurret() && vehicle.getTurretControllerIndex() == 0) {
            vehicle.getEntityData().set(VehicleEntity.AI_TURRET_TARGET_UUID, uuid);
        }
    }

    private void resetDepotProgress() {
        this.parkDwellTicks = 0;
        this.depotTotalTicks = 0;
        this.lastDepotHp = -1.0F;
        this.lastDepotEnergy = -1;
        this.lastDepotAmmo = -1;
    }

    private boolean checkAndStartNeedsBreak(VehicleEntity vehicle) {
        if (this.idleTicks % 40 == 20
                && this.unit instanceof PmcUnitEntity pmc
                && com.poseidon.sem_classsystem.needs.UnitNeeds.appliesTo(pmc)
                && !com.poseidon.sem_classsystem.needs.UnitNeeds.isRestingAtDepot(pmc)
                && vehicle.onGround()
                && vehicle.getDeltaMovement().horizontalDistanceSqr() < 0.01D
                && (com.poseidon.sem_classsystem.entity.ai.UnitSleepGoal.canStepOutToBed(pmc)
                        || com.poseidon.sem_classsystem.entity.ai.UnitEatGoal.canStepOutToChest(pmc))) {
            com.poseidon.sem_classsystem.needs.UnitNeeds.setOnNeedsBreak(pmc, true);
            pmc.stopRiding();
            return true;
        }
        return false;
    }

    @Override
    public boolean canUse() {
        if (!UnitCrewAdapter.canUseVehicles(this.unit)) return false;
        if (!(this.unit.getVehicle() instanceof VehicleEntity vehicle)) return false;
        if (vehicle.isWreck()) return false;
        if (!HullClassifier.isDrivableGroundHull(vehicle)) return false;
        return vehicle.getSeatIndex(this.unit) == 0;
    }

    @Override
    public boolean canContinueToUse() {
        return canUse();
    }

    @Override
    public void start() {
        this.navigator.reset();
        this.idleTicks = 0;
        resetDepotProgress();
        if (this.unit.getVehicle() instanceof VehicleEntity vehicle) {
            FcpCompat.startEngineNow(vehicle);
            if (!BoardVehicleGoal.hasAssignedVehicle(this.unit)) {
                BoardVehicleGoal.assignVehicle(this.unit, vehicle, 0);
            }
        }
    }

    @Override
    public void stop() {
        if (this.unit.getVehicle() instanceof VehicleEntity vehicle) {
            GroundVehicleNavigator.stop(vehicle);
            setDriverTurretTarget(vehicle, "");
        }
        resetDepotProgress();
        UnitCrewAdapter.setInCombat(this.unit, false);
        this.navigator.reset();
    }

    @Override
    public void tick() {
        if (!(this.unit.getVehicle() instanceof VehicleEntity vehicle)) return;

        if (FcpCompat.engineBlocked(vehicle)) {
            FcpCompat.holdEngineStart(vehicle);
        }

        HullClassifier.Role role = HullClassifier.roleOf(vehicle);
        if (role == HullClassifier.Role.ARTILLERY) {
            tickArtilleryRole(vehicle);
            return;
        }

        Entity target = (role == HullClassifier.Role.SPAA || HullClassifier.isAirDefense(vehicle))
                ? resolveAirTarget(vehicle)
                : resolveTarget(vehicle, role);

        if (target == null) {
            UnitCrewAdapter.setInCombat(this.unit, false);
            setDriverTurretTarget(vehicle, "");

            this.idleTicks++;
            if (this.dismountedForFight && this.idleTicks >= RECALL_IDLE_TICKS) {
                recallDismountedPassengers(vehicle);
            }
            if (checkAndStartNeedsBreak(vehicle)) {
                return;
            }
            if (tickDepotParking(vehicle) || tickFieldParking(vehicle)) {
                return;
            }
            tickIdleDuty(vehicle);
            return;
        }

        resetDepotProgress();
        this.idleTicks = 0;
        UnitCrewAdapter.setInCombat(this.unit, true);

        boolean holdPos = this.unit instanceof PmcUnitEntity pmc && pmc.getOrder() == OrderType.HOLD_POSITION;
        boolean ceaseFire = this.unit instanceof PmcUnitEntity pmc && pmc.getOrder() == OrderType.CEASE_FIRE;

        double distSq = vehicle.distanceToSqr(target);
        if (holdPos) {
            GroundVehicleNavigator.stop(vehicle);
            this.navigator.faceBearing(vehicle, role == HullClassifier.Role.TANK
                    ? angledPoint(vehicle, target.position(), 28.0D) : target.position());
        } else {
            driveByRole(vehicle, role, target, distSq);
        }
        if (!ceaseFire) {
            operateDriverWeapons(vehicle, target);
        } else {
            setDriverTurretTarget(vehicle, "");
        }
    }

    private void driveByRole(VehicleEntity vehicle, HullClassifier.Role role,
                             Entity target, double distSq) {
        switch (role) {
            case TANK -> {
                if (distSq > 55.0D * 55.0D) {
                    this.navigator.driveToward(vehicle, this.unit, target.position());
                } else if (distSq < 22.0D * 22.0D) {
                    // Too close: back off / hold and angle front armor
                    GroundVehicleNavigator.stop(vehicle);
                    this.navigator.faceBearing(vehicle, angledPoint(vehicle, target.position(), 28.0D));
                } else {
                    GroundVehicleNavigator.stop(vehicle);
                    this.navigator.faceBearing(vehicle, angledPoint(vehicle, target.position(), 28.0D));
                }
            }
            case IFV_APC -> {
                if (distSq > 26.0D * 26.0D) {
                    this.navigator.driveToward(vehicle, this.unit, target.position());
                } else {
                    GroundVehicleNavigator.stop(vehicle);
                    this.navigator.faceBearing(vehicle, target.position());
                }
                if (!this.dismountedForFight && distSq <= 32.0D * 32.0D) {
                    dismountAssaultPassengers(vehicle);
                    this.dismountedForFight = true;
                }
            }
            case SPAA -> {
                double maxStandoff = VehicleWeapons.isAirEntity(target) ? 95.0D : 55.0D;
                if (distSq > maxStandoff * maxStandoff) {
                    this.navigator.driveToward(vehicle, this.unit, target.position());
                } else {
                    GroundVehicleNavigator.stop(vehicle);
                    this.navigator.faceBearing(vehicle, target.position());
                }
            }
            case CAR -> {
                if (distSq > 24.0D * 24.0D) {
                    this.navigator.driveToward(vehicle, this.unit, target.position());
                } else {
                    GroundVehicleNavigator.stop(vehicle);
                    this.navigator.faceBearing(vehicle, target.position());
                }
            }
            default -> GroundVehicleNavigator.stop(vehicle);
        }
    }

    private static Vec3 angledPoint(VehicleEntity vehicle, Vec3 targetPos, double angleDeg) {
        Vec3 toTarget = targetPos.subtract(vehicle.position());
        double rad = Math.toRadians(angleDeg);
        double cos = Math.cos(rad);
        double sin = Math.sin(rad);
        double rx = toTarget.x * cos - toTarget.z * sin;
        double rz = toTarget.x * sin + toTarget.z * cos;
        return vehicle.position().add(rx, 0.0D, rz);
    }

    private void operateDriverWeapons(VehicleEntity vehicle, Entity target) {
        Entity aimTarget = target.getVehicle() != null ? target.getVehicle() : target;
        setDriverTurretTarget(vehicle, aimTarget.getStringUUID());

        if (!VehicleWeapons.controlsVehicleWeapon(this.unit)) return;

        int slotRole = VehicleWeapons.selectWeaponForEntity(vehicle, 0, target, this.unit);
        if (slotRole == VehicleWeapons.UNCLASSIFIED) return;

        double coneDeg = slotRole == VehicleWeapons.WEAPON_SPECIAL ? 12.0D : 8.0D;
        VehicleWeapons.tryAiFireAtEntity(vehicle, this.unit, target, coneDeg);
    }

    private void tickArtilleryRole(VehicleEntity vehicle) {
        // Artillery vehicles never target autonomously; keep mob target and SBW direct-aim UUIDs cleared.
        if (this.unit.getTarget() != null) {
            this.unit.setTarget(null);
        }
        setDriverTurretTarget(vehicle, "");
        vehicle.getEntityData().set(VehicleEntity.AI_PASSENGER_WEAPON_TARGET_UUID, "");

        boolean holdPos = this.unit instanceof PmcUnitEntity pmc && pmc.getOrder() == OrderType.HOLD_POSITION;
        // 1. Shoot-and-scoot if an enemy rushes within 35m (unless holding position)
        LivingEntity closeThreat = holdPos ? null : findCloseThreat(vehicle, 35.0D);
        if (closeThreat != null) {
            UnitCrewAdapter.setInCombat(this.unit, true);
            Vec3 away = vehicle.position().subtract(closeThreat.position());
            Vec3 dir = away.horizontalDistanceSqr() > 1.0E-4D
                    ? new Vec3(away.x, 0.0D, away.z).normalize()
                    : new Vec3(1.0D, 0.0D, 0.0D);
            Vec3 retreatPos = vehicle.position().add(dir.scale(36.0D));
            this.navigator.driveToward(vehicle, this.unit, retreatPos);
            return;
        }

        // 2. Radio-command-only indirect fire: never fire without an active Fire Mission
        Vec3 missionPos = MortarSupport.getActiveFireMission(this.unit);
        if (missionPos == null) {
            UnitCrewAdapter.setInCombat(this.unit, false);
            this.idleTicks++;
            if (checkAndStartNeedsBreak(vehicle)) {
                return;
            }
            if (tickDepotParking(vehicle) || tickFieldParking(vehicle)) {
                return;
            }
            tickIdleDuty(vehicle);
            return;
        }
        this.idleTicks = 0;
        resetDepotProgress();

        UnitCrewAdapter.setInCombat(this.unit, true);
        double minArtyRange = VehicleWeapons.computeArtilleryMinRange(vehicle);
        double maxArtyRange = VehicleWeapons.computeArtilleryMaxRange(vehicle);
        boolean ceaseFire = this.unit instanceof PmcUnitEntity pmc && pmc.getOrder() == OrderType.CEASE_FIRE;
        double distSq = vehicle.distanceToSqr(missionPos);
        if (!holdPos && distSq > (maxArtyRange - 5.0D) * (maxArtyRange - 5.0D)) {
            this.navigator.driveToward(vehicle, this.unit, missionPos);
            return;
        } else if (distSq < minArtyRange * minArtyRange) {
            // Hard minimum artillery deadzone: never shoot direct/close-range like a tank
            if (!holdPos) {
                Vec3 away = vehicle.position().subtract(missionPos);
                Vec3 dir = away.horizontalDistanceSqr() > 1.0E-4D
                        ? new Vec3(away.x, 0.0D, away.z).normalize()
                        : new Vec3(1.0D, 0.0D, 0.0D);
                this.navigator.driveToward(vehicle, this.unit, vehicle.position().add(dir.scale(28.0D)));
            } else {
                GroundVehicleNavigator.stop(vehicle);
            }
            return;
        } else {
            GroundVehicleNavigator.stop(vehicle);
            if (VehicleWeapons.needsHullFacingForArtillery(vehicle, missionPos)) {
                this.navigator.faceBearing(vehicle, missionPos);
            }
        }

        if (ceaseFire) {
            return;
        }

        VehicleWeapons.aimAndFireArtilleryMission(vehicle, this.unit, missionPos);
    }

    @Nullable
    private LivingEntity findCloseThreat(VehicleEntity vehicle, double range) {
        double rangeSq = range * range;
        if (this.closeThreatCooldown > 0) {
            this.closeThreatCooldown--;
            if (UnitCrewAdapter.isValidTarget(this.unit, this.cachedCloseThreat)
                    && vehicle.distanceToSqr(this.cachedCloseThreat) < rangeSq) {
                return this.cachedCloseThreat;
            }
            return null;
        }
        this.closeThreatCooldown = 10;
        AABB box = vehicle.getBoundingBox().inflate(range, 16.0D, range);
        LivingEntity best = null;
        double bestDistSq = rangeSq;
        for (LivingEntity cand : vehicle.level().getEntitiesOfClass(
                LivingEntity.class, box, e -> UnitCrewAdapter.isValidTarget(this.unit, e))) {
            double dSq = vehicle.distanceToSqr(cand);
            if (dSq < bestDistSq) {
                bestDistSq = dSq;
                best = cand;
            }
        }
        this.cachedCloseThreat = best;
        return best;
    }

    private void dismountAssaultPassengers(VehicleEntity vehicle) {
        List<Entity> passengers = new ArrayList<>(vehicle.getPassengers());
        for (Entity p : passengers) {
            if (p == this.unit || !(p instanceof Mob mob)) continue;
            int seat = vehicle.getSeatIndex(mob);
            if (seat <= 0 || VehicleWeapons.controlsVehicleWeapon(mob)) continue;
            WeaponClass wc = UnitCrewAdapter.getWeaponClass(mob);
            if (wc == WeaponClass.SMG || wc == WeaponClass.SHOTGUN || wc == WeaponClass.HEAVY) {
                BoardVehicleGoal.clearVehicle(mob);
                BoardVehicleGoal.rememberParkedVehicle(mob, vehicle);
                mob.stopRiding();
                this.dismountedAssaulters.add(mob.getUUID());
            }
        }
    }

    private void recallDismountedPassengers(VehicleEntity vehicle) {
        if (!(this.unit.level() instanceof ServerLevel level)) {
            this.dismountedForFight = false;
            return;
        }
        Iterator<UUID> it = this.dismountedAssaulters.iterator();
        while (it.hasNext()) {
            UUID id = it.next();
            Entity e = level.getEntity(id);
            if (e instanceof Mob mob && mob.isAlive() && mob.getVehicle() == null) {
                BoardVehicleGoal.assignVehicle(mob, vehicle, -1);
            }
            it.remove();
        }
        this.dismountedForFight = false;
    }

    @Nullable
    private Entity resolveAirTarget(VehicleEntity vehicle) {
        if (this.unit instanceof PmcUnitEntity pmc && pmc.getOrder() == OrderType.ATTACK_THAT_TARGET) {
            int designatedId = pmc.getAttackTargetId();
            if (designatedId >= 0) {
                Entity des = vehicle.level().getEntity(designatedId);
                if (VehicleWeapons.isValidAirDefenseTarget(this.unit, des)) {
                    this.cachedAirTarget = des;
                    return des;
                }
            }
        }
        if (this.scanCooldown > 0 && VehicleWeapons.isValidAirDefenseTarget(this.unit, this.cachedAirTarget)
                && VehicleWeapons.isAirEntity(this.cachedAirTarget)) {
            this.scanCooldown--;
            return this.cachedAirTarget;
        }
        if (this.scanCooldown > 0) {
            this.scanCooldown--;
            return VehicleWeapons.isValidAirDefenseTarget(this.unit, this.cachedAirTarget)
                    ? this.cachedAirTarget : null;
        }
        this.scanCooldown = 10;
        this.cachedAirTarget = VehicleWeapons.resolveAirDefenseTarget(
                vehicle, this.unit, ClassSystemConfig.sbwAaRange(), this.cachedAirTarget);
        return this.cachedAirTarget;
    }

    @Nullable
    private LivingEntity resolveTarget(VehicleEntity vehicle, HullClassifier.Role role) {
        if (this.unit instanceof PmcUnitEntity pmc && pmc.getOrder() == OrderType.ATTACK_THAT_TARGET) {
            int designatedId = pmc.getAttackTargetId();
            if (designatedId >= 0 && vehicle.level().getEntity(designatedId) instanceof LivingEntity des
                    && UnitCrewAdapter.isValidTarget(this.unit, des)) {
                this.unit.setTarget(des);
                return des;
            }
        }
        double range = switch (role) {
            case SPAA -> ClassSystemConfig.sbwAaRange();
            case ARTILLERY -> VehicleWeapons.computeArtilleryMaxRange(vehicle);
            default -> ClassSystemConfig.sbwAtEngageRange();
        };
        double rangeSq = range * range;
        LivingEntity current = this.unit.getTarget();
        if (UnitCrewAdapter.isValidTarget(this.unit, current) && vehicle.distanceToSqr(current) <= rangeSq) {
            return current;
        }
        if (current != null) {
            this.unit.setTarget(null);
        }
        if (this.scanCooldown > 0) {
            this.scanCooldown--;
            return null;
        }
        this.scanCooldown = 10;

        AABB box = vehicle.getBoundingBox().inflate(range, 64.0D, range);
        List<LivingEntity> candidates = vehicle.level().getEntitiesOfClass(
                LivingEntity.class, box, e -> UnitCrewAdapter.isAutoTargetableEnemy(this.unit, e));

        LivingEntity best = null;
        double bestScore = Double.MAX_VALUE;
        for (LivingEntity cand : candidates) {
            double dSq = vehicle.distanceToSqr(cand);
            boolean air = isAirTarget(cand);
            double score = dSq;
            if (role == HullClassifier.Role.SPAA && air) {
                score *= 0.25D;
            } else if (VehicleWeapons.isArmoredTarget(cand)) {
                score *= 0.70D;
            }
            if (score < bestScore) {
                bestScore = score;
                best = cand;
            }
        }
        if (best != null) {
            this.unit.setTarget(best);
        }
        return best;
    }

    private boolean tickDepotParking(VehicleEntity vehicle) {
        if (!(this.unit.level() instanceof ServerLevel sl)) return false;

        BlockPos depotPos = BoardVehicleGoal.getParkDepot(this.unit);
        boolean onDuty = this.unit instanceof PmcUnitEntity pmc && UnitChunkDutyGoal.dutyOf(pmc) != 0;
        if (depotPos == null && ((onDuty && this.idleTicks % 40 == 20)
                || (this.idleTicks >= 120 && this.idleTicks % 60 == 0))) {
            depotPos = BoardVehicleGoal.tryQueueAutoRtb(sl, this.unit, vehicle, 0.65F, 0.25F);
        }
        if (depotPos == null) return false;

        if (sl.isLoaded(depotPos) && !sl.getBlockState(depotPos).is(SemcsRegistries.VEHICLE_DEPOT.get())) {
            BoardVehicleGoal.clearParkDepot(this.unit);
            resetDepotProgress();
            return false;
        }

        Vec3 padCenter = Vec3.atBottomCenterOf(depotPos);
        if (vehicle.distanceToSqr(padCenter) > 3.8D * 3.8D) {
            resetDepotProgress();
            this.navigator.driveToward(vehicle, this.unit, padCenter);
            return true;
        }

        // Centered on the depot pad: stop, allow resupply/repair, then either resume Duty or dismount
        GroundVehicleNavigator.stop(vehicle);
        float hp = vehicle.getHealth();
        int energy = vehicle.hasEnergyStorage() ? vehicle.getEnergy() : 0;
        int ammo = VehicleWeapons.countArtilleryAmmo(vehicle);
        boolean makingProgress = this.lastDepotHp >= 0.0F
                && (hp > this.lastDepotHp + 0.05F || energy > this.lastDepotEnergy || ammo > this.lastDepotAmmo);
        this.lastDepotHp = hp;
        this.lastDepotEnergy = energy;
        this.lastDepotAmmo = ammo;

        this.depotTotalTicks++;
        if (makingProgress) {
            this.parkDwellTicks = 30;
        } else {
            this.parkDwellTicks++;
        }
        boolean fullHp = hp >= vehicle.getMaxHealth() - 0.5F;
        boolean fullPower = !vehicle.hasEnergyStorage() || energy >= vehicle.getMaxEnergy() - 100;
        boolean needAmmo = VehicleWeapons.isVehicleLowAmmo(vehicle);
        if (this.depotTotalTicks >= 400
                || this.parkDwellTicks >= 120
                || (this.parkDwellTicks >= 30 && fullHp && fullPower && !needAmmo)) {
            boolean wasRtb = BoardVehicleGoal.isDepotRtb(this.unit);
            if (wasRtb) {
                BoardVehicleGoal.markRtbCooldown(this.unit, sl.getGameTime() + 20L * 45L);
            }
            if (wasRtb && onDuty) {
                BoardVehicleGoal.clearParkDepot(this.unit);
                resetDepotProgress();
                return false;
            }
            parkAndDismountCrew(vehicle);
            return true;
        }
        return true;
    }

    private boolean tickFieldParking(VehicleEntity vehicle) {
        BlockPos fieldSpot = BoardVehicleGoal.getParkFieldSpot(this.unit);
        if (fieldSpot == null) return false;

        Vec3 rawCenter = Vec3.atBottomCenterOf(fieldSpot);
        Vec3 dest = applyConvoyOffset(vehicle, rawCenter);
        double dx = vehicle.getX() - dest.x;
        double dz = vehicle.getZ() - dest.z;
        if (dx * dx + dz * dz > 4.5D * 4.5D) {
            this.parkDwellTicks = 0;
            this.navigator.driveToward(vehicle, this.unit, dest);
            return true;
        }

        GroundVehicleNavigator.stop(vehicle);
        this.parkDwellTicks++;
        if (this.parkDwellTicks >= 20) {
            parkAndDismountCrew(vehicle);
        }
        return true;
    }

    private void parkAndDismountCrew(VehicleEntity vehicle) {
        BoardVehicleGoal.clearParkDepot(this.unit);
        BoardVehicleGoal.clearParkFieldSpot(this.unit);
        resetDepotProgress();
        List<Entity> passengers = new ArrayList<>(vehicle.getPassengers());
        for (Entity p : passengers) {
            if (p instanceof Mob mob && UnitCrewAdapter.isCrewCapable(mob)) {
                BoardVehicleGoal.clearVehicle(mob);
                BoardVehicleGoal.rememberParkedVehicle(mob, vehicle);
                mob.stopRiding();
            }
        }
    }

    private void tickIdleDuty(VehicleEntity vehicle) {
        if (!(this.unit instanceof PmcUnitEntity pmc)) {
            GroundVehicleNavigator.stop(vehicle);
            return;
        }
        int mode = UnitChunkDutyGoal.dutyOf(pmc);
        if (mode == UnitChunkDutyGoal.DUTY_ROUTE) {
            long[] route = UnitChunkDutyGoal.dutyRoute(pmc);
            if (route.length > 0) {
                if (this.dutyRouteIdx >= route.length) this.dutyRouteIdx = 0;
                BlockPos wp = BlockPos.of(route[this.dutyRouteIdx]);
                Vec3 dest = new Vec3(wp.getX() + 0.5D, wp.getY(), wp.getZ() + 0.5D);
                if (vehicle.distanceToSqr(dest) <= 8.0D * 8.0D) {
                    this.dutyRouteIdx = (this.dutyRouteIdx + 1) % route.length;
                    wp = BlockPos.of(route[this.dutyRouteIdx]);
                    dest = new Vec3(wp.getX() + 0.5D, wp.getY(), wp.getZ() + 0.5D);
                }
                this.navigator.driveToward(vehicle, this.unit, dest);
                return;
            }
        } else if (mode == UnitChunkDutyGoal.DUTY_GUARD || mode == UnitChunkDutyGoal.DUTY_PATROL) {
            int cx = UnitChunkDutyGoal.dutyChunkX(pmc);
            int cz = UnitChunkDutyGoal.dutyChunkZ(pmc);
            double gx = cx * 16.0D + 8.0D;
            double gz = cz * 16.0D + 8.0D;
            if (mode == UnitChunkDutyGoal.DUTY_PATROL) {
                int corner = (int) ((vehicle.level().getGameTime() / 160L) % 4L);
                gx += (corner == 0 || corner == 3) ? -6.0D : 6.0D;
                gz += (corner < 2) ? -6.0D : 6.0D;
            }
            Vec3 dest = new Vec3(gx, vehicle.getY(), gz);
            if (vehicle.distanceToSqr(dest) > 10.0D * 10.0D) {
                this.navigator.driveToward(vehicle, this.unit, dest);
                return;
            }
        }
        // SEM commander orders while idle: MOVE_TO_POSITION & FOLLOW_COMMANDER (with convoy fan-out)
        OrderType order = pmc.getOrder();
        if (order == OrderType.MOVE_TO_POSITION) {
            Vec3 dest = pmc.getMoveToTarget();
            if (dest != null && dest.lengthSqr() > 1.0E-4D) {
                Vec3 spaced = applyConvoyOffset(vehicle, dest);
                if (vehicle.distanceToSqr(spaced) > 6.5D * 6.5D) {
                    this.navigator.driveToward(vehicle, this.unit, spaced);
                    return;
                }
            }
        } else if (order == OrderType.FOLLOW_COMMANDER) {
            UUID ownerId = pmc.getOwnerUUID();
            Player owner = ownerId != null ? vehicle.level().getPlayerByUUID(ownerId) : null;
            if (owner != null && owner.isAlive()) {
                double standoff = 16.0D + (Math.abs(vehicle.getId()) % 3) * 8.0D;
                if (vehicle.distanceToSqr(owner) > standoff * standoff) {
                    this.navigator.driveToward(vehicle, this.unit, owner.position());
                    return;
                }
            }
        }
        GroundVehicleNavigator.stop(vehicle);
    }

    private static Vec3 applyConvoyOffset(VehicleEntity self, Vec3 dest) {
        AABB nearDest = new AABB(dest.x - 9.0D, dest.y - 4.0D, dest.z - 9.0D,
                dest.x + 9.0D, dest.y + 4.0D, dest.z + 9.0D);
        boolean crowded = !self.level().getEntitiesOfClass(VehicleEntity.class, nearDest,
                other -> other != self && other.isAlive() && HullClassifier.isDrivableGroundHull(other)).isEmpty();
        if (!crowded) return dest;
        double ang = (self.getId() * 2.399963229728653D) % (Math.PI * 2.0D);
        return dest.add(Math.cos(ang) * 9.0D, 0.0D, Math.sin(ang) * 9.0D);
    }

    private static boolean isAirTarget(LivingEntity entity) {
        if (entity.getVehicle() instanceof VehicleEntity v) {
            VehicleType vt = v.getVehicleType();
            return vt == VehicleType.AIRPLANE || vt == VehicleType.HELICOPTER || vt == VehicleType.DRONE;
        }
        if (entity.onGround()) return false;
        BlockPos below = entity.blockPosition().below(4);
        return entity.level().getBlockState(below).isAir();
    }
}
