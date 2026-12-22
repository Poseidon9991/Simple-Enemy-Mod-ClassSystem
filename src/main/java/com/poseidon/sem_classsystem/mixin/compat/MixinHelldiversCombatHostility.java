// Soft-dep mixin for SBW Helldivers CombatHostility (all sentries, Guard Dogs, Pelican cannon)
package com.poseidon.sem_classsystem.mixin.compat;

import com.poseidon.sem_classsystem.compat.TurretAllyCompat;
import net.minecraft.world.entity.LivingEntity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

@Pseudo
@Mixin(targets = "com.example.sbwhelldiver.entity.CombatHostility", remap = false)
public abstract class MixinHelldiversCombatHostility {

    @Inject(method = "isHostileTo", at = @At("HEAD"), cancellable = true, remap = false, require = 0)
    private void semcs$ignoreFriendlyUnits(LivingEntity candidate, LivingEntity owner,
                                           boolean includeNeutral, CallbackInfoReturnable<Boolean> cir) {
        if (TurretAllyCompat.shouldTurretIgnore(owner, candidate)) {
            cir.setReturnValue(false);
        }
    }
}
