package com.poseidon.sem_classsystem.compat.sbw.air;

import com.atsuishio.superbwarfare.entity.vehicle.base.VehicleEntity;
import net.minecraft.core.BlockPos;
import net.minecraft.tags.BlockTags;
import net.minecraft.util.Mth;
import net.minecraft.world.level.ClipContext;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;

import javax.annotation.Nullable;

// Non-blocking terrain, water, tree-canopy, and cliff scanner for AI helicopter flight & landing.
// Only inspects loaded chunks so distant flight waypoints never stall the server thread.
public final class HeliTerrainScanner {

    private static final int[][] LANDING_CORNER_OFFSETS = { {-2, -2}, {2, -2}, {-2, 2}, {2, 2} };
    private static final int[][] LANDING_HEADROOM_OFFSETS = { {-2, -2}, {2, -2}, {-2, 2}, {2, 2}, {0, 0} };

    private HeliTerrainScanner() {}

    public static int surfaceAtLoaded(Level level, int bx, int bz) {
        if (!level.hasChunk(bx >> 4, bz >> 4)) {
            return Integer.MIN_VALUE;
        }
        return level.getHeight(Heightmap.Types.WORLD_SURFACE, bx, bz);
    }

    public static boolean isWaterOrHazard(Level level, int bx, int bz) {
        int top = surfaceAtLoaded(level, bx, bz);
        if (top == Integer.MIN_VALUE) return true;
        BlockPos p = new BlockPos(bx, top - 1, bz);
        if (!level.getFluidState(p).isEmpty() || !level.getFluidState(p.above()).isEmpty()) {
            return true;
        }
        BlockState state = level.getBlockState(p);
        return state.is(BlockTags.FIRE) || state.is(BlockTags.CAMPFIRES);
    }

    // Finds the max surface elevation beneath the helicopter and along the next ~42 blocks ahead.
    public static double safeCruiseAltitude(VehicleEntity heli, double destX, double destZ, double agl) {
        Level level = heli.level();
        double maxGround = heli.getY() - agl;
        int hx = heli.getBlockX();
        int hz = heli.getBlockZ();
        int hHere = surfaceAtLoaded(level, hx, hz);
        if (hHere != Integer.MIN_VALUE) {
            maxGround = hHere;
        }

        double dx = destX - heli.getX();
        double dz = destZ - heli.getZ();
        double len = Math.hypot(dx, dz);
        if (len > 1.0D) {
            double ux = dx / len;
            double uz = dz / len;
            double maxProbe = Math.min(len, 44.0D);
            double[] steps = { 6.0D, 14.0D, 24.0D, 34.0D, maxProbe };
            for (double d : steps) {
                if (d > maxProbe) break;
                int sx = Mth.floor(heli.getX() + ux * d);
                int sz = Mth.floor(heli.getZ() + uz * d);
                int sh = surfaceAtLoaded(level, sx, sz);
                if (sh != Integer.MIN_VALUE) {
                    maxGround = Math.max(maxGround, sh);
                }
            }
        }
        return maxGround + agl;
    }

    // Minimum safe floor directly under and closely ahead of the hull so non-landing helis never clip roofs/trees/water.
    public static double minSafeFloorY(VehicleEntity heli, Vec3 velHoriz) {
        Level level = heli.level();
        double maxSurf = Integer.MIN_VALUE;
        int hx = heli.getBlockX();
        int hz = heli.getBlockZ();
        for (int ox = -3; ox <= 3; ox += 3) {
            for (int oz = -3; oz <= 3; oz += 3) {
                int sh = surfaceAtLoaded(level, hx + ox, hz + oz);
                if (sh != Integer.MIN_VALUE) {
                    maxSurf = Math.max(maxSurf, sh);
                }
            }
        }
        double sp = Math.hypot(velHoriz.x, velHoriz.z);
        if (sp > 0.08D) {
            double ux = velHoriz.x / sp;
            double uz = velHoriz.z / sp;
            for (double d : new double[]{ 8.0D, 16.0D }) {
                int sx = Mth.floor(heli.getX() + ux * d);
                int sz = Mth.floor(heli.getZ() + uz * d);
                int sh = surfaceAtLoaded(level, sx, sz);
                if (sh != Integer.MIN_VALUE) {
                    maxSurf = Math.max(maxSurf, sh);
                }
            }
        }
        if (maxSurf == Integer.MIN_VALUE) return heli.getY() - 16.0D;
        return maxSurf + 7.5D;
    }

    // Forward/whisker block raycast: steers around cliffs/skyscrapers while nudging upward if blocked dead ahead.
    public static Vec3 obstacleAvoidance(VehicleEntity heli, Vec3 horizDir) {
        if (horizDir.lengthSqr() < 1.0E-4D) return Vec3.ZERO;
        Vec3 dir = new Vec3(horizDir.x, 0.0D, horizDir.z).normalize();
        Level level = heli.level();
        Vec3 origin = heli.position().add(0.0D, heli.getBbHeight() * 0.55D, 0.0D);

        double lookDist = 22.0D;
        var centerHit = level.clip(new ClipContext(
                origin, origin.add(dir.scale(lookDist)),
                ClipContext.Block.COLLIDER, ClipContext.Fluid.NONE, heli));
        if (centerHit.getType() == HitResult.Type.MISS) {
            return Vec3.ZERO;
        }

        double hitDist = origin.distanceTo(centerHit.getLocation());
        double urgency = Mth.clamp(1.0D - hitDist / lookDist, 0.2D, 1.0D);

        // Probe left/right 35 deg whiskers to pick the clearer bypass direction
        Vec3 leftDir = rotateY(dir, Math.toRadians(35.0D));
        Vec3 rightDir = rotateY(dir, Math.toRadians(-35.0D));
        var leftHit = level.clip(new ClipContext(
                origin, origin.add(leftDir.scale(lookDist)),
                ClipContext.Block.COLLIDER, ClipContext.Fluid.NONE, heli));
        var rightHit = level.clip(new ClipContext(
                origin, origin.add(rightDir.scale(lookDist)),
                ClipContext.Block.COLLIDER, ClipContext.Fluid.NONE, heli));

        double leftClear = leftHit.getType() == HitResult.Type.MISS
                ? lookDist : origin.distanceTo(leftHit.getLocation());
        double rightClear = rightHit.getType() == HitResult.Type.MISS
                ? lookDist : origin.distanceTo(rightHit.getLocation());

        Vec3 side = new Vec3(-dir.z, 0.0D, dir.x); // left perpendicular
        double sideSign = leftClear >= rightClear ? 1.0D : -1.0D;
        return new Vec3(side.x * sideSign * urgency * 0.45D, urgency * 0.35D, side.z * sideSign * urgency * 0.45D);
    }

    // Finds a dry, relatively flat solid landing surface near center with rotor headroom (no leaves/water/cliffs).
    @Nullable
    public static Vec3 findSafeLandingSpot(Level level, BlockPos center, int searchRadius) {
        Vec3 best = checkLandingColumn(level, center.getX(), center.getZ());
        if (best != null) return best;

        int maxR = Math.max(4, searchRadius);
        for (int r = 2; r <= maxR; r += 2) {
            int samples = Math.max(8, (int) Math.round(r * 2.5D));
            for (int i = 0; i < samples; i++) {
                double ang = (Math.PI * 2.0D * i) / samples;
                int bx = center.getX() + Mth.floor(Math.cos(ang) * r);
                int bz = center.getZ() + Mth.floor(Math.sin(ang) * r);
                Vec3 cand = checkLandingColumn(level, bx, bz);
                if (cand != null) {
                    return cand;
                }
            }
        }
        return null;
    }

    @Nullable
    private static Vec3 checkLandingColumn(Level level, int bx, int bz) {
        int groundY = solidFloorBelowCanopy(level, bx, bz);
        if (groundY == Integer.MIN_VALUE) return null;

        // Verify a 5x5 landing footprint around (bx, bz): dry, non-foliage, slope <= 1, headroom >= 6
        int minH = groundY;
        int maxH = groundY;
        for (int[] off : LANDING_CORNER_OFFSETS) {
            int cx = bx + off[0];
            int cz = bz + off[1];
            int hy = solidFloorBelowCanopy(level, cx, cz);
            if (hy == Integer.MIN_VALUE) return null;
            minH = Math.min(minH, hy);
            maxH = Math.max(maxH, hy);
            if (maxH - minH > 1) return null;
        }
        BlockPos.MutableBlockPos check = new BlockPos.MutableBlockPos();
        for (int[] off : LANDING_HEADROOM_OFFSETS) {
            int cx = bx + off[0];
            int cz = bz + off[1];
            for (int yOff = 0; yOff < 6; yOff++) {
                check.set(cx, groundY + yOff, cz);
                if (!level.getBlockState(check).getCollisionShape(level, check).isEmpty()
                        || !level.getFluidState(check).isEmpty()) {
                    return null;
                }
            }
        }
        return new Vec3(bx + 0.5D, groundY, bz + 0.5D);
    }

    // Checks MOTION_BLOCKING so tall grass / flowers don't reject flat plains, while still rejecting tree canopies.
    private static int solidFloorBelowCanopy(Level level, int bx, int bz) {
        if (!level.hasChunk(bx >> 4, bz >> 4)) return Integer.MIN_VALUE;
        int top = level.getHeight(Heightmap.Types.MOTION_BLOCKING, bx, bz);
        BlockPos.MutableBlockPos p = new BlockPos.MutableBlockPos(bx, top - 1, bz);
        BlockState topState = level.getBlockState(p);
        if (!level.getFluidState(p).isEmpty() || topState.is(BlockTags.FIRE)) {
            return Integer.MIN_VALUE;
        }
        if (topState.is(BlockTags.LEAVES)) {
            return Integer.MIN_VALUE; // Don't treat tree canopies as valid landing pads
        }
        if (topState.getCollisionShape(level, p).isEmpty()) {
            return Integer.MIN_VALUE;
        }
        return top;
    }

    private static Vec3 rotateY(Vec3 v, double rad) {
        double c = Math.cos(rad);
        double s = Math.sin(rad);
        return new Vec3(v.x * c - v.z * s, v.y, v.x * s + v.z * c);
    }
}
