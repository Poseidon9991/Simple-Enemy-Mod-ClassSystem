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
    private static final int MAX_TRACKS_PER_RADAR = 8;

    private static final class RadarNode {
        final int radarEntityId;
        @Nullable UUID ownerUuid;
        boolean friendlyNpc;
        boolean hostileFaction;
        Vec3 pos;
        double radarRange;
        long updatedTick;
        final List<UUID> airTrackUuids = new ArrayList<>(MAX_TRACKS_PER_RADAR);
        final List<Integer> airTrackIds = new ArrayList<>(MAX_TRACKS_PER_RADAR);

        RadarNode(int radarEntityId, Vec3 pos) {
            this.radarEntityId = radarEntityId;
            this.pos = pos;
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

    // Cached reflective accessors for SBW 0.8.9.2 RadarScanner$RadarConfig & ScanResult
    private static volatile boolean radarReflectInit = false;
    @Nullable private static Method mCfgSourceId;
    @Nullable private static Method mCfgOwner;
    @Nullable private static Method mCfgRadius;
    @Nullable private static Method mResDim;
    @Nullable private static Method mResHostiles;
    @Nullable private static Method mResNeutrals;
    @Nullable private static Method mResPlayers;
    @Nullable private static Method mResCopy;
    @Nullable private static Method mPlayerInfoId;

    private RadarDatalink() {}

    // Pure math helper for boosted AA engagement range when linked to a ground radar node.
    public static double computeBoostedRange(double baseAaRange, double radarRange, boolean isVls) {
        double cap = isVls ? 640.0D : Math.min(512.0D, Math.max(baseAaRange, radarRange));
        double candidate = Math.min(cap, Math.max(baseAaRange * 1.45D, radarRange * 0.90D));
        return Math.max(baseAaRange, candidate);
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
        publishInternal(level, radarVehicle, UnitCrewAdapter.getOwnerUuid(crew),
                UnitCrewAdapter.isFriendlyNpcFaction(crew), UnitCrewAdapter.isHostileFaction(crew),
                radarRange, sortedHostileAir);
    }

    public static void publishFromVehicleRadar(ServerLevel level, VehicleEntity radarVehicle,
                                               @Nullable UUID ownerUuid, double radarRange,
                                               List<Entity> hostileAir) {
        publishInternal(level, radarVehicle, ownerUuid, false, false, radarRange, hostileAir);
    }

    private static void publishInternal(ServerLevel level, VehicleEntity radarVehicle,
                                        @Nullable UUID ownerUuid, boolean friendlyNpc, boolean hostileFaction,
                                        double radarRange, List<Entity> sortedHostileAir) {
        Map<Integer, RadarNode> nodes = BY_DIM.computeIfAbsent(level.dimension(), k -> new ConcurrentHashMap<>());
        RadarNode node = nodes.computeIfAbsent(radarVehicle.getId(),
                id -> new RadarNode(id, radarVehicle.position()));
        node.pos = radarVehicle.position();
        node.radarRange = Math.max(128.0D, radarRange);
        node.ownerUuid = ownerUuid;
        node.friendlyNpc = friendlyNpc;
        node.hostileFaction = hostileFaction;
        node.updatedTick = level.getGameTime();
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
    }

    public record CuedResult(@Nullable Entity target, boolean linkedToRadar, double boostedRange,
                             boolean coversFullEnvelope) {}

    // Queries nearby deployed allied ground radars for cued air targets for SPAA / SAM vehicles.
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
                double score = dSq * mult;
                if (score < bestScore) {
                    bestScore = score;
                    best = cand;
                }
            }
        }
        return new CuedResult(best, linked, maxBoosted, coversAll && best == null);
    }

    // Queries allied / teammate ground radars to feed long-range hostile air tracks to allied aircraft
    // (fighters & attack helicopters), extending intercept acquisition across the ground radar envelope.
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
                double score = dSq * mult;
                if (score < bestScore) {
                    bestScore = score;
                    best = cand;
                }
            }
        }
        return best;
    }

    // Invoked from MixinSbwRadarAirOnly on SBW 0.8.9.2 RadarScanner.scan RETURN.
    // 1. Restricts vehicle radars to AIR-ONLY contacts (removes ground vehicles & ground players).
    // 2. Publishes air contacts detected by ground radar vehicles into RadarDatalink for allied AA & aircraft.
    @Nullable
    @SuppressWarnings("unchecked")
    public static Object filterVehicleRadarScanResult(ServerLevel level, @Nullable Object config, @Nullable Object scanResult) {
        if (config == null || scanResult == null) return scanResult;
        initRadarReflect(config.getClass(), scanResult.getClass());
        if (mCfgSourceId == null || mResHostiles == null || mResNeutrals == null || mResCopy == null) {
            return scanResult;
        }
        try {
            String sourceId = (String) mCfgSourceId.invoke(config);
            Player owner = mCfgOwner != null ? (Player) mCfgOwner.invoke(config) : null;
            boolean isVehicleSource = sourceId != null && sourceId.startsWith("vehicle_");
            VehicleEntity srcVehicle = null;
            if (isVehicleSource) {
                try {
                    int vehId = Integer.parseInt(sourceId.substring("vehicle_".length()));
                    Entity e = level.getEntity(vehId);
                    if (e instanceof VehicleEntity v) {
                        srcVehicle = v;
                    }
                } catch (NumberFormatException ignored) {
                }
            } else if (owner != null && owner.getVehicle() instanceof VehicleEntity v
                    && (sourceId == null || !sourceId.startsWith("block_"))) {
                isVehicleSource = true;
                srcVehicle = v;
            }
            if (!isVehicleSource) {
                return scanResult;
            }

            List<Integer> rawHostiles = (List<Integer>) mResHostiles.invoke(scanResult);
            List<Integer> rawNeutrals = (List<Integer>) mResNeutrals.invoke(scanResult);
            List<?> rawPlayers = mResPlayers != null ? (List<?>) mResPlayers.invoke(scanResult) : List.of();
            Object dimLoc = mResDim != null ? mResDim.invoke(scanResult) : level.dimension().location();

            List<Integer> airHostileIds = new ArrayList<>(rawHostiles.size());
            List<Entity> airHostileEntities = new ArrayList<>(rawHostiles.size());
            for (Integer id : rawHostiles) {
                if (id == null) continue;
                Entity e = level.getEntity(id);
                if (isAirRadarContact(e)) {
                    airHostileIds.add(id);
                    airHostileEntities.add(e);
                }
            }

            List<Integer> airNeutralIds = new ArrayList<>(rawNeutrals.size());
            for (Integer id : rawNeutrals) {
                if (id == null) continue;
                Entity e = level.getEntity(id);
                if (isAirRadarContact(e)) {
                    airNeutralIds.add(id);
                }
            }

            List<Object> airPlayers = new ArrayList<>(rawPlayers.size());
            for (Object info : rawPlayers) {
                if (info == null) continue;
                if (mPlayerInfoId == null) {
                    try {
                        mPlayerInfoId = info.getClass().getMethod("getId");
                    } catch (Throwable ignored) {
                    }
                }
                if (mPlayerInfoId != null) {
                    Object pid = mPlayerInfoId.invoke(info);
                    if (pid instanceof UUID uuid) {
                        Player p = level.getPlayerByUUID(uuid);
                        if (isAirRadarContact(p)) {
                            airPlayers.add(info);
                        }
                    }
                }
            }

            // Ground radar vehicles publish their air tracks to RadarDatalink for allied AA & aircraft!
            // Never allow non-radar optical gun trucks (e.g. ZU-23) to act as radar emitters.
            if (srcVehicle != null && HullClassifier.isGroundHull(srcVehicle)) {
                if (!HullClassifier.hasOwnAirRadar(srcVehicle)) {
                    return mResCopy.invoke(scanResult, dimLoc, List.of(), List.of(), List.of());
                }
                double radius = mCfgRadius != null ? ((Number) mCfgRadius.invoke(config)).doubleValue() : 256.0D;
                UUID ownerUuid = owner != null ? owner.getUUID() : null;
                if (ownerUuid == null && srcVehicle.getFirstPassenger() instanceof Mob m) {
                    ownerUuid = UnitCrewAdapter.getOwnerUuid(m);
                }
                publishFromVehicleRadar(level, srcVehicle, ownerUuid, radius, airHostileEntities);
            }

            return mResCopy.invoke(scanResult, dimLoc, airHostileIds, airNeutralIds, airPlayers);
        } catch (Throwable ignored) {
            return scanResult;
        }
    }

    private static void initRadarReflect(Class<?> cfgCls, Class<?> resCls) {
        if (radarReflectInit) return;
        synchronized (RadarDatalink.class) {
            if (radarReflectInit) return;
            try { mCfgSourceId = cfgCls.getMethod("getSourceId"); } catch (Throwable ignored) {}
            try { mCfgOwner = cfgCls.getMethod("getOwner"); } catch (Throwable ignored) {}
            try { mCfgRadius = cfgCls.getMethod("getRadius"); } catch (Throwable ignored) {}
            try { mResDim = resCls.getMethod("component1"); } catch (Throwable ignored) {}
            try { mResHostiles = resCls.getMethod("getHostileIds"); } catch (Throwable ignored) {
                try { mResHostiles = resCls.getMethod("component2"); } catch (Throwable ignored2) {}
            }
            try { mResNeutrals = resCls.getMethod("getNeutralIds"); } catch (Throwable ignored) {
                try { mResNeutrals = resCls.getMethod("component3"); } catch (Throwable ignored2) {}
            }
            try { mResPlayers = resCls.getMethod("component4"); } catch (Throwable ignored) {}
            for (Method m : resCls.getMethods()) {
                if ("copy".equals(m.getName()) && m.getParameterCount() == 4) {
                    mResCopy = m;
                    break;
                }
            }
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
