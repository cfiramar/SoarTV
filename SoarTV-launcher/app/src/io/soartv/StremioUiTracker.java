package io.soartv;

import android.accessibilityservice.AccessibilityService;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.graphics.Rect;
import android.os.Build;
import android.view.KeyEvent;
import android.view.accessibility.AccessibilityEvent;
import android.view.accessibility.AccessibilityNodeInfo;
import android.view.accessibility.AccessibilityWindowInfo;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Live Stremio Android TV UI state observer &amp; stream/torrent selector bridge inside
 * {@link RemoteKeyService} ({@code :keys}).
 *
 * <p><b>Why:</b> When a user opens a show or movie in Stremio, Stremio first displays a horizontal list of
 * available torrent/debrid streams ({@code meta_details_streams}) before playback begins. Additionally,
 * Stremio's Android {@code MediaSession} does not always populate {@code METADATA_KEY_DURATION} even though
 * the player HUD displays {@code MM:SS / MM:SS}.
 *
 * <p><b>What:</b> Debounces Stremio accessibility events off the main looper, scrapes visible stream/torrent
 * cards, addon filter chips, and player duration clocks into {@code filesDir/tv_stremio_ui.json}, and executes
 * package-scoped stream selection / scroll / addon commands sent from the Companion Remote.
 */
public final class StremioUiTracker {

    public static final String SNAPSHOT_FILENAME = "tv_stremio_ui.json";
    public static final String ACTION_STREMIO_UI_CMD = "io.soartv.ACTION_STREMIO_UI_CMD";
    public static final String EXTRA_CMD = "cmd";
    public static final String EXTRA_STREAM_INDEX = "streamIndex";
    public static final String EXTRA_STREAM_SIGNATURE = "streamSignature";
    public static final String EXTRA_DIRECTION = "direction";
    public static final String EXTRA_ADDON_LABEL = "addonLabel";

    public static final String MODE_IDLE = "idle";
    public static final String MODE_STREAMS = "streams";
    public static final String MODE_PLAYER = "player";
    public static final String MODE_SUBTITLES = "subtitles";
    public static final String MODE_BROWSE = "browse";

    private static final long SCRAPE_DEBOUNCE_MS = 220L;
    private static final int MAX_TRAVERSE_NODES = 640;
    private static final int MAX_SNAPSHOT_BYTES = 32768;
    private static final Pattern CLOCK_PATTERN = Pattern.compile("^(\\d{1,2}):(\\d{2})(?::(\\d{2}))?$");

    /** Immutable scraped torrent/stream option displayed on Stremio's detail screen. */
    public static final class StreamOption {
        public final int index;
        public final String badge;
        public final String details;
        public final String signature;
        public final boolean focused;
        public final boolean selected;

        public StreamOption(int index, String badge, String details, String signature, boolean focused, boolean selected) {
            this.index = index;
            this.badge = badge != null ? badge.trim() : "";
            this.details = details != null ? details.trim() : "";
            this.signature = signature != null ? signature.trim() : "";
            this.focused = focused;
            this.selected = selected;
        }
    }

    /** Immutable scraped Stremio addon filter tab (e.g. {@code All}, {@code AIOStreams}). */
    public static final class AddonChip {
        public final String label;
        public final boolean selected;

        public AddonChip(String label, boolean selected) {
            this.label = label != null ? label.trim() : "";
            this.selected = selected;
        }
    }

    /** Immutable cross-process snapshot persisted in {@code filesDir/tv_stremio_ui.json}. */
    public static final class StremioUiSnapshot {
        public static final StremioUiSnapshot EMPTY = new StremioUiSnapshot(
                MODE_IDLE, "", "", Collections.emptyList(), Collections.emptyList(),
                false, false, "", 0L, 0L, 0L);

        public final String mode;
        public final String title;
        public final String episodeLabel;
        public final List<AddonChip> addons;
        public final List<StreamOption> streams;
        public final boolean canScrollLeft;
        public final boolean canScrollRight;
        public final String playerTitle;
        public final long playerPositionMs;
        public final long playerDurationMs;
        public final long updatedAtMs;

        public StremioUiSnapshot(
                String mode,
                String title,
                String episodeLabel,
                List<AddonChip> addons,
                List<StreamOption> streams,
                boolean canScrollLeft,
                boolean canScrollRight,
                String playerTitle,
                long playerPositionMs,
                long playerDurationMs,
                long updatedAtMs) {
            this.mode = mode != null && !mode.trim().isEmpty() ? mode.trim() : MODE_IDLE;
            this.title = title != null ? title.trim() : "";
            this.episodeLabel = episodeLabel != null ? episodeLabel.trim() : "";
            this.addons = addons != null
                    ? Collections.unmodifiableList(new ArrayList<>(addons))
                    : Collections.emptyList();
            this.streams = streams != null
                    ? Collections.unmodifiableList(new ArrayList<>(streams))
                    : Collections.emptyList();
            this.canScrollLeft = canScrollLeft;
            this.canScrollRight = canScrollRight;
            this.playerTitle = playerTitle != null ? playerTitle.trim() : "";
            this.playerPositionMs = Math.max(0L, playerPositionMs);
            this.playerDurationMs = Math.max(0L, playerDurationMs);
            this.updatedAtMs = updatedAtMs;
        }

        public String toJsonString() {
            StringBuilder sb = new StringBuilder(512);
            sb.append('{');
            sb.append("\"mode\":\"").append(escapeJson(mode)).append("\",");
            sb.append("\"title\":\"").append(escapeJson(title)).append("\",");
            sb.append("\"episodeLabel\":\"").append(escapeJson(episodeLabel)).append("\",");
            sb.append("\"canScrollLeft\":").append(canScrollLeft).append(',');
            sb.append("\"canScrollRight\":").append(canScrollRight).append(',');
            sb.append("\"playerTitle\":\"").append(escapeJson(playerTitle)).append("\",");
            sb.append("\"playerPositionMs\":").append(playerPositionMs).append(',');
            sb.append("\"playerDurationMs\":").append(playerDurationMs).append(',');
            sb.append("\"updatedAtMs\":").append(updatedAtMs).append(',');
            sb.append("\"addons\":[");
            for (int i = 0; i < addons.size(); i++) {
                AddonChip a = addons.get(i);
                if (i > 0) sb.append(',');
                sb.append("{\"label\":\"").append(escapeJson(a.label))
                        .append("\",\"selected\":").append(a.selected).append('}');
            }
            sb.append("],\"streams\":[");
            for (int i = 0; i < streams.size(); i++) {
                StreamOption s = streams.get(i);
                if (i > 0) sb.append(',');
                sb.append("{\"index\":").append(s.index)
                        .append(",\"badge\":\"").append(escapeJson(s.badge))
                        .append("\",\"details\":\"").append(escapeJson(s.details))
                        .append("\",\"signature\":\"").append(escapeJson(s.signature))
                        .append("\",\"focused\":").append(s.focused)
                        .append(",\"selected\":").append(s.selected).append('}');
            }
            sb.append("]}");
            return sb.toString();
        }
    }

    private final ScheduledExecutorService worker = Executors.newSingleThreadScheduledExecutor(r -> {
        Thread t = new Thread(r, "soartv-stremio-ui");
        t.setDaemon(true);
        return t;
    });

    private BroadcastReceiver cmdReceiver;
    private ScheduledFuture<?> pendingScrape;
    private volatile String lastWrittenJson = "";
    private volatile String cachedPlayerTitle = "";
    private volatile long cachedPlayerDurationMs = 0L;
    private volatile long cachedPlayerPositionMs = 0L;

    public StremioUiTracker() {}

    /**
     * Pure JVM-testable helper: strips raw Unicode emoji codepoints and noisy box/dingbat glyphs from
     * Stremio addon stream descriptions (e.g. {@code ⚡}, {@code ▣}, {@code ✦}, {@code ♬}, {@code ⛉})
     * so the Companion Remote strictly honors the Zero-Emojis Mandate while keeping clean readable specs.
     */
    public static String cleanStreamText(String raw) {
        if (raw == null || raw.trim().isEmpty()) return "";
        String[] rawLines = raw.replace('\r', '\n').split("\n");
        List<String> outLines = new ArrayList<>();
        for (String line : rawLines) {
            String cleaned = stripDecorativeGlyphs(line);
            if (!cleaned.isEmpty()) {
                outLines.add(cleaned);
            }
        }
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < outLines.size(); i++) {
            if (i > 0) sb.append('\n');
            sb.append(outLines.get(i));
        }
        return sb.toString();
    }

    private static String stripDecorativeGlyphs(String line) {
        if (line == null || line.isEmpty()) return "";
        StringBuilder sb = new StringBuilder(line.length());
        int i = 0;
        int n = line.length();
        while (i < n) {
            int cp = line.codePointAt(i);
            int charCount = Character.charCount(cp);
            i += charCount;
            // Drop Variation Selectors, ZWJ, Surrogate-plane Emojis, Misc Symbols / Dingbats / Geometric Shapes
            if (cp == 0xFE0F || cp == 0xFE0E || cp == 0x200D) continue;
            if (cp >= 0x1F000 && cp <= 0x1FAFF) {
                sb.append(' ');
                continue;
            }
            if ((cp >= 0x2300 && cp <= 0x27BF)
                    || (cp >= 0x25A0 && cp <= 0x25FF)
                    || (cp >= 0x2600 && cp <= 0x27BF)
                    || (cp >= 0x2900 && cp <= 0x2BFF)
                    || (cp >= 0x231C && cp <= 0x231F)) {
                sb.append(' ');
                continue;
            }
            // Normalize small-caps / superscripts commonly used by AIOStreams formatters
            switch (cp) {
                case 0x2074: sb.append('4'); break; // ⁴
                case 0x1D37: sb.append('K'); break; // ᴷ
                case 0x1D39: sb.append('M'); break; // ᴹ
                case 0x1D47: sb.append('b'); break; // ᵇ
                case 0x1D56: sb.append('p'); break; // ᵖ
                case 0x02E2: sb.append('s'); break; // ˢ
                case 0x1D21: sb.append("W"); break; // ᴡ
                case 0x1D07: sb.append("E"); break; // ᴇ
                case 0x0299: sb.append("B"); break; // ʙ
                case 0x1D05: sb.append("D"); break; // ᴅ
                case 0x029F: sb.append("L"); break; // ʟ
                case 0x0274: sb.append("N"); break; // ɴ
                case 0xA730: sb.append("F"); break; // ꜰ
                case 0x0280: sb.append("R"); break; // ʀ
                default:
                    sb.appendCodePoint(cp);
                    break;
            }
        }
        return sb.toString()
                .replaceAll("\\[\\s+", "[")
                .replaceAll("\\s+\\]", "]")
                .replaceAll("\\s{2,}", " ")
                .trim();
    }

    /**
     * Pure JVM-testable helper: parses {@code "MM:SS"} or {@code "H:MM:SS"} clock text into milliseconds,
     * returning {@code -1L} if invalid.
     */
    public static long parseClockToMs(String raw) {
        if (raw == null) return -1L;
        Matcher m = CLOCK_PATTERN.matcher(raw.trim());
        if (!m.matches()) return -1L;
        try {
            long a = Long.parseLong(m.group(1));
            long b = Long.parseLong(m.group(2));
            String g3 = m.group(3);
            if (g3 != null) {
                long c = Long.parseLong(g3);
                return ((a * 3600L) + (b * 60L) + c) * 1000L;
            }
            return ((a * 60L) + b) * 1000L;
        } catch (NumberFormatException ignored) {
            return -1L;
        }
    }

    /**
     * Pure JVM-testable helper: finds a {@code position / duration} pair (e.g. {@code ["01:17", "/", "29:09"]}
     * or {@code ["01:17 / 29:09"]}) in visible player HUD texts and returns {@code [positionMs, durationMs]}.
     */
    public static long[] parsePlayerClockPair(List<String> texts) {
        if (texts == null || texts.isEmpty()) return new long[]{0L, 0L};
        for (int i = 0; i < texts.size(); i++) {
            String cur = texts.get(i) != null ? texts.get(i).trim() : "";
            if (cur.contains("/")) {
                String[] parts = cur.split("/");
                if (parts.length == 2) {
                    long pos = parseClockToMs(parts[0]);
                    long dur = parseClockToMs(parts[1]);
                    if (pos >= 0L && dur > 0L && dur >= pos) {
                        return new long[]{pos, dur};
                    }
                }
            }
            if ("/".equals(cur) && i > 0 && i + 1 < texts.size()) {
                long pos = parseClockToMs(texts.get(i - 1));
                long dur = parseClockToMs(texts.get(i + 1));
                if (pos >= 0L && dur > 0L && dur >= pos) {
                    return new long[]{pos, dur};
                }
            }
        }
        return new long[]{0L, 0L};
    }

    /**
     * Pure JVM-testable helper: builds a stable stream signature from badge + details for click matching.
     */
    public static String buildStreamSignature(String badge, String details) {
        String combined = ((badge != null ? badge : "") + "|" + (details != null ? details : ""))
                .replaceAll("\\s+", " ")
                .trim();
        return combined.length() > 140 ? combined.substring(0, 140) : combined;
    }

    /**
     * Pure JVM-testable helper: extracts {@code playerDurationMs} from a serialized {@code tv_stremio_ui.json}
     * string when the cached player title matches (or is blank) so {@link TvMediaBridge} can populate missing
     * Stremio {@code MediaMetadata} durations.
     */
    public static long extractCachedDurationFromJson(String json, String activeTitle) {
        if (json == null || json.isEmpty()) return 0L;
        long dur = extractJsonLongField(json, "playerDurationMs");
        if (dur <= 0L) return 0L;
        String cachedTitle = extractJsonStringField(json, "playerTitle");
        if (activeTitle != null && !activeTitle.trim().isEmpty()
                && cachedTitle != null && !cachedTitle.trim().isEmpty()) {
            String a = activeTitle.trim().toLowerCase(Locale.ROOT);
            String c = cachedTitle.trim().toLowerCase(Locale.ROOT);
            if (!c.contains(a) && !a.contains(c)) {
                return 0L;
            }
        }
        return dur;
    }

    /** Reads cached Stremio player duration from {@code filesDir/tv_stremio_ui.json} (never throws). */
    public static long readCachedPlayerDurationMs(Context context, String activeTitle) {
        if (context == null) return 0L;
        return extractCachedDurationFromJson(readSnapshotJson(context.getFilesDir()), activeTitle);
    }

    /** Dispatches a package-scoped Stremio UI command from {@link RemoteControlServer} ({@code :home}). */
    public static void dispatchCommand(
            Context context,
            String cmd,
            int streamIndex,
            String streamSignature,
            String direction,
            String addonLabel) {
        if (context == null || cmd == null || cmd.trim().isEmpty()) return;
        try {
            Intent i = new Intent(ACTION_STREMIO_UI_CMD);
            i.setPackage(context.getPackageName());
            i.putExtra(EXTRA_CMD, cmd.trim());
            i.putExtra(EXTRA_STREAM_INDEX, streamIndex);
            if (streamSignature != null) i.putExtra(EXTRA_STREAM_SIGNATURE, streamSignature);
            if (direction != null) i.putExtra(EXTRA_DIRECTION, direction);
            if (addonLabel != null) i.putExtra(EXTRA_ADDON_LABEL, addonLabel);
            context.sendBroadcast(i);
        } catch (Throwable t) {
            AppLog.w("StremioUiTracker: dispatchCommand failed", t);
        }
    }

    /** Reads raw JSON snapshot persisted in {@code filesDir/tv_stremio_ui.json} (never throws). */
    public static String readSnapshotJson(Context context) {
        if (context == null) return StremioUiSnapshot.EMPTY.toJsonString();
        return readSnapshotJson(context.getFilesDir());
    }

    /** Reads raw JSON snapshot from {@code filesDir/tv_stremio_ui.json}. */
    public static String readSnapshotJson(File filesDir) {
        if (filesDir == null) return StremioUiSnapshot.EMPTY.toJsonString();
        File target = new File(filesDir, SNAPSHOT_FILENAME);
        if (!target.exists() || target.length() <= 0 || target.length() > MAX_SNAPSHOT_BYTES) {
            return StremioUiSnapshot.EMPTY.toJsonString();
        }
        try {
            byte[] buf = new byte[(int) target.length()];
            int n;
            try (FileInputStream fis = new FileInputStream(target)) {
                n = fis.read(buf);
            }
            return n > 0 ? new String(buf, 0, n, StandardCharsets.UTF_8) : StremioUiSnapshot.EMPTY.toJsonString();
        } catch (Throwable ignored) {
            return StremioUiSnapshot.EMPTY.toJsonString();
        }
    }

    /** Attaches command receiver inside {@link RemoteKeyService#onServiceConnected()}. */
    public void attach(AccessibilityService service) {
        if (service == null) return;
        detach(service);
        cmdReceiver = new BroadcastReceiver() {
            @Override
            public void onReceive(Context context, Intent intent) {
                if (intent == null || !ACTION_STREMIO_UI_CMD.equals(intent.getAction())) return;
                final String cmd = intent.getStringExtra(EXTRA_CMD);
                final int idx = intent.getIntExtra(EXTRA_STREAM_INDEX, -1);
                final String sig = intent.getStringExtra(EXTRA_STREAM_SIGNATURE);
                final String dir = intent.getStringExtra(EXTRA_DIRECTION);
                final String addon = intent.getStringExtra(EXTRA_ADDON_LABEL);
                worker.execute(() -> handleCommand(service, cmd, idx, sig, dir, addon));
            }
        };
        try {
            IntentFilter filter = new IntentFilter(ACTION_STREMIO_UI_CMD);
            if (Build.VERSION.SDK_INT >= 33) {
                service.registerReceiver(cmdReceiver, filter, Context.RECEIVER_NOT_EXPORTED);
            } else {
                service.registerReceiver(cmdReceiver, filter);
            }
        } catch (Throwable t) {
            AppLog.w("StremioUiTracker: registerReceiver failed", t);
            cmdReceiver = null;
        }
        scheduleScrape(service, 450L);
    }

    /** Detaches receiver and cancels any pending scrape task. */
    public void detach(AccessibilityService service) {
        if (pendingScrape != null) {
            pendingScrape.cancel(false);
            pendingScrape = null;
        }
        if (service != null && cmdReceiver != null) {
            try {
                service.unregisterReceiver(cmdReceiver);
            } catch (Throwable ignored) {
            }
        }
        cmdReceiver = null;
    }

    /** Called from {@link RemoteKeyService#onAccessibilityEvent(AccessibilityEvent)} with zero main-looper IPC. */
    public void onAccessibilityEvent(AccessibilityService service, AccessibilityEvent event) {
        if (service == null || event == null) return;
        int type = event.getEventType();
        if (type != AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED
                && type != AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED
                && type != AccessibilityEvent.TYPE_VIEW_FOCUSED
                && type != AccessibilityEvent.TYPE_WINDOWS_CHANGED) {
            return;
        }
        CharSequence pkgCs = event.getPackageName();
        String pkg = pkgCs != null ? pkgCs.toString().trim() : "";
        if (!pkg.isEmpty() && !TvContextTracker.isStremioPackage(pkg)) {
            if (type == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED
                    && !TvContextTracker.isSystemOverlayPackage(pkg, "")) {
                // User left Stremio for another real app — reset mode to idle cleanly
                scheduleScrape(service, 180L);
            }
            return;
        }
        scheduleScrape(service, SCRAPE_DEBOUNCE_MS);
    }

    private synchronized void scheduleScrape(AccessibilityService service, long delayMs) {
        if (pendingScrape != null) {
            pendingScrape.cancel(false);
        }
        try {
            pendingScrape = worker.schedule(() -> scrapeAndPersist(service), delayMs, TimeUnit.MILLISECONDS);
        } catch (Throwable ignored) {
        }
    }

    private void handleCommand(
            AccessibilityService service,
            String rawCmd,
            int streamIndex,
            String streamSignature,
            String direction,
            String addonLabel) {
        if (rawCmd == null) return;
        String cmd = rawCmd.trim().toLowerCase(Locale.ROOT);
        if ("stremio_select_stream".equals(cmd)) {
            clickStreamCard(service, streamIndex, streamSignature);
            sleepQuiet(300L);
            scrapeAndPersist(service);
        } else if ("stremio_scroll_streams".equals(cmd)) {
            boolean forward = !"left".equalsIgnoreCase(direction);
            scrollStreamsRow(service, forward);
            sleepQuiet(280L);
            scrapeAndPersist(service);
        } else if ("stremio_select_addon".equals(cmd)) {
            clickAddonChip(service, addonLabel);
            sleepQuiet(350L);
            scrapeAndPersist(service);
        } else if ("stremio_refresh_streams".equals(cmd)) {
            scrapeAndPersist(service);
        }
    }

    private static AccessibilityNodeInfo findStremioRoot(AccessibilityService service) {
        if (service == null) return null;
        AccessibilityNodeInfo active = null;
        try {
            active = service.getRootInActiveWindow();
            if (active != null) {
                String pkg = active.getPackageName() != null ? active.getPackageName().toString().trim() : "";
                if (TvContextTracker.isStremioPackage(pkg)) {
                    return active;
                }
            }
        } catch (Throwable ignored) {
        }
        // Fallback: inspect interactive TYPE_APPLICATION windows in case a vendor overlay sits on top
        try {
            List<AccessibilityWindowInfo> windows = service.getWindows();
            if (windows != null) {
                for (AccessibilityWindowInfo w : windows) {
                    if (w == null || w.getType() != AccessibilityWindowInfo.TYPE_APPLICATION) continue;
                    AccessibilityNodeInfo root = w.getRoot();
                    if (root == null) continue;
                    String pkg = root.getPackageName() != null ? root.getPackageName().toString().trim() : "";
                    if (TvContextTracker.isStremioPackage(pkg)) {
                        safeRecycle(active);
                        return root;
                    }
                    safeRecycle(root);
                }
            }
        } catch (Throwable ignored) {
        }
        return active;
    }

    private void scrapeAndPersist(AccessibilityService service) {
        Context app = service.getApplicationContext();
        AccessibilityNodeInfo root = null;
        try {
            root = findStremioRoot(service);
            if (root == null) return;
            String rootPkg = root.getPackageName() != null ? root.getPackageName().toString().trim() : "";
            if (!TvContextTracker.isStremioPackage(rootPkg)) {
                if (!MODE_IDLE.equals(extractJsonStringField(lastWrittenJson, "mode"))) {
                    StremioUiSnapshot idle = new StremioUiSnapshot(
                            MODE_IDLE, "", "", Collections.emptyList(), Collections.emptyList(),
                            false, false, cachedPlayerTitle, cachedPlayerPositionMs, cachedPlayerDurationMs,
                            System.currentTimeMillis());
                    persistIfChanged(app.getFilesDir(), idle);
                }
                return;
            }

            // 1. Check for Stremio's 3-column Subtitles modal
            if (hasSubtitlesModal(root)) {
                StremioUiSnapshot subSnap = new StremioUiSnapshot(
                        MODE_SUBTITLES, "", "", Collections.emptyList(), Collections.emptyList(),
                        false, false, cachedPlayerTitle, cachedPlayerPositionMs, cachedPlayerDurationMs,
                        System.currentTimeMillis());
                persistIfChanged(app.getFilesDir(), subSnap);
                return;
            }

            // 2. Check for Stremio Detail / Streams Picker screen (`meta_details_streams` or fallback stream card row)
            AccessibilityNodeInfo streamsContainer = findStreamsContainer(root);
            if (streamsContainer != null) {
                try {
                    String title = findTextByIdSuffix(root, ":id/meta_details_label");
                    String episodeLabel = findTextByIdSuffix(root, ":id/meta_details_video_label");
                    List<AddonChip> addons = scrapeAddonChips(root);
                    List<StreamOption> streams = scrapeStreamCards(streamsContainer);
                    boolean[] scrollFlags = detectStreamsScrollability(streamsContainer);
                    StremioUiSnapshot snap = new StremioUiSnapshot(
                            MODE_STREAMS, title, episodeLabel, addons, streams,
                            scrollFlags[0], scrollFlags[1],
                            cachedPlayerTitle, cachedPlayerPositionMs, cachedPlayerDurationMs,
                            System.currentTimeMillis());
                    persistIfChanged(app.getFilesDir(), snap);
                    return;
                } finally {
                    safeRecycle(streamsContainer);
                }
            }

            // 3. Check for Stremio Player HUD (`MM:SS / MM:SS` or `Ends at ...`)
            List<String> visibleTexts = collectVisibleTexts(root);
            long[] clocks = parsePlayerClockPair(visibleTexts);
            if (clocks[1] > 0L) {
                String playerTitle = pickLongestNonClockTitle(visibleTexts);
                if (!playerTitle.isEmpty()) cachedPlayerTitle = playerTitle;
                cachedPlayerPositionMs = clocks[0];
                cachedPlayerDurationMs = clocks[1];
                StremioUiSnapshot playerSnap = new StremioUiSnapshot(
                        MODE_PLAYER, "", "", Collections.emptyList(), Collections.emptyList(),
                        false, false, cachedPlayerTitle, clocks[0], clocks[1],
                        System.currentTimeMillis());
                persistIfChanged(app.getFilesDir(), playerSnap);
                return;
            }

            // 4. General Stremio screen (hidden player video surface or browsing catalog)
            StremioUiSnapshot browseSnap = new StremioUiSnapshot(
                    MODE_BROWSE, "", "", Collections.emptyList(), Collections.emptyList(),
                    false, false, cachedPlayerTitle, cachedPlayerPositionMs, cachedPlayerDurationMs,
                    System.currentTimeMillis());
            persistIfChanged(app.getFilesDir(), browseSnap);
        } catch (Throwable t) {
            AppLog.w("StremioUiTracker: scrape failed", t);
        } finally {
            safeRecycle(root);
        }
    }

    private boolean clickStreamCard(AccessibilityService service, int targetIndex, String targetSignature) {
        AccessibilityNodeInfo root = findStremioRoot(service);
        if (root == null) return false;
        AccessibilityNodeInfo streamsContainer = null;
        List<AccessibilityNodeInfo> cards = new ArrayList<>();
        try {
            streamsContainer = findStreamsContainer(root);
            if (streamsContainer == null) return false;
            collectClickableStreamCards(streamsContainer, cards);
            AccessibilityNodeInfo chosen = null;
            if (targetSignature != null && !targetSignature.trim().isEmpty()) {
                String wanted = targetSignature.trim();
                for (AccessibilityNodeInfo card : cards) {
                    StreamOption opt = buildStreamOptionFromCard(card, 0);
                    if (opt != null && wanted.equals(opt.signature)) {
                        chosen = card;
                        break;
                    }
                }
            }
            if (chosen == null && targetIndex >= 0 && targetIndex < cards.size()) {
                chosen = cards.get(targetIndex);
            }
            if (chosen == null) return false;
            if (chosen.performAction(AccessibilityNodeInfo.ACTION_CLICK)) {
                return true;
            }
            if (chosen.performAction(AccessibilityNodeInfo.ACTION_FOCUS)) {
                sleepQuiet(90L);
                sendAdbKey(service.getApplicationContext(), KeyEvent.KEYCODE_DPAD_CENTER);
                return true;
            }
            return false;
        } catch (Throwable t) {
            AppLog.w("StremioUiTracker: clickStreamCard failed", t);
            return false;
        } finally {
            for (AccessibilityNodeInfo c : cards) safeRecycle(c);
            safeRecycle(streamsContainer);
            safeRecycle(root);
        }
    }

    private boolean scrollStreamsRow(AccessibilityService service, boolean forward) {
        AccessibilityNodeInfo root = findStremioRoot(service);
        if (root == null) return false;
        AccessibilityNodeInfo streamsContainer = null;
        AccessibilityNodeInfo rowContent = null;
        try {
            streamsContainer = findStreamsContainer(root);
            if (streamsContainer == null) return false;
            rowContent = findNodeByIdSuffix(streamsContainer, ":id/row_content");
            if (rowContent == null && streamsContainer.isScrollable()) {
                rowContent = AccessibilityNodeInfo.obtain(streamsContainer);
            }
            if (rowContent != null && rowContent.isScrollable()) {
                int act = forward
                        ? AccessibilityNodeInfo.ACTION_SCROLL_FORWARD
                        : AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD;
                if (rowContent.performAction(act)) {
                    return true;
                }
            }
            // Fallback: step focus cleanly with D-pad on the streams row
            int kc = forward ? KeyEvent.KEYCODE_DPAD_RIGHT : KeyEvent.KEYCODE_DPAD_LEFT;
            sendAdbKey(service.getApplicationContext(), kc);
            sleepQuiet(110L);
            sendAdbKey(service.getApplicationContext(), kc);
            return true;
        } catch (Throwable ignored) {
            return false;
        } finally {
            safeRecycle(rowContent);
            safeRecycle(streamsContainer);
            safeRecycle(root);
        }
    }

    private boolean clickAddonChip(AccessibilityService service, String wantedLabel) {
        if (wantedLabel == null || wantedLabel.trim().isEmpty()) return false;
        String wanted = wantedLabel.trim().toLowerCase(Locale.ROOT);
        AccessibilityNodeInfo root = findStremioRoot(service);
        if (root == null) return false;
        AccessibilityNodeInfo addonsContainer = null;
        try {
            addonsContainer = findAddonsContainer(root);
            if (addonsContainer == null) return false;
            ArrayDeque<AccessibilityNodeInfo> q = new ArrayDeque<>();
            q.add(AccessibilityNodeInfo.obtain(addonsContainer));
            int visited = 0;
            while (!q.isEmpty() && visited < 100) {
                AccessibilityNodeInfo cur = q.poll();
                if (cur == null) continue;
                visited++;
                String t = str(cur.getText());
                if (!t.isEmpty() && t.toLowerCase(Locale.ROOT).equals(wanted)) {
                    boolean ok = performClickOrFocusEnter(service.getApplicationContext(), cur);
                    safeRecycle(cur);
                    while (!q.isEmpty()) safeRecycle(q.poll());
                    return ok;
                }
                for (int i = 0; i < cur.getChildCount(); i++) {
                    AccessibilityNodeInfo ch = cur.getChild(i);
                    if (ch != null) q.add(ch);
                }
                safeRecycle(cur);
            }
            while (!q.isEmpty()) safeRecycle(q.poll());
            return false;
        } finally {
            safeRecycle(addonsContainer);
            safeRecycle(root);
        }
    }

    private static boolean performClickOrFocusEnter(Context app, AccessibilityNodeInfo node) {
        AccessibilityNodeInfo cur = AccessibilityNodeInfo.obtain(node);
        for (int hop = 0; hop < 4 && cur != null; hop++) {
            if (cur.isClickable() && cur.performAction(AccessibilityNodeInfo.ACTION_CLICK)) {
                safeRecycle(cur);
                return true;
            }
            if (cur.isFocusable() && cur.performAction(AccessibilityNodeInfo.ACTION_FOCUS)) {
                safeRecycle(cur);
                sleepQuiet(90L);
                sendAdbKey(app, KeyEvent.KEYCODE_DPAD_CENTER);
                return true;
            }
            AccessibilityNodeInfo p = cur.getParent();
            safeRecycle(cur);
            cur = p;
        }
        safeRecycle(cur);
        return false;
    }

    private static List<AddonChip> scrapeAddonChips(AccessibilityNodeInfo root) {
        List<AddonChip> out = new ArrayList<>();
        AccessibilityNodeInfo container = findAddonsContainer(root);
        if (container == null) return out;
        try {
            ArrayDeque<AccessibilityNodeInfo> q = new ArrayDeque<>();
            q.add(AccessibilityNodeInfo.obtain(container));
            int visited = 0;
            while (!q.isEmpty() && visited < 80) {
                AccessibilityNodeInfo cur = q.poll();
                if (cur == null) continue;
                visited++;
                String t = str(cur.getText());
                if (!t.isEmpty()) {
                    boolean activeChip = cur.isSelected() || cur.isFocused();
                    if (!activeChip) {
                        AccessibilityNodeInfo parent = cur.getParent();
                        if (parent != null) {
                            activeChip = parent.isSelected() || parent.isFocused();
                            safeRecycle(parent);
                        }
                    }
                    out.add(new AddonChip(t, activeChip));
                }
                for (int i = 0; i < cur.getChildCount(); i++) {
                    AccessibilityNodeInfo ch = cur.getChild(i);
                    if (ch != null) q.add(ch);
                }
                safeRecycle(cur);
            }
            while (!q.isEmpty()) safeRecycle(q.poll());
        } finally {
            safeRecycle(container);
        }
        return out;
    }

    private static List<StreamOption> scrapeStreamCards(AccessibilityNodeInfo streamsContainer) {
        List<AccessibilityNodeInfo> cards = new ArrayList<>();
        List<StreamOption> out = new ArrayList<>();
        try {
            collectClickableStreamCards(streamsContainer, cards);
            for (int i = 0; i < cards.size(); i++) {
                StreamOption opt = buildStreamOptionFromCard(cards.get(i), out.size());
                if (opt != null) out.add(opt);
            }
        } finally {
            for (AccessibilityNodeInfo c : cards) safeRecycle(c);
        }
        return out;
    }

    private static void collectClickableStreamCards(
            AccessibilityNodeInfo streamsContainer,
            List<AccessibilityNodeInfo> outCards) {
        ArrayDeque<AccessibilityNodeInfo> q = new ArrayDeque<>();
        q.add(AccessibilityNodeInfo.obtain(streamsContainer));
        int visited = 0;
        while (!q.isEmpty() && visited < MAX_TRAVERSE_NODES) {
            AccessibilityNodeInfo cur = q.poll();
            if (cur == null) continue;
            visited++;
            if (cur.isClickable() && cur.isVisibleToUser() && cur.isEnabled()) {
                outCards.add(AccessibilityNodeInfo.obtain(cur));
                safeRecycle(cur);
                continue;
            }
            for (int i = 0; i < cur.getChildCount() && visited + q.size() < MAX_TRAVERSE_NODES; i++) {
                AccessibilityNodeInfo ch = cur.getChild(i);
                if (ch != null) q.add(ch);
            }
            safeRecycle(cur);
        }
        while (!q.isEmpty()) safeRecycle(q.poll());
    }

    private static StreamOption buildStreamOptionFromCard(AccessibilityNodeInfo card, int index) {
        List<String> rawTexts = new ArrayList<>();
        collectTextsInSubtree(card, rawTexts, 24);
        if (rawTexts.isEmpty()) return null;
        String badge = cleanStreamText(rawTexts.get(0));
        StringBuilder detailsSb = new StringBuilder();
        for (int i = 1; i < rawTexts.size(); i++) {
            String cleaned = cleanStreamText(rawTexts.get(i));
            if (cleaned.isEmpty()) continue;
            if (detailsSb.length() > 0) detailsSb.append('\n');
            detailsSb.append(cleaned);
        }
        String details = detailsSb.toString();
        if (badge.isEmpty() && details.isEmpty()) return null;
        String sig = buildStreamSignature(badge, details);
        return new StreamOption(index, badge, details, sig, card.isFocused(), card.isSelected());
    }

    private static boolean[] detectStreamsScrollability(AccessibilityNodeInfo streamsContainer) {
        boolean canLeft = false;
        boolean canRight = false;
        AccessibilityNodeInfo row = findNodeByIdSuffix(streamsContainer, ":id/row_content");
        if (row == null && streamsContainer.isScrollable()) {
            row = AccessibilityNodeInfo.obtain(streamsContainer);
        }
        if (row != null) {
            try {
                if (row.isScrollable()) {
                    Rect rowBounds = new Rect();
                    row.getBoundsInScreen(rowBounds);
                    int cc = row.getChildCount();
                    if (cc >= 2) {
                        canRight = true;
                        AccessibilityNodeInfo first = row.getChild(0);
                        if (first != null) {
                            Rect fb = new Rect();
                            first.getBoundsInScreen(fb);
                            if (fb.left < rowBounds.left + 8) canLeft = true;
                            safeRecycle(first);
                        }
                    }
                    for (AccessibilityNodeInfo.AccessibilityAction act : row.getActionList()) {
                        if (act.getId() == AccessibilityNodeInfo.ACTION_SCROLL_FORWARD) canRight = true;
                        if (act.getId() == AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD) canLeft = true;
                    }
                }
            } catch (Throwable ignored) {
            } finally {
                safeRecycle(row);
            }
        }
        return new boolean[]{canLeft, canRight};
    }

    private static boolean hasSubtitlesModal(AccessibilityNodeInfo root) {
        boolean hasHeader = false;
        boolean hasDelayOrDisabled = false;
        ArrayDeque<AccessibilityNodeInfo> q = new ArrayDeque<>();
        q.add(AccessibilityNodeInfo.obtain(root));
        int visited = 0;
        while (!q.isEmpty() && visited < 140) {
            AccessibilityNodeInfo cur = q.poll();
            if (cur == null) continue;
            visited++;
            String t = str(cur.getText()).toLowerCase(Locale.ROOT);
            if ("subtitles".equals(t)) hasHeader = true;
            if ("delay".equals(t) || "disabled".equals(t)) hasDelayOrDisabled = true;
            if (hasHeader && hasDelayOrDisabled) {
                safeRecycle(cur);
                while (!q.isEmpty()) safeRecycle(q.poll());
                return true;
            }
            for (int i = 0; i < cur.getChildCount(); i++) {
                AccessibilityNodeInfo ch = cur.getChild(i);
                if (ch != null) q.add(ch);
            }
            safeRecycle(cur);
        }
        while (!q.isEmpty()) safeRecycle(q.poll());
        return false;
    }

    /**
     * Locates Stremio's streams container via {@code :id/meta_details_streams}, with a resilient
     * fallback to the scrollable row holding {@code :id/stream_card_stub_inflated} or wide clickable
     * stream cards (handles devices where non-focusable wrapper FrameLayouts are pruned).
     */
    private static AccessibilityNodeInfo findStreamsContainer(AccessibilityNodeInfo root) {
        AccessibilityNodeInfo direct = findNodeByIdSuffix(root, ":id/meta_details_streams");
        if (direct != null) return direct;
        AccessibilityNodeInfo cardInner = findNodeByIdSuffix(root, ":id/stream_card_stub_inflated");
        if (cardInner != null) {
            AccessibilityNodeInfo cur = cardInner;
            for (int hop = 0; hop < 4 && cur != null; hop++) {
                AccessibilityNodeInfo p = cur.getParent();
                safeRecycle(cur);
                cur = p;
                if (cur != null) {
                    String pid = cur.getViewIdResourceName();
                    if (cur.isScrollable()
                            || (pid != null && (pid.endsWith(":id/row_content") || pid.endsWith(":id/meta_details_streams")))) {
                        return cur;
                    }
                }
            }
            safeRecycle(cur);
        }
        AccessibilityNodeInfo detailLabel = findNodeByIdSuffix(root, ":id/meta_details_label");
        if (detailLabel == null) return null;
        safeRecycle(detailLabel);
        ArrayDeque<AccessibilityNodeInfo> q = new ArrayDeque<>();
        q.add(AccessibilityNodeInfo.obtain(root));
        int visited = 0;
        while (!q.isEmpty() && visited < MAX_TRAVERSE_NODES) {
            AccessibilityNodeInfo cur = q.poll();
            if (cur == null) continue;
            visited++;
            String id = cur.getViewIdResourceName();
            if (id != null && id.endsWith(":id/row_content")) {
                Rect rb = new Rect();
                cur.getBoundsInScreen(rb);
                if (rb.top >= 520 && rb.height() >= 180) {
                    while (!q.isEmpty()) safeRecycle(q.poll());
                    return cur;
                }
            }
            for (int i = 0; i < cur.getChildCount() && visited + q.size() < MAX_TRAVERSE_NODES; i++) {
                AccessibilityNodeInfo ch = cur.getChild(i);
                if (ch != null) q.add(ch);
            }
            safeRecycle(cur);
        }
        while (!q.isEmpty()) safeRecycle(q.poll());
        return null;
    }

    private static AccessibilityNodeInfo findAddonsContainer(AccessibilityNodeInfo root) {
        AccessibilityNodeInfo direct = findNodeByIdSuffix(root, ":id/meta_details_addons");
        if (direct != null) return direct;
        ArrayDeque<AccessibilityNodeInfo> q = new ArrayDeque<>();
        q.add(AccessibilityNodeInfo.obtain(root));
        int visited = 0;
        while (!q.isEmpty() && visited < MAX_TRAVERSE_NODES) {
            AccessibilityNodeInfo cur = q.poll();
            if (cur == null) continue;
            visited++;
            String id = cur.getViewIdResourceName();
            if (id != null && id.endsWith(":id/row_content")) {
                Rect rb = new Rect();
                cur.getBoundsInScreen(rb);
                if (rb.top >= 420 && rb.top <= 560 && rb.height() > 0 && rb.height() <= 170) {
                    while (!q.isEmpty()) safeRecycle(q.poll());
                    return cur;
                }
            }
            for (int i = 0; i < cur.getChildCount() && visited + q.size() < MAX_TRAVERSE_NODES; i++) {
                AccessibilityNodeInfo ch = cur.getChild(i);
                if (ch != null) q.add(ch);
            }
            safeRecycle(cur);
        }
        while (!q.isEmpty()) safeRecycle(q.poll());
        return null;
    }

    private static AccessibilityNodeInfo findNodeByIdSuffix(AccessibilityNodeInfo root, String idSuffix) {
        ArrayDeque<AccessibilityNodeInfo> q = new ArrayDeque<>();
        q.add(AccessibilityNodeInfo.obtain(root));
        int visited = 0;
        while (!q.isEmpty() && visited < MAX_TRAVERSE_NODES) {
            AccessibilityNodeInfo cur = q.poll();
            if (cur == null) continue;
            visited++;
            String id = cur.getViewIdResourceName();
            if (id != null && id.endsWith(idSuffix)) {
                while (!q.isEmpty()) safeRecycle(q.poll());
                return cur;
            }
            for (int i = 0; i < cur.getChildCount() && visited + q.size() < MAX_TRAVERSE_NODES; i++) {
                AccessibilityNodeInfo ch = cur.getChild(i);
                if (ch != null) q.add(ch);
            }
            safeRecycle(cur);
        }
        while (!q.isEmpty()) safeRecycle(q.poll());
        return null;
    }

    private static String findTextByIdSuffix(AccessibilityNodeInfo root, String idSuffix) {
        AccessibilityNodeInfo node = findNodeByIdSuffix(root, idSuffix);
        if (node == null) return "";
        try {
            return str(node.getText());
        } finally {
            safeRecycle(node);
        }
    }

    private static List<String> collectVisibleTexts(AccessibilityNodeInfo root) {
        List<String> out = new ArrayList<>();
        collectTextsInSubtree(root, out, 80);
        return out;
    }

    private static void collectTextsInSubtree(AccessibilityNodeInfo root, List<String> out, int limit) {
        ArrayDeque<AccessibilityNodeInfo> q = new ArrayDeque<>();
        q.add(AccessibilityNodeInfo.obtain(root));
        int visited = 0;
        while (!q.isEmpty() && visited < 180 && out.size() < limit) {
            AccessibilityNodeInfo cur = q.poll();
            if (cur == null) continue;
            visited++;
            String t = str(cur.getText());
            if (!t.isEmpty()) out.add(t);
            for (int i = 0; i < cur.getChildCount(); i++) {
                AccessibilityNodeInfo ch = cur.getChild(i);
                if (ch != null) q.add(ch);
            }
            safeRecycle(cur);
        }
        while (!q.isEmpty()) safeRecycle(q.poll());
    }

    private static String pickLongestNonClockTitle(List<String> texts) {
        String best = "";
        for (String t : texts) {
            if (t == null) continue;
            String s = t.trim();
            if (s.length() < 3 || "/".equals(s)) continue;
            if (parseClockToMs(s) >= 0L) continue;
            String low = s.toLowerCase(Locale.ROOT);
            if (low.startsWith("ends at ") || low.endsWith(" am") || low.endsWith(" pm")) continue;
            if (s.length() > best.length()) best = s;
        }
        return best;
    }

    private void persistIfChanged(File filesDir, StremioUiSnapshot snap) {
        String json = snap.toJsonString();
        String sigOnly = json.replaceAll("\"updatedAtMs\":\\d+", "");
        if (sigOnly.equals(lastWrittenJson)) return;
        lastWrittenJson = sigOnly;
        writeSnapshot(filesDir, snap);
        AppLog.i("StremioUiTracker: mode=" + snap.mode
                + " streams=" + snap.streams.size()
                + " addons=" + snap.addons.size()
                + " title=" + snap.title);
    }

    public static void writeSnapshot(File filesDir, StremioUiSnapshot snapshot) {
        if (filesDir == null || snapshot == null) return;
        File target = new File(filesDir, SNAPSHOT_FILENAME);
        File tmp = new File(filesDir, SNAPSHOT_FILENAME + ".tmp");
        byte[] bytes = snapshot.toJsonString().getBytes(StandardCharsets.UTF_8);
        try {
            try (FileOutputStream fos = new FileOutputStream(tmp, false)) {
                fos.write(bytes);
                fos.getFD().sync();
            }
            if (!tmp.renameTo(target)) {
                try (FileOutputStream fos = new FileOutputStream(target, false)) {
                    fos.write(bytes);
                    fos.getFD().sync();
                }
                //noinspection ResultOfMethodCallIgnored
                tmp.delete();
            }
        } catch (Throwable t) {
            AppLog.w("StremioUiTracker: writeSnapshot failed", t);
        }
    }

    private static long extractJsonLongField(String json, String key) {
        String needle = "\"" + key + "\":";
        int idx = json.indexOf(needle);
        if (idx < 0) return 0L;
        int i = idx + needle.length();
        while (i < json.length() && Character.isWhitespace(json.charAt(i))) i++;
        int start = i;
        while (i < json.length() && (Character.isDigit(json.charAt(i)) || json.charAt(i) == '-')) i++;
        if (i <= start) return 0L;
        try {
            return Long.parseLong(json.substring(start, i));
        } catch (NumberFormatException ignored) {
            return 0L;
        }
    }

    private static String extractJsonStringField(String json, String key) {
        if (json == null || json.isEmpty()) return "";
        String needle = "\"" + key + "\":\"";
        int idx = json.indexOf(needle);
        if (idx < 0) return "";
        int i = idx + needle.length();
        StringBuilder sb = new StringBuilder();
        while (i < json.length()) {
            char c = json.charAt(i++);
            if (c == '"') return sb.toString();
            if (c == '\\' && i < json.length()) {
                char esc = json.charAt(i++);
                if (esc == 'n') sb.append('\n');
                else if (esc == 't') sb.append('\t');
                else sb.append(esc);
            } else {
                sb.append(c);
            }
        }
        return sb.toString();
    }

    private static boolean sendAdbKey(Context app, int keyCode) {
        try (Adb adb = Adb.connectSignedOnly(app)) {
            if (adb != null) {
                adb.shell("input keyevent " + keyCode);
                return true;
            }
        } catch (Throwable ignored) {
        }
        return false;
    }

    private static String str(CharSequence cs) {
        return cs != null ? cs.toString().trim() : "";
    }

    private static void safeRecycle(AccessibilityNodeInfo n) {
        if (n != null) {
            try { n.recycle(); } catch (Throwable ignored) {}
        }
    }

    private static void sleepQuiet(long ms) {
        try { Thread.sleep(ms); } catch (InterruptedException ie) { Thread.currentThread().interrupt(); }
    }

    private static String escapeJson(String s) {
        if (s == null || s.isEmpty()) return "";
        StringBuilder sb = new StringBuilder(s.length() + 8);
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            switch (c) {
                case '"': sb.append("\\\""); break;
                case '\\': sb.append("\\\\"); break;
                case '\n': sb.append("\\n"); break;
                case '\r': sb.append("\\r"); break;
                case '\t': sb.append("\\t"); break;
                default:
                    if (c < 0x20) sb.append(String.format(Locale.ROOT, "\\u%04x", (int) c));
                    else sb.append(c);
                    break;
            }
        }
        return sb.toString();
    }
}
