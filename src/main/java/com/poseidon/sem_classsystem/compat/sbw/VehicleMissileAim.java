package com.poseidon.sem_classsystem.compat.sbw;

import com.atsuishio.superbwarfare.data.gun.GunData;
import com.atsuishio.superbwarfare.data.gun.GunProp;
import com.atsuishio.superbwarfare.data.gun.ProjectileInfo;
import com.atsuishio.superbwarfare.entity.vehicle.base.VehicleEntity;
import com.atsuishio.superbwarfare.tools.RangeTool;
import com.atsuishio.superbwarfare.tools.TrajectoryCalculator;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.phys.Vec3;

import javax.annotation.Nullable;
import java.util.List;
import java.util.Locale;

// AI aim overrides for vehicle weapons whose flight physics or firing doctrine do not
// match SBW's direct-fire turret solver (wire-guided ATGMs, zero-gravity seekers, and indirect artillery).
public final class VehicleMissileAim {

    public enum AimMode { BEAM_RIDER, SEEKER }

    private VehicleMissileAim() {}

    @Nullable
    public static Vec3 aimOverride(VehicleEntity vehicle, LivingEntity controller, Entity target) {
        AimMode mode = modeOfSelected(vehicle, controller);
        Vec3 targetPos = target.getBoundingBox().getCenter();
        if (mode != null) {
            if (mode == AimMode.BEAM_RIDER) {
                return targetPos.subtract(vehicle.getShootPosForHud(controller, 1.0F));
            }
            Vec3 shootPos = vehicle.getShootPos(controller, 1.0F);
            double velocity = vehicle.getProjectileVelocity(controller);
            if (velocity <= 0.0D) {
                return targetPos.subtract(shootPos);
            }
            try {
                Vec3 solution = RangeTool.calculateFiringSolution(
                        shootPos, targetPos, target.getDeltaMovement(), velocity, 0.0D);
                if (solution != null && solution.lengthSqr() > 1.0E-8D) {
                    return solution;
                }
            } catch (Throwable ignored) {
            }
            return targetPos.subtract(shootPos);
        }

        if (HullClassifier.roleOf(vehicle) == HullClassifier.Role.ARTILLERY) {
            Vec3 shootPos = vehicle.getShootPos(controller, 1.0F);
            int seat = vehicle.getSeatIndex(controller);
            GunData gun = seat >= 0 ? VehicleWeapons.gunData(vehicle, seat, vehicle.getSelectedWeapon(seat)) : null;
            double vel = vehicle.getProjectileVelocity(controller);
            double grav = vehicle.getProjectileGravity(controller);
            if (gun != null) {
                try {
                    if (vel <= 0.0D) vel = gun.get(GunProp.VELOCITY);
                    if (grav <= 0.0D) grav = gun.get(GunProp.GRAVITY);
                } catch (Throwable ignored) {
                }
            }
            if (grav <= 0.0D) grav = 0.05D;
            if (vel > 0.0D) {
                Vec3 sol = computeArtilleryAimVector(vehicle, shootPos, targetPos, vel, grav, true);
                if (sol != null) return sol;
            }
        }

        if (HullClassifier.isAirDefense(vehicle) || VehicleWeapons.isAirEntity(target)) {
            Vec3 shootPos = vehicle.getShootPos(controller, 1.0F);
            int seat = vehicle.getSeatIndex(controller);
            GunData gun = seat >= 0 ? VehicleWeapons.gunData(vehicle, seat, vehicle.getSelectedWeapon(seat)) : null;
            double vel = vehicle.getProjectileVelocity(controller);
            double grav = vehicle.getProjectileGravity(controller);
            if (gun != null) {
                try {
                    if (vel <= 0.0D) {
                        Double v = gun.get(GunProp.VELOCITY);
                        if (v != null) vel = v;
                    }
                    if (grav <= 0.0D) {
                        Double g = gun.get(GunProp.GRAVITY);
                        if (g != null) grav = g;
                    }
                } catch (Throwable ignored) {
                }
            }
            if (grav <= 0.0D) grav = 0.03D;
            if (vel > 0.0D && (target.getDeltaMovement().lengthSqr() > 0.002D
                    || shootPos.distanceToSqr(targetPos) > 40.0D * 40.0D)) {
                try {
                    Vec3 sol = RangeTool.calculateFiringSolution(
                            shootPos, targetPos, target.getDeltaMovement(), vel, Math.max(0.0D, grav));
                    if (sol != null && sol.lengthSqr() > 1.0E-8D) {
                        return sol;
                    }
                } catch (Throwable ignored) {
                }
            }
        }
        return null;
    }

    @Nullable
    public static Vec3 computeArtilleryAimVector(@Nullable VehicleEntity vehicle, Vec3 shootPos, Vec3 targetPos,
                                                   double velocity, double gravity, boolean preferHighArc) {
        if (velocity <= 0.0D) return null;
        double grav = Math.max(0.005D, gravity);
        // Match SBW ArtilleryEntity.resetTarget discrete-tick gravity drop compensation
        double dist = shootPos.distanceTo(targetPos);
        Vec3 compensated = targetPos.add(0.0D, -0.5D - 0.0015D * dist, 0.0D);
        try {
            List<Vec3> solutions = TrajectoryCalculator.INSTANCE.calculateShootVectors(
                    shootPos, compensated, velocity, grav);
            if (solutions != null && !solutions.isEmpty()) {
                // Note: SBW TrajectoryCalculator returns index 0 = flat arc, index 1 = high arc.
                // Always select by actual elevation angle rather than list order.
                Vec3 best = pickPitchReachableSolution(vehicle, solutions, preferHighArc);
                if (best != null && best.lengthSqr() > 1.0E-8D) {
                    return best;
                }
            }
        } catch (Throwable ignored) {
        }
        return null;
    }

    @Nullable
    private static Vec3 pickPitchReachableSolution(@Nullable VehicleEntity vehicle,
                                                   List<Vec3> solutions,
                                                   boolean preferHighArc) {
        boolean hasPitchBounds = vehicle != null && vehicle.getTurretMaxPitch() > vehicle.getTurretMinPitch();
        float minPitch = hasPitchBounds ? vehicle.getTurretMinPitch() : -89.0F;
        float maxPitch = hasPitchBounds ? vehicle.getTurretMaxPitch() : 89.0F;

        Vec3 bestReachable = null;
        double bestReachableElev = preferHighArc ? -Double.MAX_VALUE : Double.MAX_VALUE;
        Vec3 closestOutOfBounds = null;
        double smallestExcess = Double.MAX_VALUE;

        for (Vec3 sol : solutions) {
            if (sol == null || sol.lengthSqr() <= 1.0E-8D) continue;
            double horiz = Math.hypot(sol.x, sol.z);
            double elevDeg = Math.toDegrees(Math.atan2(sol.y, horiz));
            if (elevDeg >= minPitch - 0.25D && elevDeg <= maxPitch + 0.25D) {
                boolean better = preferHighArc
                        ? (elevDeg > bestReachableElev)
                        : (elevDeg < bestReachableElev);
                if (better) {
                    bestReachableElev = elevDeg;
                    bestReachable = sol;
                }
            } else {
                double excess = elevDeg > maxPitch ? (elevDeg - maxPitch) : (minPitch - elevDeg);
                if (excess < smallestExcess) {
                    smallestExcess = excess;
                    closestOutOfBounds = sol;
                }
            }
        }
        if (bestReachable != null) {
            return bestReachable;
        }
        // Only tolerate <= 1 deg clamp margin; larger pitch gaps would grossly overshoot/undershoot.
        return smallestExcess <= 1.0D ? closestOutOfBounds : null;
    }

    @Nullable
    public static AimMode modeOfSelected(VehicleEntity vehicle, LivingEntity controller) {
        try {
            int seat = vehicle.getSeatIndex(controller);
            if (seat < 0) return null;
            int weapon = vehicle.getSelectedWeapon(seat);
            GunData gun = VehicleWeapons.gunData(vehicle, seat, weapon);
            if (gun == null) return null;
            ProjectileInfo pi = gun.get(GunProp.PROJECTILE);
            if (pi == null || pi.getId() == null) return null;
            String id = pi.getId().toString().toLowerCase(Locale.ROOT);
            // Check AA / fire-and-forget seekers BEFORE generic "9m" ATGM prefix
            // (ru_9m336_missile and ru_9m100_missile are SAM seekers, not beam-riders).
            if (id.contains("9m336") || id.contains("9m100") || id.contains("fim_92")
                    || id.contains("igla") || id.contains("aster") || id.contains("mica")
                    || id.contains("meteor") || id.contains("sidewinder") || id.contains("stinger")
                    || id.contains("mistral") || id.contains("javelin") || id.contains("agm")
                    || id.contains("kh_39") || id.contains("kh39") || id.contains("lock_on")) {
                return AimMode.SEEKER;
            }
            if (id.contains("wire_guide") || id.contains("tow") || id.contains("at3")
                    || id.contains("kornet") || id.contains("malyutka") || id.contains("9m")) {
                return AimMode.BEAM_RIDER;
            }
            if (id.contains("missile")) {
                return AimMode.SEEKER;
            }
            return null;
        } catch (Throwable ignored) {
            return null;
        }
    }
}
