// Client-side mixin - tracks currently rendering LivingEntity + base PoseStack
// so BedrockGunModel can extract the exact 3rd-person world-space muzzle position.
package com.poseidon.sem_classsystem.mixin;

import com.mojang.blaze3d.vertex.PoseStack;
import com.poseidon.sem_classsystem.client.TanyaMuzzleTracker;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.client.renderer.entity.EntityRenderDispatcher;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(EntityRenderDispatcher.class)
public abstract class MixinEntityRenderDispatcherMuzzle {

    @Inject(method = "render", at = @At("HEAD"))
    private <E extends Entity> void semcs$pushMuzzleEntity(E entity, double x, double y, double z,
                                                           float yaw, float partialTicks, PoseStack poseStack,
                                                           MultiBufferSource buffer, int packedLight,
                                                           CallbackInfo ci) {
        if (entity instanceof LivingEntity living) {
            TanyaMuzzleTracker.pushEntityRender(living, x, y, z, poseStack);
        }
    }

    @Inject(method = "render", at = @At("RETURN"))
    private <E extends Entity> void semcs$popMuzzleEntity(E entity, double x, double y, double z,
                                                          float yaw, float partialTicks, PoseStack poseStack,
                                                          MultiBufferSource buffer, int packedLight,
                                                          CallbackInfo ci) {
        if (entity instanceof LivingEntity living) {
            TanyaMuzzleTracker.popEntityRender(living);
        }
    }
}
