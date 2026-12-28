// Client package - the player's picture of units + claims, as last synced
package com.poseidon.sem_classsystem.client;

import com.poseidon.sem_classsystem.map.DepotPadMarker;
import com.poseidon.sem_classsystem.map.UnitMarker;
import com.poseidon.sem_classsystem.map.VehicleCatalogEntry;
import com.poseidon.sem_classsystem.map.VehicleMarker;
import com.poseidon.sem_classsystem.network.PacketSyncClaims;
import net.minecraft.world.level.ChunkPos;

import javax.annotation.Nullable;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

// Deliberately free of any Xaero type: packet handlers write here and must
// classload on an install with no map mod. Everything Xaero-shaped lives in
// client.xaero.
//
// Markers arrive as a wholesale replacement per sync (see
// PacketSyncUnitMarkers); selection is keyed on entity id so a despawned
// unit quietly drops out of the set on the next accept.
public final class UnitMarkerStore {

    private static List<UnitMarker> markers = List.of();
    private static final Map<Integer, UnitMarker> BY_ID = new HashMap<>();
    private static final Set<Integer> SELECTED = new HashSet<>();
    private static List<VehicleMarker> vehicleMarkers = List.of();
    private static String depotDimension = "";
    private static List<net.minecraft.core.BlockPos> depotPads = List.of();
    private static List<DepotPadMarker> depotPadMarkers = List.of();
    private static boolean poolCanEdit = true;
    private static Map<String, List<String>> worldSpawnPools = Map.of();
    private static Map<String, List<String>> worldRoleLists = Map.of();
    private static List<VehicleCatalogEntry> vehicleCatalog = List.of();
    @Nullable
    private static VehicleMarker rightClickedVehicle;
    private static int selectedVehicleId = -1;

    // dimension -> owner -> chunk longs, from PacketSyncClaims
    private static String claimsDimension = "";
    private static final Map<UUID, Set<Long>> CLAIMS = new HashMap<>();
    @Nullable
    private static Runnable onClaimsUpdated;

    public static void setOnClaimsUpdated(@Nullable Runnable callback) {
        onClaimsUpdated = callback;
    }

    // Night raid ping (PacketRaidPing): dimension + centre + the client
    // level game time it stops being drawn at. pingExpiry -1 = no ping.
    private static String pingDimension = "";
    private static double pingX;
    private static double pingZ;
    private static long pingExpiry = -1;

    // Supply airdrop ping (PacketRaidPing with airdrop=true)
    private static String airdropDimension = "";
    private static double airdropX;
    private static double airdropZ;
    private static long airdropExpiry = -1;

    private UnitMarkerStore() {
    }

    // ---- markers ------------------------------------------------------------

    public static void acceptMarkers(List<UnitMarker> incoming) {
        markers = List.copyOf(incoming);
        BY_ID.clear();
        for (UnitMarker m : markers) {
            BY_ID.put(m.entityId(), m);
        }
        SELECTED.removeIf(id -> !BY_ID.containsKey(id));
    }

    public static List<UnitMarker> markers() {
        return markers;
    }

    public static void acceptVehicleMarkers(List<VehicleMarker> incoming, String depotDim,
                                            List<DepotPadMarker> depots) {
        vehicleMarkers = List.copyOf(incoming);
        depotDimension = depotDim != null ? depotDim : "";
        depotPadMarkers = List.copyOf(depots);
        List<net.minecraft.core.BlockPos> positions = new java.util.ArrayList<>(depots.size());
        for (DepotPadMarker d : depots) positions.add(d.pos());
        depotPads = List.copyOf(positions);
        if (selectedVehicleId >= 0 && selectedVehicle() == null) {
            selectedVehicleId = -1;
        }
    }

    public static List<VehicleMarker> vehicleMarkers() {
        return vehicleMarkers;
    }

    public static String depotDimension() {
        return depotDimension;
    }

    public static List<net.minecraft.core.BlockPos> depotPads() {
        return depotPads;
    }

    public static List<DepotPadMarker> depotPadMarkers() {
        return depotPadMarkers;
    }

    public static void acceptVehiclePools(boolean canEdit,
                                          Map<String, List<String>> pools,
                                          Map<String, List<String>> roles,
                                          List<VehicleCatalogEntry> catalog) {
        poolCanEdit = canEdit;
        Map<String, List<String>> sp = new java.util.LinkedHashMap<>();
        pools.forEach((k, v) -> sp.put(k, List.copyOf(v)));
        worldSpawnPools = java.util.Collections.unmodifiableMap(sp);
        Map<String, List<String>> rl = new java.util.LinkedHashMap<>();
        roles.forEach((k, v) -> rl.put(k, List.copyOf(v)));
        worldRoleLists = java.util.Collections.unmodifiableMap(rl);
        vehicleCatalog = List.copyOf(catalog);
    }

    public static boolean poolCanEdit() {
        return poolCanEdit;
    }

    public static List<String> worldSpawnPool(String key) {
        return worldSpawnPools.getOrDefault(key, List.of());
    }

    public static List<String> worldRoleList(String roleKey) {
        return worldRoleLists.getOrDefault(roleKey, List.of());
    }

    @Nullable
    public static String worldRoleOverrideOf(String entityId) {
        for (Map.Entry<String, List<String>> e : worldRoleLists.entrySet()) {
            if (e.getValue().contains(entityId)) return e.getKey();
        }
        return null;
    }

    public static List<VehicleCatalogEntry> vehicleCatalog() {
        return vehicleCatalog;
    }

    public static void setRightClickedVehicle(@Nullable VehicleMarker vm) {
        rightClickedVehicle = vm;
    }

    @Nullable
    public static VehicleMarker rightClickedVehicle() {
        return rightClickedVehicle;
    }

    public static boolean isVehicleSelected(VehicleMarker vm) {
        return selectedVehicleId >= 0 && vm.entityId() == selectedVehicleId;
    }

    public static boolean toggleSelectedVehicle(VehicleMarker vm) {
        if (selectedVehicleId == vm.entityId()) {
            selectedVehicleId = -1;
        } else {
            selectedVehicleId = vm.entityId();
        }
        return true;
    }

    @Nullable
    public static VehicleMarker selectedVehicle() {
        if (selectedVehicleId < 0) return null;
        for (VehicleMarker vm : vehicleMarkers) {
            if (vm.entityId() == selectedVehicleId) {
                return vm;
            }
        }
        return null;
    }

    public static void clearSelectedVehicle() {
        selectedVehicleId = -1;
    }

    @Nullable
    public static VehicleMarker vehicleMarkerForCrew(int unitEntityId) {
        for (VehicleMarker vm : vehicleMarkers) {
            int[] crew = vm.ownedCrewIds();
            if (crew == null) continue;
            for (int id : crew) {
                if (id == unitEntityId) {
                    return vm;
                }
            }
        }
        return null;
    }

    // ---- casualty board ------------------------------------------------------

    private static List<String> casualtyLines = List.of();
    private static List<String> alertLines = List.of();

    public static void acceptCasualties(List<String> lines, List<String> alerts) {
        casualtyLines = List.copyOf(lines);
        alertLines = List.copyOf(alerts);
    }

    // Newest-last KIA lines for the tablet INTEL app.
    public static List<String> casualties() {
        return casualtyLines;
    }

    // Newest-last tactical alerts for Tablet INTEL & Artillery Radio status strip.
    public static List<String> alerts() {
        return alertLines;
    }

    @Nullable
    public static UnitMarker marker(int entityId) {
        return BY_ID.get(entityId);
    }

    // ---- selection ------------------------------------------------------------

    public static boolean isSelected(UnitMarker marker) {
        return SELECTED.contains(marker.entityId());
    }

    // OWN toggles as a commandable pick; HOSTILE and FRIENDLY toggle as a single
    // attack-target designate (selecting a new target replaces the prior one).
    public static boolean toggleSelected(UnitMarker marker) {
        if (marker.allegiance() != UnitMarker.Allegiance.OWN) {
            boolean wasSelected = SELECTED.remove(marker.entityId());
            if (!wasSelected) {
                SELECTED.removeIf(id -> {
                    UnitMarker other = BY_ID.get(id);
                    return other != null && other.allegiance() != UnitMarker.Allegiance.OWN;
                });
                SELECTED.add(marker.entityId());
            }
            return true;
        }
        if (!SELECTED.remove(marker.entityId())) {
            SELECTED.add(marker.entityId());
        }
        return true;
    }

    // Box select ADDS own units only - hostiles get designated by click.
    public static void addSelected(UnitMarker marker) {
        if (marker.allegiance() == UnitMarker.Allegiance.OWN) {
            SELECTED.add(marker.entityId());
        }
    }

    public static boolean hasSelectedOwnCrew(VehicleMarker vm) {
        for (int id : vm.ownedCrewIds()) {
            UnitMarker m = BY_ID.get(id);
            if (m != null && m.allegiance() == UnitMarker.Allegiance.OWN && SELECTED.contains(id)) {
                return true;
            }
        }
        return false;
    }

    // Clicking a crewed friendly vehicle selects/deselects its OWN crew units on the map.
    public static boolean toggleVehicleCrewSelected(VehicleMarker vm) {
        if (vm.ownedCrewIds() == null || vm.ownedCrewIds().length == 0) {
            return false;
        }
        java.util.List<Integer> ownIds = new java.util.ArrayList<>();
        boolean allSelected = true;
        for (int id : vm.ownedCrewIds()) {
            UnitMarker m = BY_ID.get(id);
            if (m != null && m.allegiance() == UnitMarker.Allegiance.OWN) {
                ownIds.add(id);
                if (!SELECTED.contains(id)) {
                    allSelected = false;
                }
            }
        }
        if (ownIds.isEmpty()) {
            return false;
        }
        if (allSelected) {
            SELECTED.removeAll(ownIds);
        } else {
            SELECTED.addAll(ownIds);
        }
        return true;
    }

    public static void clearSelection() {
        SELECTED.clear();
        selectedVehicleId = -1;
    }

    // Live entity ids of selected OWN units - what order packets iterate.
    public static Set<Integer> selectedUnitIds() {
        Set<Integer> ids = new HashSet<>();
        for (int id : SELECTED) {
            UnitMarker m = BY_ID.get(id);
            if (m != null && m.allegiance() == UnitMarker.Allegiance.OWN) {
                ids.add(id);
            }
        }
        return ids;
    }

    // Entity id of the designated non-OWN target (HOSTILE or FRIENDLY/ally) when one is selected, -1 else.
    public static int selectedHostileTargetId() {
        int id = -1;
        int count = 0;
        for (int sel : SELECTED) {
            UnitMarker m = BY_ID.get(sel);
            if (m == null || m.allegiance() == UnitMarker.Allegiance.OWN) {
                continue;
            }
            count++;
            id = sel;
            if (count > 1) {
                return -1;
            }
        }
        return count == 1 ? id : -1;
    }

    // ---- claims -----------------------------------------------------------

    public static void acceptClaims(String dimension, List<PacketSyncClaims.ClaimEntry> entries) {
        claimsDimension = dimension;
        CLAIMS.clear();
        for (PacketSyncClaims.ClaimEntry e : entries) {
            CLAIMS.computeIfAbsent(e.owner(), o -> new HashSet<>())
                    .add(ChunkPos.asLong(e.chunkX(), e.chunkZ()));
        }
        if (onClaimsUpdated != null) {
            onClaimsUpdated.run();
        }
    }

    public static String claimsDimension() {
        return claimsDimension;
    }

    public static Map<UUID, Set<Long>> claims() {
        return CLAIMS;
    }

    @Nullable
    public static UUID claimOwner(int chunkX, int chunkZ) {
        long key = ChunkPos.asLong(chunkX, chunkZ);
        for (Map.Entry<UUID, Set<Long>> e : CLAIMS.entrySet()) {
            if (e.getValue().contains(key)) {
                return e.getKey();
            }
        }
        return null;
    }

    public static boolean isClaimedBy(UUID owner, int chunkX, int chunkZ) {
        Set<Long> mine = CLAIMS.get(owner);
        return mine != null && mine.contains(ChunkPos.asLong(chunkX, chunkZ));
    }

    public static int claimCount(UUID owner) {
        Set<Long> mine = CLAIMS.get(owner);
        return mine == null ? 0 : mine.size();
    }

    // ---- raid ping ----------------------------------------------------------

    public static void acceptRaidPing(String dimension, double x, double z,
                                      long expiryGameTime) {
        pingDimension = dimension;
        pingX = x;
        pingZ = z;
        pingExpiry = expiryGameTime;
    }

    // The live ping, or null when none/expired - the caller passes the client
    // level's game time so expiry rides world ticks, not wall clock.
    @Nullable
    public static double[] raidPing(String dimension, long gameTime) {
        if (pingExpiry < 0 || gameTime >= pingExpiry
                || !pingDimension.equals(dimension)) {
            return null;
        }
        return new double[]{pingX, pingZ};
    }

    public static void acceptAirdropPing(String dimension, double x, double z,
                                         long expiryGameTime) {
        airdropDimension = dimension;
        airdropX = x;
        airdropZ = z;
        airdropExpiry = expiryGameTime;
    }

    @Nullable
    public static double[] airdropPing(String dimension, long gameTime) {
        if (airdropExpiry < 0 || gameTime >= airdropExpiry
                || !airdropDimension.equals(dimension)) {
            return null;
        }
        return new double[]{airdropX, airdropZ};
    }

    // ---- session teardown ---------------------------------------------------

    public static void clear() {
        markers = List.of();
        BY_ID.clear();
        SELECTED.clear();
        vehicleMarkers = List.of();
        depotDimension = "";
        depotPads = List.of();
        depotPadMarkers = List.of();
        worldSpawnPools = Map.of();
        worldRoleLists = Map.of();
        vehicleCatalog = List.of();
        rightClickedVehicle = null;
        claimsDimension = "";
        CLAIMS.clear();
        pingDimension = "";
        pingExpiry = -1;
        airdropDimension = "";
        airdropExpiry = -1;
        casualtyLines = List.of();
        alertLines = List.of();
    }
}
