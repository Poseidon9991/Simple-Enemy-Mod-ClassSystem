package com.poseidon.sem_classsystem.client;

import com.mojang.blaze3d.platform.Lighting;
import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.math.Axis;
import com.poseidon.sem_classsystem.SemClassSystem;
import com.poseidon.sem_classsystem.item.ArmorPlateItem;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.LightTexture;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.client.resources.model.BakedModel;
import net.minecraft.client.resources.model.ModelResourceLocation;
import net.minecraft.world.item.ItemDisplayContext;
import net.minecraft.world.item.ItemStack;
import software.bernie.geckolib.renderer.GeoItemRenderer;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

// Renders ArmorPlateItem as a sharp 2D sprite in GUI/inventory slots and as a
// true sculpted 3D ballistic SAPI plate or curved helmet applique in hand, dropped, or framed.
public class SemcsPlateItemRenderer extends GeoItemRenderer<ArmorPlateItem> {

    private static final Map<String, ModelResourceLocation> FLAT_MODEL_IDS = new ConcurrentHashMap<>();

    public SemcsPlateItemRenderer() {
        super(new BhqPlateModel());
    }

    @Override
    public void renderByItem(ItemStack stack, ItemDisplayContext context, PoseStack poseStack,
                             MultiBufferSource bufferSource, int packedLight, int packedOverlay) {
        if (!(stack.getItem() instanceof ArmorPlateItem plate)) {
            return;
        }
        if (context == ItemDisplayContext.GUI) {
            renderFlat(stack, plate, context, poseStack, bufferSource, LightTexture.FULL_BRIGHT, packedOverlay);
            return;
        }

        float scale = switch (context) {
            case FIRST_PERSON_LEFT_HAND, FIRST_PERSON_RIGHT_HAND -> plate.isHelmetPlate() ? 0.64f : 0.56f;
            case THIRD_PERSON_LEFT_HAND, THIRD_PERSON_RIGHT_HAND -> plate.isHelmetPlate() ? 0.58f : 0.50f;
            case FIXED -> 0.80f;
            default -> 0.72f;
        };
        float restY = switch (context) {
            case FIRST_PERSON_LEFT_HAND, FIRST_PERSON_RIGHT_HAND -> 0.45f;
            case THIRD_PERSON_LEFT_HAND, THIRD_PERSON_RIGHT_HAND -> 0.36f;
            case FIXED -> 0.50f;
            default -> 0.42f;
        };
        float midPx = 8.0f;
        float xz = 0.5f - 0.5f * scale;
        float y = restY - scale * (0.51f + midPx / 16f);

        poseStack.pushPose();
        poseStack.translate(xz, y, xz);
        if (context == ItemDisplayContext.FIRST_PERSON_LEFT_HAND
                || context == ItemDisplayContext.FIRST_PERSON_RIGHT_HAND) {
            poseStack.translate(0.5f * scale, 0.5f * scale, 0.5f * scale);
            float yawFlip = context == ItemDisplayContext.FIRST_PERSON_RIGHT_HAND ? 165.0f : -165.0f;
            poseStack.mulPose(Axis.YP.rotationDegrees(yawFlip));
            poseStack.mulPose(Axis.XP.rotationDegrees(-6.0f));
            poseStack.translate(-0.5f * scale, -0.5f * scale, -0.5f * scale);
        } else if (context == ItemDisplayContext.THIRD_PERSON_LEFT_HAND
                || context == ItemDisplayContext.THIRD_PERSON_RIGHT_HAND
                || context == ItemDisplayContext.FIXED) {
            poseStack.translate(0.5f * scale, 0.0f, 0.5f * scale);
            poseStack.mulPose(Axis.YP.rotationDegrees(180.0f));
            poseStack.translate(-0.5f * scale, 0.0f, -0.5f * scale);
        }
        poseStack.scale(scale, scale, scale);
        super.renderByItem(stack, context, poseStack, bufferSource, packedLight, packedOverlay);
        poseStack.popPose();
    }

    private void renderFlat(ItemStack stack, ArmorPlateItem plate, ItemDisplayContext context,
                            PoseStack poseStack, MultiBufferSource bufferSource,
                            int packedLight, int packedOverlay) {
        ModelResourceLocation mrl = FLAT_MODEL_IDS.computeIfAbsent(plate.modelSlug(),
                slug -> new ModelResourceLocation(SemClassSystem.MODID, slug + "_flat", "inventory"));
        BakedModel flat = Minecraft.getInstance().getModelManager().getModel(mrl);
        Lighting.setupForFlatItems();
        poseStack.pushPose();
        poseStack.translate(0.5f, 0.5f, 0.5f);
        Minecraft.getInstance().getItemRenderer().render(stack, context, false, poseStack,
                bufferSource, packedLight, packedOverlay, flat);
        poseStack.popPose();
    }
}
