package com.poseidon.sem_classsystem.compat.sbw.naval;

import com.atsuishio.superbwarfare.entity.vehicle.base.VehicleEntity;
import net.minecraft.core.BlockPos;
import net.minecraft.util.Mth;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.Vec3;

import javax.annotation.Nullable;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.PriorityQueue;
import java.util.Set;

// Non-blocking water-surface A* navigator for surface ships & submarines.
// Shares a strict global search cap (MAX_SEARCHES_PER_TICK = 2) so fleets never stall server ticks.
public final class NavalNavigator {

    private static final int MAX_SEARCHES_PER_TICK = 2;
    private static final int MAX_NODES = 220;
    private static final int REPATH_TICKS = 35;

    private static long lastGlobalTick = Long.MIN_VALUE;
    private static int searchesThisTick = 0;

    private static final int[][] DIRS = {
            {1, 0}, {-1, 0}, {0, 1}, {0, -1},
            {1, 1}, {1, -1}, {-1, 1}, {-1, -1}
    };

    private List<Vec3> path = List.of();
    private int pathIdx = 0;
    @Nullable
    private Vec3 lastGoal = null;
    private long lastSearchTick = Long.MIN_VALUE;

    public void reset() {
        this.path = List.of();
        this.pathIdx = 0;
        this.lastGoal = null;
        this.lastSearchTick = Long.MIN_VALUE;
    }

    public static void holdStation(VehicleEntity ship) {
        ShipMotionController.submitOrder(ship, ship.position(), ship.getYRot(), 0.0D, true);
    }

    public static void steerDirect(VehicleEntity ship, Vec3 target, double speedFrac) {
        float yaw = yawTowards(ship.position(), target);
        ShipMotionController.submitOrder(ship, target, yaw, speedFrac, false);
    }

    public void sailToward(VehicleEntity ship, Vec3 goal, double speedFrac) {
        long now = ship.level().getGameTime();
        boolean goalMoved = this.lastGoal == null || this.lastGoal.distanceToSqr(goal) > 10.0D * 10.0D;
        boolean needRepath = this.path.isEmpty() || this.pathIdx >= this.path.size()
                || (goalMoved && now - this.lastSearchTick >= 15L)
                || (now - this.lastSearchTick >= REPATH_TICKS);

        if (needRepath && tryClaimSearchBudget(now)) {
            this.lastSearchTick = now;
            this.lastGoal = goal;
            this.path = computePath(ship.level(), ship, goal);
            this.pathIdx = 0;
        }

        Vec3 steerTarget = goal;
        if (!this.path.isEmpty()) {
            NavalNodeEvaluator.HullProfile prof = NavalNodeEvaluator.profileOf(ship);
            double advanceR = Math.max(5.0D, prof.gridStep() * 2.5D);
            while (this.pathIdx < this.path.size() - 1) {
                Vec3 wp = this.path.get(this.pathIdx);
                double dSq = horizDistSq(ship.position(), wp);
                if (dSq <= advanceR * advanceR) {
                    this.pathIdx++;
                } else {
                    break;
                }
            }
            steerTarget = this.path.get(Math.min(this.pathIdx, this.path.size() - 1));
        }

        float yaw = yawTowards(ship.position(), steerTarget);
        ShipMotionController.submitOrder(ship, steerTarget, yaw, speedFrac, false);
    }

    private static synchronized boolean tryClaimSearchBudget(long now) {
        if (now != lastGlobalTick) {
            lastGlobalTick = now;
            searchesThisTick = 0;
        }
        if (searchesThisTick >= MAX_SEARCHES_PER_TICK) {
            return false;
        }
        searchesThisTick++;
        return true;
    }

    private static final class Node {
        final int gx, gz;
        final float g;
        final float f;
        final Node parent;

        Node(int gx, int gz, float g, float f, @Nullable Node parent) {
            this.gx = gx;
            this.gz = gz;
            this.g = g;
            this.f = f;
            this.parent = parent;
        }
    }

    private static List<Vec3> computePath(Level level, VehicleEntity ship, Vec3 goal) {
        NavalNodeEvaluator.HullProfile prof = NavalNodeEvaluator.profileOf(ship);
        int step = prof.gridStep();
        int refY = Mth.floor(ship.getY());
        int startGx = Math.floorDiv(Mth.floor(ship.getX()), step);
        int startGz = Math.floorDiv(Mth.floor(ship.getZ()), step);
        int goalGx = Math.floorDiv(Mth.floor(goal.x), step);
        int goalGz = Math.floorDiv(Mth.floor(goal.z), step);

        if (startGx == goalGx && startGz == goalGz) {
            return List.of(goal);
        }

        PriorityQueue<Node> open = new PriorityQueue<>(Comparator.comparingDouble(n -> n.f));
        Map<Long, Float> bestG = new HashMap<>();
        Set<Long> closed = new HashSet<>();
        BlockPos.MutableBlockPos m = new BlockPos.MutableBlockPos();

        Node start = new Node(startGx, startGz, 0.0F, heuristic(startGx, startGz, goalGx, goalGz, step), null);
        open.add(start);
        bestG.put(pack(startGx, startGz), 0.0F);

        Node bestSoFar = start;
        float bestH = heuristic(startGx, startGz, goalGx, goalGz, step);
        int expanded = 0;

        while (!open.isEmpty() && expanded < MAX_NODES) {
            Node cur = open.poll();
            long key = pack(cur.gx, cur.gz);
            if (!closed.add(key)) continue;
            expanded++;

            float hCur = heuristic(cur.gx, cur.gz, goalGx, goalGz, step);
            if (hCur < bestH) {
                bestH = hCur;
                bestSoFar = cur;
            }
            if (hCur <= step * 1.5F) {
                return reconstruct(cur, step, refY, goal);
            }

            for (int[] d : DIRS) {
                int nx = cur.gx + d[0];
                int nz = cur.gz + d[1];
                long nKey = pack(nx, nz);
                if (closed.contains(nKey)) continue;

                int wx = nx * step + step / 2;
                int wz = nz * step + step / 2;
                float malus = NavalNodeEvaluator.cellMalus(level, wx, refY, wz, prof, m);
                if (malus < 0.0F) continue;

                float moveCost = ((d[0] != 0 && d[1] != 0) ? 1.414F : 1.0F) * step;
                float candG = cur.g + moveCost + malus;
                Float prevG = bestG.get(nKey);
                if (prevG != null && candG >= prevG) continue;

                bestG.put(nKey, candG);
                float h = heuristic(nx, nz, goalGx, goalGz, step);
                open.add(new Node(nx, nz, candG, candG + h, cur));
            }
        }
        return bestSoFar != start ? reconstruct(bestSoFar, step, refY, null) : List.of();
    }

    private static List<Vec3> reconstruct(Node end, int step, int refY, @Nullable Vec3 exactGoal) {
        List<Vec3> out = new ArrayList<>();
        Node cur = end;
        while (cur != null && cur.parent != null) {
            out.add(new Vec3(cur.gx * step + step * 0.5D, refY, cur.gz * step + step * 0.5D));
            cur = cur.parent;
        }
        Collections.reverse(out);
        if (exactGoal != null) {
            out.add(exactGoal);
        }
        return out;
    }

    private static float heuristic(int ax, int az, int bx, int bz, int step) {
        float dx = (bx - ax) * step;
        float dz = (bz - az) * step;
        return (float) Math.hypot(dx, dz);
    }

    private static long pack(int gx, int gz) {
        return (((long) gx) << 32) | (gz & 0xFFFFFFFFL);
    }

    private static float yawTowards(Vec3 from, Vec3 to) {
        double dx = to.x - from.x;
        double dz = to.z - from.z;
        if (dx * dx + dz * dz < 1.0E-4D) return 0.0F;
        return (float) (Mth.atan2(-dx, dz) * (180.0D / Math.PI));
    }

    private static double horizDistSq(Vec3 a, Vec3 b) {
        double dx = a.x - b.x;
        double dz = a.z - b.z;
        return dx * dx + dz * dz;
    }
}
