package com.poseidon.sem_classsystem.compat.sbw.ground;

import com.atsuishio.superbwarfare.entity.vehicle.base.VehicleEntity;
import com.poseidon.sem_classsystem.block.VehicleDepotBlockEntity;
import com.poseidon.sem_classsystem.compat.sbw.FcpCompat;
import com.poseidon.sem_classsystem.compat.sbw.HullClassifier;
import com.poseidon.sem_classsystem.compat.sbw.UnitCrewAdapter;
import com.poseidon.sem_classsystem.compat.sbw.VehicleCrewCoordinator;
import com.poseidon.sem_classsystem.compat.sbw.VehicleWeapons;
import com.poseidon.sem_classsystem.compat.sbw.naval.NavalNavigator;
import com.poseidon.sem_classsystem.compat.sbw.naval.NavalNodeEvaluator;
import com.poseidon.sem_classsystem.world.DepotSavedData;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.ai.goal.Goal;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import net.minecraftforge.common.capabilities.ForgeCapabilities;
import net.minecraftforge.energy.IEnergyStorage;
import net.minecraftforge.items.IItemHandler;
import net.minecraftforge.items.ItemHandlerHelper;

import javax.annotation.Nullable;
import java.util.EnumSet;
import java.util.UUID;

// Opt-in logistics shuttle AI for ground vehicles/trucks or boats toggled with TOGGLE_LOGISTICS_MODE.
// Loads FE power & supply items from the nearest allied Depot/Pier, then shuttles to allied field
// vehicles needing fuel (<75%), hull repair (<80%), or ammo (low ammo) without leaving combat lines unguarded.
public class LogisticsTruckGoal extends Goal {

    public static final String NBT_LOGISTICS_MODE = "semcs_logistics_mode";

    private static final double SEARCH_DEPOT_R = 256.0D;
    private static final double SEARCH_ALLY_R = 192.0D;
    private static final double SERVICE_RANGE_SQ = 10.0D * 10.0D;

    private final Mob unit;
    private final GroundVehicleNavigator groundNav = new GroundVehicleNavigator();
    private final NavalNavigator navalNav = new NavalNavigator();
    @Nullable
    private VehicleEntity activeVehicle;
    @Nullable
    private BlockPos depotPos;
    @Nullable
    private VehicleEntity clientVehicle;
    private int scanCooldown = 0;

    public LogisticsTruckGoal(Mob unit) {
        this.unit = unit;
        this.setFlags(EnumSet.of(Flag.MOVE, Flag.LOOK));
    }

    public static boolean isEnabled(Mob mob) {
        return UnitCrewAdapter.data(mob).getBoolean(NBT_LOGISTICS_MODE);
    }

    public static boolean toggle(Mob mob) {
        boolean next = !isEnabled(mob);
        if (next) {
            UnitCrewAdapter.data(mob).putBoolean(NBT_LOGISTICS_MODE, true);
        } else {
            UnitCrewAdapter.data(mob).remove(NBT_LOGISTICS_MODE);
        }
        return next;
    }

    @Override
    public boolean canUse() {
        if (!isEnabled(this.unit)) return false;
        if (!UnitCrewAdapter.isOwned(this.unit) || !UnitCrewAdapter.canUseVehicles(this.unit)) return false;
        if (!(this.unit.getVehicle() instanceof VehicleEntity v) || v.isWreck()) return false;
        if (v.getSeatIndex(this.unit) != 0) return false;
        return HullClassifier.isDrivableGroundHull(v) || HullClassifier.isShipHull(v);
    }

    @Override
    public boolean canContinueToUse() {
        return canUse();
    }

    @Override
    public boolean requiresUpdateEveryTick() {
        return true;
    }

    @Override
    public void start() {
        this.scanCooldown = 0;
        this.depotPos = null;
        this.clientVehicle = null;
        this.groundNav.reset();
        this.navalNav.reset();
        if (this.unit.getVehicle() instanceof VehicleEntity v) {
            this.activeVehicle = v;
            FcpCompat.startEngineNow(v);
        }
    }

    @Override
    public void stop() {
        VehicleEntity v = this.unit.getVehicle() instanceof VehicleEntity cur ? cur : this.activeVehicle;
        if (v != null) {
            if (HullClassifier.isShipHull(v)) {
                NavalNavigator.holdStation(v);
            } else {
                GroundVehicleNavigator.stop(v);
            }
            VehicleCrewCoordinator.setVehicleStatus(v, "");
        }
        this.activeVehicle = null;
        this.clientVehicle = null;
        this.depotPos = null;
        this.groundNav.reset();
        this.navalNav.reset();
    }

    @Override
    public void tick() {
        if (!(this.unit.getVehicle() instanceof VehicleEntity truck)) return;
        if (!(truck.level() instanceof ServerLevel sl)) return;
        this.activeVehicle = truck;
        if (FcpCompat.engineBlocked(truck)) {
            FcpCompat.holdEngineStart(truck);
        }
        boolean ship = HullClassifier.isShipHull(truck);
        UUID owner = UnitCrewAdapter.getOwnerUuid(this.unit);
        if (owner == null) return;

        if (this.scanCooldown > 0) this.scanCooldown--;
        if (this.depotPos == null || this.scanCooldown == 0) {
            this.scanCooldown = 60;
            byte kind = ship ? DepotSavedData.KIND_PIER : DepotSavedData.KIND_DEPOT;
            this.depotPos = DepotSavedData.get(sl).findNearestForKind(
                    sl, truck.blockPosition(), ship ? 512.0D : SEARCH_DEPOT_R, owner, kind);
            if (this.clientVehicle == null || !needsFieldService(this.clientVehicle)) {
                this.clientVehicle = findNeediestAlly(sl, truck, owner, ship);
            }
        }

        // Priority 1: top up own energy/ammo at depot with 35%->90% hysteresis (no ping-pong thrashing!)
        double fuelFrac = (truck.hasEnergyStorage() && truck.getMaxEnergy() > 0)
                ? (double) truck.getEnergy() / truck.getMaxEnergy() : 1.0D;
        if (fuelFrac < 0.35D) {
            this.reloadingAtDepot = true;
        } else if (this.reloadingAtDepot && fuelFrac >= 0.90D && hasSupplyCargo(truck)) {
            this.reloadingAtDepot = false;
        }
        if ((this.clientVehicle == null || this.reloadingAtDepot) && this.depotPos != null) {
            Vec3 loadPt = ship
                    ? NavalNodeEvaluator.findDockBerth(sl, this.depotPos, truck)
                    : Vec3.atBottomCenterOf(this.depotPos);
            if (loadPt == null) loadPt = Vec3.atCenterOf(this.depotPos);
            double dSq = truck.position().distanceToSqr(loadPt);
            if (dSq > (ship ? 12.0D * 12.0D : 6.5D * 6.5D)) {
                steerTo(truck, loadPt, ship, 0.85D);
                VehicleCrewCoordinator.setVehicleStatus(truck, "LOGI RTB");
            } else {
                hold(truck, ship);
                VehicleCrewCoordinator.setVehicleStatus(truck, "LOGI LOAD");
                if (truck.tickCount % 10 == 0) {
                    boolean pulled = pullSuppliesFromDepot(sl, this.depotPos, truck);
                    if (!pulled && fuelFrac >= 0.35D) {
                        // Depot is empty/topped off — leave depot if a client needs service
                        this.reloadingAtDepot = false;
                    }
                }
            }
            return;
        }

        // Priority 2: shuttle to neediest allied vehicle in the field & transfer FE + repairs + ammo
        if (this.clientVehicle != null && this.clientVehicle.isAlive() && !this.clientVehicle.isWreck()) {
            Vec3 dest = this.clientVehicle.position();
            double serviceR = Math.max(10.0D, truck.getBbWidth() * 0.5D + this.clientVehicle.getBbWidth() * 0.5D + 5.0D);
            if (truck.distanceToSqr(this.clientVehicle) > serviceR * serviceR) {
                this.dryServiceTicks = 0;
                steerTo(truck, dest, ship, 0.90D);
                VehicleCrewCoordinator.setVehicleStatus(truck, "LOGI HAUL");
            } else {
                hold(truck, ship);
                VehicleCrewCoordinator.setVehicleStatus(truck, "LOGI SERV");
                if (truck.tickCount % 10 == 0) {
                    boolean moved = transferToClient(truck, this.clientVehicle);
                    if (!moved) {
                        this.dryServiceTicks += 10;
                        if (this.dryServiceTicks >= 30) {
                            this.dryServiceTicks = 0;
                            this.clientVehicle = null;
                            this.reloadingAtDepot = true;
                        }
                    } else {
                        this.dryServiceTicks = 0;
                    }
                    if (this.clientVehicle != null && !needsFieldService(this.clientVehicle)) {
                        this.clientVehicle = null;
                    }
                }
            }
            return;
        }

        hold(truck, ship);
        VehicleCrewCoordinator.setVehicleStatus(truck, "LOGI IDLE");
    }

    private void steerTo(VehicleEntity truck, Vec3 dest, boolean ship, double speed) {
        if (ship) {
            this.navalNav.sailToward(truck, dest, speed);
        } else if (truck.position().distanceToSqr(dest) <= 16.0D * 16.0D) {
            this.groundNav.driveToPark(truck, this.unit, dest);
        } else {
            this.groundNav.driveToward(truck, this.unit, dest);
        }
    }

    private static void hold(VehicleEntity truck, boolean ship) {
        if (ship) {
            NavalNavigator.holdStation(truck);
        } else {
            GroundVehicleNavigator.stop(truck);
        }
    }

    private static boolean needsFieldService(VehicleEntity v) {
        if (!v.isAlive() || v.isWreck()) return false;
        boolean lowHp = v.getMaxHealth() > 0.0F && v.getHealth() < v.getMaxHealth() * 0.80F;
        boolean lowFuel = v.hasEnergyStorage() && v.getMaxEnergy() > 0
                && v.getEnergy() < v.getMaxEnergy() * 0.75D;
        boolean lowFlares = HullClassifier.isAirHull(v)
                && com.poseidon.sem_classsystem.compat.sbw.air.AircraftCountermeasures.remainingCountermeasures(v)
                < com.poseidon.sem_classsystem.compat.sbw.air.AircraftCountermeasures.maxCountermeasureCharges(v);
        return lowHp || lowFuel || lowFlares || VehicleWeapons.isVehicleLowAmmo(v);
    }

    // Matches both crewed allied vehicles AND empty parked allied vehicles (after "Park Here" dismount).
    public static boolean isServiceableByOwner(boolean hasPassengers, boolean hasHostilePassenger,
                                                 boolean hasAlliedPassenger, boolean emptyMatchesOwner) {
        if (hasHostilePassenger) return false;
        return hasPassengers ? hasAlliedPassenger : emptyMatchesOwner;
    }

    @Nullable
    private static VehicleEntity findNeediestAlly(ServerLevel sl, VehicleEntity truck, UUID owner, boolean ship) {
        AABB box = truck.getBoundingBox().inflate(SEARCH_ALLY_R, 48.0D, SEARCH_ALLY_R);
        VehicleEntity best = null;
        double bestScore = Double.MAX_VALUE;
        for (VehicleEntity v : sl.getEntitiesOfClass(VehicleEntity.class, box,
                cand -> cand != truck && cand.isAlive() && !cand.isWreck())) {
            boolean domainMatch = ship
                    ? HullClassifier.isShipHull(v)
                    : (HullClassifier.isGroundHull(v) || (HullClassifier.isAirHull(v) && v.onGround()));
            if (!domainMatch) continue;
            if (!needsFieldService(v)) continue;
            boolean hasPassengers = !v.getPassengers().isEmpty();
            boolean hostile = false;
            boolean allied = false;
            for (Entity p : v.getPassengers()) {
                if (p instanceof net.minecraft.world.entity.player.Player pl) {
                    if (DepotSavedData.canAccess(sl, owner, pl.getUUID())) {
                        allied = true;
                    } else {
                        hostile = true;
                    }
                } else if (p instanceof Mob m) {
                    if (UnitCrewAdapter.isHostileFaction(m)) {
                        hostile = true;
                    } else {
                        UUID mOwner = UnitCrewAdapter.getOwnerUuid(m);
                        if (mOwner != null) {
                            if (DepotSavedData.canAccess(sl, owner, mOwner)) {
                                allied = true;
                            } else {
                                hostile = true;
                            }
                        }
                    }
                }
            }
            boolean emptyMatchesOwner = false;
            if (!hasPassengers) {
                var vTag = v.getPersistentData();
                if (vTag.hasUUID(BoardVehicleGoal.NBT_VEHICLE_OWNER_UUID)) {
                    emptyMatchesOwner = DepotSavedData.canAccess(sl, owner,
                            vTag.getUUID(BoardVehicleGoal.NBT_VEHICLE_OWNER_UUID));
                } else {
                    String last = v.getLastDriverUUID();
                    if (last != null && !last.isEmpty()) {
                        try {
                            UUID lastId = UUID.fromString(last);
                            if (DepotSavedData.canAccess(sl, owner, lastId)) {
                                emptyMatchesOwner = true;
                            } else if (sl.getEntity(lastId) instanceof Mob lastMob) {
                                UUID mobOwner = UnitCrewAdapter.getOwnerUuid(lastMob);
                                emptyMatchesOwner = mobOwner != null && DepotSavedData.canAccess(sl, owner, mobOwner);
                            }
                        } catch (IllegalArgumentException ignored) {
                        }
                    }
                }
            }
            if (!isServiceableByOwner(hasPassengers, hostile, allied, emptyMatchesOwner)) continue;
            // Prioritize critical HP/ammo, then nearest distance
            double dist = truck.distanceTo(v);
            double hpFrac = v.getMaxHealth() > 0.0F ? v.getHealth() / v.getMaxHealth() : 1.0D;
            double score = dist + hpFrac * 40.0D - (VehicleWeapons.isVehicleLowAmmo(v) ? 35.0D : 0.0D);
            if (score < bestScore) {
                bestScore = score;
                best = v;
            }
        }
        return best;
    }

    private static boolean hasSupplyCargo(VehicleEntity truck) {
        IItemHandler h = itemHandlerOf(truck);
        if (h == null) return false;
        for (int i = 0; i < h.getSlots(); i++) {
            if (!h.getStackInSlot(i).isEmpty()) return true;
        }
        return false;
    }

    private boolean reloadingAtDepot = false;
    private int dryServiceTicks = 0;

    private static boolean pullSuppliesFromDepot(ServerLevel sl, BlockPos depotPos, VehicleEntity truck) {
        if (!sl.isLoaded(depotPos)) return false;
        BlockEntity be = sl.getBlockEntity(depotPos);
        if (!(be instanceof VehicleDepotBlockEntity depot)) return false;
        boolean movedAny = false;
        if (truck.hasEnergyStorage() && depot.energyStored() > 0) {
            IEnergyStorage te = truck.getEnergyStorage();
            if (te != null && te.canReceive()) {
                int got = te.receiveEnergy(Math.min(4_000, depot.energyStored()), false);
                if (got > 0) {
                    depot.energyStorage().extractEnergy(got, false);
                    movedAny = true;
                }
            }
        }
        IItemHandler dst = itemHandlerOf(truck);
        if (dst == null) return movedAny;
        IItemHandler src = depot.itemHandler();
        for (int i = 0; i < src.getSlots(); i++) {
            ItemStack s = src.getStackInSlot(i);
            if (s.isEmpty()) continue;
            ItemStack sim = src.extractItem(i, Math.min(8, s.getCount()), true);
            ItemStack rem = ItemHandlerHelper.insertItemStacked(dst, sim.copy(), true);
            int fit = sim.getCount() - rem.getCount();
            if (fit > 0) {
                ItemStack pulled = src.extractItem(i, fit, false);
                ItemStack left = ItemHandlerHelper.insertItemStacked(dst, pulled, false);
                if (!left.isEmpty()) ItemHandlerHelper.insertItemStacked(src, left, false);
                movedAny = true;
                break;
            }
        }
        return movedAny;
    }

    private static boolean transferToClient(VehicleEntity truck, VehicleEntity client) {
        boolean transferred = false;
        // Restock IR flares & radar chaff on grounded allied aircraft
        if (HullClassifier.isAirHull(client)
                && com.poseidon.sem_classsystem.compat.sbw.air.AircraftCountermeasures.remainingCountermeasures(client)
                < com.poseidon.sem_classsystem.compat.sbw.air.AircraftCountermeasures.maxCountermeasureCharges(client)) {
            com.poseidon.sem_classsystem.compat.sbw.air.AircraftCountermeasures.refillCountermeasures(client);
            transferred = true;
        }
        // Transfer up to 2,500 FE while keeping a 15% reserve for the truck itself
        if (truck.hasEnergyStorage() && client.hasEnergyStorage()
                && truck.getEnergy() > truck.getMaxEnergy() * 0.15D) {
            IEnergyStorage srcE = truck.getEnergyStorage();
            IEnergyStorage dstE = client.getEnergyStorage();
            if (srcE != null && dstE != null && srcE.canExtract() && dstE.canReceive()) {
                int canGive = Math.min(2_500, srcE.extractEnergy(2_500, true));
                int accepted = dstE.receiveEnergy(canGive, false);
                if (accepted > 0) {
                    srcE.extractEnergy(accepted, false);
                    transferred = true;
                }
            }
        }
        IItemHandler src = itemHandlerOf(truck);
        IItemHandler dst = itemHandlerOf(client);
        if (src != null) {
            // Repair using carried iron ingots
            if (client.getHealth() < client.getMaxHealth()) {
                for (int i = 0; i < src.getSlots(); i++) {
                    ItemStack s = src.getStackInSlot(i);
                    if (!s.isEmpty() && s.is(Items.IRON_INGOT)) {
                        if (!src.extractItem(i, 1, false).isEmpty()) {
                            client.heal(25.0F);
                            transferred = true;
                        }
                        break;
                    }
                }
            }
            // Push 1 batch of ammo/supplies
            if (dst != null) {
                for (int i = 0; i < src.getSlots(); i++) {
                    ItemStack s = src.getStackInSlot(i);
                    if (s.isEmpty() || s.is(Items.IRON_INGOT)) continue;
                    ItemStack sim = src.extractItem(i, Math.min(8, s.getCount()), true);
                    ItemStack rem = ItemHandlerHelper.insertItemStacked(dst, sim.copy(), true);
                    int fit = sim.getCount() - rem.getCount();
                    if (fit > 0) {
                        ItemStack moved = src.extractItem(i, fit, false);
                        ItemStack left = ItemHandlerHelper.insertItemStacked(dst, moved, false);
                        if (!left.isEmpty()) ItemHandlerHelper.insertItemStacked(src, left, false);
                        transferred = true;
                        break;
                    }
                }
            }
        }
        return transferred;
    }

    @Nullable
    private static IItemHandler itemHandlerOf(VehicleEntity v) {
        IItemHandler h = v.getCapability(ForgeCapabilities.ITEM_HANDLER).resolve().orElse(null);
        if (h == null && FcpCompat.hasHold(v)) {
            var hold = FcpCompat.getHold(v);
            if (hold != null) return new net.minecraftforge.items.wrapper.InvWrapper(hold);
        }
        return h;
    }
}
