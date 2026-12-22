package com.poseidon.sem_classsystem.compat.sbw.ground;

import com.atsuishio.superbwarfare.entity.vehicle.MortarEntity;
import com.atsuishio.superbwarfare.entity.vehicle.Type63Entity;
import com.atsuishio.superbwarfare.entity.vehicle.base.VehicleEntity;
import com.poseidon.sem_classsystem.compat.sbw.HullClassifier;
import com.poseidon.sem_classsystem.compat.sbw.MortarSupport;
import com.poseidon.sem_classsystem.compat.sbw.UnitCrewAdapter;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.ai.goal.Goal;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.phys.AABB;

import javax.annotation.Nullable;
import java.util.List;

// Allows hostile units (when hostileVehiclesEnabled / hostileMortarsEnabled config is true)
// to opportunistically claim nearby unmanned ground vehicles, emplacements, or mortars.
public class SeekAbandonedVehicleGoal extends Goal {

    private static final double SEARCH_RANGE = 32.0D;
    private static final int SCAN_INTERVAL = 40;

    private final Mob unit;
    private int scanCooldown = 20;

    public SeekAbandonedVehicleGoal(Mob unit) {
        this.unit = unit;
    }

    @Override
    public boolean canUse() {
        if (!UnitCrewAdapter.isHostileFaction(this.unit)) return false;
        if (this.unit.isPassenger()) return false;
        if (BoardVehicleGoal.hasAssignedVehicle(this.unit) || MortarSupport.hasClaim(this.unit)) {
            return false;
        }
        boolean wantVeh = UnitCrewAdapter.canUseVehicles(this.unit);
        boolean wantMortar = UnitCrewAdapter.canUseMortars(this.unit);
        if (!wantVeh && !wantMortar) return false;

        if (this.scanCooldown > 0) {
            this.scanCooldown--;
            return false;
        }
        this.scanCooldown = SCAN_INTERVAL;

        VehicleEntity found = findUnmannedVehicle(wantVeh, wantMortar);
        if (found == null) return false;

        if (found instanceof MortarEntity mortar) {
            MortarSupport.claim(this.unit, mortar);
        } else if (found instanceof Type63Entity type63) {
            MortarSupport.claimType63(this.unit, type63);
        } else {
            BoardVehicleGoal.assignVehicle(this.unit, found, -1);
        }
        return false; // Handoff immediately to BoardVehicleGoal / ManMortarGoal / ManType63Goal
    }

    @Nullable
    private VehicleEntity findUnmannedVehicle(boolean wantVeh, boolean wantMortar) {
        AABB box = this.unit.getBoundingBox().inflate(SEARCH_RANGE, 12.0D, SEARCH_RANGE);
        List<VehicleEntity> list = this.unit.level().getEntitiesOfClass(
                VehicleEntity.class, box, v -> !v.isWreck() && v.getPassengers().size() < v.getMaxPassengers());
        VehicleEntity best = null;
        double bestDistSq = Double.MAX_VALUE;
        for (VehicleEntity v : list) {
            float hpFrac = v.getMaxHealth() > 0.0F ? v.getHealth() / v.getMaxHealth() : 1.0F;
            if (hpFrac <= com.poseidon.sem_classsystem.config.ClassSystemConfig.sbwVehicleBailoutHpFrac()
                    || (v.isOnFire() && hpFrac <= 0.35F)) {
                continue;
            }
            boolean isIndirectCrewWeapon = HullClassifier.isMortar(v) || HullClassifier.isType63(v);
            if (isIndirectCrewWeapon && (!wantMortar || MortarSupport.isClaimedByOther(v, this.unit))) continue;
            if (!isIndirectCrewWeapon) {
                if (HullClassifier.roleOf(v) == HullClassifier.Role.ARTILLERY) continue;
                if (!UnitCrewAdapter.canCrewVehicle(this.unit, v)) continue;
                if (!HullClassifier.isGroundHull(v) && !HullClassifier.isHelicopterHull(v)) continue;
            }
            // Never climb into a player-occupied or enemy-crewed vehicle
            boolean hasNonAlly = false;
            for (Entity p : v.getPassengers()) {
                if (p instanceof Player || (p instanceof Mob m && !UnitCrewAdapter.isAllied(this.unit, m))) {
                    hasNonAlly = true;
                    break;
                }
            }
            if (hasNonAlly) continue;
            double dSq = this.unit.distanceToSqr(v);
            if (dSq < bestDistSq) {
                bestDistSq = dSq;
                best = v;
            }
        }
        return best;
    }
}
