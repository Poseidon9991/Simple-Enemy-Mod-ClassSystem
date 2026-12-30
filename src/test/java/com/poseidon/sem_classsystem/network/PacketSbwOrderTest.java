package com.poseidon.sem_classsystem.network;

import io.netty.buffer.Unpooled;
import io.netty.handler.codec.DecoderException;
import net.minecraft.core.BlockPos;
import net.minecraft.network.FriendlyByteBuf;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;

class PacketSbwOrderTest {

    @Test
    void roundTripsEveryActionWithPositionAndUnits() {
        BlockPos pos = new BlockPos(1234, 72, -5678);
        int[] units = new int[]{11, 22, 33};
        for (PacketSbwOrder.Action action : PacketSbwOrder.Action.values()) {
            FriendlyByteBuf buf = new FriendlyByteBuf(Unpooled.buffer());
            PacketSbwOrder original = new PacketSbwOrder(action, units, pos, 999);
            PacketSbwOrder.encode(original, buf);
            PacketSbwOrder decoded = PacketSbwOrder.decode(buf);

            assertEquals(action, decoded.action());
            assertArrayEquals(units, decoded.unitIds());
            assertEquals(pos, decoded.targetPos());
            assertEquals(999, decoded.targetEntityId());
            assertEquals(0, buf.readableBytes(), "Buffer should be fully consumed for " + action);
        }
    }

    @Test
    void roundTripsNullPosAndEmptyUnitsForPassengerOrders() {
        FriendlyByteBuf buf = new FriendlyByteBuf(Unpooled.buffer());
        PacketSbwOrder original = new PacketSbwOrder(PacketSbwOrder.Action.PASSENGER_HOLD, new int[0], null, -1);
        PacketSbwOrder.encode(original, buf);
        PacketSbwOrder decoded = PacketSbwOrder.decode(buf);

        assertEquals(PacketSbwOrder.Action.PASSENGER_HOLD, decoded.action());
        assertArrayEquals(new int[0], decoded.unitIds());
        assertNull(decoded.targetPos());
        assertEquals(-1, decoded.targetEntityId());
    }

    @Test
    void capsOversizedUnitArrayAtMaxUnitsOnEncode() {
        int[] oversized = new int[PacketAssignRoute.MAX_UNITS + 50];
        for (int i = 0; i < oversized.length; i++) {
            oversized[i] = i + 1;
        }
        FriendlyByteBuf buf = new FriendlyByteBuf(Unpooled.buffer());
        PacketSbwOrder.encode(new PacketSbwOrder(PacketSbwOrder.Action.HELI_AIRLIFT, oversized, null, -1), buf);
        PacketSbwOrder decoded = PacketSbwOrder.decode(buf);

        assertEquals(PacketAssignRoute.MAX_UNITS, decoded.unitIds().length);
        assertEquals(1, decoded.unitIds()[0]);
        assertEquals(PacketAssignRoute.MAX_UNITS, decoded.unitIds()[PacketAssignRoute.MAX_UNITS - 1]);
    }

    @Test
    void rejectsInvalidActionOrdinalOnDecode() {
        FriendlyByteBuf invalidHigh = new FriendlyByteBuf(Unpooled.buffer());
        invalidHigh.writeByte(PacketSbwOrder.Action.values().length);
        invalidHigh.writeVarInt(0);
        invalidHigh.writeBoolean(false);
        invalidHigh.writeVarInt(-1);
        assertThrows(DecoderException.class, () -> PacketSbwOrder.decode(invalidHigh));

        FriendlyByteBuf invalidNeg = new FriendlyByteBuf(Unpooled.buffer());
        invalidNeg.writeByte(-1);
        invalidNeg.writeVarInt(0);
        invalidNeg.writeBoolean(false);
        invalidNeg.writeVarInt(-1);
        assertThrows(DecoderException.class, () -> PacketSbwOrder.decode(invalidNeg));
    }

    @Test
    void rejectsOutOfBoundsUnitCountOnDecode() {
        FriendlyByteBuf tooMany = new FriendlyByteBuf(Unpooled.buffer());
        tooMany.writeByte(PacketSbwOrder.Action.HELI_EXFIL.ordinal());
        tooMany.writeVarInt(PacketAssignRoute.MAX_UNITS + 1);
        assertThrows(DecoderException.class, () -> PacketSbwOrder.decode(tooMany));

        FriendlyByteBuf negative = new FriendlyByteBuf(Unpooled.buffer());
        negative.writeByte(PacketSbwOrder.Action.HELI_EXFIL.ordinal());
        negative.writeVarInt(-5);
        assertThrows(DecoderException.class, () -> PacketSbwOrder.decode(negative));
    }
}
