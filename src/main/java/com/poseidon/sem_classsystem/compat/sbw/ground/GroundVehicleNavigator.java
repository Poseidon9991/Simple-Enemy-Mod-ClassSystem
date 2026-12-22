package com.poseidon.sem_classsystem.compat.sbw.ground;

import com.atsuishio.superbwarfare.entity.vehicle.base.VehicleEntity;
import com.poseidon.sem_classsystem.compat.sbw.HullClassifier;
import net.minecraft.core.BlockPos;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.level.PathNavigationRegion;
import net.minecraft.world.level.pathfinder.Node;
import net.minecraft.world.level.pathfinder.Path;
import net.minecraft.world.level.pathfinder.PathFinder;
import net.minecraft.world.phys.Vec3;
import org.joml.Vector3f;

import javax.annotation.Nullable;
import java.util.HashMap;
import java.util.Map;
import java.util.Set;

// Unified ground vehicle pathing, steering, breadcrumb reverse recovery, and
// penalized alternate-angle rerouting. Never drives blindly off cliffs or into caves.
public final class GroundVehicleNavigator {

    private static final int PATH_RANGE = 48;
    private static final int PATH_VERT = 14;
    private static final int REPATH_INTERVAL_TICKS = 36;
    private static final int STUCK_WINDOW_TICKS = 24;
    private static final int REVERSE_RECOVERY_TICKS = 22;
    private static final int TRAIL_SIZE = 16;
    private static final int MAX_SEARCHES_PER_TICK = 2;

    // Server-wide per-tick A* budget so multiple vehicles never stall a single tick together.
    private static long budgetTick = Long.MIN_VALUE;
    private static int budgetUsed = 0;

    private static boolean tryConsumeSearchBudget(long now) {
        if (now != budgetTick) {
            budgetTick = now;
            budgetUsed = 0;
        }
        if (budgetUsed >= MAX_SEARCHES_PER_TICK) {
            return false;
        }
        budgetUsed++;
        return true;
    }

    private final Map<Long, Long> badCells = new HashMap<>();
    private final double[][] breadcrumbTrail = new double[TRAIL_SIZE][3];
    private int trailHead = 0;
    private int trailCount = 0;
    private long lastTrailSample = Long.MIN_VALUE;

    private Path activePath;
    private int pathIndex = 0;
    private Vec3 lastGoal;
    private long lastSearchTick = Long.MIN_VALUE;
    private int failedSearchCount = 0;
    private int angleCursor = 0;

    private Vec3 stuckAnchor;
    private int stuckTicks = 0;
    private int reverseTicks = 0;
    private int convoyYieldTicks = 0;
    private boolean wheelReverseTurnRight = true;
    private boolean waterRecoveryAttempted = false;

    public void reset() {
        this.activePath = null;
        this.pathIndex = 0;
        this.lastGoal = null;
        this.failedSearchCount = 0;
        this.angleCursor = 0;
        this.stuckTicks = 0;
        this.reverseTicks = 0;
        this.convoyYieldTicks = 0;
        this.stuckAnchor = null;
        this.waterRecoveryAttempted = false;
    }

    public static void stop(VehicleEntity vehicle) {
        vehicle.setForwardInputDown(false);
        vehicle.setBackInputDown(false);
        vehicle.setLeftInputDown(false);
        vehicle.setRightInputDown(false);
    }

    public boolean driveToward(VehicleEntity vehicle, Mob driver, Vec3 goalPos) {
        long now = vehicle.level().getGameTime();
        // If spawned or pushed into water, steer back toward the last dry breadcrumb or reverse out
        if (!vehicle.isInWater()) {
            recordTrail(vehicle, now);
            this.waterRecoveryAttempted = false;
        } else if (this.reverseTicks == 0 && !this.waterRecoveryAttempted && this.trailCount > 0) {
            this.reverseTicks = REVERSE_RECOVERY_TICKS;
            this.waterRecoveryAttempted = true;
        }

        // Active breadcrumb reverse recovery after a stall
        if (this.reverseTicks > 0) {
            this.reverseTicks--;
            steerReverseRecovery(vehicle);
            return true;
        }

        // Convoy spacing: yield briefly if another ground vehicle is directly ahead in our path
        if (this.convoyYieldTicks > 0) {
            this.convoyYieldTicks--;
            stop(vehicle);
            return true;
        }
        if ((vehicle.tickCount & 3) == 0 && isVehicleDirectlyAhead(vehicle)) {
            this.convoyYieldTicks = 6;
            stop(vehicle);
            return true;
        }

        // Recompute A* path if needed (with backoff on repeated unreachable goals + global per-tick budget)
        double reachSq = HullClassifier.isWheeled(vehicle) ? 16.0D : 9.0D;
        boolean finalNodeReached = false;
        if (this.activePath != null && this.activePath.getNodeCount() > 0
                && this.pathIndex >= this.activePath.getNodeCount() - 1) {
            Node lastNode = this.activePath.getNode(this.activePath.getNodeCount() - 1);
            double ldx = lastNode.x + 0.5D - vehicle.getX();
            double ldz = lastNode.z + 0.5D - vehicle.getZ();
            finalNodeReached = (ldx * ldx + ldz * ldz) <= reachSq;
        }
        boolean goalMoved = this.lastGoal == null || this.lastGoal.distanceToSqr(goalPos) > 36.0D;
        boolean pathDone = this.activePath == null
                || this.pathIndex >= this.activePath.getNodeCount()
                || finalNodeReached;
        long repathDelay = goalMoved ? REPATH_INTERVAL_TICKS
                : Math.min(120L, REPATH_INTERVAL_TICKS + (long) this.failedSearchCount * 24L);
        if ((goalMoved || pathDone)
                && (now - this.lastSearchTick >= repathDelay || this.lastSearchTick == Long.MIN_VALUE)
                && tryConsumeSearchBudget(now)) {
            this.lastSearchTick = now;
            this.lastGoal = goalPos;
            this.activePath = computePath(vehicle, driver, goalPos, now);
            this.pathIndex = 0;
            if (this.activePath != null && this.activePath.getNodeCount() > 0) {
                this.failedSearchCount = 0;
                this.angleCursor = 0;
            } else {
                this.failedSearchCount = Math.min(4, this.failedSearchCount + 1);
            }
        }

        // No safe path (cave/cliff/pit): hold position safely instead of blind steering
        if (this.activePath == null || this.activePath.getNodeCount() == 0) {
            stop(vehicle);
            return false;
        }

        // Advance waypoints
        while (this.pathIndex < this.activePath.getNodeCount() - 1) {
            Node n = this.activePath.getNode(this.pathIndex);
            double dx = n.x + 0.5D - vehicle.getX();
            double dz = n.z + 0.5D - vehicle.getZ();
            if (dx * dx + dz * dz <= reachSq) {
                this.pathIndex++;
            } else {
                break;
            }
        }

        int lookIdx = HullClassifier.isWheeled(vehicle)
                ? Math.min(this.activePath.getNodeCount() - 1, this.pathIndex + 1)
                : this.pathIndex;
        Node wp = this.activePath.getNode(lookIdx);
        Vec3 steerTarget = new Vec3(wp.x + 0.5D, wp.y, wp.z + 0.5D);

        // Stuck detection -> penalize current obstacle cell, reverse along safe trail, force reroute
        if (this.stuckAnchor == null) {
            this.stuckAnchor = vehicle.position();
            this.stuckTicks = 0;
        } else if (vehicle.position().distanceToSqr(this.stuckAnchor) < 0.35D) {
            this.stuckTicks++;
            if (this.stuckTicks >= STUCK_WINDOW_TICKS) {
                BlockPos blocked = vehicle.blockPosition();
                this.badCells.put(blocked.asLong(), now + 200L);
                this.badCells.put(BlockPos.containing(steerTarget).asLong(), now + 200L);
                this.reverseTicks = REVERSE_RECOVERY_TICKS;
                this.wheelReverseTurnRight = !this.wheelReverseTurnRight;
                this.activePath = null;
                this.lastSearchTick = Long.MIN_VALUE;
                this.stuckTicks = 0;
                this.stuckAnchor = null;
                steerReverseRecovery(vehicle);
                return true;
            }
        } else {
            this.stuckAnchor = vehicle.position();
            this.stuckTicks = 0;
        }

        steerToPoint(vehicle, steerTarget);
        return true;
    }

    public void faceBearing(VehicleEntity vehicle, Vec3 lookTarget) {
        double bearingErr = bearingErrorRad(vehicle, lookTarget);
        if (Math.abs(bearingErr) <= Math.toRadians(8.0D)) {
            vehicle.setForwardInputDown(false);
            vehicle.setBackInputDown(false);
            vehicle.setLeftInputDown(false);
            vehicle.setRightInputDown(false);
            return;
        }
        if (HullClassifier.isWheeled(vehicle)) {
            boolean revPhase = (vehicle.tickCount % 30) >= 15;
            vehicle.setForwardInputDown(!revPhase);
            vehicle.setBackInputDown(revPhase);
            vehicle.setLeftInputDown(revPhase ? (bearingErr > 0.0D) : (bearingErr < 0.0D));
            vehicle.setRightInputDown(revPhase ? (bearingErr < 0.0D) : (bearingErr > 0.0D));
            return;
        }
        vehicle.setForwardInputDown(false);
        vehicle.setBackInputDown(false);
        vehicle.setLeftInputDown(bearingErr < 0.0D);
        vehicle.setRightInputDown(bearingErr > 0.0D);
    }

    private void steerToPoint(VehicleEntity vehicle, Vec3 target) {
        double err = bearingErrorRad(vehicle, target);
        double absErr = Math.abs(err);

        if (HullClassifier.isWheeled(vehicle) && absErr > Math.toRadians(110.0D)) {
            // Wheeled K-turn: reverse while turning opposite to swing nose onto bearing
            vehicle.setForwardInputDown(false);
            vehicle.setBackInputDown(true);
            vehicle.setLeftInputDown(err > 0.0D);
            vehicle.setRightInputDown(err < 0.0D);
            return;
        }

        boolean needTurn = absErr > Math.toRadians(5.0D);
        vehicle.setLeftInputDown(needTurn && err < 0.0D);
        vehicle.setRightInputDown(needTurn && err > 0.0D);

        if (HullClassifier.isTracked(vehicle) && absErr > Math.toRadians(35.0D)) {
            // Tracked pivot in place before driving forward
            vehicle.setForwardInputDown(false);
            vehicle.setBackInputDown(false);
        } else if (HullClassifier.isWheeled(vehicle) && absErr > Math.toRadians(45.0D)) {
            boolean throttlePulse = (vehicle.tickCount % 3) != 0;
            vehicle.setForwardInputDown(throttlePulse);
            vehicle.setBackInputDown(false);
        } else {
            vehicle.setForwardInputDown(true);
            vehicle.setBackInputDown(false);
        }
    }

    private void steerReverseRecovery(VehicleEntity vehicle) {
        vehicle.setForwardInputDown(false);
        vehicle.setBackInputDown(true);
        if (this.trailCount > 0) {
            int idx = (this.trailHead - 1 + TRAIL_SIZE) % TRAIL_SIZE;
            Vec3 crumb = new Vec3(this.breadcrumbTrail[idx][0], this.breadcrumbTrail[idx][1], this.breadcrumbTrail[idx][2]);
            double err = bearingErrorRad(vehicle, crumb);
            double backErr = Mth.wrapDegrees(Math.toDegrees(err) - 180.0D);
            boolean turn = Math.abs(backErr) > 10.0D;
            vehicle.setLeftInputDown(turn && backErr > 0.0D);
            vehicle.setRightInputDown(turn && backErr < 0.0D);
            return;
        }
        vehicle.setLeftInputDown(!this.wheelReverseTurnRight);
        vehicle.setRightInputDown(this.wheelReverseTurnRight);
    }

    private void recordTrail(VehicleEntity vehicle, long now) {
        if (now - this.lastTrailSample < 10L) return;
        this.lastTrailSample = now;
        this.breadcrumbTrail[this.trailHead][0] = vehicle.getX();
        this.breadcrumbTrail[this.trailHead][1] = vehicle.getY();
        this.breadcrumbTrail[this.trailHead][2] = vehicle.getZ();
        this.trailHead = (this.trailHead + 1) % TRAIL_SIZE;
        if (this.trailCount < TRAIL_SIZE) this.trailCount++;
    }

    @Nullable
    private Path computePath(VehicleEntity vehicle, Mob driver, Vec3 goal, long now) {
        this.badCells.entrySet().removeIf(e -> e.getValue() <= now);
        BlockPos center = vehicle.blockPosition();
        PathNavigationRegion region = new PathNavigationRegion(
                vehicle.level(),
                center.offset(-PATH_RANGE, -PATH_VERT, -PATH_RANGE),
                center.offset(PATH_RANGE, PATH_VERT, PATH_RANGE));
        GroundVehicleNodeEvaluator eval = new GroundVehicleNodeEvaluator(vehicle, this.badCells, now);
        PathFinder finder = new PathFinder(eval, 256);

        // If goal is beyond the A* search window (e.g. long drive back to Depot), pick at most 2
        // open-sky dry corridor anchors per tick (rotating angles across ticks) instead of 7 A* runs at once.
        double distSq = vehicle.distanceToSqr(goal);
        if (distSq <= (PATH_RANGE - 6.0D) * (PATH_RANGE - 6.0D)) {
            return finder.findPath(region, driver, Set.of(BlockPos.containing(goal)), PATH_RANGE, 2, 1.0F);
        }

        double baseAng = Math.atan2(goal.z - vehicle.getZ(), goal.x - vehicle.getX());
        int[] angleOffsetsDeg = {0, 22, -22, 45, -45, 70, -70};
        int tried = 0;
        for (int step = 0; step < angleOffsetsDeg.length && tried < 2; step++) {
            int idx = (this.angleCursor + step) % angleOffsetsDeg.length;
            double ang = baseAng + Math.toRadians(angleOffsetsDeg[idx]);
            int sx = Mth.floor(vehicle.getX() + Math.cos(ang) * (PATH_RANGE - 8));
            int sz = Mth.floor(vehicle.getZ() + Math.sin(ang) * (PATH_RANGE - 8));
            BlockPos probe = findOpenDrySpot(vehicle, sx, Mth.floor(vehicle.getY()), sz);
            if (probe == null) continue;
            tried++;
            Path p = finder.findPath(region, driver, Set.of(probe), PATH_RANGE, 3, 1.0F);
            if (p != null && p.getNodeCount() > 1) {
                this.angleCursor = idx;
                return p;
            }
        }
        this.angleCursor = (this.angleCursor + 2) % angleOffsetsDeg.length;
        return null;
    }

    @Nullable
    private static BlockPos findOpenDrySpot(VehicleEntity vehicle, int x, int hintY, int z) {
        BlockPos.MutableBlockPos m = new BlockPos.MutableBlockPos();
        var level = vehicle.level();
        m.set(x, hintY, z);
        if (!level.hasChunkAt(m)) return null;
        for (int dy = 14; dy >= -14; dy--) {
            int y = hintY + dy;
            m.set(x, y - 1, z);
            var below = level.getBlockState(m);
            m.set(x, y, z);
            var at = level.getBlockState(m);
            if (!below.isAir() && below.getFluidState().isEmpty()
                    && !below.getCollisionShape(level, m.set(x, y - 1, z)).isEmpty()
                    && at.getFluidState().isEmpty() && level.canSeeSky(m.set(x, y + 2, z))) {
                return new BlockPos(x, y, z);
            }
        }
        return null;
    }

    private static boolean isVehicleDirectlyAhead(VehicleEntity self) {
        Vector3f fwd = self.getForwardDirection();
        double fx = fwd.x();
        double fz = fwd.z();
        double flen = Math.hypot(fx, fz);
        if (flen < 1.0E-4D) return false;
        fx /= flen;
        fz /= flen;
        double myHalf = self.getBbWidth() * 0.5D;
        double searchR = myHalf + 9.0D;
        var list = self.level().getEntitiesOfClass(VehicleEntity.class,
                self.getBoundingBox().inflate(searchR, 3.0D, searchR),
                other -> other != self && other.isAlive() && !other.isWreck()
                        && HullClassifier.isDrivableGroundHull(other));
        for (VehicleEntity other : list) {
            double dx = other.getX() - self.getX();
            double dz = other.getZ() - self.getZ();
            double dist = Math.hypot(dx, dz);
            double minClearance = myHalf + other.getBbWidth() * 0.5D + 4.5D;
            if (dist < 0.1D || dist > minClearance) continue;
            double dot = (dx * fx + dz * fz) / dist;
            if (dot >= 0.70D) {
                return true;
            }
        }
        return false;
    }

    private static double bearingErrorRad(VehicleEntity vehicle, Vec3 target) {
        Vector3f fwd = vehicle.getForwardDirection();
        double dx = target.x - vehicle.getX();
        double dz = target.z - vehicle.getZ();
        double targetYaw = Math.atan2(dz, dx);
        double fwdYaw = Math.atan2(fwd.z(), fwd.x());
        return Mth.wrapDegrees((float) Math.toDegrees(targetYaw - fwdYaw)) * Mth.DEG_TO_RAD;
    }
}
