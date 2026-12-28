package com.poseidon.sem_classsystem.network;

import net.minecraft.network.FriendlyByteBuf;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.fml.DistExecutor;
import net.minecraftforge.network.NetworkEvent;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.function.Supplier;

// Server -> Client list of owned artillery/mortar/air batteries and lockable targets for ArtilleryRadioScreen.
public class PacketOpenArtilleryRadio {

    private static final int MAX_ENTRIES = 128;
    private static final int MAX_TARGETS = 64;

    public static final int CAP_SHELL_HE    = 1 << 0;
    public static final int CAP_SHELL_AP    = 1 << 1;
    public static final int CAP_SHELL_CM    = 1 << 2;
    public static final int CAP_SHELL_WP    = 1 << 3;
    public static final int CAP_ARC         = 1 << 4;
    public static final int CAP_PATTERN     = 1 << 5;
    public static final int CAP_SALVO       = 1 << 6;
    public static final int CAP_AIR_GUN     = 1 << 7;
    public static final int CAP_AIR_ROCKET  = 1 << 8;
    public static final int CAP_AIR_BOMB    = 1 << 9;
    public static final int CAP_AIR_MISSILE = 1 << 10;

    public static final int CAP_ANY_SHELL = CAP_SHELL_HE | CAP_SHELL_AP | CAP_SHELL_CM | CAP_SHELL_WP;
    public static final int CAP_ANY_AIR_WEAPON = CAP_AIR_GUN | CAP_AIR_ROCKET | CAP_AIR_BOMB | CAP_AIR_MISSILE;

    public record BatteryEntry(
            int unitId,
            UUID unitUuid,
            String roleTag,    // "ARTY", "TYPE-63", "MORTAR", "CAS", "GUNSHIP", "AIRDROP", "UCAV"
            String name,
            double distance,
            double maxRange,
            int ammoCount,     // -1 = infinite, 0 = empty, >0 = total rounds
            int loadedRounds,  // -1 = sleeping / unloaded chunk, 0+ = rounds currently chambered/in-tube
            int magCapacity,   // magazine/pod/barrel/tube capacity
            boolean readyToFire,
            int capabilities
    ) {}

    public record TargetEntry(
            int entityId,
            UUID entityUuid,
            String tag,        // "AIR", "HELI", "VEH", "ARTY", "AA", "UNIT"
            String name,
            int x,
            int y,
            int z,
            double distance,
            boolean allied
    ) {}

    private final List<BatteryEntry> entries;
    private final List<TargetEntry> targets;
    private final int currentSelectedId;
    @javax.annotation.Nullable
    private final UUID currentSelectedUuid;
    private final List<UUID> selectedUuids;
    private final int salvoCount;
    private final int shellMode;
    private final int arcMode;
    private final int patternMode;
    private final int airWeaponMode;
    private final com.poseidon.sem_classsystem.item.ArtilleryRadioItem.CoordSlot lastCoord;
    private final com.poseidon.sem_classsystem.item.ArtilleryRadioItem.CoordSlot[] presets;

    public PacketOpenArtilleryRadio(List<BatteryEntry> entries, List<TargetEntry> targets,
                                    int currentSelectedId,
                                    @javax.annotation.Nullable UUID currentSelectedUuid,
                                    List<UUID> selectedUuids,
                                    int salvoCount, int shellMode, int arcMode, int patternMode,
                                    int airWeaponMode,
                                    com.poseidon.sem_classsystem.item.ArtilleryRadioItem.CoordSlot lastCoord,
                                    com.poseidon.sem_classsystem.item.ArtilleryRadioItem.CoordSlot[] presets) {
        this.entries = entries != null ? entries : List.of();
        this.targets = targets != null ? targets : List.of();
        this.currentSelectedId = currentSelectedId;
        this.currentSelectedUuid = currentSelectedUuid;
        this.selectedUuids = selectedUuids != null ? List.copyOf(selectedUuids) : List.of();
        this.salvoCount = Math.max(0, Math.min(999, salvoCount));
        this.shellMode = shellMode;
        this.arcMode = arcMode;
        this.patternMode = patternMode;
        this.airWeaponMode = airWeaponMode;
        this.lastCoord = lastCoord != null ? lastCoord : com.poseidon.sem_classsystem.item.ArtilleryRadioItem.CoordSlot.EMPTY;
        this.presets = new com.poseidon.sem_classsystem.item.ArtilleryRadioItem.CoordSlot[com.poseidon.sem_classsystem.item.ArtilleryRadioItem.PRESET_COUNT];
        for (int i = 0; i < this.presets.length; i++) {
            this.presets[i] = (presets != null && i < presets.length && presets[i] != null)
                    ? presets[i]
                    : com.poseidon.sem_classsystem.item.ArtilleryRadioItem.CoordSlot.EMPTY;
        }
    }

    public List<BatteryEntry> entries() {
        return this.entries;
    }

    public List<TargetEntry> targets() {
        return this.targets;
    }

    public int currentSelectedId() {
        return this.currentSelectedId;
    }

    @javax.annotation.Nullable
    public UUID currentSelectedUuid() {
        return this.currentSelectedUuid;
    }

    public List<UUID> selectedUuids() {
        return this.selectedUuids;
    }

    public int salvoCount() {
        return this.salvoCount;
    }

    public int shellMode() {
        return this.shellMode;
    }

    public int arcMode() {
        return this.arcMode;
    }

    public int patternMode() {
        return this.patternMode;
    }

    public int airWeaponMode() {
        return this.airWeaponMode;
    }

    public com.poseidon.sem_classsystem.item.ArtilleryRadioItem.CoordSlot lastCoord() {
        return this.lastCoord;
    }

    public com.poseidon.sem_classsystem.item.ArtilleryRadioItem.CoordSlot[] presets() {
        return this.presets;
    }

    private static void writeCoord(FriendlyByteBuf buf, com.poseidon.sem_classsystem.item.ArtilleryRadioItem.CoordSlot c) {
        buf.writeBoolean(c.set());
        if (c.set()) {
            buf.writeInt(c.x());
            buf.writeInt(c.y());
            buf.writeInt(c.z());
            buf.writeBoolean(c.autoY());
        }
    }

    private static com.poseidon.sem_classsystem.item.ArtilleryRadioItem.CoordSlot readCoord(FriendlyByteBuf buf) {
        if (!buf.readBoolean()) return com.poseidon.sem_classsystem.item.ArtilleryRadioItem.CoordSlot.EMPTY;
        return new com.poseidon.sem_classsystem.item.ArtilleryRadioItem.CoordSlot(
                true, buf.readInt(), buf.readInt(), buf.readInt(), buf.readBoolean());
    }

    public static void encode(PacketOpenArtilleryRadio msg, FriendlyByteBuf buf) {
        int count = Math.min(msg.entries.size(), MAX_ENTRIES);
        buf.writeVarInt(count);
        for (int i = 0; i < count; i++) {
            BatteryEntry e = msg.entries.get(i);
            buf.writeVarInt(e.unitId());
            buf.writeUUID(e.unitUuid());
            buf.writeUtf(e.roleTag(), 16);
            buf.writeUtf(e.name(), 48);
            buf.writeDouble(e.distance());
            buf.writeDouble(e.maxRange());
            buf.writeVarInt(e.ammoCount());
            buf.writeVarInt(e.loadedRounds());
            buf.writeVarInt(e.magCapacity());
            buf.writeBoolean(e.readyToFire());
            buf.writeVarInt(e.capabilities());
        }
        int tCount = Math.min(msg.targets.size(), MAX_TARGETS);
        buf.writeVarInt(tCount);
        for (int i = 0; i < tCount; i++) {
            TargetEntry t = msg.targets.get(i);
            buf.writeVarInt(t.entityId());
            buf.writeUUID(t.entityUuid());
            buf.writeUtf(t.tag(), 12);
            buf.writeUtf(t.name(), 48);
            buf.writeInt(t.x());
            buf.writeInt(t.y());
            buf.writeInt(t.z());
            buf.writeDouble(t.distance());
            buf.writeBoolean(t.allied());
        }
        buf.writeVarInt(msg.currentSelectedId);
        buf.writeBoolean(msg.currentSelectedUuid != null);
        if (msg.currentSelectedUuid != null) {
            buf.writeUUID(msg.currentSelectedUuid);
        }
        int sCount = Math.min(msg.selectedUuids.size(), MAX_ENTRIES);
        buf.writeVarInt(sCount);
        for (int i = 0; i < sCount; i++) {
            buf.writeUUID(msg.selectedUuids.get(i));
        }
        buf.writeVarInt(msg.salvoCount);
        buf.writeByte(msg.shellMode);
        buf.writeByte(msg.arcMode);
        buf.writeByte(msg.patternMode);
        buf.writeByte(msg.airWeaponMode);
        writeCoord(buf, msg.lastCoord);
        for (int i = 0; i < com.poseidon.sem_classsystem.item.ArtilleryRadioItem.PRESET_COUNT; i++) {
            writeCoord(buf, msg.presets[i]);
        }
    }

    public static PacketOpenArtilleryRadio decode(FriendlyByteBuf buf) {
        int count = buf.readVarInt();
        if (count < 0 || count > MAX_ENTRIES) {
            throw new io.netty.handler.codec.DecoderException("artillery battery count " + count);
        }
        List<BatteryEntry> list = new ArrayList<>(count);
        for (int i = 0; i < count; i++) {
            list.add(new BatteryEntry(
                    buf.readVarInt(),
                    buf.readUUID(),
                    buf.readUtf(16),
                    buf.readUtf(48),
                    buf.readDouble(),
                    buf.readDouble(),
                    buf.readVarInt(),
                    buf.readVarInt(),
                    buf.readVarInt(),
                    buf.readBoolean(),
                    buf.readVarInt()));
        }
        int tCount = buf.readVarInt();
        if (tCount < 0 || tCount > MAX_TARGETS) {
            throw new io.netty.handler.codec.DecoderException("artillery target count " + tCount);
        }
        List<TargetEntry> targets = new ArrayList<>(tCount);
        for (int i = 0; i < tCount; i++) {
            targets.add(new TargetEntry(
                    buf.readVarInt(),
                    buf.readUUID(),
                    buf.readUtf(12),
                    buf.readUtf(48),
                    buf.readInt(),
                    buf.readInt(),
                    buf.readInt(),
                    buf.readDouble(),
                    buf.readBoolean()));
        }
        int curId = buf.readVarInt();
        UUID curUuid = buf.readBoolean() ? buf.readUUID() : null;
        int sCount = buf.readVarInt();
        if (sCount < 0 || sCount > MAX_ENTRIES) {
            throw new io.netty.handler.codec.DecoderException("artillery selected count " + sCount);
        }
        List<UUID> selUuids = new ArrayList<>(sCount);
        for (int i = 0; i < sCount; i++) {
            selUuids.add(buf.readUUID());
        }
        int salvo = buf.readVarInt();
        int shell = buf.readByte();
        int arc = buf.readByte();
        int pat = buf.readByte();
        int airWpn = buf.readByte();
        var last = readCoord(buf);
        var presets = new com.poseidon.sem_classsystem.item.ArtilleryRadioItem.CoordSlot[com.poseidon.sem_classsystem.item.ArtilleryRadioItem.PRESET_COUNT];
        for (int i = 0; i < presets.length; i++) {
            presets[i] = readCoord(buf);
        }
        return new PacketOpenArtilleryRadio(list, targets, curId, curUuid, selUuids,
                salvo, shell, arc, pat, airWpn, last, presets);
    }

    public static void handle(PacketOpenArtilleryRadio msg, Supplier<NetworkEvent.Context> ctx) {
        ctx.get().enqueueWork(() -> DistExecutor.unsafeRunWhenOn(Dist.CLIENT,
                () -> () -> com.poseidon.sem_classsystem.client.ClientPacketHooks.openArtilleryRadio(msg)));
        ctx.get().setPacketHandled(true);
    }
}
