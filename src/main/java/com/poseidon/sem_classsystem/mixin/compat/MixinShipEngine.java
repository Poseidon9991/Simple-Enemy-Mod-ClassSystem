package com.poseidon.sem_classsystem.mixin.compat;

import com.atsuishio.superbwarfare.data.vehicle.subdata.EngineInfo;
import com.atsuishio.superbwarfare.entity.vehicle.base.VehicleEntity;
import com.atsuishio.superbwarfare.entity.vehicle.utils.VehicleEngineUtils;
import com.poseidon.sem_classsystem.compat.sbw.naval.ShipMotionController;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

// Routes AI-helmed Superb Warfare & Ultima Ratio ships/submarines through ShipMotionController
// on the server while leaving player-driven vessels, client wakes/bubbles, and <=10% HP wrecks on native SBW physics.
@Pseudo
@Mixin(value = VehicleEngineUtils.class, remap = false)
public abstract class MixinShipEngine {

    @Inject(method = "shipEngine", at = @At("HEAD"), cancellable = true, require = 0)
    private static void semcs$aiShipEngine(VehicleEntity vehicle, EngineInfo.Ship engine, CallbackInfo ci) {
        if (vehicle.level().isClientSide()) {
            return;
        }
        if (ShipMotionController.tickServer(vehicle, engine)) {
            ci.cancel();
        }
    }
}
