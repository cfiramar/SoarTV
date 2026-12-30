package io.soartv;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapShader;
import android.graphics.Canvas;
import android.graphics.ColorMatrixColorFilter;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.RectF;
import android.text.TextPaint;
import android.text.TextUtils;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Set;

/**
 * Encapsulates Gaming Screen vertical 5-column grid construction, Gaming Settings Side-Shelf construction,
 * controller/PC status banner rendering, and zero-allocation Canvas rendering for {@link HomeView}.
 *
 * <p><b>Why:</b> Isolates Gaming Hub UI composition — a dense 5-column vertically scrolled Games &amp; HDMI
 * Consoles grid paired with an App-Shelf-style left Liquid Glass Settings Side-Shelf for all streaming,
 * PC, controller, and HDMI controls — into a single-responsibility collaborator with zero per-frame heap
 * allocations and 100% headless Desktop JVM testability.
 *
 * <p><b>What:</b> Provides pure grid/shelf geometry, scroll, trigger, reorder, and item-assembly helpers
 * alongside {@link #buildGamingGridItems}, {@link #buildGamingShelfItems}, {@link #drawGamingStatusBanner},
 * {@link #drawGamingGridCard}, and {@link #drawGamingShelfTile}.
 */
public final class GamingScreenRenderer {

    /** Number of columns in the vertically scrolled Gaming grid (matches Apps screen 5-column density). */
    public static final int GRID_COLUMNS = 5;
    /** Standard 16:9 card width in 1920x1080 virtual units: {@code 80 + 5*324 + 4*35 = 1840} (exact margin alignment). */
    public static final float GRID_CARD_W = 324f;
    /** Standard 16:9 card height in virtual units ({@code 324 * 9 / 16 = 182.25}). */
    public static final float GRID_CARD_H = 182f;
    /** Horizontal gap between grid cards in virtual units. */
    public static final float GRID_GAP_X = 35f;
    /** Total vertical stride per grid row (card + title + subtitle + comfortable clearance). */
    public static final float GRID_ROW_H = 264f;
    /** Corner radius of each grid card in virtual units. */
    public static final float GRID_CARD_RADIUS = 18f;
    /** Focused card scale growth ({@code 1.08x}, matching Apps grid so adjacent cards stay well-separated). */
    public static final float GRID_FOCUS_GROW = 0.08f;

    /** Number of simultaneously visible tiles inside the vertical Gaming Settings Side-Shelf. */
    public static final int SHELF_VISIBLE_COUNT = 6;
    /** Width of each horizontal control tile inside the Gaming Settings Side-Shelf (virtual units). */
    public static final float SHELF_TILE_W = 360f;
    /** Height of each horizontal control tile inside the Gaming Settings Side-Shelf (virtual units). */
    public static final float SHELF_TILE_H = 114f;
    /** Vertical gap between Gaming Settings Side-Shelf tiles (virtual units). */
    public static final float SHELF_TILE_GAP = 18f;
    /** Corner radius of Gaming Settings Side-Shelf tiles (virtual units). */
    public static final float SHELF_TILE_RADIUS = 20f;
    /** Focus growth factor for Gaming Settings Side-Shelf tiles. */
    public static final float SHELF_FOCUS_GROW = 0.06f;
    /** Uniform inner margin between the frosted platter and the focused tile edge (virtual units). */
    public static final float SHELF_INNER_MARGIN = 18f;

    private static final float SCREEN_MARGIN = 80f;

    /**
     * Immutable entry displayed inside the 5-column vertical Gaming grid (strictly games, optional
     * HDMI gaming consoles, and the conditional inline Hidden toggle — never settings cards).
     */
    public static final class GamingGridItem {
        public static final int KIND_CONSOLE = 0;
        public static final int KIND_GAME = 1;
        public static final int KIND_HIDDEN_TOGGLE = 2;

        public final int kind;
        public final GamingZone.GameItem gameItem;
        public final HomeView.ActionCard consoleCard;

        public GamingGridItem(int kind, GamingZone.GameItem gameItem, HomeView.ActionCard consoleCard) {
            this.kind = kind;
            this.gameItem = gameItem;
            this.consoleCard = consoleCard;
        }

        /**
         * Returns {@code true} only for active, visible games that may be reordered via Hold OK.
         */
        public boolean isReorderableGame() {
            return kind == KIND_GAME
                    && gameItem != null
                    && !gameItem.hidden
                    && !GamingZone.HIDDEN_TILE_ID.equals(gameItem.id);
        }
    }

    /**
     * Reusable zero-allocation metadata carrier populated by {@link #drawGameBrowserCard}.
     */
    static final class CardMeta {
        String title = "";
        String subtitle = "";
        boolean grayedOut = false;
    }

    /** Callback used by {@link #drawGameBrowserCard} and {@link #drawGamingShelfTile} to resolve cached shaders/bitmaps. */
    interface CardDrawCallbacks {
        LinearGradient cachedGradient(int colorTop, int colorBottom, RectF cell);
        void coverImage(Canvas c, Bitmap bmp, BitmapShader shader, RectF cell, float radius, float alpha);
        void onGameArtworkDecoded();
    }

    private final CardMeta reusableMeta = new CardMeta();

    /**
     * Creates a new {@link GamingScreenRenderer} without allocating Android graphics stubs in the constructor.
     */
    public GamingScreenRenderer() {
    }

    /**
     * Returns the left X coordinate of the 5-column Gaming grid, aligned cleanly to the standard
     * {@code 80 * k} screen margin so the grid spans {@code 80..1840 * k} seamlessly below the status banner.
     */
    public static float computeGridLeft(float screenWidth, float k) {
        return SCREEN_MARGIN * k;
    }

    /**
     * Returns {@code true} when pressing {@code dx} from {@code gridIndex} crosses the shelf edge
     * (column {@code 0} pressing Left in LTR or Right in RTL, or any edge press when the grid is empty).
     */
    public static boolean canOpenGamingShelfFromIndex(int gridIndex, int dx, boolean isRtl) {
        boolean edgeDir = isRtl ? (dx > 0) : (dx < 0);
        if (!edgeDir) return false;
        if (gridIndex < 0) return true;
        return (gridIndex % GRID_COLUMNS) == 0;
    }

    /**
     * Computes the target vertical scroll offset for the 5-column Gaming grid so row {@code 0}
     * (and row {@code 1} when comfortably framed) keep the Controller &amp; PC status banner visible,
     * deeper rows scroll smoothly with upcoming rows peeking below, and the final row clamps cleanly
     * to {@code maxScroll} with zero trailing empty gap.
     *
     * @param focusedIndex   Currently focused grid index ({@code 0..totalItems-1}).
     * @param totalItems     Total tiles in the vertical grid.
     * @param gridTopRelY    Vertical offset from the top of the scrolling viewport to row 0 (i.e. status banner height).
     * @param viewportHeight Available vertical viewport height below the top bar.
     * @param k              Display scale factor ({@code width / 1920f}).
     * @return Clamped vertical scroll offset in pixels.
     */
    public static float computeGridScrollTargetY(
            int focusedIndex,
            int totalItems,
            float gridTopRelY,
            float viewportHeight,
            float k) {
        if (totalItems <= 0 || viewportHeight <= 0f) return 0f;
        int rows = (totalItems + GRID_COLUMNS - 1) / GRID_COLUMNS;
        float rowH = GRID_ROW_H * k;
        float bottomPad = 36f * k;
        float totalContentH = gridTopRelY + rows * rowH + bottomPad;
        float maxScroll = Math.max(0f, totalContentH - viewportHeight);
        if (maxScroll <= 0.5f) return 0f;

        int clampedIdx = Math.max(0, Math.min(totalItems - 1, focusedIndex));
        int focusedRow = clampedIdx / GRID_COLUMNS;
        if (focusedRow <= 0) return 0f;

        float rowTop = gridTopRelY + focusedRow * rowH;
        // Keep the status banner stationary while browsing upper rows that already sit comfortably inside the viewport
        if (focusedRow == 1 && (rowTop + rowH) <= (viewportHeight - 100f * k)) {
            return 0f;
        }
        float desiredAnchorY = (viewportHeight - rowH) * 0.45f;
        return Math.max(0f, Math.min(maxScroll, rowTop - desiredAnchorY));
    }

    /**
     * Computes the first visible slot index for the vertical Gaming Settings Side-Shelf window so the
     * focused setting remains visible without jumping unnecessarily.
     */
    public static int computeShelfFirstVisible(int currentFirst, int focusedIndex, int totalItems, int visibleCount) {
        if (totalItems <= 0 || visibleCount <= 0) return 0;
        int n = Math.min(totalItems, visibleCount);
        int maxFirst = Math.max(0, totalItems - n);
        int idx = Math.max(0, Math.min(totalItems - 1, focusedIndex));
        int first = Math.max(0, Math.min(maxFirst, currentFirst));
        if (idx < first) first = idx;
        else if (idx >= first + n) first = idx - n + 1;
        return Math.max(0, Math.min(maxFirst, first));
    }

    /**
     * Computes the 2D swap target index when reordering a game inside the 5-column vertical grid
     * ({@code ±1} horizontally, {@code ±GRID_COLUMNS} vertically), refusing swaps with HDMI consoles,
     * the inline Hidden toggle tile, or expanded hidden games.
     *
     * @return Valid swap index, or {@code -1} if the move is out of bounds or not a reorderable game.
     */
    public static int computeGamingReorderTargetIndex(
            List<GamingGridItem> items,
            int currentIndex,
            int dx,
            int dy) {
        if (items == null || currentIndex < 0 || currentIndex >= items.size()) return -1;
        GamingGridItem cur = items.get(currentIndex);
        if (cur == null || !cur.isReorderableGame()) return -1;
        int delta = 0;
        if (dy != 0) {
            delta = dy > 0 ? GRID_COLUMNS : -GRID_COLUMNS;
        } else if (dx != 0) {
            delta = dx > 0 ? 1 : -1;
        }
        if (delta == 0) return -1;
        int target = currentIndex + delta;
        if (target < 0 || target >= items.size()) return -1;
        GamingGridItem dst = items.get(target);
        if (dst == null || !dst.isReorderableGame()) return -1;
        return target;
    }

    /**
     * Pure headless-safe assembly of unified Gaming grid items (HDMI consoles first, then visible games,
     * then optional Hidden toggle tile and expanded hidden games). Never includes settings/control cards.
     *
     * @return Updated {@code showHiddenInline} flag (reset to {@code false} if no hidden games exist).
     */
    public static boolean assembleGamingGridItemsPure(
            List<HomeView.ActionCard> consoleCards,
            List<GamingZone.GameItem> visibleGames,
            List<GamingZone.GameItem> tempHiddenGames,
            boolean showHiddenInline,
            String hiddenLabel,
            List<GamingGridItem> outItems) {
        outItems.clear();
        if (consoleCards != null) {
            for (HomeView.ActionCard card : consoleCards) {
                if (card != null) {
                    outItems.add(new GamingGridItem(GamingGridItem.KIND_CONSOLE, null, card));
                }
            }
        }
        if (visibleGames != null) {
            for (GamingZone.GameItem g : visibleGames) {
                if (g != null) {
                    outItems.add(new GamingGridItem(GamingGridItem.KIND_GAME, g, null));
                }
            }
        }
        boolean nextShowHidden = showHiddenInline;
        if (tempHiddenGames != null && !tempHiddenGames.isEmpty()) {
            String lbl = (hiddenLabel != null && !hiddenLabel.isEmpty() ? hiddenLabel : "Hidden")
                    + " (" + tempHiddenGames.size() + ")";
            GamingZone.GameItem toggleTile = new GamingZone.GameItem(
                    GamingZone.HIDDEN_TILE_ID, lbl, "hidden_tile", "", false);
            outItems.add(new GamingGridItem(GamingGridItem.KIND_HIDDEN_TOGGLE, toggleTile, null));
            if (nextShowHidden) {
                for (GamingZone.GameItem hg : tempHiddenGames) {
                    if (hg != null) {
                        outItems.add(new GamingGridItem(GamingGridItem.KIND_GAME, hg.withHidden(true), null));
                    }
                }
            }
        } else {
            nextShowHidden = false;
        }
        return nextShowHidden;
    }

    /**
     * Pure headless-safe builder for the 8 Gaming Settings Side-Shelf controls (all 7 Streaming &amp; PC
     * Controls + Controllers &amp; Pairing shortcut) with live status subtitles and zero Moonlight branding.
     */
    public static List<HomeView.ActionCard> buildGamingShelfItemsPure(
            String resolution,
            int fps,
            int bitrateMbps,
            int connectedControllers,
            boolean pcOnline,
            boolean pcHdmi) {
        List<HomeView.ActionCard> items = new ArrayList<>(8);
        String streamSummary = ModalOverlayRenderer.StreamQualityModalState.formatCompactSummary(
                resolution, fps, bitrateMbps);
        String ctrlSub = connectedControllers > 0
                ? (connectedControllers + " Connected")
                : "Pair & Manage";
        String wakeSub = pcOnline
                ? (pcHdmi ? "PC Online · HDMI" : "PC Online · Wireless")
                : "Wireless / Auto HDMI";

        items.add(new HomeView.ActionCard(
                "gaming_stream_settings",
                "Stream Quality & Settings",
                streamSummary,
                "sliders",
                0xFF334155, 0xFF0F172A, null));
        items.add(new HomeView.ActionCard(
                "gaming_controllers_shortcut",
                "Controllers & Pairing",
                ctrlSub,
                "gamepad",
                0xFF4338CA, 0xFF312E81, null));
        items.add(new HomeView.ActionCard(
                "gaming_wake",
                "Wake Gaming PC",
                wakeSub,
                "power",
                0xFF2563EB, 0xFF1D4ED8, null));
        items.add(new HomeView.ActionCard(
                "gaming_sync",
                "Sync Library with PC",
                "Refresh PC games",
                "sparkles",
                0xFF059669, 0xFF047857, null));
        items.add(new HomeView.ActionCard(
                "gaming_launch:steam_bigpicture",
                "Steam Big Picture",
                "Console-style Steam UI",
                "gamepad",
                0xFF1E3A8A, 0xFF172554, null));
        items.add(new HomeView.ActionCard(
                "gaming_launch:desktop",
                "Windows Desktop",
                "Stream full PC desktop",
                "tv",
                0xFF0F766E, 0xFF134E4A, null));
        items.add(new HomeView.ActionCard(
                "gaming_hdmi_ports",
                "HDMI Ports Setup",
                "Consoles & Laptop HDMI",
                "hdmi",
                0xFF7C3AED, 0xFF4C1D95, null));
        items.add(new HomeView.ActionCard(
                "gaming_hub",
                "Manage Games & PIN",
                "Windows Hello & hide",
                "settings",
                0xFF4F46E5, 0xFF3730A3, null));
        return items;
    }

    /**
     * Populates the localized 8-item Gaming Settings Side-Shelf list with live stream quality,
     * connected controller count, and PC status subtitles.
     */
    void buildGamingShelfItems(
            Context c,
            GamingZone.LaptopStatus gamingStatus,
            List<HomeView.ActionCard> outShelf) {
        outShelf.clear();
        int connectedCtrls = ControllerManager.getConnectedPhysicalControllers(c).size();
        boolean pcOnline = gamingStatus != null && gamingStatus.awake;
        boolean pcHdmi = gamingStatus != null && gamingStatus.hdmiConnected;
        String streamSummary = ModalOverlayRenderer.StreamQualityModalState.formatCompactSummary(
                Prefs.gamingResolution(), Prefs.gamingFps(), Prefs.gamingBitrateMbps());
        String ctrlSub = connectedCtrls > 0
                ? (connectedCtrls + " " + Ui.tr("Connected"))
                : Ui.tr("Pair & Manage");
        String wakeSub = pcOnline
                ? (pcHdmi ? Ui.tr("PC Online · HDMI") : Ui.tr("PC Online · Wireless"))
                : Ui.tr("Wireless / Auto HDMI");

        outShelf.add(new HomeView.ActionCard(
                "gaming_stream_settings",
                Ui.tr("Stream Quality & Settings"),
                streamSummary,
                "sliders",
                0xFF334155, 0xFF0F172A, null));
        outShelf.add(new HomeView.ActionCard(
                "gaming_controllers_shortcut",
                Ui.tr("Controllers & Pairing"),
                ctrlSub,
                "gamepad",
                0xFF4338CA, 0xFF312E81, null));
        outShelf.add(new HomeView.ActionCard(
                "gaming_wake",
                Ui.tr("Wake Gaming PC"),
                wakeSub,
                "power",
                0xFF2563EB, 0xFF1D4ED8, null));
        outShelf.add(new HomeView.ActionCard(
                "gaming_sync",
                Ui.tr("Sync Library with PC"),
                Ui.tr("Refresh PC games"),
                "sparkles",
                0xFF059669, 0xFF047857, null));
        outShelf.add(new HomeView.ActionCard(
                "gaming_launch:steam_bigpicture",
                Ui.tr("Steam Big Picture"),
                Ui.tr("Console-style Steam UI"),
                "gamepad",
                0xFF1E3A8A, 0xFF172554, null));
        outShelf.add(new HomeView.ActionCard(
                "gaming_launch:desktop",
                Ui.tr("Windows Desktop"),
                Ui.tr("Stream full PC desktop"),
                "tv",
                0xFF0F766E, 0xFF134E4A, null));
        outShelf.add(new HomeView.ActionCard(
                "gaming_hdmi_ports",
                Ui.tr("HDMI Ports Setup"),
                Ui.tr("Consoles & Laptop HDMI"),
                "hdmi",
                0xFF7C3AED, 0xFF4C1D95, null));
        outShelf.add(new HomeView.ActionCard(
                "gaming_hub",
                Ui.tr("Manage Games & PIN"),
                Ui.tr("Windows Hello & hide"),
                "settings",
                0xFF4F46E5, 0xFF3730A3, null));
    }

    /**
     * Builds the unified vertically scrolled Gaming grid items (HDMI Consoles + sorted Games Library
     * + conditional inline Hidden tile &amp; games). All settings live in the Gaming Side-Shelf instead.
     *
     * @return Updated {@code showHiddenGamesInline} state.
     */
    boolean buildGamingGridItems(
            Context c,
            GamingZone.LaptopStatus gamingStatus,
            boolean showHiddenGamesInline,
            List<GamingGridItem> outItems) {
        Set<String> permHiddenGames = GamingZone.getPermanentlyHiddenGameIds(c);
        List<GamingZone.GameItem> allGames = filterVisibleGames(
                gamingStatus != null ? gamingStatus.games : Collections.emptyList(),
                permHiddenGames);
        if (allGames.isEmpty()) {
            allGames = filterVisibleGames(GamingZone.defaultGameCatalog(), permHiddenGames);
        }
        List<String> gameOrder = GamingZone.getGameOrder(c);
        GamingZone.sortGamesByLastPlayed(allGames, gameOrder);

        List<GamingZone.GameItem> tempHiddenGames = GamingZone.getTemporarilyHiddenGames(c);
        if (!tempHiddenGames.isEmpty()) {
            GamingZone.sortGamesByLastPlayed(tempHiddenGames, gameOrder);
        }

        List<HomeApps.Item> consoleInputs = GamingZone.getConnectedConsoles(c);
        List<HomeView.ActionCard> consoleCards = Collections.emptyList();
        if (!consoleInputs.isEmpty()) {
            consoleCards = new ArrayList<>(consoleInputs.size());
            for (HomeApps.Item cin : consoleInputs) {
                String sig = cin.connected
                        ? Ui.tr("HDMI Connected")
                        : Ui.tr("Standby");
                consoleCards.add(new HomeView.ActionCard(
                        "gaming_console:" + cin.key,
                        cin.label,
                        sig,
                        "gamepad",
                        cin.connected ? 0xFF2563EB : 0xFF334155,
                        cin.connected ? 0xFF1D4ED8 : 0xFF0F172A,
                        cin));
            }
        }
        return assembleGamingGridItemsPure(
                consoleCards, allGames, tempHiddenGames, showHiddenGamesInline, Ui.tr("Hidden"), outItems);
    }

    /**
     * Filters a raw list of PC/Steam games to exclude inline-hidden items, permanently hidden IDs, and
     * internal {@code "system"} pseudo-entries.
     *
     * @param rawGames      Source game catalog list.
     * @param permHiddenIds Set of permanently hidden game IDs.
     * @return Filtered list of visible games.
     */
    public static List<GamingZone.GameItem> filterVisibleGames(
            List<GamingZone.GameItem> rawGames,
            Set<String> permHiddenIds) {
        if (rawGames == null || rawGames.isEmpty()) return new ArrayList<>();
        Set<String> perm = permHiddenIds != null ? permHiddenIds : Collections.emptySet();
        List<GamingZone.GameItem> visible = new ArrayList<>(rawGames.size());
        for (GamingZone.GameItem g : rawGames) {
            if (g != null && !g.hidden && !perm.contains(g.id) && !"system".equals(g.category)) {
                visible.add(g);
            }
        }
        return visible;
    }

    /**
     * Formats the subtitle shown underneath a game card on the Gaming screen.
     *
     * @param g            Game item.
     * @param hiddenLabel  Localized {@code "Hidden"} label.
     * @param recentLabel  Localized {@code "Recently Played"} label.
     * @return Formatted subtitle string with zero emojis.
     */
    public static String formatGameSubtitle(GamingZone.GameItem g, String hiddenLabel, String recentLabel) {
        if (g == null) return "";
        String base;
        if ("steam".equalsIgnoreCase(g.category)) {
            base = "Steam";
        } else if ("heroic".equalsIgnoreCase(g.category)) {
            base = "Heroic Games";
        } else if ("epic".equalsIgnoreCase(g.category) || "legendary".equalsIgnoreCase(g.category)) {
            base = "Epic Games";
        } else {
            base = "PC Game";
        }
        if (g.hidden) {
            return base + " \u00B7 " + (hiddenLabel != null ? hiddenLabel : "Hidden");
        }
        if (g.lastPlayedAt > 0) {
            return base + " \u00B7 " + (recentLabel != null ? recentLabel : "Recently Played");
        }
        return base;
    }

    /**
     * Determines whether a controller or PC status pill should wrap onto the next banner line.
     *
     * @param curX       Current horizontal cursor X.
     * @param pillW      Width of the next status pill.
     * @param maxRight   Right content boundary X.
     * @param leftMargin Left content margin X.
     * @return {@code true} if the pill overflows {@code maxRight} and is not the first pill on the line.
     */
    public static boolean shouldWrapPillToNextLine(float curX, float pillW, float maxRight, float leftMargin) {
        return curX + pillW > maxRight && curX > leftMargin;
    }

    /**
     * Renders the Gaming status banner (connected controller pills with rainbow color circles and charging
     * lightning bolts + Gaming PC online/battery/charging pill) with zero per-frame object allocations.
     *
     * @return Next vertical Y coordinate below the banner.
     */
    float drawGamingStatusBanner(
            Context ctx,
            Canvas c,
            float y,
            int w,
            float k,
            float marginVirtual,
            GamingZone.LaptopStatus gamingStatus,
            boolean isDark,
            int lDimColor,
            Paint fill,
            Paint border,
            Paint lSubTabOn,
            RectF tmp) {
        float left = marginVirtual * k;
        List<ControllerManager.ControllerInfo> controllers = ControllerManager.getConnectedPhysicalControllers(ctx);
        boolean ctrlConnected = !controllers.isEmpty();
        boolean pcOnline = gamingStatus != null && gamingStatus.awake;
        boolean pcHdmi = gamingStatus != null && gamingStatus.hdmiConnected;
        int pcBattery = gamingStatus != null ? gamingStatus.batteryPercent : -1;
        boolean pcCharging = gamingStatus != null && gamingStatus.charging;
        boolean pcFull = gamingStatus != null && (gamingStatus.batteryFull || (pcCharging && pcBattery >= 100));
        boolean pcSunshineRunning = gamingStatus == null || gamingStatus.sunshineRunning;
        boolean pcSunshineCtrlReady = gamingStatus != null && gamingStatus.sunshinePowerControlReady;
        String pcText = Ui.tr(GamingZone.formatPcConnectionStatus(
                pcOnline, pcHdmi, pcBattery, pcCharging, pcFull, pcSunshineRunning, pcSunshineCtrlReady));

        float pillH = 44 * k;
        float padX = 18 * k;
        float curX = left;
        float maxRight = w - marginVirtual * k;

        if (!ctrlConnected) {
            String ctrlSummary = Ui.tr(GamingZone.formatControllerCountSummary(0));
            float ctrlW = lSubTabOn.measureText(ctrlSummary) + 46 * k + padX * 2;
            tmp.set(curX, y, curX + ctrlW, y + pillH);
            fill.setShader(null);
            fill.setColor(isDark ? 0x26FFFFFF : 0x18000000);
            c.drawRoundRect(tmp, pillH / 2f, pillH / 2f, fill);
            int ctrlInk = isDark ? 0xFF98989D : lDimColor;
            Symbols.draw(ctx, c, "gamepad", tmp.left + padX + 12 * k, tmp.centerY(), 22 * k, ctrlInk);
            int prev = lSubTabOn.getColor();
            lSubTabOn.setColor(ctrlInk);
            c.drawText(ctrlSummary, tmp.left + padX + 34 * k, tmp.centerY() + Ui.halfCap(lSubTabOn), lSubTabOn);
            lSubTabOn.setColor(prev);
            curX += ctrlW + 16 * k;
        } else {
            for (ControllerManager.ControllerInfo ci : controllers) {
                String ctrlLabel = ControllerManager.formatControllerPillLabel(ci);
                float labelW = lSubTabOn.measureText(ctrlLabel);
                float circleDiameter = 22 * k;
                float circleRadius = circleDiameter / 2f;
                float ctrlBoltSize = 18 * k;
                float ctrlBoltGap = 6 * k;
                float pillW = padX + circleDiameter + 10 * k + labelW
                        + (ci.charging ? (ctrlBoltGap + ctrlBoltSize) : 0f) + padX;

                if (shouldWrapPillToNextLine(curX, pillW, maxRight, left)) {
                    curX = left;
                    y += pillH + 10 * k;
                }

                tmp.set(curX, y, curX + pillW, y + pillH);
                fill.setShader(null);
                fill.setColor(isDark ? ControllerManager.CONNECTED_PILL_BG_DARK : ControllerManager.CONNECTED_PILL_BG_LIGHT);
                c.drawRoundRect(tmp, pillH / 2f, pillH / 2f, fill);
                border.setColor(isDark ? ControllerManager.CONNECTED_PILL_BORDER_DARK : ControllerManager.CONNECTED_PILL_BORDER_LIGHT);
                c.drawRoundRect(tmp, pillH / 2f, pillH / 2f, border);

                float circleCx = tmp.left + padX + circleRadius;
                float circleCy = tmp.centerY();
                fill.setColor(ci.color);
                c.drawCircle(circleCx, circleCy, circleRadius, fill);
                border.setColor(isDark ? 0xCCFFFFFF : 0x55000000);
                c.drawCircle(circleCx, circleCy, circleRadius, border);

                if (ci.charging) {
                    int boltInk = ControllerManager.calculateContrastInk(ci.color);
                    ControllerManager.drawLightningBolt(c, circleCx, circleCy, circleRadius * 0.72f, boltInk);
                }

                int prev = lSubTabOn.getColor();
                int textInk = isDark ? ControllerManager.CONNECTED_PILL_TEXT_DARK : ControllerManager.CONNECTED_PILL_TEXT_LIGHT;
                float labelStartX = tmp.left + padX + circleDiameter + 10 * k;
                lSubTabOn.setColor(textInk);
                c.drawText(ctrlLabel, labelStartX, tmp.centerY() + Ui.halfCap(lSubTabOn), lSubTabOn);
                lSubTabOn.setColor(prev);
                if (ci.charging) {
                    Symbols.draw(ctx, c, "bolt",
                            labelStartX + labelW + ctrlBoltGap + ctrlBoltSize / 2f,
                            tmp.centerY(), ctrlBoltSize, textInk);
                }

                curX += pillW + 14 * k;
            }
        }

        boolean showPcChargingBolt = GamingZone.isPcBatteryChargingIndicatorNeeded(pcOnline, pcBattery, pcCharging, pcFull);
        float boltSize = 18 * k;
        float boltGap = 6 * k;
        float pcTextW = lSubTabOn.measureText(pcText);
        float pcW = pcTextW + (showPcChargingBolt ? (boltGap + boltSize) : 0f) + padX * 2;
        if (shouldWrapPillToNextLine(curX, pcW, maxRight, left)) {
            curX = left;
            y += pillH + 10 * k;
        }
        tmp.set(curX, y, curX + pcW, y + pillH);
        fill.setShader(null);
        fill.setColor(pcOnline
                ? (isDark ? ControllerManager.CONNECTED_PILL_BG_DARK : ControllerManager.CONNECTED_PILL_BG_LIGHT)
                : (isDark ? 0x26FFFFFF : 0x18000000));
        c.drawRoundRect(tmp, pillH / 2f, pillH / 2f, fill);
        if (pcOnline) {
            border.setColor(isDark ? ControllerManager.CONNECTED_PILL_BORDER_DARK : ControllerManager.CONNECTED_PILL_BORDER_LIGHT);
            c.drawRoundRect(tmp, pillH / 2f, pillH / 2f, border);
        }
        int prev = lSubTabOn.getColor();
        int pcInk = pcOnline
                ? (isDark ? ControllerManager.CONNECTED_PILL_TEXT_DARK : ControllerManager.CONNECTED_PILL_TEXT_LIGHT)
                : (isDark ? 0xFF98989D : lDimColor);
        lSubTabOn.setColor(pcInk);
        c.drawText(pcText, tmp.left + padX, tmp.centerY() + Ui.halfCap(lSubTabOn), lSubTabOn);
        lSubTabOn.setColor(prev);
        if (showPcChargingBolt) {
            float boltCx = tmp.left + padX + pcTextW + boltGap + boltSize / 2f;
            Symbols.draw(ctx, c, "bolt", boltCx, tmp.centerY(), boltSize, pcInk);
        }
        return y + pillH + 22 * k;
    }

    private static CharSequence fastEllipsize(String text, TextPaint paint, float maxW) {
        if (text == null || text.isEmpty() || maxW <= 0f) return "";
        if (paint.measureText(text) <= maxW) return text;
        return TextUtils.ellipsize(text, paint, maxW, TextUtils.TruncateAt.END);
    }

    /**
     * Renders a single 16:9 card inside the 5-column vertical Gaming grid (game artwork, HDMI console,
     * or inline Hidden Games toggle tile) with zero per-frame object allocations.
     */
    void drawGamingGridCard(
            Context ctx,
            Canvas c,
            GamingGridItem item,
            RectF base,
            RectF cell,
            RectF tmp,
            float k,
            float focusAmount,
            boolean focused,
            boolean lifted,
            float wiggleAngle,
            boolean showHiddenGamesInline,
            boolean isDark,
            Paint fill,
            Paint imageFill,
            Paint veil,
            Paint rim,
            Paint shadowDeep,
            Shadows shadows,
            float deepBlurVirtual,
            Paint lCardTitle,
            Paint lCardMeta,
            TextPaint fitPaint,
            ColorMatrixColorFilter grayscaleDimFilter,
            CardDrawCallbacks callbacks) {
        if (item == null) return;
        float fc = Ui.clamp(focusAmount);
        float s = 1f + GRID_FOCUS_GROW * fc;
        float bw = base.width();
        float bh = base.height();
        float r0 = GRID_CARD_RADIUS * k;
        float r = r0 * s;
        float cx = base.centerX();
        float cy = base.centerY() - (6f * k * fc);
        cell.set(cx - bw * s / 2f, cy - bh * s / 2f, cx + bw * s / 2f, cy + bh * s / 2f);

        if (lifted) {
            c.save();
            c.rotate(wiggleAngle, cx, cy);
        }

        // Elevated drop shadow scaled cleanly from cached resting shadow geometry
        c.save();
        c.translate(cx, cy);
        c.scale(s, s);
        tmp.set(-bw / 2f, -bh / 2f, bw / 2f, bh / 2f);
        tmp.offset(0f, (8f + 12f * fc) * k);
        shadowDeep.setColor(Ui.alpha(isDark ? 0xFF000000 : 0xFF282C36,
                isDark ? (0.30f + 0.32f * fc) : (0.10f + 0.16f * fc)));
        shadows.draw(c, tmp, r0, deepBlurVirtual * k, shadowDeep);
        c.restore();

        String title;
        String sub;
        boolean grayedOut = false;

        if (item.kind == GamingGridItem.KIND_CONSOLE && item.consoleCard != null) {
            HomeView.ActionCard act = item.consoleCard;
            fill.setShader(null);
            fill.setColor(0xFF1E293B);
            c.drawRoundRect(cell, r, r, fill);
            fill.setShader(callbacks.cachedGradient(act.colorTop, act.colorBottom, cell));
            fill.setAlpha(255);
            c.drawRoundRect(cell, r, r, fill);
            fill.setShader(null);
            Symbols.draw(ctx, c, act.symbol, cell.centerX(), cell.centerY(), 44 * k * s, 0xF2FFFFFF);
            title = act.title;
            sub = act.subtitle;
        } else {
            CardMeta meta = drawGameBrowserCard(
                    ctx, c, item.gameItem, cell, r, k, s, showHiddenGamesInline,
                    fill, imageFill, veil, grayscaleDimFilter, callbacks);
            title = meta.title;
            sub = meta.subtitle;
            grayedOut = meta.grayedOut;
        }

        if (focused || fc > 0.05f) {
            rim.setShader(null);
            rim.setColor(Ui.alpha(0xFFFFFFFF, focused ? 1f : fc));
            rim.setStrokeWidth(2.8f * k);
            c.drawRoundRect(cell, r, r, rim);
        }

        if (lifted) {
            c.restore();
        }

        float textShift = 4f * k * fc;
        fitPaint.set(lCardTitle);
        fitPaint.setTextSize(21f * k);
        if (grayedOut) fitPaint.setAlpha(135);
        CharSequence tEllip = fastEllipsize(title != null ? title : "", fitPaint, bw);
        c.drawText(tEllip, 0, tEllip.length(), base.left, base.bottom + 32f * k + textShift, fitPaint);

        if (sub != null && !sub.isEmpty()) {
            fitPaint.set(lCardMeta);
            fitPaint.setTextSize(17f * k);
            if (grayedOut) fitPaint.setAlpha(120);
            CharSequence sEllip = fastEllipsize(sub, fitPaint, bw);
            c.drawText(sEllip, 0, sEllip.length(), base.left, base.bottom + 56f * k + textShift, fitPaint);
        }
    }

    /**
     * Renders a single sleek control tile inside the vertical Liquid Glass Gaming Settings Side-Shelf,
     * visually echoing Home's App Shelf concentric tile physics while pairing a crisp vector icon badge
     * with bold title and live status subtitle (zero per-frame heap allocations).
     */
    void drawGamingShelfTile(
            Context ctx,
            Canvas c,
            HomeView.ActionCard act,
            RectF base,
            RectF cell,
            RectF tmp,
            float k,
            float focusAmount,
            boolean isDark,
            boolean rtl,
            Paint fill,
            Paint rim,
            Paint shadowDeep,
            Shadows shadows,
            float deepBlurVirtual,
            Paint lCardTitle,
            Paint lCardMeta,
            TextPaint fitPaint,
            CardDrawCallbacks callbacks) {
        if (act == null) return;
        float fc = Ui.clamp(focusAmount);
        float s = 1f + SHELF_FOCUS_GROW * fc;
        float bw = base.width();
        float bh = base.height();
        float r0 = SHELF_TILE_RADIUS * k;
        float r = r0 * s;
        float cx = base.centerX();
        float cy = base.centerY();
        cell.set(cx - bw * s / 2f, cy - bh * s / 2f, cx + bw * s / 2f, cy + bh * s / 2f);

        // Resting shadow enlarged via transform (same GPU-friendly pattern as Home's drawShelfTile)
        c.save();
        c.translate(cx, cy);
        c.scale(s, s);
        tmp.set(-bw / 2f, -bh / 2f, bw / 2f, bh / 2f);
        tmp.offset(0f, (4f + 12f * fc) * k);
        shadowDeep.setColor(Ui.alpha(0xFF000000, isDark ? (0.30f + 0.30f * fc) : (0.14f + 0.18f * fc)));
        shadows.draw(c, tmp, r0, deepBlurVirtual * k, shadowDeep);
        c.restore();

        // Solid 100% opaque gradient backing so tiles remain vibrant over the frosted glass platter
        fill.setShader(null);
        fill.setColor(0xFF1E293B);
        c.drawRoundRect(cell, r, r, fill);
        fill.setShader(callbacks.cachedGradient(act.colorTop, act.colorBottom, cell));
        fill.setAlpha(255);
        c.drawRoundRect(cell, r, r, fill);
        fill.setShader(null);

        // Subtle luminous lift overlay when focused
        if (fc > 0.01f) {
            fill.setColor(Ui.alpha(0xFFFFFFFF, 0.12f * fc));
            c.drawRoundRect(cell, r, r, fill);
        }

        // Translucent circular icon medallion on the leading side
        float padX = 18f * k * s;
        float badgeSize = 54f * k * s;
        float badgeLeft = rtl ? (cell.right - padX - badgeSize) : (cell.left + padX);
        float badgeTop = cell.centerY() - badgeSize / 2f;
        tmp.set(badgeLeft, badgeTop, badgeLeft + badgeSize, badgeTop + badgeSize);
        fill.setColor(Ui.alpha(0xFFFFFFFF, 0.16f + 0.10f * fc));
        c.drawRoundRect(tmp, 15f * k * s, 15f * k * s, fill);
        Symbols.draw(ctx, c, act.symbol, tmp.centerX(), tmp.centerY(), 27f * k * s, 0xF8FFFFFF);

        // Two-line text block (bold white title + crisp muted live subtitle)
        float textGap = 16f * k * s;
        float textLeft = rtl ? (cell.left + padX) : (badgeLeft + badgeSize + textGap);
        float textRight = rtl ? (badgeLeft - textGap) : (cell.right - padX);
        float textMaxW = Math.max(20f * k, textRight - textLeft);

        boolean hasSub = act.subtitle != null && !act.subtitle.isEmpty();
        fitPaint.set(lCardTitle);
        fitPaint.setTextSize(21f * k * s);
        fitPaint.setColor(0xFFFFFFFF);
        fitPaint.setTextAlign(rtl ? Paint.Align.RIGHT : Paint.Align.LEFT);
        float anchorX = rtl ? textRight : textLeft;
        float titleBaseY = hasSub
                ? (cell.centerY() - 8f * k * s + Ui.halfCap(fitPaint))
                : (cell.centerY() + Ui.halfCap(fitPaint));
        CharSequence tEllip = fastEllipsize(act.title != null ? act.title : "", fitPaint, textMaxW);
        c.drawText(tEllip, 0, tEllip.length(), anchorX, titleBaseY, fitPaint);

        if (hasSub) {
            fitPaint.set(lCardMeta);
            fitPaint.setTextSize(16.5f * k * s);
            fitPaint.setColor(0xD6FFFFFF);
            fitPaint.setTextAlign(rtl ? Paint.Align.RIGHT : Paint.Align.LEFT);
            float subBaseY = cell.centerY() + 18f * k * s + Ui.halfCap(fitPaint);
            CharSequence sEllip = fastEllipsize(act.subtitle, fitPaint, textMaxW);
            c.drawText(sEllip, 0, sEllip.length(), anchorX, subBaseY, fitPaint);
        }
        fitPaint.setTextAlign(Paint.Align.LEFT);

        // Crisp pure white focus border
        if (fc > 0.05f) {
            rim.setShader(null);
            rim.setColor(Ui.alpha(0xFFFFFFFF, fc));
            rim.setStrokeWidth(2.6f * k);
            c.drawRoundRect(cell, r, r, rim);
        }
    }

    /**
     * Renders a single {@code ROW_GAMES} card (either the inline Hidden Games toggle tile or a Steam/PC game
     * artwork card) and returns reusable metadata without per-frame heap allocations.
     */
    CardMeta drawGameBrowserCard(
            Context ctx,
            Canvas c,
            GamingZone.GameItem g,
            RectF cell,
            float radius,
            float k,
            float scale,
            boolean showHiddenGamesInline,
            Paint fill,
            Paint imageFill,
            Paint veil,
            ColorMatrixColorFilter grayscaleDimFilter,
            CardDrawCallbacks callbacks) {
        reusableMeta.title = "";
        reusableMeta.subtitle = "";
        reusableMeta.grayedOut = false;
        if (g == null) return reusableMeta;

        if (GamingZone.HIDDEN_TILE_ID.equals(g.id)) {
            fill.setShader(null);
            fill.setColor(0xFF1E293B);
            c.drawRoundRect(cell, radius, radius, fill);
            fill.setShader(callbacks.cachedGradient(0xFF334155, 0xFF0F172A, cell));
            fill.setAlpha(255);
            c.drawRoundRect(cell, radius, radius, fill);
            fill.setShader(null);
            Symbols.draw(ctx, c, showHiddenGamesInline ? "eye_off" : "eye",
                    cell.centerX(), cell.centerY(), 46 * k * scale, 0xE6FFFFFF);
            reusableMeta.title = g.title;
            reusableMeta.subtitle = showHiddenGamesInline
                    ? Ui.tr("Press OK to hide hidden games")
                    : Ui.tr("Press OK to show hidden games");
            return reusableMeta;
        }

        reusableMeta.grayedOut = g.hidden;
        Bitmap bmp = GamingZone.getGameBitmap(ctx, g, callbacks::onGameArtworkDecoded);
        BitmapShader sh = GamingZone.getGameShader(g.id);
        if (bmp != null && sh != null) {
            if (g.hidden && grayscaleDimFilter != null) imageFill.setColorFilter(grayscaleDimFilter);
            callbacks.coverImage(c, bmp, sh, cell, radius, 1f);
            if (g.hidden) imageFill.setColorFilter(null);
        } else {
            fill.setShader(null);
            fill.setColor(0xFF1E293B);
            c.drawRoundRect(cell, radius, radius, fill);
        }
        if (g.hidden) {
            veil.setColor(0x66000000);
            c.drawRoundRect(cell, radius, radius, veil);
        }
        reusableMeta.title = g.title;
        reusableMeta.subtitle = formatGameSubtitle(g, Ui.tr("Hidden"), Ui.tr("Recently Played"));
        return reusableMeta;
    }
}
