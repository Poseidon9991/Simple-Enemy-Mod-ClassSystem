// Soft-dep mixin for newer Superb Warfare builds using TowerAI$TeamResolver
package com.poseidon.sem_classsystem.mixin.compat;

import com.atsuishio.superbwarfare.entity.vehicle.base.AutoAimableEntity;
import com.poseidon.sem_classsystem.compat.TurretAllyCompat;
import net.minecraft.world.entity.Entity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

@Pseudo
@Mixin(targets = "com.atsuishio.superbwarfare.entity.vehicle.ai.TowerAI$TeamResolver", remap = false)
public abstract class MixinSbwTowerAITeamResolver {

    @Inject(method = "isHostile", at = @At("HEAD"), cancellable = true, remap = false, require = 0)
    private static void semcs$ignoreFriendlyUnits(AutoAimableEntity tower, Entity target,
                                                  CallbackInfoReturnable<Boolean> cir) {
        if (TurretAllyCompat.shouldTurretIgnore(tower, target)) {
            cir.setReturnValue(false);
        }
    }
}
