package com.poseidon.sem_classsystem.network;

import com.poseidon.sem_classsystem.compat.sbw.SbwCompat;
import com.poseidon.sem_classsystem.world.WorldVehiclePools;
import net.minecraft.ChatFormatting;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraftforge.network.NetworkEvent;

import java.util.function.Supplier;

// Client -> Server mutation of WorldVehiclePools (spawn pool entries or role override lists).
// Gated server-side to OPs (level 2) on dedicated servers or single-player host.
public class PacketUpdateVehiclePool {

    public enum Op {
        ADD_POOL,
        REMOVE_POOL,
        RESET_POOL,
        SET_ROLE,
        CLEAR_ROLE,
        RESET_ROLE,
        RESET_ALL
    }

    private final Op op;
    private final String slotKey;
    private final String entityId;

    public PacketUpdateVehiclePool(Op op, String slotKey, String entityId) {
        this.op = op;
        this.slotKey = slotKey != null ? slotKey : "";
        this.entityId = entityId != null ? entityId : "";
    }

    public static void encode(PacketUpdateVehiclePool msg, FriendlyByteBuf buf) {
        buf.writeByte(msg.op.ordinal());
        buf.writeUtf(msg.slotKey, 48);
        buf.writeUtf(msg.entityId, 96);
    }

    public static PacketUpdateVehiclePool decode(FriendlyByteBuf buf) {
        int ord = buf.readByte();
        Op[] vals = Op.values();
        Op op = (ord >= 0 && ord < vals.length) ? vals[ord] : Op.ADD_POOL;
        return new PacketUpdateVehiclePool(op, buf.readUtf(48), buf.readUtf(96));
    }

    public static void handle(PacketUpdateVehiclePool msg, Supplier<NetworkEvent.Context> ctx) {
        ctx.get().enqueueWork(() -> {
            ServerPlayer sender = ctx.get().getSender();
            if (sender == null || !(sender.level() instanceof ServerLevel level)) return;
            boolean allowed = sender.hasPermissions(2)
                    || (level.getServer() != null && !level.getServer().isDedicatedServer());
            if (!allowed) {
                sender.displayClientMessage(Component.literal("Requires OP (perm level 2) to edit vehicle pools.")
                        .withStyle(ChatFormatting.RED), true);
                return;
            }
            WorldVehiclePools pools = WorldVehiclePools.get(level);
            switch (msg.op) {
                case ADD_POOL -> pools.addToPool(msg.slotKey, msg.entityId);
                case REMOVE_POOL -> pools.removeFromPool(msg.slotKey, msg.entityId);
                case RESET_POOL -> pools.resetPool(msg.slotKey);
                case SET_ROLE -> pools.setRoleOverride(msg.slotKey, msg.entityId);
                case CLEAR_ROLE -> pools.removeFromRole(msg.slotKey, msg.entityId);
                case RESET_ROLE -> pools.resetRole(msg.slotKey);
                case RESET_ALL -> pools.resetAll();
            }
            SbwCompat.applyWorldRoleOverrides(pools.flatRoleOverrides());
            SbwCompat.clearPoolBags();
            if (level.getServer() != null) {
                for (ServerPlayer sp : level.getServer().getPlayerList().getPlayers()) {
                    SbwCompat.syncVehiclePoolsTo(sp);
                }
            }
        });
        ctx.get().setPacketHandled(true);
    }
}
