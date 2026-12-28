// Mixin package - allow commander-ordered attacks (ATTACK_THAT_TARGET) to damage allied units
package com.poseidon.sem_classsystem.mixin;

import com.poseidon.sem_classsystem.compat.TurretAllyCompat;
import net.minecraft.world.entity.Entity;
import net.nekoyuni.SimpleEnemyMod.entity.unit.util.UnitFactionTags;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

@Mixin(value = UnitFactionTags.class, remap = false)
public abstract class MixinUnitFactionTags {

    @Inject(method = "isFriendlyFire", at = @At("HEAD"), cancellable = true, remap = false)
    private static void semcs$allowCommandedAllyAttack(Entity victim, Entity attacker,
                                                       CallbackInfoReturnable<Boolean> cir) {
        if (TurretAllyCompat.isExplicitAttackTarget(attacker, victim)
                || TurretAllyCompat.isExplicitAttackTarget(victim, attacker)) {
            cir.setReturnValue(false);
        }
    }
}
