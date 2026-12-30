package com.poseidon.sem_classsystem.client;

import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.math.Axis;
import com.poseidon.sem_classsystem.entity.UnitCrewPresentation;
import com.tacz.guns.api.TimelessAPI;
import com.tacz.guns.client.resource.pojo.display.gun.LayerGunShow;
import com.tacz.guns.util.math.MathUtil;
import net.minecraft.client.Minecraft;
import net.minecraft.client.model.EntityModel;
import net.minecraft.client.model.HierarchicalModel;
import net.minecraft.client.model.geom.ModelPart;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.client.renderer.entity.RenderLayerParent;
import net.minecraft.client.renderer.entity.layers.RenderLayer;
import net.minecraft.client.renderer.texture.OverlayTexture;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.item.ItemDisplayContext;
import net.minecraft.world.item.ItemStack;
import org.joml.Quaternionf;
import org.joml.Vector3f;

/**
 * Draws the unit's stashed TaCZ firearm slung across its back while mounted in a vehicle
 * or operating/loading a mortar/launcher (via TaCZ {@code offhand_show} transform or diagonal fallback).
 */
public class UnitBackHolsterLayer<T extends LivingEntity, M extends EntityModel<T>> extends RenderLayer<T, M> {

    private static final double LOD_DIST_SQ = 80.0D * 80.0D;
    private final Quaternionf scratchRot = new Quaternionf();

    public UnitBackHolsterLayer(RenderLayerParent<T, M> parent) {
        super(parent);
    }

    @Override
    public void render(PoseStack poseStack, MultiBufferSource buffer, int packedLight, T entity,
                       float limbSwing, float limbSwingAmount, float partialTicks, float ageInTicks,
                       float netHeadYaw, float headPitch) {
        if (!entity.isAlive()) {
            return;
        }
        Minecraft mc = Minecraft.getInstance();
        if (mc.gameRenderer != null && mc.gameRenderer.getMainCamera().getPosition().distanceToSqr(
                entity.getX(), entity.getY(), entity.getZ()) > LOD_DIST_SQ) {
            return;
        }
        ItemStack stack = UnitCrewPresentation.getBackHolsteredGun(entity);
        if (stack.isEmpty()) {
            return;
        }
        if (!(this.getParentModel() instanceof HierarchicalModel<?> hModel)) {
            return;
        }
        ModelPart root = hModel.root();
        if (root.hasChild("fakeRoot")) {
            root = root.getChild("fakeRoot");
        }
        if (!root.hasChild("unit")) {
            return;
        }
        ModelPart unit = root.getChild("unit");

        TimelessAPI.getGunDisplay(stack).ifPresent(display -> {
            poseStack.pushPose();
            unit.translateAndRotate(poseStack);

            LayerGunShow show = display.getOffhandShow();
            if (show != null) {
                Vector3f pos = show.getPos();
                Vector3f rotate = show.getRotate();
                Vector3f scale = show.getScale();
                poseStack.translate(-pos.x() / 16.0F, 1.5F - pos.y() / 16.0F, pos.z() / 16.0F);
                poseStack.scale(-scale.x(), -scale.y(), scale.z());
                Quaternionf rotation = this.scratchRot.identity();
                MathUtil.toQuaternion(
                        (float) Math.toRadians(rotate.x),
                        (float) Math.toRadians(rotate.y),
                        (float) Math.toRadians(rotate.z),
                        rotation);
                poseStack.mulPose(rotation);
            } else {
                poseStack.translate(0.0F, 0.25F, 0.20F);
                poseStack.mulPose(Axis.YP.rotationDegrees(180.0F));
                poseStack.mulPose(Axis.ZP.rotationDegrees(40.0F));
                poseStack.scale(0.85F, 0.85F, 0.85F);
            }

            Minecraft.getInstance().getItemRenderer().renderStatic(
                    stack, ItemDisplayContext.FIXED, packedLight, OverlayTexture.NO_OVERLAY,
                    poseStack, buffer, entity.level(), entity.getId());
            poseStack.popPose();
        });
    }
}
