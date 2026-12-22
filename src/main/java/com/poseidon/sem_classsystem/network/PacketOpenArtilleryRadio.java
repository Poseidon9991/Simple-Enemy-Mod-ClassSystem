package com.poseidon.sem_classsystem.network;

import net.minecraft.network.FriendlyByteBuf;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.fml.DistExecutor;
import net.minecraftforge.network.NetworkEvent;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Supplier;

// Server -> Client list of owned artillery/mortar batteries in range for ArtilleryRadioScreen.
public class PacketOpenArtilleryRadio {

    private static final int MAX_ENTRIES = 128;

    public record BatteryEntry(
            int unitId,
            java.util.UUID unitUuid,
            String roleTag,    // "ARTY", "TYPE-63", "MORTAR"
            String name,
            double distance,
            double maxRange,
            int ammoCount,     // -1 = infinite, 0 = empty, >0 = total rounds
            int loadedRounds,  // -1 = sleeping / unloaded chunk, 0+ = rounds currently chambered/in-tube
            int magCapacity,   // magazine/pod/barrel/tube capacity
            boolean readyToFire
    ) {}

    private final List<BatteryEntry> entries;
    private final int currentSelectedId;
    @javax.annotation.Nullable
    private final java.util.UUID currentSelectedUuid;
    private final int salvoCount;
    private final int shellMode;
    private final int arcMode;
    private final int patternMode;
    private final com.poseidon.sem_classsystem.item.ArtilleryRadioItem.CoordSlot lastCoord;
    private final com.poseidon.sem_classsystem.item.ArtilleryRadioItem.CoordSlot[] presets;

    public PacketOpenArtilleryRadio(List<BatteryEntry> entries, int currentSelectedId,
                                    @javax.annotation.Nullable java.util.UUID currentSelectedUuid,
                                    int salvoCount, int shellMode, int arcMode, int patternMode,
                                    com.poseidon.sem_classsystem.item.ArtilleryRadioItem.CoordSlot lastCoord,
                                    com.poseidon.sem_classsystem.item.ArtilleryRadioItem.CoordSlot[] presets) {
        this.entries = entries;
        this.currentSelectedId = currentSelectedId;
        this.currentSelectedUuid = currentSelectedUuid;
        this.salvoCount = Math.max(0, Math.min(999, salvoCount));
        this.shellMode = shellMode;
        this.arcMode = arcMode;
        this.patternMode = patternMode;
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

    public int currentSelectedId() {
        return this.currentSelectedId;
    }

    @javax.annotation.Nullable
    public java.util.UUID currentSelectedUuid() {
        return this.currentSelectedUuid;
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
        }
        buf.writeVarInt(msg.currentSelectedId);
        buf.writeBoolean(msg.currentSelectedUuid != null);
        if (msg.currentSelectedUuid != null) {
            buf.writeUUID(msg.currentSelectedUuid);
        }
        buf.writeVarInt(msg.salvoCount);
        buf.writeByte(msg.shellMode);
        buf.writeByte(msg.arcMode);
        buf.writeByte(msg.patternMode);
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
                    buf.readBoolean()));
        }
        int curId = buf.readVarInt();
        java.util.UUID curUuid = buf.readBoolean() ? buf.readUUID() : null;
        int salvo = buf.readVarInt();
        int shell = buf.readByte();
        int arc = buf.readByte();
        int pat = buf.readByte();
        var last = readCoord(buf);
        var presets = new com.poseidon.sem_classsystem.item.ArtilleryRadioItem.CoordSlot[com.poseidon.sem_classsystem.item.ArtilleryRadioItem.PRESET_COUNT];
        for (int i = 0; i < presets.length; i++) {
            presets[i] = readCoord(buf);
        }
        return new PacketOpenArtilleryRadio(list, curId, curUuid, salvo, shell, arc, pat, last, presets);
    }

    public static void handle(PacketOpenArtilleryRadio msg, Supplier<NetworkEvent.Context> ctx) {
        ctx.get().enqueueWork(() -> DistExecutor.unsafeRunWhenOn(Dist.CLIENT,
                () -> () -> com.poseidon.sem_classsystem.client.ClientPacketHooks.openArtilleryRadio(msg)));
        ctx.get().setPacketHandled(true);
    }
}
