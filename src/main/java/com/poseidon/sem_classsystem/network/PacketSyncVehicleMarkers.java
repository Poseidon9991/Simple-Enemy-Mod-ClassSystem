package com.poseidon.sem_classsystem.network;

import com.poseidon.sem_classsystem.map.DepotPadMarker;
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
    private final List<DepotPadMarker> depotPads;

    public PacketSyncVehicleMarkers(List<VehicleMarker> markers, String depotDimension, List<DepotPadMarker> depotPads) {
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

    public List<DepotPadMarker> depotPads() {
        return this.depotPads;
    }

    private static String clampUtf(String s, int max) {
        if (s == null) return "";
        return s.length() <= max ? s : s.substring(0, max);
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
            buf.writeUtf(clampUtf(m.dimension(), 64), 64);
            buf.writeUtf(clampUtf(m.roleTag(), 12), 12);
            buf.writeUtf(clampUtf(m.label(), 48), 48);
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
            buf.writeByte(m.fuelPct());
            buf.writeBoolean(m.lowAmmo());
            buf.writeUtf(clampUtf(m.statusTag(), 16), 16);
            buf.writeByte(m.airMode());
            boolean hasTarget = !Double.isNaN(m.targetX()) && !Double.isNaN(m.targetZ());
            buf.writeBoolean(hasTarget);
            if (hasTarget) {
                buf.writeDouble(m.targetX());
                buf.writeDouble(m.targetZ());
            }
            buf.writeBoolean(m.radarLocked());
            buf.writeBoolean(m.radarLinked());
        }
        buf.writeUtf(clampUtf(msg.depotDimension, 64), 64);
        int dCount = Math.min(msg.depotPads.size(), MAX_DEPOTS);
        buf.writeVarInt(dCount);
        for (int i = 0; i < dCount; i++) {
            DepotPadMarker d = msg.depotPads.get(i);
            buf.writeBlockPos(d.pos());
            buf.writeByte(d.kind());
            buf.writeBoolean(d.occupied());
            buf.writeByte(d.fuelPct());
            buf.writeBoolean(d.own());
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
            int fuelPct = buf.readByte();
            boolean lowAmmo = buf.readBoolean();
            String statusTag = buf.readUtf(16);
            int airMode = buf.readByte();
            boolean hasTarget = buf.readBoolean();
            double targetX = hasTarget ? buf.readDouble() : Double.NaN;
            double targetZ = hasTarget ? buf.readDouble() : Double.NaN;
            boolean radarLocked = buf.readBoolean();
            boolean radarLinked = buf.readBoolean();
            list.add(new VehicleMarker(
                    entityId, x, y, z, dim, role, lbl,
                    crewCount, maxCrew, isMortar, hpFrac, crewAlleg, crewIds, maxFireRange,
                    fuelPct, lowAmmo, statusTag, airMode, targetX, targetZ, radarLocked, radarLinked));
        }
        String depotDim = buf.readUtf(64);
        int dCount = buf.readVarInt();
        if (dCount < 0 || dCount > MAX_DEPOTS) {
            throw new io.netty.handler.codec.DecoderException("depot count " + dCount);
        }
        List<DepotPadMarker> depots = new ArrayList<>(dCount);
        for (int i = 0; i < dCount; i++) {
            BlockPos pos = buf.readBlockPos();
            byte kind = buf.readByte();
            boolean occupied = buf.readBoolean();
            int fuelPct = buf.readByte();
            boolean own = buf.readBoolean();
            depots.add(new DepotPadMarker(pos, kind, occupied, fuelPct, own));
        }
        return new PacketSyncVehicleMarkers(list, depotDim, depots);
    }

    public static void handle(PacketSyncVehicleMarkers msg, Supplier<NetworkEvent.Context> ctx) {
        ctx.get().enqueueWork(() -> DistExecutor.unsafeRunWhenOn(Dist.CLIENT,
                () -> () -> com.poseidon.sem_classsystem.client.ClientPacketHooks.onVehicleMarkers(msg)));
        ctx.get().setPacketHandled(true);
    }
}
