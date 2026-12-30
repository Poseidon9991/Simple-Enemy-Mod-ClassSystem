package com.poseidon.sem_classsystem.client;

import com.poseidon.sem_classsystem.bridge.IVehicleSeen;
import com.poseidon.sem_classsystem.config.ClassSystemConfig;
import net.minecraft.client.Camera;
import net.minecraft.client.Minecraft;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.phys.Vec3;

// Client-side vehicle simulation LOD helpers (SBW-free so it stays unit-testable and soft-dep safe).
// Skips redundant client-side collision prediction for parked, occluded/unseen, or far non-local hulls.
public final class VehicleClientLod {

    static final double REST_EPS_SQR = 1.0E-6D;
    static final long UNSEEN_TICKS = 4L;

    private VehicleClientLod() {}

    public static boolean isLocal(Entity vehicle) {
        Minecraft mc = Minecraft.getInstance();
        Entity player = mc.player;
        if (player != null && player.getRootVehicle() == vehicle) return true;
        Entity camera = mc.getCameraEntity();
        return camera != null && (camera == vehicle || camera.getRootVehicle() == vehicle);
    }

    public static boolean atRest(Entity vehicle) {
        Vec3 motion = vehicle.getDeltaMovement();
        return isAtRest(vehicle.onGround(), motion.x, motion.z,
                vehicle.getX() - vehicle.xo, vehicle.getY() - vehicle.yo, vehicle.getZ() - vehicle.zo);
    }

    public static boolean isAtRest(boolean onGround, double motionX, double motionZ,
                                   double dx, double dy, double dz) {
        if (!onGround) return false;
        if (motionX * motionX + motionZ * motionZ > REST_EPS_SQR) return false;
        return dx * dx + dy * dy + dz * dz <= REST_EPS_SQR;
    }

    public static boolean isUnseen(long seenTick, long gameTime) {
        return seenTick != IVehicleSeen.NEVER && (gameTime - seenTick) > UNSEEN_TICKS;
    }

    public static boolean far(Entity vehicle) {
        int dist = ClassSystemConfig.perfClientVehicleFarSimDistance();
        if (dist <= 0) return false;
        return beyondCamera(vehicle.getX(), vehicle.getY(), vehicle.getZ(), dist);
    }

    public static boolean beyondCamera(double x, double y, double z, double dist) {
        Minecraft mc = Minecraft.getInstance();
        if (mc.gameRenderer == null) return false;
        Camera cam = mc.gameRenderer.getMainCamera();
        Vec3 pos = cam.getPosition();
        double dx = x - pos.x;
        double dy = y - pos.y;
        double dz = z - pos.z;
        return dx * dx + dy * dy + dz * dz > dist * dist;
    }

    public static boolean shouldSkipClientMove(Entity vehicle) {
        if (!ClassSystemConfig.perfClientVehicleSimLod() || isLocal(vehicle)) return false;
        if (atRest(vehicle)) return true;
        if (vehicle instanceof IVehicleSeen seen
                && isUnseen(seen.semcs$seenTick(), vehicle.level().getGameTime())) {
            return true;
        }
        return far(vehicle);
    }
}
