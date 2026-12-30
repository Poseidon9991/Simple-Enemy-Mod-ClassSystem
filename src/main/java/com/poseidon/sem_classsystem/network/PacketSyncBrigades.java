package com.poseidon.sem_classsystem.network;

import com.poseidon.sem_classsystem.world.BrigadeSavedData;
import io.netty.handler.codec.DecoderException;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.fml.DistExecutor;
import net.minecraftforge.network.NetworkEvent;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Supplier;

// Server -> Client snapshot of the viewing player's Brigade -> Squad hierarchy
// plus persistent UUID-keyed RTS control groups (slots 1..9).
public class PacketSyncBrigades {

    private static final int MAX_ENTRIES = 64;

    private final List<BrigadeSavedData.BrigadeEntry> brigades;
    private final List<BrigadeSavedData.SquadEntry> squads;
    private final Map<Integer, List<UUID>> controlGroups;

    public PacketSyncBrigades(List<BrigadeSavedData.BrigadeEntry> brigades,
                              List<BrigadeSavedData.SquadEntry> squads,
                              Map<Integer, List<UUID>> controlGroups) {
        this.brigades = brigades;
        this.squads = squads;
        this.controlGroups = controlGroups != null ? controlGroups : Map.of();
    }

    public List<BrigadeSavedData.BrigadeEntry> brigades() {
        return this.brigades;
    }

    public List<BrigadeSavedData.SquadEntry> squads() {
        return this.squads;
    }

    public Map<Integer, List<UUID>> controlGroups() {
        return this.controlGroups;
    }

    public static void encode(PacketSyncBrigades msg, FriendlyByteBuf buf) {
        buf.writeVarInt(msg.brigades.size());
        for (BrigadeSavedData.BrigadeEntry b : msg.brigades) {
            buf.writeUtf(b.id(), BrigadeSavedData.MAX_BRIGADE_NAME);
            buf.writeUtf(b.name(), BrigadeSavedData.MAX_BRIGADE_NAME);
            buf.writeInt(b.colorRgb());
        }
        buf.writeVarInt(msg.squads.size());
        for (BrigadeSavedData.SquadEntry s : msg.squads) {
            buf.writeUtf(s.id(), BrigadeSavedData.MAX_SQUAD_NAME);
            buf.writeUtf(s.name(), BrigadeSavedData.MAX_SQUAD_NAME);
            buf.writeUtf(s.brigadeId(), BrigadeSavedData.MAX_BRIGADE_NAME);
            buf.writeInt(s.colorRgb());
            buf.writeBoolean(s.leaderUuid() != null);
            if (s.leaderUuid() != null) {
                buf.writeUUID(s.leaderUuid());
            }
        }
        buf.writeByte(msg.controlGroups.size());
        for (Map.Entry<Integer, List<UUID>> ge : msg.controlGroups.entrySet()) {
            buf.writeByte(ge.getKey());
            List<UUID> list = ge.getValue();
            int len = Math.min(list.size(), BrigadeSavedData.MAX_CONTROL_GROUP_UNITS);
            buf.writeVarInt(len);
            for (int i = 0; i < len; i++) {
                buf.writeUUID(list.get(i));
            }
        }
    }

    public static PacketSyncBrigades decode(FriendlyByteBuf buf) {
        int bCount = buf.readVarInt();
        if (bCount < 0 || bCount > MAX_ENTRIES) {
            throw new DecoderException("brigade count " + bCount);
        }
        List<BrigadeSavedData.BrigadeEntry> brigades = new ArrayList<>(bCount);
        for (int i = 0; i < bCount; i++) {
            brigades.add(new BrigadeSavedData.BrigadeEntry(
                    buf.readUtf(BrigadeSavedData.MAX_BRIGADE_NAME),
                    buf.readUtf(BrigadeSavedData.MAX_BRIGADE_NAME),
                    buf.readInt() & 0x00FFFFFF));
        }
        int sCount = buf.readVarInt();
        if (sCount < 0 || sCount > MAX_ENTRIES) {
            throw new DecoderException("squad count " + sCount);
        }
        List<BrigadeSavedData.SquadEntry> squads = new ArrayList<>(sCount);
        for (int i = 0; i < sCount; i++) {
            String id = buf.readUtf(BrigadeSavedData.MAX_SQUAD_NAME);
            String name = buf.readUtf(BrigadeSavedData.MAX_SQUAD_NAME);
            String brigadeId = buf.readUtf(BrigadeSavedData.MAX_BRIGADE_NAME);
            int color = buf.readInt() & 0x00FFFFFF;
            UUID leader = buf.readBoolean() ? buf.readUUID() : null;
            squads.add(new BrigadeSavedData.SquadEntry(id, name, brigadeId, color, leader));
        }
        int gCount = buf.readByte();
        if (gCount < 0 || gCount > 9) {
            throw new DecoderException("control group count " + gCount);
        }
        Map<Integer, List<UUID>> controlGroups = new LinkedHashMap<>();
        for (int i = 0; i < gCount; i++) {
            int slot = buf.readByte();
            if (slot < 1 || slot > 9) {
                throw new DecoderException("control group slot " + slot);
            }
            int len = buf.readVarInt();
            if (len < 0 || len > BrigadeSavedData.MAX_CONTROL_GROUP_UNITS) {
                throw new DecoderException("control group unit count " + len);
            }
            List<UUID> uuids = new ArrayList<>(len);
            for (int j = 0; j < len; j++) {
                uuids.add(buf.readUUID());
            }
            controlGroups.put(slot, uuids);
        }
        return new PacketSyncBrigades(brigades, squads, controlGroups);
    }

    public static void handle(PacketSyncBrigades msg, Supplier<NetworkEvent.Context> ctx) {
        ctx.get().enqueueWork(() -> DistExecutor.unsafeRunWhenOn(Dist.CLIENT,
                () -> () -> com.poseidon.sem_classsystem.client.ClientPacketHooks.onBrigades(msg)));
        ctx.get().setPacketHandled(true);
    }
}
