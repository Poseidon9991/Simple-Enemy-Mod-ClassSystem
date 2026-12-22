// Client.xaero package - one entry in the world map's right-click menu
package com.poseidon.sem_classsystem.client.xaero;

import com.poseidon.sem_classsystem.client.UnitMarkerStore;
import com.poseidon.sem_classsystem.client.UiSounds;
import com.poseidon.sem_classsystem.network.PacketAssignDuty;
import com.poseidon.sem_classsystem.network.PacketClaimChunk;
import com.poseidon.sem_classsystem.network.SemcsNetwork;
import net.minecraft.ChatFormatting;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.Style;
import net.minecraft.resources.ResourceKey;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.Vec3;
import net.nekoyuni.SimpleEnemyMod.entity.ai.orders.OrderType;
import net.nekoyuni.SimpleEnemyMod.network.ModNetworking;
import net.nekoyuni.SimpleEnemyMod.network.packets.PacketIssueOrder;
import xaero.map.gui.IRightClickableElement;
import xaero.map.gui.dropdown.rightclick.RightClickOption;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;

// Squad orders + chunk claims in the map's right-click menu. SEM orders ride
// SEM's own PacketIssueOrder - it carries the whole OrderType set and already
// refuses units the sender does not own. Duty + claims go on this mod's
// channel; both are validated server-side (ownership + claim).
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
        ATTACK_THAT("attack_that", false, Category.ATTACK),
        MOVE("move_here", true, Category.MOVEMENT),
        FOLLOW("follow_me", false, Category.MOVEMENT),
        HOLD("hold", false, Category.STANCE),
        FREE_FIRE("free_fire", false, Category.STANCE),
        CEASE_FIRE("cease_fire", false, Category.STANCE),
        GUARD_CHUNK("guard_chunk", true, Category.DUTY),
        PATROL_CHUNK("patrol_chunk", true, Category.DUTY),
        PATROL_REGION("patrol_region", true, Category.DUTY),
        PLOT_ROUTE("plot_route", false, Category.DUTY),
        FLY_PATROL_REGION("fly_patrol_region", true, Category.MOVEMENT),
        PLOT_FLY_ROUTE("plot_fly_route", false, Category.MOVEMENT),
        RETURN_POST("return_post", false, Category.DUTY),
        SBW_FIRE_MISSION("fire_mission", true, Category.ATTACK),
        SBW_BOARD_VEH("board_vehicle", true, Category.MOVEMENT),
        SBW_MAN_MORTAR("man_mortar", true, Category.DUTY),
        SBW_DISMOUNT("dismount_vehicle", false, Category.MOVEMENT),
        SBW_PARK_DEPOT("park_depot", true, Category.DUTY),
        SBW_PARK_HERE("park_here", true, Category.DUTY),
        SBW_OPERATE_DRONE("operate_drone", true, Category.DUTY),
        SBW_DRONE_STRIKE("drone_strike", true, Category.ATTACK),
        SBW_HELI_LAND("heli_land", true, Category.MOVEMENT),
        SBW_HELI_TAKEOFF("heli_takeoff", false, Category.MOVEMENT),
        SBW_HELI_EXFIL("heli_exfil", true, Category.MOVEMENT),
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

    private final Action action;
    private final int x;
    private final int y;
    private final int z;
    private final ResourceKey<Level> dimension;
    private final int attackTargetId;
    private final String attackTargetLabel;

    private static String resolveLabelKey(Action action, String attackTargetLabel) {
        if (action == Action.ATTACK_THAT && (attackTargetLabel == null || attackTargetLabel.isEmpty())) {
            return "gui.sem_classsystem.map.attack_designated";
        }
        var veh = UnitMarkerStore.rightClickedVehicle();
        if (veh != null && !veh.label().isEmpty()) {
            if (action == Action.SBW_BOARD_VEH && !veh.isMortar() && !"DRONE".equals(veh.roleTag())) {
                return "gui.sem_classsystem.map.board_target_vehicle";
            }
            if (action == Action.SBW_MAN_MORTAR && veh.isMortar()) {
                return "gui.sem_classsystem.map.man_target_mortar";
            }
            if (action == Action.SBW_DISMOUNT && veh.ownedCrewIds() != null && veh.ownedCrewIds().length > 0) {
                return "gui.sem_classsystem.map.dismount_target_vehicle";
            }
        }
        return action.labelKey;
    }

    public SemcsOrderOption(int index, IRightClickableElement target, Action action,
                            int x, int y, int z, ResourceKey<Level> dimension,
                            int selectedCount, int attackTargetId, String attackTargetLabel,
                            boolean clickedClaimed, boolean clickedMine) {
        super(resolveLabelKey(action, attackTargetLabel), action.category.style, index, target);
        this.action = action;
        this.x = x;
        this.y = y;
        this.z = z;
        this.dimension = dimension;
        this.attackTargetId = attackTargetId;
        this.attackTargetLabel = attackTargetLabel == null ? "" : attackTargetLabel;

        var clickedVeh = UnitMarkerStore.rightClickedVehicle();
        boolean clickedHasOwnCrew = clickedVeh != null
                && clickedVeh.ownedCrewIds() != null && clickedVeh.ownedCrewIds().length > 0;
        boolean active = switch (action) {
            case MOVE, FOLLOW, HOLD, FREE_FIRE, CEASE_FIRE -> selectedCount > 0;
            case ATTACK_THAT -> selectedCount > 0 && attackTargetId >= 0;
            case GUARD_CHUNK, PATROL_CHUNK, PATROL_REGION, FLY_PATROL_REGION -> selectedCount > 0 && clickedMine;
            case SBW_DISMOUNT -> selectedCount > 0 || clickedHasOwnCrew;
            case PLOT_ROUTE, PLOT_FLY_ROUTE, RETURN_POST,
                    SBW_FIRE_MISSION, SBW_BOARD_VEH, SBW_MAN_MORTAR, SBW_PARK_DEPOT, SBW_PARK_HERE,
                    SBW_OPERATE_DRONE, SBW_DRONE_STRIKE, SBW_HELI_LAND, SBW_HELI_TAKEOFF, SBW_HELI_EXFIL -> selectedCount > 0;
            case CLAIM_CHUNK -> !clickedClaimed;
            case UNCLAIM_CHUNK -> clickedMine;
        };
        setActive(active);
        if (action == Action.ATTACK_THAT && !this.attackTargetLabel.isEmpty()) {
            setNameFormatArgs(this.attackTargetLabel, selectedCount);
        } else if (clickedVeh != null && !clickedVeh.label().isEmpty()
                && ((action == Action.SBW_BOARD_VEH && !clickedVeh.isMortar() && !"DRONE".equals(clickedVeh.roleTag()))
                || (action == Action.SBW_MAN_MORTAR && clickedVeh.isMortar())
                || (action == Action.SBW_DISMOUNT && clickedHasOwnCrew))) {
            int countArg = (action == Action.SBW_DISMOUNT && selectedCount <= 0)
                    ? clickedVeh.ownedCrewIds().length : selectedCount;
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
                    SemcsNetwork.CHANNEL.sendToServer(
                            new com.poseidon.sem_classsystem.network.PacketReturnToPost(
                                    new ArrayList<>(ids)));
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
            case SBW_FIRE_MISSION, SBW_BOARD_VEH, SBW_MAN_MORTAR, SBW_DISMOUNT, SBW_PARK_DEPOT, SBW_PARK_HERE,
                    SBW_OPERATE_DRONE, SBW_DRONE_STRIKE, SBW_HELI_LAND, SBW_HELI_TAKEOFF, SBW_HELI_EXFIL -> {
                Set<Integer> ids = UnitMarkerStore.selectedUnitIds();
                var clickedVeh = UnitMarkerStore.rightClickedVehicle();
                int[] rawIds;
                if (!ids.isEmpty()) {
                    rawIds = ids.stream().mapToInt(Integer::intValue).toArray();
                } else if (this.action == Action.SBW_DISMOUNT && clickedVeh != null
                        && clickedVeh.ownedCrewIds() != null && clickedVeh.ownedCrewIds().length > 0) {
                    rawIds = clickedVeh.ownedCrewIds();
                } else {
                    return;
                }
                if (this.action.positional
                        && !dim.equals(player.level().dimension().location().toString())) {
                    hint("message.sem_classsystem.map.wrong_dimension");
                    return;
                }
                Vec3 dest = destination(player);
                net.minecraft.core.BlockPos pos = net.minecraft.core.BlockPos.containing(dest);
                var targetVeh = clickedVeh != null ? clickedVeh : UnitMarkerStore.selectedVehicle();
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
                var pktAction = switch (this.action) {
                    case SBW_FIRE_MISSION -> com.poseidon.sem_classsystem.network.PacketSbwOrder.Action.FIRE_MISSION;
                    case SBW_BOARD_VEH -> com.poseidon.sem_classsystem.network.PacketSbwOrder.Action.BOARD_NEAREST_VEHICLE;
                    case SBW_MAN_MORTAR -> com.poseidon.sem_classsystem.network.PacketSbwOrder.Action.MAN_NEAREST_MORTAR;
                    case SBW_PARK_DEPOT -> com.poseidon.sem_classsystem.network.PacketSbwOrder.Action.PARK_AT_DEPOT;
                    case SBW_PARK_HERE -> com.poseidon.sem_classsystem.network.PacketSbwOrder.Action.PARK_AT_POS;
                    case SBW_OPERATE_DRONE -> com.poseidon.sem_classsystem.network.PacketSbwOrder.Action.OPERATE_DRONE;
                    case SBW_DRONE_STRIKE -> com.poseidon.sem_classsystem.network.PacketSbwOrder.Action.DRONE_STRIKE;
                    case SBW_HELI_LAND -> com.poseidon.sem_classsystem.network.PacketSbwOrder.Action.HELI_LAND_HERE;
                    case SBW_HELI_TAKEOFF -> com.poseidon.sem_classsystem.network.PacketSbwOrder.Action.HELI_TAKEOFF;
                    case SBW_HELI_EXFIL -> com.poseidon.sem_classsystem.network.PacketSbwOrder.Action.HELI_EXFIL;
                    default -> com.poseidon.sem_classsystem.network.PacketSbwOrder.Action.DISMOUNT_VEHICLE;
                };
                SemcsNetwork.CHANNEL.sendToServer(
                        new com.poseidon.sem_classsystem.network.PacketSbwOrder(pktAction, rawIds, pos, targetEntId));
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
            for (int id : ids) {
                ModNetworking.CHANNEL.sendToServer(new PacketIssueOrder(
                        id, OrderType.ATTACK_THAT_TARGET, Vec3.ZERO, 0, this.attackTargetId));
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

    // Every entry for the position the player right-clicked.
    public static List<RightClickOption> allFor(int firstIndex, IRightClickableElement target,
                                                int x, int y, int z,
                                                ResourceKey<Level> dimension,
                                                int selectedCount, int attackTargetId,
                                                String attackTargetLabel,
                                                boolean clickedClaimed, boolean clickedMine) {
        List<RightClickOption> options = new ArrayList<>();
        var clickedVeh = UnitMarkerStore.rightClickedVehicle();
        boolean clickedHasOwnCrew = clickedVeh != null
                && clickedVeh.ownedCrewIds() != null && clickedVeh.ownedCrewIds().length > 0;
        for (Action action : Action.values()) {
            if (action == Action.ATTACK_THAT && (attackTargetId < 0 || selectedCount <= 0)) {
                continue;
            }
            if (action == Action.SBW_DISMOUNT
                    && (!com.poseidon.sem_classsystem.compat.sbw.SbwCompat.isLoaded()
                    || (selectedCount <= 0 && !clickedHasOwnCrew))) {
                continue;
            }
            if ((action == Action.SBW_FIRE_MISSION || action == Action.SBW_BOARD_VEH
                    || action == Action.SBW_MAN_MORTAR
                    || action == Action.SBW_PARK_DEPOT
                    || action == Action.SBW_OPERATE_DRONE || action == Action.SBW_DRONE_STRIKE)
                    && (!com.poseidon.sem_classsystem.compat.sbw.SbwCompat.isLoaded() || selectedCount <= 0)) {
                continue;
            }
            if ((action == Action.SBW_PARK_HERE)
                    && (!com.poseidon.sem_classsystem.compat.sbw.SbwCompat.isLoaded() || !selectedHasVehicleOrHeli())) {
                continue;
            }
            if ((action == Action.SBW_HELI_LAND || action == Action.SBW_HELI_TAKEOFF || action == Action.SBW_HELI_EXFIL)
                    && (!com.poseidon.sem_classsystem.compat.sbw.SbwCompat.isLoaded() || !selectedHasHeli())) {
                continue;
            }
            options.add(new SemcsOrderOption(firstIndex + options.size(), target, action,
                    x, y, z, dimension, selectedCount, attackTargetId, attackTargetLabel,
                    clickedClaimed, clickedMine));
        }
        return options;
    }

    private static boolean selectedHasVehicleOrHeli() {
        for (int id : UnitMarkerStore.selectedUnitIds()) {
            var m = UnitMarkerStore.marker(id);
            if (m != null && ("HELI".equals(m.sbwBadge()) || "CREW".equals(m.sbwBadge())
                    || "SPAA".equals(m.sbwBadge()) || "ARTY".equals(m.sbwBadge()))) {
                return true;
            }
        }
        return false;
    }

    private static boolean selectedHasHeli() {
        for (int id : UnitMarkerStore.selectedUnitIds()) {
            var m = UnitMarkerStore.marker(id);
            if (m != null && "HELI".equals(m.sbwBadge())) return true;
        }
        return false;
    }

    private static void hint(String key, Object... args) {
        LocalPlayer player = Minecraft.getInstance().player;
        if (player != null) {
            player.displayClientMessage(
                    Component.translatable(key, args).withStyle(ChatFormatting.GREEN), true);
        }
    }
}
