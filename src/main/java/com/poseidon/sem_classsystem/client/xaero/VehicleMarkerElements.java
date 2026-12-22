package com.poseidon.sem_classsystem.client.xaero;

import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.vertex.PoseStack;
import com.poseidon.sem_classsystem.client.UnitMarkerStore;
import com.poseidon.sem_classsystem.map.VehicleMarker;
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

// Ground vehicle, mortar, and emplacement icons on Xaero's World Map.
public final class VehicleMarkerElements {

    private static final int HALF = 10;
    private static final int HIT_BOX = 13;
    private static final int RENDER_BOX = 17;

    public static final Renderer INSTANCE = new Renderer();

    private VehicleMarkerElements() {}

    static int roleColor(VehicleMarker vm) {
        return switch (vm.roleTag()) {
            case "TANK" -> 0xFFE69F00;
            case "IFV" -> 0xFF56B4E9;
            case "SPAA" -> 0xFF009E73;
            case "ARTY" -> 0xFFD55E00;
            case "MORTAR" -> 0xFFF0E442;
            case "TOW" -> 0xFFCC79A7;
            case "DRONE" -> 0xFF55EEFF;
            case "HELI" -> 0xFF38BDF8;
            default -> 0xFFAAAAAA;
        };
    }

    static String shortGlyph(VehicleMarker vm) {
        return switch (vm.roleTag()) {
            case "TANK" -> "TK";
            case "IFV" -> "IF";
            case "SPAA" -> "AA";
            case "ARTY" -> "AR";
            case "MORTAR" -> "MT";
            case "TOW" -> "AT";
            case "DRONE" -> "DR";
            case "HELI" -> "HL";
            default -> "VH";
        };
    }

    public static final class Renderer extends ElementRenderer<VehicleMarker, Void, Renderer> {

        private Renderer() {
            super(null, new Provider(), new Reader());
        }

        @Override
        public void preRender(ElementRenderInfo renderInfo, BufferSource vanillaBufferSource,
                              MultiTextureRenderTypeRendererProvider multiTextureRenderTypeRenderers,
                              boolean shadow) {
            RenderSystem.enableBlend();
        }

        @Override
        public void postRender(ElementRenderInfo renderInfo, BufferSource vanillaBufferSource,
                               MultiTextureRenderTypeRendererProvider multiTextureRenderTypeRenderers,
                               boolean shadow) {
        }

        @Override
        public boolean renderElement(VehicleMarker vm, boolean hovered, double optionalDepth,
                                     float optionalScale, double partialX, double partialY,
                                     ElementRenderInfo renderInfo, GuiGraphics guiGraphics,
                                     BufferSource vanillaBufferSource,
                                     MultiTextureRenderTypeRendererProvider multiTextureRenderTypeRenderers) {
            PoseStack pose = guiGraphics.pose();
            pose.pushPose();
            pose.translate(partialX, partialY, optionalDepth);
            pose.scale(optionalScale, optionalScale, 1.0F);

            int col = roleColor(vm);
            int bg = 0xE6141820;
            int allegFrame = switch (vm.crewAllegiance()) {
                case 1 -> 0xFF3BF59C; // own crew
                case 3 -> 0xFF3FA8FF; // friendly / teammate crew
                case 2 -> 0xFFFF3636; // hostile crew
                default -> col;       // empty / ready to board
            };
            boolean crewSelected = UnitMarkerStore.hasSelectedOwnCrew(vm);
            boolean vehSelected = UnitMarkerStore.isVehicleSelected(vm);
            int frame = hovered ? 0xFFFFFFFF : (crewSelected ? 0xFF66FFEE : (vehSelected ? 0xFFFFDD55 : allegFrame));

            // Drop shadow (same visual weight as UnitMarkerElements)
            guiGraphics.fill(-HALF - 1, -HALF - 1, HALF + 2, HALF + 2, 0x88000000);
            guiGraphics.fill(-HALF, -HALF - 2, HALF, HALF + 3, 0x55000000);
            guiGraphics.fill(-HALF - 2, -HALF, HALF + 3, HALF, 0x55000000);

            if (crewSelected || vehSelected) {
                int selCol = crewSelected ? 0xFF66FFEE : 0xFFFFDD55;
                int b = HIT_BOX + 2;
                int len = 5;
                guiGraphics.fill(-b, -b, -b + len, -b + 2, selCol);
                guiGraphics.fill(-b, -b, -b + 2, -b + len, selCol);
                guiGraphics.fill(b - len, -b, b, -b + 2, selCol);
                guiGraphics.fill(b - 2, -b, b, -b + len, selCol);
                guiGraphics.fill(-b, b - 2, -b + len, b, selCol);
                guiGraphics.fill(-b, b - len, -b + 2, b, selCol);
                guiGraphics.fill(b - len, b - 2, b, b, selCol);
                guiGraphics.fill(b - 2, b - len, b, b, selCol);
            } else if (hovered) {
                int b = HIT_BOX + 1;
                guiGraphics.fill(-b, -b, b, -b + 1, 0x50FFFFFF);
                guiGraphics.fill(-b, b - 1, b, b, 0x50FFFFFF);
                guiGraphics.fill(-b, -b, -b + 1, b, 0x50FFFFFF);
                guiGraphics.fill(b - 1, -b, b, b, 0x50FFFFFF);
            }

            // Chamfered military frame + armored fill + role-colored top band
            guiGraphics.fill(-HALF, -HALF - 1, HALF, HALF + 1, frame);
            guiGraphics.fill(-HALF - 1, -HALF, HALF + 1, HALF, frame);
            guiGraphics.fill(-HALF + 1, -HALF, HALF - 1, HALF, bg);
            guiGraphics.fill(-HALF, -HALF + 1, HALF, HALF - 1, bg);
            guiGraphics.fill(-HALF + 1, -HALF, HALF - 1, -HALF + 3, col);
            guiGraphics.fill(-HALF + 1, HALF - 1, HALF - 1, HALF, 0x44000000);

            Minecraft mc = Minecraft.getInstance();
            String glyph = shortGlyph(vm);
            int gw = mc.font.width(glyph);
            guiGraphics.drawString(mc.font, glyph, -gw / 2 + 1, -2, 0xAA000000, false);
            guiGraphics.drawString(mc.font, glyph, -gw / 2, -3, 0xFFF8FAFC, false);

            // Framed HP bar under icon (matches UnitMarkerElements)
            int barY = HALF + 2;
            guiGraphics.fill(-HALF - 1, barY - 1, HALF + 1, barY + 3, 0xCC0A0D12);
            guiGraphics.fill(-HALF, barY, HALF, barY + 2, 0xFF282C34);
            int hpFill = Math.round(HALF * 2 * Math.max(0.0F, Math.min(1.0F, vm.hpFrac())));
            if (hpFill > 0) {
                int c = vm.hpFrac() > 0.5F ? 0xFF44F288
                        : vm.hpFrac() > 0.25F ? 0xFFFFD84A : 0xFFFF4444;
                guiGraphics.fill(-HALF, barY, -HALF + hpFill, barY + 2, c);
            }

            // Crew badge chip at top-right corner when manned
            String crew = vm.isMortar() ? "" : (vm.crewCount() + "/" + vm.maxCrew());
            if (!crew.isEmpty()) {
                pose.pushPose();
                pose.scale(0.68F, 0.68F, 1.0F);
                int cw = mc.font.width(crew);
                guiGraphics.drawString(mc.font, crew, Math.round(HALF / 0.68F) - cw + 1, Math.round(-HALF / 0.68F) + 5, 0xFFDDDDDD, false);
                pose.popPose();
            }

            // Hover tooltip
            if (hovered) {
                List<Component> lines = new ArrayList<>();
                lines.add(Component.literal("[" + vm.roleTag() + "] " + vm.label())
                        .withStyle(ChatFormatting.GOLD));
                if (!vm.isMortar()) {
                    lines.add(Component.literal("Crew: " + vm.crewCount() + "/" + vm.maxCrew())
                            .withStyle(ChatFormatting.GRAY));
                }
                lines.add(Component.literal("HP: " + Math.round(vm.hpFrac() * 100.0F) + "%")
                        .withStyle(vm.hpFrac() > 0.5F ? ChatFormatting.GREEN : ChatFormatting.RED));
                if (vm.maxFireRange() > 0.0F) {
                    lines.add(Component.literal("Max Range: " + Math.round(vm.maxFireRange()) + "m")
                            .withStyle(ChatFormatting.GOLD));
                }
                if (vm.crewAllegiance() == 3) {
                    lines.add(Component.literal("Friendly / Teammate")
                            .withStyle(ChatFormatting.AQUA));
                } else if (vm.crewAllegiance() == 2) {
                    lines.add(Component.literal("Hostile")
                            .withStyle(ChatFormatting.RED));
                }
                boolean isDrone = "DRONE".equals(vm.roleTag());
                if (vm.ownedCrewIds() != null && vm.ownedCrewIds().length > 0 && !isDrone) {
                    lines.add(Component.literal("Left-Click: Select Crew | Right-Click: Dismount")
                            .withStyle(ChatFormatting.AQUA));
                } else if (isDrone) {
                    lines.add(Component.literal(vm.crewAllegiance() == 2 ? "Hostile Drone" : "AI / Linked Drone")
                            .withStyle(ChatFormatting.AQUA));
                } else if (vm.crewAllegiance() != 2 && !UnitMarkerStore.selectedUnitIds().isEmpty()) {
                    lines.add(Component.literal(vm.isMortar()
                                    ? "Right-Click: Order Selected to Man"
                                    : "Right-Click: Order Selected to Board")
                            .withStyle(ChatFormatting.YELLOW));
                } else if (vm.crewAllegiance() != 2) {
                    lines.add(Component.literal("Left-Click: Select Vehicle")
                            .withStyle(ChatFormatting.GRAY));
                }
                int yOff = -HALF - 6 - lines.size() * 10;
                for (Component line : lines) {
                    int lw = mc.font.width(line);
                    guiGraphics.fill(-lw / 2 - 2, yOff - 1, lw / 2 + 2, yOff + 9, 0xC8101216);
                    guiGraphics.drawString(mc.font, line, -lw / 2, yOff, 0xFFFFFFFF, false);
                    yOff += 10;
                }
            }

            pose.popPose();
            return true;
        }

        @Override
        public int getOrder() {
            return 310;
        }

        @Override
        public void renderElementShadow(VehicleMarker vm, boolean hovered, float optionalScale,
                                        double partialX, double partialY,
                                        ElementRenderInfo renderInfo, GuiGraphics guiGraphics,
                                        BufferSource vanillaBufferSource,
                                        MultiTextureRenderTypeRendererProvider multiTextureRenderTypeRenderers) {
        }

        @Override
        public boolean shouldRender(ElementRenderLocation location, boolean shadow) {
            return !shadow;
        }
    }

    public static final class Provider extends ElementRenderProvider<VehicleMarker, Void> {
        private List<VehicleMarker> active = List.of();
        private String dim = "";

        private int index = 0;

        @Override
        public void begin(ElementRenderLocation location, Void context) {
            Minecraft mc = Minecraft.getInstance();
            this.dim = mc.level != null ? mc.level.dimension().location().toString() : "";
            List<VehicleMarker> filtered = new ArrayList<>();
            for (VehicleMarker vm : UnitMarkerStore.vehicleMarkers()) {
                if (vm.dimension().equals(this.dim)) {
                    filtered.add(vm);
                }
            }
            this.active = filtered;
            this.index = 0;
        }

        @Override
        public boolean hasNext(ElementRenderLocation location, Void context) {
            return this.index < this.active.size();
        }

        @Override
        public VehicleMarker getNext(ElementRenderLocation location, Void context) {
            return this.active.get(this.index++);
        }

        @Override
        public void end(ElementRenderLocation location, Void context) {
            this.active = List.of();
            this.index = 0;
        }
    }

    public static final class Reader extends ElementReader<VehicleMarker, Void, Renderer> {
        @Override
        public boolean isHidden(VehicleMarker vm, Void context) {
            return false;
        }

        @Override
        public double getRenderX(VehicleMarker vm, Void context, float partialTicks) {
            return vm.x();
        }

        @Override
        public double getRenderZ(VehicleMarker vm, Void context, float partialTicks) {
            return vm.z();
        }

        @Override
        public int getInteractionBoxLeft(VehicleMarker vm, Void context, float partialTicks) {
            return -HIT_BOX;
        }

        @Override
        public int getInteractionBoxRight(VehicleMarker vm, Void context, float partialTicks) {
            return HIT_BOX;
        }

        @Override
        public int getInteractionBoxTop(VehicleMarker vm, Void context, float partialTicks) {
            return -HIT_BOX;
        }

        @Override
        public int getInteractionBoxBottom(VehicleMarker vm, Void context, float partialTicks) {
            return HIT_BOX;
        }

        @Override
        public int getRenderBoxLeft(VehicleMarker vm, Void context, float partialTicks) {
            return -RENDER_BOX - 70;
        }

        @Override
        public int getRenderBoxRight(VehicleMarker vm, Void context, float partialTicks) {
            return RENDER_BOX + 70;
        }

        @Override
        public int getRenderBoxTop(VehicleMarker vm, Void context, float partialTicks) {
            return -RENDER_BOX - 70;
        }

        @Override
        public int getRenderBoxBottom(VehicleMarker vm, Void context, float partialTicks) {
            return RENDER_BOX + 8;
        }

        @Override
        public int getLeftSideLength(VehicleMarker vm, Minecraft mc) {
            return 0;
        }

        @Override
        public String getMenuName(VehicleMarker vm) {
            return "[" + vm.roleTag() + "] " + vm.label();
        }

        @Override
        public String getFilterName(VehicleMarker vm) {
            return getMenuName(vm);
        }

        @Override
        public int getMenuTextFillLeftPadding(VehicleMarker vm) {
            return 0;
        }

        @Override
        public int getRightClickTitleBackgroundColor(VehicleMarker vm) {
            return 0xFF1E242C;
        }

        @Override
        public boolean shouldScaleBoxWithOptionalScale() {
            return true;
        }

        public int getOrder() {
            return 450;
        }

        @Override
        public boolean isRightClickValid(VehicleMarker vm) {
            return false;
        }

        public ResourceKey<Level> getDimension(VehicleMarker vm) {
            return null;
        }
    }
}
