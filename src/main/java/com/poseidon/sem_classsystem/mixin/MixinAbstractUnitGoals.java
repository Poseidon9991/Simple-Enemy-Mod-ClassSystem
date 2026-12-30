// Server/Common mixin - adds UnitMeleeAttackGoal to SEM units
package com.poseidon.sem_classsystem.mixin;

import com.poseidon.sem_classsystem.compat.sbw.SbwCompat;
import com.poseidon.sem_classsystem.entity.ai.UnitAmmoBoxGoal;
import com.poseidon.sem_classsystem.entity.ai.UnitChunkDutyGoal;
import com.poseidon.sem_classsystem.entity.ai.UnitEatGoal;
import com.poseidon.sem_classsystem.entity.ai.UnitLootGoal;
import com.poseidon.sem_classsystem.entity.ai.UnitMedicHealGoal;
import com.poseidon.sem_classsystem.entity.ai.UnitMedicalStationGoal;
import com.poseidon.sem_classsystem.entity.ai.UnitMeleeAttackGoal;
import com.poseidon.sem_classsystem.entity.ai.UnitPlateResupplyGoal;
import com.poseidon.sem_classsystem.entity.ai.UnitRaidDefenseGoal;
import com.poseidon.sem_classsystem.entity.ai.UnitResupplyGoal;
import com.poseidon.sem_classsystem.entity.ai.UnitSelfHealGoal;
import com.poseidon.sem_classsystem.entity.ai.UnitSleepGoal;
import com.poseidon.sem_classsystem.entity.ai.UnitWeaponFallbackGoal;
import com.poseidon.sem_classsystem.entity.ai.UnitWoundedGoal;
import net.minecraft.world.entity.PathfinderMob;
import net.nekoyuni.SimpleEnemyMod.entity.ai.roles.AbstractFriendlyGoals;
import net.nekoyuni.SimpleEnemyMod.entity.ai.roles.AbstractUnitGoals;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

// Injects self-heal/food eating and melee attack capability across BOTH
// enemy unit roles (AbstractUnitGoals: RU, US) AND friendly unit roles
// (AbstractFriendlyGoals: PMC, BHQ).
@Mixin({AbstractUnitGoals.class, AbstractFriendlyGoals.class})
public abstract class MixinAbstractUnitGoals {

    @Inject(method = "addGoals", at = @At("TAIL"), remap = false)
    private void semcs$addMeleeAndSelfHealGoals(PathfinderMob entity, CallbackInfo ci) {
        entity.goalSelector.addGoal(1, new UnitSelfHealGoal(entity));
        // Priority 1 (ahead of SeekCoverGoal at 2) so melee units immediately rush and fight
        entity.goalSelector.addGoal(1, new UnitMeleeAttackGoal(entity, 1.12D, true));
        // Medic: priority 1 so a Medic immediately sprints to wounded allies and performs interactive triage
        entity.goalSelector.addGoal(1, new UnitMedicHealGoal(entity));
        // Ammo auto-resupply: swaps to the sidearm when the primary runs dry
        entity.goalSelector.addGoal(9, new UnitWeaponFallbackGoal(entity));
        SbwCompat.registerGoals(entity);
        // Chunk duty (guard/patrol claimed map chunks) - priority 2 beats the
        // CommanderOrderGoal's MOVE flag so a posted guard actually moves
        if (entity instanceof net.nekoyuni.SimpleEnemyMod.entity.unit.PmcUnitEntity pmc) {
            // Wounded fallback: under 30% HP with a target, break contact
            // toward the nearest squad medic (or straight away) - needs a
            // MOVE flag above duty so a guarding unit still falls back.
            entity.goalSelector.addGoal(2, new UnitWoundedGoal(pmc));
            // Autonomous raid defense: clears Night Raids & Pillager Raids without player command
            entity.goalSelector.addGoal(2, new UnitRaidDefenseGoal(pmc));
            entity.goalSelector.addGoal(2, new UnitChunkDutyGoal(pmc));
            // Squad Leader command aura & fireteam regroup cohesion
            entity.goalSelector.addGoal(3, new com.poseidon.sem_classsystem.entity.ai.SquadLeaderCohesionGoal(pmc));
            // [needs]: sleep ties duty at 2 (duty self-yields to an exhausted
            // unit) and eating sits under combat but above idle orders.
            entity.goalSelector.addGoal(2, new UnitSleepGoal(pmc));
            entity.goalSelector.addGoal(3, new UnitEatGoal(pmc));
            // Same tier as eating: ammo, plate, and medical station runs inside owner claims
            entity.goalSelector.addGoal(3, new UnitResupplyGoal(pmc));
            entity.goalSelector.addGoal(3, new UnitPlateResupplyGoal(pmc));
            entity.goalSelector.addGoal(3, new UnitMedicalStationGoal(pmc));
            // No needs gating: a worn TaCZ ammo box feeds a dry gun in place
            entity.goalSelector.addGoal(3, new UnitAmmoBoxGoal(pmc));
            // Bottom priority: scavenge useful drops only when idle
            entity.goalSelector.addGoal(6, new UnitLootGoal(pmc));
        }
    }
}
