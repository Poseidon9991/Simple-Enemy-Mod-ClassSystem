package com.poseidon.sem_classsystem.compat.sbw.naval;

import com.atsuishio.superbwarfare.entity.vehicle.base.VehicleEntity;
import com.poseidon.sem_classsystem.block.NavalPierBlock;
import com.poseidon.sem_classsystem.compat.sbw.UltimaRatioCompat;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.util.Mth;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.Vec3;

import javax.annotation.Nullable;

// Water-depth, hull-draft, beam-clearance, and shoreline dock-berth evaluator for naval vessels.
// Non-blocking: never loads unloaded chunks.
public final class NavalNodeEvaluator {

    public record HullProfile(int beamRadius, int minDraft, int preferredDraft, int gridStep) {}

    private NavalNodeEvaluator() {}

    public static HullProfile profileOf(VehicleEntity ship) {
        if (UltimaRatioCompat.isTriomphant(ship) || ship.getBbWidth() > 10.0F) {
            return new HullProfile(3, 4, 7, 4);
        }
        if (ship.getBbWidth() > 3.0F) {
            return new HullProfile(2, 2, 3, 2);
        }
        return new HullProfile(1, 1, 2, 2);
    }

    // Returns water column depth starting at or just below refY (0 = dry/blocked/unloaded).
    public static int waterDepthAt(Level level, int x, int refY, int z, BlockPos.MutableBlockPos m) {
        if (!level.hasChunk(x >> 4, z >> 4)) return 0;

        // Locate water surface within [-2, +4] of refY (handles submerged submarines cleanly)
        int surfY = Integer.MIN_VALUE;
        for (int dy = 4; dy >= -2; dy--) {
            int y = refY + dy;
            if (!level.getFluidState(m.set(x, y, z)).isEmpty()) {
                surfY = y;
                break;
            }
        }
        if (surfY == Integer.MIN_VALUE) return 0;

        // Reject solid overhead bridges/structures right on the waterline
        for (int dy = 1; dy <= 2; dy++) {
            m.set(x, surfY + dy, z);
            BlockState st = level.getBlockState(m);
            if (!st.isAir() && st.getFluidState().isEmpty() && !st.getCollisionShape(level, m).isEmpty()) {
                return 0;
            }
        }

        int depth = 0;
        for (int y = surfY; y >= surfY - 20 && y >= level.getMinBuildHeight(); y--) {
            if (!level.getFluidState(m.set(x, y, z)).isEmpty()) {
                depth++;
            } else {
                break;
            }
        }
        return depth;
    }

    public static int waterSurfaceY(Level level, int x, int refY, int z, BlockPos.MutableBlockPos m) {
        if (!level.hasChunk(x >> 4, z >> 4)) return refY;
        for (int y = Math.min(level.getMaxBuildHeight() - 1, refY + 24); y >= Math.max(level.getMinBuildHeight(), refY - 12); y--) {
            if (!level.getFluidState(m.set(x, y, z)).isEmpty()) {
                return y;
            }
        }
        return refY;
    }

    // Returns navigation malus >= 0 for a candidate cell, or -1F if impassable.
    public static float cellMalus(Level level, int x, int refY, int z, HullProfile profile,
                                  BlockPos.MutableBlockPos m) {
        int centerDepth = waterDepthAt(level, x, refY, z, m);
        if (centerDepth < profile.minDraft()) {
            return -1.0F;
        }
        float malus = centerDepth < profile.preferredDraft() ? 24.0F : 0.0F;
        int br = profile.beamRadius();
        // Check 4-neighbor beam footprint so wide hulls never scrape banks
        for (int i = 0; i < 4; i++) {
            int ox = i == 0 ? br : (i == 1 ? -br : 0);
            int oz = i == 2 ? br : (i == 3 ? -br : 0);
            int d = waterDepthAt(level, x + ox, refY, z + oz, m);
            if (d == 0) {
                return -1.0F;
            }
            if (d < profile.minDraft()) {
                malus += 18.0F;
            }
        }
        // Soft coastal buffer ring keeps ships centered in open channels
        int pad = br + 2;
        if (waterDepthAt(level, x + pad, refY, z, m) == 0
                || waterDepthAt(level, x - pad, refY, z, m) == 0
                || waterDepthAt(level, x, refY, z + pad, m) == 0
                || waterDepthAt(level, x, refY, z - pad, m) == 0) {
            malus += 12.0F;
        }
        return malus;
    }

    // Finds a navigable dock berth directly seaward of a NavalPierBlock (honors FACING first).
    @Nullable
    public static Vec3 findDockBerth(Level level, BlockPos pierPos, VehicleEntity ship) {
        if (!level.isLoaded(pierPos)) return null;
        HullProfile prof = profileOf(ship);
        BlockState st = level.getBlockState(pierPos);
        Direction facing = (st.getBlock() instanceof NavalPierBlock)
                ? NavalPierBlock.pierFacing(st)
                : Direction.NORTH;
        int refY = pierPos.getY();
        BlockPos.MutableBlockPos m = new BlockPos.MutableBlockPos();

        // 1. Prefer seaward corridor along pier FACING
        for (int r = 3; r <= 12; r++) {
            int bx = pierPos.getX() + facing.getStepX() * r;
            int bz = pierPos.getZ() + facing.getStepZ() * r;
            int d = waterDepthAt(level, bx, refY, bz, m);
            if (d >= Math.max(1, prof.minDraft() - 1)) {
                int sy = waterSurfaceY(level, bx, refY, bz, m);
                return new Vec3(bx + 0.5D, sy + 0.5D, bz + 0.5D);
            }
        }

        // 2. Fallback: nearest navigable water cell in expanding square ring around pier
        for (int r = 2; r <= 12; r++) {
            for (int dx = -r; dx <= r; dx++) {
                for (int dz = -r; dz <= r; dz++) {
                    if (Math.abs(dx) != r && Math.abs(dz) != r) continue;
                    int bx = pierPos.getX() + dx;
                    int bz = pierPos.getZ() + dz;
                    int d = waterDepthAt(level, bx, refY, bz, m);
                    if (d >= Math.max(1, prof.minDraft() - 1)) {
                        int sy = waterSurfaceY(level, bx, refY, bz, m);
                        return new Vec3(bx + 0.5D, sy + 0.5D, bz + 0.5D);
                    }
                }
            }
        }
        return null;
    }

    public static boolean hasAdjacentWater(Level level, BlockPos pierPos, int minDepth) {
        BlockPos.MutableBlockPos m = new BlockPos.MutableBlockPos();
        for (int dx = -8; dx <= 8; dx += 2) {
            for (int dz = -8; dz <= 8; dz += 2) {
                if (waterDepthAt(level, pierPos.getX() + dx, pierPos.getY(), pierPos.getZ() + dz, m) >= minDepth) {
                    return true;
                }
            }
        }
        return false;
    }

    @Nullable
    public static BlockPos findOpenWaterSpawn(Level level, BlockPos origin, int radius, int minDepth) {
        BlockPos.MutableBlockPos m = new BlockPos.MutableBlockPos();
        for (int attempt = 0; attempt < 24; attempt++) {
            int ox = origin.getX() + (level.random.nextInt(radius * 2 + 1) - radius);
            int oz = origin.getZ() + (level.random.nextInt(radius * 2 + 1) - radius);
            if (!level.hasChunk(ox >> 4, oz >> 4)) continue;
            int depth = waterDepthAt(level, ox, origin.getY(), oz, m);
            if (depth >= minDepth) {
                int sy = waterSurfaceY(level, ox, origin.getY(), oz, m);
                return new BlockPos(ox, sy, oz);
            }
        }
        return null;
    }
}
