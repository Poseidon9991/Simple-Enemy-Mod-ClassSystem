package com.poseidon.sem_classsystem.compat.sbw;

import com.atsuishio.superbwarfare.entity.vehicle.base.VehicleEntity;
import com.poseidon.sem_classsystem.compat.sbw.air.DriveAirplaneGoal;
import com.poseidon.sem_classsystem.compat.sbw.air.DriveHelicopterGoal;
import com.poseidon.sem_classsystem.compat.sbw.air.HeliTransportSupport;
import com.poseidon.sem_classsystem.compat.sbw.air.UcavSupport;
import com.poseidon.sem_classsystem.compat.sbw.ground.BoardVehicleGoal;
import com.poseidon.sem_classsystem.config.ClassSystemConfig;
import com.poseidon.sem_classsystem.entity.ai.UnitChunkDutyGoal;
import com.poseidon.sem_classsystem.network.PacketSbwOrder;
import com.poseidon.sem_classsystem.world.DepotSavedData;
import net.minecraft.ChatFormatting;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import net.nekoyuni.SimpleEnemyMod.entity.ai.orders.OrderType;
import net.nekoyuni.SimpleEnemyMod.entity.unit.PmcUnitEntity;

import javax.annotation.Nullable;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;

// Handles helicopter Exfil, two-stage Troop Airlift (free-unit eligibility + full roster boarding),
// and player-as-passenger map chauffeur orders (Go/Land, Hover/Drive/Sail, Hold, RTB, Attack).
final class SbwAirliftOrders {

    private SbwAirliftOrders() {}

    // True only for truly free infantry with nothing assigned: not riding or boarding another vehicle,
    // no Guard Post binding or chunk/patrol/route duty, and no Mortar/Drone/UCAV claim.
    static boolean isFreeForAirlift(Mob mob, @Nullable VehicleEntity targetHeli) {
        if (!mob.isAlive() || mob.isPassenger() || !UnitCrewAdapter.isCrewCapable(mob)) {
            return false;
        }
        if (BoardVehicleGoal.hasAssignedVehicle(mob)
                && (targetHeli == null || !BoardVehicleGoal.isAssignedToVehicle(mob, targetHeli.getUUID()))) {
            return false;
        }
        if (BoardVehicleGoal.getParkDepot(mob) != null || BoardVehicleGoal.getDepotQueuePos(mob) != null) {
            return false;
        }
        if (mob instanceof PmcUnitEntity pmc) {
            if (UnitChunkDutyGoal.dutyOf(pmc) != 0) {
                return false;
            }
            if (UnitChunkDutyGoal.boundPost(pmc) != null) {
                return false;
            }
        }
        if (MortarSupport.hasClaim(mob) || DroneSupport.hasClaim(mob) || UcavSupport.hasClaim(mob)) {
            return false;
        }
        return true;
    }

    static void handleHeliExfil(ServerLevel level, ServerPlayer sender, int[] unitIds,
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
                UUID lastVeh = BoardVehicleGoal.getLastParkedVehicleUuid(mob);
                if (lastVeh != null && level.getEntity(lastVeh) instanceof VehicleEntity v
                        && v.isAlive() && !v.isWreck() && HullClassifier.isHelicopterHull(v)
                        && SbwAiHooks.canBoardVehicle(level, mob, v)) {
                    heli = v;
                    break;
                }
            }
        }
        if (heli == null) {
            BlockPos searchCenter = targetPos != null ? targetPos : sender.blockPosition();
            AABB box = new AABB(searchCenter).inflate(512.0D, 128.0D, 512.0D);
            double bestScore = Double.MAX_VALUE;
            for (VehicleEntity v : level.getEntitiesOfClass(VehicleEntity.class, box,
                    cand -> cand.isAlive() && !cand.isWreck() && HullClassifier.isHelicopterHull(cand)
                            && cand.getPassengers().size() < cand.getMaxPassengers())) {
                Entity first = v.getFirstPassenger();
                if (!(first instanceof Mob m && UnitCrewAdapter.isSameOwnerOrSquad(m, sender))) continue;
                double score = Math.sqrt(v.distanceToSqr(searchCenter.getX() + 0.5D,
                        searchCenter.getY(), searchCenter.getZ() + 0.5D));
                if (!HullClassifier.isTransportHelicopter(v)) {
                    score += 220.0D;
                }
                if (score < bestScore) {
                    bestScore = score;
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
        int skippedBusy = 0;
        final VehicleEntity exfilHeli = heli;
        for (Mob m : selectedMobs) {
            if (!m.isPassenger()) {
                if (isFreeForAirlift(m, exfilHeli)) {
                    if (seenTroopIds.add(m.getId())) {
                        recallTroops.add(m);
                    }
                } else {
                    skippedBusy++;
                }
            }
        }
        UUID heliId = heli.getUUID();
        AABB heliScan = new AABB(heli.blockPosition()).inflate(160.0D, 48.0D, 160.0D);
        for (Mob m : level.getEntitiesOfClass(Mob.class, heliScan,
                cand -> isFreeForAirlift(cand, exfilHeli)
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
                    cand -> isFreeForAirlift(cand, exfilHeli)
                            && UnitCrewAdapter.isSameOwnerOrSquad(cand, sender))) {
                if (seenTroopIds.add(m.getId())) {
                    recallTroops.add(m);
                }
            }
        }

        int freeSeats = Math.max(0, heli.getMaxPassengers() - heli.getPassengers().size());
        int recalled = 0;
        boolean pilotAssigned = heli.getFirstPassenger() != null;
        Mob assignedPilot = null;
        List<UUID> expectedIds = new ArrayList<>();
        for (Mob troop : recallTroops) {
            if (recalled >= freeSeats) break;
            if (troop instanceof PmcUnitEntity pmc) {
                var ord = pmc.getOrder();
                if (ord == OrderType.FOLLOW_COMMANDER
                        || ord == OrderType.FORM_WEDGE
                        || ord == OrderType.FORM_COLUMN
                        || ord == OrderType.MOVE_TO_POSITION) {
                    pmc.setOrder(OrderType.HOLD_POSITION);
                }
            }
            BoardVehicleGoal.clearParkDepot(troop);
            BoardVehicleGoal.clearParkFieldSpot(troop);
            DriveHelicopterGoal.clearHeliOrders(troop);
            int seat = -1;
            if (!pilotAssigned && UnitCrewAdapter.canFlyHelicopters(troop)) {
                seat = 0;
                pilotAssigned = true;
                assignedPilot = troop;
            }
            BoardVehicleGoal.assignVehicle(troop, heli, seat);
            expectedIds.add(troop.getUUID());
            recalled++;
        }

        Mob exfilPilot = heli.getFirstPassenger() instanceof Mob p ? p : assignedPilot;
        if (exfilPilot != null && UnitCrewAdapter.isSameOwnerOrSquad(exfilPilot, sender)) {
            if (exfilPilot instanceof PmcUnitEntity pilotPmc && pilotPmc.getOrder() == OrderType.HOLD_POSITION) {
                pilotPmc.setOrder(OrderType.FREE_FIRE);
            }
            BoardVehicleGoal.clearParkDepot(exfilPilot);
            BoardVehicleGoal.clearParkFieldSpot(exfilPilot);
            DriveHelicopterGoal.orderExfil(exfilPilot, lz, expectedIds);
        }

        String exfilMsg = recalled > 0
                ? String.format("Exfil LZ [%d, %d] -> landing helicopter & recalling %d free troop(s)",
                        lz.getX(), lz.getZ(), recalled)
                : (skippedBusy > 0
                        ? String.format("Exfil LZ [%d, %d] -> landing (guard post / busy units skipped)",
                                lz.getX(), lz.getZ())
                        : String.format("Exfil LZ [%d, %d] -> landing helicopter", lz.getX(), lz.getZ()));
        sender.displayClientMessage(Component.literal(exfilMsg).withStyle(ChatFormatting.GREEN), true);
    }

    static void handleHeliAirlift(ServerLevel level, ServerPlayer sender, int[] unitIds,
                                  @Nullable BlockPos targetPos) {
        BlockPos dropPos = targetPos != null ? targetPos : sender.blockPosition();
        List<Mob> selectedMobs = new ArrayList<>();
        List<Mob> selectedGround = new ArrayList<>();
        int skippedBusy = 0;
        VehicleEntity heli = null;
        for (int unitId : unitIds) {
            Entity e = level.getEntity(unitId);
            if (!(e instanceof Mob mob) || !mob.isAlive() || !UnitCrewAdapter.isCrewCapable(mob)) continue;
            if (!UnitCrewAdapter.isSameOwnerOrSquad(mob, sender)) continue;
            selectedMobs.add(mob);
            if (!mob.isPassenger()) {
                if (isFreeForAirlift(mob, null)) {
                    selectedGround.add(mob);
                } else {
                    skippedBusy++;
                }
            } else if (mob.getVehicle() instanceof VehicleEntity v
                    && !v.isWreck() && HullClassifier.isHelicopterHull(v) && v.getMaxPassengers() >= 2) {
                if (heli == null || (!HullClassifier.isTransportHelicopter(heli)
                        && HullClassifier.isTransportHelicopter(v))) {
                    heli = v;
                }
            }
        }
        if (heli == null) {
            for (Mob mob : selectedMobs) {
                UUID lastVeh = BoardVehicleGoal.getLastParkedVehicleUuid(mob);
                if (lastVeh != null && level.getEntity(lastVeh) instanceof VehicleEntity v
                        && v.isAlive() && !v.isWreck() && HullClassifier.isHelicopterHull(v)
                        && v.getMaxPassengers() >= 2 && SbwAiHooks.canBoardVehicle(level, mob, v)) {
                    heli = v;
                    break;
                }
            }
        }
        if (heli == null) {
            BlockPos searchCenter = sender.blockPosition();
            if (!selectedGround.isEmpty()) {
                double sx = 0, sy = 0, sz = 0;
                for (Mob g : selectedGround) {
                    sx += g.getX();
                    sy += g.getY();
                    sz += g.getZ();
                }
                int n = selectedGround.size();
                searchCenter = BlockPos.containing(sx / n, sy / n, sz / n);
            }
            AABB box = new AABB(searchCenter).inflate(512.0D, 128.0D, 512.0D);
            double bestScore = Double.MAX_VALUE;
            for (VehicleEntity cand : level.getEntitiesOfClass(VehicleEntity.class, box,
                    v -> v.isAlive() && !v.isWreck() && HullClassifier.isHelicopterHull(v)
                            && v.getMaxPassengers() >= 2)) {
                if (!(cand.getFirstPassenger() instanceof Mob pilot
                        && pilot.isAlive()
                        && UnitCrewAdapter.isSameOwnerOrSquad(pilot, sender))) {
                    continue;
                }
                boolean hasFree = cand.getPassengers().size() < cand.getMaxPassengers();
                boolean hasCargo = HeliTransportSupport.hasDeployableCargo(cand, pilot);
                if (!hasFree && !hasCargo) continue;
                double score = Math.sqrt(cand.distanceToSqr(searchCenter.getX() + 0.5D,
                        searchCenter.getY(), searchCenter.getZ() + 0.5D));
                if (!HullClassifier.isTransportHelicopter(cand)) {
                    score += 220.0D;
                }
                if (score < bestScore) {
                    bestScore = score;
                    heli = cand;
                }
            }
        }
        if (heli == null) {
            sender.displayClientMessage(Component.literal("No available transport helicopter found for Airlift.")
                    .withStyle(ChatFormatting.YELLOW), true);
            return;
        }

        Mob pilot = heli.getFirstPassenger() instanceof Mob p
                && p.isAlive() && UnitCrewAdapter.isSameOwnerOrSquad(p, sender) ? p : null;
        boolean pilotAssignedFromGround = false;
        if (pilot == null) {
            for (Mob g : selectedGround) {
                if (UnitCrewAdapter.canFlyHelicopters(g)) {
                    pilot = g;
                    pilotAssignedFromGround = true;
                    break;
                }
            }
        }
        if (pilot == null) {
            sender.displayClientMessage(Component.literal("Helicopter needs an allied pilot in seat 0 for Airlift.")
                    .withStyle(ChatFormatting.YELLOW), true);
            return;
        }

        List<Mob> pickupTroops = new ArrayList<>();
        Set<Integer> seenTroops = new HashSet<>();
        for (Mob g : selectedGround) {
            if (g != pilot && isFreeForAirlift(g, heli) && seenTroops.add(g.getId())) {
                pickupTroops.add(g);
            }
        }
        boolean alreadyHasCargo = !pilotAssignedFromGround
                && HeliTransportSupport.hasDeployableCargo(heli, pilot);
        if (pickupTroops.isEmpty() && !alreadyHasCargo) {
            final Mob activePilot = pilot;
            final VehicleEntity targetHeli = heli;
            AABB nearHeli = new AABB(heli.blockPosition()).inflate(48.0D, 16.0D, 48.0D);
            for (Mob m : level.getEntitiesOfClass(Mob.class, nearHeli,
                    cand -> cand != activePilot
                            && isFreeForAirlift(cand, targetHeli)
                            && UnitCrewAdapter.isSameOwnerOrSquad(cand, sender))) {
                if (seenTroops.add(m.getId())) {
                    pickupTroops.add(m);
                }
            }
        }

        int freeSeats = Math.max(0, heli.getMaxPassengers() - heli.getPassengers().size()
                - (pilotAssignedFromGround ? 1 : 0));

        SbwAiHooks.clearCrewDutyAndMission(level, heli, pilot, sender);
        if (pilot instanceof PmcUnitEntity pilotPmc) {
            var ord = pilotPmc.getOrder();
            if (ord == OrderType.HOLD_POSITION || ord == OrderType.CEASE_FIRE) {
                pilotPmc.setOrder(OrderType.FREE_FIRE);
            }
        }
        if (pilotAssignedFromGround) {
            DroneSupport.releaseClaim(pilot);
            MortarSupport.releaseClaim(pilot);
            BoardVehicleGoal.clearParkDepot(pilot);
            BoardVehicleGoal.clearParkFieldSpot(pilot);
            BoardVehicleGoal.assignVehicle(pilot, heli, 0);
        }

        if (!pickupTroops.isEmpty() && freeSeats > 0) {
            int assigned = 0;
            double sx = 0, sy = 0, sz = 0;
            boolean allNearGroundedHeli = heli.onGround();
            List<UUID> expectedPassengerIds = new ArrayList<>();
            for (Mob troop : pickupTroops) {
                if (assigned >= freeSeats) break;
                if (troop instanceof PmcUnitEntity pmc) {
                    var ord = pmc.getOrder();
                    if (ord == OrderType.FOLLOW_COMMANDER
                            || ord == OrderType.FORM_WEDGE
                            || ord == OrderType.FORM_COLUMN) {
                        pmc.setOrder(OrderType.HOLD_POSITION);
                    }
                }
                BoardVehicleGoal.clearParkDepot(troop);
                BoardVehicleGoal.clearParkFieldSpot(troop);
                DriveHelicopterGoal.clearHeliOrders(troop);
                BoardVehicleGoal.assignVehicle(troop, heli, -1);
                expectedPassengerIds.add(troop.getUUID());
                sx += troop.getX();
                sy += troop.getY();
                sz += troop.getZ();
                if (troop.distanceToSqr(heli) > 20.0D * 20.0D) {
                    allNearGroundedHeli = false;
                }
                assigned++;
            }
            BlockPos pickupLz = (allNearGroundedHeli || pilotAssignedFromGround)
                    ? heli.blockPosition()
                    : BlockPos.containing(sx / assigned, sy / assigned, sz / assigned);
            DriveHelicopterGoal.orderAirlift(pilot, pickupLz, dropPos, expectedPassengerIds);
            sender.displayClientMessage(Component.literal(String.format(
                            "Airlift -> gathering %d free troop(s) & inserting at [%d, %d]",
                            assigned, dropPos.getX(), dropPos.getZ()))
                    .withStyle(ChatFormatting.AQUA), true);
            return;
        }

        if (alreadyHasCargo) {
            DriveHelicopterGoal.orderAirlift(pilot, null, dropPos, null);
            sender.displayClientMessage(Component.literal(String.format(
                            "Airlift -> flying cargo troops to drop zone [%d, %d]",
                            dropPos.getX(), dropPos.getZ()))
                    .withStyle(ChatFormatting.AQUA), true);
            return;
        }

        sender.displayClientMessage(Component.literal(skippedBusy > 0
                        ? "No free infantry available (guard post / vehicle / mortar / drone units skipped)."
                        : "Select free ground troops or park helicopter near idle infantry to airlift.")
                .withStyle(ChatFormatting.YELLOW), true);
    }

    static void handlePassengerChauffeurOrder(ServerLevel level, ServerPlayer sender,
                                              PacketSbwOrder.Action action,
                                              @Nullable BlockPos targetPos, int targetEntityId) {
        if (!(sender.getVehicle() instanceof VehicleEntity veh) || !veh.isAlive() || veh.isWreck()) {
            return;
        }
        Entity seat0 = veh.getFirstPassenger();
        if (!(seat0 instanceof Mob driver) || !driver.isAlive()
                || !UnitCrewAdapter.isCrewCapable(driver)) {
            return;
        }
        if (!UnitCrewAdapter.isSameOwnerOrSquad(driver, sender)) {
            sender.displayClientMessage(Component.literal("Only the vehicle owner or teammates can direct this crew.")
                    .withStyle(ChatFormatting.RED), true);
            return;
        }

        if (action == PacketSbwOrder.Action.PASSENGER_RAPPEL) {
            if (!HullClassifier.isHelicopterHull(veh) || veh.onGround()) {
                sender.displayClientMessage(Component.literal("Fast-rope requires an airborne helicopter.")
                        .withStyle(ChatFormatting.YELLOW), true);
                return;
            }
            if (HeliTransportSupport.startPlayerRappel(sender, veh)) {
                sender.displayClientMessage(Component.literal("Fast-roping down!")
                        .withStyle(ChatFormatting.AQUA), true);
            } else {
                sender.displayClientMessage(Component.literal("Too high or over hazard to fast-rope (need <= 48m AGL).")
                        .withStyle(ChatFormatting.YELLOW), true);
            }
            return;
        }

        if (action == PacketSbwOrder.Action.PASSENGER_ATTACK) {
            if (targetEntityId >= 0) {
                SbwAiHooks.handleAttackEntityOrder(level, sender, new int[]{driver.getId()}, targetEntityId);
            }
            return;
        }

        SbwAiHooks.clearCrewDutyAndMission(level, veh, driver, sender);
        BoardVehicleGoal.clearParkDepot(driver);
        BoardVehicleGoal.clearParkFieldSpot(driver);
        DriveAirplaneGoal.clearPlaneOrders(driver);

        if (action == PacketSbwOrder.Action.PASSENGER_HOLD) {
            DriveHelicopterGoal.clearFlightDestPreservePark(driver);
            if (driver instanceof PmcUnitEntity pmc) {
                pmc.setOrder(OrderType.HOLD_POSITION);
            }
            sender.displayClientMessage(Component.literal("Crew holding position here.")
                    .withStyle(ChatFormatting.GREEN), true);
            return;
        }

        if (action == PacketSbwOrder.Action.PASSENGER_RTB) {
            boolean ship = HullClassifier.isShipHull(veh);
            boolean heli = HullClassifier.isHelicopterHull(veh);
            byte padKind = ship ? DepotSavedData.KIND_PIER : DepotSavedData.KIND_DEPOT;
            double searchR = ship ? 512.0D : 256.0D;
            String padName = ship ? "Pier " : "Depot ";
            Set<BlockPos> none = Set.of();
            BlockPos pad = DepotSavedData.get(level).findNearestFreeForKind(
                    level, veh.blockPosition(), searchR, sender.getUUID(), padKind,
                    cand -> SbwAiHooks.isDepotPadFree(level, cand, veh, none), false);
            if (pad != null) {
                if (driver instanceof PmcUnitEntity pmc) {
                    pmc.setOrder(OrderType.HOLD_POSITION);
                }
                DriveHelicopterGoal.clearHeliOrders(driver);
                BoardVehicleGoal.setParkDepot(driver, pad);
                sender.displayClientMessage(Component.literal(String.format(
                                "Returning to %s[%d, %d]", padName, pad.getX(), pad.getZ()))
                        .withStyle(ChatFormatting.AQUA), true);
            } else if (ClassSystemConfig.sbwDepotParkQueueWhenBusy()) {
                BlockPos busy = DepotSavedData.get(level).findNearestForKind(
                        level, veh.blockPosition(), searchR, sender.getUUID(), padKind);
                if (busy != null) {
                    if (driver instanceof PmcUnitEntity pmc) {
                        pmc.setOrder(OrderType.HOLD_POSITION);
                    }
                    DriveHelicopterGoal.clearHeliOrders(driver);
                    BoardVehicleGoal.setDepotQueuePos(driver, busy, false);
                    sender.displayClientMessage(Component.literal(String.format(
                                    "Queuing for %s[%d, %d]", padName, busy.getX(), busy.getZ()))
                            .withStyle(ChatFormatting.AQUA), true);
                } else if (heli) {
                    DriveHelicopterGoal.orderLandAt(driver, veh.blockPosition());
                    sender.displayClientMessage(Component.literal("No allied Depot in range -> landing here.")
                            .withStyle(ChatFormatting.YELLOW), true);
                } else {
                    sender.displayClientMessage(Component.literal("No allied " + padName.trim() + " found in range.")
                            .withStyle(ChatFormatting.RED), true);
                }
            } else {
                sender.displayClientMessage(Component.literal("No free allied " + padName.trim() + " found in range.")
                        .withStyle(ChatFormatting.RED), true);
            }
            return;
        }

        if (targetPos == null) return;
        boolean landAtDest = (action == PacketSbwOrder.Action.PASSENGER_GO_LAND);

        if (HullClassifier.isHelicopterHull(veh)) {
            if (landAtDest) {
                if (driver instanceof PmcUnitEntity pmc) {
                    pmc.setOrder(OrderType.HOLD_POSITION);
                }
                DriveHelicopterGoal.orderLandAt(driver, targetPos);
                sender.displayClientMessage(Component.literal(String.format(
                                "Pilot flying you to [%d, %d] & landing", targetPos.getX(), targetPos.getZ()))
                        .withStyle(ChatFormatting.AQUA), true);
            } else {
                DriveHelicopterGoal.clearHeliOrders(driver);
                if (driver instanceof PmcUnitEntity pmc) {
                    pmc.setMoveToTarget(Vec3.atCenterOf(targetPos));
                    pmc.setOrder(OrderType.MOVE_TO_POSITION);
                }
                sender.displayClientMessage(Component.literal(String.format(
                                "Pilot flying you to [%d, %d] (hover)", targetPos.getX(), targetPos.getZ()))
                        .withStyle(ChatFormatting.AQUA), true);
            }
            return;
        }

        if (HullClassifier.isDrivableGroundHull(veh) || HullClassifier.isShipHull(veh)) {
            DriveHelicopterGoal.clearHeliOrders(driver);
            if (driver instanceof PmcUnitEntity pmc) {
                pmc.setMoveToTarget(Vec3.atCenterOf(targetPos));
                pmc.setOrder(OrderType.MOVE_TO_POSITION);
            }
            String role = HullClassifier.isShipHull(veh) ? "Captain sailing" : "Driver taking";
            sender.displayClientMessage(Component.literal(String.format(
                            "%s you to [%d, %d]", role, targetPos.getX(), targetPos.getZ()))
                    .withStyle(ChatFormatting.AQUA), true);
        }
    }
}
