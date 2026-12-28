package com.poseidon.sem_classsystem.entity.ai;

import com.poseidon.sem_classsystem.compat.sbw.SbwCompat;
import com.poseidon.sem_classsystem.entity.VdfUnitEntity;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.boss.enderdragon.EnderDragon;
import net.minecraft.world.entity.boss.wither.WitherBoss;
import net.minecraft.world.entity.monster.AbstractIllager;
import net.minecraft.world.entity.monster.AbstractSkeleton;
import net.minecraft.world.entity.monster.Blaze;
import net.minecraft.world.entity.monster.Creeper;
import net.minecraft.world.entity.monster.Ghast;
import net.minecraft.world.entity.monster.Guardian;
import net.minecraft.world.entity.monster.Phantom;
import net.minecraft.world.entity.monster.Ravager;
import net.minecraft.world.entity.monster.Shulker;
import net.minecraft.world.entity.monster.Witch;
import net.minecraft.world.entity.monster.piglin.AbstractPiglin;
import net.minecraft.world.entity.player.Player;
import net.nekoyuni.SimpleEnemyMod.entity.unit.AbstractUnit;

import javax.annotation.Nullable;

// Shared threat-tier target prioritization for both infantry and vehicle/helicopter crew.
// Ensures units prioritize enemy combat vehicles and armed soldiers over vanilla zombies/mobs.
public final class UnitTargetPriority {

    public static final int TIER_BASIC_MOB = 1;
    public static final int TIER_DANGEROUS_MOB = 2;
    public static final int TIER_ARMED_UNIT = 3;
    public static final int TIER_VEHICLE_OR_BOSS = 4;

    private UnitTargetPriority() {}

    public static int tierOf(@Nullable LivingEntity target) {
        if (target == null) return 0;
        Entity ride = target.getVehicle();
        if (ride != null && SbwCompat.isVehicle(ride)) {
            return TIER_VEHICLE_OR_BOSS;
        }
        if (target instanceof WitherBoss || target instanceof EnderDragon || target instanceof Ravager) {
            return TIER_VEHICLE_OR_BOSS;
        }
        if (target instanceof AbstractUnit || target instanceof VdfUnitEntity) {
            return TIER_ARMED_UNIT;
        }
        if (target instanceof Player p && !p.isCreative() && !p.isSpectator()) {
            return TIER_ARMED_UNIT;
        }
        if (target instanceof Creeper
                || target instanceof AbstractIllager
                || target instanceof AbstractSkeleton
                || target instanceof Witch
                || target instanceof Blaze
                || target instanceof Ghast
                || target instanceof Phantom
                || target instanceof Guardian
                || target instanceof Shulker
                || target instanceof AbstractPiglin) {
            return TIER_DANGEROUS_MOB;
        }
        return TIER_BASIC_MOB;
    }

    public static boolean isLowPriorityMob(@Nullable LivingEntity target) {
        return target != null && tierOf(target) <= TIER_DANGEROUS_MOB;
    }

    public static double tierWeight(int tier) {
        return switch (tier) {
            case TIER_VEHICLE_OR_BOSS -> 0.10D;
            case TIER_ARMED_UNIT -> 0.25D;
            case TIER_DANGEROUS_MOB -> 0.85D;
            default -> 2.40D;
        };
    }

    public static double weightedScoreSq(Mob self, LivingEntity cand, double distSq,
                                         @Nullable Entity vehicleAttacker) {
        int tier = tierOf(cand);
        double score = Math.max(1.0D, distSq) * tierWeight(tier);
        if (cand == vehicleAttacker
                || (vehicleAttacker != null && cand.getVehicle() == vehicleAttacker)) {
            score *= 0.20D;
        }
        LivingEntity hurtBy = self.getLastHurtByMob();
        if (hurtBy != null && (cand == hurtBy || cand.getVehicle() == hurtBy.getVehicle())
                && (self.tickCount - self.getLastHurtByMobTimestamp()) <= 80) {
            score *= 0.28D;
        }
        return score;
    }
}
