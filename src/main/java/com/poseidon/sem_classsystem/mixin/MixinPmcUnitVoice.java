package com.poseidon.sem_classsystem.mixin;

import com.poseidon.sem_classsystem.entity.BhqUnitEntity;
import com.poseidon.sem_classsystem.registry.SemcsRegistries;
import net.minecraft.sounds.SoundEvent;
import net.nekoyuni.SimpleEnemyMod.entity.unit.PmcUnitEntity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * Replaces SEM's default Villager voice sounds on PMC units with UK English
 * tactical voice events (leaving BHQ units to use their own Khmer overrides).
 */
@Mixin(value = PmcUnitEntity.class, remap = false)
public abstract class MixinPmcUnitVoice {

    @Inject(method = "getCustomHurtSound", at = @At("HEAD"), cancellable = true)
    private void semcs$pmcHurtVoice(CallbackInfoReturnable<SoundEvent> cir) {
        if (!((Object) this instanceof BhqUnitEntity)) {
            cir.setReturnValue(SemcsRegistries.VOICE_PMC_HURT.get());
        }
    }

    @Inject(method = "getCustomDeathSound", at = @At("HEAD"), cancellable = true)
    private void semcs$pmcDeathVoice(CallbackInfoReturnable<SoundEvent> cir) {
        if (!((Object) this instanceof BhqUnitEntity)) {
            cir.setReturnValue(SemcsRegistries.VOICE_PMC_DEATH.get());
        }
    }

    @Inject(method = "getCustomAlertSound", at = @At("HEAD"), cancellable = true)
    private void semcs$pmcAlertVoice(CallbackInfoReturnable<SoundEvent> cir) {
        if (!((Object) this instanceof BhqUnitEntity)) {
            cir.setReturnValue(SemcsRegistries.VOICE_PMC_ALERT.get());
        }
    }
}
