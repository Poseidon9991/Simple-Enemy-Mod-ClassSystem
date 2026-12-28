package com.poseidon.sem_classsystem.compat.sbw.air;

import com.atsuishio.superbwarfare.data.vehicle.subdata.EngineInfo;
import com.atsuishio.superbwarfare.entity.vehicle.base.VehicleEntity;
import com.poseidon.sem_classsystem.compat.sbw.FcpCompat;
import com.poseidon.sem_classsystem.compat.sbw.HullClassifier;
import com.poseidon.sem_classsystem.compat.sbw.UnitCrewAdapter;
import com.poseidon.sem_classsystem.config.ClassSystemConfig;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;

import javax.annotation.Nullable;
import java.lang.reflect.Method;
import java.util.List;
import java.util.Map;
import java.util.WeakHashMap;

// Server+Client aerodynamic flight controller overriding SBW's aircraftEngine & tomEngine when
// an AI pilot is flying seat 0. Parameterized from each plane's own EngineInfo.Aircraft stats
// so A-10A, Ju-87, J-16, AC-130H, A400M, Rafale, Eurofighter, F-35A, KV-16, and Tom-6 all fly
// with smooth banked turns, zero stall dives, runway/STOL takeoff & landing, and GPWS pull-ups.
public final class PlaneFlightController {

    public enum FlightMode {
        PARKED,
        TAKEOFF_ROLL,
        TAKEOFF_STOL,
        CRUISE,
        ATTACK_RUN,
        PULL_UP,
        LANDING_GLIDE,
        LANDING_FLARE
    }

    public static final class ControlOrder {
        public FlightMode mode = FlightMode.PARKED;
        public Vec3 targetPos = Vec3.ZERO;
        public float desiredYaw = 0.0F;
        public boolean hasPitchOverride = false;
        public float desiredPitchDeg = 0.0F;
        public double speedFraction = 0.85D;
        public float maxBankDeg = 55.0F;
        public boolean gearDown = false;
        public boolean airBrake = false;
        public long updatedTick = Long.MIN_VALUE;

        // Critically-damped internal state
        double smoothedTargetY = Double.NaN;
        double currentSpeed = 0.0D;
        float yawRateDeg = 0.0F;
        float rollRateDeg = 0.0F;
        PlaneTerrainScanner.GpwsAlert cachedGpws = PlaneTerrainScanner.GpwsAlert.CLEAR;
        long gpwsTick = Long.MIN_VALUE;
        long sepTick = Long.MIN_VALUE;
        float sepYawBiasDeg = 0.0F;
        double sepAltBias = 0.0D;
    }

    private static final Map<VehicleEntity, ControlOrder> ORDERS = new WeakHashMap<>();

    // Optional SBW 0.8.9.2+ reflective hooks (absent in 0.8.9 compile jar -> safe cached fallback)
    private static volatile boolean reflectInit = false;
    private static Method mGetLoiterActive;
    private static Method mSetLoiterActive;
    private static Method mGetClampPitch;
    private static Method mGetClampRoll;

    private PlaneFlightController() {}

    private static void initReflect() {
        if (reflectInit) return;
        try { mGetLoiterActive = VehicleEntity.class.getMethod("getLoiterActive"); } catch (Throwable ignored) {}
        try { mSetLoiterActive = VehicleEntity.class.getMethod("setLoiterActive", boolean.class); } catch (Throwable ignored) {}
        try { mGetClampPitch = EngineInfo.Aircraft.class.getMethod("getClampPitch"); } catch (Throwable ignored) {}
        try { mGetClampRoll = EngineInfo.Aircraft.class.getMethod("getClampRoll"); } catch (Throwable ignored) {}
        reflectInit = true;
    }

    private static void clearNativeLoiter(VehicleEntity plane) {
        initReflect();
        if (mGetLoiterActive == null || mSetLoiterActive == null) return;
        try {
            if (Boolean.TRUE.equals(mGetLoiterActive.invoke(plane))) {
                mSetLoiterActive.invoke(plane, false);
            }
        } catch (Throwable ignored) {
        }
    }

    private static float clampPitchLimit(EngineInfo.Aircraft engine, boolean heavy) {
        initReflect();
        if (mGetClampPitch != null) {
            try {
                Object v = mGetClampPitch.invoke(engine);
                if (v instanceof Number n && n.floatValue() > 5.0F) {
                    return Math.min(55.0F, n.floatValue());
                }
            } catch (Throwable ignored) {
            }
        }
        return heavy ? 34.0F : 46.0F;
    }

    private static float clampRollLimit(EngineInfo.Aircraft engine, boolean heavy) {
        initReflect();
        if (mGetClampRoll != null) {
            try {
                Object v = mGetClampRoll.invoke(engine);
                if (v instanceof Number n && n.floatValue() > 5.0F) {
                    return Math.min(82.0F, n.floatValue());
                }
            } catch (Throwable ignored) {
            }
        }
        return heavy ? 42.0F : 78.0F;
    }

    public static double cruiseSpeedBlocksPerTick(VehicleEntity plane, EngineInfo.Aircraft engine) {
        double sr = Math.max(0.45D, engine.getSpeedRate());
        if (plane.getBbWidth() < 4.5F && plane.getMaxHealth() <= 60.0F) {
            // Light prop aircraft (e.g. Tom-6)
            return Mth.clamp(1.15D + sr * 0.45D, 1.25D, 1.65D);
        }
        boolean heavy = plane.getBbWidth() > 14.0F || engine.getRollSpeed() <= 0.4F;
        if (heavy) {
            // Heavy transports / gunships (AC-130H, A400M)
            return Mth.clamp(1.45D + sr * 0.85D, 1.85D, 2.55D);
        }
        // Attack jets & supersonic fighters: realistic brisk Minecraft airspeeds (2.0..4.05 b/t)
        double raw = 1.45D + sr * 1.35D;
        return Mth.clamp(raw, 1.95D, 4.05D);
    }

    // Service ceiling keeping AI aircraft inside visual & AA engagement envelopes
    // (never climbing past world build height or disappearing into the stratosphere).
    public static double maxFlightAltitude(VehicleEntity plane) {
        double cruiseAgl = ClassSystemConfig.sbwPlaneCruiseAgl();
        double worldCap = plane.level().getMaxBuildHeight() - 24.0D;
        int surf = PlaneTerrainScanner.surfaceAtLoaded(plane.level(), plane.getBlockX(), plane.getBlockZ());
        if (surf == Integer.MIN_VALUE) {
            return worldCap;
        }
        double aglCap = surf + Math.max(140.0D, cruiseAgl + 88.0D);
        return Math.min(worldCap, aglCap);
    }

    public static void submitOrder(VehicleEntity plane, FlightMode mode, Vec3 targetPos,
                                   float desiredYaw, boolean hasPitchOverride, float desiredPitchDeg,
                                   double speedFraction, float maxBankDeg, boolean gearDown, boolean airBrake) {
        synchronized (ORDERS) {
            ControlOrder o = ORDERS.computeIfAbsent(plane, k -> new ControlOrder());
            o.mode = mode;
            o.targetPos = targetPos;
            o.desiredYaw = desiredYaw;
            o.hasPitchOverride = hasPitchOverride;
            o.desiredPitchDeg = desiredPitchDeg;
            o.speedFraction = speedFraction;
            o.maxBankDeg = maxBankDeg;
            o.gearDown = gearDown;
            o.airBrake = airBrake;
            o.updatedTick = plane.level().getGameTime();
        }
    }

    public static void release(VehicleEntity plane) {
        synchronized (ORDERS) {
            ORDERS.remove(plane);
        }
    }

    public static void clearAll() {
        synchronized (ORDERS) {
            ORDERS.clear();
        }
    }

    @Nullable
    private static ControlOrder activeOrder(VehicleEntity plane) {
        Mob pilot = plane.getFirstPassenger() instanceof Mob m ? m : UcavSupport.getAiOperator(plane);
        if (pilot == null || !pilot.isAlive() || !UnitCrewAdapter.canFlyAirplanes(pilot)) {
            release(plane);
            return null;
        }
        if (plane.isWreck() || (plane.getMaxHealth() > 0.0F && plane.getHealth() <= 0.10F * plane.getMaxHealth())) {
            // Hand back to native SBW crash physics below 10% hull HP
            return null;
        }
        ControlOrder o;
        synchronized (ORDERS) {
            o = ORDERS.get(plane);
        }
        if (o == null) return null;
        if (plane.level().getGameTime() - o.updatedTick > 25L) {
            release(plane);
            return null;
        }
        return o;
    }

    // Client tick: smooth server yaw/pitch tracking, 1:1 synced bank roll via DELTA_ROT,
    // animated propellers & landing gear, and client gravity cancellation so handleClientSync
    // alone drives smooth visual flight without ground slams or jitter.
    public static boolean tickClient(VehicleEntity plane, EngineInfo.Aircraft engine) {
        boolean aiManned = plane.getFirstPassenger() instanceof Mob m
                && m.isAlive()
                && UnitCrewAdapter.canFlyAirplanes(m);
        boolean aiUcav = !aiManned && UcavSupport.isAiControlledClient(plane);
        if ((!aiManned && !aiUcav)
                || plane.isWreck()
                || (plane.getMaxHealth() > 0.0F && plane.getHealth() <= 0.10F * plane.getMaxHealth())) {
            return false;
        }
        plane.setYRot(HeliFlightController.lerpAngle(plane.getYRot(), plane.getServerYaw(), 0.36F));
        plane.setXRot(HeliFlightController.lerpAngle(plane.getXRot(), plane.getServerPitch(), 0.36F));

        // Server writes exact desired visual bank roll into synced DELTA_ROT
        float targetRoll = Mth.clamp(plane.getDeltaRot(), -85.0F, 85.0F);
        plane.setZRot(HeliFlightController.lerpAngle(plane.getRoll(), targetRoll, 0.30F));

        // Propeller & landing gear visuals
        float pow = Math.max(0.0F, plane.getPower());
        plane.setPropellerRot(plane.getPropellerRot() + 30.0F * pow);
        if (engine.getHasGear()) {
            plane.setGearRot(plane.getSynchedGearRot() * engine.getGearRotateAngle());
        }

        // Cancel VehicleEntity.baseTick()'s unconditional -gravity + move(SELF, deltaMovement)
        double g = plane.computed().getGravity();
        plane.setDeltaMovement(0.0D, g, 0.0D);
        return true;
    }

    // Server tick invoked inside MixinPlaneEngine before baseTick subtracts gravity and calls move().
    public static boolean tickServer(VehicleEntity plane, EngineInfo.Aircraft engine) {
        ControlOrder order = activeOrder(plane);
        if (order == null) return false;

        clearNativeLoiter(plane);
        plane.setLeftInputDown(false);
        plane.setRightInputDown(false);
        plane.setForwardInputDown(false);
        plane.setBackInputDown(false);
        plane.setUpInputDown(false);
        plane.setDownInputDown(order.airBrake);

        boolean heavy = plane.getBbWidth() > 14.0F || engine.getRollSpeed() <= 0.4F;
        double g = Math.max(0.02D, plane.computed().getGravity());
        double vCruise = cruiseSpeedBlocksPerTick(plane, engine);
        int maxEnergy = plane.getMaxEnergy();
        int energyCost = (int) engine.getEnergyCostRate();
        boolean hasFuel = maxEnergy <= 0 || plane.getEnergy() > Math.max(0, energyCost);

        // Animate landing gear smoothly (0.0 = down, 1.0 = retracted)
        updateLandingGear(plane, engine, !order.gearDown);

        // 1. PARKED: shut down engines on tarmac/runway and hold still
        if (order.mode == FlightMode.PARKED) {
            order.smoothedTargetY = Double.NaN;
            order.yawRateDeg = 0.0F;
            order.currentSpeed = 0.0D;
            order.sepYawBiasDeg = 0.0F;
            order.sepAltBias = 0.0D;
            float nextPow = Math.max(0.0F, plane.getPower() - 0.015F);
            plane.setPower(nextPow);
            plane.setPropellerRot(plane.getPropellerRot() + 30.0F * nextPow);
            if (nextPow < 0.005F) {
                plane.setEngineStart(false);
                plane.setEngineStartOver(false);
            }
            plane.setXRot(HeliFlightController.lerpAngle(plane.getXRot(), 0.0F, 0.25F));
            plane.setZRot(HeliFlightController.lerpAngle(plane.getRoll(), 0.0F, 0.25F));
            plane.setDeltaRot(0.0F);
            Vec3 dm = plane.getDeltaMovement();
            plane.setDeltaMovement(dm.x * 0.65D, Math.min(0.0D, dm.y), dm.z * 0.65D);
            return true;
        }

        // 2. Fuel exhaustion: gentle power-off glide instead of nosedive
        if (!hasFuel) {
            plane.setEngineStart(false);
            plane.setEngineStartOver(false);
            updateLandingGear(plane, engine, false);
            float nextPow = Math.max(0.0F, plane.getPower() * 0.94F);
            plane.setPower(nextPow);
            plane.setXRot(HeliFlightController.lerpAngle(plane.getXRot(), 5.0F, 0.10F));
            plane.setZRot(HeliFlightController.lerpAngle(plane.getRoll(), 0.0F, 0.14F));
            plane.setDeltaRot(0.0F);
            double rad = Math.toRadians(plane.getYRot());
            double glideSpeed = Math.max(0.25D, plane.getDeltaMovement().horizontalDistance() * 0.97D);
            double vy = plane.onGround() ? 0.0D : (-0.11D + g);
            plane.setDeltaMovement(-Math.sin(rad) * glideSpeed, vy, Math.cos(rad) * glideSpeed);
            return true;
        }

        // 3. Engine start & FCP spool-up
        if (FcpCompat.engineBlocked(plane)) {
            FcpCompat.holdEngineStart(plane);
        }
        if (!plane.getEngineStart()) {
            plane.setEngineStart(true);
            try {
                if (engine.getEngineStartSound() != null) {
                    plane.level().playSound(null, plane, engine.getEngineStartSound(), plane.getSoundSource(), 2.8F, 1.0F);
                }
            } catch (Throwable ignored) {
            }
        }
        if (!plane.getEngineStartOver()) {
            float sp = Math.min(0.45F, plane.getPower() + 0.025F);
            plane.setPower(sp);
            plane.setPropellerRot(plane.getPropellerRot() + 30.0F * sp);
            if (sp >= 0.40F) {
                plane.setEngineStartOver(true);
            }
            plane.consumeEnergy((int) (energyCost * sp));
            if (plane.onGround()) {
                Vec3 dm = plane.getDeltaMovement();
                plane.setDeltaMovement(dm.x * 0.85D, Math.min(0.0D, dm.y), dm.z * 0.85D);
                return true;
            }
        }

        // 4. Takeoff modes (Runway roll vs tight-terrain STOL assisted climb)
        if (order.mode == FlightMode.TAKEOFF_ROLL || order.mode == FlightMode.TAKEOFF_STOL) {
            tickTakeoff(plane, engine, order, vCruise, g, energyCost, order.mode == FlightMode.TAKEOFF_STOL);
            return true;
        }

        // 5. Landing glide & flare
        if (order.mode == FlightMode.LANDING_GLIDE || order.mode == FlightMode.LANDING_FLARE) {
            tickLanding(plane, engine, order, vCruise, g, energyCost, heavy);
            return true;
        }

        // 6. Airborne flight: CRUISE, ATTACK_RUN, PULL_UP
        long now = plane.level().getGameTime();
        double curHoriz = plane.getDeltaMovement().horizontalDistance();
        if (order.currentSpeed < 0.45D) {
            order.currentSpeed = Math.max(vCruise * 0.72D, curHoriz);
        }

        // GPWS check every 2 ticks (skip only when explicitly pulling up already)
        double minClear = heavy ? 30.0D : (order.mode == FlightMode.ATTACK_RUN ? 18.0D : 22.0D);
        if (now - order.gpwsTick >= 2L) {
            order.cachedGpws = PlaneTerrainScanner.probeGpws(plane, order.currentSpeed, minClear);
            order.gpwsTick = now;
        }
        boolean terrainGpws = order.cachedGpws.pullUp();
        boolean gpwsPullUp = terrainGpws || order.mode == FlightMode.PULL_UP;
        double maxAltY = maxFlightAltitude(plane);

        // Mid-air collision avoidance every 2 ticks: smooth lateral & deterministic vertical separation
        if (now - order.sepTick >= 2L) {
            order.sepTick = now;
            AABB scan = plane.getBoundingBox().inflate(32.0D, 18.0D, 32.0D);
            List<VehicleEntity> nearby = plane.level().getEntitiesOfClass(
                    VehicleEntity.class, scan,
                    other -> other != plane && other.isAlive() && !other.isWreck()
                            && !other.onGround() && HullClassifier.isAirplaneHull(other));
            VehicleEntity closest = null;
            double closestHorizSq = 24.0D * 24.0D;
            for (VehicleEntity other : nearby) {
                double dyOther = Math.abs(other.getY() - plane.getY());
                if (dyOther > 14.0D) continue;
                double dxOther = plane.getX() - other.getX();
                double dzOther = plane.getZ() - other.getZ();
                double hSq = dxOther * dxOther + dzOther * dzOther;
                if (hSq <= closestHorizSq) {
                    closestHorizSq = hSq;
                    closest = other;
                }
            }
            if (closest != null) {
                double dxAway = plane.getX() - closest.getX();
                double dzAway = plane.getZ() - closest.getZ();
                double horizDist = Math.sqrt(closestHorizSq);
                double urgency = Mth.clamp((24.0D - horizDist) / 24.0D, 0.25D, 1.0D);
                float awayYaw = horizDist > 0.25D
                        ? (float) (Mth.atan2(-dxAway, dzAway) * (180.0D / Math.PI))
                        : Mth.wrapDegrees(plane.getYRot() + (plane.getId() > closest.getId() ? 45.0F : -45.0F));
                float diff = Mth.wrapDegrees(awayYaw - order.desiredYaw);
                if (Math.abs(diff) > 155.0F) {
                    diff = plane.getId() > closest.getId() ? 65.0F : -65.0F;
                }
                float targetYawBias = Mth.clamp(diff, -55.0F, 55.0F) * (float) urgency;
                double targetAltBias = plane.getId() > closest.getId() ? 12.0D : -10.0D;
                order.sepYawBiasDeg = Mth.lerp(0.45F, order.sepYawBiasDeg, targetYawBias);
                order.sepAltBias = Mth.lerp(0.45D, order.sepAltBias, targetAltBias);
            } else {
                order.sepYawBiasDeg *= 0.60F;
                if (Math.abs(order.sepYawBiasDeg) < 0.4F) order.sepYawBiasDeg = 0.0F;
                order.sepAltBias *= 0.60D;
                if (Math.abs(order.sepAltBias) < 0.2D) order.sepAltBias = 0.0D;
            }
        }

        // Bank-to-turn aerodynamics: roll into the turn first, then carve yaw proportionally to bank angle
        // with smooth rudder assist for fine nose alignment (<12 deg).
        float wantYaw = order.desiredYaw;
        if (order.cachedGpws.pullUp() && order.cachedGpws.breakTurnSign() != 0.0F) {
            wantYaw = Mth.wrapDegrees(plane.getYRot() + order.cachedGpws.breakTurnSign() * 62.0F);
        } else if (Math.abs(order.sepYawBiasDeg) > 0.1F) {
            wantYaw = Mth.wrapDegrees(wantYaw + order.sepYawBiasDeg);
        }
        float yawErr = Mth.wrapDegrees(wantYaw - plane.getYRot());
        float maxBank = Math.min(order.maxBankDeg, clampRollLimit(engine, heavy));
        boolean levelPull = gpwsPullUp && order.cachedGpws.breakTurnSign() == 0.0F && Math.abs(yawErr) < 14.0F;
        float rollGain = heavy ? 1.05F : 1.65F;
        float desiredRoll = levelPull
                ? 0.0F
                : Mth.clamp(-yawErr * rollGain, -maxBank, maxBank);
        if (Math.abs(yawErr) < 1.5F) {
            desiredRoll = 0.0F;
        }
        float maxRollStep = Mth.clamp(engine.getRollSpeed() * (heavy ? 3.8F : 9.2F), 3.2F, 13.5F);
        float rollErr = Mth.wrapDegrees(desiredRoll - plane.getRoll());
        float desiredRollRate = Mth.clamp(rollErr * 0.28F, -maxRollStep, maxRollStep);
        order.rollRateDeg = Mth.lerp(0.32F, order.rollRateDeg, desiredRollRate);
        float nextRoll = Mth.clamp(plane.getRoll() + order.rollRateDeg, -82.0F, 82.0F);
        plane.setZRot(nextRoll);
        plane.setDeltaRot(nextRoll);

        // Turn authority builds naturally from bank angle (sin(roll)) + small-angle rudder trim
        float maxYawStep = Mth.clamp(engine.getYawSpeed() * (heavy ? 2.1F : 4.8F), 1.8F, 7.2F);
        if (order.maxBankDeg >= 65.0F && !heavy) {
            // High-G dogfight / missile-evasion turn authority
            maxYawStep = Math.min(8.4F, maxYawStep * 1.24F);
        }
        double bankFrac = Math.min(1.0D, Math.abs(Math.sin(Math.toRadians(nextRoll))) / Math.max(0.35D, Math.sin(Math.toRadians(Math.max(25.0F, maxBank)))));
        double turnAuthority = Math.abs(yawErr) <= 12.0F
                ? 1.0D
                : Mth.lerp(bankFrac, 0.34D, 1.0D);
        float effectiveMaxYaw = (float) (maxYawStep * turnAuthority);
        float desiredYawRate = Mth.clamp(yawErr * 0.20F, -effectiveMaxYaw, effectiveMaxYaw);
        order.yawRateDeg = Mth.lerp(0.28F, order.yawRateDeg, desiredYawRate);
        if (Math.abs(yawErr) < 0.22F && Math.abs(order.yawRateDeg) < 0.12F) {
            order.yawRateDeg = 0.0F;
        }
        float nextYaw = Mth.wrapDegrees(plane.getYRot() + order.yawRateDeg);
        plane.setYRot(nextYaw);

        // Pitch control: terrain GPWS > explicit maneuver pitch > PULL_UP default climb > smooth altitude hold,
        // with a hard service-ceiling cap so dogfighting aircraft never ratchet into outer space.
        float maxPitch = clampPitchLimit(engine, heavy);
        double effectiveSepAlt = (plane.getY() >= maxAltY - 14.0D && order.sepAltBias > 0.0D)
                ? 0.0D : order.sepAltBias;
        float desiredPitch;
        if (terrainGpws) {
            desiredPitch = -Math.min(maxPitch, heavy ? 22.0F : 32.0F);
            order.currentSpeed = Math.max(order.currentSpeed, vCruise * 0.96D);
        } else if (order.hasPitchOverride) {
            float sepPitch = 0.0F;
            if (Math.abs(effectiveSepAlt) > 0.5D) {
                boolean safeToDescend = plane.getY() + effectiveSepAlt >= order.cachedGpws.safeFloorY();
                if (effectiveSepAlt > 0.0D || safeToDescend) {
                    sepPitch = Mth.clamp((float) (-effectiveSepAlt * 0.85D), -14.0F, 12.0F);
                }
            }
            desiredPitch = Mth.clamp(order.desiredPitchDeg + sepPitch, -maxPitch, maxPitch);
        } else if (order.mode == FlightMode.PULL_UP) {
            desiredPitch = -Math.min(maxPitch, heavy ? 22.0F : 30.0F);
            order.currentSpeed = Math.max(order.currentSpeed, vCruise * 0.96D);
        } else {
            double clampedTargetY = Math.min(order.targetPos.y + effectiveSepAlt, maxAltY);
            double rawY = Math.max(clampedTargetY, order.cachedGpws.safeFloorY());
            if (Double.isNaN(order.smoothedTargetY)) {
                order.smoothedTargetY = rawY;
            } else {
                double alpha = rawY > order.smoothedTargetY ? 0.26D : 0.14D;
                order.smoothedTargetY = Mth.lerp(alpha, order.smoothedTargetY, rawY);
            }
            double altErr = order.smoothedTargetY - plane.getY();
            // Negative pitch = nose UP in Minecraft
            desiredPitch = Mth.clamp((float) (-altErr * 1.15D), -Math.min(maxPitch, 28.0F), Math.min(maxPitch, 24.0F));
        }
        if (!terrainGpws) {
            double ceilingOvershoot = plane.getY() - maxAltY;
            if (ceilingOvershoot > 0.0D) {
                float pushDown = Mth.clamp((float) (4.0D + ceilingOvershoot * 0.75D), 4.0F, 22.0F);
                if (desiredPitch < pushDown) {
                    desiredPitch = pushDown;
                }
            } else if (ceilingOvershoot > -14.0D) {
                float minClimbPitch = (float) Mth.lerp((ceilingOvershoot + 14.0D) / 14.0D, -maxPitch, 0.0F);
                if (desiredPitch < minClimbPitch) {
                    desiredPitch = minClimbPitch;
                }
            }
        }
        float nextPitch = HeliFlightController.lerpAngle(plane.getXRot(), desiredPitch, gpwsPullUp ? 0.28F : 0.20F);
        plane.setXRot(nextPitch);

        // Energy-coupled airspeed: dives gain energy, climbs & high-G turns bleed slight energy while throttle spools up
        double pitchRad = Math.toRadians(nextPitch);
        double energyBias = Math.sin(pitchRad) * (heavy ? 0.18D : 0.32D);
        double turnDrag = Math.abs(Math.sin(Math.toRadians(nextRoll))) * (heavy ? 0.06D : 0.09D);
        double brakePenalty = order.airBrake ? 0.22D : 0.0D;
        double targetSpeed = Mth.clamp(
                vCruise * (order.speedFraction + energyBias - turnDrag - brakePenalty),
                vCruise * 0.52D,
                Math.min(4.95D, vCruise * 1.48D));
        order.currentSpeed = Mth.lerp(0.14D, order.currentSpeed, targetSpeed);

        // Crisp nose-aligned velocity vector (prevents sideways skidding during fast banked turns)
        double yawRad = Math.toRadians(nextYaw);
        double cosP = Math.cos(pitchRad);
        double vxCmd = -Math.sin(yawRad) * cosP * order.currentSpeed;
        double vyCmd = -Math.sin(pitchRad) * order.currentSpeed;
        double vzCmd = Math.cos(yawRad) * cosP * order.currentSpeed;

        Vec3 prev = plane.getDeltaMovement();
        double vx = Mth.lerp(0.62D, prev.x, vxCmd);
        double vz = Mth.lerp(0.62D, prev.z, vzCmd);
        double vy = Mth.lerp(0.52D, prev.y, vyCmd) + g;
        plane.setDeltaMovement(vx, vy, vz);

        float targetPower = Mth.clamp((float) (order.currentSpeed / Math.max(0.5D, vCruise)) * 0.88F
                + (Math.abs(nextRoll) > 45.0F ? 0.15F : 0.0F), 0.45F, 1.0F);
        if (gpwsPullUp || order.speedFraction >= 1.25D) targetPower = 1.0F;
        plane.setPower(Mth.lerp(0.22F, plane.getPower(), targetPower));
        plane.setPropellerRot(plane.getPropellerRot() + 30.0F * plane.getPower());
        plane.consumeEnergy((int) (energyCost * Math.abs(plane.getPower())));
        return true;
    }

    private static void tickTakeoff(VehicleEntity plane, EngineInfo.Aircraft engine, ControlOrder order,
                                    double vCruise, double g, int energyCost, boolean stol) {
        float yawErr = Mth.wrapDegrees(order.desiredYaw - plane.getYRot());
        float nextYaw = Mth.wrapDegrees(plane.getYRot() + Mth.clamp(yawErr * 0.20F, -4.0F, 4.0F));
        plane.setYRot(nextYaw);
        plane.setZRot(HeliFlightController.lerpAngle(plane.getRoll(), 0.0F, 0.24F));
        plane.setDeltaRot(0.0F);

        double yawRad = Math.toRadians(nextYaw);
        double fx = -Math.sin(yawRad);
        double fz = Math.cos(yawRad);

        float nextPow = Math.min(1.0F, plane.getPower() + 0.045F);
        plane.setPower(nextPow);
        plane.setPropellerRot(plane.getPropellerRot() + 30.0F * nextPow);

        if (stol) {
            // Tight-terrain assisted STOL climb: lift cleanly over trees/buildings without clipping wings
            order.currentSpeed = Mth.lerp(0.14D, order.currentSpeed, Math.min(1.10D, vCruise * 0.54D));
            float nextPitch = HeliFlightController.lerpAngle(plane.getXRot(), -20.0F, 0.18F);
            plane.setXRot(nextPitch);
            double climbVy = 0.42D + g;
            plane.setDeltaMovement(fx * order.currentSpeed, climbVy, fz * order.currentSpeed);
        } else {
            // Smooth brisk runway acceleration roll -> rotate cleanly at 56% cruise speed
            double rotateSpeed = vCruise * 0.56D;
            order.currentSpeed = Math.min(vCruise * 0.94D, order.currentSpeed + Math.max(0.055D, vCruise * 0.028D));
            boolean rotating = order.currentSpeed >= rotateSpeed || !plane.onGround();
            float targetPitch = rotating ? -14.0F : 0.0F;
            float nextPitch = HeliFlightController.lerpAngle(plane.getXRot(), targetPitch, 0.16F);
            plane.setXRot(nextPitch);
            double vy = rotating ? (Math.max(0.30D, -Math.sin(Math.toRadians(nextPitch)) * order.currentSpeed) + g)
                    : Math.min(0.0D, plane.getDeltaMovement().y);
            plane.setDeltaMovement(fx * order.currentSpeed, vy, fz * order.currentSpeed);
        }
        plane.consumeEnergy((int) (energyCost * nextPow));
    }

    private static void tickLanding(VehicleEntity plane, EngineInfo.Aircraft engine, ControlOrder order,
                                    double vCruise, double g, int energyCost, boolean heavy) {
        boolean flare = order.mode == FlightMode.LANDING_FLARE;
        float yawErr = Mth.wrapDegrees(order.desiredYaw - plane.getYRot());
        float maxYaw = flare ? 2.5F : 3.2F;
        order.yawRateDeg = Mth.lerp(0.20F, order.yawRateDeg, Mth.clamp(yawErr * 0.15F, -maxYaw, maxYaw));
        float nextYaw = Mth.wrapDegrees(plane.getYRot() + order.yawRateDeg);
        plane.setYRot(nextYaw);

        float maxBank = flare ? 8.0F : (heavy ? 24.0F : 32.0F);
        float nextRoll = HeliFlightController.lerpAngle(plane.getRoll(),
                Mth.clamp(-order.yawRateDeg * 9.0F, -maxBank, maxBank), 0.18F);
        plane.setZRot(nextRoll);
        plane.setDeltaRot(nextRoll);

        Vec3 pos = plane.position();
        double dx = order.targetPos.x - pos.x;
        double dz = order.targetPos.z - pos.z;
        double distH = Math.hypot(dx, dz);

        double targetSpeed = flare
                ? Mth.clamp(distH * 0.045D, 0.10D, 0.34D)
                : Mth.clamp(vCruise * order.speedFraction, 0.34D, vCruise * 0.72D);
        order.currentSpeed = Mth.lerp(0.12D, order.currentSpeed, targetSpeed);

        // Gentle descent capped strictly below SBW crash threshold (lastTickSpeed > 0.4)
        double dy = order.targetPos.y - pos.y;
        double maxSink = flare ? 0.11D : 0.18D;
        double vyCmd = Mth.clamp(dy * 0.10D, -maxSink, 0.18D);
        float targetPitch = plane.onGround() ? 0.0F : (flare ? -5.0F : Mth.clamp((float) (-vyCmd * 26.0D), -8.0F, 12.0F));
        plane.setXRot(HeliFlightController.lerpAngle(plane.getXRot(), targetPitch, 0.16F));

        double vx;
        double vz;
        if (distH > 0.6D) {
            double ux = dx / distH;
            double uz = dz / distH;
            vx = ux * order.currentSpeed;
            vz = uz * order.currentSpeed;
        } else {
            vx = 0.0D;
            vz = 0.0D;
        }
        double vy = plane.onGround() && dy <= 0.15D ? Math.min(0.0D, plane.getDeltaMovement().y) : (vyCmd + g);
        plane.setDeltaMovement(vx, vy, vz);

        float pow = flare ? 0.22F : 0.42F;
        plane.setPower(Mth.lerp(0.16F, plane.getPower(), pow));
        plane.setPropellerRot(plane.getPropellerRot() + 30.0F * plane.getPower());
        plane.consumeEnergy((int) (energyCost * pow));
    }

    private static void updateLandingGear(VehicleEntity plane, EngineInfo.Aircraft engine, boolean retract) {
        if (!engine.getHasGear()) return;
        if (plane.getGearUp() != retract) {
            plane.setGearUp(retract);
        }
        float cur = plane.getSynchedGearRot();
        float next = retract ? Math.min(1.0F, cur + 0.05F) : Math.max(0.0F, cur - 0.05F);
        if (next != cur) {
            plane.setSynchedGearRot(next);
        }
        plane.setGearRot(next * engine.getGearRotateAngle());
    }
}
