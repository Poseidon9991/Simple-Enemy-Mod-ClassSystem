package com.poseidon.sem_classsystem.network;

import io.netty.buffer.Unpooled;
import io.netty.handler.codec.DecoderException;
import net.minecraft.network.FriendlyByteBuf;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

class PacketSquadActionTest {

    @Test
    void roundTripsEverySquadAction() {
        int[] ids = new int[]{10, 20, 30};
        for (PacketSquadAction.Action action : PacketSquadAction.Action.values()) {
            FriendlyByteBuf buf = new FriendlyByteBuf(Unpooled.buffer());
            PacketSquadAction original = new PacketSquadAction(action, "alpha", "1st_brigade", 3, ids);
            PacketSquadAction.encode(original, buf);
            PacketSquadAction decoded = PacketSquadAction.decode(buf);

            assertEquals(action, decoded.action());
            assertEquals("alpha", decoded.primaryId());
            assertEquals("1st_brigade", decoded.secondaryId());
            assertEquals(3, decoded.param());
            assertArrayEquals(ids, decoded.unitIds());
            assertEquals(0, buf.readableBytes());
        }
    }

    @Test
    void rejectsInvalidActionOrdinalAndOversizedUnitCount() {
        FriendlyByteBuf badOrd = new FriendlyByteBuf(Unpooled.buffer());
        badOrd.writeByte(PacketSquadAction.Action.values().length);
        badOrd.writeUtf("a", 24);
        badOrd.writeUtf("", 24);
        badOrd.writeVarInt(0);
        badOrd.writeVarInt(0);
        assertThrows(DecoderException.class, () -> PacketSquadAction.decode(badOrd));

        FriendlyByteBuf badCount = new FriendlyByteBuf(Unpooled.buffer());
        badCount.writeByte(PacketSquadAction.Action.ASSIGN_UNITS_TO_SQUAD.ordinal());
        badCount.writeUtf("alpha", 24);
        badCount.writeUtf("", 24);
        badCount.writeVarInt(0);
        badCount.writeVarInt(PacketAssignRoute.MAX_UNITS + 5);
        assertThrows(DecoderException.class, () -> PacketSquadAction.decode(badCount));
    }
}
