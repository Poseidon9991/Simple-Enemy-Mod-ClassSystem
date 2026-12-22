package com.poseidon.sem_classsystem.client;

import com.poseidon.sem_classsystem.SemClassSystem;
import com.poseidon.sem_classsystem.item.ArmorPlateItem;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.network.chat.Component;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.ItemStack;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.client.event.ClientPlayerNetworkEvent;
import net.minecraftforge.client.event.RenderGuiOverlayEvent;
import net.minecraftforge.client.gui.overlay.VanillaGuiOverlay;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.fml.common.Mod;

import java.util.List;

// Client-only tactical HUD displaying real-time durability & tier integrity
// for worn Helmet Ballistic Inserts and Vest Front/Back Armor Plates,
// plus a centered insertion progress bar while slotting a plate in 1st-person.
@Mod.EventBusSubscriber(modid = SemClassSystem.MODID, bus = Mod.EventBusSubscriber.Bus.FORGE, value = Dist.CLIENT)
public final class ArmorPlateHudRenderer {

    private static final int SLOT_HEAD = 0;
    private static final int SLOT_FRONT = 1;
    private static final int SLOT_BACK = 2;

    private static final int[] LAST_REM = {-1, -1, -1};
    private static final int[] LAST_TIER = {0, 0, 0};
    private static final long[] HIT_FLASH_UNTIL = {0L, 0L, 0L};
    private static final long[] SHATTER_FLASH_UNTIL = {0L, 0L, 0L};
    private static long lastPlayerHurtMs = 0L;

    private ArmorPlateHudRenderer() {
    }

    @SubscribeEvent
    public static void onClientLogout(ClientPlayerNetworkEvent.LoggingOut event) {
        for (int i = 0; i < 3; i++) {
            LAST_REM[i] = -1;
            LAST_TIER[i] = 0;
            HIT_FLASH_UNTIL[i] = 0L;
            SHATTER_FLASH_UNTIL[i] = 0L;
        }
        lastPlayerHurtMs = 0L;
    }

    @SubscribeEvent
    public static void onRenderHud(RenderGuiOverlayEvent.Post event) {
        if (event.getOverlay() != VanillaGuiOverlay.HOTBAR.type()) {
            return;
        }
        Minecraft mc = Minecraft.getInstance();
        Player player = mc.player;
        if (player == null || mc.level == null || mc.options.hideGui || player.isSpectator()) {
            return;
        }

        GuiGraphics g = event.getGuiGraphics();
        int sw = event.getWindow().getGuiScaledWidth();
        int sh = event.getWindow().getGuiScaledHeight();
        long nowMs = System.currentTimeMillis();

        if (player.hurtTime > 0) {
            lastPlayerHurtMs = nowMs;
        }

        // 1. Centered insertion progress bar while actively slotting a plate
        if (player.isUsingItem() && player.getUseItem().getItem() instanceof ArmorPlateItem inserting) {
            renderInsertProgressBar(g, mc.font, player, inserting, event.getPartialTick(), sw, sh);
        }

        // 2. Worn Armor Plate Durability Panel (bottom-left corner, clear of hotbar/offhand/NVG/Tanya HUD)
        ItemStack head = player.getItemBySlot(EquipmentSlot.HEAD);
        ItemStack chest = player.getItemBySlot(EquipmentSlot.CHEST);
        boolean hasHeadSlot = ArmorPlateItem.maxPlateSlots(head) > 0;
        boolean hasChestSlot = ArmorPlateItem.maxPlateSlots(chest) > 0;

        ItemStack headPlate = ItemStack.EMPTY;
        ItemStack frontPlate = ItemStack.EMPTY;
        ItemStack backPlate = ItemStack.EMPTY;

        if (hasHeadSlot) {
            List<ItemStack> hp = ArmorPlateItem.getPlates(head);
            if (!hp.isEmpty()) {
                headPlate = hp.get(0);
            }
        }
        if (hasChestSlot) {
            List<ItemStack> cp = ArmorPlateItem.getPlates(chest);
            if (cp.size() > 0) {
                frontPlate = cp.get(0);
            }
            if (cp.size() > 1) {
                backPlate = cp.get(1);
            }
        }

        updateSlotTrackers(SLOT_HEAD, hasHeadSlot, headPlate, nowMs);
        updateSlotTrackers(SLOT_FRONT, hasChestSlot, frontPlate, nowMs);
        updateSlotTrackers(SLOT_BACK, hasChestSlot, backPlate, nowMs);

        if (!hasHeadSlot && !hasChestSlot) {
            return;
        }

        int rowCount = (hasHeadSlot ? 1 : 0) + (hasChestSlot ? 2 : 0);
        int panelW = 128;
        int headerH = 13;
        int rowH = 13;
        int padBottom = 4;
        int panelH = headerH + rowCount * rowH + padBottom;

        int x = 8;
        int y = sh - panelH - 8;

        // Calculate combined bullet protection for header badge
        int totalBulletPct = computeCombinedBulletReductionPct(headPlate, frontPlate, backPlate);
        int accentCol = highestPlateAccentColor(headPlate, frontPlate, backPlate);

        // Panel background + tactical bevel border
        g.fill(x, y, x + panelW, y + panelH, 0xB20D1218);
        g.fill(x, y, x + panelW, y + 1, 0xFF2D394A);
        g.fill(x, y + panelH - 1, x + panelW, y + panelH, 0xFF0A0D12);
        g.fill(x, y, x + 2, y + panelH, accentCol);
        g.fill(x + panelW - 1, y, x + panelW, y + panelH, 0xFF222C3A);

        // Header strip
        g.fill(x + 2, y + 1, x + panelW - 1, y + headerH, 0xAA161E28);
        g.drawString(mc.font, "PLATES", x + 6, y + 3, 0xFFB8C7D9, true);

        String protText = totalBulletPct > 0 ? ("-" + totalBulletPct + "% BUL") : "UNPLATED";
        int protCol = totalBulletPct > 0 ? 0xFF5CE699 : 0xFF7B8794;
        int protW = mc.font.width(protText);
        g.drawString(mc.font, protText, x + panelW - protW - 5, y + 3, protCol, true);

        int curY = y + headerH + 2;
        if (hasHeadSlot) {
            renderPlateRow(g, mc.font, x + 5, curY, panelW - 10, "H", headPlate, SLOT_HEAD, nowMs);
            curY += rowH;
        }
        if (hasChestSlot) {
            renderPlateRow(g, mc.font, x + 5, curY, panelW - 10, "F", frontPlate, SLOT_FRONT, nowMs);
            curY += rowH;
            renderPlateRow(g, mc.font, x + 5, curY, panelW - 10, "B", backPlate, SLOT_BACK, nowMs);
        }
    }

    private static void renderPlateRow(GuiGraphics g, Font font, int x, int y, int width,
                                       String tag, ItemStack plate, int trackerIdx, long nowMs) {
        boolean hitFlash = nowMs < HIT_FLASH_UNTIL[trackerIdx];
        boolean shatterFlash = nowMs < SHATTER_FLASH_UNTIL[trackerIdx];

        // Slot badge [H] / [F] / [B]
        int tagBg = "H".equals(tag) ? 0xFF233347 : 0xFF1F2B38;
        int tagCol = "H".equals(tag) ? 0xFF8CC8FF : 0xFFD0DAE5;
        g.fill(x, y, x + 11, y + 10, tagBg);
        g.drawString(font, tag, x + 3, y + 1, tagCol, false);

        int barX = x + 30;
        int barW = width - 60;
        int barY = y + 2;
        int barH = 6;

        if (plate.isEmpty() || !(plate.getItem() instanceof ArmorPlateItem ap)) {
            if (shatterFlash) {
                boolean blink = ((nowMs / 140L) & 1L) == 0L;
                g.drawString(font, "--", x + 14, y + 1, 0xFFFF5555, false);
                g.fill(barX, barY, barX + barW, barY + barH, blink ? 0xAA6E1418 : 0xAA2E0B0E);
                g.drawString(font, "BRK!", barX + barW + 4, y + 1, blink ? 0xFFFF4D4D : 0xFFFF9999, true);
            } else {
                g.drawString(font, "--", x + 14, y + 1, 0xFF566270, false);
                g.fill(barX, barY, barX + barW, barY + barH, 0xFF171E26);
                g.fill(barX + 1, barY + 1, barX + barW - 1, barY + barH - 1, 0xFF10151C);
                g.drawString(font, "NONE", barX + barW + 4, y + 1, 0xFF5A6573, false);
            }
            return;
        }

        int max = Math.max(1, plate.getMaxDamage());
        int rem = Math.max(0, max - plate.getDamageValue());
        float frac = Mth.clamp((float) rem / (float) max, 0.0F, 1.0F);
        int pct = Math.round(frac * 100.0F);

        int tierColor = tierColorArgb(ap.tier());
        g.drawString(font, "T" + ap.tier(), x + 14, y + 1, tierColor, true);

        // Bar frame + background
        g.fill(barX, barY, barX + barW, barY + barH, 0xFF18202B);
        int fillW = Math.round((barW - 2) * frac);

        int fillColor;
        if (hitFlash) {
            fillColor = 0xFFFFD966;
        } else if (frac <= 0.20F) {
            boolean pulse = ((nowMs / 200L) & 1L) == 0L;
            fillColor = pulse ? 0xFFFF3B42 : 0xFFB82228;
        } else if (frac <= 0.50F) {
            fillColor = 0xFFF2A93B;
        } else {
            fillColor = tierColor;
        }

        if (fillW > 0) {
            g.fill(barX + 1, barY + 1, barX + 1 + fillW, barY + barH - 1, fillColor);
            // Crisp top highlight along bar
            g.fill(barX + 1, barY + 1, barX + 1 + fillW, barY + 2, 0x44FFFFFF);
        }

        // Subtle 4-segment notches for tactical readability
        for (int s = 1; s < 4; s++) {
            int nx = barX + (barW * s) / 4;
            g.fill(nx, barY + 1, nx + 1, barY + barH - 1, 0x55000000);
        }

        int pctCol = frac <= 0.20F ? 0xFFFF5555 : (frac <= 0.50F ? 0xFFFFC966 : 0xFFD9E3EE);
        g.drawString(font, pct + "%", barX + barW + 4, y + 1, pctCol, true);
    }

    private static void renderInsertProgressBar(GuiGraphics g, Font font, Player player,
                                                ArmorPlateItem plate, float partialTick, int sw, int sh) {
        int total = Math.max(1, plate.getUseDuration(player.getUseItem()));
        float remaining = (float) player.getUseItemRemainingTicks() - partialTick + 1.0F;
        float progress = Mth.clamp(1.0F - remaining / (float) total, 0.0F, 1.0F);

        int barW = 92;
        int barH = 5;
        int cx = sw / 2;
        int y = sh / 2 + 20;

        String labelKey = plate.isHelmetPlate()
                ? "hud.sem_classsystem.inserting_helmet_plate"
                : "hud.sem_classsystem.inserting_body_plate";
        String label = Component.translatable(labelKey, plate.tier()).getString();
        int lw = font.width(label);

        g.fill(cx - Math.max(barW, lw) / 2 - 4, y - 11, cx + Math.max(barW, lw) / 2 + 4, y + barH + 3, 0x990D1218);
        g.drawString(font, label, cx - lw / 2, y - 9, tierColorArgb(plate.tier()), true);

        int bx = cx - barW / 2;
        g.fill(bx, y, bx + barW, y + barH, 0xFF1B232E);
        int fillW = Math.round((barW - 2) * progress);
        if (fillW > 0) {
            g.fill(bx + 1, y + 1, bx + 1 + fillW, y + barH - 1, tierColorArgb(plate.tier()));
        }
    }

    private static void updateSlotTrackers(int idx, boolean slotActive, ItemStack plate, long nowMs) {
        if (!slotActive) {
            LAST_REM[idx] = -1;
            LAST_TIER[idx] = 0;
            return;
        }
        int curTier = (plate.getItem() instanceof ArmorPlateItem ap) ? ap.tier() : 0;
        int curRem = curTier > 0 ? (plate.getMaxDamage() - plate.getDamageValue()) : 0;

        if (LAST_TIER[idx] > 0 && curTier == LAST_TIER[idx] && LAST_REM[idx] > curRem) {
            HIT_FLASH_UNTIL[idx] = nowMs + 340L;
        } else if (LAST_TIER[idx] > 0 && curTier == 0 && (nowMs - lastPlayerHurtMs) < 1200L) {
            SHATTER_FLASH_UNTIL[idx] = nowMs + 1600L;
        }

        LAST_TIER[idx] = curTier;
        LAST_REM[idx] = curRem;
    }

    private static int computeCombinedBulletReductionPct(ItemStack headPlate, ItemStack frontPlate, ItemStack backPlate) {
        float mult = 1.0F;
        int chestActive = 0;
        ArmorPlateItem bestChest = null;
        if (frontPlate.getItem() instanceof ArmorPlateItem ap) {
            chestActive++;
            bestChest = ap;
        }
        if (backPlate.getItem() instanceof ArmorPlateItem ap) {
            chestActive++;
            if (bestChest == null || ap.tier() > bestChest.tier()) {
                bestChest = ap;
            }
        }
        if (bestChest != null) {
            float red = bestChest.bulletReduction();
            if (chestActive >= 2) {
                red = Math.min(0.92F, red + 0.05F);
            }
            mult *= (1.0F - red);
        }
        if (headPlate.getItem() instanceof ArmorPlateItem hap) {
            float hRed = hap.isHelmetPlate() ? hap.bulletReduction() : hap.bulletReduction() * 0.25F;
            mult *= (1.0F - hRed);
        }
        return Math.round((1.0F - mult) * 100.0F);
    }

    private static int highestPlateAccentColor(ItemStack headPlate, ItemStack frontPlate, ItemStack backPlate) {
        int bestTier = 0;
        for (ItemStack s : new ItemStack[]{headPlate, frontPlate, backPlate}) {
            if (s.getItem() instanceof ArmorPlateItem ap && ap.tier() > bestTier) {
                bestTier = ap.tier();
            }
        }
        return bestTier > 0 ? tierColorArgb(bestTier) : 0xFF4A586B;
    }

    private static int tierColorArgb(int tier) {
        return switch (tier) {
            case 1 -> 0xFF8BD468;
            case 2 -> 0xFFD6E2F0;
            case 3 -> 0xFF4BC3EB;
            case 4 -> 0xFFF2BC41;
            case 5 -> 0xFFE866FF;
            default -> 0xFF8FA4BE;
        };
    }
}
