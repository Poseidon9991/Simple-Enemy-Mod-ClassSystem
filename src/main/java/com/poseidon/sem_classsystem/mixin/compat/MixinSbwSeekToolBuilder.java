// Soft-dep mixin for Superb Warfare SeekTool$Builder (stops Laser/Waveforce AoE splash hitting PMC/BHQ)
package com.poseidon.sem_classsystem.mixin.compat;

import com.poseidon.sem_classsystem.compat.TurretAllyCompat;
import net.minecraft.world.entity.Entity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

import java.util.List;
import java.util.function.Predicate;

@Pseudo
@Mixin(targets = "com.atsuishio.superbwarfare.tools.SeekTool$Builder", remap = false)
public abstract class MixinSbwSeekToolBuilder {

    @Shadow(remap = false)
    private Entity entity;

    @Shadow(remap = false)
    private List<Predicate<Entity>> filters;

    @Inject(method = "notFriendly", at = @At("TAIL"), remap = false, require = 0)
    private void semcs$excludeFriendlyUnits(CallbackInfoReturnable<Object> cir) {
        this.filters.add(e -> !TurretAllyCompat.shouldTurretIgnore(this.entity, e));
    }
}
