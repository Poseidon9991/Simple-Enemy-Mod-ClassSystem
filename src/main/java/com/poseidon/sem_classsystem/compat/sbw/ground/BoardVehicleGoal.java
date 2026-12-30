package com.poseidon.sem_classsystem.compat.sbw.ground;

import com.atsuishio.superbwarfare.entity.vehicle.base.VehicleEntity;
import com.poseidon.sem_classsystem.compat.sbw.BoardingMotionCompat;
import com.poseidon.sem_classsystem.compat.sbw.FcpCompat;
import com.poseidon.sem_classsystem.compat.sbw.HullClassifier;
import com.poseidon.sem_classsystem.compat.sbw.IaBoardingCompat;
import com.poseidon.sem_classsystem.compat.sbw.UnitCrewAdapter;
import com.poseidon.sem_classsystem.compat.sbw.VehicleWeapons;
import com.poseidon.sem_classsystem.config.ClassSystemConfig;
import com.poseidon.sem_classsystem.world.DepotSavedData;
import net.minecraft.core.BlockPos;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.ai.goal.Goal;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;

import javax.annotation.Nullable;
import java.util.EnumSet;
import java.util.UUID;

// Walks a unit to its persistently assigned ground vehicle/emplacement and seats it.
// Assignment is saved in persistentData NBT (UUID + last BlockPos + seat) so
// quitting and reloading never loses vehicle crew assignments.
public class BoardVehicleGoal extends Goal {

    private static final String NBT_VEH_UUID = "semcs_veh_uuid";
    private static final String NBT_VEH_POS = "semcs_veh_pos";
    private static final String NBT_VEH_SEAT = "semcs_veh_seat";
    private static final String NBT_LAST_VEH_UUID = "semcs_last_veh_uuid";
    private static final String NBT_PARK_DEPOT = "semcs_park_depot";
    private static final String NBT_HOME_DEPOT = "semcs_home_depot";
    private static final String NBT_DEPOT_QUEUE = "semcs_depot_queue";
    private static final String NBT_PARK_FIELD = "semcs_park_field";
    private static final String NBT_DEPOT_RTB = "semcs_depot_rtb";
    private static final String NBT_RTB_COOLDOWN = "semcs_rtb_cd";
    private static final double MOUNT_RANGE_SQ = 5.5D * 5.5D;

    private final Mob unit;
    private VehicleEntity targetVehicle;
    private Vec3 pendingPos;
    private int unresolvedTicks = 0;
    private int approachStuckTicks = 0;
    private int animBusyWaitTicks = 0;
    private int animApproachTicks = 0;
    private boolean animRefusedForCurrent = false;

    public BoardVehicleGoal(Mob unit) {
        this.unit = unit;
        this.setFlags(EnumSet.of(Flag.MOVE, Flag.LOOK));
    }

    public static void assignVehicle(Mob mob, VehicleEntity vehicle, int preferredSeat) {
        CompoundTag tag = UnitCrewAdapter.data(mob);
        tag.putUUID(NBT_VEH_UUID, vehicle.getUUID());
        tag.putLong(NBT_VEH_POS, vehicle.blockPosition().asLong());
        tag.putInt(NBT_VEH_SEAT, preferredSeat);
    }

    public static void clearVehicle(Mob mob) {
        CompoundTag tag = UnitCrewAdapter.data(mob);
        tag.remove(NBT_VEH_UUID);
        tag.remove(NBT_VEH_POS);
        tag.remove(NBT_VEH_SEAT);
    }

    public static boolean hasAssignedVehicle(Mob mob) {
        return UnitCrewAdapter.data(mob).hasUUID(NBT_VEH_UUID);
    }

    public static boolean isAssignedToVehicle(Mob mob, UUID vehicleUuid) {
        CompoundTag tag = UnitCrewAdapter.data(mob);
        return tag.hasUUID(NBT_VEH_UUID) && vehicleUuid.equals(tag.getUUID(NBT_VEH_UUID));
    }

    public static void setHomeDepot(Mob mob, @Nullable VehicleEntity vehicle, BlockPos pos) {
        long packed = pos.asLong();
        UnitCrewAdapter.data(mob).putLong(NBT_HOME_DEPOT, packed);
        if (vehicle != null) {
            vehicle.getPersistentData().putLong(NBT_HOME_DEPOT, packed);
        }
    }

    @Nullable
    public static BlockPos getHomeDepot(Mob mob, @Nullable VehicleEntity vehicle) {
        if (vehicle != null && vehicle.getPersistentData().contains(NBT_HOME_DEPOT)) {
            return BlockPos.of(vehicle.getPersistentData().getLong(NBT_HOME_DEPOT));
        }
        CompoundTag tag = UnitCrewAdapter.data(mob);
        return tag.contains(NBT_HOME_DEPOT) ? BlockPos.of(tag.getLong(NBT_HOME_DEPOT)) : null;
    }

    public static void clearHomeDepot(Mob mob, @Nullable VehicleEntity vehicle) {
        UnitCrewAdapter.data(mob).remove(NBT_HOME_DEPOT);
        if (vehicle != null) {
            vehicle.getPersistentData().remove(NBT_HOME_DEPOT);
        }
    }

    public static void setParkDepot(Mob mob, BlockPos pos) {
        CompoundTag tag = UnitCrewAdapter.data(mob);
        tag.putLong(NBT_PARK_DEPOT, pos.asLong());
        tag.remove(NBT_DEPOT_QUEUE);
        tag.remove(NBT_DEPOT_RTB);
    }

    public static void setDepotRtb(Mob mob, BlockPos pos) {
        CompoundTag tag = UnitCrewAdapter.data(mob);
        tag.putLong(NBT_PARK_DEPOT, pos.asLong());
        tag.remove(NBT_DEPOT_QUEUE);
        tag.putBoolean(NBT_DEPOT_RTB, true);
    }

    public static void setDepotQueuePos(Mob mob, BlockPos pos, boolean isRtb) {
        CompoundTag tag = UnitCrewAdapter.data(mob);
        tag.putLong(NBT_DEPOT_QUEUE, pos.asLong());
        if (isRtb) {
            tag.putBoolean(NBT_DEPOT_RTB, true);
        } else {
            tag.remove(NBT_DEPOT_RTB);
        }
    }

    @Nullable
    public static BlockPos getDepotQueuePos(Mob mob) {
        CompoundTag tag = UnitCrewAdapter.data(mob);
        return tag.contains(NBT_DEPOT_QUEUE) ? BlockPos.of(tag.getLong(NBT_DEPOT_QUEUE)) : null;
    }

    public static void clearDepotQueuePos(Mob mob) {
        UnitCrewAdapter.data(mob).remove(NBT_DEPOT_QUEUE);
    }

    public static boolean isPadFreeFor(ServerLevel sl, BlockPos pad, VehicleEntity vehicle) {
        if (!sl.isLoaded(pad)) return true;
        double rad = HullClassifier.isShipHull(vehicle)
                ? Math.max(10.0D, vehicle.getBbWidth() * 0.55D)
                : (HullClassifier.isAirplaneHull(vehicle) ? 7.5D : 2.6D);
        return sl.getEntitiesOfClass(VehicleEntity.class, new AABB(pad).inflate(rad, 3.5D, rad),
                v -> v != vehicle && v.isAlive() && !v.isWreck()).isEmpty();
    }

    public static Vec3 depotStagingPoint(BlockPos depotPos, VehicleEntity vehicle, double radius) {
        double angle = (vehicle.getId() * 2.399963229728653D) % (Math.PI * 2.0D);
        return Vec3.atBottomCenterOf(depotPos).add(Math.cos(angle) * radius, 0.0D, Math.sin(angle) * radius);
    }

    @Nullable
    public static BlockPos resolvePreferredPad(ServerLevel sl, Mob driver, VehicleEntity vehicle,
                                               BlockPos origin, double maxRadius, @Nullable UUID owner,
                                               byte kind, java.util.function.Predicate<BlockPos> isFree) {
        DepotSavedData data = DepotSavedData.get(sl);
        BlockPos home = getHomeDepot(driver, vehicle);
        if (home != null && data.kindOf(sl, home) == kind
                && DepotSavedData.canAccess(sl, owner, data.ownerOf(sl, home))
                && home.distSqr(origin) <= maxRadius * maxRadius
                && isFree.test(home)) {
            return home;
        }
        return data.findNearestFreeForKind(sl, origin, maxRadius, owner, kind, isFree, false);
    }

    @Nullable
    public static BlockPos resolvePreferredBusyPad(ServerLevel sl, Mob driver, VehicleEntity vehicle,
                                                   BlockPos origin, double maxRadius, @Nullable UUID owner,
                                                   byte kind) {
        DepotSavedData data = DepotSavedData.get(sl);
        BlockPos home = getHomeDepot(driver, vehicle);
        if (home != null && data.kindOf(sl, home) == kind
                && DepotSavedData.canAccess(sl, owner, data.ownerOf(sl, home))
                && home.distSqr(origin) <= maxRadius * maxRadius) {
            return home;
        }
        return data.findNearestForKind(sl, origin, maxRadius, owner, kind);
    }

    @Nullable
    public static BlockPos tryQueueAutoRunwayRtb(ServerLevel sl, Mob pilot, VehicleEntity plane,
                                                 float hpThresh, float powerThresh) {
        if (getParkDepot(pilot) != null || getDepotQueuePos(pilot) != null) return null;
        if (!UnitCrewAdapter.isOwned(pilot) || !ClassSystemConfig.sbwAutoParkAtDepot()) return null;
        long now = sl.getGameTime();
        if (!canAutoRtb(pilot, now)) return null;
        if (!VehicleWeapons.needsDepotResupply(plane, hpThresh, powerThresh)) return null;
        UUID owner = UnitCrewAdapter.getOwnerUuid(pilot);
        BlockPos nearest = resolvePreferredPad(sl, pilot, plane, plane.blockPosition(), 512.0D, owner,
                DepotSavedData.KIND_RUNWAY, pad -> isPadFreeFor(sl, pad, plane));
        if (nearest != null) {
            setDepotRtb(pilot, nearest);
            return nearest;
        }
        if (ClassSystemConfig.sbwDepotParkQueueWhenBusy()) {
            BlockPos busy = resolvePreferredBusyPad(sl, pilot, plane, plane.blockPosition(), 512.0D, owner,
                    DepotSavedData.KIND_RUNWAY);
            if (busy != null) {
                setDepotQueuePos(pilot, busy, true);
                return busy;
            }
        }
        markRtbCooldown(pilot, now + 200L);
        return null;
    }

    @Nullable
    public static BlockPos tryQueueAutoPierRtb(ServerLevel sl, Mob captain, VehicleEntity ship,
                                               float hpThresh, float powerThresh) {
        if (getParkDepot(captain) != null || getDepotQueuePos(captain) != null) return null;
        if (!UnitCrewAdapter.isOwned(captain) || !ClassSystemConfig.sbwAutoParkAtDepot()) return null;
        long now = sl.getGameTime();
        if (!canAutoRtb(captain, now)) return null;
        if (!VehicleWeapons.needsDepotResupply(ship, hpThresh, powerThresh)) return null;
        UUID owner = UnitCrewAdapter.getOwnerUuid(captain);
        BlockPos nearest = resolvePreferredPad(sl, captain, ship, ship.blockPosition(), 512.0D, owner,
                DepotSavedData.KIND_PIER, pad -> isPadFreeFor(sl, pad, ship));
        if (nearest != null) {
            setDepotRtb(captain, nearest);
            return nearest;
        }
        if (ClassSystemConfig.sbwDepotParkQueueWhenBusy()) {
            BlockPos busy = resolvePreferredBusyPad(sl, captain, ship, ship.blockPosition(), 512.0D, owner,
                    DepotSavedData.KIND_PIER);
            if (busy != null) {
                setDepotQueuePos(captain, busy, true);
                return busy;
            }
        }
        markRtbCooldown(captain, now + 200L);
        return null;
    }

    public static boolean isDepotRtb(Mob mob) {
        return UnitCrewAdapter.data(mob).getBoolean(NBT_DEPOT_RTB);
    }

    public static void markRtbCooldown(Mob mob, long untilGameTime) {
        UnitCrewAdapter.data(mob).putLong(NBT_RTB_COOLDOWN, untilGameTime);
    }

    public static boolean canAutoRtb(Mob mob, long gameTime) {
        return gameTime >= UnitCrewAdapter.data(mob).getLong(NBT_RTB_COOLDOWN);
    }

    @Nullable
    public static BlockPos tryQueueAutoRtb(ServerLevel sl, Mob driver, VehicleEntity vehicle,
                                           float hpThresh, float powerThresh) {
        if (getParkDepot(driver) != null || getDepotQueuePos(driver) != null) return null;
        if (!UnitCrewAdapter.isOwned(driver) || !ClassSystemConfig.sbwAutoParkAtDepot()) return null;
        long now = sl.getGameTime();
        if (!canAutoRtb(driver, now)) return null;
        if (!VehicleWeapons.needsDepotResupply(vehicle, hpThresh, powerThresh)) return null;
        UUID owner = UnitCrewAdapter.getOwnerUuid(driver);
        BlockPos nearest = resolvePreferredPad(sl, driver, vehicle, vehicle.blockPosition(), 256.0D, owner,
                DepotSavedData.KIND_DEPOT, pad -> isPadFreeFor(sl, pad, vehicle));
        if (nearest != null) {
            setDepotRtb(driver, nearest);
            return nearest;
        }
        if (ClassSystemConfig.sbwDepotParkQueueWhenBusy()) {
            BlockPos busyPad = resolvePreferredBusyPad(sl, driver, vehicle, vehicle.blockPosition(), 256.0D, owner,
                    DepotSavedData.KIND_DEPOT);
            if (busyPad != null) {
                setDepotQueuePos(driver, busyPad, true);
                return busyPad;
            }
        }
        markRtbCooldown(driver, now + 200L);
        return null;
    }

    @Nullable
    public static BlockPos getParkDepot(Mob mob) {
        CompoundTag tag = UnitCrewAdapter.data(mob);
        return tag.contains(NBT_PARK_DEPOT) ? BlockPos.of(tag.getLong(NBT_PARK_DEPOT)) : null;
    }

    public static void clearParkDepot(Mob mob) {
        CompoundTag tag = UnitCrewAdapter.data(mob);
        tag.remove(NBT_PARK_DEPOT);
        tag.remove(NBT_DEPOT_QUEUE);
        tag.remove(NBT_DEPOT_RTB);
    }

    public static void setParkFieldSpot(Mob mob, BlockPos pos) {
        UnitCrewAdapter.data(mob).putLong(NBT_PARK_FIELD, pos.asLong());
    }

    @Nullable
    public static BlockPos getParkFieldSpot(Mob mob) {
        CompoundTag tag = UnitCrewAdapter.data(mob);
        return tag.contains(NBT_PARK_FIELD) ? BlockPos.of(tag.getLong(NBT_PARK_FIELD)) : null;
    }

    public static void clearParkFieldSpot(Mob mob) {
        UnitCrewAdapter.data(mob).remove(NBT_PARK_FIELD);
    }

    public static final String NBT_VEHICLE_OWNER_UUID = "semcs_owner_uuid";

    public static void rememberParkedVehicle(Mob mob, VehicleEntity vehicle) {
        CompoundTag tag = UnitCrewAdapter.data(mob);
        tag.putUUID(NBT_LAST_VEH_UUID, vehicle.getUUID());
        tag.putLong(NBT_VEH_POS, vehicle.blockPosition().asLong());
        UUID owner = UnitCrewAdapter.getOwnerUuid(mob);
        if (owner != null) {
            vehicle.getPersistentData().putUUID(NBT_VEHICLE_OWNER_UUID, owner);
        }
    }

    @Nullable
    public static UUID getLastParkedVehicleUuid(Mob mob) {
        CompoundTag tag = UnitCrewAdapter.data(mob);
        return tag.hasUUID(NBT_LAST_VEH_UUID) ? tag.getUUID(NBT_LAST_VEH_UUID) : null;
    }

    @Nullable
    public static VehicleEntity resolveAssignedVehicle(Mob mob) {
        CompoundTag tag = UnitCrewAdapter.data(mob);
        if (!tag.hasUUID(NBT_VEH_UUID)) return null;
        UUID id = tag.getUUID(NBT_VEH_UUID);
        if (mob.level() instanceof ServerLevel sl) {
            Entity e = sl.getEntity(id);
            if (e instanceof VehicleEntity v) return v;
            if (e != null && !e.isAlive()) {
                clearVehicle(mob);
            }
            return null;
        }
        BlockPos pos = tag.contains(NBT_VEH_POS) ? BlockPos.of(tag.getLong(NBT_VEH_POS)) : mob.blockPosition();
        for (VehicleEntity v : mob.level().getEntitiesOfClass(
                VehicleEntity.class, new AABB(pos).inflate(12.0D))) {
            if (id.equals(v.getUUID())) return v;
        }
        return null;
    }

    @Override
    public boolean canUse() {
        if (this.unit.level().isClientSide() || this.unit.isPassenger()) return false;
        if (this.unit instanceof net.nekoyuni.SimpleEnemyMod.entity.unit.PmcUnitEntity pmc
                && com.poseidon.sem_classsystem.needs.UnitNeeds.isOnNeedsBreak(pmc)
                && pmc.getTarget() == null) {
            return false;
        }
        if (!UnitCrewAdapter.isCrewCapable(this.unit)) return false;
        if (!hasAssignedVehicle(this.unit)) return false;

        VehicleEntity v = resolveAssignedVehicle(this.unit);
        if (v != null) {
            if (!v.isAlive() || v.isWreck() || !HullClassifier.isBoardableVehicle(v)) {
                clearVehicle(this.unit);
                return false;
            }
            if (!UnitCrewAdapter.canCrewVehicle(this.unit, v)) {
                clearVehicle(this.unit);
                return false;
            }
            if (VehicleWeapons.isCriticalHull(v)) {
                clearVehicle(this.unit);
                return false;
            }
            if (v.getPassengers().size() >= v.getMaxPassengers()) {
                return false;
            }
            this.targetVehicle = v;
            this.unresolvedTicks = 0;
            UnitCrewAdapter.data(this.unit).putLong(NBT_VEH_POS, v.blockPosition().asLong());
            return true;
        }

        if (!UnitCrewAdapter.canUseVehicles(this.unit)
                && !UnitCrewAdapter.canFlyHelicopters(this.unit)
                && !UnitCrewAdapter.canFlyAirplanes(this.unit)) return false;
        CompoundTag tag = UnitCrewAdapter.data(this.unit);
        if (tag.contains(NBT_VEH_POS) && this.unresolvedTicks < 400) {
            this.targetVehicle = null;
            this.pendingPos = Vec3.atCenterOf(BlockPos.of(tag.getLong(NBT_VEH_POS)));
            return true;
        }
        return false;
    }

    @Override
    public boolean canContinueToUse() {
        if (this.unit.isPassenger() || !UnitCrewAdapter.isCrewCapable(this.unit)) return false;
        if (!hasAssignedVehicle(this.unit)) return false;
        if (this.targetVehicle != null) {
            if (!this.targetVehicle.isAlive() || this.targetVehicle.isWreck()
                    || !UnitCrewAdapter.canCrewVehicle(this.unit, this.targetVehicle)
                    || VehicleWeapons.isCriticalHull(this.targetVehicle)) {
                clearVehicle(this.unit);
                return false;
            }
            if (this.targetVehicle.getPassengers().size() >= this.targetVehicle.getMaxPassengers()) {
                return false;
            }
            if (this.unit.tickCount % 20 == 0) {
                UnitCrewAdapter.data(this.unit).putLong(NBT_VEH_POS, this.targetVehicle.blockPosition().asLong());
            }
            return true;
        }
        return this.unresolvedTicks < 400;
    }

    @Override
    public void stop() {
        if (this.targetVehicle == null && this.unresolvedTicks >= 400) {
            clearVehicle(this.unit);
        }
        this.targetVehicle = null;
        this.pendingPos = null;
        this.unresolvedTicks = 0;
        this.approachStuckTicks = 0;
        this.animBusyWaitTicks = 0;
        this.animApproachTicks = 0;
        this.animRefusedForCurrent = false;
    }

    @Override
    public void tick() {
        if (this.targetVehicle == null) {
            if ((this.unresolvedTicks % 10) == 0) {
                VehicleEntity resolved = resolveAssignedVehicle(this.unit);
                if (resolved != null && resolved.isAlive() && !resolved.isWreck()
                        && UnitCrewAdapter.canCrewVehicle(this.unit, resolved)
                        && !VehicleWeapons.isCriticalHull(resolved)) {
                    this.targetVehicle = resolved;
                    this.unresolvedTicks = 0;
                    this.approachStuckTicks = 0;
                    return;
                }
            }
            this.unresolvedTicks++;
            if (this.pendingPos != null && (this.unit.tickCount % 10 == 0 || this.unit.getNavigation().isDone())) {
                this.unit.getNavigation().moveTo(this.pendingPos.x, this.pendingPos.y, this.pendingPos.z, 1.15D);
            }
            return;
        }

        // Large helicopters/planes/ships have wide OBB colliders (rotors, skids, fuselage) that stop
        // vanilla MoveTo outside the small central EntityType AABB. Measure distance against ALL OBBs
        // plus an air-hull reach margin, and smoothly board if stuck right outside the hull.
        double hullDistSq = distanceToVehicleHullSqr(this.unit.position(), this.targetVehicle);
        double mountReach = HullClassifier.isAirHull(this.targetVehicle) || HullClassifier.isShipHull(this.targetVehicle)
                ? Math.max(6.2D, this.targetVehicle.getBbWidth() * 0.75D + 2.4D)
                : Math.max(5.5D, this.targetVehicle.getBbWidth() * 0.55D + 2.0D);
        double mountReachSq = mountReach * mountReach;
        if (hullDistSq > mountReachSq) {
            if (hullDistSq <= (mountReach + 6.5D) * (mountReach + 6.5D)
                    && (this.unit.getNavigation().isDone() || this.unit.getNavigation().isStuck()
                    || this.unit.getDeltaMovement().horizontalDistanceSqr() < 0.002D)) {
                this.approachStuckTicks++;
            } else {
                this.approachStuckTicks = 0;
            }
            if (this.approachStuckTicks < 35) {
                if (this.unit.tickCount % 8 == 0 || this.unit.getNavigation().isDone()) {
                    // Aim pathfinder toward nearest exterior point of hull rather than blocked center
                    Vec3 aim = exteriorApproachPoint(this.unit.position(), this.targetVehicle);
                    if (!this.unit.getNavigation().moveTo(aim.x, aim.y, aim.z, 1.22D)) {
                        this.unit.getNavigation().moveTo(this.targetVehicle, 1.22D);
                    }
                }
                return;
            }
            this.approachStuckTicks = 0;
        } else {
            this.approachStuckTicks = 0;
        }

        if (this.targetVehicle.getPassengers().size() >= this.targetVehicle.getMaxPassengers()) {
            return;
        }
        for (Entity p : this.targetVehicle.getPassengers()) {
            if (p instanceof Player pl) {
                if (!UnitCrewAdapter.isAllied(this.unit, pl)) {
                    clearVehicle(this.unit);
                    return;
                }
            } else if (p instanceof Mob m && !UnitCrewAdapter.isAllied(this.unit, m)) {
                clearVehicle(this.unit);
                return;
            }
        }

        // Optional animated climbing/boarding when Interactive Animation + Superb Warfare: Boarding are installed
        if (!this.animRefusedForCurrent
                && IaBoardingCompat.boardingAvailable()
                && this.targetVehicle.getDeltaMovement().horizontalDistanceSqr() < 0.04D) {
            if (IaBoardingCompat.inScene(this.unit)) {
                this.unit.getNavigation().stop();
                return;
            }
            if (IaBoardingCompat.boardingOnto(this.targetVehicle) && this.animBusyWaitTicks < 60) {
                this.animBusyWaitTicks++;
                this.unit.getNavigation().stop();
                return;
            }
            BoardingMotionCompat.Plan plan = BoardingMotionCompat.plan(this.targetVehicle, this.unit);
            if (plan != null) {
                Vec3 approach = BoardingMotionCompat.approachWorld(this.targetVehicle, plan);
                double approachSq = this.unit.position().distanceToSqr(approach);
                if (approachSq > BoardingMotionCompat.START_REACH * BoardingMotionCompat.START_REACH
                        && this.animApproachTicks < 30) {
                    this.animApproachTicks++;
                    if (this.unit.tickCount % 5 == 0 || this.unit.getNavigation().isDone()) {
                        this.unit.getNavigation().moveTo(approach.x, approach.y, approach.z, 1.15D);
                    }
                    return;
                }
                this.unit.getNavigation().stop();
                VehicleEntity targetRef = this.targetVehicle;
                IaBoardingCompat.Result res = IaBoardingCompat.board(
                        this.unit, targetRef, plan, () -> seatUnitNow(this.unit, targetRef));
                if (res == IaBoardingCompat.Result.PLAYING) {
                    return;
                }
                if (res == IaBoardingCompat.Result.BUSY && this.animBusyWaitTicks < 60) {
                    this.animBusyWaitTicks++;
                    return;
                }
            }
            this.animRefusedForCurrent = true;
        }
        seatUnitNow(this.unit, this.targetVehicle);
    }

    public static boolean seatUnitNow(Mob mob, VehicleEntity vehicle) {
        if (!mob.isAlive() || mob.isPassenger() || !vehicle.isAlive() || vehicle.isWreck()) {
            return false;
        }
        if (vehicle.getPassengers().size() >= vehicle.getMaxPassengers()) {
            return false;
        }
        for (Entity p : vehicle.getPassengers()) {
            if (p instanceof Player pl) {
                if (!UnitCrewAdapter.isAllied(mob, pl)) return false;
            } else if (p instanceof Mob m && !UnitCrewAdapter.isAllied(mob, m)) {
                return false;
            }
        }
        mob.getNavigation().stop();
        int explicitSeat = UnitCrewAdapter.data(mob).contains(NBT_VEH_SEAT)
                ? UnitCrewAdapter.data(mob).getInt(NBT_VEH_SEAT) : -1;
        int desiredSeat = VehicleWeapons.pickPreferredSeat(vehicle, mob, explicitSeat);
        if (mob.startRiding(vehicle, true)) {
            if (desiredSeat >= 0 && vehicle.getSeatIndex(mob) != desiredSeat) {
                vehicle.changeSeat(mob, desiredSeat);
            }
            if (vehicle.getSeatIndex(mob) == 0) {
                UUID seatOwner = UnitCrewAdapter.getOwnerUuid(mob);
                if (seatOwner != null) {
                    vehicle.getPersistentData().putUUID(NBT_VEHICLE_OWNER_UUID, seatOwner);
                }
                boolean ownedAirOnGround = UnitCrewAdapter.isOwned(mob)
                        && HullClassifier.isAirHull(vehicle)
                        && vehicle.onGround();
                if (ownedAirOnGround) {
                    var pTag = UnitCrewAdapter.data(mob);
                    if (HullClassifier.isAirplaneHull(vehicle)) {
                        boolean hasActivePlaneOrder = pTag.getBoolean("semcs_plane_takeoff")
                                || pTag.contains("semcs_plane_land_pos")
                                || com.poseidon.sem_classsystem.compat.sbw.MortarSupport.getActiveFireMission(mob) != null;
                        if (!hasActivePlaneOrder) {
                            com.poseidon.sem_classsystem.compat.sbw.air.DriveAirplaneGoal.orderHoldParked(mob);
                        }
                    } else if (HullClassifier.isHelicopterHull(vehicle)) {
                        boolean hasActiveHeliOrder = pTag.getByte("semcs_heli_airlift_stage") != 0
                                || pTag.getBoolean("semcs_heli_takeoff")
                                || pTag.contains("semcs_heli_land_pos");
                        if (!hasActiveHeliOrder) {
                            com.poseidon.sem_classsystem.compat.sbw.air.DriveHelicopterGoal.orderHoldParked(mob);
                        }
                    }
                } else if (FcpCompat.isFcp(vehicle) && VehicleWeapons.hasFuelForFlight(vehicle, mob)) {
                    FcpCompat.startEngineNow(vehicle);
                }
            }
            return true;
        }
        return false;
    }

    private static double distanceToVehicleHullSqr(Vec3 p, VehicleEntity vehicle) {
        double best = distanceToBoxSqr(p, vehicle.getBoundingBox());
        try {
            var obbs = vehicle.getOBBs();
            if (obbs != null && !obbs.isEmpty()) {
                org.joml.Vector3d p3 = new org.joml.Vector3d(p.x, p.y, p.z);
                for (var obb : obbs) {
                    if (obb == null) continue;
                    org.joml.Vector3d closest = com.atsuishio.superbwarfare.tools.OBB.getClosestPointOBB(p3, obb);
                    if (closest == null) continue;
                    double dx = p.x - closest.x;
                    double dy = p.y - closest.y;
                    double dz = p.z - closest.z;
                    double d = dx * dx + dy * dy + dz * dz;
                    if (d < best) best = d;
                }
            }
        } catch (Throwable ignored) {
        }
        return best;
    }

    private static Vec3 exteriorApproachPoint(Vec3 unitPos, VehicleEntity vehicle) {
        Vec3 center = vehicle.position();
        double dx = unitPos.x - center.x;
        double dz = unitPos.z - center.z;
        double len = Math.hypot(dx, dz);
        double standoff = Math.max(1.8D, vehicle.getBbWidth() * 0.45D);
        if (len <= standoff + 0.5D) {
            return center;
        }
        return new Vec3(center.x + (dx / len) * standoff, center.y, center.z + (dz / len) * standoff);
    }

    private static double distanceToBoxSqr(Vec3 p, AABB box) {
        double dx = p.x < box.minX ? (box.minX - p.x) : (p.x > box.maxX ? (p.x - box.maxX) : 0.0D);
        double dy = p.y < box.minY ? (box.minY - p.y) : (p.y > box.maxY ? (p.y - box.maxY) : 0.0D);
        double dz = p.z < box.minZ ? (box.minZ - p.z) : (p.z > box.maxZ ? (p.z - box.maxZ) : 0.0D);
        return dx * dx + dy * dy + dz * dz;
    }
}
