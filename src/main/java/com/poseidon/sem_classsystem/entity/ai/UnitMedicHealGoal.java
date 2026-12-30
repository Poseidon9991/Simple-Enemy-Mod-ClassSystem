package com.poseidon.sem_classsystem.entity.ai;

import com.poseidon.sem_classsystem.entity.UnitCrewPresentation;
import com.poseidon.sem_classsystem.entity.UnitDownedSupport;
import com.poseidon.sem_classsystem.entity.VdfUnitEntity;
import com.poseidon.sem_classsystem.event.UnitMarkerTracker;
import com.poseidon.sem_classsystem.faction.UnitClass;
import com.poseidon.sem_classsystem.faction.WeaponClass;
import com.poseidon.sem_classsystem.faction.WeaponClassSupport;
import com.poseidon.sem_classsystem.needs.UnitNeeds;
import com.poseidon.sem_classsystem.registry.SemcsRegistries;
import net.minecraft.core.particles.DustParticleOptions;
import net.minecraft.core.particles.ItemParticleOption;
import net.minecraft.core.particles.ParticleTypes;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.sounds.SoundEvent;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.sounds.SoundSource;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.effect.MobEffectInstance;
import net.minecraft.world.effect.MobEffects;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.PathfinderMob;
import net.minecraft.world.entity.ai.goal.Goal;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.ItemStack;
import net.minecraftforge.common.capabilities.ForgeCapabilities;
import net.minecraftforge.items.IItemHandlerModifiable;
import net.nekoyuni.SimpleEnemyMod.entity.unit.AbstractUnit;
import net.nekoyuni.SimpleEnemyMod.entity.unit.PmcUnitEntity;
import org.joml.Vector3f;

import javax.annotation.Nullable;
import java.util.EnumSet;
import java.util.List;
import java.util.UUID;

/**
 * Interactive Medic class behaviour:
 * - Responds to wounded allies, injured friendly/owner players, urgent [J] callouts,
 *   or self-triage (< 45% HP).
 * - Sprints in, announces arrival, kneels alongside the patient (pausing/crouching allied
 *   soldiers for two-man triage), deploys smoke cover if under active hostile fire,
 *   renders custom med_cross + gauze VFX + live player HUD bar, then stabilizes with
 *   10 HP, Regen II, status cleansing, and critical trauma buffs.
 */
public class UnitMedicHealGoal extends Goal {

    public enum MedicVoiceKind {
        CALL,
        INCOMING,
        DONE
    }

    private static final double SCAN_RANGE = 28.0D;
    private static final double URGENT_RANGE_SQR = 36.0D * 36.0D;
    private static final double HEAL_RANGE_SQR = 3.2D * 3.2D;
    private static final double SMOKE_THREAT_RANGE = 22.0D;
    private static final double SMOKE_DROP_DIST_SQR = 36.0D; // 6 blocks
    private static final int TREAT_DURATION_TICKS = 30;      // 1.5s interactive kneeling treatment
    private static final int RESCAN_TICKS = 10;
    private static final int FIELD_TRIAGE_COOLDOWN = 160;    // 8s fallback cooldown when out of kits
    private static final int SMOKE_COOLDOWN_TICKS = 500;     // 25s smoke grenade cooldown

    private static final String TAG_REQ_UUID = "semcs_medic_req_uuid";
    private static final String TAG_REQ_UNTIL = "semcs_medic_req_until";
    private static final String TAG_VOICE_CD = "semcs_medic_voice_cd";

    private static final DustParticleOptions GAUZE_DUST =
            new DustParticleOptions(new Vector3f(0.95F, 0.97F, 0.99F), 0.75F);
    private static final DustParticleOptions STABILIZE_RED =
            new DustParticleOptions(new Vector3f(0.92F, 0.16F, 0.22F), 0.95F);

    private final PathfinderMob mob;
    private LivingEntity patient;
    private PathfinderMob crouchedPatient;
    private int treatTicks = 0;
    private int scanCooldown = 0;
    private int repathTicks = 0;
    private int fallbackCooldown = 0;
    private int smokeCooldown = 0;
    private int smokeTrailTicks = 0;
    private boolean swappedEmptyOffhand = false;
    private boolean kneelingForTriage = false;

    public UnitMedicHealGoal(PathfinderMob mob) {
        this.mob = mob;
        this.setFlags(EnumSet.of(Flag.MOVE, Flag.LOOK));
    }

    public static void requestUrgentTreat(PathfinderMob medic, Player player) {
        CompoundTag data = medic.getPersistentData();
        data.putUUID(TAG_REQ_UUID, player.getUUID());
        data.putLong(TAG_REQ_UNTIL, medic.level().getGameTime() + 240L);
    }

    public static void playMedicVoice(LivingEntity speaker, MedicVoiceKind kind) {
        if (speaker == null || !speaker.isAlive() || speaker.level().isClientSide()) {
            return;
        }
        CompoundTag data = speaker.getPersistentData();
        long now = speaker.level().getGameTime();
        if (data.getLong(TAG_VOICE_CD) > now) {
            return;
        }
        long cd = (kind == MedicVoiceKind.DONE) ? 100L : 160L;
        data.putLong(TAG_VOICE_CD, now + cd);

        SoundEvent event = resolveVoiceSound(speaker, kind);
        if (event != null) {
            speaker.level().playSound(null, speaker.blockPosition(), event,
                    SoundSource.NEUTRAL, 1.0F, 1.0F);
        }
    }

    @Nullable
    private static SoundEvent resolveVoiceSound(LivingEntity speaker, MedicVoiceKind kind) {
        UnitClass faction = UnitClass.of(speaker);
        if (faction == UnitClass.BHQ_UNIT) {
            return switch (kind) {
                case CALL -> SemcsRegistries.VOICE_BHQ_MEDIC_CALL.get();
                case INCOMING -> SemcsRegistries.VOICE_BHQ_MEDIC_INCOMING.get();
                case DONE -> SemcsRegistries.VOICE_BHQ_MEDIC_DONE.get();
            };
        }
        if (faction == UnitClass.TERRORIST_UNIT) {
            return switch (kind) {
                case CALL -> SemcsRegistries.VOICE_TERRORIST_MEDIC_CALL.get();
                case INCOMING -> SemcsRegistries.VOICE_TERRORIST_MEDIC_INCOMING.get();
                case DONE -> SemcsRegistries.VOICE_TERRORIST_MEDIC_DONE.get();
            };
        }
        return switch (kind) {
            case CALL -> SemcsRegistries.VOICE_PMC_MEDIC_CALL.get();
            case INCOMING -> SemcsRegistries.VOICE_PMC_MEDIC_INCOMING.get();
            case DONE -> SemcsRegistries.VOICE_PMC_MEDIC_DONE.get();
        };
    }

    private boolean hasActiveUrgentRequest() {
        CompoundTag data = this.mob.getPersistentData();
        return data.hasUUID(TAG_REQ_UUID)
                && data.getLong(TAG_REQ_UNTIL) >= this.mob.level().getGameTime();
    }

    private void clearUrgentRequest() {
        CompoundTag data = this.mob.getPersistentData();
        data.remove(TAG_REQ_UUID);
        data.remove(TAG_REQ_UNTIL);
    }

    @Override
    public boolean canUse() {
        if (this.fallbackCooldown > 0) {
            this.fallbackCooldown--;
        }
        if (this.smokeCooldown > 0) {
            this.smokeCooldown--;
        }
        if (this.mob.isPassenger() || UnitCrewPresentation.shouldHideHeldWeapon(this.mob)
                || UnitDownedSupport.isDowned(this.mob)
                || WeaponClassSupport.get(this.mob) != WeaponClass.MEDIC
                || !this.mob.isAlive()
                || !canPerformTriage()) {
            return false;
        }
        boolean urgent = hasActiveUrgentRequest();
        if (!urgent) {
            if (this.scanCooldown > 0) {
                this.scanCooldown--;
                return false;
            }
            this.scanCooldown = RESCAN_TICKS;
        }
        this.patient = findPatient();
        return this.patient != null;
    }

    @Override
    public boolean canContinueToUse() {
        if (this.patient == null || !this.patient.isAlive()
                || !this.mob.isAlive()
                || this.mob.isPassenger()
                || UnitCrewPresentation.shouldHideHeldWeapon(this.mob)
                || !canPerformTriage()) {
            return false;
        }
        if (this.patient != this.mob) {
            boolean downed = UnitDownedSupport.isDowned(this.patient)
                    || (this.patient instanceof Player pl && UnitDownedSupport.isPlayerBleeding(pl));
            double maxRangeSqr = downed ? (48.0D * 48.0D)
                    : (hasActiveUrgentRequest() ? URGENT_RANGE_SQR : SCAN_RANGE * SCAN_RANGE);
            if (this.mob.distanceToSqr(this.patient) >= maxRangeSqr) {
                return false;
            }
            if (downed) return true;
        }
        return this.patient.getHealth() < this.patient.getMaxHealth() - 0.25F;
    }

    @Override
    public boolean isInterruptable() {
        return false;
    }

    @Override
    public void start() {
        this.treatTicks = 0;
        this.repathTicks = 0;
        this.smokeTrailTicks = 0;
        if (this.patient != null && this.patient != this.mob) {
            this.mob.getNavigation().moveTo(this.patient, 1.35D);
            if (this.patient instanceof Player p) {
                playMedicVoice(this.mob, MedicVoiceKind.INCOMING);
                p.displayClientMessage(Component.translatable(
                        "message.sem_classsystem.medic_approaching",
                        this.mob.getName().getString()), true);
            } else {
                playMedicVoice(this.patient, MedicVoiceKind.CALL);
                playMedicVoice(this.mob, MedicVoiceKind.INCOMING);
            }
        }
    }

    @Override
    public void stop() {
        endTriagePose();
        this.mob.getNavigation().stop();
        this.patient = null;
        this.treatTicks = 0;
        this.smokeTrailTicks = 0;
    }

    @Override
    public void tick() {
        if (this.smokeCooldown > 0) {
            this.smokeCooldown--;
        }
        if (this.patient == null || !this.patient.isAlive()) {
            return;
        }
        if (this.patient != this.mob) {
            this.mob.getLookControl().setLookAt(this.patient, 35.0F, 35.0F);
            double distSqr = this.mob.distanceToSqr(this.patient);
            if (distSqr > HEAL_RANGE_SQR) {
                endTriagePose();
                if (--this.repathTicks <= 0 || this.mob.getNavigation().isDone()) {
                    this.repathTicks = 8;
                    this.mob.getNavigation().moveTo(this.patient, 1.35D);
                }
                return;
            }
        }

        // In treatment range: stop, kneel, and perform interactive two-man triage.
        this.mob.getNavigation().stop();
        beginTriagePose();

        this.treatTicks++;
        if (this.patient instanceof PmcUnitEntity downedPmc && UnitDownedSupport.isDowned(downedPmc)) {
            UnitDownedSupport.pauseBleedoutTick(downedPmc);
        }
        if (this.treatTicks == 1) {
            tryDeployTacticalSmoke();
        }
        if (this.smokeTrailTicks > 0) {
            this.smokeTrailTicks--;
            if (this.smokeTrailTicks % 5 == 0) {
                emitSmokeWisp();
            }
        }

        if (this.patient instanceof Player p && (this.treatTicks == 1 || this.treatTicks % 5 == 0)) {
            int pct = Math.min(100, (this.treatTicks * 100) / TREAT_DURATION_TICKS);
            String bar = buildProgressBar(pct);
            p.displayClientMessage(Component.translatable(
                    "message.sem_classsystem.medic_treating", bar, pct), true);
        }

        if (this.treatTicks % 6 == 1) {
            this.mob.swing(InteractionHand.MAIN_HAND);
            SoundEvent stepSound = (this.treatTicks % 12 == 1)
                    ? SoundEvents.WOOL_PLACE
                    : SoundEvents.ARMOR_EQUIP_LEATHER;
            this.mob.playSound(stepSound, 0.72F, 1.02F + this.mob.getRandom().nextFloat() * 0.2F);
            if (this.mob.level() instanceof ServerLevel serverLevel) {
                double mx = (this.mob.getX() + this.patient.getX()) * 0.5D;
                double my = this.patient.getY() + this.patient.getBbHeight() * 0.55D;
                double mz = (this.mob.getZ() + this.patient.getZ()) * 0.5D;
                ItemStack icon = new ItemStack(SemcsRegistries.IFAK_POUCH.get());
                serverLevel.sendParticles(
                        new ItemParticleOption(ParticleTypes.ITEM, icon),
                        mx, my, mz, 2, 0.14D, 0.10D, 0.14D, 0.02D);
                serverLevel.sendParticles(
                        GAUZE_DUST,
                        mx, my + 0.08D, mz, 3, 0.18D, 0.12D, 0.18D, 0.01D);
                serverLevel.sendParticles(
                        SemcsRegistries.MED_CROSS_PARTICLE.get(),
                        mx, my + 0.35D, mz, 2, 0.20D, 0.15D, 0.20D, 0.015D);
            }
        }

        if (this.treatTicks >= TREAT_DURATION_TICKS) {
            this.treatTicks = 0;
            performHeal(this.patient);
        }
    }

    private void beginTriagePose() {
        if (!this.kneelingForTriage) {
            this.kneelingForTriage = true;
            this.mob.setShiftKeyDown(true);
        }
        if (this.mob.getItemBySlot(EquipmentSlot.OFFHAND).isEmpty()) {
            this.swappedEmptyOffhand = true;
            this.mob.setItemSlot(EquipmentSlot.OFFHAND, new ItemStack(SemcsRegistries.IFAK_POUCH.get()));
        }
        if (!this.mob.isUsingItem()) {
            this.mob.startUsingItem(InteractionHand.OFF_HAND);
        }
        if (this.patient != null && this.patient != this.mob
                && this.patient instanceof PathfinderMob allyMob
                && (allyMob instanceof AbstractUnit || allyMob instanceof VdfUnitEntity)) {
            allyMob.getNavigation().stop();
            allyMob.getLookControl().setLookAt(this.mob, 30.0F, 30.0F);
            allyMob.setShiftKeyDown(true);
            this.crouchedPatient = allyMob;
        }
    }

    private void endTriagePose() {
        if (this.crouchedPatient != null) {
            this.crouchedPatient.setShiftKeyDown(false);
            this.crouchedPatient = null;
        }
        if (this.mob.isUsingItem()) {
            this.mob.stopUsingItem();
        }
        if (this.swappedEmptyOffhand) {
            this.mob.setItemSlot(EquipmentSlot.OFFHAND, ItemStack.EMPTY);
            this.swappedEmptyOffhand = false;
        }
        if (this.kneelingForTriage) {
            this.mob.setShiftKeyDown(false);
            this.kneelingForTriage = false;
        }
    }

    private void tryDeployTacticalSmoke() {
        if (this.smokeCooldown > 0 || !(this.mob.level() instanceof ServerLevel serverLevel)) {
            return;
        }
        List<Mob> threats = serverLevel.getEntitiesOfClass(
                Mob.class,
                this.mob.getBoundingBox().inflate(SMOKE_THREAT_RANGE),
                m -> m.isAlive() && m != this.mob && m != this.patient
                        && (m.getTarget() == this.mob || m.getTarget() == this.patient));
        if (threats.isEmpty()) {
            return;
        }

        this.smokeCooldown = SMOKE_COOLDOWN_TICKS;
        this.smokeTrailTicks = 40;
        double mx = (this.mob.getX() + this.patient.getX()) * 0.5D;
        double my = this.mob.getY() + 0.35D;
        double mz = (this.mob.getZ() + this.patient.getZ()) * 0.5D;

        serverLevel.playSound(null, this.mob.blockPosition(),
                SoundEvents.GENERIC_EXPLODE, SoundSource.NEUTRAL, 0.22F, 1.85F);
        serverLevel.playSound(null, this.mob.blockPosition(),
                SoundEvents.FIRE_EXTINGUISH, SoundSource.NEUTRAL, 0.80F, 0.75F);
        serverLevel.sendParticles(ParticleTypes.CAMPFIRE_COSY_SMOKE,
                mx, my, mz, 24, 1.35D, 0.45D, 1.35D, 0.018D);
        serverLevel.sendParticles(ParticleTypes.POOF,
                mx, my + 0.25D, mz, 12, 1.05D, 0.35D, 1.05D, 0.025D);
        com.poseidon.sem_classsystem.world.SmokeVision.registerCloud(
                serverLevel, "medic:" + this.mob.getId(),
                new net.minecraft.world.phys.Vec3(mx, my + 0.85D, mz), 5.5D, 160);

        for (Mob enemy : threats) {
            if (!com.poseidon.sem_classsystem.world.SmokeVision.hasThermalSight(enemy)
                    && enemy.distanceToSqr(this.mob) > SMOKE_DROP_DIST_SQR) {
                enemy.setTarget(null);
            }
        }
    }

    private void emitSmokeWisp() {
        if (this.patient == null || !(this.mob.level() instanceof ServerLevel serverLevel)) {
            return;
        }
        double mx = (this.mob.getX() + this.patient.getX()) * 0.5D;
        double my = this.mob.getY() + 0.3D;
        double mz = (this.mob.getZ() + this.patient.getZ()) * 0.5D;
        serverLevel.sendParticles(ParticleTypes.CAMPFIRE_COSY_SMOKE,
                mx, my, mz, 4, 1.1D, 0.25D, 1.1D, 0.01D);
    }

    private void performHeal(LivingEntity patient) {
        if (!consumeMedicalKit()) {
            return;
        }
        if (patient instanceof PmcUnitEntity downedPmc && UnitDownedSupport.isDowned(downedPmc)) {
            UnitDownedSupport.reviveUnit(downedPmc, this.mob, 0.75F);
            playMedicVoice(this.mob, MedicVoiceKind.DONE);
            return;
        }
        if (patient instanceof Player bleedingPlayer && UnitDownedSupport.isPlayerBleeding(bleedingPlayer)) {
            UnitDownedSupport.tryReviveBleedingPlayer(bleedingPlayer);
        }
        boolean wasCritical = patient.getHealth() < patient.getMaxHealth() * 0.35F;

        patient.heal(10.0F);
        patient.addEffect(new MobEffectInstance(MobEffects.REGENERATION, 100, 1));
        patient.removeEffect(MobEffects.POISON);
        patient.removeEffect(MobEffects.WITHER);
        patient.removeEffect(MobEffects.WEAKNESS);
        patient.removeEffect(MobEffects.MOVEMENT_SLOWDOWN);
        patient.removeEffect(MobEffects.BLINDNESS);
        patient.removeEffect(MobEffects.DARKNESS);
        patient.removeEffect(MobEffects.HUNGER);

        if (wasCritical) {
            patient.addEffect(new MobEffectInstance(MobEffects.DAMAGE_RESISTANCE, 80, 0));
            patient.addEffect(new MobEffectInstance(MobEffects.ABSORPTION, 120, 0));
        }
        if (patient instanceof PmcUnitEntity pmc) {
            UnitNeeds.addMorale(pmc, wasCritical ? 12 : 6);
            UnitNeeds.sustain(pmc);
        }
        if (patient instanceof Player p) {
            if (hasActiveUrgentRequest()) {
                clearUrgentRequest();
            }
            p.displayClientMessage(Component.translatable(wasCritical
                    ? "message.sem_classsystem.medic_done_player_crit"
                    : "message.sem_classsystem.medic_done_player"), true);
        }

        if (patient.level() instanceof ServerLevel serverLevel) {
            double px = patient.getX();
            double py = patient.getY() + patient.getBbHeight() + 0.15D;
            double pz = patient.getZ();
            serverLevel.sendParticles(SemcsRegistries.MED_CROSS_PARTICLE.get(),
                    px, py, pz, 6, 0.35D, 0.25D, 0.35D, 0.025D);
            serverLevel.sendParticles(STABILIZE_RED,
                    px, py - 0.35D, pz, 5, 0.28D, 0.25D, 0.28D, 0.02D);
        }
        patient.level().playSound(null, patient.blockPosition(),
                SoundEvents.ARMOR_EQUIP_LEATHER, SoundSource.NEUTRAL, 0.85F, 1.15F);
        patient.level().playSound(null, patient.blockPosition(),
                SoundEvents.EXPERIENCE_ORB_PICKUP, SoundSource.NEUTRAL, 0.45F, 1.45F);
        playMedicVoice(this.mob, MedicVoiceKind.DONE);
    }

    private static String buildProgressBar(int pct) {
        int filled = Math.max(0, Math.min(10, pct / 10));
        return "\u2588".repeat(filled) + "\u2591".repeat(10 - filled);
    }

    // Consumes one medical supply dose (inventory item/IFAK -> NBT charge -> field-triage cooldown).
    private boolean consumeMedicalKit() {
        var cap = this.mob.getCapability(ForgeCapabilities.ITEM_HANDLER);
        if (cap.isPresent() && cap.orElse(null) instanceof IItemHandlerModifiable handler) {
            for (int slot = 6; slot < handler.getSlots(); slot++) {
                ItemStack stack = handler.getStackInSlot(slot);
                if (!stack.isEmpty() && isUsableMedSupply(stack)) {
                    if (stack.isDamageableItem()) {
                        int nextDmg = stack.getDamageValue() + 1;
                        if (nextDmg >= stack.getMaxDamage()) {
                            handler.setStackInSlot(slot, ItemStack.EMPTY);
                        } else {
                            stack.setDamageValue(nextDmg);
                            handler.setStackInSlot(slot, stack);
                        }
                    } else {
                        stack.shrink(1);
                        handler.setStackInSlot(slot, stack.isEmpty() ? ItemStack.EMPTY : stack);
                    }
                    return true;
                }
            }
        }
        CompoundTag data = this.mob.getPersistentData();
        int charges = data.getInt("semcs_medic_charges");
        if (charges > 0) {
            data.putInt("semcs_medic_charges", charges - 1);
            return true;
        }
        if (this.fallbackCooldown <= 0) {
            this.fallbackCooldown = FIELD_TRIAGE_COOLDOWN;
            return true;
        }
        return false;
    }

    private boolean canPerformTriage() {
        if (hasMedicalSupplies()) {
            return true;
        }
        if (this.mob.getPersistentData().getInt("semcs_medic_charges") > 0) {
            return true;
        }
        return this.fallbackCooldown <= 0;
    }

    private boolean hasMedicalSupplies() {
        var cap = this.mob.getCapability(ForgeCapabilities.ITEM_HANDLER);
        if (!cap.isPresent() || !(cap.orElse(null) instanceof IItemHandlerModifiable handler)) {
            return false;
        }
        for (int slot = 6; slot < handler.getSlots(); slot++) {
            ItemStack stack = handler.getStackInSlot(slot);
            if (!stack.isEmpty() && isUsableMedSupply(stack)) {
                return true;
            }
        }
        return false;
    }

    private static boolean isUsableMedSupply(ItemStack stack) {
        return stack.is(SemcsRegistries.IFAK_POUCH.get()) || UnitMarkerTracker.isMedicalItem(stack);
    }

    @Nullable
    private LivingEntity findPatient() {
        UnitClass myFaction = UnitClass.of(this.mob);
        UUID owner = this.mob instanceof PmcUnitEntity pmc ? pmc.getOwnerUUID() : null;
        boolean isVdf = this.mob instanceof VdfUnitEntity;

        // 0. Top priority: Downed owned PMC/BHQ squadmates or PlayerRevive bleeding owner/teammate within 48m
        if (owner != null) {
            Player ownerPlayer = this.mob.level().getPlayerByUUID(owner);
            if (ownerPlayer != null && ownerPlayer.isAlive() && !ownerPlayer.isSpectator()
                    && UnitDownedSupport.isPlayerBleeding(ownerPlayer)
                    && this.mob.distanceToSqr(ownerPlayer) <= 48.0D * 48.0D) {
                return ownerPlayer;
            }
            LivingEntity nearestDowned = null;
            double bestDownedSq = 48.0D * 48.0D;
            for (PmcUnitEntity ally : this.mob.level().getEntitiesOfClass(
                    PmcUnitEntity.class, this.mob.getBoundingBox().inflate(48.0D, 16.0D, 48.0D),
                    a -> a != this.mob && a.isAlive() && UnitDownedSupport.isDowned(a)
                            && owner.equals(a.getOwnerUUID()))) {
                double dSq = this.mob.distanceToSqr(ally);
                if (dSq < bestDownedSq) {
                    bestDownedSq = dSq;
                    nearestDowned = ally;
                }
            }
            if (nearestDowned != null) {
                return nearestDowned;
            }
        }

        // 1. Honor explicit [J] or click-request from an injured player
        if (hasActiveUrgentRequest()) {
            UUID reqId = this.mob.getPersistentData().getUUID(TAG_REQ_UUID);
            Player reqPlayer = this.mob.level().getPlayerByUUID(reqId);
            if (reqPlayer != null && reqPlayer.isAlive()
                    && !reqPlayer.isSpectator()
                    && reqPlayer.getHealth() < reqPlayer.getMaxHealth() - 0.5F
                    && this.mob.distanceToSqr(reqPlayer) <= URGENT_RANGE_SQR) {
                return reqPlayer;
            }
            clearUrgentRequest();
        }

        // 2. Scan nearby injured allies + eligible players
        List<LivingEntity> allies = this.mob.level().getEntitiesOfClass(
                LivingEntity.class,
                this.mob.getBoundingBox().inflate(SCAN_RANGE),
                e -> {
                    if (e == this.mob || !e.isAlive()) {
                        return false;
                    }
                    if (e.getHealth() >= e.getMaxHealth() - 0.5F) {
                        return false;
                    }
                    if (e instanceof Player p) {
                        if (p.isSpectator() || p.isCreative()) {
                            return false;
                        }
                        if (isVdf) {
                            return true;
                        }
                        return owner != null && owner.equals(p.getUUID());
                    }
                    if (owner != null && e instanceof PmcUnitEntity pmc && owner.equals(pmc.getOwnerUUID())) {
                        return true;
                    }
                    if (!(e instanceof AbstractUnit) && !(e instanceof VdfUnitEntity)) {
                        return false;
                    }
                    if (e instanceof VdfUnitEntity) {
                        return isVdf || this.mob instanceof PmcUnitEntity;
                    }
                    if (this.mob.isAlliedTo(e)) {
                        return true;
                    }
                    UnitClass other = UnitClass.of(e);
                    return other != null && other == myFaction;
                });

        LivingEntity worst = null;
        double bestScore = Double.MAX_VALUE;
        boolean anyCriticalAlly = false;
        for (LivingEntity ally : allies) {
            double pct = ally.getHealth() / Math.max(1.0F, ally.getMaxHealth());
            if (pct < 0.35D) {
                anyCriticalAlly = true;
            }
            double distPenalty = this.mob.distanceTo(ally) * 0.01D;
            double playerBonus = (ally instanceof Player && pct < 0.50D) ? -0.35D : 0.0D;
            double score = pct + distPenalty + playerBonus;
            if (score < bestScore) {
                bestScore = score;
                worst = ally;
            }
        }

        // 3. Medic self-triage when below 45% HP and no ally is in critical danger
        if (!anyCriticalAlly && this.mob.getHealth() < this.mob.getMaxHealth() * 0.45F) {
            return this.mob;
        }
        return worst;
    }
}
