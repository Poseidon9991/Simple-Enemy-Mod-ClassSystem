package com.poseidon.sem_classsystem.network;

import com.poseidon.sem_classsystem.client.ClientPacketHooks;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.fml.DistExecutor;
import net.minecraftforge.network.NetworkEvent;

import java.util.function.Supplier;

// Server -> Client packet: spawns a crisp 3D optical flash streak/pulse
// (no particle clouds) for Mana-Infused and Explosion Formula shots.
public record PacketTanyaSpellFlash(
        int shooterId,
        double sx,
        double sy,
        double sz,
        double ex,
        double ey,
        double ez,
        boolean artillery,
        boolean impactOnly
) {

    public static void encode(PacketTanyaSpellFlash msg, FriendlyByteBuf buf) {
        buf.writeVarInt(msg.shooterId);
        buf.writeDouble(msg.sx);
        buf.writeDouble(msg.sy);
        buf.writeDouble(msg.sz);
        buf.writeDouble(msg.ex);
        buf.writeDouble(msg.ey);
        buf.writeDouble(msg.ez);
        buf.writeBoolean(msg.artillery);
        buf.writeBoolean(msg.impactOnly);
    }

    public static PacketTanyaSpellFlash decode(FriendlyByteBuf buf) {
        return new PacketTanyaSpellFlash(
                buf.readVarInt(),
                buf.readDouble(),
                buf.readDouble(),
                buf.readDouble(),
                buf.readDouble(),
                buf.readDouble(),
                buf.readDouble(),
                buf.readBoolean(),
                buf.readBoolean()
        );
    }

    public static void handle(PacketTanyaSpellFlash msg, Supplier<NetworkEvent.Context> ctxSupplier) {
        NetworkEvent.Context ctx = ctxSupplier.get();
        ctx.enqueueWork(() -> DistExecutor.unsafeRunWhenOn(Dist.CLIENT,
                () -> () -> ClientPacketHooks.onTanyaSpellFlash(msg)));
        ctx.setPacketHandled(true);
    }
}
