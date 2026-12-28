package com.poseidon.sem_classsystem.compat.sbw.naval;

import com.atsuishio.superbwarfare.data.vehicle.subdata.EngineInfo;
import com.atsuishio.superbwarfare.entity.vehicle.base.VehicleEntity;
import com.atsuishio.superbwarfare.entity.vehicle.utils.VehicleVecUtils;
import com.poseidon.sem_classsystem.compat.sbw.FcpCompat;
import com.poseidon.sem_classsystem.compat.sbw.UnitCrewAdapter;
import com.poseidon.sem_classsystem.compat.sbw.air.HeliFlightController;
import net.minecraft.core.BlockPos;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.Vec3;

import javax.annotation.Nullable;
import java.util.Map;
import java.util.WeakHashMap;

// Server-side smooth hydrodynamic controller replacing SBW's native shipEngine when
// an AI helmsman is driving seat 0. Fixes native shipEngine's 4 weaknesses:
//   1. Zero stationary turning -> adds low-speed bow-thruster pivot.
//   2. Rudder sign-flip during braking -> PD yaw directly from target bearing error.
//   3. 40-tick steering lag -> damped yaw rate + sqrt braking curve near dock/waypoint.
//   4. Permanent beaching trap -> auto tow-off shove toward nearest deep water.
// Leaves downInputDown/upInputDown untouched so TriomphantEntity.travel() owns SSBN diving.
public final class ShipMotionController {

    public static final class ControlOrder {
        public Vec3 targetPos = Vec3.ZERO;
        public float desiredYaw = 0.0F;
        public double speedFraction = 0.85D;
        public boolean holdStation = false;
        public boolean reverseAllowed = true;
        public long updatedTick = Long.MIN_VALUE;

        // Critically-damped internal state
        float yawRateDeg = 0.0F;
        double currentSpeed = 0.0D;
    }

    private static final Map<VehicleEntity, ControlOrder> ORDERS = new WeakHashMap<>();

    private ShipMotionController() {}

    public static void submitOrder(VehicleEntity ship, Vec3 targetPos, float desiredYaw,
                                   double speedFraction, boolean holdStation) {
        synchronized (ORDERS) {
            ControlOrder o = ORDERS.computeIfAbsent(ship, k -> new ControlOrder());
            o.targetPos = targetPos;
            o.desiredYaw = desiredYaw;
            o.speedFraction = Mth.clamp(speedFraction, -0.5D, 1.0D);
            o.holdStation = holdStation;
            o.updatedTick = ship.level().getGameTime();
        }
    }

    public static void release(VehicleEntity ship) {
        synchronized (ORDERS) {
            ORDERS.remove(ship);
        }
    }

    public static void clearAll() {
        synchronized (ORDERS) {
            ORDERS.clear();
        }
    }

    @Nullable
    private static ControlOrder activeOrder(VehicleEntity ship) {
        if (!(ship.getFirstPassenger() instanceof Mob pilot) || !pilot.isAlive()
                || !UnitCrewAdapter.canUseVehicles(pilot)) {
            release(ship);
            return null;
        }
        if (ship.isWreck() || (ship.getMaxHealth() > 0.0F && ship.getHealth() <= 0.10F * ship.getMaxHealth())) {
            return null;
        }
        ControlOrder o;
        synchronized (ORDERS) {
            o = ORDERS.get(ship);
        }
        if (o == null) return null;
        if (ship.level().getGameTime() - o.updatedTick > 25L) {
            release(ship);
            return null;
        }
        return o;
    }

    public static boolean tickServer(VehicleEntity ship, EngineInfo.Ship engine) {
        ControlOrder order = activeOrder(ship);
        if (order == null) return false;

        double buoyancy = engine.getBuoyancy();
        float maxFwd = Math.max(0.25F, engine.getMaxForwardSpeedRate());
        float maxBack = Math.max(0.15F, engine.getMaxBackwardSpeedRate());
        float steerSpd = Math.max(0.03F, engine.getSteeringSpeed());
        double energyCostRate = engine.getEnergyCostRate();
        double pitchRate = engine.getBodyPitchRate();

        // 1. Preserve native buoyancy so ships & SSBN float at exact designed waterline
        double subHeight = VehicleVecUtils.getSubmergedHeight(ship);
        if (buoyancy != 0.0D && subHeight > 0.0D) {
            Vec3 dm = ship.getDeltaMovement();
            ship.setDeltaMovement(dm.x, dm.y + buoyancy * subHeight, dm.z);
        }

        // 2. Fuel check
        int maxEnergy = ship.getMaxEnergy();
        int drain = (int) (energyCostRate * Math.abs(ship.getPower()));
        boolean hasPower = maxEnergy <= 0 || ship.getEnergy() > Math.max(0, drain);

        if (FcpCompat.engineBlocked(ship)) {
            FcpCompat.holdEngineStart(ship);
        }
        if (!hasPower) {
            order.currentSpeed = Mth.lerp(0.08D, order.currentSpeed, 0.0D);
            ship.setPower(Mth.lerp(0.10F, ship.getPower(), 0.0F));
            Vec3 dm = ship.getDeltaMovement();
            ship.setDeltaMovement(dm.x * 0.90D, dm.y, dm.z * 0.90D);
            return true;
        }

        // 3. Auto beach-escape: gently nudge grounded/stranded hulls back toward deeper water
        boolean inWater = ship.isInFluidType() || subHeight > 0.15D;
        if (!inWater || (ship.onGround() && !order.holdStation)) {
            Vec3 escape = findDeepWaterEscapeVector(ship.level(), ship);
            if (escape != null) {
                Vec3 dm = ship.getDeltaMovement();
                ship.setDeltaMovement(dm.x * 0.72D + escape.x * 0.12D, dm.y + (ship.onGround() ? 0.04D : 0.0D),
                        dm.z * 0.72D + escape.z * 0.12D);
            } else if (ship.onGround()) {
                Vec3 dm = ship.getDeltaMovement();
                ship.setDeltaMovement(dm.x * 0.75D, dm.y, dm.z * 0.75D);
            }
        }

        // 4. Water drag (gentle keel alignment)
        Vec3 dm = ship.getDeltaMovement();
        if (inWater) {
            double drag = Mth.clamp(0.86D - 0.03D * Math.min(subHeight, ship.getBbHeight()), 0.74D, 0.88D);
            dm = new Vec3(dm.x * drag, dm.y * 0.85D, dm.z * drag);
        } else {
            dm = new Vec3(dm.x * 0.94D, dm.y * 0.99D, dm.z * 0.94D);
        }

        // 5. Critically-damped PD steering (with stationary bow-thruster pivot, zero sign-flip)
        boolean largeHull = ship.getBbWidth() > 8.0F || steerSpd < 0.06F;
        float maxYawStep = largeHull
                ? Mth.clamp(steerSpd * 30.0F, 0.7F, 1.8F)
                : Mth.clamp(steerSpd * 28.0F, 2.2F, 5.2F);
        float yawErr = Mth.wrapDegrees(order.desiredYaw - ship.getYRot());
        float wantYawRate = order.holdStation && Math.abs(yawErr) < 8.0F
                ? 0.0F
                : Mth.clamp(yawErr * (largeHull ? 0.08F : 0.16F), -maxYawStep, maxYawStep);
        order.yawRateDeg = Mth.lerp(largeHull ? 0.10F : 0.22F, order.yawRateDeg, wantYawRate);
        if (Math.abs(yawErr) < 0.35F && Math.abs(order.yawRateDeg) < 0.12F) {
            order.yawRateDeg = 0.0F;
        }
        float nextYaw = Mth.wrapDegrees(ship.getYRot() + order.yawRateDeg);
        ship.setYRot(nextYaw);
        ship.setDeltaRot(Mth.clamp(-order.yawRateDeg * (largeHull ? 1.5F : 4.5F), -14.0F, 14.0F));

        // 6. Propulsion with sqrt braking curve & forward-turn attenuation
        double maxSpeedBpt = Math.min(largeHull ? 0.42D : 0.68D, 0.24D + maxFwd * 0.24D);
        double maxBackBpt = Math.min(0.28D, 0.14D + maxBack * 0.18D);
        double targetSpeed;
        if (order.holdStation) {
            targetSpeed = 0.0D;
        } else if (order.speedFraction < 0.0D) {
            targetSpeed = order.speedFraction * maxBackBpt;
        } else {
            double turnAtten = Math.abs(yawErr) > 75.0F ? 0.30D : (Math.abs(yawErr) > 35.0F ? 0.65D : 1.0D);
            double dist = Math.hypot(order.targetPos.x - ship.getX(), order.targetPos.z - ship.getZ());
            double brakeScale = dist < 16.0D ? Mth.clamp(Math.sqrt(dist / 16.0D), 0.20D, 1.0D) : 1.0D;
            targetSpeed = maxSpeedBpt * order.speedFraction * turnAtten * brakeScale;
        }
        double accelRate = targetSpeed > order.currentSpeed ? (largeHull ? 0.04D : 0.09D) : (largeHull ? 0.07D : 0.14D);
        order.currentSpeed = Mth.lerp(accelRate, order.currentSpeed, targetSpeed);
        if (Math.abs(order.currentSpeed) < 0.004D && order.holdStation) {
            order.currentSpeed = 0.0D;
        }

        double rad = Math.toRadians(nextYaw);
        double fx = -Math.sin(rad);
        double fz = Math.cos(rad);
        if (inWater) {
            dm = new Vec3(
                    Mth.lerp(0.22D, dm.x, fx * order.currentSpeed),
                    dm.y,
                    Mth.lerp(0.22D, dm.z, fz * order.currentSpeed));
        }
        ship.setDeltaMovement(dm);

        // Update SBW synced power & bow-rise pitch for authentic wake/animation
        float normPower = (float) Mth.clamp(order.currentSpeed / Math.max(0.1D, maxSpeedBpt), -0.6D, 1.0D);
        ship.setPower(Mth.lerp(0.16F, ship.getPower(), normPower));
        if (pitchRate > 0.0D) {
            float wantPitch = Mth.clamp((float) (-ship.getPower() * pitchRate * 8.0D), -8.0F, 6.0F);
            ship.setXRot(HeliFlightController.lerpAngle(ship.getXRot(), wantPitch, 0.12F));
        } else {
            ship.setXRot(HeliFlightController.lerpAngle(ship.getXRot(), 0.0F, 0.16F));
        }
        ship.consumeEnergy((int) (energyCostRate * Math.abs(ship.getPower())));
        return true;
    }

    @Nullable
    private static Vec3 findDeepWaterEscapeVector(Level level, VehicleEntity ship) {
        int baseY = Mth.floor(ship.getY());
        BlockPos.MutableBlockPos m = new BlockPos.MutableBlockPos();
        int bestDepth = 0;
        double bestDx = 0.0D;
        double bestDz = 0.0D;
        double minR = Math.max(3.0D, ship.getBbWidth() * 0.5D + 1.0D);
        for (int i = 0; i < 8; i++) {
            double ang = (i * Math.PI) / 4.0D;
            double ux = Math.cos(ang);
            double uz = Math.sin(ang);
            for (double r : new double[]{minR, minR + 4.0D, minR + 8.0D}) {
                int bx = Mth.floor(ship.getX() + ux * r);
                int bz = Mth.floor(ship.getZ() + uz * r);
                if (!level.hasChunk(bx >> 4, bz >> 4)) continue;
                int depth = NavalNodeEvaluator.waterDepthAt(level, bx, baseY, bz, m);
                if (depth > bestDepth) {
                    bestDepth = depth;
                    bestDx = ux;
                    bestDz = uz;
                }
            }
        }
        return bestDepth >= 1 ? new Vec3(bestDx, 0.0D, bestDz) : null;
    }
}
