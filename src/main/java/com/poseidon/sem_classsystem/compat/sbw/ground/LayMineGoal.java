package com.poseidon.sem_classsystem.compat.sbw.ground;

import com.atsuishio.superbwarfare.entity.projectile.Blu43Entity;
import com.atsuishio.superbwarfare.entity.projectile.ClaymoreEntity;
import com.atsuishio.superbwarfare.entity.projectile.Ptkm1rEntity;
import com.atsuishio.superbwarfare.entity.projectile.Tm62Entity;
import com.atsuishio.superbwarfare.item.projectile.Blu43MineItem;
import com.atsuishio.superbwarfare.item.projectile.ClaymoreMineItem;
import com.atsuishio.superbwarfare.item.projectile.Ptkm1rItem;
import com.atsuishio.superbwarfare.item.projectile.Tm62Item;
import com.poseidon.sem_classsystem.compat.sbw.MinefieldTracker;
import com.poseidon.sem_classsystem.compat.sbw.UnitCrewAdapter;
import com.poseidon.sem_classsystem.entity.UnitDownedSupport;
import com.poseidon.sem_classsystem.faction.UnitClass;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.sounds.SoundSource;
import net.minecraft.util.Mth;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.ai.goal.Goal;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import net.minecraftforge.common.capabilities.ForgeCapabilities;
import net.minecraftforge.items.IItemHandler;
import net.minecraftforge.items.IItemHandlerModifiable;
import net.nekoyuni.SimpleEnemyMod.entity.ai.orders.OrderType;
import net.nekoyuni.SimpleEnemyMod.entity.unit.PmcUnitEntity;

import javax.annotation.Nullable;
import java.util.EnumSet;
import java.util.List;
import java.util.UUID;

// Ordered sapper goal: infantry walks to a designated zone and lays a staggered belt
// of SBW mines (TM-62, PTKM-1R, Claymore, BLU-43) pulled from unit inventory or a
// nearby Supply Crate / chest, registering each mine in MinefieldTracker so allied
// armor routes safely around friendly minefields.
public class LayMineGoal extends Goal {

    private static final String TAG_CENTER = "semcs_mine_center";
    private static final String TAG_YAW = "semcs_mine_yaw";
    private static final String TAG_IDX = "semcs_mine_idx";
    private static final String TAG_COUNT = "semcs_mine_count";
    private static final String TAG_EXPIRE = "semcs_mine_expire";

    private static final double BELT_SPACING = 3.4D;
    private static final double PLANT_REACH_SQ = 2.6D * 2.6D;
    private static final int PLANT_ANIM_TICKS = 14;
    private static final int CRATE_SEARCH_RADIUS = 8;
    private static final long ORDER_TIMEOUT_TICKS = 1800L;

    public enum MineKind {
        TM62(true),
        PTKM1R(true),
        CLAYMORE(false),
        BLU43(false);

        final boolean antiTank;

        MineKind(boolean antiTank) {
            this.antiTank = antiTank;
        }
    }

    private final Mob mob;
    @Nullable
    private BlockPos currentSlotPos;
    private int plantTicks = 0;
    private int repathTicks = 0;
    private int stuckTicks = 0;
    private double lastX;
    private double lastZ;

    public LayMineGoal(Mob mob) {
        this.mob = mob;
        this.setFlags(EnumSet.of(Flag.MOVE, Flag.LOOK));
    }

    public static boolean orderLayMinefield(Mob mob, BlockPos center, int beltCount, int squadRowOffset) {
        if (mob == null || center == null || !mob.isAlive() || mob.isPassenger()) {
            return false;
        }
        if (countAvailableMines(mob, center) <= 0) {
            return false;
        }
        int count = Mth.clamp(beltCount, 1, 5);
        pullMinesIntoInventory(mob, count);
        double dx = center.getX() + 0.5D - mob.getX();
        double dz = center.getZ() + 0.5D - mob.getZ();
        float approachYaw = (dx * dx + dz * dz) > 0.25D
                ? (float) (Math.toDegrees(Math.atan2(dz, dx)) - 90.0D)
                : mob.getYRot();

        // Stagger multiple selected sappers into parallel rows so they don't collide
        BlockPos shiftedCenter = center;
        if (squadRowOffset != 0) {
            double rad = Math.toRadians(approachYaw);
            int ox = (int) Math.round(-Math.sin(rad) * squadRowOffset * 3.5D);
            int oz = (int) Math.round(Math.cos(rad) * squadRowOffset * 3.5D);
            shiftedCenter = center.offset(ox, 0, oz);
        }

        CompoundTag data = mob.getPersistentData();
        data.putLong(TAG_CENTER, shiftedCenter.asLong());
        data.putFloat(TAG_YAW, approachYaw);
        data.putInt(TAG_IDX, 0);
        data.putInt(TAG_COUNT, count);
        data.putLong(TAG_EXPIRE, mob.level().getGameTime() + ORDER_TIMEOUT_TICKS);

        if (mob instanceof PmcUnitEntity pmc && pmc.getOrder() == OrderType.HOLD_POSITION) {
            pmc.setOrder(OrderType.FREE_FIRE);
        }
        return true;
    }

    public static void clearMineOrder(@Nullable Mob mob) {
        if (mob == null) return;
        CompoundTag data = mob.getPersistentData();
        data.remove(TAG_CENTER);
        data.remove(TAG_YAW);
        data.remove(TAG_IDX);
        data.remove(TAG_COUNT);
        data.remove(TAG_EXPIRE);
    }

    public static boolean hasMineOrder(@Nullable Mob mob) {
        if (mob == null) return false;
        CompoundTag data = mob.getPersistentData();
        return data.contains(TAG_CENTER) && data.getLong(TAG_EXPIRE) > mob.level().getGameTime();
    }

    @Nullable
    public static MineKind classifyItem(@Nullable ItemStack stack) {
        if (stack == null || stack.isEmpty()) return null;
        Item item = stack.getItem();
        if (item instanceof Tm62Item) return MineKind.TM62;
        if (item instanceof Ptkm1rItem) return MineKind.PTKM1R;
        if (item instanceof ClaymoreMineItem) return MineKind.CLAYMORE;
        if (item instanceof Blu43MineItem) return MineKind.BLU43;
        return null;
    }

    public static int countAvailableMines(Mob mob, @Nullable BlockPos targetCenter) {
        int total = countInventoryMines(mob);
        if (total > 0) return total;
        total += countNearbyContainerMines(mob, mob.blockPosition());
        if (total > 0 || targetCenter == null) return total;
        return countNearbyContainerMines(mob, targetCenter);
    }

    @Override
    public boolean canUse() {
        if (!mob.isAlive() || mob.isPassenger() || UnitDownedSupport.isDowned(mob)) {
            return false;
        }
        CompoundTag data = mob.getPersistentData();
        if (!data.contains(TAG_CENTER)) return false;
        if (mob.level().getGameTime() > data.getLong(TAG_EXPIRE)) {
            clearMineOrder(mob);
            return false;
        }
        int idx = data.getInt(TAG_IDX);
        int count = data.getInt(TAG_COUNT);
        if (idx >= count) {
            clearMineOrder(mob);
            return false;
        }
        if (countAvailableMines(mob, BlockPos.of(data.getLong(TAG_CENTER))) <= 0) {
            clearMineOrder(mob);
            return false;
        }
        return true;
    }

    @Override
    public boolean canContinueToUse() {
        return canUse();
    }

    @Override
    public void start() {
        this.plantTicks = 0;
        this.repathTicks = 0;
        this.stuckTicks = 0;
        this.lastX = mob.getX();
        this.lastZ = mob.getZ();
        this.currentSlotPos = computeCurrentBeltSpot();
    }

    @Override
    public void stop() {
        mob.setShiftKeyDown(false);
        mob.getNavigation().stop();
        this.currentSlotPos = null;
        this.plantTicks = 0;
    }

    @Override
    public void tick() {
        if (!(mob.level() instanceof ServerLevel level)) return;
        if (this.currentSlotPos == null) {
            this.currentSlotPos = computeCurrentBeltSpot();
            if (this.currentSlotPos == null) {
                advanceBeltSlot();
                return;
            }
        }

        double tx = this.currentSlotPos.getX() + 0.5D;
        double ty = this.currentSlotPos.getY();
        double tz = this.currentSlotPos.getZ() + 0.5D;
        double distSq = mob.distanceToSqr(tx, ty, tz);

        if (distSq > PLANT_REACH_SQ) {
            this.plantTicks = 0;
            mob.setShiftKeyDown(false);
            if (--this.repathTicks <= 0 || mob.getNavigation().isDone()) {
                this.repathTicks = 12;
                mob.getNavigation().moveTo(tx, ty, tz, 1.18D);
            }
            double movedSq = (mob.getX() - this.lastX) * (mob.getX() - this.lastX)
                    + (mob.getZ() - this.lastZ) * (mob.getZ() - this.lastZ);
            if (movedSq < 0.04D) {
                if (++this.stuckTicks >= 60) {
                    this.stuckTicks = 0;
                    advanceBeltSlot();
                }
            } else {
                this.stuckTicks = 0;
                this.lastX = mob.getX();
                this.lastZ = mob.getZ();
            }
            return;
        }

        // At mine belt spot: crouch, arm, and deploy mine
        mob.getNavigation().stop();
        mob.getLookControl().setLookAt(tx, ty, tz, 30.0F, 30.0F);
        mob.setShiftKeyDown(true);
        this.plantTicks++;

        if (this.plantTicks == 4) {
            mob.swing(InteractionHand.MAIN_HAND);
        }
        if (this.plantTicks < PLANT_ANIM_TICKS) {
            return;
        }

        this.plantTicks = 0;
        mob.setShiftKeyDown(false);
        if (!hasExistingMineNear(level, this.currentSlotPos)) {
            MineKind kind = consumeOneMine(mob);
            if (kind == null) {
                clearMineOrder(mob);
                return;
            }
            spawnMine(level, this.currentSlotPos, kind, mob.getPersistentData().getFloat(TAG_YAW));
        }
        advanceBeltSlot();
    }

    private void advanceBeltSlot() {
        CompoundTag data = mob.getPersistentData();
        int next = data.getInt(TAG_IDX) + 1;
        int count = data.getInt(TAG_COUNT);
        if (next >= count) {
            clearMineOrder(mob);
            this.currentSlotPos = null;
        } else {
            data.putInt(TAG_IDX, next);
            this.currentSlotPos = computeCurrentBeltSpot();
            this.repathTicks = 0;
            this.stuckTicks = 0;
        }
    }

    @Nullable
    private BlockPos computeCurrentBeltSpot() {
        CompoundTag data = mob.getPersistentData();
        BlockPos center = BlockPos.of(data.getLong(TAG_CENTER));
        int idx = data.getInt(TAG_IDX);
        int count = Math.max(1, data.getInt(TAG_COUNT));
        float yaw = data.getFloat(TAG_YAW);

        // Spread laterally across the approach line: -2, -1, 0, +1, +2
        double lateral = (idx - (count - 1) * 0.5D) * BELT_SPACING;
        double jitter = ((idx % 2 == 0) ? 0.65D : -0.65D);
        double rad = Math.toRadians(yaw);
        double rightX = Math.cos(rad);
        double rightZ = Math.sin(rad);
        double fwdX = -Math.sin(rad);
        double fwdZ = Math.cos(rad);

        int bx = Mth.floor(center.getX() + 0.5D + rightX * lateral + fwdX * jitter);
        int bz = Mth.floor(center.getZ() + 0.5D + rightZ * lateral + fwdZ * jitter);
        return findSafeGroundSpot(bx, center.getY(), bz);
    }

    @Nullable
    private BlockPos findSafeGroundSpot(int x, int hintY, int z) {
        BlockPos.MutableBlockPos m = new BlockPos.MutableBlockPos(x, hintY, z);
        if (!mob.level().hasChunkAt(m)) return null;
        for (int dy = 6; dy >= -6; dy--) {
            int y = hintY + dy;
            m.set(x, y - 1, z);
            var below = mob.level().getBlockState(m);
            if (!below.entityCanStandOnFace(mob.level(), m, mob, Direction.UP)
                    || !below.getFluidState().isEmpty()) {
                continue;
            }
            m.set(x, y, z);
            var at = mob.level().getBlockState(m);
            if (at.getFluidState().isEmpty() && at.getCollisionShape(mob.level(), m).isEmpty()) {
                return m.immutable();
            }
        }
        return null;
    }

    private boolean hasExistingMineNear(ServerLevel level, BlockPos pos) {
        AABB box = new AABB(pos).inflate(2.0D, 1.5D, 2.0D);
        List<Entity> existing = level.getEntitiesOfClass(Entity.class, box, MinefieldTracker::isSbwMine);
        return !existing.isEmpty();
    }

    private void spawnMine(ServerLevel level, BlockPos pos, MineKind kind, float approachYaw) {
        UUID ownerUuid = UnitCrewAdapter.getOwnerUuid(mob);
        LivingEntity ownerEntity = mob;
        if (ownerUuid != null) {
            Player ownerPlayer = level.getPlayerByUUID(ownerUuid);
            if (ownerPlayer != null) {
                ownerEntity = ownerPlayer;
            }
        }
        UUID effectiveOwner = ownerUuid != null ? ownerUuid : mob.getUUID();
        double px = pos.getX() + 0.5D;
        double py = pos.getY() + 0.06D;
        double pz = pos.getZ() + 0.5D;
        float randYaw = (mob.getRandom().nextFloat() * 360.0F) - 180.0F;

        Entity mine;
        switch (kind) {
            case TM62 -> {
                // fuse=false = pressure-armed anti-tank mine (fuse=true is a 5s timed bomb)
                Tm62Entity tm = new Tm62Entity(ownerEntity, level, false);
                tm.setOwnerUUID(effectiveOwner);
                tm.moveTo(px, py, pz, randYaw, 0.0F);
                tm.setDeltaMovement(Vec3.ZERO);
                mine = tm;
            }
            case PTKM1R -> {
                Ptkm1rEntity ptkm = new Ptkm1rEntity(ownerEntity, level);
                ptkm.setOwnerUUID(effectiveOwner);
                ptkm.moveTo(px, py, pz, approachYaw, 0.0F);
                ptkm.setDeltaMovement(Vec3.ZERO);
                mine = ptkm;
            }
            case CLAYMORE -> {
                ClaymoreEntity cl = new ClaymoreEntity(ownerEntity, level);
                cl.setOwnerUUID(effectiveOwner);
                // Face Claymore outward along approach direction (away from friendly line)
                cl.moveTo(px, py, pz, approachYaw, 0.0F);
                cl.setYHeadRot(approachYaw);
                cl.setDeltaMovement(Vec3.ZERO);
                mine = cl;
            }
            default -> {
                Blu43Entity blu = new Blu43Entity(ownerEntity, level);
                blu.setOwnerUUID(effectiveOwner);
                blu.moveTo(px, py, pz, randYaw, 0.0F);
                blu.setDeltaMovement(Vec3.ZERO);
                mine = blu;
            }
        }

        level.addFreshEntity(mine);
        MinefieldTracker.registerMine(level, mine, effectiveOwner, UnitClass.of(mob), kind.antiTank);
        level.playSound(null, pos, SoundEvents.STONE_PLACE, SoundSource.BLOCKS, 0.85F, 0.9F);
    }

    @Nullable
    private static MineKind consumeOneMine(Mob mob) {
        // 1. Unit backpack / storage slots first
        var cap = mob.getCapability(ForgeCapabilities.ITEM_HANDLER).resolve();
        if (cap.isPresent() && cap.get() instanceof IItemHandlerModifiable mod) {
            for (int slot = 6; slot < mod.getSlots(); slot++) {
                ItemStack s = mod.getStackInSlot(slot);
                MineKind k = classifyItem(s);
                if (k != null) {
                    s.shrink(1);
                    mod.setStackInSlot(slot, s.isEmpty() ? ItemStack.EMPTY : s);
                    return k;
                }
            }
            for (int slot = 0; slot < Math.min(6, mod.getSlots()); slot++) {
                ItemStack s = mod.getStackInSlot(slot);
                MineKind k = classifyItem(s);
                if (k != null) {
                    s.shrink(1);
                    mod.setStackInSlot(slot, s.isEmpty() ? ItemStack.EMPTY : s);
                    return k;
                }
            }
        }
        // 2. Offhand
        ItemStack off = mob.getItemBySlot(EquipmentSlot.OFFHAND);
        MineKind offKind = classifyItem(off);
        if (offKind != null) {
            off.shrink(1);
            mob.setItemSlot(EquipmentSlot.OFFHAND, off.isEmpty() ? ItemStack.EMPTY : off);
            return offKind;
        }
        // 3. Nearby Supply Crate / Chest / Barrel within CRATE_SEARCH_RADIUS
        return consumeFromNearbyContainer(mob, mob.blockPosition());
    }

    private static int countInventoryMines(Mob mob) {
        int count = 0;
        var cap = mob.getCapability(ForgeCapabilities.ITEM_HANDLER).resolve();
        if (cap.isPresent()) {
            IItemHandler h = cap.get();
            for (int i = 0; i < h.getSlots(); i++) {
                ItemStack s = h.getStackInSlot(i);
                if (classifyItem(s) != null) {
                    count += s.getCount();
                }
            }
        }
        ItemStack off = mob.getItemBySlot(EquipmentSlot.OFFHAND);
        if (classifyItem(off) != null) {
            count += off.getCount();
        }
        return count;
    }

    private static boolean canAccessMineContainer(Mob mob, BlockPos pos, BlockEntity be) {
        if (!(mob.level() instanceof net.minecraft.server.level.ServerLevel sl)) return true;
        java.util.UUID mobOwner = UnitCrewAdapter.getOwnerUuid(mob);
        if (be instanceof com.poseidon.sem_classsystem.block.VehicleDepotBlockEntity depot) {
            java.util.UUID depotOwner = depot.ownerUuid();
            if (depotOwner != null && !com.poseidon.sem_classsystem.world.DepotSavedData.canAccess(sl, mobOwner, depotOwner)) {
                return false;
            }
        }
        java.util.UUID chunkOwner = com.poseidon.sem_classsystem.world.PlayerChunkClaims
                .get(sl.getServer().overworld())
                .ownerOf(sl.dimension().location().toString(), pos);
        if (chunkOwner != null && !com.poseidon.sem_classsystem.world.DepotSavedData.canAccess(sl, mobOwner, chunkOwner)) {
            return false;
        }
        return true;
    }

    // Pull needed mines from nearby allied crate into sapper inventory before marching to a distant belt.
    private static void pullMinesIntoInventory(Mob mob, int wantCount) {
        int have = countInventoryMines(mob);
        if (have >= wantCount) return;
        var invCap = mob.getCapability(ForgeCapabilities.ITEM_HANDLER).resolve();
        if (invCap.isEmpty()) return;
        IItemHandler dst = invCap.get();
        int need = wantCount - have;
        BlockPos center = mob.blockPosition();
        BlockPos.MutableBlockPos m = new BlockPos.MutableBlockPos();
        for (int dx = -CRATE_SEARCH_RADIUS; dx <= CRATE_SEARCH_RADIUS && need > 0; dx++) {
            for (int dz = -CRATE_SEARCH_RADIUS; dz <= CRATE_SEARCH_RADIUS && need > 0; dz++) {
                for (int dy = -2; dy <= 2 && need > 0; dy++) {
                    m.set(center.getX() + dx, center.getY() + dy, center.getZ() + dz);
                    if (!mob.level().hasChunkAt(m)) continue;
                    BlockEntity be = mob.level().getBlockEntity(m);
                    if (be == null || !canAccessMineContainer(mob, m, be)) continue;
                    var cap = be.getCapability(ForgeCapabilities.ITEM_HANDLER).resolve();
                    if (cap.isEmpty()) continue;
                    IItemHandler src = cap.get();
                    for (int i = 0; i < src.getSlots() && need > 0; i++) {
                        ItemStack s = src.getStackInSlot(i);
                        if (classifyItem(s) == null) continue;
                        int take = Math.min(need, s.getCount());
                        ItemStack sim = src.extractItem(i, take, true);
                        ItemStack rem = net.minecraftforge.items.ItemHandlerHelper.insertItemStacked(dst, sim.copy(), true);
                        int fit = sim.getCount() - rem.getCount();
                        if (fit > 0) {
                            ItemStack pulled = src.extractItem(i, fit, false);
                            ItemStack left = net.minecraftforge.items.ItemHandlerHelper.insertItemStacked(dst, pulled, false);
                            if (!left.isEmpty()) {
                                net.minecraftforge.items.ItemHandlerHelper.insertItemStacked(src, left, false);
                            }
                            need -= (pulled.getCount() - left.getCount());
                        }
                    }
                }
            }
        }
    }

    private static int countNearbyContainerMines(Mob mob, BlockPos center) {
        int count = 0;
        BlockPos.MutableBlockPos m = new BlockPos.MutableBlockPos();
        for (int dx = -CRATE_SEARCH_RADIUS; dx <= CRATE_SEARCH_RADIUS; dx++) {
            for (int dz = -CRATE_SEARCH_RADIUS; dz <= CRATE_SEARCH_RADIUS; dz++) {
                for (int dy = -2; dy <= 2; dy++) {
                    m.set(center.getX() + dx, center.getY() + dy, center.getZ() + dz);
                    if (!mob.level().hasChunkAt(m)) continue;
                    BlockEntity be = mob.level().getBlockEntity(m);
                    if (be == null || !canAccessMineContainer(mob, m, be)) continue;
                    var cap = be.getCapability(ForgeCapabilities.ITEM_HANDLER).resolve();
                    if (cap.isEmpty()) continue;
                    IItemHandler h = cap.get();
                    for (int i = 0; i < h.getSlots(); i++) {
                        ItemStack s = h.getStackInSlot(i);
                        if (classifyItem(s) != null) {
                            count += s.getCount();
                            if (count >= 5) return count;
                        }
                    }
                }
            }
        }
        return count;
    }

    @Nullable
    private static MineKind consumeFromNearbyContainer(Mob mob, BlockPos center) {
        BlockPos.MutableBlockPos m = new BlockPos.MutableBlockPos();
        for (int dx = -CRATE_SEARCH_RADIUS; dx <= CRATE_SEARCH_RADIUS; dx++) {
            for (int dz = -CRATE_SEARCH_RADIUS; dz <= CRATE_SEARCH_RADIUS; dz++) {
                for (int dy = -2; dy <= 2; dy++) {
                    m.set(center.getX() + dx, center.getY() + dy, center.getZ() + dz);
                    if (!mob.level().hasChunkAt(m)) continue;
                    BlockEntity be = mob.level().getBlockEntity(m);
                    if (be == null || !canAccessMineContainer(mob, m, be)) continue;
                    var cap = be.getCapability(ForgeCapabilities.ITEM_HANDLER).resolve();
                    if (cap.isEmpty()) continue;
                    IItemHandler h = cap.get();
                    for (int i = 0; i < h.getSlots(); i++) {
                        ItemStack s = h.getStackInSlot(i);
                        MineKind k = classifyItem(s);
                        if (k != null && !h.extractItem(i, 1, false).isEmpty()) {
                            return k;
                        }
                    }
                }
            }
        }
        return null;
    }
}
