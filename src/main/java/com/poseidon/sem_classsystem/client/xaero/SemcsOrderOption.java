// Client.xaero package - one entry in the world map's right-click menu
package com.poseidon.sem_classsystem.client.xaero;

import com.poseidon.sem_classsystem.client.ClientTanyaState;
import com.poseidon.sem_classsystem.client.UiSounds;
import com.poseidon.sem_classsystem.client.UnitMarkerStore;
import com.poseidon.sem_classsystem.compat.sbw.SbwCompat;
import com.poseidon.sem_classsystem.entity.ai.UnitChunkDutyGoal;
import com.poseidon.sem_classsystem.item.ArtilleryRadioItem;
import com.poseidon.sem_classsystem.map.UnitMarker;
import com.poseidon.sem_classsystem.map.VehicleMarker;
import com.poseidon.sem_classsystem.network.PacketArtilleryRadioAction;
import com.poseidon.sem_classsystem.network.PacketAssignDuty;
import com.poseidon.sem_classsystem.network.PacketClaimChunk;
import com.poseidon.sem_classsystem.network.PacketReturnToPost;
import com.poseidon.sem_classsystem.network.PacketSbwOrder;
import com.poseidon.sem_classsystem.network.SemcsNetwork;
import net.minecraft.ChatFormatting;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.Style;
import net.minecraft.resources.ResourceKey;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.Vec3;
import net.nekoyuni.SimpleEnemyMod.entity.ai.orders.OrderType;
import net.nekoyuni.SimpleEnemyMod.network.ModNetworking;
import net.nekoyuni.SimpleEnemyMod.network.packets.PacketIssueOrder;
import xaero.map.gui.IRightClickableElement;
import xaero.map.gui.dropdown.rightclick.RightClickOption;

import javax.annotation.Nullable;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;

// Dynamic, context-sensitive squad orders + Radio coord copy + chunk claims
// in Xaero's World Map right-click menu. Only shows actions relevant to the
// current selection, clicked entity/vehicle, chunk ownership, and Radio slots.
//
// A real class rather than anonymous inner classes in the mixin - inner
// classes declared in a mixin get merged into the target along with javac's
// synthetic accessors.
public class SemcsOrderOption extends RightClickOption {

    private static final int NO_HEIGHT = 32767;

    private enum Category {
        ATTACK(ChatFormatting.RED),
        MOVEMENT(ChatFormatting.AQUA),
        STANCE(ChatFormatting.GREEN),
        DUTY(ChatFormatting.YELLOW),
        CLAIM(ChatFormatting.GOLD);

        final Style style;

        Category(ChatFormatting color) {
            this.style = Style.EMPTY.withColor(color);
        }
    }

    public enum Action {
        // Combat
        ATTACK_THAT("attack_that", false, Category.ATTACK),
        SBW_TAXI_ATTACK("taxi_attack", false, Category.ATTACK),
        SBW_FIRE_MISSION("fire_mission", true, Category.ATTACK),
        SBW_DRONE_STRIKE("drone_strike", true, Category.ATTACK),
        // Contextual vehicle / crew ops
        SBW_BOARD_VEH("board_vehicle", true, Category.MOVEMENT),
        SBW_MAN_MORTAR("man_mortar", true, Category.DUTY),
        SBW_OPERATE_DRONE("operate_drone", true, Category.DUTY),
        SBW_DISMOUNT("dismount_vehicle", false, Category.MOVEMENT),
        // Movement & parking
        SBW_TAXI_LAND("taxi_fly_land", true, Category.MOVEMENT),
        SBW_TAXI_MOVE("taxi_fly_hover", true, Category.MOVEMENT),
        SBW_TAXI_HOLD("taxi_hold", false, Category.STANCE),
        SBW_TAXI_RTB("taxi_rtb", false, Category.DUTY),
        MOVE("move_here", true, Category.MOVEMENT),
        FOLLOW("follow_me", false, Category.MOVEMENT),
        SBW_HELI_LAND("heli_land", true, Category.MOVEMENT),
        SBW_HELI_TAKEOFF("heli_takeoff", false, Category.MOVEMENT),
        SBW_HELI_AIRLIFT("heli_airlift", true, Category.MOVEMENT),
        SBW_HELI_EXFIL("heli_exfil", true, Category.MOVEMENT),
        SBW_PARK_DEPOT("park_depot", true, Category.DUTY),
        SBW_ASSIGN_HOME_PAD("assign_home_pad", true, Category.DUTY),
        SBW_PARK_HERE("park_here", true, Category.DUTY),
        SBW_BEACH_ASSAULT("beach_assault", true, Category.ATTACK),
        SBW_SUB_DEPTH("sub_toggle_depth", false, Category.STANCE),
        SBW_TOGGLE_LOGI("toggle_logistics", false, Category.DUTY),
        SBW_LAY_MINEFIELD("lay_minefield", true, Category.DUTY),
        // Plane combat mode
        SBW_AIR_MULTI("air_mode_multi", false, Category.STANCE),
        SBW_AIR_CAP("air_mode_cap", false, Category.MOVEMENT),
        SBW_AIR_CAS("air_mode_cas", false, Category.ATTACK),
        // Stance
        HOLD("hold", false, Category.STANCE),
        FREE_FIRE("free_fire", false, Category.STANCE),
        CEASE_FIRE("cease_fire", false, Category.STANCE),
        // Duty & routes
        GUARD_CHUNK("guard_chunk", true, Category.DUTY),
        PATROL_CHUNK("patrol_chunk", true, Category.DUTY),
        PATROL_REGION("patrol_region", true, Category.DUTY),
        PLOT_ROUTE("plot_route", false, Category.DUTY),
        FLY_PATROL_REGION("fly_patrol_region", true, Category.MOVEMENT),
        PLOT_FLY_ROUTE("plot_fly_route", false, Category.MOVEMENT),
        RETURN_POST("return_post", false, Category.DUTY),
        // Squad & Brigade quick selection
        SELECT_SQUAD("select_squad", false, Category.DUTY),
        SELECT_BRIGADE("select_brigade", false, Category.DUTY),
        // Utility & claims
        COPY_RADIO_COORD("copy_radio_coord", false, Category.CLAIM),
        CLAIM_CHUNK("claim_chunk", true, Category.CLAIM),
        UNCLAIM_CHUNK("unclaim_chunk", true, Category.CLAIM);

        final String labelKey;
        final boolean positional;
        final Category category;

        Action(String label, boolean positional, Category category) {
            this.labelKey = "gui.sem_classsystem.map." + label;
            this.positional = positional;
            this.category = category;
        }
    }

    private record SelectionCtx(
            int count,
            boolean hasPlane,
            boolean hasHeli,
            boolean hasShip,
            boolean hasSsbn,
            boolean hasGroundVeh,
            boolean hasSpAa,
            boolean hasEmplacement,
            boolean hasMortar,
            boolean hasArty,
            boolean hasDrone,
            boolean hasInfantry,
            boolean hasMage,
            boolean hasOnDuty,
            boolean allAirParked,
            boolean allAirAirborne,
            int uniformAirMode,
            int uniformOrder
    ) {
        boolean hasAirVeh() {
            return this.hasHeli || this.hasPlane;
        }

        boolean hasParkableVeh() {
            return this.hasGroundVeh || this.hasAirVeh() || this.hasShip;
        }

        boolean hasMountedOrCrew() {
            return this.hasGroundVeh || this.hasAirVeh() || this.hasShip
                    || this.hasEmplacement || this.hasMortar || this.hasDrone;
        }

        boolean hasIndirectFire() {
            return this.hasMortar || this.hasArty || this.hasPlane;
        }

        boolean isOnlyPlanes() {
            return this.hasPlane && !this.hasHeli && !this.hasGroundVeh
                    && !this.hasShip && !this.hasEmplacement && !this.hasInfantry;
        }

        boolean isOnlyShips() {
            return this.hasShip && !this.hasPlane && !this.hasHeli
                    && !this.hasGroundVeh && !this.hasEmplacement && !this.hasInfantry;
        }

        static SelectionCtx build() {
            Set<Integer> ids = UnitMarkerStore.selectedUnitIds();
            if (ids.isEmpty()) {
                return new SelectionCtx(0, false, false, false, false, false, false, false, false,
                        false, false, false, false, false, false, false, -1, -1);
            }
            boolean hasPlane = false, hasHeli = false, hasShip = false, hasSsbn = false;
            boolean hasGroundVeh = false, hasSpAa = false, hasEmplacement = false;
            boolean hasMortar = false, hasArty = false, hasDrone = false;
            boolean hasInfantry = false, hasMage = false, hasOnDuty = false;

            int airCount = 0, airParked = 0, airAirborne = 0;
            int firstAirMode = -1;
            boolean airModeUniform = true;
            int firstOrder = -1;
            boolean orderUniform = true;

            for (int id : ids) {
                UnitMarker m = UnitMarkerStore.marker(id);
                if (m == null) continue;
                String badge = m.sbwBadge() != null ? m.sbwBadge() : "";
                switch (badge) {
                    case "PLANE" -> hasPlane = true;
                    case "HELI" -> hasHeli = true;
                    case "SHIP" -> hasShip = true;
                    case "SSBN" -> { hasShip = true; hasSsbn = true; hasArty = true; }
                    case "ARTY" -> { hasGroundVeh = true; hasArty = true; }
                    case "SPAA" -> { hasGroundVeh = true; hasSpAa = true; }
                    case "CREW" -> hasGroundVeh = true;
                    case "TOW/EMPL" -> hasEmplacement = true;
                    case "MORTAR" -> hasMortar = true;
                    case "DRONE" -> hasDrone = true;
                    default -> hasInfantry = true;
                }
                if (ClientTanyaState.get(id) != null
                        || m.dutyMode() == UnitChunkDutyGoal.DUTY_FLY_PATROL
                        || m.dutyMode() == UnitChunkDutyGoal.DUTY_FLY_ROUTE) {
                    hasMage = true;
                }
                if (m.dutyMode() != 0) {
                    hasOnDuty = true;
                }
                if (firstOrder < 0) {
                    firstOrder = m.orderOrd();
                } else if (firstOrder != m.orderOrd()) {
                    orderUniform = false;
                }
                if ("PLANE".equals(badge) || "HELI".equals(badge)) {
                    airCount++;
                    VehicleMarker vm = UnitMarkerStore.vehicleMarkerForCrew(id);
                    if (vm != null) {
                        String st = vm.statusTag() != null ? vm.statusTag() : "";
                        if ("PARKED".equals(st) || "NO FUEL".equals(st)
                                || "BOARDING".equals(st) || "EXFIL".equals(st)) {
                            airParked++;
                        } else if (!st.isEmpty()) {
                            airAirborne++;
                        }
                        if ("PLANE".equals(badge)) {
                            if (firstAirMode < 0) {
                                firstAirMode = vm.airMode();
                            } else if (firstAirMode != vm.airMode()) {
                                airModeUniform = false;
                            }
                        }
                    } else if ("PLANE".equals(badge)) {
                        airModeUniform = false;
                    }
                }
            }
            return new SelectionCtx(
                    ids.size(),
                    hasPlane, hasHeli, hasShip, hasSsbn, hasGroundVeh, hasSpAa, hasEmplacement,
                    hasMortar, hasArty, hasDrone, hasInfantry, hasMage, hasOnDuty,
                    airCount > 0 && airParked == airCount,
                    airCount > 0 && airAirborne == airCount,
                    (hasPlane && airModeUniform) ? firstAirMode : -1,
                    orderUniform ? firstOrder : -1
            );
        }
    }

    private final Action action;
    private final int x;
    private final int y;
    private final int z;
    private final ResourceKey<Level> dimension;
    private final int attackTargetId;
    private final String attackTargetLabel;
    private final int radioSlot;
    private final String ctxSquadId;
    private final String ctxBrigadeName;

    private static String resolveLabelKey(Action action, String attackTargetLabel,
                                          SelectionCtx ctx, @Nullable VehicleMarker veh,
                                          @Nullable VehicleMarker riddenVeh,
                                          @Nullable com.poseidon.sem_classsystem.map.DepotPadMarker clickedPad) {
        if (action == Action.SBW_TAXI_MOVE && riddenVeh != null) {
            String role = riddenVeh.roleTag();
            if ("HELI".equals(role)) return "gui.sem_classsystem.map.taxi_fly_hover";
            if ("SHIP".equals(role) || "SSBN".equals(role)) return "gui.sem_classsystem.map.taxi_sail_here";
            return "gui.sem_classsystem.map.taxi_drive_here";
        }
        if (action == Action.SBW_TAXI_RTB && riddenVeh != null) {
            String role = riddenVeh.roleTag();
            if ("SHIP".equals(role) || "SSBN".equals(role)) return "gui.sem_classsystem.map.taxi_rtb_pier";
            return "gui.sem_classsystem.map.taxi_rtb";
        }
        if (action == Action.ATTACK_THAT) {
            if (attackTargetLabel == null || attackTargetLabel.isEmpty()) {
                return "gui.sem_classsystem.map.attack_designated";
            }
            if (ctx.hasSpAa() && veh != null
                    && ("PLANE".equals(veh.roleTag()) || "HELI".equals(veh.roleTag()) || "DRONE".equals(veh.roleTag()))) {
                return (veh.crewAllegiance() == 1 || veh.crewAllegiance() == 3)
                        ? "gui.sem_classsystem.map.aa_lock_ally"
                        : "gui.sem_classsystem.map.aa_lock_target";
            }
        }
        if (action == Action.SBW_PARK_DEPOT) {
            if (clickedPad != null) return "gui.sem_classsystem.map.park_this_pad";
            if (ctx.isOnlyPlanes()) return "gui.sem_classsystem.map.park_runway";
            if (ctx.isOnlyShips()) return "gui.sem_classsystem.map.park_pier";
        }
        if (action == Action.SBW_HELI_LAND && ctx.isOnlyPlanes()) {
            return "gui.sem_classsystem.map.plane_land";
        }
        if (action == Action.SBW_HELI_TAKEOFF) {
            if (veh != null && !veh.label().isEmpty()
                    && ("PLANE".equals(veh.roleTag()) || "HELI".equals(veh.roleTag()))
                    && veh.ownedCrewIds() != null && veh.ownedCrewIds().length > 0
                    && !(ctx.hasAirVeh() && !ctx.allAirAirborne())) {
                return "gui.sem_classsystem.map.launch_target_aircraft";
            }
            if (ctx.isOnlyPlanes() || (ctx.hasPlane() && !ctx.hasHeli())) {
                return "gui.sem_classsystem.map.plane_takeoff";
            }
            if (ctx.hasPlane() && ctx.hasHeli()) {
                return "gui.sem_classsystem.map.plane_takeoff";
            }
        }
        if (action == Action.SBW_FIRE_MISSION && ctx.isOnlyPlanes()) {
            return "gui.sem_classsystem.map.air_strike";
        }
        if (veh != null && !veh.label().isEmpty()) {
            if (action == Action.SBW_BOARD_VEH && !veh.isMortar() && !"DRONE".equals(veh.roleTag())) {
                return "gui.sem_classsystem.map.board_target_vehicle";
            }
            if (action == Action.SBW_MAN_MORTAR && veh.isMortar()) {
                return "gui.sem_classsystem.map.man_target_mortar";
            }
            if (action == Action.SBW_DISMOUNT && veh.ownedCrewIds() != null && veh.ownedCrewIds().length > 0
                    && !ctx.hasMountedOrCrew()) {
                return "gui.sem_classsystem.map.dismount_target_vehicle";
            }
        }
        return action.labelKey;
    }

    public SemcsOrderOption(int index, IRightClickableElement target, Action action,
                            int x, int y, int z, ResourceKey<Level> dimension,
                            SelectionCtx ctx, int attackTargetId, String attackTargetLabel,
                            @Nullable VehicleMarker clickedVeh, @Nullable VehicleMarker riddenVeh,
                            @Nullable com.poseidon.sem_classsystem.map.DepotPadMarker clickedPad,
                            int radioSlot, String ctxSquadId, String ctxBrigadeName) {
        super(resolveLabelKey(action, attackTargetLabel, ctx, clickedVeh, riddenVeh, clickedPad), action.category.style, index, target);
        this.action = action;
        this.x = x;
        this.y = y;
        this.z = z;
        this.dimension = dimension;
        this.attackTargetId = attackTargetId;
        this.attackTargetLabel = attackTargetLabel == null ? "" : attackTargetLabel;
        this.radioSlot = radioSlot;
        this.ctxSquadId = ctxSquadId == null ? "" : ctxSquadId;
        this.ctxBrigadeName = ctxBrigadeName == null ? "" : ctxBrigadeName;

        boolean clickedHasOwnCrew = clickedVeh != null
                && clickedVeh.ownedCrewIds() != null && clickedVeh.ownedCrewIds().length > 0;
        int selectedCount = ctx.count();
        setActive(true);
        if (action == Action.SELECT_SQUAD) {
            setNameFormatArgs(this.ctxSquadId);
        } else if (action == Action.SELECT_BRIGADE) {
            setNameFormatArgs(this.ctxBrigadeName);
        } else if (action == Action.COPY_RADIO_COORD) {
            setNameFormatArgs(radioSlot + 1);
        } else if (action == Action.SBW_TAXI_ATTACK && !this.attackTargetLabel.isEmpty()) {
            setNameFormatArgs(this.attackTargetLabel);
        } else if (action == Action.ATTACK_THAT && !this.attackTargetLabel.isEmpty()) {
            setNameFormatArgs(this.attackTargetLabel, selectedCount);
        } else if (clickedVeh != null && !clickedVeh.label().isEmpty()
                && ((action == Action.SBW_BOARD_VEH && !clickedVeh.isMortar() && !"DRONE".equals(clickedVeh.roleTag()))
                || (action == Action.SBW_MAN_MORTAR && clickedVeh.isMortar())
                || (action == Action.SBW_DISMOUNT && clickedHasOwnCrew && !ctx.hasMountedOrCrew())
                || (action == Action.SBW_HELI_TAKEOFF && clickedHasOwnCrew
                && !(ctx.hasAirVeh() && !ctx.allAirAirborne())
                && ("PLANE".equals(clickedVeh.roleTag()) || "HELI".equals(clickedVeh.roleTag()))))) {
            boolean useClickedCrew = (action == Action.SBW_DISMOUNT && !ctx.hasMountedOrCrew())
                    || (action == Action.SBW_HELI_TAKEOFF && !(ctx.hasAirVeh() && !ctx.allAirAirborne()));
            int countArg = useClickedCrew ? clickedVeh.ownedCrewIds().length : selectedCount;
            setNameFormatArgs(clickedVeh.label(), countArg);
        } else {
            setNameFormatArgs(selectedCount);
        }
    }

    @Override
    public void onAction(Screen screen) {
        LocalPlayer player = Minecraft.getInstance().player;
        if (player == null) {
            return;
        }
        String dim = this.dimension != null
                ? this.dimension.location().toString()
                : player.level().dimension().location().toString();
        int chunkX = this.x >> 4;
        int chunkZ = this.z >> 4;

        switch (this.action) {
            case SELECT_SQUAD -> {
                if (!this.ctxSquadId.isEmpty()) {
                    int n = UnitMarkerStore.selectSquad(this.ctxSquadId, Screen.hasShiftDown());
                    UiSounds.confirm();
                    hint("message.sem_classsystem.map.squad_selected", this.ctxSquadId, n);
                }
                return;
            }
            case SELECT_BRIGADE -> {
                if (!this.ctxBrigadeName.isEmpty()) {
                    int n = UnitMarkerStore.selectBrigade(this.ctxBrigadeName, Screen.hasShiftDown());
                    UiSounds.confirm();
                    hint("message.sem_classsystem.map.brigade_selected", this.ctxBrigadeName, n);
                }
                return;
            }
            case CLAIM_CHUNK -> {
                SemcsNetwork.CHANNEL.sendToServer(
                        new PacketClaimChunk(dim, chunkX, chunkZ, true));
                UiSounds.confirm();
                return;
            }
            case UNCLAIM_CHUNK -> {
                SemcsNetwork.CHANNEL.sendToServer(
                        new PacketClaimChunk(dim, chunkX, chunkZ, false));
                UiSounds.confirm();
                return;
            }
            case COPY_RADIO_COORD -> {
                int slot = this.radioSlot >= 0 ? this.radioSlot : findEmptyRadioSlot(player);
                if (slot < 0) {
                    hint("message.sem_classsystem.map.radio_slots_full");
                    return;
                }
                boolean autoY = (this.y == NO_HEIGHT);
                int saveY = autoY ? 0 : (this.y + 1);
                SemcsNetwork.CHANNEL.sendToServer(new PacketArtilleryRadioAction(
                        PacketArtilleryRadioAction.MODE_SAVE_EMPTY_PRESET,
                        -1, null, List.of(), "",
                        0, 0, 0, 0, 0,
                        slot, new BlockPos(this.x, saveY, this.z), autoY,
                        -1, null));
                UiSounds.confirm();
                return;
            }
            case GUARD_CHUNK, PATROL_CHUNK, PATROL_REGION, FLY_PATROL_REGION -> {
                Set<Integer> ids = UnitMarkerStore.selectedUnitIds();
                if (ids.isEmpty()) {
                    return;
                }
                if (!dim.equals(player.level().dimension().location().toString())) {
                    hint("message.sem_classsystem.map.wrong_dimension");
                    return;
                }
                SemcsNetwork.CHANNEL.sendToServer(new PacketAssignDuty(
                        new ArrayList<>(ids), dim, chunkX, chunkZ,
                        switch (this.action) {
                            case PATROL_CHUNK -> PacketAssignDuty.MODE_PATROL;
                            case PATROL_REGION -> PacketAssignDuty.MODE_PERIMETER;
                            case FLY_PATROL_REGION -> PacketAssignDuty.MODE_FLY_PATROL;
                            default -> PacketAssignDuty.MODE_GUARD;
                        }));
                UnitMarkerStore.clearSelection();
                UiSounds.confirm();
                return;
            }
            case RETURN_POST -> {
                Set<Integer> ids = UnitMarkerStore.selectedUnitIds();
                if (!ids.isEmpty()) {
                    SemcsNetwork.CHANNEL.sendToServer(new PacketReturnToPost(new ArrayList<>(ids)));
                    UiSounds.confirm();
                }
                return;
            }
            case PLOT_ROUTE -> {
                // Arms the map's route plotting mode; the selection is
                // captured now so it cannot silently change mid-plot.
                if (RoutePlot.arm(dim)) {
                    UiSounds.click();
                    hint("message.sem_classsystem.map.route_plotting");
                }
                return;
            }
            case PLOT_FLY_ROUTE -> {
                if (RoutePlot.armFly(dim)) {
                    UiSounds.click();
                    hint("message.sem_classsystem.map.fly_route_plotting");
                }
                return;
            }
            case SBW_TAXI_LAND, SBW_TAXI_MOVE, SBW_TAXI_HOLD, SBW_TAXI_RTB, SBW_TAXI_ATTACK -> {
                if ((this.action.positional || this.action == Action.SBW_TAXI_ATTACK)
                        && !dim.equals(player.level().dimension().location().toString())) {
                    hint("message.sem_classsystem.map.wrong_dimension");
                    return;
                }
                if (this.action == Action.SBW_TAXI_ATTACK && this.attackTargetId < 0) {
                    return;
                }
                BlockPos pos = this.action.positional ? BlockPos.containing(destination(player)) : null;
                PacketSbwOrder.Action pktAction = switch (this.action) {
                    case SBW_TAXI_LAND -> PacketSbwOrder.Action.PASSENGER_GO_LAND;
                    case SBW_TAXI_MOVE -> PacketSbwOrder.Action.PASSENGER_GO_MOVE;
                    case SBW_TAXI_HOLD -> PacketSbwOrder.Action.PASSENGER_HOLD;
                    case SBW_TAXI_RTB -> PacketSbwOrder.Action.PASSENGER_RTB;
                    default -> PacketSbwOrder.Action.PASSENGER_ATTACK;
                };
                int entId = (this.action == Action.SBW_TAXI_ATTACK) ? this.attackTargetId : -1;
                SemcsNetwork.CHANNEL.sendToServer(new PacketSbwOrder(pktAction, new int[0], pos, entId));
                UiSounds.confirm();
                return;
            }
            case SBW_FIRE_MISSION, SBW_BOARD_VEH, SBW_MAN_MORTAR, SBW_DISMOUNT, SBW_PARK_DEPOT, SBW_ASSIGN_HOME_PAD, SBW_PARK_HERE,
                    SBW_BEACH_ASSAULT, SBW_SUB_DEPTH, SBW_TOGGLE_LOGI, SBW_LAY_MINEFIELD,
                    SBW_OPERATE_DRONE, SBW_DRONE_STRIKE, SBW_HELI_LAND, SBW_HELI_TAKEOFF,
                    SBW_HELI_AIRLIFT, SBW_HELI_EXFIL -> {
                Set<Integer> ids = UnitMarkerStore.selectedUnitIds();
                VehicleMarker clickedVeh = UnitMarkerStore.rightClickedVehicle();
                SelectionCtx selCtx = SelectionCtx.build();
                boolean useClickedCrew = clickedVeh != null
                        && clickedVeh.ownedCrewIds() != null && clickedVeh.ownedCrewIds().length > 0
                        && ((this.action == Action.SBW_DISMOUNT && !selCtx.hasMountedOrCrew())
                        || (this.action == Action.SBW_HELI_TAKEOFF && !(selCtx.hasAirVeh() && !selCtx.allAirAirborne())));
                int[] rawIds;
                if (useClickedCrew) {
                    rawIds = clickedVeh.ownedCrewIds();
                } else if (!ids.isEmpty()) {
                    rawIds = ids.stream().mapToInt(Integer::intValue).toArray();
                } else {
                    return;
                }
                if (this.action.positional
                        && !dim.equals(player.level().dimension().location().toString())) {
                    hint("message.sem_classsystem.map.wrong_dimension");
                    return;
                }
                Vec3 dest = destination(player);
                BlockPos pos = BlockPos.containing(dest);
                VehicleMarker targetVeh = clickedVeh != null ? clickedVeh : UnitMarkerStore.selectedVehicle();
                int targetEntId = -1;
                if (targetVeh != null) {
                    if (this.action == Action.SBW_BOARD_VEH
                            && !targetVeh.isMortar() && !"DRONE".equals(targetVeh.roleTag())) {
                        targetEntId = targetVeh.entityId();
                    } else if (this.action == Action.SBW_MAN_MORTAR && targetVeh.isMortar()) {
                        targetEntId = targetVeh.entityId();
                    } else if (this.action == Action.SBW_OPERATE_DRONE && "DRONE".equals(targetVeh.roleTag())) {
                        targetEntId = targetVeh.entityId();
                    }
                }
                PacketSbwOrder.Action pktAction = switch (this.action) {
                    case SBW_FIRE_MISSION -> PacketSbwOrder.Action.FIRE_MISSION;
                    case SBW_BOARD_VEH -> PacketSbwOrder.Action.BOARD_NEAREST_VEHICLE;
                    case SBW_MAN_MORTAR -> PacketSbwOrder.Action.MAN_NEAREST_MORTAR;
                    case SBW_PARK_DEPOT -> PacketSbwOrder.Action.PARK_AT_DEPOT;
                    case SBW_ASSIGN_HOME_PAD -> PacketSbwOrder.Action.ASSIGN_HOME_PAD;
                    case SBW_PARK_HERE -> PacketSbwOrder.Action.PARK_AT_POS;
                    case SBW_OPERATE_DRONE -> PacketSbwOrder.Action.OPERATE_DRONE;
                    case SBW_DRONE_STRIKE -> PacketSbwOrder.Action.DRONE_STRIKE;
                    case SBW_HELI_LAND -> PacketSbwOrder.Action.HELI_LAND_HERE;
                    case SBW_HELI_TAKEOFF -> PacketSbwOrder.Action.HELI_TAKEOFF;
                    case SBW_HELI_AIRLIFT -> PacketSbwOrder.Action.HELI_AIRLIFT;
                    case SBW_HELI_EXFIL -> PacketSbwOrder.Action.HELI_EXFIL;
                    case SBW_BEACH_ASSAULT -> PacketSbwOrder.Action.SHIP_BEACH_ASSAULT;
                    case SBW_SUB_DEPTH -> PacketSbwOrder.Action.SUB_TOGGLE_DEPTH;
                    case SBW_TOGGLE_LOGI -> PacketSbwOrder.Action.TOGGLE_LOGISTICS_MODE;
                    case SBW_LAY_MINEFIELD -> PacketSbwOrder.Action.LAY_MINEFIELD;
                    default -> PacketSbwOrder.Action.DISMOUNT_VEHICLE;
                };
                SemcsNetwork.CHANNEL.sendToServer(new PacketSbwOrder(pktAction, rawIds, pos, targetEntId));
                UiSounds.confirm();
                return;
            }
            case SBW_AIR_MULTI, SBW_AIR_CAP, SBW_AIR_CAS -> {
                Set<Integer> ids = UnitMarkerStore.selectedUnitIds();
                if (ids.isEmpty()) {
                    return;
                }
                int[] rawIds = ids.stream().mapToInt(Integer::intValue).toArray();
                BlockPos pos = BlockPos.containing(destination(player));
                int mode = switch (this.action) {
                    case SBW_AIR_CAP -> 1;
                    case SBW_AIR_CAS -> 2;
                    default -> 0;
                };
                SemcsNetwork.CHANNEL.sendToServer(new PacketSbwOrder(
                        PacketSbwOrder.Action.SET_AIR_MODE, rawIds, pos, mode));
                UiSounds.confirm();
                return;
            }
            default -> {
            }
        }

        // SEM orders below
        Set<Integer> ids = UnitMarkerStore.selectedUnitIds();
        if (ids.isEmpty()) {
            return;
        }
        if (this.action.positional
                && !dim.equals(player.level().dimension().location().toString())) {
            hint("message.sem_classsystem.map.wrong_dimension");
            return;
        }

        if (this.action == Action.ATTACK_THAT) {
            if (this.attackTargetId < 0) {
                return;
            }
            if (!dim.equals(player.level().dimension().location().toString())) {
                hint("message.sem_classsystem.map.wrong_dimension");
                return;
            }
            if (SbwCompat.isLoaded()) {
                int[] rawIds = ids.stream().mapToInt(Integer::intValue).toArray();
                BlockPos pos = BlockPos.containing(destination(player));
                SemcsNetwork.CHANNEL.sendToServer(new PacketSbwOrder(
                        PacketSbwOrder.Action.ATTACK_ENTITY, rawIds, pos, this.attackTargetId));
            } else {
                for (int id : ids) {
                    ModNetworking.CHANNEL.sendToServer(new PacketIssueOrder(
                            id, OrderType.ATTACK_THAT_TARGET, Vec3.ZERO, 0, this.attackTargetId));
                }
            }
            UiSounds.confirm();
            String label = this.attackTargetLabel.isEmpty() ? "target" : this.attackTargetLabel;
            hint("message.sem_classsystem.map.attack_that", label, ids.size());
            return;
        }

        Vec3 destination = this.action.positional ? destination(player) : Vec3.ZERO;
        OrderType order = switch (this.action) {
            case MOVE -> OrderType.MOVE_TO_POSITION;
            case FOLLOW -> OrderType.FOLLOW_COMMANDER;
            case HOLD -> OrderType.HOLD_POSITION;
            case FREE_FIRE -> OrderType.FREE_FIRE;
            case CEASE_FIRE -> OrderType.CEASE_FIRE;
            default -> throw new IllegalStateException(this.action + " is not a SEM order");
        };
        for (int id : ids) {
            ModNetworking.CHANNEL.sendToServer(
                    new PacketIssueOrder(id, order, destination, 0, -1));
        }
        UiSounds.confirm();
        if (this.action == Action.MOVE) {
            UnitMarkerStore.clearSelection();
        }
    }

    private Vec3 destination(LocalPlayer player) {
        double destY = this.y == NO_HEIGHT ? player.getY() : this.y + 1;
        return new Vec3(this.x + 0.5, destY, this.z + 0.5);
    }

    // Build only the options that make sense for the current selection,
    // right-clicked entity/vehicle, chunk ownership, and Radio preset slots.
    public static List<RightClickOption> allFor(int firstIndex, IRightClickableElement target,
                                                int x, int y, int z,
                                                ResourceKey<Level> dimension,
                                                int selectedCount, int attackTargetId,
                                                String attackTargetLabel,
                                                boolean clickedClaimed, boolean clickedMine) {
        List<RightClickOption> options = new ArrayList<>();
        LocalPlayer player = Minecraft.getInstance().player;
        boolean sbwLoaded = SbwCompat.isLoaded();
        SelectionCtx ctx = SelectionCtx.build();
        VehicleMarker clickedVeh = UnitMarkerStore.rightClickedVehicle();
        com.poseidon.sem_classsystem.map.DepotPadMarker clickedPad = sbwLoaded
                ? UnitMarkerStore.depotPadNear(x + 0.5D, z + 0.5D, 10.0D) : null;
        VehicleMarker riddenVeh = sbwLoaded ? findRiddenAlliedVehicle(player) : null;
        boolean riddenIsHeli = riddenVeh != null && "HELI".equals(riddenVeh.roleTag());
        boolean riddenCanDrive = riddenVeh != null && (riddenIsHeli
                || "SHIP".equals(riddenVeh.roleTag()) || "SSBN".equals(riddenVeh.roleTag())
                || "TANK".equals(riddenVeh.roleTag()) || "IFV".equals(riddenVeh.roleTag())
                || "SPAA".equals(riddenVeh.roleTag()) || "ARTY".equals(riddenVeh.roleTag())
                || "CAR".equals(riddenVeh.roleTag()));
        boolean hasOwnedHeli = sbwLoaded && UnitMarkerStore.hasAnyOwnedHeli();
        boolean clickedHasOwnCrew = clickedVeh != null
                && clickedVeh.ownedCrewIds() != null && clickedVeh.ownedCrewIds().length > 0;
        boolean clickedIsMortar = clickedVeh != null && clickedVeh.isMortar();
        boolean clickedIsDrone = clickedVeh != null && "DRONE".equals(clickedVeh.roleTag());
        boolean clickedIsBoardable = clickedVeh != null && !clickedIsMortar && !clickedIsDrone
                && clickedVeh.crewAllegiance() != 2;
        boolean clickedParkedOwnAir = clickedHasOwnCrew
                && ("PLANE".equals(clickedVeh.roleTag()) || "HELI".equals(clickedVeh.roleTag()))
                && ("PARKED".equals(clickedVeh.statusTag()) || "NO FUEL".equals(clickedVeh.statusTag())
                || clickedVeh.statusTag() == null || clickedVeh.statusTag().isEmpty());
        int radioSlot = (player != null && sbwLoaded) ? findEmptyRadioSlot(player) : -1;

        String ctxSquadId = "";
        String ctxBrigadeName = "";
        UnitMarker ctxUnit = UnitMarkerStore.rightClickedUnit();
        if (ctxUnit == null || ctxUnit.allegiance() != UnitMarker.Allegiance.OWN || ctxUnit.squad().isEmpty()) {
            ctxUnit = null;
            if (clickedVeh != null && clickedVeh.ownedCrewIds() != null) {
                for (int cid : clickedVeh.ownedCrewIds()) {
                    UnitMarker cm = UnitMarkerStore.marker(cid);
                    if (cm != null && cm.allegiance() == UnitMarker.Allegiance.OWN && !cm.squad().isEmpty()) {
                        ctxUnit = cm;
                        break;
                    }
                }
            }
            if (ctxUnit == null) {
                for (int sid : UnitMarkerStore.selectedUnitIds()) {
                    UnitMarker sm = UnitMarkerStore.marker(sid);
                    if (sm != null && !sm.squad().isEmpty()) {
                        ctxUnit = sm;
                        break;
                    }
                }
            }
        }
        if (ctxUnit != null) {
            ctxSquadId = ctxUnit.squad();
            ctxBrigadeName = ctxUnit.brigade() != null ? ctxUnit.brigade() : "";
        }

        for (Action action : Action.values()) {
            boolean show = switch (action) {
                // Combat
                case ATTACK_THAT -> ctx.count() > 0 && attackTargetId >= 0;
                case SBW_TAXI_ATTACK -> riddenCanDrive && attackTargetId >= 0;
                case SBW_FIRE_MISSION -> sbwLoaded && ctx.count() > 0 && ctx.hasIndirectFire();
                case SBW_DRONE_STRIKE -> sbwLoaded && ctx.count() > 0 && ctx.hasDrone();
                // Contextual vehicle / crew ops
                case SBW_BOARD_VEH -> sbwLoaded && ctx.hasInfantry()
                        && (clickedIsBoardable || clickedVeh == null);
                case SBW_MAN_MORTAR -> sbwLoaded && ctx.hasInfantry()
                        && (clickedIsMortar || clickedVeh == null);
                case SBW_OPERATE_DRONE -> sbwLoaded && ctx.hasInfantry()
                        && (clickedIsDrone || clickedVeh == null);
                case SBW_DISMOUNT -> sbwLoaded && (ctx.hasMountedOrCrew() || clickedHasOwnCrew);
                // Movement & parking
                case SBW_TAXI_LAND -> riddenIsHeli;
                case SBW_TAXI_MOVE -> riddenCanDrive;
                case SBW_TAXI_HOLD -> riddenCanDrive;
                case SBW_TAXI_RTB -> riddenCanDrive;
                case MOVE, FOLLOW -> ctx.count() > 0;
                case SBW_HELI_LAND -> sbwLoaded && ctx.hasAirVeh() && !ctx.allAirParked();
                case SBW_HELI_TAKEOFF -> sbwLoaded && ((ctx.hasAirVeh() && !ctx.allAirAirborne()) || clickedParkedOwnAir);
                case SBW_HELI_AIRLIFT -> sbwLoaded && (ctx.hasHeli() || (ctx.hasInfantry() && hasOwnedHeli));
                case SBW_HELI_EXFIL -> sbwLoaded && (ctx.hasHeli() || (ctx.hasInfantry() && hasOwnedHeli));
                case SBW_PARK_DEPOT, SBW_PARK_HERE -> sbwLoaded && ctx.hasParkableVeh();
                case SBW_ASSIGN_HOME_PAD -> sbwLoaded && ctx.hasParkableVeh() && clickedPad != null;
                case SBW_BEACH_ASSAULT -> sbwLoaded && ctx.hasShip() && !ctx.hasSsbn();
                case SBW_SUB_DEPTH -> sbwLoaded && ctx.hasSsbn();
                case SBW_TOGGLE_LOGI -> sbwLoaded && (ctx.hasGroundVeh() || (ctx.hasShip() && !ctx.hasSsbn()));
                case SBW_LAY_MINEFIELD -> sbwLoaded && ctx.hasInfantry();
                // Plane combat mode (hide mode already shared by all selected planes)
                case SBW_AIR_MULTI -> sbwLoaded && ctx.hasPlane() && ctx.uniformAirMode() != 0;
                case SBW_AIR_CAP -> sbwLoaded && ctx.hasPlane() && ctx.uniformAirMode() != 1;
                case SBW_AIR_CAS -> sbwLoaded && ctx.hasPlane() && ctx.uniformAirMode() != 2;
                // Stance (hide stance already shared by all selected units)
                case HOLD -> ctx.count() > 0 && ctx.uniformOrder() != OrderType.HOLD_POSITION.ordinal();
                case FREE_FIRE -> ctx.count() > 0 && ctx.uniformOrder() != OrderType.FREE_FIRE.ordinal();
                case CEASE_FIRE -> ctx.count() > 0 && ctx.uniformOrder() != OrderType.CEASE_FIRE.ordinal();
                // Duty & routes
                case GUARD_CHUNK, PATROL_CHUNK, PATROL_REGION -> ctx.count() > 0 && clickedMine;
                case PLOT_ROUTE -> ctx.hasInfantry() || ctx.hasGroundVeh() || ctx.hasShip();
                case FLY_PATROL_REGION -> ctx.count() > 0 && clickedMine && (ctx.hasMage() || ctx.hasAirVeh());
                case PLOT_FLY_ROUTE -> ctx.hasMage() || ctx.hasAirVeh();
                case RETURN_POST -> ctx.hasOnDuty();
                // Squad & Brigade quick selection
                case SELECT_SQUAD -> !ctxSquadId.isEmpty();
                case SELECT_BRIGADE -> !ctxBrigadeName.isEmpty();
                // Utility & claims
                case COPY_RADIO_COORD -> radioSlot >= 0;
                case CLAIM_CHUNK -> !clickedClaimed;
                case UNCLAIM_CHUNK -> clickedMine;
            };
            if (!show) {
                continue;
            }
            options.add(new SemcsOrderOption(firstIndex + options.size(), target, action,
                    x, y, z, dimension, ctx, attackTargetId, attackTargetLabel,
                    clickedVeh, riddenVeh, clickedPad, radioSlot, ctxSquadId, ctxBrigadeName));
        }
        return options;
    }

    // Detects when the local player is riding as a passenger (seat 1+) in an owned/teammate
    // AI-driven vehicle so the map right-click menu offers direct chauffeur commands.
    @Nullable
    private static VehicleMarker findRiddenAlliedVehicle(@Nullable LocalPlayer player) {
        if (player == null) return null;
        net.minecraft.world.entity.Entity veh = player.getVehicle();
        if (veh == null) return null;
        net.minecraft.world.entity.Entity driver = veh.getFirstPassenger();
        if (driver == null || driver == player) return null;
        VehicleMarker vm = UnitMarkerStore.vehicleMarkerById(veh.getId());
        if (vm == null || (vm.crewAllegiance() != 1 && vm.crewAllegiance() != 3)) {
            return null;
        }
        return vm;
    }

    // Returns the first empty preset slot index (0..PRESET_COUNT-1) on the first
    // Artillery Radio in the player's hands or inventory, or -1 if none / all full.
    private static int findEmptyRadioSlot(LocalPlayer player) {
        int s = firstEmptySlotOn(player.getMainHandItem());
        if (s >= 0) return s;
        s = firstEmptySlotOn(player.getOffhandItem());
        if (s >= 0) return s;
        for (ItemStack stack : player.getInventory().items) {
            s = firstEmptySlotOn(stack);
            if (s >= 0) return s;
        }
        return -1;
    }

    private static int firstEmptySlotOn(ItemStack stack) {
        if (stack.isEmpty() || !(stack.getItem() instanceof ArtilleryRadioItem)) {
            return -1;
        }
        for (int i = 0; i < ArtilleryRadioItem.PRESET_COUNT; i++) {
            if (!ArtilleryRadioItem.getPreset(stack, i).set()) {
                return i;
            }
        }
        return -1;
    }

    private static void hint(String key, Object... args) {
        LocalPlayer player = Minecraft.getInstance().player;
        if (player != null) {
            player.displayClientMessage(
                    Component.translatable(key, args).withStyle(ChatFormatting.GREEN), true);
        }
    }
}
