package com.poseidon.sem_classsystem.mixin;

import net.minecraft.client.model.HumanoidModel;
import net.minecraft.client.model.geom.ModelPart;
import org.joml.Matrix4f;
import org.joml.Vector3f;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import software.bernie.geckolib.cache.object.GeoBone;
import software.bernie.geckolib.renderer.GeoArmorRenderer;
import software.bernie.geckolib.util.RenderUtils;

import java.util.IdentityHashMap;
import java.util.Map;

@Mixin(GeoArmorRenderer.class)
public abstract class MixinGeoArmorRenderer {

    @Shadow(remap = false)
    protected GeoBone rightLeg;

    @Shadow(remap = false)
    protected GeoBone leftLeg;

    @Shadow(remap = false)
    protected GeoBone rightBoot;

    @Shadow(remap = false)
    protected GeoBone leftBoot;

    // GeoLib never snapshots pivot in BoneSnapshot, so remember each boot
    // bone's asset pivot before the first correction. The renderer instance is
    // reused for every wearer; without this the next frame would mistake the
    // corrected pivot for the asset pivot.
    @Unique
    private final Map<GeoBone, float[]> semcs$assetBootPivots = new IdentityHashMap<>();

    @Unique
    private final Matrix4f semcs$bootRotation = new Matrix4f();

    @Inject(method = "applyBaseTransformations", at = @At("TAIL"), remap = false)
    private void semcs$transformBootsWithoutLegBones(HumanoidModel<?> baseModel, CallbackInfo ci) {
        if (baseModel == null) {
            return;
        }
        if (this.rightLeg == null && this.rightBoot != null) {
            ModelPart rightLegPart = baseModel.rightLeg;
            RenderUtils.matchModelPartRot(rightLegPart, this.rightBoot);
            this.rightBoot.updatePosition(rightLegPart.x + 2.0F, 12.0F - rightLegPart.y, rightLegPart.z);
        }
        if (this.leftLeg == null && this.leftBoot != null) {
            ModelPart leftLegPart = baseModel.leftLeg;
            RenderUtils.matchModelPartRot(leftLegPart, this.leftBoot);
            this.leftBoot.updatePosition(leftLegPart.x - 2.0F, 12.0F - leftLegPart.y, leftLegPart.z);
        }

        semcs$pinBootToLegPivot(baseModel.rightLeg, this.rightBoot);
        semcs$pinBootToLegPivot(baseModel.leftLeg, this.leftBoot);
    }

    // GeckoLib bone transform order is:
    //   T(pos) * T(pivot) * R * S * T(-pivot)
    // Keeping the asset pivot and encoding the unit/asset pivot mismatch in
    // T(pos) is only correct while R is identity. Once the knee bends, that
    // translation stays in model space while the foot rotates in leg space, so
    // the boot orbits around the wrong center. Put the boot pivot at the same
    // point as the humanoid leg pivot and rotate the residual alignment
    // translation with the boot instead. At zero rotation the transform is
    // byte-for-byte the old one (including scale compensation), so the tuned
    // standing fit is preserved while kneeling stops orbiting.
    @Unique
    private void semcs$pinBootToLegPivot(ModelPart legPart, GeoBone boot) {
        if (boot == null) {
            return;
        }

        float[] assetPivot = this.semcs$assetBootPivots.computeIfAbsent(boot,
                bone -> new float[]{bone.getPivotX(), bone.getPivotY(), bone.getPivotZ()});

        // GeoArmorRenderer renders its geo through scale(-1,-1,1) after a
        // 1.5-block lift. Therefore a HumanoidModel pivot (x,y,z) is the geo
        // pivot (-x,24-y,z); vanilla legs map exactly to the vanilla boot
        // pivots shipped by the armor geo files.
        float legPivotX = -legPart.x;
        float legPivotY = 24.0F - legPart.y;
        float legPivotZ = legPart.z;

        // Convert GeckoLib's pos fields into the translation actually used by
        // RenderUtils.translateMatrixToBone: (-posX,posY,posZ).
        float restX = -boot.getPosX();
        float restY = boot.getPosY();
        float restZ = boot.getPosZ();

        // Scaling also happens about the pivot. Compensate for moving that
        // pivot away from the asset pivot or the zero-rotation fit would shift
        // by (1-scale)*(newPivot-oldPivot).
        restX += (1.0F - boot.getScaleX()) * (assetPivot[0] - legPivotX);
        restY += (1.0F - boot.getScaleY()) * (assetPivot[1] - legPivotY);
        restZ += (1.0F - boot.getScaleZ()) * (assetPivot[2] - legPivotZ);

        // Match RenderUtils.rotateMatrixAroundBone exactly: Z, then Y, then X
        // post-multiplied into the pose. The correction is a leg-local vector,
        // not a static world-space offset.
        Vector3f rotated = this.semcs$bootRotation
                .identity()
                .rotateZ(boot.getRotZ())
                .rotateY(boot.getRotY())
                .rotateX(boot.getRotX())
                .transformDirection(restX, restY, restZ, new Vector3f());

        boot.updatePivot(legPivotX, legPivotY, legPivotZ);
        boot.updatePosition(-rotated.x, rotated.y, rotated.z);
    }
}
