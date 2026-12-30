package com.poseidon.sem_classsystem.mixin.compat;

import com.atsuishio.superbwarfare.entity.vehicle.base.VehicleEntity;
import com.poseidon.sem_classsystem.compat.sbw.MortarSupport;
import com.poseidon.sem_classsystem.compat.sbw.SbwAiHooks;
import com.poseidon.sem_classsystem.compat.sbw.UnitCrewAdapter;
import com.poseidon.sem_classsystem.compat.sbw.VehicleWeapons;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.Mob;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

// Rejects non-finite turret/gun rotations on SBW's VehicleEntity so a zero-velocity
// placeholder weapon or parked AddShooterDeltaMovement gun never latches NaN permanently.
// Also stops VehicleEntity.adjustTurretAngle() from fighting AI ballistic artillery aim
// (MC LookControl clamps mob pitch to +-40 deg, which otherwise yanks M270/Bkan1c/SPG barrels
// back down every tick!) and yields client turret angle to PacketSyncVehicleTurret.
@Pseudo
@Mixin(targets = "com.atsuishio.superbwarfare.entity.vehicle.base.VehicleEntity")
public abstract class MixinVehicleTurretNaN {

    @Inject(method = "adjustTurretAngle", at = @At("HEAD"), cancellable = true, remap = false, require = 0)
    private void semcs$skipAdjustTurretDuringAiArtillery(CallbackInfo ci) {
        VehicleEntity self = (VehicleEntity) (Object) this;
        if (self.isWreck()) return;
        if (self.level().isClientSide()) {
            if (SbwAiHooks.hasRecentClientTurretSync(self.level(), self.getId())) {
                ci.cancel();
            }
            return;
        }
        if (VehicleWeapons.hasCoordTargetSupport(self)) {
            return; // FCP HIMARS lays its own pod inside adjustTurretAngle()
        }
        Entity ctrl = self.getNthEntity(self.getTurretControllerIndex());
        if (ctrl instanceof Mob mob && UnitCrewAdapter.isCrewCapable(mob)
                && MortarSupport.getActiveFireMission(mob) != null) {
            ci.cancel();
        }
    }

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
