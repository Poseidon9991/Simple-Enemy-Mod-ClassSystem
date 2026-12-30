package com.poseidon.sem_classsystem.compat.sbw;

import com.atsuishio.superbwarfare.entity.vehicle.DroneEntity;
import com.atsuishio.superbwarfare.entity.vehicle.MortarEntity;
import com.atsuishio.superbwarfare.entity.vehicle.Type63Entity;
import com.atsuishio.superbwarfare.entity.vehicle.base.VehicleEntity;
import com.poseidon.sem_classsystem.compat.sbw.air.DriveAirplaneGoal;
import com.poseidon.sem_classsystem.compat.sbw.air.DriveHelicopterGoal;
import com.poseidon.sem_classsystem.compat.sbw.air.HeliFlightController;
import com.poseidon.sem_classsystem.compat.sbw.air.PlaneFlightController;
import com.poseidon.sem_classsystem.compat.sbw.air.UcavSupport;
import com.poseidon.sem_classsystem.compat.sbw.ground.BoardVehicleGoal;
import com.poseidon.sem_classsystem.compat.sbw.ground.GroundVehicleNavigator;
import com.poseidon.sem_classsystem.compat.sbw.naval.NavalNodeEvaluator;
import com.poseidon.sem_classsystem.compat.sbw.naval.ShipMotionController;
import com.poseidon.sem_classsystem.config.ClassSystemConfig;
import com.poseidon.sem_classsystem.world.WorldVehiclePools;
import net.minecraft.core.BlockPos;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.util.RandomSource;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.phys.Vec3;
import net.minecraftforge.registries.ForgeRegistries;
import net.nekoyuni.SimpleEnemyMod.entity.unit.RUunitEntity;
import net.nekoyuni.SimpleEnemyMod.entity.unit.USunitEntity;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

// Handles shuffle-bag vehicle pool selection for hostile raid spawns (planes, helis, ships,
// ground vehicles, mortars, drones) and safe teleportation of mounted crews.
final class SbwRaidSupportSpawner {

    private static final class PoolBag {
        List<String> snapshot = List.of();
        final List<String> bag = new ArrayList<>();
    }

    private static final Map<String, PoolBag> POOL_BAGS = new ConcurrentHashMap<>();

    private SbwRaidSupportSpawner() {}

    static void clearPoolBags() {
        POOL_BAGS.clear();
    }

    private static String factionPoolKey(Mob unit) {
        if (unit instanceof RUunitEntity) return "RU";
        if (unit instanceof USunitEntity) return "US";
        return "TERRORIST";
    }

    private static List<String> nextPoolOrder(String bagKey, List<String> configured, RandomSource rng) {
        if (configured.isEmpty()) return List.of();
        PoolBag pb = POOL_BAGS.computeIfAbsent(bagKey, k -> new PoolBag());
        synchronized (pb) {
            if (!pb.snapshot.equals(configured) || pb.bag.isEmpty()) {
                pb.snapshot = List.copyOf(configured);
                pb.bag.clear();
                pb.bag.addAll(pb.snapshot);
                java.util.Random jRand = new java.util.Random(rng.nextLong());
                Collections.shuffle(pb.bag, jRand);
            }
            String picked = pb.bag.remove(pb.bag.size() - 1);
            List<String> order = new ArrayList<>(configured.size());
            order.add(picked);
            for (String s : configured) {
                if (!s.equals(picked)) order.add(s);
            }
            return order;
        }
    }

    static void trySpawnHostileRaidSupport(ServerLevel level, Mob unit, BlockPos spawnPos, boolean isCommander) {
        if (!UnitCrewAdapter.isHostileFaction(unit)) return;
        String faction = factionPoolKey(unit);
        WorldVehiclePools worldPools = WorldVehiclePools.get(level);
        if (isCommander && ClassSystemConfig.sbwHostileAirplanesEnabled()
                && level.canSeeSky(spawnPos)
                && level.getRandom().nextDouble() < ClassSystemConfig.sbwHostilePlaneChance()) {
            List<String> planePool = nextPoolOrder(faction + "_PLANE",
                    worldPools.pool(faction + "_PLANE"), level.getRandom());
            for (String id : planePool) {
                ResourceLocation rl = ResourceLocation.tryParse(id);
                EntityType<?> type = rl != null ? ForgeRegistries.ENTITY_TYPES.getValue(rl) : null;
                if (type == null) continue;
                Entity created = type.create(level);
                if (created instanceof VehicleEntity plane && HullClassifier.isAirplaneHull(plane)) {
                    double airY = spawnPos.getY() + Math.max(48.0D, ClassSystemConfig.sbwPlaneCruiseAgl());
                    plane.moveTo(spawnPos.getX() + 0.5D, airY, spawnPos.getZ() + 0.5D,
                            level.getRandom().nextFloat() * 360.0F, 0.0F);
                    if (level.addFreshEntity(plane)) {
                        FcpCompat.fillCombatLoad(plane);
                        if (UcavSupport.isUnmannedPlane(plane)) {
                            UcavSupport.claim(unit, plane);
                        } else {
                            unit.startRiding(plane, true);
                            BoardVehicleGoal.assignVehicle(unit, plane, 0);
                            int seats = Math.min(4, plane.getMaxPassengers());
                            for (int s = 1; s < seats; s++) {
                                if (!VehicleWeapons.seatHasWeapon(plane, s)) continue;
                                Entity gunEntity = unit.getType().create(level);
                                if (gunEntity instanceof Mob gunner) {
                                    gunner.moveTo(plane.getX(), plane.getY(), plane.getZ(), plane.getYRot(), 0.0F);
                                    if (level.addFreshEntity(gunner)) {
                                        gunner.setPersistenceRequired();
                                        gunner.startRiding(plane, true);
                                        BoardVehicleGoal.assignVehicle(gunner, plane, s);
                                    }
                                } else if (gunEntity != null) {
                                    gunEntity.discard();
                                }
                            }
                        }
                        return;
                    }
                } else if (created != null) {
                    created.discard();
                }
            }
        }
        if (isCommander && ClassSystemConfig.sbwHostileHelicoptersEnabled()
                && level.canSeeSky(spawnPos)
                && level.getRandom().nextDouble() < ClassSystemConfig.sbwHostileHeliChance()) {
            List<String> heliPool = nextPoolOrder(faction + "_HELI",
                    worldPools.pool(faction + "_HELI"), level.getRandom());
            for (String id : heliPool) {
                ResourceLocation rl = ResourceLocation.tryParse(id);
                EntityType<?> type = rl != null ? ForgeRegistries.ENTITY_TYPES.getValue(rl) : null;
                if (type == null) continue;
                Entity created = type.create(level);
                if (created instanceof VehicleEntity heli && HullClassifier.isHelicopterHull(heli)) {
                    heli.moveTo(spawnPos.getX() + 0.5D, spawnPos.getY() + 26.0D, spawnPos.getZ() + 0.5D,
                            level.getRandom().nextFloat() * 360.0F, 0.0F);
                    if (level.addFreshEntity(heli)) {
                        FcpCompat.fillCombatLoad(heli);
                        unit.startRiding(heli, true);
                        BoardVehicleGoal.assignVehicle(unit, heli, 0);
                        if (heli.getMaxPassengers() >= 2 && VehicleWeapons.seatHasWeapon(heli, 1)) {
                            Entity gunEntity = unit.getType().create(level);
                            if (gunEntity instanceof Mob gunner) {
                                gunner.moveTo(heli.getX(), heli.getY(), heli.getZ(), heli.getYRot(), 0.0F);
                                if (level.addFreshEntity(gunner)) {
                                    gunner.setPersistenceRequired();
                                    gunner.startRiding(heli, true);
                                    BoardVehicleGoal.assignVehicle(gunner, heli, 1);
                                }
                            } else if (gunEntity != null) {
                                gunEntity.discard();
                            }
                        }
                        return;
                    }
                } else if (created != null) {
                    created.discard();
                }
            }
        }
        if (isCommander && ClassSystemConfig.sbwHostileShipsEnabled()
                && level.getRandom().nextDouble() < ClassSystemConfig.sbwHostileShipChance()) {
            BlockPos waterPos = NavalNodeEvaluator.findOpenWaterSpawn(level, spawnPos, 48, 3);
            if (waterPos != null) {
                List<String> shipPool = nextPoolOrder(faction + "_SHIP",
                        worldPools.pool(faction + "_SHIP"), level.getRandom());
                for (String id : shipPool) {
                    ResourceLocation rl = ResourceLocation.tryParse(id);
                    EntityType<?> type = rl != null ? ForgeRegistries.ENTITY_TYPES.getValue(rl) : null;
                    if (type == null) continue;
                    Entity created = type.create(level);
                    if (created instanceof VehicleEntity ship && HullClassifier.isShipHull(ship)
                            && !UltimaRatioCompat.isTriomphant(ship)) {
                        ship.moveTo(waterPos.getX() + 0.5D, waterPos.getY() + 0.5D, waterPos.getZ() + 0.5D,
                                level.getRandom().nextFloat() * 360.0F, 0.0F);
                        if (level.addFreshEntity(ship)) {
                            FcpCompat.fillCombatLoad(ship);
                            unit.startRiding(ship, true);
                            BoardVehicleGoal.assignVehicle(unit, ship, 0);
                            if (ship.getMaxPassengers() >= 2 && VehicleWeapons.seatHasWeapon(ship, 1)) {
                                Entity gunEntity = unit.getType().create(level);
                                if (gunEntity instanceof Mob gunner) {
                                    gunner.moveTo(ship.getX(), ship.getY(), ship.getZ(), ship.getYRot(), 0.0F);
                                    if (level.addFreshEntity(gunner)) {
                                        gunner.setPersistenceRequired();
                                        gunner.startRiding(ship, true);
                                        BoardVehicleGoal.assignVehicle(gunner, ship, 1);
                                    }
                                } else if (gunEntity != null) {
                                    gunEntity.discard();
                                }
                            }
                            return;
                        }
                    } else if (created != null) {
                        created.discard();
                    }
                }
            }
        }
        if (isCommander && ClassSystemConfig.sbwHostileVehiclesEnabled()
                && level.canSeeSky(spawnPos)
                && level.getRandom().nextDouble() < ClassSystemConfig.sbwHostileVehicleChance()) {
            List<String> groundPool = nextPoolOrder(faction + "_GROUND",
                    worldPools.pool(faction + "_GROUND"), level.getRandom());
            for (String id : groundPool) {
                ResourceLocation rl = ResourceLocation.tryParse(id);
                EntityType<?> type = rl != null ? ForgeRegistries.ENTITY_TYPES.getValue(rl) : null;
                if (type == null) continue;
                Entity created = type.create(level);
                if (created instanceof VehicleEntity vehicle && HullClassifier.isDrivableGroundHull(vehicle)) {
                    vehicle.moveTo(spawnPos.getX() + 0.5D, spawnPos.getY(), spawnPos.getZ() + 0.5D,
                            level.getRandom().nextFloat() * 360.0F, 0.0F);
                    if (level.addFreshEntity(vehicle)) {
                        FcpCompat.fillCombatLoad(vehicle);
                        unit.startRiding(vehicle, true);
                        BoardVehicleGoal.assignVehicle(unit, vehicle, 0);
                        return;
                    }
                } else if (created != null) {
                    created.discard();
                }
            }
        }
        if (!unit.isPassenger() && ClassSystemConfig.sbwHostileMortarsEnabled()
                && level.canSeeSky(spawnPos)
                && level.getRandom().nextDouble() < ClassSystemConfig.sbwHostileMortarChance()) {
            List<String> mortarPool = nextPoolOrder("MORTAR",
                    worldPools.pool("MORTAR"), level.getRandom());
            for (String id : mortarPool) {
                ResourceLocation rl = ResourceLocation.tryParse(id);
                EntityType<?> launcherType = rl != null ? ForgeRegistries.ENTITY_TYPES.getValue(rl) : null;
                if (launcherType == null) continue;
                Entity created = launcherType.create(level);
                if (created instanceof MortarEntity mortar) {
                    mortar.moveTo(spawnPos.getX() + 0.5D, spawnPos.getY(), spawnPos.getZ() + 0.5D,
                            level.getRandom().nextFloat() * 360.0F, 0.0F);
                    if (level.addFreshEntity(mortar)) {
                        MortarSupport.claim(unit, mortar);
                        break;
                    }
                } else if (created instanceof Type63Entity type63) {
                    type63.moveTo(spawnPos.getX() + 0.5D, spawnPos.getY(), spawnPos.getZ() + 0.5D,
                            level.getRandom().nextFloat() * 360.0F, 0.0F);
                    if (level.addFreshEntity(type63)) {
                        MortarSupport.claimType63(unit, type63);
                        break;
                    }
                } else if (created != null) {
                    created.discard();
                }
            }
        }
        if (!unit.isPassenger() && !MortarSupport.hasClaim(unit)
                && ClassSystemConfig.sbwHostileDronesEnabled()
                && level.canSeeSky(spawnPos) && level.getRandom().nextFloat() < 0.25F) {
            DroneEntity drone = new DroneEntity(com.atsuishio.superbwarfare.init.ModEntities.DRONE.get(), level);
            Vec3 launchPos = DroneSupport.findClearLaunchPos(unit, level);
            drone.moveTo(launchPos.x, launchPos.y, launchPos.z,
                    level.getRandom().nextFloat() * 360.0F, 0.0F);
            if (level.addFreshEntity(drone)) {
                DroneSupport.claim(unit, drone);
                DroneSupport.mountOneMunition(unit, drone,
                        new ItemStack(com.atsuishio.superbwarfare.init.ModItems.RGO_GRENADE.get()));
            }
        }
    }

    static boolean tryTeleportMountedCrew(ServerLevel level, Mob unit, double x, double y, double z,
                                          Set<Integer> movedVehicles) {
        if (!(unit.getVehicle() instanceof VehicleEntity veh) || veh.isWreck()) return false;
        for (Entity p : veh.getPassengers()) {
            if (p instanceof Player) {
                unit.stopRiding();
                return false;
            }
        }
        boolean isHeli = HullClassifier.isHelicopterHull(veh);
        boolean isPlane = HullClassifier.isAirplaneHull(veh);
        boolean wasParked = (isHeli && veh.getFirstPassenger() instanceof Mob d && DriveHelicopterGoal.isHeliParked(d))
                || (isPlane && veh.getFirstPassenger() instanceof Mob dp && DriveAirplaneGoal.isPlaneParked(dp));
        BoardVehicleGoal.clearParkDepot(unit);
        BoardVehicleGoal.clearParkFieldSpot(unit);
        if (wasParked) {
            DriveHelicopterGoal.clearFlightDestPreservePark(unit);
            DriveAirplaneGoal.clearFlightDestPreservePark(unit);
        } else {
            DriveHelicopterGoal.clearHeliOrders(unit);
            DriveAirplaneGoal.clearPlaneOrders(unit);
        }
        if (!movedVehicles.add(veh.getId())) {
            return true;
        }
        for (Entity p : veh.getPassengers()) {
            if (p instanceof Mob m) {
                BoardVehicleGoal.clearParkDepot(m);
                BoardVehicleGoal.clearParkFieldSpot(m);
                if (wasParked) {
                    DriveHelicopterGoal.clearFlightDestPreservePark(m);
                    DriveAirplaneGoal.clearFlightDestPreservePark(m);
                } else {
                    DriveHelicopterGoal.clearHeliOrders(m);
                    DriveAirplaneGoal.clearPlaneOrders(m);
                }
            }
        }
        if (isPlane) {
            PlaneFlightController.release(veh);
        } else if (isHeli) {
            HeliFlightController.release(veh);
        } else if (HullClassifier.isShipHull(veh)) {
            ShipMotionController.release(veh);
        } else {
            GroundVehicleNavigator.stop(veh);
        }
        veh.setDeltaMovement(Vec3.ZERO);
        veh.teleportTo(x, y + ((isHeli || isPlane) && !wasParked ? 2.0D : 0.3D), z);
        return true;
    }
}
