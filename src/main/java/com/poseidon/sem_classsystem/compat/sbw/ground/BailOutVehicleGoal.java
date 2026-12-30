package com.poseidon.sem_classsystem.compat.sbw.ground;

import com.atsuishio.superbwarfare.entity.vehicle.base.VehicleEntity;
import com.poseidon.sem_classsystem.compat.sbw.HullClassifier;
import com.poseidon.sem_classsystem.compat.sbw.VehicleWeapons;
import com.poseidon.sem_classsystem.compat.sbw.air.AirDropSupport;
import com.poseidon.sem_classsystem.compat.sbw.air.DriveAirplaneGoal;
import com.poseidon.sem_classsystem.compat.sbw.air.DriveHelicopterGoal;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.ai.goal.Goal;

import java.util.EnumSet;

// Priority 0 goal: ejects AI crew from critical/burning/wrecked vehicles so they
// survive and continue fighting on foot (with parachute ejection from airborne planes).
public class BailOutVehicleGoal extends Goal {

    private final Mob unit;

    public BailOutVehicleGoal(Mob unit) {
        this.unit = unit;
        this.setFlags(EnumSet.noneOf(Flag.class));
    }

    // Pure helper distinguishing forced-landing HP (<=20%) from imminent mid-air explosion bailout (<=12%).
    public static boolean shouldAirborneHeliBailout(boolean isWreck, float hpFrac) {
        return isWreck || hpFrac <= 0.12F;
    }

    @Override
    public boolean canUse() {
        if (this.unit.level().isClientSide()) return false;
        if (!(this.unit.getVehicle() instanceof VehicleEntity vehicle)) return false;
        if (vehicle.isWreck()) return true;
        if (HullClassifier.isHelicopterHull(vehicle) && !vehicle.onGround()) {
            float hpFrac = vehicle.getMaxHealth() > 0.0F ? vehicle.getHealth() / vehicle.getMaxHealth() : 1.0F;
            return shouldAirborneHeliBailout(false, hpFrac);
        }
        return VehicleWeapons.isCriticalHull(vehicle);
    }

    @Override
    public void start() {
        if (this.unit.getVehicle() instanceof VehicleEntity vehicle && !vehicle.onGround()) {
            if (HullClassifier.isAirplaneHull(vehicle)) {
                int seat = Math.max(0, vehicle.getSeatIndex(this.unit));
                AirDropSupport.ejectWithParachute(this.unit, vehicle, seat);
                return;
            }
            if (HullClassifier.isHelicopterHull(vehicle)
                    && com.poseidon.sem_classsystem.compat.sbw.air.PlaneTerrainScanner.aglAt(vehicle) >= 12.0D) {
                int seat = Math.max(0, vehicle.getSeatIndex(this.unit));
                AirDropSupport.ejectWithParachute(this.unit, vehicle, seat);
                return;
            }
        }
        this.unit.stopRiding();
        BoardVehicleGoal.clearVehicle(this.unit);
        BoardVehicleGoal.clearParkDepot(this.unit);
        BoardVehicleGoal.clearParkFieldSpot(this.unit);
        DriveHelicopterGoal.clearHeliOrders(this.unit);
        DriveAirplaneGoal.clearPlaneOrders(this.unit);
    }
}
