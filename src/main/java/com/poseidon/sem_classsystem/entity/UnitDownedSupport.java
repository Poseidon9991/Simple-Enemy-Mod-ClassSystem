package com.poseidon.sem_classsystem.entity;

import com.poseidon.sem_classsystem.SemClassSystem;
import com.poseidon.sem_classsystem.entity.ai.UnitMedicHealGoal;
import com.poseidon.sem_classsystem.faction.WeaponClass;
import com.poseidon.sem_classsystem.faction.WeaponClassSupport;
import com.poseidon.sem_classsystem.needs.UnitNeeds;
import com.poseidon.sem_classsystem.registry.SemcsRegistries;
import net.minecraft.ChatFormatting;
import net.minecraft.core.particles.DustParticleOptions;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.sounds.SoundSource;
import net.minecraft.world.damagesource.DamageSource;
import net.minecraft.world.damagesource.DamageTypes;
import net.minecraft.world.effect.MobEffectInstance;
import net.minecraft.world.effect.MobEffects;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.Pose;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.phys.AABB;
import net.minecraftforge.event.entity.living.LivingChangeTargetEvent;
import net.minecraftforge.event.entity.living.LivingDeathEvent;
import net.minecraftforge.event.entity.living.LivingEvent;
import net.minecraftforge.event.entity.living.LivingHurtEvent;
import net.minecraftforge.eventbus.api.EventPriority;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.fml.ModList;
import net.minecraftforge.fml.common.Mod;
import net.nekoyuni.SimpleEnemyMod.entity.unit.PmcUnitEntity;
import org.joml.Vector3f;

import javax.annotation.Nullable;
import java.lang.reflect.Method;
import java.util.UUID;

// Native Downed & Medic Revive system for owned PMC/BHQ units (no external mod required),
// plus zero-compile-dep reflection bridge for PlayerReviveMod so AI Medics revive downed players too.
@Mod.EventBusSubscriber(modid = SemClassSystem.MODID, bus = Mod.EventBusSubscriber.Bus.FORGE)
public final class UnitDownedSupport {

    public static final String NBT_DOWNED = "semcs_downed";
    private static final String NBT_BLEEDOUT_UNTIL = "semcs_downed_until";
    private static final String NBT_REVIVE_PROGRESS = "semcs_revive_prog";
    private static final String NBT_LAST_REVIVE_TICK = "semcs_last_revive_tick";

    public static final int BLEEDOUT_TICKS = 20 * 45;     // 45s bleed-out window
    private static final int REDOWN_GRACE_TICKS = 20 * 15; // prevent infinite re-down loops without healing
    private static final int REVIVE_POINTS_NEEDED = 60;    // 3 quick clicks or ~1.5s medic triage

    private static final DustParticleOptions BLOOD_DUST =
            new DustParticleOptions(new Vector3f(0.82F, 0.08F, 0.12F), 0.9F);

    // Optional PlayerReviveMod reflection cache
    private static volatile boolean prResolved = false;
    private static volatile boolean prAvailable = false;
    private static Method mPrGetBleeding;
    private static Method mPrIsBleeding;
    private static Method mPrRevive;

    private UnitDownedSupport() {}

    public static boolean isDowned(@Nullable Entity entity) {
        return entity instanceof PmcUnitEntity pmc && pmc.getPersistentData().getBoolean(NBT_DOWNED);
    }

    public static long remainingBleedoutTicks(PmcUnitEntity unit) {
        long until = unit.getPersistentData().getLong(NBT_BLEEDOUT_UNTIL);
        return Math.max(0L, until - unit.level().getGameTime());
    }

    // Pauses bleedout slightly while a Medic or player is actively reviving the unit
    public static void pauseBleedoutTick(PmcUnitEntity unit) {
        if (!isDowned(unit)) return;
        CompoundTag data = unit.getPersistentData();
        data.putLong(NBT_BLEEDOUT_UNTIL, data.getLong(NBT_BLEEDOUT_UNTIL) + 1L);
    }

    // Advances manual player revive progress (right-click interaction); returns 0..100 percent
    public static int advancePlayerRevive(PmcUnitEntity unit, Player reviver, int step) {
        if (!isDowned(unit)) return 100;
        CompoundTag data = unit.getPersistentData();
        data.putLong(NBT_BLEEDOUT_UNTIL, Math.max(data.getLong(NBT_BLEEDOUT_UNTIL),
                unit.level().getGameTime() + 60L));
        int prog = Math.min(REVIVE_POINTS_NEEDED, data.getInt(NBT_REVIVE_PROGRESS) + step);
        data.putInt(NBT_REVIVE_PROGRESS, prog);
        if (unit.level() instanceof ServerLevel sl) {
            sl.sendParticles(SemcsRegistries.MED_CROSS_PARTICLE.get(),
                    unit.getX(), unit.getY() + 0.7D, unit.getZ(),
                    2, 0.2D, 0.15D, 0.2D, 0.01D);
        }
        if (prog >= REVIVE_POINTS_NEEDED) {
            reviveUnit(unit, reviver, 0.55F);
            return 100;
        }
        return (int) Math.round(100.0D * prog / REVIVE_POINTS_NEEDED);
    }

    public static void reviveUnit(PmcUnitEntity unit, @Nullable LivingEntity reviver, float restoreFrac) {
        if (!unit.isAlive()) return;
        CompoundTag data = unit.getPersistentData();
        boolean wasDowned = data.getBoolean(NBT_DOWNED);
        data.remove(NBT_DOWNED);
        data.remove(NBT_BLEEDOUT_UNTIL);
        data.remove(NBT_REVIVE_PROGRESS);
        data.putLong(NBT_LAST_REVIVE_TICK, unit.level().getGameTime());

        float targetHp = Math.max(8.0F, unit.getMaxHealth() * restoreFrac);
        if (unit.getHealth() < targetHp) {
            unit.setHealth(Math.min(unit.getMaxHealth(), targetHp));
        }
        unit.setPose(Pose.STANDING);
        unit.addEffect(new MobEffectInstance(MobEffects.DAMAGE_RESISTANCE, 80, 1));
        unit.addEffect(new MobEffectInstance(MobEffects.REGENERATION, 100, 1));
        unit.removeEffect(MobEffects.MOVEMENT_SLOWDOWN);
        unit.removeEffect(MobEffects.WEAKNESS);
        UnitNeeds.addMorale(unit, 10);

        if (unit.level() instanceof ServerLevel sl) {
            sl.sendParticles(SemcsRegistries.MED_CROSS_PARTICLE.get(),
                    unit.getX(), unit.getY() + 1.0D, unit.getZ(),
                    8, 0.35D, 0.25D, 0.35D, 0.025D);
            sl.playSound(null, unit.blockPosition(),
                    SoundEvents.EXPERIENCE_ORB_PICKUP, SoundSource.NEUTRAL, 0.7F, 1.35F);
            if (wasDowned) {
                notifyOwner(sl, unit,
                        unit.getDisplayName().getString() + " revived"
                                + (reviver != null ? (" by " + reviver.getDisplayName().getString()) : "") + "!",
                        ChatFormatting.GREEN);
            }
        }
        UnitMedicHealGoal.playMedicVoice(unit, UnitMedicHealGoal.MedicVoiceKind.DONE);
    }

    @SubscribeEvent(priority = EventPriority.HIGH)
    public static void onUnitFatalDamage(LivingDeathEvent event) {
        if (!(event.getEntity() instanceof PmcUnitEntity pmc) || pmc.level().isClientSide()) return;
        if (pmc.getOwnerUUID() == null) return;
        if (isDowned(pmc)) return;

        DamageSource src = event.getSource();
        if (src.is(DamageTypes.GENERIC_KILL) || src.is(DamageTypes.FELL_OUT_OF_WORLD)) {
            return;
        }
        long now = pmc.level().getGameTime();
        long lastRevive = pmc.getPersistentData().getLong(NBT_LAST_REVIVE_TICK);
        if (lastRevive > 0L && (now - lastRevive) < REDOWN_GRACE_TICKS) {
            return;
        }

        // Convert fatal blow into Downed state instead of instant death
        event.setCanceled(true);
        if (pmc.isPassenger()) {
            pmc.stopRiding();
        }
        pmc.setHealth(2.0F);
        pmc.setTarget(null);
        pmc.getNavigation().stop();
        pmc.setPose(Pose.SWIMMING);
        CompoundTag data = pmc.getPersistentData();
        data.putBoolean(NBT_DOWNED, true);
        data.putLong(NBT_BLEEDOUT_UNTIL, now + BLEEDOUT_TICKS);
        data.putInt(NBT_REVIVE_PROGRESS, 0);

        UnitMedicHealGoal.playMedicVoice(pmc, UnitMedicHealGoal.MedicVoiceKind.CALL);
        if (pmc.level() instanceof ServerLevel sl) {
            notifyOwner(sl, pmc,
                    pmc.getDisplayName().getString() + " is DOWN! Bleeding out (45s) — Medics / Stim to revive!",
                    ChatFormatting.RED);
            alertNearbyMedics(sl, pmc);
        }
    }

    @SubscribeEvent
    public static void onDownedHurt(LivingHurtEvent event) {
        if (!(event.getEntity() instanceof PmcUnitEntity pmc) || pmc.level().isClientSide()) return;
        if (!isDowned(pmc)) return;
        DamageSource src = event.getSource();
        if (src.is(DamageTypes.GENERIC_KILL) || src.is(DamageTypes.FELL_OUT_OF_WORLD)) return;
        // Stray AoE / bullet grazes shouldn't insta-execute a downed soldier; heavy direct hits (>10) still can
        if (event.getAmount() < 10.0F) {
            event.setAmount(0.0F);
            event.setCanceled(true);
        } else {
            CompoundTag data = pmc.getPersistentData();
            data.remove(NBT_DOWNED);
            data.remove(NBT_BLEEDOUT_UNTIL);
            data.remove(NBT_REVIVE_PROGRESS);
        }
    }

    @SubscribeEvent
    public static void onDownedTick(LivingEvent.LivingTickEvent event) {
        if (!(event.getEntity() instanceof PmcUnitEntity pmc) || pmc.level().isClientSide()) return;
        if (!isDowned(pmc)) return;

        long now = pmc.level().getGameTime();
        long until = pmc.getPersistentData().getLong(NBT_BLEEDOUT_UNTIL);
        if (until <= now) {
            CompoundTag data = pmc.getPersistentData();
            data.remove(NBT_DOWNED);
            data.remove(NBT_BLEEDOUT_UNTIL);
            data.remove(NBT_REVIVE_PROGRESS);
            pmc.hurt(pmc.damageSources().genericKill(), Float.MAX_VALUE);
            return;
        }

        pmc.setTarget(null);
        pmc.getNavigation().stop();
        pmc.setPose(Pose.SWIMMING);
        if (pmc.getHealth() > 2.0F) {
            pmc.setHealth(2.0F);
        }
        pmc.setDeltaMovement(pmc.getDeltaMovement().multiply(0.25D, 1.0D, 0.25D));

        if ((pmc.tickCount % 12) == 0 && pmc.level() instanceof ServerLevel sl) {
            sl.sendParticles(BLOOD_DUST,
                    pmc.getX(), pmc.getY() + 0.25D, pmc.getZ(),
                    3, 0.25D, 0.08D, 0.25D, 0.01D);
        }
        if ((pmc.tickCount % 220) == 0) {
            UnitMedicHealGoal.playMedicVoice(pmc, UnitMedicHealGoal.MedicVoiceKind.CALL);
        }
    }

    @SubscribeEvent
    public static void onTargetChange(LivingChangeTargetEvent event) {
        // Downed units cannot acquire targets; enemies ignore already-downed units in favor of live threats
        if (isDowned(event.getEntity())) {
            event.setNewTarget(null);
            return;
        }
        if (isDowned(event.getNewTarget())) {
            event.setNewTarget(null);
        }
    }

    private static void alertNearbyMedics(ServerLevel sl, PmcUnitEntity downed) {
        UUID owner = downed.getOwnerUUID();
        if (owner == null) return;
        AABB box = downed.getBoundingBox().inflate(48.0D, 16.0D, 48.0D);
        for (PmcUnitEntity ally : sl.getEntitiesOfClass(PmcUnitEntity.class, box,
                m -> m.isAlive() && m != downed && !isDowned(m) && !m.isPassenger()
                        && owner.equals(m.getOwnerUUID())
                        && WeaponClassSupport.get(m) == WeaponClass.MEDIC)) {
            ally.setTarget(null);
        }
    }

    private static void notifyOwner(ServerLevel sl, PmcUnitEntity unit, String msg, ChatFormatting color) {
        UUID owner = unit.getOwnerUUID();
        if (owner == null) return;
        ServerPlayer player = sl.getServer().getPlayerList().getPlayer(owner);
        if (player != null) {
            player.displayClientMessage(Component.literal(msg).withStyle(color), true);
        }
    }

    // ---- Optional PlayerReviveMod reflective support -----------------------

    private static boolean playerReviveAvailable() {
        if (prResolved) return prAvailable;
        synchronized (UnitDownedSupport.class) {
            if (prResolved) return prAvailable;
            prResolved = true;
            if (ModList.get() == null || !ModList.get().isLoaded("playerrevive")) return false;
            try {
                Class<?> srvCls = Class.forName("team.creative.playerrevive.server.PlayerReviveServer");
                Class<?> bleedCls = Class.forName("team.creative.playerrevive.api.IBleeding");
                mPrGetBleeding = srvCls.getMethod("getBleeding", Player.class);
                mPrIsBleeding = bleedCls.getMethod("isBleeding");
                mPrRevive = srvCls.getMethod("revive", Player.class);
                prAvailable = true;
            } catch (Throwable ignored) {
                prAvailable = false;
            }
            return prAvailable;
        }
    }

    public static boolean isPlayerBleeding(@Nullable Player player) {
        if (player == null || !playerReviveAvailable()) return false;
        try {
            Object b = mPrGetBleeding.invoke(null, player);
            return b != null && Boolean.TRUE.equals(mPrIsBleeding.invoke(b));
        } catch (Throwable ignored) {
            return false;
        }
    }

    public static boolean tryReviveBleedingPlayer(Player player) {
        if (!isPlayerBleeding(player)) return false;
        try {
            mPrRevive.invoke(null, player);
            return true;
        } catch (Throwable ignored) {
            return false;
        }
    }
}
