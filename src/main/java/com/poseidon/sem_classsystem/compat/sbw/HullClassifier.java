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
    private static final Map<EntityType<?>, Boolean> RADAR_EQUIPPED_CACHE = new ConcurrentHashMap<>();
    private static final Map<EntityType<?>, Boolean> TRANSPORT_HELI_CACHE = new ConcurrentHashMap<>();
    private static volatile boolean radarGetterResolved = false;
    @Nullable private static java.lang.reflect.Method mGetRadar;
    private static final Map<EntityType<?>, Role> OVERRIDE_BY_TYPE = new ConcurrentHashMap<>();
    private static final Map<EntityType<?>, VehicleRoleInfo> ROLE_INFO_CACHE = new ConcurrentHashMap<>();
    private static volatile Map<String, Role> WORLD_ROLE_OVERRIDES = Map.of();
    @Nullable
    private static volatile List<VehicleCatalogEntry> CATALOG_CACHE;

    public record VehicleRoleInfo(
            String roleCode,
            String roleName,
            int colorRgb,
            List<String> tags,
            String packName
    ) {}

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
                || path.contains("himars") || path.contains("m270") || path.contains("bkan")
                || path.contains("thundart")
                || path.contains("katyusha") || path.contains("tos1") || path.contains("tos_1")
                || path.contains("smerch") || path.contains("uragan") || path.contains("pick_up_rocket")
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
        if (DragonRiseCompat.isUtilityBuilding(vehicle)) return false;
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
        if (DragonRiseCompat.isUtilityBuilding(entity)) return false;
        return isGroundHull(entity) || isHelicopterHull(entity) || isAirplaneHull(entity) || isShipHull(entity);
    }

    public static boolean isPlaneRole(Role role) {
        return role == Role.PLANE_ATTACK || role == Role.PLANE_FIGHTER
                || role == Role.PLANE_GUNSHIP || role == Role.PLANE_TRANSPORT;
    }

    static Role classifyPlanePath(String path, @Nullable VehicleEntity vehicle) {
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
                || path.contains("fa18") || path.contains("fa_18")
                || path.contains("f22") || path.contains("f_22") || path.contains("f35") || path.contains("f_35")
                || path.contains("f_4") || path.contains("phantom") || path.contains("hornet")
                || path.contains("viper") || path.contains("raptor") || path.contains("flanker")
                || path.contains("fulcrum") || path.contains("su27") || path.contains("su_27")
                || path.contains("su30") || path.contains("su_30") || path.contains("su35") || path.contains("su_35")
                || path.contains("su57") || path.contains("su_57") || path.contains("mig")
                || path.contains("mirage") || path.contains("rafale") || path.contains("refale")
                || path.contains("j8") || path.contains("j_8") || path.contains("j15") || path.contains("j_15")
                || path.contains("j35") || path.contains("j_35") || path.contains("jas39") || path.contains("jas_39")
                || path.contains("su24") || path.contains("su_24") || path.contains("syy651")
                || path.contains("eurofighter")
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

    static boolean isTransportHeliPath(String path) {
        return path.contains("transport") || path.contains("uh60") || path.contains("uh_60")
                || path.contains("blackhawk") || path.contains("mi8") || path.contains("mi_8")
                || path.contains("mi17") || path.contains("chinook") || path.contains("ch47")
                || path.contains("ch53") || path.contains("huey") || path.contains("uh1")
                || path.contains("z20") || path.contains("nh90") || path.contains("nh_90")
                || path.equals("z9") || path.equals("z_9");
    }

    public static void setWorldRoleOverrides(Map<String, Role> overrides) {
        WORLD_ROLE_OVERRIDES = overrides == null || overrides.isEmpty() ? Map.of() : Map.copyOf(overrides);
        OVERRIDE_BY_TYPE.clear();
        ROLE_INFO_CACHE.clear();
        CATALOG_CACHE = null;
    }

    public static void clearWorldState() {
        WORLD_ROLE_OVERRIDES = Map.of();
        OVERRIDE_BY_TYPE.clear();
        ROLE_INFO_CACHE.clear();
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

    // Distinguishes genuine radar-equipped AA / SAM / Radar vehicles (Shilka, Tunguska, Gepard,
    // 625E, FlaRakPz, Pantsir, Mamba, VL MICA, VSR/Arabel) from optical-only AA gun trucks and
    // emplacements (Ural-4320 ZU-23, ZU-23, Bofors, DShK, M2HB) which have NO onboard air radar.
    public static boolean hasOwnAirRadar(@Nullable VehicleEntity vehicle) {
        if (vehicle == null) return false;
        if (UltimaRatioCompat.isRadarVehicle(vehicle) || UltimaRatioCompat.isVlsSam(vehicle)) {
            return true;
        }
        return RADAR_EQUIPPED_CACHE.computeIfAbsent(vehicle.getType(), type -> {
            if (hasSbwRadarEntries(vehicle)) {
                return true;
            }
            ResourceLocation key = ForgeRegistries.ENTITY_TYPES.getKey(type);
            if (key != null && hasOwnAirRadarPath(key.getPath().toLowerCase(Locale.ROOT))) {
                return true;
            }
            // Vehicles carrying radar/IR SAM missiles are radar/seeker AA systems
            int maxSeats = Math.max(1, vehicle.getMaxPassengers());
            for (int s = 0; s < maxSeats; s++) {
                var seat = vehicle.getSeat(s);
                if (seat == null || seat.weapons().isEmpty()) continue;
                for (int w = 0; w < seat.weapons().size(); w++) {
                    if (VehicleWeapons.isAaMissileSlot(vehicle, s, w)) {
                        return true;
                    }
                }
            }
            return false;
        });
    }

    private static boolean hasSbwRadarEntries(VehicleEntity vehicle) {
        try {
            if (!radarGetterResolved) {
                try {
                    mGetRadar = DefaultVehicleData.class.getMethod("getRadar");
                } catch (Throwable ignored) {
                }
                radarGetterResolved = true;
            }
            if (mGetRadar != null) {
                Object list = mGetRadar.invoke(vehicle.computed());
                if (list instanceof java.util.Collection<?> col && !col.isEmpty()) {
                    return true;
                }
            }
        } catch (Throwable ignored) {
        }
        return false;
    }

    // Pure helper for unit tests: true ONLY for vehicles with real onboard search/track radar
    // (explicitly excludes optical-only ZU-23 gun trucks/emplacements, WW2 flak/bofors, and HMGs).
    public static boolean hasOwnAirRadarPath(String path) {
        if (path == null || path.isEmpty()) return false;
        String p = path.toLowerCase(Locale.ROOT);
        if (p.contains("zu23") || p.contains("zu_23") || p.contains("bofors")
                || p.contains("dshk") || p.contains("qjz89") || p.equals("m2") || p.contains("mk19")
                || p.contains("serval_lad")) {
            return false;
        }
        return p.contains("radar") || p.contains("mamba") || p.contains("samp_t") || p.contains("vl_mica")
                || p.contains("shilka") || p.contains("zsu234") || p.contains("zsu_23")
                || p.contains("tunguska") || p.contains("pantsir") || p.contains("gepard")
                || p.contains("flarak") || p.contains("625e") || p.contains("2s38") || p.contains("2s_38")
                || p.contains("adats") || p.contains("roland") || p.contains("crotale")
                || p.contains("asrad") || p.contains("lav_ad") || p.contains("hpj_11") || p.contains("hpj11")
                || p.contains("phalanx") || p.contains("l1a2") || p.contains("linebacker")
                || p.contains("m6a2") || p.contains("avenger") || p.contains("serval_dsa");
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
        if (DragonRiseCompat.isUtilityBuilding(vehicle)) return Role.NON_GROUND;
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
        if (isEmplacement(vehicle)) return Role.EMPLACEMENT;
        if (vehicle instanceof ArtilleryEntity || looksLikeArtilleryKey(vehicle) || vt == VehicleType.ARTILLERY) {
            return Role.ARTILLERY;
        }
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

    static boolean isAirDefensePath(String path) {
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
                || path.contains("lav_ad") || path.contains("hpj_11") || path.contains("hpj11")
                || path.contains("flarak") || path.contains("l1a2") || path.contains("625e")
                || path.contains("2s38") || path.contains("2s_38")
                || path.equals("akm") || path.startsWith("akm_");
    }

    private static boolean looksLikeArtilleryKey(VehicleEntity vehicle) {
        return ARTY_KEY_CACHE.computeIfAbsent(vehicle.getType(), type -> {
            ResourceLocation key = ForgeRegistries.ENTITY_TYPES.getKey(type);
            return key != null && isArtilleryPath(key.getPath().toLowerCase(Locale.ROOT));
        });
    }

    static boolean isArtilleryPath(String path) {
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
                || path.contains("mepac") || path.contains("bkan")
                || path.contains("sodayo_pick_up_rocket") || path.contains("pick_up_rocket");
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
            if ("dragonrise_reforge:t90mhigh".equals(id)) continue;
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
            if ("dragonrise_reforge:shield".equals(id)
                    || "dragonrise_reforge:ammo_supply_station".equals(id)
                    || "dragonrise_reforge:generator".equals(id)) {
                cat = "OTHER";
                role = "UTILITY";
            } else if (!drivable && (path.contains("mortar") || path.contains("type_63") || path.contains("type63"))) {
                cat = "MORTAR";
                role = "MORTAR";
            } else if (eng == EngineType.AIRCRAFT || eng == EngineType.TOM6 || vt == VehicleType.AIRPLANE) {
                cat = "PLANE";
                role = classifyPlanePath(path, null).name();
            } else if (eng == EngineType.HELICOPTER || vt == VehicleType.HELICOPTER) {
                cat = "HELI";
                role = isTransportHeliPath(path) ? "TRANSPORT_HELI" : "ATTACK_HELI";
            } else if (vt == VehicleType.DEFENSE) {
                cat = "EMPL";
                if (isAirDefensePath(path) || vt == VehicleType.AA) role = "SPAA";
                else if (isArtilleryPath(path)) role = "ARTILLERY";
                else role = "EMPLACEMENT";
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

    public static String packNameForNamespace(@Nullable String namespace) {
        if (namespace == null || namespace.isEmpty()) return "Modded Vehicle";
        return switch (namespace.toLowerCase(Locale.ROOT)) {
            case "superbwarfare" -> "Superb Warfare";
            case "ultimaratio" -> "Ultima Ratio";
            case "fcp" -> "Frontline Combat Pack";
            case "dragonrise_reforge" -> "DragonRise: Reforge";
            default -> namespace;
        };
    }

    // Pure metadata builder for tooltips, WTHIT overlay, and Tablet catalog (JUnit-testable).
    public static VehicleRoleInfo roleMetadata(String roleKey, String entityId,
                                               boolean isRadarTruck, boolean isVlsSam,
                                               boolean isSupplyTruck, boolean isUcav,
                                               boolean isSsbn, int maxSeats) {
        String ns = entityId.contains(":") ? entityId.substring(0, entityId.indexOf(':')) : "";
        String pack = packNameForNamespace(ns);
        String path = (entityId.contains(":") ? entityId.substring(entityId.indexOf(':') + 1) : entityId)
                .toLowerCase(Locale.ROOT);
        List<String> tags = new ArrayList<>();

        if (isRadarTruck) {
            tags.add("Air Surveillance Radar");
            tags.add("Feeds Allied AA & Aircraft");
            if (maxSeats > 0) tags.add("Crew: " + maxSeats);
            return new VehicleRoleInfo("RADAR", "Air Defense Radar Truck", 0x22D3EE, List.copyOf(tags), pack);
        }
        if (isSsbn) {
            tags.add("SLBM Strategic Artillery");
            tags.add("Dive / Surface");
            if (maxSeats > 0) tags.add("Crew: " + maxSeats);
            return new VehicleRoleInfo("SSBN", "Ballistic Missile Submarine", 0x818CF8, List.copyOf(tags), pack);
        }
        if (isUcav) {
            tags.add("Unmanned UCAV");
            tags.add("Remote Strike / ISR");
            return new VehicleRoleInfo("UCAV", "Unmanned Combat Drone (UCAV)", 0xC084FC, List.copyOf(tags), pack);
        }
        if (isSupplyTruck) {
            tags.add("Ammo & Fuel Resupply");
            tags.add("Logistics Shuttle");
            if (maxSeats > 0) tags.add("Crew: " + maxSeats);
            return new VehicleRoleInfo("LOGI", "Logistics / Supply Truck", 0xA3E635, List.copyOf(tags), pack);
        }

        String r = roleKey != null ? roleKey.toUpperCase(Locale.ROOT) : "CAR";
        return switch (r) {
            case "TANK" -> {
                tags.add("Heavy Armor");
                tags.add("Direct Fire Cannon");
                if (maxSeats > 0) tags.add("Crew: " + maxSeats);
                yield new VehicleRoleInfo("TANK", "Main Battle Tank (MBT)", 0xF59E0B, List.copyOf(tags), pack);
            }
            case "IFV_APC" -> {
                tags.add("Armored Transport");
                tags.add("Infantry Fire Support");
                if (maxSeats > 0) tags.add("Seats: " + maxSeats);
                yield new VehicleRoleInfo("IFV", "IFV / Armored Carrier", 0x38BDF8, List.copyOf(tags), pack);
            }
            case "SPAA" -> {
                tags.add("Anti-Air Defense");
                if (isVlsSam) tags.add("Long-Range VLS SAM");
                if (path.contains("radar") || path.contains("ad") || path.contains("pantsir")
                        || path.contains("gepard") || path.contains("flarak") || path.contains("tor")
                        || path.contains("tunguska") || path.contains("mamba")) {
                    tags.add("Air Radar Capable");
                }
                if (maxSeats > 0) tags.add("Crew: " + maxSeats);
                yield new VehicleRoleInfo("SPAA", "Anti-Air (SPAA / SAM)", 0x34D399, List.copyOf(tags), pack);
            }
            case "ARTILLERY" -> {
                tags.add(path.contains("grad") || path.contains("himars") || path.contains("m270")
                        || path.contains("mlrs") || path.contains("rocket") || path.contains("hades")
                        ? "MLRS / Rocket Artillery" : "High-Arc Howitzer");
                tags.add("Artillery Radio Compatible");
                if (maxSeats > 0) tags.add("Crew: " + maxSeats);
                yield new VehicleRoleInfo("ARTY", "Mobile Artillery (Indirect)", 0xFB923C, List.copyOf(tags), pack);
            }
            case "PLANE_FIGHTER" -> {
                tags.add("BVR Air-to-Air");
                tags.add("Cobra Evasion");
                tags.add("Needs Runway");
                yield new VehicleRoleInfo("FTR", "Fighter Jet (Air Superiority)", 0x60A5FA, List.copyOf(tags), pack);
            }
            case "PLANE_ATTACK" -> {
                tags.add("Close Air Support (CAS)");
                tags.add("Radio Strike Compatible");
                tags.add("Needs Runway");
                yield new VehicleRoleInfo("CAS", "Attack Aircraft (CAS / Strike)", 0xF87171, List.copyOf(tags), pack);
            }
            case "PLANE_GUNSHIP" -> {
                tags.add("Side-Firing Pylon Orbit");
                tags.add("Radio Strike Compatible");
                if (maxSeats > 0) tags.add("Crew: " + maxSeats);
                yield new VehicleRoleInfo("GUNSHIP", "Heavy Gunship Aircraft", 0xEF4444, List.copyOf(tags), pack);
            }
            case "PLANE_TRANSPORT" -> {
                tags.add("Paratrooper Drop");
                tags.add("Radio Airdrop");
                if (maxSeats > 0) tags.add("Seats: " + maxSeats);
                yield new VehicleRoleInfo("TRANS", "Transport Aircraft (Paradrop)", 0xA3E635, List.copyOf(tags), pack);
            }
            case "ATTACK_HELI" -> {
                tags.add("Hover Fire Support");
                tags.add("Anti-Armor / Escort");
                if (maxSeats > 0) tags.add("Crew: " + maxSeats);
                yield new VehicleRoleInfo("A-HELI", "Attack Helicopter", 0x38BDF8, List.copyOf(tags), pack);
            }
            case "TRANSPORT_HELI" -> {
                tags.add("Troop Airlift & Exfil");
                tags.add("Fast-Rope Insertion");
                if (maxSeats > 0) tags.add("Seats: " + maxSeats);
                yield new VehicleRoleInfo("T-HELI", "Transport Helicopter", 0x4ADE80, List.copyOf(tags), pack);
            }
            case "SHIP" -> {
                tags.add("Naval Vessel");
                tags.add("Needs Naval Pier");
                if (maxSeats > 0) tags.add("Crew: " + maxSeats);
                yield new VehicleRoleInfo("SHIP", "Naval Warship / Patrol Boat", 0x38BDF8, List.copyOf(tags), pack);
            }
            case "MORTAR" -> {
                tags.add("Indirect High-Arc Fire");
                tags.add("Artillery Radio Compatible");
                yield new VehicleRoleInfo("MORTAR", "Mortar / Rocket Emplacement", 0xFBBF24, List.copyOf(tags), pack);
            }
            case "EMPLACEMENT" -> {
                tags.add("Static Defense / ATGM");
                tags.add("Man with Infantry");
                yield new VehicleRoleInfo("EMPL", "Static Turret / Emplacement", 0xCBD5E1, List.copyOf(tags), pack);
            }
            case "DRONE" -> {
                tags.add("Remote Recon / Strike");
                yield new VehicleRoleInfo("DRONE", "Tactical Drone", 0xC084FC, List.copyOf(tags), pack);
            }
            case "UTILITY" -> {
                tags.add("Support Structure");
                yield new VehicleRoleInfo("UTIL", "Support / Utility Asset", 0x94A3B8, List.copyOf(tags), pack);
            }
            default -> {
                tags.add("Light Mobility");
                if (maxSeats > 0) tags.add("Seats: " + maxSeats);
                yield new VehicleRoleInfo("CAR", "Light Utility / Transport", 0x94A3B8, List.copyOf(tags), pack);
            }
        };
    }

    public static VehicleRoleInfo describeVehicleEntity(VehicleEntity v) {
        ResourceLocation key = ForgeRegistries.ENTITY_TYPES.getKey(v.getType());
        String id = key != null ? key.toString() : "";
        String roleKey;
        if (isMortar(v) || isType63(v)) {
            roleKey = "MORTAR";
        } else if (v instanceof com.atsuishio.superbwarfare.entity.vehicle.DroneEntity) {
            roleKey = "DRONE";
        } else if (DragonRiseCompat.isUtilityBuilding(v)) {
            roleKey = "UTILITY";
        } else {
            roleKey = roleOf(v).name();
        }
        boolean isRadar = UltimaRatioCompat.isRadarVehicle(v);
        boolean isVls = UltimaRatioCompat.isVlsSam(v);
        boolean isSupply = DragonRiseCompat.isSupplyTruck(v);
        boolean isUcav = com.poseidon.sem_classsystem.compat.sbw.air.UcavSupport.isUnmannedPlane(v);
        boolean isSsbn = UltimaRatioCompat.isTriomphant(v);
        return roleMetadata(roleKey, id, isRadar, isVls, isSupply, isUcav, isSsbn, Math.max(0, v.getMaxPassengers()));
    }

    @Nullable
    public static VehicleRoleInfo describeEntityType(@Nullable EntityType<?> type) {
        if (type == null) return null;
        return ROLE_INFO_CACHE.computeIfAbsent(type, t -> {
            ResourceLocation key = ForgeRegistries.ENTITY_TYPES.getKey(t);
            if (key == null) return null;
            String id = key.toString();
            String path = key.getPath().toLowerCase(Locale.ROOT);
            boolean isVehClass = false;
            try {
                isVehClass = VehicleEntity.class.isAssignableFrom(t.getBaseClass());
            } catch (Throwable ignored) {
            }
            DefaultVehicleData data = null;
            try {
                data = VehicleData.getDefault(t);
            } catch (Throwable ignored) {
            }
            boolean hasData = data != null && data.getId() != null && !data.getId().isEmpty()
                    && (data.getMaxHealth() > 0.0F || isVehClass || path.contains("mortar") || path.contains("type_63"));
            if (!isVehClass && !hasData) return null;

            int maxSeats = 0;
            try {
                if (data != null && data.seats() != null) {
                    maxSeats = data.seats().size();
                }
            } catch (Throwable ignored) {
            }

            Role worldOv = WORLD_ROLE_OVERRIDES.get(id);
            String roleKey;
            if (worldOv != null) {
                roleKey = worldOv.name();
            } else {
                EngineType eng = data != null && data.getEngineType() != null ? data.getEngineType() : EngineType.EMPTY;
                VehicleType vt = data != null && data.getType() != null ? data.getType() : VehicleType.EMPTY;
                boolean drivable = eng == EngineType.TRACK || eng == EngineType.WHEEL || eng == EngineType.WHEELCHAIR;
                if ("dragonrise_reforge:shield".equals(id)
                        || "dragonrise_reforge:ammo_supply_station".equals(id)
                        || "dragonrise_reforge:generator".equals(id)) {
                    roleKey = "UTILITY";
                } else if (!drivable && (path.contains("mortar") || path.contains("type_63") || path.contains("type63"))) {
                    roleKey = "MORTAR";
                } else if (eng == EngineType.AIRCRAFT || eng == EngineType.TOM6 || vt == VehicleType.AIRPLANE) {
                    roleKey = classifyPlanePath(path, null).name();
                } else if (eng == EngineType.HELICOPTER || vt == VehicleType.HELICOPTER) {
                    roleKey = isTransportHeliPath(path) ? "TRANSPORT_HELI" : "ATTACK_HELI";
                } else if (vt == VehicleType.DRONE) {
                    roleKey = "DRONE";
                } else if (vt == VehicleType.DEFENSE || eng == EngineType.FIXED || eng == EngineType.EMPTY) {
                    if (isAirDefensePath(path) || vt == VehicleType.AA) roleKey = "SPAA";
                    else if (isArtilleryPath(path) || vt == VehicleType.ARTILLERY) roleKey = "ARTILLERY";
                    else roleKey = "EMPLACEMENT";
                } else if (drivable) {
                    if (isAirDefensePath(path) || vt == VehicleType.AA) roleKey = "SPAA";
                    else if (isArtilleryPath(path) || path.contains("mortar") || vt == VehicleType.ARTILLERY) roleKey = "ARTILLERY";
                    else if (vt == VehicleType.APC) roleKey = "IFV_APC";
                    else if (vt == VehicleType.TANK || eng == EngineType.TRACK) roleKey = "TANK";
                    else roleKey = "CAR";
                } else if (eng == EngineType.SHIP || vt == VehicleType.BOAT) {
                    roleKey = "SHIP";
                } else {
                    roleKey = "CAR";
                }
            }

            boolean isRadar = path.contains("mamba_radar") || path.contains("samp_t_ng") || path.endsWith("_radar");
            boolean isVls = path.contains("mamba") && !isRadar;
            boolean isSupply = path.equals("mv3_supply") || path.equals("ural4320_supply");
            boolean isUcav = path.contains("reaper") || path.contains("mq9") || path.contains("mq_9") || path.contains("vsr700");
            boolean isSsbn = path.contains("triomphant");
            return roleMetadata(roleKey, id, isRadar, isVls, isSupply, isUcav, isSsbn, maxSeats);
        });
    }

    public static void clearRoleInfoCache() {
        ROLE_INFO_CACHE.clear();
    }
}
