package com.poseidon.sem_classsystem.compat.sbw;

import com.atsuishio.superbwarfare.entity.vehicle.MortarEntity;
import com.atsuishio.superbwarfare.init.ModItems;
import com.atsuishio.superbwarfare.item.projectile.MortarShellItem;
import com.poseidon.sem_classsystem.entity.UnitCrewPresentation;
import net.minecraft.core.BlockPos;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.ai.goal.Goal;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.phys.Vec3;
import net.minecraftforge.common.capabilities.ForgeCapabilities;
import net.minecraftforge.items.IItemHandler;

import javax.annotation.Nullable;
import java.util.EnumSet;
import java.util.List;

// Persistent mortar crew goal:
// - Survives quit/reload via UUID+BlockPos in persistentData NBT
// - Links allied spotters (SNIPERs / squadmates with LoS) + Tablet/Xaero fire missions
// - Pauses mortar to fight with rifle/pistol if rushed < 28 blocks, then re-mans once clear
public class ManMortarGoal extends Goal {

    private static final double WORK_RANGE_SQ = 4.2D * 4.2D;
    private static final double OVERRUN_DIST_SQ = 28.0D * 28.0D;
    private static final int RELOAD_COOLDOWN_TICKS = 70;
    private static final float AIM_TOLERANCE_DEG = 1.5F;

    private static volatile java.lang.reflect.Method mortarShootMethod;
    private static volatile boolean mortarShoot3Arg = false;
    private static volatile boolean mortarShootSearched = false;

    private static void shootMortar(MortarEntity mortar, LivingEntity shooter, String weapon, Vec3 targetPos) {
        if (!mortarShootSearched) {
            java.lang.reflect.Method found = null;
            boolean threeArg = false;
            try {
                found = MortarEntity.class.getMethod("vehicleShoot", LivingEntity.class, String.class, Vec3.class);
                threeArg = true;
            } catch (NoSuchMethodException ignored) {
                try {
                    found = MortarEntity.class.getMethod("vehicleShoot", LivingEntity.class, String.class);
                    threeArg = false;
                } catch (NoSuchMethodException ignored2) {
                }
            }
            mortarShootMethod = found;
            mortarShoot3Arg = threeArg;
            mortarShootSearched = true;
        }
        java.lang.reflect.Method m = mortarShootMethod;
        if (m == null) return;
        try {
            if (mortarShoot3Arg) {
                m.invoke(mortar, shooter, weapon, targetPos);
            } else {
                m.invoke(mortar, shooter, weapon);
            }
        } catch (Throwable ignored) {
        }
    }

    private final Mob unit;
    private MortarEntity mortar;
    private Vec3 pendingPos;
    private long nextShotGameTime = 0L;
    private Vec3 laidAimPos = null;
    private Vec3 cachedSpotPos = null;
    private int spotCooldown = 0;
    private int unresolvedTicks = 0;
    private int loadAnimTicks = 0;
    private Vec3 pendingFirePos = null;

    public ManMortarGoal(Mob unit) {
        this.unit = unit;
        this.setFlags(EnumSet.of(Flag.MOVE, Flag.LOOK));
    }

    @Override
    public boolean canUse() {
        if (this.unit.level().isClientSide() || this.unit.isPassenger()) return false;
        if (!UnitCrewAdapter.canUseMortars(this.unit)) return false;
        if (!MortarSupport.hasClaim(this.unit)) return false;
        if (MortarSupport.resolveClaimedType63(this.unit) != null) return false;

        // If an enemy is inside the mortar deadzone (< 28m), yield MOVE+LOOK so
        // the crew defends itself with firearms, then resumes once clear.
        LivingEntity closeThreat = this.unit.getTarget();
        if (closeThreat != null && closeThreat.isAlive()
                && this.unit.distanceToSqr(closeThreat) < OVERRUN_DIST_SQ) {
            return false;
        }

        MortarEntity resolved = MortarSupport.resolveClaimedMortar(this.unit);
        if (resolved != null) {
            if (!resolved.isAlive() || resolved.isWreck()) {
                MortarSupport.releaseClaim(this.unit);
                return false;
            }
            this.mortar = resolved;
            this.unresolvedTicks = 0;
            MortarSupport.updateClaimPos(this.unit, resolved);
            return true;
        }

        // Chunk/entity may still be loading after world rejoin: walk toward last known BlockPos
        BlockPos lastPos = MortarSupport.getClaimPos(this.unit);
        if (lastPos != null && this.unresolvedTicks < 400) {
            this.mortar = null;
            this.pendingPos = Vec3.atCenterOf(lastPos);
            return true;
        }
        return false;
    }

    @Override
    public boolean canContinueToUse() {
        if (this.unit.isPassenger() || !UnitCrewAdapter.canUseMortars(this.unit)) return false;
        if (!MortarSupport.hasClaim(this.unit)) return false;
        LivingEntity closeThreat = this.unit.getTarget();
        if (closeThreat != null && closeThreat.isAlive()
                && this.unit.distanceToSqr(closeThreat) < OVERRUN_DIST_SQ) {
            return false;
        }
        if (this.mortar != null) {
            if (!this.mortar.isAlive() || this.mortar.isWreck()) {
                MortarSupport.releaseClaim(this.unit);
                return false;
            }
            if (this.unit.tickCount % 20 == 0) {
                MortarSupport.updateClaimPos(this.unit, this.mortar);
            }
            return true;
        }
        return this.unresolvedTicks < 400;
    }

    @Override
    public boolean requiresUpdateEveryTick() {
        return true;
    }

    @Override
    public void stop() {
        if (this.mortar == null && this.unresolvedTicks >= 400) {
            MortarSupport.releaseClaim(this.unit);
        }
        this.mortar = null;
        this.pendingPos = null;
        this.laidAimPos = null;
        this.loadAnimTicks = 0;
        this.pendingFirePos = null;
        this.unresolvedTicks = 0;
        UnitCrewPresentation.clearCrewActivity(this.unit);
    }

    @Override
    public void tick() {
        if (this.mortar == null) {
            this.loadAnimTicks = 0;
            this.pendingFirePos = null;
            UnitCrewPresentation.clearCrewActivity(this.unit);
            if ((this.unresolvedTicks % 10) == 0) {
                MortarEntity resolved = MortarSupport.resolveClaimedMortar(this.unit);
                if (resolved != null && resolved.isAlive() && !resolved.isWreck()) {
                    this.mortar = resolved;
                    this.unresolvedTicks = 0;
                    MortarSupport.updateClaimPos(this.unit, resolved);
                    return;
                }
            }
            this.unresolvedTicks++;
            if (this.pendingPos != null && (this.unit.tickCount % 10 == 0 || this.unit.getNavigation().isDone())) {
                this.unit.getNavigation().moveTo(this.pendingPos.x, this.pendingPos.y, this.pendingPos.z, 1.0D);
            }
            return;
        }

        MortarSupport.stabilizeClaimed(this.mortar);

        if (this.unit.distanceToSqr(this.mortar) > WORK_RANGE_SQ) {
            this.loadAnimTicks = 0;
            this.pendingFirePos = null;
            UnitCrewPresentation.clearCrewActivity(this.unit);
            if (this.unit.tickCount % 10 == 0 || this.unit.getNavigation().isDone()) {
                this.unit.getNavigation().moveTo(this.mortar, 1.05D);
            }
            return;
        }
        this.unit.getNavigation().stop();
        this.unit.getLookControl().setLookAt(this.mortar, 30.0F, 30.0F);

        long now = this.unit.level().getGameTime();
        if (this.loadAnimTicks > 0) {
            this.loadAnimTicks--;
            if (this.loadAnimTicks == 0) {
                Vec3 fireTarget = this.pendingFirePos;
                this.pendingFirePos = null;
                UnitCrewPresentation.setCrewActivity(this.unit, UnitCrewPresentation.ACTIVITY_MANNING_MORTAR);
                if (fireTarget != null && this.mortar.getEntityData().get(MortarEntity.FIRE_TIME) == 0) {
                    if (MortarSupport.getActiveFireMission(this.unit) == null
                            && MortarSupport.isFriendlyNearImpact(this.unit, fireTarget)) {
                        return;
                    }
                    IItemHandler tubeInv = this.mortar.getCapability(ForgeCapabilities.ITEM_HANDLER).resolve().orElse(null);
                    if (tubeInv == null) return;
                    int shellMode = MortarSupport.getActiveFireMission(this.unit) != null
                            ? MortarSupport.getMissionShellMode(this.unit)
                            : com.poseidon.sem_classsystem.item.ArtilleryRadioItem.SHELL_AUTO;
                    ItemStack inTube = tubeInv.getStackInSlot(MortarSupport.TUBE_SLOT);
                    if (inTube.isEmpty() || !(inTube.getItem() instanceof MortarShellItem)) {
                        if (!inTube.isEmpty()) return; // tube blocked by non-shell item; don't consume & void a shell
                        ItemStack shell = MortarSupport.takeShell(this.unit, this.mortar, shellMode);
                        if (shell.isEmpty()) return;
                        ItemStack rem = tubeInv.insertItem(MortarSupport.TUBE_SLOT, shell, false);
                        if (!rem.isEmpty()) {
                            this.unit.spawnAtLocation(rem);
                            return;
                        }
                    }
                    shootMortar(this.mortar, this.unit, MortarSupport.WEAPON, fireTarget);
                    if (MortarSupport.getActiveFireMission(this.unit) != null) {
                        MortarSupport.consumeFireMissionRound(this.unit);
                    }
                    this.nextShotGameTime = now + RELOAD_COOLDOWN_TICKS;
                    this.laidAimPos = null; // re-solve & scatter next round
                }
            }
            return;
        }

        UnitCrewPresentation.setCrewActivity(this.unit, UnitCrewPresentation.ACTIVITY_MANNING_MORTAR);

        MortarSupport.snapMissionAutoYIfLoaded(this.unit);
        Vec3 targetPos = resolveIndirectTarget();
        if (targetPos == null) return;

        double maxRange = com.poseidon.sem_classsystem.config.ClassSystemConfig.sbwMortarMaxRange();
        if (this.mortar.distanceToSqr(targetPos) > maxRange * maxRange) {
            return;
        }

        boolean hasMission = MortarSupport.getActiveFireMission(this.unit) != null;
        if (this.laidAimPos == null || this.laidAimPos.distanceToSqr(targetPos) > 16.0D) {
            if (!hasMission && MortarSupport.isFriendlyNearImpact(this.unit, targetPos)) {
                return;
            }
            Vec3 dispersed = hasMission
                    ? MortarSupport.disperseByPattern(this.unit, targetPos,
                            MortarSupport.getMissionPatternMode(this.unit), 1.5D)
                    : MortarSupport.scatter(targetPos, this.unit.getRandom(), 4.5D);
            boolean preferHigh = !hasMission
                    || MortarSupport.getMissionArcMode(this.unit) != com.poseidon.sem_classsystem.item.ArtilleryRadioItem.ARC_FLAT;
            float[] aim = MortarSupport.solveAim(this.mortar, dispersed, preferHigh);
            if (aim == null) return;
            MortarSupport.aimAt(this.mortar, aim[0], aim[1]);
            this.laidAimPos = targetPos;
            return;
        }

        if (!MortarSupport.aimSettled(this.mortar, AIM_TOLERANCE_DEG)) {
            return;
        }

        if (now < this.nextShotGameTime || this.mortar.getEntityData().get(MortarEntity.FIRE_TIME) != 0) {
            return;
        }
        if (MortarSupport.getActiveFireMission(this.unit) == null
                && MortarSupport.isFriendlyNearImpact(this.unit, targetPos)) {
            return;
        }

        IItemHandler tubeInv = this.mortar.getCapability(ForgeCapabilities.ITEM_HANDLER).resolve().orElse(null);
        if (tubeInv == null) return;

        int shellMode = hasMission
                ? MortarSupport.getMissionShellMode(this.unit)
                : com.poseidon.sem_classsystem.item.ArtilleryRadioItem.SHELL_AUTO;
        ItemStack inTube = tubeInv.getStackInSlot(MortarSupport.TUBE_SLOT);
        if ((inTube.isEmpty() || !(inTube.getItem() instanceof MortarShellItem))
                && !MortarSupport.hasShell(this.unit, this.mortar, shellMode)) {
            return;
        }
        ItemStack displayShell = (!inTube.isEmpty() && inTube.getItem() instanceof MortarShellItem)
                ? inTube.copyWithCount(1)
                : new ItemStack(MortarSupport.mortarShellItemForMode(shellMode));
        this.pendingFirePos = targetPos;
        this.loadAnimTicks = UnitCrewPresentation.MORTAR_LOAD_TICKS;
        UnitCrewPresentation.setCrewOrdnance(this.unit, displayShell, this.unit.tickCount);
    }

    @Nullable
    private Vec3 resolveIndirectTarget() {
        Vec3 mission = MortarSupport.getActiveFireMission(this.unit);
        if (mission != null) {
            return mission;
        }
        LivingEntity live = this.unit.getTarget();
        if (UnitCrewAdapter.isValidTarget(this.unit, live)
                && this.unit.distanceToSqr(live) >= OVERRUN_DIST_SQ) {
            return live.position();
        }
        // Forward-observer & recon-drone spotter link (throttled to every 15 ticks)
        if (this.spotCooldown > 0) {
            this.spotCooldown--;
            return this.cachedSpotPos;
        }
        this.spotCooldown = 15;
        double maxRange = com.poseidon.sem_classsystem.config.ClassSystemConfig.sbwMortarMaxRange();
        Vec3 origin = this.mortar != null ? this.mortar.position() : this.unit.position();
        LivingEntity spotted = MortarSupport.findSpotterTarget(this.unit, origin, maxRange);
        this.cachedSpotPos = spotted != null ? spotted.position() : null;
        return this.cachedSpotPos;
    }
}
