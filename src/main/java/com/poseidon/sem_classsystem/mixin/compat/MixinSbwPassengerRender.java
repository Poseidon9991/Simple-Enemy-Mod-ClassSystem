package com.poseidon.sem_classsystem.mixin.compat;

import com.atsuishio.superbwarfare.data.vehicle.subdata.SeatInfo;
import com.atsuishio.superbwarfare.entity.vehicle.base.VehicleEntity;
import com.mojang.blaze3d.vertex.PoseStack;
import net.minecraft.client.Camera;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.client.renderer.entity.EntityRenderDispatcher;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.phys.Vec3;
import org.joml.Matrix4d;
import org.joml.Vector4d;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import java.lang.reflect.Method;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

// Locks mounted LivingEntity renders onto the Superb Warfare vehicle's exact partialTick-interpolated
// seat transform instead of vanilla linear (xOld -> getX()) passenger interpolation. Eliminates
// visual seat jumping/bobbing on turns, turret sweeps, bumps, seat swaps, and network packet snaps.
@Mixin(EntityRenderDispatcher.class)
public abstract class MixinSbwPassengerRender {

    @Unique
    private static final double semcs$SEAT_LOCK_DIST_SQ = 80.0D * 80.0D;

    @Unique
    private static final Map<EntityType<?>, Double> semcs$PASSENGER_Y_CACHE = new ConcurrentHashMap<>();

    @Unique
    private static volatile Method semcs$passengerYOffsetMethod;

    @Unique
    private static volatile boolean semcs$passengerYOffsetSearched = false;

    @Unique
    private static double semcs$passengerYOffset(EntityType<?> type) {
        Double cached = semcs$PASSENGER_Y_CACHE.get(type);
        if (cached != null) return cached;
        double val = semcs$computePassengerYOffset(type);
        semcs$PASSENGER_Y_CACHE.put(type, val);
        return val;
    }

    @Unique
    private static double semcs$computePassengerYOffset(EntityType<?> type) {
        if (!semcs$passengerYOffsetSearched) {
            try {
                Class<?> cfg = Class.forName("com.atsuishio.superbwarfare.config.server.VehicleConfig");
                semcs$passengerYOffsetMethod = cfg.getMethod("getPassengerYOffset", EntityType.class);
            } catch (Throwable ignored) {
                semcs$passengerYOffsetMethod = null;
            }
            semcs$passengerYOffsetSearched = true;
        }
        Method m = semcs$passengerYOffsetMethod;
        if (m == null) return 0.0D;
        try {
            Object res = m.invoke(null, type);
            return res instanceof Number n ? n.doubleValue() : 0.0D;
        } catch (Throwable ignored) {
            return 0.0D;
        }
    }

    @Shadow
    public Camera camera;

    @Unique
    private final boolean[] semcs$seatShiftStack = new boolean[8];

    @Unique
    private int semcs$seatShiftDepth = 0;

    @Inject(method = "render", at = @At("HEAD"))
    private <E extends Entity> void semcs$lockPassengerToSeat(E entity, double x, double y, double z,
                                                              float yaw, float partialTicks, PoseStack poseStack,
                                                              MultiBufferSource buffer, int packedLight,
                                                              CallbackInfo ci) {
        boolean shifted = false;
        if (this.semcs$seatShiftDepth < this.semcs$seatShiftStack.length
                && entity instanceof LivingEntity
                && entity.getVehicle() instanceof VehicleEntity vehicle
                && !vehicle.isRemoved()
                && this.camera != null
                && !(x == 0.0D && y == 0.0D && z == 0.0D)
                && (x * x + y * y + z * z) <= semcs$SEAT_LOCK_DIST_SQ) {
            double lerpX = Mth.lerp(partialTicks, entity.xOld, entity.getX());
            double lerpY = Mth.lerp(partialTicks, entity.yOld, entity.getY());
            double lerpZ = Mth.lerp(partialTicks, entity.zOld, entity.getZ());
            Vec3 cam = this.camera.getPosition();
            // Confirm this is a world-space entity render (not an inventory/GUI preview)
            if (Math.abs((lerpX - cam.x) - x) < 0.25D
                    && Math.abs((lerpY - cam.y) - y) < 0.25D
                    && Math.abs((lerpZ - cam.z) - z) < 0.25D) {
                int seatIdx = vehicle.getSeatIndex(entity);
                var computed = vehicle.computed();
                List<SeatInfo> seats = computed != null ? computed.seats() : null;
                if (seats != null && seatIdx >= 0 && seatIdx < seats.size()) {
                    SeatInfo seat = seats.get(seatIdx);
                    if (seat != null && !seat.getHidePassenger()) {
                        Vec3 local = seat.getPosition();
                        Matrix4d mat = local != null ? vehicle.getTransformFromString(seat.transform, partialTicks) : null;
                        Vector4d world = mat != null ? vehicle.transformPosition(mat, local.x, local.y, local.z) : null;
                        if (world != null) {
                            double exactX = world.x;
                            double exactY = world.y + semcs$passengerYOffset(entity.getType());
                            double exactZ = world.z;
                            double dx = exactX - lerpX;
                            double dy = exactY - lerpY;
                            double dz = exactZ - lerpZ;
                            if (Double.isFinite(dx) && Double.isFinite(dy) && Double.isFinite(dz)
                                    && dx * dx + dy * dy + dz * dz < 16.0D * 16.0D) {
                                poseStack.pushPose();
                                poseStack.translate(dx, dy, dz);
                                shifted = true;
                            }
                        }
                    }
                }
            }
        }
        if (this.semcs$seatShiftDepth < this.semcs$seatShiftStack.length) {
            this.semcs$seatShiftStack[this.semcs$seatShiftDepth] = shifted;
        }
        this.semcs$seatShiftDepth++;
    }

    @Inject(method = "render", at = @At("RETURN"))
    private <E extends Entity> void semcs$popPassengerSeatLock(E entity, double x, double y, double z,
                                                               float yaw, float partialTicks, PoseStack poseStack,
                                                               MultiBufferSource buffer, int packedLight,
                                                               CallbackInfo ci) {
        if (this.semcs$seatShiftDepth > 0) {
            this.semcs$seatShiftDepth--;
            if (this.semcs$seatShiftDepth < this.semcs$seatShiftStack.length
                    && this.semcs$seatShiftStack[this.semcs$seatShiftDepth]) {
                this.semcs$seatShiftStack[this.semcs$seatShiftDepth] = false;
                poseStack.popPose();
            }
        }
    }
}
