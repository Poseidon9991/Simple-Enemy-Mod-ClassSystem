package com.poseidon.sem_classsystem.mixin.compat;

import com.poseidon.sem_classsystem.compat.sbw.SbwAllyCompat;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.phys.Vec3;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

// Prevents Ultima Ratio Serval LAD auto C-UAS turret from shooting down friendly AI-piloted
// drones or swarm drones belonging to the owner player, teammates, or allied units.
@Pseudo
@Mixin(targets = "com.nokosse.ultimaratio.entity.ServalLadEntity", remap = false)
public abstract class MixinUrServalLadFriendly {

    @Inject(
            method = "isAutoTarget(Lnet/minecraft/world/entity/Entity;Lnet/minecraft/world/entity/player/Player;Lnet/minecraft/world/phys/Vec3;)Z",
            at = @At("HEAD"), cancellable = true, remap = false, require = 0)
    private void semcs$ignoreFriendlyDrones(Entity entity, Player ownerPlayer, Vec3 shootPos,
                                            CallbackInfoReturnable<Boolean> cir) {
        if (SbwAllyCompat.shouldUrAutoAaIgnore((Entity) (Object) this, ownerPlayer, entity)) {
            cir.setReturnValue(false);
        }
    }
}
