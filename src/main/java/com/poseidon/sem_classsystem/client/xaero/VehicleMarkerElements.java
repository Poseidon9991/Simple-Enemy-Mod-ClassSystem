package com.poseidon.sem_classsystem.client.xaero;

import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.vertex.PoseStack;
import com.poseidon.sem_classsystem.client.TacticalMapIcons;
import com.poseidon.sem_classsystem.client.UnitMarkerStore;
import com.poseidon.sem_classsystem.map.VehicleMarker;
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

// Ground vehicle, mortar, and emplacement icons on Xaero's World Map.
public final class VehicleMarkerElements {

    private static final int HALF = 10;
    private static final int HIT_BOX = 13;
    private static final int RENDER_BOX = 17;

    public static final Renderer INSTANCE = new Renderer();

    private VehicleMarkerElements() {}

    public static final class Ctx {
        String mapDimId = "";
    }

    public static final class Renderer extends ElementRenderer<VehicleMarker, Ctx, Renderer> {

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
        public boolean renderElement(VehicleMarker vm, boolean hovered, double optionalDepth,
                                     float optionalScale, double partialX, double partialY,
                                     ElementRenderInfo renderInfo, GuiGraphics guiGraphics,
                                     BufferSource vanillaBufferSource,
                                     MultiTextureRenderTypeRendererProvider multiTextureRenderTypeRenderers) {
            PoseStack pose = guiGraphics.pose();
            pose.pushPose();
            pose.translate(partialX, partialY, optionalDepth);
            pose.scale(optionalScale, optionalScale, 1.0F);

            boolean crewSelected = UnitMarkerStore.hasSelectedOwnCrew(vm);
            boolean vehSelected = UnitMarkerStore.isVehicleSelected(vm);
            TacticalMapIcons.renderVehicleIcon(guiGraphics, vm, true, crewSelected, vehSelected, hovered);

            Minecraft mc = Minecraft.getInstance();
            int barY = vm.crewAllegiance() == 2 ? (HALF + 3) : (HALF + 2);

            // Compact live status pip + mini tag below HP bar for notable own vehicle states
            String status = vm.statusTag() != null ? vm.statusTag() : "";
            if (vm.crewAllegiance() == 1 && (!status.isEmpty() || vm.radarLinked())) {
                int dotCol = switch (status) {
                    case "EVADING", "DOGFIGHT", "NO FUEL" -> 0xFFFF4444;
                    case "COBRA" -> 0xFFFF66CC;
                    case "RTB", "SCOOT", "RAPPEL" -> 0xFFFFB833;
                    case "PARKED" -> 0xFF9CA3AF;
                    default -> 0;
                };
                String pillText = status;
                if (dotCol == 0 && vm.radarLinked()) {
                    dotCol = 0xFF38BDF8;
                    pillText = "LINKED";
                }
                if (dotCol != 0) {
                    int tagY = barY + 4;
                    float s = 0.62F;
                    int tw = Math.round(mc.font.width(pillText) * s);
                    int pillHalf = Math.max(HALF, (tw + 7) / 2);
                    guiGraphics.fill(-pillHalf - 1, tagY - 1, pillHalf + 1, tagY + 6, 0xC80D1117);
                    guiGraphics.fill(-pillHalf + 1, tagY + 1, -pillHalf + 4, tagY + 4, dotCol);
                    pose.pushPose();
                    pose.scale(s, s, 1.0F);
                    guiGraphics.drawString(mc.font, pillText,
                            Math.round((-pillHalf + 6) / s),
                            Math.round(tagY / s),
                            dotCol, false);
                    pose.popPose();
                }
            }

            // Hover tooltip
            if (hovered) {
                List<Component> lines = new ArrayList<>();
                lines.add(Component.literal("[" + vm.roleTag() + "] " + vm.label())
                        .withStyle(ChatFormatting.GOLD));
                if (vm.radarLocked()) {
                    lines.add(Component.literal("\u2605 RADAR / MISSILE LOCKED")
                            .withStyle(ChatFormatting.RED, ChatFormatting.BOLD));
                }
                if (vm.radarLinked()) {
                    lines.add(Component.literal("\u26A1 RADAR DATALINK ACTIVE")
                            .withStyle(ChatFormatting.AQUA));
                }
                if (!vm.isMortar()) {
                    lines.add(Component.literal("Crew: " + vm.crewCount() + "/" + vm.maxCrew())
                            .withStyle(ChatFormatting.GRAY));
                }
                lines.add(Component.literal("HP: " + Math.round(vm.hpFrac() * 100.0F) + "%")
                        .withStyle(vm.hpFrac() > 0.5F ? ChatFormatting.GREEN : ChatFormatting.RED));
                if (!status.isEmpty()) {
                    ChatFormatting statusColor = switch (status) {
                        case "EVADING", "DOGFIGHT", "NO FUEL" -> ChatFormatting.RED;
                        case "COBRA" -> ChatFormatting.LIGHT_PURPLE;
                        case "RTB", "SCOOT", "REARM" -> ChatFormatting.GOLD;
                        case "CAP", "PATROL", "SAILING" -> ChatFormatting.AQUA;
                        case "PARKED", "HOVER" -> ChatFormatting.GREEN;
                        default -> ChatFormatting.YELLOW;
                    };
                    lines.add(Component.literal("Status: " + status).withStyle(statusColor));
                }
                if ("PLANE".equals(vm.roleTag()) && vm.crewAllegiance() == 1) {
                    String modeText = switch (vm.airMode()) {
                        case 1 -> "Mode: CAP (Air Only)";
                        case 2 -> "Mode: CAS (Ground Only)";
                        default -> "Mode: Multirole";
                    };
                    ChatFormatting modeColor = switch (vm.airMode()) {
                        case 1 -> ChatFormatting.AQUA;
                        case 2 -> ChatFormatting.RED;
                        default -> ChatFormatting.GREEN;
                    };
                    lines.add(Component.literal(modeText).withStyle(modeColor));
                }
                if (vm.fuelPct() >= 0) {
                    ChatFormatting fuelColor = vm.fuelPct() > 40 ? ChatFormatting.GREEN
                            : (vm.fuelPct() >= 20 ? ChatFormatting.YELLOW : ChatFormatting.RED);
                    lines.add(Component.literal("Fuel: " + vm.fuelPct() + "%").withStyle(fuelColor));
                }
                if (vm.lowAmmo()) {
                    lines.add(Component.literal("Ammo: LOW (RTB/Resupply)")
                            .withStyle(ChatFormatting.RED));
                }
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
                boolean hasSelection = !UnitMarkerStore.selectedUnitIds().isEmpty();
                if (vm.ownedCrewIds() != null && vm.ownedCrewIds().length > 0 && !isDrone) {
                    if (crewSelected) {
                        lines.add(Component.literal("Right-Click: Orders | Right-Click Target: Attack")
                                .withStyle(ChatFormatting.AQUA));
                    } else if (hasSelection) {
                        lines.add(Component.literal("Shift+Click: Multi-Select | Right-Click: Attack / Orders")
                                .withStyle(ChatFormatting.AQUA));
                    } else {
                        lines.add(Component.literal("Left/Right-Click: Select Crew | Shift+Click: Multi-Select")
                                .withStyle(ChatFormatting.AQUA));
                    }
                } else if (isDrone) {
                    lines.add(Component.literal(vm.crewAllegiance() == 2
                                    ? (hasSelection ? "Hostile Drone (Right-Click: Attack)" : "Hostile Drone")
                                    : (hasSelection ? "AI Drone (Right-Click: Attack / Operate)" : "AI / Linked Drone"))
                            .withStyle(ChatFormatting.AQUA));
                } else if (hasSelection) {
                    lines.add(Component.literal(vm.crewAllegiance() == 2
                                    ? "Right-Click: Attack Vehicle"
                                    : (vm.crewAllegiance() == 3
                                    ? "Right-Click: Attack Ally Vehicle"
                                    : (vm.isMortar()
                                    ? "Right-Click: Man or Attack"
                                    : "Right-Click: Board or Attack")))
                            .withStyle(vm.crewAllegiance() == 2 || vm.crewAllegiance() == 3
                                    ? ChatFormatting.RED : ChatFormatting.YELLOW));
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

    public static final class Provider extends ElementRenderProvider<VehicleMarker, Ctx> {
        private Iterator<VehicleMarker> iterator;

        @Override
        public void begin(ElementRenderLocation location, Ctx context) {
            this.iterator = UnitMarkerStore.vehicleMarkers().iterator();
        }

        @Override
        public boolean hasNext(ElementRenderLocation location, Ctx context) {
            return this.iterator != null && this.iterator.hasNext();
        }

        @Override
        public VehicleMarker getNext(ElementRenderLocation location, Ctx context) {
            return this.iterator.next();
        }

        @Override
        public void end(ElementRenderLocation location, Ctx context) {
            this.iterator = null;
        }
    }

    public static final class Reader extends ElementReader<VehicleMarker, Ctx, Renderer> {
        @Override
        public boolean isHidden(VehicleMarker vm, Ctx context) {
            return context.mapDimId != null && !context.mapDimId.isEmpty()
                    && !context.mapDimId.equals(vm.dimension());
        }

        @Override
        public double getRenderX(VehicleMarker vm, Ctx context, float partialTicks) {
            return vm.x();
        }

        @Override
        public double getRenderZ(VehicleMarker vm, Ctx context, float partialTicks) {
            return vm.z();
        }

        @Override
        public boolean isInteractable(ElementRenderLocation location, VehicleMarker vm) {
            return true;
        }

        @Override
        public int getInteractionBoxLeft(VehicleMarker vm, Ctx context, float partialTicks) {
            return -HIT_BOX;
        }

        @Override
        public int getInteractionBoxRight(VehicleMarker vm, Ctx context, float partialTicks) {
            return HIT_BOX;
        }

        @Override
        public int getInteractionBoxTop(VehicleMarker vm, Ctx context, float partialTicks) {
            return -HIT_BOX;
        }

        @Override
        public int getInteractionBoxBottom(VehicleMarker vm, Ctx context, float partialTicks) {
            return HIT_BOX;
        }

        @Override
        public int getRenderBoxLeft(VehicleMarker vm, Ctx context, float partialTicks) {
            return -RENDER_BOX - 70;
        }

        @Override
        public int getRenderBoxRight(VehicleMarker vm, Ctx context, float partialTicks) {
            return RENDER_BOX + 70;
        }

        @Override
        public int getRenderBoxTop(VehicleMarker vm, Ctx context, float partialTicks) {
            return -RENDER_BOX - 110;
        }

        @Override
        public int getRenderBoxBottom(VehicleMarker vm, Ctx context, float partialTicks) {
            return RENDER_BOX + 14;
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

        @Override
        public boolean isRightClickValid(VehicleMarker vm) {
            return false;
        }
    }
}
