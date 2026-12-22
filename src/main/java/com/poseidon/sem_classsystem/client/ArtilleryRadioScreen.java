package com.poseidon.sem_classsystem.client;

import com.poseidon.sem_classsystem.item.ArtilleryRadioItem;
import com.poseidon.sem_classsystem.item.ArtilleryRadioItem.CoordSlot;
import com.poseidon.sem_classsystem.network.PacketArtilleryRadioAction;
import com.poseidon.sem_classsystem.network.PacketOpenArtilleryRadio;
import com.poseidon.sem_classsystem.network.PacketOpenArtilleryRadio.BatteryEntry;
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

import java.util.List;
import java.util.UUID;

// Tactical fire-control radio UI opened by ArtilleryRadioItem.
// Supports battery tuning, shell/arc/pattern selection, direct XYZ fire with HERE/AIM fill,
// 3 saved fire-plan presets (P1-P3), and salvo count control.
public class ArtilleryRadioScreen extends Screen {

    private static final int PANEL_W = 416;
    private static final int PANEL_H = 294;
    private static final int ROW_H = 22;
    private static final int ROW_STEP = 25;
    private static final int MAX_VISIBLE = 5;
    private static final int MAX_COORD = 30_000_000;

    private final List<BatteryEntry> entries;
    private int currentSelectedId;
    @javax.annotation.Nullable
    private UUID currentSelectedUuid;
    private int salvoCount;
    private int shellMode;
    private int arcMode;
    private int patternMode;
    private final CoordSlot[] presets;
    private int scrollOffset = 0;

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

    public ArtilleryRadioScreen(PacketOpenArtilleryRadio msg) {
        super(Component.translatable("item.sem_classsystem.artillery_radio"));
        this.entries = msg.entries();
        this.currentSelectedId = msg.currentSelectedId();
        this.currentSelectedUuid = msg.currentSelectedUuid();
        this.salvoCount = msg.salvoCount();
        this.shellMode = msg.shellMode();
        this.arcMode = msg.arcMode();
        this.patternMode = msg.patternMode();
        this.presets = msg.presets().clone();
        CoordSlot last = msg.lastCoord();
        if (last != null && last.set()) {
            this.savedX = Integer.toString(last.x());
            this.savedY = last.autoY() ? "" : Integer.toString(last.y());
            this.savedZ = Integer.toString(last.z());
        }
    }

    private void syncOptions() {
        SemcsNetwork.CHANNEL.sendToServer(new PacketArtilleryRadioAction(
                PacketArtilleryRadioAction.MODE_SET_OPTIONS,
                this.currentSelectedId, this.currentSelectedUuid, "",
                this.salvoCount, this.shellMode, this.arcMode, this.patternMode, -1, null, false));
    }

    private void updateSalvo(int next) {
        this.salvoCount = Math.max(0, Math.min(999, next));
        syncOptions();
        UiSounds.click();
        this.init();
    }

    private void cycleShell() {
        this.shellMode = (this.shellMode + 1) % 5;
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

    private boolean isRowSelected(BatteryEntry e) {
        return (this.currentSelectedUuid != null && this.currentSelectedUuid.equals(e.unitUuid()))
                || (this.currentSelectedUuid == null && e.unitId() == this.currentSelectedId);
    }

    private void selectBatteryInPlace(BatteryEntry chosen, boolean closeAfter) {
        this.currentSelectedId = chosen.unitId();
        this.currentSelectedUuid = chosen.unitUuid();
        SemcsNetwork.CHANNEL.sendToServer(new PacketArtilleryRadioAction(
                PacketArtilleryRadioAction.MODE_SELECT,
                chosen.unitId(),
                chosen.unitUuid(),
                "[" + chosen.roleTag() + "] " + chosen.name(),
                this.salvoCount, this.shellMode, this.arcMode, this.patternMode, -1, null, false));
        UiSounds.confirm();
        if (closeAfter) {
            this.onClose();
        } else {
            this.statusMsg = "Tuned: " + chosen.name() + " (double-click to close for crosshair)";
            this.statusIsError = false;
        }
    }

    @javax.annotation.Nullable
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
        int targetId = (this.currentSelectedId == -1 && this.currentSelectedUuid == null)
                ? PacketArtilleryRadioAction.ALL_IN_RANGE
                : this.currentSelectedId;
        SemcsNetwork.CHANNEL.sendToServer(new PacketArtilleryRadioAction(
                PacketArtilleryRadioAction.MODE_FIRE_POS,
                targetId, this.currentSelectedUuid, "",
                this.salvoCount, this.shellMode, this.arcMode, this.patternMode, -1,
                new BlockPos(parsed.x(), parsed.y(), parsed.z()), parsed.autoY()));
        UiSounds.confirm();
        this.onClose();
    }

    private void fillCoordBoxes(int x, @javax.annotation.Nullable Integer y, int z, String note) {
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

    private void handlePresetClick(int slot, boolean save) {
        if (slot < 0 || slot >= ArtilleryRadioItem.PRESET_COUNT) return;
        if (save) {
            CoordSlot parsed = parseCurrentBoxes();
            if (parsed == null) return;
            this.presets[slot] = parsed;
            SemcsNetwork.CHANNEL.sendToServer(new PacketArtilleryRadioAction(
                    PacketArtilleryRadioAction.MODE_SAVE_PRESET,
                    this.currentSelectedId, this.currentSelectedUuid, "",
                    this.salvoCount, this.shellMode, this.arcMode, this.patternMode, slot,
                    new BlockPos(parsed.x(), parsed.y(), parsed.z()), parsed.autoY()));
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
        box.setFilter(s -> s.isEmpty() || s.matches("-?\\d*"));
        return box;
    }

    @Override
    protected void init() {
        if (this.xBox != null) this.savedX = this.xBox.getValue();
        if (this.yBox != null) this.savedY = this.yBox.getValue();
        if (this.zBox != null) this.savedZ = this.zBox.getValue();
        this.clearWidgets();
        int x0 = (this.width - PANEL_W) / 2;
        int y0 = (this.height - PANEL_H) / 2;

        // Fire options row: Shell / Arc / Pattern
        int optY = y0 + 158;
        this.addRenderableWidget(Button.builder(
                        Component.literal("SHELL: " + ArtilleryRadioItem.shellLabel(this.shellMode)),
                        b -> cycleShell())
                .bounds(x0 + 10, optY, 108, 18).build());
        this.addRenderableWidget(Button.builder(
                        Component.literal("ARC: " + ArtilleryRadioItem.arcLabel(this.arcMode)),
                        b -> toggleArc())
                .bounds(x0 + 122, optY, 94, 18).build());
        this.addRenderableWidget(Button.builder(
                        Component.literal("PAT: " + ArtilleryRadioItem.patternLabel(this.patternMode)),
                        b -> cyclePattern())
                .bounds(x0 + 220, optY, 118, 18).build());

        // Direct XYZ fire mission input row
        int xyzY = y0 + 182;
        this.xBox = makeCoordBox(x0 + 22, xyzY, 62, this.savedX, "X");
        this.yBox = makeCoordBox(x0 + 98, xyzY, 44, this.savedY, "auto");
        this.zBox = makeCoordBox(x0 + 156, xyzY, 62, this.savedZ, "Z");
        this.addRenderableWidget(this.xBox);
        this.addRenderableWidget(this.yBox);
        this.addRenderableWidget(this.zBox);
        this.addRenderableWidget(Button.builder(Component.literal("HERE"), b -> fillFromPlayerPos())
                .bounds(x0 + 224, xyzY, 46, 18).build());
        this.addRenderableWidget(Button.builder(Component.literal("AIM"), b -> fillFromCrosshair())
                .bounds(x0 + 274, xyzY, 42, 18).build());
        this.addRenderableWidget(Button.builder(Component.literal("FIRE XYZ"), b -> submitCoordFire())
                .bounds(x0 + 320, xyzY, 86, 18).build());

        // Salvo round-count selector row
        int salvoY = y0 + 242;
        int sx = x0 + 60;
        this.addRenderableWidget(Button.builder(Component.literal("-"),
                        b -> updateSalvo(this.salvoCount <= 1 ? 0 : this.salvoCount - 1))
                .bounds(sx, salvoY, 20, 18).build());
        this.addRenderableWidget(Button.builder(Component.literal("+"),
                        b -> updateSalvo(this.salvoCount + 1))
                .bounds(sx + 74, salvoY, 20, 18).build());

        int[] presetsVal = {1, 5, 10, 20, 0};
        String[] presetLabels = {"1", "5", "10", "20", "MAX"};
        int px = sx + 102;
        for (int i = 0; i < presetsVal.length; i++) {
            final int val = presetsVal[i];
            int bw = (val == 0) ? 40 : 30;
            String txt = (this.salvoCount == val ? "[" : "") + presetLabels[i] + (this.salvoCount == val ? "]" : "");
            this.addRenderableWidget(Button.builder(Component.literal(txt), b -> updateSalvo(val))
                    .bounds(px, salvoY, bw, 18).build());
            px += bw + 4;
        }

        // Bottom command row
        int botY = y0 + PANEL_H - 28;
        this.addRenderableWidget(Button.builder(
                        Component.literal("ALL IN RANGE (" + this.entries.size() + ")"),
                        b -> {
                            boolean alreadyAll = this.currentSelectedId == PacketArtilleryRadioAction.ALL_IN_RANGE
                                    && this.currentSelectedUuid == null;
                            this.currentSelectedId = PacketArtilleryRadioAction.ALL_IN_RANGE;
                            this.currentSelectedUuid = null;
                            SemcsNetwork.CHANNEL.sendToServer(new PacketArtilleryRadioAction(
                                    PacketArtilleryRadioAction.MODE_SELECT,
                                    PacketArtilleryRadioAction.ALL_IN_RANGE,
                                    null,
                                    "ALL IN RANGE",
                                    this.salvoCount, this.shellMode, this.arcMode, this.patternMode, -1, null, false));
                            UiSounds.confirm();
                            if (alreadyAll) {
                                this.onClose();
                            } else {
                                this.statusMsg = "Tuned: ALL IN RANGE (click again or CLOSE for crosshair)";
                                this.statusIsError = false;
                            }
                        })
                .bounds(x0 + 10, botY, 158, 20).build());

        this.addRenderableWidget(Button.builder(
                        Component.literal("STOP FIRE"),
                        b -> {
                            SemcsNetwork.CHANNEL.sendToServer(new PacketArtilleryRadioAction(
                                    PacketArtilleryRadioAction.MODE_CANCEL,
                                    this.currentSelectedId, this.currentSelectedUuid, "", this.salvoCount));
                            UiSounds.click();
                            this.onClose();
                        })
                .bounds(x0 + 174, botY, 114, 20).build());

        this.addRenderableWidget(Button.builder(
                        Component.literal("CLOSE"),
                        b -> this.onClose())
                .bounds(x0 + PANEL_W - 118, botY, 108, 20).build());
    }

    @Override
    public boolean mouseClicked(double mouseX, double mouseY, int button) {
        int x0 = (this.width - PANEL_W) / 2;
        int y0 = (this.height - PANEL_H) / 2;

        // Preset chips P1..P3 (L-Click load, R-Click or Shift+L-Click save)
        int preY = y0 + 206;
        if (mouseY >= preY && mouseY < preY + 18 && (button == 0 || button == 1)) {
            int chipW = 128;
            int gap = 6;
            for (int s = 0; s < ArtilleryRadioItem.PRESET_COUNT; s++) {
                int cx = x0 + 10 + s * (chipW + gap);
                if (mouseX >= cx && mouseX < cx + chipW) {
                    boolean save = (button == 1) || Screen.hasShiftDown();
                    handlePresetClick(s, save);
                    return true;
                }
            }
        }

        // Battery rows: single click selects in-place, double-click closes for crosshair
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
                    selectBatteryInPlace(this.entries.get(entryIdx), dbl);
                    return true;
                }
            }
        }
        return super.mouseClicked(mouseX, mouseY, button);
    }

    @Override
    public boolean keyPressed(int keyCode, int scanCode, int modifiers) {
        if ((keyCode == 257 || keyCode == 335)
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
        if (this.entries.size() > MAX_VISIBLE) {
            int maxOff = this.entries.size() - MAX_VISIBLE;
            int next = Math.max(0, Math.min(maxOff, this.scrollOffset + (delta < 0 ? 1 : -1)));
            if (next != this.scrollOffset) {
                this.scrollOffset = next;
                this.init();
            }
            return true;
        }
        return super.mouseScrolled(mouseX, mouseY, delta);
    }

    @Override
    public void render(GuiGraphics g, int mouseX, int mouseY, float partialTick) {
        this.renderBackground(g);
        int x0 = (this.width - PANEL_W) / 2;
        int y0 = (this.height - PANEL_H) / 2;

        // Tactical slate radio frame with glowing emerald header strip
        g.fill(x0 - 2, y0 - 2, x0 + PANEL_W + 2, y0 + PANEL_H + 2, 0xFF283A32);
        g.fill(x0, y0, x0 + PANEL_W, y0 + PANEL_H, 0xF210161D);
        g.fill(x0, y0, x0 + PANEL_W, y0 + 22, 0xFF172620);
        g.fill(x0, y0 + 21, x0 + PANEL_W, y0 + 22, 0xFF3BF59C);

        g.drawCenteredString(this.font, "ARTILLERY SUPPORT RADIO", this.width / 2, y0 + 7, 0xFF3BF59C);

        // Render clickable battery row cards with Loaded Round status badge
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

            int roleCol = switch (e.roleTag()) {
                case "ARTY" -> 0xFFD97706;
                case "TYPE-63" -> 0xFFEA580C;
                case "MORTAR" -> 0xFFCA8A04;
                default -> 0xFF475569;
            };
            String prefix = selected ? "> " : "";
            int bx = rx + 4 + this.font.width(prefix);
            if (selected) {
                g.drawString(this.font, prefix, rx + 4, ry + 7, 0xFF3BF59C, false);
            }
            int chipW = this.font.width(e.roleTag()) + 8;
            g.fill(bx, ry + 4, bx + chipW, ry + 18, roleCol);
            g.drawString(this.font, e.roleTag(), bx + 4, ry + 7, 0xFFFFFFFF, false);

            String resText = e.ammoCount() < 0 ? "INF"
                    : (e.ammoCount() == 0 ? "0 RES" : ("RES " + e.ammoCount()));
            int resW = this.font.width(resText);

            String loadText;
            int loadBg;
            int loadFg;
            if (e.loadedRounds() < 0) {
                loadText = "STANDBY";
                loadBg = 0xFF16374A;
                loadFg = 0xFF38BDF8;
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
            g.fill(loadX, ry + 4, loadX + loadW, ry + 18, loadBg);
            g.drawString(this.font, loadText, loadX + 5, ry + 7, loadFg, false);
            g.drawString(this.font, resText, rx + rw - 6 - resW, ry + 7,
                    e.ammoCount() == 0 ? 0xFFFF7A7A : 0xFFCBD5E1, false);

            String rangeText = String.format("%dm/%dm", Math.round(e.distance()), Math.round(e.maxRange()));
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
            g.drawCenteredString(this.font, "No crewed Artillery, Type 63, or Mortar units found.",
                    this.width / 2, y0 + 74, 0xFFAAAAAA);
            g.drawCenteredString(this.font, "Assign crew to PLZ-05 / Caesar / HIMARS / Type 63 / Mortar first.",
                    this.width / 2, y0 + 90, 0xFF777777);
        }

        // Divider + Tuned badge next to fire options
        g.fill(x0 + 10, y0 + 153, x0 + PANEL_W - 10, y0 + 154, 0xFF24333C);
        boolean isAll = this.currentSelectedId == PacketArtilleryRadioAction.ALL_IN_RANGE
                || (this.currentSelectedId == -1 && this.currentSelectedUuid == null);
        String fireMode = isAll ? "MODE: ALL" : "MODE: 1";
        g.drawString(this.font, fireMode, x0 + 344, y0 + 163, isAll ? 0xFFFBBF24 : 0xFF3BF59C, false);

        // XYZ axis labels
        int xyzY = y0 + 182;
        g.drawString(this.font, "X", x0 + 12, xyzY + 5, 0xFF3BF59C, false);
        g.drawString(this.font, "Y", x0 + 89, xyzY + 5, 0xFF94A3B8, false);
        g.drawString(this.font, "Z", x0 + 147, xyzY + 5, 0xFF3BF59C, false);

        // Preset chips P1..P3
        int preY = y0 + 206;
        int chipW = 128;
        int gap = 6;
        for (int s = 0; s < ArtilleryRadioItem.PRESET_COUNT; s++) {
            int cx = x0 + 10 + s * (chipW + gap);
            boolean hov = mouseX >= cx && mouseX < cx + chipW && mouseY >= preY && mouseY < preY + 18;
            CoordSlot c = this.presets[s];
            boolean has = c != null && c.set();
            int border = hov ? 0xFFFFFFFF : (has ? 0xFF2F7A5A : 0xFF2A3642);
            int bg = has ? 0xFF152620 : 0xFF141B22;
            g.fill(cx, preY, cx + chipW, preY + 18, border);
            g.fill(cx + 1, preY + 1, cx + chipW - 1, preY + 17, bg);
            String text = has
                    ? ("P" + (s + 1) + ": " + c.x() + "," + c.z())
                    : ("P" + (s + 1) + ": [empty]");
            String clipped = this.font.plainSubstrByWidth(text, chipW - 8);
            g.drawString(this.font, clipped, cx + 4, preY + 5, has ? 0xFF86EFAC : 0xFF64748B, false);
        }

        // Status / Hint line
        if (!this.statusMsg.isEmpty()) {
            g.drawString(this.font, this.font.plainSubstrByWidth(this.statusMsg, PANEL_W - 24),
                    x0 + 12, y0 + 228, this.statusIsError ? 0xFFFF6B6B : 0xFF3BF59C, false);
        } else {
            g.drawString(this.font, "P1-P3: L-Click Load | R-Click/Shift Save | Blank Y = auto height",
                    x0 + 12, y0 + 228, 0xFF64748B, false);
        }

        // Salvo row label & current count readout
        int salvoY = y0 + 242;
        g.drawString(this.font, "SALVO:", x0 + 12, salvoY + 5, 0xFFD8E6C8, false);
        String salvoText = this.salvoCount > 0 ? (this.salvoCount + " rds") : "MAX";
        g.drawCenteredString(this.font, salvoText, x0 + 60 + 47, salvoY + 5, 0xFFFFD24D);

        super.render(g, mouseX, mouseY, partialTick);
    }

    @Override
    public boolean isPauseScreen() {
        return false;
    }
}
