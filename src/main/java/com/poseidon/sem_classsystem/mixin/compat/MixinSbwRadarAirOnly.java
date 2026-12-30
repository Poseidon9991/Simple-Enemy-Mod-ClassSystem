package com.poseidon.sem_classsystem.mixin.compat;

import com.poseidon.sem_classsystem.compat.sbw.RadarDatalink;
import net.minecraft.server.level.ServerLevel;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Coerce;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

// Restricts SBW 0.8.9.2+ vehicle radars to AIR-ONLY contacts (filtering out ground tanks/infantry)
// and publishes ground-vehicle radar air tracks into RadarDatalink for allied AA & allied aircraft.
@Pseudo
@Mixin(targets = "com.atsuishio.superbwarfare.tools.RadarScanner", remap = false)
public abstract class MixinSbwRadarAirOnly {

    @Inject(
            method = "scan(Lnet/minecraft/server/level/ServerLevel;Lcom/atsuishio/superbwarfare/tools/RadarScanner$RadarConfig;)Lcom/atsuishio/superbwarfare/tools/RadarScanner$ScanResult;",
            at = @At("RETURN"),
            cancellable = true,
            remap = false,
            require = 0
    )
    private void semcs$vehicleRadarAirOnly(ServerLevel level, @Coerce Object config,
                                           CallbackInfoReturnable<Object> cir) {
        Object original = cir.getReturnValue();
        if (original == null || level == null || config == null) return;
        Object filtered = RadarDatalink.filterVehicleRadarScanResult(level, config, original);
        if (filtered != null && filtered != original) {
            cir.setReturnValue(filtered);
        }
    }
}
