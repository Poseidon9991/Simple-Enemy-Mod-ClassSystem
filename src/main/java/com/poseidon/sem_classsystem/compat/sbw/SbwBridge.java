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

// Typed soft-dependency bridge contract for Superb Warfare.
// Zero SBW imports so SbwCompat can safely reference this interface when SBW is absent.
// Implemented by SbwAiHooks, instantiated once at load time when SBW is present.
public interface SbwBridge {

    void registerGoals(Mob mob);

    boolean isVehicle(@Nullable Entity entity);

    boolean isArtilleryVehicle(@Nullable Entity entity);

    boolean shouldHideSeatedPassenger(@Nullable Entity entity);

    boolean isInHelicopter(@Nullable Entity entity);

    @Nullable
    String getUnitSbwBadge(Mob mob);

    void handleOrder(ServerPlayer sender, PacketSbwOrder.Action action, int[] unitIds,
                     @Nullable BlockPos targetPos, int targetEntityId);

    void trySpawnHostileRaidSupport(ServerLevel level, Mob unit, BlockPos spawnPos, boolean isCommander);

    List<VehicleMarker> collectVehicleMarkers(ServerLevel level, ServerPlayer viewer,
                                              List<BlockPos> radars, List<Vec3> reconDrones);

    void serviceDepotVehicle(ServerLevel level, BlockPos pos, VehicleDepotBlockEntity depot, Entity vehicle);

    List<PacketOpenArtilleryRadio.BatteryEntry> collectArtilleryBatteries(ServerPlayer player);

    List<PacketOpenArtilleryRadio.TargetEntry> collectRadioTargets(ServerPlayer player);

    boolean orderArtilleryRadioFire(ServerPlayer player, int selectedUnitId, @Nullable UUID selectedUuid,
                                    List<UUID> selectedUuids,
                                    BlockPos targetPos, int salvoCount, int shellMode, int arcMode,
                                    int patternMode, int airWeaponMode, boolean autoY);

    boolean orderArtilleryRadioFireEntity(ServerPlayer player, int selectedUnitId, @Nullable UUID selectedUuid,
                                          List<UUID> selectedUuids,
                                          int targetEntityId, @Nullable UUID targetEntityUuid,
                                          int salvoCount, int shellMode, int arcMode,
                                          int patternMode, int airWeaponMode);

    void cancelArtilleryRadioFire(ServerPlayer player, int selectedUnitId, @Nullable UUID selectedUuid,
                                  List<UUID> selectedUuids);

    List<Vec3> collectOwnedDronePositions(ServerLevel level, UUID ownerUuid);

    boolean tryTeleportMountedCrew(ServerLevel level, Mob unit, double x, double y, double z,
                                   Set<Integer> movedVehicles);

    void applyWorldRoleOverrides(Map<String, String> overrides);

    void clearPoolBags();

    List<VehicleCatalogEntry> collectVehicleCatalog();

    void tickArtillerySupport(ServerLevel level);

    void onUnitDeath(@Nullable Mob mob);

    void onUnitOrderChanged(Mob mob, int orderOrdinal);

    void onServerStopping();

    void patchVehicleData();

    boolean hasPierWater(net.minecraft.world.level.Level level, BlockPos pierPos);

    List<com.poseidon.sem_classsystem.map.DepotPadMarker> collectDepotPadMarkers(ServerLevel level, ServerPlayer viewer);

    Set<Integer> collectLockedEntityIds(ServerLevel level, ServerPlayer viewer);

    Set<Integer> collectRadarAirEntityIds(ServerLevel level, ServerPlayer viewer);

    void appendVehicleWailaData(Entity entity, net.minecraft.nbt.CompoundTag tag);

    void registerClientTooltips();

    @Nullable
    Vec3 findBlockingVehicleInFireLine(Mob shooter, @Nullable Entity target, Vec3 start, Vec3 end);

    void applyClientTurretSync(net.minecraft.world.level.Level level, int vehicleId,
                               float turretYRot, float turretXRot,
                               float gunYRot, float gunXRot, boolean snap);
}
