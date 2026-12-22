package com.poseidon.sem_classsystem.network;

import com.poseidon.sem_classsystem.map.VehicleMarker;
import net.minecraft.core.BlockPos;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.fml.DistExecutor;
import net.minecraftforge.network.NetworkEvent;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Supplier;

public class PacketSyncVehicleMarkers {

    private static final int MAX_MARKERS = 2048;
    private static final int MAX_DEPOTS = 512;
    private static final int MAX_CREW = 32;
    private final List<VehicleMarker> markers;
    private final String depotDimension;
    private final List<BlockPos> depotPads;

    public PacketSyncVehicleMarkers(List<VehicleMarker> markers, String depotDimension, List<BlockPos> depotPads) {
        this.markers = markers;
        this.depotDimension = depotDimension != null ? depotDimension : "";
        this.depotPads = depotPads;
    }

    public List<VehicleMarker> markers() {
        return this.markers;
    }

    public String depotDimension() {
        return this.depotDimension;
    }

    public List<BlockPos> depotPads() {
        return this.depotPads;
    }

    public static void encode(PacketSyncVehicleMarkers msg, FriendlyByteBuf buf) {
        int count = Math.min(msg.markers.size(), MAX_MARKERS);
        buf.writeVarInt(count);
        for (int i = 0; i < count; i++) {
            VehicleMarker m = msg.markers.get(i);
            buf.writeVarInt(m.entityId());
            buf.writeDouble(m.x());
            buf.writeDouble(m.y());
            buf.writeDouble(m.z());
            buf.writeUtf(m.dimension(), 64);
            buf.writeUtf(m.roleTag(), 12);
            buf.writeUtf(m.label(), 48);
            buf.writeVarInt(m.crewCount());
            buf.writeVarInt(m.maxCrew());
            buf.writeBoolean(m.isMortar());
            buf.writeFloat(m.hpFrac());
            buf.writeByte(m.crewAllegiance());
            int[] crew = m.ownedCrewIds();
            int cLen = crew != null ? Math.min(crew.length, MAX_CREW) : 0;
            buf.writeVarInt(cLen);
            for (int c = 0; c < cLen; c++) {
                buf.writeVarInt(crew[c]);
            }
            buf.writeFloat(m.maxFireRange());
        }
        buf.writeUtf(msg.depotDimension, 64);
        int dCount = Math.min(msg.depotPads.size(), MAX_DEPOTS);
        buf.writeVarInt(dCount);
        for (int i = 0; i < dCount; i++) {
            buf.writeBlockPos(msg.depotPads.get(i));
        }
    }

    public static PacketSyncVehicleMarkers decode(FriendlyByteBuf buf) {
        int count = buf.readVarInt();
        if (count < 0 || count > MAX_MARKERS) {
            throw new io.netty.handler.codec.DecoderException("vehicle marker count " + count);
        }
        List<VehicleMarker> list = new ArrayList<>(count);
        for (int i = 0; i < count; i++) {
            int entityId = buf.readVarInt();
            double x = buf.readDouble(), y = buf.readDouble(), z = buf.readDouble();
            String dim = buf.readUtf(64);
            String role = buf.readUtf(12);
            String lbl = buf.readUtf(48);
            int crewCount = buf.readVarInt();
            int maxCrew = buf.readVarInt();
            boolean isMortar = buf.readBoolean();
            float hpFrac = buf.readFloat();
            int crewAlleg = buf.readByte();
            int cLen = buf.readVarInt();
            if (cLen < 0 || cLen > MAX_CREW) {
                throw new io.netty.handler.codec.DecoderException("vehicle crew count " + cLen);
            }
            int[] crewIds = new int[cLen];
            for (int c = 0; c < cLen; c++) {
                crewIds[c] = buf.readVarInt();
            }
            float maxFireRange = buf.readFloat();
            list.add(new VehicleMarker(
                    entityId, x, y, z, dim, role, lbl,
                    crewCount, maxCrew, isMortar, hpFrac, crewAlleg, crewIds, maxFireRange));
        }
        String depotDim = buf.readUtf(64);
        int dCount = buf.readVarInt();
        if (dCount < 0 || dCount > MAX_DEPOTS) {
            throw new io.netty.handler.codec.DecoderException("depot count " + dCount);
        }
        List<BlockPos> depots = new ArrayList<>(dCount);
        for (int i = 0; i < dCount; i++) {
            depots.add(buf.readBlockPos());
        }
        return new PacketSyncVehicleMarkers(list, depotDim, depots);
    }

    public static void handle(PacketSyncVehicleMarkers msg, Supplier<NetworkEvent.Context> ctx) {
        ctx.get().enqueueWork(() -> DistExecutor.unsafeRunWhenOn(Dist.CLIENT,
                () -> () -> com.poseidon.sem_classsystem.client.ClientPacketHooks.onVehicleMarkers(msg)));
        ctx.get().setPacketHandled(true);
    }
}
