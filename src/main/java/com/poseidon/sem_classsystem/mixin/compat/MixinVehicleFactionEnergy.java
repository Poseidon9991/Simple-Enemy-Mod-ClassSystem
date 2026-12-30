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

// Grants unlimited operating energy to vehicles crewed by autonomous NPC factions
// (RU, US, Terrorist, unowned PMC/BHQ, VDF) so stolen or spawned faction vehicles
// don't stall permanently on empty batteries. Player-owned units stay on the player's FE economy.
@Pseudo
@Mixin(targets = "com.atsuishio.superbwarfare.entity.vehicle.base.VehicleEntity")
public abstract class MixinVehicleFactionEnergy {

    @Unique
    private boolean semcs$hasAutonomousFactionCrew() {
        VehicleEntity hull = (VehicleEntity) (Object) this;
        // Never grant free energy when a player-owned PMC/BHQ unit is driving/piloting seat 0.
        Entity seat0 = hull.getFirstPassenger();
        if (seat0 instanceof net.minecraft.world.entity.player.Player || UnitCrewAdapter.isOwned(seat0)) {
            return false;
        }
        if (UnitCrewAdapter.hasInfiniteVehicleSupply(hull)) {
            return true;
        }
        for (Entity p : hull.getPassengers()) {
            if (UnitCrewAdapter.isAutonomousFactionUnit(p)) {
                return true;
            }
        }
        return false;
    }

    @Inject(method = "getEnergy", at = @At("HEAD"), cancellable = true, remap = false, require = 0)
    private void semcs$hostileInfiniteEnergyRead(CallbackInfoReturnable<Integer> cir) {
        if (semcs$hasAutonomousFactionCrew()) {
            VehicleEntity hull = (VehicleEntity) (Object) this;
            cir.setReturnValue(Math.max(1_000_000, hull.getMaxEnergy()));
        }
    }

    @Inject(method = "consumeEnergy", at = @At("HEAD"), cancellable = true, remap = false, require = 0)
    private void semcs$hostileInfiniteEnergyConsume(int amount, CallbackInfo ci) {
        if (semcs$hasAutonomousFactionCrew()) {
            ci.cancel();
        }
    }
}
