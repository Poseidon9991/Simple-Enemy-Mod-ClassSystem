package com.poseidon.sem_classsystem.compat.sbw;

import com.atsuishio.superbwarfare.entity.vehicle.base.VehicleEntity;
import com.poseidon.sem_classsystem.config.ClassSystemConfig;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.phys.Vec3;

import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

// Lightweight enemy combined-arms coordinator (runs every 100 ticks per ServerLevel).
// Coordinates hostile indirect artillery fire missions onto spotted player vehicles/radars
// and points idle hostile aircraft at emitting radars or air-defense sites (SEAD/CAS priority).
public final class EnemyCommanderCoordinator {

    private static final long BATTERY_COOLDOWN_TICKS = 600L; // 30s between auto-missions per battery
    private static final Map<UUID, Long> COOLDOWNS = new ConcurrentHashMap<>();

    private EnemyCommanderCoordinator() {}

    public static void tick(ServerLevel level, List<VehicleEntity> vehicles, List<Mob> crewMobs) {
        if (!ClassSystemConfig.sbwHostileCombinedArmsEnabled()) return;
        long now = level.getGameTime();
        if (now % 100L != 0L) return;

        if (COOLDOWNS.size() > 512) {
            COOLDOWNS.entrySet().removeIf(e -> now >= e.getValue());
        }

        // Gather high-value player-aligned targets (emitting radars first, then AA/artillery/armored vehicles)
        VehicleEntity prioritySead = null;
        VehicleEntity priorityGround = null;
        for (VehicleEntity v : vehicles) {
            if (!v.isAlive() || v.isWreck()) continue;
            Mob crew = v.getFirstPassenger() instanceof Mob m ? m : null;
            if (crew == null || !UnitCrewAdapter.isOwned(crew)) continue;
            if (UltimaRatioCompat.isEmittingRadar(level, v)) {
                prioritySead = v;
            } else if (priorityGround == null && (HullClassifier.isAirDefense(v)
                    || HullClassifier.roleOf(v) == HullClassifier.Role.ARTILLERY
                    || HullClassifier.roleOf(v) == HullClassifier.Role.TANK)) {
                priorityGround = v;
            }
        }
        VehicleEntity strikeTarget = prioritySead != null ? prioritySead : priorityGround;
        if (strikeTarget == null) return;

        Vec3 targetPos = strikeTarget.position();

        // 1. Hostile artillery/mortars: assign fire missions if spotted by a hostile unit/vehicle within 160m
        boolean spotted = isSpottedByHostiles(strikeTarget, crewMobs, vehicles);
        if (spotted) {
            for (Mob mob : crewMobs) {
                if (!mob.isAlive() || !UnitCrewAdapter.isHostileFaction(mob)) continue;
                Long cd = COOLDOWNS.get(mob.getUUID());
                if (cd != null && now < cd) continue;
                if (MortarSupport.getActiveFireMission(mob) != null) continue;

                if (mob.getVehicle() instanceof VehicleEntity v && !v.isWreck()
                        && HullClassifier.roleOf(v) == HullClassifier.Role.ARTILLERY) {
                    double minR = VehicleWeapons.computeArtilleryMinRange(v);
                    double maxR = VehicleWeapons.computeArtilleryMaxRange(v);
                    double dSq = v.distanceToSqr(targetPos);
                    if (dSq >= minR * minR && dSq <= maxR * maxR) {
                        MortarSupport.setFireMission(mob, targetPos, now + 20L * 25L, 3, 0, 0, 0, false);
                        COOLDOWNS.put(mob.getUUID(), now + BATTERY_COOLDOWN_TICKS);
                    }
                } else if (MortarSupport.hasClaim(mob)) {
                    double maxR = MortarSupport.resolveClaimedType63(mob) != null
                            ? ClassSystemConfig.sbwType63MaxRange()
                            : ClassSystemConfig.sbwMortarMaxRange();
                    double dSq = mob.distanceToSqr(targetPos);
                    if (dSq >= 28.0D * 28.0D && dSq <= maxR * maxR) {
                        MortarSupport.setFireMission(mob, targetPos, now + 20L * 20L, 2, 0, 0, 0, false);
                        COOLDOWNS.put(mob.getUUID(), now + BATTERY_COOLDOWN_TICKS);
                    }
                }
            }
        }

        // 2. Hostile aircraft: prioritize emitting radar (SEAD), then air-defense/armor (CAS)
        if (prioritySead != null || spotted) {
            for (VehicleEntity v : vehicles) {
                if (!v.isAlive() || v.isWreck() || !HullClassifier.isAirHull(v)) continue;
                if (!(v.getFirstPassenger() instanceof Mob pilot) || !pilot.isAlive()
                        || !UnitCrewAdapter.isHostileFaction(pilot)) continue;
                Long cd = COOLDOWNS.get(pilot.getUUID());
                if (cd != null && now < cd) continue;
                if (MortarSupport.getActiveFireMission(pilot) != null) continue;
                if (v.distanceToSqr(strikeTarget) > 640.0D * 640.0D) continue;
                Entity targetCrew = strikeTarget.getFirstPassenger();
                if (targetCrew instanceof LivingEntity le && le.isAlive()) {
                    pilot.setTarget(le);
                }
                MortarSupport.setEntityFireMission(pilot, strikeTarget, now + 20L * 30L, 0, 0, 0, 0, 0);
                COOLDOWNS.put(pilot.getUUID(), now + BATTERY_COOLDOWN_TICKS);
            }
        }
    }

    private static boolean isSpottedByHostiles(VehicleEntity target, List<Mob> crewMobs, List<VehicleEntity> vehicles) {
        double spotSq = 160.0D * 160.0D;
        for (Mob m : crewMobs) {
            if (m.isAlive() && UnitCrewAdapter.isHostileFaction(m) && m.distanceToSqr(target) <= spotSq) {
                return true;
            }
        }
        for (VehicleEntity v : vehicles) {
            if (v.isAlive() && !v.isWreck() && v.getFirstPassenger() instanceof Mob m
                    && UnitCrewAdapter.isHostileFaction(m) && v.distanceToSqr(target) <= spotSq) {
                return true;
            }
        }
        return false;
    }

    public static void clearAll() {
        COOLDOWNS.clear();
    }
}
