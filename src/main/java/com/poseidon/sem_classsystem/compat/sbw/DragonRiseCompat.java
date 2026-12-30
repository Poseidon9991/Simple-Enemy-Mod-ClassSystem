package com.poseidon.sem_classsystem.compat.sbw;

import com.atsuishio.superbwarfare.data.gun.GunData;
import com.atsuishio.superbwarfare.data.vehicle.subdata.EngineType;
import com.atsuishio.superbwarfare.entity.vehicle.base.AutoAimableEntity;
import com.atsuishio.superbwarfare.entity.vehicle.base.VehicleEntity;
import net.minecraft.network.syncher.EntityDataAccessor;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityType;
import net.minecraftforge.fml.ModList;
import net.minecraftforge.registries.ForgeRegistries;

import javax.annotation.Nullable;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

// Zero-compile-dep reflective soft-compat for DragonRise:Reforge 1.5.1+ (dragonrise_reforge).
// Compiles and runs identically whether or not DragonRise:Reforge is installed.
public final class DragonRiseCompat {

    public static final String MODID = "dragonrise_reforge";
    private static final Map<EntityType<?>, Boolean> DR_TYPES = new ConcurrentHashMap<>();

    private static Boolean present;
    private static volatile boolean resolved = false;

    @Nullable private static Class<?> clsAirship;
    @Nullable private static Class<?> clsVariableEngine;
    @Nullable private static Class<?> clsShield;
    @Nullable private static Class<?> clsAmmoSupply;
    @Nullable private static Class<?> clsGenerator;
    @Nullable private static Class<?> clsM270;
    @Nullable private static Class<?> clsHj8;
    @Nullable private static Class<?> cls9m133;
    @Nullable private static Class<?> clsM3a3;
    @Nullable private static Class<?> clsZbl08;

    @Nullable private static Method mVarGetEngine;
    @Nullable private static Method mVarToggleMode;
    @Nullable private static EntityDataAccessor<Boolean> fHj8Loaded;
    @Nullable private static EntityDataAccessor<Integer> fHj8ReloadCd;
    @Nullable private static EntityDataAccessor<Boolean> f9m133Loaded;
    @Nullable private static EntityDataAccessor<Integer> f9m133ReloadCd;

    private DragonRiseCompat() {}

    public static boolean isLoaded() {
        Boolean p = present;
        if (p == null) {
            p = ModList.get() != null && ModList.get().isLoaded(MODID);
            present = p;
        }
        return p;
    }

    public static boolean isDragonRise(@Nullable Entity hull) {
        if (hull == null || !isLoaded()) return false;
        return DR_TYPES.computeIfAbsent(hull.getType(), t -> {
            ResourceLocation key = ForgeRegistries.ENTITY_TYPES.getKey(t);
            return key != null && MODID.equals(key.getNamespace());
        });
    }

    @SuppressWarnings("unchecked")
    private static void resolve() {
        if (resolved) return;
        synchronized (DragonRiseCompat.class) {
            if (resolved) return;
            clsAirship = loadClass("com.redabysslucia.dragonrise_reforge.entities.utils.AirshipVehicle");
            clsVariableEngine = loadClass("com.redabysslucia.dragonrise_reforge.entities.utils.VariableEngineVehicle");
            clsShield = loadClass("com.redabysslucia.dragonrise_reforge.entities.SHIELDEntity");
            clsAmmoSupply = loadClass("com.redabysslucia.dragonrise_reforge.entities.AmmoSupplyStationEntity");
            clsGenerator = loadClass("com.redabysslucia.dragonrise_reforge.entities.GeneratorEntity");
            clsM270 = loadClass("com.redabysslucia.dragonrise_reforge.entities.M270Entity");
            clsHj8 = loadClass("com.redabysslucia.dragonrise_reforge.entities.atmg.HJ8Entity");
            cls9m133 = loadClass("com.redabysslucia.dragonrise_reforge.entities.atmg.R9M133Entity");
            clsM3a3 = loadClass("com.redabysslucia.dragonrise_reforge.entities.M3A3Entity");
            clsZbl08 = loadClass("com.redabysslucia.dragonrise_reforge.entities.ZBL08Entity");

            if (clsVariableEngine != null) {
                try { mVarGetEngine = clsVariableEngine.getMethod("getCurrentEngineType"); } catch (Throwable ignored) {}
                try { mVarToggleMode = clsVariableEngine.getMethod("toggleChangeMode"); } catch (Throwable ignored) {}
            }
            if (clsHj8 != null) {
                fHj8Loaded = (EntityDataAccessor<Boolean>) readStaticField(clsHj8, "LOADED");
                fHj8ReloadCd = (EntityDataAccessor<Integer>) readStaticField(clsHj8, "RELOAD_COOLDOWN");
            }
            if (cls9m133 != null) {
                f9m133Loaded = (EntityDataAccessor<Boolean>) readStaticField(cls9m133, "LOADED");
                f9m133ReloadCd = (EntityDataAccessor<Integer>) readStaticField(cls9m133, "RELOAD_COOLDOWN");
            }
            resolved = true;
        }
    }

    @Nullable
    private static Class<?> loadClass(String name) {
        try {
            return Class.forName(name);
        } catch (Throwable ignored) {
            return null;
        }
    }

    @Nullable
    private static Object readStaticField(Class<?> cls, String name) {
        try {
            Field f = cls.getField(name);
            return f.get(null);
        } catch (Throwable ignored) {
            return null;
        }
    }

    public static boolean isShield(@Nullable Entity entity) {
        if (!isDragonRise(entity)) return false;
        resolve();
        return clsShield != null && clsShield.isInstance(entity);
    }

    public static boolean isUtilityBuilding(@Nullable Entity entity) {
        if (!isDragonRise(entity)) return false;
        resolve();
        if ((clsShield != null && clsShield.isInstance(entity))
                || (clsAmmoSupply != null && clsAmmoSupply.isInstance(entity))
                || (clsGenerator != null && clsGenerator.isInstance(entity))) {
            return true;
        }
        ResourceLocation key = ForgeRegistries.ENTITY_TYPES.getKey(entity.getType());
        return key != null && "t90mhigh".equals(key.getPath().toLowerCase(Locale.ROOT));
    }

    public static boolean isSupplyTruck(@Nullable Entity entity) {
        if (!isDragonRise(entity)) return false;
        ResourceLocation key = ForgeRegistries.ENTITY_TYPES.getKey(entity.getType());
        if (key == null) return false;
        String path = key.getPath().toLowerCase(Locale.ROOT);
        return path.equals("mv3_supply") || path.equals("ural4320_supply");
    }

    public static boolean isAirship(@Nullable Entity entity) {
        if (!isDragonRise(entity)) return false;
        resolve();
        return clsAirship != null && clsAirship.isInstance(entity);
    }

    public static boolean isAutoAimableTurret(@Nullable Entity entity) {
        return isDragonRise(entity) && entity instanceof AutoAimableEntity;
    }

    public static boolean isVariableEnginePlane(@Nullable Entity entity) {
        if (!isDragonRise(entity)) return false;
        resolve();
        return clsVariableEngine != null && clsVariableEngine.isInstance(entity);
    }

    // Switches DragonRise VTOL aircraft (AV-8B, J-20 VTOL, TJGC, IK-Fightcat, IK-Locust)
    // into EngineType.AIRCRAFT so PlaneFlightController owns flight smoothly instead of staying in HELICOPTER mode.
    public static void ensureAircraftMode(@Nullable VehicleEntity plane) {
        if (!isVariableEnginePlane(plane) || mVarGetEngine == null || mVarToggleMode == null) return;
        try {
            Object cur = mVarGetEngine.invoke(plane);
            if (cur == EngineType.HELICOPTER) {
                mVarToggleMode.invoke(plane);
            }
        } catch (Throwable ignored) {
        }
    }

    public static boolean isM270(@Nullable Entity entity) {
        if (!isDragonRise(entity)) return false;
        resolve();
        return clsM270 != null && clsM270.isInstance(entity);
    }

    // Mirrors DragonRise M270Entity.isAngleRestricted(): cab blocks firing when |yaw| <= 50 and elevation < 30.
    public static boolean isM270AngleRestricted(@Nullable VehicleEntity vehicle) {
        if (!isM270(vehicle)) return false;
        return Mth.abs(vehicle.getTurretYRot()) <= 50.0F && -vehicle.getTurretXRot() < 30.0F;
    }

    public static boolean isStopToShootAtgmIfv(@Nullable Entity entity) {
        if (!isDragonRise(entity)) return false;
        resolve();
        return (clsM3a3 != null && clsM3a3.isInstance(entity))
                || (clsZbl08 != null && clsZbl08.isInstance(entity));
    }

    public static boolean isAtgmTripod(@Nullable Entity entity) {
        if (!isDragonRise(entity)) return false;
        resolve();
        return (clsHj8 != null && clsHj8.isInstance(entity))
                || (cls9m133 != null && cls9m133.isInstance(entity));
    }

    // Keeps DragonRise HJ-8 / 9M133 Kornet ATGM tripod LOADED flag in sync for AI operators
    // (player right-click interact() normally sets it; AI units fire directly via vehicleShoot()).
    public static void syncAtgmTripodLoaded(@Nullable VehicleEntity vehicle) {
        if (!isAtgmTripod(vehicle)) return;
        EntityDataAccessor<Boolean> accLoaded = (clsHj8 != null && clsHj8.isInstance(vehicle)) ? fHj8Loaded : f9m133Loaded;
        EntityDataAccessor<Integer> accCd = (clsHj8 != null && clsHj8.isInstance(vehicle)) ? fHj8ReloadCd : f9m133ReloadCd;
        if (accLoaded == null) return;
        try {
            boolean loaded = Boolean.TRUE.equals(vehicle.getEntityData().get(accLoaded));
            if (loaded) return;
            int cd = accCd != null ? vehicle.getEntityData().get(accCd) : 0;
            if (cd > 0) return;
            GunData gun = vehicle.getGunData(0);
            if (gun != null && (gun.ammo.get() > 0 || gun.virtualAmmo.get() > 0
                    || gun.hasInfiniteBackupAmmo(vehicle) || gun.countBackupAmmo(vehicle) > 0)) {
                vehicle.getEntityData().set(accLoaded, true);
            }
        } catch (Throwable ignored) {
        }
    }
}
