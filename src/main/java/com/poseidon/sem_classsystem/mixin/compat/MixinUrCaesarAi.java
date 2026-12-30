package com.poseidon.sem_classsystem.mixin.compat;

import com.poseidon.sem_classsystem.compat.sbw.UnitCrewAdapter;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.Mob;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

// Fixes Ultima Ratio Caesar animation loop when crewed by an AI unit:
// CaesarEntity.gunnerWantsToAim() triggers startStabilization() whenever the gunner's look
// differs >2 deg from the barrel. Random mob look / truck turning turns that into an endless
// deploy -> pack -> deploy loop. AI-crewed Caesars instead stabilize explicitly via
// UltimaRatioCompat.ensureCaesarStabilized() only when halted on a live fire mission.
@Pseudo
@Mixin(targets = "com.nokosse.ultimaratio.entity.CaesarEntity", remap = false)
public abstract class MixinUrCaesarAi {

    @Inject(
            method = "gunnerWantsToAim(Lnet/minecraft/world/entity/Entity;)Z",
            at = @At("HEAD"), cancellable = true, remap = false, require = 0)
    private void semcs$preventAiCaesarStabilizeLoop(Entity ctrl, CallbackInfoReturnable<Boolean> cir) {
        if (ctrl instanceof Mob mob && UnitCrewAdapter.isCrewCapable(mob)) {
            cir.setReturnValue(false);
        }
    }
}
