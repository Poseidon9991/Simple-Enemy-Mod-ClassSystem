package com.poseidon.sem_classsystem.compat.sbw;

import com.atsuishio.superbwarfare.entity.vehicle.DroneEntity;
import com.atsuishio.superbwarfare.entity.vehicle.base.VehicleEntity;
import com.atsuishio.superbwarfare.tools.EntityFindUtil;
import com.poseidon.sem_classsystem.compat.sbw.ground.BoardVehicleGoal;
import com.poseidon.sem_classsystem.config.ClassSystemConfig;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.Registries;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.sounds.SoundSource;
import net.minecraft.util.Mth;
import net.minecraft.world.damagesource.DamageSource;
import net.minecraft.world.damagesource.DamageTypes;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.ai.goal.Goal;
import net.minecraft.world.level.ClipContext;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;
import net.nekoyuni.SimpleEnemyMod.entity.ai.orders.OrderType;
import net.nekoyuni.SimpleEnemyMod.entity.unit.PmcUnitEntity;

import javax.annotation.Nullable;
import java.util.EnumSet;
import java.util.List;

// 3D autonomous pilot AI for SBW DroneEntity:
// - Remote-controls claimed DroneEntity without locking pilot MOVE/LOOK (soldier stays mobile/fights)
// - Bomber mode: climbs high, leads moving targets, brakes before releasing with FF veto, RTBs if supply exists
// - FPV Kamikaze mode: honors DRONE_STRIKE waypoints, uses dynamic blast radius FF veto before terminal dive
// - Scout/Recon mode: orbits overhead feeding valid enemy targets to Mortars/ARTY + Xaero map
public class OperateDroneGoal extends Goal {

    private static final double OVERRUN_DIST_SQ = 16.0D * 16.0D;
    private static final double SPOT_RADIUS = 110.0D;

    private final Mob unit;
    private DroneEntity drone;
    private LivingEntity cachedTarget;
    private int scanCooldown = 0;
    private int spotCooldown = 0;
    private int deployCheckCooldown = 20;
    private long nextDropTick = 0L;
    private long nextReloadAttemptTick = 0L;
    private int unresolvedTicks = 0;

    public OperateDroneGoal(Mob unit) {
        this.unit = unit;
        // Do NOT lock Flag.MOVE so the soldier can follow squadmates, relocate, or sleep/eat while flying.
        this.setFlags(EnumSet.noneOf(Goal.Flag.class));
    }

    @Override
    public boolean canUse() {
        if (this.unit.level().isClientSide() || this.unit.isPassenger()) return false;
        if (!UnitCrewAdapter.canUseDrones(this.unit)) return false;
        if (MortarSupport.hasClaim(this.unit) || BoardVehicleGoal.hasAssignedVehicle(this.unit)) return false;

        LivingEntity closeThreat = this.unit.getTarget();
        if (closeThreat != null && closeThreat.isAlive() && this.unit.distanceToSqr(closeThreat) < OVERRUN_DIST_SQ) {
            return false;
        }

        if (!DroneSupport.hasClaim(this.unit)) {
            if (isCeaseFire()) {
                return false;
            }
            if (this.deployCheckCooldown > 0) {
                this.deployCheckCooldown--;
                return false;
            }
            this.deployCheckCooldown = 25;
            if (DroneSupport.hasDroneItem(this.unit)) {
                LivingEntity threat = resolveTarget(this.unit.position(), ClassSystemConfig.sbwDroneMaxRange());
                if (threat != null) {
                    DroneEntity launched = DroneSupport.tryDeployFromInventory(this.unit);
                    if (launched != null) {
                        this.drone = launched;
                        this.unresolvedTicks = 0;
                        return true;
                    }
                }
            }
            return false;
        }

        DroneEntity resolved = DroneSupport.resolveClaimedDrone(this.unit);
        if (resolved != null) {
            this.drone = resolved;
            this.unresolvedTicks = 0;
            DroneSupport.updateClaimPos(this.unit, resolved);
            return true;
        }
        return DroneSupport.getClaimPos(this.unit) != null && this.unresolvedTicks < 200;
    }

    @Override
    public boolean canContinueToUse() {
        if (this.unit.isPassenger() || !UnitCrewAdapter.canUseDrones(this.unit)) return false;
        if (!DroneSupport.hasClaim(this.unit)) return false;
        LivingEntity closeThreat = this.unit.getTarget();
        if (closeThreat != null && closeThreat.isAlive() && this.unit.distanceToSqr(closeThreat) < OVERRUN_DIST_SQ) {
            return false;
        }
        if (this.drone != null) {
            if (!this.drone.isAlive() || this.drone.isWreck()) {
                DroneSupport.releaseClaim(this.unit);
                return false;
            }
            if (this.unit.tickCount % 20 == 0) {
                DroneSupport.updateClaimPos(this.unit, this.drone);
            }
            return true;
        }
        return this.unresolvedTicks < 200;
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
        if (this.drone != null && this.drone.isAlive()) {
            DroneSupport.zeroDroneInputs(this.drone);
        }
        this.drone = null;
        this.cachedTarget = null;
        this.unresolvedTicks = 0;
    }

    @Override
    public void tick() {
        if (this.drone == null) {
            if (this.unit.tickCount % 10 == 0) {
                this.drone = DroneSupport.resolveClaimedDrone(this.unit);
                if (this.drone != null) {
                    this.unresolvedTicks = 0;
                    return;
                }
            }
            this.unresolvedTicks++;
            if (this.unresolvedTicks >= 200) {
                DroneSupport.releaseClaim(this.unit);
            }
            return;
        }
        if (!this.drone.isAlive() || this.drone.isWreck()) {
            DroneSupport.releaseClaim(this.unit);
            return;
        }
        // Yield cleanly if a human player took control via SBW Drone Monitor
        if (EntityFindUtil.findPlayer(this.drone.level(), this.drone.getEntityData().get(DroneEntity.CONTROLLER)) != null) {
            DroneSupport.releaseClaim(this.unit);
            return;
        }

        if (this.unit.getNavigation().isDone() && this.unit.getTarget() == null) {
            this.unit.getLookControl().setLookAt(this.drone, 15.0F, 15.0F);
        }

        long now = this.unit.level().getGameTime();
        double maxRange = ClassSystemConfig.sbwDroneMaxRange();

        if (!isCeaseFire()) {
            if (this.spotCooldown <= 0) {
                this.spotCooldown = 10;
                LivingEntity reconTarget = scanVisibleEnemyFromDrone(this.drone);
                if (reconTarget != null) {
                    DroneSupport.setSpottedTarget(this.unit, reconTarget, now + 80L);
                }
            } else {
                this.spotCooldown--;
            }
        }

        int ammo = this.drone.getAmmo();
        boolean kamikaze = this.drone.getEntityData().get(DroneEntity.IS_KAMIKAZE);
        Vec3 missionPos = DroneSupport.getActiveMission(this.unit);

        // Mode 1: Out of ammo + not on explicit mission -> RTB only when supply exists (cached 40t)
        if (ammo <= 0 && missionPos == null && now >= this.nextReloadAttemptTick) {
            if (now >= this.nextMunitionCheckTick) {
                this.cachedHasMunition = DroneSupport.hasCompatibleMunitionAvailable(this.unit, this.drone);
                this.nextMunitionCheckTick = now + 40L;
            }
            if (this.cachedHasMunition) {
                if (flyRtbAndReload(this.drone, now)) {
                    return;
                }
            } else {
                this.nextReloadAttemptTick = now + 120L;
            }
        }

        LivingEntity target = isCeaseFire() ? null : resolveTarget(this.unit.position(), maxRange);
        boolean kamikazeTerminal = ammo > 0 && kamikaze && (target != null || missionPos != null)
                && !this.drone.onGround();

        // Lift off vertically only when close to a solid block directly beneath the drone
        // (avoids sky-heightmap ceiling traps under roofs/trees and never hijacks FPV terminal dives).
        if (!kamikazeTerminal && (this.drone.onGround() || hasSolidFloorWithin(this.drone, 1.5D))) {
            DroneSupport.zeroDroneInputs(this.drone);
            if (this.drone.getDeltaMovement().y < 0.45D) {
                this.drone.setUpInputDown(true);
            }
            return;
        }

        if (isCeaseFire()) {
            orbitPoint(this.drone, this.unit.position(), 12.0D, 24.0D, now);
            return;
        }

        if (ammo > 0 && kamikaze) {
            tickKamikaze(this.drone, target, missionPos, now);
        } else if (ammo > 0) {
            tickBomber(this.drone, target, missionPos, now);
        } else {
            tickScout(this.drone, target, missionPos, now);
        }
    }

    private long nextMunitionCheckTick = 0L;
    private boolean cachedHasMunition = false;

    private static boolean hasSolidFloorWithin(DroneEntity drone, double clearance) {
        net.minecraft.core.BlockPos pos = drone.blockPosition();
        double y = drone.getY();
        for (int dy = 0; dy <= 2; dy++) {
            net.minecraft.core.BlockPos check = pos.below(dy);
            var st = drone.level().getBlockState(check);
            if (!st.isAir() && !st.getCollisionShape(drone.level(), check).isEmpty()) {
                double topY = check.getY() + 1.0D;
                if (y - topY < clearance) {
                    return true;
                }
                return false;
            }
        }
        return false;
    }

    private boolean isCeaseFire() {
        return this.unit instanceof PmcUnitEntity pmc && pmc.getOrder() == OrderType.CEASE_FIRE;
    }

    private boolean flyRtbAndReload(DroneEntity d, long now) {
        Vec3 hoverPoint = this.unit.position().add(0.0D, 2.3D, 0.0D);
        double distSq = d.distanceToSqr(hoverPoint);
        if (distSq <= 4.5D * 4.5D) {
            DroneSupport.zeroDroneInputs(d);
            if (DroneSupport.tryLoadFromSupply(this.unit, d)) {
                this.unit.level().playSound(null, this.unit.blockPosition(),
                        SoundEvents.DISPENSER_DISPENSE, SoundSource.NEUTRAL, 0.6F, 1.4F);
                return true;
            }
            this.nextReloadAttemptTick = now + 240L;
            return false;
        }
        boolean closeToPilot = horizDistSq(d.position(), hoverPoint) < 6.0D * 6.0D;
        steerDrone(d, hoverPoint, true, closeToPilot);
        return true;
    }

    private void tickKamikaze(DroneEntity d, @Nullable LivingEntity target, @Nullable Vec3 missionPos, long now) {
        Vec3 strikePos = missionPos != null
                ? missionPos
                : (target != null
                        ? (target.getVehicle() != null
                                ? target.getVehicle().getBoundingBox().getCenter()
                                : target.getBoundingBox().getCenter())
                        : null);

        if (strikePos == null) {
            orbitPoint(d, this.unit.position(), 12.0D, 24.0D, now);
            return;
        }

        double horizSq = horizDistSq(d.position(), strikePos);
        double ffRadius = DroneSupport.getKamikazeBlastRadius(d) + 2.0D;
        if (horizSq < 196.0D && isFriendlyDangerClose(strikePos, ffRadius)) {
            double holdAlt = Math.max(strikePos.y + 18.0D, d.getY());
            orbitPoint(d, new Vec3(strikePos.x, holdAlt, strikePos.z), 18.0D, 0.0D, now);
            return;
        }

        if (horizSq > 22.0D * 22.0D) {
            double cruiseY = safeCruiseY(d.level(), strikePos.x, strikePos.z, strikePos.y + 18.0D);
            steerDrone(d, new Vec3(strikePos.x, cruiseY, strikePos.z), false, false);
            return;
        }

        // Terminal dive: bypass +4m terrain floor so drone hits targets on ground/canopy cleanly
        steerDrone(d, strikePos, false, horizSq < 14.0D * 14.0D);
        double distSq = d.distanceToSqr(strikePos);
        if (distSq <= 3.0D * 3.0D) {
            detonateKamikaze(d);
            if (missionPos != null) {
                DroneSupport.clearMission(this.unit);
            }
        }
    }

    private void tickBomber(DroneEntity d, @Nullable LivingEntity target, @Nullable Vec3 missionPos, long now) {
        Vec3 dropTarget = missionPos;
        if (dropTarget == null && target != null) {
            double altDiff = Math.max(4.0D, d.getY() - target.getY());
            double fallTicks = Math.sqrt(2.0D * altDiff / 0.05D);
            Vec3 vel = target.getVehicle() != null ? target.getVehicle().getDeltaMovement() : target.getDeltaMovement();
            double leadTicks = Math.min(18.0D, fallTicks * 0.65D);
            dropTarget = target.position().add(vel.x * leadTicks, 0.0D, vel.z * leadTicks);
        }

        if (dropTarget == null) {
            orbitPoint(d, this.unit.position(), 12.0D, 22.0D, now);
            return;
        }

        double dropAlt = safeCruiseY(d.level(), dropTarget.x, dropTarget.z, dropTarget.y + 22.0D);
        Vec3 hoverOver = new Vec3(dropTarget.x, dropAlt, dropTarget.z);
        double horizSq = horizDistSq(d.position(), dropTarget);

        if (horizSq > 2.4D * 2.4D) {
            steerDrone(d, hoverOver, true, false);
            return;
        }

        DroneSupport.zeroDroneInputs(d);
        double dy = hoverOver.y - d.getY();
        double vy = d.getDeltaMovement().y;
        d.setUpInputDown(dy > 1.0D && vy < 0.45D);
        d.setDownInputDown(dy < -1.0D && vy > -0.45D);

        double horizSpeedSq = d.getDeltaMovement().horizontalDistanceSqr();
        if (horizSpeedSq < 0.04D && d.getY() >= dropTarget.y + 10.0D && now >= this.nextDropTick) {
            if (!MortarSupport.isFriendlyNearImpact(this.unit, dropTarget)) {
                DroneSupport.aiDropMunition(d, this.unit);
                this.unit.level().playSound(null, d.blockPosition(),
                        SoundEvents.DISPENSER_FAIL, SoundSource.NEUTRAL, 0.5F, 1.6F);
                this.nextDropTick = now + 22L;
                if (missionPos != null && d.getAmmo() <= 0) {
                    DroneSupport.clearMission(this.unit);
                }
            }
        }
    }

    private void tickScout(DroneEntity d, @Nullable LivingEntity target, @Nullable Vec3 missionPos, long now) {
        Vec3 center = missionPos != null ? missionPos
                : (target != null ? target.position() : this.unit.position());
        double radius = missionPos != null || target != null ? 18.0D : 14.0D;
        orbitPoint(d, center, radius, 28.0D, now);
    }

    private void orbitPoint(DroneEntity d, Vec3 center, double radius, double altAboveCenter, long now) {
        double angle = ((now % 240L) / 240.0D) * Math.PI * 2.0D;
        double wx = center.x + Math.cos(angle) * radius;
        double wz = center.z + Math.sin(angle) * radius;
        double wy = safeCruiseY(d.level(), wx, wz, center.y + altAboveCenter);
        steerDrone(d, new Vec3(wx, wy, wz), true, false);
    }

    private static void steerDrone(DroneEntity d, Vec3 target, boolean brakeClose, boolean bypassTerrainFloor) {
        double dx = target.x - d.getX();
        double dz = target.z - d.getZ();
        double horizDist = Math.hypot(dx, dz);

        if (horizDist > 0.6D) {
            float desiredYaw = Mth.wrapDegrees((float) (Mth.atan2(dz, dx) * Mth.RAD_TO_DEG) - 90.0F);
            float curYaw = Mth.wrapDegrees(d.getYRot());
            float diff = Mth.wrapDegrees(desiredYaw - curYaw);
            float step = Mth.clamp(diff, -14.0F, 14.0F);
            d.setYRot(curYaw + step);
        }

        double speedSq = d.getDeltaMovement().horizontalDistanceSqr();
        boolean far = horizDist > 8.5D;
        boolean closeBrake = brakeClose && horizDist < 5.5D && speedSq > 0.05D;
        d.setForwardInputDown(far || (!closeBrake && horizDist > 1.4D && (d.tickCount % 2 == 0)));
        d.setBackInputDown(closeBrake);
        d.setLeftInputDown(false);
        d.setRightInputDown(false);

        double minSafeY = target.y;
        if (!bypassTerrainFloor && horizDist > 1.0D) {
            double aheadX = d.getX() + (dx / horizDist) * Math.min(6.0D, horizDist);
            double aheadZ = d.getZ() + (dz / horizDist) * Math.min(6.0D, horizDist);
            BlockPos bpHere = BlockPos.containing(d.getX(), d.getY(), d.getZ());
            BlockPos bpAhead = BlockPos.containing(aheadX, d.getY(), aheadZ);
            if (d.level().isLoaded(bpHere) && d.level().isLoaded(bpAhead)) {
                int surfHere = d.level().getHeight(Heightmap.Types.MOTION_BLOCKING, bpHere.getX(), bpHere.getZ());
                int surfAhead = d.level().getHeight(Heightmap.Types.MOTION_BLOCKING, bpAhead.getX(), bpAhead.getZ());
                minSafeY = Math.max(target.y, Math.max(surfHere, surfAhead) + 4.0D);
            }
        }

        // Clamp vertical acceleration so SBW's unbounded holdTickY never exceeds crash threshold |vy| > 1.0
        double vy = d.getDeltaMovement().y;
        double dy = minSafeY - d.getY();
        d.setUpInputDown(dy > 0.8D && vy < 0.50D);
        d.setDownInputDown(dy < -0.9D && vy > -0.50D);
    }

    private static double safeCruiseY(Level level, double x, double z, double desiredY) {
        int bx = Mth.floor(x);
        int bz = Mth.floor(z);
        if (!level.hasChunk(bx >> 4, bz >> 4)) {
            return desiredY;
        }
        int terrainY = level.getHeight(Heightmap.Types.MOTION_BLOCKING, bx, bz);
        return Math.max(desiredY, terrainY + 12.0D);
    }

    private void detonateKamikaze(DroneEntity d) {
        DamageSource dmg = new DamageSource(
                d.level().registryAccess().registryOrThrow(Registries.DAMAGE_TYPE).getHolderOrThrow(DamageTypes.EXPLOSION),
                this.unit);
        d.hurt(dmg, 10000.0F);
    }

    private boolean isFriendlyDangerClose(Vec3 impact, double radius) {
        AABB box = new AABB(impact.x - radius, impact.y - radius * 0.75D, impact.z - radius,
                impact.x + radius, impact.y + radius * 0.75D, impact.z + radius);
        for (LivingEntity e : this.unit.level().getEntitiesOfClass(LivingEntity.class, box)) {
            if (e.isAlive() && UnitCrewAdapter.isAllied(this.unit, e)) {
                return true;
            }
        }
        return false;
    }

    @Nullable
    private LivingEntity resolveTarget(Vec3 origin, double maxRange) {
        double maxRangeSq = maxRange * maxRange;
        LivingEntity spotted = DroneSupport.getSpottedTarget(this.unit);
        if (UnitCrewAdapter.isAutoTargetableEnemy(this.unit, spotted)
                && spotted.distanceToSqr(origin) <= maxRangeSq
                && UnitCrewAdapter.threatTier(spotted) >= com.poseidon.sem_classsystem.entity.ai.UnitTargetPriority.TIER_ARMED_UNIT) {
            this.cachedTarget = spotted;
            return spotted;
        }
        if (UnitCrewAdapter.isAutoTargetableEnemy(this.unit, this.cachedTarget)
                && this.cachedTarget.distanceToSqr(origin) <= maxRangeSq
                && (UnitCrewAdapter.threatTier(this.cachedTarget) >= com.poseidon.sem_classsystem.entity.ai.UnitTargetPriority.TIER_ARMED_UNIT
                        || this.scanCooldown > 0)) {
            if (this.scanCooldown > 0) this.scanCooldown--;
            return this.cachedTarget;
        }
        if (this.scanCooldown > 0) {
            this.scanCooldown--;
            return UnitCrewAdapter.isAutoTargetableEnemy(this.unit, this.cachedTarget)
                    && this.cachedTarget.distanceToSqr(origin) <= maxRangeSq ? this.cachedTarget : null;
        }
        this.scanCooldown = 16;

        double scanR = Math.min(maxRange, 160.0D);
        AABB box = new AABB(origin.x - scanR, origin.y - 48.0D, origin.z - scanR,
                origin.x + scanR, origin.y + 64.0D, origin.z + scanR);
        List<LivingEntity> candidates = this.unit.level().getEntitiesOfClass(
                LivingEntity.class, box, e -> UnitCrewAdapter.isAutoTargetableEnemy(this.unit, e));
        LivingEntity best = null;
        double bestScore = Double.MAX_VALUE;
        for (LivingEntity cand : candidates) {
            double dSq = origin.distanceToSqr(cand.position());
            if (dSq > maxRangeSq) continue;
            double score = UnitCrewAdapter.rankTargetScore(this.unit, cand, dSq, null);
            Entity root = cand.getVehicle() != null ? cand.getVehicle() : cand;
            if (root instanceof VehicleEntity && !(root instanceof DroneEntity)) {
                score *= 0.45D;
            }
            if (score < bestScore) {
                bestScore = score;
                best = cand;
            }
        }
        this.cachedTarget = best;
        return best;
    }

    @Nullable
    private LivingEntity scanVisibleEnemyFromDrone(DroneEntity d) {
        AABB box = d.getBoundingBox().inflate(SPOT_RADIUS, 64.0D, SPOT_RADIUS);
        List<LivingEntity> list = d.level().getEntitiesOfClass(
                LivingEntity.class, box, e -> UnitCrewAdapter.isAutoTargetableEnemy(this.unit, e));
        LivingEntity best = null;
        double bestScore = Double.MAX_VALUE;
        Vec3 eye = d.position();
        for (LivingEntity cand : list) {
            double dSq = eye.distanceToSqr(cand.position());
            if (dSq > SPOT_RADIUS * SPOT_RADIUS) continue;
            double score = UnitCrewAdapter.rankTargetScore(this.unit, cand, dSq, null);
            Entity root = cand.getVehicle() != null ? cand.getVehicle() : cand;
            if (root instanceof VehicleEntity) score *= 0.55D;
            if (score >= bestScore) continue;
            if (d.level().clip(new ClipContext(eye, cand.getEyePosition(),
                    ClipContext.Block.COLLIDER, ClipContext.Fluid.NONE, d)).getType() != HitResult.Type.MISS) {
                continue;
            }
            bestScore = score;
            best = cand;
        }
        return best;
    }

    private static double horizDistSq(Vec3 a, Vec3 b) {
        double dx = a.x - b.x;
        double dz = a.z - b.z;
        return dx * dx + dz * dz;
    }
}
