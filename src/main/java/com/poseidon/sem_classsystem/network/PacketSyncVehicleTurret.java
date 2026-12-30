package com.poseidon.sem_classsystem.network;

import com.poseidon.sem_classsystem.client.ClientPacketHooks;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.fml.DistExecutor;
import net.minecraftforge.network.NetworkEvent;

import java.util.function.Supplier;

// Server -> Client packet: synchronizes authoritative AI turret/launcher angles for SBW vehicles
// (including non-ArtilleryEntity hulls like M270, HIMARS, Bkan 1c and ArtilleryEntity cannons)
// so client turret visuals always match the server barrel direction before firing.
public record PacketSyncVehicleTurret(
        int vehicleId,
        float turretYRot,
        float turretXRot,
        float gunYRot,
        float gunXRot,
        boolean snap
) {

    public static void encode(PacketSyncVehicleTurret msg, FriendlyByteBuf buf) {
        buf.writeVarInt(msg.vehicleId);
        buf.writeFloat(msg.turretYRot);
        buf.writeFloat(msg.turretXRot);
        buf.writeFloat(msg.gunYRot);
        buf.writeFloat(msg.gunXRot);
        buf.writeBoolean(msg.snap);
    }

    public static PacketSyncVehicleTurret decode(FriendlyByteBuf buf) {
        int vehicleId = buf.readVarInt();
        float turretYRot = buf.readFloat();
        float turretXRot = buf.readFloat();
        float gunYRot = buf.readFloat();
        float gunXRot = buf.readFloat();
        boolean snap = buf.readBoolean();
        return new PacketSyncVehicleTurret(vehicleId, turretYRot, turretXRot, gunYRot, gunXRot, snap);
    }

    public static void handle(PacketSyncVehicleTurret msg, Supplier<NetworkEvent.Context> ctxSupplier) {
        NetworkEvent.Context ctx = ctxSupplier.get();
        ctx.enqueueWork(() -> DistExecutor.unsafeRunWhenOn(Dist.CLIENT,
                () -> () -> ClientPacketHooks.onVehicleTurretSync(msg)));
        ctx.setPacketHandled(true);
    }
}
