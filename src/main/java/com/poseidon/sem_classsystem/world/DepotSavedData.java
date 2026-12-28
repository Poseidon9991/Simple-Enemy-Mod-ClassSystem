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

// World-level index of placed Vehicle Depot / Airfield Runway / Naval Pier pads per dimension,
// with owner UUID, pad kind, & vanilla /team co-op sharing support.
public class DepotSavedData extends SavedData {

    public static final UUID PUBLIC_OWNER = new UUID(0L, 0L);
    public static final byte KIND_DEPOT = 0;
    public static final byte KIND_RUNWAY = 1;
    public static final byte KIND_PIER = 2;

    private record Entry(UUID owner, byte kind) {}

    private static final String NAME = "semcs_vehicle_depots";
    private final Map<String, Map<Long, Entry>> byDim = new HashMap<>();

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
                Map<Long, Entry> map = new LinkedHashMap<>();
                for (int i = 0; i < list.size(); i++) {
                    CompoundTag row = list.getCompound(i);
                    long packed = row.getLong("p");
                    UUID owner = row.hasUUID("o") ? row.getUUID("o") : PUBLIC_OWNER;
                    byte kind = row.contains("k") ? row.getByte("k") : KIND_DEPOT;
                    map.put(packed, new Entry(owner, kind));
                }
                if (!map.isEmpty()) {
                    data.byDim.put(dim, map);
                }
            }
        }
        // Legacy format fallback (no owner/kind saved -> accessible depot)
        if (tag.contains("dims", Tag.TAG_COMPOUND)) {
            CompoundTag dims = tag.getCompound("dims");
            for (String dim : dims.getAllKeys()) {
                ListTag list = dims.getList(dim, Tag.TAG_LONG);
                Map<Long, Entry> map = data.byDim.computeIfAbsent(dim, k -> new LinkedHashMap<>());
                for (Tag t : list) {
                    if (t instanceof LongTag lt) {
                        map.putIfAbsent(lt.getAsLong(), new Entry(PUBLIC_OWNER, KIND_DEPOT));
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
        for (Map.Entry<String, Map<Long, Entry>> e : this.byDim.entrySet()) {
            ListTag list = new ListTag();
            for (Map.Entry<Long, Entry> row : e.getValue().entrySet()) {
                CompoundTag item = new CompoundTag();
                item.putLong("p", row.getKey());
                Entry val = row.getValue();
                if (val.owner() != null && !PUBLIC_OWNER.equals(val.owner())) {
                    item.putUUID("o", val.owner());
                }
                if (val.kind() != KIND_DEPOT) {
                    item.putByte("k", val.kind());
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
        addIfAbsent(level, pos, PUBLIC_OWNER, KIND_DEPOT);
    }

    public void addIfAbsent(ServerLevel level, BlockPos pos, @Nullable UUID owner) {
        addIfAbsent(level, pos, owner, KIND_DEPOT);
    }

    public void addIfAbsent(ServerLevel level, BlockPos pos, @Nullable UUID owner, byte kind) {
        String dim = level.dimension().location().toString();
        Map<Long, Entry> map = this.byDim.computeIfAbsent(dim, k -> new LinkedHashMap<>());
        long packed = pos.asLong();
        if (!map.containsKey(packed)) {
            map.put(packed, new Entry(owner != null ? owner : PUBLIC_OWNER, kind));
            setDirty();
        }
    }

    public void add(ServerLevel level, BlockPos pos, @Nullable UUID owner) {
        add(level, pos, owner, KIND_DEPOT);
    }

    public void add(ServerLevel level, BlockPos pos, @Nullable UUID owner, byte kind) {
        String dim = level.dimension().location().toString();
        Entry normalized = new Entry(owner != null ? owner : PUBLIC_OWNER, kind);
        Map<Long, Entry> map = this.byDim.computeIfAbsent(dim, k -> new LinkedHashMap<>());
        Entry prev = map.put(pos.asLong(), normalized);
        if (!normalized.equals(prev)) {
            setDirty();
        }
    }

    @Nullable
    public UUID ownerOf(ServerLevel level, BlockPos pos) {
        Map<Long, Entry> map = this.byDim.get(level.dimension().location().toString());
        if (map == null) return null;
        Entry e = map.get(pos.asLong());
        return e != null ? e.owner() : null;
    }

    public byte kindOf(ServerLevel level, BlockPos pos) {
        Map<Long, Entry> map = this.byDim.get(level.dimension().location().toString());
        if (map == null) return -1;
        Entry e = map.get(pos.asLong());
        return e != null ? e.kind() : -1;
    }

    public void remove(ServerLevel level, BlockPos pos) {
        String dim = level.dimension().location().toString();
        Map<Long, Entry> map = this.byDim.get(dim);
        if (map != null && map.remove(pos.asLong()) != null) {
            if (map.isEmpty()) this.byDim.remove(dim);
            setDirty();
        }
    }

    public List<BlockPos> allIn(ServerLevel level) {
        Map<Long, Entry> map = this.byDim.get(level.dimension().location().toString());
        if (map == null || map.isEmpty()) return List.of();
        List<BlockPos> out = new ArrayList<>(map.size());
        for (long l : map.keySet()) {
            out.add(BlockPos.of(l));
        }
        return out;
    }

    public record PadInfo(BlockPos pos, byte kind, UUID owner) {}

    public List<PadInfo> allAccessibleEntries(ServerLevel level, @Nullable UUID viewer) {
        Map<Long, Entry> map = this.byDim.get(level.dimension().location().toString());
        if (map == null || map.isEmpty()) return List.of();
        List<PadInfo> out = new ArrayList<>();
        for (Map.Entry<Long, Entry> e : map.entrySet()) {
            if (canAccess(level, viewer, e.getValue().owner())) {
                out.add(new PadInfo(BlockPos.of(e.getKey()), e.getValue().kind(), e.getValue().owner()));
            }
        }
        return out;
    }

    public List<BlockPos> allAccessibleIn(ServerLevel level, @Nullable UUID viewer) {
        Map<Long, Entry> map = this.byDim.get(level.dimension().location().toString());
        if (map == null || map.isEmpty()) return List.of();
        List<BlockPos> out = new ArrayList<>();
        for (Map.Entry<Long, Entry> e : map.entrySet()) {
            if (canAccess(level, viewer, e.getValue().owner())) {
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
        return findNearestForKind(level, origin, maxRadius, actor, KIND_DEPOT);
    }

    @Nullable
    public BlockPos findNearestForKind(ServerLevel level, BlockPos origin, double maxRadius,
                                       @Nullable UUID actor, byte kind) {
        Map<Long, Entry> map = this.byDim.get(level.dimension().location().toString());
        if (map == null || map.isEmpty()) return null;
        double maxSq = maxRadius * maxRadius;
        BlockPos best = null;
        double bestSq = Double.MAX_VALUE;
        for (Map.Entry<Long, Entry> e : map.entrySet()) {
            Entry val = e.getValue();
            if (val.kind() != kind) continue;
            if (actor != null && !canAccess(level, actor, val.owner())) continue;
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
        return findNearestFreeForKind(level, origin, maxRadius, actor, KIND_DEPOT, isAvailable, fallbackToNearest);
    }

    @Nullable
    public BlockPos findNearestFreeForKind(ServerLevel level, BlockPos origin, double maxRadius, @Nullable UUID actor,
                                           byte kind, Predicate<BlockPos> isAvailable, boolean fallbackToNearest) {
        Map<Long, Entry> map = this.byDim.get(level.dimension().location().toString());
        if (map == null || map.isEmpty()) return null;
        double maxSq = maxRadius * maxRadius;
        BlockPos bestFree = null;
        double bestFreeSq = Double.MAX_VALUE;
        BlockPos bestAny = null;
        double bestAnySq = Double.MAX_VALUE;
        for (Map.Entry<Long, Entry> e : map.entrySet()) {
            Entry val = e.getValue();
            if (val.kind() != kind) continue;
            if (actor != null && !canAccess(level, actor, val.owner())) continue;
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
