// Client package - FIELD-LINK Tactical Command Tablet UI
package com.poseidon.sem_classsystem.client;

import com.poseidon.sem_classsystem.config.ClassSystemConfig;
import com.poseidon.sem_classsystem.entity.ai.UnitChunkDutyGoal;
import com.poseidon.sem_classsystem.faction.UnitClass;
import com.poseidon.sem_classsystem.faction.WeaponClass;
import com.poseidon.sem_classsystem.map.UnitMarker;
import com.poseidon.sem_classsystem.map.VehicleCatalogEntry;
import com.poseidon.sem_classsystem.map.VehicleMarker;
import com.poseidon.sem_classsystem.network.PacketAssignDuty;
import com.poseidon.sem_classsystem.network.PacketClaimChunk;
import com.poseidon.sem_classsystem.network.PacketReturnToPost;
import com.poseidon.sem_classsystem.network.PacketSbwOrder;
import com.poseidon.sem_classsystem.network.PacketTeleportUnits;
import com.poseidon.sem_classsystem.network.PacketUpdateVehiclePool;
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

    private enum App {SQUAD, FLEET, RADAR, DEPLOY, INTEL, POOLS}

    private enum SortField {NAME, CLASS, HP, AMMO, SUPPLY, STATUS}

    private enum FilterMode {ALL, CRIT, NEEDS, MAGE, DUTY, FOLLOW}

    private static final int ROW_H = 16;
    private static final int RADAR_RADIUS_CHUNKS = 5; // 11x11 chunk grid = 176x176 blocks

    // FieldOS modern tactical glass palette
    private static final int COL_BACKDROP = 0xAA030712;
    private static final int COL_BEZEL_OUTER = 0xFF141B29;
    private static final int COL_BEZEL_INNER = 0xFF0C121D;
    private static final int COL_BEZEL_EDGE = 0xFF283652;
    private static final int COL_SCREEN_BG = 0xFF091326;
    private static final int COL_PANEL = 0xCC0F1A2E;
    private static final int COL_PANEL_ALT = 0xDE162540;
    private static final int COL_PANEL_DARK = 0xFF080F1E;
    private static final int COL_BORDER = 0xFF263859;
    private static final int COL_ACCENT = 0xFF38BDF8;
    private static final int COL_ACCENT_HI = 0xFF7DD3FC;
    private static final int COL_ACCENT_DIM = 0xFF7A91B8;
    private static final int COL_TEXT = 0xFFF1F5F9;
    private static final int COL_SUB = 0xFF94A3B8;
    private static final int COL_MUTED = 0xFF526480;
    private static final int COL_HOVER = 0xFF1B2E4E;
    private static final int COL_SEL = 0xFF183659;
    private static final int COL_OK = 0xFF22C55E;
    private static final int COL_WARN = 0xFFF59E0B;
    private static final int COL_BAD = 0xFFEF4444;
    private static final int COL_CYAN = 0xFF38BDF8;
    private static final int COL_EMERALD = 0xFF10B981;
    private static final int COL_VIOLET = 0xFFA855F7;
    private static final int COL_ROSE = 0xFFF43F5E;

    private App openApp = App.SQUAD;
    private int scroll = 0;
    private float smoothScroll = 0.0F;
    private int wpScroll = 0;
    private SortField sortField = SortField.NAME;
    private boolean sortAsc = true;
    private FilterMode filterMode = FilterMode.ALL;
    private String searchQuery = "";
    private boolean searchFocused = false;
    private String squadFilterId = "";
    private String brigadeFilterId = "";
    private boolean squadOrgMode = false;
    private String orgNameInput = "";
    private boolean orgInputFocused = false;
    private int[] orgInputRect = null;
    private int orgScroll = 0, maxOrgScroll = 0, orgTop = 0, orgH = 0;

    // Focused entity for right-hand telemetry inspector & designated hostile on radar
    private int focusedUnitId = -1;
    private int radarHostileId = -1;
    private boolean radarChunkSelected = false;
    private int radarChunkX = 0;
    private int radarChunkZ = 0;
    private int radarPanChunkX = 0;
    private int radarPanChunkZ = 0;
    private int deploySubTab = 0; // 0 = Waypoints, 1 = Parking Lots
    private int fleetFilter = 0; // 0 = ALL, 1 = GROUND, 2 = AIR, 3 = NAVAL, 4 = ALERT
    private int poolMode = 0; // 0 = Spawn Pools, 1 = Role Lists
    private String selectedPoolKey = "RU_GROUND";
    private String selectedRoleKey = "TANK";
    private boolean poolFilterMatch = false;
    private String catalogRoleFilter = "ALL";
    private String poolQuery = "";
    private int poolLeftScroll = 0, poolRightScroll = 0;
    private int poolLeftTop = 0, poolLeftH = 0, maxPoolLeftScroll = 0;
    private int poolRightTop = 0, poolRightH = 0, maxPoolRightScroll = 0;
    @Nullable
    private VehicleCatalogEntry hoveredCatalog = null;
    @Nullable
    private BlockPos selectedRadarDepot = null;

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
    private final List<int[]> radarDepots = new ArrayList<>(); // {px, py, x, y, z}
    private int[] searchBoxRect = null;
    private int[] searchClearRect = null;

    private List<com.poseidon.sem_classsystem.client.xaero.SemcsWaypoints.WaypointEntry> waypoints = List.of();
    @Nullable
    private UnitMarker hoveredUnit = null;
    @Nullable
    private BlockPos hoveredDepot = null;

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
        this.hoveredDepot = null;
        this.hoveredCatalog = null;
        this.clickBoxes.clear();
        this.radarDots.clear();
        this.radarDepots.clear();
        this.searchBoxRect = null;
        this.searchClearRect = null;

        this.renderBackground(g);
        g.fill(0, 0, this.width, this.height, COL_BACKDROP);

        // Centered rugged tablet hardware frame
        int tabletW = Math.min(680, Math.max(360, this.width - 20));
        int tabletH = Math.min(380, Math.max(220, this.height - 16));
        int tabX = (this.width - tabletW) / 2;
        int tabY = (this.height - tabletH) / 2;

        // Outer titanium shadow + chamfered slate bezel
        g.fill(tabX + 4, tabY + 4, tabX + tabletW + 4, tabY + tabletH + 4, 0x99000000);
        g.fill(tabX, tabY, tabX + tabletW, tabY + tabletH, COL_BEZEL_OUTER);
        g.fill(tabX + 1, tabY + 1, tabX + tabletW - 1, tabY + tabletH - 1, COL_BEZEL_EDGE);
        g.fill(tabX + 2, tabY + 2, tabX + tabletW - 2, tabY + tabletH - 2, COL_BEZEL_INNER);

        // Corner metallic accent bolts + right-edge power rocker
        for (int sx : new int[]{tabX + 4, tabX + tabletW - 6}) {
            for (int sy : new int[]{tabY + 4, tabY + tabletH - 6}) {
                g.fill(sx, sy, sx + 2, sy + 2, 0xFF4B5E82);
            }
        }
        g.fill(tabX + tabletW, tabY + 34, tabX + tabletW + 2, tabY + 52, 0xFF334361);
        g.fill(tabX + tabletW, tabY + 58, tabX + tabletW + 2, tabY + 72, COL_CYAN);

        // Top hardware camera/sensor bar + status LEDs
        int camX = tabX + tabletW / 2 - 14;
        g.fill(camX, tabY + 3, camX + 28, tabY + 6, 0xFF060A12);
        g.fill(camX + 12, tabY + 4, camX + 16, tabY + 5, COL_CYAN);
        g.fill(tabX + 14, tabY + 4, tabX + 18, tabY + 6, COL_EMERALD);
        g.fill(tabX + 21, tabY + 4, tabX + 25, tabY + 6,
                UnitMarkerStore.raidPing(currentDim(), currentGameTime()) != null ? COL_BAD : appColor(this.openApp));

        // Inner FieldOS display + gradient wallpaper
        this.scrX = tabX + 8;
        this.scrY = tabY + 9;
        this.scrW = tabletW - 16;
        this.scrH = tabletH - 16;
        g.fill(this.scrX - 1, this.scrY - 1, this.scrX + this.scrW + 1, this.scrY + this.scrH + 1, 0xFF050811);
        renderOsWallpaper(g);

        renderTopHeaderBar(g, mouseX, mouseY);

        this.contentX = this.scrX + 6;
        this.contentY = this.scrY + 22;
        this.contentW = this.scrW - 12;
        this.contentH = this.scrH - 49;

        switch (this.openApp) {
            case SQUAD -> renderSquadApp(g, mouseX, mouseY);
            case FLEET -> renderFleetApp(g, mouseX, mouseY);
            case RADAR -> renderRadarApp(g, mouseX, mouseY);
            case DEPLOY -> renderDeployApp(g, mouseX, mouseY);
            case INTEL -> renderIntelApp(g, mouseX, mouseY);
            case POOLS -> renderPoolsApp(g, mouseX, mouseY);
        }

        renderBottomDock(g, mouseX, mouseY);

        if (this.hoveredUnit != null) {
            renderUnitTooltip(g, this.hoveredUnit, mouseX, mouseY);
        } else if (this.hoveredCatalog != null) {
            String ov = UnitMarkerStore.worldRoleOverrideOf(this.hoveredCatalog.id());
            String effRole = ov != null ? ov : this.hoveredCatalog.autoRole();
            String packName = packDisplayName(this.hoveredCatalog.id());
            List<Component> tip = List.of(
                    Component.literal(this.hoveredCatalog.name()).withStyle(net.minecraft.ChatFormatting.GOLD),
                    Component.literal("Role: " + readableRoleName(effRole) + (ov != null ? " (Override)" : ""))
                            .withStyle(ov != null ? net.minecraft.ChatFormatting.AQUA : net.minecraft.ChatFormatting.GREEN),
                    Component.literal("Pack: " + packName + "  •  ID: " + this.hoveredCatalog.id())
                            .withStyle(net.minecraft.ChatFormatting.GRAY));
            g.renderTooltip(this.font, tip, Optional.empty(), mouseX, mouseY);
        } else if (this.hoveredDepot != null) {
            VehicleMarker occ = depotOccupant(this.hoveredDepot, currentDim());
            List<Component> tip = List.of(
                    Component.literal("Vehicle Depot / Parking Lot")
                            .withStyle(occ != null ? net.minecraft.ChatFormatting.GOLD : net.minecraft.ChatFormatting.GREEN),
                    Component.literal("[" + this.hoveredDepot.getX() + ", " + this.hoveredDepot.getY()
                            + ", " + this.hoveredDepot.getZ() + "]").withStyle(net.minecraft.ChatFormatting.GRAY),
                    Component.literal(occ != null
                            ? "Status: OCCUPIED (" + occ.label() + ")"
                            : "Status: FREE — click to target lot")
                            .withStyle(occ != null ? net.minecraft.ChatFormatting.YELLOW : net.minecraft.ChatFormatting.AQUA));
            g.renderTooltip(this.font, tip, Optional.empty(), mouseX, mouseY);
        }

        super.render(g, mouseX, mouseY, partialTick);
    }

    private void renderOsWallpaper(GuiGraphics g) {
        int activeAccent = appColor(this.openApp);
        int bottomGlow = blendColor(0xFF15294A, activeAccent, 0.14F);
        g.fillGradient(this.scrX, this.scrY, this.scrX + this.scrW, this.scrY + this.scrH,
                0xFF091326, bottomGlow);
        // Subtle geometric OS mesh lines
        for (int gx = this.scrX + 24; gx < this.scrX + this.scrW; gx += 28) {
            g.fill(gx, this.scrY, gx + 1, this.scrY + this.scrH, 0x08FFFFFF);
        }
        for (int gy = this.scrY + 24; gy < this.scrY + this.scrH; gy += 28) {
            g.fill(this.scrX, gy, this.scrX + this.scrW, gy + 1, 0x08FFFFFF);
        }
        // Soft top-edge aurora glow matching active app
        g.fillGradient(this.scrX, this.scrY + 18, this.scrX + this.scrW, this.scrY + 58,
                withAlpha(activeAccent, 0x22), withAlpha(activeAccent, 0x00));
    }

    private void renderTopHeaderBar(GuiGraphics g, int mouseX, int mouseY) {
        int y = this.scrY;
        int accent = appColor(this.openApp);
        g.fill(this.scrX, y, this.scrX + this.scrW, y + 18, 0xE0070E1C);
        g.fill(this.scrX, y + 18, this.scrX + this.scrW, y + 19, withAlpha(accent, 0x99));

        // 2x2 colorful OS window emblem
        int ox = this.scrX + 6;
        int oy = y + 5;
        g.fill(ox, oy, ox + 3, oy + 3, COL_CYAN);
        g.fill(ox + 4, oy, ox + 7, oy + 3, COL_EMERALD);
        g.fill(ox, oy + 4, ox + 3, oy + 7, COL_WARN);
        g.fill(ox + 4, oy + 4, ox + 7, oy + 7, COL_ROSE);

        String brand = "FieldOS";
        int bx = ox + 11;
        g.drawString(this.font, brand, bx, y + 5, COL_TEXT, false);

        // Active app pill badge
        String appName = appTitle(this.openApp);
        int px = bx + this.font.width(brand) + 6;
        int pw = this.font.width(appName) + 10;
        g.fill(px, y + 3, px + pw, y + 15, withAlpha(accent, 0x36));
        g.fill(px, y + 3, px + 2, y + 15, accent);
        g.drawString(this.font, appName, px + 5, y + 5, accent, false);
        int leftEnd = px + pw + 6;

        // Right OS system tray: Close button -> Battery -> Signal -> Units Online -> Day + Clock
        int closeX = this.scrX + this.scrW - 18;
        boolean closeHov = mouseX >= closeX && mouseX < closeX + 13 && mouseY >= y + 3 && mouseY < y + 15;
        g.fill(closeX, y + 3, closeX + 13, y + 15, closeHov ? 0xFFF87171 : 0xFFDC2626);
        g.drawCenteredString(this.font, "x", closeX + 6, y + 5, 0xFFFFFFFF);
        addClick(closeX, y + 3, 13, 12, () -> Minecraft.getInstance().setScreen(null));

        // Mini battery icon
        int batX = closeX - 18;
        g.fill(batX, y + 5, batX + 11, y + 13, COL_BORDER);
        g.fill(batX + 1, y + 6, batX + 10, y + 12, COL_PANEL_DARK);
        g.fill(batX + 11, y + 7, batX + 13, y + 11, COL_SUB);
        g.fill(batX + 2, y + 7, batX + 9, y + 11, COL_OK);

        // 4-bar signal strength meter
        int sigX = batX - 14;
        for (int b = 0; b < 4; b++) {
            int bh = 2 + b * 2;
            g.fill(sigX + b * 3, y + 13 - bh, sigX + b * 3 + 2, y + 13, b < 3 ? COL_EMERALD : COL_CYAN);
        }

        Minecraft mc = Minecraft.getInstance();
        String clock = "";
        if (mc.level != null) {
            long day = mc.level.getDayTime() / 24000L + 1L;
            long t = (mc.level.getDayTime() + 6000L) % 24000L;
            clock = String.format("D%d %02d:%02d", day, t / 1000, (t % 1000) * 60 / 1000);
        }
        int clockW = this.font.width(clock);
        int clockX = sigX - 7 - clockW;
        g.drawString(this.font, clock, clockX, y + 5, COL_SUB, false);

        int ownCount = ownedUnits().size();
        String uBadge = ownCount + " ON";
        int ubW = this.font.width(uBadge) + 8;
        int ubX = clockX - 6 - ubW;
        int rightStart = clockX;
        if (ubX >= leftEnd + 4) {
            g.fill(ubX, y + 3, ubX + ubW, y + 15, 0xFF13243B);
            g.fill(ubX, y + 14, ubX + ubW, y + 15, COL_EMERALD);
            g.drawCenteredString(this.font, uBadge, ubX + ubW / 2, y + 5, COL_EMERALD);
            rightStart = ubX;
        }

        if (Util.getMillis() < this.feedbackUntilMs && !this.feedbackText.isEmpty()) {
            int maxFw = Math.max(32, rightStart - leftEnd - 8);
            String clipped = this.font.plainSubstrByWidth(this.feedbackText, maxFw);
            int fw = this.font.width(clipped) + 8;
            int fx = rightStart - 6 - fw;
            if (fx >= leftEnd + 2) {
                g.fill(fx, y + 3, fx + fw, y + 15, 0xEE0D192E);
                g.fill(fx, y + 14, fx + fw, y + 15, this.feedbackColor);
                g.drawString(this.font, clipped, fx + 4, y + 5, this.feedbackColor, false);
            }
        }
    }

    private void renderBottomDock(GuiGraphics g, int mouseX, int mouseY) {
        boolean sbwLoaded = com.poseidon.sem_classsystem.compat.sbw.SbwCompat.isLoaded();
        List<App> visibleApps = new ArrayList<>(6);
        for (App app : App.values()) {
            if ((app == App.POOLS || app == App.FLEET) && !sbwLoaded) continue;
            visibleApps.add(app);
        }
        int count = visibleApps.size();
        int tileW = Math.min(72, Math.max(52, (this.scrW - 36) / Math.max(1, count)));
        int gap = 4;
        int dockInnerW = count * tileW + (count - 1) * gap;
        int dockW = dockInnerW + 14;
        int dockH = 22;
        int dockX = this.scrX + (this.scrW - dockW) / 2;
        int dockY = this.scrY + this.scrH - dockH - 2;

        // Dock shadow + frosted glass pill capsule
        g.fill(dockX + 2, dockY + 2, dockX + dockW + 2, dockY + dockH + 2, 0x66000000);
        g.fill(dockX + 1, dockY, dockX + dockW - 1, dockY + dockH, 0xD80A1222);
        g.fill(dockX, dockY + 1, dockX + dockW, dockY + dockH - 1, 0xD80A1222);
        g.fill(dockX + 2, dockY, dockX + dockW - 2, dockY + 1, 0x44FFFFFF);
        g.fill(dockX + 2, dockY + dockH - 1, dockX + dockW - 2, dockY + dockH, 0x55263859);

        int bx = dockX + 7;
        for (App app : visibleApps) {
            boolean active = this.openApp == app;
            boolean hover = mouseX >= bx && mouseX < bx + tileW && mouseY >= dockY + 2 && mouseY < dockY + dockH - 2;
            int col = appColor(app);
            int bg = active ? withAlpha(col, 0x42) : (hover ? withAlpha(col, 0x24) : 0x4416233B);
            g.fill(bx, dockY + 2, bx + tileW, dockY + dockH - 2, bg);
            if (active) {
                g.fill(bx + 2, dockY + dockH - 3, bx + tileW - 2, dockY + dockH - 1, col);
            } else if (hover) {
                g.fill(bx + 2, dockY + dockH - 3, bx + tileW - 2, dockY + dockH - 2, withAlpha(col, 0x99));
            }
            String lbl = appTitle(app);
            int textW = this.font.width(lbl);
            int totalW = 10 + textW;
            int startX = bx + (tileW - totalW) / 2;
            drawAppIcon(g, app, startX, dockY + 7, active || hover ? col : withAlpha(col, 0xBB));
            g.drawString(this.font, lbl, startX + 11, dockY + 7,
                    active ? 0xFFFFFFFF : (hover ? COL_TEXT : COL_SUB), false);
            addClick(bx, dockY + 2, tileW, dockH - 4, () -> switchApp(app));
            bx += tileW + gap;
        }
    }

    private static int appColor(App app) {
        return switch (app) {
            case SQUAD -> COL_EMERALD;
            case FLEET -> 0xFF38BDF8;
            case RADAR -> COL_CYAN;
            case DEPLOY -> COL_WARN;
            case INTEL -> COL_VIOLET;
            case POOLS -> COL_ROSE;
        };
    }

    private static String appTitle(App app) {
        return switch (app) {
            case SQUAD -> "SQUAD";
            case FLEET -> "FLEET";
            case RADAR -> "RADAR";
            case DEPLOY -> "DEPLOY";
            case INTEL -> "INTEL";
            case POOLS -> "POOLS";
        };
    }

    private static void drawAppIcon(GuiGraphics g, App app, int x, int y, int c) {
        switch (app) {
            case SQUAD -> {
                g.fill(x + 1, y + 1, x + 4, y + 3, c);
                g.fill(x, y + 4, x + 5, y + 7, c);
                g.fill(x + 5, y + 2, x + 7, y + 4, withAlpha(c, 0xBB));
                g.fill(x + 5, y + 5, x + 8, y + 7, withAlpha(c, 0xBB));
            }
            case FLEET -> {
                g.fill(x + 1, y + 2, x + 7, y + 5, c);
                g.fill(x + 3, y + 1, x + 5, y + 2, c);
                g.fill(x + 5, y + 2, x + 8, y + 3, 0xFFFFFFFF);
                g.fill(x + 1, y + 5, x + 7, y + 7, withAlpha(c, 0xAA));
            }
            case RADAR -> {
                g.fill(x + 2, y, x + 6, y + 1, c);
                g.fill(x + 2, y + 7, x + 6, y + 8, c);
                g.fill(x, y + 2, x + 1, y + 6, c);
                g.fill(x + 7, y + 2, x + 8, y + 6, c);
                g.fill(x + 3, y + 3, x + 5, y + 5, 0xFFFFFFFF);
            }
            case DEPLOY -> {
                g.fill(x + 2, y, x + 6, y + 4, c);
                g.fill(x + 3, y + 1, x + 5, y + 3, 0xFFFFFFFF);
                g.fill(x + 3, y + 4, x + 5, y + 6, c);
                g.fill(x + 2, y + 7, x + 6, y + 8, withAlpha(c, 0x99));
            }
            case INTEL -> {
                g.fill(x + 1, y + 5, x + 2, y + 7, c);
                g.fill(x + 3, y + 3, x + 5, y + 7, c);
                g.fill(x + 6, y + 1, x + 7, y + 7, c);
            }
            case POOLS -> {
                g.fill(x, y + 3, x + 8, y + 6, c);
                g.fill(x + 2, y + 1, x + 6, y + 3, c);
                g.fill(x + 5, y + 1, x + 8, y + 2, 0xFFFFFFFF);
                g.fill(x + 1, y + 6, x + 3, y + 7, withAlpha(c, 0xAA));
                g.fill(x + 5, y + 6, x + 7, y + 7, withAlpha(c, 0xAA));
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
        int searchW = Math.min(118, Math.max(62, lw / 4));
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
        String[] fLabels = lw < 360
                ? new String[]{"ALL", "CRIT", "NEED", "MAGE", "DUTY", "FLW"}
                : new String[]{"ALL", "CRIT", "NEEDS", "MAGES", "DUTY", "FOLLOW"};
        FilterMode[] fModes = FilterMode.values();
        for (int i = 0; i < fModes.length; i++) {
            final FilterMode fm = fModes[i];
            int pw = this.font.width(fLabels[i]) + 7;
            if (fx + pw > lx + lw) {
                break;
            }
            boolean fAct = this.filterMode == fm;
            boolean fHov = mouseX >= fx && mouseX < fx + pw && mouseY >= ly && mouseY < ly + 14;
            int fBg = fAct
                    ? (fm == FilterMode.CRIT ? 0xFF7F1D1D
                            : (fm == FilterMode.NEEDS ? 0xFF78350F
                            : (fm == FilterMode.MAGE ? 0xFF0E7490 : 0xFF1D4ED8)))
                    : (fHov ? COL_HOVER : COL_PANEL);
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

        // 1a. Brigade & Squad Hierarchy Filter Strip
        ly = renderSquadHierarchyBar(g, mouseX, mouseY, lx, ly, lw);

        // 1b. Needs Summary Bar (only shown when [needs].enabled telemetry is active)
        ly = renderNeedsSummaryBar(g, mouseX, mouseY, lx, ly, lw);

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
                } else if (m.squadColor() != 0) {
                    g.fill(lx, ry, lx + 2, ry + ROW_H - 1, 0xFF000000 | m.squadColor());
                }

                // Checkbox
                g.fill(colCheck, ry + 4, colCheck + 8, ry + 12, sel ? COL_ACCENT : COL_BORDER);
                g.fill(colCheck + 1, ry + 5, colCheck + 7, ry + 11, sel ? 0xFF3E3216 : COL_PANEL_DARK);
                if (sel) {
                    g.fill(colCheck + 2, ry + 6, colCheck + 6, ry + 10, COL_ACCENT_HI);
                }

                // Leader star + Mage / Urgent-Needs prefix + Callsign
                ClientTanyaState.Entry ts = ClientTanyaState.get(m.entityId());
                String prefix = m.squadLeader() ? "\u2605 " : "";
                if (ts != null && ts.flying) prefix += "[AIR] ";
                if (m.hunger() >= 0 && compact) {
                    if (m.hunger() <= 0) prefix += "[STRV] ";
                    else if (m.morale() < 30) prefix += "[SHK] ";
                }
                String name = prefix
                        + (m.rankTitle().isEmpty() ? "" : m.rankTitle() + " ")
                        + (m.name().isEmpty() ? "Unit #" + m.entityId() : m.name());
                int nameCol = sel ? COL_ACCENT_HI : (m.squadLeader() ? 0xFFFACC15 : COL_TEXT);
                g.drawString(this.font, this.font.plainSubstrByWidth(name, wName - 2),
                        colName, ry + 4, nameCol, false);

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

        // 4. Right-hand Unit Telemetry OR Brigade/Squad Org Manager
        if (showDetail) {
            if (this.squadOrgMode) {
                renderSquadOrgPanel(g, mouseX, mouseY, lx + lw + 6, this.contentY, detailW, this.contentH - bottomBarH - 3);
            } else {
                renderSquadInspector(g, mouseX, mouseY, lx + lw + 6, this.contentY, detailW, this.contentH - bottomBarH - 3, units);
            }
        }

        // 5. Bottom Sticky Order Bar
        renderOrderBar(g, mouseX, mouseY, units);
    }

    private int renderSquadHierarchyBar(GuiGraphics g, int mouseX, int mouseY, int x, int y, int w) {
        int curX = x;
        int endX = x + w;
        int orgW = this.font.width("ORG") + 8;
        drawActionBtn(g, mouseX, mouseY, curX, y, orgW, 13, "ORG",
                this.squadOrgMode ? 0xFF065F46 : 0xFF1A263C,
                this.squadOrgMode ? 0xFF3BF59C : COL_CYAN, () -> {
                    this.squadOrgMode = !this.squadOrgMode;
                    this.orgInputFocused = false;
                });
        curX += orgW + 3;

        boolean anyFilter = !this.brigadeFilterId.isEmpty() || !this.squadFilterId.isEmpty();
        int allW = this.font.width("ALL") + 6;
        drawActionBtn(g, mouseX, mouseY, curX, y, allW, 13, "ALL",
                !anyFilter ? 0xFF1D4ED8 : COL_PANEL, !anyFilter ? 0xFFFFFFFF : COL_SUB, () -> {
                    this.brigadeFilterId = "";
                    this.squadFilterId = "";
                    this.scroll = 0;
                });
        curX += allW + 3;

        for (var b : UnitMarkerStore.brigades()) {
            String label = "\u2605" + b.name();
            int bw = Math.min(78, this.font.width(label) + 8);
            if (curX + bw > endX - 36) break;
            boolean act = b.id().equals(this.brigadeFilterId);
            int accent = 0xFF000000 | (b.colorRgb() != 0 ? b.colorRgb() : 0x3BF59C);
            drawActionBtn(g, mouseX, mouseY, curX, y, bw, 13,
                    this.font.plainSubstrByWidth(label, bw - 4),
                    act ? 0xFF1E3A5F : COL_PANEL_ALT, act ? 0xFFFFFFFF : accent, () -> {
                        if (b.id().equals(this.brigadeFilterId)) {
                            this.brigadeFilterId = "";
                        } else {
                            this.brigadeFilterId = b.id();
                            this.squadFilterId = "";
                        }
                        this.scroll = 0;
                    });
            g.fill(curX, y, curX + 2, y + 13, accent);
            curX += bw + 2;
        }

        for (var s : UnitMarkerStore.squads()) {
            int sw = Math.min(62, this.font.width(s.name()) + 8);
            if (curX + sw > endX - 36) break;
            boolean act = s.id().equals(this.squadFilterId);
            int accent = 0xFF000000 | (s.colorRgb() != 0 ? s.colorRgb() : 0x38BDF8);
            drawActionBtn(g, mouseX, mouseY, curX, y, sw, 13,
                    this.font.plainSubstrByWidth(s.name(), sw - 4),
                    act ? 0xFF164E63 : COL_PANEL, act ? 0xFFFFFFFF : accent, () -> {
                        if (s.id().equals(this.squadFilterId)) {
                            this.squadFilterId = "";
                        } else {
                            this.squadFilterId = s.id();
                            this.brigadeFilterId = "";
                        }
                        this.scroll = 0;
                    });
            g.fill(curX, y, curX + 2, y + 13, accent);
            curX += sw + 2;
        }

        if (anyFilter) {
            int selW = 32;
            drawActionBtn(g, mouseX, mouseY, endX - selW, y, selW, 13, "SEL", 0xFF164E63, COL_ACCENT_HI, () -> {
                int n = !this.squadFilterId.isEmpty()
                        ? UnitMarkerStore.selectSquad(this.squadFilterId, false)
                        : UnitMarkerStore.selectBrigade(this.brigadeFilterId, false);
                showFeedback("Selected " + n + " unit(s)", COL_ACCENT_HI);
            });
        }
        return y + 16;
    }

    private void renderSquadOrgPanel(GuiGraphics g, int mouseX, int mouseY, int x, int y, int w, int h) {
        drawPanelFrame(g, x, y, w, h, "BRIGADE & SQUAD ORG");
        this.orgInputRect = null;
        int px = x + 6;
        int pw = w - 12;
        int py = y + 17;

        drawActionBtn(g, mouseX, mouseY, x + w - 58, y + 2, 54, 11, "TELEMETRY", 0xFF1A2D4A, COL_CYAN,
                () -> { this.squadOrgMode = false; this.orgInputFocused = false; });

        boolean inHov = mouseX >= px && mouseX < px + pw && mouseY >= py && mouseY < py + 14;
        g.fill(px, py, px + pw, py + 14, COL_PANEL_DARK);
        g.fill(px, py + 13, px + pw, py + 14,
                this.orgInputFocused ? COL_ACCENT_HI : (inHov ? COL_ACCENT : COL_BORDER));
        String disp = this.orgNameInput.isEmpty()
                ? (this.orgInputFocused ? "|" : "Name (blank = auto)...")
                : this.font.plainSubstrByWidth(this.orgNameInput, pw - 8) + (this.orgInputFocused ? "|" : "");
        g.drawString(this.font, disp, px + 3, py + 3,
                this.orgNameInput.isEmpty() && !this.orgInputFocused ? COL_MUTED : COL_TEXT, false);
        this.orgInputRect = new int[]{px, py, pw, 14};
        py += 17;

        int halfW = (pw - 4) / 2;
        int[] selIds = UnitMarkerStore.selectedUnitIds().stream().mapToInt(Integer::intValue).toArray();
        drawActionBtn(g, mouseX, mouseY, px, py, halfW, 14, "+ BRIGADE", 0xFF1E3A5F, COL_ACCENT_HI, () -> {
            SemcsNetwork.CHANNEL.sendToServer(new com.poseidon.sem_classsystem.network.PacketSquadAction(
                    com.poseidon.sem_classsystem.network.PacketSquadAction.Action.CREATE_BRIGADE,
                    this.orgNameInput, "", 0, new int[0]));
            this.orgNameInput = "";
            this.orgInputFocused = false;
            UiSounds.confirm();
        });
        drawActionBtn(g, mouseX, mouseY, px + halfW + 4, py, halfW, 14,
                selIds.length > 0 ? "+ SQUAD (" + selIds.length + ")" : "+ SQUAD",
                0xFF065F46, 0xFF3BF59C, () -> {
                    SemcsNetwork.CHANNEL.sendToServer(new com.poseidon.sem_classsystem.network.PacketSquadAction(
                            com.poseidon.sem_classsystem.network.PacketSquadAction.Action.CREATE_SQUAD,
                            this.orgNameInput, this.brigadeFilterId, 0, selIds));
                    this.orgNameInput = "";
                    this.orgInputFocused = false;
                    UiSounds.confirm();
                });
        py += 18;

        this.orgTop = py;
        this.orgH = Math.max(20, y + h - py - 22);
        var brigs = UnitMarkerStore.brigades();
        var sqs = UnitMarkerStore.squads();
        int rowH = 16;
        int totalPx = 12 + Math.max(1, brigs.size()) * rowH + 14 + Math.max(1, sqs.size()) * rowH;
        this.maxOrgScroll = Math.max(0, totalPx - this.orgH);
        this.orgScroll = Mth.clamp(this.orgScroll, 0, this.maxOrgScroll);

        g.fill(px, this.orgTop, px + pw, this.orgTop + this.orgH, COL_PANEL_DARK);
        g.enableScissor(px, this.orgTop, px + pw - 4, this.orgTop + this.orgH);
        int cy = this.orgTop - this.orgScroll;

        g.drawString(this.font, "BRIGADES (" + brigs.size() + ")", px + 2, cy + 2, COL_ACCENT, false);
        cy += 12;
        if (brigs.isEmpty()) {
            g.drawString(this.font, "None yet - click + BRIGADE", px + 4, cy + 3, COL_MUTED, false);
            cy += rowH;
        } else {
            for (var b : brigs) {
                if (cy + rowH > this.orgTop && cy < this.orgTop + this.orgH) {
                    int col = 0xFF000000 | (b.colorRgb() != 0 ? b.colorRgb() : 0x3BF59C);
                    g.fill(px + 1, cy, px + pw - 5, cy + rowH - 1, COL_PANEL_ALT);
                    g.fill(px + 2, cy + 2, px + 10, cy + rowH - 3, col);
                    addClick(px + 2, cy + 2, 8, rowH - 5, () -> SemcsNetwork.CHANNEL.sendToServer(
                            new com.poseidon.sem_classsystem.network.PacketSquadAction(
                                    com.poseidon.sem_classsystem.network.PacketSquadAction.Action.CYCLE_BRIGADE_COLOR,
                                    b.id(), "", 0, new int[0])));
                    int rx = px + pw - 6;
                    drawActionBtn(g, mouseX, mouseY, rx - 13, cy + 1, 13, 13, "X", 0xFF4C1D24, COL_BAD, () ->
                            SemcsNetwork.CHANNEL.sendToServer(new com.poseidon.sem_classsystem.network.PacketSquadAction(
                                    com.poseidon.sem_classsystem.network.PacketSquadAction.Action.DELETE_BRIGADE,
                                    b.id(), "", 0, new int[0])));
                    drawActionBtn(g, mouseX, mouseY, rx - 37, cy + 1, 22, 13, "SEL", 0xFF164E63, COL_CYAN, () -> {
                        int n = UnitMarkerStore.selectBrigade(b.id(), false);
                        showFeedback("Selected " + b.name() + " (" + n + ")", COL_CYAN);
                    });
                    String label = this.font.plainSubstrByWidth(b.name(), Math.max(24, pw - 54));
                    g.drawString(this.font, label, px + 13, cy + 4, COL_TEXT, false);
                }
                cy += rowH;
            }
        }

        cy += 2;
        g.drawString(this.font, "SQUADS (" + sqs.size() + ")", px + 2, cy + 2, COL_CYAN, false);
        cy += 12;
        if (sqs.isEmpty()) {
            g.drawString(this.font, "Select units -> click + SQUAD", px + 4, cy + 3, COL_MUTED, false);
            cy += rowH;
        } else {
            for (var s : sqs) {
                if (cy + rowH > this.orgTop && cy < this.orgTop + this.orgH) {
                    int col = 0xFF000000 | (s.colorRgb() != 0 ? s.colorRgb() : 0x38BDF8);
                    g.fill(px + 1, cy, px + pw - 5, cy + rowH - 1, COL_PANEL);
                    g.fill(px + 2, cy + 2, px + 10, cy + rowH - 3, col);
                    addClick(px + 2, cy + 2, 8, rowH - 5, () -> SemcsNetwork.CHANNEL.sendToServer(
                            new com.poseidon.sem_classsystem.network.PacketSquadAction(
                                    com.poseidon.sem_classsystem.network.PacketSquadAction.Action.CYCLE_SQUAD_COLOR,
                                    s.id(), "", 0, new int[0])));
                    int rx = px + pw - 6;
                    drawActionBtn(g, mouseX, mouseY, rx - 13, cy + 1, 13, 13, "X", 0xFF4C1D24, COL_BAD, () ->
                            SemcsNetwork.CHANNEL.sendToServer(new com.poseidon.sem_classsystem.network.PacketSquadAction(
                                    com.poseidon.sem_classsystem.network.PacketSquadAction.Action.DELETE_SQUAD,
                                    s.id(), "", 0, new int[0])));
                    drawActionBtn(g, mouseX, mouseY, rx - 35, cy + 1, 20, 13, "SEL", 0xFF164E63, COL_CYAN, () -> {
                        int n = UnitMarkerStore.selectSquad(s.id(), false);
                        showFeedback("Selected [" + s.name() + "] (" + n + ")", COL_CYAN);
                    });
                    drawActionBtn(g, mouseX, mouseY, rx - 59, cy + 1, 22, 13, "ADD", 0xFF14532D, COL_OK, () -> {
                        int[] curSel = UnitMarkerStore.selectedUnitIds().stream().mapToInt(Integer::intValue).toArray();
                        if (curSel.length == 0) {
                            showFeedback("Select unit(s) first", COL_WARN);
                            return;
                        }
                        SemcsNetwork.CHANNEL.sendToServer(new com.poseidon.sem_classsystem.network.PacketSquadAction(
                                com.poseidon.sem_classsystem.network.PacketSquadAction.Action.ASSIGN_UNITS_TO_SQUAD,
                                s.id(), "", 0, curSel));
                        UiSounds.confirm();
                    });
                    drawActionBtn(g, mouseX, mouseY, rx - 85, cy + 1, 24, 13, "BRG", 0xFF2E2A4A, COL_ACCENT_HI, () ->
                            SemcsNetwork.CHANNEL.sendToServer(new com.poseidon.sem_classsystem.network.PacketSquadAction(
                                    com.poseidon.sem_classsystem.network.PacketSquadAction.Action.CYCLE_SQUAD_BRIGADE,
                                    s.id(), "", 0, new int[0])));
                    String brgShort = s.brigadeId().isEmpty() ? "" : " [" + s.brigadeId().substring(0, Math.min(3, s.brigadeId().length())) + "]";
                    String sLabel = this.font.plainSubstrByWidth(s.name() + brgShort, Math.max(20, pw - 102));
                    g.drawString(this.font, sLabel, px + 13, cy + 4, COL_TEXT, false);
                }
                cy += rowH;
            }
        }
        g.disableScissor();
        renderScrollbar(g, px + pw - 3, this.orgTop, this.orgH, totalPx, this.orgScroll);

        int by = y + h - 18;
        drawActionBtn(g, mouseX, mouseY, px, by, pw, 14,
                selIds.length > 0 ? "REMOVE SELECTED FROM SQUAD (" + selIds.length + ")" : "SELECT UNITS TO ASSIGN / REMOVE",
                0xFF2D1E28, COL_WARN, () -> {
                    if (selIds.length == 0) return;
                    SemcsNetwork.CHANNEL.sendToServer(new com.poseidon.sem_classsystem.network.PacketSquadAction(
                            com.poseidon.sem_classsystem.network.PacketSquadAction.Action.ASSIGN_UNITS_TO_SQUAD,
                            "", "", 0, selIds));
                    UiSounds.confirm();
                });
    }

    private void renderSquadInspector(GuiGraphics g, int mouseX, int mouseY,
                                      int x, int y, int w, int h, List<UnitMarker> visible) {
        drawPanelFrame(g, x, y, w, h, "UNIT TELEMETRY");
        drawActionBtn(g, mouseX, mouseY, x + w - 42, y + 2, 38, 11, "ORG", 0xFF1A2D4A, COL_CYAN,
                () -> { this.squadOrgMode = true; this.orgInputFocused = false; });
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
        String full = (target.squadLeader() ? "\u2605 " : "")
                + (target.rankTitle().isEmpty() ? "" : target.rankTitle() + " ")
                + (target.name().isEmpty() ? "Unit #" + target.entityId() : target.name());
        g.drawString(this.font, this.font.plainSubstrByWidth(full, pw - 8), px + 6, py + 1,
                target.squadLeader() ? 0xFFFACC15 : COL_ACCENT_HI, false);
        String sqTag = target.squad().isEmpty() ? ""
                : ("  [" + (target.brigade().isEmpty() ? "" : target.brigade() + "/") + target.squad() + "]");
        String sub = classLabel(target)
                + sqTag
                + (target.sbwBadge().isEmpty() ? "" : "  [" + target.sbwBadge() + "]")
                + "  •  " + statusLabel(target);
        g.drawString(this.font, this.font.plainSubstrByWidth(sub, pw - 8), px + 6, py + 12, COL_SUB, false);
        py += 25;

        if (!target.squad().isEmpty()) {
            int half = (pw - 4) / 2;
            drawActionBtn(g, mouseX, mouseY, px, py, half, 13,
                    target.squadLeader() ? "\u2605 LEADER" : "MAKE LEADER",
                    target.squadLeader() ? 0xFF523E10 : 0xFF1F2B3D,
                    target.squadLeader() ? 0xFFFACC15 : COL_ACCENT_HI, () -> {
                        SemcsNetwork.CHANNEL.sendToServer(new com.poseidon.sem_classsystem.network.PacketSquadAction(
                                com.poseidon.sem_classsystem.network.PacketSquadAction.Action.PROMOTE_LEADER,
                                target.squad(), "", 0, new int[]{target.entityId()}));
                        UiSounds.confirm();
                    });
            drawActionBtn(g, mouseX, mouseY, px + half + 4, py, half, 13, "SEL SQUAD", 0xFF164E63, COL_CYAN, () -> {
                int n = UnitMarkerStore.selectSquad(target.squad(), false);
                showFeedback("Selected [" + target.squad() + "] (" + n + ")", COL_CYAN);
            });
            py += 16;
        }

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

        // Reserve bottom space for quick action buttons so they NEVER disappear on compact screens
        boolean sbwLoaded = com.poseidon.sem_classsystem.compat.sbw.SbwCompat.isLoaded();
        boolean inspectorInVeh = sbwLoaded && isVehicleBadge(target.sbwBadge());
        int actY = y + h - (inspectorInVeh ? 79 : (sbwLoaded ? 60 : 40));

        // Needs bars if enabled and space allows above action buttons
        if (target.hunger() >= 0 && py + 40 <= actY) {
            int fCol = target.hunger() <= 2 ? COL_BAD : (target.hunger() <= 6 ? COL_WARN : COL_ACCENT);
            int eCol = target.energy() <= 1 ? COL_BAD : (target.energy() <= 3 ? COL_WARN : COL_CYAN);
            int mCol = target.morale() < 30 ? COL_BAD : (target.morale() < 55 ? COL_WARN
                    : (target.morale() >= 85 ? 0xFF55FFEE : COL_OK));
            String morlTag = target.morale() + "%" + (target.morale() >= 85 ? " (+AIM)" : "");
            drawLabeledBar(g, px, py, pw, "FOOD", target.hunger() + "/20", target.hunger() / 20.0F, fCol);
            py += 13;
            drawLabeledBar(g, px, py, pw, "ENGY", target.energy() + "/20", target.energy() / 20.0F, eCol);
            py += 13;
            drawLabeledBar(g, px, py, pw, "MORL", morlTag, target.morale() / 100.0F, mCol);
            py += 14;
        }

        // Type-95 Aerial Mage telemetry if present and space allows
        ClientTanyaState.Entry ts = ClientTanyaState.get(target.entityId());
        if (ts != null && py + 14 <= actY) {
            float manaFrac = (float) ts.manaTicks / Math.max(1, ts.maxManaTicks);
            String stateTag = ts.flying ? "FLYING" : (ts.barrierActive ? "BARRIER ON" : "MAGE READY");
            drawLabeledBar(g, px, py, pw, "MANA", stateTag + " " + Math.round(manaFrac * 100) + "%",
                    manaFrac, COL_CYAN);
            py += 15;
        }

        // Quick unit/squad action buttons anchored at bottom of inspector
        if (actY >= y + 20) {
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
            drawActionBtn(g, mouseX, mouseY, px, actY + 19, btnW, 16, "GUARD HERE", 0xFF232C19, COL_OK, () -> {
                SemcsNetwork.CHANNEL.sendToServer(new PacketAssignDuty(targetIds, dim, chunkX, chunkZ, PacketAssignDuty.MODE_GUARD));
                UiSounds.confirm();
                showFeedback("Assigned Guard [" + chunkX + "," + chunkZ + "]", COL_OK);
            });
            boolean canFlyPatrol = isMageClass(target)
                    || "HELI".equals(target.sbwBadge())
                    || "PLANE".equals(target.sbwBadge());
            drawActionBtn(g, mouseX, mouseY, px + btnW + 4, actY + 19, btnW, 16,
                    canFlyPatrol ? "FLY PATROL" : "PATROL HERE",
                    canFlyPatrol ? 0xFF183642 : 0xFF232C19,
                    canFlyPatrol ? COL_CYAN : COL_ACCENT, () -> {
                        int mode = canFlyPatrol ? PacketAssignDuty.MODE_FLY_PATROL : PacketAssignDuty.MODE_PATROL;
                        SemcsNetwork.CHANNEL.sendToServer(new PacketAssignDuty(targetIds, dim, chunkX, chunkZ, mode));
                        UiSounds.confirm();
                        showFeedback((canFlyPatrol ? "Fly Patrol" : "Patrol") + " [" + chunkX + "," + chunkZ + "]", COL_OK);
                    });

            if (sbwLoaded) {
                int[] rawIds = targetIds.stream().mapToInt(Integer::intValue).toArray();
                BlockPos unitPos = BlockPos.containing(target.x(), target.y(), target.z());
                boolean isHeli = "HELI".equals(target.sbwBadge());
                boolean isPlane = "PLANE".equals(target.sbwBadge());
                boolean inVeh = isVehicleBadge(target.sbwBadge()) || "MORTAR".equals(target.sbwBadge());
                boolean isDrone = "DRONE".equals(target.sbwBadge());
                int sbwRowY = actY + 38;
                if (inspectorInVeh) {
                    int pW = (pw - 9) / 4;
                    drawActionBtn(g, mouseX, mouseY, px, sbwRowY, pW, 16,
                            "HOLD", 0xFF282B36, COL_TEXT, () -> {
                                SemcsNetwork.CHANNEL.sendToServer(
                                        new PacketSbwOrder(PacketSbwOrder.Action.PRESET_HOLD, rawIds, unitPos, -1));
                                UiSounds.confirm();
                                showFeedback("Preset: HOLD position", COL_OK);
                            });
                    drawActionBtn(g, mouseX, mouseY, px + pW + 3, sbwRowY, pW, 16,
                            "ESCORT", 0xFF1A3444, COL_CYAN, () -> {
                                SemcsNetwork.CHANNEL.sendToServer(
                                        new PacketSbwOrder(PacketSbwOrder.Action.PRESET_ESCORT, rawIds, unitPos, -1));
                                UiSounds.confirm();
                                showFeedback("Preset: ESCORT commander", COL_CYAN);
                            });
                    drawActionBtn(g, mouseX, mouseY, px + (pW + 3) * 2, sbwRowY, pW, 16,
                            "PATROL", 0xFF1F3622, COL_OK, () -> {
                                SemcsNetwork.CHANNEL.sendToServer(
                                        new PacketSbwOrder(PacketSbwOrder.Action.PRESET_PATROL, rawIds, unitPos, -1));
                                UiSounds.confirm();
                                showFeedback("Preset: PATROL area", COL_OK);
                            });
                    drawActionBtn(g, mouseX, mouseY, px + (pW + 3) * 3, sbwRowY, pW, 16,
                            "RTB", 0xFF3A2A16, COL_ACCENT_HI, () -> {
                                SemcsNetwork.CHANNEL.sendToServer(
                                        new PacketSbwOrder(PacketSbwOrder.Action.PRESET_RTB, rawIds, unitPos, -1));
                                UiSounds.confirm();
                                showFeedback("Preset: RTB to Depot", COL_ACCENT_HI);
                            });
                    sbwRowY += 19;
                }
                if (isHeli) {
                    int btnW4 = (pw - 9) / 4;
                    drawActionBtn(g, mouseX, mouseY, px, sbwRowY, btnW4, 16,
                            "LAND", 0xFF1E3240, COL_CYAN, () -> {
                                SemcsNetwork.CHANNEL.sendToServer(
                                        new PacketSbwOrder(PacketSbwOrder.Action.HELI_LAND_HERE, rawIds, unitPos, -1));
                                UiSounds.confirm();
                                showFeedback("Landing helicopter below", COL_OK);
                            });
                    drawActionBtn(g, mouseX, mouseY, px + btnW4 + 3, sbwRowY, btnW4, 16,
                            "EXFIL", 0xFF183834, 0xFF55FFEE, () -> {
                                SemcsNetwork.CHANNEL.sendToServer(
                                        new PacketSbwOrder(PacketSbwOrder.Action.HELI_EXFIL, rawIds, null, -1));
                                UiSounds.confirm();
                                showFeedback("Helicopter exfil & squad recall", COL_CYAN);
                            });
                    drawActionBtn(g, mouseX, mouseY, px + (btnW4 + 3) * 2, sbwRowY, btnW4, 16,
                            "DEPOT", 0xFF232C19, COL_OK, () -> {
                                SemcsNetwork.CHANNEL.sendToServer(
                                        new PacketSbwOrder(PacketSbwOrder.Action.PARK_AT_DEPOT, rawIds, unitPos, -1));
                                UiSounds.confirm();
                                showFeedback("Landing & resupplying at Depot", COL_OK);
                            });
                    drawActionBtn(g, mouseX, mouseY, px + (btnW4 + 3) * 3, sbwRowY, btnW4, 16,
                            "OUT", 0xFF2B261C, COL_ACCENT_HI, () -> {
                                SemcsNetwork.CHANNEL.sendToServer(
                                        new PacketSbwOrder(PacketSbwOrder.Action.DISMOUNT_VEHICLE, rawIds, unitPos, -1));
                                UiSounds.confirm();
                                showFeedback("Dismount order sent", COL_OK);
                            });
                } else if (isPlane) {
                    int btnW4 = (pw - 9) / 4;
                    drawActionBtn(g, mouseX, mouseY, px, sbwRowY, btnW4, 16,
                            "LAND", 0xFF1E3240, COL_CYAN, () -> {
                                SemcsNetwork.CHANNEL.sendToServer(
                                        new PacketSbwOrder(PacketSbwOrder.Action.HELI_LAND_HERE, rawIds, unitPos, -1));
                                UiSounds.confirm();
                                showFeedback("Landing aircraft below", COL_OK);
                            });
                    drawActionBtn(g, mouseX, mouseY, px + btnW4 + 3, sbwRowY, btnW4, 16,
                            "LAUNCH", 0xFF261E40, 0xFFA78BFA, () -> {
                                SemcsNetwork.CHANNEL.sendToServer(
                                        new PacketSbwOrder(PacketSbwOrder.Action.HELI_TAKEOFF, rawIds, unitPos, -1));
                                UiSounds.confirm();
                                showFeedback("Aircraft scrambling / launching", COL_CYAN);
                            });
                    drawActionBtn(g, mouseX, mouseY, px + (btnW4 + 3) * 2, sbwRowY, btnW4, 16,
                            "RUNWAY", 0xFF232C19, COL_OK, () -> {
                                SemcsNetwork.CHANNEL.sendToServer(
                                        new PacketSbwOrder(PacketSbwOrder.Action.PARK_AT_DEPOT, rawIds, unitPos, -1));
                                UiSounds.confirm();
                                showFeedback("Returning to Airfield Runway", COL_OK);
                            });
                    drawActionBtn(g, mouseX, mouseY, px + (btnW4 + 3) * 3, sbwRowY, btnW4, 16,
                            "OUT", 0xFF2B261C, COL_ACCENT_HI, () -> {
                                SemcsNetwork.CHANNEL.sendToServer(
                                        new PacketSbwOrder(PacketSbwOrder.Action.DISMOUNT_VEHICLE, rawIds, unitPos, -1));
                                UiSounds.confirm();
                                showFeedback("Dismount order sent", COL_OK);
                            });
                } else {
                    if (isDrone) {
                        drawActionBtn(g, mouseX, mouseY, px, sbwRowY, btnW, 16,
                                "DRONE OPS", 0xFF1A3A4F, COL_CYAN, () -> {
                                    SemcsNetwork.CHANNEL.sendToServer(
                                            new PacketSbwOrder(PacketSbwOrder.Action.OPERATE_DRONE, rawIds, unitPos, -1));
                                    UiSounds.confirm();
                                    showFeedback("Operate drone order sent", COL_OK);
                                });
                        drawActionBtn(g, mouseX, mouseY, px + btnW + 4, sbwRowY, btnW, 16,
                                "RECALL DRONE", 0xFF471F2A, COL_WARN, () -> {
                                    SemcsNetwork.CHANNEL.sendToServer(
                                            new PacketSbwOrder(PacketSbwOrder.Action.CANCEL_FIRE_MISSION, rawIds, unitPos, -1));
                                    UiSounds.confirm();
                                    showFeedback("Drone recalled / stopped", COL_WARN);
                                });
                    } else if (inVeh) {
                        drawActionBtn(g, mouseX, mouseY, px, sbwRowY, btnW, 16,
                                "DISMOUNT", 0xFF471F2A, COL_WARN, () -> {
                                    SemcsNetwork.CHANNEL.sendToServer(
                                            new PacketSbwOrder(PacketSbwOrder.Action.DISMOUNT_VEHICLE, rawIds, unitPos, -1));
                                    UiSounds.confirm();
                                    showFeedback("Dismount order sent", COL_OK);
                                });
                        boolean canStopFire = "MORTAR".equals(target.sbwBadge()) || "ARTY".equals(target.sbwBadge());
                        boolean showParkBtn = "CREW".equals(target.sbwBadge()) || "SPAA".equals(target.sbwBadge());
                        drawActionBtn(g, mouseX, mouseY, px + btnW + 4, sbwRowY, btnW, 16,
                                showParkBtn ? "PARK DEPOT" : (canStopFire ? "STOP FIRE" : "MAN MORTAR"),
                                canStopFire ? 0xFF471F2A : 0xFF1E3828,
                                canStopFire ? COL_WARN : COL_OK, () -> {
                                    var act = showParkBtn ? PacketSbwOrder.Action.PARK_AT_DEPOT
                                            : (canStopFire ? PacketSbwOrder.Action.CANCEL_FIRE_MISSION
                                                    : PacketSbwOrder.Action.MAN_NEAREST_MORTAR);
                                    SemcsNetwork.CHANNEL.sendToServer(new PacketSbwOrder(act, rawIds, unitPos, -1));
                                    UiSounds.confirm();
                                    showFeedback(showParkBtn ? "Parking & resupplying at Depot"
                                            : (canStopFire ? "Cancelled fire mission" : "Man nearest mortar"), COL_OK);
                                });
                    } else {
                        int btnW3 = (pw - 8) / 3;
                        drawActionBtn(g, mouseX, mouseY, px, sbwRowY, btnW3, 16,
                                "BOARD VEH", 0xFF1B3A4B, COL_CYAN, () -> {
                                    SemcsNetwork.CHANNEL.sendToServer(
                                            new PacketSbwOrder(PacketSbwOrder.Action.BOARD_NEAREST_VEHICLE, rawIds, unitPos, -1));
                                    UiSounds.confirm();
                                    showFeedback("Board nearest vehicle", COL_OK);
                                });
                        drawActionBtn(g, mouseX, mouseY, px + btnW3 + 4, sbwRowY, btnW3, 16,
                                "MORTAR", 0xFF1E3828, COL_OK, () -> {
                                    SemcsNetwork.CHANNEL.sendToServer(
                                            new PacketSbwOrder(PacketSbwOrder.Action.MAN_NEAREST_MORTAR, rawIds, unitPos, -1));
                                    UiSounds.confirm();
                                    showFeedback("Man nearest mortar", COL_OK);
                                });
                        drawActionBtn(g, mouseX, mouseY, px + (btnW3 + 4) * 2, sbwRowY, btnW3, 16,
                                "DRONE", 0xFF28244A, COL_ACCENT_HI, () -> {
                                    SemcsNetwork.CHANNEL.sendToServer(
                                            new PacketSbwOrder(PacketSbwOrder.Action.OPERATE_DRONE, rawIds, unitPos, -1));
                                    UiSounds.confirm();
                                    showFeedback("Deploy / operate drone", COL_CYAN);
                                });
                    }
                }
            }
        }
    }

    private static boolean isVehicleBadge(@Nullable String badge) {
        return "HELI".equals(badge)
                || "PLANE".equals(badge)
                || "CREW".equals(badge)
                || "SPAA".equals(badge)
                || "TOW/EMPL".equals(badge)
                || "ARTY".equals(badge);
    }

    private static boolean selectedHasVehicleOrHeliMarker(List<Integer> ids) {
        for (int id : ids) {
            UnitMarker m = UnitMarkerStore.marker(id);
            if (m != null && isVehicleBadge(m.sbwBadge())) {
                return true;
            }
        }
        return false;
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

        // 2b. Plot Vehicle Depot / Parking Lot pads
        if (dim.equals(UnitMarkerStore.depotDimension())) {
            for (BlockPos pad : UnitMarkerStore.depotPads()) {
                int px = this.radarBoxX + (int) Math.round((pad.getX() + 0.5D - originBlockX) * pxPerBlock);
                int py = this.radarBoxY + (int) Math.round((pad.getZ() + 0.5D - originBlockZ) * pxPerBlock);
                if (!inRadar(px, py)) continue;
                boolean selPad = pad.equals(this.selectedRadarDepot);
                boolean occupied = depotOccupant(pad, dim) != null;
                g.fill(px - 4, py - 4, px + 5, py + 5, selPad ? 0xFFFFFFFF : 0xFF0A2412);
                g.fill(px - 3, py - 3, px + 4, py + 4, occupied ? COL_WARN : 0xFF3FD970);
                this.radarDepots.add(new int[]{px, py, pad.getX(), pad.getY(), pad.getZ()});
                if (Math.abs(mouseX - px) <= 4 && Math.abs(mouseY - py) <= 4) {
                    this.hoveredDepot = pad;
                }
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
            boolean isTargetable = m.allegiance() != UnitMarker.Allegiance.OWN;
            boolean sel = isTargetable ? (m.entityId() == this.radarHostileId) : UnitMarkerStore.isSelected(m);
            int dotCol = isHostile ? COL_BAD : (m.allegiance() == UnitMarker.Allegiance.OWN ? classColor(m) : COL_WARN);
            if (sel) {
                g.fill(ux - 4, uy - 4, ux + 5, uy + 5, isTargetable ? 0xFFFF7A6E : COL_ACCENT_HI);
            }
            g.fill(ux - 2, uy - 2, ux + 3, uy + 3, 0xFF000000);
            g.fill(ux - 1, uy - 1, ux + 2, uy + 2, dotCol);
            this.radarDots.add(new int[]{ux, uy, 5, m.entityId(), isTargetable ? 1 : 0});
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
        py += 17;

        if (com.poseidon.sem_classsystem.compat.sbw.SbwCompat.isLoaded()) {
            int approxY = mc.player != null ? (int) Math.round(mc.player.getY()) : 70;
            BlockPos parkTarget = (this.selectedRadarDepot != null
                    && (this.selectedRadarDepot.getX() >> 4) == selChunkX
                    && (this.selectedRadarDepot.getZ() >> 4) == selChunkZ)
                    ? this.selectedRadarDepot
                    : new BlockPos((selChunkX << 4) + 8, approxY, (selChunkZ << 4) + 8);
            drawActionBtn(g, mouseX, mouseY, px, py, btnW, 14, "PARK HERE", 0xFF1F3828, COL_OK, () -> {
                sendParkOrder(idsList, PacketSbwOrder.Action.PARK_AT_POS, parkTarget,
                        "[" + parkTarget.getX() + "," + parkTarget.getZ() + "]");
            });
            drawActionBtn(g, mouseX, mouseY, px + btnW + 4, py, btnW, 14, "PARK LOT", 0xFF193224, COL_ACCENT_HI, () -> {
                sendParkOrder(idsList, PacketSbwOrder.Action.PARK_AT_DEPOT, parkTarget,
                        this.selectedRadarDepot != null
                                ? "Lot [" + parkTarget.getX() + "," + parkTarget.getZ() + "]"
                                : "Nearest Lot");
            });
            py += 17;
            drawActionBtn(g, mouseX, mouseY, px, py, btnW, 14, "BOARD VEH", 0xFF2B261C, COL_ACCENT_HI, () -> {
                if (idsList.isEmpty()) { showFeedback("Select unit(s) first", COL_BAD); return; }
                int[] rawIds = idsList.stream().mapToInt(Integer::intValue).toArray();
                BlockPos targetPos = new BlockPos((selChunkX << 4) + 8, approxY, (selChunkZ << 4) + 8);
                SemcsNetwork.CHANNEL.sendToServer(new PacketSbwOrder(PacketSbwOrder.Action.BOARD_NEAREST_VEHICLE, rawIds, targetPos, -1));
                UiSounds.confirm();
                showFeedback("Board order -> " + rawIds.length + " unit(s)", COL_OK);
            });
            drawActionBtn(g, mouseX, mouseY, px + btnW + 4, py, btnW, 14, "DISMOUNT", 0xFF3A1D1D, COL_WARN, () -> {
                if (idsList.isEmpty()) { showFeedback("Select unit(s) first", COL_BAD); return; }
                int[] rawIds = idsList.stream().mapToInt(Integer::intValue).toArray();
                BlockPos targetPos = new BlockPos((selChunkX << 4) + 8, approxY, (selChunkZ << 4) + 8);
                SemcsNetwork.CHANNEL.sendToServer(new PacketSbwOrder(PacketSbwOrder.Action.DISMOUNT_VEHICLE, rawIds, targetPos, -1));
                UiSounds.confirm();
                showFeedback("Dismount order -> " + rawIds.length + " unit(s)", COL_OK);
            });
            py += 17;
            if (selectedHasVehicleOrHeliMarker(idsList)) {
                int pW = (pw - 6) / 4;
                BlockPos patrolPos = new BlockPos((selChunkX << 4) + 8, approxY, (selChunkZ << 4) + 8);
                drawActionBtn(g, mouseX, mouseY, px, py, pW, 14, "HOLD", 0xFF282B36, COL_TEXT, () ->
                        sendParkOrder(idsList, PacketSbwOrder.Action.PRESET_HOLD, patrolPos, "Hold"));
                drawActionBtn(g, mouseX, mouseY, px + pW + 2, py, pW, 14, "ESCT", 0xFF1A3444, COL_CYAN, () ->
                        sendParkOrder(idsList, PacketSbwOrder.Action.PRESET_ESCORT, patrolPos, "Escort"));
                drawActionBtn(g, mouseX, mouseY, px + (pW + 2) * 2, py, pW, 14, "PTRL", 0xFF1F3622, COL_OK, () ->
                        sendParkOrder(idsList, PacketSbwOrder.Action.PRESET_PATROL, patrolPos,
                                "Patrol [" + selChunkX + "," + selChunkZ + "]"));
                drawActionBtn(g, mouseX, mouseY, px + (pW + 2) * 3, py, pW, 14, "RTB", 0xFF3A2A16, COL_ACCENT_HI, () ->
                        sendParkOrder(idsList, PacketSbwOrder.Action.PRESET_RTB, patrolPos, "RTB"));
                py += 16;
            }
            if (selectedHasHeliMarker(idsList)) {
                drawActionBtn(g, mouseX, mouseY, px, py, pw, 14, "HELI EXFIL / RECALL", 0xFF183834, COL_CYAN, () -> {
                    sendParkOrder(idsList, PacketSbwOrder.Action.HELI_EXFIL, parkTarget,
                            "Exfil [" + parkTarget.getX() + "," + parkTarget.getZ() + "]");
                });
                py += 16;
            }
        } else {
            py += 3;
        }

        // Target Strike section (supports hostile AND allied targets for artillery, air, and ground units)
        int legY = y + h - 22;
        UnitMarker hostile = this.radarHostileId >= 0 ? UnitMarkerStore.marker(this.radarHostileId) : null;
        if (hostile != null && hostile.allegiance() != UnitMarker.Allegiance.OWN && py + 26 <= legY) {
            String hName = hostile.name().isEmpty() ? "Target #" + hostile.entityId() : hostile.name();
            g.drawString(this.font, "TARGET: " + this.font.plainSubstrByWidth(hName, pw - 42), px, py, COL_BAD, false);
            py += 10;
            drawActionBtn(g, mouseX, mouseY, px, py, pw, 15, "ATTACK TARGET (" + idsList.size() + ")", 0xFF6B201C, 0xFFFFFFFF, () -> {
                if (idsList.isEmpty()) { showFeedback("Select own unit(s) first", COL_BAD); return; }
                if (com.poseidon.sem_classsystem.compat.sbw.SbwCompat.isLoaded()) {
                    int[] arr = idsList.stream().mapToInt(Integer::intValue).toArray();
                    SemcsNetwork.CHANNEL.sendToServer(new PacketSbwOrder(
                            PacketSbwOrder.Action.ATTACK_ENTITY, arr, null, hostile.entityId()));
                } else {
                    for (int uid : idsList) {
                        ModNetworking.CHANNEL.sendToServer(new PacketIssueOrder(uid, OrderType.ATTACK_THAT_TARGET, Vec3.ZERO, 0, hostile.entityId()));
                    }
                }
                UiSounds.confirm();
                showFeedback(idsList.size() + " unit(s) engaging " + hName, COL_BAD);
            });
            py += 18;
        } else if (py + 12 <= legY) {
            String tip = this.selectedRadarDepot != null
                    ? "Lot: [" + this.selectedRadarDepot.getX() + "," + this.selectedRadarDepot.getZ() + "]"
                    : "Click dots, [P] lots or chunks";
            g.drawString(this.font, tip, px, py, this.selectedRadarDepot != null ? COL_OK : COL_MUTED, false);
        }

        // Compact legend at bottom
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

        boolean sbwLoaded = com.poseidon.sem_classsystem.compat.sbw.SbwCompat.isLoaded();
        List<BlockPos> dimDepots = new ArrayList<>();
        if (sbwLoaded && currentDim().equals(UnitMarkerStore.depotDimension())) {
            dimDepots.addAll(UnitMarkerStore.depotPads());
            Minecraft mcSort = Minecraft.getInstance();
            if (mcSort.player != null) {
                BlockPos pPos = mcSort.player.blockPosition();
                dimDepots.sort(Comparator.comparingDouble(p -> p.distSqr(pPos)));
            }
        }

        if (sbwLoaded) {
            drawActionBtn(g, mouseX, mouseY, px, py, halfW, 14, "PARK @ CROSSHAIR", 0xFF1E3828, COL_OK, () -> {
                Minecraft mc = Minecraft.getInstance();
                BlockPos aim = (mc.hitResult instanceof BlockHitResult bhr && bhr.getType() == HitResult.Type.BLOCK)
                        ? bhr.getBlockPos().relative(bhr.getDirection()) : null;
                if (aim == null) {
                    UiSounds.click();
                    showFeedback("Aim crosshair at a block first", COL_BAD);
                } else {
                    sendParkOrder(idsList, PacketSbwOrder.Action.PARK_AT_POS, aim, aim.toShortString());
                }
            });
            drawActionBtn(g, mouseX, mouseY, px + halfW + 4, py, halfW, 14, "NEAREST LOT", 0xFF193224, COL_ACCENT_HI, () -> {
                Minecraft mc = Minecraft.getInstance();
                BlockPos from = mc.player != null ? mc.player.blockPosition() : BlockPos.ZERO;
                sendParkOrder(idsList, PacketSbwOrder.Action.PARK_AT_DEPOT, from, "Nearest Lot");
            });
            py += 18;

            drawActionBtn(g, mouseX, mouseY, px, py, halfW, 13,
                    "WAYPOINTS (" + this.waypoints.size() + ")",
                    this.deploySubTab == 0 ? 0xFF28351C : COL_PANEL_ALT,
                    this.deploySubTab == 0 ? COL_ACCENT_HI : COL_SUB, () -> {
                        this.deploySubTab = 0;
                        this.wpScroll = 0;
                    });
            drawActionBtn(g, mouseX, mouseY, px + halfW + 4, py, halfW, 13,
                    "PARKING LOTS (" + dimDepots.size() + ")",
                    this.deploySubTab == 1 ? 0xFF1E3828 : COL_PANEL_ALT,
                    this.deploySubTab == 1 ? COL_OK : COL_SUB, () -> {
                        this.deploySubTab = 1;
                        this.wpScroll = 0;
                    });
            py += 16;
        } else {
            this.deploySubTab = 0;
            g.drawString(this.font, "XAERO WAYPOINTS (" + this.waypoints.size() + "):", px, py, COL_ACCENT_DIM, false);
            py += 11;
        }

        this.wpTop = py;
        this.wpH = this.contentY + this.contentH - 6 - py;
        int rowCount = this.deploySubTab == 1 ? dimDepots.size() : this.waypoints.size();
        int wpContentH = rowCount * 15;
        this.maxWpScroll = Math.max(0, wpContentH - this.wpH);
        this.wpScroll = Mth.clamp(this.wpScroll, 0, this.maxWpScroll);

        g.fill(px, this.wpTop, px + pw, this.wpTop + this.wpH, COL_PANEL_DARK);
        if (this.deploySubTab == 1) {
            if (dimDepots.isEmpty()) {
                g.drawCenteredString(this.font, "Place Vehicle Depot blocks in world", px + pw / 2, this.wpTop + 12, COL_MUTED);
            } else {
                Minecraft mc = Minecraft.getInstance();
                g.enableScissor(px, this.wpTop, px + pw - 4, this.wpTop + this.wpH);
                int wy = this.wpTop - this.wpScroll;
                String dim = currentDim();
                for (int i = 0; i < dimDepots.size(); i++) {
                    BlockPos pad = dimDepots.get(i);
                    if (wy + 15 > this.wpTop && wy < this.wpTop + this.wpH) {
                        g.fill(px, wy, px + pw - 4, wy + 14, i % 2 == 1 ? COL_PANEL_ALT : COL_PANEL);
                        int dist = mc.player != null
                                ? (int) Math.round(Math.sqrt(mc.player.blockPosition().distSqr(pad))) : 0;
                        VehicleMarker occ = depotOccupant(pad, dim);
                        boolean busy = occ != null;
                        String stateStr = busy ? "BUSY" : "FREE";
                        String title = this.font.plainSubstrByWidth(
                                "LOT #" + (i + 1) + " [" + pad.getX() + "," + pad.getZ() + "] " + stateStr + " " + dist + "m",
                                pw - 70);
                        g.drawString(this.font, title, px + 3, wy + 3, busy ? COL_WARN : COL_OK, false);
                        drawActionBtn(g, mouseX, mouseY, px + pw - 68, wy + 1, 34, 12, "PARK",
                                busy ? 0xFF382C16 : 0xFF1E3828, busy ? COL_WARN : COL_OK, () -> {
                                    sendParkOrder(idsList, PacketSbwOrder.Action.PARK_AT_DEPOT, pad,
                                            "Depot [" + pad.getX() + "," + pad.getZ() + "]");
                                });
                        drawActionBtn(g, mouseX, mouseY, px + pw - 32, wy + 1, 26, 12, "GO", 0xFF243018, COL_ACCENT_HI, () -> {
                            sendTeleport(idsList, PacketTeleportUnits.MODE_POS, pad.above(), "Lot [" + pad.getX() + "," + pad.getZ() + "]");
                        });
                    }
                    wy += 15;
                }
                g.disableScissor();
                renderScrollbar(g, px + pw - 4, this.wpTop, this.wpH, wpContentH, this.wpScroll);
            }
        } else if (this.waypoints.isEmpty()) {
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
                    int reserveW = sbwLoaded ? 70 : 38;
                    String title = this.font.plainSubstrByWidth(wp.name() + " (" + dist + "m)", pw - reserveW);
                    g.drawString(this.font, title, px + 3, wy + 3, COL_TEXT, false);
                    if (sbwLoaded) {
                        drawActionBtn(g, mouseX, mouseY, px + pw - 68, wy + 1, 34, 12, "PARK", 0xFF1E3828, COL_OK, () -> {
                            BlockPos dst = new BlockPos(wp.x(), wp.y(), wp.z());
                            sendParkOrder(idsList, PacketSbwOrder.Action.PARK_AT_POS, dst, wp.name());
                        });
                    }
                    drawActionBtn(g, mouseX, mouseY, px + pw - 32, wy + 1, 26, 12, "GO", 0xFF243018, COL_ACCENT_HI, () -> {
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

    private void sendParkOrder(List<Integer> ids, PacketSbwOrder.Action action, @Nullable BlockPos pos, String label) {
        if (ids.isEmpty()) {
            UiSounds.click();
            showFeedback("Select crew/pilot unit(s) first", COL_BAD);
            return;
        }
        int[] rawIds = ids.stream().mapToInt(Integer::intValue).toArray();
        SemcsNetwork.CHANNEL.sendToServer(new PacketSbwOrder(action, rawIds, pos, -1));
        UiSounds.confirm();
        showFeedback("Park -> " + label, COL_OK);
    }

    @Nullable
    private static VehicleMarker depotOccupant(BlockPos pad, String dim) {
        double cx = pad.getX() + 0.5D;
        double cz = pad.getZ() + 0.5D;
        for (VehicleMarker vm : UnitMarkerStore.vehicleMarkers()) {
            if (vm.isMortar() || !dim.equals(vm.dimension())) continue;
            if (Math.abs(vm.x() - cx) <= 3.2D && Math.abs(vm.z() - cz) <= 3.2D
                    && Math.abs(vm.y() - pad.getY()) <= 3.5D) {
                return vm;
            }
        }
        return null;
    }

    private static boolean selectedHasHeliMarker(List<Integer> ids) {
        for (int id : ids) {
            UnitMarker m = UnitMarkerStore.marker(id);
            if (m != null && "HELI".equals(m.sbwBadge())) return true;
        }
        return false;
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

        // Split bottom panel: Casualty KIA Log (left) | Live Tactical Alerts (right)
        List<String> kia = UnitMarkerStore.casualties();
        List<String> alerts = UnitMarkerStore.alerts();
        int halfW = (cw - 6) / 2;
        int ax = x + halfW + 6;
        g.drawString(this.font, "CASUALTY LOG (" + kia.size() + " KIA):", x, y, COL_ACCENT_DIM, false);
        g.drawString(this.font, "TACTICAL ALERTS (" + alerts.size() + "):", ax, y,
                alerts.isEmpty() ? COL_ACCENT_DIM : COL_WARN, false);
        y += 11;

        this.listTop = y;
        this.listH = this.contentY + this.contentH - y;
        int maxItems = Math.max(kia.size(), alerts.size());
        int contentPx = maxItems * 14;
        this.maxScroll = Math.max(0, contentPx - this.listH);
        this.scroll = Mth.clamp(this.scroll, 0, this.maxScroll);
        int rScroll = Math.round(Mth.clamp(this.smoothScroll, 0.0F, this.maxScroll));

        g.fill(x, this.listTop, x + halfW, this.listTop + this.listH, COL_PANEL_DARK);
        g.fill(ax, this.listTop, ax + halfW, this.listTop + this.listH, COL_PANEL_DARK);
        g.enableScissor(x, this.listTop, x + cw, this.listTop + this.listH);
        if (kia.isEmpty()) {
            g.drawString(this.font, "No casualties recorded.", x + 5, this.listTop + 6, COL_MUTED, false);
        } else {
            int ry = this.listTop - rScroll;
            for (int i = kia.size() - 1; i >= 0; i--) {
                if (ry + 14 > this.listTop && ry < this.listTop + this.listH) {
                    g.fill(x, ry, x + halfW - 2, ry + 13, (kia.size() - 1 - i) % 2 == 1 ? COL_PANEL_ALT : COL_PANEL);
                    g.drawString(this.font, this.font.plainSubstrByWidth("KIA • " + kia.get(i), halfW - 10),
                            x + 4, ry + 3, COL_SUB, false);
                }
                ry += 14;
            }
        }
        if (alerts.isEmpty()) {
            g.drawString(this.font, "All systems nominal.", ax + 5, this.listTop + 6, COL_MUTED, false);
        } else {
            int ry = this.listTop - rScroll;
            for (int i = alerts.size() - 1; i >= 0; i--) {
                if (ry + 14 > this.listTop && ry < this.listTop + this.listH) {
                    String msg = alerts.get(i);
                    int tc = msg.startsWith("[ALERT]") ? COL_BAD
                            : (msg.startsWith("[NAVAL]") ? 0xFF60A5FA
                            : (msg.startsWith("[RADAR]") ? COL_CYAN : COL_WARN));
                    g.fill(ax, ry, ax + halfW - 2, ry + 13, (alerts.size() - 1 - i) % 2 == 1 ? COL_PANEL_ALT : COL_PANEL);
                    g.fill(ax, ry, ax + 2, ry + 13, tc);
                    g.drawString(this.font, this.font.plainSubstrByWidth(msg, halfW - 10),
                            ax + 5, ry + 3, tc, false);
                }
                ry += 14;
            }
        }
        g.disableScissor();
        renderScrollbar(g, x + cw - 4, this.listTop, this.listH, contentPx, rScroll);
    }

    // ---- TAB 5: WORLD VEHICLE POOLS & ROLE LISTS ---------------------------

    private void renderPoolsApp(GuiGraphics g, int mouseX, int mouseY) {
        boolean canEdit = UnitMarkerStore.poolCanEdit();
        int x = this.contentX;
        int y = this.contentY;
        int cw = this.contentW;

        // Top mode bar: SPAWN POOLS | ROLE LISTS | perm status | RESET ALL
        drawActionBtn(g, mouseX, mouseY, x, y, 86, 14, "SPAWN POOLS",
                this.poolMode == 0 ? 0xFF243018 : COL_PANEL_ALT,
                this.poolMode == 0 ? COL_ACCENT_HI : COL_SUB, () -> {
                    this.poolMode = 0;
                    this.poolLeftScroll = 0;
                    this.poolRightScroll = 0;
                });
        drawActionBtn(g, mouseX, mouseY, x + 90, y, 86, 14, "ROLE LISTS",
                this.poolMode == 1 ? 0xFF18323B : COL_PANEL_ALT,
                this.poolMode == 1 ? COL_CYAN : COL_SUB, () -> {
                    this.poolMode = 1;
                    this.poolLeftScroll = 0;
                    this.poolRightScroll = 0;
                });

        String permLabel = canEdit ? "WORLD SYNC: EDITABLE" : "VIEW ONLY (OP REQ)";
        g.drawString(this.font, permLabel, x + 184, y + 3, canEdit ? COL_OK : COL_WARN, false);
        if (canEdit) {
            drawActionBtn(g, mouseX, mouseY, x + cw - 68, y, 68, 14, "RESET ALL", 0xFF44201C, COL_BAD, () -> {
                SemcsNetwork.CHANNEL.sendToServer(
                        new PacketUpdateVehiclePool(PacketUpdateVehiclePool.Op.RESET_ALL, "", ""));
                UiSounds.click();
                showFeedback("Reset all world vehicle pools & roles", COL_WARN);
            });
        }

        int bodyY = y + 18;
        int bodyH = this.contentH - 18;
        int leftW = Math.round(cw * 0.45F);
        int rightX = x + leftW + 6;
        int rightW = cw - leftW - 6;

        // LEFT PANEL: active list for selected faction pool or role override list
        drawPanelFrame(g, x, bodyY, leftW, bodyH,
                this.poolMode == 0 ? "WORLD POOL: " + this.selectedPoolKey : "ROLE OVERRIDE: " + this.selectedRoleKey);
        int lx = x + 6;
        int lw = leftW - 12;
        int ly = bodyY + 17;

        if (this.poolMode == 0) {
            String[][] rows = {
                    {"RU_GROUND", "RU GRD", "US_GROUND", "US GRD", "TERRORIST_GROUND", "INS GRD", "MORTAR", "MORTAR"},
                    {"RU_HELI", "RU HELI", "US_HELI", "US HELI", "TERRORIST_HELI", "INS HELI", null, null},
                    {"RU_PLANE", "RU AIR", "US_PLANE", "US AIR", "TERRORIST_PLANE", "INS AIR", null, null},
                    {"RU_SHIP", "RU NAV", "US_SHIP", "US NAV", "TERRORIST_SHIP", "INS NAV", null, "RESET"}
            };
            int bw = (lw - 9) / 4;
            for (String[] row : rows) {
                for (int c = 0; c < 4; c++) {
                    String key = row[c * 2];
                    String label = row[c * 2 + 1];
                    if (label == null) continue;
                    int bx = lx + c * (bw + 3);
                    if (key == null) {
                        if (canEdit) {
                            drawActionBtn(g, mouseX, mouseY, bx, ly, bw, 13, label, 0xFF3E261C, COL_WARN, () -> {
                                SemcsNetwork.CHANNEL.sendToServer(new PacketUpdateVehiclePool(
                                        PacketUpdateVehiclePool.Op.RESET_POOL, this.selectedPoolKey, ""));
                                UiSounds.click();
                                showFeedback("Reset pool " + this.selectedPoolKey, COL_WARN);
                            });
                        }
                    } else {
                        boolean active = key.equals(this.selectedPoolKey);
                        drawActionBtn(g, mouseX, mouseY, bx, ly, bw, 13, label,
                                active ? 0xFF28351C : COL_PANEL_ALT,
                                active ? COL_ACCENT_HI : COL_SUB, () -> {
                                    this.selectedPoolKey = key;
                                    this.poolLeftScroll = 0;
                                    this.poolRightScroll = 0;
                                });
                    }
                }
                ly += 15;
            }
        } else {
            String[][] rRows = {
                    {"TANK", "TANK", "ARTILLERY", "ARTY", "SPAA", "AA / SPAA", null, "RESET"},
                    {"IFV_APC", "IFV/APC", "ATTACK_HELI", "ATK HELI", "TRANSPORT_HELI", "TRN HELI", "SHIP", "SHIP"},
                    {"PLANE_ATTACK", "CAS AIR", "PLANE_FIGHTER", "FIGHTER", "PLANE_GUNSHIP", "GUNSHIP", "PLANE_TRANSPORT", "TRN AIR"}
            };
            int bw = (lw - 9) / 4;
            for (String[] row : rRows) {
                for (int c = 0; c < 4; c++) {
                    String key = row[c * 2];
                    String label = row[c * 2 + 1];
                    if (label == null) continue;
                    int bx = lx + c * (bw + 3);
                    if (key == null) {
                        if (canEdit) {
                            drawActionBtn(g, mouseX, mouseY, bx, ly, bw, 13, label, 0xFF3E261C, COL_WARN, () -> {
                                SemcsNetwork.CHANNEL.sendToServer(new PacketUpdateVehiclePool(
                                        PacketUpdateVehiclePool.Op.RESET_ROLE, this.selectedRoleKey, ""));
                                UiSounds.click();
                                showFeedback("Cleared role " + this.selectedRoleKey, COL_WARN);
                            });
                        }
                    } else {
                        boolean active = key.equals(this.selectedRoleKey);
                        drawActionBtn(g, mouseX, mouseY, bx, ly, bw, 13, label,
                                active ? 0xFF183642 : COL_PANEL_ALT,
                                active ? COL_CYAN : COL_SUB, () -> {
                                    this.selectedRoleKey = key;
                                    this.poolLeftScroll = 0;
                                    this.poolRightScroll = 0;
                                });
                    }
                }
                ly += 15;
            }
        }

        List<String> activeIds = this.poolMode == 0
                ? UnitMarkerStore.worldSpawnPool(this.selectedPoolKey)
                : UnitMarkerStore.worldRoleList(this.selectedRoleKey);
        this.poolLeftTop = ly + 2;
        this.poolLeftH = bodyY + bodyH - 6 - this.poolLeftTop;
        int leftContentH = activeIds.size() * 15;
        this.maxPoolLeftScroll = Math.max(0, leftContentH - this.poolLeftH);
        this.poolLeftScroll = Mth.clamp(this.poolLeftScroll, 0, this.maxPoolLeftScroll);

        g.fill(lx, this.poolLeftTop, lx + lw, this.poolLeftTop + this.poolLeftH, COL_PANEL_DARK);
        if (activeIds.isEmpty()) {
            String emptyMsg = this.poolMode == 0 ? "Pool empty (none will spawn)" : "No custom overrides for this role";
            g.drawCenteredString(this.font, emptyMsg, lx + lw / 2, this.poolLeftTop + 12, COL_MUTED);
        } else {
            g.enableScissor(lx, this.poolLeftTop, lx + lw - 4, this.poolLeftTop + this.poolLeftH);
            int ry = this.poolLeftTop - this.poolLeftScroll;
            for (int i = 0; i < activeIds.size(); i++) {
                String id = activeIds.get(i);
                if (ry + 15 > this.poolLeftTop && ry < this.poolLeftTop + this.poolLeftH) {
                    g.fill(lx, ry, lx + lw - 4, ry + 14, i % 2 == 1 ? COL_PANEL_ALT : COL_PANEL);
                    String disp = catalogDisplayName(id);
                    g.drawString(this.font, this.font.plainSubstrByWidth(disp, lw - (canEdit ? 34 : 10)),
                            lx + 3, ry + 3, COL_TEXT, false);
                    if (canEdit) {
                        drawActionBtn(g, mouseX, mouseY, lx + lw - 28, ry + 1, 22, 12, "-", 0xFF4A201C, COL_BAD, () -> {
                            PacketUpdateVehiclePool.Op op = this.poolMode == 0
                                    ? PacketUpdateVehiclePool.Op.REMOVE_POOL
                                    : PacketUpdateVehiclePool.Op.CLEAR_ROLE;
                            String slot = this.poolMode == 0 ? this.selectedPoolKey : this.selectedRoleKey;
                            SemcsNetwork.CHANNEL.sendToServer(new PacketUpdateVehiclePool(op, slot, id));
                            UiSounds.click();
                            showFeedback("Removed " + id, COL_WARN);
                        });
                    }
                }
                ry += 15;
            }
            g.disableScissor();
            renderScrollbar(g, lx + lw - 4, this.poolLeftTop, this.poolLeftH, leftContentH, this.poolLeftScroll);
        }

        // RIGHT PANEL: Searchable Installed Vehicle Catalog
        drawPanelFrame(g, rightX, bodyY, rightW, bodyH, "INSTALLED VEHICLES");
        int rx = rightX + 6;
        int rw = rightW - 12;
        int ryTop = bodyY + 17;
        int searchW = Math.max(80, rw - 62);
        this.searchBoxRect = new int[]{rx, ryTop, searchW, 14};
        g.fill(rx, ryTop, rx + searchW, ryTop + 14, COL_PANEL_DARK);
        g.fill(rx, ryTop + 13, rx + searchW, ryTop + 14, this.searchFocused ? COL_ACCENT_HI : COL_BORDER);
        if (!this.poolQuery.isEmpty()) {
            this.searchClearRect = new int[]{rx + searchW - 13, ryTop + 1, 12, 12};
            g.drawString(this.font, "x", rx + searchW - 9, ryTop + 3, COL_BAD, false);
        }
        String hint = this.poolQuery.isEmpty() ? (this.searchFocused ? "_" : "Search ID or name...")
                : (this.poolQuery + (this.searchFocused ? "_" : ""));
        g.drawString(this.font, this.font.plainSubstrByWidth(hint, searchW - 16), rx + 4, ryTop + 3,
                this.poolQuery.isEmpty() ? COL_MUTED : COL_TEXT, false);

        drawActionBtn(g, mouseX, mouseY, rx + searchW + 4, ryTop, rw - searchW - 4, 14,
                this.poolFilterMatch ? "FILTER: MATCH" : "FILTER: ALL",
                this.poolFilterMatch ? 0xFF1F3224 : COL_PANEL_ALT,
                this.poolFilterMatch ? COL_OK : COL_SUB, () -> {
                    this.poolFilterMatch = !this.poolFilterMatch;
                    this.poolRightScroll = 0;
                });

        // Quick Role Filter chips so players can browse SBW / UR / FCP / DragonRise vehicles by tactical role
        int chipY = ryTop + 16;
        String[][] roleChips = {
                {"ALL", "ALL"}, {"TANK", "TNK"}, {"IFV_APC", "IFV"}, {"SPAA", "AA"},
                {"ARTILLERY", "ARTY"}, {"HELI", "HELI"}, {"PLANE", "AIR"}, {"SHIP", "NAV"}
        };
        int chipGap = 2;
        int chipW = Math.max(20, (rw - chipGap * (roleChips.length - 1)) / roleChips.length);
        for (int c = 0; c < roleChips.length; c++) {
            String rKey = roleChips[c][0];
            String rLbl = roleChips[c][1];
            int cx = rx + c * (chipW + chipGap);
            boolean active = rKey.equals(this.catalogRoleFilter);
            drawActionBtn(g, mouseX, mouseY, cx, chipY, chipW, 12, rLbl,
                    active ? 0xFF1A3A48 : COL_PANEL_ALT,
                    active ? COL_CYAN : COL_SUB, () -> {
                        this.catalogRoleFilter = rKey;
                        this.poolRightScroll = 0;
                    });
        }

        List<VehicleCatalogEntry> filtered = filteredCatalog();
        this.poolRightTop = chipY + 15;
        this.poolRightH = bodyY + bodyH - 6 - this.poolRightTop;
        int rightContentH = filtered.size() * 15;
        this.maxPoolRightScroll = Math.max(0, rightContentH - this.poolRightH);
        this.poolRightScroll = Mth.clamp(this.poolRightScroll, 0, this.maxPoolRightScroll);

        g.fill(rx, this.poolRightTop, rx + rw, this.poolRightTop + this.poolRightH, COL_PANEL_DARK);
        if (filtered.isEmpty()) {
            g.drawCenteredString(this.font, "No matching vehicles installed", rx + rw / 2, this.poolRightTop + 12, COL_MUTED);
        } else {
            g.enableScissor(rx, this.poolRightTop, rx + rw - 4, this.poolRightTop + this.poolRightH);
            int cy = this.poolRightTop - this.poolRightScroll;
            for (int i = 0; i < filtered.size(); i++) {
                VehicleCatalogEntry item = filtered.get(i);
                if (cy + 15 > this.poolRightTop && cy < this.poolRightTop + this.poolRightH) {
                    g.fill(rx, cy, rx + rw - 4, cy + 14, i % 2 == 1 ? COL_PANEL_ALT : COL_PANEL);
                    if (mouseX >= rx && mouseX < rx + rw - 32
                            && mouseY >= Math.max(cy, this.poolRightTop)
                            && mouseY < Math.min(cy + 15, this.poolRightTop + this.poolRightH)) {
                        this.hoveredCatalog = item;
                    }
                    String ovRole = UnitMarkerStore.worldRoleOverrideOf(item.id());
                    String effRole = ovRole != null ? ovRole : item.autoRole();
                    String shortRole = shortRoleCode(effRole);
                    int roleCol = ovRole != null ? COL_CYAN : ("SPAA".equals(effRole) ? 0xFF3BF59C
                            : ("ARTILLERY".equals(effRole) ? COL_WARN
                            : (effRole.startsWith("PLANE") ? 0xFF60A5FA
                            : (effRole.endsWith("HELI") ? 0xFF38BDF8 : COL_ACCENT_DIM))));
                    g.drawString(this.font, "[" + shortRole + "]", rx + 3, cy + 3, roleCol, false);
                    String packTag = shortPackTag(item.id());
                    int nameX = rx + 40;
                    String displayLabel = packTag.isEmpty() ? item.name() : (packTag + " " + item.name());
                    g.drawString(this.font, this.font.plainSubstrByWidth(displayLabel, Math.max(30, rw - 74)),
                            nameX, cy + 3, COL_TEXT, false);
                    boolean alreadyIn = activeIds.contains(item.id());
                    if (canEdit) {
                        drawActionBtn(g, mouseX, mouseY, rx + rw - 30, cy + 1, 24, 12,
                                alreadyIn ? "ON" : "+",
                                alreadyIn ? 0xFF1A281A : 0xFF1F3828,
                                alreadyIn ? COL_MUTED : COL_OK, () -> {
                                    PacketUpdateVehiclePool.Op op = this.poolMode == 0
                                            ? PacketUpdateVehiclePool.Op.ADD_POOL
                                            : PacketUpdateVehiclePool.Op.SET_ROLE;
                                    String slot = this.poolMode == 0 ? this.selectedPoolKey : this.selectedRoleKey;
                                    SemcsNetwork.CHANNEL.sendToServer(new PacketUpdateVehiclePool(op, slot, item.id()));
                                    UiSounds.confirm();
                                    showFeedback((this.poolMode == 0 ? "Added to " : "Assigned " + slot + " -> ") + item.id(), COL_OK);
                                });
                    }
                }
                cy += 15;
            }
            g.disableScissor();
            renderScrollbar(g, rx + rw - 4, this.poolRightTop, this.poolRightH, rightContentH, this.poolRightScroll);
        }
    }

    private List<VehicleCatalogEntry> filteredCatalog() {
        List<VehicleCatalogEntry> all = UnitMarkerStore.vehicleCatalog();
        String q = this.poolQuery.trim().toLowerCase(Locale.ROOT);
        List<VehicleCatalogEntry> out = new ArrayList<>();
        for (VehicleCatalogEntry e : all) {
            if (this.poolFilterMatch) {
                if (this.poolMode == 0) {
                    if (this.selectedPoolKey.endsWith("_GROUND") && !"GROUND".equals(e.category())) continue;
                    if (this.selectedPoolKey.endsWith("_HELI") && !"HELI".equals(e.category())) continue;
                    if (this.selectedPoolKey.endsWith("_PLANE") && !"PLANE".equals(e.category())) continue;
                    if ("MORTAR".equals(this.selectedPoolKey) && !"MORTAR".equals(e.category())) continue;
                } else {
                    boolean isHeliRole = "ATTACK_HELI".equals(this.selectedRoleKey) || "TRANSPORT_HELI".equals(this.selectedRoleKey);
                    boolean isPlaneRole = this.selectedRoleKey.startsWith("PLANE_");
                    if (isHeliRole && !"HELI".equals(e.category())) continue;
                    if (isPlaneRole && !"PLANE".equals(e.category())) continue;
                    if (!isHeliRole && !isPlaneRole
                            && !"GROUND".equals(e.category()) && !"EMPL".equals(e.category())) continue;
                }
            }
            if (!"ALL".equals(this.catalogRoleFilter)) {
                String ov = UnitMarkerStore.worldRoleOverrideOf(e.id());
                String eff = ov != null ? ov : e.autoRole();
                boolean roleMatch = switch (this.catalogRoleFilter) {
                    case "HELI" -> "HELI".equals(e.category()) || eff.endsWith("_HELI");
                    case "PLANE" -> "PLANE".equals(e.category()) || eff.startsWith("PLANE_");
                    case "SHIP" -> "SHIP".equals(e.category()) || "SHIP".equals(eff);
                    default -> this.catalogRoleFilter.equals(eff);
                };
                if (!roleMatch) continue;
            }
            if (!q.isEmpty()) {
                if (!e.id().toLowerCase(Locale.ROOT).contains(q)
                        && !e.name().toLowerCase(Locale.ROOT).contains(q)
                        && !e.autoRole().toLowerCase(Locale.ROOT).contains(q)
                        && !readableRoleName(e.autoRole()).toLowerCase(Locale.ROOT).contains(q)
                        && !packDisplayName(e.id()).toLowerCase(Locale.ROOT).contains(q)) {
                    continue;
                }
            }
            out.add(e);
        }
        return out;
    }

    private static String catalogDisplayName(String entityId) {
        for (VehicleCatalogEntry e : UnitMarkerStore.vehicleCatalog()) {
            if (e.id().equals(entityId)) return e.name() + " (" + entityId + ")";
        }
        return entityId;
    }

    private static String shortPackTag(String id) {
        if (id.startsWith("superbwarfare:")) return "(SBW)";
        if (id.startsWith("ultimaratio:")) return "(UR)";
        if (id.startsWith("fcp:")) return "(FCP)";
        if (id.startsWith("dragonrise_reforge:")) return "(DR)";
        return "";
    }

    private static String packDisplayName(String id) {
        if (id.startsWith("superbwarfare:")) return "Superb Warfare";
        if (id.startsWith("ultimaratio:")) return "Ultima Ratio";
        if (id.startsWith("fcp:")) return "Frontline Combat Pack";
        if (id.startsWith("dragonrise_reforge:")) return "DragonRise: Reforge";
        int idx = id.indexOf(':');
        return idx > 0 ? id.substring(0, idx) : "Modded";
    }

    private static String readableRoleName(String role) {
        return switch (role) {
            case "TANK" -> "Main Battle Tank (MBT)";
            case "IFV_APC" -> "IFV / Armored Carrier";
            case "SPAA" -> "Anti-Air (SPAA / SAM)";
            case "ARTILLERY" -> "Mobile Artillery (Indirect)";
            case "ATTACK_HELI" -> "Attack Helicopter";
            case "TRANSPORT_HELI" -> "Transport Helicopter (Airlift)";
            case "PLANE_ATTACK" -> "Attack Aircraft (CAS)";
            case "PLANE_FIGHTER" -> "Fighter Jet (Air Superiority)";
            case "PLANE_GUNSHIP" -> "Heavy Gunship (AC-130)";
            case "PLANE_TRANSPORT" -> "Transport Aircraft (Paradrop)";
            case "SHIP" -> "Naval Warship / Patrol Boat";
            case "MORTAR" -> "Mortar / Rocket Launcher";
            case "EMPLACEMENT" -> "Static Emplacement / ATGM";
            case "DRONE" -> "Tactical Drone";
            case "UTILITY" -> "Support Utility Asset";
            default -> "Light Utility / Transport";
        };
    }

    private static String shortRoleCode(String role) {
        return switch (role) {
            case "ARTILLERY" -> "ARTY";
            case "IFV_APC" -> "IFV ";
            case "ATTACK_HELI" -> "A-HL";
            case "TRANSPORT_HELI" -> "T-HL";
            case "PLANE_ATTACK" -> "CAS ";
            case "PLANE_FIGHTER" -> "FTR ";
            case "PLANE_GUNSHIP" -> "AC  ";
            case "PLANE_TRANSPORT" -> "TRN ";
            case "MORTAR" -> "MORT";
            case "EMPLACEMENT" -> "EMPL";
            default -> role.length() > 4 ? role.substring(0, 4) : String.format("%-4s", role);
        };
    }

    // ---- TAB 2: FLEET TELEMETRY & LOGISTICS -----------------------------

    private void renderFleetApp(GuiGraphics g, int mouseX, int mouseY) {
        int x = this.contentX;
        int y = this.contentY;
        int cw = this.contentW;

        int depotTotal = 0, depotFree = 0, runTotal = 0, runFree = 0, pierTotal = 0, pierFree = 0;
        for (com.poseidon.sem_classsystem.map.DepotPadMarker pm : UnitMarkerStore.depotPadMarkers()) {
            switch (pm.kind()) {
                case 1 -> { runTotal++; if (!pm.occupied()) runFree++; }
                case 2 -> { pierTotal++; if (!pm.occupied()) pierFree++; }
                default -> { depotTotal++; if (!pm.occupied()) depotFree++; }
            }
        }
        g.fill(x, y, x + cw, y + 16, COL_PANEL_ALT);
        g.fill(x, y, x + 3, y + 16, COL_CYAN);
        String padBar = String.format("PADS:  DEPOTS %d/%d FREE   |   RUNWAYS %d/%d FREE   |   PIERS %d/%d FREE",
                depotFree, depotTotal, runFree, runTotal, pierFree, pierTotal);
        g.drawString(this.font, this.font.plainSubstrByWidth(padBar, cw - 12), x + 8, y + 4, COL_TEXT, false);
        y += 20;

        String[] filters = {"ALL", "GROUND", "AIR", "NAVAL", "ALERT"};
        int fx = x;
        for (int i = 0; i < filters.length; i++) {
            int idx = i;
            boolean active = this.fleetFilter == i;
            int fw = Math.max(48, this.font.width(filters[i]) + 14);
            drawActionBtn(g, mouseX, mouseY, fx, y, fw, 14, filters[i],
                    active ? 0xFF1A3752 : COL_PANEL, active ? COL_ACCENT_HI : COL_SUB, () -> {
                        this.fleetFilter = idx;
                        this.scroll = 0;
                    });
            fx += fw + 4;
        }

        List<VehicleMarker> owned = new ArrayList<>();
        for (VehicleMarker vm : UnitMarkerStore.vehicleMarkers()) {
            if (vm.crewAllegiance() != 1) continue;
            String r = vm.roleTag();
            boolean isAir = "HELI".equals(r) || "PLANE".equals(r) || "DRONE".equals(r);
            boolean isNaval = "SHIP".equals(r) || "SSBN".equals(r);
            boolean isAlert = vm.lowAmmo() || (vm.fuelPct() >= 0 && vm.fuelPct() <= 20)
                    || vm.hpFrac() < 0.50F || "EVADING".equals(vm.statusTag());
            boolean keep = switch (this.fleetFilter) {
                case 1 -> !isAir && !isNaval;
                case 2 -> isAir;
                case 3 -> isNaval;
                case 4 -> isAlert;
                default -> true;
            };
            if (keep) owned.add(vm);
        }
        owned.sort(Comparator.comparing(VehicleMarker::roleTag).thenComparing(VehicleMarker::label));
        String cnt = owned.size() + " asset(s)";
        g.drawString(this.font, cnt, x + cw - this.font.width(cnt) - 2, y + 3, COL_SUB, false);
        y += 18;

        this.listTop = y;
        this.listH = this.contentY + this.contentH - y;
        int rowStep = 22;
        this.maxScroll = Math.max(0, owned.size() * rowStep - this.listH);
        this.scroll = Mth.clamp(this.scroll, 0, this.maxScroll);
        int rScroll = Math.round(Mth.clamp(this.smoothScroll, 0.0F, this.maxScroll));

        g.fill(x, this.listTop, x + cw, this.listTop + this.listH, COL_PANEL_DARK);
        if (owned.isEmpty()) {
            g.drawString(this.font, "No crewed vehicles match this filter.", x + 8, this.listTop + 8, COL_MUTED, false);
            return;
        }
        g.enableScissor(x, this.listTop, x + cw, this.listTop + this.listH);
        int ry = this.listTop - rScroll;
        for (int i = 0; i < owned.size(); i++) {
            VehicleMarker vm = owned.get(i);
            if (ry + rowStep > this.listTop && ry < this.listTop + this.listH) {
                boolean hov = mouseX >= x && mouseX < x + cw && mouseY >= ry && mouseY < ry + rowStep - 2;
                int bg = hov ? COL_HOVER : (i % 2 == 1 ? COL_PANEL_ALT : COL_PANEL);
                g.fill(x, ry, x + cw - 2, ry + rowStep - 2, bg);
                int rCol = VehicleMarkerStyle.roleColor(vm);
                g.fill(x, ry, x + 3, ry + rowStep - 2, rCol);

                String roleBadge = "[" + vm.roleTag() + "]";
                g.drawString(this.font, roleBadge, x + 6, ry + 3, rCol, false);
                int nameX = x + 10 + this.font.width(roleBadge);
                g.drawString(this.font, this.font.plainSubstrByWidth(vm.label(), 120), nameX, ry + 3, COL_TEXT, false);

                // Telemetry line (HP / Fuel / Crew / Status / Ammo)
                int hpPct = Math.round(vm.hpFrac() * 100.0F);
                StringBuilder tel = new StringBuilder();
                tel.append("HP ").append(hpPct).append("%");
                if (vm.fuelPct() >= 0) tel.append("  FE ").append(vm.fuelPct()).append("%");
                if (!vm.isMortar()) tel.append("  CRW ").append(vm.crewCount()).append("/").append(vm.maxCrew());
                if (vm.statusTag() != null && !vm.statusTag().isEmpty()) tel.append("  ").append(vm.statusTag());
                if (vm.lowAmmo()) tel.append("  [LOW AMMO]");
                int telCol = (vm.lowAmmo() || hpPct < 45 || (vm.fuelPct() >= 0 && vm.fuelPct() <= 15))
                        ? COL_BAD : COL_SUB;
                g.drawString(this.font, this.font.plainSubstrByWidth(tel.toString(), Math.max(120, cw - 195)),
                        x + 6, ry + 11, telCol, false);

                // Inline one-click actions (only clickable when visible in scissor)
                if (ry >= this.listTop && ry + rowStep - 2 <= this.listTop + this.listH
                        && vm.ownedCrewIds() != null && vm.ownedCrewIds().length > 0) {
                    int[] crew = vm.ownedCrewIds();
                    int bx = x + cw - 180;
                    drawActionBtn(g, mouseX, mouseY, bx, ry + 3, 34, 14, "SEL", 0xFF1E3A5F, COL_CYAN, () -> {
                        UnitMarkerStore.clearSelection();
                        UnitMarkerStore.toggleVehicleCrewSelected(vm);
                        showFeedback("Selected " + vm.label(), COL_CYAN);
                    });
                    drawActionBtn(g, mouseX, mouseY, bx + 37, ry + 3, 38, 14, "HOLD", 0xFF1F3B2C, COL_OK, () -> {
                        SemcsNetwork.CHANNEL.sendToServer(new PacketSbwOrder(
                                PacketSbwOrder.Action.PRESET_HOLD, crew, null, -1));
                        showFeedback("HOLD -> " + vm.label(), COL_OK);
                    });
                    drawActionBtn(g, mouseX, mouseY, bx + 78, ry + 3, 34, 14, "RTB", 0xFF3E3118, COL_WARN, () -> {
                        SemcsNetwork.CHANNEL.sendToServer(new PacketSbwOrder(
                                PacketSbwOrder.Action.PRESET_RTB, crew, null, -1));
                        showFeedback("RTB -> " + vm.label(), COL_WARN);
                    });
                    if ("SSBN".equals(vm.roleTag())) {
                        drawActionBtn(g, mouseX, mouseY, bx + 115, ry + 3, 56, 14, "DIVE/SRF", 0xFF1E2D59, 0xFF93C5FD, () -> {
                            SemcsNetwork.CHANNEL.sendToServer(new PacketSbwOrder(
                                    PacketSbwOrder.Action.SUB_TOGGLE_DEPTH, crew, null, -1));
                            showFeedback("Depth toggle -> " + vm.label(), COL_CYAN);
                        });
                    } else if (!"PLANE".equals(vm.roleTag()) && !"HELI".equals(vm.roleTag())
                            && !"DRONE".equals(vm.roleTag()) && !"MORTAR".equals(vm.roleTag())
                            && !"TOW".equals(vm.roleTag())) {
                        drawActionBtn(g, mouseX, mouseY, bx + 115, ry + 3, 56, 14, "LOGISTICS", 0xFF2B2446, COL_VIOLET, () -> {
                            SemcsNetwork.CHANNEL.sendToServer(new PacketSbwOrder(
                                    PacketSbwOrder.Action.TOGGLE_LOGISTICS_MODE, crew, null, -1));
                            showFeedback("Logistics toggled -> " + vm.label(), COL_VIOLET);
                        });
                    }
                }
            }
            ry += rowStep;
        }
        g.disableScissor();
    }

    // ---- Shared UI Widgets -------------------------------------------------

    private void drawPanelFrame(GuiGraphics g, int x, int y, int w, int h, String title) {
        int winAccent = appColor(this.openApp);
        g.fill(x, y, x + w, y + h, COL_PANEL);
        g.fill(x, y, x + w, y + 1, COL_BORDER);
        g.fill(x, y + h - 1, x + w, y + h, COL_BORDER);
        g.fill(x, y, x + 1, y + h, COL_BORDER);
        g.fill(x + w - 1, y, x + w, y + h, COL_BORDER);
        g.fillGradient(x + 1, y + 1, x + w - 1, y + 14, 0xEE1A2B4A, 0xDD111D33);
        g.fill(x + 1, y + 1, x + w - 1, y + 2, winAccent);
        g.fill(x + 1, y + 13, x + w - 1, y + 14, withAlpha(winAccent, 0x55));
        g.drawString(this.font, title, x + 6, y + 4, COL_TEXT, false);
        // OS window control dots on top-right
        if (w >= 64) {
            g.fill(x + w - 19, y + 6, x + w - 16, y + 9, COL_BAD);
            g.fill(x + w - 14, y + 6, x + w - 11, y + 9, COL_WARN);
            g.fill(x + w - 9, y + 6, x + w - 6, y + 9, COL_OK);
        }
    }

    private void drawLabeledBar(GuiGraphics g, int x, int y, int w, String label, String val, float frac, int col) {
        g.drawString(this.font, label, x, y, COL_SUB, false);
        g.drawString(this.font, val, x + w - this.font.width(val), y, COL_TEXT, false);
        int barY = y + 9;
        g.fill(x, barY, x + w, barY + 4, COL_PANEL_DARK);
        int filled = Math.round(Mth.clamp(frac, 0.0F, 1.0F) * w);
        if (filled > 0) {
            g.fillGradient(x, barY, x + filled, barY + 4, brighten(col), col);
        }
    }

    private void drawActionBtn(GuiGraphics g, int mouseX, int mouseY,
                               int x, int y, int w, int h, String label,
                               int bg, int accent, Runnable action) {
        boolean hov = mouseX >= x && mouseX < x + w && mouseY >= y && mouseY < y + h;
        int topCol = hov ? brighten(brighten(bg)) : brighten(bg);
        int botCol = hov ? brighten(bg) : bg;
        g.fillGradient(x, y, x + w, y + h, topCol, botCol);
        g.fill(x, y, x + w, y + 1, hov ? withAlpha(accent, 0x88) : 0x22FFFFFF);
        g.fill(x, y + h - 1, x + w, y + h, hov ? COL_ACCENT_HI : accent);
        String clipped = this.font.plainSubstrByWidth(label, w - 4);
        g.drawCenteredString(this.font, clipped, x + w / 2, y + (h - 8) / 2, hov ? 0xFFFFFFFF : accent);
        addClick(x, y, w, h, action);
    }

    private void drawIntelCard(GuiGraphics g, int x, int y, int w, String label, String value, int accent) {
        g.fillGradient(x, y, x + w, y + 27, 0xE0182846, 0xCC0E182B);
        g.fill(x, y, x + w, y + 2, accent);
        g.fill(x, y + 26, x + w, y + 27, COL_BORDER);
        g.drawString(this.font, this.font.plainSubstrByWidth(label, w - 8), x + 5, y + 5, COL_ACCENT_DIM, false);
        g.drawString(this.font, this.font.plainSubstrByWidth(value, w - 8), x + 5, y + 15, COL_TEXT, false);
    }

    private void renderOrderBar(GuiGraphics g, int mouseX, int mouseY, List<UnitMarker> visibleUnits) {
        int y = this.contentY + this.contentH - 16;
        g.fillGradient(this.contentX, y - 3, this.contentX + this.contentW, y + 15, 0xE015233D, 0xCC0D1729);
        g.fill(this.contentX, y - 3, this.contentX + this.contentW, y - 2, COL_BORDER);
        int x = this.contentX + 4;

        drawActionBtn(g, mouseX, mouseY, x, y, 28, 13, "ALL", 0xFF1A2D4A, COL_ACCENT_HI, () -> {
            for (UnitMarker m : visibleUnits) UnitMarkerStore.addSelected(m);
            showFeedback("Selected " + visibleUnits.size() + " unit(s)", COL_ACCENT_HI);
        });
        x += 31;
        drawActionBtn(g, mouseX, mouseY, x, y, 34, 13, "NONE", 0xFF1A263C, COL_SUB, () -> {
            UnitMarkerStore.clearSelection();
            showFeedback("Selection cleared", COL_SUB);
        });
        x += 38;

        String[] labels = {"FOLLOW", "HOLD", "WEDGE", "COLUMN", "FREE", "CEASE"};
        OrderType[] orders = {OrderType.FOLLOW_COMMANDER, OrderType.HOLD_POSITION,
                OrderType.FORM_WEDGE, OrderType.FORM_COLUMN, OrderType.FREE_FIRE, OrderType.CEASE_FIRE};
        for (int i = 0; i < labels.length; i++) {
            final OrderType ord = orders[i];
            int w = this.font.width(labels[i]) + 8;
            if (x + w > this.contentX + this.contentW - 4) break;
            drawActionBtn(g, mouseX, mouseY, x, y, w, 13, labels[i], 0xFF16243B, COL_TEXT, () -> issueOrder(ord));
            x += w + 2;
        }
        if (com.poseidon.sem_classsystem.compat.sbw.SbwCompat.isLoaded()) {
            int mountW = this.font.width("MOUNT") + 8;
            int dismountW = this.font.width("DISMOUNT") + 8;
            int rightEdge = this.contentX + this.contentW - 4;
            if (x + mountW + dismountW + 4 <= rightEdge) {
                int mx = rightEdge - dismountW - mountW - 3;
                drawActionBtn(g, mouseX, mouseY, mx, y, mountW, 13, "MOUNT", 0xFF1B3A4B, COL_CYAN,
                        () -> issueSbwBarOrder(PacketSbwOrder.Action.BOARD_NEAREST_VEHICLE, visibleUnits, "Mount order sent"));
                drawActionBtn(g, mouseX, mouseY, mx + mountW + 3, y, dismountW, 13, "DISMOUNT", 0xFF471F2A, COL_WARN,
                        () -> issueSbwBarOrder(PacketSbwOrder.Action.DISMOUNT_VEHICLE, visibleUnits, "Dismount order sent"));
            }
        }
    }

    private void issueSbwBarOrder(PacketSbwOrder.Action action, List<UnitMarker> visibleUnits, String okMsg) {
        Set<Integer> selIds = UnitMarkerStore.selectedUnitIds();
        List<Integer> targetIds;
        if (!selIds.isEmpty()) {
            targetIds = new ArrayList<>(selIds);
        } else {
            UnitMarker focused = resolveInspectorUnit(visibleUnits);
            if (focused == null) {
                showFeedback("Select unit(s) first", COL_BAD);
                return;
            }
            targetIds = List.of(focused.entityId());
        }
        int[] rawIds = targetIds.stream().mapToInt(Integer::intValue).toArray();
        UnitMarker first = UnitMarkerStore.marker(rawIds[0]);
        BlockPos anchor = first != null ? BlockPos.containing(first.x(), first.y(), first.z()) : null;
        SemcsNetwork.CHANNEL.sendToServer(new PacketSbwOrder(action, rawIds, anchor, -1));
        UiSounds.confirm();
        showFeedback(okMsg + " (" + rawIds.length + ")", COL_OK);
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
        g.fill(x, y, x + bw, y + 10, 0xCC111C30);
        g.fill(x, y, x + 2, y + 10, accent);
        g.drawString(this.font, label, x + 4, y + 1, accent, false);
    }

    private int renderNeedsSummaryBar(GuiGraphics g, int mouseX, int mouseY, int x, int y, int w) {
        int hungry = 0, starving = 0, tired = 0, shaken = 0, highMorale = 0, asleep = 0;
        boolean enabled = false;
        for (UnitMarker m : UnitMarkerStore.markers()) {
            if (m.allegiance() != UnitMarker.Allegiance.OWN || m.hunger() < 0) continue;
            enabled = true;
            if (m.hunger() <= 0) starving++;
            else if (m.hunger() <= 6) hungry++;
            if (m.energy() <= com.poseidon.sem_classsystem.needs.UnitNeeds.EXHAUSTED_AT) tired++;
            if (m.morale() < 30) shaken++;
            else if (m.morale() >= 85) highMorale++;
            if (m.sleeping()) asleep++;
        }
        if (!enabled) {
            return y;
        }
        boolean hov = mouseX >= x && mouseX < x + w && mouseY >= y && mouseY < y + 13;
        boolean act = this.filterMode == FilterMode.NEEDS;
        g.fill(x, y, x + w, y + 13, act ? 0xFF42280B : (hov ? 0xFF192A47 : COL_PANEL_DARK));
        g.fill(x, y + 12, x + w, y + 13, act ? COL_WARN : COL_BORDER);

        int cx = x + 4;
        g.drawString(this.font, "NEEDS:", cx, y + 2, COL_ACCENT, false);
        cx += this.font.width("NEEDS: ");

        if (starving > 0) {
            String t = starving + " Starv";
            g.drawString(this.font, t, cx, y + 2, COL_BAD, false);
            cx += this.font.width(t + "  ");
        }
        String hTxt = hungry + " Hungry";
        g.drawString(this.font, hTxt, cx, y + 2, hungry > 0 ? COL_WARN : COL_SUB, false);
        cx += this.font.width(hTxt + "  ");

        String eTxt = tired + " Tired";
        g.drawString(this.font, eTxt, cx, y + 2, tired > 0 ? COL_WARN : COL_SUB, false);
        cx += this.font.width(eTxt + "  ");

        String mTxt = shaken + " Shaken";
        g.drawString(this.font, mTxt, cx, y + 2, shaken > 0 ? COL_BAD : COL_SUB, false);
        cx += this.font.width(mTxt + "  ");

        if (asleep > 0 && cx + 52 < x + w) {
            String zTxt = asleep + " Rest";
            g.drawString(this.font, zTxt, cx, y + 2, 0xFF9EA8E8, false);
            cx += this.font.width(zTxt + "  ");
        }
        if (highMorale > 0 && cx + 48 < x + w) {
            String bTxt = highMorale + " HighM";
            g.drawString(this.font, bTxt, cx, y + 2, 0xFF55FFEE, false);
        }

        String pill = act ? "[ALL]" : "[FILTER]";
        int pw = this.font.width(pill);
        if (cx + pw + 6 <= x + w) {
            g.drawString(this.font, pill, x + w - pw - 4, y + 2, act ? COL_ACCENT_HI : COL_SUB, false);
        }

        addClick(x, y, w, 13, () -> {
            this.filterMode = (this.filterMode == FilterMode.NEEDS) ? FilterMode.ALL : FilterMode.NEEDS;
            this.scroll = 0;
        });
        return y + 15;
    }

    private void renderSupplyPills(GuiGraphics g, UnitMarker m, int x, int y) {
        g.fill(x, y, x + 17, y + 10, m.hasMedical() ? 0xFF3B1822 : 0xFF111A2C);
        g.drawCenteredString(this.font, m.hasMedical() ? "+M" : "-M", x + 8, y + 1, m.hasMedical() ? 0xFFF472B6 : COL_MUTED);
        g.fill(x + 19, y, x + 36, y + 10, m.hasFood() ? 0xFF362812 : 0xFF111A2C);
        g.drawCenteredString(this.font, m.hasFood() ? "+F" : "-F", x + 27, y + 1, m.hasFood() ? 0xFFFBBF24 : COL_MUTED);
    }

    private void renderStatusBadge(GuiGraphics g, UnitMarker m, int x, int y, int maxW) {
        String text = statusLabel(m);
        int col = COL_SUB;
        if (m.sleeping()) {
            col = 0xFF9EA8E8;
        } else if (m.hunger() >= 0 && m.hunger() <= 0) {
            text = "STARVING";
            col = COL_BAD;
        } else if (m.hunger() >= 0 && m.morale() < 30) {
            text = "SHAKEN";
            col = COL_BAD;
        } else if (m.hunger() >= 0 && (m.hunger() <= 6 || m.energy() <= com.poseidon.sem_classsystem.needs.UnitNeeds.EXHAUSTED_AT)) {
            text = m.hunger() <= 6 ? "HUNGRY" : "TIRED";
            col = COL_WARN;
        } else if (m.dutyMode() != 0) {
            col = COL_ACCENT_HI;
        } else if (m.orderOrd() >= 0 && m.orderOrd() < OrderType.values().length) {
            col = switch (OrderType.values()[m.orderOrd()]) {
                case FOLLOW_COMMANDER, FREE_FIRE -> COL_OK;
                case HOLD_POSITION -> COL_CYAN;
                case CEASE_FIRE -> COL_BAD;
                default -> COL_SUB;
            };
        }
        String label = this.font.plainSubstrByWidth(text, maxW);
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
            if (this.openApp == App.POOLS) {
                this.poolQuery = "";
                this.poolRightScroll = 0;
            } else {
                this.searchQuery = "";
                this.scroll = 0;
            }
            UiSounds.click();
            return true;
        }
        if (this.searchBoxRect != null && hitRect(mouseX, mouseY, this.searchBoxRect)) {
            this.searchFocused = true;
            this.orgInputFocused = false;
            UiSounds.click();
            return true;
        }
        if (this.orgInputRect != null && hitRect(mouseX, mouseY, this.orgInputRect)) {
            this.orgInputFocused = true;
            this.searchFocused = false;
            UiSounds.click();
            return true;
        }
        this.searchFocused = false;
        this.orgInputFocused = false;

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
            for (int[] depot : this.radarDepots) {
                if (Math.abs(mouseX - depot[0]) <= 5 && Math.abs(mouseY - depot[1]) <= 5) {
                    BlockPos pad = new BlockPos(depot[2], depot[3], depot[4]);
                    this.selectedRadarDepot = pad;
                    this.radarChunkX = pad.getX() >> 4;
                    this.radarChunkZ = pad.getZ() >> 4;
                    this.radarChunkSelected = true;
                    showFeedback("Depot [" + pad.getX() + ", " + pad.getZ() + "]", COL_OK);
                    UiSounds.click();
                    return true;
                }
            }
            int gridChunks = RADAR_RADIUS_CHUNKS * 2 + 1;
            int cellPx = this.radarBoxSize / Math.max(1, gridChunks);
            int dx = (int) ((mouseX - this.radarBoxX) / Math.max(1, cellPx)) - RADAR_RADIUS_CHUNKS;
            int dz = (int) ((mouseY - this.radarBoxY) / Math.max(1, cellPx)) - RADAR_RADIUS_CHUNKS;
            this.radarChunkX = this.radarCenterCX + dx;
            this.radarChunkZ = this.radarCenterCZ + dz;
            this.radarChunkSelected = true;
            this.selectedRadarDepot = null;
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
        if (this.openApp == App.POOLS) {
            int step = (int) Math.round(delta * 20);
            if (mouseX < this.contentX + this.contentW * 0.45F && this.poolLeftH > 0) {
                this.poolLeftScroll = Mth.clamp(this.poolLeftScroll - step, 0, this.maxPoolLeftScroll);
                return true;
            }
            if (this.poolRightH > 0) {
                this.poolRightScroll = Mth.clamp(this.poolRightScroll - step, 0, this.maxPoolRightScroll);
                return true;
            }
        }
        if (this.openApp == App.DEPLOY && this.wpH > 0
                && mouseX >= this.contentX && mouseX < this.contentX + this.contentW * 0.46F
                && mouseY >= this.wpTop && mouseY < this.wpTop + this.wpH) {
            this.wpScroll = Mth.clamp(this.wpScroll - (int) Math.round(delta * 20), 0, this.maxWpScroll);
            return true;
        }
        if (this.openApp == App.SQUAD && this.squadOrgMode && this.maxOrgScroll > 0
                && mouseX >= this.contentX + this.contentW * 0.60F
                && mouseY >= this.orgTop && mouseY < this.orgTop + this.orgH) {
            this.orgScroll = Mth.clamp(this.orgScroll - (int) Math.round(delta * 18), 0, this.maxOrgScroll);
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
        if (this.openApp == App.POOLS && this.searchFocused) {
            if (Character.isLetterOrDigit(codePoint) || codePoint == ' ' || codePoint == '-'
                    || codePoint == '_' || codePoint == ':' || codePoint == '/') {
                if (this.poolQuery.length() < 36) {
                    this.poolQuery += codePoint;
                    this.poolRightScroll = 0;
                }
                return true;
            }
        }
        if (this.openApp == App.SQUAD && this.orgInputFocused) {
            if (Character.isLetterOrDigit(codePoint) || codePoint == ' ' || codePoint == '-' || codePoint == '_') {
                if (this.orgNameInput.length() < 18) {
                    this.orgNameInput += codePoint;
                }
                return true;
            }
        }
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
        if (this.openApp == App.POOLS && this.searchFocused) {
            if (keyCode == 259 && !this.poolQuery.isEmpty()) {
                this.poolQuery = this.poolQuery.substring(0, this.poolQuery.length() - 1);
                this.poolRightScroll = 0;
                return true;
            }
            if (keyCode == 256 || keyCode == 257) {
                if (keyCode == 256 && !this.poolQuery.isEmpty()) this.poolQuery = "";
                this.searchFocused = false;
                return true;
            }
            return true;
        }
        if (this.openApp == App.SQUAD && this.orgInputFocused) {
            if (keyCode == 259 && !this.orgNameInput.isEmpty()) {
                this.orgNameInput = this.orgNameInput.substring(0, this.orgNameInput.length() - 1);
                return true;
            }
            if (keyCode == 256 || keyCode == 257) {
                if (keyCode == 256 && !this.orgNameInput.isEmpty()) this.orgNameInput = "";
                this.orgInputFocused = false;
                return true;
            }
            return true;
        }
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
        if (keyCode == 50 && com.poseidon.sem_classsystem.compat.sbw.SbwCompat.isLoaded()) {
            switchApp(App.FLEET); return true;
        }
        if (keyCode == 51) { switchApp(App.RADAR); return true; }
        if (keyCode == 52) { switchApp(App.DEPLOY); return true; }
        if (keyCode == 53) { switchApp(App.INTEL); return true; }
        if (keyCode == 54 && com.poseidon.sem_classsystem.compat.sbw.SbwCompat.isLoaded()) {
            switchApp(App.POOLS); return true;
        }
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
            case NEEDS -> own.removeIf(m -> !hasNeedsIssue(m));
            case MAGE -> own.removeIf(m -> !isMageClass(m));
            case DUTY -> own.removeIf(m -> m.dutyMode() == 0 && !m.sleeping());
            case FOLLOW -> own.removeIf(m -> m.dutyMode() != 0 || m.sleeping());
            default -> {}
        }
        if (!this.squadFilterId.isEmpty()) {
            own.removeIf(m -> !this.squadFilterId.equals(m.squad()));
        } else if (!this.brigadeFilterId.isEmpty()) {
            var b = UnitMarkerStore.brigadeById(this.brigadeFilterId);
            String bName = b != null ? b.name() : this.brigadeFilterId;
            Set<String> memberSquads = new java.util.HashSet<>();
            for (var sq : UnitMarkerStore.squads()) {
                if (this.brigadeFilterId.equals(sq.brigadeId())) memberSquads.add(sq.id());
            }
            own.removeIf(m -> !memberSquads.contains(m.squad()) && !bName.equalsIgnoreCase(m.brigade()));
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
        int[] raw = ids.stream().mapToInt(Integer::intValue).toArray();
        SemcsNetwork.CHANNEL.sendToServer(new com.poseidon.sem_classsystem.network.PacketSquadAction(
                com.poseidon.sem_classsystem.network.PacketSquadAction.Action.ORDER_UNITS_FORMATION,
                "", "", order.ordinal(), raw));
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

    private static boolean hasNeedsIssue(UnitMarker m) {
        return m.hunger() >= 0
                && (m.hunger() <= 10
                        || m.energy() <= 6
                        || m.morale() < 50
                        || m.sleeping());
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

    private static int withAlpha(int argb, int alpha) {
        return ((alpha & 0xFF) << 24) | (argb & 0x00FFFFFF);
    }

    private static int blendColor(int baseArgb, int tintArgb, float t) {
        int r = Math.round(Mth.lerp(t, (baseArgb >>> 16) & 0xFF, (tintArgb >>> 16) & 0xFF));
        int g = Math.round(Mth.lerp(t, (baseArgb >>> 8) & 0xFF, (tintArgb >>> 8) & 0xFF));
        int b = Math.round(Mth.lerp(t, baseArgb & 0xFF, tintArgb & 0xFF));
        return (baseArgb & 0xFF000000) | (Mth.clamp(r, 0, 255) << 16)
                | (Mth.clamp(g, 0, 255) << 8) | Mth.clamp(b, 0, 255);
    }
}
