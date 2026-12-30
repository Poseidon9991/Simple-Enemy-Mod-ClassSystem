package com.poseidon.sem_classsystem.mixin.compat;

import com.atsuishio.superbwarfare.entity.vehicle.base.VehicleEntity;
import com.atsuishio.superbwarfare.entity.vehicle.damage.DamageModifier;
import com.poseidon.sem_classsystem.compat.sbw.VehicleCrewCoordinator;
import com.poseidon.sem_classsystem.compat.sbw.VehicleWeapons;
import com.poseidon.sem_classsystem.compat.sbw.air.AircraftCountermeasures;
import com.tacz.guns.entity.EntityKineticBullet;
import net.minecraft.tags.DamageTypeTags;
import net.minecraft.world.damagesource.DamageSource;
import net.minecraft.world.entity.Entity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.Redirect;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

import java.lang.reflect.Method;

// Low-priority (900, require=0) TaCZ bullet/blast damage translation against SBW vehicles,
// airborne aircraft single-hit missile damage cap, player chaff deployment on actual flare release,
// plus alerting vehicle crew to whichever enemy just damaged their vehicle.
@Pseudo
@Mixin(targets = "com.atsuishio.superbwarfare.entity.vehicle.base.VehicleEntity", priority = 900)
public abstract class MixinVehicleDamageRedirect {

    @Unique
    private static volatile Method semcs$compute3Arg;
    @Unique
    private static volatile boolean semcs$compute3ArgResolved;

    @Unique
    private int semcs$decoyCdBefore = 0;
    @Unique
    private int semcs$decoyCountBefore = -1;
    @Unique
    private boolean semcs$decoyArmed = false;

    @Unique
    private static float semcs$adjustComputedDamage(VehicleEntity self, float computed, DamageSource source, float amount) {
        if (computed <= 0.0F && source.getDirectEntity() instanceof EntityKineticBullet) {
            if (source.is(DamageTypeTags.IS_EXPLOSION)) {
                computed = Math.max(0.0F, amount * 0.65F);
            }
        }
        return AircraftCountermeasures.capAirborneAircraftDamage(self, source, computed);
    }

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
        return semcs$adjustComputedDamage((VehicleEntity) (Object) this, modifier.compute(source, amount), source, amount);
    }

    @Redirect(
            method = {"hurt(Lnet/minecraft/world/damagesource/DamageSource;F)Z", "m_6469_(Lnet/minecraft/world/damagesource/DamageSource;F)Z"},
            at = @At(
                    value = "INVOKE",
                    target = "Lcom/atsuishio/superbwarfare/entity/vehicle/damage/DamageModifier;compute(Lnet/minecraft/world/entity/Entity;Lnet/minecraft/world/damagesource/DamageSource;F)F",
                    remap = false
            ),
            remap = false,
            require = 0
    )
    private float semcs$translateTaczBulletDamageV2(DamageModifier modifier, Entity entity, DamageSource source, float amount) {
        if (!semcs$compute3ArgResolved) {
            try {
                semcs$compute3Arg = DamageModifier.class.getMethod("compute", Entity.class, DamageSource.class, float.class);
            } catch (NoSuchMethodException ignored) {
            }
            semcs$compute3ArgResolved = true;
        }
        if (semcs$compute3Arg == null) {
            return amount;
        }
        try {
            float computed = ((Number) semcs$compute3Arg.invoke(modifier, entity, source, amount)).floatValue();
            return semcs$adjustComputedDamage((VehicleEntity) (Object) this, computed, source, amount);
        } catch (ReflectiveOperationException ignored) {
            return amount;
        }
    }

    // Record ANY hostile hit/ricochet at HEAD (even when tank armor bounces rifle bullets for 0 damage)
    // so vehicle crews immediately detect enemy gunfire and return fire instead of sitting idle.
    @Inject(
            method = {"hurt(Lnet/minecraft/world/damagesource/DamageSource;F)Z", "m_6469_(Lnet/minecraft/world/damagesource/DamageSource;F)Z"},
            at = @At("HEAD"),
            remap = false,
            require = 0
    )
    private void semcs$recordVehicleHostileImpact(DamageSource source, float amount, CallbackInfoReturnable<Boolean> cir) {
        if (source != null && (source.getEntity() != null || source.getDirectEntity() != null)) {
            VehicleCrewCoordinator.recordHostileImpact((VehicleEntity) (Object) this, source, false);
        }
    }

    @Inject(
            method = {"hurt(Lnet/minecraft/world/damagesource/DamageSource;F)Z", "m_6469_(Lnet/minecraft/world/damagesource/DamageSource;F)Z"},
            at = @At("TAIL"),
            remap = false,
            require = 0
    )
    private void semcs$recordVehicleAttacker(DamageSource source, float amount, CallbackInfoReturnable<Boolean> cir) {
        if (Boolean.TRUE.equals(cir.getReturnValue())) {
            VehicleCrewCoordinator.recordHostileImpact((VehicleEntity) (Object) this, source, true);
        }
    }

    // VehicleEntity.baseTick() calls releaseDecoy() every tick to poll decoyInputDown().
    // Record decoy state at HEAD and ONLY deploy chaff at TAIL when flares ACTUALLY fired!
    @Inject(method = "releaseDecoy()V", at = @At("HEAD"), remap = false, require = 0)
    private void semcs$captureDecoyBefore(CallbackInfo ci) {
        VehicleEntity self = (VehicleEntity) (Object) this;
        if (!self.level().isClientSide() && self.decoyInputDown()) {
            this.semcs$decoyArmed = true;
            this.semcs$decoyCdBefore = self.getDecoyReloadCoolDown();
            this.semcs$decoyCountBefore = VehicleWeapons.getDecoyCountSafe(self);
        } else {
            this.semcs$decoyArmed = false;
        }
    }

    @Inject(method = "releaseDecoy()V", at = @At("TAIL"), remap = false, require = 0)
    private void semcs$deployChaffOnPlayerFlare(CallbackInfo ci) {
        if (!this.semcs$decoyArmed) return;
        this.semcs$decoyArmed = false;
        VehicleEntity self = (VehicleEntity) (Object) this;
        int cdAfter = self.getDecoyReloadCoolDown();
        int countAfter = VehicleWeapons.getDecoyCountSafe(self);
        boolean actuallyFired = cdAfter > this.semcs$decoyCdBefore
                || (this.semcs$decoyCountBefore > 0 && countAfter >= 0 && countAfter < this.semcs$decoyCountBefore);
        if (actuallyFired) {
            AircraftCountermeasures.onVehicleDecoyReleased(self);
        }
    }
}
