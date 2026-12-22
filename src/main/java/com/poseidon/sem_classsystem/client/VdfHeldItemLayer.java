// Client package - renderers only exist on the client (never server code!)
package com.poseidon.sem_classsystem.client;

import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.math.Axis;
import com.poseidon.sem_classsystem.entity.UnitCrewPresentation;
import com.poseidon.sem_classsystem.entity.VdfUnitEntity;
import com.tacz.guns.api.item.IGun;
import net.minecraft.client.model.geom.ModelPart;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.util.Mth;
import net.minecraft.client.renderer.ItemInHandRenderer;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.client.renderer.entity.RenderLayerParent;
import net.minecraft.client.renderer.entity.layers.RenderLayer;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.item.ItemDisplayContext;
import net.minecraft.world.item.ItemStack;

// Renders the militia's held item at the model's rightHandAnchor bone -
// our standalone replacement for SEM's GunLayerRenderer (which was bound to
// AbstractUnit). Bone chain is resolved by name so this stays correct even
// if the rig's root tree changes.
//
// The gun transform is the same smoothly-blended stance MixinGunLayerMeleeItem
// layers onto SEM's GunLayerRenderer: low-ready patrol carry lerps into the
// shouldered combat stance on the shared combatBlend, per-shot recoil kicks
// the muzzle back, and the reload blend cants the weapon with the animated
// arms - so what you see in hand always matches the arm pose.
//   idle    - translate(0, 0.35, 0.13), YP -180, XP -90  (lowered carry)
//   combat  - translate(0, 0.1, 0.28),  YP -180, XP -95  (raised, shouldered)
//   minigun - translate(0.01, 0.3, -0.25), YP -180, XP -70, roll +6 (hip carry)
public class VdfHeldItemLayer extends RenderLayer<VdfUnitEntity, VdfUnitModel> {

    private final ItemInHandRenderer itemInHandRenderer;

    public VdfHeldItemLayer(RenderLayerParent<VdfUnitEntity, VdfUnitModel> parent,
                            ItemInHandRenderer itemInHandRenderer) {
        super(parent);
        this.itemInHandRenderer = itemInHandRenderer;
    }

    @Override
    public void render(PoseStack poseStack, MultiBufferSource buffer, int packedLight,
                       VdfUnitEntity entity, float limbSwing, float limbSwingAmount,
                       float partialTicks, float ageInTicks, float netHeadYaw, float headPitch) {
        if (entity.isDeadOrDying()) {
            return;
        }
        ModelPart part = this.getParentModel().root();
        if (!part.hasChild("fakeRoot")) {
            return;
        }
        ModelPart fakeRoot = part.getChild("fakeRoot");
        ModelPart unit = fakeRoot.getChild("unit");

        if (UnitCrewPresentation.shouldHideHeldWeapon(entity)) {
            if (UnitCrewPresentation.getCrewActivity(entity) == UnitCrewPresentation.ACTIVITY_LOADING_MORTAR) {
                ItemStack ordnance = UnitCrewPresentation.getCrewOrdnance(entity);
                if (!ordnance.isEmpty() && unit.hasChild("rightArm")
                        && unit.getChild("rightArm").hasChild("rightHandAnchor")) {
                    ModelPart rightArm = unit.getChild("rightArm");
                    ModelPart anchor = rightArm.getChild("rightHandAnchor");
                    poseStack.pushPose();
                    unit.translateAndRotate(poseStack);
                    rightArm.translateAndRotate(poseStack);
                    anchor.translateAndRotate(poseStack);
                    poseStack.translate(0.11D, 0.04D, -0.05D);
                    poseStack.mulPose(Axis.XP.rotationDegrees(-95.0F));
                    poseStack.mulPose(Axis.YP.rotationDegrees(180.0F));
                    poseStack.scale(0.85F, 0.85F, 0.85F);
                    this.itemInHandRenderer.renderItem(entity, ordnance,
                            ItemDisplayContext.THIRD_PERSON_RIGHT_HAND, false,
                            poseStack, buffer, packedLight);
                    poseStack.popPose();
                }
            }
            return;
        }

        // Render offhand bandage / IFAK kit in the left hand while the unit is using it
        if (entity.isUsingItem() && !entity.getOffhandItem().isEmpty() && unit.hasChild("leftArm")) {
            ModelPart leftArm = unit.getChild("leftArm");
            poseStack.pushPose();
            unit.translateAndRotate(poseStack);
            leftArm.translateAndRotate(poseStack);
            poseStack.mulPose(Axis.XP.rotationDegrees(-90.0F));
            poseStack.mulPose(Axis.YP.rotationDegrees(180.0F));
            poseStack.translate(-1.0F / 16.0F, 0.125F, -0.625F);
            this.itemInHandRenderer.renderItem(entity, entity.getOffhandItem(),
                    ItemDisplayContext.THIRD_PERSON_LEFT_HAND, true,
                    poseStack, buffer, packedLight);
            poseStack.popPose();
        }

        ItemStack stack = entity.getItemInHand(InteractionHand.MAIN_HAND);
        if (stack.isEmpty()) {
            return;
        }
        // Bone lookup: root -> fakeRoot -> unit -> rightArm -> rightHandAnchor.
        // fakeRoot is used for traversal ONLY - SEM's GunLayerRenderer never
        // applies its pose (its root() IS fakeRoot and it transforms unit ->
        // arm -> anchor). Applying fakeRoot's (0,6,-1) offset here drops the
        // gun 6/16 under the arm instead of resting it on top like PMC.
        if (!unit.hasChild("rightArm")
                || !unit.getChild("rightArm").hasChild("rightHandAnchor")) {
            return;
        }
        ModelPart rightArm = unit.getChild("rightArm");
        ModelPart anchor = rightArm.getChild("rightHandAnchor");

        IGun iGun = IGun.getIGunOrNull(stack);
        ResourceLocation gunId = iGun != null ? iGun.getGunId(stack) : null;
        boolean minigun = gunId != null && gunId.getPath().contains("minigun");

        poseStack.pushPose();
        unit.translateAndRotate(poseStack);
        rightArm.translateAndRotate(poseStack);
        anchor.translateAndRotate(poseStack);

        if (minigun) {
            // Hip carry - SEM's minigun branch overrides both stances
            poseStack.translate(0.01D, 0.3D, -0.25D);
            poseStack.mulPose(Axis.YP.rotationDegrees(-180.0F));
            poseStack.mulPose(Axis.XP.rotationDegrees(-70.0F));
            poseStack.mulPose(Axis.ZP.rotationDegrees(6.0F));
        } else if (iGun != null) {
            // Blended carry: the same smooth combatBlend/recoil/reload inputs
            // the model's arm pose runs on, so hand and gun never disagree.
            UnitProceduralAnimState state = UnitProceduralAnimState.get(entity);
            float b = state.smoothCombatBlend();
            float recoil = state.recoilImpulse() * UnitProceduralAnimState.classRecoilScale(entity);
            float rel = state.smoothReloadBlend();

            double ty = Mth.lerp(b, 0.35D, 0.10D);
            double tz = Mth.lerp(b, 0.13D, 0.28D) - recoil * 0.012D;
            float rx = Mth.lerp(b, -90.0F, -95.0F) + recoil * 1.5F + rel * 8.0F;
            float rz = rel * -16.0F;

            poseStack.translate(0.0D, ty, tz);
            poseStack.mulPose(Axis.YP.rotationDegrees(-180.0F));
            poseStack.mulPose(Axis.XP.rotationDegrees(rx));
            if (Math.abs(rz) > 0.01F) {
                poseStack.mulPose(Axis.ZP.rotationDegrees(rz));
            }
        } else {
            // Melee / non-gun item - same grip + wrist follow-through that
            // MixinGunLayerMeleeItem applies on the SEM unit path so knives
            // and machetes sit inside the fist and track combo slashes.
            UnitProceduralAnimState state = UnitProceduralAnimState.get(entity);
            float swing = state.meleeSwingProgress();
            poseStack.mulPose(Axis.XP.rotationDegrees(-90.0F));
            poseStack.mulPose(Axis.YP.rotationDegrees(180.0F));
            if (swing > 0.001F) {
                float wristSnap = Mth.sin(swing * (float) Math.PI) * 18.0F;
                poseStack.mulPose(Axis.XP.rotationDegrees(wristSnap));
            }
            poseStack.translate(0.0F, 0.0625F, -0.0625F);
            this.itemInHandRenderer.renderItem(entity, stack,
                    ItemDisplayContext.THIRD_PERSON_RIGHT_HAND, false,
                    poseStack, buffer, packedLight);
            poseStack.popPose();
            return;
        }
        poseStack.scale(1.0F, -1.0F, -1.0F);
        this.itemInHandRenderer.renderItem(entity, stack,
                ItemDisplayContext.THIRD_PERSON_RIGHT_HAND, false,
                poseStack, buffer, packedLight);
        poseStack.popPose();
    }
}
