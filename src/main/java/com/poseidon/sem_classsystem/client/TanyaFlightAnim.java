// Client-only - shared smoothed Type-95 Aerial Mage flight animation state & poses
// for both Players and Units (PMC, BHQ, VDF, RU, US, Terrorists).
package com.poseidon.sem_classsystem.client;

import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.math.Axis;
import com.poseidon.sem_classsystem.event.TanyaFlightEvents;
import net.minecraft.client.model.geom.ModelPart;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.player.Player;

import java.util.Map;
import java.util.WeakHashMap;

public final class TanyaFlightAnim {

    private static final Map<LivingEntity, State> STATES = new WeakHashMap<>();
    private static final State IDLE_STATE = new State();

    private TanyaFlightAnim() {
    }

    public static final class State {
        private float lastAgeInTicks = Float.NaN;
        private int lastSampledTick = Integer.MIN_VALUE;
        private float lastSampledYaw = Float.NaN;
        private float sampledSpeed = 0.0F;
        private float sampledFwd = 1.0F;
        private float sampledSide = 0.0F;
        private float sampledTurnRate = 0.0F;

        public float flightBlend = 0.0F;
        public float speedBlend = 0.0F;
        public float boostBlend = 0.0F;
        public float moveForward = 1.0F;
        public float moveSide = 0.0F;
        public float bankRate = 0.0F;
    }

    public static synchronized State get(LivingEntity entity) {
        return STATES.computeIfAbsent(entity, k -> new State());
    }

    public static boolean isType95Flying(LivingEntity entity) {
        if (!entity.isAlive() || entity.isPassenger() || entity.isInWater()) {
            return false;
        }
        if (entity instanceof Player player) {
            if (player.isFallFlying() || player.isSwimming()) {
                return false;
            }
            return TanyaFlightEvents.hasFullTanyaSet(player)
                    && (player.getAbilities().flying || ClientTanyaState.isFlying(player.getId()));
        }
        return ClientTanyaState.isFlying(entity.getId());
    }

    public static State update(LivingEntity entity, float ageInTicks) {
        if (!ClientTanyaState.hasAnyFlyer() && !(entity instanceof Player)) {
            synchronized (STATES) {
                if (!STATES.containsKey(entity)) {
                    return IDLE_STATE;
                }
            }
        }
        State s = get(entity);
        float dt;
        if (Float.isNaN(s.lastAgeInTicks) || ageInTicks < s.lastAgeInTicks) {
            dt = 0.05F;
            s.flightBlend = isType95Flying(entity) ? 1.0F : 0.0F;
            s.lastSampledTick = Integer.MIN_VALUE;
            s.lastSampledYaw = entity.yBodyRot;
            s.sampledTurnRate = 0.0F;
        } else {
            float rawDt = ageInTicks - s.lastAgeInTicks;
            if (Math.abs(rawDt) < 1.0E-4F) {
                return s;
            }
            dt = Mth.clamp(rawDt, 0.0F, 1.5F);
        }
        s.lastAgeInTicks = ageInTicks;

        boolean flying = isType95Flying(entity);
        float targetFlight = flying ? 1.0F : 0.0F;
        float flightAlpha = 1.0F - (float) Math.exp(-dt * (flying ? 0.28F : 0.34F));
        s.flightBlend = Mth.lerp(flightAlpha, s.flightBlend, targetFlight);
        if (!flying && s.flightBlend < 0.002F) {
            s.flightBlend = 0.0F;
            s.speedBlend = 0.0F;
            return s;
        }

        float pt = Mth.frac(ageInTicks);
        if (entity.tickCount != s.lastSampledTick) {
            int tickDelta = (s.lastSampledTick == Integer.MIN_VALUE || entity.tickCount < s.lastSampledTick)
                    ? 1 : Math.min(4, entity.tickCount - s.lastSampledTick);
            s.lastSampledTick = entity.tickCount;

            double dx = entity.getX() - entity.xo;
            double dz = entity.getZ() - entity.zo;
            float horizDist = (float) Math.sqrt(dx * dx + dz * dz);
            if (horizDist > 2.5F) {
                horizDist = 0.0F;
            }
            float speedAlpha = 1.0F - (float) Math.pow(0.60D, tickDelta);
            s.sampledSpeed = Mth.lerp(speedAlpha, s.sampledSpeed, horizDist);

            float interpYaw = Mth.rotLerp(pt, entity.yBodyRotO, entity.yBodyRot);
            if (!Float.isNaN(s.lastSampledYaw)) {
                float rawTurn = Mth.clamp(Mth.wrapDegrees(interpYaw - s.lastSampledYaw) / tickDelta, -25.0F, 25.0F);
                s.sampledTurnRate = Mth.lerp(speedAlpha, s.sampledTurnRate, rawTurn);
            }
            s.lastSampledYaw = interpYaw;

            if (horizDist > 0.015F) {
                float yawRad = interpYaw * Mth.DEG_TO_RAD;
                float fx = -Mth.sin(yawRad);
                float fz = Mth.cos(yawRad);
                float inv = 1.0F / horizDist;
                float tFwd = Mth.clamp((float) (dx * fx + dz * fz) * inv, -1.0F, 1.0F);
                float tSide = Mth.clamp((float) (-dx * fz + dz * fx) * inv, -1.0F, 1.0F);
                float dirAlpha = 1.0F - (float) Math.pow(0.62D, tickDelta);
                s.sampledFwd = Mth.lerp(dirAlpha, s.sampledFwd, tFwd);
                s.sampledSide = Mth.lerp(dirAlpha, s.sampledSide, tSide);
            } else {
                float relax = 1.0F - (float) Math.pow(0.75D, tickDelta);
                s.sampledFwd = Mth.lerp(relax, s.sampledFwd, 1.0F);
                s.sampledSide = Mth.lerp(relax, s.sampledSide, 0.0F);
            }
        }

        float targetSpeed = Mth.clamp((s.sampledSpeed - 0.02F) / 0.30F, 0.0F, 1.0F);
        float targetBoost = ClientTanyaState.isBoostActive(entity.getId()) ? 1.0F : 0.0F;
        float blendAlpha = 1.0F - (float) Math.exp(-dt * 0.28F);
        s.speedBlend = Mth.lerp(blendAlpha, s.speedBlend, targetSpeed);
        s.boostBlend = Mth.lerp(blendAlpha, s.boostBlend, targetBoost);
        s.moveForward = Mth.lerp(blendAlpha, s.moveForward, s.sampledFwd);
        s.moveSide = Mth.lerp(blendAlpha, s.moveSide, s.sampledSide);
        s.bankRate = Mth.lerp(blendAlpha, s.bankRate, s.sampledTurnRate);

        return s;
    }

    public static float forwardPitchDeg(State s) {
        float boostLean = 10.0F * s.boostBlend * s.speedBlend * Mth.clamp(s.moveForward, 0.0F, 1.0F);
        return s.flightBlend * (8.0F + 28.0F * s.speedBlend * Mth.clamp(s.moveForward, -0.35F, 1.0F) + boostLean);
    }

    public static float bankRollDeg(State s) {
        return s.flightBlend * Mth.clamp(s.moveSide * 13.0F * s.speedBlend + s.bankRate * 1.1F, -20.0F, 20.0F);
    }

    // Master PoseStack flight tilt & hover bob (applied in LivingEntityRenderer.setupRotations
    // so the entity, 3D Type-95 armor + articulated conduit, and held weapon all lean together).
    public static void applyPoseStackRotation(LivingEntity entity, PoseStack poseStack, float ageInTicks) {
        State s = update(entity, ageInTicks);
        if (s.flightBlend <= 0.001F) {
            return;
        }
        float hoverBob = Mth.sin(ageInTicks * 0.14F) * 0.06F * s.flightBlend * (1.0F - 0.55F * s.speedBlend);
        float pitchDeg = forwardPitchDeg(s);
        float bankDeg = bankRollDeg(s);

        poseStack.translate(0.0F, 0.92F + hoverBob, 0.0F);
        poseStack.mulPose(Axis.XP.rotationDegrees(-pitchDeg));
        poseStack.mulPose(Axis.ZP.rotationDegrees(bankDeg));
        poseStack.translate(0.0F, -0.92F, 0.0F);
    }

    // PlayerModel bone posing in PlayerModel coordinates (leg default Y = 12, Z = 0).
    public static void applyPlayerModelPose(Player player, float ageInTicks,
                                            ModelPart head, ModelPart body,
                                            ModelPart rightArm, ModelPart leftArm,
                                            ModelPart rightLeg, ModelPart leftLeg,
                                            boolean armsOccupied) {
        State s = update(player, ageInTicks);
        float fb = s.flightBlend;
        if (fb <= 0.001F) {
            return;
        }
        float sp = s.speedBlend;
        float pitchRad = forwardPitchDeg(s) * Mth.DEG_TO_RAD;
        float flutter = Mth.sin(ageInTicks * 0.16F) * 0.06F;

        // Counter-pitch head so player keeps looking forward into flight
        head.xRot -= pitchRad * 0.72F;

        // Aerial mage leg silhouette (hover knee-tuck -> cruise stream)
        float targetRRotX = Mth.lerp(sp, 0.22F + flutter, 0.44F + flutter);
        float targetLRotX = Mth.lerp(sp, -0.34F - flutter * 0.6F, 0.26F - flutter * 0.8F);
        float targetLY = Mth.lerp(sp, 10.8F, 11.6F);
        float targetLZ = Mth.lerp(sp, -1.3F, 0.2F);
        float targetRY = 12.0F;
        float targetRZ = Mth.lerp(sp, 0.4F, 0.5F);

        rightLeg.xRot = Mth.lerp(fb, rightLeg.xRot, targetRRotX);
        leftLeg.xRot = Mth.lerp(fb, leftLeg.xRot, targetLRotX);
        rightLeg.yRot = Mth.lerp(fb, rightLeg.yRot, 0.0F);
        leftLeg.yRot = Mth.lerp(fb, leftLeg.yRot, 0.0F);
        rightLeg.zRot = Mth.lerp(fb, rightLeg.zRot, 0.07F);
        leftLeg.zRot = Mth.lerp(fb, leftLeg.zRot, -0.07F);
        rightLeg.y = Mth.lerp(fb, rightLeg.y, targetRY);
        rightLeg.z = Mth.lerp(fb, rightLeg.z, targetRZ);
        leftLeg.y = Mth.lerp(fb, leftLeg.y, targetLY);
        leftLeg.z = Mth.lerp(fb, leftLeg.z, targetLZ);

        if (armsOccupied) {
            // Keep TaCZ gun / held-tool / bow aiming level with the horizon while body leans
            rightArm.xRot -= pitchRad * 0.65F;
            leftArm.xRot -= pitchRad * 0.65F;
        } else {
            float armSway = Mth.sin(ageInTicks * 0.12F) * 0.05F;
            float targetArmX = 0.20F + sp * 0.45F + armSway;
            float targetArmZ = 0.24F + sp * 0.08F;
            rightArm.xRot = Mth.lerp(fb, rightArm.xRot, targetArmX);
            leftArm.xRot = Mth.lerp(fb, leftArm.xRot, targetArmX - armSway * 0.5F);
            rightArm.yRot = Mth.lerp(fb, rightArm.yRot, -0.06F);
            leftArm.yRot = Mth.lerp(fb, leftArm.yRot, 0.06F);
            rightArm.zRot = Mth.lerp(fb, rightArm.zRot, targetArmZ);
            leftArm.zRot = Mth.lerp(fb, leftArm.zRot, -targetArmZ);
        }
    }
}
