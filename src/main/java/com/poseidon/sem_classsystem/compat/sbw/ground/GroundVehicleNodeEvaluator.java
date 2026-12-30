package com.poseidon.sem_classsystem.compat.sbw.ground;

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

import javax.annotation.Nullable;
import java.util.Map;
import java.util.UUID;

// Hull-footprint A* node evaluator for ground vehicles.
// Prevents the classic tacz_sewv bugs:
//   1. Rejects cave mouths and low overhangs (!canSeeSky or ceiling < hullHeight + 2).
//   2. Rejects enclosed pit/pinhole traps (cells walled >=2 blocks high on >=3 sides,
//      or >=2 sides without a <=1-block climb-out neighbor).
//   3. Rejects steep drops (>1.5 blocks) so hulls never drive off cliffs or into ravines.
//   4. Applies dynamic penalty costs to recently stalled obstacle cells to force reroutes.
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
    // Per-search memoization: 0=unsafe, 1=safe dry clear, 2=near water (28F), 3=side obstacle tight (14F)
    private final Long2ByteOpenHashMap footprintCache = new Long2ByteOpenHashMap(256);
    private final Long2IntOpenHashMap groundYCache = new Long2IntOpenHashMap(256);
    private final Long2ByteOpenHashMap skyCache = new Long2ByteOpenHashMap(256);
    private final BlockPos.MutableBlockPos scratch = new BlockPos.MutableBlockPos();

    public GroundVehicleNodeEvaluator(VehicleEntity vehicle, @Nullable Map<Long, Long> badCells, long nowTick) {
        this.vehicle = vehicle;
        this.halfW = Math.max(1, Mth.ceil(vehicle.getBbWidth() * 0.5F));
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

    @Override
    public Node getStart() {
        BlockPos p = this.vehicle.blockPosition();
        int y = findGroundY(p.getX(), p.getY(), p.getZ());
        if (y == Integer.MIN_VALUE) {
            // Vehicle may already be partially in water or odd terrain: anchor at current Y
            // so A* can step straight back out onto dry WALKABLE land.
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
        int gy = findGroundY(gx, hintY, gz);
        if (gy == Integer.MIN_VALUE) {
            for (int dy = 14; dy >= -14; dy--) {
                if (dy >= -2 && dy <= 2) continue;
                int cy = hintY + dy;
                this.scratch.set(gx, cy - 1, gz);
                BlockState below = this.level.getBlockState(this.scratch);
                if (!isSolidSupport(below, this.scratch)) continue;
                this.scratch.set(gx, cy, gz);
                if (isPassable(this.level.getBlockState(this.scratch), this.scratch)) {
                    gy = cy;
                    break;
                }
            }
        }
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

                // Diagonal corner-cutting guard
                if (dx != 0 && dz != 0) {
                    int ay = findGroundY(current.x + dx, current.y, current.z);
                    int by = findGroundY(current.x, current.y, current.z + dz);
                    if (ay == Integer.MIN_VALUE || by == Integer.MIN_VALUE
                            || Math.abs(ay - current.y) > 1 || Math.abs(by - current.y) > 1) {
                        continue;
                    }
                }

                long cellKey = BlockPos.asLong(nx, ny, nz);
                byte safety = classifyFootprintCached(nx, ny, nz, cellKey);
                if (safety == 0) continue;

                Node node = this.getNode(nx, ny, nz);
                if (node.closed) continue;

                float malus = switch (safety) {
                    case 2 -> 28.0F;
                    case 3 -> 14.0F;
                    default -> 0.0F;
                };
                if (this.badCells != null) {
                    Long exp = this.badCells.get(cellKey);
                    if (exp != null && exp > this.nowTick) {
                        malus += 40.0F;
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
        // Under forest canopies, allow tree-felling vehicles to look past leaves & fellable logs
        // while still rejecting solid non-tree roofs/caves.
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
        } else if (hasSideObstacle(cx, cy, cz)) {
            result = 3;
        } else {
            result = 1;
        }
        this.footprintCache.put(key, result);
        return result;
    }

    private boolean hasSideObstacle(int cx, int cy, int cz) {
        BlockPos.MutableBlockPos m = this.scratch;
        int r = this.halfW + 1;
        for (int dx = -r; dx <= r; dx++) {
            for (int dz = -r; dz <= r; dz++) {
                if (Math.abs(dx) < r && Math.abs(dz) < r) continue;
                m.set(cx + dx, cy + 1, cz + dz);
                if (!isPassable(this.level.getBlockState(m), m)) {
                    return true;
                }
            }
        }
        return false;
    }

    private boolean isSafeFootprint(int cx, int cy, int cz) {
        // 1. Cave / low-overhang rejection: check open sky above vehicle center (never loads unloaded chunks)
        if (!hasOpenSkyCached(cx, cy + this.hullH + 1, cz)) {
            return false;
        }
        BlockPos.MutableBlockPos m = this.scratch;
        // Sample center column + perimeter ring at ground, waist, and roof heights (~5x fewer lookups than dense cube)
        int topDy = this.hullH + 1;
        for (int dy = 0; dy <= topDy; dy++) {
            m.set(cx, cy + dy, cz);
            if (!isPassable(this.level.getBlockState(m), m)) {
                return false;
            }
        }
        int nearDepotState = -1; // -1 = unchecked, 0 = false, 1 = true
        int stepY = topDy > 2 ? 2 : 1;
        for (int dy = 0; dy <= topDy; dy += stepY) {
            for (int dx = -this.halfW; dx <= this.halfW; dx++) {
                for (int dz = -this.halfW; dz <= this.halfW; dz++) {
                    if (Math.abs(dx) < this.halfW && Math.abs(dz) < this.halfW) continue;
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
                    if (!isPassable(state, m)) {
                        return false;
                    }
                }
            }
        }
        if ((topDy % stepY) != 0) {
            for (int dx = -this.halfW; dx <= this.halfW; dx += this.halfW) {
                for (int dz = -this.halfW; dz <= this.halfW; dz += this.halfW) {
                    if (dx == 0 && dz == 0) continue;
                    m.set(cx + dx, cy + topDy, cz + dz);
                    if (!isPassable(this.level.getBlockState(m), m)) {
                        return false;
                    }
                }
            }
        }

        // 2. Pinhole / pit enclosure rejection: require at least 2 walkable cardinal exits
        int exits = 0;
        for (Direction dir : Direction.Plane.HORIZONTAL) {
            int nx = cx + dir.getStepX() * (this.halfW + 1);
            int nz = cz + dir.getStepZ() * (this.halfW + 1);
            int ny = findGroundY(nx, cy, nz);
            if (ny != Integer.MIN_VALUE && Math.abs(ny - cy) <= 1) {
                exits++;
            }
        }
        return exits >= 2;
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
                    if (!this.level.getBlockState(m).getFluidState().isEmpty()) {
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
        // Check fluids FIRST so waterlogged plants / seagrass / kelp / bubble columns never count as dry ground!
        if (!state.getFluidState().isEmpty()) return false;
        if (state.is(SemcsRegistries.VEHICLE_DEPOT.get())) return true;
        if (state.isAir() || state.is(BlockTags.LEAVES) || state.is(BlockTags.REPLACEABLE)) {
            return true;
        }
        if (this.canFellTrees && EnhancedFallingTreesCompat.isFellable(this.level, pos, state)) {
            return true;
        }
        return state.getCollisionShape(this.level, pos).isEmpty();
    }
}
