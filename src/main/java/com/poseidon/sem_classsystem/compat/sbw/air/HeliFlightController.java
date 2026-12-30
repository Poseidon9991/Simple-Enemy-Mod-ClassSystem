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

        // Internal smooth aerodynamic state (persists across ticks for natural rotorcraft feel)
        double smoothedTargetY = Double.NaN;
        float yawRateDeg = 0.0F;
        double smoothAvoidX = 0.0D;
        double smoothAvoidZ = 0.0D;
        Vec3 cachedAvoid = Vec3.ZERO;
        long avoidSampleTick = Long.MIN_VALUE;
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

    public static void clearAll() {
        synchronized (ORDERS) {
            ORDERS.clear();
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

    // Client tick: keep rotor animation synced from synchedPropellerRot, apply clean aerodynamic bank roll,
    // and neutralize baseTick()'s client-side gravity + move() so handleClientSync() alone drives visual position.
    public static boolean tickClient(VehicleEntity heli) {
        if (!(heli.getFirstPassenger() instanceof Mob m)
                || !m.isAlive()
                || !UnitCrewAdapter.canFlyHelicopters(m)
                || heli.isWreck()
                || (heli.getMaxHealth() > 0.0F && heli.getHealth() <= 0.10F * heli.getMaxHealth())) {
            return false;
        }
        heli.setPropellerRot(heli.getPropellerRot() + 30.0F * heli.getSynchedPropellerRot());

        // SBW's handleClientSync() skips yaw/pitch lerp when interpolationSteps <= 0 (e.g. stationary hover turns).
        // Keep visual attitude tracking authoritative server yaw/pitch and synced bank roll continuously.
        heli.setYRot(lerpAngle(heli.getYRot(), heli.getServerYaw(), 0.30F));
        heli.setXRot(lerpAngle(heli.getXRot(), heli.getServerPitch(), 0.30F));

        // Server writes exact desired aerodynamic bank roll into synced DELTA_ROT.
        float targetRoll = Mth.clamp(heli.getDeltaRot(), -42.0F, 42.0F);
        if (heli.getSynchedPropellerRot() < 0.025F && heli.onGround()) {
            targetRoll = 0.0F;
        }
        heli.setZRot(lerpAngle(heli.getRoll(), targetRoll, 0.24F));

        double g = heli.computed().getGravity();
        heli.setDeltaMovement(0.0D, g, 0.0D);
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
        boolean hasEnergy = heli.hasEnergyStorage();
        int maxEnergy = hasEnergy ? heli.getMaxEnergy() : 0;
        int energy = hasEnergy ? heli.getEnergy() : Integer.MAX_VALUE;
        int energyCost = (int) engine.getEnergyCostRate();
        boolean hasFuel = !hasEnergy || maxEnergy <= 0 || energy > Math.max(0, energyCost);

        // 1. PARKED: shut down rotors on deck and stay still
        if (order.mode == FlightMode.PARKED) {
            order.smoothedTargetY = Double.NaN;
            order.yawRateDeg = 0.0F;
            order.smoothAvoidX = 0.0D;
            order.smoothAvoidZ = 0.0D;
            order.cachedAvoid = Vec3.ZERO;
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
            heli.setDeltaRot(0.0F);
            Vec3 dm = heli.getDeltaMovement();
            heli.setDeltaMovement(dm.x * 0.68D, Math.min(0.0D, dm.y), dm.z * 0.68D);
            return true;
        }

        // 2. Fuel exhaustion: dead stop on ground, cushioned autorotative sink if airborne
        if (!hasFuel) {
            heli.setEngineStart(false);
            heli.setEngineStartOver(false);
            float nextPow = Math.max(0.0F, heli.getPower() * (heli.onGround() ? 0.85F : 0.96F));
            if (nextPow < 0.004F) nextPow = 0.0F;
            heli.setPower(nextPow);
            heli.setSynchedPropellerRot(Mth.lerp(0.18F, heli.getSynchedPropellerRot(), nextPow));
            heli.setPropellerRot(heli.getPropellerRot() + 30.0F * heli.getSynchedPropellerRot());
            heli.setXRot(lerpAngle(heli.getXRot(), 0.0F, 0.15F));
            heli.setZRot(lerpAngle(heli.getRoll(), 0.0F, 0.15F));
            heli.setDeltaRot(0.0F);
            Vec3 dm = heli.getDeltaMovement();
            if (heli.onGround()) {
                heli.setDeltaMovement(dm.x * 0.55D, Math.min(0.0D, dm.y), dm.z * 0.55D);
            } else {
                double sinkY = Math.max(-0.22D, dm.y * 0.85D);
                heli.setDeltaMovement(dm.x * 0.92D, sinkY, dm.z * 0.92D);
            }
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

        // 4. Compute smooth aerodynamic velocity commands in world XZ + Y
        Vec3 pos = heli.position();
        Vec3 vel = heli.getDeltaMovement();
        Vec3 toTarget = new Vec3(order.targetPos.x - pos.x, 0.0D, order.targetPos.z - pos.z);
        double distH = toTarget.length();
        boolean fineHover = order.mode == FlightMode.HOVER || order.mode == FlightMode.RAPPEL;
        Vec3 dirH = (distH > (fineHover ? 0.65D : 0.15D)) ? toTarget.scale(1.0D / distH) : Vec3.ZERO;

        // Realistic rotorcraft speed scaling (zero steady-state drag theft so helis hit true cruise speed)
        double maxSpeed = Mth.clamp(order.maxHorizSpeed * (1.28D + 0.52D * engine.getSpeed()), 0.26D, 2.05D);
        if (order.mode == FlightMode.TAKEOFF) {
            maxSpeed = Math.min(maxSpeed, 0.24D);
        } else if (fineHover) {
            maxSpeed = Math.min(maxSpeed, 0.44D);
        } else if (order.mode == FlightMode.LANDING) {
            maxSpeed = distH > 16.0D ? Math.min(maxSpeed, 1.15D) : Mth.clamp(distH * 0.11D, 0.08D, 0.52D);
        }

        // Smooth deceleration curve into waypoints (scales with airspeed for natural approach flare)
        double brakeDist = Math.max(16.0D, maxSpeed * 18.0D);
        double wantSpeedH;
        if (dirH == Vec3.ZERO) {
            wantSpeedH = 0.0D;
        } else if (distH > brakeDist) {
            wantSpeedH = maxSpeed;
        } else {
            double brakeFrac = Mth.clamp((distH - (fineHover ? 0.5D : 0.0D)) / brakeDist, 0.0D, 1.0D);
            wantSpeedH = maxSpeed * Math.sqrt(brakeFrac);
        }
        Vec3 vCmdH = dirH.scale(wantSpeedH);

        // Damped obstacle avoidance (throttled to every 2 ticks) so whiskers never twitch or burn raycasts
        Vec3 rawAvoid;
        if (order.mode == FlightMode.FLYING || order.mode == FlightMode.HOVER) {
            long now = heli.level().getGameTime();
            if (now - order.avoidSampleTick >= 2L) {
                order.cachedAvoid = HeliTerrainScanner.obstacleAvoidance(heli, vCmdH);
                order.avoidSampleTick = now;
            }
            rawAvoid = order.cachedAvoid;
        } else {
            order.cachedAvoid = Vec3.ZERO;
            rawAvoid = Vec3.ZERO;
        }
        order.smoothAvoidX = Mth.lerp(0.20D, order.smoothAvoidX, rawAvoid.x);
        order.smoothAvoidZ = Mth.lerp(0.20D, order.smoothAvoidZ, rawAvoid.z);
        vCmdH = vCmdH.add(order.smoothAvoidX, 0.0D, order.smoothAvoidZ);
        double vCmdLen = vCmdH.length();
        if (vCmdLen > maxSpeed) {
            vCmdH = vCmdH.scale(maxSpeed / vCmdLen);
        }

        // Low-pass filtered target altitude prevents vertical bobbing over uneven trees/hills
        double rawTargetY = order.targetPos.y;
        if (order.mode == FlightMode.FLYING || order.mode == FlightMode.HOVER) {
            double floorY = HeliTerrainScanner.minSafeFloorY(heli, vCmdH);
            rawTargetY = Math.max(rawTargetY, floorY) + rawAvoid.y * 8.0D;
        } else if (order.mode == FlightMode.LANDING && distH > 5.0D) {
            // Smooth glide-slope descent into the pad without pogo-bouncing back up
            rawTargetY = Math.max(rawTargetY + 2.2D, rawTargetY + (distH - 5.0D) * 0.45D);
        }
        if (Double.isNaN(order.smoothedTargetY) || order.mode == FlightMode.LANDING) {
            order.smoothedTargetY = rawTargetY;
        } else {
            double altAlpha = rawTargetY > order.smoothedTargetY ? 0.25D : 0.10D;
            order.smoothedTargetY = Mth.lerp(altAlpha, order.smoothedTargetY, rawTargetY);
        }
        double targetY = order.smoothedTargetY;

        double maxClimb = order.mode == FlightMode.LANDING ? 0.22D : 0.44D;
        double maxDescent = switch (order.mode) {
            case LANDING -> (pos.y - targetY) > 6.0D ? 0.24D : ((pos.y - targetY) > 2.0D ? 0.14D : 0.10D);
            case RAPPEL -> 0.15D;
            default -> 0.30D;
        };
        boolean finalTouchdown = order.mode == FlightMode.LANDING && distH <= 5.5D && (pos.y - targetY) <= 2.4D;
        double vyErr = targetY - pos.y;
        double vyCmd = finalTouchdown ? -0.14D
                : (Math.abs(vyErr) < 0.25D && fineHover
                ? 0.0D
                : Mth.clamp(vyErr * 0.15D, -maxDescent, maxClimb));

        // Velocity-tracking cyclic acceleration (reaches 100% of vCmdH cleanly with flare braking)
        double dvx = vCmdH.x - vel.x;
        double dvz = vCmdH.z - vel.z;
        double dvLen = Math.hypot(dvx, dvz);
        double accelGain = fineHover ? 0.18D : (order.mode == FlightMode.LANDING ? 0.20D : 0.15D);
        double maxAccel = fineHover ? 0.055D : (order.mode == FlightMode.LANDING ? 0.052D : 0.092D);
        double stepLen = Math.min(dvLen * accelGain, maxAccel);
        double ax = dvLen > 1.0E-5D ? (dvx / dvLen) * stepLen : 0.0D;
        double az = dvLen > 1.0E-5D ? (dvz / dvLen) * stepLen : 0.0D;

        // Smooth angular-velocity-damped yaw (eases in and out of turns naturally)
        float maxYawStep = Math.max(3.8F, Math.min(8.5F, yawSpeed * 1.75F));
        float yawErr = Mth.wrapDegrees(order.desiredYaw - heli.getYRot());
        float desiredYawRate = Mth.clamp(yawErr * 0.20F, -maxYawStep, maxYawStep);
        order.yawRateDeg = Mth.lerp(0.28F, order.yawRateDeg, desiredYawRate);
        if (Math.abs(yawErr) < 0.35F && Math.abs(order.yawRateDeg) < 0.2F) {
            order.yawRateDeg = 0.0F;
        }
        float nextYaw = Mth.wrapDegrees(heli.getYRot() + order.yawRateDeg);
        heli.setYRot(nextYaw);

        double yawRad = Math.toRadians(nextYaw);
        double fx = -Math.sin(yawRad);
        double fz = Math.cos(yawRad);
        double rx = -Math.cos(yawRad);
        double rz = -Math.sin(yawRad);

        double vxNext = vel.x + ax;
        double vzNext = vel.z + az;
        double vFwd = vxNext * fx + vzNext * fz;
        double vRight = vxNext * rx + vzNext * rz;
        double aFwd = ax * fx + az * fz;
        double aRight = ax * rx + az * rz;

        // Aerodynamic rotorcraft attitude: aggressive nose-down cyclic in forward dash, nose-up flare
        // while decelerating into hover/LZ, and coordinated bank into fast turns & lateral slides.
        float tiltCap = Math.min(36.0F, Math.max(order.maxTiltDeg, 12.0F));
        float aeroPitch = Mth.clamp((float) (vFwd * 15.5D + aFwd * 185.0D), -tiltCap, tiltCap);
        float desiredPitch = order.hasPitchOverride
                ? Mth.clamp(order.desiredPitchDeg, -30.0F, 30.0F)
                : aeroPitch;
        float turnBank = -order.yawRateDeg * (float) Mth.clamp(vFwd * 1.15D, 0.0D, 1.65D) * 5.2F;
        float desiredRoll = Mth.clamp(
                turnBank + (float) (aRight * 175.0D + vRight * 10.5D),
                -tiltCap, tiltCap);

        if (heli.onGround() && vyCmd <= 0.02D) {
            desiredPitch = 0.0F;
            desiredRoll = 0.0F;
        }
        heli.setXRot(lerpAngle(heli.getXRot(), desiredPitch, 0.18F));
        float nextRoll = lerpAngle(heli.getRoll(), desiredRoll, 0.18F);
        heli.setZRot(nextRoll);
        heli.setDeltaRot(nextRoll);

        // Vertical thrust cancels baseTick gravity (-g) + tracks vyCmd cleanly; during final touchdown
        // over the pad gently reduce collective so skids settle firmly onto the block instead of floating.
        double vyDamped = vel.y * 0.84D;
        double aVertNeed = finalTouchdown
                ? g * 0.62D
                : g + Mth.clamp((vyCmd - vyDamped) * 0.46D, -g * 0.90D, g * 2.25D);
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

    public static float lerpAngle(float current, float target, float alpha) {
        float diff = Mth.wrapDegrees(target - current);
        return current + diff * alpha;
    }
}
