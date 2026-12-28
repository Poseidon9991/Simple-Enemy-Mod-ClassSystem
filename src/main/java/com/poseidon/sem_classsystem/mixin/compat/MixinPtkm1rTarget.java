package com.poseidon.sem_classsystem.mixin.compat;

import com.atsuishio.superbwarfare.entity.projectile.Ptkm1rEntity;
import com.atsuishio.superbwarfare.entity.vehicle.base.VehicleEntity;
import com.poseidon.sem_classsystem.compat.sbw.UnitCrewAdapter;
import com.poseidon.sem_classsystem.world.DepotSavedData;
import net.minecraft.server.level.ServerLevel;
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
import java.util.UUID;

// Ensures SBW's PTKM-1R top-attack AT mine reliably locks onto the nearest moving vehicle
// crewed by enemy AI units (RU, US, Terrorists, or opposing PMCs), including when the mine's
// player owner is offline.
@Pseudo
@Mixin(value = Ptkm1rEntity.class, remap = false)
public abstract class MixinPtkm1rTarget {

    @Inject(method = "findTarget", at = @At("TAIL"), require = 0)
    private void semcs$lockHostileCrewedVehicle(CallbackInfo ci) {
        Ptkm1rEntity mine = (Ptkm1rEntity) (Object) this;
        if (mine.level().isClientSide()) return;
        if (!"none".equals(mine.getTarget()) || mine.tickCount % 10 != 0) return;

        LivingEntity mineOwner = mine.getOwner();
        UUID mineOwnerId = mine.getOwnerUUID();
        ServerLevel sl = mine.level() instanceof ServerLevel s ? s : null;
        AABB box = mine.getBoundingBox().inflate(40.0D);
        List<VehicleEntity> vehicles = mine.level().getEntitiesOfClass(VehicleEntity.class, box,
                v -> v.isAlive() && !v.isWreck() && v.onGround() && !v.getPassengers().isEmpty());

        VehicleEntity nearest = null;
        double nearestDistSq = Double.MAX_VALUE;
        for (VehicleEntity v : vehicles) {
            if (mineOwner != null && mineOwner.getVehicle() == v) continue;
            double dx = v.getX() - v.xo;
            double dz = v.getZ() - v.zo;
            boolean moving = (dx * dx + dz * dz) > 0.0020D || v.getDeltaMovement().horizontalDistanceSqr() > 0.0015D;
            if (!moving) continue;

            boolean hasEnemy = false;
            for (Entity passenger : v.getPassengers()) {
                if (!(passenger instanceof Mob crew) || !crew.isAlive()) continue;
                boolean isEnemyCrew;
                if (mineOwner != null) {
                    isEnemyCrew = !UnitCrewAdapter.isAllied(crew, mineOwner);
                } else if (mineOwnerId != null) {
                    UUID crewOwner = UnitCrewAdapter.getOwnerUuid(crew);
                    if (crewOwner != null) {
                        isEnemyCrew = !DepotSavedData.canAccess(sl, crewOwner, mineOwnerId);
                    } else {
                        isEnemyCrew = UnitCrewAdapter.isHostileFaction(crew);
                    }
                } else {
                    isEnemyCrew = UnitCrewAdapter.isHostileFaction(crew);
                }
                if (isEnemyCrew) {
                    hasEnemy = true;
                    break;
                }
            }
            if (!hasEnemy) continue;
            double dSq = mine.distanceToSqr(v);
            if (dSq < nearestDistSq) {
                nearestDistSq = dSq;
                nearest = v;
            }
        }
        if (nearest != null) {
            mine.setTarget(nearest.getStringUUID());
        }
    }
}
