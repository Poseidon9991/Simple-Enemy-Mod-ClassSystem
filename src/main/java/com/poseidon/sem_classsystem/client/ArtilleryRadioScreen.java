package com.poseidon.sem_classsystem.client;

import com.poseidon.sem_classsystem.item.ArtilleryRadioItem;
import com.poseidon.sem_classsystem.item.ArtilleryRadioItem.CoordSlot;
import com.poseidon.sem_classsystem.network.PacketArtilleryRadioAction;
import com.poseidon.sem_classsystem.network.PacketOpenArtilleryRadio;
import com.poseidon.sem_classsystem.network.PacketOpenArtilleryRadio.BatteryEntry;
import com.poseidon.sem_classsystem.network.PacketOpenArtilleryRadio.TargetEntry;
import com.poseidon.sem_classsystem.network.SemcsNetwork;
import net.minecraft.ChatFormatting;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.HitResult;

import javax.annotation.Nullable;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Pattern;

// Dynamic Tactical Support Radio UI opened by ArtilleryRadioItem:
//   - Multi-select checkboxes for batteries (1, several, or ALL IN RANGE)
//   - Dual target modes: [COORDS] (XYZ + presets + HERE/AIM) OR [LOCK TARGET] (lock onto specific vehicle/unit)
//   - Vehicle-aware options (Shell/Arc/Pattern for artillery; direct weapon buttons for CAS/UCAV; Airdrop/Gunship modes)
public class ArtilleryRadioScreen extends Screen {

    private static final int PANEL_W = 436;
    private static final int PANEL_H = 316;
    private static final int ROW_H = 21;
    private static final int ROW_STEP = 23;
    private static final int MAX_VISIBLE = 4;
    private static final int TGT_ROW_H = 17;
    private static final int TGT_ROW_STEP = 19;
    private static final int MAX_VISIBLE_TARGETS = 3;
    private static final int MAX_COORD = 30_000_000;
    private static final Pattern COORD_PATTERN = Pattern.compile("-?\\d*");

    private int panelY0() {
        return Math.max(4, (this.height - PANEL_H) / 2);
    }

    private final List<BatteryEntry> entries;
    private final List<TargetEntry> targets;
    private final Set<UUID> selectedUuids = new LinkedHashSet<>();
    private int currentSelectedId;
    @Nullable
    private UUID currentSelectedUuid;
    private int salvoCount;
    private int shellMode;
    private int arcMode;
    private int patternMode;
    private int airWeaponMode;
    private final CoordSlot[] presets;
    private int scrollOffset = 0;

    private boolean targetLockMode = false;
    private int targetScrollOffset = 0;
    private int selectedTargetId = -1;
    @Nullable
    private UUID selectedTargetUuid = null;

    private EditBox xBox;
    private EditBox yBox;
    private EditBox zBox;
    private String savedX = "";
    private String savedY = "";
    private String savedZ = "";
    private String statusMsg = "";
    private boolean statusIsError = false;

    private long lastRowClickMs = 0L;
    private int lastRowClickIdx = -1;
    private long lastTgtClickMs = 0L;
    private int lastTgtClickIdx = -1;

    public ArtilleryRadioScreen(PacketOpenArtilleryRadio msg) {
        super(Component.translatable("item.sem_classsystem.artillery_radio"));
        this.entries = msg.entries();
        this.targets = msg.targets();
        this.currentSelectedId = msg.currentSelectedId();
        this.currentSelectedUuid = msg.currentSelectedUuid();
        for (UUID u : msg.selectedUuids()) {
            if (containsEntryUuid(u)) {
                this.selectedUuids.add(u);
            }
        }
        if (this.selectedUuids.isEmpty() && this.currentSelectedUuid != null && containsEntryUuid(this.currentSelectedUuid)) {
            this.selectedUuids.add(this.currentSelectedUuid);
        } else if (this.selectedUuids.isEmpty() && this.currentSelectedId >= 0) {
            for (BatteryEntry e : this.entries) {
                if (e.unitId() == this.currentSelectedId) {
                    this.selectedUuids.add(e.unitUuid());
                    break;
                }
            }
        }
        if (!this.targets.isEmpty()) {
            this.selectedTargetId = this.targets.get(0).entityId();
            this.selectedTargetUuid = this.targets.get(0).entityUuid();
        }
        this.salvoCount = msg.salvoCount();
        this.shellMode = msg.shellMode();
        this.arcMode = msg.arcMode();
        this.patternMode = msg.patternMode();
        this.airWeaponMode = msg.airWeaponMode();
        this.presets = msg.presets().clone();
        CoordSlot last = msg.lastCoord();
        if (last != null && last.set()) {
            this.savedX = Integer.toString(last.x());
            this.savedY = last.autoY() ? "" : Integer.toString(last.y());
            this.savedZ = Integer.toString(last.z());
        }
    }

    private boolean containsEntryUuid(UUID u) {
        for (BatteryEntry e : this.entries) {
            if (u.equals(e.unitUuid())) return true;
        }
        return false;
    }

    private List<BatteryEntry> activeEntries() {
        if (this.selectedUuids.isEmpty()) {
            return this.entries;
        }
        List<BatteryEntry> list = new ArrayList<>(this.selectedUuids.size());
        for (BatteryEntry e : this.entries) {
            if (this.selectedUuids.contains(e.unitUuid())) {
                list.add(e);
            }
        }
        return list.isEmpty() ? this.entries : list;
    }

    @Nullable
    private BatteryEntry singleSelectedEntry() {
        if (this.selectedUuids.size() != 1) return null;
        UUID only = this.selectedUuids.iterator().next();
        for (BatteryEntry e : this.entries) {
            if (only.equals(e.unitUuid())) return e;
        }
        return null;
    }

    private boolean isAllMode() {
        return this.selectedUuids.isEmpty();
    }

    private List<UUID> selectedUuidList() {
        return new ArrayList<>(this.selectedUuids);
    }

    private int activeCaps() {
        List<BatteryEntry> active = activeEntries();
        if (active.isEmpty()) {
            return PacketOpenArtilleryRadio.CAP_ARC
                    | PacketOpenArtilleryRadio.CAP_PATTERN
                    | PacketOpenArtilleryRadio.CAP_SALVO;
        }
        int union = 0;
        for (BatteryEntry e : active) {
            union |= e.capabilities();
        }
        return union;
    }

    private String activeRoleKind() {
        List<BatteryEntry> active = activeEntries();
        if (active.isEmpty()) return "ALL";
        if (active.size() == 1) return active.get(0).roleTag();
        boolean hasAir = false;
        boolean hasGround = false;
        boolean allAirdrop = true;
        boolean allGunship = true;
        for (BatteryEntry e : active) {
            String r = e.roleTag();
            if (!"AIRDROP".equals(r)) allAirdrop = false;
            if (!"GUNSHIP".equals(r)) allGunship = false;
            if ("CAS".equals(r) || "UCAV".equals(r) || "GUNSHIP".equals(r) || "AIRDROP".equals(r)) {
                hasAir = true;
            } else {
                hasGround = true;
            }
        }
        if (allAirdrop) return "AIRDROP";
        if (allGunship) return "GUNSHIP";
        if (hasAir && !hasGround) return "CAS";
        if (hasGround && !hasAir) return "ARTY";
        return "MIXED";
    }

    private boolean isAirStrikeView() {
        String k = activeRoleKind();
        return "CAS".equals(k) || "UCAV".equals(k);
    }

    private boolean isAirdropView() {
        return "AIRDROP".equals(activeRoleKind());
    }

    private boolean isGunshipView() {
        return "GUNSHIP".equals(activeRoleKind());
    }

    private List<Integer> supportedShellModes(int caps) {
        List<Integer> list = new ArrayList<>();
        list.add(ArtilleryRadioItem.SHELL_AUTO);
        if ((caps & PacketOpenArtilleryRadio.CAP_SHELL_HE) != 0) list.add(ArtilleryRadioItem.SHELL_HE);
        if ((caps & PacketOpenArtilleryRadio.CAP_SHELL_AP) != 0) list.add(ArtilleryRadioItem.SHELL_AP);
        if ((caps & PacketOpenArtilleryRadio.CAP_SHELL_CM) != 0) list.add(ArtilleryRadioItem.SHELL_CM);
        if ((caps & PacketOpenArtilleryRadio.CAP_SHELL_WP) != 0) list.add(ArtilleryRadioItem.SHELL_WP);
        return list;
    }

    private List<Integer> supportedAirModes(int caps) {
        List<Integer> list = new ArrayList<>();
        int count = Integer.bitCount(caps & PacketOpenArtilleryRadio.CAP_ANY_AIR_WEAPON);
        if (count > 1) {
            list.add(ArtilleryRadioItem.AIR_AUTO);
        }
        if ((caps & PacketOpenArtilleryRadio.CAP_AIR_GUN) != 0) list.add(ArtilleryRadioItem.AIR_GUN);
        if ((caps & PacketOpenArtilleryRadio.CAP_AIR_ROCKET) != 0) list.add(ArtilleryRadioItem.AIR_ROCKET);
        if ((caps & PacketOpenArtilleryRadio.CAP_AIR_BOMB) != 0) list.add(ArtilleryRadioItem.AIR_BOMB);
        if ((caps & PacketOpenArtilleryRadio.CAP_AIR_MISSILE) != 0) list.add(ArtilleryRadioItem.AIR_MISSILE);
        if (list.isEmpty()) {
            list.add(ArtilleryRadioItem.AIR_AUTO);
        }
        return list;
    }

    private void syncSelectionToServer() {
        BatteryEntry single = singleSelectedEntry();
        if (single != null) {
            this.currentSelectedId = single.unitId();
            this.currentSelectedUuid = single.unitUuid();
            if ("CAS".equals(single.roleTag()) || "UCAV".equals(single.roleTag())) {
                List<Integer> airModes = supportedAirModes(single.capabilities());
                if (!airModes.contains(this.airWeaponMode)) {
                    this.airWeaponMode = airModes.get(0);
                }
            }
            SemcsNetwork.CHANNEL.sendToServer(new PacketArtilleryRadioAction(
                    PacketArtilleryRadioAction.MODE_SELECT,
                    single.unitId(), single.unitUuid(), List.of(single.unitUuid()),
                    "[" + single.roleTag() + "] " + single.name(),
                    this.salvoCount, this.shellMode, this.arcMode, this.patternMode,
                    this.airWeaponMode, -1, null, false, -1, null));
        } else if (this.selectedUuids.size() > 1) {
            this.currentSelectedId = -3;
            this.currentSelectedUuid = null;
            List<UUID> uuids = selectedUuidList();
            SemcsNetwork.CHANNEL.sendToServer(new PacketArtilleryRadioAction(
                    PacketArtilleryRadioAction.MODE_SELECT,
                    -3, null, uuids,
                    "SELECTED (" + uuids.size() + ")",
                    this.salvoCount, this.shellMode, this.arcMode, this.patternMode,
                    this.airWeaponMode, -1, null, false, -1, null));
        } else {
            this.currentSelectedId = PacketArtilleryRadioAction.ALL_IN_RANGE;
            this.currentSelectedUuid = null;
            SemcsNetwork.CHANNEL.sendToServer(new PacketArtilleryRadioAction(
                    PacketArtilleryRadioAction.MODE_SELECT,
                    PacketArtilleryRadioAction.ALL_IN_RANGE, null, List.of(),
                    "ALL IN RANGE",
                    this.salvoCount, this.shellMode, this.arcMode, this.patternMode,
                    this.airWeaponMode, -1, null, false, -1, null));
        }
    }

    private void syncOptions() {
        SemcsNetwork.CHANNEL.sendToServer(new PacketArtilleryRadioAction(
                PacketArtilleryRadioAction.MODE_SET_OPTIONS,
                this.currentSelectedId, this.currentSelectedUuid, selectedUuidList(), "",
                this.salvoCount, this.shellMode, this.arcMode, this.patternMode,
                this.airWeaponMode, -1, null, false, -1, null));
    }

    private void updateSalvo(int next) {
        this.salvoCount = Math.max(0, Math.min(999, next));
        syncOptions();
        UiSounds.click();
        this.init();
    }

    private void cycleShell() {
        List<Integer> modes = supportedShellModes(activeCaps());
        int idx = modes.indexOf(this.shellMode);
        this.shellMode = modes.get((idx + 1) % modes.size());
        syncOptions();
        UiSounds.click();
        this.init();
    }

    private void toggleArc() {
        this.arcMode = (this.arcMode == ArtilleryRadioItem.ARC_HIGH)
                ? ArtilleryRadioItem.ARC_FLAT
                : ArtilleryRadioItem.ARC_HIGH;
        syncOptions();
        UiSounds.click();
        this.init();
    }

    private void cyclePattern() {
        this.patternMode = (this.patternMode + 1) % 3;
        syncOptions();
        UiSounds.click();
        this.init();
    }

    private void setAirWeapon(int mode) {
        this.airWeaponMode = mode;
        syncOptions();
        UiSounds.click();
        this.init();
    }

    private void cycleAirWeapon() {
        List<Integer> modes = supportedAirModes(activeCaps());
        int idx = modes.indexOf(this.airWeaponMode);
        this.airWeaponMode = modes.get((idx + 1) % modes.size());
        syncOptions();
        UiSounds.click();
        this.init();
    }

    private boolean isRowSelected(BatteryEntry e) {
        return this.selectedUuids.contains(e.unitUuid());
    }

    private void toggleBatteryRow(BatteryEntry chosen, boolean closeAfter) {
        if (closeAfter) {
            if (!this.selectedUuids.contains(chosen.unitUuid())) {
                this.selectedUuids.add(chosen.unitUuid());
            }
            syncSelectionToServer();
            UiSounds.confirm();
            this.onClose();
            return;
        }
        if (this.selectedUuids.contains(chosen.unitUuid())) {
            this.selectedUuids.remove(chosen.unitUuid());
        } else {
            this.selectedUuids.add(chosen.unitUuid());
        }
        syncSelectionToServer();
        UiSounds.confirm();
        if (this.selectedUuids.isEmpty()) {
            this.statusMsg = "Tuned: ALL IN RANGE (" + this.entries.size() + ") — click rows to multi-select";
        } else if (this.selectedUuids.size() == 1) {
            BatteryEntry only = singleSelectedEntry();
            this.statusMsg = "Tuned: [" + (only != null ? only.roleTag() : "") + "] "
                    + (only != null ? only.name() : "") + " (click more to multi-select)";
        } else {
            this.statusMsg = "Multi-selected " + this.selectedUuids.size() + " batteries";
        }
        this.statusIsError = false;
        this.init();
    }

    @Nullable
    private CoordSlot parseCurrentBoxes() {
        String xs = this.xBox != null ? this.xBox.getValue().trim() : this.savedX.trim();
        String ys = this.yBox != null ? this.yBox.getValue().trim() : this.savedY.trim();
        String zs = this.zBox != null ? this.zBox.getValue().trim() : this.savedZ.trim();
        int tx, tz;
        int ty = 0;
        boolean autoY = ys.isEmpty();
        try {
            tx = Integer.parseInt(xs);
            tz = Integer.parseInt(zs);
            if (!autoY) {
                ty = Integer.parseInt(ys);
            }
        } catch (NumberFormatException ex) {
            this.statusMsg = "Enter integer X and Z (Y optional).";
            this.statusIsError = true;
            UiSounds.click();
            return null;
        }
        if (Math.abs(tx) > MAX_COORD || Math.abs(tz) > MAX_COORD) {
            this.statusMsg = "X/Z out of world range.";
            this.statusIsError = true;
            UiSounds.click();
            return null;
        }
        if (!autoY && (ty < -64 || ty > 320)) {
            this.statusMsg = "Y must be -64..320 (or blank for auto).";
            this.statusIsError = true;
            UiSounds.click();
            return null;
        }
        return new CoordSlot(true, tx, ty, tz, autoY);
    }

    private void submitCoordFire() {
        CoordSlot parsed = parseCurrentBoxes();
        if (parsed == null) return;
        this.statusMsg = "";
        this.statusIsError = false;
        List<UUID> uuids = selectedUuidList();
        int targetId = uuids.isEmpty() ? PacketArtilleryRadioAction.ALL_IN_RANGE : this.currentSelectedId;
        SemcsNetwork.CHANNEL.sendToServer(new PacketArtilleryRadioAction(
                PacketArtilleryRadioAction.MODE_FIRE_POS,
                targetId, this.currentSelectedUuid, uuids, "",
                this.salvoCount, this.shellMode, this.arcMode, this.patternMode,
                this.airWeaponMode, -1,
                new BlockPos(parsed.x(), parsed.y(), parsed.z()), parsed.autoY(),
                -1, null));
        UiSounds.confirm();
        this.onClose();
    }

    private void submitEntityLockFire() {
        if (this.selectedTargetId < 0 && this.selectedTargetUuid == null) {
            this.statusMsg = "Select a vehicle or unit target first.";
            this.statusIsError = true;
            UiSounds.click();
            return;
        }
        List<UUID> uuids = selectedUuidList();
        int targetId = uuids.isEmpty() ? PacketArtilleryRadioAction.ALL_IN_RANGE : this.currentSelectedId;
        SemcsNetwork.CHANNEL.sendToServer(new PacketArtilleryRadioAction(
                PacketArtilleryRadioAction.MODE_FIRE_ENTITY,
                targetId, this.currentSelectedUuid, uuids, "",
                this.salvoCount, this.shellMode, this.arcMode, this.patternMode,
                this.airWeaponMode, -1, null, false,
                this.selectedTargetId, this.selectedTargetUuid));
        UiSounds.confirm();
        this.onClose();
    }

    private void fillCoordBoxes(int x, @Nullable Integer y, int z, String note) {
        this.savedX = Integer.toString(x);
        this.savedY = y != null ? Integer.toString(y) : "";
        this.savedZ = Integer.toString(z);
        if (this.xBox != null) this.xBox.setValue(this.savedX);
        if (this.yBox != null) this.yBox.setValue(this.savedY);
        if (this.zBox != null) this.zBox.setValue(this.savedZ);
        this.statusMsg = note;
        this.statusIsError = false;
        UiSounds.click();
    }

    private void fillFromPlayerPos() {
        var player = Minecraft.getInstance().player;
        if (player == null) return;
        BlockPos p = player.blockPosition();
        fillCoordBoxes(p.getX(), p.getY(), p.getZ(), "Filled your position [" + p.getX() + ", " + p.getY() + ", " + p.getZ() + "]");
    }

    private void fillFromCrosshair() {
        var player = Minecraft.getInstance().player;
        if (player == null) return;
        HitResult hit = player.pick(256.0D, 0.0F, false);
        if (hit instanceof BlockHitResult bhr && hit.getType() == HitResult.Type.BLOCK) {
            BlockPos p = bhr.getBlockPos();
            fillCoordBoxes(p.getX(), p.getY(), p.getZ(), "Filled crosshair [" + p.getX() + ", " + p.getY() + ", " + p.getZ() + "]");
        } else {
            this.statusMsg = "No block within 256m under crosshair.";
            this.statusIsError = true;
            UiSounds.click();
        }
    }

    private void clearPresetSlot(int slot) {
        if (slot < 0 || slot >= ArtilleryRadioItem.PRESET_COUNT) return;
        CoordSlot c = this.presets[slot];
        if (c == null || !c.set()) return;
        this.presets[slot] = CoordSlot.EMPTY;
        SemcsNetwork.CHANNEL.sendToServer(new PacketArtilleryRadioAction(
                PacketArtilleryRadioAction.MODE_CLEAR_PRESET,
                this.currentSelectedId, this.currentSelectedUuid, selectedUuidList(), "",
                this.salvoCount, this.shellMode, this.arcMode, this.patternMode,
                this.airWeaponMode, slot, null, false, -1, null));
        this.statusMsg = "Removed saved position P" + (slot + 1);
        this.statusIsError = false;
        UiSounds.click();
    }

    private void handlePresetClick(int slot, boolean save) {
        if (slot < 0 || slot >= ArtilleryRadioItem.PRESET_COUNT) return;
        if (save) {
            CoordSlot parsed = parseCurrentBoxes();
            if (parsed == null) return;
            this.presets[slot] = parsed;
            SemcsNetwork.CHANNEL.sendToServer(new PacketArtilleryRadioAction(
                    PacketArtilleryRadioAction.MODE_SAVE_PRESET,
                    this.currentSelectedId, this.currentSelectedUuid, selectedUuidList(), "",
                    this.salvoCount, this.shellMode, this.arcMode, this.patternMode,
                    this.airWeaponMode, slot,
                    new BlockPos(parsed.x(), parsed.y(), parsed.z()), parsed.autoY(),
                    -1, null));
            this.statusMsg = "Saved P" + (slot + 1) + " [" + parsed.x() + ", " + parsed.z() + "]";
            this.statusIsError = false;
            UiSounds.confirm();
        } else {
            CoordSlot c = this.presets[slot];
            if (c == null || !c.set()) {
                this.statusMsg = "P" + (slot + 1) + " empty — R-Click or Shift-Click to save XYZ.";
                this.statusIsError = true;
                UiSounds.click();
                return;
            }
            fillCoordBoxes(c.x(), c.autoY() ? null : c.y(), c.z(),
                    "Loaded P" + (slot + 1) + " [" + c.x() + ", " + c.z() + "]");
        }
    }

    private EditBox makeCoordBox(int x, int y, int w, String initial, String hint) {
        EditBox box = new EditBox(this.font, x, y, w, 18, Component.literal(hint));
        box.setMaxLength(10);
        box.setValue(initial);
        box.setHint(Component.literal(hint).withStyle(ChatFormatting.DARK_GRAY));
        box.setFilter(s -> s.isEmpty() || COORD_PATTERN.matcher(s).matches());
        return box;
    }

    @Override
    protected void init() {
        if (this.xBox != null) this.savedX = this.xBox.getValue();
        if (this.yBox != null) this.savedY = this.yBox.getValue();
        if (this.zBox != null) this.savedZ = this.zBox.getValue();
        this.clearWidgets();
        this.xBox = null;
        this.yBox = null;
        this.zBox = null;

        int x0 = (this.width - PANEL_W) / 2;
        int y0 = panelY0();
        int caps = activeCaps();
        String roleKind = activeRoleKind();

        // Target mode switcher row: [COORDS] | [LOCK TARGET (N)] | (in lock mode: LOCK & FIRE)
        int tabY = y0 + 124;
        String coordLbl = (!this.targetLockMode ? "[" : "") + "COORDS" + (!this.targetLockMode ? "]" : "");
        this.addRenderableWidget(Button.builder(Component.literal(coordLbl), b -> {
            if (this.targetLockMode) {
                this.targetLockMode = false;
                UiSounds.click();
                this.init();
            }
        }).bounds(x0 + 10, tabY, 74, 17).build());

        String lockLbl = (this.targetLockMode ? "[" : "") + "LOCK TARGET (" + this.targets.size() + ")" + (this.targetLockMode ? "]" : "");
        this.addRenderableWidget(Button.builder(Component.literal(lockLbl), b -> {
            if (!this.targetLockMode) {
                this.targetLockMode = true;
                UiSounds.click();
                this.init();
            }
        }).bounds(x0 + 88, tabY, 134, 17).build());

        if (this.targetLockMode) {
            String lockFireLbl = isAirStrikeView() ? "LOCK & STRIKE" : "LOCK & FIRE";
            this.addRenderableWidget(Button.builder(Component.literal(lockFireLbl), b -> submitEntityLockFire())
                    .bounds(x0 + PANEL_W - 114, tabY, 104, 17).build());
        }

        // Dynamic Vehicle-Aware Options Row
        int optY = y0 + 146;
        if (isAirStrikeView()) {
            List<Integer> airModes = supportedAirModes(caps);
            if (!airModes.contains(this.airWeaponMode)) {
                this.airWeaponMode = airModes.get(0);
            }
            int availW = 344;
            int gap = 4;
            int count = airModes.size();
            int btnW = Math.min(82, (availW - gap * (count - 1)) / Math.max(1, count));
            int bx = x0 + 10;
            for (int mode : airModes) {
                boolean active = mode == this.airWeaponMode;
                String lbl = (active ? "[" : "") + ArtilleryRadioItem.airWeaponLabel(mode) + (active ? "]" : "");
                this.addRenderableWidget(Button.builder(Component.literal(lbl), b -> setAirWeapon(mode))
                        .bounds(bx, optY, btnW, 18).build());
                bx += btnW + gap;
            }
        } else if (isAirdropView()) {
            // info strip rendered
        } else if (isGunshipView()) {
            this.addRenderableWidget(Button.builder(
                            Component.literal("PAT: " + ArtilleryRadioItem.patternLabel(this.patternMode)),
                            b -> cyclePattern())
                    .bounds(x0 + 10, optY, 132, 18).build());
        } else if ("MIXED".equals(roleKind)) {
            int bx = x0 + 10;
            List<Integer> shells = supportedShellModes(caps);
            if (shells.size() > 1) {
                this.addRenderableWidget(Button.builder(
                                Component.literal("SHL:" + ArtilleryRadioItem.shellLabel(this.shellMode)),
                                b -> cycleShell())
                        .bounds(bx, optY, 76, 18).build());
                bx += 80;
            }
            if ((caps & PacketOpenArtilleryRadio.CAP_ARC) != 0) {
                this.addRenderableWidget(Button.builder(
                                Component.literal("ARC:" + ArtilleryRadioItem.arcLabel(this.arcMode)),
                                b -> toggleArc())
                        .bounds(bx, optY, 72, 18).build());
                bx += 76;
            }
            if ((caps & PacketOpenArtilleryRadio.CAP_PATTERN) != 0) {
                this.addRenderableWidget(Button.builder(
                                Component.literal("PAT:" + ArtilleryRadioItem.patternLabel(this.patternMode)),
                                b -> cyclePattern())
                        .bounds(bx, optY, 84, 18).build());
                bx += 88;
            }
            if ((caps & PacketOpenArtilleryRadio.CAP_ANY_AIR_WEAPON) != 0) {
                this.addRenderableWidget(Button.builder(
                                Component.literal("AIR:" + ArtilleryRadioItem.airWeaponLabel(this.airWeaponMode)),
                                b -> cycleAirWeapon())
                        .bounds(bx, optY, Math.max(82, (x0 + 354) - bx), 18).build());
            }
        } else {
            int bx = x0 + 10;
            List<Integer> shells = supportedShellModes(caps);
            if (shells.size() > 1) {
                if (!shells.contains(this.shellMode)) {
                    this.shellMode = ArtilleryRadioItem.SHELL_AUTO;
                }
                this.addRenderableWidget(Button.builder(
                                Component.literal("SHELL: " + ArtilleryRadioItem.shellLabel(this.shellMode)),
                                b -> cycleShell())
                        .bounds(bx, optY, 108, 18).build());
                bx += 112;
            }
            if ((caps & PacketOpenArtilleryRadio.CAP_ARC) != 0) {
                this.addRenderableWidget(Button.builder(
                                Component.literal("ARC: " + ArtilleryRadioItem.arcLabel(this.arcMode)),
                                b -> toggleArc())
                        .bounds(bx, optY, 96, 18).build());
                bx += 100;
            }
            if ((caps & PacketOpenArtilleryRadio.CAP_PATTERN) != 0) {
                this.addRenderableWidget(Button.builder(
                                Component.literal("PAT: " + ArtilleryRadioItem.patternLabel(this.patternMode)),
                                b -> cyclePattern())
                        .bounds(bx, optY, 118, 18).build());
            }
            if (hasSsbnSelected()) {
                this.addRenderableWidget(Button.builder(Component.literal("DIVE / SURF"), b -> toggleSsbnDepth())
                        .bounds(x0 + PANEL_W - 102, optY, 92, 18).build());
            }
        }

        // Direct XYZ mission input row (only in COORDS mode)
        if (!this.targetLockMode) {
            int xyzY = y0 + 170;
            this.xBox = makeCoordBox(x0 + 22, xyzY, 64, this.savedX, "X");
            this.yBox = makeCoordBox(x0 + 100, xyzY, 44, this.savedY, "auto");
            this.zBox = makeCoordBox(x0 + 158, xyzY, 64, this.savedZ, "Z");
            this.addRenderableWidget(this.xBox);
            this.addRenderableWidget(this.yBox);
            this.addRenderableWidget(this.zBox);
            this.addRenderableWidget(Button.builder(Component.literal("HERE"), b -> fillFromPlayerPos())
                    .bounds(x0 + 228, xyzY, 46, 18).build());
            this.addRenderableWidget(Button.builder(Component.literal("AIM"), b -> fillFromCrosshair())
                    .bounds(x0 + 278, xyzY, 42, 18).build());
            String fireBtnLabel = isAirdropView() ? "DROP XYZ"
                    : (isGunshipView() ? "ORBIT XYZ"
                    : (isAirStrikeView() ? "STRIKE XYZ" : "FIRE XYZ"));
            this.addRenderableWidget(Button.builder(Component.literal(fireBtnLabel), b -> submitCoordFire())
                    .bounds(x0 + 324, xyzY, 102, 18).build());
        }

        // Dynamic Salvo / Ordnance count selector row (hidden for pure AIRDROP transports)
        if (!isAirdropView() && (caps & PacketOpenArtilleryRadio.CAP_SALVO) != 0) {
            int salvoY = y0 + 244;
            int sx = x0 + 62;
            this.addRenderableWidget(Button.builder(Component.literal("-"),
                            b -> updateSalvo(this.salvoCount <= 1 ? 0 : this.salvoCount - 1))
                    .bounds(sx, salvoY, 20, 18).build());
            this.addRenderableWidget(Button.builder(Component.literal("+"),
                            b -> updateSalvo(this.salvoCount + 1))
                    .bounds(sx + 74, salvoY, 20, 18).build());

            boolean lowCountAir = isAirStrikeView()
                    && (this.airWeaponMode == ArtilleryRadioItem.AIR_BOMB
                    || this.airWeaponMode == ArtilleryRadioItem.AIR_MISSILE);
            int[] presetsVal = lowCountAir ? new int[]{1, 2, 4, 8, 0} : new int[]{1, 5, 10, 20, 0};
            String[] presetLabels = lowCountAir
                    ? new String[]{"1", "2", "4", "8", "MAX"}
                    : new String[]{"1", "5", "10", "20", "MAX"};
            int px = sx + 102;
            for (int i = 0; i < presetsVal.length; i++) {
                final int val = presetsVal[i];
                int bw = (val == 0) ? 42 : 30;
                String txt = (this.salvoCount == val ? "[" : "") + presetLabels[i] + (this.salvoCount == val ? "]" : "");
                this.addRenderableWidget(Button.builder(Component.literal(txt), b -> updateSalvo(val))
                        .bounds(px, salvoY, bw, 18).build());
                px += bw + 4;
            }
        }

        // Bottom command row: ALL | CLEAR | STOP FIRE | CLOSE
        int botY = y0 + PANEL_H - 28;
        this.addRenderableWidget(Button.builder(
                        Component.literal("ALL (" + this.entries.size() + ")"),
                        b -> {
                            boolean alreadyAll = this.selectedUuids.isEmpty();
                            this.selectedUuids.clear();
                            syncSelectionToServer();
                            UiSounds.confirm();
                            if (alreadyAll) {
                                this.onClose();
                            } else {
                                this.statusMsg = "Tuned: ALL IN RANGE (" + this.entries.size() + ")";
                                this.statusIsError = false;
                                this.init();
                            }
                        })
                .bounds(x0 + 10, botY, 96, 20).build());

        this.addRenderableWidget(Button.builder(
                        Component.literal("SELECT ALL"),
                        b -> {
                            this.selectedUuids.clear();
                            for (BatteryEntry e : this.entries) {
                                this.selectedUuids.add(e.unitUuid());
                            }
                            syncSelectionToServer();
                            UiSounds.confirm();
                            this.statusMsg = "Checked all " + this.selectedUuids.size() + " batteries";
                            this.statusIsError = false;
                            this.init();
                        })
                .bounds(x0 + 110, botY, 82, 20).build());

        String cancelLabel = (isAirStrikeView() || isAirdropView() || isGunshipView()) ? "ABORT" : "STOP FIRE";
        this.addRenderableWidget(Button.builder(
                        Component.literal(cancelLabel),
                        b -> {
                            SemcsNetwork.CHANNEL.sendToServer(new PacketArtilleryRadioAction(
                                    PacketArtilleryRadioAction.MODE_CANCEL,
                                    this.currentSelectedId, this.currentSelectedUuid, selectedUuidList(), "",
                                    this.salvoCount));
                            UiSounds.click();
                            this.onClose();
                        })
                .bounds(x0 + 198, botY, 114, 20).build());

        this.addRenderableWidget(Button.builder(
                        Component.literal("CLOSE"),
                        b -> this.onClose())
                .bounds(x0 + PANEL_W - 116, botY, 106, 20).build());
    }

    @Override
    public boolean mouseClicked(double mouseX, double mouseY, int button) {
        int x0 = (this.width - PANEL_W) / 2;
        int y0 = panelY0();

        if (!this.targetLockMode) {
            // Preset chips P1..P3
            int preY = y0 + 194;
            if (mouseY >= preY && mouseY < preY + 18 && (button == 0 || button == 1 || button == 2)) {
                int chipW = 134;
                int gap = 7;
                for (int s = 0; s < ArtilleryRadioItem.PRESET_COUNT; s++) {
                    int cx = x0 + 10 + s * (chipW + gap);
                    if (mouseX >= cx && mouseX < cx + chipW) {
                        CoordSlot c = this.presets[s];
                        boolean has = c != null && c.set();
                        boolean hitDel = has && mouseX >= cx + chipW - 16;
                        if (button == 2 || (button == 0 && hitDel)) {
                            clearPresetSlot(s);
                            return true;
                        }
                        boolean save = (button == 1) || Screen.hasShiftDown();
                        handlePresetClick(s, save);
                        return true;
                    }
                }
            }
        } else if (button == 0) {
            // Target lock list rows (single-click selects, double-click locks & fires)
            int tx = x0 + 10;
            int tw = PANEL_W - 20;
            int visibleT = Math.min(MAX_VISIBLE_TARGETS, Math.max(0, this.targets.size() - this.targetScrollOffset));
            for (int i = 0; i < visibleT; i++) {
                int ty = y0 + 170 + i * TGT_ROW_STEP;
                if (mouseX >= tx && mouseX < tx + tw && mouseY >= ty && mouseY < ty + TGT_ROW_H) {
                    int idx = i + this.targetScrollOffset;
                    TargetEntry t = this.targets.get(idx);
                    this.selectedTargetId = t.entityId();
                    this.selectedTargetUuid = t.entityUuid();
                    long now = System.currentTimeMillis();
                    boolean dbl = (idx == this.lastTgtClickIdx) && (now - this.lastTgtClickMs <= 380L);
                    this.lastTgtClickIdx = idx;
                    this.lastTgtClickMs = now;
                    this.statusMsg = "Locked: [" + t.tag() + "] " + t.name() + " (" + Math.round(t.distance()) + "m)";
                    this.statusIsError = false;
                    UiSounds.click();
                    if (dbl) {
                        submitEntityLockFire();
                    }
                    return true;
                }
            }
        }

        // Battery rows: single-click toggles multi-select checkbox; double-click confirms & closes for crosshair
        if (button == 0) {
            int rx = x0 + 10;
            int rw = PANEL_W - 20;
            int visible = Math.min(MAX_VISIBLE, Math.max(0, this.entries.size() - this.scrollOffset));
            for (int i = 0; i < visible; i++) {
                int ry = y0 + 26 + i * ROW_STEP;
                if (mouseX >= rx && mouseX < rx + rw && mouseY >= ry && mouseY < ry + ROW_H) {
                    int entryIdx = i + this.scrollOffset;
                    long now = System.currentTimeMillis();
                    boolean dbl = (entryIdx == this.lastRowClickIdx) && (now - this.lastRowClickMs <= 380L);
                    this.lastRowClickIdx = entryIdx;
                    this.lastRowClickMs = now;
                    toggleBatteryRow(this.entries.get(entryIdx), dbl);
                    return true;
                }
            }
        }
        return super.mouseClicked(mouseX, mouseY, button);
    }

    @Override
    public boolean keyPressed(int keyCode, int scanCode, int modifiers) {
        if ((keyCode == 257 || keyCode == 335) && !this.targetLockMode
                && ((this.xBox != null && this.xBox.isFocused())
                || (this.yBox != null && this.yBox.isFocused())
                || (this.zBox != null && this.zBox.isFocused()))) {
            submitCoordFire();
            return true;
        }
        return super.keyPressed(keyCode, scanCode, modifiers);
    }

    @Override
    public boolean mouseScrolled(double mouseX, double mouseY, double delta) {
        int y0 = panelY0();
        if (this.targetLockMode && mouseY >= y0 + 166 && mouseY <= y0 + 236 && this.targets.size() > MAX_VISIBLE_TARGETS) {
            int maxOff = this.targets.size() - MAX_VISIBLE_TARGETS;
            this.targetScrollOffset = Math.max(0, Math.min(maxOff, this.targetScrollOffset + (delta < 0 ? 1 : -1)));
            return true;
        }
        if (this.entries.size() > MAX_VISIBLE) {
            int maxOff = this.entries.size() - MAX_VISIBLE;
            this.scrollOffset = Math.max(0, Math.min(maxOff, this.scrollOffset + (delta < 0 ? 1 : -1)));
            return true;
        }
        return super.mouseScrolled(mouseX, mouseY, delta);
    }

    @Override
    public void render(GuiGraphics g, int mouseX, int mouseY, float partialTick) {
        this.renderBackground(g);
        int x0 = (this.width - PANEL_W) / 2;
        int y0 = panelY0();
        BatteryEntry single = singleSelectedEntry();
        String roleKind = activeRoleKind();

        // Tactical slate radio frame with glowing emerald header strip
        g.fill(x0 - 2, y0 - 2, x0 + PANEL_W + 2, y0 + PANEL_H + 2, 0xFF283A32);
        g.fill(x0, y0, x0 + PANEL_W, y0 + PANEL_H, 0xF210161D);
        g.fill(x0, y0, x0 + PANEL_W, y0 + 22, 0xFF172620);
        g.fill(x0, y0 + 21, x0 + PANEL_W, y0 + 22, 0xFF3BF59C);

        String title;
        if (single != null) {
            title = "SUPPORT RADIO — " + single.roleTag() + " [" + this.font.plainSubstrByWidth(single.name(), 150) + "]";
        } else if (this.selectedUuids.size() > 1) {
            title = "SUPPORT RADIO — MULTI-SELECT (" + this.selectedUuids.size() + " BATTERIES)";
        } else {
            title = "TACTICAL SUPPORT RADIO";
        }
        g.drawCenteredString(this.font, title, this.width / 2, y0 + 7, 0xFF3BF59C);

        // Render clickable multi-select battery row cards
        int rx = x0 + 10;
        int rw = PANEL_W - 20;
        int visible = Math.min(MAX_VISIBLE, Math.max(0, this.entries.size() - this.scrollOffset));
        for (int i = 0; i < visible; i++) {
            BatteryEntry e = this.entries.get(i + this.scrollOffset);
            int ry = y0 + 26 + i * ROW_STEP;
            boolean hovered = mouseX >= rx && mouseX < rx + rw && mouseY >= ry && mouseY < ry + ROW_H;
            boolean selected = isRowSelected(e);

            int border = hovered ? 0xFFFFFFFF : (selected ? 0xFF3BF59C : 0xFF2C3B47);
            int bg = selected ? 0xFF1A2D25 : (hovered ? 0xFF1C2733 : 0xFF141C24);
            g.fill(rx, ry, rx + rw, ry + ROW_H, border);
            g.fill(rx + 1, ry + 1, rx + rw - 1, ry + ROW_H - 1, bg);

            // Multi-select checkbox
            int cbX = rx + 4;
            int cbY = ry + 5;
            g.fill(cbX, cbY, cbX + 11, cbY + 11, selected ? 0xFF3BF59C : 0xFF475569);
            g.fill(cbX + 1, cbY + 1, cbX + 10, cbY + 10, selected ? 0xFF113325 : 0xFF0E141B);
            if (selected) {
                g.drawCenteredString(this.font, "x", cbX + 6, cbY + 1, 0xFF3BF59C);
            }

            int roleCol = switch (e.roleTag()) {
                case "ARTY" -> 0xFFD97706;
                case "SSBN" -> 0xFF1D4ED8;
                case "TYPE-63" -> 0xFFEA580C;
                case "MORTAR" -> 0xFFCA8A04;
                case "CAS" -> 0xFF7C3AED;
                case "GUNSHIP" -> 0xFF9333EA;
                case "AIRDROP" -> 0xFF0284C7;
                case "UCAV" -> 0xFF0D9488;
                default -> 0xFF475569;
            };
            int bx = cbX + 15;
            int chipW = this.font.width(e.roleTag()) + 8;
            g.fill(bx, ry + 4, bx + chipW, ry + 17, roleCol);
            g.drawString(this.font, e.roleTag(), bx + 4, ry + 7, 0xFFFFFFFF, false);

            String resText = "AIRDROP".equals(e.roleTag())
                    ? (e.loadedRounds() + " PAX")
                    : (e.ammoCount() < 0 ? "INF"
                    : (e.ammoCount() == 0 ? "0 RES" : ("RES " + e.ammoCount())));
            int resW = this.font.width(resText);

            String loadText;
            int loadBg;
            int loadFg;
            if (e.loadedRounds() < 0) {
                loadText = "STANDBY";
                loadBg = 0xFF16374A;
                loadFg = 0xFF38BDF8;
            } else if ("AIRDROP".equals(e.roleTag())) {
                loadText = e.loadedRounds() > 0 ? "CARGO READY" : "EMPTY";
                loadBg = e.loadedRounds() > 0 ? 0xFF144226 : 0xFF423812;
                loadFg = e.loadedRounds() > 0 ? 0xFF4ADE80 : 0xFFFACC15;
            } else if ("CAS".equals(e.roleTag()) || "UCAV".equals(e.roleTag()) || "GUNSHIP".equals(e.roleTag())) {
                loadText = e.readyToFire() ? "ARMED" : "LOW AMMO";
                loadBg = e.readyToFire() ? 0xFF144226 : 0xFF4A3210;
                loadFg = e.readyToFire() ? 0xFF4ADE80 : 0xFFFBBF24;
            } else if (e.ammoCount() == 0 && e.loadedRounds() == 0) {
                loadText = "NO AMMO";
                loadBg = 0xFF4A1818;
                loadFg = 0xFFFF6B6B;
            } else if (e.ammoCount() < 0 && e.readyToFire()) {
                loadText = "READY / INF";
                loadBg = 0xFF144226;
                loadFg = 0xFF4ADE80;
            } else if (e.loadedRounds() > 0 && e.readyToFire()) {
                loadText = "LOADED " + e.loadedRounds() + "/" + Math.max(1, e.magCapacity());
                loadBg = 0xFF144226;
                loadFg = 0xFF4ADE80;
            } else if (e.loadedRounds() > 0) {
                loadText = "DEPLOY " + e.loadedRounds() + "/" + Math.max(1, e.magCapacity());
                loadBg = 0xFF4A3210;
                loadFg = 0xFFFBBF24;
            } else {
                loadText = "UNLOADED 0/" + Math.max(1, e.magCapacity());
                loadBg = 0xFF423812;
                loadFg = 0xFFFACC15;
            }
            int loadW = this.font.width(loadText) + 10;
            int loadX = rx + rw - 6 - resW - 6 - loadW;
            g.fill(loadX, ry + 4, loadX + loadW, ry + 17, loadBg);
            g.drawString(this.font, loadText, loadX + 5, ry + 7, loadFg, false);
            g.drawString(this.font, resText, rx + rw - 6 - resW, ry + 7,
                    e.ammoCount() == 0 ? 0xFFFF7A7A : 0xFFCBD5E1, false);

            boolean isAirRole = "CAS".equals(e.roleTag()) || "UCAV".equals(e.roleTag())
                    || "GUNSHIP".equals(e.roleTag()) || "AIRDROP".equals(e.roleTag());
            String rangeText = isAirRole
                    ? String.format("%dm", Math.round(e.distance()))
                    : String.format("%dm/%dm", Math.round(e.distance()), Math.round(e.maxRange()));
            int rangeW = this.font.width(rangeText);
            int nameX = bx + chipW + 6;
            int nameMaxW = Math.max(40, loadX - nameX - rangeW - 10);
            String clippedName = this.font.plainSubstrByWidth(e.name(), nameMaxW);
            g.drawString(this.font, clippedName, nameX, ry + 7, 0xFFF1F5F9, false);
            g.drawString(this.font, rangeText, loadX - rangeW - 6, ry + 7, 0xFF94A3B8, false);
        }

        if (this.entries.size() > MAX_VISIBLE) {
            int maxOff = this.entries.size() - MAX_VISIBLE;
            String scr = (this.scrollOffset + 1) + "-" + Math.min(this.entries.size(), this.scrollOffset + MAX_VISIBLE)
                    + "/" + this.entries.size() + " (scroll)";
            g.drawString(this.font, scr, x0 + PANEL_W - 10 - this.font.width(scr), y0 + 7, 0xFF94A3B8, false);
            if (this.scrollOffset > maxOff) this.scrollOffset = maxOff;
        }

        if (this.entries.isEmpty()) {
            g.drawCenteredString(this.font, "No crewed Artillery, Mortar, or CAS Aircraft found.",
                    this.width / 2, y0 + 60, 0xFFAAAAAA);
            g.drawCenteredString(this.font, "Assign crew to Artillery / Mortar / A-10A / AC-130 / A400M / MQ-9 first.",
                    this.width / 2, y0 + 76, 0xFF777777);
        }

        // Divider + selection badge
        g.fill(x0 + 10, y0 + 119, x0 + PANEL_W - 10, y0 + 120, 0xFF24333C);
        boolean isAll = isAllMode();
        if (isAirdropView()) {
            g.drawString(this.font, "PARADROP: Flies over target, opens ramp & drops cargo + troops",
                    x0 + 12, y0 + 151, 0xFF38BDF8, false);
        } else if (isGunshipView()) {
            g.drawString(this.font, "PYLON ORBIT: Side-cannon fire",
                    x0 + 148, y0 + 151, 0xFFC084FC, false);
        }
        String modeBadge = isAll
                ? ("ALL (" + roleKind + ")")
                : (this.selectedUuids.size() + "x " + roleKind);
        g.drawString(this.font, modeBadge, x0 + PANEL_W - 10 - this.font.width(modeBadge),
                y0 + 151, isAll ? 0xFFFBBF24 : 0xFF3BF59C, false);

        if (!this.targetLockMode) {
            // COORDS mode: XYZ axis labels + P1..P3 preset chips
            int xyzY = y0 + 170;
            g.drawString(this.font, "X", x0 + 12, xyzY + 5, 0xFF3BF59C, false);
            g.drawString(this.font, "Y", x0 + 91, xyzY + 5, 0xFF94A3B8, false);
            g.drawString(this.font, "Z", x0 + 149, xyzY + 5, 0xFF3BF59C, false);

            int preY = y0 + 194;
            int chipW = 134;
            int gap = 7;
            for (int s = 0; s < ArtilleryRadioItem.PRESET_COUNT; s++) {
                int cx = x0 + 10 + s * (chipW + gap);
                boolean hov = mouseX >= cx && mouseX < cx + chipW && mouseY >= preY && mouseY < preY + 18;
                CoordSlot c = this.presets[s];
                boolean has = c != null && c.set();
                boolean hovDel = has && hov && mouseX >= cx + chipW - 16;

                int border = hov ? 0xFFFFFFFF : (has ? 0xFF2F7A5A : 0xFF2A3642);
                int bg = has ? 0xFF152620 : 0xFF141B22;
                g.fill(cx, preY, cx + chipW, preY + 18, border);
                g.fill(cx + 1, preY + 1, cx + chipW - 1, preY + 17, bg);

                String text = has
                        ? ("P" + (s + 1) + ": " + c.x() + "," + c.z())
                        : ("P" + (s + 1) + ": [empty]");
                int textMaxW = has ? (chipW - 22) : (chipW - 8);
                String clipped = this.font.plainSubstrByWidth(text, textMaxW);
                g.drawString(this.font, clipped, cx + 4, preY + 5, has ? 0xFF86EFAC : 0xFF64748B, false);

                if (has) {
                    int delX = cx + chipW - 16;
                    g.fill(delX, preY + 1, cx + chipW - 1, preY + 17, hovDel ? 0xFF991B1B : 0xFF3F1616);
                    g.drawCenteredString(this.font, "X", delX + 8, preY + 5, hovDel ? 0xFFFFFFFF : 0xFFF87171);
                }
            }
        } else {
            // LOCK TARGET mode: scrollable list of tracked vehicles & units
            int tx = x0 + 10;
            int tw = PANEL_W - 20;
            if (this.targets.isEmpty()) {
                g.drawCenteredString(this.font, "No enemy/allied vehicles or units detected within 1200m.",
                        this.width / 2, y0 + 190, 0xFF94A3B8);
            } else {
                int visibleT = Math.min(MAX_VISIBLE_TARGETS, Math.max(0, this.targets.size() - this.targetScrollOffset));
                for (int i = 0; i < visibleT; i++) {
                    TargetEntry t = this.targets.get(i + this.targetScrollOffset);
                    int ty = y0 + 170 + i * TGT_ROW_STEP;
                    boolean hov = mouseX >= tx && mouseX < tx + tw && mouseY >= ty && mouseY < ty + TGT_ROW_H;
                    boolean sel = (this.selectedTargetUuid != null && this.selectedTargetUuid.equals(t.entityUuid()))
                            || t.entityId() == this.selectedTargetId;
                    int border = hov ? 0xFFFFFFFF : (sel ? 0xFFFF6B6B : 0xFF2C3B47);
                    int bg = sel ? 0xFF3A1A1E : (hov ? 0xFF1E2630 : 0xFF141B22);
                    g.fill(tx, ty, tx + tw, ty + TGT_ROW_H, border);
                    g.fill(tx + 1, ty + 1, tx + tw - 1, ty + TGT_ROW_H - 1, bg);

                    int tagCol = t.allied() ? 0xFF0284C7 : 0xFFB91C1C;
                    String badge = t.allied() ? (t.tag() + " ALLY") : t.tag();
                    int bw = this.font.width(badge) + 8;
                    g.fill(tx + 3, ty + 2, tx + 3 + bw, ty + 15, tagCol);
                    g.drawString(this.font, badge, tx + 7, ty + 5, 0xFFFFFFFF, false);

                    String rightInfo = String.format("[%d,%d] %dm", t.x(), t.z(), Math.round(t.distance()));
                    int rwInfo = this.font.width(rightInfo);
                    int nameX = tx + 3 + bw + 6;
                    int nameMaxW = Math.max(40, tw - (nameX - tx) - rwInfo - 8);
                    g.drawString(this.font, this.font.plainSubstrByWidth(t.name(), nameMaxW),
                            nameX, ty + 5, sel ? 0xFFFFFFFF : 0xFFE2E8F0, false);
                    g.drawString(this.font, rightInfo, tx + tw - 5 - rwInfo, ty + 5, 0xFF94A3B8, false);
                }
            }
        }

        // Status / Hint line (surfaces newest live tactical alert when idle)
        int statusY = y0 + 229;
        if (!this.statusMsg.isEmpty()) {
            g.drawString(this.font, this.font.plainSubstrByWidth(this.statusMsg, PANEL_W - 24),
                    x0 + 12, statusY, this.statusIsError ? 0xFFFF6B6B : 0xFF3BF59C, false);
        } else if (!UnitMarkerStore.alerts().isEmpty()) {
            List<String> al = UnitMarkerStore.alerts();
            g.drawString(this.font, this.font.plainSubstrByWidth(al.get(al.size() - 1), PANEL_W - 24),
                    x0 + 12, statusY, 0xFFFBBF24, false);
        } else if (this.targetLockMode) {
            g.drawString(this.font, "Click target to select | Double-click or LOCK & FIRE to track & engage | Scroll list",
                    x0 + 12, statusY, 0xFF64748B, false);
        } else {
            g.drawString(this.font, "Click batteries to multi-select | P1-P3: L-Load R-Save [X]-Del | Blank Y = auto",
                    x0 + 12, statusY, 0xFF64748B, false);
        }

        // Dynamic Salvo / Ordnance row readout
        if (isAirdropView()) {
            g.drawString(this.font, "STATUS: Pick XYZ or target and click DROP (or close & right-click crosshair)",
                    x0 + 12, y0 + 249, 0xFF94A3B8, false);
        } else if ((activeCaps() & PacketOpenArtilleryRadio.CAP_SALVO) != 0) {
            int salvoY = y0 + 244;
            String salvoLabel = isAirStrikeView() ? "LIMIT:" : "SALVO:";
            g.drawString(this.font, salvoLabel, x0 + 12, salvoY + 5, 0xFFD8E6C8, false);
            String unitWord = (isAirStrikeView() && (this.airWeaponMode == ArtilleryRadioItem.AIR_BOMB
                    || this.airWeaponMode == ArtilleryRadioItem.AIR_MISSILE)) ? "x" : " rds";
            String salvoText = this.salvoCount > 0 ? (this.salvoCount + unitWord) : "MAX";
            g.drawCenteredString(this.font, salvoText, x0 + 62 + 47, salvoY + 5, 0xFFFFD24D);
        }

        super.render(g, mouseX, mouseY, partialTick);
    }

    private boolean hasSsbnSelected() {
        for (BatteryEntry e : this.entries) {
            if ("SSBN".equals(e.roleTag()) && (this.selectedUuids.isEmpty() || this.selectedUuids.contains(e.unitUuid()))) {
                return true;
            }
        }
        return false;
    }

    private void toggleSsbnDepth() {
        List<Integer> ids = new ArrayList<>();
        for (BatteryEntry e : this.entries) {
            if ("SSBN".equals(e.roleTag()) && e.unitId() >= 0
                    && (this.selectedUuids.isEmpty() || this.selectedUuids.contains(e.unitUuid()))) {
                ids.add(e.unitId());
            }
        }
        if (ids.isEmpty()) {
            this.statusMsg = "SSBN out of loaded range to toggle depth.";
            this.statusIsError = true;
            return;
        }
        int[] raw = ids.stream().mapToInt(Integer::intValue).toArray();
        SemcsNetwork.CHANNEL.sendToServer(new com.poseidon.sem_classsystem.network.PacketSbwOrder(
                com.poseidon.sem_classsystem.network.PacketSbwOrder.Action.SUB_TOGGLE_DEPTH,
                raw, null, -1));
        this.statusMsg = "Sent Dive / Surface toggle to " + raw.length + " SSBN(s).";
        this.statusIsError = false;
        UiSounds.confirm();
    }

    @Override
    public boolean isPauseScreen() {
        return false;
    }
}
