package com.poseidon.sem_classsystem.network;

import com.poseidon.sem_classsystem.client.ClientPacketHooks;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.fml.DistExecutor;
import net.minecraftforge.network.NetworkEvent;

import java.util.function.Supplier;

// Server -> Client packet: synchronizes a player's or unit's Type-95 Mana Barrier,
// Spell Sniping toggle, active flight state, Explosion Formula cast/armed state,
// current mana reserve, and barrier impact flash pulse.
public record PacketSyncTanyaState(
        int entityId,
        boolean barrierActive,
        boolean infusionActive,
        boolean flying,
        boolean boostActive,
        int manaTicks,
        int maxManaTicks,
        boolean hitFlash,
        int artilleryCastTicks,
        int artilleryCastMax,
        boolean artilleryArmed,
        int artilleryCooldownTicks
) {

    public static void encode(PacketSyncTanyaState msg, FriendlyByteBuf buf) {
        buf.writeInt(msg.entityId);
        buf.writeBoolean(msg.barrierActive);
        buf.writeBoolean(msg.infusionActive);
        buf.writeBoolean(msg.flying);
        buf.writeBoolean(msg.boostActive);
        buf.writeVarInt(msg.manaTicks);
        buf.writeVarInt(msg.maxManaTicks);
        buf.writeBoolean(msg.hitFlash);
        buf.writeVarInt(msg.artilleryCastTicks);
        buf.writeVarInt(msg.artilleryCastMax);
        buf.writeBoolean(msg.artilleryArmed);
        buf.writeVarInt(msg.artilleryCooldownTicks);
    }

    public static PacketSyncTanyaState decode(FriendlyByteBuf buf) {
        int entityId = buf.readInt();
        boolean barrierActive = buf.readBoolean();
        boolean infusionActive = buf.readBoolean();
        boolean flying = buf.readBoolean();
        boolean boostActive = buf.readBoolean();
        int manaTicks = Math.max(0, buf.readVarInt());
        int maxManaTicks = Math.max(1, buf.readVarInt());
        boolean hitFlash = buf.readBoolean();
        int artilleryCastTicks = Math.max(0, buf.readVarInt());
        int artilleryCastMax = Math.max(1, buf.readVarInt());
        boolean artilleryArmed = buf.readBoolean();
        int artilleryCooldownTicks = Math.max(0, buf.readVarInt());
        return new PacketSyncTanyaState(entityId, barrierActive, infusionActive, flying, boostActive,
                manaTicks, maxManaTicks, hitFlash,
                artilleryCastTicks, artilleryCastMax, artilleryArmed, artilleryCooldownTicks);
    }

    public static void handle(PacketSyncTanyaState msg, Supplier<NetworkEvent.Context> ctxSupplier) {
        NetworkEvent.Context ctx = ctxSupplier.get();
        ctx.enqueueWork(() -> DistExecutor.unsafeRunWhenOn(Dist.CLIENT,
                () -> () -> ClientPacketHooks.onTanyaState(msg)));
        ctx.setPacketHandled(true);
    }
}
