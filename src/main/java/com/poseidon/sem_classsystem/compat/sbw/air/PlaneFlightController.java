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
        COBRA,
        LANDING_GLIDE,
        LANDING_FLARE,
        LANDING_ROLLOUT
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
        int takeoffClearDistance = 80;
        boolean takeoffAirborne = false;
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
        double aglCap = surf + Math.max(195.0D, cruiseAgl + 108.0D);
        return Math.min(worldCap, aglCap);
    }

    // Realistic speed-coupled, bank-limited aerodynamic turn rate (deg/tick).
    // Fast supersonic jets carve wide sweeping arcs; bleeding down toward corner speed
    // and banking steeply unlocks tighter combat turns (never instant arcade 180s).
    public static float computeTurnRateLimitDeg(float engineYawSpeed, boolean heavy, boolean highG,
                                                double speedRatio, double bankFrac, boolean fineAlignment) {
        float baseMax = Mth.clamp(engineYawSpeed * (heavy ? 1.55F : 2.95F), 1.30F, heavy ? 2.55F : 4.35F);
        double clampedSpeed = Mth.clamp(speedRatio, 0.55D, 1.55D);
        double speedScale = Mth.clamp(1.06D / (0.60D + 0.54D * clampedSpeed), 0.45D, 1.06D);
        double highGBonus = (highG && !heavy) ? 1.15D : 1.0D;
        double auth = fineAlignment ? 1.0D : Mth.lerp(Mth.clamp(bankFrac, 0.0D, 1.0D), 0.14D, 1.0D);
        return (float) (baseMax * speedScale * highGBonus * auth);
    }

    public record TakeoffProfile(double rotateSpeed, double accelPerTick, float rotatePitchDeg, float climbLerp) {}

    public record LandingProfile(double approachSpeed, double touchdownSpeed, double rolloutDecel, float flarePitchDeg) {}

    // Realistic fixed-wing landing profile: aircraft maintain true flying airspeed all the way through
    // final approach and nose-up flare, touch main wheels down moving forward, then brake on the ground.
    public static LandingProfile computeLandingProfile(double vCruise, boolean heavy, boolean lightProp) {
        if (lightProp) {
            double app = Mth.clamp(vCruise * 0.44D, 0.50D, 0.78D);
            double td = Mth.clamp(vCruise * 0.34D, 0.38D, 0.58D);
            return new LandingProfile(app, td, 0.026D, -6.5F);
        }
        if (heavy) {
            double app = Mth.clamp(vCruise * 0.42D, 0.74D, 1.12D);
            double td = Mth.clamp(vCruise * 0.32D, 0.54D, 0.84D);
            return new LandingProfile(app, td, 0.024D, -5.5F);
        }
        double app = Mth.clamp(vCruise * 0.40D, 0.82D, 1.32D);
        double td = Mth.clamp(vCruise * 0.31D, 0.60D, 0.98D);
        return new LandingProfile(app, td, 0.032D, -7.5F);
    }

    // Realistic runway takeoff profile parameterized by aircraft class and available clear strip length.
    // On open runways (>=76m clear), jets accelerate smoothly for ~55-75 blocks (~2.7-3.4s) before smooth
    // nose-up rotation; shorter strips compress rotation speed & boost thrust so aircraft clear obstacles.
    public static TakeoffProfile computeTakeoffProfile(double vCruise, boolean heavy, boolean lightProp, int clearDistance) {
        double fieldScale = Mth.clamp((clearDistance - 20.0D) / 56.0D, 0.0D, 1.0D);
        if (lightProp) {
            double rotateFrac = Mth.lerp(fieldScale, 0.48D, 0.58D);
            double accel = Mth.clamp(vCruise * Mth.lerp(fieldScale, 0.028D, 0.018D), 0.022D, 0.036D);
            return new TakeoffProfile(vCruise * rotateFrac, accel, -14.0F, 0.11F);
        }
        if (heavy) {
            double rotateFrac = Mth.lerp(fieldScale, 0.50D, 0.66D);
            double accel = Mth.clamp(vCruise * Mth.lerp(fieldScale, 0.022D, 0.0105D), 0.020D, 0.042D);
            return new TakeoffProfile(vCruise * rotateFrac, accel, -10.5F, 0.08F);
        }
        double rotateFrac = Mth.lerp(fieldScale, 0.50D, 0.68D);
        double accel = Mth.clamp(vCruise * Mth.lerp(fieldScale, 0.024D, 0.0125D), 0.024D, 0.068D);
        return new TakeoffProfile(vCruise * rotateFrac, accel, -13.0F, 0.095F);
    }

    public static void submitTakeoffOrder(VehicleEntity plane, FlightMode mode, Vec3 targetPos,
                                          float desiredYaw, double speedFraction, float maxBankDeg,
                                          boolean gearDown, int clearDistance) {
        submitOrder(plane, mode, targetPos, desiredYaw, false, 0.0F, speedFraction, maxBankDeg, gearDown, false);
        synchronized (ORDERS) {
            ControlOrder o = ORDERS.get(plane);
            if (o != null) {
                o.takeoffClearDistance = Math.max(0, clearDistance);
            }
        }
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
        float pitchAlpha = Math.abs(plane.getServerPitch()) > 45.0F ? 0.44F : 0.36F;
        plane.setYRot(HeliFlightController.lerpAngle(plane.getYRot(), plane.getServerYaw(), 0.36F));
        plane.setXRot(HeliFlightController.lerpAngle(plane.getXRot(), plane.getServerPitch(), pitchAlpha));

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
        boolean hasEnergy = plane.hasEnergyStorage();
        int maxEnergy = hasEnergy ? plane.getMaxEnergy() : 0;
        int energyCost = (int) engine.getEnergyCostRate();
        boolean hasFuel = !hasEnergy || maxEnergy <= 0 || plane.getEnergy() > Math.max(0, energyCost);

        // Animate landing gear smoothly (0.0 = down, 1.0 = retracted)
        updateLandingGear(plane, engine, !order.gearDown);

        // 1. PARKED: shut down engines on tarmac/runway and hold still
        if (order.mode == FlightMode.PARKED) {
            order.smoothedTargetY = Double.NaN;
            order.yawRateDeg = 0.0F;
            order.currentSpeed = 0.0D;
            order.takeoffAirborne = false;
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

        // 2. Fuel exhaustion: dead stop on ground (zero fuel cannot taxi or launch!),
        //    gentle power-off glide if airborne so pilots don't nosedive into the dirt.
        if (!hasFuel) {
            plane.setEngineStart(false);
            plane.setEngineStartOver(false);
            updateLandingGear(plane, engine, false);
            float nextPow = Math.max(0.0F, plane.getPower() * (plane.onGround() ? 0.80F : 0.94F));
            if (nextPow < 0.005F) nextPow = 0.0F;
            plane.setPower(nextPow);
            plane.setZRot(HeliFlightController.lerpAngle(plane.getRoll(), 0.0F, 0.18F));
            plane.setDeltaRot(0.0F);
            if (plane.onGround()) {
                order.currentSpeed = 0.0D;
                order.yawRateDeg = 0.0F;
                plane.setXRot(HeliFlightController.lerpAngle(plane.getXRot(), 0.0F, 0.25F));
                Vec3 dm = plane.getDeltaMovement();
                plane.setDeltaMovement(dm.x * 0.50D, Math.min(0.0D, dm.y), dm.z * 0.50D);
                return true;
            }
            plane.setXRot(HeliFlightController.lerpAngle(plane.getXRot(), 5.0F, 0.10F));
            double rad = Math.toRadians(plane.getYRot());
            double glideSpeed = Math.max(0.25D, plane.getDeltaMovement().horizontalDistance() * 0.97D);
            plane.setDeltaMovement(-Math.sin(rad) * glideSpeed, -0.11D + g, Math.cos(rad) * glideSpeed);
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
            float sp = Math.min(0.45F, plane.getPower() + 0.018F);
            plane.setPower(sp);
            plane.setPropellerRot(plane.getPropellerRot() + 30.0F * sp);
            if (sp >= 0.40F) {
                plane.setEngineStartOver(true);
            }
            plane.consumeEnergy((int) (energyCost * sp));
            if (plane.onGround()) {
                order.currentSpeed = 0.0D;
                order.takeoffAirborne = false;
                Vec3 dm = plane.getDeltaMovement();
                plane.setDeltaMovement(dm.x * 0.85D, Math.min(0.0D, dm.y), dm.z * 0.85D);
                return true;
            }
        }

        // 4. Takeoff modes (Runway roll vs tight-terrain STOL assisted climb)
        if (order.mode == FlightMode.TAKEOFF_ROLL || order.mode == FlightMode.TAKEOFF_STOL) {
            boolean lightProp = plane.getBbWidth() < 4.5F && plane.getMaxHealth() <= 60.0F;
            tickTakeoff(plane, engine, order, vCruise, g, energyCost,
                    order.mode == FlightMode.TAKEOFF_STOL, heavy, lightProp);
            return true;
        }
        order.takeoffAirborne = false;

        // 5. Landing glide, nose-up flare & forward ground rollout braking
        if (order.mode == FlightMode.LANDING_GLIDE
                || order.mode == FlightMode.LANDING_FLARE
                || order.mode == FlightMode.LANDING_ROLLOUT) {
            boolean lightProp = plane.getBbWidth() < 4.5F && plane.getMaxHealth() <= 60.0F;
            tickLanding(plane, engine, order, vCruise, g, energyCost, heavy, lightProp);
            return true;
        }

        // 5B. Pugachev's Cobra super-maneuverable missile evasion (high-AoA vertical airbrake + rapid break)
        if (order.mode == FlightMode.COBRA) {
            tickCobra(plane, engine, order, vCruise, g, energyCost);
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
        float maxRollStep = Mth.clamp(engine.getRollSpeed() * (heavy ? 3.2F : 6.8F), 2.8F, 10.5F);
        float rollErr = Mth.wrapDegrees(desiredRoll - plane.getRoll());
        float desiredRollRate = Mth.clamp(rollErr * 0.24F, -maxRollStep, maxRollStep);
        order.rollRateDeg = Mth.lerp(0.28F, order.rollRateDeg, desiredRollRate);
        float nextRoll = Mth.clamp(plane.getRoll() + order.rollRateDeg, -82.0F, 82.0F);
        plane.setZRot(nextRoll);
        plane.setDeltaRot(nextRoll);

        // Speed-coupled, bank-dependent G-limited turn rate: fast jets carve realistic wide arcs
        // and must bank into the turn (and bleed toward corner speed) before pulling hard yaw.
        double speedRatio = order.currentSpeed / Math.max(0.5D, vCruise);
        double bankFrac = Math.min(1.0D, Math.abs(Math.sin(Math.toRadians(nextRoll)))
                / Math.max(0.35D, Math.sin(Math.toRadians(Math.max(25.0F, maxBank)))));
        float effectiveMaxYaw = computeTurnRateLimitDeg(
                engine.getYawSpeed(), heavy, order.maxBankDeg >= 65.0F,
                speedRatio, bankFrac, Math.abs(yawErr) <= 10.0F);
        float desiredYawRate = Mth.clamp(yawErr * 0.14F, -effectiveMaxYaw, effectiveMaxYaw);
        order.yawRateDeg = Mth.lerp(0.22F, order.yawRateDeg, desiredYawRate);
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

    // Pugachev's Cobra super-maneuverability physics:
    // Stage 1 (airBrake=true, desiredPitch <= -40): violent nose-up to -78..-84 deg high-AoA airbrake
    // while momentum slides forward-upward slowly, causing pursuing missiles to overshoot into flares.
    // Stage 2/3 (nose-drop recovery & afterburner break): rapid nose-down + steep roll + afterburner exit.
    private static void tickCobra(VehicleEntity plane, EngineInfo.Aircraft engine, ControlOrder order,
                                  double vCruise, double g, int energyCost) {
        boolean highAoaStage = order.airBrake && order.desiredPitchDeg <= -35.0F;
        float pitchTarget = Mth.clamp(order.desiredPitchDeg, -84.0F, 28.0F);
        float nextPitch = HeliFlightController.lerpAngle(plane.getXRot(), pitchTarget, highAoaStage ? 0.42F : 0.34F);
        plane.setXRot(nextPitch);

        float yawErr = Mth.wrapDegrees(order.desiredYaw - plane.getYRot());
        float desiredRoll = highAoaStage
                ? 0.0F
                : Mth.clamp(-yawErr * 1.45F, -Math.min(82.0F, order.maxBankDeg), Math.min(82.0F, order.maxBankDeg));
        float nextRoll = HeliFlightController.lerpAngle(plane.getRoll(), desiredRoll, 0.30F);
        plane.setZRot(nextRoll);
        plane.setDeltaRot(nextRoll);

        float maxYaw = highAoaStage ? 1.8F : 5.4F;
        order.yawRateDeg = Mth.lerp(0.32F, order.yawRateDeg, Mth.clamp(yawErr * 0.22F, -maxYaw, maxYaw));
        float nextYaw = Mth.wrapDegrees(plane.getYRot() + order.yawRateDeg);
        plane.setYRot(nextYaw);

        double targetSpeed = Mth.clamp(vCruise * order.speedFraction, vCruise * 0.34D, Math.min(4.95D, vCruise * 1.48D));
        order.currentSpeed = Mth.lerp(highAoaStage ? 0.28D : 0.22D, order.currentSpeed, targetSpeed);

        double yawRad = Math.toRadians(nextYaw);
        Vec3 prev = plane.getDeltaMovement();
        if (highAoaStage) {
            // True high-AoA Cobra tail-slide: nose points almost straight up while airframe decelerates
            // horizontally along its entry vector with slight upward ballooning (not a vertical rocket climb).
            double vxCmd = -Math.sin(yawRad) * order.currentSpeed;
            double vzCmd = Math.cos(yawRad) * order.currentSpeed;
            double vyCmd = Mth.clamp(-Math.sin(Math.toRadians(nextPitch)) * 0.22D * order.currentSpeed, 0.02D, 0.28D);
            plane.setDeltaMovement(
                    Mth.lerp(0.36D, prev.x, vxCmd),
                    Mth.lerp(0.45D, prev.y, vyCmd) + g,
                    Mth.lerp(0.36D, prev.z, vzCmd));
        } else {
            double pitchRad = Math.toRadians(nextPitch);
            double cosP = Math.cos(pitchRad);
            double vxCmd = -Math.sin(yawRad) * cosP * order.currentSpeed;
            double vyCmd = -Math.sin(pitchRad) * order.currentSpeed;
            double vzCmd = Math.cos(yawRad) * cosP * order.currentSpeed;
            plane.setDeltaMovement(
                    Mth.lerp(0.55D, prev.x, vxCmd),
                    Mth.lerp(0.50D, prev.y, vyCmd) + g,
                    Mth.lerp(0.55D, prev.z, vzCmd));
        }

        float targetPow = highAoaStage ? 0.35F : 1.0F;
        plane.setPower(Mth.lerp(0.28F, plane.getPower(), targetPow));
        plane.setPropellerRot(plane.getPropellerRot() + 30.0F * plane.getPower());
        plane.consumeEnergy((int) (energyCost * Math.max(0.25F, Math.abs(plane.getPower()))));
    }

    private static void tickTakeoff(VehicleEntity plane, EngineInfo.Aircraft engine, ControlOrder order,
                                    double vCruise, double g, int energyCost,
                                    boolean stol, boolean heavy, boolean lightProp) {
        float yawErr = Mth.wrapDegrees(order.desiredYaw - plane.getYRot());
        float maxYaw = plane.onGround() ? 2.6F : 3.4F;
        float nextYaw = Mth.wrapDegrees(plane.getYRot() + Mth.clamp(yawErr * 0.18F, -maxYaw, maxYaw));
        plane.setYRot(nextYaw);
        plane.setZRot(HeliFlightController.lerpAngle(plane.getRoll(), 0.0F, 0.24F));
        plane.setDeltaRot(0.0F);

        double yawRad = Math.toRadians(nextYaw);
        double fx = -Math.sin(yawRad);
        double fz = Math.cos(yawRad);

        // Smooth turbine / afterburner power build during ground roll
        float powStep = stol ? 0.045F : 0.022F;
        float nextPow = Math.min(1.0F, plane.getPower() + powStep);
        plane.setPower(nextPow);
        plane.setPropellerRot(plane.getPropellerRot() + 30.0F * nextPow);

        if (stol) {
            // Tight-terrain assisted STOL climb: brief forward roll if room permits, then smooth nose-up climb
            boolean blockedClose = PlaneTerrainScanner.hasTakeoffObstacleAhead(plane, nextYaw, 10.0D);
            double stolTarget = Math.min(1.15D, vCruise * 0.56D);
            order.currentSpeed = Math.min(stolTarget, order.currentSpeed + Math.max(0.042D, vCruise * 0.022D));
            if (blockedClose || order.currentSpeed >= Math.min(0.65D, vCruise * 0.28D) || !plane.onGround()) {
                order.takeoffAirborne = true;
            }
            float targetPitch = order.takeoffAirborne ? -20.0F : 0.0F;
            float nextPitch = HeliFlightController.lerpAngle(plane.getXRot(), targetPitch, 0.13F);
            plane.setXRot(nextPitch);
            double vy;
            if (order.takeoffAirborne && (blockedClose || nextPitch <= -3.0F)) {
                double liftBlend = blockedClose ? 1.0D : Mth.clamp((-nextPitch - 3.0D) / 8.0D, 0.20D, 1.0D);
                vy = (0.40D * liftBlend) + g;
            } else {
                vy = Math.min(0.0D, plane.getDeltaMovement().y);
            }
            plane.setDeltaMovement(fx * order.currentSpeed, vy, fz * order.currentSpeed);
        } else {
            // Realistic runway roll -> build airspeed to V_R -> smooth nose-up rotation -> aerodynamic liftoff
            TakeoffProfile prof = computeTakeoffProfile(vCruise, heavy, lightProp, order.takeoffClearDistance);
            double powerFactor = 0.55D + 0.45D * nextPow;
            double climbMaxSpeed = vCruise * 0.96D;
            order.currentSpeed = Math.min(climbMaxSpeed, order.currentSpeed + prof.accelPerTick() * powerFactor);

            // Don't trigger liftoff on 1-block tarmac bumps; only rotate at V_R, on genuine drop-off (>2.5m AGL),
            // or if an unexpected obstacle looms close ahead once above minimum flying speed.
            if (!order.takeoffAirborne) {
                boolean droppedOffDeck = !plane.onGround() && PlaneTerrainScanner.aglAt(plane) > 2.5D;
                boolean obstacleAhead = (plane.tickCount & 1) == 0
                        && order.currentSpeed >= vCruise * 0.36D
                        && PlaneTerrainScanner.hasTakeoffObstacleAhead(plane, nextYaw, Math.max(18.0D, order.currentSpeed * 12.0D));
                if (order.currentSpeed >= prof.rotateSpeed() || droppedOffDeck || obstacleAhead) {
                    order.takeoffAirborne = true;
                    if (droppedOffDeck) {
                        order.currentSpeed = Math.max(order.currentSpeed, prof.rotateSpeed() * 0.85D);
                    }
                }
            }

            float targetPitch = order.takeoffAirborne ? prof.rotatePitchDeg() : 0.0F;
            float nextPitch = HeliFlightController.lerpAngle(plane.getXRot(), targetPitch, prof.climbLerp());
            plane.setXRot(nextPitch);

            // Keep main wheels planted while nose gear rises (0..-3 deg), then let true aerodynamic lift carry it off
            double vy;
            if (order.takeoffAirborne && (nextPitch <= -3.0F || !plane.onGround())) {
                double liftBlend = Mth.clamp((-nextPitch - 3.0D) / 7.0D, 0.0D, 1.0D);
                double aeroVy = -Math.sin(Math.toRadians(nextPitch)) * order.currentSpeed;
                double climbVy = Math.max(aeroVy, 0.14D * liftBlend);
                vy = climbVy + g;
            } else {
                vy = Math.min(0.0D, plane.getDeltaMovement().y);
            }
            plane.setDeltaMovement(fx * order.currentSpeed, vy, fz * order.currentSpeed);
        }
        plane.consumeEnergy((int) (energyCost * nextPow));
    }

    private static void tickLanding(VehicleEntity plane, EngineInfo.Aircraft engine, ControlOrder order,
                                    double vCruise, double g, int energyCost, boolean heavy, boolean lightProp) {
        LandingProfile prof = computeLandingProfile(vCruise, heavy, lightProp);
        double curHoriz = plane.getDeltaMovement().horizontalDistance();

        if (order.mode == FlightMode.LANDING_ROLLOUT) {
            // Ground rollout & wheel/airbrake deceleration (or gentle ground taxi onto Runway pad):
            // nose gear lowers level (0 deg), wings level (0 deg), wheels stay planted on tarmac.
            float yawErr = Mth.wrapDegrees(order.desiredYaw - plane.getYRot());
            float nextYaw = Mth.wrapDegrees(plane.getYRot() + Mth.clamp(yawErr * 0.20F, -3.4F, 3.4F));
            plane.setYRot(nextYaw);
            plane.setXRot(HeliFlightController.lerpAngle(plane.getXRot(), 0.0F, 0.24F));
            plane.setZRot(HeliFlightController.lerpAngle(plane.getRoll(), 0.0F, 0.28F));
            plane.setDeltaRot(0.0F);

            if (order.currentSpeed <= 0.001D && curHoriz > 0.05D) {
                order.currentSpeed = curHoriz;
            }
            boolean blockedAhead = (plane.tickCount & 1) == 0
                    && order.currentSpeed > 0.14D
                    && PlaneTerrainScanner.hasTakeoffObstacleAhead(plane, nextYaw, 7.0D);
            double taxiTarget = order.speedFraction > 0.01D
                    ? Mth.clamp(vCruise * order.speedFraction, 0.16D, 0.28D)
                    : 0.0D;
            if (blockedAhead) {
                order.currentSpeed = Math.max(0.0D, order.currentSpeed * 0.72D - 0.04D);
            } else if (order.currentSpeed > taxiTarget) {
                order.currentSpeed = Math.max(taxiTarget, order.currentSpeed - prof.rolloutDecel());
            } else if (taxiTarget > 0.0D) {
                order.currentSpeed = Math.min(taxiTarget, order.currentSpeed + 0.018D);
            }
            if (order.currentSpeed < 0.025D && taxiTarget <= 0.0D) {
                order.currentSpeed = 0.0D;
            }

            double yawRad = Math.toRadians(nextYaw);
            double vx = -Math.sin(yawRad) * order.currentSpeed;
            double vz = Math.cos(yawRad) * order.currentSpeed;
            Vec3 prev = plane.getDeltaMovement();
            double vy = plane.onGround() ? Math.min(0.0D, prev.y) : Math.max(-0.16D, prev.y - g * 0.5D);
            plane.setDeltaMovement(vx, vy, vz);

            float pow = taxiTarget > 0.0D ? 0.22F : 0.09F;
            plane.setPower(Mth.lerp(0.18F, plane.getPower(), pow));
            plane.setPropellerRot(plane.getPropellerRot() + 30.0F * plane.getPower());
            plane.consumeEnergy((int) (energyCost * pow));
            return;
        }

        boolean flare = order.mode == FlightMode.LANDING_FLARE;
        float yawErr = Mth.wrapDegrees(order.desiredYaw - plane.getYRot());
        float maxYaw = flare ? 2.0F : 3.0F;
        order.yawRateDeg = Mth.lerp(0.22F, order.yawRateDeg, Mth.clamp(yawErr * 0.14F, -maxYaw, maxYaw));
        float nextYaw = Mth.wrapDegrees(plane.getYRot() + order.yawRateDeg);
        plane.setYRot(nextYaw);

        float maxBank = flare ? 6.0F : Math.min(order.maxBankDeg, heavy ? 18.0F : 24.0F);
        float desiredRoll = flare ? 0.0F : Mth.clamp(-order.yawRateDeg * 8.5F, -maxBank, maxBank);
        float nextRoll = HeliFlightController.lerpAngle(plane.getRoll(), desiredRoll, 0.20F);
        plane.setZRot(nextRoll);
        plane.setDeltaRot(nextRoll);

        // True fixed-wing forward airspeed: NEVER stop horizontally in mid-air!
        // Maintain approach airspeed on final glide and touchdown airspeed through nose-up flare.
        if (order.currentSpeed < prof.touchdownSpeed() * 0.85D) {
            order.currentSpeed = Math.max(curHoriz, prof.touchdownSpeed());
        }
        double requestedSpeed = flare
                ? prof.touchdownSpeed()
                : Mth.clamp(vCruise * order.speedFraction, prof.touchdownSpeed(), prof.approachSpeed());
        order.currentSpeed = Mth.lerp(flare ? 0.10D : 0.12D, order.currentSpeed, requestedSpeed);
        if (!plane.onGround()) {
            order.currentSpeed = Math.max(order.currentSpeed, prof.touchdownSpeed() * 0.90D);
        }

        // Glideslope descent capped strictly below SBW crash threshold (lastTickSpeed > 0.4):
        // flare pitches nose UP and settles main wheels gently onto the runway at forward speed.
        Vec3 pos = plane.position();
        double dy = order.targetPos.y - pos.y;
        double vyCmd;
        if (plane.onGround()) {
            vyCmd = 0.0D;
        } else if (flare) {
            vyCmd = dy < -0.25D ? Mth.clamp(dy * 0.075D, -0.115D, -0.055D) : -0.055D;
        } else {
            vyCmd = Mth.clamp(dy * 0.085D, -0.185D, 0.14D);
        }

        float targetPitch;
        if (plane.onGround()) {
            targetPitch = 0.0F;
        } else if (flare) {
            targetPitch = prof.flarePitchDeg();
        } else {
            float fpPitch = (float) -Math.toDegrees(Math.atan2(vyCmd, Math.max(0.45D, order.currentSpeed)));
            targetPitch = Mth.clamp(fpPitch, -6.0F, 9.0F);
        }
        plane.setXRot(HeliFlightController.lerpAngle(plane.getXRot(), targetPitch, 0.16F));

        // Always fly strictly along the aircraft's forward nose vector (zero helicopter hover/crabbing!)
        double yawRad = Math.toRadians(nextYaw);
        double vx = -Math.sin(yawRad) * order.currentSpeed;
        double vz = Math.cos(yawRad) * order.currentSpeed;
        double vy = plane.onGround() && dy <= 0.25D ? Math.min(0.0D, plane.getDeltaMovement().y) : (vyCmd + g);
        plane.setDeltaMovement(vx, vy, vz);

        float pow = flare ? 0.26F : 0.45F;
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
