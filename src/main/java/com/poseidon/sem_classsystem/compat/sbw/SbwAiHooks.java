package com.poseidon.sem_classsystem.compat.sbw;

import com.atsuishio.superbwarfare.data.vehicle.subdata.SeatInfo;
import com.atsuishio.superbwarfare.entity.vehicle.DroneEntity;
import com.atsuishio.superbwarfare.entity.vehicle.MortarEntity;
import com.atsuishio.superbwarfare.entity.vehicle.SodayoPickUpRocketEntity;
import com.atsuishio.superbwarfare.entity.vehicle.Type63Entity;
import com.atsuishio.superbwarfare.entity.vehicle.base.VehicleEntity;
import com.atsuishio.superbwarfare.init.ModSounds;
import com.atsuishio.superbwarfare.item.projectile.MediumRocketItem;
import com.atsuishio.superbwarfare.tools.EntityFindUtil;
import com.poseidon.sem_classsystem.block.VehicleDepotBlockEntity;
import com.poseidon.sem_classsystem.compat.sbw.air.AirDropSupport;
import com.poseidon.sem_classsystem.compat.sbw.air.DriveAirplaneGoal;
import com.poseidon.sem_classsystem.compat.sbw.air.DriveHelicopterGoal;
import com.poseidon.sem_classsystem.compat.sbw.air.OperateUcavGoal;
import com.poseidon.sem_classsystem.compat.sbw.air.PlaneFlightController;
import com.poseidon.sem_classsystem.compat.sbw.air.UcavSupport;
import com.poseidon.sem_classsystem.compat.sbw.ground.BailOutVehicleGoal;
import com.poseidon.sem_classsystem.compat.sbw.ground.BoardVehicleGoal;
import com.poseidon.sem_classsystem.compat.sbw.ground.DriveShipGoal;
import com.poseidon.sem_classsystem.compat.sbw.ground.DriveVehicleGoal;
import com.poseidon.sem_classsystem.compat.sbw.ground.LogisticsTruckGoal;
import com.poseidon.sem_classsystem.compat.sbw.ground.ManEmplacementGoal;
import com.poseidon.sem_classsystem.compat.sbw.ground.ManType63Goal;
import com.poseidon.sem_classsystem.compat.sbw.ground.SeekAbandonedVehicleGoal;
import com.poseidon.sem_classsystem.compat.sbw.ground.TurretGunnerGoal;
import com.poseidon.sem_classsystem.compat.sbw.naval.NavalNodeEvaluator;
import com.poseidon.sem_classsystem.compat.sbw.naval.ShipMotionController;
import com.poseidon.sem_classsystem.config.ClassSystemConfig;
import net.minecraft.ChatFormatting;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.sounds.SoundSource;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import net.minecraftforge.common.capabilities.ForgeCapabilities;
import net.minecraftforge.energy.IEnergyStorage;
import net.minecraftforge.items.IItemHandler;
import net.nekoyuni.SimpleEnemyMod.entity.unit.PmcUnitEntity;
import net.minecraftforge.items.ItemHandlerHelper;
import net.minecraftforge.registries.ForgeRegistries;

import com.poseidon.sem_classsystem.world.DepotSavedData;
import javax.annotation.Nullable;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

// Central SBW AI entry point called reflectively by SbwCompat.
// Safe to import Superb Warfare types here because SbwCompat only loads this class when SBW is present.
public final class SbwAiHooks {

    private static final class PoolBag {
        List<String> snapshot = List.of();
        final List<String> bag = new ArrayList<>();
    }

    private static final Map<String, PoolBag> POOL_BAGS = new ConcurrentHashMap<>();
    private static final ThreadLocal<Boolean> SYNCING_CREW_ORDER = ThreadLocal.withInitial(() -> Boolean.FALSE);

    private static volatile boolean type63CooldownResolved = false;
    private static volatile Method mType63GetCooldown;
    private static volatile Field fType63Cooldown;

    public static int getType63Cooldown(Type63Entity t63) {
        if (!type63CooldownResolved) {
            synchronized (SbwAiHooks.class) {
                if (!type63CooldownResolved) {
                    try {
                        mType63GetCooldown = Type63Entity.class.getMethod("getCooldown");
                    } catch (NoSuchMethodException ignored) {
                        try {
                            fType63Cooldown = Type63Entity.class.getField("cooldown");
                        } catch (NoSuchFieldException ignored2) {
                        }
                    }
                    type63CooldownResolved = true;
                }
            }
        }
        try {
            if (mType63GetCooldown != null) return ((Number) mType63GetCooldown.invoke(t63)).intValue();
            if (fType63Cooldown != null) return fType63Cooldown.getInt(t63);
        } catch (ReflectiveOperationException ignored) {
        }
        return 0;
    }

    private SbwAiHooks() {}

    public static void onUnitOrderChanged(Mob mob, int orderOrdinal) {
        net.nekoyuni.SimpleEnemyMod.entity.ai.orders.OrderType[] vals =
                net.nekoyuni.SimpleEnemyMod.entity.ai.orders.OrderType.values();
        if (orderOrdinal < 0 || orderOrdinal >= vals.length) return;
        var order = vals[orderOrdinal];
        boolean clearMission = order == net.nekoyuni.SimpleEnemyMod.entity.ai.orders.OrderType.HOLD_POSITION
                || order == net.nekoyuni.SimpleEnemyMod.entity.ai.orders.OrderType.MOVE_TO_POSITION
                || order == net.nekoyuni.SimpleEnemyMod.entity.ai.orders.OrderType.FOLLOW_COMMANDER
                || order == net.nekoyuni.SimpleEnemyMod.entity.ai.orders.OrderType.FORM_WEDGE
                || order == net.nekoyuni.SimpleEnemyMod.entity.ai.orders.OrderType.FORM_COLUMN
                || order == net.nekoyuni.SimpleEnemyMod.entity.ai.orders.OrderType.CEASE_FIRE;
        if (clearMission) {
            MortarSupport.clearFireMission(mob);
            if (mob.level() instanceof ServerLevel sl) {
                ArtillerySupportTracker.untrackActive(sl, mob.getUUID());
            }
        }
        if (mob.getVehicle() instanceof VehicleEntity veh) {
            if (clearMission) {
                VehicleCrewCoordinator.clearCombatState(veh);
                if (veh.getFirstPassenger() == mob) {
                    for (Entity p : veh.getPassengers()) {
                        if (p instanceof Mob m && m != mob && UnitCrewAdapter.isCrewCapable(m)) {
                            MortarSupport.clearFireMission(m);
                        }
                    }
                }
            }
            if (!SYNCING_CREW_ORDER.get()
                    && veh.getSeatIndex(mob) > 0
                    && veh.getFirstPassenger() instanceof PmcUnitEntity driver
                    && driver != mob
                    && mob instanceof PmcUnitEntity srcPmc
                    && srcPmc.getOwnerUUID() != null
                    && srcPmc.getOwnerUUID().equals(driver.getOwnerUUID())
                    && (order == net.nekoyuni.SimpleEnemyMod.entity.ai.orders.OrderType.HOLD_POSITION
                    || order == net.nekoyuni.SimpleEnemyMod.entity.ai.orders.OrderType.MOVE_TO_POSITION
                    || order == net.nekoyuni.SimpleEnemyMod.entity.ai.orders.OrderType.CEASE_FIRE)) {
                SYNCING_CREW_ORDER.set(Boolean.TRUE);
                try {
                    if (order == net.nekoyuni.SimpleEnemyMod.entity.ai.orders.OrderType.MOVE_TO_POSITION) {
                        Vec3 dest = srcPmc.getMoveToTarget();
                        if (dest != null && dest.lengthSqr() > 1.0E-4D) {
                            driver.setMoveToTarget(dest);
                        }
                    } else {
                        driver.setOrder(order);
                    }
                } finally {
                    SYNCING_CREW_ORDER.set(Boolean.FALSE);
                }
            }
        }
    }

    public static void registerGoals(Mob mob) {
        if (!UnitCrewAdapter.isCrewCapable(mob)) return;
        mob.goalSelector.addGoal(0, new BailOutVehicleGoal(mob));
        mob.goalSelector.addGoal(1, new DriveAirplaneGoal(mob));
        mob.goalSelector.addGoal(1, new DriveHelicopterGoal(mob));
        mob.goalSelector.addGoal(1, new LogisticsTruckGoal(mob));
        mob.goalSelector.addGoal(1, new DriveShipGoal(mob));
        mob.goalSelector.addGoal(1, new DriveVehicleGoal(mob));
        mob.goalSelector.addGoal(1, new TurretGunnerGoal(mob));
        mob.goalSelector.addGoal(1, new ManEmplacementGoal(mob));
        mob.goalSelector.addGoal(1, new BoardVehicleGoal(mob));
        mob.goalSelector.addGoal(2, new SeekAbandonedVehicleGoal(mob));
        mob.goalSelector.addGoal(2, new ManMortarGoal(mob));
        mob.goalSelector.addGoal(2, new ManType63Goal(mob));
        mob.goalSelector.addGoal(2, new OperateDroneGoal(mob));
        mob.goalSelector.addGoal(2, new OperateUcavGoal(mob));
        mob.goalSelector.addGoal(3, new SbwHandheldWeaponGoal(mob));
    }

    public static boolean isVehicle(@Nullable Entity entity) {
        return entity instanceof VehicleEntity;
    }

    public static boolean isArtilleryVehicle(@Nullable Entity entity) {
        return entity instanceof VehicleEntity v && HullClassifier.roleOf(v) == HullClassifier.Role.ARTILLERY;
    }

    public static boolean shouldHideSeatedPassenger(@Nullable Entity entity) {
        if (entity == null || !(entity.getVehicle() instanceof VehicleEntity vehicle)) {
            return false;
        }
        SeatInfo seat = vehicle.getSeat(entity);
        return seat != null && seat.getHidePassenger();
    }

    public static boolean isInHelicopter(@Nullable Entity entity) {
        return entity != null && HullClassifier.isAirHull(entity.getVehicle());
    }

    @Nullable
    public static String getUnitSbwBadge(Mob mob) {
        if (mob.getVehicle() instanceof VehicleEntity v) {
            if (HullClassifier.isAirplaneHull(v)) return "PLANE";
            if (HullClassifier.isHelicopterHull(v)) return "HELI";
            if (HullClassifier.isShipHull(v)) return UltimaRatioCompat.isTriomphant(v) ? "SSBN" : "SHIP";
            if (HullClassifier.roleOf(v) == HullClassifier.Role.ARTILLERY) return "ARTY";
            if (HullClassifier.isAirDefense(v)) return "SPAA";
            return HullClassifier.isEmplacement(v) ? "TOW/EMPL" : "CREW";
        }
        if (MortarSupport.hasClaim(mob)) {
            return "MORTAR";
        }
        if (DroneSupport.hasClaim(mob)) {
            return "DRONE";
        }
        if (UcavSupport.hasClaim(mob)) {
            return "PLANE";
        }
        if (SbwWeaponSupport.usableGun(mob.getMainHandItem()) != null) {
            return "SBW";
        }
        return null;
    }

    public static void handleOrder(ServerPlayer sender, int actionOrdinal, int[] unitIds,
                                   @Nullable BlockPos targetPos, int targetEntityId) {
        if (unitIds == null || unitIds.length == 0 || !(sender.level() instanceof ServerLevel level)) {
            return;
        }
        // Action ordinals match PacketSbwOrder.Action:
        // 0 BOARD_NEAREST_VEHICLE, 1 DISMOUNT_VEHICLE, 2 MAN_NEAREST_MORTAR,
        // 3 FIRE_MISSION, 4 CANCEL_FIRE_MISSION, 5 PARK_AT_DEPOT,
        // 6 OPERATE_DRONE, 7 DRONE_STRIKE, 8 HELI_LAND_HERE, 9 HELI_TAKEOFF, 10 PARK_AT_POS, 11 HELI_EXFIL
        if (actionOrdinal == 11) {
            handleHeliExfil(level, sender, unitIds, targetPos);
            return;
        }
        int affected = 0;
        int outOfRange = 0;
        int parkIdx = 0;
        String lastLabel = "";
        Set<BlockPos> reservedDepots = new HashSet<>();
        Set<Integer> seenParkVehicles = new HashSet<>();
        Set<Integer> seenFireVehicles = new HashSet<>();
        if (actionOrdinal == 16) {
            handleAttackEntityOrder(level, sender, unitIds, targetEntityId);
            return;
        }
        if (actionOrdinal == 17) {
            handleSetAirModeOrder(level, sender, unitIds, targetEntityId);
            return;
        }
        if (actionOrdinal == 18 || actionOrdinal == 19 || actionOrdinal == 20) {
            handleNavalAndLogiOrders(level, sender, actionOrdinal, unitIds, targetPos);
            return;
        }
        for (int unitId : unitIds) {
            Entity e = level.getEntity(unitId);
            if (!(e instanceof Mob mob) || !mob.isAlive() || !UnitCrewAdapter.isCrewCapable(mob)) continue;
            if (!UnitCrewAdapter.isSameOwnerOrSquad(mob, sender)) continue;

            switch (actionOrdinal) {
                case 0 -> {
                    if (!UnitCrewAdapter.canUseVehicles(mob)
                            && !UnitCrewAdapter.canFlyHelicopters(mob)
                            && !UnitCrewAdapter.canFlyAirplanes(mob)) continue;
                    VehicleEntity targetVeh = null;
                    if (targetEntityId >= 0 && level.getEntity(targetEntityId) instanceof VehicleEntity ve
                            && ve.isAlive() && !ve.isWreck() && HullClassifier.isBoardableVehicle(ve)
                            && !HullClassifier.isMortar(ve) && !HullClassifier.isType63(ve)
                            && ve.getPassengers().size() < ve.getMaxPassengers()
                            && canBoardVehicle(level, mob, ve)) {
                        targetVeh = ve;
                    } else {
                        java.util.UUID lastParked = BoardVehicleGoal.getLastParkedVehicleUuid(mob);
                        if (lastParked != null && level.getEntity(lastParked) instanceof VehicleEntity prev
                                && prev.isAlive() && !prev.isWreck() && HullClassifier.isBoardableVehicle(prev)
                                && !HullClassifier.isType63(prev)
                                && (!HullClassifier.isHelicopterHull(prev) || UnitCrewAdapter.canFlyHelicopters(mob))
                                && (!HullClassifier.isAirplaneHull(prev) || UnitCrewAdapter.canFlyAirplanes(mob))
                                && prev.getPassengers().size() < prev.getMaxPassengers()
                                && canBoardVehicle(level, mob, prev)) {
                            targetVeh = prev;
                        }
                        if (targetVeh == null) {
                            BlockPos anchor = targetPos != null ? targetPos : mob.blockPosition();
                            targetVeh = findNearestBoardableVehicle(level, mob, anchor, 32.0D);
                        }
                    }
                    if (targetVeh != null) {
                        if (HullClassifier.isHelicopterHull(targetVeh) && !UnitCrewAdapter.canFlyHelicopters(mob)) {
                            continue;
                        }
                        if (HullClassifier.isAirplaneHull(targetVeh) && !UnitCrewAdapter.canFlyAirplanes(mob)) {
                            continue;
                        }
                        DroneSupport.releaseClaim(mob);
                        MortarSupport.releaseClaim(mob);
                        BoardVehicleGoal.clearParkDepot(mob);
                        BoardVehicleGoal.clearParkFieldSpot(mob);
                        DriveHelicopterGoal.clearHeliOrders(mob);
                        DriveAirplaneGoal.clearPlaneOrders(mob);
                        if (UcavSupport.isUnmannedPlane(targetVeh)) {
                            if (UcavSupport.isClaimedByOther(targetVeh, mob)) continue;
                            BoardVehicleGoal.clearVehicle(mob);
                            UcavSupport.claim(mob, targetVeh);
                        } else {
                            UcavSupport.releaseClaim(mob);
                            BoardVehicleGoal.assignVehicle(mob, targetVeh, -1);
                        }
                        if (mob instanceof PmcUnitEntity pmc) {
                            var curOrd = pmc.getOrder();
                            if (curOrd == net.nekoyuni.SimpleEnemyMod.entity.ai.orders.OrderType.FOLLOW_COMMANDER
                                    || curOrd == net.nekoyuni.SimpleEnemyMod.entity.ai.orders.OrderType.FORM_WEDGE
                                    || curOrd == net.nekoyuni.SimpleEnemyMod.entity.ai.orders.OrderType.FORM_COLUMN) {
                                pmc.setOrder(net.nekoyuni.SimpleEnemyMod.entity.ai.orders.OrderType.HOLD_POSITION);
                            }
                        }
                        lastLabel = targetVeh.getDisplayName().getString();
                        affected++;
                    }
                }
                case 1 -> {
                    BoardVehicleGoal.clearVehicle(mob);
                    BoardVehicleGoal.clearParkDepot(mob);
                    BoardVehicleGoal.clearParkFieldSpot(mob);
                    DriveHelicopterGoal.clearHeliOrders(mob);
                    DriveAirplaneGoal.clearPlaneOrders(mob);
                    DroneSupport.releaseClaim(mob);
                    UcavSupport.releaseClaim(mob);
                    MortarSupport.releaseClaim(mob);
                    if (mob.getVehicle() instanceof VehicleEntity) {
                        mob.stopRiding();
                    }
                    affected++;
                }
                case 2 -> {
                    if (!UnitCrewAdapter.canUseMortars(mob)) continue;
                    VehicleEntity launcher = null;
                    if (targetEntityId >= 0 && level.getEntity(targetEntityId) instanceof VehicleEntity ve
                            && ve.isAlive() && !ve.isWreck()
                            && (ve instanceof MortarEntity || ve instanceof Type63Entity)
                            && !MortarSupport.isClaimedByOther(ve, mob)) {
                        launcher = ve;
                    } else {
                        BlockPos anchor = targetPos != null ? targetPos : mob.blockPosition();
                        launcher = findNearestIndirectLauncher(level, mob, anchor, 32.0D);
                    }
                    if (launcher != null) {
                        DroneSupport.releaseClaim(mob);
                        BoardVehicleGoal.clearVehicle(mob);
                        BoardVehicleGoal.clearParkDepot(mob);
                        BoardVehicleGoal.clearParkFieldSpot(mob);
                        DriveHelicopterGoal.clearHeliOrders(mob);
                        if (mob.getVehicle() instanceof VehicleEntity) {
                            mob.stopRiding();
                        }
                    }
                    if (launcher instanceof MortarEntity mortar) {
                        MortarSupport.claim(mob, mortar);
                        lastLabel = mortar.getDisplayName().getString();
                        affected++;
                    } else if (launcher instanceof Type63Entity type63) {
                        MortarSupport.claimType63(mob, type63);
                        lastLabel = type63.getDisplayName().getString();
                        affected++;
                    }
                }
                case 3 -> {
                    if (targetPos == null) continue;
                    Vec3 missionVec = Vec3.atCenterOf(targetPos);
                    if (mob.getVehicle() instanceof VehicleEntity v
                            && (HullClassifier.roleOf(v) == HullClassifier.Role.ARTILLERY
                            || UltimaRatioCompat.isTriomphant(v))
                            && UnitCrewAdapter.canUseVehicles(mob)) {
                        if (!seenFireVehicles.add(v.getId())) continue;
                        double minR = VehicleWeapons.computeArtilleryMinRange(v);
                        double maxR = VehicleWeapons.computeArtilleryMaxRange(v);
                        double dSq = v.distanceToSqr(missionVec);
                        if (dSq < minR * minR || dSq > maxR * maxR) {
                            outOfRange++;
                            continue;
                        }
                        long expiry = level.getGameTime() + 20L * 45L;
                        setVehicleCrewFireMission(v, sender.getUUID(), missionVec, expiry, 0);
                        ArtillerySupportTracker.trackActive(level, mob.getUUID(), v.blockPosition(), targetPos);
                        affected++;
                        continue;
                    }
                    if (!UnitCrewAdapter.canUseMortars(mob)) continue;
                    if (!MortarSupport.hasClaim(mob)) {
                        VehicleEntity launcher = findNearestIndirectLauncher(level, mob, mob.blockPosition(), 24.0D);
                        if (launcher != null) {
                            BoardVehicleGoal.clearVehicle(mob);
                            BoardVehicleGoal.clearParkDepot(mob);
                            BoardVehicleGoal.clearParkFieldSpot(mob);
                            DriveHelicopterGoal.clearHeliOrders(mob);
                            if (mob.getVehicle() instanceof VehicleEntity) {
                                mob.stopRiding();
                            }
                        }
                        if (launcher instanceof MortarEntity mortar) {
                            MortarSupport.claim(mob, mortar);
                        } else if (launcher instanceof Type63Entity type63) {
                            MortarSupport.claimType63(mob, type63);
                        }
                    }
                    if (MortarSupport.hasClaim(mob)) {
                        double maxR = MortarSupport.resolveClaimedType63(mob) != null
                                ? ClassSystemConfig.sbwType63MaxRange()
                                : ClassSystemConfig.sbwMortarMaxRange();
                        if (mob.distanceToSqr(missionVec) > maxR * maxR) {
                            outOfRange++;
                            continue;
                        }
                        MortarSupport.setFireMission(mob, missionVec, level.getGameTime() + 20L * 45L);
                        ArtillerySupportTracker.trackActive(level, mob.getUUID(), mob.blockPosition(), targetPos);
                        affected++;
                    }
                }
                case 4 -> {
                    if (mob.getVehicle() instanceof VehicleEntity v
                            && (HullClassifier.roleOf(v) == HullClassifier.Role.ARTILLERY
                            || UltimaRatioCompat.isTriomphant(v))) {
                        if (seenFireVehicles.add(v.getId())) {
                            clearVehicleCrewFireMission(v, sender);
                            affected++;
                        }
                    } else {
                        MortarSupport.clearFireMission(mob);
                        ArtillerySupportTracker.untrackActive(level, mob.getUUID());
                        if (DroneSupport.hasClaim(mob)) {
                            if (DroneSupport.getActiveMission(mob) != null) {
                                DroneSupport.clearMission(mob);
                            } else {
                                DroneEntity claimed = DroneSupport.resolveClaimedDrone(mob);
                                if (claimed == null || claimed.distanceToSqr(mob) > 36.0D
                                        || !DroneSupport.tryPackUpDrone(mob, claimed)) {
                                    DroneSupport.releaseClaim(mob);
                                }
                            }
                        } else {
                            DroneSupport.clearMission(mob);
                        }
                        affected++;
                    }
                }
                case 5 -> {
                    VehicleEntity ucavVeh = !mob.isPassenger() ? UcavSupport.resolveClaimedUcav(mob) : null;
                    VehicleEntity veh = mob.getVehicle() instanceof VehicleEntity mv ? mv : ucavVeh;
                    if (veh == null
                            || (!HullClassifier.isDrivableGroundHull(veh)
                            && !HullClassifier.isHelicopterHull(veh)
                            && !HullClassifier.isAirplaneHull(veh)
                            && !HullClassifier.isShipHull(veh))) {
                        continue;
                    }
                    Mob driver = ucavVeh != null ? mob : (veh.getFirstPassenger() instanceof Mob d ? d : null);
                    if (driver == null) continue;
                    if (!seenParkVehicles.add(veh.getId())) continue;
                    if (!UnitCrewAdapter.isSameOwnerOrSquad(driver, sender)) continue;
                    boolean plane = HullClassifier.isAirplaneHull(veh);
                    boolean ship = HullClassifier.isShipHull(veh);
                    byte padKind = plane ? DepotSavedData.KIND_RUNWAY
                            : (ship ? DepotSavedData.KIND_PIER : DepotSavedData.KIND_DEPOT);
                    double searchR = (plane || ship) ? 512.0D : 256.0D;
                    String padName = plane ? "Runway " : (ship ? "Pier " : "");
                    BlockPos anchor = targetPos != null ? targetPos : veh.blockPosition();
                    BlockPos pad = DepotSavedData.get(level).findNearestFreeForKind(
                            level, anchor, searchR, sender.getUUID(), padKind,
                            cand -> isDepotPadFree(level, cand, veh, reservedDepots),
                            false);
                    if (pad != null) {
                        reservedDepots.add(pad);
                        DriveHelicopterGoal.clearHeliOrders(driver);
                        DriveAirplaneGoal.clearPlaneOrders(driver);
                        BoardVehicleGoal.clearParkFieldSpot(driver);
                        BoardVehicleGoal.setParkDepot(driver, pad);
                        lastLabel = padName + pad.getX() + ", " + pad.getZ();
                        affected++;
                    } else if (ClassSystemConfig.sbwDepotParkQueueWhenBusy()) {
                        BlockPos busy = DepotSavedData.get(level).findNearestForKind(
                                level, anchor, searchR, sender.getUUID(), padKind);
                        if (busy != null) {
                            DriveHelicopterGoal.clearHeliOrders(driver);
                            DriveAirplaneGoal.clearPlaneOrders(driver);
                            BoardVehicleGoal.clearParkFieldSpot(driver);
                            BoardVehicleGoal.setDepotQueuePos(driver, busy, false);
                            lastLabel = padName + busy.getX() + ", " + busy.getZ() + " (queued)";
                            affected++;
                        } else {
                            outOfRange++;
                        }
                    } else {
                        outOfRange++;
                    }
                }
                case 6 -> {
                    if (!UnitCrewAdapter.canUseDrones(mob) && !UnitCrewAdapter.canFlyAirplanes(mob)) continue;
                    if (UnitCrewAdapter.canFlyAirplanes(mob)) {
                        VehicleEntity targetUcav = null;
                        if (targetEntityId >= 0 && level.getEntity(targetEntityId) instanceof VehicleEntity ve
                                && ve.isAlive() && !ve.isWreck() && UcavSupport.isUnmannedPlane(ve)
                                && !UcavSupport.isClaimedByOther(ve, mob)) {
                            targetUcav = ve;
                        } else {
                            BlockPos anchor = targetPos != null ? targetPos : mob.blockPosition();
                            targetUcav = findNearestUnclaimedUcav(level, mob, anchor, 32.0D);
                        }
                        if (targetUcav != null) {
                            DroneSupport.releaseClaim(mob);
                            MortarSupport.releaseClaim(mob);
                            UcavSupport.claim(mob, targetUcav);
                            lastLabel = targetUcav.getDisplayName().getString();
                            affected++;
                            continue;
                        }
                    }
                    if (!UnitCrewAdapter.canUseDrones(mob)) continue;
                    DroneEntity targetDrone = null;
                    if (targetEntityId >= 0 && level.getEntity(targetEntityId) instanceof DroneEntity d
                            && d.isAlive() && !d.isWreck() && !isDroneControlledByOther(level, mob, d)) {
                        targetDrone = d;
                    } else {
                        targetDrone = DroneSupport.resolveClaimedDrone(mob);
                        if (targetDrone == null && DroneSupport.hasDroneItem(mob)) {
                            targetDrone = DroneSupport.tryDeployFromInventory(mob);
                        }
                        if (targetDrone == null) {
                            BlockPos anchor = targetPos != null ? targetPos : mob.blockPosition();
                            targetDrone = findNearestUnclaimedDrone(level, mob, anchor, 32.0D);
                        }
                    }
                    if (targetDrone != null) {
                        DroneSupport.claim(mob, targetDrone);
                        DroneSupport.tryLoadFromSupply(mob, targetDrone);
                        lastLabel = targetDrone.getDisplayName().getString();
                        affected++;
                    }
                }
                case 7 -> {
                    if (targetPos == null) continue;
                    VehicleEntity claimedUcav = UcavSupport.resolveClaimedUcav(mob);
                    if (claimedUcav != null && UnitCrewAdapter.canFlyAirplanes(mob)) {
                        double maxR = ClassSystemConfig.sbwPlaneCasRange();
                        int tx = targetPos.getX();
                        int tz = targetPos.getZ();
                        boolean autoY = targetPos.getY() <= -999;
                        BlockPos resolvedTarget = autoY
                                ? new BlockPos(tx,
                                        level.hasChunkAt(new BlockPos(tx, 0, tz))
                                                ? level.getHeight(net.minecraft.world.level.levelgen.Heightmap.Types.MOTION_BLOCKING, tx, tz)
                                                : mob.getBlockY(),
                                        tz)
                                : targetPos;
                        Vec3 strikeVec = Vec3.atCenterOf(resolvedTarget);
                        double dist = claimedUcav.position().distanceTo(strikeVec);
                        long travelSec = Math.max(90L, (long) Math.ceil(dist / 25.0D) + 60L);
                        long expiry = level.getGameTime() + 20L * Math.min(900L, travelSec);
                        MortarSupport.setFireMission(mob, strikeVec, expiry, 0, 0, 0, 0, autoY);
                        ArtillerySupportTracker.trackActive(level, mob.getUUID(), claimedUcav.blockPosition(), resolvedTarget);
                        if (claimedUcav.onGround() || DriveAirplaneGoal.isPlaneParked(mob)) {
                            DriveAirplaneGoal.orderTakeoff(mob);
                        }
                        affected++;
                        continue;
                    }
                    if (!UnitCrewAdapter.canUseDrones(mob)) continue;
                    DroneEntity d = DroneSupport.resolveClaimedDrone(mob);
                    if (d == null && DroneSupport.hasDroneItem(mob)) {
                        d = DroneSupport.tryDeployFromInventory(mob);
                    }
                    if (d == null) {
                        d = findNearestUnclaimedDrone(level, mob, mob.blockPosition(), 32.0D);
                        if (d != null) {
                            DroneSupport.claim(mob, d);
                            DroneSupport.tryLoadFromSupply(mob, d);
                        }
                    }
                    if (d != null) {
                        double maxR = ClassSystemConfig.sbwDroneMaxRange();
                        int tx = targetPos.getX();
                        int tz = targetPos.getZ();
                        BlockPos resolvedTarget = targetPos.getY() <= -999
                                ? new BlockPos(tx,
                                        level.hasChunkAt(new BlockPos(tx, 0, tz))
                                                ? level.getHeight(net.minecraft.world.level.levelgen.Heightmap.Types.MOTION_BLOCKING, tx, tz)
                                                : mob.getBlockY(),
                                        tz)
                                : targetPos;
                        Vec3 strikeVec = Vec3.atCenterOf(resolvedTarget);
                        if (mob.distanceToSqr(strikeVec) > maxR * maxR) {
                            outOfRange++;
                            continue;
                        }
                        DroneSupport.setMission(mob, strikeVec, level.getGameTime() + 20L * 45L);
                        affected++;
                    }
                }
                case 8 -> {
                    VehicleEntity ucavVeh = !mob.isPassenger() ? UcavSupport.resolveClaimedUcav(mob) : null;
                    VehicleEntity veh = mob.getVehicle() instanceof VehicleEntity mv ? mv : ucavVeh;
                    if (veh == null
                            || (!HullClassifier.isHelicopterHull(veh) && !HullClassifier.isAirplaneHull(veh))) {
                        continue;
                    }
                    Mob driver = ucavVeh != null ? mob : (veh.getFirstPassenger() instanceof Mob d ? d : null);
                    if (driver == null) continue;
                    if (!seenParkVehicles.add(veh.getId())) continue;
                    if (!UnitCrewAdapter.isSameOwnerOrSquad(driver, sender)) continue;
                    boolean plane = HullClassifier.isAirplaneHull(veh);
                    BlockPos basePos = targetPos != null ? targetPos : veh.blockPosition();
                    BlockPos landAt = parkFormationPos(basePos, parkIdx++, plane ? 18.0D : 11.0D);
                    BoardVehicleGoal.clearParkDepot(driver);
                    BoardVehicleGoal.clearParkFieldSpot(driver);
                    if (plane) {
                        DriveAirplaneGoal.orderLandAt(driver, landAt);
                    } else {
                        DriveHelicopterGoal.orderLandAt(driver, landAt);
                    }
                    lastLabel = landAt.getX() + ", " + landAt.getZ();
                    affected++;
                }
                case 9 -> {
                    VehicleEntity ucavVeh = !mob.isPassenger() ? UcavSupport.resolveClaimedUcav(mob) : null;
                    VehicleEntity veh = mob.getVehicle() instanceof VehicleEntity mv ? mv : ucavVeh;
                    if (veh == null
                            || (!HullClassifier.isHelicopterHull(veh) && !HullClassifier.isAirplaneHull(veh))) {
                        continue;
                    }
                    Mob driver = ucavVeh != null ? mob : (veh.getFirstPassenger() instanceof Mob d ? d : null);
                    if (driver == null) continue;
                    if (!seenParkVehicles.add(veh.getId())) continue;
                    if (!UnitCrewAdapter.isSameOwnerOrSquad(driver, sender)) continue;
                    if (HullClassifier.isAirplaneHull(veh)) {
                        DriveAirplaneGoal.orderTakeoff(driver);
                    } else {
                        DriveHelicopterGoal.orderTakeoff(driver);
                    }
                    lastLabel = veh.getDisplayName().getString();
                    affected++;
                }
                case 10 -> {
                    if (targetPos == null) continue;
                    if (!(mob.getVehicle() instanceof VehicleEntity veh)
                            || (!HullClassifier.isDrivableGroundHull(veh)
                            && !HullClassifier.isHelicopterHull(veh)
                            && !HullClassifier.isAirplaneHull(veh)
                            && !HullClassifier.isShipHull(veh))) {
                        continue;
                    }
                    if (!(veh.getFirstPassenger() instanceof Mob driver)) continue;
                    if (!seenParkVehicles.add(veh.getId())) continue;
                    if (!UnitCrewAdapter.isSameOwnerOrSquad(driver, sender)) continue;
                    boolean plane = HullClassifier.isAirplaneHull(veh);
                    boolean ship = HullClassifier.isShipHull(veh);
                    byte padKind = plane ? DepotSavedData.KIND_RUNWAY
                            : (ship ? DepotSavedData.KIND_PIER : DepotSavedData.KIND_DEPOT);
                    double padSnap = plane ? 6.0D : (ship ? 12.0D : 4.0D);
                    String padName = plane ? "Runway " : (ship ? "Pier " : "Depot ");
                    // Clicking on or adjacent to an own/team Depot, Runway, or Pier pad docks cleanly
                    BlockPos nearPad = DepotSavedData.get(level).findNearestFreeForKind(
                            level, targetPos, padSnap, sender.getUUID(), padKind,
                            cand -> isDepotPadFree(level, cand, veh, reservedDepots),
                            false);
                    if (nearPad != null) {
                        reservedDepots.add(nearPad);
                        DriveHelicopterGoal.clearHeliOrders(driver);
                        DriveAirplaneGoal.clearPlaneOrders(driver);
                        BoardVehicleGoal.clearParkFieldSpot(driver);
                        BoardVehicleGoal.setParkDepot(driver, nearPad);
                        lastLabel = padName + nearPad.getX() + ", " + nearPad.getZ();
                        affected++;
                        continue;
                    }
                    boolean heli = HullClassifier.isHelicopterHull(veh);
                    double spacing = plane ? 18.0D
                            : (ship ? (UltimaRatioCompat.isTriomphant(veh) ? 28.0D : 12.0D) : (heli ? 11.0D : 7.0D));
                    BlockPos spot = parkFormationPos(targetPos, parkIdx++, spacing);
                    BoardVehicleGoal.clearParkDepot(driver);
                    if (plane) {
                        BoardVehicleGoal.clearParkFieldSpot(driver);
                        DriveAirplaneGoal.orderLandAt(driver, spot);
                    } else if (heli) {
                        BoardVehicleGoal.clearParkFieldSpot(driver);
                        DriveHelicopterGoal.orderLandAt(driver, spot);
                    } else {
                        DriveHelicopterGoal.clearHeliOrders(driver);
                        DriveAirplaneGoal.clearPlaneOrders(driver);
                        BoardVehicleGoal.setParkFieldSpot(driver, spot);
                    }
                    lastLabel = spot.getX() + ", " + spot.getZ();
                    affected++;
                }
                case 12, 13, 14, 15 -> {
                    if (!(mob.getVehicle() instanceof VehicleEntity veh)
                            || (!HullClassifier.isDrivableGroundHull(veh)
                            && !HullClassifier.isHelicopterHull(veh)
                            && !HullClassifier.isAirplaneHull(veh)
                            && !HullClassifier.isShipHull(veh)
                            && !HullClassifier.isEmplacement(veh))) {
                        continue;
                    }
                    Mob driver = veh.getFirstPassenger() instanceof Mob m ? m : mob;
                    if (!seenParkVehicles.add(veh.getId())) continue;
                    if (!UnitCrewAdapter.isSameOwnerOrSquad(driver, sender)) continue;
                    boolean heli = HullClassifier.isHelicopterHull(veh);
                    boolean plane = HullClassifier.isAirplaneHull(veh);
                    boolean ship = HullClassifier.isShipHull(veh);

                    if (actionOrdinal == 12) { // PRESET_HOLD
                        clearCrewDutyAndMission(level, veh, driver, sender);
                        BoardVehicleGoal.clearParkDepot(driver);
                        BoardVehicleGoal.clearParkFieldSpot(driver);
                        DriveHelicopterGoal.clearFlightDestPreservePark(driver);
                        DriveAirplaneGoal.clearFlightDestPreservePark(driver);
                        if (driver instanceof PmcUnitEntity pmc) {
                            pmc.setOrder(net.nekoyuni.SimpleEnemyMod.entity.ai.orders.OrderType.HOLD_POSITION);
                        }
                        lastLabel = veh.getDisplayName().getString();
                        affected++;
                    } else if (actionOrdinal == 13) { // PRESET_ESCORT
                        clearCrewDutyAndMission(level, veh, driver, sender);
                        BoardVehicleGoal.clearParkDepot(driver);
                        BoardVehicleGoal.clearParkFieldSpot(driver);
                        if (plane) {
                            if (veh.onGround() || DriveAirplaneGoal.isPlaneParked(driver)) {
                                DriveAirplaneGoal.orderTakeoff(driver);
                            } else {
                                DriveAirplaneGoal.clearPlaneOrders(driver);
                            }
                        } else if (heli) {
                            if (veh.onGround() || DriveHelicopterGoal.isHeliParked(driver)) {
                                DriveHelicopterGoal.orderTakeoff(driver);
                            } else {
                                DriveHelicopterGoal.clearHeliOrders(driver);
                            }
                        }
                        if (driver instanceof PmcUnitEntity pmc) {
                            pmc.setOrder(net.nekoyuni.SimpleEnemyMod.entity.ai.orders.OrderType.FOLLOW_COMMANDER);
                        }
                        for (Entity p : veh.getPassengers()) {
                            if (p != driver && p instanceof PmcUnitEntity crewPmc
                                    && UnitCrewAdapter.isSameOwnerOrSquad(crewPmc, sender)) {
                                crewPmc.setOrder(net.nekoyuni.SimpleEnemyMod.entity.ai.orders.OrderType.FREE_FIRE);
                            }
                        }
                        lastLabel = veh.getDisplayName().getString();
                        affected++;
                    } else if (actionOrdinal == 14) { // PRESET_PATROL
                        clearCrewDutyAndMission(level, veh, driver, sender);
                        BoardVehicleGoal.clearParkDepot(driver);
                        BoardVehicleGoal.clearParkFieldSpot(driver);
                        if (plane) {
                            if (veh.onGround() || DriveAirplaneGoal.isPlaneParked(driver)) {
                                DriveAirplaneGoal.orderTakeoff(driver);
                            } else {
                                DriveAirplaneGoal.clearPlaneOrders(driver);
                            }
                        } else if (heli) {
                            if (veh.onGround() || DriveHelicopterGoal.isHeliParked(driver)) {
                                DriveHelicopterGoal.orderTakeoff(driver);
                            } else {
                                DriveHelicopterGoal.clearHeliOrders(driver);
                            }
                        }
                        if (driver instanceof PmcUnitEntity pmc) {
                            BlockPos anchor = targetPos != null ? targetPos : veh.blockPosition();
                            int cx = anchor.getX() >> 4;
                            int cz = anchor.getZ() >> 4;
                            String dim = level.dimension().location().toString();
                            int step = plane ? 4 : ((heli || ship) ? 2 : 1);
                            long[] ring = new long[]{
                                    net.minecraft.world.level.ChunkPos.asLong(cx - step, cz - step),
                                    net.minecraft.world.level.ChunkPos.asLong(cx + step, cz - step),
                                    net.minecraft.world.level.ChunkPos.asLong(cx + step, cz + step),
                                    net.minecraft.world.level.ChunkPos.asLong(cx - step, cz + step)
                            };
                            pmc.setOrder(net.nekoyuni.SimpleEnemyMod.entity.ai.orders.OrderType.FREE_FIRE);
                            com.poseidon.sem_classsystem.entity.ai.UnitChunkDutyGoal.assign(
                                    pmc, dim, cx, cz,
                                    (heli || plane) ? com.poseidon.sem_classsystem.entity.ai.UnitChunkDutyGoal.DUTY_FLY_PATROL
                                            : com.poseidon.sem_classsystem.entity.ai.UnitChunkDutyGoal.DUTY_PATROL,
                                    ring);
                            lastLabel = "[" + cx + ", " + cz + "]";
                            affected++;
                        }
                    } else { // PRESET_RTB (15)
                        clearCrewDutyAndMission(level, veh, driver, sender);
                        BoardVehicleGoal.clearParkFieldSpot(driver);
                        byte padKind = plane ? DepotSavedData.KIND_RUNWAY
                                : (ship ? DepotSavedData.KIND_PIER : DepotSavedData.KIND_DEPOT);
                        double searchR = (plane || ship) ? 512.0D : 256.0D;
                        String padName = plane ? "Runway " : (ship ? "Pier " : "Depot ");
                        BlockPos anchor = veh.blockPosition();
                        BlockPos pad = DepotSavedData.get(level).findNearestFreeForKind(
                                level, anchor, searchR, sender.getUUID(), padKind,
                                cand -> isDepotPadFree(level, cand, veh, reservedDepots),
                                false);
                        if (pad != null) {
                            reservedDepots.add(pad);
                            DriveHelicopterGoal.clearHeliOrders(driver);
                            DriveAirplaneGoal.clearPlaneOrders(driver);
                            BoardVehicleGoal.setParkDepot(driver, pad);
                            lastLabel = padName + pad.getX() + ", " + pad.getZ();
                            affected++;
                        } else if (ClassSystemConfig.sbwDepotParkQueueWhenBusy()) {
                            BlockPos busy = DepotSavedData.get(level).findNearestForKind(
                                    level, anchor, searchR, sender.getUUID(), padKind);
                            if (busy != null) {
                                DriveHelicopterGoal.clearHeliOrders(driver);
                                DriveAirplaneGoal.clearPlaneOrders(driver);
                                BoardVehicleGoal.setDepotQueuePos(driver, busy, false);
                                lastLabel = padName + busy.getX() + ", " + busy.getZ() + " (queued)";
                                affected++;
                            } else if (plane) {
                                BoardVehicleGoal.clearParkDepot(driver);
                                DriveAirplaneGoal.orderLandAt(driver, anchor);
                                lastLabel = "Strip " + anchor.getX() + ", " + anchor.getZ();
                                affected++;
                            } else if (heli) {
                                BoardVehicleGoal.clearParkDepot(driver);
                                DriveHelicopterGoal.orderLandAt(driver, anchor);
                                lastLabel = "LZ " + anchor.getX() + ", " + anchor.getZ();
                                affected++;
                            } else {
                                outOfRange++;
                            }
                        } else if (plane) {
                            BoardVehicleGoal.clearParkDepot(driver);
                            DriveAirplaneGoal.orderLandAt(driver, anchor);
                            lastLabel = "Strip " + anchor.getX() + ", " + anchor.getZ();
                            affected++;
                        } else if (heli) {
                            BoardVehicleGoal.clearParkDepot(driver);
                            DriveHelicopterGoal.orderLandAt(driver, anchor);
                            lastLabel = "LZ " + anchor.getX() + ", " + anchor.getZ();
                            affected++;
                        } else {
                            outOfRange++;
                        }
                    }
                }
                default -> {}
            }
        }
        sendOrderFeedback(sender, actionOrdinal, affected, outOfRange, lastLabel, targetPos);
    }

    private static void handleSetAirModeOrder(ServerLevel level, ServerPlayer sender,
                                              int[] unitIds, int rawMode) {
        int mode = net.minecraft.util.Mth.clamp(rawMode,
                DriveAirplaneGoal.AIR_MODE_MULTIROLE, DriveAirplaneGoal.AIR_MODE_CAS);
        int affected = 0;
        Set<Integer> seenPlanes = new HashSet<>();
        for (int unitId : unitIds) {
            Entity e = level.getEntity(unitId);
            if (!(e instanceof Mob mob) || !mob.isAlive() || !UnitCrewAdapter.isCrewCapable(mob)) continue;
            if (!UnitCrewAdapter.isSameOwnerOrSquad(mob, sender)) continue;
            VehicleEntity mounted = mob.getVehicle() instanceof VehicleEntity v ? v : null;
            VehicleEntity ucav = mounted == null ? UcavSupport.resolveClaimedUcav(mob) : null;
            VehicleEntity plane = mounted != null ? mounted : ucav;
            if (plane == null || !HullClassifier.isAirplaneHull(plane)) continue;
            if (!seenPlanes.add(plane.getId())) continue;
            Mob pilot = mounted != null ? (plane.getFirstPassenger() instanceof Mob d ? d : mob) : mob;
            if (!UnitCrewAdapter.isSameOwnerOrSquad(pilot, sender)) continue;
            DriveAirplaneGoal.setAirMode(pilot, mode);
            VehicleCrewCoordinator.clearCombatState(plane);
            affected++;
        }
        if (affected > 0) {
            String modeName = switch (mode) {
                case DriveAirplaneGoal.AIR_MODE_CAP -> "CAP (Air Only)";
                case DriveAirplaneGoal.AIR_MODE_CAS -> "CAS (Ground Only)";
                default -> "Multirole";
            };
            sender.displayClientMessage(
                    Component.literal("Air mode -> " + modeName + " (" + affected + " aircraft)")
                            .withStyle(ChatFormatting.AQUA), true);
        }
    }

    public static void assignCounterBatteryMission(ServerLevel level, VehicleEntity artillery,
                                                   java.util.UUID ownerId, Vec3 targetPos,
                                                   long expiryTick, int salvoCount) {
        setVehicleCrewFireMission(artillery, ownerId, targetPos, expiryTick, salvoCount);
    }

    private static void handleAttackEntityOrder(ServerLevel level, ServerPlayer sender,
                                                int[] unitIds, int targetEntityId) {
        if (targetEntityId < 0) return;
        Entity rawTarget = level.getEntity(targetEntityId);
        if (rawTarget == null || !rawTarget.isAlive()) return;
        if (rawTarget instanceof VehicleEntity tv && tv.isWreck()) return;

        net.minecraft.world.entity.LivingEntity livingTarget = null;
        int targetVehId = -1;
        if (rawTarget instanceof net.minecraft.world.entity.LivingEntity le) {
            livingTarget = le;
            if (le.getVehicle() instanceof VehicleEntity tv && !tv.isWreck()) {
                targetVehId = tv.getId();
            }
        } else if (rawTarget instanceof VehicleEntity tv) {
            targetVehId = tv.getId();
            if (tv.getFirstPassenger() instanceof net.minecraft.world.entity.LivingEntity driver && driver.isAlive()) {
                livingTarget = driver;
            } else {
                for (Entity p : tv.getPassengers()) {
                    if (p instanceof net.minecraft.world.entity.LivingEntity le && le.isAlive()) {
                        livingTarget = le;
                        break;
                    }
                }
            }
        }

        int affected = 0;
        Set<Integer> seenVehicles = new HashSet<>();
        for (int unitId : unitIds) {
            Entity e = level.getEntity(unitId);
            if (!(e instanceof Mob mob) || !mob.isAlive() || !UnitCrewAdapter.isCrewCapable(mob)) continue;
            if (!UnitCrewAdapter.isSameOwnerOrSquad(mob, sender)) continue;
            if (mob == rawTarget || mob == livingTarget) continue;

            VehicleEntity mounted = mob.getVehicle() instanceof VehicleEntity v ? v : null;
            VehicleEntity ucav = mounted == null ? UcavSupport.resolveClaimedUcav(mob) : null;
            VehicleEntity activeVeh = mounted != null ? mounted : ucav;
            if (activeVeh != null) {
                if (activeVeh == rawTarget || (targetVehId >= 0 && activeVeh.getId() == targetVehId)) {
                    continue;
                }
                if (!seenVehicles.add(activeVeh.getId())) continue;
                Mob driver = mounted != null
                        ? (activeVeh.getFirstPassenger() instanceof Mob d ? d : mob)
                        : mob;
                clearCrewDutyAndMission(level, activeVeh, driver, sender);
                BoardVehicleGoal.clearParkDepot(driver);
                BoardVehicleGoal.clearParkFieldSpot(driver);
                if (HullClassifier.isAirplaneHull(activeVeh)) {
                    if (activeVeh.onGround() || DriveAirplaneGoal.isPlaneParked(driver)) {
                        DriveAirplaneGoal.orderTakeoff(driver);
                    } else {
                        DriveAirplaneGoal.clearPlaneOrders(driver);
                    }
                } else if (HullClassifier.isHelicopterHull(activeVeh)) {
                    if (activeVeh.onGround() || DriveHelicopterGoal.isHeliParked(driver)) {
                        DriveHelicopterGoal.orderTakeoff(driver);
                    } else {
                        DriveHelicopterGoal.clearHeliOrders(driver);
                    }
                }
                Entity lockEnt = targetVehId >= 0 && rawTarget instanceof VehicleEntity
                        ? rawTarget
                        : (livingTarget != null && livingTarget.getVehicle() instanceof VehicleEntity lv
                                ? lv : rawTarget);
                if (mounted != null) {
                    boolean isArty = HullClassifier.roleOf(activeVeh) == HullClassifier.Role.ARTILLERY
                            || UltimaRatioCompat.isTriomphant(activeVeh);
                    boolean isPlane = HullClassifier.isAirplaneHull(activeVeh);
                    for (Entity p : activeVeh.getPassengers()) {
                        if (p instanceof PmcUnitEntity crewPmc && UnitCrewAdapter.isSameOwnerOrSquad(crewPmc, sender)) {
                            applyDesignatedAttack(crewPmc, livingTarget, targetVehId);
                        }
                    }
                    if (isArty || isPlane) {
                        long expiry = level.getGameTime() + 20L * 180L;
                        setVehicleCrewEntityFireMission(activeVeh, sender.getUUID(), lockEnt, expiry,
                                0, 0, 0, 0, 0);
                        if (isArty) {
                            ArtillerySupportTracker.trackActive(level, driver.getUUID(),
                                    activeVeh.blockPosition(), lockEnt.blockPosition());
                        }
                    }
                } else if (driver instanceof PmcUnitEntity opPmc) {
                    applyDesignatedAttack(opPmc, livingTarget, targetVehId);
                    long expiry = level.getGameTime() + 20L * 180L;
                    MortarSupport.setEntityFireMission(driver, lockEnt, expiry, 0, 0, 0, 0, 0);
                }
                affected++;
                continue;
            }

            if (mob instanceof PmcUnitEntity pmc && MortarSupport.hasClaim(mob)) {
                applyDesignatedAttack(pmc, livingTarget, targetVehId);
                Entity lockEnt = livingTarget != null && livingTarget.getVehicle() instanceof VehicleEntity lv
                        ? lv : rawTarget;
                long expiry = level.getGameTime() + 20L * 180L;
                MortarSupport.setEntityFireMission(mob, lockEnt, expiry, 0, 0, 0, 0, 0);
                ArtillerySupportTracker.trackActive(level, mob.getUUID(),
                        mob.blockPosition(), lockEnt.blockPosition());
                affected++;
                continue;
            }

            if (mob instanceof PmcUnitEntity pmc && livingTarget != null) {
                applyDesignatedAttack(pmc, livingTarget, targetVehId);
                affected++;
            } else if (mob instanceof PmcUnitEntity pmc && targetVehId >= 0) {
                pmc.getPersistentData().putInt(
                        com.poseidon.sem_classsystem.compat.TurretAllyCompat.NBT_ATTACK_VEHICLE_ID, targetVehId);
                affected++;
            }
        }

        if (affected > 0) {
            String label = rawTarget.getDisplayName().getString();
            sender.displayClientMessage(
                    Component.literal("Attack order -> " + label + " (" + affected + ")").withStyle(ChatFormatting.RED),
                    true);
        }
    }

    private static void applyDesignatedAttack(PmcUnitEntity pmc,
                                              @Nullable net.minecraft.world.entity.LivingEntity livingTarget,
                                              int targetVehId) {
        if (livingTarget != null) {
            pmc.setAttackTargetId(livingTarget.getId());
            pmc.setOrder(net.nekoyuni.SimpleEnemyMod.entity.ai.orders.OrderType.ATTACK_THAT_TARGET);
            pmc.setTarget(livingTarget);
        } else {
            pmc.setOrder(net.nekoyuni.SimpleEnemyMod.entity.ai.orders.OrderType.FREE_FIRE);
        }
        if (targetVehId >= 0) {
            pmc.getPersistentData().putInt(
                    com.poseidon.sem_classsystem.compat.TurretAllyCompat.NBT_ATTACK_VEHICLE_ID, targetVehId);
        } else {
            pmc.getPersistentData().remove(
                    com.poseidon.sem_classsystem.compat.TurretAllyCompat.NBT_ATTACK_VEHICLE_ID);
        }
    }

    private static void clearCrewDutyAndMission(ServerLevel level, VehicleEntity veh, Mob driver, ServerPlayer sender) {
        clearVehicleCrewFireMission(veh, sender);
        for (Entity p : veh.getPassengers()) {
            if (p instanceof PmcUnitEntity pmc && UnitCrewAdapter.isSameOwnerOrSquad(pmc, sender)) {
                int duty = com.poseidon.sem_classsystem.entity.ai.UnitChunkDutyGoal.dutyOf(pmc);
                if (duty != 0) {
                    com.poseidon.sem_classsystem.entity.ai.UnitChunkDutyGoal.clear(pmc);
                    com.poseidon.sem_classsystem.event.GuardPostEvents.onPostDutyCleared(pmc, duty);
                }
            }
        }
        if (driver instanceof PmcUnitEntity pmc) {
            int duty = com.poseidon.sem_classsystem.entity.ai.UnitChunkDutyGoal.dutyOf(pmc);
            if (duty != 0) {
                com.poseidon.sem_classsystem.entity.ai.UnitChunkDutyGoal.clear(pmc);
                com.poseidon.sem_classsystem.event.GuardPostEvents.onPostDutyCleared(pmc, duty);
            }
        }
    }

    private static boolean isDepotPadFree(ServerLevel level, BlockPos pad, VehicleEntity self, Set<BlockPos> reserved) {
        if (reserved.contains(pad)) return false;
        if (level.isLoaded(pad)) {
            double r = HullClassifier.isShipHull(self)
                    ? Math.max(10.0D, self.getBbWidth() * 0.55D)
                    : (HullClassifier.isAirplaneHull(self) ? 7.5D : 2.6D);
            AABB box = new AABB(pad).inflate(r, 3.0D, r);
            List<VehicleEntity> blockers = level.getEntitiesOfClass(VehicleEntity.class, box,
                    v -> v != self && v.isAlive() && !v.isWreck());
            if (!blockers.isEmpty()) return false;
        }
        return true;
    }

    private static BlockPos parkFormationPos(BlockPos center, int idx, double spacing) {
        if (idx <= 0) return center;
        double angle = idx * 2.399963229728653D;
        double r = spacing * Math.sqrt(idx);
        return center.offset((int) Math.round(Math.cos(angle) * r), 0, (int) Math.round(Math.sin(angle) * r));
    }

    private static void sendOrderFeedback(ServerPlayer sender, int actionOrdinal, int affected,
                                          int outOfRange, String label, @Nullable BlockPos pos) {
        if (affected > 0) {
            String msg = switch (actionOrdinal) {
                case 0 -> affected + " unit(s) ordered to board " + (label.isEmpty() ? "vehicle" : label);
                case 1 -> affected + " unit(s) ordered to dismount";
                case 2 -> affected + " unit(s) assigned to " + (label.isEmpty() ? "mortar/launcher" : label);
                case 3 -> "Fire mission locked on [" + (pos != null ? pos.getX() + ", " + pos.getZ() : "?")
                        + "] (" + affected + " unit(s))";
                case 4 -> "Fire mission cancelled (" + affected + " unit(s))";
                case 5 -> "Parking & resupplying at [" + label + "]";
                case 6 -> affected + " unit(s) operating " + (label.isEmpty() ? "drone" : label);
                case 7 -> "Drone strike/recon locked on [" + (pos != null ? pos.getX() + ", " + pos.getZ() : "?")
                        + "] (" + affected + " drone(s))";
                case 8 -> "Landing aircraft at [" + label + "]";
                case 9 -> "Aircraft launching / holding station";
                case 10 -> "Parking " + affected + " vehicle(s) at [" + label + "]";
                case 12 -> "Preset HOLD -> " + affected + " vehicle(s)";
                case 13 -> "Preset ESCORT -> " + affected + " vehicle(s) following commander";
                case 14 -> "Preset PATROL -> " + affected + " vehicle(s) around " + label;
                case 15 -> "Preset RTB -> " + affected + " vehicle(s) returning to " + label;
                default -> "";
            };
            if (!msg.isEmpty()) {
                sender.displayClientMessage(Component.literal(msg).withStyle(ChatFormatting.GREEN), true);
            }
        } else if (outOfRange > 0) {
            String err = (actionOrdinal == 5 || actionOrdinal == 15)
                    ? "No free Vehicle Depot / Runway / Pier Pad found within range."
                    : "Target out of range! Increase range in config or move closer.";
            sender.displayClientMessage(
                    Component.literal(err).withStyle(ChatFormatting.RED), true);
        } else if (actionOrdinal == 0) {
            sender.displayClientMessage(
                    Component.literal("No available ground vehicle within 32 blocks.")
                            .withStyle(ChatFormatting.YELLOW), true);
        } else if (actionOrdinal == 2) {
            sender.displayClientMessage(
                    Component.literal("No mortar or Type 63 within 32 blocks.")
                            .withStyle(ChatFormatting.YELLOW), true);
        } else if (actionOrdinal == 6 || actionOrdinal == 7) {
            sender.displayClientMessage(
                    Component.literal("No Drone in unit inventory or within 32 blocks.")
                            .withStyle(ChatFormatting.YELLOW), true);
        }
    }

    @Nullable
    private static VehicleEntity findNearestUnclaimedUcav(ServerLevel level, Mob requester, BlockPos center, double radius) {
        AABB box = new AABB(center).inflate(radius, 16.0D, radius);
        VehicleEntity best = null;
        double bestDistSq = Double.MAX_VALUE;
        for (VehicleEntity v : level.getEntitiesOfClass(VehicleEntity.class, box,
                e -> e.isAlive() && !e.isWreck() && UcavSupport.isUnmannedPlane(e)
                        && !UcavSupport.isClaimedByOther(e, requester))) {
            double dSq = v.distanceToSqr(center.getX() + 0.5D, center.getY(), center.getZ() + 0.5D);
            if (dSq < bestDistSq) {
                bestDistSq = dSq;
                best = v;
            }
        }
        return best;
    }

    @Nullable
    private static DroneEntity findNearestUnclaimedDrone(ServerLevel level, Mob requester, BlockPos center, double radius) {
        AABB box = new AABB(center).inflate(radius, 16.0D, radius);
        DroneEntity best = null;
        double bestDistSq = Double.MAX_VALUE;
        for (DroneEntity d : level.getEntitiesOfClass(DroneEntity.class, box,
                e -> e.isAlive() && !e.isWreck() && !isDroneControlledByOther(level, requester, e))) {
            double dSq = d.distanceToSqr(center.getX() + 0.5D, center.getY(), center.getZ() + 0.5D);
            if (dSq < bestDistSq) {
                bestDistSq = dSq;
                best = d;
            }
        }
        return best;
    }

    private static boolean isDroneControlledByOther(ServerLevel level, Mob requester, DroneEntity drone) {
        if (DroneSupport.isClaimedByOther(drone, requester)) return true;
        String ctrlStr = drone.getEntityData().get(DroneEntity.CONTROLLER);
        if (ctrlStr != null && !ctrlStr.isEmpty() && !"none".equalsIgnoreCase(ctrlStr)) {
            try {
                java.util.UUID.fromString(ctrlStr);
                return true;
            } catch (IllegalArgumentException ignored) {
            }
        }
        return false;
    }

    private static boolean canBoardVehicle(ServerLevel level, Mob requester, VehicleEntity vehicle) {
        java.util.UUID reqOwner = UnitCrewAdapter.getOwnerUuid(requester);
        for (Entity p : vehicle.getPassengers()) {
            if (p instanceof Player pl) {
                if (reqOwner == null || !DepotSavedData.canAccess(level, reqOwner, pl.getUUID())) {
                    return false;
                }
            } else if (p instanceof Mob m) {
                if (UnitCrewAdapter.isHostileFaction(m)) {
                    return false;
                }
                java.util.UUID pOwner = UnitCrewAdapter.getOwnerUuid(m);
                if (pOwner != null && !DepotSavedData.canAccess(level, reqOwner, pOwner)) {
                    return false;
                }
            }
        }
        return true;
    }

    @Nullable
    private static VehicleEntity findNearestBoardableVehicle(ServerLevel level, Mob requester,
                                                             BlockPos center, double radius) {
        boolean canHeli = UnitCrewAdapter.canFlyHelicopters(requester);
        boolean canPlane = UnitCrewAdapter.canFlyAirplanes(requester);
        boolean canGround = UnitCrewAdapter.canUseVehicles(requester);
        AABB box = new AABB(center).inflate(radius, 12.0D, radius);
        VehicleEntity best = null;
        double bestDistSq = Double.MAX_VALUE;
        for (VehicleEntity v : level.getEntitiesOfClass(VehicleEntity.class, box,
                v -> !v.isWreck() && !HullClassifier.isMortar(v) && !HullClassifier.isType63(v)
                        && v.getPassengers().size() < v.getMaxPassengers()
                        && canBoardVehicle(level, requester, v))) {
            boolean isPlane = HullClassifier.isAirplaneHull(v);
            boolean isHeli = HullClassifier.isHelicopterHull(v);
            boolean isGround = HullClassifier.isGroundHull(v);
            boolean isShip = HullClassifier.isShipHull(v);
            if ((isPlane && !canPlane) || (isHeli && !canHeli) || ((isGround || isShip) && !canGround)
                    || (!isPlane && !isHeli && !isGround && !isShip)) continue;
            double dSq = v.distanceToSqr(center.getX() + 0.5D, center.getY(), center.getZ() + 0.5D);
            if (dSq < bestDistSq) {
                bestDistSq = dSq;
                best = v;
            }
        }
        return best;
    }

    @Nullable
    private static VehicleEntity findNearestIndirectLauncher(ServerLevel level, Mob requester,
                                                             BlockPos center, double radius) {
        AABB box = new AABB(center).inflate(radius, 12.0D, radius);
        VehicleEntity best = null;
        double bestDistSq = Double.MAX_VALUE;
        for (VehicleEntity v : level.getEntitiesOfClass(VehicleEntity.class, box,
                e -> e.isAlive() && !e.isWreck()
                        && (e instanceof MortarEntity || e instanceof Type63Entity)
                        && !MortarSupport.isClaimedByOther(e, requester))) {
            double dSq = v.distanceToSqr(center.getX() + 0.5D, center.getY(), center.getZ() + 0.5D);
            if (dSq < bestDistSq) {
                bestDistSq = dSq;
                best = v;
            }
        }
        return best;
    }

    private static boolean isVehicleSpotted(Entity e, ServerPlayer viewer,
                                            List<BlockPos> radars, List<Vec3> reconDrones) {
        if (e.distanceToSqr(viewer) <= 160.0D * 160.0D) return true;
        double radarR = com.poseidon.sem_classsystem.block.CommsRadarBlockEntity.INTEL_RADIUS;
        double radarRSq = radarR * radarR;
        for (BlockPos r : radars) {
            if (e.distanceToSqr(r.getX() + 0.5D, r.getY() + 0.5D, r.getZ() + 0.5D) <= radarRSq) {
                return true;
            }
        }
        for (Vec3 d : reconDrones) {
            if (e.distanceToSqr(d) <= 110.0D * 110.0D) return true;
        }
        return false;
    }

    // Per-tick shared entity snapshot so map marker sync, drone intel, and artillery battery
    // tracking share ONE sweep of level.getAllEntities() instead of 4-5 redundant full sweeps.
    private static final class LevelEntitySnapshot {
        final long gameTime;
        final List<DroneEntity> drones = new ArrayList<>();
        final List<VehicleEntity> vehicles = new ArrayList<>();
        final List<Mob> crewMobs = new ArrayList<>();
        final Map<java.util.UUID, List<Mob>> mortarClaims = new java.util.HashMap<>();

        LevelEntitySnapshot(long gameTime) {
            this.gameTime = gameTime;
        }
    }

    private static final Map<ServerLevel, LevelEntitySnapshot> SNAPSHOT_CACHE = new java.util.IdentityHashMap<>();

    private static LevelEntitySnapshot snapshotOf(ServerLevel level) {
        long now = level.getGameTime();
        LevelEntitySnapshot cur = SNAPSHOT_CACHE.get(level);
        if (cur != null && cur.gameTime == now) {
            return cur;
        }
        LevelEntitySnapshot snap = new LevelEntitySnapshot(now);
        for (Entity e : level.getAllEntities()) {
            if (!e.isAlive()) continue;
            if (e instanceof DroneEntity d) {
                if (!d.isWreck()) snap.drones.add(d);
            } else if (e instanceof VehicleEntity v) {
                if (!v.isWreck()) snap.vehicles.add(v);
            } else if (e instanceof Mob m && UnitCrewAdapter.isCrewCapable(m)) {
                snap.crewMobs.add(m);
                if (MortarSupport.hasClaim(m)) {
                    java.util.UUID claimId = MortarSupport.getClaimUuid(m);
                    if (claimId != null) {
                        snap.mortarClaims.computeIfAbsent(claimId, k -> new ArrayList<>()).add(m);
                    }
                }
            }
        }
        SNAPSHOT_CACHE.put(level, snap);
        return snap;
    }

    public static java.util.List<com.poseidon.sem_classsystem.map.VehicleMarker> collectVehicleMarkers(
            ServerLevel level, ServerPlayer viewer, List<BlockPos> radars, List<Vec3> reconDrones) {
        java.util.List<com.poseidon.sem_classsystem.map.VehicleMarker> out = new java.util.ArrayList<>();
        String dim = level.dimension().location().toString();
        java.util.UUID viewerId = viewer.getUUID();
        LevelEntitySnapshot snap = snapshotOf(level);
        Map<java.util.UUID, List<Mob>> mortarClaims = snap.mortarClaims;
        for (DroneEntity d : snap.drones) {
            if (!d.isAlive() || d.isWreck()) continue;
            Mob pilot = DroneSupport.getAiPilot(d);
            net.minecraft.world.entity.player.Player ctrlPlayer =
                    EntityFindUtil.findPlayer(level, d.getEntityData().get(DroneEntity.CONTROLLER));
            int alleg = 0;
            int[] crewIds = new int[0];
            if (viewer.equals(ctrlPlayer) || (pilot != null && UnitCrewAdapter.isSameOwnerOrSquad(pilot, viewer))) {
                alleg = 1;
                if (pilot != null && UnitCrewAdapter.isSameOwnerOrSquad(pilot, viewer)) {
                    crewIds = new int[]{pilot.getId()};
                }
            } else if ((ctrlPlayer != null && (ctrlPlayer.isAlliedTo(viewer)
                    || DepotSavedData.canAccess(level, viewerId, ctrlPlayer.getUUID())))
                    || (pilot != null && UnitCrewAdapter.isOwned(pilot)
                    && DepotSavedData.canAccess(level, viewerId, UnitCrewAdapter.getOwnerUuid(pilot)))) {
                alleg = 3;
            } else if (ctrlPlayer != null
                    || (pilot != null && (UnitCrewAdapter.isHostileFaction(pilot) || UnitCrewAdapter.isOwned(pilot)))) {
                alleg = 2;
            }
            if (alleg != 1 && alleg != 3 && !isVehicleSpotted(d, viewer, radars, reconDrones)) {
                continue;
            }
            int ammo = d.getAmmo();
            String droneLabel = d.getEntityData().get(DroneEntity.IS_KAMIKAZE)
                    ? "FPV Drone"
                    : (ammo > 0 ? "Bomber Drone (" + ammo + ")" : "Scout Drone");
            float hp = d.getMaxHealth() > 0.0F ? d.getHealth() / d.getMaxHealth() : 1.0F;
            int droneFuel = (d.hasEnergyStorage() && d.getMaxEnergy() > 0)
                    ? net.minecraft.util.Mth.clamp((int) Math.round(100.0D * d.getEnergy() / d.getMaxEnergy()), 0, 100)
                    : -1;
            double dTargetX = Double.NaN;
            double dTargetZ = Double.NaN;
            if (alleg == 1 && pilot != null) {
                Vec3 dMission = DroneSupport.getActiveMission(pilot);
                if (dMission != null) {
                    dTargetX = dMission.x;
                    dTargetZ = dMission.z;
                }
            }
            out.add(new com.poseidon.sem_classsystem.map.VehicleMarker(
                    d.getId(), d.getX(), d.getY(), d.getZ(), dim,
                    "DRONE", droneLabel,
                    (pilot != null || ctrlPlayer != null) ? 1 : 0, 1,
                    false, hp, alleg, crewIds,
                    (float) ClassSystemConfig.sbwDroneMaxRange(),
                    droneFuel, false, "", 0, dTargetX, dTargetZ));
        }
        for (VehicleEntity v : snap.vehicles) {
            if (!v.isAlive() || v.isWreck()) continue;
            boolean isMortar = HullClassifier.isMortar(v) || HullClassifier.isType63(v);
            boolean isHeli = HullClassifier.isHelicopterHull(v);
            boolean isPlane = HullClassifier.isAirplaneHull(v);
            boolean isShip = HullClassifier.isShipHull(v);
            if (!isMortar && !isHeli && !isPlane && !isShip && !HullClassifier.isGroundHull(v)) continue;
            HullClassifier.Role role = HullClassifier.roleOf(v);
            String roleTag = isMortar ? "MORTAR" : switch (role) {
                case TANK -> "TANK";
                case IFV_APC -> "IFV";
                case SPAA -> "SPAA";
                case ARTILLERY -> "ARTY";
                case EMPLACEMENT -> "TOW";
                case ATTACK_HELI, TRANSPORT_HELI -> "HELI";
                case PLANE_ATTACK, PLANE_FIGHTER, PLANE_GUNSHIP, PLANE_TRANSPORT -> "PLANE";
                case SHIP -> UltimaRatioCompat.isTriomphant(v) ? "SSBN" : "SHIP";
                default -> "CAR";
            };
            String label = v.getDisplayName().getString();
            float hpFrac = v.getMaxHealth() > 0.0F ? v.getHealth() / v.getMaxHealth() : 1.0F;
            boolean hasOwn = false;
            boolean hasFriendly = false;
            boolean hasHostile = false;
            java.util.List<Integer> ownedCrew = new java.util.ArrayList<>();
            int crewCount = v.getPassengers().size();
            for (Entity p : v.getPassengers()) {
                if (viewer.equals(p)) {
                    hasOwn = true;
                } else if (p instanceof Mob m && UnitCrewAdapter.isSameOwnerOrSquad(m, viewer)) {
                    hasOwn = true;
                    ownedCrew.add(m.getId());
                } else if ((p instanceof Player pl && (pl.isAlliedTo(viewer)
                        || DepotSavedData.canAccess(level, viewerId, pl.getUUID())))
                        || (p instanceof Mob m && UnitCrewAdapter.isOwned(m)
                        && DepotSavedData.canAccess(level, viewerId, UnitCrewAdapter.getOwnerUuid(m)))
                        || UnitCrewAdapter.isFriendlyNpcFaction(p)) {
                    hasFriendly = true;
                } else if (p instanceof Player || (p instanceof Mob m
                        && (UnitCrewAdapter.isHostileFaction(m) || UnitCrewAdapter.isOwned(m)))) {
                    hasHostile = true;
                }
            }
            if (isPlane && UcavSupport.isUnmannedPlane(v)) {
                Mob ucavOp = UcavSupport.getAiOperator(v);
                if (ucavOp != null) {
                    crewCount = Math.max(crewCount, 1);
                    if (UnitCrewAdapter.isSameOwnerOrSquad(ucavOp, viewer)) {
                        hasOwn = true;
                        ownedCrew.add(ucavOp.getId());
                    } else if (UnitCrewAdapter.isOwned(ucavOp)
                            && DepotSavedData.canAccess(level, viewerId, UnitCrewAdapter.getOwnerUuid(ucavOp))) {
                        hasFriendly = true;
                    } else if (UnitCrewAdapter.isHostileFaction(ucavOp) || UnitCrewAdapter.isOwned(ucavOp)) {
                        hasHostile = true;
                    }
                }
            }
            if (isMortar) {
                List<Mob> claimers = mortarClaims.get(v.getUUID());
                if (claimers != null && !claimers.isEmpty()) {
                    crewCount = Math.max(crewCount, claimers.size());
                    for (Mob m : claimers) {
                        if (UnitCrewAdapter.isSameOwnerOrSquad(m, viewer)) {
                            hasOwn = true;
                            ownedCrew.add(m.getId());
                        } else if (UnitCrewAdapter.isOwned(m)
                                && DepotSavedData.canAccess(level, viewerId, UnitCrewAdapter.getOwnerUuid(m))) {
                            hasFriendly = true;
                        } else if (UnitCrewAdapter.isHostileFaction(m) || UnitCrewAdapter.isOwned(m)) {
                            hasHostile = true;
                        }
                    }
                }
            }
            int crewAlleg = hasOwn ? 1 : (hasFriendly ? 3 : (hasHostile ? 2 : 0));
            if (crewAlleg != 1 && crewAlleg != 3 && !isVehicleSpotted(v, viewer, radars, reconDrones)) {
                continue;
            }
            float maxFireRange = 0.0F;
            if (v instanceof Type63Entity) {
                maxFireRange = (float) ClassSystemConfig.sbwType63MaxRange();
            } else if (v instanceof MortarEntity) {
                maxFireRange = (float) ClassSystemConfig.sbwMortarMaxRange();
            } else if (role == HullClassifier.Role.ARTILLERY) {
                maxFireRange = (float) VehicleWeapons.computeArtilleryMaxRange(v);
            } else if (isPlane) {
                maxFireRange = (float) ClassSystemConfig.sbwPlaneCasRange();
            }
            int[] ownedCrewIds = ownedCrew.stream().mapToInt(Integer::intValue).toArray();
            int fuelPct = (crewAlleg == 1 && v.hasEnergyStorage() && v.getMaxEnergy() > 0)
                    ? net.minecraft.util.Mth.clamp((int) Math.round(100.0D * v.getEnergy() / v.getMaxEnergy()), 0, 100)
                    : -1;
            boolean lowAmmo = crewAlleg == 1 && !isMortar
                    && (isPlane ? (VehicleWeapons.isAircraftWinchester(v) || VehicleWeapons.isVehicleLowAmmo(v))
                            : VehicleWeapons.isVehicleLowAmmo(v));
            String statusTag = (crewAlleg == 1 || crewAlleg == 3)
                    ? VehicleCrewCoordinator.getVehicleStatus(v) : "";
            Mob leadCrew = v.getFirstPassenger() instanceof Mob m ? m
                    : (isPlane && UcavSupport.isUnmannedPlane(v) ? UcavSupport.getAiOperator(v) : null);
            int airMode = (isPlane && crewAlleg == 1 && leadCrew != null)
                    ? DriveAirplaneGoal.getAirMode(leadCrew) : 0;
            double targetX = Double.NaN;
            double targetZ = Double.NaN;
            if (crewAlleg == 1 && leadCrew != null) {
                Entity des = VehicleCrewCoordinator.resolveDesignatedTargetEntity(v, leadCrew);
                if (des == null && leadCrew.getTarget() != null && leadCrew.getTarget().isAlive()) {
                    des = leadCrew.getTarget();
                }
                if (des != null && des.isAlive() && des.level() == level) {
                    targetX = des.getX();
                    targetZ = des.getZ();
                } else {
                    Vec3 fm = MortarSupport.getActiveFireMission(leadCrew);
                    if (fm != null) {
                        targetX = fm.x;
                        targetZ = fm.z;
                    }
                }
            }
            if (crewAlleg == 1 && leadCrew != null) {
                if (lowAmmo) {
                    com.poseidon.sem_classsystem.world.AlertFeed.push(
                            level, viewerId, "low_ammo_" + v.getUUID(), 1200L,
                            "[LOGI] Low ammo / Winchester: " + label);
                }
                if (fuelPct >= 0 && fuelPct <= 15) {
                    com.poseidon.sem_classsystem.world.AlertFeed.push(
                            level, viewerId, "low_fuel_" + v.getUUID(), 1200L,
                            "[LOGI] Low fuel (" + fuelPct + "%): " + label);
                }
            }
            out.add(new com.poseidon.sem_classsystem.map.VehicleMarker(
                    v.getId(),
                    v.getX(), v.getY(), v.getZ(),
                    dim, roleTag, label,
                    crewCount,
                    Math.max(1, v.getMaxPassengers()),
                    isMortar,
                    hpFrac,
                    crewAlleg,
                    ownedCrewIds,
                    maxFireRange,
                    fuelPct,
                    lowAmmo,
                    statusTag,
                    airMode,
                    targetX,
                    targetZ));
        }
        return out;
    }

    public static java.util.List<Vec3> collectOwnedDronePositions(ServerLevel level, java.util.UUID ownerUuid) {
        java.util.List<Vec3> out = new java.util.ArrayList<>();
        for (DroneEntity d : snapshotOf(level).drones) {
            if (!d.isAlive() || d.isWreck()) continue;
            String ctrlStr = d.getEntityData().get(DroneEntity.CONTROLLER);
            if (ctrlStr != null && !ctrlStr.isEmpty() && !"none".equalsIgnoreCase(ctrlStr)) {
                try {
                    java.util.UUID ctrlUuid = java.util.UUID.fromString(ctrlStr);
                    if (DepotSavedData.canAccess(level, ownerUuid, ctrlUuid)) {
                        out.add(d.position());
                        continue;
                    }
                } catch (IllegalArgumentException ignored) {
                }
            }
            Mob pilot = DroneSupport.getAiPilot(d);
            java.util.UUID pilotOwner = pilot != null ? UnitCrewAdapter.getOwnerUuid(pilot) : null;
            if (pilotOwner != null && DepotSavedData.canAccess(level, ownerUuid, pilotOwner)) {
                out.add(d.position());
            }
        }
        return out;
    }

    public static void serviceDepotVehicle(ServerLevel level, BlockPos pos,
                                           VehicleDepotBlockEntity depot, Entity entity) {
        if (!(entity instanceof VehicleEntity v) || !v.isAlive() || v.isWreck()) return;

        java.util.UUID depotOwner = depot.ownerUuid() != null
                ? depot.ownerUuid()
                : DepotSavedData.get(level).ownerOf(level, pos);
        if (depotOwner != null && !DepotSavedData.PUBLIC_OWNER.equals(depotOwner)) {
            if (v.getPassengers().isEmpty()) {
                String lastDriver = v.getLastDriverUUID();
                if (lastDriver != null && !lastDriver.isEmpty()) {
                    try {
                        java.util.UUID lastId = java.util.UUID.fromString(lastDriver);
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
                        java.util.UUID mobOwner = UnitCrewAdapter.getOwnerUuid(m);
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
            if (vehEnergy != null && vehEnergy.canReceive() && vehEnergy.getEnergyStored() < vehEnergy.getMaxEnergyStored()) {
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
        if (!com.poseidon.sem_classsystem.config.ClassSystemConfig.needsEnabled()) return;
        for (Entity p : v.getPassengers()) {
            if (!(p instanceof PmcUnitEntity pmc)
                    || !com.poseidon.sem_classsystem.needs.UnitNeeds.appliesTo(pmc)) {
                continue;
            }
            com.poseidon.sem_classsystem.needs.UnitNeeds.serviceCrewOnDepot(
                    pmc, VehicleDepotBlockEntity.SERVICE_INTERVAL);
            if (com.poseidon.sem_classsystem.needs.UnitNeeds.hunger(pmc) <= 14
                    && (pmc.getTarget() == null || !pmc.getTarget().isAlive())) {
                ItemStack ration = takeDepotFood(depotSources, pmc);
                if (!ration.isEmpty()) {
                    com.poseidon.sem_classsystem.needs.UnitNeeds.feed(pmc, ration);
                }
            }
        }
    }

    private static ItemStack takeDepotFood(List<IItemHandler> depotSources, PmcUnitEntity unit) {
        for (IItemHandler src : depotSources) {
            ItemStack found = extractSafeFoodFromHandler(src, unit);
            if (!found.isEmpty()) return found;
        }
        // Fallback to unit's own storage / carried food if depot has none
        var selfCap = unit.getCapability(ForgeCapabilities.ITEM_HANDLER).resolve();
        if (selfCap.isPresent()) {
            IItemHandler selfInv = selfCap.get();
            for (int i = 0; i < selfInv.getSlots(); i++) {
                if (selfInv.getSlots() >= 18 && (i == 0 || (i >= 2 && i <= 5))) continue;
                ItemStack s = selfInv.getStackInSlot(i);
                if (com.poseidon.sem_classsystem.needs.UnitNeeds.isSafeFood(s, unit)) {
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
            int score = com.poseidon.sem_classsystem.needs.UnitNeeds.foodNutritionScore(s, unit);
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

    private static void setVehicleCrewEntityFireMission(VehicleEntity v, java.util.UUID ownerUuid, Entity target,
                                                        long expiry, int salvoCount,
                                                        int shellMode, int arcMode, int patternMode,
                                                        int airWeaponMode) {
        for (Entity p : v.getPassengers()) {
            if (p instanceof Mob m && m.isAlive() && UnitCrewAdapter.isCrewCapable(m)
                    && ownerUuid.equals(UnitCrewAdapter.getOwnerUuid(m))) {
                MortarSupport.setEntityFireMission(m, target, expiry, salvoCount,
                        shellMode, arcMode, patternMode, airWeaponMode);
            }
        }
    }

    private static void setVehicleCrewFireMission(VehicleEntity v, java.util.UUID ownerUuid, Vec3 missionVec,
                                                  long expiry, int salvoCount) {
        setVehicleCrewFireMission(v, ownerUuid, missionVec, expiry, salvoCount, 0, 0, 0, 0, false);
    }

    private static void setVehicleCrewFireMission(VehicleEntity v, java.util.UUID ownerUuid, Vec3 missionVec,
                                                  long expiry, int salvoCount,
                                                  int shellMode, int arcMode, int patternMode,
                                                  int airWeaponMode, boolean autoY) {
        for (Entity p : v.getPassengers()) {
            if (p instanceof Mob m && m.isAlive() && UnitCrewAdapter.isCrewCapable(m)
                    && ownerUuid.equals(UnitCrewAdapter.getOwnerUuid(m))) {
                MortarSupport.setFireMission(m, missionVec, expiry, salvoCount,
                        shellMode, arcMode, patternMode, airWeaponMode, autoY);
            }
        }
    }

    private static boolean clearVehicleCrewFireMission(VehicleEntity v, ServerPlayer owner) {
        boolean any = false;
        ServerLevel sl = v.level() instanceof ServerLevel s ? s : null;
        for (Entity p : v.getPassengers()) {
            if (p instanceof Mob m && m.isAlive() && UnitCrewAdapter.isCrewCapable(m)
                    && UnitCrewAdapter.isSameOwnerOrSquad(m, owner)) {
                if (MortarSupport.getActiveFireMission(m) != null) {
                    any = true;
                }
                MortarSupport.clearFireMission(m);
                if (sl != null) {
                    ArtillerySupportTracker.untrackActive(sl, m.getUUID());
                }
            }
        }
        return any;
    }

    @Nullable
    private static Mob pickArtilleryRepresentative(VehicleEntity v, java.util.UUID ownerUuid) {
        Mob best = null;
        int bestRank = Integer.MAX_VALUE;
        for (Entity p : v.getPassengers()) {
            if (!(p instanceof Mob m) || !m.isAlive() || !UnitCrewAdapter.isCrewCapable(m)
                    || !UnitCrewAdapter.canUseVehicles(m)
                    || !ownerUuid.equals(UnitCrewAdapter.getOwnerUuid(m))) {
                continue;
            }
            int seat = v.getSeatIndex(m);
            int rank;
            if (seat >= 0 && VehicleWeapons.isCannonSeat(v, seat)) {
                rank = 0;
            } else if (seat >= 0 && VehicleWeapons.seatHasWeapon(v, seat)) {
                rank = 1;
            } else if (seat == 0) {
                rank = 2;
            } else {
                rank = 3;
            }
            if (rank < bestRank) {
                bestRank = rank;
                best = m;
            }
        }
        return best;
    }

    private static boolean artilleryVehicleHasAmmo(VehicleEntity v, java.util.UUID ownerUuid) {
        if (v instanceof SodayoPickUpRocketEntity) {
            return VehicleWeapons.countArtilleryAmmo(v) != 0;
        }
        for (Entity p : v.getPassengers()) {
            if (p instanceof Mob m && m.isAlive() && ownerUuid.equals(UnitCrewAdapter.getOwnerUuid(m))) {
                int seatIdx = v.getSeatIndex(m);
                SeatInfo seat = seatIdx >= 0 ? v.getSeat(seatIdx) : null;
                boolean hasArtillerySlot = false;
                if (seat != null) {
                    for (int w = 0; w < seat.weapons().size(); w++) {
                        int role = VehicleWeapons.classifySlot(v, seatIdx, w);
                        if (role != VehicleWeapons.UNCLASSIFIED && role != VehicleWeapons.WEAPON_MG) {
                            hasArtillerySlot = true;
                            break;
                        }
                    }
                }
                if (hasArtillerySlot && (v.canShoot(m) || v.getAmmoCount(m) > 0)) {
                    return true;
                }
            }
        }
        return false;
    }

    public static void tickArtillerySupport(ServerLevel level) {
        ArtillerySupportTracker.tickLevel(level);
        if (level.getGameTime() % 100L == 0L) {
            LevelEntitySnapshot snap = snapshotOf(level);
            EnemyCommanderCoordinator.tick(level, snap.vehicles, snap.crewMobs);
        }
    }

    public static List<com.poseidon.sem_classsystem.map.DepotPadMarker> collectDepotPadMarkers(
            ServerLevel level, ServerPlayer viewer) {
        java.util.UUID viewerId = viewer.getUUID();
        List<DepotSavedData.PadInfo> entries = DepotSavedData.get(level).allAccessibleEntries(level, viewerId);
        List<com.poseidon.sem_classsystem.map.DepotPadMarker> out = new ArrayList<>(entries.size());
        for (DepotSavedData.PadInfo info : entries) {
            BlockPos pos = info.pos();
            int fuelPct = -1;
            boolean occupied = false;
            if (level.isLoaded(pos)) {
                BlockEntity be = level.getBlockEntity(pos);
                if (be instanceof VehicleDepotBlockEntity depot && depot.maxEnergy() > 0) {
                    fuelPct = net.minecraft.util.Mth.clamp(
                            (int) Math.round(100.0D * depot.energyStored() / depot.maxEnergy()), 0, 100);
                }
                double rad = info.kind() == DepotSavedData.KIND_PIER ? 12.0D
                        : (info.kind() == DepotSavedData.KIND_RUNWAY ? 7.5D : 2.6D);
                occupied = !level.getEntitiesOfClass(VehicleEntity.class,
                        new AABB(pos).inflate(rad, 4.0D, rad),
                        v -> v.isAlive() && !v.isWreck()).isEmpty();
            }
            boolean own = viewerId.equals(info.owner()) || DepotSavedData.PUBLIC_OWNER.equals(info.owner());
            out.add(new com.poseidon.sem_classsystem.map.DepotPadMarker(pos, info.kind(), occupied, fuelPct, own));
        }
        return out;
    }

    private static void handleNavalAndLogiOrders(ServerLevel level, ServerPlayer sender,
                                                 int actionOrdinal, int[] unitIds,
                                                 @Nullable BlockPos targetPos) {
        int affected = 0;
        String detail = "";
        Set<Integer> seen = new HashSet<>();
        for (int unitId : unitIds) {
            Entity e = level.getEntity(unitId);
            if (!(e instanceof Mob mob) || !mob.isAlive() || !UnitCrewAdapter.isCrewCapable(mob)) continue;
            if (!UnitCrewAdapter.isSameOwnerOrSquad(mob, sender)) continue;
            if (!(mob.getVehicle() instanceof VehicleEntity veh) || veh.isWreck()) continue;
            if (!seen.add(veh.getId())) continue;
            Mob driver = veh.getFirstPassenger() instanceof Mob d ? d : mob;
            if (!UnitCrewAdapter.isSameOwnerOrSquad(driver, sender)) continue;

            if (actionOrdinal == 18) { // SHIP_BEACH_ASSAULT
                if (!HullClassifier.isShipHull(veh) || UltimaRatioCompat.isTriomphant(veh) || targetPos == null) continue;
                BoardVehicleGoal.clearParkDepot(driver);
                BoardVehicleGoal.clearParkFieldSpot(driver);
                UnitCrewAdapter.data(driver).putLong(DriveShipGoal.NBT_AMPHIB_DEST, targetPos.asLong());
                detail = targetPos.getX() + ", " + targetPos.getZ();
                affected++;
            } else if (actionOrdinal == 19) { // SUB_TOGGLE_DEPTH
                if (!UltimaRatioCompat.isTriomphant(veh)) continue;
                var tag = UnitCrewAdapter.data(driver);
                boolean nextSurf = !tag.getBoolean(DriveShipGoal.NBT_SUB_SURFACE);
                if (nextSurf) {
                    tag.putBoolean(DriveShipGoal.NBT_SUB_SURFACE, true);
                    detail = "SURFACE";
                } else {
                    tag.remove(DriveShipGoal.NBT_SUB_SURFACE);
                    detail = "DIVE";
                }
                affected++;
            } else if (actionOrdinal == 20) { // TOGGLE_LOGISTICS_MODE
                if (!HullClassifier.isDrivableGroundHull(veh) && !HullClassifier.isShipHull(veh)) continue;
                if (UltimaRatioCompat.isTriomphant(veh)) continue;
                boolean on = LogisticsTruckGoal.toggle(driver);
                detail = on ? "ON" : "OFF";
                affected++;
            }
        }
        if (affected > 0) {
            String msg = switch (actionOrdinal) {
                case 18 -> "Beach assault -> [" + detail + "] (" + affected + " boat(s))";
                case 19 -> "SSBN order -> " + detail + " (" + affected + ")";
                default -> "Logistics Shuttle Mode -> " + detail + " (" + affected + " vehicle(s))";
            };
            sender.displayClientMessage(Component.literal(msg).withStyle(ChatFormatting.AQUA), true);
        }
    }

    public static void syncLoadedBatteries(ServerLevel level) {
        String dim = level.dimension().location().toString();
        com.poseidon.sem_classsystem.world.ArtilleryBatterySavedData data =
                com.poseidon.sem_classsystem.world.ArtilleryBatterySavedData.get(level);
        for (LiveBattery lb : collectLiveBatteries(level, null)) {
            data.upsert(new com.poseidon.sem_classsystem.world.ArtilleryBatterySavedData.BatteryRecord(
                    lb.rep().getUUID(), lb.ownerUuid(), dim, lb.pos(),
                    lb.roleTag(), lb.name(), lb.minRange(), lb.maxRange(), lb.ammoCount(), lb.capabilities()));
        }
    }

    private record LiveBattery(
            Mob rep,
            java.util.UUID ownerUuid,
            BlockPos pos,
            String roleTag,
            String name,
            double minRange,
            double maxRange,
            int ammoCount,
            int loadedRounds,
            int magCapacity,
            boolean readyToFire,
            int capabilities
    ) {}

    private static List<LiveBattery> collectLiveBatteries(ServerLevel level, @Nullable java.util.UUID ownerFilter) {
        List<LiveBattery> out = new ArrayList<>();
        Set<Integer> seenArtilleryVehicles = new HashSet<>();
        for (Mob mob : snapshotOf(level).crewMobs) {
            if (!mob.isAlive()) continue;
            java.util.UUID owner = UnitCrewAdapter.getOwnerUuid(mob);
            if (owner == null || (ownerFilter != null && !ownerFilter.equals(owner))) continue;

            if (mob.getVehicle() instanceof VehicleEntity v && !v.isWreck()
                    && (HullClassifier.roleOf(v) == HullClassifier.Role.ARTILLERY
                    || UltimaRatioCompat.isTriomphant(v))
                    && UnitCrewAdapter.canUseVehicles(mob)) {
                if (!seenArtilleryVehicles.add(v.getId())) continue;
                Mob rep = pickArtilleryRepresentative(v, owner);
                if (rep == null) rep = mob;
                double minR = VehicleWeapons.computeArtilleryMinRange(v);
                double maxR = VehicleWeapons.computeArtilleryMaxRange(v);
                int ammoCount = VehicleWeapons.countArtilleryAmmo(v);
                if (ammoCount == 0 && artilleryVehicleHasAmmo(v, owner)) {
                    ammoCount = 1;
                }
                VehicleWeapons.ArtilleryLoadStatus loadStatus = VehicleWeapons.inspectArtilleryLoadStatus(v, rep);
                int caps = VehicleWeapons.computeRadioCapabilities(v);
                String roleTag = UltimaRatioCompat.isTriomphant(v) ? "SSBN" : "ARTY";
                out.add(new LiveBattery(rep, owner, v.blockPosition(), roleTag,
                        v.getDisplayName().getString(), minR, maxR, ammoCount,
                        loadStatus.loadedRounds(), loadStatus.magCapacity(), loadStatus.readyToFire(), caps));
            } else if (mob.getVehicle() instanceof VehicleEntity v && !v.isWreck()
                    && HullClassifier.isAirplaneHull(v)
                    && v.getSeatIndex(mob) == 0
                    && UnitCrewAdapter.canFlyAirplanes(mob)) {
                if (!seenArtilleryVehicles.add(v.getId())) continue;
                HullClassifier.Role pRole = HullClassifier.roleOf(v);
                String tag = switch (pRole) {
                    case PLANE_GUNSHIP -> "GUNSHIP";
                    case PLANE_TRANSPORT -> "AIRDROP";
                    default -> "CAS";
                };
                double maxR = ClassSystemConfig.sbwPlaneCasRange();
                int caps = VehicleWeapons.computeRadioCapabilities(v);
                if (pRole == HullClassifier.Role.PLANE_TRANSPORT) {
                    int troops = 0;
                    for (Entity p : v.getPassengers()) {
                        if (p != mob && p instanceof Mob m && m.isAlive()
                                && UnitCrewAdapter.isCrewCapable(m) && !VehicleWeapons.controlsVehicleWeapon(m)) {
                            troops++;
                        }
                    }
                    int cap = Math.max(1, v.getMaxPassengers() - 1);
                    out.add(new LiveBattery(mob, owner, v.blockPosition(), tag,
                            v.getDisplayName().getString(), 45.0D, maxR, troops, troops, cap, troops > 0, caps));
                } else {
                    int ammoCount = VehicleWeapons.isTom6(v)
                            ? (VehicleWeapons.tom6HasMelon(v) ? 1 : 0)
                            : VehicleWeapons.countArtilleryAmmo(v);
                    boolean ready = !VehicleWeapons.isVehicleLowAmmo(v)
                            && (!VehicleWeapons.isTom6(v) || VehicleWeapons.tom6HasMelon(v));
                    out.add(new LiveBattery(mob, owner, v.blockPosition(), tag,
                            v.getDisplayName().getString(), 45.0D, maxR, ammoCount,
                            ready ? 1 : 0, 1, ready, caps));
                }
            } else if (UnitCrewAdapter.canFlyAirplanes(mob) && UcavSupport.hasClaim(mob)) {
                VehicleEntity ucav = UcavSupport.resolveClaimedUcav(mob);
                if (ucav != null && ucav.isAlive() && !ucav.isWreck() && seenArtilleryVehicles.add(ucav.getId())) {
                    double maxR = ClassSystemConfig.sbwPlaneCasRange();
                    int ammoCount = VehicleWeapons.countArtilleryAmmo(ucav);
                    boolean ready = !VehicleWeapons.isVehicleLowAmmo(ucav);
                    int caps = VehicleWeapons.computeRadioCapabilities(ucav);
                    out.add(new LiveBattery(mob, owner, ucav.blockPosition(), "UCAV",
                            ucav.getDisplayName().getString(), 45.0D, maxR, ammoCount,
                            ready ? 1 : 0, 1, ready, caps));
                }
            } else if (UnitCrewAdapter.canUseMortars(mob) && MortarSupport.hasClaim(mob)) {
                Type63Entity t63 = MortarSupport.resolveClaimedType63(mob);
                if (t63 != null && t63.isAlive()) {
                    double maxR = ClassSystemConfig.sbwType63MaxRange();
                    int loaded = 0;
                    for (ItemStack s : t63.getItems()) {
                        if (!s.isEmpty()) loaded += s.getCount();
                    }
                    int reserve = MortarSupport.countMediumRockets(mob, t63);
                    int ammoCount = reserve < 0 ? -1 : (loaded + reserve);
                    int cap = Math.max(1, t63.getItems().size());
                    boolean ready = loaded > 0 && getType63Cooldown(t63) <= 0;
                    int caps = com.poseidon.sem_classsystem.world.ArtilleryBatterySavedData.defaultCapsForRole("TYPE-63");
                    out.add(new LiveBattery(mob, owner, t63.blockPosition(), "TYPE-63",
                            mob.getDisplayName().getString(), 28.0D, maxR, ammoCount,
                            loaded, cap, ready, caps));
                    continue;
                }
                MortarEntity mortar = MortarSupport.resolveClaimedMortar(mob);
                if (mortar != null && mortar.isAlive()) {
                    double maxR = ClassSystemConfig.sbwMortarMaxRange();
                    IItemHandler tubeInv = mortar.getCapability(ForgeCapabilities.ITEM_HANDLER).resolve().orElse(null);
                    int inTube = tubeInv != null ? tubeInv.getStackInSlot(MortarSupport.TUBE_SLOT).getCount() : 0;
                    int reserve = MortarSupport.countShells(mob, mortar);
                    int ammoCount = reserve < 0 ? -1 : (inTube + reserve);
                    boolean firingNow = mortar.getEntityData().get(MortarEntity.FIRE_TIME) != 0;
                    int caps = com.poseidon.sem_classsystem.world.ArtilleryBatterySavedData.defaultCapsForRole("MORTAR");
                    out.add(new LiveBattery(mob, owner, mortar.blockPosition(), "MORTAR",
                            mob.getDisplayName().getString(), 28.0D, maxR, ammoCount,
                            inTube, 1, inTube > 0 && !firingNow, caps));
                }
            }
        }
        return out;
    }

    public static java.util.List<com.poseidon.sem_classsystem.network.PacketOpenArtilleryRadio.BatteryEntry> collectArtilleryBatteries(ServerPlayer player) {
        java.util.List<com.poseidon.sem_classsystem.network.PacketOpenArtilleryRadio.BatteryEntry> out = new java.util.ArrayList<>();
        if (!(player.level() instanceof ServerLevel level)) return out;
        String dim = level.dimension().location().toString();
        com.poseidon.sem_classsystem.world.ArtilleryBatterySavedData data =
                com.poseidon.sem_classsystem.world.ArtilleryBatterySavedData.get(level);

        Set<java.util.UUID> liveUuids = new HashSet<>();
        for (LiveBattery lb : collectLiveBatteries(level, player.getUUID())) {
            liveUuids.add(lb.rep().getUUID());
            data.upsert(new com.poseidon.sem_classsystem.world.ArtilleryBatterySavedData.BatteryRecord(
                    lb.rep().getUUID(), lb.ownerUuid(), dim, lb.pos(),
                    lb.roleTag(), lb.name(), lb.minRange(), lb.maxRange(), lb.ammoCount(), lb.capabilities()));
            double dist = Math.sqrt(lb.pos().distSqr(player.blockPosition()));
            out.add(new com.poseidon.sem_classsystem.network.PacketOpenArtilleryRadio.BatteryEntry(
                    lb.rep().getId(), lb.rep().getUUID(), lb.roleTag(), lb.name(),
                    dist, lb.maxRange(), lb.ammoCount(),
                    lb.loadedRounds(), lb.magCapacity(), lb.readyToFire(), lb.capabilities()));
        }

        // Also surface owned batteries currently in unloaded chunks and wake them up
        for (var rec : data.forOwnerInDim(player.getUUID(), dim)) {
            if (liveUuids.contains(rec.unitUuid())) continue;
            if (level.isPositionEntityTicking(rec.pos())) {
                data.remove(rec.unitUuid());
                continue;
            }
            ArtillerySupportTracker.keepAreaEntityTicking(level, rec.pos());
            double dist = Math.sqrt(rec.pos().distSqr(player.blockPosition()));
            out.add(new com.poseidon.sem_classsystem.network.PacketOpenArtilleryRadio.BatteryEntry(
                    -1, rec.unitUuid(), rec.roleTag(), rec.name(),
                    dist, rec.maxRange(), rec.lastAmmo(),
                    -1, 0, false, rec.capabilities()));
        }

        out.sort(java.util.Comparator.comparingDouble(
                com.poseidon.sem_classsystem.network.PacketOpenArtilleryRadio.BatteryEntry::distance));
        return out;
    }

    // Collects live lockable targets (vehicles first, then notable enemy/allied units) within 1200m
    // for the Radio UI's [LOCK TARGET] mode. Excludes the player's own vehicles & units.
    public static java.util.List<com.poseidon.sem_classsystem.network.PacketOpenArtilleryRadio.TargetEntry> collectRadioTargets(ServerPlayer player) {
        java.util.List<com.poseidon.sem_classsystem.network.PacketOpenArtilleryRadio.TargetEntry> out = new java.util.ArrayList<>();
        if (!(player.level() instanceof ServerLevel level)) return out;
        java.util.UUID me = player.getUUID();
        Vec3 origin = player.position();
        double maxRangeSq = 1200.0D * 1200.0D;
        Set<Integer> listedVehicleIds = new HashSet<>();

        for (Entity e : level.getAllEntities()) {
            if (e == null || !e.isAlive() || e == player) continue;
            double dSq = e.distanceToSqr(origin);
            if (dSq > maxRangeSq) continue;

            if (e instanceof VehicleEntity v && !v.isWreck()) {
                boolean ownVeh = false;
                for (Entity p : v.getPassengers()) {
                    if (p == player || (p instanceof Mob m && me.equals(UnitCrewAdapter.getOwnerUuid(m)))) {
                        ownVeh = true;
                        break;
                    }
                }
                if (ownVeh) continue;
                Mob ucavOp = UcavSupport.getAiOperator(v);
                if (ucavOp != null && me.equals(UnitCrewAdapter.getOwnerUuid(ucavOp))) continue;

                listedVehicleIds.add(v.getId());
                HullClassifier.Role r = HullClassifier.roleOf(v);
                String tag = HullClassifier.isAirplaneHull(v) ? "AIR"
                        : (HullClassifier.isHelicopterHull(v) ? "HELI"
                        : (UltimaRatioCompat.isTriomphant(v) ? "SSBN"
                        : (r == HullClassifier.Role.ARTILLERY ? "ARTY"
                        : (HullClassifier.isAirDefense(v) ? "AA" : "VEH"))));
                boolean allied = SbwAllyCompat.isFriendlyForSbw(player, v);
                BlockPos bp = v.blockPosition();
                out.add(new com.poseidon.sem_classsystem.network.PacketOpenArtilleryRadio.TargetEntry(
                        v.getId(), v.getUUID(), tag, v.getDisplayName().getString(),
                        bp.getX(), bp.getY(), bp.getZ(), Math.sqrt(dSq), allied));
            }
        }

        for (Entity e : level.getAllEntities()) {
            if (!(e instanceof net.minecraft.world.entity.LivingEntity le) || !le.isAlive() || le == player) continue;
            if (le.getVehicle() instanceof VehicleEntity v && listedVehicleIds.contains(v.getId())) continue;
            if (le instanceof Mob m && me.equals(UnitCrewAdapter.getOwnerUuid(m))) continue;
            if (!(le instanceof net.nekoyuni.SimpleEnemyMod.entity.unit.AbstractUnit
                    || le instanceof com.poseidon.sem_classsystem.entity.VdfUnitEntity
                    || le instanceof net.minecraft.world.entity.boss.enderdragon.EnderDragon
                    || le instanceof net.minecraft.world.entity.boss.wither.WitherBoss)) {
                continue;
            }
            double dSq = le.distanceToSqr(origin);
            if (dSq > maxRangeSq) continue;
            boolean allied = com.poseidon.sem_classsystem.compat.TurretAllyCompat.isFriendlyToOwner(
                    level, me, player.getTeam(), le);
            BlockPos bp = le.blockPosition();
            out.add(new com.poseidon.sem_classsystem.network.PacketOpenArtilleryRadio.TargetEntry(
                    le.getId(), le.getUUID(), "UNIT", le.getDisplayName().getString(),
                    bp.getX(), bp.getY(), bp.getZ(), Math.sqrt(dSq), allied));
        }

        // Prioritize vehicles (AIR/HELI/VEH/ARTY/AA) before infantry, then sort by nearest distance
        out.sort((a, b) -> {
            boolean av = !"UNIT".equals(a.tag());
            boolean bv = !"UNIT".equals(b.tag());
            if (av != bv) return av ? -1 : 1;
            return Double.compare(a.distance(), b.distance());
        });
        if (out.size() > 64) {
            return new java.util.ArrayList<>(out.subList(0, 64));
        }
        return out;
    }

    @Nullable
    private static Mob resolveBatteryMob(ServerLevel level, int unitId, @Nullable java.util.UUID unitUuid) {
        if (unitUuid != null && level.getEntity(unitUuid) instanceof Mob m) {
            return m;
        }
        if (unitId >= 0 && level.getEntity(unitId) instanceof Mob m) {
            return m;
        }
        return null;
    }

    // Returns 1 = firing, 0 = invalid/not battery, -2 = out of range
    static int applyRadioFireMissionLoaded(ServerLevel level, java.util.UUID ownerUuid, Mob mob,
                                           BlockPos targetPos, int rounds,
                                           int shellMode, int arcMode, int patternMode,
                                           int airWeaponMode, boolean autoY) {
        if (!mob.isAlive() || !ownerUuid.equals(UnitCrewAdapter.getOwnerUuid(mob))) return 0;
        double maxR = -1.0D;
        double minR = 28.0D;
        Vec3 origin = mob.position();
        BlockPos originBlock = mob.blockPosition();
        VehicleEntity artyVehicle = null;
        VehicleEntity airVehicle = null;
        if (mob.getVehicle() instanceof VehicleEntity v && !v.isWreck()
                && (HullClassifier.roleOf(v) == HullClassifier.Role.ARTILLERY
                || UltimaRatioCompat.isTriomphant(v))) {
            artyVehicle = v;
            maxR = VehicleWeapons.computeArtilleryMaxRange(v);
            minR = VehicleWeapons.computeArtilleryMinRange(v);
            origin = v.position();
            originBlock = v.blockPosition();
        } else if (mob.getVehicle() instanceof VehicleEntity v && !v.isWreck()
                && HullClassifier.isAirplaneHull(v) && UnitCrewAdapter.canFlyAirplanes(mob)) {
            airVehicle = v;
            maxR = ClassSystemConfig.sbwPlaneCasRange();
            minR = 45.0D;
            origin = v.position();
            originBlock = v.blockPosition();
        } else if (UnitCrewAdapter.canFlyAirplanes(mob) && UcavSupport.hasClaim(mob)) {
            VehicleEntity ucav = UcavSupport.resolveClaimedUcav(mob);
            if (ucav != null) {
                airVehicle = ucav;
                maxR = ClassSystemConfig.sbwPlaneCasRange();
                minR = 45.0D;
                origin = ucav.position();
                originBlock = ucav.blockPosition();
            }
        } else if (MortarSupport.hasClaim(mob)) {
            Type63Entity t63 = MortarSupport.resolveClaimedType63(mob);
            if (t63 != null) {
                maxR = ClassSystemConfig.sbwType63MaxRange();
                origin = t63.position();
                originBlock = t63.blockPosition();
            } else {
                MortarEntity mortar = MortarSupport.resolveClaimedMortar(mob);
                if (mortar != null) {
                    maxR = ClassSystemConfig.sbwMortarMaxRange();
                    origin = mortar.position();
                    originBlock = mortar.blockPosition();
                }
            }
        }
        if (maxR < 0.0D) return 0;
        Vec3 aimVec = Vec3.atCenterOf(targetPos);
        double distSq = origin.distanceToSqr(aimVec);
        // Planes & UCAVs can fly to the target instead of rejecting as out of range
        if (airVehicle == null && (distSq > maxR * maxR || distSq < minR * minR)) {
            return -2;
        }
        long durationSec = rounds > 0 ? Math.min(900L, Math.max(60L, rounds * 8L)) : 60L;
        if (airVehicle != null) {
            long travelSec = (long) Math.ceil(Math.sqrt(distSq) / 25.0D) + 60L;
            durationSec = Math.min(900L, Math.max(durationSec, travelSec));
        }
        long expiry = level.getGameTime() + 20L * durationSec;
        if (artyVehicle != null) {
            setVehicleCrewFireMission(artyVehicle, ownerUuid, aimVec, expiry, rounds,
                    shellMode, arcMode, patternMode, airWeaponMode, autoY);
        } else if (airVehicle != null) {
            if (mob.getVehicle() == airVehicle) {
                setVehicleCrewFireMission(airVehicle, ownerUuid, aimVec, expiry, rounds,
                        shellMode, arcMode, patternMode, airWeaponMode, autoY);
            } else {
                MortarSupport.setFireMission(mob, aimVec, expiry, rounds,
                        shellMode, arcMode, patternMode, airWeaponMode, autoY);
            }
            BoardVehicleGoal.clearParkDepot(mob);
            if (airVehicle.onGround() || DriveAirplaneGoal.isPlaneParked(mob)) {
                DriveAirplaneGoal.orderTakeoff(mob);
            }
        } else {
            MortarSupport.setFireMission(mob, aimVec, expiry, rounds,
                    shellMode, arcMode, patternMode, airWeaponMode, autoY);
        }
        ArtillerySupportTracker.trackActive(level, mob.getUUID(), originBlock, targetPos);
        return 1;
    }

    public static boolean orderArtilleryRadioFire(ServerPlayer player, int selectedUnitId,
                                                  @Nullable java.util.UUID selectedUuid,
                                                  java.util.List<java.util.UUID> selectedUuids,
                                                  BlockPos targetPos,
                                                  int salvoCount, int shellMode, int arcMode,
                                                  int patternMode, int airWeaponMode, boolean autoY) {
        if (!(player.level() instanceof ServerLevel level)) return false;
        String dim = level.dimension().location().toString();
        Vec3 aimVec = Vec3.atCenterOf(targetPos);
        int rounds = Math.max(0, Math.min(999, salvoCount));
        int fired = 0;
        int waking = 0;
        int outOfRange = 0;

        record TargetRef(int id, @Nullable java.util.UUID uuid) {}
        java.util.List<TargetRef> targets = new java.util.ArrayList<>();
        if (selectedUuids != null && !selectedUuids.isEmpty()) {
            for (java.util.UUID u : selectedUuids) {
                if (u != null) targets.add(new TargetRef(-1, u));
            }
        } else if (selectedUnitId == com.poseidon.sem_classsystem.network.PacketArtilleryRadioAction.ALL_IN_RANGE) {
            for (var entry : collectArtilleryBatteries(player)) {
                targets.add(new TargetRef(entry.unitId(), entry.unitUuid()));
            }
        } else {
            targets.add(new TargetRef(selectedUnitId, selectedUuid));
        }

        com.poseidon.sem_classsystem.world.ArtilleryBatterySavedData data =
                com.poseidon.sem_classsystem.world.ArtilleryBatterySavedData.get(level);
        Set<Integer> seenVehicles = new HashSet<>();
        for (TargetRef ref : targets) {
            Mob mob = resolveBatteryMob(level, ref.id(), ref.uuid());
            if (mob != null) {
                if (mob.getVehicle() instanceof VehicleEntity v && !seenVehicles.add(v.getId())) {
                    continue;
                }
                int res = applyRadioFireMissionLoaded(level, player.getUUID(), mob, targetPos, rounds,
                        shellMode, arcMode, patternMode, airWeaponMode, autoY);
                if (res == 1) fired++;
                else if (res == -2) outOfRange++;
                continue;
            }
            if (ref.uuid() != null) {
                var rec = data.get(ref.uuid());
                if (rec != null && player.getUUID().equals(rec.ownerUuid()) && dim.equals(rec.dimension())) {
                    String role = rec.roleTag();
                    boolean isAir = "CAS".equals(role) || "GUNSHIP".equals(role)
                            || "AIRDROP".equals(role) || "UCAV".equals(role);
                    double minR = rec.minRange();
                    double distSq = Vec3.atCenterOf(rec.pos()).distanceToSqr(aimVec);
                    if (!isAir && (distSq > rec.maxRange() * rec.maxRange() || distSq < minR * minR)) {
                        outOfRange++;
                        continue;
                    }
                    ArtillerySupportTracker.queuePending(level, player.getUUID(), rec, targetPos, rounds,
                            shellMode, arcMode, patternMode, airWeaponMode, autoY);
                    waking++;
                }
            }
        }

        if (fired > 0 || waking > 0) {
            String salvoTag = rounds > 0 ? (" (" + rounds + " rds)") : "";
            String status = fired > 0
                    ? (fired + " battery(s) firing" + (waking > 0 ? (", " + waking + " waking") : ""))
                    : ("waking " + waking + " distant battery(s)");
            player.displayClientMessage(Component.literal(String.format(
                            "Artillery Fire Mission [%d, %d] -> %s%s!",
                            targetPos.getX(), targetPos.getZ(), status, salvoTag))
                    .withStyle(ChatFormatting.GOLD), true);
            return true;
        }
        if (outOfRange > 0) {
            String rangeHint = "Target outside battery min/max range!";
            if (targets.size() == 1) {
                Mob single = resolveBatteryMob(level, targets.get(0).id(), targets.get(0).uuid());
                if (single != null && single.getVehicle() instanceof VehicleEntity v
                        && HullClassifier.roleOf(v) == HullClassifier.Role.ARTILLERY) {
                    int dist = (int) Math.round(Math.sqrt(v.position().distanceToSqr(aimVec)));
                    int minI = (int) Math.round(VehicleWeapons.computeArtilleryMinRange(v));
                    int maxI = (int) Math.round(VehicleWeapons.computeArtilleryMaxRange(v));
                    rangeHint = String.format("Target at %dm outside %s range (%dm–%dm)!",
                            dist, v.getDisplayName().getString(), minI, maxI);
                }
            }
            player.displayClientMessage(Component.literal(rangeHint)
                    .withStyle(ChatFormatting.YELLOW), true);
        } else {
            player.displayClientMessage(Component.literal("Tuned artillery battery not found — Sneak+Use to re-select.")
                    .withStyle(ChatFormatting.RED), true);
        }
        return false;
    }

    public static boolean orderArtilleryRadioFireEntity(ServerPlayer player, int selectedUnitId,
                                                        @Nullable java.util.UUID selectedUuid,
                                                        java.util.List<java.util.UUID> selectedUuids,
                                                        int targetEntityId, @Nullable java.util.UUID targetEntityUuid,
                                                        int salvoCount, int shellMode, int arcMode,
                                                        int patternMode, int airWeaponMode) {
        if (!(player.level() instanceof ServerLevel level)) return false;
        Entity rawTarget = targetEntityUuid != null ? level.getEntity(targetEntityUuid) : null;
        if (rawTarget == null && targetEntityId >= 0) {
            rawTarget = level.getEntity(targetEntityId);
        }
        if (rawTarget == null || !rawTarget.isAlive()
                || (rawTarget instanceof VehicleEntity tv && tv.isWreck())) {
            player.displayClientMessage(Component.literal("Locked target is no longer valid.")
                    .withStyle(ChatFormatting.RED), true);
            return false;
        }

        net.minecraft.world.entity.LivingEntity livingTarget = null;
        int targetVehId = -1;
        if (rawTarget instanceof net.minecraft.world.entity.LivingEntity le) {
            livingTarget = le;
            if (le.getVehicle() instanceof VehicleEntity tv && !tv.isWreck()) {
                targetVehId = tv.getId();
            }
        } else if (rawTarget instanceof VehicleEntity tv) {
            targetVehId = tv.getId();
            if (tv.getFirstPassenger() instanceof net.minecraft.world.entity.LivingEntity drv && drv.isAlive()) {
                livingTarget = drv;
            } else {
                for (Entity p : tv.getPassengers()) {
                    if (p instanceof net.minecraft.world.entity.LivingEntity le && le.isAlive()) {
                        livingTarget = le;
                        break;
                    }
                }
            }
        }
        Entity lockEnt = (rawTarget instanceof VehicleEntity)
                ? rawTarget
                : (livingTarget != null && livingTarget.getVehicle() instanceof VehicleEntity lv ? lv : rawTarget);

        record TargetRef(int id, @Nullable java.util.UUID uuid) {}
        java.util.List<TargetRef> batteries = new java.util.ArrayList<>();
        if (selectedUuids != null && !selectedUuids.isEmpty()) {
            for (java.util.UUID u : selectedUuids) {
                if (u != null) batteries.add(new TargetRef(-1, u));
            }
        } else if (selectedUnitId == com.poseidon.sem_classsystem.network.PacketArtilleryRadioAction.ALL_IN_RANGE) {
            for (var entry : collectArtilleryBatteries(player)) {
                batteries.add(new TargetRef(entry.unitId(), entry.unitUuid()));
            }
        } else {
            batteries.add(new TargetRef(selectedUnitId, selectedUuid));
        }

        int rounds = Math.max(0, Math.min(999, salvoCount));
        int locked = 0;
        int outOfRange = 0;
        Set<Integer> seenVehicles = new HashSet<>();
        BlockPos targetBlock = lockEnt.blockPosition();
        Vec3 targetPos = lockEnt.getBoundingBox().getCenter();

        for (TargetRef ref : batteries) {
            Mob mob = resolveBatteryMob(level, ref.id(), ref.uuid());
            if (mob == null || !mob.isAlive() || !player.getUUID().equals(UnitCrewAdapter.getOwnerUuid(mob))) {
                continue;
            }
            VehicleEntity mounted = mob.getVehicle() instanceof VehicleEntity v && !v.isWreck() ? v : null;
            VehicleEntity ucav = mounted == null ? UcavSupport.resolveClaimedUcav(mob) : null;
            VehicleEntity activeVeh = mounted != null ? mounted : ucav;
            if (activeVeh != null) {
                if (activeVeh == lockEnt || !seenVehicles.add(activeVeh.getId())) continue;
                boolean isAir = HullClassifier.isAirplaneHull(activeVeh);
                boolean isArty = HullClassifier.roleOf(activeVeh) == HullClassifier.Role.ARTILLERY
                        || UltimaRatioCompat.isTriomphant(activeVeh);
                if (!isAir && !isArty) continue;
                if (isArty) {
                    double minR = VehicleWeapons.computeArtilleryMinRange(activeVeh);
                    double maxR = VehicleWeapons.computeArtilleryMaxRange(activeVeh);
                    double dSq = activeVeh.position().distanceToSqr(targetPos);
                    if (dSq > maxR * maxR || dSq < minR * minR) {
                        outOfRange++;
                        continue;
                    }
                }
                long durationSec = rounds > 0 ? Math.min(900L, Math.max(90L, rounds * 10L)) : 180L;
                long expiry = level.getGameTime() + 20L * durationSec;
                if (mounted != null) {
                    for (Entity p : activeVeh.getPassengers()) {
                        if (p instanceof PmcUnitEntity crewPmc && UnitCrewAdapter.isSameOwnerOrSquad(crewPmc, player)) {
                            applyDesignatedAttack(crewPmc, livingTarget, targetVehId);
                        }
                    }
                    setVehicleCrewEntityFireMission(activeVeh, player.getUUID(), lockEnt, expiry,
                            rounds, shellMode, arcMode, patternMode, airWeaponMode);
                } else {
                    if (mob instanceof PmcUnitEntity opPmc) {
                        applyDesignatedAttack(opPmc, livingTarget, targetVehId);
                    }
                    MortarSupport.setEntityFireMission(mob, lockEnt, expiry,
                            rounds, shellMode, arcMode, patternMode, airWeaponMode);
                }
                if (isAir) {
                    Mob driver = mounted != null && activeVeh.getFirstPassenger() instanceof Mob d ? d : mob;
                    BoardVehicleGoal.clearParkDepot(driver);
                    if (activeVeh.onGround() || DriveAirplaneGoal.isPlaneParked(driver)) {
                        DriveAirplaneGoal.orderTakeoff(driver);
                    }
                }
                ArtillerySupportTracker.trackActive(level, mob.getUUID(), activeVeh.blockPosition(), targetBlock);
                locked++;
            } else if (MortarSupport.hasClaim(mob)) {
                double maxR = MortarSupport.resolveClaimedType63(mob) != null
                        ? ClassSystemConfig.sbwType63MaxRange()
                        : ClassSystemConfig.sbwMortarMaxRange();
                double dSq = mob.position().distanceToSqr(targetPos);
                if (dSq > maxR * maxR || dSq < 28.0D * 28.0D) {
                    outOfRange++;
                    continue;
                }
                if (mob instanceof PmcUnitEntity pmc) {
                    applyDesignatedAttack(pmc, livingTarget, targetVehId);
                }
                long durationSec = rounds > 0 ? Math.min(900L, Math.max(90L, rounds * 10L)) : 180L;
                MortarSupport.setEntityFireMission(mob, lockEnt, level.getGameTime() + 20L * durationSec,
                        rounds, shellMode, arcMode, patternMode, airWeaponMode);
                ArtillerySupportTracker.trackActive(level, mob.getUUID(), mob.blockPosition(), targetBlock);
                locked++;
            }
        }

        if (locked > 0) {
            String salvoTag = rounds > 0 ? (" (" + rounds + " rds)") : "";
            player.displayClientMessage(Component.literal(String.format(
                            "Radio LOCK [%s] -> %d battery(s) engaging%s!",
                            lockEnt.getDisplayName().getString(), locked, salvoTag))
                    .withStyle(ChatFormatting.GOLD), true);
            return true;
        }
        if (outOfRange > 0) {
            player.displayClientMessage(Component.literal("Locked target outside battery min/max range!")
                    .withStyle(ChatFormatting.YELLOW), true);
        } else {
            player.displayClientMessage(Component.literal("No tuned battery available for target lock.")
                    .withStyle(ChatFormatting.RED), true);
        }
        return false;
    }

    public static void cancelArtilleryRadioFire(ServerPlayer player, int selectedUnitId,
                                                @Nullable java.util.UUID selectedUuid,
                                                java.util.List<java.util.UUID> selectedUuids) {
        if (!(player.level() instanceof ServerLevel level)) return;
        int cancelled = 0;
        Set<Integer> seenVehicles = new HashSet<>();
        if (selectedUuids != null && !selectedUuids.isEmpty()) {
            for (java.util.UUID u : selectedUuids) {
                if (u == null) continue;
                cancelled += ArtillerySupportTracker.cancelPending(level, player.getUUID(), u);
                Mob m = resolveBatteryMob(level, -1, u);
                if (m == null || !UnitCrewAdapter.isSameOwnerOrSquad(m, player)) continue;
                if (m.getVehicle() instanceof VehicleEntity v
                        && (HullClassifier.roleOf(v) == HullClassifier.Role.ARTILLERY
                        || UltimaRatioCompat.isTriomphant(v)
                        || HullClassifier.isAirplaneHull(v))) {
                    if (seenVehicles.add(v.getId()) && clearVehicleCrewFireMission(v, player)) {
                        cancelled++;
                    }
                } else if (MortarSupport.getActiveFireMission(m) != null) {
                    MortarSupport.clearFireMission(m);
                    ArtillerySupportTracker.untrackActive(level, m.getUUID());
                    cancelled++;
                }
            }
        } else if (selectedUnitId == com.poseidon.sem_classsystem.network.PacketArtilleryRadioAction.ALL_IN_RANGE
                || (selectedUnitId < 0 && selectedUuid == null)) {
            cancelled += ArtillerySupportTracker.cancelPending(level, player.getUUID(), null);
            for (var entry : collectArtilleryBatteries(player)) {
                Mob m = resolveBatteryMob(level, entry.unitId(), entry.unitUuid());
                if (m == null) continue;
                if (m.getVehicle() instanceof VehicleEntity v
                        && (HullClassifier.roleOf(v) == HullClassifier.Role.ARTILLERY
                        || UltimaRatioCompat.isTriomphant(v)
                        || HullClassifier.isAirplaneHull(v))) {
                    if (seenVehicles.add(v.getId()) && clearVehicleCrewFireMission(v, player)) {
                        cancelled++;
                    }
                } else if (MortarSupport.getActiveFireMission(m) != null) {
                    MortarSupport.clearFireMission(m);
                    ArtillerySupportTracker.untrackActive(level, m.getUUID());
                    cancelled++;
                }
            }
        } else {
            if (selectedUuid != null) {
                cancelled += ArtillerySupportTracker.cancelPending(level, player.getUUID(), selectedUuid);
            }
            Mob m = resolveBatteryMob(level, selectedUnitId, selectedUuid);
            if (m != null && UnitCrewAdapter.isSameOwnerOrSquad(m, player)) {
                if (m.getVehicle() instanceof VehicleEntity v
                        && (HullClassifier.roleOf(v) == HullClassifier.Role.ARTILLERY
                        || UltimaRatioCompat.isTriomphant(v)
                        || HullClassifier.isAirplaneHull(v))) {
                    if (clearVehicleCrewFireMission(v, player)) {
                        cancelled++;
                    }
                } else if (MortarSupport.getActiveFireMission(m) != null) {
                    MortarSupport.clearFireMission(m);
                    ArtillerySupportTracker.untrackActive(level, m.getUUID());
                    cancelled++;
                }
            }
        }
        player.displayClientMessage(Component.literal(cancelled > 0
                        ? "Cancelled Fire Mission on " + cancelled + " battery(s)."
                        : "No active Fire Mission to cancel.")
                .withStyle(ChatFormatting.YELLOW), true);
    }

    public static void clearPoolBags() {
        POOL_BAGS.clear();
    }

    public static void onServerStopping() {
        POOL_BAGS.clear();
        SNAPSHOT_CACHE.clear();
        ArtillerySupportTracker.clearAll();
        HullClassifier.clearWorldState();
        VehicleWeapons.clearThreadCaches();
        com.poseidon.sem_classsystem.compat.sbw.air.HeliFlightController.clearAll();
        PlaneFlightController.clearAll();
        ShipMotionController.clearAll();
        EnemyCommanderCoordinator.clearAll();
        UcavSupport.clearAll();
    }

    public static void applyWorldRoleOverrides(Map<String, String> raw) {
        if (raw == null || raw.isEmpty()) {
            HullClassifier.setWorldRoleOverrides(Map.of());
            return;
        }
        Map<String, HullClassifier.Role> resolved = new java.util.HashMap<>(raw.size());
        for (Map.Entry<String, String> e : raw.entrySet()) {
            try {
                resolved.put(e.getKey(), HullClassifier.Role.valueOf(e.getValue()));
            } catch (IllegalArgumentException ignored) {
            }
        }
        HullClassifier.setWorldRoleOverrides(resolved);
    }

    public static List<com.poseidon.sem_classsystem.map.VehicleCatalogEntry> collectVehicleCatalog() {
        return HullClassifier.scanCatalog();
    }

    private static String factionPoolKey(Mob unit) {
        if (unit instanceof net.nekoyuni.SimpleEnemyMod.entity.unit.RUunitEntity) return "RU";
        if (unit instanceof net.nekoyuni.SimpleEnemyMod.entity.unit.USunitEntity) return "US";
        return "TERRORIST";
    }

    private static List<String> nextPoolOrder(String bagKey, List<String> configured, net.minecraft.util.RandomSource rng) {
        if (configured.isEmpty()) return List.of();
        PoolBag pb = POOL_BAGS.computeIfAbsent(bagKey, k -> new PoolBag());
        synchronized (pb) {
            if (!pb.snapshot.equals(configured) || pb.bag.isEmpty()) {
                pb.snapshot = List.copyOf(configured);
                pb.bag.clear();
                pb.bag.addAll(pb.snapshot);
                java.util.Random jRand = new java.util.Random(rng.nextLong());
                Collections.shuffle(pb.bag, jRand);
            }
            String picked = pb.bag.remove(pb.bag.size() - 1);
            List<String> order = new ArrayList<>(configured.size());
            order.add(picked);
            for (String s : configured) {
                if (!s.equals(picked)) order.add(s);
            }
            return order;
        }
    }

    public static void trySpawnHostileRaidSupport(ServerLevel level, Mob unit, BlockPos spawnPos, boolean isCommander) {
        if (!UnitCrewAdapter.isHostileFaction(unit)) return;
        String faction = factionPoolKey(unit);
        com.poseidon.sem_classsystem.world.WorldVehiclePools worldPools =
                com.poseidon.sem_classsystem.world.WorldVehiclePools.get(level);
        if (isCommander && ClassSystemConfig.sbwHostileAirplanesEnabled()
                && level.canSeeSky(spawnPos)
                && level.getRandom().nextDouble() < ClassSystemConfig.sbwHostilePlaneChance()) {
            List<String> planePool = nextPoolOrder(faction + "_PLANE",
                    worldPools.pool(faction + "_PLANE"), level.getRandom());
            for (String id : planePool) {
                ResourceLocation rl = ResourceLocation.tryParse(id);
                EntityType<?> type = rl != null ? ForgeRegistries.ENTITY_TYPES.getValue(rl) : null;
                if (type == null) continue;
                Entity created = type.create(level);
                if (created instanceof VehicleEntity plane && HullClassifier.isAirplaneHull(plane)) {
                    double airY = spawnPos.getY() + Math.max(48.0D, ClassSystemConfig.sbwPlaneCruiseAgl());
                    plane.moveTo(spawnPos.getX() + 0.5D, airY, spawnPos.getZ() + 0.5D,
                            level.getRandom().nextFloat() * 360.0F, 0.0F);
                    if (level.addFreshEntity(plane)) {
                        FcpCompat.fillCombatLoad(plane);
                        if (UcavSupport.isUnmannedPlane(plane)) {
                            UcavSupport.claim(unit, plane);
                        } else {
                            unit.startRiding(plane, true);
                            BoardVehicleGoal.assignVehicle(unit, plane, 0);
                            int seats = Math.min(4, plane.getMaxPassengers());
                            for (int s = 1; s < seats; s++) {
                                if (!VehicleWeapons.seatHasWeapon(plane, s)) continue;
                                Entity gunEntity = unit.getType().create(level);
                                if (gunEntity instanceof Mob gunner) {
                                    gunner.moveTo(plane.getX(), plane.getY(), plane.getZ(), plane.getYRot(), 0.0F);
                                    if (level.addFreshEntity(gunner)) {
                                        gunner.setPersistenceRequired();
                                        gunner.startRiding(plane, true);
                                        BoardVehicleGoal.assignVehicle(gunner, plane, s);
                                    }
                                } else if (gunEntity != null) {
                                    gunEntity.discard();
                                }
                            }
                        }
                        return;
                    }
                } else if (created != null) {
                    created.discard();
                }
            }
        }
        if (isCommander && ClassSystemConfig.sbwHostileHelicoptersEnabled()
                && level.canSeeSky(spawnPos)
                && level.getRandom().nextDouble() < ClassSystemConfig.sbwHostileHeliChance()) {
            List<String> heliPool = nextPoolOrder(faction + "_HELI",
                    worldPools.pool(faction + "_HELI"), level.getRandom());
            for (String id : heliPool) {
                ResourceLocation rl = ResourceLocation.tryParse(id);
                EntityType<?> type = rl != null ? ForgeRegistries.ENTITY_TYPES.getValue(rl) : null;
                if (type == null) continue;
                Entity created = type.create(level);
                if (created instanceof VehicleEntity heli && HullClassifier.isHelicopterHull(heli)) {
                    heli.moveTo(spawnPos.getX() + 0.5D, spawnPos.getY() + 26.0D, spawnPos.getZ() + 0.5D,
                            level.getRandom().nextFloat() * 360.0F, 0.0F);
                    if (level.addFreshEntity(heli)) {
                        FcpCompat.fillCombatLoad(heli);
                        unit.startRiding(heli, true);
                        BoardVehicleGoal.assignVehicle(unit, heli, 0);
                        if (heli.getMaxPassengers() >= 2 && VehicleWeapons.seatHasWeapon(heli, 1)) {
                            Entity gunEntity = unit.getType().create(level);
                            if (gunEntity instanceof Mob gunner) {
                                gunner.moveTo(heli.getX(), heli.getY(), heli.getZ(), heli.getYRot(), 0.0F);
                                if (level.addFreshEntity(gunner)) {
                                    gunner.setPersistenceRequired();
                                    gunner.startRiding(heli, true);
                                    BoardVehicleGoal.assignVehicle(gunner, heli, 1);
                                }
                            } else if (gunEntity != null) {
                                gunEntity.discard();
                            }
                        }
                        return;
                    }
                } else if (created != null) {
                    created.discard();
                }
            }
        }
        if (isCommander && ClassSystemConfig.sbwHostileShipsEnabled()
                && level.getRandom().nextDouble() < ClassSystemConfig.sbwHostileShipChance()) {
            BlockPos waterPos = NavalNodeEvaluator.findOpenWaterSpawn(level, spawnPos, 48, 3);
            if (waterPos != null) {
                List<String> shipPool = nextPoolOrder(faction + "_SHIP",
                        worldPools.pool(faction + "_SHIP"), level.getRandom());
                for (String id : shipPool) {
                    ResourceLocation rl = ResourceLocation.tryParse(id);
                    EntityType<?> type = rl != null ? ForgeRegistries.ENTITY_TYPES.getValue(rl) : null;
                    if (type == null) continue;
                    Entity created = type.create(level);
                    if (created instanceof VehicleEntity ship && HullClassifier.isShipHull(ship)
                            && !UltimaRatioCompat.isTriomphant(ship)) {
                        ship.moveTo(waterPos.getX() + 0.5D, waterPos.getY() + 0.5D, waterPos.getZ() + 0.5D,
                                level.getRandom().nextFloat() * 360.0F, 0.0F);
                        if (level.addFreshEntity(ship)) {
                            FcpCompat.fillCombatLoad(ship);
                            unit.startRiding(ship, true);
                            BoardVehicleGoal.assignVehicle(unit, ship, 0);
                            if (ship.getMaxPassengers() >= 2 && VehicleWeapons.seatHasWeapon(ship, 1)) {
                                Entity gunEntity = unit.getType().create(level);
                                if (gunEntity instanceof Mob gunner) {
                                    gunner.moveTo(ship.getX(), ship.getY(), ship.getZ(), ship.getYRot(), 0.0F);
                                    if (level.addFreshEntity(gunner)) {
                                        gunner.setPersistenceRequired();
                                        gunner.startRiding(ship, true);
                                        BoardVehicleGoal.assignVehicle(gunner, ship, 1);
                                    }
                                } else if (gunEntity != null) {
                                    gunEntity.discard();
                                }
                            }
                            return;
                        }
                    } else if (created != null) {
                        created.discard();
                    }
                }
            }
        }
        if (isCommander && ClassSystemConfig.sbwHostileVehiclesEnabled()
                && level.canSeeSky(spawnPos)
                && level.getRandom().nextDouble() < ClassSystemConfig.sbwHostileVehicleChance()) {
            List<String> groundPool = nextPoolOrder(faction + "_GROUND",
                    worldPools.pool(faction + "_GROUND"), level.getRandom());
            for (String id : groundPool) {
                ResourceLocation rl = ResourceLocation.tryParse(id);
                EntityType<?> type = rl != null ? ForgeRegistries.ENTITY_TYPES.getValue(rl) : null;
                if (type == null) continue;
                Entity created = type.create(level);
                if (created instanceof VehicleEntity vehicle && HullClassifier.isDrivableGroundHull(vehicle)) {
                    vehicle.moveTo(spawnPos.getX() + 0.5D, spawnPos.getY(), spawnPos.getZ() + 0.5D,
                            level.getRandom().nextFloat() * 360.0F, 0.0F);
                    if (level.addFreshEntity(vehicle)) {
                        FcpCompat.fillCombatLoad(vehicle);
                        unit.startRiding(vehicle, true);
                        BoardVehicleGoal.assignVehicle(unit, vehicle, 0);
                        return;
                    }
                } else if (created != null) {
                    created.discard();
                }
            }
        }
        if (!unit.isPassenger() && ClassSystemConfig.sbwHostileMortarsEnabled()
                && level.canSeeSky(spawnPos)
                && level.getRandom().nextDouble() < ClassSystemConfig.sbwHostileMortarChance()) {
            List<String> mortarPool = nextPoolOrder("MORTAR",
                    worldPools.pool("MORTAR"), level.getRandom());
            for (String id : mortarPool) {
                ResourceLocation rl = ResourceLocation.tryParse(id);
                EntityType<?> launcherType = rl != null ? ForgeRegistries.ENTITY_TYPES.getValue(rl) : null;
                if (launcherType == null) continue;
                Entity created = launcherType.create(level);
                if (created instanceof MortarEntity mortar) {
                    mortar.moveTo(spawnPos.getX() + 0.5D, spawnPos.getY(), spawnPos.getZ() + 0.5D,
                            level.getRandom().nextFloat() * 360.0F, 0.0F);
                    if (level.addFreshEntity(mortar)) {
                        MortarSupport.claim(unit, mortar);
                        break;
                    }
                } else if (created instanceof Type63Entity type63) {
                    type63.moveTo(spawnPos.getX() + 0.5D, spawnPos.getY(), spawnPos.getZ() + 0.5D,
                            level.getRandom().nextFloat() * 360.0F, 0.0F);
                    if (level.addFreshEntity(type63)) {
                        MortarSupport.claimType63(unit, type63);
                        break;
                    }
                } else if (created != null) {
                    created.discard();
                }
            }
        }
        if (!unit.isPassenger() && !MortarSupport.hasClaim(unit)
                && ClassSystemConfig.sbwHostileDronesEnabled()
                && level.canSeeSky(spawnPos) && level.getRandom().nextFloat() < 0.25F) {
            DroneEntity drone = new DroneEntity(com.atsuishio.superbwarfare.init.ModEntities.DRONE.get(), level);
            Vec3 launchPos = DroneSupport.findClearLaunchPos(unit, level);
            drone.moveTo(launchPos.x, launchPos.y, launchPos.z,
                    level.getRandom().nextFloat() * 360.0F, 0.0F);
            if (level.addFreshEntity(drone)) {
                DroneSupport.claim(unit, drone);
                DroneSupport.mountOneMunition(unit, drone,
                        new ItemStack(com.atsuishio.superbwarfare.init.ModItems.RGO_GRENADE.get()));
            }
        }
    }

    public static boolean tryTeleportMountedCrew(ServerLevel level, Mob unit, double x, double y, double z,
                                                 Set<Integer> movedVehicles) {
        if (!(unit.getVehicle() instanceof VehicleEntity veh) || veh.isWreck()) return false;
        for (Entity p : veh.getPassengers()) {
            if (p instanceof Player) {
                unit.stopRiding();
                return false;
            }
        }
        boolean isHeli = HullClassifier.isHelicopterHull(veh);
        boolean isPlane = HullClassifier.isAirplaneHull(veh);
        boolean wasParked = (isHeli && veh.getFirstPassenger() instanceof Mob d && DriveHelicopterGoal.isHeliParked(d))
                || (isPlane && veh.getFirstPassenger() instanceof Mob dp && DriveAirplaneGoal.isPlaneParked(dp));
        BoardVehicleGoal.clearParkDepot(unit);
        BoardVehicleGoal.clearParkFieldSpot(unit);
        if (wasParked) {
            DriveHelicopterGoal.clearFlightDestPreservePark(unit);
            DriveAirplaneGoal.clearFlightDestPreservePark(unit);
        } else {
            DriveHelicopterGoal.clearHeliOrders(unit);
            DriveAirplaneGoal.clearPlaneOrders(unit);
        }
        if (!movedVehicles.add(veh.getId())) {
            return true;
        }
        for (Entity p : veh.getPassengers()) {
            if (p instanceof Mob m) {
                BoardVehicleGoal.clearParkDepot(m);
                BoardVehicleGoal.clearParkFieldSpot(m);
                if (wasParked) {
                    DriveHelicopterGoal.clearFlightDestPreservePark(m);
                    DriveAirplaneGoal.clearFlightDestPreservePark(m);
                } else {
                    DriveHelicopterGoal.clearHeliOrders(m);
                    DriveAirplaneGoal.clearPlaneOrders(m);
                }
            }
        }
        if (isPlane) {
            PlaneFlightController.release(veh);
        } else if (isHeli) {
            com.poseidon.sem_classsystem.compat.sbw.air.HeliFlightController.release(veh);
        } else if (HullClassifier.isShipHull(veh)) {
            ShipMotionController.release(veh);
        } else {
            com.poseidon.sem_classsystem.compat.sbw.ground.GroundVehicleNavigator.stop(veh);
        }
        veh.setDeltaMovement(Vec3.ZERO);
        veh.teleportTo(x, y + ((isHeli || isPlane) && !wasParked ? 2.0D : 0.3D), z);
        return true;
    }

    private static void handleHeliExfil(ServerLevel level, ServerPlayer sender, int[] unitIds,
                                        @Nullable BlockPos targetPos) {
        List<Mob> selectedMobs = new ArrayList<>();
        VehicleEntity heli = null;
        for (int unitId : unitIds) {
            Entity e = level.getEntity(unitId);
            if (!(e instanceof Mob mob) || !mob.isAlive() || !UnitCrewAdapter.isCrewCapable(mob)) continue;
            if (!UnitCrewAdapter.isSameOwnerOrSquad(mob, sender)) continue;
            selectedMobs.add(mob);
            if (heli == null && mob.getVehicle() instanceof VehicleEntity v
                    && !v.isWreck() && HullClassifier.isHelicopterHull(v)) {
                heli = v;
            }
        }
        if (heli == null) {
            for (Mob mob : selectedMobs) {
                java.util.UUID lastVeh = BoardVehicleGoal.getLastParkedVehicleUuid(mob);
                if (lastVeh != null && level.getEntity(lastVeh) instanceof VehicleEntity v
                        && v.isAlive() && !v.isWreck() && HullClassifier.isHelicopterHull(v)
                        && canBoardVehicle(level, mob, v)) {
                    heli = v;
                    break;
                }
            }
        }
        if (heli == null) {
            AABB box = new AABB(sender.blockPosition()).inflate(160.0D, 64.0D, 160.0D);
            double bestDistSq = Double.MAX_VALUE;
            for (VehicleEntity v : level.getEntitiesOfClass(VehicleEntity.class, box,
                    cand -> cand.isAlive() && !cand.isWreck() && HullClassifier.isHelicopterHull(cand)
                            && cand.getPassengers().size() < cand.getMaxPassengers())) {
                Entity first = v.getFirstPassenger();
                if (!(first instanceof Mob m && UnitCrewAdapter.isSameOwnerOrSquad(m, sender))) continue;
                double dSq = v.distanceToSqr(sender);
                if (dSq < bestDistSq) {
                    bestDistSq = dSq;
                    heli = v;
                }
            }
        }
        if (heli == null) {
            sender.displayClientMessage(Component.literal("No live helicopter found for Exfil.")
                    .withStyle(ChatFormatting.YELLOW), true);
            return;
        }

        List<Mob> recallTroops = new ArrayList<>();
        Set<Integer> seenTroopIds = new HashSet<>();
        for (Mob m : selectedMobs) {
            if (!m.isPassenger() && seenTroopIds.add(m.getId())) {
                recallTroops.add(m);
            }
        }
        java.util.UUID heliId = heli.getUUID();
        AABB heliScan = new AABB(heli.blockPosition()).inflate(160.0D, 48.0D, 160.0D);
        for (Mob m : level.getEntitiesOfClass(Mob.class, heliScan,
                cand -> cand.isAlive() && !cand.isPassenger() && UnitCrewAdapter.isCrewCapable(cand)
                        && UnitCrewAdapter.isSameOwnerOrSquad(cand, sender)
                        && heliId.equals(BoardVehicleGoal.getLastParkedVehicleUuid(cand)))) {
            if (seenTroopIds.add(m.getId())) {
                recallTroops.add(m);
            }
        }

        BlockPos lz = targetPos;
        if (lz == null && !recallTroops.isEmpty()) {
            double sx = 0, sy = 0, sz = 0;
            for (Mob t : recallTroops) {
                sx += t.getX();
                sy += t.getY();
                sz += t.getZ();
            }
            int n = recallTroops.size();
            lz = BlockPos.containing(sx / n, sy / n, sz / n);
        }
        if (lz == null) {
            lz = sender.blockPosition();
        }
        if (targetPos != null) {
            AABB lzScan = new AABB(lz).inflate(64.0D, 24.0D, 64.0D);
            for (Mob m : level.getEntitiesOfClass(Mob.class, lzScan,
                    cand -> cand.isAlive() && !cand.isPassenger() && UnitCrewAdapter.isCrewCapable(cand)
                            && UnitCrewAdapter.isSameOwnerOrSquad(cand, sender)
                            && (!(cand instanceof PmcUnitEntity pmc)
                            || com.poseidon.sem_classsystem.entity.ai.UnitChunkDutyGoal.dutyOf(pmc) == 0))) {
                if (seenTroopIds.add(m.getId())) {
                    recallTroops.add(m);
                }
            }
        }

        if (heli.getFirstPassenger() instanceof Mob pilot && UnitCrewAdapter.isSameOwnerOrSquad(pilot, sender)) {
            BoardVehicleGoal.clearParkDepot(pilot);
            BoardVehicleGoal.clearParkFieldSpot(pilot);
            DriveHelicopterGoal.orderLandAt(pilot, lz);
        }

        int freeSeats = Math.max(0, heli.getMaxPassengers() - heli.getPassengers().size());
        int recalled = 0;
        boolean pilotAssigned = heli.getFirstPassenger() != null;
        for (Mob troop : recallTroops) {
            if (recalled >= freeSeats) break;
            if (troop instanceof net.nekoyuni.SimpleEnemyMod.entity.unit.PmcUnitEntity pmc) {
                int duty = com.poseidon.sem_classsystem.entity.ai.UnitChunkDutyGoal.dutyOf(pmc);
                if (duty != 0) {
                    com.poseidon.sem_classsystem.entity.ai.UnitChunkDutyGoal.clear(pmc);
                    com.poseidon.sem_classsystem.event.GuardPostEvents.onPostDutyCleared(pmc, duty);
                }
            }
            DroneSupport.releaseClaim(troop);
            MortarSupport.releaseClaim(troop);
            BoardVehicleGoal.clearParkDepot(troop);
            BoardVehicleGoal.clearParkFieldSpot(troop);
            DriveHelicopterGoal.clearHeliOrders(troop);
            int seat = -1;
            if (!pilotAssigned && UnitCrewAdapter.canFlyHelicopters(troop)) {
                seat = 0;
                pilotAssigned = true;
            }
            BoardVehicleGoal.assignVehicle(troop, heli, seat);
            recalled++;
        }

        sender.displayClientMessage(Component.literal(String.format(
                        "Exfil LZ [%d, %d] -> landing helicopter & recalling %d troop(s)",
                        lz.getX(), lz.getZ(), recalled))
                .withStyle(ChatFormatting.GREEN), true);
    }

    public static void onUnitDeath(Mob mob) {
        if (mob == null) return;
        DroneSupport.releaseClaim(mob);
        UcavSupport.releaseClaim(mob);
        UltimaRatioCompat.clearHarmTargetChoice(mob.getUUID());
        MortarSupport.releaseClaim(mob);
        if (mob.level() instanceof ServerLevel sl) {
            ArtillerySupportTracker.untrackActive(sl, mob.getUUID());
            com.poseidon.sem_classsystem.world.ArtilleryBatterySavedData.get(sl).remove(mob.getUUID());
        }
        if (mob.getPersistentData().contains("semcs_rappelling_until")) {
            mob.getPersistentData().remove("semcs_rappelling_until");
            if (mob.isNoGravity()) {
                mob.setNoGravity(false);
            }
        }
    }
}
