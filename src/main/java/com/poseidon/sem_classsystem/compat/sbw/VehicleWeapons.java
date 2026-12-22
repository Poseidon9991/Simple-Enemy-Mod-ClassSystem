package com.poseidon.sem_classsystem.compat.sbw;

import com.atsuishio.superbwarfare.data.gun.Ammo;
import com.atsuishio.superbwarfare.data.gun.AmmoConsumer;
import com.atsuishio.superbwarfare.data.gun.GunData;
import com.atsuishio.superbwarfare.data.gun.GunProp;
import com.atsuishio.superbwarfare.data.gun.ProjectileInfo;
import com.atsuishio.superbwarfare.data.gun.SeekWeaponInfo;
import com.atsuishio.superbwarfare.data.vehicle.subdata.SeatInfo;
import com.atsuishio.superbwarfare.entity.vehicle.DroneEntity;
import com.atsuishio.superbwarfare.entity.vehicle.base.ArtilleryEntity;
import com.atsuishio.superbwarfare.entity.vehicle.base.VehicleEntity;
import com.poseidon.sem_classsystem.world.DepotSavedData;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.FlyingMob;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.animal.FlyingAnimal;
import net.minecraft.world.entity.boss.enderdragon.EnderDragon;
import net.minecraft.world.entity.boss.wither.WitherBoss;
import net.minecraft.world.entity.monster.Blaze;
import net.minecraft.world.entity.monster.Vex;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;

import javax.annotation.Nullable;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Pattern;

// Seat weapon role classification & per-tick GunData cache for SBW / FCP / Ultima Ratio vehicles.
public final class VehicleWeapons {

    public static final int UNCLASSIFIED = -1;
    public static final int WEAPON_CANNON = 0;
    public static final int WEAPON_MG = 1;
    public static final int WEAPON_SPECIAL = 2;

    private static final Pattern MG_WORD = Pattern.compile("\\bmg\\b");

    private static final ThreadLocal<GunMapCache> GUN_MAP = ThreadLocal.withInitial(GunMapCache::new);

    private VehicleWeapons() {}

    private static final class GunMapCache {
        private int vehicleId = Integer.MIN_VALUE;
        private long gameTime = Long.MIN_VALUE;
        private Map<String, GunData> map;

        Map<String, GunData> mapFor(VehicleEntity vehicle) {
            int id = vehicle.getId();
            long time = vehicle.level().getGameTime();
            if (map == null || id != vehicleId || time != gameTime) {
                vehicleId = id;
                gameTime = time;
                map = vehicle.getGunDataMap();
            }
            return map;
        }
    }

    @Nullable
    public static GunData gunData(VehicleEntity vehicle, int seatIndex, int weaponIndex) {
        SeatInfo seat = vehicle.getSeat(seatIndex);
        if (seat == null || weaponIndex < 0 || weaponIndex >= seat.weapons().size()) {
            return null;
        }
        String key = seat.weapons().get(weaponIndex);
        Map<String, GunData> map = GUN_MAP.get().mapFor(vehicle);
        return map != null ? map.get(key) : null;
    }

    public static boolean controlsVehicleWeapon(Mob mob) {
        if (!(mob.getVehicle() instanceof VehicleEntity vehicle)) return false;
        int seat = vehicle.getSeatIndex(mob);
        if (seat < 0) return false;
        SeatInfo info = vehicle.getSeat(seat);
        return info != null && !info.weapons().isEmpty();
    }

    public static int classifySlot(VehicleEntity vehicle, int seatIndex, int weaponIndex) {
        SeatInfo seat = vehicle.getSeat(seatIndex);
        if (seat == null || weaponIndex < 0 || weaponIndex >= seat.weapons().size()) {
            return UNCLASSIFIED;
        }
        String key = seat.weapons().get(weaponIndex).toLowerCase(Locale.ROOT);
        GunData gun = gunData(vehicle, seatIndex, weaponIndex);
        if (gun == null) return UNCLASSIFIED;

        // Skip zero-velocity placeholder slots ("Empty"/"Nothing") to prevent NaN turret solver
        try {
            double vel = gun.get(GunProp.VELOCITY);
            if (vel <= 0.0D) return UNCLASSIFIED;
        } catch (Throwable ignored) {
        }

        String projId = "";
        try {
            ProjectileInfo pi = gun.get(GunProp.PROJECTILE);
            if (pi != null && pi.getId() != null) {
                projId = pi.getId().toString().toLowerCase(Locale.ROOT);
            }
        } catch (Throwable ignored) {
        }

        if (projId.contains("missile") || projId.contains("tow") || projId.contains("javelin")
                || projId.contains("igla") || projId.contains("kornet") || projId.contains("at3")
                || key.contains("atgm") || key.contains("tow") || key.contains("missile")) {
            return WEAPON_SPECIAL;
        }

        if (key.contains("cannon") || key.contains("autocannon") || key.contains("main")
                || projId.contains("cannon") || projId.contains("shell") || projId.contains("ap")
                || projId.contains("he")) {
            return WEAPON_CANNON;
        }

        Ammo ammoClass = null;
        try {
            List<AmmoConsumer> consumers = gun.get(GunProp.AMMO_CONSUMER);
            if (consumers != null && !consumers.isEmpty()) {
                ammoClass = gun.selectedAmmoConsumer(consumers).getPlayerAmmoType();
            }
        } catch (Throwable ignored) {
        }
        if (ammoClass == Ammo.RIFLE || ammoClass == Ammo.HANDGUN || ammoClass == Ammo.SHOTGUN
                || MG_WORD.matcher(key).find() || key.contains("coax") || key.contains("machinegun")
                || key.contains("hmg") || key.contains("minigun")) {
            return WEAPON_MG;
        }
        return WEAPON_CANNON;
    }

    public static int selectWeaponForTarget(VehicleEntity vehicle, int seatIndex,
                                            LivingEntity target, Mob crew) {
        return selectWeaponForEntity(vehicle, seatIndex, target, crew);
    }

    public static int selectWeaponForEntity(VehicleEntity vehicle, int seatIndex,
                                            Entity target, Mob crew) {
        SeatInfo seat = vehicle.getSeat(seatIndex);
        if (seat == null || seat.weapons().isEmpty()) return UNCLASSIFIED;

        boolean isAir = isAirEntity(target);
        boolean targetArmored = isArmoredTarget(target);
        double distSq = vehicle.distanceToSqr(target);

        int desiredRole;
        if (isAir) {
            desiredRole = WEAPON_SPECIAL;
        } else if (targetArmored) {
            desiredRole = WEAPON_SPECIAL;
        } else if (distSq <= 32.0D * 32.0D) {
            desiredRole = WEAPON_MG;
        } else {
            desiredRole = WEAPON_CANNON;
        }

        int bestSlot = -1;
        int bestRole = UNCLASSIFIED;
        int fallbackSlot = -1;
        int fallbackRole = UNCLASSIFIED;
        for (int i = 0; i < seat.weapons().size(); i++) {
            int role = classifySlot(vehicle, seatIndex, i);
            if (role == UNCLASSIFIED) continue;
            if (isAir && role == WEAPON_SPECIAL && isGroundOnlyMissile(vehicle, seatIndex, i)) {
                continue;
            }
            if (fallbackSlot < 0) {
                fallbackSlot = i;
                fallbackRole = role;
            }
            if (!hasAmmoForSlot(vehicle, seatIndex, i)) continue;
            if (role == desiredRole) {
                bestSlot = i;
                bestRole = role;
                break;
            }
            if (bestSlot < 0
                    || (isAir && role == WEAPON_CANNON && bestRole == WEAPON_MG)
                    || (targetArmored && role == WEAPON_CANNON && bestRole == WEAPON_MG)
                    || (!targetArmored && !isAir && role == WEAPON_CANNON && bestRole == WEAPON_SPECIAL)) {
                bestSlot = i;
                bestRole = role;
            }
        }
        if (bestSlot < 0 && fallbackSlot >= 0) {
            bestSlot = fallbackSlot;
            bestRole = fallbackRole;
        }

        if (bestSlot >= 0 && vehicle.getSelectedWeapon(seatIndex) != bestSlot) {
            vehicle.changeWeapon(seatIndex, bestSlot, false);
        }
        return bestRole;
    }

    private static boolean hasAmmoForSlot(VehicleEntity vehicle, int seatIndex, int weaponIndex) {
        GunData gun = gunData(vehicle, seatIndex, weaponIndex);
        if (gun == null) return false;
        try {
            if (gun.hasInfiniteBackupAmmo(vehicle)) return true;
            if (gun.ammo.get() > 0 || gun.virtualAmmo.get() > 0) return true;
            return gun.countBackupAmmo(vehicle) > 0
                    || gun.currentAvailableAmmo(vehicle) > 0
                    || vehicle.getAmmo(gun) > 0;
        } catch (Throwable ignored) {
            return true;
        }
    }

    public static int selectArtilleryWeapon(VehicleEntity vehicle, int seatIndex) {
        return selectArtilleryWeapon(vehicle, seatIndex, null, null, true);
    }

    public static int selectArtilleryWeapon(VehicleEntity vehicle, int seatIndex,
                                            @Nullable Mob crew, @Nullable Vec3 missionPos,
                                            boolean preferHighArc) {
        SeatInfo seat = vehicle.getSeat(seatIndex);
        if (seat == null || seat.weapons().isEmpty()) return UNCLASSIFIED;
        boolean hasPitchBounds = vehicle.getTurretMaxPitch() > vehicle.getTurretMinPitch();
        float minPitch = hasPitchBounds ? vehicle.getTurretMinPitch() : -89.0F;
        float maxPitch = hasPitchBounds ? vehicle.getTurretMaxPitch() : 89.0F;
        Vec3 shootPos = (missionPos != null && crew != null) ? vehicle.getShootPos(crew, 1.0F) : null;

        int bestSlot = -1;
        int bestRole = UNCLASSIFIED;
        int bestTier = -1;
        double bestElevScore = -Double.MAX_VALUE;
        for (int i = 0; i < seat.weapons().size(); i++) {
            int role = classifySlot(vehicle, seatIndex, i);
            if (role == UNCLASSIFIED || role == WEAPON_MG) continue;
            GunData gun = gunData(vehicle, seatIndex, i);
            if (gun == null) continue;
            boolean hasAmmo = hasAmmoForSlot(vehicle, seatIndex, i);
            boolean coordGuided = findCoordGuidedAmmoIndex(gun) >= 0 || hasSetCoordTargetMethod(vehicle);
            if (coordGuided) {
                bestSlot = i;
                bestRole = role;
                break;
            }
            int tier = hasAmmo ? 1 : 0;
            double elevScore = -Double.MAX_VALUE;
            if (missionPos != null && shootPos != null) {
                double vel = vehicle.getProjectileVelocity(gun);
                double grav = vehicle.getProjectileGravity(gun);
                try {
                    if (vel <= 0.0D) { Double v = gun.get(GunProp.VELOCITY); if (v != null) vel = v; }
                    if (grav <= 0.0D) { Double g = gun.get(GunProp.GRAVITY); if (g != null) grav = g; }
                } catch (Throwable ignored) {
                }
                if (grav <= 0.0D) grav = 0.05D;
                Vec3 sol = VehicleMissileAim.computeArtilleryAimVector(vehicle, shootPos, missionPos, vel, grav, preferHighArc);
                if (sol != null && sol.lengthSqr() > 1.0E-8D) {
                    double elevDeg = Math.toDegrees(Math.atan2(sol.y, Math.hypot(sol.x, sol.z)));
                    boolean reachable = elevDeg >= minPitch - 0.25D && elevDeg <= maxPitch + 0.25D;
                    boolean preferredArc = preferHighArc ? (elevDeg >= 45.0D) : (elevDeg < 45.0D);
                    elevScore = preferHighArc ? elevDeg : -elevDeg;
                    if (reachable && preferredArc) {
                        tier = hasAmmo ? 5 : 4;
                    } else if (reachable) {
                        tier = hasAmmo ? 3 : 2;
                    }
                }
            } else if (role == WEAPON_CANNON) {
                tier = hasAmmo ? 3 : 2;
            }
            if (bestSlot < 0 || tier > bestTier || (tier == bestTier && elevScore > bestElevScore)) {
                bestSlot = i;
                bestRole = role;
                bestTier = tier;
                bestElevScore = elevScore;
            }
        }
        if (bestSlot >= 0 && vehicle.getSelectedWeapon(seatIndex) != bestSlot) {
            vehicle.changeWeapon(seatIndex, bestSlot, false);
        }
        return bestRole;
    }

    private static boolean matchesShellMode(String ammoId, int wantMode) {
        String s = ammoId.toLowerCase(Locale.ROOT);
        return switch (wantMode) {
            case com.poseidon.sem_classsystem.item.ArtilleryRadioItem.SHELL_HE ->
                    s.endsWith("_he") || s.contains("shell_he") || s.contains("_he_") || s.contains("high_explosive");
            case com.poseidon.sem_classsystem.item.ArtilleryRadioItem.SHELL_AP ->
                    s.endsWith("_ap") || s.contains("shell_ap") || s.contains("_ap_") || s.contains("apfsds");
            case com.poseidon.sem_classsystem.item.ArtilleryRadioItem.SHELL_CM ->
                    s.endsWith("_cm") || s.contains("shell_cm") || s.contains("cluster");
            case com.poseidon.sem_classsystem.item.ArtilleryRadioItem.SHELL_WP ->
                    s.endsWith("_wp") || s.contains("shell_wp") || s.contains("phosphor") || s.contains("smoke");
            default -> false;
        };
    }

    private static void selectShellTypeForMission(VehicleEntity vehicle, @Nullable GunData gun, int shellMode) {
        if (gun == null) return;
        try {
            List<AmmoConsumer> consumers = gun.get(GunProp.AMMO_CONSUMER);
            if (consumers == null || consumers.size() <= 1) return;
            int want = shellMode == com.poseidon.sem_classsystem.item.ArtilleryRadioItem.SHELL_AUTO
                    ? com.poseidon.sem_classsystem.item.ArtilleryRadioItem.SHELL_HE
                    : shellMode;
            int orig = gun.selectedAmmoType.get();
            net.minecraftforge.items.IItemHandler fcpHold = null;
            if (FcpCompat.hasHold(vehicle)) {
                var hold = FcpCompat.getHold(vehicle);
                if (hold != null) {
                    fcpHold = new net.minecraftforge.items.wrapper.InvWrapper(hold);
                }
            }
            int targetIdx = -1;
            for (int i = 0; i < consumers.size(); i++) {
                AmmoConsumer c = consumers.get(i);
                String ammoStr = c != null && c.getAmmo() != null ? c.getAmmo() : "";
                if (!matchesShellMode(ammoStr, want)) continue;
                boolean stocked = false;
                if (i == orig && (gun.ammo.get() > 0 || gun.virtualAmmo.get() > 0)) {
                    stocked = true;
                } else {
                    boolean switched = false;
                    try {
                        if (i != orig) {
                            gun.selectedAmmoType.set(i);
                            switched = true;
                        }
                        stocked = gun.hasInfiniteBackupAmmo(vehicle)
                                || gun.countBackupAmmo(vehicle) > 0
                                || (fcpHold != null && gun.countBackupAmmo(fcpHold) > 0);
                    } finally {
                        if (switched) {
                            gun.selectedAmmoType.set(orig);
                        }
                    }
                }
                if (stocked) {
                    targetIdx = i;
                    break;
                }
            }
            if (targetIdx >= 0 && targetIdx != orig) {
                gun.changeAmmoConsumer(targetIdx, vehicle);
            }
        } catch (Throwable ignored) {
        }
    }

    private static boolean isGroundOnlyMissile(VehicleEntity vehicle, int seatIndex, int weaponIndex) {
        GunData gun = gunData(vehicle, seatIndex, weaponIndex);
        if (gun == null) return false;
        try {
            ProjectileInfo pi = gun.get(GunProp.PROJECTILE);
            if (pi != null && pi.getId() != null) {
                String pid = pi.getId().toString().toLowerCase(Locale.ROOT);
                return pid.contains("tow") || pid.contains("kornet") || pid.contains("at3")
                        || pid.contains("wire_guide") || pid.contains("javelin");
            }
        } catch (Throwable ignored) {
        }
        return false;
    }

    private static final String NBT_NEXT_ARTY_SHOT = "semcs_next_arty_shot";

    private static volatile java.lang.reflect.Method mInputBlockPos;
    private static volatile boolean inputBlockPosChecked = false;
    private static final java.util.Map<Class<?>, java.lang.reflect.Method> SET_COORD_TARGET_CACHE =
            new java.util.concurrent.ConcurrentHashMap<>();
    private static final java.lang.reflect.Method NO_METHOD_SENTINEL = Object.class.getMethods()[0];

    private static boolean isInputBlockPos(@Nullable SeekWeaponInfo info) {
        if (info == null) return false;
        if (!inputBlockPosChecked) {
            java.lang.reflect.Method found = null;
            try {
                found = SeekWeaponInfo.class.getMethod("getInputBlockPos");
            } catch (NoSuchMethodException ignored) {
            }
            mInputBlockPos = found;
            inputBlockPosChecked = true;
        }
        java.lang.reflect.Method m = mInputBlockPos;
        if (m == null) return false;
        try {
            return Boolean.TRUE.equals(m.invoke(info));
        } catch (Throwable ignored) {
            return false;
        }
    }

    private static boolean hasSetCoordTargetMethod(VehicleEntity vehicle) {
        java.lang.reflect.Method m = SET_COORD_TARGET_CACHE.computeIfAbsent(vehicle.getClass(), cls -> {
            try {
                return cls.getMethod("setCoordTarget", BlockPos.class);
            } catch (NoSuchMethodException ignored) {
                return NO_METHOD_SENTINEL;
            }
        });
        return m != NO_METHOD_SENTINEL;
    }

    private static boolean invokeSetCoordTarget(VehicleEntity vehicle, BlockPos pos) {
        if (!hasSetCoordTargetMethod(vehicle)) return false;
        java.lang.reflect.Method m = SET_COORD_TARGET_CACHE.get(vehicle.getClass());
        if (m == null || m == NO_METHOD_SENTINEL) return false;
        try {
            m.invoke(vehicle, pos);
            return true;
        } catch (Throwable ignored) {
            return false;
        }
    }

    // Finds ammo-type index whose override enables SBW InputBlockPos coordinate guidance
    // (e.g., Hades ammo 0, FCP HIMARS ammo 1 = gmlrs_coord). Returns -1 if not coordinate-guided.
    private static int findCoordGuidedAmmoIndex(GunData gun) {
        try {
            if (isInputBlockPos(gun.get(GunProp.SEEK_WEAPON_INFO))) {
                return gun.selectedAmmoType.get();
            }
            List<AmmoConsumer> consumers = gun.get(GunProp.AMMO_CONSUMER);
            if (consumers != null && consumers.size() > 1) {
                int orig = gun.selectedAmmoType.get();
                int found = -1;
                for (int i = 0; i < consumers.size(); i++) {
                    if (i == orig) continue;
                    gun.selectedAmmoType.set(i);
                    if (isInputBlockPos(gun.get(GunProp.SEEK_WEAPON_INFO))) {
                        found = i;
                        break;
                    }
                }
                gun.selectedAmmoType.set(orig);
                return found;
            }
        } catch (Throwable ignored) {
        }
        return -1;
    }

    private static final class ArtyStatsCacheEntry {
        final long expiresAt;
        final double minRange;
        final double maxRange;
        final boolean coordGuided;

        ArtyStatsCacheEntry(long expiresAt, double minRange, double maxRange, boolean coordGuided) {
            this.expiresAt = expiresAt;
            this.minRange = minRange;
            this.maxRange = maxRange;
            this.coordGuided = coordGuided;
        }
    }

    private static final ThreadLocal<java.util.HashMap<Integer, ArtyStatsCacheEntry>> ARTY_STATS_CACHE =
            ThreadLocal.withInitial(java.util.HashMap::new);

    private static ArtyStatsCacheEntry cachedArtyStats(VehicleEntity vehicle) {
        long now = vehicle.level().getGameTime();
        java.util.HashMap<Integer, ArtyStatsCacheEntry> map = ARTY_STATS_CACHE.get();
        ArtyStatsCacheEntry cur = map.get(vehicle.getId());
        if (cur != null && now < cur.expiresAt) {
            return cur;
        }
        if (map.size() > 256) {
            map.clear();
        }
        boolean coord = computeIsCoordGuidedArtillery(vehicle);
        double maxR = computeArtilleryMaxRangeUncached(vehicle);
        double minR = computeArtilleryMinRangeUncached(vehicle, maxR);
        ArtyStatsCacheEntry fresh = new ArtyStatsCacheEntry(now + 40L, minR, maxR, coord);
        map.put(vehicle.getId(), fresh);
        return fresh;
    }

    public static boolean isCoordGuidedArtillery(VehicleEntity vehicle) {
        return cachedArtyStats(vehicle).coordGuided;
    }

    private static boolean computeIsCoordGuidedArtillery(VehicleEntity vehicle) {
        if (hasSetCoordTargetMethod(vehicle)) return true;
        int seat = resolvePrimaryArtillerySeat(vehicle);
        if (seat < 0) return false;
        SeatInfo info = vehicle.getSeat(seat);
        if (info == null) return false;
        for (int w = 0; w < info.weapons().size(); w++) {
            GunData gun = gunData(vehicle, seat, w);
            if (gun != null && findCoordGuidedAmmoIndex(gun) >= 0) {
                return true;
            }
        }
        return false;
    }

    public static boolean isFixedVerticalLauncher(VehicleEntity vehicle) {
        return vehicle.getTurretTurnYSpeed() <= 0.01F && isCoordGuidedArtillery(vehicle);
    }

    // Returns true only when hull yaw must rotate to bring missionPos into turret traverse arc.
    // Fixed VLS (Hades) and wide-traverse turrets (Thundart, HIMARS, M109) stay immobile for accuracy/deployment.
    public static boolean needsHullFacingForArtillery(VehicleEntity vehicle, Vec3 missionPos) {
        if (isFixedVerticalLauncher(vehicle)) {
            return false;
        }
        float minYaw = vehicle.getTurretMinYaw();
        float maxYaw = vehicle.getTurretMaxYaw();
        if (maxYaw - minYaw >= 340.0F || (minYaw <= -175.0F && maxYaw >= 175.0F)) {
            return false;
        }
        Vec3 toTarget = missionPos.subtract(vehicle.position());
        if (toTarget.horizontalDistanceSqr() < 1.0D) return false;
        double targetYawDeg = Math.toDegrees(Math.atan2(-toTarget.x, toTarget.z));
        double relYaw = net.minecraft.util.Mth.wrapDegrees(targetYawDeg - vehicle.getYRot());
        double lo = minYaw + 18.0D;
        double hi = maxYaw - 18.0D;
        if (lo >= hi) {
            return Math.abs(relYaw) > 12.0D;
        }
        return relYaw < lo || relYaw > hi;
    }

    private static int resolvePrimaryArtillerySeat(VehicleEntity vehicle) {
        int maxSeats = Math.max(1, vehicle.getMaxPassengers());
        int turretSeat = vehicle.getTurretControllerIndex();
        if (turretSeat >= 0 && turretSeat < maxSeats && seatHasWeapon(vehicle, turretSeat)) {
            return turretSeat;
        }
        for (int s = 0; s < maxSeats; s++) {
            if (seatHasWeapon(vehicle, s)) return s;
        }
        return -1;
    }

    public static boolean tryAiFireArtillery(VehicleEntity vehicle, Mob crew, Vec3 launchDir,
                                             Vec3 targetPos, @Nullable java.util.UUID targetId,
                                             double coneDeg, double maxPitchErrDeg) {
        if (!vehicle.canShoot(crew)) return false;
        Vec3 actual = vehicle.getShootVec(crew, 1.0F);
        if (actual == null || actual.lengthSqr() < 1.0E-6D) {
            actual = vehicle.getBarrelVector(1.0F);
        }
        if (launchDir.lengthSqr() < 1.0E-6D || actual.lengthSqr() < 1.0E-6D) return false;
        Vec3 actualNorm = actual.normalize();
        Vec3 launchNorm = launchDir.normalize();
        double cos3d = actualNorm.dot(launchNorm);
        if (cos3d < Math.cos(Math.toRadians(coneDeg))) return false;
        double actualPitch = Math.toDegrees(Math.atan2(actualNorm.y, Math.hypot(actualNorm.x, actualNorm.z)));
        double launchPitch = Math.toDegrees(Math.atan2(launchNorm.y, Math.hypot(launchNorm.x, launchNorm.z)));
        if (Math.abs(actualPitch - launchPitch) > maxPitchErrDeg) return false;
        vehicle.vehicleShoot(crew, targetId, targetPos);
        return true;
    }

    // Shared radio-commanded indirect aim & fire routine for all artillery seats (driver, gunner, emplacement).
    public static boolean aimAndFireArtilleryMission(VehicleEntity vehicle, Mob crew, Vec3 missionPos) {
        int seat = vehicle.getSeatIndex(crew);
        if (seat < 0) return false;
        int turretCtrl = vehicle.getTurretControllerIndex();
        if (turretCtrl >= 0 && turretCtrl < vehicle.getMaxPassengers()
                && seat != turretCtrl && isSeatOccupied(vehicle, turretCtrl)) {
            return false;
        }
        if (!controlsVehicleWeapon(crew)) return false;

        Vec3 snapped = MortarSupport.snapMissionAutoYIfLoaded(crew);
        Vec3 baseMission = snapped != null ? snapped : missionPos;
        int shellMode = MortarSupport.getMissionShellMode(crew);
        boolean preferHighArc = MortarSupport.getMissionArcMode(crew) != com.poseidon.sem_classsystem.item.ArtilleryRadioItem.ARC_FLAT;
        Vec3 shotPos = MortarSupport.getOrRollMissionShotTarget(crew, baseMission);

        if (selectArtilleryWeapon(vehicle, seat, crew, shotPos, preferHighArc) == UNCLASSIFIED) return false;

        int weaponIdx = Math.max(0, vehicle.getSelectedWeapon(seat));
        GunData gun = gunData(vehicle, seat, weaponIdx);
        long now = vehicle.level().getGameTime();
        long nextShotTick = UnitCrewAdapter.data(crew).getLong(NBT_NEXT_ARTY_SHOT);

        // Path 1: Coordinate-input guided missile launchers (Ultima Ratio Hades, FCP HIMARS, etc.)
        int coordIdx = gun != null ? findCoordGuidedAmmoIndex(gun) : -1;
        if (coordIdx >= 0 || hasSetCoordTargetMethod(vehicle)) {
            if (gun != null && coordIdx >= 0 && gun.selectedAmmoType.get() != coordIdx) {
                gun.changeAmmoConsumer(coordIdx, vehicle);
            }
            BlockPos targetBlock = BlockPos.containing(shotPos);
            boolean himarsStyle = invokeSetCoordTarget(vehicle, targetBlock);
            if (himarsStyle) {
                // FCP HIMARS lays its pod at 20 deg toward coordTarget inside adjustTurretAngle(),
                // which SBW skips for Mob controllers - drive it explicitly every tick.
                vehicle.adjustTurretAngle();
                Vec3 horiz = shotPos.subtract(vehicle.position());
                double hLen = Math.hypot(horiz.x, horiz.z);
                if (hLen < 1.0D) return false;
                Vec3 layDir = new Vec3(horiz.x, Math.tan(Math.toRadians(20.0D)) * hLen, horiz.z).normalize();
                Vec3 lookPt = vehicle.position().add(layDir.scale(64.0D));
                crew.getLookControl().setLookAt(lookPt.x, lookPt.y, lookPt.z, 60.0F, 60.0F);
                if (now < nextShotTick || !vehicle.canShoot(crew)) return false;
                Vec3 barrel = vehicle.getBarrelVector(1.0F);
                if (barrel.lengthSqr() < 1.0E-6D) return false;
                double cos = barrel.normalize().dot(layDir);
                if (cos >= Math.cos(Math.toRadians(2.2D))) {
                    vehicle.vehicleShoot(crew, (java.util.UUID) null, shotPos);
                    UnitCrewAdapter.data(crew).putLong(NBT_NEXT_ARTY_SHOT, now + 60L);
                    MortarSupport.clearVehicleCachedShotTargets(crew);
                    MortarSupport.consumeFireMissionRound(crew);
                    return true;
                }
                return false;
            }

            // Fixed VLS (Hades) or rotating coordinate launcher without HimarsEntity lay logic
            if (vehicle.getTurretTurnYSpeed() > 0.01F) {
                Vec3 horiz = shotPos.subtract(vehicle.position());
                double hLen = Math.hypot(horiz.x, horiz.z);
                if (hLen < 1.0D) return false;
                double elevDeg = net.minecraft.util.Mth.clamp(25.0D, vehicle.getTurretMinPitch(), vehicle.getTurretMaxPitch());
                Vec3 layDir = new Vec3(horiz.x, Math.tan(Math.toRadians(elevDeg)) * hLen, horiz.z).normalize();
                vehicle.turretAutoAimFromVector(layDir);
                Vec3 lookPt = vehicle.position().add(layDir.scale(64.0D));
                crew.getLookControl().setLookAt(lookPt.x, lookPt.y, lookPt.z, 60.0F, 60.0F);
                if (now < nextShotTick || !vehicle.canShoot(crew)) return false;
                if (tryAiFireArtillery(vehicle, crew, layDir, shotPos, null, 2.5D, 2.0D)) {
                    int delay = readShootDelayTicks(gun);
                    UnitCrewAdapter.data(crew).putLong(NBT_NEXT_ARTY_SHOT, now + Math.max(24L, delay + 14L));
                    MortarSupport.clearVehicleCachedShotTargets(crew);
                    MortarSupport.consumeFireMissionRound(crew);
                    return true;
                }
                return false;
            }

            // Fixed vertical launch silo (Hades): MambaEntity.canShoot enforces full stabilizer/silo deploy.
            if (now < nextShotTick || !vehicle.canShoot(crew)) return false;
            int delay = readShootDelayTicks(gun);
            vehicle.vehicleShoot(crew, (java.util.UUID) null, shotPos);
            UnitCrewAdapter.data(crew).putLong(NBT_NEXT_ARTY_SHOT, now + Math.max(24L, delay + 14L));
            MortarSupport.clearVehicleCachedShotTargets(crew);
            MortarSupport.consumeFireMissionRound(crew);
            return true;
        }

        // Path 2: Ballistic indirect artillery (PLZ-05, Caesar, Thunder Dart, Ural Grad, M109, Msta, 2S31, Mortar vehicles)
        selectShellTypeForMission(vehicle, gun, shellMode);
        Vec3 shootPos = vehicle.getShootPos(crew, 1.0F);
        double vel = vehicle.getProjectileVelocity(crew);
        double grav = vehicle.getProjectileGravity(crew);
        if (gun != null) {
            try {
                if (vel <= 0.0D) vel = gun.get(GunProp.VELOCITY);
                if (grav <= 0.0D) grav = gun.get(GunProp.GRAVITY);
            } catch (Throwable ignored) {
            }
        }
        if (grav <= 0.0D) grav = 0.05D;
        Vec3 launch = VehicleMissileAim.computeArtilleryAimVector(vehicle, shootPos, shotPos, vel, grav, preferHighArc);
        if (launch == null) return false;

        if (vehicle instanceof ArtilleryEntity arty) {
            arty.setLockTurret(false);
            arty.setTargetPos(BlockPos.containing(shotPos));
        }
        vehicle.turretAutoAimFromVector(launch);
        Vec3 lookPt = shootPos.add(launch.normalize().scale(64.0D));
        crew.getLookControl().setLookAt(lookPt.x, lookPt.y, lookPt.z, 60.0F, 60.0F);

        if (now < nextShotTick) return false;
        // Tight 1.5 deg 3D / 1.0 deg pitch cone ensures slow launchers finish elevating to the exact arc
        if (tryAiFireArtillery(vehicle, crew, launch, shotPos, null, 1.5D, 1.0D)) {
            int delay = readShootDelayTicks(gun);
            if (delay > 0) {
                UnitCrewAdapter.data(crew).putLong(NBT_NEXT_ARTY_SHOT, now + delay + 2L);
            }
            MortarSupport.clearVehicleCachedShotTargets(crew);
            MortarSupport.consumeFireMissionRound(crew);
            return true;
        }
        return false;
    }

    private static volatile boolean shootDelayTimeResolved = false;
    private static volatile Object shootDelayTimeProp = null;

    @SuppressWarnings({"unchecked", "rawtypes"})
    private static int readShootDelayTicks(@Nullable GunData gun) {
        if (gun == null) return 0;
        int best = 0;
        try {
            Integer d = gun.get(GunProp.SHOOT_DELAY);
            if (d != null && d > best) best = d;
        } catch (Throwable ignored) {
        }
        try {
            if (!shootDelayTimeResolved) {
                Object found = null;
                try {
                    found = GunProp.class.getField("SHOOT_DELAY_TIME").get(null);
                } catch (Throwable ignored) {
                }
                shootDelayTimeProp = found;
                shootDelayTimeResolved = true;
            }
            if (shootDelayTimeProp instanceof GunProp prop) {
                Object val = gun.get(prop);
                if (val instanceof Number n && n.intValue() > best) {
                    best = n.intValue();
                }
            }
        } catch (Throwable ignored) {
        }
        return best;
    }

    public static void tryAiFireAssist(VehicleEntity vehicle, Mob crew, LivingEntity target, double coneDeg) {
        tryAiFireAtEntity(vehicle, crew, target, coneDeg);
    }

    public static void tryAiFireAtEntity(VehicleEntity vehicle, Mob crew, Entity target, double coneDeg) {
        Entity aimTarget = target.getVehicle() != null ? target.getVehicle() : target;
        Vec3 targetPos = aimTarget.getBoundingBox().getCenter();
        Vec3 lead = VehicleMissileAim.aimOverride(vehicle, crew, aimTarget);
        Vec3 alignDir = (lead != null && lead.lengthSqr() > 1.0E-4D)
                ? lead
                : targetPos.subtract(vehicle.getShootPos(crew, 1.0F));
        double effectiveCone = isAirEntity(aimTarget) ? Math.max(coneDeg, 14.0D) : coneDeg;
        tryAiFireAtPos(vehicle, crew, targetPos, alignDir, aimTarget.getUUID(), effectiveCone);
    }

    public static boolean tryAiFireAtPos(VehicleEntity vehicle, Mob crew, Vec3 targetPos,
                                         java.util.UUID targetId, double coneDeg) {
        Vec3 shootPos = vehicle.getShootPos(crew, 1.0F);
        return tryAiFireAtPos(vehicle, crew, targetPos, targetPos.subtract(shootPos), targetId, coneDeg);
    }

    private static boolean tryAiFireAtPos(VehicleEntity vehicle, Mob crew, Vec3 targetPos, Vec3 alignDir,
                                          java.util.UUID targetId, double coneDeg) {
        if (!vehicle.canShoot(crew)) return false;
        Vec3 barrel = vehicle.getShootVec(crew, 1.0F);
        if (alignDir.lengthSqr() < 1.0E-6D || barrel.lengthSqr() < 1.0E-6D) return false;
        if (HullClassifier.roleOf(vehicle) == HullClassifier.Role.ARTILLERY) {
            // Artillery fires on an elevated indirect arc: check horizontal azimuth alignment
            Vec3 bHoriz = new Vec3(barrel.x, 0.0D, barrel.z);
            Vec3 tHoriz = new Vec3(alignDir.x, 0.0D, alignDir.z);
            if (bHoriz.lengthSqr() < 1.0E-6D || tHoriz.lengthSqr() < 1.0E-6D) return false;
            double cosAz = bHoriz.normalize().dot(tHoriz.normalize());
            if (cosAz >= Math.cos(Math.toRadians(Math.max(12.0D, coneDeg)))) {
                vehicle.vehicleShoot(crew, targetId, targetPos);
                return true;
            }
            return false;
        }
        double cos = barrel.normalize().dot(alignDir.normalize());
        if (cos >= Math.cos(Math.toRadians(coneDeg))) {
            vehicle.vehicleShoot(crew, targetId, targetPos);
            return true;
        }
        return false;
    }

    public static boolean isArmoredTarget(@Nullable Entity target) {
        if (target == null) return false;
        Entity root = target.getVehicle() != null ? target.getVehicle() : target;
        return root instanceof VehicleEntity;
    }

    public static boolean isAirEntity(@Nullable Entity target) {
        if (target == null) return false;
        Entity root = target.getVehicle() != null ? target.getVehicle() : target;
        if (root instanceof DroneEntity) {
            return !root.isRemoved();
        }
        if (root instanceof VehicleEntity veh && !HullClassifier.isGroundHull(veh)) {
            return !veh.isWreck();
        }
        if (root instanceof LivingEntity le && SbwWeaponSupport.isAirTarget(le)) {
            return true;
        }
        return root instanceof FlyingMob
                || root instanceof FlyingAnimal
                || root instanceof WitherBoss
                || root instanceof EnderDragon
                || root instanceof Blaze
                || root instanceof Vex;
    }

    public static boolean isValidAirDefenseTarget(Mob gunner, @Nullable Entity target) {
        if (target == null || !target.isAlive() || target.isSpectator()) return false;
        if (target instanceof LivingEntity le) {
            return UnitCrewAdapter.isValidTarget(gunner, le);
        }
        if (target instanceof DroneEntity d) {
            if (d.isWreck()) return false;
            Mob pilot = DroneSupport.getAiPilot(d);
            if (pilot != null) {
                return UnitCrewAdapter.isValidTarget(gunner, pilot);
            }
            String ctrlStr = d.getEntityData().get(DroneEntity.CONTROLLER);
            if (ctrlStr != null && !ctrlStr.isEmpty() && !"none".equalsIgnoreCase(ctrlStr)
                    && gunner.level() instanceof ServerLevel sl) {
                try {
                    java.util.UUID ctrlUuid = java.util.UUID.fromString(ctrlStr);
                    java.util.UUID gunnerOwner = UnitCrewAdapter.getOwnerUuid(gunner);
                    if (gunnerOwner == null) return true;
                    return !DepotSavedData.canAccess(sl, gunnerOwner, ctrlUuid);
                } catch (IllegalArgumentException ignored) {
                }
            }
            return false;
        }
        if (target instanceof VehicleEntity airVeh && !HullClassifier.isGroundHull(airVeh) && !airVeh.isWreck()) {
            for (Entity p : airVeh.getPassengers()) {
                if (p instanceof LivingEntity le && UnitCrewAdapter.isValidTarget(gunner, le)) {
                    return true;
                }
            }
            return false;
        }
        return false;
    }

    @Nullable
    public static Entity resolveAirDefenseTarget(VehicleEntity vehicle, Mob gunner, double range,
                                                 @Nullable Entity currentTarget) {
        if (currentTarget != null && isValidAirDefenseTarget(gunner, currentTarget)
                && vehicle.distanceToSqr(currentTarget) <= range * range) {
            // Keep locked on air targets; yield ground targets immediately if aircraft enter range
            if (isAirEntity(currentTarget)) {
                return currentTarget;
            }
        }
        AABB box = vehicle.getBoundingBox().inflate(range, Math.max(96.0D, range * 0.75D), range);
        List<Entity> candidates = vehicle.level().getEntities((Entity) null, box,
                e -> e != vehicle && isValidAirDefenseTarget(gunner, e));
        Entity best = null;
        double bestScore = Double.MAX_VALUE;
        for (Entity cand : candidates) {
            double dSq = vehicle.distanceToSqr(cand);
            boolean air = isAirEntity(cand);
            if (!air && dSq > 64.0D * 64.0D) continue;
            double score = air
                    ? dSq * ((cand instanceof VehicleEntity || cand.getVehicle() instanceof VehicleEntity) ? 0.02D : 0.05D)
                    : dSq;
            if (score < bestScore) {
                bestScore = score;
                best = cand;
            }
        }
        if (best instanceof LivingEntity le) {
            gunner.setTarget(le);
        }
        return best;
    }

    public static boolean needsDepotResupply(VehicleEntity vehicle, float hpThresh, float powerThresh) {
        if (vehicle.getMaxHealth() > 0.0F && (vehicle.getHealth() / vehicle.getMaxHealth()) < hpThresh) {
            return true;
        }
        if (vehicle.hasEnergyStorage() && vehicle.getMaxEnergy() > 0
                && vehicle.getEnergy() < (int) (vehicle.getMaxEnergy() * powerThresh)) {
            return true;
        }
        return isVehicleLowAmmo(vehicle);
    }

    public static boolean isVehicleLowAmmo(VehicleEntity vehicle) {
        int maxSeats = Math.max(1, vehicle.getMaxPassengers());
        for (int s = 0; s < maxSeats; s++) {
            SeatInfo seat = vehicle.getSeat(s);
            if (seat == null || seat.weapons().isEmpty()) continue;
            for (int w = 0; w < seat.weapons().size(); w++) {
                int role = classifySlot(vehicle, s, w);
                if (role == UNCLASSIFIED || role == WEAPON_MG) continue;
                GunData gun = gunData(vehicle, s, w);
                if (gun == null) continue;
                try {
                    if (gun.hasInfiniteBackupAmmo(vehicle)) continue;
                    List<AmmoConsumer> consumers = gun.get(GunProp.AMMO_CONSUMER);
                    if (consumers == null || consumers.isEmpty()) continue;
                    int backup = gun.countBackupAmmo(vehicle);
                    if (backup > 0) continue;
                    int avail = gun.currentAvailableAmmo(vehicle);
                    Integer magObj = gun.get(GunProp.MAGAZINE);
                    int mag = magObj != null ? Math.max(1, magObj) : 1;
                    if (avail <= Math.max(1, mag / 2)) {
                        return true;
                    }
                } catch (Throwable ignored) {
                }
            }
        }
        return false;
    }

    public static double computeArtilleryMinRange(VehicleEntity vehicle) {
        return cachedArtyStats(vehicle).minRange;
    }

    private static double computeArtilleryMinRangeUncached(VehicleEntity vehicle, double maxRange) {
        double baseMin = com.poseidon.sem_classsystem.compat.sbw.ground.DriveVehicleGoal.ARTY_MIN_RANGE;
        int seat = resolvePrimaryArtillerySeat(vehicle);
        if (seat < 0) return baseMin;

        SeatInfo info = vehicle.getSeat(seat);
        if (info == null) return baseMin;
        double bestMin = Double.MAX_VALUE;
        for (int w = 0; w < info.weapons().size(); w++) {
            int role = classifySlot(vehicle, seat, w);
            if (role == UNCLASSIFIED || role == WEAPON_MG) continue;
            GunData gun = gunData(vehicle, seat, w);
            if (gun == null) continue;
            if (findCoordGuidedAmmoIndex(gun) >= 0 || hasSetCoordTargetMethod(vehicle)) {
                double blastSafe = baseMin;
                try {
                    Double radius = gun.get(GunProp.EXPLOSION_RADIUS);
                    if (radius != null && radius > 0.0D) {
                        blastSafe = Math.max(baseMin, radius * 1.8D);
                    }
                } catch (Throwable ignored) {
                }
                return Math.max(48.0D, blastSafe);
            }
            float minPitch = vehicle.getTurretMinPitch();
            float maxPitch = vehicle.getTurretMaxPitch();
            double slotMin = baseMin;
            if (minPitch > 0.5F && maxPitch > minPitch) {
                double vel = vehicle.getProjectileVelocity(gun);
                double grav = vehicle.getProjectileGravity(gun);
                if (vel <= 0.0D) {
                    try { Double v = gun.get(GunProp.VELOCITY); if (v != null) vel = v; } catch (Throwable ignored) {}
                }
                if (grav <= 0.0D) {
                    try { Double g = gun.get(GunProp.GRAVITY); if (g != null) grav = g; } catch (Throwable ignored) {}
                }
                if (vel > 0.0D && grav > 0.001D) {
                    double rMinPitch = (vel * vel * Math.sin(Math.toRadians(2.0D * minPitch))) / grav;
                    double rMaxPitch = maxPitch >= 45.0F
                            ? (vel * vel * Math.sin(Math.toRadians(2.0D * maxPitch))) / grav
                            : rMinPitch;
                    double physicalMin = Math.min(rMinPitch, rMaxPitch);
                    if (physicalMin > baseMin) {
                        slotMin = Math.min(maxRange - 10.0D, physicalMin * 0.96D);
                    }
                }
            }
            if (slotMin < bestMin) {
                bestMin = slotMin;
            }
        }
        return bestMin == Double.MAX_VALUE ? baseMin : bestMin;
    }

    public static double computeArtilleryMaxRange(VehicleEntity vehicle) {
        return cachedArtyStats(vehicle).maxRange;
    }

    private static double computeArtilleryMaxRangeUncached(VehicleEntity vehicle) {
        double fallback = com.poseidon.sem_classsystem.config.ClassSystemConfig.sbwArtilleryMaxRange();
        double bestVel = 0.0D;
        double bestGrav = 0.05D;
        double bestGuidedRange = 0.0D;

        int maxSeats = Math.max(1, vehicle.getMaxPassengers());
        int turretSeat = vehicle.getTurretControllerIndex();
        int[] checkOrder = new int[maxSeats + 1];
        int n = 0;
        if (turretSeat >= 0 && turretSeat < maxSeats) {
            checkOrder[n++] = turretSeat;
        }
        for (int s = 0; s < maxSeats; s++) {
            if (s != turretSeat) {
                checkOrder[n++] = s;
            }
        }

        for (int idx = 0; idx < n; idx++) {
            int s = checkOrder[idx];
            SeatInfo seat = vehicle.getSeat(s);
            if (seat == null || seat.weapons().isEmpty()) continue;
            for (int w = 0; w < seat.weapons().size(); w++) {
                int role = classifySlot(vehicle, s, w);
                if (role == UNCLASSIFIED || role == WEAPON_MG) continue;
                GunData gun = gunData(vehicle, s, w);
                if (gun == null) continue;
                try {
                    int coordIdx = findCoordGuidedAmmoIndex(gun);
                    if (coordIdx >= 0 || hasSetCoordTargetMethod(vehicle)) {
                        int orig = gun.selectedAmmoType.get();
                        boolean switched = false;
                        SeekWeaponInfo sw;
                        try {
                            if (coordIdx >= 0 && coordIdx != orig) {
                                gun.selectedAmmoType.set(coordIdx);
                                switched = true;
                            }
                            sw = gun.get(GunProp.SEEK_WEAPON_INFO);
                        } finally {
                            if (switched) {
                                gun.selectedAmmoType.set(orig);
                            }
                        }
                        double gr = sw != null && sw.getMaxGuidedRange() > 0.0D ? sw.getMaxGuidedRange() : 2000.0D;
                        bestGuidedRange = Math.max(bestGuidedRange, Math.min(2000.0D, Math.max(800.0D, gr)));
                        continue;
                    }
                    double vel = vehicle.getProjectileVelocity(gun);
                    double grav = vehicle.getProjectileGravity(gun);
                    if (vel <= 0.0D) {
                        Double velObj = gun.get(GunProp.VELOCITY);
                        vel = velObj != null ? velObj : 0.0D;
                    }
                    if (grav <= 0.0D) {
                        Double gravObj = gun.get(GunProp.GRAVITY);
                        grav = gravObj != null ? gravObj : 0.05D;
                    }
                    if (vel > bestVel) {
                        bestVel = vel;
                        bestGrav = grav;
                    }
                } catch (Throwable ignored) {
                }
            }
            if ((bestVel > 0.0D || bestGuidedRange > 0.0D) && s == turretSeat) {
                break;
            }
        }

        if (bestGuidedRange > 0.0D) {
            return bestGuidedRange;
        }
        if (bestVel <= 0.0D) {
            return fallback;
        }
        double effGrav = Math.max(0.005D, bestGrav);
        double maxElevSin = 1.0D;
        float maxP = vehicle.getTurretMaxPitch();
        float minP = vehicle.getTurretMinPitch();
        if (maxP > minP && maxP < 45.0F) {
            maxElevSin = Math.max(0.1D, Math.sin(Math.toRadians(2.0D * maxP)));
        }
        double ballistic = ((bestVel * bestVel) / effGrav) * maxElevSin;
        // 92% of level-ground ballistic limit keeps trajectories solvable over uneven terrain.
        double range = ballistic * 0.92D;
        return Math.max(80.0D, Math.min(2000.0D, range));
    }

    // Returns total available artillery ammo (loaded + backup + FCP hold), or -1 if infinite.
    public static int countArtilleryAmmo(VehicleEntity vehicle) {
        int maxSeats = Math.max(1, vehicle.getMaxPassengers());
        int turretSeat = vehicle.getTurretControllerIndex();
        int[] checkOrder = new int[maxSeats + 1];
        int n = 0;
        if (turretSeat >= 0 && turretSeat < maxSeats) {
            checkOrder[n++] = turretSeat;
        }
        for (int s = 0; s < maxSeats; s++) {
            if (s != turretSeat) {
                checkOrder[n++] = s;
            }
        }

        net.minecraftforge.items.IItemHandler fcpHoldInv = null;
        if (FcpCompat.hasHold(vehicle)) {
            var hold = FcpCompat.getHold(vehicle);
            if (hold != null) {
                fcpHoldInv = new net.minecraftforge.items.wrapper.InvWrapper(hold);
            }
        }

        int bestTotal = 0;
        for (int idx = 0; idx < n; idx++) {
            int s = checkOrder[idx];
            SeatInfo seat = vehicle.getSeat(s);
            if (seat == null || seat.weapons().isEmpty()) continue;
            for (int w = 0; w < seat.weapons().size(); w++) {
                int role = classifySlot(vehicle, s, w);
                if (role == UNCLASSIFIED || role == WEAPON_MG) continue;
                GunData gun = gunData(vehicle, s, w);
                if (gun == null) continue;
                try {
                    if (gun.hasInfiniteBackupAmmo(vehicle)) {
                        return -1;
                    }
                    int loaded = Math.max(0, gun.ammo.get()) + Math.max(0, gun.virtualAmmo.get());
                    int backup = Math.max(0, gun.countBackupAmmo(vehicle));
                    if (backup == 0 && fcpHoldInv != null) {
                        backup = Math.max(0, gun.countBackupAmmo(fcpHoldInv));
                    }
                    int direct = Math.max(0, gun.currentAvailableAmmo(vehicle));
                    int vehAmmo = Math.max(0, vehicle.getAmmo(gun));
                    int total = gun.useBackpackAmmo()
                            ? Math.max(backup, Math.max(direct, vehAmmo))
                            : Math.max(loaded + backup, Math.max(direct, vehAmmo));
                    if (total > bestTotal) {
                        bestTotal = total;
                    }
                } catch (Throwable ignored) {
                }
            }
            if (bestTotal > 0 && s == turretSeat) {
                return bestTotal;
            }
        }
        return bestTotal;
    }

    public record ArtilleryLoadStatus(int loadedRounds, int magCapacity, boolean readyToFire) {}

    public static ArtilleryLoadStatus inspectArtilleryLoadStatus(VehicleEntity vehicle, @Nullable Mob rep) {
        int seat = resolvePrimaryArtillerySeat(vehicle);
        if (seat < 0) return new ArtilleryLoadStatus(0, 1, false);
        SeatInfo info = vehicle.getSeat(seat);
        if (info == null) return new ArtilleryLoadStatus(0, 1, false);

        for (int w = 0; w < info.weapons().size(); w++) {
            int role = classifySlot(vehicle, seat, w);
            if (role == UNCLASSIFIED || role == WEAPON_MG) continue;
            GunData gun = gunData(vehicle, seat, w);
            if (gun == null) continue;
            int origAmmo = gun.selectedAmmoType.get();
            int coordIdx = findCoordGuidedAmmoIndex(gun);
            boolean switched = false;
            try {
                if (coordIdx >= 0 && coordIdx != origAmmo) {
                    gun.selectedAmmoType.set(coordIdx);
                    switched = true;
                }
                int loaded = Math.max(0, gun.ammo.get()) + Math.max(0, gun.virtualAmmo.get());
                if (gun.useBackpackAmmo()) {
                    loaded = Math.max(loaded, Math.max(0, vehicle.getAmmo(gun)));
                }
                Integer magObj = null;
                try {
                    magObj = gun.get(GunProp.MAGAZINE);
                } catch (Throwable ignored) {
                }
                int cap = (magObj != null && magObj > 0) ? magObj : Math.max(1, loaded);
                boolean reloading = gun.reloading();
                boolean ready = !reloading && (loaded > 0 || gun.hasInfiniteBackupAmmo(vehicle));
                return new ArtilleryLoadStatus(loaded, cap, ready);
            } catch (Throwable ignored) {
                return new ArtilleryLoadStatus(0, 1, false);
            } finally {
                if (switched) {
                    gun.selectedAmmoType.set(origAmmo);
                }
            }
        }
        return new ArtilleryLoadStatus(0, 1, false);
    }

    public static boolean isSeatOccupied(VehicleEntity vehicle, int seatIndex) {
        if (seatIndex < 0 || seatIndex >= vehicle.getMaxPassengers()) return true;
        List<Entity> ordered = vehicle.getOrderedPassengers();
        if (ordered != null && seatIndex < ordered.size()) {
            return ordered.get(seatIndex) != null;
        }
        for (Entity p : vehicle.getPassengers()) {
            if (vehicle.getSeatIndex(p) == seatIndex) {
                return true;
            }
        }
        return false;
    }

    public static boolean seatHasWeapon(VehicleEntity vehicle, int seatIndex) {
        SeatInfo seat = vehicle.getSeat(seatIndex);
        if (seat == null || seat.weapons().isEmpty()) return false;
        for (int w = 0; w < seat.weapons().size(); w++) {
            if (classifySlot(vehicle, seatIndex, w) != UNCLASSIFIED) {
                return true;
            }
        }
        return false;
    }

    public static boolean isCannonSeat(VehicleEntity vehicle, int seatIndex) {
        SeatInfo seat = vehicle.getSeat(seatIndex);
        if (seat == null || seat.weapons().isEmpty()) return false;
        int turretCtrl = vehicle.getTurretControllerIndex();
        boolean hasAnyWeapon = false;
        for (int w = 0; w < seat.weapons().size(); w++) {
            int role = classifySlot(vehicle, seatIndex, w);
            if (role == WEAPON_CANNON || role == WEAPON_SPECIAL) {
                return true;
            }
            if (role != UNCLASSIFIED) {
                hasAnyWeapon = true;
            }
        }
        return hasAnyWeapon && seatIndex == turretCtrl;
    }

    // Seat priority: 1st cannon/main weapon seat, 2nd driver seat (seat 0), 3rd passenger seat.
    // Helicopters keep pilot seat 0 first when unoccupied and the unit can fly.
    public static int pickPreferredSeat(VehicleEntity vehicle, Mob unit, int explicitSeat) {
        int maxSeats = Math.max(1, vehicle.getMaxPassengers());
        if (explicitSeat >= 0 && explicitSeat < maxSeats && !isSeatOccupied(vehicle, explicitSeat)) {
            return explicitSeat;
        }
        if (HullClassifier.isHelicopterHull(vehicle)
                && !isSeatOccupied(vehicle, 0)
                && UnitCrewAdapter.canFlyHelicopters(unit)) {
            return 0;
        }
        int bestSeat = -1;
        int bestTier = Integer.MAX_VALUE;
        int turretCtrl = vehicle.getTurretControllerIndex();
        for (int s = 0; s < maxSeats; s++) {
            if (isSeatOccupied(vehicle, s)) continue;
            int tier;
            if (isCannonSeat(vehicle, s)) {
                tier = (s == turretCtrl) ? 0 : 1;
            } else if (seatHasWeapon(vehicle, s)) {
                tier = 2;
            } else if (s == 0) {
                tier = 3;
            } else {
                tier = 4;
            }
            if (tier < bestTier) {
                bestTier = tier;
                bestSeat = s;
            }
        }
        return bestSeat;
    }
}
