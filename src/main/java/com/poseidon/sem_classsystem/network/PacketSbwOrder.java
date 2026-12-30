package com.poseidon.sem_classsystem.network;

import com.poseidon.sem_classsystem.compat.sbw.SbwCompat;
import net.minecraft.core.BlockPos;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraftforge.network.NetworkEvent;

import javax.annotation.Nullable;
import java.util.function.Supplier;

// Client -> Server C2 orders for Superb Warfare vehicles & mortars.
// Zero SBW imports: delegates reflectively via SbwCompat.handleOrder.
public class PacketSbwOrder {

    public enum Action {
        BOARD_NEAREST_VEHICLE,
        DISMOUNT_VEHICLE,
        MAN_NEAREST_MORTAR,
        FIRE_MISSION,
        CANCEL_FIRE_MISSION,
        PARK_AT_DEPOT,
        OPERATE_DRONE,
        DRONE_STRIKE,
        HELI_LAND_HERE,
        HELI_TAKEOFF,
        PARK_AT_POS,
        HELI_EXFIL,
        PRESET_HOLD,
        PRESET_ESCORT,
        PRESET_PATROL,
        PRESET_RTB,
        ATTACK_ENTITY,
        SET_AIR_MODE,
        SHIP_BEACH_ASSAULT,
        SUB_TOGGLE_DEPTH,
        TOGGLE_LOGISTICS_MODE,
        HELI_AIRLIFT,
        PASSENGER_GO_LAND,
        PASSENGER_GO_MOVE,
        PASSENGER_HOLD,
        PASSENGER_RTB,
        PASSENGER_ATTACK,
        PASSENGER_RAPPEL,
        LAY_MINEFIELD,
        ASSIGN_HOME_PAD
    }

    private final Action action;
    private final int[] unitIds;
    @Nullable
    private final BlockPos targetPos;
    private final int targetEntityId;

    public PacketSbwOrder(Action action, int[] unitIds, @Nullable BlockPos targetPos, int targetEntityId) {
        this.action = action;
        this.unitIds = unitIds != null ? unitIds : new int[0];
        this.targetPos = targetPos;
        this.targetEntityId = targetEntityId;
    }

    Action action() {
        return this.action;
    }

    int[] unitIds() {
        return this.unitIds;
    }

    @Nullable
    BlockPos targetPos() {
        return this.targetPos;
    }

    int targetEntityId() {
        return this.targetEntityId;
    }

    public static void encode(PacketSbwOrder msg, FriendlyByteBuf buf) {
        buf.writeByte(msg.action.ordinal());
        int len = Math.min(msg.unitIds.length, PacketAssignRoute.MAX_UNITS);
        buf.writeVarInt(len);
        for (int i = 0; i < len; i++) {
            buf.writeVarInt(msg.unitIds[i]);
        }
        buf.writeBoolean(msg.targetPos != null);
        if (msg.targetPos != null) {
            buf.writeBlockPos(msg.targetPos);
        }
        buf.writeVarInt(msg.targetEntityId);
    }

    public static PacketSbwOrder decode(FriendlyByteBuf buf) {
        int ord = buf.readByte();
        Action[] vals = Action.values();
        if (ord < 0 || ord >= vals.length) {
            throw new io.netty.handler.codec.DecoderException("invalid sbw order action " + ord);
        }
        Action act = vals[ord];
        int count = buf.readVarInt();
        if (count < 0 || count > PacketAssignRoute.MAX_UNITS) {
            throw new io.netty.handler.codec.DecoderException("sbw order unit count " + count);
        }
        int[] ids = new int[count];
        for (int i = 0; i < count; i++) {
            ids[i] = buf.readVarInt();
        }
        BlockPos pos = buf.readBoolean() ? buf.readBlockPos() : null;
        int entId = buf.readVarInt();
        return new PacketSbwOrder(act, ids, pos, entId);
    }

    public static void handle(PacketSbwOrder msg, Supplier<NetworkEvent.Context> ctx) {
        ctx.get().enqueueWork(() -> {
            ServerPlayer sender = ctx.get().getSender();
            if (sender == null || !(sender.level() instanceof ServerLevel)) {
                return;
            }
            SbwCompat.handleOrder(sender, msg.action, msg.unitIds, msg.targetPos, msg.targetEntityId);
        });
        ctx.get().setPacketHandled(true);
    }
}
