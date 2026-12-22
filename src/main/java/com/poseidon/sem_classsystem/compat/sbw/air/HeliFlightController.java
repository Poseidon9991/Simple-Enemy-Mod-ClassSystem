package com.poseidon.sem_classsystem.compat.sbw.air;

import com.atsuishio.superbwarfare.data.vehicle.subdata.EngineInfo;
import com.atsuishio.superbwarfare.entity.vehicle.base.VehicleEntity;
import com.poseidon.sem_classsystem.compat.sbw.FcpCompat;
import com.poseidon.sem_classsystem.compat.sbw.UnitCrewAdapter;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.phys.Vec3;

import javax.annotation.Nullable;
import java.util.Map;
import java.util.WeakHashMap;

// Server+Client flight controller overriding SBW's helicopterEngine when an AI pilot is driving.
// Runs directly on each helicopter's own SBW stats (gravity, liftSpeed, speed, energyCost) so
// SBW, FCP 2.0+, and Ultima Ratio helicopters all fly smoothly without external airframe JSON tables.
public final class HeliFlightController {

    public enum FlightMode {
        PARKED,
        TAKEOFF,
        FLYING,
        HOVER,
        LANDING,
        RAPPEL
    }

    public static final class ControlOrder {
        public FlightMode mode = FlightMode.PARKED;
        public Vec3 targetPos = Vec3.ZERO;
        public float desiredYaw = 0.0F;
        public boolean hasPitchOverride = false;
        public float desiredPitchDeg = 0.0F;
        public double maxHorizSpeed = 0.72D;
        public float maxTiltDeg = 18.0F;
        public long updatedTick = Long.MIN_VALUE;
    }

    private static final Map<VehicleEntity, ControlOrder> ORDERS = new WeakHashMap<>();

    private HeliFlightController() {}

    public static void submitOrder(VehicleEntity heli, FlightMode mode, Vec3 targetPos,
                                   float desiredYaw, boolean hasPitchOverride, float desiredPitchDeg,
                                   double maxHorizSpeed, float maxTiltDeg) {
        synchronized (ORDERS) {
            ControlOrder o = ORDERS.computeIfAbsent(heli, k -> new ControlOrder());
            o.mode = mode;
            o.targetPos = targetPos;
            o.desiredYaw = desiredYaw;
            o.hasPitchOverride = hasPitchOverride;
            o.desiredPitchDeg = desiredPitchDeg;
            o.maxHorizSpeed = maxHorizSpeed;
            o.maxTiltDeg = maxTiltDeg;
            o.updatedTick = heli.level().getGameTime();
        }
    }

    public static void release(VehicleEntity heli) {
        synchronized (ORDERS) {
            ORDERS.remove(heli);
        }
    }

    @Nullable
    private static ControlOrder activeOrder(VehicleEntity heli) {
        if (!(heli.getFirstPassenger() instanceof Mob pilot) || !pilot.isAlive()
                || !UnitCrewAdapter.isCrewCapable(pilot)) {
            release(heli);
            return null;
        }
        if (heli.isWreck() || (heli.getMaxHealth() > 0.0F && heli.getHealth() <= 0.10F * heli.getMaxHealth())) {
            // Let SBW run its native spin-out crash sequence below 10% hull HP
            return null;
        }
        ControlOrder o;
        synchronized (ORDERS) {
            o = ORDERS.get(heli);
        }
        if (o == null) return null;
        long age = heli.level().getGameTime() - o.updatedTick;
        if (age > 25L) {
            // Stale goal/order: gently fall back unless parked
            release(heli);
            return null;
        }
        return o;
    }

    public static boolean hasActiveAiControl(VehicleEntity heli) {
        return activeOrder(heli) != null;
    }

    // Client tick: keep rotor animation synced from synchedPropellerRot and apply clean aerodynamic bank roll.
    public static boolean tickClient(VehicleEntity heli) {
        if (!(heli.getFirstPassenger() instanceof Mob m)
                || !m.isAlive()
                || !UnitCrewAdapter.isCrewCapable(m)
                || heli.isWreck()
                || (heli.getMaxHealth() > 0.0F && heli.getHealth() <= 0.10F * heli.getMaxHealth())) {
            return false;
        }
        heli.setPropellerRot(heli.getPropellerRot() + 30.0F * heli.getSynchedPropellerRot());

        if (heli.onGround()) {
            heli.setZRot(lerpAngle(heli.getRoll(), 0.0F, 0.25F));
            return true;
        }
        double yawRad = Math.toRadians(heli.getYRot());
        double rx = -Math.cos(yawRad);
        double rz = -Math.sin(yawRad);
        Vec3 dm = heli.getDeltaMovement();
        double lateralSpeed = dm.x * rx + dm.z * rz;
        float visualRoll = Mth.clamp((float) (lateralSpeed * 28.0D), -24.0F, 24.0F);
        heli.setZRot(lerpAngle(heli.getRoll(), visualRoll, 0.16F));
        return true;
    }

    // Server tick invoked inside MixinHeliEngine when helicopterEngine runs (before baseTick subtracts gravity).
    public static boolean tickServer(VehicleEntity heli, EngineInfo.Helicopter engine) {
        ControlOrder order = activeOrder(heli);
        if (order == null) return false;

        heli.setLeftInputDown(false);
        heli.setRightInputDown(false);
        heli.setForwardInputDown(false);
        heli.setBackInputDown(false);
        heli.setUpInputDown(false);
        heli.setDownInputDown(false);
        heli.setHoverMode(false);

        double g = Math.max(0.02D, heli.computed().getGravity());
        float lift = Math.max(0.35F, engine.getLiftSpeed());
        float yawSpeed = Math.max(1.2F, engine.getYawSpeed());
        float hoverPower = Mth.clamp((float) (g / (lift * 0.66D)), 0.042F, 0.105F);
        int maxEnergy = heli.getMaxEnergy();
        int energy = heli.getEnergy();
        int energyCost = (int) engine.getEnergyCostRate();
        boolean hasFuel = maxEnergy <= 0 || energy > Math.max(0, energyCost);

        // 1. PARKED: shut down rotors on deck and stay still
        if (order.mode == FlightMode.PARKED) {
            float nextPow = Math.max(0.0F, heli.getPower() - 0.006F);
            heli.setPower(nextPow);
            float synch = Mth.lerp(0.20F, heli.getSynchedPropellerRot(), nextPow);
            heli.setSynchedPropellerRot(synch);
            heli.setPropellerRot(heli.getPropellerRot() + 30.0F * synch);
            if (nextPow < 0.004F) {
                heli.setEngineStart(false);
                heli.setEngineStartOver(false);
                if (synch < 0.002F) heli.setSynchedPropellerRot(0.0F);
            }
            heli.setXRot(lerpAngle(heli.getXRot(), 0.0F, 0.25F));
            heli.setZRot(lerpAngle(heli.getRoll(), 0.0F, 0.25F));
            Vec3 dm = heli.getDeltaMovement();
            heli.setDeltaMovement(dm.x * 0.68D, Math.min(0.0D, dm.y), dm.z * 0.68D);
            return true;
        }

        // 2. Fuel exhaustion / autorotative cushioned sink
        if (!hasFuel) {
            heli.setEngineStart(false);
            heli.setEngineStartOver(false);
            float nextPow = Math.max(0.0F, heli.getPower() * 0.96F);
            heli.setPower(nextPow);
            heli.setSynchedPropellerRot(Mth.lerp(0.15F, heli.getSynchedPropellerRot(), nextPow));
            heli.setPropellerRot(heli.getPropellerRot() + 30.0F * heli.getSynchedPropellerRot());
            heli.setXRot(lerpAngle(heli.getXRot(), 0.0F, 0.12F));
            heli.setZRot(lerpAngle(heli.getRoll(), 0.0F, 0.12F));
            Vec3 dm = heli.getDeltaMovement();
            double sinkY = Math.max(-0.22D, dm.y * 0.85D);
            heli.setDeltaMovement(dm.x * 0.92D, sinkY, dm.z * 0.92D);
            return true;
        }

        // 3. Engine start & FCP spool-up compatibility
        if (FcpCompat.engineBlocked(heli)) {
            FcpCompat.holdEngineStart(heli);
        }
        if (!heli.getEngineStart()) {
            heli.setEngineStart(true);
            try {
                if (engine.getEngineStartSound() != null) {
                    heli.level().playSound(null, heli, engine.getEngineStartSound(), heli.getSoundSource(), 2.4F, 1.0F);
                }
            } catch (Throwable ignored) {
            }
        }
        float curPow = heli.getPower();
        float targetSpool = Math.max(hoverPower, 0.055F);
        if (!heli.getEngineStartOver()) {
            curPow = Math.min(targetSpool, curPow + 0.005F);
            heli.setPower(curPow);
            float synch = Mth.lerp(0.22F, heli.getSynchedPropellerRot(), curPow);
            heli.setSynchedPropellerRot(synch);
            heli.setPropellerRot(heli.getPropellerRot() + 30.0F * synch);
            if (curPow >= 0.042F) {
                heli.setEngineStartOver(true);
            }
            if (!heli.getEngineStartOver()) {
                heli.consumeEnergy((int) (energyCost * 4.0F * curPow));
                return true;
            }
        }

        // 4. Compute PD velocity commands in world XZ + Y
        Vec3 pos = heli.position();
        Vec3 vel = heli.getDeltaMovement();
        Vec3 toTarget = new Vec3(order.targetPos.x - pos.x, 0.0D, order.targetPos.z - pos.z);
        double distH = toTarget.length();
        Vec3 dirH = distH > 0.05D ? toTarget.scale(1.0D / distH) : Vec3.ZERO;

        double maxSpeed = Math.max(0.20D, order.maxHorizSpeed * (0.85D + 0.35D * engine.getSpeed()));
        if (order.mode == FlightMode.TAKEOFF) {
            maxSpeed = Math.min(maxSpeed, 0.18D);
        } else if (order.mode == FlightMode.HOVER || order.mode == FlightMode.RAPPEL) {
            maxSpeed = Math.min(maxSpeed, 0.36D);
        } else if (order.mode == FlightMode.LANDING) {
            maxSpeed = distH > 14.0D ? maxSpeed : Math.min(0.28D, distH * 0.09D);
        }

        double wantSpeedH = distH > 18.0D ? maxSpeed : Math.min(maxSpeed, distH * 0.075D);
        Vec3 vCmdH = dirH.scale(wantSpeedH);

        // Obstacle avoidance for flight/hover modes (disabled on final landing flare)
        Vec3 avoid = (order.mode == FlightMode.FLYING || order.mode == FlightMode.HOVER)
                ? HeliTerrainScanner.obstacleAvoidance(heli, vCmdH)
                : Vec3.ZERO;
        vCmdH = vCmdH.add(avoid.x, 0.0D, avoid.z);
        double vCmdLen = vCmdH.length();
        if (vCmdLen > maxSpeed) {
            vCmdH = vCmdH.scale(maxSpeed / vCmdLen);
        }

        // Enforce safe ground/water floor on flying/hovering states
        double targetY = order.targetPos.y;
        if (order.mode == FlightMode.FLYING || order.mode == FlightMode.HOVER) {
            double floorY = HeliTerrainScanner.minSafeFloorY(heli, vCmdH);
            targetY = Math.max(targetY, floorY) + avoid.y * 8.0D;
        }

        double maxClimb = order.mode == FlightMode.LANDING ? 0.18D : 0.34D;
        double maxDescent = switch (order.mode) {
            case LANDING -> (pos.y - targetY) > 5.0D ? 0.18D : ((pos.y - targetY) > 1.8D ? 0.09D : 0.05D);
            case RAPPEL -> 0.14D;
            default -> 0.24D;
        };
        double vyCmd = Mth.clamp((targetY - pos.y) * 0.14D, -maxDescent, maxClimb);

        // Horizontal accel & attitude tilt
        double dampH = (order.mode == FlightMode.HOVER || order.mode == FlightMode.RAPPEL
                || order.mode == FlightMode.LANDING) ? 0.88D : 0.94D;
        double ax = Mth.clamp((vCmdH.x - vel.x) * 0.17D, -0.055D, 0.055D);
        double az = Mth.clamp((vCmdH.z - vel.z) * 0.17D, -0.055D, 0.055D);

        float nextYaw = turnYawTowards(heli.getYRot(), order.desiredYaw, Math.max(4.5F, Math.min(11.0F, yawSpeed * 1.8F)));
        heli.setYRot(nextYaw);

        double yawRad = Math.toRadians(nextYaw);
        double fx = -Math.sin(yawRad);
        double fz = Math.cos(yawRad);
        double rx = -Math.cos(yawRad);
        double rz = -Math.sin(yawRad);

        double aFwd = ax * fx + az * fz;
        double aRight = ax * rx + az * rz;
        float desiredPitch = order.hasPitchOverride
                ? Mth.clamp(order.desiredPitchDeg, -28.0F, 28.0F)
                : Mth.clamp((float) Math.toDegrees(Math.atan2(aFwd, Math.max(g * 1.2D, 0.06D))),
                        -order.maxTiltDeg, order.maxTiltDeg);
        float desiredRoll = Mth.clamp((float) Math.toDegrees(Math.atan2(aRight, Math.max(g * 1.2D, 0.06D))),
                -order.maxTiltDeg, order.maxTiltDeg);

        if (heli.onGround() && vyCmd <= 0.02D) {
            desiredPitch = 0.0F;
            desiredRoll = 0.0F;
        }
        heli.setXRot(lerpAngle(heli.getXRot(), desiredPitch, 0.22F));
        heli.setZRot(lerpAngle(heli.getRoll(), desiredRoll, 0.22F));

        // Vertical thrust cancels baseTick gravity (-g) + tracks vyCmd cleanly
        double vyDamped = vel.y * 0.84D;
        double aVertNeed = g + Mth.clamp((vyCmd - vyDamped) * 0.42D, -g * 0.85D, g * 1.65D);
        double vxNext = vel.x * dampH + ax;
        double vzNext = vel.z * dampH + az;
        double vyNext = vyDamped + aVertNeed;
        heli.setDeltaMovement(vxNext, vyNext, vzNext);

        // Update visual rotor speed & power consumption smoothly
        float thrustRatio = (float) Mth.clamp(aVertNeed / g, 0.35D, 1.85D);
        float targetPower = Mth.clamp(hoverPower * thrustRatio, 0.032F, 0.12F);
        heli.setPower(targetPower);
        float synch = Mth.lerp(0.22F, heli.getSynchedPropellerRot(), targetPower);
        heli.setSynchedPropellerRot(synch);
        heli.setPropellerRot(heli.getPropellerRot() + 30.0F * synch);
        heli.consumeEnergy((int) (energyCost * 8.3333F * Math.abs(targetPower)));
        return true;
    }

    private static float turnYawTowards(float current, float target, float maxStepDeg) {
        float diff = Mth.wrapDegrees(target - current);
        if (Math.abs(diff) <= maxStepDeg) return current + diff;
        return current + Math.copySign(maxStepDeg, diff);
    }

    public static float lerpAngle(float current, float target, float alpha) {
        float diff = Mth.wrapDegrees(target - current);
        return current + diff * alpha;
    }
}
