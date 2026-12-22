package com.poseidon.sem_classsystem.network;

import com.poseidon.sem_classsystem.client.ClientPacketHooks;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.fml.DistExecutor;
import net.minecraftforge.network.NetworkEvent;

import java.util.function.Supplier;

// Server -> Client packet: notifies clients of the exact normalized impact direction
// on an entity's Type-95 Mana Barrier so only the hit sector illuminates.
public record PacketTanyaBarrierHit(
        int entityId,
        float dirX,
        float dirY,
        float dirZ,
        float intensity
) {

    public static void encode(PacketTanyaBarrierHit msg, FriendlyByteBuf buf) {
        buf.writeInt(msg.entityId);
        buf.writeFloat(msg.dirX);
        buf.writeFloat(msg.dirY);
        buf.writeFloat(msg.dirZ);
        buf.writeFloat(msg.intensity);
    }

    public static PacketTanyaBarrierHit decode(FriendlyByteBuf buf) {
        int entityId = buf.readInt();
        float dirX = buf.readFloat();
        float dirY = buf.readFloat();
        float dirZ = buf.readFloat();
        float intensity = buf.readFloat();
        return new PacketTanyaBarrierHit(entityId, dirX, dirY, dirZ, intensity);
    }

    public static void handle(PacketTanyaBarrierHit msg, Supplier<NetworkEvent.Context> ctxSupplier) {
        NetworkEvent.Context ctx = ctxSupplier.get();
        ctx.enqueueWork(() -> DistExecutor.unsafeRunWhenOn(Dist.CLIENT,
                () -> () -> ClientPacketHooks.onTanyaBarrierHit(msg)));
        ctx.setPacketHandled(true);
    }
}
