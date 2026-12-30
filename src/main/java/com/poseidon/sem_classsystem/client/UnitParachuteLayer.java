package com.poseidon.sem_classsystem.client;

import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;
import com.mojang.math.Axis;
import com.poseidon.sem_classsystem.SemClassSystem;
import com.poseidon.sem_classsystem.entity.UnitCrewPresentation;
import net.minecraft.client.model.EntityModel;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.client.renderer.RenderType;
import net.minecraft.client.renderer.entity.RenderLayerParent;
import net.minecraft.client.renderer.entity.layers.RenderLayer;
import net.minecraft.client.renderer.texture.OverlayTexture;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.LivingEntity;
import org.joml.Matrix3f;
import org.joml.Matrix4f;

// Renders a 3D military dome parachute canopy + 8 suspension riser cords above any unit
// actively descending under AirDropSupport (paradrop or emergency cockpit ejection).
public class UnitParachuteLayer<T extends LivingEntity, M extends EntityModel<T>> extends RenderLayer<T, M> {

    private static final ResourceLocation CANOPY_TEXTURE =
            ResourceLocation.fromNamespaceAndPath(SemClassSystem.MODID, "textures/entity/parachute_canopy.png");

    private static final int SEGMENTS = 8;
    // Entity model space: y = 0 is shoulder height, -Y goes UP above head
    private static final float Y_APEX = -2.92F;
    private static final float Y_MID = -2.62F;
    private static final float Y_RIM = -2.06F;
    private static final float Y_SKIRT = -1.90F;
    private static final float R_APEX = 0.28F;
    private static final float R_MID = 1.08F;
    private static final float R_RIM = 1.48F;
    private static final float R_SKIRT = 1.42F;

    public UnitParachuteLayer(RenderLayerParent<T, M> parent) {
        super(parent);
    }

    @Override
    public void render(PoseStack poseStack, MultiBufferSource buffer, int packedLight, T entity,
                       float limbSwing, float limbSwingAmount, float partialTicks, float ageInTicks,
                       float netHeadYaw, float headPitch) {
        if (!UnitCrewPresentation.isParachuting(entity)) {
            return;
        }

        poseStack.pushPose();
        // Gentle pendulum sway in the breeze while descending
        float phase = (ageInTicks * 0.13F) + (entity.getId() * 0.7F);
        float swayRoll = Mth.sin(phase) * 6.5F;
        float swayPitch = Mth.cos(phase * 0.82F) * 4.2F;
        poseStack.mulPose(Axis.ZP.rotationDegrees(swayRoll));
        poseStack.mulPose(Axis.XP.rotationDegrees(swayPitch));

        VertexConsumer vc = buffer.getBuffer(RenderType.entityCutoutNoCull(CANOPY_TEXTURE));
        Matrix4f mat = poseStack.last().pose();
        Matrix3f norm = poseStack.last().normal();

        // 1. 8-panel segmented dome canopy (upper crown + main bell + bottom trim skirt)
        for (int i = 0; i < SEGMENTS; i++) {
            float a0 = (float) (i * (Math.PI * 2.0D / SEGMENTS));
            float a1 = (float) ((i + 1) * (Math.PI * 2.0D / SEGMENTS));
            float c0 = Mth.cos(a0), s0 = Mth.sin(a0);
            float c1 = Mth.cos(a1), s1 = Mth.sin(a1);

            // Subtle alternating olive-drab panel shading so seams read cleanly at distance
            int shade = (i & 1) == 0 ? 255 : 228;
            int skirtShade = (i & 1) == 0 ? 205 : 185;

            // Apex cap ring
            emitQuad(vc, mat, norm, packedLight, shade, shade, shade,
                    0.0F, Y_APEX - 0.05F, 0.0F, 0.5F, 0.0F,
                    c0 * R_APEX, Y_APEX, s0 * R_APEX, 0.0F, 0.18F,
                    c1 * R_APEX, Y_APEX, s1 * R_APEX, 1.0F, 0.18F,
                    0.0F, Y_APEX - 0.05F, 0.0F, 0.5F, 0.0F,
                    0.0F, -1.0F, 0.0F);

            // Upper crown panel (apex -> mid ring)
            float nx = (c0 + c1) * 0.5F;
            float nz = (s0 + s1) * 0.5F;
            emitQuad(vc, mat, norm, packedLight, shade, shade, shade,
                    c0 * R_APEX, Y_APEX, s0 * R_APEX, 0.0F, 0.15F,
                    c0 * R_MID, Y_MID, s0 * R_MID, 0.0F, 0.55F,
                    c1 * R_MID, Y_MID, s1 * R_MID, 1.0F, 0.55F,
                    c1 * R_APEX, Y_APEX, s1 * R_APEX, 1.0F, 0.15F,
                    nx * 0.45F, -0.88F, nz * 0.45F);

            // Main curved bell panel (mid ring -> outer rim)
            emitQuad(vc, mat, norm, packedLight, shade, shade, shade,
                    c0 * R_MID, Y_MID, s0 * R_MID, 0.0F, 0.50F,
                    c0 * R_RIM, Y_RIM, s0 * R_RIM, 0.0F, 0.88F,
                    c1 * R_RIM, Y_RIM, s1 * R_RIM, 1.0F, 0.88F,
                    c1 * R_MID, Y_MID, s1 * R_MID, 1.0F, 0.50F,
                    nx * 0.82F, -0.55F, nz * 0.82F);

            // Lower rim skirt (outer rim -> skirt)
            emitQuad(vc, mat, norm, packedLight, skirtShade, skirtShade, skirtShade,
                    c0 * R_RIM, Y_RIM, s0 * R_RIM, 0.0F, 0.84F,
                    c0 * R_SKIRT, Y_SKIRT, s0 * R_SKIRT, 0.0F, 1.0F,
                    c1 * R_SKIRT, Y_SKIRT, s1 * R_SKIRT, 1.0F, 1.0F,
                    c1 * R_RIM, Y_RIM, s1 * R_RIM, 1.0F, 0.84F,
                    nx, 0.0F, nz);

            // 2. Suspension cord from canopy rim down to left or right shoulder harness riser
            float topX = c0 * (R_SKIRT - 0.04F);
            float topY = Y_SKIRT + 0.02F;
            float topZ = s0 * (R_SKIRT - 0.04F);
            float botX = c0 >= 0.0F ? 0.24F : -0.24F;
            float botY = 0.08F;
            float botZ = 0.02F;
            emitCord(vc, mat, norm, packedLight, topX, topY, topZ, botX, botY, botZ);
        }

        // Cross-chest harness straps at shoulders so risers visibly anchor to soldier
        emitCord(vc, mat, norm, packedLight, -0.24F, 0.08F, -0.14F, -0.24F, 0.52F, -0.14F);
        emitCord(vc, mat, norm, packedLight, 0.24F, 0.08F, -0.14F, 0.24F, 0.52F, -0.14F);

        poseStack.popPose();
    }

    private static void emitCord(VertexConsumer vc, Matrix4f mat, Matrix3f norm, int light,
                                 float x0, float y0, float z0, float x1, float y1, float z1) {
        float w = 0.022F;
        // Two crossed narrow quads so cords remain crisp from every camera angle
        emitQuad(vc, mat, norm, light, 54, 58, 50,
                x0 - w, y0, z0, 0.0F, 0.92F,
                x0 + w, y0, z0, 0.12F, 0.92F,
                x1 + w, y1, z1, 0.12F, 1.0F,
                x1 - w, y1, z1, 0.0F, 1.0F,
                0.0F, 0.0F, 1.0F);
        emitQuad(vc, mat, norm, light, 48, 52, 44,
                x0, y0, z0 - w, 0.0F, 0.92F,
                x0, y0, z0 + w, 0.12F, 0.92F,
                x1, y1, z1 + w, 0.12F, 1.0F,
                x1, y1, z1 - w, 0.0F, 1.0F,
                1.0F, 0.0F, 0.0F);
    }

    private static void emitQuad(VertexConsumer vc, Matrix4f mat, Matrix3f norm, int light,
                                 int r, int g, int b,
                                 float x0, float y0, float z0, float u0, float v0,
                                 float x1, float y1, float z1, float u1, float v1,
                                 float x2, float y2, float z2, float u2, float v2,
                                 float x3, float y3, float z3, float u3, float v3,
                                 float nx, float ny, float nz) {
        vc.vertex(mat, x0, y0, z0).color(r, g, b, 255).uv(u0, v0)
                .overlayCoords(OverlayTexture.NO_OVERLAY).uv2(light).normal(norm, nx, ny, nz).endVertex();
        vc.vertex(mat, x1, y1, z1).color(r, g, b, 255).uv(u1, v1)
                .overlayCoords(OverlayTexture.NO_OVERLAY).uv2(light).normal(norm, nx, ny, nz).endVertex();
        vc.vertex(mat, x2, y2, z2).color(r, g, b, 255).uv(u2, v2)
                .overlayCoords(OverlayTexture.NO_OVERLAY).uv2(light).normal(norm, nx, ny, nz).endVertex();
        vc.vertex(mat, x3, y3, z3).color(r, g, b, 255).uv(u3, v3)
                .overlayCoords(OverlayTexture.NO_OVERLAY).uv2(light).normal(norm, nx, ny, nz).endVertex();
    }
}
