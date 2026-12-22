package com.poseidon.sem_classsystem.client;

import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.math.Axis;
import com.poseidon.sem_classsystem.SemClassSystem;
import com.poseidon.sem_classsystem.item.ArmorPlateItem;
import net.minecraft.client.Minecraft;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.util.Mth;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.HumanoidArm;
import net.minecraft.world.item.ItemStack;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.client.event.RenderHandEvent;
import net.minecraftforge.client.event.ViewportEvent;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.fml.common.Mod;

// 1st-person procedural tactical animation for inserting Armor Plates into a
// worn chest vest (lift -> center across chest -> slide down into carrier -> lock tamp)
// or Helmet Ballistic Inserts onto a worn helmet (lift -> raise to brow -> snap onto dome).
// Also gently dips the non-inserting hand and adds subtle grounded head motion.
@Mod.EventBusSubscriber(modid = SemClassSystem.MODID, bus = Mod.EventBusSubscriber.Bus.FORGE, value = Dist.CLIENT)
public final class ClientPlateInsertAnimator {

    private ClientPlateInsertAnimator() {
    }

    /**
     * Called from {@link ArmorPlateItem}'s {@code IClientItemExtensions.applyForgeHandTransform}.
     * Returns {@code true} while actively animating insertion so vanilla doesn't overwrite our pose.
     */
    public static boolean applyFirstPersonTransform(PoseStack poseStack, LocalPlayer player,
                                                    HumanoidArm arm, ItemStack itemInHand,
                                                    float partialTick, float equipProcess,
                                                    float swingProcess) {
        if (player == null || !player.isUsingItem() || !(itemInHand.getItem() instanceof ArmorPlateItem plate)) {
            return false;
        }
        InteractionHand usedHand = player.getUsedItemHand();
        HumanoidArm usedArm = (usedHand == InteractionHand.MAIN_HAND)
                ? player.getMainArm()
                : player.getMainArm().getOpposite();
        if (arm != usedArm || player.getUseItem() != itemInHand) {
            return false;
        }

        int total = Math.max(1, plate.getUseDuration(itemInHand));
        float remaining = (float) player.getUseItemRemainingTicks() - partialTick + 1.0F;
        float p = Mth.clamp(1.0F - remaining / (float) total, 0.0F, 1.0F);
        float side = (arm == HumanoidArm.RIGHT) ? 1.0F : -1.0F;

        // Start from vanilla idle hand anchor so transition into animation is completely seamless
        poseStack.translate(side * 0.56F, -0.52F, -0.72F);

        if (plate.isHelmetPlate()) {
            applyHelmetInsertCurve(poseStack, side, p);
        } else {
            applyBodyInsertCurve(poseStack, side, p);
        }
        return true;
    }

    private static void applyBodyInsertCurve(PoseStack poseStack, float side, float p) {
        float tx, ty, tz;
        float rx, ry, rz;

        if (p < 0.30F) {
            // Phase 1 (Unzip): hold 3D plate angled ready outside pocket while off-hand unzips carrier
            float k = smoothstep(p / 0.30F);
            tx = -0.18F * side * k;
            ty = 0.14F * k;
            tz = 0.08F * k;
            rx = 12.0F * k;
            ry = 18.0F * side * k;
            rz = 10.0F * side * k;
        } else if (p < 0.72F) {
            // Phase 2 (Put inside): align across chest and firmly slide down into cordura sleeve
            float k = smoothstep((p - 0.30F) / 0.42F);
            float frictionWobble = Mth.sin(k * (float) Math.PI * 3.0F) * 0.010F;
            tx = Mth.lerp(k, -0.18F, -0.36F) * side + frictionWobble * side;
            ty = Mth.lerp(k, 0.14F, -0.46F);
            tz = Mth.lerp(k, 0.08F, 0.18F);
            rx = Mth.lerp(k, 12.0F, -14.0F);
            ry = Mth.lerp(k, 18.0F, 8.0F) * side;
            rz = Mth.lerp(k, 10.0F, 3.0F) * side;
        } else {
            // Phase 3 (Zip back & Velcro lock): seat deep & palm tamp snap
            float k = (p - 0.72F) / 0.28F;
            float snapPulse = Mth.sin(k * (float) Math.PI);
            tx = -0.36F * side;
            ty = -0.46F - 0.10F * snapPulse;
            tz = 0.18F + 0.04F * snapPulse;
            rx = -14.0F - 8.0F * snapPulse;
            ry = 8.0F * side;
            rz = 3.0F * side;
        }

        poseStack.translate(tx, ty, tz);
        poseStack.mulPose(Axis.YP.rotationDegrees(ry));
        poseStack.mulPose(Axis.XP.rotationDegrees(rx));
        poseStack.mulPose(Axis.ZP.rotationDegrees(rz));
    }

    private static void applyHelmetInsertCurve(PoseStack poseStack, float side, float p) {
        float tx, ty, tz;
        float rx, ry, rz;

        if (p < 0.30F) {
            // Phase 1 (Unzip): raise 3D curved helmet shield up cleanly while off-hand opens cover strap
            float k = smoothstep(p / 0.30F);
            tx = -0.18F * side * k;
            ty = 0.28F * k;
            tz = 0.04F * k;
            rx = -14.0F * k;
            ry = 16.0F * side * k;
            rz = -8.0F * side * k;
        } else if (p < 0.72F) {
            // Phase 2 (Fit onto crown): curve onto helmet mounting shroud and slide back onto brow rails
            float k = smoothstep((p - 0.30F) / 0.42F);
            float align = Mth.sin(k * (float) Math.PI * 2.0F) * 0.008F;
            tx = Mth.lerp(k, -0.18F, -0.38F) * side + align * side;
            ty = Mth.lerp(k, 0.28F, 0.60F);
            tz = Mth.lerp(k, 0.04F, 0.18F);
            rx = Mth.lerp(k, -14.0F, -40.0F);
            ry = Mth.lerp(k, 16.0F, 6.0F) * side;
            rz = Mth.lerp(k, -8.0F, -3.0F) * side;
        } else {
            // Phase 3 (Zip/latch): press firmly onto helmet rails until clicked shut
            float k = (p - 0.72F) / 0.28F;
            float snapPulse = Mth.sin(k * (float) Math.PI);
            tx = -0.38F * side;
            ty = 0.60F + 0.06F * snapPulse;
            tz = 0.18F + 0.05F * snapPulse;
            rx = -40.0F - 7.0F * snapPulse;
            ry = 6.0F * side;
            rz = -3.0F * side;
        }

        poseStack.translate(tx, ty, tz);
        poseStack.mulPose(Axis.YP.rotationDegrees(ry));
        poseStack.mulPose(Axis.XP.rotationDegrees(rx));
        poseStack.mulPose(Axis.ZP.rotationDegrees(rz));
    }

    // Off-hand reaches across to unzip carrier flap, holds pocket open during insertion,
    // then sweeps back to zip shut & pat closed.
    @SubscribeEvent
    public static void onRenderOtherHand(RenderHandEvent event) {
        Minecraft mc = Minecraft.getInstance();
        LocalPlayer player = mc.player;
        if (player == null || !player.isUsingItem()) {
            return;
        }
        ItemStack useItem = player.getUseItem();
        if (!(useItem.getItem() instanceof ArmorPlateItem plate)) {
            return;
        }
        if (event.getHand() == player.getUsedItemHand()) {
            return;
        }
        int total = Math.max(1, plate.getUseDuration(useItem));
        float remaining = (float) player.getUseItemRemainingTicks() - event.getPartialTick() + 1.0F;
        float p = Mth.clamp(1.0F - remaining / (float) total, 0.0F, 1.0F);

        float oppSide = (player.getUsedItemHand() == InteractionHand.MAIN_HAND
                ? (player.getMainArm() == HumanoidArm.RIGHT ? -1.0F : 1.0F)
                : (player.getMainArm() == HumanoidArm.RIGHT ? 1.0F : -1.0F));
        float liftY = plate.isHelmetPlate() ? 0.34F : 0.06F;
        float sweepX;
        float pullY;

        if (p < 0.30F) {
            // Reach in to unzip pouch
            float k = smoothstep(p / 0.30F);
            sweepX = -oppSide * 0.28F * k;
            pullY = liftY * k - 0.14F * smoothstep(Math.max(0.0F, (p - 0.10F) / 0.20F));
        } else if (p < 0.72F) {
            // Brace carrier pocket open
            sweepX = -oppSide * 0.26F;
            pullY = liftY - 0.12F;
        } else {
            // Zip back up across flap & give final pat before returning to idle
            float k = (p - 0.72F) / 0.28F;
            float zipSweep = Mth.sin(k * (float) Math.PI);
            sweepX = -oppSide * 0.26F * (1.0F - smoothstep(k));
            pullY = (liftY - 0.12F) * (1.0F - smoothstep(k)) + 0.12F * zipSweep;
        }

        event.getPoseStack().translate(sweepX, pullY, -0.04F);
    }

    // Subtle grounded 1st-person head/camera tilt during plate insertion
    @SubscribeEvent
    public static void onComputeCameraAngles(ViewportEvent.ComputeCameraAngles event) {
        Minecraft mc = Minecraft.getInstance();
        LocalPlayer player = mc.player;
        if (player == null || !player.isUsingItem() || !mc.options.getCameraType().isFirstPerson()) {
            return;
        }
        ItemStack useItem = player.getUseItem();
        if (!(useItem.getItem() instanceof ArmorPlateItem plate)) {
            return;
        }

        int total = Math.max(1, plate.getUseDuration(useItem));
        float remaining = (float) player.getUseItemRemainingTicks() - (float) event.getPartialTick() + 1.0F;
        float p = Mth.clamp(1.0F - remaining / (float) total, 0.0F, 1.0F);

        float env = smoothstep(Math.min(1.0F, p / 0.22F)) * smoothstep(Math.min(1.0F, (1.0F - p) / 0.16F));
        float lockImpulse = (p > 0.72F) ? Mth.sin(((p - 0.72F) / 0.28F) * (float) Math.PI) : 0.0F;
        float side = (player.getUsedItemHand() == InteractionHand.MAIN_HAND
                ? (player.getMainArm() == HumanoidArm.RIGHT ? 1.0F : -1.0F)
                : (player.getMainArm() == HumanoidArm.RIGHT ? -1.0F : 1.0F));

        if (plate.isHelmetPlate()) {
            // Slight upward chin tilt + tiny crisp snap-on nod
            event.setPitch(event.getPitch() - 2.8F * env + 1.4F * lockImpulse);
            event.setRoll(event.getRoll() - 1.4F * side * env);
        } else {
            // Slight glance down toward chest carrier + firm seat nod
            event.setPitch(event.getPitch() + 4.2F * env + 1.8F * lockImpulse);
            event.setRoll(event.getRoll() + 1.6F * side * env);
        }
    }

    private static float smoothstep(float t) {
        float c = Mth.clamp(t, 0.0F, 1.0F);
        return c * c * (3.0F - 2.0F * c);
    }
}
