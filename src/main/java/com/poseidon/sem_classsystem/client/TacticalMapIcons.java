package com.poseidon.sem_classsystem.client;

import com.mojang.blaze3d.vertex.PoseStack;
import com.poseidon.sem_classsystem.faction.UnitClass;
import com.poseidon.sem_classsystem.faction.WeaponClass;
import com.poseidon.sem_classsystem.map.UnitMarker;
import com.poseidon.sem_classsystem.map.VehicleMarker;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;

// Shared Xaero-free tactical map icon renderer used by BOTH Xaero World Map and
// Xaero Minimap for Units and Vehicles.
//
// Visual language (NATO APP-6 inspired):
//   - OWN:      Beveled dark tactical shield with emerald (or squad-color) border.
//   - FRIENDLY: Rounded tactical plate in sky blue (#38BDF8).
//   - HOSTILE:  45-degree rotated crimson diamond (rhombus) for instant IFF.
//   - NEUTRAL:  Muted steel chamfered octagon (empty boardable vehicles).
//   - Silhouettes: Clean vector-pixel vehicle & infantry class silhouettes instead
//     of raw two-letter text boxes, readable at both World Map and Minimap scale.
public final class TacticalMapIcons {

    public static final int FRAME_OWN = 0xFF3BF59C;
    public static final int FRAME_FRIENDLY = 0xFF38BDF8;
    public static final int FRAME_HOSTILE = 0xFFFF3636;
    public static final int FRAME_NEUTRAL = 0xFF7B8794;
    public static final int SELECTION_COLOR = 0xFF66FFEE;
    public static final int HOSTILE_LOCK_COLOR = 0xFFFF3838;
    public static final int LEADER_GOLD = 0xFFFACC15;

    private TacticalMapIcons() {}

    // ---- Shared Plate / Diamond Primitives ---------------------------------

    // Draws a 45-degree rotated diamond centered at (0,0) with radius `r`.
    public static void drawDiamond(GuiGraphics g, int r, int borderCol, int fillCol) {
        // 1px soft drop shadow
        for (int dy = -r - 1; dy <= r + 1; dy++) {
            int span = (r + 1) - Math.abs(dy);
            g.fill(-span, dy + 1, span + 1, dy + 2, 0x70000000);
        }
        // Border diamond
        for (int dy = -r; dy <= r; dy++) {
            int span = r - Math.abs(dy);
            g.fill(-span, dy, span + 1, dy + 1, borderCol);
        }
        // Inner core diamond
        int ir = Math.max(1, r - 2);
        for (int dy = -ir; dy <= ir; dy++) {
            int span = ir - Math.abs(dy);
            g.fill(-span, dy, span + 1, dy + 1, fillCol);
        }
        // Subtle top-facet highlight
        if (ir >= 3) {
            g.fill(-1, -ir + 1, 2, -ir + 2, 0x44FFFFFF);
        }
    }

    // Draws a beveled/chamfered tactical shield rectangle centered at (0,0) with half-size `h`.
    public static void drawTacticalPlate(GuiGraphics g, int h, int borderCol, int coreCol, int accentCol) {
        // Soft outer drop shadow
        g.fill(-h, -h - 1, h, h + 2, 0x66000000);
        g.fill(-h - 1, -h, h + 2, h + 1, 0x66000000);

        // Chamfered 1px outer frame (cut 1px corners)
        g.fill(-h + 1, -h, h - 1, h, borderCol);
        g.fill(-h, -h + 1, h, h - 1, borderCol);

        // Inner dark/faction fill
        g.fill(-h + 1, -h + 1, h - 1, h - 1, coreCol);

        // Top subtle specular sheen & bottom shadow bevel
        g.fill(-h + 2, -h + 1, h - 2, -h + 2, 0x38FFFFFF);
        g.fill(-h + 2, h - 2, h - 2, h - 1, 0x44000000);

        // Optional accent strip (role color / squad color)
        if (accentCol != 0) {
            g.fill(-h + 1, -h + 1, -h + 3, h - 1, accentCol);
        }
    }

    public static void drawSelectionBrackets(GuiGraphics g, int box, int col, boolean crosshair) {
        int len = Math.max(4, box / 2);
        g.fill(-box, -box, -box + len, -box + 2, col);
        g.fill(-box, -box, -box + 2, -box + len, col);
        g.fill(box - len, -box, box, -box + 2, col);
        g.fill(box - 2, -box, box, -box + len, col);
        g.fill(-box, box - 2, -box + len, box, col);
        g.fill(-box, box - len, -box + 2, box, col);
        g.fill(box - len, box - 2, box, box, col);
        g.fill(box - 2, box - len, box, box, col);
        if (crosshair) {
            g.fill(-1, -box - 2, 1, -box + 1, col);
            g.fill(-1, box - 1, 1, box + 2, col);
            g.fill(-box - 2, -1, -box + 1, 1, col);
            g.fill(box - 1, -1, box + 2, 1, col);
        }
    }

    public static void drawRadarLockReticle(GuiGraphics g, int radius, boolean worldMap) {
        long ms = System.currentTimeMillis();
        boolean pulse = ((ms / 240L) & 1L) == 0L;
        int col = pulse ? 0xFFFF2222 : 0xFFFFAA00;
        int box = radius + (worldMap ? 5 : 2);
        drawSelectionBrackets(g, box, col, true);
        if (worldMap) {
            Minecraft mc = Minecraft.getInstance();
            int yTop = -box - 9;
            g.fill(-14, yTop - 1, 14, yTop + 7, 0xE6140508);
            g.fill(-14, yTop - 1, 14, yTop, col);
            PoseStack pose = g.pose();
            pose.pushPose();
            pose.scale(0.62F, 0.62F, 1.0F);
            int tw = mc.font.width("LOCK");
            g.drawString(mc.font, "LOCK", Math.round((-tw / 2.0F)), Math.round((yTop + 1) / 0.62F), col, false);
            pose.popPose();
        }
    }

    public static void drawHoverBox(GuiGraphics g, int box) {
        int col = 0x70FFFFFF;
        g.fill(-box, -box, box, -box + 1, col);
        g.fill(-box, box - 1, box, box, col);
        g.fill(-box, -box, -box + 1, box, col);
        g.fill(box - 1, -box, box, box, col);
    }

    public static void drawHpBar(GuiGraphics g, int halfW, int y, float hpFrac, int height) {
        g.fill(-halfW - 1, y - 1, halfW + 1, y + height + 1, 0xCC090D14);
        g.fill(-halfW, y, halfW, y + height, 0xFF232833);
        int fill = Math.round(halfW * 2 * Math.max(0.0F, Math.min(1.0F, hpFrac)));
        if (fill > 0) {
            int c = hpFrac > 0.55F ? 0xFF44F288
                    : (hpFrac > 0.28F ? 0xFFFFD84A : 0xFFFF4444);
            g.fill(-halfW, y, -halfW + fill, y + height, c);
        }
    }

    public static void drawLeaderStar(GuiGraphics g, int yTop) {
        // Crisp 5x5 gold crown/star emblem anchored at top center
        g.fill(-3, yTop - 2, 4, yTop + 2, 0xDD0B0E14);
        g.fill(-2, yTop - 1, 3, yTop + 1, LEADER_GOLD);
        g.fill(-1, yTop - 2, 2, yTop + 2, LEADER_GOLD);
        g.fill(0, yTop - 3, 1, yTop + 2, 0xFFFFF8B0);
    }

    public static void drawControlGroupBadge(GuiGraphics g, int x, int y, int groupSlot) {
        if (groupSlot < 1 || groupSlot > 9) return;
        Minecraft mc = Minecraft.getInstance();
        g.fill(x - 1, y - 1, x + 7, y + 7, 0xEE0B1018);
        g.fill(x, y, x + 6, y + 1, 0xFF38BDF8);
        PoseStack pose = g.pose();
        pose.pushPose();
        pose.scale(0.65F, 0.65F, 1.0F);
        g.drawString(mc.font, String.valueOf(groupSlot),
                Math.round((x + 1) / 0.65F), Math.round((y + 1) / 0.65F), 0xFFE0F2FE, false);
        pose.popPose();
    }

    // ---- INFANTRY UNIT RENDERER (World Map & Minimap) ----------------------

    public static void renderUnitIcon(GuiGraphics g, UnitMarker marker, boolean worldMap,
                                      boolean selected, boolean hovered) {
        boolean hostile = marker.allegiance() == UnitMarker.Allegiance.HOSTILE;
        int half = worldMap ? 8 : 5;
        int frame = switch (marker.allegiance()) {
            case OWN -> marker.squadColor() != 0 ? (0xFF000000 | marker.squadColor()) : FRAME_OWN;
            case FRIENDLY -> FRAME_FRIENDLY;
            case HOSTILE -> FRAME_HOSTILE;
        };

        if (marker.radarLocked()) {
            drawRadarLockReticle(g, half, worldMap);
        }
        if (worldMap) {
            if (selected) {
                drawSelectionBrackets(g, half + 4, hostile ? HOSTILE_LOCK_COLOR : SELECTION_COLOR, hostile);
            } else if (hovered) {
                drawHoverBox(g, half + 3);
            }
        }

        // Core fill: deep tinted faction color so bright white/colored class silhouette pops cleanly
        int factionDark = darkenRgb(marker.rgb(), hostile ? 0.55F : 0.68F);
        if (hostile) {
            drawDiamond(g, half + 2, frame, 0xEE000000 | factionDark);
        } else {
            int accent = (marker.allegiance() == UnitMarker.Allegiance.OWN && marker.squadColor() != 0)
                    ? (0xFF000000 | marker.squadColor())
                    : (0xFF000000 | marker.rgb());
            drawTacticalPlate(g, half, frame, 0xEC000000 | factionDark, worldMap ? accent : 0);
        }

        // Crisp tactical class silhouette (scaled down cleanly for minimap)
        PoseStack pose = g.pose();
        pose.pushPose();
        if (!worldMap) {
            pose.scale(0.68F, 0.68F, 1.0F);
        }
        drawUnitClassSymbol(g, marker.classOrd(), marker.factionOrd());
        pose.popPose();

        // Squad Leader gold star pip at top center
        if (marker.squadLeader() && marker.allegiance() == UnitMarker.Allegiance.OWN) {
            drawLeaderStar(g, -half);
        }

        // Control Group [1..9] chip at top-left on World Map
        if (worldMap && marker.allegiance() == UnitMarker.Allegiance.OWN) {
            int cg = UnitMarkerStore.controlGroupOf(marker.entityId());
            if (cg > 0) {
                drawControlGroupBadge(g, -half - 3, -half - 3, cg);
            }
        }

        // Duty badge in top-right corner
        if (marker.dutyMode() != 0) {
            boolean flyDuty = marker.dutyMode() == 5 || marker.dutyMode() == 6;
            int badgeCol = flyDuty ? 0xFF55EEFF
                    : (marker.dutyMode() == 1 || marker.dutyMode() == 4 ? 0xFF55FF88 : 0xFFFFDD55);
            if (worldMap) {
                String badge = switch (marker.dutyMode()) {
                    case 1 -> "\u2302";
                    case 2 -> "\u21BB";
                    case 4 -> "\u2691";
                    case 5, 6 -> "\u2726";
                    default -> "\u2933";
                };
                Minecraft mc = Minecraft.getInstance();
                g.fill(half - 7, -half - 2, half + 2, -half + 7, 0xEE0B0E14);
                g.fill(half - 7, -half - 2, half + 2, -half - 1, badgeCol);
                g.drawString(mc.font, badge, half - 6, -half - 1, badgeCol, false);
            } else {
                g.fill(half - 2, -half - 1, half + 1, -half + 2, badgeCol);
            }
        }

        // Health bar
        if (worldMap || marker.allegiance() != UnitMarker.Allegiance.FRIENDLY) {
            int barY = hostile ? (half + 3) : (half + 2);
            drawHpBar(g, half, barY, marker.healthFrac(), worldMap ? 2 : 1);
        }

        // Compact squad tag pill below HP bar on World Map for squad-assigned OWN units
        if (worldMap && marker.allegiance() == UnitMarker.Allegiance.OWN
                && marker.squad() != null && !marker.squad().isEmpty() && !hovered) {
            Minecraft mc = Minecraft.getInstance();
            String tag = marker.squad().length() > 6 ? marker.squad().substring(0, 6) : marker.squad();
            float s = 0.58F;
            int tw = Math.round(mc.font.width(tag) * s);
            int pillHalf = Math.max(half - 2, (tw + 4) / 2);
            int tagY = half + 6;
            int sqCol = marker.squadColor() != 0 ? (0xFF000000 | marker.squadColor()) : FRAME_OWN;
            g.fill(-pillHalf - 1, tagY - 1, pillHalf + 1, tagY + 6, 0xC40B0F16);
            g.fill(-pillHalf - 1, tagY - 1, -pillHalf + 1, tagY + 6, sqCol);
            pose.pushPose();
            pose.scale(s, s, 1.0F);
            g.drawString(mc.font, tag, Math.round((-tw / 2.0F) / s), Math.round(tagY / s), sqCol, false);
            pose.popPose();
        }
    }

    // ---- VEHICLE RENDERER (World Map & Minimap) ----------------------------

    public static void renderVehicleIcon(GuiGraphics g, VehicleMarker vm, boolean worldMap,
                                         boolean crewSelected, boolean vehSelected, boolean hovered) {
        int roleCol = VehicleMarkerStyle.roleColor(vm);
        boolean hostile = vm.crewAllegiance() == 2;
        boolean own = vm.crewAllegiance() == 1;
        boolean friendly = vm.crewAllegiance() == 3;
        int half = worldMap ? 10 : 6;

        // Check if own vehicle crew belongs to a squad for squad-color rim tint
        int crewSquadColor = 0;
        if (own && vm.ownedCrewIds() != null) {
            for (int cid : vm.ownedCrewIds()) {
                UnitMarker cm = UnitMarkerStore.marker(cid);
                if (cm != null && cm.squadColor() != 0) {
                    crewSquadColor = cm.squadColor();
                    break;
                }
            }
        }

        int allegFrame = hostile ? FRAME_HOSTILE
                : (own ? (crewSquadColor != 0 ? (0xFF000000 | crewSquadColor) : FRAME_OWN)
                : (friendly ? FRAME_FRIENDLY : FRAME_NEUTRAL));
        int frame = hovered ? 0xFFFFFFFF
                : (crewSelected ? SELECTION_COLOR : (vehSelected ? 0xFFFFDD55 : allegFrame));

        if (vm.radarLocked()) {
            drawRadarLockReticle(g, half, worldMap);
        }
        if (worldMap) {
            if (crewSelected || vehSelected) {
                drawSelectionBrackets(g, half + 4, crewSelected ? SELECTION_COLOR : 0xFFFFDD55, hostile);
            } else if (hovered) {
                drawHoverBox(g, half + 3);
            }
        }

        int darkPlate = hostile ? 0xEE220C10 : (own ? 0xEE101923 : 0xE8141A24);
        if (hostile) {
            drawDiamond(g, half + 2, frame, darkPlate);
        } else {
            drawTacticalPlate(g, half, frame, darkPlate, 0);
            // Role-colored slim header accent inside plate
            g.fill(-half + 1, -half + 1, half - 1, -half + (worldMap ? 3 : 2), roleCol);
        }

        // Custom crisp vehicle silhouette (no more plain "TK"/"HL" text boxes!)
        PoseStack pose = g.pose();
        pose.pushPose();
        if (!worldMap) {
            pose.scale(0.60F, 0.60F, 1.0F);
        } else {
            pose.translate(0.0F, 0.8F, 0.0F);
        }
        int silhouetteCol = hostile ? 0xFFFFD6D6 : (own || friendly ? 0xFFF8FAFC : roleCol);
        drawVehicleSilhouette(g, vm.roleTag(), silhouetteCol, roleCol);
        pose.popPose();

        // Control Group [1..9] chip at top-left on World Map
        if (worldMap && own) {
            int cg = UnitMarkerStore.controlGroupOfVehicle(vm);
            if (cg > 0) {
                drawControlGroupBadge(g, -half - 3, -half - 3, cg);
            }
        }

        // Low-ammo alert pip ("!") at top-left (shifts right if control group occupies top-left)
        if (worldMap && vm.lowAmmo() && own) {
            int ax = -half - 2;
            int ay = half - 6;
            g.fill(ax, ay, ax + 6, ay + 7, 0xEE180C0C);
            g.fill(ax + 1, ay + 1, ax + 5, ay + 6, 0xFFFF4433);
            Minecraft mc = Minecraft.getInstance();
            pose.pushPose();
            pose.scale(0.62F, 0.62F, 1.0F);
            g.drawString(mc.font, "!", Math.round((ax + 2) / 0.62F), Math.round((ay + 1) / 0.62F), 0xFFFFF4B8, false);
            pose.popPose();
        }

        // Crew seat dots at top-right on World Map (crisp & compact)
        if (worldMap && !vm.isMortar() && vm.maxCrew() > 0 && (own || friendly)) {
            int shown = Math.min(4, vm.maxCrew());
            int filled = Math.min(shown, vm.crewCount());
            int dotStartX = half - shown * 3;
            int dotY = -half - 2;
            g.fill(dotStartX - 1, dotY - 1, half + 2, dotY + 3, 0xDD0A0E15);
            for (int i = 0; i < shown; i++) {
                int dx = dotStartX + i * 3;
                g.fill(dx, dotY, dx + 2, dotY + 2, i < filled ? 0xFF44F288 : 0xFF4B5563);
            }
        }

        // HP bar
        int barY = hostile ? (half + 3) : (half + 2);
        drawHpBar(g, half, barY, vm.hpFrac(), worldMap ? 2 : 1);
    }

    // ---- Infantry Class Tactical Silhouettes ([-6..+6] canvas) -------------

    private static void drawUnitClassSymbol(GuiGraphics g, int classOrd, int factionOrd) {
        WeaponClass[] values = WeaponClass.values();
        WeaponClass cls = classOrd >= 0 && classOrd < values.length ? values[classOrd] : null;

        if (cls == WeaponClass.MEDIC) {
            // Iconic high-visibility medical cross: crimson outer border + crisp white cross
            g.fill(-2, -5, 3, 6, 0xFF991B1B);
            g.fill(-5, -2, 6, 3, 0xFF991B1B);
            g.fill(-1, -4, 2, 5, 0xFFFFFFFF);
            g.fill(-4, -1, 5, 2, 0xFFFFFFFF);
            return;
        }

        int ink = 0xCC0A0D12;
        int fg = 0xFFF8FAFC;
        for (int pass = 0; pass < 2; pass++) {
            int c = pass == 0 ? ink : fg;
            int ox = pass == 0 ? 1 : 0;
            int oy = pass == 0 ? 1 : 0;

            if (cls == null) {
                if (factionOrd == UnitClass.VDF_UNIT.ordinal()) {
                    // Militia shield / house mark
                    px(g, ox, oy, c, 0, -5, 0, -5);
                    px(g, ox, oy, c, -2, -4, 2, -4);
                    px(g, ox, oy, c, -4, -3, 4, -2);
                    px(g, ox, oy, c, -3, -1, 3, 3);
                    if (pass == 1) px(g, 0, 0, 0xFF1F2937, -1, 1, 1, 3);
                } else {
                    // Generic infantry NATO chevron
                    px(g, ox, oy, c, -4, 1, -2, 2);
                    px(g, ox, oy, c, -2, -1, 0, 0);
                    px(g, ox, oy, c, 0, -3, 0, -2);
                    px(g, ox, oy, c, 0, -1, 2, 0);
                    px(g, ox, oy, c, 2, 1, 4, 2);
                }
                continue;
            }

            switch (cls) {
                case RIFLE -> {
                    // Crisp assault rifle silhouette
                    px(g, ox, oy, c, -6, -2, 6, -1);   // barrel + rail
                    px(g, ox, oy, c, -3, -1, 2, 0);    // receiver
                    px(g, ox, oy, c, -6, 0, -4, 2);    // buttstock
                    px(g, ox, oy, c, 0, 0, 1, 3);      // curved mag
                    px(g, ox, oy, c, -2, 1, -1, 2);    // pistol grip
                }
                case SMG -> {
                    // Compact SMG + breach speed chevron
                    px(g, ox, oy, c, -5, -2, 3, -1);
                    px(g, ox, oy, c, -3, -1, 2, 0);
                    px(g, ox, oy, c, 0, 0, 1, 4);      // vertical stick mag
                    px(g, ox, oy, c, -3, 0, -2, 2);    // grip
                    px(g, ox, oy, c, 4, -3, 5, -2);    // muzzle flash/breach chevron
                    px(g, ox, oy, c, 5, -1, 6, -1);
                    px(g, ox, oy, c, 4, 0, 5, 1);
                }
                case SHOTGUN -> {
                    // Heavy pump shotgun + 3-pellet spread cone
                    px(g, ox, oy, c, -6, -2, 3, 0);
                    px(g, ox, oy, c, -6, 0, -4, 2);    // stock
                    px(g, ox, oy, c, 0, 0, 2, 1);      // pump forend
                    // Buckshot pellet cone
                    px(g, ox, oy, c, 5, -4, 5, -3);
                    px(g, ox, oy, c, 6, -1, 6, -1);
                    px(g, ox, oy, c, 5, 1, 5, 2);
                }
                case SNIPER -> {
                    // Precision crosshair reticle (unmistakable at any zoom)
                    px(g, ox, oy, c, -2, -4, 2, -4);
                    px(g, ox, oy, c, -2, 4, 2, 4);
                    px(g, ox, oy, c, -4, -2, -4, 2);
                    px(g, ox, oy, c, 4, -2, 4, 2);
                    px(g, ox, oy, c, -3, -3, -3, -3);
                    px(g, ox, oy, c, 3, -3, 3, -3);
                    px(g, ox, oy, c, -3, 3, -3, 3);
                    px(g, ox, oy, c, 3, 3, 3, 3);
                    // Cardinal ticks + center dot
                    px(g, ox, oy, c, 0, -6, 0, -3);
                    px(g, ox, oy, c, 0, 3, 0, 6);
                    px(g, ox, oy, c, -6, 0, -3, 0);
                    px(g, ox, oy, c, 3, 0, 6, 0);
                    px(g, ox, oy, c, 0, 0, 0, 0);
                }
                case HEAVY_MG -> {
                    // Heavy machine gun + drum box + bipod
                    px(g, ox, oy, c, -5, -2, 6, -1);   // long heavy barrel
                    px(g, ox, oy, c, -4, -1, 3, 1);    // bulky receiver
                    px(g, ox, oy, c, -2, 1, 1, 4);     // belt ammo box
                    px(g, ox, oy, c, -6, 0, -5, 2);    // stock
                    px(g, ox, oy, c, 4, 0, 5, 3);      // front bipod leg
                }
                case HEAVY -> {
                    // AT rocket launcher tube + warhead cone
                    px(g, ox, oy, c, -6, -2, 3, 0);    // tube
                    px(g, ox, oy, c, -6, -3, -5, 1);   // rear venturi flare
                    px(g, ox, oy, c, 4, -3, 5, 1);     // warhead base
                    px(g, ox, oy, c, 6, -2, 6, 0);     // warhead nose
                    px(g, ox, oy, c, -1, 1, 0, 3);     // pistol grip
                }
                case JACK -> {
                    // 4-point tactical compass star
                    px(g, ox, oy, c, 0, -5, 0, 5);
                    px(g, ox, oy, c, -5, 0, 5, 0);
                    px(g, ox, oy, c, -2, -2, 2, 2);
                }
                case PISTOL -> {
                    px(g, ox, oy, c, -4, -3, 4, -1);
                    px(g, ox, oy, c, -3, -1, -1, 3);
                }
                default -> {}
            }
        }
    }

    // ---- Vehicle Role Tactical Silhouettes ([-8..+8] canvas) ---------------

    private static void drawVehicleSilhouette(GuiGraphics g, String roleTag, int fg, int accent) {
        int ink = 0xCC070A0F;
        String role = roleTag != null ? roleTag : "CAR";
        for (int pass = 0; pass < 2; pass++) {
            int c = pass == 0 ? ink : fg;
            int ac = pass == 0 ? ink : accent;
            int ox = pass == 0 ? 1 : 0;
            int oy = pass == 0 ? 1 : 0;

            switch (role) {
                case "TANK" -> {
                    // Tracks & hull
                    px(g, ox, oy, ac, -7, 2, 5, 4);      // heavy treads
                    px(g, ox, oy, c, -6, 0, 5, 2);       // sloped hull
                    // Turret + long main gun + muzzle brake
                    px(g, ox, oy, c, -4, -3, 2, 0);
                    px(g, ox, oy, c, 2, -2, 7, -2);      // barrel
                    px(g, ox, oy, ac, 7, -3, 8, -1);     // muzzle brake
                }
                case "IFV" -> {
                    // Armored carrier hull + 3 road wheels + autocannon turret
                    px(g, ox, oy, c, -7, -1, 5, 2);
                    px(g, ox, oy, c, -6, -2, 2, -1);
                    px(g, ox, oy, ac, -3, -4, 1, -2);    // turret
                    px(g, ox, oy, c, 1, -3, 6, -3);      // autocannon
                    px(g, ox, oy, ac, -6, 3, -4, 4);     // wheel 1
                    px(g, ox, oy, ac, -2, 3, 0, 4);      // wheel 2
                    px(g, ox, oy, ac, 2, 3, 4, 4);       // wheel 3
                }
                case "SPAA" -> {
                    // Armored chassis + rear radar dish + twin angled AA barrels
                    px(g, ox, oy, c, -6, 1, 5, 4);
                    px(g, ox, oy, ac, -5, -1, 2, 1);     // turret
                    px(g, ox, oy, ac, -6, -5, -4, -2);   // radar dish
                    // Twin angled AA cannons up-right
                    px(g, ox, oy, c, 1, -2, 2, -2);
                    px(g, ox, oy, c, 2, -3, 4, -3);
                    px(g, ox, oy, c, 4, -5, 6, -4);
                    px(g, ox, oy, c, 3, -1, 5, -2);
                }
                case "ARTY" -> {
                    // Tracked SPG hull + elevated long howitzer / MLRS rack
                    px(g, ox, oy, ac, -7, 2, 5, 4);
                    px(g, ox, oy, c, -6, 0, 4, 2);
                    px(g, ox, oy, c, -5, -2, -1, 0);     // rear breech housing
                    // Elevated 45-deg barrel
                    px(g, ox, oy, c, -1, -2, 1, -1);
                    px(g, ox, oy, c, 1, -3, 3, -2);
                    px(g, ox, oy, c, 3, -5, 5, -4);
                    px(g, ox, oy, ac, 5, -6, 7, -5);
                }
                case "MORTAR" -> {
                    // Baseplate + angled mortar tube + bipod
                    px(g, ox, oy, ac, -5, 3, 0, 4);      // baseplate
                    px(g, ox, oy, c, -3, 2, -1, 1);
                    px(g, ox, oy, c, -1, 0, 1, -1);
                    px(g, ox, oy, c, 1, -2, 3, -4);      // mortar tube
                    px(g, ox, oy, c, 2, 0, 3, 3);        // bipod strut
                    px(g, ox, oy, c, 4, 2, 5, 3);
                }
                case "TOW" -> {
                    // Tripod ATGM launcher tube
                    px(g, ox, oy, c, -6, -3, 6, -1);     // launch tube
                    px(g, ox, oy, ac, -1, -5, 1, -3);    // optic sight
                    px(g, ox, oy, c, -1, 0, 1, 1);       // mount
                    px(g, ox, oy, ac, -4, 2, -2, 4);     // left tripod leg
                    px(g, ox, oy, ac, 2, 2, 4, 4);       // right tripod leg
                }
                case "HELI" -> {
                    // Top-down helicopter: fuselage + tail boom + crossed main rotor
                    px(g, ox, oy, c, -1, -5, 1, 1);      // cabin fuselage
                    px(g, ox, oy, c, 0, 1, 0, 6);        // tail boom
                    px(g, ox, oy, ac, -2, 5, 2, 5);      // tail stabilizer
                    // Wide X main rotor blades
                    px(g, ox, oy, ac, -6, -2, 6, -2);    // rotor bar H
                    px(g, ox, oy, ac, 0, -6, 0, 2);      // rotor bar V
                    px(g, ox, oy, c, -4, -5, -3, -4);    // diagonal blade tips
                    px(g, ox, oy, c, 3, -5, 4, -4);
                    px(g, ox, oy, c, -4, 0, -3, 1);
                    px(g, ox, oy, c, 3, 0, 4, 1);
                }
                case "PLANE" -> {
                    // Top-down swept-wing fighter jet
                    px(g, ox, oy, c, 0, -7, 0, 5);       // central fuselage + sharp nose
                    px(g, ox, oy, c, -1, -4, 1, 3);      // fuselage body
                    // Swept delta wings
                    px(g, ox, oy, c, -3, -1, 3, 0);
                    px(g, ox, oy, c, -6, 0, 6, 1);
                    px(g, ox, oy, ac, -7, 1, -4, 2);     // wingtips
                    px(g, ox, oy, ac, 4, 1, 7, 2);
                    // Twin tailplanes
                    px(g, ox, oy, c, -3, 4, 3, 5);
                }
                case "SHIP" -> {
                    // Naval warship profile: pointed bow + hull + bridge + deck gun
                    px(g, ox, oy, c, -6, 1, 7, 3);       // hull
                    px(g, ox, oy, c, 6, 0, 8, 1);        // pointed bow
                    px(g, ox, oy, ac, -3, -3, 1, 0);     // bridge superstructure
                    px(g, ox, oy, c, -1, -5, 0, -3);     // mast/radar
                    px(g, ox, oy, c, 3, -1, 5, 0);       // forward turret
                }
                case "SSBN" -> {
                    // Submarine: cigar hull + conning tower + stern fin
                    px(g, ox, oy, c, -6, 0, 6, 3);       // main hull
                    px(g, ox, oy, c, -7, 1, 7, 2);       // rounded ends
                    px(g, ox, oy, ac, -2, -3, 1, 0);     // conning tower / sail
                    px(g, ox, oy, c, 0, -5, 0, -3);      // periscope
                    px(g, ox, oy, ac, -7, -1, -6, 3);    // stern rudder
                }
                case "DRONE" -> {
                    // Quadcopter X-frame + 4 rotor discs
                    px(g, ox, oy, c, -1, -1, 1, 1);      // core hub
                    px(g, ox, oy, c, -3, -3, -2, -2);
                    px(g, ox, oy, c, 2, -3, 3, -2);
                    px(g, ox, oy, c, -3, 2, -2, 3);
                    px(g, ox, oy, c, 2, 2, 3, 3);
                    // 4 rotor pods
                    px(g, ox, oy, ac, -6, -6, -3, -4);
                    px(g, ox, oy, ac, 3, -6, 6, -4);
                    px(g, ox, oy, ac, -6, 4, -3, 6);
                    px(g, ox, oy, ac, 3, 4, 6, 6);
                }
                default -> {
                    // Tactical car / utility truck
                    px(g, ox, oy, c, -6, -1, 6, 2);      // body
                    px(g, ox, oy, ac, -4, -3, 2, -1);    // cab roof
                    px(g, ox, oy, ac, -5, 2, -3, 4);     // rear wheel
                    px(g, ox, oy, ac, 3, 2, 5, 4);       // front wheel
                }
            }
        }
    }

    private static void px(GuiGraphics g, int ox, int oy, int col, int x1, int y1, int x2, int y2) {
        g.fill(x1 + ox, y1 + oy, x2 + 1 + ox, y2 + 1 + oy, col);
    }

    private static int darkenRgb(int rgb, float factor) {
        int r = Math.min(255, Math.max(0, Math.round(((rgb >> 16) & 0xFF) * factor)));
        int gr = Math.min(255, Math.max(0, Math.round(((rgb >> 8) & 0xFF) * factor)));
        int b = Math.min(255, Math.max(0, Math.round((rgb & 0xFF) * factor)));
        return (r << 16) | (gr << 8) | b;
    }
}
