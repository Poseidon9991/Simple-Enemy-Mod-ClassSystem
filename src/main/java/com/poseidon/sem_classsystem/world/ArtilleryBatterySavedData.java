package com.poseidon.sem_classsystem.world;

import net.minecraft.core.BlockPos;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.Tag;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.saveddata.SavedData;

import javax.annotation.Nullable;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

// Persists owned artillery/mortar/Type-63 battery locations by crew UUID so the
// Artillery Radio can locate, wake, and command batteries across unloaded chunks (500-1200m).
public class ArtilleryBatterySavedData extends SavedData {

    private static final String NAME = "semcs_artillery_batteries";

    public record BatteryRecord(
            UUID unitUuid,
            UUID ownerUuid,
            String dimension,
            BlockPos pos,
            String roleTag,
            String name,
            double minRange,
            double maxRange,
            int lastAmmo,
            int capabilities
    ) {}

    private final Map<UUID, BatteryRecord> records = new HashMap<>();

    public ArtilleryBatterySavedData() {}

    public static ArtilleryBatterySavedData get(ServerLevel level) {
        return level.getServer().overworld().getDataStorage()
                .computeIfAbsent(ArtilleryBatterySavedData::load, ArtilleryBatterySavedData::new, NAME);
    }

    private static ArtilleryBatterySavedData load(CompoundTag tag) {
        ArtilleryBatterySavedData data = new ArtilleryBatterySavedData();
        ListTag list = tag.getList("batteries", Tag.TAG_COMPOUND);
        for (int i = 0; i < list.size(); i++) {
            CompoundTag c = list.getCompound(i);
            if (!c.hasUUID("unit") || !c.hasUUID("owner")) continue;
            String role = c.getString("role");
            double minR = c.contains("minR") ? c.getDouble("minR")
                    : ("ARTY".equals(role) ? 55.0D : 28.0D);
            int caps = c.contains("caps") ? c.getInt("caps") : defaultCapsForRole(role);
            BatteryRecord rec = new BatteryRecord(
                    c.getUUID("unit"),
                    c.getUUID("owner"),
                    c.getString("dim"),
                    BlockPos.of(c.getLong("pos")),
                    role,
                    c.getString("name"),
                    minR,
                    c.getDouble("maxR"),
                    c.getInt("ammo"),
                    caps);
            data.records.put(rec.unitUuid(), rec);
        }
        return data;
    }

    @Override
    public CompoundTag save(CompoundTag tag) {
        ListTag list = new ListTag();
        for (BatteryRecord rec : this.records.values()) {
            CompoundTag c = new CompoundTag();
            c.putUUID("unit", rec.unitUuid());
            c.putUUID("owner", rec.ownerUuid());
            c.putString("dim", rec.dimension());
            c.putLong("pos", rec.pos().asLong());
            c.putString("role", rec.roleTag());
            c.putString("name", rec.name());
            c.putDouble("minR", rec.minRange());
            c.putDouble("maxR", rec.maxRange());
            c.putInt("ammo", rec.lastAmmo());
            c.putInt("caps", rec.capabilities());
            list.add(c);
        }
        tag.put("batteries", list);
        return tag;
    }

    public synchronized void upsert(BatteryRecord rec) {
        BatteryRecord prev = this.records.get(rec.unitUuid());
        if (rec.equals(prev)) return;
        this.records.put(rec.unitUuid(), rec);
        setDirty();
    }

    public synchronized void remove(UUID unitUuid) {
        if (this.records.remove(unitUuid) != null) {
            setDirty();
        }
    }

    @Nullable
    public synchronized BatteryRecord get(UUID unitUuid) {
        return this.records.get(unitUuid);
    }

    public synchronized List<BatteryRecord> forOwnerInDim(UUID ownerUuid, String dimension) {
        List<BatteryRecord> out = new ArrayList<>();
        for (BatteryRecord rec : this.records.values()) {
            if (ownerUuid.equals(rec.ownerUuid()) && dimension.equals(rec.dimension())) {
                out.add(rec);
            }
        }
        return out;
    }

    public static int defaultCapsForRole(String role) {
        return switch (role) {
            case "MORTAR" -> com.poseidon.sem_classsystem.network.PacketOpenArtilleryRadio.CAP_SHELL_HE
                    | com.poseidon.sem_classsystem.network.PacketOpenArtilleryRadio.CAP_SHELL_WP
                    | com.poseidon.sem_classsystem.network.PacketOpenArtilleryRadio.CAP_ARC
                    | com.poseidon.sem_classsystem.network.PacketOpenArtilleryRadio.CAP_PATTERN
                    | com.poseidon.sem_classsystem.network.PacketOpenArtilleryRadio.CAP_SALVO;
            case "TYPE-63" -> com.poseidon.sem_classsystem.network.PacketOpenArtilleryRadio.CAP_SHELL_HE
                    | com.poseidon.sem_classsystem.network.PacketOpenArtilleryRadio.CAP_SHELL_AP
                    | com.poseidon.sem_classsystem.network.PacketOpenArtilleryRadio.CAP_SHELL_CM
                    | com.poseidon.sem_classsystem.network.PacketOpenArtilleryRadio.CAP_ARC
                    | com.poseidon.sem_classsystem.network.PacketOpenArtilleryRadio.CAP_PATTERN
                    | com.poseidon.sem_classsystem.network.PacketOpenArtilleryRadio.CAP_SALVO;
            case "CAS" -> com.poseidon.sem_classsystem.network.PacketOpenArtilleryRadio.CAP_SALVO
                    | com.poseidon.sem_classsystem.network.PacketOpenArtilleryRadio.CAP_AIR_GUN
                    | com.poseidon.sem_classsystem.network.PacketOpenArtilleryRadio.CAP_AIR_ROCKET
                    | com.poseidon.sem_classsystem.network.PacketOpenArtilleryRadio.CAP_AIR_BOMB
                    | com.poseidon.sem_classsystem.network.PacketOpenArtilleryRadio.CAP_AIR_MISSILE;
            case "UCAV" -> com.poseidon.sem_classsystem.network.PacketOpenArtilleryRadio.CAP_SALVO
                    | com.poseidon.sem_classsystem.network.PacketOpenArtilleryRadio.CAP_AIR_BOMB
                    | com.poseidon.sem_classsystem.network.PacketOpenArtilleryRadio.CAP_AIR_MISSILE;
            case "GUNSHIP" -> com.poseidon.sem_classsystem.network.PacketOpenArtilleryRadio.CAP_PATTERN
                    | com.poseidon.sem_classsystem.network.PacketOpenArtilleryRadio.CAP_SALVO;
            case "SSBN" -> com.poseidon.sem_classsystem.network.PacketOpenArtilleryRadio.CAP_PATTERN
                    | com.poseidon.sem_classsystem.network.PacketOpenArtilleryRadio.CAP_SALVO;
            case "AIRDROP" -> 0;
            default -> com.poseidon.sem_classsystem.network.PacketOpenArtilleryRadio.CAP_ARC
                    | com.poseidon.sem_classsystem.network.PacketOpenArtilleryRadio.CAP_PATTERN
                    | com.poseidon.sem_classsystem.network.PacketOpenArtilleryRadio.CAP_SALVO;
        };
    }
}
