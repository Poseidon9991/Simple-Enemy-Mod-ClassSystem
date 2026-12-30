package com.poseidon.sem_classsystem.compat.sbw;

import com.atsuishio.superbwarfare.entity.projectile.MissileProjectile;
import com.atsuishio.superbwarfare.entity.projectile.SwarmDroneEntity;
import com.atsuishio.superbwarfare.entity.vehicle.DroneEntity;
import com.atsuishio.superbwarfare.entity.vehicle.base.VehicleEntity;
import com.poseidon.sem_classsystem.world.DepotSavedData;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.Vec3;

import javax.annotation.Nullable;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

// Server-side Air-Defense & Tactical Radar Datalink:
// 1. Filters SBW vehicle radars to AIR-ONLY contacts (never cluttering radar with ground tanks/infantry).
// 2. Deployed ground radar trucks & ground radar vehicles publish airborne tracks here so BOTH:
//      - nearby allied SPAA / SAM vehicles get boosted detection & engagement range (+45%)
//      - allied / teammate aircraft (fighters & attack helicopters) receive long-range BVR air cueing
// 3. Tracks active missile/radar locks (player & allied AI) so locked targets ALWAYS appear on Xaero Map.
public final class RadarDatalink {

    public static final double DATALINK_RADIUS = 512.0D;
    private static final double DATALINK_RADIUS_SQ = DATALINK_RADIUS * DATALINK_RADIUS;
    public static final double AIRCRAFT_DATALINK_RADIUS = 640.0D;
    private static final double AIRCRAFT_DATALINK_RADIUS_SQ = AIRCRAFT_DATALINK_RADIUS * AIRCRAFT_DATALINK_RADIUS;
    private static final long TRACK_TTL_TICKS = 55L;
    private static final long LOCK_TTL_TICKS = 70L;
    private static final long ENGAGEMENT_TTL_TICKS = 35L;
    private static final int MAX_TRACKS_PER_RADAR = 8;

    private static final class RadarNode {
        final int radarEntityId;
        @Nullable UUID ownerUuid;
        boolean friendlyNpc;
        boolean hostileFaction;
        Vec3 pos;
        double radarRange;
        long updatedTick;
        int explicitPriorityEntityId = -1;
        final List<UUID> airTrackUuids = new ArrayList<>(MAX_TRACKS_PER_RADAR);
        final List<Integer> airTrackIds = new ArrayList<>(MAX_TRACKS_PER_RADAR);

        RadarNode(int radarEntityId, Vec3 pos) {
            this.radarEntityId = radarEntityId;
            this.pos = pos;
        }
    }

    private static final class ActiveEngagement {
        final int targetEntityId;
        final long expiresAt;

        ActiveEngagement(int targetEntityId, long expiresAt) {
            this.targetEntityId = targetEntityId;
            this.expiresAt = expiresAt;
        }
    }

    private static final class LockedTrack {
        final int entityId;
        @Nullable final UUID ownerUuid;
        final long expiresAt;

        LockedTrack(int entityId, @Nullable UUID ownerUuid, long expiresAt) {
            this.entityId = entityId;
            this.ownerUuid = ownerUuid;
            this.expiresAt = expiresAt;
        }
    }

    private static final Map<ResourceKey<Level>, Map<Integer, RadarNode>> BY_DIM = new ConcurrentHashMap<>();
    private static final Map<ResourceKey<Level>, Map<Integer, LockedTrack>> LOCKS_BY_DIM = new ConcurrentHashMap<>();
    private static final Map<ResourceKey<Level>, Map<Integer, ActiveEngagement>> ENGAGEMENTS_BY_DIM = new ConcurrentHashMap<>();

    // Cached reflective accessors for SBW 0.8.9.2 RadarScanner$RadarConfig & ScanResult
    private static volatile boolean radarReflectInit = false;
    @Nullable private static Method mCfgSourceId;
    @Nullable private static Method mCfgOwner;
    @Nullable private static Method mCfgCenter;
    @Nullable private static Method mCfgRadius;
    @Nullable private static Method mResHostiles;
    @Nullable private static Method mResNeutrals;
    @Nullable private static Method mResPlayers;
    @Nullable private static Method mPlayerInfoId;

    private RadarDatalink() {}

    // Pure math helper for boosted AA engagement range when linked to a ground radar node.
    public static double computeBoostedRange(double baseAaRange, double radarRange, boolean isVls) {
        double cap = isVls ? 640.0D : Math.min(512.0D, Math.max(baseAaRange, radarRange));
        double candidate = Math.min(cap, Math.max(baseAaRange * 1.45D, radarRange * 0.90D));
        return Math.max(baseAaRange, candidate);
    }

    // Pure multi-target fire-distribution & GCI priority scorer (unit-testable):
    // - Explicit commander radar lock gets top priority (0.05x) so all units focus designated target.
    // - Bandits threatening vulnerable allied support aircraft (A400M/AC-130/A-10/helis) get GCI priority (0.45x).
    // - Tracks already engaged by other linked AA batteries/fighters incur a +2.4x penalty per engager,
    //   automatically distributing fire across multiple incoming aircraft instead of overkilling target #1.
    public static double computeDeconflictedScore(double baseScore, int otherEngagersCount,
                                                  boolean threateningAlliedSupport, boolean isExplicitPriority) {
        double score = Math.max(1.0D, baseScore);
        if (isExplicitPriority) {
            return score * 0.05D;
        }
        if (threateningAlliedSupport) {
            score *= 0.45D;
        }
        if (otherEngagersCount > 0) {
            score *= (1.0D + otherEngagersCount * 2.4D);
        }
        return score;
    }

    // Pure air-only radar lock eligibility helper (unit-testable).
    public static boolean isEligibleAirRadarLock(boolean alive, boolean isAirOrMissile, boolean onGround) {
        return alive && isAirOrMissile && !onGround;
    }

    // Air-only contact predicate for vehicle radars:
    // True ONLY for airborne entities (flying planes/helis, drones, missiles, elytra/flying mobs).
    // Ground tanks, trucks, parked grounded aircraft, and walking infantry return false.
    public static boolean isAirRadarContact(@Nullable Entity entity) {
        if (entity == null || !entity.isAlive() || entity.isRemoved()) return false;
        if (entity instanceof MissileProjectile || entity instanceof SwarmDroneEntity) {
            return isEligibleAirRadarLock(true, true, false);
        }
        if (entity instanceof DroneEntity d) {
            return isEligibleAirRadarLock(!d.isWreck(), true, d.onGround());
        }
        if (entity instanceof VehicleEntity veh) {
            return isEligibleAirRadarLock(!veh.isWreck(), HullClassifier.isAirHull(veh), veh.onGround());
        }
        if (entity instanceof LivingEntity le) {
            if (le.getVehicle() instanceof VehicleEntity veh) {
                return isEligibleAirRadarLock(!veh.isWreck(), HullClassifier.isAirHull(veh), veh.onGround());
            }
            if (le.onGround()) return false;
            boolean airborne = le.isFallFlying()
                    || (le instanceof Player p && p.getAbilities().flying)
                    || VehicleWeapons.isAirEntity(le);
            return isEligibleAirRadarLock(true, airborne, false);
        }
        return false;
    }

    public static void publish(ServerLevel level, VehicleEntity radarVehicle, Mob crew,
                               double radarRange, List<Entity> sortedHostileAir) {
        publish(level, radarVehicle, crew, radarRange, sortedHostileAir, -1);
    }

    public static void publish(ServerLevel level, VehicleEntity radarVehicle, Mob crew,
                               double radarRange, List<Entity> sortedHostileAir, int explicitPriorityEntityId) {
        publishInternal(level, radarVehicle, UnitCrewAdapter.getOwnerUuid(crew),
                UnitCrewAdapter.isFriendlyNpcFaction(crew), UnitCrewAdapter.isHostileFaction(crew),
                radarRange, sortedHostileAir, explicitPriorityEntityId);
    }

    public static void publishFromVehicleRadar(ServerLevel level, VehicleEntity radarVehicle,
                                               @Nullable UUID ownerUuid, double radarRange,
                                               List<Entity> hostileAir) {
        publishFromVehicleRadar(level, radarVehicle, ownerUuid, radarRange, hostileAir, -1);
    }

    public static void publishFromVehicleRadar(ServerLevel level, VehicleEntity radarVehicle,
                                               @Nullable UUID ownerUuid, double radarRange,
                                               List<Entity> hostileAir, int explicitPriorityEntityId) {
        // Preserve faction flags if an AI crew is operating this radar vehicle
        boolean friendlyNpc = false;
        boolean hostileFaction = false;
        if (radarVehicle.getFirstPassenger() instanceof Mob m) {
            friendlyNpc = UnitCrewAdapter.isFriendlyNpcFaction(m);
            hostileFaction = UnitCrewAdapter.isHostileFaction(m);
        }
        publishInternal(level, radarVehicle, ownerUuid, friendlyNpc, hostileFaction,
                radarRange, hostileAir, explicitPriorityEntityId);
    }

    public static void publishFromRadarBlock(ServerLevel level, int blockNodeKey, Vec3 pos,
                                             @Nullable UUID ownerUuid, double radarRange,
                                             List<Entity> hostileAir) {
        publishInternalAt(level, blockNodeKey, pos, ownerUuid, false, false, radarRange, hostileAir, -1);
    }

    private static void publishInternal(ServerLevel level, VehicleEntity radarVehicle,
                                        @Nullable UUID ownerUuid, boolean friendlyNpc, boolean hostileFaction,
                                        double radarRange, List<Entity> sortedHostileAir, int explicitPriorityEntityId) {
        publishInternalAt(level, radarVehicle.getId(), radarVehicle.position(),
                ownerUuid, friendlyNpc, hostileFaction, radarRange, sortedHostileAir, explicitPriorityEntityId);
    }

    private static void publishInternalAt(ServerLevel level, int nodeKey, Vec3 pos,
                                          @Nullable UUID ownerUuid, boolean friendlyNpc, boolean hostileFaction,
                                          double radarRange, List<Entity> sortedHostileAir, int explicitPriorityEntityId) {
        Map<Integer, RadarNode> nodes = BY_DIM.computeIfAbsent(level.dimension(), k -> new ConcurrentHashMap<>());
        RadarNode node = nodes.computeIfAbsent(nodeKey,
                id -> new RadarNode(id, pos));
        node.pos = pos;
        node.radarRange = Math.max(128.0D, radarRange);
        node.ownerUuid = ownerUuid;
        node.friendlyNpc = friendlyNpc;
        node.hostileFaction = hostileFaction;
        node.updatedTick = level.getGameTime();
        node.explicitPriorityEntityId = explicitPriorityEntityId;
        node.airTrackUuids.clear();
        node.airTrackIds.clear();
        int limit = Math.min(MAX_TRACKS_PER_RADAR, sortedHostileAir.size());
        for (int i = 0; i < limit; i++) {
            Entity e = sortedHostileAir.get(i);
            if (e != null && e.isAlive()) {
                node.airTrackUuids.add(e.getUUID());
                node.airTrackIds.add(e.getId());
            }
        }
    }

    // Server-side additive datalink pulse for AI-crewed SBW/FCP/DragonRise vehicles with onboard air radar
    // (SPAA / SAM / SBW radar trucks). Does not touch SBW's native ground+air radar HUD; adds SEMC
    // datalink cueing for nearby allied AA & aircraft + honors explicit commander lock-on (even allies).
    public static void tickAiSbwRadarEmitter(ServerLevel level, VehicleEntity vehicle, Mob crew) {
        if (vehicle.tickCount % 20 != 0) return;
        if (!HullClassifier.hasOwnAirRadar(vehicle) || UltimaRatioCompat.isRadarVehicle(vehicle)) return;
        double range = resolveSbwVehicleRadarRange(vehicle);
        net.minecraft.world.phys.AABB box = vehicle.getBoundingBox().inflate(range, Math.max(280.0D, range), range);
        List<Entity> airContacts = level.getEntities((Entity) null, box,
                e -> e != vehicle && isAirRadarContact(e) && VehicleWeapons.isValidAirDefenseTarget(crew, e));
        if (airContacts.size() > 1) {
            airContacts.sort(java.util.Comparator.comparingDouble(vehicle::distanceToSqr));
        }
        Entity explicitLock = VehicleCrewCoordinator.resolveDesignatedTargetEntity(vehicle, crew);
        int explicitId = -1;
        if (explicitLock != null && isAirRadarContact(explicitLock)
                && vehicle.distanceToSqr(explicitLock) <= range * range) {
            airContacts = new ArrayList<>(airContacts);
            airContacts.remove(explicitLock);
            airContacts.add(0, explicitLock);
            explicitId = explicitLock.getId();
            recordLockedTarget(level, UnitCrewAdapter.getOwnerUuid(crew), explicitLock);
        }
        publish(level, vehicle, crew, range, airContacts, explicitId);
    }

    // Airborne Link-16 / AWACS radar sharing: airborne fighters and radar-equipped planes
    // publish directly sensed airborne hostile tracks (280-420m) into RadarDatalink so allied
    // AA batteries, wingmen, and Xaero Map receive high-altitude airborne coverage.
    public static void tickAiAirborneRadarEmitter(ServerLevel level, VehicleEntity aircraft, Mob pilot) {
        if (aircraft.onGround() || aircraft.tickCount % 20 != 0) return;
        if (!HullClassifier.isAirplaneHull(aircraft)) return;
        HullClassifier.Role role = HullClassifier.roleOf(aircraft);
        boolean hasRadar = HullClassifier.hasOwnAirRadar(aircraft);
        if (role != HullClassifier.Role.PLANE_FIGHTER && !hasRadar) return;
        double baseRange = hasRadar ? resolveSbwVehicleRadarRange(aircraft) : 280.0D;
        double range = Math.max(280.0D, Math.min(480.0D, baseRange));
        net.minecraft.world.phys.AABB box = aircraft.getBoundingBox().inflate(range, 240.0D, range);
        List<Entity> airContacts = level.getEntities((Entity) null, box,
                e -> e != aircraft && isAirRadarContact(e) && VehicleWeapons.isValidAirDefenseTarget(pilot, e));
        if (airContacts.isEmpty()) {
            withdraw(level, aircraft.getId());
            return;
        }
        if (airContacts.size() > 1) {
            airContacts.sort(java.util.Comparator.comparingDouble(aircraft::distanceToSqr));
        }
        Entity explicitLock = VehicleCrewCoordinator.resolveDesignatedTargetEntity(aircraft, pilot);
        int explicitId = -1;
        if (explicitLock != null && isAirRadarContact(explicitLock)
                && aircraft.distanceToSqr(explicitLock) <= range * range) {
            airContacts = new ArrayList<>(airContacts);
            airContacts.remove(explicitLock);
            airContacts.add(0, explicitLock);
            explicitId = explicitLock.getId();
        }
        publish(level, aircraft, pilot, range, airContacts, explicitId);
    }

    private static volatile boolean vehicleRadarGetterInit = false;
    @Nullable private static Method mComputedGetRadar;

    private static double resolveSbwVehicleRadarRange(VehicleEntity vehicle) {
        double best = 256.0D;
        try {
            Object computed = vehicle.computed();
            if (computed == null) return best;
            if (!vehicleRadarGetterInit) {
                try {
                    mComputedGetRadar = computed.getClass().getMethod("getRadar");
                } catch (Throwable ignored) {
                }
                vehicleRadarGetterInit = true;
            }
            if (mComputedGetRadar != null) {
                Object raw = mComputedGetRadar.invoke(computed);
                if (raw instanceof Iterable<?> list) {
                    for (Object entry : list) {
                        if (entry == null) continue;
                        try {
                            Method mRange = entry.getClass().getMethod("getRange");
                            Object r = mRange.invoke(entry);
                            if (r instanceof Number n && n.doubleValue() > best) {
                                best = Math.min(512.0D, n.doubleValue());
                            }
                        } catch (Throwable ignored) {
                        }
                    }
                }
            }
        } catch (Throwable ignored) {
        }
        return best;
    }

    public static void withdraw(ServerLevel level, int radarEntityId) {
        Map<Integer, RadarNode> nodes = BY_DIM.get(level.dimension());
        if (nodes != null) {
            nodes.remove(radarEntityId);
        }
    }

    // Records an active air radar or AA missile lock so airborne locked targets appear on Xaero Map.
    // Strictly air-only: infantry and ground vehicles NEVER receive radar lock-on reticles.
    public static void recordLockedTarget(ServerLevel level, @Nullable UUID lockerOwnerUuid, @Nullable Entity target) {
        if (!isAirRadarContact(target)) return;
        long expires = level.getGameTime() + LOCK_TTL_TICKS;
        Map<Integer, LockedTrack> map = LOCKS_BY_DIM.computeIfAbsent(level.dimension(), k -> new ConcurrentHashMap<>());
        map.put(target.getId(), new LockedTrack(target.getId(), lockerOwnerUuid, expires));
        if (target.getVehicle() instanceof VehicleEntity veh && isAirRadarContact(veh)) {
            map.put(veh.getId(), new LockedTrack(veh.getId(), lockerOwnerUuid, expires));
        }
        if (target instanceof VehicleEntity veh) {
            for (Entity p : veh.getPassengers()) {
                if (p.isAlive()) {
                    map.put(p.getId(), new LockedTrack(p.getId(), lockerOwnerUuid, expires));
                }
            }
        }
    }

    // Collects AIRBORNE entity IDs actively radar/missile-locked by the viewer, teammates, or allied AA/aircraft.
    // Never includes ground infantry, land vehicles, or ordinary tank/MG turret aim targets.
    public static Set<Integer> collectLockedEntityIdsFor(ServerLevel level, ServerPlayer viewer) {
        Set<Integer> out = new HashSet<>();
        UUID viewerId = viewer.getUUID();
        long now = level.getGameTime();

        Map<Integer, LockedTrack> map = LOCKS_BY_DIM.get(level.dimension());
        if (map != null && !map.isEmpty()) {
            Iterator<Map.Entry<Integer, LockedTrack>> it = map.entrySet().iterator();
            while (it.hasNext()) {
                LockedTrack track = it.next().getValue();
                if (now > track.expiresAt) {
                    it.remove();
                    continue;
                }
                if (canShareWithPlayer(level, track.ownerUuid, viewerId)) {
                    Entity ent = level.getEntity(track.entityId);
                    if (isAirRadarContact(ent)) {
                        out.add(track.entityId);
                    }
                }
            }
        }

        // Only include true air-radar locks (Ultima Ratio radar vehicles) and live AA missiles tracking airborne targets.
        // Never treat ground turret/MG aim (aiTurretTargetUUID / aiPassengerWeaponTargetUUID) as a radar lock!
        SbwAiHooks.LevelEntitySnapshot snap = SbwAiHooks.snapshotOf(level);
        for (VehicleEntity v : snap.vehicles) {
            if (!v.isAlive() || v.isWreck()) continue;
            if (!isVehicleAlliedToViewer(level, v, viewerId)) continue;
            int urLock = UltimaRatioCompat.getRadarLockTargetId(v);
            if (urLock >= 0) {
                Entity locked = level.getEntity(urLock);
                if (isAirRadarContact(locked)) {
                    out.add(locked.getId());
                    if (locked.getVehicle() != null && isAirRadarContact(locked.getVehicle())) {
                        out.add(locked.getVehicle().getId());
                    }
                }
            }
        }
        for (MissileProjectile m : snap.missiles) {
            if (!m.isAlive() || m.isRemoved()) continue;
            Entity owner = m.getOwner();
            if (owner != null && isEntityAlliedToViewer(level, owner, viewerId)) {
                addAirUuidEntityAndMount(level, m.getTargetUUID(), out);
            }
        }
        return out;
    }

    // Collects all airborne entity IDs currently painted by any allied ground radar node (for map intel).
    public static Set<Integer> collectRadarAirEntityIdsFor(ServerLevel level, ServerPlayer viewer) {
        Set<Integer> out = new HashSet<>();
        Map<Integer, RadarNode> nodes = BY_DIM.get(level.dimension());
        if (nodes == null || nodes.isEmpty()) return out;
        long now = level.getGameTime();
        UUID viewerId = viewer.getUUID();
        Iterator<Map.Entry<Integer, RadarNode>> it = nodes.entrySet().iterator();
        while (it.hasNext()) {
            RadarNode node = it.next().getValue();
            if (now - node.updatedTick > TRACK_TTL_TICKS) {
                it.remove();
                continue;
            }
            if (!canShareWithPlayer(level, node.ownerUuid, viewerId) && !node.friendlyNpc) {
                continue;
            }
            out.addAll(node.airTrackIds);
        }
        return out;
    }

    private static void addAirUuidEntityAndMount(ServerLevel level, @Nullable String uuidStr, Set<Integer> out) {
        if (uuidStr == null || uuidStr.isEmpty() || "none".equalsIgnoreCase(uuidStr)) return;
        try {
            Entity e = level.getEntity(UUID.fromString(uuidStr));
            if (isAirRadarContact(e)) {
                out.add(e.getId());
                if (e.getVehicle() != null && isAirRadarContact(e.getVehicle())) {
                    out.add(e.getVehicle().getId());
                }
            }
        } catch (IllegalArgumentException ignored) {
        }
    }

    private static boolean isVehicleAlliedToViewer(ServerLevel level, VehicleEntity v, UUID viewerId) {
        for (Entity p : v.getPassengers()) {
            if (isEntityAlliedToViewer(level, p, viewerId)) return true;
        }
        String last = v.getLastDriverUUID();
        if (last != null && !last.isEmpty()) {
            try {
                if (canShareWithPlayer(level, UUID.fromString(last), viewerId)) return true;
            } catch (IllegalArgumentException ignored) {
            }
        }
        return false;
    }

    private static boolean isEntityAlliedToViewer(ServerLevel level, Entity e, UUID viewerId) {
        if (e instanceof Player p) {
            return canShareWithPlayer(level, p.getUUID(), viewerId);
        }
        UUID owner = UnitCrewAdapter.getOwnerUuid(e);
        if (owner != null) {
            return canShareWithPlayer(level, owner, viewerId);
        }
        return UnitCrewAdapter.isFriendlyNpcFaction(e);
    }

    public static void clearAll() {
        BY_DIM.clear();
        LOCKS_BY_DIM.clear();
        ENGAGEMENTS_BY_DIM.clear();
    }

    private static int countOtherEngagers(ServerLevel level, int shooterVehicleId, int targetEntityId, long now) {
        Map<Integer, ActiveEngagement> eng = ENGAGEMENTS_BY_DIM.get(level.dimension());
        if (eng == null || eng.isEmpty()) return 0;
        int count = 0;
        Iterator<Map.Entry<Integer, ActiveEngagement>> it = eng.entrySet().iterator();
        while (it.hasNext()) {
            Map.Entry<Integer, ActiveEngagement> e = it.next();
            if (now > e.getValue().expiresAt) {
                it.remove();
                continue;
            }
            if (e.getKey() != shooterVehicleId && e.getValue().targetEntityId == targetEntityId) {
                count++;
            }
        }
        return count;
    }

    private static void recordEngagement(ServerLevel level, int shooterVehicleId, int targetEntityId, long now) {
        ENGAGEMENTS_BY_DIM
                .computeIfAbsent(level.dimension(), k -> new ConcurrentHashMap<>())
                .put(shooterVehicleId, new ActiveEngagement(targetEntityId, now + ENGAGEMENT_TTL_TICKS));
    }

    // Returns true when an allied AA vehicle or aircraft is inside active coverage of another allied radar node.
    public static boolean isLinkedToAlliedRadar(ServerLevel level, VehicleEntity veh, @Nullable Mob leadCrew) {
        if (leadCrew == null) return false;
        boolean isAir = HullClassifier.isAirHull(veh);
        boolean isAa = HullClassifier.isAirDefense(veh) && !UltimaRatioCompat.isRadarVehicle(veh);
        if (!isAir && !isAa) return false;
        Map<Integer, RadarNode> nodes = BY_DIM.get(level.dimension());
        if (nodes == null || nodes.isEmpty()) return false;
        long now = level.getGameTime();
        double maxDistSq = isAir ? AIRCRAFT_DATALINK_RADIUS_SQ : DATALINK_RADIUS_SQ;
        Vec3 pos = veh.position();
        for (RadarNode node : nodes.values()) {
            if (now - node.updatedTick > TRACK_TTL_TICKS) continue;
            if (node.radarEntityId == veh.getId()) continue;
            if (!isAlliedNode(level, node, leadCrew)) continue;
            if (node.pos.distanceToSqr(pos) <= maxDistSq) {
                return true;
            }
        }
        return false;
    }

    private static boolean isThreateningAlliedSupportAircraft(ServerLevel level, VehicleEntity fighter,
                                                              Mob pilot, Entity bandit) {
        if (bandit == null) return false;
        double threatSq = 220.0D * 220.0D;
        for (VehicleEntity allyVeh : SbwAiHooks.snapshotOf(level).vehicles) {
            if (allyVeh == fighter || allyVeh == bandit || !allyVeh.isAlive() || allyVeh.isWreck() || allyVeh.onGround()) {
                continue;
            }
            if (!HullClassifier.isAirHull(allyVeh)) continue;
            HullClassifier.Role r = HullClassifier.roleOf(allyVeh);
            boolean vulnerableSupport = r == HullClassifier.Role.PLANE_TRANSPORT
                    || r == HullClassifier.Role.PLANE_GUNSHIP
                    || r == HullClassifier.Role.PLANE_ATTACK
                    || HullClassifier.isHelicopterHull(allyVeh);
            if (!vulnerableSupport) continue;
            if (!SbwAllyCompat.isFriendlyForSbw(pilot, allyVeh)) continue;
            if (allyVeh.distanceToSqr(bandit) <= threatSq) {
                return true;
            }
        }
        return false;
    }

    public record CuedResult(@Nullable Entity target, boolean linkedToRadar, double boostedRange,
                             boolean coversFullEnvelope) {}

    // Queries nearby deployed allied ground radars for cued air targets for SPAA / SAM vehicles,
    // automatically spreading fire across distinct targets when multiple AA batteries share a radar.
    public static CuedResult queryForAa(ServerLevel level, VehicleEntity aaVehicle, Mob gunner,
                                        double baseAaRange, boolean isVls) {
        Map<Integer, RadarNode> nodes = BY_DIM.get(level.dimension());
        if (nodes == null || nodes.isEmpty()) {
            return new CuedResult(null, false, baseAaRange, false);
        }
        long now = level.getGameTime();
        Vec3 aaPos = aaVehicle.position();
        boolean linked = false;
        boolean coversAll = false;
        double maxBoosted = baseAaRange;
        Entity best = null;
        double bestScore = Double.MAX_VALUE;

        Iterator<Map.Entry<Integer, RadarNode>> it = nodes.entrySet().iterator();
        while (it.hasNext()) {
            RadarNode node = it.next().getValue();
            if (now - node.updatedTick > TRACK_TTL_TICKS) {
                it.remove();
                continue;
            }
            if (!isAlliedNode(level, node, gunner)) continue;
            double distSqToNode = node.pos.distanceToSqr(aaPos);
            if (distSqToNode > DATALINK_RADIUS_SQ) continue;

            linked = true;
            double distToNode = Math.sqrt(distSqToNode);
            if (node.airTrackUuids.isEmpty() && (node.radarRange - distToNode) >= baseAaRange) {
                coversAll = true;
            }
            double candidateRange = computeBoostedRange(baseAaRange, node.radarRange, isVls);
            if (candidateRange > maxBoosted) {
                maxBoosted = candidateRange;
            }
            double maxRangeSq = candidateRange * candidateRange;

            for (UUID trackId : node.airTrackUuids) {
                Entity cand = level.getEntity(trackId);
                if (cand == null || !cand.isAlive() || cand == aaVehicle) continue;
                double dSq = aaVehicle.distanceToSqr(cand);
                if (dSq > maxRangeSq) continue;
                if (!VehicleWeapons.isAirEntity(cand)
                        || !VehicleWeapons.isValidAirDefenseTarget(gunner, cand)) {
                    continue;
                }
                double mult = (cand instanceof VehicleEntity || cand.getVehicle() instanceof VehicleEntity)
                        ? 0.02D : 0.05D;
                int otherEngagers = countOtherEngagers(level, aaVehicle.getId(), cand.getId(), now);
                boolean isExplicit = node.explicitPriorityEntityId >= 0 && cand.getId() == node.explicitPriorityEntityId;
                double score = computeDeconflictedScore(dSq * mult, otherEngagers, false, isExplicit);
                if (score < bestScore) {
                    bestScore = score;
                    best = cand;
                }
            }
        }
        if (best != null) {
            recordEngagement(level, aaVehicle.getId(), best.getId(), now);
        }
        return new CuedResult(best, linked, maxBoosted, coversAll && best == null);
    }

    // Queries allied / teammate ground radars to feed long-range hostile air tracks to allied aircraft
    // (fighters & attack helicopters), distributing bandits across fighters and giving GCI priority
    // to enemies threatening allied transports/gunships/CAS aircraft.
    @Nullable
    public static Entity queryForAircraft(ServerLevel level, VehicleEntity aircraft, Mob pilot, double baseRange) {
        Map<Integer, RadarNode> nodes = BY_DIM.get(level.dimension());
        if (nodes == null || nodes.isEmpty()) {
            return null;
        }
        long now = level.getGameTime();
        Vec3 airPos = aircraft.position();
        Entity best = null;
        double bestScore = Double.MAX_VALUE;

        Iterator<Map.Entry<Integer, RadarNode>> it = nodes.entrySet().iterator();
        while (it.hasNext()) {
            RadarNode node = it.next().getValue();
            if (now - node.updatedTick > TRACK_TTL_TICKS) {
                it.remove();
                continue;
            }
            if (!isAlliedNode(level, node, pilot)) continue;
            if (node.pos.distanceToSqr(airPos) > AIRCRAFT_DATALINK_RADIUS_SQ) continue;

            double maxEngage = Math.max(baseRange, Math.min(640.0D, node.radarRange * 1.15D));
            double maxEngageSq = maxEngage * maxEngage;
            for (UUID trackId : node.airTrackUuids) {
                Entity cand = level.getEntity(trackId);
                if (cand == null || !cand.isAlive() || cand == aircraft) continue;
                if (!isAirRadarContact(cand)) continue;
                if (!VehicleWeapons.isValidAirDefenseTarget(pilot, cand)) continue;
                double dSq = aircraft.distanceToSqr(cand);
                if (dSq > maxEngageSq) continue;
                double mult = (cand instanceof VehicleEntity || cand.getVehicle() instanceof VehicleEntity)
                        ? 0.35D : 1.0D;
                int otherEngagers = countOtherEngagers(level, aircraft.getId(), cand.getId(), now);
                boolean threatensSupport = isThreateningAlliedSupportAircraft(level, aircraft, pilot, cand);
                boolean isExplicit = node.explicitPriorityEntityId >= 0 && cand.getId() == node.explicitPriorityEntityId;
                double score = computeDeconflictedScore(dSq * mult, otherEngagers, threatensSupport, isExplicit);
                if (score < bestScore) {
                    bestScore = score;
                    best = cand;
                }
            }
        }
        if (best != null) {
            recordEngagement(level, aircraft.getId(), best.getId(), now);
        }
        return best;
    }

    // Invoked from MixinSbwRadarAirOnly on SBW 0.8.9.2 RadarScanner.scan RETURN.
    // NON-DESTRUCTIVE: leaves SBW's native ground + air ScanResult completely unchanged,
    // while tapping airborne contacts from BOTH SBW radar blocks AND SBW radar vehicles into RadarDatalink
    // so allied AA (+45% range) and allied aircraft benefit from SBW radars just like UR radar trucks!
    @SuppressWarnings("unchecked")
    public static void tapSbwRadarScanResult(ServerLevel level, @Nullable Object config, @Nullable Object scanResult) {
        if (config == null || scanResult == null) return;
        initRadarReflect(config.getClass(), scanResult.getClass());
        if (mCfgSourceId == null || mResHostiles == null) {
            return;
        }
        try {
            String sourceId = (String) mCfgSourceId.invoke(config);
            Player owner = mCfgOwner != null ? (Player) mCfgOwner.invoke(config) : null;
            Object rawRadius = mCfgRadius != null ? mCfgRadius.invoke(config) : null;
            double radius = rawRadius instanceof Number n ? n.doubleValue() : 256.0D;
            boolean isBlockSource = sourceId != null && sourceId.startsWith("block_");
            VehicleEntity srcVehicle = null;
            if (sourceId != null && sourceId.startsWith("vehicle_")) {
                try {
                    int vehId = Integer.parseInt(sourceId.substring("vehicle_".length()));
                    Entity e = level.getEntity(vehId);
                    if (e instanceof VehicleEntity v) {
                        srcVehicle = v;
                    }
                } catch (NumberFormatException ignored) {
                }
            } else if (!isBlockSource && owner != null && owner.getVehicle() instanceof VehicleEntity v) {
                srcVehicle = v;
            }

            // Never allow non-radar optical gun trucks (e.g. ZU-23) to act as radar datalink emitters
            if (srcVehicle != null && (!HullClassifier.isGroundHull(srcVehicle) || !HullClassifier.hasOwnAirRadar(srcVehicle))) {
                return;
            }
            if (srcVehicle == null && !isBlockSource) {
                return;
            }

            List<Integer> rawHostiles = (List<Integer>) mResHostiles.invoke(scanResult);
            List<Entity> airHostileEntities = new ArrayList<>();
            if (rawHostiles != null) {
                for (Integer id : rawHostiles) {
                    if (id == null) continue;
                    Entity e = level.getEntity(id);
                    if (isAirRadarContact(e)) {
                        airHostileEntities.add(e);
                    }
                }
            }

            UUID ownerUuid = owner != null ? owner.getUUID() : null;
            if (srcVehicle != null) {
                if (ownerUuid == null && srcVehicle.getFirstPassenger() instanceof Mob m) {
                    ownerUuid = UnitCrewAdapter.getOwnerUuid(m);
                }
                publishFromVehicleRadar(level, srcVehicle, ownerUuid, radius, airHostileEntities);
            } else {
                Vec3 center = mCfgCenter != null ? (Vec3) mCfgCenter.invoke(config)
                        : (owner != null ? owner.position() : null);
                if (center != null) {
                    // Negative key keeps block radar nodes disjoint from positive entity IDs
                    int blockKey = -Math.max(1, Math.abs(sourceId.hashCode()));
                    publishFromRadarBlock(level, blockKey, center, ownerUuid, radius, airHostileEntities);
                }
            }
        } catch (Throwable ignored) {
        }
    }

    private static void initRadarReflect(Class<?> cfgCls, Class<?> resCls) {
        if (radarReflectInit) return;
        synchronized (RadarDatalink.class) {
            if (radarReflectInit) return;
            try { mCfgSourceId = cfgCls.getMethod("getSourceId"); } catch (Throwable ignored) {}
            try { mCfgOwner = cfgCls.getMethod("getOwner"); } catch (Throwable ignored) {}
            try { mCfgCenter = cfgCls.getMethod("getCenter"); } catch (Throwable ignored) {}
            try { mCfgRadius = cfgCls.getMethod("getRadius"); } catch (Throwable ignored) {}
            try { mResHostiles = resCls.getMethod("getHostileIds"); } catch (Throwable ignored) {
                try { mResHostiles = resCls.getMethod("component2"); } catch (Throwable ignored2) {}
            }
            try { mResNeutrals = resCls.getMethod("getNeutralIds"); } catch (Throwable ignored) {
                try { mResNeutrals = resCls.getMethod("component3"); } catch (Throwable ignored2) {}
            }
            try { mResPlayers = resCls.getMethod("component4"); } catch (Throwable ignored) {}
            radarReflectInit = true;
        }
    }

    private static boolean canShareWithPlayer(ServerLevel level, @Nullable UUID nodeOwner, UUID viewerId) {
        if (nodeOwner == null) return false;
        if (nodeOwner.equals(viewerId)) return true;
        if (DepotSavedData.canAccess(level, viewerId, nodeOwner)) return true;
        var p1 = level.getServer().getPlayerList().getPlayer(nodeOwner);
        var p2 = level.getServer().getPlayerList().getPlayer(viewerId);
        return p1 != null && p2 != null && p1.getTeam() != null && p1.isAlliedTo(p2);
    }

    private static boolean isAlliedNode(ServerLevel level, RadarNode node, Mob gunner) {
        UUID gunnerOwner = UnitCrewAdapter.getOwnerUuid(gunner);
        if (node.ownerUuid != null && gunnerOwner != null) {
            return canShareWithPlayer(level, node.ownerUuid, gunnerOwner);
        }
        if (node.ownerUuid != null) {
            return UnitCrewAdapter.isFriendlyNpcFaction(gunner);
        }
        if (node.friendlyNpc) {
            return gunnerOwner != null || UnitCrewAdapter.isFriendlyNpcFaction(gunner);
        }
        if (node.hostileFaction) {
            return UnitCrewAdapter.isHostileFaction(gunner);
        }
        return false;
    }
}
