package com.poseidon.sem_classsystem.compat.sbw;

import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.SimpleContainer;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityType;
import net.minecraftforge.fml.ModList;
import net.minecraftforge.registries.ForgeRegistries;

import javax.annotation.Nullable;
import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

// Reflective soft-compat for Frontline Combat Pack 2.0+ (fcp).
// Zero compile-time frontline.* imports: works seamlessly whether FCP is installed or not.
public final class FcpCompat {

    public static final String MODID = "fcp";
    private static final Map<EntityType<?>, Boolean> FCP_TYPES = new ConcurrentHashMap<>();

    private static Boolean present;
    private static volatile boolean handlesResolved = false;

    private static Class<?> vehicleInventoryClass;
    private static Class<?> engineControlledClass;
    private static int engineRunningState = 2;

    @Nullable private static MethodHandle mhBlocksInput;
    @Nullable private static MethodHandle mhHoldStart;
    @Nullable private static MethodHandle mhAppliesTo;
    @Nullable private static MethodHandle mhSetEngineState;
    @Nullable private static MethodHandle mhHasVehicleInv;
    @Nullable private static MethodHandle mhGetVehicleInv;
    @Nullable private static MethodHandle mhFillCombatLoad;

    private FcpCompat() {}

    public static boolean isLoaded() {
        Boolean p = present;
        if (p == null) {
            p = ModList.get() != null && ModList.get().isLoaded(MODID);
            present = p;
        }
        return p;
    }

    public static boolean isFcp(@Nullable Entity hull) {
        if (hull == null || !isLoaded()) return false;
        return FCP_TYPES.computeIfAbsent(hull.getType(), t -> {
            ResourceLocation key = ForgeRegistries.ENTITY_TYPES.getKey(t);
            return key != null && MODID.equals(key.getNamespace());
        });
    }

    public static boolean engineBlocked(@Nullable Entity hull) {
        if (!isFcp(hull)) return false;
        resolve();
        if (mhBlocksInput == null) return false;
        try {
            return (boolean) mhBlocksInput.invoke(hull);
        } catch (Throwable ignored) {
            return false;
        }
    }

    public static void holdEngineStart(@Nullable Entity hull) {
        if (!isFcp(hull)) return;
        resolve();
        if (mhHoldStart == null) return;
        try {
            mhHoldStart.invoke(hull);
        } catch (Throwable ignored) {
        }
    }

    public static void startEngineNow(@Nullable Entity hull) {
        if (!isFcp(hull)) return;
        resolve();
        if (engineControlledClass == null || !engineControlledClass.isInstance(hull)
                || mhSetEngineState == null || mhAppliesTo == null) {
            return;
        }
        try {
            if ((boolean) mhAppliesTo.invoke(hull)) {
                mhSetEngineState.invoke(hull, engineRunningState);
            }
        } catch (Throwable ignored) {
        }
    }

    public static boolean hasHold(@Nullable Entity hull) {
        if (!isFcp(hull)) return false;
        resolve();
        if (vehicleInventoryClass == null || !vehicleInventoryClass.isInstance(hull) || mhHasVehicleInv == null) {
            return false;
        }
        try {
            return (boolean) mhHasVehicleInv.invoke(hull);
        } catch (Throwable ignored) {
            return false;
        }
    }

    @Nullable
    public static SimpleContainer getHold(@Nullable Entity hull) {
        if (!isFcp(hull)) return null;
        resolve();
        if (vehicleInventoryClass == null || !vehicleInventoryClass.isInstance(hull)
                || mhHasVehicleInv == null || mhGetVehicleInv == null) {
            return null;
        }
        try {
            return (boolean) mhHasVehicleInv.invoke(hull)
                    ? (SimpleContainer) mhGetVehicleInv.invoke(hull)
                    : null;
        } catch (Throwable ignored) {
            return null;
        }
    }

    public static void fillCombatLoad(@Nullable Entity hull) {
        if (!isFcp(hull)) return;
        resolve();
        if (mhFillCombatLoad == null) return;
        try {
            mhFillCombatLoad.invoke(hull);
        } catch (Throwable ignored) {
        }
    }

    private static void resolve() {
        if (handlesResolved) return;
        synchronized (FcpCompat.class) {
            if (handlesResolved) return;
            MethodHandles.Lookup lookup = MethodHandles.publicLookup();
            Class<?> sbwVeh = null;
            try {
                sbwVeh = Class.forName("com.atsuishio.superbwarfare.entity.vehicle.base.VehicleEntity");
            } catch (Throwable ignored) {
            }
            if (sbwVeh != null) {
                try {
                    Class<?> engCtrl = Class.forName("frontline.combat.fcp.entity.vehicle.engine.EngineControl");
                    try { engineRunningState = engCtrl.getField("RUNNING").getInt(null); } catch (Throwable ignored) { engineRunningState = 2; }
                    try { mhBlocksInput = lookup.findStatic(engCtrl, "blocksInput", MethodType.methodType(boolean.class, sbwVeh)); } catch (Throwable ignored) {}
                    try { mhHoldStart = lookup.findStatic(engCtrl, "holdStart", MethodType.methodType(void.class, sbwVeh)); } catch (Throwable ignored) {}
                    try { mhAppliesTo = lookup.findStatic(engCtrl, "appliesTo", MethodType.methodType(boolean.class, sbwVeh)); } catch (Throwable ignored) {}
                } catch (Throwable ignored) {
                }
                try {
                    engineControlledClass = Class.forName("frontline.combat.fcp.entity.vehicle.engine.EngineControlled");
                    mhSetEngineState = lookup.findVirtual(engineControlledClass, "fcp$setEngineState",
                            MethodType.methodType(void.class, int.class));
                } catch (Throwable ignored) {
                }
                try {
                    vehicleInventoryClass = Class.forName("frontline.combat.fcp.entity.vehicle.VehicleInventory");
                    mhHasVehicleInv = lookup.findVirtual(vehicleInventoryClass, "hasVehicleInventory",
                            MethodType.methodType(boolean.class));
                    mhGetVehicleInv = lookup.findVirtual(vehicleInventoryClass, "getVehicleInventory",
                            MethodType.methodType(SimpleContainer.class));
                } catch (Throwable ignored) {
                }
                try {
                    Class<?> rearm = Class.forName("frontline.combat.fcp.balance.VehicleRearm");
                    mhFillCombatLoad = lookup.findStatic(rearm, "fillCombatLoad",
                            MethodType.methodType(void.class, sbwVeh));
                } catch (Throwable ignored) {
                }
            }
            handlesResolved = true;
        }
    }
}
