package com.poseidon.sem_classsystem.mixin.compat;

import com.atsuishio.superbwarfare.entity.vehicle.base.VehicleEntity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

// Clears SBW's turretYRotLock after baseTick so AI writers stepping at <20Hz
// do not spin empty cupolas twice per step.
@Pseudo
@Mixin(targets = "com.atsuishio.superbwarfare.entity.vehicle.base.VehicleEntity")
public abstract class MixinVehicleTurretLockConsume {

    @Inject(method = {"baseTick()V", "m_6075_()V"}, at = @At("TAIL"), remap = false, require = 0)
    private void semcs$consumeTurretLock(CallbackInfo ci) {
        VehicleEntity hull = (VehicleEntity) (Object) this;
        if (hull.getTurretYRotLock() != 0.0F) {
            hull.setTurretYRotLock(0.0F);
        }
    }
}
