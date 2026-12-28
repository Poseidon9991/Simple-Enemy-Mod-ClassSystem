package com.poseidon.sem_classsystem.mixin.compat;

import com.atsuishio.superbwarfare.entity.vehicle.base.VehicleEntity;
import com.poseidon.sem_classsystem.compat.sbw.UnitCrewAdapter;
import net.minecraft.world.entity.Entity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

// Grants infinite vehicle backup ammo (all SBW / FCP / Ultima Ratio guns, missiles, bombs,
// rockets, and artillery shells) to vehicles crewed by non-PMC/BHQ units (US, RU, Terrorist, VDF)
// so they never require manually loading ammo into their vehicles.
@Pseudo
@Mixin(targets = "com.atsuishio.superbwarfare.tools.InventoryTool", remap = false)
public abstract class MixinVehicleFactionAmmo {

    @Inject(method = "hasCreativeAmmoBoxForVehicle", at = @At("HEAD"), cancellable = true, remap = false, require = 0)
    private static void semcs$nonPmcInfiniteVehicleAmmo(VehicleEntity vehicle,
                                                        CallbackInfoReturnable<Boolean> cir) {
        if (UnitCrewAdapter.hasInfiniteVehicleSupply(vehicle)) {
            cir.setReturnValue(true);
        }
    }

    @Inject(method = "hasCreativeAmmoBox(Lnet/minecraft/world/entity/Entity;)Z",
            at = @At("HEAD"), cancellable = true, remap = false, require = 0)
    private static void semcs$nonPmcInfiniteEntityAmmo(Entity entity,
                                                       CallbackInfoReturnable<Boolean> cir) {
        if (entity instanceof VehicleEntity vehicle && UnitCrewAdapter.hasInfiniteVehicleSupply(vehicle)) {
            cir.setReturnValue(true);
        }
    }
}
