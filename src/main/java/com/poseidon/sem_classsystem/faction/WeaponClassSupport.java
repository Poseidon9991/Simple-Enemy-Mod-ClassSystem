// Faction package - helpers that work with the class field our mixin
// injects onto every AbstractUnit
package com.poseidon.sem_classsystem.faction;

import com.poseidon.sem_classsystem.bridge.IClassifiedUnit;
import com.poseidon.sem_classsystem.config.ClassSystemConfig;
import com.tacz.guns.api.TimelessAPI;
import com.tacz.guns.api.item.IGun;
import com.tacz.guns.resource.index.CommonGunIndex;
import com.tacz.guns.resource.pojo.data.gun.BulletData;
import com.tacz.guns.resource.pojo.data.gun.ExplosionData;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.util.RandomSource;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.OwnableEntity;
import net.minecraft.world.entity.animal.IronGolem;
import net.minecraft.world.entity.npc.AbstractVillager;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.ClipContext;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;
import net.nekoyuni.SimpleEnemyMod.entity.unit.AbstractUnit;
import net.nekoyuni.SimpleEnemyMod.entity.unit.PmcUnitEntity;

import javax.annotation.Nullable;
import java.util.List;

public final class WeaponClassSupport {

    // Utility class - never instantiated
    private WeaponClassSupport() {
    }

    // NBT key used to persist the class across world save/load
    public static final String NBT_KEY = "semcs_weapon_class";

    // Read the class off any entity. null if it is not a patched SEM unit
    // or no class was assigned yet.
    @Nullable
    public static WeaponClass get(Entity entity) {
        if (entity instanceof IClassifiedUnit classified) {
            return classified.semcs$getWeaponClass();
        }
        return null;
    }

    // Only SEM's own three concrete unit types plus our two take part in
    // the class system: BHQ via the AbstractUnit mixin, VDF militia via its
    // native IClassifiedUnit implementation.
    // Addon subclasses (e.g. sewv's medics/engineers/commanders) keep their
    // own weapons and fire rules - assigning them a random class could
    // fire-gate their custom guns, so they stay classless on purpose.
    public static boolean isClassifiable(Entity entity) {
        Class<?> c = entity.getClass();
        return c == net.nekoyuni.SimpleEnemyMod.entity.unit.RUunitEntity.class
                || c == net.nekoyuni.SimpleEnemyMod.entity.unit.USunitEntity.class
                || c == net.nekoyuni.SimpleEnemyMod.entity.unit.PmcUnitEntity.class
                || c == com.poseidon.sem_classsystem.entity.BhqUnitEntity.class
                || c == com.poseidon.sem_classsystem.entity.VdfUnitEntity.class
                || c == com.poseidon.sem_classsystem.entity.TerroristUnitEntity.class;
    }

    // The class that actually drives combat tuning RIGHT NOW: if the unit
    // is holding a gun that belongs to a known class, that gun's class wins
    // (this is how subclasses work - hand any soldier a pistol and it fights
    // like a Sidearm while keeping its real class). Unmapped guns fall back
    // to the assigned class; classless units stay classless either way.
    @Nullable
    public static WeaponClass getEffective(Entity entity) {
        if (entity instanceof IClassifiedUnit classified) {
            return classified.semcs$getCachedEffectiveClass();
        }
        if (!(entity instanceof LivingEntity living)) {
            return get(entity);
        }
        return computeEffective(living, living.getMainHandItem());
    }

    @Nullable
    public static WeaponClass computeEffective(LivingEntity living, ItemStack held) {
        WeaponClass cls = get(living);
        if (cls == null) {
            return null;
        }
        IGun iGun = IGun.getIGunOrNull(held);
        if (iGun != null) {
            WeaponClass gunClass = ClassLoadouts.inferClass(iGun.getGunId(held));
            // JACK is the exception to "gun class wins": it keeps its own
            // middling tuning on every weapon - that IS its identity.
            // Subclass guns (pistols) still overlay, same as everyone.
            if (gunClass != null && (cls != WeaponClass.JACK || gunClass.isSubclass())) {
                return gunClass;
            }
        }
        return cls;
    }

    // Vertical "FOV" tolerance for range checks: SEM gates engage/hold on
    // raw 3D distance, so a target standing a few blocks up a roof or hill
    // reads as much farther away and the unit never engages. Give 12 free
    // blocks of elevation difference - only excess height still counts.
    // Shared by the fire-goal and approach-goal mixins so both agree.
    private static final double VERTICAL_TOLERANCE = 12.0;

    public static double elevationTolerantDistanceSqr(Entity a, Entity b) {
        double dx = a.getX() - b.getX();
        double dz = a.getZ() - b.getZ();
        double dy = Math.abs(a.getY() - b.getY()) - VERTICAL_TOLERANCE;
        return dx * dx + dz * dz + (dy > 0.0 ? dy * dy : 0.0);
    }

    // Get the unit's class, rolling and storing a random one if unset.
    // Uniform pick over the assignable (non-subclass) classes.
    @Nullable
    public static WeaponClass getOrAssign(Entity entity, RandomSource random) {
        if (!(entity instanceof IClassifiedUnit classified) || !isClassifiable(entity)) {
            return null;
        }
        WeaponClass cls = classified.semcs$getWeaponClass();
        if (entity instanceof com.poseidon.sem_classsystem.entity.TerroristUnitEntity) {
            if (!com.poseidon.sem_classsystem.entity.TerroristUnitEntity.isAllowedClass(cls)) {
                cls = com.poseidon.sem_classsystem.entity.TerroristUnitEntity.rollAllowedClass(random);
                classified.semcs$setWeaponClass(cls);
            }
            return cls;
        }
        if (cls == null) {
            WeaponClass[] all = WeaponClass.mainClasses();
            cls = all[random.nextInt(all.length)];
            classified.semcs$setWeaponClass(cls);
        }
        return cls;
    }

    // Restore the class saved in NBT (world load). Returns false if absent.
    public static boolean restoreFromTag(Entity entity, net.minecraft.nbt.CompoundTag tag) {
        if (!(entity instanceof IClassifiedUnit classified) || !isClassifiable(entity)
                || !tag.contains(NBT_KEY)) {
            return false;
        }
        classified.semcs$setWeaponClass(WeaponClass.byName(tag.getString(NBT_KEY)));
        return true;
    }

    // Write the class into NBT (world save). Null class -> nothing written.
    public static void saveToTag(Entity entity, net.minecraft.nbt.CompoundTag tag) {
        WeaponClass cls = get(entity);
        if (cls != null) {
            tag.putString(NBT_KEY, cls.name());
        }
    }

    // No floating nameplate at all - the class lives only in the inventory
    // GUI title ("PMC Unit Equipment - Camper"). Strips nameplates WE
    // generated ("RU Unit", "RU Unit - Breacher") from existing units too,
    // while leaving player-given nametag names alone.
    public static void applyDisplayName(AbstractUnit unit) {
        WeaponClass cls = get(unit);
        UnitClass faction = UnitClass.of(unit);
        if (cls == null || faction == null) {
            return;   // no class -> nothing of ours to strip
        }
        Component name = unit.getCustomName();
        if (name == null) {
            return;
        }
        String label = faction.name().split("_")[0] + " Unit";  // "RU Unit", "BHQ Unit"
        String text = name.getString();
        if (text.equals(label) || text.startsWith(label + " - ")) {
            unit.setCustomName(null);
            unit.setCustomNameVisible(false);
        }
    }

    // ---- jack-of-all-trades stance ------------------------------------------
    // Jack fights at whatever range suits the gun in its hands instead of
    // one fixed band - a shotgun Jack closes in, a marksman Jack stands off.
    // The mixins call these when the effective class is JACK.

    // TaCZ weapon type of the held gun ("rifle", "rpg", ...), null for
    // non-guns / unresolvable ids.
    @Nullable
    public static String heldGunType(LivingEntity living) {
        ItemStack held = living.getMainHandItem();
        IGun iGun = IGun.getIGunOrNull(held);
        if (iGun == null) {
            return null;
        }
        ResourceLocation gunId = iGun.getGunId(held);
        return gunId == null ? null
                : TimelessAPI.getCommonGunIndex(gunId)
                        .map(com.tacz.guns.resource.index.CommonGunIndex::getType)
                        .orElse(null);
    }

    // Preferred fighting distance per held weapon type - the Rifleman value
    // is the default for unmapped/exotic types.
    public static double jackEngageDistance(@Nullable String gunType) {
        if (gunType == null) return 45.0;
        return switch (gunType) {
            case "shotgun" -> 14.0;
            case "smg" -> 25.0;
            case "sniper" -> 90.0;
            case "mg" -> 50.0;
            case "rpg" -> 42.0;
            case "pistol" -> 25.0;
            default -> 45.0;    // rifle & friends
        };
    }

    // Max-fire-distance multiplier per held weapon type (scales SEM's ~90).
    public static double jackShootDistance(@Nullable String gunType) {
        if (gunType == null) return 0.8;
        return switch (gunType) {
            case "shotgun" -> 0.35;
            case "smg" -> 0.55;
            case "sniper" -> 1.15;
            case "mg" -> 1.0;
            case "rpg" -> 0.8;
            case "pistol" -> 0.5;
            default -> 0.8;
        };
    }

    // Approach speed per held weapon type - rush in with CQB guns, plant
    // with crew-served ones.
    public static double jackApproachSpeed(@Nullable String gunType) {
        if (gunType == null) return 1.0;
        return switch (gunType) {
            case "shotgun" -> 1.15;
            case "mg", "rpg" -> 0.9;
            default -> 1.0;
        };
    }

    // ---- recruit preference ------------------------------------------------
    // The class a player wants the next Recruit Table soldier to be.
    // Stored in the player's persistent NBT so it survives death + relog.
    public static final String RECRUIT_KEY = "semcs_recruit_class";

    // Read the player's chosen recruit class. null = "random" (default).
    @Nullable
    public static WeaponClass getRecruitPreference(net.minecraft.world.entity.player.Player player) {
        String key = player.getPersistentData().getString(RECRUIT_KEY);
        return key.isEmpty() ? null : WeaponClass.byConfigKey(key);
    }

    // Write the preference; null clears it back to "random".
    public static void setRecruitPreference(net.minecraft.world.entity.player.Player player,
                                            @Nullable WeaponClass cls) {
        player.getPersistentData().putString(RECRUIT_KEY,
                cls == null ? "" : cls.configKey());
    }

    // Pretty label for the actionbar / command feedback.
    public static String recruitPreferenceLabel(net.minecraft.world.entity.player.Player player) {
        WeaponClass cls = getRecruitPreference(player);
        return cls == null ? "Random" : ClassSystemConfig.classNickname(cls);
    }

    // ---- combat line-of-sight & friendly classification ------------------

    // Vanilla Sensing uses Block.VISUAL (fails on leaves, tall grass, panes).
    // Smoke screens block vision unless the shooter has active Thermal/Smart optics.
    // When visual LoS fails, probe eye, chest, and crown with Block.COLLIDER so
    // units shoot targets visible through foliage or partial cover instead of staring.
    public static boolean hasCombatLineOfSight(Mob shooter, LivingEntity target) {
        if (com.poseidon.sem_classsystem.world.SmokeVision.isVisionBlocked(shooter, target)) {
            return false;
        }
        if (shooter.getSensing().hasLineOfSight(target)) {
            return true;
        }
        Vec3 eye = shooter.getEyePosition();
        Vec3[] aims = {
                target.getEyePosition(),
                target.position().add(0.0D, target.getBbHeight() * 0.55D, 0.0D),
                target.getEyePosition().add(0.0D, 0.15D, 0.0D)
        };
        for (Vec3 aim : aims) {
            var hit = shooter.level().clip(new ClipContext(
                    eye, aim, ClipContext.Block.COLLIDER, ClipContext.Fluid.NONE, shooter));
            if (hit.getType() == HitResult.Type.MISS) {
                return true;
            }
        }
        return false;
    }

    // Unified friendly/protected check so blast safety, centroids, and fire-line
    // checks never exclude Player/VDF/BHQ/Golem/Villager teammates.
    public static boolean isProtectedOrSameTeam(LivingEntity shooter, Entity other) {
        if (other == shooter) {
            return true;
        }
        if (!(other instanceof LivingEntity living)) {
            return false;
        }
        if (shooter.isAlliedTo(living)) {
            return true;
        }
        UnitClass own = UnitClass.of(shooter);
        UnitClass their = UnitClass.of(living);
        if (own != null && own == their) {
            return true;
        }
        boolean ownFriendlySide = own == UnitClass.PMC_UNIT
                || own == UnitClass.BHQ_UNIT
                || own == UnitClass.VDF_UNIT
                || shooter instanceof PmcUnitEntity;
        if (!ownFriendlySide) {
            return false;
        }
        if (their == UnitClass.PMC_UNIT || their == UnitClass.BHQ_UNIT || their == UnitClass.VDF_UNIT) {
            return true;
        }
        if (living instanceof Player || living instanceof IronGolem || living instanceof AbstractVillager) {
            return true;
        }
        if (living instanceof OwnableEntity ownable) {
            LivingEntity owner = ownable.getOwner();
            if (owner instanceof Player || (owner != null && owner != living && isProtectedOrSameTeam(shooter, owner))) {
                return true;
            }
        }
        return false;
    }

    // ---- launcher ballistics & explosive blast safety --------------------

    // Solves the flattest TaCZ projectile pitch (including gravity + air friction)
    // from eye -> aimPos, writing predicted flight ticks into outFlightTicks[0]
    // and returning the aim-Y offset above aimPos.
    public static double solveBallisticAimUp(Vec3 eye, Vec3 aimPos, BulletData bullet,
                                             @Nullable double[] outFlightTicks) {
        double dx = aimPos.x - eye.x;
        double dz = aimPos.z - eye.z;
        double range = Math.sqrt(dx * dx + dz * dz);
        double dy = aimPos.y - eye.y;
        double speed = bullet.getSpeed() / 20.0D;
        double gravity = bullet.getGravity();
        double friction = Math.max(0.0D, bullet.getFriction());
        if (range < 1.0D || gravity <= 1.0E-4D || speed <= 0.0D) {
            if (outFlightTicks != null) {
                outFlightTicks[0] = speed > 0.0D ? Math.min(range / speed, 45.0D) : 0.0D;
            }
            return 0.0D;
        }
        double basePitch = Math.atan2(dy, range);
        double low = basePitch;
        double high = Math.min(Math.PI * 0.42D, Math.max(basePitch + 0.08D, Math.toRadians(45.0D)));
        double[] ticksBuf = new double[1];
        double highY = simulateArcHeightAtRange(speed, gravity, friction, range, high, ticksBuf);
        if (highY < dy) {
            if (outFlightTicks != null) {
                outFlightTicks[0] = Math.min(ticksBuf[0], 45.0D);
            }
            return Math.min(range * Math.tan(high) - dy, 34.0D);
        }
        double bestPitch = high;
        double bestTicks = ticksBuf[0];
        for (int i = 0; i < 12; i++) {
            double mid = 0.5D * (low + high);
            double h = simulateArcHeightAtRange(speed, gravity, friction, range, mid, ticksBuf);
            if (h >= dy) {
                bestPitch = mid;
                bestTicks = ticksBuf[0];
                high = mid;
            } else {
                low = mid;
            }
        }
        if (outFlightTicks != null) {
            outFlightTicks[0] = Math.min(bestTicks, 45.0D);
        }
        return Math.max(-5.0D, Math.min(range * Math.tan(bestPitch) - dy, 34.0D));
    }

    private static double simulateArcHeightAtRange(double speed, double gravity, double friction,
                                                   double range, double pitch, double[] outTicks) {
        double vx = speed * Math.cos(pitch);
        double vy = speed * Math.sin(pitch);
        double x = 0.0D;
        double y = 0.0D;
        double damping = Math.max(0.0D, 1.0D - friction);
        for (int tick = 1; tick <= 55; tick++) {
            double prevX = x;
            double prevY = y;
            x += vx;
            y += vy;
            if (x >= range) {
                double frac = (range - prevX) / Math.max(1.0E-6D, x - prevX);
                outTicks[0] = (tick - 1) + frac;
                return prevY + (y - prevY) * frac;
            }
            vy -= gravity;
            vx *= damping;
            vy *= damping;
            if (vx < 0.02D) {
                outTicks[0] = tick;
                return Double.NEGATIVE_INFINITY;
            }
        }
        outTicks[0] = 55.0D;
        return Double.NEGATIVE_INFINITY;
    }

    // Returns true if firing an explosive round along (pitchDeg, yawDeg) risks
    // detonating inside danger radius of shooter or any friendly/protected unit.
    public static boolean isExplosiveShotUnsafe(Mob shooter, @Nullable LivingEntity target,
                                                @Nullable CommonGunIndex index,
                                                float pitchDeg, float yawDeg) {
        BulletData bullet = index == null ? null : index.getBulletData();
        ExplosionData exp = bullet == null ? null : bullet.getExplosionData();
        if (exp == null || !exp.isExplode()) {
            return false;
        }
        double danger = Math.min(Math.max(4.5D, exp.getRadius() + 2.5D), 12.0D);
        double dangerSqr = danger * danger;

        if (target != null && hasFriendlyNearPoint(shooter, target, target.position(), danger, dangerSqr)) {
            return true;
        }

        Vec3 eye = shooter.getEyePosition();
        double speed = bullet.getSpeed() / 20.0D;
        if (speed <= 0.0D) {
            return false;
        }
        Vec3 dir = Vec3.directionFromRotation(pitchDeg, yawDeg);
        Vec3 vel = dir.scale(speed);
        double gravity = bullet.getGravity();
        double damping = Math.max(0.0D, 1.0D - Math.max(0.0D, bullet.getFriction()));

        Vec3 farEnd = target != null
                ? target.position()
                : eye.add(dir.scale(Math.min(speed * 35.0D, 96.0D)));
        AABB searchBox = new AABB(eye, farEnd).inflate(danger + 6.0D);
        List<LivingEntity> allies = shooter.level().getEntitiesOfClass(
                LivingEntity.class, searchBox,
                other -> other != shooter && other.isAlive() && isProtectedOrSameTeam(shooter, other));

        Vec3 simPos = eye;
        Vec3 impact = null;
        for (int tick = 1; tick <= 48; tick++) {
            Vec3 nextPos = simPos.add(vel);
            var blockHit = shooter.level().clip(new ClipContext(
                    simPos, nextPos, ClipContext.Block.COLLIDER, ClipContext.Fluid.NONE, shooter));
            if (blockHit.getType() != HitResult.Type.MISS) {
                impact = blockHit.getLocation();
            }
            for (LivingEntity ally : allies) {
                if (ally.getBoundingBox().inflate(0.45D).clip(simPos, nextPos).isPresent()) {
                    return true;
                }
            }
            if (impact != null) {
                break;
            }
            if (target != null && target.getBoundingBox().inflate(0.35D).clip(simPos, nextPos).isPresent()) {
                impact = target.position();
                break;
            }
            simPos = nextPos;
            vel = new Vec3(vel.x * damping, (vel.y - gravity) * damping, vel.z * damping);
            if (vel.lengthSqr() < 1.0E-4D) {
                break;
            }
        }
        if (impact == null) {
            return false;
        }
        if (shooter.position().distanceToSqr(impact) < dangerSqr) {
            return true;
        }
        for (LivingEntity ally : allies) {
            if (ally.position().distanceToSqr(impact) <= dangerSqr) {
                return true;
            }
        }
        return false;
    }

    public static boolean hasFriendlyNearPoint(Mob shooter, @Nullable LivingEntity excludedTarget,
                                                Vec3 point, double danger, double dangerSqr) {
        if (shooter.position().distanceToSqr(point) < dangerSqr) {
            return true;
        }
        AABB box = new AABB(point.x - danger, point.y - danger, point.z - danger,
                point.x + danger, point.y + danger, point.z + danger);
        List<LivingEntity> allies = shooter.level().getEntitiesOfClass(
                LivingEntity.class, box,
                other -> other != shooter && other != excludedTarget && other.isAlive()
                        && isProtectedOrSameTeam(shooter, other));
        for (LivingEntity ally : allies) {
            if (ally.position().distanceToSqr(point) <= dangerSqr) {
                return true;
            }
        }
        return false;
    }
}
