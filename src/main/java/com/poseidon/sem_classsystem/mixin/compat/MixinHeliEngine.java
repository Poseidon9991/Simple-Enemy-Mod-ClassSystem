package com.poseidon.sem_classsystem.mixin.compat;

import com.atsuishio.superbwarfare.data.vehicle.subdata.EngineInfo;
import com.atsuishio.superbwarfare.entity.vehicle.base.VehicleEntity;
import com.atsuishio.superbwarfare.entity.vehicle.utils.VehicleEngineUtils;
import com.poseidon.sem_classsystem.compat.sbw.air.HeliFlightController;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

// Routes AI-piloted Superb Warfare / FCP helicopters through HeliFlightController cleanly while
// leaving player-flown helicopters and <=10% HP spin-out crashes on native SBW physics.
@Pseudo
@Mixin(value = VehicleEngineUtils.class, remap = false)
public abstract class MixinHeliEngine {

    @Inject(method = "helicopterEngine", at = @At("HEAD"), cancellable = true, require = 0)
    private static void semcs$aiHelicopterEngine(VehicleEntity vehicle, EngineInfo.Helicopter engine, CallbackInfo ci) {
        if (vehicle.level().isClientSide()) {
            if (HeliFlightController.tickClient(vehicle)) {
                ci.cancel();
            }
            return;
        }
        if (HeliFlightController.tickServer(vehicle, engine)) {
            ci.cancel();
        }
    }
}
