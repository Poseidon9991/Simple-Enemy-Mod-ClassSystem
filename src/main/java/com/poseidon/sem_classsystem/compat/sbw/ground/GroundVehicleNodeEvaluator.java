package com.poseidon.sem_classsystem.compat.sbw.ground;

import com.atsuishio.superbwarfare.data.vehicle.subdata.OBBInfo;
import com.atsuishio.superbwarfare.entity.vehicle.base.VehicleEntity;
import com.poseidon.sem_classsystem.compat.sbw.EnhancedFallingTreesCompat;
import com.poseidon.sem_classsystem.compat.sbw.MinefieldTracker;
import com.poseidon.sem_classsystem.compat.sbw.UnitCrewAdapter;
import com.poseidon.sem_classsystem.faction.UnitClass;
import com.poseidon.sem_classsystem.registry.SemcsRegistries;
import it.unimi.dsi.fastutil.longs.Long2ByteOpenHashMap;
import it.unimi.dsi.fastutil.longs.Long2IntOpenHashMap;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.tags.BlockTags;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.level.BlockGetter;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.pathfinder.BlockPathTypes;
import net.minecraft.world.level.pathfinder.Node;
import net.minecraft.world.level.pathfinder.NodeEvaluator;
import net.minecraft.world.level.pathfinder.Target;
import net.minecraft.world.phys.Vec3;

import javax.annotation.Nullable;
import java.util.List;
import java.util.Map;
import java.util.UUID;

// Hull-footprint A* node evaluator for ground vehicles.
//   1. Checks EVERY block inside the real hull footprint (OBB-aware halfW, every Y layer including waist dy=1)
//      so village houses, walls, fences, and roof overhangs are never invisible to A*.
//   2. Rejects cave mouths and low overhangs (!canSeeSky at center and corners).
//   3. Rejects steep drops (>1 block) and corners hanging over ditches/cliffs.
//   4. Forbids diagonal corner-cutting across house corners (checks both cardinal intermediates).
//   5. Adds strong wall-buffer malus (halfW+1 and halfW+2) so vehicles swing wide around houses
//      and naturally prefer open fields & village roads.
public class GroundVehicleNodeEvaluator extends NodeEvaluator {

    private final VehicleEntity vehicle;
    private final int halfW;
    private final int hullH;
    private final boolean canFellTrees;
    @Nullable
    private final UUID driverOwner;
    @Nullable
    private final UnitClass driverFaction;
    @Nullable
    private final Map<Long, Long> badCells;
    private final long nowTick;
    // Per-search memoization:
    //   0 = unsafe, 1 = wide open clear, 2 = near water (36F),
    //   3 = wall/house tight at halfW+1 (28F), 4 = wall/house buffer at halfW+2 (10F)
    private final Long2ByteOpenHashMap footprintCache = new Long2ByteOpenHashMap(512);
    private final Long2IntOpenHashMap groundYCache = new Long2IntOpenHashMap(512);
    private final Long2ByteOpenHashMap skyCache = new Long2ByteOpenHashMap(512);
    private final BlockPos.MutableBlockPos scratch = new BlockPos.MutableBlockPos();

    public GroundVehicleNodeEvaluator(VehicleEntity vehicle, @Nullable Map<Long, Long> badCells, long nowTick) {
        this.vehicle = vehicle;
        double realHalfW = computeHullHalfWidth(vehicle);
        this.halfW = Mth.clamp(Mth.ceil(realHalfW + 0.25D), 1, 3);
        this.hullH = Math.max(2, Mth.ceil(vehicle.getBbHeight()));
        this.canFellTrees = EnhancedFallingTreesCompat.canVehicleFellTrees(vehicle);
        Entity driver = vehicle.getFirstPassenger();
        if (driver instanceof Player pl) {
            this.driverOwner = pl.getUUID();
            this.driverFaction = UnitClass.PMC_UNIT;
        } else if (driver instanceof Mob dm) {
            this.driverOwner = UnitCrewAdapter.getOwnerUuid(dm);
            this.driverFaction = UnitClass.of(dm);
        } else {
            this.driverOwner = null;
            this.driverFaction = null;
        }
        this.badCells = badCells;
        this.nowTick = nowTick;
        this.footprintCache.defaultReturnValue((byte) -1);
        this.groundYCache.defaultReturnValue(Integer.MAX_VALUE);
        this.skyCache.defaultReturnValue((byte) -1);
    }

    public int getHalfWidthBlocks() {
        return this.halfW;
    }

    public static double computeHullHalfWidth(VehicleEntity vehicle) {
        double hw = Math.max(0.9D, vehicle.getBbWidth() * 0.5D);
        try {
            List<OBBInfo> obbs = vehicle.getObb();
            if (obbs != null) {
                for (OBBInfo info : obbs) {
                    if (info == null) continue;
                    Vec3 size = info.getSize();
                    Vec3 pos = info.getPosition();
                    if (size == null) continue;
                    double ox = (pos != null ? Math.abs(pos.x) : 0.0D) + Math.abs(size.x);
                    if (ox > hw && ox <= 4.0D) {
                        hw = ox;
                    }
                }
            }
        } catch (Throwable ignored) {
        }
        return hw;
    }

    public static double computeHullHalfLength(VehicleEntity vehicle) {
        double hl = Math.max(1.4D, vehicle.getBbWidth() * 0.65D);
        try {
            List<OBBInfo> obbs = vehicle.getObb();
            if (obbs != null) {
                for (OBBInfo info : obbs) {
                    if (info == null) continue;
                    Vec3 size = info.getSize();
                    Vec3 pos = info.getPosition();
                    if (size == null) continue;
                    double oz = (pos != null ? Math.abs(pos.z) : 0.0D) + Math.abs(size.z);
                    if (oz > hl && oz <= 6.5D) {
                        hl = oz;
                    }
                }
            }
        } catch (Throwable ignored) {
        }
        return hl;
    }

    public boolean isCellSafeInWorld(BlockGetter worldLevel, int cx, int cy, int cz) {
        BlockGetter prev = this.level;
        if (prev == null) {
            this.level = (net.minecraft.world.level.PathNavigationRegion) (worldLevel instanceof net.minecraft.world.level.PathNavigationRegion r ? r : null);
        }
        if (this.level == null) {
            return false;
        }
        long key = BlockPos.asLong(cx, cy, cz);
        return classifyFootprintCached(cx, cy, cz, key) != 0;
    }

    public int findSafeGroundY(int x, int hintY, int z) {
        if (this.level == null) return Integer.MIN_VALUE;
        int gy = findGroundY(x, hintY, z);
        if (gy != Integer.MIN_VALUE) return gy;
        for (int dy = 10; dy >= -10; dy--) {
            if (dy >= -2 && dy <= 2) continue;
            int cy = hintY + dy;
            this.scratch.set(x, cy - 1, z);
            if (!isSolidSupport(this.level.getBlockState(this.scratch), this.scratch)) continue;
            this.scratch.set(x, cy, z);
            if (isPassable(this.level.getBlockState(this.scratch), this.scratch)) {
                return cy;
            }
        }
        return Integer.MIN_VALUE;
    }

    public boolean isPassableBlock(BlockGetter world, BlockPos pos, BlockState state) {
        if (!state.getFluidState().isEmpty()) return false;
        if (state.is(SemcsRegistries.VEHICLE_DEPOT.get())) return true;
        if (state.isAir() || state.is(BlockTags.LEAVES) || state.is(BlockTags.REPLACEABLE)) {
            return true;
        }
        if (this.canFellTrees && EnhancedFallingTreesCompat.isFellable(world, pos, state)) {
            return true;
        }
        var shape = state.getCollisionShape(world, pos);
        if (shape.isEmpty()) return true;
        // Allow low ground coverings (carpets, thin snow layers, rails, pressure plates)
        return shape.max(Direction.Axis.Y) <= 0.25D;
    }

    // Allows 1-block climbable terrain steps (dirt/grass/slabs/stairs) at foot level (dy=0)
    // while strictly rejecting fences, walls, fence gates, doors, and fluids.
    private boolean isClimbableStepAtFoot(BlockGetter world, BlockPos pos, BlockState state) {
        if (isPassableBlock(world, pos, state)) return true;
        if (!state.getFluidState().isEmpty()) return false;
        if (state.is(BlockTags.FENCES) || state.is(BlockTags.WALLS)
                || state.is(BlockTags.FENCE_GATES) || state.is(BlockTags.DOORS)) {
            return false;
        }
        var shape = state.getCollisionShape(world, pos);
        return !shape.isEmpty() && shape.max(Direction.Axis.Y) <= 1.0D;
    }

    @Override
    public Node getStart() {
        BlockPos p = this.vehicle.blockPosition();
        int y = findGroundY(p.getX(), p.getY(), p.getZ());
        if (y == Integer.MIN_VALUE) {
            Node n = this.getNode(p.getX(), p.getY(), p.getZ());
            n.type = BlockPathTypes.WATER;
            n.costMalus = 0.0F;
            return n;
        }
        Node n = this.getNode(p.getX(), y, p.getZ());
        n.type = BlockPathTypes.WALKABLE;
        n.costMalus = 0.0F;
        return n;
    }

    @Override
    public Target getGoal(double x, double y, double z) {
        int gx = Mth.floor(x);
        int gz = Mth.floor(z);
        int hintY = Mth.floor(y);
        int gy = findSafeGroundY(gx, hintY, gz);
        if (gy == Integer.MIN_VALUE) {
            gy = hintY;
        }
        return new Target(this.getNode(gx, gy, gz));
    }

    @Override
    public int getNeighbors(Node[] neighbors, Node current) {
        int count = 0;
        for (int dx = -1; dx <= 1; dx++) {
            for (int dz = -1; dz <= 1; dz++) {
                if (dx == 0 && dz == 0) continue;
                int nx = current.x + dx;
                int nz = current.z + dz;
                int ny = findGroundY(nx, current.y, nz);
                if (ny == Integer.MIN_VALUE) continue;
                // Strictly forbid >1 block step up or down (no cliff drops / pit dives)
                if (Math.abs(ny - current.y) > 1) continue;

                // Diagonal corner-cutting guard: BOTH cardinal intermediates must have safe hull footprints
                // so wide vehicles never cut diagonally through the corner of a village house!
                if (dx != 0 && dz != 0) {
                    int ay = findGroundY(current.x + dx, current.y, current.z);
                    int by = findGroundY(current.x, current.y, current.z + dz);
                    if (ay == Integer.MIN_VALUE || by == Integer.MIN_VALUE
                            || Math.abs(ay - current.y) > 1 || Math.abs(by - current.y) > 1) {
                        continue;
                    }
                    if (classifyFootprintCached(current.x + dx, ay, current.z, BlockPos.asLong(current.x + dx, ay, current.z)) == 0
                            || classifyFootprintCached(current.x, by, current.z + dz, BlockPos.asLong(current.x, by, current.z + dz)) == 0) {
                        continue;
                    }
                }

                long cellKey = BlockPos.asLong(nx, ny, nz);
                byte safety = classifyFootprintCached(nx, ny, nz, cellKey);
                if (safety == 0) continue;

                Node node = this.getNode(nx, ny, nz);
                if (node.closed) continue;

                float malus = switch (safety) {
                    case 2 -> 36.0F;
                    case 3 -> 28.0F;
                    case 4 -> 10.0F;
                    default -> 0.0F;
                };
                if (this.badCells != null) {
                    Long exp = this.badCells.get(cellKey);
                    if (exp != null && exp > this.nowTick) {
                        malus += 55.0F;
                    }
                }
                if (MinefieldTracker.isFriendlyMineNear(
                        this.vehicle.level(), nx, ny, nz, this.driverOwner, this.driverFaction, true)) {
                    malus += 65.0F;
                }
                node.type = BlockPathTypes.WALKABLE;
                node.costMalus = malus;
                neighbors[count++] = node;
            }
        }
        return count;
    }

    @Override
    public BlockPathTypes getBlockPathType(BlockGetter level, int x, int y, int z, Mob mob) {
        return BlockPathTypes.WALKABLE;
    }

    @Override
    public BlockPathTypes getBlockPathType(BlockGetter level, int x, int y, int z) {
        return BlockPathTypes.WALKABLE;
    }

    private int findGroundY(int x, int hintY, int z) {
        long colKey = BlockPos.asLong(x, hintY, z);
        int cached = this.groundYCache.get(colKey);
        if (cached != Integer.MAX_VALUE) return cached;
        BlockPos.MutableBlockPos m = this.scratch;
        int found = Integer.MIN_VALUE;
        for (int dy = 2; dy >= -2; dy--) {
            int y = hintY + dy;
            m.set(x, y - 1, z);
            BlockState below = this.level.getBlockState(m);
            if (!isSolidSupport(below, m)) continue;
            m.set(x, y, z);
            BlockState at = this.level.getBlockState(m);
            if (isPassable(at, m)) {
                found = y;
                break;
            }
        }
        this.groundYCache.put(colKey, found);
        return found;
    }

    private boolean hasOpenSkyCached(int cx, int cy, int cz) {
        long key = BlockPos.asLong(cx, cy, cz);
        byte cached = this.skyCache.get(key);
        if (cached != -1) return cached == 1;
        Level world = this.vehicle.level();
        this.scratch.set(cx, cy, cz);
        if (!world.hasChunkAt(this.scratch)) {
            this.skyCache.put(key, (byte) 0);
            return false;
        }
        boolean open = world.canSeeSky(this.scratch);
        // Under forest canopies, allow tree-felling vehicles to look past leaves & natural tree trunks
        // while strictly rejecting solid building roofs, eaves, and caves.
        if (!open && this.canFellTrees) {
            int maxY = Math.min(world.getMaxBuildHeight() - 1, cy + 16);
            boolean treeOnly = true;
            for (int y = cy; y <= maxY; y++) {
                this.scratch.set(cx, y, cz);
                if (world.canSeeSky(this.scratch)) {
                    open = true;
                    break;
                }
                BlockState s = this.level.getBlockState(this.scratch);
                if (s.isAir() || EnhancedFallingTreesCompat.isFoliage(s)
                        || EnhancedFallingTreesCompat.isFellable(this.level, this.scratch, s)) {
                    continue;
                }
                if (!s.getCollisionShape(this.level, this.scratch).isEmpty()) {
                    treeOnly = false;
                    break;
                }
            }
            if (!open && treeOnly) {
                open = world.canSeeSky(this.scratch.set(cx, maxY, cz));
            }
        }
        this.skyCache.put(key, (byte) (open ? 1 : 0));
        return open;
    }

    private byte classifyFootprintCached(int cx, int cy, int cz, long key) {
        byte cached = this.footprintCache.get(key);
        if (cached != -1) return cached;
        byte result;
        if (!isSafeFootprint(cx, cy, cz)) {
            result = 0;
        } else if (isNearWater(cx, cy, cz)) {
            result = 2;
        } else if (hasRingObstacle(cx, cy, cz, this.halfW + 1)) {
            result = 3;
        } else if (hasRingObstacle(cx, cy, cz, this.halfW + 2)) {
            result = 4;
        } else {
            result = 1;
        }
        this.footprintCache.put(key, result);
        return result;
    }

    private boolean hasRingObstacle(int cx, int cy, int cz, int r) {
        BlockPos.MutableBlockPos m = this.scratch;
        for (int dx = -r; dx <= r; dx++) {
            for (int dz = -r; dz <= r; dz++) {
                if (Math.abs(dx) < r && Math.abs(dz) < r) continue;
                m.set(cx + dx, cy + 1, cz + dz);
                if (!isPassable(this.level.getBlockState(m), m)) {
                    return true;
                }
                m.set(cx + dx, cy, cz + dz);
                if (!isClimbableStepAtFoot(this.level, m, this.level.getBlockState(m))) {
                    return true;
                }
            }
        }
        return false;
    }

    private boolean isSafeFootprint(int cx, int cy, int cz) {
        // 1. Open sky above center AND hull corners (rejects caves, bridges, and house roof overhangs)
        int skyY = cy + this.hullH + 1;
        if (!hasOpenSkyCached(cx, skyY, cz)) {
            return false;
        }
        for (int sx = -this.halfW; sx <= this.halfW; sx += this.halfW * 2) {
            for (int sz = -this.halfW; sz <= this.halfW; sz += this.halfW * 2) {
                if (!hasOpenSkyCached(cx + sx, skyY, cz + sz)) {
                    return false;
                }
            }
        }

        BlockPos.MutableBlockPos m = this.scratch;
        int nearDepotState = -1; // -1 = unchecked, 0 = false, 1 = true

        // 2. Full hull clearance check: EVERY block inside [-halfW..+halfW] at EVERY integer Y (0..hullH).
        //    Check dy = 1 (waist height) FIRST so walls, houses, fences, and doors reject on the first hit!
        for (int pass = 0; pass <= this.hullH; pass++) {
            int dy = (pass == 0) ? 1 : (pass == 1 ? 0 : pass);
            for (int dx = -this.halfW; dx <= this.halfW; dx++) {
                for (int dz = -this.halfW; dz <= this.halfW; dz++) {
                    m.set(cx + dx, cy + dy, cz + dz);
                    BlockState state = this.level.getBlockState(m);
                    if (dy <= 1 && state.getFluidState().isEmpty()
                            && (state.is(net.minecraftforge.common.Tags.Blocks.CHESTS)
                            || state.is(net.minecraftforge.common.Tags.Blocks.BARRELS))) {
                        if (nearDepotState == -1) {
                            nearDepotState = isNearDepotBlock(cx, cy, cz) ? 1 : 0;
                        }
                        if (nearDepotState == 1) {
                            continue;
                        }
                        m.set(cx + dx, cy + dy, cz + dz);
                    }
                    if (dy == 0) {
                        if (!isClimbableStepAtFoot(this.level, m, state)) {
                            return false;
                        }
                    } else if (!isPassable(state, m)) {
                        return false;
                    }
                }
            }
        }

        // 3. Corner wheel ground support: reject cells where outer corners hang over ditches/cliffs/water
        for (int sx = -this.halfW; sx <= this.halfW; sx += this.halfW * 2) {
            for (int sz = -this.halfW; sz <= this.halfW; sz += this.halfW * 2) {
                int gy = findGroundY(cx + sx, cy, cz + sz);
                if (gy == Integer.MIN_VALUE || Math.abs(gy - cy) > 2) {
                    return false;
                }
            }
        }

        // 4. Pinhole / dead-end trap rejection: allow 1-block-per-step slopes and 3-sided Depot bays
        int exits = 0;
        int maxExitDy = this.halfW + 1;
        for (Direction dir : Direction.Plane.HORIZONTAL) {
            int nx = cx + dir.getStepX() * (this.halfW + 1);
            int nz = cz + dir.getStepZ() * (this.halfW + 1);
            int ny = findSafeGroundY(nx, cy, nz);
            if (ny != Integer.MIN_VALUE && Math.abs(ny - cy) <= maxExitDy) {
                exits++;
            }
        }
        int minExits = (nearDepotState == 1 || (nearDepotState == -1 && isNearDepotBlock(cx, cy, cz))) ? 1 : 2;
        return exits >= minExits;
    }

    private boolean isNearDepotBlock(int cx, int cy, int cz) {
        BlockPos.MutableBlockPos m = this.scratch;
        for (int ddx = -2; ddx <= 2; ddx++) {
            for (int ddz = -2; ddz <= 2; ddz++) {
                m.set(cx + ddx, cy, cz + ddz);
                if (this.level.getBlockState(m).is(SemcsRegistries.VEHICLE_DEPOT.get())) {
                    return true;
                }
            }
        }
        return false;
    }

    private boolean isNearWater(int cx, int cy, int cz) {
        BlockPos.MutableBlockPos m = this.scratch;
        int r = this.halfW + 1;
        for (int dx = -r; dx <= r; dx++) {
            for (int dz = -r; dz <= r; dz++) {
                if (Math.abs(dx) < r && Math.abs(dz) < r) continue;
                for (int dy = -1; dy <= 0; dy++) {
                    m.set(cx + dx, cy + dy, cz + dz);
                    if (!this.level.getFluidState(m).isEmpty()) {
                        return true;
                    }
                }
            }
        }
        return false;
    }

    private boolean isSolidSupport(BlockState state, BlockPos pos) {
        if (state.isAir() || !state.getFluidState().isEmpty() || state.is(BlockTags.LEAVES)) return false;
        return !state.getCollisionShape(this.level, pos).isEmpty();
    }

    private boolean isPassable(BlockState state, BlockPos pos) {
        return isPassableBlock(this.level, pos, state);
    }
}
