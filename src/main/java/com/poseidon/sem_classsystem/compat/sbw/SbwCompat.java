package com.poseidon.sem_classsystem.compat.sbw;

import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.Mob;
import net.minecraftforge.fml.ModList;

import javax.annotation.Nullable;
import java.lang.reflect.Method;

// Safe soft-dependency gate for Superb Warfare. Never imports SBW types so
// common/UI/network classes can call isLoaded() or dispatch orders without
// classloading SBW when the mod is absent.
public final class SbwCompat {

    public static final String MODID = "superbwarfare";
    private static Boolean loaded;
    private static volatile boolean hooksResolved = false;
    private static Method mRegisterGoals;
    private static Method mHandleOrder;
    private static Method mStatusBadge;
    private static Method mIsVehicle;
    private static Method mIsArtilleryVehicle;
    private static Method mShouldHideSeatedPassenger;
    private static Method mSpawnRaidSupport;
    private static Method mCollectVehicleMarkers;
    private static Method mServiceDepot;
    private static Method mCollectArtillery;
    private static Method mRadioFire;
    private static Method mRadioCancel;
    private static Method mCollectOwnedDrones;
    private static Method mIsInHelicopter;
    private static Method mTeleportMounted;
    private static Method mApplyRoleOverrides;
    private static Method mClearPoolBags;
    private static Method mCollectCatalog;
    private static Method mTickArtillerySupport;
    private static Method mOnUnitDeath;

    private SbwCompat() {}

    public static boolean isLoaded() {
        Boolean b = loaded;
        if (b == null) {
            b = ModList.get() != null && ModList.get().isLoaded(MODID);
            loaded = b;
        }
        return b;
    }

    public static void registerGoals(Mob mob) {
        if (!isLoaded()) return;
        resolveHooks();
        if (mRegisterGoals != null) {
            try {
                mRegisterGoals.invoke(null, mob);
            } catch (Throwable ignored) {
            }
        }
    }

    public static boolean isVehicle(@Nullable Entity entity) {
        if (!isLoaded() || entity == null) return false;
        resolveHooks();
        if (mIsVehicle != null) {
            try {
                return Boolean.TRUE.equals(mIsVehicle.invoke(null, entity));
            } catch (Throwable ignored) {
            }
        }
        return false;
    }

    public static boolean isArtilleryVehicle(@Nullable Entity entity) {
        if (!isLoaded() || entity == null) return false;
        resolveHooks();
        if (mIsArtilleryVehicle != null) {
            try {
                return Boolean.TRUE.equals(mIsArtilleryVehicle.invoke(null, entity));
            } catch (Throwable ignored) {
            }
        }
        return false;
    }

    public static boolean shouldHideSeatedPassenger(@Nullable Entity entity) {
        if (!isLoaded() || entity == null) return false;
        resolveHooks();
        if (mShouldHideSeatedPassenger != null) {
            try {
                return Boolean.TRUE.equals(mShouldHideSeatedPassenger.invoke(null, entity));
            } catch (Throwable ignored) {
            }
        }
        return false;
    }

    @Nullable
    public static String getUnitSbwBadge(Mob mob) {
        if (!isLoaded()) return null;
        resolveHooks();
        if (mStatusBadge != null) {
            try {
                return (String) mStatusBadge.invoke(null, mob);
            } catch (Throwable ignored) {
            }
        }
        return null;
    }

    public static void handleOrder(ServerPlayer sender, int actionOrdinal, int[] unitIds,
                                   @Nullable BlockPos targetPos, int targetEntityId) {
        if (!isLoaded()) return;
        resolveHooks();
        if (mHandleOrder != null) {
            try {
                mHandleOrder.invoke(null, sender, actionOrdinal, unitIds, targetPos, targetEntityId);
            } catch (Throwable ignored) {
            }
        }
    }

    public static void trySpawnHostileRaidSupport(ServerLevel level, Mob unit, BlockPos spawnPos, boolean isCommander) {
        if (!isLoaded()) return;
        resolveHooks();
        if (mSpawnRaidSupport != null) {
            try {
                mSpawnRaidSupport.invoke(null, level, unit, spawnPos, isCommander);
            } catch (Throwable ignored) {
            }
        }
    }

    @SuppressWarnings("unchecked")
    public static java.util.List<com.poseidon.sem_classsystem.map.VehicleMarker> collectVehicleMarkers(
            ServerLevel level, ServerPlayer viewer,
            java.util.List<BlockPos> radars,
            java.util.List<net.minecraft.world.phys.Vec3> reconDrones) {
        if (!isLoaded()) return java.util.List.of();
        resolveHooks();
        if (mCollectVehicleMarkers != null) {
            try {
                Object res = mCollectVehicleMarkers.invoke(null, level, viewer, radars, reconDrones);
                if (res instanceof java.util.List<?> list) {
                    return (java.util.List<com.poseidon.sem_classsystem.map.VehicleMarker>) list;
                }
            } catch (Throwable ignored) {
            }
        }
        return java.util.List.of();
    }

    public static void serviceDepotVehicle(ServerLevel level, BlockPos pos,
                                           com.poseidon.sem_classsystem.block.VehicleDepotBlockEntity depot,
                                           Entity vehicle) {
        if (!isLoaded()) return;
        resolveHooks();
        if (mServiceDepot != null) {
            try {
                mServiceDepot.invoke(null, level, pos, depot, vehicle);
            } catch (Throwable ignored) {
            }
        }
    }

    @SuppressWarnings("unchecked")
    public static java.util.List<com.poseidon.sem_classsystem.network.PacketOpenArtilleryRadio.BatteryEntry> collectArtilleryBatteries(ServerPlayer player) {
        if (!isLoaded()) return java.util.List.of();
        resolveHooks();
        if (mCollectArtillery != null) {
            try {
                Object res = mCollectArtillery.invoke(null, player);
                if (res instanceof java.util.List<?> list) {
                    return (java.util.List<com.poseidon.sem_classsystem.network.PacketOpenArtilleryRadio.BatteryEntry>) list;
                }
            } catch (Throwable ignored) {
            }
        }
        return java.util.List.of();
    }

    public static boolean orderArtilleryRadioFire(ServerPlayer player, int selectedUnitId,
                                                  @Nullable java.util.UUID selectedUuid, BlockPos targetPos,
                                                  int salvoCount) {
        return orderArtilleryRadioFire(player, selectedUnitId, selectedUuid, targetPos, salvoCount, 0, 0, 0, false);
    }

    public static boolean orderArtilleryRadioFire(ServerPlayer player, int selectedUnitId,
                                                  @Nullable java.util.UUID selectedUuid, BlockPos targetPos,
                                                  int salvoCount, int shellMode, int arcMode,
                                                  int patternMode, boolean autoY) {
        if (!isLoaded()) return false;
        resolveHooks();
        if (mRadioFire != null) {
            try {
                return Boolean.TRUE.equals(mRadioFire.invoke(null, player, selectedUnitId, selectedUuid,
                        targetPos, salvoCount, shellMode, arcMode, patternMode, autoY));
            } catch (Throwable ignored) {
            }
        }
        return false;
    }

    public static void cancelArtilleryRadioFire(ServerPlayer player, int selectedUnitId,
                                                @Nullable java.util.UUID selectedUuid) {
        if (!isLoaded()) return;
        resolveHooks();
        if (mRadioCancel != null) {
            try {
                mRadioCancel.invoke(null, player, selectedUnitId, selectedUuid);
            } catch (Throwable ignored) {
            }
        }
    }

    @SuppressWarnings("unchecked")
    public static java.util.List<net.minecraft.world.phys.Vec3> collectOwnedDronePositions(
            ServerLevel level, java.util.UUID ownerUuid) {
        if (!isLoaded()) return java.util.List.of();
        resolveHooks();
        if (mCollectOwnedDrones != null) {
            try {
                Object res = mCollectOwnedDrones.invoke(null, level, ownerUuid);
                if (res instanceof java.util.List<?> list) {
                    return (java.util.List<net.minecraft.world.phys.Vec3>) list;
                }
            } catch (Throwable ignored) {
            }
        }
        return java.util.List.of();
    }

    public static boolean tryTeleportMountedCrew(ServerLevel level, Mob unit, double x, double y, double z,
                                                 java.util.Set<Integer> movedVehicles) {
        if (!isLoaded()) return false;
        resolveHooks();
        if (mTeleportMounted != null) {
            try {
                return Boolean.TRUE.equals(mTeleportMounted.invoke(null, level, unit, x, y, z, movedVehicles));
            } catch (Throwable ignored) {
            }
        }
        return false;
    }

    public static void applyWorldRoleOverrides(java.util.Map<String, String> overrides) {
        if (!isLoaded()) return;
        resolveHooks();
        if (mApplyRoleOverrides != null) {
            try {
                mApplyRoleOverrides.invoke(null, overrides);
            } catch (Throwable ignored) {
            }
        }
    }

    public static void clearPoolBags() {
        if (!isLoaded()) return;
        resolveHooks();
        if (mClearPoolBags != null) {
            try {
                mClearPoolBags.invoke(null);
            } catch (Throwable ignored) {
            }
        }
    }

    @SuppressWarnings("unchecked")
    public static java.util.List<com.poseidon.sem_classsystem.map.VehicleCatalogEntry> collectVehicleCatalog() {
        if (!isLoaded()) return java.util.List.of();
        resolveHooks();
        if (mCollectCatalog != null) {
            try {
                Object res = mCollectCatalog.invoke(null);
                if (res instanceof java.util.List<?> list) {
                    return (java.util.List<com.poseidon.sem_classsystem.map.VehicleCatalogEntry>) list;
                }
            } catch (Throwable ignored) {
            }
        }
        return java.util.List.of();
    }

    public static void syncVehiclePoolsTo(ServerPlayer player) {
        if (!isLoaded() || !(player.level() instanceof ServerLevel level)) return;
        com.poseidon.sem_classsystem.world.WorldVehiclePools pools =
                com.poseidon.sem_classsystem.world.WorldVehiclePools.get(level);
        boolean canEdit = player.hasPermissions(2)
                || (level.getServer() != null && !level.getServer().isDedicatedServer());
        com.poseidon.sem_classsystem.network.SemcsNetwork.CHANNEL.send(
                net.minecraftforge.network.PacketDistributor.PLAYER.with(() -> player),
                new com.poseidon.sem_classsystem.network.PacketSyncVehiclePools(
                        canEdit, pools.allSpawnPools(), pools.allRoleLists(), collectVehicleCatalog()));
    }

    public static boolean isInHelicopter(@Nullable Entity entity) {
        if (!isLoaded() || entity == null) return false;
        resolveHooks();
        if (mIsInHelicopter != null) {
            try {
                return Boolean.TRUE.equals(mIsInHelicopter.invoke(null, entity));
            } catch (Throwable ignored) {
            }
        }
        return false;
    }

    public static void tickArtillerySupport(ServerLevel level) {
        if (!isLoaded()) return;
        resolveHooks();
        if (mTickArtillerySupport != null) {
            try {
                mTickArtillerySupport.invoke(null, level);
            } catch (Throwable ignored) {
            }
        }
    }

    public static void onUnitDeath(@Nullable Mob mob) {
        if (!isLoaded() || mob == null) return;
        resolveHooks();
        if (mOnUnitDeath != null) {
            try {
                mOnUnitDeath.invoke(null, mob);
            } catch (Throwable ignored) {
            }
        }
    }

    private static void resolveHooks() {
        if (hooksResolved) return;
        synchronized (SbwCompat.class) {
            if (hooksResolved) return;
            try {
                Class<?> cls = Class.forName("com.poseidon.sem_classsystem.compat.sbw.SbwAiHooks");
                mRegisterGoals = cls.getMethod("registerGoals", Mob.class);
                mHandleOrder = cls.getMethod("handleOrder", ServerPlayer.class, int.class,
                        int[].class, BlockPos.class, int.class);
                mStatusBadge = cls.getMethod("getUnitSbwBadge", Mob.class);
                mIsVehicle = cls.getMethod("isVehicle", Entity.class);
                mIsArtilleryVehicle = cls.getMethod("isArtilleryVehicle", Entity.class);
                mShouldHideSeatedPassenger = cls.getMethod("shouldHideSeatedPassenger", Entity.class);
                mSpawnRaidSupport = cls.getMethod("trySpawnHostileRaidSupport",
                        ServerLevel.class, Mob.class, BlockPos.class, boolean.class);
                mCollectVehicleMarkers = cls.getMethod("collectVehicleMarkers",
                        ServerLevel.class, ServerPlayer.class, java.util.List.class, java.util.List.class);
                mServiceDepot = cls.getMethod("serviceDepotVehicle",
                        ServerLevel.class, BlockPos.class,
                        com.poseidon.sem_classsystem.block.VehicleDepotBlockEntity.class, Entity.class);
                mCollectArtillery = cls.getMethod("collectArtilleryBatteries", ServerPlayer.class);
                mRadioFire = cls.getMethod("orderArtilleryRadioFire",
                        ServerPlayer.class, int.class, java.util.UUID.class, BlockPos.class,
                        int.class, int.class, int.class, int.class, boolean.class);
                mRadioCancel = cls.getMethod("cancelArtilleryRadioFire",
                        ServerPlayer.class, int.class, java.util.UUID.class);
                mCollectOwnedDrones = cls.getMethod("collectOwnedDronePositions",
                        ServerLevel.class, java.util.UUID.class);
                mIsInHelicopter = cls.getMethod("isInHelicopter", Entity.class);
                mTeleportMounted = cls.getMethod("tryTeleportMountedCrew",
                        ServerLevel.class, Mob.class, double.class, double.class, double.class, java.util.Set.class);
                mApplyRoleOverrides = cls.getMethod("applyWorldRoleOverrides", java.util.Map.class);
                mClearPoolBags = cls.getMethod("clearPoolBags");
                mCollectCatalog = cls.getMethod("collectVehicleCatalog");
                mTickArtillerySupport = cls.getMethod("tickArtillerySupport", ServerLevel.class);
                mOnUnitDeath = cls.getMethod("onUnitDeath", Mob.class);
            } catch (Throwable ignored) {
            }
            hooksResolved = true;
        }
    }
}
