package com.poseidon.sem_classsystem.compat.sbw;

import com.atsuishio.superbwarfare.data.gun.GunData;
import com.atsuishio.superbwarfare.data.vehicle.subdata.SeatInfo;
import com.atsuishio.superbwarfare.entity.vehicle.base.VehicleEntity;
import com.poseidon.sem_classsystem.entity.ai.UnitTargetPriority;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.damagesource.DamageSource;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import net.nekoyuni.SimpleEnemyMod.entity.ai.orders.OrderType;
import net.nekoyuni.SimpleEnemyMod.entity.unit.PmcUnitEntity;

import javax.annotation.Nullable;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.WeakHashMap;

// Shared per-vehicle tactical blackboard so driver (seat 0) and gunners (seat 1+)
// engage coordinated targets, react immediately to whoever hit their vehicle,
// and align hull / helicopter broadside to support the active gunner.
public final class VehicleCrewCoordinator {

    private static final long ATTACKER_MEMORY_TICKS = 180L;
    private static final long TARGET_CACHE_TICKS = 12L;
    public static final double GROUND_ALERT_SCAN_RANGE = 140.0D;
    public static final double GROUND_RETURN_FIRE_RANGE = 165.0D;

    private static final class CrewBoard {
        @Nullable UUID attackerUuid;
        long attackerTick = Long.MIN_VALUE;
        @Nullable UUID primaryTargetUuid;
        long primaryScanTick = Long.MIN_VALUE;
        boolean primaryPreferAir = false;
        int primaryAirMode = 0;
        double primaryRange = 0.0D;
        @Nullable UUID softTargetUuid;
        long softScanTick = Long.MIN_VALUE;
        long lockWarnUntilTick = Long.MIN_VALUE;
        @Nullable Vec3 lockSourcePos;
        long lastDamageTick = Long.MIN_VALUE;
        long distressUntilTick = Long.MIN_VALUE;
        @Nullable UUID distressThreatUuid;
        String statusTag = "";
    }

    private static final Map<VehicleEntity, CrewBoard> BOARDS = new WeakHashMap<>();

    private VehicleCrewCoordinator() {}

    private static CrewBoard boardFor(VehicleEntity vehicle) {
        synchronized (BOARDS) {
            return BOARDS.computeIfAbsent(vehicle, k -> new CrewBoard());
        }
    }

    public static void recordDamageSource(VehicleEntity vehicle, DamageSource source) {
        recordHostileImpact(vehicle, source, true);
    }

    // Records any hostile hit (including 0-damage small-arms ricochets off tank armor).
    // Always updates attackerUuid + invalidates scan cache immediately; only updates lastDamageTick
    // when real hull damage landed so harmless rifle pings never waste smoke or trigger damage RTB.
    public static void recordHostileImpact(VehicleEntity vehicle, DamageSource source, boolean dealtDamage) {
        if (vehicle.level().isClientSide() || source == null) return;
        LivingEntity attacker = resolveLivingAttacker(source.getEntity());
        if (attacker == null) {
            attacker = resolveLivingAttacker(source.getDirectEntity());
        }
        if (attacker == null || !attacker.isAlive()) return;
        // Ignore friendly fire from our own crew/allies
        if (vehicle.getFirstPassenger() instanceof Mob pilot && UnitCrewAdapter.isAllied(pilot, attacker)) {
            return;
        }
        CrewBoard b = boardFor(vehicle);
        long now = vehicle.level().getGameTime();
        b.attackerUuid = attacker.getUUID();
        b.attackerTick = now;
        if (dealtDamage) {
            b.lastDamageTick = now;
        }
        // Force immediate threat re-evaluation on next tick
        b.primaryScanTick = Long.MIN_VALUE;
    }

    public static void recordLockWarning(@Nullable Entity target, boolean fullLock) {
        recordLockWarning(target, fullLock, null);
    }

    public static void recordLockWarning(@Nullable Entity target, boolean fullLock, @Nullable Vec3 sourcePos) {
        if (target == null || target.level().isClientSide()) return;
        VehicleEntity vehicle = target instanceof VehicleEntity v ? v
                : (target.getVehicle() instanceof VehicleEntity v ? v : null);
        if (vehicle == null || !vehicle.isAlive() || vehicle.isWreck()) return;
        long now = vehicle.level().getGameTime();
        long until = now + (fullLock ? 55L : 28L);
        CrewBoard b = boardFor(vehicle);
        if (until > b.lockWarnUntilTick) {
            b.lockWarnUntilTick = until;
        }
        if (sourcePos != null) {
            b.lockSourcePos = sourcePos;
        }
    }

    public static boolean hasActiveLockWarning(VehicleEntity vehicle) {
        synchronized (BOARDS) {
            CrewBoard b = BOARDS.get(vehicle);
            return b != null && vehicle.level().getGameTime() <= b.lockWarnUntilTick;
        }
    }

    @Nullable
    public static Vec3 getLockSourcePos(VehicleEntity vehicle) {
        synchronized (BOARDS) {
            CrewBoard b = BOARDS.get(vehicle);
            if (b != null && vehicle.level().getGameTime() <= b.lockWarnUntilTick) {
                return b.lockSourcePos;
            }
            return null;
        }
    }

    public static boolean wasDamagedRecently(VehicleEntity vehicle, long windowTicks) {
        synchronized (BOARDS) {
            CrewBoard b = BOARDS.get(vehicle);
            return b != null && (vehicle.level().getGameTime() - b.lastDamageTick) <= windowTicks;
        }
    }

    public static void recordAircraftDistress(VehicleEntity aircraft, @Nullable Entity threat) {
        if (aircraft.level().isClientSide()) return;
        CrewBoard b = boardFor(aircraft);
        b.distressUntilTick = aircraft.level().getGameTime() + 60L;
        if (threat != null && threat.isAlive()) {
            Entity root = threat.getVehicle() != null ? threat.getVehicle() : threat;
            b.distressThreatUuid = root.getUUID();
        }
    }

    // Fighter wingman mutual support: locates the bandit attacking a distressed allied aircraft
    // within maxRange (480m) so idle/CAP fighters scramble immediately to clear their wingman's six.
    @Nullable
    public static Entity findWingmanDistressTarget(ServerLevel level, VehicleEntity responder,
                                                   Mob pilot, double maxRange) {
        double maxRangeSq = maxRange * maxRange;
        long now = level.getGameTime();
        Entity best = null;
        double bestDistSq = Double.MAX_VALUE;
        for (VehicleEntity ally : SbwAiHooks.snapshotOf(level).vehicles) {
            if (ally == responder || !ally.isAlive() || ally.isWreck() || ally.onGround()) continue;
            if (!HullClassifier.isAirHull(ally)) continue;
            Mob allyPilot = ally.getFirstPassenger() instanceof Mob m ? m : null;
            if (allyPilot == null || !UnitCrewAdapter.isAllied(pilot, allyPilot)) continue;
            UUID threatId;
            long distressUntil;
            synchronized (BOARDS) {
                CrewBoard b = BOARDS.get(ally);
                if (b == null) continue;
                threatId = b.distressThreatUuid != null ? b.distressThreatUuid : b.attackerUuid;
                distressUntil = b.distressUntilTick;
            }
            if (now > distressUntil || threatId == null) continue;
            Entity threat = level.getEntity(threatId);
            if (threat == null || !threat.isAlive()) continue;
            double dSq = responder.distanceToSqr(threat);
            if (dSq > maxRangeSq) continue;
            if (!VehicleWeapons.isValidAirDefenseTarget(pilot, threat)) continue;
            if (dSq < bestDistSq) {
                bestDistSq = dSq;
                best = threat;
            }
        }
        return best;
    }

    public static void setVehicleStatus(VehicleEntity vehicle, String status) {
        boardFor(vehicle).statusTag = status != null ? status : "";
    }

    public static String getVehicleStatus(VehicleEntity vehicle) {
        synchronized (BOARDS) {
            CrewBoard b = BOARDS.get(vehicle);
            return b != null && b.statusTag != null ? b.statusTag : "";
        }
    }

    public static void clearCombatState(VehicleEntity vehicle) {
        synchronized (BOARDS) {
            CrewBoard b = BOARDS.get(vehicle);
            if (b != null) {
                b.attackerUuid = null;
                b.attackerTick = Long.MIN_VALUE;
                b.primaryTargetUuid = null;
                b.primaryScanTick = Long.MIN_VALUE;
                b.softTargetUuid = null;
                b.softScanTick = Long.MIN_VALUE;
            }
        }
        vehicle.setAiTurretTargetUUID("");
        vehicle.getEntityData().set(VehicleEntity.AI_PASSENGER_WEAPON_TARGET_UUID, "");
        for (Entity p : vehicle.getPassengers()) {
            if (p instanceof Mob m && m.isAlive() && UnitCrewAdapter.isCrewCapable(m)) {
                m.setTarget(null);
                UnitCrewAdapter.setInCombat(m, false);
                if (m instanceof PmcUnitEntity pmc) {
                    pmc.getPersistentData().remove(com.poseidon.sem_classsystem.compat.TurretAllyCompat.NBT_ATTACK_VEHICLE_ID);
                    if (pmc.getOrder() == OrderType.ATTACK_THAT_TARGET) {
                        pmc.setAttackTargetId(-1);
                        pmc.setOrder(OrderType.FREE_FIRE);
                    }
                }
            }
        }
    }

    @Nullable
    private static LivingEntity resolveLivingAttacker(@Nullable Entity raw) {
        if (raw == null) return null;
        if (raw instanceof LivingEntity le) return le;
        if (raw instanceof net.minecraft.world.entity.projectile.Projectile proj) {
            Entity owner = proj.getOwner();
            if (owner != null && owner != raw) {
                return resolveLivingAttacker(owner);
            }
        }
        if (raw instanceof VehicleEntity v && v.getFirstPassenger() instanceof LivingEntity driver) {
            return driver;
        }
        return null;
    }

    // Pure gunfire/ricochet alert predicate (unit-testable): allows ground vehicles to react immediately
    // to enemies shooting at them or nearby allies even beyond normal passive spotting range.
    public static boolean shouldDetectCandidateAtDistSq(boolean isRecentAttacker, boolean activelyTargetingUs,
                                                        boolean enemyInCombat, double distSq,
                                                        double baseRangeSq, double alertRangeSq,
                                                        double returnFireRangeSq) {
        if (distSq <= baseRangeSq) return true;
        if (isRecentAttacker && distSq <= returnFireRangeSq) return true;
        return (activelyTargetingUs || enemyInCombat) && distSq <= alertRangeSq;
    }

    private static boolean isTargetingVehicleOrAlly(VehicleEntity vehicle, Mob requester, LivingEntity cand) {
        if (!(cand instanceof Mob m)) return false;
        LivingEntity tgt = m.getTarget();
        if (tgt == null) return false;
        return tgt == requester || tgt.getVehicle() == vehicle || UnitCrewAdapter.isAllied(requester, tgt);
    }

    private static boolean isHostileUnitInCombat(LivingEntity cand) {
        return cand instanceof net.nekoyuni.SimpleEnemyMod.entity.unit.AbstractUnit au && au.isInCombat();
    }

    @Nullable
    public static LivingEntity getRecentAttacker(VehicleEntity vehicle, Mob crew) {
        if (!(vehicle.level() instanceof ServerLevel sl)) return null;
        CrewBoard b = boardFor(vehicle);
        if (b.attackerUuid == null) return null;
        if (sl.getGameTime() - b.attackerTick > ATTACKER_MEMORY_TICKS) {
            b.attackerUuid = null;
            return null;
        }
        Entity e = sl.getEntity(b.attackerUuid);
        if (e instanceof LivingEntity le && UnitCrewAdapter.isValidTarget(crew, le)) {
            return le;
        }
        if (e instanceof VehicleEntity v && v.getFirstPassenger() instanceof LivingEntity le
                && UnitCrewAdapter.isValidTarget(crew, le)) {
            return le;
        }
        return null;
    }

    // Resolves one shared primary combat target for the entire vehicle crew.
    // Priority: Designated order > SEAD/Air threats > Active attacker / enemy vehicles > Armed units > Vanilla mobs.
    @Nullable
    public static LivingEntity resolvePrimaryTarget(VehicleEntity vehicle, Mob requester,
                                                    double range, boolean preferAir) {
        return resolvePrimaryTarget(vehicle, requester, range, preferAir, 0);
    }

    // airMode: 0 = MULTIROLE, 1 = CAP (air-only), 2 = CAS (ground-only). Explicit ATTACK_THAT_TARGET always overrides.
    @Nullable
    public static LivingEntity resolvePrimaryTarget(VehicleEntity vehicle, Mob requester,
                                                    double range, boolean preferAir, int airMode) {
        double rangeSq = range * range;

        // 1. Requester or any seated PMC with an explicit ATTACK_THAT_TARGET or designated target vehicle commands the whole crew
        if (requester instanceof PmcUnitEntity reqPmc) {
            LivingEntity reqDes = resolveExplicitLivingFromPmc(vehicle, requester, reqPmc);
            if (reqDes != null) {
                syncPrimaryToCrew(vehicle, reqDes);
                return reqDes;
            }
        }
        for (Entity p : vehicle.getPassengers()) {
            if (p instanceof PmcUnitEntity pmc && pmc != requester) {
                LivingEntity des = resolveExplicitLivingFromPmc(vehicle, requester, pmc);
                if (des != null) {
                    syncPrimaryToCrew(vehicle, des);
                    return des;
                }
            }
        }

        boolean isAirVeh = HullClassifier.isAirHull(vehicle);
        double alertRange = isAirVeh ? range : Math.max(range, GROUND_ALERT_SCAN_RANGE);
        double returnFireRange = isAirVeh ? range : Math.max(range, GROUND_RETURN_FIRE_RANGE);
        double alertRangeSq = alertRange * alertRange;
        double returnFireRangeSq = returnFireRange * returnFireRange;

        long now = vehicle.level().getGameTime();
        CrewBoard board = boardFor(vehicle);
        LivingEntity recentAttacker = getRecentAttacker(vehicle, requester);
        LivingEntity cached = resolveByUuid(vehicle, board.primaryTargetUuid);
        boolean crewThermal = crewHasThermalSight(vehicle, requester);
        boolean cachedMatchesMode = cached != null
                && (airMode == 0
                || (airMode == 1 && VehicleWeapons.isAirEntity(cached))
                || (airMode == 2 && !VehicleWeapons.isAirEntity(cached)));
        boolean cachedSmokeBlocked = cached != null && !crewThermal
                && !VehicleWeapons.isAirEntity(cached)
                && com.poseidon.sem_classsystem.world.SmokeVision.isBlockedBySmoke(
                        vehicle.level(), vehicle.getEyePosition(), cached.getEyePosition());
        boolean cachedInRange = cached != null && shouldDetectCandidateAtDistSq(
                cached == recentAttacker,
                isTargetingVehicleOrAlly(vehicle, requester, cached),
                isHostileUnitInCombat(cached),
                vehicle.distanceToSqr(cached),
                rangeSq, alertRangeSq, returnFireRangeSq);
        boolean cachedValid = cachedMatchesMode && !cachedSmokeBlocked
                && UnitCrewAdapter.isValidTarget(requester, cached)
                && cachedInRange;

        boolean sameProfile = board.primaryPreferAir == preferAir
                && board.primaryAirMode == airMode
                && board.primaryRange >= range - 1.0D;
        if (cachedValid && sameProfile && (now - board.primaryScanTick) < TARGET_CACHE_TICKS) {
            if (requester.getTarget() != cached) {
                requester.setTarget(cached);
            }
            return cached;
        }
        if (cachedValid && sameProfile && UnitTargetPriority.tierOf(cached) >= UnitTargetPriority.TIER_ARMED_UNIT
                && (now - board.primaryScanTick) < 30L) {
            if (recentAttacker == null || recentAttacker == cached
                    || UnitTargetPriority.tierOf(recentAttacker) <= UnitTargetPriority.tierOf(cached)) {
                if (requester.getTarget() != cached) {
                    requester.setTarget(cached);
                }
                return cached;
            }
        }

        board.primaryScanTick = now;
        board.primaryPreferAir = preferAir;
        board.primaryAirMode = airMode;
        board.primaryRange = range;
        boolean planeHasHarm = HullClassifier.isAirplaneHull(vehicle) && VehicleWeapons.planeHasHarmAmmo(vehicle, 0);
        ServerLevel sl = vehicle.level() instanceof ServerLevel s ? s : null;
        double verticalScan = isAirVeh ? Math.max(180.0D, range * 0.70D) : 72.0D;
        AABB box = vehicle.getBoundingBox().inflate(alertRange, verticalScan, alertRange);
        List<LivingEntity> candidates = vehicle.level().getEntitiesOfClass(
                LivingEntity.class, box, e -> UnitCrewAdapter.isAutoTargetableEnemy(requester, e));
        if (recentAttacker != null && UnitCrewAdapter.isAutoTargetableEnemy(requester, recentAttacker)
                && vehicle.distanceToSqr(recentAttacker) <= returnFireRangeSq
                && !candidates.contains(recentAttacker)) {
            candidates = new java.util.ArrayList<>(candidates);
            candidates.add(recentAttacker);
        }

        LivingEntity best = null;
        double bestScore = Double.MAX_VALUE;
        for (LivingEntity cand : candidates) {
            double dSq = vehicle.distanceToSqr(cand);
            boolean isAttacker = cand == recentAttacker;
            boolean targetingUs = isTargetingVehicleOrAlly(vehicle, requester, cand);
            boolean inCombat = isHostileUnitInCombat(cand);
            if (!shouldDetectCandidateAtDistSq(
                    isAttacker, targetingUs, inCombat, dSq, rangeSq, alertRangeSq, returnFireRangeSq)) {
                continue;
            }
            boolean candIsAir = VehicleWeapons.isAirEntity(cand);
            if (airMode == 1 && !candIsAir) continue;
            if (airMode == 2 && candIsAir) continue;
            if (!candIsAir && !crewThermal && !isAttacker
                    && com.poseidon.sem_classsystem.world.SmokeVision.isBlockedBySmoke(
                            vehicle.level(), vehicle.getEyePosition(), cand.getEyePosition())) {
                continue;
            }

            double score = UnitCrewAdapter.rankTargetScore(requester, cand, dSq, recentAttacker);
            if (targetingUs) {
                score *= 0.45D;
            }
            boolean candInVehicle = cand.getVehicle() instanceof VehicleEntity;
            if (preferAir && candIsAir) {
                score *= 0.10D;
            } else if (isAirVeh && candIsAir && dSq <= 320.0D * 320.0D) {
                score *= 0.28D;
            }
            // SEAD priority: aircraft prioritize enemy SAMs / SPAAs / emitting radars over ordinary ground troops
            if (isAirVeh && airMode != 1 && candInVehicle) {
                VehicleEntity candVeh = (VehicleEntity) cand.getVehicle();
                boolean isSamOrAa = HullClassifier.isAirDefense(candVeh);
                boolean isRadar = sl != null && UltimaRatioCompat.isEmittingRadar(sl, candVeh);
                if (isSamOrAa || isRadar) {
                    score *= (planeHasHarm && isRadar) ? 0.12D : (planeHasHarm ? 0.20D : 0.28D);
                }
            }
            if (VehicleWeapons.isArmoredTarget(cand)) {
                score *= isAirVeh ? 0.35D : 0.55D;
            }
            // Don't penalize enclosed vehicle crew (cockpit/turret interiors frequently clip vanilla Mob LOS rays)
            if (!(isAirVeh && candInVehicle) && !requester.getSensing().hasLineOfSight(cand)) {
                score *= 1.65D;
            }
            if (cand == cached) {
                score *= 0.78D;
            }
            if (score < bestScore) {
                bestScore = score;
                best = cand;
            }
        }

        board.primaryTargetUuid = best != null ? best.getUUID() : null;
        syncPrimaryToCrew(vehicle, best);
        return best;
    }

    private static boolean crewHasThermalSight(VehicleEntity vehicle, Mob requester) {
        if (com.poseidon.sem_classsystem.world.SmokeVision.hasThermalSight(requester)) return true;
        for (Entity p : vehicle.getPassengers()) {
            if (p instanceof LivingEntity le && com.poseidon.sem_classsystem.world.SmokeVision.hasThermalSight(le)) {
                return true;
            }
        }
        return false;
    }

    @Nullable
    private static LivingEntity resolveExplicitLivingFromPmc(VehicleEntity vehicle, Mob requester, PmcUnitEntity pmc) {
        if (pmc.getOrder() == OrderType.ATTACK_THAT_TARGET) {
            int tid = pmc.getAttackTargetId();
            if (tid >= 0) {
                Entity raw = vehicle.level().getEntity(tid);
                if (raw instanceof LivingEntity des && UnitCrewAdapter.isValidTarget(requester, des)) {
                    return des;
                }
                if (raw instanceof VehicleEntity tv && tv != vehicle && tv.isAlive() && !tv.isWreck()) {
                    for (Entity tp : tv.getPassengers()) {
                        if (tp instanceof LivingEntity le && UnitCrewAdapter.isValidTarget(requester, le)) {
                            return le;
                        }
                    }
                }
            }
        }
        int vehTid = pmc.getPersistentData().contains(com.poseidon.sem_classsystem.compat.TurretAllyCompat.NBT_ATTACK_VEHICLE_ID)
                ? pmc.getPersistentData().getInt(com.poseidon.sem_classsystem.compat.TurretAllyCompat.NBT_ATTACK_VEHICLE_ID)
                : -1;
        if (vehTid >= 0) {
            Entity raw = vehicle.level().getEntity(vehTid);
            if (raw instanceof VehicleEntity tv && tv != vehicle && tv.isAlive() && !tv.isWreck()) {
                for (Entity tp : tv.getPassengers()) {
                    if (tp instanceof LivingEntity le && UnitCrewAdapter.isValidTarget(requester, le)) {
                        return le;
                    }
                }
            } else if (raw == null || !raw.isAlive() || (raw instanceof VehicleEntity tv && tv.isWreck())) {
                pmc.getPersistentData().remove(com.poseidon.sem_classsystem.compat.TurretAllyCompat.NBT_ATTACK_VEHICLE_ID);
            }
        }
        return null;
    }

    // Resolves any explicitly commanded target Entity (LivingEntity OR empty/unmanned VehicleEntity)
    // for a vehicle crew, so AA/gunners/vehicles can obey map attack orders against any entity.
    @Nullable
    public static Entity resolveDesignatedTargetEntity(VehicleEntity vehicle, Mob requester) {
        if (requester instanceof PmcUnitEntity reqPmc) {
            Entity reqDes = resolveExplicitEntityFromPmc(vehicle, requester, reqPmc);
            if (reqDes != null) return reqDes;
        }
        for (Entity p : vehicle.getPassengers()) {
            if (!(p instanceof PmcUnitEntity pmc) || pmc == requester) continue;
            Entity des = resolveExplicitEntityFromPmc(vehicle, requester, pmc);
            if (des != null) return des;
        }
        return null;
    }

    @Nullable
    private static Entity resolveExplicitEntityFromPmc(VehicleEntity vehicle, Mob requester, PmcUnitEntity pmc) {
        if (pmc.getOrder() == OrderType.ATTACK_THAT_TARGET) {
            int tid = pmc.getAttackTargetId();
            if (tid >= 0) {
                Entity raw = vehicle.level().getEntity(tid);
                if (raw != null && raw != vehicle && raw.isAlive() && !raw.isSpectator()) {
                    if (raw instanceof LivingEntity le && le != requester
                            && (le.getVehicle() == null || le.getVehicle() != vehicle)) {
                        return le;
                    }
                    if (raw instanceof VehicleEntity tv && !tv.isWreck()) {
                        return tv;
                    }
                }
            }
        }
        int vehTid = pmc.getPersistentData().contains(com.poseidon.sem_classsystem.compat.TurretAllyCompat.NBT_ATTACK_VEHICLE_ID)
                ? pmc.getPersistentData().getInt(com.poseidon.sem_classsystem.compat.TurretAllyCompat.NBT_ATTACK_VEHICLE_ID)
                : -1;
        if (vehTid >= 0) {
            Entity raw = vehicle.level().getEntity(vehTid);
            if (raw instanceof VehicleEntity tv && tv != vehicle && tv.isAlive() && !tv.isWreck()) {
                return tv;
            }
            pmc.getPersistentData().remove(com.poseidon.sem_classsystem.compat.TurretAllyCompat.NBT_ATTACK_VEHICLE_ID);
        }
        return null;
    }

    // Secondary/door gunner target: shares the crew's primary target by default,
    // unless this seat only has an MG and the primary target is an armored hull while infantry is nearby.
    @Nullable
    public static LivingEntity resolveGunnerTarget(VehicleEntity vehicle, Mob gunner,
                                                   int seat, double range, boolean preferAir) {
        LivingEntity primary = resolvePrimaryTarget(vehicle, gunner, range, preferAir);
        if (primary == null) return null;

        boolean mgOnly = isMgOnlySeat(vehicle, seat);
        if (!mgOnly || !VehicleWeapons.isArmoredTarget(primary)) {
            return primary;
        }

        // MG-only secondary gunner: if an enemy infantry unit is close, engage infantry instead of plinking armor.
        // Cached per vehicle for 10 ticks to avoid per-tick 112x80x112 AABB scans.
        double infRange = Math.min(range, 56.0D);
        double infRangeSq = infRange * infRange;
        CrewBoard board = boardFor(vehicle);
        long now = vehicle.level().getGameTime();
        LivingEntity cachedSoft = resolveByUuid(vehicle, board.softTargetUuid);
        if (cachedSoft != null && UnitCrewAdapter.isAutoTargetableEnemy(gunner, cachedSoft)
                && !VehicleWeapons.isArmoredTarget(cachedSoft)
                && vehicle.distanceToSqr(cachedSoft) <= infRangeSq
                && (now - board.softScanTick) < 10L) {
            return cachedSoft;
        }
        if ((now - board.softScanTick) < 10L) {
            return primary;
        }
        board.softScanTick = now;
        LivingEntity bestSoft = null;
        double bestScore = Double.MAX_VALUE;
        LivingEntity recentAttacker = getRecentAttacker(vehicle, gunner);
        for (LivingEntity cand : vehicle.level().getEntitiesOfClass(
                LivingEntity.class, vehicle.getBoundingBox().inflate(infRange, 40.0D, infRange),
                e -> UnitCrewAdapter.isAutoTargetableEnemy(gunner, e) && !VehicleWeapons.isArmoredTarget(e))) {
            double dSq = vehicle.distanceToSqr(cand);
            if (dSq > infRangeSq) continue;
            double score = UnitCrewAdapter.rankTargetScore(gunner, cand, dSq, recentAttacker);
            if (score < bestScore) {
                bestScore = score;
                bestSoft = cand;
            }
        }
        board.softTargetUuid = bestSoft != null ? bestSoft.getUUID() : null;
        return bestSoft != null ? bestSoft : primary;
    }

    private static boolean isMgOnlySeat(VehicleEntity vehicle, int seat) {
        SeatInfo info = vehicle.getSeat(seat);
        if (info == null || info.weapons().isEmpty()) return false;
        boolean hasMg = false;
        for (int i = 0; i < info.weapons().size(); i++) {
            int role = VehicleWeapons.classifySlot(vehicle, seat, i);
            if (role == VehicleWeapons.WEAPON_CANNON || role == VehicleWeapons.WEAPON_SPECIAL) {
                return false;
            }
            if (role == VehicleWeapons.WEAPON_MG) {
                hasMg = true;
            }
        }
        return hasMg;
    }

    // Returns +1 if occupied door gunner is on the left side, -1 if on the right side, 0 if none/symmetric.
    public static int preferredDoorGunnerSide(VehicleEntity heli) {
        int leftVotes = 0;
        int rightVotes = 0;
        for (Entity p : heli.getPassengers()) {
            if (!(p instanceof Mob m) || !m.isAlive()) continue;
            int seat = heli.getSeatIndex(m);
            if (seat <= 0) continue;
            SeatInfo info = heli.getSeat(seat);
            if (info == null || info.weapons().isEmpty()) continue;
            boolean matchedName = false;
            for (String w : info.weapons()) {
                String lw = w.toLowerCase(Locale.ROOT);
                if (lw.contains("left")) {
                    leftVotes++;
                    matchedName = true;
                } else if (lw.contains("right")) {
                    rightVotes++;
                    matchedName = true;
                }
            }
            if (!matchedName) {
                Vec3 pos = info.getPosition();
                if (pos != null) {
                    if (pos.x > 0.35D) leftVotes++;
                    else if (pos.x < -0.35D) rightVotes++;
                }
            }
        }
        if (leftVotes > rightVotes) return 1;
        if (rightVotes > leftVotes) return -1;
        return 0;
    }

    public static boolean isMainCannonReloading(VehicleEntity vehicle) {
        int seat = vehicle.getTurretControllerIndex();
        if (seat < 0 || seat >= vehicle.getMaxPassengers()) seat = 0;
        SeatInfo info = vehicle.getSeat(seat);
        if (info == null || info.weapons().isEmpty()) return false;
        for (int w = 0; w < info.weapons().size(); w++) {
            if (VehicleWeapons.classifySlot(vehicle, seat, w) == VehicleWeapons.WEAPON_CANNON) {
                GunData gun = VehicleWeapons.gunData(vehicle, seat, w);
                if (gun != null) {
                    try {
                        if (gun.reloading()) return true;
                        if (gun.ammo.get() <= 0 && gun.virtualAmmo.get() <= 0 && !gun.useBackpackAmmo()) {
                            return true;
                        }
                    } catch (Throwable ignored) {
                    }
                }
                break;
            }
        }
        return false;
    }

    private static void syncPrimaryToCrew(VehicleEntity vehicle, @Nullable LivingEntity target) {
        if (HullClassifier.roleOf(vehicle) == HullClassifier.Role.ARTILLERY) return;
        for (Entity p : vehicle.getPassengers()) {
            if (p instanceof Mob m && m.isAlive() && UnitCrewAdapter.isCrewCapable(m)) {
                if (target == null || UnitCrewAdapter.isValidTarget(m, target)) {
                    if (m.getTarget() != target) {
                        m.setTarget(target);
                    }
                }
            }
        }
    }

    @Nullable
    private static LivingEntity resolveByUuid(VehicleEntity vehicle, @Nullable UUID uuid) {
        if (uuid == null || !(vehicle.level() instanceof ServerLevel sl)) return null;
        Entity e = sl.getEntity(uuid);
        return e instanceof LivingEntity le ? le : null;
    }
}
