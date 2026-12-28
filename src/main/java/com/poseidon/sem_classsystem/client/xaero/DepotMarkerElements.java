package com.poseidon.sem_classsystem.client.xaero;

import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.vertex.PoseStack;
import com.poseidon.sem_classsystem.client.UnitMarkerStore;
import com.poseidon.sem_classsystem.map.DepotPadMarker;
import net.minecraft.ChatFormatting;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.renderer.MultiBufferSource.BufferSource;
import net.minecraft.network.chat.Component;
import xaero.map.element.render.ElementReader;
import xaero.map.element.render.ElementRenderInfo;
import xaero.map.element.render.ElementRenderLocation;
import xaero.map.element.render.ElementRenderProvider;
import xaero.map.element.render.ElementRenderer;
import xaero.map.graphics.renderer.multitexture.MultiTextureRenderTypeRendererProvider;

import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;

// Renders placed Vehicle Depot (D), Airfield Runway (R), and Naval Pier (P) pads on Xaero World Map.
public final class DepotMarkerElements {

    private static final int HALF = 7;
    private static final int HIT_BOX = 9;
    private static final int RENDER_BOX = 14;

    public static final Renderer INSTANCE = new Renderer();

    private DepotMarkerElements() {}

    public static final class Ctx {
        String mapDimId = "";
    }

    public static final class Renderer extends ElementRenderer<DepotPadMarker, Ctx, Renderer> {

        private Renderer() {
            super(new Ctx(), new Provider(), new Reader());
        }

        @Override
        public void preRender(ElementRenderInfo renderInfo, BufferSource vanillaBufferSource,
                              MultiTextureRenderTypeRendererProvider multiTextureRenderTypeRenderers,
                              boolean shadow) {
            RenderSystem.enableBlend();
            if (renderInfo.mapDimension != null) {
                this.context.mapDimId = renderInfo.mapDimension.location().toString();
            } else {
                Minecraft mc = Minecraft.getInstance();
                this.context.mapDimId = mc.level != null ? mc.level.dimension().location().toString() : "";
            }
        }

        @Override
        public void postRender(ElementRenderInfo renderInfo, BufferSource vanillaBufferSource,
                               MultiTextureRenderTypeRendererProvider multiTextureRenderTypeRenderers,
                               boolean shadow) {
        }

        @Override
        public boolean renderElement(DepotPadMarker pm, boolean hovered, double optionalDepth,
                                     float optionalScale, double partialX, double partialY,
                                     ElementRenderInfo renderInfo, GuiGraphics g,
                                     BufferSource vanillaBufferSource,
                                     MultiTextureRenderTypeRendererProvider multiTextureRenderTypeRenderers) {
            PoseStack pose = g.pose();
            pose.pushPose();
            pose.translate(partialX, partialY, optionalDepth);
            pose.scale(optionalScale, optionalScale, 1.0F);

            int baseCol = switch (pm.kind()) {
                case 1 -> 0xFF38BDF8; // Runway cyan
                case 2 -> 0xFF2563EB; // Naval Pier blue
                default -> 0xFF22C55E; // Vehicle Depot green
            };
            int frame = hovered ? 0xFFFFFFFF : (pm.occupied() ? 0xFFF59E0B : (pm.own() ? baseCol : 0xFF64748B));
            String glyph = switch (pm.kind()) {
                case 1 -> "R";
                case 2 -> "P";
                default -> "D";
            };

            // Diamond-ish chamfered square pad badge
            g.fill(-HALF - 1, -HALF - 1, HALF + 2, HALF + 2, 0x88000000);
            g.fill(-HALF, -HALF, HALF, HALF, frame);
            g.fill(-HALF + 1, -HALF + 1, HALF - 1, HALF - 1, 0xE6101620);

            Minecraft mc = Minecraft.getInstance();
            int gw = mc.font.width(glyph);
            g.drawString(mc.font, glyph, -gw / 2, -4, baseCol, false);

            // Mini FE power bar along bottom when loaded
            if (pm.fuelPct() >= 0) {
                int barY = HALF + 1;
                g.fill(-HALF, barY, HALF, barY + 2, 0xFF1F2937);
                int fill = Math.round((HALF * 2) * Math.max(0, Math.min(100, pm.fuelPct())) / 100.0F);
                if (fill > 0) {
                    int fc = pm.fuelPct() > 40 ? 0xFF4ADE80 : (pm.fuelPct() > 15 ? 0xFFFACC15 : 0xFFEF4444);
                    g.fill(-HALF, barY, -HALF + fill, barY + 2, fc);
                }
            }

            if (hovered) {
                String name = switch (pm.kind()) {
                    case 1 -> "Airfield Runway";
                    case 2 -> "Naval Pier";
                    default -> "Vehicle Depot";
                };
                List<Component> lines = new ArrayList<>();
                lines.add(Component.literal(name + " [" + pm.pos().getX() + ", " + pm.pos().getZ() + "]")
                        .withStyle(ChatFormatting.AQUA));
                lines.add(Component.literal(pm.occupied() ? "Status: OCCUPIED" : "Status: FREE")
                        .withStyle(pm.occupied() ? ChatFormatting.GOLD : ChatFormatting.GREEN));
                if (pm.fuelPct() >= 0) {
                    lines.add(Component.literal("FE Power: " + pm.fuelPct() + "%")
                            .withStyle(pm.fuelPct() > 25 ? ChatFormatting.GREEN : ChatFormatting.RED));
                }
                int yOff = -HALF - 6 - lines.size() * 10;
                for (Component line : lines) {
                    int lw = mc.font.width(line);
                    g.fill(-lw / 2 - 2, yOff - 1, lw / 2 + 2, yOff + 9, 0xC8101216);
                    g.drawString(mc.font, line, -lw / 2, yOff, 0xFFFFFFFF, false);
                    yOff += 10;
                }
            }

            pose.popPose();
            return true;
        }

        @Override
        public int getOrder() {
            return 280;
        }

        @Override
        public void renderElementShadow(DepotPadMarker pm, boolean hovered, float optionalScale,
                                        double partialX, double partialY,
                                        ElementRenderInfo renderInfo, GuiGraphics g,
                                        BufferSource vanillaBufferSource,
                                        MultiTextureRenderTypeRendererProvider multiTextureRenderTypeRenderers) {
        }

        @Override
        public boolean shouldRender(ElementRenderLocation location, boolean shadow) {
            return !shadow;
        }
    }

    public static final class Provider extends ElementRenderProvider<DepotPadMarker, Ctx> {
        private Iterator<DepotPadMarker> iterator;

        @Override
        public void begin(ElementRenderLocation location, Ctx context) {
            this.iterator = UnitMarkerStore.depotPadMarkers().iterator();
        }

        @Override
        public boolean hasNext(ElementRenderLocation location, Ctx context) {
            return this.iterator != null && this.iterator.hasNext();
        }

        @Override
        public DepotPadMarker getNext(ElementRenderLocation location, Ctx context) {
            return this.iterator.next();
        }

        @Override
        public void end(ElementRenderLocation location, Ctx context) {
            this.iterator = null;
        }
    }

    public static final class Reader extends ElementReader<DepotPadMarker, Ctx, Renderer> {
        @Override
        public boolean isHidden(DepotPadMarker pm, Ctx context) {
            String dim = UnitMarkerStore.depotDimension();
            return context.mapDimId != null && !context.mapDimId.isEmpty() && !context.mapDimId.equals(dim);
        }

        @Override
        public double getRenderX(DepotPadMarker pm, Ctx context, float partialTicks) {
            return pm.pos().getX() + 0.5D;
        }

        @Override
        public double getRenderZ(DepotPadMarker pm, Ctx context, float partialTicks) {
            return pm.pos().getZ() + 0.5D;
        }

        @Override
        public boolean isInteractable(ElementRenderLocation location, DepotPadMarker pm) {
            return true;
        }

        @Override
        public int getInteractionBoxLeft(DepotPadMarker pm, Ctx context, float partialTicks) {
            return -HIT_BOX;
        }

        @Override
        public int getInteractionBoxRight(DepotPadMarker pm, Ctx context, float partialTicks) {
            return HIT_BOX;
        }

        @Override
        public int getInteractionBoxTop(DepotPadMarker pm, Ctx context, float partialTicks) {
            return -HIT_BOX;
        }

        @Override
        public int getInteractionBoxBottom(DepotPadMarker pm, Ctx context, float partialTicks) {
            return HIT_BOX;
        }

        @Override
        public int getRenderBoxLeft(DepotPadMarker pm, Ctx context, float partialTicks) {
            return -RENDER_BOX - 70;
        }

        @Override
        public int getRenderBoxRight(DepotPadMarker pm, Ctx context, float partialTicks) {
            return RENDER_BOX + 70;
        }

        @Override
        public int getRenderBoxTop(DepotPadMarker pm, Ctx context, float partialTicks) {
            return -RENDER_BOX - 44;
        }

        @Override
        public int getRenderBoxBottom(DepotPadMarker pm, Ctx context, float partialTicks) {
            return RENDER_BOX + 8;
        }

        @Override
        public int getLeftSideLength(DepotPadMarker pm, Minecraft mc) {
            return 0;
        }

        @Override
        public String getMenuName(DepotPadMarker pm) {
            return "Pad " + pm.pos().getX() + ", " + pm.pos().getZ();
        }

        @Override
        public String getFilterName(DepotPadMarker pm) {
            return getMenuName(pm);
        }

        @Override
        public int getMenuTextFillLeftPadding(DepotPadMarker pm) {
            return 0;
        }

        @Override
        public int getRightClickTitleBackgroundColor(DepotPadMarker pm) {
            return 0xFF1E242C;
        }

        @Override
        public boolean shouldScaleBoxWithOptionalScale() {
            return true;
        }

        @Override
        public boolean isRightClickValid(DepotPadMarker pm) {
            return false;
        }
    }
}
