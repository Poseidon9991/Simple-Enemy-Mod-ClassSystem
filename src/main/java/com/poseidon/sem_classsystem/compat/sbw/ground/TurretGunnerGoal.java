package com.poseidon.sem_classsystem.compat.sbw.ground;

import com.atsuishio.superbwarfare.entity.vehicle.base.VehicleEntity;
import com.poseidon.sem_classsystem.compat.sbw.HullClassifier;
import com.poseidon.sem_classsystem.compat.sbw.MortarSupport;
import com.poseidon.sem_classsystem.compat.sbw.UltimaRatioCompat;
import com.poseidon.sem_classsystem.compat.sbw.UnitCrewAdapter;
import com.poseidon.sem_classsystem.compat.sbw.VehicleWeapons;
import com.poseidon.sem_classsystem.config.ClassSystemConfig;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.ai.goal.Goal;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import net.nekoyuni.SimpleEnemyMod.entity.ai.orders.OrderType;
import net.nekoyuni.SimpleEnemyMod.entity.unit.PmcUnitEntity;

import javax.annotation.Nullable;
import java.util.EnumSet;

// Non-driver gunner AI for multi-seat ground vehicles (including FCP 2.0+ separate turrets).
public class TurretGunnerGoal extends Goal {

    private final Mob unit;
    @Nullable
    private VehicleEntity activeVehicle;
    private int activeSeat = -1;
    private int scanCooldown = 0;
    private Entity cachedAirTarget = null;
    private int driverlessTicks = 0;

    public TurretGunnerGoal(Mob unit) {
        this.unit = unit;
        this.setFlags(EnumSet.of(Flag.LOOK));
    }

    @Override
    public boolean canUse() {
        if (!(this.unit.getVehicle() instanceof VehicleEntity vehicle)) return false;
        if (!UnitCrewAdapter.canCrewVehicle(this.unit, vehicle)) return false;
        if (vehicle.isWreck()) return false;
        if (!HullClassifier.isDrivableGroundHull(vehicle)
                && !HullClassifier.isHelicopterHull(vehicle)
                && !HullClassifier.isAirplaneHull(vehicle)
                && !HullClassifier.isShipHull(vehicle)) return false;
        int seat = vehicle.getSeatIndex(this.unit);
        return seat > 0 && (VehicleWeapons.controlsVehicleWeapon(this.unit) || HullClassifier.isSodayoRocket(vehicle));
    }

    @Override
    public boolean canContinueToUse() {
        return canUse();
    }

    @Override
    public boolean requiresUpdateEveryTick() {
        return true;
    }

    @Override
    public void start() {
        if (this.unit.getVehicle() instanceof VehicleEntity vehicle) {
            this.activeVehicle = vehicle;
            this.activeSeat = vehicle.getSeatIndex(this.unit);
            if (!BoardVehicleGoal.hasAssignedVehicle(this.unit)) {
                BoardVehicleGoal.assignVehicle(this.unit, vehicle, this.activeSeat);
            }
        }
    }

    private void clearWeaponTarget(VehicleEntity vehicle, int seat) {
        if (seat == vehicle.getTurretControllerIndex()) {
            vehicle.setAiTurretTargetUUID("");
        } else if (!hasOtherActivePassengerGunner(vehicle)) {
            vehicle.getEntityData().set(VehicleEntity.AI_PASSENGER_WEAPON_TARGET_UUID, "");
        }
    }

    private boolean hasOtherActivePassengerGunner(VehicleEntity vehicle) {
        int turretSeat = vehicle.getTurretControllerIndex();
        for (Entity p : vehicle.getPassengers()) {
            if (p == this.unit || !(p instanceof Mob other) || !other.isAlive()) continue;
            int oSeat = vehicle.getSeatIndex(other);
            if (oSeat <= 0 || oSeat == turretSeat) continue;
            if (VehicleWeapons.controlsVehicleWeapon(other) && other.getTarget() != null && other.getTarget().isAlive()) {
                return true;
            }
        }
        return false;
    }

    @Override
    public void stop() {
        VehicleEntity vehicle = this.unit.getVehicle() instanceof VehicleEntity v ? v : this.activeVehicle;
        if (vehicle != null) {
            int seat = this.unit.getVehicle() == vehicle ? vehicle.getSeatIndex(this.unit) : this.activeSeat;
            if (seat >= 0) {
                clearWeaponTarget(vehicle, seat);
            }
        }
        this.activeVehicle = null;
        this.activeSeat = -1;
        UnitCrewAdapter.setInCombat(this.unit, false);
    }

    @Override
    public void tick() {
        if (!(this.unit.getVehicle() instanceof VehicleEntity vehicle)) return;
        int seat = vehicle.getSeatIndex(this.unit);
        if (seat <= 0) return;
        this.activeVehicle = vehicle;
        this.activeSeat = seat;

        // Driver takeover: step up to seat 0 if seat 0 is empty AND either this is an aircraft,
        // seat 0 also has weapons, we are NOT occupying the dedicated cannon seat, OR a move/park
        // order requires relocating the vehicle (otherwise a surviving gunner stays frozen forever).
        boolean seat0Empty = !VehicleWeapons.isSeatOccupied(vehicle, 0);
        boolean needsDriverToRelocate = hasRelocationOrder(this.unit);
        boolean shouldStayOnCannon = !HullClassifier.isAirHull(vehicle)
                && !needsDriverToRelocate
                && VehicleWeapons.isCannonSeat(vehicle, seat)
                && !VehicleWeapons.seatHasWeapon(vehicle, 0);
        if (seat0Empty && !shouldStayOnCannon) {
            boolean canDrive = HullClassifier.isAirplaneHull(vehicle)
                    ? UnitCrewAdapter.canFlyAirplanes(this.unit)
                    : (HullClassifier.isHelicopterHull(vehicle)
                            ? UnitCrewAdapter.canFlyHelicopters(this.unit)
                            : UnitCrewAdapter.canUseVehicles(this.unit));
            if (!canDrive) {
                this.driverlessTicks = 0;
            } else {
                this.driverlessTicks++;
                if (this.driverlessTicks >= 20) {
                    this.driverlessTicks = 0;
                    if (isDriverOnNeedsBreak(vehicle)) {
                        return;
                    }
                    if (vehicle.changeSeat(this.unit, 0)) {
                        BoardVehicleGoal.assignVehicle(this.unit, vehicle, 0);
                        return;
                    }
                }
            }
        } else {
            this.driverlessTicks = 0;
        }

        boolean driverCeaseFire = vehicle.getFirstPassenger() instanceof PmcUnitEntity drv
                && drv.getOrder() == OrderType.CEASE_FIRE;
        if ((this.unit instanceof PmcUnitEntity pmc && pmc.getOrder() == OrderType.CEASE_FIRE) || driverCeaseFire) {
            UnitCrewAdapter.setInCombat(this.unit, false);
            clearWeaponTarget(vehicle, seat);
            return;
        }

        HullClassifier.Role role = HullClassifier.roleOf(vehicle);
        if (UltimaRatioCompat.isVlsSam(vehicle)) {
            UltimaRatioCompat.syncVlsOwner(vehicle, this.unit);
        }
        if (role == HullClassifier.Role.ARTILLERY || UltimaRatioCompat.isTriomphant(vehicle)) {
            if (this.unit.getTarget() != null) {
                this.unit.setTarget(null);
            }
            vehicle.setAiTurretTargetUUID("");
            vehicle.getEntityData().set(VehicleEntity.AI_PASSENGER_WEAPON_TARGET_UUID, "");

            Vec3 missionPos = MortarSupport.getActiveFireMission(this.unit);
            if (missionPos == null) {
                UnitCrewAdapter.setInCombat(this.unit, false);
                alignGunnerWithCaesarBarrel(vehicle, this.unit);
                return;
            }
            double minArtyRange = VehicleWeapons.computeArtilleryMinRange(vehicle);
            double maxArtyRange = VehicleWeapons.computeArtilleryMaxRange(vehicle);
            double missionDistSq = vehicle.distanceToSqr(missionPos);
            if (missionDistSq < minArtyRange * minArtyRange
                    || missionDistSq > maxArtyRange * maxArtyRange) {
                UnitCrewAdapter.setInCombat(this.unit, false);
                alignGunnerWithCaesarBarrel(vehicle, this.unit);
                return;
            }
            if (UltimaRatioCompat.isCaesar(vehicle)
                    && (UltimaRatioCompat.isCaesarPacking(vehicle)
                    || VehicleWeapons.needsHullFacingForArtillery(vehicle, missionPos))) {
                UnitCrewAdapter.setInCombat(this.unit, true);
                alignGunnerWithCaesarBarrel(vehicle, this.unit);
                return;
            }
            UnitCrewAdapter.setInCombat(this.unit, true);
            VehicleWeapons.aimAndFireArtilleryMission(vehicle, this.unit, missionPos);
            return;
        }

        if (role == HullClassifier.Role.PLANE_GUNSHIP) {
            Entity gunTarget = resolveTarget(vehicle);
            Vec3 missionPos = MortarSupport.snapMissionAutoYIfLoaded(this.unit);
            if (gunTarget == null && missionPos == null) {
                UnitCrewAdapter.setInCombat(this.unit, false);
                return;
            }
            UnitCrewAdapter.setInCombat(this.unit, true);
            if (gunTarget != null) {
                Entity aimTarget = gunTarget.getVehicle() != null ? gunTarget.getVehicle() : gunTarget;
                VehicleWeapons.tryAiFireAc130Gunner(vehicle, this.unit,
                        aimTarget.getBoundingBox().getCenter(), aimTarget.getDeltaMovement(), aimTarget.getUUID());
            } else {
                if (VehicleWeapons.tryAiFireAc130Gunner(vehicle, this.unit, missionPos, Vec3.ZERO, null)) {
                    MortarSupport.consumeFireMissionRound(this.unit);
                }
            }
            return;
        }

        Entity target = (role == HullClassifier.Role.SPAA || HullClassifier.isAirDefense(vehicle))
                ? resolveAirTarget(vehicle)
                : resolveTarget(vehicle);
        if (target == null) {
            UnitCrewAdapter.setInCombat(this.unit, false);
            clearWeaponTarget(vehicle, seat);
            return;
        }

        UnitCrewAdapter.setInCombat(this.unit, true);
        Entity aimTarget = target.getVehicle() != null ? target.getVehicle() : target;
        if (vehicle.level() instanceof net.minecraft.server.level.ServerLevel sl
                && (role == HullClassifier.Role.SPAA || HullClassifier.isAirDefense(vehicle))
                && com.poseidon.sem_classsystem.compat.sbw.RadarDatalink.isAirRadarContact(aimTarget)) {
            com.poseidon.sem_classsystem.compat.sbw.RadarDatalink.recordLockedTarget(
                    sl, UnitCrewAdapter.getOwnerUuid(this.unit), aimTarget);
        }
        if (!UltimaRatioCompat.isVlsSam(vehicle)) {
            if (seat == vehicle.getTurretControllerIndex()) {
                vehicle.setAiTurretTargetUUID(aimTarget.getStringUUID());
            } else {
                vehicle.getEntityData().set(VehicleEntity.AI_PASSENGER_WEAPON_TARGET_UUID, aimTarget.getStringUUID());
            }
        }
        this.unit.getLookControl().setLookAt(aimTarget, 30.0F, 30.0F);

        int slotRole = VehicleWeapons.selectWeaponForEntity(vehicle, seat, target, this.unit);
        if (slotRole == VehicleWeapons.UNCLASSIFIED) return;

        double coneDeg = slotRole == VehicleWeapons.WEAPON_SPECIAL ? 16.0D : 9.0D;
        VehicleWeapons.tryAiFireAtEntity(vehicle, this.unit, target, coneDeg);
    }

    @Nullable
    private Entity resolveAirTarget(VehicleEntity vehicle) {
        Entity des = com.poseidon.sem_classsystem.compat.sbw.VehicleCrewCoordinator.resolveDesignatedTargetEntity(vehicle, this.unit);
        if (des != null && VehicleWeapons.isValidAirDefenseTarget(this.unit, des)) {
            this.cachedAirTarget = des;
            return des;
        }
        if (this.scanCooldown > 0) {
            this.scanCooldown--;
            return VehicleWeapons.isValidAirDefenseTarget(this.unit, this.cachedAirTarget)
                    ? this.cachedAirTarget : null;
        }
        this.scanCooldown = 10;
        this.cachedAirTarget = VehicleWeapons.resolveAirDefenseTarget(
                vehicle, this.unit, VehicleWeapons.computeAaEngageRange(vehicle), this.cachedAirTarget);
        return this.cachedAirTarget;
    }

    // Pure helper checking if a surviving gunner must take seat 0 to fulfill a relocation/park order.
    public static boolean hasRelocationOrder(Mob mob) {
        if (BoardVehicleGoal.getParkDepot(mob) != null
                || BoardVehicleGoal.getParkFieldSpot(mob) != null
                || BoardVehicleGoal.getDepotQueuePos(mob) != null) {
            return true;
        }
        if (mob instanceof PmcUnitEntity pmc) {
            OrderType ord = pmc.getOrder();
            if (ord == OrderType.MOVE_TO_POSITION
                    || ord == OrderType.FOLLOW_COMMANDER
                    || ord == OrderType.FORM_WEDGE
                    || ord == OrderType.FORM_COLUMN) {
                return true;
            }
            return com.poseidon.sem_classsystem.entity.ai.UnitChunkDutyGoal.dutyOf(pmc) != 0;
        }
        return false;
    }

    private boolean isDriverOnNeedsBreak(VehicleEntity vehicle) {
        AABB box = vehicle.getBoundingBox().inflate(24.0D, 12.0D, 24.0D);
        for (PmcUnitEntity pmc : vehicle.level().getEntitiesOfClass(PmcUnitEntity.class, box)) {
            if (pmc == this.unit || !pmc.isAlive()) continue;
            if (!UnitCrewAdapter.isAllied(this.unit, pmc)) continue;
            if (!com.poseidon.sem_classsystem.needs.UnitNeeds.isOnNeedsBreak(pmc)) continue;
            if (BoardVehicleGoal.resolveAssignedVehicle(pmc) == vehicle) {
                return true;
            }
        }
        return false;
    }

    @Nullable
    private Entity resolveTarget(VehicleEntity vehicle) {
        Entity designated = com.poseidon.sem_classsystem.compat.sbw.VehicleCrewCoordinator.resolveDesignatedTargetEntity(
                vehicle, this.unit);
        if (designated != null) {
            if (designated instanceof LivingEntity le && this.unit.getTarget() != le) {
                this.unit.setTarget(le);
            }
            return designated;
        }
        double range = HullClassifier.isAirplaneHull(vehicle)
                ? ClassSystemConfig.sbwPlaneEngageRange()
                : (HullClassifier.isHelicopterHull(vehicle)
                        ? ClassSystemConfig.sbwHeliEngageRange()
                        : ClassSystemConfig.sbwAtEngageRange());
        int seat = vehicle.getSeatIndex(this.unit);
        LivingEntity best = com.poseidon.sem_classsystem.compat.sbw.VehicleCrewCoordinator.resolveGunnerTarget(
                vehicle, this.unit, seat, range, false);
        if (best != null) {
            if (this.unit.getTarget() != best) {
                this.unit.setTarget(best);
            }
            return best;
        }
        return null;
    }

    // Prevents CaesarEntity.gunnerWantsToAim() (>2 deg view delta from barrel) from re-triggering
    // stabilization while the truck is idle, packing, driving, or rotating its hull toward a target.
    private static void alignGunnerWithCaesarBarrel(VehicleEntity vehicle, Mob gunner) {
        if (!UltimaRatioCompat.isCaesar(vehicle)) return;
        Vec3 dir = vehicle.getShootVec("Main", 1.0F);
        if (dir == null || dir.lengthSqr() < 1.0E-6D) return;
        Vec3 n = dir.normalize();
        float yaw = (float) (net.minecraft.util.Mth.atan2(-n.x, n.z) * (180.0D / Math.PI));
        float pitch = (float) -(net.minecraft.util.Mth.atan2(n.y, Math.hypot(n.x, n.z)) * (180.0D / Math.PI));
        gunner.setYRot(yaw);
        gunner.setYHeadRot(yaw);
        gunner.setXRot(pitch);
    }
}
