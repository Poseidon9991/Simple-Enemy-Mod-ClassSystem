package com.poseidon.sem_classsystem.compat.sbw.ground;

import com.atsuishio.superbwarfare.entity.vehicle.base.VehicleEntity;
import com.poseidon.sem_classsystem.compat.sbw.HullClassifier;
import com.poseidon.sem_classsystem.compat.sbw.MortarSupport;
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
import java.util.List;

// Non-driver gunner AI for multi-seat ground vehicles (including FCP 2.0+ separate turrets).
public class TurretGunnerGoal extends Goal {

    private final Mob unit;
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
        if (!HullClassifier.isDrivableGroundHull(vehicle) && !HullClassifier.isHelicopterHull(vehicle)) return false;
        int seat = vehicle.getSeatIndex(this.unit);
        return seat > 0 && VehicleWeapons.controlsVehicleWeapon(this.unit);
    }

    @Override
    public boolean canContinueToUse() {
        return canUse();
    }

    @Override
    public void start() {
        if (this.unit.getVehicle() instanceof VehicleEntity vehicle
                && !BoardVehicleGoal.hasAssignedVehicle(this.unit)) {
            BoardVehicleGoal.assignVehicle(this.unit, vehicle, vehicle.getSeatIndex(this.unit));
        }
    }

    @Override
    public void stop() {
        if (this.unit.getVehicle() instanceof VehicleEntity vehicle) {
            int seat = vehicle.getSeatIndex(this.unit);
            if (seat == vehicle.getTurretControllerIndex()) {
                vehicle.setAiTurretTargetUUID("");
            } else {
                vehicle.getEntityData().set(VehicleEntity.AI_PASSENGER_WEAPON_TARGET_UUID, "");
            }
        }
        UnitCrewAdapter.setInCombat(this.unit, false);
    }

    @Override
    public void tick() {
        if (!(this.unit.getVehicle() instanceof VehicleEntity vehicle)) return;
        int seat = vehicle.getSeatIndex(this.unit);
        if (seat <= 0) return;

        // Driver takeover: only step up to seat 0 if seat 0 is empty AND either this is a
        // helicopter, seat 0 also has weapons, or we are NOT occupying the dedicated cannon seat.
        boolean seat0Empty = !VehicleWeapons.isSeatOccupied(vehicle, 0);
        boolean shouldStayOnCannon = !HullClassifier.isHelicopterHull(vehicle)
                && VehicleWeapons.isCannonSeat(vehicle, seat)
                && !VehicleWeapons.seatHasWeapon(vehicle, 0);
        if (seat0Empty && !shouldStayOnCannon && !isDriverOnNeedsBreak(vehicle)) {
            boolean canDrive = HullClassifier.isHelicopterHull(vehicle)
                    ? UnitCrewAdapter.canFlyHelicopters(this.unit)
                    : UnitCrewAdapter.canUseVehicles(this.unit);
            if (!canDrive) {
                this.driverlessTicks = 0;
            } else {
                this.driverlessTicks++;
                if (this.driverlessTicks >= 20) {
                    this.driverlessTicks = 0;
                    if (vehicle.changeSeat(this.unit, 0)) {
                        BoardVehicleGoal.assignVehicle(this.unit, vehicle, 0);
                    } else {
                        this.unit.stopRiding();
                        BoardVehicleGoal.assignVehicle(this.unit, vehicle, 0);
                    }
                    return;
                }
            }
        } else {
            this.driverlessTicks = 0;
        }

        if (this.unit instanceof PmcUnitEntity pmc && pmc.getOrder() == OrderType.CEASE_FIRE) {
            UnitCrewAdapter.setInCombat(this.unit, false);
            if (seat == vehicle.getTurretControllerIndex()) {
                vehicle.setAiTurretTargetUUID("");
            } else {
                vehicle.getEntityData().set(VehicleEntity.AI_PASSENGER_WEAPON_TARGET_UUID, "");
            }
            return;
        }

        HullClassifier.Role role = HullClassifier.roleOf(vehicle);
        if (role == HullClassifier.Role.ARTILLERY) {
            if (this.unit.getTarget() != null) {
                this.unit.setTarget(null);
            }
            vehicle.setAiTurretTargetUUID("");
            vehicle.getEntityData().set(VehicleEntity.AI_PASSENGER_WEAPON_TARGET_UUID, "");

            Vec3 missionPos = MortarSupport.getActiveFireMission(this.unit);
            if (missionPos == null) {
                UnitCrewAdapter.setInCombat(this.unit, false);
                return;
            }
            double minArtyRange = VehicleWeapons.computeArtilleryMinRange(vehicle);
            double maxArtyRange = VehicleWeapons.computeArtilleryMaxRange(vehicle);
            double missionDistSq = vehicle.distanceToSqr(missionPos);
            if (missionDistSq < minArtyRange * minArtyRange
                    || missionDistSq > maxArtyRange * maxArtyRange) {
                UnitCrewAdapter.setInCombat(this.unit, false);
                return;
            }
            UnitCrewAdapter.setInCombat(this.unit, true);
            VehicleWeapons.aimAndFireArtilleryMission(vehicle, this.unit, missionPos);
            return;
        }

        Entity target = (role == HullClassifier.Role.SPAA || HullClassifier.isAirDefense(vehicle))
                ? resolveAirTarget(vehicle)
                : resolveTarget(vehicle);
        if (target == null) {
            UnitCrewAdapter.setInCombat(this.unit, false);
            if (seat == vehicle.getTurretControllerIndex()) {
                vehicle.setAiTurretTargetUUID("");
            } else {
                vehicle.getEntityData().set(VehicleEntity.AI_PASSENGER_WEAPON_TARGET_UUID, "");
            }
            return;
        }

        UnitCrewAdapter.setInCombat(this.unit, true);
        Entity aimTarget = target.getVehicle() != null ? target.getVehicle() : target;
        if (seat == vehicle.getTurretControllerIndex()) {
            vehicle.setAiTurretTargetUUID(aimTarget.getStringUUID());
        } else {
            vehicle.getEntityData().set(VehicleEntity.AI_PASSENGER_WEAPON_TARGET_UUID, aimTarget.getStringUUID());
        }
        this.unit.getLookControl().setLookAt(aimTarget, 30.0F, 30.0F);

        int slotRole = VehicleWeapons.selectWeaponForEntity(vehicle, seat, target, this.unit);
        if (slotRole == VehicleWeapons.UNCLASSIFIED) return;

        double coneDeg = slotRole == VehicleWeapons.WEAPON_SPECIAL ? 12.0D : 9.0D;
        VehicleWeapons.tryAiFireAtEntity(vehicle, this.unit, target, coneDeg);
    }

    @Nullable
    private Entity resolveAirTarget(VehicleEntity vehicle) {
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
    private LivingEntity resolveTarget(VehicleEntity vehicle) {
        if (this.unit instanceof PmcUnitEntity pmc && pmc.getOrder() == OrderType.ATTACK_THAT_TARGET) {
            int designatedId = pmc.getAttackTargetId();
            if (designatedId >= 0 && vehicle.level().getEntity(designatedId) instanceof LivingEntity des
                    && UnitCrewAdapter.isValidTarget(this.unit, des)) {
                this.unit.setTarget(des);
                return des;
            }
        }
        HullClassifier.Role role = HullClassifier.roleOf(vehicle);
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
        double bestDistSq = Double.MAX_VALUE;
        for (LivingEntity cand : candidates) {
            double dSq = vehicle.distanceToSqr(cand);
            if (VehicleWeapons.isArmoredTarget(cand)) {
                dSq *= 0.70D;
            }
            if (dSq < bestDistSq) {
                bestDistSq = dSq;
                best = cand;
            }
        }
        if (best != null) {
            this.unit.setTarget(best);
        }
        return best;
    }
}
