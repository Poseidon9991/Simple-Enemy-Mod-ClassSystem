package com.poseidon.sem_classsystem.event;

import com.poseidon.sem_classsystem.SemClassSystem;
import com.poseidon.sem_classsystem.config.ClassSystemConfig;
import com.poseidon.sem_classsystem.entity.VdfUnitEntity;
import com.poseidon.sem_classsystem.entity.ai.UnitChunkDutyGoal;
import com.poseidon.sem_classsystem.entity.ai.UnitRaidDefenseGoal;
import com.poseidon.sem_classsystem.faction.WeaponClass;
import com.poseidon.sem_classsystem.faction.WeaponClassSupport;
import com.poseidon.sem_classsystem.network.PacketSyncTanyaState;
import com.poseidon.sem_classsystem.network.PacketTanyaBarrierHit;
import com.poseidon.sem_classsystem.network.SemcsNetwork;
import com.poseidon.sem_classsystem.registry.SemcsRegistries;
import net.minecraft.ChatFormatting;
import net.minecraft.core.BlockPos;
import net.minecraft.core.particles.DustParticleOptions;
import net.minecraft.core.particles.ParticleOptions;
import net.minecraft.core.particles.ParticleTypes;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.sounds.SoundSource;
import net.minecraft.tags.BlockTags;
import net.minecraft.util.Mth;
import net.minecraft.world.effect.MobEffect;
import net.minecraft.world.effect.MobEffectCategory;
import net.minecraft.world.effect.MobEffectInstance;
import net.minecraft.world.effect.MobEffects;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.level.pathfinder.Path;
import net.minecraft.world.phys.Vec3;
import net.minecraftforge.event.TickEvent;
import net.minecraftforge.event.entity.living.LivingEvent;
import net.minecraftforge.event.entity.living.LivingFallEvent;
import net.minecraftforge.event.entity.player.PlayerEvent;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.fml.common.Mod;
import net.minecraftforge.network.PacketDistributor;
import net.nekoyuni.SimpleEnemyMod.entity.ai.orders.OrderType;
import net.nekoyuni.SimpleEnemyMod.entity.unit.AbstractUnit;
import net.nekoyuni.SimpleEnemyMod.entity.unit.PmcUnitEntity;
import org.joml.Vector3f;

import javax.annotation.Nullable;
import java.util.ArrayList;
import java.util.List;

// Full-set Type-95 Imperial Aerial Mage ("Tanya") mana & ability controller
// for both Players and Units (PMC, BHQ, VDF, RU, US, Terrorists):
//   - Timed creative-style flight ([tanya_armor] flightMinutes)
//   - Active Mana Barrier (3D hexagonal sphere shielding damage & negative effects)
//   - Mana-Infused Spell Sniping bullets (toggled via N, enabled by default)
@Mod.EventBusSubscriber(modid = SemClassSystem.MODID, bus = Mod.EventBusSubscriber.Bus.FORGE)
public final class TanyaFlightEvents {

    private static final String NBT_MANAGED_FLY = "semcs_tanya_mayfly";
    private static final String NBT_BOOST_ACTIVE = "semcs_tanya_boost";
    private static final String NBT_BOOST_MANAGED_SPEED = "semcs_tanya_boost_spd";
    private static final String NBT_UNIT_FLYING = "semcs_tanya_unit_flying";
    private static final float DEFAULT_FLY_SPEED = 0.05F;
    private static final String NBT_UNIT_MANAGED_FLY = "semcs_tanya_unit_nograv";
    private static final String NBT_FLIGHT_TICKS = "semcs_tanya_flight_ticks";
    private static final String NBT_WAS_FULL = "semcs_tanya_was_full";
    private static final String NBT_BARRIER_ACTIVE = "semcs_tanya_barrier";
    private static final String NBT_SPELL_BULLETS = "semcs_tanya_spell_bullets";
    private static final String NBT_SPELL_INIT = "semcs_tanya_spell_init";
    private static final String NBT_LAST_SYNC_FLY = "semcs_tanya_last_fly";
    private static final String NBT_LAST_SYNC_BARRIER = "semcs_tanya_last_bar";
    private static final String NBT_BARRIER_HOLD_UNTIL = "semcs_tanya_bar_hold";
    private static final String NBT_BARRIER_OFF_UNTIL = "semcs_tanya_bar_off";
    private static final String NBT_FLY_HOLD_UNTIL = "semcs_tanya_fly_hold";
    private static final String NBT_STUCK_TICKS = "semcs_tanya_stuck";
    private static final String NBT_LAST_POS_X = "semcs_tanya_lx";
    private static final String NBT_LAST_POS_Z = "semcs_tanya_lz";
    private static final String NBT_HAS_FLY_GOAL = "semcs_tanya_has_fgoal";
    private static final String NBT_FLY_GOAL_X = "semcs_tanya_fgx";
    private static final String NBT_FLY_GOAL_Y = "semcs_tanya_fgy";
    private static final String NBT_FLY_GOAL_Z = "semcs_tanya_fgz";
    private static final String NBT_ARTILLERY_CAST = "semcs_tanya_art_cast";
    private static final String NBT_ARTILLERY_CAST_MAX = "semcs_tanya_art_cast_max";
    private static final String NBT_ARTILLERY_ARMED = "semcs_tanya_art_armed";
    private static final String NBT_ARTILLERY_ARMED_UNTIL = "semcs_tanya_art_until";
    private static final String NBT_ARTILLERY_CD = "semcs_tanya_art_cd";
    private static final String NBT_ARTILLERY_NEXT_PULSE = "semcs_tanya_art_pulse";
    private static final String NBT_ARTILLERY_PRECLIMB = "semcs_tanya_art_climb";
    private static final String NBT_ARTILLERY_HOVER_Y = "semcs_tanya_art_hy";
    private static final String NBT_ARTILLERY_AUTH_CHARGES = "semcs_tanya_art_auth";
    private static final String NBT_EVADE_YAW = "semcs_tanya_evade_yaw";
    private static final String NBT_EVADE_UNTIL = "semcs_tanya_evade_until";
    private static final String NBT_FLY_STUCK_TICKS = "semcs_tanya_fly_stuck";

    public static final DustParticleOptions MANA_DUST =
            new DustParticleOptions(new Vector3f(0.08F, 0.96F, 0.92F), 0.85F);
    public static final DustParticleOptions GOLD_MANA_DUST =
            new DustParticleOptions(new Vector3f(1.0F, 0.82F, 0.24F), 0.95F);

    private TanyaFlightEvents() {
    }

    public static boolean isManaFree(LivingEntity entity) {
        if (entity instanceof Player player) {
            return player.isCreative() || player.isSpectator();
        }
        return entity instanceof Mob;
    }

    public static boolean hasFullTanyaSet(LivingEntity entity) {
        return entity.getItemBySlot(EquipmentSlot.HEAD).is(SemcsRegistries.TANYA_HELMET.get())
                && entity.getItemBySlot(EquipmentSlot.CHEST).is(SemcsRegistries.TANYA_VEST.get())
                && entity.getItemBySlot(EquipmentSlot.LEGS).is(SemcsRegistries.TANYA_PANTS.get())
                && entity.getItemBySlot(EquipmentSlot.FEET).is(SemcsRegistries.TANYA_BOOTS.get());
    }

    public static int maxManaTicks() {
        return Math.max(200, (int) Math.round(ClassSystemConfig.tanyaFlightMinutes() * 60.0D * 20.0D));
    }

    public static int getManaTicks(LivingEntity entity) {
        int maxTicks = maxManaTicks();
        if (isManaFree(entity)) {
            return maxTicks;
        }
        CompoundTag pdata = entity.getPersistentData();
        return pdata.contains(NBT_FLIGHT_TICKS)
                ? Math.min(maxTicks, Math.max(0, pdata.getInt(NBT_FLIGHT_TICKS)))
                : maxTicks;
    }

    public static boolean isBarrierActive(LivingEntity entity) {
        if (!hasFullTanyaSet(entity)) {
            return false;
        }
        if (isManaFree(entity)) {
            return entity.getPersistentData().getBoolean(NBT_BARRIER_ACTIVE);
        }
        return entity.getPersistentData().getBoolean(NBT_BARRIER_ACTIVE) && getManaTicks(entity) > 0;
    }

    public static boolean isSpellBulletsActive(LivingEntity entity) {
        // Units (BHQ/PMC/etc.) only use Flight, Barrier, and Explosion Formula (no enchant bullet skill).
        if (!(entity instanceof Player) || !hasFullTanyaSet(entity)) {
            return false;
        }
        CompoundTag pdata = entity.getPersistentData();
        if (!pdata.getBoolean(NBT_SPELL_INIT)) {
            pdata.putBoolean(NBT_SPELL_INIT, true);
            pdata.putBoolean(NBT_SPELL_BULLETS, true);
        }
        return pdata.getBoolean(NBT_SPELL_BULLETS);
    }

    public static boolean isFlying(LivingEntity entity) {
        if (!hasFullTanyaSet(entity)) {
            return false;
        }
        if (entity instanceof Player player) {
            return player.getAbilities().flying;
        }
        return entity.getPersistentData().getBoolean(NBT_UNIT_FLYING);
    }

    public static boolean isBoostActive(LivingEntity entity) {
        return hasFullTanyaSet(entity) && entity.getPersistentData().getBoolean(NBT_BOOST_ACTIVE);
    }

    public static boolean isArtilleryArmed(LivingEntity entity) {
        return hasFullTanyaSet(entity) && entity.getPersistentData().getBoolean(NBT_ARTILLERY_ARMED);
    }

    /**
     * Grants 1-time Explosion Formula (Blast) authorization charge(s) to a mage unit.
     * Units cannot cast Blast freely — each charge authorizes exactly 1 fired Blast shot.
     */
    public static void grantUnitArtilleryCharge(LivingEntity unit, int charges) {
        if (charges <= 0 || unit instanceof Player) {
            return;
        }
        CompoundTag pdata = unit.getPersistentData();
        int cur = Math.max(0, pdata.getInt(NBT_ARTILLERY_AUTH_CHARGES));
        pdata.putInt(NBT_ARTILLERY_AUTH_CHARGES, Math.min(3, cur + charges));
        pdata.putInt(NBT_ARTILLERY_CD, 0);
        syncState(unit, false);
    }

    public static boolean consumeMana(LivingEntity entity, int amount, boolean hitFlash) {
        if (amount <= 0) {
            if (hitFlash) {
                syncState(entity, true);
            }
            return true;
        }
        if (isManaFree(entity)) {
            if (hitFlash) {
                syncState(entity, true);
            }
            return true;
        }
        int current = getManaTicks(entity);
        if (current < amount) {
            return false;
        }
        int next = current - amount;
        entity.getPersistentData().putInt(NBT_FLIGHT_TICKS, next);
        if (next == 0 && entity.getPersistentData().getBoolean(NBT_BARRIER_ACTIVE)) {
            shatterBarrierOnDepletion(entity);
        } else {
            syncState(entity, hitFlash);
        }
        return true;
    }

    /**
     * Absorbs incoming attack damage through the Active Mana Barrier, draining mana
     * strictly proportional to incoming damage. If incoming damage exceeds remaining
     * barrier mana, absorbs only what remaining mana covers, shatters the barrier,
     * and lets overflow damage bleed through.
     */
    public static float absorbWithBarrier(LivingEntity defender, Vec3 impactPos,
                                          float incomingDamage, float maxReduction) {
        if (incomingDamage <= 0.0F || !isBarrierActive(defender)) {
            return incomingDamage;
        }
        float maxBlocked = incomingDamage * Mth.clamp(maxReduction, 0.0F, 0.98F);
        double manaPerDmg = Math.max(1.0D, ClassSystemConfig.tanyaBarrierManaPerDamage());
        int fullManaCost = Math.max(1, (int) Math.round(incomingDamage * manaPerDmg));

        CompoundTag pdata = defender.getPersistentData();
        boolean manaFree = isManaFree(defender);
        float actualBlocked = maxBlocked;
        boolean shattered = false;

        if (!manaFree) {
            int current = getManaTicks(defender);
            if (current <= 0) {
                shatterBarrierOnDepletion(defender);
                return incomingDamage;
            }
            if (current >= fullManaCost) {
                int next = current - fullManaCost;
                pdata.putInt(NBT_FLIGHT_TICKS, next);
                if (next == 0) {
                    shattered = true;
                }
            } else {
                float ratio = (float) current / (float) fullManaCost;
                actualBlocked = maxBlocked * ratio;
                pdata.putInt(NBT_FLIGHT_TICKS, 0);
                shattered = true;
            }
        }

        if (shattered) {
            shatterBarrierOnDepletion(defender);
        } else {
            if (defender.level() instanceof ServerLevel server) {
                int sparks = Mth.clamp(6 + Math.round(incomingDamage * 0.6F), 6, 26);
                sendParticlesLongDistance(server, SemcsRegistries.MANA_SPARK_PARTICLE.get(),
                        impactPos.x, impactPos.y, impactPos.z, sparks, 0.30D, 0.30D, 0.30D, 0.10D);
                sendParticlesLongDistance(server, MANA_DUST,
                        impactPos.x, impactPos.y, impactPos.z, 8, 0.35D, 0.35D, 0.35D, 0.04D);
                long nowTick = server.getGameTime();
                long lastHitSfx = defender.getPersistentData().getLong("semcs_tanya_bar_sfx_tick");
                if (nowTick - lastHitSfx >= 4L) {
                    defender.getPersistentData().putLong("semcs_tanya_bar_sfx_tick", nowTick);
                    float pitch = Mth.clamp(1.06F - incomingDamage * 0.008F, 0.78F, 1.10F);
                    server.playSound(null, defender.blockPosition(),
                            SemcsRegistries.TANYA_BARRIER_HIT.get(), SoundSource.PLAYERS, 0.38F, pitch);
                }
            }
            syncState(defender, true);
            sendBarrierHit(defender, impactPos, incomingDamage);
        }

        return Math.max(0.1F, incomingDamage - actualBlocked);
    }

    public static void sendBarrierHit(LivingEntity defender, Vec3 impactPos, float incomingDamage) {
        Vec3 center = defender.position().add(0.0D, defender.getBbHeight() * 0.52D, 0.0D);
        Vec3 dir = impactPos.subtract(center);
        if (dir.lengthSqr() < 1.0E-4D) {
            dir = defender.getLookAngle();
        }
        if (dir.lengthSqr() < 1.0E-4D) {
            dir = new Vec3(0.0D, 0.25D, 1.0D);
        }
        dir = dir.normalize();
        float intensity = Mth.clamp(0.70F + incomingDamage * 0.055F, 0.70F, 1.75F);
        PacketTanyaBarrierHit pkt = new PacketTanyaBarrierHit(
                defender.getId(), (float) dir.x, (float) dir.y, (float) dir.z, intensity);
        if (defender instanceof ServerPlayer sp) {
            SemcsNetwork.CHANNEL.send(PacketDistributor.TRACKING_ENTITY_AND_SELF.with(() -> sp), pkt);
        } else {
            SemcsNetwork.CHANNEL.send(PacketDistributor.TRACKING_ENTITY.with(() -> defender), pkt);
        }
    }

    public static void toggleBoost(ServerPlayer player) {
        if (!hasFullTanyaSet(player)) {
            player.displayClientMessage(Component.translatable("message.sem_classsystem.tanya_need_full_set")
                    .withStyle(ChatFormatting.RED), true);
            return;
        }
        CompoundTag pdata = player.getPersistentData();
        boolean next = !pdata.getBoolean(NBT_BOOST_ACTIVE);
        if (next && !player.isCreative() && !player.isSpectator() && getManaTicks(player) < 40) {
            player.displayClientMessage(Component.translatable("message.sem_classsystem.tanya_mana_low")
                    .withStyle(ChatFormatting.RED), true);
            return;
        }
        pdata.putBoolean(NBT_BOOST_ACTIVE, next);
        applyPlayerFlightSpeed(player, next && player.getAbilities().flying);
        if (next) {
            player.level().playSound(null, player.blockPosition(),
                    SemcsRegistries.TANYA_FLIGHT_BOOST.get(), SoundSource.PLAYERS, 0.38F, 1.0F);
        } else {
            player.level().playSound(null, player.blockPosition(),
                    SoundEvents.BEACON_DEACTIVATE, SoundSource.PLAYERS, 0.28F, 1.12F);
        }
        player.displayClientMessage(Component.translatable(next
                        ? "message.sem_classsystem.tanya_boost_on"
                        : "message.sem_classsystem.tanya_boost_off")
                .withStyle(next ? ChatFormatting.YELLOW : ChatFormatting.GRAY), true);
        syncState(player, false);
    }

    private static void applyPlayerFlightSpeed(ServerPlayer player, boolean boostFlying) {
        CompoundTag pdata = player.getPersistentData();
        if (boostFlying) {
            float target = ClassSystemConfig.tanyaBoostFlightSpeed();
            pdata.putBoolean(NBT_BOOST_MANAGED_SPEED, true);
            if (Math.abs(player.getAbilities().getFlyingSpeed() - target) > 0.001F) {
                player.getAbilities().setFlyingSpeed(target);
                player.onUpdateAbilities();
            }
        } else if (pdata.getBoolean(NBT_BOOST_MANAGED_SPEED)) {
            pdata.putBoolean(NBT_BOOST_MANAGED_SPEED, false);
            if (Math.abs(player.getAbilities().getFlyingSpeed() - DEFAULT_FLY_SPEED) > 0.001F) {
                player.getAbilities().setFlyingSpeed(DEFAULT_FLY_SPEED);
                player.onUpdateAbilities();
            }
        }
    }

    public static void sendParticlesLongDistance(ServerLevel server, ParticleOptions particle,
                                                 double x, double y, double z,
                                                 int count, double dx, double dy, double dz, double speed) {
        for (ServerPlayer viewer : server.players()) {
            if (viewer.distanceToSqr(x, y, z) <= 256.0D * 256.0D) {
                server.sendParticles(viewer, particle, true, x, y, z, count, dx, dy, dz, speed);
            }
        }
    }

    public static void toggleBarrier(ServerPlayer player) {
        if (!hasFullTanyaSet(player)) {
            player.displayClientMessage(Component.translatable("message.sem_classsystem.tanya_need_full_set")
                    .withStyle(ChatFormatting.RED), true);
            return;
        }
        CompoundTag pdata = player.getPersistentData();
        boolean next = !pdata.getBoolean(NBT_BARRIER_ACTIVE);
        if (next && !player.isCreative() && !player.isSpectator() && getManaTicks(player) < 40) {
            player.displayClientMessage(Component.translatable("message.sem_classsystem.tanya_mana_low")
                    .withStyle(ChatFormatting.RED), true);
            return;
        }
        pdata.putBoolean(NBT_BARRIER_ACTIVE, next);
        if (next) {
            purgeNegativeEffects(player);
        }
        player.level().playSound(null, player.blockPosition(),
                next ? SemcsRegistries.TANYA_BARRIER_DEPLOY.get() : SoundEvents.BEACON_DEACTIVATE,
                SoundSource.PLAYERS, next ? 0.38F : 0.28F, next ? 1.0F : 1.10F);
        player.displayClientMessage(Component.translatable(next
                        ? "message.sem_classsystem.tanya_barrier_on"
                        : "message.sem_classsystem.tanya_barrier_off")
                .withStyle(next ? ChatFormatting.AQUA : ChatFormatting.GRAY), true);
        syncState(player, false);
    }

    public static void toggleSpellBullets(ServerPlayer player) {
        if (!hasFullTanyaSet(player)) {
            player.displayClientMessage(Component.translatable("message.sem_classsystem.tanya_need_full_set")
                    .withStyle(ChatFormatting.RED), true);
            return;
        }
        boolean next = !isSpellBulletsActive(player);
        player.getPersistentData().putBoolean(NBT_SPELL_BULLETS, next);
        player.level().playSound(null, player.blockPosition(),
                next ? SemcsRegistries.TANYA_SPELL_SHOOT.get() : SoundEvents.BEACON_DEACTIVATE,
                SoundSource.PLAYERS, next ? 0.32F : 0.26F, next ? 1.15F : 0.88F);
        player.displayClientMessage(Component.translatable(next
                        ? "message.sem_classsystem.tanya_spell_on"
                        : "message.sem_classsystem.tanya_spell_off")
                .withStyle(next ? ChatFormatting.AQUA : ChatFormatting.GRAY), true);
        syncState(player, false);
    }

    public static void tryStartArtilleryCast(ServerPlayer player) {
        if (!hasFullTanyaSet(player)) {
            player.displayClientMessage(Component.translatable("message.sem_classsystem.tanya_need_full_set")
                    .withStyle(ChatFormatting.RED), true);
            return;
        }
        CompoundTag pdata = player.getPersistentData();
        if (pdata.getInt(NBT_ARTILLERY_CAST) > 0) {
            return;
        }
        if (pdata.getBoolean(NBT_ARTILLERY_ARMED)) {
            player.displayClientMessage(Component.translatable("message.sem_classsystem.tanya_artillery_already_armed")
                    .withStyle(ChatFormatting.AQUA), true);
            return;
        }
        int cd = pdata.getInt(NBT_ARTILLERY_CD);
        if (cd > 0) {
            int secs = Math.max(1, (cd + 19) / 20);
            player.displayClientMessage(Component.translatable("message.sem_classsystem.tanya_artillery_cooldown", secs)
                    .withStyle(ChatFormatting.GRAY), true);
            return;
        }
        int cost = ClassSystemConfig.tanyaArtilleryManaCost();
        if (!player.isCreative() && !player.isSpectator() && getManaTicks(player) < cost) {
            player.displayClientMessage(Component.translatable("message.sem_classsystem.tanya_mana_low")
                    .withStyle(ChatFormatting.RED), true);
            return;
        }
        int castTicks = Math.max(10, ClassSystemConfig.tanyaArtilleryCastTicks());
        pdata.putInt(NBT_ARTILLERY_CAST, castTicks);
        pdata.putInt(NBT_ARTILLERY_CAST_MAX, castTicks);
        pdata.putInt(NBT_ARTILLERY_NEXT_PULSE, Math.max(1, castTicks - 10));
        player.level().playSound(null, player.blockPosition(),
                SemcsRegistries.TANYA_ARTILLERY_CHARGE_START.get(), SoundSource.PLAYERS, 0.85F, 1.0F);
        player.displayClientMessage(Component.translatable("message.sem_classsystem.tanya_artillery_casting")
                .withStyle(ChatFormatting.AQUA), true);
        syncState(player, false);
    }

    public static boolean consumeArmedArtillery(LivingEntity shooter) {
        if (!hasFullTanyaSet(shooter)) {
            return false;
        }
        CompoundTag pdata = shooter.getPersistentData();
        if (!pdata.getBoolean(NBT_ARTILLERY_ARMED)) {
            return false;
        }
        pdata.putBoolean(NBT_ARTILLERY_ARMED, false);
        pdata.remove(NBT_ARTILLERY_ARMED_UNTIL);
        pdata.putInt(NBT_ARTILLERY_PRECLIMB, 0);
        pdata.remove(NBT_ARTILLERY_HOVER_Y);

        if (!(shooter instanceof Player)) {
            int auth = pdata.getInt(NBT_ARTILLERY_AUTH_CHARGES);
            if (auth > 0) {
                pdata.putInt(NBT_ARTILLERY_AUTH_CHARGES, auth - 1);
            }
        }

        int cd = ClassSystemConfig.tanyaArtilleryCooldownTicks();
        pdata.putInt(NBT_ARTILLERY_CD, shooter instanceof Player ? cd : cd * 2);

        boolean manaFree = isManaFree(shooter);
        if (!manaFree) {
            int cost = ClassSystemConfig.tanyaArtilleryManaCost();
            if (cost > 0) {
                int cur = getManaTicks(shooter);
                int next = Math.max(0, cur - cost);
                pdata.putInt(NBT_FLIGHT_TICKS, next);
                if (next == 0 && pdata.getBoolean(NBT_BARRIER_ACTIVE)) {
                    shatterBarrierOnDepletion(shooter);
                    return true;
                }
            }
        }
        syncState(shooter, false);
        return true;
    }

    private static boolean tickArtilleryState(LivingEntity entity, boolean fullSet) {
        CompoundTag pdata = entity.getPersistentData();
        boolean dirty = false;
        int cd = pdata.getInt(NBT_ARTILLERY_CD);
        if (cd > 0) {
            pdata.putInt(NBT_ARTILLERY_CD, cd - 1);
            if (cd - 1 == 0) {
                dirty = true;
            }
        }
        if (!fullSet) {
            if (clearArtilleryState(entity)) {
                dirty = true;
            }
            return dirty;
        }
        int cast = pdata.getInt(NBT_ARTILLERY_CAST);
        if (cast > 0) {
            int nextCast = cast - 1;
            pdata.putInt(NBT_ARTILLERY_CAST, nextCast);
            int max = Math.max(1, pdata.getInt(NBT_ARTILLERY_CAST_MAX));
            float progress = 1.0F - (float) nextCast / (float) max;

            // Dual-helix converging imperial-gold & arcane-cyan mana streams around the computation orb
            if (entity.level() instanceof ServerLevel server && (nextCast % 2 == 0)) {
                double baseAng = entity.tickCount * 0.42D;
                double rad = 1.75D * (1.0D - progress * 0.68D);
                double cy = entity.getY() + entity.getBbHeight() * 0.58D;
                Vec3 look = entity.getLookAngle().normalize();
                double fx = entity.getX() + look.x * (0.65D + progress * 0.55D);
                double fy = cy + look.y * (0.45D + progress * 0.40D);
                double fz = entity.getZ() + look.z * (0.65D + progress * 0.55D);
                for (int arm = 0; arm < 2; arm++) {
                    double ang = baseAng + arm * Math.PI;
                    double px = fx + Math.cos(ang) * rad;
                    double pz = fz + Math.sin(ang) * rad;
                    double py = fy + Math.sin(ang * 1.5D + progress * 4.0D) * (0.42D * (1.0D - progress * 0.5D));
                    ParticleOptions helixPart = (arm == 0) ? GOLD_MANA_DUST : SemcsRegistries.MANA_SPARK_PARTICLE.get();
                    sendParticlesLongDistance(server, helixPart,
                            px, py, pz, 1, 0.02D, 0.02D, 0.02D, 0.01D);
                }
                if (progress > 0.45F && nextCast % 4 == 0) {
                    sendParticlesLongDistance(server, ParticleTypes.END_ROD,
                            fx, fy, fz, 1, 0.14D, 0.14D, 0.14D, 0.03D);
                }
            }

            // Accelerating intense computation-core overload pulses as charge nears 100%
            int nextPulse = pdata.getInt(NBT_ARTILLERY_NEXT_PULSE);
            if (nextCast > 0 && nextCast <= nextPulse) {
                float pitch = 0.86F + 0.48F * progress;
                float vol = 0.34F + 0.24F * progress;
                entity.level().playSound(null, entity.blockPosition(),
                        SemcsRegistries.TANYA_ARTILLERY_CHARGE_PULSE.get(), SoundSource.PLAYERS, vol, pitch);
                int step = progress < 0.40F ? 14 : (progress < 0.72F ? 11 : (progress < 0.88F ? 8 : 6));
                pdata.putInt(NBT_ARTILLERY_NEXT_PULSE, Math.max(0, nextCast - step));
            }

            if (nextCast == 0) {
                pdata.remove(NBT_ARTILLERY_NEXT_PULSE);
                pdata.putBoolean(NBT_ARTILLERY_ARMED, true);
                pdata.putLong(NBT_ARTILLERY_ARMED_UNTIL, entity.level().getGameTime() + 400L);
                entity.level().playSound(null, entity.blockPosition(),
                        SemcsRegistries.TANYA_ARTILLERY_ARMED.get(), SoundSource.PLAYERS, 0.82F, 1.0F);
                if (entity.level() instanceof ServerLevel server) {
                    sendParticlesLongDistance(server, ParticleTypes.FLASH,
                            entity.getX(), entity.getY() + entity.getBbHeight() * 0.65D, entity.getZ(),
                            1, 0.0D, 0.0D, 0.0D, 0.0D);
                    sendParticlesLongDistance(server, ParticleTypes.END_ROD,
                            entity.getX(), entity.getY() + entity.getBbHeight() * 0.65D, entity.getZ(),
                            10, 0.35D, 0.35D, 0.35D, 0.12D);
                }
                if (entity instanceof ServerPlayer sp) {
                    sp.displayClientMessage(Component.translatable("message.sem_classsystem.tanya_artillery_armed")
                            .withStyle(ChatFormatting.AQUA), true);
                }
                dirty = true;
            }
        } else if (pdata.getBoolean(NBT_ARTILLERY_ARMED)) {
            long until = pdata.getLong(NBT_ARTILLERY_ARMED_UNTIL);
            if (until > 0L && entity.level().getGameTime() > until) {
                pdata.putBoolean(NBT_ARTILLERY_ARMED, false);
                pdata.remove(NBT_ARTILLERY_ARMED_UNTIL);
                if (entity instanceof ServerPlayer sp) {
                    sp.displayClientMessage(Component.translatable("message.sem_classsystem.tanya_artillery_expired")
                            .withStyle(ChatFormatting.GRAY), true);
                }
                dirty = true;
            }
        }
        return dirty;
    }

    private static boolean clearArtilleryState(LivingEntity entity) {
        CompoundTag pdata = entity.getPersistentData();
        boolean had = pdata.getInt(NBT_ARTILLERY_CAST) > 0
                || pdata.getBoolean(NBT_ARTILLERY_ARMED)
                || pdata.getInt(NBT_ARTILLERY_PRECLIMB) > 0;
        if (had) {
            pdata.putInt(NBT_ARTILLERY_CAST, 0);
            pdata.putInt(NBT_ARTILLERY_PRECLIMB, 0);
            pdata.putBoolean(NBT_ARTILLERY_ARMED, false);
            pdata.remove(NBT_ARTILLERY_ARMED_UNTIL);
            pdata.remove(NBT_ARTILLERY_NEXT_PULSE);
            pdata.remove(NBT_ARTILLERY_HOVER_Y);
        }
        return had;
    }

    private static void shatterBarrierOnDepletion(LivingEntity entity) {
        entity.getPersistentData().putBoolean(NBT_BARRIER_ACTIVE, false);
        if (entity.level() instanceof ServerLevel server) {
            sendParticlesLongDistance(server, MANA_DUST, entity.getX(), entity.getY() + 1.0D, entity.getZ(),
                    24, 0.65D, 0.65D, 0.65D, 0.08D);
            server.playSound(null, entity.blockPosition(),
                    SemcsRegistries.TANYA_BARRIER_SHATTER.get(), SoundSource.PLAYERS, 0.52F, 1.0F);
        }
        if (entity instanceof ServerPlayer player) {
            player.displayClientMessage(Component.translatable("message.sem_classsystem.tanya_barrier_broken")
                    .withStyle(ChatFormatting.RED), true);
        }
        syncState(entity, true);
    }

    public static void purgeNegativeEffects(LivingEntity entity) {
        if (entity.getActiveEffects().isEmpty()) {
            return;
        }
        List<MobEffect> harmful = null;
        for (MobEffectInstance inst : entity.getActiveEffects()) {
            if (inst.getEffect().getCategory() == MobEffectCategory.HARMFUL) {
                if (harmful == null) {
                    harmful = new ArrayList<>(4);
                }
                harmful.add(inst.getEffect());
            }
        }
        if (harmful != null) {
            for (MobEffect effect : harmful) {
                entity.removeEffect(effect);
            }
        }
    }

    public static void syncState(LivingEntity entity, boolean hitFlash) {
        CompoundTag pdata = entity.getPersistentData();
        PacketSyncTanyaState pkt = new PacketSyncTanyaState(
                entity.getId(),
                isBarrierActive(entity),
                isSpellBulletsActive(entity),
                isFlying(entity),
                isBoostActive(entity),
                getManaTicks(entity),
                maxManaTicks(),
                hitFlash,
                pdata.getInt(NBT_ARTILLERY_CAST),
                Math.max(1, pdata.getInt(NBT_ARTILLERY_CAST_MAX)),
                pdata.getBoolean(NBT_ARTILLERY_ARMED),
                pdata.getInt(NBT_ARTILLERY_CD)
        );
        if (entity instanceof ServerPlayer sp) {
            SemcsNetwork.CHANNEL.send(PacketDistributor.TRACKING_ENTITY_AND_SELF.with(() -> sp), pkt);
        } else {
            SemcsNetwork.CHANNEL.send(PacketDistributor.TRACKING_ENTITY.with(() -> entity), pkt);
        }
    }

    @SubscribeEvent
    public static void onPlayerLogin(PlayerEvent.PlayerLoggedInEvent event) {
        if (event.getEntity() instanceof ServerPlayer sp) {
            if (hasFullTanyaSet(sp)) {
                applyPlayerFlightSpeed(sp, sp.getAbilities().flying && isBoostActive(sp));
                syncState(sp, false);
            } else {
                applyPlayerFlightSpeed(sp, false);
            }
        }
    }

    @SubscribeEvent
    public static void onPlayerLogout(PlayerEvent.PlayerLoggedOutEvent event) {
        if (event.getEntity() instanceof ServerPlayer sp) {
            applyPlayerFlightSpeed(sp, false);
        }
    }

    @SubscribeEvent
    public static void onPlayerStartTracking(PlayerEvent.StartTracking event) {
        if (event.getTarget() instanceof LivingEntity target
                && event.getEntity() instanceof ServerPlayer viewer
                && hasFullTanyaSet(target)) {
            CompoundTag pdata = target.getPersistentData();
            SemcsNetwork.CHANNEL.send(PacketDistributor.PLAYER.with(() -> viewer), new PacketSyncTanyaState(
                    target.getId(),
                    isBarrierActive(target),
                    isSpellBulletsActive(target),
                    isFlying(target),
                    isBoostActive(target),
                    getManaTicks(target),
                    maxManaTicks(),
                    false,
                    pdata.getInt(NBT_ARTILLERY_CAST),
                    Math.max(1, pdata.getInt(NBT_ARTILLERY_CAST_MAX)),
                    pdata.getBoolean(NBT_ARTILLERY_ARMED),
                    pdata.getInt(NBT_ARTILLERY_CD)
            ));
        }
    }

    @SubscribeEvent
    public static void onPlayerTick(TickEvent.PlayerTickEvent event) {
        if (event.phase != TickEvent.Phase.END) {
            return;
        }
        Player player = event.player;
        if (player.level().isClientSide || !(player instanceof ServerPlayer sp)) {
            return;
        }

        CompoundTag pdata = player.getPersistentData();
        int maxTicks = maxManaTicks();

        // Never override Creative or Spectator flight permissions, but still keep abilities/sync clean
        if (player.isCreative() || player.isSpectator()) {
            pdata.remove(NBT_MANAGED_FLY);
            pdata.putInt(NBT_FLIGHT_TICKS, maxTicks);
            boolean fullCreative = hasFullTanyaSet(player);
            boolean artDirty = tickArtilleryState(player, fullCreative);
            if (fullCreative) {
                if (isBarrierActive(player)) {
                    purgeNegativeEffects(player);
                }
                boolean nowFly = player.getAbilities().flying;
                boolean prevFly = pdata.getBoolean(NBT_LAST_SYNC_FLY);
                boolean boostOn = pdata.getBoolean(NBT_BOOST_ACTIVE);
                applyPlayerFlightSpeed(sp, nowFly && boostOn);
                if (nowFly && !prevFly) {
                    player.level().playSound(null, player.blockPosition(),
                            boostOn ? SemcsRegistries.TANYA_FLIGHT_BOOST.get() : SemcsRegistries.TANYA_FLIGHT_ACTIVATE.get(),
                            SoundSource.PLAYERS, 0.34F, 1.02F);
                }
                if (artDirty || nowFly != prevFly || player.tickCount % 20 == 0) {
                    pdata.putBoolean(NBT_LAST_SYNC_FLY, nowFly);
                    syncState(sp, false);
                }
            } else {
                applyPlayerFlightSpeed(sp, false);
                if (artDirty || pdata.getBoolean(NBT_BARRIER_ACTIVE) || pdata.getBoolean(NBT_BOOST_ACTIVE)) {
                    pdata.putBoolean(NBT_BARRIER_ACTIVE, false);
                    pdata.putBoolean(NBT_BOOST_ACTIVE, false);
                    syncState(sp, false);
                }
            }
            return;
        }

        int ticksLeft = getManaTicks(player);
        boolean fullSet = hasFullTanyaSet(player);

        if (!fullSet) {
            boolean dirty = pdata.getBoolean(NBT_WAS_FULL) || pdata.getBoolean(NBT_BARRIER_ACTIVE)
                    || pdata.getBoolean(NBT_BOOST_ACTIVE) || tickArtilleryState(player, false);
            pdata.putBoolean(NBT_WAS_FULL, false);
            pdata.putBoolean(NBT_BARRIER_ACTIVE, false);
            pdata.putBoolean(NBT_BOOST_ACTIVE, false);
            pdata.putBoolean(NBT_LAST_SYNC_FLY, false);
            applyPlayerFlightSpeed(sp, false);
            if (pdata.getBoolean(NBT_MANAGED_FLY)) {
                pdata.putBoolean(NBT_MANAGED_FLY, false);
                boolean wasFlying = player.getAbilities().flying;
                player.getAbilities().mayfly = false;
                player.getAbilities().flying = false;
                player.onUpdateAbilities();
                if (wasFlying && !player.onGround()) {
                    player.addEffect(new MobEffectInstance(MobEffects.SLOW_FALLING, 160, 0, false, false));
                }
            }
            if (ticksLeft < maxTicks) {
                int step = Math.max(1, ClassSystemConfig.tanyaFlightRechargePerTick());
                pdata.putInt(NBT_FLIGHT_TICKS, Math.min(maxTicks, ticksLeft + step));
            }
            if (dirty) {
                syncState(sp, false);
            }
            return;
        }

        // First tick equipping the full set: initialize spell bullets on & notify
        if (!pdata.getBoolean(NBT_WAS_FULL)) {
            pdata.putBoolean(NBT_WAS_FULL, true);
            isSpellBulletsActive(player);
            player.displayClientMessage(Component.translatable(
                    "message.sem_classsystem.tanya_flight_ready", formatDuration(ticksLeft)), true);
            player.level().playSound(null, player.blockPosition(),
                    SemcsRegistries.TANYA_FLIGHT_ACTIVATE.get(), SoundSource.PLAYERS, 0.34F, 1.0F);
            syncState(sp, false);
        }

        if (isBarrierActive(player)) {
            purgeNegativeEffects(player);
        }

        boolean draining = false;
        boolean nowFly = player.getAbilities().flying;
        boolean prevFly = pdata.getBoolean(NBT_LAST_SYNC_FLY);
        boolean boostOn = pdata.getBoolean(NBT_BOOST_ACTIVE);

        if (nowFly) {
            if (!prevFly) {
                player.level().playSound(null, player.blockPosition(),
                        boostOn ? SemcsRegistries.TANYA_FLIGHT_BOOST.get() : SemcsRegistries.TANYA_FLIGHT_ACTIVATE.get(),
                        SoundSource.PLAYERS, 0.34F, 1.02F);
            }
            applyPlayerFlightSpeed(sp, boostOn);
            int flyDrain = boostOn ? Math.max(2, ClassSystemConfig.tanyaBoostDrainPerTick()) : 1;
            ticksLeft = Math.max(0, ticksLeft - flyDrain);
            draining = true;

            if (ticksLeft == 0) {
                pdata.putInt(NBT_FLIGHT_TICKS, 0);
                pdata.putBoolean(NBT_MANAGED_FLY, false);
                pdata.putBoolean(NBT_BARRIER_ACTIVE, false);
                pdata.putBoolean(NBT_BOOST_ACTIVE, false);
                pdata.putBoolean(NBT_LAST_SYNC_FLY, false);
                applyPlayerFlightSpeed(sp, false);
                player.getAbilities().mayfly = false;
                player.getAbilities().flying = false;
                player.onUpdateAbilities();
                player.addEffect(new MobEffectInstance(MobEffects.SLOW_FALLING, 160, 0, false, false));
                player.level().playSound(null, player.blockPosition(),
                        SoundEvents.BEACON_DEACTIVATE, SoundSource.PLAYERS, 0.5F, 1.2F);
                player.displayClientMessage(Component.translatable(
                        "message.sem_classsystem.tanya_flight_depleted"), true);
                syncState(sp, true);
                return;
            }
        } else {
            applyPlayerFlightSpeed(sp, false);
        }

        if (pdata.getBoolean(NBT_BARRIER_ACTIVE)) {
            int barrierDrain = ClassSystemConfig.tanyaBarrierDrainPerTick();
            if (barrierDrain > 0) {
                ticksLeft = Math.max(0, ticksLeft - barrierDrain);
                draining = true;
            }
            if (ticksLeft == 0) {
                pdata.putInt(NBT_FLIGHT_TICKS, 0);
                shatterBarrierOnDepletion(sp);
                return;
            }
        }

        if (draining) {
            pdata.putInt(NBT_FLIGHT_TICKS, ticksLeft);
        } else if (player.onGround() && ticksLeft < maxTicks) {
            // Recharging only while landed and neither flying nor holding barrier up
            int step = Math.max(1, ClassSystemConfig.tanyaFlightRechargePerTick());
            int before = ticksLeft;
            ticksLeft = Math.min(maxTicks, ticksLeft + step);
            pdata.putInt(NBT_FLIGHT_TICKS, ticksLeft);
            if (before < maxTicks && ticksLeft == maxTicks) {
                player.displayClientMessage(Component.translatable(
                        "message.sem_classsystem.tanya_flight_recharged"), true);
                player.level().playSound(null, player.blockPosition(),
                        SoundEvents.EXPERIENCE_ORB_PICKUP, SoundSource.PLAYERS, 0.45F, 1.35F);
            }
        }

        if (!player.getAbilities().flying) {
            int takeoffMin = Math.min(100, maxTicks); // 5s hysteresis threshold before re-enabling
            boolean canEnable = ticksLeft >= takeoffMin;
            boolean alreadyManaged = pdata.getBoolean(NBT_MANAGED_FLY);
            if (canEnable && !player.getAbilities().mayfly) {
                player.getAbilities().mayfly = true;
                pdata.putBoolean(NBT_MANAGED_FLY, true);
                player.onUpdateAbilities();
            } else if (!canEnable && alreadyManaged) {
                pdata.putBoolean(NBT_MANAGED_FLY, false);
                player.getAbilities().mayfly = false;
                player.onUpdateAbilities();
            }
        }

        boolean artDirty = tickArtilleryState(player, true);

        if (artDirty || nowFly != prevFly || player.tickCount % 10 == 0) {
            pdata.putBoolean(NBT_LAST_SYNC_FLY, nowFly);
            syncState(sp, false);
        }
    }

    // ---- Unit Type-95 Flight, Barrier & Mana Controller ----------------------
    @SubscribeEvent
    public static void onUnitTick(LivingEvent.LivingTickEvent event) {
        LivingEntity entity = event.getEntity();
        if (entity.level().isClientSide || !(entity instanceof Mob mob)) {
            return;
        }
        if (!(mob instanceof AbstractUnit || mob instanceof VdfUnitEntity)) {
            return;
        }
        CompoundTag pdata = mob.getPersistentData();
        boolean wearingBoots = mob.getItemBySlot(EquipmentSlot.FEET).is(SemcsRegistries.TANYA_BOOTS.get());
        if (!wearingBoots && !pdata.getBoolean(NBT_WAS_FULL) && !pdata.getBoolean(NBT_UNIT_MANAGED_FLY)) {
            return;
        }

        int maxTicks = maxManaTicks();
        boolean fullSet = hasFullTanyaSet(mob);

        if (!fullSet || !mob.isAlive()) {
            boolean dirty = pdata.getBoolean(NBT_WAS_FULL) || pdata.getBoolean(NBT_BARRIER_ACTIVE)
                    || pdata.getBoolean(NBT_UNIT_FLYING) || tickArtilleryState(mob, false);
            pdata.putBoolean(NBT_WAS_FULL, false);
            pdata.putBoolean(NBT_BARRIER_ACTIVE, false);
            pdata.putBoolean(NBT_SPELL_BULLETS, false);
            pdata.putBoolean(NBT_UNIT_FLYING, false);
            pdata.putBoolean(NBT_LAST_SYNC_FLY, false);
            pdata.putBoolean(NBT_LAST_SYNC_BARRIER, false);
            pdata.putBoolean(NBT_HAS_FLY_GOAL, false);
            pdata.putInt(NBT_STUCK_TICKS, 0);
            if (pdata.getBoolean(NBT_UNIT_MANAGED_FLY)) {
                pdata.putBoolean(NBT_UNIT_MANAGED_FLY, false);
                mob.setNoGravity(false);
                if (!mob.onGround() && mob.isAlive()) {
                    mob.addEffect(new MobEffectInstance(MobEffects.SLOW_FALLING, 160, 0, false, false));
                }
            }
            if (dirty) {
                syncState(mob, false);
            }
            return;
        }

        // Units do not consume mana and never use Spell Bullets (only Flight, Barrier, and Blast).
        pdata.putInt(NBT_FLIGHT_TICKS, maxTicks);
        if (pdata.getBoolean(NBT_SPELL_BULLETS)) {
            pdata.putBoolean(NBT_SPELL_BULLETS, false);
        }

        if (!pdata.getBoolean(NBT_WAS_FULL)) {
            pdata.putBoolean(NBT_WAS_FULL, true);
            mob.level().playSound(null, mob.blockPosition(),
                    SemcsRegistries.TANYA_FLIGHT_ACTIVATE.get(), SoundSource.NEUTRAL, 0.26F, 1.0F);
            syncState(mob, false);
        }

        long now = mob.level().getGameTime();
        LivingEntity target = mob.getTarget();
        boolean hasLiveTarget = target != null && target.isAlive() && !TanyaMagicCombatEvents.isFriendlyToShooter(mob, target);

        // ---- Smart Barrier Controller (hysteresis prevents rapid on/off flickering) ----
        boolean hurtNow = mob.hurtTime > 0
                || (mob.getLastHurtByMobTimestamp() > 0 && mob.tickCount - mob.getLastHurtByMobTimestamp() < 120);
        boolean activeThreat = false;
        if (hasLiveTarget) {
            double targetDistSq = mob.distanceToSqr(target);
            WeaponClass wcls = (mob instanceof AbstractUnit u) ? WeaponClassSupport.getEffective(u) : WeaponClass.RIFLE;
            double losRange = (wcls == WeaponClass.SNIPER) ? 74.0D : 54.0D;
            activeThreat = targetDistSq <= 26.0D * 26.0D
                    || (targetDistSq <= losRange * losRange && mob.getSensing().hasLineOfSight(target));
        }
        boolean lowHealthInDanger = mob.getHealth() < mob.getMaxHealth() * 0.65F && (hasLiveTarget || hurtNow);
        boolean preClimbingBlast = pdata.getInt(NBT_ARTILLERY_PRECLIMB) > 0;
        boolean channelingBlast = preClimbingBlast
                || pdata.getInt(NBT_ARTILLERY_CAST) > 0
                || pdata.getBoolean(NBT_ARTILLERY_ARMED);

        boolean barrierThreat = hurtNow || activeThreat || lowHealthInDanger || channelingBlast;
        long barrierHoldUntil = pdata.getLong(NBT_BARRIER_HOLD_UNTIL);
        if (barrierThreat) {
            // Keep barrier steady for 10s after the latest threat/hit/shot so reloads or brief LOS breaks never flicker it
            long extended = now + 200L;
            if (extended > barrierHoldUntil) {
                barrierHoldUntil = extended;
                pdata.putLong(NBT_BARRIER_HOLD_UNTIL, barrierHoldUntil);
            }
        }

        boolean prevBarrier = pdata.getBoolean(NBT_BARRIER_ACTIVE);
        if (!prevBarrier) {
            long offUntil = pdata.getLong(NBT_BARRIER_OFF_UNTIL);
            if (barrierThreat && (hurtNow || now >= offUntil)) {
                pdata.putBoolean(NBT_BARRIER_ACTIVE, true);
                pdata.putLong(NBT_BARRIER_HOLD_UNTIL, Math.max(barrierHoldUntil, now + 160L));
                mob.level().playSound(null, mob.blockPosition(),
                        SemcsRegistries.TANYA_BARRIER_DEPLOY.get(), SoundSource.NEUTRAL, 0.28F, 1.0F);
            }
        } else if (!barrierThreat && now >= barrierHoldUntil) {
            pdata.putBoolean(NBT_BARRIER_ACTIVE, false);
            pdata.putLong(NBT_BARRIER_OFF_UNTIL, now + 40L);
        }

        if (isBarrierActive(mob)) {
            purgeNegativeEffects(mob);
        }

        // ---- Smart Obstacle-Aware Flight Controller ----
        ServerPlayer followOwner = null;
        boolean ownerAirborneOrHigh = false;
        boolean isFollowOrder = false;
        int activeDuty = (mob instanceof PmcUnitEntity pmc) ? UnitChunkDutyGoal.dutyOf(pmc) : 0;
        if (mob instanceof PmcUnitEntity pmc) {
            OrderType order = pmc.getOrder();
            isFollowOrder = order == OrderType.FOLLOW_COMMANDER
                    || order == OrderType.FORM_WEDGE
                    || order == OrderType.FORM_COLUMN;
        }
        if (mob instanceof PmcUnitEntity pmc && pmc.getOwnerUUID() != null
                && mob.level() instanceof ServerLevel server
                && isFollowOrder && activeDuty == 0) {
            Player owner = server.getPlayerByUUID(pmc.getOwnerUUID());
            if (owner instanceof ServerPlayer sp && sp.isAlive()) {
                double distSq = mob.distanceToSqr(sp);
                if (distSq < 112.0D * 112.0D) {
                    followOwner = sp;
                    ownerAirborneOrHigh = sp.getAbilities().flying
                            || (sp.getY() > mob.getY() + 2.5D && distSq > 16.0D)
                            || (sp.getY() < mob.getY() - 4.0D && distSq > 25.0D);
                }
            }
        }

        // Resolve where the unit is currently trying to move (raid rally, owner, target, active ground/post duty, or saved flight waypoint)
        boolean onRaidDefense = mob instanceof PmcUnitEntity pmc && UnitRaidDefenseGoal.isRaidActiveFor(pmc);
        Vec3 raidRallyPos = (onRaidDefense && !hasLiveTarget && mob instanceof PmcUnitEntity pmc)
                ? UnitRaidDefenseGoal.activeRaidRallyPos(pmc)
                : null;
        if (onRaidDefense) {
            ownerAirborneOrHigh = false;
        }

        Vec3 navGoal = null;
        if (followOwner != null && ownerAirborneOrHigh && (!hasLiveTarget || mob.distanceToSqr(followOwner) > 324.0D)) {
            navGoal = followOwner.position();
        } else if (hasLiveTarget) {
            navGoal = target.position();
        } else if (raidRallyPos != null) {
            navGoal = raidRallyPos;
        } else {
            Path path = mob.getNavigation().getPath();
            if (path != null && !path.isDone() && path.getTarget() != null) {
                BlockPos tp = path.getTarget();
                navGoal = Vec3.atBottomCenterOf(tp);
            } else if (mob instanceof PmcUnitEntity pmc && activeDuty != 0
                    && !UnitChunkDutyGoal.isFlyDuty(activeDuty)) {
                Vec3 dutyTarget = UnitChunkDutyGoal.activeDutyFlyTarget(pmc);
                if (dutyTarget != null && mob.position().distanceToSqr(dutyTarget) > 4.0D) {
                    navGoal = dutyTarget;
                }
            } else if (mob instanceof PmcUnitEntity pmc && pmc.getOrder() == OrderType.MOVE_TO_POSITION) {
                Vec3 moveTarget = pmc.getMoveToTarget();
                if (moveTarget != null && !moveTarget.equals(Vec3.ZERO) && mob.position().distanceToSqr(moveTarget) > 9.0D) {
                    navGoal = moveTarget;
                }
            } else if (followOwner != null && mob.distanceToSqr(followOwner) > 36.0D) {
                navGoal = followOwner.position();
            }
            if (navGoal == null && pdata.getBoolean(NBT_HAS_FLY_GOAL)) {
                Vec3 saved = new Vec3(pdata.getDouble(NBT_FLY_GOAL_X), pdata.getDouble(NBT_FLY_GOAL_Y), pdata.getDouble(NBT_FLY_GOAL_Z));
                if (mob.position().distanceToSqr(saved) > 6.25D) {
                    navGoal = saved;
                } else {
                    pdata.putBoolean(NBT_HAS_FLY_GOAL, false);
                }
            }
        }

        // Detect stuck / obstructed walking so the unit takes off instead of grinding into walls, fences, cliffs, or water
        int stuckTicks = pdata.getInt(NBT_STUCK_TICKS);
        boolean wantsToMove = navGoal != null && horizontalDistSq(mob.position(), navGoal) > 10.0D;
        if (wantsToMove) {
            double movedSq = (mob.getX() - pdata.getDouble(NBT_LAST_POS_X)) * (mob.getX() - pdata.getDouble(NBT_LAST_POS_X))
                    + (mob.getZ() - pdata.getDouble(NBT_LAST_POS_Z)) * (mob.getZ() - pdata.getDouble(NBT_LAST_POS_Z));
            if (mob.horizontalCollision || movedSq < 0.0020D || mob.isInWater() || mob.isInLava()) {
                stuckTicks = Math.min(40, stuckTicks + 1);
            } else {
                stuckTicks = Math.max(0, stuckTicks - 2);
            }
        } else {
            stuckTicks = 0;
        }
        pdata.putInt(NBT_STUCK_TICKS, stuckTicks);
        pdata.putDouble(NBT_LAST_POS_X, mob.getX());
        pdata.putDouble(NBT_LAST_POS_Z, mob.getZ());

        boolean obstacleAhead = false;
        boolean goalElevated = false;
        if (navGoal != null && horizontalDistSq(mob.position(), navGoal) > 6.25D) {
            Vec3 flatDir = new Vec3(navGoal.x - mob.getX(), 0.0D, navGoal.z - mob.getZ()).normalize();
            obstacleAhead = hasObstacleOrHazardAhead(mob, flatDir);
            goalElevated = navGoal.y > mob.getY() + 1.4D;
        }

        // ---- Smart Blast Skill State Machine (Climb Higher -> Stationary Hover Cast -> Fire -> Resume Flight) ----
        boolean artDirty = tickArtilleryState(mob, true);
        int preClimb = pdata.getInt(NBT_ARTILLERY_PRECLIMB);
        if (preClimb > 0) {
            if (!hasLiveTarget) {
                pdata.putInt(NBT_ARTILLERY_PRECLIMB, 0);
                pdata.remove(NBT_ARTILLERY_HOVER_Y);
                preClimb = 0;
            } else {
                int nextClimb = preClimb - 1;
                pdata.putInt(NBT_ARTILLERY_PRECLIMB, nextClimb);
                double desiredHoverY = pdata.getDouble(NBT_ARTILLERY_HOVER_Y);
                boolean reachedAlt = mob.getY() >= desiredHoverY - 0.85D
                        || nextClimb <= 0
                        || ceilingClearanceAbove(mob) < 2.3D;
                if (reachedAlt) {
                    pdata.putInt(NBT_ARTILLERY_PRECLIMB, 0);
                    pdata.putDouble(NBT_ARTILLERY_HOVER_Y, mob.getY());
                    preClimb = 0;
                    if (mob.getSensing().hasLineOfSight(target)
                            && TanyaMagicCombatEvents.isSafeForUnitArtilleryTarget(mob, target)) {
                        int castTicks = Math.max(10, ClassSystemConfig.tanyaArtilleryCastTicks());
                        pdata.putInt(NBT_ARTILLERY_CAST, castTicks);
                        pdata.putInt(NBT_ARTILLERY_CAST_MAX, castTicks);
                        pdata.putInt(NBT_ARTILLERY_NEXT_PULSE, Math.max(1, castTicks - 10));
                        mob.level().playSound(null, mob.blockPosition(),
                                SemcsRegistries.TANYA_ARTILLERY_CHARGE_START.get(), SoundSource.NEUTRAL, 0.55F, 1.0F);
                        artDirty = true;
                    } else {
                        pdata.remove(NBT_ARTILLERY_HOVER_Y);
                    }
                }
            }
        } else if (!artDirty && hasLiveTarget
                && pdata.getInt(NBT_ARTILLERY_AUTH_CHARGES) > 0
                && pdata.getInt(NBT_ARTILLERY_CAST) == 0
                && !pdata.getBoolean(NBT_ARTILLERY_ARMED)
                && pdata.getInt(NBT_ARTILLERY_CD) == 0
                && (mob.tickCount + mob.getId()) % 15 == 0
                && mob.getSensing().hasLineOfSight(target)
                && TanyaMagicCombatEvents.isSafeForUnitArtilleryTarget(mob, target)
                && mob.getRandom().nextFloat() < 0.85F) {
            // Stage 1: ascend high above the battlefield before hovering to enchant Blast
            double groundY = findGroundBelow(mob);
            double maxSafeY = mob.getY() + Math.max(0.0D, ceilingClearanceAbove(mob) - 2.3D);
            double desiredHigh = Math.max(mob.getY() + 9.0D, Math.max(groundY + 18.0D, target.getY() + 14.0D));
            desiredHigh = Math.min(desiredHigh, groundY + 26.0D);
            double targetHoverY = Math.min(desiredHigh, maxSafeY);
            pdata.putDouble(NBT_ARTILLERY_HOVER_Y, targetHoverY);
            if (targetHoverY - mob.getY() >= 1.5D) {
                pdata.putInt(NBT_ARTILLERY_PRECLIMB, 55);
                preClimb = 55;
                mob.level().playSound(null, mob.blockPosition(),
                        SemcsRegistries.TANYA_FLIGHT_BOOST.get(), SoundSource.NEUTRAL, 0.28F, 1.08F);
            } else {
                // Low ceiling: lock current hover height and start enchanting immediately
                int castTicks = Math.max(10, ClassSystemConfig.tanyaArtilleryCastTicks());
                pdata.putInt(NBT_ARTILLERY_CAST, castTicks);
                pdata.putInt(NBT_ARTILLERY_CAST_MAX, castTicks);
                pdata.putInt(NBT_ARTILLERY_NEXT_PULSE, Math.max(1, castTicks - 10));
                mob.level().playSound(null, mob.blockPosition(),
                        SemcsRegistries.TANYA_ARTILLERY_CHARGE_START.get(), SoundSource.NEUTRAL, 0.48F, 1.0F);
                artDirty = true;
            }
        }

        boolean blastAscending = preClimb > 0;
        boolean blastHoverLock = pdata.getInt(NBT_ARTILLERY_CAST) > 0
                || (pdata.getBoolean(NBT_ARTILLERY_ARMED) && hasLiveTarget);

        // ---- Fly Patrol (Mage-only aerial route / claimed-chunk perimeter patrol) ----
        Vec3 flyPatrolPos = (mob instanceof PmcUnitEntity pmc && !hasLiveTarget && !blastAscending && !blastHoverLock)
                ? UnitChunkDutyGoal.currentFlyPatrolTarget(pmc)
                : null;
        boolean needFlyPatrol = flyPatrolPos != null;
        if (needFlyPatrol) {
            navGoal = flyPatrolPos;
        }

        boolean wasFlying = pdata.getBoolean(NBT_UNIT_FLYING);
        boolean inWaterOrSubmerged = mob.isInWater() || mob.isUnderWater()
                || !mob.level().getFluidState(mob.blockPosition()).isEmpty();
        boolean overFluid = isOverFluid(mob);
        boolean hasHeadroom = ceilingClearanceAbove(mob) >= 3.2D;
        boolean needWaterEscapeFlight = (inWaterOrSubmerged && ceilingClearanceAbove(mob) >= 2.2D)
                || (wasFlying && overFluid && ceilingClearanceAbove(mob) >= 2.2D);
        boolean needRaidFlight = raidRallyPos != null && hasHeadroom;
        boolean needObstacleFlight = !needFlyPatrol && !needRaidFlight && wantsToMove && hasHeadroom
                && (mob.horizontalCollision || stuckTicks >= 8 || inWaterOrSubmerged || overFluid || mob.isInLava()
                || obstacleAhead || goalElevated);
        boolean needCombatFlight = hasLiveTarget && hasHeadroom;
        boolean needOwnerFlight = !needFlyPatrol && !onRaidDefense && followOwner != null && hasHeadroom
                && (ownerAirborneOrHigh || (mob.distanceToSqr(followOwner) > 256.0D && (obstacleAhead || stuckTicks >= 5 || inWaterOrSubmerged || overFluid)));

        long flyHoldUntil = pdata.getLong(NBT_FLY_HOLD_UNTIL);

        if (needWaterEscapeFlight || needObstacleFlight || needCombatFlight || needRaidFlight || needOwnerFlight || needFlyPatrol || blastAscending || blastHoverLock) {
            long minHold = (needWaterEscapeFlight || (needObstacleFlight && !needCombatFlight && !needOwnerFlight))
                    ? now + 70L : now + 45L;
            if (minHold > flyHoldUntil) {
                flyHoldUntil = minHold;
                pdata.putLong(NBT_FLY_HOLD_UNTIL, flyHoldUntil);
            }
            if (navGoal != null && !hasLiveTarget && !ownerAirborneOrHigh && !needFlyPatrol && !needRaidFlight) {
                pdata.putBoolean(NBT_HAS_FLY_GOAL, true);
                pdata.putDouble(NBT_FLY_GOAL_X, navGoal.x);
                pdata.putDouble(NBT_FLY_GOAL_Y, navGoal.y);
                pdata.putDouble(NBT_FLY_GOAL_Z, navGoal.z);
            }
        }

        // Never consider a water-hovering waypoint "reached" to land into water; keep hovering over fluid!
        boolean reachedFlyGoal = !hasLiveTarget && !ownerAirborneOrHigh && !needFlyPatrol && !needRaidFlight
                && !inWaterOrSubmerged && !overFluid
                && navGoal != null && horizontalDistSq(mob.position(), navGoal) <= 6.25D
                && Math.abs(navGoal.y - mob.getY()) <= 2.4D;
        if (reachedFlyGoal) {
            pdata.putBoolean(NBT_HAS_FLY_GOAL, false);
        }

        boolean wantsFlight = blastAscending || blastHoverLock || needFlyPatrol || needRaidFlight || needWaterEscapeFlight
                || needCombatFlight || needOwnerFlight || needObstacleFlight
                || (wasFlying && hasHeadroom && (overFluid || (!reachedFlyGoal && (now < flyHoldUntil || obstacleAhead))));

        if (wantsFlight) {
            if (!wasFlying) {
                pdata.putBoolean(NBT_UNIT_FLYING, true);
                mob.level().playSound(null, mob.blockPosition(),
                        SemcsRegistries.TANYA_FLIGHT_ACTIVATE.get(), SoundSource.NEUTRAL, 0.25F, 1.04F);
            }
            pdata.putBoolean(NBT_UNIT_MANAGED_FLY, true);
            mob.setNoGravity(true);
            mob.resetFallDistance();
            mob.setPose(net.minecraft.world.entity.Pose.STANDING);
            if (mob.isShiftKeyDown()) {
                mob.setShiftKeyDown(false);
            }
            if (mob.getNavigation().isInProgress()) {
                mob.getNavigation().stop();
            }

            if (blastAscending || blastHoverLock) {
                double hoverY = pdata.contains(NBT_ARTILLERY_HOVER_Y) ? pdata.getDouble(NBT_ARTILLERY_HOVER_Y) : mob.getY();
                steerBlastStationaryHover(mob, hasLiveTarget ? target : null, hoverY, blastAscending);
            } else {
                steerFlyingUnit(mob, hasLiveTarget ? target : null, ownerAirborneOrHigh ? followOwner : null, navGoal, needFlyPatrol);
            }
        } else {
            if (wasFlying || pdata.getBoolean(NBT_UNIT_MANAGED_FLY)) {
                pdata.putBoolean(NBT_UNIT_FLYING, false);
                pdata.putBoolean(NBT_UNIT_MANAGED_FLY, false);
                pdata.putBoolean(NBT_HAS_FLY_GOAL, false);
                mob.setNoGravity(false);
                if (!mob.onGround()) {
                    mob.addEffect(new MobEffectInstance(MobEffects.SLOW_FALLING, 100, 0, false, false));
                }
            }
        }

        boolean nowFly = pdata.getBoolean(NBT_UNIT_FLYING);
        boolean nowBar = pdata.getBoolean(NBT_BARRIER_ACTIVE);
        if (artDirty || nowFly != pdata.getBoolean(NBT_LAST_SYNC_FLY)
                || nowBar != pdata.getBoolean(NBT_LAST_SYNC_BARRIER)
                || mob.tickCount % 10 == 0) {
            pdata.putBoolean(NBT_LAST_SYNC_FLY, nowFly);
            pdata.putBoolean(NBT_LAST_SYNC_BARRIER, nowBar);
            syncState(mob, false);
        }
    }

    /**
     * Stage 1 (ascending): climbs briskly straight up to high blast altitude.
     * Stage 2 (casting/armed): hovers completely still in midair facing the target so the
     * enchantment mandala stays locked rock-steady in one place until the blast shot fires.
     */
    private static void steerBlastStationaryHover(Mob mob, @Nullable LivingEntity target,
                                                  double targetHoverY, boolean ascending) {
        double maxY = targetHoverY;
        if (mob.isInWater() || mob.isUnderWater() || !mob.level().getFluidState(mob.blockPosition()).isEmpty()) {
            maxY = Math.max(maxY, findWaterSurfaceAbove(mob) + 3.0D);
        }
        BlockPos aboveHead = BlockPos.containing(mob.getX(), mob.getEyeY() + 1.1D, mob.getZ());
        if (!mob.level().getBlockState(aboveHead).getCollisionShape(mob.level(), aboveHead).isEmpty()) {
            maxY = Math.min(maxY, mob.getY() - 0.15D);
        }
        double vy = ascending
                ? Mth.clamp((maxY - mob.getY()) * 0.34D, -0.15D, 0.58D)
                : Mth.clamp((maxY - mob.getY()) * 0.16D, -0.12D, 0.14D);
        if (mob.isInWater() || mob.isUnderWater()) {
            vy = Math.max(vy, 0.36D);
        }
        Vec3 cur = mob.getDeltaMovement();
        // Damp horizontal drift to zero so the mage stays anchored in one spot while enchanting
        Vec3 next = new Vec3(cur.x * 0.45D, Mth.lerp(0.35D, cur.y, vy), cur.z * 0.45D);
        mob.setDeltaMovement(next);
        mob.hasImpulse = true;

        if (target != null && target.isAlive()) {
            mob.getLookControl().setLookAt(target, 22.0F, 22.0F);
            double dx = target.getX() - mob.getX();
            double dz = target.getZ() - mob.getZ();
            if (dx * dx + dz * dz > 0.04D) {
                float aimYaw = (float) (Mth.atan2(dz, dx) * (180.0D / Math.PI)) - 90.0F;
                mob.setYBodyRot(Mth.rotLerp(0.25F, mob.yBodyRot, aimYaw));
                mob.setYHeadRot(Mth.rotLerp(0.30F, mob.yHeadRot, aimYaw));
            }
        }
    }

    private static void steerFlyingUnit(Mob mob, @Nullable LivingEntity target,
                                        @Nullable ServerPlayer flyingOwner,
                                        @Nullable Vec3 navGoal, boolean flyPatrolMode) {
        double groundY = findGroundBelow(mob);
        double desiredY;
        double vx = 0.0D;
        double vz = 0.0D;

        if (flyingOwner != null && (target == null || !target.isAlive() || mob.distanceToSqr(flyingOwner) > 324.0D)) {
            Vec3 ownerPos = flyingOwner.position();
            double dx = ownerPos.x - mob.getX();
            double dz = ownerPos.z - mob.getZ();
            double distH = Math.sqrt(dx * dx + dz * dz);
            desiredY = Math.max(groundY + 2.4D, ownerPos.y + 0.8D);
            if (distH > 4.0D) {
                double speed = Math.min(0.46D, 0.20D + (distH - 4.0D) * 0.032D);
                vx = (dx / distH) * speed;
                vz = (dz / distH) * speed;
            }
            mob.getLookControl().setLookAt(flyingOwner, 30.0F, 30.0F);
        } else if (target != null && target.isAlive()) {
            double dx = target.getX() - mob.getX();
            double dz = target.getZ() - mob.getZ();
            double distH = Math.max(0.01D, Math.sqrt(dx * dx + dz * dz));
            boolean hasLos = mob.getSensing().hasLineOfSight(target);
            WeaponClass cls = (mob instanceof AbstractUnit u)
                    ? WeaponClassSupport.getEffective(u)
                    : WeaponClass.RIFLE;

            double maxHover;
            double minHover;
            double targetYOffset;
            double closeInDist;
            double sprintDist;
            double backOffDist;
            double strafeAmp;
            if (cls == WeaponClass.SNIPER) {
                // Camper (Sniper) holds high long-range overwatch and kites back if enemies get close
                maxHover = hasLos ? groundY + 12.0D : groundY + 16.0D;
                minHover = hasLos ? groundY + 6.5D : groundY + 9.0D;
                targetYOffset = hasLos ? 5.5D : 8.5D;
                closeInDist = hasLos ? 58.0D : 44.0D;
                sprintDist = 72.0D;
                backOffDist = 32.0D;
                strafeAmp = 0.06D;
            } else if (cls == WeaponClass.HEAVY || cls == WeaponClass.HEAVY_MG) {
                maxHover = hasLos ? groundY + 9.5D : groundY + 13.0D;
                minHover = hasLos ? groundY + 4.8D : groundY + 7.0D;
                targetYOffset = hasLos ? 4.0D : 6.5D;
                closeInDist = hasLos ? 34.0D : 24.0D;
                sprintDist = 44.0D;
                backOffDist = 14.0D;
                strafeAmp = 0.12D;
            } else if (cls == WeaponClass.SHOTGUN) {
                maxHover = hasLos ? groundY + 6.5D : groundY + 10.0D;
                minHover = hasLos ? groundY + 3.2D : groundY + 5.5D;
                targetYOffset = hasLos ? 2.5D : 4.8D;
                closeInDist = 13.0D;
                sprintDist = 20.0D;
                backOffDist = 5.5D;
                strafeAmp = 0.18D;
            } else if (cls == WeaponClass.SMG || cls == WeaponClass.PISTOL) {
                maxHover = hasLos ? groundY + 7.5D : groundY + 11.0D;
                minHover = hasLos ? groundY + 3.5D : groundY + 6.0D;
                targetYOffset = hasLos ? 3.0D : 5.2D;
                closeInDist = hasLos ? 19.0D : 15.0D;
                sprintDist = 26.0D;
                backOffDist = 8.0D;
                strafeAmp = 0.17D;
            } else {
                maxHover = hasLos ? groundY + 8.5D : groundY + 12.5D;
                minHover = hasLos ? groundY + 4.0D : groundY + 6.5D;
                targetYOffset = hasLos ? 3.4D : 5.8D;
                closeInDist = hasLos ? 28.0D : 20.0D;
                sprintDist = 36.0D;
                backOffDist = 11.0D;
                strafeAmp = 0.15D;
            }
            desiredY = Math.min(maxHover, Math.max(minHover, target.getY() + targetYOffset));

            double nx = dx / distH;
            double nz = dz / distH;
            if (distH > sprintDist) {
                vx += nx * 0.38D;
                vz += nz * 0.38D;
            } else if (distH > closeInDist) {
                vx += nx * 0.26D;
                vz += nz * 0.26D;
            } else if (distH < backOffDist) {
                double kiteSpeed = (cls == WeaponClass.SNIPER) ? 0.28D : 0.20D;
                vx -= nx * kiteSpeed;
                vz -= nz * kiteSpeed;
            }
            double strafe = Mth.sin((mob.tickCount + mob.getId() * 13) * 0.045F) * strafeAmp;
            vx += -nz * strafe;
            vz += nx * strafe;
            mob.getLookControl().setLookAt(target, 30.0F, 30.0F);
        } else if (navGoal != null) {
            double dx = navGoal.x - mob.getX();
            double dz = navGoal.z - mob.getZ();
            double distH = Math.sqrt(dx * dx + dz * dz);
            if (flyPatrolMode) {
                // Dedicated Fly Patrol cruise altitude (~8.5 blocks above terrain/roofs/water,
                // clearing trees cleanly at +3.5 above canopies while staying clearly visible).
                desiredY = findFlyPatrolCruiseY(mob);
                if (distH > 2.5D) {
                    double speed = Math.min(0.35D, 0.19D + distH * 0.012D);
                    vx = (dx / distH) * speed;
                    vz = (dz / distH) * speed;
                }
                mob.getLookControl().setLookAt(navGoal.x, desiredY - 1.5D, navGoal.z, 25.0F, 25.0F);
            } else {
                desiredY = Math.max(groundY + 3.2D, Math.min(groundY + 8.5D, navGoal.y + 1.8D));
                if (distH > 1.5D) {
                    double speed = Math.min(0.40D, 0.22D + distH * 0.015D);
                    vx = (dx / distH) * speed;
                    vz = (dz / distH) * speed;
                }
                mob.getLookControl().setLookAt(navGoal.x, navGoal.y + 1.0D, navGoal.z, 30.0F, 30.0F);
            }
        } else {
            desiredY = groundY + 3.5D;
        }

        // ---- Smart 3D Obstacle Avoidance & Stuck Escape (trees, walls, roofs, overhangs) ----
        CompoundTag pdata = mob.getPersistentData();
        long now = mob.level().getGameTime();
        double horizSpeedSq = vx * vx + vz * vz;
        int flyStuck = pdata.getInt(NBT_FLY_STUCK_TICKS);
        if (horizSpeedSq > 0.0064D) {
            if (mob.horizontalCollision || mob.getDeltaMovement().horizontalDistanceSqr() < 0.0025D) {
                flyStuck = Math.min(40, flyStuck + 1);
            } else {
                flyStuck = Math.max(0, flyStuck - 2);
            }
        } else {
            flyStuck = 0;
        }
        pdata.putInt(NBT_FLY_STUCK_TICKS, flyStuck);

        if (horizSpeedSq > 1.0E-4D) {
            double speedMag = Math.sqrt(horizSpeedSq);
            Vec3 moveDir = new Vec3(vx / speedMag, 0.0D, vz / speedMag);
            boolean goalBlockedClose = mob.horizontalCollision || isDirectionBlocked(mob, moveDir, 1.45D);
            boolean goalBlockedMid = goalBlockedClose || isDirectionBlocked(mob, moveDir, 2.8D);
            boolean goalBlockedFar = goalBlockedMid || isDirectionBlocked(mob, moveDir, 4.2D);

            long evadeUntil = pdata.getLong(NBT_EVADE_UNTIL);
            if (now < evadeUntil) {
                if (!goalBlockedFar) {
                    // Route ahead is completely clear again: exit evade smoothly
                    pdata.putLong(NBT_EVADE_UNTIL, 0L);
                } else {
                    float evadeYaw = pdata.getFloat(NBT_EVADE_YAW);
                    Vec3 evadeDir = new Vec3(Math.cos(evadeYaw), 0.0D, Math.sin(evadeYaw));
                    if (!isDirectionBlocked(mob, evadeDir, 1.5D) && !isDirectionBlocked(mob, evadeDir, 2.8D)) {
                        double evadeSpeed = Math.max(0.28D, speedMag);
                        vx = evadeDir.x * evadeSpeed;
                        vz = evadeDir.z * evadeSpeed;
                        // Keep a slight altitude cushion while skirting around trees/structures
                        if (ceilingClearanceAbove(mob) >= 3.0D && mob.getY() < groundY + 6.0D) {
                            desiredY = Math.max(desiredY, mob.getY() + 1.2D);
                        }
                        goalBlockedFar = false;
                    } else {
                        // Current evade direction got blocked; immediately re-evaluate below
                        pdata.putLong(NBT_EVADE_UNTIL, 0L);
                    }
                }
            }

            if (goalBlockedFar || flyStuck >= 10) {
                double clearAbove = findClearAltitudeOverObstacle(mob, moveDir);
                double vaultCap = flyPatrolMode ? groundY + 18.0D : groundY + 20.0D;
                boolean canClimbOver = clearAbove > mob.getY() && clearAbove <= vaultCap && flyStuck < 14;
                if (canClimbOver) {
                    desiredY = Math.max(desiredY, clearAbove);
                    // Brake forward push when right up against a tree/wall so the unit lifts cleanly over it
                    double brake = goalBlockedClose ? 0.10D : 0.45D;
                    vx *= brake;
                    vz *= brake;
                } else {
                    // Blocked overhead or jammed inside foliage/walls: pick the clearest horizontal detour
                    Vec3 bestEscape = findBestLateralEscape(mob, moveDir, pdata.contains(NBT_EVADE_YAW) ? pdata.getFloat(NBT_EVADE_YAW) : Float.NaN);
                    if (bestEscape != null) {
                        float bestYaw = (float) Math.atan2(bestEscape.z, bestEscape.x);
                        pdata.putFloat(NBT_EVADE_YAW, bestYaw);
                        pdata.putLong(NBT_EVADE_UNTIL, now + 28L);
                        pdata.putInt(NBT_FLY_STUCK_TICKS, 0);
                        double evadeSpeed = Math.max(0.30D, speedMag);
                        vx = bestEscape.x * evadeSpeed;
                        vz = bestEscape.z * evadeSpeed;
                    } else {
                        // Completely boxed in on sides: back out cleanly
                        vx = -moveDir.x * 0.24D;
                        vz = -moveDir.z * 0.24D;
                    }
                    // If stuck under a tree branch or roof overhang, dip slightly to slip underneath
                    if (ceilingClearanceAbove(mob) < 2.6D) {
                        desiredY = Math.min(desiredY, mob.getY() - 1.2D);
                    }
                }
            }
        }

        // Prevent bonking into low ceilings
        BlockPos aboveHead = BlockPos.containing(mob.getX(), mob.getEyeY() + 1.1D, mob.getZ());
        if (!mob.level().getBlockState(aboveHead).getCollisionShape(mob.level(), aboveHead).isEmpty()) {
            desiredY = Math.min(desiredY, mob.getY() - 0.35D);
        }

        // Hard anti-submersion guard: flying units must NEVER enter or swim under water
        boolean touchingWater = mob.isInWater() || mob.isUnderWater()
                || !mob.level().getFluidState(mob.blockPosition()).isEmpty()
                || !mob.level().getFluidState(mob.blockPosition().below()).isEmpty();
        BlockPos desiredFeet = BlockPos.containing(mob.getX(), desiredY - 0.8D, mob.getZ());
        if (touchingWater || !mob.level().getFluidState(desiredFeet).isEmpty()) {
            double waterTop = findWaterSurfaceAbove(mob);
            desiredY = Math.max(desiredY, waterTop + 3.0D);
        }

        double vy = Mth.clamp((desiredY - mob.getY()) * 0.24D, -0.34D, 0.44D);
        if (mob.isInWater() || mob.isUnderWater()) {
            vy = Math.max(vy, 0.36D);
        }
        Vec3 cur = mob.getDeltaMovement();
        Vec3 next = new Vec3(
                Mth.lerp(0.28D, cur.x, vx),
                Mth.lerp(0.32D, cur.y, vy),
                Mth.lerp(0.28D, cur.z, vz)
        );
        mob.setDeltaMovement(next);
        mob.hasImpulse = true;
    }

    private static double horizontalDistSq(Vec3 a, Vec3 b) {
        double dx = a.x - b.x;
        double dz = a.z - b.z;
        return dx * dx + dz * dz;
    }

    private static boolean hasObstacleOrHazardAhead(Mob mob, Vec3 flatDir) {
        // Check body-level solid obstacle 1.2 or 2.4 blocks ahead (walls, fences, trees, cliffs)
        if (isDirectionBlocked(mob, flatDir, 1.25D) || isDirectionBlocked(mob, flatDir, 2.4D)) {
            return true;
        }
        // Check water, lava, or steep drop-off 1.8 blocks ahead (even while flying over a water surface)
        double px = mob.getX() + flatDir.x * 1.8D;
        double pz = mob.getZ() + flatDir.z * 1.8D;
        BlockPos aheadFeet = BlockPos.containing(px, mob.getY(), pz);
        if (!mob.level().getFluidState(aheadFeet).isEmpty()
                || !mob.level().getFluidState(aheadFeet.below()).isEmpty()
                || isFluidFirstBelow(mob.level(), px, mob.getY() + 0.2D, pz, 24)) {
            return true;
        }
        // Steep ravine/pit drop (> 3 blocks down) directly ahead while on the ground
        if (mob.onGround()) {
            boolean hasFloor = false;
            for (int dy = 1; dy <= 3; dy++) {
                BlockPos check = aheadFeet.below(dy);
                if (!mob.level().getBlockState(check).getCollisionShape(mob.level(), check).isEmpty()) {
                    hasFloor = true;
                    break;
                }
            }
            if (!hasFloor) {
                return true;
            }
        }
        return false;
    }

    /**
     * Bounding-width 3-ray probe (center + left/right shoulders) across full unit height.
     * Detects tree trunks, branches, leaves, corners, and fluids so flying units never clip into them.
     */
    private static boolean isDirectionBlocked(Mob mob, Vec3 flatDir, double dist) {
        double sideX = -flatDir.z;
        double sideZ = flatDir.x;
        for (double lat : new double[]{0.0D, 0.42D, -0.42D}) {
            double px = mob.getX() + flatDir.x * dist + sideX * lat;
            double pz = mob.getZ() + flatDir.z * dist + sideZ * lat;
            for (double yOff : new double[]{0.15D, 0.95D, 1.85D}) {
                BlockPos bp = BlockPos.containing(px, mob.getY() + yOff, pz);
                BlockState state = mob.level().getBlockState(bp);
                if (!state.getCollisionShape(mob.level(), bp).isEmpty() || !state.getFluidState().isEmpty()) {
                    return true;
                }
            }
        }
        return false;
    }

    @Nullable
    private static Vec3 findBestLateralEscape(Mob mob, Vec3 goalDir, float prevEvadeYaw) {
        double baseYaw = Math.atan2(goalDir.z, goalDir.x);
        double[] offsetsDeg = {35.0D, -35.0D, 70.0D, -70.0D, 105.0D, -105.0D, 140.0D, -140.0D, 180.0D};
        Vec3 bestDir = null;
        double bestScore = -1.0E9D;
        for (double deg : offsetsDeg) {
            double yaw = baseYaw + Math.toRadians(deg);
            Vec3 dir = new Vec3(Math.cos(yaw), 0.0D, Math.sin(yaw));
            boolean c1 = !isDirectionBlocked(mob, dir, 1.45D);
            boolean c2 = c1 && !isDirectionBlocked(mob, dir, 2.8D);
            boolean c3 = c2 && !isDirectionBlocked(mob, dir, 4.2D);
            if (!c1) {
                continue;
            }
            double score = (c3 ? 30.0D : (c2 ? 15.0D : 2.0D)) - Math.abs(deg) * 0.10D;
            // Mild preference for sticking to the previous evade side to eliminate left-right oscillation
            if (!Float.isNaN(prevEvadeYaw)) {
                double diff = Math.abs(Mth.wrapDegrees((float) Math.toDegrees(yaw - prevEvadeYaw)));
                if (diff < 55.0D) {
                    score += 6.0D;
                }
            }
            if (score > bestScore) {
                bestScore = score;
                bestDir = dir;
            }
        }
        return bestDir;
    }

    private static double ceilingClearanceAbove(Mob mob) {
        int baseX = mob.blockPosition().getX();
        int baseZ = mob.blockPosition().getZ();
        int startY = (int) Math.floor(mob.getY() + 0.5D);
        int maxY = Math.min(mob.level().getMaxBuildHeight() - 1, startY + 28);
        for (int y = startY; y <= maxY; y++) {
            BlockPos bp = new BlockPos(baseX, y, baseZ);
            if (!mob.level().getBlockState(bp).getCollisionShape(mob.level(), bp).isEmpty()) {
                return y - mob.getY();
            }
        }
        return 28.0D;
    }

    private static double findClearAltitudeOverObstacle(Mob mob, Vec3 flatDir) {
        double maxClimb = Math.min(14.0D, Math.max(0.0D, ceilingClearanceAbove(mob) - 2.1D));
        if (maxClimb < 1.0D) {
            return -Double.MAX_VALUE;
        }
        double sideX = -flatDir.z;
        double sideZ = flatDir.x;
        for (double lift = 1.0D; lift <= maxClimb; lift += 1.0D) {
            double testY = mob.getY() + lift;
            boolean clear = true;
            for (double dist : new double[]{1.4D, 2.8D}) {
                for (double lat : new double[]{0.0D, 0.40D, -0.40D}) {
                    double px = mob.getX() + flatDir.x * dist + sideX * lat;
                    double pz = mob.getZ() + flatDir.z * dist + sideZ * lat;
                    BlockPos feet = BlockPos.containing(px, testY + 0.2D, pz);
                    BlockPos head = BlockPos.containing(px, testY + 1.7D, pz);
                    if (!mob.level().getBlockState(feet).getCollisionShape(mob.level(), feet).isEmpty()
                            || !mob.level().getBlockState(head).getCollisionShape(mob.level(), head).isEmpty()
                            || !mob.level().getFluidState(feet).isEmpty()) {
                        clear = false;
                        break;
                    }
                }
                if (!clear) {
                    break;
                }
            }
            if (clear) {
                return testY + 1.2D;
            }
        }
        return -Double.MAX_VALUE;
    }

    private static boolean isOverFluid(Mob mob) {
        return isFluidFirstBelow(mob.level(), mob.getX(), mob.getY() + 0.2D, mob.getZ(), 36);
    }

    private static boolean isFluidFirstBelow(net.minecraft.world.level.Level level,
                                             double x, double startY, double z, int maxScan) {
        BlockPos.MutableBlockPos pos = BlockPos.containing(x, startY, z).mutable();
        int minY = level.getMinBuildHeight();
        for (int i = 0; i < maxScan && pos.getY() > minY; i++) {
            BlockState state = level.getBlockState(pos);
            if (!state.getFluidState().isEmpty()) {
                return true;
            }
            if (!state.getCollisionShape(level, pos).isEmpty()) {
                return false;
            }
            pos.move(0, -1, 0);
        }
        return false;
    }

    private static double findWaterSurfaceAbove(Mob mob) {
        BlockPos.MutableBlockPos pos = mob.blockPosition().mutable();
        int maxY = Math.min(mob.level().getMaxBuildHeight() - 1, pos.getY() + 24);
        while (pos.getY() <= maxY && !mob.level().getFluidState(pos).isEmpty()) {
            pos.move(0, 1, 0);
        }
        return pos.getY();
    }

    private static double findGroundBelow(Mob mob) {
        BlockPos.MutableBlockPos pos = mob.blockPosition().mutable();
        int minY = mob.level().getMinBuildHeight();
        // Scan up to 96 blocks down; stop on solid ground OR water/fluid surface so mages
        // never dive into rivers/oceans trying to reference the seabed.
        for (int i = 0; i < 96 && pos.getY() > minY; i++) {
            BlockState state = mob.level().getBlockState(pos);
            if (!state.getCollisionShape(mob.level(), pos).isEmpty() || !state.getFluidState().isEmpty()) {
                return pos.getY() + 1.0D;
            }
            pos.move(0, -1, 0);
        }
        int surfaceY = mob.level().getHeight(
                Heightmap.Types.MOTION_BLOCKING_NO_LEAVES,
                mob.blockPosition().getX(), mob.blockPosition().getZ());
        if (surfaceY > minY && surfaceY < mob.getY()) {
            return surfaceY;
        }
        return mob.getY() - 16.0D;
    }

    /**
     * Computes Fly Patrol cruise altitude:
     * ~8.5 blocks above solid ground/roofs/water, or ~3.5 blocks above tree canopies
     * (hard-capped at terrain + 14.5 blocks so tall trees never push patrols out of sight).
     */
    private static double findFlyPatrolCruiseY(Mob mob) {
        BlockPos.MutableBlockPos pos = mob.blockPosition().mutable();
        int minY = mob.level().getMinBuildHeight();
        double canopyY = Double.NaN;
        double terrainY = Double.NaN;
        for (int i = 0; i < 96 && pos.getY() > minY; i++) {
            BlockState state = mob.level().getBlockState(pos);
            boolean hasFluid = !state.getFluidState().isEmpty();
            boolean solid = !state.getCollisionShape(mob.level(), pos).isEmpty();
            if (solid || hasFluid) {
                double topY = pos.getY() + 1.0D;
                if (Double.isNaN(canopyY)) {
                    canopyY = topY;
                }
                if (hasFluid || !state.is(BlockTags.LEAVES)) {
                    terrainY = topY;
                    break;
                }
            }
            pos.move(0, -1, 0);
        }
        if (Double.isNaN(terrainY)) {
            int surfaceY = mob.level().getHeight(
                    Heightmap.Types.MOTION_BLOCKING_NO_LEAVES,
                    mob.blockPosition().getX(), mob.blockPosition().getZ());
            terrainY = (surfaceY > minY && surfaceY < mob.getY()) ? surfaceY : (mob.getY() - 16.0D);
        }
        double cruise = terrainY + 8.5D;
        if (!Double.isNaN(canopyY) && canopyY > terrainY) {
            cruise = Math.max(cruise, Math.min(canopyY + 3.5D, terrainY + 14.5D));
        }
        return cruise;
    }

    @SubscribeEvent
    public static void onLivingFall(LivingFallEvent event) {
        LivingEntity entity = event.getEntity();
        if (entity.level().isClientSide) {
            return;
        }
        if (hasFullTanyaSet(entity) && (isFlying(entity) || getManaTicks(entity) > 0)) {
            event.setCanceled(true);
        }
    }

    private static String formatDuration(int ticks) {
        int totalSec = Math.max(0, (ticks + 19) / 20);
        int mins = totalSec / 60;
        int secs = totalSec % 60;
        if (mins > 0) {
            return String.format("%dm %02ds", mins, secs);
        }
        return secs + "s";
    }
}
