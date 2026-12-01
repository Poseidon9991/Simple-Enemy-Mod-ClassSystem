// Client-only - tracks exact 1st-person and 3rd-person TaCZ gun muzzle positions
// so mana-infused beams, in-flight streaks, and 3rd-person tracers fire cleanly
// from the weapon barrel tip instead of the shooter's head.
package com.poseidon.sem_classsystem.client;

import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.math.Axis;
import com.tacz.guns.client.model.BedrockGunModel;
import com.tacz.guns.client.model.bedrock.BedrockPart;
import com.tacz.guns.client.renderer.item.GunItemRendererWrapper;
import com.tacz.guns.compat.oculus.OculusCompat;
import com.tacz.guns.entity.EntityKineticBullet;
import net.minecraft.client.Camera;
import net.minecraft.client.Minecraft;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.HumanoidArm;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.phys.Vec3;
import org.joml.Matrix4f;
import org.joml.Vector3f;
import org.joml.Vector4f;

import javax.annotation.Nullable;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

public final class TanyaMuzzleTracker {

    private static final long SAMPLE_MAX_AGE_MS = 250L;
    private static final long BULLET_CACHE_TTL_MS = 8000L;
    private static final double CONVERGENCE_DISTANCE = 32.0D;

    private record RenderFrame(int entityId, Matrix4f basePose, double relX, double relY, double relZ) {
    }

    private record MuzzleSample(double ox, double oy, double oz, long timeMs) {
    }

    private record BulletOffsetEntry(Vec3 eyeToMuzzle, boolean firstPerson, long createdMs) {
    }

    private static final ThreadLocal<Deque<RenderFrame>> RENDER_STACK =
            ThreadLocal.withInitial(() -> new ArrayDeque<>(4));

    // Entity ID -> muzzle offset from entity feet (in world orientation)
    private static final Map<Integer, MuzzleSample> THIRD_PERSON_OFFSETS = new ConcurrentHashMap<>();

    // Bullet entity ID -> frozen initial eye-to-muzzle offset so streaks converge smoothly
    private static final Map<Integer, BulletOffsetEntry> BULLET_OFFSETS = new ConcurrentHashMap<>();

    private TanyaMuzzleTracker() {
    }

    public static void clear() {
        THIRD_PERSON_OFFSETS.clear();
        BULLET_OFFSETS.clear();
        RENDER_STACK.get().clear();
    }

    public static void pushEntityRender(LivingEntity entity, double relX, double relY, double relZ, PoseStack poseStack) {
        if (!ClientTanyaState.isCasterActive(entity.getId()) || OculusCompat.isRenderShadow()) {
            return;
        }
        Matrix4f base = new Matrix4f(poseStack.last().pose());
        // Skip GUI/inventory entity previews which scale the pose matrix heavily
        float det = base.determinant();
        if (!Float.isFinite(det) || Math.abs(Math.abs(det) - 1.0F) > 0.25F) {
            return;
        }
        RENDER_STACK.get().push(new RenderFrame(entity.getId(), base, relX, relY, relZ));
    }

    public static void popEntityRender(LivingEntity entity) {
        if (!ClientTanyaState.hasAnyActiveCaster()) {
            return;
        }
        Deque<RenderFrame> stack = RENDER_STACK.get();
        if (!stack.isEmpty() && stack.peek().entityId == entity.getId()) {
            stack.pop();
        }
    }

    public static void recordThirdPersonMuzzle(PoseStack poseStack, BedrockGunModel model) {
        if (!ClientTanyaState.hasAnyActiveCaster() || OculusCompat.isRenderShadow()) {
            return;
        }
        Deque<RenderFrame> stack = RENDER_STACK.get();
        if (stack.isEmpty()) {
            return;
        }
        List<BedrockPart> path = model.getMuzzleFlashPosPath();
        if (path == null || path.isEmpty()) {
            return;
        }
        RenderFrame frame = stack.peek();
        poseStack.pushPose();
        try {
            for (BedrockPart part : path) {
                part.translateAndRotateAndScale(poseStack);
            }
            Matrix4f muzzleMat = poseStack.last().pose();
            Vector4f p = new Vector4f(muzzleMat.m30(), muzzleMat.m31(), muzzleMat.m32(), 1.0F);
            Matrix4f invBase = new Matrix4f(frame.basePose).invert();
            invBase.transform(p);

            double ox = p.x - frame.relX;
            double oy = p.y - frame.relY;
            double oz = p.z - frame.relZ;
            double distSq = ox * ox + oy * oy + oz * oz;
            if (!Double.isFinite(distSq) || distSq > 4.0D || oy < 0.35D || oy > 2.45D) {
                return;
            }
            THIRD_PERSON_OFFSETS.put(frame.entityId, new MuzzleSample(ox, oy, oz, System.currentTimeMillis()));
        } finally {
            poseStack.popPose();
        }
    }

    /**
     * Exact 1st-person muzzle offset from the active camera position in world coordinates,
     * using TaCZ's live GunItemRendererWrapper.muzzleRenderOffset (with corrected fallback).
     */
    public static Vec3 getFirstPersonMuzzleWorldOffset(Camera camera) {
        Vector3f raw = GunItemRendererWrapper.muzzleRenderOffset;
        if (raw != null && raw.lengthSquared() > 1.0E-4F) {
            Vector3f off = new Vector3f(raw);
            off.rotate(Axis.XN.rotationDegrees(camera.getXRot()));
            off.rotate(Axis.YN.rotationDegrees(camera.getYRot() + 180.0F));
            if (Float.isFinite(off.x) && Float.isFinite(off.y) && Float.isFinite(off.z)
                    && off.lengthSquared() < 9.0F) {
                return new Vec3(off.x, off.y, off.z);
            }
        }
        Minecraft mc = Minecraft.getInstance();
        float yawRad = (float) Math.toRadians(camera.getYRot());
        float pitchRad = (float) Math.toRadians(camera.getXRot());
        Vector3f fwd = new Vector3f(
                -Mth.sin(yawRad) * Mth.cos(pitchRad),
                -Mth.sin(pitchRad),
                Mth.cos(yawRad) * Mth.cos(pitchRad)).normalize();
        // Facing +Z (yaw 0): right is -X (-cos, 0, -sin); right x fwd = +Y (up)
        Vector3f right = new Vector3f(-Mth.cos(yawRad), 0.0F, -Mth.sin(yawRad)).normalize();
        Vector3f up = new Vector3f(right).cross(fwd).normalize();
        float handSign = (mc.player != null && mc.player.getMainArm() == HumanoidArm.LEFT) ? -1.0F : 1.0F;
        Vector3f fallback = new Vector3f(fwd).mul(0.85F).fma(0.20F * handSign, right).fma(-0.14F, up);
        return new Vec3(fallback.x, fallback.y, fallback.z);
    }

    /**
     * Returns the exact world-space muzzle position for any shooter (1st-person or 3rd-person),
     * falling back to a weapon-hand shoulder/barrel estimate if not rendered recently.
     */
    public static Vec3 resolveShotMuzzle(int shooterId, Vec3 serverFallback, Vec3 aimTarget, float partialTick) {
        Minecraft mc = Minecraft.getInstance();
        if (mc.level == null) {
            return serverFallback;
        }
        boolean isFirstPersonLocal = mc.player != null
                && shooterId == mc.player.getId()
                && mc.options.getCameraType().isFirstPerson();
        if (isFirstPersonLocal) {
            Camera cam = mc.gameRenderer.getMainCamera();
            return cam.getPosition().add(getFirstPersonMuzzleWorldOffset(cam));
        }
        Entity ent = mc.level.getEntity(shooterId);
        if (ent instanceof LivingEntity shooter) {
            Vec3 tracked = getTrackedThirdPersonWorldMuzzle(shooter, partialTick);
            if (tracked != null) {
                return tracked;
            }
            Vec3 eye = shooter.getEyePosition(partialTick);
            Vec3 dir = aimTarget.subtract(eye);
            dir = dir.lengthSqr() > 1.0E-5D ? dir.normalize() : shooter.getViewVector(partialTick).normalize();
            return computeShoulderMuzzleFallback(shooter, eye, dir);
        }
        return serverFallback;
    }

    @Nullable
    public static Vec3 getTrackedThirdPersonWorldMuzzle(LivingEntity shooter, float partialTick) {
        MuzzleSample sample = THIRD_PERSON_OFFSETS.get(shooter.getId());
        if (sample == null) {
            return null;
        }
        if (System.currentTimeMillis() - sample.timeMs > SAMPLE_MAX_AGE_MS) {
            return null;
        }
        double ex = Mth.lerp(partialTick, shooter.xo, shooter.getX());
        double ey = Mth.lerp(partialTick, shooter.yo, shooter.getY());
        double ez = Mth.lerp(partialTick, shooter.zo, shooter.getZ());
        return new Vec3(ex + sample.ox, ey + sample.oy, ez + sample.oz);
    }

    public static Vec3 computeShoulderMuzzleFallback(LivingEntity shooter, Vec3 eyePos, Vec3 dir) {
        Vec3 right = dir.cross(new Vec3(0.0D, 1.0D, 0.0D));
        if (right.lengthSqr() < 1.0E-4D) {
            double yawRad = Math.toRadians(shooter.getYHeadRot());
            right = new Vec3(-Math.cos(yawRad), 0.0D, -Math.sin(yawRad));
        } else {
            right = right.normalize();
        }
        Vec3 up = right.cross(dir).normalize();
        double handSign = (shooter.getMainArm() == HumanoidArm.LEFT) ? -1.0D : 1.0D;
        return eyePos
                .add(dir.scale(1.05D))
                .add(right.scale(0.30D * handSign))
                .subtract(up.scale(0.24D));
    }

    /**
     * Smoothly converging muzzle offset for an in-flight bullet so both custom mana streaks
     * and 3rd-person TaCZ tracers originate at the barrel tip instead of the shooter's eyes.
     */
    public static Vec3 getBulletConvergenceOffset(EntityKineticBullet bullet, float partialTick, double distFromEye) {
        double conv = Math.max(0.0D, CONVERGENCE_DISTANCE - distFromEye) / CONVERGENCE_DISTANCE;
        if (conv <= 0.001D) {
            return Vec3.ZERO;
        }
        BulletOffsetEntry entry = getOrCreateBulletOffset(bullet, partialTick);
        if (entry == null) {
            return Vec3.ZERO;
        }
        return entry.eyeToMuzzle.scale(conv);
    }

    public static double getConvergenceFactor(double distFromEye) {
        return Math.max(0.0D, CONVERGENCE_DISTANCE - distFromEye) / CONVERGENCE_DISTANCE;
    }

    @Nullable
    private static BulletOffsetEntry getOrCreateBulletOffset(EntityKineticBullet bullet, float partialTick) {
        int id = bullet.getId();
        long now = System.currentTimeMillis();
        BulletOffsetEntry existing = BULLET_OFFSETS.get(id);
        if (existing != null) {
            return existing;
        }
        if (BULLET_OFFSETS.size() > 160) {
            BULLET_OFFSETS.entrySet().removeIf(e -> now - e.getValue().createdMs > BULLET_CACHE_TTL_MS);
        }
        Entity ownerEnt = bullet.getOwner();
        if (!(ownerEnt instanceof LivingEntity shooter)) {
            return null;
        }
        Minecraft mc = Minecraft.getInstance();
        boolean isFirstPersonLocal = mc.player != null
                && shooter.getId() == mc.player.getId()
                && mc.options.getCameraType().isFirstPerson();

        Vec3 eyeToMuzzle;
        if (isFirstPersonLocal) {
            Camera cam = mc.gameRenderer.getMainCamera();
            Vector3f fpOff = bullet.getFirstPersonRenderOffset();
            if (fpOff != null && fpOff.lengthSquared() > 1.0E-4F) {
                Vector3f off = new Vector3f(fpOff);
                off.rotate(Axis.XN.rotationDegrees(bullet.getCameraXRot()));
                off.rotate(Axis.YN.rotationDegrees(bullet.getCameraYRot() + 180.0F));
                eyeToMuzzle = new Vec3(off.x, off.y, off.z);
            } else {
                eyeToMuzzle = getFirstPersonMuzzleWorldOffset(cam);
            }
        } else {
            Vec3 eye = shooter.getEyePosition(partialTick);
            Vec3 tracked = getTrackedThirdPersonWorldMuzzle(shooter, partialTick);
            if (tracked != null) {
                eyeToMuzzle = tracked.subtract(eye);
            } else {
                Vec3 vel = bullet.getDeltaMovement();
                Vec3 dir = vel.lengthSqr() > 1.0E-5D ? vel.normalize() : shooter.getViewVector(partialTick).normalize();
                eyeToMuzzle = computeShoulderMuzzleFallback(shooter, eye, dir).subtract(eye);
            }
        }

        BulletOffsetEntry created = new BulletOffsetEntry(eyeToMuzzle, isFirstPersonLocal, now);
        BULLET_OFFSETS.put(id, created);
        return created;
    }
}
