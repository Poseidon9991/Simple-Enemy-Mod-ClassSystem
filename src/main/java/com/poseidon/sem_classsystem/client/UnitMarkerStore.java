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
    private static final Map<UUID, UnitMarker> BY_UUID = new HashMap<>();
    private static final Set<Integer> SELECTED = new HashSet<>();
    private static List<VehicleMarker> vehicleMarkers = List.of();
    private static String depotDimension = "";
    private static List<net.minecraft.core.BlockPos> depotPads = List.of();
    private static List<DepotPadMarker> depotPadMarkers = List.of();
    private static boolean poolCanEdit = true;
    private static Map<String, List<String>> worldSpawnPools = Map.of();
    private static Map<String, List<String>> worldRoleLists = Map.of();
    private static List<VehicleCatalogEntry> vehicleCatalog = List.of();
    private static List<com.poseidon.sem_classsystem.world.BrigadeSavedData.BrigadeEntry> brigades = List.of();
    private static List<com.poseidon.sem_classsystem.world.BrigadeSavedData.SquadEntry> squads = List.of();
    @Nullable
    private static VehicleMarker rightClickedVehicle;
    @Nullable
    private static UnitMarker rightClickedUnit;
    private static int selectedVehicleId = -1;
    // Persistent RTS control groups 1..9 (slot -> member unit UUIDs, synced from BrigadeSavedData)
    private static final Map<Integer, Set<UUID>> CONTROL_GROUPS = new HashMap<>();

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
        BY_UUID.clear();
        for (UnitMarker m : markers) {
            BY_ID.put(m.entityId(), m);
            if (m.entityUuid() != null) {
                BY_UUID.put(m.entityUuid(), m);
            }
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

    @Nullable
    public static DepotPadMarker depotPadNear(double worldX, double worldZ, double maxRadius) {
        if (depotPadMarkers.isEmpty()) return null;
        double bestSq = maxRadius * maxRadius;
        DepotPadMarker best = null;
        for (DepotPadMarker pad : depotPadMarkers) {
            double dx = (pad.pos().getX() + 0.5D) - worldX;
            double dz = (pad.pos().getZ() + 0.5D) - worldZ;
            double dSq = dx * dx + dz * dz;
            if (dSq <= bestSq) {
                bestSq = dSq;
                best = pad;
            }
        }
        return best;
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

    public static void setRightClickedUnit(@Nullable UnitMarker um) {
        rightClickedUnit = um;
    }

    @Nullable
    public static UnitMarker rightClickedUnit() {
        return rightClickedUnit;
    }

    // ---- brigades, squads & control groups ----------------------------------

    public static void acceptBrigades(
            List<com.poseidon.sem_classsystem.world.BrigadeSavedData.BrigadeEntry> b,
            List<com.poseidon.sem_classsystem.world.BrigadeSavedData.SquadEntry> s,
            Map<Integer, List<UUID>> groups) {
        brigades = List.copyOf(b);
        squads = List.copyOf(s);
        CONTROL_GROUPS.clear();
        if (groups != null) {
            for (Map.Entry<Integer, List<UUID>> e : groups.entrySet()) {
                int slot = e.getKey();
                if (slot >= 1 && slot <= 9 && e.getValue() != null && !e.getValue().isEmpty()) {
                    CONTROL_GROUPS.put(slot, new HashSet<>(e.getValue()));
                }
            }
        }
    }

    public static List<com.poseidon.sem_classsystem.world.BrigadeSavedData.BrigadeEntry> brigades() {
        return brigades;
    }

    public static List<com.poseidon.sem_classsystem.world.BrigadeSavedData.SquadEntry> squads() {
        return squads;
    }

    @Nullable
    public static com.poseidon.sem_classsystem.world.BrigadeSavedData.SquadEntry squadById(@Nullable String id) {
        if (id == null || id.isEmpty()) return null;
        for (var s : squads) {
            if (s.id().equals(id)) return s;
        }
        return null;
    }

    @Nullable
    public static com.poseidon.sem_classsystem.world.BrigadeSavedData.BrigadeEntry brigadeById(@Nullable String id) {
        if (id == null || id.isEmpty()) return null;
        for (var b : brigades) {
            if (b.id().equals(id) || b.name().equalsIgnoreCase(id)) return b;
        }
        return null;
    }

    public static int selectSquad(String squadId, boolean additive) {
        if (squadId == null || squadId.isEmpty()) return 0;
        if (!additive) {
            SELECTED.clear();
            selectedVehicleId = -1;
        }
        int added = 0;
        for (UnitMarker m : markers) {
            if (m.allegiance() == UnitMarker.Allegiance.OWN && squadId.equals(m.squad())) {
                SELECTED.add(m.entityId());
                added++;
            }
        }
        return added;
    }

    public static int selectBrigade(String brigadeIdOrName, boolean additive) {
        if (brigadeIdOrName == null || brigadeIdOrName.isEmpty()) return 0;
        var b = brigadeById(brigadeIdOrName);
        String bId = b != null ? b.id() : brigadeIdOrName;
        String bName = b != null ? b.name() : brigadeIdOrName;
        Set<String> memberSquads = new HashSet<>();
        for (var s : squads) {
            if (bId.equals(s.brigadeId())) {
                memberSquads.add(s.id());
            }
        }
        if (!additive) {
            SELECTED.clear();
            selectedVehicleId = -1;
        }
        int added = 0;
        for (UnitMarker m : markers) {
            if (m.allegiance() == UnitMarker.Allegiance.OWN
                    && (memberSquads.contains(m.squad()) || bName.equalsIgnoreCase(m.brigade()))) {
                SELECTED.add(m.entityId());
                added++;
            }
        }
        return added;
    }

    public static int assignControlGroup(int slot, Set<Integer> unitIds) {
        if (slot < 1 || slot > 9) return 0;
        if (unitIds == null || unitIds.isEmpty()) {
            CONTROL_GROUPS.remove(slot);
            return 0;
        }
        Set<UUID> copy = new HashSet<>();
        for (int id : unitIds) {
            UnitMarker m = BY_ID.get(id);
            if (m != null && m.allegiance() == UnitMarker.Allegiance.OWN && m.entityUuid() != null) {
                copy.add(m.entityUuid());
            }
        }
        if (copy.isEmpty()) {
            CONTROL_GROUPS.remove(slot);
            return 0;
        }
        CONTROL_GROUPS.put(slot, copy);
        return copy.size();
    }

    public static int recallControlGroup(int slot, boolean additive) {
        Set<UUID> group = CONTROL_GROUPS.get(slot);
        if (group == null || group.isEmpty()) return 0;
        if (!additive) {
            SELECTED.clear();
            selectedVehicleId = -1;
        }
        int selected = 0;
        for (UUID uuid : group) {
            UnitMarker m = BY_UUID.get(uuid);
            if (m != null && m.allegiance() == UnitMarker.Allegiance.OWN) {
                SELECTED.add(m.entityId());
                selected++;
            }
        }
        return selected;
    }

    public static int controlGroupOf(int entityId) {
        UnitMarker m = BY_ID.get(entityId);
        if (m == null || m.entityUuid() == null) return 0;
        UUID uuid = m.entityUuid();
        for (int slot = 1; slot <= 9; slot++) {
            Set<UUID> g = CONTROL_GROUPS.get(slot);
            if (g != null && g.contains(uuid)) {
                return slot;
            }
        }
        return 0;
    }

    public static int controlGroupOfVehicle(VehicleMarker vm) {
        if (vm.ownedCrewIds() == null) return 0;
        for (int id : vm.ownedCrewIds()) {
            int g = controlGroupOf(id);
            if (g > 0) return g;
        }
        return 0;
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

    @Nullable
    public static VehicleMarker vehicleMarkerById(int vehicleEntityId) {
        for (VehicleMarker vm : vehicleMarkers) {
            if (vm.entityId() == vehicleEntityId) {
                return vm;
            }
        }
        return null;
    }

    public static boolean hasAnyOwnedHeli() {
        for (VehicleMarker vm : vehicleMarkers) {
            if ("HELI".equals(vm.roleTag())
                    && (vm.crewAllegiance() == 1 || vm.crewAllegiance() == 3)) {
                return true;
            }
        }
        return false;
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
        BY_UUID.clear();
        SELECTED.clear();
        vehicleMarkers = List.of();
        depotDimension = "";
        depotPads = List.of();
        depotPadMarkers = List.of();
        worldSpawnPools = Map.of();
        worldRoleLists = Map.of();
        vehicleCatalog = List.of();
        brigades = List.of();
        squads = List.of();
        rightClickedVehicle = null;
        rightClickedUnit = null;
        CONTROL_GROUPS.clear();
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
