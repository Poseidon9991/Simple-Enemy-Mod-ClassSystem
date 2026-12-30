package com.poseidon.sem_classsystem.client.xaero;

import com.mojang.blaze3d.vertex.PoseStack;
import com.poseidon.sem_classsystem.client.TacticalMapIcons;
import com.poseidon.sem_classsystem.client.UnitMarkerStore;
import com.poseidon.sem_classsystem.map.VehicleMarker;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.renderer.MultiBufferSource.BufferSource;
import net.minecraft.resources.ResourceKey;
import net.minecraft.world.level.Level;
import xaero.common.graphics.renderer.multitexture.MultiTextureRenderTypeRendererProvider;
import xaero.hud.minimap.element.render.MinimapElementReader;
import xaero.hud.minimap.element.render.MinimapElementRenderInfo;
import xaero.hud.minimap.element.render.MinimapElementRenderLocation;
import xaero.hud.minimap.element.render.MinimapElementRenderProvider;
import xaero.hud.minimap.element.render.MinimapElementRenderer;

import java.util.Iterator;

// Minimap twin of VehicleMarkerElements so vehicles remain visible on the HUD
// minimap when mounted crew icons are hidden inside them.
public final class VehicleMinimapElements {

    private static final int RENDER_BOX = 10;

    public static final Renderer INSTANCE = new Renderer();

    private VehicleMinimapElements() {}

    public static final class Ctx {
        String mapDimId = "";
    }

    public static final class Renderer extends MinimapElementRenderer<VehicleMarker, Ctx> {

        private Renderer() {
            super(new Reader(), new Provider(), new Ctx());
        }

        @Override
        public void preRender(MinimapElementRenderInfo info, BufferSource buffers,
                              MultiTextureRenderTypeRendererProvider provider) {
            ResourceKey<Level> dim = info.mapDimension != null
                    ? info.mapDimension : info.renderEntityDimension;
            this.context.mapDimId = dim != null ? dim.location().toString() : "";
        }

        @Override
        public void postRender(MinimapElementRenderInfo info, BufferSource buffers,
                               MultiTextureRenderTypeRendererProvider provider) {
        }

        @Override
        public boolean renderElement(VehicleMarker vm, boolean hovered, boolean cave,
                                     double optionalDepth, float optionalScale,
                                     double partialX, double partialY,
                                     MinimapElementRenderInfo info,
                                     GuiGraphics guiGraphics, BufferSource buffers) {
            PoseStack pose = guiGraphics.pose();
            pose.pushPose();
            pose.translate(0.0D, 0.0D, optionalDepth);
            pose.scale(Math.max(optionalScale, 0.60F), Math.max(optionalScale, 0.60F), 1.0F);

            TacticalMapIcons.renderVehicleIcon(guiGraphics, vm, false, false, false, hovered);

            pose.popPose();
            return true;
        }

        @Override
        public boolean shouldRender(MinimapElementRenderLocation location) {
            return location == MinimapElementRenderLocation.OVER_MINIMAP;
        }

        @Override
        public int getOrder() {
            return 105;
        }
    }

    private static final class Provider extends MinimapElementRenderProvider<VehicleMarker, Ctx> {
        private Iterator<VehicleMarker> iterator;

        @Override
        public void begin(MinimapElementRenderLocation location, Ctx context) {
            this.iterator = UnitMarkerStore.vehicleMarkers().iterator();
        }

        @Override
        public boolean hasNext(MinimapElementRenderLocation location, Ctx context) {
            return this.iterator != null && this.iterator.hasNext();
        }

        @Override
        public VehicleMarker getNext(MinimapElementRenderLocation location, Ctx context) {
            return this.iterator.next();
        }

        @Override
        public void end(MinimapElementRenderLocation location, Ctx context) {
            this.iterator = null;
        }
    }

    private static final class Reader extends MinimapElementReader<VehicleMarker, Ctx> {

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
        public double getRenderY(VehicleMarker vm, Ctx context, float partialTicks) {
            return vm.y();
        }

        @Override
        public double getRenderZ(VehicleMarker vm, Ctx context, float partialTicks) {
            return vm.z();
        }

        @Override
        public boolean isInteractable(MinimapElementRenderLocation location, VehicleMarker vm) {
            return false;
        }

        @Override
        public int getInteractionBoxLeft(VehicleMarker vm, Ctx context, float partialTicks) {
            return 0;
        }

        @Override
        public int getInteractionBoxRight(VehicleMarker vm, Ctx context, float partialTicks) {
            return 0;
        }

        @Override
        public int getInteractionBoxTop(VehicleMarker vm, Ctx context, float partialTicks) {
            return 0;
        }

        @Override
        public int getInteractionBoxBottom(VehicleMarker vm, Ctx context, float partialTicks) {
            return 0;
        }

        @Override
        public int getRenderBoxLeft(VehicleMarker vm, Ctx context, float partialTicks) {
            return -RENDER_BOX;
        }

        @Override
        public int getRenderBoxRight(VehicleMarker vm, Ctx context, float partialTicks) {
            return RENDER_BOX;
        }

        @Override
        public int getRenderBoxTop(VehicleMarker vm, Ctx context, float partialTicks) {
            return -RENDER_BOX;
        }

        @Override
        public int getRenderBoxBottom(VehicleMarker vm, Ctx context, float partialTicks) {
            return RENDER_BOX;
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
    }
}
