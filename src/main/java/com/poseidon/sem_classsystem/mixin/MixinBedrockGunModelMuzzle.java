// Client-side mixin - records the exact 3rd-person muzzle_flash bone position
// whenever a TaCZ gun model renders in a shooter's hand.
package com.poseidon.sem_classsystem.mixin;

import com.mojang.blaze3d.vertex.PoseStack;
import com.poseidon.sem_classsystem.client.TanyaMuzzleTracker;
import com.tacz.guns.client.model.BedrockGunModel;
import net.minecraft.client.renderer.RenderType;
import net.minecraft.world.item.ItemDisplayContext;
import net.minecraft.world.item.ItemStack;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(BedrockGunModel.class)
public abstract class MixinBedrockGunModelMuzzle {

    @Inject(method = "render(Lcom/mojang/blaze3d/vertex/PoseStack;Lnet/minecraft/world/item/ItemStack;Lnet/minecraft/world/item/ItemDisplayContext;Lnet/minecraft/client/renderer/RenderType;II)V",
            at = @At("HEAD"), remap = false)
    private void semcs$captureThirdPersonMuzzle(PoseStack poseStack, ItemStack gunItem,
                                                ItemDisplayContext transformType, RenderType renderType,
                                                int light, int overlay, CallbackInfo ci) {
        if (transformType == ItemDisplayContext.THIRD_PERSON_RIGHT_HAND
                || transformType == ItemDisplayContext.THIRD_PERSON_LEFT_HAND) {
            TanyaMuzzleTracker.recordThirdPersonMuzzle(poseStack, (BedrockGunModel) (Object) this);
        }
    }
}
