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
            boolean autoY,
            long expiresAtTick
    ) {}

    private record ActiveMissionChunks(
            UUID batteryUuid,
            BlockPos targetPos
    ) {}

    private static final Map<String, List<PendingMission>> PENDING = new HashMap<>();
    private static final Map<String, Map<UUID, ActiveMissionChunks>> ACTIVE = new HashMap<>();

    private ArtillerySupportTracker() {}

    public static void clearAll() {
        synchronized (ArtillerySupportTracker.class) {
            PENDING.clear();
            ACTIVE.clear();
        }
    }

    public static void keepAreaEntityTicking(ServerLevel level, BlockPos center) {
        ChunkPos cp = new ChunkPos(center);
        level.getChunkSource().addRegionTicket(ARTY_TICKET, cp, TICKET_RADIUS, cp);
    }

    public static void wakeAreaNow(ServerLevel level, BlockPos center) {
        ChunkPos cp = new ChunkPos(center);
        // Add region ticket asynchronously instead of blocking server thread with synchronous getChunk().
        level.getChunkSource().addRegionTicket(ARTY_TICKET, cp, TICKET_RADIUS, cp);
    }

    public static void queuePending(ServerLevel level, UUID ownerUuid, BatteryRecord rec,
                                    BlockPos targetPos, int salvoCount,
                                    int shellMode, int arcMode, int patternMode, boolean autoY) {
        wakeAreaNow(level, rec.pos());
        keepAreaEntityTicking(level, targetPos);
        String dim = level.dimension().location().toString();
        long expires = level.getGameTime() + 100L;
        PendingMission pm = new PendingMission(ownerUuid, rec.unitUuid(), rec.pos(), targetPos,
                salvoCount, shellMode, arcMode, patternMode, autoY, expires);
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
        for (PendingMission pm : pendingCopy) {
            keepAreaEntityTicking(level, pm.lastKnownPos());
            keepAreaEntityTicking(level, pm.targetPos());
            Entity e = level.getEntity(pm.batteryUuid());
            if (e instanceof Mob mob && mob.isAlive()) {
                removePending(dim, pm);
                BlockPos resolvedTarget = pm.targetPos();
                boolean stillAutoY = pm.autoY();
                if (stillAutoY && level.hasChunkAt(resolvedTarget)) {
                    int sy = level.getHeight(net.minecraft.world.level.levelgen.Heightmap.Types.MOTION_BLOCKING,
                            resolvedTarget.getX(), resolvedTarget.getZ());
                    resolvedTarget = new BlockPos(resolvedTarget.getX(), sy, resolvedTarget.getZ());
                    stillAutoY = false;
                }
                ServerPlayer owner = level.getServer().getPlayerList().getPlayer(pm.ownerUuid());
                int status = SbwAiHooks.applyRadioFireMissionLoaded(level, pm.ownerUuid(), mob, resolvedTarget,
                        pm.salvoCount(), pm.shellMode(), pm.arcMode(), pm.patternMode(), stillAutoY);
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
