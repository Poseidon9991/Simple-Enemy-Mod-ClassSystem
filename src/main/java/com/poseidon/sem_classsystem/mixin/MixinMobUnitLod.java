package com.poseidon.sem_classsystem.mixin;

import com.poseidon.sem_classsystem.bridge.ILodUnit;
import com.poseidon.sem_classsystem.entity.ai.UnitLod;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.ai.goal.GoalSelector;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Redirect;

// Distance-based AI LOD hook on Mob.serverAiStep():
// On skipped evaluation ticks for far units, turns GoalSelector.tick() into
// tickRunningGoals(false) (exact vanilla odd-tick behavior) so active movement,
// navigation, physics, and every-tick goals continue uninterrupted.
@Mixin(Mob.class)
public abstract class MixinMobUnitLod {

    @Redirect(
            method = "serverAiStep",
            at = @At(value = "INVOKE", target = "Lnet/minecraft/world/entity/ai/goal/GoalSelector;tick()V"))
    private void semcs$throttledGoalSelection(GoalSelector selector) {
        if ((Object) this instanceof ILodUnit && !UnitLod.due((Mob) (Object) this)) {
            selector.tickRunningGoals(false);
        } else {
            selector.tick();
        }
    }
}
