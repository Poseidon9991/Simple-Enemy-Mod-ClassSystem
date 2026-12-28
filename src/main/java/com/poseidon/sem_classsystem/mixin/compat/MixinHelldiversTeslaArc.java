// Soft-dep mixin for SBW Helldivers TeslaArc (stops Tesla Tower & K-9 chain arcs zapping friendly units)
package com.poseidon.sem_classsystem.mixin.compat;

import com.poseidon.sem_classsystem.compat.TurretAllyCompat;
import net.minecraft.world.entity.LivingEntity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

@Pseudo
@Mixin(targets = "com.example.sbwhelldiver.entity.TeslaArc", remap = false)
public abstract class MixinHelldiversTeslaArc {

    @Inject(method = "eligible", at = @At("HEAD"), cancellable = true, remap = false, require = 0)
    private void semcs$skipFriendlyUnits(LivingEntity target, CallbackInfoReturnable<Boolean> cir) {
        if (TurretAllyCompat.shouldTurretIgnore(null, target)) {
            cir.setReturnValue(false);
        }
    }
}
