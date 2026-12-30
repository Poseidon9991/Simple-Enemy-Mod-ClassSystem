package com.poseidon.sem_classsystem.network;

import com.poseidon.sem_classsystem.entity.Squads;
import com.poseidon.sem_classsystem.event.UnitMarkerTracker;
import com.poseidon.sem_classsystem.world.BrigadeSavedData;
import io.netty.handler.codec.DecoderException;
import net.minecraft.ChatFormatting;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Entity;
import net.minecraftforge.network.NetworkEvent;
import net.nekoyuni.SimpleEnemyMod.entity.ai.orders.OrderType;
import net.nekoyuni.SimpleEnemyMod.entity.unit.PmcUnitEntity;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.function.Supplier;

// Client -> Server commands for Tablet & Xaero Squad/Brigade management
// plus formation-spaced batch orders.
public class PacketSquadAction {

    public enum Action {
        CREATE_BRIGADE,
        DELETE_BRIGADE,
        CYCLE_BRIGADE_COLOR,
        CREATE_SQUAD,
        DELETE_SQUAD,
        CYCLE_SQUAD_BRIGADE,
        CYCLE_SQUAD_COLOR,
        ASSIGN_UNITS_TO_SQUAD,
        PROMOTE_LEADER,
        ORDER_UNITS_FORMATION,
        SET_CONTROL_GROUP
    }

    private final Action action;
    private final String primaryId;   // brigade name/id or squad name/id
    private final String secondaryId; // optional brigadeId when creating squad
    private final int param;          // OrderType ordinal or color
    private final int[] unitIds;

    public PacketSquadAction(Action action, String primaryId, String secondaryId, int param, int[] unitIds) {
        this.action = action;
        this.primaryId = primaryId != null ? primaryId : "";
        this.secondaryId = secondaryId != null ? secondaryId : "";
        this.param = param;
        this.unitIds = unitIds != null ? unitIds : new int[0];
    }

    public Action action() { return this.action; }
    public String primaryId() { return this.primaryId; }
    public String secondaryId() { return this.secondaryId; }
    public int param() { return this.param; }
    public int[] unitIds() { return this.unitIds; }

    public static void encode(PacketSquadAction msg, FriendlyByteBuf buf) {
        buf.writeByte(msg.action.ordinal());
        buf.writeUtf(msg.primaryId, 24);
        buf.writeUtf(msg.secondaryId, 24);
        buf.writeVarInt(msg.param);
        int len = Math.min(msg.unitIds.length, PacketAssignRoute.MAX_UNITS);
        buf.writeVarInt(len);
        for (int i = 0; i < len; i++) {
            buf.writeVarInt(msg.unitIds[i]);
        }
    }

    public static PacketSquadAction decode(FriendlyByteBuf buf) {
        int ord = buf.readByte();
        Action[] vals = Action.values();
        if (ord < 0 || ord >= vals.length) {
            throw new DecoderException("invalid PacketSquadAction ordinal " + ord);
        }
        String primary = buf.readUtf(24);
        String secondary = buf.readUtf(24);
        int param = buf.readVarInt();
        int count = buf.readVarInt();
        if (count < 0 || count > PacketAssignRoute.MAX_UNITS) {
            throw new DecoderException("invalid PacketSquadAction unit count " + count);
        }
        int[] ids = new int[count];
        for (int i = 0; i < count; i++) {
            ids[i] = buf.readVarInt();
        }
        return new PacketSquadAction(vals[ord], primary, secondary, param, ids);
    }

    public static void handle(PacketSquadAction msg, Supplier<NetworkEvent.Context> ctx) {
        ctx.get().enqueueWork(() -> {
            ServerPlayer sender = ctx.get().getSender();
            if (sender == null || !(sender.level() instanceof ServerLevel level)) return;
            UUID owner = sender.getUUID();
            BrigadeSavedData data = BrigadeSavedData.get(level);
            boolean dirtyHierarchy = false;

            switch (msg.action) {
                case CREATE_BRIGADE -> {
                    var b = data.createBrigade(owner, msg.primaryId, msg.param);
                    if (b != null) {
                        dirtyHierarchy = true;
                        sender.displayClientMessage(Component.literal("Created Brigade: " + b.name())
                                .withStyle(ChatFormatting.GREEN), true);
                    }
                }
                case DELETE_BRIGADE -> {
                    if (data.deleteBrigade(owner, msg.primaryId)) {
                        dirtyHierarchy = true;
                    }
                }
                case CYCLE_BRIGADE_COLOR -> {
                    if (data.cycleBrigadeColor(owner, msg.primaryId) != null) {
                        dirtyHierarchy = true;
                    }
                }
                case CREATE_SQUAD -> {
                    var sq = data.createOrGetSquad(owner, msg.primaryId, msg.secondaryId, msg.param);
                    if (sq != null) {
                        dirtyHierarchy = true;
                        assignSelectedUnits(level, sender, data, sq.id(), msg.unitIds);
                        sender.displayClientMessage(Component.literal("Squad ready: " + sq.name())
                                .withStyle(ChatFormatting.GREEN), true);
                    }
                }
                case DELETE_SQUAD -> {
                    String sqId = BrigadeSavedData.normalizeId(msg.primaryId, BrigadeSavedData.MAX_SQUAD_NAME);
                    if (data.deleteSquad(owner, sqId)) {
                        dirtyHierarchy = true;
                        for (Entity e : level.getAllEntities()) {
                            if (e instanceof PmcUnitEntity pmc && owner.equals(pmc.getOwnerUUID())
                                    && sqId.equals(Squads.squad(pmc))) {
                                Squads.setSquad(pmc, "");
                            }
                        }
                    }
                }
                case CYCLE_SQUAD_BRIGADE -> {
                    if (data.cycleSquadBrigade(owner, msg.primaryId) != null) {
                        dirtyHierarchy = true;
                    }
                }
                case CYCLE_SQUAD_COLOR -> {
                    if (data.cycleSquadColor(owner, msg.primaryId) != null) {
                        dirtyHierarchy = true;
                    }
                }
                case ASSIGN_UNITS_TO_SQUAD -> {
                    String sqId = msg.primaryId.isBlank() ? ""
                            : BrigadeSavedData.normalizeId(msg.primaryId, BrigadeSavedData.MAX_SQUAD_NAME);
                    if (!sqId.isEmpty()) {
                        data.createOrGetSquad(owner, sqId, msg.secondaryId, 0);
                    }
                    int changed = assignSelectedUnits(level, sender, data, sqId, msg.unitIds);
                    if (changed > 0) {
                        dirtyHierarchy = true;
                        sender.displayClientMessage(Component.literal(sqId.isEmpty()
                                ? "Cleared squad on " + changed + " unit(s)"
                                : "Assigned " + changed + " unit(s) -> [" + sqId + "]")
                                .withStyle(ChatFormatting.AQUA), true);
                    }
                }
                case PROMOTE_LEADER -> {
                    if (msg.unitIds.length > 0 && level.getEntity(msg.unitIds[0]) instanceof PmcUnitEntity pmc
                            && pmc.isAlive() && owner.equals(pmc.getOwnerUUID())) {
                        String sqId = Squads.squad(pmc);
                        if (!sqId.isEmpty()) {
                            data.createOrGetSquad(owner, sqId, "", 0);
                            data.setSquadLeader(owner, sqId, pmc.getUUID());
                            dirtyHierarchy = true;
                            sender.displayClientMessage(Component.literal(
                                    "★ Promoted " + pmc.getDisplayName().getString() + " to Squad Leader [" + sqId + "]")
                                    .withStyle(ChatFormatting.GOLD), true);
                        }
                    }
                }
                case ORDER_UNITS_FORMATION -> {
                    OrderType[] orders = OrderType.values();
                    if (msg.param < 0 || msg.param >= orders.length) return;
                    OrderType order = orders[msg.param];
                    List<PmcUnitEntity> owned = new ArrayList<>();
                    for (int id : msg.unitIds) {
                        if (level.getEntity(id) instanceof PmcUnitEntity pmc
                                && pmc.isAlive() && owner.equals(pmc.getOwnerUUID())) {
                            owned.add(pmc);
                        }
                    }
                    if (!owned.isEmpty()) {
                        Squads.applyFormationOrder(owned, order);
                    }
                }
                case SET_CONTROL_GROUP -> {
                    int slot = msg.param;
                    if (slot < 1 || slot > 9) return;
                    List<UUID> uuids = new ArrayList<>();
                    for (int id : msg.unitIds) {
                        if (level.getEntity(id) instanceof PmcUnitEntity pmc
                                && pmc.isAlive() && owner.equals(pmc.getOwnerUUID())) {
                            uuids.add(pmc.getUUID());
                        }
                    }
                    data.setControlGroup(owner, slot, uuids);
                    dirtyHierarchy = true;
                }
            }
            if (dirtyHierarchy) {
                UnitMarkerTracker.syncBrigadesNow(sender);
            }
        });
        ctx.get().setPacketHandled(true);
    }

    private static int assignSelectedUnits(ServerLevel level, ServerPlayer owner,
                                           BrigadeSavedData data, String sqId, int[] unitIds) {
        int changed = 0;
        UUID ownerId = owner.getUUID();
        PmcUnitEntity firstAssigned = null;
        for (int id : unitIds) {
            if (level.getEntity(id) instanceof PmcUnitEntity pmc
                    && pmc.isAlive() && ownerId.equals(pmc.getOwnerUUID())) {
                Squads.setSquad(pmc, sqId);
                if (firstAssigned == null) firstAssigned = pmc;
                changed++;
            }
        }
        if (!sqId.isEmpty() && firstAssigned != null) {
            var sq = data.getSquad(ownerId, sqId);
            if (sq != null && sq.leaderUuid() == null) {
                data.setSquadLeader(ownerId, sqId, firstAssigned.getUUID());
            }
        }
        return changed;
    }
}
