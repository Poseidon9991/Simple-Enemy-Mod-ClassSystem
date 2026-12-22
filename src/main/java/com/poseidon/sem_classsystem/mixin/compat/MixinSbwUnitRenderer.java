package com.poseidon.sem_classsystem.mixin.compat;

import com.poseidon.sem_classsystem.compat.sbw.SbwAiHooks;
import net.minecraft.client.renderer.culling.Frustum;
import net.nekoyuni.SimpleEnemyMod.entity.client.pmc_unit.PmcUnitRenderer;
import net.nekoyuni.SimpleEnemyMod.entity.client.ru_unit.RUunitRenderer;
import net.nekoyuni.SimpleEnemyMod.entity.client.us_unit.USunitRenderer;
import net.nekoyuni.SimpleEnemyMod.entity.unit.AbstractUnit;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Coerce;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * Hides SEM crew units seated in enclosed SuperbWarfare vehicle seats ({@code SeatInfo.getHidePassenger()}).
 */
@Mixin({PmcUnitRenderer.class, RUunitRenderer.class, USunitRenderer.class})
public abstract class MixinSbwUnitRenderer {

    @Inject(method = "shouldRender", at = @At("HEAD"), cancellable = true, remap = false)
    private void semcs$hideEnclosedPassenger(@Coerce AbstractUnit entity, Frustum frustum,
                                             double camX, double camY, double camZ,
                                             CallbackInfoReturnable<Boolean> cir) {
        if (SbwAiHooks.shouldHideSeatedPassenger(entity)) {
            cir.setReturnValue(false);
        }
    }
}
