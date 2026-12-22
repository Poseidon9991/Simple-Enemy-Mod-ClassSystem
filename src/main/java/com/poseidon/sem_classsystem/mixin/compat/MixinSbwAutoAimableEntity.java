// Soft-dep mixin for Superb Warfare AutoAimableEntity (HPJ-11, Laser Tower, Waveforce Tower)
package com.poseidon.sem_classsystem.mixin.compat;

import com.poseidon.sem_classsystem.compat.TurretAllyCompat;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.phys.Vec3;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

@Pseudo
@Mixin(targets = "com.atsuishio.superbwarfare.entity.vehicle.base.AutoAimableEntity", remap = false)
public abstract class MixinSbwAutoAimableEntity {

    // Called during 0.8.x seekNearLivingEntity (before the instanceof Enemy check)
    // and in autoAim() right before firing on both 0.8.x and newer TowerAI builds.
    @Inject(method = "checkNoClip", at = @At("HEAD"), cancellable = true, remap = false, require = 0)
    private void semcs$ignoreFriendlyUnitsInCheckNoClip(Entity target, Vec3 pos,
                                                        CallbackInfoReturnable<Boolean> cir) {
        if (TurretAllyCompat.shouldTurretIgnore((Entity) (Object) this, target)) {
            cir.setReturnValue(false);
        }
    }

    @Inject(method = "basicEnemyFilter", at = @At("HEAD"), cancellable = true, remap = false, require = 0)
    private void semcs$ignoreFriendlyUnitsInBasicFilter(Entity entity,
                                                        CallbackInfoReturnable<Boolean> cir) {
        if (TurretAllyCompat.shouldTurretIgnore((Entity) (Object) this, entity)) {
            cir.setReturnValue(false);
        }
    }
}
