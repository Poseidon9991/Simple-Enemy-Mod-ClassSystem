package com.poseidon.sem_classsystem.mixin;

import com.mojang.blaze3d.vertex.PoseStack;
import com.poseidon.sem_classsystem.config.ClassSystemConfig;
import com.tacz.guns.client.model.functional.AttachmentRender;
import net.minecraft.world.item.ItemDisplayContext;
import net.minecraft.world.item.ItemStack;
import org.joml.Matrix4f;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

// Client-only LOD for TaCZ third-person weapon attachments (scopes, grips, muzzles):
// Skips rendering tiny sub-models on distant units beyond the configured camera distance
// while keeping the gun body and all first-person/GUI renders untouched.
@Mixin(value = AttachmentRender.class, remap = false, priority = 900)
public abstract class MixinTaczAttachmentLod {

    @Inject(method = "renderAttachment(Lnet/minecraft/world/item/ItemStack;Lnet/minecraft/world/item/ItemStack;Lcom/mojang/blaze3d/vertex/PoseStack;Lnet/minecraft/world/item/ItemDisplayContext;II)V",
            at = @At("HEAD"), cancellable = true, remap = false, require = 0)
    private static void semcs$skipDistantAttachment(ItemStack attachment, ItemStack gun, PoseStack poseStack,
                                                    ItemDisplayContext context, int light, int overlay,
                                                    CallbackInfo ci) {
        if (context != ItemDisplayContext.THIRD_PERSON_RIGHT_HAND
                && context != ItemDisplayContext.THIRD_PERSON_LEFT_HAND) {
            return;
        }
        int dist = ClassSystemConfig.perfTaczAttachmentLodDistance();
        if (dist <= 0) return;
        Matrix4f m = poseStack.last().pose();
        float x = m.m30();
        float y = m.m31();
        float z = m.m32();
        if (x * x + y * y + z * z > (float) (dist * dist)) {
            ci.cancel();
        }
    }
}
