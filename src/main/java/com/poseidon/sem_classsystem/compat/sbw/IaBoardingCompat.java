package com.poseidon.sem_classsystem.compat.sbw;

import com.atsuishio.superbwarfare.entity.vehicle.base.VehicleEntity;
import com.poseidon.sem_classsystem.SemClassSystem;
import com.poseidon.sem_classsystem.config.ClassSystemConfig;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.Vec3;
import net.minecraftforge.fml.ModList;

import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.function.Supplier;

// Zero-compile-dep reflective soft-compat for Interactive Animation (interactive_animation)
// driving animated crew boarding scenes via BoardingMotionCompat. Falls back seamlessly to
// plain instant seating whenever either optional mod is absent or rejects a hull.
public final class IaBoardingCompat {

    public static final String MODID = "interactive_animation";
    private static final String MARK_MOUNT = "mount";
    private static final double HURRY_RATE = 2.0D;
    private static final int DEADLINE_SLACK = 40;

    public enum Result { PLAYING, BUSY, REFUSED }

    private record Active(int hullId, long deadline) {}

    private static final Map<Integer, Active> ACTIVE = new ConcurrentHashMap<>();

    private static volatile boolean resolved = false;
    private static volatile boolean available = false;

    private static Constructor<?> cFrame;
    private static Constructor<?> cSubject;
    private static Constructor<?> cSceneId;
    private static Method mBindingsNamed;
    private static Object defaultOptions;
    private static Object cameraVanilla;
    private static Method mOptCamera;
    private static Method mOptMarkers;
    private static Method mPlay;
    private static Method mSetPlaybackRate;
    private static Method mMarkerInstruction;

    private IaBoardingCompat() {}

    public static boolean available() {
        if (resolved) return available;
        synchronized (IaBoardingCompat.class) {
            if (resolved) return available;
            resolved = true;
            if (ModList.get() == null || !ModList.get().isLoaded(MODID)) return false;
            try {
                String p = "com.kltyton.interactiveanimation.api.";
                Class<?> clsBindings = Class.forName(p + "Bindings");
                Class<?> clsScenes = Class.forName(p + "InteractiveScenes");
                Class<?> clsOptions = Class.forName(p + "PlaybackOptions");
                Class<?> clsCamMode = Class.forName(p + "PlaybackOptions$CameraMode");
                Class<?> clsHandle = Class.forName(p + "SceneHandle");
                Class<?> clsSceneId = Class.forName(p + "SceneId");
                Class<?> clsSubject = Class.forName(p + "SceneSubject");
                Class<?> clsFrame = Class.forName(p + "SceneSubject$Frame");

                cFrame = clsFrame.getConstructor(Vec3.class, float.class);
                cSubject = clsSubject.getConstructor(Level.class, Supplier.class, BooleanSupplier.class,
                        Entity.class, int.class, boolean.class, Runnable.class, Runnable.class);
                cSceneId = clsSceneId.getConstructor(String.class, String.class);
                mBindingsNamed = clsBindings.getMethod("named", Map.class);
                Field fDef = clsOptions.getField("DEFAULT");
                defaultOptions = fDef.get(null);
                @SuppressWarnings({"unchecked", "rawtypes"})
                Object camVal = Enum.valueOf((Class<Enum>) clsCamMode, "VANILLA");
                cameraVanilla = camVal;
                mOptCamera = clsOptions.getMethod("camera", clsCamMode);
                mOptMarkers = clsOptions.getMethod("markers", Consumer.class);
                mPlay = clsScenes.getMethod("play", clsSubject, clsSceneId, clsBindings, clsOptions);
                mSetPlaybackRate = clsHandle.getMethod("setPlaybackRate", double.class);
                available = true;
                SemClassSystem.LOGGER.info("[SEM-CS] interactive_animation detected: AI animated boarding ready");
            } catch (Throwable t) {
                available = false;
                SemClassSystem.LOGGER.warn("[SEM-CS] interactive_animation API mismatch; falling back to plain mount", t);
            }
            return available;
        }
    }

    public static boolean boardingAvailable() {
        return ClassSystemConfig.sbwAnimatedBoardingEnabled()
                && available()
                && BoardingMotionCompat.present();
    }

    public static boolean inScene(Entity entity) {
        Active a = ACTIVE.get(entity.getId());
        return a != null && entity.level().getGameTime() <= a.deadline();
    }

    public static boolean boardingOnto(VehicleEntity hull) {
        if (ACTIVE.isEmpty()) return false;
        long now = hull.level().getGameTime();
        for (Active a : ACTIVE.values()) {
            if (a.hullId() == hull.getId() && now <= a.deadline()) return true;
        }
        return false;
    }

    public static void clear() {
        ACTIVE.clear();
    }

    public static Result board(Mob unit, VehicleEntity hull, BoardingMotionCompat.Plan plan, Runnable mount) {
        if (!boardingAvailable() || inScene(unit)) return Result.REFUSED;
        if (boardingOnto(hull)) return Result.BUSY;
        long now = unit.level().getGameTime();
        ACTIVE.values().removeIf(a -> now > a.deadline());
        ACTIVE.put(unit.getId(), new Active(hull.getId(), now + plan.ticks() + DEADLINE_SLACK));

        try {
            Object[] handleRef = new Object[1];
            double[] clock = new double[]{now, 0.0D, 1.0D}; // [lastTick, elapsed, rate]
            double totalTicks = Math.max(1, plan.ticks());

            Supplier<Object> frameSupplier = () -> {
                long cur = hull.level().getGameTime();
                if (cur > (long) clock[0]) {
                    clock[1] += (cur - (long) clock[0]) * clock[2];
                    clock[0] = cur;
                }
                if (clock[2] < HURRY_RATE && unit.hurtTime > 0) {
                    clock[2] = HURRY_RATE;
                    if (handleRef[0] != null) {
                        try {
                            mSetPlaybackRate.invoke(handleRef[0], HURRY_RATE);
                        } catch (Throwable ignored) {
                        }
                    }
                }
                double t = clock[1] / totalTicks;
                Vec3 at = BoardingMotionCompat.sample(hull, plan, t);
                float yaw = BoardingMotionCompat.yaw(hull, plan, t);
                try {
                    return cFrame.newInstance(at, yaw);
                } catch (Throwable e) {
                    throw new RuntimeException(e);
                }
            };

            boolean[] mounted = new boolean[1];
            BooleanSupplier keepAlive = () -> !mounted[0] && hull.isAlive() && !hull.isWreck()
                    && unit.isAlive() && !unit.isPassenger();
            Runnable noop = () -> {};
            Object subject = cSubject.newInstance(hull.level(), frameSupplier, keepAlive,
                    hull, 0, Boolean.FALSE, noop, noop);

            Consumer<Object> markerHandler = marker -> {
                if (mounted[0] || marker == null) return;
                try {
                    Method mInst = mMarkerInstruction;
                    if (mInst == null) {
                        mInst = marker.getClass().getMethod("instruction");
                        mMarkerInstruction = mInst;
                    }
                    Object inst = mInst.invoke(marker);
                    if (!MARK_MOUNT.equals(inst)) return;
                    mounted[0] = true;
                    ACTIVE.remove(unit.getId());
                    mount.run();
                } catch (Throwable ignored) {
                }
            };

            Object opts = mOptCamera.invoke(defaultOptions, cameraVanilla);
            opts = mOptMarkers.invoke(opts, markerHandler);
            Object sceneId = cSceneId.newInstance(BoardingMotionCompat.SCENE_FILE, plan.clip());
            Object bindings = mBindingsNamed.invoke(null, Map.of(BoardingMotionCompat.ROLE, unit));
            Object handle = mPlay.invoke(null, subject, sceneId, bindings, opts);
            if (handle == null) {
                ACTIVE.remove(unit.getId());
                return Result.REFUSED;
            }
            handleRef[0] = handle;
            return Result.PLAYING;
        } catch (java.lang.reflect.InvocationTargetException ite) {
            ACTIVE.remove(unit.getId());
            if (ite.getCause() instanceof IllegalStateException) {
                return Result.BUSY;
            }
            return Result.REFUSED;
        } catch (Throwable t) {
            ACTIVE.remove(unit.getId());
            return Result.REFUSED;
        }
    }
}
