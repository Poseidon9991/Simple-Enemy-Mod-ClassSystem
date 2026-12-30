package com.poseidon.sem_classsystem.compat.sbw.air;

import com.atsuishio.superbwarfare.entity.vehicle.base.VehicleEntity;
import com.poseidon.sem_classsystem.compat.sbw.UnitCrewAdapter;
import com.poseidon.sem_classsystem.compat.sbw.VehicleWeapons;
import com.poseidon.sem_classsystem.compat.sbw.ground.BoardVehicleGoal;
import net.minecraft.core.BlockPos;
import net.minecraft.core.particles.ParticleTypes;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.tags.BlockTags;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.levelgen.Heightmap;
import net.nekoyuni.SimpleEnemyMod.entity.ai.orders.OrderType;
import net.nekoyuni.SimpleEnemyMod.entity.unit.PmcUnitEntity;

import javax.annotation.Nullable;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;
import java.util.UUID;

// Handles transport helicopter infantry deployment: lands cleanly on clear LZs OR hovers
// at ~10m AGL and fast-ropes passenger infantry down safely onto the terrain.
public final class HeliTransportSupport {

    public static final class RopeSlide {
        final Mob rider;
        final double anchorX;
        final double anchorZ;
        final double groundY;
        final long startTick;

        RopeSlide(Mob rider, double anchorX, double anchorZ, double groundY, long startTick) {
            this.rider = rider;
            this.anchorX = anchorX;
            this.anchorZ = anchorZ;
            this.groundY = groundY;
            this.startTick = startTick;
        }
    }

    public static final class PlayerRopeSlide {
        final UUID playerId;
        final ResourceKey<Level> dimension;
        final double anchorX;
        final double anchorZ;
        final double groundY;
        final long startTick;

        PlayerRopeSlide(UUID playerId, ResourceKey<Level> dimension,
                        double anchorX, double anchorZ, double groundY, long startTick) {
            this.playerId = playerId;
            this.dimension = dimension;
            this.anchorX = anchorX;
            this.anchorZ = anchorZ;
            this.groundY = groundY;
            this.startTick = startTick;
        }
    }

    private static final java.util.Map<UUID, PlayerRopeSlide> PLAYER_ROPES = new java.util.concurrent.ConcurrentHashMap<>();

    private HeliTransportSupport() {}

    public static void clearPlayerRappels() {
        PLAYER_ROPES.clear();
    }

    public static boolean hasArmedDoorGunner(VehicleEntity heli, Mob pilot) {
        for (Entity p : heli.getPassengers()) {
            if (p == pilot || !(p instanceof Mob mob) || !mob.isAlive()) continue;
            if (UnitCrewAdapter.isCrewCapable(mob) && VehicleWeapons.controlsVehicleWeapon(mob)) {
                return true;
            }
        }
        return false;
    }

    // Launches a safe player fast-rope descent from an airborne helicopter (<= 48m AGL over dry ground).
    public static boolean startPlayerRappel(ServerPlayer player, VehicleEntity heli) {
        if (heli.onGround() || heli.isWreck()) return false;
        double yawRad = Math.toRadians(heli.getYRot());
        double rx = -Math.cos(yawRad);
        double rz = -Math.sin(yawRad);
        double sideOff = heli.getBbWidth() * 0.48D + 0.95D;
        double ax = heli.getX() + rx * sideOff;
        double az = heli.getZ() + rz * sideOff;
        int bx = Mth.floor(ax);
        int bz = Mth.floor(az);
        if (HeliTerrainScanner.isWaterOrHazard(heli.level(), bx, bz)) {
            ax = heli.getX() - rx * sideOff;
            az = heli.getZ() - rz * sideOff;
            if (HeliTerrainScanner.isWaterOrHazard(heli.level(), Mth.floor(ax), Mth.floor(az))) {
                return false;
            }
        }
        double groundY = resolveFloorY(heli.level(), ax, az, heli.getY());
        double agl = heli.getY() - groundY;
        if (agl < 2.0D || agl > 52.0D) return false;

        player.stopRiding();
        player.setNoGravity(true);
        player.fallDistance = 0.0F;
        player.teleportTo(ax, Math.max(groundY + 0.5D, heli.getY() - 0.7D), az);
        player.setDeltaMovement(0.0D, -0.36D, 0.0D);
        player.hurtMarked = true;
        PLAYER_ROPES.put(player.getUUID(),
                new PlayerRopeSlide(player.getUUID(), heli.level().dimension(), ax, az, groundY, heli.level().getGameTime()));
        return true;
    }

    public static void tickPlayerRappels(ServerLevel level) {
        if (PLAYER_ROPES.isEmpty()) return;
        long now = level.getGameTime();
        var it = PLAYER_ROPES.entrySet().iterator();
        while (it.hasNext()) {
            PlayerRopeSlide rs = it.next().getValue();
            if (!rs.dimension.equals(level.dimension())) continue;
            ServerPlayer player = level.getServer().getPlayerList().getPlayer(rs.playerId);
            if (player == null || !player.isAlive() || player.level() != level || player.isPassenger()) {
                if (player != null && player.isNoGravity()) {
                    player.setNoGravity(false);
                }
                it.remove();
                continue;
            }
            long age = now - rs.startTick;
            boolean done = player.onGround() || player.getY() <= rs.groundY + 0.35D || age >= 140L
                    || player.isInWater() || player.getAbilities().flying;
            if (done) {
                player.setNoGravity(false);
                player.fallDistance = 0.0F;
                player.setDeltaMovement(0.0D, 0.0D, 0.0D);
                player.hurtMarked = true;
                level.sendParticles(ParticleTypes.CLOUD,
                        player.getX(), player.getY() + 0.1D, player.getZ(),
                        5, 0.25D, 0.05D, 0.25D, 0.02D);
                it.remove();
                continue;
            }
            player.setNoGravity(true);
            player.fallDistance = 0.0F;
            double nextY = Math.max(rs.groundY, player.getY() - 0.38D);
            player.setPos(rs.anchorX, nextY, rs.anchorZ);
            player.setDeltaMovement(0.0D, -0.38D, 0.0D);
            player.hurtMarked = true;
            if (age % 3L == 0L) {
                level.sendParticles(ParticleTypes.POOF,
                        rs.anchorX, player.getY() + 1.4D, rs.anchorZ,
                        1, 0.04D, 0.35D, 0.04D, 0.0D);
            }
        }
    }

    public static boolean hasPlayerPassenger(VehicleEntity vehicle) {
        for (Entity p : vehicle.getPassengers()) {
            if (p instanceof Player) {
                return true;
            }
        }
        return false;
    }

    private static void enableCombatOnDeploy(Mob mob) {
        if (mob instanceof PmcUnitEntity pmc && pmc.getOrder() == OrderType.HOLD_POSITION) {
            pmc.setOrder(OrderType.FREE_FIRE);
        }
    }

    public static boolean hasDeployableCargo(VehicleEntity heli, Mob pilot) {
        for (Entity p : heli.getPassengers()) {
            if (p == pilot || !(p instanceof Mob mob) || !mob.isAlive()) continue;
            if (!UnitCrewAdapter.isCrewCapable(mob)) continue;
            // Door gunners stay manned on armed seats; unarmed cargo seats deploy into combat
            if (!VehicleWeapons.controlsVehicleWeapon(mob)) {
                return true;
            }
        }
        return false;
    }

    // Disembarks all unarmed cargo troops (leaves door gunners inside unless forceAll is true)
    public static void dismountCargoOnGround(VehicleEntity heli, Mob pilot, boolean forceAll) {
        List<Entity> copy = new ArrayList<>(heli.getPassengers());
        for (Entity p : copy) {
            if (!(p instanceof Mob mob) || !UnitCrewAdapter.isCrewCapable(mob)) continue;
            if (!forceAll && (mob == pilot || VehicleWeapons.controlsVehicleWeapon(mob))) continue;
            BoardVehicleGoal.clearVehicle(mob);
            BoardVehicleGoal.rememberParkedVehicle(mob, heli);
            mob.stopRiding();
            enableCombatOnDeploy(mob);
        }
    }

    @Nullable
    public static RopeSlide tryStartNextRope(VehicleEntity heli, Mob pilot, boolean rightSide, List<RopeSlide> active) {
        if (active.size() >= 2) return null;
        for (Entity p : List.copyOf(heli.getPassengers())) {
            if (p == pilot || !(p instanceof Mob mob) || !mob.isAlive()) continue;
            if (!UnitCrewAdapter.isCrewCapable(mob)) continue;
            if (VehicleWeapons.controlsVehicleWeapon(mob)) continue;
            boolean already = false;
            for (RopeSlide r : active) {
                if (r.rider.getId() == mob.getId()) {
                    already = true;
                    break;
                }
            }
            if (already) continue;

            double yawRad = Math.toRadians(heli.getYRot());
            double rx = -Math.cos(yawRad);
            double rz = -Math.sin(yawRad);
            double sideOff = (rightSide ? 1.0D : -1.0D) * (heli.getBbWidth() * 0.45D + 0.9D);
            double ax = heli.getX() + rx * sideOff;
            double az = heli.getZ() + rz * sideOff;
            double groundY = resolveFloorY(heli.level(), ax, az, heli.getY());

            BoardVehicleGoal.clearVehicle(mob);
            BoardVehicleGoal.rememberParkedVehicle(mob, heli);
            mob.stopRiding();
            enableCombatOnDeploy(mob);
            mob.setPos(ax, Math.max(groundY + 0.5D, heli.getY() - 0.8D), az);
            mob.setDeltaMovement(0.0D, -0.32D, 0.0D);
            mob.setNoGravity(true);
            mob.getPersistentData().putLong("semcs_rappelling_until", heli.level().getGameTime() + 100L);
            mob.fallDistance = 0.0F;
            return new RopeSlide(mob, ax, az, groundY, heli.level().getGameTime());
        }
        return null;
    }

    public static void tickActiveRopes(Level level, List<RopeSlide> active) {
        long now = level.getGameTime();
        Iterator<RopeSlide> it = active.iterator();
        while (it.hasNext()) {
            RopeSlide rs = it.next();
            Mob mob = rs.rider;
            if (!mob.isAlive() || mob.isRemoved()) {
                it.remove();
                continue;
            }
            long age = now - rs.startTick;
            boolean reachedGround = mob.onGround() || mob.getY() <= rs.groundY + 0.25D || age >= 90L;
            if (reachedGround) {
                mob.setNoGravity(false);
                mob.getPersistentData().remove("semcs_rappelling_until");
                mob.fallDistance = 0.0F;
                mob.setDeltaMovement(0.0D, 0.0D, 0.0D);
                if (level instanceof ServerLevel sl) {
                    sl.sendParticles(ParticleTypes.CLOUD, mob.getX(), mob.getY() + 0.1D, mob.getZ(),
                            4, 0.25D, 0.05D, 0.25D, 0.02D);
                }
                it.remove();
                continue;
            }
            mob.setNoGravity(true);
            mob.fallDistance = 0.0F;
            double nextY = Math.max(rs.groundY, mob.getY() - 0.36D);
            mob.setPos(rs.anchorX, nextY, rs.anchorZ);
            mob.setDeltaMovement(0.0D, -0.36D, 0.0D);
            if (level instanceof ServerLevel sl && age % 3L == 0L) {
                sl.sendParticles(ParticleTypes.POOF, rs.anchorX, mob.getY() + 1.4D, rs.anchorZ,
                        1, 0.04D, 0.35D, 0.04D, 0.0D);
            }
        }
    }

    public static void releaseAllRopes(List<RopeSlide> active) {
        for (RopeSlide rs : active) {
            if (rs.rider.isAlive()) {
                rs.rider.setNoGravity(false);
                if (rs.rider.onGround()) {
                    rs.rider.getPersistentData().remove("semcs_rappelling_until");
                } else {
                    rs.rider.getPersistentData().putLong("semcs_rappelling_until",
                            rs.rider.level().getGameTime() + 60L);
                }
                rs.rider.fallDistance = 0.0F;
            }
        }
        active.clear();
    }

    private static double resolveFloorY(Level level, double x, double z, double fallbackMaxY) {
        int bx = Mth.floor(x);
        int bz = Mth.floor(z);
        if (!level.hasChunk(bx >> 4, bz >> 4)) {
            return fallbackMaxY - 10.0D;
        }
        int startY = Math.min(Mth.floor(fallbackMaxY) - 1, level.getMaxBuildHeight() - 1);
        int minY = Math.max(level.getMinBuildHeight(), startY - 48);
        BlockPos.MutableBlockPos p = new BlockPos.MutableBlockPos();
        for (int y = startY; y >= minY; y--) {
            p.set(bx, y, bz);
            BlockState s = level.getBlockState(p);
            if (!s.is(BlockTags.LEAVES) && !s.getCollisionShape(level, p).isEmpty()) {
                return y + 1.0D;
            }
        }
        int motionY = level.getHeight(Heightmap.Types.MOTION_BLOCKING_NO_LEAVES, bx, bz);
        return Math.min(fallbackMaxY, Math.max(level.getMinBuildHeight() + 1, motionY));
    }
}
