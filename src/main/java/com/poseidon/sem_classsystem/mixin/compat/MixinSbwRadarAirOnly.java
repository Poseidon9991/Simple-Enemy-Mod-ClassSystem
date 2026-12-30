package com.poseidon.sem_classsystem.mixin.compat;

import com.poseidon.sem_classsystem.compat.sbw.RadarDatalink;
import net.minecraft.server.level.ServerLevel;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Coerce;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

// Non-destructive tap on SBW 0.8.9.2+ RadarScanner.scan:
// - Keeps SBW's native ground + air scan result 100% intact (never strips ground contacts!).
// - Publishes airborne contacts from BOTH SBW radar vehicles and SBW radar blocks into RadarDatalink
//   so nearby allied AA vehicles (+45% range) and allied aircraft receive BVR radar cueing.
@Pseudo
@Mixin(targets = "com.atsuishio.superbwarfare.tools.RadarScanner", remap = false)
public abstract class MixinSbwRadarAirOnly {

    @Inject(
            method = "scan(Lnet/minecraft/server/level/ServerLevel;Lcom/atsuishio/superbwarfare/tools/RadarScanner$RadarConfig;)Lcom/atsuishio/superbwarfare/tools/RadarScanner$ScanResult;",
            at = @At("RETURN"),
            remap = false,
            require = 0
    )
    private void semcs$tapSbwRadarToDatalink(ServerLevel level, @Coerce Object config,
                                             CallbackInfoReturnable<Object> cir) {
        Object original = cir.getReturnValue();
        if (original == null || level == null || config == null) return;
        RadarDatalink.tapSbwRadarScanResult(level, config, original);
    }
}
