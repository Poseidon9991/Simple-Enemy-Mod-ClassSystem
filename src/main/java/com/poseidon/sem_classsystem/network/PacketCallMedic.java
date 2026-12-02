package com.poseidon.sem_classsystem.network;

import com.poseidon.sem_classsystem.entity.VdfUnitEntity;
import com.poseidon.sem_classsystem.entity.ai.UnitMedicHealGoal;
import com.poseidon.sem_classsystem.faction.WeaponClass;
import com.poseidon.sem_classsystem.faction.WeaponClassSupport;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.PathfinderMob;
import net.minecraftforge.network.NetworkEvent;
import net.nekoyuni.SimpleEnemyMod.entity.unit.PmcUnitEntity;

import java.util.List;
import java.util.function.Supplier;

/**
 * C2S packet sent when the player presses the Call Medic hotkey ([J]).
 * Finds the nearest friendly Medic within 32 blocks and prioritizes healing the player.
 */
public class PacketCallMedic {

    private static final double CALL_RANGE = 32.0D;

    public PacketCallMedic() {
    }

    public static void encode(PacketCallMedic msg, FriendlyByteBuf buf) {
    }

    public static PacketCallMedic decode(FriendlyByteBuf buf) {
        return new PacketCallMedic();
    }

    public static void handle(PacketCallMedic msg, Supplier<NetworkEvent.Context> ctx) {
        ctx.get().enqueueWork(() -> {
            ServerPlayer sender = ctx.get().getSender();
            if (sender == null || !sender.isAlive()) {
                return;
            }
            if (sender.getHealth() >= sender.getMaxHealth() - 0.5F) {
                sender.displayClientMessage(Component.translatable(
                        "message.sem_classsystem.medic_full_hp"), true);
                return;
            }

            List<PathfinderMob> candidates = sender.level().getEntitiesOfClass(
                    PathfinderMob.class,
                    sender.getBoundingBox().inflate(CALL_RANGE),
                    m -> m.isAlive()
                            && WeaponClassSupport.get(m) == WeaponClass.MEDIC
                            && ((m instanceof PmcUnitEntity pmc && pmc.isOwnedBy(sender))
                                    || m instanceof VdfUnitEntity));

            PathfinderMob best = null;
            double bestDistSq = CALL_RANGE * CALL_RANGE;
            for (PathfinderMob m : candidates) {
                double d = m.distanceToSqr(sender);
                if (d < bestDistSq) {
                    bestDistSq = d;
                    best = m;
                }
            }

            if (best == null) {
                sender.displayClientMessage(Component.translatable(
                        "message.sem_classsystem.medic_none_nearby"), true);
                return;
            }

            UnitMedicHealGoal.requestUrgentTreat(best, sender);
            UnitMedicHealGoal.playMedicVoice(best, UnitMedicHealGoal.MedicVoiceKind.INCOMING);
            sender.displayClientMessage(Component.translatable(
                    "message.sem_classsystem.medic_called", best.getName().getString()), true);
        });
        ctx.get().setPacketHandled(true);
    }
}
