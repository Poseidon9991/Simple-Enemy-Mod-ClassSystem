package com.poseidon.sem_classsystem.mixin.compat;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

// Rejects non-finite turret/gun rotations on SBW's VehicleEntity so a zero-velocity
// placeholder weapon or parked AddShooterDeltaMovement gun never latches NaN permanently.
@Pseudo
@Mixin(targets = "com.atsuishio.superbwarfare.entity.vehicle.base.VehicleEntity")
public abstract class MixinVehicleTurretNaN {

    @Inject(method = "setTurretYRot", at = @At("HEAD"), cancellable = true, remap = false, require = 0)
    private void semcs$rejectNaNTurretYRot(float value, CallbackInfo ci) {
        if (!Float.isFinite(value)) ci.cancel();
    }

    @Inject(method = "setTurretXRot", at = @At("HEAD"), cancellable = true, remap = false, require = 0)
    private void semcs$rejectNaNTurretXRot(float value, CallbackInfo ci) {
        if (!Float.isFinite(value)) ci.cancel();
    }

    @Inject(method = "setGunYRot", at = @At("HEAD"), cancellable = true, remap = false, require = 0)
    private void semcs$rejectNaNGunYRot(float value, CallbackInfo ci) {
        if (!Float.isFinite(value)) ci.cancel();
    }

    @Inject(method = "setGunXRot", at = @At("HEAD"), cancellable = true, remap = false, require = 0)
    private void semcs$rejectNaNGunXRot(float value, CallbackInfo ci) {
        if (!Float.isFinite(value)) ci.cancel();
    }
}
