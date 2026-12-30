package com.poseidon.sem_classsystem.entity.ai;

import com.poseidon.sem_classsystem.SemClassSystem;
import com.poseidon.sem_classsystem.compat.sbw.SbwCompat;
import com.poseidon.sem_classsystem.entity.UnitDownedSupport;
import com.poseidon.sem_classsystem.entity.VdfUnitEntity;
import com.poseidon.sem_classsystem.faction.WeaponClass;
import com.poseidon.sem_classsystem.faction.WeaponClassSupport;
import net.minecraft.tags.DamageTypeTags;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.phys.AABB;
import net.minecraftforge.event.entity.living.LivingHurtEvent;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.fml.common.Mod;
import net.nekoyuni.SimpleEnemyMod.entity.unit.AbstractUnit;

import javax.annotation.Nullable;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

// Real combat suppression state for AI soldiers:
// - Heavy MG (Suppressor), vehicle MGs/autocannons, near-miss gunfire, and explosions
//   build suppression (0.0 .. 1.0) on hostile infantry.
// - Suppressed units suffer aim spread bloom (up to 1.85x) and dive to crouch/cover when pinned.
// - Allied SMG Breachers and Shotgun Sweepers detect suppressed targets and execute
//   aggressive wide flanking arcs (Fix-and-Flank squad tactics).
@Mod.EventBusSubscriber(modid = SemClassSystem.MODID, bus = Mod.EventBusSubscriber.Bus.FORGE)
public final class UnitSuppressionSupport {

    public static final float SUPPRESSED_THRESHOLD = 0.45F;
    public static final float PINNED_THRESHOLD = 0.75F;
    public static final float DECAY_PER_TICK = 0.0085F;
    private static final double MAX_SPREAD_PENALTY = 1.85D;

    private static final class Entry {
        float level;
        long lastTick;
        @Nullable UUID suppressorOwner;
        String suppressorSquad;

        Entry(float level, long lastTick, @Nullable UUID suppressorOwner, String suppressorSquad) {
            this.level = level;
            this.lastTick = lastTick;
            this.suppressorOwner = suppressorOwner;
            this.suppressorSquad = suppressorSquad;
        }
    }

    private static final Map<UUID, Entry> STATE = new ConcurrentHashMap<>();
    private static long lastPruneTick = Long.MIN_VALUE;

    private UnitSuppressionSupport() {}

    public static float decayLevel(float level, long elapsedTicks) {
        if (level <= 0.0F) return 0.0F;
        if (elapsedTicks <= 0L) return Math.min(1.0F, level);
        return Math.max(0.0F, Math.min(1.0F, level) - elapsedTicks * DECAY_PER_TICK);
    }

    public static float addLevel(float currentDecayed, float delta) {
        if (delta <= 0.0F) return Math.max(0.0F, Math.min(1.0F, currentDecayed));
        return Math.min(1.0F, Math.max(0.0F, currentDecayed) + delta);
    }

    public static double spreadMultiplierForLevel(float level) {
        if (level <= 0.15F) return 1.0D;
        float clamped = Math.min(1.0F, level);
        double frac = (clamped - 0.15D) / 0.85D;
        return 1.0D + frac * (MAX_SPREAD_PENALTY - 1.0D);
    }

    public static float falloffAmount(double distSq, double radius, float peak) {
        if (radius <= 0.0D || peak <= 0.0F) return 0.0F;
        double rSq = radius * radius;
        if (distSq >= rSq) return 0.0F;
        return (float) ((1.0D - distSq / rSq) * peak);
    }

    public static void addSuppression(@Nullable LivingEntity victim, float amount, @Nullable Entity source) {
        if (victim == null || amount <= 0.0F || victim.level().isClientSide() || !victim.isAlive()) {
            return;
        }
        if (!(victim instanceof AbstractUnit) && !(victim instanceof VdfUnitEntity)) {
            return;
        }
        if (UnitDownedSupport.isDowned(victim) || victim.isPassenger()) {
            return;
        }
        if (source instanceof LivingEntity attacker && WeaponClassSupport.isProtectedOrSameTeam(attacker, victim)) {
            return;
        }
        long now = victim.level().getGameTime();
        UUID srcOwner = null;
        String srcSquad = "";
        if (source instanceof net.nekoyuni.SimpleEnemyMod.entity.unit.PmcUnitEntity pmc) {
            srcOwner = pmc.getOwnerUUID();
            srcSquad = com.poseidon.sem_classsystem.entity.Squads.squad(pmc);
        }
        final UUID fOwner = srcOwner;
        final String fSquad = srcSquad;
        STATE.compute(victim.getUUID(), (id, prev) -> {
            float cur = prev == null ? 0.0F : decayLevel(prev.level, now - prev.lastTick);
            float next = addLevel(cur, amount);
            UUID keepOwner = fOwner != null ? fOwner : (prev != null ? prev.suppressorOwner : null);
            String keepSquad = !fSquad.isEmpty() ? fSquad : (prev != null ? prev.suppressorSquad : "");
            return new Entry(next, now, keepOwner, keepSquad);
        });
        if (now - lastPruneTick >= 200L) {
            lastPruneTick = now;
            STATE.entrySet().removeIf(e -> now - e.getValue().lastTick > 300L);
        }
    }

    public static float suppressionOf(@Nullable Entity entity) {
        if (entity == null || entity.level().isClientSide()) return 0.0F;
        Entry e = STATE.get(entity.getUUID());
        if (e == null) return 0.0F;
        long now = entity.level().getGameTime();
        float val = decayLevel(e.level, now - e.lastTick);
        if (val <= 0.001F) {
            STATE.remove(entity.getUUID(), e);
            return 0.0F;
        }
        return val;
    }

    public static boolean isSuppressed(@Nullable Entity entity) {
        return suppressionOf(entity) >= SUPPRESSED_THRESHOLD;
    }

    public static boolean isSuppressedBySameSquad(@Nullable Entity target, @Nullable Entity flanker) {
        if (target == null || !(flanker instanceof net.nekoyuni.SimpleEnemyMod.entity.unit.PmcUnitEntity pmc)) {
            return false;
        }
        String sq = com.poseidon.sem_classsystem.entity.Squads.squad(pmc);
        UUID owner = pmc.getOwnerUUID();
        if (sq.isEmpty() || owner == null || !isSuppressed(target)) return false;
        Entry e = STATE.get(target.getUUID());
        return e != null && owner.equals(e.suppressorOwner) && sq.equals(e.suppressorSquad);
    }

    public static boolean isPinned(@Nullable Entity entity) {
        return suppressionOf(entity) >= PINNED_THRESHOLD;
    }

    public static double spreadMultiplier(@Nullable Entity entity) {
        return spreadMultiplierForLevel(suppressionOf(entity));
    }

    public static void clearAll() {
        STATE.clear();
        lastPruneTick = Long.MIN_VALUE;
    }

    @SubscribeEvent
    public static void onUnitHurt(LivingHurtEvent event) {
        LivingEntity victim = event.getEntity();
        if (victim.level().isClientSide() || event.getAmount() <= 0.0F) {
            return;
        }
        if (!(victim instanceof AbstractUnit) && !(victim instanceof VdfUnitEntity)) {
            return;
        }
        Entity src = event.getSource().getEntity();
        boolean explosive = event.getSource().is(DamageTypeTags.IS_EXPLOSION);
        boolean projectile = event.getSource().is(DamageTypeTags.IS_PROJECTILE);
        boolean heavySource = explosive;
        if (src instanceof LivingEntity attacker) {
            if (WeaponClassSupport.isProtectedOrSameTeam(attacker, victim)) {
                return;
            }
            if (WeaponClassSupport.getEffective(attacker) == WeaponClass.HEAVY_MG
                    || SbwCompat.isVehicle(attacker.getVehicle())) {
                heavySource = true;
            }
        } else if (SbwCompat.isVehicle(src)) {
            heavySource = true;
        }
        if (!heavySource && !projectile) {
            return;
        }

        float directAmount = heavySource ? 0.34F : 0.18F;
        addSuppression(victim, directAmount, src);

        // Heavy gunfire / vehicle cannons / explosions also rattle nearby squadmates in cover
        if (heavySource) {
            double radius = explosive ? 10.0D : 7.5D;
            AABB box = victim.getBoundingBox().inflate(radius);
            for (Mob near : victim.level().getEntitiesOfClass(Mob.class, box,
                    m -> m != victim && m.isAlive() && !m.isPassenger()
                            && (m instanceof AbstractUnit || m instanceof VdfUnitEntity))) {
                float splash = falloffAmount(near.distanceToSqr(victim), radius, 0.22F);
                if (splash > 0.02F) {
                    addSuppression(near, splash, src);
                }
            }
        }
    }
}
