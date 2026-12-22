package com.poseidon.sem_classsystem.compat.sbw.ground;

import com.atsuishio.superbwarfare.entity.vehicle.base.VehicleEntity;
import com.poseidon.sem_classsystem.config.ClassSystemConfig;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.ai.goal.Goal;

import java.util.EnumSet;

// Priority 0 goal: ejects AI crew from critical/burning/wrecked vehicles so they
// survive and continue fighting on foot instead of dying inside a detonating hull.
public class BailOutVehicleGoal extends Goal {

    private final Mob unit;

    public BailOutVehicleGoal(Mob unit) {
        this.unit = unit;
        this.setFlags(EnumSet.noneOf(Flag.class));
    }

    @Override
    public boolean canUse() {
        if (this.unit.level().isClientSide()) return false;
        if (!(this.unit.getVehicle() instanceof VehicleEntity vehicle)) return false;
        if (vehicle.isWreck()) return true;
        if (com.poseidon.sem_classsystem.compat.sbw.HullClassifier.isHelicopterHull(vehicle) && !vehicle.onGround()) {
            return false;
        }
        float hpFrac = vehicle.getMaxHealth() > 0.0F ? vehicle.getHealth() / vehicle.getMaxHealth() : 1.0F;
        if (hpFrac <= (float) ClassSystemConfig.sbwVehicleBailoutHpFrac()) return true;
        return vehicle.isOnFire() && hpFrac <= 0.35F;
    }

    @Override
    public void start() {
        this.unit.stopRiding();
        BoardVehicleGoal.clearVehicle(this.unit);
    }
}
