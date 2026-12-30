package com.poseidon.sem_classsystem.mixin.compat;

import com.atsuishio.superbwarfare.entity.projectile.MissileProjectile;
import com.poseidon.sem_classsystem.compat.sbw.air.AircraftCountermeasures;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

// Evaluates enhanced IR Flare + Radar Chaff countermeasures on live SBW/UR/FCP/DragonRise missiles.
@Pseudo
@Mixin(targets = "com.atsuishio.superbwarfare.entity.projectile.MissileProjectile")
public abstract class MixinMissileCountermeasures {

    @Inject(method = {"tick()V", "m_8119_()V"}, at = @At("TAIL"), remap = false, require = 0)
    private void semcs$tickMissileCountermeasures(CallbackInfo ci) {
        AircraftCountermeasures.tickMissileCountermeasures((MissileProjectile) (Object) this);
    }
}
