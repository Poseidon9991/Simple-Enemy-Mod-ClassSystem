package com.poseidon.sem_classsystem.compat.sbw.air;

import com.atsuishio.superbwarfare.entity.projectile.FlareDecoyEntity;
import com.atsuishio.superbwarfare.entity.projectile.MissileProjectile;
import com.atsuishio.superbwarfare.entity.projectile.SwarmDroneEntity;
import com.atsuishio.superbwarfare.entity.vehicle.base.VehicleEntity;
import com.poseidon.sem_classsystem.compat.sbw.HullClassifier;
import com.poseidon.sem_classsystem.compat.sbw.UltimaRatioCompat;
import com.poseidon.sem_classsystem.compat.sbw.VehicleWeapons;
import com.poseidon.sem_classsystem.config.ClassSystemConfig;
import net.minecraft.core.particles.ParticleTypes;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.sounds.SoundSource;
import net.minecraft.tags.DamageTypeTags;
import net.minecraft.util.Mth;
import net.minecraft.world.damagesource.DamageSource;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import net.minecraftforge.registries.ForgeRegistries;

import javax.annotation.Nullable;
import java.util.Iterator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;

// Dual-spectrum aircraft countermeasure & survivability system (IR Flares + Radar Chaff + armor hit cap).
// Works for BOTH AI-piloted and human-piloted aircraft across SBW, Ultima Ratio, FCP, and DragonRise.
public final class AircraftCountermeasures {

    private static final String NBT_CM_CHARGES = "semcs_cm_charges";
    private static final String NBT_LAST_BIG_HIT_TICK = "semcs_air_last_hit_tick";
    private static final String NBT_SPOOFED = "semcs_cm_spoofed";

    private static final long CHAFF_LIFETIME_TICKS = 75L;
    private static final double CHAFF_SPOOF_RADIUS = 48.0D;
    private static final double FLARE_SPOOF_RADIUS = 44.0D;
    private static final long MULTI_HIT_GRACE_TICKS = 10L;

    private static final AtomicInteger NEXT_CLOUD_ID = new AtomicInteger(1);

    private static final class ChaffCloud {
        final int id;
        final int targetVehicleId;
        final Vec3 pos;
        final long expiresAt;
        final boolean isCobra;
        final boolean isStealth;

        ChaffCloud(int id, int targetVehicleId, Vec3 pos, long expiresAt, boolean isCobra, boolean isStealth) {
            this.id = id;
            this.targetVehicleId = targetVehicleId;
            this.pos = pos;
            this.expiresAt = expiresAt;
            this.isCobra = isCobra;
            this.isStealth = isStealth;
        }
    }

    private static final Map<ResourceKey<Level>, Map<Integer, ChaffCloud>> CHAFF_BY_DIM = new ConcurrentHashMap<>();
    // Prevents spam-rolling the same (missile, decoy/cloud) pair every tick: key = ((long)missileId << 32) ^ (decoyId & 0xFFFFFFFFL)
    private static final Set<Long> ROLLED_PAIRS = ConcurrentHashMap.newKeySet();
    private static final ThreadLocal<Boolean> INTERNAL_DECOY_CALL = ThreadLocal.withInitial(() -> Boolean.FALSE);

    // Dual-version SBW compat (0.8.8.1 public fields vs 0.8.9.2 Kotlin getter/setter methods)
    private static volatile boolean missileApiResolved = false;
    @Nullable private static java.lang.reflect.Method mIsDistracted;
    @Nullable private static java.lang.reflect.Method mSetDistracted;
    @Nullable private static java.lang.reflect.Method mIsLostTarget;
    @Nullable private static java.lang.reflect.Method mSetLostTarget;
    @Nullable private static java.lang.reflect.Method mIsLost;
    @Nullable private static java.lang.reflect.Field fDistracted;
    @Nullable private static java.lang.reflect.Field fLostTarget;
    @Nullable private static java.lang.reflect.Field fLost;

    private static void resolveMissileApi() {
        if (missileApiResolved) return;
        synchronized (AircraftCountermeasures.class) {
            if (missileApiResolved) return;
            try { mIsDistracted = MissileProjectile.class.getMethod("isDistracted"); } catch (Throwable ignored) {}
            try { mSetDistracted = MissileProjectile.class.getMethod("setDistracted", boolean.class); } catch (Throwable ignored) {}
            try { mIsLostTarget = MissileProjectile.class.getMethod("isLostTarget"); } catch (Throwable ignored) {}
            try { mSetLostTarget = MissileProjectile.class.getMethod("setLostTarget", boolean.class); } catch (Throwable ignored) {}
            try { mIsLost = MissileProjectile.class.getMethod("isLost"); } catch (Throwable ignored) {}
            try { fDistracted = MissileProjectile.class.getField("distracted"); } catch (Throwable ignored) {}
            try { fLostTarget = MissileProjectile.class.getField("lostTarget"); } catch (Throwable ignored) {}
            try { fLost = MissileProjectile.class.getField("lost"); } catch (Throwable ignored) {}
            missileApiResolved = true;
        }
    }

    public static boolean isMissileAlreadyDefeated(MissileProjectile m) {
        resolveMissileApi();
        try {
            if (mIsDistracted != null && Boolean.TRUE.equals(mIsDistracted.invoke(m))) return true;
            if (fDistracted != null && fDistracted.getBoolean(m)) return true;
            if (mIsLostTarget != null && Boolean.TRUE.equals(mIsLostTarget.invoke(m))) return true;
            if (fLostTarget != null && fLostTarget.getBoolean(m)) return true;
            if (mIsLost != null && Boolean.TRUE.equals(mIsLost.invoke(m))) return true;
            if (fLost != null && fLost.getBoolean(m)) return true;
        } catch (Throwable ignored) {
        }
        return false;
    }

    private static void markMissileDefeated(MissileProjectile m) {
        resolveMissileApi();
        try {
            if (mSetDistracted != null) mSetDistracted.invoke(m, true);
            else if (fDistracted != null) fDistracted.setBoolean(m, true);
        } catch (Throwable ignored) {}
        try {
            if (mSetLostTarget != null) mSetLostTarget.invoke(m, true);
            else if (fLostTarget != null) fLostTarget.setBoolean(m, true);
        } catch (Throwable ignored) {}
    }

    private AircraftCountermeasures() {}

    public static void clearAll() {
        CHAFF_BY_DIM.clear();
        ROLLED_PAIRS.clear();
    }

    public static int maxCountermeasureCharges(VehicleEntity aircraft) {
        if (UltimaRatioCompat.isUnmannedUcav(aircraft)) return 6;
        if (HullClassifier.isHelicopterHull(aircraft)) return 10;
        return 12;
    }

    public static int remainingCountermeasures(VehicleEntity aircraft) {
        var tag = aircraft.getPersistentData();
        if (!tag.contains(NBT_CM_CHARGES)) {
            int max = maxCountermeasureCharges(aircraft);
            tag.putInt(NBT_CM_CHARGES, max);
            return max;
        }
        return Math.max(0, tag.getInt(NBT_CM_CHARGES));
    }

    public static boolean hasCountermeasures(VehicleEntity aircraft) {
        return remainingCountermeasures(aircraft) > 0;
    }

    public static void refillCountermeasures(VehicleEntity aircraft) {
        aircraft.getPersistentData().putInt(NBT_CM_CHARGES, maxCountermeasureCharges(aircraft));
    }

    public static boolean isStealthAirframe(@Nullable VehicleEntity aircraft) {
        if (aircraft == null) return false;
        if (UltimaRatioCompat.isF35(aircraft)) return true;
        ResourceLocation key = ForgeRegistries.ENTITY_TYPES.getKey(aircraft.getType());
        if (key == null) return false;
        String p = key.getPath().toLowerCase(Locale.ROOT);
        return p.contains("f_35") || p.contains("f35")
                || p.contains("f_22") || p.contains("f22")
                || p.contains("j_20") || p.contains("j20")
                || p.contains("su_57") || p.contains("su57")
                || p.contains("b_2") || p.contains("b2_spirit")
                || p.contains("stealth");
    }

    // Called from MixinVehicleDamageRedirect on VehicleEntity.releaseDecoy() TAIL so human players
    // popping SBW flares in any airborne aircraft ALSO deploy a Radar Chaff cloud!
    public static void onVehicleDecoyReleased(VehicleEntity vehicle) {
        if (Boolean.TRUE.equals(INTERNAL_DECOY_CALL.get())) return;
        if (vehicle.level().isClientSide() || vehicle.onGround()) return;
        if (!HullClassifier.isAirHull(vehicle)) return;
        if (!ClassSystemConfig.sbwAircraftCountermeasuresEnabled()) return;
        deployChaffCloud(vehicle, false);
    }

    // Primary AI countermeasure burst: releases IR Flares (native SBW decoy OR synthesized FlareDecoyEntity)
    // AND deploys a Radar Chaff cloud behind the aircraft.
    public static boolean deployFlareAndChaff(VehicleEntity aircraft, @Nullable Mob pilot, boolean isCobra) {
        if (aircraft.level().isClientSide() || aircraft.onGround()) return false;
        if (!ClassSystemConfig.sbwAircraftCountermeasuresEnabled()) {
            return VehicleWeapons.tryReleaseDecoy(aircraft);
        }
        int charges = remainingCountermeasures(aircraft);
        boolean releasedNative = false;
        INTERNAL_DECOY_CALL.set(Boolean.TRUE);
        try {
            releasedNative = VehicleWeapons.tryReleaseDecoy(aircraft);
        } finally {
            INTERNAL_DECOY_CALL.set(Boolean.FALSE);
        }
        if (!releasedNative && charges <= 0) {
            return false;
        }
        if (!releasedNative) {
            spawnFallbackFlarePair(aircraft);
        }
        if (charges > 0) {
            aircraft.getPersistentData().putInt(NBT_CM_CHARGES, charges - 1);
        }
        deployChaffCloud(aircraft, isCobra);
        return true;
    }

    private static void spawnFallbackFlarePair(VehicleEntity aircraft) {
        if (!(aircraft.level() instanceof ServerLevel sl)) return;
        double yawRad = Math.toRadians(aircraft.getYRot());
        double fwdX = -Math.sin(yawRad);
        double fwdZ = Math.cos(yawRad);
        double rightX = -fwdZ;
        double rightZ = fwdX;
        Vec3 base = aircraft.getBoundingBox().getCenter().add(-fwdX * 1.4D, -0.4D, -fwdZ * 1.4D);

        for (int side = -1; side <= 1; side += 2) {
            try {
                FlareDecoyEntity flare = new FlareDecoyEntity(sl);
                flare.setPos(base.x + rightX * side * 1.2D, base.y, base.z + rightZ * side * 1.2D);
                Vec3 ejectDir = new Vec3(rightX * side * 0.85D - fwdX * 0.45D, -0.35D, rightZ * side * 0.85D - fwdZ * 0.45D);
                flare.decoyShoot(aircraft, ejectDir, 0.95F, 8.0F);
                sl.addFreshEntity(flare);
            } catch (Throwable ignored) {
            }
        }
        sl.playSound(null, aircraft.getX(), aircraft.getY(), aircraft.getZ(),
                SoundEvents.FIREWORK_ROCKET_LAUNCH, SoundSource.NEUTRAL, 1.4F, 1.45F);
    }

    private static void deployChaffCloud(VehicleEntity aircraft, boolean isCobra) {
        if (!(aircraft.level() instanceof ServerLevel sl)) return;
        double yawRad = Math.toRadians(aircraft.getYRot());
        double fwdX = -Math.sin(yawRad);
        double fwdZ = Math.cos(yawRad);
        Vec3 cloudPos = aircraft.getBoundingBox().getCenter().add(-fwdX * 2.5D, -0.3D, -fwdZ * 2.5D);
        int id = NEXT_CLOUD_ID.getAndIncrement();
        long expires = sl.getGameTime() + CHAFF_LIFETIME_TICKS;
        Map<Integer, ChaffCloud> map = CHAFF_BY_DIM.computeIfAbsent(sl.dimension(), k -> new ConcurrentHashMap<>());
        if (map.size() > 128) {
            long now = sl.getGameTime();
            map.values().removeIf(c -> now > c.expiresAt);
        }
        map.put(id, new ChaffCloud(id, aircraft.getId(), cloudPos, expires, isCobra, isStealthAirframe(aircraft)));

        // Shimmering metallic chaff burst particles + subtle puff behind aircraft
        sl.sendParticles(ParticleTypes.ELECTRIC_SPARK, cloudPos.x, cloudPos.y, cloudPos.z,
                16, 2.2D, 1.4D, 2.2D, 0.12D);
        sl.sendParticles(ParticleTypes.CRIT, cloudPos.x, cloudPos.y, cloudPos.z,
                12, 2.4D, 1.2D, 2.4D, 0.08D);
        sl.sendParticles(ParticleTypes.CLOUD, cloudPos.x, cloudPos.y, cloudPos.z,
                6, 1.6D, 0.9D, 1.6D, 0.02D);
    }

    // Pure classification helper (unit-testable): radar-guided SAMs/AAMs vs IR heat-seekers.
    public static boolean isRadarGuidedMissilePath(@Nullable String path) {
        if (path == null || path.isEmpty()) return false;
        String p = path.toLowerCase(Locale.ROOT);
        if (p.contains("fim") || p.contains("igla") || p.contains("9m336") || p.contains("stinger")
                || p.contains("sidewinder") || p.contains("aim_9") || p.contains("aim9")
                || p.contains("r_73") || p.contains("r73") || p.contains("r_60") || p.contains("r60")
                || p.contains("mistral") || p.contains("ty_90") || p.contains("ty90")
                || p.contains("pl_5") || p.contains("pl5") || p.contains("pl_8") || p.contains("pl8")
                || p.contains("magic")) {
            return false;
        }
        return p.contains("aster") || p.contains("mica") || p.contains("meteor") || p.contains("9m100")
                || p.contains("120") || p.contains("amraam") || p.contains("sparrow") || p.contains("aim_7")
                || p.contains("r_77") || p.contains("r77") || p.contains("pl_12") || p.contains("pl12")
                || p.contains("sd_10") || p.contains("sd10") || p.contains("patriot") || p.contains("hq_")
                || p.contains("hq16") || p.contains("tor") || p.contains("buk") || p.contains("s300")
                || p.contains("s400") || p.contains("sam") || p.contains("radar");
    }

    public static boolean isRadarGuided(MissileProjectile missile) {
        String cls = missile.getClass().getSimpleName().toLowerCase(Locale.ROOT);
        if (cls.contains("fim92") || cls.contains("igla") || cls.contains("9m336")) {
            return false;
        }
        if (cls.contains("9m100") || cls.contains("aster") || cls.contains("mica") || cls.contains("meteor")) {
            return true;
        }
        ResourceLocation key = ForgeRegistries.ENTITY_TYPES.getKey(missile.getType());
        return key != null && isRadarGuidedMissilePath(key.getPath());
    }

    private static boolean isHeavyHighEccmSam(MissileProjectile missile) {
        ResourceLocation key = ForgeRegistries.ENTITY_TYPES.getKey(missile.getType());
        if (key == null) return false;
        String p = key.getPath().toLowerCase(Locale.ROOT);
        return p.contains("aster") || p.contains("patriot") || p.contains("s300")
                || p.contains("s400") || p.contains("meteor");
    }

    // Pure countermeasure probability model (unit-testable).
    // notchCosAbs = |dot(aircraftVelDir, missileToAircraftDir)| in [0..1]: 0 = perfect 90 deg beam notch, 1 = flying straight.
    public static double computeSpoofChance(boolean radarGuided, boolean hasChaff, boolean hasFlare,
                                            double notchCosAbs, boolean isCobra, boolean isStealth,
                                            boolean isHeavySam) {
        double notchBonus = notchCosAbs <= 0.45D ? 0.26D : (notchCosAbs <= 0.70D ? 0.12D : 0.0D);
        double cobraBonus = isCobra ? 0.28D : 0.0D;
        double stealthBonus = (radarGuided && isStealth) ? 0.16D : 0.0D;

        double base = 0.0D;
        if (radarGuided) {
            if (hasChaff) {
                base = isHeavySam ? 0.38D : 0.50D;
            } else if (hasFlare) {
                base = 0.14D;
            }
        } else {
            if (hasFlare) {
                base = 0.58D;
            } else if (hasChaff) {
                base = 0.14D;
            }
        }
        if (base <= 0.0D) return 0.0D;
        double total = base + notchBonus + cobraBonus + stealthBonus;
        double maxCap = isHeavySam ? 0.82D : 0.92D;
        return Mth.clamp(total, 0.05D, maxCap);
    }

    // Called every tick on live server-side MissileProjectiles from MixinMissileCountermeasures.
    public static void tickMissileCountermeasures(MissileProjectile missile) {
        if (missile.level().isClientSide() || !missile.isAlive() || missile.isRemoved()) return;
        if (missile instanceof SwarmDroneEntity) return;
        if (!ClassSystemConfig.sbwAircraftCountermeasuresEnabled()) return;
        if (isMissileAlreadyDefeated(missile) || missile.getPersistentData().getBoolean(NBT_SPOOFED)) {
            return;
        }
        if (!(missile.level() instanceof ServerLevel sl)) return;
        String targetUuidStr = missile.getTargetUUID();
        if (targetUuidStr == null || targetUuidStr.isEmpty() || "none".equalsIgnoreCase(targetUuidStr)) return;

        Entity target;
        try {
            target = sl.getEntity(UUID.fromString(targetUuidStr));
        } catch (IllegalArgumentException e) {
            return;
        }
        VehicleEntity targetAircraft = null;
        if (target instanceof VehicleEntity v && HullClassifier.isAirHull(v) && !v.onGround()) {
            targetAircraft = v;
        } else if (target != null && target.getVehicle() instanceof VehicleEntity v
                && HullClassifier.isAirHull(v) && !v.onGround()) {
            targetAircraft = v;
        }
        if (targetAircraft == null) return;

        Vec3 mPos = missile.position();
        Vec3 airPos = targetAircraft.getBoundingBox().getCenter();
        double distToAir = mPos.distanceTo(airPos);
        // Only check countermeasures inside terminal engagement envelope (<= 75m)
        if (distToAir > 75.0D) return;

        // Compute beam-notch cosine: 0 = flying 90 deg perpendicular to missile, 1 = flying straight toward/away
        Vec3 mToAir = airPos.subtract(mPos);
        Vec3 airVel = targetAircraft.getDeltaMovement();
        double notchCosAbs = 1.0D;
        if (mToAir.lengthSqr() > 1.0E-4D && airVel.lengthSqr() > 0.01D) {
            notchCosAbs = Math.abs(mToAir.normalize().dot(airVel.normalize()));
        }

        boolean radarGuided = isRadarGuided(missile);
        boolean heavySam = isHeavyHighEccmSam(missile);
        boolean stealth = isStealthAirframe(targetAircraft);

        // 1. Check active Chaff clouds deployed by this aircraft
        ChaffCloud matchedCloud = null;
        Map<Integer, ChaffCloud> clouds = CHAFF_BY_DIM.get(sl.dimension());
        long now = sl.getGameTime();
        if (clouds != null && !clouds.isEmpty()) {
            Iterator<ChaffCloud> it = clouds.values().iterator();
            while (it.hasNext()) {
                ChaffCloud c = it.next();
                if (now > c.expiresAt) {
                    it.remove();
                    continue;
                }
                if (c.targetVehicleId != targetAircraft.getId()) continue;
                if (c.pos.distanceToSqr(mPos) <= CHAFF_SPOOF_RADIUS * CHAFF_SPOOF_RADIUS) {
                    matchedCloud = c;
                    break;
                }
            }
        }

        // 2. Check live FlareDecoyEntity flares near the missile
        FlareDecoyEntity matchedFlare = null;
        AABB flareBox = missile.getBoundingBox().inflate(FLARE_SPOOF_RADIUS);
        List<FlareDecoyEntity> flares = sl.getEntitiesOfClass(FlareDecoyEntity.class, flareBox,
                f -> f.isAlive() && !f.isRemoved());
        if (!flares.isEmpty()) {
            double bestD = Double.MAX_VALUE;
            for (FlareDecoyEntity f : flares) {
                double d = f.distanceToSqr(missile);
                if (d < bestD) {
                    bestD = d;
                    matchedFlare = f;
                }
            }
        }

        if (matchedCloud == null && matchedFlare == null) return;

        int decoyKeyId = matchedCloud != null ? (0x40000000 | matchedCloud.id) : matchedFlare.getId();
        long pairKey = (((long) missile.getId()) << 32) ^ (decoyKeyId & 0xFFFFFFFFL);
        if (ROLLED_PAIRS.size() > 4096) {
            ROLLED_PAIRS.clear();
        }
        if (!ROLLED_PAIRS.add(pairKey)) {
            return; // Already evaluated against this flare/chaff cloud
        }

        boolean isCobra = matchedCloud != null && matchedCloud.isCobra;
        double chance = computeSpoofChance(radarGuided, matchedCloud != null, matchedFlare != null,
                notchCosAbs, isCobra, stealth, heavySam);
        if (sl.random.nextDouble() < chance) {
            Vec3 spoofPos = matchedFlare != null ? matchedFlare.position() : matchedCloud.pos;
            if (matchedFlare != null) {
                missile.setTargetUUID(matchedFlare.getStringUUID());
            } else {
                missile.setTargetUUID("none");
            }
            markMissileDefeated(missile);
            missile.getPersistentData().putBoolean(NBT_SPOOFED, true);

            // Visibly steer missile away toward the decoy/chaff cloud so it arcs past harmlessly
            Vec3 curVel = missile.getDeltaMovement();
            double spd = Math.max(0.8D, curVel.length());
            Vec3 toDecoy = spoofPos.subtract(mPos);
            if (toDecoy.lengthSqr() > 0.25D) {
                Vec3 blended = curVel.normalize().scale(0.45D).add(toDecoy.normalize().scale(0.55D)).normalize();
                missile.setDeltaMovement(blended.scale(spd));
                missile.hurtMarked = true;
            }
            sl.sendParticles(ParticleTypes.CLOUD, mPos.x, mPos.y, mPos.z, 5, 0.5D, 0.5D, 0.5D, 0.03D);
        }
    }

    // Pure damage-cap math (unit-testable): prevents 1-shot kills on airborne aircraft while keeping multi-hit kills lethal.
    public static float computeCappedAircraftDamage(float computedDamage, float maxHealth,
                                                    double maxHitFraction, boolean inGraceWindow) {
        if (computedDamage <= 0.0F || maxHealth <= 0.0F || maxHitFraction >= 0.999D) {
            return computedDamage;
        }
        if (inGraceWindow) {
            return 0.0F;
        }
        float cap = (float) Math.max(1.0D, maxHealth * maxHitFraction);
        return Math.min(computedDamage, cap);
    }

    // Applied inside MixinVehicleDamageRedirect on airborne aircraft hurt():
    // 1. Caps massive single-hit missile/blast damage so jets/helis survive hit 1 (taking ~2-3 hits to down).
    // 2. Absorbs same-missile direct+splash double-hits within a 10-tick grace window.
    // 3. Reflexively pops flares/chaff and emits battle smoke on heavy damage.
    public static float capAirborneAircraftDamage(VehicleEntity vehicle, DamageSource source, float computedDamage) {
        if (!Float.isFinite(computedDamage) || computedDamage <= 0.0F || vehicle.level().isClientSide()) {
            return computedDamage;
        }
        if (vehicle.isWreck() || !HullClassifier.isAirHull(vehicle) || vehicle.onGround()) return computedDamage;
        if (source.is(DamageTypeTags.BYPASSES_INVULNERABILITY)) return computedDamage;

        double maxFrac = ClassSystemConfig.sbwAircraftMaxSingleHitFraction();
        if (maxFrac >= 0.999D) return computedDamage;

        float maxHp = vehicle.getMaxHealth();
        if (maxHp <= 0.0F) return computedDamage;

        boolean heavyOrMissile = source.is(DamageTypeTags.IS_EXPLOSION)
                || source.getDirectEntity() instanceof MissileProjectile
                || computedDamage > maxHp * maxFrac;
        if (!heavyOrMissile) return computedDamage;

        long now = vehicle.level().getGameTime();
        long lastBig = vehicle.getPersistentData().getLong(NBT_LAST_BIG_HIT_TICK);
        if (lastBig > now) {
            vehicle.getPersistentData().remove(NBT_LAST_BIG_HIT_TICK);
            lastBig = 0L;
        }
        boolean inGrace = lastBig > 0L && (now - lastBig) <= MULTI_HIT_GRACE_TICKS;
        float capped = computeCappedAircraftDamage(computedDamage, maxHp, maxFrac, inGrace);

        if (!inGrace && computedDamage > maxHp * 0.20F) {
            vehicle.getPersistentData().putLong(NBT_LAST_BIG_HIT_TICK, now);
            // Reflexive flare+chaff pop when surviving a big hit (AI crew)
            if (vehicle.getFirstPassenger() instanceof Mob pilot) {
                deployFlareAndChaff(vehicle, pilot, false);
            }
            if (vehicle.level() instanceof ServerLevel sl && vehicle.getHealth() - capped < maxHp * 0.65F) {
                Vec3 c = vehicle.getBoundingBox().getCenter();
                sl.sendParticles(ParticleTypes.LARGE_SMOKE, c.x, c.y, c.z, 10, 1.4D, 0.8D, 1.4D, 0.04D);
                sl.sendParticles(ParticleTypes.FLAME, c.x, c.y, c.z, 5, 0.8D, 0.5D, 0.8D, 0.03D);
            }
        }
        return capped;
    }
}
