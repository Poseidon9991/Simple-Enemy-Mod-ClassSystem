package com.poseidon.sem_classsystem.compat.sbw.ground;

import com.atsuishio.superbwarfare.entity.vehicle.base.VehicleEntity;
import com.poseidon.sem_classsystem.compat.sbw.HullClassifier;
import com.poseidon.sem_classsystem.compat.sbw.SbwWeaponSupport;
import com.poseidon.sem_classsystem.compat.sbw.UnitCrewAdapter;
import com.poseidon.sem_classsystem.compat.sbw.VehicleWeapons;
import com.poseidon.sem_classsystem.entity.UnitCrewPresentation;
import net.minecraft.core.BlockPos;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.ai.goal.Goal;
import net.minecraft.world.level.ClipContext;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;
import net.nekoyuni.SimpleEnemyMod.entity.ai.orders.OrderType;
import net.nekoyuni.SimpleEnemyMod.entity.unit.PmcUnitEntity;

import javax.annotation.Nullable;
import java.util.EnumSet;

// Infantry survival goal against enemy armored vehicles / attack aircraft:
// When a foot soldier WITHOUT an AT/AA launcher spots a hostile tank, IFV, SPAA, or attack heli
// with line of sight within 68m, instead of standing in the open plinking armor with small arms
// until blasted by the main cannon, the unit breaks contact, sprints to solid LoS-breaking cover
// away from the vehicle's firing axis, and ducks down until the armor passes or is destroyed.
public class EvadeArmorGoal extends Goal {

    private static final double THREAT_SCAN_RANGE = 68.0D;
    private static final double SAFE_DISENGAGE_RANGE_SQ = 82.0D * 82.0D;
    private static final double CLOSE_INFANTRY_SELF_DEFENSE_SQ = 16.0D * 16.0D;
    private static final int SCAN_INTERVAL = 12;

    private final Mob unit;
    @Nullable private VehicleEntity threatVehicle;
    @Nullable private Vec3 coverSpot;
    private int scanCooldown = 0;
    private int hiddenTicks = 0;
    private int repathTicks = 0;
    private boolean crouchingInCover = false;

    public EvadeArmorGoal(Mob unit) {
        this.unit = unit;
        this.setFlags(EnumSet.of(Flag.MOVE));
    }

    @Override
    public boolean canUse() {
        if (this.unit.level().isClientSide() || !this.unit.isAlive()) return false;
        if (this.unit.isPassenger() || UnitCrewPresentation.shouldHideHeldWeapon(this.unit)) return false;
        if (BoardVehicleGoal.hasAssignedVehicle(this.unit)) return false;
        if (isExplicitPlayerMoveOrFollow()) return false;

        if (--this.scanCooldown > 0) return false;
        this.scanCooldown = SCAN_INTERVAL;

        VehicleEntity threat = findArmoredThreat();
        if (threat == null) return false;

        // If unit DOES have a loaded AT/AA weapon for this threat, let SbwHandheldWeaponGoal destroy it!
        boolean air = HullClassifier.isHelicopterHull(threat) || HullClassifier.isAirplaneHull(threat);
        if (SbwWeaponSupport.hasAnyLoadedAntiArmorWeapon(this.unit, air)) {
            return false;
        }
        // Let infantry defend themselves if an exposed enemy foot soldier is right in their face
        LivingEntity curTarget = this.unit.getTarget();
        if (curTarget != null && curTarget.isAlive() && curTarget.getVehicle() == null
                && this.unit.distanceToSqr(curTarget) <= CLOSE_INFANTRY_SELF_DEFENSE_SQ) {
            return false;
        }

        this.threatVehicle = threat;
        this.coverSpot = findHardCoverSpot(threat);
        return this.coverSpot != null;
    }

    @Override
    public boolean canContinueToUse() {
        if (!this.unit.isAlive() || this.unit.isPassenger() || this.threatVehicle == null) return false;
        if (!this.threatVehicle.isAlive() || this.threatVehicle.isWreck()) return false;
        if (this.threatVehicle.getPassengers().isEmpty()) return false;
        if (isExplicitPlayerMoveOrFollow()) return false;
        if (this.unit.distanceToSqr(this.threatVehicle) > SAFE_DISENGAGE_RANGE_SQ) return false;

        boolean air = HullClassifier.isHelicopterHull(this.threatVehicle)
                || HullClassifier.isAirplaneHull(this.threatVehicle);
        if (SbwWeaponSupport.hasAnyLoadedAntiArmorWeapon(this.unit, air)) return false;

        // Defend self if an enemy foot soldier walks right up to us
        LivingEntity curTarget = this.unit.getTarget();
        if (curTarget != null && curTarget.isAlive() && curTarget.getVehicle() == null
                && this.unit.distanceToSqr(curTarget) <= CLOSE_INFANTRY_SELF_DEFENSE_SQ) {
            return false;
        }
        return this.hiddenTicks < 100; // stay tucked in cover up to 5s after vehicle loses LoS
    }

    @Override
    public void start() {
        this.hiddenTicks = 0;
        this.repathTicks = 0;
        this.crouchingInCover = false;
        dropArmorTarget();
        if (this.coverSpot != null) {
            this.unit.getNavigation().moveTo(this.coverSpot.x, this.coverSpot.y, this.coverSpot.z, 1.28D);
        }
    }

    @Override
    public void stop() {
        if (this.crouchingInCover) {
            this.unit.setShiftKeyDown(false);
            this.crouchingInCover = false;
        }
        this.threatVehicle = null;
        this.coverSpot = null;
        this.hiddenTicks = 0;
    }

    @Override
    public void tick() {
        if (this.threatVehicle == null) return;
        dropArmorTarget();

        boolean exposed = vehicleHasLineOfSightTo(this.threatVehicle, this.unit.getEyePosition());
        if (exposed) {
            this.hiddenTicks = 0;
            if (this.crouchingInCover) {
                this.unit.setShiftKeyDown(false);
                this.crouchingInCover = false;
            }
            if (this.coverSpot == null || this.unit.distanceToSqr(this.coverSpot) < 4.0D
                    || --this.repathTicks <= 0) {
                Vec3 fresh = findHardCoverSpot(this.threatVehicle);
                if (fresh != null) {
                    this.coverSpot = fresh;
                }
                this.repathTicks = 16;
                if (this.coverSpot != null) {
                    this.unit.getNavigation().moveTo(this.coverSpot.x, this.coverSpot.y, this.coverSpot.z, 1.28D);
                }
            }
        } else {
            this.hiddenTicks++;
            if (this.coverSpot == null || this.unit.distanceToSqr(this.coverSpot) <= 5.0D) {
                this.unit.getNavigation().stop();
                this.unit.setShiftKeyDown(true);
                this.crouchingInCover = true;
            } else if (--this.repathTicks <= 0) {
                this.repathTicks = 15;
                this.unit.getNavigation().moveTo(this.coverSpot.x, this.coverSpot.y, this.coverSpot.z, 1.20D);
            }
        }
    }

    private void dropArmorTarget() {
        LivingEntity t = this.unit.getTarget();
        if (t != null && t.getVehicle() == this.threatVehicle) {
            this.unit.setTarget(null);
        }
    }

    private boolean isExplicitPlayerMoveOrFollow() {
        if (this.unit instanceof PmcUnitEntity pmc && pmc.getOwnerUUID() != null) {
            OrderType ord = pmc.getOrder();
            return ord == OrderType.MOVE_TO_POSITION || ord == OrderType.FOLLOW_COMMANDER;
        }
        return false;
    }

    @Nullable
    private VehicleEntity findArmoredThreat() {
        // Quick check if current target is already inside a hostile armored vehicle
        LivingEntity curTarget = this.unit.getTarget();
        if (curTarget != null && curTarget.getVehicle() instanceof VehicleEntity tv
                && isDangerousArmor(tv)
                && this.unit.distanceToSqr(tv) <= THREAT_SCAN_RANGE * THREAT_SCAN_RANGE
                && vehicleHasLineOfSightTo(tv, this.unit.getEyePosition())) {
            return tv;
        }

        AABB box = this.unit.getBoundingBox().inflate(THREAT_SCAN_RANGE, 32.0D, THREAT_SCAN_RANGE);
        VehicleEntity nearest = null;
        double bestDistSq = THREAT_SCAN_RANGE * THREAT_SCAN_RANGE;
        for (VehicleEntity v : this.unit.level().getEntitiesOfClass(VehicleEntity.class, box,
                this::isDangerousArmor)) {
            double dSq = this.unit.distanceToSqr(v);
            if (dSq >= bestDistSq) continue;
            boolean hostileCrewed = false;
            for (Entity p : v.getPassengers()) {
                if (p instanceof LivingEntity le && le.isAlive() && UnitCrewAdapter.isValidTarget(this.unit, le)) {
                    hostileCrewed = true;
                    break;
                }
            }
            if (!hostileCrewed) continue;
            if (!vehicleHasLineOfSightTo(v, this.unit.getEyePosition())) continue;
            bestDistSq = dSq;
            nearest = v;
        }
        return nearest;
    }

    private boolean isDangerousArmor(VehicleEntity v) {
        if (!v.isAlive() || v.isWreck() || v.getPassengers().isEmpty()) return false;
        HullClassifier.Role role = HullClassifier.roleOf(v);
        if (role == HullClassifier.Role.TANK
                || role == HullClassifier.Role.IFV_APC
                || role == HullClassifier.Role.SPAA
                || role == HullClassifier.Role.ATTACK_HELI
                || role == HullClassifier.Role.PLANE_ATTACK
                || role == HullClassifier.Role.PLANE_GUNSHIP) {
            return true;
        }
        return VehicleWeapons.seatHasWeapon(v, 0);
    }

    @Nullable
    private Vec3 findHardCoverSpot(VehicleEntity threat) {
        Level level = this.unit.level();
        double awayX = this.unit.getX() - threat.getX();
        double awayZ = this.unit.getZ() - threat.getZ();
        double baseAng = Math.atan2(awayZ, awayX);

        Vec3 bestCover = null;
        double bestScore = Double.NEGATIVE_INFINITY;
        Vec3 bestFallback = null;
        double bestFallbackDist = Double.NEGATIVE_INFINITY;

        // Probe 12 directions biased away & perpendicular to vehicle, at 10m and 18m rings
        double[] radii = {10.0D, 18.0D, 25.0D};
        double[] angleOffsets = {0.0D, 0.55D, -0.55D, 1.15D, -1.15D, 1.65D, -1.65D};
        BlockPos.MutableBlockPos probe = new BlockPos.MutableBlockPos();

        for (double r : radii) {
            for (double off : angleOffsets) {
                double ang = baseAng + off;
                int bx = Mth.floor(this.unit.getX() + Math.cos(ang) * r);
                int bz = Mth.floor(this.unit.getZ() + Math.sin(ang) * r);
                if (!level.hasChunk(bx >> 4, bz >> 4)) continue;

                int groundY = findStandableY(level, bx, Mth.floor(this.unit.getY()), bz, probe);
                if (groundY == Integer.MIN_VALUE) continue;

                Vec3 candEye = new Vec3(bx + 0.5D, groundY + 1.3D, bz + 0.5D);
                double distFromThreatSq = candEye.distanceToSqr(threat.position());
                boolean breaksLos = !vehicleHasLineOfSightTo(threat, candEye);
                if (breaksLos) {
                    // Prefer closest cover that breaks LoS and moves away from the tank
                    double score = Math.sqrt(distFromThreatSq) - r * 0.7D;
                    if (score > bestScore) {
                        bestScore = score;
                        bestCover = new Vec3(bx + 0.5D, groundY, bz + 0.5D);
                    }
                } else if (distFromThreatSq > bestFallbackDist) {
                    bestFallbackDist = distFromThreatSq;
                    bestFallback = new Vec3(bx + 0.5D, groundY, bz + 0.5D);
                }
            }
            if (bestCover != null) break;
        }
        return bestCover != null ? bestCover : bestFallback;
    }

    private static int findStandableY(Level level, int x, int hintY, int z, BlockPos.MutableBlockPos m) {
        for (int dy = 4; dy >= -5; dy--) {
            int y = hintY + dy;
            m.set(x, y - 1, z);
            var floor = level.getBlockState(m);
            if (!floor.blocksMotion() || !floor.getFluidState().isEmpty()) continue;
            m.set(x, y, z);
            var feet = level.getBlockState(m);
            if (feet.blocksMotion() || !feet.getFluidState().isEmpty()) continue;
            m.set(x, y + 1, z);
            if (level.getBlockState(m).blocksMotion()) continue;
            return y;
        }
        return Integer.MIN_VALUE;
    }

    private static boolean vehicleHasLineOfSightTo(VehicleEntity veh, Vec3 point) {
        Vec3 from = veh.position().add(0.0D, Math.max(1.5D, veh.getBbHeight() * 0.75D), 0.0D);
        var hit = veh.level().clip(new ClipContext(
                from, point, ClipContext.Block.COLLIDER, ClipContext.Fluid.NONE, veh));
        return hit.getType() == HitResult.Type.MISS;
    }
}
