package com.poseidon.sem_classsystem.world;

import com.poseidon.sem_classsystem.compat.sbw.SbwCompat;
import com.poseidon.sem_classsystem.config.ClassSystemConfig;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.StringTag;
import net.minecraft.nbt.Tag;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.saveddata.SavedData;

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

    public static final List<String> POOL_KEYS = List.of(
            "RU_GROUND", "US_GROUND", "TERRORIST_GROUND",
            "RU_HELI", "US_HELI", "TERRORIST_HELI",
            "MORTAR"
    );

    public static final List<String> ROLE_KEYS = List.of(
            "TANK", "ARTILLERY", "SPAA", "IFV_APC", "ATTACK_HELI", "TRANSPORT_HELI"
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
            case "MORTAR" -> ClassSystemConfig.sbwMortarPool();
            default -> List.of();
        };
    }

    public static WorldVehiclePools get(ServerLevel level) {
        WorldVehiclePools data = level.getServer().overworld().getDataStorage()
                .computeIfAbsent(WorldVehiclePools::load, WorldVehiclePools::new, NAME);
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

    public void addToPool(String poolKey, String entityId) {
        if (!POOL_KEYS.contains(poolKey) || entityId.isBlank()) return;
        List<String> list = this.spawnPools.computeIfAbsent(poolKey, k -> new ArrayList<>());
        if (!list.contains(entityId)) {
            list.add(entityId);
            setDirty();
        }
    }

    public void removeFromPool(String poolKey, String entityId) {
        List<String> list = this.spawnPools.get(poolKey);
        if (list != null && list.remove(entityId)) {
            setDirty();
        }
    }

    public void resetPool(String poolKey) {
        if (!POOL_KEYS.contains(poolKey)) return;
        this.spawnPools.put(poolKey, new ArrayList<>(configDefaultPool(poolKey)));
        setDirty();
    }

    public void setRoleOverride(String roleKey, String entityId) {
        if (!ROLE_KEYS.contains(roleKey) || entityId.isBlank()) return;
        for (String r : ROLE_KEYS) {
            List<String> list = this.roleLists.get(r);
            if (list != null) list.remove(entityId);
        }
        this.roleLists.computeIfAbsent(roleKey, k -> new ArrayList<>()).add(entityId);
        setDirty();
    }

    public void removeFromRole(@Nullable String roleKey, String entityId) {
        if (roleKey == null || roleKey.isEmpty()) {
            for (List<String> list : this.roleLists.values()) {
                if (list.remove(entityId)) setDirty();
            }
            return;
        }
        List<String> list = this.roleLists.get(roleKey);
        if (list != null && list.remove(entityId)) {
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
