package com.poseidon.sem_classsystem.compat.sbw;

import com.atsuishio.superbwarfare.data.gun.Ammo;
import com.atsuishio.superbwarfare.data.gun.AmmoConsumer;
import com.atsuishio.superbwarfare.data.gun.GunData;
import com.atsuishio.superbwarfare.data.gun.GunProp;
import com.atsuishio.superbwarfare.data.gun.ProjectileInfo;
import com.atsuishio.superbwarfare.data.gun.SeekWeaponInfo;
import com.atsuishio.superbwarfare.data.vehicle.subdata.SeatInfo;
import com.atsuishio.superbwarfare.entity.projectile.MissileProjectile;
import com.atsuishio.superbwarfare.entity.projectile.SwarmDroneEntity;
import com.atsuishio.superbwarfare.entity.vehicle.DroneEntity;
import com.atsuishio.superbwarfare.entity.vehicle.SodayoPickUpRocketEntity;
import com.atsuishio.superbwarfare.entity.vehicle.base.ArtilleryEntity;
import com.atsuishio.superbwarfare.entity.vehicle.base.VehicleEntity;
import com.atsuishio.superbwarfare.init.ModSounds;
import com.atsuishio.superbwarfare.item.projectile.MediumRocketItem;
import com.atsuishio.superbwarfare.tools.OBB;
import com.poseidon.sem_classsystem.item.ArtilleryRadioItem;
import com.poseidon.sem_classsystem.world.DepotSavedData;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.sounds.SoundSource;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.FlyingMob;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.animal.FlyingAnimal;
import net.minecraft.world.entity.boss.enderdragon.EnderDragon;
import net.minecraft.world.entity.boss.wither.WitherBoss;
import net.minecraft.world.entity.monster.Blaze;
import net.minecraft.world.entity.monster.Vex;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import net.minecraftforge.items.IItemHandler;
import net.minecraftforge.items.ItemHandlerHelper;

import javax.annotation.Nullable;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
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
    private static final java.util.Map<net.minecraft.world.entity.EntityType<?>, Boolean> SAM_ONLY_CACHE =
            new java.util.concurrent.ConcurrentHashMap<>();
    private static final java.util.Map<net.minecraft.world.entity.EntityType<?>, Double> AA_SEEK_CACHE =
            new java.util.concurrent.ConcurrentHashMap<>();

    private VehicleWeapons() {}

    private static final class GunMapCache {
        private long gameTime = Long.MIN_VALUE;
        @Nullable private net.minecraft.world.level.Level level;
        private final java.util.IdentityHashMap<VehicleEntity, Map<String, GunData>> byVehicle = new java.util.IdentityHashMap<>(16);

        Map<String, GunData> mapFor(VehicleEntity vehicle) {
            long time = vehicle.level().getGameTime();
            if (time != gameTime || vehicle.level() != level) {
                gameTime = time;
                level = vehicle.level();
                byVehicle.clear();
            }
            return byVehicle.computeIfAbsent(vehicle, VehicleEntity::getGunDataMap);
        }

        void evict(VehicleEntity vehicle) {
            byVehicle.remove(vehicle);
        }

        void clear() {
            gameTime = Long.MIN_VALUE;
            level = null;
            byVehicle.clear();
        }
    }

    // Commits a GunData mutation directly through SBW's VehicleEntity.modifyGunData(...) so changes
    // persist to SynchedEntityData (never silently dropped or duplicating shells on detached copies!),
    // and evicts this vehicle from the per-tick GUN_MAP cache.
    private static void modifyGunDataAndEvict(VehicleEntity vehicle, int seatIndex, int weaponIndex,
                                              java.util.function.Consumer<GunData> op) {
        try {
            vehicle.modifyGunData(seatIndex, weaponIndex, op);
        } finally {
            GUN_MAP.get().evict(vehicle);
        }
    }

    public static void clearThreadCaches() {
        GUN_MAP.get().clear();
        ARTY_STATS_CACHE.get().clear();
        SAM_ONLY_CACHE.clear();
        AA_SEEK_CACHE.clear();
    }

    public static boolean isCriticalHull(VehicleEntity v) {
        float hpFrac = v.getMaxHealth() > 0.0F ? v.getHealth() / v.getMaxHealth() : 1.0F;
        if (hpFrac <= com.poseidon.sem_classsystem.config.ClassSystemConfig.sbwVehicleBailoutHpFrac()) {
            return true;
        }
        return v.isOnFire() && hpFrac <= 0.35F;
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
                || projId.contains("aster") || projId.contains("fim_92") || projId.contains("9m336")
                || projId.contains("9m100") || projId.contains("sidewinder") || projId.contains("mica")
                || projId.contains("meteor") || projId.contains("agm") || projId.contains("hellfire")
                || projId.contains("kh_39") || projId.contains("kh39") || projId.contains("malyutka")
                || projId.contains("wire_guide") || projId.contains("scalp")
                || key.contains("atgm") || key.contains("tow") || key.contains("hellfire")
                || key.contains("missile") || key.contains("stinger") || key.contains("mistral")
                || key.contains("igla") || key.contains("sidewinder") || key.contains("scalp")) {
            return WEAPON_SPECIAL;
        }

        // Counter-drone / AA cannons that default to small_shell_gs (projId=superbwarfare:projectile)
        // but carry AA shell consumers (e.g. Ultima Ratio Serval LAD ARX30) stay WEAPON_CANNON.
        if (UltimaRatioCompat.isServalLad(vehicle) && key.contains("cannon")) {
            return WEAPON_CANNON;
        }

        // Check standard kinetic bullet MGs BEFORE generic "cannon" key fallback
        // (e.g. Littlebird minigun is named "Cannon" with projectile "superbwarfare:projectile",
        //  Huey door guns are "M134Left"/"M60Right" with "@HeavyAmmo").
        if (projId.equals("superbwarfare:projectile")
                || MG_WORD.matcher(key).find() || key.contains("coax") || key.contains("machinegun")
                || key.contains("hmg") || key.contains("minigun") || key.contains("m134")
                || key.contains("m60") || key.contains("dshk") || key.contains("pkt")
                || key.contains("kord") || key.contains("m240") || key.contains("m249")
                || key.contains("pkm") || key.contains("fn_mag")) {
            return WEAPON_MG;
        }

        if (key.contains("cannon") || key.contains("autocannon") || key.contains("main")
                || projId.contains("cannon") || projId.contains("shell") || projId.contains("ap")
                || projId.contains("he") || projId.contains("rocket") || projId.contains("bomb")
                || projId.contains("mk_8")) {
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
                || ammoClass == Ammo.HEAVY) {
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
        boolean isIncomingMissile = target instanceof MissileProjectile && !(target instanceof SwarmDroneEntity);
        boolean targetArmored = isArmoredTarget(target);
        boolean lightSoft = isLightSoftTarget(target);
        double distSq = vehicle.distanceToSqr(target);
        double targetAlt = isAir ? heightAboveGround(target) : 0.0D;

        int desiredRole;
        if (isIncomingMissile) {
            desiredRole = WEAPON_SPECIAL;
        } else if (isAir) {
            // Prefer SPAAG autocannon on close/low-altitude drones & helicopters; SAMs on high/distant aircraft.
            desiredRole = (distSq < 42.0D * 42.0D && !isSamOnlyVehicle(vehicle))
                    ? WEAPON_CANNON : WEAPON_SPECIAL;
        } else if (targetArmored) {
            desiredRole = WEAPON_SPECIAL;
        } else if (lightSoft && distSq <= 54.0D * 54.0D) {
            // Use coaxial/secondary MG on slimes, zombies, and light infantry instead of wasting main cannon shells
            desiredRole = WEAPON_MG;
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
            if (role == WEAPON_SPECIAL && isAaMissileSlot(vehicle, seatIndex, i)) {
                if (!isAir) continue; // Never waste SAM missiles on ground infantry/tanks
                if (!isIncomingMissile && !meetsSamMinHeight(gunData(vehicle, seatIndex, i), targetAlt)) {
                    continue;
                }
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
                    || (isAir && role == WEAPON_SPECIAL && bestRole == WEAPON_MG)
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
        if (bestSlot >= 0 && bestRole == WEAPON_CANNON) {
            selectSmartShellForEntity(vehicle, seatIndex, bestSlot, gunData(vehicle, seatIndex, bestSlot), target, crew, isAir);
        }
        return bestRole;
    }

    // Returns a private copy of GunData for read-only multi-ammo inspection so we NEVER mutate
    // a live entity's CompoundTag on the server thread while the client render thread reads it.
    private static GunData probeCopy(GunData gun) {
        try {
            return gun.copy();
        } catch (Throwable ignored) {
            return gun;
        }
    }

    public static boolean hasAmmoForSlot(VehicleEntity vehicle, int seatIndex, int weaponIndex) {
        GunData gun = gunData(vehicle, seatIndex, weaponIndex);
        if (gun == null) return false;
        try {
            if (gun.hasInfiniteBackupAmmo(vehicle)) return true;
            if (gun.ammo.get() > 0 || gun.virtualAmmo.get() > 0) return true;
            if (gun.countBackupAmmo(vehicle) > 0
                    || gun.currentAvailableAmmo(vehicle) > 0
                    || vehicle.getAmmo(gun) > 0) {
                return true;
            }
            net.minecraftforge.items.IItemHandler fcpHold = null;
            if (FcpCompat.hasHold(vehicle)) {
                var hold = FcpCompat.getHold(vehicle);
                if (hold != null) {
                    fcpHold = new net.minecraftforge.items.wrapper.InvWrapper(hold);
                    if (gun.countBackupAmmo(fcpHold) > 0) return true;
                }
            }
            List<AmmoConsumer> consumers = gun.get(GunProp.AMMO_CONSUMER);
            if (consumers != null && consumers.size() > 1) {
                int orig = gun.selectedAmmoType.get();
                GunData probe = probeCopy(gun);
                for (int i = 0; i < consumers.size(); i++) {
                    if (i == orig) continue;
                    probe.selectedAmmoType.set(i);
                    if (probe.countBackupAmmo(vehicle) > 0
                            || (fcpHold != null && probe.countBackupAmmo(fcpHold) > 0)) {
                        return true;
                    }
                }
            }
            return false;
        } catch (Throwable ignored) {
            return true;
        }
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
                int tier = hasAmmo ? 6 : 1;
                if (bestSlot < 0 || tier > bestTier) {
                    bestSlot = i;
                    bestRole = role;
                    bestTier = tier;
                }
                if (hasAmmo) break;
                continue;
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

    public static final int SHELL_AA = 99;
    private static final String NBT_NEXT_SHELL_SWAP = "semcs_next_shell_swap";
    private static final String NBT_LAST_SHELL_CAT = "semcs_last_shell_cat";

    public static boolean matchesShellMode(String ammoId, int wantMode) {
        String s = ammoId.toLowerCase(Locale.ROOT);
        return switch (wantMode) {
            case com.poseidon.sem_classsystem.item.ArtilleryRadioItem.SHELL_HE ->
                    s.endsWith("_he") || s.contains("shell_he") || s.contains("_he_")
                            || s.contains("high_explosive") || s.contains("small_rocket");
            case com.poseidon.sem_classsystem.item.ArtilleryRadioItem.SHELL_AP ->
                    s.endsWith("_ap") || s.contains("shell_ap") || s.contains("_ap_")
                            || s.contains("apfsds") || s.contains("sabot") || s.contains("heat");
            case com.poseidon.sem_classsystem.item.ArtilleryRadioItem.SHELL_CM ->
                    s.endsWith("_cm") || s.contains("shell_cm") || s.contains("cluster")
                            || s.endsWith("_gs") || s.contains("shell_gs")
                            || s.contains("grapeshot") || s.contains("canister")
                            || s.contains("shrapnel") || s.contains("flechette");
            case com.poseidon.sem_classsystem.item.ArtilleryRadioItem.SHELL_WP ->
                    s.endsWith("_wp") || s.contains("shell_wp") || s.contains("phosphor")
                            || s.contains("smoke") || s.contains("incendiary");
            case SHELL_AA ->
                    s.endsWith("_aa") || s.contains("shell_aa") || s.contains("_vt")
                            || s.contains("he_vt") || s.contains("prox") || s.contains("flak");
            default -> false;
        };
    }

    // Pure tactical shell decision:
    // - Air target -> AA
    // - Armored vehicle / heavy boss -> AP
    // - 3+ clustered enemies (no friendly danger-close) -> CM (Cluster / Grapeshot)
    // - Entrenched / roof-covered soft target (no friendly danger-close) -> WP (White Phosphorus)
    // - General / single soft target (slime, zombie, infantry, light truck) -> HE
    public static int choosePrimaryShellMode(boolean armored, int nearbyHostiles,
                                             boolean targetInCover, boolean friendlyNear,
                                             boolean isAir) {
        if (isAir) return SHELL_AA;
        if (armored) return ArtilleryRadioItem.SHELL_AP;
        if (!friendlyNear && nearbyHostiles >= 3) return ArtilleryRadioItem.SHELL_CM;
        if (!friendlyNear && targetInCover) return ArtilleryRadioItem.SHELL_WP;
        return ArtilleryRadioItem.SHELL_HE;
    }

    public static int[] tacticalShellPriority(boolean armored, int nearbyHostiles,
                                              boolean targetInCover, boolean friendlyNear,
                                              boolean isAir) {
        if (isAir) {
            return new int[]{SHELL_AA, ArtilleryRadioItem.SHELL_HE, ArtilleryRadioItem.SHELL_CM, ArtilleryRadioItem.SHELL_AP};
        }
        if (armored) {
            return new int[]{ArtilleryRadioItem.SHELL_AP, ArtilleryRadioItem.SHELL_HE,
                    ArtilleryRadioItem.SHELL_CM, ArtilleryRadioItem.SHELL_WP};
        }
        if (friendlyNear) {
            return new int[]{ArtilleryRadioItem.SHELL_HE, ArtilleryRadioItem.SHELL_AP};
        }
        if (nearbyHostiles >= 3) {
            return new int[]{ArtilleryRadioItem.SHELL_CM, ArtilleryRadioItem.SHELL_HE,
                    ArtilleryRadioItem.SHELL_WP, ArtilleryRadioItem.SHELL_AP};
        }
        if (targetInCover) {
            return new int[]{ArtilleryRadioItem.SHELL_WP, ArtilleryRadioItem.SHELL_HE,
                    ArtilleryRadioItem.SHELL_CM, ArtilleryRadioItem.SHELL_AP};
        }
        return new int[]{ArtilleryRadioItem.SHELL_HE, ArtilleryRadioItem.SHELL_CM,
                ArtilleryRadioItem.SHELL_WP, ArtilleryRadioItem.SHELL_AP};
    }

    public static int resolveAutoArtilleryShellMode(VehicleEntity vehicle, Mob crew, @Nullable Vec3 shotPos) {
        int[] prio = resolveAutoArtilleryShellPriority(vehicle, crew, shotPos);
        return prio.length > 0 ? prio[0] : ArtilleryRadioItem.SHELL_HE;
    }

    private static int[] resolveAutoArtilleryShellPriority(VehicleEntity vehicle, Mob crew, @Nullable Vec3 shotPos) {
        if (shotPos == null || !(vehicle.level() instanceof ServerLevel sl)
                || !sl.isLoaded(BlockPos.containing(shotPos))) {
            return new int[]{ArtilleryRadioItem.SHELL_HE, ArtilleryRadioItem.SHELL_CM,
                    ArtilleryRadioItem.SHELL_WP, ArtilleryRadioItem.SHELL_AP};
        }
        AABB area = new AABB(shotPos.x - 18.0D, shotPos.y - 10.0D, shotPos.z - 18.0D,
                shotPos.x + 18.0D, shotPos.y + 12.0D, shotPos.z + 18.0D);
        boolean hasHostileArmor = false;
        int hostileCount = 0;
        int coveredHostiles = 0;
        boolean friendlyNear = false;
        for (Entity e : sl.getEntities(vehicle, area, ent -> ent != null && ent.isAlive() && !ent.isSpectator())) {
            if (e instanceof VehicleEntity v && !v.isWreck()) {
                if (SbwAllyCompat.isFriendlyForSbw(crew, v)) {
                    if (v.distanceToSqr(shotPos) <= 14.0D * 14.0D) friendlyNear = true;
                } else if (isHeavyArmorForShell(v)) {
                    hasHostileArmor = true;
                }
                continue;
            }
            if (!(e instanceof LivingEntity le)) continue;
            if (SbwAllyCompat.isFriendlyForSbw(crew, le)) {
                if (le.distanceToSqr(shotPos) <= 14.0D * 14.0D) friendlyNear = true;
                continue;
            }
            if (!UnitCrewAdapter.isValidTarget(crew, le)) continue;
            hostileCount++;
            if (isHeavyArmorForShell(le)) {
                hasHostileArmor = true;
            }
            if (!sl.canSeeSky(le.blockPosition().above())) {
                coveredHostiles++;
            }
        }
        boolean inCover = coveredHostiles > 0 && coveredHostiles * 2 >= Math.max(1, hostileCount);
        return tacticalShellPriority(hasHostileArmor, hostileCount, inCover, friendlyNear, false);
    }

    private static void selectShellTypeForMission(VehicleEntity vehicle, int seatIndex, int weaponIndex,
                                                  @Nullable GunData gun,
                                                  Mob crew, int shellMode, @Nullable Vec3 shootPos,
                                                  @Nullable Vec3 shotPos, boolean preferHighArc) {
        if (gun == null) return;
        try {
            List<AmmoConsumer> consumers = gun.get(GunProp.AMMO_CONSUMER);
            if (consumers == null || consumers.size() <= 1) return;
            boolean explicitShell = shellMode != com.poseidon.sem_classsystem.item.ArtilleryRadioItem.SHELL_AUTO;
            int[] autoPrio = explicitShell ? null : resolveAutoArtilleryShellPriority(vehicle, crew, shotPos);
            int orig = gun.selectedAmmoType.get();
            net.minecraftforge.items.IItemHandler fcpHold = null;
            if (FcpCompat.hasHold(vehicle)) {
                var hold = FcpCompat.getHold(vehicle);
                if (hold != null) {
                    fcpHold = new net.minecraftforge.items.wrapper.InvWrapper(hold);
                }
            }
            boolean hasPitchBounds = vehicle.getTurretMaxPitch() > vehicle.getTurretMinPitch();
            float minPitch = hasPitchBounds ? vehicle.getTurretMinPitch() : -89.0F;
            float maxPitch = hasPitchBounds ? vehicle.getTurretMaxPitch() : 89.0F;

            int bestIdx = -1;
            int bestTier = -1;
            double bestElevScore = -Double.MAX_VALUE;
            GunData probe = probeCopy(gun);

            for (int i = 0; i < consumers.size(); i++) {
                AmmoConsumer c = consumers.get(i);
                String ammoStr = c != null && c.getAmmo() != null ? c.getAmmo() : "";
                int shellBonus = 0;
                if (explicitShell) {
                    if (!matchesShellMode(ammoStr, shellMode)) continue;
                    shellBonus = 40;
                } else {
                    for (int r = 0; r < autoPrio.length; r++) {
                        if (matchesShellMode(ammoStr, autoPrio[r])) {
                            shellBonus = (autoPrio.length - r) * 10;
                            break;
                        }
                    }
                }

                boolean stocked = false;
                double vel = 0.0D;
                double grav = 0.05D;
                GunData view = (i == orig) ? gun : probe;
                if (i != orig) {
                    probe.selectedAmmoType.set(i);
                }
                if (i == orig && (gun.ammo.get() > 0 || gun.virtualAmmo.get() > 0)) {
                    stocked = true;
                } else {
                    stocked = view.hasInfiniteBackupAmmo(vehicle)
                            || view.countBackupAmmo(vehicle) > 0
                            || (fcpHold != null && view.countBackupAmmo(fcpHold) > 0);
                }
                Double v = view.get(GunProp.VELOCITY);
                if (v != null && v > 0.0D) vel = v;
                Double g = view.get(GunProp.GRAVITY);
                if (g != null && g > 0.0D) grav = g;
                if (!stocked) continue;

                // Tier prioritizes: preferred shell match > reachable preferred arc > reachable any arc > stocked
                int tier = shellBonus + 1;
                double elevScore = -Double.MAX_VALUE;
                if (shootPos != null && shotPos != null && vel > 0.0D) {
                    Vec3 sol = VehicleMissileAim.computeArtilleryAimVector(
                            vehicle, shootPos, shotPos, vel, grav, preferHighArc);
                    if (sol != null && sol.lengthSqr() > 1.0E-8D) {
                        double elevDeg = Math.toDegrees(Math.atan2(sol.y, Math.hypot(sol.x, sol.z)));
                        boolean reachable = elevDeg >= minPitch - 0.25D && elevDeg <= maxPitch + 0.25D;
                        boolean preferredArc = preferHighArc ? (elevDeg >= 45.0D) : (elevDeg < 45.0D);
                        elevScore = preferHighArc ? elevDeg : -elevDeg;
                        if (reachable && preferredArc) {
                            tier = shellBonus + 5;
                        } else if (reachable) {
                            tier = shellBonus + 3;
                        }
                    }
                }
                if (bestIdx < 0 || tier > bestTier || (tier == bestTier && elevScore > bestElevScore)) {
                    bestIdx = i;
                    bestTier = tier;
                    bestElevScore = elevScore;
                }
            }
            if (bestIdx >= 0 && bestIdx != orig) {
                final int targetIdx = bestIdx;
                modifyGunDataAndEvict(vehicle, seatIndex, weaponIndex, d -> d.changeAmmoConsumer(targetIdx, vehicle));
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
    private static final String NBT_NEXT_SAM_SHOT = "semcs_next_sam_shot";
    private static final String NBT_NEXT_MG_SHOT = "semcs_next_mg_shot";
    private static final String NBT_SODAYO_RELOAD_AT = "semcs_sodayo_reload_at";
    private static final String NBT_TURRET_SETTLE_TICKS = "semcs_turret_settle";
    private static final int ARTILLERY_BARREL_SETTLE_TICKS = 5;
    private static final double MAX_ARTILLERY_SLEW_DEG = 1.15D;
    private static final double AI_MG_FIRE_RATE_SCALE = 0.35D; // 65% fire-rate reduction for AI vehicle/heli MGs
    private static final double MAX_ARTILLERY_RANGE = 5000.0D;

    public static boolean isAaMissileSlot(VehicleEntity vehicle, int seatIndex, int weaponIndex) {
        SeatInfo seat = vehicle.getSeat(seatIndex);
        if (seat == null || weaponIndex < 0 || weaponIndex >= seat.weapons().size()) return false;
        String key = seat.weapons().get(weaponIndex).toLowerCase(Locale.ROOT);
        GunData gun = gunData(vehicle, seatIndex, weaponIndex);
        // Check actual projectile & ammo consumers FIRST so misnamed ground missiles
        // (e.g. DragonRise tjgc "AAMissile" firing agm_65) and multi-role pylons (F-15E/J-16)
        // are not locked out of engaging ground targets.
        if (gun != null) {
            try {
                boolean hasGroundAmmo = false;
                boolean hasAaAmmo = false;
                List<AmmoConsumer> consumers = gun.get(GunProp.AMMO_CONSUMER);
                if (consumers != null) {
                    for (AmmoConsumer c : consumers) {
                        if (c == null || c.getAmmo() == null) continue;
                        String a = c.getAmmo().toLowerCase(Locale.ROOT);
                        if (a.contains("anti_air_missile")) hasAaAmmo = true;
                        else if (a.contains("anti_ground_missile") || a.contains("aerial_bomb")) hasGroundAmmo = true;
                    }
                }
                if (hasGroundAmmo && !hasAaAmmo) return false;
                if (hasAaAmmo && !hasGroundAmmo) return true;
                if (hasAaAmmo && hasGroundAmmo) return false;
                ProjectileInfo pi = gun.get(GunProp.PROJECTILE);
                if (pi != null && pi.getId() != null) {
                    String pid = pi.getId().toString().toLowerCase(Locale.ROOT);
                    if (pid.contains("agm_65") || pid.contains("kh_39") || pid.contains("wire_guide")
                            || pid.contains("tow") || pid.contains("kornet") || pid.contains("javelin")) {
                        return false;
                    }
                    if (pid.contains("fim_92") || pid.contains("igla") || pid.contains("9m336")
                            || pid.contains("9m100") || pid.contains("aster_30") || pid.contains("sidewinder")
                            || pid.contains("mica") || pid.contains("meteor") || pid.contains("aim_9")
                            || pid.contains("aim9") || pid.contains("aim_120") || pid.contains("amraam")
                            || pid.contains("pl_10") || pid.contains("pl_12") || pid.contains("pl_15")
                            || pid.contains("r_73") || pid.contains("r_77") || pid.contains("iris_t")
                            || pid.contains("stinger") || pid.contains("mistral")) {
                        return true;
                    }
                }
            } catch (Throwable ignored) {
            }
        }
        return key.contains("stinger") || key.contains("mistral") || key.contains("igla")
                || key.contains("sidewinder") || key.contains("fim") || key.contains("aamissile")
                || key.equals("aam") || key.contains("aim9") || key.contains("aim_9")
                || key.contains("aim120") || key.contains("aim_120") || key.contains("amraam")
                || key.contains("mica") || key.contains("meteor") || key.contains("iris")
                || key.contains("pl10") || key.contains("pl_10") || key.contains("pl12")
                || key.contains("pl_12") || key.contains("pl15") || key.contains("pl_15")
                || key.contains("r73") || key.contains("r_73") || key.contains("r77")
                || key.contains("r_77") || key.contains("r27") || key.contains("r_27")
                || key.contains("aa_missile") || key.contains("magic") || key.contains("sparrow");
    }

    public static boolean isSamOnlyVehicle(VehicleEntity vehicle) {
        if (UltimaRatioCompat.isVlsSam(vehicle)) return true;
        return SAM_ONLY_CACHE.computeIfAbsent(vehicle.getType(), t -> {
            int maxSeats = Math.max(1, vehicle.getMaxPassengers());
            boolean hasAnyWeapon = false;
            for (int s = 0; s < maxSeats; s++) {
                SeatInfo seat = vehicle.getSeat(s);
                if (seat == null || seat.weapons().isEmpty()) continue;
                for (int w = 0; w < seat.weapons().size(); w++) {
                    int role = classifySlot(vehicle, s, w);
                    if (role == UNCLASSIFIED) continue;
                    hasAnyWeapon = true;
                    if (!isAaMissileSlot(vehicle, s, w)) {
                        return false;
                    }
                }
            }
            return hasAnyWeapon;
        });
    }

    public static double computeAaEngageRange(VehicleEntity vehicle) {
        double base = com.poseidon.sem_classsystem.config.ClassSystemConfig.sbwAaRange();
        double bestSeek = AA_SEEK_CACHE.computeIfAbsent(vehicle.getType(), t -> {
            double best = 0.0D;
            int maxSeats = Math.max(1, vehicle.getMaxPassengers());
            for (int s = 0; s < maxSeats; s++) {
                SeatInfo seat = vehicle.getSeat(s);
                if (seat == null || seat.weapons().isEmpty()) continue;
                for (int w = 0; w < seat.weapons().size(); w++) {
                    if (!isAaMissileSlot(vehicle, s, w)) continue;
                    GunData gun = gunData(vehicle, s, w);
                    if (gun == null) continue;
                    try {
                        SeekWeaponInfo sw = gun.get(GunProp.SEEK_WEAPON_INFO);
                        if (sw != null && sw.getSeekRange() > best) {
                            best = sw.getSeekRange();
                        }
                    } catch (Throwable ignored) {
                    }
                }
            }
            return best;
        });
        if (bestSeek <= 0.0D) {
            // Optical-only AA guns (e.g. Ural-4320 ZU-23, ZU-23 emplacement, Bofors) have NO air radar:
            // restrict self-acquisition to realistic visual sighting range (<= 96m).
            return HullClassifier.hasOwnAirRadar(vehicle) ? base : Math.min(base, 96.0D);
        }
        double cap = UltimaRatioCompat.isVlsSam(vehicle) ? 640.0D : 384.0D;
        return Math.max(base, Math.min(cap, bestSeek));
    }

    public static double heightAboveGround(Entity entity) {
        if (entity == null) return 0.0D;
        Entity root = entity.getVehicle() != null ? entity.getVehicle() : entity;
        if (root.onGround()) return 0.0D;
        BlockPos base = root.blockPosition();
        net.minecraft.world.level.Level lvl = root.level();
        int minY = lvl.getMinBuildHeight();
        for (int dy = 1; dy <= 64; dy++) {
            int y = base.getY() - dy;
            if (y < minY) return dy;
            if (!lvl.getBlockState(base.below(dy)).isAir()) {
                return dy;
            }
        }
        return 64.0D;
    }

    private static boolean meetsSamMinHeight(@Nullable GunData gun, double heightAboveGround) {
        if (gun == null) return true;
        try {
            SeekWeaponInfo sw = gun.get(GunProp.SEEK_WEAPON_INFO);
            if (sw != null) {
                double minH = sw.getMinTargetHeight();
                if (minH > 0.0D) {
                    // Slight 2-block margin matches low-hovering helicopters engaging near threshold
                    return heightAboveGround >= Math.max(4.0D, minH - 2.0D);
                }
            }
        } catch (Throwable ignored) {
        }
        return true;
    }

    public static boolean canPitchReachTarget(VehicleEntity vehicle, int seatIndex, Vec3 targetPos) {
        if (UltimaRatioCompat.isVlsSam(vehicle)) return true;
        SeatInfo seat = vehicle.getSeat(seatIndex);
        float minP = -89.0F;
        float maxP = 89.0F;
        if (seat != null && seat.getMaxPitch() > seat.getMinPitch()) {
            minP = seat.getMinPitch();
            maxP = seat.getMaxPitch();
        } else if (vehicle.getTurretMaxPitch() > vehicle.getTurretMinPitch()) {
            minP = vehicle.getTurretMinPitch();
            maxP = vehicle.getTurretMaxPitch();
        }
        Vec3 from = vehicle.position().add(0.0D, vehicle.getBbHeight() * 0.75D, 0.0D);
        Vec3 diff = targetPos.subtract(from);
        double horiz = Math.hypot(diff.x, diff.z);
        if (horiz < 1.0E-3D) return maxP >= 80.0F;
        double elevDeg = Math.toDegrees(Math.atan2(diff.y, horiz));
        return elevDeg >= (minP - 2.0D) && elevDeg <= (maxP + 2.0D);
    }

    private static boolean isConsumerStocked(VehicleEntity vehicle, GunData gun, GunData probe,
                                             int idx, int orig,
                                             @Nullable net.minecraftforge.items.IItemHandler fcpHold) {
        if (idx == orig && (gun.ammo.get() > 0 || gun.virtualAmmo.get() > 0)) {
            return true;
        }
        GunData view = (idx == orig) ? gun : probe;
        boolean restore = (idx != orig && view == gun);
        if (idx != orig) {
            view.selectedAmmoType.set(idx);
        }
        try {
            return view.hasInfiniteBackupAmmo(vehicle)
                    || view.countBackupAmmo(vehicle) > 0
                    || (fcpHold != null && view.countBackupAmmo(fcpHold) > 0);
        } finally {
            if (restore) {
                view.selectedAmmoType.set(orig);
            }
        }
    }

    private static void selectSmartShellForEntity(VehicleEntity vehicle, int seatIndex, int weaponIndex,
                                                  @Nullable GunData gun,
                                                  Entity target, Mob crew, boolean isAir) {
        if (gun == null || target == null) return;
        try {
            List<AmmoConsumer> consumers = gun.get(GunProp.AMMO_CONSUMER);
            if (consumers == null || consumers.size() <= 1) return;
            int orig = gun.selectedAmmoType.get();
            net.minecraftforge.items.IItemHandler fcpHold = null;
            if (FcpCompat.hasHold(vehicle)) {
                var hold = FcpCompat.getHold(vehicle);
                if (hold != null) {
                    fcpHold = new net.minecraftforge.items.wrapper.InvWrapper(hold);
                }
            }

            boolean armored = !isAir && isHeavyArmorForShell(target);
            int cat = isAir ? 2 : (armored ? 1 : 0);
            long now = vehicle.level().getGameTime();
            var vTag = vehicle.getPersistentData();
            long nextSwap = vTag.getLong(NBT_NEXT_SHELL_SWAP);
            int lastCat = vTag.contains(NBT_LAST_SHELL_CAT) ? vTag.getInt(NBT_LAST_SHELL_CAT) : -1;
            GunData probe = probeCopy(gun);
            boolean curStocked = orig >= 0 && orig < consumers.size()
                    && isConsumerStocked(vehicle, gun, probe, orig, orig, fcpHold);
            if (curStocked && cat == lastCat && now < nextSwap) {
                return;
            }

            int nearbyHostiles = target instanceof LivingEntity ? 1 : 0;
            boolean friendlyNear = false;
            boolean targetInCover = false;
            if (!isAir && !armored) {
                targetInCover = !vehicle.level().canSeeSky(target.blockPosition().above());
                AABB scan = target.getBoundingBox().inflate(8.0D);
                for (LivingEntity e : vehicle.level().getEntitiesOfClass(LivingEntity.class, scan,
                        le -> le != null && le.isAlive() && !le.isSpectator() && le != target && le != crew)) {
                    if (SbwAllyCompat.isFriendlyForSbw(crew, e)) {
                        if (e.distanceToSqr(target) <= 6.5D * 6.5D) {
                            friendlyNear = true;
                        }
                    } else if (UnitCrewAdapter.isValidTarget(crew, e)) {
                        nearbyHostiles++;
                    }
                }
            }

            int[] prio = tacticalShellPriority(armored, nearbyHostiles, targetInCover, friendlyNear, isAir);
            int bestIdx = -1;
            outer:
            for (int want : prio) {
                for (int i = 0; i < consumers.size(); i++) {
                    AmmoConsumer c = consumers.get(i);
                    String ammoStr = c != null && c.getAmmo() != null ? c.getAmmo() : "";
                    if (!matchesShellMode(ammoStr, want)) continue;
                    if (isConsumerStocked(vehicle, gun, probe, i, orig, fcpHold)) {
                        bestIdx = i;
                        break outer;
                    }
                }
            }
            vTag.putInt(NBT_LAST_SHELL_CAT, cat);
            vTag.putLong(NBT_NEXT_SHELL_SWAP, now + 30L);
            if (bestIdx >= 0 && bestIdx != orig) {
                final int targetIdx = bestIdx;
                modifyGunDataAndEvict(vehicle, seatIndex, weaponIndex, d -> d.changeAmmoConsumer(targetIdx, vehicle));
            }
        } catch (Throwable ignored) {
        }
    }

    public static boolean hasCoordTargetSupport(VehicleEntity vehicle) {
        return hasSetCoordTargetMethod(vehicle);
    }

    // Throttles AI-controlled vehicle/helicopter machine guns by 65% (35% effective RPM).
    // Tank cannons, autocannons, artillery, rockets, missiles, and human players are never throttled.
    public static boolean shouldThrottleAiMgShot(VehicleEntity vehicle, @Nullable LivingEntity shooter,
                                                 @Nullable String weaponName) {
        if (!(shooter instanceof Mob mob) || !UnitCrewAdapter.isCrewCapable(mob)) return false;
        // Fixed-wing aircraft have short 1-2s strafing windows: keep aircraft nose guns at full RPM
        if (HullClassifier.isAirplaneHull(vehicle)) return false;
        int seat = vehicle.getSeatIndex(mob);
        if (seat < 0) return false;
        SeatInfo info = vehicle.getSeat(seat);
        if (info == null || info.weapons().isEmpty()) return false;

        int weaponIdx = -1;
        if (weaponName != null && !weaponName.isEmpty()) {
            for (int i = 0; i < info.weapons().size(); i++) {
                if (weaponName.equals(info.weapons().get(i))) {
                    weaponIdx = i;
                    break;
                }
            }
        } else {
            weaponIdx = Math.max(0, vehicle.getSelectedWeapon(seat));
        }
        if (weaponIdx < 0 || weaponIdx >= info.weapons().size()) return false;
        if (classifySlot(vehicle, seat, weaponIdx) != WEAPON_MG) return false;

        GunData gun = gunData(vehicle, seat, weaponIdx);
        double rpm = 600.0D;
        if (gun != null) {
            try {
                Integer r = gun.get(GunProp.RPM);
                if (r != null && r > 0) rpm = r.doubleValue();
            } catch (Throwable ignored) {
            }
        }
        double baseTicks = 1200.0D / Math.max(60.0D, rpm);
        long nerfedInterval = Math.max(3L, Math.round(baseTicks / AI_MG_FIRE_RATE_SCALE));
        long now = vehicle.level().getGameTime();
        long nextAllowed = UnitCrewAdapter.data(mob).getLong(NBT_NEXT_MG_SHOT);
        if (now < nextAllowed) {
            return true;
        }
        UnitCrewAdapter.data(mob).putLong(NBT_NEXT_MG_SHOT, now + nerfedInterval);
        return false;
    }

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
                GunData probe = probeCopy(gun);
                for (int i = 0; i < consumers.size(); i++) {
                    if (i == orig) continue;
                    probe.selectedAmmoType.set(i);
                    if (isInputBlockPos(probe.get(GunProp.SEEK_WEAPON_INFO))) {
                        return i;
                    }
                }
            }
        } catch (Throwable ignored) {
        }
        return -1;
    }

    private static final class ArtyStatsCacheEntry {
        final long createdAt;
        final long expiresAt;
        final double minRange;
        final double maxRange;
        final boolean coordGuided;

        ArtyStatsCacheEntry(long createdAt, long expiresAt, double minRange, double maxRange, boolean coordGuided) {
            this.createdAt = createdAt;
            this.expiresAt = expiresAt;
            this.minRange = minRange;
            this.maxRange = maxRange;
            this.coordGuided = coordGuided;
        }
    }

    private static final ThreadLocal<java.util.WeakHashMap<VehicleEntity, ArtyStatsCacheEntry>> ARTY_STATS_CACHE =
            ThreadLocal.withInitial(java.util.WeakHashMap::new);

    private static ArtyStatsCacheEntry cachedArtyStats(VehicleEntity vehicle) {
        long now = vehicle.level().getGameTime();
        java.util.WeakHashMap<VehicleEntity, ArtyStatsCacheEntry> map = ARTY_STATS_CACHE.get();
        ArtyStatsCacheEntry cur = map.get(vehicle);
        if (cur != null && now >= cur.createdAt && now < cur.expiresAt) {
            return cur;
        }
        if (map.size() > 256) {
            map.clear();
        }
        boolean coord = computeIsCoordGuidedArtillery(vehicle);
        double maxR = computeArtilleryMaxRangeUncached(vehicle);
        double minR = computeArtilleryMinRangeUncached(vehicle, maxR);
        ArtyStatsCacheEntry fresh = new ArtyStatsCacheEntry(now, now + 40L, minR, maxR, coord);
        map.put(vehicle, fresh);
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

    public static boolean isTurretSettledForArtillery(double cos3d, double pitchErrDeg,
                                                      double coneDeg, double maxPitchErrDeg,
                                                      double yawSlewDeg, double pitchSlewDeg) {
        if (cos3d < Math.cos(Math.toRadians(coneDeg))) return false;
        if (Math.abs(pitchErrDeg) > maxPitchErrDeg) return false;
        return Math.abs(yawSlewDeg) <= MAX_ARTILLERY_SLEW_DEG
                && Math.abs(pitchSlewDeg) <= MAX_ARTILLERY_SLEW_DEG;
    }

    private static void syncTurretToTrackingClients(VehicleEntity vehicle, boolean force) {
        if (!(vehicle.level() instanceof ServerLevel)) return;
        float yRot = vehicle.getTurretYRot();
        float xRot = vehicle.getTurretXRot();
        boolean slewing = Math.abs(net.minecraft.util.Mth.degreesDifference(vehicle.getTurretYRotO(), yRot)) > 0.05F
                || Math.abs(xRot - vehicle.getTurretXRotO()) > 0.05F;
        if (!force && !slewing && (vehicle.level().getGameTime() % 4L) != 0L) {
            return;
        }
        com.poseidon.sem_classsystem.network.SemcsNetwork.CHANNEL.send(
                net.minecraftforge.network.PacketDistributor.TRACKING_ENTITY.with(() -> vehicle),
                new com.poseidon.sem_classsystem.network.PacketSyncVehicleTurret(
                        vehicle.getId(), yRot, xRot, vehicle.getGunYRot(), vehicle.getGunXRot(), false));
    }

    public static boolean tryAiFireArtillery(VehicleEntity vehicle, Mob crew, Vec3 launchDir,
                                             Vec3 targetPos, @Nullable java.util.UUID targetId,
                                             double coneDeg, double maxPitchErrDeg) {
        if (launchDir.lengthSqr() < 1.0E-6D) return false;
        // Always check the physical turret/launcher barrel vector FIRST on rotating turrets so
        // Passenger-look weapons never fire sideways before the visual turret finishes slewing.
        boolean rotatingTurret = vehicle.hasTurret()
                && (vehicle.getTurretTurnYSpeed() > 0.01F || vehicle.getTurretTurnXSpeed() > 0.01F);
        Vec3 actual = rotatingTurret ? vehicle.getBarrelVector(1.0F) : vehicle.getShootVec(crew, 1.0F);
        if (actual == null || actual.lengthSqr() < 1.0E-6D) {
            actual = rotatingTurret ? vehicle.getShootVec(crew, 1.0F) : vehicle.getBarrelVector(1.0F);
        }
        if (actual == null || actual.lengthSqr() < 1.0E-6D) return false;
        Vec3 actualNorm = actual.normalize();
        Vec3 launchNorm = launchDir.normalize();
        double cos3d = actualNorm.dot(launchNorm);
        double actualPitch = Math.toDegrees(Math.atan2(actualNorm.y, Math.hypot(actualNorm.x, actualNorm.z)));
        double launchPitch = Math.toDegrees(Math.atan2(launchNorm.y, Math.hypot(launchNorm.x, launchNorm.z)));
        double yawSlew = rotatingTurret
                ? Math.abs(net.minecraft.util.Mth.degreesDifference(vehicle.getTurretYRotO(), vehicle.getTurretYRot()))
                : 0.0D;
        double pitchSlew = rotatingTurret
                ? Math.abs(vehicle.getTurretXRot() - vehicle.getTurretXRotO())
                : 0.0D;
        boolean aligned = isTurretSettledForArtillery(
                cos3d, actualPitch - launchPitch, coneDeg, maxPitchErrDeg, yawSlew, pitchSlew);
        if (!aligned) {
            UnitCrewAdapter.data(crew).putInt(NBT_TURRET_SETTLE_TICKS, 0);
            return false;
        }
        int settled = UnitCrewAdapter.data(crew).getInt(NBT_TURRET_SETTLE_TICKS) + 1;
        UnitCrewAdapter.data(crew).putInt(NBT_TURRET_SETTLE_TICKS, Math.min(20, settled));
        if (rotatingTurret && settled < ARTILLERY_BARREL_SETTLE_TICKS) {
            return false;
        }
        if (!vehicle.canShoot(crew)) return false;
        syncTurretToTrackingClients(vehicle, true);
        vehicle.vehicleShoot(crew, targetId, targetPos);
        return true;
    }

    // Estimates the best ballistic launch elevation (degrees) for an artillery mission without
    // mutating GunData, checking all stocked ammo consumers (e.g. standard + short-range charges).
    // Returns 90.0D if no ballistic solution is available (e.g. coord-guided or out of range).
    public static double estimateArtilleryLaunchElevDeg(VehicleEntity vehicle, Mob crew, Vec3 missionPos) {
        int seat = vehicle.getSeatIndex(crew);
        if (seat < 0) return 90.0D;
        int weaponIdx = Math.max(0, vehicle.getSelectedWeapon(seat));
        GunData gun = gunData(vehicle, seat, weaponIdx);
        if (gun == null || findCoordGuidedAmmoIndex(gun) >= 0 || hasSetCoordTargetMethod(vehicle)) {
            return 90.0D;
        }
        boolean preferHighArc = MortarSupport.getMissionArcMode(crew) != ArtilleryRadioItem.ARC_FLAT;
        Vec3 snapped = MortarSupport.snapMissionAutoYIfLoaded(crew);
        Vec3 shotPos = snapped != null ? snapped : missionPos;
        Vec3 shootPos = vehicle.getShootPos(crew, 1.0F);
        boolean isM270 = DragonRiseCompat.isM270(vehicle);
        double bestElev = Double.NaN;
        try {
            List<AmmoConsumer> consumers = gun.get(GunProp.AMMO_CONSUMER);
            int count = (consumers != null && !consumers.isEmpty()) ? consumers.size() : 1;
            int orig = gun.selectedAmmoType.get();
            GunData probe = count > 1 ? probeCopy(gun) : gun;
            for (int i = 0; i < count; i++) {
                GunData view = (i == orig) ? gun : probe;
                if (count > 1 && i != orig) {
                    probe.selectedAmmoType.set(i);
                }
                boolean stocked = (i == orig && (gun.ammo.get() > 0 || gun.virtualAmmo.get() > 0))
                        || view.hasInfiniteBackupAmmo(vehicle)
                        || view.countBackupAmmo(vehicle) > 0;
                if (!stocked) continue;
                Double vObj = view.get(GunProp.VELOCITY);
                Double gObj = view.get(GunProp.GRAVITY);
                double vel = (vObj != null && vObj > 0.0D) ? vObj : vehicle.getProjectileVelocity(view);
                double grav = (gObj != null && gObj > 0.0D) ? gObj : vehicle.getProjectileGravity(view);
                if (grav <= 0.0D) grav = 0.05D;
                if (vel <= 0.0D) continue;
                Vec3 sol = VehicleMissileAim.computeArtilleryAimVector(vehicle, shootPos, shotPos, vel, grav, preferHighArc);
                if (sol == null) continue;
                double elev = Math.toDegrees(Math.atan2(sol.y, Math.hypot(sol.x, sol.z)));
                if (isM270 && elev < 32.0D && !preferHighArc) {
                    Vec3 high = VehicleMissileAim.computeArtilleryAimVector(vehicle, shootPos, shotPos, vel, grav, true);
                    if (high != null) {
                        elev = Math.toDegrees(Math.atan2(high.y, Math.hypot(high.x, high.z)));
                    }
                }
                if (Double.isNaN(bestElev) || (preferHighArc ? elev > bestElev : elev < bestElev)) {
                    bestElev = elev;
                }
            }
        } catch (Throwable ignored) {
        }
        return Double.isNaN(bestElev) ? 90.0D : bestElev;
    }

    // Shared radio-commanded indirect aim & fire routine for all artillery seats (driver, gunner, emplacement).
    public static boolean aimAndFireArtilleryMission(VehicleEntity vehicle, Mob crew, Vec3 missionPos) {
        int seat = vehicle.getSeatIndex(crew);
        if (seat < 0) return false;
        if (vehicle instanceof SodayoPickUpRocketEntity sodayo) {
            return aimAndFireSodayoMission(sodayo, crew, seat, missionPos);
        }
        int turretCtrl = vehicle.getTurretControllerIndex();
        if (turretCtrl >= 0 && turretCtrl < vehicle.getMaxPassengers()
                && seat != turretCtrl && seatHasWeapon(vehicle, turretCtrl) && isSeatOccupied(vehicle, turretCtrl)) {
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
                final int targetIdx = coordIdx;
                modifyGunDataAndEvict(vehicle, seat, weaponIdx, d -> d.changeAmmoConsumer(targetIdx, vehicle));
                gun = gunData(vehicle, seat, weaponIdx);
            }
            BlockPos targetBlock = BlockPos.containing(shotPos);
            boolean himarsStyle = invokeSetCoordTarget(vehicle, targetBlock);
            if (himarsStyle) {
                // FCP HIMARS lays its pod at 20 deg toward coordTarget inside adjustTurretAngle(),
                // which SBW skips for Mob controllers - drive it explicitly every tick and sync to clients.
                vehicle.adjustTurretAngle();
                syncTurretToTrackingClients(vehicle, false);
                Vec3 horiz = shotPos.subtract(vehicle.position());
                double hLen = Math.hypot(horiz.x, horiz.z);
                if (hLen < 1.0D) return false;
                Vec3 layDir = new Vec3(horiz.x, Math.tan(Math.toRadians(20.0D)) * hLen, horiz.z).normalize();
                Vec3 lookPt = vehicle.position().add(layDir.scale(64.0D));
                crew.getLookControl().setLookAt(lookPt.x, lookPt.y, lookPt.z, 60.0F, 60.0F);
                Vec3 barrel = vehicle.getBarrelVector(1.0F);
                if (barrel.lengthSqr() < 1.0E-6D) return false;
                Vec3 bNorm = barrel.normalize();
                double cos = bNorm.dot(layDir);
                double bp = Math.toDegrees(Math.atan2(bNorm.y, Math.hypot(bNorm.x, bNorm.z)));
                double lp = Math.toDegrees(Math.atan2(layDir.y, Math.hypot(layDir.x, layDir.z)));
                double yawSlew = Math.abs(net.minecraft.util.Mth.degreesDifference(vehicle.getTurretYRotO(), vehicle.getTurretYRot()));
                double pitchSlew = Math.abs(vehicle.getTurretXRot() - vehicle.getTurretXRotO());
                if (!isTurretSettledForArtillery(cos, bp - lp, 2.2D, 2.0D, yawSlew, pitchSlew)) {
                    UnitCrewAdapter.data(crew).putInt(NBT_TURRET_SETTLE_TICKS, 0);
                    return false;
                }
                int settled = UnitCrewAdapter.data(crew).getInt(NBT_TURRET_SETTLE_TICKS) + 1;
                UnitCrewAdapter.data(crew).putInt(NBT_TURRET_SETTLE_TICKS, Math.min(20, settled));
                if (settled < ARTILLERY_BARREL_SETTLE_TICKS) return false;
                if (now < nextShotTick || !vehicle.canShoot(crew)) return false;
                syncTurretToTrackingClients(vehicle, true);
                vehicle.vehicleShoot(crew, (java.util.UUID) null, shotPos);
                UnitCrewAdapter.data(crew).putLong(NBT_NEXT_ARTY_SHOT, now + 60L);
                MortarSupport.clearVehicleCachedShotTargets(crew);
                MortarSupport.consumeFireMissionRound(crew);
                if (vehicle.level() instanceof ServerLevel sl) {
                    ArtillerySupportTracker.onArtilleryFired(sl, vehicle, crew);
                }
                return true;
            }

            // Fixed VLS (Hades) or rotating coordinate launcher without HimarsEntity lay logic
            if (vehicle.getTurretTurnYSpeed() > 0.01F) {
                Vec3 horiz = shotPos.subtract(vehicle.position());
                double hLen = Math.hypot(horiz.x, horiz.z);
                if (hLen < 1.0D) return false;
                double elevDeg = net.minecraft.util.Mth.clamp(25.0D, vehicle.getTurretMinPitch(), vehicle.getTurretMaxPitch());
                Vec3 layDir = new Vec3(horiz.x, Math.tan(Math.toRadians(elevDeg)) * hLen, horiz.z).normalize();
                vehicle.turretAutoAimFromVector(layDir);
                syncTurretToTrackingClients(vehicle, false);
                Vec3 lookPt = vehicle.position().add(layDir.scale(64.0D));
                crew.getLookControl().setLookAt(lookPt.x, lookPt.y, lookPt.z, 60.0F, 60.0F);
                if (now < nextShotTick || !vehicle.canShoot(crew)) return false;
                if (tryAiFireArtillery(vehicle, crew, layDir, shotPos, null, 2.5D, 2.0D)) {
                    int delay = readShootDelayTicks(gun);
                    UnitCrewAdapter.data(crew).putLong(NBT_NEXT_ARTY_SHOT, now + Math.max(24L, delay + 14L));
                    MortarSupport.clearVehicleCachedShotTargets(crew);
                    MortarSupport.consumeFireMissionRound(crew);
                    if (vehicle.level() instanceof ServerLevel sl) {
                        ArtillerySupportTracker.onArtilleryFired(sl, vehicle, crew);
                    }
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
            if (vehicle.level() instanceof ServerLevel sl) {
                ArtillerySupportTracker.onArtilleryFired(sl, vehicle, crew);
            }
            return true;
        }

        // Path 2: Ballistic indirect artillery (PLZ-05, Caesar, Thunder Dart, Ural Grad, M109, Msta, 2S31, Mortar vehicles)
        if (UltimaRatioCompat.isCaesar(vehicle)) {
            if (needsHullFacingForArtillery(vehicle, shotPos)) {
                return false;
            }
            if (!UltimaRatioCompat.isCaesarStabilized(vehicle)) {
                if (vehicle.getDeltaMovement().horizontalDistanceSqr() < 0.01D) {
                    UltimaRatioCompat.ensureCaesarStabilized(vehicle);
                }
                return false;
            }
        }
        Vec3 shootPos = vehicle.getShootPos(crew, 1.0F);
        selectShellTypeForMission(vehicle, seat, weaponIdx, gun, crew, shellMode, shootPos, shotPos, preferHighArc);
        gun = gunData(vehicle, seat, weaponIdx);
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
        // M270 cab blocks firing when |turretYRot| <= 50 deg AND elevation < 30 deg:
        // always force a high-arc (>= 45 deg) trajectory whenever a flat shot would hit the cab restriction.
        if (launch != null && DragonRiseCompat.isM270(vehicle)) {
            double elevDeg = Math.toDegrees(Math.atan2(launch.y, Math.hypot(launch.x, launch.z)));
            double targetYawDeg = Math.toDegrees(Math.atan2(-launch.x, launch.z));
            double relYaw = Math.abs(net.minecraft.util.Mth.wrapDegrees(targetYawDeg - vehicle.getYRot()));
            if (elevDeg < 32.0D && relYaw <= 54.0D && !preferHighArc) {
                Vec3 highArc = VehicleMissileAim.computeArtilleryAimVector(vehicle, shootPos, shotPos, vel, grav, true);
                if (highArc != null) {
                    launch = highArc;
                }
            }
        }
        if (launch == null && !shotPos.equals(baseMission)) {
            MortarSupport.clearVehicleCachedShotTargets(crew);
            shotPos = baseMission;
            launch = VehicleMissileAim.computeArtilleryAimVector(vehicle, shootPos, shotPos, vel, grav, preferHighArc);
        }
        if (launch == null) return false;

        boolean baseTickAlreadySlewed = false;
        if (vehicle instanceof ArtilleryEntity arty) {
            boolean wasLocked = arty.getLockTurret();
            arty.setLockTurret(false);
            arty.setTargetPos(BlockPos.containing(shotPos));
            arty.setShootVec(launch.normalize().toVector3f());
            // ArtilleryEntity.baseTick() only calls turretAutoAimFromVector when turretController == null && !wasLocked.
            baseTickAlreadySlewed = !wasLocked && arty.getNthEntity(arty.getTurretControllerIndex()) == null;
        }
        if (!baseTickAlreadySlewed) {
            vehicle.turretAutoAimFromVector(launch);
        }
        syncTurretToTrackingClients(vehicle, false);
        Vec3 launchNorm = launch.normalize();
        Vec3 barrelNow = vehicle.getBarrelVector(1.0F);
        Vec3 visualDir = (barrelNow != null && barrelNow.lengthSqr() > 1.0E-6D) ? barrelNow.normalize() : launchNorm;
        Vec3 lookPt = shootPos.add(visualDir.scale(64.0D));
        crew.getLookControl().setLookAt(lookPt.x, lookPt.y, lookPt.z, 60.0F, 60.0F);
        // Keep crew head aligned with actual barrel direction so Passenger-direction weapons never shoot
        // sideways ahead of the rotating turret.
        float crewYaw = (float) (net.minecraft.util.Mth.atan2(visualDir.z, visualDir.x) * net.minecraft.util.Mth.RAD_TO_DEG) - 90.0F;
        float crewPitch = (float) -(net.minecraft.util.Mth.atan2(visualDir.y, Math.hypot(visualDir.x, visualDir.z)) * net.minecraft.util.Mth.RAD_TO_DEG);
        crew.setYRot(crewYaw);
        crew.setYHeadRot(crewYaw);
        crew.setXRot(crewPitch);

        if (now < nextShotTick) {
            // Still track barrel settle during inter-shot cooldown so follow-up salvo rounds don't stall
            Vec3 bNorm = visualDir;
            double bp = Math.toDegrees(Math.atan2(bNorm.y, Math.hypot(bNorm.x, bNorm.z)));
            double lp = Math.toDegrees(Math.atan2(launchNorm.y, Math.hypot(launchNorm.x, launchNorm.z)));
            if (bNorm.dot(launchNorm) < Math.cos(Math.toRadians(1.5D)) || Math.abs(bp - lp) > 1.0D) {
                UnitCrewAdapter.data(crew).putInt(NBT_TURRET_SETTLE_TICKS, 0);
            }
            return false;
        }
        // Tight 1.5 deg 3D / 1.0 deg pitch cone + 4-tick settle guarantees visible turret has finished slewing
        if (tryAiFireArtillery(vehicle, crew, launch, shotPos, null, 1.5D, 1.0D)) {
            int delay = readShootDelayTicks(gun);
            long mlrsInterval = HullClassifier.isMlrs(vehicle) ? 20L : 0L;
            long wait = Math.max(mlrsInterval, delay > 0 ? (delay + 2L) : 0L);
            if (wait > 0L) {
                UnitCrewAdapter.data(crew).putLong(NBT_NEXT_ARTY_SHOT, now + wait);
            }
            MortarSupport.clearVehicleCachedShotTargets(crew);
            MortarSupport.consumeFireMissionRound(crew);
            if (vehicle.level() instanceof ServerLevel sl) {
                ArtillerySupportTracker.onArtilleryFired(sl, vehicle, crew);
            }
            return true;
        }
        return false;
    }

    private static volatile boolean decoyApiResolved = false;
    private static volatile Method mGetDecoyReady;
    private static volatile Method mGetDecoyCount;
    private static volatile boolean sodayoBarrelResolved = false;
    private static volatile Method mGetBarrelObbs;
    private static volatile Field fSodayoBarrel;
    private static volatile boolean missileLostResolved = false;
    private static volatile Method mIsLostTarget;
    private static volatile Field fLostTarget;
    private static volatile Field fDistracted;
    private static volatile boolean sodayoCooldownResolved = false;
    private static volatile Method mSodayoGetCooldown;
    private static volatile Method mSodayoSetCooldown;
    private static volatile Field fSodayoCooldown;

    private static boolean isMissileDefeated(MissileProjectile m) {
        return com.poseidon.sem_classsystem.compat.sbw.air.AircraftCountermeasures.isMissileAlreadyDefeated(m);
    }

    private static void resolveSodayoCooldownApi() {
        if (sodayoCooldownResolved) return;
        synchronized (VehicleWeapons.class) {
            if (sodayoCooldownResolved) return;
            try {
                mSodayoGetCooldown = SodayoPickUpRocketEntity.class.getMethod("getCooldown");
                mSodayoSetCooldown = SodayoPickUpRocketEntity.class.getMethod("setCooldown", int.class);
            } catch (NoSuchMethodException ignored) {
                try {
                    fSodayoCooldown = SodayoPickUpRocketEntity.class.getField("cooldown");
                } catch (NoSuchFieldException ignored2) {
                }
            }
            sodayoCooldownResolved = true;
        }
    }

    private static int getSodayoCooldown(SodayoPickUpRocketEntity sodayo) {
        resolveSodayoCooldownApi();
        try {
            if (mSodayoGetCooldown != null) return ((Number) mSodayoGetCooldown.invoke(sodayo)).intValue();
            if (fSodayoCooldown != null) return fSodayoCooldown.getInt(sodayo);
        } catch (ReflectiveOperationException ignored) {
        }
        return 0;
    }

    private static void setSodayoCooldown(SodayoPickUpRocketEntity sodayo, int value) {
        resolveSodayoCooldownApi();
        try {
            if (mSodayoSetCooldown != null) {
                mSodayoSetCooldown.invoke(sodayo, value);
            } else if (fSodayoCooldown != null) {
                fSodayoCooldown.setInt(sodayo, value);
            }
        } catch (ReflectiveOperationException ignored) {
        }
    }

    private static void resolveDecoyApi() {
        if (decoyApiResolved) return;
        synchronized (VehicleWeapons.class) {
            if (decoyApiResolved) return;
            try {
                mGetDecoyReady = VehicleEntity.class.getMethod("getDecoyReady");
            } catch (NoSuchMethodException ignored) {
                try {
                    mGetDecoyCount = VehicleEntity.class.getMethod("getDecoyCount");
                } catch (NoSuchMethodException ignored2) {
                }
            }
            decoyApiResolved = true;
        }
    }

    public static int getDecoyCountSafe(VehicleEntity vehicle) {
        resolveDecoyApi();
        try {
            if (mGetDecoyCount != null) {
                return ((Number) mGetDecoyCount.invoke(vehicle)).intValue();
            }
            if (mGetDecoyReady != null) {
                return Boolean.TRUE.equals(mGetDecoyReady.invoke(vehicle)) ? 1 : 0;
            }
        } catch (Throwable ignored) {
        }
        return -1;
    }

    public static boolean tryReleaseDecoy(VehicleEntity vehicle) {
        if (!vehicle.hasDecoy()) return false;
        resolveDecoyApi();
        try {
            if (mGetDecoyReady != null) {
                if (!Boolean.TRUE.equals(mGetDecoyReady.invoke(vehicle))) return false;
                // SBW VehicleWeaponUtils.releaseDecoy checks decoyInputDown() BEFORE spawning flares!
                vehicle.setDecoyInputDown(true);
                try {
                    vehicle.releaseDecoy();
                } finally {
                    vehicle.setDecoyInputDown(false);
                }
                return true;
            }
            if (mGetDecoyCount != null) {
                if (((Number) mGetDecoyCount.invoke(vehicle)).intValue() <= 0) return false;
                vehicle.setDecoyInputDown(true);
                try {
                    vehicle.releaseDecoy();
                } finally {
                    vehicle.setDecoyInputDown(false);
                }
                return true;
            }
        } catch (ReflectiveOperationException ignored) {
        }
        return false;
    }

    public record IncomingMissileThreat(
            MissileProjectile missile,
            Vec3 missilePos,
            double distance,
            double ttiTicks,
            boolean inFlareWindow,
            boolean critical
    ) {}

    // Finds the most urgent active hostile homing missile tracking this aircraft or its crew.
    // Ignores already-distracted or lost-target missiles so pilots stop evading defeated missiles.
    @Nullable
    public static IncomingMissileThreat findNearestIncomingMissile(VehicleEntity aircraft, Mob pilot) {
        if (aircraft.onGround()) return null;
        String vehUuid = aircraft.getStringUUID();
        AABB scanBox = aircraft.getBoundingBox().inflate(260.0D, 190.0D, 260.0D);
        List<MissileProjectile> missiles = aircraft.level().getEntitiesOfClass(
                MissileProjectile.class, scanBox,
                m -> m.isAlive() && !m.isRemoved() && !isMissileDefeated(m) && !(m instanceof SwarmDroneEntity));
        Vec3 airPos = aircraft.getBoundingBox().getCenter();
        Vec3 airVel = aircraft.getDeltaMovement();
        IncomingMissileThreat mostUrgent = null;
        for (MissileProjectile m : missiles) {
            if (SbwAllyCompat.isFriendlyForSbw(pilot, m)) continue;
            String tgt = m.getTargetUUID();
            if (tgt == null || tgt.isEmpty() || "none".equalsIgnoreCase(tgt)) continue;
            boolean tracksUs = vehUuid.equals(tgt);
            if (!tracksUs) {
                for (Entity p : aircraft.getPassengers()) {
                    if (p.getStringUUID().equals(tgt)) {
                        tracksUs = true;
                        break;
                    }
                }
            }
            if (!tracksUs) continue;

            Vec3 mPos = m.position();
            Vec3 toAir = airPos.subtract(mPos);
            double dist = toAir.length();
            if (dist < 0.5D) dist = 0.5D;
            Vec3 toAirDir = toAir.scale(1.0D / dist);
            Vec3 relVel = m.getDeltaMovement().subtract(airVel);
            double closing = Math.max(0.5D, relVel.dot(toAirDir));
            // If missile is flying well past us already (>35m and opening fast), skip
            if (relVel.dot(toAirDir) < -0.45D && dist > 35.0D) continue;
            double tti = dist / closing;
            // Optimal flare window: SBW missiles scan decoys within 32 blocks ahead while flare stream lasts 54 ticks
            boolean inFlareWindow = dist <= 96.0D || tti <= 42.0D;
            boolean critical = dist <= 62.0D || tti <= 26.0D;
            if (mostUrgent == null || tti < mostUrgent.ttiTicks()) {
                mostUrgent = new IncomingMissileThreat(m, mPos, dist, tti, inFlareWindow, critical);
            }
        }
        return mostUrgent;
    }

    // Returns true when an active lock-on warning is present or a hostile homing missile is inbound.
    public static boolean hasIncomingMissileThreat(VehicleEntity aircraft, Mob pilot) {
        if (aircraft.onGround() || !aircraft.hasDecoy()) return false;
        if (findNearestIncomingMissile(aircraft, pilot) != null) return true;
        return VehicleCrewCoordinator.hasActiveLockWarning(aircraft);
    }

    public static boolean hasAirToAirCapability(VehicleEntity plane) {
        if (isTom6(plane)) return false;
        SeatInfo seat0 = plane.getSeat(0);
        if (seat0 == null || seat0.weapons().isEmpty()) return false;
        for (int i = 0; i < seat0.weapons().size(); i++) {
            if (isLaserSlot(plane, 0, i) || isBombSlot(plane, 0, i)
                    || isScalpSlot(plane, 0, i) || isHarmSlot(plane, 0, i)) {
                continue;
            }
            int role = classifySlot(plane, 0, i);
            if (role == UNCLASSIFIED || !hasAmmoForSlot(plane, 0, i)) continue;
            if (isAaMissileSlot(plane, 0, i) || role == WEAPON_CANNON || role == WEAPON_MG) {
                return true;
            }
        }
        return false;
    }

    public static boolean planeHasAamAmmo(VehicleEntity plane, int seat) {
        SeatInfo info = plane.getSeat(seat);
        if (info == null || info.weapons().isEmpty()) return false;
        for (int i = 0; i < info.weapons().size(); i++) {
            if (isAaMissileSlot(plane, seat, i) && hasAmmoForSlot(plane, seat, i)) {
                return true;
            }
        }
        return false;
    }

    public static boolean planeHasHarmAmmo(VehicleEntity plane, int seat) {
        SeatInfo info = plane.getSeat(seat);
        if (info == null || info.weapons().isEmpty()) return false;
        for (int i = 0; i < info.weapons().size(); i++) {
            if (isHarmSlot(plane, seat, i) && hasAmmoForSlot(plane, seat, i)) {
                return true;
            }
        }
        return false;
    }

    // Returns true when an aircraft has ZERO remaining munitions across all pilot weapons (Winchester).
    public static boolean isAircraftWinchester(VehicleEntity plane) {
        if (isTom6(plane)) {
            return !tom6HasMelon(plane);
        }
        SeatInfo seat0 = plane.getSeat(0);
        if (seat0 == null || seat0.weapons().isEmpty()) return false;
        boolean hasWeaponSlot = false;
        for (int i = 0; i < seat0.weapons().size(); i++) {
            if (isLaserSlot(plane, 0, i)) continue;
            if (classifySlot(plane, 0, i) == UNCLASSIFIED) continue;
            hasWeaponSlot = true;
            if (hasAmmoForSlot(plane, 0, i)) {
                return false;
            }
        }
        return hasWeaponSlot;
    }

    // Friendly-fire danger-close veto for aircraft/helicopter explosive strikes (bombs, rockets, missiles).
    // Allows hitting an explicitly commanded target even if allied (via TurretAllyCompat.isExplicitAttackTarget).
    public static boolean isAirStrikeDangerClose(VehicleEntity aircraft, Mob pilot,
                                                 Vec3 impactPos, double radius) {
        if (radius <= 0.5D) return false;
        double rSq = radius * radius;
        AABB box = new AABB(
                impactPos.x - radius, impactPos.y - Math.min(10.0D, radius), impactPos.z - radius,
                impactPos.x + radius, impactPos.y + Math.min(12.0D, radius), impactPos.z + radius);
        for (LivingEntity e : aircraft.level().getEntitiesOfClass(LivingEntity.class, box)) {
            if (!e.isAlive() || e == pilot || e.getVehicle() == aircraft) continue;
            if (!UnitCrewAdapter.isAllied(pilot, e)) continue;
            if (com.poseidon.sem_classsystem.compat.TurretAllyCompat.isExplicitAttackTarget(pilot, e)) continue;
            if (e.position().distanceToSqr(impactPos) <= rSq) {
                return true;
            }
        }
        return false;
    }

    // Reactive smoke trigger for ground vehicles (tanks / IFVs): true on missile lock warning or inbound ATGM/missile.
    public static boolean hasIncomingGroundMissileThreat(VehicleEntity groundVeh, Mob crew) {
        if (VehicleCrewCoordinator.hasActiveLockWarning(groundVeh)) {
            return true;
        }
        String vehUuid = groundVeh.getStringUUID();
        AABB box = groundVeh.getBoundingBox().inflate(150.0D, 90.0D, 150.0D);
        for (MissileProjectile m : groundVeh.level().getEntitiesOfClass(
                MissileProjectile.class, box,
                mp -> mp.isAlive() && !mp.isRemoved() && !isMissileDefeated(mp) && !(mp instanceof SwarmDroneEntity))) {
            if (SbwAllyCompat.isFriendlyForSbw(crew, m)) continue;
            String tgt = m.getTargetUUID();
            if (tgt != null && !tgt.isEmpty() && !"none".equalsIgnoreCase(tgt)) {
                if (vehUuid.equals(tgt)) return true;
                for (Entity p : groundVeh.getPassengers()) {
                    if (p.getStringUUID().equals(tgt)) return true;
                }
            }
        }
        return false;
    }

    public static int computeRadioCapabilities(VehicleEntity vehicle) {
        int caps = 0;
        if (HullClassifier.isAirplaneHull(vehicle)) {
            HullClassifier.Role role = HullClassifier.roleOf(vehicle);
            if (role == HullClassifier.Role.PLANE_TRANSPORT) {
                return 0;
            }
            if (role == HullClassifier.Role.PLANE_GUNSHIP) {
                return com.poseidon.sem_classsystem.network.PacketOpenArtilleryRadio.CAP_PATTERN
                        | com.poseidon.sem_classsystem.network.PacketOpenArtilleryRadio.CAP_SALVO;
            }
            caps |= com.poseidon.sem_classsystem.network.PacketOpenArtilleryRadio.CAP_SALVO;
            if (isTom6(vehicle)) {
                caps |= com.poseidon.sem_classsystem.network.PacketOpenArtilleryRadio.CAP_AIR_BOMB;
                return caps;
            }
            SeatInfo seat0 = vehicle.getSeat(0);
            if (seat0 != null) {
                for (int i = 0; i < seat0.weapons().size(); i++) {
                    if (isLaserSlot(vehicle, 0, i)) continue;
                    int cls = classifySlot(vehicle, 0, i);
                    if (cls == UNCLASSIFIED) continue;
                    if (isBombSlot(vehicle, 0, i)) {
                        caps |= com.poseidon.sem_classsystem.network.PacketOpenArtilleryRadio.CAP_AIR_BOMB;
                    } else if (isRocketSlot(vehicle, 0, i)) {
                        caps |= com.poseidon.sem_classsystem.network.PacketOpenArtilleryRadio.CAP_AIR_ROCKET;
                    } else if (isScalpSlot(vehicle, 0, i) || isHarmSlot(vehicle, 0, i)
                            || (cls == WEAPON_SPECIAL && !isAaMissileSlot(vehicle, 0, i))) {
                        caps |= com.poseidon.sem_classsystem.network.PacketOpenArtilleryRadio.CAP_AIR_MISSILE;
                    } else if (cls == WEAPON_CANNON || cls == WEAPON_MG) {
                        caps |= com.poseidon.sem_classsystem.network.PacketOpenArtilleryRadio.CAP_AIR_GUN;
                    }
                }
            }
            return caps;
        }
        if (vehicle instanceof SodayoPickUpRocketEntity) {
            return com.poseidon.sem_classsystem.network.PacketOpenArtilleryRadio.CAP_SHELL_HE
                    | com.poseidon.sem_classsystem.network.PacketOpenArtilleryRadio.CAP_SHELL_AP
                    | com.poseidon.sem_classsystem.network.PacketOpenArtilleryRadio.CAP_SHELL_CM
                    | com.poseidon.sem_classsystem.network.PacketOpenArtilleryRadio.CAP_ARC
                    | com.poseidon.sem_classsystem.network.PacketOpenArtilleryRadio.CAP_PATTERN
                    | com.poseidon.sem_classsystem.network.PacketOpenArtilleryRadio.CAP_SALVO;
        }
        if (HullClassifier.roleOf(vehicle) == HullClassifier.Role.ARTILLERY) {
            caps = com.poseidon.sem_classsystem.network.PacketOpenArtilleryRadio.CAP_ARC
                    | com.poseidon.sem_classsystem.network.PacketOpenArtilleryRadio.CAP_PATTERN
                    | com.poseidon.sem_classsystem.network.PacketOpenArtilleryRadio.CAP_SALVO;
            int seat = resolvePrimaryArtillerySeat(vehicle);
            SeatInfo info = seat >= 0 ? vehicle.getSeat(seat) : null;
            if (info != null) {
                for (int w = 0; w < info.weapons().size(); w++) {
                    int role = classifySlot(vehicle, seat, w);
                    if (role == UNCLASSIFIED || role == WEAPON_MG) continue;
                    GunData gun = gunData(vehicle, seat, w);
                    if (gun == null) continue;
                    try {
                        List<AmmoConsumer> consumers = gun.get(GunProp.AMMO_CONSUMER);
                        if (consumers != null && consumers.size() > 1) {
                            for (AmmoConsumer c : consumers) {
                                String s = String.valueOf(c).toLowerCase(Locale.ROOT);
                                if (s.contains("he")) caps |= com.poseidon.sem_classsystem.network.PacketOpenArtilleryRadio.CAP_SHELL_HE;
                                if (s.contains("ap")) caps |= com.poseidon.sem_classsystem.network.PacketOpenArtilleryRadio.CAP_SHELL_AP;
                                if (s.contains("cm") || s.contains("cluster")) caps |= com.poseidon.sem_classsystem.network.PacketOpenArtilleryRadio.CAP_SHELL_CM;
                                if (s.contains("wp") || s.contains("phosph")) caps |= com.poseidon.sem_classsystem.network.PacketOpenArtilleryRadio.CAP_SHELL_WP;
                            }
                        }
                    } catch (Throwable ignored) {
                    }
                }
            }
            return caps;
        }
        return com.poseidon.sem_classsystem.network.PacketOpenArtilleryRadio.CAP_PATTERN
                | com.poseidon.sem_classsystem.network.PacketOpenArtilleryRadio.CAP_SALVO;
    }

    @Nullable
    private static Object getSodayoBarrelContainer(SodayoPickUpRocketEntity sodayo) {
        if (!sodayoBarrelResolved) {
            synchronized (VehicleWeapons.class) {
                if (!sodayoBarrelResolved) {
                    try {
                        mGetBarrelObbs = SodayoPickUpRocketEntity.class.getMethod("getBarrelObbs");
                    } catch (NoSuchMethodException ignored) {
                        try {
                            fSodayoBarrel = SodayoPickUpRocketEntity.class.getField("barrel");
                        } catch (NoSuchFieldException ignored2) {
                        }
                    }
                    sodayoBarrelResolved = true;
                }
            }
        }
        try {
            if (mGetBarrelObbs != null) return mGetBarrelObbs.invoke(sodayo);
            if (fSodayoBarrel != null) return fSodayoBarrel.get(sodayo);
        } catch (ReflectiveOperationException ignored) {
        }
        return null;
    }

    private static int sodayoBarrelCount(SodayoPickUpRocketEntity sodayo) {
        Object barrels = getSodayoBarrelContainer(sodayo);
        int obbLen = barrels instanceof List<?> list ? list.size()
                : (barrels instanceof OBB[] arr ? arr.length : 0);
        return Math.min(obbLen, sodayo.getItems().size());
    }

    private static int countSodayoLoadedBarrels(SodayoPickUpRocketEntity sodayo) {
        int count = sodayoBarrelCount(sodayo);
        var items = sodayo.getItems();
        int loaded = 0;
        for (int i = 0; i < count; i++) {
            if (items.get(i).getItem() instanceof MediumRocketItem) {
                loaded++;
            }
        }
        return loaded;
    }

    private static int findSodayoLoadedBarrel(SodayoPickUpRocketEntity sodayo, Mob crew, int shellMode) {
        int count = sodayoBarrelCount(sodayo);
        var items = sodayo.getItems();
        int fallback = -1;
        boolean hasEmpty = false;
        for (int i = 0; i < count; i++) {
            ItemStack s = items.get(i);
            if (s.isEmpty()) {
                hasEmpty = true;
                continue;
            }
            if (!(s.getItem() instanceof MediumRocketItem)) continue;
            if (MortarSupport.matchesRocketShellMode(s, shellMode)) {
                return i;
            }
            if (fallback < 0) {
                fallback = i;
            }
        }
        if (hasEmpty
                && (shellMode == ArtilleryRadioItem.SHELL_HE
                || shellMode == ArtilleryRadioItem.SHELL_AP
                || shellMode == ArtilleryRadioItem.SHELL_CM)
                && MortarSupport.hasMatchingMediumRocket(crew, sodayo, shellMode)) {
            return -2;
        }
        return fallback;
    }

    private static int reloadSodayoBarrels(SodayoPickUpRocketEntity sodayo, Mob crew, int shellMode, int maxToLoad) {
        int count = sodayoBarrelCount(sodayo);
        var items = sodayo.getItems();
        int loaded = 0;
        for (int i = 0; i < count && loaded < maxToLoad; i++) {
            if (!items.get(i).isEmpty()) continue;
            ItemStack rocket = MortarSupport.takeMediumRocket(crew, sodayo, shellMode);
            if (rocket.isEmpty()) break;
            items.set(i, rocket.copyWithCount(1));
            loaded++;
        }
        if (loaded > 0) {
            sodayo.setChanged();
            sodayo.level().playSound(null, sodayo.getX(), sodayo.getY(), sodayo.getZ(),
                    ModSounds.TYPE_63_RELOAD.get(), SoundSource.BLOCKS, 1.0F,
                    0.95F + sodayo.getRandom().nextFloat() * 0.1F);
        }
        return loaded;
    }

    private static int trySwapMismatchedSodayoBarrel(SodayoPickUpRocketEntity sodayo, Mob crew, int shellMode) {
        if (!UnitCrewAdapter.isOwned(crew)) return -1;
        int count = sodayoBarrelCount(sodayo);
        if (count <= 0) return -1;
        IItemHandler crewInv = UnitCrewAdapter.getInventory(crew);
        if (crewInv == null) return -1;
        var items = sodayo.getItems();
        for (int i = 0; i < count; i++) {
            ItemStack cur = items.get(i);
            if (!(cur.getItem() instanceof MediumRocketItem)) continue;
            if (MortarSupport.matchesRocketShellMode(cur, shellMode)) return i;
            if (!ItemHandlerHelper.insertItemStacked(crewInv, cur.copyWithCount(1), true).isEmpty()) {
                return -1;
            }
            ItemStack replacement = MortarSupport.takeMediumRocket(crew, sodayo, shellMode);
            if (replacement.isEmpty() || !MortarSupport.matchesRocketShellMode(replacement, shellMode)) {
                if (!replacement.isEmpty()) {
                    ItemHandlerHelper.insertItemStacked(crewInv, replacement, false);
                }
                return -1;
            }
            ItemHandlerHelper.insertItemStacked(crewInv, cur.copyWithCount(1), false);
            items.set(i, replacement.copyWithCount(1));
            sodayo.setChanged();
            sodayo.level().playSound(null, sodayo.getX(), sodayo.getY(), sodayo.getZ(),
                    ModSounds.TYPE_63_RELOAD.get(), SoundSource.BLOCKS, 1.0F,
                    0.95F + sodayo.getRandom().nextFloat() * 0.1F);
            return i;
        }
        return -1;
    }

    public static void tickSodayoIdleReload(VehicleEntity vehicle, Mob crew) {
        if (!(vehicle instanceof SodayoPickUpRocketEntity sodayo)) return;
        if (sodayo.getDeltaMovement().horizontalDistanceSqr() > 0.01D) return;
        int cap = sodayoBarrelCount(sodayo);
        if (cap <= 0 || countSodayoLoadedBarrels(sodayo) >= cap) return;
        long now = sodayo.level().getGameTime();
        long nextReload = sodayo.getPersistentData().getLong(NBT_SODAYO_RELOAD_AT);
        if (now < nextReload) return;
        int loaded = reloadSodayoBarrels(sodayo, crew, ArtilleryRadioItem.SHELL_AUTO, 1);
        sodayo.getPersistentData().putLong(NBT_SODAYO_RELOAD_AT, now + (loaded > 0 ? 18L : 40L));
    }

    private static Vec3 sodayoBarrelPos(SodayoPickUpRocketEntity sodayo, int barrelIdx) {
        Object barrels = getSodayoBarrelContainer(sodayo);
        OBB obb = null;
        if (barrelIdx >= 0) {
            if (barrels instanceof List<?> list && barrelIdx < list.size() && list.get(barrelIdx) instanceof OBB o) {
                obb = o;
            } else if (barrels instanceof OBB[] arr && barrelIdx < arr.length) {
                obb = arr[barrelIdx];
            }
        }
        if (obb != null) {
            Vec3 c = OBB.vector3dToVec3(obb.center);
            if (c.lengthSqr() > 1.0E-4D && c.distanceToSqr(sodayo.position()) < 100.0D) {
                return c;
            }
        }
        return sodayo.position().add(0.0D, 2.5D, 0.0D);
    }

    private static boolean aimAndFireSodayoMission(SodayoPickUpRocketEntity sodayo, Mob crew,
                                                   int seat, Vec3 missionPos) {
        if (seat != 0 && isSeatOccupied(sodayo, 0)) {
            return false;
        }
        int barrelCount = sodayoBarrelCount(sodayo);
        if (barrelCount <= 0) return false;

        Vec3 snapped = MortarSupport.snapMissionAutoYIfLoaded(crew);
        Vec3 baseMission = snapped != null ? snapped : missionPos;
        int shellMode = MortarSupport.getMissionShellMode(crew);
        if (shellMode == ArtilleryRadioItem.SHELL_AUTO) {
            int autoMode = resolveAutoArtilleryShellMode(sodayo, crew, baseMission);
            if (autoMode == ArtilleryRadioItem.SHELL_AP
                    || autoMode == ArtilleryRadioItem.SHELL_CM
                    || autoMode == ArtilleryRadioItem.SHELL_HE) {
                shellMode = autoMode;
            } else {
                shellMode = ArtilleryRadioItem.SHELL_HE;
            }
        }
        boolean preferHighArc = MortarSupport.getMissionArcMode(crew) != ArtilleryRadioItem.ARC_FLAT;
        Vec3 shotPos = MortarSupport.getOrRollMissionShotTarget(crew, baseMission);
        long now = sodayo.level().getGameTime();

        int loadedBarrel = findSodayoLoadedBarrel(sodayo, crew, shellMode);
        boolean stationary = sodayo.getDeltaMovement().horizontalDistanceSqr() <= 0.02D;
        long nextReload = sodayo.getPersistentData().getLong(NBT_SODAYO_RELOAD_AT);

        if (loadedBarrel < 0) {
            if (stationary && now >= nextReload) {
                int loaded = reloadSodayoBarrels(sodayo, crew, shellMode, 4);
                sodayo.getPersistentData().putLong(NBT_SODAYO_RELOAD_AT, now + (loaded > 0 ? 24L : 20L));
                if (loaded > 0) {
                    loadedBarrel = findSodayoLoadedBarrel(sodayo, crew, shellMode);
                }
            }
            if (loadedBarrel < 0 && !MortarSupport.hasMediumRocket(crew, sodayo)) {
                return false;
            }
        } else if ((shellMode == ArtilleryRadioItem.SHELL_HE
                || shellMode == ArtilleryRadioItem.SHELL_AP
                || shellMode == ArtilleryRadioItem.SHELL_CM)
                && !MortarSupport.matchesRocketShellMode(sodayo.getItems().get(loadedBarrel), shellMode)
                && stationary && now >= nextReload
                && MortarSupport.hasMatchingMediumRocket(crew, sodayo, shellMode)) {
            int swapped = trySwapMismatchedSodayoBarrel(sodayo, crew, shellMode);
            if (swapped >= 0) {
                loadedBarrel = swapped;
                sodayo.getPersistentData().putLong(NBT_SODAYO_RELOAD_AT, now + 20L);
            }
        }

        GunData gun = null;
        if (loadedBarrel >= 0 && sodayo.getItems().get(loadedBarrel).getItem() instanceof MediumRocketItem rocketItem) {
            gun = sodayo.getGunData(rocketItem.type.toString());
        }
        if (gun == null) {
            gun = sodayo.getGunData("Main");
        }
        double vel = gun != null ? sodayo.getProjectileVelocity(gun) : 10.0D;
        double grav = gun != null ? sodayo.getProjectileGravity(gun) : 0.05D;
        if (vel <= 0.0D) vel = 10.0D;
        if (grav <= 0.0D) grav = 0.05D;

        Vec3 shootPos = sodayoBarrelPos(sodayo, Math.max(0, loadedBarrel));
        Vec3 launch = VehicleMissileAim.computeArtilleryAimVector(sodayo, shootPos, shotPos, vel, grav, preferHighArc);
        if (launch == null && !shotPos.equals(baseMission)) {
            MortarSupport.clearVehicleCachedShotTargets(crew);
            shotPos = baseMission;
            launch = VehicleMissileAim.computeArtilleryAimVector(sodayo, shootPos, shotPos, vel, grav, preferHighArc);
        }
        if (launch == null) return false;

        Vec3 launchNorm = launch.normalize();
        // ArtilleryEntity.baseTick() automatically drives turretAutoAimFromVector(SHOOT_VEC) on
        // both server and client while !LOCK_TURRET (since Sodayo TurretControllerIndex == 2 -> null).
        if (sodayo.getDeltaMovement().horizontalDistanceSqr() <= 0.007D) {
            sodayo.setLockTurret(false);
            sodayo.setTargetPos(BlockPos.containing(shotPos));
            sodayo.setShootVec(launchNorm.toVector3f());
            // ArtilleryEntity.baseTick locks on 3D lengthSqr > 0.007; aim directly if only vertical motion trips it.
            if (sodayo.getDeltaMovement().lengthSqr() > 0.007D) {
                sodayo.turretAutoAimFromVector(launch);
            }
            syncTurretToTrackingClients(sodayo, false);
        }
        Vec3 lookPt = shootPos.add(launchNorm.scale(64.0D));
        crew.getLookControl().setLookAt(lookPt.x, lookPt.y, lookPt.z, 40.0F, 40.0F);

        Vec3 barrel = sodayo.getBarrelVector(1.0F);
        if (barrel == null || barrel.lengthSqr() < 1.0E-6D) return false;
        Vec3 barrelNorm = barrel.normalize();
        double barrelPitch = Math.toDegrees(Math.atan2(barrelNorm.y, Math.hypot(barrelNorm.x, barrelNorm.z)));
        double launchPitch = Math.toDegrees(Math.atan2(launchNorm.y, Math.hypot(launchNorm.x, launchNorm.z)));
        double yawSlew = Math.abs(net.minecraft.util.Mth.degreesDifference(sodayo.getTurretYRotO(), sodayo.getTurretYRot()));
        double pitchSlew = Math.abs(sodayo.getTurretXRot() - sodayo.getTurretXRotO());
        if (!isTurretSettledForArtillery(
                barrelNorm.dot(launchNorm), barrelPitch - launchPitch, 1.5D, 1.0D, yawSlew, pitchSlew)) {
            UnitCrewAdapter.data(crew).putInt(NBT_TURRET_SETTLE_TICKS, 0);
            return false;
        }
        int settled = UnitCrewAdapter.data(crew).getInt(NBT_TURRET_SETTLE_TICKS) + 1;
        UnitCrewAdapter.data(crew).putInt(NBT_TURRET_SETTLE_TICKS, Math.min(20, settled));
        if (settled < ARTILLERY_BARREL_SETTLE_TICKS) return false;
        if (loadedBarrel < 0) return false;
        if (sodayo.getDeltaMovement().horizontalDistanceSqr() > 0.007D || sodayo.getLockTurret()) {
            return false;
        }
        long nextShotTick = UnitCrewAdapter.data(crew).getLong(NBT_NEXT_ARTY_SHOT);
        if (now < nextShotTick || getSodayoCooldown(sodayo) > 0) return false;

        syncTurretToTrackingClients(sodayo, true);
        sodayo.shoot(null, loadedBarrel);
        setSodayoCooldown(sodayo, 20);
        sodayo.getItems().set(loadedBarrel, ItemStack.EMPTY);
        sodayo.setChanged();
        UnitCrewAdapter.data(crew).putLong(NBT_NEXT_ARTY_SHOT, now + 20L);
        MortarSupport.clearVehicleCachedShotTargets(crew);
        MortarSupport.consumeFireMissionRound(crew);
        if (sodayo.level() instanceof ServerLevel sl) {
            ArtillerySupportTracker.onArtilleryFired(sl, sodayo, crew);
        }
        return true;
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
        int seat = vehicle.getSeatIndex(crew);
        int selected = seat >= 0 ? vehicle.getSelectedWeapon(seat) : -1;
        boolean aaMissile = seat >= 0 && selected >= 0 && isAaMissileSlot(vehicle, seat, selected);

        if (UltimaRatioCompat.isVlsSam(vehicle)) {
            UltimaRatioCompat.syncVlsOwner(vehicle, crew);
            if (!UltimaRatioCompat.isVlsDeployed(vehicle) || !vehicle.canShoot(crew)) return;
            long now = vehicle.level().getGameTime();
            long nextSam = UnitCrewAdapter.data(crew).getLong(NBT_NEXT_SAM_SHOT);
            if (now < nextSam) return;
            boolean isMissile = aimTarget instanceof MissileProjectile && !(aimTarget instanceof SwarmDroneEntity);
            if (!isMissile && !meetsSamMinHeight(gunData(vehicle, seat, selected), heightAboveGround(aimTarget))) {
                return;
            }
            VehicleCrewCoordinator.recordLockWarning(aimTarget, true, vehicle.position());
            vehicle.vehicleShoot(crew, aimTarget.getUUID(), targetPos);
            UnitCrewAdapter.data(crew).putLong(NBT_NEXT_SAM_SHOT, now + 48L);
            return;
        }

        if (aaMissile) {
            long now = vehicle.level().getGameTime();
            long nextSam = UnitCrewAdapter.data(crew).getLong(NBT_NEXT_SAM_SHOT);
            if (now < nextSam) return;
            boolean isMissile = aimTarget instanceof MissileProjectile && !(aimTarget instanceof SwarmDroneEntity);
            if (!isMissile && !meetsSamMinHeight(gunData(vehicle, seat, selected), heightAboveGround(aimTarget))) {
                return;
            }
            VehicleCrewCoordinator.recordLockWarning(aimTarget, true, vehicle.position());
        }

        Vec3 lead = VehicleMissileAim.aimOverride(vehicle, crew, aimTarget);
        Vec3 alignDir = (lead != null && lead.lengthSqr() > 1.0E-4D)
                ? lead
                : targetPos.subtract(vehicle.getShootPos(crew, 1.0F));
        double effectiveCone = aaMissile ? Math.max(coneDeg, 18.0D)
                : (isAirEntity(aimTarget) ? Math.max(coneDeg, 14.0D) : coneDeg);
        if (tryAiFireAtPos(vehicle, crew, targetPos, alignDir, aimTarget.getUUID(), effectiveCone) && aaMissile) {
            UnitCrewAdapter.data(crew).putLong(NBT_NEXT_SAM_SHOT, vehicle.level().getGameTime() + 28L);
        }
    }

    private static boolean tryAiFireAtPos(VehicleEntity vehicle, Mob crew, Vec3 targetPos, Vec3 alignDir,
                                          java.util.UUID targetId, double coneDeg) {
        if (!vehicle.canShoot(crew)) return false;
        Vec3 shootVec = vehicle.getShootVec(crew, 1.0F);
        if (alignDir.lengthSqr() < 1.0E-6D || shootVec == null || shootVec.lengthSqr() < 1.0E-6D) return false;
        if (HullClassifier.roleOf(vehicle) == HullClassifier.Role.ARTILLERY) {
            Vec3 phys = vehicle.getBarrelVector(1.0F);
            Vec3 check = (phys != null && phys.lengthSqr() > 1.0E-6D) ? phys : shootVec;
            Vec3 bHoriz = new Vec3(check.x, 0.0D, check.z);
            Vec3 tHoriz = new Vec3(alignDir.x, 0.0D, alignDir.z);
            if (bHoriz.lengthSqr() < 1.0E-6D || tHoriz.lengthSqr() < 1.0E-6D) return false;
            double cosAz = bHoriz.normalize().dot(tHoriz.normalize());
            if (cosAz >= Math.cos(Math.toRadians(Math.max(12.0D, coneDeg)))) {
                vehicle.vehicleShoot(crew, targetId, targetPos);
                return true;
            }
            return false;
        }
        Vec3 alignNorm = alignDir.normalize();
        double minCos = Math.cos(Math.toRadians(coneDeg));
        if (shootVec.normalize().dot(alignNorm) < minCos) {
            return false;
        }
        // For turreted hulls controlled by this seat, also require the physical turret barrel to face the target
        // so Passenger-direction guns never shoot out of an unrotated turret.
        if (vehicle.hasTurret() && vehicle.getTurretTurnYSpeed() > 0.01F
                && vehicle.getSeatIndex(crew) == vehicle.getTurretControllerIndex()) {
            Vec3 physBarrel = vehicle.getBarrelVector(1.0F);
            if (physBarrel != null && physBarrel.lengthSqr() > 1.0E-6D) {
                if (physBarrel.normalize().dot(alignNorm) < Math.cos(Math.toRadians(Math.max(coneDeg, 10.0D)))) {
                    return false;
                }
            }
        }
        // Friendly-fire safety for direct-fire vehicle cannons & MGs: hold fire if a friendly unit or
        // friendly/empty vehicle sits directly across the muzzle line of fire.
        int seatIdx = vehicle.getSeatIndex(crew);
        int selSlot = seatIdx >= 0 ? vehicle.getSelectedWeapon(seatIdx) : -1;
        boolean directFire = seatIdx >= 0 && selSlot >= 0
                && !isAaMissileSlot(vehicle, seatIdx, selSlot)
                && !isBombSlot(vehicle, seatIdx, selSlot)
                && !isLaserSlot(vehicle, seatIdx, selSlot);
        if (directFire) {
            Vec3 muzzle = vehicle.getShootPos(crew, 1.0F);
            Entity targetEnt = vehicle.level() instanceof ServerLevel sl ? sl.getEntity(targetId) : null;
            if (muzzle != null && isFriendlyInVehicleFireLine(vehicle, crew, targetEnt, muzzle, targetPos)) {
                return false;
            }
        }
        vehicle.vehicleShoot(crew, targetId, targetPos);
        return true;
    }

    private static boolean isFriendlyInVehicleFireLine(VehicleEntity shooterVeh, Mob crew,
                                                       @Nullable Entity targetEnt, Vec3 muzzle, Vec3 targetPos) {
        // 1. Check non-enemy vehicle hulls between muzzle and target
        if (SbwAiHooks.findBlockingVehicleInFireLine(crew, targetEnt, muzzle, targetPos) != null) {
            return true;
        }
        // 2. Check friendly infantry / players crossing the firing corridor
        AABB rayBox = new AABB(muzzle, targetPos).inflate(1.2D);
        List<LivingEntity> allies = shooterVeh.level().getEntitiesOfClass(
                LivingEntity.class, rayBox,
                e -> e.isAlive() && e != crew && e != targetEnt
                        && e.getVehicle() != shooterVeh
                        && UnitCrewAdapter.isAllied(crew, e));
        for (LivingEntity ally : allies) {
            if (ally.getBoundingBox().inflate(0.65D).clip(muzzle, targetPos).isPresent()) {
                return true;
            }
        }
        return false;
    }

    public static boolean isArmoredTarget(@Nullable Entity target) {
        if (target == null) return false;
        Entity root = target.getVehicle() != null ? target.getVehicle() : target;
        return root instanceof VehicleEntity;
    }

    public static boolean isHeavyArmorForShell(@Nullable Entity target) {
        if (target == null) return false;
        Entity root = target.getVehicle() != null ? target.getVehicle() : target;
        if (root instanceof DroneEntity) return false;
        if (root instanceof VehicleEntity v) {
            HullClassifier.Role r = HullClassifier.roleOf(v);
            return r != HullClassifier.Role.CAR && r != HullClassifier.Role.NON_GROUND;
        }
        if (root instanceof LivingEntity le) {
            return le.getArmorValue() >= 12 || le.getMaxHealth() >= 100.0F;
        }
        return false;
    }

    public static boolean isLightSoftTarget(@Nullable Entity target) {
        if (target == null || isAirEntity(target) || isHeavyArmorForShell(target)) return false;
        if (target.getVehicle() instanceof VehicleEntity) return false;
        if (target instanceof LivingEntity le) {
            return le.getMaxHealth() <= 40.0F && le.getArmorValue() < 10;
        }
        return false;
    }

    public static boolean isAirEntity(@Nullable Entity target) {
        if (target == null) return false;
        if (target instanceof SwarmDroneEntity || target instanceof MissileProjectile) {
            return target.isAlive() && !target.isRemoved();
        }
        Entity root = target.getVehicle() != null ? target.getVehicle() : target;
        if (root instanceof DroneEntity) {
            return !root.isRemoved();
        }
        if (root instanceof VehicleEntity veh && HullClassifier.isAirHull(veh)) {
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
        if (target == gunner || (gunner.getVehicle() != null && target == gunner.getVehicle())) return false;
        boolean explicitOrder = com.poseidon.sem_classsystem.compat.TurretAllyCompat.isExplicitAttackTarget(gunner, target);
        if (target instanceof LivingEntity le) {
            if (explicitOrder) {
                return le.getVehicle() == null || le.getVehicle() != gunner.getVehicle();
            }
            return UnitCrewAdapter.isValidTarget(gunner, le);
        }
        if (target instanceof MissileProjectile missile) {
            Entity owner = missile.getOwner();
            if (owner == gunner || owner == gunner.getVehicle()) return false;
            return owner == null || !SbwAllyCompat.isFriendlyForSbw(gunner, missile);
        }
        if (target instanceof DroneEntity d) {
            if (d.isWreck()) return false;
            if (explicitOrder) return true;
            if (SbwAllyCompat.isFriendlyForSbw(gunner, d)) return false;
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
                    if (gunnerOwner == null) return !UnitCrewAdapter.isFriendlyNpcFaction(gunner);
                    return !DepotSavedData.canAccess(sl, gunnerOwner, ctrlUuid);
                } catch (IllegalArgumentException ignored) {
                }
            }
            return false;
        }
        if (target instanceof VehicleEntity airVeh && !airVeh.isWreck()) {
            if (explicitOrder && airVeh != gunner.getVehicle()) {
                return true;
            }
            if (!HullClassifier.isGroundHull(airVeh)) {
                if (SbwAllyCompat.isFriendlyForSbw(gunner, airVeh)) return false;
                for (Entity p : airVeh.getPassengers()) {
                    if (p instanceof LivingEntity le && UnitCrewAdapter.isValidTarget(gunner, le)) {
                        return true;
                    }
                }
                // Unmanned enemy UCAVs (MQ-9 Reaper / VSR-700) have 0 passengers — check AI/player operator
                if (airVeh.getPassengers().isEmpty()) {
                    Mob ucavOp = com.poseidon.sem_classsystem.compat.sbw.air.UcavSupport.getAiOperator(airVeh);
                    if (ucavOp != null) {
                        return UnitCrewAdapter.isValidTarget(gunner, ucavOp);
                    }
                    java.util.UUID ctrlUuid = UltimaRatioCompat.getUcavController(airVeh);
                    if (ctrlUuid != null && gunner.level() instanceof ServerLevel sl) {
                        java.util.UUID gunnerOwner = UnitCrewAdapter.getOwnerUuid(gunner);
                        if (gunnerOwner == null) return !UnitCrewAdapter.isFriendlyNpcFaction(gunner);
                        return !DepotSavedData.canAccess(sl, gunnerOwner, ctrlUuid);
                    }
                }
            }
            return false;
        }
        return false;
    }

    @Nullable
    public static Entity resolveAirDefenseTarget(VehicleEntity vehicle, Mob gunner, double range,
                                                 @Nullable Entity currentTarget) {
        int seat = vehicle.getSeatIndex(gunner);
        boolean samOnly = isSamOnlyVehicle(vehicle);
        boolean isVls = UltimaRatioCompat.isVlsSam(vehicle);
        boolean hasRadar = HullClassifier.hasOwnAirRadar(vehicle);
        double effRange = Math.max(hasRadar ? range : Math.min(range, 96.0D), computeAaEngageRange(vehicle));

        // 1. Query deployed allied radar trucks via RadarDatalink FIRST:
        //    - Radar-equipped SPAA/SAM vehicles get full datalink cueing (+45% up to 512m/640m).
        //    - Optical-only AA trucks (e.g. ZU-23) only get short visual-range voice alert (<=120m + LOS),
        //      never sniping aircraft 500m away as if they had an onboard fire-control radar!
        RadarDatalink.CuedResult cued = null;
        if (vehicle.level() instanceof ServerLevel sl) {
            cued = RadarDatalink.queryForAa(sl, vehicle, gunner, effRange, isVls);
            if (cued.linkedToRadar()) {
                double linkedRange = hasRadar
                        ? cued.boostedRange()
                        : Math.min(120.0D, cued.boostedRange());
                effRange = Math.max(effRange, linkedRange);
            }
            if (cued.target() != null
                    && vehicle.distanceToSqr(cued.target()) <= effRange * effRange
                    && (hasRadar || gunner.getSensing().hasLineOfSight(cued.target()))
                    && isTargetEngageableByAa(vehicle, seat, samOnly, isVls, cued.target())) {
                if (cued.target() instanceof LivingEntity le) {
                    gunner.setTarget(le);
                }
                return cued.target();
            }
        }

        if (currentTarget != null && isValidAirDefenseTarget(gunner, currentTarget)
                && vehicle.distanceToSqr(currentTarget) <= effRange * effRange
                && (hasRadar || gunner.getSensing().hasLineOfSight(currentTarget))) {
            if (isAirEntity(currentTarget) && isTargetEngageableByAa(vehicle, seat, samOnly, isVls, currentTarget)) {
                return currentTarget;
            }
        }

        // Only skip full AABB scan when the linked radar genuinely has zero tracks AND its range
        // covers this AA vehicle's full envelope (never blind non-VLS SAMs or shrink SPAAGs when a target
        // was merely rejected or the radar is far away).
        boolean radarClearedSky = cued != null && cued.coversFullEnvelope() && !isVls;
        if (radarClearedSky && samOnly) {
            return null;
        }
        double scanRange = radarClearedSky ? Math.min(effRange, 64.0D) : effRange;
        double vertRange = radarClearedSky
                ? 48.0D
                : (!hasRadar
                        ? Math.min(80.0D, scanRange * 0.80D)
                        : (isVls
                                ? Math.max(320.0D, Math.min(640.0D, scanRange))
                                : Math.max(192.0D, Math.min(384.0D, scanRange * 0.85D))));
        AABB box = vehicle.getBoundingBox().inflate(scanRange, vertRange, scanRange);
        List<Entity> candidates = vehicle.level().getEntities((Entity) null, box,
                e -> e != vehicle && isValidAirDefenseTarget(gunner, e));
        Entity best = null;
        double bestScore = Double.MAX_VALUE;
        for (Entity cand : candidates) {
            double dSq = vehicle.distanceToSqr(cand);
            if (dSq > scanRange * scanRange) continue;
            if (!hasRadar && !gunner.getSensing().hasLineOfSight(cand)) continue;
            boolean air = isAirEntity(cand);
            if (!air) {
                if (samOnly || dSq > 64.0D * 64.0D) continue;
                if (seat >= 0 && !canPitchReachTarget(vehicle, seat, cand.getBoundingBox().getCenter())) {
                    continue;
                }
            } else if (!isTargetEngageableByAa(vehicle, seat, samOnly, isVls, cand)) {
                continue;
            }
            double mult;
            if (cand instanceof MissileProjectile && !(cand instanceof SwarmDroneEntity)) {
                mult = 0.015D;
            } else if (air) {
                mult = (cand instanceof VehicleEntity || cand.getVehicle() instanceof VehicleEntity) ? 0.02D : 0.05D;
            } else {
                mult = 1.0D;
            }
            double score = dSq * mult;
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

    private static boolean isTargetEngageableByAa(VehicleEntity vehicle, int seat,
                                                  boolean samOnly, boolean isVls, Entity target) {
        if (target instanceof MissileProjectile && !(target instanceof SwarmDroneEntity)) {
            return isVls; // Only VLS SAMs (Mamba / VL MICA) intercept inbound ballistic/cruise missiles
        }
        if (!isVls && seat >= 0 && !canPitchReachTarget(vehicle, seat, target.getBoundingBox().getCenter())) {
            return false;
        }
        if (samOnly) {
            GunData primary = findPrimarySamGun(vehicle, seat);
            return meetsSamMinHeight(primary, heightAboveGround(target));
        }
        return true;
    }

    @Nullable
    private static GunData findPrimarySamGun(VehicleEntity vehicle, int seat) {
        if (seat < 0) return null;
        SeatInfo info = vehicle.getSeat(seat);
        if (info == null || info.weapons().isEmpty()) return null;
        for (int w = 0; w < info.weapons().size(); w++) {
            if (isAaMissileSlot(vehicle, seat, w)) {
                return gunData(vehicle, seat, w);
            }
        }
        return gunData(vehicle, seat, Math.max(0, vehicle.getSelectedWeapon(seat)));
    }

    // Strict flight-fuel gate: player-owned PMC/BHQ aircraft cannot spool or launch with 0 energy.
    // Non-PMC autonomous NPC factions (RU/US/Terrorist/VDF) keep infinite energy via MixinVehicleFactionEnergy.
    public static boolean hasFuelForFlight(@Nullable VehicleEntity vehicle, @Nullable Mob pilot) {
        if (vehicle == null) return false;
        if (pilot != null && !UnitCrewAdapter.isOwned(pilot) && UnitCrewAdapter.hasInfiniteVehicleSupply(vehicle)) {
            return true;
        }
        if (!vehicle.hasEnergyStorage()) {
            return true;
        }
        return vehicle.getEnergy() > 0;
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
        if (vehicle instanceof SodayoPickUpRocketEntity sodayo) {
            int crewReserve = MortarSupport.countMediumRocketsInCrewInventories(sodayo);
            if (crewReserve < 0) return false;
            return (countSodayoLoadedBarrels(sodayo) + crewReserve) <= 4;
        }
        net.minecraftforge.items.IItemHandler fcpHold = null;
        if (FcpCompat.hasHold(vehicle)) {
            var hold = FcpCompat.getHold(vehicle);
            if (hold != null) {
                fcpHold = new net.minecraftforge.items.wrapper.InvWrapper(hold);
            }
        }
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
                    int totalBackup = Math.max(0, gun.countBackupAmmo(vehicle))
                            + (fcpHold != null ? Math.max(0, gun.countBackupAmmo(fcpHold)) : 0);
                    if (totalBackup == 0 && consumers.size() > 1) {
                        int orig = gun.selectedAmmoType.get();
                        GunData probe = probeCopy(gun);
                        for (int i = 0; i < consumers.size(); i++) {
                            if (i == orig) continue;
                            probe.selectedAmmoType.set(i);
                            totalBackup += Math.max(0, probe.countBackupAmmo(vehicle))
                                    + (fcpHold != null ? Math.max(0, probe.countBackupAmmo(fcpHold)) : 0);
                            if (totalBackup > 0) break;
                        }
                    }
                    if (totalBackup > 0) continue;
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
                int orig = gun.selectedAmmoType.get();
                List<AmmoConsumer> consumers = null;
                try { consumers = gun.get(GunProp.AMMO_CONSUMER); } catch (Throwable ignored) {}
                int count = (consumers != null && !consumers.isEmpty()) ? consumers.size() : 1;
                double bestPhysMin = Double.MAX_VALUE;
                GunData probe = count > 1 ? probeCopy(gun) : gun;
                for (int ci = 0; ci < count; ci++) {
                    GunData view = (ci == orig) ? gun : probe;
                    if (count > 1 && ci != orig) {
                        probe.selectedAmmoType.set(ci);
                    }
                    double vel = 0.0D;
                    double grav = 0.0D;
                    try { Double v = view.get(GunProp.VELOCITY); if (v != null) vel = v; } catch (Throwable ignored) {}
                    try { Double g = view.get(GunProp.GRAVITY); if (g != null) grav = g; } catch (Throwable ignored) {}
                    if (vel <= 0.0D) vel = vehicle.getProjectileVelocity(view);
                    if (grav <= 0.0D) grav = vehicle.getProjectileGravity(view);
                    if (vel > 0.0D && grav > 0.001D) {
                        double rMinPitch = (vel * vel * Math.sin(Math.toRadians(2.0D * minPitch))) / grav;
                        double rMaxPitch = maxPitch >= 45.0F
                                ? (vel * vel * Math.sin(Math.toRadians(2.0D * maxPitch))) / grav
                                : rMinPitch;
                        double physicalMin = Math.min(rMinPitch, rMaxPitch);
                        if (physicalMin < bestPhysMin) {
                            bestPhysMin = physicalMin;
                        }
                    }
                }
                if (bestPhysMin < Double.MAX_VALUE && bestPhysMin > baseMin) {
                    slotMin = Math.min(maxRange - 10.0D, bestPhysMin * 0.96D);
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
        if (vehicle instanceof SodayoPickUpRocketEntity sodayo) {
            GunData gun = sodayo.getGunData("HE");
            if (gun == null) gun = sodayo.getGunData("Main");
            double vel = gun != null ? sodayo.getProjectileVelocity(gun) : 10.0D;
            double grav = gun != null ? sodayo.getProjectileGravity(gun) : 0.05D;
            if (vel <= 0.0D) vel = 10.0D;
            if (grav <= 0.0D) grav = 0.05D;
            double effGrav = Math.max(0.005D, grav);
            double maxElevSin = 1.0D;
            float maxP = sodayo.getTurretMaxPitch();
            float minP = sodayo.getTurretMinPitch();
            if (maxP > minP && maxP < 45.0F) {
                maxElevSin = Math.max(0.1D, Math.sin(Math.toRadians(2.0D * maxP)));
            }
            double range = ((vel * vel) / effGrav) * maxElevSin * 0.92D;
            return Math.max(80.0D, Math.min(MAX_ARTILLERY_RANGE, range));
        }
        double fallback = com.poseidon.sem_classsystem.config.ClassSystemConfig.sbwArtilleryMaxRange();
        double bestBallistic = 0.0D;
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
                        GunData view = (coordIdx >= 0 && coordIdx != orig) ? probeCopy(gun) : gun;
                        if (coordIdx >= 0 && coordIdx != orig) {
                            view.selectedAmmoType.set(coordIdx);
                        }
                        SeekWeaponInfo sw = view.get(GunProp.SEEK_WEAPON_INFO);
                        double gr = sw != null && sw.getMaxGuidedRange() > 0.0D ? sw.getMaxGuidedRange() : 2000.0D;
                        bestGuidedRange = Math.max(bestGuidedRange, Math.min(MAX_ARTILLERY_RANGE, Math.max(800.0D, gr)));
                        continue;
                    }
                    int orig = gun.selectedAmmoType.get();
                    List<AmmoConsumer> consumers = gun.get(GunProp.AMMO_CONSUMER);
                    int count = (consumers != null && !consumers.isEmpty()) ? consumers.size() : 1;
                    GunData probe = count > 1 ? probeCopy(gun) : gun;
                    for (int ci = 0; ci < count; ci++) {
                        GunData view = (ci == orig) ? gun : probe;
                        if (count > 1 && ci != orig) {
                            probe.selectedAmmoType.set(ci);
                        }
                        Double velObj = view.get(GunProp.VELOCITY);
                        Double gravObj = view.get(GunProp.GRAVITY);
                        double vel = velObj != null && velObj > 0.0D ? velObj : vehicle.getProjectileVelocity(view);
                        double grav = gravObj != null && gravObj > 0.0D ? gravObj : vehicle.getProjectileGravity(view);
                        if (grav <= 0.0D) grav = 0.05D;
                        if (vel > 0.0D) {
                            double effG = Math.max(0.005D, grav);
                            double ballistic = (vel * vel) / effG;
                            if (ballistic > bestBallistic) {
                                bestBallistic = ballistic;
                            }
                        }
                    }
                } catch (Throwable ignored) {
                }
            }
            if ((bestBallistic > 0.0D || bestGuidedRange > 0.0D) && s == turretSeat) {
                break;
            }
        }

        if (bestGuidedRange > 0.0D) {
            return bestGuidedRange;
        }
        if (bestBallistic <= 0.0D) {
            return fallback;
        }
        double maxElevSin = 1.0D;
        float maxP = vehicle.getTurretMaxPitch();
        float minP = vehicle.getTurretMinPitch();
        if (maxP > minP) {
            if (maxP < 45.0F) {
                maxElevSin = Math.max(0.1D, Math.sin(Math.toRadians(2.0D * maxP)));
            } else if (minP > 45.0F) {
                maxElevSin = Math.max(0.1D, Math.sin(Math.toRadians(2.0D * minP)));
            }
        }
        double ballistic = bestBallistic * maxElevSin;
        // 92% of level-ground ballistic limit keeps trajectories solvable over uneven terrain.
        double range = ballistic * 0.92D;
        return Math.max(80.0D, Math.min(MAX_ARTILLERY_RANGE, range));
    }

    // Returns total available artillery ammo (loaded + backup + FCP hold), or -1 if infinite.
    public static int countArtilleryAmmo(VehicleEntity vehicle) {
        if (vehicle instanceof SodayoPickUpRocketEntity sodayo) {
            return MortarSupport.countVehicleMediumRockets(sodayo);
        }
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
        if (vehicle instanceof SodayoPickUpRocketEntity sodayo) {
            int cap = Math.max(1, sodayoBarrelCount(sodayo));
            int loaded = countSodayoLoadedBarrels(sodayo);
            return new ArtilleryLoadStatus(loaded, cap, loaded > 0 && getSodayoCooldown(sodayo) <= 0);
        }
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
            try {
                GunData view = (coordIdx >= 0 && coordIdx != origAmmo) ? probeCopy(gun) : gun;
                if (coordIdx >= 0 && coordIdx != origAmmo) {
                    view.selectedAmmoType.set(coordIdx);
                }
                int loaded = Math.max(0, view.ammo.get()) + Math.max(0, view.virtualAmmo.get());
                if (view.useBackpackAmmo()) {
                    loaded = Math.max(loaded, Math.max(0, vehicle.getAmmo(view)));
                }
                Integer magObj = null;
                try {
                    magObj = view.get(GunProp.MAGAZINE);
                } catch (Throwable ignored) {
                }
                int cap = (magObj != null && magObj > 0) ? magObj : Math.max(1, loaded);
                boolean reloading = view.reloading();
                boolean ready = !reloading && (loaded > 0 || view.hasInfiniteBackupAmmo(vehicle));
                return new ArtilleryLoadStatus(loaded, cap, ready);
            } catch (Throwable ignored) {
                return new ArtilleryLoadStatus(0, 1, false);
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
        if ((HullClassifier.isHelicopterHull(vehicle) && UnitCrewAdapter.canFlyHelicopters(unit))
                || (HullClassifier.isAirplaneHull(vehicle) && UnitCrewAdapter.canFlyAirplanes(unit))
                || (HullClassifier.isShipHull(vehicle) && UnitCrewAdapter.canUseVehicles(unit))) {
            if (!isSeatOccupied(vehicle, 0)) {
                return 0;
            }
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

    // ---- Fixed-Wing Aircraft Weapons & Server-Side CCIP Bombing ------------

    public static boolean isBombSlot(VehicleEntity vehicle, int seatIndex, int weaponIndex) {
        SeatInfo seat = vehicle.getSeat(seatIndex);
        if (seat == null || weaponIndex < 0 || weaponIndex >= seat.weapons().size()) return false;
        String key = seat.weapons().get(weaponIndex).toLowerCase(Locale.ROOT);
        if (key.contains("bomb") || key.equals("bay") || key.contains("gbu")
                || key.contains("500kg") || key.contains("250kg") || key.contains("fab")
                || key.contains("kab") || key.contains("jdam")) {
            return true;
        }
        GunData gun = gunData(vehicle, seatIndex, weaponIndex);
        if (gun == null) return false;
        try {
            ProjectileInfo pi = gun.get(GunProp.PROJECTILE);
            if (pi != null && pi.getId() != null) {
                String pid = pi.getId().toString().toLowerCase(Locale.ROOT);
                if (pid.contains("mk_82") || pid.contains("mk_84")
                        || pid.contains("sc_250") || pid.contains("sc_50")
                        || pid.contains("melon_bomb") || pid.contains("bomb")) {
                    return true;
                }
            }
            List<AmmoConsumer> consumers = gun.get(GunProp.AMMO_CONSUMER);
            if (consumers != null) {
                for (AmmoConsumer c : consumers) {
                    if (c != null && c.getAmmo() != null
                            && c.getAmmo().toLowerCase(Locale.ROOT).contains("aerial_bomb")) {
                        return true;
                    }
                }
            }
        } catch (Throwable ignored) {
        }
        return false;
    }

    public static boolean isRocketSlot(VehicleEntity vehicle, int seatIndex, int weaponIndex) {
        SeatInfo seat = vehicle.getSeat(seatIndex);
        if (seat == null || weaponIndex < 0 || weaponIndex >= seat.weapons().size()) return false;
        String key = seat.weapons().get(weaponIndex).toLowerCase(Locale.ROOT);
        if (key.contains("rocket") || key.contains("hydra") || key.contains("huo_fa")
                || key.contains("zuni") || key.contains("ffar")) {
            return true;
        }
        GunData gun = gunData(vehicle, seatIndex, weaponIndex);
        if (gun == null) return false;
        try {
            ProjectileInfo pi = gun.get(GunProp.PROJECTILE);
            if (pi != null && pi.getId() != null) {
                String pid = pi.getId().toString().toLowerCase(Locale.ROOT);
                if (pid.contains("small_rocket") || pid.contains("medium_rocket")) {
                    return true;
                }
            }
            List<AmmoConsumer> consumers = gun.get(GunProp.AMMO_CONSUMER);
            if (consumers != null) {
                for (AmmoConsumer c : consumers) {
                    if (c != null && c.getAmmo() != null
                            && c.getAmmo().toLowerCase(Locale.ROOT).contains("small_rocket")) {
                        return true;
                    }
                }
            }
        } catch (Throwable ignored) {
        }
        return false;
    }

    public static boolean isScalpSlot(VehicleEntity vehicle, int seatIndex, int weaponIndex) {
        SeatInfo seat = vehicle.getSeat(seatIndex);
        if (seat == null || weaponIndex < 0 || weaponIndex >= seat.weapons().size()) return false;
        String key = seat.weapons().get(weaponIndex).toLowerCase(Locale.ROOT);
        if (key.contains("scalp")) return true;
        GunData gun = gunData(vehicle, seatIndex, weaponIndex);
        if (gun == null) return false;
        try {
            ProjectileInfo pi = gun.get(GunProp.PROJECTILE);
            return pi != null && pi.getId() != null
                    && pi.getId().toString().toLowerCase(Locale.ROOT).contains("scalp");
        } catch (Throwable ignored) {
            return false;
        }
    }

    public static boolean isHarmSlot(VehicleEntity vehicle, int seatIndex, int weaponIndex) {
        SeatInfo seat = vehicle.getSeat(seatIndex);
        if (seat == null || weaponIndex < 0 || weaponIndex >= seat.weapons().size()) return false;
        String key = seat.weapons().get(weaponIndex).toLowerCase(Locale.ROOT);
        if (key.contains("harm") || key.equals("arm")) return true;
        GunData gun = gunData(vehicle, seatIndex, weaponIndex);
        if (gun == null) return false;
        try {
            ProjectileInfo pi = gun.get(GunProp.PROJECTILE);
            return pi != null && pi.getId() != null
                    && pi.getId().toString().toLowerCase(Locale.ROOT).contains("harm");
        } catch (Throwable ignored) {
            return false;
        }
    }

    public static boolean isLaserSlot(VehicleEntity vehicle, int seatIndex, int weaponIndex) {
        SeatInfo seat = vehicle.getSeat(seatIndex);
        if (seat == null || weaponIndex < 0 || weaponIndex >= seat.weapons().size()) return false;
        String key = seat.weapons().get(weaponIndex).toLowerCase(Locale.ROOT);
        return key.contains("laser") || key.contains("designator");
    }

    public static boolean isTom6(VehicleEntity vehicle) {
        return vehicle instanceof com.atsuishio.superbwarfare.entity.vehicle.Tom6Entity;
    }

    public static boolean tom6HasMelon(VehicleEntity vehicle) {
        return vehicle instanceof com.atsuishio.superbwarfare.entity.vehicle.Tom6Entity t6 && t6.getHasMelon();
    }

    public static boolean tryReloadTom6Melon(VehicleEntity vehicle) {
        if (!(vehicle instanceof com.atsuishio.superbwarfare.entity.vehicle.Tom6Entity t6) || t6.getHasMelon()) {
            return false;
        }
        t6.modifyGunData("MelonBomb", data -> data.ammo.set(1));
        return t6.getHasMelon();
    }

    // Ensures vehicles crewed by non-PMC/BHQ factions (US, RU, Terrorist, VDF) never sit on 0-ammo
    // magazines when spawned empty, without consuming player ammo items.
    public static void ensureInfiniteFactionMagazinesLoaded(VehicleEntity vehicle) {
        if (vehicle.isWreck()) return;
        if (isTom6(vehicle)) {
            if (!tom6HasMelon(vehicle)) {
                tryReloadTom6Melon(vehicle);
            }
            return;
        }
        int maxSeats = Math.max(1, vehicle.getMaxPassengers());
        for (int s = 0; s < maxSeats; s++) {
            SeatInfo info = vehicle.getSeat(s);
            if (info == null || info.weapons().isEmpty()) continue;
            for (int w = 0; w < info.weapons().size(); w++) {
                GunData gun = gunData(vehicle, s, w);
                if (gun == null) continue;
                try {
                    if (gun.useBackpackAmmo() || gun.reloading()) continue;
                    if (gun.ammo.get() > 0) continue;
                    Integer magObj = gun.get(GunProp.MAGAZINE);
                    final int mag = (magObj != null && magObj > 0) ? magObj : 1;
                    modifyGunDataAndEvict(vehicle, s, w, d -> d.ammo.set(mag));
                } catch (Throwable ignored) {
                }
            }
        }
    }

    // Tom6Entity.baseTick only fires MelonBomb when firstPassenger instanceof Player.
    // Invoke GunData.shoot directly with CCIP release timing so AI pilots can bomb with Tom-6.
    public static boolean tryAiDropTom6Melon(VehicleEntity vehicle, Mob pilot, Vec3 targetPos, Vec3 targetVel) {
        if (!(vehicle instanceof com.atsuishio.superbwarfare.entity.vehicle.Tom6Entity t6)) return false;
        if (!t6.getHasMelon() || t6.onGround() || !(t6.level() instanceof ServerLevel sl)) return false;
        Vec3 vPlane = t6.getDeltaMovement();
        if (vPlane.horizontalDistanceSqr() < 0.25D) return false;
        Vec3 p0 = t6.position().add(0.0D, 0.3D, 0.0D);
        double dy = p0.y - targetPos.y;
        if (dy < 16.0D) return false;

        double g = 0.05D;
        double b = vPlane.y + 0.5D * g;
        double disc = b * b + 2.0D * g * dy;
        if (disc <= 0.0D) return false;
        double tFall = (b + Math.sqrt(disc)) / g;
        if (tFall <= 1.0D || tFall > 220.0D) return false;

        double impX = p0.x + vPlane.x * tFall;
        double impZ = p0.z + vPlane.z * tFall;
        double leadX = targetPos.x + targetVel.x * tFall;
        double leadZ = targetPos.z + targetVel.z * tFall;
        if ((impX - leadX) * (impX - leadX) + (impZ - leadZ) * (impZ - leadZ) > 7.5D * 7.5D) {
            return false;
        }
        final boolean[] fired = {false};
        t6.modifyGunData("MelonBomb", data -> {
            if (!data.hasEnoughAmmoToShoot(t6)) return;
            Vec3 dir = vPlane.lengthSqr() > 1.0E-4D ? vPlane.normalize() : t6.getLookAngle();
            com.atsuishio.superbwarfare.data.gun.ShootParameters params =
                    new com.atsuishio.superbwarfare.data.gun.ShootParameters(
                            t6, pilot, sl, p0, dir, data, 0.0D, false, null, targetPos);
            data.shoot(params);
            fired[0] = true;
        });
        if (fired[0]) {
            sl.playSound(null, t6.blockPosition(), net.minecraft.sounds.SoundEvents.DISPENSER_DISPENSE,
                    net.minecraft.sounds.SoundSource.NEUTRAL, 1.0F, 1.0F);
        }
        return fired[0];
    }

    public static double safeBombDropAgl(VehicleEntity plane, int seat, int slot) {
        GunData gun = gunData(plane, seat, slot);
        if (gun != null) {
            try {
                ProjectileInfo pi = gun.get(GunProp.PROJECTILE);
                if (pi != null && pi.getId() != null) {
                    String pid = pi.getId().toString().toLowerCase(Locale.ROOT);
                    if (pid.contains("mk_84")) return 58.0D;
                    if (pid.contains("mk_82") || pid.contains("sc_250")) return 38.0D;
                }
            } catch (Throwable ignored) {
            }
        }
        return 26.0D;
    }

    // Selects optimal pilot weapon slot for fixed-wing attack / fighter runs (e.g. A-10A Cannon/Rocket/Bomb/Missile).
    // Returns slot index or -1 if none usable.
    public static int selectPlaneAttackWeapon(VehicleEntity plane, int seat, Entity target,
                                              double distH, double agl, boolean preferBomb) {
        SeatInfo info = plane.getSeat(seat);
        if (info == null || info.weapons().isEmpty()) return -1;
        boolean air = isAirEntity(target);
        boolean armored = isArmoredTarget(target);
        int cannonSlot = -1;
        int rocketSlot = -1;
        int bombSlot = -1;
        int agmSlot = -1;
        int aamSlot = -1;
        int scalpSlot = -1;
        int harmSlot = -1;
        ServerLevel sl = plane.level() instanceof ServerLevel s ? s : null;
        boolean targetEmitting = sl != null && UltimaRatioCompat.isEmittingRadar(sl, target);
        for (int i = 0; i < info.weapons().size(); i++) {
            if (isLaserSlot(plane, seat, i)) continue;
            int role = classifySlot(plane, seat, i);
            if (role == UNCLASSIFIED || !hasAmmoForSlot(plane, seat, i)) continue;
            if (isBombSlot(plane, seat, i)) {
                if (bombSlot < 0) bombSlot = i;
            } else if (isRocketSlot(plane, seat, i)) {
                if (rocketSlot < 0) rocketSlot = i;
            } else if (isHarmSlot(plane, seat, i)) {
                if (harmSlot < 0) harmSlot = i;
            } else if (isScalpSlot(plane, seat, i)) {
                if (scalpSlot < 0) scalpSlot = i;
            } else if (role == WEAPON_SPECIAL) {
                if (isAaMissileSlot(plane, seat, i)) {
                    if (aamSlot < 0) aamSlot = i;
                } else if (agmSlot < 0) {
                    agmSlot = i;
                }
            } else if (cannonSlot < 0) {
                cannonSlot = i;
            }
        }
        int chosen = -1;
        if (air) {
            if (aamSlot >= 0) {
                ensureAaMissileAmmoSelected(plane, seat, aamSlot, gunData(plane, seat, aamSlot));
            }
            boolean aamReady = aamSlot >= 0 && isSlotReadyToFire(plane, seat, aamSlot);
            if (aamReady && distH >= 72.0D) chosen = aamSlot;
            else if (cannonSlot >= 0 && distH <= 215.0D) chosen = cannonSlot;
            else if (aamSlot >= 0) chosen = aamSlot;
            else if (cannonSlot >= 0) chosen = cannonSlot;
            else if (rocketSlot >= 0 && distH <= 145.0D) chosen = rocketSlot;
        } else {
            if (agmSlot >= 0) {
                ensureGroundMissileAmmoSelected(plane, seat, agmSlot, gunData(plane, seat, agmSlot));
            }
            if (harmSlot >= 0 && targetEmitting && distH >= 100.0D) {
                chosen = harmSlot;
            } else if (scalpSlot >= 0 && distH >= 165.0D) {
                chosen = scalpSlot;
            } else if (agmSlot >= 0 && armored && distH >= 95.0D) {
                chosen = agmSlot;
            } else if (bombSlot >= 0 && preferBomb && agl >= safeBombDropAgl(plane, seat, bombSlot) - 4.0D) {
                chosen = bombSlot;
            } else if (rocketSlot >= 0 && distH >= 55.0D && distH <= 210.0D
                    && (cannonSlot < 0 || plane.getWeaponHeat(seat) >= 60.0F || !armored)) {
                chosen = rocketSlot;
            } else if (cannonSlot >= 0) {
                chosen = cannonSlot;
            } else if (rocketSlot >= 0) {
                chosen = rocketSlot;
            } else if (bombSlot >= 0 && agl >= safeBombDropAgl(plane, seat, bombSlot) - 4.0D) {
                chosen = bombSlot;
            } else if (agmSlot >= 0) {
                chosen = agmSlot;
            } else if (scalpSlot >= 0) {
                chosen = scalpSlot;
            }
        }
        if (chosen >= 0 && plane.getSelectedWeapon(seat) != chosen) {
            plane.changeWeapon(seat, chosen, false);
        }
        return chosen;
    }

    private static boolean isSlotReadyToFire(VehicleEntity vehicle, int seat, int slot) {
        GunData gun = gunData(vehicle, seat, slot);
        if (gun == null) return false;
        try {
            if (gun.reloading()) return false;
            return gun.canShoot(vehicle.getAmmoSupplier());
        } catch (Throwable ignored) {
            return hasAmmoForSlot(vehicle, seat, slot);
        }
    }

    // Dual-purpose AAM/HARM pylons (UR F-35A AAM, Rafale Meteor) can sit on HARM ammo;
    // switch back to the anti-air missile consumer before air-to-air engagements.
    private static void ensureAaMissileAmmoSelected(VehicleEntity vehicle, int seatIndex, int weaponIndex,
                                                    @Nullable GunData gun) {
        if (gun == null) return;
        try {
            List<AmmoConsumer> consumers = gun.get(GunProp.AMMO_CONSUMER);
            if (consumers == null || consumers.size() <= 1) return;
            int orig = gun.selectedAmmoType.get();
            AmmoConsumer cur = orig >= 0 && orig < consumers.size() ? consumers.get(orig) : null;
            if (cur != null && cur.getAmmo() != null
                    && cur.getAmmo().toLowerCase(Locale.ROOT).contains("anti_air_missile")) {
                return;
            }
            for (int i = 0; i < consumers.size(); i++) {
                AmmoConsumer c = consumers.get(i);
                if (c != null && c.getAmmo() != null
                        && c.getAmmo().toLowerCase(Locale.ROOT).contains("anti_air_missile")) {
                    final int targetIdx = i;
                    modifyGunDataAndEvict(vehicle, seatIndex, weaponIndex, d -> d.changeAmmoConsumer(targetIdx, vehicle));
                    return;
                }
            }
        } catch (Throwable ignored) {
        }
    }

    // Dual-purpose AAM/AGM pylons (e.g. DragonRise F-15E aim120/agm65, J-16) can sit on AAM ammo;
    // switch to the anti-ground missile consumer before ground strikes.
    private static void ensureGroundMissileAmmoSelected(VehicleEntity vehicle, int seatIndex, int weaponIndex,
                                                        @Nullable GunData gun) {
        if (gun == null) return;
        try {
            List<AmmoConsumer> consumers = gun.get(GunProp.AMMO_CONSUMER);
            if (consumers == null || consumers.size() <= 1) return;
            int orig = gun.selectedAmmoType.get();
            AmmoConsumer cur = orig >= 0 && orig < consumers.size() ? consumers.get(orig) : null;
            if (isGroundMissileConsumer(cur)) return;
            GunData probe = probeCopy(gun);
            for (int i = 0; i < consumers.size(); i++) {
                AmmoConsumer c = consumers.get(i);
                if (!isGroundMissileConsumer(c)) continue;
                if (isConsumerStocked(vehicle, gun, probe, i, orig, null)) {
                    final int targetIdx = i;
                    modifyGunDataAndEvict(vehicle, seatIndex, weaponIndex, d -> d.changeAmmoConsumer(targetIdx, vehicle));
                    return;
                }
            }
        } catch (Throwable ignored) {
        }
    }

    private static boolean isGroundMissileConsumer(@Nullable AmmoConsumer c) {
        if (c == null) return false;
        String s = (c.getAmmo() != null ? c.getAmmo() : String.valueOf(c)).toLowerCase(Locale.ROOT);
        return s.contains("anti_ground_missile") || s.contains("agm")
                || s.contains("kh_39") || s.contains("kh25")
                || s.contains("maverick") || s.contains("hellfire");
    }

    public static boolean isWithinBombReleaseWindow(double impX, double impZ,
                                                    double leadX, double leadZ,
                                                    double toleranceBlocks) {
        double dx = impX - leadX;
        double dz = impZ - leadZ;
        return dx * dx + dz * dz <= toleranceBlocks * toleranceBlocks;
    }

    // Exact discrete-Euler server-side CCIP bomb drop solver (VehicleEntity.bombHitPos returns ZERO on server).
    // SBW sets initial bomb velocity v0 = k * vPlane (zero air drag, gravity g = 0.06..0.07).
    public static boolean tryAiDropBombCcip(VehicleEntity plane, Mob pilot, Vec3 targetPos, Vec3 targetVel) {
        int seat = plane.getSeatIndex(pilot);
        if (seat < 0 || !plane.canShoot(pilot)) return false;
        int slot = plane.getSelectedWeapon(seat);
        if (!isBombSlot(plane, seat, slot)) return false;
        if (Math.abs(plane.getRoll()) > 28.0F) return false;

        Vec3 vPlane = plane.getDeltaMovement();
        if (vPlane.horizontalDistanceSqr() < 0.30D) return false; // need >= 0.55 b/t forward airspeed

        GunData gun = gunData(plane, seat, slot);
        double k = 0.95D;
        double g = 0.06D;
        if (gun != null) {
            try {
                Double velObj = gun.get(GunProp.VELOCITY);
                if (velObj != null && velObj > 0.1D) k = velObj;
                Double gObj = gun.get(GunProp.GRAVITY);
                if (gObj != null && gObj > 0.005D) g = gObj;
            } catch (Throwable ignored) {
            }
        }
        Vec3 p0 = plane.getShootPos(pilot, 1.0F);
        double dy = p0.y - targetPos.y;
        if (dy < safeBombDropAgl(plane, seat, slot) - 10.0D) return false;

        Vec3 v0 = vPlane.scale(k);
        double b = v0.y + 0.5D * g;
        double disc = b * b + 2.0D * g * dy;
        if (disc <= 0.0D) return false;
        double tFall = (b + Math.sqrt(disc)) / g;
        if (tFall <= 1.0D || tFall > 260.0D) return false;

        double impX = p0.x + v0.x * tFall;
        double impZ = p0.z + v0.z * tFall;
        double leadX = targetPos.x + targetVel.x * tFall;
        double leadZ = targetPos.z + targetVel.z * tFall;
        // Tolerance matches Mk-82 / 500kg blast radius (12-16m) and single-tick jet travel (~2 blocks/tick)
        if (isWithinBombReleaseWindow(impX, impZ, leadX, leadZ, 13.5D)) {
            plane.vehicleShoot(pilot, (java.util.UUID) null, targetPos);
            return true;
        }
        return false;
    }

    // Fixed-forward plane cannon/rocket/missile fire helper with heat discipline and SCALP null-UUID safety.
    public static boolean tryAiFirePlaneForward(VehicleEntity plane, Mob pilot, Entity target, double coneDeg) {
        int seat = plane.getSeatIndex(pilot);
        if (seat < 0 || !plane.canShoot(pilot)) return false;
        int slot = plane.getSelectedWeapon(seat);
        if (slot < 0) return false;

        // Heat discipline: never overheat GAU-8 / 30mm / .50 cal to 100 lock
        if (!isBombSlot(plane, seat, slot) && !isRocketSlot(plane, seat, slot)
                && classifySlot(plane, seat, slot) != WEAPON_SPECIAL) {
            if (plane.getWeaponHeat(pilot) >= 75.0F) return false;
        }

        Entity aimTarget = target.getVehicle() != null ? target.getVehicle() : target;
        Vec3 targetPos = aimTarget.getBoundingBox().getCenter();
        Vec3 shootPos = plane.getShootPos(pilot, 1.0F);
        Vec3 barrel = plane.getShootVec(pilot, 1.0F);
        if (barrel == null || barrel.lengthSqr() < 1.0E-6D) return false;

        GunData gun = gunData(plane, seat, slot);
        double projVel = gun != null ? plane.getProjectileVelocity(gun) : 20.0D;
        double projGrav = gun != null ? plane.getProjectileGravity(gun) : 0.05D;
        Vec3 alignDir;
        if (classifySlot(plane, seat, slot) == WEAPON_SPECIAL) {
            alignDir = targetPos.subtract(shootPos);
        } else {
            double dist = shootPos.distanceTo(targetPos);
            double tFlight = dist / Math.max(4.0D, projVel);
            Vec3 leadPos = targetPos.add(aimTarget.getDeltaMovement().scale(tFlight))
                    .add(0.0D, 0.5D * projGrav * tFlight * tFlight, 0.0D);
            alignDir = leadPos.subtract(shootPos);
        }
        if (alignDir.lengthSqr() < 1.0E-6D) return false;
        double cos = barrel.normalize().dot(alignDir.normalize());
        if (cos < Math.cos(Math.toRadians(coneDeg))) return false;

        // SCALP-EG reads ONLY targetPos and breaks if targetUUID is non-null.
        // AGM-88 HARM resolves its emitter target from Rwr.ARM_CHOICE keyed by shooter UUID.
        if (isHarmSlot(plane, seat, slot)) {
            UltimaRatioCompat.setHarmTargetChoice(pilot.getUUID(), aimTarget.getStringUUID());
        }
        java.util.UUID targetId = isScalpSlot(plane, seat, slot) ? null : aimTarget.getUUID();
        plane.vehicleShoot(pilot, targetId, targetPos);
        return true;
    }

    // Direct gunship side-turret firing (AC-130H seats 1/2/3 using Directions:["Passenger"]).
    // Aims the gunner mob's look vector directly with ballistic lead so all 3 gunners fire
    // concurrently without clobbering the shared AI_PASSENGER_WEAPON_TARGET_UUID field.
    public static boolean tryAiFireAc130Gunner(VehicleEntity gunship, Mob gunner, Vec3 targetPos,
                                               Vec3 targetVel, @Nullable java.util.UUID targetUuid) {
        int seat = gunship.getSeatIndex(gunner);
        if (seat <= 0 || !gunship.canShoot(gunner)) return false;
        int slot = gunship.getSelectedWeapon(seat);
        if (slot < 0) return false;
        if (gunship.getWeaponHeat(gunner) >= 80.0F) return false;

        Vec3 shootPos = gunship.getShootPos(gunner, 1.0F);
        GunData gun = gunData(gunship, seat, slot);
        double projVel = gun != null ? Math.max(8.0D, gunship.getProjectileVelocity(gun)) : 16.0D;
        double projGrav = gun != null ? gunship.getProjectileGravity(gun) : 0.05D;
        double dist = shootPos.distanceTo(targetPos);
        if (dist > 260.0D || dist < 15.0D) return false;

        double tFlight = dist / projVel;
        Vec3 leadPos = targetPos.add(targetVel.scale(tFlight))
                .add(0.0D, 0.5D * projGrav * tFlight * tFlight, 0.0D);
        Vec3 aimVec = leadPos.subtract(shootPos);
        double horiz = Math.hypot(aimVec.x, aimVec.z);
        if (horiz < 1.0E-3D) return false;

        // Check portside firing arc: target must be roughly on the left beam of the gunship
        double yawRad = Math.toRadians(gunship.getYRot());
        double leftX = Math.cos(yawRad);
        double leftZ = Math.sin(yawRad);
        double portDot = (aimVec.x * leftX + aimVec.z * leftZ) / horiz;
        if (portDot < 0.45D) return false; // outside ~63 deg portside beam arc

        float aimYaw = (float) (net.minecraft.util.Mth.atan2(-aimVec.x, aimVec.z) * (180.0D / Math.PI));
        float aimPitch = (float) (-Math.toDegrees(Math.atan2(aimVec.y, horiz)));
        if (aimPitch < -5.0F || aimPitch > 68.0F) return false;

        gunner.setYRot(aimYaw);
        gunner.setYHeadRot(aimYaw);
        gunner.setXRot(aimPitch);
        gunship.vehicleShoot(gunner, targetUuid, leadPos);
        return true;
    }

    // Unmanned UCAV weapon fire (MQ-9 Reaper / Vsr700Entity where operator does not ride seat 0).
    public static boolean tryAiFireUcavWeapon(VehicleEntity ucav, Mob operator, int slot,
                                              Vec3 targetPos, Vec3 targetVel, @Nullable java.util.UUID targetUuid) {
        if (!(ucav.level() instanceof ServerLevel sl)) return false;
        SeatInfo seat0 = ucav.getSeat(0);
        if (seat0 == null || slot < 0 || slot >= seat0.weapons().size()) return false;
        if (isLaserSlot(ucav, 0, slot)) return false;
        String weaponName = seat0.weapons().get(slot);
        GunData gun = gunData(ucav, 0, slot);
        if (gun == null || !hasAmmoForSlot(ucav, 0, slot)) return false;

        if (ucav.getSelectedWeapon(0) != slot) {
            ucav.changeWeapon(0, slot, false);
        }

        Vec3 shootPos = ucav.getShootPos(weaponName, 1.0F);
        if (shootPos == null || shootPos.lengthSqr() < 1.0E-4D) {
            shootPos = ucav.position().add(0.0D, -0.5D, 0.0D);
        }

        if (isBombSlot(ucav, 0, slot)) {
            if (Math.abs(ucav.getRoll()) > 16.0F) return false;
            Vec3 vPlane = ucav.getDeltaMovement();
            if (vPlane.horizontalDistanceSqr() < 0.30D) return false;
            double dy = shootPos.y - targetPos.y;
            if (dy < safeBombDropAgl(ucav, 0, slot) - 6.0D) return false;
            double k = 0.95D;
            double g = 0.06D;
            try {
                Double velObj = gun.get(GunProp.VELOCITY);
                if (velObj != null && velObj > 0.1D) k = velObj;
                Double gObj = gun.get(GunProp.GRAVITY);
                if (gObj != null && gObj > 0.005D) g = gObj;
            } catch (Throwable ignored) {}
            Vec3 v0 = vPlane.scale(k);
            double b = v0.y + 0.5D * g;
            double disc = b * b + 2.0D * g * dy;
            if (disc <= 0.0D) return false;
            double tFall = (b + Math.sqrt(disc)) / g;
            if (tFall <= 1.0D || tFall > 240.0D) return false;
            double impX = shootPos.x + v0.x * tFall;
            double impZ = shootPos.z + v0.z * tFall;
            double leadX = targetPos.x + targetVel.x * tFall;
            double leadZ = targetPos.z + targetVel.z * tFall;
            if ((impX - leadX) * (impX - leadX) + (impZ - leadZ) * (impZ - leadZ) > 6.5D * 6.5D) {
                return false;
            }
            Vec3 dropDir = vPlane.normalize();
            UltimaRatioCompat.setUcavAim(ucav, shootPos, dropDir);
            final boolean[] dropped = {false};
            final Vec3 fPos = shootPos;
            ucav.modifyGunData(weaponName, data -> {
                if (!data.hasEnoughAmmoToShoot(ucav)) return;
                data.shoot(new com.atsuishio.superbwarfare.data.gun.ShootParameters(
                        ucav, operator, sl, fPos, dropDir, data, 0.0D, false, null, targetPos));
                ucav.afterShoot(data, fPos);
                dropped[0] = true;
            });
            return dropped[0];
        }

        // Guided missile (Hellfire): aim sensor turret & launch directly via ShootParameters
        Vec3 toTarget = targetPos.subtract(shootPos);
        if (toTarget.lengthSqr() < 25.0D) return false;
        Vec3 aimDir = toTarget.normalize();
        UltimaRatioCompat.setUcavAim(ucav, shootPos, aimDir);
        final boolean[] fired = {false};
        final Vec3 fPos = shootPos;
        ucav.modifyGunData(weaponName, data -> {
            if (!data.hasEnoughAmmoToShoot(ucav)) return;
            data.shoot(new com.atsuishio.superbwarfare.data.gun.ShootParameters(
                    ucav, operator, sl, fPos, aimDir, data, 0.0D, false, targetUuid, targetPos));
            ucav.afterShoot(data, fPos);
            ucav.playShootSound3p(operator, data, fPos);
            fired[0] = true;
        });
        return fired[0];
    }
}
