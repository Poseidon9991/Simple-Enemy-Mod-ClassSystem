package com.poseidon.sem_classsystem.compat.sbw.ground;

import com.atsuishio.superbwarfare.entity.vehicle.base.VehicleEntity;
import com.atsuishio.superbwarfare.entity.vehicle.utils.VehicleVecUtils;
import com.poseidon.sem_classsystem.compat.sbw.FcpCompat;
import com.poseidon.sem_classsystem.compat.sbw.HullClassifier;
import com.poseidon.sem_classsystem.compat.sbw.MortarSupport;
import com.poseidon.sem_classsystem.compat.sbw.UltimaRatioCompat;
import com.poseidon.sem_classsystem.compat.sbw.UnitCrewAdapter;
import com.poseidon.sem_classsystem.compat.sbw.VehicleCrewCoordinator;
import com.poseidon.sem_classsystem.compat.sbw.VehicleWeapons;
import com.poseidon.sem_classsystem.compat.sbw.naval.NavalNavigator;
import com.poseidon.sem_classsystem.compat.sbw.naval.NavalNodeEvaluator;
import com.poseidon.sem_classsystem.compat.sbw.naval.ShipMotionController;
import com.poseidon.sem_classsystem.config.ClassSystemConfig;
import com.poseidon.sem_classsystem.entity.ai.UnitChunkDutyGoal;
import com.poseidon.sem_classsystem.registry.SemcsRegistries;
import com.poseidon.sem_classsystem.world.DepotSavedData;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.ai.goal.Goal;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import net.nekoyuni.SimpleEnemyMod.entity.ai.orders.OrderType;
import net.nekoyuni.SimpleEnemyMod.entity.unit.PmcUnitEntity;

import javax.annotation.Nullable;
import java.util.EnumSet;
import java.util.UUID;

// Helmsman seat (seat 0) AI for naval hulls (EngineType.SHIP / VehicleType.BOAT).
// Drives ShipMotionController via non-blocking NavalNavigator A* paths, handles Naval Pier
// RTB/docking/queueing, and manages Ultima Ratio Triomphant SSBN dive/surface/evasion states.
public class DriveShipGoal extends Goal {

    public static final String NBT_AMPHIB_DEST = "semcs_amphib_dest";
    public static final String NBT_SUB_SURFACE = "semcs_sub_surface";

    private static final double STANDOFF_MIN = 38.0D;
    private static final double STANDOFF_MAX = 66.0D;
    private static final double STANDOFF_IDEAL = 52.0D;
    private static final int MAX_RTB_DWELL_TICKS = 600;
    private static final int SSBN_EVASION_TICKS = 200;

    private final Mob unit;
    private final NavalNavigator navigator = new NavalNavigator();
    @Nullable
    private VehicleEntity activeVehicle;

    private int dutyRouteIdx = 0;
    private int orbitDir = 1;
    private int orbitFlipCooldown = 0;
    private int decoyCooldown = 0;
    private int serviceDwellTicks = 0;
    private int evasionTicks = 0;
    private float lastSubHp = -1.0F;
    @Nullable
    private Vec3 evasionDest = null;
    private long formCacheTick = Long.MIN_VALUE;
    @Nullable private Vec3 cachedFormOffset = null;
    @Nullable private Vec3 cachedFormDest = null;
    private long ssbnCacheTick = Long.MIN_VALUE;
    @Nullable private VehicleEntity cachedAlliedSsbn = null;
    private int airScanCooldown = 0;
    @Nullable private Entity cachedAirTarget = null;

    public DriveShipGoal(Mob unit) {
        this.unit = unit;
        this.setFlags(EnumSet.of(Flag.MOVE, Flag.LOOK));
    }

    private static void clearMoveInputs(VehicleEntity vehicle) {
        vehicle.setForwardInputDown(false);
        vehicle.setBackInputDown(false);
        vehicle.setLeftInputDown(false);
        vehicle.setRightInputDown(false);
    }

    private static void setDiveInputs(VehicleEntity vehicle, boolean dive, boolean surface) {
        vehicle.setDownInputDown(dive);
        vehicle.setUpInputDown(surface);
    }

    private static void setDriverTurretTarget(VehicleEntity vehicle, String uuid) {
        if (vehicle.hasTurret() && vehicle.getTurretControllerIndex() == 0) {
            vehicle.setAiTurretTargetUUID(uuid);
        }
    }

    @Override
    public boolean canUse() {
        if (!UnitCrewAdapter.canUseVehicles(this.unit)) return false;
        if (!(this.unit.getVehicle() instanceof VehicleEntity vehicle)) return false;
        if (vehicle.isWreck()) return false;
        if (!HullClassifier.isShipHull(vehicle)) return false;
        return vehicle.getSeatIndex(this.unit) == 0;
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
        this.orbitDir = (this.unit.getId() & 1) == 0 ? 1 : -1;
        this.orbitFlipCooldown = 0;
        this.decoyCooldown = 0;
        this.serviceDwellTicks = 0;
        this.evasionTicks = 0;
        this.lastSubHp = -1.0F;
        this.evasionDest = null;
        this.navigator.reset();
        if (this.unit.getVehicle() instanceof VehicleEntity vehicle) {
            this.activeVehicle = vehicle;
            FcpCompat.startEngineNow(vehicle);
            if (!BoardVehicleGoal.hasAssignedVehicle(this.unit)) {
                BoardVehicleGoal.assignVehicle(this.unit, vehicle, 0);
            }
        }
    }

    @Override
    public void stop() {
        VehicleEntity vehicle = this.unit.getVehicle() instanceof VehicleEntity v ? v : this.activeVehicle;
        if (vehicle != null) {
            ShipMotionController.release(vehicle);
            clearMoveInputs(vehicle);
            setDiveInputs(vehicle, false, false);
            setDriverTurretTarget(vehicle, "");
            VehicleCrewCoordinator.setVehicleStatus(vehicle, "");
        }
        this.navigator.reset();
        this.activeVehicle = null;
        this.serviceDwellTicks = 0;
        this.evasionTicks = 0;
        this.lastSubHp = -1.0F;
        this.evasionDest = null;
        this.formCacheTick = Long.MIN_VALUE;
        this.cachedFormOffset = null;
        this.cachedFormDest = null;
        this.ssbnCacheTick = Long.MIN_VALUE;
        this.cachedAlliedSsbn = null;
        this.airScanCooldown = 0;
        this.cachedAirTarget = null;
        UnitCrewAdapter.setInCombat(this.unit, false);
    }

    @Override
    public void tick() {
        if (!(this.unit.getVehicle() instanceof VehicleEntity vehicle)) return;
        this.activeVehicle = vehicle;
        clearMoveInputs(vehicle);

        if (FcpCompat.engineBlocked(vehicle)) {
            FcpCompat.holdEngineStart(vehicle);
        }
        if (this.decoyCooldown > 0) this.decoyCooldown--;
        if (this.orbitFlipCooldown > 0) this.orbitFlipCooldown--;
        if (this.airScanCooldown > 0) this.airScanCooldown--;
        if (vehicle.level() instanceof ServerLevel slRadar && HullClassifier.hasOwnAirRadar(vehicle)) {
            com.poseidon.sem_classsystem.compat.sbw.RadarDatalink.tickAiSbwRadarEmitter(slRadar, vehicle, this.unit);
        }

        OrderType order = (this.unit instanceof PmcUnitEntity pmc) ? pmc.getOrder() : OrderType.FREE_FIRE;
        boolean ceaseFire = order == OrderType.CEASE_FIRE;
        boolean holdPos = order == OrderType.HOLD_POSITION;
        boolean moveOrder = order == OrderType.MOVE_TO_POSITION;
        boolean followOrder = order == OrderType.FOLLOW_COMMANDER
                || order == OrderType.FORM_WEDGE
                || order == OrderType.FORM_COLUMN;
        boolean isSub = UltimaRatioCompat.isTriomphant(vehicle);

        if (this.evasionTicks > 0) {
            this.evasionTicks--;
            if (this.evasionTicks == 0) {
                this.evasionDest = null;
            }
        }

        // Periodic auto-RTB check to nearest allied Naval Pier when hull/power runs low
        if (!holdPos && vehicle.level() instanceof ServerLevel sl
                && vehicle.tickCount % 100 == 0
                && !com.poseidon.sem_classsystem.compat.sbw.air.HeliTransportSupport.hasPlayerPassenger(vehicle)
                && (!isSub || !hasActiveCrewMission(vehicle))) {
            BoardVehicleGoal.tryQueueAutoPierRtb(sl, this.unit, vehicle, 0.45F, 0.20F);
        }

        // Dedicated Naval Pier RTB / docking / queue flow (must run even under HOLD_POSITION, which PARK_AT_DEPOT sets)
        if (vehicle.level() instanceof ServerLevel sl && tickPierParking(sl, vehicle, isSub, ceaseFire)) {
            return;
        }

        // Amphibious beach-landing assault: sail toward shoreline & disembark troops on shallow approach
        if (!isSub && tickAmphibiousAssault(vehicle)) {
            return;
        }

        // Strategic SSBN mode: seat 0 steers & manages depth while seat 1 owns M51 SLBM strikes
        if (isSub) {
            tickSubmarineMode(vehicle, order, ceaseFire, holdPos, moveOrder, followOrder);
            return;
        }

        setDiveInputs(vehicle, false, false);

        Entity target = ceaseFire ? null : resolveTarget(vehicle);
        if (target == null) {
            UnitCrewAdapter.setInCombat(this.unit, false);
            setDriverTurretTarget(vehicle, "");
            BlockPos fieldSpot = BoardVehicleGoal.getParkFieldSpot(this.unit);
            if (fieldSpot != null) {
                Vec3 dest = new Vec3(fieldSpot.getX() + 0.5D, vehicle.getY(), fieldSpot.getZ() + 0.5D);
                if (horizDistSq(vehicle.position(), dest) > 9.0D * 9.0D) {
                    this.serviceDwellTicks = 0;
                    VehicleCrewCoordinator.setVehicleStatus(vehicle, "SAILING");
                    this.navigator.sailToward(vehicle, dest, 0.85D);
                } else {
                    NavalNavigator.holdStation(vehicle);
                    VehicleCrewCoordinator.setVehicleStatus(vehicle, "MOORED");
                    this.serviceDwellTicks++;
                    if (this.serviceDwellTicks >= 15) {
                        this.serviceDwellTicks = 0;
                        BoardVehicleGoal.clearParkFieldSpot(this.unit);
                        if (!com.poseidon.sem_classsystem.compat.sbw.air.HeliTransportSupport.hasPlayerPassenger(vehicle)) {
                            dismountShipCrewAtSpot(vehicle);
                        }
                    }
                }
                return;
            }
            if (holdPos) {
                NavalNavigator.holdStation(vehicle);
                VehicleCrewCoordinator.setVehicleStatus(vehicle, "HOLD");
                return;
            }
            tickIdleNavigation(vehicle, order, false);
            return;
        }

        UnitCrewAdapter.setInCombat(this.unit, true);

        float hpFrac = vehicle.getMaxHealth() > 0.0F ? vehicle.getHealth() / vehicle.getMaxHealth() : 1.0F;
        if (this.decoyCooldown <= 0
                && (VehicleWeapons.hasIncomingGroundMissileThreat(vehicle, this.unit) || hpFrac < 0.55F)
                && VehicleWeapons.tryReleaseDecoy(vehicle)) {
            this.decoyCooldown = 140;
        }

        if (holdPos) {
            NavalNavigator.holdStation(vehicle);
            VehicleCrewCoordinator.setVehicleStatus(vehicle, "COMBAT");
        } else if (moveOrder && this.unit instanceof PmcUnitEntity pmc) {
            Vec3 dest = pmc.getMoveToTarget();
            if (dest != null && dest.lengthSqr() > 1.0E-4D) {
                Vec3 spaced = applyShipFormationOffset(vehicle, dest);
                if (horizDistSq(vehicle.position(), spaced) > 10.0D * 10.0D) {
                    VehicleCrewCoordinator.setVehicleStatus(vehicle, "SAILING");
                    this.navigator.sailToward(vehicle, spaced, 0.92D);
                } else {
                    NavalNavigator.holdStation(vehicle);
                    VehicleCrewCoordinator.setVehicleStatus(vehicle, "COMBAT");
                }
            } else {
                VehicleCrewCoordinator.setVehicleStatus(vehicle, "COMBAT");
                maneuverCombatStandoff(vehicle, target);
            }
        } else if (followOrder && this.unit instanceof PmcUnitEntity pmc) {
            UUID ownerId = pmc.getOwnerUUID();
            Player owner = ownerId != null ? vehicle.level().getPlayerByUUID(ownerId) : null;
            double standoff = 22.0D + (Math.abs(vehicle.getId()) % 3) * 10.0D;
            if (owner != null && owner.isAlive()
                    && vehicle.distanceToSqr(owner) > (standoff + 16.0D) * (standoff + 16.0D)) {
                VehicleCrewCoordinator.setVehicleStatus(vehicle, "SAILING");
                this.navigator.sailToward(vehicle, applyShipFormationOffset(vehicle, owner.position()), 0.92D);
            } else {
                VehicleCrewCoordinator.setVehicleStatus(vehicle, "COMBAT");
                maneuverCombatStandoff(vehicle, target);
            }
        } else {
            VehicleCrewCoordinator.setVehicleStatus(vehicle, "COMBAT");
            maneuverCombatStandoff(vehicle, target);
        }

        operateDriverWeapons(vehicle, target);
    }

    private boolean tickPierParking(ServerLevel sl, VehicleEntity vehicle, boolean isSub, boolean ceaseFire) {
        BlockPos parkPos = BoardVehicleGoal.getParkDepot(this.unit);
        BlockPos queuePos = BoardVehicleGoal.getDepotQueuePos(this.unit);
        if (parkPos == null && queuePos == null) {
            this.serviceDwellTicks = 0;
            return false;
        }

        if (isSub) {
            double subH = VehicleVecUtils.getSubmergedHeight(vehicle);
            setDiveInputs(vehicle, false, subH > 5.25D);
        } else {
            setDiveInputs(vehicle, false, false);
        }

        if (parkPos == null) {
            if (sl.isLoaded(queuePos) && !sl.getBlockState(queuePos).is(SemcsRegistries.NAVAL_PIER.get())) {
                BoardVehicleGoal.clearParkDepot(this.unit);
                this.serviceDwellTicks = 0;
                return false;
            }
            boolean wasRtb = BoardVehicleGoal.isDepotRtb(this.unit);
            if (vehicle.tickCount % 20 == 0) {
                UUID owner = UnitCrewAdapter.getOwnerUuid(this.unit);
                BlockPos free = BoardVehicleGoal.isPadFreeFor(sl, queuePos, vehicle)
                        ? queuePos
                        : DepotSavedData.get(sl).findNearestFreeForKind(
                                sl, vehicle.blockPosition(), 512.0D, owner, DepotSavedData.KIND_PIER,
                                pad -> BoardVehicleGoal.isPadFreeFor(sl, pad, vehicle), false);
                if (free != null) {
                    if (wasRtb) {
                        BoardVehicleGoal.setDepotRtb(this.unit, free);
                    } else {
                        BoardVehicleGoal.setParkDepot(this.unit, free);
                    }
                    parkPos = free;
                }
            }
            if (parkPos == null) {
                Vec3 stage = computePierWaitPoint(sl, queuePos, vehicle);
                if (horizDistSq(vehicle.position(), stage) > 12.0D * 12.0D) {
                    this.navigator.sailToward(vehicle, stage, 0.72D);
                } else {
                    NavalNavigator.holdStation(vehicle);
                }
                VehicleCrewCoordinator.setVehicleStatus(vehicle, "WAIT PIER");
                UnitCrewAdapter.setInCombat(this.unit, false);
                return true;
            }
        }

        if (sl.isLoaded(parkPos) && !sl.getBlockState(parkPos).is(SemcsRegistries.NAVAL_PIER.get())) {
            BoardVehicleGoal.clearParkDepot(this.unit);
            this.serviceDwellTicks = 0;
            return false;
        }

        Vec3 berth = NavalNodeEvaluator.findDockBerth(sl, parkPos, vehicle);
        if (berth == null) {
            berth = Vec3.atCenterOf(parkPos);
        }
        double dockRad = isSub ? 14.0D : 7.5D;
        if (horizDistSq(vehicle.position(), berth) > dockRad * dockRad) {
            this.serviceDwellTicks = 0;
            this.navigator.sailToward(vehicle, berth, 0.80D);
            VehicleCrewCoordinator.setVehicleStatus(vehicle, "RTB PIER");
            if (!isSub && !ceaseFire) {
                Entity threat = resolveTarget(vehicle);
                if (threat != null) {
                    UnitCrewAdapter.setInCombat(this.unit, true);
                    operateDriverWeapons(vehicle, threat);
                } else {
                    UnitCrewAdapter.setInCombat(this.unit, false);
                    setDriverTurretTarget(vehicle, "");
                }
            } else {
                UnitCrewAdapter.setInCombat(this.unit, false);
                setDriverTurretTarget(vehicle, "");
            }
            return true;
        }

        NavalNavigator.holdStation(vehicle);
        UnitCrewAdapter.setInCombat(this.unit, false);
        setDriverTurretTarget(vehicle, "");
        VehicleCrewCoordinator.setVehicleStatus(vehicle, "DOCKED");
        this.serviceDwellTicks++;
        if (BoardVehicleGoal.isDepotRtb(this.unit)) {
            boolean toppedOff = !VehicleWeapons.needsDepotResupply(vehicle, 0.90F, 0.85F);
            if (toppedOff || this.serviceDwellTicks >= MAX_RTB_DWELL_TICKS) {
                this.serviceDwellTicks = 0;
                BoardVehicleGoal.clearParkDepot(this.unit);
                if (!toppedOff) {
                    BoardVehicleGoal.markRtbCooldown(this.unit, sl.getGameTime() + 400L);
                }
            }
        } else {
            // Explicit "Park at Pier": top up briefly, then dismount crew cleanly onto the pier deck!
            boolean toppedOff = !VehicleWeapons.needsDepotResupply(vehicle, 0.90F, 0.85F);
            if (this.serviceDwellTicks >= 25 || (this.serviceDwellTicks >= 15 && toppedOff)) {
                this.serviceDwellTicks = 0;
                BoardVehicleGoal.clearParkDepot(this.unit);
                if (!com.poseidon.sem_classsystem.compat.sbw.air.HeliTransportSupport.hasPlayerPassenger(vehicle)) {
                    Vec3 pierStand = Vec3.atBottomCenterOf(parkPos).add(0.0D, 1.05D, 0.0D);
                    for (Entity p : new java.util.ArrayList<>(vehicle.getPassengers())) {
                        if (p instanceof Mob mob && UnitCrewAdapter.isCrewCapable(mob)) {
                            BoardVehicleGoal.clearVehicle(mob);
                            BoardVehicleGoal.rememberParkedVehicle(mob, vehicle);
                            mob.stopRiding();
                            mob.teleportTo(pierStand.x, pierStand.y, pierStand.z);
                            if (mob instanceof PmcUnitEntity pmc && pmc.getOrder() != OrderType.CEASE_FIRE) {
                                pmc.setOrder(OrderType.HOLD_POSITION);
                            }
                        }
                    }
                } else if (this.unit instanceof PmcUnitEntity pmc && pmc.getOrder() != OrderType.CEASE_FIRE) {
                    pmc.setOrder(OrderType.HOLD_POSITION);
                }
            }
        }
        return true;
    }

    private void tickSubmarineMode(VehicleEntity vehicle, OrderType order,
                                   boolean ceaseFire, boolean holdPos, boolean moveOrder, boolean followOrder) {
        setDriverTurretTarget(vehicle, "");
        float hpFrac = vehicle.getMaxHealth() > 0.0F ? vehicle.getHealth() / vehicle.getMaxHealth() : 1.0F;
        double subH = VehicleVecUtils.getSubmergedHeight(vehicle);
        BlockPos.MutableBlockPos m = new BlockPos.MutableBlockPos();
        int waterDepth = NavalNodeEvaluator.waterDepthAt(
                vehicle.level(), Mth.floor(vehicle.getX()), Mth.floor(vehicle.getY()), Mth.floor(vehicle.getZ()), m);
        boolean hasMission = !ceaseFire && hasActiveCrewMission(vehicle);

        float curHp = vehicle.getHealth();
        boolean tookDamage = this.lastSubHp >= 0.0F && curHp < this.lastSubHp - 0.5F;
        this.lastSubHp = curHp;

        if (this.decoyCooldown <= 0
                && (tookDamage || VehicleWeapons.hasIncomingGroundMissileThreat(vehicle, this.unit) || hpFrac < 0.70F)
                && VehicleWeapons.tryReleaseDecoy(vehicle)) {
            this.decoyCooldown = 140;
        }

        // Trigger crash-dive & relocation ONLY when actually taking hits or missile threat (not static HP!)
        boolean underMissile = VehicleWeapons.hasIncomingGroundMissileThreat(vehicle, this.unit);
        if (tookDamage || underMissile) {
            if (this.evasionTicks <= 0 || this.evasionDest == null) {
                this.evasionTicks = SSBN_EVASION_TICKS;
                if (vehicle.level() instanceof ServerLevel sl) {
                    UUID owner = UnitCrewAdapter.getOwnerUuid(this.unit);
                    if (owner != null) {
                        com.poseidon.sem_classsystem.world.AlertFeed.push(
                                sl, owner, "ssbn_evade_" + vehicle.getUUID(), 400L,
                                "[NAVAL] SSBN " + vehicle.getDisplayName().getString()
                                        + " taking fire — crash-diving (" + Math.round(hpFrac * 100.0F) + "% HP)");
                    }
                }
                BlockPos evade = NavalNodeEvaluator.findOpenWaterSpawn(
                        vehicle.level(), vehicle.blockPosition(), 96, 10);
                if (evade != null && horizDistSq(vehicle.position(), Vec3.atCenterOf(evade)) > 24.0D * 24.0D) {
                    this.evasionDest = Vec3.atCenterOf(evade);
                } else {
                    double ang = (this.unit.getId() * 1.7D + vehicle.tickCount * 0.1D) % (Math.PI * 2.0D);
                    this.evasionDest = vehicle.position().add(Math.cos(ang) * 80.0D, 0.0D, Math.sin(ang) * 80.0D);
                }
            }
        }

        if (this.evasionTicks > 0 && this.evasionDest != null && !holdPos) {
            UnitCrewAdapter.setInCombat(this.unit, true);
            boolean diveDeep = waterDepth >= 11 && subH < 10.0D;
            boolean riseShallow = waterDepth < 9 && subH > 5.25D;
            setDiveInputs(vehicle, diveDeep, riseShallow);
            if (horizDistSq(vehicle.position(), this.evasionDest) > 16.0D * 16.0D) {
                this.navigator.sailToward(vehicle, this.evasionDest, 1.0D);
            } else {
                NavalNavigator.holdStation(vehicle);
            }
            VehicleCrewCoordinator.setVehicleStatus(vehicle, "EVADING");
            return;
        }

        // Shallow water safety: surface so the hull doesn't scrape the seabed
        boolean forceSurface = UnitCrewAdapter.data(this.unit).getBoolean(NBT_SUB_SURFACE);
        if (waterDepth < 9 || forceSurface) {
            setDiveInputs(vehicle, false, subH > 5.25D);
        } else {
            setDiveInputs(vehicle, subH < 7.5D, false);
        }

        if (hasMission) {
            UnitCrewAdapter.setInCombat(this.unit, true);
            NavalNavigator.holdStation(vehicle);
            VehicleCrewCoordinator.setVehicleStatus(vehicle, forceSurface ? "SLBM SURF" : "SLBM READY");
            return;
        }

        UnitCrewAdapter.setInCombat(this.unit, false);
        BlockPos fieldSpot = BoardVehicleGoal.getParkFieldSpot(this.unit);
        if (fieldSpot != null) {
            Vec3 dest = new Vec3(fieldSpot.getX() + 0.5D, vehicle.getY(), fieldSpot.getZ() + 0.5D);
            if (horizDistSq(vehicle.position(), dest) > 14.0D * 14.0D) {
                this.serviceDwellTicks = 0;
                this.navigator.sailToward(vehicle, dest, 0.78D);
                VehicleCrewCoordinator.setVehicleStatus(vehicle, "SAILING");
            } else {
                NavalNavigator.holdStation(vehicle);
                VehicleCrewCoordinator.setVehicleStatus(vehicle, "MOORED");
                this.serviceDwellTicks++;
                if (this.serviceDwellTicks >= 15) {
                    this.serviceDwellTicks = 0;
                    BoardVehicleGoal.clearParkFieldSpot(this.unit);
                    if (!com.poseidon.sem_classsystem.compat.sbw.air.HeliTransportSupport.hasPlayerPassenger(vehicle)) {
                        dismountShipCrewAtSpot(vehicle);
                    }
                }
            }
            return;
        }
        if (holdPos) {
            NavalNavigator.holdStation(vehicle);
            VehicleCrewCoordinator.setVehicleStatus(vehicle, forceSurface ? "SURFACED" : "HOLD");
            return;
        }
        if (moveOrder || followOrder) {
            tickIdleNavigation(vehicle, order, true);
            return;
        }
        tickIdleNavigation(vehicle, order, true);
    }

    private void dismountShipCrewAtSpot(VehicleEntity vehicle) {
        for (Entity p : new java.util.ArrayList<>(vehicle.getPassengers())) {
            if (p instanceof Mob mob && UnitCrewAdapter.isCrewCapable(mob)) {
                BoardVehicleGoal.clearVehicle(mob);
                BoardVehicleGoal.rememberParkedVehicle(mob, vehicle);
                mob.stopRiding();
                if (mob instanceof PmcUnitEntity pmc && pmc.getOrder() != OrderType.CEASE_FIRE) {
                    pmc.setOrder(OrderType.HOLD_POSITION);
                }
            }
        }
    }

    private void maneuverCombatStandoff(VehicleEntity vehicle, Entity target) {
        Vec3 toTarget = target.position().subtract(vehicle.position());
        double dist = Math.hypot(toTarget.x, toTarget.z);
        double nx = dist > 1.0E-4D ? toTarget.x / dist : 1.0D;
        double nz = dist > 1.0E-4D ? toTarget.z / dist : 0.0D;
        double tanX = -nz * this.orbitDir;
        double tanZ = nx * this.orbitDir;

        double radial;
        double tangent;
        if (dist > STANDOFF_MAX) {
            radial = 0.80D;
            tangent = 0.60D;
        } else if (dist < STANDOFF_MIN) {
            radial = -0.65D;
            tangent = 0.75D;
        } else {
            radial = Mth.clamp((dist - STANDOFF_IDEAL) / 28.0D, -0.45D, 0.45D);
            tangent = 1.0D;
        }

        double vx = nx * radial + tanX * tangent;
        double vz = nz * radial + tanZ * tangent;
        double vLen = Math.hypot(vx, vz);
        if (vLen < 1.0E-4D) {
            vx = tanX;
            vz = tanZ;
        } else {
            vx /= vLen;
            vz /= vLen;
        }

        Level level = vehicle.level();
        NavalNodeEvaluator.HullProfile prof = NavalNodeEvaluator.profileOf(vehicle);
        BlockPos.MutableBlockPos m = new BlockPos.MutableBlockPos();
        int refY = Mth.floor(vehicle.getY());
        boolean fwdBlocked = isHeadingBlocked(level, vehicle, vx, vz, refY, prof, m);
        if (fwdBlocked && this.orbitFlipCooldown <= 0) {
            double altVx = nx * radial - tanX * tangent;
            double altVz = nz * radial - tanZ * tangent;
            double altLen = Math.hypot(altVx, altVz);
            if (altLen > 1.0E-4D) {
                altVx /= altLen;
                altVz /= altLen;
                if (!isHeadingBlocked(level, vehicle, altVx, altVz, refY, prof, m)) {
                    this.orbitDir = -this.orbitDir;
                    this.orbitFlipCooldown = 40;
                    vx = altVx;
                    vz = altVz;
                    fwdBlocked = false;
                }
            }
        }

        Vec3 aimPoint = vehicle.position().add(vx * 28.0D, 0.0D, vz * 28.0D);
        if (fwdBlocked || dist > STANDOFF_MAX + 24.0D) {
            this.navigator.sailToward(vehicle, aimPoint, 0.90D);
        } else {
            NavalNavigator.steerDirect(vehicle, aimPoint, 0.90D);
        }
    }

    private static boolean isHeadingBlocked(Level level, VehicleEntity ship, double ux, double uz,
                                            int refY, NavalNodeEvaluator.HullProfile prof,
                                            BlockPos.MutableBlockPos m) {
        for (double d : new double[]{14.0D, 24.0D}) {
            int bx = Mth.floor(ship.getX() + ux * d);
            int bz = Mth.floor(ship.getZ() + uz * d);
            if (NavalNodeEvaluator.cellMalus(level, bx, refY, bz, prof, m) < 0.0F) {
                return true;
            }
        }
        return false;
    }

    private void operateDriverWeapons(VehicleEntity vehicle, Entity target) {
        if (UltimaRatioCompat.isTriomphant(vehicle)) return;
        if (!VehicleWeapons.seatHasWeapon(vehicle, 0)) return;
        // Keep driver/helm weapons aimed & firing, and lock airborne contacts on radar map intel
        Entity aimTarget = target.getVehicle() != null ? target.getVehicle() : target;
        setDriverTurretTarget(vehicle, aimTarget.getStringUUID());
        if (vehicle.level() instanceof ServerLevel sl
                && com.poseidon.sem_classsystem.compat.sbw.RadarDatalink.isAirRadarContact(aimTarget)) {
            com.poseidon.sem_classsystem.compat.sbw.RadarDatalink.recordLockedTarget(
                    sl, UnitCrewAdapter.getOwnerUuid(this.unit), aimTarget);
        }
        if (!VehicleWeapons.controlsVehicleWeapon(this.unit)) return;

        int slotRole = VehicleWeapons.selectWeaponForEntity(vehicle, 0, target, this.unit);
        if (slotRole == VehicleWeapons.UNCLASSIFIED) return;

        double coneDeg = slotRole == VehicleWeapons.WEAPON_SPECIAL ? 14.0D : 10.0D;
        VehicleWeapons.tryAiFireAtEntity(vehicle, this.unit, target, coneDeg);
    }

    private void tickIdleNavigation(VehicleEntity vehicle, OrderType order, boolean isSub) {
        if (!(this.unit instanceof PmcUnitEntity pmc)) {
            NavalNavigator.holdStation(vehicle);
            VehicleCrewCoordinator.setVehicleStatus(vehicle, "HOLD");
            return;
        }

        double reachRad = isSub ? 16.0D : 10.0D;
        int mode = UnitChunkDutyGoal.dutyOf(pmc);
        if (mode != 0 && isSameDutyDimension(pmc, vehicle)) {
            if (mode == UnitChunkDutyGoal.DUTY_ROUTE) {
                long[] route = UnitChunkDutyGoal.dutyRoute(pmc);
                if (route.length > 0) {
                    var tag = pmc.getPersistentData();
                    int idx = tag.contains("semcs_route_idx") ? tag.getInt("semcs_route_idx") : this.dutyRouteIdx;
                    if (idx < 0 || idx >= route.length) idx = 0;
                    BlockPos wp = BlockPos.of(route[idx]);
                    Vec3 dest = new Vec3(wp.getX() + 0.5D, vehicle.getY(), wp.getZ() + 0.5D);
                    if (horizDistSq(vehicle.position(), dest) <= reachRad * reachRad) {
                        idx = (idx + 1) % route.length;
                        wp = BlockPos.of(route[idx]);
                        dest = new Vec3(wp.getX() + 0.5D, vehicle.getY(), wp.getZ() + 0.5D);
                    }
                    this.dutyRouteIdx = idx;
                    tag.putInt("semcs_route_idx", idx);
                    VehicleCrewCoordinator.setVehicleStatus(vehicle, "PATROL");
                    this.navigator.sailToward(vehicle, dest, isSub ? 0.72D : 0.85D);
                    return;
                }
            } else if (mode == UnitChunkDutyGoal.DUTY_GUARD || mode == UnitChunkDutyGoal.DUTY_PATROL) {
                long[] chunks = UnitChunkDutyGoal.dutyChunks(pmc);
                int cx = UnitChunkDutyGoal.dutyChunkX(pmc);
                int cz = UnitChunkDutyGoal.dutyChunkZ(pmc);
                if (chunks.length > 0) {
                    int cIdx = (int) ((vehicle.level().getGameTime() / 240L) % chunks.length);
                    ChunkPos cp = new ChunkPos(chunks[cIdx]);
                    cx = cp.x;
                    cz = cp.z;
                }
                double gx = cx * 16.0D + 8.0D;
                double gz = cz * 16.0D + 8.0D;
                if (mode == UnitChunkDutyGoal.DUTY_PATROL && chunks.length <= 1) {
                    int corner = (int) ((vehicle.level().getGameTime() / 180L) % 4L);
                    gx += (corner == 0 || corner == 3) ? -12.0D : 12.0D;
                    gz += (corner < 2) ? -12.0D : 12.0D;
                }
                Vec3 goal = new Vec3(gx, vehicle.getY(), gz);
                if (horizDistSq(vehicle.position(), goal) > (reachRad + 2.0D) * (reachRad + 2.0D)) {
                    VehicleCrewCoordinator.setVehicleStatus(vehicle, "PATROL");
                    this.navigator.sailToward(vehicle, goal, isSub ? 0.70D : 0.82D);
                    return;
                }
                NavalNavigator.holdStation(vehicle);
                VehicleCrewCoordinator.setVehicleStatus(vehicle,
                        mode == UnitChunkDutyGoal.DUTY_PATROL ? "PATROL" : "HOLD");
                return;
            }
        }

        if (order == OrderType.MOVE_TO_POSITION) {
            Vec3 dest = pmc.getMoveToTarget();
            if (dest != null && dest.lengthSqr() > 1.0E-4D) {
                Vec3 spaced = applyShipFormationOffset(vehicle, dest);
                if (horizDistSq(vehicle.position(), spaced) > reachRad * reachRad) {
                    VehicleCrewCoordinator.setVehicleStatus(vehicle, "SAILING");
                    this.navigator.sailToward(vehicle, spaced, isSub ? 0.78D : 0.90D);
                    return;
                }
            }
        } else if (order == OrderType.FOLLOW_COMMANDER
                || order == OrderType.FORM_WEDGE
                || order == OrderType.FORM_COLUMN) {
            UUID ownerId = pmc.getOwnerUUID();
            Player owner = ownerId != null ? vehicle.level().getPlayerByUUID(ownerId) : null;
            if (owner != null && owner.isAlive() && owner.getVehicle() != vehicle) {
                double standoff = (isSub ? 38.0D : 22.0D) + (Math.abs(vehicle.getId()) % 3) * 10.0D;
                if (vehicle.distanceToSqr(owner) > standoff * standoff) {
                    VehicleCrewCoordinator.setVehicleStatus(vehicle, "SAILING");
                    this.navigator.sailToward(vehicle, applyShipFormationOffset(vehicle, owner.position()),
                            isSub ? 0.78D : 0.90D);
                    return;
                }
            }
        }

        NavalNavigator.holdStation(vehicle);
        boolean surf = UnitCrewAdapter.data(this.unit).getBoolean(NBT_SUB_SURFACE);
        VehicleCrewCoordinator.setVehicleStatus(vehicle, isSub ? (surf ? "SURFACED" : "SUBMERGED") : "HOLD");
    }

    private boolean tickAmphibiousAssault(VehicleEntity vehicle) {
        var tag = UnitCrewAdapter.data(this.unit);
        if (!tag.contains(NBT_AMPHIB_DEST)) return false;
        BlockPos target = BlockPos.of(tag.getLong(NBT_AMPHIB_DEST));
        Vec3 dest = new Vec3(target.getX() + 0.5D, vehicle.getY(), target.getZ() + 0.5D);
        BlockPos.MutableBlockPos m = new BlockPos.MutableBlockPos();
        int depthHere = NavalNodeEvaluator.waterDepthAt(
                vehicle.level(), Mth.floor(vehicle.getX()), Mth.floor(vehicle.getY()), Mth.floor(vehicle.getZ()), m);
        double dSq = horizDistSq(vehicle.position(), dest);
        boolean closeToShore = dSq <= 16.0D * 16.0D || (dSq <= 32.0D * 32.0D && depthHere <= 1);
        if (!closeToShore) {
            setDiveInputs(vehicle, false, false);
            this.navigator.sailToward(vehicle, dest, 0.95D);
            VehicleCrewCoordinator.setVehicleStatus(vehicle, "BEACH RUN");
            return true;
        }
        NavalNavigator.holdStation(vehicle);
        java.util.List<Entity> passengers = new java.util.ArrayList<>(vehicle.getPassengers());
        Vec3 stormPt = Vec3.atBottomCenterOf(target);
        for (Entity p : passengers) {
            if (p == this.unit || !(p instanceof Mob troop) || !troop.isAlive()) continue;
            BoardVehicleGoal.clearVehicle(troop);
            troop.stopRiding();
            if (troop instanceof PmcUnitEntity pmc) {
                pmc.setMoveToTarget(stormPt);
                pmc.setOrder(OrderType.MOVE_TO_POSITION);
            }
        }
        tag.remove(NBT_AMPHIB_DEST);
        VehicleCrewCoordinator.setVehicleStatus(vehicle, "MOORED");
        return true;
    }

    private static Vec3 computePierWaitPoint(ServerLevel sl, BlockPos pierPos, VehicleEntity ship) {
        Vec3 berth = NavalNodeEvaluator.findDockBerth(sl, pierPos, ship);
        Vec3 base = berth != null ? berth : Vec3.atCenterOf(pierPos);
        double dx = base.x - (pierPos.getX() + 0.5D);
        double dz = base.z - (pierPos.getZ() + 0.5D);
        double len = Math.hypot(dx, dz);
        if (len > 0.1D) {
            double extra = UltimaRatioCompat.isTriomphant(ship) ? 28.0D : 16.0D;
            return base.add((dx / len) * extra, 0.0D, (dz / len) * extra);
        }
        return BoardVehicleGoal.depotStagingPoint(pierPos, ship, 22.0D);
    }

    private static boolean hasActiveCrewMission(VehicleEntity vehicle) {
        for (Entity p : vehicle.getPassengers()) {
            if (p instanceof Mob m && m.isAlive() && MortarSupport.getActiveFireMission(m) != null) {
                return true;
            }
        }
        return false;
    }

    private Vec3 applyShipFormationOffset(VehicleEntity self, Vec3 dest) {
        long now = self.level().getGameTime();
        if (this.cachedFormOffset != null && this.cachedFormDest != null
                && (now - this.formCacheTick) < 12L
                && this.cachedFormDest.distanceToSqr(dest) <= 4.0D) {
            return this.cachedFormOffset;
        }
        this.formCacheTick = now;
        this.cachedFormDest = dest;
        // Naval escort screen: only form around an allied SSBN when dest is already near the SSBN
        // (never hijack explicit Move/Follow orders sailing away from the SSBN!).
        if (!UltimaRatioCompat.isTriomphant(self)) {
            VehicleEntity ssbn = findNearbyAlliedSsbn(self);
            if (ssbn != null && horizDistSq(dest, ssbn.position()) <= 48.0D * 48.0D) {
                double yawRad = Math.toRadians(ssbn.getYRot());
                double fwdX = -Math.sin(yawRad);
                double fwdZ = Math.cos(yawRad);
                double rightX = Math.cos(yawRad);
                double rightZ = Math.sin(yawRad);
                double side = (self.getId() & 1) == 0 ? 1.0D : -1.0D;
                this.cachedFormOffset = ssbn.position().add(fwdX * 28.0D + rightX * (32.0D * side), 0.0D,
                        fwdZ * 28.0D + rightZ * (32.0D * side));
                return this.cachedFormOffset;
            }
        }
        double spacing = UltimaRatioCompat.isTriomphant(self) ? 24.0D : 12.0D;
        double toX = dest.x - self.getX();
        double toZ = dest.z - self.getZ();
        double distSq = toX * toX + toZ * toZ;
        if (distSq <= (spacing * 2.0D) * (spacing * 2.0D)) {
            AABB nearDest = new AABB(dest.x - spacing, dest.y - 6.0D, dest.z - spacing,
                    dest.x + spacing, dest.y + 6.0D, dest.z + spacing);
            boolean crowded = !self.level().getEntitiesOfClass(VehicleEntity.class, nearDest,
                    other -> other != self && other.isAlive() && !other.isWreck()
                            && HullClassifier.isShipHull(other)).isEmpty();
            if (crowded) {
                double ang = (self.getId() * 2.399963229728653D) % (Math.PI * 2.0D);
                this.cachedFormOffset = dest.add(Math.cos(ang) * spacing, 0.0D, Math.sin(ang) * spacing);
                return this.cachedFormOffset;
            }
        }
        if (distSq <= spacing * spacing) {
            this.cachedFormOffset = dest;
            return dest;
        }
        boolean nearOther = !self.level().getEntitiesOfClass(VehicleEntity.class,
                self.getBoundingBox().inflate(spacing * 1.6D, 8.0D, spacing * 1.6D),
                other -> other != self && other.isAlive() && !other.isWreck()
                        && HullClassifier.isShipHull(other)).isEmpty();
        if (!nearOther) {
            this.cachedFormOffset = dest;
            return dest;
        }
        double dist = Math.sqrt(distSq);
        double perpX = -toZ / dist;
        double perpZ = toX / dist;
        int slot = Math.floorMod(self.getId(), 5);
        double lateral = switch (slot) {
            case 0 -> 0.0D;
            case 1 -> spacing;
            case 2 -> -spacing;
            case 3 -> spacing * 1.4D;
            default -> -spacing * 1.4D;
        };
        this.cachedFormOffset = dest.add(perpX * lateral, 0.0D, perpZ * lateral);
        return this.cachedFormOffset;
    }

    @Nullable
    private VehicleEntity findNearbyAlliedSsbn(VehicleEntity self) {
        long now = self.level().getGameTime();
        if ((now - this.ssbnCacheTick) < 15L) {
            if (this.cachedAlliedSsbn != null && this.cachedAlliedSsbn.isAlive() && !this.cachedAlliedSsbn.isWreck()) {
                return this.cachedAlliedSsbn;
            }
            return null;
        }
        this.ssbnCacheTick = now;
        this.cachedAlliedSsbn = null;
        Entity selfCap = self.getFirstPassenger();
        if (!(selfCap instanceof Mob selfMob)) return null;
        for (VehicleEntity other : self.level().getEntitiesOfClass(VehicleEntity.class,
                self.getBoundingBox().inflate(160.0D, 32.0D, 160.0D),
                v -> v != self && v.isAlive() && !v.isWreck() && UltimaRatioCompat.isTriomphant(v))) {
            Entity otherCap = other.getFirstPassenger();
            if (otherCap instanceof Mob otherMob && UnitCrewAdapter.isAllied(selfMob, otherMob)) {
                this.cachedAlliedSsbn = other;
                return other;
            }
        }
        return null;
    }

    @Nullable
    private Entity resolveTarget(VehicleEntity vehicle) {
        Entity des = VehicleCrewCoordinator.resolveDesignatedTargetEntity(vehicle, this.unit);
        if (des != null) return des;
        // Warship air defense + RadarDatalink cueing so ships intercept jets, helis, and drones beyond 96m
        if (HullClassifier.hasOwnAirRadar(vehicle) || HullClassifier.isAirDefense(vehicle)) {
            if (this.airScanCooldown <= 0) {
                this.airScanCooldown = 10;
                double aaRange = Math.max(VehicleWeapons.computeAaEngageRange(vehicle),
                        ClassSystemConfig.sbwAaRange());
                this.cachedAirTarget = VehicleWeapons.resolveAirDefenseTarget(
                        vehicle, this.unit, aaRange, this.cachedAirTarget);
            }
            if (this.cachedAirTarget != null
                    && VehicleWeapons.isValidAirDefenseTarget(this.unit, this.cachedAirTarget)
                    && VehicleWeapons.isAirEntity(this.cachedAirTarget)) {
                return this.cachedAirTarget;
            }
        }
        double range = Math.max(96.0D, ClassSystemConfig.sbwAtEngageRange());
        return VehicleCrewCoordinator.resolvePrimaryTarget(vehicle, this.unit, range, false);
    }

    private static boolean isSameDutyDimension(PmcUnitEntity pmc, VehicleEntity vehicle) {
        String dutyDim = pmc.getPersistentData().getString("semcs_duty_dim");
        return dutyDim.isEmpty() || dutyDim.equals(vehicle.level().dimension().location().toString());
    }

    private static double horizDistSq(Vec3 a, Vec3 b) {
        double dx = a.x - b.x;
        double dz = a.z - b.z;
        return dx * dx + dz * dz;
    }
}
