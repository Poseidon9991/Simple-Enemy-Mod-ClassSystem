package com.poseidon.sem_classsystem.mixin;

import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.math.Axis;
import com.poseidon.sem_classsystem.client.TanyaFlightAnim;
import com.poseidon.sem_classsystem.client.UnitProceduralAnimState;
import com.poseidon.sem_classsystem.entity.VdfUnitEntity;
import net.minecraft.client.renderer.entity.LivingEntityRenderer;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.player.Player;
import net.nekoyuni.SimpleEnemyMod.entity.unit.AbstractUnit;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

// Tilts the entire PoseStack at the TAIL of LivingEntityRenderer.setupRotations
// when a SEM/VDF unit is prone, OR when a Player or Unit is flying with the
// Type-95 Imperial Aerial Mage set. Because setupRotations runs on the master
// PoseStack BEFORE the model and BEFORE all RenderLayers, 3D GeckoLib armor
// (including Tanya's articulated conduit) and held guns stay locked to the body.
@Mixin(LivingEntityRenderer.class)
public abstract class MixinUnitRenderProne {

    @Inject(method = "setupRotations", at = @At("TAIL"))
    private void semcs$applyProneAndFlightTransform(LivingEntity entity, PoseStack poseStack,
                                                    float ageInTicks, float bodyYRot, float partialTicks,
                                                    CallbackInfo ci) {
        if (entity.isPassenger()) {
            return;
        }
        if (entity instanceof Player player) {
            if (player.isAlive()) {
                TanyaFlightAnim.applyPoseStackRotation(player, poseStack, ageInTicks);
            }
            return;
        }
        if (entity instanceof VdfUnitEntity vdf) {
            if (vdf.deathAnimationState.isStarted()) {
                return;
            }
            float pv = UnitProceduralAnimState.get(vdf).smoothProneBlend();
            if (pv > 0.001F) {
                float mid = Mth.sin(pv * (float) Math.PI);
                poseStack.translate(0.0F, 0.18F * pv + 0.06F * mid, 0.62F * pv);
                poseStack.mulPose(Axis.XP.rotationDegrees(-82.0F * pv));
            } else {
                TanyaFlightAnim.applyPoseStackRotation(vdf, poseStack, ageInTicks);
            }
            return;
        }
        if (!(entity instanceof AbstractUnit unit) || unit.deathAnimationState.isStarted()) {
            return;
        }
        float p = UnitProceduralAnimState.get(unit).smoothProneBlend();
        if (p > 0.001F) {
            float mid = Mth.sin(p * (float) Math.PI);
            poseStack.translate(0.0F, 0.18F * p + 0.06F * mid, 0.62F * p);
            poseStack.mulPose(Axis.XP.rotationDegrees(-82.0F * p));
        } else {
            TanyaFlightAnim.applyPoseStackRotation(unit, poseStack, ageInTicks);
        }
    }
}
