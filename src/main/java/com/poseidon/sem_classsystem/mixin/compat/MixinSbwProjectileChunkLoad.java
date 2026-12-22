package com.poseidon.sem_classsystem.mixin.compat;

import com.atsuishio.superbwarfare.entity.projectile.FastThrowableProjectile;
import com.atsuishio.superbwarfare.entity.vehicle.base.VehicleEntity;
import com.poseidon.sem_classsystem.compat.sbw.HullClassifier;
import com.poseidon.sem_classsystem.compat.sbw.MortarSupport;
import com.poseidon.sem_classsystem.compat.sbw.UnitCrewAdapter;
import net.minecraft.world.entity.Mob;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

// Ensures any SBW/FCP projectile fired by an artillery/mortar crew keeps chunks loaded
// across long-range (500-1200m) flight paths even if its class defaults forceLoadChunk() to false.
@Pseudo
@Mixin(value = FastThrowableProjectile.class, remap = false)
public abstract class MixinSbwProjectileChunkLoad {

    @Inject(method = "forceLoadChunk", at = @At("HEAD"), cancellable = true, require = 0)
    private void semcs$forceLoadArtilleryProjectile(CallbackInfoReturnable<Boolean> cir) {
        FastThrowableProjectile self = (FastThrowableProjectile) (Object) this;
        if (self.getOwner() instanceof Mob mob && UnitCrewAdapter.isCrewCapable(mob)) {
            net.minecraft.world.phys.Vec3 mission = MortarSupport.getActiveFireMission(mob);
            if (mission != null && mob.distanceToSqr(mission) > 160.0D * 160.0D) {
                cir.setReturnValue(true);
            }
        }
    }
}
