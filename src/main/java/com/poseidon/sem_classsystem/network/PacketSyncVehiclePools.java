package com.poseidon.sem_classsystem.network;

import com.poseidon.sem_classsystem.map.VehicleCatalogEntry;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.fml.DistExecutor;
import net.minecraftforge.network.NetworkEvent;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Supplier;

// Server -> Client snapshot of the current world's vehicle spawn pools, role override lists,
// edit permission flag, and installed vehicle catalog for TabletScreen "5 POOLS".
public class PacketSyncVehiclePools {

    private static final int MAX_MAP = 32;
    private static final int MAX_IDS = 512;
    private static final int MAX_CATALOG = 2048;

    private final boolean canEdit;
    private final Map<String, List<String>> spawnPools;
    private final Map<String, List<String>> roleLists;
    private final List<VehicleCatalogEntry> catalog;

    public PacketSyncVehiclePools(boolean canEdit,
                                  Map<String, List<String>> spawnPools,
                                  Map<String, List<String>> roleLists,
                                  List<VehicleCatalogEntry> catalog) {
        this.canEdit = canEdit;
        this.spawnPools = spawnPools;
        this.roleLists = roleLists;
        this.catalog = catalog;
    }

    public boolean canEdit() {
        return this.canEdit;
    }

    public Map<String, List<String>> spawnPools() {
        return this.spawnPools;
    }

    public Map<String, List<String>> roleLists() {
        return this.roleLists;
    }

    public List<VehicleCatalogEntry> catalog() {
        return this.catalog;
    }

    private static void writeMap(FriendlyByteBuf buf, Map<String, List<String>> map) {
        int mCount = Math.min(map.size(), MAX_MAP);
        buf.writeVarInt(mCount);
        int wrote = 0;
        for (Map.Entry<String, List<String>> e : map.entrySet()) {
            if (wrote++ >= mCount) break;
            buf.writeUtf(e.getKey(), 48);
            List<String> list = e.getValue();
            int lCount = Math.min(list.size(), MAX_IDS);
            buf.writeVarInt(lCount);
            for (int i = 0; i < lCount; i++) {
                buf.writeUtf(list.get(i), 96);
            }
        }
    }

    private static Map<String, List<String>> readMap(FriendlyByteBuf buf, String tag) {
        int mCount = buf.readVarInt();
        if (mCount < 0 || mCount > MAX_MAP) {
            throw new io.netty.handler.codec.DecoderException(tag + " map count " + mCount);
        }
        Map<String, List<String>> map = new LinkedHashMap<>(mCount);
        for (int i = 0; i < mCount; i++) {
            String key = buf.readUtf(48);
            int lCount = buf.readVarInt();
            if (lCount < 0 || lCount > MAX_IDS) {
                throw new io.netty.handler.codec.DecoderException(tag + " list count " + lCount);
            }
            List<String> list = new ArrayList<>(lCount);
            for (int j = 0; j < lCount; j++) {
                list.add(buf.readUtf(96));
            }
            map.put(key, list);
        }
        return map;
    }

    public static void encode(PacketSyncVehiclePools msg, FriendlyByteBuf buf) {
        buf.writeBoolean(msg.canEdit);
        writeMap(buf, msg.spawnPools);
        writeMap(buf, msg.roleLists);
        int cCount = Math.min(msg.catalog.size(), MAX_CATALOG);
        buf.writeVarInt(cCount);
        for (int i = 0; i < cCount; i++) {
            VehicleCatalogEntry entry = msg.catalog.get(i);
            buf.writeUtf(entry.id(), 96);
            buf.writeUtf(entry.name(), 96);
            buf.writeUtf(entry.category(), 24);
            buf.writeUtf(entry.autoRole(), 24);
        }
    }

    public static PacketSyncVehiclePools decode(FriendlyByteBuf buf) {
        boolean canEdit = buf.readBoolean();
        Map<String, List<String>> sp = readMap(buf, "spawnPools");
        Map<String, List<String>> rl = readMap(buf, "roleLists");
        int cCount = buf.readVarInt();
        if (cCount < 0 || cCount > MAX_CATALOG) {
            throw new io.netty.handler.codec.DecoderException("catalog count " + cCount);
        }
        List<VehicleCatalogEntry> cat = new ArrayList<>(cCount);
        for (int i = 0; i < cCount; i++) {
            cat.add(new VehicleCatalogEntry(
                    buf.readUtf(96), buf.readUtf(96), buf.readUtf(24), buf.readUtf(24)));
        }
        return new PacketSyncVehiclePools(canEdit, sp, rl, cat);
    }

    public static void handle(PacketSyncVehiclePools msg, Supplier<NetworkEvent.Context> ctx) {
        ctx.get().enqueueWork(() -> DistExecutor.unsafeRunWhenOn(Dist.CLIENT,
                () -> () -> com.poseidon.sem_classsystem.client.ClientPacketHooks.onVehiclePools(msg)));
        ctx.get().setPacketHandled(true);
    }
}
