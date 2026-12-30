package com.poseidon.sem_classsystem.compat.sbw.air;

import com.atsuishio.superbwarfare.entity.vehicle.base.VehicleEntity;
import com.poseidon.sem_classsystem.block.RunwayBlock;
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

// Non-blocking terrain, cliff, runway, and landing-approach scanner for fixed-wing AI aircraft.
// Strictly inspects loaded chunks only so high-speed flight never stalls the server thread.
public final class PlaneTerrainScanner {

    public record TakeoffPlan(float headingYaw, boolean hasRunwayStrip, int clearDistance) {}

    public record ApproachPlan(float approachYaw, Vec3 iafPos, Vec3 touchPos) {}

    public record GpwsAlert(boolean pullUp, float breakTurnSign, double safeFloorY) {
        public static final GpwsAlert CLEAR = new GpwsAlert(false, 0.0F, Double.NEGATIVE_INFINITY);
    }

    private PlaneTerrainScanner() {}

    public static int surfaceAtLoaded(Level level, int bx, int bz) {
        if (!level.hasChunk(bx >> 4, bz >> 4)) {
            return Integer.MIN_VALUE;
        }
        return level.getHeight(Heightmap.Types.MOTION_BLOCKING, bx, bz);
    }

    public static double aglAt(VehicleEntity plane) {
        int surf = surfaceAtLoaded(plane.level(), plane.getBlockX(), plane.getBlockZ());
        if (surf == Integer.MIN_VALUE) return 40.0D;
        return plane.getY() - surf;
    }

    // Safe cruise elevation along the forward leg up to 100 blocks ahead (loaded chunks only).
    public static double safeCruiseAltitude(VehicleEntity plane, double destX, double destZ, double agl) {
        Level level = plane.level();
        double maxGround = plane.getY() - agl;
        int hHere = surfaceAtLoaded(level, plane.getBlockX(), plane.getBlockZ());
        if (hHere != Integer.MIN_VALUE) {
            maxGround = hHere;
        }
        double dx = destX - plane.getX();
        double dz = destZ - plane.getZ();
        double len = Math.hypot(dx, dz);
        if (len > 2.0D) {
            double ux = dx / len;
            double uz = dz / len;
            double maxProbe = Math.min(len, 150.0D);
            for (double d : new double[]{18.0D, 40.0D, 68.0D, 100.0D, 130.0D, maxProbe}) {
                if (d > maxProbe) break;
                int sx = Mth.floor(plane.getX() + ux * d);
                int sz = Mth.floor(plane.getZ() + uz * d);
                int sh = surfaceAtLoaded(level, sx, sz);
                if (sh != Integer.MIN_VALUE) {
                    maxGround = Math.max(maxGround, sh);
                }
            }
        }
        return maxGround + agl;
    }

    // Ground Proximity Warning System (GPWS): forward heightmap fan + cliff collider raycast.
    public static GpwsAlert probeGpws(VehicleEntity plane, double speed, double minClearance) {
        Level level = plane.level();
        double yawRad = Math.toRadians(plane.getYRot());
        double fx = -Math.sin(yawRad);
        double fz = Math.cos(yawRad);
        double rx = -Math.cos(yawRad);
        double rz = -Math.sin(yawRad);

        double wingOffset = Math.max(4.0D, Math.min(18.0D, plane.getBbWidth() * 0.55D));
        double speedScale = Mth.clamp(speed / 1.4D, 0.7D, 1.8D);
        double maxGround = Integer.MIN_VALUE;
        int hHere = surfaceAtLoaded(level, plane.getBlockX(), plane.getBlockZ());
        if (hHere != Integer.MIN_VALUE) maxGround = hHere;

        double[] dists = {14.0D, 28.0D, 48.0D, 72.0D};
        for (double baseD : dists) {
            double d = baseD * speedScale;
            for (int side = -1; side <= 1; side++) {
                int sx = Mth.floor(plane.getX() + fx * d + rx * (side * wingOffset));
                int sz = Mth.floor(plane.getZ() + fz * d + rz * (side * wingOffset));
                int sh = surfaceAtLoaded(level, sx, sz);
                if (sh != Integer.MIN_VALUE) {
                    maxGround = Math.max(maxGround, sh);
                }
            }
        }
        double safeFloor = maxGround == Integer.MIN_VALUE ? (plane.getY() - 20.0D) : (maxGround + minClearance);

        // Forward collider raycast for cliffs, towers, and sky bridges
        Vec3 origin = plane.position().add(0.0D, Math.max(1.5D, plane.getBbHeight() * 0.5D), 0.0D);
        Vec3 dir = new Vec3(fx, 0.0D, fz);
        double lookDist = Math.max(32.0D, speed * 26.0D);
        var hit = level.clip(new ClipContext(
                origin, origin.add(dir.scale(lookDist)),
                ClipContext.Block.COLLIDER, ClipContext.Fluid.NONE, plane));
        boolean cliffAhead = hit.getType() != HitResult.Type.MISS;

        double predictedY = plane.getY() + Math.min(0.0D, plane.getDeltaMovement().y) * 16.0D;
        boolean pullUp = cliffAhead || predictedY < safeFloor;
        if (!pullUp) {
            return new GpwsAlert(false, 0.0F, safeFloor);
        }

        float breakSign = 0.0F;
        if (cliffAhead) {
            // For dir = (-sin(yaw), 0, cos(yaw)), rotateY(dir, rad) yields (-sin(yaw + rad), 0, cos(yaw + rad)):
            // negative rad probes LEFT (yaw - 35), positive rad probes RIGHT (yaw + 35).
            Vec3 leftDir = rotateY(dir, Math.toRadians(-35.0D));
            Vec3 rightDir = rotateY(dir, Math.toRadians(35.0D));
            var lHit = level.clip(new ClipContext(origin, origin.add(leftDir.scale(lookDist)),
                    ClipContext.Block.COLLIDER, ClipContext.Fluid.NONE, plane));
            var rHit = level.clip(new ClipContext(origin, origin.add(rightDir.scale(lookDist)),
                    ClipContext.Block.COLLIDER, ClipContext.Fluid.NONE, plane));
            double lClear = lHit.getType() == HitResult.Type.MISS ? lookDist : origin.distanceTo(lHit.getLocation());
            double rClear = rHit.getType() == HitResult.Type.MISS ? lookDist : origin.distanceTo(rHit.getLocation());
            breakSign = lClear >= rClear ? -1.0F : 1.0F; // -1 = yaw left, +1 = yaw right
        }
        return new GpwsAlert(true, breakSign, safeFloor);
    }

    // Determines takeoff heading: honors RunwayBlock FACING if sitting on/near one, else picks
    // the clearest flat strip up to 96m (or signals STOL climb if boxed in by MC terrain).
    public static TakeoffPlan planTakeoff(VehicleEntity plane) {
        Level level = plane.level();
        BlockPos base = plane.blockPosition();
        // Check if resting on or right above a directional RunwayBlock
        for (int dy = 0; dy <= 2; dy++) {
            BlockState st = level.getBlockState(base.below(dy));
            if (st.getBlock() instanceof RunwayBlock) {
                float rwYaw = RunwayBlock.runwayYawDegrees(st);
                int clear = clearStripDistance(level, plane.position(), rwYaw, 96);
                return new TakeoffPlan(rwYaw, clear >= 18, clear);
            }
        }
        // Try current heading first (use immediately if ample runway ahead), then 8 compass headings
        float bestYaw = plane.getYRot();
        int bestClear = clearStripDistance(level, plane.position(), bestYaw, 96);
        if (bestClear >= 64) {
            return new TakeoffPlan(bestYaw, true, bestClear);
        }
        for (int i = 0; i < 8; i++) {
            float candYaw = i * 45.0F;
            int dist = clearStripDistance(level, plane.position(), candYaw, 96);
            if (dist > bestClear) {
                bestClear = dist;
                bestYaw = candYaw;
            }
        }
        return new TakeoffPlan(bestYaw, bestClear >= 18, bestClear);
    }

    // Cheap forward collider probe during ground roll so aircraft rotate early if a hill/tree appears ahead.
    public static boolean hasTakeoffObstacleAhead(VehicleEntity plane, float yawDeg, double lookDist) {
        Level level = plane.level();
        double rad = Math.toRadians(yawDeg);
        Vec3 dir = new Vec3(-Math.sin(rad), 0.0D, Math.cos(rad));
        Vec3 origin = plane.position().add(0.0D, Math.max(1.5D, plane.getBbHeight() * 0.55D), 0.0D);
        var hit = level.clip(new ClipContext(
                origin, origin.add(dir.scale(lookDist)),
                ClipContext.Block.COLLIDER, ClipContext.Fluid.NONE, plane));
        return hit.getType() != HitResult.Type.MISS;
    }

    // Plans a realistic shallow final-approach corridor onto a RunwayBlock or flat landing spot:
    // IAF sits 135m upwind at +24m (~10 deg glideslope) so fixed-wing aircraft fly a proper
    // final approach -> nose-up flare -> forward touchdown -> ground braking rollout.
    public static ApproachPlan planLandingApproach(Level level, BlockPos targetPos, @Nullable BlockState targetState) {
        boolean isDepotPad = targetState != null
                && targetState.getBlock() instanceof com.poseidon.sem_classsystem.block.VehicleDepotBlock;
        double touchY;
        if (isDepotPad) {
            // VehicleDepotBlock and RunwayBlock (which extends it) have empty collision shapes -> real wheel deck is targetPos.getY()
            touchY = targetPos.getY();
        } else {
            int surf = surfaceAtLoaded(level, targetPos.getX(), targetPos.getZ());
            touchY = surf != Integer.MIN_VALUE ? surf : (targetPos.getY() + 1.0D);
        }
        Vec3 padPos = new Vec3(targetPos.getX() + 0.5D, touchY, targetPos.getZ() + 0.5D);
        float bestYaw;
        if (targetState != null && targetState.getBlock() instanceof RunwayBlock) {
            bestYaw = RunwayBlock.runwayYawDegrees(targetState);
        } else {
            // Find clearest inbound approach + rollout corridor (lowest obstacles 30..135m upwind & flat rollout 12..38m downwind)
            bestYaw = 0.0F;
            double bestPenalty = Double.MAX_VALUE;
            for (int i = 0; i < 8; i++) {
                float flyYaw = i * 45.0F;
                double rad = Math.toRadians(flyYaw);
                double fx = -Math.sin(rad);
                double fz = Math.cos(rad);
                double penalty = 0.0D;
                for (double d : new double[]{30.0D, 65.0D, 100.0D, 135.0D}) {
                    int bx = Mth.floor(padPos.x - fx * d);
                    int bz = Mth.floor(padPos.z - fz * d);
                    int sh = surfaceAtLoaded(level, bx, bz);
                    if (sh != Integer.MIN_VALUE) {
                        double clearanceNeeded = d * 0.16D;
                        penalty = Math.max(penalty, (sh - padPos.y) - clearanceNeeded * 0.5D);
                    }
                }
                for (double d : new double[]{12.0D, 24.0D, 36.0D}) {
                    int bx = Mth.floor(padPos.x + fx * d);
                    int bz = Mth.floor(padPos.z + fz * d);
                    int sh = surfaceAtLoaded(level, bx, bz);
                    if (sh != Integer.MIN_VALUE) {
                        double diff = Math.abs(sh - padPos.y);
                        if (diff > 2.0D) {
                            penalty += diff * 1.4D;
                        }
                    }
                }
                if (penalty < bestPenalty) {
                    bestPenalty = penalty;
                    bestYaw = flyYaw;
                }
            }
        }
        double rad = Math.toRadians(bestYaw);
        double fx = -Math.sin(rad);
        double fz = Math.cos(rad);

        // If approaching a Runway/Depot pad and 18m upwind is flat tarmac, set touchdown 16m before the pad
        // so forward rollout decelerates cleanly right across the Runway block.
        Vec3 touchPos = padPos;
        if (isDepotPad) {
            boolean flatUpwind = true;
            for (double d : new double[]{6.0D, 12.0D, 18.0D}) {
                int bx = Mth.floor(padPos.x - fx * d);
                int bz = Mth.floor(padPos.z - fz * d);
                int sh = surfaceAtLoaded(level, bx, bz);
                if (sh == Integer.MIN_VALUE || Math.abs(sh - touchY) > 1.5D) {
                    flatUpwind = false;
                    break;
                }
            }
            if (flatUpwind) {
                touchPos = new Vec3(padPos.x - fx * 16.0D, touchY, padPos.z - fz * 16.0D);
            }
        }

        Vec3 iaf = new Vec3(touchPos.x - fx * 135.0D, touchPos.y + 24.0D, touchPos.z - fz * 135.0D);
        return new ApproachPlan(bestYaw, iaf, touchPos);
    }

    private static int clearStripDistance(Level level, Vec3 origin, float yawDeg, int maxDist) {
        double rad = Math.toRadians(yawDeg);
        double fx = -Math.sin(rad);
        double fz = Math.cos(rad);
        int baseY = Mth.floor(origin.y);
        BlockPos.MutableBlockPos m = new BlockPos.MutableBlockPos();
        for (int d = 4; d <= maxDist; d += 2) {
            int bx = Mth.floor(origin.x + fx * d);
            int bz = Mth.floor(origin.z + fz * d);
            int surf = surfaceAtLoaded(level, bx, bz);
            if (surf == Integer.MIN_VALUE || Math.abs(surf - baseY) > 2) {
                return d - 2;
            }
            m.set(bx, surf - 1, bz);
            BlockState below = level.getBlockState(m);
            if (!level.getFluidState(m).isEmpty() || below.is(BlockTags.LEAVES)) {
                return d - 2;
            }
            // Check 4 blocks headroom along centerline
            for (int yOff = 1; yOff <= 4; yOff++) {
                m.set(bx, baseY + yOff, bz);
                if (!level.getBlockState(m).getCollisionShape(level, m).isEmpty()) {
                    return d - 2;
                }
            }
        }
        return maxDist;
    }

    private static Vec3 rotateY(Vec3 v, double rad) {
        double c = Math.cos(rad);
        double s = Math.sin(rad);
        return new Vec3(v.x * c - v.z * s, v.y, v.x * s + v.z * c);
    }
}
