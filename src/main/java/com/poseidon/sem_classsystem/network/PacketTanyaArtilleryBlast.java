package com.poseidon.sem_classsystem.network;

import com.poseidon.sem_classsystem.client.ClientPacketHooks;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.fml.DistExecutor;
import net.minecraftforge.network.NetworkEvent;

import java.util.function.Supplier;

// Server -> Client packet: spawns the 3D cyan-emerald runic impact mandala
// and shockwave dome where an Explosion Formula bullet detonated.
public record PacketTanyaArtilleryBlast(
        double x,
        double y,
        double z,
        float radius
) {

    public static void encode(PacketTanyaArtilleryBlast msg, FriendlyByteBuf buf) {
        buf.writeDouble(msg.x);
        buf.writeDouble(msg.y);
        buf.writeDouble(msg.z);
        buf.writeFloat(msg.radius);
    }

    public static PacketTanyaArtilleryBlast decode(FriendlyByteBuf buf) {
        return new PacketTanyaArtilleryBlast(
                buf.readDouble(),
                buf.readDouble(),
                buf.readDouble(),
                Math.max(1.0F, Math.min(160.0F, buf.readFloat()))
        );
    }

    public static void handle(PacketTanyaArtilleryBlast msg, Supplier<NetworkEvent.Context> ctxSupplier) {
        NetworkEvent.Context ctx = ctxSupplier.get();
        ctx.enqueueWork(() -> DistExecutor.unsafeRunWhenOn(Dist.CLIENT,
                () -> () -> ClientPacketHooks.onTanyaArtilleryBlast(msg)));
        ctx.setPacketHandled(true);
    }
}
