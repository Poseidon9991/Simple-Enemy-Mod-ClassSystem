// Client package - FIELD-LINK Tactical Command Tablet UI
package com.poseidon.sem_classsystem.client;

import com.poseidon.sem_classsystem.config.ClassSystemConfig;
import com.poseidon.sem_classsystem.entity.ai.UnitChunkDutyGoal;
import com.poseidon.sem_classsystem.faction.UnitClass;
import com.poseidon.sem_classsystem.faction.WeaponClass;
import com.poseidon.sem_classsystem.map.UnitMarker;
import com.poseidon.sem_classsystem.network.PacketAssignDuty;
import com.poseidon.sem_classsystem.network.PacketClaimChunk;
import com.poseidon.sem_classsystem.network.PacketReturnToPost;
import com.poseidon.sem_classsystem.network.PacketTeleportUnits;
import com.poseidon.sem_classsystem.network.SemcsNetwork;
import com.poseidon.sem_classsystem.registry.SemcsRegistries;
import net.minecraft.Util;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import net.minecraft.util.Mth;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;
import net.nekoyuni.SimpleEnemyMod.entity.ai.orders.OrderType;
import net.nekoyuni.SimpleEnemyMod.network.ModNetworking;
import net.nekoyuni.SimpleEnemyMod.network.packets.PacketIssueOrder;

import javax.annotation.Nullable;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

// Rugged tactical Field-Link C2 terminal shown by FieldTabletItem.
// Houses 4 full-screen apps inside a hardware chassis frame:
//   1. SQUAD  - Search/filter/sort roster + right-hand Unit Telemetry Inspector + Batch Orders
//   2. RADAR  - Live interactive 11x11 chunk radar with claimed territory, unit/hostile picks,
//               raid/airdrop pings, chunk claiming, duty dispatch, and target-attack orders
//   3. DEPLOY - Quick-teleport (To Me / Crosshair / Airdrop) + scrollable Xaero waypoints
//   4. INTEL  - Force readiness metrics, class breakdown, SIGINT perimeter banner, and KIA log
public class TabletScreen extends Screen {

    private enum App {SQUAD, RADAR, DEPLOY, INTEL}

    private enum SortField {NAME, CLASS, HP, AMMO, SUPPLY, STATUS}

    private enum FilterMode {ALL, CRIT, MAGE, DUTY, FOLLOW}

    private static final int ROW_H = 16;
    private static final int RADAR_RADIUS_CHUNKS = 5; // 11x11 chunk grid = 176x176 blocks

    // Hardware chassis + OLED tactical palette
    private static final int COL_BACKDROP = 0xAA050705;
    private static final int COL_BEZEL_OUTER = 0xFF282E20;
    private static final int COL_BEZEL_INNER = 0xFF1A1F15;
    private static final int COL_BEZEL_EDGE = 0xFF454E34;
    private static final int COL_SCREEN_BG = 0xFF0B0F0A;
    private static final int COL_PANEL = 0xFF10160E;
    private static final int COL_PANEL_ALT = 0xFF151D12;
    private static final int COL_PANEL_DARK = 0xFF080B07;
    private static final int COL_BORDER = 0xFF2E3824;
    private static final int COL_ACCENT = 0xFFE0B458;
    private static final int COL_ACCENT_HI = 0xFFF7D688;
    private static final int COL_ACCENT_DIM = 0xFF7D8566;
    private static final int COL_TEXT = 0xFFEAF0DE;
    private static final int COL_SUB = 0xFF9EA889;
    private static final int COL_MUTED = 0xFF535D45;
    private static final int COL_HOVER = 0xFF1F2B1A;
    private static final int COL_SEL = 0xFF28351C;
    private static final int COL_OK = 0xFF4CD97B;
    private static final int COL_WARN = 0xFFF0AD4E;
    private static final int COL_BAD = 0xFFE05248;
    private static final int COL_CYAN = 0xFF47D8E8;

    private App openApp = App.SQUAD;
    private int scroll = 0;
    private float smoothScroll = 0.0F;
    private int wpScroll = 0;
    private SortField sortField = SortField.NAME;
    private boolean sortAsc = true;
    private FilterMode filterMode = FilterMode.ALL;
    private String searchQuery = "";
    private boolean searchFocused = false;

    // Focused entity for right-hand telemetry inspector & designated hostile on radar
    private int focusedUnitId = -1;
    private int radarHostileId = -1;
    private boolean radarChunkSelected = false;
    private int radarChunkX = 0;
    private int radarChunkZ = 0;
    private int radarPanChunkX = 0;
    private int radarPanChunkZ = 0;

    private long lastFrameMs = Util.getMillis();
    private float tabAnim = 1.0F;

    private String feedbackText = "";
    private int feedbackColor = COL_OK;
    private long feedbackUntilMs = 0L;

    // Tablet screen bounds
    private int scrX, scrY, scrW, scrH;
    private int contentX, contentY, contentW, contentH;
    private int listTop = 0, listH = 0, maxScroll = 0;
    private int wpTop = 0, wpH = 0, maxWpScroll = 0;
    private int radarBoxX = 0, radarBoxY = 0, radarBoxSize = 0;
    private int radarCenterCX = 0, radarCenterCZ = 0;

    // Interactive hit-boxes populated during render
    private record ClickBox(int x, int y, int w, int h, int code, Runnable onClick) {
        boolean hit(double mx, double my) {
            return mx >= x && mx < x + w && my >= y && my < y + h;
        }
    }

    private final List<ClickBox> clickBoxes = new ArrayList<>();
    private final List<int[]> radarDots = new ArrayList<>(); // {px, py, radius, entityId, isHostile}
    private int[] searchBoxRect = null;
    private int[] searchClearRect = null;

    private List<com.poseidon.sem_classsystem.client.xaero.SemcsWaypoints.WaypointEntry> waypoints = List.of();
    @Nullable
    private UnitMarker hoveredUnit = null;

    public TabletScreen() {
        super(Component.literal("FIELD-LINK C2"));
    }

    @Override
    public boolean isPauseScreen() {
        return false;
    }

    private static boolean reducedMotion() {
        Minecraft mc = Minecraft.getInstance();
        return mc.options != null && mc.options.screenEffectScale().get() <= 0.01D;
    }

    private void updateAnimations() {
        long now = Util.getMillis();
        float dt = Mth.clamp((now - this.lastFrameMs) / 1000.0F, 0.0F, 0.1F);
        this.lastFrameMs = now;
        if (reducedMotion()) {
            this.tabAnim = 1.0F;
            this.smoothScroll = this.scroll;
            return;
        }
        this.tabAnim = Math.min(1.0F, this.tabAnim + dt * 9.0F);
        float diff = this.scroll - this.smoothScroll;
        this.smoothScroll = Math.abs(diff) < 0.25F
                ? this.scroll
                : this.smoothScroll + diff * Math.min(1.0F, dt * 18.0F);
    }

    private void switchApp(App target) {
        if (this.openApp != target) {
            this.openApp = target;
            this.scroll = 0;
            this.smoothScroll = 0.0F;
            this.wpScroll = 0;
            this.searchFocused = false;
            this.tabAnim = reducedMotion() ? 1.0F : 0.0F;
        }
    }

    private void showFeedback(String msg, int color) {
        this.feedbackText = msg;
        this.feedbackColor = color;
        this.feedbackUntilMs = Util.getMillis() + 3400L;
    }

    // ---- Rendering ---------------------------------------------------------

    @Override
    public void render(GuiGraphics g, int mouseX, int mouseY, float partialTick) {
        updateAnimations();
        this.hoveredUnit = null;
        this.clickBoxes.clear();
        this.radarDots.clear();
        this.searchBoxRect = null;
        this.searchClearRect = null;

        this.renderBackground(g);
        g.fill(0, 0, this.width, this.height, COL_BACKDROP);

        // Centered rugged tablet hardware frame
        int tabletW = Math.min(680, Math.max(360, this.width - 20));
        int tabletH = Math.min(380, Math.max(220, this.height - 16));
        int tabX = (this.width - tabletW) / 2;
        int tabY = (this.height - tabletH) / 2;

        // Outer hardware shadow + anodized olive bezel
        g.fill(tabX + 4, tabY + 4, tabX + tabletW + 4, tabY + tabletH + 4, 0x88000000);
        g.fill(tabX, tabY, tabX + tabletW, tabY + tabletH, COL_BEZEL_OUTER);
        g.fill(tabX + 1, tabY + 1, tabX + tabletW - 1, tabY + tabletH - 1, COL_BEZEL_EDGE);
        g.fill(tabX + 2, tabY + 2, tabX + tabletW - 2, tabY + tabletH - 2, COL_BEZEL_INNER);

        // Corner chassis screws
        for (int sx : new int[]{tabX + 4, tabX + tabletW - 6}) {
            for (int sy : new int[]{tabY + 4, tabY + tabletH - 6}) {
                g.fill(sx, sy, sx + 2, sy + 2, 0xFF6B7356);
            }
        }
        // Top hardware camera/sensor bar + status LEDs
        int camX = tabX + tabletW / 2 - 14;
        g.fill(camX, tabY + 3, camX + 28, tabY + 6, 0xFF0A0D08);
        g.fill(camX + 12, tabY + 4, camX + 16, tabY + 5, COL_CYAN);
        g.fill(tabX + 14, tabY + 4, tabX + 18, tabY + 6, COL_OK);
        g.fill(tabX + 21, tabY + 4, tabX + 25, tabY + 6,
                UnitMarkerStore.raidPing(currentDim(), currentGameTime()) != null ? COL_BAD : COL_ACCENT);

        // Inner recessed OLED screen
        this.scrX = tabX + 8;
        this.scrY = tabY + 9;
        this.scrW = tabletW - 16;
        this.scrH = tabletH - 16;
        g.fill(this.scrX - 1, this.scrY - 1, this.scrX + this.scrW + 1, this.scrY + this.scrH + 1, 0xFF040604);
        g.fill(this.scrX, this.scrY, this.scrX + this.scrW, this.scrY + this.scrH, COL_SCREEN_BG);

        renderTopHeaderBar(g, mouseX, mouseY);

        this.contentX = this.scrX + 6;
        this.contentY = this.scrY + 25;
        this.contentW = this.scrW - 12;
        this.contentH = this.scrH - 31;

        switch (this.openApp) {
            case SQUAD -> renderSquadApp(g, mouseX, mouseY);
            case RADAR -> renderRadarApp(g, mouseX, mouseY);
            case DEPLOY -> renderDeployApp(g, mouseX, mouseY);
            case INTEL -> renderIntelApp(g, mouseX, mouseY);
        }

        if (this.hoveredUnit != null) {
            renderUnitTooltip(g, this.hoveredUnit, mouseX, mouseY);
        }

        super.render(g, mouseX, mouseY, partialTick);
    }

    private void renderTopHeaderBar(GuiGraphics g, int mouseX, int mouseY) {
        int y = this.scrY;
        g.fill(this.scrX, y, this.scrX + this.scrW, y + 21, 0xFF0F140B);
        g.fill(this.scrX, y + 21, this.scrX + this.scrW, y + 22, COL_BORDER);

        String brand = "FIELD-LINK";
        g.drawString(this.font, brand, this.scrX + 7, y + 7, COL_ACCENT_HI, false);

        int tabX = this.scrX + 10 + this.font.width(brand) + 6;
        String[] labels = {"1 SQUAD", "2 RADAR", "3 DEPLOY", "4 INTEL"};
        App[] apps = App.values();
        for (int i = 0; i < apps.length; i++) {
            final App app = apps[i];
            int tw = this.font.width(labels[i]) + 12;
            boolean active = this.openApp == app;
            boolean hover = mouseX >= tabX && mouseX < tabX + tw && mouseY >= y + 2 && mouseY < y + 20;
            int bg = active ? 0xFF243018 : (hover ? 0xFF182110 : 0xFF0B0F08);
            g.fill(tabX, y + 2, tabX + tw, y + 20, bg);
            g.fill(tabX, y + 18, tabX + tw, y + 20, active ? COL_ACCENT_HI : COL_BORDER);
            g.drawCenteredString(this.font, labels[i], tabX + tw / 2, y + 7,
                    active ? COL_ACCENT_HI : (hover ? COL_TEXT : COL_SUB));
            addClick(tabX, y + 2, tw, 18, () -> switchApp(app));
            tabX += tw + 3;
        }

        // Right-aligned toast + world clock + close button
        int closeX = this.scrX + this.scrW - 18;
        boolean closeHov = mouseX >= closeX && mouseX < closeX + 14 && mouseY >= y + 4 && mouseY < y + 18;
        g.fill(closeX, y + 4, closeX + 14, y + 18, closeHov ? 0xFFB8382E : 0xFF6B241E);
        g.drawCenteredString(this.font, "X", closeX + 7, y + 7, 0xFFFFFFFF);
        addClick(closeX, y + 4, 14, 14, () -> Minecraft.getInstance().setScreen(null));

        Minecraft mc = Minecraft.getInstance();
        String clock = "";
        if (mc.level != null) {
            long t = (mc.level.getDayTime() + 6000L) % 24000L;
            clock = String.format("%02d:%02d", t / 1000, (t % 1000) * 60 / 1000);
        }
        int clockW = this.font.width(clock);
        int clockX = closeX - 8 - clockW;
        g.drawString(this.font, clock, clockX, y + 7, COL_SUB, false);

        if (Util.getMillis() < this.feedbackUntilMs && !this.feedbackText.isEmpty()) {
            int maxFw = Math.max(40, clockX - tabX - 10);
            String clipped = this.font.plainSubstrByWidth(this.feedbackText, maxFw);
            int fw = this.font.width(clipped) + 8;
            int fx = clockX - 6 - fw;
            if (fx >= tabX + 2) {
                g.fill(fx, y + 3, fx + fw, y + 18, 0xFF131A0F);
                g.fill(fx, y + 17, fx + fw, y + 18, this.feedbackColor);
                g.drawString(this.font, clipped, fx + 4, y + 7, this.feedbackColor, false);
            }
        }
    }

    // ---- TAB 1: SQUAD COMMAND DESK (Master-Detail) ------------------------

    private void renderSquadApp(GuiGraphics g, int mouseX, int mouseY) {
        int splitW = this.contentW >= 460 ? Math.round(this.contentW * 0.63F) : this.contentW;
        int detailW = this.contentW - splitW - 6;
        boolean showDetail = detailW >= 145;

        int lx = this.contentX;
        int ly = this.contentY;
        int lw = showDetail ? splitW : this.contentW;
        int bottomBarH = 20;

        // 1. Search + Filter Toolbar
        int searchW = Math.min(145, Math.max(76, lw / 3));
        boolean sHov = mouseX >= lx && mouseX < lx + searchW && mouseY >= ly && mouseY < ly + 14;
        g.fill(lx, ly, lx + searchW, ly + 14, COL_PANEL_DARK);
        g.fill(lx, ly + 13, lx + searchW, ly + 14,
                this.searchFocused ? COL_ACCENT_HI : (sHov ? COL_ACCENT : COL_BORDER));
        String sDisp = this.searchQuery.isEmpty()
                ? (this.searchFocused ? "|" : "Filter callsign...")
                : this.font.plainSubstrByWidth(this.searchQuery, searchW - 18) + (this.searchFocused ? "|" : "");
        g.drawString(this.font, sDisp, lx + 4, ly + 3,
                this.searchQuery.isEmpty() && !this.searchFocused ? COL_MUTED : COL_TEXT, false);
        this.searchBoxRect = new int[]{lx, ly, searchW, 14};

        if (!this.searchQuery.isEmpty()) {
            int clx = lx + searchW - 12;
            g.drawString(this.font, "x", clx + 2, ly + 3, COL_SUB, false);
            this.searchClearRect = new int[]{clx, ly + 1, 11, 12};
        }

        int fx = lx + searchW + 6;
        String[] fLabels = {"ALL", "CRIT", "MAGES", "DUTY", "FOLLOW"};
        FilterMode[] fModes = FilterMode.values();
        for (int i = 0; i < fModes.length; i++) {
            final FilterMode fm = fModes[i];
            int pw = this.font.width(fLabels[i]) + 8;
            if (fx + pw > lx + lw) {
                break;
            }
            boolean fAct = this.filterMode == fm;
            boolean fHov = mouseX >= fx && mouseX < fx + pw && mouseY >= ly && mouseY < ly + 14;
            int fBg = fAct
                    ? (fm == FilterMode.CRIT ? 0xFF6E241E : (fm == FilterMode.MAGE ? 0xFF1B4554 : 0xFF2D3C1C))
                    : (fHov ? 0xFF1F2916 : COL_PANEL);
            g.fill(fx, ly, fx + pw, ly + 14, fBg);
            g.fill(fx, ly + 13, fx + pw, ly + 14, fAct ? COL_ACCENT_HI : COL_BORDER);
            g.drawCenteredString(this.font, fLabels[i], fx + pw / 2, ly + 3,
                    fAct ? 0xFFFFFFFF : (fHov ? COL_TEXT : COL_SUB));
            addClick(fx, ly, pw, 14, () -> {
                this.filterMode = (this.filterMode == fm && fm != FilterMode.ALL) ? FilterMode.ALL : fm;
                this.scroll = 0;
            });
            fx += pw + 3;
        }
        ly += 17;

        // 2. Column Headers
        boolean compact = lw < 330;
        int colCheck = lx + 2;
        int colName = lx + 14;
        int wClass = compact ? 44 : 62;
        int wHp = compact ? 52 : 76;
        int wAmmo = 32;
        int wSupply = 38;
        int wStatus = compact ? 0 : 54;
        int gaps = compact ? 16 : 20;
        int wName = Math.max(48, lw - 14 - wClass - wHp - wAmmo - wSupply - wStatus - gaps - 6);
        int colClass = colName + wName + 4;
        int colHp = colClass + wClass + 4;
        int colAmmo = colHp + wHp + 4;
        int colSupply = colAmmo + wAmmo + 4;
        int colStatus = colSupply + wSupply + 4;

        g.fill(lx, ly, lx + lw, ly + 12, COL_PANEL_ALT);
        g.fill(lx, ly + 11, lx + lw, ly + 12, COL_BORDER);
        drawSortHeader(g, mouseX, mouseY, colName, ly + 2, wName, "CALLSIGN", SortField.NAME);
        drawSortHeader(g, mouseX, mouseY, colClass, ly + 2, wClass, "CLASS", SortField.CLASS);
        drawSortHeader(g, mouseX, mouseY, colHp, ly + 2, wHp, "HP", SortField.HP);
        drawSortHeader(g, mouseX, mouseY, colAmmo, ly + 2, wAmmo, "AMMO", SortField.AMMO);
        drawSortHeader(g, mouseX, mouseY, colSupply, ly + 2, wSupply, "KIT", SortField.SUPPLY);
        if (!compact) {
            drawSortHeader(g, mouseX, mouseY, colStatus, ly + 2, wStatus, "STATUS", SortField.STATUS);
        }
        ly += 13;

        // 3. Scrollable Roster Rows
        List<UnitMarker> units = ownedUnits();
        this.listTop = ly;
        this.listH = this.contentY + this.contentH - bottomBarH - ly - 3;
        int contentPx = units.size() * ROW_H;
        this.maxScroll = Math.max(0, contentPx - this.listH);
        this.scroll = Mth.clamp(this.scroll, 0, this.maxScroll);
        int rScroll = Math.round(Mth.clamp(this.smoothScroll, 0.0F, this.maxScroll));

        g.fill(lx, this.listTop, lx + lw, this.listTop + this.listH, COL_PANEL_DARK);
        g.enableScissor(lx, this.listTop, lx + lw - 4, this.listTop + this.listH);
        int ry = this.listTop - rScroll;
        for (int idx = 0; idx < units.size(); idx++) {
            UnitMarker m = units.get(idx);
            if (ry + ROW_H > this.listTop && ry < this.listTop + this.listH) {
                boolean sel = UnitMarkerStore.isSelected(m);
                boolean focused = m.entityId() == this.focusedUnitId;
                boolean hover = mouseX >= lx && mouseX < lx + lw - 6
                        && mouseY >= Math.max(ry, this.listTop)
                        && mouseY < Math.min(ry + ROW_H, this.listTop + this.listH);
                if (hover && !showDetail) {
                    this.hoveredUnit = m;
                }
                int rowBg = sel ? COL_SEL : (hover ? COL_HOVER : (idx % 2 == 1 ? COL_PANEL_ALT : COL_PANEL));
                g.fill(lx, ry, lx + lw - 4, ry + ROW_H - 1, rowBg);
                if (sel || focused) {
                    g.fill(lx, ry, lx + 2, ry + ROW_H - 1, focused ? COL_CYAN : COL_ACCENT_HI);
                }

                // Checkbox
                g.fill(colCheck, ry + 4, colCheck + 8, ry + 12, sel ? COL_ACCENT : COL_BORDER);
                g.fill(colCheck + 1, ry + 5, colCheck + 7, ry + 11, sel ? 0xFF3E3216 : COL_PANEL_DARK);
                if (sel) {
                    g.fill(colCheck + 2, ry + 6, colCheck + 6, ry + 10, COL_ACCENT_HI);
                }

                // Mage airborne badge or Callsign
                ClientTanyaState.Entry ts = ClientTanyaState.get(m.entityId());
                String prefix = (ts != null && ts.flying) ? "[AIR] " : "";
                String name = prefix
                        + (m.rankTitle().isEmpty() ? "" : m.rankTitle() + " ")
                        + (m.name().isEmpty() ? "Unit #" + m.entityId() : m.name());
                g.drawString(this.font, this.font.plainSubstrByWidth(name, wName - 2),
                        colName, ry + 4, sel ? COL_ACCENT_HI : COL_TEXT, false);

                renderClassBadge(g, m, colClass, ry + 3, wClass - 2);
                renderHp(g, m, colHp, ry + 4, wHp - 2);

                if (m.ammoInfinite()) {
                    g.drawString(this.font, "INF", colAmmo, ry + 4, COL_ACCENT, false);
                } else {
                    int ac = m.ammoRounds() > 30 ? COL_TEXT : (m.ammoRounds() > 0 ? COL_WARN : COL_BAD);
                    g.drawString(this.font, String.valueOf(m.ammoRounds()), colAmmo, ry + 4, ac, false);
                }

                renderSupplyPills(g, m, colSupply, ry + 3);
                if (!compact) {
                    renderStatusBadge(g, m, colStatus, ry + 4, wStatus - 2);
                }
            }
            ry += ROW_H;
        }
        g.disableScissor();

        if (units.isEmpty()) {
            g.drawCenteredString(this.font, "No units match filter", lx + lw / 2, this.listTop + this.listH / 2 - 4, COL_MUTED);
        }
        renderScrollbar(g, lx + lw - 4, this.listTop, this.listH, contentPx, rScroll);

        // 4. Right-hand Unit Telemetry & Action Inspector
        if (showDetail) {
            renderSquadInspector(g, mouseX, mouseY, lx + lw + 6, this.contentY, detailW, this.contentH - bottomBarH - 3, units);
        }

        // 5. Bottom Sticky Order Bar
        renderOrderBar(g, mouseX, mouseY, units);
    }

    private void renderSquadInspector(GuiGraphics g, int mouseX, int mouseY,
                                      int x, int y, int w, int h, List<UnitMarker> visible) {
        drawPanelFrame(g, x, y, w, h, "UNIT TELEMETRY");
        int px = x + 6;
        int pw = w - 12;
        int py = y + 17;

        UnitMarker target = resolveInspectorUnit(visible);
        if (target == null) {
            g.drawCenteredString(this.font, "No unit selected", x + w / 2, y + h / 2 - 4, COL_MUTED);
            return;
        }

        int classAccent = classColor(target);
        g.fill(px, py, px + 3, py + 22, classAccent);
        String full = (target.rankTitle().isEmpty() ? "" : target.rankTitle() + " ")
                + (target.name().isEmpty() ? "Unit #" + target.entityId() : target.name());
        g.drawString(this.font, this.font.plainSubstrByWidth(full, pw - 8), px + 6, py + 1, COL_ACCENT_HI, false);
        String sub = classLabel(target)
                + (target.squad().isEmpty() ? "" : "  [" + target.squad() + "]")
                + "  •  " + statusLabel(target);
        g.drawString(this.font, this.font.plainSubstrByWidth(sub, pw - 8), px + 6, py + 12, COL_SUB, false);
        py += 26;

        // Distance & bearing
        Minecraft mc = Minecraft.getInstance();
        String posLine = String.format(Locale.ROOT, "Pos: %d, %d, %d", (int) target.x(), (int) target.y(), (int) target.z());
        if (mc.player != null) {
            int dist = (int) Math.round(Math.sqrt(mc.player.distanceToSqr(target.x(), target.y(), target.z())));
            posLine += " (" + dist + "m " + cardinalDir(target.x() - mc.player.getX(), target.z() - mc.player.getZ()) + ")";
        }
        g.drawString(this.font, this.font.plainSubstrByWidth(posLine, pw), px, py, COL_TEXT, false);
        py += 11;

        // Health gauge
        drawLabeledBar(g, px, py, pw, "HP",
                (int) Math.ceil(target.health()) + "/" + (int) Math.ceil(target.maxHealth()),
                target.healthFrac(),
                target.healthFrac() > 0.5F ? COL_OK : (target.healthFrac() > 0.25F ? COL_WARN : COL_BAD));
        py += 16;

        // Ammo & Kit
        String ammoTxt = target.ammoInfinite() ? "INF" : target.ammoRounds() + " rds";
        String kitTxt = (target.hasMedical() ? "MED" : "NO-MED") + "  " + (target.hasFood() ? "FOOD" : "NO-FOOD");
        g.drawString(this.font, "Ammo: " + ammoTxt, px, py, COL_TEXT, false);
        g.drawString(this.font, kitTxt, px + pw - this.font.width(kitTxt), py, COL_SUB, false);
        py += 12;

        // Needs bars if enabled
        if (target.hunger() >= 0) {
            drawLabeledBar(g, px, py, pw, "FOOD", target.hunger() + "/20", target.hunger() / 20.0F, COL_ACCENT);
            py += 14;
            drawLabeledBar(g, px, py, pw, "ENGY", target.energy() + "/20", target.energy() / 20.0F, COL_CYAN);
            py += 14;
            drawLabeledBar(g, px, py, pw, "MORL", target.morale() + "%", target.morale() / 100.0F, COL_OK);
            py += 15;
        }

        // Type-95 Aerial Mage telemetry if present
        ClientTanyaState.Entry ts = ClientTanyaState.get(target.entityId());
        if (ts != null) {
            float manaFrac = (float) ts.manaTicks / Math.max(1, ts.maxManaTicks);
            String stateTag = ts.flying ? "FLYING" : (ts.barrierActive ? "BARRIER ON" : "MAGE READY");
            drawLabeledBar(g, px, py, pw, "MANA", stateTag + " " + Math.round(manaFrac * 100) + "%",
                    manaFrac, COL_CYAN);
            py += 16;
        }

        // Quick unit/squad action buttons anchored near bottom of inspector
        int actY = y + h - 42;
        if (py <= actY) {
            int btnW = (pw - 4) / 2;
            Set<Integer> selIds = UnitMarkerStore.selectedUnitIds();
            List<Integer> targetIds = selIds.isEmpty() ? List.of(target.entityId()) : new ArrayList<>(selIds);
            String scope = targetIds.size() > 1 ? " (" + targetIds.size() + ")" : "";

            drawActionBtn(g, mouseX, mouseY, px, actY, btnW, 16, "RETURN POST" + scope, 0xFF28341A, COL_ACCENT, () -> {
                SemcsNetwork.CHANNEL.sendToServer(new PacketReturnToPost(targetIds));
                UiSounds.confirm();
                showFeedback("Returned " + targetIds.size() + " unit(s) to post", COL_OK);
            });
            drawActionBtn(g, mouseX, mouseY, px + btnW + 4, actY, btnW, 16, "TP TO ME" + scope, 0xFF1D2E38, COL_CYAN, () -> {
                SemcsNetwork.CHANNEL.sendToServer(new PacketTeleportUnits(targetIds, PacketTeleportUnits.MODE_PLAYER, null));
                UiSounds.confirm();
                showFeedback("Teleported " + targetIds.size() + " unit(s) -> you", COL_OK);
            });

            int chunkX = Mth.floor(target.x()) >> 4;
            int chunkZ = Mth.floor(target.z()) >> 4;
            String dim = currentDim();
            drawActionBtn(g, mouseX, mouseY, px, actY + 20, btnW, 16, "GUARD HERE", 0xFF232C19, COL_OK, () -> {
                SemcsNetwork.CHANNEL.sendToServer(new PacketAssignDuty(targetIds, dim, chunkX, chunkZ, PacketAssignDuty.MODE_GUARD));
                UiSounds.confirm();
                showFeedback("Assigned Guard [" + chunkX + "," + chunkZ + "]", COL_OK);
            });
            boolean canFlyPatrol = isMageClass(target);
            drawActionBtn(g, mouseX, mouseY, px + btnW + 4, actY + 20, btnW, 16,
                    canFlyPatrol ? "FLY PATROL" : "PATROL HERE",
                    canFlyPatrol ? 0xFF183642 : 0xFF232C19,
                    canFlyPatrol ? COL_CYAN : COL_ACCENT, () -> {
                        int mode = canFlyPatrol ? PacketAssignDuty.MODE_FLY_PATROL : PacketAssignDuty.MODE_PATROL;
                        SemcsNetwork.CHANNEL.sendToServer(new PacketAssignDuty(targetIds, dim, chunkX, chunkZ, mode));
                        UiSounds.confirm();
                        showFeedback((canFlyPatrol ? "Fly Patrol" : "Patrol") + " [" + chunkX + "," + chunkZ + "]", COL_OK);
                    });
        }
    }

    @Nullable
    private UnitMarker resolveInspectorUnit(List<UnitMarker> visible) {
        if (this.focusedUnitId >= 0) {
            UnitMarker f = UnitMarkerStore.marker(this.focusedUnitId);
            if (f != null && f.allegiance() == UnitMarker.Allegiance.OWN) {
                return f;
            }
        }
        Set<Integer> sel = UnitMarkerStore.selectedUnitIds();
        if (!sel.isEmpty()) {
            return UnitMarkerStore.marker(sel.iterator().next());
        }
        return visible.isEmpty() ? null : visible.get(0);
    }

    // ---- TAB 2: LIVE TACTICAL RADAR & CLAIMS -------------------------------

    private void renderRadarApp(GuiGraphics g, int mouseX, int mouseY) {
        Minecraft mc = Minecraft.getInstance();
        int pCX = mc.player != null ? (mc.player.blockPosition().getX() >> 4) : 0;
        int pCZ = mc.player != null ? (mc.player.blockPosition().getZ() >> 4) : 0;
        this.radarCenterCX = pCX + this.radarPanChunkX;
        this.radarCenterCZ = pCZ + this.radarPanChunkZ;

        int gridChunks = RADAR_RADIUS_CHUNKS * 2 + 1; // 11
        int maxRadar = Math.min(this.contentH - 18, Math.round(this.contentW * 0.56F));
        int cellPx = Math.max(12, maxRadar / gridChunks);
        this.radarBoxSize = cellPx * gridChunks;
        this.radarBoxX = this.contentX + 4;
        this.radarBoxY = this.contentY + 14;

        // Top radar controls strip
        String panLabel = "SECTOR [" + this.radarCenterCX + ", " + this.radarCenterCZ + "]";
        g.drawString(this.font, panLabel, this.radarBoxX, this.contentY + 3, COL_ACCENT_HI, false);
        int panBtnX = this.radarBoxX + this.radarBoxSize - 68;
        drawActionBtn(g, mouseX, mouseY, panBtnX, this.contentY, 15, 12, "<", COL_PANEL_ALT, COL_TEXT, () -> this.radarPanChunkX -= 2);
        drawActionBtn(g, mouseX, mouseY, panBtnX + 17, this.contentY, 15, 12, ">", COL_PANEL_ALT, COL_TEXT, () -> this.radarPanChunkX += 2);
        drawActionBtn(g, mouseX, mouseY, panBtnX + 34, this.contentY, 15, 12, "^", COL_PANEL_ALT, COL_TEXT, () -> this.radarPanChunkZ -= 2);
        drawActionBtn(g, mouseX, mouseY, panBtnX + 51, this.contentY, 15, 12, "v", COL_PANEL_ALT, COL_TEXT, () -> this.radarPanChunkZ += 2);
        if (this.radarPanChunkX != 0 || this.radarPanChunkZ != 0) {
            drawActionBtn(g, mouseX, mouseY, panBtnX - 38, this.contentY, 35, 12, "HOME", 0xFF1D2E38, COL_CYAN, () -> {
                this.radarPanChunkX = 0;
                this.radarPanChunkZ = 0;
            });
        }

        // Radar Canvas Frame
        g.fill(this.radarBoxX - 1, this.radarBoxY - 1,
                this.radarBoxX + this.radarBoxSize + 1, this.radarBoxY + this.radarBoxSize + 1, COL_BORDER);
        g.fill(this.radarBoxX, this.radarBoxY,
                this.radarBoxX + this.radarBoxSize, this.radarBoxY + this.radarBoxSize, 0xFF070B08);

        UUID me = mc.player != null ? mc.player.getUUID() : null;
        String dim = currentDim();
        boolean sameClaimDim = dim.equals(UnitMarkerStore.claimsDimension());

        // 1. Draw Claimed Chunk overlays + grid lines
        for (int dz = -RADAR_RADIUS_CHUNKS; dz <= RADAR_RADIUS_CHUNKS; dz++) {
            for (int dx = -RADAR_RADIUS_CHUNKS; dx <= RADAR_RADIUS_CHUNKS; dx++) {
                int cx = this.radarCenterCX + dx;
                int cz = this.radarCenterCZ + dz;
                int sx = this.radarBoxX + (dx + RADAR_RADIUS_CHUNKS) * cellPx;
                int sy = this.radarBoxY + (dz + RADAR_RADIUS_CHUNKS) * cellPx;

                UUID owner = sameClaimDim ? UnitMarkerStore.claimOwner(cx, cz) : null;
                if (owner != null) {
                    boolean mine = owner.equals(me);
                    int fillCol = mine ? 0x442EE898 : 0x44FFAA33;
                    int edgeCol = mine ? 0xCC2EE898 : 0xCCFFAA33;
                    g.fill(sx, sy, sx + cellPx, sy + cellPx, fillCol);
                    if (!sameClaimDim || !owner.equals(UnitMarkerStore.claimOwner(cx, cz - 1))) {
                        g.fill(sx, sy, sx + cellPx, sy + 1, edgeCol);
                    }
                    if (!sameClaimDim || !owner.equals(UnitMarkerStore.claimOwner(cx, cz + 1))) {
                        g.fill(sx, sy + cellPx - 1, sx + cellPx, sy + cellPx, edgeCol);
                    }
                    if (!sameClaimDim || !owner.equals(UnitMarkerStore.claimOwner(cx - 1, cz))) {
                        g.fill(sx, sy, sx + 1, sy + cellPx, edgeCol);
                    }
                    if (!sameClaimDim || !owner.equals(UnitMarkerStore.claimOwner(cx + 1, cz))) {
                        g.fill(sx + cellPx - 1, sy, sx + cellPx, sy + cellPx, edgeCol);
                    }
                }
                g.fill(sx, sy, sx + cellPx, sy + 1, 0x16FFFFFF);
                g.fill(sx, sy, sx + 1, sy + cellPx, 0x16FFFFFF);

                if (this.radarChunkSelected && cx == this.radarChunkX && cz == this.radarChunkZ) {
                    g.fill(sx, sy, sx + cellPx, sy + 1, COL_ACCENT_HI);
                    g.fill(sx, sy + cellPx - 1, sx + cellPx, sy + cellPx, COL_ACCENT_HI);
                    g.fill(sx, sy, sx + 1, sy + cellPx, COL_ACCENT_HI);
                    g.fill(sx + cellPx - 1, sy, sx + cellPx, sy + cellPx, COL_ACCENT_HI);
                }
            }
        }

        double originBlockX = (this.radarCenterCX - RADAR_RADIUS_CHUNKS) * 16.0D;
        double originBlockZ = (this.radarCenterCZ - RADAR_RADIUS_CHUNKS) * 16.0D;
        double pxPerBlock = cellPx / 16.0D;

        // 2. Raid & Airdrop Pings
        long now = currentGameTime();
        double[] raid = UnitMarkerStore.raidPing(dim, now);
        if (raid != null) {
            int rx = this.radarBoxX + (int) Math.round((raid[0] - originBlockX) * pxPerBlock);
            int ry = this.radarBoxY + (int) Math.round((raid[1] - originBlockZ) * pxPerBlock);
            if (inRadar(rx, ry)) {
                g.fill(rx - 5, ry - 5, rx + 6, ry + 6, 0x66FF4433);
                g.fill(rx - 2, ry - 2, rx + 3, ry + 3, COL_BAD);
            }
        }
        double[] drop = UnitMarkerStore.airdropPing(dim, now);
        if (drop != null) {
            int dxp = this.radarBoxX + (int) Math.round((drop[0] - originBlockX) * pxPerBlock);
            int dyp = this.radarBoxY + (int) Math.round((drop[1] - originBlockZ) * pxPerBlock);
            if (inRadar(dxp, dyp)) {
                g.fill(dxp - 4, dyp - 4, dxp + 5, dyp + 5, 0x6647D8E8);
                g.fill(dxp - 2, dyp - 2, dxp + 3, dyp + 3, COL_CYAN);
            }
        }

        // 3. Plot Player dot + Unit Markers
        if (mc.player != null) {
            int plX = this.radarBoxX + (int) Math.round((mc.player.getX() - originBlockX) * pxPerBlock);
            int plY = this.radarBoxY + (int) Math.round((mc.player.getZ() - originBlockZ) * pxPerBlock);
            if (inRadar(plX, plY)) {
                g.fill(plX - 3, plY - 3, plX + 4, plY + 4, 0xFFFFFFFF);
                g.fill(plX - 2, plY - 2, plX + 3, plY + 3, 0xFF288CFF);
            }
        }

        for (UnitMarker m : UnitMarkerStore.markers()) {
            if (!dim.equals(m.dimension())) {
                continue;
            }
            int ux = this.radarBoxX + (int) Math.round((m.x() - originBlockX) * pxPerBlock);
            int uy = this.radarBoxY + (int) Math.round((m.z() - originBlockZ) * pxPerBlock);
            if (!inRadar(ux, uy)) {
                continue;
            }
            boolean isHostile = m.allegiance() == UnitMarker.Allegiance.HOSTILE;
            boolean sel = isHostile ? (m.entityId() == this.radarHostileId) : UnitMarkerStore.isSelected(m);
            int dotCol = isHostile ? COL_BAD : (m.allegiance() == UnitMarker.Allegiance.OWN ? classColor(m) : COL_WARN);
            if (sel) {
                g.fill(ux - 4, uy - 4, ux + 5, uy + 5, isHostile ? 0xFFFF7A6E : COL_ACCENT_HI);
            }
            g.fill(ux - 2, uy - 2, ux + 3, uy + 3, 0xFF000000);
            g.fill(ux - 1, uy - 1, ux + 2, uy + 2, dotCol);
            this.radarDots.add(new int[]{ux, uy, 5, m.entityId(), isHostile ? 1 : 0});
            if (Math.abs(mouseX - ux) <= 4 && Math.abs(mouseY - uy) <= 4) {
                this.hoveredUnit = m;
            }
        }

        // Right-hand Radar Inspector Panel
        int ix = this.radarBoxX + this.radarBoxSize + 8;
        int iw = this.contentX + this.contentW - ix;
        if (iw >= 120) {
            renderRadarInspector(g, mouseX, mouseY, ix, this.contentY, iw, this.contentH);
        }
    }

    private void renderRadarInspector(GuiGraphics g, int mouseX, int mouseY, int x, int y, int w, int h) {
        drawPanelFrame(g, x, y, w, h, "TERRITORY & OPS");
        Minecraft mc = Minecraft.getInstance();
        int px = x + 6;
        int pw = w - 12;
        int py = y + 17;

        int claims = mc.player != null ? UnitMarkerStore.claimCount(mc.player.getUUID()) : 0;
        int cap = Math.max(1, ClassSystemConfig.maxClaimedChunks());
        drawLabeledBar(g, px, py, pw, "CLAIMS", claims + "/" + cap, (float) claims / cap, COL_OK);
        py += 16;

        int selChunkX = this.radarChunkSelected ? this.radarChunkX : (mc.player != null ? mc.player.blockPosition().getX() >> 4 : 0);
        int selChunkZ = this.radarChunkSelected ? this.radarChunkZ : (mc.player != null ? mc.player.blockPosition().getZ() >> 4 : 0);
        String dim = currentDim();
        UUID owner = dim.equals(UnitMarkerStore.claimsDimension()) ? UnitMarkerStore.claimOwner(selChunkX, selChunkZ) : null;
        boolean mine = owner != null && mc.player != null && owner.equals(mc.player.getUUID());
        String ownerTag = owner == null ? "UNCLAIMED" : (mine ? "CLAIMED (YOURS)" : "CLAIMED (OTHER)");

        g.drawString(this.font, "Chunk [" + selChunkX + ", " + selChunkZ + "]", px, py, COL_ACCENT_HI, false);
        py += 10;
        g.drawString(this.font, ownerTag, px, py, mine ? COL_OK : (owner != null ? COL_WARN : COL_SUB), false);
        py += 13;

        int btnW = (pw - 4) / 2;
        if (!mine && owner == null) {
            drawActionBtn(g, mouseX, mouseY, px, py, pw, 15, "CLAIM CHUNK", 0xFF1F4028, COL_OK, () -> {
                SemcsNetwork.CHANNEL.sendToServer(new PacketClaimChunk(dim, selChunkX, selChunkZ, true));
                UiSounds.confirm();
                showFeedback("Claiming [" + selChunkX + "," + selChunkZ + "]", COL_OK);
            });
        } else if (mine) {
            drawActionBtn(g, mouseX, mouseY, px, py, pw, 15, "UNCLAIM CHUNK", 0xFF47211E, COL_BAD, () -> {
                SemcsNetwork.CHANNEL.sendToServer(new PacketClaimChunk(dim, selChunkX, selChunkZ, false));
                UiSounds.click();
                showFeedback("Released [" + selChunkX + "," + selChunkZ + "]", COL_WARN);
            });
        }
        py += 19;

        Set<Integer> selIds = UnitMarkerStore.selectedUnitIds();
        String selLabel = selIds.size() + " unit(s) selected";
        g.drawString(this.font, selLabel, px, py, selIds.isEmpty() ? COL_MUTED : COL_ACCENT_HI, false);
        py += 11;

        List<Integer> idsList = new ArrayList<>(selIds);
        drawActionBtn(g, mouseX, mouseY, px, py, btnW, 14, "GUARD CHUNK", 0xFF232C19, COL_TEXT, () -> {
            if (idsList.isEmpty()) { showFeedback("Select unit(s) first", COL_BAD); return; }
            SemcsNetwork.CHANNEL.sendToServer(new PacketAssignDuty(idsList, dim, selChunkX, selChunkZ, PacketAssignDuty.MODE_GUARD));
            UiSounds.confirm();
            showFeedback("Guard -> [" + selChunkX + "," + selChunkZ + "]", COL_OK);
        });
        drawActionBtn(g, mouseX, mouseY, px + btnW + 4, py, btnW, 14, "PATROL CHUNK", 0xFF232C19, COL_TEXT, () -> {
            if (idsList.isEmpty()) { showFeedback("Select unit(s) first", COL_BAD); return; }
            SemcsNetwork.CHANNEL.sendToServer(new PacketAssignDuty(idsList, dim, selChunkX, selChunkZ, PacketAssignDuty.MODE_PATROL));
            UiSounds.confirm();
            showFeedback("Patrol -> [" + selChunkX + "," + selChunkZ + "]", COL_OK);
        });
        py += 17;

        drawActionBtn(g, mouseX, mouseY, px, py, btnW, 14, "FLY PATROL", 0xFF183642, COL_CYAN, () -> {
            if (idsList.isEmpty()) { showFeedback("Select mage unit(s) first", COL_BAD); return; }
            SemcsNetwork.CHANNEL.sendToServer(new PacketAssignDuty(idsList, dim, selChunkX, selChunkZ, PacketAssignDuty.MODE_FLY_PATROL));
            UiSounds.confirm();
            showFeedback("Fly Patrol -> [" + selChunkX + "," + selChunkZ + "]", COL_CYAN);
        });
        drawActionBtn(g, mouseX, mouseY, px + btnW + 4, py, btnW, 14, "TP SQUAD", 0xFF242B36, COL_ACCENT_HI, () -> {
            if (idsList.isEmpty()) { showFeedback("Select unit(s) first", COL_BAD); return; }
            int surfaceY = mc.player != null ? (int) Math.round(mc.player.getY()) : 70;
            BlockPos dest = new BlockPos((selChunkX << 4) + 8, surfaceY, (selChunkZ << 4) + 8);
            SemcsNetwork.CHANNEL.sendToServer(new PacketTeleportUnits(idsList, PacketTeleportUnits.MODE_POS, dest));
            UiSounds.confirm();
            showFeedback("TP -> [" + selChunkX + "," + selChunkZ + "]", COL_OK);
        });
        py += 20;

        // Hostile Target Strike section
        UnitMarker hostile = this.radarHostileId >= 0 ? UnitMarkerStore.marker(this.radarHostileId) : null;
        if (hostile != null && hostile.allegiance() == UnitMarker.Allegiance.HOSTILE) {
            String hName = hostile.name().isEmpty() ? "Hostile #" + hostile.entityId() : hostile.name();
            g.drawString(this.font, "TARGET: " + this.font.plainSubstrByWidth(hName, pw - 42), px, py, COL_BAD, false);
            py += 10;
            drawActionBtn(g, mouseX, mouseY, px, py, pw, 15, "ATTACK TARGET (" + idsList.size() + ")", 0xFF6B201C, 0xFFFFFFFF, () -> {
                if (idsList.isEmpty()) { showFeedback("Select own unit(s) first", COL_BAD); return; }
                for (int uid : idsList) {
                    ModNetworking.CHANNEL.sendToServer(new PacketIssueOrder(uid, OrderType.ATTACK_THAT_TARGET, Vec3.ZERO, 0, hostile.entityId()));
                }
                UiSounds.confirm();
                showFeedback(idsList.size() + " unit(s) engaging " + hName, COL_BAD);
            });
            py += 18;
        } else {
            g.drawString(this.font, "Tip: click radar dots or chunks", px, py, COL_MUTED, false);
        }

        // Compact legend at bottom
        int legY = y + h - 22;
        g.fill(px, legY, px + 4, legY + 4, 0xFF288CFF);
        g.drawString(this.font, "You", px + 6, legY - 2, COL_SUB, false);
        g.fill(px + 34, legY, px + 38, legY + 4, COL_OK);
        g.drawString(this.font, "Unit", px + 40, legY - 2, COL_SUB, false);
        g.fill(px + 72, legY, px + 76, legY + 4, COL_BAD);
        g.drawString(this.font, "Hostile", px + 78, legY - 2, COL_SUB, false);
        g.fill(px, legY + 10, px + 6, legY + 15, 0xAA2EE898);
        g.drawString(this.font, "Claim", px + 9, legY + 9, COL_SUB, false);
        g.fill(px + 50, legY + 10, px + 56, legY + 15, COL_CYAN);
        g.drawString(this.font, "Airdrop", px + 59, legY + 9, COL_SUB, false);
    }

    private boolean inRadar(int px, int py) {
        return px >= this.radarBoxX + 2 && px <= this.radarBoxX + this.radarBoxSize - 3
                && py >= this.radarBoxY + 2 && py <= this.radarBoxY + this.radarBoxSize - 3;
    }

    // ---- TAB 3: DEPLOY (TELEPORT & SCROLLABLE WAYPOINTS) ------------------

    private void renderDeployApp(GuiGraphics g, int mouseX, int mouseY) {
        this.waypoints = com.poseidon.sem_classsystem.client.xaero.SemcsWaypoints.current();
        List<UnitMarker> units = ownedUnits();
        Set<Integer> selIds = UnitMarkerStore.selectedUnitIds();
        List<Integer> idsList = new ArrayList<>(selIds);

        int leftW = Math.round(this.contentW * 0.46F);
        int rightX = this.contentX + leftW + 6;
        int rightW = this.contentW - leftW - 6;

        // Left Panel: Quick Deploy + Scrollable Xaero Waypoints
        drawPanelFrame(g, this.contentX, this.contentY, leftW, this.contentH,
                "DEPLOY TARGETS  [" + selIds.size() + " SEL]");
        int px = this.contentX + 6;
        int pw = leftW - 12;
        int py = this.contentY + 17;

        int halfW = (pw - 4) / 2;
        drawActionBtn(g, mouseX, mouseY, px, py, halfW, 15, "TO ME", 0xFF1E3824, COL_OK,
                () -> sendTeleport(idsList, PacketTeleportUnits.MODE_PLAYER, null, "commander"));
        drawActionBtn(g, mouseX, mouseY, px + halfW + 4, py, halfW, 15, "TO CROSSHAIR", 0xFF23323B, COL_CYAN, () -> {
            Minecraft mc = Minecraft.getInstance();
            BlockPos aim = (mc.hitResult instanceof BlockHitResult bhr && bhr.getType() == HitResult.Type.BLOCK)
                    ? bhr.getBlockPos().relative(bhr.getDirection()) : null;
            if (aim == null) {
                UiSounds.click();
                showFeedback("Aim crosshair at a block first", COL_BAD);
            } else {
                sendTeleport(idsList, PacketTeleportUnits.MODE_POS, aim, aim.toShortString());
            }
        });
        py += 19;

        double[] airdrop = UnitMarkerStore.airdropPing(currentDim(), currentGameTime());
        if (airdrop != null) {
            drawActionBtn(g, mouseX, mouseY, px, py, pw, 14,
                    "TO AIRDROP (" + (int) airdrop[0] + ", " + (int) airdrop[1] + ")",
                    0xFF183642, COL_CYAN, () -> {
                        Minecraft mc = Minecraft.getInstance();
                        int ay = mc.player != null ? (int) Math.round(mc.player.getY()) : 75;
                        BlockPos bp = new BlockPos((int) Math.floor(airdrop[0]), ay, (int) Math.floor(airdrop[1]));
                        sendTeleport(idsList, PacketTeleportUnits.MODE_POS, bp, "Airdrop");
                    });
            py += 18;
        }

        g.drawString(this.font, "XAERO WAYPOINTS (" + this.waypoints.size() + "):", px, py, COL_ACCENT_DIM, false);
        py += 11;

        this.wpTop = py;
        this.wpH = this.contentY + this.contentH - 6 - py;
        int wpContentH = this.waypoints.size() * 15;
        this.maxWpScroll = Math.max(0, wpContentH - this.wpH);
        this.wpScroll = Mth.clamp(this.wpScroll, 0, this.maxWpScroll);

        g.fill(px, this.wpTop, px + pw, this.wpTop + this.wpH, COL_PANEL_DARK);
        if (this.waypoints.isEmpty()) {
            String msg = com.poseidon.sem_classsystem.client.xaero.SemcsWaypoints.available()
                    ? "No waypoints in this dimension" : "Xaero's Minimap not installed";
            g.drawCenteredString(this.font, msg, px + pw / 2, this.wpTop + 12, COL_MUTED);
        } else {
            Minecraft mc = Minecraft.getInstance();
            g.enableScissor(px, this.wpTop, px + pw - 4, this.wpTop + this.wpH);
            int wy = this.wpTop - this.wpScroll;
            for (int i = 0; i < this.waypoints.size(); i++) {
                var wp = this.waypoints.get(i);
                if (wy + 15 > this.wpTop && wy < this.wpTop + this.wpH) {
                    g.fill(px, wy, px + pw - 4, wy + 14, i % 2 == 1 ? COL_PANEL_ALT : COL_PANEL);
                    int dist = mc.player != null
                            ? (int) Math.round(Math.sqrt(mc.player.distanceToSqr(wp.x(), wp.y(), wp.z()))) : 0;
                    String title = this.font.plainSubstrByWidth(wp.name() + " (" + dist + "m)", pw - 38);
                    g.drawString(this.font, title, px + 3, wy + 3, COL_TEXT, false);
                    drawActionBtn(g, mouseX, mouseY, px + pw - 34, wy + 1, 28, 12, "GO", 0xFF243018, COL_ACCENT_HI, () -> {
                        BlockPos dst = new BlockPos(wp.x(), wp.y() + 1, wp.z());
                        sendTeleport(idsList, PacketTeleportUnits.MODE_POS, dst, wp.name());
                    });
                }
                wy += 15;
            }
            g.disableScissor();
            renderScrollbar(g, px + pw - 4, this.wpTop, this.wpH, wpContentH, this.wpScroll);
        }

        // Right Panel: Deploy Squad Checklist
        drawPanelFrame(g, rightX, this.contentY, rightW, this.contentH, "SQUAD SELECTION");
        int rx = rightX + 6;
        int rw = rightW - 12;
        drawActionBtn(g, mouseX, mouseY, rx, this.contentY + 16, 40, 13, "ALL", 0xFF232C19, COL_ACCENT_HI, () -> {
            for (UnitMarker m : units) {
                UnitMarkerStore.addSelected(m);
            }
            UiSounds.click();
        });
        drawActionBtn(g, mouseX, mouseY, rx + 44, this.contentY + 16, 44, 13, "NONE", 0xFF232C19, COL_SUB, () -> {
            UnitMarkerStore.clearSelection();
            UiSounds.click();
        });

        this.listTop = this.contentY + 33;
        this.listH = this.contentY + this.contentH - 6 - this.listTop;
        int uContentH = units.size() * ROW_H;
        this.maxScroll = Math.max(0, uContentH - this.listH);
        this.scroll = Mth.clamp(this.scroll, 0, this.maxScroll);
        int rScroll = Math.round(Mth.clamp(this.smoothScroll, 0.0F, this.maxScroll));

        g.fill(rx, this.listTop, rx + rw, this.listTop + this.listH, COL_PANEL_DARK);
        g.enableScissor(rx, this.listTop, rx + rw - 4, this.listTop + this.listH);
        int ry = this.listTop - rScroll;
        for (int i = 0; i < units.size(); i++) {
            UnitMarker m = units.get(i);
            if (ry + ROW_H > this.listTop && ry < this.listTop + this.listH) {
                boolean sel = UnitMarkerStore.isSelected(m);
                boolean hov = mouseX >= rx && mouseX < rx + rw - 5
                        && mouseY >= Math.max(ry, this.listTop)
                        && mouseY < Math.min(ry + ROW_H, this.listTop + this.listH);
                g.fill(rx, ry, rx + rw - 4, ry + ROW_H - 1, sel ? COL_SEL : (hov ? COL_HOVER : (i % 2 == 1 ? COL_PANEL_ALT : COL_PANEL)));
                g.fill(rx + 3, ry + 4, rx + 11, ry + 12, sel ? COL_ACCENT : COL_BORDER);
                g.fill(rx + 4, ry + 5, rx + 10, ry + 11, sel ? 0xFF3E3216 : COL_PANEL_DARK);
                if (sel) {
                    g.fill(rx + 5, ry + 6, rx + 9, ry + 10, COL_ACCENT_HI);
                }
                String name = (m.rankTitle().isEmpty() ? "" : m.rankTitle() + " ")
                        + (m.name().isEmpty() ? "Unit #" + m.entityId() : m.name());
                g.drawString(this.font, this.font.plainSubstrByWidth(name, Math.max(40, rw - 76)),
                        rx + 15, ry + 4, sel ? COL_ACCENT_HI : COL_TEXT, false);
                renderClassBadge(g, m, rx + rw - 60, ry + 3, 52);
            }
            ry += ROW_H;
        }
        g.disableScissor();
        renderScrollbar(g, rx + rw - 4, this.listTop, this.listH, uContentH, rScroll);
    }

    private void sendTeleport(List<Integer> ids, int mode, @Nullable BlockPos pos, String label) {
        if (ids.isEmpty()) {
            UiSounds.click();
            showFeedback("Select at least 1 unit first", COL_BAD);
            return;
        }
        SemcsNetwork.CHANNEL.sendToServer(new PacketTeleportUnits(ids, mode, pos));
        UiSounds.confirm();
        showFeedback("Deployed " + ids.size() + " unit(s) -> " + label, COL_OK);
    }

    // ---- TAB 4: INTEL & SITREP ---------------------------------------------

    private void renderIntelApp(GuiGraphics g, int mouseX, int mouseY) {
        Minecraft mc = Minecraft.getInstance();
        int x = this.contentX;
        int y = this.contentY;
        int cw = this.contentW;

        int ownCount = 0, flyingCount = 0, hostileCount = 0, critCount = 0;
        int[] classCounts = new int[WeaponClass.values().length];
        for (UnitMarker m : UnitMarkerStore.markers()) {
            if (m.allegiance() == UnitMarker.Allegiance.OWN) {
                ownCount++;
                if (isCritical(m)) critCount++;
                ClientTanyaState.Entry ts = ClientTanyaState.get(m.entityId());
                if (ts != null && ts.flying) flyingCount++;
                if (m.classOrd() >= 0 && m.classOrd() < classCounts.length) classCounts[m.classOrd()]++;
            } else if (m.allegiance() == UnitMarker.Allegiance.HOSTILE) {
                hostileCount++;
            }
        }
        String dim = currentDim();
        int claims = mc.player != null ? UnitMarkerStore.claimCount(mc.player.getUUID()) : 0;

        int cardW = (cw - 12) / 4;
        drawIntelCard(g, x, y, cardW, "OWNED SQUAD", ownCount + "  (" + flyingCount + " AIR)", COL_OK);
        drawIntelCard(g, x + cardW + 4, y, cardW, "HOSTILE CONTACTS", String.valueOf(hostileCount), hostileCount > 0 ? COL_BAD : COL_SUB);
        drawIntelCard(g, x + (cardW + 4) * 2, y, cardW, "TERRITORY", claims + " / " + ClassSystemConfig.maxClaimedChunks(), COL_ACCENT);
        drawIntelCard(g, x + (cardW + 4) * 3, y, cardW, "CRITICAL / LOW", String.valueOf(critCount), critCount > 0 ? COL_WARN : COL_SUB);
        y += 32;

        // SIGINT / Raid + Airdrop banner
        long now = currentGameTime();
        double[] ping = UnitMarkerStore.raidPing(dim, now);
        double[] drop = UnitMarkerStore.airdropPing(dim, now);
        if (ping != null) {
            int dist = mc.player != null ? (int) Math.round(Math.sqrt(mc.player.distanceToSqr(ping[0], mc.player.getY(), ping[1]))) : 0;
            g.fill(x, y, x + cw, y + 16, 0xFF331412);
            g.fill(x, y, x + 3, y + 16, COL_BAD);
            g.drawString(this.font, "RAID ALERT: Inbound hostiles at " + (int) ping[0] + ", " + (int) ping[1] + " (~" + dist + "m)", x + 8, y + 4, 0xFFFF887D, false);
        } else if (drop != null) {
            int dist = mc.player != null ? (int) Math.round(Math.sqrt(mc.player.distanceToSqr(drop[0], mc.player.getY(), drop[1]))) : 0;
            g.fill(x, y, x + cw, y + 16, 0xFF122830);
            g.fill(x, y, x + 3, y + 16, COL_CYAN);
            g.drawString(this.font, "AIRDROP ACTIVE: Supply crate beacon at " + (int) drop[0] + ", " + (int) drop[1] + " (~" + dist + "m)", x + 8, y + 4, COL_CYAN, false);
        } else {
            g.fill(x, y, x + cw, y + 16, COL_PANEL_ALT);
            g.fill(x, y, x + 3, y + 16, COL_OK);
            g.drawString(this.font, "SIGINT: Perimeter clear  •  Sector: " + dim, x + 8, y + 4, COL_SUB, false);
        }
        y += 20;

        // Force Composition strip
        g.drawString(this.font, "FORCE COMPOSITION:", x, y, COL_ACCENT_DIM, false);
        y += 10;
        int fx = x;
        for (WeaponClass wc : WeaponClass.values()) {
            int c = classCounts[wc.ordinal()];
            if (c <= 0) continue;
            String tag = ClassSystemConfig.classNickname(wc) + ": " + c;
            int tw = this.font.width(tag) + 10;
            if (fx + tw > x + cw) break;
            int col = 0xFF000000 | SemcsRegistries.classAccent(wc);
            g.fill(fx, y, fx + tw, y + 12, COL_PANEL_ALT);
            g.fill(fx, y, fx + 2, y + 12, col);
            g.drawString(this.font, tag, fx + 5, y + 2, col, false);
            fx += tw + 4;
        }
        if (fx == x) {
            g.drawString(this.font, "No deployed classes in this dimension", x, y + 2, COL_MUTED, false);
        }
        y += 18;

        // Casualty KIA Board
        List<String> kia = UnitMarkerStore.casualties();
        g.drawString(this.font, "CASUALTY LOG (" + kia.size() + " KIA):", x, y, COL_ACCENT_DIM, false);
        y += 11;

        this.listTop = y;
        this.listH = this.contentY + this.contentH - y;
        int contentPx = kia.size() * 14;
        this.maxScroll = Math.max(0, contentPx - this.listH);
        this.scroll = Mth.clamp(this.scroll, 0, this.maxScroll);
        int rScroll = Math.round(Mth.clamp(this.smoothScroll, 0.0F, this.maxScroll));

        g.fill(x, this.listTop, x + cw, this.listTop + this.listH, COL_PANEL_DARK);
        g.enableScissor(x, this.listTop, x + cw - 4, this.listTop + this.listH);
        if (kia.isEmpty()) {
            g.drawString(this.font, "No casualties recorded on this deployment.", x + 6, this.listTop + 6, COL_MUTED, false);
        } else {
            int ry = this.listTop - rScroll;
            for (int i = kia.size() - 1; i >= 0; i--) {
                if (ry + 14 > this.listTop && ry < this.listTop + this.listH) {
                    g.fill(x, ry, x + cw - 5, ry + 13, (kia.size() - 1 - i) % 2 == 1 ? COL_PANEL_ALT : COL_PANEL);
                    g.drawString(this.font, this.font.plainSubstrByWidth("KIA  •  " + kia.get(i), cw - 14),
                            x + 5, ry + 3, COL_SUB, false);
                }
                ry += 14;
            }
        }
        g.disableScissor();
        renderScrollbar(g, x + cw - 4, this.listTop, this.listH, contentPx, rScroll);
    }

    // ---- Shared UI Widgets -------------------------------------------------

    private void drawPanelFrame(GuiGraphics g, int x, int y, int w, int h, String title) {
        g.fill(x, y, x + w, y + h, COL_PANEL);
        g.fill(x, y, x + w, y + 1, COL_BORDER);
        g.fill(x, y + h - 1, x + w, y + h, COL_BORDER);
        g.fill(x, y, x + 1, y + h, COL_BORDER);
        g.fill(x + w - 1, y, x + w, y + h, COL_BORDER);
        g.fill(x + 1, y + 1, x + w - 1, y + 14, COL_PANEL_ALT);
        g.fill(x + 1, y + 13, x + w - 1, y + 14, COL_BORDER);
        g.drawString(this.font, title, x + 6, y + 3, COL_ACCENT, false);
    }

    private void drawLabeledBar(GuiGraphics g, int x, int y, int w, String label, String val, float frac, int col) {
        g.drawString(this.font, label, x, y, COL_SUB, false);
        g.drawString(this.font, val, x + w - this.font.width(val), y, COL_TEXT, false);
        int barY = y + 9;
        g.fill(x, barY, x + w, barY + 4, COL_PANEL_DARK);
        int filled = Math.round(Mth.clamp(frac, 0.0F, 1.0F) * w);
        if (filled > 0) {
            g.fill(x, barY, x + filled, barY + 4, col);
        }
    }

    private void drawActionBtn(GuiGraphics g, int mouseX, int mouseY,
                               int x, int y, int w, int h, String label,
                               int bg, int accent, Runnable action) {
        boolean hov = mouseX >= x && mouseX < x + w && mouseY >= y && mouseY < y + h;
        g.fill(x, y, x + w, y + h, hov ? brighten(bg) : bg);
        g.fill(x, y + h - 1, x + w, y + h, hov ? COL_ACCENT_HI : accent);
        String clipped = this.font.plainSubstrByWidth(label, w - 4);
        g.drawCenteredString(this.font, clipped, x + w / 2, y + (h - 8) / 2, hov ? 0xFFFFFFFF : accent);
        addClick(x, y, w, h, action);
    }

    private void drawIntelCard(GuiGraphics g, int x, int y, int w, String label, String value, int accent) {
        g.fill(x, y, x + w, y + 27, COL_PANEL_ALT);
        g.fill(x, y, x + w, y + 2, accent);
        g.drawString(this.font, this.font.plainSubstrByWidth(label, w - 8), x + 5, y + 5, COL_ACCENT_DIM, false);
        g.drawString(this.font, this.font.plainSubstrByWidth(value, w - 8), x + 5, y + 15, COL_TEXT, false);
    }

    private void renderOrderBar(GuiGraphics g, int mouseX, int mouseY, List<UnitMarker> visibleUnits) {
        int y = this.contentY + this.contentH - 16;
        g.fill(this.contentX, y - 3, this.contentX + this.contentW, y + 15, COL_PANEL_ALT);
        g.fill(this.contentX, y - 3, this.contentX + this.contentW, y - 2, COL_BORDER);
        int x = this.contentX + 4;

        drawActionBtn(g, mouseX, mouseY, x, y, 28, 13, "ALL", 0xFF232C19, COL_ACCENT_HI, () -> {
            for (UnitMarker m : visibleUnits) UnitMarkerStore.addSelected(m);
            showFeedback("Selected " + visibleUnits.size() + " unit(s)", COL_ACCENT_HI);
        });
        x += 31;
        drawActionBtn(g, mouseX, mouseY, x, y, 34, 13, "NONE", 0xFF232C19, COL_SUB, () -> {
            UnitMarkerStore.clearSelection();
            showFeedback("Selection cleared", COL_SUB);
        });
        x += 38;

        String[] labels = {"FOLLOW", "HOLD", "WEDGE", "COLUMN", "FREE", "CEASE"};
        OrderType[] orders = {OrderType.FOLLOW_COMMANDER, OrderType.HOLD_POSITION,
                OrderType.FORM_WEDGE, OrderType.FORM_COLUMN, OrderType.FREE_FIRE, OrderType.CEASE_FIRE};
        for (int i = 0; i < labels.length; i++) {
            final OrderType ord = orders[i];
            int w = this.font.width(labels[i]) + 10;
            if (x + w > this.contentX + this.contentW - 4) break;
            drawActionBtn(g, mouseX, mouseY, x, y, w, 13, labels[i], 0xFF1D2415, COL_TEXT, () -> issueOrder(ord));
            x += w + 3;
        }
    }

    private void drawSortHeader(GuiGraphics g, int mouseX, int mouseY, int x, int y, int w, String label, SortField field) {
        boolean active = this.sortField == field;
        boolean hover = mouseX >= x - 2 && mouseX < x + w && mouseY >= y - 2 && mouseY < y + 10;
        String arrow = active ? (this.sortAsc ? " ^" : " v") : "";
        g.drawString(this.font, label + arrow, x, y,
                active ? COL_ACCENT_HI : (hover ? COL_TEXT : COL_ACCENT_DIM), false);
        addClick(x - 2, y - 2, w + 2, 11, () -> {
            if (this.sortField == field) this.sortAsc = !this.sortAsc;
            else { this.sortField = field; this.sortAsc = true; }
        });
    }

    private void renderScrollbar(GuiGraphics g, int trackX, int top, int viewH, int contentPx, int curScroll) {
        int maxS = Math.max(0, contentPx - viewH);
        if (maxS <= 0 || viewH <= 0) return;
        g.fill(trackX, top, trackX + 3, top + viewH, COL_PANEL_DARK);
        int thumbH = Math.max(12, viewH * viewH / Math.max(1, contentPx));
        int thumbY = top + (viewH - thumbH) * curScroll / maxS;
        g.fill(trackX, thumbY, trackX + 3, thumbY + thumbH, COL_ACCENT);
    }

    private void renderClassBadge(GuiGraphics g, UnitMarker m, int x, int y, int maxW) {
        String label = this.font.plainSubstrByWidth(classLabel(m), maxW - 6);
        int accent = classColor(m);
        int bw = Math.min(maxW, this.font.width(label) + 6);
        g.fill(x, y, x + bw, y + 10, 0xFF161C11);
        g.fill(x, y, x + 2, y + 10, accent);
        g.drawString(this.font, label, x + 4, y + 1, accent, false);
    }

    private void renderSupplyPills(GuiGraphics g, UnitMarker m, int x, int y) {
        g.fill(x, y, x + 17, y + 10, m.hasMedical() ? 0xFF2E1A1A : 0xFF141810);
        g.drawCenteredString(this.font, m.hasMedical() ? "+M" : "-M", x + 8, y + 1, m.hasMedical() ? 0xFFE86A6A : COL_MUTED);
        g.fill(x + 19, y, x + 36, y + 10, m.hasFood() ? 0xFF2A2414 : 0xFF141810);
        g.drawCenteredString(this.font, m.hasFood() ? "+F" : "-F", x + 27, y + 1, m.hasFood() ? 0xFFE3B86F : COL_MUTED);
    }

    private void renderStatusBadge(GuiGraphics g, UnitMarker m, int x, int y, int maxW) {
        String label = this.font.plainSubstrByWidth(statusLabel(m), maxW);
        int col = COL_SUB;
        if (m.sleeping()) col = 0xFF9EA8E8;
        else if (m.dutyMode() != 0) col = COL_ACCENT_HI;
        else if (m.orderOrd() >= 0 && m.orderOrd() < OrderType.values().length) {
            col = switch (OrderType.values()[m.orderOrd()]) {
                case FOLLOW_COMMANDER, FREE_FIRE -> COL_OK;
                case HOLD_POSITION -> COL_CYAN;
                case CEASE_FIRE -> COL_BAD;
                default -> COL_SUB;
            };
        }
        g.drawString(this.font, label, x, y, col, false);
    }

    private void renderHp(GuiGraphics g, UnitMarker m, int x, int y, int maxColW) {
        int barW = Math.min(34, Math.max(16, maxColW - 34));
        int filled = Math.round(Mth.clamp(m.healthFrac(), 0.0F, 1.0F) * barW);
        int col = m.healthFrac() > 0.5F ? COL_OK : (m.healthFrac() > 0.25F ? COL_WARN : COL_BAD);
        g.fill(x, y + 1, x + barW, y + 6, COL_PANEL_DARK);
        if (filled > 0) g.fill(x, y + 1, x + filled, y + 6, col);
        String hp = (int) Math.ceil(m.health()) + "/" + (int) Math.ceil(m.maxHealth());
        g.drawString(this.font, hp, x + barW + 3, y, COL_TEXT, false);
    }

    private void renderUnitTooltip(GuiGraphics g, UnitMarker m, int mouseX, int mouseY) {
        List<Component> lines = new ArrayList<>();
        String title = (m.rankTitle().isEmpty() ? "" : m.rankTitle() + " ")
                + (m.name().isEmpty() ? "Unit #" + m.entityId() : m.name())
                + (m.squad().isEmpty() ? "" : " [" + m.squad() + "]");
        lines.add(Component.literal(title).withStyle(
                m.allegiance() == UnitMarker.Allegiance.HOSTILE
                        ? net.minecraft.ChatFormatting.RED : net.minecraft.ChatFormatting.GOLD));
        lines.add(Component.literal("Class: " + classLabel(m) + " • " + statusLabel(m))
                .withStyle(net.minecraft.ChatFormatting.GRAY));
        lines.add(Component.literal("HP: " + (int) Math.ceil(m.health()) + "/" + (int) Math.ceil(m.maxHealth()))
                .withStyle(net.minecraft.ChatFormatting.WHITE));
        g.renderTooltip(this.font, lines, Optional.empty(), mouseX, mouseY);
    }

    // ---- Input -------------------------------------------------------------

    @Override
    public boolean mouseClicked(double mouseX, double mouseY, int button) {
        if (button != 0) {
            return super.mouseClicked(mouseX, mouseY, button);
        }

        if (this.searchClearRect != null && hitRect(mouseX, mouseY, this.searchClearRect)) {
            this.searchQuery = "";
            this.scroll = 0;
            UiSounds.click();
            return true;
        }
        if (this.searchBoxRect != null && hitRect(mouseX, mouseY, this.searchBoxRect)) {
            this.searchFocused = true;
            UiSounds.click();
            return true;
        }
        this.searchFocused = false;

        for (ClickBox cb : this.clickBoxes) {
            if (cb.hit(mouseX, mouseY)) {
                UiSounds.click();
                cb.onClick().run();
                return true;
            }
        }

        // Radar clicks: unit dots first, then chunk grid selection
        if (this.openApp == App.RADAR && mouseX >= this.radarBoxX && mouseX < this.radarBoxX + this.radarBoxSize
                && mouseY >= this.radarBoxY && mouseY < this.radarBoxY + this.radarBoxSize) {
            for (int[] dot : this.radarDots) {
                if (Math.abs(mouseX - dot[0]) <= dot[2] && Math.abs(mouseY - dot[1]) <= dot[2]) {
                    UnitMarker m = UnitMarkerStore.marker(dot[3]);
                    if (m != null) {
                        if (dot[4] == 1) {
                            this.radarHostileId = (this.radarHostileId == m.entityId()) ? -1 : m.entityId();
                            showFeedback("Target: " + (m.name().isEmpty() ? "#" + m.entityId() : m.name()), COL_BAD);
                        } else if (m.allegiance() == UnitMarker.Allegiance.OWN) {
                            UnitMarkerStore.toggleSelected(m);
                            this.focusedUnitId = m.entityId();
                        }
                        UiSounds.click();
                        return true;
                    }
                }
            }
            int gridChunks = RADAR_RADIUS_CHUNKS * 2 + 1;
            int cellPx = this.radarBoxSize / Math.max(1, gridChunks);
            int dx = (int) ((mouseX - this.radarBoxX) / Math.max(1, cellPx)) - RADAR_RADIUS_CHUNKS;
            int dz = (int) ((mouseY - this.radarBoxY) / Math.max(1, cellPx)) - RADAR_RADIUS_CHUNKS;
            this.radarChunkX = this.radarCenterCX + dx;
            this.radarChunkZ = this.radarCenterCZ + dz;
            this.radarChunkSelected = true;
            UiSounds.click();
            return true;
        }

        // Squad or Deploy roster row click
        if ((this.openApp == App.SQUAD || this.openApp == App.DEPLOY)
                && mouseX >= this.contentX && mouseX < this.contentX + this.contentW
                && mouseY >= this.listTop && mouseY < this.listTop + this.listH) {
            int rScroll = Math.round(Mth.clamp(this.smoothScroll, 0.0F, this.maxScroll));
            int row = (int) ((mouseY - this.listTop + rScroll) / ROW_H);
            List<UnitMarker> units = ownedUnits();
            if (row >= 0 && row < units.size()) {
                UnitMarker picked = units.get(row);
                UnitMarkerStore.toggleSelected(picked);
                this.focusedUnitId = picked.entityId();
                UiSounds.click();
                return true;
            }
        }

        return super.mouseClicked(mouseX, mouseY, button);
    }

    @Override
    public boolean mouseScrolled(double mouseX, double mouseY, double delta) {
        if (this.openApp == App.DEPLOY && this.wpH > 0
                && mouseX >= this.contentX && mouseX < this.contentX + this.contentW * 0.46F
                && mouseY >= this.wpTop && mouseY < this.wpTop + this.wpH) {
            this.wpScroll = Mth.clamp(this.wpScroll - (int) Math.round(delta * 20), 0, this.maxWpScroll);
            return true;
        }
        if (this.maxScroll > 0) {
            this.scroll = Mth.clamp(this.scroll - (int) Math.round(delta * ROW_H * 1.5), 0, this.maxScroll);
            return true;
        }
        return super.mouseScrolled(mouseX, mouseY, delta);
    }

    @Override
    public boolean charTyped(char codePoint, int modifiers) {
        if (this.openApp == App.SQUAD && this.searchFocused) {
            if (Character.isLetterOrDigit(codePoint) || codePoint == ' ' || codePoint == '-' || codePoint == '_' || codePoint == '#') {
                if (this.searchQuery.length() < 28) {
                    this.searchQuery += codePoint;
                    this.scroll = 0;
                }
                return true;
            }
        }
        return super.charTyped(codePoint, modifiers);
    }

    @Override
    public boolean keyPressed(int keyCode, int scanCode, int modifiers) {
        if (this.openApp == App.SQUAD && this.searchFocused) {
            if (keyCode == 259 && !this.searchQuery.isEmpty()) {
                this.searchQuery = this.searchQuery.substring(0, this.searchQuery.length() - 1);
                this.scroll = 0;
                return true;
            }
            if (keyCode == 256 || keyCode == 257) {
                if (keyCode == 256 && !this.searchQuery.isEmpty()) this.searchQuery = "";
                this.searchFocused = false;
                return true;
            }
            return true;
        }
        if (keyCode == 49) { switchApp(App.SQUAD); return true; }
        if (keyCode == 50) { switchApp(App.RADAR); return true; }
        if (keyCode == 51) { switchApp(App.DEPLOY); return true; }
        if (keyCode == 52) { switchApp(App.INTEL); return true; }
        if (keyCode == 264) { this.scroll = Mth.clamp(this.scroll + ROW_H, 0, this.maxScroll); return true; }
        if (keyCode == 265) { this.scroll = Mth.clamp(this.scroll - ROW_H, 0, this.maxScroll); return true; }
        return super.keyPressed(keyCode, scanCode, modifiers);
    }

    // ---- Queries & Helpers -------------------------------------------------

    private List<UnitMarker> ownedUnits() {
        List<UnitMarker> own = new ArrayList<>();
        for (UnitMarker m : UnitMarkerStore.markers()) {
            if (m.allegiance() == UnitMarker.Allegiance.OWN) {
                own.add(m);
            }
        }
        switch (this.filterMode) {
            case CRIT -> own.removeIf(m -> !isCritical(m));
            case MAGE -> own.removeIf(m -> !isMageClass(m));
            case DUTY -> own.removeIf(m -> m.dutyMode() == 0 && !m.sleeping());
            case FOLLOW -> own.removeIf(m -> m.dutyMode() != 0 || m.sleeping());
            default -> {}
        }
        if (!this.searchQuery.isBlank()) {
            String q = this.searchQuery.trim().toLowerCase(Locale.ROOT);
            own.removeIf(m -> !matchesSearch(m, q));
        }
        Comparator<UnitMarker> cmp = switch (this.sortField) {
            case CLASS -> Comparator.comparingInt(UnitMarker::classOrd);
            case HP -> Comparator.comparingDouble(UnitMarker::healthFrac);
            case AMMO -> Comparator.comparingInt((UnitMarker m) -> m.ammoInfinite() ? Integer.MAX_VALUE : m.ammoRounds());
            case SUPPLY -> Comparator.comparingInt(m -> (m.hasMedical() ? 2 : 0) + (m.hasFood() ? 1 : 0));
            case STATUS -> Comparator.comparingInt((UnitMarker m) -> -m.dutyMode());
            case NAME -> Comparator.comparing((UnitMarker m) -> m.name().toLowerCase(Locale.ROOT));
        };
        own.sort((this.sortAsc ? cmp : cmp.reversed()).thenComparingInt(UnitMarker::entityId));
        return own;
    }

    private void issueOrder(OrderType order) {
        Set<Integer> ids = UnitMarkerStore.selectedUnitIds();
        if (ids.isEmpty()) {
            showFeedback("Select at least 1 unit first", COL_BAD);
            return;
        }
        for (int id : ids) {
            ModNetworking.CHANNEL.sendToServer(
                    new net.nekoyuni.SimpleEnemyMod.network.packets.PacketIssueOrder(id, order, Vec3.ZERO, 0, -1));
        }
        UiSounds.confirm();
        showFeedback("Order " + order.name().replace('_', ' ') + " -> " + ids.size() + " unit(s)", COL_OK);
    }

    private void addClick(int x, int y, int w, int h, Runnable onClick) {
        this.clickBoxes.add(new ClickBox(x, y, w, h, 0, onClick));
    }

    private static boolean hitRect(double mx, double my, int[] r) {
        return mx >= r[0] && mx < r[0] + r[2] && my >= r[1] && my < r[1] + r[3];
    }

    private static boolean isMageClass(UnitMarker m) {
        return ClientTanyaState.get(m.entityId()) != null
                || m.dutyMode() == UnitChunkDutyGoal.DUTY_FLY_PATROL
                || m.dutyMode() == UnitChunkDutyGoal.DUTY_FLY_ROUTE;
    }

    private static boolean isCritical(UnitMarker m) {
        if (m.healthFrac() < 0.35F) return true;
        return m.hunger() >= 0 && (m.hunger() <= 2 || m.energy() <= 1 || m.morale() < 25);
    }

    private static boolean matchesSearch(UnitMarker m, String q) {
        String full = ((m.squad().isEmpty() ? "" : m.squad() + " ")
                + (m.rankTitle().isEmpty() ? "" : m.rankTitle() + " ")
                + (m.name().isEmpty() ? "unit #" + m.entityId() : m.name())
                + " " + classLabel(m) + " " + statusLabel(m)).toLowerCase(Locale.ROOT);
        return full.contains(q);
    }

    private static int classColor(UnitMarker m) {
        if (m.classOrd() >= 0 && m.classOrd() < WeaponClass.values().length) {
            return 0xFF000000 | SemcsRegistries.classAccent(WeaponClass.values()[m.classOrd()]);
        }
        return COL_SUB;
    }

    private static String classLabel(UnitMarker m) {
        if (m.classOrd() >= 0 && m.classOrd() < WeaponClass.values().length) {
            return ClassSystemConfig.classNickname(WeaponClass.values()[m.classOrd()]);
        }
        if (m.factionOrd() >= 0 && m.factionOrd() < UnitClass.values().length) {
            return UnitClass.values()[m.factionOrd()].name();
        }
        return "-";
    }

    private static String statusLabel(UnitMarker m) {
        if (m.sleeping()) return "Sleeping";
        return switch (m.dutyMode()) {
            case UnitChunkDutyGoal.DUTY_GUARD -> "Guard";
            case UnitChunkDutyGoal.DUTY_PATROL -> "Patrol";
            case UnitChunkDutyGoal.DUTY_ROUTE -> "Route";
            case UnitChunkDutyGoal.DUTY_POST -> "On Post";
            case UnitChunkDutyGoal.DUTY_FLY_PATROL -> "Fly Patrol";
            case UnitChunkDutyGoal.DUTY_FLY_ROUTE -> "Fly Route";
            default -> orderLabel(m.orderOrd());
        };
    }

    private static String orderLabel(int orderOrd) {
        OrderType[] values = OrderType.values();
        if (orderOrd < 0 || orderOrd >= values.length) return "-";
        String n = values[orderOrd].name().replace('_', ' ').toLowerCase(Locale.ROOT);
        return Character.toUpperCase(n.charAt(0)) + n.substring(1);
    }

    private static String currentDim() {
        Minecraft mc = Minecraft.getInstance();
        return mc.level != null ? mc.level.dimension().location().toString() : "minecraft:overworld";
    }

    private static long currentGameTime() {
        Minecraft mc = Minecraft.getInstance();
        return mc.level != null ? mc.level.getGameTime() : 0L;
    }

    private static String cardinalDir(double dx, double dz) {
        double deg = Math.toDegrees(Math.atan2(dz, dx));
        if (deg < -157.5 || deg >= 157.5) return "W";
        if (deg < -112.5) return "NW";
        if (deg < -67.5) return "N";
        if (deg < -22.5) return "NE";
        if (deg < 22.5) return "E";
        if (deg < 67.5) return "SE";
        if (deg < 112.5) return "S";
        return "SW";
    }

    private static int brighten(int argb) {
        int a = (argb >>> 24) & 0xFF;
        int r = Math.min(255, ((argb >>> 16) & 0xFF) + 22);
        int g = Math.min(255, ((argb >>> 8) & 0xFF) + 22);
        int b = Math.min(255, (argb & 0xFF) + 22);
        return (a << 24) | (r << 16) | (g << 8) | b;
    }
}
