package com.poseidon.sem_classsystem.compat.sbw;

import com.atsuishio.superbwarfare.entity.vehicle.SodayoPickUpRocketEntity;
import com.atsuishio.superbwarfare.entity.vehicle.Type63Entity;
import com.atsuishio.superbwarfare.entity.vehicle.base.VehicleEntity;
import com.atsuishio.superbwarfare.init.ModSounds;
import com.atsuishio.superbwarfare.item.projectile.MediumRocketItem;
import com.poseidon.sem_classsystem.block.VehicleDepotBlockEntity;
import com.poseidon.sem_classsystem.config.ClassSystemConfig;
import com.poseidon.sem_classsystem.map.DepotPadMarker;
import com.poseidon.sem_classsystem.needs.UnitNeeds;
import com.poseidon.sem_classsystem.world.DepotSavedData;
import net.minecraft.core.BlockPos;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.sounds.SoundSource;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.phys.AABB;
import net.minecraftforge.common.capabilities.ForgeCapabilities;
import net.minecraftforge.energy.IEnergyStorage;
import net.minecraftforge.items.IItemHandler;
import net.minecraftforge.items.ItemHandlerHelper;
import net.minecraftforge.registries.ForgeRegistries;
import net.nekoyuni.SimpleEnemyMod.entity.unit.PmcUnitEntity;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

// Handles Vehicle Depot servicing (FE charging, hull/subsystem repair, ammo/rocket resupply,
// crew rest & rations) and Depot/Runway/Pier map pad marker collection.
final class SbwDepotService {

    private SbwDepotService() {}

    static void serviceDepotVehicle(ServerLevel level, BlockPos pos,
                                    VehicleDepotBlockEntity depot, Entity entity) {
        if (!(entity instanceof VehicleEntity v) || !v.isAlive() || v.isWreck()) return;

        UUID depotOwner = depot.ownerUuid() != null
                ? depot.ownerUuid()
                : DepotSavedData.get(level).ownerOf(level, pos);
        if (depotOwner != null && !DepotSavedData.PUBLIC_OWNER.equals(depotOwner)) {
            if (v.getPassengers().isEmpty()) {
                String lastDriver = v.getLastDriverUUID();
                if (lastDriver != null && !lastDriver.isEmpty()) {
                    try {
                        UUID lastId = UUID.fromString(lastDriver);
                        if (!DepotSavedData.canAccess(level, lastId, depotOwner)) {
                            return;
                        }
                    } catch (IllegalArgumentException ignored) {
                    }
                }
            } else {
                for (Entity p : v.getPassengers()) {
                    if (p instanceof Player pl && !DepotSavedData.canAccess(level, pl.getUUID(), depotOwner)) {
                        return;
                    }
                    if (p instanceof Mob m) {
                        if (UnitCrewAdapter.isHostileFaction(m)) return;
                        UUID mobOwner = UnitCrewAdapter.getOwnerUuid(m);
                        if (mobOwner != null && !DepotSavedData.canAccess(level, mobOwner, depotOwner)) {
                            return;
                        }
                    }
                }
            }
        }

        // Collect pad + 2-block adjacent container handlers ONCE per service tick (avoids 3-7x 50-block scans)
        List<IItemHandler> depotSources = collectDepotSupplyHandlers(level, pos, depot);

        // 1. Real FE Power transfer
        if (v.hasEnergyStorage() && depot.energyStored() > 0) {
            IEnergyStorage vehEnergy = v.getEnergyStorage();
            if (vehEnergy != null && vehEnergy.canReceive()
                    && vehEnergy.getEnergyStored() < vehEnergy.getMaxEnergyStored()) {
                int maxPush = Math.min(2_000, depot.energyStored());
                int accepted = vehEnergy.receiveEnergy(maxPush, false);
                if (accepted > 0) {
                    depot.energyStorage().extractEnergy(accepted, false);
                }
            }
        }

        // 2. Real hull & subsystem repairs (consumes Iron Ingots / repair items from pad/adjacent chests)
        boolean needsRepair = v.getHealth() < v.getMaxHealth()
                || v.getTurretHealth() < v.getTurretMaxHealth()
                || v.getLeftWheelHealth() < v.getWheelMaxHealth()
                || v.getRightWheelHealth() < v.getWheelMaxHealth()
                || v.getMainEngineHealth() < v.getEngineMaxHealth()
                || v.getSubEngineHealth() < v.getEngineMaxHealth();
        if (needsRepair) {
            if (depot.repairReserve() < 1.0F && consumeRepairItem(depotSources)) {
                depot.setRepairReserve(depot.repairReserve() + 25.0F);
            }
            if (depot.repairReserve() >= 1.0F) {
                float step = Math.min(4.0F, depot.repairReserve());
                float used = 0.0F;
                if (v.getHealth() < v.getMaxHealth()) {
                    float before = v.getHealth();
                    v.heal(step);
                    used = Math.max(used, Math.max(0.5F, v.getHealth() - before));
                }
                if (v.getTurretHealth() < v.getTurretMaxHealth()) {
                    v.setTurretHealth(Math.min(v.getTurretMaxHealth(), v.getTurretHealth() + step));
                    used = Math.max(used, 1.0F);
                }
                if (v.getLeftWheelHealth() < v.getWheelMaxHealth()) {
                    v.setLeftWheelHealth(Math.min(v.getWheelMaxHealth(), v.getLeftWheelHealth() + step));
                    used = Math.max(used, 1.0F);
                }
                if (v.getRightWheelHealth() < v.getWheelMaxHealth()) {
                    v.setRightWheelHealth(Math.min(v.getWheelMaxHealth(), v.getRightWheelHealth() + step));
                    used = Math.max(used, 1.0F);
                }
                if (v.getMainEngineHealth() < v.getEngineMaxHealth()) {
                    v.setMainEngineHealth(Math.min(v.getEngineMaxHealth(), v.getMainEngineHealth() + step));
                    used = Math.max(used, 1.0F);
                }
                if (v.getSubEngineHealth() < v.getEngineMaxHealth()) {
                    v.setSubEngineHealth(Math.min(v.getEngineMaxHealth(), v.getSubEngineHealth() + step));
                    used = Math.max(used, 1.0F);
                }
                depot.setRepairReserve(depot.repairReserve() - Math.max(1.0F, used));
            }
        }

        // 3. Real ammo resupply from pad + 2-block adjacent chests into vehicle ITEM_HANDLER (or FCP hold / Tom-6 melon)
        if (VehicleWeapons.isTom6(v)) {
            if (!VehicleWeapons.tom6HasMelon(v)) {
                for (IItemHandler src : depotSources) {
                    if (consumeMelonBlockFrom(src)) {
                        VehicleWeapons.tryReloadTom6Melon(v);
                        break;
                    }
                }
            }
        } else if (v instanceof SodayoPickUpRocketEntity || v instanceof Type63Entity) {
            loadRocketBarrelsFromDepot(level, depotSources, v);
        } else {
            IItemHandler vehInv = v.getCapability(ForgeCapabilities.ITEM_HANDLER).resolve().orElse(null);
            if (vehInv == null && FcpCompat.hasHold(v)) {
                var hold = FcpCompat.getHold(v);
                if (hold != null) {
                    vehInv = new net.minecraftforge.items.wrapper.InvWrapper(hold);
                }
            }
            if (vehInv != null) {
                for (IItemHandler src : depotSources) {
                    if (transferSupplyBatch(src, vehInv)) {
                        break;
                    }
                }
            }
        }

        // 4. Vehicle Depot crew rest & rations for mounted owned units
        serviceDepotCrew(depotSources, v);
    }

    static List<DepotPadMarker> collectDepotPadMarkers(ServerLevel level, ServerPlayer viewer) {
        UUID viewerId = viewer.getUUID();
        List<DepotSavedData.PadInfo> entries = DepotSavedData.get(level).allAccessibleEntries(level, viewerId);
        List<DepotPadMarker> out = new ArrayList<>(entries.size());
        for (DepotSavedData.PadInfo info : entries) {
            BlockPos pos = info.pos();
            int fuelPct = -1;
            boolean occupied = false;
            if (level.isLoaded(pos)) {
                BlockEntity be = level.getBlockEntity(pos);
                if (be instanceof VehicleDepotBlockEntity depot && depot.maxEnergy() > 0) {
                    fuelPct = Mth.clamp(
                            (int) Math.round(100.0D * depot.energyStored() / depot.maxEnergy()), 0, 100);
                }
                double rad = info.kind() == DepotSavedData.KIND_PIER ? 12.0D
                        : (info.kind() == DepotSavedData.KIND_RUNWAY ? 7.5D : 2.6D);
                occupied = !level.getEntitiesOfClass(VehicleEntity.class,
                        new AABB(pos).inflate(rad, 4.0D, rad),
                        v -> v.isAlive() && !v.isWreck()).isEmpty();
            }
            boolean own = viewerId.equals(info.owner()) || DepotSavedData.PUBLIC_OWNER.equals(info.owner());
            out.add(new DepotPadMarker(pos, info.kind(), occupied, fuelPct, own));
        }
        return out;
    }

    private static List<IItemHandler> collectDepotSupplyHandlers(ServerLevel level, BlockPos pos,
                                                                 VehicleDepotBlockEntity depot) {
        List<IItemHandler> out = new ArrayList<>();
        out.add(depot.itemHandler());
        for (BlockPos p : BlockPos.betweenClosed(pos.offset(-2, 0, -2), pos.offset(2, 1, 2))) {
            if (p.equals(pos)) continue;
            BlockEntity be = level.getBlockEntity(p);
            if (be == null || be instanceof VehicleDepotBlockEntity) continue;
            IItemHandler adj = be.getCapability(ForgeCapabilities.ITEM_HANDLER).resolve().orElse(null);
            if (adj != null) {
                out.add(adj);
            }
        }
        return out;
    }

    private static void serviceDepotCrew(List<IItemHandler> depotSources, VehicleEntity v) {
        if (!ClassSystemConfig.needsEnabled()) return;
        for (Entity p : v.getPassengers()) {
            if (!(p instanceof PmcUnitEntity pmc) || !UnitNeeds.appliesTo(pmc)) {
                continue;
            }
            UnitNeeds.serviceCrewOnDepot(pmc, VehicleDepotBlockEntity.SERVICE_INTERVAL);
            if (UnitNeeds.hunger(pmc) <= 14
                    && (pmc.getTarget() == null || !pmc.getTarget().isAlive())) {
                ItemStack ration = takeDepotFood(depotSources, pmc);
                if (!ration.isEmpty()) {
                    UnitNeeds.feed(pmc, ration);
                }
            }
        }
    }

    private static ItemStack takeDepotFood(List<IItemHandler> depotSources, PmcUnitEntity unit) {
        for (IItemHandler src : depotSources) {
            ItemStack found = extractSafeFoodFromHandler(src, unit);
            if (!found.isEmpty()) return found;
        }
        var selfCap = unit.getCapability(ForgeCapabilities.ITEM_HANDLER).resolve();
        if (selfCap.isPresent()) {
            IItemHandler selfInv = selfCap.get();
            for (int i = 0; i < selfInv.getSlots(); i++) {
                if (selfInv.getSlots() >= 18 && (i == 0 || (i >= 2 && i <= 5))) continue;
                ItemStack s = selfInv.getStackInSlot(i);
                if (UnitNeeds.isSafeFood(s, unit)) {
                    ItemStack taken = selfInv.extractItem(i, 1, false);
                    if (!taken.isEmpty()) return taken;
                }
            }
        }
        return ItemStack.EMPTY;
    }

    private static ItemStack extractSafeFoodFromHandler(IItemHandler handler, PmcUnitEntity unit) {
        int bestSlot = -1;
        int bestScore = -1;
        for (int i = 0; i < handler.getSlots(); i++) {
            ItemStack s = handler.getStackInSlot(i);
            int score = UnitNeeds.foodNutritionScore(s, unit);
            if (score > bestScore && !handler.extractItem(i, 1, true).isEmpty()) {
                bestScore = score;
                bestSlot = i;
            }
        }
        return bestSlot >= 0 ? handler.extractItem(bestSlot, 1, false) : ItemStack.EMPTY;
    }

    private static boolean consumeMelonBlockFrom(IItemHandler handler) {
        for (int i = 0; i < handler.getSlots(); i++) {
            ItemStack s = handler.getStackInSlot(i);
            if (!s.isEmpty() && s.is(Items.MELON)) {
                return !handler.extractItem(i, 1, false).isEmpty();
            }
        }
        return false;
    }

    private static boolean consumeRepairItem(List<IItemHandler> depotSources) {
        for (IItemHandler src : depotSources) {
            if (extractRepairFrom(src)) return true;
        }
        return false;
    }

    private static boolean extractRepairFrom(IItemHandler handler) {
        for (int i = 0; i < handler.getSlots(); i++) {
            ItemStack s = handler.getStackInSlot(i);
            if (!s.isEmpty() && isRepairMaterial(s)) {
                return !handler.extractItem(i, 1, false).isEmpty();
            }
        }
        return false;
    }

    private static boolean isRepairMaterial(ItemStack stack) {
        if (stack.is(Items.IRON_INGOT)) return true;
        ResourceLocation key = ForgeRegistries.ITEMS.getKey(stack.getItem());
        if (key == null) return false;
        String p = key.getPath();
        return p.contains("repair") || p.contains("steel_ingot");
    }

    private static void loadRocketBarrelsFromDepot(ServerLevel level, List<IItemHandler> depotSources,
                                                   VehicleEntity v) {
        var items = v.getItems();
        int cap = Math.min(12, items.size());
        int loaded = 0;
        for (int b = 0; b < cap && loaded < 4; b++) {
            if (!items.get(b).isEmpty()) continue;
            ItemStack rocket = ItemStack.EMPTY;
            for (IItemHandler src : depotSources) {
                rocket = extractMediumRocketFrom(src);
                if (!rocket.isEmpty()) break;
            }
            if (rocket.isEmpty()) break;
            items.set(b, rocket.copyWithCount(1));
            loaded++;
        }
        if (loaded > 0) {
            v.setChanged();
            level.playSound(null, v.getX(), v.getY(), v.getZ(),
                    ModSounds.TYPE_63_RELOAD.get(), SoundSource.BLOCKS, 0.85F,
                    0.95F + v.getRandom().nextFloat() * 0.1F);
        }
    }

    private static ItemStack extractMediumRocketFrom(IItemHandler handler) {
        for (int i = 0; i < handler.getSlots(); i++) {
            ItemStack s = handler.getStackInSlot(i);
            if (!s.isEmpty() && s.getItem() instanceof MediumRocketItem) {
                ItemStack extracted = handler.extractItem(i, 1, false);
                if (!extracted.isEmpty()) return extracted;
            }
        }
        return ItemStack.EMPTY;
    }

    private static boolean transferSupplyBatch(IItemHandler source, IItemHandler target) {
        for (int i = 0; i < source.getSlots(); i++) {
            ItemStack slot = source.getStackInSlot(i);
            if (slot.isEmpty() || isRepairMaterial(slot) || !isVehicleAmmoOrFuel(slot)) continue;
            ItemStack pull = source.extractItem(i, Math.min(8, slot.getCount()), true);
            if (pull.isEmpty()) continue;
            ItemStack rem = ItemHandlerHelper.insertItemStacked(target, pull.copy(), true);
            int fit = pull.getCount() - rem.getCount();
            if (fit > 0) {
                ItemStack actual = source.extractItem(i, fit, false);
                ItemStack leftover = ItemHandlerHelper.insertItemStacked(target, actual, false);
                if (!leftover.isEmpty()) {
                    ItemHandlerHelper.insertItemStacked(source, leftover, false);
                }
                return true; // 1 batch per 10-tick cycle for smooth, low-CPU loading
            }
        }
        return false;
    }

    private static boolean isVehicleAmmoOrFuel(ItemStack stack) {
        if (stack.getItem() instanceof com.tacz.guns.api.item.IAmmo
                || stack.getItem() instanceof com.tacz.guns.api.item.IAmmoBox
                || stack.getItem() instanceof MediumRocketItem) {
            return true;
        }
        ResourceLocation key = ForgeRegistries.ITEMS.getKey(stack.getItem());
        if (key == null) return false;
        String ns = key.getNamespace();
        if (!"superbwarfare".equals(ns) && !"fcp".equals(ns) && !"ultimaratio".equals(ns)) {
            return false;
        }
        String p = key.getPath();
        return p.contains("ammo") || p.contains("shell") || p.contains("missile")
                || p.contains("rocket") || p.contains("bomb") || p.contains("grenade")
                || p.contains("bullet") || p.contains("cartridge") || p.contains("magazine")
                || p.contains("mortar") || p.contains("battery") || p.contains("fuel")
                || p.contains("coal") || p.contains("charge") || p.contains("swarm");
    }
}
