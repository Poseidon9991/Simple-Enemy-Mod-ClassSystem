package com.poseidon.sem_classsystem.compat.sbw;

import com.atsuishio.superbwarfare.entity.projectile.MediumRocketEntity;
import com.atsuishio.superbwarfare.entity.vehicle.MortarEntity;
import com.atsuishio.superbwarfare.entity.vehicle.Type63Entity;
import com.atsuishio.superbwarfare.entity.vehicle.base.VehicleEntity;
import com.atsuishio.superbwarfare.entity.vehicle.utils.VehicleVecUtils;
import com.atsuishio.superbwarfare.init.ModItems;
import com.atsuishio.superbwarfare.item.projectile.MediumRocketItem;
import com.atsuishio.superbwarfare.item.projectile.MortarShellItem;
import com.atsuishio.superbwarfare.tools.TrajectoryCalculator;
import com.poseidon.sem_classsystem.block.VehicleDepotBlockEntity;
import com.poseidon.sem_classsystem.config.ClassSystemConfig;
import com.poseidon.sem_classsystem.item.ArtilleryRadioItem;
import com.poseidon.sem_classsystem.world.DepotSavedData;
import com.poseidon.sem_classsystem.world.PlayerChunkClaims;
import net.minecraft.core.BlockPos;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.util.Mth;
import net.minecraft.util.RandomSource;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import net.minecraftforge.common.capabilities.ForgeCapabilities;
import net.minecraftforge.items.IItemHandler;

import javax.annotation.Nullable;
import java.util.List;
import java.util.UUID;

// Persistent mortar crew claims (UUID + last BlockPos in persistentData NBT so
// quitting/reloading never forgets), TrajectoryCalculator steep-arc solver,
// realistic owned shell extraction (inventory + adjacent container), and friendly-fire veto.
public final class MortarSupport {

    public static final String WEAPON = "Main";
    public static final int TUBE_SLOT = 0;

    private static final String NBT_MORTAR_UUID = "semcs_mortar_uuid";
    private static final String NBT_MORTAR_POS = "semcs_mortar_pos";
    private static final String NBT_MISSION_X = "semcs_mortar_mx";
    private static final String NBT_MISSION_Y = "semcs_mortar_my";
    private static final String NBT_MISSION_Z = "semcs_mortar_mz";
    private static final String NBT_MISSION_UNTIL = "semcs_mortar_m_until";
    private static final String NBT_MISSION_ROUNDS = "semcs_mortar_m_rounds";
    private static final String NBT_MISSION_SHELL = "semcs_mortar_m_shell";
    private static final String NBT_MISSION_ARC = "semcs_mortar_m_arc";
    private static final String NBT_MISSION_PATTERN = "semcs_mortar_m_pat";
    private static final String NBT_MISSION_AIR_WPN = "semcs_mortar_m_airwpn";
    private static final String NBT_MISSION_AUTO_Y = "semcs_mortar_m_autoy";
    private static final String NBT_MISSION_TARGET_ID = "semcs_mortar_m_tid";
    private static final String NBT_MISSION_TARGET_UUID = "semcs_mortar_m_tuuid";
    private static final String NBT_SHOT_X = "semcs_arty_shot_x";
    private static final String NBT_SHOT_Y = "semcs_arty_shot_y";
    private static final String NBT_SHOT_Z = "semcs_arty_shot_z";

    private MortarSupport() {}

    public static boolean hasClaim(Mob mob) {
        return UnitCrewAdapter.data(mob).hasUUID(NBT_MORTAR_UUID);
    }

    @Nullable
    public static UUID getClaimUuid(Mob mob) {
        CompoundTag tag = UnitCrewAdapter.data(mob);
        return tag.hasUUID(NBT_MORTAR_UUID) ? tag.getUUID(NBT_MORTAR_UUID) : null;
    }

    @Nullable
    public static BlockPos getClaimPos(Mob mob) {
        CompoundTag tag = UnitCrewAdapter.data(mob);
        return tag.contains(NBT_MORTAR_POS) ? BlockPos.of(tag.getLong(NBT_MORTAR_POS)) : null;
    }

    public static void claim(Mob mob, MortarEntity mortar) {
        CompoundTag tag = UnitCrewAdapter.data(mob);
        tag.putUUID(NBT_MORTAR_UUID, mortar.getUUID());
        tag.putLong(NBT_MORTAR_POS, mortar.blockPosition().asLong());
    }

    public static void claimType63(Mob mob, Type63Entity type63) {
        CompoundTag tag = UnitCrewAdapter.data(mob);
        tag.putUUID(NBT_MORTAR_UUID, type63.getUUID());
        tag.putLong(NBT_MORTAR_POS, type63.blockPosition().asLong());
    }

    public static void updateClaimPos(Mob mob, MortarEntity mortar) {
        UnitCrewAdapter.data(mob).putLong(NBT_MORTAR_POS, mortar.blockPosition().asLong());
    }

    public static void releaseClaim(Mob mob) {
        CompoundTag tag = UnitCrewAdapter.data(mob);
        tag.remove(NBT_MORTAR_UUID);
        tag.remove(NBT_MORTAR_POS);
        clearFireMission(mob);
    }

    public static void setFireMission(Mob mob, Vec3 pos, long untilGameTime) {
        setFireMission(mob, pos, untilGameTime, 0, 0, 0, 0, 0, false);
    }

    public static void setFireMission(Mob mob, Vec3 pos, long untilGameTime, int salvoRounds,
                                      int shellMode, int arcMode, int patternMode, boolean autoY) {
        setFireMission(mob, pos, untilGameTime, salvoRounds, shellMode, arcMode, patternMode, 0, autoY);
    }

    public static void setFireMission(Mob mob, Vec3 pos, long untilGameTime, int salvoRounds,
                                      int shellMode, int arcMode, int patternMode,
                                      int airWeaponMode, boolean autoY) {
        CompoundTag tag = UnitCrewAdapter.data(mob);
        tag.putDouble(NBT_MISSION_X, pos.x);
        tag.putDouble(NBT_MISSION_Y, pos.y);
        tag.putDouble(NBT_MISSION_Z, pos.z);
        tag.putLong(NBT_MISSION_UNTIL, untilGameTime);
        if (salvoRounds > 0) {
            tag.putInt(NBT_MISSION_ROUNDS, salvoRounds);
        } else {
            tag.remove(NBT_MISSION_ROUNDS);
        }
        tag.putInt(NBT_MISSION_SHELL, shellMode);
        tag.putInt(NBT_MISSION_ARC, arcMode);
        tag.putInt(NBT_MISSION_PATTERN, patternMode);
        tag.putInt(NBT_MISSION_AIR_WPN, airWeaponMode);
        if (autoY) {
            tag.putBoolean(NBT_MISSION_AUTO_Y, true);
        } else {
            tag.remove(NBT_MISSION_AUTO_Y);
        }
        tag.remove(NBT_MISSION_TARGET_ID);
        tag.remove(NBT_MISSION_TARGET_UUID);
        clearCachedShotTarget(mob);
    }

    public static void setEntityFireMission(Mob mob, Entity target, long untilGameTime, int salvoRounds,
                                            int shellMode, int arcMode, int patternMode, int airWeaponMode) {
        setFireMission(mob, target.getBoundingBox().getCenter(), untilGameTime, salvoRounds,
                shellMode, arcMode, patternMode, airWeaponMode, false);
        CompoundTag tag = UnitCrewAdapter.data(mob);
        tag.putInt(NBT_MISSION_TARGET_ID, target.getId());
        tag.putUUID(NBT_MISSION_TARGET_UUID, target.getUUID());
    }

    public static void clearFireMission(Mob mob) {
        CompoundTag tag = UnitCrewAdapter.data(mob);
        tag.remove(NBT_MISSION_X);
        tag.remove(NBT_MISSION_Y);
        tag.remove(NBT_MISSION_Z);
        tag.remove(NBT_MISSION_UNTIL);
        tag.remove(NBT_MISSION_ROUNDS);
        tag.remove(NBT_MISSION_SHELL);
        tag.remove(NBT_MISSION_ARC);
        tag.remove(NBT_MISSION_PATTERN);
        tag.remove(NBT_MISSION_AIR_WPN);
        tag.remove(NBT_MISSION_AUTO_Y);
        tag.remove(NBT_MISSION_TARGET_ID);
        tag.remove(NBT_MISSION_TARGET_UUID);
        clearCachedShotTarget(mob);
    }

    public static int getMissionShellMode(Mob mob) {
        return UnitCrewAdapter.data(mob).getInt(NBT_MISSION_SHELL);
    }

    public static int getMissionArcMode(Mob mob) {
        return UnitCrewAdapter.data(mob).getInt(NBT_MISSION_ARC);
    }

    public static int getMissionPatternMode(Mob mob) {
        return UnitCrewAdapter.data(mob).getInt(NBT_MISSION_PATTERN);
    }

    public static int getMissionAirWeaponMode(Mob mob) {
        return UnitCrewAdapter.data(mob).getInt(NBT_MISSION_AIR_WPN);
    }

    public static boolean isMissionAutoY(Mob mob) {
        return UnitCrewAdapter.data(mob).getBoolean(NBT_MISSION_AUTO_Y);
    }

    public static void clearCachedShotTarget(Mob mob) {
        CompoundTag tag = UnitCrewAdapter.data(mob);
        tag.remove(NBT_SHOT_X);
        tag.remove(NBT_SHOT_Y);
        tag.remove(NBT_SHOT_Z);
    }

    public static void clearVehicleCachedShotTargets(Mob mob) {
        if (mob.getVehicle() instanceof com.atsuishio.superbwarfare.entity.vehicle.base.VehicleEntity v) {
            for (Entity p : v.getPassengers()) {
                if (p instanceof Mob m) {
                    clearCachedShotTarget(m);
                }
            }
            return;
        }
        clearCachedShotTarget(mob);
    }

    // Re-snaps an auto-Y mission's elevation once the target chunk loads so high/low terrain isn't missed.
    @Nullable
    public static Vec3 snapMissionAutoYIfLoaded(Mob mob) {
        Vec3 cur = getActiveFireMission(mob);
        if (cur == null) return null;
        if (!isMissionAutoY(mob) || !(mob.level() instanceof ServerLevel sl)) return cur;
        int bx = Mth.floor(cur.x);
        int bz = Mth.floor(cur.z);
        if (!sl.hasChunkAt(new BlockPos(bx, 0, bz))) return cur;
        double snappedY = sl.getHeight(net.minecraft.world.level.levelgen.Heightmap.Types.MOTION_BLOCKING, bx, bz) + 0.5D;
        Vec3 snapped = new Vec3(cur.x, snappedY, cur.z);
        if (mob.getVehicle() instanceof com.atsuishio.superbwarfare.entity.vehicle.base.VehicleEntity v) {
            for (Entity p : v.getPassengers()) {
                if (p instanceof Mob m && getActiveFireMission(m) != null) {
                    CompoundTag t = UnitCrewAdapter.data(m);
                    t.putDouble(NBT_MISSION_Y, snappedY);
                    t.remove(NBT_MISSION_AUTO_Y);
                    clearCachedShotTarget(m);
                }
            }
        } else {
            CompoundTag t = UnitCrewAdapter.data(mob);
            t.putDouble(NBT_MISSION_Y, snappedY);
            t.remove(NBT_MISSION_AUTO_Y);
            clearCachedShotTarget(mob);
        }
        return snapped;
    }

    public static Vec3 disperseByPattern(Mob mob, Vec3 center, int patternMode, double pointScatter) {
        RandomSource rng = mob.getRandom();
        Vec3 out;
        if (patternMode == com.poseidon.sem_classsystem.item.ArtilleryRadioItem.PATTERN_SPREAD) {
            out = scatter(center, rng, 12.0D);
        } else if (patternMode == com.poseidon.sem_classsystem.item.ArtilleryRadioItem.PATTERN_BOX) {
            double ox = (rng.nextDouble() * 2.0D - 1.0D) * 24.0D;
            double oz = (rng.nextDouble() * 2.0D - 1.0D) * 24.0D;
            out = center.add(ox, 0.0D, oz);
        } else {
            out = pointScatter > 0.0D ? scatter(center, rng, pointScatter) : center;
        }
        if ((patternMode != ArtilleryRadioItem.PATTERN_POINT || isMissionAutoY(mob))
                && mob.level() instanceof ServerLevel sl) {
            int bx = Mth.floor(out.x);
            int bz = Mth.floor(out.z);
            if (sl.hasChunkAt(new BlockPos(bx, 0, bz))) {
                double sy = sl.getHeight(net.minecraft.world.level.levelgen.Heightmap.Types.MOTION_BLOCKING, bx, bz) + 0.5D;
                out = new Vec3(out.x, sy, out.z);
            }
        }
        return out;
    }

    public static Vec3 getOrRollMissionShotTarget(Mob mob, Vec3 basePos) {
        int pat = getMissionPatternMode(mob);
        if (pat == ArtilleryRadioItem.PATTERN_POINT) {
            return basePos;
        }
        CompoundTag tag = UnitCrewAdapter.data(mob);
        if (tag.contains(NBT_SHOT_X)) {
            return new Vec3(tag.getDouble(NBT_SHOT_X), tag.getDouble(NBT_SHOT_Y), tag.getDouble(NBT_SHOT_Z));
        }
        Vec3 rolled = disperseByPattern(mob, basePos, pat, 0.0D);
        tag.putDouble(NBT_SHOT_X, rolled.x);
        tag.putDouble(NBT_SHOT_Y, rolled.y);
        tag.putDouble(NBT_SHOT_Z, rolled.z);
        return rolled;
    }

    // Decrements salvo counter after a shot; clears the fire mission once the requested count is fired.
    public static void consumeFireMissionRound(Mob mob) {
        CompoundTag tag = UnitCrewAdapter.data(mob);
        if (!tag.contains(NBT_MISSION_ROUNDS)) return;
        int rem = tag.getInt(NBT_MISSION_ROUNDS) - 1;
        if (mob.getVehicle() instanceof com.atsuishio.superbwarfare.entity.vehicle.base.VehicleEntity v) {
            for (Entity p : v.getPassengers()) {
                if (p instanceof Mob m && UnitCrewAdapter.isCrewCapable(m)) {
                    if (rem <= 0) {
                        clearFireMission(m);
                    } else {
                        UnitCrewAdapter.data(m).putInt(NBT_MISSION_ROUNDS, rem);
                    }
                }
            }
            return;
        }
        if (rem <= 0) {
            clearFireMission(mob);
        } else {
            tag.putInt(NBT_MISSION_ROUNDS, rem);
        }
    }

    @Nullable
    public static Entity getMissionTargetEntity(Mob mob) {
        CompoundTag tag = UnitCrewAdapter.data(mob);
        if (!tag.contains(NBT_MISSION_UNTIL)) return null;
        if (mob.level().getGameTime() > tag.getLong(NBT_MISSION_UNTIL)) {
            clearFireMission(mob);
            return null;
        }
        if (!tag.hasUUID(NBT_MISSION_TARGET_UUID) && !tag.contains(NBT_MISSION_TARGET_ID)) {
            return null;
        }
        Entity resolved = null;
        if (tag.hasUUID(NBT_MISSION_TARGET_UUID) && mob.level() instanceof ServerLevel sl) {
            resolved = sl.getEntity(tag.getUUID(NBT_MISSION_TARGET_UUID));
        }
        if (resolved == null && tag.contains(NBT_MISSION_TARGET_ID)) {
            resolved = mob.level().getEntity(tag.getInt(NBT_MISSION_TARGET_ID));
        }
        if (resolved == null || !resolved.isAlive()
                || (resolved instanceof VehicleEntity v && v.isWreck())) {
            clearFireMission(mob);
            return null;
        }
        return resolved;
    }

    public static boolean hasEntityFireMission(Mob mob) {
        CompoundTag tag = UnitCrewAdapter.data(mob);
        return tag.contains(NBT_MISSION_UNTIL)
                && (tag.hasUUID(NBT_MISSION_TARGET_UUID) || tag.contains(NBT_MISSION_TARGET_ID));
    }

    @Nullable
    public static Vec3 getActiveFireMission(Mob mob) {
        CompoundTag tag = UnitCrewAdapter.data(mob);
        if (!tag.contains(NBT_MISSION_UNTIL)) return null;
        if (mob.level().getGameTime() > tag.getLong(NBT_MISSION_UNTIL)) {
            clearFireMission(mob);
            return null;
        }
        if (tag.hasUUID(NBT_MISSION_TARGET_UUID) || tag.contains(NBT_MISSION_TARGET_ID)) {
            Entity target = getMissionTargetEntity(mob);
            if (target == null) return null;
            Vec3 livePos = target.getBoundingBox().getCenter();
            tag.putDouble(NBT_MISSION_X, livePos.x);
            tag.putDouble(NBT_MISSION_Y, livePos.y);
            tag.putDouble(NBT_MISSION_Z, livePos.z);
            return livePos;
        }
        return new Vec3(tag.getDouble(NBT_MISSION_X), tag.getDouble(NBT_MISSION_Y), tag.getDouble(NBT_MISSION_Z));
    }

    @Nullable
    public static MortarEntity resolveClaimedMortar(Mob mob) {
        UUID id = getClaimUuid(mob);
        if (id == null) return null;
        if (mob.level() instanceof ServerLevel sl) {
            Entity e = sl.getEntity(id);
            if (e instanceof MortarEntity m) return m;
            if (e != null && !e.isAlive()) {
                releaseClaim(mob);
            }
            return null;
        }
        BlockPos pos = getClaimPos(mob);
        BlockPos center = pos != null ? pos : mob.blockPosition();
        for (MortarEntity m : mob.level().getEntitiesOfClass(
                MortarEntity.class, new AABB(center).inflate(12.0D))) {
            if (id.equals(m.getUUID())) {
                return m;
            }
        }
        return null;
    }

    @Nullable
    public static Type63Entity resolveClaimedType63(Mob mob) {
        UUID id = getClaimUuid(mob);
        if (id == null) return null;
        if (mob.level() instanceof ServerLevel sl) {
            Entity e = sl.getEntity(id);
            if (e instanceof Type63Entity t) return t;
            if (e != null && !e.isAlive()) {
                releaseClaim(mob);
            }
            return null;
        }
        BlockPos pos = getClaimPos(mob);
        BlockPos center = pos != null ? pos : mob.blockPosition();
        for (Type63Entity t : mob.level().getEntitiesOfClass(
                Type63Entity.class, new AABB(center).inflate(12.0D))) {
            if (id.equals(t.getUUID())) {
                return t;
            }
        }
        return null;
    }

    @Nullable
    public static LivingEntity findSpotterTarget(Mob crew, Vec3 origin, double maxRange) {
        // Spotters are frontline allies near the battery; scanning +/-800 blocks visits ~10,000 chunks.
        double spotterScan = Math.min(maxRange, 96.0D);
        AABB box = new AABB(origin.x - spotterScan, origin.y - 48.0D, origin.z - spotterScan,
                origin.x + spotterScan, origin.y + 48.0D, origin.z + spotterScan);
        LivingEntity best = null;
        double bestDistSq = Double.MAX_VALUE;
        for (LivingEntity ally : crew.level().getEntitiesOfClass(LivingEntity.class, box)) {
            if (!ally.isAlive() || !UnitCrewAdapter.isAllied(crew, ally)) continue;
            if (ally instanceof Mob allyMob) {
                LivingEntity t = allyMob.getTarget();
                if (UnitCrewAdapter.isValidTarget(crew, t)) {
                    double dSq = t.distanceToSqr(origin);
                    if (dSq <= maxRange * maxRange && dSq < bestDistSq) {
                        bestDistSq = dSq;
                        best = t;
                    }
                }
                LivingEntity droneSpot = DroneSupport.getSpottedTarget(allyMob);
                if (UnitCrewAdapter.isValidTarget(crew, droneSpot)) {
                    double dSq = droneSpot.distanceToSqr(origin);
                    if (dSq <= maxRange * maxRange && dSq < bestDistSq) {
                        bestDistSq = dSq;
                        best = droneSpot;
                    }
                }
            }
        }
        return best;
    }

    public static boolean isClaimedByOther(Entity indirectWeapon, @Nullable Mob except) {
        UUID mId = indirectWeapon.getUUID();
        for (Mob mob : indirectWeapon.level().getEntitiesOfClass(
                Mob.class, indirectWeapon.getBoundingBox().inflate(48.0D))) {
            if (mob == except || !mob.isAlive() || !UnitCrewAdapter.isCrewCapable(mob)) continue;
            if (mId.equals(getClaimUuid(mob))) return true;
        }
        return false;
    }

    @Nullable
    public static float[] solveAim(MortarEntity mortar, Vec3 aimPos, boolean preferHighArc) {
        double vel = mortar.getProjectileVelocity(WEAPON);
        double grav = mortar.getProjectileGravity(WEAPON);
        if (vel <= 1.0E-4D || grav <= 1.0E-6D) return null;
        List<Vec3> solutions;
        try {
            solutions = TrajectoryCalculator.INSTANCE.calculateShootVectors(
                    mortar.getEyePosition(), aimPos.add(0.0D, -1.0D, 0.0D), vel, grav);
        } catch (Throwable ignored) {
            return null;
        }
        if (solutions == null || solutions.isEmpty()) return null;
        float bestPitch = 0.0F;
        double bestElev = preferHighArc ? -Double.MAX_VALUE : Double.MAX_VALUE;
        boolean found = false;
        for (Vec3 launch : solutions) {
            float pitch = (float) -VehicleVecUtils.getXRotFromVector(launch);
            if (pitch < -mortar.getTurretMaxPitch() || pitch > -mortar.getTurretMinPitch()) continue;
            double elevDeg = Math.toDegrees(Math.atan2(launch.y, Math.hypot(launch.x, launch.z)));
            boolean better = !found || (preferHighArc ? (elevDeg > bestElev) : (elevDeg < bestElev));
            if (better) {
                found = true;
                bestElev = elevDeg;
                bestPitch = pitch;
            }
        }
        return found ? new float[]{bearingTo(mortar, aimPos), bestPitch} : null;
    }

    public static void aimAt(MortarEntity mortar, float yaw, float pitch) {
        mortar.getEntityData().set(MortarEntity.TARGET_YAW, yaw);
        mortar.getEntityData().set(MortarEntity.TARGET_PITCH, pitch);
    }

    public static boolean aimSettled(MortarEntity mortar, float toleranceDeg) {
        float yawErr = Mth.degreesDifferenceAbs(
                mortar.getYRot(), mortar.getEntityData().get(MortarEntity.TARGET_YAW));
        float pitchErr = Mth.degreesDifferenceAbs(
                mortar.getXRot(), mortar.getEntityData().get(MortarEntity.TARGET_PITCH));
        return yawErr <= toleranceDeg && pitchErr <= toleranceDeg;
    }

    public static void stabilizeClaimed(MortarEntity mortar) {
        Vec3 motion = mortar.getDeltaMovement();
        if (motion.horizontalDistanceSqr() > 1.0E-6D || (!mortar.onGround() && Math.abs(motion.y) > 0.05D)) {
            mortar.setDeltaMovement(0.0D, Math.min(0.0D, motion.y), 0.0D);
            mortar.hurtMarked = true;
        }
        if (!mortar.onGround()) {
            mortar.resetFallDistance();
        }
    }

    public static Vec3 scatter(Vec3 target, RandomSource random, double radius) {
        if (radius <= 0.0D) return target;
        double ang = random.nextDouble() * Math.PI * 2.0D;
        double dist = random.nextDouble() * radius;
        return new Vec3(target.x + Math.cos(ang) * dist, target.y, target.z + Math.sin(ang) * dist);
    }

    public static boolean isFriendlyNearImpact(Mob crew, Vec3 impact) {
        double r = ClassSystemConfig.sbwMortarFriendlySafeRadius();
        if (r <= 0.5D) return false;
        AABB box = new AABB(impact.x - r, impact.y - 6.0D, impact.z - r,
                impact.x + r, impact.y + 6.0D, impact.z + r);
        for (LivingEntity e : crew.level().getEntitiesOfClass(LivingEntity.class, box)) {
            if (e.isAlive() && UnitCrewAdapter.isAllied(crew, e)) {
                return true;
            }
        }
        return false;
    }

    public static net.minecraft.world.item.Item rocketItemForShellMode(int shellMode) {
        return switch (shellMode) {
            case ArtilleryRadioItem.SHELL_AP -> ModItems.MEDIUM_ROCKET_AP.get();
            case ArtilleryRadioItem.SHELL_CM -> ModItems.MEDIUM_ROCKET_CM.get();
            default -> ModItems.MEDIUM_ROCKET_HE.get();
        };
    }

    public static boolean matchesRocketShellMode(ItemStack stack, int shellMode) {
        if (!(stack.getItem() instanceof MediumRocketItem rocket)) return false;
        return switch (shellMode) {
            case ArtilleryRadioItem.SHELL_HE, ArtilleryRadioItem.SHELL_AUTO ->
                    rocket.type == MediumRocketEntity.Type.HE;
            case ArtilleryRadioItem.SHELL_AP -> rocket.type == MediumRocketEntity.Type.AP;
            case ArtilleryRadioItem.SHELL_CM -> rocket.type == MediumRocketEntity.Type.CM;
            default -> false;
        };
    }

    public static net.minecraft.world.item.Item mortarShellItemForMode(int shellMode) {
        return shellMode == ArtilleryRadioItem.SHELL_WP
                ? ModItems.MORTAR_SHELL_WP.get()
                : ModItems.MORTAR_SHELL.get();
    }

    public static boolean matchesMortarShellMode(ItemStack stack, int shellMode) {
        if (!(stack.getItem() instanceof MortarShellItem)) return false;
        return switch (shellMode) {
            case ArtilleryRadioItem.SHELL_WP -> stack.is(ModItems.MORTAR_SHELL_WP.get());
            case ArtilleryRadioItem.SHELL_HE -> stack.is(ModItems.MORTAR_SHELL.get());
            default -> true;
        };
    }

    public static boolean hasShell(Mob crew, MortarEntity mortar) {
        return hasShell(crew, mortar, ArtilleryRadioItem.SHELL_AUTO);
    }

    public static boolean hasShell(Mob crew, MortarEntity mortar, int shellMode) {
        net.minecraft.world.item.Item fallback = mortarShellItemForMode(shellMode);
        if (!findIndirectAmmo(crew, mortar, s -> matchesMortarShellMode(s, shellMode), false, fallback).isEmpty()) {
            return true;
        }
        return !findIndirectAmmo(crew, mortar, s -> s.getItem() instanceof MortarShellItem, false, fallback).isEmpty();
    }

    public static boolean hasMediumRocket(Mob crew, Entity originEntity) {
        return !findIndirectAmmo(crew, originEntity, s -> s.getItem() instanceof MediumRocketItem, false,
                ModItems.MEDIUM_ROCKET_HE.get()).isEmpty();
    }

    public static boolean hasMatchingMediumRocket(Mob crew, Entity originEntity, int shellMode) {
        if (shellMode != ArtilleryRadioItem.SHELL_HE
                && shellMode != ArtilleryRadioItem.SHELL_AP
                && shellMode != ArtilleryRadioItem.SHELL_CM) {
            return hasMediumRocket(crew, originEntity);
        }
        return !findIndirectAmmo(crew, originEntity, s -> matchesRocketShellMode(s, shellMode), false,
                rocketItemForShellMode(shellMode)).isEmpty();
    }

    public static int countShells(Mob crew, MortarEntity mortar) {
        return countIndirectAmmo(crew, mortar, s -> s.getItem() instanceof MortarShellItem);
    }

    public static int countMediumRockets(Mob crew, Entity originEntity) {
        return countIndirectAmmo(crew, originEntity, s -> s.getItem() instanceof MediumRocketItem);
    }

    public static int countMediumRocketsInCrewInventories(VehicleEntity vehicle) {
        int total = 0;
        for (Entity p : vehicle.getPassengers()) {
            if (!(p instanceof Mob m) || !m.isAlive() || !UnitCrewAdapter.isCrewCapable(m)) continue;
            if (!UnitCrewAdapter.isOwned(m)) {
                return -1;
            }
            IItemHandler inv = UnitCrewAdapter.getInventory(m);
            if (inv != null) {
                total += countInHandler(inv, s -> s.getItem() instanceof MediumRocketItem);
            }
        }
        return total;
    }

    private static boolean canAccessContainer(ServerLevel sl, BlockPos p, @Nullable BlockEntity be, @Nullable UUID actor) {
        if (be == null || actor == null) return false;
        if (be instanceof VehicleDepotBlockEntity depot) {
            UUID dOwner = depot.ownerUuid();
            return dOwner == null || DepotSavedData.canAccess(sl, actor, dOwner);
        }
        UUID chunkOwner = PlayerChunkClaims.get(sl.getServer().overworld())
                .ownerOf(sl.dimension().location().toString(), p);
        return chunkOwner == null || DepotSavedData.canAccess(sl, actor, chunkOwner);
    }

    public static int countVehicleMediumRockets(VehicleEntity vehicle) {
        int loaded = 0;
        for (ItemStack s : vehicle.getItems()) {
            if (!s.isEmpty() && s.getItem() instanceof MediumRocketItem) {
                loaded += s.getCount();
            }
        }
        int crewReserve = countMediumRocketsInCrewInventories(vehicle);
        if (crewReserve < 0) {
            return -1;
        }
        UUID actor = null;
        for (Entity p : vehicle.getPassengers()) {
            if (p instanceof Mob m && m.isAlive() && UnitCrewAdapter.isOwned(m)) {
                actor = UnitCrewAdapter.getOwnerUuid(m);
                if (actor != null) break;
            }
        }
        int containerReserve = 0;
        if (vehicle.level() instanceof ServerLevel sl && actor != null) {
            BlockPos origin = vehicle.blockPosition();
            for (BlockPos p : BlockPos.betweenClosed(origin.offset(-3, -1, -3), origin.offset(3, 2, 3))) {
                BlockEntity be = sl.getBlockEntity(p);
                if (!canAccessContainer(sl, p, be, actor)) continue;
                IItemHandler handler = be.getCapability(ForgeCapabilities.ITEM_HANDLER).resolve().orElse(null);
                if (handler != null) {
                    containerReserve += countInHandler(handler, s -> s.getItem() instanceof MediumRocketItem);
                }
            }
        }
        return loaded + crewReserve + containerReserve;
    }

    private static int countIndirectAmmo(Mob crew, Entity originEntity,
                                         java.util.function.Predicate<ItemStack> match) {
        if (!UnitCrewAdapter.isOwned(crew)) {
            return -1;
        }
        int total = 0;
        IItemHandler inv = UnitCrewAdapter.getInventory(crew);
        if (inv != null) {
            total += countInHandler(inv, match);
        }
        if (originEntity instanceof VehicleEntity veh) {
            for (Entity p : veh.getPassengers()) {
                if (p instanceof Mob m && m != crew && m.isAlive()
                        && UnitCrewAdapter.isOwned(m) && UnitCrewAdapter.isAllied(crew, m)) {
                    IItemHandler pInv = UnitCrewAdapter.getInventory(m);
                    if (pInv != null) {
                        total += countInHandler(pInv, match);
                    }
                }
            }
        }
        if (crew.level() instanceof ServerLevel sl) {
            UUID actor = UnitCrewAdapter.getOwnerUuid(crew);
            BlockPos origin = originEntity.blockPosition();
            for (BlockPos p : BlockPos.betweenClosed(origin.offset(-3, -1, -3), origin.offset(3, 2, 3))) {
                BlockEntity be = sl.getBlockEntity(p);
                if (!canAccessContainer(sl, p, be, actor)) continue;
                IItemHandler handler = be.getCapability(ForgeCapabilities.ITEM_HANDLER).resolve().orElse(null);
                if (handler != null) {
                    total += countInHandler(handler, match);
                }
            }
        }
        return total;
    }

    private static int countInHandler(IItemHandler handler, java.util.function.Predicate<ItemStack> match) {
        int sum = 0;
        for (int slot = 0; slot < handler.getSlots(); slot++) {
            ItemStack s = handler.getStackInSlot(slot);
            if (!s.isEmpty() && match.test(s)) {
                sum += s.getCount();
            }
        }
        return sum;
    }

    // Owned crews pull real MortarShellItem from unit inventory or adjacent chest/crate (<= 4 blocks).
    // Honors ArtilleryRadioItem.SHELL_WP / SHELL_HE when matching shells exist, falling back to any mortar shell.
    // Hostile crews (when enabled) issue the requested shell type (WP or HE).
    public static ItemStack takeShell(Mob crew, MortarEntity mortar) {
        return takeShell(crew, mortar, ArtilleryRadioItem.SHELL_AUTO);
    }

    public static ItemStack takeShell(Mob crew, MortarEntity mortar, int shellMode) {
        net.minecraft.world.item.Item fallback = mortarShellItemForMode(shellMode);
        if (!UnitCrewAdapter.isOwned(crew)) {
            return new ItemStack(fallback);
        }
        if (shellMode == ArtilleryRadioItem.SHELL_WP || shellMode == ArtilleryRadioItem.SHELL_HE) {
            ItemStack preferred = findIndirectAmmo(crew, mortar,
                    s -> matchesMortarShellMode(s, shellMode), true, fallback);
            if (!preferred.isEmpty()) {
                return preferred;
            }
        }
        return findIndirectAmmo(crew, mortar, s -> s.getItem() instanceof MortarShellItem, true, fallback);
    }

    public static ItemStack takeMediumRocket(Mob crew, Entity originEntity, int shellMode) {
        net.minecraft.world.item.Item fallback = rocketItemForShellMode(shellMode);
        if (!UnitCrewAdapter.isOwned(crew)) {
            return new ItemStack(fallback);
        }
        ItemStack preferred = findIndirectAmmo(crew, originEntity, s -> matchesRocketShellMode(s, shellMode), true, fallback);
        if (!preferred.isEmpty()) {
            return preferred;
        }
        return findIndirectAmmo(crew, originEntity, s -> s.getItem() instanceof MediumRocketItem, true, fallback);
    }

    private static ItemStack findIndirectAmmo(Mob crew, Entity originEntity,
                                              java.util.function.Predicate<ItemStack> match,
                                              boolean extract, net.minecraft.world.item.Item hostileFallback) {
        if (!UnitCrewAdapter.isOwned(crew)) {
            return new ItemStack(hostileFallback);
        }
        IItemHandler inv = UnitCrewAdapter.getInventory(crew);
        if (inv != null) {
            ItemStack found = scanHandlerForAmmo(inv, match, extract);
            if (!found.isEmpty()) return found;
        }
        if (originEntity instanceof VehicleEntity veh) {
            for (Entity p : veh.getPassengers()) {
                if (p instanceof Mob m && m != crew && m.isAlive()
                        && UnitCrewAdapter.isOwned(m) && UnitCrewAdapter.isAllied(crew, m)) {
                    IItemHandler pInv = UnitCrewAdapter.getInventory(m);
                    if (pInv != null) {
                        ItemStack found = scanHandlerForAmmo(pInv, match, extract);
                        if (!found.isEmpty()) return found;
                    }
                }
            }
        }
        if (crew.level() instanceof ServerLevel sl) {
            UUID actor = UnitCrewAdapter.getOwnerUuid(crew);
            BlockPos origin = originEntity.blockPosition();
            for (BlockPos p : BlockPos.betweenClosed(origin.offset(-3, -1, -3), origin.offset(3, 2, 3))) {
                BlockEntity be = sl.getBlockEntity(p);
                if (!canAccessContainer(sl, p, be, actor)) continue;
                IItemHandler handler = be.getCapability(ForgeCapabilities.ITEM_HANDLER).resolve().orElse(null);
                if (handler == null) continue;
                ItemStack found = scanHandlerForAmmo(handler, match, extract);
                if (!found.isEmpty()) return found;
            }
        }
        return ItemStack.EMPTY;
    }

    private static ItemStack scanHandlerForAmmo(IItemHandler handler,
                                                java.util.function.Predicate<ItemStack> match,
                                                boolean extract) {
        for (int slot = 0; slot < handler.getSlots(); slot++) {
            ItemStack s = handler.getStackInSlot(slot);
            if (!s.isEmpty() && match.test(s)) {
                return extract ? handler.extractItem(slot, 1, false) : s;
            }
        }
        return ItemStack.EMPTY;
    }

    private static float bearingTo(MortarEntity mortar, Vec3 aimPos) {
        Vec3 eye = mortar.getEyePosition();
        return Mth.wrapDegrees((float) (Mth.atan2(aimPos.z - eye.z, aimPos.x - eye.x) * Mth.RAD_TO_DEG) - 90.0F);
    }
}
