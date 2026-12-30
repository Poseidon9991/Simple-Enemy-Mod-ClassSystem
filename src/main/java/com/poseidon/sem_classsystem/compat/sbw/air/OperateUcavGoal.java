package com.poseidon.sem_classsystem.compat.sbw.air;

import com.atsuishio.superbwarfare.data.vehicle.subdata.SeatInfo;
import com.atsuishio.superbwarfare.entity.vehicle.base.VehicleEntity;
import com.poseidon.sem_classsystem.compat.sbw.FcpCompat;
import com.poseidon.sem_classsystem.compat.sbw.MortarSupport;
import com.poseidon.sem_classsystem.compat.sbw.UnitCrewAdapter;
import com.poseidon.sem_classsystem.compat.sbw.VehicleCrewCoordinator;
import com.poseidon.sem_classsystem.compat.sbw.VehicleWeapons;
import com.poseidon.sem_classsystem.compat.sbw.ground.BoardVehicleGoal;
import com.poseidon.sem_classsystem.config.ClassSystemConfig;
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
import net.minecraft.world.phys.Vec3;
import net.nekoyuni.SimpleEnemyMod.entity.ai.orders.OrderType;
import net.nekoyuni.SimpleEnemyMod.entity.unit.PmcUnitEntity;

import javax.annotation.Nullable;
import java.util.UUID;

// Ground-operator AI goal for unmanned UCAVs (Ultima Ratio MQ-9 Reaper / Vsr700Entity).
// Keeps the infantry operator safe on the ground while smoothly flying the UCAV via PlaneFlightController,
// orbiting ISR/strike zones, firing Hellfire missiles & CCIP GBU-12 bombs, and landing back on Runway pads.
public class OperateUcavGoal extends Goal {

    private final Mob unit;
    @Nullable
    private VehicleEntity activeUcav;

    private PlaneTerrainScanner.TakeoffPlan takeoffPlan = null;
    private PlaneTerrainScanner.ApproachPlan approachPlan = null;
    private BlockPos approachTargetPos = null;
    private boolean approachPlanLoaded = false;
    private boolean passedIaf = false;
    private Vec3 orbitCenter = null;
    private int fireCooldown = 0;
    private int decoyCooldown = 0;
    private int lockTicks = 0;
    private int parkDwellTicks = 0;
    private int depotTotalTicks = 0;
    private boolean rtbAlertSent = false;
    private int evadeTicks = 0;
    private float evadeBreakYaw = 0.0F;

    public OperateUcavGoal(Mob unit) {
        this.unit = unit;
    }

    @Override
    public boolean canUse() {
        if (this.unit.isPassenger()) return false;
        if (!UnitCrewAdapter.canFlyAirplanes(this.unit)) return false;
        if (!UcavSupport.hasClaim(this.unit)) return false;
        VehicleEntity ucav = UcavSupport.resolveClaimedUcav(this.unit);
        if (ucav == null) {
            // Only release claim if the UCAV was actually destroyed/wrecked — NEVER on transient chunk unload!
            if (this.activeUcav != null) {
                Entity.RemovalReason reason = this.activeUcav.getRemovalReason();
                if (this.activeUcav.isWreck() || (reason != null && reason.shouldDestroy())) {
                    UcavSupport.releaseClaim(this.unit);
                    this.activeUcav = null;
                }
            } else if (this.unit.level() instanceof ServerLevel sl) {
                UUID claimId = UcavSupport.getClaimUuid(this.unit);
                Entity raw = claimId != null ? sl.getEntity(claimId) : null;
                if (raw != null && (!(raw instanceof VehicleEntity rv) || !rv.isAlive() || rv.isWreck())) {
                    UcavSupport.releaseClaim(this.unit);
                }
            }
            return false;
        }
        if (UcavSupport.isOperatedByPlayer(ucav)) {
            return false;
        }
        return true;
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
        this.takeoffPlan = null;
        this.approachPlan = null;
        this.approachTargetPos = null;
        this.passedIaf = false;
        this.orbitCenter = null;
        this.fireCooldown = 0;
        this.lockTicks = 0;
        this.parkDwellTicks = 0;
        this.depotTotalTicks = 0;
        this.rtbAlertSent = false;
        this.evadeTicks = 0;
        VehicleEntity ucav = UcavSupport.resolveClaimedUcav(this.unit);
        if (ucav != null) {
            this.activeUcav = ucav;
            CompoundTag tag = UnitCrewAdapter.data(this.unit);
            if (UnitCrewAdapter.isOwned(this.unit) && ucav.onGround()
                    && !tag.getBoolean("semcs_plane_takeoff")
                    && !tag.contains("semcs_plane_land_pos")) {
                tag.putBoolean("semcs_plane_parked", true);
            } else if (VehicleWeapons.hasFuelForFlight(ucav, this.unit)) {
                FcpCompat.startEngineNow(ucav);
            }
        }
    }

    @Override
    public void stop() {
        if (this.activeUcav != null) {
            PlaneFlightController.release(this.activeUcav);
            VehicleCrewCoordinator.setVehicleStatus(this.activeUcav, "");
            this.activeUcav = null;
        }
        this.rtbAlertSent = false;
        UnitCrewAdapter.setInCombat(this.unit, false);
    }

    @Override
    public void tick() {
        VehicleEntity ucav = UcavSupport.resolveClaimedUcav(this.unit);
        if (ucav == null) return;
        this.activeUcav = ucav;
        if (this.fireCooldown > 0) this.fireCooldown--;
        if (this.decoyCooldown > 0) this.decoyCooldown--;

        CompoundTag tag = UnitCrewAdapter.data(this.unit);
        double cruiseAgl = Math.max(66.0D, ClassSystemConfig.sbwPlaneCruiseAgl() + 14.0D);

        // UCAV missile defense: pop flares in optimal window + sustained 90 deg break (no odd/even tick oscillation)
        if (!ucav.onGround()) {
            if ((ucav.tickCount & 1) == 0) {
                VehicleWeapons.IncomingMissileThreat threat = VehicleWeapons.findNearestIncomingMissile(ucav, this.unit);
                if (threat != null) {
                    if (threat.inFlareWindow() && this.decoyCooldown <= 0
                            && AircraftCountermeasures.deployFlareAndChaff(ucav, this.unit, false)) {
                        this.decoyCooldown = 24;
                    }
                    if (threat.inFlareWindow()) {
                        if (this.evadeTicks <= 0) {
                            float side = ((ucav.getId() & 1) == 0) ? 90.0F : -90.0F;
                            this.evadeBreakYaw = Mth.wrapDegrees(yawTowards(ucav.position(), threat.missilePos()) + side);
                        }
                        this.evadeTicks = 28;
                    }
                }
            }
            if (this.evadeTicks > 0) {
                this.evadeTicks--;
                VehicleCrewCoordinator.setVehicleStatus(ucav, "EVADING");
                double safeY = PlaneTerrainScanner.safeCruiseAltitude(ucav, ucav.getX(), ucav.getZ(), cruiseAgl);
                PlaneFlightController.submitOrder(ucav, PlaneFlightController.FlightMode.CRUISE,
                        new Vec3(ucav.getX(), Math.max(ucav.getY() + 12.0D, safeY), ucav.getZ()),
                        this.evadeBreakYaw, true, -14.0F, 1.32D, 54.0F, false, false);
                return;
            }
        } else {
            this.evadeTicks = 0;
        }

        // 1. Runway RTB / Parking
        BlockPos runwayPos = BoardVehicleGoal.getParkDepot(this.unit);
        if (runwayPos != null) {
            tickRunwayLanding(ucav, runwayPos, cruiseAgl);
            return;
        }
        BlockPos queuePos = BoardVehicleGoal.getDepotQueuePos(this.unit);
        if (queuePos != null && tickRunwayQueueOrbit(ucav, queuePos, cruiseAgl)) {
            return;
        }
        if (tag.contains("semcs_plane_land_pos")) {
            BlockPos landPos = BlockPos.of(tag.getLong("semcs_plane_land_pos"));
            tickControlledLanding(ucav, landPos, cruiseAgl);
            return;
        }

        OrderType order = (this.unit instanceof PmcUnitEntity pmc) ? pmc.getOrder() : OrderType.FREE_FIRE;
        boolean ceaseFire = order == OrderType.CEASE_FIRE;
        boolean holdPos = order == OrderType.HOLD_POSITION;
        boolean moveOrder = order == OrderType.MOVE_TO_POSITION;

        Vec3 missionPos = MortarSupport.snapMissionAutoYIfLoaded(this.unit);
        Entity lockedMissionEnt = missionPos != null ? MortarSupport.getMissionTargetEntity(this.unit) : null;
        Entity designatedVeh = (missionPos == null && !ceaseFire)
                ? VehicleCrewCoordinator.resolveDesignatedTargetEntity(ucav, this.unit) : null;
        LivingEntity target = (missionPos != null || designatedVeh != null || ceaseFire) ? null : resolveTarget(ucav);

        // 1B. Hard fuel gate on ground: owned PMC/BHQ UCAV cannot launch with 0 energy
        if ((ucav.onGround() || tag.getBoolean("semcs_plane_parked") || tag.getBoolean("semcs_plane_takeoff"))
                && !VehicleWeapons.hasFuelForFlight(ucav, this.unit)) {
            if (tag.getBoolean("semcs_plane_takeoff")) {
                tag.remove("semcs_plane_takeoff");
            }
            tag.putBoolean("semcs_plane_parked", true);
            VehicleCrewCoordinator.setVehicleStatus(ucav, "NO FUEL");
            PlaneFlightController.submitOrder(ucav, PlaneFlightController.FlightMode.PARKED,
                    ucav.position(), ucav.getYRot(), false, 0.0F, 0.0D, 0.0F, true, true);
            return;
        }

        // 2. Parked on ground until woken by explicit Launch, Radio strike, designated attack, or move order
        if (tag.getBoolean("semcs_plane_parked")) {
            boolean wakeForMove = moveOrder && this.unit instanceof PmcUnitEntity pmc
                    && pmc.getMoveToTarget() != null && pmc.getMoveToTarget().lengthSqr() > 1.0E-4D;
            if (!UnitCrewAdapter.isOwned(this.unit) || tag.getBoolean("semcs_plane_takeoff")
                    || missionPos != null || wakeForMove
                    || (designatedVeh != null && !ceaseFire)) {
                tag.putBoolean("semcs_plane_parked", false);
                tag.putBoolean("semcs_plane_takeoff", true);
                this.takeoffPlan = null;
            } else {
                this.rtbAlertSent = false;
                VehicleCrewCoordinator.setVehicleStatus(ucav, "PARKED");
                PlaneFlightController.submitOrder(ucav, PlaneFlightController.FlightMode.PARKED,
                        ucav.position(), ucav.getYRot(), false, 0.0F, 0.0D, 0.0F, true, true);
                return;
            }
        }

        // 3. Takeoff
        if (tag.getBoolean("semcs_plane_takeoff") || ucav.onGround()) {
            if (this.takeoffPlan == null) {
                this.takeoffPlan = PlaneTerrainScanner.planTakeoff(ucav);
            }
            double agl = PlaneTerrainScanner.aglAt(ucav);
            if (!ucav.onGround() && agl >= 40.0D) {
                tag.remove("semcs_plane_takeoff");
                this.takeoffPlan = null;
            } else {
                VehicleCrewCoordinator.setVehicleStatus(ucav, "TAKEOFF");
                PlaneFlightController.FlightMode mode = this.takeoffPlan.hasRunwayStrip()
                        ? PlaneFlightController.FlightMode.TAKEOFF_ROLL
                        : PlaneFlightController.FlightMode.TAKEOFF_STOL;
                PlaneFlightController.submitTakeoffOrder(ucav, mode,
                        new Vec3(ucav.getX(), ucav.getY() + 36.0D, ucav.getZ()),
                        this.takeoffPlan.headingYaw(), 0.90D, 10.0F, agl < 14.0D,
                        this.takeoffPlan.clearDistance());
                return;
            }
        }

        // 3A. Mid-combat Winchester / Bingo-fuel RTB check (airborne & owned, throttled every 20 ticks)
        if (UnitCrewAdapter.isOwned(this.unit) && ucav.tickCount % 20 == 0
                && ucav.level() instanceof ServerLevel sl) {
            boolean winchester = VehicleWeapons.isAircraftWinchester(ucav);
            boolean bingoFuel = ucav.hasEnergyStorage() && ucav.getMaxEnergy() > 0
                    && ucav.getEnergy() < (int) (ucav.getMaxEnergy() * 0.14D);
            if (winchester || bingoFuel) {
                BlockPos rtb = BoardVehicleGoal.tryQueueAutoRunwayRtb(sl, this.unit, ucav, 1.0F, 1.0F);
                if (rtb != null) {
                    VehicleCrewCoordinator.clearCombatState(ucav);
                    this.lockTicks = 0;
                    VehicleCrewCoordinator.setVehicleStatus(ucav, "RTB");
                    notifyRtbAlert(sl);
                    BlockPos assignedPad = BoardVehicleGoal.getParkDepot(this.unit);
                    if (assignedPad != null) {
                        tickRunwayLanding(ucav, assignedPad, cruiseAgl);
                    } else {
                        BlockPos assignedQueue = BoardVehicleGoal.getDepotQueuePos(this.unit);
                        if (assignedQueue != null) {
                            tickRunwayQueueOrbit(ucav, assignedQueue, cruiseAgl);
                        }
                    }
                    return;
                }
            }
        }

        // 3B. Explicit MOVE_TO_POSITION or HOLD_POSITION overrides autonomous combat (not explicit attack orders)
        if (missionPos == null && designatedVeh == null && moveOrder && this.unit instanceof PmcUnitEntity pmc) {
            Vec3 dest = pmc.getMoveToTarget();
            if (dest != null && dest.lengthSqr() > 1.0E-4D) {
                double distDest = Math.hypot(dest.x - ucav.getX(), dest.z - ucav.getZ());
                if (distDest > 110.0D) {
                    UnitCrewAdapter.setInCombat(this.unit, false);
                    VehicleCrewCoordinator.setVehicleStatus(ucav, "ISR");
                    double flyY = PlaneTerrainScanner.safeCruiseAltitude(ucav, dest.x, dest.z, cruiseAgl + (distDest > 240.0D ? 22.0D : 0.0D));
                    PlaneFlightController.submitOrder(ucav, PlaneFlightController.FlightMode.CRUISE,
                            new Vec3(dest.x, flyY, dest.z), yawTowards(ucav.position(), dest),
                            false, 0.0F, distDest > 240.0D ? 1.28D : 0.98D, 40.0F, false, false);
                    return;
                }
                if (target == null || target.position().distanceToSqr(dest) > 150.0D * 150.0D) {
                    UnitCrewAdapter.setInCombat(this.unit, false);
                    VehicleCrewCoordinator.setVehicleStatus(ucav, "ISR");
                    flyOrbit(ucav, dest, 100.0D, cruiseAgl, 0.76D);
                    return;
                }
            }
        }
        if (missionPos == null && designatedVeh == null && holdPos) {
            UnitCrewAdapter.setInCombat(this.unit, false);
            VehicleCrewCoordinator.setVehicleStatus(ucav, "ISR");
            if (this.orbitCenter == null) this.orbitCenter = ucav.position();
            flyOrbit(ucav, this.orbitCenter, 96.0D, cruiseAgl, 0.74D);
            return;
        }

        // 4. ISR / Strike Orbit (Hellfire standoff + GBU-12 CCIP fallback; respects Radio weapon mode)
        if (target != null || designatedVeh != null || missionPos != null) {
            this.orbitCenter = null;
            UnitCrewAdapter.setInCombat(this.unit, true);
            Entity rawAim = lockedMissionEnt != null ? lockedMissionEnt : (target != null ? target : designatedVeh);
            Entity aimEnt = rawAim != null && rawAim.getVehicle() != null ? rawAim.getVehicle() : rawAim;
            Vec3 tp = aimEnt != null ? aimEnt.getBoundingBox().getCenter() : missionPos;
            Vec3 tVel = aimEnt != null ? aimEnt.getDeltaMovement() : Vec3.ZERO;

            int airWpnMode = missionPos != null
                    ? MortarSupport.getMissionAirWeaponMode(this.unit)
                    : com.poseidon.sem_classsystem.item.ArtilleryRadioItem.AIR_AUTO;
            int hellfireSlot = airWpnMode == com.poseidon.sem_classsystem.item.ArtilleryRadioItem.AIR_BOMB
                    ? -1 : findSlot(ucav, false);
            int bombSlot = airWpnMode == com.poseidon.sem_classsystem.item.ArtilleryRadioItem.AIR_MISSILE
                    ? -1 : findSlot(ucav, true);

            if (hellfireSlot >= 0) {
                VehicleCrewCoordinator.setVehicleStatus(ucav, "STRIKE");
                // Smooth standoff ISR orbit at R = 118m while Hellfires lock & fire
                flyOrbit(ucav, tp, 118.0D, cruiseAgl, 0.78D);
                if (!ceaseFire && this.fireCooldown <= 0
                        && ucav.position().distanceToSqr(tp) <= 320.0D * 320.0D) {
                    if (VehicleWeapons.isAirStrikeDangerClose(ucav, this.unit, tp, 10.0D)) {
                        this.lockTicks = 0;
                    } else {
                        this.lockTicks++;
                        if (this.lockTicks >= 16) {
                            if (VehicleWeapons.tryAiFireUcavWeapon(ucav, this.unit, hellfireSlot, tp, tVel,
                                    aimEnt != null ? aimEnt.getUUID() : null)) {
                                this.lockTicks = 0;
                                this.fireCooldown = 70;
                                if (missionPos != null) {
                                    MortarSupport.consumeFireMissionRound(this.unit);
                                }
                            }
                        }
                    }
                }
                return;
            }
            if (bombSlot >= 0) {
                VehicleCrewCoordinator.setVehicleStatus(ucav, "STRIKE");
                // Level CCIP bomb pass directly over target for GBU-12
                Vec3 hp = ucav.position();
                double distH = Math.hypot(tp.x - hp.x, tp.z - hp.z);
                double passY = Math.max(tp.y + 58.0D,
                        PlaneTerrainScanner.safeCruiseAltitude(ucav, tp.x, tp.z, cruiseAgl));
                float yaw = distH > 20.0D ? yawTowards(hp, tp) : ucav.getYRot();
                PlaneFlightController.submitOrder(ucav, PlaneFlightController.FlightMode.CRUISE,
                        new Vec3(tp.x, passY, tp.z), yaw, false, 0.0F, 0.80D,
                        distH < 85.0D ? 12.0F : 36.0F, false, false);
                if (!ceaseFire && this.fireCooldown <= 0
                        && !VehicleWeapons.isAirStrikeDangerClose(ucav, this.unit, tp, 16.0D)
                        && VehicleWeapons.tryAiFireUcavWeapon(ucav, this.unit, bombSlot, tp, tVel, null)) {
                    this.fireCooldown = 45;
                    if (missionPos != null) {
                        MortarSupport.consumeFireMissionRound(this.unit);
                    }
                }
                return;
            }
            // Out of munitions: auto-RTB to Runway
            if (ucav.level() instanceof ServerLevel sl) {
                if (BoardVehicleGoal.tryQueueAutoRunwayRtb(sl, this.unit, ucav, 1.0F, 1.0F) != null) {
                    VehicleCrewCoordinator.clearCombatState(ucav);
                    VehicleCrewCoordinator.setVehicleStatus(ucav, "RTB");
                    notifyRtbAlert(sl);
                    return;
                }
            }
        }

        // 5. Out of combat: orbit over operator & check periodic Runway RTB
        UnitCrewAdapter.setInCombat(this.unit, false);
        this.lockTicks = 0;
        if (ucav.level() instanceof ServerLevel sl && ucav.tickCount % 80 == 0) {
            boolean empty = findSlot(ucav, false) < 0 && findSlot(ucav, true) < 0;
            if (BoardVehicleGoal.tryQueueAutoRunwayRtb(sl, this.unit, ucav, 0.65F, empty ? 1.0F : 0.20F) != null) {
                VehicleCrewCoordinator.setVehicleStatus(ucav, "RTB");
                return;
            }
        }
        VehicleCrewCoordinator.setVehicleStatus(ucav, "ISR");
        if (this.orbitCenter == null || this.orbitCenter.distanceToSqr(this.unit.position()) > 90.0D * 90.0D) {
            this.orbitCenter = this.unit.position();
        }
        flyOrbit(ucav, this.orbitCenter, 96.0D, cruiseAgl, 0.74D);
    }

    private void notifyRtbAlert(ServerLevel sl) {
        if (this.rtbAlertSent) return;
        this.rtbAlertSent = true;
        UUID ownerId = UnitCrewAdapter.getOwnerUuid(this.unit);
        ServerPlayer owner = ownerId != null ? sl.getServer().getPlayerList().getPlayer(ownerId) : null;
        if (owner != null) {
            owner.displayClientMessage(
                    Component.literal("[Aircraft] Winchester / Bingo fuel — RTB to Runway"),
                    true);
        }
    }

    private boolean tickRunwayQueueOrbit(VehicleEntity ucav, BlockPos queuePos, double cruiseAgl) {
        if (!(ucav.level() instanceof ServerLevel sl)) return false;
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
        if (ucav.tickCount % 15 == 0) {
            BlockPos freePad = DepotSavedData.get(sl).findNearestFreeForKind(
                    sl, queuePos, 128.0D, UnitCrewAdapter.getOwnerUuid(this.unit), DepotSavedData.KIND_RUNWAY,
                    pad -> BoardVehicleGoal.isPadFreeFor(sl, pad, ucav), false);
            if (freePad != null) {
                if (BoardVehicleGoal.isDepotRtb(this.unit)) {
                    BoardVehicleGoal.setDepotRtb(this.unit, freePad);
                } else {
                    BoardVehicleGoal.setParkDepot(this.unit, freePad);
                }
                tickRunwayLanding(ucav, freePad, cruiseAgl);
                return true;
            }
        }
        UnitCrewAdapter.setInCombat(this.unit, false);
        VehicleCrewCoordinator.setVehicleStatus(ucav, BoardVehicleGoal.isDepotRtb(this.unit) ? "RTB" : "LANDING");
        flyOrbit(ucav, Vec3.atCenterOf(queuePos), 85.0D, Math.max(42.0D, cruiseAgl * 0.80D), 0.72D);
        return true;
    }

    private void tickRunwayLanding(VehicleEntity ucav, BlockPos runwayPos, double cruiseAgl) {
        if (!(ucav.level() instanceof ServerLevel sl)) return;
        if (sl.isLoaded(runwayPos)
                && !sl.getBlockState(runwayPos).is(SemcsRegistries.AIRFIELD_RUNWAY.get())
                && !sl.getBlockState(runwayPos).is(SemcsRegistries.VEHICLE_DEPOT.get())) {
            BoardVehicleGoal.clearParkDepot(this.unit);
            return;
        }
        Vec3 pad = Vec3.atBottomCenterOf(runwayPos);
        double dSq = horizDistSq(ucav.position(), pad);
        if (isUcavGroundedAt(ucav, pad.y, 1.0D) && dSq <= 8.5D * 8.5D) {
            AircraftCountermeasures.refillCountermeasures(ucav);
            VehicleCrewCoordinator.setVehicleStatus(ucav, "PARKED");
            PlaneFlightController.submitOrder(ucav, PlaneFlightController.FlightMode.PARKED,
                    pad, ucav.getYRot(), false, 0.0F, 0.0D, 0.0F, true, true);
            this.depotTotalTicks++;
            this.parkDwellTicks++;
            boolean hasMunitions = findSlot(ucav, false) >= 0 || findSlot(ucav, true) >= 0;
            boolean fullHp = ucav.getHealth() >= ucav.getMaxHealth() - 0.5F;
            if (this.depotTotalTicks >= 320 || (this.parkDwellTicks >= 60 && fullHp && hasMunitions)) {
                BoardVehicleGoal.clearParkDepot(this.unit);
                this.parkDwellTicks = 0;
                this.depotTotalTicks = 0;
                this.rtbAlertSent = false;
                UnitCrewAdapter.data(this.unit).putBoolean("semcs_plane_parked", true);
            }
            return;
        }
        VehicleCrewCoordinator.setVehicleStatus(ucav, BoardVehicleGoal.isDepotRtb(this.unit) ? "RTB" : "LANDING");
        flyLanding(ucav, runwayPos, cruiseAgl);
    }

    private void tickControlledLanding(VehicleEntity ucav, BlockPos landPos, double cruiseAgl) {
        int surfY = PlaneTerrainScanner.surfaceAtLoaded(ucav.level(), landPos.getX(), landPos.getZ());
        double groundY = surfY != Integer.MIN_VALUE ? surfY : (landPos.getY() + 1.0D);
        Vec3 touch = new Vec3(landPos.getX() + 0.5D, groundY, landPos.getZ() + 0.5D);
        if (isUcavGroundedAt(ucav, touch.y, 0.85D) && horizDistSq(ucav.position(), touch) <= 7.0D * 7.0D) {
            CompoundTag tag = UnitCrewAdapter.data(this.unit);
            tag.remove("semcs_plane_land_pos");
            tag.putBoolean("semcs_plane_parked", true);
            this.rtbAlertSent = false;
            VehicleCrewCoordinator.setVehicleStatus(ucav, "PARKED");
            PlaneFlightController.submitOrder(ucav, PlaneFlightController.FlightMode.PARKED,
                    touch, ucav.getYRot(), false, 0.0F, 0.0D, 0.0F, true, true);
            return;
        }
        VehicleCrewCoordinator.setVehicleStatus(ucav, "LANDING");
        flyLanding(ucav, landPos, cruiseAgl);
    }

    private static boolean isUcavGroundedAt(VehicleEntity ucav, double targetY, double margin) {
        if (ucav.onGround()) return true;
        if (Math.abs(ucav.getY() - targetY) > margin) return false;
        BlockPos below = ucav.blockPosition().below();
        var level = ucav.level();
        if (!level.getBlockState(below).getCollisionShape(level, below).isEmpty()) return true;
        BlockPos below2 = below.below();
        return !level.getBlockState(below2).getCollisionShape(level, below2).isEmpty();
    }

    private void flyLanding(VehicleEntity ucav, BlockPos targetPos, double cruiseAgl) {
        boolean loadedNow = ucav.level().isLoaded(targetPos);
        if (this.approachPlan == null || !targetPos.equals(this.approachTargetPos)
                || (loadedNow && !this.approachPlanLoaded)) {
            this.approachTargetPos = targetPos;
            this.approachPlanLoaded = loadedNow;
            this.approachPlan = PlaneTerrainScanner.planLandingApproach(ucav.level(), targetPos,
                    loadedNow ? ucav.level().getBlockState(targetPos) : null);
            this.passedIaf = false;
        }
        Vec3 hp = ucav.position();
        Vec3 touch = this.approachPlan.touchPos();
        double distTouchSq = horizDistSq(hp, touch);
        if (!this.passedIaf) {
            Vec3 iaf = this.approachPlan.iafPos();
            if (horizDistSq(hp, iaf) <= 24.0D * 24.0D || distTouchSq <= 55.0D * 55.0D) {
                this.passedIaf = true;
            } else {
                double y = Math.max(iaf.y, PlaneTerrainScanner.safeCruiseAltitude(ucav, iaf.x, iaf.z, 34.0D));
                PlaneFlightController.submitOrder(ucav, PlaneFlightController.FlightMode.CRUISE,
                        new Vec3(iaf.x, y, iaf.z), yawTowards(hp, iaf), false, 0.0F,
                        0.76D, 40.0F, distTouchSq <= 95.0D * 95.0D, false);
                return;
            }
        }
        double distTouch = Math.sqrt(distTouchSq);
        if (distTouch <= 18.0D) {
            PlaneFlightController.submitOrder(ucav, PlaneFlightController.FlightMode.LANDING_FLARE,
                    touch, this.approachPlan.approachYaw(), false, 0.0F, 0.25D, 8.0F, true, true);
        } else {
            double glideY = touch.y + Math.min(26.0D, distTouch * 0.34D);
            PlaneFlightController.submitOrder(ucav, PlaneFlightController.FlightMode.LANDING_GLIDE,
                    new Vec3(touch.x, glideY, touch.z), yawTowards(hp, touch), false, 0.0F,
                    Mth.clamp(distTouch / 65.0D, 0.36D, 0.66D), 22.0F, true, true);
        }
    }

    private void flyOrbit(VehicleEntity ucav, Vec3 center, double radius, double agl, double speedFrac) {
        Vec3 hp = ucav.position();
        double ang = Math.atan2(hp.z - center.z, hp.x - center.x) + 0.45D;
        double lx = center.x + Math.cos(ang) * radius;
        double lz = center.z + Math.sin(ang) * radius;
        double ly = PlaneTerrainScanner.safeCruiseAltitude(ucav, lx, lz, agl);
        PlaneFlightController.submitOrder(ucav, PlaneFlightController.FlightMode.CRUISE,
                new Vec3(lx, ly, lz), yawTowards(hp, new Vec3(lx, ly, lz)), false, 0.0F,
                speedFrac, 32.0F, false, false);
    }

    private static int findSlot(VehicleEntity ucav, boolean wantBomb) {
        SeatInfo seat0 = ucav.getSeat(0);
        if (seat0 == null) return -1;
        for (int i = 0; i < seat0.weapons().size(); i++) {
            if (VehicleWeapons.isLaserSlot(ucav, 0, i)) continue;
            if (!VehicleWeapons.hasAmmoForSlot(ucav, 0, i)) continue;
            boolean bomb = VehicleWeapons.isBombSlot(ucav, 0, i);
            if (bomb == wantBomb) return i;
        }
        return -1;
    }

    @Nullable
    private LivingEntity resolveTarget(VehicleEntity ucav) {
        return VehicleCrewCoordinator.resolvePrimaryTarget(
                ucav, this.unit, ClassSystemConfig.sbwPlaneEngageRange(), false);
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
