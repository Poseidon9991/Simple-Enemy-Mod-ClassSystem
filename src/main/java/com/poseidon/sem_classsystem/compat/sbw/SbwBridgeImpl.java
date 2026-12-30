package com.poseidon.sem_classsystem.compat.sbw;

import com.poseidon.sem_classsystem.block.VehicleDepotBlockEntity;
import com.poseidon.sem_classsystem.map.VehicleCatalogEntry;
import com.poseidon.sem_classsystem.map.VehicleMarker;
import com.poseidon.sem_classsystem.network.PacketOpenArtilleryRadio;
import com.poseidon.sem_classsystem.network.PacketSbwOrder;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.phys.Vec3;

import javax.annotation.Nullable;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

// Concrete SbwBridge implementation loaded once by SbwCompat when Superb Warfare is installed.
// Compile-time bound to SbwAiHooks so any signature mismatch fails at compile/load time.
public final class SbwBridgeImpl implements SbwBridge {

    public SbwBridgeImpl() {}

    @Override
    public void registerGoals(Mob mob) {
        SbwAiHooks.registerGoals(mob);
    }

    @Override
    public boolean isVehicle(@Nullable Entity entity) {
        return SbwAiHooks.isVehicle(entity);
    }

    @Override
    public boolean isArtilleryVehicle(@Nullable Entity entity) {
        return SbwAiHooks.isArtilleryVehicle(entity);
    }

    @Override
    public boolean shouldHideSeatedPassenger(@Nullable Entity entity) {
        return SbwAiHooks.shouldHideSeatedPassenger(entity);
    }

    @Override
    public boolean isInHelicopter(@Nullable Entity entity) {
        return SbwAiHooks.isInHelicopter(entity);
    }

    @Override
    @Nullable
    public String getUnitSbwBadge(Mob mob) {
        return SbwAiHooks.getUnitSbwBadge(mob);
    }

    @Override
    public void handleOrder(ServerPlayer sender, PacketSbwOrder.Action action, int[] unitIds,
                            @Nullable BlockPos targetPos, int targetEntityId) {
        SbwAiHooks.handleOrder(sender, action, unitIds, targetPos, targetEntityId);
    }

    @Override
    public void trySpawnHostileRaidSupport(ServerLevel level, Mob unit, BlockPos spawnPos, boolean isCommander) {
        SbwAiHooks.trySpawnHostileRaidSupport(level, unit, spawnPos, isCommander);
    }

    @Override
    public List<VehicleMarker> collectVehicleMarkers(ServerLevel level, ServerPlayer viewer,
                                                     List<BlockPos> radars, List<Vec3> reconDrones) {
        return SbwAiHooks.collectVehicleMarkers(level, viewer, radars, reconDrones);
    }

    @Override
    public void serviceDepotVehicle(ServerLevel level, BlockPos pos, VehicleDepotBlockEntity depot, Entity vehicle) {
        SbwAiHooks.serviceDepotVehicle(level, pos, depot, vehicle);
    }

    @Override
    public List<PacketOpenArtilleryRadio.BatteryEntry> collectArtilleryBatteries(ServerPlayer player) {
        return SbwAiHooks.collectArtilleryBatteries(player);
    }

    @Override
    public List<PacketOpenArtilleryRadio.TargetEntry> collectRadioTargets(ServerPlayer player) {
        return SbwAiHooks.collectRadioTargets(player);
    }

    @Override
    public boolean orderArtilleryRadioFire(ServerPlayer player, int selectedUnitId, @Nullable UUID selectedUuid,
                                           List<UUID> selectedUuids,
                                           BlockPos targetPos, int salvoCount, int shellMode, int arcMode,
                                           int patternMode, int airWeaponMode, boolean autoY) {
        return SbwAiHooks.orderArtilleryRadioFire(player, selectedUnitId, selectedUuid, selectedUuids,
                targetPos, salvoCount, shellMode, arcMode, patternMode, airWeaponMode, autoY);
    }

    @Override
    public boolean orderArtilleryRadioFireEntity(ServerPlayer player, int selectedUnitId, @Nullable UUID selectedUuid,
                                                 List<UUID> selectedUuids,
                                                 int targetEntityId, @Nullable UUID targetEntityUuid,
                                                 int salvoCount, int shellMode, int arcMode,
                                                 int patternMode, int airWeaponMode) {
        return SbwAiHooks.orderArtilleryRadioFireEntity(player, selectedUnitId, selectedUuid, selectedUuids,
                targetEntityId, targetEntityUuid, salvoCount, shellMode, arcMode, patternMode, airWeaponMode);
    }

    @Override
    public void cancelArtilleryRadioFire(ServerPlayer player, int selectedUnitId, @Nullable UUID selectedUuid,
                                         List<UUID> selectedUuids) {
        SbwAiHooks.cancelArtilleryRadioFire(player, selectedUnitId, selectedUuid, selectedUuids);
    }

    @Override
    public List<Vec3> collectOwnedDronePositions(ServerLevel level, UUID ownerUuid) {
        return SbwAiHooks.collectOwnedDronePositions(level, ownerUuid);
    }

    @Override
    public boolean tryTeleportMountedCrew(ServerLevel level, Mob unit, double x, double y, double z,
                                          Set<Integer> movedVehicles) {
        return SbwAiHooks.tryTeleportMountedCrew(level, unit, x, y, z, movedVehicles);
    }

    @Override
    public void applyWorldRoleOverrides(Map<String, String> overrides) {
        SbwAiHooks.applyWorldRoleOverrides(overrides);
    }

    @Override
    public void clearPoolBags() {
        SbwAiHooks.clearPoolBags();
    }

    @Override
    public List<VehicleCatalogEntry> collectVehicleCatalog() {
        return SbwAiHooks.collectVehicleCatalog();
    }

    @Override
    public void tickArtillerySupport(ServerLevel level) {
        SbwAiHooks.tickArtillerySupport(level);
    }

    @Override
    public void onUnitDeath(@Nullable Mob mob) {
        SbwAiHooks.onUnitDeath(mob);
    }

    @Override
    public void onUnitOrderChanged(Mob mob, int orderOrdinal) {
        SbwAiHooks.onUnitOrderChanged(mob, orderOrdinal);
    }

    @Override
    public void onServerStopping() {
        SbwAiHooks.onServerStopping();
    }

    @Override
    public void patchVehicleData() {
        SbwVehicleDataPatcher.patchAll();
    }

    @Override
    public boolean hasPierWater(net.minecraft.world.level.Level level, BlockPos pierPos) {
        return com.poseidon.sem_classsystem.compat.sbw.naval.NavalNodeEvaluator.hasAdjacentWater(level, pierPos, 2);
    }

    @Override
    public List<com.poseidon.sem_classsystem.map.DepotPadMarker> collectDepotPadMarkers(ServerLevel level, ServerPlayer viewer) {
        return SbwAiHooks.collectDepotPadMarkers(level, viewer);
    }

    @Override
    public Set<Integer> collectLockedEntityIds(ServerLevel level, ServerPlayer viewer) {
        return RadarDatalink.collectLockedEntityIdsFor(level, viewer);
    }

    @Override
    public Set<Integer> collectRadarAirEntityIds(ServerLevel level, ServerPlayer viewer) {
        return RadarDatalink.collectRadarAirEntityIdsFor(level, viewer);
    }

    @Override
    public void appendVehicleWailaData(Entity entity, net.minecraft.nbt.CompoundTag tag) {
        SbwAiHooks.appendVehicleWailaData(entity, tag);
    }

    @Override
    public void registerClientTooltips() {
        SbwVehicleTooltipHandler.register();
    }

    @Override
    @Nullable
    public Vec3 findBlockingVehicleInFireLine(Mob shooter, @Nullable Entity target, Vec3 start, Vec3 end) {
        return SbwAiHooks.findBlockingVehicleInFireLine(shooter, target, start, end);
    }

    @Override
    public void applyClientTurretSync(net.minecraft.world.level.Level level, int vehicleId,
                                      float turretYRot, float turretXRot,
                                      float gunYRot, float gunXRot, boolean snap) {
        SbwAiHooks.applyClientTurretSync(level, vehicleId, turretYRot, turretXRot, gunYRot, gunXRot, snap);
    }
}
