package com.poseidon.sem_classsystem.compat.sbw;

import com.atsuishio.superbwarfare.data.vehicle.subdata.SeatInfo;
import com.atsuishio.superbwarfare.entity.vehicle.DroneEntity;
import com.atsuishio.superbwarfare.entity.vehicle.MortarEntity;
import com.atsuishio.superbwarfare.entity.vehicle.Type63Entity;
import com.atsuishio.superbwarfare.entity.vehicle.base.VehicleEntity;
import com.atsuishio.superbwarfare.tools.EntityFindUtil;
import com.poseidon.sem_classsystem.block.VehicleDepotBlockEntity;
import com.poseidon.sem_classsystem.compat.sbw.air.DriveHelicopterGoal;
import com.poseidon.sem_classsystem.compat.sbw.ground.BailOutVehicleGoal;
import com.poseidon.sem_classsystem.compat.sbw.ground.BoardVehicleGoal;
import com.poseidon.sem_classsystem.compat.sbw.ground.DriveVehicleGoal;
import com.poseidon.sem_classsystem.compat.sbw.ground.ManEmplacementGoal;
import com.poseidon.sem_classsystem.compat.sbw.ground.ManType63Goal;
import com.poseidon.sem_classsystem.compat.sbw.ground.SeekAbandonedVehicleGoal;
import com.poseidon.sem_classsystem.compat.sbw.ground.TurretGunnerGoal;
import com.poseidon.sem_classsystem.config.ClassSystemConfig;
import net.minecraft.ChatFormatting;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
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

    private SbwAiHooks() {}

    public static void registerGoals(Mob mob) {
        if (!UnitCrewAdapter.isCrewCapable(mob)) return;
        mob.goalSelector.addGoal(0, new BailOutVehicleGoal(mob));
        mob.goalSelector.addGoal(1, new DriveHelicopterGoal(mob));
        mob.goalSelector.addGoal(1, new DriveVehicleGoal(mob));
        mob.goalSelector.addGoal(1, new TurretGunnerGoal(mob));
        mob.goalSelector.addGoal(1, new ManEmplacementGoal(mob));
        mob.goalSelector.addGoal(1, new BoardVehicleGoal(mob));
        mob.goalSelector.addGoal(2, new SeekAbandonedVehicleGoal(mob));
        mob.goalSelector.addGoal(2, new ManMortarGoal(mob));
        mob.goalSelector.addGoal(2, new ManType63Goal(mob));
        mob.goalSelector.addGoal(2, new OperateDroneGoal(mob));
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
        return entity != null && HullClassifier.isHelicopterHull(entity.getVehicle());
    }

    @Nullable
    public static String getUnitSbwBadge(Mob mob) {
        if (mob.getVehicle() instanceof VehicleEntity v) {
            if (HullClassifier.isHelicopterHull(v)) return "HELI";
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
        for (int unitId : unitIds) {
            Entity e = level.getEntity(unitId);
            if (!(e instanceof Mob mob) || !mob.isAlive() || !UnitCrewAdapter.isCrewCapable(mob)) continue;
            if (!UnitCrewAdapter.isSameOwnerOrSquad(mob, sender)) continue;

            switch (actionOrdinal) {
                case 0 -> {
                    if (!UnitCrewAdapter.canUseVehicles(mob) && !UnitCrewAdapter.canFlyHelicopters(mob)) continue;
                    VehicleEntity targetVeh = null;
                    if (targetEntityId >= 0 && level.getEntity(targetEntityId) instanceof VehicleEntity ve
                            && !ve.isWreck() && HullClassifier.isBoardableVehicle(ve)
                            && !HullClassifier.isMortar(ve) && !HullClassifier.isType63(ve)
                            && canBoardVehicle(level, mob, ve)) {
                        targetVeh = ve;
                    } else {
                        java.util.UUID lastParked = BoardVehicleGoal.getLastParkedVehicleUuid(mob);
                        if (lastParked != null && level.getEntity(lastParked) instanceof VehicleEntity prev
                                && prev.isAlive() && !prev.isWreck() && HullClassifier.isBoardableVehicle(prev)
                                && !HullClassifier.isType63(prev)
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
                        DroneSupport.releaseClaim(mob);
                        MortarSupport.releaseClaim(mob);
                        BoardVehicleGoal.clearParkDepot(mob);
                        BoardVehicleGoal.clearParkFieldSpot(mob);
                        DriveHelicopterGoal.clearHeliOrders(mob);
                        BoardVehicleGoal.assignVehicle(mob, targetVeh, -1);
                        lastLabel = targetVeh.getDisplayName().getString();
                        affected++;
                    }
                }
                case 1 -> {
                    BoardVehicleGoal.clearVehicle(mob);
                    BoardVehicleGoal.clearParkDepot(mob);
                    BoardVehicleGoal.clearParkFieldSpot(mob);
                    DriveHelicopterGoal.clearHeliOrders(mob);
                    DroneSupport.releaseClaim(mob);
                    MortarSupport.releaseClaim(mob);
                    if (mob.getVehicle() instanceof VehicleEntity) {
                        mob.stopRiding();
                    }
                    affected++;
                }
                case 2 -> {
                    if (!UnitCrewAdapter.canUseMortars(mob)) continue;
                    DroneSupport.releaseClaim(mob);
                    VehicleEntity launcher = null;
                    if (targetEntityId >= 0 && level.getEntity(targetEntityId) instanceof VehicleEntity ve
                            && ve.isAlive() && (ve instanceof MortarEntity || ve instanceof Type63Entity)) {
                        launcher = ve;
                    } else {
                        BlockPos anchor = targetPos != null ? targetPos : mob.blockPosition();
                        launcher = findNearestIndirectLauncher(level, anchor, 32.0D);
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
                            && HullClassifier.roleOf(v) == HullClassifier.Role.ARTILLERY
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
                        VehicleEntity launcher = findNearestIndirectLauncher(level, mob.blockPosition(), 24.0D);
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
                            && HullClassifier.roleOf(v) == HullClassifier.Role.ARTILLERY) {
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
                    if (!(mob.getVehicle() instanceof VehicleEntity veh)
                            || (!HullClassifier.isDrivableGroundHull(veh) && !HullClassifier.isHelicopterHull(veh))) {
                        continue;
                    }
                    if (!(veh.getFirstPassenger() instanceof Mob driver)) continue;
                    if (!seenParkVehicles.add(veh.getId())) continue;
                    if (!UnitCrewAdapter.isSameOwnerOrSquad(driver, sender)) continue;
                    BlockPos anchor = targetPos != null ? targetPos : veh.blockPosition();
                    BlockPos pad = DepotSavedData.get(level).findNearestFreeFor(
                            level, anchor, 256.0D, sender.getUUID(),
                            cand -> isDepotPadFree(level, cand, veh, reservedDepots),
                            true);
                    if (pad == null) {
                        outOfRange++;
                        continue;
                    }
                    reservedDepots.add(pad);
                    DriveHelicopterGoal.clearHeliOrders(driver);
                    BoardVehicleGoal.clearParkFieldSpot(driver);
                    BoardVehicleGoal.setParkDepot(driver, pad);
                    lastLabel = pad.getX() + ", " + pad.getZ();
                    affected++;
                }
                case 6 -> {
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
                    if (targetPos == null || !UnitCrewAdapter.canUseDrones(mob)) continue;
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
                        BlockPos resolvedTarget = targetPos.getY() <= -999
                                ? new BlockPos(targetPos.getX(),
                                        level.getHeight(net.minecraft.world.level.levelgen.Heightmap.Types.MOTION_BLOCKING,
                                                targetPos.getX(), targetPos.getZ()),
                                        targetPos.getZ())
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
                    if (!(mob.getVehicle() instanceof VehicleEntity veh) || !HullClassifier.isHelicopterHull(veh)) {
                        continue;
                    }
                    if (!(veh.getFirstPassenger() instanceof Mob driver)) continue;
                    if (!seenParkVehicles.add(veh.getId())) continue;
                    if (!UnitCrewAdapter.isSameOwnerOrSquad(driver, sender)) continue;
                    BlockPos basePos = targetPos != null ? targetPos : veh.blockPosition();
                    BlockPos landAt = parkFormationPos(basePos, parkIdx++, 11.0D);
                    BoardVehicleGoal.clearParkDepot(driver);
                    BoardVehicleGoal.clearParkFieldSpot(driver);
                    DriveHelicopterGoal.orderLandAt(driver, landAt);
                    lastLabel = landAt.getX() + ", " + landAt.getZ();
                    affected++;
                }
                case 9 -> {
                    if (!(mob.getVehicle() instanceof VehicleEntity veh) || !HullClassifier.isHelicopterHull(veh)) {
                        continue;
                    }
                    if (!(veh.getFirstPassenger() instanceof Mob driver)) continue;
                    if (!seenParkVehicles.add(veh.getId())) continue;
                    if (!UnitCrewAdapter.isSameOwnerOrSquad(driver, sender)) continue;
                    DriveHelicopterGoal.orderTakeoff(driver);
                    lastLabel = veh.getDisplayName().getString();
                    affected++;
                }
                case 10 -> {
                    if (targetPos == null) continue;
                    if (!(mob.getVehicle() instanceof VehicleEntity veh)
                            || (!HullClassifier.isDrivableGroundHull(veh) && !HullClassifier.isHelicopterHull(veh))) {
                        continue;
                    }
                    if (!(veh.getFirstPassenger() instanceof Mob driver)) continue;
                    if (!seenParkVehicles.add(veh.getId())) continue;
                    if (!UnitCrewAdapter.isSameOwnerOrSquad(driver, sender)) continue;
                    // Clicking on or adjacent to an own/team Depot pad docks into the lot cleanly
                    BlockPos nearPad = DepotSavedData.get(level).findNearestFreeFor(
                            level, targetPos, 4.0D, sender.getUUID(),
                            cand -> isDepotPadFree(level, cand, veh, reservedDepots),
                            false);
                    if (nearPad != null) {
                        reservedDepots.add(nearPad);
                        DriveHelicopterGoal.clearHeliOrders(driver);
                        BoardVehicleGoal.clearParkFieldSpot(driver);
                        BoardVehicleGoal.setParkDepot(driver, nearPad);
                        lastLabel = "Depot " + nearPad.getX() + ", " + nearPad.getZ();
                        affected++;
                        continue;
                    }
                    boolean heli = HullClassifier.isHelicopterHull(veh);
                    BlockPos spot = parkFormationPos(targetPos, parkIdx++, heli ? 11.0D : 7.0D);
                    BoardVehicleGoal.clearParkDepot(driver);
                    if (heli) {
                        BoardVehicleGoal.clearParkFieldSpot(driver);
                        DriveHelicopterGoal.orderLandAt(driver, spot);
                    } else {
                        DriveHelicopterGoal.clearHeliOrders(driver);
                        BoardVehicleGoal.setParkFieldSpot(driver, spot);
                    }
                    lastLabel = spot.getX() + ", " + spot.getZ();
                    affected++;
                }
                default -> {}
            }
        }
        sendOrderFeedback(sender, actionOrdinal, affected, outOfRange, lastLabel, targetPos);
    }

    private static boolean isDepotPadFree(ServerLevel level, BlockPos pad, VehicleEntity self, Set<BlockPos> reserved) {
        if (reserved.contains(pad)) return false;
        if (level.isLoaded(pad)) {
            AABB box = new AABB(pad).inflate(2.6D, 2.5D, 2.6D);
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
                case 5 -> "Parking & resupplying at Depot [" + label + "]";
                case 6 -> affected + " unit(s) operating " + (label.isEmpty() ? "drone" : label);
                case 7 -> "Drone strike/recon locked on [" + (pos != null ? pos.getX() + ", " + pos.getZ() : "?")
                        + "] (" + affected + " drone(s))";
                case 8 -> "Landing helicopter at [" + label + "]";
                case 9 -> "Helicopter launching / holding hover";
                case 10 -> "Parking " + affected + " vehicle(s) at [" + label + "]";
                default -> "";
            };
            if (!msg.isEmpty()) {
                sender.displayClientMessage(Component.literal(msg).withStyle(ChatFormatting.GREEN), true);
            }
        } else if (outOfRange > 0) {
            String err = actionOrdinal == 5
                    ? "No Vehicle Depot Pad found within 256 blocks."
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
        if (HullClassifier.isMortar(vehicle) || HullClassifier.isType63(vehicle)) {
            return true;
        }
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
        boolean canGround = UnitCrewAdapter.canUseVehicles(requester);
        AABB box = new AABB(center).inflate(radius, 12.0D, radius);
        VehicleEntity best = null;
        double bestDistSq = Double.MAX_VALUE;
        for (VehicleEntity v : level.getEntitiesOfClass(VehicleEntity.class, box,
                v -> !v.isWreck() && !HullClassifier.isMortar(v) && !HullClassifier.isType63(v)
                        && v.getPassengers().size() < v.getMaxPassengers()
                        && canBoardVehicle(level, requester, v))) {
            boolean isHeli = HullClassifier.isHelicopterHull(v);
            boolean isGround = HullClassifier.isGroundHull(v);
            if ((isHeli && !canHeli) || (isGround && !canGround) || (!isHeli && !isGround)) continue;
            double dSq = v.distanceToSqr(center.getX() + 0.5D, center.getY(), center.getZ() + 0.5D);
            if (dSq < bestDistSq) {
                bestDistSq = dSq;
                best = v;
            }
        }
        return best;
    }

    @Nullable
    private static VehicleEntity findNearestIndirectLauncher(ServerLevel level, BlockPos center, double radius) {
        AABB box = new AABB(center).inflate(radius, 12.0D, radius);
        VehicleEntity best = null;
        double bestDistSq = Double.MAX_VALUE;
        for (VehicleEntity v : level.getEntitiesOfClass(VehicleEntity.class, box,
                e -> e.isAlive() && (e instanceof MortarEntity || e instanceof Type63Entity))) {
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
        final String dim;
        final long gameTime;
        final List<DroneEntity> drones = new ArrayList<>();
        final List<VehicleEntity> vehicles = new ArrayList<>();
        final List<Mob> crewMobs = new ArrayList<>();
        final Map<java.util.UUID, List<Mob>> mortarClaims = new java.util.HashMap<>();

        LevelEntitySnapshot(String dim, long gameTime) {
            this.dim = dim;
            this.gameTime = gameTime;
        }
    }

    private static LevelEntitySnapshot cachedSnapshot = null;

    private static LevelEntitySnapshot snapshotOf(ServerLevel level) {
        String dim = level.dimension().location().toString();
        long now = level.getGameTime();
        LevelEntitySnapshot cur = cachedSnapshot;
        if (cur != null && cur.gameTime == now && cur.dim.equals(dim)) {
            return cur;
        }
        LevelEntitySnapshot snap = new LevelEntitySnapshot(dim, now);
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
        cachedSnapshot = snap;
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
            out.add(new com.poseidon.sem_classsystem.map.VehicleMarker(
                    d.getId(), d.getX(), d.getY(), d.getZ(), dim,
                    "DRONE", droneLabel,
                    (pilot != null || ctrlPlayer != null) ? 1 : 0, 1,
                    false, hp, alleg, crewIds,
                    (float) ClassSystemConfig.sbwDroneMaxRange()));
        }
        for (VehicleEntity v : snap.vehicles) {
            if (!v.isAlive() || v.isWreck()) continue;
            boolean isMortar = HullClassifier.isMortar(v) || HullClassifier.isType63(v);
            boolean isHeli = HullClassifier.isHelicopterHull(v);
            if (!isMortar && !isHeli && !HullClassifier.isGroundHull(v)) continue;
            HullClassifier.Role role = HullClassifier.roleOf(v);
            String roleTag = isMortar ? "MORTAR" : switch (role) {
                case TANK -> "TANK";
                case IFV_APC -> "IFV";
                case SPAA -> "SPAA";
                case ARTILLERY -> "ARTY";
                case EMPLACEMENT -> "TOW";
                case ATTACK_HELI, TRANSPORT_HELI -> "HELI";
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
                        || p instanceof com.poseidon.sem_classsystem.entity.VdfUnitEntity) {
                    hasFriendly = true;
                } else if (p instanceof Player || (p instanceof Mob m
                        && (UnitCrewAdapter.isHostileFaction(m) || UnitCrewAdapter.isOwned(m)))) {
                    hasHostile = true;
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
            }
            int[] ownedCrewIds = ownedCrew.stream().mapToInt(Integer::intValue).toArray();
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
                    maxFireRange));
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
            if (depot.repairReserve() < 1.0F && consumeRepairItem(level, pos, depot)) {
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

        // 3. Real ammo resupply from pad + 2-block adjacent chests into vehicle ITEM_HANDLER (or FCP hold)
        IItemHandler vehInv = v.getCapability(ForgeCapabilities.ITEM_HANDLER).resolve().orElse(null);
        if (vehInv == null && FcpCompat.hasHold(v)) {
            var hold = FcpCompat.getHold(v);
            if (hold != null) {
                vehInv = new net.minecraftforge.items.wrapper.InvWrapper(hold);
            }
        }
        if (vehInv != null) {
            transferSupplyBatch(depot.itemHandler(), vehInv);
            for (BlockPos p : BlockPos.betweenClosed(pos.offset(-2, 0, -2), pos.offset(2, 1, 2))) {
                if (p.equals(pos)) continue;
                BlockEntity be = level.getBlockEntity(p);
                if (be == null || be instanceof VehicleDepotBlockEntity) continue;
                IItemHandler adj = be.getCapability(ForgeCapabilities.ITEM_HANDLER).resolve().orElse(null);
                if (adj != null) {
                    transferSupplyBatch(adj, vehInv);
                }
            }
        }

        // 4. Vehicle Depot crew rest & rations for mounted owned units
        serviceDepotCrew(level, pos, depot, v);
    }

    private static void serviceDepotCrew(ServerLevel level, BlockPos pos,
                                         VehicleDepotBlockEntity depot, VehicleEntity v) {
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
                ItemStack ration = takeDepotFood(level, pos, depot, pmc);
                if (!ration.isEmpty()) {
                    com.poseidon.sem_classsystem.needs.UnitNeeds.feed(pmc, ration);
                }
            }
        }
    }

    private static ItemStack takeDepotFood(ServerLevel level, BlockPos pos,
                                           VehicleDepotBlockEntity depot, PmcUnitEntity unit) {
        ItemStack fromDepot = extractSafeFoodFromHandler(depot.itemHandler(), unit);
        if (!fromDepot.isEmpty()) return fromDepot;
        for (BlockPos p : BlockPos.betweenClosed(pos.offset(-2, 0, -2), pos.offset(2, 1, 2))) {
            if (p.equals(pos)) continue;
            BlockEntity be = level.getBlockEntity(p);
            if (be == null || be instanceof VehicleDepotBlockEntity) continue;
            IItemHandler adj = be.getCapability(ForgeCapabilities.ITEM_HANDLER).resolve().orElse(null);
            if (adj != null) {
                ItemStack fromAdj = extractSafeFoodFromHandler(adj, unit);
                if (!fromAdj.isEmpty()) return fromAdj;
            }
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

    private static boolean consumeRepairItem(ServerLevel level, BlockPos pos, VehicleDepotBlockEntity depot) {
        if (extractRepairFrom(depot.itemHandler())) return true;
        for (BlockPos p : BlockPos.betweenClosed(pos.offset(-2, 0, -2), pos.offset(2, 1, 2))) {
            if (p.equals(pos)) continue;
            BlockEntity be = level.getBlockEntity(p);
            if (be == null || be instanceof VehicleDepotBlockEntity) continue;
            IItemHandler adj = be.getCapability(ForgeCapabilities.ITEM_HANDLER).resolve().orElse(null);
            if (adj != null && extractRepairFrom(adj)) return true;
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

    private static void transferSupplyBatch(IItemHandler source, IItemHandler target) {
        for (int i = 0; i < source.getSlots(); i++) {
            ItemStack slot = source.getStackInSlot(i);
            if (slot.isEmpty() || isRepairMaterial(slot) || !isVehicleAmmoOrFuel(slot)) continue;
            ItemStack pull = source.extractItem(i, Math.min(8, slot.getCount()), true);
            if (pull.isEmpty()) continue;
            ItemStack rem = ItemHandlerHelper.insertItemStacked(target, pull.copy(), true);
            int fit = pull.getCount() - rem.getCount();
            if (fit > 0) {
                ItemStack actual = source.extractItem(i, fit, false);
                ItemHandlerHelper.insertItemStacked(target, actual, false);
                return; // 1 batch per 10-tick cycle for smooth, low-CPU loading
            }
        }
    }

    private static boolean isVehicleAmmoOrFuel(ItemStack stack) {
        ResourceLocation key = ForgeRegistries.ITEMS.getKey(stack.getItem());
        if (key == null) return false;
        String ns = key.getNamespace();
        return "superbwarfare".equals(ns) || "fcp".equals(ns) || "tacz".equals(ns);
    }

    private static void setVehicleCrewFireMission(VehicleEntity v, java.util.UUID ownerUuid, Vec3 missionVec,
                                                  long expiry, int salvoCount) {
        setVehicleCrewFireMission(v, ownerUuid, missionVec, expiry, salvoCount, 0, 0, 0, false);
    }

    private static void setVehicleCrewFireMission(VehicleEntity v, java.util.UUID ownerUuid, Vec3 missionVec,
                                                  long expiry, int salvoCount,
                                                  int shellMode, int arcMode, int patternMode, boolean autoY) {
        for (Entity p : v.getPassengers()) {
            if (p instanceof Mob m && m.isAlive() && UnitCrewAdapter.isCrewCapable(m)
                    && ownerUuid.equals(UnitCrewAdapter.getOwnerUuid(m))) {
                MortarSupport.setFireMission(m, missionVec, expiry, salvoCount, shellMode, arcMode, patternMode, autoY);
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
    }

    public static void syncLoadedBatteries(ServerLevel level) {
        String dim = level.dimension().location().toString();
        com.poseidon.sem_classsystem.world.ArtilleryBatterySavedData data =
                com.poseidon.sem_classsystem.world.ArtilleryBatterySavedData.get(level);
        for (LiveBattery lb : collectLiveBatteries(level, null)) {
            data.upsert(new com.poseidon.sem_classsystem.world.ArtilleryBatterySavedData.BatteryRecord(
                    lb.rep().getUUID(), lb.ownerUuid(), dim, lb.pos(),
                    lb.roleTag(), lb.name(), lb.minRange(), lb.maxRange(), lb.ammoCount()));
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
            boolean readyToFire
    ) {}

    private static List<LiveBattery> collectLiveBatteries(ServerLevel level, @Nullable java.util.UUID ownerFilter) {
        List<LiveBattery> out = new ArrayList<>();
        Set<Integer> seenArtilleryVehicles = new HashSet<>();
        for (Mob mob : snapshotOf(level).crewMobs) {
            if (!mob.isAlive()) continue;
            java.util.UUID owner = UnitCrewAdapter.getOwnerUuid(mob);
            if (owner == null || (ownerFilter != null && !ownerFilter.equals(owner))) continue;

            if (mob.getVehicle() instanceof VehicleEntity v && !v.isWreck()
                    && HullClassifier.roleOf(v) == HullClassifier.Role.ARTILLERY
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
                out.add(new LiveBattery(rep, owner, v.blockPosition(), "ARTY",
                        v.getDisplayName().getString(), minR, maxR, ammoCount,
                        loadStatus.loadedRounds(), loadStatus.magCapacity(), loadStatus.readyToFire()));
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
                    boolean ready = loaded > 0 && t63.cooldown <= 0;
                    out.add(new LiveBattery(mob, owner, t63.blockPosition(), "TYPE-63",
                            mob.getDisplayName().getString(), 28.0D, maxR, ammoCount,
                            loaded, cap, ready));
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
                    out.add(new LiveBattery(mob, owner, mortar.blockPosition(), "MORTAR",
                            mob.getDisplayName().getString(), 28.0D, maxR, ammoCount,
                            inTube, 1, inTube > 0 && !firingNow));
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
                    lb.roleTag(), lb.name(), lb.minRange(), lb.maxRange(), lb.ammoCount()));
            double dist = Math.sqrt(lb.pos().distSqr(player.blockPosition()));
            out.add(new com.poseidon.sem_classsystem.network.PacketOpenArtilleryRadio.BatteryEntry(
                    lb.rep().getId(), lb.rep().getUUID(), lb.roleTag(), lb.name(),
                    dist, lb.maxRange(), lb.ammoCount(),
                    lb.loadedRounds(), lb.magCapacity(), lb.readyToFire()));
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
                    -1, 0, false));
        }

        out.sort(java.util.Comparator.comparingDouble(
                com.poseidon.sem_classsystem.network.PacketOpenArtilleryRadio.BatteryEntry::distance));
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
                                           int shellMode, int arcMode, int patternMode, boolean autoY) {
        if (!mob.isAlive() || !ownerUuid.equals(UnitCrewAdapter.getOwnerUuid(mob))) return 0;
        double maxR = -1.0D;
        double minR = 28.0D;
        Vec3 origin = mob.position();
        BlockPos originBlock = mob.blockPosition();
        VehicleEntity artyVehicle = null;
        if (mob.getVehicle() instanceof VehicleEntity v && !v.isWreck()
                && HullClassifier.roleOf(v) == HullClassifier.Role.ARTILLERY) {
            artyVehicle = v;
            maxR = VehicleWeapons.computeArtilleryMaxRange(v);
            minR = VehicleWeapons.computeArtilleryMinRange(v);
            origin = v.position();
            originBlock = v.blockPosition();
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
        if (distSq > maxR * maxR || distSq < minR * minR) {
            return -2;
        }
        long durationSec = rounds > 0 ? Math.min(900L, Math.max(60L, rounds * 8L)) : 60L;
        long expiry = level.getGameTime() + 20L * durationSec;
        if (artyVehicle != null) {
            setVehicleCrewFireMission(artyVehicle, ownerUuid, aimVec, expiry, rounds, shellMode, arcMode, patternMode, autoY);
        } else {
            MortarSupport.setFireMission(mob, aimVec, expiry, rounds, shellMode, arcMode, patternMode, autoY);
        }
        ArtillerySupportTracker.trackActive(level, mob.getUUID(), originBlock, targetPos);
        return 1;
    }

    public static boolean orderArtilleryRadioFire(ServerPlayer player, int selectedUnitId,
                                                  @Nullable java.util.UUID selectedUuid, BlockPos targetPos,
                                                  int salvoCount, int shellMode, int arcMode,
                                                  int patternMode, boolean autoY) {
        if (!(player.level() instanceof ServerLevel level)) return false;
        String dim = level.dimension().location().toString();
        Vec3 aimVec = Vec3.atCenterOf(targetPos);
        int rounds = Math.max(0, Math.min(999, salvoCount));
        int fired = 0;
        int waking = 0;
        int outOfRange = 0;

        record TargetRef(int id, @Nullable java.util.UUID uuid) {}
        java.util.List<TargetRef> targets = new java.util.ArrayList<>();
        if (selectedUnitId == com.poseidon.sem_classsystem.network.PacketArtilleryRadioAction.ALL_IN_RANGE) {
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
                        shellMode, arcMode, patternMode, autoY);
                if (res == 1) fired++;
                else if (res == -2) outOfRange++;
                continue;
            }
            if (ref.uuid() != null) {
                var rec = data.get(ref.uuid());
                if (rec != null && player.getUUID().equals(rec.ownerUuid()) && dim.equals(rec.dimension())) {
                    double minR = rec.minRange();
                    double distSq = Vec3.atCenterOf(rec.pos()).distanceToSqr(aimVec);
                    if (distSq > rec.maxRange() * rec.maxRange() || distSq < minR * minR) {
                        outOfRange++;
                        continue;
                    }
                    ArtillerySupportTracker.queuePending(level, player.getUUID(), rec, targetPos, rounds,
                            shellMode, arcMode, patternMode, autoY);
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

    public static void cancelArtilleryRadioFire(ServerPlayer player, int selectedUnitId,
                                                @Nullable java.util.UUID selectedUuid) {
        if (!(player.level() instanceof ServerLevel level)) return;
        int cancelled = 0;
        Set<Integer> seenVehicles = new HashSet<>();
        if (selectedUnitId == com.poseidon.sem_classsystem.network.PacketArtilleryRadioAction.ALL_IN_RANGE
                || (selectedUnitId < 0 && selectedUuid == null)) {
            cancelled += ArtillerySupportTracker.cancelPending(level, player.getUUID(), null);
            for (var entry : collectArtilleryBatteries(player)) {
                Mob m = resolveBatteryMob(level, entry.unitId(), entry.unitUuid());
                if (m == null) continue;
                if (m.getVehicle() instanceof VehicleEntity v && HullClassifier.roleOf(v) == HullClassifier.Role.ARTILLERY) {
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
                if (m.getVehicle() instanceof VehicleEntity v && HullClassifier.roleOf(v) == HullClassifier.Role.ARTILLERY) {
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
        cachedSnapshot = null;
        ArtillerySupportTracker.clearAll();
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
        boolean wasParked = isHeli && veh.getFirstPassenger() instanceof Mob d && DriveHelicopterGoal.isHeliParked(d);
        BoardVehicleGoal.clearParkDepot(unit);
        BoardVehicleGoal.clearParkFieldSpot(unit);
        if (wasParked) {
            DriveHelicopterGoal.clearFlightDestPreservePark(unit);
        } else {
            DriveHelicopterGoal.clearHeliOrders(unit);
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
                } else {
                    DriveHelicopterGoal.clearHeliOrders(m);
                }
            }
        }
        if (isHeli) {
            com.poseidon.sem_classsystem.compat.sbw.air.HeliFlightController.release(veh);
        } else {
            com.poseidon.sem_classsystem.compat.sbw.ground.GroundVehicleNavigator.stop(veh);
        }
        veh.setDeltaMovement(Vec3.ZERO);
        veh.teleportTo(x, y + (isHeli && !wasParked ? 2.0D : 0.3D), z);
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
        for (Mob troop : recallTroops) {
            if (recalled >= freeSeats) break;
            if (troop instanceof net.nekoyuni.SimpleEnemyMod.entity.unit.PmcUnitEntity pmc) {
                int duty = com.poseidon.sem_classsystem.entity.ai.UnitChunkDutyGoal.dutyOf(pmc);
                if (duty != 0) {
                    com.poseidon.sem_classsystem.entity.ai.UnitChunkDutyGoal.clear(pmc);
                    com.poseidon.sem_classsystem.event.GuardPostEvents.onPostDutyCleared(pmc, duty);
                }
            }
            BoardVehicleGoal.clearParkDepot(troop);
            BoardVehicleGoal.clearParkFieldSpot(troop);
            DriveHelicopterGoal.clearHeliOrders(troop);
            int seat = (heli.getFirstPassenger() == null && recalled == 0 && UnitCrewAdapter.canFlyHelicopters(troop))
                    ? 0 : -1;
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
        if (mob.getPersistentData().contains("semcs_rappelling_until")) {
            mob.getPersistentData().remove("semcs_rappelling_until");
            if (mob.isNoGravity()) {
                mob.setNoGravity(false);
            }
        }
    }
}
