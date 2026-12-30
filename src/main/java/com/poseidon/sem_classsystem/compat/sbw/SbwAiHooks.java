package com.poseidon.sem_classsystem.compat.sbw;

import com.atsuishio.superbwarfare.data.vehicle.subdata.SeatInfo;
import com.atsuishio.superbwarfare.entity.projectile.M18SmokeGrenadeEntity;
import com.atsuishio.superbwarfare.entity.projectile.SmokeDecoyEntity;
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
import com.poseidon.sem_classsystem.compat.sbw.ground.EvadeArmorGoal;
import com.poseidon.sem_classsystem.compat.sbw.ground.LayMineGoal;
import com.poseidon.sem_classsystem.compat.sbw.ground.LogisticsTruckGoal;
import com.poseidon.sem_classsystem.compat.sbw.ground.ManEmplacementGoal;
import com.poseidon.sem_classsystem.compat.sbw.ground.ManType63Goal;
import com.poseidon.sem_classsystem.compat.sbw.ground.SeekAbandonedVehicleGoal;
import com.poseidon.sem_classsystem.compat.sbw.ground.TurretGunnerGoal;
import com.poseidon.sem_classsystem.compat.sbw.naval.NavalNodeEvaluator;
import com.poseidon.sem_classsystem.compat.sbw.naval.ShipMotionController;
import com.poseidon.sem_classsystem.config.ClassSystemConfig;
import com.poseidon.sem_classsystem.network.PacketSbwOrder;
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
        boolean exitParkOrder = order == net.nekoyuni.SimpleEnemyMod.entity.ai.orders.OrderType.MOVE_TO_POSITION
                || order == net.nekoyuni.SimpleEnemyMod.entity.ai.orders.OrderType.FOLLOW_COMMANDER
                || order == net.nekoyuni.SimpleEnemyMod.entity.ai.orders.OrderType.FORM_WEDGE
                || order == net.nekoyuni.SimpleEnemyMod.entity.ai.orders.OrderType.FORM_COLUMN
                || order == net.nekoyuni.SimpleEnemyMod.entity.ai.orders.OrderType.ATTACK_THAT_TARGET;
        if (clearMission) {
            MortarSupport.clearFireMission(mob);
            DriveHelicopterGoal.clearAirliftState(mob);
            LayMineGoal.clearMineOrder(mob);
            if (mob.level() instanceof ServerLevel sl) {
                ArtillerySupportTracker.untrackActive(sl, mob.getUUID());
            }
        }
        // Any active movement / follow / attack order cleanly undocks vehicles from Depot/Runway/Pier pads!
        if (exitParkOrder) {
            BoardVehicleGoal.clearParkDepot(mob);
            BoardVehicleGoal.clearParkFieldSpot(mob);
            if (mob.level() instanceof ServerLevel sl) {
                BoardVehicleGoal.markRtbCooldown(mob, sl.getGameTime() + 20L * 45L);
            }
            if (mob.getVehicle() instanceof VehicleEntity veh) {
                Mob driver = veh.getFirstPassenger() instanceof Mob d ? d : mob;
                BoardVehicleGoal.clearParkDepot(driver);
                BoardVehicleGoal.clearParkFieldSpot(driver);
                if (mob.level() instanceof ServerLevel sl) {
                    BoardVehicleGoal.markRtbCooldown(driver, sl.getGameTime() + 20L * 45L);
                }
                if (HullClassifier.isHelicopterHull(veh) && VehicleWeapons.hasFuelForFlight(veh, driver)) {
                    if (veh.onGround() || DriveHelicopterGoal.isHeliParked(driver)) {
                        DriveHelicopterGoal.orderTakeoff(driver);
                    } else {
                        DriveHelicopterGoal.clearHeliOrders(driver);
                    }
                } else if (HullClassifier.isAirplaneHull(veh) && VehicleWeapons.hasFuelForFlight(veh, driver)) {
                    if (veh.onGround() || DriveAirplaneGoal.isPlaneParked(driver)) {
                        DriveAirplaneGoal.orderTakeoff(driver);
                    } else {
                        DriveAirplaneGoal.clearPlaneOrders(driver);
                    }
                }
            } else if (UcavSupport.hasClaim(mob)) {
                VehicleEntity ucav = UcavSupport.resolveClaimedUcav(mob);
                if (ucav != null && VehicleWeapons.hasFuelForFlight(ucav, mob)) {
                    if (ucav.onGround() || DriveAirplaneGoal.isPlaneParked(mob)) {
                        DriveAirplaneGoal.orderTakeoff(mob);
                    } else {
                        DriveAirplaneGoal.clearPlaneOrders(mob);
                    }
                } else {
                    DriveAirplaneGoal.clearPlaneOrders(mob);
                }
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
        mob.goalSelector.addGoal(0, new BoardVehicleGoal(mob));
        mob.goalSelector.addGoal(1, new DriveAirplaneGoal(mob));
        mob.goalSelector.addGoal(1, new DriveHelicopterGoal(mob));
        mob.goalSelector.addGoal(1, new LogisticsTruckGoal(mob));
        mob.goalSelector.addGoal(1, new DriveShipGoal(mob));
        mob.goalSelector.addGoal(1, new DriveVehicleGoal(mob));
        mob.goalSelector.addGoal(1, new TurretGunnerGoal(mob));
        mob.goalSelector.addGoal(1, new ManEmplacementGoal(mob));
        mob.goalSelector.addGoal(1, new EvadeArmorGoal(mob));
        mob.goalSelector.addGoal(2, new LayMineGoal(mob));
        if (UnitCrewAdapter.canAutoScavengeVehicles(mob)) {
            mob.goalSelector.addGoal(2, new SeekAbandonedVehicleGoal(mob));
        }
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

    // Returns the center position of any non-enemy VehicleEntity (friendly, allied, or empty parked hull)
    // obstructing the firing ray between shooter and target (checks both AABB and OBB parts),
    // so infantry & vehicle gunners never dump rounds into friendly vehicles to hit a mob behind them.
    @Nullable
    public static Vec3 findBlockingVehicleInFireLine(Mob shooter, @Nullable Entity target, Vec3 start, Vec3 end) {
        if (shooter == null || start == null || end == null) return null;
        AABB search = new AABB(start, end).inflate(6.0D);
        Entity ownVeh = shooter.getVehicle();
        Entity targetVeh = target != null ? (target instanceof VehicleEntity ? target : target.getVehicle()) : null;
        List<VehicleEntity> vehicles = shooter.level().getEntitiesOfClass(
                VehicleEntity.class, search,
                v -> v.isAlive() && !v.isWreck() && v != ownVeh && v != targetVeh);
        if (vehicles.isEmpty()) return null;

        for (VehicleEntity v : vehicles) {
            if (com.poseidon.sem_classsystem.compat.TurretAllyCompat.isExplicitAttackTarget(shooter, v)) {
                continue;
            }
            // Enemy-crewed vehicles are valid targets, not friendly cover to hold fire for
            boolean hasEnemyCrew = false;
            for (Entity p : v.getPassengers()) {
                if (p instanceof net.minecraft.world.entity.LivingEntity le
                        && UnitCrewAdapter.isValidTarget(shooter, le)) {
                    hasEnemyCrew = true;
                    break;
                }
            }
            if (hasEnemyCrew) continue;

            if (v.getBoundingBox().inflate(0.40D).clip(start, end).isPresent()) {
                return v.position();
            }
            try {
                var obbs = v.getOBBs();
                if (obbs != null && !obbs.isEmpty()) {
                    org.joml.Vector3d s3 = new org.joml.Vector3d(start.x, start.y, start.z);
                    org.joml.Vector3d e3 = new org.joml.Vector3d(end.x, end.y, end.z);
                    for (var obb : obbs) {
                        if (obb == null) continue;
                        if (obb.inflate(0.35D).clip(s3, e3).isPresent()) {
                            org.joml.Vector3d c = obb.center;
                            return c != null ? new Vec3(c.x, c.y, c.z) : v.position();
                        }
                    }
                }
            } catch (Throwable ignored) {
            }
        }
        return null;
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

    public static void handleOrder(ServerPlayer sender, PacketSbwOrder.Action action, int[] unitIds,
                                   @Nullable BlockPos targetPos, int targetEntityId) {
        if (action == null || !(sender.level() instanceof ServerLevel level)) {
            return;
        }
        // Passenger chauffeur orders inspect sender.getVehicle() directly (no unit selection required)
        switch (action) {
            case PASSENGER_GO_LAND, PASSENGER_GO_MOVE, PASSENGER_HOLD, PASSENGER_RTB, PASSENGER_ATTACK, PASSENGER_RAPPEL -> {
                SbwAirliftOrders.handlePassengerChauffeurOrder(level, sender, action, targetPos, targetEntityId);
                return;
            }
            default -> {}
        }
        if (unitIds == null || unitIds.length == 0) {
            return;
        }
        switch (action) {
            case HELI_EXFIL -> {
                SbwAirliftOrders.handleHeliExfil(level, sender, unitIds, targetPos);
                return;
            }
            case HELI_AIRLIFT -> {
                SbwAirliftOrders.handleHeliAirlift(level, sender, unitIds, targetPos);
                return;
            }
            case ATTACK_ENTITY -> {
                handleAttackEntityOrder(level, sender, unitIds, targetEntityId);
                return;
            }
            case SET_AIR_MODE -> {
                handleSetAirModeOrder(level, sender, unitIds, targetEntityId);
                return;
            }
            case SHIP_BEACH_ASSAULT, SUB_TOGGLE_DEPTH, TOGGLE_LOGISTICS_MODE -> {
                handleNavalAndLogiOrders(level, sender, action, unitIds, targetPos);
                return;
            }
            case LAY_MINEFIELD -> {
                handleLayMinefieldOrder(level, sender, unitIds, targetPos);
                return;
            }
            default -> {}
        }
        int affected = 0;
        int outOfRange = 0;
        int parkIdx = 0;
        String lastLabel = "";
        Set<BlockPos> reservedDepots = new HashSet<>();
        Set<Integer> seenParkVehicles = new HashSet<>();
        Set<Integer> seenFireVehicles = new HashSet<>();
        for (int unitId : unitIds) {
            Entity e = level.getEntity(unitId);
            if (!(e instanceof Mob mob) || !mob.isAlive() || !UnitCrewAdapter.isCrewCapable(mob)) continue;
            if (!UnitCrewAdapter.isSameOwnerOrSquad(mob, sender)) continue;

            switch (action) {
                case BOARD_NEAREST_VEHICLE -> {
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
                        BlockPos anchor = targetPos != null ? targetPos : mob.blockPosition();
                        java.util.UUID lastParked = BoardVehicleGoal.getLastParkedVehicleUuid(mob);
                        if (lastParked != null && level.getEntity(lastParked) instanceof VehicleEntity prev
                                && prev.isAlive() && !prev.isWreck() && HullClassifier.isBoardableVehicle(prev)
                                && !HullClassifier.isType63(prev)
                                && prev.distanceToSqr(anchor.getX() + 0.5D, anchor.getY(), anchor.getZ() + 0.5D) <= 32.0D * 32.0D
                                && (!HullClassifier.isHelicopterHull(prev) || UnitCrewAdapter.canFlyHelicopters(mob))
                                && (!HullClassifier.isAirplaneHull(prev) || UnitCrewAdapter.canFlyAirplanes(mob))
                                && prev.getPassengers().size() < prev.getMaxPassengers()
                                && canBoardVehicle(level, mob, prev)) {
                            targetVeh = prev;
                        }
                        if (targetVeh == null) {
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
                        boolean targetIsAir = HullClassifier.isAirHull(targetVeh);
                        if (targetIsAir) {
                            // Keep aircraft parked on ground while crew/passengers board; wait for Launch Aircraft!
                            DriveHelicopterGoal.orderHoldParked(mob);
                            DriveAirplaneGoal.orderHoldParked(mob);
                            // Also hold an existing seated pilot parked on the ground so they don't fly off or unload new passengers!
                            if (targetVeh.onGround() && targetVeh.getFirstPassenger() instanceof Mob existingPilot
                                    && existingPilot != mob && UnitCrewAdapter.isSameOwnerOrSquad(existingPilot, sender)) {
                                if (HullClassifier.isHelicopterHull(targetVeh)) {
                                    DriveHelicopterGoal.orderHoldParked(existingPilot);
                                } else if (HullClassifier.isAirplaneHull(targetVeh)) {
                                    DriveAirplaneGoal.orderHoldParked(existingPilot);
                                }
                            }
                        } else {
                            DriveHelicopterGoal.clearHeliOrders(mob);
                            DriveAirplaneGoal.clearPlaneOrders(mob);
                        }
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
                            if (targetIsAir
                                    || curOrd == net.nekoyuni.SimpleEnemyMod.entity.ai.orders.OrderType.FOLLOW_COMMANDER
                                    || curOrd == net.nekoyuni.SimpleEnemyMod.entity.ai.orders.OrderType.FORM_WEDGE
                                    || curOrd == net.nekoyuni.SimpleEnemyMod.entity.ai.orders.OrderType.FORM_COLUMN) {
                                pmc.setOrder(net.nekoyuni.SimpleEnemyMod.entity.ai.orders.OrderType.HOLD_POSITION);
                            }
                        }
                        lastLabel = targetVeh.getDisplayName().getString();
                        affected++;
                    }
                }
                case DISMOUNT_VEHICLE -> {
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
                case MAN_NEAREST_MORTAR -> {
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
                case FIRE_MISSION -> {
                    if (targetPos == null) continue;
                    Vec3 missionVec = Vec3.atCenterOf(targetPos);
                    VehicleEntity ucavForStrike = !mob.isPassenger() ? UcavSupport.resolveClaimedUcav(mob) : null;
                    VehicleEntity mountedVeh = mob.getVehicle() instanceof VehicleEntity mv ? mv : null;
                    VehicleEntity airStrikeVeh = (mountedVeh != null && HullClassifier.isAirplaneHull(mountedVeh))
                            ? mountedVeh : ucavForStrike;
                    if (airStrikeVeh != null && UnitCrewAdapter.canFlyAirplanes(mob)) {
                        Mob pilot = ucavForStrike != null ? mob
                                : (airStrikeVeh.getFirstPassenger() instanceof Mob p ? p : mob);
                        if (!seenFireVehicles.add(airStrikeVeh.getId())) continue;
                        if (!UnitCrewAdapter.isSameOwnerOrSquad(pilot, sender)) continue;
                        double maxCas = Math.max(640.0D, ClassSystemConfig.sbwPlaneCasRange());
                        if (airStrikeVeh.distanceToSqr(missionVec) > maxCas * maxCas) {
                            outOfRange++;
                            continue;
                        }
                        if (!VehicleWeapons.hasFuelForFlight(airStrikeVeh, pilot)
                                && (airStrikeVeh.onGround() || DriveAirplaneGoal.isPlaneParked(pilot))) {
                            sender.displayClientMessage(Component.literal(
                                    "Cannot launch " + airStrikeVeh.getDisplayName().getString()
                                            + ": 0% fuel/energy — recharge first!").withStyle(ChatFormatting.RED), true);
                            continue;
                        }
                        long expiry = level.getGameTime() + 20L * 90L;
                        BoardVehicleGoal.clearParkDepot(pilot);
                        BoardVehicleGoal.clearParkFieldSpot(pilot);
                        SbwArtilleryRadioHooks.setVehicleCrewFireMission(airStrikeVeh, sender.getUUID(), missionVec, expiry, 0);
                        if (ucavForStrike != null) {
                            MortarSupport.setFireMission(pilot, missionVec, expiry);
                        }
                        if (airStrikeVeh.onGround() || DriveAirplaneGoal.isPlaneParked(pilot)) {
                            DriveAirplaneGoal.orderTakeoff(pilot);
                        }
                        ArtillerySupportTracker.trackActive(level, pilot.getUUID(), airStrikeVeh.blockPosition(), targetPos);
                        affected++;
                        continue;
                    }
                    if (mountedVeh != null
                            && (HullClassifier.roleOf(mountedVeh) == HullClassifier.Role.ARTILLERY
                            || UltimaRatioCompat.isTriomphant(mountedVeh))
                            && UnitCrewAdapter.canUseVehicles(mob)) {
                        if (!seenFireVehicles.add(mountedVeh.getId())) continue;
                        double minR = VehicleWeapons.computeArtilleryMinRange(mountedVeh);
                        double maxR = VehicleWeapons.computeArtilleryMaxRange(mountedVeh);
                        double dSq = mountedVeh.distanceToSqr(missionVec);
                        if (dSq < minR * minR || dSq > maxR * maxR) {
                            outOfRange++;
                            continue;
                        }
                        long expiry = level.getGameTime() + 20L * 45L;
                        SbwArtilleryRadioHooks.setVehicleCrewFireMission(mountedVeh, sender.getUUID(), missionVec, expiry, 0);
                        ArtillerySupportTracker.trackActive(level, mob.getUUID(), mountedVeh.blockPosition(), targetPos);
                        affected++;
                        continue;
                    }
                    // Never eject a pilot/crew from a helicopter/tank/ship to go man a ground mortar
                    if (mountedVeh != null) continue;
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
                case CANCEL_FIRE_MISSION -> {
                    if (mob.getVehicle() instanceof VehicleEntity v
                            && (HullClassifier.roleOf(v) == HullClassifier.Role.ARTILLERY
                            || UltimaRatioCompat.isTriomphant(v))) {
                        if (seenFireVehicles.add(v.getId())) {
                            SbwArtilleryRadioHooks.clearVehicleCrewFireMission(v, sender);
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
                case PARK_AT_DEPOT -> {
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
                    String padName = plane ? "Runway " : (ship ? "Pier " : "Depot ");

                    // 1. If the player right-clicked directly on/near a specific pad (<=10m), park at THAT exact pad
                    //    AND save it as this vehicle's Home Pad!
                    BlockPos exactClickedPad = targetPos != null
                            ? DepotSavedData.get(level).findNearestForKind(level, targetPos, 10.0D, sender.getUUID(), padKind)
                            : null;
                    BlockPos pad = null;
                    BlockPos busyFallback = null;
                    if (exactClickedPad != null) {
                        BoardVehicleGoal.setHomeDepot(driver, veh, exactClickedPad);
                        if (isDepotPadFree(level, exactClickedPad, veh, reservedDepots)) {
                            pad = exactClickedPad;
                        } else {
                            busyFallback = exactClickedPad;
                        }
                    } else {
                        // 2. Otherwise prefer the vehicle's assigned Home Pad first, then nearest free pad
                        BlockPos anchor = targetPos != null ? targetPos : veh.blockPosition();
                        pad = BoardVehicleGoal.resolvePreferredPad(level, driver, veh, anchor, searchR,
                                sender.getUUID(), padKind, cand -> isDepotPadFree(level, cand, veh, reservedDepots));
                        if (pad == null && ClassSystemConfig.sbwDepotParkQueueWhenBusy()) {
                            busyFallback = BoardVehicleGoal.resolvePreferredBusyPad(level, driver, veh, anchor, searchR,
                                    sender.getUUID(), padKind);
                        }
                    }

                    // Clear conflicting duty/missions and MOVE/FOLLOW orders so the vehicle cleanly parks & stays docked
                    if (pad != null || busyFallback != null) {
                        clearCrewDutyAndMission(level, veh, driver, sender);
                        if (driver instanceof PmcUnitEntity drvPmc) {
                            var ord = drvPmc.getOrder();
                            if (ord == net.nekoyuni.SimpleEnemyMod.entity.ai.orders.OrderType.MOVE_TO_POSITION
                                    || ord == net.nekoyuni.SimpleEnemyMod.entity.ai.orders.OrderType.FOLLOW_COMMANDER
                                    || ord == net.nekoyuni.SimpleEnemyMod.entity.ai.orders.OrderType.FORM_WEDGE
                                    || ord == net.nekoyuni.SimpleEnemyMod.entity.ai.orders.OrderType.FORM_COLUMN) {
                                drvPmc.setOrder(net.nekoyuni.SimpleEnemyMod.entity.ai.orders.OrderType.HOLD_POSITION);
                            }
                        }
                    }

                    if (pad != null) {
                        reservedDepots.add(pad);
                        DriveHelicopterGoal.clearHeliOrders(driver);
                        DriveAirplaneGoal.clearPlaneOrders(driver);
                        BoardVehicleGoal.clearParkFieldSpot(driver);
                        BoardVehicleGoal.setParkDepot(driver, pad);
                        lastLabel = padName + pad.getX() + ", " + pad.getZ();
                        affected++;
                    } else if (busyFallback != null) {
                        DriveHelicopterGoal.clearHeliOrders(driver);
                        DriveAirplaneGoal.clearPlaneOrders(driver);
                        BoardVehicleGoal.clearParkFieldSpot(driver);
                        BoardVehicleGoal.setDepotQueuePos(driver, busyFallback, false);
                        lastLabel = padName + busyFallback.getX() + ", " + busyFallback.getZ() + " (queued)";
                        affected++;
                    } else {
                        outOfRange++;
                    }
                }
                case ASSIGN_HOME_PAD -> {
                    if (targetPos == null) continue;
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
                    String padName = plane ? "Runway " : (ship ? "Pier " : "Depot ");
                    BlockPos clickedPad = DepotSavedData.get(level).findNearestForKind(
                            level, targetPos, 12.0D, sender.getUUID(), padKind);
                    if (clickedPad != null) {
                        BoardVehicleGoal.setHomeDepot(driver, veh, clickedPad);
                        lastLabel = padName + clickedPad.getX() + ", " + clickedPad.getZ();
                        affected++;
                    } else {
                        outOfRange++;
                    }
                }
                case OPERATE_DRONE -> {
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
                case DRONE_STRIKE -> {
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
                case HELI_LAND_HERE -> {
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
                    clearCrewDutyAndMission(level, veh, driver, sender);
                    if (driver instanceof PmcUnitEntity drvPmc) {
                        var ord = drvPmc.getOrder();
                        if (ord == net.nekoyuni.SimpleEnemyMod.entity.ai.orders.OrderType.MOVE_TO_POSITION
                                || ord == net.nekoyuni.SimpleEnemyMod.entity.ai.orders.OrderType.FOLLOW_COMMANDER
                                || ord == net.nekoyuni.SimpleEnemyMod.entity.ai.orders.OrderType.FORM_WEDGE
                                || ord == net.nekoyuni.SimpleEnemyMod.entity.ai.orders.OrderType.FORM_COLUMN) {
                            drvPmc.setOrder(net.nekoyuni.SimpleEnemyMod.entity.ai.orders.OrderType.HOLD_POSITION);
                        }
                    }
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
                case HELI_TAKEOFF -> {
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
                    if (!VehicleWeapons.hasFuelForFlight(veh, driver)) {
                        sender.displayClientMessage(Component.literal(
                                "Cannot launch " + veh.getDisplayName().getString()
                                        + ": 0% fuel/energy — recharge first!").withStyle(ChatFormatting.RED), true);
                        continue;
                    }
                    if (driver instanceof PmcUnitEntity drvPmc
                            && drvPmc.getOrder() == net.nekoyuni.SimpleEnemyMod.entity.ai.orders.OrderType.HOLD_POSITION) {
                        drvPmc.setOrder(net.nekoyuni.SimpleEnemyMod.entity.ai.orders.OrderType.FREE_FIRE);
                    }
                    if (HullClassifier.isAirplaneHull(veh)) {
                        DriveAirplaneGoal.orderTakeoff(driver);
                    } else {
                        DriveHelicopterGoal.orderTakeoff(driver);
                    }
                    lastLabel = veh.getDisplayName().getString();
                    affected++;
                }
                case PARK_AT_POS -> {
                    if (targetPos == null) continue;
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
                    clearCrewDutyAndMission(level, veh, driver, sender);
                    if (driver instanceof PmcUnitEntity drvPmc) {
                        var ord = drvPmc.getOrder();
                        if (ord == net.nekoyuni.SimpleEnemyMod.entity.ai.orders.OrderType.MOVE_TO_POSITION
                                || ord == net.nekoyuni.SimpleEnemyMod.entity.ai.orders.OrderType.FOLLOW_COMMANDER
                                || ord == net.nekoyuni.SimpleEnemyMod.entity.ai.orders.OrderType.FORM_WEDGE
                                || ord == net.nekoyuni.SimpleEnemyMod.entity.ai.orders.OrderType.FORM_COLUMN) {
                            drvPmc.setOrder(net.nekoyuni.SimpleEnemyMod.entity.ai.orders.OrderType.HOLD_POSITION);
                        }
                    }
                    boolean plane = HullClassifier.isAirplaneHull(veh);
                    boolean ship = HullClassifier.isShipHull(veh);
                    byte padKind = plane ? DepotSavedData.KIND_RUNWAY
                            : (ship ? DepotSavedData.KIND_PIER : DepotSavedData.KIND_DEPOT);
                    double padSnap = plane ? 12.0D : (ship ? 14.0D : 10.0D);
                    String padName = plane ? "Runway " : (ship ? "Pier " : "Depot ");
                    // Clicking on or near an own/team Depot, Runway, or Pier pad docks cleanly & binds Home Pad
                    BlockPos exactPad = DepotSavedData.get(level).findNearestForKind(
                            level, targetPos, padSnap, sender.getUUID(), padKind);
                    if (exactPad != null) {
                        BoardVehicleGoal.setHomeDepot(driver, veh, exactPad);
                        DriveHelicopterGoal.clearHeliOrders(driver);
                        DriveAirplaneGoal.clearPlaneOrders(driver);
                        BoardVehicleGoal.clearParkFieldSpot(driver);
                        if (isDepotPadFree(level, exactPad, veh, reservedDepots)) {
                            reservedDepots.add(exactPad);
                            BoardVehicleGoal.setParkDepot(driver, exactPad);
                            lastLabel = padName + exactPad.getX() + ", " + exactPad.getZ();
                        } else {
                            BoardVehicleGoal.setDepotQueuePos(driver, exactPad, false);
                            lastLabel = padName + exactPad.getX() + ", " + exactPad.getZ() + " (queued)";
                        }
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
                        DriveAirplaneGoal.orderParkAt(driver, spot);
                    } else if (heli) {
                        BoardVehicleGoal.clearParkFieldSpot(driver);
                        DriveHelicopterGoal.orderParkAt(driver, spot);
                    } else {
                        DriveHelicopterGoal.clearHeliOrders(driver);
                        DriveAirplaneGoal.clearPlaneOrders(driver);
                        BoardVehicleGoal.setParkFieldSpot(driver, spot);
                    }
                    lastLabel = spot.getX() + ", " + spot.getZ();
                    affected++;
                }
                case PRESET_HOLD, PRESET_ESCORT, PRESET_PATROL, PRESET_RTB -> {
                    VehicleEntity ucavPreset = !mob.isPassenger() ? UcavSupport.resolveClaimedUcav(mob) : null;
                    VehicleEntity veh = mob.getVehicle() instanceof VehicleEntity mv ? mv : ucavPreset;
                    if (veh == null
                            || (!HullClassifier.isDrivableGroundHull(veh)
                            && !HullClassifier.isHelicopterHull(veh)
                            && !HullClassifier.isAirplaneHull(veh)
                            && !HullClassifier.isShipHull(veh)
                            && !HullClassifier.isEmplacement(veh))) {
                        continue;
                    }
                    Mob driver = ucavPreset != null ? mob : (veh.getFirstPassenger() instanceof Mob m ? m : mob);
                    if (!seenParkVehicles.add(veh.getId())) continue;
                    if (!UnitCrewAdapter.isSameOwnerOrSquad(driver, sender)) continue;
                    boolean heli = HullClassifier.isHelicopterHull(veh);
                    boolean plane = HullClassifier.isAirplaneHull(veh);
                    boolean ship = HullClassifier.isShipHull(veh);

                    if (action == PacketSbwOrder.Action.PRESET_HOLD) {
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
                    } else if (action == PacketSbwOrder.Action.PRESET_ESCORT) {
                        if ((plane || heli) && (veh.onGround()
                                || (plane ? DriveAirplaneGoal.isPlaneParked(driver) : DriveHelicopterGoal.isHeliParked(driver)))
                                && !VehicleWeapons.hasFuelForFlight(veh, driver)) {
                            sender.displayClientMessage(Component.literal(
                                    "Cannot launch " + veh.getDisplayName().getString()
                                            + ": 0% fuel/energy — recharge first!").withStyle(ChatFormatting.RED), true);
                            continue;
                        }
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
                    } else if (action == PacketSbwOrder.Action.PRESET_PATROL) {
                        if ((plane || heli) && (veh.onGround()
                                || (plane ? DriveAirplaneGoal.isPlaneParked(driver) : DriveHelicopterGoal.isHeliParked(driver)))
                                && !VehicleWeapons.hasFuelForFlight(veh, driver)) {
                            sender.displayClientMessage(Component.literal(
                                    "Cannot launch " + veh.getDisplayName().getString()
                                            + ": 0% fuel/energy — recharge first!").withStyle(ChatFormatting.RED), true);
                            continue;
                        }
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
                        if (driver instanceof PmcUnitEntity drvPmc) {
                            var ord = drvPmc.getOrder();
                            if (ord == net.nekoyuni.SimpleEnemyMod.entity.ai.orders.OrderType.MOVE_TO_POSITION
                                    || ord == net.nekoyuni.SimpleEnemyMod.entity.ai.orders.OrderType.FOLLOW_COMMANDER
                                    || ord == net.nekoyuni.SimpleEnemyMod.entity.ai.orders.OrderType.FORM_WEDGE
                                    || ord == net.nekoyuni.SimpleEnemyMod.entity.ai.orders.OrderType.FORM_COLUMN) {
                                drvPmc.setOrder(net.nekoyuni.SimpleEnemyMod.entity.ai.orders.OrderType.HOLD_POSITION);
                            }
                        }
                        byte padKind = plane ? DepotSavedData.KIND_RUNWAY
                                : (ship ? DepotSavedData.KIND_PIER : DepotSavedData.KIND_DEPOT);
                        double searchR = (plane || ship) ? 512.0D : 256.0D;
                        String padName = plane ? "Runway " : (ship ? "Pier " : "Depot ");
                        BlockPos anchor = veh.blockPosition();
                        BlockPos pad = BoardVehicleGoal.resolvePreferredPad(level, driver, veh, anchor, searchR,
                                sender.getUUID(), padKind, cand -> isDepotPadFree(level, cand, veh, reservedDepots));
                        if (pad != null) {
                            reservedDepots.add(pad);
                            DriveHelicopterGoal.clearHeliOrders(driver);
                            DriveAirplaneGoal.clearPlaneOrders(driver);
                            BoardVehicleGoal.setParkDepot(driver, pad);
                            lastLabel = padName + pad.getX() + ", " + pad.getZ();
                            affected++;
                        } else if (ClassSystemConfig.sbwDepotParkQueueWhenBusy()) {
                            BlockPos busy = BoardVehicleGoal.resolvePreferredBusyPad(level, driver, veh, anchor, searchR,
                                    sender.getUUID(), padKind);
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
        sendOrderFeedback(sender, action, affected, outOfRange, lastLabel, targetPos);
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
        SbwArtilleryRadioHooks.setVehicleCrewFireMission(artillery, ownerId, targetPos, expiryTick, salvoCount);
    }

    static void handleAttackEntityOrder(ServerLevel level, ServerPlayer sender,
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
                    if ((activeVeh.onGround() || DriveAirplaneGoal.isPlaneParked(driver))
                            && !VehicleWeapons.hasFuelForFlight(activeVeh, driver)) {
                        sender.displayClientMessage(Component.literal(
                                "Cannot scramble " + activeVeh.getDisplayName().getString()
                                        + ": 0% fuel/energy!").withStyle(ChatFormatting.RED), true);
                        continue;
                    }
                    if (activeVeh.onGround() || DriveAirplaneGoal.isPlaneParked(driver)) {
                        DriveAirplaneGoal.orderTakeoff(driver);
                    } else {
                        DriveAirplaneGoal.clearPlaneOrders(driver);
                    }
                } else if (HullClassifier.isHelicopterHull(activeVeh)) {
                    if ((activeVeh.onGround() || DriveHelicopterGoal.isHeliParked(driver))
                            && !VehicleWeapons.hasFuelForFlight(activeVeh, driver)) {
                        sender.displayClientMessage(Component.literal(
                                "Cannot launch " + activeVeh.getDisplayName().getString()
                                        + ": 0% fuel/energy!").withStyle(ChatFormatting.RED), true);
                        continue;
                    }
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
                    boolean isAaOrRadar = HullClassifier.roleOf(activeVeh) == HullClassifier.Role.SPAA
                            || HullClassifier.isAirDefense(activeVeh)
                            || UltimaRatioCompat.isRadarVehicle(activeVeh);
                    for (Entity p : activeVeh.getPassengers()) {
                        if (p instanceof PmcUnitEntity crewPmc && UnitCrewAdapter.isSameOwnerOrSquad(crewPmc, sender)) {
                            applyDesignatedAttack(crewPmc, livingTarget, targetVehId);
                        }
                    }
                    if (isAaOrRadar && RadarDatalink.isAirRadarContact(lockEnt)) {
                        RadarDatalink.recordLockedTarget(level, sender.getUUID(), lockEnt);
                        if (UltimaRatioCompat.isRadarVehicle(activeVeh)) {
                            UltimaRatioCompat.lockRadarOnTarget(activeVeh, lockEnt.getId());
                        }
                    }
                    if (isArty || isPlane) {
                        long expiry = level.getGameTime() + 20L * 180L;
                        SbwArtilleryRadioHooks.setVehicleCrewEntityFireMission(activeVeh, sender.getUUID(), lockEnt, expiry,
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

    static void applyDesignatedAttack(PmcUnitEntity pmc,
                                      @Nullable net.minecraft.world.entity.LivingEntity livingTarget,
                                      int targetVehId) {
        BoardVehicleGoal.clearParkDepot(pmc);
        BoardVehicleGoal.clearParkFieldSpot(pmc);
        if (pmc.level() instanceof ServerLevel sl) {
            BoardVehicleGoal.markRtbCooldown(pmc, sl.getGameTime() + 20L * 45L);
        }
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

    static void clearCrewDutyAndMission(ServerLevel level, VehicleEntity veh, Mob driver, ServerPlayer sender) {
        SbwArtilleryRadioHooks.clearVehicleCrewFireMission(veh, sender);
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

    static boolean isDepotPadFree(ServerLevel level, BlockPos pad, VehicleEntity self, Set<BlockPos> reserved) {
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

    private static void sendOrderFeedback(ServerPlayer sender, PacketSbwOrder.Action action, int affected,
                                          int outOfRange, String label, @Nullable BlockPos pos) {
        if (affected > 0) {
            String msg = switch (action) {
                case BOARD_NEAREST_VEHICLE -> affected + " unit(s) ordered to board " + (label.isEmpty() ? "vehicle" : label);
                case DISMOUNT_VEHICLE -> affected + " unit(s) ordered to dismount";
                case MAN_NEAREST_MORTAR -> affected + " unit(s) assigned to " + (label.isEmpty() ? "mortar/launcher" : label);
                case FIRE_MISSION -> "Fire mission locked on [" + (pos != null ? pos.getX() + ", " + pos.getZ() : "?")
                        + "] (" + affected + " unit(s))";
                case CANCEL_FIRE_MISSION -> "Fire mission cancelled (" + affected + " unit(s))";
                case PARK_AT_DEPOT -> "Parking & resupplying at [" + label + "]";
                case ASSIGN_HOME_PAD -> "Home parking pad bound -> [" + label + "] (" + affected + " vehicle(s))";
                case OPERATE_DRONE -> affected + " unit(s) operating " + (label.isEmpty() ? "drone" : label);
                case DRONE_STRIKE -> "Drone strike/recon locked on [" + (pos != null ? pos.getX() + ", " + pos.getZ() : "?")
                        + "] (" + affected + " drone(s))";
                case HELI_LAND_HERE -> "Landing aircraft at [" + label + "]";
                case HELI_TAKEOFF -> "Aircraft launching / holding station";
                case PARK_AT_POS -> "Parking " + affected + " vehicle(s) at [" + label + "]";
                case PRESET_HOLD -> "Preset HOLD -> " + affected + " vehicle(s)";
                case PRESET_ESCORT -> "Preset ESCORT -> " + affected + " vehicle(s) following commander";
                case PRESET_PATROL -> "Preset PATROL -> " + affected + " vehicle(s) around " + label;
                case PRESET_RTB -> "Preset RTB -> " + affected + " vehicle(s) returning to " + label;
                default -> "";
            };
            if (!msg.isEmpty()) {
                sender.displayClientMessage(Component.literal(msg).withStyle(ChatFormatting.GREEN), true);
            }
        } else if (outOfRange > 0) {
            String err = (action == PacketSbwOrder.Action.PARK_AT_DEPOT || action == PacketSbwOrder.Action.PRESET_RTB)
                    ? "No free Vehicle Depot / Runway / Pier Pad found within range."
                    : (action == PacketSbwOrder.Action.ASSIGN_HOME_PAD
                            ? "No matching Depot / Runway / Pier Pad at clicked location."
                            : "Target out of range! Increase range in config or move closer.");
            sender.displayClientMessage(
                    Component.literal(err).withStyle(ChatFormatting.RED), true);
        } else if (action == PacketSbwOrder.Action.BOARD_NEAREST_VEHICLE) {
            sender.displayClientMessage(
                    Component.literal("No available ground vehicle within 32 blocks.")
                            .withStyle(ChatFormatting.YELLOW), true);
        } else if (action == PacketSbwOrder.Action.MAN_NEAREST_MORTAR) {
            sender.displayClientMessage(
                    Component.literal("No mortar or Type 63 within 32 blocks.")
                            .withStyle(ChatFormatting.YELLOW), true);
        } else if (action == PacketSbwOrder.Action.OPERATE_DRONE || action == PacketSbwOrder.Action.DRONE_STRIKE) {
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

    static boolean canBoardVehicle(ServerLevel level, Mob requester, VehicleEntity vehicle) {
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
    static final class LevelEntitySnapshot {
        final long gameTime;
        final List<DroneEntity> drones = new ArrayList<>();
        final List<VehicleEntity> vehicles = new ArrayList<>();
        final List<Mob> crewMobs = new ArrayList<>();
        final List<Entity> smokeEntities = new ArrayList<>();
        final List<Entity> mineEntities = new ArrayList<>();
        final List<com.atsuishio.superbwarfare.entity.projectile.MissileProjectile> missiles = new ArrayList<>();
        final Map<java.util.UUID, List<Mob>> mortarClaims = new java.util.HashMap<>();

        LevelEntitySnapshot(long gameTime) {
            this.gameTime = gameTime;
        }
    }

    private static final Map<ServerLevel, LevelEntitySnapshot> SNAPSHOT_CACHE =
            Collections.synchronizedMap(new java.util.WeakHashMap<>());

    static LevelEntitySnapshot snapshotOf(ServerLevel level) {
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
            } else if (e instanceof M18SmokeGrenadeEntity || e instanceof SmokeDecoyEntity) {
                snap.smokeEntities.add(e);
            } else if (e instanceof com.atsuishio.superbwarfare.entity.projectile.MissileProjectile mp) {
                snap.missiles.add(mp);
            } else if (MinefieldTracker.isSbwMine(e)) {
                snap.mineEntities.add(e);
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
        Set<Integer> lockedIds = RadarDatalink.collectLockedEntityIdsFor(level, viewer);
        Set<Integer> radarAirIds = RadarDatalink.collectRadarAirEntityIdsFor(level, viewer);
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
            boolean dLocked = lockedIds.contains(d.getId());
            if (alleg != 1 && alleg != 3 && !dLocked && !radarAirIds.contains(d.getId())
                    && !isVehicleSpotted(d, viewer, radars, reconDrones)) {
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
                    droneFuel, false, "", 0, dTargetX, dTargetZ, dLocked));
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
            boolean vLocked = lockedIds.contains(v.getId());
            if (crewAlleg != 1 && crewAlleg != 3 && !vLocked && !radarAirIds.contains(v.getId())
                    && !isVehicleSpotted(v, viewer, radars, reconDrones)) {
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
            boolean vRadarLinked = (crewAlleg == 1 || crewAlleg == 3)
                    && RadarDatalink.isLinkedToAlliedRadar(level, v, leadCrew);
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
                    targetZ,
                    vLocked,
                    vRadarLinked));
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
        SbwDepotService.serviceDepotVehicle(level, pos, depot, entity);
    }

    public static void tickArtillerySupport(ServerLevel level) {
        ArtillerySupportTracker.tickLevel(level);
        com.poseidon.sem_classsystem.compat.sbw.air.HeliTransportSupport.tickPlayerRappels(level);
        long now = level.getGameTime();
        if (now % 10L == 5L) {
            LevelEntitySnapshot snap = snapshotOf(level);
            if (now % 20L == 5L) {
                UltimaRatioCompat.tickUnmannedDeployedRadars(level, snap.vehicles);
            }
            for (Entity s : snap.smokeEntities) {
                if (s instanceof M18SmokeGrenadeEntity m18 && m18.tickCount >= 35) {
                    com.poseidon.sem_classsystem.world.SmokeVision.registerCloud(
                            level, "sbw_m18:" + m18.getId(),
                            m18.position().add(0.0D, 1.4D, 0.0D), 6.5D, 160);
                } else if (s instanceof SmokeDecoyEntity decoy && decoy.getReleaseSmoke()) {
                    com.poseidon.sem_classsystem.world.SmokeVision.registerCloud(
                            level, "sbw_decoy:" + decoy.getId(),
                            decoy.position().add(0.0D, 1.5D, 0.0D), 7.5D, 180);
                }
            }
            MinefieldTracker.syncLevelMines(level, snap.mineEntities);
        }
        if (now % 100L == 0L) {
            LevelEntitySnapshot snap = snapshotOf(level);
            EnemyCommanderCoordinator.tick(level, snap.vehicles, snap.crewMobs);
        }
    }

    private static void handleLayMinefieldOrder(ServerLevel level, ServerPlayer sender,
                                                int[] unitIds, @Nullable BlockPos targetPos) {
        if (targetPos == null) return;
        int affected = 0;
        int noMines = 0;
        for (int unitId : unitIds) {
            Entity e = level.getEntity(unitId);
            if (!(e instanceof Mob mob) || !mob.isAlive() || mob.isPassenger()
                    || !UnitCrewAdapter.isCrewCapable(mob)) continue;
            if (!UnitCrewAdapter.isSameOwnerOrSquad(mob, sender)) continue;
            int rowOffset = (affected == 0) ? 0 : ((affected % 2 == 1) ? ((affected + 1) / 2) : -(affected / 2));
            if (LayMineGoal.orderLayMinefield(mob, targetPos, 5, rowOffset)) {
                affected++;
            } else {
                noMines++;
            }
        }
        if (affected > 0) {
            sender.displayClientMessage(Component.literal(
                    "Laying minefield at [" + targetPos.getX() + ", " + targetPos.getZ()
                            + "] (" + affected + " sapper(s))")
                    .withStyle(ChatFormatting.YELLOW), true);
        } else if (noMines > 0) {
            sender.displayClientMessage(Component.literal(
                    "No mines found — give units TM-62, PTKM-1R, Claymore, or BLU-43 mines (or place a Supply Crate nearby).")
                    .withStyle(ChatFormatting.RED), true);
        }
    }

    public static void appendVehicleWailaData(Entity entity, net.minecraft.nbt.CompoundTag tag) {
        if (!(entity instanceof VehicleEntity v) || v.isWreck()) return;
        HullClassifier.VehicleRoleInfo info = HullClassifier.describeVehicleEntity(v);
        tag.putBoolean("semcs_veh", true);
        tag.putString("semcs_veh_code", info.roleCode());
        tag.putString("semcs_veh_role", info.roleName());
        tag.putInt("semcs_veh_color", info.colorRgb());
        tag.putString("semcs_veh_caps", String.join(" • ", info.tags()));
        tag.putString("semcs_veh_pack", info.packName());
        tag.putInt("semcs_veh_crew", v.getPassengers().size());
        tag.putInt("semcs_veh_maxcrew", Math.max(1, v.getMaxPassengers()));
        if (v.hasEnergyStorage() && v.getMaxEnergy() > 0) {
            int pct = net.minecraft.util.Mth.clamp(
                    (int) Math.round(100.0D * v.getEnergy() / v.getMaxEnergy()), 0, 100);
            tag.putInt("semcs_veh_fuel", pct);
        } else {
            tag.putInt("semcs_veh_fuel", -1);
        }
        String st = VehicleCrewCoordinator.getVehicleStatus(v);
        if (st != null && !st.isEmpty()) {
            tag.putString("semcs_veh_status", st);
        }
    }

    public static List<com.poseidon.sem_classsystem.map.DepotPadMarker> collectDepotPadMarkers(
            ServerLevel level, ServerPlayer viewer) {
        return SbwDepotService.collectDepotPadMarkers(level, viewer);
    }

    private static void handleNavalAndLogiOrders(ServerLevel level, ServerPlayer sender,
                                                 PacketSbwOrder.Action action, int[] unitIds,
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

            if (action == PacketSbwOrder.Action.SHIP_BEACH_ASSAULT) {
                if (!HullClassifier.isShipHull(veh) || UltimaRatioCompat.isTriomphant(veh) || targetPos == null) continue;
                BoardVehicleGoal.clearParkDepot(driver);
                BoardVehicleGoal.clearParkFieldSpot(driver);
                UnitCrewAdapter.data(driver).putLong(DriveShipGoal.NBT_AMPHIB_DEST, targetPos.asLong());
                detail = targetPos.getX() + ", " + targetPos.getZ();
                affected++;
            } else if (action == PacketSbwOrder.Action.SUB_TOGGLE_DEPTH) {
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
            } else if (action == PacketSbwOrder.Action.TOGGLE_LOGISTICS_MODE) {
                if (!HullClassifier.isDrivableGroundHull(veh) && !HullClassifier.isShipHull(veh)) continue;
                if (UltimaRatioCompat.isTriomphant(veh)) continue;
                boolean on = LogisticsTruckGoal.toggle(driver);
                detail = on ? "ON" : "OFF";
                affected++;
            }
        }
        if (affected > 0) {
            String msg = switch (action) {
                case SHIP_BEACH_ASSAULT -> "Beach assault -> [" + detail + "] (" + affected + " boat(s))";
                case SUB_TOGGLE_DEPTH -> "SSBN order -> " + detail + " (" + affected + ")";
                default -> "Logistics Shuttle Mode -> " + detail + " (" + affected + " vehicle(s))";
            };
            sender.displayClientMessage(Component.literal(msg).withStyle(ChatFormatting.AQUA), true);
        }
    }

    public static void syncLoadedBatteries(ServerLevel level) {
        SbwArtilleryRadioHooks.syncLoadedBatteries(level);
    }

    public static java.util.List<com.poseidon.sem_classsystem.network.PacketOpenArtilleryRadio.BatteryEntry> collectArtilleryBatteries(ServerPlayer player) {
        return SbwArtilleryRadioHooks.collectArtilleryBatteries(player);
    }

    public static java.util.List<com.poseidon.sem_classsystem.network.PacketOpenArtilleryRadio.TargetEntry> collectRadioTargets(ServerPlayer player) {
        return SbwArtilleryRadioHooks.collectRadioTargets(player);
    }

    static int applyRadioFireMissionLoaded(ServerLevel level, java.util.UUID ownerUuid, Mob mob,
                                           BlockPos targetPos, int rounds,
                                           int shellMode, int arcMode, int patternMode,
                                           int airWeaponMode, boolean autoY) {
        return SbwArtilleryRadioHooks.applyRadioFireMissionLoaded(level, ownerUuid, mob, targetPos,
                rounds, shellMode, arcMode, patternMode, airWeaponMode, autoY);
    }

    public static boolean orderArtilleryRadioFire(ServerPlayer player, int selectedUnitId,
                                                  @Nullable java.util.UUID selectedUuid,
                                                  java.util.List<java.util.UUID> selectedUuids,
                                                  BlockPos targetPos,
                                                  int salvoCount, int shellMode, int arcMode,
                                                  int patternMode, int airWeaponMode, boolean autoY) {
        return SbwArtilleryRadioHooks.orderArtilleryRadioFire(player, selectedUnitId, selectedUuid,
                selectedUuids, targetPos, salvoCount, shellMode, arcMode, patternMode, airWeaponMode, autoY);
    }

    public static boolean orderArtilleryRadioFireEntity(ServerPlayer player, int selectedUnitId,
                                                        @Nullable java.util.UUID selectedUuid,
                                                        java.util.List<java.util.UUID> selectedUuids,
                                                        int targetEntityId, @Nullable java.util.UUID targetEntityUuid,
                                                        int salvoCount, int shellMode, int arcMode,
                                                        int patternMode, int airWeaponMode) {
        return SbwArtilleryRadioHooks.orderArtilleryRadioFireEntity(player, selectedUnitId, selectedUuid,
                selectedUuids, targetEntityId, targetEntityUuid, salvoCount, shellMode, arcMode, patternMode, airWeaponMode);
    }

    public static void cancelArtilleryRadioFire(ServerPlayer player, int selectedUnitId,
                                                @Nullable java.util.UUID selectedUuid,
                                                java.util.List<java.util.UUID> selectedUuids) {
        SbwArtilleryRadioHooks.cancelArtilleryRadioFire(player, selectedUnitId, selectedUuid, selectedUuids);
    }

    public static void clearPoolBags() {
        SbwRaidSupportSpawner.clearPoolBags();
    }

    public static void onServerStopping() {
        SbwRaidSupportSpawner.clearPoolBags();
        SNAPSHOT_CACHE.clear();
        ArtillerySupportTracker.clearAll();
        HullClassifier.clearWorldState();
        VehicleWeapons.clearThreadCaches();
        com.poseidon.sem_classsystem.compat.sbw.air.HeliFlightController.clearAll();
        com.poseidon.sem_classsystem.compat.sbw.air.AircraftCountermeasures.clearAll();
        PlaneFlightController.clearAll();
        ShipMotionController.clearAll();
        EnemyCommanderCoordinator.clearAll();
        UcavSupport.clearAll();
        RadarDatalink.clearAll();
        EnhancedFallingTreesCompat.clearCache();
        IaBoardingCompat.clear();
        MinefieldTracker.clearAll();
        com.poseidon.sem_classsystem.compat.sbw.air.HeliTransportSupport.clearPlayerRappels();
        CLIENT_TURRET_SYNC_TICK.clear();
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

    public static void trySpawnHostileRaidSupport(ServerLevel level, Mob unit, BlockPos spawnPos, boolean isCommander) {
        SbwRaidSupportSpawner.trySpawnHostileRaidSupport(level, unit, spawnPos, isCommander);
    }

    public static boolean tryTeleportMountedCrew(ServerLevel level, Mob unit, double x, double y, double z,
                                                 Set<Integer> movedVehicles) {
        return SbwRaidSupportSpawner.tryTeleportMountedCrew(level, unit, x, y, z, movedVehicles);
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

    private static final java.util.Map<Integer, Long> CLIENT_TURRET_SYNC_TICK =
            new java.util.concurrent.ConcurrentHashMap<>();

    public static void applyClientTurretSync(net.minecraft.world.level.Level level, int vehicleId,
                                             float turretYRot, float turretXRot,
                                             float gunYRot, float gunXRot, boolean snap) {
        if (level == null || !level.isClientSide()) return;
        Entity entity = level.getEntity(vehicleId);
        if (!(entity instanceof VehicleEntity vehicle) || vehicle.isWreck()) return;
        if (CLIENT_TURRET_SYNC_TICK.size() > 256) {
            CLIENT_TURRET_SYNC_TICK.clear();
        }
        CLIENT_TURRET_SYNC_TICK.put(vehicleId, level.getGameTime());
        if (snap || Math.abs(net.minecraft.util.Mth.degreesDifference(vehicle.getTurretYRotO(), turretYRot)) > 45.0F) {
            vehicle.setTurretYRotO(turretYRot);
        }
        if (snap || Math.abs(vehicle.getTurretXRotO() - turretXRot) > 45.0F) {
            vehicle.setTurretXRotO(turretXRot);
        }
        if (snap || Math.abs(net.minecraft.util.Mth.degreesDifference(vehicle.getGunYRotO(), gunYRot)) > 45.0F) {
            vehicle.setGunYRotO(gunYRot);
        }
        if (snap || Math.abs(vehicle.getGunXRotO() - gunXRot) > 45.0F) {
            vehicle.setGunXRotO(gunXRot);
        }
        vehicle.setTurretYRot(turretYRot);
        vehicle.setTurretXRot(turretXRot);
        vehicle.setGunYRot(gunYRot);
        vehicle.setGunXRot(gunXRot);
    }

    public static boolean hasRecentClientTurretSync(net.minecraft.world.level.Level level, int vehicleId) {
        if (level == null || !level.isClientSide()) return false;
        Long ts = CLIENT_TURRET_SYNC_TICK.get(vehicleId);
        if (ts == null) return false;
        long age = level.getGameTime() - ts;
        if (age >= 0L && age <= 8L) return true;
        CLIENT_TURRET_SYNC_TICK.remove(vehicleId, ts);
        return false;
    }
}
