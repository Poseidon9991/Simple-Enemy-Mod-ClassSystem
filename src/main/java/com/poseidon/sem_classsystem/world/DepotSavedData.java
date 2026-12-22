package com.poseidon.sem_classsystem.world;

import com.mojang.authlib.GameProfile;
import net.minecraft.core.BlockPos;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.LongTag;
import net.minecraft.nbt.Tag;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.saveddata.SavedData;
import net.minecraft.world.scores.PlayerTeam;

import javax.annotation.Nullable;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Predicate;

// World-level index of placed Vehicle Depot / Motor Pool pads per dimension,
// with owner UUID & vanilla /team co-op sharing support.
public class DepotSavedData extends SavedData {

    public static final UUID PUBLIC_OWNER = new UUID(0L, 0L);
    private static final String NAME = "semcs_vehicle_depots";
    private final Map<String, Map<Long, UUID>> byDim = new HashMap<>();

    public static DepotSavedData get(ServerLevel level) {
        return level.getServer().overworld().getDataStorage()
                .computeIfAbsent(DepotSavedData::load, DepotSavedData::new, NAME);
    }

    private static DepotSavedData load(CompoundTag tag) {
        DepotSavedData data = new DepotSavedData();
        if (tag.contains("dims_v2", Tag.TAG_COMPOUND)) {
            CompoundTag dims = tag.getCompound("dims_v2");
            for (String dim : dims.getAllKeys()) {
                ListTag list = dims.getList(dim, Tag.TAG_COMPOUND);
                Map<Long, UUID> map = new LinkedHashMap<>();
                for (int i = 0; i < list.size(); i++) {
                    CompoundTag row = list.getCompound(i);
                    long packed = row.getLong("p");
                    UUID owner = row.hasUUID("o") ? row.getUUID("o") : PUBLIC_OWNER;
                    map.put(packed, owner);
                }
                if (!map.isEmpty()) {
                    data.byDim.put(dim, map);
                }
            }
        }
        // Legacy format fallback (no owner saved -> accessible to all)
        if (tag.contains("dims", Tag.TAG_COMPOUND)) {
            CompoundTag dims = tag.getCompound("dims");
            for (String dim : dims.getAllKeys()) {
                ListTag list = dims.getList(dim, Tag.TAG_LONG);
                Map<Long, UUID> map = data.byDim.computeIfAbsent(dim, k -> new LinkedHashMap<>());
                for (Tag t : list) {
                    if (t instanceof LongTag lt) {
                        map.putIfAbsent(lt.getAsLong(), PUBLIC_OWNER);
                    }
                }
                if (map.isEmpty()) {
                    data.byDim.remove(dim);
                }
            }
        }
        return data;
    }

    @Override
    public CompoundTag save(CompoundTag tag) {
        CompoundTag dims = new CompoundTag();
        for (Map.Entry<String, Map<Long, UUID>> e : this.byDim.entrySet()) {
            ListTag list = new ListTag();
            for (Map.Entry<Long, UUID> row : e.getValue().entrySet()) {
                CompoundTag item = new CompoundTag();
                item.putLong("p", row.getKey());
                UUID owner = row.getValue();
                if (owner != null && !PUBLIC_OWNER.equals(owner)) {
                    item.putUUID("o", owner);
                }
                list.add(item);
            }
            dims.put(e.getKey(), list);
        }
        tag.put("dims_v2", dims);
        return tag;
    }

    public static boolean canAccess(@Nullable ServerLevel level, @Nullable UUID actor, @Nullable UUID targetOwner) {
        if (targetOwner == null || PUBLIC_OWNER.equals(targetOwner)) {
            return true;
        }
        if (actor == null) {
            return false;
        }
        if (actor.equals(targetOwner)) {
            return true;
        }
        if (level == null || level.getServer() == null) {
            return false;
        }
        MinecraftServer server = level.getServer();
        String nameA = resolveScoreboardName(server, actor);
        String nameB = resolveScoreboardName(server, targetOwner);
        if (nameA == null || nameB == null) {
            return false;
        }
        PlayerTeam teamA = server.getScoreboard().getPlayersTeam(nameA);
        PlayerTeam teamB = server.getScoreboard().getPlayersTeam(nameB);
        return teamA != null && teamB != null && (teamA == teamB || teamA.isAlliedTo(teamB));
    }

    @Nullable
    private static String resolveScoreboardName(MinecraftServer server, UUID uuid) {
        ServerPlayer online = server.getPlayerList().getPlayer(uuid);
        if (online != null) {
            return online.getScoreboardName();
        }
        if (server.getProfileCache() != null) {
            Optional<GameProfile> cached = server.getProfileCache().get(uuid);
            if (cached.isPresent() && cached.get().getName() != null) {
                return cached.get().getName();
            }
        }
        return null;
    }

    public void add(ServerLevel level, BlockPos pos) {
        addIfAbsent(level, pos, PUBLIC_OWNER);
    }

    public void addIfAbsent(ServerLevel level, BlockPos pos, @Nullable UUID owner) {
        String dim = level.dimension().location().toString();
        Map<Long, UUID> map = this.byDim.computeIfAbsent(dim, k -> new LinkedHashMap<>());
        long packed = pos.asLong();
        if (!map.containsKey(packed)) {
            map.put(packed, owner != null ? owner : PUBLIC_OWNER);
            setDirty();
        }
    }

    public void add(ServerLevel level, BlockPos pos, @Nullable UUID owner) {
        String dim = level.dimension().location().toString();
        UUID normalized = owner != null ? owner : PUBLIC_OWNER;
        Map<Long, UUID> map = this.byDim.computeIfAbsent(dim, k -> new LinkedHashMap<>());
        UUID prev = map.put(pos.asLong(), normalized);
        if (!normalized.equals(prev)) {
            setDirty();
        }
    }

    @Nullable
    public UUID ownerOf(ServerLevel level, BlockPos pos) {
        Map<Long, UUID> map = this.byDim.get(level.dimension().location().toString());
        if (map == null) return null;
        return map.get(pos.asLong());
    }

    public void remove(ServerLevel level, BlockPos pos) {
        String dim = level.dimension().location().toString();
        Map<Long, UUID> map = this.byDim.get(dim);
        if (map != null && map.remove(pos.asLong()) != null) {
            if (map.isEmpty()) this.byDim.remove(dim);
            setDirty();
        }
    }

    public List<BlockPos> allIn(ServerLevel level) {
        Map<Long, UUID> map = this.byDim.get(level.dimension().location().toString());
        if (map == null || map.isEmpty()) return List.of();
        List<BlockPos> out = new ArrayList<>(map.size());
        for (long l : map.keySet()) {
            out.add(BlockPos.of(l));
        }
        return out;
    }

    public List<BlockPos> allAccessibleIn(ServerLevel level, @Nullable UUID viewer) {
        Map<Long, UUID> map = this.byDim.get(level.dimension().location().toString());
        if (map == null || map.isEmpty()) return List.of();
        List<BlockPos> out = new ArrayList<>();
        for (Map.Entry<Long, UUID> e : map.entrySet()) {
            if (canAccess(level, viewer, e.getValue())) {
                out.add(BlockPos.of(e.getKey()));
            }
        }
        return out;
    }

    @Nullable
    public BlockPos findNearest(ServerLevel level, BlockPos origin, double maxRadius) {
        return findNearestFor(level, origin, maxRadius, null);
    }

    @Nullable
    public BlockPos findNearestFor(ServerLevel level, BlockPos origin, double maxRadius, @Nullable UUID actor) {
        Map<Long, UUID> map = this.byDim.get(level.dimension().location().toString());
        if (map == null || map.isEmpty()) return null;
        double maxSq = maxRadius * maxRadius;
        BlockPos best = null;
        double bestSq = Double.MAX_VALUE;
        for (Map.Entry<Long, UUID> e : map.entrySet()) {
            if (actor != null && !canAccess(level, actor, e.getValue())) continue;
            BlockPos p = BlockPos.of(e.getKey());
            double dSq = p.distSqr(origin);
            if (dSq <= maxSq && dSq < bestSq) {
                bestSq = dSq;
                best = p;
            }
        }
        return best;
    }

    @Nullable
    public BlockPos findNearestFree(ServerLevel level, BlockPos origin, double maxRadius,
                                    Predicate<BlockPos> isAvailable, boolean fallbackToNearest) {
        return findNearestFreeFor(level, origin, maxRadius, null, isAvailable, fallbackToNearest);
    }

    @Nullable
    public BlockPos findNearestFreeFor(ServerLevel level, BlockPos origin, double maxRadius, @Nullable UUID actor,
                                       Predicate<BlockPos> isAvailable, boolean fallbackToNearest) {
        Map<Long, UUID> map = this.byDim.get(level.dimension().location().toString());
        if (map == null || map.isEmpty()) return null;
        double maxSq = maxRadius * maxRadius;
        BlockPos bestFree = null;
        double bestFreeSq = Double.MAX_VALUE;
        BlockPos bestAny = null;
        double bestAnySq = Double.MAX_VALUE;
        for (Map.Entry<Long, UUID> e : map.entrySet()) {
            if (actor != null && !canAccess(level, actor, e.getValue())) continue;
            BlockPos p = BlockPos.of(e.getKey());
            double dSq = p.distSqr(origin);
            if (dSq > maxSq) continue;
            if (dSq < bestAnySq) {
                bestAnySq = dSq;
                bestAny = p;
            }
            if (isAvailable.test(p) && dSq < bestFreeSq) {
                bestFreeSq = dSq;
                bestFree = p;
            }
        }
        return bestFree != null ? bestFree : (fallbackToNearest ? bestAny : null);
    }
}
