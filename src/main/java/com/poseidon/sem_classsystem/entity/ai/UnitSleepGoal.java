package com.poseidon.sem_classsystem.entity.ai;

import com.poseidon.sem_classsystem.block.FieldCotBlock;
import com.poseidon.sem_classsystem.block.FieldCotBlockEntity;
import com.poseidon.sem_classsystem.config.ClassSystemConfig;
import com.poseidon.sem_classsystem.needs.UnitNeeds;
import com.poseidon.sem_classsystem.registry.SemcsRegistries;
import com.poseidon.sem_classsystem.world.PlayerChunkClaims;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Holder;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.ai.goal.Goal;
import net.minecraft.world.entity.ai.village.poi.PoiManager;
import net.minecraft.world.entity.ai.village.poi.PoiTypes;
import net.minecraft.world.level.block.BedBlock;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import net.nekoyuni.SimpleEnemyMod.entity.ai.orders.OrderType;
import net.nekoyuni.SimpleEnemyMod.entity.unit.PmcUnitEntity;

import java.util.EnumSet;
import java.util.HashSet;
import java.util.Set;
import java.util.UUID;
import java.util.function.Predicate;

// Sleep cycle for owned units ([needs].enabled). An exhausted unit claims a
// free bed inside the OWNER's claimed chunks, walks over, and sleeps - day
// or night, so guard/patrol shifts rotate instead of stalling at sundown.
//
// Peaceful only: the goal never starts while the unit has a combat target,
// and an active follow/move order (whistle rally, map move order) suppresses
// it - those are explicit commands that outrank rest. Wakes on hurt (see
// UnitNeedsEvents) or when the order changes mid-nap.
//
// Priority 2, MOVE flag: ties UnitChunkDutyGoal, but duty yields to
// UnitNeeds.needsRest so an exhausted guard hands his post off cleanly
// instead of fighting the sleep goal for the MOVE flag.
public class UnitSleepGoal extends Goal {

    // Orders that mean "player needs you right now" - a unit carrying one of
    // these stays on its feet however tired it is.
    private static final Set<OrderType> BUSY_ORDERS = Set.of(
            OrderType.FOLLOW_COMMANDER, OrderType.FORM_WEDGE, OrderType.FORM_COLUMN,
            OrderType.MOVE_TO_POSITION, OrderType.ATTACK_THAT_TARGET);

    private static final int SCAN_TICKS = 60;
    private static final int BED_RECHECK_TICKS = 10;
    private static final int STUCK_TIMEOUT_TICKS = 45;
    private static final long BAD_BED_COOLDOWN_TICKS = 200L;
    private static final double REACH_SQR = 2.8 * 2.8;

    private final PmcUnitEntity unit;
    private final java.util.Map<Long, Long> badBedsUntil = new java.util.HashMap<>();
    private BlockPos bed;
    private int scanTicks = 0;
    private int sleepTicks = 0;
    private int bedRecheck = 0;
    private int stuckTicks = 0;
    private double lastApproachDistSq = Double.MAX_VALUE;

    public UnitSleepGoal(PmcUnitEntity unit) {
        this.unit = unit;
        this.setFlags(EnumSet.of(Flag.MOVE, Flag.JUMP));
    }

    @Override
    public boolean canUse() {
        if (this.scanTicks > 0) {
            this.scanTicks--;
        }
        if (!UnitNeeds.appliesTo(this.unit) || !this.unit.isAlive()
                || this.unit.isSleeping()) {
            return false;
        }
        // Tired enough to want a bunk?
        if (UnitNeeds.energy(this.unit) > UnitNeeds.EXHAUSTED_AT) {
            return false;
        }
        // Shift roster: DAY-shift units wait for night, NIGHT-shift for day.
        if (!UnitNeeds.canSleepNow(this.unit)) {
            return false;
        }
        // No sleeping mid-fight, mid-order, or during an active raid.
        if (this.unit.getTarget() != null || BUSY_ORDERS.contains(this.unit.getOrder())
                || UnitRaidDefenseGoal.isRaidActiveFor(this.unit)) {
            return false;
        }
        if (this.unit.isPassenger() && !UnitNeeds.canDismountForNeeds(this.unit)) {
            return false;
        }
        this.bed = findBed();
        return this.bed != null;
    }

    public static boolean canStepOutToBed(PmcUnitEntity unit) {
        if (!UnitNeeds.appliesTo(unit) || !unit.isAlive()
                || unit.isSleeping() || unit.getTarget() != null) {
            return false;
        }
        if (UnitNeeds.energy(unit) > UnitNeeds.EXHAUSTED_AT
                || !UnitNeeds.canSleepNow(unit)
                || BUSY_ORDERS.contains(unit.getOrder())
                || UnitRaidDefenseGoal.isRaidActiveFor(unit)
                || !UnitNeeds.canDismountForNeeds(unit)) {
            return false;
        }
        return findBedFor(unit, null) != null;
    }

    @Override
    public boolean canContinueToUse() {
        if (!this.unit.isAlive() || this.unit.isPassenger() || this.unit.getTarget() != null
                || BUSY_ORDERS.contains(this.unit.getOrder())
                || UnitRaidDefenseGoal.isRaidActiveFor(this.unit)
                || UnitNeeds.energy(this.unit) >= UnitNeeds.WAKE_AT) {
            return false;
        }
        if (this.unit.isSleeping()) {
            return true;
        }
        // Still walking to the bunk - bail if it vanished or got unclaimed.
        // bedUsable sweeps for competing claims, so re-verify on a cadence
        // instead of every tick.
        if (this.bed == null) {
            return false;
        }
        if (--this.bedRecheck <= 0) {
            this.bedRecheck = BED_RECHECK_TICKS;
            return bedUsable(this.bed);
        }
        return true;
    }

    @Override
    public void start() {
        this.stuckTicks = 0;
        this.lastApproachDistSq = Double.MAX_VALUE;
        if (this.unit.isPassenger()) {
            this.unit.stopRiding();
        }
        UnitNeeds.setOnNeedsBreak(this.unit, true);
        if (this.bed != null) {
            this.unit.getNavigation().moveTo(
                    this.bed.getX() + 0.5, this.bed.getY(), this.bed.getZ() + 0.5, 1.0D);
        }
    }

    @Override
    public void tick() {
        if (this.unit.tickCount % 40 == 0) {
            UnitNeeds.setOnNeedsBreak(this.unit, true);
        }
        if (this.unit.isSleeping()) {
            this.sleepTicks++;
            boolean onCot = this.bed != null
                    && this.unit.level().getBlockState(this.bed).getBlock() instanceof FieldCotBlock;
            int basePace = ClassSystemConfig.sleepEnergyTicks();
            int energyPace = onCot ? Math.max(20, (basePace * 2) / 3) : basePace;
            if (energyPace > 0 && this.sleepTicks % energyPace == 0) {
                UnitNeeds.restoreEnergy(this.unit);
                if (UnitNeeds.energy(this.unit) >= UnitNeeds.WAKE_AT) {
                    UnitNeeds.onRested(this.unit);
                    if (onCot) {
                        UnitNeeds.addMorale(this.unit, 5);
                    }
                }
            }
            // Wounded recovery: rest knits wounds slowly (slower than a medic).
            int healPace = ClassSystemConfig.sleepHealTicks();
            if (healPace > 0 && this.sleepTicks % healPace == 0
                    && this.unit.getHealth() < this.unit.getMaxHealth()) {
                this.unit.heal(1.0F);
            }
            // Drifting Z's every ~2s - our own translucent ZZZ particle.
            if (this.sleepTicks % 40 == 20
                    && this.unit.level() instanceof ServerLevel serverLevel) {
                serverLevel.sendParticles(SemcsRegistries.ZZZ_PARTICLE.get(),
                        this.unit.getX() + this.unit.getRandom().nextGaussian() * 0.15,
                        this.unit.getY() + 1.1,
                        this.unit.getZ() + this.unit.getRandom().nextGaussian() * 0.15,
                        1, 0.0D, 0.05D, 0.0D, 0.0D);
            }
            // Shift ends while asleep (day shift wakes at dawn) - let the
            // goal keep running until WAKE_AT only for AUTO; scheduled
            // units surface when their shift's rest window closes.
            if (this.unit.tickCount % 40 == 0 && !UnitNeeds.canSleepNow(this.unit)
                    && UnitNeeds.energy(this.unit) >= 10) {
                int reached = UnitNeeds.energy(this.unit);
                if (reached < UnitNeeds.WAKE_AT) {
                    UnitNeeds.onPartialRested(this.unit, reached, onCot);
                }
                UnitNeeds.wake(this.unit);
            }
            return;
        }
        if (this.bed == null) {
            return;
        }
        double dist = this.unit.distanceToSqr(
                this.bed.getX() + 0.5, this.bed.getY() + 0.5, this.bed.getZ() + 0.5);
        if (dist <= REACH_SQR) {
            // Claim the bunk, lie down. startSleeping sets the SLEEPING pose
            // and pins the unit to the bed position.
            UnitNeeds.claimBed(this.unit, this.bed);
            if (this.unit.level() instanceof ServerLevel sl
                    && sl.getBlockEntity(this.bed) instanceof FieldCotBlockEntity cot
                    && cot.shift() != UnitNeeds.SHIFT_AUTO) {
                UnitNeeds.setShift(this.unit, cot.shift());
            }
            this.unit.getNavigation().stop();
            this.unit.startSleeping(this.bed);
            this.sleepTicks = 0;
            this.stuckTicks = 0;
        } else {
            if (dist + 0.15D < this.lastApproachDistSq) {
                this.lastApproachDistSq = dist;
                this.stuckTicks = 0;
            } else {
                this.stuckTicks++;
            }
            if (this.unit.getNavigation().isDone()) {
                if (this.stuckTicks >= STUCK_TIMEOUT_TICKS) {
                    markBedUnreachable(this.bed);
                    return;
                }
                this.unit.getNavigation().moveTo(
                        this.bed.getX() + 0.5, this.bed.getY(), this.bed.getZ() + 0.5, 1.0D);
            } else if (this.stuckTicks >= STUCK_TIMEOUT_TICKS * 2) {
                markBedUnreachable(this.bed);
            }
        }
    }

    private void markBedUnreachable(BlockPos blocked) {
        if (blocked != null) {
            this.badBedsUntil.put(blocked.asLong(), this.unit.level().getGameTime() + BAD_BED_COOLDOWN_TICKS);
        }
        UnitNeeds.releaseBed(this.unit);
        this.unit.getNavigation().stop();
        this.bed = null;
        this.stuckTicks = 0;
    }

    private boolean isBedBlocked(long posLong) {
        Long until = this.badBedsUntil.get(posLong);
        if (until == null) {
            return false;
        }
        if (this.unit.level().getGameTime() >= until) {
            this.badBedsUntil.remove(posLong);
            return false;
        }
        return true;
    }

    @Override
    public void stop() {
        if (this.unit.isSleeping()) {
            this.unit.stopSleeping();
        }
        UnitNeeds.releaseBed(this.unit);
        UnitNeeds.setOnNeedsBreak(this.unit, false);
        this.bed = null;
        this.sleepTicks = 0;
        this.stuckTicks = 0;
        this.lastApproachDistSq = Double.MAX_VALUE;
    }

    // ---- bed search ------------------------------------------------------------

    // The unit's remembered bunk if it is still valid, else the nearest free
    // bed (villager POI system) inside the owner's claimed chunks. Beds that
    // are villager-occupied or already claimed by another tired unit are
    // skipped - everyone gets their own bunk.
    private BlockPos findBed() {
        if (this.scanTicks > 0) {
            return null;
        }
        this.scanTicks = SCAN_TICKS;
        long remembered = UnitNeeds.bedPos(this.unit);
        if (remembered != 0) {
            BlockPos pos = BlockPos.of(remembered);
            if (bedUsable(pos)) {
                return pos;
            }
            UnitNeeds.releaseBed(this.unit);
        }
        return findBedFor(this.unit, this.badBedsUntil);
    }

    private static BlockPos findBedFor(PmcUnitEntity unit, java.util.Map<Long, Long> badBedsUntil) {
        if (!(unit.level() instanceof ServerLevel level)) {
            return null;
        }
        UUID owner = unit.getOwnerUUID();
        if (owner == null) {
            return null;
        }
        String dim = level.dimension().location().toString();
        PlayerChunkClaims claims =
                PlayerChunkClaims.get(level.getServer().overworld());
        int radius = ClassSystemConfig.needsSearchRadius();
        Set<Long> claimed = claimedBedsNear(level, unit, unit.blockPosition(), radius * 2.0D);
        long now = level.getGameTime();
        BlockPos cotPos = StockpileSearch.findBlockEntity(unit, FieldCotBlockEntity.class,
                cot -> !claimed.contains(cot.getBlockPos().asLong())
                        && !isBedBlockedMap(badBedsUntil, now, cot.getBlockPos().asLong()));
        if (cotPos != null) {
            return cotPos;
        }
        Predicate<Holder<net.minecraft.world.entity.ai.village.poi.PoiType>> isBed =
                h -> h.is(PoiTypes.HOME);
        Predicate<BlockPos> inClaims = p -> claims.isClaimedBy(
                owner, dim, p.getX() >> 4, p.getZ() >> 4)
                && level.getBlockState(p).getBlock() instanceof BedBlock
                && !claimed.contains(p.asLong())
                && !isBedBlockedMap(badBedsUntil, now, p.asLong());
        return level.getPoiManager()
                .findAll(isBed, inClaims, unit.blockPosition(), radius,
                        PoiManager.Occupancy.HAS_SPACE)
                .min((a, b) -> Double.compare(
                        unit.distanceToSqr(Vec3.atCenterOf(a)),
                        unit.distanceToSqr(Vec3.atCenterOf(b))))
                .orElse(null);
    }

    private static boolean isBedBlockedMap(java.util.Map<Long, Long> badBedsUntil, long now, long posLong) {
        if (badBedsUntil == null) return false;
        Long until = badBedsUntil.get(posLong);
        if (until == null) return false;
        if (now >= until) {
            badBedsUntil.remove(posLong);
            return false;
        }
        return true;
    }

    // A bed counts only if the block still exists, it sits in a chunk the
    // owner claims, and no other unit has already claimed it.
    private boolean bedUsable(BlockPos pos) {
        if (!(this.unit.level() instanceof ServerLevel level)) {
            return false;
        }
        var block = level.getBlockState(pos).getBlock();
        if (!(block instanceof BedBlock) && !(block instanceof FieldCotBlock)) {
            return false;
        }
        UUID owner = this.unit.getOwnerUUID();
        String dim = level.dimension().location().toString();
        if (!PlayerChunkClaims.get(level.getServer().overworld())
                .isClaimedBy(owner, dim, pos.getX() >> 4, pos.getZ() >> 4)) {
            return false;
        }
        return !isBedBlocked(pos.asLong())
                && !claimedBedsNear(level, this.unit, pos, ClassSystemConfig.needsSearchRadius())
                .contains(pos.asLong());
    }

    // Bed positions currently claimed by OTHER units near a center point.
    // The scan centers on the bed, not the searcher - the competing
    // claimer is whoever is within reach of the bunk, and the old
    // unit-centered box could miss a claimer standing far from this unit.
    private static Set<Long> claimedBedsNear(ServerLevel level, PmcUnitEntity self, BlockPos center,
            double radius) {
        Set<Long> claimed = new HashSet<>();
        for (PmcUnitEntity other : level.getEntitiesOfClass(PmcUnitEntity.class,
                new AABB(center).inflate(radius))) {
            if (other != self) {
                long bp = UnitNeeds.bedPos(other);
                if (bp != 0) {
                    claimed.add(bp);
                }
            }
        }
        return claimed;
    }
}
