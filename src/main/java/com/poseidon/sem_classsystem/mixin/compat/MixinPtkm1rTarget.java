package com.poseidon.sem_classsystem.mixin.compat;

import com.atsuishio.superbwarfare.entity.projectile.Ptkm1rEntity;
import com.atsuishio.superbwarfare.entity.vehicle.base.VehicleEntity;
import com.poseidon.sem_classsystem.compat.sbw.UnitCrewAdapter;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.phys.AABB;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import java.util.List;

// Ensures SBW's PTKM-1R top-attack AT mine reliably locks onto moving vehicles
// crewed by enemy AI units (RU, US, Terrorists, or opposing PMCs), even when
// SBW's travel() clears deltaMovement or speed is below the 0.009 threshold.
@Pseudo
@Mixin(value = Ptkm1rEntity.class, remap = false)
public abstract class MixinPtkm1rTarget {

    @Inject(method = "findTarget", at = @At("TAIL"), require = 0)
    private void semcs$lockHostileCrewedVehicle(CallbackInfo ci) {
        Ptkm1rEntity mine = (Ptkm1rEntity) (Object) this;
        if (mine.level().isClientSide()) return;
        if (!"none".equals(mine.getTarget()) || mine.tickCount % 10 != 0) return;

        LivingEntity mineOwner = mine.getOwner();
        AABB box = mine.getBoundingBox().inflate(40.0D);
        List<VehicleEntity> vehicles = mine.level().getEntitiesOfClass(VehicleEntity.class, box,
                v -> v.isAlive() && !v.isWreck() && v.onGround() && !v.getPassengers().isEmpty());

        for (VehicleEntity v : vehicles) {
            if (mineOwner != null && mineOwner.getVehicle() == v) continue;
            double dx = v.getX() - v.xo;
            double dz = v.getZ() - v.zo;
            boolean moving = (dx * dx + dz * dz) > 0.0020D || v.getDeltaMovement().horizontalDistanceSqr() > 0.0015D;
            if (!moving) continue;

            for (Entity passenger : v.getPassengers()) {
                if (!(passenger instanceof Mob crew) || !crew.isAlive()) continue;
                boolean isEnemyCrew = (mineOwner != null && !UnitCrewAdapter.isAllied(crew, mineOwner))
                        || (mineOwner == null && UnitCrewAdapter.isHostileFaction(crew));
                if (isEnemyCrew) {
                    mine.setTarget(v.getStringUUID());
                    return;
                }
            }
        }
    }
}
