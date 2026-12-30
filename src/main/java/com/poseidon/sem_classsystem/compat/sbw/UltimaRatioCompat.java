package com.poseidon.sem_classsystem.compat.sbw;

import com.atsuishio.superbwarfare.entity.vehicle.base.VehicleEntity;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;

import javax.annotation.Nullable;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.List;
import java.util.UUID;

// Pure-reflection adapter for Ultima Ratio AA & radar vehicles (Mamba, VL MICA,
// Mamba Radar / Arabel, SAMP/T NG / GF300, Serval LAD) so sem_classsystem compiles
// and runs cleanly whether or not Ultima Ratio is installed.
public final class UltimaRatioCompat {

    private static volatile boolean resolved = false;
    private static Class<?> clsMamba;
    private static Class<?> clsCaesar;
    private static Class<?> clsRadarVehicle;
    private static Class<?> clsServalLad;
    private static Class<?> clsA400m;
    private static Class<?> clsF35;
    private static Class<?> clsVsr700;
    private static Class<?> clsMq9;
    private static Class<?> clsTriomphant;
    private static Method mA400mIsRampOpen;
    private static Method mA400mIsRampMoving;
    private static Method mA400mToggleRamp;
    private static Method mA400mDropCargo;
    private static Method mVsrGetController;
    private static Method mVsrSetController;
    private static Method mVsrSetAim;
    private static Method mRwrEmitting;
    private static Method mRwrForget;
    private static Field fRwrArmChoice;
    private static Method mMambaIsDeployed;
    private static Method mMambaBlocksDriving;
    private static Method mMambaRequestPackUp;
    private static Field fMambaOwner;
    private static Method mCaesarIsStabilized;
    private static Method mCaesarIsStabilizing;
    private static Method mCaesarIsPacking;
    private static Method mCaesarBlocksDriving;
    private static Method mCaesarStartStabilization;
    private static Method mCaesarRequestPackUp;

    private static Method mRadarIsDeployed;
    private static Method mRadarSetDeployed;
    private static Method mRadarRange;
    private static Method mRadarSkyOrigin;
    private static Method mRadarLock;
    private static Method mRadarLockTarget;
    private static Field fRadarActivator;
    private static Method mRadarSkyClear;

    private UltimaRatioCompat() {}

    private static void resolve() {
        if (resolved) return;
        synchronized (UltimaRatioCompat.class) {
            if (resolved) return;
            try {
                clsMamba = Class.forName("com.nokosse.ultimaratio.entity.MambaEntity");
                try { mMambaIsDeployed = clsMamba.getMethod("isDeployed"); } catch (Throwable ignored) {}
                try { mMambaBlocksDriving = clsMamba.getMethod("blocksDriving"); } catch (Throwable ignored) {}
                try {
                    mMambaRequestPackUp = clsMamba.getDeclaredMethod("requestPackUp");
                    mMambaRequestPackUp.setAccessible(true);
                } catch (Throwable ignored) {}
                try {
                    fMambaOwner = clsMamba.getDeclaredField("owner");
                    fMambaOwner.setAccessible(true);
                } catch (Throwable ignored) {}
            } catch (Throwable ignored) {
                clsMamba = null;
            }
            try {
                clsCaesar = Class.forName("com.nokosse.ultimaratio.entity.CaesarEntity");
                try { mCaesarIsStabilized = clsCaesar.getMethod("isStabilized"); } catch (Throwable ignored) {}
                try { mCaesarIsStabilizing = clsCaesar.getMethod("isStabilizing"); } catch (Throwable ignored) {}
                try { mCaesarIsPacking = clsCaesar.getMethod("isPacking"); } catch (Throwable ignored) {}
                try { mCaesarBlocksDriving = clsCaesar.getMethod("blocksDriving"); } catch (Throwable ignored) {}
                try {
                    mCaesarStartStabilization = clsCaesar.getDeclaredMethod("startStabilization");
                    mCaesarStartStabilization.setAccessible(true);
                } catch (Throwable ignored) {}
                try {
                    mCaesarRequestPackUp = clsCaesar.getDeclaredMethod("requestPackUp");
                    mCaesarRequestPackUp.setAccessible(true);
                } catch (Throwable ignored) {}
            } catch (Throwable ignored) {
                clsCaesar = null;
            }
            try {
                clsRadarVehicle = Class.forName("com.nokosse.ultimaratio.entity.RadarVehicleEntity");
                try { mRadarIsDeployed = clsRadarVehicle.getMethod("isRadarDeployed"); } catch (Throwable ignored) {}
                try { mRadarSetDeployed = clsRadarVehicle.getMethod("setRadarDeployed", boolean.class); } catch (Throwable ignored) {}
                try { mRadarRange = clsRadarVehicle.getMethod("radarRange"); } catch (Throwable ignored) {}
                try { mRadarSkyOrigin = clsRadarVehicle.getMethod("skyOrigin"); } catch (Throwable ignored) {}
                try { mRadarLock = clsRadarVehicle.getMethod("lock", int.class); } catch (Throwable ignored) {}
                try { mRadarLockTarget = clsRadarVehicle.getMethod("lockTarget"); } catch (Throwable ignored) {}
                try {
                    fRadarActivator = clsRadarVehicle.getDeclaredField("radarActivator");
                    fRadarActivator.setAccessible(true);
                } catch (Throwable ignored) {}
                try {
                    Class<?> clsRadarSky = Class.forName("com.nokosse.ultimaratio.entity.RadarSky");
                    mRadarSkyClear = clsRadarSky.getMethod("clear", Level.class, Vec3.class);
                } catch (Throwable ignored) {}
            } catch (Throwable ignored) {
                clsRadarVehicle = null;
            }
            try {
                clsServalLad = Class.forName("com.nokosse.ultimaratio.entity.ServalLadEntity");
            } catch (Throwable ignored) {
                clsServalLad = null;
            }
            try {
                clsA400m = Class.forName("com.nokosse.ultimaratio.entity.A400mEntity");
                try { mA400mIsRampOpen = clsA400m.getMethod("isRampOpen"); } catch (Throwable ignored) {}
                try { mA400mIsRampMoving = clsA400m.getMethod("isRampMoving"); } catch (Throwable ignored) {}
                try { mA400mToggleRamp = clsA400m.getMethod("toggleRamp"); } catch (Throwable ignored) {}
                try { mA400mDropCargo = clsA400m.getMethod("dropCargo"); } catch (Throwable ignored) {}
            } catch (Throwable ignored) {
                clsA400m = null;
            }
            try {
                clsF35 = Class.forName("com.nokosse.ultimaratio.entity.F35Entity");
            } catch (Throwable ignored) {
                clsF35 = null;
            }
            try {
                clsVsr700 = Class.forName("com.nokosse.ultimaratio.entity.Vsr700Entity");
                try { mVsrGetController = clsVsr700.getMethod("getController"); } catch (Throwable ignored) {}
                try { mVsrSetController = clsVsr700.getMethod("setController", UUID.class); } catch (Throwable ignored) {}
                try { mVsrSetAim = clsVsr700.getMethod("setAim", Vec3.class, Vec3.class); } catch (Throwable ignored) {}
            } catch (Throwable ignored) {
                clsVsr700 = null;
            }
            try {
                clsMq9 = Class.forName("com.nokosse.ultimaratio.entity.Mq9ReaperEntity");
            } catch (Throwable ignored) {
                clsMq9 = null;
            }
            try {
                clsTriomphant = Class.forName("com.nokosse.ultimaratio.entity.TriomphantEntity");
            } catch (Throwable ignored) {
                clsTriomphant = null;
            }
            try {
                Class<?> clsRwr = Class.forName("com.nokosse.ultimaratio.entity.Rwr");
                try { mRwrEmitting = clsRwr.getMethod("emitting", ServerLevel.class, String.class); } catch (Throwable ignored) {}
                try { mRwrForget = clsRwr.getMethod("forget", UUID.class); } catch (Throwable ignored) {}
                try {
                    fRwrArmChoice = clsRwr.getDeclaredField("ARM_CHOICE");
                    fRwrArmChoice.setAccessible(true);
                } catch (Throwable ignored) {}
            } catch (Throwable ignored) {
            }
            resolved = true;
        }
    }

    public static boolean isVlsSam(@Nullable Entity entity) {
        if (entity == null) return false;
        resolve();
        return clsMamba != null && clsMamba.isInstance(entity);
    }

    public static boolean isCaesar(@Nullable Entity entity) {
        if (entity == null) return false;
        resolve();
        return clsCaesar != null && clsCaesar.isInstance(entity);
    }

    public static boolean isCaesarStabilized(VehicleEntity vehicle) {
        if (!isCaesar(vehicle) || mCaesarIsStabilized == null) return false;
        try {
            return Boolean.TRUE.equals(mCaesarIsStabilized.invoke(vehicle));
        } catch (Throwable ignored) {
            return false;
        }
    }

    public static boolean isCaesarPacking(VehicleEntity vehicle) {
        if (!isCaesar(vehicle) || mCaesarIsPacking == null) return false;
        try {
            return Boolean.TRUE.equals(mCaesarIsPacking.invoke(vehicle));
        } catch (Throwable ignored) {
            return false;
        }
    }

    public static boolean isCaesarDrivingBlocked(VehicleEntity vehicle) {
        if (!isCaesar(vehicle) || mCaesarBlocksDriving == null) return false;
        try {
            return Boolean.TRUE.equals(mCaesarBlocksDriving.invoke(vehicle));
        } catch (Throwable ignored) {
            return false;
        }
    }

    public static void requestCaesarPackUp(VehicleEntity vehicle) {
        if (!isCaesar(vehicle) || mCaesarRequestPackUp == null) return;
        try {
            mCaesarRequestPackUp.invoke(vehicle);
        } catch (Throwable ignored) {
        }
    }

    public static void ensureCaesarStabilized(VehicleEntity vehicle) {
        if (!isCaesar(vehicle) || mCaesarStartStabilization == null) return;
        try {
            boolean stab = mCaesarIsStabilized != null && Boolean.TRUE.equals(mCaesarIsStabilized.invoke(vehicle));
            boolean stabling = mCaesarIsStabilizing != null && Boolean.TRUE.equals(mCaesarIsStabilizing.invoke(vehicle));
            boolean packing = mCaesarIsPacking != null && Boolean.TRUE.equals(mCaesarIsPacking.invoke(vehicle));
            if (!stab && !stabling && !packing) {
                mCaesarStartStabilization.invoke(vehicle);
            }
        } catch (Throwable ignored) {
        }
    }

    public static boolean isRadarVehicle(@Nullable Entity entity) {
        if (entity == null) return false;
        resolve();
        return clsRadarVehicle != null && clsRadarVehicle.isInstance(entity);
    }

    public static boolean isServalLad(@Nullable Entity entity) {
        if (entity == null) return false;
        resolve();
        return clsServalLad != null && clsServalLad.isInstance(entity);
    }

    public static boolean isA400m(@Nullable Entity entity) {
        if (entity == null) return false;
        resolve();
        return clsA400m != null && clsA400m.isInstance(entity);
    }

    public static boolean isF35(@Nullable Entity entity) {
        if (entity == null) return false;
        resolve();
        return clsF35 != null && clsF35.isInstance(entity);
    }

    public static boolean isMq9Reaper(@Nullable Entity entity) {
        if (entity == null) return false;
        resolve();
        return clsMq9 != null && clsMq9.isInstance(entity);
    }

    public static boolean isTriomphant(@Nullable Entity entity) {
        if (entity == null) return false;
        resolve();
        return clsTriomphant != null && clsTriomphant.isInstance(entity);
    }

    public static boolean isUnmannedUcav(@Nullable Entity entity) {
        if (entity == null) return false;
        resolve();
        return (clsMq9 != null && clsMq9.isInstance(entity))
                || (clsVsr700 != null && clsVsr700.isInstance(entity));
    }

    public static boolean isA400mRampOpen(VehicleEntity vehicle) {
        if (!isA400m(vehicle) || mA400mIsRampOpen == null) return false;
        try {
            return Boolean.TRUE.equals(mA400mIsRampOpen.invoke(vehicle));
        } catch (Throwable ignored) {
            return false;
        }
    }

    public static void setA400mRampOpen(VehicleEntity vehicle, boolean wantOpen) {
        if (!isA400m(vehicle) || mA400mToggleRamp == null || mA400mIsRampOpen == null) return;
        try {
            if (mA400mIsRampMoving != null && Boolean.TRUE.equals(mA400mIsRampMoving.invoke(vehicle))) {
                return;
            }
            boolean isOpen = Boolean.TRUE.equals(mA400mIsRampOpen.invoke(vehicle));
            if (isOpen != wantOpen) {
                mA400mToggleRamp.invoke(vehicle);
            }
        } catch (Throwable ignored) {
        }
    }

    public static void tryA400mDropCargo(VehicleEntity vehicle) {
        if (!isA400m(vehicle) || mA400mDropCargo == null) return;
        try {
            mA400mDropCargo.invoke(vehicle);
        } catch (Throwable ignored) {
        }
    }

    @Nullable
    public static UUID getUcavController(VehicleEntity vehicle) {
        if (!isUnmannedUcav(vehicle) || mVsrGetController == null) return null;
        try {
            Object v = mVsrGetController.invoke(vehicle);
            return v instanceof UUID u ? u : null;
        } catch (Throwable ignored) {
            return null;
        }
    }

    public static void setUcavController(VehicleEntity vehicle, @Nullable UUID id) {
        if (!isUnmannedUcav(vehicle) || mVsrSetController == null) return;
        try {
            mVsrSetController.invoke(vehicle, id);
        } catch (Throwable ignored) {
        }
    }

    public static void setUcavAim(VehicleEntity vehicle, Vec3 from, Vec3 dir) {
        if (!isUnmannedUcav(vehicle) || mVsrSetAim == null) return;
        try {
            mVsrSetAim.invoke(vehicle, from, dir);
        } catch (Throwable ignored) {
        }
    }

    public static boolean isEmittingRadar(ServerLevel level, @Nullable Entity target) {
        if (target == null) return false;
        resolve();
        if (mRwrEmitting != null) {
            try {
                if (mRwrEmitting.invoke(null, level, target.getStringUUID()) != null) {
                    return true;
                }
            } catch (Throwable ignored) {
            }
        }
        return target instanceof VehicleEntity v && isRadarVehicle(v) && isRadarDeployed(v);
    }

    @SuppressWarnings("unchecked")
    public static void setHarmTargetChoice(UUID pilotId, @Nullable String targetUuid) {
        resolve();
        if (fRwrArmChoice == null) return;
        try {
            Object raw = fRwrArmChoice.get(null);
            if (raw instanceof java.util.Map<?, ?> map) {
                java.util.Map<UUID, String> m = (java.util.Map<UUID, String>) map;
                if (targetUuid == null || targetUuid.isEmpty()) {
                    m.remove(pilotId);
                } else {
                    m.put(pilotId, targetUuid);
                }
            }
        } catch (Throwable ignored) {
        }
    }

    public static void clearHarmTargetChoice(UUID pilotId) {
        resolve();
        if (mRwrForget != null) {
            try {
                mRwrForget.invoke(null, pilotId);
                return;
            } catch (Throwable ignored) {
            }
        }
        setHarmTargetChoice(pilotId, null);
    }

    public static boolean isVlsDeployed(VehicleEntity vehicle) {
        if (!isVlsSam(vehicle) || mMambaIsDeployed == null) return false;
        try {
            return Boolean.TRUE.equals(mMambaIsDeployed.invoke(vehicle));
        } catch (Throwable ignored) {
            return false;
        }
    }

    public static boolean isVlsDrivingBlocked(VehicleEntity vehicle) {
        if (!isVlsSam(vehicle) || mMambaBlocksDriving == null) return false;
        try {
            return Boolean.TRUE.equals(mMambaBlocksDriving.invoke(vehicle));
        } catch (Throwable ignored) {
            return false;
        }
    }

    public static void requestVlsPackUp(VehicleEntity vehicle) {
        if (!isVlsSam(vehicle) || mMambaRequestPackUp == null) return;
        try {
            mMambaRequestPackUp.invoke(vehicle);
        } catch (Throwable ignored) {
        }
    }

    public static void syncVlsOwner(VehicleEntity vehicle, Mob crew) {
        if (!isVlsSam(vehicle) || fMambaOwner == null) return;
        UUID crewOwner = UnitCrewAdapter.getOwnerUuid(crew);
        if (crewOwner == null) return;
        try {
            if (fMambaOwner.get(vehicle) == null) {
                fMambaOwner.set(vehicle, crewOwner);
            }
        } catch (Throwable ignored) {
        }
    }

    @Nullable
    public static UUID getVlsOwnerUuid(Entity mamba) {
        if (!isVlsSam(mamba) || fMambaOwner == null) return null;
        try {
            Object v = fMambaOwner.get(mamba);
            return v instanceof UUID u ? u : null;
        } catch (Throwable ignored) {
            return null;
        }
    }

    public static int getRadarLockTargetId(VehicleEntity vehicle) {
        if (!isRadarVehicle(vehicle) || mRadarLockTarget == null) return -1;
        try {
            Object v = mRadarLockTarget.invoke(vehicle);
            return v instanceof Number n ? n.intValue() : -1;
        } catch (Throwable ignored) {
            return -1;
        }
    }

    public static boolean isRadarDeployed(VehicleEntity vehicle) {
        if (!isRadarVehicle(vehicle) || mRadarIsDeployed == null) return false;
        try {
            return Boolean.TRUE.equals(mRadarIsDeployed.invoke(vehicle));
        } catch (Throwable ignored) {
            return false;
        }
    }

    public static void setRadarDeployed(VehicleEntity vehicle, boolean deployed, @Nullable UUID activator) {
        if (!isRadarVehicle(vehicle) || mRadarSetDeployed == null) return;
        try {
            if (deployed && activator != null && fRadarActivator != null && fRadarActivator.get(vehicle) == null) {
                fRadarActivator.set(vehicle, activator);
            }
            mRadarSetDeployed.invoke(vehicle, deployed);
        } catch (Throwable ignored) {
        }
    }

    public static void lockRadarOnTarget(VehicleEntity vehicle, int entityId) {
        if (!isRadarVehicle(vehicle) || mRadarLock == null) return;
        try {
            mRadarLock.invoke(vehicle, entityId);
        } catch (Throwable ignored) {
        }
    }

    // Drives mobile radar trucks (mamba_radar / samp_t_ng): folds dish while moving,
    // deploys dish under open sky when stationary (linking owner player to MobileRadar),
    // and tracks the highest-priority hostile airborne contact.
    public static void tickRadarVehicleAi(VehicleEntity vehicle, Mob crew, boolean wantMoving) {
        if (!isRadarVehicle(vehicle) || vehicle.level().isClientSide()) return;
        boolean deployed = isRadarDeployed(vehicle);
        if (wantMoving) {
            if (deployed) {
                setRadarDeployed(vehicle, false, null);
            }
            if (vehicle.level() instanceof ServerLevel sl) {
                RadarDatalink.withdraw(sl, vehicle.getId());
            }
            return;
        }

        if (vehicle.tickCount % 20 != 0) return;

        UUID activator = UnitCrewAdapter.getOwnerUuid(crew);
        if (activator == null && vehicle.level() instanceof ServerLevel sl
                && UnitCrewAdapter.isFriendlyNpcFaction(crew)) {
            Player nearest = sl.getNearestPlayer(vehicle, 256.0D);
            if (nearest != null) {
                activator = nearest.getUUID();
            }
        }

        if (!deployed) {
            if (vehicle.getDeltaMovement().horizontalDistanceSqr() > 0.005D) return;
            if (vehicle.getEnergy() < 64_000) return;
            if (!hasClearRadarSky(vehicle)) return;
            setRadarDeployed(vehicle, true, activator);
            return;
        }

        if (activator != null && fRadarActivator != null) {
            try {
                if (fRadarActivator.get(vehicle) == null) {
                    fRadarActivator.set(vehicle, activator);
                }
            } catch (Throwable ignored) {
            }
        }

        if (mRadarLock == null) return;
        double range = readRadarRange(vehicle);
        List<Entity> airContacts = findSortedHostileAirForRadar(vehicle, crew, range);
        // Honor explicit commander radar lock-on (even against an ally aircraft!)
        Entity explicitLock = VehicleCrewCoordinator.resolveDesignatedTargetEntity(vehicle, crew);
        int explicitLockId = -1;
        if (explicitLock != null && RadarDatalink.isAirRadarContact(explicitLock)
                && vehicle.distanceToSqr(explicitLock) <= range * range) {
            airContacts = new java.util.ArrayList<>(airContacts);
            airContacts.remove(explicitLock);
            airContacts.add(0, explicitLock);
            explicitLockId = explicitLock.getId();
        }
        if (vehicle.level() instanceof ServerLevel sl) {
            RadarDatalink.publish(sl, vehicle, crew, range, airContacts, explicitLockId);
        }
        Entity bestAir = airContacts.isEmpty() ? null : airContacts.get(0);
        if (bestAir != null && vehicle.level() instanceof ServerLevel sl) {
            RadarDatalink.recordLockedTarget(sl, activator, bestAir);
        }
        try {
            int curLock = mRadarLockTarget != null ? ((Number) mRadarLockTarget.invoke(vehicle)).intValue() : -1;
            int wantId = bestAir != null ? bestAir.getId() : -1;
            if (wantId != curLock) {
                mRadarLock.invoke(vehicle, wantId);
                if (bestAir != null && activator != null && vehicle.level() instanceof ServerLevel sl) {
                    com.poseidon.sem_classsystem.world.AlertFeed.push(
                            sl, activator, "radar_lock_" + vehicle.getId() + "_" + wantId, 300L,
                            "[RADAR] Air contact: " + bestAir.getDisplayName().getString()
                                    + " [" + bestAir.getBlockX() + "," + bestAir.getBlockZ() + "]");
                }
            }
        } catch (Throwable ignored) {
        }
    }

    private static boolean hasClearRadarSky(VehicleEntity vehicle) {
        if (mRadarSkyOrigin == null || mRadarSkyClear == null) return true;
        try {
            Object origin = mRadarSkyOrigin.invoke(vehicle);
            if (origin instanceof Vec3 vec) {
                return Boolean.TRUE.equals(mRadarSkyClear.invoke(null, vehicle.level(), vec));
            }
        } catch (Throwable ignored) {
        }
        return true;
    }

    private static double readRadarRange(VehicleEntity vehicle) {
        double range = 256.0D;
        if (mRadarRange != null) {
            try {
                Object r = mRadarRange.invoke(vehicle);
                if (r instanceof Number n && n.doubleValue() > 0.0D) {
                    range = Math.min(640.0D, n.doubleValue());
                }
            } catch (Throwable ignored) {
            }
        }
        return range;
    }

    @Nullable
    public static UUID getRadarActivatorUuid(VehicleEntity vehicle) {
        if (!isRadarVehicle(vehicle)) return null;
        if (vehicle.getFirstPassenger() instanceof Player p) {
            return p.getUUID();
        }
        if (fRadarActivator != null) {
            try {
                Object v = fRadarActivator.get(vehicle);
                if (v instanceof UUID u) return u;
            } catch (Throwable ignored) {
            }
        }
        String last = vehicle.getLastDriverUUID();
        if (last != null && !last.isEmpty()) {
            try {
                return UUID.fromString(last);
            } catch (IllegalArgumentException ignored) {
            }
        }
        return null;
    }

    // Feeds RadarDatalink from player-deployed / unmanned UR radar trucks (no AI crew seated in seat 0),
    // so allied SBW/FCP/DragonRise AA batteries & allied fighters still get full datalink cueing.
    public static void tickUnmannedDeployedRadars(ServerLevel level, List<VehicleEntity> vehicles) {
        resolve();
        if (clsRadarVehicle == null) return;
        for (VehicleEntity v : vehicles) {
            if (!v.isAlive() || v.isWreck() || !isRadarVehicle(v)) continue;
            if (v.getFirstPassenger() instanceof Mob) continue; // AI-crewed radar handled by tickRadarVehicleAi
            if (!isRadarDeployed(v)) {
                RadarDatalink.withdraw(level, v.getId());
                continue;
            }
            UUID ownerUuid = getRadarActivatorUuid(v);
            Player ownerPlayer = ownerUuid != null ? level.getPlayerByUUID(ownerUuid) : null;
            double range = readRadarRange(v);
            AABB box = v.getBoundingBox().inflate(range, Math.max(320.0D, range), range);
            List<Entity> airContacts = level.getEntities((Entity) null, box,
                    e -> e != v && RadarDatalink.isAirRadarContact(e)
                            && !SbwAllyCompat.shouldUrAutoAaIgnore(v, ownerPlayer, e));
            if (airContacts.size() > 1) {
                airContacts.sort(java.util.Comparator.comparingDouble(v::distanceToSqr));
            }
            int lockId = getRadarLockTargetId(v);
            int explicitLockId = -1;
            if (lockId >= 0) {
                Entity locked = level.getEntity(lockId);
                if (locked != null && RadarDatalink.isAirRadarContact(locked)
                        && v.distanceToSqr(locked) <= range * range) {
                    airContacts = new java.util.ArrayList<>(airContacts);
                    airContacts.remove(locked);
                    airContacts.add(0, locked);
                    explicitLockId = locked.getId();
                    RadarDatalink.recordLockedTarget(level, ownerUuid, locked);
                }
            }
            RadarDatalink.publishFromVehicleRadar(level, v, ownerUuid, range, airContacts, explicitLockId);
        }
    }

    private static List<Entity> findSortedHostileAirForRadar(VehicleEntity vehicle, Mob crew, double range) {
        AABB box = vehicle.getBoundingBox().inflate(range, Math.max(320.0D, range), range);
        List<Entity> candidates = vehicle.level().getEntities((Entity) null, box,
                e -> e != vehicle && RadarDatalink.isAirRadarContact(e)
                        && VehicleWeapons.isValidAirDefenseTarget(crew, e));
        if (candidates.size() > 1) {
            candidates.sort(java.util.Comparator.comparingDouble(vehicle::distanceToSqr));
        }
        return candidates;
    }
}
