// Mixin package - makes PMC/BHQ units recognized as allies by players and player-owned turrets
package com.poseidon.sem_classsystem.mixin;

import com.poseidon.sem_classsystem.compat.TurretAllyCompat;
import net.minecraft.world.entity.Entity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

@Mixin(Entity.class)
public abstract class MixinEntityAlliance {

    @Inject(method = "isAlliedTo(Lnet/minecraft/world/entity/Entity;)Z", at = @At("HEAD"), cancellable = true)
    private void semcs$pmcAlliedCheck(Entity other, CallbackInfoReturnable<Boolean> cir) {
        if (TurretAllyCompat.isAlliedPair((Entity) (Object) this, other)) {
            cir.setReturnValue(true);
        }
    }
}
