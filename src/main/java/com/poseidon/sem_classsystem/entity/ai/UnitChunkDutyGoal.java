package com.poseidon.sem_classsystem.entity.ai;

import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.registries.Registries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.ai.goal.Goal;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.level.pathfinder.Path;
import net.minecraft.world.phys.Vec3;
import com.poseidon.sem_classsystem.event.TanyaFlightEvents;
import com.poseidon.sem_classsystem.needs.UnitNeeds;
import net.nekoyuni.SimpleEnemyMod.entity.unit.PmcUnitEntity;
import net.nekoyuni.SimpleEnemyMod.entity.unit.util.SoldierState;

import javax.annotation.Nullable;
import java.util.EnumSet;
import java.util.UUID;

// Chunk duty: the unit holds or patrols a player-claimed chunk, assigned
// from the world map (PacketAssignDuty). State rides on the unit's
// persistent NBT so it survives save/load; any fresh SEM order clears it
// (see MixinPmcUnitDutyClear), which keeps "duty" strictly a background job.
//
// Priority 2 - above SEM's CommanderOrderGoal (priority 3, MOVE flag) so a
// posted guard actually drives movement, but below combat/melee/self-heal
// (priority 1-2 combat goals win while a target is up; canUse also bails
// the moment the unit has a live target).
public class UnitChunkDutyGoal extends Goal {

    public static final int DUTY_GUARD = 1;
    public static final int DUTY_PATROL = 2;
    public static final int DUTY_ROUTE = 3;
    public static final int DUTY_POST = 4;
    public static final int DUTY_FLY_PATROL = 5;
    public static final int DUTY_FLY_ROUTE = 6;

    private static final String TAG_DUTY = "semcs_duty";        // 0 none, 1 guard, 2 patrol, 3 route, 4 post, 5 fly patrol, 6 fly route
    private static final String TAG_X = "semcs_duty_x";         // anchor chunk coords
    private static final String TAG_Z = "semcs_duty_z";
    private static final String TAG_DIM = "semcs_duty_dim";
    private static final String TAG_CHUNKS = "semcs_duty_chunks"; // guard/patrol region (ChunkPos.asLong)
    private static final String TAG_ROUTE = "semcs_route";      // BlockPos.asLong waypoints
    private static final String TAG_ROUTE_IDX = "semcs_route_idx";
    private static final String TAG_FLY_WAIT_UNTIL = "semcs_fly_wait_until";
    private static final String TAG_POST = "semcs_post";        // guard-post binding (BlockPos.asLong);
                                                                // survives duty clears so "return to post" works

    private static final int PATROL_RADIUS = 7;                 // blocks around chunk centre
    private static final int WAIT_MIN = 60;
    private static final int WAIT_SPAN = 80;
    private static final int ROUTE_WAIT_MIN = 20;               // waypoint dwell
    private static final int ROUTE_WAIT_SPAN = 41;              // 20-60 ticks
    private static final double ROUTE_REACH_SQR = 6.25D;        // ~2.5 blocks

    private final PmcUnitEntity unit;
    private int waitTicks = 0;
    private int repathTicks = 0;
    private boolean routeWalking = false;

    public UnitChunkDutyGoal(PmcUnitEntity unit) {
        this.unit = unit;
        this.setFlags(EnumSet.of(Flag.MOVE));
    }

    // ---- NBT state ----------------------------------------------------------

    public static void assign(PmcUnitEntity unit, String dimension,
                              int chunkX, int chunkZ, int mode) {
        assign(unit, dimension, chunkX, chunkZ, mode,
                new long[]{ChunkPos.asLong(chunkX, chunkZ)});
    }

    // GUARD/PATROL over a merged claim region: `region` is every chunk in the
    // connected patch (PacketAssignDuty flood-fills it from the claims map).
    // The anchor chunk stays in TAG_X/Z so the map tether has a home; the
    // region array is what the unit actually walks.
    public static void assign(PmcUnitEntity unit, String dimension,
                              int chunkX, int chunkZ, int mode, long[] region) {
        CompoundTag data = unit.getPersistentData();
        data.putInt(TAG_DUTY, mode);
        data.putInt(TAG_X, chunkX);
        data.putInt(TAG_Z, chunkZ);
        data.putString(TAG_DIM, dimension);
        if (region == null || region.length == 0) {
            region = new long[]{ChunkPos.asLong(chunkX, chunkZ)};
        }
        data.putLongArray(TAG_CHUNKS, region);
        data.remove(TAG_ROUTE);
        data.remove(TAG_ROUTE_IDX);
    }

    // ROUTE duty: cyclic waypoint loop. The first node's chunk doubles as the
    // marker's duty chunk so the map has somewhere to hang the tether.
    public static void assignRoute(PmcUnitEntity unit, String dimension, long[] route) {
        if (route.length == 0) {
            return;
        }
        CompoundTag data = unit.getPersistentData();
        BlockPos first = BlockPos.of(route[0]);
        data.putInt(TAG_DUTY, DUTY_ROUTE);
        data.putInt(TAG_X, first.getX() >> 4);
        data.putInt(TAG_Z, first.getZ() >> 4);
        data.putString(TAG_DIM, dimension);
        data.putLongArray(TAG_ROUTE, route);
        data.putInt(TAG_ROUTE_IDX, 0);
        data.remove(TAG_FLY_WAIT_UNTIL);
    }

    // FLY PATROL (auto route around claimed chunks) - mage units only (Tanya set).
    public static void assignFlyPatrol(PmcUnitEntity unit, String dimension,
                                       int chunkX, int chunkZ, long[] region, long[] route) {
        if (route == null || route.length == 0) {
            return;
        }
        CompoundTag data = unit.getPersistentData();
        data.putInt(TAG_DUTY, DUTY_FLY_PATROL);
        data.putInt(TAG_X, chunkX);
        data.putInt(TAG_Z, chunkZ);
        data.putString(TAG_DIM, dimension);
        if (region == null || region.length == 0) {
            region = new long[]{ChunkPos.asLong(chunkX, chunkZ)};
        }
        data.putLongArray(TAG_CHUNKS, region);
        data.putLongArray(TAG_ROUTE, route);
        data.putInt(TAG_ROUTE_IDX, 0);
        data.remove(TAG_FLY_WAIT_UNTIL);
    }

    // FLY ROUTE (custom plotted aerial waypoint loop) - mage units only (Tanya set).
    public static void assignFlyRoute(PmcUnitEntity unit, String dimension, long[] route) {
        if (route == null || route.length == 0) {
            return;
        }
        CompoundTag data = unit.getPersistentData();
        BlockPos first = BlockPos.of(route[0]);
        data.putInt(TAG_DUTY, DUTY_FLY_ROUTE);
        data.putInt(TAG_X, first.getX() >> 4);
        data.putInt(TAG_Z, first.getZ() >> 4);
        data.putString(TAG_DIM, dimension);
        data.putLongArray(TAG_ROUTE, route);
        data.putInt(TAG_ROUTE_IDX, 0);
        data.remove(TAG_CHUNKS);
        data.remove(TAG_FLY_WAIT_UNTIL);
    }

    public static boolean isFlyDuty(int duty) {
        return duty == DUTY_FLY_PATROL || duty == DUTY_FLY_ROUTE;
    }

    /**
     * Returns the active aerial patrol waypoint for a mage unit on Fly Patrol / Fly Route,
     * advancing cyclically as the unit flies over each waypoint. Returns {@code null} when
     * not on active fly duty, missing the full Tanya set, in combat, or resting.
     */
    @Nullable
    public static Vec3 currentFlyPatrolTarget(PmcUnitEntity unit) {
        CompoundTag data = unit.getPersistentData();
        int duty = data.getInt(TAG_DUTY);
        if (!isFlyDuty(duty)
                || (!TanyaFlightEvents.hasFullTanyaSet(unit)
                        && !com.poseidon.sem_classsystem.compat.sbw.SbwCompat.isInHelicopter(unit))) {
            return null;
        }
        if (unit.getTarget() != null && unit.getTarget().isAlive()) {
            return null;
        }
        if (UnitRaidDefenseGoal.isRaidActiveFor(unit)) {
            return null;
        }
        if (UnitNeeds.needsRest(unit)) {
            return null;
        }
        String dim = unit.level().dimension().location().toString();
        if (!dim.equals(data.getString(TAG_DIM))) {
            return null;
        }
        long[] route = data.getLongArray(TAG_ROUTE);
        if (route.length == 0) {
            int cx = data.getInt(TAG_X);
            int cz = data.getInt(TAG_Z);
            return new Vec3((cx << 4) + 8.5D, unit.getY(), (cz << 4) + 8.5D);
        }
        int idx = Math.floorMod(data.getInt(TAG_ROUTE_IDX), route.length);
        BlockPos wp = BlockPos.of(route[idx]);
        double tx = wp.getX() + 0.5D;
        double tz = wp.getZ() + 0.5D;
        double dx = tx - unit.getX();
        double dz = tz - unit.getZ();
        if (dx * dx + dz * dz <= 20.25D) { // within 4.5 blocks horizontally
            long now = unit.level().getGameTime();
            long waitUntil = data.getLong(TAG_FLY_WAIT_UNTIL);
            if (waitUntil <= 0L) {
                data.putLong(TAG_FLY_WAIT_UNTIL, now + 18L); // brief aerial scan before banking to next leg
            } else if (now >= waitUntil) {
                data.remove(TAG_FLY_WAIT_UNTIL);
                int nextIdx = (idx + 1) % route.length;
                data.putInt(TAG_ROUTE_IDX, nextIdx);
                wp = BlockPos.of(route[nextIdx]);
                tx = wp.getX() + 0.5D;
                tz = wp.getZ() + 0.5D;
            }
        } else if (data.contains(TAG_FLY_WAIT_UNTIL)) {
            data.remove(TAG_FLY_WAIT_UNTIL);
        }
        return new Vec3(tx, wp.getY(), tz);
    }

    @Nullable
    public static Vec3 activeDutyFlyTarget(PmcUnitEntity unit) {
        CompoundTag data = unit.getPersistentData();
        int duty = data.getInt(TAG_DUTY);
        if (duty == 0 || isFlyDuty(duty)) {
            return null;
        }
        String dim = unit.level().dimension().location().toString();
        if (!dim.equals(data.getString(TAG_DIM))) {
            return null;
        }
        if (duty == DUTY_POST && data.contains(TAG_POST)) {
            BlockPos post = BlockPos.of(data.getLong(TAG_POST));
            return Vec3.atCenterOf(post.above());
        }
        if (duty == DUTY_ROUTE) {
            long[] route = data.getLongArray(TAG_ROUTE);
            if (route.length > 0) {
                int idx = Math.floorMod(data.getInt(TAG_ROUTE_IDX), route.length);
                BlockPos wp = BlockPos.of(route[idx]);
                if (unit.distanceToSqr(Vec3.atCenterOf(wp)) <= ROUTE_REACH_SQR) {
                    idx = (idx + 1) % route.length;
                    data.putInt(TAG_ROUTE_IDX, idx);
                    wp = BlockPos.of(route[idx]);
                }
                return Vec3.atCenterOf(wp);
            }
        }
        if (duty == DUTY_GUARD || duty == DUTY_PATROL) {
            Path path = unit.getNavigation().getPath();
            if (path != null && !path.isDone() && path.getTarget() != null) {
                return Vec3.atBottomCenterOf(path.getTarget());
            }
            long[] region = dutyChunks(unit);
            if (region.length > 0) {
                long home = region[Math.floorMod(unit.getId(), region.length)];
                BlockPos p = new ChunkPos(home).getWorldPosition();
                int sy = unit.level().getHeight(Heightmap.Types.MOTION_BLOCKING_NO_LEAVES, p.getX() + 8, p.getZ() + 8);
                return new Vec3(p.getX() + 8.5D, Math.max(unit.level().getMinBuildHeight() + 1, sy), p.getZ() + 8.5D);
            }
        }
        return null;
    }

    public static void clear(PmcUnitEntity unit) {
        CompoundTag data = unit.getPersistentData();
        data.remove(TAG_DUTY);
        data.remove(TAG_X);
        data.remove(TAG_Z);
        data.remove(TAG_DIM);
        data.remove(TAG_ROUTE);
        data.remove(TAG_ROUTE_IDX);
        data.remove(TAG_CHUNKS);
        data.remove(TAG_FLY_WAIT_UNTIL);
        // NOTE: TAG_POST (the guard-post binding) deliberately survives -
        // a normal order clears the duty, not the post the unit belongs to.
    }

    // ---- Guard-post binding ---------------------------------------------------

    // Bind a unit to a guard post. Binding is separate from duty: the post
    // slot is owned by the block entity, the unit tag just remembers where
    // "home" is so the map's Return-to-post order can send it back.
    public static void bindPost(PmcUnitEntity unit, BlockPos post) {
        unit.getPersistentData().putLong(TAG_POST, post.asLong());
    }

    public static void unbindPost(PmcUnitEntity unit) {
        unit.getPersistentData().remove(TAG_POST);
    }

    // Bound post position, or null when unbound.
    public static BlockPos boundPost(PmcUnitEntity unit) {
        CompoundTag data = unit.getPersistentData();
        return data.contains(TAG_POST) ? BlockPos.of(data.getLong(TAG_POST)) : null;
    }

    // POST duty: march to the bound post and hold position on it. The post
    // chunk doubles as the map-tether anchor like the other duty modes.
    public static void assignPost(PmcUnitEntity unit, String dimension, BlockPos post) {
        CompoundTag data = unit.getPersistentData();
        data.putInt(TAG_DUTY, DUTY_POST);
        data.putInt(TAG_X, post.getX() >> 4);
        data.putInt(TAG_Z, post.getZ() >> 4);
        data.putString(TAG_DIM, dimension);
        data.putLong(TAG_POST, post.asLong());
        data.remove(TAG_ROUTE);
        data.remove(TAG_ROUTE_IDX);
        data.remove(TAG_CHUNKS);
    }

    public static int dutyOf(PmcUnitEntity unit) {
        return unit.getPersistentData().getInt(TAG_DUTY);
    }

    public static int dutyChunkX(PmcUnitEntity unit) {
        return unit.getPersistentData().getInt(TAG_X);
    }

    public static int dutyChunkZ(PmcUnitEntity unit) {
        return unit.getPersistentData().getInt(TAG_Z);
    }

    // Route waypoints (BlockPos.asLong); empty unless the unit is on route duty.
    public static long[] dutyRoute(PmcUnitEntity unit) {
        return unit.getPersistentData().getLongArray(TAG_ROUTE);
    }

    // Guard/patrol region (ChunkPos.asLong). Falls back to the anchor chunk
    // alone for units that saved before regions existed.
    public static long[] dutyChunks(PmcUnitEntity unit) {
        CompoundTag data = unit.getPersistentData();
        long[] region = data.getLongArray(TAG_CHUNKS);
        if (region.length == 0 && data.getInt(TAG_DUTY) != 0) {
            return new long[]{ChunkPos.asLong(
                    data.getInt(TAG_X), data.getInt(TAG_Z))};
        }
        return region;
    }

    // Called after a successful unclaim: the owner's units posted to the
    // removed chunk (guard/patrol) or routed through it lose their duty.
    public static void clearDutyInChunk(MinecraftServer server, UUID owner,
                                        String dim, int chunkX, int chunkZ) {
        ResourceLocation loc = ResourceLocation.tryParse(dim);
        if (loc == null) {
            return;
        }
        ServerLevel level = server.getLevel(
                ResourceKey.create(Registries.DIMENSION, loc));
        if (level == null) {
            return;   // dimension not loaded - no ticking units to clear
        }
        long chunkKey = ChunkPos.asLong(chunkX, chunkZ);
        for (Entity e : level.getAllEntities()) {
            if (!(e instanceof PmcUnitEntity unit)
                    || !owner.equals(unit.getOwnerUUID())) {
                continue;
            }
            CompoundTag data = unit.getPersistentData();
            int duty = data.getInt(TAG_DUTY);
            if (duty == 0 || duty == DUTY_POST
                    || !dim.equals(data.getString(TAG_DIM))) {
                continue;   // posts aren't tied to claims
            }
            boolean touches;
            if (duty == DUTY_ROUTE || duty == DUTY_FLY_ROUTE) {
                touches = routeTouchesChunk(data.getLongArray(TAG_ROUTE), chunkKey);
            } else {
                // Region duty (guard/patrol/fly-patrol): any chunk of the merged patch unclaimed frees
                // the unit - its territory just changed shape under it.
                touches = data.getInt(TAG_X) == chunkX && data.getInt(TAG_Z) == chunkZ;
                if (!touches) {
                    for (long c : dutyChunks(unit)) {
                        if (c == chunkKey) {
                            touches = true;
                            break;
                        }
                    }
                }
                if (!touches && duty == DUTY_FLY_PATROL) {
                    touches = routeTouchesChunk(data.getLongArray(TAG_ROUTE), chunkKey);
                }
            }
            if (touches) {
                clear(unit);
            }
        }
    }

    private static boolean routeTouchesChunk(long[] route, long chunkKey) {
        for (long wp : route) {
            BlockPos p = BlockPos.of(wp);
            if (ChunkPos.asLong(p.getX() >> 4, p.getZ() >> 4) == chunkKey) {
                return true;
            }
        }
        return false;
    }

    // ---- Goal ---------------------------------------------------------------

    @Override
    public boolean canUse() {
        CompoundTag data = this.unit.getPersistentData();
        int duty = data.getInt(TAG_DUTY);
        // Fly duties are piloted in midair by TanyaFlightEvents - never walk them on the ground.
        if (duty == 0 || isFlyDuty(duty) || this.unit.level().isClientSide) {
            return false;
        }
        // Pause all routine duties (including Guard Post) while rallying to defend a raid;
        // once the raid ends this goal resumes automatically and walks units back to post.
        if (UnitRaidDefenseGoal.isRaidActiveFor(this.unit)) {
            return false;
        }
        // A posted guard NEVER yields movement, even in combat: it holds
        // Flag.MOVE so MoveToAttackRangeGoal cannot pull it off the post,
        // while the gun goal (LOOK only) still lets it fire. Every other
        // duty pauses the moment a fight starts.
        if (duty != DUTY_POST && this.unit.getTarget() != null) {
            return false;
        }
        // [needs]: an exhausted or sleeping unit goes off-shift - even a
        // posted guard abandons his spot to find a bunk (shift rotation).
        if (UnitNeeds.needsRest(this.unit)) {
            return false;
        }
        String dim = this.unit.level().dimension().location().toString();
        return dim.equals(data.getString(TAG_DIM));
    }

    @Override
    public boolean canContinueToUse() {
        return canUse();
    }

    // An interrupted leg (combat, new order) must re-path on resume instead
    // of being mistaken for an arrival that skips the waypoint.
    @Override
    public void stop() {
        this.routeWalking = false;
        this.repathTicks = 0;
    }

    @Override
    public void tick() {
        CompoundTag data = this.unit.getPersistentData();
        int mode = data.getInt(TAG_DUTY);

        if (mode == DUTY_ROUTE) {
            this.tickRoute(data);
            return;
        }

        if (mode == DUTY_POST) {
            // Guard post: hard 2-block tether - in or out of combat the unit
            // always returns to the block. Release any leftover cover locks
            // from combat and hop in 24-block legs when returning from far away.
            BlockPos post = BlockPos.of(data.getLong(TAG_POST));
            Vec3 centre = Vec3.atCenterOf(post.above());
            double distSq = this.unit.distanceToSqr(centre);
            if (distSq > 4.0D) {
                if (this.unit.isMovementLockedByManager()) {
                    this.unit.releaseMovementLock();
                }
                if (this.unit.isFlankingActive()) {
                    this.unit.setFlankingActive(false);
                }
                SoldierState st = this.unit.getSoldierState();
                if (st == SoldierState.SEEK_COVER || st == SoldierState.HOLD_COVER) {
                    this.unit.setSoldierState(this.unit.getTarget() != null
                            ? SoldierState.TACTICAL_MOV : SoldierState.IDLE);
                }
                if (--this.repathTicks <= 0 || this.unit.getNavigation().isDone()) {
                    this.repathTicks = 16;
                    moveToTargetWithHops(post, centre, 1.05D);
                }
            } else if (!this.unit.getNavigation().isDone()) {
                this.unit.getNavigation().stop();
                this.repathTicks = 0;
            }
            return;
        }

        // The merged claim patch this duty covers (anchor chunk alone when a
        // unit was assigned before regions existed).
        long[] region = data.getLongArray(TAG_CHUNKS);
        if (region.length == 0) {
            region = new long[]{ChunkPos.asLong(
                    data.getInt(TAG_X), data.getInt(TAG_Z))};
        }

        if (mode == DUTY_GUARD) {
            // GUARD: each unit picks a stable home chunk out of the patch by
            // entity id, so a squad spreads across the territory instead of
            // stacking on one centre. ~2 blocks of slack.
            long home = region[Math.floorMod(this.unit.getId(), region.length)];
            BlockPos base = new ChunkPos(home).getWorldPosition();
            int sy = this.unit.level().getHeight(Heightmap.Types.MOTION_BLOCKING_NO_LEAVES,
                    base.getX() + 8, base.getZ() + 8);
            Vec3 centre = new Vec3(base.getX() + 8.5D, sy, base.getZ() + 8.5D);
            double distSq = this.unit.distanceToSqr(centre);
            if (distSq > 6.25D) {
                if (--this.repathTicks <= 0 || this.unit.getNavigation().isDone()) {
                    this.repathTicks = 20;
                    moveToCoordWithHops(centre.x, centre.y, centre.z, 0.95D);
                }
            }
            return;
        }

        // PATROL: wander the whole patch - random chunk, random point inside
        // it, dwell, repeat.
        if (this.waitTicks > 0) {
            this.waitTicks--;
            return;
        }
        if (!this.unit.getNavigation().isDone()) {
            return;
        }
        var random = this.unit.getRandom();
        long pick = region[random.nextInt(region.length)];
        BlockPos base = new ChunkPos(pick).getWorldPosition();
        double tx = base.getX() + 8.5D + (random.nextDouble() - 0.5D) * 2.0D * PATROL_RADIUS;
        double tz = base.getZ() + 8.5D + (random.nextDouble() - 0.5D) * 2.0D * PATROL_RADIUS;
        int sy = this.unit.level().getHeight(Heightmap.Types.MOTION_BLOCKING_NO_LEAVES,
                Mth.floor(tx), Mth.floor(tz));
        moveToCoordWithHops(tx, sy, tz, 0.85D);
        this.waitTicks = WAIT_MIN + random.nextInt(WAIT_SPAN);
    }

    private void moveToTargetWithHops(BlockPos post, Vec3 centre, double speed) {
        double distSq = this.unit.distanceToSqr(centre);
        if (distSq > 24.0D * 24.0D) {
            moveToCoordWithHops(centre.x, centre.y, centre.z, speed);
            return;
        }
        if (this.unit.getNavigation().moveTo(centre.x, centre.y, centre.z, speed)) {
            return;
        }
        // Fallback if top of post block isn't directly steppable from this side:
        // try post height, then passable adjacent tiles so the guard walks right up to it.
        if (this.unit.getNavigation().moveTo(post.getX() + 0.5D, post.getY(), post.getZ() + 0.5D, speed)) {
            return;
        }
        for (Direction dir : Direction.Plane.HORIZONTAL) {
            BlockPos adj = post.relative(dir);
            if (this.unit.getNavigation().moveTo(adj.getX() + 0.5D, adj.getY(), adj.getZ() + 0.5D, speed)) {
                return;
            }
        }
    }

    private void moveToCoordWithHops(double tx, double ty, double tz, double speed) {
        double dx = tx - this.unit.getX();
        double dz = tz - this.unit.getZ();
        double distH = Math.sqrt(dx * dx + dz * dz);
        if (distH > 26.0D) {
            double wx = this.unit.getX() + (dx / distH) * 24.0D;
            double wz = this.unit.getZ() + (dz / distH) * 24.0D;
            int wy = this.unit.level().getHeight(
                    Heightmap.Types.MOTION_BLOCKING_NO_LEAVES,
                    Mth.floor(wx), Mth.floor(wz));
            this.unit.getNavigation().moveTo(wx, wy, wz, speed);
        } else {
            this.unit.getNavigation().moveTo(tx, ty, tz, speed);
        }
    }

    // ROUTE: walk the current waypoint, dwell 20-60 ticks, advance cyclically.
    // A leg that the navigation gives up on (unreachable node) counts as
    // arrived - a bad waypoint must not stall the loop forever.
    private void tickRoute(CompoundTag data) {
        long[] route = data.getLongArray(TAG_ROUTE);
        if (route.length == 0) {
            data.putInt(TAG_DUTY, 0);
            return;
        }
        if (this.waitTicks > 0) {
            this.waitTicks--;
            return;
        }
        int idx = Math.floorMod(data.getInt(TAG_ROUTE_IDX), route.length);
        BlockPos wp = BlockPos.of(route[idx]);
        double distSq = this.unit.distanceToSqr(Vec3.atCenterOf(wp));

        if (this.routeWalking) {
            if (!this.unit.getNavigation().isDone()) {
                return;
            }
            if (distSq > 26.0D * 26.0D) {
                moveToCoordWithHops(wp.getX() + 0.5D, wp.getY(), wp.getZ() + 0.5D, 0.95D);
                return;
            }
            this.routeWalking = false;
        } else if (distSq > ROUTE_REACH_SQR) {
            moveToCoordWithHops(wp.getX() + 0.5D, wp.getY(), wp.getZ() + 0.5D, 0.95D);
            this.routeWalking = true;
            return;
        }
        this.waitTicks = ROUTE_WAIT_MIN + this.unit.getRandom().nextInt(ROUTE_WAIT_SPAN);
        data.putInt(TAG_ROUTE_IDX, (idx + 1) % route.length);
    }
}
