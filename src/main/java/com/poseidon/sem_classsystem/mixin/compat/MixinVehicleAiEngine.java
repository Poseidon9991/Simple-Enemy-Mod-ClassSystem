package com.poseidon.sem_classsystem.mixin.compat;

import com.atsuishio.superbwarfare.entity.vehicle.base.VehicleEntity;
import com.poseidon.sem_classsystem.compat.sbw.FcpCompat;
import com.poseidon.sem_classsystem.compat.sbw.HullClassifier;
import com.poseidon.sem_classsystem.compat.sbw.UnitCrewAdapter;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.Mob;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

// Holds FCP 2.0+ engine start key for AI drivers in VehicleEntity.baseTick, and prevents
// SBW's built-in passenger auto-fire loop from shooting autonomously on artillery vehicles.
@Pseudo
@Mixin(targets = "com.atsuishio.superbwarfare.entity.vehicle.base.VehicleEntity")
public abstract class MixinVehicleAiEngine {

    @Inject(method = {"baseTick()V", "m_6075_()V"}, at = @At("HEAD"), remap = false, require = 0)
    private void semcs$suppressArtilleryAutoFire(CallbackInfo ci) {
        VehicleEntity self = (VehicleEntity) (Object) this;
        if (self.level().isClientSide()) return;
        if (HullClassifier.roleOf(self) != HullClassifier.Role.ARTILLERY || HullClassifier.isType63(self)) {
            return;
        }
        if (!self.getAiTurretTargetUUID().isEmpty()) {
            self.setAiTurretTargetUUID("");
        }
        if (!self.getAiPassengerWeaponTargetUUID().isEmpty()) {
            self.setAiPassengerWeaponTargetUUID("");
        }
        for (Entity p : self.getPassengers()) {
            if (p instanceof Mob mob && UnitCrewAdapter.isCrewCapable(mob) && mob.getTarget() != null) {
                mob.setTarget(null);
            }
        }
    }

    @Inject(method = {"baseTick()V", "m_6075_()V"}, at = @At("TAIL"), remap = false, require = 0)
    private void semcs$aiHoldsStart(CallbackInfo ci) {
        VehicleEntity self = (VehicleEntity) (Object) this;
        if (self.level().isClientSide()) return;
        if (!FcpCompat.isFcp(self)) return;
        if (!UnitCrewAdapter.isCrewCapable(self.getFirstPassenger())) return;
        if (FcpCompat.engineBlocked(self)) {
            FcpCompat.holdEngineStart(self);
        }
    }
}
