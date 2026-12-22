package com.poseidon.sem_classsystem.event;

import com.poseidon.sem_classsystem.SemClassSystem;
import com.poseidon.sem_classsystem.config.ClassSystemConfig;
import com.poseidon.sem_classsystem.entity.TerroristUnitEntity;
import com.poseidon.sem_classsystem.item.BhqArmorItem;
import com.poseidon.sem_classsystem.registry.SemcsRegistries;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraftforge.event.entity.living.LivingDropsEvent;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.fml.common.Mod;

/**
 * Trophy armor & ballistic plate salvage drops for all 4 Terrorist Insurgent armor variants
 * (Desert Keffiyeh, Shadow Cell, Sahel Bush Militant, and Heavy Breacher) on player kills.
 */
@Mod.EventBusSubscriber(modid = SemClassSystem.MODID, bus = Mod.EventBusSubscriber.Bus.FORGE)
public final class TerroristDropEvents {

    private TerroristDropEvents() {
    }

    @SubscribeEvent
    public static void onTerroristDrops(LivingDropsEvent event) {
        if (!(event.getEntity() instanceof TerroristUnitEntity insurgent)) {
            return;
        }
        boolean playerKill = event.getSource().getEntity() instanceof Player
                || insurgent.getKillCredit() instanceof Player
                || insurgent.getLastHurtByMob() instanceof Player
                || event.isRecentlyHit();
        if (!playerKill) {
            return;
        }
        double chance = ClassSystemConfig.terroristArmorDropChance();
        if (chance <= 0.0) {
            return;
        }

        // Detect which variant set the insurgent is wearing so trophy drops match visually
        String wornPrefix = detectVariantPrefix(insurgent);
        Item helmet;
        Item vest;
        Item pants;
        Item boots;
        switch (wornPrefix) {
            case "terrorist_black_" -> {
                helmet = SemcsRegistries.TERRORIST_BLACK_HELMET.get();
                vest = SemcsRegistries.TERRORIST_BLACK_VEST.get();
                pants = SemcsRegistries.TERRORIST_BLACK_PANTS.get();
                boots = SemcsRegistries.TERRORIST_BLACK_BOOTS.get();
            }
            case "terrorist_sahel_" -> {
                helmet = SemcsRegistries.TERRORIST_SAHEL_HELMET.get();
                vest = SemcsRegistries.TERRORIST_SAHEL_VEST.get();
                pants = SemcsRegistries.TERRORIST_SAHEL_PANTS.get();
                boots = SemcsRegistries.TERRORIST_SAHEL_BOOTS.get();
            }
            case "terrorist_heavy_" -> {
                helmet = SemcsRegistries.TERRORIST_HEAVY_HELMET.get();
                vest = SemcsRegistries.TERRORIST_HEAVY_VEST.get();
                pants = SemcsRegistries.TERRORIST_HEAVY_PANTS.get();
                boots = SemcsRegistries.TERRORIST_HEAVY_BOOTS.get();
                // Slightly rarer trophy rate for heavy breacher plates/armor
                chance *= 0.80;
            }
            default -> {
                helmet = SemcsRegistries.TERRORIST_HELMET.get();
                vest = SemcsRegistries.TERRORIST_VEST.get();
                pants = SemcsRegistries.TERRORIST_PANTS.get();
                boots = SemcsRegistries.TERRORIST_BOOTS.get();
            }
        }

        roll(insurgent, event, helmet, chance);
        roll(insurgent, event, vest, chance);
        roll(insurgent, event, pants, chance);
        roll(insurgent, event, boots, chance);

        // Bonus salvaged ballistic plate roll (T1/T2, or T2/T3 for heavy breachers)
        if (insurgent.getRandom().nextFloat() < chance) {
            Item plate = "terrorist_heavy_".equals(wornPrefix)
                    ? (insurgent.getRandom().nextFloat() < 0.40F
                            ? SemcsRegistries.ARMOR_PLATE_T3.get()
                            : SemcsRegistries.ARMOR_PLATE_T2.get())
                    : (insurgent.getRandom().nextFloat() < 0.35F
                            ? SemcsRegistries.ARMOR_PLATE_T2.get()
                            : SemcsRegistries.ARMOR_PLATE_T1.get());
            event.getDrops().add(new ItemEntity(insurgent.level(),
                    insurgent.getX(), insurgent.getY(), insurgent.getZ(),
                    new ItemStack(plate)));
        }
    }

    private static String detectVariantPrefix(TerroristUnitEntity insurgent) {
        for (EquipmentSlot slot : new EquipmentSlot[]{
                EquipmentSlot.CHEST, EquipmentSlot.LEGS, EquipmentSlot.HEAD, EquipmentSlot.FEET}) {
            ItemStack stack = insurgent.getItemBySlot(slot);
            if (!stack.isEmpty() && stack.getItem() instanceof BhqArmorItem armor) {
                String piece = armor.piece();
                if (piece.startsWith("terrorist_black_")) return "terrorist_black_";
                if (piece.startsWith("terrorist_sahel_")) return "terrorist_sahel_";
                if (piece.startsWith("terrorist_heavy_")) return "terrorist_heavy_";
                if (piece.startsWith("terrorist_")) return "terrorist_";
            }
        }
        return "terrorist_";
    }

    private static void roll(TerroristUnitEntity insurgent, LivingDropsEvent event,
                             Item piece, double chance) {
        if (insurgent.getRandom().nextFloat() < chance) {
            event.getDrops().add(new ItemEntity(insurgent.level(),
                    insurgent.getX(), insurgent.getY(), insurgent.getZ(),
                    new ItemStack(piece)));
        }
    }
}
