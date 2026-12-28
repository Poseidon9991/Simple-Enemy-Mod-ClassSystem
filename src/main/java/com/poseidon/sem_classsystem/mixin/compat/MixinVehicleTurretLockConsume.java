package com.poseidon.sem_classsystem.mixin.compat;

import com.atsuishio.superbwarfare.entity.vehicle.base.VehicleEntity;
import net.minecraft.world.entity.player.Player;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

// Clears SBW's turretYRotLock after baseTick on AI-controlled hulls so AI writers
// stepping at <20Hz do not spin cupolas twice, while preserving human player stabilization.
@Pseudo
@Mixin(targets = "com.atsuishio.superbwarfare.entity.vehicle.base.VehicleEntity")
public abstract class MixinVehicleTurretLockConsume {

    @Inject(method = {"baseTick()V", "m_6075_()V"}, at = @At("TAIL"), remap = false, require = 0)
    private void semcs$consumeTurretLock(CallbackInfo ci) {
        VehicleEntity hull = (VehicleEntity) (Object) this;
        if (hull.getTurretYRotLock() == 0.0F) return;
        if (hull.getFirstPassenger() instanceof Player) return;
        if (hull.getNthEntity(hull.getTurretControllerIndex()) instanceof Player) return;
        hull.setTurretYRotLock(0.0F);
    }
}
