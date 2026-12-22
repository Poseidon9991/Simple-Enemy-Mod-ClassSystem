package com.poseidon.sem_classsystem.mixin.compat;

import com.atsuishio.superbwarfare.entity.vehicle.base.VehicleEntity;
import com.poseidon.sem_classsystem.compat.sbw.UnitCrewAdapter;
import net.minecraft.world.entity.Entity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

// Grants unlimited operating energy to vehicles driven by hostile faction AI
// crews (when hostileVehiclesEnabled is on) so spawned enemy armor doesn't stall
// permanently on empty batteries. Owned units remain on the player's fuel/energy economy.
@Pseudo
@Mixin(targets = "com.atsuishio.superbwarfare.entity.vehicle.base.VehicleEntity")
public abstract class MixinVehicleFactionEnergy {

    @Unique
    private boolean semcs$hasHostileDriver() {
        VehicleEntity hull = (VehicleEntity) (Object) this;
        Entity driver = hull.getFirstPassenger();
        return driver != null && UnitCrewAdapter.isCrewCapable(driver)
                && !UnitCrewAdapter.isOwned(driver)
                && UnitCrewAdapter.isHostileFaction(driver);
    }

    @Inject(method = "getEnergy", at = @At("HEAD"), cancellable = true, remap = false, require = 0)
    private void semcs$hostileInfiniteEnergyRead(CallbackInfoReturnable<Integer> cir) {
        if (semcs$hasHostileDriver()) {
            cir.setReturnValue(Integer.MAX_VALUE);
        }
    }

    @Inject(method = "consumeEnergy", at = @At("HEAD"), cancellable = true, remap = false, require = 0)
    private void semcs$hostileInfiniteEnergyConsume(int amount, CallbackInfo ci) {
        if (semcs$hasHostileDriver()) {
            ci.cancel();
        }
    }
}
