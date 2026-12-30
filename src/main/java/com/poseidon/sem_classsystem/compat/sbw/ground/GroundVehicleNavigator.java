package com.poseidon.sem_classsystem.compat.sbw.ground;

import com.atsuishio.superbwarfare.entity.vehicle.base.VehicleEntity;
import com.poseidon.sem_classsystem.compat.sbw.EnhancedFallingTreesCompat;
import com.poseidon.sem_classsystem.compat.sbw.HullClassifier;
import com.poseidon.sem_classsystem.compat.sbw.UnitCrewAdapter;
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
    private static final int REPATH_INTERVAL_TICKS = 40;
    private static final int STUCK_WINDOW_TICKS = 36;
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
    private int turningStuckTicks = 0;
    private int reverseTicks = 0;
    private int convoyYieldTicks = 0;
    private int convoyCheckCooldown = 0;
    private int convoySidestepTicks = 0;
    private int convoySidestepSign = 0;
    private boolean wheelReverseTurnRight = true;
    private boolean waterRecoveryAttempted = false;
    private boolean kTurnActive = false;
    private boolean facingPivotActive = false;

    public void reset() {
        this.activePath = null;
        this.pathIndex = 0;
        this.lastGoal = null;
        this.lastSearchTick = Long.MIN_VALUE;
        this.failedSearchCount = 0;
        this.angleCursor = 0;
        this.stuckTicks = 0;
        this.turningStuckTicks = 0;
        this.reverseTicks = 0;
        this.convoyYieldTicks = 0;
        this.convoyCheckCooldown = 0;
        this.convoySidestepTicks = 0;
        this.convoySidestepSign = 0;
        this.stuckAnchor = null;
        this.waterRecoveryAttempted = false;
        this.kTurnActive = false;
        this.facingPivotActive = false;
        this.trailHead = 0;
        this.trailCount = 0;
        this.lastTrailSample = Long.MIN_VALUE;
        this.badCells.clear();
    }

    public static void stop(VehicleEntity vehicle) {
        vehicle.setForwardInputDown(false);
        vehicle.setBackInputDown(false);
        vehicle.setLeftInputDown(false);
        vehicle.setRightInputDown(false);
    }

    public boolean driveToward(VehicleEntity vehicle, Mob driver, Vec3 goalPos) {
        if (com.poseidon.sem_classsystem.compat.sbw.UltimaRatioCompat.isCaesarDrivingBlocked(vehicle)) {
            com.poseidon.sem_classsystem.compat.sbw.UltimaRatioCompat.requestCaesarPackUp(vehicle);
            stop(vehicle);
            return true;
        }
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
            if ((vehicle.tickCount & 3) == 0) {
                EnhancedFallingTreesCompat.tryFellAhead(vehicle);
            }
            steerReverseRecovery(vehicle);
            return true;
        }

        // Convoy spacing: yield briefly if bumper-close, or steer laterally around a friendly vehicle ahead
        if (this.convoyYieldTicks > 0) {
            this.convoyYieldTicks--;
            stop(vehicle);
            return true;
        }
        if (this.convoySidestepTicks > 0) {
            this.convoySidestepTicks--;
        }
        if (this.convoyCheckCooldown > 0) {
            this.convoyCheckCooldown--;
        } else {
            this.convoyCheckCooldown = 3;
            int ahead = isVehicleDirectlyAhead(vehicle, driver);
            if (ahead == 1) {
                this.convoyYieldTicks = 4;
                stop(vehicle);
                return true;
            } else if (ahead == 2 || ahead == -2) {
                this.convoySidestepTicks = 6;
                this.convoySidestepSign = ahead > 0 ? 1 : -1;
            }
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
        boolean goalMoved = this.lastGoal == null || this.lastGoal.distanceToSqr(goalPos) > 64.0D;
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

        // Pure-pursuit lookahead (3-5m ahead along A* path) eliminates block-by-block zig-zagging
        int lookOffset = HullClassifier.isWheeled(vehicle) ? 4 : 3;
        int lookIdx = Math.min(this.activePath.getNodeCount() - 1, this.pathIndex + lookOffset);
        Node wp = this.activePath.getNode(lookIdx);
        Vec3 steerTarget = new Vec3(wp.x + 0.5D, wp.y, wp.z + 0.5D);

        // Stuck detection -> penalize current obstacle cell, reverse along safe trail, force reroute.
        // Allow tracked in-place pivots briefly, but cap pivot grace (~60t) so wall-spinners still recover.
        boolean turningInPlace = Math.abs(Mth.wrapDegrees(vehicle.getYRot() - vehicle.yRotO)) > 0.45F;
        if (this.stuckAnchor == null) {
            this.stuckAnchor = vehicle.position();
            this.stuckTicks = 0;
            this.turningStuckTicks = 0;
        } else if (vehicle.position().distanceToSqr(this.stuckAnchor) < 0.25D) {
            if (!turningInPlace) {
                this.stuckTicks++;
            } else if (++this.turningStuckTicks >= 60) {
                this.stuckTicks++;
            }
            if (this.stuckTicks >= STUCK_WINDOW_TICKS) {
                BlockPos blocked = vehicle.blockPosition();
                this.badCells.put(blocked.asLong(), now + 200L);
                this.badCells.put(BlockPos.containing(steerTarget).asLong(), now + 200L);
                this.reverseTicks = REVERSE_RECOVERY_TICKS;
                this.wheelReverseTurnRight = !this.wheelReverseTurnRight;
                this.activePath = null;
                this.lastSearchTick = Long.MIN_VALUE;
                this.stuckTicks = 0;
                this.turningStuckTicks = 0;
                this.stuckAnchor = null;
                steerReverseRecovery(vehicle);
                return true;
            }
        } else {
            this.stuckAnchor = vehicle.position();
            this.stuckTicks = 0;
            this.turningStuckTicks = 0;
        }

        if (this.convoySidestepTicks > 0 && this.convoySidestepSign != 0) {
            Vector3f fwd = vehicle.getForwardDirection();
            double flen = Math.hypot(fwd.x(), fwd.z());
            if (flen > 1.0E-4D) {
                double perpX = -(fwd.z() / flen) * this.convoySidestepSign;
                double perpZ = (fwd.x() / flen) * this.convoySidestepSign;
                steerTarget = steerTarget.add(perpX * 5.0D, 0.0D, perpZ * 5.0D);
            }
        }

        if ((vehicle.tickCount & 3) == 0) {
            EnhancedFallingTreesCompat.tryFellAhead(vehicle);
        }
        steerToPoint(vehicle, steerTarget);
        return true;
    }

    public void faceBearing(VehicleEntity vehicle, Vec3 lookTarget) {
        faceBearing(vehicle, lookTarget, true);
    }

    public void faceBearing(VehicleEntity vehicle, Vec3 lookTarget, boolean allowWheeledRock) {
        if (com.poseidon.sem_classsystem.compat.sbw.UltimaRatioCompat.isCaesarDrivingBlocked(vehicle)) {
            com.poseidon.sem_classsystem.compat.sbw.UltimaRatioCompat.requestCaesarPackUp(vehicle);
            stop(vehicle);
            return;
        }
        double bearingErr = bearingErrorRad(vehicle, lookTarget);
        double absDeg = Math.abs(Math.toDegrees(bearingErr));

        // Wheeled hulls with a full-traverse turret (or on HOLD_POSITION) hold steady instead of rocking
        float yawSpan = vehicle.getTurretMaxYaw() - vehicle.getTurretMinYaw();
        boolean fullTurret = vehicle.hasTurret()
                && (yawSpan >= 340.0F || (vehicle.getTurretMinYaw() <= -175.0F && vehicle.getTurretMaxYaw() >= 175.0F));
        if (HullClassifier.isWheeled(vehicle) && (!allowWheeledRock || fullTurret)) {
            this.facingPivotActive = false;
            stop(vehicle);
            return;
        }

        // Hysteresis deadband prevents twitching around the target bearing; tighten for narrow-traverse guns (Caesar +-17 deg)
        boolean narrowTraverse = vehicle.hasTurret() && yawSpan > 0.0F && yawSpan < 60.0F;
        double startDeg = narrowTraverse ? 11.0D : (HullClassifier.isWheeled(vehicle) ? 20.0D : 18.0D);
        double stopDeg = narrowTraverse ? 6.0D : 8.0D;
        if (this.facingPivotActive) {
            if (absDeg <= stopDeg) {
                this.facingPivotActive = false;
                stop(vehicle);
                return;
            }
        } else {
            if (absDeg <= startDeg) {
                stop(vehicle);
                return;
            }
            this.facingPivotActive = true;
        }

        if (HullClassifier.isWheeled(vehicle)) {
            boolean revPhase = (vehicle.tickCount % 64) >= 32;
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

    public void reverseAwayFrom(VehicleEntity vehicle, Vec3 threatPos) {
        this.kTurnActive = false;
        if (!isRearSafeToReverse(vehicle)) {
            stop(vehicle);
            return;
        }
        double err = bearingErrorRad(vehicle, threatPos);
        double absDeg = Math.abs(Math.toDegrees(err));
        vehicle.setForwardInputDown(false);
        vehicle.setBackInputDown(true);
        if (absDeg > 14.0D && absDeg < 120.0D) {
            // Keep front armor pointed toward the threat while reversing away
            vehicle.setLeftInputDown(err > 0.0D);
            vehicle.setRightInputDown(err < 0.0D);
        } else {
            vehicle.setLeftInputDown(false);
            vehicle.setRightInputDown(false);
        }
    }

    private static boolean isRearSafeToReverse(VehicleEntity vehicle) {
        Vector3f fwd = vehicle.getForwardDirection();
        double fx = fwd.x();
        double fz = fwd.z();
        double flen = Math.hypot(fx, fz);
        if (flen < 1.0E-4D) return true;
        double probeDist = Math.max(2.5D, vehicle.getBbWidth() * 0.65D + 1.5D);
        int rx = Mth.floor(vehicle.getX() - (fx / flen) * probeDist);
        int rz = Mth.floor(vehicle.getZ() - (fz / flen) * probeDist);
        int ry = vehicle.getBlockY();
        var level = vehicle.level();
        if (!level.hasChunk(rx >> 4, rz >> 4)) return false;
        BlockPos.MutableBlockPos m = new BlockPos.MutableBlockPos();
        // Reject water at rear
        m.set(rx, ry, rz);
        if (!level.getFluidState(m).isEmpty()) return false;
        m.set(rx, ry - 1, rz);
        if (!level.getFluidState(m).isEmpty()) return false;
        // Require solid ground within 2 blocks down so reversing never backs off a cliff
        for (int dy = 1; dy >= -2; dy--) {
            m.set(rx, ry + dy - 1, rz);
            var st = level.getBlockState(m);
            if (!st.isAir() && st.getFluidState().isEmpty() && !st.getCollisionShape(level, m).isEmpty()) {
                return true;
            }
        }
        return false;
    }

    private void steerToPoint(VehicleEntity vehicle, Vec3 target) {
        this.facingPivotActive = false;
        double err = bearingErrorRad(vehicle, target);
        double absDeg = Math.abs(Math.toDegrees(err));

        if (HullClassifier.isWheeled(vehicle)) {
            if (this.kTurnActive) {
                if (absDeg < 80.0D) {
                    this.kTurnActive = false;
                }
            } else if (absDeg > 132.0D && vehicle.distanceToSqr(target) > 36.0D) {
                this.kTurnActive = true;
            }
            if (this.kTurnActive) {
                // Committed K-turn with hysteresis so wheels never oscillate across the threshold
                vehicle.setForwardInputDown(false);
                vehicle.setBackInputDown(true);
                vehicle.setLeftInputDown(err > 0.0D);
                vehicle.setRightInputDown(err < 0.0D);
                return;
            }
        } else {
            this.kTurnActive = false;
        }

        boolean needTurn = absDeg > 8.0D;
        vehicle.setLeftInputDown(needTurn && err < 0.0D);
        vehicle.setRightInputDown(needTurn && err > 0.0D);

        if (HullClassifier.isTracked(vehicle) && absDeg > 42.0D) {
            // Tracked pivot in place before driving forward
            vehicle.setForwardInputDown(false);
            vehicle.setBackInputDown(false);
        } else if (HullClassifier.isWheeled(vehicle) && absDeg > 52.0D) {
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
        while (this.trailCount > 0) {
            int idx = (this.trailHead - 1 + TRAIL_SIZE) % TRAIL_SIZE;
            double cx = this.breadcrumbTrail[idx][0];
            double cy = this.breadcrumbTrail[idx][1];
            double cz = this.breadcrumbTrail[idx][2];
            double dx = cx - vehicle.getX();
            double dz = cz - vehicle.getZ();
            if (dx * dx + dz * dz < 4.0D) {
                this.trailHead = idx;
                this.trailCount--;
                continue;
            }
            Vec3 crumb = new Vec3(cx, cy, cz);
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
        if (this.stuckTicks > 0 || now - this.lastTrailSample < 10L) return;
        double vx = vehicle.getX();
        double vy = vehicle.getY();
        double vz = vehicle.getZ();
        if (this.trailCount > 0) {
            int prevIdx = (this.trailHead - 1 + TRAIL_SIZE) % TRAIL_SIZE;
            double dx = vx - this.breadcrumbTrail[prevIdx][0];
            double dz = vz - this.breadcrumbTrail[prevIdx][2];
            if (dx * dx + dz * dz < 4.0D) return;
        }
        this.lastTrailSample = now;
        this.breadcrumbTrail[this.trailHead][0] = vx;
        this.breadcrumbTrail[this.trailHead][1] = vy;
        this.breadcrumbTrail[this.trailHead][2] = vz;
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
                    && at.getFluidState().isEmpty()
                    && at.getCollisionShape(level, m.set(x, y, z)).isEmpty()
                    && level.canSeeSky(m.set(x, y + 2, z))) {
                return new BlockPos(x, y, z);
            }
        }
        return null;
    }

    // Returns 0 = clear, 1 = brief yield (4 ticks), +2 / -2 = steer laterally (+perp / -perp).
    private static int isVehicleDirectlyAhead(VehicleEntity self, Mob driver) {
        Vector3f fwd = self.getForwardDirection();
        double fx = fwd.x();
        double fz = fwd.z();
        double flen = Math.hypot(fx, fz);
        if (flen < 1.0E-4D) return 0;
        fx /= flen;
        fz /= flen;
        double myHalf = self.getBbWidth() * 0.5D;
        double searchR = myHalf + 9.0D;
        var list = self.level().getEntitiesOfClass(VehicleEntity.class,
                self.getBoundingBox().inflate(searchR, 3.0D, searchR),
                other -> other != self && other.isAlive() && !other.isWreck()
                        && HullClassifier.isDrivableGroundHull(other));
        int bestSidestep = 0;
        for (VehicleEntity other : list) {
            double dx = other.getX() - self.getX();
            double dz = other.getZ() - self.getZ();
            double dist = Math.hypot(dx, dz);
            double hullSum = myHalf + other.getBbWidth() * 0.5D;
            double minClearance = hullSum + 4.5D;
            if (dist < 0.1D || dist > minClearance) continue;
            double dot = (dx * fx + dz * fz) / dist;
            if (dot < 0.70D) continue;

            boolean friendly = !(other.getFirstPassenger() instanceof Mob otherDriver)
                    || UnitCrewAdapter.isAllied(driver, otherDriver);
            Vec3 otherVel = other.getDeltaMovement();
            double velAlongFwd = otherVel.x * fx + otherVel.z * fz;
            Vector3f otherFwd = other.getForwardDirection();
            double oLen = Math.hypot(otherFwd.x(), otherFwd.z());
            double headingDot = oLen > 1.0E-4D ? (fx * otherFwd.x() + fz * otherFwd.z()) / oLen : 0.0D;
            boolean sameDirMoving = friendly && (velAlongFwd > 0.03D
                    || (otherVel.horizontalDistanceSqr() > 0.0025D && headingDot >= 0.55D));

            if (dist < hullSum + 2.2D) {
                return 1;
            }
            if (sameDirMoving || friendly) {
                double latDot = dx * (-fz) + dz * fx;
                int sign = latDot > 0.15D ? -1 : (latDot < -0.15D ? 1 : ((self.getId() & 1) == 0 ? 1 : -1));
                bestSidestep = sign * 2;
            } else if (dot >= 0.85D) {
                return 1;
            }
        }
        return bestSidestep;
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
