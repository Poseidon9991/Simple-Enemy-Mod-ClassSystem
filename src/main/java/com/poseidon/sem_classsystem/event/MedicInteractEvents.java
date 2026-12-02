package com.poseidon.sem_classsystem.event;

import com.poseidon.sem_classsystem.SemClassSystem;
import com.poseidon.sem_classsystem.entity.VdfUnitEntity;
import com.poseidon.sem_classsystem.entity.ai.UnitMedicHealGoal;
import com.poseidon.sem_classsystem.faction.WeaponClass;
import com.poseidon.sem_classsystem.faction.WeaponClassSupport;
import net.minecraft.network.chat.Component;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.entity.PathfinderMob;
import net.minecraft.world.entity.player.Player;
import net.minecraftforge.event.entity.player.PlayerInteractEvent;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.fml.common.Mod;
import net.nekoyuni.SimpleEnemyMod.entity.unit.PmcUnitEntity;

/**
 * Lets an injured player right-click a friendly Medic empty-handed to request urgent triage.
 */
@Mod.EventBusSubscriber(modid = SemClassSystem.MODID, bus = Mod.EventBusSubscriber.Bus.FORGE)
public final class MedicInteractEvents {

    private MedicInteractEvents() {
    }

    @SubscribeEvent
    public static void onEntityInteract(PlayerInteractEvent.EntityInteract event) {
        Player player = event.getEntity();
        if (player == null || event.getHand() != InteractionHand.MAIN_HAND) {
            return;
        }
        if (!player.getMainHandItem().isEmpty()) {
            return;
        }
        if (!(event.getTarget() instanceof PathfinderMob medic) || !medic.isAlive()) {
            return;
        }
        boolean friendly = (medic instanceof PmcUnitEntity pmc && pmc.isOwnedBy(player))
                || medic instanceof VdfUnitEntity;
        if (!friendly || WeaponClassSupport.get(medic) != WeaponClass.MEDIC) {
            return;
        }
        if (player.getHealth() >= player.getMaxHealth() - 0.5F) {
            return;
        }

        if (!event.getLevel().isClientSide()) {
            UnitMedicHealGoal.requestUrgentTreat(medic, player);
            UnitMedicHealGoal.playMedicVoice(medic, UnitMedicHealGoal.MedicVoiceKind.INCOMING);
            player.displayClientMessage(Component.translatable(
                    "message.sem_classsystem.medic_called", medic.getName().getString()), true);
        }
        event.setCanceled(true);
        event.setCancellationResult(InteractionResult.SUCCESS);
    }
}
