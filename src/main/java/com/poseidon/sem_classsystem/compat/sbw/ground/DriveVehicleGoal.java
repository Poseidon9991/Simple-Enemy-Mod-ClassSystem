package com.poseidon.sem_classsystem.compat.sbw.ground;

import com.atsuishio.superbwarfare.entity.vehicle.SodayoPickUpRocketEntity;
import com.atsuishio.superbwarfare.entity.vehicle.base.VehicleEntity;
import com.poseidon.sem_classsystem.compat.sbw.DragonRiseCompat;
import com.poseidon.sem_classsystem.compat.sbw.FcpCompat;
import com.poseidon.sem_classsystem.compat.sbw.HullClassifier;
import com.poseidon.sem_classsystem.compat.sbw.MortarSupport;
import com.poseidon.sem_classsystem.compat.sbw.UltimaRatioCompat;
import com.poseidon.sem_classsystem.compat.sbw.RadarDatalink;
import com.poseidon.sem_classsystem.compat.sbw.UnitCrewAdapter;
import com.poseidon.sem_classsystem.compat.sbw.VehicleCrewCoordinator;
import com.poseidon.sem_classsystem.compat.sbw.VehicleWeapons;
import com.poseidon.sem_classsystem.config.ClassSystemConfig;
import com.poseidon.sem_classsystem.entity.ai.UnitChunkDutyGoal;
import com.poseidon.sem_classsystem.faction.WeaponClass;
import com.poseidon.sem_classsystem.registry.SemcsRegistries;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.ai.goal.Goal;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import net.nekoyuni.SimpleEnemyMod.entity.ai.orders.OrderType;
import net.nekoyuni.SimpleEnemyMod.entity.unit.PmcUnitEntity;

import javax.annotation.Nullable;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.Iterator;
import java.util.List;
import java.util.UUID;

// Driver seat (seat 0) AI for ground vehicles:
// - Uses GroundVehicleNavigator (hull A*, cave/pit rejection, breadcrumb reverse).
// - Tank: 28-55m standoff with ~28 deg front-armor angling.
// - IFV/APC: closes to ~24m, dismounts SMG/SHOTGUN/HEAVY passengers, re-boards after combat.
// - SPAA: prioritizes airborne threats up to aaEngageRange.
// - Starts FCP 2.0+ engines automatically and drives SBW turret/weapon aim.
public class DriveVehicleGoal extends Goal {

    private static final int RECALL_IDLE_TICKS = 100;
    public static final double ARTY_MIN_RANGE = 55.0D;

    private final Mob unit;
    private final GroundVehicleNavigator navigator = new GroundVehicleNavigator();
    private final List<UUID> dismountedAssaulters = new ArrayList<>();
    @Nullable
    private VehicleEntity activeVehicle;

    private int scanCooldown = 0;
    private int closeThreatCooldown = 0;
    private LivingEntity cachedCloseThreat = null;
    private Entity cachedAirTarget = null;
    private int idleTicks = 0;
    private int parkDwellTicks = 0;
    private int parkCloseStallTicks = 0;
    private int depotTotalTicks = 0;
    private float lastDepotHp = -1.0F;
    private int lastDepotEnergy = -1;
    private int lastDepotAmmo = -1;
    private int dutyRouteIdx = 0;
    private boolean dismountedForFight = false;
    private int combatMoveState = 0; // 0 = hold/engage, 1 = advancing, -1 = backing off
    private int artyMoveState = 0; // 0 = fire position, 1 = closing to max range, -1 = backing out of min range
    private int decoyCooldown = 0;
    private int artyShotsSinceScoot = 0;
    private int artyScootTicks = 0;
    @Nullable
    private Vec3 artyScootDest = null;
    @Nullable
    private Vec3 lastArtyMissionPos = null;
    private boolean hadArtyMission = false;
    private int artyScootCount = 0;
    private boolean m270CabPivotActive = false;
    @Nullable
    private Vec3 lastMoveOrderDest = null;
    private boolean moveOrderArrived = false;
    private long convoyCacheTick = Long.MIN_VALUE;
    @Nullable private Vec3 cachedConvoyOffset = null;
    @Nullable private Vec3 cachedConvoyDest = null;
    private double cachedConvoySpeedScale = 1.0D;

    // Pure convoy speed-matching helper (unit-testable): when a faster ground vehicle pulls ahead
    // of a slower allied armored vehicle in the same move group, throttle down to keep cohesion.
    public static double computeConvoySpeedScale(boolean isFastRole, double leadAheadBlocks) {
        if (!isFastRole || leadAheadBlocks <= 10.0D) return 1.0D;
        if (leadAheadBlocks >= 28.0D) return 0.40D;
        return 0.65D;
    }

    public static boolean shouldDriveToMoveDest(double distSq, double arriveRadius,
                                                double resumeRadius, boolean alreadyArrived) {
        double threshold = alreadyArrived ? resumeRadius : arriveRadius;
        return distSq > threshold * threshold;
    }

    // Pure single-seat M270 cab-clearance pivot state machine:
    // - Only pivots when the ballistic solution elevation is below the 30-deg cab roof (< 32 deg)
    //   and target bearing sits inside the +-50 deg cab block (<= 54 deg).
    // - Once committed to pivoting, stays committed until |relYaw| >= 68 deg (hysteresis) so
    //   single-seat M270 never twitches between stop/aim/pivot on alternating ticks.
    public static boolean updateM270CabPivotState(boolean wasPivoting, double relYawAbsDeg,
                                                  double launchElevDeg) {
        if (launchElevDeg >= 32.0D) {
            return false;
        }
        return wasPivoting ? (relYawAbsDeg < 68.0D) : (relYawAbsDeg <= 54.0D);
    }

    public DriveVehicleGoal(Mob unit) {
        this.unit = unit;
        this.setFlags(EnumSet.of(Flag.MOVE, Flag.LOOK));
    }

    private static void setDriverTurretTarget(VehicleEntity vehicle, String uuid) {
        if (vehicle.hasTurret() && vehicle.getTurretControllerIndex() == 0) {
            vehicle.getEntityData().set(VehicleEntity.AI_TURRET_TARGET_UUID, uuid);
        }
    }

    private void resetDepotProgress() {
        this.parkDwellTicks = 0;
        this.parkCloseStallTicks = 0;
        this.depotTotalTicks = 0;
        this.lastDepotHp = -1.0F;
        this.lastDepotEnergy = -1;
        this.lastDepotAmmo = -1;
    }

    private boolean checkAndStartNeedsBreak(VehicleEntity vehicle) {
        if (com.poseidon.sem_classsystem.compat.sbw.air.HeliTransportSupport.hasPlayerPassenger(vehicle)) {
            return false;
        }
        if (this.idleTicks % 40 == 20
                && this.unit instanceof PmcUnitEntity pmc
                && com.poseidon.sem_classsystem.needs.UnitNeeds.appliesTo(pmc)
                && !com.poseidon.sem_classsystem.needs.UnitNeeds.isRestingAtDepot(pmc)
                && vehicle.onGround()
                && vehicle.getDeltaMovement().horizontalDistanceSqr() < 0.01D
                && (com.poseidon.sem_classsystem.entity.ai.UnitSleepGoal.canStepOutToBed(pmc)
                        || com.poseidon.sem_classsystem.entity.ai.UnitEatGoal.canStepOutToChest(pmc))) {
            com.poseidon.sem_classsystem.needs.UnitNeeds.setOnNeedsBreak(pmc, true);
            pmc.stopRiding();
            return true;
        }
        return false;
    }

    @Override
    public boolean canUse() {
        if (!UnitCrewAdapter.canUseVehicles(this.unit)) return false;
        if (!(this.unit.getVehicle() instanceof VehicleEntity vehicle)) return false;
        if (vehicle.isWreck()) return false;
        if (!HullClassifier.isDrivableGroundHull(vehicle) || HullClassifier.isEmplacement(vehicle)) return false;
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
        this.navigator.reset();
        this.idleTicks = 0;
        this.combatMoveState = 0;
        this.artyMoveState = 0;
        this.artyShotsSinceScoot = 0;
        this.artyScootTicks = 0;
        this.artyScootDest = null;
        this.lastArtyMissionPos = null;
        this.hadArtyMission = false;
        this.m270CabPivotActive = false;
        this.lastMoveOrderDest = null;
        this.moveOrderArrived = false;
        this.convoyCacheTick = Long.MIN_VALUE;
        this.cachedConvoyOffset = null;
        this.cachedConvoyDest = null;
        this.cachedConvoySpeedScale = 1.0D;
        this.dismountedForFight = false;
        this.dismountedAssaulters.clear();
        resetDepotProgress();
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
            GroundVehicleNavigator.stop(vehicle);
            setDriverTurretTarget(vehicle, "");
            VehicleCrewCoordinator.setVehicleStatus(vehicle, "");
        }
        this.activeVehicle = null;
        this.artyShotsSinceScoot = 0;
        this.artyScootTicks = 0;
        this.artyScootDest = null;
        this.lastArtyMissionPos = null;
        this.hadArtyMission = false;
        this.m270CabPivotActive = false;
        this.lastMoveOrderDest = null;
        this.moveOrderArrived = false;
        this.convoyCacheTick = Long.MIN_VALUE;
        this.cachedConvoyOffset = null;
        this.cachedConvoyDest = null;
        this.cachedConvoySpeedScale = 1.0D;
        this.dismountedForFight = false;
        this.dismountedAssaulters.clear();
        resetDepotProgress();
        UnitCrewAdapter.setInCombat(this.unit, false);
        this.navigator.reset();
    }

    @Override
    public void tick() {
        if (!(this.unit.getVehicle() instanceof VehicleEntity vehicle)) return;
        this.activeVehicle = vehicle;

        if (FcpCompat.engineBlocked(vehicle)) {
            FcpCompat.holdEngineStart(vehicle);
        }

        HullClassifier.Role role = HullClassifier.roleOf(vehicle);
        if (role == HullClassifier.Role.ARTILLERY) {
            tickArtilleryRole(vehicle);
            return;
        }
        if (UltimaRatioCompat.isRadarVehicle(vehicle)) {
            tickRadarTruckRole(vehicle);
            return;
        }
        if (UltimaRatioCompat.isVlsSam(vehicle)) {
            UltimaRatioCompat.syncVlsOwner(vehicle, this.unit);
        }
        // AI-crewed SBW/FCP/DragonRise radar-equipped vehicles (SPAA, SAM, radar trucks) share air tracks on RadarDatalink
        if (vehicle.level() instanceof ServerLevel sl && HullClassifier.hasOwnAirRadar(vehicle)) {
            RadarDatalink.tickAiSbwRadarEmitter(sl, vehicle, this.unit);
        }

        OrderType order = (this.unit instanceof PmcUnitEntity pmc) ? pmc.getOrder() : OrderType.FREE_FIRE;
        boolean ceaseFire = order == OrderType.CEASE_FIRE;
        boolean holdPos = order == OrderType.HOLD_POSITION;
        boolean moveOrder = order == OrderType.MOVE_TO_POSITION;
        boolean followOrder = order == OrderType.FOLLOW_COMMANDER
                || order == OrderType.FORM_WEDGE
                || order == OrderType.FORM_COLUMN;

        if (this.decoyCooldown > 0) this.decoyCooldown--;

        // Explicit (non-RTB) Park at Depot / Park Here orders take priority over autonomous target chasing
        // so distant enemies never cancel a player's Park order (defensive turret fire still works!).
        boolean explicitParkOrdered = (BoardVehicleGoal.getParkDepot(this.unit) != null
                || BoardVehicleGoal.getDepotQueuePos(this.unit) != null) && !BoardVehicleGoal.isDepotRtb(this.unit);
        boolean explicitFieldPark = BoardVehicleGoal.getParkFieldSpot(this.unit) != null;
        if (explicitParkOrdered || explicitFieldPark) {
            if (tickDepotParking(vehicle) || tickFieldParking(vehicle)) {
                if (!ceaseFire) {
                    Entity defTarget = (role == HullClassifier.Role.SPAA || HullClassifier.isAirDefense(vehicle))
                            ? resolveAirTarget(vehicle) : resolveTarget(vehicle);
                    if (defTarget != null) {
                        operateDriverWeapons(vehicle, defTarget);
                    } else {
                        setDriverTurretTarget(vehicle, "");
                    }
                }
                return;
            }
        }

        Entity target = ceaseFire ? null
                : ((role == HullClassifier.Role.SPAA || HullClassifier.isAirDefense(vehicle))
                ? resolveAirTarget(vehicle)
                : resolveTarget(vehicle));

        if (target == null) {
            UnitCrewAdapter.setInCombat(this.unit, false);
            setDriverTurretTarget(vehicle, "");
            this.combatMoveState = 0;

            // SAM-only / VLS vehicles still shoot-and-scoot if ground enemies rush within 28m
            if (!holdPos && !moveOrder && !ceaseFire && role == HullClassifier.Role.SPAA && VehicleWeapons.isSamOnlyVehicle(vehicle)) {
                LivingEntity closeThreat = findCloseThreat(vehicle, 28.0D);
                if (closeThreat != null) {
                    VehicleCrewCoordinator.setVehicleStatus(vehicle, "SCOOT");
                    if (prepareVlsMove(vehicle)) {
                        UnitCrewAdapter.setInCombat(this.unit, true);
                        Vec3 away = vehicle.position().subtract(closeThreat.position());
                        Vec3 dir = away.horizontalDistanceSqr() > 1.0E-4D
                                ? new Vec3(away.x, 0.0D, away.z).normalize()
                                : new Vec3(1.0D, 0.0D, 0.0D);
                        this.navigator.driveToward(vehicle, this.unit, vehicle.position().add(dir.scale(34.0D)));
                    }
                    return;
                }
            }

            this.idleTicks++;
            if (this.dismountedForFight && this.idleTicks >= RECALL_IDLE_TICKS) {
                recallDismountedPassengers(vehicle);
            }
            if (checkAndStartNeedsBreak(vehicle)) {
                return;
            }
            if (tickDepotParking(vehicle) || tickFieldParking(vehicle)) {
                return;
            }
            tickIdleDuty(vehicle);
            return;
        }

        resetDepotProgress();
        this.idleTicks = 0;
        UnitCrewAdapter.setInCombat(this.unit, true);

        // Reactive smoke countermeasures on incoming missile threat or damage under fire
        float hpFrac = vehicle.getMaxHealth() > 0.0F ? vehicle.getHealth() / vehicle.getMaxHealth() : 1.0F;
        if (this.decoyCooldown <= 0
                && (VehicleWeapons.hasIncomingGroundMissileThreat(vehicle, this.unit) || hpFrac < 0.55F)
                && VehicleWeapons.tryReleaseDecoy(vehicle)) {
            this.decoyCooldown = 140;
        }

        double distSq = vehicle.distanceToSqr(target);
        // Explicit player movement orders (HOLD / MOVE_TO_POSITION / FOLLOW) always beat combat chasing!
        if (holdPos) {
            this.combatMoveState = 0;
            VehicleCrewCoordinator.setVehicleStatus(vehicle, "COMBAT");
            GroundVehicleNavigator.stop(vehicle);
            this.navigator.faceBearing(vehicle, role == HullClassifier.Role.TANK
                    ? angledPoint(vehicle, target.position(), 28.0D) : target.position(), false);
        } else if (moveOrder && this.unit instanceof PmcUnitEntity pmc) {
            Vec3 dest = pmc.getMoveToTarget();
            if (dest != null && dest.lengthSqr() > 1.0E-4D) {
                if (this.lastMoveOrderDest == null || this.lastMoveOrderDest.distanceToSqr(dest) > 2.25D) {
                    this.lastMoveOrderDest = dest;
                    this.moveOrderArrived = false;
                }
                Vec3 spaced = applyConvoyOffset(vehicle, dest);
                double dx = vehicle.getX() - spaced.x;
                double dz = vehicle.getZ() - spaced.z;
                if (shouldDriveToMoveDest(dx * dx + dz * dz, 7.5D, 15.0D, this.moveOrderArrived)) {
                    this.moveOrderArrived = false;
                    this.combatMoveState = 0;
                    VehicleCrewCoordinator.setVehicleStatus(vehicle, "CONVOY");
                    if (prepareVlsMove(vehicle)) {
                        this.navigator.driveToward(vehicle, this.unit, spaced);
                    }
                } else {
                    // Arrived at commanded spot: hold there and engage without chasing enemies away
                    this.moveOrderArrived = true;
                    this.combatMoveState = 0;
                    VehicleCrewCoordinator.setVehicleStatus(vehicle, "COMBAT");
                    GroundVehicleNavigator.stop(vehicle);
                    this.navigator.faceBearing(vehicle, role == HullClassifier.Role.TANK
                            ? angledPoint(vehicle, target.position(), 28.0D) : target.position(), false);
                }
            } else {
                driveByRole(vehicle, role, target, distSq, hpFrac);
            }
        } else if (followOrder && this.unit instanceof PmcUnitEntity pmc) {
            UUID ownerId = pmc.getOwnerUUID();
            Player owner = ownerId != null ? vehicle.level().getPlayerByUUID(ownerId) : null;
            double standoff = 16.0D + (Math.abs(vehicle.getId()) % 3) * 8.0D;
            if (owner != null && owner.isAlive() && owner.getVehicle() != vehicle
                    && vehicle.distanceToSqr(owner) > (standoff + 14.0D) * (standoff + 14.0D)) {
                this.combatMoveState = 0;
                VehicleCrewCoordinator.setVehicleStatus(vehicle, "CONVOY");
                if (prepareVlsMove(vehicle)) {
                    this.navigator.driveToward(vehicle, this.unit, applyConvoyOffset(vehicle, owner.position()));
                }
            } else {
                driveByRole(vehicle, role, target, distSq, hpFrac);
            }
        } else {
            driveByRole(vehicle, role, target, distSq, hpFrac);
        }
        operateDriverWeapons(vehicle, target);
    }

    private void driveByRole(VehicleEntity vehicle, HullClassifier.Role role,
                             Entity target, double distSq, float hpFrac) {
        boolean hasLos = this.unit.getSensing().hasLineOfSight(target);
        boolean lowHp = hpFrac < 0.42F;
        boolean cannonReloading = (role == HullClassifier.Role.TANK || role == HullClassifier.Role.IFV_APC)
                && VehicleCrewCoordinator.isMainCannonReloading(vehicle);
        boolean reloadCover = cannonReloading
                && (VehicleCrewCoordinator.wasDamagedRecently(vehicle, 60L) || distSq < 38.0D * 38.0D);

        double advanceEnter;
        double advanceExit;
        double retreatEnter;
        double retreatExit;
        switch (role) {
            case TANK -> {
                advanceEnter = hasLos ? 62.0D : 34.0D;
                advanceExit = hasLos ? 44.0D : 26.0D;
                retreatEnter = lowHp ? 32.0D : (cannonReloading ? 24.0D : 16.0D);
                retreatExit = lowHp ? 44.0D : (cannonReloading ? 32.0D : 24.0D);
                if (reloadCover) {
                    retreatEnter = Math.max(retreatEnter, 36.0D);
                    retreatExit = Math.max(retreatExit, 46.0D);
                }
            }
            case IFV_APC -> {
                advanceEnter = hasLos ? 40.0D : 26.0D;
                advanceExit = hasLos ? 28.0D : 20.0D;
                retreatEnter = lowHp ? 24.0D : 12.0D;
                retreatExit = lowHp ? 34.0D : 18.0D;
                if (reloadCover) {
                    retreatEnter = Math.max(retreatEnter, 36.0D);
                    retreatExit = Math.max(retreatExit, 46.0D);
                }
                if (!this.dismountedForFight && distSq <= 32.0D * 32.0D) {
                    dismountAssaultPassengers(vehicle);
                    this.dismountedForFight = true;
                }
            }
            case SPAA -> {
                if (UltimaRatioCompat.isVlsSam(vehicle)) {
                    // VLS SAMs (Mamba / VL MICA) must stay stationary so stabilizers & vertical silo deploy
                    this.combatMoveState = 0;
                    VehicleCrewCoordinator.setVehicleStatus(vehicle, "COMBAT");
                    GroundVehicleNavigator.stop(vehicle);
                    return;
                }
                boolean air = VehicleWeapons.isAirEntity(target);
                boolean samOnly = VehicleWeapons.isSamOnlyVehicle(vehicle);
                if (air && samOnly) {
                    // SAM-only SHORAD (ASRAD): hold steady to lock & fire within seek range
                    double aaRange = VehicleWeapons.computeAaEngageRange(vehicle);
                    advanceEnter = Math.max(120.0D, aaRange * 0.85D);
                    advanceExit = Math.max(95.0D, aaRange * 0.70D);
                    retreatEnter = 0.0D;
                    retreatExit = 0.0D;
                } else {
                    advanceEnter = air ? 115.0D : 58.0D;
                    advanceExit = air ? 88.0D : 44.0D;
                    retreatEnter = air ? 0.0D : 18.0D;
                    retreatExit = air ? 0.0D : 28.0D;
                }
            }
            case CAR -> {
                advanceEnter = hasLos ? 36.0D : 24.0D;
                advanceExit = hasLos ? 24.0D : 18.0D;
                retreatEnter = lowHp ? 22.0D : 10.0D;
                retreatExit = lowHp ? 32.0D : 16.0D;
            }
            default -> {
                this.combatMoveState = 0;
                VehicleCrewCoordinator.setVehicleStatus(vehicle, "COMBAT");
                GroundVehicleNavigator.stop(vehicle);
                return;
            }
        }

        VehicleCrewCoordinator.setVehicleStatus(vehicle, reloadCover ? "RELOAD" : "COMBAT");

        // Wide hysteresis prevents forward/back oscillation around standoff distance
        if (reloadCover && distSq < retreatEnter * retreatEnter) {
            this.combatMoveState = -1;
        } else if (this.combatMoveState == 1) {
            if (distSq <= advanceExit * advanceExit) {
                this.combatMoveState = 0;
            }
        } else if (this.combatMoveState == -1) {
            if (distSq >= retreatExit * retreatExit) {
                this.combatMoveState = 0;
            }
        } else {
            if (distSq > advanceEnter * advanceEnter) {
                this.combatMoveState = 1;
            } else if (retreatEnter > 0.0D && distSq < retreatEnter * retreatEnter) {
                this.combatMoveState = -1;
            }
        }

        if (this.combatMoveState == 1) {
            if (prepareVlsMove(vehicle)) {
                this.navigator.driveToward(vehicle, this.unit, target.position());
            }
        } else if (this.combatMoveState == -1) {
            if (prepareVlsMove(vehicle)) {
                Vec3 reverseThreat = (role == HullClassifier.Role.TANK || reloadCover)
                        ? angledPoint(vehicle, target.position(), 26.0D)
                        : target.position();
                this.navigator.reverseAwayFrom(vehicle, reverseThreat);
            }
        } else {
            GroundVehicleNavigator.stop(vehicle);
            if (!UltimaRatioCompat.isVlsSam(vehicle)) {
                this.navigator.faceBearing(vehicle, role == HullClassifier.Role.TANK
                        ? angledPoint(vehicle, target.position(), 28.0D) : target.position());
            }
        }
    }

    // Returns true if vehicle is free to drive; if deployed VLS (Mamba/VL MICA), initiates pack-up first.
    private boolean prepareVlsMove(VehicleEntity vehicle) {
        if (UltimaRatioCompat.isVlsSam(vehicle) && UltimaRatioCompat.isVlsDrivingBlocked(vehicle)) {
            GroundVehicleNavigator.stop(vehicle);
            UltimaRatioCompat.requestVlsPackUp(vehicle);
            return false;
        }
        return true;
    }

    private void tickRadarTruckRole(VehicleEntity vehicle) {
        UnitCrewAdapter.setInCombat(this.unit, false);
        setDriverTurretTarget(vehicle, "");
        boolean holdPos = this.unit instanceof PmcUnitEntity pmc && pmc.getOrder() == OrderType.HOLD_POSITION;
        LivingEntity closeThreat = holdPos ? null : findCloseThreat(vehicle, 32.0D);
        if (closeThreat != null) {
            VehicleCrewCoordinator.setVehicleStatus(vehicle, "SCOOT");
            UltimaRatioCompat.tickRadarVehicleAi(vehicle, this.unit, true);
            Vec3 away = vehicle.position().subtract(closeThreat.position());
            Vec3 dir = away.horizontalDistanceSqr() > 1.0E-4D
                    ? new Vec3(away.x, 0.0D, away.z).normalize()
                    : new Vec3(1.0D, 0.0D, 0.0D);
            this.navigator.driveToward(vehicle, this.unit, vehicle.position().add(dir.scale(36.0D)));
            return;
        }
        this.idleTicks++;
        if (checkAndStartNeedsBreak(vehicle)) {
            return;
        }
        if (tickDepotParking(vehicle) || tickFieldParking(vehicle)) {
            UltimaRatioCompat.tickRadarVehicleAi(vehicle, this.unit, true);
            return;
        }
        if (holdPos) {
            GroundVehicleNavigator.stop(vehicle);
            UltimaRatioCompat.tickRadarVehicleAi(vehicle, this.unit, false);
            VehicleCrewCoordinator.setVehicleStatus(vehicle, "RADAR");
            return;
        }
        boolean movingBefore = vehicle.getDeltaMovement().horizontalDistanceSqr() > 0.01D;
        tickIdleDuty(vehicle);
        boolean movingNow = movingBefore || vehicle.forwardInputDown() || vehicle.backInputDown();
        UltimaRatioCompat.tickRadarVehicleAi(vehicle, this.unit, movingNow);
        if (!movingNow || UltimaRatioCompat.isRadarDeployed(vehicle)) {
            VehicleCrewCoordinator.setVehicleStatus(vehicle, "RADAR");
        }
    }

    private static Vec3 angledPoint(VehicleEntity vehicle, Vec3 targetPos, double angleDeg) {
        Vec3 toTarget = targetPos.subtract(vehicle.position());
        double rad = Math.toRadians(angleDeg);
        double cos = Math.cos(rad);
        double sin = Math.sin(rad);
        double rx = toTarget.x * cos - toTarget.z * sin;
        double rz = toTarget.x * sin + toTarget.z * cos;
        return vehicle.position().add(rx, 0.0D, rz);
    }

    private void operateDriverWeapons(VehicleEntity vehicle, Entity target) {
        Entity aimTarget = target.getVehicle() != null ? target.getVehicle() : target;
        setDriverTurretTarget(vehicle, aimTarget.getStringUUID());
        if (vehicle.level() instanceof ServerLevel sl
                && (HullClassifier.roleOf(vehicle) == HullClassifier.Role.SPAA
                || HullClassifier.isAirDefense(vehicle))
                && RadarDatalink.isAirRadarContact(aimTarget)) {
            RadarDatalink.recordLockedTarget(sl, UnitCrewAdapter.getOwnerUuid(this.unit), aimTarget);
        }

        if (!VehicleWeapons.controlsVehicleWeapon(this.unit)) return;

        int slotRole = VehicleWeapons.selectWeaponForEntity(vehicle, 0, target, this.unit);
        if (slotRole == VehicleWeapons.UNCLASSIFIED) return;

        // DragonRise M3A3 Bradley / ZBL-08 block ATGM launch while moving.
        if (DragonRiseCompat.isStopToShootAtgmIfv(vehicle)
                && slotRole == VehicleWeapons.WEAPON_SPECIAL
                && vehicle.getDeltaMovement().horizontalDistanceSqr() > 0.008D) {
            GroundVehicleNavigator.stop(vehicle);
            return;
        }

        double coneDeg = slotRole == VehicleWeapons.WEAPON_SPECIAL ? 12.0D : 8.0D;
        VehicleWeapons.tryAiFireAtEntity(vehicle, this.unit, target, coneDeg);
    }

    private void tickArtilleryRole(VehicleEntity vehicle) {
        // Artillery vehicles never target autonomously; keep mob target and SBW direct-aim UUIDs cleared.
        if (this.unit.getTarget() != null) {
            this.unit.setTarget(null);
        }
        setDriverTurretTarget(vehicle, "");
        vehicle.getEntityData().set(VehicleEntity.AI_PASSENGER_WEAPON_TARGET_UUID, "");

        boolean holdPos = this.unit instanceof PmcUnitEntity pmc && pmc.getOrder() == OrderType.HOLD_POSITION;
        boolean owned = UnitCrewAdapter.isOwned(this.unit);
        Vec3 missionPos = MortarSupport.getActiveFireMission(this.unit);

        // 1. Emergency shoot-and-scoot ONLY if genuinely threatened right on top of the battery:
        //    - While executing an active Radio Fire Mission, NEVER run away from random mobs 30m away!
        //      Only scoot if actually taking damage recently AND an enemy is within 14m.
        //    - When idle (no fire mission), enemy AI artillery scoots within 28m; owned artillery only within 16m if damaged.
        boolean allowEmergencyScoot = !holdPos
                && (!owned || (missionPos == null && VehicleCrewCoordinator.wasDamagedRecently(vehicle, 60L)));
        LivingEntity closeThreat = allowEmergencyScoot
                ? findCloseThreat(vehicle, missionPos != null ? 14.0D : (owned ? 16.0D : 28.0D))
                : null;
        if (closeThreat != null) {
            this.artyScootTicks = 0;
            this.artyScootDest = null;
            if (vehicle instanceof SodayoPickUpRocketEntity sodayo && !sodayo.getLockTurret()) {
                sodayo.setLockTurret(true);
            }
            UnitCrewAdapter.setInCombat(this.unit, true);
            VehicleCrewCoordinator.setVehicleStatus(vehicle, "SCOOT");
            Vec3 away = vehicle.position().subtract(closeThreat.position());
            Vec3 dir = away.horizontalDistanceSqr() > 1.0E-4D
                    ? new Vec3(away.x, 0.0D, away.z).normalize()
                    : new Vec3(1.0D, 0.0D, 0.0D);
            Vec3 retreatPos = vehicle.position().add(dir.scale(36.0D));
            this.navigator.driveToward(vehicle, this.unit, retreatPos);
            return;
        }

        // 2. Radio-command-only indirect fire: never fire without an active Fire Mission
        if (missionPos != null) {
            this.lastArtyMissionPos = missionPos;
            this.hadArtyMission = true;
        }
        // Only hostile (non-owned) AI artillery auto-scoots after firing; player-owned PMC/BHQ artillery
        // stays firmly planted in firing position so it completes full 12-rocket salvos without wandering!
        if (holdPos || owned) {
            this.artyScootTicks = 0;
            this.artyScootDest = null;
        } else if (this.artyScootTicks <= 0
                && !VehicleWeapons.isFixedVerticalLauncher(vehicle)
                && missionPos == null && this.hadArtyMission && this.artyShotsSinceScoot >= 2) {
            this.artyScootDest = pickArtyScootDest(vehicle, this.lastArtyMissionPos);
            this.artyShotsSinceScoot = 0;
            this.artyScootTicks = 120;
            this.hadArtyMission = false;
        }

        // Counter-battery shoot-and-scoot relocation
        if (this.artyScootTicks > 0 && this.artyScootDest != null) {
            if (UltimaRatioCompat.isCaesarDrivingBlocked(vehicle)) {
                UltimaRatioCompat.requestCaesarPackUp(vehicle);
            }
            if (vehicle instanceof SodayoPickUpRocketEntity sodayo && !sodayo.getLockTurret()) {
                sodayo.setLockTurret(true);
            }
            UnitCrewAdapter.setInCombat(this.unit, true);
            VehicleCrewCoordinator.setVehicleStatus(vehicle, "SCOOT");
            double dx = vehicle.getX() - this.artyScootDest.x;
            double dz = vehicle.getZ() - this.artyScootDest.z;
            if (dx * dx + dz * dz <= 6.5D * 6.5D) {
                this.artyScootTicks = 0;
                this.artyScootDest = null;
                GroundVehicleNavigator.stop(vehicle);
            } else {
                this.artyScootTicks--;
                if (this.artyScootTicks <= 0) {
                    this.artyScootDest = null;
                    GroundVehicleNavigator.stop(vehicle);
                } else {
                    this.navigator.driveToward(vehicle, this.unit, this.artyScootDest);
                }
                return;
            }
        }

        if (missionPos == null) {
            this.hadArtyMission = false;
            this.m270CabPivotActive = false;
            if (vehicle instanceof SodayoPickUpRocketEntity sodayo && !sodayo.getLockTurret()) {
                sodayo.setLockTurret(true);
            }
            UnitCrewAdapter.setInCombat(this.unit, false);
            this.artyMoveState = 0;
            this.idleTicks++;
            if (checkAndStartNeedsBreak(vehicle)) {
                return;
            }
            if (tickDepotParking(vehicle) || tickFieldParking(vehicle)) {
                return;
            }
            tickIdleDuty(vehicle);
            VehicleWeapons.tickSodayoIdleReload(vehicle, this.unit);
            return;
        }
        this.idleTicks = 0;
        this.combatMoveState = 0;
        resetDepotProgress();

        UnitCrewAdapter.setInCombat(this.unit, true);
        VehicleCrewCoordinator.setVehicleStatus(vehicle, "ARTY");
        double minArtyRange = VehicleWeapons.computeArtilleryMinRange(vehicle);
        double maxArtyRange = VehicleWeapons.computeArtilleryMaxRange(vehicle);
        boolean ceaseFire = this.unit instanceof PmcUnitEntity pmc && pmc.getOrder() == OrderType.CEASE_FIRE;
        double distSq = vehicle.distanceToSqr(missionPos);
        double maxEnter = Math.max(minArtyRange + 4.0D, maxArtyRange - 5.0D);
        double maxExit = Math.max(minArtyRange + 4.0D, maxArtyRange - 16.0D);
        double minExit = Math.min(maxExit, minArtyRange + 12.0D);
        if (holdPos) {
            this.artyMoveState = 0;
        } else if (this.artyMoveState == 1) {
            if (distSq <= maxExit * maxExit) this.artyMoveState = 0;
        } else if (this.artyMoveState == -1) {
            if (distSq >= minExit * minExit) this.artyMoveState = 0;
        } else {
            if (distSq > maxEnter * maxEnter) {
                this.artyMoveState = 1;
            } else if (distSq < minArtyRange * minArtyRange) {
                this.artyMoveState = -1;
            }
        }
        if (this.artyMoveState == 1) {
            this.m270CabPivotActive = false;
            this.navigator.driveToward(vehicle, this.unit, missionPos);
            return;
        } else if (this.artyMoveState == -1 || (holdPos && distSq < minArtyRange * minArtyRange)) {
            this.m270CabPivotActive = false;
            // Hard minimum artillery deadzone: never shoot direct/close-range like a tank
            if (!holdPos) {
                Vec3 away = vehicle.position().subtract(missionPos);
                Vec3 dir = away.horizontalDistanceSqr() > 1.0E-4D
                        ? new Vec3(away.x, 0.0D, away.z).normalize()
                        : new Vec3(1.0D, 0.0D, 0.0D);
                this.navigator.driveToward(vehicle, this.unit, vehicle.position().add(dir.scale(28.0D)));
            } else {
                GroundVehicleNavigator.stop(vehicle);
            }
            return;
        } else if (holdPos && distSq > maxArtyRange * maxArtyRange) {
            this.m270CabPivotActive = false;
            GroundVehicleNavigator.stop(vehicle);
            return;
        } else {
            if (VehicleWeapons.needsHullFacingForArtillery(vehicle, missionPos)) {
                this.navigator.faceBearing(vehicle, missionPos);
                return;
            }
            // Single-seat M270 cab-clearance phase: commit to neutral-pivoting the tracked hull sideways
            // ONLY when the ballistic solution sits below the 30-deg cab roof AND within +-54 deg of the nose.
            // Never fights GroundVehicleNavigator.stop() or turret slew on alternating ticks.
            if (DragonRiseCompat.isM270(vehicle)) {
                Vec3 toT = missionPos.subtract(vehicle.position());
                double relYawAbs = toT.horizontalDistanceSqr() > 1.0D
                        ? Math.abs(Mth.wrapDegrees(Math.toDegrees(Math.atan2(-toT.x, toT.z)) - vehicle.getYRot()))
                        : 90.0D;
                double launchElev = VehicleWeapons.estimateArtilleryLaunchElevDeg(vehicle, this.unit, missionPos);
                this.m270CabPivotActive = updateM270CabPivotState(this.m270CabPivotActive, relYawAbs, launchElev);
                if (this.m270CabPivotActive) {
                    this.navigator.faceBearing(vehicle, angledPoint(vehicle, missionPos, 78.0D));
                    return;
                }
            } else {
                this.m270CabPivotActive = false;
            }
            GroundVehicleNavigator.stop(vehicle);
            if (UltimaRatioCompat.isCaesar(vehicle) && vehicle.getDeltaMovement().horizontalDistanceSqr() < 0.01D) {
                UltimaRatioCompat.ensureCaesarStabilized(vehicle);
            }
        }

        if (ceaseFire) {
            return;
        }

        if (VehicleWeapons.aimAndFireArtilleryMission(vehicle, this.unit, missionPos)) {
            this.artyShotsSinceScoot++;
            if (!holdPos && !owned && !VehicleWeapons.isFixedVerticalLauncher(vehicle)
                    && this.artyShotsSinceScoot >= 4) {
                this.artyScootDest = pickArtyScootDest(vehicle, missionPos);
                this.artyShotsSinceScoot = 0;
                this.artyScootTicks = 120;
            }
        }
    }

    private Vec3 pickArtyScootDest(VehicleEntity vehicle, @Nullable Vec3 targetPos) {
        int step = this.artyScootCount++;
        double scootDist = 28.0D + (Math.abs(vehicle.getId() * 13 + step * 7) % 13);
        double baseAng;
        if (targetPos != null) {
            double dx = targetPos.x - vehicle.getX();
            double dz = targetPos.z - vehicle.getZ();
            baseAng = (dx * dx + dz * dz > 1.0D)
                    ? Math.atan2(dz, dx)
                    : Math.toRadians(vehicle.getYRot());
        } else {
            baseAng = Math.toRadians(vehicle.getYRot());
        }
        double side = ((vehicle.getId() + step) & 1) == 0 ? 1.0D : -1.0D;
        double[] candidateAngles = {
                baseAng + side * Math.toRadians(95.0D),
                baseAng - side * Math.toRadians(95.0D),
                baseAng + Math.PI
        };
        var level = vehicle.level();
        int hintY = vehicle.getBlockY();
        BlockPos.MutableBlockPos m = new BlockPos.MutableBlockPos();
        for (double ang : candidateAngles) {
            double cx = vehicle.getX() + Math.cos(ang) * scootDist;
            double cz = vehicle.getZ() + Math.sin(ang) * scootDist;
            int bx = Mth.floor(cx);
            int bz = Mth.floor(cz);
            if (!level.hasChunk(bx >> 4, bz >> 4)) continue;
            if (level.getFluidState(m.set(bx, hintY, bz)).isEmpty()
                    && level.getFluidState(m.set(bx, hintY - 1, bz)).isEmpty()) {
                return new Vec3(cx, vehicle.getY(), cz);
            }
        }
        double fallback = candidateAngles[0];
        return new Vec3(
                vehicle.getX() + Math.cos(fallback) * scootDist,
                vehicle.getY(),
                vehicle.getZ() + Math.sin(fallback) * scootDist);
    }

    @Nullable
    private LivingEntity findCloseThreat(VehicleEntity vehicle, double range) {
        double rangeSq = range * range;
        if (this.closeThreatCooldown > 0) {
            this.closeThreatCooldown--;
            if (UnitCrewAdapter.isValidTarget(this.unit, this.cachedCloseThreat)
                    && vehicle.distanceToSqr(this.cachedCloseThreat) < rangeSq) {
                return this.cachedCloseThreat;
            }
            return null;
        }
        this.closeThreatCooldown = 10;
        AABB box = vehicle.getBoundingBox().inflate(range, 16.0D, range);
        LivingEntity best = null;
        double bestDistSq = rangeSq;
        for (LivingEntity cand : vehicle.level().getEntitiesOfClass(
                LivingEntity.class, box, e -> UnitCrewAdapter.isValidTarget(this.unit, e))) {
            double dSq = vehicle.distanceToSqr(cand);
            if (dSq < bestDistSq) {
                bestDistSq = dSq;
                best = cand;
            }
        }
        this.cachedCloseThreat = best;
        return best;
    }

    private void dismountAssaultPassengers(VehicleEntity vehicle) {
        List<Entity> passengers = new ArrayList<>(vehicle.getPassengers());
        for (Entity p : passengers) {
            if (p == this.unit || !(p instanceof Mob mob)) continue;
            int seat = vehicle.getSeatIndex(mob);
            if (seat <= 0 || VehicleWeapons.controlsVehicleWeapon(mob)) continue;
            WeaponClass wc = UnitCrewAdapter.getWeaponClass(mob);
            if (wc == WeaponClass.SMG || wc == WeaponClass.SHOTGUN || wc == WeaponClass.HEAVY) {
                BoardVehicleGoal.clearVehicle(mob);
                BoardVehicleGoal.rememberParkedVehicle(mob, vehicle);
                mob.stopRiding();
                this.dismountedAssaulters.add(mob.getUUID());
            }
        }
    }

    private void recallDismountedPassengers(VehicleEntity vehicle) {
        if (!(this.unit.level() instanceof ServerLevel level)) {
            this.dismountedForFight = false;
            return;
        }
        Iterator<UUID> it = this.dismountedAssaulters.iterator();
        while (it.hasNext()) {
            UUID id = it.next();
            Entity e = level.getEntity(id);
            if (e instanceof Mob mob && mob.isAlive() && mob.getVehicle() == null) {
                BoardVehicleGoal.assignVehicle(mob, vehicle, -1);
            }
            it.remove();
        }
        this.dismountedForFight = false;
    }

    @Nullable
    private Entity resolveAirTarget(VehicleEntity vehicle) {
        Entity des = com.poseidon.sem_classsystem.compat.sbw.VehicleCrewCoordinator.resolveDesignatedTargetEntity(vehicle, this.unit);
        if (des != null && VehicleWeapons.isValidAirDefenseTarget(this.unit, des)) {
            this.cachedAirTarget = des;
            return des;
        }
        if (this.scanCooldown > 0) {
            this.scanCooldown--;
            return VehicleWeapons.isValidAirDefenseTarget(this.unit, this.cachedAirTarget)
                    ? this.cachedAirTarget : null;
        }
        this.scanCooldown = 10;
        this.cachedAirTarget = VehicleWeapons.resolveAirDefenseTarget(
                vehicle, this.unit, VehicleWeapons.computeAaEngageRange(vehicle), this.cachedAirTarget);
        return this.cachedAirTarget;
    }

    @Nullable
    private Entity resolveTarget(VehicleEntity vehicle) {
        LivingEntity living = com.poseidon.sem_classsystem.compat.sbw.VehicleCrewCoordinator.resolvePrimaryTarget(
                vehicle, this.unit, ClassSystemConfig.sbwAtEngageRange(), false);
        if (living != null) return living;
        return com.poseidon.sem_classsystem.compat.sbw.VehicleCrewCoordinator.resolveDesignatedTargetEntity(
                vehicle, this.unit);
    }

    private boolean tickDepotParking(VehicleEntity vehicle) {
        if (!(this.unit.level() instanceof ServerLevel sl)) return false;

        BlockPos depotPos = BoardVehicleGoal.getParkDepot(this.unit);
        BlockPos queuePos = BoardVehicleGoal.getDepotQueuePos(this.unit);
        boolean onDuty = this.unit instanceof PmcUnitEntity pmc && UnitChunkDutyGoal.dutyOf(pmc) != 0;
        // Never trap a vehicle at a depot if the player actively ordered Move / Follow!
        if (this.unit instanceof PmcUnitEntity pmc && (depotPos != null || queuePos != null)) {
            OrderType curOrd = pmc.getOrder();
            boolean explicitMove = curOrd == OrderType.MOVE_TO_POSITION
                    || curOrd == OrderType.FOLLOW_COMMANDER
                    || curOrd == OrderType.FORM_WEDGE
                    || curOrd == OrderType.FORM_COLUMN;
            if (explicitMove) {
                BoardVehicleGoal.clearParkDepot(this.unit);
                BoardVehicleGoal.markRtbCooldown(this.unit, sl.getGameTime() + 20L * 45L);
                resetDepotProgress();
                return false;
            }
        }
        if (depotPos == null && queuePos == null
                && !com.poseidon.sem_classsystem.compat.sbw.air.HeliTransportSupport.hasPlayerPassenger(vehicle)
                && ((onDuty && this.idleTicks % 40 == 20)
                || (this.idleTicks >= 120 && this.idleTicks % 60 == 0))) {
            BoardVehicleGoal.tryQueueAutoRtb(sl, this.unit, vehicle, 0.65F, 0.25F);
            depotPos = BoardVehicleGoal.getParkDepot(this.unit);
            queuePos = BoardVehicleGoal.getDepotQueuePos(this.unit);
        }
        if (depotPos == null && queuePos != null) {
            if (!ClassSystemConfig.sbwDepotParkQueueWhenBusy()) {
                BoardVehicleGoal.clearDepotQueuePos(this.unit);
                return false;
            }
            if (sl.isLoaded(queuePos) && !sl.getBlockState(queuePos).is(SemcsRegistries.VEHICLE_DEPOT.get())) {
                BoardVehicleGoal.clearParkDepot(this.unit);
                return false;
            }
            if (vehicle.tickCount % 10 == 0) {
                BlockPos freePad = com.poseidon.sem_classsystem.world.DepotSavedData.get(sl).findNearestFreeFor(
                        sl, queuePos, 48.0D, UnitCrewAdapter.getOwnerUuid(this.unit),
                        pad -> BoardVehicleGoal.isPadFreeFor(sl, pad, vehicle), false);
                if (freePad != null) {
                    if (BoardVehicleGoal.isDepotRtb(this.unit)) {
                        BoardVehicleGoal.setDepotRtb(this.unit, freePad);
                    } else {
                        BoardVehicleGoal.setParkDepot(this.unit, freePad);
                    }
                    depotPos = freePad;
                }
            }
            if (depotPos == null) {
                VehicleCrewCoordinator.setVehicleStatus(vehicle,
                        BoardVehicleGoal.isDepotRtb(this.unit) ? "RTB" : "DEPOT");
                Vec3 stage = BoardVehicleGoal.depotStagingPoint(queuePos, vehicle, 12.0D);
                double dx = vehicle.getX() - stage.x;
                double dz = vehicle.getZ() - stage.z;
                if (dx * dx + dz * dz > 5.0D * 5.0D) {
                    if (prepareVlsMove(vehicle)) {
                        this.navigator.driveToward(vehicle, this.unit, stage);
                    }
                } else {
                    GroundVehicleNavigator.stop(vehicle);
                }
                return true;
            }
        }
        if (depotPos == null) return false;

        if (sl.isLoaded(depotPos) && !sl.getBlockState(depotPos).is(SemcsRegistries.VEHICLE_DEPOT.get())) {
            BoardVehicleGoal.clearParkDepot(this.unit);
            resetDepotProgress();
            return false;
        }

        Vec3 padCenter = Vec3.atBottomCenterOf(depotPos);
        double pdx = vehicle.getX() - padCenter.x;
        double pdz = vehicle.getZ() - padCenter.z;
        double horizDistSq = pdx * pdx + pdz * pdz;
        double parkR = Math.max(4.6D, GroundVehicleNodeEvaluator.computeHullHalfWidth(vehicle) + 2.6D);
        boolean closeEnough = horizDistSq <= parkR * parkR;
        if (!closeEnough && horizDistSq <= (parkR + 2.4D) * (parkR + 2.4D)
                && vehicle.getDeltaMovement().horizontalDistanceSqr() < 0.012D) {
            this.parkCloseStallTicks++;
            if (this.parkCloseStallTicks >= 20) {
                closeEnough = true;
            }
        } else {
            this.parkCloseStallTicks = 0;
        }
        if (!closeEnough) {
            this.parkDwellTicks = 0;
            this.depotTotalTicks = 0;
            VehicleCrewCoordinator.setVehicleStatus(vehicle,
                    BoardVehicleGoal.isDepotRtb(this.unit) ? "RTB" : "DEPOT");
            if (prepareVlsMove(vehicle)) {
                this.navigator.driveToPark(vehicle, this.unit, padCenter);
            }
            return true;
        }

        // Centered on the depot pad: stop dead, damp momentum, allow resupply/repair, then dismount (on explicit Park) or resume Duty (on RTB)
        VehicleCrewCoordinator.setVehicleStatus(vehicle, "DEPOT");
        GroundVehicleNavigator.stop(vehicle);
        Vec3 curVel = vehicle.getDeltaMovement();
        if (curVel.horizontalDistanceSqr() > 0.001D) {
            vehicle.setDeltaMovement(curVel.x * 0.35D, curVel.y, curVel.z * 0.35D);
        }
        float hp = vehicle.getHealth();
        int energy = vehicle.hasEnergyStorage() ? vehicle.getEnergy() : 0;
        boolean isSodayo = HullClassifier.isSodayoRocket(vehicle);
        VehicleWeapons.ArtilleryLoadStatus sodayoLoad = isSodayo
                ? VehicleWeapons.inspectArtilleryLoadStatus(vehicle, this.unit) : null;
        int ammo = isSodayo ? sodayoLoad.loadedRounds() : VehicleWeapons.countArtilleryAmmo(vehicle);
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
        boolean fullHp = hp >= vehicle.getMaxHealth() - 0.5F;
        boolean fullPower = !vehicle.hasEnergyStorage() || energy >= vehicle.getMaxEnergy() - 100;
        boolean needAmmo = isSodayo
                ? (sodayoLoad.loadedRounds() < sodayoLoad.magCapacity())
                : VehicleWeapons.isVehicleLowAmmo(vehicle);
        int idleFinishTicks = wasRtb ? 90 : 25;
        if (this.depotTotalTicks >= (wasRtb ? 360 : 200)
                || this.parkDwellTicks >= idleFinishTicks
                || (this.parkDwellTicks >= 15 && fullHp && fullPower && !needAmmo)) {
            if (wasRtb) {
                BoardVehicleGoal.markRtbCooldown(this.unit, sl.getGameTime() + 20L * 45L);
                BoardVehicleGoal.clearParkDepot(this.unit);
                resetDepotProgress();
                if (onDuty) {
                    return false;
                }
                if (this.unit instanceof PmcUnitEntity pmc && pmc.getOrder() != OrderType.CEASE_FIRE) {
                    pmc.setOrder(OrderType.HOLD_POSITION);
                }
                VehicleCrewCoordinator.setVehicleStatus(vehicle, "PARKED");
                return true;
            }
            // Explicit "Park at Depot" order: stop dead and dismount the crew neatly beside their parked vehicle!
            // (Keep driver seated if a human player is still riding aboard, e.g. Chauffeur RTB.)
            if (com.poseidon.sem_classsystem.compat.sbw.air.HeliTransportSupport.hasPlayerPassenger(vehicle)) {
                BoardVehicleGoal.clearParkDepot(this.unit);
                resetDepotProgress();
                if (this.unit instanceof PmcUnitEntity pmc && pmc.getOrder() != OrderType.CEASE_FIRE) {
                    pmc.setOrder(OrderType.HOLD_POSITION);
                }
                VehicleCrewCoordinator.setVehicleStatus(vehicle, "PARKED");
            } else {
                parkAndDismountCrew(vehicle);
            }
            return true;
        }
        return true;
    }

    private boolean tickFieldParking(VehicleEntity vehicle) {
        BlockPos fieldSpot = BoardVehicleGoal.getParkFieldSpot(this.unit);
        if (fieldSpot == null) return false;
        if (this.unit instanceof PmcUnitEntity pmc) {
            OrderType curOrd = pmc.getOrder();
            if (curOrd == OrderType.MOVE_TO_POSITION || curOrd == OrderType.FOLLOW_COMMANDER
                    || curOrd == OrderType.FORM_WEDGE || curOrd == OrderType.FORM_COLUMN) {
                BoardVehicleGoal.clearParkFieldSpot(this.unit);
                return false;
            }
        }

        VehicleCrewCoordinator.setVehicleStatus(vehicle, "DEPOT");
        Vec3 rawCenter = Vec3.atBottomCenterOf(fieldSpot);
        double rawDx = vehicle.getX() - rawCenter.x;
        double rawDz = vehicle.getZ() - rawCenter.z;
        Vec3 dest = (rawDx * rawDx + rawDz * rawDz <= 14.0D * 14.0D)
                ? rawCenter
                : applyConvoyOffset(vehicle, rawCenter);
        double dx = vehicle.getX() - dest.x;
        double dz = vehicle.getZ() - dest.z;
        double horizDistSq = dx * dx + dz * dz;
        double parkR = Math.max(4.8D, GroundVehicleNodeEvaluator.computeHullHalfWidth(vehicle) + 2.6D);
        boolean closeEnough = horizDistSq <= parkR * parkR;
        if (!closeEnough && horizDistSq <= (parkR + 2.8D) * (parkR + 2.8D)
                && vehicle.getDeltaMovement().horizontalDistanceSqr() < 0.012D) {
            this.parkCloseStallTicks++;
            if (this.parkCloseStallTicks >= 20) {
                closeEnough = true;
            }
        } else {
            this.parkCloseStallTicks = 0;
        }
        if (!closeEnough) {
            this.parkDwellTicks = 0;
            if (prepareVlsMove(vehicle)) {
                this.navigator.driveToPark(vehicle, this.unit, dest);
            }
            return true;
        }

        GroundVehicleNavigator.stop(vehicle);
        Vec3 curVel = vehicle.getDeltaMovement();
        if (curVel.horizontalDistanceSqr() > 0.001D) {
            vehicle.setDeltaMovement(curVel.x * 0.35D, curVel.y, curVel.z * 0.35D);
        }
        this.parkDwellTicks++;
        if (this.parkDwellTicks >= 15) {
            if (com.poseidon.sem_classsystem.compat.sbw.air.HeliTransportSupport.hasPlayerPassenger(vehicle)) {
                BoardVehicleGoal.clearParkFieldSpot(this.unit);
                resetDepotProgress();
                if (this.unit instanceof PmcUnitEntity pmc && pmc.getOrder() != OrderType.CEASE_FIRE) {
                    pmc.setOrder(OrderType.HOLD_POSITION);
                }
                VehicleCrewCoordinator.setVehicleStatus(vehicle, "PARKED");
            } else {
                parkAndDismountCrew(vehicle);
            }
        }
        return true;
    }

    private void parkAndDismountCrew(VehicleEntity vehicle) {
        BoardVehicleGoal.clearParkDepot(this.unit);
        BoardVehicleGoal.clearParkFieldSpot(this.unit);
        resetDepotProgress();
        GroundVehicleNavigator.stop(vehicle);
        VehicleCrewCoordinator.setVehicleStatus(vehicle, "PARKED");
        List<Entity> passengers = new ArrayList<>(vehicle.getPassengers());
        for (Entity p : passengers) {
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

    private static boolean isSameDutyDimension(PmcUnitEntity pmc, VehicleEntity vehicle) {
        String dutyDim = pmc.getPersistentData().getString("semcs_duty_dim");
        return dutyDim.isEmpty() || dutyDim.equals(vehicle.level().dimension().location().toString());
    }

    private void tickIdleDuty(VehicleEntity vehicle) {
        if (!(this.unit instanceof PmcUnitEntity pmc)) {
            VehicleCrewCoordinator.setVehicleStatus(vehicle, "HOLD");
            GroundVehicleNavigator.stop(vehicle);
            return;
        }
        int mode = UnitChunkDutyGoal.dutyOf(pmc);
        if (mode != 0 && isSameDutyDimension(pmc, vehicle)) {
            if (mode == UnitChunkDutyGoal.DUTY_ROUTE) {
                long[] route = UnitChunkDutyGoal.dutyRoute(pmc);
                if (route.length > 0) {
                    var tag = pmc.getPersistentData();
                    int idx = tag.contains("semcs_route_idx") ? tag.getInt("semcs_route_idx") : this.dutyRouteIdx;
                    if (idx < 0 || idx >= route.length) idx = 0;
                    BlockPos wp = BlockPos.of(route[idx]);
                    Vec3 dest = new Vec3(wp.getX() + 0.5D, wp.getY(), wp.getZ() + 0.5D);
                    double dx = vehicle.getX() - dest.x;
                    double dz = vehicle.getZ() - dest.z;
                    if (dx * dx + dz * dz <= 8.0D * 8.0D) {
                        idx = (idx + 1) % route.length;
                        wp = BlockPos.of(route[idx]);
                        dest = new Vec3(wp.getX() + 0.5D, wp.getY(), wp.getZ() + 0.5D);
                    }
                    this.dutyRouteIdx = idx;
                    tag.putInt("semcs_route_idx", idx);
                    VehicleCrewCoordinator.setVehicleStatus(vehicle, "PATROL");
                    if (prepareVlsMove(vehicle)) {
                        this.navigator.driveToward(vehicle, this.unit, dest);
                    }
                    return;
                }
            } else if (mode == UnitChunkDutyGoal.DUTY_GUARD || mode == UnitChunkDutyGoal.DUTY_PATROL) {
                long[] chunks = UnitChunkDutyGoal.dutyChunks(pmc);
                int cx = UnitChunkDutyGoal.dutyChunkX(pmc);
                int cz = UnitChunkDutyGoal.dutyChunkZ(pmc);
                if (chunks.length > 0) {
                    int cIdx = (int) ((vehicle.level().getGameTime() / 200L) % chunks.length);
                    net.minecraft.world.level.ChunkPos cp = new net.minecraft.world.level.ChunkPos(chunks[cIdx]);
                    cx = cp.x;
                    cz = cp.z;
                }
                double gx = cx * 16.0D + 8.0D;
                double gz = cz * 16.0D + 8.0D;
                if (mode == UnitChunkDutyGoal.DUTY_PATROL && chunks.length <= 1) {
                    int corner = (int) ((vehicle.level().getGameTime() / 160L) % 4L);
                    gx += (corner == 0 || corner == 3) ? -6.0D : 6.0D;
                    gz += (corner < 2) ? -6.0D : 6.0D;
                }
                double dx = vehicle.getX() - gx;
                double dz = vehicle.getZ() - gz;
                if (dx * dx + dz * dz > 10.0D * 10.0D) {
                    VehicleCrewCoordinator.setVehicleStatus(vehicle, "PATROL");
                    if (prepareVlsMove(vehicle)) {
                        this.navigator.driveToward(vehicle, this.unit, new Vec3(gx, vehicle.getY(), gz));
                    }
                    return;
                }
            }
        }
        // SEM commander orders while idle: MOVE_TO_POSITION & FOLLOW_COMMANDER (with convoy fan-out)
        OrderType order = pmc.getOrder();
        if (order == OrderType.MOVE_TO_POSITION) {
            Vec3 dest = pmc.getMoveToTarget();
            if (dest != null && dest.lengthSqr() > 1.0E-4D) {
                if (this.lastMoveOrderDest == null || this.lastMoveOrderDest.distanceToSqr(dest) > 2.25D) {
                    this.lastMoveOrderDest = dest;
                    this.moveOrderArrived = false;
                }
                Vec3 spaced = applyConvoyOffset(vehicle, dest);
                double dx = vehicle.getX() - spaced.x;
                double dz = vehicle.getZ() - spaced.z;
                if (shouldDriveToMoveDest(dx * dx + dz * dz, 6.5D, 14.0D, this.moveOrderArrived)) {
                    this.moveOrderArrived = false;
                    VehicleCrewCoordinator.setVehicleStatus(vehicle, "CONVOY");
                    if (prepareVlsMove(vehicle)) {
                        this.navigator.driveToward(vehicle, this.unit, spaced, this.cachedConvoySpeedScale);
                    }
                    return;
                }
                this.moveOrderArrived = true;
            }
        } else {
            this.lastMoveOrderDest = null;
            this.moveOrderArrived = false;
        }
        if (order == OrderType.FOLLOW_COMMANDER
                || order == OrderType.FORM_WEDGE
                || order == OrderType.FORM_COLUMN) {
            UUID ownerId = pmc.getOwnerUUID();
            Player owner = ownerId != null ? vehicle.level().getPlayerByUUID(ownerId) : null;
            if (owner != null && owner.isAlive() && owner.getVehicle() != vehicle) {
                double standoff = 16.0D + (Math.abs(vehicle.getId()) % 3) * 8.0D;
                if (vehicle.distanceToSqr(owner) > standoff * standoff) {
                    VehicleCrewCoordinator.setVehicleStatus(vehicle, "CONVOY");
                    if (prepareVlsMove(vehicle)) {
                        Vec3 spaced = applyConvoyOffset(vehicle, owner.position());
                        this.navigator.driveToward(vehicle, this.unit, spaced, this.cachedConvoySpeedScale);
                    }
                    return;
                }
            }
        }
        VehicleCrewCoordinator.setVehicleStatus(vehicle, "HOLD");
        GroundVehicleNavigator.stop(vehicle);
    }

    private Vec3 applyConvoyOffset(VehicleEntity self, Vec3 dest) {
        long now = self.level().getGameTime();
        if (this.cachedConvoyOffset != null && this.cachedConvoyDest != null
                && (now - this.convoyCacheTick) < 12L
                && this.cachedConvoyDest.distanceToSqr(dest) <= 4.0D) {
            return this.cachedConvoyOffset;
        }
        this.convoyCacheTick = now;
        this.cachedConvoyDest = dest;
        this.cachedConvoySpeedScale = 1.0D;

        double toX = dest.x - self.getX();
        double toZ = dest.z - self.getZ();
        double distSq = toX * toX + toZ * toZ;

        // Near destination: deterministic fan-out if destination spot is crowded
        if (distSq <= 24.0D * 24.0D) {
            AABB nearDest = new AABB(dest.x - 9.0D, dest.y - 4.0D, dest.z - 9.0D,
                    dest.x + 9.0D, dest.y + 4.0D, dest.z + 9.0D);
            boolean crowded = !self.level().getEntitiesOfClass(VehicleEntity.class, nearDest,
                    other -> other != self && other.isAlive() && !other.isWreck()
                            && HullClassifier.isDrivableGroundHull(other)).isEmpty();
            if (crowded) {
                double ang = (self.getId() * 2.399963229728653D) % (Math.PI * 2.0D);
                this.cachedConvoyOffset = dest.add(Math.cos(ang) * 9.0D, 0.0D, Math.sin(ang) * 9.0D);
                return this.cachedConvoyOffset;
            }
        }

        // In transit: smooth column/echelon offset + convoy speed-matching to slower allied armor behind us
        if (distSq <= 10.0D * 10.0D) {
            this.cachedConvoyOffset = dest;
            return dest;
        }
        double dist = Math.sqrt(distSq);
        double dirX = toX / dist;
        double dirZ = toZ / dist;
        HullClassifier.Role myRole = HullClassifier.roleOf(self);
        boolean isFastRole = myRole == HullClassifier.Role.CAR || myRole == HullClassifier.Role.IFV_APC;

        double scanRadius = isFastRole ? 42.0D : 16.0D;
        boolean nearOther = false;
        double maxLeadBehind = 0.0D;
        for (VehicleEntity other : self.level().getEntitiesOfClass(VehicleEntity.class,
                self.getBoundingBox().inflate(scanRadius, 8.0D, scanRadius),
                v -> v != self && v.isAlive() && !v.isWreck()
                        && HullClassifier.isDrivableGroundHull(v))) {
            double odSq = self.distanceToSqr(other);
            if (odSq <= 16.0D * 16.0D) {
                nearOther = true;
            }
            if (isFastRole && HullClassifier.roleOf(other) == HullClassifier.Role.TANK
                    && other.getFirstPassenger() instanceof Mob otherDrv
                    && UnitCrewAdapter.isAllied(this.unit, otherDrv)) {
                double behind = (self.getX() - other.getX()) * dirX + (self.getZ() - other.getZ()) * dirZ;
                if (behind > maxLeadBehind) {
                    maxLeadBehind = behind;
                }
            }
        }
        this.cachedConvoySpeedScale = computeConvoySpeedScale(isFastRole, maxLeadBehind);
        if (!nearOther) {
            this.cachedConvoyOffset = dest;
            return dest;
        }

        double perpX = -dirZ;
        double perpZ = dirX;
        int slot = Math.floorMod(self.getId(), 5);
        double lateral = switch (slot) {
            case 0 -> 0.0D;
            case 1 -> 7.5D;
            case 2 -> -7.5D;
            case 3 -> 10.5D;
            default -> -10.5D;
        };
        double back = switch (slot) {
            case 0 -> 0.0D;
            case 1, 2 -> 4.0D;
            default -> 8.0D;
        };
        this.cachedConvoyOffset = dest.add(perpX * lateral - dirX * back, 0.0D, perpZ * lateral - dirZ * back);
        return this.cachedConvoyOffset;
    }
}
