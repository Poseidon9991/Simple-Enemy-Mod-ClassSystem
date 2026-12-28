package com.poseidon.sem_classsystem.compat.sbw;

import com.atsuishio.superbwarfare.data.vehicle.DefaultVehicleData;
import com.atsuishio.superbwarfare.data.vehicle.VehicleData;
import com.atsuishio.superbwarfare.data.vehicle.subdata.EngineType;
import com.atsuishio.superbwarfare.data.vehicle.subdata.VehicleType;
import com.atsuishio.superbwarfare.entity.vehicle.MortarEntity;
import com.atsuishio.superbwarfare.entity.vehicle.SodayoPickUpRocketEntity;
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
    private static final Map<EntityType<?>, Role> OVERRIDE_BY_TYPE = new ConcurrentHashMap<>();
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
        PLANE_ATTACK,
        PLANE_FIGHTER,
        PLANE_GUNSHIP,
        PLANE_TRANSPORT,
        SHIP,
        NON_GROUND
    }

    private HullClassifier() {}

    public static boolean isMortar(@Nullable Entity entity) {
        return entity instanceof MortarEntity;
    }

    public static boolean isType63(@Nullable Entity entity) {
        return entity instanceof Type63Entity;
    }

    public static boolean isSodayoRocket(@Nullable Entity entity) {
        return entity instanceof SodayoPickUpRocketEntity;
    }

    public static boolean isMlrs(@Nullable Entity entity) {
        if (!(entity instanceof VehicleEntity vehicle)) return false;
        if (entity instanceof SodayoPickUpRocketEntity || entity instanceof Type63Entity) return true;
        ResourceLocation key = ForgeRegistries.ENTITY_TYPES.getKey(vehicle.getType());
        if (key == null) return false;
        String path = key.getPath().toLowerCase(Locale.ROOT);
        return path.contains("grad") || path.contains("bm21") || path.contains("bm_21")
                || path.contains("bm30") || path.contains("bm_30") || path.contains("mlrs")
                || path.contains("himars") || path.contains("m270") || path.contains("katyusha")
                || path.contains("tos1") || path.contains("tos_1") || path.contains("smerch")
                || path.contains("uragan") || path.contains("pick_up_rocket")
                || path.contains("type63") || path.contains("type_63");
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

    public static boolean isAirplaneHull(@Nullable Entity entity) {
        if (!(entity instanceof VehicleEntity vehicle) || isMortar(entity) || isType63(entity)) return false;
        EngineType eng = engineType(vehicle);
        if (eng == EngineType.AIRCRAFT || eng == EngineType.TOM6) return true;
        return eng != EngineType.HELICOPTER && eng != EngineType.SHIP
                && vehicle.getVehicleType() == VehicleType.AIRPLANE;
    }

    public static boolean isShipHull(@Nullable Entity entity) {
        if (!(entity instanceof VehicleEntity vehicle) || isMortar(entity) || isType63(entity)) return false;
        EngineType eng = engineType(vehicle);
        if (eng == EngineType.SHIP) return true;
        return eng != EngineType.AIRCRAFT && eng != EngineType.HELICOPTER && eng != EngineType.TOM6
                && vehicle.getVehicleType() == VehicleType.BOAT;
    }

    public static boolean isAirHull(@Nullable Entity entity) {
        return isHelicopterHull(entity) || isAirplaneHull(entity);
    }

    public static boolean isBoardableVehicle(@Nullable Entity entity) {
        return isGroundHull(entity) || isHelicopterHull(entity) || isAirplaneHull(entity) || isShipHull(entity);
    }

    public static boolean isPlaneRole(Role role) {
        return role == Role.PLANE_ATTACK || role == Role.PLANE_FIGHTER
                || role == Role.PLANE_GUNSHIP || role == Role.PLANE_TRANSPORT;
    }

    private static Role classifyPlanePath(String path, @Nullable VehicleEntity vehicle) {
        if (path.contains("ac130") || path.contains("ac_130") || path.contains("gunship") || path.contains("spooky")) {
            return Role.PLANE_GUNSHIP;
        }
        if (path.contains("a400") || path.contains("c130") || path.contains("c_130")
                || path.contains("c17") || path.contains("il76") || path.contains("an12")
                || path.contains("y20") || path.contains("transport") || path.contains("cargo")) {
            return Role.PLANE_TRANSPORT;
        }
        if (vehicle != null) {
            int armedPassengerSeats = 0;
            int maxP = vehicle.getMaxPassengers();
            for (int s = 1; s < maxP; s++) {
                if (VehicleWeapons.seatHasWeapon(vehicle, s)) armedPassengerSeats++;
            }
            if (armedPassengerSeats >= 2 && !VehicleWeapons.seatHasWeapon(vehicle, 0)) {
                return Role.PLANE_GUNSHIP;
            }
            if (!VehicleWeapons.seatHasWeapon(vehicle, 0) && armedPassengerSeats == 0 && maxP >= 3) {
                return Role.PLANE_TRANSPORT;
            }
        }
        if (path.contains("j16") || path.contains("j_16") || path.contains("j20") || path.contains("j_20")
                || path.contains("j10") || path.contains("j_10") || path.contains("j11") || path.contains("j_11")
                || path.contains("jf17") || path.contains("jf_17")
                || path.contains("f14") || path.contains("f_14") || path.contains("f15") || path.contains("f_15")
                || path.contains("f16") || path.contains("f_16") || path.contains("f18") || path.contains("f_18")
                || path.contains("f22") || path.contains("f_22") || path.contains("f35") || path.contains("f_35")
                || path.contains("f_4") || path.contains("phantom") || path.contains("hornet")
                || path.contains("viper") || path.contains("raptor") || path.contains("flanker")
                || path.contains("fulcrum") || path.contains("su27") || path.contains("su_27")
                || path.contains("su30") || path.contains("su_30") || path.contains("su35") || path.contains("su_35")
                || path.contains("su57") || path.contains("su_57") || path.contains("mig")
                || path.contains("mirage") || path.contains("rafale") || path.contains("eurofighter")
                || path.contains("typhoon") || path.contains("gripen") || path.contains("tornado")
                || path.contains("draken") || path.contains("viggen") || path.contains("spitfire")
                || path.contains("bf109") || path.contains("bf_109") || path.contains("fw190") || path.contains("fw_190")
                || path.contains("p51") || path.contains("p_51") || path.contains("a6m")
                || path.contains("fighter")) {
            return Role.PLANE_FIGHTER;
        }
        return Role.PLANE_ATTACK;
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
        OVERRIDE_BY_TYPE.clear();
        CATALOG_CACHE = null;
    }

    public static void clearWorldState() {
        WORLD_ROLE_OVERRIDES = Map.of();
        OVERRIDE_BY_TYPE.clear();
        CATALOG_CACHE = null;
    }

    @Nullable
    public static Role overrideOf(Entity vehicle) {
        Map<String, Role> map = WORLD_ROLE_OVERRIDES;
        if (map.isEmpty()) return null;
        EntityType<?> type = vehicle.getType();
        Role cached = OVERRIDE_BY_TYPE.get(type);
        if (cached != null) return cached == Role.NON_GROUND ? null : cached;
        ResourceLocation key = ForgeRegistries.ENTITY_TYPES.getKey(type);
        Role found = key != null ? map.get(key.toString()) : null;
        OVERRIDE_BY_TYPE.put(type, found != null ? found : Role.NON_GROUND);
        return found;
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
        return vehicle.getVehicleType() == VehicleType.AA
                || UltimaRatioCompat.isVlsSam(vehicle)
                || UltimaRatioCompat.isRadarVehicle(vehicle)
                || looksLikeAirDefenseKey(vehicle);
    }

    public static Role roleOf(VehicleEntity vehicle) {
        Role ov = overrideOf(vehicle);
        if (isHelicopterHull(vehicle)) {
            if (ov == Role.TRANSPORT_HELI || ov == Role.ATTACK_HELI) return ov;
            return isTransportHelicopter(vehicle) ? Role.TRANSPORT_HELI : Role.ATTACK_HELI;
        }
        if (isAirplaneHull(vehicle)) {
            if (ov != null && isPlaneRole(ov)) return ov;
            ResourceLocation key = ForgeRegistries.ENTITY_TYPES.getKey(vehicle.getType());
            String path = key != null ? key.getPath().toLowerCase(Locale.ROOT) : "";
            return classifyPlanePath(path, vehicle);
        }
        if (isShipHull(vehicle)) {
            return Role.SHIP;
        }
        if (!isGroundHull(vehicle)) return Role.NON_GROUND;
        if (ov == Role.TANK || ov == Role.IFV_APC || ov == Role.SPAA
                || ov == Role.CAR || ov == Role.ARTILLERY) {
            return ov;
        }
        VehicleType vt = vehicle.getVehicleType();
        // Check air-defense BEFORE ArtilleryEntity because UR Mamba / VL MICA extend SpArtilleryEntity.
        if (vt == VehicleType.AA
                || UltimaRatioCompat.isVlsSam(vehicle)
                || UltimaRatioCompat.isRadarVehicle(vehicle)
                || (!isEmplacement(vehicle) && looksLikeAirDefenseKey(vehicle))) {
            return Role.SPAA;
        }
        if (vehicle instanceof ArtilleryEntity || looksLikeArtilleryKey(vehicle) || vt == VehicleType.ARTILLERY) {
            return Role.ARTILLERY;
        }
        if (isEmplacement(vehicle)) return Role.EMPLACEMENT;
        return switch (vt) {
            case TANK -> Role.TANK;
            case APC -> Role.IFV_APC;
            case CAR -> Role.CAR;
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
                || path.contains("zu_23") || path.contains("bofors") || path.contains("aa_gun")
                || path.contains("m6a2") || path.contains("linebacker") || path.contains("asrad")
                || path.contains("serval_dsa") || path.contains("serval_lad")
                || path.contains("vl_mica") || path.contains("mamba") || path.contains("samp_t")
                || path.contains("lav_ad") || path.contains("hpj_11") || path.contains("hpj11");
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
                || path.contains("mepac") || path.contains("sodayo_pick_up_rocket")
                || path.contains("pick_up_rocket");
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
            } else if (eng == EngineType.AIRCRAFT || eng == EngineType.TOM6 || vt == VehicleType.AIRPLANE) {
                cat = "PLANE";
                role = classifyPlanePath(path, null).name();
            } else if (drivable) {
                cat = "GROUND";
                if (isAirDefensePath(path) || vt == VehicleType.AA) role = "SPAA";
                else if (isArtilleryPath(path) || path.contains("mortar") || vt == VehicleType.ARTILLERY) role = "ARTILLERY";
                else if (vt == VehicleType.APC) role = "IFV_APC";
                else if (vt == VehicleType.TANK || eng == EngineType.TRACK) role = "TANK";
                else role = "CAR";
            } else if (eng == EngineType.SHIP || vt == VehicleType.BOAT) {
                cat = "SHIP";
                role = "SHIP";
            } else if (vt == VehicleType.DRONE) {
                cat = "OTHER";
                role = vt.name();
            } else if (vt == VehicleType.DEFENSE || eng == EngineType.FIXED || eng == EngineType.EMPTY) {
                cat = "EMPL";
                if (isAirDefensePath(path) || vt == VehicleType.AA) role = "SPAA";
                else if (isArtilleryPath(path) || vt == VehicleType.ARTILLERY) role = "ARTILLERY";
                else role = "EMPLACEMENT";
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
