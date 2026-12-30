package com.poseidon.sem_classsystem.compat.sbw;

import com.poseidon.sem_classsystem.block.VehicleDepotBlockEntity;
import com.poseidon.sem_classsystem.map.VehicleCatalogEntry;
import com.poseidon.sem_classsystem.map.VehicleMarker;
import com.poseidon.sem_classsystem.network.PacketOpenArtilleryRadio;
import com.poseidon.sem_classsystem.network.PacketSbwOrder;
import com.poseidon.sem_classsystem.network.PacketSyncVehiclePools;
import com.poseidon.sem_classsystem.network.SemcsNetwork;
import com.poseidon.sem_classsystem.world.WorldVehiclePools;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.phys.Vec3;
import net.minecraftforge.fml.ModList;
import net.minecraftforge.network.PacketDistributor;

import javax.annotation.Nullable;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

// Safe soft-dependency gate for Superb Warfare. Never imports SBW types so
// common/UI/network classes can call isLoaded() or dispatch orders without
// classloading SBW when the mod is absent. Delegates through one typed SbwBridge
// instance so any contract mismatch fails fast at bridge load time.
public final class SbwCompat {

    public static final String MODID = "superbwarfare";
    private static final String BRIDGE_IMPL_CLASS = "com.poseidon.sem_classsystem.compat.sbw.SbwBridgeImpl";

    private static Boolean loaded;
    private static volatile SbwBridge bridgeInstance;

    private SbwCompat() {}

    public static boolean isLoaded() {
        Boolean b = loaded;
        if (b == null) {
            b = ModList.get() != null && ModList.get().isLoaded(MODID);
            loaded = b;
        }
        return b;
    }

    @Nullable
    private static SbwBridge bridge() {
        if (!isLoaded()) return null;
        SbwBridge b = bridgeInstance;
        if (b != null) return b;
        synchronized (SbwCompat.class) {
            b = bridgeInstance;
            if (b != null) return b;
            try {
                Class<? extends SbwBridge> implCls = Class.forName(BRIDGE_IMPL_CLASS).asSubclass(SbwBridge.class);
                b = implCls.getDeclaredConstructor().newInstance();
                bridgeInstance = b;
                return b;
            } catch (Throwable t) {
                throw new IllegalStateException("Failed to load Superb Warfare bridge " + BRIDGE_IMPL_CLASS, t);
            }
        }
    }

    public static void registerGoals(Mob mob) {
        SbwBridge b = bridge();
        if (b != null) b.registerGoals(mob);
    }

    public static boolean isVehicle(@Nullable Entity entity) {
        if (entity == null) return false;
        SbwBridge b = bridge();
        return b != null && b.isVehicle(entity);
    }

    public static boolean isArtilleryVehicle(@Nullable Entity entity) {
        if (entity == null) return false;
        SbwBridge b = bridge();
        return b != null && b.isArtilleryVehicle(entity);
    }

    public static boolean shouldHideSeatedPassenger(@Nullable Entity entity) {
        if (entity == null) return false;
        SbwBridge b = bridge();
        return b != null && b.shouldHideSeatedPassenger(entity);
    }

    @Nullable
    public static String getUnitSbwBadge(Mob mob) {
        SbwBridge b = bridge();
        return b != null ? b.getUnitSbwBadge(mob) : null;
    }

    public static void handleOrder(ServerPlayer sender, PacketSbwOrder.Action action, int[] unitIds,
                                   @Nullable BlockPos targetPos, int targetEntityId) {
        SbwBridge b = bridge();
        if (b != null) b.handleOrder(sender, action, unitIds, targetPos, targetEntityId);
    }

    public static void trySpawnHostileRaidSupport(ServerLevel level, Mob unit, BlockPos spawnPos, boolean isCommander) {
        SbwBridge b = bridge();
        if (b != null) b.trySpawnHostileRaidSupport(level, unit, spawnPos, isCommander);
    }

    public static List<VehicleMarker> collectVehicleMarkers(ServerLevel level, ServerPlayer viewer,
                                                            List<BlockPos> radars, List<Vec3> reconDrones) {
        SbwBridge b = bridge();
        return b != null ? b.collectVehicleMarkers(level, viewer, radars, reconDrones) : List.of();
    }

    public static void serviceDepotVehicle(ServerLevel level, BlockPos pos,
                                           VehicleDepotBlockEntity depot, Entity vehicle) {
        SbwBridge b = bridge();
        if (b != null) b.serviceDepotVehicle(level, pos, depot, vehicle);
    }

    public static List<PacketOpenArtilleryRadio.BatteryEntry> collectArtilleryBatteries(ServerPlayer player) {
        SbwBridge b = bridge();
        return b != null ? b.collectArtilleryBatteries(player) : List.of();
    }

    public static List<PacketOpenArtilleryRadio.TargetEntry> collectRadioTargets(ServerPlayer player) {
        SbwBridge b = bridge();
        return b != null ? b.collectRadioTargets(player) : List.of();
    }

    public static boolean orderArtilleryRadioFire(ServerPlayer player, int selectedUnitId,
                                                  @Nullable UUID selectedUuid, List<UUID> selectedUuids,
                                                  BlockPos targetPos,
                                                  int salvoCount, int shellMode, int arcMode,
                                                  int patternMode, int airWeaponMode, boolean autoY) {
        SbwBridge b = bridge();
        return b != null && b.orderArtilleryRadioFire(player, selectedUnitId, selectedUuid, selectedUuids,
                targetPos, salvoCount, shellMode, arcMode, patternMode, airWeaponMode, autoY);
    }

    public static boolean orderArtilleryRadioFireEntity(ServerPlayer player, int selectedUnitId,
                                                        @Nullable UUID selectedUuid, List<UUID> selectedUuids,
                                                        int targetEntityId, @Nullable UUID targetEntityUuid,
                                                        int salvoCount, int shellMode, int arcMode,
                                                        int patternMode, int airWeaponMode) {
        SbwBridge b = bridge();
        return b != null && b.orderArtilleryRadioFireEntity(player, selectedUnitId, selectedUuid, selectedUuids,
                targetEntityId, targetEntityUuid, salvoCount, shellMode, arcMode, patternMode, airWeaponMode);
    }

    public static void cancelArtilleryRadioFire(ServerPlayer player, int selectedUnitId,
                                                @Nullable UUID selectedUuid, List<UUID> selectedUuids) {
        SbwBridge b = bridge();
        if (b != null) b.cancelArtilleryRadioFire(player, selectedUnitId, selectedUuid, selectedUuids);
    }

    public static List<Vec3> collectOwnedDronePositions(ServerLevel level, UUID ownerUuid) {
        SbwBridge b = bridge();
        return b != null ? b.collectOwnedDronePositions(level, ownerUuid) : List.of();
    }

    public static boolean tryTeleportMountedCrew(ServerLevel level, Mob unit, double x, double y, double z,
                                                 Set<Integer> movedVehicles) {
        SbwBridge b = bridge();
        return b != null && b.tryTeleportMountedCrew(level, unit, x, y, z, movedVehicles);
    }

    public static void applyWorldRoleOverrides(Map<String, String> overrides) {
        SbwBridge b = bridge();
        if (b != null) b.applyWorldRoleOverrides(overrides);
    }

    public static void clearPoolBags() {
        SbwBridge b = bridge();
        if (b != null) b.clearPoolBags();
    }

    public static List<VehicleCatalogEntry> collectVehicleCatalog() {
        SbwBridge b = bridge();
        return b != null ? b.collectVehicleCatalog() : List.of();
    }

    public static void syncVehiclePoolsTo(ServerPlayer player) {
        if (!isLoaded() || !(player.level() instanceof ServerLevel level)) return;
        WorldVehiclePools pools = WorldVehiclePools.get(level);
        boolean canEdit = player.hasPermissions(2)
                || (level.getServer() != null && level.getServer().isSingleplayerOwner(player.getGameProfile()));
        SemcsNetwork.CHANNEL.send(
                PacketDistributor.PLAYER.with(() -> player),
                new PacketSyncVehiclePools(canEdit, pools.allSpawnPools(), pools.allRoleLists(), collectVehicleCatalog()));
    }

    public static boolean isInHelicopter(@Nullable Entity entity) {
        if (entity == null) return false;
        SbwBridge b = bridge();
        return b != null && b.isInHelicopter(entity);
    }

    public static void onUnitOrderChanged(Mob mob, int orderOrdinal) {
        SbwBridge b = bridge();
        if (b != null) b.onUnitOrderChanged(mob, orderOrdinal);
    }

    public static void tickArtillerySupport(ServerLevel level) {
        SbwBridge b = bridge();
        if (b != null) b.tickArtillerySupport(level);
    }

    public static void onUnitDeath(@Nullable Mob mob) {
        if (mob == null) return;
        SbwBridge b = bridge();
        if (b != null) b.onUnitDeath(mob);
    }

    public static void onServerStopping() {
        SbwBridge b = bridge();
        if (b != null) b.onServerStopping();
    }

    public static void patchVehicleData() {
        SbwBridge b = bridge();
        if (b != null) b.patchVehicleData();
    }

    public static boolean hasPierWater(net.minecraft.world.level.Level level, BlockPos pierPos) {
        SbwBridge b = bridge();
        return b == null || b.hasPierWater(level, pierPos);
    }

    public static List<com.poseidon.sem_classsystem.map.DepotPadMarker> collectDepotPadMarkers(ServerLevel level, ServerPlayer viewer) {
        SbwBridge b = bridge();
        return b != null ? b.collectDepotPadMarkers(level, viewer) : List.of();
    }

    public static Set<Integer> collectLockedEntityIds(ServerLevel level, ServerPlayer viewer) {
        SbwBridge b = bridge();
        return b != null ? b.collectLockedEntityIds(level, viewer) : Set.of();
    }

    public static Set<Integer> collectRadarAirEntityIds(ServerLevel level, ServerPlayer viewer) {
        SbwBridge b = bridge();
        return b != null ? b.collectRadarAirEntityIds(level, viewer) : Set.of();
    }

    public static void appendVehicleWailaData(@Nullable Entity entity, net.minecraft.nbt.CompoundTag tag) {
        if (entity == null) return;
        SbwBridge b = bridge();
        if (b != null) b.appendVehicleWailaData(entity, tag);
    }

    public static void registerClientTooltips() {
        SbwBridge b = bridge();
        if (b != null) b.registerClientTooltips();
    }

    @Nullable
    public static Vec3 findBlockingVehicleInFireLine(Mob shooter, @Nullable Entity target, Vec3 start, Vec3 end) {
        SbwBridge b = bridge();
        return b != null ? b.findBlockingVehicleInFireLine(shooter, target, start, end) : null;
    }

    public static void applyClientTurretSync(net.minecraft.world.level.Level level, int vehicleId,
                                             float turretYRot, float turretXRot,
                                             float gunYRot, float gunXRot, boolean snap) {
        SbwBridge b = bridge();
        if (b != null) {
            b.applyClientTurretSync(level, vehicleId, turretYRot, turretXRot, gunYRot, gunXRot, snap);
        }
    }
}
