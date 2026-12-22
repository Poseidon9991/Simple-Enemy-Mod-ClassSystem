package com.poseidon.sem_classsystem.compat.sbw.ground;

import com.atsuishio.superbwarfare.data.vehicle.subdata.VehicleType;
import com.atsuishio.superbwarfare.entity.vehicle.base.VehicleEntity;
import com.poseidon.sem_classsystem.compat.sbw.FcpCompat;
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

// Static emplacement crew AI (TOW, Kornet, ZiS-3, HMG, AA turrets).
// Persistent assignment is saved via BoardVehicleGoal so crews re-man after reload.
public class ManEmplacementGoal extends Goal {

    private final Mob unit;
    private int scanCooldown = 0;
    private Entity cachedAirTarget = null;

    public ManEmplacementGoal(Mob unit) {
        this.unit = unit;
        this.setFlags(EnumSet.of(Flag.LOOK));
    }

    @Override
    public boolean canUse() {
        if (!UnitCrewAdapter.canUseVehicles(this.unit)) return false;
        if (!(this.unit.getVehicle() instanceof VehicleEntity vehicle)) return false;
        if (vehicle.isWreck()) return false;
        if (!HullClassifier.isEmplacement(vehicle) || HullClassifier.isMortar(vehicle)) return false;
        return VehicleWeapons.controlsVehicleWeapon(this.unit);
    }

    @Override
    public boolean canContinueToUse() {
        return canUse();
    }

    @Override
    public void start() {
        if (this.unit.getVehicle() instanceof VehicleEntity vehicle) {
            if (!BoardVehicleGoal.hasAssignedVehicle(this.unit)) {
                BoardVehicleGoal.assignVehicle(this.unit, vehicle, vehicle.getSeatIndex(this.unit));
            }
            if (!UnitCrewAdapter.isOwned(this.unit)) {
                FcpCompat.fillCombatLoad(vehicle);
            }
        }
    }

    private static void setWeaponTargetUuid(VehicleEntity vehicle, int seat, String uuid) {
        if (seat == vehicle.getTurretControllerIndex()) {
            vehicle.setAiTurretTargetUUID(uuid);
        } else {
            vehicle.getEntityData().set(VehicleEntity.AI_PASSENGER_WEAPON_TARGET_UUID, uuid);
        }
    }

    @Override
    public void stop() {
        if (this.unit.getVehicle() instanceof VehicleEntity vehicle) {
            setWeaponTargetUuid(vehicle, vehicle.getSeatIndex(this.unit), "");
        }
        UnitCrewAdapter.setInCombat(this.unit, false);
    }

    @Override
    public void tick() {
        if (!(this.unit.getVehicle() instanceof VehicleEntity vehicle)) return;
        int seat = vehicle.getSeatIndex(this.unit);
        if (seat < 0) return;

        if (this.unit instanceof PmcUnitEntity pmc && pmc.getOrder() == OrderType.CEASE_FIRE) {
            UnitCrewAdapter.setInCombat(this.unit, false);
            setWeaponTargetUuid(vehicle, seat, "");
            return;
        }

        if (HullClassifier.roleOf(vehicle) == HullClassifier.Role.ARTILLERY) {
            if (this.unit.getTarget() != null) {
                this.unit.setTarget(null);
            }
            vehicle.setAiTurretTargetUUID("");
            vehicle.getEntityData().set(VehicleEntity.AI_PASSENGER_WEAPON_TARGET_UUID, "");

            double minArtyRange = VehicleWeapons.computeArtilleryMinRange(vehicle);
            double maxArtyRange = VehicleWeapons.computeArtilleryMaxRange(vehicle);
            Vec3 missionPos = MortarSupport.getActiveFireMission(this.unit);
            if (missionPos == null
                    || vehicle.distanceToSqr(missionPos) < minArtyRange * minArtyRange
                    || vehicle.distanceToSqr(missionPos) > maxArtyRange * maxArtyRange) {
                UnitCrewAdapter.setInCombat(this.unit, false);
                return;
            }
            UnitCrewAdapter.setInCombat(this.unit, true);
            VehicleWeapons.aimAndFireArtilleryMission(vehicle, this.unit, missionPos);
            return;
        }

        Entity target = HullClassifier.isAirDefense(vehicle)
                ? resolveAirTarget(vehicle)
                : resolveTarget(vehicle);
        if (target == null) {
            UnitCrewAdapter.setInCombat(this.unit, false);
            setWeaponTargetUuid(vehicle, seat, "");
            return;
        }

        UnitCrewAdapter.setInCombat(this.unit, true);
        Entity aimTarget = target.getVehicle() != null ? target.getVehicle() : target;
        setWeaponTargetUuid(vehicle, seat, aimTarget.getStringUUID());
        this.unit.getLookControl().setLookAt(aimTarget, 30.0F, 30.0F);

        int slotRole = VehicleWeapons.selectWeaponForEntity(vehicle, seat, target, this.unit);
        if (slotRole == VehicleWeapons.UNCLASSIFIED) return;

        double coneDeg = slotRole == VehicleWeapons.WEAPON_SPECIAL ? 14.0D : 9.0D;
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
        double range = vehicle.getVehicleType() == VehicleType.AA
                ? ClassSystemConfig.sbwAaRange()
                : ClassSystemConfig.sbwAtEngageRange();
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
                dSq *= 0.65D;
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
