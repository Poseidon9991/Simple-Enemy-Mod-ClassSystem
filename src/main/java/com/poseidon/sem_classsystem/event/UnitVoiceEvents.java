package com.poseidon.sem_classsystem.event;

import com.poseidon.sem_classsystem.SemClassSystem;
import com.poseidon.sem_classsystem.entity.TerroristUnitEntity;
import com.poseidon.sem_classsystem.entity.VdfUnitEntity;
import com.poseidon.sem_classsystem.faction.UnitClass;
import com.poseidon.sem_classsystem.faction.WeaponClass;
import com.poseidon.sem_classsystem.faction.WeaponClassSupport;
import com.poseidon.sem_classsystem.registry.SemcsRegistries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.sounds.SoundEvent;
import net.minecraft.sounds.SoundSource;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.player.Player;
import net.minecraftforge.event.entity.living.LivingChangeTargetEvent;
import net.minecraftforge.event.entity.living.LivingDeathEvent;
import net.minecraftforge.event.entity.player.PlayerInteractEvent;
import net.minecraftforge.eventbus.api.EventPriority;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.fml.common.Mod;
import net.nekoyuni.SimpleEnemyMod.entity.unit.AbstractUnit;
import net.nekoyuni.SimpleEnemyMod.entity.unit.PmcUnitEntity;

import javax.annotation.Nullable;
import java.util.List;

/**
 * Handles Unit <-> Unit, Unit <-> Enemy, and Unit <-> Player tactical voice
 * interactions with per-entity and squad-wide cooldowns to avoid chatter spam.
 */
@Mod.EventBusSubscriber(modid = SemClassSystem.MODID, bus = Mod.EventBusSubscriber.Bus.FORGE)
public final class UnitVoiceEvents {

    public enum VoiceKind {
        BACKUP_CALL,
        BACKUP_REPLY,
        KILL_CONFIRM,
        CONTACT,
        ENEMY_TAUNT,
        ORDER_ACK,
        GREET
    }

    private static final String TAG_VOICE_CD = "semcs_interact_voice_cd";

    private static long lastGlobalContactTick = -9999L;
    private static long lastGlobalTauntTick = -9999L;

    private UnitVoiceEvents() {
    }

    public static void playVoice(LivingEntity speaker, VoiceKind kind) {
        if (speaker == null || !speaker.isAlive() || speaker.level().isClientSide()) {
            return;
        }
        CompoundTag data = speaker.getPersistentData();
        long now = speaker.level().getGameTime();
        if (data.getLong(TAG_VOICE_CD) > now) {
            return;
        }
        long cd = switch (kind) {
            case ORDER_ACK, GREET -> 120L;
            case KILL_CONFIRM -> 240L;
            default -> 280L;
        };
        data.putLong(TAG_VOICE_CD, now + cd);

        SoundEvent sound = resolveSound(speaker, kind);
        if (sound != null) {
            float pitch = 0.96F + speaker.getRandom().nextFloat() * 0.08F;
            speaker.level().playSound(null, speaker.blockPosition(), sound,
                    SoundSource.NEUTRAL, 1.0F, pitch);
        }
    }

    public static void playSquadAck(List<? extends LivingEntity> units) {
        if (units == null || units.isEmpty()) {
            return;
        }
        for (LivingEntity u : units) {
            if (u != null && u.isAlive()) {
                playVoice(u, VoiceKind.ORDER_ACK);
                return;
            }
        }
    }

    @Nullable
    private static SoundEvent resolveSound(LivingEntity speaker, VoiceKind kind) {
        UnitClass faction = UnitClass.of(speaker);
        if (kind == VoiceKind.ENEMY_TAUNT) {
            return SemcsRegistries.VOICE_TERRORIST_ENEMY_TAUNT.get();
        }
        if (faction == UnitClass.BHQ_UNIT) {
            return switch (kind) {
                case BACKUP_CALL -> SemcsRegistries.VOICE_BHQ_BACKUP_CALL.get();
                case BACKUP_REPLY -> SemcsRegistries.VOICE_BHQ_BACKUP_REPLY.get();
                case KILL_CONFIRM -> SemcsRegistries.VOICE_BHQ_KILL_CONFIRM.get();
                case CONTACT -> SemcsRegistries.VOICE_BHQ_CONTACT.get();
                case ORDER_ACK -> SemcsRegistries.VOICE_BHQ_ORDER_ACK.get();
                case GREET -> SemcsRegistries.VOICE_BHQ_GREET.get();
                default -> null;
            };
        }
        if (faction == UnitClass.TERRORIST_UNIT) {
            return switch (kind) {
                case BACKUP_CALL -> SemcsRegistries.VOICE_TERRORIST_MEDIC_CALL.get();
                case CONTACT -> SemcsRegistries.VOICE_TERRORIST_ENEMY_TAUNT.get();
                default -> null;
            };
        }
        return switch (kind) {
            case BACKUP_CALL -> SemcsRegistries.VOICE_PMC_BACKUP_CALL.get();
            case BACKUP_REPLY -> SemcsRegistries.VOICE_PMC_BACKUP_REPLY.get();
            case KILL_CONFIRM -> SemcsRegistries.VOICE_PMC_KILL_CONFIRM.get();
            case CONTACT -> SemcsRegistries.VOICE_PMC_CONTACT.get();
            case ORDER_ACK -> SemcsRegistries.VOICE_PMC_ORDER_ACK.get();
            case GREET -> SemcsRegistries.VOICE_PMC_GREET.get();
            default -> null;
        };
    }

    @SubscribeEvent
    public static void onTargetChange(LivingChangeTargetEvent event) {
        LivingEntity entity = event.getEntity();
        LivingEntity newTarget = event.getNewTarget();
        if (entity.level().isClientSide() || newTarget == null || !newTarget.isAlive()) {
            return;
        }
        if (!(entity instanceof AbstractUnit) && !(entity instanceof VdfUnitEntity)) {
            return;
        }
        long now = entity.level().getGameTime();

        if (entity instanceof TerroristUnitEntity) {
            if (now - lastGlobalTauntTick >= 360L) {
                lastGlobalTauntTick = now;
                playVoice(entity, VoiceKind.ENEMY_TAUNT);
            }
            return;
        }

        if (entity instanceof PmcUnitEntity pmc && pmc.getTarget() == null) {
            if (now - lastGlobalContactTick >= 260L) {
                lastGlobalContactTick = now;
                playVoice(pmc, VoiceKind.CONTACT);
            }
        }
    }

    @SubscribeEvent
    public static void onLivingDeath(LivingDeathEvent event) {
        if (event.getEntity().level().isClientSide()) {
            return;
        }
        if (!(event.getSource().getEntity() instanceof PmcUnitEntity killer) || !killer.isAlive()) {
            return;
        }
        boolean hasWitness = !killer.level().getEntitiesOfClass(
                LivingEntity.class,
                killer.getBoundingBox().inflate(22.0D),
                e -> e != killer && e.isAlive() && (e instanceof Player || e instanceof AbstractUnit)).isEmpty();
        if (hasWitness) {
            playVoice(killer, VoiceKind.KILL_CONFIRM);
        }
    }

    @SubscribeEvent(priority = EventPriority.LOW)
    public static void onEntityInteract(PlayerInteractEvent.EntityInteract event) {
        if (event.isCanceled() || event.getHand() != InteractionHand.MAIN_HAND) {
            return;
        }
        Player player = event.getEntity();
        if (player == null || !player.getMainHandItem().isEmpty() || event.getLevel().isClientSide()) {
            return;
        }
        if (!(event.getTarget() instanceof PmcUnitEntity unit) || !unit.isAlive() || !unit.isOwnedBy(player)) {
            return;
        }
        // Let MedicInteractEvents handle injured players talking to Medics
        if (WeaponClassSupport.get(unit) == WeaponClass.MEDIC
                && player.getHealth() < player.getMaxHealth() - 0.5F) {
            return;
        }
        playVoice(unit, VoiceKind.GREET);
    }
}
