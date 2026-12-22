package com.poseidon.sem_classsystem.mixin.compat;

import com.atsuishio.superbwarfare.entity.vehicle.damage.DamageModifier;
import com.tacz.guns.entity.EntityKineticBullet;
import net.minecraft.tags.DamageTypeTags;
import net.minecraft.world.damagesource.DamageSource;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Redirect;

// Low-priority (900, require=0) TaCZ bullet/blast damage translation against SBW vehicles.
// Yields cleanly if FCP 2.0+ or DNV already owns DamageModifier.compute on VehicleEntity.hurt.
@Pseudo
@Mixin(targets = "com.atsuishio.superbwarfare.entity.vehicle.base.VehicleEntity", priority = 900)
public abstract class MixinVehicleDamageRedirect {

    @Redirect(
            method = {"hurt(Lnet/minecraft/world/damagesource/DamageSource;F)Z", "m_6469_(Lnet/minecraft/world/damagesource/DamageSource;F)Z"},
            at = @At(
                    value = "INVOKE",
                    target = "Lcom/atsuishio/superbwarfare/entity/vehicle/damage/DamageModifier;compute(Lnet/minecraft/world/damagesource/DamageSource;F)F",
                    remap = false
            ),
            remap = false,
            require = 0
    )
    private float semcs$translateTaczBulletDamage(DamageModifier modifier, DamageSource source, float amount) {
        float computed = modifier.compute(source, amount);
        if (computed <= 0.0F && source.getDirectEntity() instanceof EntityKineticBullet) {
            if (source.is(DamageTypeTags.IS_EXPLOSION)) {
                return Math.max(0.0F, amount * 0.65F);
            }
        }
        return computed;
    }
}
