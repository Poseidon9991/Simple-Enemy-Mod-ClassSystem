package com.poseidon.sem_classsystem.compat.sbw.air;

import com.atsuishio.superbwarfare.entity.vehicle.base.VehicleEntity;
import com.poseidon.sem_classsystem.block.RunwayBlock;
import com.poseidon.sem_classsystem.compat.sbw.DragonRiseCompat;
import com.poseidon.sem_classsystem.compat.sbw.FcpCompat;
import com.poseidon.sem_classsystem.compat.sbw.HullClassifier;
import com.poseidon.sem_classsystem.compat.sbw.MortarSupport;
import com.poseidon.sem_classsystem.compat.sbw.UltimaRatioCompat;
import com.poseidon.sem_classsystem.compat.sbw.UnitCrewAdapter;
import com.poseidon.sem_classsystem.compat.sbw.VehicleCrewCoordinator;
import com.poseidon.sem_classsystem.compat.sbw.VehicleWeapons;
import com.poseidon.sem_classsystem.compat.sbw.ground.BoardVehicleGoal;
import com.poseidon.sem_classsystem.config.ClassSystemConfig;
import com.poseidon.sem_classsystem.entity.ai.UnitChunkDutyGoal;
import com.poseidon.sem_classsystem.registry.SemcsRegistries;
import com.poseidon.sem_classsystem.world.DepotSavedData;
import net.minecraft.core.BlockPos;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.ai.goal.Goal;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.Vec3;
import net.nekoyuni.SimpleEnemyMod.entity.ai.orders.OrderType;
import net.nekoyuni.SimpleEnemyMod.entity.unit.PmcUnitEntity;

import javax.annotation.Nullable;
import java.util.EnumSet;
import java.util.UUID;

// Pilot AI goal (seat 0) for Superb Warfare & Ultima Ratio fixed-wing aircraft (starting with A-10A Warthog):
// - Starts grounded owned aircraft PARKED on Runway / tarmac until woken by order or threat.
// - Smooth 2-tier takeoff: runway ground roll along RunwayBlock / clear strip, or STOL climb if boxed in.
// - Attack-run racetrack loop: INGRESS -> ATTACK_RUN (GAU-8 / Rockets / CCIP Bombs / AGM-65) -> PULL_UP -> EGRESS.
// - Hard GPWS pull-up safety floor + flare decoys when locked or taking fire.
// - Smooth 2-stage aligned glideslope landing onto RunwayBlock pads or clear strips, with Depot-queue support.
public class DriveAirplaneGoal extends Goal {

    private static final String NBT_PLANE_PARKED = "semcs_plane_parked";
    private static final String NBT_PLANE_LAND_POS = "semcs_plane_land_pos";
    private static final String NBT_PLANE_LAND_DISMOUNT = "semcs_plane_land_dismount";
    private static final String NBT_PLANE_TAKEOFF = "semcs_plane_takeoff";
    private static final String NBT_PLANE_ORDER_SEQ = "semcs_plane_order_seq";

    public static final int AIR_MODE_MULTIROLE = 0;
    public static final int AIR_MODE_CAP = 1;
    public static final int AIR_MODE_CAS = 2;
    public static final String NBT_PLANE_AIR_MODE = "semcs_plane_air_mode";

    private enum AttackPhase {
        INGRESS,
        ATTACK_RUN,
        PULL_UP,
        EGRESS
    }

    private enum DogfightPhase {
        BVR_INTERCEPT,
        CRANK,
        BVR_PUMP,
        WVR_PURSUIT,
        HIGH_YOYO,
        DEFENSIVE_BREAK
    }

    // Pure helper for Pugachev's Cobra 3-stage maneuver profile (30 ticks total):
    // Stage 1 (rem 30..20): violent -80 deg high-AoA pitch-up + airbrake deceleration
    // Stage 2 (rem 19..12): rapid +10 deg nose-drop recovery & steep roll onto notch heading
    // Stage 3 (rem 11..1):  full afterburner perpendicular breakaway
    public static int computeCobraStage(int remainingTicks) {
        if (remainingTicks <= 0) return 0;
        if (remainingTicks >= 20) return 1;
        if (remainingTicks >= 12) return 2;
        return 3;
    }

    // Level bomb runs must fly over the target to cross the CCIP release point (~20-45m ahead)
    // instead of pulling up early at 54m before releasing a single bomb.
    public static double computeAttackRunMinPullDist(boolean isBomb, boolean tom6, boolean stuka) {
        if (tom6) return 10.0D;
        if (isBomb) return stuka ? 24.0D : 8.0D;
        return 36.0D;
    }

    public static final int ORDER_GATE_HOLD = 0;
    public static final int ORDER_GATE_MOVE = 1;
    public static final int ORDER_GATE_FOLLOW = 2;

    // Pure combat-engagement gate for ordered fixed-wing aircraft (unit-testable):
    // ensures fighters & CAS planes auto-engage hostile aircraft & vehicles on HOLD, MOVE, and FOLLOW/ESCORT
    // instead of silently suppressing combat whenever orbit radius (>175m) exceeds a tight leash.
    public static boolean shouldEngageDuringOrder(int orderGate, boolean targetIsAir,
                                                  double distPlaneToTarget, double distAnchorToPlane,
                                                  double distAnchorToTarget, double roleOrbitRadius,
                                                  boolean underThreat) {
        if (underThreat) return true;
        double selfRange = targetIsAir ? 260.0D : 190.0D;
        if (distPlaneToTarget <= selfRange) return true;
        return switch (orderGate) {
            case ORDER_GATE_HOLD -> {
                double holdZone = Math.max(targetIsAir ? 360.0D : 260.0D, roleOrbitRadius + (targetIsAir ? 185.0D : 110.0D));
                yield distAnchorToTarget <= holdZone;
            }
            case ORDER_GATE_MOVE -> {
                double destZone = Math.max(targetIsAir ? 380.0D : 280.0D, roleOrbitRadius + (targetIsAir ? 200.0D : 130.0D));
                yield distAnchorToTarget <= destZone;
            }
            case ORDER_GATE_FOLLOW -> {
                double leashRadius = roleOrbitRadius + 145.0D;
                yield distAnchorToPlane <= leashRadius
                        || distAnchorToTarget <= Math.max(targetIsAir ? 360.0D : 260.0D, leashRadius);
            }
            default -> true;
        };
    }

    private final Mob unit;
    @Nullable
    private VehicleEntity activeVehicle;

    private AttackPhase attackPhase = AttackPhase.INGRESS;
    private DogfightPhase dogfightPhase = DogfightPhase.WVR_PURSUIT;
    private int dogfightPhaseTicks = 0;
    private int dogfightTurnSign = 1;
    private int phaseTicks = 0;
    private Vec3 ingressAnchor = null;
    private Vec3 egressAnchor = null;
    private int bombCooldown = 0;
    private int bombDropCount = 0;
    private int missileLockTicks = 0;
    private int missileSalvoOnPass = 0;
    private int rocketBurstCount = 0;
    private int committedAttackSlot = -1;
    private boolean cannonCooling = false;
    private int decoyCooldown = 0;
    private int evadeTicks = 0;
    private int evadeBreakSign = 1;
    private float evadeBreakYaw = 0.0F;
    private int cobraTicks = 0;
    private int cobraCooldown = 0;
    private float cobraEntryYaw = 0.0F;
    private float cobraBreakYaw = 0.0F;
    private int paradropCooldown = 0;
    private boolean cargoDroppedOnPass = false;
    private int lastOrderSeq = -1;

    private PlaneTerrainScanner.TakeoffPlan takeoffPlan = null;
    private PlaneTerrainScanner.ApproachPlan approachPlan = null;
    private BlockPos approachTargetPos = null;
    private boolean approachPlanLoaded = false;
    private boolean passedIaf = false;
    private boolean landingRollout = false;
    private int rolloutTicks = 0;

    private double orbitAngleRad = Double.NaN;
    private Vec3 orbitCenter = null;
    private int dutyRouteIdx = 0;

    // Runway pad dwell / rearm progress
    private int parkDwellTicks = 0;
    private int depotTotalTicks = 0;
    private float lastDepotHp = -1.0F;
    private int lastDepotEnergy = -1;
    private int lastDepotAmmo = -1;
    private boolean rtbAlertSent = false;

    public DriveAirplaneGoal(Mob unit) {
        this.unit = unit;
        this.setFlags(EnumSet.of(Flag.MOVE, Flag.LOOK));
    }

    private static void bumpOrderSeq(CompoundTag tag) {
        tag.putInt(NBT_PLANE_ORDER_SEQ, tag.getInt(NBT_PLANE_ORDER_SEQ) + 1);
    }

    public static void orderLandAt(Mob pilot, BlockPos pos) {
        CompoundTag tag = UnitCrewAdapter.data(pilot);
        tag.putLong(NBT_PLANE_LAND_POS, pos.asLong());
        tag.remove(NBT_PLANE_LAND_DISMOUNT);
        tag.putBoolean(NBT_PLANE_PARKED, false);
        tag.remove(NBT_PLANE_TAKEOFF);
        bumpOrderSeq(tag);
    }

    public static void orderParkAt(Mob pilot, BlockPos pos) {
        CompoundTag tag = UnitCrewAdapter.data(pilot);
        tag.putLong(NBT_PLANE_LAND_POS, pos.asLong());
        tag.putBoolean(NBT_PLANE_LAND_DISMOUNT, true);
        tag.putBoolean(NBT_PLANE_PARKED, false);
        tag.remove(NBT_PLANE_TAKEOFF);
        bumpOrderSeq(tag);
    }

    public static void orderTakeoff(Mob pilot) {
        CompoundTag tag = UnitCrewAdapter.data(pilot);
        tag.remove(NBT_PLANE_LAND_POS);
        tag.remove(NBT_PLANE_LAND_DISMOUNT);
        tag.putBoolean(NBT_PLANE_PARKED, false);
        tag.putBoolean(NBT_PLANE_TAKEOFF, true);
        BoardVehicleGoal.clearParkDepot(pilot);
        BoardVehicleGoal.clearParkFieldSpot(pilot);
        bumpOrderSeq(tag);
    }

    public static void orderHoldParked(Mob pilot) {
        CompoundTag tag = UnitCrewAdapter.data(pilot);
        tag.remove(NBT_PLANE_LAND_POS);
        tag.remove(NBT_PLANE_LAND_DISMOUNT);
        tag.remove(NBT_PLANE_TAKEOFF);
        tag.putBoolean(NBT_PLANE_PARKED, true);
        BoardVehicleGoal.clearParkFieldSpot(pilot);
        bumpOrderSeq(tag);
    }

    public static void clearPlaneOrders(Mob pilot) {
        CompoundTag tag = UnitCrewAdapter.data(pilot);
        tag.remove(NBT_PLANE_LAND_POS);
        tag.remove(NBT_PLANE_LAND_DISMOUNT);
        tag.remove(NBT_PLANE_TAKEOFF);
        tag.putBoolean(NBT_PLANE_PARKED, false);
        BoardVehicleGoal.clearParkFieldSpot(pilot);
        bumpOrderSeq(tag);
    }

    public static void clearFlightDestPreservePark(Mob pilot) {
        CompoundTag tag = UnitCrewAdapter.data(pilot);
        tag.remove(NBT_PLANE_LAND_POS);
        tag.remove(NBT_PLANE_LAND_DISMOUNT);
        tag.remove(NBT_PLANE_TAKEOFF);
        BoardVehicleGoal.clearParkFieldSpot(pilot);
        bumpOrderSeq(tag);
    }

    public static boolean isPlaneParked(Mob pilot) {
        return UnitCrewAdapter.data(pilot).getBoolean(NBT_PLANE_PARKED);
    }

    public static int getAirMode(Mob pilot) {
        return Mth.clamp(UnitCrewAdapter.data(pilot).getInt(NBT_PLANE_AIR_MODE), AIR_MODE_MULTIROLE, AIR_MODE_CAS);
    }

    public static void setAirMode(Mob pilot, int mode) {
        CompoundTag tag = UnitCrewAdapter.data(pilot);
        tag.putInt(NBT_PLANE_AIR_MODE, Mth.clamp(mode, AIR_MODE_MULTIROLE, AIR_MODE_CAS));
        bumpOrderSeq(tag);
    }

    @Override
    public boolean canUse() {
        if (!UnitCrewAdapter.canFlyAirplanes(this.unit)) return false;
        if (!(this.unit.getVehicle() instanceof VehicleEntity vehicle)) return false;
        if (vehicle.isWreck()) return false;
        if (!HullClassifier.isAirplaneHull(vehicle)) return false;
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

    private void resetAttackState() {
        this.attackPhase = AttackPhase.INGRESS;
        this.dogfightPhase = DogfightPhase.WVR_PURSUIT;
        this.dogfightPhaseTicks = 0;
        this.phaseTicks = 0;
        this.ingressAnchor = null;
        this.egressAnchor = null;
        this.missileLockTicks = 0;
        this.missileSalvoOnPass = 0;
        this.bombDropCount = 0;
        this.rocketBurstCount = 0;
        this.committedAttackSlot = -1;
        this.cannonCooling = false;
    }

    @Override
    public void start() {
        resetDepotProgress();
        resetAttackState();
        this.takeoffPlan = null;
        this.approachPlan = null;
        this.approachTargetPos = null;
        this.passedIaf = false;
        this.landingRollout = false;
        this.rolloutTicks = 0;
        this.orbitAngleRad = Double.NaN;
        this.orbitCenter = null;
        this.rtbAlertSent = false;

        CompoundTag tag = UnitCrewAdapter.data(this.unit);
        this.lastOrderSeq = tag.getInt(NBT_PLANE_ORDER_SEQ);
        if (this.unit.getVehicle() instanceof VehicleEntity plane) {
            this.activeVehicle = plane;
            DragonRiseCompat.ensureAircraftMode(plane);
            if (!BoardVehicleGoal.hasAssignedVehicle(this.unit)) {
                BoardVehicleGoal.assignVehicle(this.unit, plane, 0);
            }
            if (UnitCrewAdapter.isOwned(this.unit) && plane.onGround()
                    && !tag.getBoolean(NBT_PLANE_TAKEOFF)
                    && !tag.contains(NBT_PLANE_LAND_POS)) {
                tag.putBoolean(NBT_PLANE_PARKED, true);
            } else if (VehicleWeapons.hasFuelForFlight(plane, this.unit)) {
                FcpCompat.startEngineNow(plane);
            }
        }
    }

    @Override
    public void stop() {
        VehicleEntity plane = this.unit.getVehicle() instanceof VehicleEntity v ? v : this.activeVehicle;
        if (plane != null) {
            PlaneFlightController.release(plane);
            VehicleCrewCoordinator.setVehicleStatus(plane, "");
        }
        UltimaRatioCompat.clearHarmTargetChoice(this.unit.getUUID());
        this.activeVehicle = null;
        this.rtbAlertSent = false;
        resetDepotProgress();
        resetAttackState();
        UnitCrewAdapter.setInCombat(this.unit, false);
    }

    @Override
    public void tick() {
        if (!(this.unit.getVehicle() instanceof VehicleEntity plane)) return;
        this.activeVehicle = plane;

        CompoundTag tag = UnitCrewAdapter.data(this.unit);
        if (!tag.getBoolean(NBT_PLANE_PARKED)
                && VehicleWeapons.hasFuelForFlight(plane, this.unit)
                && FcpCompat.engineBlocked(plane)) {
            FcpCompat.holdEngineStart(plane);
        }
        DragonRiseCompat.ensureAircraftMode(plane);
        if (this.decoyCooldown > 0) this.decoyCooldown--;
        if (this.bombCooldown > 0) this.bombCooldown--;
        if (this.paradropCooldown > 0) this.paradropCooldown--;
        if (this.cobraCooldown > 0) this.cobraCooldown--;

        int seq = tag.getInt(NBT_PLANE_ORDER_SEQ);
        if (seq != this.lastOrderSeq) {
            this.lastOrderSeq = seq;
            this.takeoffPlan = null;
            this.approachPlan = null;
            this.approachTargetPos = null;
            this.passedIaf = false;
            this.landingRollout = false;
            this.rolloutTicks = 0;
            this.orbitCenter = null;
        }

        double cruiseAgl = ClassSystemConfig.sbwPlaneCruiseAgl();
        if (!plane.onGround() && plane.level() instanceof ServerLevel slRadar) {
            com.poseidon.sem_classsystem.compat.sbw.RadarDatalink.tickAiAirborneRadarEmitter(slRadar, plane, this.unit);
        }

        // 0. Missile Defense, Flare Timing & Pugachev's Cobra Super-Maneuver (highest airborne priority)
        if (!plane.onGround()) {
            if (this.cobraTicks > 0) {
                closeStealthBayIfF35(plane);
                UltimaRatioCompat.setA400mRampOpen(plane, false);
                UnitCrewAdapter.setInCombat(this.unit, true);
                VehicleCrewCoordinator.setVehicleStatus(plane, "COBRA");
                tickCobraManeuver(plane, cruiseAgl);
                return;
            }
            VehicleWeapons.IncomingMissileThreat missileThreat =
                    (plane.tickCount & 1) == 0 || this.evadeTicks > 0
                            ? VehicleWeapons.findNearestIncomingMissile(plane, this.unit)
                            : null;
            if (missileThreat != null) {
                if (missileThreat.inFlareWindow() && this.decoyCooldown <= 0
                        && AircraftCountermeasures.deployFlareAndChaff(plane, this.unit, false)) {
                    this.decoyCooldown = 18;
                    this.evadeBreakSign = -this.evadeBreakSign;
                }
                // Agile fighters/attack jets trigger Pugachev's Cobra when a missile closes inside critical range!
                boolean heavyAir = plane.getBbWidth() > 14.0F;
                double curAgl = PlaneTerrainScanner.aglAt(plane);
                if (!heavyAir && !VehicleWeapons.isTom6(plane)
                        && missileThreat.critical()
                        && this.cobraCooldown <= 0
                        && curAgl >= 48.0D) {
                    if (this.decoyCooldown <= 6 && AircraftCountermeasures.deployFlareAndChaff(plane, this.unit, true)) {
                        this.decoyCooldown = 18;
                    }
                    startCobraManeuver(plane, missileThreat.missilePos());
                    VehicleCrewCoordinator.recordAircraftDistress(plane, missileThreat.missile().getOwner());
                    closeStealthBayIfF35(plane);
                    UltimaRatioCompat.setA400mRampOpen(plane, false);
                    UnitCrewAdapter.setInCombat(this.unit, true);
                    VehicleCrewCoordinator.setVehicleStatus(plane, "COBRA");
                    tickCobraManeuver(plane, cruiseAgl);
                    return;
                }
                if (missileThreat.inFlareWindow() || missileThreat.distance() <= 165.0D) {
                    VehicleCrewCoordinator.recordAircraftDistress(plane, missileThreat.missile().getOwner());
                    closeStealthBayIfF35(plane);
                    UltimaRatioCompat.setA400mRampOpen(plane, false);
                    UnitCrewAdapter.setInCombat(this.unit, true);
                    VehicleCrewCoordinator.setVehicleStatus(plane, "EVADING");
                    tickMissileEvasion(plane, missileThreat, cruiseAgl);
                    return;
                }
            } else if (this.evadeTicks > 0) {
                this.evadeTicks--;
                closeStealthBayIfF35(plane);
                VehicleCrewCoordinator.setVehicleStatus(plane, "EVADING");
                boolean heavy = plane.getBbWidth() > 14.0F;
                double agl = PlaneTerrainScanner.aglAt(plane);
                float pitch = (agl < 46.0D || this.evadeTicks < 14) ? -18.0F : 12.0F;
                submit(plane, PlaneFlightController.FlightMode.CRUISE,
                        new Vec3(plane.getX(), Math.max(plane.getY() + 18.0D,
                                PlaneTerrainScanner.safeCruiseAltitude(plane, plane.getX(), plane.getZ(), cruiseAgl)), plane.getZ()),
                        this.evadeBreakYaw, true, pitch, heavy ? 1.24D : 1.42D, heavy ? 42.0F : 80.0F, false, false);
                return;
            }
        } else {
            this.evadeTicks = 0;
            this.cobraTicks = 0;
        }

        // 1. Runway Pad RTB / Parking
        BlockPos runwayPos = BoardVehicleGoal.getParkDepot(this.unit);
        if (runwayPos != null) {
            closeStealthBayIfF35(plane);
            UltimaRatioCompat.setA400mRampOpen(plane, false);
            tickRunwayLanding(plane, runwayPos, cruiseAgl);
            return;
        }
        BlockPos queuePos = BoardVehicleGoal.getDepotQueuePos(this.unit);
        if (queuePos != null && tickRunwayQueueOrbit(plane, queuePos, cruiseAgl)) {
            closeStealthBayIfF35(plane);
            UltimaRatioCompat.setA400mRampOpen(plane, false);
            return;
        }

        // 2. Explicit "Land Here" order
        if (tag.contains(NBT_PLANE_LAND_POS)) {
            closeStealthBayIfF35(plane);
            UltimaRatioCompat.setA400mRampOpen(plane, false);
            BlockPos landPos = BlockPos.of(tag.getLong(NBT_PLANE_LAND_POS));
            tickControlledLanding(plane, landPos, cruiseAgl);
            return;
        }

        // 3. Target & Mission Resolution (Radio CAS/Gunship/Airdrop mission OR combat target)
        HullClassifier.Role planeRole = HullClassifier.roleOf(plane);
        OrderType order = (this.unit instanceof PmcUnitEntity pmc) ? pmc.getOrder() : OrderType.FREE_FIRE;
        boolean ceaseFire = order == OrderType.CEASE_FIRE;
        boolean holdPos = order == OrderType.HOLD_POSITION && !hasActiveDuty(plane);
        boolean moveOrder = order == OrderType.MOVE_TO_POSITION;
        boolean followOrder = order == OrderType.FOLLOW_COMMANDER
                || order == OrderType.FORM_WEDGE
                || order == OrderType.FORM_COLUMN;
        // 3B. Hard No-Fuel Ground Lock: owned PMC/BHQ aircraft cannot spool or take off with 0 energy!
        if ((plane.onGround() || tag.getBoolean(NBT_PLANE_PARKED) || tag.getBoolean(NBT_PLANE_TAKEOFF))
                && !VehicleWeapons.hasFuelForFlight(plane, this.unit)) {
            boolean triedLaunch = tag.getBoolean(NBT_PLANE_TAKEOFF);
            if (triedLaunch) {
                tag.remove(NBT_PLANE_TAKEOFF);
                if (plane.level() instanceof ServerLevel sl) {
                    UUID ownerId = UnitCrewAdapter.getOwnerUuid(this.unit);
                    ServerPlayer owner = ownerId != null ? sl.getServer().getPlayerList().getPlayer(ownerId) : null;
                    if (owner != null) {
                        owner.displayClientMessage(Component.literal(
                                "[Aircraft] " + plane.getDisplayName().getString()
                                        + " has 0% fuel — recharge at Runway/Depot first!")
                                .withStyle(net.minecraft.ChatFormatting.RED), true);
                    }
                }
            }
            tag.putBoolean(NBT_PLANE_PARKED, true);
            closeStealthBayIfF35(plane);
            UnitCrewAdapter.setInCombat(this.unit, false);
            VehicleCrewCoordinator.setVehicleStatus(plane, "NO FUEL");
            submit(plane, PlaneFlightController.FlightMode.PARKED, plane.position(),
                    plane.getYRot(), false, 0.0F, 0.0D, 0.0F, true, true);
            return;
        }

        Vec3 casMission = MortarSupport.snapMissionAutoYIfLoaded(this.unit);
        Entity designatedTarget = (casMission == null && !ceaseFire
                && planeRole != HullClassifier.Role.PLANE_TRANSPORT)
                ? VehicleCrewCoordinator.resolveDesignatedTargetEntity(plane, this.unit)
                : null;
        Entity target = (casMission != null || designatedTarget != null || ceaseFire
                || planeRole == HullClassifier.Role.PLANE_TRANSPORT)
                ? null : resolveTarget(plane);
        Entity designatedEmptyVeh = designatedTarget;
        if (ceaseFire) {
            this.unit.setTarget(null);
        }
        boolean hasFlightOrder = hasActiveFlightOrder(plane);

        // 4. Parked on Runway / ground: stay parked until EXPLICITLY launched (Launch Aircraft, CAS/Attack order, or flight order).
        //    Never auto-scramble owned aircraft on passive nearby mobs while teammates are still boarding!
        if (tag.getBoolean(NBT_PLANE_PARKED)) {
            boolean explicitAttack = designatedEmptyVeh != null && !ceaseFire;
            if (!UnitCrewAdapter.isOwned(this.unit) || tag.getBoolean(NBT_PLANE_TAKEOFF)
                    || hasFlightOrder || explicitAttack || casMission != null) {
                tag.putBoolean(NBT_PLANE_PARKED, false);
                tag.putBoolean(NBT_PLANE_TAKEOFF, true);
                this.takeoffPlan = null;
                if (FcpCompat.isFcp(plane) && VehicleWeapons.hasFuelForFlight(plane, this.unit)) {
                    FcpCompat.startEngineNow(plane);
                }
            } else {
                closeStealthBayIfF35(plane);
                UnitCrewAdapter.setInCombat(this.unit, false);
                this.rtbAlertSent = false;
                VehicleCrewCoordinator.setVehicleStatus(plane, "PARKED");
                submit(plane, PlaneFlightController.FlightMode.PARKED, plane.position(),
                        plane.getYRot(), false, 0.0F, 0.0D, 0.0F, true, true);
                return;
            }
        }

        // 5. Takeoff Sequence (Runway ground roll OR STOL climb if boxed in)
        if (tag.getBoolean(NBT_PLANE_TAKEOFF) || plane.onGround()) {
            closeStealthBayIfF35(plane);
            UltimaRatioCompat.setA400mRampOpen(plane, false);
            VehicleCrewCoordinator.setVehicleStatus(plane, "TAKEOFF");
            tickTakeoff(plane, tag, cruiseAgl);
            return;
        }

        // 5B. Mid-combat Winchester / Bingo-fuel / Battle-Damage RTB check (airborne & owned, throttled every 20 ticks)
        if (UnitCrewAdapter.isOwned(this.unit) && plane.tickCount % 20 == 0
                && plane.level() instanceof ServerLevel sl) {
            boolean winchester = VehicleWeapons.isAircraftWinchester(plane);
            boolean bingoFuel = plane.hasEnergyStorage() && plane.getMaxEnergy() > 0
                    && plane.getEnergy() < (int) (plane.getMaxEnergy() * 0.14D);
            float hpFrac = plane.getMaxHealth() > 0.0F ? plane.getHealth() / plane.getMaxHealth() : 1.0F;
            boolean battleDamaged = hpFrac < 0.42F
                    || (hpFrac < 0.65F && !AircraftCountermeasures.hasCountermeasures(plane));
            if (winchester || bingoFuel || battleDamaged) {
                BlockPos rtb = BoardVehicleGoal.tryQueueAutoRunwayRtb(sl, this.unit, plane, 1.0F, 1.0F);
                if (rtb != null) {
                    VehicleCrewCoordinator.clearCombatState(plane);
                    resetAttackState();
                    closeStealthBayIfF35(plane);
                    UltimaRatioCompat.setA400mRampOpen(plane, false);
                    VehicleCrewCoordinator.setVehicleStatus(plane, "RTB");
                    if (!this.rtbAlertSent) {
                        this.rtbAlertSent = true;
                        UUID ownerId = UnitCrewAdapter.getOwnerUuid(this.unit);
                        ServerPlayer owner = ownerId != null
                                ? sl.getServer().getPlayerList().getPlayer(ownerId) : null;
                        if (owner != null) {
                            owner.displayClientMessage(
                                    Component.literal("[Aircraft] Winchester / Bingo fuel — RTB to Runway"),
                                    true);
                        }
                    }
                    BlockPos assignedPad = BoardVehicleGoal.getParkDepot(this.unit);
                    if (assignedPad != null) {
                        tickRunwayLanding(plane, assignedPad, cruiseAgl);
                    } else {
                        BlockPos assignedQueue = BoardVehicleGoal.getDepotQueuePos(this.unit);
                        if (assignedQueue != null) {
                            tickRunwayQueueOrbit(plane, assignedQueue, cruiseAgl);
                        }
                    }
                    return;
                }
            }
        }

        // 6A. Transport Paradrop (A400M / PLANE_TRANSPORT): Radio AIRDROP or MOVE_TO_POSITION with cargo troops
        if (planeRole == HullClassifier.Role.PLANE_TRANSPORT) {
            Vec3 dropZone = casMission;
            if (dropZone == null && AirDropSupport.hasParatroopers(plane, this.unit)
                    && this.unit instanceof PmcUnitEntity pmc
                    && pmc.getOrder() == OrderType.MOVE_TO_POSITION) {
                Vec3 moveDest = pmc.getMoveToTarget();
                if (moveDest != null && moveDest.lengthSqr() > 1.0E-4D) {
                    dropZone = moveDest;
                }
            }
            if (dropZone != null) {
                resetDepotProgress();
                this.orbitCenter = null;
                UnitCrewAdapter.setInCombat(this.unit, false);
                VehicleCrewCoordinator.setVehicleStatus(plane, "AIRDROP");
                tickTransportParadrop(plane, dropZone, casMission != null, cruiseAgl);
                return;
            }
            UltimaRatioCompat.setA400mRampOpen(plane, false);
            this.cargoDroppedOnPass = false;
        }

        // 6A2. Player movement / hold / escort orders with automatic vehicle-vs-vehicle self-defense & engagement!
        //      Unlike CEASE_FIRE, HOLD / MOVE / FOLLOW aircraft still engage hostile aircraft & ground vehicles
        //      in their patrol/defense envelope instead of requiring a manual map "Attack That" mark.
        String patrolStatus = getAirMode(this.unit) == AIR_MODE_CAP ? "CAP" : "PATROL";
        if (casMission == null && designatedEmptyVeh == null) {
            double roleOrbit = orbitRadiusForRole(planeRole);
            boolean targetIsAir = target != null && VehicleWeapons.isAirEntity(target);
            double distPlaneToTarget = target != null
                    ? Math.hypot(target.getX() - plane.getX(), target.getZ() - plane.getZ())
                    : Double.MAX_VALUE;
            boolean underThreat = VehicleCrewCoordinator.wasDamagedRecently(plane, 60L)
                    || VehicleCrewCoordinator.hasActiveLockWarning(plane);

            if (holdPos) {
                if (this.orbitCenter == null) {
                    this.orbitCenter = plane.position();
                }
                double distAnchorToTarget = target != null
                        ? Math.hypot(target.getX() - this.orbitCenter.x, target.getZ() - this.orbitCenter.z)
                        : Double.MAX_VALUE;
                double distAnchorToPlane = Math.hypot(this.orbitCenter.x - plane.getX(), this.orbitCenter.z - plane.getZ());
                boolean engageHold = target != null && !ceaseFire
                        && shouldEngageDuringOrder(ORDER_GATE_HOLD, targetIsAir, distPlaneToTarget,
                                distAnchorToPlane, distAnchorToTarget, roleOrbit, underThreat);
                if (!engageHold) {
                    closeStealthBayIfF35(plane);
                    UltimaRatioCompat.setA400mRampOpen(plane, false);
                    UnitCrewAdapter.setInCombat(this.unit, false);
                    resetAttackState();
                    VehicleCrewCoordinator.setVehicleStatus(plane, "HOLD");
                    double holdAgl = cruiseAgl + roleAltBonus(planeRole);
                    flyOrbit(plane, this.orbitCenter, roleOrbit, holdAgl, 0.78D,
                            planeRole == HullClassifier.Role.PLANE_GUNSHIP ? -1.0D : 1.0D);
                    return;
                }
            }
            if (moveOrder && this.unit instanceof PmcUnitEntity pmc) {
                Vec3 dest = pmc.getMoveToTarget();
                if (dest != null && dest.lengthSqr() > 1.0E-4D) {
                    double distDest = Math.hypot(dest.x - plane.getX(), dest.z - plane.getZ());
                    double distDestToTarget = target != null
                            ? Math.hypot(target.getX() - dest.x, target.getZ() - dest.z)
                            : Double.MAX_VALUE;
                    boolean engageMove = target != null && !ceaseFire
                            && shouldEngageDuringOrder(ORDER_GATE_MOVE, targetIsAir, distPlaneToTarget,
                                    distDest, distDestToTarget, roleOrbit, underThreat);
                    if (!engageMove) {
                        closeStealthBayIfF35(plane);
                        UnitCrewAdapter.setInCombat(this.unit, false);
                        resetAttackState();
                        VehicleCrewCoordinator.setVehicleStatus(plane, patrolStatus);
                        this.orbitCenter = dest;
                        if (distDest > roleOrbit + 40.0D) {
                            flyDynamicTransit(plane, planeRole, dest, distDest, cruiseAgl, formationAltOffset(plane));
                        } else {
                            flyOrbit(plane, dest, roleOrbit, cruiseAgl + roleAltBonus(planeRole), 0.78D,
                                    planeRole == HullClassifier.Role.PLANE_GUNSHIP ? -1.0D : 1.0D);
                        }
                        return;
                    }
                }
            }
            if (followOrder && this.unit instanceof PmcUnitEntity pmc) {
                UUID ownerId = pmc.getOwnerUUID();
                Player owner = ownerId != null ? plane.level().getPlayerByUUID(ownerId) : null;
                if (owner != null && owner.isAlive()) {
                    double distOwner = Math.hypot(owner.getX() - plane.getX(), owner.getZ() - plane.getZ());
                    double distOwnerToTarget = target != null
                            ? Math.hypot(target.getX() - owner.getX(), target.getZ() - owner.getZ())
                            : Double.MAX_VALUE;
                    boolean engageFollow = target != null && !ceaseFire
                            && shouldEngageDuringOrder(ORDER_GATE_FOLLOW, targetIsAir, distPlaneToTarget,
                                    distOwner, distOwnerToTarget, roleOrbit, underThreat);
                    if (!engageFollow && distOwner > roleOrbit + 90.0D) {
                        closeStealthBayIfF35(plane);
                        UnitCrewAdapter.setInCombat(this.unit, false);
                        resetAttackState();
                        VehicleCrewCoordinator.setVehicleStatus(plane, patrolStatus);
                        Vec3 formDest = applyFormationTransitOffset(plane, owner.position(), owner.getYRot());
                        flyDynamicTransit(plane, planeRole, formDest, distOwner, cruiseAgl, formationAltOffset(plane));
                        return;
                    }
                }
            }
        }

        // 6B. Gunship Pylon Orbit (AC-130H / PLANE_GUNSHIP): steady counter-clockwise left-wing-down orbit
        Entity lockedMissionEnt = casMission != null ? MortarSupport.getMissionTargetEntity(this.unit) : null;
        if (planeRole == HullClassifier.Role.PLANE_GUNSHIP && (target != null || designatedEmptyVeh != null || casMission != null)) {
            resetDepotProgress();
            this.orbitCenter = null;
            UnitCrewAdapter.setInCombat(this.unit, true);
            VehicleCrewCoordinator.setVehicleStatus(plane, "GUNSHIP");
            Vec3 pylonCenter = lockedMissionEnt != null ? lockedMissionEnt.position()
                    : (target != null ? target.position()
                    : (designatedEmptyVeh != null ? designatedEmptyVeh.position() : casMission));
            double gunshipAgl = Math.max(88.0D, cruiseAgl + roleAltBonus(planeRole));
            flyOrbit(plane, pylonCenter, 136.0D, gunshipAgl, 0.92D, -1.0D);
            return;
        }

        // 6C. Combat / Air-to-Air Dogfight / CAS Strike Loop
        if (target != null || designatedEmptyVeh != null || casMission != null) {
            resetDepotProgress();
            this.orbitCenter = null;
            UnitCrewAdapter.setInCombat(this.unit, true);
            Entity combatEntity = lockedMissionEnt != null ? lockedMissionEnt
                    : (designatedEmptyVeh != null ? designatedEmptyVeh : target);
            // Parked/grounded aircraft (e.g. empty jet/heli on tarmac) must be struck via CAS attack run, not A2A dogfight!
            // Check the ROOT vehicle's onGround() because a seated pilot's own onGround() stays true after boarding!
            Entity combatRoot = combatEntity != null && combatEntity.getVehicle() != null
                    ? combatEntity.getVehicle() : combatEntity;
            boolean airTarget = combatEntity != null
                    && VehicleWeapons.isAirEntity(combatEntity)
                    && !combatRoot.onGround();
            if (airTarget && (planeRole == HullClassifier.Role.PLANE_FIGHTER
                    || VehicleWeapons.hasAirToAirCapability(plane))) {
                VehicleCrewCoordinator.setVehicleStatus(plane, "DOGFIGHT");
                tickFighterAirCombat(plane, combatEntity, ceaseFire, cruiseAgl);
            } else {
                VehicleCrewCoordinator.setVehicleStatus(plane, "CAS");
                LivingEntity strikeLiving = target instanceof LivingEntity tl ? tl
                        : (combatEntity instanceof LivingEntity le ? le : null);
                Entity strikeEntity = combatEntity;
                Vec3 fallbackPos = strikeLiving == null && strikeEntity != null
                        ? strikeEntity.getBoundingBox().getCenter()
                        : casMission;
                tickAttackRun(plane, strikeLiving, strikeEntity, fallbackPos, casMission != null, ceaseFire, cruiseAgl);
            }
            return;
        }

        // 7. Out of combat: patrol / escort / move / CAP loiter + periodic auto-RTB check
        closeStealthBayIfF35(plane);
        UltimaRatioCompat.setA400mRampOpen(plane, false);
        UnitCrewAdapter.setInCombat(this.unit, false);
        resetAttackState();

        if (plane.level() instanceof ServerLevel sl && plane.tickCount % 60 == 0) {
            boolean tomEmpty = VehicleWeapons.isTom6(plane) && !VehicleWeapons.tom6HasMelon(plane);
            BlockPos rtb = BoardVehicleGoal.tryQueueAutoRunwayRtb(
                    sl, this.unit, plane, 0.65F, tomEmpty ? 1.0F : 0.20F);
            if (rtb != null) {
                VehicleCrewCoordinator.setVehicleStatus(plane, "RTB");
                return;
            }
        }

        VehicleCrewCoordinator.setVehicleStatus(plane, patrolStatus);
        if (tickFlightDutyOrOrder(plane, planeRole, cruiseAgl)) {
            return;
        }

        // Default airborne idle: smooth CAP orbit around last anchor
        if (this.orbitCenter == null) {
            this.orbitCenter = plane.position();
        }
        flyOrbit(plane, this.orbitCenter, orbitRadiusForRole(planeRole), cruiseAgl + roleAltBonus(planeRole), 0.94D, 1.0D);
    }

    private void tickTakeoff(VehicleEntity plane, CompoundTag tag, double cruiseAgl) {
        if (this.takeoffPlan == null) {
            this.takeoffPlan = PlaneTerrainScanner.planTakeoff(plane);
        }
        double agl = PlaneTerrainScanner.aglAt(plane);
        boolean lightProp = VehicleWeapons.isTom6(plane);
        boolean gearDown = agl < (lightProp ? 10.0D : 16.0D);
        double climbExitAgl = lightProp
                ? Math.min(30.0D, cruiseAgl * 0.45D)
                : Math.min(48.0D, cruiseAgl * 0.50D);
        if (!plane.onGround() && agl >= climbExitAgl) {
            tag.remove(NBT_PLANE_TAKEOFF);
            this.takeoffPlan = null;
            return;
        }
        PlaneFlightController.FlightMode mode = this.takeoffPlan.hasRunwayStrip()
                ? PlaneFlightController.FlightMode.TAKEOFF_ROLL
                : PlaneFlightController.FlightMode.TAKEOFF_STOL;
        double targetY = plane.getY() + 40.0D;
        PlaneFlightController.submitTakeoffOrder(plane, mode, new Vec3(plane.getX(), targetY, plane.getZ()),
                this.takeoffPlan.headingYaw(), 0.94D, 10.0F, gearDown, this.takeoffPlan.clearDistance());
    }

    // Smooth A-10A / Ju-87 / Tom-6 / Fighter-CAS racetrack attack cycle: INGRESS -> ATTACK_RUN -> PULL_UP -> EGRESS
    private void tickAttackRun(VehicleEntity plane, @Nullable LivingEntity target, @Nullable Entity lockedEntity,
                               @Nullable Vec3 casPos, boolean fromRadioMission, boolean ceaseFire, double cruiseAgl) {
        Entity primaryEnt = lockedEntity != null ? lockedEntity : target;
        Vec3 hp = plane.position();
        Vec3 tp = primaryEnt != null ? primaryEnt.getBoundingBox().getCenter() : casPos;
        if (tp == null) return;
        Vec3 tVel = primaryEnt != null ? primaryEnt.getDeltaMovement() : Vec3.ZERO;
        boolean tom6 = VehicleWeapons.isTom6(plane);
        boolean stuka = isStuka(plane);

        double dx = tp.x - hp.x;
        double dz = tp.z - hp.z;
        double distH = Math.hypot(dx, dz);
        double agl = PlaneTerrainScanner.aglAt(plane);
        this.phaseTicks++;

        // Hard GPWS pull-up safety envelope + defensive breakoff if taking AA fire/lock during long dive
        boolean committedBomb = this.committedAttackSlot >= 0
                && VehicleWeapons.isBombSlot(plane, 0, this.committedAttackSlot);
        double minPullAgl = Math.max(stuka ? 30.0D : 26.0D, 18.0D + Math.max(0.0D, -plane.getDeltaMovement().y) * 26.0D);
        double minPullDist = computeAttackRunMinPullDist(committedBomb, tom6, stuka);
        boolean underAaPressure = this.phaseTicks > 48
                && (VehicleCrewCoordinator.wasDamagedRecently(plane, 25L)
                && VehicleCrewCoordinator.hasActiveLockWarning(plane));
        if (this.attackPhase == AttackPhase.ATTACK_RUN
                && (agl <= minPullAgl || distH <= minPullDist || this.phaseTicks > 135 || underAaPressure)) {
            this.attackPhase = AttackPhase.PULL_UP;
            this.phaseTicks = 0;
            this.rocketBurstCount = 0;
            this.bombDropCount = 0;
            this.missileSalvoOnPass = 0;
            this.missileLockTicks = 0;
            this.committedAttackSlot = -1;
            this.egressAnchor = computeEgressPoint(plane, tp, dx, dz, distH);
            closeStealthBayIfF35(plane);
        }

        HullClassifier.Role role = HullClassifier.roleOf(plane);
        switch (this.attackPhase) {
            case PULL_UP -> {
                closeStealthBayIfF35(plane);
                double safeClimbY = Math.max(tp.y + (stuka ? 72.0D : 64.0D),
                        PlaneTerrainScanner.safeCruiseAltitude(plane, hp.x, hp.z, cruiseAgl + roleAltBonus(role) + 18.0D));
                float pullYaw = this.egressAnchor != null ? yawTowards(hp, this.egressAnchor) : plane.getYRot();
                submit(plane, PlaneFlightController.FlightMode.PULL_UP,
                        new Vec3(hp.x, safeClimbY, hp.z), pullYaw, true, -28.0F, 1.32D, 42.0F, false, false);
                if ((agl >= Math.min(60.0D, cruiseAgl * 0.80D) && this.phaseTicks >= 20) || this.phaseTicks >= 52) {
                    this.attackPhase = AttackPhase.EGRESS;
                    this.phaseTicks = 0;
                    if (this.egressAnchor == null) {
                        this.egressAnchor = computeEgressPoint(plane, tp, dx, dz, distH);
                    }
                }
            }
            case EGRESS -> {
                closeStealthBayIfF35(plane);
                if (this.egressAnchor == null) {
                    this.egressAnchor = computeEgressPoint(plane, tp, dx, dz, distH);
                }
                double egressAgl = cruiseAgl + roleAltBonus(role) + 20.0D;
                double altY = Math.max(tp.y + (stuka ? 78.0D : 68.0D),
                        PlaneTerrainScanner.safeCruiseAltitude(plane, this.egressAnchor.x, this.egressAnchor.z, egressAgl));
                float flyYaw = yawTowards(hp, this.egressAnchor);
                // S-turn jink during egress when locked on so SAMs struggle to maintain solution
                if (VehicleCrewCoordinator.hasActiveLockWarning(plane)) {
                    float weave = ((this.phaseTicks / 18) % 2 == 0) ? 28.0F : -28.0F;
                    flyYaw = Mth.wrapDegrees(flyYaw + weave);
                }
                submit(plane, PlaneFlightController.FlightMode.CRUISE,
                        new Vec3(this.egressAnchor.x, altY, this.egressAnchor.z),
                        flyYaw, false, 0.0F, 1.28D, 62.0F, false, false);
                if (horizDistSq(hp, this.egressAnchor) <= 38.0D * 38.0D || distH >= 175.0D || this.phaseTicks >= 75) {
                    this.attackPhase = AttackPhase.INGRESS;
                    this.phaseTicks = 0;
                    this.ingressAnchor = computeIngressPoint(plane, tp);
                }
            }
            case INGRESS -> {
                closeStealthBayIfF35(plane);
                // Far from strike zone (>300m): sprint dynamically at high altitude straight toward ingress!
                if (distH > 300.0D) {
                    flyDynamicTransit(plane, role, tp, distH, cruiseAgl);
                    this.phaseTicks = 0;
                    return;
                }
                float toTargetYaw = yawTowards(hp, tp);
                float yawErr = Math.abs(Mth.wrapDegrees(toTargetYaw - plane.getYRot()));
                double enterDistMin = stuka ? 105.0D : 135.0D;
                double enterDistMax = 340.0D;
                if (distH >= enterDistMin && distH <= enterDistMax && yawErr <= 34.0F && agl >= 38.0D) {
                    this.attackPhase = AttackPhase.ATTACK_RUN;
                    this.phaseTicks = 0;
                    this.ingressAnchor = null;
                    break;
                }
                if (this.ingressAnchor == null || this.ingressAnchor.distanceToSqr(tp) > 260.0D * 260.0D) {
                    this.ingressAnchor = computeIngressPoint(plane, tp);
                }
                double ingressDist = Math.hypot(this.ingressAnchor.x - hp.x, this.ingressAnchor.z - hp.z);
                // Descend to a realistic CAS attack-entry altitude (~56-68m AGL) instead of staying at
                // 120m BVR altitude where steep dive angles exceed gun/rocket depression limits.
                double altY = Math.max(tp.y + (stuka ? 66.0D : 58.0D),
                        PlaneTerrainScanner.safeCruiseAltitude(plane, this.ingressAnchor.x, this.ingressAnchor.z,
                                Math.min(72.0D, Math.max(54.0D, cruiseAgl * 0.72D))));
                float flyYaw = yawTowards(hp, this.ingressAnchor);
                submit(plane, PlaneFlightController.FlightMode.CRUISE,
                        new Vec3(this.ingressAnchor.x, altY, this.ingressAnchor.z),
                        flyYaw, false, 0.0F, Math.min(1.18D, dynamicTransitSpeed(role, ingressDist)), 62.0F, false, false);
                if (horizDistSq(hp, this.ingressAnchor) <= 38.0D * 38.0D || this.phaseTicks >= 88) {
                    this.attackPhase = AttackPhase.ATTACK_RUN;
                    this.phaseTicks = 0;
                    this.ingressAnchor = null;
                    this.committedAttackSlot = -1;
                    this.bombDropCount = 0;
                    this.missileSalvoOnPass = 0;
                    this.rocketBurstCount = 0;
                }
            }
            case ATTACK_RUN -> {
                if (tom6) {
                    if (!ceaseFire && VehicleWeapons.isAirStrikeDangerClose(plane, this.unit, tp, 14.0D)) {
                        this.attackPhase = AttackPhase.PULL_UP;
                        this.phaseTicks = 0;
                        this.egressAnchor = computeEgressPoint(plane, tp, dx, dz, distH);
                        double safeClimbY = Math.max(tp.y + 64.0D,
                                PlaneTerrainScanner.safeCruiseAltitude(plane, hp.x, hp.z, cruiseAgl + 18.0D));
                        submit(plane, PlaneFlightController.FlightMode.PULL_UP,
                                new Vec3(hp.x, safeClimbY, hp.z), yawTowards(hp, this.egressAnchor),
                                true, -24.0F, 1.25D, 40.0F, false, false);
                        return;
                    }
                    float aimYaw = yawTowards(hp, tp);
                    double passY = Math.max(tp.y + 38.0D,
                            PlaneTerrainScanner.safeCruiseAltitude(plane, tp.x, tp.z, 38.0D));
                    submit(plane, PlaneFlightController.FlightMode.ATTACK_RUN,
                            new Vec3(tp.x, passY, tp.z), aimYaw, false, 0.0F, 0.86D, 14.0F, false, false);
                    if (!ceaseFire && this.bombCooldown <= 0
                            && VehicleWeapons.tryAiDropTom6Melon(plane, this.unit, tp, tVel)) {
                        this.bombCooldown = 40;
                        if (fromRadioMission) {
                            MortarSupport.consumeFireMissionRound(this.unit);
                        }
                        this.attackPhase = AttackPhase.PULL_UP;
                        this.phaseTicks = 0;
                        this.egressAnchor = computeEgressPoint(plane, tp, dx, dz, distH);
                    }
                    return;
                }

                // Commit to one ordnance slot per attack pass so the aircraft flies a clean, steady
                // profile instead of thrashing pitch/weapons mid-dive. Only re-pick if empty.
                int airWpnMode = fromRadioMission
                        ? MortarSupport.getMissionAirWeaponMode(this.unit)
                        : com.poseidon.sem_classsystem.item.ArtilleryRadioItem.AIR_AUTO;
                int slot = this.committedAttackSlot;
                if (slot < 0 || !VehicleWeapons.hasAmmoForSlot(plane, 0, slot)) {
                    boolean preferBomb = this.bombCooldown <= 0 && agl >= (stuka ? 32.0D : 36.0D);
                    if (fromRadioMission && airWpnMode != com.poseidon.sem_classsystem.item.ArtilleryRadioItem.AIR_AUTO) {
                        slot = selectCasMissionSlot(plane, distH, agl, preferBomb, airWpnMode);
                    } else if (primaryEnt != null) {
                        slot = VehicleWeapons.selectPlaneAttackWeapon(plane, 0, primaryEnt, distH, agl, preferBomb);
                    } else {
                        slot = selectCasMissionSlot(plane, distH, agl, preferBomb, airWpnMode);
                    }
                    this.committedAttackSlot = slot;
                } else if (plane.getSelectedWeapon(0) != slot) {
                    plane.changeWeapon(0, slot, false);
                }

                boolean isBomb = slot >= 0 && VehicleWeapons.isBombSlot(plane, 0, slot);
                boolean isRocket = slot >= 0 && VehicleWeapons.isRocketSlot(plane, 0, slot);
                boolean isScalp = slot >= 0 && VehicleWeapons.isScalpSlot(plane, 0, slot);
                boolean isMissile = slot >= 0 && !isScalp
                        && VehicleWeapons.classifySlot(plane, 0, slot) == VehicleWeapons.WEAPON_SPECIAL;

                // For coordinate Radio CAS missile/gun/rocket strikes, lock onto any live enemy near casPos
                LivingEntity casLocalEnemy = (primaryEnt == null && casPos != null && !isBomb && !isScalp)
                        ? findHostileNearPoint(plane, this.unit, casPos, isMissile ? 26.0D : 18.0D)
                        : null;
                Entity lockOrStrafeEnt = primaryEnt != null ? primaryEnt : casLocalEnemy;
                Entity aimHull = lockOrStrafeEnt != null
                        ? (lockOrStrafeEnt.getVehicle() != null ? lockOrStrafeEnt.getVehicle() : lockOrStrafeEnt)
                        : null;
                Vec3 aimPoint = aimHull != null ? aimHull.getBoundingBox().getCenter() : tp;
                Vec3 aimVel = aimHull != null ? aimHull.getDeltaMovement() : tVel;

                // Danger-close friendly-fire veto for explosive ordnance: fall back to cannon or abort to PULL_UP
                double dangerRadius = 0.0D;
                if (isBomb) {
                    dangerRadius = VehicleWeapons.safeBombDropAgl(plane, 0, slot) >= 55.0D ? 24.0D : 20.0D;
                } else if (isScalp) {
                    dangerRadius = 24.0D;
                } else if (isMissile) {
                    dangerRadius = 12.0D;
                } else if (isRocket) {
                    dangerRadius = 9.0D;
                }
                if (dangerRadius > 0.0D
                        && VehicleWeapons.isAirStrikeDangerClose(plane, this.unit, aimPoint, dangerRadius)) {
                    int cannonSlot = findPlaneCannonSlot(plane);
                    if (cannonSlot >= 0) {
                        if (plane.getSelectedWeapon(0) != cannonSlot) {
                            plane.changeWeapon(0, cannonSlot, false);
                        }
                        slot = cannonSlot;
                        this.committedAttackSlot = cannonSlot;
                        isBomb = false;
                        isRocket = false;
                        isScalp = false;
                        isMissile = false;
                    } else {
                        this.attackPhase = AttackPhase.PULL_UP;
                        this.phaseTicks = 0;
                        this.missileLockTicks = 0;
                        this.rocketBurstCount = 0;
                        this.bombDropCount = 0;
                        this.missileSalvoOnPass = 0;
                        this.committedAttackSlot = -1;
                        this.egressAnchor = computeEgressPoint(plane, tp, dx, dz, distH);
                        closeStealthBayIfF35(plane);
                        double safeClimbY = Math.max(tp.y + (stuka ? 72.0D : 64.0D),
                                PlaneTerrainScanner.safeCruiseAltitude(plane, hp.x, hp.z, cruiseAgl + roleAltBonus(role) + 18.0D));
                        submit(plane, PlaneFlightController.FlightMode.PULL_UP,
                                new Vec3(hp.x, safeClimbY, hp.z), yawTowards(hp, this.egressAnchor),
                                true, -28.0F, 1.32D, 42.0F, false, false);
                        return;
                    }
                }

                // Lead moving ground targets smoothly for strafing/rocket runs
                Vec3 flightAimPos = aimPoint;
                if (!isBomb && !isScalp && !isMissile && aimVel.horizontalDistanceSqr() > 1.0E-4D && slot >= 0) {
                    var gun = VehicleWeapons.gunData(plane, 0, slot);
                    double pVel = gun != null ? Math.max(8.0D, plane.getProjectileVelocity(gun)) : 20.0D;
                    double tLead = Mth.clamp(hp.distanceTo(aimPoint) / pVel, 0.5D, 10.0D);
                    flightAimPos = aimPoint.add(aimVel.scale(tLead));
                }

                float aimYaw = yawTowards(hp, flightAimPos);
                float desiredPitch;
                if (stuka && isBomb) {
                    // Authentic steep Jericho dive-bomb profile (vy < -0.4 triggers SBW's Stuka siren!)
                    double dy = hp.y - flightAimPos.y;
                    double dive = Math.toDegrees(Math.atan2(dy, Math.max(12.0D, distH)));
                    desiredPitch = Mth.clamp((float) Math.max(36.0D, dive), 36.0F, 46.0F);
                } else if (isBomb || isScalp) {
                    // Level wings & steady altitude for accurate CCIP bomb release or SCALP-EG standoff launch
                    double passOffset = isBomb ? Math.max(50.0D, VehicleWeapons.safeBombDropAgl(plane, 0, slot) + 10.0D) : 64.0D;
                    desiredPitch = Mth.clamp((float) ((flightAimPos.y + passOffset - hp.y) * -0.45D), -12.0F, 12.0F);
                } else {
                    double dy = hp.y - flightAimPos.y;
                    double rawDive = Math.toDegrees(Math.atan2(dy, Math.max(12.0D, distH)));
                    double boreOffset = isRocket ? 1.5D : (isMissile ? 0.4D : 0.95D);
                    float maxDive = agl >= 42.0D ? 38.0F : 28.0F;
                    desiredPitch = Mth.clamp((float) (rawDive - boreOffset), 2.0F, maxDive);
                }

                // Smooth airspeed & gentle bank during bomb/missile release so wings stay level across CCIP
                double runSpeed = (stuka && isBomb) ? 1.12D
                        : (isScalp ? 1.22D : (isMissile ? 1.12D : (isBomb ? 0.96D : 0.92D)));
                float runBank = isBomb ? (distH < 130.0D ? 10.0F : 20.0F) : (isScalp ? 18.0F : 26.0F);
                submit(plane, PlaneFlightController.FlightMode.ATTACK_RUN, flightAimPos,
                        aimYaw, true, desiredPitch, runSpeed, runBank, false, stuka && isBomb);

                if (ceaseFire || slot < 0) return;

                if (isBomb) {
                    int maxBombsPerPass = stuka ? 1 : 2;
                    if (this.bombCooldown <= 0 && this.bombDropCount < maxBombsPerPass
                            && VehicleWeapons.tryAiDropBombCcip(plane, this.unit, aimPoint, aimVel)) {
                        this.bombDropCount++;
                        this.bombCooldown = 8; // crisp 0.4s bomb ripple spacing
                        if (fromRadioMission) {
                            MortarSupport.consumeFireMissionRound(this.unit);
                        }
                        if (this.bombDropCount >= maxBombsPerPass || !VehicleWeapons.hasAmmoForSlot(plane, 0, slot)) {
                            this.bombCooldown = 30;
                            this.attackPhase = AttackPhase.PULL_UP;
                            this.phaseTicks = 0;
                            this.committedAttackSlot = -1;
                            this.bombDropCount = 0;
                            this.egressAnchor = computeEgressPoint(plane, tp, dx, dz, distH);
                        }
                    }
                } else if (isScalp) {
                    float yawErr = Math.abs(Mth.wrapDegrees(aimYaw - plane.getYRot()));
                    if (yawErr <= 24.0F && distH >= 85.0D && plane.canShoot(this.unit)) {
                        this.missileLockTicks++;
                        if (this.missileLockTicks >= 6) {
                            plane.vehicleShoot(this.unit, (UUID) null, aimPoint);
                            this.missileLockTicks = 0;
                            if (fromRadioMission) {
                                MortarSupport.consumeFireMissionRound(this.unit);
                            }
                            this.attackPhase = AttackPhase.EGRESS;
                            this.phaseTicks = 0;
                            this.committedAttackSlot = -1;
                            this.egressAnchor = computeEgressPoint(plane, tp, dx, dz, distH);
                        }
                    } else if (distH < 85.0D) {
                        int gunSlot = findPlaneCannonSlot(plane);
                        if (gunSlot >= 0) {
                            plane.changeWeapon(0, gunSlot, false);
                            this.committedAttackSlot = gunSlot;
                            this.missileLockTicks = 0;
                        } else {
                            this.attackPhase = AttackPhase.EGRESS;
                            this.phaseTicks = 0;
                            this.committedAttackSlot = -1;
                            this.missileLockTicks = 0;
                            this.egressAnchor = computeEgressPoint(plane, tp, dx, dz, distH);
                        }
                    } else {
                        this.missileLockTicks = Math.max(0, this.missileLockTicks - 1);
                    }
                } else if (isMissile) {
                    float yawErr = Math.abs(Mth.wrapDegrees(aimYaw - plane.getYRot()));
                    if (yawErr <= 24.0F && distH >= 72.0D && distH <= 360.0D) {
                        this.missileLockTicks++;
                        if (this.missileLockTicks >= 8) {
                            boolean fired = false;
                            if (lockOrStrafeEnt != null) {
                                fired = VehicleWeapons.tryAiFirePlaneForward(plane, this.unit, lockOrStrafeEnt, 26.0D);
                            } else if (casPos != null && plane.canShoot(this.unit)) {
                                Vec3 barrel = plane.getShootVec(this.unit, 1.0F);
                                Vec3 toPos = aimPoint.subtract(plane.getShootPos(this.unit, 1.0F));
                                if (barrel != null && toPos.lengthSqr() > 1.0D
                                        && barrel.normalize().dot(toPos.normalize()) >= Math.cos(Math.toRadians(26.0D))) {
                                    plane.vehicleShoot(this.unit, (UUID) null, aimPoint);
                                    fired = true;
                                }
                            }
                            if (fired) {
                                this.missileLockTicks = 0;
                                this.missileSalvoOnPass++;
                                if (fromRadioMission) {
                                    MortarSupport.consumeFireMissionRound(this.unit);
                                }
                                // Break off smoothly after releasing standoff missiles instead of flying into AA
                                if (this.missileSalvoOnPass >= 2 || distH <= 140.0D
                                        || !VehicleWeapons.hasAmmoForSlot(plane, 0, slot)) {
                                    this.attackPhase = AttackPhase.PULL_UP;
                                    this.phaseTicks = 0;
                                    this.committedAttackSlot = -1;
                                    this.missileSalvoOnPass = 0;
                                    this.egressAnchor = computeEgressPoint(plane, tp, dx, dz, distH);
                                }
                            } else if (this.missileLockTicks >= 24) {
                                // Seeker/weapon could not fire at this target (e.g. empty hull or incompatible lock):
                                // fall back to gun/cannon on this pass instead of circling without shooting!
                                int gunSlot = findPlaneCannonSlot(plane);
                                if (gunSlot >= 0) {
                                    plane.changeWeapon(0, gunSlot, false);
                                    this.committedAttackSlot = gunSlot;
                                    this.missileLockTicks = 0;
                                }
                            }
                        }
                    } else {
                        this.missileLockTicks = Math.max(0, this.missileLockTicks - 1);
                    }
                } else if (lockOrStrafeEnt != null) {
                    if (distH <= 195.0D) {
                        if (isRocket && this.rocketBurstCount >= 8) {
                            this.attackPhase = AttackPhase.PULL_UP;
                            this.phaseTicks = 0;
                            this.committedAttackSlot = -1;
                            this.rocketBurstCount = 0;
                            this.egressAnchor = computeEgressPoint(plane, tp, dx, dz, distH);
                            return;
                        }
                        if (!isRocket) {
                            float heat = plane.getWeaponHeat(this.unit);
                            if (heat >= 78.0F) this.cannonCooling = true;
                            else if (heat <= 52.0F) this.cannonCooling = false;
                            if (this.cannonCooling) return;
                        }
                        double cone = isRocket ? 11.5D : 10.5D;
                        if (VehicleWeapons.tryAiFirePlaneForward(plane, this.unit, lockOrStrafeEnt, cone)) {
                            if (isRocket) this.rocketBurstCount++;
                            if (fromRadioMission) {
                                MortarSupport.consumeFireMissionRound(this.unit);
                            }
                        }
                    }
                } else if (casPos != null && distH <= 210.0D) {
                    if (isRocket && this.rocketBurstCount >= 8) {
                        this.attackPhase = AttackPhase.PULL_UP;
                        this.phaseTicks = 0;
                        this.committedAttackSlot = -1;
                        this.rocketBurstCount = 0;
                        this.egressAnchor = computeEgressPoint(plane, tp, dx, dz, distH);
                        return;
                    }
                    if (!isRocket) {
                        float heat = plane.getWeaponHeat(this.unit);
                        if (heat >= 78.0F) this.cannonCooling = true;
                        else if (heat <= 52.0F) this.cannonCooling = false;
                        if (this.cannonCooling) return;
                    }
                    Vec3 barrel = plane.getShootVec(this.unit, 1.0F);
                    Vec3 toTarget = aimPoint.subtract(plane.getShootPos(this.unit, 1.0F));
                    double cone = isRocket ? 11.5D : 10.0D;
                    if (barrel != null && toTarget.lengthSqr() > 1.0D
                            && barrel.normalize().dot(toTarget.normalize()) >= Math.cos(Math.toRadians(cone))
                            && plane.canShoot(this.unit)) {
                        plane.vehicleShoot(this.unit, (UUID) null, aimPoint);
                        if (isRocket) this.rocketBurstCount++;
                        if (fromRadioMission) {
                            MortarSupport.consumeFireMissionRound(this.unit);
                        }
                    }
                }
            }
        }
    }

    private void startCobraManeuver(VehicleEntity plane, Vec3 threatPos) {
        this.cobraTicks = 30;
        this.cobraCooldown = 220;
        this.cobraEntryYaw = plane.getYRot();
        float bearingToThreat = yawTowards(plane.position(), threatPos);
        float leftNotch = Mth.wrapDegrees(bearingToThreat - 95.0F);
        float rightNotch = Mth.wrapDegrees(bearingToThreat + 95.0F);
        float errL = Math.abs(Mth.wrapDegrees(leftNotch - plane.getYRot()));
        float errR = Math.abs(Mth.wrapDegrees(rightNotch - plane.getYRot()));
        this.cobraBreakYaw = errL <= errR ? leftNotch : rightNotch;
        this.evadeBreakYaw = this.cobraBreakYaw;
        this.evadeTicks = 24;
    }

    // Executes the 3-stage Pugachev's Cobra maneuver via PlaneFlightController.FlightMode.COBRA.
    private void tickCobraManeuver(VehicleEntity plane, double cruiseAgl) {
        int stage = computeCobraStage(this.cobraTicks);
        this.cobraTicks--;
        Vec3 hp = plane.position();
        double agl = PlaneTerrainScanner.aglAt(plane);
        double safeY = PlaneTerrainScanner.safeCruiseAltitude(plane, hp.x, hp.z, cruiseAgl);

        if (stage == 1) {
            // Stage 1: Violent -80 deg high-AoA pitch-up + airbrake slam (missile overshoots into flares!)
            submit(plane, PlaneFlightController.FlightMode.COBRA,
                    new Vec3(hp.x, Math.max(hp.y + 10.0D, safeY), hp.z),
                    this.cobraEntryYaw, true, -80.0F, 0.36D, 12.0F, false, true);
        } else if (stage == 2) {
            // Stage 2: Rapid nose-drop recovery & steep 80 deg roll into orthogonal notch heading
            float dropPitch = agl < 52.0D ? -6.0F : 10.0F;
            submit(plane, PlaneFlightController.FlightMode.COBRA,
                    new Vec3(hp.x, Math.max(hp.y, safeY), hp.z),
                    this.cobraBreakYaw, true, dropPitch, 0.88D, 82.0F, false, false);
        } else {
            // Stage 3: Full afterburner perpendicular breakaway + follow-up flare burst
            if (this.cobraTicks == 9 && this.decoyCooldown <= 0 && VehicleWeapons.tryReleaseDecoy(plane)) {
                this.decoyCooldown = 24;
            }
            float climbPitch = agl < 65.0D ? -18.0F : -10.0F;
            submit(plane, PlaneFlightController.FlightMode.COBRA,
                    new Vec3(hp.x, Math.max(hp.y + 16.0D, safeY), hp.z),
                    this.cobraBreakYaw, true, climbPitch, 1.46D, 76.0F, false, false);
        }
    }

    // High-G missile defense: orthogonal notch / break turn + vertical slice away from our flare cloud.
    private void tickMissileEvasion(VehicleEntity plane, VehicleWeapons.IncomingMissileThreat threat, double cruiseAgl) {
        Vec3 hp = plane.position();
        Vec3 mp = threat.missilePos();
        boolean heavy = plane.getBbWidth() > 14.0F;
        double agl = PlaneTerrainScanner.aglAt(plane);

        // Compute bearing FROM aircraft TO missile, then break 90 deg perpendicular (notch)
        float bearingToMissile = yawTowards(hp, mp);
        float leftNotch = Mth.wrapDegrees(bearingToMissile - 90.0F);
        float rightNotch = Mth.wrapDegrees(bearingToMissile + 90.0F);

        if (this.evadeTicks <= 0) {
            // Pick whichever 90-deg notch turn is closer to current nose, alternating if tied
            float errL = Math.abs(Mth.wrapDegrees(leftNotch - plane.getYRot()));
            float errR = Math.abs(Mth.wrapDegrees(rightNotch - plane.getYRot()));
            this.evadeBreakSign = errL <= errR ? -1 : 1;
            this.evadeTicks = threat.inFlareWindow() ? 38 : 22;
        }
        this.evadeTicks = Math.max(this.evadeTicks, threat.critical() ? 26 : 16);

        float targetYaw = this.evadeBreakSign < 0 ? leftNotch : rightNotch;
        // Add slight away-from-missile angle when critical so plane opens lateral separation from flares
        if (threat.critical()) {
            targetYaw = Mth.wrapDegrees(bearingToMissile + this.evadeBreakSign * 108.0F);
        }
        this.evadeBreakYaw = targetYaw;

        // Vertical slicing maneuver: dive slightly if high enough to gain airspeed, then pull up hard
        float evadePitch;
        if (agl < 42.0D) {
            evadePitch = -24.0F;
        } else if (threat.critical() && (plane.tickCount % 32) < 16 && agl > 58.0D) {
            evadePitch = 16.0F; // High-G diving slice away from flare trail
        } else {
            evadePitch = -20.0F; // Climbing break pull
        }

        double safeY = PlaneTerrainScanner.safeCruiseAltitude(plane, hp.x, hp.z, cruiseAgl);
        double speedFrac = heavy ? 1.24D : (threat.inFlareWindow() ? 1.44D : 1.34D);
        float bank = heavy ? 42.0F : 80.0F;
        submit(plane, agl < 36.0D ? PlaneFlightController.FlightMode.PULL_UP : PlaneFlightController.FlightMode.CRUISE,
                new Vec3(hp.x, Math.max(hp.y, safeY), hp.z), targetYaw, true, evadePitch,
                speedFrac, bank, false, false);
        this.evadeTicks--;
    }

    // Full BVR & WVR air-to-air dogfight state machine (J-16, F-35A, Rafale, Eurofighter, A-10A, etc.):
    // - BVR_INTERCEPT -> fires AAM -> CRANK (40 deg defensive offset)
    // - WVR_PURSUIT -> banked lead-pursuit turning fight (AAM + cannon bursts)
    // - HIGH_YOYO -> committed climbing roll-over when overshooting (<58m)
    // - DEFENSIVE_BREAK -> hard break/scissors when enemy aircraft is behind our 6 o'clock
    private void tickFighterAirCombat(VehicleEntity plane, Entity airTarget,
                                      boolean ceaseFire, double cruiseAgl) {
        Entity aimEnt = airTarget.getVehicle() != null ? airTarget.getVehicle() : airTarget;
        Vec3 hp = plane.position();
        Vec3 tp = aimEnt.getBoundingBox().getCenter();
        Vec3 tVel = aimEnt.getDeltaMovement();
        Vec3 myVel = plane.getDeltaMovement();
        double dx = tp.x - hp.x;
        double dz = tp.z - hp.z;
        double distH = Math.hypot(dx, dz);
        double dist3D = hp.distanceTo(tp);
        double agl = PlaneTerrainScanner.aglAt(plane);
        this.dogfightPhaseTicks++;

        boolean targetIsPlane = aimEnt instanceof VehicleEntity v && HullClassifier.isAirplaneHull(v);
        boolean hasAam = VehicleWeapons.planeHasAamAmmo(plane, 0);

        // Aspect geometry: is the enemy aircraft on OUR 6 o'clock?
        Vec3 toTargetDir = dist3D > 1.0D ? tp.subtract(hp).scale(1.0D / dist3D) : new Vec3(0.0D, 0.0D, 1.0D);
        double myYawRad = Math.toRadians(plane.getYRot());
        Vec3 myFwd = new Vec3(-Math.sin(myYawRad), 0.0D, Math.cos(myYawRad));
        double targetInFrontDot = myFwd.x * toTargetDir.x + myFwd.z * toTargetDir.z;

        boolean enemyOnOurSix = false;
        if (targetIsPlane && distH < 175.0D && targetInFrontDot < -0.25D) {
            double eYawRad = Math.toRadians(aimEnt.getYRot());
            Vec3 eFwd = new Vec3(-Math.sin(eYawRad), 0.0D, Math.cos(eYawRad));
            double enemyPointingAtUs = eFwd.x * (-toTargetDir.x) + eFwd.z * (-toTargetDir.z);
            enemyOnOurSix = enemyPointingAtUs > 0.65D;
        }

        // Phase transitions (BVR-first doctrine: fighters stay high and engage from long range while holding AAMs!)
        boolean heavyJet = plane.getBbWidth() > 14.0F;
        if (this.dogfightPhase == DogfightPhase.DEFENSIVE_BREAK) {
            if ((!enemyOnOurSix && this.dogfightPhaseTicks >= 24) || this.dogfightPhaseTicks >= 44) {
                this.dogfightPhase = (hasAam && distH > 155.0D) ? DogfightPhase.BVR_INTERCEPT : DogfightPhase.WVR_PURSUIT;
                this.dogfightPhaseTicks = 0;
            }
        } else if (this.dogfightPhase == DogfightPhase.HIGH_YOYO) {
            if ((distH >= 84.0D && this.dogfightPhaseTicks >= 18) || this.dogfightPhaseTicks >= 34) {
                this.dogfightPhase = DogfightPhase.WVR_PURSUIT;
                this.dogfightPhaseTicks = 0;
            }
        } else if (this.dogfightPhase == DogfightPhase.BVR_PUMP) {
            if (!hasAam || distH >= 245.0D || this.dogfightPhaseTicks >= 52) {
                this.dogfightPhase = hasAam ? DogfightPhase.BVR_INTERCEPT : DogfightPhase.WVR_PURSUIT;
                this.dogfightPhaseTicks = 0;
            }
        } else if (this.dogfightPhase == DogfightPhase.CRANK) {
            if (hasAam && distH < 155.0D && this.dogfightPhaseTicks >= 16) {
                // Still holding long-range AAMs: pump cold to re-open BVR distance instead of blindly merging!
                this.dogfightPhase = DogfightPhase.BVR_PUMP;
                this.dogfightPhaseTicks = 0;
            } else if (distH < 105.0D || this.dogfightPhaseTicks >= 52) {
                this.dogfightPhase = (distH > 150.0D && hasAam) ? DogfightPhase.BVR_INTERCEPT : DogfightPhase.WVR_PURSUIT;
                this.dogfightPhaseTicks = 0;
            }
        } else {
            if (enemyOnOurSix && !heavyJet && !VehicleWeapons.isTom6(plane)
                    && distH < 105.0D && this.cobraCooldown <= 0 && agl >= 52.0D) {
                // Enemy fighter glued to our 6 o'clock: pull Pugachev's Cobra to force an overshoot!
                startCobraManeuver(plane, tp);
                VehicleCrewCoordinator.setVehicleStatus(plane, "COBRA");
                tickCobraManeuver(plane, cruiseAgl);
                return;
            } else if (enemyOnOurSix && (VehicleCrewCoordinator.hasActiveLockWarning(plane)
                    || VehicleCrewCoordinator.wasDamagedRecently(plane, 40L) || distH < 115.0D)) {
                this.dogfightPhase = DogfightPhase.DEFENSIVE_BREAK;
                this.dogfightPhaseTicks = 0;
                this.dogfightTurnSign = ((plane.tickCount & 1) == 0) ? 1 : -1;
                this.missileLockTicks = 0;
            } else if (distH < (targetIsPlane ? 48.0D : 42.0D)
                    && (targetInFrontDot < 0.45D || distH < 28.0D)) {
                this.dogfightPhase = DogfightPhase.HIGH_YOYO;
                this.dogfightPhaseTicks = 0;
                float bearing = yawTowards(hp, tp);
                float rel = Mth.wrapDegrees(bearing - plane.getYRot());
                this.dogfightTurnSign = rel >= 0.0F ? 1 : -1;
                this.missileLockTicks = 0;
            } else if (hasAam && distH > 145.0D) {
                if (this.dogfightPhase != DogfightPhase.BVR_INTERCEPT) {
                    this.dogfightPhase = DogfightPhase.BVR_INTERCEPT;
                    this.dogfightPhaseTicks = 0;
                }
            } else if (this.dogfightPhase != DogfightPhase.WVR_PURSUIT) {
                this.dogfightPhase = DogfightPhase.WVR_PURSUIT;
                this.dogfightPhaseTicks = 0;
            }
        }

        // Execute maneuver by dogfight phase within the high-altitude combat envelope
        double minSafeY = PlaneTerrainScanner.safeCruiseAltitude(plane, tp.x, tp.z, Math.max(58.0D, cruiseAgl * 0.65D));
        double maxCombatY = Math.max(minSafeY + 60.0D, PlaneFlightController.maxFlightAltitude(plane));
        double bvrPerchY = Math.min(maxCombatY - 12.0D,
                Math.max(tp.y + 30.0D, PlaneTerrainScanner.safeCruiseAltitude(plane, tp.x, tp.z, cruiseAgl + 36.0D)));
        switch (this.dogfightPhase) {
            case DEFENSIVE_BREAK -> {
                VehicleCrewCoordinator.recordAircraftDistress(plane, aimEnt);
                closeStealthBayIfF35(plane);
                float breakYaw = Mth.wrapDegrees(yawTowards(hp, tp) + this.dogfightTurnSign * 98.0F);
                boolean nearCeiling = hp.y >= maxCombatY - 22.0D;
                float scissorsPitch;
                if (agl < 56.0D) {
                    scissorsPitch = -18.0F;
                } else if (nearCeiling || agl > 88.0D) {
                    scissorsPitch = this.dogfightPhaseTicks < 18 ? 14.0F : 0.0F;
                } else {
                    scissorsPitch = this.dogfightPhaseTicks < 18 ? 12.0F : -10.0F;
                }
                double breakY = Mth.clamp(hp.y, minSafeY + 20.0D, maxCombatY - 12.0D);
                submit(plane, agl < 42.0D ? PlaneFlightController.FlightMode.PULL_UP : PlaneFlightController.FlightMode.CRUISE,
                        new Vec3(hp.x, breakY, hp.z),
                        breakYaw, true, scissorsPitch, 1.18D, 78.0F, false, false);
                return;
            }
            case HIGH_YOYO -> {
                closeStealthBayIfF35(plane);
                float targetBearing = yawTowards(hp, tp);
                float yoYoYaw = this.dogfightPhaseTicks < 14
                        ? Mth.wrapDegrees(plane.getYRot() + this.dogfightTurnSign * 44.0F)
                        : targetBearing;
                boolean doLowYoYo = hp.y >= maxCombatY - 26.0D && agl > 66.0D;
                float yoYoPitch = doLowYoYo
                        ? (this.dogfightPhaseTicks < 14 ? 16.0F : 4.0F)
                        : (this.dogfightPhaseTicks < 13 ? -16.0F : 14.0F);
                double yoYoY = Mth.clamp(tp.y + (doLowYoYo ? -10.0D : 22.0D), minSafeY + 20.0D, maxCombatY - 10.0D);
                submit(plane, PlaneFlightController.FlightMode.CRUISE,
                        new Vec3(tp.x, yoYoY, tp.z), yoYoYaw, true, yoYoPitch,
                        doLowYoYo ? 1.12D : 1.02D, 74.0F, false, false);
                return;
            }
            case CRANK -> {
                closeStealthBayIfF35(plane);
                // Deep 54-deg BVR crank after firing AAM: maintains standoff while reducing closure rate
                float crankYaw = Mth.wrapDegrees(yawTowards(hp, tp) + this.dogfightTurnSign * 54.0F);
                submit(plane, PlaneFlightController.FlightMode.CRUISE,
                        new Vec3(tp.x, bvrPerchY, tp.z), crankYaw, false, 0.0F,
                        1.26D, 56.0F, false, false);
                return;
            }
            case BVR_PUMP -> {
                closeStealthBayIfF35(plane);
                // Cold extension to reopen long-range BVR engagement distance before turning back in
                float coldYaw = Mth.wrapDegrees(yawTowards(hp, tp) + 160.0F * this.dogfightTurnSign);
                submit(plane, PlaneFlightController.FlightMode.CRUISE,
                        new Vec3(hp.x, bvrPerchY, hp.z), coldYaw, false, 0.0F,
                        1.42D, 62.0F, false, false);
                return;
            }
            default -> {
                // BVR_INTERCEPT or WVR_PURSUIT
            }
        }

        // Select weapon first so pursuit lead matches cannon ballistics vs missile intercept
        double roughLeadTicks = Mth.clamp(dist3D * 0.055D, 1.0D, 12.0D);
        Vec3 roughLeadPos = tp.add(tVel.scale(roughLeadTicks));
        float roughYaw = yawTowards(hp, roughLeadPos);
        float roughYawErr = Math.abs(Mth.wrapDegrees(roughYaw - plane.getYRot()));

        boolean inWeaponSector = roughYawErr <= 42.0F && distH <= 560.0D;
        int slot = inWeaponSector
                ? VehicleWeapons.selectPlaneAttackWeapon(plane, 0, airTarget, distH, agl, false)
                : -1;
        if (roughYawErr > 54.0F) {
            closeStealthBayIfF35(plane);
        }
        boolean isAam = slot >= 0 && VehicleWeapons.isAaMissileSlot(plane, 0, slot);

        // Exact ballistic lead for cannon strafing; intercept lead for AAM/BVR
        Vec3 leadPos = roughLeadPos;
        if (!isAam && slot >= 0) {
            var gun = VehicleWeapons.gunData(plane, 0, slot);
            double pVel = gun != null ? Math.max(8.0D, plane.getProjectileVelocity(gun)) : 22.0D;
            double pGrav = gun != null ? Math.max(0.0D, plane.getProjectileGravity(gun)) : 0.03D;
            double tFlight = Mth.clamp(dist3D / pVel, 0.5D, 12.0D);
            leadPos = tp.add(tVel.scale(tFlight)).add(0.0D, 0.5D * pGrav * tFlight * tFlight, 0.0D);
        }
        float aimYaw = yawTowards(hp, leadPos);
        float yawErr = Math.abs(Mth.wrapDegrees(aimYaw - plane.getYRot()));

        // Keep altitude high during BVR; break neutral horizontal circles in WVR with vertical slice
        double desiredY;
        if (this.dogfightPhase == DogfightPhase.BVR_INTERCEPT) {
            desiredY = bvrPerchY;
        } else {
            double altBias = 8.0D;
            if (this.dogfightPhase == DogfightPhase.WVR_PURSUIT && yawErr > 36.0F && this.dogfightPhaseTicks > 24) {
                boolean sliceLow = ((plane.getId() & 1) == 0 && agl > 68.0D) || hp.y >= maxCombatY - 24.0D;
                altBias = sliceLow ? -14.0D : 10.0D;
            }
            desiredY = Mth.clamp(leadPos.y + altBias, minSafeY, maxCombatY - 8.0D);
        }
        double dy = hp.y - desiredY;
        float pitch = Mth.clamp((float) Math.toDegrees(Math.atan2(dy, Math.max(18.0D, distH))), -28.0F, 28.0F);

        // Energy & corner-speed management:
        // Slow to corner speed with airbrake during hard WVR turns so turn radius shrinks instead of
        // locking two fighters into a wide stalemate circle.
        double interceptSpeed;
        boolean useAirBrake = false;
        if (this.dogfightPhase == DogfightPhase.BVR_INTERCEPT || distH > 220.0D) {
            interceptSpeed = 1.40D;
        } else if (yawErr > 34.0F && distH < 175.0D) {
            interceptSpeed = yawErr > 55.0F ? 0.72D : 0.84D;
            useAirBrake = yawErr > 52.0F && distH < 140.0D;
        } else if (distH > 130.0D) {
            interceptSpeed = 1.22D;
        } else {
            double closing = myVel.subtract(tVel).dot(toTargetDir);
            interceptSpeed = closing > 1.0D ? 0.92D : 1.08D;
        }
        float maxBank = yawErr > 16.0F ? 78.0F : 46.0F;
        submit(plane, PlaneFlightController.FlightMode.ATTACK_RUN,
                new Vec3(leadPos.x, desiredY, leadPos.z), aimYaw, true, pitch,
                interceptSpeed, maxBank, false, useAirBrake);

        if (ceaseFire || slot < 0) return;

        if (isAam) {
            double aimAngle3D = yawErr;
            Vec3 shootPos = plane.getShootPos(this.unit, 1.0F);
            Vec3 barrel = plane.getShootVec(this.unit, 1.0F);
            Vec3 toTgt = tp.subtract(shootPos);
            if (barrel != null && barrel.lengthSqr() > 1.0E-6D && toTgt.lengthSqr() > 1.0E-6D) {
                double cos = Mth.clamp(barrel.normalize().dot(toTgt.normalize()), -1.0D, 1.0D);
                aimAngle3D = Math.toDegrees(Math.acos(cos));
            }
            if (aimAngle3D <= 32.0D && dist3D >= 65.0D && dist3D <= 540.0D) {
                this.missileLockTicks++;
                if (this.missileLockTicks >= 4) {
                    VehicleCrewCoordinator.recordLockWarning(airTarget, this.missileLockTicks >= 7, hp);
                    if (plane.level() instanceof ServerLevel sl) {
                        UUID ownerId = UnitCrewAdapter.getOwnerUuid(this.unit);
                        if (ownerId != null) {
                            com.poseidon.sem_classsystem.compat.sbw.RadarDatalink.recordLockedTarget(
                                    sl, ownerId, aimEnt);
                        }
                    }
                }
                if (this.missileLockTicks >= 8) {
                    if (VehicleWeapons.tryAiFirePlaneForward(plane, this.unit, airTarget, 32.0D)) {
                        this.missileLockTicks = 0;
                        if (distH >= 125.0D) {
                            closeStealthBayIfF35(plane);
                            this.dogfightPhase = DogfightPhase.CRANK;
                            this.dogfightPhaseTicks = 0;
                            this.dogfightTurnSign = -this.dogfightTurnSign;
                        }
                    }
                }
            } else {
                this.missileLockTicks = Math.max(0, this.missileLockTicks - 1);
            }
        } else if (dist3D <= 215.0D) {
            VehicleWeapons.tryAiFirePlaneForward(plane, this.unit, airTarget, 12.5D);
        }
    }

    // A400M / Transport level paradrop pass: approach -> open ramp -> drop stick -> close ramp -> RTB.
    private void tickTransportParadrop(VehicleEntity plane, Vec3 dropZone, boolean fromRadio, double cruiseAgl) {
        Vec3 hp = plane.position();
        double distH = Math.hypot(dropZone.x - hp.x, dropZone.z - hp.z);
        double dropAgl = Math.max(58.0D, cruiseAgl);
        double dropY = Math.max(dropZone.y + 58.0D,
                PlaneTerrainScanner.safeCruiseAltitude(plane, dropZone.x, dropZone.z, dropAgl));

        boolean openRamp = distH <= 105.0D;
        UltimaRatioCompat.setA400mRampOpen(plane, openRamp);

        float flyYaw = distH > 14.0D ? yawTowards(hp, dropZone) : plane.getYRot();
        submit(plane, PlaneFlightController.FlightMode.CRUISE,
                new Vec3(dropZone.x, dropY, dropZone.z),
                flyYaw, false, 0.0F, distH <= 85.0D ? 0.72D : 0.92D,
                distH <= 85.0D ? 18.0F : 36.0F, false, false);

        if (distH <= 38.0D && PlaneTerrainScanner.aglAt(plane) >= 24.0D) {
            if (!this.cargoDroppedOnPass) {
                UltimaRatioCompat.tryA400mDropCargo(plane);
                this.cargoDroppedOnPass = true;
            }
            if (this.paradropCooldown <= 0 && AirDropSupport.tryDropNextParatrooper(plane, this.unit)) {
                this.paradropCooldown = 6;
                return;
            }
            if (!AirDropSupport.hasParatroopers(plane, this.unit)) {
                UltimaRatioCompat.setA400mRampOpen(plane, false);
                this.cargoDroppedOnPass = false;
                if (fromRadio) {
                    MortarSupport.clearFireMission(this.unit);
                } else if (this.unit instanceof PmcUnitEntity pmc
                        && pmc.getOrder() == OrderType.MOVE_TO_POSITION) {
                    pmc.setOrder(OrderType.HOLD_POSITION);
                }
                if (plane.level() instanceof ServerLevel sl) {
                    BoardVehicleGoal.tryQueueAutoRunwayRtb(sl, this.unit, plane, 1.0F, 1.0F);
                }
            }
        }
    }

    private static void closeStealthBayIfF35(VehicleEntity plane) {
        if (UltimaRatioCompat.isF35(plane) && plane.getSelectedWeapon(0) != 0) {
            plane.changeWeapon(0, 0, false);
        }
    }

    private static int findPlaneCannonSlot(VehicleEntity plane) {
        var info = plane.getSeat(0);
        if (info == null) return -1;
        for (int i = 0; i < info.weapons().size(); i++) {
            if (VehicleWeapons.isLaserSlot(plane, 0, i)
                    || VehicleWeapons.isBombSlot(plane, 0, i)
                    || VehicleWeapons.isRocketSlot(plane, 0, i)
                    || VehicleWeapons.isScalpSlot(plane, 0, i)
                    || VehicleWeapons.isHarmSlot(plane, 0, i)) {
                continue;
            }
            int role = VehicleWeapons.classifySlot(plane, 0, i);
            if ((role == VehicleWeapons.WEAPON_CANNON || role == VehicleWeapons.WEAPON_MG)
                    && VehicleWeapons.hasAmmoForSlot(plane, 0, i)) {
                return i;
            }
        }
        return -1;
    }

    private static boolean isStuka(VehicleEntity plane) {
        var key = net.minecraftforge.registries.ForgeRegistries.ENTITY_TYPES.getKey(plane.getType());
        return key != null && key.getPath().toLowerCase(java.util.Locale.ROOT).contains("ju_87");
    }

    private static int selectCasMissionSlot(VehicleEntity plane, double distH, double agl,
                                            boolean preferBomb, int airWeaponMode) {
        var info = plane.getSeat(0);
        if (info == null) return -1;
        int scalp = -1, agm = -1, bomb = -1, rocket = -1, cannon = -1;
        for (int i = 0; i < info.weapons().size(); i++) {
            if (VehicleWeapons.isLaserSlot(plane, 0, i)) continue;
            int role = VehicleWeapons.classifySlot(plane, 0, i);
            if (role == VehicleWeapons.UNCLASSIFIED || !VehicleWeapons.hasAmmoForSlot(plane, 0, i)) continue;
            if (VehicleWeapons.isScalpSlot(plane, 0, i)) {
                if (scalp < 0) scalp = i;
            } else if (VehicleWeapons.isBombSlot(plane, 0, i)) {
                if (bomb < 0) bomb = i;
            } else if (VehicleWeapons.isRocketSlot(plane, 0, i)) {
                if (rocket < 0) rocket = i;
            } else if (VehicleWeapons.isHarmSlot(plane, 0, i)
                    || (role == VehicleWeapons.WEAPON_SPECIAL && !VehicleWeapons.isAaMissileSlot(plane, 0, i))) {
                if (agm < 0) agm = i;
            } else if (role == VehicleWeapons.WEAPON_CANNON || role == VehicleWeapons.WEAPON_MG) {
                if (cannon < 0) cannon = i;
            }
        }
        int chosen = switch (airWeaponMode) {
            case com.poseidon.sem_classsystem.item.ArtilleryRadioItem.AIR_GUN ->
                    cannon >= 0 ? cannon : (rocket >= 0 ? rocket : -1);
            case com.poseidon.sem_classsystem.item.ArtilleryRadioItem.AIR_ROCKET ->
                    rocket >= 0 ? rocket : (cannon >= 0 ? cannon : -1);
            case com.poseidon.sem_classsystem.item.ArtilleryRadioItem.AIR_BOMB ->
                    bomb;
            case com.poseidon.sem_classsystem.item.ArtilleryRadioItem.AIR_MISSILE -> {
                if (scalp >= 0 && distH >= 150.0D) yield scalp;
                if (agm >= 0) yield agm;
                yield scalp;
            }
            default -> {
                if (scalp >= 0 && distH >= 170.0D) yield scalp;
                if (agm >= 0 && distH >= 130.0D) yield agm;
                if (bomb >= 0 && preferBomb && agl >= VehicleWeapons.safeBombDropAgl(plane, 0, bomb)) yield bomb;
                if (cannon >= 0) yield cannon;
                if (rocket >= 0) yield rocket;
                if (bomb >= 0) yield bomb;
                if (agm >= 0) yield agm;
                yield scalp;
            }
        };
        if (chosen >= 0 && plane.getSelectedWeapon(0) != chosen) {
            plane.changeWeapon(0, chosen, false);
        }
        return chosen;
    }

    @Nullable
    private static LivingEntity findHostileNearPoint(VehicleEntity plane, Mob pilot, Vec3 center, double radius) {
        net.minecraft.world.phys.AABB box = new net.minecraft.world.phys.AABB(
                center.x - radius, center.y - 16.0D, center.z - radius,
                center.x + radius, center.y + 24.0D, center.z + radius);
        LivingEntity best = null;
        double bestScore = Double.MAX_VALUE;
        for (LivingEntity cand : plane.level().getEntitiesOfClass(LivingEntity.class, box,
                e -> UnitCrewAdapter.isAutoTargetableEnemy(pilot, e))) {
            double dSq = cand.position().distanceToSqr(center);
            if (dSq > radius * radius) continue;
            double score = VehicleWeapons.isArmoredTarget(cand) ? (dSq * 0.35D) : dSq;
            if (score < bestScore) {
                bestScore = score;
                best = cand;
            }
        }
        return best;
    }

    private Vec3 computeIngressPoint(VehicleEntity plane, Vec3 tp) {
        Vec3 hp = plane.position();
        double dx = hp.x - tp.x;
        double dz = hp.z - tp.z;
        double len = Math.hypot(dx, dz);
        double ux = len > 1.0D ? (dx / len) : -Math.sin(Math.toRadians(plane.getYRot()));
        double uz = len > 1.0D ? (dz / len) : Math.cos(Math.toRadians(plane.getYRot()));
        return new Vec3(tp.x + ux * 185.0D, tp.y + 56.0D, tp.z + uz * 185.0D);
    }

    private Vec3 computeEgressPoint(VehicleEntity plane, Vec3 tp, double dx, double dz, double distH) {
        double dirX = distH > 1.0D ? (dx / distH) : -Math.sin(Math.toRadians(plane.getYRot()));
        double dirZ = distH > 1.0D ? (dz / distH) : Math.cos(Math.toRadians(plane.getYRot()));
        double turnRad = Math.toRadians(((plane.getId() & 1) == 0) ? 35.0D : -35.0D);
        double ex = dirX * Math.cos(turnRad) - dirZ * Math.sin(turnRad);
        double ez = dirX * Math.sin(turnRad) + dirZ * Math.cos(turnRad);
        return tp.add(ex * 135.0D, 0.0D, ez * 135.0D);
    }

    private void tickRunwayLanding(VehicleEntity plane, BlockPos runwayPos, double cruiseAgl) {
        if (!(plane.level() instanceof ServerLevel sl)) return;
        if (sl.isLoaded(runwayPos)
                && !sl.getBlockState(runwayPos).is(SemcsRegistries.AIRFIELD_RUNWAY.get())
                && !sl.getBlockState(runwayPos).is(SemcsRegistries.VEHICLE_DEPOT.get())) {
            BoardVehicleGoal.clearParkDepot(this.unit);
            resetDepotProgress();
            return;
        }
        UnitCrewAdapter.setInCombat(this.unit, false);

        // RunwayBlock extends VehicleDepotBlock (empty collision shape) -> real wheel deck is runwayPos.getY()!
        Vec3 padCenter = Vec3.atBottomCenterOf(runwayPos);
        double dHorizSq = horizDistSq(plane.position(), padCenter);
        double hSpeedSq = plane.getDeltaMovement().horizontalDistanceSqr();
        boolean stoppedOnPad = isSafelyGroundedAt(plane, padCenter.y, 1.2D)
                && hSpeedSq <= 0.11D * 0.11D
                && (dHorizSq <= 11.5D * 11.5D || (this.landingRollout && this.rolloutTicks >= 180));

        if (stoppedOnPad) {
            this.landingRollout = false;
            this.rolloutTicks = 0;
            AircraftCountermeasures.refillCountermeasures(plane);
            VehicleCrewCoordinator.setVehicleStatus(plane, "PARKED");
            submit(plane, PlaneFlightController.FlightMode.PARKED, padCenter,
                    plane.getYRot(), false, 0.0F, 0.0D, 0.0F, true, true);
            float hp = plane.getHealth();
            int energy = plane.hasEnergyStorage() ? plane.getEnergy() : 0;
            int ammo = VehicleWeapons.countArtilleryAmmo(plane);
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
            boolean fullHp = hp >= plane.getMaxHealth() - 0.5F;
            // Jets hold 10M-40M FE while Depot charges at 4k FE/t; release once >=35% FE or charging stops
            boolean enoughPower = !plane.hasEnergyStorage()
                    || plane.getMaxEnergy() <= 0
                    || energy >= Math.min(plane.getMaxEnergy() - 500, (int) (plane.getMaxEnergy() * 0.35D));
            boolean needAmmo = VehicleWeapons.isVehicleLowAmmo(plane);
            boolean wasRtb = BoardVehicleGoal.isDepotRtb(this.unit);
            int idleFinishTicks = wasRtb ? 90 : 25;
            if (this.depotTotalTicks >= (wasRtb ? 360 : 200)
                    || this.parkDwellTicks >= idleFinishTicks
                    || (this.parkDwellTicks >= 20 && fullHp && enoughPower && !needAmmo)) {
                if (wasRtb) {
                    BoardVehicleGoal.markRtbCooldown(this.unit, sl.getGameTime() + 20L * 60L);
                    BoardVehicleGoal.clearParkDepot(this.unit);
                    resetDepotProgress();
                    this.rtbAlertSent = false;
                    boolean onDuty = this.unit instanceof PmcUnitEntity pmc && UnitChunkDutyGoal.dutyOf(pmc) != 0;
                    if (onDuty) {
                        UnitCrewAdapter.data(this.unit).putBoolean(NBT_PLANE_PARKED, false);
                        UnitCrewAdapter.data(this.unit).putBoolean(NBT_PLANE_TAKEOFF, true);
                        return;
                    }
                    UnitCrewAdapter.data(this.unit).putBoolean(NBT_PLANE_PARKED, true);
                    return;
                }
                // Explicit "Park at Runway" order: shut down and dismount crew neatly beside the aircraft!
                if (HeliTransportSupport.hasPlayerPassenger(plane)) {
                    BoardVehicleGoal.clearParkDepot(this.unit);
                    resetDepotProgress();
                    this.rtbAlertSent = false;
                    UnitCrewAdapter.data(this.unit).putBoolean(NBT_PLANE_PARKED, true);
                } else {
                    parkAndDismountCrew(plane);
                }
            }
            return;
        }
        resetDepotProgress();
        VehicleCrewCoordinator.setVehicleStatus(plane, BoardVehicleGoal.isDepotRtb(this.unit) ? "RTB" : "LANDING");
        flyLandingApproach(plane, runwayPos, sl.isLoaded(runwayPos) ? sl.getBlockState(runwayPos) : null, cruiseAgl, padCenter);
    }

    private void parkAndDismountCrew(VehicleEntity plane) {
        BoardVehicleGoal.clearParkDepot(this.unit);
        resetDepotProgress();
        this.landingRollout = false;
        this.rolloutTicks = 0;
        this.rtbAlertSent = false;
        UnitCrewAdapter.data(this.unit).putBoolean(NBT_PLANE_PARKED, true);
        UnitCrewAdapter.data(this.unit).remove(NBT_PLANE_TAKEOFF);
        VehicleCrewCoordinator.setVehicleStatus(plane, "PARKED");
        submit(plane, PlaneFlightController.FlightMode.PARKED, plane.position(),
                plane.getYRot(), false, 0.0F, 0.0D, 0.0F, true, true);
        java.util.List<Entity> passengers = new java.util.ArrayList<>(plane.getPassengers());
        for (Entity p : passengers) {
            if (p instanceof Mob mob && UnitCrewAdapter.isCrewCapable(mob)) {
                BoardVehicleGoal.clearVehicle(mob);
                BoardVehicleGoal.rememberParkedVehicle(mob, plane);
                mob.stopRiding();
                if (mob instanceof PmcUnitEntity pmc && pmc.getOrder() != OrderType.CEASE_FIRE) {
                    pmc.setOrder(OrderType.HOLD_POSITION);
                }
            }
        }
    }

    private void tickControlledLanding(VehicleEntity plane, BlockPos landPos, double cruiseAgl) {
        UnitCrewAdapter.setInCombat(this.unit, false);
        int surfY = PlaneTerrainScanner.surfaceAtLoaded(plane.level(), landPos.getX(), landPos.getZ());
        double groundY = surfY != Integer.MIN_VALUE ? surfY : (landPos.getY() + 1.0D);
        Vec3 touch = new Vec3(landPos.getX() + 0.5D, groundY, landPos.getZ() + 0.5D);
        double dHorizSq = horizDistSq(plane.position(), touch);
        double hSpeedSq = plane.getDeltaMovement().horizontalDistanceSqr();
        boolean stoppedRollout = this.landingRollout
                && hSpeedSq <= 0.085D * 0.085D
                && (plane.onGround() || PlaneTerrainScanner.aglAt(plane) <= 1.1D || this.rolloutTicks >= 95);
        boolean parkedAtSpot = isSafelyGroundedAt(plane, touch.y, 1.0D)
                && dHorizSq <= 10.0D * 10.0D && hSpeedSq <= 0.085D * 0.085D;
        if (stoppedRollout || parkedAtSpot) {
            this.landingRollout = false;
            this.rolloutTicks = 0;
            CompoundTag tag = UnitCrewAdapter.data(this.unit);
            boolean dismountOnPark = tag.getBoolean(NBT_PLANE_LAND_DISMOUNT);
            tag.remove(NBT_PLANE_LAND_POS);
            tag.remove(NBT_PLANE_LAND_DISMOUNT);
            if (dismountOnPark && !HeliTransportSupport.hasPlayerPassenger(plane)) {
                parkAndDismountCrew(plane);
                return;
            }
            tag.putBoolean(NBT_PLANE_PARKED, true);
            this.rtbAlertSent = false;
            VehicleCrewCoordinator.setVehicleStatus(plane, "PARKED");
            submit(plane, PlaneFlightController.FlightMode.PARKED, plane.position(),
                    plane.getYRot(), false, 0.0F, 0.0D, 0.0F, true, true);
            return;
        }
        VehicleCrewCoordinator.setVehicleStatus(plane, "LANDING");
        BlockState st = plane.level().isLoaded(landPos) ? plane.level().getBlockState(landPos) : null;
        flyLandingApproach(plane, landPos, st, cruiseAgl, null);
    }

    // Realistic fixed-wing landing state machine:
    //   1. Inbound to IAF (135m upwind @ +24m)
    //   2. Final Approach Glideslope (LANDING_GLIDE, nose-forward airspeed, aligned centerline)
    //   3. Nose-Up Flare & Forward Touchdown (LANDING_FLARE, flying speed maintained until wheels touch!)
    //   4. Ground Braking Rollout & optional Taxi to Runway Pad (LANDING_ROLLOUT -> PARKED)
    //   + Clean Go-Around if overshooting high instead of stalling/hovering mid-air!
    private void flyLandingApproach(VehicleEntity plane, BlockPos targetPos, @Nullable BlockState state,
                                    double cruiseAgl, @Nullable Vec3 taxiToPadCenter) {
        boolean loadedNow = plane.level().isLoaded(targetPos);
        if (this.approachPlan == null || !targetPos.equals(this.approachTargetPos)
                || (loadedNow && !this.approachPlanLoaded)) {
            this.approachTargetPos = targetPos;
            this.approachPlanLoaded = loadedNow;
            this.approachPlan = PlaneTerrainScanner.planLandingApproach(plane.level(), targetPos, state);
            this.passedIaf = false;
            this.landingRollout = false;
            this.rolloutTicks = 0;
        }
        Vec3 hp = plane.position();
        Vec3 touch = this.approachPlan.touchPos();
        float approachYaw = this.approachPlan.approachYaw();

        // Phase 4: Already touched down -> smooth wheel/airbrake rollout (and optional taxi onto Runway pad)
        if (this.landingRollout) {
            this.rolloutTicks++;
            double hSpeed = plane.getDeltaMovement().horizontalDistance();
            if (taxiToPadCenter != null) {
                double padDist = Math.hypot(taxiToPadCenter.x - hp.x, taxiToPadCenter.z - hp.z);
                if (hSpeed <= 0.24D && padDist > 7.5D && this.rolloutTicks < 180) {
                    // Gently taxi along the ground to center on the Runway block for repair/rearm
                    submit(plane, PlaneFlightController.FlightMode.LANDING_ROLLOUT,
                            taxiToPadCenter, yawTowards(hp, taxiToPadCenter),
                            false, 0.0F, 0.12D, 0.0F, true, false);
                    return;
                }
            }
            submit(plane, PlaneFlightController.FlightMode.LANDING_ROLLOUT,
                    taxiToPadCenter != null ? taxiToPadCenter : touch, approachYaw,
                    false, 0.0F, 0.0D, 0.0F, true, true);
            return;
        }

        double rad = Math.toRadians(approachYaw);
        double fwdX = -Math.sin(rad);
        double fwdZ = Math.cos(rad);
        double rightX = Math.cos(rad);
        double rightZ = Math.sin(rad);

        double alongDist = (touch.x - hp.x) * fwdX + (touch.z - hp.z) * fwdZ;
        double crossErr = (hp.x - touch.x) * rightX + (hp.z - touch.z) * rightZ;
        double distTouchSq = horizDistSq(hp, touch);
        double agl = PlaneTerrainScanner.aglAt(plane);
        boolean gearDown = distTouchSq <= 155.0D * 155.0D;

        // Phase 1: Fly to Initial Approach Fix (135m upwind) to align cleanly with runway axis
        if (!this.passedIaf) {
            Vec3 iaf = this.approachPlan.iafPos();
            double distIafSq = horizDistSq(hp, iaf);
            boolean alreadyAlignedOnFinal = alongDist >= 42.0D && alongDist <= 155.0D
                    && Math.abs(crossErr) <= 24.0D
                    && Math.abs(Mth.wrapDegrees(approachYaw - plane.getYRot())) < 38.0F;
            if (distIafSq <= 32.0D * 32.0D || alreadyAlignedOnFinal) {
                this.passedIaf = true;
            } else {
                double cruiseY = Math.max(iaf.y,
                        PlaneTerrainScanner.safeCruiseAltitude(plane, iaf.x, iaf.z, Math.min(cruiseAgl * 0.60D, 34.0D)));
                submit(plane, PlaneFlightController.FlightMode.CRUISE,
                        new Vec3(iaf.x, cruiseY, iaf.z),
                        yawTowards(hp, iaf), false, 0.0F, 0.72D, 42.0F, gearDown, false);
                return;
            }
        }

        // Touchdown detection: transition into ground braking rollout as soon as wheels contact runway/ground
        if (plane.onGround() || (agl <= 0.85D && alongDist <= 34.0D && alongDist >= -44.0D)) {
            this.landingRollout = true;
            this.rolloutTicks = 0;
            submit(plane, PlaneFlightController.FlightMode.LANDING_ROLLOUT,
                    taxiToPadCenter != null ? taxiToPadCenter : touch, approachYaw,
                    false, 0.0F, 0.0D, 0.0F, true, true);
            return;
        }

        // Missed-approach Go-Around: if aircraft passed >18m past touchdown while still high (or way off centerline),
        // climb smoothly back to IAF instead of stalling/hovering backwards like a helicopter!
        if ((alongDist < -18.0D && agl > 6.5D) || (Math.abs(crossErr) > 28.0D && alongDist < 34.0D && agl > 8.0D)) {
            this.passedIaf = false;
            Vec3 iaf = this.approachPlan.iafPos();
            double goAroundY = Math.max(iaf.y + 8.0D, hp.y + 12.0D);
            submit(plane, PlaneFlightController.FlightMode.CRUISE,
                    new Vec3(iaf.x, goAroundY, iaf.z),
                    yawTowards(hp, iaf), false, 0.0F, 0.86D, 44.0F, false, false);
            return;
        }

        // Phase 3: Nose-up Flare onto the runway (maintain forward flying speed -> smooth main-wheel touchdown!)
        if ((alongDist <= 26.0D && agl <= 9.0D) || (alongDist <= 14.0D && agl <= 11.5D)) {
            float crossCorr = Mth.clamp((float) (-crossErr * 0.65D), -12.0F, 12.0F);
            float flareYaw = Mth.wrapDegrees(approachYaw + crossCorr);
            submit(plane, PlaneFlightController.FlightMode.LANDING_FLARE,
                    touch, flareYaw, false, 0.0F, 0.34D, 6.0F, true, true);
            return;
        }

        // Phase 2: Steady shallow Final Approach glideslope (~10 deg) tracking runway centerline
        double clampedAlong = Math.max(0.0D, alongDist);
        double glideY = touch.y + Mth.clamp(clampedAlong * 0.175D, 0.6D, 26.0D);
        double aimAheadAlong = Math.max(0.0D, clampedAlong - 32.0D);
        Vec3 centerlineAim = new Vec3(
                touch.x - fwdX * aimAheadAlong,
                glideY,
                touch.z - fwdZ * aimAheadAlong);
        double approachSpeedFrac = Mth.clamp(0.32D + (clampedAlong / 135.0D) * 0.14D, 0.32D, 0.46D);
        submit(plane, PlaneFlightController.FlightMode.LANDING_GLIDE,
                centerlineAim, yawTowards(hp, centerlineAim), false, 0.0F,
                approachSpeedFrac, 22.0F, true, true);
    }

    private boolean tickRunwayQueueOrbit(VehicleEntity plane, BlockPos queuePos, double cruiseAgl) {
        if (!(plane.level() instanceof ServerLevel sl)) return false;
        if (!ClassSystemConfig.sbwDepotParkQueueWhenBusy()) {
            BoardVehicleGoal.clearDepotQueuePos(this.unit);
            return false;
        }
        if (sl.isLoaded(queuePos)
                && !sl.getBlockState(queuePos).is(SemcsRegistries.AIRFIELD_RUNWAY.get())
                && !sl.getBlockState(queuePos).is(SemcsRegistries.VEHICLE_DEPOT.get())) {
            BoardVehicleGoal.clearParkDepot(this.unit);
            return false;
        }
        if (plane.tickCount % 15 == 0) {
            BlockPos freePad = DepotSavedData.get(sl).findNearestFreeForKind(
                    sl, queuePos, 128.0D, UnitCrewAdapter.getOwnerUuid(this.unit), DepotSavedData.KIND_RUNWAY,
                    pad -> BoardVehicleGoal.isPadFreeFor(sl, pad, plane), false);
            if (freePad != null) {
                if (BoardVehicleGoal.isDepotRtb(this.unit)) {
                    BoardVehicleGoal.setDepotRtb(this.unit, freePad);
                } else {
                    BoardVehicleGoal.setParkDepot(this.unit, freePad);
                }
                tickRunwayLanding(plane, freePad, cruiseAgl);
                return true;
            }
        }
        UnitCrewAdapter.setInCombat(this.unit, false);
        VehicleCrewCoordinator.setVehicleStatus(plane, BoardVehicleGoal.isDepotRtb(this.unit) ? "RTB" : "LANDING");
        flyOrbit(plane, Vec3.atCenterOf(queuePos), 85.0D, Math.max(36.0D, cruiseAgl * 0.80D), 0.72D, 1.0D);
        return true;
    }

    private boolean hasActiveDuty(VehicleEntity plane) {
        if (!(this.unit instanceof PmcUnitEntity pmc)) return false;
        int mode = UnitChunkDutyGoal.dutyOf(pmc);
        if (mode == 0) return false;
        String dutyDim = pmc.getPersistentData().getString("semcs_duty_dim");
        return dutyDim.isEmpty() || dutyDim.equals(plane.level().dimension().location().toString());
    }

    private static double roleAltBonus(HullClassifier.Role role) {
        return switch (role) {
            case PLANE_FIGHTER -> 38.0D;
            case PLANE_GUNSHIP -> 32.0D;
            case PLANE_TRANSPORT -> 22.0D;
            default -> 8.0D;
        };
    }

    private static double orbitRadiusForRole(HullClassifier.Role role) {
        return switch (role) {
            case PLANE_FIGHTER -> 175.0D;
            case PLANE_GUNSHIP -> 152.0D;
            case PLANE_TRANSPORT -> 140.0D;
            default -> 132.0D;
        };
    }

    private static double dynamicTransitSpeed(HullClassifier.Role role, double distH) {
        double maxDash = switch (role) {
            case PLANE_FIGHTER -> 1.44D;
            case PLANE_TRANSPORT, PLANE_GUNSHIP -> 1.22D;
            default -> 1.38D;
        };
        if (distH <= 120.0D) {
            return 0.98D;
        }
        if (distH >= 280.0D) {
            return maxDash;
        }
        double t = (distH - 120.0D) / 160.0D;
        return Mth.lerp(t, 1.04D, maxDash);
    }

    private static double dynamicTransitAgl(HullClassifier.Role role, double distH, double baseCruiseAgl) {
        double base = baseCruiseAgl + roleAltBonus(role);
        if (distH <= 120.0D) {
            return base;
        }
        double extra = Mth.clamp((distH - 120.0D) / 160.0D, 0.0D, 1.0D) * 32.0D;
        return base + extra;
    }

    private static double formationAltOffset(VehicleEntity plane) {
        return (Math.abs(plane.getId()) % 4) * 10.0D;
    }

    private static Vec3 applyFormationTransitOffset(VehicleEntity plane, Vec3 baseDest, float refYawDeg) {
        int slot = Math.abs(plane.getId()) % 4;
        if (slot == 0) return baseDest;
        double phaseRad = Math.toRadians(refYawDeg + 125.0D + (slot - 1) * 55.0D);
        double offsetDist = 18.0D + slot * 14.0D;
        return baseDest.add(-Math.sin(phaseRad) * offsetDist, 0.0D, Math.cos(phaseRad) * offsetDist);
    }

    private void flyDynamicTransit(VehicleEntity plane, HullClassifier.Role role,
                                   Vec3 dest, double distH, double baseCruiseAgl) {
        flyDynamicTransit(plane, role, dest, distH, baseCruiseAgl, 0.0D);
    }

    private void flyDynamicTransit(VehicleEntity plane, HullClassifier.Role role,
                                   Vec3 dest, double distH, double baseCruiseAgl, double extraAgl) {
        double targetAgl = dynamicTransitAgl(role, distH, baseCruiseAgl) + extraAgl;
        double speedFrac = dynamicTransitSpeed(role, distH);
        double flyY = PlaneTerrainScanner.safeCruiseAltitude(plane, dest.x, dest.z, targetAgl);
        submit(plane, PlaneFlightController.FlightMode.CRUISE,
                new Vec3(dest.x, flyY, dest.z),
                yawTowards(plane.position(), dest), false, 0.0F, speedFrac, 48.0F, false, false);
    }

    private boolean tickFlightDutyOrOrder(VehicleEntity plane, HullClassifier.Role role, double cruiseAgl) {
        if (!(this.unit instanceof PmcUnitEntity pmc)) return false;
        int mode = UnitChunkDutyGoal.dutyOf(pmc);
        String dutyDim = pmc.getPersistentData().getString("semcs_duty_dim");
        boolean sameDim = dutyDim.isEmpty() || dutyDim.equals(plane.level().dimension().location().toString());
        if (mode != 0 && sameDim) {
            if (mode == UnitChunkDutyGoal.DUTY_ROUTE || mode == UnitChunkDutyGoal.DUTY_FLY_ROUTE) {
                long[] route = UnitChunkDutyGoal.dutyRoute(pmc);
                if (route.length > 0) {
                    CompoundTag tag = pmc.getPersistentData();
                    int idx = tag.contains("semcs_route_idx") ? tag.getInt("semcs_route_idx") : this.dutyRouteIdx;
                    if (idx < 0 || idx >= route.length) idx = 0;
                    BlockPos wp = BlockPos.of(route[idx]);
                    Vec3 dest = new Vec3(wp.getX() + 0.5D, wp.getY(), wp.getZ() + 0.5D);
                    if (horizDistSq(plane.position(), dest) <= 32.0D * 32.0D) {
                        idx = (idx + 1) % route.length;
                        wp = BlockPos.of(route[idx]);
                        dest = new Vec3(wp.getX() + 0.5D, wp.getY(), wp.getZ() + 0.5D);
                    }
                    this.dutyRouteIdx = idx;
                    tag.putInt("semcs_route_idx", idx);
                    double distH = Math.hypot(dest.x - plane.getX(), dest.z - plane.getZ());
                    flyDynamicTransit(plane, role, dest, distH, cruiseAgl, formationAltOffset(plane));
                    return true;
                }
            } else if (mode == UnitChunkDutyGoal.DUTY_GUARD
                    || mode == UnitChunkDutyGoal.DUTY_PATROL
                    || mode == UnitChunkDutyGoal.DUTY_FLY_PATROL) {
                long[] chunks = UnitChunkDutyGoal.dutyChunks(pmc);
                int cx = UnitChunkDutyGoal.dutyChunkX(pmc);
                int cz = UnitChunkDutyGoal.dutyChunkZ(pmc);
                if (chunks.length > 0) {
                    int cIdx = (int) ((plane.level().getGameTime() / 220L) % chunks.length);
                    net.minecraft.world.level.ChunkPos cp = new net.minecraft.world.level.ChunkPos(chunks[cIdx]);
                    cx = cp.x;
                    cz = cp.z;
                }
                Vec3 center = new Vec3(cx * 16.0D + 8.0D, plane.getY(), cz * 16.0D + 8.0D);
                double distH = Math.hypot(center.x - plane.getX(), center.z - plane.getZ());
                if (distH > 135.0D) {
                    flyDynamicTransit(plane, role, center, distH, cruiseAgl, formationAltOffset(plane));
                } else {
                    flyOrbit(plane, center, orbitRadiusForRole(role), cruiseAgl + roleAltBonus(role), 0.80D, 1.0D);
                }
                return true;
            }
        }

        OrderType order = pmc.getOrder();
        if (order == OrderType.MOVE_TO_POSITION) {
            Vec3 dest = pmc.getMoveToTarget();
            if (dest != null && dest.lengthSqr() > 1.0E-4D) {
                double distH = Math.hypot(dest.x - plane.getX(), dest.z - plane.getZ());
                if (distH > 108.0D) {
                    flyDynamicTransit(plane, role, dest, distH, cruiseAgl, formationAltOffset(plane));
                } else {
                    flyOrbit(plane, dest, orbitRadiusForRole(role), cruiseAgl + roleAltBonus(role), 0.78D, 1.0D);
                }
                return true;
            }
        } else if (order == OrderType.FOLLOW_COMMANDER
                || order == OrderType.FORM_WEDGE
                || order == OrderType.FORM_COLUMN) {
            UUID ownerId = pmc.getOwnerUUID();
            Player owner = ownerId != null ? plane.level().getPlayerByUUID(ownerId) : null;
            if (owner != null && owner.isAlive()) {
                Vec3 anchor = owner.position();
                double distH = Math.hypot(anchor.x - plane.getX(), anchor.z - plane.getZ());
                if (distH > 140.0D) {
                    Vec3 formDest = applyFormationTransitOffset(plane, anchor, owner.getYRot());
                    flyDynamicTransit(plane, role, formDest, distH, cruiseAgl, formationAltOffset(plane));
                } else {
                    flyOrbit(plane, anchor, orbitRadiusForRole(role), cruiseAgl + roleAltBonus(role), 0.80D, 1.0D);
                }
                return true;
            }
        }
        return false;
    }

    private void flyOrbit(VehicleEntity plane, Vec3 center, double radius, double agl, double speedFrac, double dirSign) {
        int slot = Math.abs(plane.getId()) % 4;
        double effRadius = radius + slot * 14.0D;
        double effAgl = agl + slot * 10.0D;
        Vec3 hp = plane.position();
        if (Double.isNaN(this.orbitAngleRad)) {
            this.orbitAngleRad = Math.atan2(hp.z - center.z, hp.x - center.x);
        }
        double dist = Math.hypot(hp.x - center.x, hp.z - center.z);
        double targetAng = Math.atan2(hp.z - center.z, hp.x - center.x) + dirSign * 0.48D;
        double leadX = center.x + Math.cos(targetAng) * effRadius;
        double leadZ = center.z + Math.sin(targetAng) * effRadius;
        double flyY = PlaneTerrainScanner.safeCruiseAltitude(plane, leadX, leadZ, effAgl);
        float yaw = yawTowards(hp, new Vec3(leadX, flyY, leadZ));
        float maxBank = dist > effRadius * 1.4D ? 48.0F : 34.0F;
        submit(plane, PlaneFlightController.FlightMode.CRUISE,
                new Vec3(leadX, flyY, leadZ), yaw, false, 0.0F, speedFrac, maxBank, false, false);
    }

    private boolean hasActiveFlightOrder(VehicleEntity plane) {
        if (!(this.unit instanceof PmcUnitEntity pmc)) return false;
        int mode = UnitChunkDutyGoal.dutyOf(pmc);
        String dutyDim = pmc.getPersistentData().getString("semcs_duty_dim");
        boolean sameDim = dutyDim.isEmpty() || dutyDim.equals(plane.level().dimension().location().toString());
        if (mode != 0 && sameDim) return true;
        OrderType order = pmc.getOrder();
        if (order == OrderType.FOLLOW_COMMANDER
                || order == OrderType.FORM_WEDGE
                || order == OrderType.FORM_COLUMN) {
            UUID ownerId = pmc.getOwnerUUID();
            Player owner = ownerId != null ? plane.level().getPlayerByUUID(ownerId) : null;
            return owner != null && owner.isAlive();
        }
        if (order == OrderType.MOVE_TO_POSITION) {
            Vec3 dest = pmc.getMoveToTarget();
            return dest != null && dest.lengthSqr() > 1.0E-4D && horizDistSq(plane.position(), dest) > 20.0D * 20.0D;
        }
        return false;
    }

    @Nullable
    private Entity resolveTarget(VehicleEntity plane) {
        HullClassifier.Role role = HullClassifier.roleOf(plane);
        int airMode = getAirMode(this.unit);
        boolean preferAir = role == HullClassifier.Role.PLANE_FIGHTER || airMode == AIR_MODE_CAP;
        double baseRange = ClassSystemConfig.sbwPlaneEngageRange();
        double range = preferAir ? Math.max(baseRange, 480.0D) : Math.max(baseRange, 340.0D);
        // Wingman mutual support: fighters scramble first to clear a bandit off a distressed squadmate's 6
        if (airMode != AIR_MODE_CAS && preferAir && plane.level() instanceof ServerLevel slWing) {
            Entity rescue = VehicleCrewCoordinator.findWingmanDistressTarget(slWing, plane, this.unit, Math.max(range, 480.0D));
            if (rescue != null) {
                return rescue;
            }
        }
        // Check allied ground radar datalink first for BVR air contacts (up to 640m, including drones & unmanned UCAVs)
        if (airMode != AIR_MODE_CAS && plane.level() instanceof ServerLevel sl) {
            Entity cued = com.poseidon.sem_classsystem.compat.sbw.RadarDatalink.queryForAircraft(
                    sl, plane, this.unit, range);
            if (cued != null && VehicleWeapons.isValidAirDefenseTarget(this.unit, cued)) {
                return cued;
            }
        }
        LivingEntity primary = VehicleCrewCoordinator.resolvePrimaryTarget(plane, this.unit, range, preferAir, airMode);
        // Never let a ground mob mask an unmanned enemy UCAV / Drone in A2A or Multirole mode!
        if (airMode != AIR_MODE_CAS && (primary == null || !VehicleWeapons.isAirEntity(primary))) {
            Entity unmannedAir = VehicleWeapons.resolveAirDefenseTarget(plane, this.unit, Math.min(range, 320.0D), null);
            if (unmannedAir != null && VehicleWeapons.isAirEntity(unmannedAir)) {
                Entity airRoot = unmannedAir.getVehicle() != null ? unmannedAir.getVehicle() : unmannedAir;
                if (!airRoot.onGround() && (primary == null || preferAir
                        || plane.distanceToSqr(unmannedAir) <= 240.0D * 240.0D)) {
                    return unmannedAir;
                }
            }
        }
        return primary;
    }

    private static boolean isSafelyGroundedAt(VehicleEntity plane, double targetY, double margin) {
        if (plane.onGround()) return true;
        if (Math.abs(plane.getY() - targetY) > margin) return false;
        BlockPos below = plane.blockPosition().below();
        var level = plane.level();
        if (!level.getBlockState(below).getCollisionShape(level, below).isEmpty()) return true;
        BlockPos below2 = below.below();
        return !level.getBlockState(below2).getCollisionShape(level, below2).isEmpty();
    }

    private static void submit(VehicleEntity plane, PlaneFlightController.FlightMode mode, Vec3 targetPos,
                               float yaw, boolean hasPitch, float pitchDeg, double speedFrac,
                               float maxBank, boolean gearDown, boolean airBrake) {
        PlaneFlightController.submitOrder(plane, mode, targetPos, yaw, hasPitch, pitchDeg,
                speedFrac, maxBank, gearDown, airBrake);
    }

    private static float yawTowards(Vec3 from, Vec3 to) {
        double dx = to.x - from.x;
        double dz = to.z - from.z;
        if (dx * dx + dz * dz < 1.0E-4D) return 0.0F;
        return (float) (Mth.atan2(-dx, dz) * (180.0D / Math.PI));
    }

    private static double horizDistSq(Vec3 a, Vec3 b) {
        double dx = a.x - b.x;
        double dz = a.z - b.z;
        return dx * dx + dz * dz;
    }
}
