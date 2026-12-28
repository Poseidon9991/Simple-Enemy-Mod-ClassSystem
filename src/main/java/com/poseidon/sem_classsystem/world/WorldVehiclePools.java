package com.poseidon.sem_classsystem.world;

import com.poseidon.sem_classsystem.compat.sbw.SbwCompat;
import com.poseidon.sem_classsystem.config.ClassSystemConfig;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.StringTag;
import net.minecraft.nbt.Tag;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.saveddata.SavedData;
import net.minecraftforge.registries.ForgeRegistries;

import javax.annotation.Nullable;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

// Per-world SavedData holding:
//   1) Editable faction vehicle spawn pools (RU/US/TERRORIST x GROUND/HELI + MORTAR)
//   2) Editable per-role vehicle ID overrides (TANK, ARTILLERY, SPAA, IFV_APC, ATTACK_HELI, TRANSPORT_HELI)
// Seeded once from ClassSystemConfig defaults on world creation, then persisted cleanly per save.
public class WorldVehiclePools extends SavedData {

    private static final String NAME = "semcs_vehicle_pools";
    private static final int MAX_POOL_ENTRIES = 64;
    private static final int MAX_ROLE_ENTRIES = 256;

    public static final List<String> POOL_KEYS = List.of(
            "RU_GROUND", "US_GROUND", "TERRORIST_GROUND",
            "RU_HELI", "US_HELI", "TERRORIST_HELI",
            "RU_PLANE", "US_PLANE", "TERRORIST_PLANE",
            "RU_SHIP", "US_SHIP", "TERRORIST_SHIP",
            "MORTAR"
    );

    public static final List<String> ROLE_KEYS = List.of(
            "TANK", "ARTILLERY", "SPAA", "IFV_APC",
            "ATTACK_HELI", "TRANSPORT_HELI",
            "PLANE_ATTACK", "PLANE_FIGHTER", "PLANE_GUNSHIP", "PLANE_TRANSPORT",
            "SHIP"
    );

    private final Map<String, List<String>> spawnPools = new LinkedHashMap<>();
    private final Map<String, List<String>> roleLists = new LinkedHashMap<>();

    public WorldVehiclePools() {
        seedDefaults();
    }

    private void seedDefaults() {
        for (String key : POOL_KEYS) {
            this.spawnPools.put(key, new ArrayList<>(configDefaultPool(key)));
        }
        for (String role : ROLE_KEYS) {
            this.roleLists.put(role, new ArrayList<>(ClassSystemConfig.sbwRoleOverrideIds(role)));
        }
    }

    private static List<String> configDefaultPool(String poolKey) {
        return switch (poolKey) {
            case "RU_GROUND" -> ClassSystemConfig.sbwGroundPool("RU");
            case "US_GROUND" -> ClassSystemConfig.sbwGroundPool("US");
            case "TERRORIST_GROUND" -> ClassSystemConfig.sbwGroundPool("TERRORIST");
            case "RU_HELI" -> ClassSystemConfig.sbwHeliPool("RU");
            case "US_HELI" -> ClassSystemConfig.sbwHeliPool("US");
            case "TERRORIST_HELI" -> ClassSystemConfig.sbwHeliPool("TERRORIST");
            case "RU_PLANE" -> ClassSystemConfig.sbwPlanePool("RU");
            case "US_PLANE" -> ClassSystemConfig.sbwPlanePool("US");
            case "TERRORIST_PLANE" -> ClassSystemConfig.sbwPlanePool("TERRORIST");
            case "RU_SHIP" -> ClassSystemConfig.sbwShipPool("RU");
            case "US_SHIP" -> ClassSystemConfig.sbwShipPool("US");
            case "TERRORIST_SHIP" -> ClassSystemConfig.sbwShipPool("TERRORIST");
            case "MORTAR" -> ClassSystemConfig.sbwMortarPool();
            default -> List.of();
        };
    }

    public static WorldVehiclePools get(ServerLevel level) {
        return level.getServer().overworld().getDataStorage()
                .computeIfAbsent(WorldVehiclePools::load, WorldVehiclePools::createFresh, NAME);
    }

    private static WorldVehiclePools createFresh() {
        WorldVehiclePools data = new WorldVehiclePools();
        SbwCompat.applyWorldRoleOverrides(data.flatRoleOverrides());
        return data;
    }

    private static WorldVehiclePools load(CompoundTag tag) {
        WorldVehiclePools data = new WorldVehiclePools();
        if (tag.contains("spawnPools", Tag.TAG_COMPOUND)) {
            CompoundTag sp = tag.getCompound("spawnPools");
            for (String key : POOL_KEYS) {
                if (sp.contains(key, Tag.TAG_LIST)) {
                    data.spawnPools.put(key, readStringList(sp.getList(key, Tag.TAG_STRING)));
                }
            }
        }
        if (tag.contains("roleLists", Tag.TAG_COMPOUND)) {
            CompoundTag rl = tag.getCompound("roleLists");
            for (String key : ROLE_KEYS) {
                if (rl.contains(key, Tag.TAG_LIST)) {
                    data.roleLists.put(key, readStringList(rl.getList(key, Tag.TAG_STRING)));
                }
            }
        }
        SbwCompat.applyWorldRoleOverrides(data.flatRoleOverrides());
        return data;
    }

    private static List<String> readStringList(ListTag list) {
        List<String> out = new ArrayList<>(list.size());
        for (int i = 0; i < list.size(); i++) {
            String s = list.getString(i).trim();
            if (!s.isEmpty() && !out.contains(s)) {
                out.add(s);
            }
        }
        return out;
    }

    @Override
    public CompoundTag save(CompoundTag tag) {
        CompoundTag sp = new CompoundTag();
        for (Map.Entry<String, List<String>> e : this.spawnPools.entrySet()) {
            ListTag list = new ListTag();
            for (String id : e.getValue()) list.add(StringTag.valueOf(id));
            sp.put(e.getKey(), list);
        }
        tag.put("spawnPools", sp);

        CompoundTag rl = new CompoundTag();
        for (Map.Entry<String, List<String>> e : this.roleLists.entrySet()) {
            ListTag list = new ListTag();
            for (String id : e.getValue()) list.add(StringTag.valueOf(id));
            rl.put(e.getKey(), list);
        }
        tag.put("roleLists", rl);
        return tag;
    }

    public List<String> pool(String key) {
        return List.copyOf(this.spawnPools.getOrDefault(key, List.of()));
    }

    public Map<String, List<String>> allSpawnPools() {
        Map<String, List<String>> copy = new LinkedHashMap<>();
        for (String key : POOL_KEYS) {
            copy.put(key, List.copyOf(this.spawnPools.getOrDefault(key, List.of())));
        }
        return copy;
    }

    public Map<String, List<String>> allRoleLists() {
        Map<String, List<String>> copy = new LinkedHashMap<>();
        for (String key : ROLE_KEYS) {
            copy.put(key, List.copyOf(this.roleLists.getOrDefault(key, List.of())));
        }
        return copy;
    }

    public Map<String, String> flatRoleOverrides() {
        Map<String, String> map = new LinkedHashMap<>();
        for (String role : ROLE_KEYS) {
            for (String id : this.roleLists.getOrDefault(role, List.of())) {
                map.put(id, role);
            }
        }
        return map;
    }

    @Nullable
    private static String normalizeRegisteredEntityId(@Nullable String raw) {
        if (raw == null) return null;
        String trimmed = raw.trim();
        if (trimmed.isEmpty()) return null;
        ResourceLocation rl = ResourceLocation.tryParse(trimmed);
        if (rl == null || !ForgeRegistries.ENTITY_TYPES.containsKey(rl)) return null;
        return rl.toString();
    }

    public void addToPool(String poolKey, String entityId) {
        String norm = normalizeRegisteredEntityId(entityId);
        if (!POOL_KEYS.contains(poolKey) || norm == null) return;
        List<String> list = this.spawnPools.computeIfAbsent(poolKey, k -> new ArrayList<>());
        if (list.size() >= MAX_POOL_ENTRIES) return;
        if (!list.contains(norm)) {
            list.add(norm);
            setDirty();
        }
    }

    public void removeFromPool(String poolKey, String entityId) {
        List<String> list = this.spawnPools.get(poolKey);
        if (list != null && list.remove(entityId.trim())) {
            setDirty();
        }
    }

    public void resetPool(String poolKey) {
        if (!POOL_KEYS.contains(poolKey)) return;
        this.spawnPools.put(poolKey, new ArrayList<>(configDefaultPool(poolKey)));
        setDirty();
    }

    public void setRoleOverride(String roleKey, String entityId) {
        String norm = normalizeRegisteredEntityId(entityId);
        if (!ROLE_KEYS.contains(roleKey) || norm == null) return;
        for (String r : ROLE_KEYS) {
            List<String> list = this.roleLists.get(r);
            if (list != null) list.remove(norm);
        }
        List<String> dest = this.roleLists.computeIfAbsent(roleKey, k -> new ArrayList<>());
        if (dest.size() < MAX_ROLE_ENTRIES) {
            dest.add(norm);
            setDirty();
        }
    }

    public void removeFromRole(@Nullable String roleKey, String entityId) {
        String norm = entityId != null ? entityId.trim() : "";
        if (norm.isEmpty()) return;
        if (roleKey == null || roleKey.isEmpty()) {
            for (List<String> list : this.roleLists.values()) {
                if (list.remove(norm)) setDirty();
            }
            return;
        }
        List<String> list = this.roleLists.get(roleKey);
        if (list != null && list.remove(norm)) {
            setDirty();
        }
    }

    public void resetRole(String roleKey) {
        if (!ROLE_KEYS.contains(roleKey)) return;
        this.roleLists.put(roleKey, new ArrayList<>(ClassSystemConfig.sbwRoleOverrideIds(roleKey)));
        setDirty();
    }

    public void resetAll() {
        seedDefaults();
        setDirty();
    }
}
