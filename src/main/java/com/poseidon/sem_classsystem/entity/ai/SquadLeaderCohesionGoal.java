package com.poseidon.sem_classsystem.entity.ai;

import com.poseidon.sem_classsystem.config.ClassSystemConfig;
import com.poseidon.sem_classsystem.entity.Squads;
import com.poseidon.sem_classsystem.entity.UnitCrewPresentation;
import com.poseidon.sem_classsystem.entity.UnitDownedSupport;
import com.poseidon.sem_classsystem.needs.UnitNeeds;
import com.poseidon.sem_classsystem.veterancy.UnitVeterancy;
import com.poseidon.sem_classsystem.world.BrigadeSavedData;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.effect.MobEffectInstance;
import net.minecraft.world.effect.MobEffects;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.ai.goal.Goal;
import net.minecraft.world.phys.AABB;
import net.nekoyuni.SimpleEnemyMod.entity.ai.orders.OrderType;
import net.nekoyuni.SimpleEnemyMod.entity.unit.PmcUnitEntity;

import javax.annotation.Nullable;
import java.util.EnumSet;
import java.util.List;
import java.util.UUID;

// Squad Leader aura & fireteam cohesion AI for owned PMC/BHQ units:
// 1. Squad Leader: every 2s radiates combat cohesion (morale boost, Resistance I when
//    rank >= Cpl./Sgt. in combat) and shares active combat target intel with idle
//    same-squad teammates within 28m.
// 2. Squad Members: when free-roaming (not on explicit Hold/Follow/Move/Duty or mounted),
//    automatically stay in a staggered wedge formation near their Squad Leader instead of
//    drifting away across chunks.
public class SquadLeaderCohesionGoal extends Goal {

    private static final double AURA_RANGE = 24.0D;
    private static final double INTEL_RANGE = 28.0D;
    private static final double REGROUP_START_SQ = 11.0D * 11.0D;
    private static final double REGROUP_STOP_SQ = 5.5D * 5.5D;
    private static final double MAX_FOLLOW_SQ = 56.0D * 56.0D;

    private final PmcUnitEntity unit;
    @Nullable
    private PmcUnitEntity cachedLeader;
    private int auraCooldown = 20;
    private int repathTicks = 0;

    public SquadLeaderCohesionGoal(PmcUnitEntity unit) {
        this.unit = unit;
        this.setFlags(EnumSet.of(Flag.MOVE));
    }

    @Override
    public boolean canUse() {
        if (this.unit.level().isClientSide() || !this.unit.isAlive()
                || UnitDownedSupport.isDowned(this.unit)) {
            return false;
        }
        UUID owner = this.unit.getOwnerUUID();
        String sqId = Squads.squad(this.unit);
        if (owner == null || sqId.isEmpty() || !(this.unit.level() instanceof ServerLevel sl)) {
            return false;
        }
        BrigadeSavedData data = BrigadeSavedData.get(sl);
        var sq = data.getSquad(owner, sqId);
        if (sq == null || sq.leaderUuid() == null) {
            return false;
        }

        // Leader ticks its passive command aura & target sharing without taking MOVE flag
        if (this.unit.getUUID().equals(sq.leaderUuid())) {
            if (--this.auraCooldown <= 0) {
                this.auraCooldown = 40;
                tickLeaderAura(sl, owner, sqId);
            }
            return false;
        }

        // Non-leader cohesion: only regroup when not on explicit player order, duty, or mounted
        if (this.unit.isPassenger() || UnitCrewPresentation.shouldHideHeldWeapon(this.unit)) {
            return false;
        }
        if (UnitChunkDutyGoal.dutyOf(this.unit) != 0) {
            return false;
        }
        OrderType ord = this.unit.getOrder();
        if (ord == OrderType.HOLD_POSITION
                || ord == OrderType.FOLLOW_COMMANDER
                || ord == OrderType.MOVE_TO_POSITION
                || ord == OrderType.FORM_WEDGE
                || ord == OrderType.FORM_COLUMN
                || ord == OrderType.ATTACK_THAT_TARGET) {
            return false;
        }
        // Don't override active close-range combat
        LivingEntity target = this.unit.getTarget();
        if (target != null && target.isAlive() && this.unit.distanceToSqr(target) < 28.0D * 28.0D) {
            return false;
        }

        Entity rawLeader = sl.getEntity(sq.leaderUuid());
        if (!(rawLeader instanceof PmcUnitEntity leader) || !leader.isAlive()
                || UnitDownedSupport.isDowned(leader)) {
            return false;
        }
        double distSq = this.unit.distanceToSqr(leader);
        if (distSq < REGROUP_START_SQ || distSq > MAX_FOLLOW_SQ) {
            return false;
        }
        this.cachedLeader = leader;
        return true;
    }

    @Override
    public boolean canContinueToUse() {
        if (this.cachedLeader == null || !this.cachedLeader.isAlive()
                || !this.unit.isAlive() || this.unit.isPassenger()
                || UnitDownedSupport.isDowned(this.unit)) {
            return false;
        }
        if (UnitChunkDutyGoal.dutyOf(this.unit) != 0) return false;
        OrderType ord = this.unit.getOrder();
        if (ord != OrderType.FREE_FIRE && ord != OrderType.CEASE_FIRE) {
            return false;
        }
        LivingEntity target = this.unit.getTarget();
        if (target != null && target.isAlive() && this.unit.distanceToSqr(target) < 24.0D * 24.0D) {
            return false;
        }
        double distSq = this.unit.distanceToSqr(this.cachedLeader);
        return distSq > REGROUP_STOP_SQ && distSq <= MAX_FOLLOW_SQ;
    }

    @Override
    public void start() {
        this.repathTicks = 0;
    }

    @Override
    public void stop() {
        this.cachedLeader = null;
        this.unit.getNavigation().stop();
    }

    @Override
    public void tick() {
        if (this.cachedLeader == null) return;
        if (--this.repathTicks > 0 && !this.unit.getNavigation().isDone()) {
            return;
        }
        this.repathTicks = 12;

        // Compute staggered wedge slot behind leader using unit's formation index / id
        int slot = Math.max(1, (this.unit.getId() % 6) + 1);
        int side = (slot % 2 == 0) ? 1 : -1;
        int row = (slot + 1) / 2;
        double yawRad = Math.toRadians(this.cachedLeader.getYRot());
        double backX = Math.sin(yawRad);
        double backZ = -Math.cos(yawRad);
        double rightX = Math.cos(yawRad);
        double rightZ = Math.sin(yawRad);

        double wx = this.cachedLeader.getX() + backX * (row * 2.8D) + rightX * (side * row * 2.6D);
        double wy = this.cachedLeader.getY();
        double wz = this.cachedLeader.getZ() + backZ * (row * 2.8D) + rightZ * (side * row * 2.6D);
        double speed = this.unit.distanceToSqr(this.cachedLeader) > 22.0D * 22.0D ? 1.25D : 1.08D;
        this.unit.getNavigation().moveTo(wx, wy, wz, speed);
    }

    private void tickLeaderAura(ServerLevel level, UUID owner, String sqId) {
        int rank = UnitVeterancy.rank(this.unit);
        LivingEntity leaderTarget = this.unit.getTarget();
        boolean leaderInCombat = leaderTarget != null && leaderTarget.isAlive();
        AABB box = this.unit.getBoundingBox().inflate(INTEL_RANGE, 12.0D, INTEL_RANGE);
        List<PmcUnitEntity> mates = level.getEntitiesOfClass(PmcUnitEntity.class, box,
                m -> m != this.unit && m.isAlive() && !UnitDownedSupport.isDowned(m)
                        && owner.equals(m.getOwnerUUID())
                        && sqId.equals(Squads.squad(m)));
        if (mates.isEmpty()) return;

        for (PmcUnitEntity mate : mates) {
            double dSq = this.unit.distanceToSqr(mate);
            if (dSq <= AURA_RANGE * AURA_RANGE) {
                if (ClassSystemConfig.needsEnabled()) {
                    UnitNeeds.addMorale(mate, rank >= 3 ? 2 : 1);
                }
                if (leaderInCombat && rank >= 2) {
                    mate.addEffect(new MobEffectInstance(MobEffects.DAMAGE_RESISTANCE, 80, 0, false, false));
                }
            }
            // Share leader's target with idle squadmates on FREE_FIRE so squad focuses fire
            if (leaderInCombat
                    && mate.getOrder() != OrderType.CEASE_FIRE
                    && mate.getOrder() != OrderType.ATTACK_THAT_TARGET
                    && (mate.getTarget() == null || !mate.getTarget().isAlive())
                    && mate.canAttack(leaderTarget)) {
                mate.setTarget(leaderTarget);
            }
        }
    }
}
