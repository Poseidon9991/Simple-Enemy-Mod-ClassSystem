// Soft-dep mixin for SBW Helldivers OrbitalLaserEntity (covers owner == null edge case)
package com.poseidon.sem_classsystem.mixin.compat;

import com.poseidon.sem_classsystem.compat.TurretAllyCompat;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

@Pseudo
@Mixin(targets = "com.example.sbwhelldiver.entity.OrbitalLaserEntity", remap = false)
public abstract class MixinHelldiversOrbitalLaser {

    @Inject(method = "valid", at = @At("HEAD"), cancellable = true, remap = false, require = 0)
    private void semcs$ignoreFriendlyUnits(LivingEntity candidate, CallbackInfoReturnable<Boolean> cir) {
        if (TurretAllyCompat.shouldTurretIgnore((Entity) (Object) this, candidate)) {
            cir.setReturnValue(false);
        }
    }
}
