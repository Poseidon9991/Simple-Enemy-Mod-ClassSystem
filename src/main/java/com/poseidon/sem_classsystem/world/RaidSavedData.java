package com.poseidon.sem_classsystem.world;

import net.minecraft.core.BlockPos;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.NbtUtils;
import net.minecraft.nbt.Tag;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.saveddata.SavedData;

import javax.annotation.Nullable;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

// Persists active night raids (wave state, alive raiders, kill progress)
// and pending/lingering supply airdrops across server restarts.
public class RaidSavedData extends SavedData {

    private static final String DATA_NAME = "semcs_night_raids";

    public static final class RaidRecord {
        public final UUID raidId;
        public final UUID playerId;
        public final String dimension;
        public final String factionTypeId;
        public final String factionLabel;
        public final double baseAngle;
        public final int totalPlanned;
        public int wave2Remaining;
        public long wave2AtTick;
        public final long expiresAtTick;
        public BlockPos anchorPos;
        public int killedCount;
        public final Map<UUID, BlockPos> aliveRaiders;

        public RaidRecord(UUID raidId, UUID playerId, String dimension,
                          String factionTypeId, String factionLabel, double baseAngle,
                          int totalPlanned, int wave2Remaining, long wave2AtTick,
                          long expiresAtTick, BlockPos anchorPos, int killedCount,
                          Map<UUID, BlockPos> aliveRaiders) {
            this.raidId = raidId;
            this.playerId = playerId;
            this.dimension = dimension;
            this.factionTypeId = factionTypeId;
            this.factionLabel = factionLabel;
            this.baseAngle = baseAngle;
            this.totalPlanned = totalPlanned;
            this.wave2Remaining = wave2Remaining;
            this.wave2AtTick = wave2AtTick;
            this.expiresAtTick = expiresAtTick;
            this.anchorPos = anchorPos;
            this.killedCount = killedCount;
            this.aliveRaiders = aliveRaiders;
        }
    }

    public static final class AirdropRecord {
        public final UUID dropId;
        public final String dimension;
        public final UUID playerId;
        public BlockPos targetPos;
        public final long startTick;
        public final long landTick;
        public boolean landed;
        public long lingerUntilTick;
        public final int raidSize;
        @Nullable
        public UUID displayEntityId;

        public AirdropRecord(UUID dropId, String dimension, UUID playerId,
                             BlockPos targetPos, long startTick, long landTick,
                             boolean landed, long lingerUntilTick, int raidSize,
                             @Nullable UUID displayEntityId) {
            this.dropId = dropId;
            this.dimension = dimension;
            this.playerId = playerId;
            this.targetPos = targetPos;
            this.startTick = startTick;
            this.landTick = landTick;
            this.landed = landed;
            this.lingerUntilTick = lingerUntilTick;
            this.raidSize = raidSize;
            this.displayEntityId = displayEntityId;
        }
    }

    private final Map<UUID, RaidRecord> raids = new LinkedHashMap<>();
    private final List<AirdropRecord> airdrops = new ArrayList<>();

    public static RaidSavedData get(ServerLevel overworld) {
        return overworld.getDataStorage().computeIfAbsent(
                RaidSavedData::load, RaidSavedData::new, DATA_NAME);
    }

    @Nullable
    public static RaidSavedData getOrNull(MinecraftServer server) {
        ServerLevel overworld = server.overworld();
        return overworld == null ? null : get(overworld);
    }

    public Map<UUID, RaidRecord> raids() {
        return this.raids;
    }

    public List<AirdropRecord> airdrops() {
        return this.airdrops;
    }

    private static RaidSavedData load(CompoundTag tag) {
        RaidSavedData data = new RaidSavedData();

        ListTag raidList = tag.getList("raids", Tag.TAG_COMPOUND);
        for (Tag t : raidList) {
            CompoundTag rt = (CompoundTag) t;
            try {
                Map<UUID, BlockPos> raiders = new LinkedHashMap<>();
                ListTag raiderList = rt.getList("raiders", Tag.TAG_COMPOUND);
                for (Tag r : raiderList) {
                    CompoundTag entry = (CompoundTag) r;
                    raiders.put(entry.getUUID("id"), NbtUtils.readBlockPos(entry.getCompound("pos")));
                }
                RaidRecord rec = new RaidRecord(
                        rt.getUUID("raidId"),
                        rt.getUUID("playerId"),
                        rt.getString("dimension"),
                        rt.getString("factionTypeId"),
                        rt.getString("factionLabel"),
                        rt.getDouble("baseAngle"),
                        rt.getInt("totalPlanned"),
                        rt.getInt("wave2Remaining"),
                        rt.getLong("wave2AtTick"),
                        rt.getLong("expiresAtTick"),
                        NbtUtils.readBlockPos(rt.getCompound("anchor")),
                        rt.getInt("killedCount"),
                        raiders);
                data.raids.put(rec.raidId, rec);
            } catch (Exception ignored) {
            }
        }

        ListTag dropList = tag.getList("airdrops", Tag.TAG_COMPOUND);
        for (Tag t : dropList) {
            CompoundTag dt = (CompoundTag) t;
            try {
                UUID displayId = dt.hasUUID("displayId") ? dt.getUUID("displayId") : null;
                AirdropRecord rec = new AirdropRecord(
                        dt.getUUID("dropId"),
                        dt.getString("dimension"),
                        dt.getUUID("playerId"),
                        NbtUtils.readBlockPos(dt.getCompound("pos")),
                        dt.getLong("startTick"),
                        dt.getLong("landTick"),
                        dt.getBoolean("landed"),
                        dt.getLong("lingerUntilTick"),
                        dt.getInt("raidSize"),
                        displayId);
                data.airdrops.add(rec);
            } catch (Exception ignored) {
            }
        }
        return data;
    }

    @Override
    public CompoundTag save(CompoundTag tag) {
        ListTag raidList = new ListTag();
        for (RaidRecord rec : this.raids.values()) {
            CompoundTag rt = new CompoundTag();
            rt.putUUID("raidId", rec.raidId);
            rt.putUUID("playerId", rec.playerId);
            rt.putString("dimension", rec.dimension);
            rt.putString("factionTypeId", rec.factionTypeId);
            rt.putString("factionLabel", rec.factionLabel);
            rt.putDouble("baseAngle", rec.baseAngle);
            rt.putInt("totalPlanned", rec.totalPlanned);
            rt.putInt("wave2Remaining", rec.wave2Remaining);
            rt.putLong("wave2AtTick", rec.wave2AtTick);
            rt.putLong("expiresAtTick", rec.expiresAtTick);
            rt.put("anchor", NbtUtils.writeBlockPos(rec.anchorPos));
            rt.putInt("killedCount", rec.killedCount);
            ListTag raiderList = new ListTag();
            for (Map.Entry<UUID, BlockPos> e : rec.aliveRaiders.entrySet()) {
                CompoundTag entry = new CompoundTag();
                entry.putUUID("id", e.getKey());
                entry.put("pos", NbtUtils.writeBlockPos(e.getValue()));
                raiderList.add(entry);
            }
            rt.put("raiders", raiderList);
            raidList.add(rt);
        }
        tag.put("raids", raidList);

        ListTag dropList = new ListTag();
        for (AirdropRecord rec : this.airdrops) {
            CompoundTag dt = new CompoundTag();
            dt.putUUID("dropId", rec.dropId);
            dt.putString("dimension", rec.dimension);
            dt.putUUID("playerId", rec.playerId);
            dt.put("pos", NbtUtils.writeBlockPos(rec.targetPos));
            dt.putLong("startTick", rec.startTick);
            dt.putLong("landTick", rec.landTick);
            dt.putBoolean("landed", rec.landed);
            dt.putLong("lingerUntilTick", rec.lingerUntilTick);
            dt.putInt("raidSize", rec.raidSize);
            if (rec.displayEntityId != null) {
                dt.putUUID("displayId", rec.displayEntityId);
            }
            dropList.add(dt);
        }
        tag.put("airdrops", dropList);
        return tag;
    }
}
