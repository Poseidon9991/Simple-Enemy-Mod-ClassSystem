package com.poseidon.sem_classsystem.compat.sbw;

import com.poseidon.sem_classsystem.world.ArtilleryBatterySavedData;
import com.poseidon.sem_classsystem.world.ArtilleryBatterySavedData.BatteryRecord;
import net.minecraft.ChatFormatting;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.level.TicketType;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.level.ChunkPos;

import javax.annotation.Nullable;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.UUID;

// Keeps distant artillery/mortar battery chunks and target chunks entity-ticking during
// radio wakeups and active fire missions (500-1200m), and resolves deferred radio orders
// once an unloaded battery's chunks finish loading.
public final class ArtillerySupportTracker {

    private static final TicketType<ChunkPos> ARTY_TICKET =
            TicketType.create("semcs_artillery", Comparator.comparingLong(ChunkPos::toLong), 100);
    private static final int TICKET_RADIUS = 2; // level 31 (entity-ticking) center; halves loaded chunk footprint vs radius 3

    private record PendingMission(
            UUID ownerUuid,
            UUID batteryUuid,
            BlockPos lastKnownPos,
            BlockPos targetPos,
            int salvoCount,
            int shellMode,
            int arcMode,
            int patternMode,
            int airWeaponMode,
            boolean autoY,
            long expiresAtTick
    ) {}

    private record ActiveMissionChunks(
            UUID batteryUuid,
            BlockPos targetPos
    ) {}

    private static final Map<String, List<PendingMission>> PENDING = new HashMap<>();
    private static final Map<String, Map<UUID, ActiveMissionChunks>> ACTIVE = new HashMap<>();
    private static final Map<UUID, Long> COUNTER_BATTERY_COOLDOWN = new HashMap<>();

    private ArtillerySupportTracker() {}

    public static void clearAll() {
        synchronized (ArtillerySupportTracker.class) {
            PENDING.clear();
            ACTIVE.clear();
            COUNTER_BATTERY_COOLDOWN.clear();
        }
    }

    // Counter-Battery Radar (#7): when an artillery vehicle fires, any opposing deployed mobile radar
    // within 650m triangulates its firing position, alerts its owner, and tasks the nearest idle
    // in-range friendly artillery battery with a 4-round counter-battery salvo!
    public static void onArtilleryFired(ServerLevel level,
                                        com.atsuishio.superbwarfare.entity.vehicle.base.VehicleEntity shooterVeh,
                                        Mob shooterCrew) {
        long now = level.getGameTime();
        synchronized (ArtillerySupportTracker.class) {
            Long nextAllowed = COUNTER_BATTERY_COOLDOWN.get(shooterVeh.getUUID());
            if (nextAllowed != null && now < nextAllowed) {
                return;
            }
            COUNTER_BATTERY_COOLDOWN.put(shooterVeh.getUUID(), now + 140L);
            if (COUNTER_BATTERY_COOLDOWN.size() > 128) {
                COUNTER_BATTERY_COOLDOWN.entrySet().removeIf(e -> now >= e.getValue());
            }
        }
        BlockPos origin = shooterVeh.blockPosition();
        net.minecraft.world.phys.Vec3 originVec = shooterVeh.position();
        double detectRangeSq = 650.0D * 650.0D;

        List<com.atsuishio.superbwarfare.entity.vehicle.base.VehicleEntity> radars = new ArrayList<>();
        List<com.atsuishio.superbwarfare.entity.vehicle.base.VehicleEntity> artys = new ArrayList<>();
        for (var v : SbwAiHooks.snapshotOf(level).vehicles) {
            if (!v.isAlive() || v.isWreck() || v == shooterVeh) continue;
            if (UltimaRatioCompat.isRadarVehicle(v) && UltimaRatioCompat.isRadarDeployed(v)
                    && v.distanceToSqr(originVec) <= detectRangeSq) {
                radars.add(v);
            } else if (HullClassifier.roleOf(v) == HullClassifier.Role.ARTILLERY && !v.getPassengers().isEmpty()) {
                artys.add(v);
            }
        }
        if (radars.isEmpty()) return;

        java.util.Set<UUID> alertedOwners = new java.util.HashSet<>();
        for (var radar : radars) {
            Mob radarCrew = radar.getFirstPassenger() instanceof Mob m ? m : null;
            UUID ownerId;
            if (radarCrew != null) {
                if (UnitCrewAdapter.isAllied(radarCrew, shooterCrew)) continue;
                ownerId = UnitCrewAdapter.getOwnerUuid(radarCrew);
            } else {
                ownerId = UltimaRatioCompat.getRadarActivatorUuid(radar);
                if (ownerId == null) continue;
                net.minecraft.world.entity.player.Player ownerPlayer = level.getPlayerByUUID(ownerId);
                if (SbwAllyCompat.shouldUrAutoAaIgnore(radar, ownerPlayer, shooterCrew)) continue;
            }
            if (ownerId == null || !alertedOwners.add(ownerId)) continue;

            // Find nearest idle friendly/teammate artillery battery accessible to this radar owner
            com.atsuishio.superbwarfare.entity.vehicle.base.VehicleEntity bestBattery = null;
            Mob bestBatteryCrew = null;
            double bestDistSq = Double.MAX_VALUE;
            for (var bat : artys) {
                Mob bCrew = bat.getFirstPassenger() instanceof Mob m ? m : null;
                if (bCrew == null) continue;
                UUID bOwner = UnitCrewAdapter.getOwnerUuid(bCrew);
                if (bOwner == null || !com.poseidon.sem_classsystem.world.DepotSavedData.canAccess(level, ownerId, bOwner)) {
                    continue;
                }
                if (bCrew instanceof net.nekoyuni.SimpleEnemyMod.entity.unit.PmcUnitEntity pmc) {
                    var ord = pmc.getOrder();
                    if (ord == net.nekoyuni.SimpleEnemyMod.entity.ai.orders.OrderType.CEASE_FIRE
                            || ord == net.nekoyuni.SimpleEnemyMod.entity.ai.orders.OrderType.HOLD_POSITION) {
                        continue;
                    }
                }
                if (MortarSupport.getActiveFireMission(bCrew) != null) continue;
                double dSq = bat.distanceToSqr(originVec);
                double minR = VehicleWeapons.computeArtilleryMinRange(bat);
                double maxR = VehicleWeapons.computeArtilleryMaxRange(bat);
                if (dSq < minR * minR || dSq > maxR * maxR) continue;
                if (dSq < bestDistSq) {
                    bestDistSq = dSq;
                    bestBattery = bat;
                    bestBatteryCrew = bCrew;
                }
            }

            boolean tasked = false;
            if (bestBattery != null && bestBatteryCrew != null) {
                long expiry = now + 20L * 45L;
                SbwAiHooks.assignCounterBatteryMission(level, bestBattery, ownerId, originVec, expiry, 4);
                trackActive(level, bestBatteryCrew.getUUID(), bestBattery.blockPosition(), origin);
                tasked = true;
            }

            ServerPlayer owner = level.getServer().getPlayerList().getPlayer(ownerId);
            if (owner != null) {
                String msg = tasked
                        ? String.format("Counter-Battery Radar: Enemy artillery at [%d, %d] — engaging!",
                                origin.getX(), origin.getZ())
                        : String.format("Counter-Battery Radar: Enemy artillery detected at [%d, %d]!",
                                origin.getX(), origin.getZ());
                owner.displayClientMessage(Component.literal(msg).withStyle(ChatFormatting.RED), true);
            }
        }
    }

    public static void keepAreaEntityTicking(ServerLevel level, BlockPos center) {
        ChunkPos cp = new ChunkPos(center);
        level.getChunkSource().addRegionTicket(ARTY_TICKET, cp, TICKET_RADIUS, cp);
    }

    public static void queuePending(ServerLevel level, UUID ownerUuid, BatteryRecord rec,
                                    BlockPos targetPos, int salvoCount,
                                    int shellMode, int arcMode, int patternMode,
                                    int airWeaponMode, boolean autoY) {
        keepAreaEntityTicking(level, rec.pos());
        keepAreaEntityTicking(level, targetPos);
        String dim = level.dimension().location().toString();
        long expires = level.getGameTime() + 100L;
        PendingMission pm = new PendingMission(ownerUuid, rec.unitUuid(), rec.pos(), targetPos,
                salvoCount, shellMode, arcMode, patternMode, airWeaponMode, autoY, expires);
        synchronized (ArtillerySupportTracker.class) {
            List<PendingMission> list = PENDING.computeIfAbsent(dim, k -> new ArrayList<>());
            list.removeIf(existing -> existing.batteryUuid().equals(rec.unitUuid()));
            list.add(pm);
        }
    }

    public static int cancelPending(ServerLevel level, UUID ownerUuid, @Nullable UUID selectedUuid) {
        String dim = level.dimension().location().toString();
        int removed = 0;
        synchronized (ArtillerySupportTracker.class) {
            List<PendingMission> list = PENDING.get(dim);
            if (list == null || list.isEmpty()) return 0;
            Iterator<PendingMission> it = list.iterator();
            while (it.hasNext()) {
                PendingMission pm = it.next();
                if (!pm.ownerUuid().equals(ownerUuid)) continue;
                if (selectedUuid == null || selectedUuid.equals(pm.batteryUuid())) {
                    it.remove();
                    removed++;
                }
            }
            if (list.isEmpty()) PENDING.remove(dim);
        }
        return removed;
    }

    public static void trackActive(ServerLevel level, UUID batteryUuid, BlockPos batteryPos, BlockPos targetPos) {
        keepAreaEntityTicking(level, batteryPos);
        keepAreaEntityTicking(level, targetPos);
        String dim = level.dimension().location().toString();
        synchronized (ArtillerySupportTracker.class) {
            ACTIVE.computeIfAbsent(dim, k -> new HashMap<>())
                    .put(batteryUuid, new ActiveMissionChunks(batteryUuid, targetPos));
        }
    }

    public static void untrackActive(ServerLevel level, UUID batteryUuid) {
        String dim = level.dimension().location().toString();
        synchronized (ArtillerySupportTracker.class) {
            Map<UUID, ActiveMissionChunks> map = ACTIVE.get(dim);
            if (map != null) {
                map.remove(batteryUuid);
                if (map.isEmpty()) ACTIVE.remove(dim);
            }
        }
    }

    public static void tickLevel(ServerLevel level) {
        String dim = level.dimension().location().toString();
        long now = level.getGameTime();

        List<PendingMission> pendingCopy = null;
        synchronized (ArtillerySupportTracker.class) {
            List<PendingMission> list = PENDING.get(dim);
            if (list != null && !list.isEmpty()) {
                pendingCopy = new ArrayList<>(list);
            }
        }
        if (pendingCopy != null) {
            processPending(level, dim, now, pendingCopy);
        }

        if ((now % 40L) == 0L) {
            List<ActiveMissionChunks> activeCopy = null;
            synchronized (ArtillerySupportTracker.class) {
                Map<UUID, ActiveMissionChunks> map = ACTIVE.get(dim);
                if (map != null && !map.isEmpty()) {
                    activeCopy = new ArrayList<>(map.values());
                }
            }
            if (activeCopy != null) {
                refreshActive(level, activeCopy);
            }
        }

        if ((now % 100L) == 0L) {
            SbwAiHooks.syncLoadedBatteries(level);
        }
    }

    private static void processPending(ServerLevel level, String dim, long now, List<PendingMission> pendingCopy) {
        ArtilleryBatterySavedData data = ArtilleryBatterySavedData.get(level);
        boolean refreshTickets = (now % 20L) == 0L;
        for (PendingMission pm : pendingCopy) {
            if (refreshTickets) {
                keepAreaEntityTicking(level, pm.lastKnownPos());
                keepAreaEntityTicking(level, pm.targetPos());
            }
            Entity e = level.getEntity(pm.batteryUuid());
            if (e instanceof Mob mob && mob.isAlive()) {
                BlockPos resolvedTarget = pm.targetPos();
                boolean stillAutoY = pm.autoY();
                if (stillAutoY && level.hasChunkAt(resolvedTarget)) {
                    int sy = level.getHeight(net.minecraft.world.level.levelgen.Heightmap.Types.MOTION_BLOCKING,
                            resolvedTarget.getX(), resolvedTarget.getZ());
                    resolvedTarget = new BlockPos(resolvedTarget.getX(), sy, resolvedTarget.getZ());
                    stillAutoY = false;
                }
                int status = SbwAiHooks.applyRadioFireMissionLoaded(level, pm.ownerUuid(), mob, resolvedTarget,
                        pm.salvoCount(), pm.shellMode(), pm.arcMode(), pm.patternMode(),
                        pm.airWeaponMode(), stillAutoY);
                if (status == 0 && now < pm.expiresAtTick()) {
                    // Gun/mortar entity in adjacent chunk may not have finished loading yet — retry until expiry
                    continue;
                }
                removePending(dim, pm);
                ServerPlayer owner = level.getServer().getPlayerList().getPlayer(pm.ownerUuid());
                if (owner != null) {
                    if (status == 1) {
                        owner.displayClientMessage(Component.literal(String.format(
                                        "Battery [%s] locked on [%d, %d] — firing!",
                                        mob.getDisplayName().getString(), pm.targetPos().getX(), pm.targetPos().getZ()))
                                .withStyle(ChatFormatting.GOLD), true);
                    } else if (status == -2) {
                        owner.displayClientMessage(Component.literal("Target outside battery min/max range!")
                                .withStyle(ChatFormatting.YELLOW), true);
                    }
                }
                continue;
            }
            if (now >= pm.expiresAtTick()) {
                removePending(dim, pm);
                if (level.isPositionEntityTicking(pm.lastKnownPos())) {
                    data.remove(pm.batteryUuid());
                }
                ServerPlayer owner = level.getServer().getPlayerList().getPlayer(pm.ownerUuid());
                if (owner != null) {
                    owner.displayClientMessage(Component.literal("Distant artillery battery could not be reached.")
                            .withStyle(ChatFormatting.RED), true);
                }
            }
        }
    }

    private static void removePending(String dim, PendingMission target) {
        synchronized (ArtillerySupportTracker.class) {
            List<PendingMission> list = PENDING.get(dim);
            if (list != null) {
                list.removeIf(p -> p.batteryUuid().equals(target.batteryUuid()));
                if (list.isEmpty()) PENDING.remove(dim);
            }
        }
    }

    private static void refreshActive(ServerLevel level, List<ActiveMissionChunks> activeCopy) {
        for (ActiveMissionChunks ac : activeCopy) {
            Entity e = level.getEntity(ac.batteryUuid());
            if (e instanceof Mob mob && mob.isAlive() && MortarSupport.getActiveFireMission(mob) != null) {
                BlockPos pos = mob.getVehicle() != null ? mob.getVehicle().blockPosition() : mob.blockPosition();
                keepAreaEntityTicking(level, pos);
                keepAreaEntityTicking(level, ac.targetPos());
                MortarSupport.snapMissionAutoYIfLoaded(mob);
            } else {
                untrackActive(level, ac.batteryUuid());
            }
        }
    }
}
