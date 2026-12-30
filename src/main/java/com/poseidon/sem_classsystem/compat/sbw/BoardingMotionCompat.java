package com.poseidon.sem_classsystem.compat.sbw;

import com.atsuishio.superbwarfare.data.vehicle.subdata.SeatInfo;
import com.atsuishio.superbwarfare.entity.vehicle.base.VehicleEntity;
import com.poseidon.sem_classsystem.SemClassSystem;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import net.minecraftforge.fml.ModList;
import org.joml.Vector4d;

import javax.annotation.Nullable;
import java.lang.reflect.Method;
import java.util.List;

// Zero-compile-dep reflective bridge to Superb Warfare: Boarding (superbwarfare_boarding).
// Uses the boarding mod's own EntryPath/EntryPortal/BoardingProfile/MountMotion planner so AI crew
// climb hatches/doors/ramps along the exact same paths and clips as human players when installed.
public final class BoardingMotionCompat {

    public static final String MODID = "superbwarfare_boarding";
    public static final String SCENE_FILE = MODID + ":animations/boarding.animation.json";
    public static final String ROLE = "superbwarfare_boarding_rider";
    public static final double START_REACH = 0.9D;

    private static final String PKG = "com.kltyton.superbwarfareboarding.boarding.";
    private static volatile Api api;
    private static volatile boolean resolved = false;
    private static volatile Method mPassengerYOffset;
    private static volatile boolean passengerYResolved = false;

    public record Plan(Object motion, String clip, String profile, int ticks,
                       Vec3 startLocal, Vec3 aimLocal, float seatOrientation,
                       @Nullable Vec3 approachLocal) {}

    private record Api(Method toLocal, Method toWorld, Method footprint, Method portalResolve,
                       Method portalAim, Method portalHint, Method portalStep, Method profileOf,
                       Method profileTicks, Method profileAnimation, Method doorFor, Method plan,
                       Method sample, Method slide, Method opposite) {}

    private BoardingMotionCompat() {}

    public static boolean present() {
        return api() != null;
    }

    @Nullable
    private static Api api() {
        if (resolved) return api;
        synchronized (BoardingMotionCompat.class) {
            if (resolved) return api;
            resolved = true;
            if (ModList.get() == null || !ModList.get().isLoaded(MODID)) return null;
            try {
                Class<?> path = Class.forName(PKG + "EntryPath");
                Class<?> portal = Class.forName(PKG + "EntryPortal");
                Class<?> profile = Class.forName(PKG + "BoardingProfile");
                Class<?> door = Class.forName(PKG + "CabDoor");
                Class<?> motion = Class.forName(PKG + "MountMotion");
                api = new Api(
                        open(path, "toLocal", VehicleEntity.class, Vec3.class),
                        open(path, "toWorld", VehicleEntity.class, Vec3.class),
                        open(path, "footprint", VehicleEntity.class),
                        open(portal, "resolve", VehicleEntity.class, int.class, Vec3.class, Vec3.class),
                        open(portal, "aim"),
                        open(portal, "approachHint"),
                        open(portal, "exteriorStep"),
                        open(profile, "of", VehicleEntity.class, int.class, double.class),
                        open(profile, "ticks"),
                        open(profile, "animation"),
                        open(door, "forSeat", VehicleEntity.class, int.class),
                        open(motion, "plan", VehicleEntity.class, profile, door, AABB.class, Vec3.class, Vec3.class, portal),
                        open(motion, "sample", double.class),
                        open(motion, "withInteriorSlide", Vec3.class),
                        open(portal, "oppositeSide", VehicleEntity.class));
                SemClassSystem.LOGGER.info("[SEM-CS] superbwarfare_boarding detected: animated crew boarding planner ready");
            } catch (Throwable t) {
                api = null;
                SemClassSystem.LOGGER.warn("[SEM-CS] superbwarfare_boarding planner mismatch; falling back to plain mount", t);
            }
            return api;
        }
    }

    private static Method open(Class<?> owner, String name, Class<?>... args) throws NoSuchMethodException {
        Method m = owner.getDeclaredMethod(name, args);
        m.setAccessible(true);
        return m;
    }

    @Nullable
    public static Plan plan(VehicleEntity hull, Entity rider) {
        Api a = api();
        if (a == null) return null;
        try {
            int target = hull.getOrderedPassengers().indexOf(null);
            List<SeatInfo> seats = hull.computed().seats();
            if (target < 0 || target >= seats.size()) return null;
            Vec3 start = (Vec3) a.toLocal.invoke(null, hull, rider.position());
            AABB footprint = (AABB) a.footprint.invoke(null, hull);

            Plan direct = via(a, hull, rider, seats, target, target, null, start, footprint);
            if (direct != null) return direct;

            Object portal = portalFor(a, hull, rider, seats, target, start);
            Object far = portal == null ? null : a.opposite.invoke(portal, hull);
            if (far != null) {
                Plan mirrored = via(a, hull, rider, seats, target, target, far, start, footprint);
                if (mirrored != null) return mirrored;
            }
            Plan best = null;
            double bestDist = Double.MAX_VALUE;
            for (int alt = 0; alt < seats.size(); alt++) {
                if (alt == target) continue;
                Object altPortal = portalFor(a, hull, rider, seats, alt, start);
                if (altPortal == null) continue;
                Object altFar = a.opposite.invoke(altPortal, hull);
                for (Object p : altFar == null ? List.of(altPortal) : List.of(altPortal, altFar)) {
                    Plan cand = via(a, hull, rider, seats, target, alt, p, start, footprint);
                    if (cand == null) continue;
                    Vec3 from = cand.approachLocal() != null ? cand.approachLocal() : cand.startLocal();
                    double d = from.distanceToSqr(start);
                    if (d < bestDist) {
                        bestDist = d;
                        best = cand;
                    }
                }
            }
            return best;
        } catch (Throwable ignored) {
            return null;
        }
    }

    @Nullable
    private static Object portalFor(Api a, VehicleEntity hull, Entity rider, List<SeatInfo> seats,
                                    int seat, Vec3 start) throws ReflectiveOperationException {
        Vec3 local = (Vec3) a.toLocal.invoke(null, hull, seatPosition(hull, seats.get(seat), rider));
        return a.portalResolve.invoke(null, hull, seat, local, start);
    }

    @Nullable
    private static Plan via(Api a, VehicleEntity hull, Entity rider, List<SeatInfo> seats,
                            int target, int entry, @Nullable Object forced, Vec3 start,
                            AABB footprint) throws ReflectiveOperationException {
        if (a.doorFor.invoke(null, hull, entry) != null) return null;
        SeatInfo entryInfo = seats.get(entry);
        Vec3 entryWorld = seatPosition(hull, entryInfo, rider);
        Object profile = a.profileOf.invoke(null, hull, entry, entryWorld.y - rider.getY());
        Vec3 end = (Vec3) a.toLocal.invoke(null, hull, standingPoint(rider, entryWorld, rider.getY()));
        Object portal = forced != null ? forced : a.portalResolve.invoke(null, hull, entry, end, start);
        Object motion = a.plan.invoke(null, hull, profile, null, footprint, start, end, portal);
        if (motion == null) return null;
        if (entry != target) {
            Vec3 targetWorld = seatPosition(hull, seats.get(target), rider);
            Vec3 targetEnd = (Vec3) a.toLocal.invoke(null, hull, standingPoint(rider, targetWorld, rider.getY()));
            motion = a.slide.invoke(motion, targetEnd);
        }
        Vec3 aim = portal != null ? (Vec3) a.portalAim.invoke(portal) : end;
        Vec3 approach = approach(a, portal, start, aim);
        return new Plan(motion, (String) a.profileAnimation.invoke(profile), ((Enum<?>) profile).name(),
                (int) a.profileTicks.invoke(profile), start, aim, seats.get(target).getOrientation(), approach);
    }

    @Nullable
    private static Vec3 approach(Api a, @Nullable Object portal, Vec3 start, Vec3 aim)
            throws ReflectiveOperationException {
        if (portal == null) return null;
        Vec3 hint = (Vec3) a.portalHint.invoke(portal);
        if (hint != null) return new Vec3(hint.x, start.y, hint.z);
        Vec3 step = (Vec3) a.portalStep.invoke(portal);
        if (step == null) return null;
        double side = Math.signum(start.x - aim.x);
        if (side == 0.0D) side = Math.signum(step.x);
        return new Vec3(side * (Math.abs(step.x) + 0.9D), start.y, step.z);
    }

    public static Vec3 sample(VehicleEntity hull, Plan plan, double time) {
        Api a = api();
        if (a == null) return hull.position();
        try {
            Vec3 local = (Vec3) a.sample.invoke(plan.motion(), Mth.clamp(time, 0.0D, 1.0D));
            return toWorld(hull, local);
        } catch (Throwable ignored) {
            return toWorld(hull, plan.startLocal());
        }
    }

    public static Vec3 toWorld(VehicleEntity hull, Vec3 local) {
        Api a = api();
        if (a == null) return hull.position();
        try {
            return (Vec3) a.toWorld.invoke(null, hull, local);
        } catch (Throwable ignored) {
            return hull.position();
        }
    }

    public static Vec3 approachWorld(VehicleEntity hull, Plan plan) {
        return toWorld(hull, plan.approachLocal() != null ? plan.approachLocal() : plan.startLocal());
    }

    public static float yaw(VehicleEntity hull, Plan plan, double time) {
        Vec3 start = toWorld(hull, plan.startLocal());
        Vec3 aim = toWorld(hull, plan.aimLocal());
        float seatYaw = hull.getYRot() + plan.seatOrientation();
        float entry = heading(start, aim, seatYaw);
        Vec3 pos = sample(hull, plan, time);
        return switch (plan.profile()) {
            case "T90_HATCH", "HATCH", "COCKPIT" -> {
                float tangent = travelYaw(hull, plan, time, entry);
                float towardPortal = heading(pos, aim, entry);
                float walk = Mth.rotLerp((float) smooth((time - 0.24D) / 0.1D), entry, tangent);
                float open = Mth.rotLerp((float) smooth((time - 0.48D) / 0.12D), walk, towardPortal);
                yield Mth.rotLerp((float) smooth((time - 0.72D) / 0.16D), open, seatYaw);
            }
            case "BRADLEY_DOOR", "RAMP" ->
                    Mth.rotLerp((float) smooth((time - 0.12D) / 0.16D), entry, hull.getYRot());
            case "JU87_COCKPIT" -> {
                float tangent = travelYaw(hull, plan, time, entry);
                float towardPortal = heading(pos, aim, entry);
                float walk = Mth.rotLerp((float) smooth((time - 0.25D) / 0.08D), entry, tangent);
                float open = Mth.rotLerp((float) smooth((time - 0.46D) / 0.1D), walk, towardPortal);
                yield Mth.rotLerp((float) smooth((time - 0.74D) / 0.16D), open, seatYaw);
            }
            case "MI28_DOOR" -> {
                float door = Mth.rotLerp((float) smooth(time / 0.18D), entry, heading(pos, aim, entry));
                yield Mth.rotLerp((float) smooth((time - 0.6D) / 0.24D), door, seatYaw);
            }
            case "GHAST_CLIMB" -> Mth.rotLerp((float) smooth((time - 0.74D) / 0.18D), entry, seatYaw);
            case "LADDER" -> Mth.rotLerp((float) smooth((time - 0.66D) / 0.22D), entry, seatYaw);
            default -> Mth.rotLerp((float) smooth((time - 0.44D) / 0.36D), entry, seatYaw);
        };
    }

    private static float travelYaw(VehicleEntity hull, Plan plan, double time, float fallback) {
        Vec3 a = sample(hull, plan, Math.max(0.0D, time - 0.05D));
        Vec3 b = sample(hull, plan, Math.min(1.0D, time + 0.05D));
        return a.subtract(b).horizontalDistanceSqr() > 0.002D ? heading(a, b, fallback) : fallback;
    }

    private static Vec3 seatPosition(VehicleEntity hull, SeatInfo info, Entity rider) {
        Vec3 p = info.getPosition();
        Vector4d w = hull.transformPosition(hull.getTransformFromString(info.transform), p.x, p.y, p.z);
        return new Vec3(w.x, w.y, w.z).add(0.0D, passengerYOffset(rider.getType()), 0.0D);
    }

    private static double passengerYOffset(EntityType<?> type) {
        if (!passengerYResolved) {
            try {
                Class<?> cfg = Class.forName("com.atsuishio.superbwarfare.config.server.VehicleConfig");
                mPassengerYOffset = cfg.getMethod("getPassengerYOffset", EntityType.class);
            } catch (Throwable ignored) {
                mPassengerYOffset = null;
            }
            passengerYResolved = true;
        }
        Method m = mPassengerYOffset;
        if (m == null) return 0.0D;
        try {
            Object r = m.invoke(null, type);
            return r instanceof Number n ? n.doubleValue() : 0.0D;
        } catch (Throwable ignored) {
            return 0.0D;
        }
    }

    private static Vec3 standingPoint(Entity rider, Vec3 seat, double probeHeight) {
        if (seat.y >= probeHeight) return seat;
        Vec3 above = new Vec3(seat.x, probeHeight, seat.z);
        AABB box = rider.getBoundingBox().move(above.subtract(rider.position()));
        if (rider.level().getBlockCollisions(rider, box).iterator().hasNext()) return seat;
        Vec3 drop = Entity.collideBoundingBox(rider, seat.subtract(above), box, rider.level(), List.of());
        return above.add(drop);
    }

    private static float heading(Vec3 from, Vec3 to, float fallback) {
        Vec3 d = to.subtract(from);
        return d.horizontalDistanceSqr() < 1.0E-6D ? fallback : (float) Math.toDegrees(Mth.atan2(-d.x, d.z));
    }

    private static double smooth(double v) {
        double t = Mth.clamp(v, 0.0D, 1.0D);
        return t * t * (3.0D - 2.0D * t);
    }
}
