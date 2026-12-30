package com.poseidon.sem_classsystem.compat.sbw.ground;

import com.atsuishio.superbwarfare.data.gun.GunData;
import com.atsuishio.superbwarfare.data.gun.GunProp;
import com.atsuishio.superbwarfare.entity.vehicle.Type63Entity;
import com.atsuishio.superbwarfare.entity.vehicle.utils.VehicleVecUtils;
import com.atsuishio.superbwarfare.init.ModSounds;
import com.atsuishio.superbwarfare.item.projectile.MediumRocketItem;
import com.poseidon.sem_classsystem.compat.sbw.MortarSupport;
import com.poseidon.sem_classsystem.compat.sbw.UnitCrewAdapter;
import com.poseidon.sem_classsystem.compat.sbw.VehicleMissileAim;
import com.poseidon.sem_classsystem.compat.sbw.VehicleWeapons;
import com.poseidon.sem_classsystem.entity.UnitCrewPresentation;
import com.poseidon.sem_classsystem.item.ArtilleryRadioItem;
import net.minecraft.sounds.SoundSource;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.ai.goal.Goal;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.phys.Vec3;
import net.nekoyuni.SimpleEnemyMod.entity.ai.orders.OrderType;
import net.nekoyuni.SimpleEnemyMod.entity.unit.PmcUnitEntity;

import java.util.EnumSet;

// Persistent crew AI for Type 63 107mm towed rocket artillery:
// - Shares persistent claim UUID/pos with MortarSupport across quit/reload
// - Extracts real MediumRocketItem rockets (owned) or issued HE rockets (enabled hostiles)
// - Elevates to indirect ballistic arc (TrajectoryCalculator), salvo-fires barrels with friendly-fire veto
// - Yields for rifle defense if rushed < 24 blocks, then re-mans automatically
public class ManType63Goal extends Goal {

    private static final double WORK_RANGE_SQ = 4.2D * 4.2D;
    private static final double OVERRUN_DIST_SQ = 24.0D * 24.0D;
    private static final double MIN_RANGE_SQ = 28.0D * 28.0D;
    private static final float AIM_TOLERANCE_DEG = 2.0F;

    private final Mob unit;
    private Type63Entity type63;
    private Vec3 pendingPos;
    private long nextSalvoTick = 0L;
    private int unresolvedTicks = 0;
    private LivingEntity cachedSpotTarget = null;
    private int spotCooldown = 0;
    private int loadAnimTicks = 0;
    private int pendingLoadShellMode = ArtilleryRadioItem.SHELL_AUTO;
    private Vec3 laidAimPos = null;
    private Vec3 laidScatteredPos = null;

    public ManType63Goal(Mob unit) {
        this.unit = unit;
        this.setFlags(EnumSet.of(Flag.MOVE, Flag.LOOK));
    }

    @Override
    public boolean canUse() {
        if (this.unit.level().isClientSide() || this.unit.isPassenger()) return false;
        if (!UnitCrewAdapter.canUseMortars(this.unit)) return false;
        if (!MortarSupport.hasClaim(this.unit)) return false;

        LivingEntity closeThreat = this.unit.getTarget();
        if (closeThreat != null && closeThreat.isAlive()
                && this.unit.distanceToSqr(closeThreat) <= OVERRUN_DIST_SQ) {
            return false;
        }

        Type63Entity resolved = MortarSupport.resolveClaimedType63(this.unit);
        if (resolved == null) {
            if (MortarSupport.resolveClaimedMortar(this.unit) != null) {
                return false;
            }
            var pos = MortarSupport.getClaimPos(this.unit);
            if (pos != null && this.unit.blockPosition().distSqr(pos) > 16.0D) {
                this.pendingPos = Vec3.atBottomCenterOf(pos);
                this.type63 = null;
                return true;
            }
            return false;
        }
        this.type63 = resolved;
        this.pendingPos = resolved.position();
        return true;
    }

    @Override
    public boolean canContinueToUse() {
        if (this.unit.isPassenger() || !UnitCrewAdapter.canUseMortars(this.unit)) return false;
        if (!MortarSupport.hasClaim(this.unit)) return false;
        LivingEntity closeThreat = this.unit.getTarget();
        if (closeThreat != null && closeThreat.isAlive()
                && this.unit.distanceToSqr(closeThreat) <= OVERRUN_DIST_SQ) {
            return false;
        }
        return this.type63 == null ? this.unresolvedTicks < 80 : this.type63.isAlive();
    }

    @Override
    public boolean requiresUpdateEveryTick() {
        return true;
    }

    @Override
    public void start() {
        this.unresolvedTicks = 0;
    }

    @Override
    public void stop() {
        if (this.type63 == null && this.unresolvedTicks >= 80) {
            MortarSupport.releaseClaim(this.unit);
        }
        this.unit.getNavigation().stop();
        this.type63 = null;
        this.pendingPos = null;
        this.laidAimPos = null;
        this.laidScatteredPos = null;
        this.loadAnimTicks = 0;
        this.unresolvedTicks = 0;
        UnitCrewPresentation.clearCrewActivity(this.unit);
    }

    @Override
    public void tick() {
        if (this.type63 == null) {
            this.loadAnimTicks = 0;
            UnitCrewPresentation.clearCrewActivity(this.unit);
            this.type63 = MortarSupport.resolveClaimedType63(this.unit);
            if (this.type63 == null) {
                if (this.pendingPos != null
                        && (this.unit.tickCount % 10 == 0 || this.unit.getNavigation().isDone())) {
                    this.unit.getNavigation().moveTo(this.pendingPos.x, this.pendingPos.y, this.pendingPos.z, 1.05D);
                }
                this.unresolvedTicks++;
                return;
            }
        }
        if (!this.type63.isAlive()) {
            this.loadAnimTicks = 0;
            UnitCrewPresentation.clearCrewActivity(this.unit);
            MortarSupport.releaseClaim(this.unit);
            return;
        }

        // Approach Type 63 within working distance
        if (this.unit.distanceToSqr(this.type63) > WORK_RANGE_SQ) {
            this.loadAnimTicks = 0;
            UnitCrewPresentation.clearCrewActivity(this.unit);
            if (this.unit.tickCount % 10 == 0 || this.unit.getNavigation().isDone()) {
                Vec3 mpos = this.type63.position();
                this.unit.getNavigation().moveTo(mpos.x, mpos.y, mpos.z, 1.05D);
            }
            this.unit.getLookControl().setLookAt(this.type63, 30.0F, 30.0F);
            return;
        }
        this.unit.getNavigation().stop();
        this.unit.getLookControl().setLookAt(this.type63, 25.0F, 25.0F);

        if (this.loadAnimTicks > 0) {
            this.loadAnimTicks--;
            if (this.loadAnimTicks == 0) {
                loadBarrels(this.pendingLoadShellMode);
                UnitCrewPresentation.setCrewActivity(this.unit, UnitCrewPresentation.ACTIVITY_MANNING_MORTAR);
            }
            return;
        }
        UnitCrewPresentation.setCrewActivity(this.unit, UnitCrewPresentation.ACTIVITY_MANNING_MORTAR);

        long now = this.unit.level().getGameTime();
        double maxRange = com.poseidon.sem_classsystem.config.ClassSystemConfig.sbwType63MaxRange();
        Vec3 missionPos = MortarSupport.snapMissionAutoYIfLoaded(this.unit);
        LivingEntity spotTarget = null;
        if (missionPos == null) {
            if (this.spotCooldown <= 0 || !UnitCrewAdapter.isValidTarget(this.unit, this.cachedSpotTarget)) {
                this.spotCooldown = 15;
                this.cachedSpotTarget = MortarSupport.findSpotterTarget(this.unit, this.type63.position(), maxRange);
            } else {
                this.spotCooldown--;
            }
            spotTarget = this.cachedSpotTarget;
            if (spotTarget == null) {
                LivingEntity selfTarget = this.unit.getTarget();
                if (UnitCrewAdapter.isValidTarget(this.unit, selfTarget)) {
                    spotTarget = selfTarget;
                }
            }
        }

        Vec3 aimPos = missionPos != null ? missionPos
                : (spotTarget != null ? spotTarget.getBoundingBox().getCenter() : null);
        if (aimPos == null) return;

        double distSq = this.type63.distanceToSqr(aimPos);
        if (distSq < MIN_RANGE_SQ || distSq > maxRange * maxRange) return;

        if (this.laidAimPos == null || this.laidScatteredPos == null
                || this.laidAimPos.distanceToSqr(aimPos) > 16.0D) {
            this.laidAimPos = aimPos;
            this.laidScatteredPos = missionPos != null
                    ? MortarSupport.disperseByPattern(this.unit, aimPos,
                            MortarSupport.getMissionPatternMode(this.unit), 1.5D)
                    : MortarSupport.scatter(aimPos, this.unit.getRandom(), 3.0D);
        }
        Vec3 scattered = this.laidScatteredPos;

        // Solve ballistic arc for Type 63 107mm rocket
        int shellMode = missionPos != null ? MortarSupport.getMissionShellMode(this.unit) : ArtilleryRadioItem.SHELL_AUTO;
        if (shellMode == ArtilleryRadioItem.SHELL_AUTO) {
            int autoMode = VehicleWeapons.resolveAutoArtilleryShellMode(this.type63, this.unit, aimPos);
            shellMode = (autoMode == ArtilleryRadioItem.SHELL_AP
                    || autoMode == ArtilleryRadioItem.SHELL_CM
                    || autoMode == ArtilleryRadioItem.SHELL_HE)
                    ? autoMode : ArtilleryRadioItem.SHELL_HE;
        }
        int loadedBarrel = findLoadedBarrel(shellMode);
        if (loadedBarrel < 0) {
            if (loadedBarrel == -2 || MortarSupport.hasMediumRocket(this.unit, this.type63)) {
                this.pendingLoadShellMode = shellMode;
                this.loadAnimTicks = UnitCrewPresentation.ROCKET_LOAD_TICKS;
                UnitCrewPresentation.setCrewOrdnance(
                        this.unit, new ItemStack(MortarSupport.rocketItemForShellMode(shellMode)), this.unit.tickCount);
            }
            return;
        }

        ItemStack barrelStack = this.type63.getItems().get(loadedBarrel);
        if (!(barrelStack.getItem() instanceof MediumRocketItem rocketItem)) return;
        GunData gun = this.type63.getGunData(rocketItem.type.toString());
        double vel = gun != null ? this.type63.getProjectileVelocity(gun) : 3.2D;
        double grav = 0.05D;
        if (gun != null) {
            try {
                grav = gun.get(GunProp.GRAVITY);
            } catch (Throwable ignored) {
            }
        }

        Vec3 shootPos = this.type63.getShootPos(1.0F);
        boolean preferHigh = missionPos == null
                || MortarSupport.getMissionArcMode(this.unit) != com.poseidon.sem_classsystem.item.ArtilleryRadioItem.ARC_FLAT;
        // Type63Entity clamps turretXRot to [-getTurretMaxPitch(), -getTurretMinPitch()] = [-60, +5]
        float minXRot = -Math.max(5.0F, this.type63.getTurretMaxPitch());
        float maxXRot = -this.type63.getTurretMinPitch();
        if (minXRot > maxXRot) {
            minXRot = -60.0F;
            maxXRot = 5.0F;
        }
        Vec3 launch = VehicleMissileAim.computeArtilleryAimVector(this.type63, shootPos, scattered, vel, grav, preferHigh);
        float targetPitch = launch != null ? (float) -VehicleVecUtils.getXRotFromVector(launch) : Float.NaN;
        if (launch == null || targetPitch < minXRot || targetPitch > maxXRot) {
            Vec3 altArc = VehicleMissileAim.computeArtilleryAimVector(this.type63, shootPos, scattered, vel, grav, !preferHigh);
            if (altArc != null) {
                float altPitch = (float) -VehicleVecUtils.getXRotFromVector(altArc);
                if (altPitch >= minXRot && altPitch <= maxXRot) {
                    launch = altArc;
                    targetPitch = altPitch;
                }
            }
        }
        if (launch == null || Float.isNaN(targetPitch) || targetPitch < minXRot || targetPitch > maxXRot) {
            if (!scattered.equals(aimPos)) {
                this.laidAimPos = aimPos;
                this.laidScatteredPos = aimPos;
                launch = VehicleMissileAim.computeArtilleryAimVector(this.type63, shootPos, aimPos, vel, grav, preferHigh);
                targetPitch = launch != null ? (float) -VehicleVecUtils.getXRotFromVector(launch) : Float.NaN;
                if (launch == null || targetPitch < minXRot || targetPitch > maxXRot) {
                    Vec3 altArc = VehicleMissileAim.computeArtilleryAimVector(this.type63, shootPos, aimPos, vel, grav, !preferHigh);
                    if (altArc != null) {
                        float altPitch = (float) -VehicleVecUtils.getXRotFromVector(altArc);
                        if (altPitch >= minXRot && altPitch <= maxXRot) {
                            launch = altArc;
                            targetPitch = altPitch;
                        }
                    }
                }
                scattered = aimPos;
            }
            if (launch == null || Float.isNaN(targetPitch) || targetPitch < minXRot || targetPitch > maxXRot) {
                this.laidAimPos = null;
                this.laidScatteredPos = null;
                return;
            }
        }

        float worldDesiredYaw = Mth.wrapDegrees(
                (float) (Mth.atan2(scattered.z - shootPos.z, scattered.x - shootPos.x) * Mth.RAD_TO_DEG) - 90.0F);
        float bodyYaw = Mth.wrapDegrees(this.type63.getYRot());
        float relYaw = Mth.degreesDifference(bodyYaw, worldDesiredYaw);
        if (Math.abs(relYaw) > 12.0F) {
            float step = Mth.clamp(relYaw, -4.0F, 4.0F);
            float nextBodyYaw = Mth.wrapDegrees(bodyYaw + step);
            this.type63.setYRot(nextBodyYaw);
            bodyYaw = nextBodyYaw;
            relYaw = Mth.degreesDifference(bodyYaw, worldDesiredYaw);
        }
        float clampedRelYaw = Mth.clamp(relYaw, -15.0F, 15.0F);
        this.type63.getEntityData().set(Type63Entity.TARGET_YAW, clampedRelYaw);
        this.type63.getEntityData().set(Type63Entity.TARGET_PITCH, targetPitch);

        float yawErr = Mth.degreesDifferenceAbs(this.type63.getTurretYRot(), clampedRelYaw);
        float pitchErr = Mth.degreesDifferenceAbs(this.type63.getTurretXRot(), targetPitch);
        if (Math.abs(relYaw) > 15.0F || yawErr > AIM_TOLERANCE_DEG || pitchErr > AIM_TOLERANCE_DEG) return;

        if (now < this.nextSalvoTick || com.poseidon.sem_classsystem.compat.sbw.SbwAiHooks.getType63Cooldown(this.type63) > 0) return;
        if (this.unit instanceof PmcUnitEntity pmc && pmc.getOrder() == OrderType.CEASE_FIRE) return;
        if (missionPos == null && MortarSupport.isFriendlyNearImpact(this.unit, scattered)) return;
        this.type63.shoot(null, loadedBarrel);
        this.type63.getItems().set(loadedBarrel, ItemStack.EMPTY);
        this.type63.setChanged();
        if (missionPos != null) {
            MortarSupport.consumeFireMissionRound(this.unit);
        }
        this.laidAimPos = null;
        this.laidScatteredPos = null;
        this.nextSalvoTick = now + 20L;
    }

    private int findLoadedBarrel(int shellMode) {
        var items = this.type63.getItems();
        int fallback = -1;
        boolean hasEmpty = false;
        for (int i = 0; i < items.size(); i++) {
            ItemStack s = items.get(i);
            if (s.isEmpty()) {
                hasEmpty = true;
                continue;
            }
            if (!(s.getItem() instanceof MediumRocketItem)) continue;
            if (MortarSupport.matchesRocketShellMode(s, shellMode)) {
                return i;
            }
            if (fallback < 0) {
                fallback = i;
            }
        }
        if (hasEmpty
                && (shellMode == ArtilleryRadioItem.SHELL_HE
                || shellMode == ArtilleryRadioItem.SHELL_AP
                || shellMode == ArtilleryRadioItem.SHELL_CM)
                && MortarSupport.hasMatchingMediumRocket(this.unit, this.type63, shellMode)) {
            return -2;
        }
        return fallback;
    }

    private void loadBarrels(int shellMode) {
        var items = this.type63.getItems();
        // Load a salvo batch (up to 4 empty barrels at once so cooldown stays responsive)
        int loaded = 0;
        for (int i = 0; i < items.size() && loaded < 4; i++) {
            if (!items.get(i).isEmpty()) continue;
            ItemStack rocket = MortarSupport.takeMediumRocket(this.unit, this.type63, shellMode);
            if (rocket.isEmpty()) break;
            rocket.setCount(1);
            items.set(i, rocket);
            loaded++;
        }
        if (loaded > 0) {
            this.type63.setChanged();
            this.type63.level().playSound(null, this.type63.getX(), this.type63.getY(), this.type63.getZ(),
                    ModSounds.TYPE_63_RELOAD.get(), SoundSource.BLOCKS, 1.0F,
                    0.95F + this.type63.getRandom().nextFloat() * 0.1F);
        }
    }
}
