package com.poseidon.sem_classsystem.compat.sbw.ground;

import com.atsuishio.superbwarfare.entity.vehicle.MortarEntity;
import com.atsuishio.superbwarfare.entity.vehicle.Type63Entity;
import com.atsuishio.superbwarfare.entity.vehicle.base.VehicleEntity;
import com.poseidon.sem_classsystem.compat.sbw.DragonRiseCompat;
import com.poseidon.sem_classsystem.compat.sbw.HullClassifier;
import com.poseidon.sem_classsystem.compat.sbw.MortarSupport;
import com.poseidon.sem_classsystem.compat.sbw.UltimaRatioCompat;
import com.poseidon.sem_classsystem.compat.sbw.UnitCrewAdapter;
import com.poseidon.sem_classsystem.compat.sbw.VehicleWeapons;
import com.poseidon.sem_classsystem.registry.SemcsRegistries;
import net.minecraft.core.BlockPos;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.ai.goal.Goal;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.phys.AABB;

import javax.annotation.Nullable;
import java.util.List;

// Allows non-PMC/BHQ NPC faction units (RU, US, Terrorist, VDF)
// to opportunistically claim and operate nearby unmanned ground vehicles, AA, helicopters, emplacements, or mortars.
// PMC and BHQ units NEVER steal vehicles on their own; they board only when explicitly commanded.
public class SeekAbandonedVehicleGoal extends Goal {

    private static final double SEARCH_RANGE = 32.0D;
    private static final int SCAN_INTERVAL = 40;

    private final Mob unit;
    private int scanCooldown;

    public SeekAbandonedVehicleGoal(Mob unit) {
        this.unit = unit;
        this.scanCooldown = Math.abs(unit.getId()) % SCAN_INTERVAL;
    }

    @Override
    public boolean canUse() {
        if (!UnitCrewAdapter.canAutoScavengeVehicles(this.unit)) return false;
        if (this.unit.isPassenger()) return false;
        if (BoardVehicleGoal.hasAssignedVehicle(this.unit) || MortarSupport.hasClaim(this.unit)) {
            return false;
        }
        boolean wantVeh = UnitCrewAdapter.canUseVehicles(this.unit)
                || UnitCrewAdapter.canFlyHelicopters(this.unit)
                || UnitCrewAdapter.canFlyAirplanes(this.unit);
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
                VehicleEntity.class, box,
                v -> !v.isWreck() && (HullClassifier.isMortar(v) || HullClassifier.isType63(v)
                        || v.getPassengers().size() < v.getMaxPassengers()));
        VehicleEntity best = null;
        double bestDistSq = Double.MAX_VALUE;
        for (VehicleEntity v : list) {
            if (VehicleWeapons.isCriticalHull(v)) {
                continue;
            }
            boolean isIndirectCrewWeapon = HullClassifier.isMortar(v) || HullClassifier.isType63(v);
            if (isIndirectCrewWeapon && (!wantMortar || MortarSupport.isClaimedByOther(v, this.unit))) continue;
            if (!isIndirectCrewWeapon) {
                if (DragonRiseCompat.isUtilityBuilding(v)
                        || HullClassifier.roleOf(v) == HullClassifier.Role.ARTILLERY
                        || UltimaRatioCompat.isTriomphant(v)) continue;
                if (!UnitCrewAdapter.canCrewVehicle(this.unit, v)) continue;
                if (!HullClassifier.isGroundHull(v) && !HullClassifier.isAirHull(v) && !HullClassifier.isShipHull(v)) continue;
                int openSeats = v.getMaxPassengers() - v.getPassengers().size();
                if (countNearbyClaimants(v) >= openSeats) continue;
            }
            // Friendly NPC patrols shouldn't drive off with vehicles parked on a player's Vehicle Depot pad
            if (UnitCrewAdapter.isFriendlyNpcFaction(this.unit) && isParkedOnDepotPad(v)) {
                continue;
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

    private int countNearbyClaimants(VehicleEntity v) {
        int count = 0;
        for (Mob other : v.level().getEntitiesOfClass(Mob.class, v.getBoundingBox().inflate(SEARCH_RANGE, 12.0D, SEARCH_RANGE))) {
            if (other == this.unit || !other.isAlive() || other.isPassenger()) continue;
            if (!UnitCrewAdapter.isCrewCapable(other)) continue;
            if (BoardVehicleGoal.resolveAssignedVehicle(other) == v) {
                count++;
            }
        }
        return count;
    }

    private static boolean isParkedOnDepotPad(VehicleEntity v) {
        BlockPos base = v.blockPosition();
        int rad = HullClassifier.isAirplaneHull(v) ? 2 : (HullClassifier.isShipHull(v) ? 3 : 0);
        for (int dx = -rad; dx <= rad; dx++) {
            for (int dz = -rad; dz <= rad; dz++) {
                for (int dy = 0; dy <= 2; dy++) {
                    var st = v.level().getBlockState(base.offset(dx, -dy, dz));
                    if (st.is(SemcsRegistries.VEHICLE_DEPOT.get())
                            || st.is(SemcsRegistries.AIRFIELD_RUNWAY.get())
                            || st.is(SemcsRegistries.NAVAL_PIER.get())) {
                        return true;
                    }
                }
            }
        }
        return false;
    }
}
