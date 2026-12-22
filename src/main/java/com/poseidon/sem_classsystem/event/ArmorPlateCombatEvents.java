package com.poseidon.sem_classsystem.event;

import com.poseidon.sem_classsystem.SemClassSystem;
import com.poseidon.sem_classsystem.item.ArmorPlateItem;
import com.poseidon.sem_classsystem.registry.SemcsRegistries;
import net.minecraft.ChatFormatting;
import net.minecraft.core.particles.ItemParticleOption;
import net.minecraft.core.particles.ParticleTypes;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.sounds.SoundSource;
import net.minecraft.tags.DamageTypeTags;
import net.minecraft.world.damagesource.DamageSource;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.ItemStack;
import net.minecraftforge.common.capabilities.ForgeCapabilities;
import net.minecraftforge.event.entity.living.LivingHurtEvent;
import net.minecraftforge.eventbus.api.EventPriority;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.fml.common.Mod;
import net.minecraftforge.items.IItemHandlerModifiable;
import net.nekoyuni.SimpleEnemyMod.entity.unit.PmcUnitEntity;

import java.util.List;

// Intercepts incoming attack & TaCZ bullet damage on any entity (Player or Unit)
// wearing a BhqArmorItem vest or helmet with slotted ArmorPlateItem(s).
// Applies the plate's damage reduction (especially strong against TaCZ bullets)
// and degrades the plate's durability on hit.
@Mod.EventBusSubscriber(modid = SemClassSystem.MODID)
public final class ArmorPlateCombatEvents {

    private ArmorPlateCombatEvents() {
    }

    @SubscribeEvent(priority = EventPriority.HIGH)
    public static void onLivingHurt(LivingHurtEvent event) {
        LivingEntity victim = event.getEntity();
        if (victim.level().isClientSide) {
            return;
        }
        float amount = event.getAmount();
        if (amount <= 0.05F) {
            return;
        }
        ItemStack chest = victim.getItemBySlot(EquipmentSlot.CHEST);
        ItemStack head = victim.getItemBySlot(EquipmentSlot.HEAD);
        boolean hasChestPlates = ArmorPlateItem.hasPlates(chest);
        boolean hasHeadPlates = ArmorPlateItem.hasPlates(head);
        if (!hasChestPlates && !hasHeadPlates) {
            return;
        }

        DamageSource source = event.getSource();
        if (source.is(DamageTypeTags.BYPASSES_INVULNERABILITY)
                || source.is(DamageTypeTags.IS_FALL)
                || source.is(DamageTypeTags.IS_DROWNING)
                || source.is(DamageTypeTags.IS_FREEZING)
                || source.is(DamageTypeTags.IS_FIRE)) {
            return;
        }

        boolean bullet = isTaczOrProjectileDamage(source);

        float multiplier = 1.0F;
        boolean chestHit = false;
        boolean headHit = false;
        boolean anyShattered = false;

        // 1. Chest Vest Plate(s): primary trauma absorption
        if (hasChestPlates) {
            List<ItemStack> plates = ArmorPlateItem.getPlates(chest);
            int bestIdx = -1;
            int bestTier = 0;
            int activeCount = 0;
            for (int i = 0; i < plates.size(); i++) {
                ItemStack p = plates.get(i);
                if (!p.isEmpty() && p.getItem() instanceof ArmorPlateItem ap) {
                    activeCount++;
                    if (ap.tier() > bestTier) {
                        bestTier = ap.tier();
                        bestIdx = i;
                    }
                }
            }
            if (bestIdx >= 0) {
                ItemStack active = plates.get(bestIdx);
                ArmorPlateItem ap = (ArmorPlateItem) active.getItem();
                float red = bullet ? ap.bulletReduction() : ap.generalReduction();
                // Dual-plate synergy when both Front + Back vest slots carry plates
                if (activeCount >= 2) {
                    red = Math.min(0.92F, red + 0.05F);
                }
                multiplier *= (1.0F - red);
                chestHit = true;

                int prevWear = active.getDamageValue();
                int wear = Math.max(1, Math.round(amount * (bullet ? 1.15F : 0.85F)));
                boolean broke = damagePlate(active, wear);
                if (broke) {
                    plates.set(bestIdx, ItemStack.EMPTY);
                    onPlateShattered(victim, ap, false);
                    anyShattered = true;
                } else {
                    spawnPlateCrackingFx(victim, ap, prevWear, active.getDamageValue(), active.getMaxDamage(),
                            bullet, false);
                }
                ArmorPlateItem.setPlates(chest, plates);
                syncUnitArmorSlot(victim, 4, chest);
            }
        }

        // 2. Helmet Ballistic Insert: dedicated headshot & supplementary trauma protection
        if (hasHeadPlates) {
            List<ItemStack> hPlates = ArmorPlateItem.getPlates(head);
            if (!hPlates.isEmpty() && !hPlates.get(0).isEmpty()
                    && hPlates.get(0).getItem() instanceof ArmorPlateItem hap) {
                ItemStack hPlate = hPlates.get(0);
                float baseRed = bullet ? hap.bulletReduction() : hap.generalReduction();
                // Dedicated helmet inserts carry their true reduction directly; legacy body plates keep 0.25x
                float hRed = hap.isHelmetPlate() ? baseRed : (baseRed * 0.25F);
                multiplier *= (1.0F - hRed);
                headHit = true;

                int prevWear = hPlate.getDamageValue();
                int wear = Math.max(1, Math.round(amount * (bullet ? 0.50F : 0.35F)));
                if (damagePlate(hPlate, wear)) {
                    hPlates.set(0, ItemStack.EMPTY);
                    onPlateShattered(victim, hap, true);
                    anyShattered = true;
                } else {
                    spawnPlateCrackingFx(victim, hap, prevWear, hPlate.getDamageValue(), hPlate.getMaxDamage(),
                            bullet, true);
                }
                ArmorPlateItem.setPlates(head, hPlates);
                syncUnitArmorSlot(victim, 5, head);
            }
        }

        if (chestHit || headHit) {
            float finalDamage = Math.max(0.1F, amount * multiplier);
            event.setAmount(finalDamage);
            if (!anyShattered) {
                playPlateImpactSound(victim, bullet, chestHit, headHit);
            }
        }
    }

    private static void playPlateImpactSound(LivingEntity victim, boolean bullet, boolean chestHit, boolean headHit) {
        if (!(victim.level() instanceof ServerLevel server)) {
            return;
        }
        long nowTick = server.getGameTime();
        long lastSfx = victim.getPersistentData().getLong("semcs_plate_hit_sfx_tick");
        if (nowTick - lastSfx < 2L) {
            return;
        }
        victim.getPersistentData().putLong("semcs_plate_hit_sfx_tick", nowTick);

        float jitter = 0.94F + victim.getRandom().nextFloat() * 0.12F;
        if (bullet) {
            if (chestHit) {
                server.playSound(null, victim.getX(), victim.getY() + victim.getBbHeight() * 0.60D, victim.getZ(),
                        SemcsRegistries.PLATE_HIT_BODY.get(), SoundSource.PLAYERS, 0.78F, jitter);
            }
            if (headHit) {
                float headVol = chestHit ? 0.42F : 0.74F;
                server.playSound(null, victim.getX(), victim.getEyeY(), victim.getZ(),
                        SemcsRegistries.PLATE_HIT_HEAD.get(), SoundSource.PLAYERS, headVol, jitter);
            }
        } else {
            // Softer muted impact thud for melee/non-projectile hits on ballistic plates
            var sound = chestHit ? SemcsRegistries.PLATE_HIT_BODY.get() : SemcsRegistries.PLATE_HIT_HEAD.get();
            server.playSound(null, victim.getX(), victim.getY() + victim.getBbHeight() * 0.60D, victim.getZ(),
                    sound, SoundSource.PLAYERS, 0.42F, 0.80F + victim.getRandom().nextFloat() * 0.08F);
        }
    }

    private static boolean damagePlate(ItemStack plate, int wear) {
        int next = plate.getDamageValue() + wear;
        if (next >= plate.getMaxDamage()) {
            return true;
        }
        plate.setDamageValue(next);
        return false;
    }

    // Visible Plate Cracking FX: ceramic/metal plate shard particles matching
    // the exact plate tier texture, ballistic sparks on gun hits, and audible
    // fracture cracks + critical low-integrity alerts at <50% and <20%.
    private static void spawnPlateCrackingFx(LivingEntity victim, ArmorPlateItem plate,
                                             int prevWear, int nowWear, int maxWear,
                                             boolean bullet, boolean isHelmet) {
        if (!(victim.level() instanceof ServerLevel server) || maxWear <= 0) {
            return;
        }
        float prevFrac = (float) prevWear / (float) maxWear;
        float nowFrac = (float) nowWear / (float) maxWear;
        boolean thresholdCrossed = (prevFrac < 0.50F && nowFrac >= 0.50F)
                || (prevFrac < 0.80F && nowFrac >= 0.80F);
        long nowTick = server.getGameTime();
        long lastFxTick = victim.getPersistentData().getLong("semcs_plate_fx_tick");
        if (!thresholdCrossed && nowTick - lastFxTick < 4L) {
            return;
        }
        victim.getPersistentData().putLong("semcs_plate_fx_tick", nowTick);

        double fxY = victim.getY() + (isHelmet ? victim.getEyeHeight() : victim.getBbHeight() * 0.60D);
        double spreadXZ = isHelmet ? 0.22D : 0.30D;
        double spreadY = isHelmet ? 0.12D : 0.20D;

        ItemParticleOption shardParticle = new ItemParticleOption(ParticleTypes.ITEM, new ItemStack(plate));

        int shardCount = bullet ? (nowFrac >= 0.50F ? 4 : 3) : 2;
        server.sendParticles(shardParticle, victim.getX(), fxY, victim.getZ(),
                shardCount, spreadXZ, spreadY, spreadXZ, 0.14D);

        if (bullet) {
            server.sendParticles(SemcsRegistries.SPARK_PARTICLE.get(),
                    victim.getX(), fxY, victim.getZ(),
                    nowFrac >= 0.70F ? 4 : 3, spreadXZ, spreadY, spreadXZ, 0.18D);
        }

        if (nowFrac >= 0.50F) {
            server.sendParticles(ParticleTypes.SMOKE, victim.getX(), fxY, victim.getZ(),
                    nowFrac >= 0.80F ? 2 : 1, spreadXZ, spreadY, spreadXZ, 0.02D);
        }

        // Threshold fracture crack when plate integrity crosses 50% or 20% remaining
        if (prevFrac < 0.50F && nowFrac >= 0.50F) {
            server.playSound(null, victim.getX(), fxY, victim.getZ(),
                    SemcsRegistries.PLATE_CRACK.get(), SoundSource.PLAYERS,
                    0.65F, isHelmet ? 1.15F : 0.96F);
        } else if (prevFrac < 0.80F && nowFrac >= 0.80F) {
            server.playSound(null, victim.getX(), fxY, victim.getZ(),
                    SemcsRegistries.PLATE_CRACK.get(), SoundSource.PLAYERS,
                    0.82F, isHelmet ? 1.05F : 0.86F);
            if (victim instanceof Player player) {
                String key = isHelmet
                        ? "message.sem_classsystem.helmet_plate_cracking"
                        : "message.sem_classsystem.plate_cracking";
                player.displayClientMessage(
                        Component.translatable(key, plate.tier())
                                .withStyle(ChatFormatting.GOLD),
                        true);
            }
        }
    }

    private static void onPlateShattered(LivingEntity victim, ArmorPlateItem broken, boolean isHelmet) {
        if (victim.level() instanceof ServerLevel server) {
            double fxY = victim.getY() + (isHelmet ? victim.getEyeHeight() : victim.getBbHeight() * 0.60D);
            ItemParticleOption shardParticle = new ItemParticleOption(ParticleTypes.ITEM, new ItemStack(broken));
            server.sendParticles(shardParticle, victim.getX(), fxY, victim.getZ(),
                    18, 0.35D, 0.25D, 0.35D, 0.22D);
            server.sendParticles(SemcsRegistries.SPARK_PARTICLE.get(), victim.getX(), fxY, victim.getZ(),
                    14, 0.35D, 0.25D, 0.35D, 0.24D);
            server.sendParticles(ParticleTypes.CRIT, victim.getX(), fxY, victim.getZ(),
                    8, 0.30D, 0.22D, 0.30D, 0.16D);
            server.sendParticles(ParticleTypes.POOF, victim.getX(), fxY, victim.getZ(),
                    4, 0.25D, 0.20D, 0.25D, 0.04D);

            var shatterSound = isHelmet
                    ? SemcsRegistries.PLATE_SHATTER_HEAD.get()
                    : SemcsRegistries.PLATE_SHATTER_BODY.get();
            server.playSound(null, victim.getX(), fxY, victim.getZ(),
                    shatterSound, SoundSource.PLAYERS, 0.95F,
                    0.96F + victim.getRandom().nextFloat() * 0.08F);
        }
        if (victim instanceof Player player) {
            String key = isHelmet
                    ? "message.sem_classsystem.helmet_plate_shattered"
                    : "message.sem_classsystem.plate_shattered";
            player.displayClientMessage(
                    Component.translatable(key, broken.tier())
                            .withStyle(ChatFormatting.RED),
                    true);
        }
    }

    // Keeps PmcUnitEntity's ITEM_HANDLER slots (4 = chest, 5 = head) synchronized
    // with EquipmentSlot changes when a plate is modified, takes durability damage, or breaks.
    public static void syncUnitArmorSlot(LivingEntity entity, int handlerSlot, ItemStack updatedArmor) {
        if (!(entity instanceof PmcUnitEntity)) {
            return;
        }
        entity.getCapability(ForgeCapabilities.ITEM_HANDLER).ifPresent(h -> {
            if (h instanceof IItemHandlerModifiable mod && handlerSlot < mod.getSlots()) {
                ItemStack inSlot = mod.getStackInSlot(handlerSlot);
                if (!inSlot.isEmpty() && inSlot.getItem() == updatedArmor.getItem()) {
                    mod.setStackInSlot(handlerSlot, updatedArmor.copy());
                }
            }
        });
    }

    public static boolean isTaczOrProjectileDamage(DamageSource source) {
        if (source.is(DamageTypeTags.IS_PROJECTILE)) {
            return true;
        }
        String msgId = source.getMsgId();
        if (msgId != null && (containsIgnoreCase(msgId, "tacz")
                || containsIgnoreCase(msgId, "bullet")
                || containsIgnoreCase(msgId, "gun")
                || containsIgnoreCase(msgId, "ammo"))) {
            return true;
        }
        Entity direct = source.getDirectEntity();
        if (direct != null) {
            String cls = direct.getClass().getName();
            if (containsIgnoreCase(cls, "tacz")
                    || containsIgnoreCase(cls, "bullet")
                    || containsIgnoreCase(cls, "kinetic")) {
                return true;
            }
        }
        return false;
    }

    private static boolean containsIgnoreCase(String haystack, String needle) {
        final int length = needle.length();
        final int max = haystack.length() - length;
        for (int i = 0; i <= max; i++) {
            if (haystack.regionMatches(true, i, needle, 0, length)) {
                return true;
            }
        }
        return false;
    }
}
