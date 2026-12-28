package com.poseidon.sem_classsystem.compat.sbw.air;

import com.atsuishio.superbwarfare.entity.vehicle.base.VehicleEntity;
import com.poseidon.sem_classsystem.compat.sbw.FcpCompat;
import com.poseidon.sem_classsystem.compat.sbw.HullClassifier;
import com.poseidon.sem_classsystem.compat.sbw.UnitCrewAdapter;
import com.poseidon.sem_classsystem.compat.sbw.VehicleCrewCoordinator;
import com.poseidon.sem_classsystem.compat.sbw.VehicleWeapons;
import com.poseidon.sem_classsystem.compat.sbw.ground.BoardVehicleGoal;
import com.poseidon.sem_classsystem.config.ClassSystemConfig;
import com.poseidon.sem_classsystem.entity.ai.UnitChunkDutyGoal;
import com.poseidon.sem_classsystem.registry.SemcsRegistries;
import net.minecraft.core.BlockPos;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.ai.goal.Goal;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.phys.Vec3;
import net.nekoyuni.SimpleEnemyMod.entity.ai.orders.OrderType;
import net.nekoyuni.SimpleEnemyMod.entity.unit.PmcUnitEntity;

import javax.annotation.Nullable;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.List;
import java.util.UUID;

// Pilot AI goal (seat 0) for Superb Warfare / FCP 2.0+ helicopters:
// - Starts grounded PMC helicopters PARKED (no endless circling).
// - Smart auto-land after 15s idle hover (configurable), or explicit Land Here / Park Depot orders.
// - Smooth 3D terrain, tree, water, and cliff avoidance along lookahead legs.
// - Combat AI adapts by armament: steady hover standoff for turrets/missiles, nose-aimed rocket/gun passes.
// - Transport helis smartly choose clear flat LZ landings or 10m fast-rope insertion over obstructed terrain.
public class DriveHelicopterGoal extends Goal {

    private static final String NBT_HELI_PARKED = "semcs_heli_parked";
    private static final String NBT_HELI_LAND_POS = "semcs_heli_land_pos";
    private static final String NBT_HELI_TAKEOFF = "semcs_heli_takeoff";
    private static final String NBT_HELI_UNLOAD = "semcs_heli_unload";
    private static final String NBT_HELI_ORDER_SEQ = "semcs_heli_order_seq";

    private static final double MIN_LAND_HEIGHT_MARGIN = 0.45D;

    private final Mob unit;
    private final List<HeliTransportSupport.RopeSlide> activeRopes = new ArrayList<>();
    @Nullable
    private VehicleEntity activeVehicle;

    private int idleHoverTicks = 0;
    private int parkDwellTicks = 0;
    private int depotTotalTicks = 0;
    private float lastDepotHp = -1.0F;
    private int lastDepotEnergy = -1;
    private int lastDepotAmmo = -1;
    private int dutyRouteIdx = 0;
    private int decoyCooldown = 0;
    private int evadeTicks = 0;
    private int evadeSign = 1;
    private Vec3 evadeDest = null;
    private int lastOrderSeq = -1;

    // Cached safe landing scan (throttled to avoid per-tick terrain loops)
    private BlockPos cachedLandingRaw = null;
    private Vec3 cachedLandingPad = null;
    private int landingScanCooldown = 0;

    // Combat pass & smooth station state (no back-and-forth bouncing)
    private boolean strafeResetting = false;
    private int strafeTicks = 0;
    private Vec3 strafeExitAnchor = null;
    private int combatRangeState = 0; // 0 = hover/orbit, 1 = closing in, -1 = opening range
    private Vec3 combatHoverAnchor = null;
    private int sidestepTicks = 0;
    private Vec3 idleHoverAnchor = null;
    private boolean followTransit = false;
    private double orbitAngleRad = Double.NaN;

    // Smart landing / rappel state
    private boolean transportRappelActive = false;
    private Vec3 rappelSpot = null;
    private int rappelSettleTicks = 0;
    private int rappelTotalTicks = 0;
    private int landPostDismountTicks = 0;
    private boolean unloadAfterLand = false;

    public DriveHelicopterGoal(Mob unit) {
        this.unit = unit;
        this.setFlags(EnumSet.of(Flag.MOVE, Flag.LOOK));
    }

    private static void setDriverTurretTarget(VehicleEntity heli, String uuid) {
        if (heli.hasTurret() && heli.getTurretControllerIndex() == 0) {
            heli.setAiTurretTargetUUID(uuid);
        }
    }

    private static void bumpOrderSeq(CompoundTag tag) {
        tag.putInt(NBT_HELI_ORDER_SEQ, tag.getInt(NBT_HELI_ORDER_SEQ) + 1);
    }

    public static void orderLandAt(Mob pilot, BlockPos pos) {
        CompoundTag tag = UnitCrewAdapter.data(pilot);
        tag.putLong(NBT_HELI_LAND_POS, pos.asLong());
        tag.putBoolean(NBT_HELI_PARKED, false);
        tag.remove(NBT_HELI_TAKEOFF);
        tag.remove(NBT_HELI_UNLOAD);
        bumpOrderSeq(tag);
    }

    public static void orderTakeoff(Mob pilot) {
        CompoundTag tag = UnitCrewAdapter.data(pilot);
        tag.remove(NBT_HELI_LAND_POS);
        tag.putBoolean(NBT_HELI_PARKED, false);
        tag.putBoolean(NBT_HELI_TAKEOFF, true);
        tag.remove(NBT_HELI_UNLOAD);
        BoardVehicleGoal.clearParkDepot(pilot);
        BoardVehicleGoal.clearParkFieldSpot(pilot);
        bumpOrderSeq(tag);
    }

    public static void clearHeliOrders(Mob pilot) {
        CompoundTag tag = UnitCrewAdapter.data(pilot);
        tag.remove(NBT_HELI_LAND_POS);
        tag.remove(NBT_HELI_TAKEOFF);
        tag.putBoolean(NBT_HELI_PARKED, false);
        tag.remove(NBT_HELI_UNLOAD);
        BoardVehicleGoal.clearParkFieldSpot(pilot);
        bumpOrderSeq(tag);
    }

    public static void clearFlightDestPreservePark(Mob pilot) {
        CompoundTag tag = UnitCrewAdapter.data(pilot);
        tag.remove(NBT_HELI_LAND_POS);
        tag.remove(NBT_HELI_TAKEOFF);
        tag.remove(NBT_HELI_UNLOAD);
        BoardVehicleGoal.clearParkFieldSpot(pilot);
        bumpOrderSeq(tag);
    }

    public static boolean isHeliParked(Mob pilot) {
        return UnitCrewAdapter.data(pilot).getBoolean(NBT_HELI_PARKED);
    }

    @Override
    public boolean canUse() {
        if (!UnitCrewAdapter.canFlyHelicopters(this.unit)) return false;
        if (!(this.unit.getVehicle() instanceof VehicleEntity vehicle)) return false;
        if (vehicle.isWreck()) return false;
        if (!HullClassifier.isHelicopterHull(vehicle)) return false;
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

    private void resetDepotProgress() {
        this.parkDwellTicks = 0;
        this.depotTotalTicks = 0;
        this.lastDepotHp = -1.0F;
        this.lastDepotEnergy = -1;
        this.lastDepotAmmo = -1;
    }

    @Override
    public void start() {
        this.idleHoverTicks = 0;
        resetDepotProgress();
        this.strafeResetting = false;
        this.strafeTicks = 0;
        this.strafeExitAnchor = null;
        this.combatRangeState = 0;
        this.combatHoverAnchor = null;
        this.sidestepTicks = 0;
        this.idleHoverAnchor = null;
        this.followTransit = false;
        this.orbitAngleRad = Double.NaN;
        this.transportRappelActive = false;
        this.rappelSpot = null;
        this.rappelSettleTicks = 0;
        this.rappelTotalTicks = 0;
        this.landPostDismountTicks = 0;
        this.cachedLandingRaw = null;
        this.cachedLandingPad = null;
        this.landingScanCooldown = 0;

        CompoundTag tag = UnitCrewAdapter.data(this.unit);
        this.unloadAfterLand = tag.getBoolean(NBT_HELI_UNLOAD);
        this.lastOrderSeq = tag.getInt(NBT_HELI_ORDER_SEQ);
        if (this.unit.getVehicle() instanceof VehicleEntity heli) {
            this.activeVehicle = heli;
            FcpCompat.startEngineNow(heli);
            if (!BoardVehicleGoal.hasAssignedVehicle(this.unit)) {
                BoardVehicleGoal.assignVehicle(this.unit, heli, 0);
            }
            // Freshly boarded owned helicopters stay safely parked until an order / target wakes them
            if (UnitCrewAdapter.isOwned(this.unit) && heli.onGround()
                    && !tag.getBoolean(NBT_HELI_TAKEOFF)
                    && !tag.contains(NBT_HELI_LAND_POS)) {
                tag.putBoolean(NBT_HELI_PARKED, true);
            }
        }
    }

    @Override
    public void stop() {
        HeliTransportSupport.releaseAllRopes(this.activeRopes);
        VehicleEntity heli = this.unit.getVehicle() instanceof VehicleEntity v ? v : this.activeVehicle;
        if (heli != null) {
            HeliFlightController.release(heli);
            setDriverTurretTarget(heli, "");
            VehicleCrewCoordinator.setVehicleStatus(heli, "");
        }
        this.activeVehicle = null;
        resetDepotProgress();
        UnitCrewAdapter.setInCombat(this.unit, false);
    }

    @Override
    public void tick() {
        if (!(this.unit.getVehicle() instanceof VehicleEntity heli)) return;
        this.activeVehicle = heli;
        HeliTransportSupport.tickActiveRopes(heli.level(), this.activeRopes);

        if (FcpCompat.engineBlocked(heli)) {
            FcpCompat.holdEngineStart(heli);
        }
        if (this.decoyCooldown > 0) this.decoyCooldown--;

        CompoundTag tag = UnitCrewAdapter.data(this.unit);
        int seq = tag.getInt(NBT_HELI_ORDER_SEQ);
        if (seq != this.lastOrderSeq) {
            this.lastOrderSeq = seq;
            this.transportRappelActive = false;
            this.rappelSpot = null;
            this.rappelSettleTicks = 0;
            this.rappelTotalTicks = 0;
            this.landPostDismountTicks = 0;
            this.unloadAfterLand = tag.getBoolean(NBT_HELI_UNLOAD);
            this.cachedLandingRaw = null;
            this.cachedLandingPad = null;
            this.landingScanCooldown = 0;
        }
        double cruiseAgl = ClassSystemConfig.sbwHeliCruiseAgl();

        // Countermeasures & missile evasion: hold flares until inbound missile enters flare window,
        // then pop flares + execute a brisk lateral-diving evasive jink away from the flare cloud.
        float hpFrac = heli.getMaxHealth() > 0.0F ? heli.getHealth() / heli.getMaxHealth() : 1.0F;
        if (!heli.onGround()) {
            VehicleWeapons.IncomingMissileThreat missileThreat =
                    (heli.tickCount & 1) == 0 || this.evadeTicks > 0
                            ? VehicleWeapons.findNearestIncomingMissile(heli, this.unit)
                            : null;
            if (missileThreat != null) {
                if (missileThreat.inFlareWindow() && this.decoyCooldown <= 0
                        && VehicleWeapons.tryReleaseDecoy(heli)) {
                    this.decoyCooldown = 36;
                    this.evadeSign = -this.evadeSign;
                }
                if (missileThreat.inFlareWindow() || missileThreat.distance() <= 120.0D) {
                    VehicleCrewCoordinator.setVehicleStatus(heli, "EVADING");
                    tickHeliMissileEvasion(heli, missileThreat, cruiseAgl);
                    return;
                }
            } else if (this.evadeTicks > 0) {
                this.evadeTicks--;
                if (this.evadeDest != null) {
                    VehicleCrewCoordinator.setVehicleStatus(heli, "EVADING");
                    submit(heli, HeliFlightController.FlightMode.FLYING, this.evadeDest,
                            yawTowards(heli.position(), this.evadeDest), false, 0.0F, 1.05D, 32.0F);
                    return;
                }
            }
        } else {
            this.evadeTicks = 0;
            this.evadeDest = null;
        }

        // Emergency forced landing when airborne below bailout HP (crew stays aboard until deck contact)
        BlockPos depotPos = BoardVehicleGoal.getParkDepot(this.unit);
        if (!heli.onGround()
                && hpFrac <= (float) ClassSystemConfig.sbwVehicleBailoutHpFrac()
                && depotPos == null
                && !tag.contains(NBT_HELI_LAND_POS)) {
            Vec3 emergencySpot = findCachedLandingSpot(heli, heli.blockPosition(), 24);
            BlockPos emPos = emergencySpot != null ? BlockPos.containing(emergencySpot) : heli.blockPosition();
            tag.putLong(NBT_HELI_LAND_POS, emPos.asLong());
            tag.remove(NBT_HELI_TAKEOFF);
            tag.putBoolean(NBT_HELI_PARKED, false);
        }

        // 1. Explicit Depot Parking & Resupply (takes highest priority over idle hover)
        if (depotPos != null) {
            tickDepotLanding(heli, depotPos, cruiseAgl);
            return;
        }
        BlockPos queuePos = BoardVehicleGoal.getDepotQueuePos(this.unit);
        if (queuePos != null && tickDepotQueueHold(heli, queuePos, cruiseAgl)) {
            return;
        }

        // 2. Explicit "Land Here" order from Map/Tablet OR Idle Auto-Land target
        if (tag.contains(NBT_HELI_LAND_POS)) {
            BlockPos landPos = BlockPos.of(tag.getLong(NBT_HELI_LAND_POS));
            boolean doUnload = this.unloadAfterLand || tag.getBoolean(NBT_HELI_UNLOAD);
            tickControlledLanding(heli, landPos, cruiseAgl, doUnload);
            return;
        }

        // 3. Transport Fast-Rappel Sequence (over obstructed / hot LZ)
        if (this.transportRappelActive) {
            VehicleCrewCoordinator.setVehicleStatus(heli, "RAPPEL");
            tickTransportRappel(heli);
            return;
        }

        // 4. Target acquisition & Combat / Move / Patrol logic
        OrderType order = (this.unit instanceof PmcUnitEntity pmc) ? pmc.getOrder() : OrderType.FREE_FIRE;
        boolean ceaseFire = order == OrderType.CEASE_FIRE;
        boolean holdPos = order == OrderType.HOLD_POSITION
                && (!(this.unit instanceof PmcUnitEntity pmc) || UnitChunkDutyGoal.dutyOf(pmc) == 0);
        boolean moveOrder = order == OrderType.MOVE_TO_POSITION;
        boolean followOrder = order == OrderType.FOLLOW_COMMANDER
                || order == OrderType.FORM_WEDGE
                || order == OrderType.FORM_COLUMN;
        Entity target = ceaseFire ? null : resolveTarget(heli);
        if (ceaseFire) {
            setDriverTurretTarget(heli, "");
        }

        // Wake from PARKED if ordered to Takeoff, Follow, Move, Duty, or an active target appears (not while HOLD/CEASE)
        boolean hasMovementOrder = hasActiveFlightOrder(heli);
        if (tag.getBoolean(NBT_HELI_PARKED)) {
            if (!UnitCrewAdapter.isOwned(this.unit) || tag.getBoolean(NBT_HELI_TAKEOFF)
                    || hasMovementOrder || (target != null && !holdPos && !ceaseFire)) {
                tag.putBoolean(NBT_HELI_PARKED, false);
                tag.remove(NBT_HELI_TAKEOFF);
                this.idleHoverTicks = 0;
            } else {
                UnitCrewAdapter.setInCombat(this.unit, false);
                setDriverTurretTarget(heli, "");
                if (heli.tickCount % 40 == 20
                        && this.unit instanceof PmcUnitEntity pmc
                        && com.poseidon.sem_classsystem.needs.UnitNeeds.appliesTo(pmc)
                        && !com.poseidon.sem_classsystem.needs.UnitNeeds.isRestingAtDepot(pmc)
                        && heli.onGround()
                        && heli.getDeltaMovement().horizontalDistanceSqr() < 0.01D
                        && (com.poseidon.sem_classsystem.entity.ai.UnitSleepGoal.canStepOutToBed(pmc)
                                || com.poseidon.sem_classsystem.entity.ai.UnitEatGoal.canStepOutToChest(pmc))) {
                    com.poseidon.sem_classsystem.needs.UnitNeeds.setOnNeedsBreak(pmc, true);
                    pmc.stopRiding();
                    return;
                }
                VehicleCrewCoordinator.setVehicleStatus(heli, "PARKED");
                submit(heli, HeliFlightController.FlightMode.PARKED, heli.position(),
                        heli.getYRot(), false, 0.0F, 0.0D, 0.0F);
                return;
            }
        }

        // Climb cleanly on manual takeoff until clear
        if (tag.getBoolean(NBT_HELI_TAKEOFF)) {
            double takeOffY = HeliTerrainScanner.safeCruiseAltitude(heli, heli.getX(), heli.getZ(), cruiseAgl);
            if (!heli.onGround() && heli.getY() >= takeOffY - 3.5D) {
                tag.remove(NBT_HELI_TAKEOFF);
            } else {
                UnitCrewAdapter.setInCombat(this.unit, false);
                VehicleCrewCoordinator.setVehicleStatus(heli, "TAKEOFF");
                submit(heli, HeliFlightController.FlightMode.TAKEOFF,
                        new Vec3(heli.getX(), takeOffY, heli.getZ()),
                        heli.getYRot(), false, 0.0F, 0.18D, 6.0F);
                return;
            }
        }

        // Transport helicopter auto-deployment when approaching enemy or move destination with cargo troops
        if (HullClassifier.isTransportHelicopter(heli) && HeliTransportSupport.hasDeployableCargo(heli, this.unit)) {
            Vec3 dropAnchor = target != null ? target.position() : currentOrderDest();
            if (dropAnchor != null) {
                double dHorizSq = horizDistSq(heli.position(), dropAnchor);
                if (dHorizSq <= 22.0D * 22.0D) {
                    if (tryStartSmartCargoDeploy(heli, dropAnchor)) {
                        return;
                    }
                }
            }
        }

        // 4B. Explicit player movement orders (MOVE_TO_POSITION / distant FOLLOW) beat autonomous combat chasing!
        if (moveOrder && this.unit instanceof PmcUnitEntity pmc) {
            Vec3 dest = pmc.getMoveToTarget();
            if (dest != null && dest.lengthSqr() > 1.0E-4D) {
                double dSq = horizDistSq(heli.position(), dest);
                if (dSq > 12.0D * 12.0D) {
                    this.idleHoverTicks = 0;
                    resetDepotProgress();
                    VehicleCrewCoordinator.setVehicleStatus(heli, "PATROL");
                    double flyY = HeliTerrainScanner.safeCruiseAltitude(heli, dest.x, dest.z, cruiseAgl);
                    submit(heli, HeliFlightController.FlightMode.FLYING,
                            new Vec3(dest.x, flyY, dest.z),
                            yawTowards(heli.position(), dest), false, 0.0F, 0.96D, 28.0F);
                    if (target != null && !ceaseFire && heli.hasTurret() && heli.getTurretControllerIndex() == 0) {
                        engageTarget(heli, target, false);
                    } else {
                        setDriverTurretTarget(heli, "");
                    }
                    return;
                }
                if (target != null) {
                    // Arrived at commanded destination: hold there and engage in place without chasing enemies back
                    this.idleHoverTicks = 0;
                    resetDepotProgress();
                    UnitCrewAdapter.setInCombat(this.unit, true);
                    VehicleCrewCoordinator.setVehicleStatus(heli,
                            VehicleWeapons.isAirEntity(target) ? "DOGFIGHT" : "ATTACK");
                    double holdY = Math.max(HeliTerrainScanner.safeCruiseAltitude(heli, dest.x, dest.z, cruiseAgl * 0.8D),
                            target.getY() + 18.0D);
                    submit(heli, HeliFlightController.FlightMode.HOVER,
                            new Vec3(dest.x, holdY, dest.z),
                            yawTowards(heli.position(), target.position()), false, 0.0F, 0.30D, 10.0F);
                    if (!ceaseFire) {
                        engageTarget(heli, target, false);
                    } else {
                        setDriverTurretTarget(heli, "");
                    }
                    return;
                }
            }
        }
        if (followOrder && target != null && this.unit instanceof PmcUnitEntity pmc) {
            UUID ownerId = pmc.getOwnerUUID();
            Player owner = ownerId != null ? heli.level().getPlayerByUUID(ownerId) : null;
            if (owner != null && owner.isAlive() && horizDistSq(heli.position(), owner.position()) > 48.0D * 48.0D) {
                this.idleHoverTicks = 0;
                resetDepotProgress();
                VehicleCrewCoordinator.setVehicleStatus(heli, "PATROL");
                double flyY = Math.max(owner.getY() + 20.0D,
                        HeliTerrainScanner.safeCruiseAltitude(heli, owner.getX(), owner.getZ(), cruiseAgl * 0.85D));
                submit(heli, HeliFlightController.FlightMode.FLYING,
                        new Vec3(owner.getX(), flyY, owner.getZ()),
                        yawTowards(heli.position(), owner.position()), false, 0.0F, 0.94D, 26.0F);
                if (!ceaseFire && heli.hasTurret() && heli.getTurretControllerIndex() == 0) {
                    engageTarget(heli, target, false);
                } else {
                    setDriverTurretTarget(heli, "");
                }
                return;
            }
        }

        // 5. Combat flight & weapons
        if (target != null) {
            this.idleHoverTicks = 0;
            resetDepotProgress();
            UnitCrewAdapter.setInCombat(this.unit, true);
            VehicleCrewCoordinator.setVehicleStatus(heli,
                    VehicleWeapons.isAirEntity(target) ? "DOGFIGHT" : "ATTACK");
            if (holdPos) {
                // Hold hover over current spot while facing target and engaging
                double holdY = Math.max(HeliTerrainScanner.safeCruiseAltitude(heli, heli.getX(), heli.getZ(), cruiseAgl * 0.8D),
                        target.getY() + 18.0D);
                float aimYaw = yawTowards(heli.position(), target.position());
                submit(heli, HeliFlightController.FlightMode.HOVER,
                        new Vec3(heli.getX(), holdY, heli.getZ()),
                        aimYaw, false, 0.0F, 0.32D, 10.0F);
                if (!ceaseFire) {
                    engageTarget(heli, target, false);
                } else {
                    setDriverTurretTarget(heli, "");
                }
            } else {
                tickCombatFlight(heli, target, ceaseFire, cruiseAgl);
            }
            return;
        }

        // 6. No live combat target: handle Movement / Follow / Patrol Duties
        UnitCrewAdapter.setInCombat(this.unit, false);
        setDriverTurretTarget(heli, "");
        this.strafeResetting = false;
        this.strafeTicks = 0;
        this.combatRangeState = 0;
        this.combatHoverAnchor = null;
        this.sidestepTicks = 0;
        this.orbitAngleRad = Double.NaN;

        if (heli.level() instanceof ServerLevel sl
                && this.unit instanceof PmcUnitEntity pmc && UnitChunkDutyGoal.dutyOf(pmc) != 0
                && (heli.tickCount % 40 == 0)) {
            BlockPos rtb = BoardVehicleGoal.tryQueueAutoRtb(sl, this.unit, heli, 0.72F, 0.30F);
            if (rtb != null) {
                VehicleCrewCoordinator.setVehicleStatus(heli, "RTB");
                return;
            }
        }

        if (tickFlightDutyOrOrder(heli, cruiseAgl)) {
            VehicleCrewCoordinator.setVehicleStatus(heli, "PATROL");
            this.idleHoverTicks = 0;
            this.idleHoverAnchor = null;
            return;
        }

        // 7. No target & no active order -> Idle hover on a fixed anchor + Auto-Land timer
        this.idleHoverTicks++;
        int idleThreshold = ClassSystemConfig.sbwHeliIdleLandTicks();
        if (UnitCrewAdapter.isOwned(this.unit)
                && this.idleHoverTicks >= idleThreshold
                && (this.idleHoverTicks - idleThreshold) % 40 == 0) {
            // Prefer nearby free Vehicle Depot if low HP/energy/ammo, else safe flat spot nearby
            if (heli.level() instanceof ServerLevel sl) {
                BlockPos rtb = BoardVehicleGoal.tryQueueAutoRtb(sl, this.unit, heli, 0.75F, 0.35F);
                if (rtb != null) {
                    VehicleCrewCoordinator.setVehicleStatus(heli, "RTB");
                    return;
                }
                Vec3 spot = HeliTerrainScanner.findSafeLandingSpot(sl, heli.blockPosition(), 24);
                if (spot != null) {
                    tag.putLong(NBT_HELI_LAND_POS, BlockPos.containing(spot).asLong());
                    this.unloadAfterLand = false;
                    VehicleCrewCoordinator.setVehicleStatus(heli, "LANDING");
                    return;
                }
            }
        }

        if (this.idleHoverAnchor == null) {
            this.idleHoverAnchor = heli.position();
        }
        VehicleCrewCoordinator.setVehicleStatus(heli, "HOVER");
        double hoverY = HeliTerrainScanner.safeCruiseAltitude(heli, this.idleHoverAnchor.x, this.idleHoverAnchor.z, cruiseAgl * 0.75D);
        submit(heli, HeliFlightController.FlightMode.HOVER,
                new Vec3(this.idleHoverAnchor.x, hoverY, this.idleHoverAnchor.z),
                heli.getYRot(), false, 0.0F, 0.24D, 8.0F);
    }

    private void tickHeliMissileEvasion(VehicleEntity heli, VehicleWeapons.IncomingMissileThreat threat, double cruiseAgl) {
        Vec3 hp = heli.position();
        Vec3 mp = threat.missilePos();
        double dx = hp.x - mp.x;
        double dz = hp.z - mp.z;
        double len = Math.max(1.0D, Math.hypot(dx, dz));
        // Perpendicular lateral break + slight away-vector so flares separate cleanly from our rotorcraft
        double px = (-dz / len) * this.evadeSign;
        double pz = (dx / len) * this.evadeSign;
        double bx = px * 0.86D + (dx / len) * 0.50D;
        double bz = pz * 0.86D + (dz / len) * 0.50D;
        double destX = hp.x + bx * 44.0D;
        double destZ = hp.z + bz * 44.0D;
        double floorY = HeliTerrainScanner.safeCruiseAltitude(heli, destX, destZ, Math.max(14.0D, cruiseAgl * 0.45D));
        double destY = Math.max(floorY, hp.y - (threat.critical() ? 10.0D : 4.0D));
        this.evadeDest = new Vec3(destX, destY, destZ);
        this.evadeTicks = Math.max(this.evadeTicks, threat.critical() ? 28 : 18);
        submit(heli, HeliFlightController.FlightMode.FLYING, this.evadeDest,
                yawTowards(hp, this.evadeDest), false, 0.0F, 1.08D, 32.0F);
    }

    private void tickCombatFlight(VehicleEntity heli, Entity target, boolean ceaseFire, double cruiseAgl) {
        Entity aimEnt = target.getVehicle() != null ? target.getVehicle() : target;
        Vec3 hp = heli.position();
        Vec3 tp = aimEnt.getBoundingBox().getCenter();
        double dx = tp.x - hp.x;
        double dz = tp.z - hp.z;
        double distH = Math.hypot(dx, dz);
        boolean airTarget = VehicleWeapons.isAirEntity(target);

        int selectedRole = VehicleWeapons.controlsVehicleWeapon(this.unit)
                ? VehicleWeapons.selectWeaponForEntity(heli, 0, target, this.unit)
                : VehicleWeapons.UNCLASSIFIED;
        boolean hasPilotWeapon = selectedRole != VehicleWeapons.UNCLASSIFIED;
        boolean hasTurretControl = heli.hasTurret() && heli.getTurretControllerIndex() == 0;
        boolean hasGunnerChinTurret = heli.hasTurret() && heli.getTurretControllerIndex() > 0
                && heli.getNthEntity(heli.getTurretControllerIndex()) instanceof Mob;
        boolean missileOrTurret = hasTurretControl || hasGunnerChinTurret || selectedRole == VehicleWeapons.WEAPON_SPECIAL;

        // Air-to-air helicopter dogfight (attack heli vs enemy heli/plane/drone):
        // Agile orbiting strafe at matched/slightly-above altitude instead of static ground hover.
        if (airTarget && (hasPilotWeapon || hasGunnerChinTurret)) {
            double desiredStandoff = selectedRole == VehicleWeapons.WEAPON_SPECIAL ? 82.0D : 54.0D;
            double orbitDir = (((heli.getId() & 1) == 0) ? 1.0D : -1.0D);
            if (Double.isNaN(this.orbitAngleRad)) {
                this.orbitAngleRad = Math.atan2(hp.z - tp.z, hp.x - tp.x);
            } else {
                this.orbitAngleRad += orbitDir * (distH > desiredStandoff ? 0.016D : 0.024D);
            }
            double destX = tp.x + Math.cos(this.orbitAngleRad) * desiredStandoff;
            double destZ = tp.z + Math.sin(this.orbitAngleRad) * desiredStandoff;
            double floorY = HeliTerrainScanner.safeCruiseAltitude(heli, destX, destZ, Math.max(18.0D, cruiseAgl * 0.65D));
            double destY = Math.max(floorY, tp.y + 7.0D);
            float aimYaw = yawTowards(hp, tp.add(aimEnt.getDeltaMovement().scale(Mth.clamp(distH * 0.08D, 1.0D, 8.0D))));
            float yawErr = Math.abs(Mth.wrapDegrees(aimYaw - heli.getYRot()));
            boolean pitchAim = hasPilotWeapon && !hasTurretControl && !ceaseFire && yawErr < 26.0F && distH < 120.0D;
            float pitchDeg = 0.0F;
            if (pitchAim) {
                double dyAim = hp.y - tp.y;
                pitchDeg = Mth.clamp((float) Math.toDegrees(Math.atan2(dyAim, Math.max(8.0D, distH))), -22.0F, 26.0F);
            }
            submit(heli, HeliFlightController.FlightMode.FLYING,
                    new Vec3(destX, destY, destZ), aimYaw, pitchAim, pitchDeg,
                    distH > desiredStandoff * 1.4D ? 0.98D : 0.78D, 28.0F);
            if (!ceaseFire && hasPilotWeapon) {
                engageTarget(heli, target, !hasTurretControl);
            } else if (ceaseFire) {
                setDriverTurretTarget(heli, "");
            }
            return;
        }

        // Style A: Chin-Turret / Guided Missile Gunship OR Door-Gunner Orbit Support
        if (!hasPilotWeapon || missileOrTurret) {
            boolean doorGunnerOrbit = !hasPilotWeapon && !hasGunnerChinTurret;
            double desiredStandoff = doorGunnerOrbit ? 38.0D
                    : (selectedRole == VehicleWeapons.WEAPON_SPECIAL ? 78.0D : 56.0D);
            double combatAgl = doorGunnerOrbit ? 20.0D : Math.max(24.0D, cruiseAgl * 0.85D);

            // Wide hysteresis prevents forward/back standoff bouncing
            double closeEnter = desiredStandoff * 1.38D;
            double closeExit = desiredStandoff * 1.06D;
            double awayEnter = desiredStandoff * 0.60D;
            double awayExit = desiredStandoff * 0.88D;
            if (this.combatRangeState == 1 && distH <= closeExit) {
                this.combatRangeState = 0;
                this.combatHoverAnchor = hp;
            } else if (this.combatRangeState == -1 && distH >= awayExit) {
                this.combatRangeState = 0;
                this.combatHoverAnchor = hp;
            } else if (this.combatRangeState == 0) {
                if (distH > closeEnter) {
                    this.combatRangeState = 1;
                    this.combatHoverAnchor = null;
                } else if (distH < awayEnter) {
                    this.combatRangeState = -1;
                    this.combatHoverAnchor = null;
                }
            }

            double destX;
            double destZ;
            HeliFlightController.FlightMode mode;
            float aimYaw;

            if (doorGunnerOrbit) {
                // Smooth circular orbit presenting the occupied door gunner side toward target
                int sidePref = com.poseidon.sem_classsystem.compat.sbw.VehicleCrewCoordinator.preferredDoorGunnerSide(heli);
                double orbitDir = sidePref != 0 ? (double) sidePref : (((heli.getId() & 1) == 0) ? 1.0D : -1.0D);
                if (Double.isNaN(this.orbitAngleRad)) {
                    this.orbitAngleRad = Math.atan2(hp.z - tp.z, hp.x - tp.x);
                } else {
                    this.orbitAngleRad += orbitDir * 0.015D;
                }
                destX = tp.x + Math.cos(this.orbitAngleRad) * desiredStandoff;
                destZ = tp.z + Math.sin(this.orbitAngleRad) * desiredStandoff;
                mode = HeliFlightController.FlightMode.FLYING;
                aimYaw = sideGunnerYaw(hp, tp, (int) orbitDir);
            } else if (this.combatRangeState == 1) {
                Vec3 dir = new Vec3(dx / Math.max(1.0D, distH), 0.0D, dz / Math.max(1.0D, distH));
                destX = tp.x - dir.x * desiredStandoff;
                destZ = tp.z - dir.z * desiredStandoff;
                mode = HeliFlightController.FlightMode.FLYING;
                aimYaw = distH > desiredStandoff * 1.65D
                        ? yawTowards(hp, new Vec3(destX, hp.y, destZ))
                        : yawTowards(hp, tp);
            } else if (this.combatRangeState == -1 && distH > 1.0D) {
                // Smooth lateral-rear slide instead of backing straight up like a yo-yo
                double sideSign = ((heli.getId() & 1) == 0) ? 1.0D : -1.0D;
                Vec3 away = new Vec3(-dx / distH, 0.0D, -dz / distH);
                Vec3 perp = new Vec3(-dz / distH * sideSign, 0.0D, dx / distH * sideSign);
                Vec3 slide = away.scale(0.82D).add(perp.scale(0.57D)).normalize();
                destX = tp.x + slide.x * desiredStandoff;
                destZ = tp.z + slide.z * desiredStandoff;
                mode = HeliFlightController.FlightMode.FLYING;
                aimYaw = yawTowards(hp, tp);
            } else {
                // Gentle tactical standoff drift/reposition so gunships aren't frozen RPG bait
                if (this.sidestepTicks > 0) {
                    this.sidestepTicks--;
                } else if (distH > 2.0D
                        && (!this.unit.getSensing().hasLineOfSight(target)
                        || com.poseidon.sem_classsystem.compat.sbw.VehicleCrewCoordinator.wasDamagedRecently(heli, 35L)
                        || (heli.tickCount % 90 == 0))) {
                    double sign = (((heli.getId() + (heli.tickCount / 90)) & 1) == 0) ? 1.0D : -1.0D;
                    Vec3 perp = new Vec3(-dz / distH * sign, 0.0D, dx / distH * sign);
                    this.combatHoverAnchor = hp.add(perp.x * 22.0D, 0.0D, perp.z * 22.0D);
                    this.sidestepTicks = 50;
                } else if (this.combatHoverAnchor == null) {
                    this.combatHoverAnchor = hp;
                }
                destX = this.combatHoverAnchor.x;
                destZ = this.combatHoverAnchor.z;
                mode = horizDistSq(hp, this.combatHoverAnchor) > 36.0D
                        ? HeliFlightController.FlightMode.FLYING
                        : HeliFlightController.FlightMode.HOVER;
                aimYaw = yawTowards(hp, tp);
            }

            double targetY = Math.max(HeliTerrainScanner.safeCruiseAltitude(heli, destX, destZ, combatAgl),
                    tp.y + 18.0D);
            boolean forwardSpecial = hasPilotWeapon && !hasTurretControl
                    && selectedRole == VehicleWeapons.WEAPON_SPECIAL && !ceaseFire;
            float specialYawErr = Math.abs(Mth.wrapDegrees(aimYaw - heli.getYRot()));
            boolean pitchForSpecial = forwardSpecial && distH < 105.0D && specialYawErr < 22.0F;
            float specialPitchDeg = 0.0F;
            if (pitchForSpecial) {
                double dyAim = hp.y - target.getBoundingBox().getCenter().y;
                specialPitchDeg = Mth.clamp((float) Math.toDegrees(Math.atan2(dyAim, Math.max(8.0D, distH))), 2.0F, 24.0F);
            }
            double speed = doorGunnerOrbit ? 0.58D : (mode == HeliFlightController.FlightMode.FLYING ? 0.84D : 0.34D);
            submit(heli, mode, new Vec3(destX, targetY, destZ), aimYaw, pitchForSpecial, specialPitchDeg,
                    speed, mode == HeliFlightController.FlightMode.FLYING ? 24.0F : 12.0F);
            if (!ceaseFire && hasPilotWeapon) {
                engageTarget(heli, target, false);
            } else if (ceaseFire) {
                setDriverTurretTarget(heli, "");
            }
            return;
        }

        // Style B: Fixed Forward Cannons / Unguided Rocket Pods (brisk racetrack attack run + banked climbing turn)
        this.strafeTicks++;
        if (this.strafeResetting) {
            if (this.strafeExitAnchor == null) {
                this.strafeExitAnchor = computeStrafeExitPoint(heli, tp, dx, dz, distH);
            }
            double altY = Math.max(HeliTerrainScanner.safeCruiseAltitude(heli, this.strafeExitAnchor.x, this.strafeExitAnchor.z, cruiseAgl),
                    tp.y + 26.0D);
            float flyYaw = yawTowards(hp, this.strafeExitAnchor);
            submit(heli, HeliFlightController.FlightMode.FLYING,
                    new Vec3(this.strafeExitAnchor.x, altY, this.strafeExitAnchor.z),
                    flyYaw, false, 0.0F, 0.94D, 28.0F);
            if (horizDistSq(hp, this.strafeExitAnchor) < 22.0D * 22.0D || this.strafeTicks > 75) {
                this.strafeResetting = false;
                this.strafeTicks = 0;
                this.strafeExitAnchor = null;
            }
            return;
        }

        if (distH < 24.0D || this.strafeTicks > 85) {
            this.strafeResetting = true;
            this.strafeTicks = 0;
            this.strafeExitAnchor = computeStrafeExitPoint(heli, tp, dx, dz, distH);
            double altY = Math.max(HeliTerrainScanner.safeCruiseAltitude(heli, this.strafeExitAnchor.x, this.strafeExitAnchor.z, cruiseAgl),
                    tp.y + 26.0D);
            submit(heli, HeliFlightController.FlightMode.FLYING,
                    new Vec3(this.strafeExitAnchor.x, altY, this.strafeExitAnchor.z),
                    yawTowards(hp, this.strafeExitAnchor), false, 0.0F, 0.94D, 28.0F);
            return;
        }

        float attackYaw = yawTowards(hp, tp);
        double runY = Math.max(HeliTerrainScanner.safeCruiseAltitude(heli, tp.x, tp.z, 20.0D), tp.y + 15.0D);
        // Pitch nose gently toward target depression when lined up within 22 deg
        float yawErr = Math.abs(Mth.wrapDegrees(attackYaw - heli.getYRot()));
        boolean alignPitch = yawErr < 22.0F && distH < 92.0D && !ceaseFire;
        Vec3 aimTargetPos = target.getBoundingBox().getCenter();
        double dyAim = hp.y - aimTargetPos.y;
        float pitchDownDeg = alignPitch
                ? Mth.clamp((float) Math.toDegrees(Math.atan2(dyAim, Math.max(8.0D, distH))), 4.0F, 28.0F)
                : 0.0F;

        Vec3 flyThroughPt = distH > 1.0D
                ? tp.add(dx / distH * 24.0D, 0.0D, dz / distH * 24.0D)
                : hp;
        submit(heli, HeliFlightController.FlightMode.FLYING,
                new Vec3(flyThroughPt.x, runY, flyThroughPt.z),
                attackYaw, alignPitch, pitchDownDeg, 0.74D, 24.0F);
        if (!ceaseFire) {
            engageTarget(heli, target, true);
        } else {
            setDriverTurretTarget(heli, "");
        }
    }

    private Vec3 computeStrafeExitPoint(VehicleEntity heli, Vec3 tp, double dx, double dz, double distH) {
        // Continue forward past target with a gentle 35-deg climbing turn instead of reversing backwards
        double dirX = distH > 1.0D ? (dx / distH) : -Math.sin(Math.toRadians(heli.getYRot()));
        double dirZ = distH > 1.0D ? (dz / distH) : Math.cos(Math.toRadians(heli.getYRot()));
        double turnRad = Math.toRadians(((heli.getId() & 1) == 0) ? 35.0D : -35.0D);
        double ex = dirX * Math.cos(turnRad) - dirZ * Math.sin(turnRad);
        double ez = dirX * Math.sin(turnRad) + dirZ * Math.cos(turnRad);
        return tp.add(ex * 88.0D, 0.0D, ez * 88.0D);
    }

    private void engageTarget(VehicleEntity heli, Entity target, boolean fixedNose) {
        Entity aimTarget = target.getVehicle() != null ? target.getVehicle() : target;
        setDriverTurretTarget(heli, aimTarget.getStringUUID());
        int slotRole = VehicleWeapons.selectWeaponForEntity(heli, 0, target, this.unit);
        if (slotRole == VehicleWeapons.UNCLASSIFIED) return;
        int selectedSlot = heli.getSelectedWeapon(0);
        boolean explosive = slotRole == VehicleWeapons.WEAPON_SPECIAL
                || VehicleWeapons.isRocketSlot(heli, 0, selectedSlot);
        if (explosive && !VehicleWeapons.isAirEntity(target)
                && VehicleWeapons.isAirStrikeDangerClose(heli, this.unit, target.position(), 11.0D)) {
            int altSlot = findNonExplosiveHeliSlot(heli);
            if (altSlot < 0) {
                setDriverTurretTarget(heli, "");
                return;
            }
            if (selectedSlot != altSlot) {
                heli.changeWeapon(0, altSlot, false);
            }
            slotRole = VehicleWeapons.classifySlot(heli, 0, altSlot);
        }
        double coneDeg = fixedNose ? 7.5D : (slotRole == VehicleWeapons.WEAPON_SPECIAL ? 12.0D : 9.0D);
        VehicleWeapons.tryAiFireAtEntity(heli, this.unit, target, coneDeg);
    }

    private static int findNonExplosiveHeliSlot(VehicleEntity heli) {
        var seat0 = heli.getSeat(0);
        if (seat0 == null) return -1;
        int cannonFallback = -1;
        for (int i = 0; i < seat0.weapons().size(); i++) {
            if (VehicleWeapons.isLaserSlot(heli, 0, i)
                    || VehicleWeapons.isRocketSlot(heli, 0, i)
                    || VehicleWeapons.isBombSlot(heli, 0, i)) {
                continue;
            }
            int role = VehicleWeapons.classifySlot(heli, 0, i);
            if (role == VehicleWeapons.UNCLASSIFIED || role == VehicleWeapons.WEAPON_SPECIAL) continue;
            if (!VehicleWeapons.hasAmmoForSlot(heli, 0, i)) continue;
            if (role == VehicleWeapons.WEAPON_MG) return i;
            if (role == VehicleWeapons.WEAPON_CANNON && cannonFallback < 0) {
                cannonFallback = i;
            }
        }
        return cannonFallback;
    }

    @Nullable
    private Vec3 findCachedLandingSpot(VehicleEntity heli, BlockPos rawTarget, int radius) {
        if (this.landingScanCooldown > 0 && this.cachedLandingRaw != null && this.cachedLandingRaw.equals(rawTarget)) {
            this.landingScanCooldown--;
            return this.cachedLandingPad;
        }
        this.cachedLandingRaw = rawTarget;
        this.landingScanCooldown = 40;
        this.cachedLandingPad = HeliTerrainScanner.findSafeLandingSpot(heli.level(), rawTarget, radius);
        return this.cachedLandingPad;
    }

    private boolean tryStartSmartCargoDeploy(VehicleEntity heli, Vec3 lzCenter) {
        // Answer 3: Check for clear flat landing zone near objective first; if obstructed, fast-rappel from 10m!
        Vec3 flatPad = findCachedLandingSpot(heli, BlockPos.containing(lzCenter), 24);
        if (flatPad != null) {
            CompoundTag tag = UnitCrewAdapter.data(this.unit);
            tag.putLong(NBT_HELI_LAND_POS, BlockPos.containing(flatPad).asLong());
            tag.putBoolean(NBT_HELI_UNLOAD, true);
            this.unloadAfterLand = true;
            return true;
        }
        if (HeliTerrainScanner.isWaterOrHazard(heli.level(), heli.getBlockX(), heli.getBlockZ())) {
            return false;
        }
        // LZ obstructed (forest/building) over dry ground -> 10m hover fast-rappel!
        this.transportRappelActive = true;
        int surfY = HeliTerrainScanner.surfaceAtLoaded(heli.level(), heli.getBlockX(), heli.getBlockZ());
        double rapY = (surfY == Integer.MIN_VALUE ? heli.getY() : surfY) + 10.5D;
        this.rappelSpot = new Vec3(heli.getX(), rapY, heli.getZ());
        this.rappelSettleTicks = 0;
        this.rappelTotalTicks = 0;
        return true;
    }

    private void tickTransportRappel(VehicleEntity heli) {
        if (this.rappelSpot == null || ++this.rappelTotalTicks > 160) {
            this.transportRappelActive = false;
            this.rappelSpot = null;
            this.rappelSettleTicks = 0;
            this.rappelTotalTicks = 0;
            return;
        }
        int surfY = HeliTerrainScanner.surfaceAtLoaded(heli.level(),
                Mth.floor(this.rappelSpot.x), Mth.floor(this.rappelSpot.z));
        double targetY = (surfY == Integer.MIN_VALUE ? heli.getY() : surfY) + 10.5D;
        submit(heli, HeliFlightController.FlightMode.RAPPEL,
                new Vec3(this.rappelSpot.x, targetY, this.rappelSpot.z),
                heli.getYRot(), false, 0.0F, 0.25D, 8.0F);

        double horizErrSq = horizDistSq(heli.position(), this.rappelSpot);
        boolean settled = horizErrSq <= 2.5D * 2.5D && Math.abs(heli.getY() - targetY) <= 2.0D;
        if (!settled) {
            this.rappelSettleTicks = 0;
            return;
        }
        this.rappelSettleTicks++;
        if (this.rappelSettleTicks < 10) return;

        HeliTransportSupport.RopeSlide left = HeliTransportSupport.tryStartNextRope(heli, this.unit, false, this.activeRopes);
        if (left != null) this.activeRopes.add(left);
        HeliTransportSupport.RopeSlide right = HeliTransportSupport.tryStartNextRope(heli, this.unit, true, this.activeRopes);
        if (right != null) this.activeRopes.add(right);

        if (this.activeRopes.isEmpty() && !HeliTransportSupport.hasDeployableCargo(heli, this.unit)) {
            this.transportRappelActive = false;
            this.rappelSpot = null;
            this.rappelTotalTicks = 0;
        }
    }

    private void tickControlledLanding(VehicleEntity heli, BlockPos rawTarget, double cruiseAgl, boolean unloadCargo) {
        UnitCrewAdapter.setInCombat(this.unit, false);
        setDriverTurretTarget(heli, "");

        if (!heli.level().hasChunkAt(rawTarget)) {
            VehicleCrewCoordinator.setVehicleStatus(heli, "LANDING");
            double holdY = Math.max(heli.getY(), HeliTerrainScanner.safeCruiseAltitude(heli, rawTarget.getX() + 0.5D, rawTarget.getZ() + 0.5D, cruiseAgl * 0.85D));
            Vec3 approach = new Vec3(rawTarget.getX() + 0.5D, holdY, rawTarget.getZ() + 0.5D);
            submit(heli, HeliFlightController.FlightMode.FLYING, approach,
                    yawTowards(heli.position(), approach), false, 0.0F, 0.72D, 18.0F);
            return;
        }

        Vec3 pad = findCachedLandingSpot(heli, rawTarget, 14);
        Vec3 touchTarget = pad != null ? pad : new Vec3(rawTarget.getX() + 0.5D, rawTarget.getY() + 1.0D, rawTarget.getZ() + 0.5D);
        double dHorizSq = horizDistSq(heli.position(), touchTarget);

        boolean grounded = isSafelyGroundedAt(heli, touchTarget.y, MIN_LAND_HEIGHT_MARGIN);
        if (grounded && dHorizSq <= 4.5D * 4.5D) {
            VehicleCrewCoordinator.setVehicleStatus(heli, "PARKED");
            if (unloadCargo && HeliTransportSupport.hasDeployableCargo(heli, this.unit)) {
                HeliTransportSupport.dismountCargoOnGround(heli, this.unit, false);
                this.landPostDismountTicks = 30;
                return;
            }
            if (unloadCargo && this.landPostDismountTicks > 0) {
                this.landPostDismountTicks--;
                if (this.landPostDismountTicks == 0) {
                    CompoundTag tag = UnitCrewAdapter.data(this.unit);
                    tag.remove(NBT_HELI_LAND_POS);
                    tag.remove(NBT_HELI_UNLOAD);
                    tag.putBoolean(NBT_HELI_PARKED, true);
                    this.unloadAfterLand = false;
                }
                submit(heli, HeliFlightController.FlightMode.PARKED, touchTarget,
                        heli.getYRot(), false, 0.0F, 0.0D, 0.0F);
                return;
            }
            CompoundTag tag = UnitCrewAdapter.data(this.unit);
            tag.remove(NBT_HELI_LAND_POS);
            tag.remove(NBT_HELI_UNLOAD);
            tag.putBoolean(NBT_HELI_PARKED, true);
            this.unloadAfterLand = false;
            submit(heli, HeliFlightController.FlightMode.PARKED, touchTarget,
                    heli.getYRot(), false, 0.0F, 0.0D, 0.0F);
            return;
        }

        VehicleCrewCoordinator.setVehicleStatus(heli, "LANDING");
        if (dHorizSq > 16.0D * 16.0D || (heli.onGround() && dHorizSq > 4.5D * 4.5D)) {
            // Transit at safe terrain-clearing altitude (or hop up if stuck on ground away from pad)
            double hopY = heli.onGround() ? Math.max(touchTarget.y + 8.0D, heli.getY() + 8.0D) : touchTarget.y + 20.0D;
            double transitY = Math.max(hopY,
                    HeliTerrainScanner.safeCruiseAltitude(heli, touchTarget.x, touchTarget.z, cruiseAgl * 0.85D));
            float flyYaw = yawTowards(heli.position(), touchTarget);
            submit(heli, HeliFlightController.FlightMode.FLYING,
                    new Vec3(touchTarget.x, transitY, touchTarget.z),
                    flyYaw, false, 0.0F, 0.72D, 18.0F);
        } else {
            submit(heli, HeliFlightController.FlightMode.LANDING,
                    touchTarget, heli.getYRot(), false, 0.0F, 0.26D, 9.0F);
        }
    }

    private void tickDepotLanding(VehicleEntity heli, BlockPos depotPos, double cruiseAgl) {
        if (!(heli.level() instanceof ServerLevel sl)) return;
        if (sl.isLoaded(depotPos) && !sl.getBlockState(depotPos).is(SemcsRegistries.VEHICLE_DEPOT.get())) {
            BoardVehicleGoal.clearParkDepot(this.unit);
            resetDepotProgress();
            return;
        }
        UnitCrewAdapter.setInCombat(this.unit, false);
        setDriverTurretTarget(heli, "");

        Vec3 padCenter = Vec3.atBottomCenterOf(depotPos).add(0.0D, 1.0D, 0.0D);
        double dHorizSq = horizDistSq(heli.position(), padCenter);
        boolean grounded = isSafelyGroundedAt(heli, padCenter.y, 0.55D);

        if (grounded && dHorizSq <= 3.8D * 3.8D) {
            VehicleCrewCoordinator.setVehicleStatus(heli, "PARKED");
            submit(heli, HeliFlightController.FlightMode.PARKED, padCenter,
                    heli.getYRot(), false, 0.0F, 0.0D, 0.0F);
            float hp = heli.getHealth();
            int energy = heli.hasEnergyStorage() ? heli.getEnergy() : 0;
            int ammo = VehicleWeapons.countArtilleryAmmo(heli);
            boolean makingProgress = this.lastDepotHp >= 0.0F
                    && (hp > this.lastDepotHp + 0.05F || energy > this.lastDepotEnergy || ammo > this.lastDepotAmmo);
            this.lastDepotHp = hp;
            this.lastDepotEnergy = energy;
            this.lastDepotAmmo = ammo;

            this.depotTotalTicks++;
            if (makingProgress) {
                this.parkDwellTicks = 30;
            } else {
                this.parkDwellTicks++;
            }
            boolean fullHp = hp >= heli.getMaxHealth() - 0.5F;
            boolean fullPower = !heli.hasEnergyStorage() || energy >= heli.getMaxEnergy() - 100;
            boolean needAmmo = VehicleWeapons.isVehicleLowAmmo(heli);
            if (this.depotTotalTicks >= 400
                    || this.parkDwellTicks >= 120
                    || (this.parkDwellTicks >= 30 && fullHp && fullPower && !needAmmo)) {
                boolean wasRtb = BoardVehicleGoal.isDepotRtb(this.unit);
                if (wasRtb) {
                    BoardVehicleGoal.markRtbCooldown(this.unit, sl.getGameTime() + 20L * 45L);
                }
                BoardVehicleGoal.clearParkDepot(this.unit);
                resetDepotProgress();
                boolean onDuty = this.unit instanceof PmcUnitEntity pmc && UnitChunkDutyGoal.dutyOf(pmc) != 0;
                if (wasRtb && onDuty) {
                    UnitCrewAdapter.data(this.unit).putBoolean(NBT_HELI_PARKED, false);
                    return;
                }
                UnitCrewAdapter.data(this.unit).putBoolean(NBT_HELI_PARKED, true);
                HeliTransportSupport.dismountCargoOnGround(heli, this.unit, false);
            }
            return;
        }
        resetDepotProgress();
        VehicleCrewCoordinator.setVehicleStatus(heli, BoardVehicleGoal.isDepotRtb(this.unit) ? "RTB" : "LANDING");

        if (dHorizSq > 16.0D * 16.0D || heli.onGround()) {
            double hopY = heli.onGround() ? Math.max(padCenter.y + 8.0D, heli.getY() + 8.0D) : padCenter.y + 20.0D;
            double transitY = Math.max(hopY,
                    HeliTerrainScanner.safeCruiseAltitude(heli, padCenter.x, padCenter.z, cruiseAgl * 0.85D));
            float flyYaw = yawTowards(heli.position(), padCenter);
            submit(heli, HeliFlightController.FlightMode.FLYING,
                    new Vec3(padCenter.x, transitY, padCenter.z),
                    flyYaw, false, 0.0F, 0.72D, 18.0F);
        } else {
            submit(heli, HeliFlightController.FlightMode.LANDING,
                    padCenter, heli.getYRot(), false, 0.0F, 0.24D, 8.0F);
        }
    }

    private boolean tickDepotQueueHold(VehicleEntity heli, BlockPos queuePos, double cruiseAgl) {
        if (!(heli.level() instanceof ServerLevel sl)) return false;
        if (!ClassSystemConfig.sbwDepotParkQueueWhenBusy()) {
            BoardVehicleGoal.clearDepotQueuePos(this.unit);
            return false;
        }
        if (sl.isLoaded(queuePos) && !sl.getBlockState(queuePos).is(SemcsRegistries.VEHICLE_DEPOT.get())) {
            BoardVehicleGoal.clearParkDepot(this.unit);
            return false;
        }
        if (heli.tickCount % 10 == 0) {
            BlockPos freePad = com.poseidon.sem_classsystem.world.DepotSavedData.get(sl).findNearestFreeFor(
                    sl, queuePos, 48.0D, UnitCrewAdapter.getOwnerUuid(this.unit),
                    pad -> BoardVehicleGoal.isPadFreeFor(sl, pad, heli), false);
            if (freePad != null) {
                if (BoardVehicleGoal.isDepotRtb(this.unit)) {
                    BoardVehicleGoal.setDepotRtb(this.unit, freePad);
                } else {
                    BoardVehicleGoal.setParkDepot(this.unit, freePad);
                }
                tickDepotLanding(heli, freePad, cruiseAgl);
                return true;
            }
        }
        UnitCrewAdapter.setInCombat(this.unit, false);
        setDriverTurretTarget(heli, "");
        VehicleCrewCoordinator.setVehicleStatus(heli, BoardVehicleGoal.isDepotRtb(this.unit) ? "RTB" : "LANDING");
        Vec3 stage = BoardVehicleGoal.depotStagingPoint(queuePos, heli, 16.0D);
        double holdY = Math.max(queuePos.getY() + 14.0D,
                HeliTerrainScanner.safeCruiseAltitude(heli, stage.x, stage.z, cruiseAgl * 0.65D));
        boolean far = horizDistSq(heli.position(), stage) > 8.0D * 8.0D;
        submit(heli, far ? HeliFlightController.FlightMode.FLYING : HeliFlightController.FlightMode.HOVER,
                new Vec3(stage.x, holdY, stage.z),
                far ? yawTowards(heli.position(), stage) : yawTowards(heli.position(), Vec3.atCenterOf(queuePos)),
                false, 0.0F, far ? 0.65D : 0.24D, far ? 16.0F : 8.0F);
        return true;
    }

    private boolean isSameDutyDimension(PmcUnitEntity pmc, VehicleEntity heli) {
        String dutyDim = pmc.getPersistentData().getString("semcs_duty_dim");
        if (dutyDim.isEmpty()) return true;
        return dutyDim.equals(heli.level().dimension().location().toString());
    }

    private boolean tickFlightDutyOrOrder(VehicleEntity heli, double cruiseAgl) {
        if (!(this.unit instanceof PmcUnitEntity pmc)) return false;

        int mode = UnitChunkDutyGoal.dutyOf(pmc);
        if (mode != 0 && isSameDutyDimension(pmc, heli)) {
            if (mode == UnitChunkDutyGoal.DUTY_ROUTE || mode == UnitChunkDutyGoal.DUTY_FLY_ROUTE) {
                long[] route = UnitChunkDutyGoal.dutyRoute(pmc);
                if (route.length > 0) {
                    CompoundTag tag = pmc.getPersistentData();
                    int idx = tag.contains("semcs_route_idx") ? tag.getInt("semcs_route_idx") : this.dutyRouteIdx;
                    if (idx < 0 || idx >= route.length) idx = 0;
                    BlockPos wp = BlockPos.of(route[idx]);
                    Vec3 dest = new Vec3(wp.getX() + 0.5D, wp.getY(), wp.getZ() + 0.5D);
                    if (horizDistSq(heli.position(), dest) <= 12.0D * 12.0D) {
                        idx = (idx + 1) % route.length;
                        wp = BlockPos.of(route[idx]);
                        dest = new Vec3(wp.getX() + 0.5D, wp.getY(), wp.getZ() + 0.5D);
                    }
                    this.dutyRouteIdx = idx;
                    tag.putInt("semcs_route_idx", idx);
                    double flyY = HeliTerrainScanner.safeCruiseAltitude(heli, dest.x, dest.z, cruiseAgl);
                    submit(heli, HeliFlightController.FlightMode.FLYING,
                            new Vec3(dest.x, flyY, dest.z),
                            yawTowards(heli.position(), dest), false, 0.0F, 0.90D, 26.0F);
                    return true;
                }
            } else if (mode == UnitChunkDutyGoal.DUTY_GUARD
                    || mode == UnitChunkDutyGoal.DUTY_PATROL
                    || mode == UnitChunkDutyGoal.DUTY_FLY_PATROL) {
                long[] chunks = UnitChunkDutyGoal.dutyChunks(pmc);
                int cx = UnitChunkDutyGoal.dutyChunkX(pmc);
                int cz = UnitChunkDutyGoal.dutyChunkZ(pmc);
                if (chunks.length > 0) {
                    int cIdx = (int) ((heli.level().getGameTime() / 200L) % chunks.length);
                    net.minecraft.world.level.ChunkPos cp = new net.minecraft.world.level.ChunkPos(chunks[cIdx]);
                    cx = cp.x;
                    cz = cp.z;
                }
                Vec3 dest = new Vec3(cx * 16.0D + 8.0D, heli.getY(), cz * 16.0D + 8.0D);
                double flyY = HeliTerrainScanner.safeCruiseAltitude(heli, dest.x, dest.z, cruiseAgl);
                boolean far = horizDistSq(heli.position(), dest) > 14.0D * 14.0D;
                submit(heli, far ? HeliFlightController.FlightMode.FLYING : HeliFlightController.FlightMode.HOVER,
                        new Vec3(dest.x, flyY, dest.z),
                        far ? yawTowards(heli.position(), dest) : heli.getYRot(), false, 0.0F, far ? 0.86D : 0.34D, 22.0F);
                return true;
            }
        }

        OrderType order = pmc.getOrder();
        if (order == OrderType.MOVE_TO_POSITION) {
            Vec3 dest = pmc.getMoveToTarget();
            if (dest != null && dest.lengthSqr() > 1.0E-4D) {
                if (horizDistSq(heli.position(), dest) > 8.5D * 8.5D) {
                    double flyY = HeliTerrainScanner.safeCruiseAltitude(heli, dest.x, dest.z, cruiseAgl);
                    submit(heli, HeliFlightController.FlightMode.FLYING,
                            new Vec3(dest.x, flyY, dest.z),
                            yawTowards(heli.position(), dest), false, 0.0F, 0.96D, 28.0F);
                    return true;
                }
                return false; // Arrived -> transition smoothly to idle hover & auto-land timer
            }
        } else if (order == OrderType.FOLLOW_COMMANDER
                || order == OrderType.FORM_WEDGE
                || order == OrderType.FORM_COLUMN) {
            UUID ownerId = pmc.getOwnerUUID();
            Player owner = ownerId != null ? heli.level().getPlayerByUUID(ownerId) : null;
            if (owner != null && owner.isAlive()) {
                double slotAng = (heli.getId() * 2.399963229728653D) % (Math.PI * 2.0D);
                double ring = 22.0D;
                Vec3 station = new Vec3(owner.getX() + Math.cos(slotAng) * ring, owner.getY(),
                        owner.getZ() + Math.sin(slotAng) * ring);
                double dSq = horizDistSq(heli.position(), station);
                if (this.followTransit) {
                    if (dSq <= 12.0D * 12.0D) this.followTransit = false;
                } else if (dSq > 26.0D * 26.0D) {
                    this.followTransit = true;
                }
                double flyY = Math.max(owner.getY() + 20.0D,
                        HeliTerrainScanner.safeCruiseAltitude(heli, station.x, station.z, cruiseAgl * 0.75D));
                submit(heli, this.followTransit ? HeliFlightController.FlightMode.FLYING : HeliFlightController.FlightMode.HOVER,
                        new Vec3(station.x, flyY, station.z),
                        this.followTransit ? yawTowards(heli.position(), station) : yawTowards(heli.position(), owner.position()),
                        false, 0.0F, this.followTransit ? 0.94D : 0.34D, this.followTransit ? 26.0F : 12.0F);
                return true;
            }
        }
        return false;
    }

    private boolean hasActiveFlightOrder(VehicleEntity heli) {
        if (!(this.unit instanceof PmcUnitEntity pmc)) return false;
        int mode = UnitChunkDutyGoal.dutyOf(pmc);
        if (mode != 0 && isSameDutyDimension(pmc, heli)
                && (mode == UnitChunkDutyGoal.DUTY_ROUTE || UnitChunkDutyGoal.isFlyDuty(mode)
                || mode == UnitChunkDutyGoal.DUTY_GUARD || mode == UnitChunkDutyGoal.DUTY_PATROL)) {
            return true;
        }
        OrderType order = pmc.getOrder();
        if (order == OrderType.FOLLOW_COMMANDER
                || order == OrderType.FORM_WEDGE
                || order == OrderType.FORM_COLUMN) {
            UUID ownerId = pmc.getOwnerUUID();
            Player owner = ownerId != null ? heli.level().getPlayerByUUID(ownerId) : null;
            return owner != null && owner.isAlive();
        }
        if (order == OrderType.MOVE_TO_POSITION) {
            Vec3 dest = pmc.getMoveToTarget();
            return dest != null && dest.lengthSqr() > 1.0E-4D && horizDistSq(heli.position(), dest) > 10.0D * 10.0D;
        }
        return false;
    }

    @Nullable
    private Vec3 currentOrderDest() {
        if (this.unit instanceof PmcUnitEntity pmc && pmc.getOrder() == OrderType.MOVE_TO_POSITION) {
            Vec3 dest = pmc.getMoveToTarget();
            return (dest != null && dest.lengthSqr() > 1.0E-4D) ? dest : null;
        }
        return null;
    }

    private static boolean isSafelyGroundedAt(VehicleEntity heli, double targetY, double margin) {
        if (heli.onGround()) return true;
        if (Math.abs(heli.getY() - targetY) > margin) return false;
        BlockPos below = heli.blockPosition().below();
        var level = heli.level();
        if (!level.getBlockState(below).getCollisionShape(level, below).isEmpty()) return true;
        BlockPos below2 = below.below();
        return !level.getBlockState(below2).getCollisionShape(level, below2).isEmpty();
    }

    @Nullable
    private Entity resolveTarget(VehicleEntity heli) {
        LivingEntity living = com.poseidon.sem_classsystem.compat.sbw.VehicleCrewCoordinator.resolvePrimaryTarget(
                heli, this.unit, ClassSystemConfig.sbwHeliEngageRange(), false);
        if (living != null) return living;
        return com.poseidon.sem_classsystem.compat.sbw.VehicleCrewCoordinator.resolveDesignatedTargetEntity(
                heli, this.unit);
    }

    private static void submit(VehicleEntity heli, HeliFlightController.FlightMode mode, Vec3 targetPos,
                               float yaw, boolean hasPitch, float pitchDeg, double maxSpeed, float maxTilt) {
        HeliFlightController.submitOrder(heli, mode, targetPos, yaw, hasPitch, pitchDeg, maxSpeed, maxTilt);
    }

    private static float yawTowards(Vec3 from, Vec3 to) {
        double dx = to.x - from.x;
        double dz = to.z - from.z;
        if (dx * dx + dz * dz < 1.0E-4D) return 0.0F;
        return (float) (Mth.atan2(-dx, dz) * (180.0D / Math.PI));
    }

    // Transport door gunners face sideways out the left (+1) or right (-1) doors: present that beam smoothly
    private static float sideGunnerYaw(Vec3 from, Vec3 to, int sideSign) {
        float bear = yawTowards(from, to);
        float side = sideSign >= 0 ? -78.0F : 78.0F;
        return Mth.wrapDegrees(bear + side);
    }

    private static double horizDistSq(Vec3 a, Vec3 b) {
        double dx = a.x - b.x;
        double dz = a.z - b.z;
        return dx * dx + dz * dz;
    }
}
