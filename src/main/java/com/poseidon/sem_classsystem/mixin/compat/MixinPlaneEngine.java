package com.poseidon.sem_classsystem.mixin.compat;

import com.atsuishio.superbwarfare.data.vehicle.subdata.EngineInfo;
import com.atsuishio.superbwarfare.entity.vehicle.base.VehicleEntity;
import com.atsuishio.superbwarfare.entity.vehicle.utils.VehicleEngineUtils;
import com.poseidon.sem_classsystem.compat.sbw.air.PlaneFlightController;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

// Routes AI-piloted Superb Warfare & Ultima Ratio fixed-wing aircraft (aircraftEngine + tomEngine)
// through PlaneFlightController while keeping player-flown planes and <=10% HP crashes on native SBW physics.
@Pseudo
@Mixin(value = VehicleEngineUtils.class, remap = false)
public abstract class MixinPlaneEngine {

    @Inject(method = "aircraftEngine", at = @At("HEAD"), cancellable = true, require = 0)
    private static void semcs$aiAircraftEngine(VehicleEntity vehicle, EngineInfo.Aircraft engine, CallbackInfo ci) {
        if (vehicle.level().isClientSide()) {
            if (PlaneFlightController.tickClient(vehicle, engine)) {
                ci.cancel();
            }
            return;
        }
        if (PlaneFlightController.tickServer(vehicle, engine)) {
            ci.cancel();
        }
    }

    @Inject(method = "tomEngine", at = @At("HEAD"), cancellable = true, require = 0)
    private static void semcs$aiTomEngine(VehicleEntity vehicle, EngineInfo.Tom6 engine, CallbackInfo ci) {
        if (vehicle.level().isClientSide()) {
            if (PlaneFlightController.tickClient(vehicle, engine)) {
                ci.cancel();
            }
            return;
        }
        if (PlaneFlightController.tickServer(vehicle, engine)) {
            ci.cancel();
        }
    }
}
