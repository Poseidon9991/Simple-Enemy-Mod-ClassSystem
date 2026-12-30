package com.poseidon.sem_classsystem.compat.sbw.air;

import com.atsuishio.superbwarfare.entity.vehicle.base.VehicleEntity;
import com.poseidon.sem_classsystem.compat.sbw.DragonRiseCompat;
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
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.NbtUtils;
import net.minecraft.nbt.Tag;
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
    private static final String NBT_HELI_LAND_DISMOUNT = "semcs_heli_land_dismount";
    private static final String NBT_HELI_TAKEOFF = "semcs_heli_takeoff";
    private static final String NBT_HELI_UNLOAD = "semcs_heli_unload";
    private static final String NBT_HELI_ORDER_SEQ = "semcs_heli_order_seq";
    private static final String NBT_HELI_AIRLIFT_DROP = "semcs_heli_airlift_drop";
    private static final String NBT_HELI_AIRLIFT_STAGE = "semcs_heli_airlift_stage";
    private static final String NBT_HELI_AIRLIFT_LANDED_AT = "semcs_heli_airlift_landed_at";
    private static final String NBT_HELI_AIRLIFT_ROSTER = "semcs_heli_airlift_roster";
    private static final byte AIRLIFT_NONE = 0;
    private static final byte AIRLIFT_PICKUP = 1;
    private static final byte AIRLIFT_INSERT = 2;
    private static final byte AIRLIFT_EXFIL = 3;

    private static final double MIN_LAND_HEIGHT_MARGIN = 0.65D;

    // Hull-scaled touchdown radius so wide transport helicopters (Blackhawk, Mi-8, Chinook)
    // settle cleanly onto pads/LZs instead of pogo-bouncing when touching down 4-5m off center.
    public static double computeLandingTouchdownRadius(float heliBbWidth, boolean isDepotPad) {
        return Math.max(isDepotPad ? 5.2D : 5.8D, heliBbWidth * 0.70D + 2.4D);
    }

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
    private int hotLzAbortTicks = 0;
    @Nullable private Vec3 hotLzBreakDest = null;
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

    private static void clearAirliftTags(CompoundTag tag) {
        tag.remove(NBT_HELI_AIRLIFT_DROP);
        tag.remove(NBT_HELI_AIRLIFT_STAGE);
        tag.remove(NBT_HELI_AIRLIFT_LANDED_AT);
        tag.remove(NBT_HELI_AIRLIFT_ROSTER);
    }

    public static void clearAirliftState(Mob pilot) {
        CompoundTag tag = UnitCrewAdapter.data(pilot);
        if (tag.getByte(NBT_HELI_AIRLIFT_STAGE) != AIRLIFT_NONE) {
            clearAirliftTags(tag);
            bumpOrderSeq(tag);
        }
    }

    public static void orderAirlift(Mob pilot, @Nullable BlockPos pickupPos, BlockPos dropPos,
                                    @Nullable List<UUID> expectedPassengers) {
        CompoundTag tag = UnitCrewAdapter.data(pilot);
        BoardVehicleGoal.clearParkDepot(pilot);
        BoardVehicleGoal.clearParkFieldSpot(pilot);
        tag.putLong(NBT_HELI_AIRLIFT_DROP, dropPos.asLong());
        tag.remove(NBT_HELI_AIRLIFT_LANDED_AT);
        tag.remove(NBT_HELI_AIRLIFT_ROSTER);
        tag.remove(NBT_HELI_UNLOAD);
        tag.remove(NBT_HELI_LAND_DISMOUNT);
        tag.remove(NBT_HELI_TAKEOFF);
        tag.putBoolean(NBT_HELI_PARKED, false);
        if (pickupPos != null) {
            tag.putByte(NBT_HELI_AIRLIFT_STAGE, AIRLIFT_PICKUP);
            tag.putLong(NBT_HELI_LAND_POS, pickupPos.asLong());
            if (expectedPassengers != null && !expectedPassengers.isEmpty()) {
                ListTag roster = new ListTag();
                for (UUID id : expectedPassengers) {
                    roster.add(NbtUtils.createUUID(id));
                }
                tag.put(NBT_HELI_AIRLIFT_ROSTER, roster);
            }
        } else {
            tag.putByte(NBT_HELI_AIRLIFT_STAGE, AIRLIFT_INSERT);
            tag.remove(NBT_HELI_LAND_POS);
        }
        bumpOrderSeq(tag);
    }

    public static void orderExfil(Mob pilot, BlockPos lzPos, @Nullable List<UUID> expectedPassengers) {
        CompoundTag tag = UnitCrewAdapter.data(pilot);
        BoardVehicleGoal.clearParkDepot(pilot);
        BoardVehicleGoal.clearParkFieldSpot(pilot);
        clearAirliftTags(tag);
        tag.putByte(NBT_HELI_AIRLIFT_STAGE, AIRLIFT_EXFIL);
        tag.putLong(NBT_HELI_LAND_POS, lzPos.asLong());
        tag.putBoolean(NBT_HELI_PARKED, false);
        tag.remove(NBT_HELI_TAKEOFF);
        tag.remove(NBT_HELI_UNLOAD);
        tag.remove(NBT_HELI_LAND_DISMOUNT);
        if (expectedPassengers != null && !expectedPassengers.isEmpty()) {
            ListTag roster = new ListTag();
            for (UUID id : expectedPassengers) {
                roster.add(NbtUtils.createUUID(id));
            }
            tag.put(NBT_HELI_AIRLIFT_ROSTER, roster);
        }
        bumpOrderSeq(tag);
    }

    public static void orderLandAt(Mob pilot, BlockPos pos) {
        CompoundTag tag = UnitCrewAdapter.data(pilot);
        clearAirliftTags(tag);
        tag.putLong(NBT_HELI_LAND_POS, pos.asLong());
        tag.remove(NBT_HELI_LAND_DISMOUNT);
        tag.putBoolean(NBT_HELI_PARKED, false);
        tag.remove(NBT_HELI_TAKEOFF);
        tag.remove(NBT_HELI_UNLOAD);
        bumpOrderSeq(tag);
    }

    public static void orderParkAt(Mob pilot, BlockPos pos) {
        CompoundTag tag = UnitCrewAdapter.data(pilot);
        clearAirliftTags(tag);
        tag.putLong(NBT_HELI_LAND_POS, pos.asLong());
        tag.putBoolean(NBT_HELI_LAND_DISMOUNT, true);
        tag.putBoolean(NBT_HELI_PARKED, false);
        tag.remove(NBT_HELI_TAKEOFF);
        tag.remove(NBT_HELI_UNLOAD);
        bumpOrderSeq(tag);
    }

    public static void orderTakeoff(Mob pilot) {
        CompoundTag tag = UnitCrewAdapter.data(pilot);
        clearAirliftTags(tag);
        tag.remove(NBT_HELI_LAND_POS);
        tag.remove(NBT_HELI_LAND_DISMOUNT);
        tag.putBoolean(NBT_HELI_PARKED, false);
        tag.putBoolean(NBT_HELI_TAKEOFF, true);
        tag.remove(NBT_HELI_UNLOAD);
        BoardVehicleGoal.clearParkDepot(pilot);
        BoardVehicleGoal.clearParkFieldSpot(pilot);
        bumpOrderSeq(tag);
    }

    public static void orderHoldParked(Mob pilot) {
        CompoundTag tag = UnitCrewAdapter.data(pilot);
        clearAirliftTags(tag);
        tag.remove(NBT_HELI_LAND_POS);
        tag.remove(NBT_HELI_LAND_DISMOUNT);
        tag.remove(NBT_HELI_TAKEOFF);
        tag.putBoolean(NBT_HELI_PARKED, true);
        tag.remove(NBT_HELI_UNLOAD);
        BoardVehicleGoal.clearParkFieldSpot(pilot);
        bumpOrderSeq(tag);
    }

    public static void clearHeliOrders(Mob pilot) {
        CompoundTag tag = UnitCrewAdapter.data(pilot);
        clearAirliftTags(tag);
        tag.remove(NBT_HELI_LAND_POS);
        tag.remove(NBT_HELI_LAND_DISMOUNT);
        tag.remove(NBT_HELI_TAKEOFF);
        tag.putBoolean(NBT_HELI_PARKED, false);
        tag.remove(NBT_HELI_UNLOAD);
        BoardVehicleGoal.clearParkFieldSpot(pilot);
        bumpOrderSeq(tag);
    }

    public static void clearFlightDestPreservePark(Mob pilot) {
        CompoundTag tag = UnitCrewAdapter.data(pilot);
        clearAirliftTags(tag);
        tag.remove(NBT_HELI_LAND_POS);
        tag.remove(NBT_HELI_LAND_DISMOUNT);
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
            if (!BoardVehicleGoal.hasAssignedVehicle(this.unit)) {
                BoardVehicleGoal.assignVehicle(this.unit, heli, 0);
            }
            // Freshly boarded owned helicopters stay safely parked until an explicit Launch / flight order
            if (UnitCrewAdapter.isOwned(this.unit) && heli.onGround()
                    && !tag.getBoolean(NBT_HELI_TAKEOFF)
                    && !tag.contains(NBT_HELI_LAND_POS)) {
                tag.putBoolean(NBT_HELI_PARKED, true);
            } else if (VehicleWeapons.hasFuelForFlight(heli, this.unit)) {
                FcpCompat.startEngineNow(heli);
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
        this.hotLzAbortTicks = 0;
        this.hotLzBreakDest = null;
        resetDepotProgress();
        UnitCrewAdapter.setInCombat(this.unit, false);
    }

    @Override
    public void tick() {
        if (!(this.unit.getVehicle() instanceof VehicleEntity heli)) return;
        this.activeVehicle = heli;
        HeliTransportSupport.tickActiveRopes(heli.level(), this.activeRopes);

        CompoundTag tag = UnitCrewAdapter.data(this.unit);
        if (!tag.getBoolean(NBT_HELI_PARKED)
                && VehicleWeapons.hasFuelForFlight(heli, this.unit)
                && FcpCompat.engineBlocked(heli)) {
            FcpCompat.holdEngineStart(heli);
        }
        if (this.decoyCooldown > 0) this.decoyCooldown--;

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
            this.hotLzAbortTicks = 0;
            this.hotLzBreakDest = null;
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
                        && AircraftCountermeasures.deployFlareAndChaff(heli, this.unit, false)) {
                    this.decoyCooldown = 22;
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

        // Emergency forced landing when airborne below bailout HP (auto-dismount crew once on deck!)
        BlockPos depotPos = BoardVehicleGoal.getParkDepot(this.unit);
        if (!heli.onGround()
                && hpFrac <= (float) ClassSystemConfig.sbwVehicleBailoutHpFrac()
                && depotPos == null
                && !tag.contains(NBT_HELI_LAND_POS)) {
            Vec3 emergencySpot = findCachedLandingSpot(heli, heli.blockPosition(), 24);
            BlockPos emPos = emergencySpot != null ? BlockPos.containing(emergencySpot) : heli.blockPosition();
            tag.putLong(NBT_HELI_LAND_POS, emPos.asLong());
            tag.putBoolean(NBT_HELI_LAND_DISMOUNT, true);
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

        // 3B. Two-stage Troop Airlift (Pickup -> Insert & Auto-Deploy) + Exfil Pickup Hold
        byte airliftStage = tag.getByte(NBT_HELI_AIRLIFT_STAGE);
        if (airliftStage == AIRLIFT_PICKUP) {
            tickAirliftPickupHold(heli, tag);
            return;
        }
        if (airliftStage == AIRLIFT_EXFIL) {
            tickExfilPickupHold(heli, tag);
            return;
        }

        // 3C. Hard No-Fuel Ground Lock: owned PMC/BHQ helicopter cannot launch or spool with 0 energy
        //     Checked before AIRLIFT_INSERT so an empty-fuel transport heli never tries to lift off.
        if ((heli.onGround() || tag.getBoolean(NBT_HELI_PARKED) || tag.getBoolean(NBT_HELI_TAKEOFF))
                && !VehicleWeapons.hasFuelForFlight(heli, this.unit)) {
            boolean triedLaunch = tag.getBoolean(NBT_HELI_TAKEOFF) || airliftStage == AIRLIFT_INSERT;
            if (triedLaunch) {
                tag.remove(NBT_HELI_TAKEOFF);
                if (airliftStage == AIRLIFT_INSERT) {
                    tag.remove(NBT_HELI_AIRLIFT_STAGE);
                    tag.remove(NBT_HELI_AIRLIFT_DROP);
                    tag.remove(NBT_HELI_AIRLIFT_LANDED_AT);
                    tag.remove(NBT_HELI_AIRLIFT_ROSTER);
                }
                notifyOwner(heli, "[Aircraft] " + heli.getDisplayName().getString()
                        + " has 0% fuel — recharge before launching!", net.minecraft.ChatFormatting.RED);
            }
            tag.putBoolean(NBT_HELI_PARKED, true);
            UnitCrewAdapter.setInCombat(this.unit, false);
            setDriverTurretTarget(heli, "");
            VehicleCrewCoordinator.setVehicleStatus(heli, "NO FUEL");
            submit(heli, HeliFlightController.FlightMode.PARKED, heli.position(),
                    heli.getYRot(), false, 0.0F, 0.0D, 0.0F);
            return;
        }

        if (airliftStage == AIRLIFT_INSERT) {
            if (tickAirliftInsert(heli, tag, cruiseAgl)) {
                return;
            }
        }

        boolean hasPlayerAboard = HeliTransportSupport.hasPlayerPassenger(heli);

        // 4. Target acquisition & Combat / Move / Patrol logic
        OrderType order = (this.unit instanceof PmcUnitEntity pmc) ? pmc.getOrder() : OrderType.FREE_FIRE;
        boolean ceaseFire = order == OrderType.CEASE_FIRE;
        boolean holdPos = order == OrderType.HOLD_POSITION
                && (!(this.unit instanceof PmcUnitEntity pmc) || UnitChunkDutyGoal.dutyOf(pmc) == 0);
        boolean moveOrder = order == OrderType.MOVE_TO_POSITION;
        boolean followOrder = order == OrderType.FOLLOW_COMMANDER
                || order == OrderType.FORM_WEDGE
                || order == OrderType.FORM_COLUMN;
        Entity designatedTarget = ceaseFire ? null
                : VehicleCrewCoordinator.resolveDesignatedTargetEntity(heli, this.unit);
        Entity target = ceaseFire ? null
                : (designatedTarget != null ? designatedTarget : resolveTarget(heli));
        if (ceaseFire) {
            setDriverTurretTarget(heli, "");
        }

        // Wake owned helicopter from PARKED ONLY on explicit Launch, flight order, or explicit attack target
        // (never auto-launch on passive nearby mobs right after boarding while teammates are still boarding!).
        boolean hasMovementOrder = hasActiveFlightOrder(heli);
        if (tag.getBoolean(NBT_HELI_PARKED)) {
            if (!UnitCrewAdapter.isOwned(this.unit) || tag.getBoolean(NBT_HELI_TAKEOFF)
                    || hasMovementOrder || (designatedTarget != null && !ceaseFire)) {
                tag.putBoolean(NBT_HELI_PARKED, false);
                tag.remove(NBT_HELI_TAKEOFF);
                this.idleHoverTicks = 0;
                if (FcpCompat.isFcp(heli) && VehicleWeapons.hasFuelForFlight(heli, this.unit)) {
                    FcpCompat.startEngineNow(heli);
                }
            } else {
                UnitCrewAdapter.setInCombat(this.unit, false);
                setDriverTurretTarget(heli, "");
                if (!hasPlayerAboard
                        && heli.tickCount % 40 == 20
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

        // Transport helicopter auto-deployment ONLY when airborne approaching enemy, Move dest, or Follow commander
        // (never auto-kick cargo troops back out while grounded or while teammates are still boarding!).
        if (!heli.onGround() && !hasPlayerAboard && HullClassifier.isTransportHelicopter(heli)
                && HeliTransportSupport.hasDeployableCargo(heli, this.unit)) {
            Vec3 dropAnchor = target != null ? target.position() : currentOrderDest(heli);
            if (dropAnchor != null) {
                double dHorizSq = horizDistSq(heli.position(), dropAnchor);
                if (dHorizSq <= 22.0D * 22.0D) {
                    if (tryStartSmartCargoDeploy(heli, dropAnchor)) {
                        return;
                    }
                }
            }
        }

        // 4B. Explicit player movement orders (MOVE_TO_POSITION / distant FOLLOW) beat distant chasing,
        //     but nearby hostile aircraft / combat vehicles still trigger immediate self-defense & engagement!
        boolean closeVehicleThreat = target != null && !ceaseFire
                && ((VehicleWeapons.isAirEntity(target) && heli.distanceToSqr(target) <= 135.0D * 135.0D)
                || (VehicleWeapons.isArmoredTarget(target) && heli.distanceToSqr(target) <= 105.0D * 105.0D)
                || VehicleCrewCoordinator.wasDamagedRecently(heli, 45L));
        if (designatedTarget == null && !closeVehicleThreat && moveOrder && this.unit instanceof PmcUnitEntity pmc) {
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
        if (designatedTarget == null && !closeVehicleThreat && followOrder && target != null && this.unit instanceof PmcUnitEntity pmc) {
            UUID ownerId = pmc.getOwnerUUID();
            Player owner = ownerId != null ? heli.level().getPlayerByUUID(ownerId) : null;
            if (owner != null && owner.isAlive() && owner.getVehicle() != heli
                    && horizDistSq(heli.position(), owner.position()) > 84.0D * 84.0D) {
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
            if (holdPos && designatedTarget == null) {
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

        if (!hasPlayerAboard
                && heli.level() instanceof ServerLevel sl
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
        if (!hasPlayerAboard
                && UnitCrewAdapter.isOwned(this.unit)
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
                // Smooth circular orbit presenting the occupied door gunner side toward target:
                // sidePref = +1 (left door) needs orbitDir = -1 (CCW, target on left);
                // sidePref = -1 (right door) needs orbitDir = +1 (CW, target on right).
                int sidePref = com.poseidon.sem_classsystem.compat.sbw.VehicleCrewCoordinator.preferredDoorGunnerSide(heli);
                double orbitDir = doorGunnerOrbitDirection(sidePref, heli.getId());
                if (Double.isNaN(this.orbitAngleRad)) {
                    this.orbitAngleRad = Math.atan2(hp.z - tp.z, hp.x - tp.x);
                } else {
                    this.orbitAngleRad += orbitDir * 0.015D;
                }
                destX = tp.x + Math.cos(this.orbitAngleRad) * desiredStandoff;
                destZ = tp.z + Math.sin(this.orbitAngleRad) * desiredStandoff;
                mode = HeliFlightController.FlightMode.FLYING;
                aimYaw = sideGunnerYaw(hp, tp, -(int) orbitDir);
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
            CompoundTag tag = UnitCrewAdapter.data(this.unit);
            if (tag.getByte(NBT_HELI_AIRLIFT_STAGE) == AIRLIFT_INSERT) {
                clearAirliftTags(tag);
                if (!tryPostAirliftAutoRtb(heli)) {
                    notifyOwner(heli, String.format("Airlift troops fast-roped at [%d, %d]",
                            heli.getBlockX(), heli.getBlockZ()), net.minecraft.ChatFormatting.GREEN);
                }
            }
        }
    }

    private boolean tryPostAirliftAutoRtb(VehicleEntity heli) {
        if (!(heli.level() instanceof ServerLevel sl)) return false;
        if (!HullClassifier.isTransportHelicopter(heli)) return false;
        if (HeliTransportSupport.hasPlayerPassenger(heli)) return false;
        if (HeliTransportSupport.hasArmedDoorGunner(heli, this.unit)) return false;
        UUID owner = UnitCrewAdapter.getOwnerUuid(this.unit);
        if (owner == null) return false;
        BlockPos freePad = com.poseidon.sem_classsystem.world.DepotSavedData.get(sl)
                .findNearestFreeForKind(sl, heli.blockPosition(), 512.0D, owner,
                        com.poseidon.sem_classsystem.world.DepotSavedData.KIND_DEPOT,
                        pad -> BoardVehicleGoal.isPadFreeFor(sl, pad, heli), false);
        if (freePad == null) return false;
        BoardVehicleGoal.setDepotRtb(this.unit, freePad);
        notifyOwner(heli, String.format("Airlift deployed — transport RTB to Depot [%d, %d]",
                freePad.getX(), freePad.getZ()), net.minecraft.ChatFormatting.AQUA);
        return true;
    }

    private void notifyOwner(VehicleEntity heli, String msg, net.minecraft.ChatFormatting color) {
        if (!(heli.level() instanceof ServerLevel sl)) return;
        UUID ownerId = UnitCrewAdapter.getOwnerUuid(this.unit);
        if (ownerId == null) return;
        var owner = sl.getServer().getPlayerList().getPlayer(ownerId);
        if (owner != null) {
            owner.displayClientMessage(net.minecraft.network.chat.Component.literal(msg).withStyle(color), true);
        }
    }

    private void tickAirliftPickupHold(VehicleEntity heli, CompoundTag tag) {
        UnitCrewAdapter.setInCombat(this.unit, false);
        setDriverTurretTarget(heli, "");
        VehicleCrewCoordinator.setVehicleStatus(heli, "BOARDING");
        submit(heli, HeliFlightController.FlightMode.PARKED, heli.position(),
                heli.getYRot(), false, 0.0F, 0.0D, 0.0F);

        long now = heli.level().getGameTime();
        long landedAt = tag.getLong(NBT_HELI_AIRLIFT_LANDED_AT);
        if (landedAt <= 0L) {
            landedAt = now;
            tag.putLong(NBT_HELI_AIRLIFT_LANDED_AT, landedAt);
        }
        long waited = now - landedAt;

        boolean full = heli.getPassengers().size() >= heli.getMaxPassengers();
        boolean hardTimeout = waited >= 320L;
        if (!full && !hardTimeout && (heli.tickCount % 10 != 0)) {
            return;
        }

        UUID heliUuid = heli.getUUID();
        List<Mob> waiting = new ArrayList<>();
        java.util.Set<Integer> seenIds = new java.util.HashSet<>();
        int unloadedCount = 0;

        // Resolve exact expected airlift roster from NBT (works at any loaded distance)
        if (heli.level() instanceof ServerLevel sl && tag.contains(NBT_HELI_AIRLIFT_ROSTER, Tag.TAG_LIST)) {
            ListTag roster = tag.getList(NBT_HELI_AIRLIFT_ROSTER, Tag.TAG_INT_ARRAY);
            ListTag remainingRoster = new ListTag();
            for (int i = 0; i < roster.size(); i++) {
                UUID uid = NbtUtils.loadUUID(roster.get(i));
                Entity e = sl.getEntity(uid);
                if (e == null) {
                    // Keep unloaded unit in roster until it loads or hard timeout triggers
                    remainingRoster.add(NbtUtils.createUUID(uid));
                    unloadedCount++;
                    continue;
                }
                if (e instanceof Mob m && m.isAlive() && UnitCrewAdapter.isCrewCapable(m)) {
                    if (m.getVehicle() == heli) {
                        continue; // safely boarded
                    }
                    if (!m.isPassenger()) {
                        remainingRoster.add(NbtUtils.createUUID(uid));
                        if (seenIds.add(m.getId())) {
                            waiting.add(m);
                        }
                    }
                }
            }
            if (remainingRoster.isEmpty()) {
                tag.remove(NBT_HELI_AIRLIFT_ROSTER);
            } else {
                tag.put(NBT_HELI_AIRLIFT_ROSTER, remainingRoster);
            }
        }

        // Also catch any local ground unit assigned to board this helicopter
        for (Mob m : heli.level().getEntitiesOfClass(Mob.class,
                heli.getBoundingBox().inflate(56.0D, 24.0D, 56.0D),
                cand -> cand.isAlive() && !cand.isPassenger()
                        && UnitCrewAdapter.isCrewCapable(cand)
                        && BoardVehicleGoal.isAssignedToVehicle(cand, heliUuid))) {
            if (seenIds.add(m.getId())) {
                waiting.add(m);
            }
        }

        // Rescue stuck or unreachable units so nobody is left behind before takeoff
        if (!full && !waiting.isEmpty()) {
            int slotIdx = 0;
            for (Mob u : waiting) {
                if (heli.getPassengers().size() >= heli.getMaxPassengers()) {
                    full = true;
                    break;
                }
                if (!BoardVehicleGoal.isAssignedToVehicle(u, heliUuid)) {
                    BoardVehicleGoal.assignVehicle(u, heli, -1);
                }
                double distSq = u.distanceToSqr(heli);
                boolean stuckOrFar = waited >= 100L
                        && (distSq > 36.0D * 36.0D || u.getNavigation().isDone() || u.getNavigation().isStuck());
                boolean overdue = waited >= 140L && distSq > 5.5D * 5.5D;
                if (stuckOrFar || overdue) {
                    teleportNearHeliForBoarding(u, heli, slotIdx);
                    distSq = u.distanceToSqr(heli);
                }
                if (waited >= 170L && distSq <= 9.0D * 9.0D) {
                    BoardVehicleGoal.seatUnitNow(u, heli);
                }
                slotIdx++;
            }
            waiting.removeIf(u -> !u.isAlive() || u.isPassenger());
            full = heli.getPassengers().size() >= heli.getMaxPassengers();
        }

        if (!full && !hardTimeout && (!waiting.isEmpty() || unloadedCount > 0)) {
            return;
        }

        // Clear any leftover assignment only if heli is completely full or hard-timed-out
        int missed = waiting.size() + unloadedCount;
        for (Mob leftover : waiting) {
            BoardVehicleGoal.clearVehicle(leftover);
        }
        tag.remove(NBT_HELI_AIRLIFT_ROSTER);
        tag.remove(NBT_HELI_AIRLIFT_LANDED_AT);
        if (HeliTransportSupport.hasDeployableCargo(heli, this.unit) && tag.contains(NBT_HELI_AIRLIFT_DROP)) {
            BlockPos dropPos = BlockPos.of(tag.getLong(NBT_HELI_AIRLIFT_DROP));
            tag.putByte(NBT_HELI_AIRLIFT_STAGE, AIRLIFT_INSERT);
            tag.putBoolean(NBT_HELI_PARKED, false);
            this.idleHoverTicks = 0;
            bumpOrderSeq(tag);
            if (hardTimeout && missed > 0) {
                notifyOwner(heli, String.format("Airlift departing (%d unit(s) unreachable) -> [%d, %d]",
                        missed, dropPos.getX(), dropPos.getZ()), net.minecraft.ChatFormatting.YELLOW);
            } else {
                notifyOwner(heli, String.format("Airlift airborne -> inserting at [%d, %d]",
                        dropPos.getX(), dropPos.getZ()), net.minecraft.ChatFormatting.AQUA);
            }
        } else {
            clearAirliftTags(tag);
            tag.putBoolean(NBT_HELI_PARKED, true);
            if (missed > 0) {
                notifyOwner(heli, String.format("Airlift cancelled: %d unit(s) could not reach LZ.", missed),
                        net.minecraft.ChatFormatting.YELLOW);
            }
        }
    }

    // Holds Exfil helicopter safely landed on the LZ until all recalled free troops board
    // (rescuing/teleporting stuck units so nobody is left behind), then stays PARKED for next orders.
    private void tickExfilPickupHold(VehicleEntity heli, CompoundTag tag) {
        UnitCrewAdapter.setInCombat(this.unit, false);
        setDriverTurretTarget(heli, "");
        VehicleCrewCoordinator.setVehicleStatus(heli, "EXFIL");
        submit(heli, HeliFlightController.FlightMode.PARKED, heli.position(),
                heli.getYRot(), false, 0.0F, 0.0D, 0.0F);

        long now = heli.level().getGameTime();
        long landedAt = tag.getLong(NBT_HELI_AIRLIFT_LANDED_AT);
        if (landedAt <= 0L) {
            landedAt = now;
            tag.putLong(NBT_HELI_AIRLIFT_LANDED_AT, landedAt);
        }
        long waited = now - landedAt;
        boolean full = heli.getPassengers().size() >= heli.getMaxPassengers();
        boolean hardTimeout = waited >= 320L;
        if (!full && !hardTimeout && (heli.tickCount % 10 != 0)) {
            return;
        }

        UUID heliUuid = heli.getUUID();
        List<Mob> waiting = new ArrayList<>();
        java.util.Set<Integer> seenIds = new java.util.HashSet<>();
        int unloadedCount = 0;

        if (heli.level() instanceof ServerLevel sl && tag.contains(NBT_HELI_AIRLIFT_ROSTER, Tag.TAG_LIST)) {
            ListTag roster = tag.getList(NBT_HELI_AIRLIFT_ROSTER, Tag.TAG_INT_ARRAY);
            ListTag remainingRoster = new ListTag();
            for (int i = 0; i < roster.size(); i++) {
                UUID uid = NbtUtils.loadUUID(roster.get(i));
                Entity e = sl.getEntity(uid);
                if (e == null) {
                    remainingRoster.add(NbtUtils.createUUID(uid));
                    unloadedCount++;
                    continue;
                }
                if (e instanceof Mob m && m.isAlive() && UnitCrewAdapter.isCrewCapable(m)) {
                    if (m.getVehicle() == heli) continue;
                    if (!m.isPassenger()) {
                        remainingRoster.add(NbtUtils.createUUID(uid));
                        if (seenIds.add(m.getId())) {
                            waiting.add(m);
                        }
                    }
                }
            }
            if (remainingRoster.isEmpty()) {
                tag.remove(NBT_HELI_AIRLIFT_ROSTER);
            } else {
                tag.put(NBT_HELI_AIRLIFT_ROSTER, remainingRoster);
            }
        }

        for (Mob m : heli.level().getEntitiesOfClass(Mob.class,
                heli.getBoundingBox().inflate(64.0D, 24.0D, 64.0D),
                cand -> cand.isAlive() && !cand.isPassenger()
                        && UnitCrewAdapter.isCrewCapable(cand)
                        && BoardVehicleGoal.isAssignedToVehicle(cand, heliUuid))) {
            if (seenIds.add(m.getId())) {
                waiting.add(m);
            }
        }

        if (!full && !waiting.isEmpty()) {
            int slotIdx = 0;
            for (Mob u : waiting) {
                if (heli.getPassengers().size() >= heli.getMaxPassengers()) {
                    full = true;
                    break;
                }
                if (!BoardVehicleGoal.isAssignedToVehicle(u, heliUuid)) {
                    BoardVehicleGoal.assignVehicle(u, heli, -1);
                }
                double distSq = u.distanceToSqr(heli);
                boolean stuckOrFar = waited >= 80L
                        && (distSq > 28.0D * 28.0D || u.getNavigation().isDone() || u.getNavigation().isStuck());
                boolean overdue = waited >= 110L && distSq > 5.5D * 5.5D;
                if (stuckOrFar || overdue) {
                    teleportNearHeliForBoarding(u, heli, slotIdx);
                    distSq = u.distanceToSqr(heli);
                }
                if (waited >= 130L && distSq <= 9.0D * 9.0D) {
                    BoardVehicleGoal.seatUnitNow(u, heli);
                }
                slotIdx++;
            }
            waiting.removeIf(u -> !u.isAlive() || u.isPassenger());
            full = heli.getPassengers().size() >= heli.getMaxPassengers();
        }

        if (!full && !hardTimeout && (!waiting.isEmpty() || unloadedCount > 0)) {
            return;
        }

        for (Mob leftover : waiting) {
            BoardVehicleGoal.clearVehicle(leftover);
        }
        clearAirliftTags(tag);
        tag.putBoolean(NBT_HELI_PARKED, true);
        int aboard = Math.max(0, heli.getPassengers().size() - 1);
        notifyOwner(heli, String.format("Exfil complete: %d passenger(s) aboard — ready for orders", aboard),
                net.minecraft.ChatFormatting.GREEN);
    }

    private static void teleportNearHeliForBoarding(Mob unit, VehicleEntity heli, int slotIdx) {
        var level = heli.level();
        double baseYawRad = Math.toRadians(heli.getYRot());
        double sideDist = heli.getBbWidth() * 0.5D + 1.6D;
        BlockPos.MutableBlockPos check = new BlockPos.MutableBlockPos();

        // Try 8 radial positions around the helicopter for dry, non-hazardous, 2-block-clear ground
        for (int attempt = 0; attempt < 8; attempt++) {
            double ang = baseYawRad + ((slotIdx + attempt) * (Math.PI * 0.25D)) + Math.PI * 0.5D;
            double tx = heli.getX() + Math.cos(ang) * sideDist;
            double tz = heli.getZ() + Math.sin(ang) * sideDist;
            int bx = Mth.floor(tx);
            int bz = Mth.floor(tz);
            if (!level.hasChunk(bx >> 4, bz >> 4)) continue;
            if (HeliTerrainScanner.isWaterOrHazard(level, bx, bz)) continue;
            int surfY = HeliTerrainScanner.surfaceAtLoaded(level, bx, bz);
            if (surfY == Integer.MIN_VALUE || Math.abs(surfY - heli.getY()) > 6.0D) continue;
            check.set(bx, surfY, bz);
            if (level.getBlockState(check).blocksMotion()) continue;
            check.set(bx, surfY + 1, bz);
            if (level.getBlockState(check).blocksMotion()) continue;
            if (!level.getFluidState(check.set(bx, surfY, bz)).isEmpty()) continue;
            unit.getNavigation().stop();
            unit.fallDistance = 0.0F;
            unit.teleportTo(bx + 0.5D, surfY, bz + 0.5D);
            return;
        }

        // Safe fallback right at the helicopter's own hull if all surrounding blocks are water/walls
        unit.getNavigation().stop();
        unit.fallDistance = 0.0F;
        unit.teleportTo(heli.getX(), heli.getY() + 0.2D, heli.getZ());
    }

    private boolean tickAirliftInsert(VehicleEntity heli, CompoundTag tag, double cruiseAgl) {
        if (!tag.contains(NBT_HELI_AIRLIFT_DROP)
                || !HeliTransportSupport.hasDeployableCargo(heli, this.unit)) {
            clearAirliftTags(tag);
            return false;
        }
        tag.putBoolean(NBT_HELI_PARKED, false);
        this.idleHoverTicks = 0;
        resetDepotProgress();

        BlockPos dropPos = BlockPos.of(tag.getLong(NBT_HELI_AIRLIFT_DROP));
        Vec3 dropVec = Vec3.atCenterOf(dropPos);
        if (horizDistSq(heli.position(), dropVec) <= 22.0D * 22.0D) {
            if (tryStartSmartCargoDeploy(heli, dropVec)) {
                return true;
            }
        }
        VehicleCrewCoordinator.setVehicleStatus(heli, "AIRLIFT");
        double flyY = HeliTerrainScanner.safeCruiseAltitude(heli, dropVec.x, dropVec.z, cruiseAgl);
        submit(heli, HeliFlightController.FlightMode.FLYING,
                new Vec3(dropVec.x, flyY, dropVec.z),
                yawTowards(heli.position(), dropVec), false, 0.0F, 0.98D, 28.0F);
        return true;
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
        int surfY = HeliTerrainScanner.surfaceAtLoaded(heli.level(), rawTarget.getX(), rawTarget.getZ());
        double fallbackY = surfY != Integer.MIN_VALUE ? surfY : (rawTarget.getY() + 1.0D);
        Vec3 touchTarget = pad != null ? pad : new Vec3(rawTarget.getX() + 0.5D, fallbackY, rawTarget.getZ() + 0.5D);
        double dHorizSq = horizDistSq(heli.position(), touchTarget);
        double acceptR = computeLandingTouchdownRadius(heli.getBbWidth(), false);

        boolean grounded = isSafelyGroundedAt(heli, touchTarget.y, MIN_LAND_HEIGHT_MARGIN);
        if (grounded && dHorizSq <= (acceptR + 1.5D) * (acceptR + 1.5D)) {
            AircraftCountermeasures.refillCountermeasures(heli);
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
                    boolean wasAirlift = tag.getByte(NBT_HELI_AIRLIFT_STAGE) == AIRLIFT_INSERT;
                    tag.remove(NBT_HELI_LAND_POS);
                    tag.remove(NBT_HELI_UNLOAD);
                    this.unloadAfterLand = false;
                    if (wasAirlift) {
                        clearAirliftTags(tag);
                        tag.putBoolean(NBT_HELI_PARKED, false);
                        if (!tryPostAirliftAutoRtb(heli)) {
                            tag.putBoolean(NBT_HELI_TAKEOFF, true);
                            notifyOwner(heli, String.format("Airlift troops deployed at [%d, %d]",
                                    heli.getBlockX(), heli.getBlockZ()), net.minecraft.ChatFormatting.GREEN);
                        }
                    } else {
                        tag.putBoolean(NBT_HELI_PARKED, true);
                    }
                }
                submit(heli, HeliFlightController.FlightMode.PARKED, touchTarget,
                        heli.getYRot(), false, 0.0F, 0.0D, 0.0F);
                return;
            }
            CompoundTag tag = UnitCrewAdapter.data(this.unit);
            byte stage = tag.getByte(NBT_HELI_AIRLIFT_STAGE);
            boolean wasAirlift = unloadCargo && stage == AIRLIFT_INSERT;
            boolean dismountOnPark = tag.getBoolean(NBT_HELI_LAND_DISMOUNT);
            tag.remove(NBT_HELI_LAND_POS);
            tag.remove(NBT_HELI_LAND_DISMOUNT);
            tag.remove(NBT_HELI_UNLOAD);
            this.unloadAfterLand = false;
            if (wasAirlift) {
                clearAirliftTags(tag);
                tag.putBoolean(NBT_HELI_PARKED, false);
                tag.putBoolean(NBT_HELI_TAKEOFF, true);
            } else if (stage == AIRLIFT_PICKUP || stage == AIRLIFT_EXFIL) {
                // Keep stage active so tickAirliftPickupHold / tickExfilPickupHold takes over on next tick
                tag.putBoolean(NBT_HELI_PARKED, false);
            } else if (dismountOnPark && !HeliTransportSupport.hasPlayerPassenger(heli)) {
                parkAndDismountCrew(heli);
                return;
            } else {
                tag.putBoolean(NBT_HELI_PARKED, true);
            }
            submit(heli, HeliFlightController.FlightMode.PARKED, touchTarget,
                    heli.getYRot(), false, 0.0F, 0.0D, 0.0F);
            return;
        }

        // Hot-LZ abort: if a transport helicopter carrying troops takes hostile fire while descending
        // into an LZ, pop flares+chaff and either fast-rope immediately (low over dry ground) or break out laterally.
        if (this.hotLzAbortTicks > 0 && this.hotLzBreakDest != null) {
            this.hotLzAbortTicks--;
            VehicleCrewCoordinator.setVehicleStatus(heli, "EVADING");
            submit(heli, HeliFlightController.FlightMode.FLYING, this.hotLzBreakDest,
                    yawTowards(heli.position(), this.hotLzBreakDest), false, 0.0F, 1.02D, 30.0F);
            if (this.hotLzAbortTicks == 0) {
                this.hotLzBreakDest = null;
            }
            return;
        }
        if (unloadCargo && !heli.onGround()
                && HeliTransportSupport.hasDeployableCargo(heli, this.unit)
                && VehicleCrewCoordinator.wasDamagedRecently(heli, 35L)) {
            double curAgl = PlaneTerrainScanner.aglAt(heli);
            if (curAgl >= 5.0D && curAgl <= 26.0D) {
                if (this.decoyCooldown <= 0 && AircraftCountermeasures.deployFlareAndChaff(heli, this.unit, false)) {
                    this.decoyCooldown = 22;
                }
                if (curAgl <= 16.5D && !HeliTerrainScanner.isWaterOrHazard(heli.level(), heli.getBlockX(), heli.getBlockZ())) {
                    this.transportRappelActive = true;
                    int surf = HeliTerrainScanner.surfaceAtLoaded(heli.level(), heli.getBlockX(), heli.getBlockZ());
                    double rapY = (surf == Integer.MIN_VALUE ? heli.getY() : surf) + 10.5D;
                    this.rappelSpot = new Vec3(heli.getX(), rapY, heli.getZ());
                    this.rappelSettleTicks = 0;
                    this.rappelTotalTicks = 0;
                    VehicleCrewCoordinator.setVehicleStatus(heli, "RAPPEL");
                    return;
                }
                double yawRad = Math.toRadians(heli.getYRot() + ((heli.getId() & 1) == 0 ? 110.0D : -110.0D));
                double breakX = heli.getX() - Math.sin(yawRad) * 48.0D;
                double breakZ = heli.getZ() + Math.cos(yawRad) * 48.0D;
                double breakY = HeliTerrainScanner.safeCruiseAltitude(heli, breakX, breakZ, Math.max(24.0D, cruiseAgl * 0.85D));
                this.hotLzBreakDest = new Vec3(breakX, breakY, breakZ);
                this.hotLzAbortTicks = 55;
                VehicleCrewCoordinator.setVehicleStatus(heli, "EVADING");
                notifyOwner(heli, "[Transport] Hot LZ! Popping flares & breaking off!", net.minecraft.ChatFormatting.GOLD);
                submit(heli, HeliFlightController.FlightMode.FLYING, this.hotLzBreakDest,
                        yawTowards(heli.position(), this.hotLzBreakDest), false, 0.0F, 1.02D, 30.0F);
                return;
            }
        }

        VehicleCrewCoordinator.setVehicleStatus(heli, "LANDING");
        if (dHorizSq > 16.0D * 16.0D) {
            double transitY = Math.max(touchTarget.y + 16.0D,
                    HeliTerrainScanner.safeCruiseAltitude(heli, touchTarget.x, touchTarget.z, cruiseAgl * 0.85D));
            float flyYaw = yawTowards(heli.position(), touchTarget);
            submit(heli, HeliFlightController.FlightMode.FLYING,
                    new Vec3(touchTarget.x, transitY, touchTarget.z),
                    flyYaw, false, 0.0F, 0.78D, 20.0F);
        } else {
            // Smooth obstacle-free LANDING glide straight onto LZ (no 3.5m pogo-bounce loop!)
            float landYaw = dHorizSq > 4.5D * 4.5D ? yawTowards(heli.position(), touchTarget) : heli.getYRot();
            submit(heli, HeliFlightController.FlightMode.LANDING,
                    touchTarget, landYaw, false, 0.0F, 0.45D, 10.0F);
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

        // VehicleDepotBlock has empty collision shape -> real ground deck is depotPos.getY()!
        Vec3 padCenter = Vec3.atBottomCenterOf(depotPos);
        double dHorizSq = horizDistSq(heli.position(), padCenter);
        double acceptR = computeLandingTouchdownRadius(heli.getBbWidth(), true);
        boolean grounded = isSafelyGroundedAt(heli, padCenter.y, 1.0D);

        if (grounded && dHorizSq <= (acceptR + 2.0D) * (acceptR + 2.0D)) {
            AircraftCountermeasures.refillCountermeasures(heli);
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
                this.parkDwellTicks = 10;
            } else {
                this.parkDwellTicks++;
            }
            boolean wasRtb = BoardVehicleGoal.isDepotRtb(this.unit);
            boolean fullHp = hp >= heli.getMaxHealth() - 0.5F;
            boolean fullPower = !heli.hasEnergyStorage() || energy >= heli.getMaxEnergy() - 100;
            boolean needAmmo = VehicleWeapons.isVehicleLowAmmo(heli);
            int idleFinishTicks = wasRtb ? 90 : 25;
            if (this.depotTotalTicks >= (wasRtb ? 360 : 200)
                    || this.parkDwellTicks >= idleFinishTicks
                    || (this.parkDwellTicks >= 15 && fullHp && fullPower && !needAmmo)) {
                if (wasRtb) {
                    BoardVehicleGoal.markRtbCooldown(this.unit, sl.getGameTime() + 20L * 45L);
                    BoardVehicleGoal.clearParkDepot(this.unit);
                    resetDepotProgress();
                    UnitCrewAdapter.data(this.unit).remove(NBT_HELI_TAKEOFF);
                    boolean onDuty = this.unit instanceof PmcUnitEntity pmc && UnitChunkDutyGoal.dutyOf(pmc) != 0;
                    if (onDuty) {
                        UnitCrewAdapter.data(this.unit).putBoolean(NBT_HELI_PARKED, false);
                        return;
                    }
                    UnitCrewAdapter.data(this.unit).putBoolean(NBT_HELI_PARKED, true);
                    return;
                }
                // Explicit "Park at Depot" order: stop rotors and dismount crew neatly onto the pad!
                // (If a human player is still riding aboard, keep pilot seated until player steps out.)
                if (HeliTransportSupport.hasPlayerPassenger(heli)) {
                    BoardVehicleGoal.clearParkDepot(this.unit);
                    resetDepotProgress();
                    UnitCrewAdapter.data(this.unit).putBoolean(NBT_HELI_PARKED, true);
                } else {
                    parkAndDismountCrew(heli);
                }
            }
            return;
        }
        resetDepotProgress();
        VehicleCrewCoordinator.setVehicleStatus(heli, BoardVehicleGoal.isDepotRtb(this.unit) ? "RTB" : "LANDING");

        if (dHorizSq > 16.0D * 16.0D) {
            double transitY = Math.max(padCenter.y + 16.0D,
                    HeliTerrainScanner.safeCruiseAltitude(heli, padCenter.x, padCenter.z, cruiseAgl * 0.85D));
            float flyYaw = yawTowards(heli.position(), padCenter);
            submit(heli, HeliFlightController.FlightMode.FLYING,
                    new Vec3(padCenter.x, transitY, padCenter.z),
                    flyYaw, false, 0.0F, 0.78D, 20.0F);
        } else {
            // Smooth obstacle-free LANDING glide straight onto Depot pad (zero hovering/pogo-bouncing!)
            float landYaw = dHorizSq > 4.5D * 4.5D ? yawTowards(heli.position(), padCenter) : heli.getYRot();
            submit(heli, HeliFlightController.FlightMode.LANDING,
                    padCenter, landYaw, false, 0.0F, 0.45D, 10.0F);
        }
    }

    private void parkAndDismountCrew(VehicleEntity heli) {
        BoardVehicleGoal.clearParkDepot(this.unit);
        resetDepotProgress();
        UnitCrewAdapter.data(this.unit).putBoolean(NBT_HELI_PARKED, true);
        VehicleCrewCoordinator.setVehicleStatus(heli, "PARKED");
        submit(heli, HeliFlightController.FlightMode.PARKED, heli.position(),
                heli.getYRot(), false, 0.0F, 0.0D, 0.0F);
        List<Entity> passengers = new ArrayList<>(heli.getPassengers());
        for (Entity p : passengers) {
            if (p instanceof Mob mob && UnitCrewAdapter.isCrewCapable(mob)) {
                BoardVehicleGoal.clearVehicle(mob);
                BoardVehicleGoal.rememberParkedVehicle(mob, heli);
                mob.stopRiding();
                if (mob instanceof PmcUnitEntity pmc && pmc.getOrder() != OrderType.CEASE_FIRE) {
                    pmc.setOrder(OrderType.HOLD_POSITION);
                }
            }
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
            if (owner != null && owner.isAlive() && owner.getVehicle() != heli) {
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
            return owner != null && owner.isAlive() && owner.getVehicle() != heli;
        }
        if (order == OrderType.MOVE_TO_POSITION) {
            Vec3 dest = pmc.getMoveToTarget();
            return dest != null && dest.lengthSqr() > 1.0E-4D && horizDistSq(heli.position(), dest) > 10.0D * 10.0D;
        }
        return false;
    }

    @Nullable
    private Vec3 currentOrderDest(VehicleEntity heli) {
        if (!(this.unit instanceof PmcUnitEntity pmc)) return null;
        OrderType order = pmc.getOrder();
        if (order == OrderType.MOVE_TO_POSITION) {
            Vec3 dest = pmc.getMoveToTarget();
            return (dest != null && dest.lengthSqr() > 1.0E-4D) ? dest : null;
        }
        if (order == OrderType.FOLLOW_COMMANDER
                || order == OrderType.FORM_WEDGE
                || order == OrderType.FORM_COLUMN) {
            UUID ownerId = pmc.getOwnerUUID();
            Player owner = ownerId != null ? heli.level().getPlayerByUUID(ownerId) : null;
            if (owner != null && owner.isAlive() && owner.getVehicle() != heli) {
                return owner.position();
            }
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
        Entity designated = com.poseidon.sem_classsystem.compat.sbw.VehicleCrewCoordinator
                .resolveDesignatedTargetEntity(heli, this.unit);
        if (designated != null) {
            return designated;
        }
        double range = ClassSystemConfig.sbwHeliEngageRange();
        Entity primary = com.poseidon.sem_classsystem.compat.sbw.VehicleCrewCoordinator.resolvePrimaryTarget(
                heli, this.unit, range, false);
        if (primary != null) {
            return primary;
        }
        // Query allied ground radar datalink so attack helicopters also receive teammate air contacts
        if (heli.level() instanceof ServerLevel sl && VehicleWeapons.controlsVehicleWeapon(this.unit)) {
            Entity cued = com.poseidon.sem_classsystem.compat.sbw.RadarDatalink.queryForAircraft(
                    sl, heli, this.unit, Math.max(range, 240.0D));
            if (cued != null) {
                return cued;
            }
        }
        return null;
    }

    private static void submit(VehicleEntity heli, HeliFlightController.FlightMode mode, Vec3 targetPos,
                               float yaw, boolean hasPitch, float pitchDeg, double maxSpeed, float maxTilt) {
        if (DragonRiseCompat.isAirship(heli)) {
            driveAirshipInputs(heli, mode, targetPos, yaw);
            return;
        }
        HeliFlightController.submitOrder(heli, mode, targetPos, yaw, hasPitch, pitchDeg, maxSpeed, maxTilt);
    }

    // DragonRise AirshipVehicle (SD-905, Test Ship) runs AirshipEngineUtils instead of SBW helicopterEngine,
    // so drive its native WASD / vertical inputs directly.
    private static void driveAirshipInputs(VehicleEntity ship, HeliFlightController.FlightMode mode,
                                           Vec3 targetPos, float desiredYaw) {
        boolean parked = mode == HeliFlightController.FlightMode.PARKED;
        if (parked) {
            ship.setForwardInputDown(false);
            ship.setBackInputDown(false);
            ship.setLeftInputDown(false);
            ship.setRightInputDown(false);
            ship.setUpInputDown(false);
            ship.setDownInputDown(!ship.onGround());
            return;
        }
        double dx = targetPos.x - ship.getX();
        double dy = targetPos.y - ship.getY();
        double dz = targetPos.z - ship.getZ();
        double distSq = dx * dx + dz * dz;
        float aimYaw = distSq > 9.0D ? (float) (Mth.atan2(-dx, dz) * (180.0D / Math.PI)) : desiredYaw;
        float yawErr = Mth.wrapDegrees(aimYaw - ship.getYRot());
        ship.setLeftInputDown(yawErr < -4.0F);
        ship.setRightInputDown(yawErr > 4.0F);
        ship.setForwardInputDown(distSq > 9.0D && Math.abs(yawErr) < 65.0F);
        ship.setBackInputDown(false);
        ship.setUpInputDown(dy > 1.2D);
        ship.setDownInputDown(dy < -1.5D && !ship.onGround());
    }

    private static float yawTowards(Vec3 from, Vec3 to) {
        double dx = to.x - from.x;
        double dz = to.z - from.z;
        if (dx * dx + dz * dz < 1.0E-4D) return 0.0F;
        return (float) (Mth.atan2(-dx, dz) * (180.0D / Math.PI));
    }

    // sidePref = +1 (left door) -> orbitDir = -1 (CCW, target on left);
    // sidePref = -1 (right door) -> orbitDir = +1 (CW, target on right).
    public static double doorGunnerOrbitDirection(int sidePref, int entityId) {
        return sidePref != 0 ? -(double) sidePref : (((entityId & 1) == 0) ? 1.0D : -1.0D);
    }

    // Door gunners face sideways out the left (+1) or right (-1) doors: present that beam smoothly
    // In Minecraft yaw: left of forward is yaw - 90 deg, so to place target (at bear) on the LEFT (+1),
    // nose must point at bear + 78 deg; to place target on the RIGHT (-1), nose points at bear - 78 deg.
    public static float sideGunnerYaw(Vec3 from, Vec3 to, int sideSign) {
        float bear = yawTowards(from, to);
        float side = sideSign >= 0 ? 78.0F : -78.0F;
        return Mth.wrapDegrees(bear + side);
    }

    private static double horizDistSq(Vec3 a, Vec3 b) {
        double dx = a.x - b.x;
        double dz = a.z - b.z;
        return dx * dx + dz * dz;
    }
}
