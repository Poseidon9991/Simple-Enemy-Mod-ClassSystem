package com.poseidon.sem_classsystem.mixin.compat;

import com.atsuishio.superbwarfare.entity.vehicle.base.GeoVehicleEntity;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.player.Player;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

// Optional soft-compat for Komodo (client SBW GPU renderer accelerator):
// Komodo's KmodoDormancy.occupied treats ANY passenger as active, preventing parked AI-crewed
// vehicles from sleeping in GPU dormancy. Ignoring AI-only passengers while rotors are stopped
// unlocks Komodo's dormancy fast path for parked bases/convoys without freezing moving hulls.
@Pseudo
@Mixin(targets = "com.norwood.komodo.client.render.kmodo.KmodoDormancy", remap = false)
public abstract class MixinKmodoDormancy {

    @Unique
    private static final float semcs$ROTOR_AWAKE = 0.005F;

    @Unique
    private static final boolean semcs$ENABLED =
            Boolean.parseBoolean(System.getProperty("semcs.komodoDormancy", "true"));

    @Inject(method = "occupied(Lcom/atsuishio/superbwarfare/entity/vehicle/base/GeoVehicleEntity;)Z",
            at = @At("HEAD"), cancellable = true, remap = false, require = 0)
    private static void semcs$allowAiCrewedDormancy(GeoVehicleEntity vehicle,
                                                    CallbackInfoReturnable<Boolean> cir) {
        if (!semcs$ENABLED) return;
        if (vehicle.getSynchedPropellerRot() > semcs$ROTOR_AWAKE) {
            cir.setReturnValue(Boolean.TRUE);
            return;
        }
        boolean hasPassenger = false;
        for (Entity p : vehicle.getPassengers()) {
            if (p instanceof Player) {
                return; // live player aboard: keep Komodo's default occupied=true
            }
            hasPassenger = true;
        }
        if (hasPassenger) {
            cir.setReturnValue(Boolean.FALSE);
        }
    }
}
