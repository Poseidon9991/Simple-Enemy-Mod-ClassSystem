// Client.xaero package - unit markers on Xaero's World Map
package com.poseidon.sem_classsystem.client.xaero;

import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.vertex.PoseStack;
import com.poseidon.sem_classsystem.client.TacticalMapIcons;
import com.poseidon.sem_classsystem.client.UnitMarkerStore;
import com.poseidon.sem_classsystem.config.ClassSystemConfig;
import com.poseidon.sem_classsystem.faction.UnitClass;
import com.poseidon.sem_classsystem.faction.WeaponClass;
import com.poseidon.sem_classsystem.map.UnitMarker;
import net.minecraft.ChatFormatting;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.renderer.MultiBufferSource.BufferSource;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceKey;
import net.minecraft.world.level.Level;
import xaero.map.element.render.ElementReader;
import xaero.map.element.render.ElementRenderInfo;
import xaero.map.element.render.ElementRenderLocation;
import xaero.map.element.render.ElementRenderProvider;
import xaero.map.element.render.ElementRenderer;
import xaero.map.graphics.renderer.multitexture.MultiTextureRenderTypeRendererProvider;

import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;

// Classifiable SEM units on Xaero's World Map: own squad always, others
// within the server's spot range. Implemented through Xaero's element
// framework (renderer + reader + provider) so hover detection lands in
// GuiMap.viewed for MixinSemcsGuiMap to pick up.
//
// Icons are drawn procedurally via TacticalMapIcons (NATO-style shields for
// friendly/own units, crimson diamonds for hostiles, class silhouettes + HP).
public final class UnitMarkerElements {

    private static final int HALF = 8;              // icon half-size
    private static final int HIT_BOX = 10;
    private static final int RENDER_BOX = 14;

    public static final Renderer INSTANCE = new Renderer();

    private UnitMarkerElements() {
    }

    // One-letter glyph per weapon class - BMP chars so unifont covers them.
    // VDF militia without a class gets the village house mark instead of "?".
    public static String classGlyph(int classOrd, int factionOrd) {
        WeaponClass[] values = WeaponClass.values();
        if (classOrd < 0 || classOrd >= values.length) {
            return factionOrd == UnitClass.VDF_UNIT.ordinal() ? "⌂" : "?";
        }
        return switch (values[classOrd]) {
            case RIFLE -> "R";
            case SMG -> "B";        // Breacher
            case SHOTGUN -> "S";    // Sweeper
            case SNIPER -> "C";     // Camper
            case HEAVY_MG -> "M";   // Machine-gunner (Suppressor)
            case HEAVY -> "D";      // Demolisher
            case JACK -> "J";
            case MEDIC -> "+";
            case PISTOL -> "P";
        };
    }

    // Display class name for the hover card: the configured nickname, or "?"
    // for a unit with no class rolled yet.
    public static String className(int classOrd) {
        WeaponClass[] values = WeaponClass.values();
        if (classOrd < 0 || classOrd >= values.length) {
            return "?";
        }
        return ClassSystemConfig.classNickname(values[classOrd]);
    }

    public static String factionName(int factionOrd) {
        UnitClass[] values = UnitClass.values();
        if (factionOrd < 0 || factionOrd >= values.length) {
            return "Unit";
        }
        return values[factionOrd].displayName();
    }

    // SEM OrderType ordinals -> lang keys, indexed in declaration order.
    private static final String[] ORDER_KEYS = {
            "semcs.order.follow_commander",
            "semcs.order.hold_position",
            "semcs.order.move_to_position",
            "semcs.order.form_wedge",
            "semcs.order.form_column",
            "semcs.order.cease_fire",
            "semcs.order.free_fire",
            "semcs.order.attack_that_target"};

    public static String orderKey(int orderOrd) {
        return orderOrd >= 0 && orderOrd < ORDER_KEYS.length
                ? ORDER_KEYS[orderOrd] : "semcs.order.none";
    }

    public static String dutyKey(int dutyMode) {
        return switch (dutyMode) {
            case 1 -> "semcs.duty.guard";
            case 2 -> "semcs.duty.patrol";
            case 4 -> "semcs.duty.post";
            case 5 -> "semcs.duty.fly_patrol";
            case 6 -> "semcs.duty.fly_route";
            default -> "semcs.duty.route";
        };
    }

    public static final class Ctx {
        ResourceKey<Level> mapDimension;
    }

    public static final class Renderer extends ElementRenderer<UnitMarker, Ctx, Renderer> {

        private Renderer() {
            super(new Ctx(), new Provider(), new Reader());
        }

        @Override
        public void preRender(ElementRenderInfo info, BufferSource buffers,
                              MultiTextureRenderTypeRendererProvider provider, boolean shadow) {
            this.context.mapDimension = info.mapDimension;
            RenderSystem.enableBlend();
        }

        @Override
        public void postRender(ElementRenderInfo info, BufferSource buffers,
                               MultiTextureRenderTypeRendererProvider provider, boolean shadow) {
        }

        @Override
        public void renderElementShadow(UnitMarker marker, boolean hovered, float optionalScale,
                                        double partialX, double partialY, ElementRenderInfo info,
                                        GuiGraphics guiGraphics, BufferSource buffers,
                                        MultiTextureRenderTypeRendererProvider provider) {
            // Nothing: shouldRender refuses the shadow pass entirely.
        }

        @Override
        public boolean renderElement(UnitMarker marker, boolean hovered, double optionalDepth,
                                     float optionalScale, double partialX, double partialY,
                                     ElementRenderInfo info, GuiGraphics guiGraphics,
                                     BufferSource buffers,
                                     MultiTextureRenderTypeRendererProvider provider) {
            PoseStack pose = guiGraphics.pose();
            pose.pushPose();
            pose.translate(partialX, partialY, optionalDepth);
            pose.scale(optionalScale, optionalScale, 1.0F);

            Minecraft mc = Minecraft.getInstance();
            boolean selected = UnitMarkerStore.isSelected(marker);

            TacticalMapIcons.renderUnitIcon(guiGraphics, marker, true, selected, hovered);

            int barY = marker.allegiance() == UnitMarker.Allegiance.HOSTILE ? (HALF + 3) : (HALF + 2);

            // Hover card: leader star + rank + callsign, brigade/squad, faction + class, HP, order, duty.
            // Only while hovered - keeps the map clean.
            if (hovered) {
                List<Component> lines = new ArrayList<>(6);
                String callsign = marker.name() == null || marker.name().isEmpty()
                        ? className(marker.classOrd()) : marker.name();
                String leaderPrefix = marker.squadLeader() ? "\u2605 " : "";
                lines.add(Component.literal(
                        leaderPrefix + (marker.rankTitle().isEmpty() ? "" : marker.rankTitle() + " ")
                                + callsign)
                        .withStyle(marker.squadLeader() ? ChatFormatting.GOLD : ChatFormatting.WHITE));
                if (marker.radarLocked()) {
                    lines.add(Component.literal("\u2605 RADAR / MISSILE LOCKED")
                            .withStyle(ChatFormatting.RED, ChatFormatting.BOLD));
                }
                if (!marker.squad().isEmpty()) {
                    String orgText = marker.brigade().isEmpty()
                            ? "Squad: [" + marker.squad() + "]"
                            : "Brigade: " + marker.brigade() + " / [" + marker.squad() + "]";
                    lines.add(Component.literal(orgText).withStyle(ChatFormatting.YELLOW));
                }
                lines.add(Component.literal(factionName(marker.factionOrd()) + " "
                        + className(marker.classOrd())).withStyle(ChatFormatting.GRAY));
                lines.add(Component.translatable("semcs.tip.hp",
                                Math.round(marker.health()),
                                Math.round(marker.maxHealth()))
                        .withStyle(marker.healthFrac() > 0.5F ? ChatFormatting.GREEN
                                : marker.healthFrac() > 0.25F
                                ? ChatFormatting.YELLOW : ChatFormatting.RED));
                lines.add(Component.translatable("semcs.tip.order",
                                Component.translatable(orderKey(marker.orderOrd())))
                        .withStyle(ChatFormatting.AQUA));
                if (marker.dutyMode() != 0) {
                    lines.add(Component.translatable("semcs.tip.duty",
                                    Component.translatable(dutyKey(marker.dutyMode())),
                                    marker.dutyChunkX(), marker.dutyChunkZ())
                            .withStyle(ChatFormatting.GOLD));
                }

                int w = 0;
                for (Component line : lines) {
                    w = Math.max(w, mc.font.width(line));
                }
                int y = barY + 4;
                int h = lines.size() * mc.font.lineHeight + 2;
                // Clamp the card's screen position so it cannot slide off the
                // left/right edge - the marker is at partialX, scaled by
                // optionalScale, so the correction converts back.
                int screenW = mc.getWindow().getGuiScaledWidth();
                double halfW = (w / 2.0 + 3.0) * optionalScale;
                double shiftPx = partialX - halfW < 2 ? 2 - (partialX - halfW)
                        : partialX + halfW > screenW - 2
                        ? screenW - 2 - (partialX + halfW) : 0;
                int left = (int) Math.round(-w / 2.0 - 3.0
                        + shiftPx / Math.max(optionalScale, 0.001F));
                guiGraphics.fill(left, y - 2, left + w + 6, y + h, 0xC0000000);
                int ty = y;
                for (Component line : lines) {
                    guiGraphics.drawString(mc.font, line, left + 3, ty,
                            0xFFFFFFFF, false);
                    ty += mc.font.lineHeight;
                }
            }

            pose.popPose();
            return true;
        }

        @Override
        public boolean shouldRender(ElementRenderLocation location, boolean shadow) {
            return !shadow;
        }

        /** Above Xaero's tracked players (200) - your squad is why the map is open. */
        @Override
        public int getOrder() {
            return 300;
        }
    }

    private static final class Provider extends ElementRenderProvider<UnitMarker, Ctx> {
        private Iterator<UnitMarker> iterator;

        @Override
        public void begin(ElementRenderLocation location, Ctx context) {
            this.iterator = UnitMarkerStore.markers().iterator();
        }

        @Override
        public boolean hasNext(ElementRenderLocation location, Ctx context) {
            return this.iterator != null && this.iterator.hasNext();
        }

        @Override
        public UnitMarker getNext(ElementRenderLocation location, Ctx context) {
            return this.iterator.next();
        }

        @Override
        public void end(ElementRenderLocation location, Ctx context) {
            this.iterator = null;
        }
    }

    private static final class Reader extends ElementReader<UnitMarker, Ctx, Renderer> {

        // Only draw unmounted units on the marker's own dimension's map.
        @Override
        public boolean isHidden(UnitMarker marker, Ctx context) {
            if (marker.mounted()) {
                return true;
            }
            return context.mapDimension != null
                    && !context.mapDimension.location().toString().equals(marker.dimension());
        }

        @Override
        public double getRenderX(UnitMarker marker, Ctx context, float partialTicks) {
            return marker.x();
        }

        @Override
        public double getRenderY(UnitMarker marker, Ctx context, float partialTicks) {
            return marker.y();
        }

        @Override
        public double getRenderZ(UnitMarker marker, Ctx context, float partialTicks) {
            return marker.z();
        }

        @Override
        public boolean hasYCoordinate() {
            return true;
        }

        @Override
        public boolean isInteractable(ElementRenderLocation location, UnitMarker marker) {
            return true;
        }

        // Right-click falls through to the map's own menu - that is where the
        // squad orders live (MixinSemcsGuiMap.getRightClickOptions).
        @Override
        public boolean isRightClickValid(UnitMarker marker) {
            return false;
        }

        @Override
        public int getInteractionBoxLeft(UnitMarker marker, Ctx context, float partialTicks) {
            return -HIT_BOX;
        }

        @Override
        public int getInteractionBoxRight(UnitMarker marker, Ctx context, float partialTicks) {
            return HIT_BOX;
        }

        @Override
        public int getInteractionBoxTop(UnitMarker marker, Ctx context, float partialTicks) {
            return -HIT_BOX;
        }

        @Override
        public int getInteractionBoxBottom(UnitMarker marker, Ctx context, float partialTicks) {
            return HIT_BOX;
        }

        @Override
        public int getRenderBoxLeft(UnitMarker marker, Ctx context, float partialTicks) {
            return -RENDER_BOX - 70;   // the hover card can be wider than the icon
        }

        @Override
        public int getRenderBoxRight(UnitMarker marker, Ctx context, float partialTicks) {
            return RENDER_BOX + 70;
        }

        @Override
        public int getRenderBoxTop(UnitMarker marker, Ctx context, float partialTicks) {
            return -RENDER_BOX;
        }

        @Override
        public int getRenderBoxBottom(UnitMarker marker, Ctx context, float partialTicks) {
            return RENDER_BOX + 64;    // health bar + five-line hover card
        }

        @Override
        public int getLeftSideLength(UnitMarker marker, Minecraft mc) {
            return 9 + mc.font.width(getMenuName(marker));
        }

        @Override
        public String getMenuName(UnitMarker marker) {
            return marker.name() == null || marker.name().isEmpty()
                    ? classGlyph(marker.classOrd(), marker.factionOrd()) : marker.name();
        }

        @Override
        public String getFilterName(UnitMarker marker) {
            return getMenuName(marker);
        }

        @Override
        public int getMenuTextFillLeftPadding(UnitMarker marker) {
            return 0;
        }

        @Override
        public int getRightClickTitleBackgroundColor(UnitMarker marker) {
            return 0xFF000000 | marker.rgb();
        }

        @Override
        public boolean shouldScaleBoxWithOptionalScale() {
            return true;
        }
    }
}
