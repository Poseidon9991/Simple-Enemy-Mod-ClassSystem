package com.poseidon.sem_classsystem.block;

import com.poseidon.sem_classsystem.compat.sbw.SbwCompat;
import com.poseidon.sem_classsystem.registry.SemcsRegistries;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.NonNullList;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.Container;
import net.minecraft.world.ContainerHelper;
import net.minecraft.world.MenuProvider;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.inventory.AbstractContainerMenu;
import net.minecraft.world.inventory.ChestMenu;
import net.minecraft.world.inventory.MenuType;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.AABB;
import net.minecraftforge.common.capabilities.Capability;
import net.minecraftforge.common.capabilities.ForgeCapabilities;
import net.minecraftforge.common.util.LazyOptional;
import net.minecraftforge.energy.EnergyStorage;
import net.minecraftforge.energy.IEnergyStorage;
import net.minecraftforge.items.IItemHandler;
import net.minecraftforge.items.wrapper.InvWrapper;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.util.List;
import java.util.UUID;

// Vehicle Depot BlockEntity:
//   - 18-slot item supply container (ammo, rockets, Iron Ingots / repair items)
//   - 200,000 FE buffer accepting cable/generator power
//   - Every 10 ticks, services stationary SBW ground vehicles parked on top of the pad
public class VehicleDepotBlockEntity extends BlockEntity implements Container, MenuProvider {

    public static final int SLOTS = 18;
    public static final int MAX_ENERGY = 200_000;
    public static final int SERVICE_INTERVAL = 10;

    private NonNullList<ItemStack> items = NonNullList.withSize(SLOTS, ItemStack.EMPTY);
    private final InvWrapper itemWrapper = new InvWrapper(this);
    private LazyOptional<IItemHandler> itemCap = LazyOptional.of(() -> this.itemWrapper);

    private static class DepotEnergyStorage extends EnergyStorage {
        DepotEnergyStorage(int capacity, int maxTransfer) {
            super(capacity, maxTransfer, maxTransfer);
        }

        void setStoredDirect(int amount) {
            this.energy = Math.max(0, Math.min(this.capacity, amount));
        }
    }

    private final DepotEnergyStorage energy = new DepotEnergyStorage(MAX_ENERGY, 4_000) {
        @Override
        public int receiveEnergy(int maxReceive, boolean simulate) {
            int got = super.receiveEnergy(maxReceive, simulate);
            if (got > 0 && !simulate) setChanged();
            return got;
        }

        @Override
        public int extractEnergy(int maxExtract, boolean simulate) {
            int out = super.extractEnergy(maxExtract, simulate);
            if (out > 0 && !simulate) setChanged();
            return out;
        }
    };
    // External cables/batteries can only charge the depot, never drain a locked pad's reserve.
    private final IEnergyStorage externalEnergyView = new IEnergyStorage() {
        @Override
        public int receiveEnergy(int maxReceive, boolean simulate) {
            return energy.receiveEnergy(maxReceive, simulate);
        }

        @Override
        public int extractEnergy(int maxExtract, boolean simulate) {
            return 0;
        }

        @Override
        public int getEnergyStored() {
            return energy.getEnergyStored();
        }

        @Override
        public int getMaxEnergyStored() {
            return energy.getMaxEnergyStored();
        }

        @Override
        public boolean canExtract() {
            return false;
        }

        @Override
        public boolean canReceive() {
            return energy.canReceive();
        }
    };
    private LazyOptional<IEnergyStorage> energyCap = LazyOptional.of(() -> this.externalEnergyView);

    private float repairReserve = 0.0F;
    @Nullable
    private UUID ownerUuid;

    public VehicleDepotBlockEntity(BlockPos pos, BlockState state) {
        super(SemcsRegistries.VEHICLE_DEPOT_BE.get(), pos, state);
    }

    @Nullable
    public UUID ownerUuid() {
        return this.ownerUuid;
    }

    public void setOwnerUuid(@Nullable UUID ownerUuid) {
        this.ownerUuid = ownerUuid;
        setChanged();
    }

    public int energyStored() {
        return this.energy.getEnergyStored();
    }

    public int maxEnergy() {
        return this.energy.getMaxEnergyStored();
    }

    public float repairReserve() {
        return this.repairReserve;
    }

    public void setRepairReserve(float val) {
        this.repairReserve = Float.isFinite(val) ? Math.max(0.0F, val) : 0.0F;
        setChanged();
    }

    public IEnergyStorage energyStorage() {
        return this.energy;
    }

    public IItemHandler itemHandler() {
        return this.itemWrapper;
    }

    public static void serverTick(Level level, BlockPos pos, BlockState state, VehicleDepotBlockEntity depot) {
        if (!(level instanceof ServerLevel sl) || !SbwCompat.isLoaded()) return;
        if ((level.getGameTime() + pos.asLong()) % SERVICE_INTERVAL != 0) return;

        boolean isRunway = state.getBlock() instanceof RunwayBlock;
        boolean isPier = state.getBlock() instanceof NavalPierBlock;
        AABB padBox = isPier
                ? new AABB(pos).inflate(14.0D, 8.0D, 14.0D)
                : (isRunway
                        ? new AABB(pos).inflate(12.0D, 4.5D, 12.0D)
                        : new AABB(pos).inflate(4.5D, 2.5D, 4.5D));
        List<Entity> nearby = sl.getEntities((Entity) null, padBox,
                e -> e.isAlive() && SbwCompat.isVehicle(e)
                        && e.getDeltaMovement().horizontalDistanceSqr() < 0.025D);
        for (Entity veh : nearby) {
            SbwCompat.serviceDepotVehicle(sl, pos, depot, veh);
        }

        // Base defense threat check (every ~100 ticks per pad)
        if (depot.ownerUuid() != null && (level.getGameTime() + pos.asLong()) % 100 == 0) {
            AABB warnBox = new AABB(pos).inflate(20.0D, 8.0D, 20.0D);
            boolean hostileNear = !sl.getEntitiesOfClass(net.minecraft.world.entity.Mob.class, warnBox, m ->
                    m.isAlive() && (m instanceof net.nekoyuni.SimpleEnemyMod.entity.unit.RUunitEntity
                            || m instanceof net.nekoyuni.SimpleEnemyMod.entity.unit.USunitEntity
                            || m instanceof com.poseidon.sem_classsystem.entity.TerroristUnitEntity)).isEmpty();
            if (hostileNear) {
                String kindName = isPier ? "Naval Pier" : (isRunway ? "Runway" : "Vehicle Depot");
                com.poseidon.sem_classsystem.world.AlertFeed.push(
                        sl, depot.ownerUuid(), "pad_threat_" + pos.asLong(), 400L,
                        "[ALERT] Hostile near " + kindName + " [" + pos.getX() + "," + pos.getZ() + "]");
            }
        }
    }

    @Override
    public Component getDisplayName() {
        if (this.getBlockState().getBlock() instanceof RunwayBlock) {
            return Component.translatable("block.sem_classsystem.airfield_runway");
        }
        if (this.getBlockState().getBlock() instanceof NavalPierBlock) {
            return Component.translatable("block.sem_classsystem.naval_pier");
        }
        return Component.translatable("block.sem_classsystem.vehicle_depot");
    }

    @Override
    public AbstractContainerMenu createMenu(int syncId, Inventory inv, Player player) {
        return new ChestMenu(MenuType.GENERIC_9x2, syncId, inv, this, 2);
    }

    @Override
    protected void saveAdditional(CompoundTag tag) {
        super.saveAdditional(tag);
        ContainerHelper.saveAllItems(tag, this.items);
        tag.putInt("Energy", this.energy.getEnergyStored());
        tag.putFloat("RepairReserve", this.repairReserve);
        if (this.ownerUuid != null) {
            tag.putUUID("Owner", this.ownerUuid);
        }
    }

    @Override
    public void load(CompoundTag tag) {
        super.load(tag);
        this.items = NonNullList.withSize(SLOTS, ItemStack.EMPTY);
        ContainerHelper.loadAllItems(tag, this.items);
        if (tag.contains("Energy")) {
            this.energy.setStoredDirect(tag.getInt("Energy"));
        }
        float rr = tag.getFloat("RepairReserve");
        this.repairReserve = Float.isFinite(rr) ? Math.max(0.0F, rr) : 0.0F;
        this.ownerUuid = tag.hasUUID("Owner") ? tag.getUUID("Owner") : null;
    }

    @Override
    public <T> @NotNull LazyOptional<T> getCapability(@NotNull Capability<T> cap, @Nullable Direction side) {
        if (cap == ForgeCapabilities.ITEM_HANDLER) return this.itemCap.cast();
        if (cap == ForgeCapabilities.ENERGY) return this.energyCap.cast();
        return super.getCapability(cap, side);
    }

    @Override
    public void invalidateCaps() {
        super.invalidateCaps();
        this.itemCap.invalidate();
        this.energyCap.invalidate();
    }

    @Override
    public void reviveCaps() {
        super.reviveCaps();
        this.itemCap = LazyOptional.of(() -> this.itemWrapper);
        this.energyCap = LazyOptional.of(() -> this.externalEnergyView);
    }

    @Override
    public int getContainerSize() {
        return SLOTS;
    }

    @Override
    public boolean isEmpty() {
        for (ItemStack s : this.items) {
            if (!s.isEmpty()) return false;
        }
        return true;
    }

    @Override
    public ItemStack getItem(int slot) {
        return this.items.get(slot);
    }

    @Override
    public ItemStack removeItem(int slot, int amount) {
        ItemStack res = ContainerHelper.removeItem(this.items, slot, amount);
        if (!res.isEmpty()) setChanged();
        return res;
    }

    @Override
    public ItemStack removeItemNoUpdate(int slot) {
        return ContainerHelper.takeItem(this.items, slot);
    }

    @Override
    public void setItem(int slot, ItemStack stack) {
        this.items.set(slot, stack);
        if (stack.getCount() > getMaxStackSize()) stack.setCount(getMaxStackSize());
        setChanged();
    }

    @Override
    public boolean stillValid(Player player) {
        if (!Container.stillValidBlockEntity(this, player)) {
            return false;
        }
        if (this.level instanceof ServerLevel sl) {
            UUID owner = this.ownerUuid != null ? this.ownerUuid : com.poseidon.sem_classsystem.world.DepotSavedData.get(sl).ownerOf(sl, this.worldPosition);
            return com.poseidon.sem_classsystem.world.DepotSavedData.canAccess(sl, player.getUUID(), owner);
        }
        return true;
    }

    @Override
    public void clearContent() {
        this.items.clear();
        setChanged();
    }
}
