package com.poseidon.sem_classsystem.mixin.compat;

import com.poseidon.sem_classsystem.compat.sbw.SbwAllyCompat;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.player.Player;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

// Prevents Ultima Ratio Mamba & VL MICA auto-fire (and radar-fed missile intercepts) from
// shooting down the owner player, teammates, PMC/BHQ/VDF/friendly-US units (which extend
// Monster/Enemy), their helicopters/vehicles, their drones, or their missiles.
@Pseudo
@Mixin(targets = "com.nokosse.ultimaratio.entity.MambaEntity", remap = false)
public abstract class MixinUrMambaFriendly {

    @Inject(
            method = "isAutoTarget(Lnet/minecraft/world/entity/Entity;Lnet/minecraft/world/entity/player/Player;D)Z",
            at = @At("HEAD"), cancellable = true, remap = false, require = 0)
    private void semcs$ignoreFriendlyUnitsAndAllies(Entity entity, Player ownerPlayer, double minY,
                                                    CallbackInfoReturnable<Boolean> cir) {
        if (SbwAllyCompat.shouldUrAutoAaIgnore((Entity) (Object) this, ownerPlayer, entity)) {
            cir.setReturnValue(false);
        }
    }
}
