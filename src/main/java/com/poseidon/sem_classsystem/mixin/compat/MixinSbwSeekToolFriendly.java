package com.poseidon.sem_classsystem.mixin.compat;

import com.poseidon.sem_classsystem.compat.sbw.SbwAllyCompat;
import net.minecraft.world.entity.Entity;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Mutable;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import java.util.function.BiPredicate;

// Extends SBW's SeekTool.IS_FRIENDLY so RadarScanner, UR Mamba, UR Serval LAD, and
// SBW seeker weapons recognize owned PMC/BHQ/VDF/friendly-US units, their vehicles,
// their drones, and their missiles as friendly instead of painting/engaging them as hostile.
@Pseudo
@Mixin(targets = "com.atsuishio.superbwarfare.tools.SeekTool", remap = false)
public abstract class MixinSbwSeekToolFriendly {

    @Shadow(remap = false)
    @Final
    @Mutable
    public static BiPredicate<Entity, Entity> IS_FRIENDLY;

    @Inject(method = "<clinit>", at = @At("TAIL"), remap = false, require = 0)
    private static void semcs$wrapIsFriendly(CallbackInfo ci) {
        final BiPredicate<Entity, Entity> original = IS_FRIENDLY;
        if (original == null) return;
        IS_FRIENDLY = (observer, target) -> {
            if (com.poseidon.sem_classsystem.compat.TurretAllyCompat.isExplicitAttackTarget(observer, target)
                    || com.poseidon.sem_classsystem.compat.TurretAllyCompat.isExplicitAttackTarget(target, observer)) {
                return false;
            }
            return original.test(observer, target) || SbwAllyCompat.isFriendlyForSbw(observer, target);
        };
    }
}
