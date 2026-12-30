package com.poseidon.sem_classsystem.compat.sbw.ground;

import com.atsuishio.superbwarfare.data.vehicle.subdata.EngineType;
import com.atsuishio.superbwarfare.entity.vehicle.base.VehicleEntity;
import com.poseidon.sem_classsystem.compat.sbw.EnhancedFallingTreesCompat;
import com.poseidon.sem_classsystem.compat.sbw.FcpCompat;
import com.poseidon.sem_classsystem.compat.sbw.HullClassifier;
import com.poseidon.sem_classsystem.compat.sbw.UnitCrewAdapter;
import com.poseidon.sem_classsystem.registry.SemcsRegistries;
import net.minecraft.core.BlockPos;
import net.minecraft.tags.BlockTags;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.PathNavigationRegion;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.pathfinder.Node;
import net.minecraft.world.level.pathfinder.Path;
import net.minecraft.world.level.pathfinder.PathFinder;
import net.minecraft.world.phys.Vec3;
import org.joml.Vector3f;

import javax.annotation.Nullable;
import java.util.HashMap;
import java.util.Map;
import java.util.Set;

// Unified ground vehicle pathing, steering, forward bumper whisker avoidance,
// LOS-verified pure-pursuit, indoor-goal snapping, and breadcrumb reverse recovery.
// Never drives blindly into houses, walls, cliffs, or caves.
public final class GroundVehicleNavigator {

    private static final int PATH_RANGE = 52;
    private static final int PATH_VERT = 14;
    private static final int ASTAR_MAX_NODES = 1024;
    private static final int REPATH_INTERVAL_TICKS = 36;
    private static final int STUCK_WINDOW_TICKS = 36;
    private static final int KTURN_STUCK_WINDOW_TICKS = 46;
    private static final int TURNING_STUCK_GRACE_TICKS = 72;
    private static final int REVERSE_RECOVERY_TICKS = 16;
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
    private int reverseSteerSign = 0; // +1 turn nose right (back left), -1 turn nose left (back right), 0 use trail
    private int convoyYieldTicks = 0;
    private int convoyCheckCooldown = 0;
    private int convoySidestepTicks = 0;
    private int convoySidestepSign = 0;
    private int whiskerCooldown = 0;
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
        this.reverseSteerSign = 0;
        this.convoyYieldTicks = 0;
        this.convoyCheckCooldown = 0;
        this.convoySidestepTicks = 0;
        this.convoySidestepSign = 0;
        this.whiskerCooldown = 0;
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
        // Apply SBW handbrake (upInputDown -> power *= 0.6f) on rolling wheeled/tracked hulls so heavy
        // trucks like Ural Grad stop on the pin instead of coasting 18+ blocks past Move-Here waypoints.
        boolean rolling = Math.abs(vehicle.getPower()) > 0.04F
                || vehicle.getDeltaMovement().horizontalDistanceSqr() > 0.0025D;
        boolean canBrake = false;
        if (rolling && HullClassifier.isDrivableGroundHull(vehicle)) {
            try {
                canBrake = vehicle.computed().getEngineType() != EngineType.WHEELCHAIR;
            } catch (Throwable ignored) {
                canBrake = true;
            }
        }
        vehicle.setUpInputDown(canBrake);
    }

    // Pure guard so slow heavy artillery (low Increment/MaxBackwardSpeedRate) and post-reverse braking
    // never trip false stuck-reverse loops on open ground.
    public static boolean shouldCountStuckTick(boolean engineBlocked, boolean outOfEnergy,
                                               boolean wantForward, boolean wantBack, float power) {
        if (engineBlocked || outOfEnergy) return false;
        if (wantForward && power < 0.05F) return false;
        if (wantBack && power > -0.05F) return false;
        return true;
    }

    public boolean driveToward(VehicleEntity vehicle, Mob driver, Vec3 goalPos) {
        return driveTowardInternal(vehicle, driver, goalPos, false, 1.0D);
    }

    public boolean driveToward(VehicleEntity vehicle, Mob driver, Vec3 goalPos, double speedScale) {
        return driveTowardInternal(vehicle, driver, goalPos, false, speedScale);
    }

    // Dedicated parking approach: drives straight onto the Depot/park spot cleanly without
    // snapping the goal off the pad or sidestepping laterally around neighboring parked vehicles.
    public boolean driveToPark(VehicleEntity vehicle, Mob driver, Vec3 parkSpot) {
        return driveTowardInternal(vehicle, driver, parkSpot, true, 1.0D);
    }

    private boolean driveTowardInternal(VehicleEntity vehicle, Mob driver, Vec3 goalPos,
                                        boolean parkingApproach, double speedScale) {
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
            this.reverseSteerSign = 0;
            this.waterRecoveryAttempted = true;
        }

        // Active breadcrumb / wall-escape reverse recovery
        if (this.reverseTicks > 0) {
            this.reverseTicks--;
            if ((vehicle.tickCount & 3) == 0) {
                EnhancedFallingTreesCompat.tryFellAhead(vehicle);
            }
            if (!isRearSafeToReverse(vehicle)) {
                this.reverseTicks = 0;
                this.reverseSteerSign = 0;
                this.stuckAnchor = null;
                this.stuckTicks = 0;
                this.turningStuckTicks = 0;
                stop(vehicle);
            } else {
                if (this.reverseTicks == 0) {
                    this.stuckAnchor = null;
                    this.stuckTicks = 0;
                    this.turningStuckTicks = 0;
                }
                steerReverseRecovery(vehicle);
                return true;
            }
        }

        // Final close-in parking approach (<= 11m): steer gently & directly onto the pad without
        // lateral sidestepping, K-turn overshoot loops, or goal-snapping pushing off the pad.
        if (parkingApproach) {
            double pdx = goalPos.x - vehicle.getX();
            double pdz = goalPos.z - vehicle.getZ();
            double pDistSq = pdx * pdx + pdz * pdz;
            if (pDistSq <= 11.0D * 11.0D && hasClearCorridor(vehicle, goalPos)) {
                double err = bearingErrorRad(vehicle, goalPos);
                double absDeg = Math.abs(Math.toDegrees(err));
                boolean needTurn = absDeg > 7.0D;
                if (HullClassifier.isTracked(vehicle) && absDeg > 35.0D) {
                    vehicle.setUpInputDown(false);
                    vehicle.setLeftInputDown(needTurn && err < 0.0D);
                    vehicle.setRightInputDown(needTurn && err > 0.0D);
                    vehicle.setForwardInputDown(false);
                    vehicle.setBackInputDown(false);
                } else if (HullClassifier.isWheeled(vehicle) && absDeg > 120.0D && isRearSafeToReverse(vehicle)) {
                    // Wheeled hulls cannot pivot in place: use crisp K-turn reverse when facing away from pad
                    vehicle.setUpInputDown(false);
                    vehicle.setForwardInputDown(false);
                    vehicle.setBackInputDown(true);
                    vehicle.setLeftInputDown(err > 0.0D);
                    vehicle.setRightInputDown(err < 0.0D);
                } else {
                    vehicle.setUpInputDown(false);
                    vehicle.setLeftInputDown(needTurn && err < 0.0D);
                    vehicle.setRightInputDown(needTurn && err > 0.0D);
                    // Gentle pulsed throttle on final 7m (always keep turning throttle for wheeled hulls so they never freeze!)
                    boolean slowPulse = pDistSq > 49.0D || (vehicle.tickCount % 2) == 0;
                    vehicle.setForwardInputDown(slowPulse);
                    vehicle.setBackInputDown(false);
                }
                return true;
            }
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
        if (!parkingApproach) {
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
        }

        // Recompute A* path if needed (with backoff on repeated unreachable goals + global per-tick budget)
        double reachSq = HullClassifier.isWheeled(vehicle) ? 7.5D : 5.5D;
        boolean finalNodeReached = false;
        if (this.activePath != null && this.activePath.getNodeCount() > 0
                && this.pathIndex >= this.activePath.getNodeCount() - 1) {
            Node lastNode = this.activePath.getNode(this.activePath.getNodeCount() - 1);
            double ldx = lastNode.x + 0.5D - vehicle.getX();
            double ldz = lastNode.z + 0.5D - vehicle.getZ();
            finalNodeReached = (ldx * ldx + ldz * ldz) <= reachSq;
        }
        boolean goalMoved = this.lastGoal == null || this.lastGoal.distanceToSqr(goalPos) > 49.0D;
        boolean pathDone = this.activePath == null
                || this.pathIndex >= this.activePath.getNodeCount()
                || finalNodeReached;
        long repathDelay = goalMoved ? REPATH_INTERVAL_TICKS
                : Math.min(100L, REPATH_INTERVAL_TICKS + (long) this.failedSearchCount * 20L);
        if ((goalMoved || pathDone)
                && (now - this.lastSearchTick >= repathDelay || this.lastSearchTick == Long.MIN_VALUE)
                && tryConsumeSearchBudget(now)) {
            this.lastSearchTick = now;
            this.lastGoal = goalPos;
            this.activePath = computePath(vehicle, driver, goalPos, now, parkingApproach);
            this.pathIndex = 0;
            if (this.activePath != null && this.activePath.getNodeCount() > 0) {
                this.failedSearchCount = 0;
                this.angleCursor = 0;
            } else {
                this.failedSearchCount = Math.min(4, this.failedSearchCount + 1);
            }
        }

        // No safe path (cave/cliff/pit/walled compound): hold position safely instead of blind ramming
        if (this.activePath == null || this.activePath.getNodeCount() == 0) {
            stop(vehicle);
            return false;
        }

        // Advance waypoints cleanly once hull center reaches each node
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

        // LOS-verified pure-pursuit lookahead: smooth 3-4m lookahead on open ground,
        // automatically shortens at house corners so wide hulls NEVER cut through walls!
        int lookOffset = HullClassifier.isWheeled(vehicle) ? 4 : 3;
        int maxLook = Math.min(this.activePath.getNodeCount() - 1, this.pathIndex + lookOffset);
        Vec3 steerTarget = null;
        for (int idx = maxLook; idx >= this.pathIndex; idx--) {
            Node wp = this.activePath.getNode(idx);
            Vec3 cand = new Vec3(wp.x + 0.5D, wp.y, wp.z + 0.5D);
            if (idx == this.pathIndex || hasClearCorridor(vehicle, cand)) {
                steerTarget = cand;
                break;
            }
        }
        if (steerTarget == null) {
            Node wp = this.activePath.getNode(this.pathIndex);
            steerTarget = new Vec3(wp.x + 0.5D, wp.y, wp.z + 0.5D);
        }

        // Real-time 5-ray bumper / whisker obstacle sensor:
        // prevents ramming into houses/walls and steers smoothly around corners!
        if (this.whiskerCooldown > 0) {
            this.whiskerCooldown--;
        }
        int whisker = probeForwardObstacles(vehicle);
        if (whisker == WHISKER_BLOCKED_FRONT_LEFT || whisker == WHISKER_BLOCKED_FRONT_RIGHT) {
            // Solid wall directly in front of bumper: stamp 3x3 badCells ahead & crisp J-turn reverse away!
            if (this.whiskerCooldown <= 0) {
                this.whiskerCooldown = 20;
                Vector3f fwd = vehicle.getForwardDirection();
                double flen = Math.hypot(fwd.x(), fwd.z());
                double fx = flen > 1.0E-4D ? fwd.x() / flen : -Math.sin(Math.toRadians(vehicle.getYRot()));
                double fz = flen > 1.0E-4D ? fwd.z() / flen : Math.cos(Math.toRadians(vehicle.getYRot()));
                double halfLen = GroundVehicleNodeEvaluator.computeHullHalfLength(vehicle);
                BlockPos wallCell = BlockPos.containing(
                        vehicle.getX() + fx * (halfLen + 1.5D),
                        vehicle.getY(),
                        vehicle.getZ() + fz * (halfLen + 1.5D));
                markBadCellArea(wallCell, now + 300L);
                markBadCellArea(vehicle.blockPosition(), now + 220L);
                this.activePath = null;
                this.lastSearchTick = Long.MIN_VALUE;
                this.stuckTicks = 0;
                this.turningStuckTicks = 0;
                this.stuckAnchor = null;
                // Choose reverse steer sign to swing nose toward the open side
                this.reverseSteerSign = (whisker == WHISKER_BLOCKED_FRONT_LEFT) ? 1 : -1;
                if (isRearSafeToReverse(vehicle)) {
                    this.reverseTicks = 14;
                    steerReverseRecovery(vehicle);
                    return true;
                }
            }
        } else if (whisker == WHISKER_GRAZE_LEFT || whisker == WHISKER_GRAZE_RIGHT) {
            // Wall grazing one side ahead: deflect steer point away from the wall toward open clearance
            int deflectSign = (whisker == WHISKER_GRAZE_LEFT) ? 1 : -1; // +1 = steer right, -1 = steer left
            steerTarget = deflectSteerTarget(vehicle, steerTarget, deflectSign, 28.0D);
        }

        // Fast stuck detection -> stamp 3x3 badCells around obstacle, reverse along safe trail, force reroute.
        boolean turningInPlace = Math.abs(Mth.wrapDegrees(vehicle.getYRot() - vehicle.yRotO)) > 0.45F;
        boolean engineBlocked = FcpCompat.engineBlocked(vehicle);
        boolean outOfEnergy = vehicle.hasEnergyStorage() && vehicle.getEnergy() <= 0;
        boolean countStuck = shouldCountStuckTick(
                engineBlocked, outOfEnergy, vehicle.forwardInputDown(), vehicle.backInputDown(), vehicle.getPower());
        int stuckLimit = this.kTurnActive ? KTURN_STUCK_WINDOW_TICKS : STUCK_WINDOW_TICKS;
        if (this.stuckAnchor == null) {
            this.stuckAnchor = vehicle.position();
            this.stuckTicks = 0;
            this.turningStuckTicks = 0;
        } else if (vehicle.position().distanceToSqr(this.stuckAnchor) < 0.25D) {
            if (countStuck) {
                if (!turningInPlace) {
                    this.stuckTicks++;
                } else if (++this.turningStuckTicks >= TURNING_STUCK_GRACE_TICKS) {
                    this.stuckTicks++;
                }
            }
            if (this.stuckTicks >= stuckLimit) {
                markBadCellArea(vehicle.blockPosition(), now + 300L);
                markBadCellArea(BlockPos.containing(steerTarget), now + 300L);
                this.reverseTicks = REVERSE_RECOVERY_TICKS;
                this.reverseSteerSign = 0;
                this.wheelReverseTurnRight = !this.wheelReverseTurnRight;
                this.activePath = null;
                this.lastSearchTick = Long.MIN_VALUE;
                this.stuckTicks = 0;
                this.turningStuckTicks = 0;
                this.stuckAnchor = null;
                if (isRearSafeToReverse(vehicle)) {
                    steerReverseRecovery(vehicle);
                } else {
                    stop(vehicle);
                }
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
        double gdx = goalPos.x - vehicle.getX();
        double gdz = goalPos.z - vehicle.getZ();
        boolean easeApproach = !parkingApproach
                && (gdx * gdx + gdz * gdz) <= 16.0D * 16.0D
                && Math.abs(vehicle.getPower()) > 0.35F;
        steerToPoint(vehicle, steerTarget, easeApproach, speedScale);
        return true;
    }

    private void markBadCellArea(BlockPos center, long expiryTick) {
        int y = center.getY();
        for (int dx = -1; dx <= 1; dx++) {
            for (int dz = -1; dz <= 1; dz++) {
                this.badCells.put(BlockPos.asLong(center.getX() + dx, y, center.getZ() + dz), expiryTick);
            }
        }
    }

    // Whisker result codes
    private static final int WHISKER_CLEAR = 0;
    private static final int WHISKER_BLOCKED_FRONT_LEFT = 1;  // wall straight ahead, more open on right
    private static final int WHISKER_BLOCKED_FRONT_RIGHT = 2; // wall straight ahead, more open on left
    private static final int WHISKER_GRAZE_LEFT = 3;          // wall grazing left whisker -> steer right
    private static final int WHISKER_GRAZE_RIGHT = 4;         // wall grazing right whisker -> steer left

    private static int probeForwardObstacles(VehicleEntity vehicle) {
        Level level = vehicle.level();
        Vector3f fwd = vehicle.getForwardDirection();
        double fx = fwd.x();
        double fz = fwd.z();
        double flen = Math.hypot(fx, fz);
        if (flen < 1.0E-4D) return WHISKER_CLEAR;
        fx /= flen;
        fz /= flen;

        double halfLen = GroundVehicleNodeEvaluator.computeHullHalfLength(vehicle);
        double halfW = GroundVehicleNodeEvaluator.computeHullHalfWidth(vehicle);
        boolean canFell = EnhancedFallingTreesCompat.canVehicleFellTrees(vehicle);
        int baseY = vehicle.getBlockY();
        int hullH = Math.max(2, Mth.ceil(vehicle.getBbHeight()));

        // Short frontal bumper check across 3 points (center + left bumper + right bumper)
        double rightX = -fz;
        double rightZ = fx;
        double frontDist = halfLen + 1.25D;
        boolean centerBlocked = isRayBlocked(level, vehicle.getX(), vehicle.getZ(), fx, fz,
                Math.max(1.0D, halfLen * 0.7D), frontDist, baseY, hullH, canFell);
        boolean leftBumperBlocked = isRayBlocked(level,
                vehicle.getX() - rightX * (halfW * 0.85D), vehicle.getZ() - rightZ * (halfW * 0.85D),
                fx, fz, Math.max(1.0D, halfLen * 0.7D), frontDist, baseY, hullH, canFell);
        boolean rightBumperBlocked = isRayBlocked(level,
                vehicle.getX() + rightX * (halfW * 0.85D), vehicle.getZ() + rightZ * (halfW * 0.85D),
                fx, fz, Math.max(1.0D, halfLen * 0.7D), frontDist, baseY, hullH, canFell);

        // Angled side-clearance rays (+-28 deg and +-55 deg)
        double[] l28 = rotate2D(fx, fz, -28.0D);
        double[] r28 = rotate2D(fx, fz, 28.0D);
        double[] l55 = rotate2D(fx, fz, -55.0D);
        double[] r55 = rotate2D(fx, fz, 55.0D);

        double grazeDist = halfLen + 3.2D;
        double flankDist = halfLen + 3.8D;
        boolean left28Blocked = isRayBlocked(level, vehicle.getX(), vehicle.getZ(), l28[0], l28[1],
                halfW + 0.4D, grazeDist, baseY, hullH, canFell);
        boolean right28Blocked = isRayBlocked(level, vehicle.getX(), vehicle.getZ(), r28[0], r28[1],
                halfW + 0.4D, grazeDist, baseY, hullH, canFell);

        if (centerBlocked || (leftBumperBlocked && rightBumperBlocked)) {
            boolean left55Blocked = isRayBlocked(level, vehicle.getX(), vehicle.getZ(), l55[0], l55[1],
                    halfW + 0.4D, flankDist, baseY, hullH, canFell);
            boolean right55Blocked = isRayBlocked(level, vehicle.getX(), vehicle.getZ(), r55[0], r55[1],
                    halfW + 0.4D, flankDist, baseY, hullH, canFell);
            int leftWallScore = (leftBumperBlocked ? 2 : 0) + (left28Blocked ? 2 : 0) + (left55Blocked ? 1 : 0);
            int rightWallScore = (rightBumperBlocked ? 2 : 0) + (right28Blocked ? 2 : 0) + (right55Blocked ? 1 : 0);
            if (leftWallScore > rightWallScore) return WHISKER_BLOCKED_FRONT_LEFT;
            if (rightWallScore > leftWallScore) return WHISKER_BLOCKED_FRONT_RIGHT;
            return ((vehicle.getId() & 1) == 0) ? WHISKER_BLOCKED_FRONT_LEFT : WHISKER_BLOCKED_FRONT_RIGHT;
        }
        if ((leftBumperBlocked || left28Blocked) && !rightBumperBlocked && !right28Blocked) {
            return WHISKER_GRAZE_LEFT;
        }
        if ((rightBumperBlocked || right28Blocked) && !leftBumperBlocked && !left28Blocked) {
            return WHISKER_GRAZE_RIGHT;
        }
        return WHISKER_CLEAR;
    }

    private static boolean isRayBlocked(Level level, double ox, double oz, double dx, double dz,
                                        double startD, double endD, int baseY, int hullH, boolean canFell) {
        BlockPos.MutableBlockPos m = new BlockPos.MutableBlockPos();
        int curY = baseY;
        for (double d = startD; d <= endD; d += 0.85D) {
            int bx = Mth.floor(ox + dx * d);
            int bz = Mth.floor(oz + dz * d);
            if (!level.hasChunk(bx >> 4, bz >> 4)) return true;
            // Follow gentle +-1 block terrain steps so uphill hills aren't misread as house walls
            int nextY = stepGroundY(level, bx, curY, bz, m, canFell);
            if (nextY == Integer.MIN_VALUE) return true;
            curY = nextY;
            m.set(bx, curY + 1, bz);
            if (isSolidWallBlock(level, m, canFell)) return true;
            if (hullH >= 2) {
                m.set(bx, curY + 2, bz);
                if (isSolidWallBlock(level, m, canFell)) return true;
            }
            m.set(bx, curY, bz);
            if (!level.getFluidState(m).isEmpty()) return true;
            m.set(bx, curY - 1, bz);
            if (!level.getFluidState(m).isEmpty()) return true;
        }
        return false;
    }

    // Finds walkable ground Y within [hintY - 1 .. hintY + 1]; returns Integer.MIN_VALUE on steep wall/cliff/water.
    private static int stepGroundY(Level level, int bx, int hintY, int bz,
                                   BlockPos.MutableBlockPos m, boolean canFell) {
        for (int dy = 1; dy >= -1; dy--) {
            int y = hintY + dy;
            m.set(bx, y - 1, bz);
            BlockState below = level.getBlockState(m);
            if (below.isAir() || !below.getFluidState().isEmpty()
                    || below.getCollisionShape(level, m).isEmpty()) {
                continue;
            }
            m.set(bx, y, bz);
            if (!isSolidWallBlock(level, m, canFell)) {
                return y;
            }
        }
        return Integer.MIN_VALUE;
    }

    private static boolean isSolidWallBlock(Level level, BlockPos pos, boolean canFell) {
        BlockState st = level.getBlockState(pos);
        if (!st.getFluidState().isEmpty()) return true;
        if (st.is(SemcsRegistries.VEHICLE_DEPOT.get())) return false;
        if (st.isAir() || st.is(BlockTags.LEAVES) || st.is(BlockTags.REPLACEABLE)) return false;
        if (canFell && EnhancedFallingTreesCompat.isFellable(level, pos, st)) return false;
        if (st.is(net.minecraftforge.common.Tags.Blocks.CHESTS)
                || st.is(net.minecraftforge.common.Tags.Blocks.BARRELS)) {
            BlockPos.MutableBlockPos check = new BlockPos.MutableBlockPos();
            for (int ddx = -2; ddx <= 2; ddx++) {
                for (int ddz = -2; ddz <= 2; ddz++) {
                    check.set(pos.getX() + ddx, pos.getY(), pos.getZ() + ddz);
                    if (level.getBlockState(check).is(SemcsRegistries.VEHICLE_DEPOT.get())) {
                        return false;
                    }
                }
            }
        }
        var shape = st.getCollisionShape(level, pos);
        return !shape.isEmpty() && shape.max(net.minecraft.core.Direction.Axis.Y) > 0.25D;
    }

    private static boolean hasClearCorridor(VehicleEntity vehicle, Vec3 dest) {
        Level level = vehicle.level();
        double dx = dest.x - vehicle.getX();
        double dz = dest.z - vehicle.getZ();
        double dist = Math.hypot(dx, dz);
        if (dist < 1.0D) return true;
        double ux = dx / dist;
        double uz = dz / dist;
        double rx = -uz;
        double rz = ux;
        double halfW = GroundVehicleNodeEvaluator.computeHullHalfWidth(vehicle) + 0.35D;
        boolean canFell = EnhancedFallingTreesCompat.canVehicleFellTrees(vehicle);
        int curY = vehicle.getBlockY();
        BlockPos.MutableBlockPos m = new BlockPos.MutableBlockPos();

        for (double s = 1.0D; s <= dist; s += 1.0D) {
            double cx = vehicle.getX() + ux * s;
            double cz = vehicle.getZ() + uz * s;
            int centerY = stepGroundY(level, Mth.floor(cx), curY, Mth.floor(cz), m, canFell);
            if (centerY == Integer.MIN_VALUE) return false;
            curY = centerY;
            for (double lat = -halfW; lat <= halfW + 0.01D; lat += Math.max(0.9D, halfW)) {
                int bx = Mth.floor(cx + rx * lat);
                int bz = Mth.floor(cz + rz * lat);
                if (!level.hasChunk(bx >> 4, bz >> 4)) return false;
                m.set(bx, curY + 1, bz);
                if (isSolidWallBlock(level, m, canFell)) return false;
                m.set(bx, curY + 2, bz);
                if (isSolidWallBlock(level, m, canFell)) return false;
                m.set(bx, curY - 1, bz);
                if (!level.getFluidState(m).isEmpty()) return false;
            }
        }
        return true;
    }

    // Rotates a 2D unit direction (fx, fz) clockwise (right = +deg) or counter-clockwise (left = -deg) in XZ.
    public static double[] rotate2D(double fx, double fz, double deg) {
        double rad = Math.toRadians(deg);
        double c = Math.cos(rad);
        double s = Math.sin(rad);
        return new double[]{fx * c - fz * s, fx * s + fz * c};
    }

    private static Vec3 deflectSteerTarget(VehicleEntity vehicle, Vec3 origTarget, int rightSign, double deg) {
        double dx = origTarget.x - vehicle.getX();
        double dz = origTarget.z - vehicle.getZ();
        double dist = Math.max(5.0D, Math.hypot(dx, dz));
        double ux = dist > 1.0E-4D ? dx / dist : 1.0D;
        double uz = dist > 1.0E-4D ? dz / dist : 0.0D;
        double[] rot = rotate2D(ux, uz, rightSign * deg);
        return new Vec3(vehicle.getX() + rot[0] * dist, origTarget.y, vehicle.getZ() + rot[1] * dist);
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
            vehicle.setUpInputDown(false);
            vehicle.setForwardInputDown(!revPhase);
            vehicle.setBackInputDown(revPhase);
            vehicle.setLeftInputDown(revPhase ? (bearingErr > 0.0D) : (bearingErr < 0.0D));
            vehicle.setRightInputDown(revPhase ? (bearingErr < 0.0D) : (bearingErr > 0.0D));
            return;
        }
        vehicle.setUpInputDown(false);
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
        vehicle.setUpInputDown(false);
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
        double halfLen = GroundVehicleNodeEvaluator.computeHullHalfLength(vehicle);
        double probeDist = Math.max(2.5D, halfLen + 1.35D);
        int rx = Mth.floor(vehicle.getX() - (fx / flen) * probeDist);
        int rz = Mth.floor(vehicle.getZ() - (fz / flen) * probeDist);
        int ry = vehicle.getBlockY();
        var level = vehicle.level();
        if (!level.hasChunk(rx >> 4, rz >> 4)) return false;
        boolean canFell = EnhancedFallingTreesCompat.canVehicleFellTrees(vehicle);
        BlockPos.MutableBlockPos m = new BlockPos.MutableBlockPos();
        // Reject solid walls/houses directly behind rear bumper
        m.set(rx, ry + 1, rz);
        if (isSolidWallBlock(level, m, canFell)) return false;
        m.set(rx, ry + 2, rz);
        if (isSolidWallBlock(level, m, canFell)) return false;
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

    private void steerToPoint(VehicleEntity vehicle, Vec3 target, boolean easeApproach, double speedScale) {
        this.facingPivotActive = false;
        vehicle.setUpInputDown(false);
        double err = bearingErrorRad(vehicle, target);
        double absDeg = Math.abs(Math.toDegrees(err));

        if (HullClassifier.isWheeled(vehicle)) {
            if (this.kTurnActive) {
                if (absDeg < 80.0D || !isRearSafeToReverse(vehicle)) {
                    this.kTurnActive = false;
                }
            } else if (absDeg > 132.0D && vehicle.distanceToSqr(target) > 36.0D && isRearSafeToReverse(vehicle)) {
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
        } else if (easeApproach) {
            vehicle.setForwardInputDown((vehicle.tickCount % 2) == 0);
            vehicle.setBackInputDown(false);
        } else if (speedScale < 0.85D) {
            // Convoy speed-matching: pulse throttle so faster cars/IFVs stay aligned with slower MBTs
            int period = speedScale <= 0.45D ? 3 : 2;
            vehicle.setForwardInputDown((vehicle.tickCount % period) == 0);
            vehicle.setBackInputDown(false);
        } else {
            vehicle.setForwardInputDown(true);
            vehicle.setBackInputDown(false);
        }
    }

    private void steerReverseRecovery(VehicleEntity vehicle) {
        vehicle.setUpInputDown(false);
        vehicle.setForwardInputDown(false);
        vehicle.setBackInputDown(true);
        if (this.reverseSteerSign != 0) {
            // Deliberate J-turn reverse away from a frontal wall:
            // reverseSteerSign > 0 swings the nose RIGHT (press Left while reversing);
            // reverseSteerSign < 0 swings the nose LEFT (press Right while reversing).
            vehicle.setLeftInputDown(this.reverseSteerSign > 0);
            vehicle.setRightInputDown(this.reverseSteerSign < 0);
            return;
        }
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
    private Path computePath(VehicleEntity vehicle, Mob driver, Vec3 goal, long now, boolean parkingApproach) {
        this.badCells.entrySet().removeIf(e -> e.getValue() <= now);
        BlockPos center = vehicle.blockPosition();
        PathNavigationRegion region = new PathNavigationRegion(
                vehicle.level(),
                center.offset(-PATH_RANGE, -PATH_VERT, -PATH_RANGE),
                center.offset(PATH_RANGE, PATH_VERT, PATH_RANGE));
        GroundVehicleNodeEvaluator eval = new GroundVehicleNodeEvaluator(vehicle, this.badCells, now);
        PathFinder finder = new PathFinder(eval, ASTAR_MAX_NODES);

        double distSq = vehicle.distanceToSqr(goal);
        if (distSq <= (PATH_RANGE - 6.0D) * (PATH_RANGE - 6.0D)) {
            BlockPos rawGoal = BlockPos.containing(goal);
            boolean isDepotTarget = parkingApproach && vehicle.level().isLoaded(rawGoal)
                    && vehicle.level().getBlockState(rawGoal).is(SemcsRegistries.VEHICLE_DEPOT.get());
            BlockPos safeGoal = isDepotTarget ? rawGoal : snapGoalToSafeCell(vehicle, driver, region, eval, rawGoal);
            Path direct = finder.findPath(region, driver, Set.of(safeGoal), PATH_RANGE, 2, 1.0F);
            if (isUsefulPath(vehicle, direct, safeGoal)) {
                return direct;
            }
            // Direct path blocked/dead-ended by a building or compound -> try wide flanking detours!
            return tryFlankingDetour(vehicle, driver, region, finder, goal, Math.min(34.0D, Math.sqrt(distSq) + 10.0D));
        }

        // Long-distance transit beyond A* window: pick open-sky corridor anchors along & around heading
        return tryFlankingDetour(vehicle, driver, region, finder, goal, PATH_RANGE - 8.0D);
    }

    private static boolean isUsefulPath(VehicleEntity vehicle, @Nullable Path p, BlockPos target) {
        if (p == null || p.getNodeCount() <= 1) return false;
        if (p.canReach()) return true;
        Node end = p.getEndNode();
        if (end == null) return false;
        double moveDistSq = vehicle.distanceToSqr(end.x + 0.5D, end.y, end.z + 0.5D);
        // Reject tiny stub paths ending nose-first against a house wall without making real progress
        if (moveDistSq < 6.0D * 6.0D) return false;
        double curTargetSq = vehicle.distanceToSqr(target.getX() + 0.5D, target.getY(), target.getZ() + 0.5D);
        double endTargetSq = Math.pow(end.x - target.getX(), 2) + Math.pow(end.z - target.getZ(), 2);
        return endTargetSq < curTargetSq * 0.85D;
    }

    @Nullable
    private Path tryFlankingDetour(VehicleEntity vehicle, Mob driver, PathNavigationRegion region,
                                   PathFinder finder, Vec3 goal, double probeDist) {
        double baseAng = Math.atan2(goal.z - vehicle.getZ(), goal.x - vehicle.getX());
        int[] angleOffsetsDeg = {0, 30, -30, 58, -58, 85, -85};
        int tried = 0;
        for (int step = 0; step < angleOffsetsDeg.length && tried < 3; step++) {
            int idx = (this.angleCursor + step) % angleOffsetsDeg.length;
            double ang = baseAng + Math.toRadians(angleOffsetsDeg[idx]);
            int sx = Mth.floor(vehicle.getX() + Math.cos(ang) * probeDist);
            int sz = Mth.floor(vehicle.getZ() + Math.sin(ang) * probeDist);
            BlockPos probe = findOpenDrySpot(vehicle, sx, Mth.floor(vehicle.getY()), sz);
            if (probe == null) continue;
            tried++;
            Path p = finder.findPath(region, driver, Set.of(probe), PATH_RANGE, 3, 1.0F);
            if (p != null && p.getNodeCount() > 1
                    && (p.canReach() || vehicle.distanceToSqr(p.getEndNode().x + 0.5D, p.getEndNode().y, p.getEndNode().z + 0.5D) >= 8.0D * 8.0D)) {
                this.angleCursor = idx;
                return p;
            }
        }
        this.angleCursor = (this.angleCursor + 3) % angleOffsetsDeg.length;
        return null;
    }

    private static BlockPos snapGoalToSafeCell(VehicleEntity vehicle, Mob driver, PathNavigationRegion region,
                                               GroundVehicleNodeEvaluator eval, BlockPos rawGoal) {
        // Initialize evaluator's level reference so we can test footprint safety directly
        eval.prepare(region, driver);
        int gy = eval.findSafeGroundY(rawGoal.getX(), rawGoal.getY(), rawGoal.getZ());
        if (gy != Integer.MIN_VALUE && eval.isCellSafeInWorld(region, rawGoal.getX(), gy, rawGoal.getZ())) {
            eval.done();
            return new BlockPos(rawGoal.getX(), gy, rawGoal.getZ());
        }
        BlockPos best = null;
        double bestScore = Double.MAX_VALUE;
        for (int r = 2; r <= 12; r += 2) {
            for (int dx = -r; dx <= r; dx += 2) {
                for (int dz = -r; dz <= r; dz += 2) {
                    if (Math.abs(dx) < r && Math.abs(dz) < r) continue;
                    int cx = rawGoal.getX() + dx;
                    int cz = rawGoal.getZ() + dz;
                    int cy = eval.findSafeGroundY(cx, rawGoal.getY(), cz);
                    if (cy == Integer.MIN_VALUE) continue;
                    if (!eval.isCellSafeInWorld(region, cx, cy, cz)) continue;
                    double dGoal = Math.hypot(dx, dz);
                    double dVeh = Math.hypot(cx - vehicle.getX(), cz - vehicle.getZ());
                    double score = dGoal * 2.0D + dVeh * 0.25D;
                    if (score < bestScore) {
                        bestScore = score;
                        best = new BlockPos(cx, cy, cz);
                    }
                }
            }
            if (best != null) break;
        }
        eval.done();
        return best != null ? best : rawGoal;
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
        double myHalf = GroundVehicleNodeEvaluator.computeHullHalfWidth(self);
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
            double hullSum = myHalf + GroundVehicleNodeEvaluator.computeHullHalfWidth(other);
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
