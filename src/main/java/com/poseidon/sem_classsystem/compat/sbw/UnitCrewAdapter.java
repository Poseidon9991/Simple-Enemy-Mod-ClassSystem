package com.poseidon.sem_classsystem.compat.sbw;

import com.poseidon.sem_classsystem.config.ClassSystemConfig;
import com.poseidon.sem_classsystem.entity.TerroristUnitEntity;
import com.poseidon.sem_classsystem.entity.VdfUnitEntity;
import com.poseidon.sem_classsystem.faction.WeaponClass;
import com.poseidon.sem_classsystem.faction.WeaponClassSupport;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.decoration.ArmorStand;
import net.minecraft.world.entity.monster.Enemy;
import net.minecraft.world.entity.npc.AbstractVillager;
import net.minecraft.world.entity.animal.IronGolem;
import net.minecraft.world.entity.player.Player;
import net.minecraftforge.common.capabilities.ForgeCapabilities;
import net.minecraftforge.items.IItemHandler;
import net.nekoyuni.SimpleEnemyMod.config.common.FactionsConfig;
import net.nekoyuni.SimpleEnemyMod.entity.ai.orders.OrderType;
import net.nekoyuni.SimpleEnemyMod.entity.unit.AbstractUnit;
import net.nekoyuni.SimpleEnemyMod.entity.unit.PmcUnitEntity;
import net.nekoyuni.SimpleEnemyMod.entity.unit.RUunitEntity;
import net.nekoyuni.SimpleEnemyMod.entity.unit.USunitEntity;

import javax.annotation.Nullable;
import java.util.UUID;

// Unified abstraction over SEM's AbstractUnit hierarchy (PMC, BHQ, RU, US, Terrorist)
// and VdfUnitEntity (PathfinderMob), so all SBW AI goals work identically on every unit type.
public final class UnitCrewAdapter {

    private UnitCrewAdapter() {}

    public static boolean isCrewCapable(@Nullable Entity entity) {
        return entity instanceof AbstractUnit || entity instanceof VdfUnitEntity;
    }

    public static boolean isOwned(@Nullable Entity entity) {
        return entity instanceof PmcUnitEntity pmc && pmc.getOwnerUUID() != null;
    }

    @Nullable
    public static UUID getOwnerUuid(@Nullable Entity entity) {
        if (entity instanceof PmcUnitEntity pmc) {
            return pmc.getOwnerUUID();
        }
        return null;
    }

    public static boolean isHostileFaction(@Nullable Entity entity) {
        if (entity instanceof TerroristUnitEntity) {
            return true;
        }
        if (entity instanceof RUunitEntity) {
            return !Boolean.TRUE.equals(FactionsConfig.RU_UNITS_FRIENDLY.get());
        }
        if (entity instanceof USunitEntity) {
            return !Boolean.TRUE.equals(FactionsConfig.US_UNITS_FRIENDLY.get());
        }
        return false;
    }

    // True for all non-PMC/BHQ faction units (RU, US, Terrorist, VDF).
    // BhqUnitEntity extends PmcUnitEntity, so excluding PmcUnitEntity cleanly leaves all other factions.
    public static boolean isNonPmcFactionUnit(@Nullable Entity entity) {
        return isCrewCapable(entity) && !(entity instanceof PmcUnitEntity);
    }

    // Only non-PMC/BHQ NPC factions (RU, US, Terrorist, VDF) may opportunistically steal/scavenge
    // unmanned vehicles. PMC and BHQ units (owned OR unowned) must ONLY board when ordered by the player.
    public static boolean canAutoScavengeVehicles(@Nullable Entity entity) {
        return isNonPmcFactionUnit(entity);
    }

    // True when a vehicle is crewed (or UCAV-operated) by a non-PMC/BHQ faction unit,
    // granting infinite vehicle energy and infinite vehicle ammo without manual resupply.
    // Never applies when a human Player is driving/piloting seat 0 (even with friendly NPC passengers aboard).
    public static boolean hasInfiniteVehicleSupply(@Nullable Entity vehicle) {
        if (vehicle == null) return false;
        if (vehicle.getFirstPassenger() instanceof Player) return false;
        for (Entity p : vehicle.getPassengers()) {
            if (isNonPmcFactionUnit(p)) {
                return true;
            }
        }
        if (vehicle instanceof com.atsuishio.superbwarfare.entity.vehicle.base.VehicleEntity v) {
            Mob op = com.poseidon.sem_classsystem.compat.sbw.air.UcavSupport.getAiOperator(v);
            if (op != null && isNonPmcFactionUnit(op)) {
                return true;
            }
        }
        return false;
    }

    // True for all NPC faction units NOT owned by a specific player (RU, US, Terrorist,
    // VDF, and roaming unowned PMC/BHQ) so every faction can steal and crew abandoned vehicles.
    public static boolean isAutonomousFactionUnit(@Nullable Entity entity) {
        if (!isCrewCapable(entity)) return false;
        if (entity instanceof PmcUnitEntity pmc) {
            return pmc.getOwnerUUID() == null;
        }
        return true;
    }

    // True for non-hostile NPC factions (VDF, friendly-config US/RU, unowned PMC/BHQ).
    public static boolean isFriendlyNpcFaction(@Nullable Entity entity) {
        if (!isAutonomousFactionUnit(entity)) return false;
        return !isHostileFaction(entity);
    }

    public static boolean canUseHandheldSbw(Mob mob) {
        if (!SbwCompat.isLoaded() || !isCrewCapable(mob)) return false;
        if (isOwned(mob)) return ClassSystemConfig.sbwOwnedEnabled();
        if (isFriendlyNpcFaction(mob)) {
            return ClassSystemConfig.sbwOwnedEnabled() || ClassSystemConfig.sbwHostileWeaponsEnabled();
        }
        return isHostileFaction(mob) && ClassSystemConfig.sbwHostileWeaponsEnabled();
    }

    public static boolean canUseMortars(Mob mob) {
        if (!SbwCompat.isLoaded() || !isCrewCapable(mob)) return false;
        if (isOwned(mob)) return ClassSystemConfig.sbwOwnedEnabled();
        return isAutonomousFactionUnit(mob)
                && (ClassSystemConfig.sbwHostileMortarsEnabled()
                        || ClassSystemConfig.sbwHostileBoardAbandonedVehicles());
    }

    public static boolean canUseVehicles(Mob mob) {
        if (!SbwCompat.isLoaded() || !isCrewCapable(mob)) return false;
        if (isOwned(mob)) return ClassSystemConfig.sbwOwnedEnabled();
        return isAutonomousFactionUnit(mob)
                && (ClassSystemConfig.sbwHostileVehiclesEnabled()
                        || ClassSystemConfig.sbwHostileBoardAbandonedVehicles());
    }

    public static boolean canUseDrones(Mob mob) {
        if (!SbwCompat.isLoaded() || !isCrewCapable(mob)) return false;
        if (isOwned(mob)) return ClassSystemConfig.sbwOwnedEnabled();
        return isHostileFaction(mob) && ClassSystemConfig.sbwHostileDronesEnabled();
    }

    public static boolean canFlyHelicopters(Mob mob) {
        if (!SbwCompat.isLoaded() || !isCrewCapable(mob)) return false;
        if (isOwned(mob)) return ClassSystemConfig.sbwOwnedEnabled();
        return isAutonomousFactionUnit(mob)
                && (ClassSystemConfig.sbwHostileHelicoptersEnabled()
                        || ClassSystemConfig.sbwHostileBoardAbandonedVehicles());
    }

    public static boolean canFlyAirplanes(Mob mob) {
        if (!SbwCompat.isLoaded() || !isCrewCapable(mob)) return false;
        if (isOwned(mob)) return ClassSystemConfig.sbwOwnedEnabled();
        return isAutonomousFactionUnit(mob)
                && (ClassSystemConfig.sbwHostileAirplanesEnabled()
                        || ClassSystemConfig.sbwHostileBoardAbandonedVehicles());
    }

    public static boolean canCrewVehicle(Mob mob, @Nullable Entity vehicle) {
        if (vehicle != null && HullClassifier.isAirplaneHull(vehicle)) {
            return canFlyAirplanes(mob);
        }
        if (vehicle != null && HullClassifier.isHelicopterHull(vehicle)) {
            return canFlyHelicopters(mob);
        }
        return canUseVehicles(mob);
    }

    @Nullable
    public static WeaponClass getWeaponClass(Mob mob) {
        return WeaponClassSupport.getEffective(mob);
    }

    @Nullable
    public static IItemHandler getInventory(Mob mob) {
        return mob.getCapability(ForgeCapabilities.ITEM_HANDLER).resolve().orElse(null);
    }

    public static CompoundTag data(Mob mob) {
        return mob.getPersistentData();
    }

    public static void setInCombat(Mob mob, boolean inCombat) {
        if (mob instanceof AbstractUnit unit) {
            unit.getEntityData().set(AbstractUnit.IS_IN_COMBAT, inCombat);
        }
    }

    public static boolean isAllied(Mob self, @Nullable Entity other) {
        if (other == null) return false;
        if (other == self) return true;
        if (com.poseidon.sem_classsystem.compat.TurretAllyCompat.isExplicitAttackTarget(self, other)
                || com.poseidon.sem_classsystem.compat.TurretAllyCompat.isExplicitAttackTarget(other, self)) {
            return false;
        }
        if (self instanceof VdfUnitEntity vdf) {
            return vdf.isProtectedAlly(other) || vdf.isAlliedTo(other);
        }
        if (self.isAlliedTo(other)) return true;
        UUID myOwner = getOwnerUuid(self);
        if (myOwner != null) {
            net.minecraft.server.level.ServerLevel sl = self.level() instanceof net.minecraft.server.level.ServerLevel s ? s : null;
            if (other instanceof Player p && (myOwner.equals(p.getUUID())
                    || com.poseidon.sem_classsystem.world.DepotSavedData.canAccess(sl, p.getUUID(), myOwner))) {
                return true;
            }
            if (other instanceof AbstractVillager || other instanceof IronGolem || other instanceof VdfUnitEntity) {
                return true;
            }
            if (other instanceof RUunitEntity && Boolean.TRUE.equals(FactionsConfig.RU_UNITS_FRIENDLY.get())) {
                return true;
            }
            if (other instanceof USunitEntity && Boolean.TRUE.equals(FactionsConfig.US_UNITS_FRIENDLY.get())) {
                return true;
            }
            UUID otherOwner = getOwnerUuid(other);
            if (otherOwner != null && (myOwner.equals(otherOwner)
                    || com.poseidon.sem_classsystem.world.DepotSavedData.canAccess(sl, otherOwner, myOwner))) {
                return true;
            }
        }
        if (isFriendlyNpcFaction(self)) {
            if (other instanceof Player || other instanceof PmcUnitEntity
                    || other instanceof VdfUnitEntity || other instanceof AbstractVillager
                    || other instanceof IronGolem || isFriendlyNpcFaction(other)) {
                return true;
            }
        }
        return isAutonomousFactionUnit(self) && self.getClass().equals(other.getClass());
    }

    public static boolean isSameOwnerOrSquad(Mob unit, Player player) {
        UUID owner = getOwnerUuid(unit);
        return owner != null && owner.equals(player.getUUID());
    }

    public static boolean isValidTarget(Mob self, @Nullable LivingEntity target) {
        return target != null && target.isAlive() && !target.isSpectator()
                && !(target instanceof ArmorStand)
                && !isAllied(self, target) && self.canAttack(target);
    }

    /**
     * Strict enemy filter for drones/gunners/emplacements scanning LivingEntity.class:
     * never targets passive animals, pets, armor stands, or friendly-config factions.
     */
    public static boolean isAutoTargetableEnemy(Mob self, @Nullable LivingEntity target) {
        if (!isValidTarget(self, target)) {
            return false;
        }
        if (target == self.getTarget() || target == self.getLastHurtByMob()) {
            return true;
        }
        if (self instanceof PmcUnitEntity pmc && pmc.getOrder() == OrderType.ATTACK_THAT_TARGET
                && pmc.getAttackTargetId() == target.getId()) {
            return true;
        }
        if (target instanceof Enemy || target instanceof AbstractUnit || target instanceof VdfUnitEntity) {
            return true;
        }
        if (target instanceof Player player) {
            return !player.isCreative() && isHostileFaction(self);
        }
        return target instanceof Mob m && m.getTarget() != null && isAllied(self, m.getTarget());
    }

    public static int threatTier(@Nullable LivingEntity target) {
        return com.poseidon.sem_classsystem.entity.ai.UnitTargetPriority.tierOf(target);
    }

    public static double rankTargetScore(Mob self, LivingEntity cand, double distSq,
                                         @Nullable Entity vehicleAttacker) {
        return com.poseidon.sem_classsystem.entity.ai.UnitTargetPriority.weightedScoreSq(
                self, cand, distSq, vehicleAttacker);
    }
}
