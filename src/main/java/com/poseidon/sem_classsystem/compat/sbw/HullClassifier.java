package com.poseidon.sem_classsystem.compat.sbw;

import com.atsuishio.superbwarfare.data.vehicle.DefaultVehicleData;
import com.atsuishio.superbwarfare.data.vehicle.VehicleData;
import com.atsuishio.superbwarfare.data.vehicle.subdata.EngineType;
import com.atsuishio.superbwarfare.data.vehicle.subdata.VehicleType;
import com.atsuishio.superbwarfare.entity.vehicle.MortarEntity;
import com.atsuishio.superbwarfare.entity.vehicle.Type63Entity;
import com.atsuishio.superbwarfare.entity.vehicle.base.ArtilleryEntity;
import com.atsuishio.superbwarfare.entity.vehicle.base.VehicleEntity;
import com.poseidon.sem_classsystem.map.VehicleCatalogEntry;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityType;
import net.minecraftforge.registries.ForgeRegistries;

import javax.annotation.Nullable;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

// Dynamic vehicle role & locomotion classifier covering SBW, FCP 2.0, and Ultima Ratio hulls.
public final class HullClassifier {

    private static final Map<EntityType<?>, Boolean> ARTY_KEY_CACHE = new ConcurrentHashMap<>();
    private static final Map<EntityType<?>, Boolean> AA_KEY_CACHE = new ConcurrentHashMap<>();
    private static final Map<EntityType<?>, Boolean> TRANSPORT_HELI_CACHE = new ConcurrentHashMap<>();
    private static volatile Map<String, Role> WORLD_ROLE_OVERRIDES = Map.of();
    @Nullable
    private static volatile List<VehicleCatalogEntry> CATALOG_CACHE;

    public enum Role {
        TANK,
        IFV_APC,
        SPAA,
        CAR,
        ARTILLERY,
        EMPLACEMENT,
        ATTACK_HELI,
        TRANSPORT_HELI,
        NON_GROUND
    }

    private HullClassifier() {}

    public static boolean isMortar(@Nullable Entity entity) {
        return entity instanceof MortarEntity;
    }

    public static boolean isType63(@Nullable Entity entity) {
        return entity instanceof Type63Entity;
    }

    private static EngineType engineType(VehicleEntity vehicle) {
        try {
            EngineType t = vehicle.computed().getEngineType();
            return t != null ? t : EngineType.EMPTY;
        } catch (Throwable ignored) {
            return EngineType.EMPTY;
        }
    }

    public static boolean isGroundHull(@Nullable Entity entity) {
        if (!(entity instanceof VehicleEntity vehicle) || isMortar(entity) || isType63(entity)) return false;
        EngineType eng = engineType(vehicle);
        if (eng == EngineType.HELICOPTER || eng == EngineType.AIRCRAFT
                || eng == EngineType.SHIP || eng == EngineType.TOM6) {
            return false;
        }
        VehicleType vt = vehicle.getVehicleType();
        return vt != VehicleType.AIRPLANE && vt != VehicleType.HELICOPTER
                && vt != VehicleType.BOAT && vt != VehicleType.DRONE;
    }

    public static boolean isDrivableGroundHull(@Nullable Entity entity) {
        if (!isGroundHull(entity)) return false;
        VehicleEntity vehicle = (VehicleEntity) entity;
        EngineType eng = engineType(vehicle);
        return eng == EngineType.TRACK || eng == EngineType.WHEEL || eng == EngineType.WHEELCHAIR;
    }

    public static boolean isHelicopterHull(@Nullable Entity entity) {
        if (!(entity instanceof VehicleEntity vehicle) || isMortar(entity)) return false;
        EngineType eng = engineType(vehicle);
        if (eng == EngineType.HELICOPTER) return true;
        return eng != EngineType.AIRCRAFT && eng != EngineType.SHIP && eng != EngineType.TOM6
                && vehicle.getVehicleType() == VehicleType.HELICOPTER;
    }

    public static boolean isBoardableVehicle(@Nullable Entity entity) {
        return isGroundHull(entity) || isHelicopterHull(entity);
    }

    public static boolean isTransportHelicopter(VehicleEntity vehicle) {
        if (!isHelicopterHull(vehicle)) return false;
        Role ov = overrideOf(vehicle);
        if (ov != null) return ov == Role.TRANSPORT_HELI;
        if (!vehicle.hasWeapon(0) && vehicle.getMaxPassengers() >= 2) return true;
        return TRANSPORT_HELI_CACHE.computeIfAbsent(vehicle.getType(), type -> {
            ResourceLocation key = ForgeRegistries.ENTITY_TYPES.getKey(type);
            if (key == null) return false;
            return isTransportHeliPath(key.getPath().toLowerCase(Locale.ROOT));
        });
    }

    private static boolean isTransportHeliPath(String path) {
        return path.contains("transport") || path.contains("uh60") || path.contains("uh_60")
                || path.contains("blackhawk") || path.contains("mi8") || path.contains("mi_8")
                || path.contains("mi17") || path.contains("chinook") || path.contains("ch47")
                || path.contains("ch53") || path.contains("huey") || path.contains("uh1")
                || path.contains("z20") || path.contains("nh90");
    }

    public static void setWorldRoleOverrides(Map<String, Role> overrides) {
        WORLD_ROLE_OVERRIDES = overrides == null || overrides.isEmpty() ? Map.of() : Map.copyOf(overrides);
    }

    @Nullable
    public static Role overrideOf(Entity vehicle) {
        if (WORLD_ROLE_OVERRIDES.isEmpty()) return null;
        ResourceLocation key = ForgeRegistries.ENTITY_TYPES.getKey(vehicle.getType());
        return key != null ? WORLD_ROLE_OVERRIDES.get(key.toString()) : null;
    }

    public static boolean isTracked(VehicleEntity vehicle) {
        return engineType(vehicle) == EngineType.TRACK;
    }

    public static boolean isWheeled(VehicleEntity vehicle) {
        EngineType eng = engineType(vehicle);
        return eng == EngineType.WHEEL || eng == EngineType.WHEELCHAIR;
    }

    public static boolean isEmplacement(VehicleEntity vehicle) {
        if (isMortar(vehicle) || isType63(vehicle)) return false;
        EngineType eng = engineType(vehicle);
        VehicleType vt = vehicle.getVehicleType();
        return eng == EngineType.EMPTY || eng == EngineType.FIXED
                || vt == VehicleType.DEFENSE;
    }

    public static boolean isAirDefense(VehicleEntity vehicle) {
        Role ov = overrideOf(vehicle);
        if (ov != null) return ov == Role.SPAA;
        return vehicle.getVehicleType() == VehicleType.AA || looksLikeAirDefenseKey(vehicle);
    }

    public static Role roleOf(VehicleEntity vehicle) {
        Role ov = overrideOf(vehicle);
        if (isHelicopterHull(vehicle)) {
            if (ov == Role.TRANSPORT_HELI || ov == Role.ATTACK_HELI) return ov;
            return isTransportHelicopter(vehicle) ? Role.TRANSPORT_HELI : Role.ATTACK_HELI;
        }
        if (!isGroundHull(vehicle)) return Role.NON_GROUND;
        if (ov == Role.TANK || ov == Role.IFV_APC || ov == Role.SPAA
                || ov == Role.CAR || ov == Role.ARTILLERY) {
            return ov;
        }
        if (isType63(vehicle) || vehicle instanceof ArtilleryEntity || looksLikeArtilleryKey(vehicle)) {
            return Role.ARTILLERY;
        }
        VehicleType vt = vehicle.getVehicleType();
        if (vt == VehicleType.ARTILLERY) {
            return Role.ARTILLERY;
        }
        if (vt == VehicleType.AA || (!isEmplacement(vehicle) && looksLikeAirDefenseKey(vehicle))) {
            return Role.SPAA;
        }
        if (isEmplacement(vehicle)) return Role.EMPLACEMENT;
        return switch (vt) {
            case TANK -> Role.TANK;
            case APC -> Role.IFV_APC;
            case AA -> Role.SPAA;
            case CAR -> Role.CAR;
            case DEFENSE -> Role.EMPLACEMENT;
            default -> isTracked(vehicle) ? Role.TANK : Role.CAR;
        };
    }

    private static boolean looksLikeAirDefenseKey(VehicleEntity vehicle) {
        return AA_KEY_CACHE.computeIfAbsent(vehicle.getType(), type -> {
            ResourceLocation key = ForgeRegistries.ENTITY_TYPES.getKey(type);
            return key != null && isAirDefensePath(key.getPath().toLowerCase(Locale.ROOT));
        });
    }

    private static boolean isAirDefensePath(String path) {
        return path.contains("spaa") || path.contains("shilka") || path.contains("zsu")
                || path.contains("tunguska") || path.contains("pantsir") || path.contains("gepard")
                || path.contains("flak") || path.contains("avenger") || path.contains("stinger")
                || path.contains("igla") || path.contains("vulcan") || path.contains("roland")
                || path.contains("crotale") || path.contains("antiair") || path.contains("anti_air")
                || path.contains("phalanx") || path.contains("adats") || path.contains("zu23")
                || path.contains("zu_23") || path.contains("bofors") || path.contains("aa_gun");
    }

    private static boolean looksLikeArtilleryKey(VehicleEntity vehicle) {
        return ARTY_KEY_CACHE.computeIfAbsent(vehicle.getType(), type -> {
            ResourceLocation key = ForgeRegistries.ENTITY_TYPES.getKey(type);
            return key != null && isArtilleryPath(key.getPath().toLowerCase(Locale.ROOT));
        });
    }

    private static boolean isArtilleryPath(String path) {
        boolean isSpg9 = path.contains("spg9") || path.contains("spg_9");
        return path.contains("himars") || path.contains("grad") || path.contains("bm21")
                || path.contains("bm_21") || path.contains("bm30") || path.contains("bm_30")
                || path.contains("mlrs") || path.contains("type63") || path.contains("type_63")
                || path.contains("artillery") || path.contains("howitzer") || (!isSpg9 && path.contains("spg"))
                || path.contains("m109") || path.contains("m270") || path.contains("plz")
                || path.contains("katyusha") || path.contains("tos1") || path.contains("tos_1")
                || path.contains("2s1") || path.contains("2s3") || path.contains("2s19")
                || path.contains("msta") || path.contains("pzh") || path.contains("paladin")
                || path.contains("smerch") || path.contains("uragan") || path.contains("caesar")
                || path.contains("archer") || path.contains("m777") || path.contains("d30")
                || path.contains("d_30") || path.contains("thundart") || path.contains("hades")
                || path.contains("mepac");
    }

    public static List<VehicleCatalogEntry> scanCatalog() {
        List<VehicleCatalogEntry> cached = CATALOG_CACHE;
        if (cached != null && !cached.isEmpty()) return cached;

        List<VehicleCatalogEntry> out = new ArrayList<>();
        for (EntityType<?> type : ForgeRegistries.ENTITY_TYPES) {
            ResourceLocation key = ForgeRegistries.ENTITY_TYPES.getKey(type);
            if (key == null) continue;
            String id = key.toString();
            String path = key.getPath().toLowerCase(Locale.ROOT);
            boolean isVehClass = false;
            try {
                isVehClass = VehicleEntity.class.isAssignableFrom(type.getBaseClass());
            } catch (Throwable ignored) {
            }
            DefaultVehicleData data = null;
            try {
                data = VehicleData.getDefault(type);
            } catch (Throwable ignored) {
            }
            boolean hasData = data != null && data.getId() != null && !data.getId().isEmpty()
                    && (data.getMaxHealth() > 0.0F || isVehClass || path.contains("mortar") || path.contains("type_63"));
            if (!isVehClass && !hasData) continue;

            EngineType eng = data != null && data.getEngineType() != null ? data.getEngineType() : EngineType.EMPTY;
            VehicleType vt = data != null && data.getType() != null ? data.getType() : VehicleType.EMPTY;

            String cat;
            String role;
            boolean drivable = eng == EngineType.TRACK || eng == EngineType.WHEEL || eng == EngineType.WHEELCHAIR;
            if (!drivable && (path.contains("mortar") || path.contains("type_63") || path.contains("type63"))) {
                cat = "MORTAR";
                role = "MORTAR";
            } else if (eng == EngineType.HELICOPTER || vt == VehicleType.HELICOPTER) {
                cat = "HELI";
                role = isTransportHeliPath(path) ? "TRANSPORT_HELI" : "ATTACK_HELI";
            } else if (drivable) {
                cat = "GROUND";
                if (isArtilleryPath(path) || path.contains("mortar") || vt == VehicleType.ARTILLERY) role = "ARTILLERY";
                else if (isAirDefensePath(path) || vt == VehicleType.AA) role = "SPAA";
                else if (vt == VehicleType.APC) role = "IFV_APC";
                else if (vt == VehicleType.TANK || eng == EngineType.TRACK) role = "TANK";
                else role = "CAR";
            } else if (vt == VehicleType.DEFENSE || eng == EngineType.FIXED || eng == EngineType.EMPTY) {
                cat = "EMPL";
                if (isArtilleryPath(path) || vt == VehicleType.ARTILLERY) role = "ARTILLERY";
                else role = isAirDefensePath(path) || vt == VehicleType.AA ? "SPAA" : "EMPLACEMENT";
            } else {
                cat = "OTHER";
                role = vt.name();
            }

            String name = type.getDescription().getString();
            if (name.isBlank() || name.startsWith("entity.")) {
                name = key.getPath();
            }
            out.add(new VehicleCatalogEntry(id, name, cat, role));
        }
        out.sort(Comparator.comparing(VehicleCatalogEntry::category).thenComparing(VehicleCatalogEntry::name));
        CATALOG_CACHE = List.copyOf(out);
        return CATALOG_CACHE;
    }
}
