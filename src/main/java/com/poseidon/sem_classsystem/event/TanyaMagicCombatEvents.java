package com.poseidon.sem_classsystem.event;

import com.poseidon.sem_classsystem.SemClassSystem;
import com.poseidon.sem_classsystem.config.ClassSystemConfig;
import com.poseidon.sem_classsystem.entity.VdfUnitEntity;
import com.poseidon.sem_classsystem.faction.UnitClass;
import com.poseidon.sem_classsystem.network.PacketTanyaArtilleryBlast;
import com.poseidon.sem_classsystem.network.PacketTanyaSpellFlash;
import com.poseidon.sem_classsystem.network.SemcsNetwork;
import com.poseidon.sem_classsystem.registry.SemcsRegistries;
import com.poseidon.sem_classsystem.world.PlayerChunkClaims;
import com.tacz.guns.api.event.common.EntityHurtByGunEvent;
import com.tacz.guns.api.event.server.AmmoHitBlockEvent;
import com.tacz.guns.entity.EntityKineticBullet;
import com.tacz.guns.util.ExplodeUtil;
import net.minecraft.core.BlockPos;
import net.minecraft.core.particles.ParticleTypes;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.sounds.SoundSource;
import net.minecraft.tags.DamageTypeTags;
import net.minecraft.util.RandomSource;
import net.minecraft.world.damagesource.DamageSource;
import net.minecraft.world.effect.MobEffectCategory;
import net.minecraft.world.effect.MobEffectInstance;
import net.minecraft.world.effect.MobEffects;
import net.minecraft.world.entity.AreaEffectCloud;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.HumanoidArm;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.OwnableEntity;
import net.minecraft.world.entity.animal.IronGolem;
import net.minecraft.world.entity.npc.AbstractVillager;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.entity.projectile.ThrownPotion;
import net.minecraft.world.level.ClipContext;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;
import net.minecraftforge.event.TickEvent;
import net.minecraftforge.event.entity.EntityJoinLevelEvent;
import net.minecraftforge.event.entity.living.LivingHurtEvent;
import net.minecraftforge.event.entity.living.MobEffectEvent;
import net.minecraftforge.event.level.ExplosionEvent;
import net.minecraftforge.event.level.LevelEvent;
import net.minecraftforge.eventbus.api.Event;
import net.minecraftforge.eventbus.api.EventPriority;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.fml.common.Mod;
import net.minecraftforge.network.PacketDistributor;
import net.nekoyuni.SimpleEnemyMod.entity.unit.AbstractUnit;
import net.nekoyuni.SimpleEnemyMod.entity.unit.PmcUnitEntity;

import javax.annotation.Nullable;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;

// Server combat mechanics for the Imperial Aerial Mage ("Tanya") set (Players & Units):
//   1. Active Mana Barrier: intercepts TaCZ bullets, incoming attacks, and ALL
//      harmful status effects, absorbing damage in exchange for Type-95 mana + impact FX.
//   2. Mana-Infused Bullets (Spell Sniping): imbues fired TaCZ rounds with
//      higher muzzle velocity, boosted impact damage, cyan optical tracer trails,
//      vivid muzzle/beam FX, and a non-griefing kinetic mana detonation on impact.
//   3. Explosion Formula ([H]): after a casting enchantment delay, empowers the
//      VERY NEXT 1 bullet fired into a devastating concentrated artillery mana blast.
@Mod.EventBusSubscriber(modid = SemClassSystem.MODID, bus = Mod.EventBusSubscriber.Bus.FORGE)
public final class TanyaMagicCombatEvents {

    public static final String NBT_MANA_BULLET = "semcs_mana_bullet";
    public static final String NBT_ARTILLERY_BULLET = "semcs_artillery_bullet";
    private static final String NBT_MANA_PRIMARY_BLAST = "semcs_mana_blast";
    private static final String NBT_ARTILLERY_DETONATED = "semcs_artillery_done";
    private static final String NBT_BARRIER_HANDLED = "semcs_barrier_handled";
    private static final String NBT_SPELL_SHOT_TICK = "semcs_spell_tick";
    private static final String NBT_SPELL_SHOT_SUCCEEDED = "semcs_spell_ok";
    private static final String NBT_LAST_EFFECT_BLOCK_TICK = "semcs_barrier_fx_tick";

    private static final ThreadLocal<Boolean> SUPPRESS_VANILLA_EXPLOSION_ENTITIES =
            ThreadLocal.withInitial(() -> Boolean.FALSE);

    private static final class BlastAftershock {
        final ServerLevel level;
        final Vec3 center;
        final double radius;
        final long startTick;

        BlastAftershock(ServerLevel level, Vec3 center, double radius, long startTick) {
            this.level = level;
            this.center = center;
            this.radius = radius;
            this.startTick = startTick;
        }
    }

    private static final List<BlastAftershock> ACTIVE_AFTERSHOCKS = new ArrayList<>();

    private TanyaMagicCombatEvents() {
    }

    @SubscribeEvent
    public static void onLevelUnload(LevelEvent.Unload event) {
        if (event.getLevel() instanceof ServerLevel server) {
            ACTIVE_AFTERSHOCKS.removeIf(a -> a.level == server);
        }
    }

    @SubscribeEvent
    public static void onServerLevelTick(TickEvent.LevelTickEvent event) {
        if (event.phase != TickEvent.Phase.END || !(event.level instanceof ServerLevel server)
                || ACTIVE_AFTERSHOCKS.isEmpty()) {
            return;
        }
        long now = server.getGameTime();
        Iterator<BlastAftershock> it = ACTIVE_AFTERSHOCKS.iterator();
        while (it.hasNext()) {
            BlastAftershock a = it.next();
            if (a.level != server) {
                continue;
            }
            long age = now - a.startTick;
            if (age < 0L || age > 42L) {
                it.remove();
                continue;
            }
            emitAftershockWave(server, a.center, a.radius, age);
            if (age >= 38L) {
                it.remove();
            }
        }
    }

    // ---- 1. Mana-Infused & Explosion Formula Bullet Spawn (Players & Units) --
    @SubscribeEvent
    public static void onBulletSpawn(EntityJoinLevelEvent event) {
        if (event.getLevel().isClientSide() || !(event.getEntity() instanceof EntityKineticBullet bullet)) {
            return;
        }
        if (!(bullet.getOwner() instanceof LivingEntity shooter)) {
            return;
        }
        if (!TanyaFlightEvents.hasFullTanyaSet(shooter)) {
            return;
        }

        CompoundTag spData = shooter.getPersistentData();
        long now = event.getLevel().getGameTime();
        long lastTick = spData.getLong(NBT_SPELL_SHOT_TICK);
        boolean firstPelletInTick = (lastTick != now);

        // Explosion Formula enchants 1 single bullet only (the very first pellet of the next shot).
        // For units, re-verify friendly-fire & line-of-fire safety at the exact moment of firing;
        // if an ally or close wall moved into the path during the cast, hold the charge for a clean shot.
        if (firstPelletInTick && TanyaFlightEvents.isArtilleryArmed(shooter)) {
            boolean unitSafe = !(shooter instanceof Mob mob)
                    || isSafeForUnitArtilleryShot(mob, bullet);
            if (unitSafe && TanyaFlightEvents.consumeArmedArtillery(shooter)) {
                spData.putLong(NBT_SPELL_SHOT_TICK, now);
                spData.putBoolean(NBT_SPELL_SHOT_SUCCEEDED, false);
                applyArtilleryEnchantment(bullet, shooter);
                return;
            }
        }

        if (!TanyaFlightEvents.isSpellBulletsActive(shooter)) {
            return;
        }

        // One trigger pull (including multi-pellet shotguns spawned in the same tick)
        // consumes mana once and arms only the primary pellet for AoE detonation.
        if (firstPelletInTick) {
            spData.putLong(NBT_SPELL_SHOT_TICK, now);
            int cost = ClassSystemConfig.tanyaSpellBulletManaCost();
            boolean paid = TanyaFlightEvents.consumeMana(shooter, cost, false);
            spData.putBoolean(NBT_SPELL_SHOT_SUCCEEDED, paid);
            if (!paid) {
                return;
            }
        } else if (!spData.getBoolean(NBT_SPELL_SHOT_SUCCEEDED)) {
            return;
        }

        CompoundTag bTag = bullet.getPersistentData();
        bTag.putBoolean(NBT_MANA_BULLET, true);
        if (firstPelletInTick) {
            bTag.putBoolean(NBT_MANA_PRIMARY_BLAST, true);
        }
        bTag.putIntArray(EntityKineticBullet.TRACER_COLOR_OVERRIDER_KEY, new int[]{95, 245, 255});
        bTag.putFloat(EntityKineticBullet.TRACER_SIZE_OVERRIDER_KEY, 1.4F);

        double velMult = ClassSystemConfig.tanyaSpellBulletVelocityMult();
        if (velMult > 1.001D) {
            bullet.setDeltaMovement(bullet.getDeltaMovement().scale(velMult));
        }

        if (event.getLevel() instanceof ServerLevel server) {
            emitSpellMuzzleAndBeam(server, shooter, bullet, firstPelletInTick, false);
        }
    }

    private static void applyArtilleryEnchantment(EntityKineticBullet bullet, LivingEntity shooter) {
        CompoundTag bTag = bullet.getPersistentData();
        bTag.putBoolean(NBT_ARTILLERY_BULLET, true);
        bTag.putBoolean(NBT_MANA_BULLET, true);
        bTag.putIntArray(EntityKineticBullet.TRACER_COLOR_OVERRIDER_KEY, new int[]{255, 224, 130});
        bTag.putFloat(EntityKineticBullet.TRACER_SIZE_OVERRIDER_KEY, 2.2F);

        double velMult = Math.max(1.65D, ClassSystemConfig.tanyaSpellBulletVelocityMult());
        bullet.setDeltaMovement(bullet.getDeltaMovement().scale(velMult));

        if (bullet.level() instanceof ServerLevel server) {
            emitSpellMuzzleAndBeam(server, shooter, bullet, true, true);
        }
    }

    private static void emitSpellMuzzleAndBeam(ServerLevel server, LivingEntity shooter,
                                               EntityKineticBullet bullet,
                                               boolean primaryPellet, boolean artillery) {
        if (!primaryPellet) {
            return;
        }
        Vec3 vel = bullet.getDeltaMovement();
        Vec3 dir = vel.lengthSqr() > 1.0E-5D ? vel.normalize() : shooter.getLookAngle().normalize();
        Vec3 eye = shooter.getEyePosition();

        // Raycast from eye along bullet velocity (true ballistic line), while anchoring the
        // fallback muzzle at the weapon hand & barrel tip rather than the shooter's head.
        double maxBeam = artillery ? 72.0D : 42.0D;
        Vec3 rayEnd = eye.add(dir.scale(maxBeam));
        var blockHit = server.clip(new ClipContext(
                eye, rayEnd, ClipContext.Block.COLLIDER, ClipContext.Fluid.NONE, shooter));
        Vec3 beamEnd = (blockHit.getType() != HitResult.Type.MISS)
                ? blockHit.getLocation()
                : rayEnd;

        Vec3 right = dir.cross(new Vec3(0.0D, 1.0D, 0.0D));
        if (right.lengthSqr() < 1.0E-4D) {
            double yawRad = Math.toRadians(shooter.getYHeadRot());
            right = new Vec3(-Math.cos(yawRad), 0.0D, -Math.sin(yawRad));
        } else {
            right = right.normalize();
        }
        Vec3 up = right.cross(dir).normalize();
        double handSign = (shooter.getMainArm() == HumanoidArm.LEFT) ? -1.0D : 1.0D;
        Vec3 muzzle = eye.add(dir.scale(1.05D))
                .add(right.scale(0.30D * handSign))
                .subtract(up.scale(0.24D));

        // Crisp 3D optical flash lance along the bullet trajectory (no muzzle blast ring or sparks).
        SemcsNetwork.CHANNEL.send(
                PacketDistributor.NEAR.with(() -> new PacketDistributor.TargetPoint(
                        muzzle.x, muzzle.y, muzzle.z, 192.0D, server.dimension())),
                new PacketTanyaSpellFlash(
                        shooter.getId(),
                        muzzle.x, muzzle.y, muzzle.z,
                        beamEnd.x, beamEnd.y, beamEnd.z,
                        artillery, false));

        if (artillery) {
            server.playSound(null, shooter.blockPosition(),
                    SemcsRegistries.TANYA_ARTILLERY_FIRE.get(), SoundSource.PLAYERS, 1.10F, 1.0F);
            server.playSound(null, shooter.blockPosition(),
                    SemcsRegistries.TANYA_SPELL_SHOOT.get(), SoundSource.PLAYERS, 0.32F, 0.78F);
        } else {
            float pitchJitter = 0.94F + shooter.getRandom().nextFloat() * 0.12F;
            server.playSound(null, shooter.blockPosition(),
                    SemcsRegistries.TANYA_SPELL_SHOOT.get(), SoundSource.PLAYERS, 0.34F, pitchJitter);
        }
    }

    // ---- 2. TaCZ Gun Hit: Artillery / Spell Damage & Barrier Interception ---
    @SubscribeEvent(priority = EventPriority.HIGHEST)
    public static void onEntityHurtByGunPre(EntityHurtByGunEvent.Pre event) {
        if (!event.getLogicalSide().isServer()) {
            return;
        }
        Entity bullet = event.getBullet();
        Entity victim = event.getHurtEntity();

        // A1. Explosion Formula enchanted shot: massive direct boost + wide artillery detonation
        if (bullet != null && bullet.getPersistentData().getBoolean(NBT_ARTILLERY_BULLET)) {
            double blastPower = Math.max(1.0D, ClassSystemConfig.tanyaArtilleryBlastPower());
            float dmgMult = (float) (ClassSystemConfig.tanyaArtilleryDamageMultiplier() * Math.sqrt(blastPower));
            if (dmgMult > 1.001F) {
                event.setBaseAmount(event.getBaseAmount() * dmgMult);
            }
            if (victim != null && victim.level() instanceof ServerLevel server
                    && !bullet.getPersistentData().getBoolean(NBT_ARTILLERY_DETONATED)) {
                bullet.getPersistentData().putBoolean(NBT_ARTILLERY_DETONATED, true);
                if (victim instanceof LivingEntity living) {
                    living.addEffect(new MobEffectInstance(MobEffects.GLOWING, 100, 0, false, false));
                }
                Vec3 impact = victim.position().add(0.0D, victim.getBbHeight() * 0.55D, 0.0D);
                spawnArtilleryExplosion(server, impact, event.getAttacker(), victim, bullet);
            }
        } else if (bullet != null && bullet.getPersistentData().getBoolean(NBT_MANA_BULLET)) {
            // A2. Standard Spell-Sniping bonus + kinetic mana burst
            float dmgMult = (float) ClassSystemConfig.tanyaSpellBulletDamageMult();
            if (dmgMult > 1.001F) {
                event.setBaseAmount(event.getBaseAmount() * dmgMult);
            }
            if (victim != null && victim.level() instanceof ServerLevel server) {
                if (victim instanceof LivingEntity living) {
                    living.addEffect(new MobEffectInstance(MobEffects.GLOWING, 60, 0, false, false));
                }
                if (bullet.getPersistentData().getBoolean(NBT_MANA_PRIMARY_BLAST)) {
                    Vec3 impact = victim.position().add(0.0D, victim.getBbHeight() * 0.55D, 0.0D);
                    float splashDmg = event.getBaseAmount() * 0.40F;
                    spawnManaDetonation(server, impact, event.getAttacker(), victim, splashDmg);
                }
            }
        }

        // B. Defender Active Mana Barrier intercepts incoming TaCZ round (drains mana proportional to damage)
        if (victim instanceof LivingEntity defender && TanyaFlightEvents.isBarrierActive(defender)) {
            float raw = event.getBaseAmount();
            float red = (float) ClassSystemConfig.tanyaBarrierDamageReduction();
            if (bullet != null) {
                bullet.getPersistentData().putBoolean(NBT_BARRIER_HANDLED, true);
            }
            Vec3 hitPos = (bullet != null) ? bullet.position() : defender.getEyePosition();
            float after = TanyaFlightEvents.absorbWithBarrier(defender, hitPos, raw, red);
            event.setBaseAmount(after);
        }
    }

    // ---- 3. Block Impact: Artillery / Mana Detonation -----------------------
    @SubscribeEvent
    public static void onAmmoHitBlock(AmmoHitBlockEvent event) {
        if (!(event.getLevel() instanceof ServerLevel server)) {
            return;
        }
        EntityKineticBullet bullet = event.getAmmo();
        if (bullet == null) {
            return;
        }
        CompoundTag bTag = bullet.getPersistentData();
        Vec3 hitPos = event.getHitResult().getLocation();
        LivingEntity shooter = (bullet.getOwner() instanceof LivingEntity le) ? le : null;

        if (bTag.getBoolean(NBT_ARTILLERY_BULLET)) {
            if (!bTag.getBoolean(NBT_ARTILLERY_DETONATED)) {
                bTag.putBoolean(NBT_ARTILLERY_DETONATED, true);
                var dir = event.getHitResult().getDirection();
                Vec3 expPos = hitPos.add(dir.getStepX() * 0.22D, dir.getStepY() * 0.22D, dir.getStepZ() * 0.22D);
                spawnArtilleryExplosion(server, expPos, shooter, null, bullet);
            }
            return;
        }

        if (!bTag.getBoolean(NBT_MANA_BULLET) || !bTag.getBoolean(NBT_MANA_PRIMARY_BLAST)) {
            return;
        }
        float splashDmg = Math.max(4.0F, bullet.getDamage(hitPos) * 0.50F);
        spawnManaDetonation(server, hitPos, shooter, null, splashDmg);
    }

    // ---- 4. Non-TaCZ Attacks: Active Mana Barrier Absorption -----------------
    @SubscribeEvent(priority = EventPriority.HIGHEST)
    public static void onLivingHurt(LivingHurtEvent event) {
        LivingEntity defender = event.getEntity();
        if (defender.level().isClientSide || !TanyaFlightEvents.isBarrierActive(defender)) {
            return;
        }
        DamageSource source = event.getSource();
        if (source.is(DamageTypeTags.BYPASSES_INVULNERABILITY)
                || source.is(DamageTypeTags.IS_FALL)
                || source.is(DamageTypeTags.IS_DROWNING)
                || source.is(DamageTypeTags.IS_FREEZING)) {
            return;
        }
        Entity direct = source.getDirectEntity();
        if (direct != null && direct.getPersistentData().getBoolean(NBT_BARRIER_HANDLED)) {
            return; // Already absorbed in EntityHurtByGunEvent.Pre
        }

        // Instant Harming potions / lingering potion clouds are negative potion effects: block completely
        if ((direct instanceof ThrownPotion || direct instanceof AreaEffectCloud)
                && source.is(DamageTypeTags.WITCH_RESISTANT_TO)) {
            event.setCanceled(true);
            Vec3 hitPos = defender.position().add(0.0D, defender.getBbHeight() * 0.55D, 0.0D);
            triggerRateLimitedEffectBlock(defender, hitPos);
            return;
        }

        float amount = event.getAmount();
        if (amount <= 0.1F) {
            return;
        }

        boolean rangedOrBlast = source.is(DamageTypeTags.IS_PROJECTILE)
                || source.is(DamageTypeTags.IS_EXPLOSION);
        float maxRed = (float) ClassSystemConfig.tanyaBarrierDamageReduction();
        float red = rangedOrBlast ? maxRed : Math.min(0.55F, maxRed * 0.75F);
        Vec3 hitPos = (direct != null) ? direct.position() : defender.position().add(0.0D, 1.1D, 0.0D);
        float after = TanyaFlightEvents.absorbWithBarrier(defender, hitPos, amount, red);
        event.setAmount(after);
    }

    // ---- 5. Negative Status Effect Immunity While Barrier Active -------------
    @SubscribeEvent(priority = EventPriority.HIGHEST)
    public static void onMobEffectApplicable(MobEffectEvent.Applicable event) {
        LivingEntity entity = event.getEntity();
        if (entity.level().isClientSide || !TanyaFlightEvents.isBarrierActive(entity)) {
            return;
        }
        MobEffectInstance inst = event.getEffectInstance();
        if (inst != null && inst.getEffect().getCategory() == MobEffectCategory.HARMFUL) {
            event.setResult(Event.Result.DENY);
            Vec3 pos = entity.position().add(0.0D, entity.getBbHeight() * 0.55D, 0.0D);
            triggerRateLimitedEffectBlock(entity, pos);
        }
    }

    private static void triggerRateLimitedEffectBlock(LivingEntity defender, Vec3 pos) {
        long now = defender.level().getGameTime();
        CompoundTag pdata = defender.getPersistentData();
        if (now - pdata.getLong(NBT_LAST_EFFECT_BLOCK_TICK) < 20L) {
            return;
        }
        pdata.putLong(NBT_LAST_EFFECT_BLOCK_TICK, now);
        TanyaFlightEvents.consumeMana(defender, 4, true);
        TanyaFlightEvents.sendBarrierHit(defender, pos, 6.0F);
        if (defender.level() instanceof ServerLevel server) {
            TanyaFlightEvents.sendParticlesLongDistance(server, SemcsRegistries.MANA_SPARK_PARTICLE.get(),
                    pos.x, pos.y, pos.z, 8, 0.35D, 0.35D, 0.35D, 0.06D);
            server.playSound(null, defender.blockPosition(),
                    SemcsRegistries.TANYA_BARRIER_HIT.get(), SoundSource.PLAYERS, 0.30F, 1.12F);
        }
    }

    @SubscribeEvent
    public static void onExplosionDetonate(ExplosionEvent.Detonate event) {
        if (Boolean.TRUE.equals(SUPPRESS_VANILLA_EXPLOSION_ENTITIES.get())) {
            event.getAffectedEntities().clear();
            if (!ClassSystemConfig.tanyaArtilleryBreakBlocks()) {
                event.getAffectedBlocks().clear();
            }
        }
    }

    public static double unitArtilleryBlastRadius() {
        double baseRadius = ClassSystemConfig.tanyaArtilleryBlastRadius();
        return Math.max(10.0D, Math.min(22.0D, baseRadius * 1.15D));
    }

    private static void spawnArtilleryExplosion(ServerLevel server, Vec3 center,
                                                @Nullable LivingEntity shooter,
                                                @Nullable Entity directTarget,
                                                @Nullable Entity bullet) {
        boolean unitShooter = shooter instanceof Mob;
        double baseRadius = ClassSystemConfig.tanyaArtilleryBlastRadius();
        double baseDamage = ClassSystemConfig.tanyaArtilleryBlastDamage();
        double blastPower = Math.max(1.0D, ClassSystemConfig.tanyaArtilleryBlastPower());
        double radius;
        float blastDamage;
        double effectivePower;
        if (unitShooter) {
            // Focused tactical artillery yield for units: lethal against enemy squads without
            // cratering half the map or catching distant friendlies.
            effectivePower = Math.min(blastPower, 2.5D);
            radius = unitArtilleryBlastRadius();
            blastDamage = (float) (baseDamage * Math.min(blastPower, 3.0D));
        } else {
            effectivePower = blastPower;
            double radiusScale = Math.sqrt(blastPower);
            radius = Math.min(112.0D, baseRadius * radiusScale * 1.35D);
            blastDamage = (float) (baseDamage * blastPower * 1.25D);
        }
        boolean destroyBlocks = ClassSystemConfig.tanyaArtilleryBreakBlocks();
        if (destroyBlocks && unitShooter && isClaimedZoneNear(server, center, radius + 8.0D)) {
            // Owned/field unit blasts never excavate player-claimed bases.
            destroyBlocks = false;
        }

        // 1. Colossal fast organic crater excavation for high-yield blasts (lag-free, scorched earth)
        if (destroyBlocks && effectivePower >= 4.0D) {
            carveColossalCrater(server, center, radius);
        }

        // 2. Layered TaCZ RPG ProjectileExplosions across core & outer rim for jagged edges + debris packets
        Entity exploder = (bullet != null) ? bullet : shooter;
        if (exploder != null) {
            float coreRpgRadius = unitShooter
                    ? (float) Math.min(10.0D, Math.max(6.0D, radius * 0.55D))
                    : (float) Math.min(26.0D,
                            Math.max(8.0D, effectivePower > 1.05D ? baseRadius * 1.55D : baseRadius * 1.10D));
            SUPPRESS_VANILLA_EXPLOSION_ENTITIES.set(Boolean.TRUE);
            try {
                ExplodeUtil.createExplosion(shooter, exploder, blastDamage, coreRpgRadius,
                        true, destroyBlocks, center);

                if (!unitShooter && effectivePower > 1.05D) {
                    int ringCount = effectivePower >= 6.0D ? 8 : Math.min(8, Math.max(4, (int) Math.round(effectivePower * 1.6D)));
                    double ringDist = effectivePower >= 6.0D ? radius * 0.54D : radius * 0.42D;
                    float subRadius = (float) Math.min(18.0D, Math.max(7.5D, baseRadius * 1.08D));
                    for (int i = 0; i < ringCount; i++) {
                        double ang = i * ((Math.PI * 2.0D) / ringCount);
                        Vec3 subCenter = new Vec3(
                                center.x + Math.cos(ang) * ringDist,
                                center.y - 1.2D + (i % 2) * 1.2D,
                                center.z + Math.sin(ang) * ringDist);
                        ExplodeUtil.createExplosion(shooter, exploder, blastDamage * 0.80F, subRadius,
                                true, destroyBlocks, subCenter);
                    }
                    if (effectivePower >= 3.0D && effectivePower < 5.0D && destroyBlocks) {
                        float deepRadius = (float) Math.min(18.0D, Math.max(8.0D, baseRadius * 1.10D));
                        ExplodeUtil.createExplosion(shooter, exploder, blastDamage * 0.90F, deepRadius,
                                true, true, center.subtract(0.0D, 3.5D, 0.0D));
                    }
                }
            } finally {
                SUPPRESS_VANILLA_EXPLOSION_ENTITIES.remove();
            }
        }

        // 3. Initial blinding detonation flash + fireball burst (plus multi-wave rising mushroom cloud)
        double spread = Math.max(2.4D, radius * 0.28D);
        TanyaFlightEvents.sendParticlesLongDistance(server, ParticleTypes.FLASH,
                center.x, center.y + 1.5D, center.z, 8, spread * 0.35D, spread * 0.25D, spread * 0.35D, 0.0D);
        TanyaFlightEvents.sendParticlesLongDistance(server, ParticleTypes.EXPLOSION_EMITTER,
                center.x, center.y + 1.2D, center.z, 6, 1.4D, 1.2D, 1.4D, 0.0D);

        double innerRing = Math.max(3.0D, radius * 0.30D);
        for (int i = 0; i < 6; i++) {
            double ang = i * (Math.PI / 3.0D);
            TanyaFlightEvents.sendParticlesLongDistance(server, ParticleTypes.EXPLOSION_EMITTER,
                    center.x + Math.cos(ang) * innerRing,
                    center.y + 1.2D + (i % 2) * 1.8D,
                    center.z + Math.sin(ang) * innerRing,
                    1, 0.6D, 0.6D, 0.6D, 0.0D);
        }
        TanyaFlightEvents.sendParticlesLongDistance(server, ParticleTypes.FLAME,
                center.x, center.y + 1.5D, center.z, 180, spread, spread * 0.65D, spread, 0.58D);
        TanyaFlightEvents.sendParticlesLongDistance(server, ParticleTypes.LAVA,
                center.x, center.y + 1.2D, center.z, 95, spread * 0.85D, spread * 0.55D, spread * 0.85D, 0.52D);
        TanyaFlightEvents.sendParticlesLongDistance(server, ParticleTypes.CAMPFIRE_SIGNAL_SMOKE,
                center.x, center.y + 2.0D, center.z, 70, spread, spread * 0.80D, spread, 0.14D);
        TanyaFlightEvents.sendParticlesLongDistance(server, SemcsRegistries.MANA_BLAST_PARTICLE.get(),
                center.x, center.y + 1.0D, center.z, 14, spread * 0.55D, 1.5D, spread * 0.55D, 0.0D);

        // Schedule dramatic multi-stage shockwave ring & rising mushroom cloud waves
        ACTIVE_AFTERSHOCKS.add(new BlastAftershock(server, center, radius, server.getGameTime()));

        // 4. Balanced long-range cinema explosion audio (audible from afar without ear fatigue)
        server.playSound(null, center.x, center.y, center.z,
                SemcsRegistries.TANYA_ARTILLERY_EXPLOSION.get(), SoundSource.PLAYERS, 3.0F, 0.92F);
        server.playSound(null, center.x, center.y, center.z,
                SoundEvents.LIGHTNING_BOLT_THUNDER, SoundSource.PLAYERS, 1.6F, 0.48F);
        server.playSound(null, center.x, center.y, center.z,
                SoundEvents.GENERIC_EXPLODE, SoundSource.PLAYERS, 1.3F, 0.52F);

        SemcsNetwork.CHANNEL.send(
                PacketDistributor.NEAR.with(() -> new PacketDistributor.TargetPoint(
                        center.x, center.y, center.z, 640.0D, server.dimension())),
                new PacketTanyaArtilleryBlast(center.x, center.y, center.z, (float) radius));

        if (radius <= 0.1D || blastDamage <= 0.1F) {
            return;
        }
        AABB box = new AABB(center, center).inflate(radius);
        DamageSource magicSrc = (shooter != null)
                ? server.damageSources().indirectMagic(shooter, shooter)
                : server.damageSources().magic();

        List<LivingEntity> nearby = server.getEntitiesOfClass(LivingEntity.class, box,
                e -> e.isAlive()
                        && e != shooter
                        && !isFriendlyToShooter(shooter, e));
        double rSq = radius * radius;
        double knockScale = 2.65D + 0.25D * Math.min(6.0D, blastPower - 1.0D);
        for (LivingEntity target : nearby) {
            Vec3 tCenter = target.position().add(0.0D, target.getBbHeight() * 0.5D, 0.0D);
            double dSq = tCenter.distanceToSqr(center);
            if (dSq <= rSq) {
                double dist = Math.sqrt(dSq);
                float falloff = Math.max(0.32F, 1.0F - (float) (dist / (radius * 1.15D)));
                float dmg = (target == directTarget) ? blastDamage : blastDamage * falloff;
                target.invulnerableTime = 0;
                target.hurt(magicSrc, dmg);
                target.addEffect(new MobEffectInstance(MobEffects.GLOWING, 160, 0, false, false));

                Vec3 pushDir = tCenter.subtract(center);
                if (pushDir.lengthSqr() > 1.0E-4D) {
                    pushDir = pushDir.normalize();
                } else {
                    pushDir = new Vec3(0.0D, 1.0D, 0.0D);
                }
                double knock = knockScale * falloff;
                target.push(pushDir.x * knock, Math.max(0.75D, pushDir.y * knock + 0.55D), pushDir.z * knock);
                target.hurtMarked = true;
            }
        }
    }

    /**
     * Carves an organic, scorched artillery devastation crater rapidly without dropping
     * thousands of block item entities, while respecting unbreakable/obsidian blocks.
     */
    private static void carveColossalCrater(ServerLevel server, Vec3 center, double blastRadius) {
        double horizR = Math.min(42.0D, blastRadius * 0.66D);
        double depthR = Math.min(22.0D, horizR * 0.62D);
        double upR = Math.min(28.0D, horizR * 0.80D);

        int cx = (int) Math.floor(center.x);
        int cy = (int) Math.floor(center.y);
        int cz = (int) Math.floor(center.z);
        int rx = (int) Math.ceil(horizR + 2.0D);
        int minY = Math.max(server.getMinBuildHeight() + 1, cy - (int) Math.ceil(depthR + 2.0D));
        int maxY = Math.min(server.getMaxBuildHeight() - 1, cy + (int) Math.ceil(upR + 2.0D));

        RandomSource rand = server.getRandom();
        BlockPos.MutableBlockPos mpos = new BlockPos.MutableBlockPos();
        BlockState air = Blocks.AIR.defaultBlockState();
        BlockState fire = Blocks.FIRE.defaultBlockState();
        BlockState scorchA = Blocks.BLACKSTONE.defaultBlockState();
        BlockState scorchB = Blocks.BASALT.defaultBlockState();
        BlockState magma = Blocks.MAGMA_BLOCK.defaultBlockState();

        for (int dx = -rx; dx <= rx; dx++) {
            double nx = dx / horizR;
            double nx2 = nx * nx;
            if (nx2 > 1.25D) {
                continue;
            }
            for (int dz = -rx; dz <= rx; dz++) {
                double nz = dz / horizR;
                double h2 = nx2 + nz * nz;
                if (h2 > 1.25D) {
                    continue;
                }
                double ang = Math.atan2(dz, dx);
                double rough = 1.0D + 0.085D * Math.sin(ang * 3.0D + 0.4D)
                        + 0.055D * Math.cos(ang * 5.0D - 0.7D)
                        + 0.040D * Math.sin(ang * 8.0D);
                double rimLimit = rough * rough;
                if (h2 > rimLimit) {
                    continue;
                }
                for (int y = maxY; y >= minY; y--) {
                    double dy = y - center.y;
                    double ny = (dy < 0.0D) ? (dy / depthR) : (dy / upR);
                    double e2 = h2 + ny * ny;
                    if (e2 > rimLimit) {
                        continue;
                    }
                    mpos.set(cx + dx, y, cz + dz);
                    BlockState state = server.getBlockState(mpos);
                    if (state.isAir()) {
                        continue;
                    }
                    float speed = state.getDestroySpeed(server, mpos);
                    if (speed < 0.0F || state.getBlock().getExplosionResistance() >= 1200.0F) {
                        continue;
                    }
                    // Inner bowl: annihilate cleanly; outer shell floor: scorch & ignite patches
                    if (e2 <= rimLimit * 0.88D) {
                        server.setBlock(mpos, air, 2);
                    } else if (dy <= 1.5D && state.isSolidRender(server, mpos)) {
                        float roll = rand.nextFloat();
                        if (roll < 0.08F) {
                            server.setBlock(mpos, magma, 2);
                        } else if (roll < 0.24F) {
                            server.setBlock(mpos, (roll < 0.16F) ? scorchA : scorchB, 2);
                        }
                        if (rand.nextFloat() < 0.14F) {
                            BlockPos above = mpos.above();
                            if (server.getBlockState(above).isAir()) {
                                server.setBlock(above, fire, 2);
                            }
                        }
                    } else {
                        server.setBlock(mpos, air, 2);
                    }
                }
            }
        }
    }

    private static void emitAftershockWave(ServerLevel server, Vec3 center, double radius, long age) {
        if (age == 5L) {
            // Expanding ground shockwave ring + lower mushroom stem roar
            double ringR = radius * 0.62D;
            for (int i = 0; i < 10; i++) {
                double ang = i * ((Math.PI * 2.0D) / 10.0D);
                double px = center.x + Math.cos(ang) * ringR;
                double pz = center.z + Math.sin(ang) * ringR;
                TanyaFlightEvents.sendParticlesLongDistance(server, ParticleTypes.EXPLOSION_EMITTER,
                        px, center.y + 1.4D, pz, 1, 0.7D, 0.5D, 0.7D, 0.0D);
                TanyaFlightEvents.sendParticlesLongDistance(server, ParticleTypes.CAMPFIRE_SIGNAL_SMOKE,
                        px, center.y + 1.0D, pz, 4, 1.4D, 0.6D, 1.4D, 0.08D);
            }
            TanyaFlightEvents.sendParticlesLongDistance(server, ParticleTypes.EXPLOSION_EMITTER,
                    center.x, center.y + radius * 0.28D, center.z, 3, 2.2D, 1.8D, 2.2D, 0.0D);
            TanyaFlightEvents.sendParticlesLongDistance(server, ParticleTypes.FLAME,
                    center.x, center.y + radius * 0.24D, center.z, 90, 3.2D, 3.8D, 3.2D, 0.35D);
        } else if (age == 12L) {
            // Rising fiery stem + outer Mach dust shockwave ring
            double ringR = radius * 0.92D;
            for (int i = 0; i < 12; i++) {
                double ang = i * ((Math.PI * 2.0D) / 12.0D);
                TanyaFlightEvents.sendParticlesLongDistance(server, ParticleTypes.CAMPFIRE_COSY_SMOKE,
                        center.x + Math.cos(ang) * ringR, center.y + 1.2D, center.z + Math.sin(ang) * ringR,
                        5, 1.8D, 0.8D, 1.8D, 0.06D);
            }
            double stemY = center.y + radius * 0.52D;
            TanyaFlightEvents.sendParticlesLongDistance(server, ParticleTypes.EXPLOSION_EMITTER,
                    center.x, stemY, center.z, 4, 3.5D, 2.5D, 3.5D, 0.0D);
            TanyaFlightEvents.sendParticlesLongDistance(server, ParticleTypes.FLAME,
                    center.x, stemY, center.z, 85, 4.5D, 3.0D, 4.5D, 0.28D);
            TanyaFlightEvents.sendParticlesLongDistance(server, ParticleTypes.CAMPFIRE_SIGNAL_SMOKE,
                    center.x, stemY, center.z, 45, 3.8D, 4.0D, 3.8D, 0.14D);
        } else if (age == 22L) {
            // Colossal blooming mushroom cloud cap + glowing mana fallout sparks
            double capY = center.y + radius * 0.78D;
            double capR = radius * 0.42D;
            for (int i = 0; i < 8; i++) {
                double ang = i * (Math.PI * 0.25D);
                TanyaFlightEvents.sendParticlesLongDistance(server, ParticleTypes.EXPLOSION_EMITTER,
                        center.x + Math.cos(ang) * capR, capY, center.z + Math.sin(ang) * capR,
                        1, 1.6D, 1.2D, 1.6D, 0.0D);
            }
            TanyaFlightEvents.sendParticlesLongDistance(server, ParticleTypes.CAMPFIRE_SIGNAL_SMOKE,
                    center.x, capY + 2.0D, center.z, 75, capR * 0.85D, 3.5D, capR * 0.85D, 0.07D);
            TanyaFlightEvents.sendParticlesLongDistance(server, ParticleTypes.FLAME,
                    center.x, capY, center.z, 65, capR * 0.8D, 2.5D, capR * 0.8D, 0.18D);
            TanyaFlightEvents.sendParticlesLongDistance(server, ParticleTypes.END_ROD,
                    center.x, center.y + radius * 0.35D, center.z, 45, radius * 0.48D, radius * 0.30D, radius * 0.48D, 0.08D);
        } else if (age == 36L) {
            // Lingering smoke plume & ember rain across crater
            double capY = center.y + radius * 0.92D;
            TanyaFlightEvents.sendParticlesLongDistance(server, ParticleTypes.CAMPFIRE_SIGNAL_SMOKE,
                    center.x, capY, center.z, 55, radius * 0.45D, 3.5D, radius * 0.45D, 0.04D);
            TanyaFlightEvents.sendParticlesLongDistance(server, ParticleTypes.LAVA,
                    center.x, center.y + 4.0D, center.z, 40, radius * 0.45D, 3.0D, radius * 0.45D, 0.12D);
        }
    }

    private static void spawnManaDetonation(ServerLevel server, Vec3 center,
                                            @Nullable LivingEntity shooter,
                                            @Nullable Entity directTarget,
                                            float splashDamage) {
        double radius = ClassSystemConfig.tanyaSpellBulletBlastRadius();
        // Crisp optical flash on impact (no dust/spark particle clouds)
        TanyaFlightEvents.sendParticlesLongDistance(server, ParticleTypes.FLASH,
                center.x, center.y, center.z, 1, 0.0D, 0.0D, 0.0D, 0.0D);
        SemcsNetwork.CHANNEL.send(
                PacketDistributor.NEAR.with(() -> new PacketDistributor.TargetPoint(
                        center.x, center.y, center.z, 192.0D, server.dimension())),
                new PacketTanyaSpellFlash(
                        shooter != null ? shooter.getId() : -1,
                        center.x, center.y, center.z,
                        center.x, center.y, center.z,
                        false, true));

        server.playSound(null, center.x, center.y, center.z,
                SemcsRegistries.TANYA_SPELL_BLAST.get(), SoundSource.PLAYERS, 0.45F,
                0.96F + server.getRandom().nextFloat() * 0.10F);

        if (radius <= 0.05D || splashDamage <= 0.1F) {
            return;
        }
        AABB box = new AABB(center, center).inflate(radius);
        DamageSource magicSrc = (shooter != null)
                ? server.damageSources().indirectMagic(shooter, shooter)
                : server.damageSources().magic();

        List<LivingEntity> nearby = server.getEntitiesOfClass(LivingEntity.class, box,
                e -> e.isAlive()
                        && e != shooter
                        && e != directTarget
                        && !isFriendlyToShooter(shooter, e));
        double rSq = radius * radius;
        for (LivingEntity target : nearby) {
            double dSq = target.position().add(0.0D, target.getBbHeight() * 0.5D, 0.0D).distanceToSqr(center);
            if (dSq <= rSq) {
                float falloff = 1.0F - (float) (Math.sqrt(dSq) / (radius * 1.25D));
                float dmg = Math.max(0.5F, splashDamage * falloff);
                target.hurt(magicSrc, dmg);
                target.addEffect(new MobEffectInstance(MobEffects.GLOWING, 40, 0, false, false));
            }
        }
    }

    public static boolean isSafeForUnitArtilleryTarget(Mob shooter, LivingEntity target) {
        if (!target.isAlive() || isFriendlyToShooter(shooter, target)) {
            return false;
        }
        Vec3 eye = shooter.getEyePosition();
        Vec3 targetPos = target.position().add(0.0D, target.getBbHeight() * 0.5D, 0.0D);
        double blastRadius = unitArtilleryBlastRadius();
        double minSelfDist = Math.max(18.0D, blastRadius + 4.0D);
        double distToTarget = eye.distanceTo(targetPos);
        if (distToTarget < minSelfDist) {
            return false;
        }

        // Verify the line of fire won't clip a close obstacle and detonate near the shooter or allies
        var clip = shooter.level().clip(new ClipContext(
                eye, targetPos, ClipContext.Block.COLLIDER, ClipContext.Fluid.NONE, shooter));
        if (clip.getType() != HitResult.Type.MISS) {
            Vec3 hitLoc = clip.getLocation();
            if (hitLoc.distanceTo(targetPos) > 4.5D) {
                return false;
            }
            targetPos = hitLoc;
            if (eye.distanceTo(targetPos) < minSelfDist) {
                return false;
            }
        }

        return isImpactAndLineClearOfFriendlies(shooter, eye, targetPos, blastRadius + 4.0D);
    }

    private static boolean isSafeForUnitArtilleryShot(Mob shooter, EntityKineticBullet bullet) {
        Vec3 eye = shooter.getEyePosition();
        Vec3 vel = bullet.getDeltaMovement();
        Vec3 dir = vel.lengthSqr() > 1.0E-5D ? vel.normalize() : shooter.getLookAngle().normalize();

        double blastRadius = unitArtilleryBlastRadius();
        double minSelfDist = Math.max(16.0D, blastRadius + 2.0D);
        LivingEntity target = shooter.getTarget();
        double maxCheck = (target != null && target.isAlive())
                ? Math.min(112.0D, eye.distanceTo(target.position()) + 12.0D)
                : 72.0D;

        Vec3 rayEnd = eye.add(dir.scale(maxCheck));
        var clip = shooter.level().clip(new ClipContext(
                eye, rayEnd, ClipContext.Block.COLLIDER, ClipContext.Fluid.NONE, shooter));
        Vec3 impact = (clip.getType() != HitResult.Type.MISS) ? clip.getLocation() : rayEnd;

        // If target is roughly along the firing ray and closer than the block hit, use target impact
        if (target != null && target.isAlive()) {
            Vec3 tCenter = target.position().add(0.0D, target.getBbHeight() * 0.5D, 0.0D);
            Vec3 toT = tCenter.subtract(eye);
            double proj = toT.dot(dir);
            if (proj > 0.0D && proj < eye.distanceTo(impact)) {
                Vec3 closest = eye.add(dir.scale(proj));
                if (closest.distanceToSqr(tCenter) <= 9.0D) {
                    impact = tCenter;
                }
            }
        }

        if (eye.distanceTo(impact) < minSelfDist) {
            return false;
        }
        return isImpactAndLineClearOfFriendlies(shooter, eye, impact, blastRadius + 4.0D);
    }

    private static boolean isImpactAndLineClearOfFriendlies(Mob shooter, Vec3 start, Vec3 impact, double safetyRadius) {
        Level level = shooter.level();
        // 1. Check entire blast safety sphere around impact for any friendly entity
        AABB blastBox = new AABB(impact, impact).inflate(safetyRadius);
        double safeSq = safetyRadius * safetyRadius;
        for (LivingEntity nearby : level.getEntitiesOfClass(LivingEntity.class, blastBox,
                e -> e.isAlive() && e != shooter && isFriendlyToShooter(shooter, e))) {
            Vec3 pos = nearby.position().add(0.0D, nearby.getBbHeight() * 0.5D, 0.0D);
            if (pos.distanceToSqr(impact) <= safeSq) {
                return false;
            }
        }

        // 2. Check firing corridor cylinder so the enchanted bullet won't strike a teammate walking across the muzzle
        Vec3 seg = impact.subtract(start);
        double segLenSq = seg.lengthSqr();
        if (segLenSq > 1.0E-4D) {
            AABB lineBox = new AABB(start, impact).inflate(3.5D);
            for (LivingEntity along : level.getEntitiesOfClass(LivingEntity.class, lineBox,
                    e -> e.isAlive() && e != shooter && isFriendlyToShooter(shooter, e))) {
                Vec3 pos = along.position().add(0.0D, along.getBbHeight() * 0.5D, 0.0D);
                double t = Math.max(0.0D, Math.min(1.0D, pos.subtract(start).dot(seg) / segLenSq));
                Vec3 closest = start.add(seg.scale(t));
                if (closest.distanceToSqr(pos) <= 3.5D * 3.5D) {
                    return false;
                }
            }
        }
        return true;
    }

    private static boolean isClaimedZoneNear(ServerLevel server, Vec3 center, double pad) {
        int minCx = ((int) Math.floor(center.x - pad)) >> 4;
        int maxCx = ((int) Math.floor(center.x + pad)) >> 4;
        int minCz = ((int) Math.floor(center.z - pad)) >> 4;
        int maxCz = ((int) Math.floor(center.z + pad)) >> 4;
        for (int cx = minCx; cx <= maxCx; cx++) {
            for (int cz = minCz; cz <= maxCz; cz++) {
                if (PlayerChunkClaims.isClaimedAt(server, cx, cz)) {
                    return true;
                }
            }
        }
        return false;
    }

    public static boolean isFriendlyToShooter(@Nullable LivingEntity shooter, LivingEntity target) {
        if (shooter == null) {
            return false;
        }
        if (shooter == target) {
            return true;
        }
        if (shooter.isAlliedTo(target) || target.isAlliedTo(shooter)) {
            return true;
        }
        if (shooter instanceof Player) {
            if (target instanceof PmcUnitEntity pmc && shooter.getUUID().equals(pmc.getOwnerUUID())) {
                return true;
            }
            if (target instanceof OwnableEntity pet && shooter.getUUID().equals(pet.getOwnerUUID())) {
                return true;
            }
            return target instanceof VdfUnitEntity;
        }
        if (shooter instanceof PmcUnitEntity sPmc) {
            java.util.UUID owner = sPmc.getOwnerUUID();
            if (owner != null) {
                if (owner.equals(target.getUUID())) {
                    return true;
                }
                if (target instanceof PmcUnitEntity tPmc) {
                    return tPmc.getOwnerUUID() == null || owner.equals(tPmc.getOwnerUUID());
                }
                if (target instanceof OwnableEntity pet && owner.equals(pet.getOwnerUUID())) {
                    return true;
                }
                return target instanceof VdfUnitEntity
                        || target instanceof AbstractVillager
                        || target instanceof IronGolem;
            }
            return target instanceof PmcUnitEntity || target instanceof VdfUnitEntity;
        }
        if (shooter instanceof VdfUnitEntity) {
            return target instanceof VdfUnitEntity
                    || target instanceof AbstractVillager
                    || target instanceof IronGolem
                    || target instanceof PmcUnitEntity
                    || target instanceof Player;
        }
        if (shooter instanceof AbstractUnit sUnit && target instanceof AbstractUnit tUnit) {
            UnitClass sc = UnitClass.of(sUnit);
            return sc != null && sc == UnitClass.of(tUnit);
        }
        return false;
    }
}
