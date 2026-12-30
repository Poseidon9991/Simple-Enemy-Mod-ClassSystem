// Mixin.client package - map command half: selection, orders, claim overlay
package com.poseidon.sem_classsystem.mixin.client;

import com.poseidon.sem_classsystem.client.UnitMarkerStore;
import com.poseidon.sem_classsystem.client.UiSounds;
import com.poseidon.sem_classsystem.client.xaero.LineOrder;
import com.poseidon.sem_classsystem.client.xaero.RoutePlot;
import com.poseidon.sem_classsystem.client.xaero.SemcsOrderOption;
import com.poseidon.sem_classsystem.client.xaero.UnitMarkerElements;
import com.poseidon.sem_classsystem.map.UnitMarker;
import net.minecraft.ChatFormatting;
import net.minecraft.client.Minecraft;
import net.minecraft.core.BlockPos;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceKey;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.Vec3;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;
import xaero.map.MapProcessor;
import xaero.map.element.HoveredMapElementHolder;
import xaero.map.gui.GuiMap;
import xaero.map.gui.dropdown.rightclick.GuiRightClickMenu;
import xaero.map.gui.dropdown.rightclick.RightClickOption;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

// Left-click a unit marker to select it (OWN) or designate it (HOSTILE),
// middle-drag to box-select your squad, right-click the map for orders and
// chunk claims. Claimed chunks paint as translucent squares.
//
// Selection rides on mapClicked (Xaero resolves the hovered element into
// `viewed` first). The order entries ride on getRightClickOptions, which
// rebuilds the list per click with the clicked block in rightClickX/Y/Z.
//
// Lives in sem_classsystem.xaero.mixins.json (required:false +
// XaeroSemcsMixinPlugin): Xaero is optional, and the main config is
// required:true - a missing map mod must not become a startup crash.
@Mixin(value = GuiMap.class, remap = false)
public abstract class MixinSemcsGuiMap extends Screen {

    protected MixinSemcsGuiMap(Component title) {
        super(title);
    }

    @Shadow
    private HoveredMapElementHolder<?, ?> viewed;

    @Shadow
    private int rightClickX;

    @Shadow
    private int rightClickY;

    @Shadow
    private int rightClickZ;

    @Shadow
    private ResourceKey<Level> rightClickDim;

    @Shadow
    private double cameraX;

    @Shadow
    private double cameraZ;

    @Shadow
    private double scale;

    @Shadow
    private double screenScale;

    // Xaero's open menus - while any is up a click belongs to it, not to us.
    @Shadow
    private GuiRightClickMenu rightClickMenu;

    @Shadow
    public boolean waypointMenu;

    @Shadow
    public boolean playersMenu;

    // The block under the cursor and the map backend (for the viewed
    // dimension) - drag orders anchor to world coords so they survive pans.
    @Shadow
    private int mouseBlockPosX;

    @Shadow
    private int mouseBlockPosY;

    @Shadow
    private int mouseBlockPosZ;

    @Shadow
    private MapProcessor mapProcessor;

    // Xaero's "no surface height known" sentinel - unexplored tile/cave mode.
    @Unique
    private static final int SEMCS$NO_HEIGHT = 32767;

    // Middle-drag box select: press anchors a screen-space corner, release
    // catches every own marker inside. Instance state - dies with the screen.
    @Unique
    private boolean semcs$boxSelecting;

    @Unique
    private double semcs$boxAx;

    @Unique
    private double semcs$boxAy;

    @Unique
    private static final double SEMCS$BOX_MIN_PX = 6.0;

    // Left-drag line order with >=2 own units selected: A/B in world coords.
    @Unique
    private boolean semcs$orderDragging;

    @Unique
    private int semcs$dragAx;

    @Unique
    private int semcs$dragAy;

    @Unique
    private int semcs$dragAz;

    // Marker under the press, so a barely-moved drag toggles it as a click.
    @Unique
    private UnitMarker semcs$pressMarker;

    @Unique
    private com.poseidon.sem_classsystem.map.VehicleMarker semcs$pressVehicle;

    // Below this (blocks squared) an order-drag is a click, not a line.
    @Unique
    private static final double SEMCS$MIN_DRAG_SQ = 16.0;

    // Route plotting buttons: added once, only visible while RoutePlot is
    // armed - the mode starts from the right-click menu, long after init ran.
    @Unique
    private Button semcs$routeConfirm;

    @Unique
    private Button semcs$routeCancel;

    @Inject(method = "init", at = @At("RETURN"), remap = true)
    private void semcs$addPlotButtons(CallbackInfo ci) {
        int y = this.height - 28;
        this.semcs$routeConfirm = this.addRenderableWidget(Button.builder(
                Component.translatable("gui.sem_classsystem.map.route_confirm"),
                b -> this.semcs$confirmRoute())
                .bounds(this.width / 2 - 104, y, 100, 20).build());
        this.semcs$routeCancel = this.addRenderableWidget(Button.builder(
                Component.translatable("gui.sem_classsystem.map.route_cancel"),
                b -> {
                    RoutePlot.cancel();
                    this.semcs$hint("message.sem_classsystem.map.route_cancelled");
                })
                .bounds(this.width / 2 + 4, y, 100, 20).build());
        this.semcs$routeConfirm.visible = false;
        this.semcs$routeCancel.visible = false;
    }

    @Unique
    private void semcs$confirmRoute() {
        if (!RoutePlot.canConfirm()) {
            this.semcs$hint("message.sem_classsystem.map.route_need_nodes");
            return;
        }
        RoutePlot.confirm();
    }

    // Left-click on a unit marker toggles it; a click on open map with a
    // selection clears it. Click-swallowing keeps Xaero from panning on the
    // same press.
    @Inject(method = "mapClicked", at = @At("HEAD"), cancellable = true)
    private void semcs$mapClicked(int button, int x, int y, CallbackInfo ci) {
        // Plot clicks are handled in mouseClicked - mapClicked must not let
        // selection or the right-click path fire on top of the plot.
        if (RoutePlot.armed()) {
            ci.cancel();
            return;
        }
        if (button != 0) {
            return;
        }
        if (this.viewed != null
                && this.viewed.getElement() instanceof UnitMarker marker) {
            if (UnitMarkerStore.toggleSelected(marker)) {
                UiSounds.click();
                ci.cancel();
            }
            return;
        }
        if (this.viewed != null
                && this.viewed.getElement() instanceof com.poseidon.sem_classsystem.map.VehicleMarker vm) {
            if (!UnitMarkerStore.toggleVehicleCrewSelected(vm)) {
                UnitMarkerStore.toggleSelectedVehicle(vm);
            }
            UiSounds.click();
            ci.cancel();
            return;
        }
        if (!UnitMarkerStore.selectedUnitIds().isEmpty()) {
            UnitMarkerStore.clearSelection();
            ci.cancel();
        }
    }

    // Middle-press begins the box. Swallowed so Xaero does not treat MMB as
    // something else; a barely-moved release selects nothing.
    //
    // With >=2 own units selected a LEFT press starts a line-order drag
    // instead - swallowed here so Xaero never begins a camera pan, and judged
    // on release: a real drag dispatches, a barely-moved one is a plain click.
    @Inject(method = "mouseClicked", at = @At("HEAD"), cancellable = true, remap = true)
    private void semcs$onMapPress(double mouseX, double mouseY, int button,
                                  CallbackInfoReturnable<Boolean> cir) {
        // While route plotting is armed the map's clicks are ours: a widget
        // press still belongs to the widget, but the map itself lays nodes.
        if (RoutePlot.armed()) {
            if (this.getChildAt(mouseX, mouseY).isPresent()) {
                return;
            }
            if (button == 0) {
                RoutePlot.add(new BlockPos(this.mouseBlockPosX,
                        this.semcs$nodeY(), this.mouseBlockPosZ));
            } else if (button == 1) {
                RoutePlot.removeLast();
            }
            cir.setReturnValue(true);
            return;
        }
        if (this.semcs$dropdownOpen() || this.getChildAt(mouseX, mouseY).isPresent()) {
            return;
        }
        if (button == 2) {
            this.semcs$boxSelecting = true;
            this.semcs$boxAx = mouseX;
            this.semcs$boxAy = mouseY;
            cir.setReturnValue(true);
            return;
        }
        if (button == 1) {
            com.poseidon.sem_classsystem.map.VehicleMarker vPressed = this.semcs$vehicleMarkerAt(mouseX, mouseY);
            boolean ownCrewedVeh = vPressed != null
                    && vPressed.ownedCrewIds() != null && vPressed.ownedCrewIds().length > 0;
            boolean shift = Screen.hasShiftDown();
            if (ownCrewedVeh && (shift || UnitMarkerStore.selectedUnitIds().isEmpty())) {
                if (UnitMarkerStore.toggleVehicleCrewSelected(vPressed)) {
                    UiSounds.click();
                    int selCount = UnitMarkerStore.selectedUnitIds().size();
                    if (selCount > 0) {
                        this.semcs$hint("message.sem_classsystem.map.vehicle_selected", vPressed.label(), selCount);
                    }
                    cir.setReturnValue(true);
                    return;
                }
            }
            if (shift) {
                UnitMarker uPressed = this.semcs$markerAt(mouseX, mouseY);
                if (uPressed != null && uPressed.allegiance() == UnitMarker.Allegiance.OWN
                        && UnitMarkerStore.toggleSelected(uPressed)) {
                    UiSounds.click();
                    cir.setReturnValue(true);
                    return;
                }
            }
            return;
        }
        if (button != 0) {
            return;
        }
        // Marker pick in screen space - our own hit test, independent of
        // Xaero's `viewed` hover resolution so a click ALWAYS lands even when
        // other elements (player tracker, waypoints) sit on top of the icon.
        UnitMarker pressed = this.semcs$markerAt(mouseX, mouseY);
        com.poseidon.sem_classsystem.map.VehicleMarker vPressed = this.semcs$vehicleMarkerAt(mouseX, mouseY);
        boolean preferVehCrew = vPressed != null && vPressed.ownedCrewIds() != null
                && vPressed.ownedCrewIds().length > 0;
        if (UnitMarkerStore.selectedUnitIds().size() >= 2) {
            this.semcs$orderDragging = true;
            this.semcs$dragAx = this.mouseBlockPosX;
            this.semcs$dragAz = this.mouseBlockPosZ;
            this.semcs$dragAy = this.semcs$nodeY();
            this.semcs$pressMarker = preferVehCrew ? null : pressed;
            this.semcs$pressVehicle = vPressed;
            cir.setReturnValue(true);
            return;
        }
        if (preferVehCrew && UnitMarkerStore.toggleVehicleCrewSelected(vPressed)) {
            UiSounds.click();
            cir.setReturnValue(true);
        } else if (pressed != null) {
            // Swallowing the press means GuiMap never sets leftMouseButton.
            // isDown, so its mouseReleased never reaches mapClicked - no
            // second toggle from the `viewed` path.
            UnitMarkerStore.toggleSelected(pressed);
            UiSounds.click();
            cir.setReturnValue(true);
        } else if (vPressed != null) {
            if (!UnitMarkerStore.toggleVehicleCrewSelected(vPressed)) {
                UnitMarkerStore.toggleSelectedVehicle(vPressed);
            }
            UiSounds.click();
            cir.setReturnValue(true);
        }
    }

    // Nearest unit marker within pick radius of the cursor (screen pixels).
    // Icons draw at HIT_BOX ~9px under optionalScale; 14px is a forgiving
    // click target that still picks the closest icon when they overlap.
    @Unique
    private static final double SEMCS$PICK_PX = 14.0;

    @Unique
    private UnitMarker semcs$markerAt(double mouseX, double mouseY) {
        UnitMarker best = null;
        double bestDist = SEMCS$PICK_PX * SEMCS$PICK_PX;
        ResourceKey<Level> viewed = this.semcs$viewedDim();
        String dim = viewed == null ? "" : viewed.location().toString();
        for (UnitMarker marker : UnitMarkerStore.markers()) {
            if (marker.mounted() || !marker.dimension().equals(dim)) {
                continue;
            }
            int[] at = this.semcs$toScreenXZ(marker.x(), marker.z());
            double dx = at[0] - mouseX;
            double dy = at[1] - mouseY;
            double d2 = dx * dx + dy * dy;
            if (d2 <= bestDist) {
                bestDist = d2;
                best = marker;
            }
        }
        return best;
    }

    @Unique
    private com.poseidon.sem_classsystem.map.VehicleMarker semcs$vehicleMarkerAt(double screenX, double screenY) {
        com.poseidon.sem_classsystem.map.VehicleMarker best = null;
        double bestDist = 18.0 * 18.0;
        String dim = this.semcs$viewedDimId();
        for (com.poseidon.sem_classsystem.map.VehicleMarker vm : UnitMarkerStore.vehicleMarkers()) {
            if (!vm.dimension().equals(dim)) continue;
            int[] at = this.semcs$toScreenXZ(vm.x(), vm.z());
            double dx = at[0] - screenX;
            double dy = at[1] - screenY;
            double d2 = dx * dx + dy * dy;
            if (d2 <= bestDist) {
                bestDist = d2;
                best = vm;
            }
        }
        return best;
    }

    @Inject(method = "mouseReleased", at = @At("HEAD"), cancellable = true, remap = true)
    private void semcs$onMapRelease(double mouseX, double mouseY, int button,
                                    CallbackInfoReturnable<Boolean> cir) {
        // A menu opened mid-gesture owns this release - drop our half of it.
        if (this.semcs$dropdownOpen()) {
            this.semcs$boxSelecting = false;
            this.semcs$orderDragging = false;
            this.semcs$pressMarker = null;
            this.semcs$pressVehicle = null;
            return;
        }
        if (button == 0 && this.semcs$orderDragging) {
            this.semcs$orderDragging = false;
            UnitMarker pressed = this.semcs$pressMarker;
            com.poseidon.sem_classsystem.map.VehicleMarker vPressed = this.semcs$pressVehicle;
            this.semcs$pressMarker = null;
            this.semcs$pressVehicle = null;

            Vec3 a = new Vec3(this.semcs$dragAx + 0.5, this.semcs$dragAy,
                    this.semcs$dragAz + 0.5);
            Vec3 b = new Vec3(this.mouseBlockPosX + 0.5, this.semcs$nodeY(),
                    this.mouseBlockPosZ + 0.5);
            double dx = b.x - a.x, dz = b.z - a.z;
            if (dx * dx + dz * dz < SEMCS$MIN_DRAG_SQ) {
                // A click, not a drag: toggle the marker/vehicle crew under the press, or
                // clear the selection on open map.
                if (pressed != null) {
                    UnitMarkerStore.toggleSelected(pressed);
                    UiSounds.click();
                } else if (vPressed != null) {
                    if (!UnitMarkerStore.toggleVehicleCrewSelected(vPressed)) {
                        UnitMarkerStore.toggleSelectedVehicle(vPressed);
                    }
                    UiSounds.click();
                } else {
                    UnitMarkerStore.clearSelection();
                }
            } else {
                this.semcs$dispatchLine(a, b);
            }
            cir.setReturnValue(true);
            return;
        }
        if (button != 2 || !this.semcs$boxSelecting) {
            return;
        }
        this.semcs$boxSelecting = false;

        double dx = mouseX - this.semcs$boxAx;
        double dy = mouseY - this.semcs$boxAy;
        if (dx * dx + dy * dy < SEMCS$BOX_MIN_PX * SEMCS$BOX_MIN_PX) {
            cir.setReturnValue(true);
            return;
        }
        double x0 = Math.min(this.semcs$boxAx, mouseX);
        double y0 = Math.min(this.semcs$boxAy, mouseY);
        double x1 = Math.max(this.semcs$boxAx, mouseX);
        double y1 = Math.max(this.semcs$boxAy, mouseY);
        String boxDim = this.semcs$viewedDimId();
        for (UnitMarker marker : UnitMarkerStore.markers()) {
            if (marker.mounted() || !marker.dimension().equals(boxDim)) continue;
            int[] at = this.semcs$toScreenXZ(marker.x(), marker.z());
            if (at[0] >= x0 && at[0] <= x1 && at[1] >= y0 && at[1] <= y1) {
                UnitMarkerStore.addSelected(marker);
            }
        }
        for (com.poseidon.sem_classsystem.map.VehicleMarker vm : UnitMarkerStore.vehicleMarkers()) {
            if (!vm.dimension().equals(boxDim) || vm.ownedCrewIds() == null || vm.ownedCrewIds().length == 0) continue;
            int[] at = this.semcs$toScreenXZ(vm.x(), vm.z());
            if (at[0] >= x0 && at[0] <= x1 && at[1] >= y0 && at[1] <= y1) {
                for (int cid : vm.ownedCrewIds()) {
                    UnitMarker cm = UnitMarkerStore.marker(cid);
                    if (cm != null) UnitMarkerStore.addSelected(cm);
                }
            }
        }
        cir.setReturnValue(true);
    }

    // Append unit orders + claim entries to the map's right-click menu. The
    // clicked block sits in rightClickX/Y/Z and its dimension in rightClickDim.
    @Inject(method = "getRightClickOptions", at = @At("RETURN"))
    private void semcs$orderOptions(CallbackInfoReturnable<ArrayList<RightClickOption>> cir) {
        ArrayList<RightClickOption> options = cir.getReturnValue();
        if (options == null) {
            return;
        }
        Minecraft mc = Minecraft.getInstance();
        if (mc.player == null) {
            return;
        }
        int chunkX = this.rightClickX >> 4;
        int chunkZ = this.rightClickZ >> 4;
        UUID me = mc.player.getUUID();
        UUID owner = UnitMarkerStore.claimOwner(chunkX, chunkZ);
        boolean claimed = owner != null;
        boolean mine = me.equals(owner);

        // Allow direct right-click on ANY unit marker (hostile, friendly/ally, or another own unit)
        // OR ANY vehicle marker (hostile, ally/friendly, own, or empty) to issue an attack order.
        Set<Integer> selectedIds = UnitMarkerStore.selectedUnitIds();
        int[] rcScreen = this.semcs$toScreenXZ(this.rightClickX + 0.5, this.rightClickZ + 0.5);

        com.poseidon.sem_classsystem.map.VehicleMarker clickedVeh = null;
        if (this.viewed != null
                && this.viewed.getElement() instanceof com.poseidon.sem_classsystem.map.VehicleMarker vm) {
            clickedVeh = vm;
        }
        if (clickedVeh == null) {
            clickedVeh = this.semcs$vehicleMarkerAt(rcScreen[0], rcScreen[1]);
        }
        UnitMarkerStore.setRightClickedVehicle(clickedVeh);

        UnitMarker clickedUnit = null;
        if (this.viewed != null && this.viewed.getElement() instanceof UnitMarker m) {
            clickedUnit = m;
        }
        if (clickedUnit == null) {
            clickedUnit = this.semcs$anyMarkerAt(rcScreen[0], rcScreen[1], selectedIds);
        }
        UnitMarkerStore.setRightClickedUnit(clickedUnit);

        int attackId = -1;
        String attackLabel = "";
        if (clickedVeh != null && !selectedIds.isEmpty()
                && !this.semcs$isSameSelectedVehicleOnly(clickedVeh, selectedIds)) {
            attackId = clickedVeh.entityId();
            attackLabel = "[" + clickedVeh.roleTag() + "] " + clickedVeh.label();
        } else if (clickedUnit != null && !selectedIds.isEmpty()
                && !(selectedIds.size() == 1 && selectedIds.contains(clickedUnit.entityId()))) {
            attackId = clickedUnit.entityId();
            attackLabel = this.semcs$markerDisplayName(clickedUnit);
        } else {
            attackId = UnitMarkerStore.selectedHostileTargetId();
            if (attackId >= 0) {
                UnitMarker designated = UnitMarkerStore.marker(attackId);
                if (designated != null) {
                    attackLabel = this.semcs$markerDisplayName(designated);
                }
            } else if (!selectedIds.isEmpty()) {
                var selVeh = UnitMarkerStore.selectedVehicle();
                if (selVeh != null && !this.semcs$isSameSelectedVehicleOnly(selVeh, selectedIds)) {
                    attackId = selVeh.entityId();
                    attackLabel = "[" + selVeh.roleTag() + "] " + selVeh.label();
                }
            }
        }

        options.addAll(SemcsOrderOption.allFor(
                options.size(), (GuiMap) (Object) this,
                this.rightClickX, this.rightClickY, this.rightClickZ, this.rightClickDim,
                selectedIds.size(),
                attackId, attackLabel,
                claimed, mine));
    }

    @Unique
    private boolean semcs$isSameSelectedVehicleOnly(com.poseidon.sem_classsystem.map.VehicleMarker vm,
                                                    Set<Integer> selectedIds) {
        int[] crew = vm.ownedCrewIds();
        if (crew == null || crew.length == 0 || selectedIds.isEmpty()) {
            return false;
        }
        for (int sid : selectedIds) {
            boolean inThisVeh = false;
            for (int cid : crew) {
                if (cid == sid) {
                    inThisVeh = true;
                    break;
                }
            }
            if (!inThisVeh) {
                return false;
            }
        }
        return true;
    }

    @Unique
    private UnitMarker semcs$anyMarkerAt(double screenX, double screenY, Set<Integer> selectedIds) {
        UnitMarker best = null;
        double bestDist = 18.0 * 18.0;
        String dim = this.semcs$viewedDimId();
        for (UnitMarker marker : UnitMarkerStore.markers()) {
            if (marker.mounted() || !marker.dimension().equals(dim)) {
                continue;
            }
            int[] at = this.semcs$toScreenXZ(marker.x(), marker.z());
            double dx = at[0] - screenX;
            double dy = at[1] - screenY;
            double d2 = dx * dx + dy * dy;
            // Slightly prefer non-selected markers if two icons overlap
            double score = selectedIds.contains(marker.entityId()) ? (d2 + 24.0) : d2;
            if (d2 <= 18.0 * 18.0 && score < bestDist) {
                bestDist = score;
                best = marker;
            }
        }
        return best;
    }

    @Unique
    private String semcs$markerDisplayName(UnitMarker m) {
        if (m.name() != null && !m.name().isEmpty()) {
            return m.name();
        }
        return UnitMarkerElements.factionName(m.factionOrd()) + " "
                + UnitMarkerElements.className(m.classOrd());
    }

    // ENTER confirms the plot, ESC drops it, Ctrl+1..9 assigns RTS control groups,
    // and 1..9 recalls them - never while a text box (Xaero's coordinate hop field) has focus.
    @Inject(method = "keyPressed", at = @At("HEAD"), cancellable = true, remap = true)
    private void semcs$onKey(int keyCode, int scanCode, int modifiers,
                             CallbackInfoReturnable<Boolean> cir) {
        if (this.getFocused() instanceof EditBox) {
            return;
        }
        if (RoutePlot.armed()) {
            if (keyCode == 257) {           // ENTER
                this.semcs$confirmRoute();
                cir.setReturnValue(true);
            } else if (keyCode == 256) {    // ESC - cancel plot, keep the map open
                RoutePlot.cancel();
                this.semcs$hint("message.sem_classsystem.map.route_cancelled");
                cir.setReturnValue(true);
            }
            return;
        }
        // RTS Control Groups: GLFW_KEY_1 (49) .. GLFW_KEY_9 (57)
        if (keyCode >= 49 && keyCode <= 57 && !this.semcs$dropdownOpen()) {
            int slot = keyCode - 48;
            if (Screen.hasControlDown()) {
                Set<Integer> sel = UnitMarkerStore.selectedUnitIds();
                int[] rawIds = sel.stream().mapToInt(Integer::intValue).toArray();
                int assigned = UnitMarkerStore.assignControlGroup(slot, sel);
                com.poseidon.sem_classsystem.network.SemcsNetwork.CHANNEL.sendToServer(
                        new com.poseidon.sem_classsystem.network.PacketSquadAction(
                                com.poseidon.sem_classsystem.network.PacketSquadAction.Action.SET_CONTROL_GROUP,
                                "", "", slot, rawIds));
                UiSounds.confirm();
                if (assigned > 0) {
                    this.semcs$hint("message.sem_classsystem.map.group_saved", slot, assigned);
                } else {
                    this.semcs$hint("message.sem_classsystem.map.group_cleared", slot);
                }
                cir.setReturnValue(true);
                return;
            }
            int recalled = UnitMarkerStore.recallControlGroup(slot, Screen.hasShiftDown());
            if (recalled > 0) {
                UiSounds.click();
                this.semcs$hint("message.sem_classsystem.map.group_recalled", slot, recalled);
                cir.setReturnValue(true);
            }
        }
    }

    // Closing the map drops the selection - it belongs to the screen session.
    @Inject(method = "removed", at = @At("HEAD"), remap = true)
    private void semcs$onClosed(CallbackInfo ci) {
        UnitMarkerStore.clearSelection();
        this.semcs$boxSelecting = false;
        this.semcs$orderDragging = false;
        this.semcs$pressMarker = null;
        this.semcs$pressVehicle = null;
        RoutePlot.cancel();
    }

    // Paint claimed chunks + the in-flight selection box over the map.
    @Inject(method = "render", at = @At("TAIL"), remap = true)
    private void semcs$drawClaims(GuiGraphics guiGraphics, int mouseX, int mouseY,
                                  float partialTicks, CallbackInfo ci) {
        Minecraft mc = Minecraft.getInstance();
        if (mc.player == null) {
            return;
        }
        UUID me = mc.player.getUUID();
        String viewedDim = this.semcs$viewedDimId();

        if (!viewedDim.isEmpty() && viewedDim.equals(UnitMarkerStore.claimsDimension())) {
            for (Map.Entry<UUID, Set<Long>> entry : UnitMarkerStore.claims().entrySet()) {
                boolean mine = me.equals(entry.getKey());
                Set<Long> ownedSet = entry.getValue();
                int fill = mine ? 0x262CE898 : 0x24FFAA33;
                int outerEdge = mine ? 0xEE3BF5A4 : 0xEEFFB23A;
                int innerGrid = mine ? 0x3C3BF5A4 : 0x3CFFB23A;
                int cornerAccent = mine ? 0xDDAAFFDD : 0xDDFFE599;
                int shadowEdge = 0x55000000;

                for (Long pos : ownedSet) {
                    int cx = ChunkPos.getX(pos);
                    int cz = ChunkPos.getZ(pos);
                    int[] a = this.semcs$toScreenXZ(cx << 4, cz << 4);
                    int[] b = this.semcs$toScreenXZ((cx << 4) + 16, (cz << 4) + 16);
                    int x0 = Math.min(a[0], b[0]);
                    int y0 = Math.min(a[1], b[1]);
                    int x1 = Math.max(a[0], b[0]);
                    int y1 = Math.max(a[1], b[1]);
                    if (x1 <= x0 || y1 <= y0
                            || x1 < 0 || y1 < 0 || x0 > this.width || y0 > this.height) {
                        continue;
                    }

                    // Translucent territory wash
                    guiGraphics.fill(x0, y0, x1, y1, fill);

                    boolean hasN = ownedSet.contains(ChunkPos.asLong(cx, cz - 1));
                    boolean hasS = ownedSet.contains(ChunkPos.asLong(cx, cz + 1));
                    boolean hasW = ownedSet.contains(ChunkPos.asLong(cx - 1, cz));
                    boolean hasE = ownedSet.contains(ChunkPos.asLong(cx + 1, cz));

                    int chunkW = x1 - x0;
                    int chunkH = y1 - y0;
                    int borderT = (chunkW >= 14 && chunkH >= 14) ? 2 : 1;

                    // Outer merged territory border (crisp 2px + subtle outer shadow) vs delicate 1px inner chunk grid
                    if (!hasN) {
                        guiGraphics.fill(x0, y0 - 1, x1, y0, shadowEdge);
                        guiGraphics.fill(x0, y0, x1, y0 + borderT, outerEdge);
                    } else if (chunkH >= 10) {
                        guiGraphics.fill(x0, y0, x1, y0 + 1, innerGrid);
                    }
                    if (!hasS) {
                        guiGraphics.fill(x0, y1, x1, y1 + 1, shadowEdge);
                        guiGraphics.fill(x0, y1 - borderT, x1, y1, outerEdge);
                    }
                    if (!hasW) {
                        guiGraphics.fill(x0 - 1, y0, x0, y1, shadowEdge);
                        guiGraphics.fill(x0, y0, x0 + borderT, y1, outerEdge);
                    } else if (chunkW >= 10) {
                        guiGraphics.fill(x0, y0, x0 + 1, y1, innerGrid);
                    }
                    if (!hasE) {
                        guiGraphics.fill(x1, y0, x1 + 1, y1, shadowEdge);
                        guiGraphics.fill(x1 - borderT, y0, x1, y1, outerEdge);
                    }

                    // Bright tactical corner L-brackets at outer convex corners
                    if (chunkW >= 14 && chunkH >= 14) {
                        int tick = Math.min(4, Math.min(chunkW, chunkH) / 4);
                        if (!hasN && !hasW) {
                            guiGraphics.fill(x0, y0, x0 + tick, y0 + borderT, cornerAccent);
                            guiGraphics.fill(x0, y0, x0 + borderT, y0 + tick, cornerAccent);
                        }
                        if (!hasN && !hasE) {
                            guiGraphics.fill(x1 - tick, y0, x1, y0 + borderT, cornerAccent);
                            guiGraphics.fill(x1 - borderT, y0, x1, y0 + tick, cornerAccent);
                        }
                        if (!hasS && !hasW) {
                            guiGraphics.fill(x0, y1 - borderT, x0 + tick, y1, cornerAccent);
                            guiGraphics.fill(x0, y1 - tick, x0 + borderT, y1, cornerAccent);
                        }
                        if (!hasS && !hasE) {
                            guiGraphics.fill(x1 - tick, y1 - borderT, x1, y1, cornerAccent);
                            guiGraphics.fill(x1 - borderT, y1 - tick, x1, y1, cornerAccent);
                        }
                        // Tiny inner grid crosshair intersection dot
                        if (hasN && hasW) {
                            guiGraphics.fill(x0 - 1, y0 - 1, x0 + 2, y0 + 2, innerGrid);
                        }
                    }
                }
            }
        }

        if (this.semcs$boxSelecting) {
            int x0 = (int) Math.min(this.semcs$boxAx, mouseX);
            int y0 = (int) Math.min(this.semcs$boxAy, mouseY);
            int x1 = (int) Math.max(this.semcs$boxAx, mouseX);
            int y1 = (int) Math.max(this.semcs$boxAy, mouseY);
            guiGraphics.fill(x0, y0, x1, y1, 0x2255FF55);
            guiGraphics.fill(x0, y0, x1, y0 + 1, 0xAA55FF55);
            guiGraphics.fill(x0, y1 - 1, x1, y1, 0xAA55FF55);
            guiGraphics.fill(x0, y0, x0 + 1, y1, 0xAA55FF55);
            guiGraphics.fill(x1 - 1, y0, x1, y1, 0xAA55FF55);
        }

        // The line being laid down right now, with a pip at each unit's slot.
        if (this.semcs$orderDragging && UnitMarkerStore.selectedUnitIds().size() >= 2) {
            this.semcs$drawDragPreview(guiGraphics);
        }

        this.semcs$drawDutyLines(guiGraphics);
        this.semcs$drawAttackTargetLines(guiGraphics);
        this.semcs$drawFireMissionRings(guiGraphics);
        this.semcs$drawDepotPads(guiGraphics);

        // Route plotting overlay: the polyline, numbered nodes, and the two
        // buttons. Disarm when the map's viewed dimension stops matching the
        // one the route was started in - waypoints are dimension-bound.
        if (this.semcs$routeConfirm != null) {
            this.semcs$routeConfirm.visible = RoutePlot.armed();
        }
        if (this.semcs$routeCancel != null) {
            this.semcs$routeCancel.visible = RoutePlot.armed();
        }
        if (RoutePlot.armed()) {
            ResourceKey<Level> viewed = this.semcs$viewedDim();
            if (viewed == null || !viewed.location().toString()
                    .equals(RoutePlot.dimension())) {
                RoutePlot.cancel();
            } else {
                this.semcs$drawRoutePlot(guiGraphics);
            }
        }

        this.semcs$drawPing(guiGraphics,
                UnitMarkerStore.raidPing(this.semcs$viewedDimId(), Minecraft.getInstance().level.getGameTime()),
                "semcs.raid_ping", 0xFF3333, 0xFFFF5555);
        this.semcs$drawPing(guiGraphics,
                UnitMarkerStore.airdropPing(this.semcs$viewedDimId(), Minecraft.getInstance().level.getGameTime()),
                "semcs.airdrop_ping", 0xFFD700, 0xFFFFDD55);
    }

    @Unique
    private String semcs$viewedDimId() {
        ResourceKey<Level> viewed = this.semcs$viewedDim();
        return viewed == null ? "" : viewed.location().toString();
    }

    // Pulsing map ping marker (on-screen) or edge chevron (off-screen).
    @Unique
    private void semcs$drawPing(GuiGraphics guiGraphics, double[] ping, String labelKey,
                                int pulseRgb, int solidColor) {
        Minecraft mc = Minecraft.getInstance();
        if (mc.player == null || mc.level == null || ping == null) {
            return;
        }
        int pulse = 140 + (int) (90.0 * (0.5 + 0.5
                * Math.sin(System.currentTimeMillis() / 1000.0 * Math.PI * 2.0)));
        int color = (pulse << 24) | (pulseRgb & 0x00FFFFFF);
        int dist = (int) Math.round(Math.hypot(
                ping[0] - mc.player.getX(), ping[1] - mc.player.getZ()));
        String label = Component.translatable(labelKey).getString() + " " + dist + "m";
        int[] at = this.semcs$toScreenXZ(ping[0], ping[1]);

        if (at[0] >= 12 && at[0] <= this.width - 12
                && at[1] >= 12 && at[1] <= this.height - 12) {
            guiGraphics.fill(at[0] - 5, at[1] - 5, at[0] + 5, at[1] + 5,
                    (color & 0x00FFFFFF) | 0x66000000);
            LineOrder.node(guiGraphics, at[0], at[1], color);
            guiGraphics.drawCenteredString(this.font, label,
                    at[0], at[1] + 8, solidColor);
            return;
        }
        // Off-screen: pin a chevron to the screen edge along the bearing.
        double dx = at[0] - this.width / 2.0;
        double dy = at[1] - this.height / 2.0;
        double len = Math.hypot(dx, dy);
        if (len < 1.0) {
            return;
        }
        double ux = dx / len, uy = dy / len;
        double margin = 20.0;
        double t = Math.min(
                Math.abs(ux) > 0.001 ? (this.width / 2.0 - margin) / Math.abs(ux)
                        : Double.MAX_VALUE,
                Math.abs(uy) > 0.001 ? (this.height / 2.0 - margin) / Math.abs(uy)
                        : Double.MAX_VALUE);
        int tipX = (int) Math.round(this.width / 2.0 + ux * t);
        int tipY = (int) Math.round(this.height / 2.0 + uy * t);
        double px = -uy, py = ux;
        this.semcs$leg(guiGraphics, tipX, tipY,
                (int) Math.round(tipX - ux * 10 + px * 6),
                (int) Math.round(tipY - uy * 10 + py * 6), solidColor);
        this.semcs$leg(guiGraphics, tipX, tipY,
                (int) Math.round(tipX - ux * 10 - px * 6),
                (int) Math.round(tipY - uy * 10 - py * 6), solidColor);
        guiGraphics.drawCenteredString(this.font, label,
                (int) Math.round(tipX - ux * 22),
                (int) Math.round(tipY - uy * 22) - 4, solidColor);
    }

    // A solid 2px screen-space line segment - chevron wings.
    @Unique
    private void semcs$leg(GuiGraphics g, int x1, int y1, int x2, int y2, int color) {
        int steps = Math.max(1, Math.max(Math.abs(x2 - x1), Math.abs(y2 - y1)));
        for (int i = 0; i <= steps; i++) {
            int x = x1 + (x2 - x1) * i / steps;
            int y = y1 + (y2 - y1) * i / steps;
            g.fill(x - 1, y - 1, x + 1, y + 1, color);
        }
    }

    @Unique
    private void semcs$drawRoutePlot(GuiGraphics guiGraphics) {
        List<BlockPos> nodes = RoutePlot.nodes();
        int color = RoutePlot.isFlyMode() ? 0xFF55EEFF : 0xFFFFD75F;
        for (int i = 0; i < nodes.size(); i++) {
            if (i + 1 < nodes.size()) {
                int[] a = this.semcs$toScreenXZ(nodes.get(i).getX() + 0.5,
                        nodes.get(i).getZ() + 0.5);
                int[] b = this.semcs$toScreenXZ(nodes.get(i + 1).getX() + 0.5,
                        nodes.get(i + 1).getZ() + 0.5);
                LineOrder.dashedLine(guiGraphics, a[0], a[1], b[0], b[1], color);
            }
            int[] at = this.semcs$toScreenXZ(nodes.get(i).getX() + 0.5,
                    nodes.get(i).getZ() + 0.5);
            LineOrder.node(guiGraphics, at[0], at[1], color);
            guiGraphics.drawString(this.font, String.valueOf(i + 1),
                    at[0] + 5, at[1] - 4, 0xFFFFFFFF, false);
        }
        guiGraphics.drawCenteredString(this.font, Component.translatable(
                        RoutePlot.isFlyMode()
                                ? "message.sem_classsystem.map.fly_route_status"
                                : "message.sem_classsystem.map.route_status", nodes.size()),
                this.width / 2, this.height - 42, 0xFFFFFFFF);
    }

    // Duty tethers: a dashed line from each posted own unit to its chunk
    // centre, or the waypoint polyline for route / fly-patrol duty. Bright while
    // selected, faint otherwise. Sky-cyan for aerial Fly Patrol routes, gold for ground.
    @Unique
    private void semcs$drawDutyLines(GuiGraphics guiGraphics) {
        ResourceKey<Level> viewed = this.semcs$viewedDim();
        String dim = viewed == null ? "" : viewed.location().toString();
        for (UnitMarker marker : UnitMarkerStore.markers()) {
            if (marker.dutyMode() == 0
                    || marker.allegiance() != UnitMarker.Allegiance.OWN
                    || !marker.dimension().equals(dim)) {
                continue;
            }
            int alpha = UnitMarkerStore.isSelected(marker) ? 0xFF : 0x59;
            boolean isFly = marker.dutyMode() == 5 || marker.dutyMode() == 6;
            int color = (alpha << 24) | (isFly ? 0x55EEFF : 0xFFD75F);
            int[] from = this.semcs$toScreenXZ(marker.x(), marker.z());
            if ((marker.dutyMode() == 3 || isFly) && marker.route().length > 0) {
                int[] prev = from;
                for (long wp : marker.route()) {
                    BlockPos p = BlockPos.of(wp);
                    int[] at = this.semcs$toScreenXZ(p.getX() + 0.5, p.getZ() + 0.5);
                    LineOrder.dashedLine(guiGraphics, prev[0], prev[1], at[0], at[1], color);
                    LineOrder.node(guiGraphics, at[0], at[1], color);
                    prev = at;
                }
            } else {
                int[] to = this.semcs$toScreenXZ(
                        (marker.dutyChunkX() << 4) + 8, (marker.dutyChunkZ() << 4) + 8);
                LineOrder.dashedLine(guiGraphics, from[0], from[1], to[0], to[1], color);
            }
        }
    }

    // Red dashed engagement lines from own vehicles to their active attack target.
    @Unique
    private void semcs$drawAttackTargetLines(GuiGraphics guiGraphics) {
        String dim = this.semcs$viewedDimId();
        if (dim.isEmpty()) {
            return;
        }
        for (com.poseidon.sem_classsystem.map.VehicleMarker vm : UnitMarkerStore.vehicleMarkers()) {
            if (vm.crewAllegiance() != 1
                    || !dim.equals(vm.dimension())
                    || Double.isNaN(vm.targetX())
                    || Double.isNaN(vm.targetZ())) {
                continue;
            }
            int color = UnitMarkerStore.hasSelectedOwnCrew(vm) ? 0xEEFF3B3B : 0x66FF4444;
            int[] from = this.semcs$toScreenXZ(vm.x(), vm.z());
            int[] to = this.semcs$toScreenXZ(vm.targetX(), vm.targetZ());
            LineOrder.dashedLine(guiGraphics, from[0], from[1], to[0], to[1], color);
            LineOrder.node(guiGraphics, to[0], to[1], color);
            guiGraphics.fill(to[0] - 6, to[1], to[0] - 3, to[1] + 1, color);
            guiGraphics.fill(to[0] + 4, to[1], to[0] + 7, to[1] + 1, color);
            guiGraphics.fill(to[0], to[1] - 6, to[0] + 1, to[1] - 3, color);
            guiGraphics.fill(to[0], to[1] + 4, to[0] + 1, to[1] + 7, color);
        }
    }

    // Dashed indirect-fire range rings (max range + min deadzone) around selected MORTAR / ARTY units.
    @Unique
    private void semcs$drawFireMissionRings(GuiGraphics guiGraphics) {
        if (!com.poseidon.sem_classsystem.compat.sbw.SbwCompat.isLoaded()) return;
        ResourceKey<Level> viewed = this.semcs$viewedDim();
        String dim = viewed == null ? "" : viewed.location().toString();
        java.util.Set<Integer> drawnVehicleRings = new java.util.HashSet<>();
        for (UnitMarker marker : UnitMarkerStore.markers()) {
            if (marker.allegiance() != UnitMarker.Allegiance.OWN
                    || !UnitMarkerStore.isSelected(marker)
                    || !marker.dimension().equals(dim)) {
                continue;
            }
            String badge = marker.sbwBadge();
            boolean isArty = "ARTY".equals(badge);
            boolean isMortar = "MORTAR".equals(badge);
            boolean isDrone = "DRONE".equals(badge);
            boolean isPlane = "PLANE".equals(badge);
            if (!isArty && !isMortar && !isDrone && !isPlane) continue;

            com.poseidon.sem_classsystem.map.VehicleMarker vm = UnitMarkerStore.vehicleMarkerForCrew(marker.entityId());
            if (vm != null && !drawnVehicleRings.add(vm.entityId())) {
                continue;
            }
            double fallbackR = isArty
                    ? com.poseidon.sem_classsystem.config.ClassSystemConfig.sbwArtilleryMaxRange()
                    : (isPlane ? com.poseidon.sem_classsystem.config.ClassSystemConfig.sbwPlaneCasRange()
                            : (isDrone ? com.poseidon.sem_classsystem.config.ClassSystemConfig.sbwDroneMaxRange()
                                    : com.poseidon.sem_classsystem.config.ClassSystemConfig.sbwMortarMaxRange()));
            double maxR = (vm != null && vm.maxFireRange() > 0.0F) ? vm.maxFireRange() : fallbackR;
            double cx = vm != null ? vm.x() : marker.x();
            double cz = vm != null ? vm.z() : marker.z();
            double minR = isArty ? 55.0D : (isPlane ? 45.0D : (isDrone ? 0.0D : 28.0D));
            int maxColor = isArty ? 0xCCFF8822 : (isPlane ? 0xCCA78BFA : (isDrone ? 0xCC55EEFF : 0xCCF0E442));

            this.semcs$drawDashedWorldCircle(guiGraphics, cx, cz, maxR, 48, maxColor);
            if (minR > 0.0D) {
                this.semcs$drawDashedWorldCircle(guiGraphics, cx, cz, minR, 24, 0x88FF4444);
            }

            int[] north = this.semcs$toScreenXZ(cx, cz - maxR);
            String tag = (isArty ? "ARTY MAX " : (isPlane ? "CAS MAX " : (isDrone ? "DRONE MAX " : "MORTAR MAX ")))
                    + Math.round(maxR) + "m";
            guiGraphics.drawCenteredString(this.font, tag, north[0], north[1] - 10, maxColor);
        }
    }

    @Unique
    private void semcs$drawDashedWorldCircle(GuiGraphics g, double cx, double cz,
                                             double radius, int segments, int color) {
        for (int i = 0; i < segments; i += 2) {
            double a0 = (i * Math.PI * 2.0D) / segments;
            double a1 = ((i + 1) * Math.PI * 2.0D) / segments;
            int[] p0 = this.semcs$toScreenXZ(cx + Math.cos(a0) * radius, cz + Math.sin(a0) * radius);
            int[] p1 = this.semcs$toScreenXZ(cx + Math.cos(a1) * radius, cz + Math.sin(a1) * radius);
            LineOrder.dashedLine(g, p0[0], p0[1], p1[0], p1[1], color);
        }
    }

    @Unique
    private void semcs$drawDepotPads(GuiGraphics guiGraphics) {
        if (!com.poseidon.sem_classsystem.compat.sbw.SbwCompat.isLoaded()) return;
        String viewedDim = this.semcs$viewedDimId();
        if (viewedDim.isEmpty() || !viewedDim.equals(UnitMarkerStore.depotDimension())) return;
        for (BlockPos pad : UnitMarkerStore.depotPads()) {
            int[] at = this.semcs$toScreenXZ(pad.getX() + 0.5, pad.getZ() + 0.5);
            int x = at[0], y = at[1];
            guiGraphics.fill(x - 6, y - 6, x + 6, y + 6, 0xFF3BF59C);
            guiGraphics.fill(x - 5, y - 5, x + 5, y + 5, 0xD8122018);
            int pw = this.font.width("P");
            guiGraphics.drawString(this.font, "P", x - pw / 2, y - 4, 0xFF3BF59C, false);
        }
    }

    @Unique
    private void semcs$drawDragPreview(GuiGraphics guiGraphics) {
        Vec3 a = new Vec3(this.semcs$dragAx + 0.5, this.semcs$dragAy,
                this.semcs$dragAz + 0.5);
        Vec3 b = new Vec3(this.mouseBlockPosX + 0.5, this.semcs$nodeY(),
                this.mouseBlockPosZ + 0.5);
        List<Integer> ids = LineOrder.sortedIds(a, b);
        int[] sa = this.semcs$toScreenXZ(a.x, a.z);
        int[] sb = this.semcs$toScreenXZ(b.x, b.z);
        LineOrder.dashedLine(guiGraphics, sa[0], sa[1], sb[0], sb[1], 0xAA55FF55);
        for (int i = 0; i < ids.size(); i++) {
            Vec3 p = LineOrder.slot(a, b, i, ids.size());
            int[] at = this.semcs$toScreenXZ(p.x, p.z);
            LineOrder.node(guiGraphics, at[0], at[1], 0xFF55FF55);
        }
    }

    // Refuse cross-dimension orders - the SEM order packet would run in the
    // player's level and silently miss units the map is showing elsewhere.
    @Unique
    private void semcs$dispatchLine(Vec3 a, Vec3 b) {
        Minecraft mc = Minecraft.getInstance();
        if (mc.player == null) {
            return;
        }
        ResourceKey<Level> viewed = this.semcs$viewedDim();
        if (viewed != null && !viewed.equals(mc.player.level().dimension())) {
            mc.player.displayClientMessage(Component.translatable(
                    "message.sem_classsystem.map.line_wrong_dimension")
                    .withStyle(ChatFormatting.RED), true);
            return;
        }
        LineOrder.dispatch(a, b);
        UiSounds.confirm();
    }

    @Unique
    private void semcs$hint(String key, Object... args) {
        Minecraft mc = Minecraft.getInstance();
        if (mc.player != null) {
            mc.player.displayClientMessage(Component.translatable(key, args)
                    .withStyle(ChatFormatting.YELLOW), true);
        }
    }

    // Height for a plotted point: the map's surface guess, or the player's
    // own Y where the map has none (never the 32767 sentinel).
    @Unique
    private int semcs$nodeY() {
        if (this.mouseBlockPosY != SEMCS$NO_HEIGHT) {
            return this.mouseBlockPosY;
        }
        Minecraft mc = Minecraft.getInstance();
        return mc.player == null ? 64 : mc.player.getBlockY();
    }

    // The dimension the map is currently showing - not always the player's.
    @Unique
    private ResourceKey<Level> semcs$viewedDim() {
        if (this.mapProcessor == null || this.mapProcessor.getMapWorld() == null) {
            return null;
        }
        return this.mapProcessor.getMapWorld().getCurrentDimensionId();
    }

    @Unique
    private boolean semcs$dropdownOpen() {
        return this.rightClickMenu != null || this.waypointMenu || this.playersMenu;
    }

    // World XZ to screen pixels: the map's maths runs in window pixels, so
    // divide back out by the same screenScale the map applies.
    @Unique
    private int[] semcs$toScreenXZ(double wx, double wz) {
        double px = (wx - this.cameraX) * this.scale / this.screenScale;
        double pz = (wz - this.cameraZ) * this.scale / this.screenScale;
        return new int[]{
                (int) Math.round(this.width / 2.0 + px),
                (int) Math.round(this.height / 2.0 + pz)};
    }
}
