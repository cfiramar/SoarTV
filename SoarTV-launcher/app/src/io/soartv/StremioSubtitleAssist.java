package io.soartv;

import android.accessibilityservice.AccessibilityService;
import android.accessibilityservice.GestureDescription;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.graphics.Path;
import android.graphics.Rect;
import android.os.Build;
import android.view.KeyEvent;
import android.view.accessibility.AccessibilityNodeInfo;
import android.view.accessibility.AccessibilityWindowInfo;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Stremio Android TV subtitle picker (Languages + Tracks) &amp; delay ({@code +/-0.25s}) controller inside
 * {@link RemoteKeyService} ({@code :keys}).
 *
 * <p><b>Why:</b> Android's {@code MediaSession} API does not expose subtitle tracks or timing offsets, and
 * Stremio Android TV renders its player icon bar in Jetpack Compose with unlabeled ({@code NAF="true"})
 * buttons.
 *
 * <p><b>What:</b> Wakes Stremio's player HUD if hidden, locates the Subtitles icon button reliably via both
 * label matching and Stremio's bottom-bar divider geometry (first button after Group 1 divider), scrapes the
 * 3-column Subtitles modal (Languages, Addon/Embedded Tracks, and Delay value), and drives language/track
 * selection and Stremio's floating top Delay bar cleanly via Accessibility.
 */
public final class StremioSubtitleAssist {

    public static final String ACTION_SUBTITLE_CMD = "io.soartv.ACTION_SUBTITLE_CMD";
    public static final String EXTRA_CMD = "cmd";
    public static final String EXTRA_TRACK_LABEL = "trackLabel";
    public static final String EXTRA_TRACK_INDEX = "trackIndex";
    public static final String EXTRA_TRY_HOTKEY = "tryHotkey";
    public static final String SNAPSHOT_FILENAME = "tv_subtitles.json";

    public static final long AUTO_DISMISS_DELAY_MS = 4_000L;
    private static final int MAX_TRAVERSE_NODES = 640;
    private static final int MAX_SNAPSHOT_BYTES = 24576;
    private static final String STREMIO_PACKAGE = "com.stremio.one";

    private static final Pattern DELAY_VALUE_PATTERN = Pattern.compile(
            "([+\\-\\u2212]?\\s*\\d+(?:\\.\\d+)?\\s*(?:ms|s|sec|seconds?))",
            Pattern.CASE_INSENSITIVE
    );

    /** Immutable scraped subtitle language or track option exposed to the Companion Remote. */
    public static final class TrackOption {
        public final int index;
        public final String label;
        public final boolean selected;

        public TrackOption(int index, String label, boolean selected) {
            this.index = index;
            this.label = label != null ? label.trim() : "";
            this.selected = selected;
        }
    }

    /** Immutable cross-process snapshot persisted in {@code filesDir/tv_subtitles.json}. */
    public static final class SubtitleSnapshot {
        public static final SubtitleSnapshot EMPTY = new SubtitleSnapshot(
                false, "", "idle", "", Collections.emptyList(), Collections.emptyList(), 0L);

        public final boolean panelOpen;
        public final String delayLabel;
        public final String lastMethod; // "idle", "hotkey", "accessibility", "unavailable"
        public final String message;
        public final List<TrackOption> languages;
        public final List<TrackOption> tracks;
        public final long updatedAtMs;

        public SubtitleSnapshot(
                boolean panelOpen,
                String delayLabel,
                String lastMethod,
                String message,
                List<TrackOption> tracks,
                long updatedAtMs) {
            this(panelOpen, delayLabel, lastMethod, message, Collections.emptyList(), tracks, updatedAtMs);
        }

        public SubtitleSnapshot(
                boolean panelOpen,
                String delayLabel,
                String lastMethod,
                String message,
                List<TrackOption> languages,
                List<TrackOption> tracks,
                long updatedAtMs) {
            this.panelOpen = panelOpen;
            this.delayLabel = delayLabel != null ? delayLabel.trim() : "";
            this.lastMethod = lastMethod != null ? lastMethod.trim() : "idle";
            this.message = message != null ? message.trim() : "";
            this.languages = languages != null
                    ? Collections.unmodifiableList(new ArrayList<>(languages))
                    : Collections.emptyList();
            this.tracks = tracks != null
                    ? Collections.unmodifiableList(new ArrayList<>(tracks))
                    : Collections.emptyList();
            this.updatedAtMs = updatedAtMs;
        }

        public String toJsonString() {
            StringBuilder sb = new StringBuilder(512);
            sb.append('{');
            sb.append("\"panelOpen\":").append(panelOpen).append(',');
            sb.append("\"delayLabel\":\"").append(escapeJson(delayLabel)).append("\",");
            sb.append("\"lastMethod\":\"").append(escapeJson(lastMethod)).append("\",");
            sb.append("\"message\":\"").append(escapeJson(message)).append("\",");
            sb.append("\"updatedAtMs\":").append(updatedAtMs).append(',');
            sb.append("\"languages\":[");
            for (int i = 0; i < languages.size(); i++) {
                TrackOption lg = languages.get(i);
                if (i > 0) sb.append(',');
                sb.append("{\"index\":").append(lg.index)
                        .append(",\"label\":\"").append(escapeJson(lg.label))
                        .append("\",\"selected\":").append(lg.selected).append('}');
            }
            sb.append("],\"tracks\":[");
            for (int i = 0; i < tracks.size(); i++) {
                TrackOption tr = tracks.get(i);
                if (i > 0) sb.append(',');
                sb.append("{\"index\":").append(tr.index)
                        .append(",\"label\":\"").append(escapeJson(tr.label))
                        .append("\",\"selected\":").append(tr.selected).append('}');
            }
            sb.append("]}");
            return sb.toString();
        }
    }

    private final ScheduledExecutorService worker = Executors.newSingleThreadScheduledExecutor(r -> {
        Thread t = new Thread(r, "soartv-subtitle-assist");
        t.setDaemon(true);
        return t;
    });

    private BroadcastReceiver cmdReceiver;
    private ScheduledFuture<?> autoDismissTask;
    private volatile boolean openedPanelByMacro = false;
    private volatile List<TrackOption> lastModalLanguages = Collections.emptyList();
    private volatile List<TrackOption> lastModalTracks = Collections.emptyList();
    private volatile String lastSelectedLanguageLabel = "";
    private volatile long lastOpenCmdMs = 0L;

    public StremioSubtitleAssist() {}

    /** Pure helper: returns {@code true} if a label represents disabling subtitles ({@code Disabled}/{@code Off}/{@code None}). */
    public static boolean isDisableLabel(String label) {
        String norm = normalize(label);
        return "disabled".equals(norm)
                || "off".equals(norm)
                || "none".equals(norm)
                || "ללא".equals(norm)
                || "כבוי".equals(norm);
    }

    /** Pure helper: returns {@code true} if a node's text/description/id represents a Subtitles trigger button. */
    public static boolean isSubtitleButtonCandidate(String text, String contentDesc, String viewId) {
        String combined = normalize(text) + " " + normalize(contentDesc) + " " + normalize(viewId);
        if (combined.trim().isEmpty()) return false;
        // Never match subtitle addon/provider names (e.g. "OpenSubtitles v3+", "SubDL", "SubSource") inside track lists.
        if (combined.contains("opensubtitles")
                || combined.contains("subdl")
                || combined.contains("subsource")
                || combined.contains("aiostreams")) {
            return false;
        }
        if (combined.contains("audio") && !combined.contains("sub") && !combined.contains("caption")) {
            return false;
        }
        return combined.contains("subtitle")
                || combined.contains("captions")
                || combined.contains("closed caption")
                || combined.contains("sub_btn")
                || combined.contains("subtitles_btn")
                || combined.contains("icon_subtitles")
                || combined.contains("כתוביות")
                || normalize(text).equals("cc")
                || normalize(contentDesc).equals("cc");
    }

    /**
     * Pure JVM-testable target selector for Stremio's floating top Delay bar.
     *
     * <p>Stremio 1.14.1's floating Delay bar ({@code Llj8;.f -> Lh55;}) renders 5 children horizontally:
     * {@code [0: Play/Pause (clickable)] [1: - (focusable, pointerInput)] [2: "0.0s" readout] [3: + (focusable, pointerInput)] [4: Close/Reset (clickable)]}.
     * Filtering for {@code clickable=true} erroneously skips indices 1 and 3 and clicks Play/Pause or Close instead.
     * This helper selects the child immediately adjacent to the readout on the left ({@code increase=false}) or
     * right ({@code increase=true}), ignoring degenerate zero-size nodes.
     */
    public static int findFloatingDelayStepTargetIndex(List<int[]> childBounds, int readoutIndex, boolean increase) {
        if (childBounds == null || childBounds.size() < 3
                || readoutIndex < 0 || readoutIndex >= childBounds.size()) {
            return -1;
        }
        int[] readout = childBounds.get(readoutIndex);
        if (readout == null || readout.length < 4) return -1;
        int readoutCenterX = (readout[0] + readout[2]) / 2;

        int bestIdx = -1;
        int bestDist = Integer.MAX_VALUE;
        for (int i = 0; i < childBounds.size(); i++) {
            if (i == readoutIndex) continue;
            int[] b = childBounds.get(i);
            if (b == null || b.length < 4) continue;
            int w = b[2] - b[0];
            int h = b[3] - b[1];
            if (w < 16 || h < 16) continue;
            int cx = (b[0] + b[2]) / 2;
            if (increase) {
                if (cx > readoutCenterX) {
                    int dist = cx - readoutCenterX;
                    if (dist < bestDist) {
                        bestDist = dist;
                        bestIdx = i;
                    }
                }
            } else {
                if (cx < readoutCenterX) {
                    int dist = readoutCenterX - cx;
                    if (dist < bestDist) {
                        bestDist = dist;
                        bestIdx = i;
                    }
                }
            }
        }
        return bestIdx;
    }

    /**
     * Pure JVM-testable guard for Stremio 1.14.1's {@code Luq3} language-toggle behavior:
     * clicking an already-active language in Column 1 toggles subtitles OFF ({@code Disabled})
     * and empties Column 2 ({@code scrapedTracksAfterClick == 0}). When the user explicitly
     * tapped a real language (not {@code Disabled}/{@code Off}), seeing 0 tracks after the
     * click means Stremio toggled it off and we must click the language once more to re-enable it.
     */
    public static boolean shouldReclickLanguageAfterToggleOff(String clickedLabel, int scrapedTracksAfterClick) {
        if (clickedLabel == null || clickedLabel.trim().isEmpty()) return false;
        if (isDisableLabel(clickedLabel)) return false;
        return scrapedTracksAfterClick <= 0;
    }

    /**
     * Pure JVM-testable bounds filter distinguishing genuine Column 1/2 modal list rows
     * (e.g. {@code 365x84} languages or {@code 486x96} tracks on 1080p) from full-modal
     * scrims/containers ({@code w > 55% rootW} or {@code h > 220px}) so BFS always descends
     * into clickable dialog backdrops instead of skipping all children.
     */
    public static boolean isModalItemBounds(int left, int top, int right, int bottom, int rootWidth) {
        int w = right - left;
        int h = bottom - top;
        int safeRootW = rootWidth > 0 ? rootWidth : 1920;
        if (w < 40 || h < 28) return false;
        if (w > (int) (safeRootW * 0.55f) || h > 220) return false;
        return true;
    }

    private static final Pattern TRACK_INDEX_SUFFIX_PATTERN = Pattern.compile("\\s*[\\u00B7\\-]?\\s*#(\\d+)$");

    /** Strips any trailing disambiguation suffix like {@code " · #2"} added to duplicate track labels. */
    public static String stripTrackNumberSuffix(String label) {
        if (label == null) return "";
        return TRACK_INDEX_SUFFIX_PATTERN.matcher(label.trim()).replaceFirst("").trim();
    }

    /** Extracts a 1-based duplicate occurrence number from a suffix like {@code "AIOStreams · VTT · #3"}, or {@code -1}. */
    private static int extractTrackOccurrenceNumber(String label) {
        if (label == null) return -1;
        Matcher m = TRACK_INDEX_SUFFIX_PATTERN.matcher(label.trim());
        if (!m.find()) return -1;
        try {
            return Integer.parseInt(m.group(1));
        } catch (NumberFormatException ignored) {
            return -1;
        }
    }

    /**
     * Pure JVM-testable disambiguator for Stremio Column 2 tracks when multiple subtitles of the same language
     * share identical addon/format labels (e.g. several {@code "AIOStreams · VTT"} rows). Keeps unique labels
     * untouched and appends {@code " · #1"}, {@code " · #2"}, ... to repeated labels while preserving exact indices.
     */
    public static List<TrackOption> disambiguateDuplicateTrackLabels(List<TrackOption> rawTracks) {
        if (rawTracks == null || rawTracks.isEmpty()) return Collections.emptyList();
        java.util.Map<String, Integer> totals = new java.util.HashMap<>();
        for (TrackOption tr : rawTracks) {
            String key = normalize(tr.label);
            totals.put(key, totals.getOrDefault(key, 0) + 1);
        }
        java.util.Map<String, Integer> seen = new java.util.HashMap<>();
        List<TrackOption> out = new ArrayList<>(rawTracks.size());
        for (int i = 0; i < rawTracks.size(); i++) {
            TrackOption tr = rawTracks.get(i);
            String key = normalize(tr.label);
            int total = totals.getOrDefault(key, 1);
            String display = tr.label;
            if (total > 1 && !display.isEmpty()) {
                int occ = seen.getOrDefault(key, 0) + 1;
                seen.put(key, occ);
                display = display + " \u00B7 #" + occ;
            }
            out.add(new TrackOption(i, display, tr.selected));
        }
        return out;
    }

    /**
     * Pure JVM-testable safe selector for a row inside Column 1 (Languages) or Column 2 (Tracks) of Stremio's
     * Subtitles modal. Supports selecting a specific track among multiple identical-label tracks (by matching
     * {@code wantedIndex} first when its base label matches, or by {@code #N} occurrence suffix) while guaranteeing
     * that an ambiguous or fallback index never accidentally clicks {@code Disabled}/{@code Off}.
     */
    public static int selectModalColumnTargetIndex(List<String> columnLabels, String wantedLabel, int wantedIndex) {
        if (columnLabels == null || columnLabels.isEmpty()) return -1;
        String targetNorm = normalize(wantedLabel);
        String targetBase = normalize(stripTrackNumberSuffix(wantedLabel));
        int targetOcc = extractTrackOccurrenceNumber(wantedLabel);

        if (!targetNorm.isEmpty()) {
            // 1. Index-first match when the row at wantedIndex has the exact matching base label (crucial for
            //    multiple tracks of the same language sharing e.g. "AIOStreams · VTT").
            if (wantedIndex >= 0 && wantedIndex < columnLabels.size()) {
                String atIdxRaw = columnLabels.get(wantedIndex);
                String atIdxNorm = normalize(atIdxRaw);
                String atIdxBase = normalize(stripTrackNumberSuffix(atIdxRaw));
                if ((atIdxNorm.equals(targetNorm) || (!targetBase.isEmpty() && atIdxBase.equals(targetBase)))
                        && (isDisableLabel(targetNorm) || !isDisableLabel(atIdxRaw))) {
                    return wantedIndex;
                }
            }
            // 2. If wantedLabel carried a "#N" duplicate occurrence tag, pick the N-th matching base label.
            if (targetOcc > 0 && !targetBase.isEmpty()) {
                int occ = 0;
                for (int i = 0; i < columnLabels.size(); i++) {
                    String base = normalize(stripTrackNumberSuffix(columnLabels.get(i)));
                    if (base.equals(targetBase)) {
                        occ++;
                        if (occ == targetOcc && !isDisableLabel(columnLabels.get(i))) {
                            return i;
                        }
                    }
                }
            }
            // 3. Exact normalized label match (handles languages & unique tracks cleanly).
            for (int i = 0; i < columnLabels.size(); i++) {
                String curRaw = columnLabels.get(i);
                if (normalize(curRaw).equals(targetNorm)
                        || (!targetBase.isEmpty() && normalize(stripTrackNumberSuffix(curRaw)).equals(targetBase))) {
                    if (isDisableLabel(targetNorm) || !isDisableLabel(curRaw)) {
                        return i;
                    }
                }
            }
            // 4. Fallback to wantedIndex ONLY if it is NOT a disable row.
            if (wantedIndex >= 0 && wantedIndex < columnLabels.size()
                    && !isDisableLabel(columnLabels.get(wantedIndex))) {
                return wantedIndex;
            }
            return -1;
        }
        if (wantedIndex >= 0 && wantedIndex < columnLabels.size()
                && !isDisableLabel(columnLabels.get(wantedIndex))) {
            return wantedIndex;
        }
        return -1;
    }

    /**
     * Pure JVM-testable geometry matcher for Stremio Android TV's Jetpack Compose player bottom bar.
     *
     * <p>Stremio's bottom HUD renders a horizontal row of square clickable {@code NAF="true"} buttons
     * split into 3 groups by vertical dividers:
     * {@code [Play, (Next Ep), Restart] | [Subtitles, Audio, Speed, Fit] | [Streams, Episodes]}.
     * Given the screen bounds {@code [left, top, right, bottom]} of candidate clickable buttons along the
     * bottom control row (sorted left-to-right), returns the index of the very first button immediately
     * after Divider 1 (which is ALWAYS Subtitles on both Series and Movies), or {@code -1} if not found.
     */
    public static int findComposeSubtitleButtonIndex(List<int[]> sortedRowBounds) {
        if (sortedRowBounds == null || sortedRowBounds.size() < 4) return -1;
        List<Integer> gaps = new ArrayList<>(sortedRowBounds.size() - 1);
        for (int i = 0; i < sortedRowBounds.size() - 1; i++) {
            int gap = sortedRowBounds.get(i + 1)[0] - sortedRowBounds.get(i)[2];
            gaps.add(Math.max(0, gap));
        }
        List<Integer> sortedGaps = new ArrayList<>(gaps);
        Collections.sort(sortedGaps);
        // Normal intra-group button gap is the lower quartile / median (e.g. ~18px on 1080p)
        int baseGap = Math.max(8, sortedGaps.get(sortedGaps.size() / 3));
        int dividerThreshold = Math.max(baseGap + 14, (int) Math.round(baseGap * 1.8));
        // Divider 1 appears after 1..4 playback buttons (index 1, 2, or 3 -> next button is Subtitles)
        for (int i = 0; i < Math.min(4, gaps.size()); i++) {
            if (gaps.get(i) >= dividerThreshold) {
                return i + 1;
            }
        }
        // Fallback if Stremio ever drops the divider spacing: index 3 on 8-9 button series bar, 2 on 6-7 button movie bar
        return sortedRowBounds.size() >= 8 ? 3 : 2;
    }

    /** Pure helper: returns {@code true} if a node represents a subtitle delay decrease ({@code -}) button. */
    public static boolean isDelayDecreaseCandidate(String text, String contentDesc, String viewId, String parentContext) {
        String t = normalize(text);
        String d = normalize(contentDesc);
        String id = normalize(viewId);
        String p = normalize(parentContext);
        if (id.contains("delay") && (id.contains("minus") || id.contains("dec") || id.contains("sub") || id.contains("prev") || id.contains("left"))) {
            return true;
        }
        if ((d.contains("delay") || d.contains("sync") || d.contains("offset") || p.contains("delay"))
                && (d.contains("decrease") || d.contains("minus") || d.contains("earlier") || t.equals("-") || t.equals("\u2212"))) {
            return true;
        }
        if ((t.equals("-") || t.equals("\u2212") || t.equals("-0.25s") || t.equals("-250ms") || t.equals("-0.25"))
                && (p.contains("delay") || p.contains("subtitle") || p.contains("sync") || id.contains("delay") || id.contains("offset"))) {
            return true;
        }
        return false;
    }

    /** Pure helper: returns {@code true} if a node represents a subtitle delay increase ({@code +}) button. */
    public static boolean isDelayIncreaseCandidate(String text, String contentDesc, String viewId, String parentContext) {
        String t = normalize(text);
        String d = normalize(contentDesc);
        String id = normalize(viewId);
        String p = normalize(parentContext);
        if (id.contains("delay") && (id.contains("plus") || id.contains("inc") || id.contains("add") || id.contains("next") || id.contains("right"))) {
            return true;
        }
        if ((d.contains("delay") || d.contains("sync") || d.contains("offset") || p.contains("delay"))
                && (d.contains("increase") || d.contains("plus") || d.contains("later") || t.equals("+"))) {
            return true;
        }
        if ((t.equals("+") || t.equals("+0.25s") || t.equals("+250ms") || t.equals("+0.25"))
                && (p.contains("delay") || p.contains("subtitle") || p.contains("sync") || id.contains("delay") || id.contains("offset"))) {
            return true;
        }
        return false;
    }

    /** Pure helper: extracts a human-readable delay readout like {@code "+0.25s"}, {@code "0.0s"}, or {@code "-250ms"}. */
    public static String extractDelayReadout(String rawText) {
        if (rawText == null || rawText.trim().isEmpty()) return "";
        String clean = rawText.trim();
        Matcher m = DELAY_VALUE_PATTERN.matcher(clean);
        if (m.find()) {
            return m.group(1).replace('\u2212', '-').replaceAll("\\s+", "");
        }
        return "";
    }

    /** Pure helper: filters UI labels to identify selectable subtitle track/language items. */
    public static boolean isTrackItemCandidate(String label, String viewId) {
        String raw = label != null ? label.trim() : "";
        if (raw.length() < 2 || raw.length() > 64) return false;
        String lower = raw.toLowerCase(Locale.ROOT);
        if (lower.equals("subtitles") || lower.equals("audio") || lower.equals("delay")
                || lower.equals("size") || lower.equals("vertical offset") || lower.equals("settings")
                || lower.equals("cancel") || lower.equals("close") || lower.equals("back")
                || lower.equals("+") || lower.equals("-") || lower.equals("\u2212")) {
            return false;
        }
        if (extractDelayReadout(raw).equals(raw.replaceAll("\\s+", ""))) return false;
        if (lower.matches("^\\d{1,2}:\\d{2}(?::\\d{2})?$")) return false;
        if (lower.matches("^\\d+%$")) return false;
        String vid = normalize(viewId);
        if (vid.contains("subtitle") || vid.contains("track") || vid.contains("lang")) return true;
        return lower.equals("off") || lower.equals("none") || lower.equals("disabled")
                || lower.contains("english") || lower.contains("hebrew") || lower.contains("עברית")
                || lower.contains("spanish") || lower.contains("french") || lower.contains("german")
                || lower.contains("arabic") || lower.contains("russian") || lower.contains("portuguese")
                || lower.contains("italian") || lower.contains("japanese") || lower.contains("korean")
                || lower.contains("embedded") || lower.contains("opensubtitles") || lower.contains("addon")
                || lower.contains("aiostreams") || lower.contains("subdl") || lower.contains("subsource")
                || lower.contains("vtt") || lower.contains("srt")
                || lower.contains("sdh") || lower.contains("forced") || lower.startsWith("track ");
    }

    /** Dispatches a package-scoped broadcast from {@link RemoteControlServer} ({@code :home}) to {@link RemoteKeyService}. */
    public static void dispatchCommand(Context context, String cmd, String trackLabel, int trackIndex, boolean tryHotkey) {
        if (context == null || cmd == null || cmd.trim().isEmpty()) return;
        try {
            Intent i = new Intent(ACTION_SUBTITLE_CMD);
            i.setPackage(context.getPackageName());
            i.putExtra(EXTRA_CMD, cmd.trim());
            if (trackLabel != null) i.putExtra(EXTRA_TRACK_LABEL, trackLabel);
            i.putExtra(EXTRA_TRACK_INDEX, trackIndex);
            i.putExtra(EXTRA_TRY_HOTKEY, tryHotkey);
            context.sendBroadcast(i);
        } catch (Throwable t) {
            AppLog.w("StremioSubtitleAssist: dispatchCommand failed", t);
        }
    }

    /** Reads raw JSON snapshot persisted by {@link StremioSubtitleAssist} (never throws). */
    public static String readSnapshotJson(Context context) {
        if (context == null) return SubtitleSnapshot.EMPTY.toJsonString();
        return readSnapshotJson(context.getFilesDir());
    }

    /** Reads raw JSON snapshot from {@code filesDir/tv_subtitles.json}. */
    public static String readSnapshotJson(File filesDir) {
        if (filesDir == null) return SubtitleSnapshot.EMPTY.toJsonString();
        File target = new File(filesDir, SNAPSHOT_FILENAME);
        if (!target.exists() || target.length() <= 0 || target.length() > MAX_SNAPSHOT_BYTES) {
            return SubtitleSnapshot.EMPTY.toJsonString();
        }
        try {
            byte[] buf = new byte[(int) target.length()];
            int n;
            try (FileInputStream fis = new FileInputStream(target)) {
                n = fis.read(buf);
            }
            return n > 0 ? new String(buf, 0, n, StandardCharsets.UTF_8) : SubtitleSnapshot.EMPTY.toJsonString();
        } catch (Throwable ignored) {
            return SubtitleSnapshot.EMPTY.toJsonString();
        }
    }

    /** Attaches the command receiver when {@link RemoteKeyService} connects. */
    public void attach(AccessibilityService service) {
        if (service == null) return;
        detach(service);
        cmdReceiver = new BroadcastReceiver() {
            @Override
            public void onReceive(Context context, Intent intent) {
                if (intent == null || !ACTION_SUBTITLE_CMD.equals(intent.getAction())) return;
                final String cmd = intent.getStringExtra(EXTRA_CMD);
                final String trackLabel = intent.getStringExtra(EXTRA_TRACK_LABEL);
                final int trackIndex = intent.getIntExtra(EXTRA_TRACK_INDEX, -1);
                final boolean tryHotkey = intent.getBooleanExtra(EXTRA_TRY_HOTKEY, false);
                worker.execute(() -> handleCommand(service, cmd, trackLabel, trackIndex, tryHotkey));
            }
        };
        try {
            IntentFilter filter = new IntentFilter(ACTION_SUBTITLE_CMD);
            if (Build.VERSION.SDK_INT >= 33) {
                service.registerReceiver(cmdReceiver, filter, Context.RECEIVER_NOT_EXPORTED);
            } else {
                service.registerReceiver(cmdReceiver, filter);
            }
        } catch (Throwable t) {
            AppLog.w("StremioSubtitleAssist: registerReceiver failed", t);
            cmdReceiver = null;
        }
    }

    /** Detaches receiver and cancels any pending auto-dismiss timer. */
    public void detach(AccessibilityService service) {
        cancelAutoDismiss();
        if (service != null && cmdReceiver != null) {
            try {
                service.unregisterReceiver(cmdReceiver);
            } catch (Throwable ignored) {
            }
        }
        cmdReceiver = null;
    }

    private void handleCommand(
            AccessibilityService service,
            String rawCmd,
            String trackLabel,
            int trackIndex,
            boolean tryHotkey) {
        if (rawCmd == null) return;
        String cmd = rawCmd.trim().toLowerCase(Locale.ROOT);
        Context app = service.getApplicationContext();

        if ("captions_toggle".equals(cmd)) {
            sendAdbKey(app, KeyEvent.KEYCODE_CAPTIONS);
            return;
        }

        if ("sub_close_menu".equals(cmd)) {
            cancelAutoDismiss();
            openedPanelByMacro = false;
            lastModalLanguages = Collections.emptyList();
            lastModalTracks = Collections.emptyList();
            lastSelectedLanguageLabel = "";
            dismissOpenSubtitleOverlays(service);
            writeSnapshot(app.getFilesDir(), new SubtitleSnapshot(
                    false,
                    "",
                    "idle",
                    "",
                    Collections.emptyList(),
                    Collections.emptyList(),
                    System.currentTimeMillis()
            ));
            return;
        }

        boolean isMinus = "sub_delay_minus".equals(cmd);
        boolean isPlus = "sub_delay_plus".equals(cmd);
        if (isMinus || isPlus) {
            boolean adjusted = adjustStremioDelay(service, isPlus);
            String delayReadout = readVisibleDelayReadout(service);
            AppLog.i("StremioSubtitleAssist: " + cmd + " adjusted=" + adjusted + " delay=" + delayReadout);
            if (adjusted) {
                scheduleAutoDismiss(service);
                writeSnapshot(app.getFilesDir(), new SubtitleSnapshot(
                        true,
                        delayReadout,
                        "accessibility",
                        delayReadout.isEmpty()
                                ? (isPlus ? "Subtitle delay +0.1s" : "Subtitle delay -0.1s")
                                : ("Delay: " + delayReadout),
                        lastModalLanguages,
                        lastModalTracks,
                        System.currentTimeMillis()
                ));
            } else {
                writeSnapshot(app.getFilesDir(), new SubtitleSnapshot(
                        isSubtitlesModalOpen(service) || isFloatingDelayBarOpen(service),
                        delayReadout,
                        "unavailable",
                        "Could not adjust Stremio subtitle delay",
                        lastModalLanguages,
                        lastModalTracks,
                        System.currentTimeMillis()
                ));
            }
            return;
        }

        if ("sub_open_menu".equals(cmd) || "sub_list_tracks".equals(cmd)) {
            cancelAutoDismiss();
            long now = System.currentTimeMillis();
            if (now - lastOpenCmdMs < 450L && isSubtitlesModalOpen(service)) {
                publishModalSnapshot(service, app, true);
                return;
            }
            lastOpenCmdMs = now;
            boolean alreadyOpen = isSubtitlesModalOpen(service);
            boolean opened = alreadyOpen || ensureSubtitlePanelOpen(service);
            sleepQuiet(alreadyOpen ? 80L : (opened ? 380L : 180L));
            publishModalSnapshot(service, app, opened);
            return;
        }

        if ("sub_select_language".equals(cmd)) {
            cancelAutoDismiss();
            if (!isSubtitlesModalOpen(service)) {
                ensureSubtitlePanelOpen(service);
                sleepQuiet(380L);
            }
            boolean clicked = clickModalColumnItem(service, 1, trackLabel, trackIndex);
            boolean isDisable = isDisableLabel(trackLabel);
            if (clicked && isDisable) {
                sleepQuiet(180L);
                dismissPanelIfOpened(service);
                lastModalLanguages = Collections.emptyList();
                lastModalTracks = Collections.emptyList();
                lastSelectedLanguageLabel = "";
                writeSnapshot(app.getFilesDir(), new SubtitleSnapshot(
                        false,
                        "",
                        "accessibility",
                        "Subtitles disabled",
                        Collections.emptyList(),
                        Collections.emptyList(),
                        System.currentTimeMillis()
                ));
                return;
            }
            if (clicked && !isDisable) {
                lastSelectedLanguageLabel = trackLabel != null ? trackLabel.trim() : "";
                sleepQuiet(340L);
                List<TrackOption> checkLangs = new ArrayList<>();
                List<TrackOption> checkTracks = new ArrayList<>();
                scrapeThreeColumnSubtitleModal(service, checkLangs, checkTracks);
                // Stremio 1.14.1 (Luq3) toggles an already-active language to Disabled (emptying Column 2).
                // Automatically re-click once to keep the chosen language active and display its tracks.
                if (shouldReclickLanguageAfterToggleOff(trackLabel, checkTracks.size())) {
                    AppLog.i("StremioSubtitleAssist: language '" + trackLabel
                            + "' toggled off by Stremio (tracks=0) — re-clicking to keep active");
                    clickModalColumnItem(service, 1, trackLabel, trackIndex);
                    sleepQuiet(340L);
                }
            } else {
                sleepQuiet(300L);
            }
            publishModalSnapshot(service, app, clicked);
            return;
        }

        if ("sub_select_track".equals(cmd)) {
            cancelAutoDismiss();
            if (!isSubtitlesModalOpen(service)) {
                ensureSubtitlePanelOpen(service);
                sleepQuiet(340L);
            }
            boolean selected = clickModalColumnItem(service, 2, trackLabel, trackIndex);
            if (!selected && !isDisableLabel(trackLabel)) {
                selected = clickModalColumnItem(service, 1, trackLabel, trackIndex);
            }
            if (selected) {
                sleepQuiet(220L);
                dismissPanelIfOpened(service);
            }
            writeSnapshot(app.getFilesDir(), new SubtitleSnapshot(
                    !selected,
                    readVisibleDelayReadout(service),
                    selected ? "accessibility" : "unavailable",
                    selected ? ("Selected subtitle: " + (trackLabel != null ? trackLabel : "track")) : "Track not found on screen",
                    lastModalLanguages,
                    lastModalTracks,
                    System.currentTimeMillis()
            ));
        }
    }

    private void publishModalSnapshot(AccessibilityService service, Context app, boolean openedOk) {
        List<TrackOption> languages = new ArrayList<>();
        List<TrackOption> tracks = new ArrayList<>();
        scrapeThreeColumnSubtitleModal(service, languages, tracks);
        // Compose Dialog transitions on Android TV can take 400-1000ms before all 3 columns report bounds;
        // retry up to 4 times when the modal is opening so the phone never receives an empty language list.
        for (int attempt = 0; attempt < 4 && languages.isEmpty() && (openedOk || isSubtitlesModalOpen(service)); attempt++) {
            sleepQuiet(260L);
            languages.clear();
            tracks.clear();
            scrapeThreeColumnSubtitleModal(service, languages, tracks);
        }
        String delayReadout = readVisibleDelayReadout(service);
        boolean modalVisible = isSubtitlesModalOpen(service) || !languages.isEmpty() || !tracks.isEmpty();
        if (!languages.isEmpty()) {
            lastModalLanguages = Collections.unmodifiableList(new ArrayList<>(languages));
        }
        if (!tracks.isEmpty()) {
            lastModalTracks = Collections.unmodifiableList(new ArrayList<>(tracks));
        }
        AppLog.i("StremioSubtitleAssist: publish modalVisible=" + modalVisible
                + " langs=" + languages.size() + " tracks=" + tracks.size() + " delay=" + delayReadout);
        String msg;
        if (!languages.isEmpty() || !tracks.isEmpty()) {
            msg = languages.size() + " languages · " + tracks.size() + " tracks";
        } else if (modalVisible || openedOk) {
            msg = "Opened Stremio subtitles panel on TV";
        } else {
            msg = "Start playing a video in Stremio to adjust subtitles";
        }
        writeSnapshot(app.getFilesDir(), new SubtitleSnapshot(
                modalVisible,
                delayReadout,
                modalVisible ? "accessibility" : "unavailable",
                msg,
                languages,
                tracks,
                System.currentTimeMillis()
        ));
    }

    /**
     * Drives Stremio's Delay control:
     * 1. If the floating top Delay bar ({@code [Play] [-] [0.0s] [+] [Close]}) is already visible, step it directly.
     * 2. Otherwise open the Subtitles modal, click the {@code Delay} row in Column 3 to open the floating
     *    Delay bar, and then activate the inner {@code -} or {@code +} stepper node.
     */
    private boolean adjustStremioDelay(AccessibilityService service, boolean increase) {
        // 1. If Stremio's top floating Delay bar is already visible, step it directly.
        if (isFloatingDelayBarOpen(service)) {
            if (stepFloatingDelayBar(service, increase)) {
                return true;
            }
        }
        // 2. Check legacy explicit - / + buttons (non-Stremio or older versions).
        if (clickDelayButton(service, increase)) {
            return true;
        }
        // 3. Open Subtitles modal if needed.
        if (!isSubtitlesModalOpen(service)) {
            if (!ensureSubtitlePanelOpen(service)) {
                return false;
            }
            sleepQuiet(340L);
        }
        // 4. Click the "Delay" row in Column 3 of Stremio's Subtitles modal.
        if (clickDelayRowInSubtitleModal(service)) {
            openedPanelByMacro = true;
            sleepQuiet(320L);
            if (!isFloatingDelayBarOpen(service)) {
                sleepQuiet(220L);
            }
            if (stepFloatingDelayBar(service, increase)) {
                return true;
            }
        }
        return clickDelayButton(service, increase);
    }

    private boolean ensureSubtitlePanelOpen(AccessibilityService service) {
        if (isSubtitlesModalOpen(service) || hasDelayButtonsVisible(service)) {
            return true;
        }
        if (isFloatingDelayBarOpen(service)) {
            // Dismiss floating delay bar back to player/modal before checking whether the modal is already open.
            try {
                service.performGlobalAction(AccessibilityService.GLOBAL_ACTION_BACK);
                sleepQuiet(260L);
            } catch (Throwable ignored) {
            }
            if (isSubtitlesModalOpen(service)) {
                return true;
            }
        }
        if (clickSubtitleTrigger(service)) {
            openedPanelByMacro = true;
            return true;
        }
        // Wake hidden player HUD with DPAD_UP, wait for Compose HUD animation, then click Subtitles button.
        sendAdbKey(service.getApplicationContext(), KeyEvent.KEYCODE_DPAD_UP);
        sleepQuiet(420L);
        if (isSubtitlesModalOpen(service) || hasDelayButtonsVisible(service)) {
            return true;
        }
        if (clickSubtitleTrigger(service)) {
            openedPanelByMacro = true;
            return true;
        }
        return false;
    }

    /**
     * Collects Accessibility window roots prioritizing Stremio ({@code com.stremio.one}) interactive
     * windows (dialogs/modals first, then main activity), falling back to {@code getRootInActiveWindow()}.
     * Caller MUST recycle every returned node.
     */
    private static List<AccessibilityNodeInfo> collectStremioRoots(AccessibilityService service) {
        List<AccessibilityNodeInfo> stremioRoots = new ArrayList<>();
        List<AccessibilityNodeInfo> otherRoots = new ArrayList<>();
        try {
            List<AccessibilityWindowInfo> windows = service.getWindows();
            if (windows != null) {
                for (int i = 0; i < windows.size(); i++) {
                    AccessibilityWindowInfo w = windows.get(i);
                    if (w == null) continue;
                    int type = w.getType();
                    if (type != AccessibilityWindowInfo.TYPE_APPLICATION
                            && type != AccessibilityWindowInfo.TYPE_SYSTEM) {
                        continue;
                    }
                    AccessibilityNodeInfo r = w.getRoot();
                    if (r == null) continue;
                    String pkg = str(r.getPackageName()).toLowerCase(Locale.ROOT);
                    if (STREMIO_PACKAGE.equals(pkg)) {
                        // Put focused/topmost dialog windows ahead of background player windows.
                        if (w.isFocused() || w.isActive()) {
                            stremioRoots.add(0, r);
                        } else {
                            stremioRoots.add(r);
                        }
                    } else if (type == AccessibilityWindowInfo.TYPE_APPLICATION && otherRoots.isEmpty()) {
                        otherRoots.add(r);
                    } else {
                        safeRecycle(r);
                    }
                }
            }
        } catch (Throwable ignored) {
        }
        if (!stremioRoots.isEmpty()) {
            for (AccessibilityNodeInfo r : otherRoots) safeRecycle(r);
            return stremioRoots;
        }
        AccessibilityNodeInfo active = service.getRootInActiveWindow();
        if (active != null) {
            for (AccessibilityNodeInfo r : otherRoots) safeRecycle(r);
            stremioRoots.add(active);
            return stremioRoots;
        }
        return otherRoots;
    }

    private boolean isSubtitlesModalOpen(AccessibilityService service) {
        List<AccessibilityNodeInfo> roots = collectStremioRoots(service);
        try {
            for (AccessibilityNodeInfo root : roots) {
                if (isSubtitlesModalInTree(root)) return true;
            }
            return false;
        } finally {
            for (AccessibilityNodeInfo r : roots) safeRecycle(r);
        }
    }

    private static boolean isSubtitlesModalInTree(AccessibilityNodeInfo root) {
        if (root == null) return false;
        boolean hasSubHeader = false;
        boolean hasModalMarker = false;
        ArrayDeque<AccessibilityNodeInfo> q = new ArrayDeque<>();
        q.add(AccessibilityNodeInfo.obtain(root));
        int visited = 0;
        while (!q.isEmpty() && visited < MAX_TRAVERSE_NODES) {
            AccessibilityNodeInfo cur = q.poll();
            if (cur == null) continue;
            visited++;
            String t = normalize(str(cur.getText()));
            if ("subtitles".equals(t)) hasSubHeader = true;
            if ("delay".equals(t) || "disabled".equals(t) || "vertical offset".equals(t)) hasModalMarker = true;
            if (hasSubHeader && hasModalMarker) {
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

    private boolean isFloatingDelayBarOpen(AccessibilityService service) {
        AccessibilityNodeInfo bar = findFloatingDelayBarContainer(service);
        if (bar != null) {
            safeRecycle(bar);
            return true;
        }
        return false;
    }

    /**
     * Locates Stremio's top floating Delay bar container (bounds near top of screen {@code top < 200},
     * containing a delay readout TextView like {@code "0.0s"} flanked by focusable {@code -} and {@code +} nodes).
     */
    private AccessibilityNodeInfo findFloatingDelayBarContainer(AccessibilityService service) {
        List<AccessibilityNodeInfo> roots = collectStremioRoots(service);
        try {
            for (AccessibilityNodeInfo root : roots) {
                ArrayDeque<AccessibilityNodeInfo> q = new ArrayDeque<>();
                q.add(AccessibilityNodeInfo.obtain(root));
                int visited = 0;
                while (!q.isEmpty() && visited < MAX_TRAVERSE_NODES) {
                    AccessibilityNodeInfo cur = q.poll();
                    if (cur == null) continue;
                    visited++;
                    String t = str(cur.getText());
                    if (!t.isEmpty() && !extractDelayReadout(t).isEmpty()) {
                        Rect r = new Rect();
                        cur.getBoundsInScreen(r);
                        if (r.top >= 0 && r.bottom <= 240) {
                            AccessibilityNodeInfo parent = cur.getParent();
                            if (parent != null && parent.getChildCount() >= 3) {
                                safeRecycle(cur);
                                while (!q.isEmpty()) safeRecycle(q.poll());
                                return parent;
                            }
                            safeRecycle(parent);
                        }
                    }
                    for (int i = 0; i < cur.getChildCount(); i++) {
                        AccessibilityNodeInfo ch = cur.getChild(i);
                        if (ch != null) q.add(ch);
                    }
                    safeRecycle(cur);
                }
                while (!q.isEmpty()) safeRecycle(q.poll());
            }
            return null;
        } finally {
            for (AccessibilityNodeInfo r : roots) safeRecycle(r);
        }
    }

    /**
     * Steps Stremio's floating top Delay bar left ({@code -0.1s}) or right ({@code +0.1s}).
     *
     * <p>In Stremio 1.14.1 ({@code Llj8;.f -> Lh55; -> Lj91;.c}), the actual {@code -} and {@code +} buttons are
     * children 1 and 3 ({@code clickable=false, focusable=true}), wired to Compose {@code PointerInputEventHandler}
     * ({@code detectTapGestures}) and {@code onKeyEvent(DPAD_CENTER/ENTER)}. Children 0 and 4 ({@code clickable=true})
     * are Play/Pause and Close/Reset, so we NEVER filter by {@code isClickable()}.
     */
    private boolean stepFloatingDelayBar(AccessibilityService service, boolean increase) {
        AccessibilityNodeInfo bar = findFloatingDelayBarContainer(service);
        if (bar == null) return false;
        String delayBefore = readVisibleDelayReadout(service);
        List<AccessibilityNodeInfo> children = new ArrayList<>();
        List<int[]> boundsList = new ArrayList<>();
        int readoutIdx = -1;
        try {
            int cc = bar.getChildCount();
            for (int i = 0; i < cc; i++) {
                AccessibilityNodeInfo ch = bar.getChild(i);
                if (ch == null) continue;
                Rect r = new Rect();
                ch.getBoundsInScreen(r);
                int idx = children.size();
                children.add(ch);
                boundsList.add(new int[]{r.left, r.top, r.right, r.bottom});
                if (readoutIdx < 0) {
                    String t = str(ch.getText());
                    if (!t.isEmpty() && !extractDelayReadout(t).isEmpty()) {
                        readoutIdx = idx;
                    }
                }
            }
            int targetIdx = findFloatingDelayStepTargetIndex(boundsList, readoutIdx, increase);
            if (targetIdx < 0 || targetIdx >= children.size()) {
                AppLog.w("StremioSubtitleAssist: floating delay bar missing step target (children="
                        + children.size() + " readoutIdx=" + readoutIdx + ")");
                return false;
            }
            AccessibilityNodeInfo target = children.get(targetIdx);
            int[] tb = boundsList.get(targetIdx);
            int cx = (tb[0] + tb[2]) / 2;
            int cy = (tb[1] + tb[3]) / 2;
            Context app = service.getApplicationContext();

            // 1. Primary: tap center of inner '-' / '+' node via loopback ADB (triggers Compose pointerInput detectTapGestures).
            boolean sent = sendAdbTap(app, cx, cy);
            if (!sent) {
                // 1b. Zero-ADB native Accessibility tap gesture fallback.
                sent = dispatchTapGesture(service, cx, cy);
            }
            if (sent) {
                sleepQuiet(180L);
                String delayAfter = readVisibleDelayReadout(service);
                if (!delayAfter.isEmpty() && !delayAfter.equals(delayBefore)) {
                    AppLog.i("StremioSubtitleAssist: delay tap ok (" + cx + "," + cy + ") " + delayBefore + " -> " + delayAfter);
                    return true;
                }
            }

            // 2. Fallback: native Accessibility gesture tap (if ADB tap returned unchanged).
            if (dispatchTapGesture(service, cx, cy)) {
                sleepQuiet(180L);
                String delayAfter = readVisibleDelayReadout(service);
                if (!delayAfter.isEmpty() && !delayAfter.equals(delayBefore)) {
                    AppLog.i("StremioSubtitleAssist: delay gesture ok (" + cx + "," + cy + ") " + delayBefore + " -> " + delayAfter);
                    return true;
                }
            }

            // 3. Fallback: focus inner '-' / '+' node + DPAD_CENTER (triggers Compose onKeyEvent Lhb0;).
            boolean focused = target.performAction(AccessibilityNodeInfo.ACTION_FOCUS);
            if (focused) {
                sleepQuiet(80L);
                if (sendAdbKey(app, KeyEvent.KEYCODE_DPAD_CENTER)) {
                    sleepQuiet(180L);
                    String delayAfter = readVisibleDelayReadout(service);
                    AppLog.i("StremioSubtitleAssist: delay focus+center " + delayBefore + " -> " + delayAfter);
                    if (!delayAfter.isEmpty() && !delayAfter.equals(delayBefore)) {
                        return true;
                    }
                }
            }
            return sent;
        } finally {
            for (AccessibilityNodeInfo ch : children) safeRecycle(ch);
            safeRecycle(bar);
        }
    }

    private boolean clickDelayRowInSubtitleModal(AccessibilityService service) {
        AccessibilityNodeInfo node = findMatchingNode(service, (n, ctx) ->
                n.isVisibleToUser() && "delay".equals(normalize(str(n.getText()))));
        if (node == null) return false;
        try {
            return performClickOrParentClick(node);
        } finally {
            safeRecycle(node);
        }
    }

    private boolean hasDelayButtonsVisible(AccessibilityService service) {
        AccessibilityNodeInfo node = findMatchingNode(service, (n, ctx) ->
                isDelayDecreaseCandidate(str(n.getText()), str(n.getContentDescription()), n.getViewIdResourceName(), ctx)
                        || isDelayIncreaseCandidate(str(n.getText()), str(n.getContentDescription()), n.getViewIdResourceName(), ctx));
        if (node != null) {
            safeRecycle(node);
            return true;
        }
        return false;
    }

    private boolean clickSubtitleTrigger(AccessibilityService service) {
        // Hard guard: never click any trigger while Stremio's Subtitles modal is already open!
        if (isSubtitlesModalOpen(service)) {
            return true;
        }
        // 1. Stremio Jetpack Compose unlabeled bottom control bar geometry match (preferred for Stremio).
        if (clickStremioComposeSubtitleButton(service)) {
            return true;
        }
        // 2. Standard text / contentDescription / viewId match for generic players.
        AccessibilityNodeInfo labeledBtn = findMatchingNode(service, (n, ctx) ->
                (n.isClickable() || n.isFocusable()) && n.isVisibleToUser()
                        && isSubtitleButtonCandidate(str(n.getText()), str(n.getContentDescription()), n.getViewIdResourceName()));
        if (labeledBtn != null) {
            try {
                if (performClickOrParentClick(labeledBtn)) return true;
            } finally {
                safeRecycle(labeledBtn);
            }
        }
        return false;
    }

    private boolean clickStremioComposeSubtitleButton(AccessibilityService service) {
        List<AccessibilityNodeInfo> roots = collectStremioRoots(service);
        List<AccessibilityNodeInfo> candidates = new ArrayList<>();
        int screenH = 1080;
        try {
            for (AccessibilityNodeInfo root : roots) {
                if (isSubtitlesModalInTree(root)) {
                    // Modal is already open in this window — abort immediately without clicking anything!
                    return true;
                }
                Rect rootRect = new Rect();
                root.getBoundsInScreen(rootRect);
                if (rootRect.height() > 0) screenH = rootRect.height();
                int minTop = (int) (screenH * 0.76f);

                ArrayDeque<AccessibilityNodeInfo> q = new ArrayDeque<>();
                q.add(AccessibilityNodeInfo.obtain(root));
                int visited = 0;
                while (!q.isEmpty() && visited < MAX_TRAVERSE_NODES) {
                    AccessibilityNodeInfo cur = q.poll();
                    if (cur == null) continue;
                    visited++;
                    if (cur.isClickable() && cur.isVisibleToUser() && cur.isEnabled()) {
                        Rect r = new Rect();
                        cur.getBoundsInScreen(r);
                        int w = r.width();
                        int h = r.height();
                        // Square icon button in the bottom player control bar (e.g. 96x96 at y=[940..1036] on 1080p)
                        if (r.top >= minTop && w >= 48 && w <= 220 && h >= 48 && h <= 220
                                && Math.abs(w - h) <= Math.max(24, w / 3)) {
                            candidates.add(AccessibilityNodeInfo.obtain(cur));
                        }
                    }
                    for (int i = 0; i < cur.getChildCount() && visited + q.size() < MAX_TRAVERSE_NODES; i++) {
                        AccessibilityNodeInfo ch = cur.getChild(i);
                        if (ch != null) q.add(ch);
                    }
                    safeRecycle(cur);
                }
                while (!q.isEmpty()) safeRecycle(q.poll());
                if (candidates.size() >= 5) break;
                for (AccessibilityNodeInfo c : candidates) safeRecycle(c);
                candidates.clear();
            }
        } finally {
            for (AccessibilityNodeInfo r : roots) safeRecycle(r);
        }

        if (candidates.size() < 5) {
            for (AccessibilityNodeInfo b : candidates) safeRecycle(b);
            return false;
        }
        // Keep only buttons aligned on the bottom-most horizontal control row (within +-36px of max centerY).
        int bottomRowCy = 0;
        for (AccessibilityNodeInfo b : candidates) {
            Rect r = new Rect();
            b.getBoundsInScreen(r);
            int cy = (r.top + r.bottom) / 2;
            if (cy > bottomRowCy) bottomRowCy = cy;
        }
        List<AccessibilityNodeInfo> rowButtons = new ArrayList<>();
        for (AccessibilityNodeInfo b : candidates) {
            Rect r = new Rect();
            b.getBoundsInScreen(r);
            int cy = (r.top + r.bottom) / 2;
            if (Math.abs(cy - bottomRowCy) <= 36) {
                rowButtons.add(b);
            } else {
                safeRecycle(b);
            }
        }
        if (rowButtons.size() < 5) {
            for (AccessibilityNodeInfo b : rowButtons) safeRecycle(b);
            return false;
        }
        rowButtons.sort(Comparator.comparingInt(n -> {
            Rect b = new Rect();
            n.getBoundsInScreen(b);
            return b.left;
        }));
        List<int[]> boundsList = new ArrayList<>(rowButtons.size());
        for (AccessibilityNodeInfo b : rowButtons) {
            Rect r = new Rect();
            b.getBoundsInScreen(r);
            boundsList.add(new int[]{r.left, r.top, r.right, r.bottom});
        }
        int subIdx = findComposeSubtitleButtonIndex(boundsList);
        boolean clicked = false;
        if (subIdx >= 0 && subIdx < rowButtons.size()) {
            int[] sb = boundsList.get(subIdx);
            int cx = (sb[0] + sb[2]) / 2;
            int cy = (sb[1] + sb[3]) / 2;
            // Tap via loopback ADB first so Stremio opens the Subtitles modal cleanly in touch mode
            // without leaving stray D-pad focus/confirm state on Column 1 Row 0 ("Disabled"), falling
            // back to Accessibility ACTION_CLICK when ADB is unavailable.
            clicked = sendAdbTap(service.getApplicationContext(), cx, cy);
            if (!clicked) {
                clicked = performClickOrParentClick(rowButtons.get(subIdx));
            }
            AppLog.i("StremioSubtitleAssist: clicked HUD subtitles btn idx=" + subIdx
                    + "/" + rowButtons.size() + " at (" + cx + "," + cy + ") ok=" + clicked);
        }
        for (AccessibilityNodeInfo b : rowButtons) safeRecycle(b);
        return clicked;
    }

    /**
     * Scrapes Stremio's 3-column Subtitles modal into {@code outLanguages} (Column 1) and
     * {@code outTracks} (Column 2) based on horizontal column x-bounds.
     */
    private void scrapeThreeColumnSubtitleModal(
            AccessibilityService service,
            List<TrackOption> outLanguages,
            List<TrackOption> outTracks) {
        List<AccessibilityNodeInfo> roots = collectStremioRoots(service);
        try {
            for (AccessibilityNodeInfo root : roots) {
                if (!isSubtitlesModalInTree(root)) continue;
                Rect rootRect = new Rect();
                root.getBoundsInScreen(rootRect);
                int rootLeft = Math.max(0, rootRect.left);
                int rootW = rootRect.width() > 0 ? rootRect.width() : 1920;
                // Stremio's 3-column modal splits roughly into [0..37%] Languages | [37%..63.5%] Tracks | [63.5%..100%] Settings
                int col1MaxRight = rootLeft + (int) (rootW * 0.37f);
                int col2MaxRight = rootLeft + (int) (rootW * 0.635f);

                Set<String> seenLang = new LinkedHashSet<>();
                Set<String> seenTrackBounds = new LinkedHashSet<>();
                List<Object[]> rawLangRows = new ArrayList<>();
                List<Object[]> rawTrackRows = new ArrayList<>();
                ArrayDeque<AccessibilityNodeInfo> q = new ArrayDeque<>();
                q.add(AccessibilityNodeInfo.obtain(root));
                int visited = 0;
                while (!q.isEmpty() && visited < MAX_TRAVERSE_NODES) {
                    AccessibilityNodeInfo cur = q.poll();
                    if (cur == null) continue;
                    visited++;
                    if (cur.isClickable() && cur.isEnabled()) {
                        Rect b = new Rect();
                        cur.getBoundsInScreen(b);
                        // Descend into full-modal scrims/containers; only treat leaf-sized rows as items.
                        if (isModalItemBounds(b.left, b.top, b.right, b.bottom, rootW)) {
                            String label = collectCombinedSubtreeText(cur);
                            if (!label.isEmpty()) {
                                int centerX = (b.left + b.right) / 2;
                                boolean sel = cur.isSelected() || cur.isChecked() || cur.isFocused();
                                if (centerX < col1MaxRight) {
                                    if (seenLang.add(label.toLowerCase(Locale.ROOT))) {
                                        rawLangRows.add(new Object[]{b.top, label, sel});
                                    }
                                } else if (centerX < col2MaxRight) {
                                    // Deduplicate Column 2 tracks strictly by bounds (NOT text) so multiple tracks
                                    // of the same language sharing e.g. "AIOStreams · VTT" are ALL preserved!
                                    String boundsKey = b.left + "," + b.top + "," + b.right + "," + b.bottom;
                                    if (seenTrackBounds.add(boundsKey)) {
                                        rawTrackRows.add(new Object[]{b.top, label, sel});
                                    }
                                }
                            }
                            safeRecycle(cur);
                            continue;
                        }
                    }
                    for (int i = 0; i < cur.getChildCount() && visited + q.size() < MAX_TRAVERSE_NODES; i++) {
                        AccessibilityNodeInfo ch = cur.getChild(i);
                        if (ch != null) q.add(ch);
                    }
                    safeRecycle(cur);
                }
                while (!q.isEmpty()) safeRecycle(q.poll());
                rawLangRows.sort(Comparator.comparingInt(row -> (Integer) row[0]));
                rawTrackRows.sort(Comparator.comparingInt(row -> (Integer) row[0]));
                for (int i = 0; i < rawLangRows.size(); i++) {
                    Object[] row = rawLangRows.get(i);
                    outLanguages.add(new TrackOption(i, (String) row[1], (Boolean) row[2]));
                }
                List<TrackOption> rawTracks = new ArrayList<>(rawTrackRows.size());
                for (int i = 0; i < rawTrackRows.size(); i++) {
                    Object[] row = rawTrackRows.get(i);
                    rawTracks.add(new TrackOption(i, (String) row[1], (Boolean) row[2]));
                }
                outTracks.addAll(disambiguateDuplicateTrackLabels(rawTracks));
                if (!outLanguages.isEmpty() || !outTracks.isEmpty()) {
                    // Stremio's Compose checkmark icon is drawn without Accessibility isSelected;
                    // annotate selected language from known state or Disabled when Column 2 is empty.
                    boolean anyLangSelected = false;
                    for (TrackOption lg : outLanguages) {
                        if (lg.selected) {
                            anyLangSelected = true;
                            break;
                        }
                    }
                    if (!anyLangSelected && !outLanguages.isEmpty()) {
                        String preferredSel = outTracks.isEmpty() ? "" : normalize(lastSelectedLanguageLabel);
                        for (int i = 0; i < outLanguages.size(); i++) {
                            TrackOption lg = outLanguages.get(i);
                            boolean markSel = outTracks.isEmpty()
                                    ? isDisableLabel(lg.label)
                                    : (!preferredSel.isEmpty() && normalize(lg.label).equals(preferredSel));
                            if (markSel) {
                                outLanguages.set(i, new TrackOption(lg.index, lg.label, true));
                                break;
                            }
                        }
                    }
                    return;
                }
            }
        } finally {
            for (AccessibilityNodeInfo r : roots) safeRecycle(r);
        }
    }

    /** Clicks an item in Column 1 (Languages) or Column 2 (Tracks) of Stremio's 3-column Subtitles modal. */
    private boolean clickModalColumnItem(AccessibilityService service, int column, String wantedLabel, int wantedIndex) {
        List<AccessibilityNodeInfo> roots = collectStremioRoots(service);
        List<AccessibilityNodeInfo> colItems = new ArrayList<>();
        List<String> colLabels = new ArrayList<>();
        try {
            for (AccessibilityNodeInfo root : roots) {
                if (!isSubtitlesModalInTree(root)) continue;
                Rect rootRect = new Rect();
                root.getBoundsInScreen(rootRect);
                int rootLeft = Math.max(0, rootRect.left);
                int rootW = rootRect.width() > 0 ? rootRect.width() : 1920;
                int col1MaxRight = rootLeft + (int) (rootW * 0.37f);
                int col2MaxRight = rootLeft + (int) (rootW * 0.635f);

                Set<String> seenBounds = new LinkedHashSet<>();
                List<Object[]> rawColRows = new ArrayList<>();
                ArrayDeque<AccessibilityNodeInfo> q = new ArrayDeque<>();
                q.add(AccessibilityNodeInfo.obtain(root));
                int visited = 0;
                while (!q.isEmpty() && visited < MAX_TRAVERSE_NODES) {
                    AccessibilityNodeInfo cur = q.poll();
                    if (cur == null) continue;
                    visited++;
                    if (cur.isClickable() && cur.isEnabled()) {
                        Rect b = new Rect();
                        cur.getBoundsInScreen(b);
                        if (isModalItemBounds(b.left, b.top, b.right, b.bottom, rootW)) {
                            String label = collectCombinedSubtreeText(cur);
                            if (!label.isEmpty()) {
                                int centerX = (b.left + b.right) / 2;
                                boolean inCol = (column == 1 && centerX < col1MaxRight)
                                        || (column == 2 && centerX >= col1MaxRight && centerX < col2MaxRight);
                                if (inCol) {
                                    String bKey = b.left + "," + b.top + "," + b.right + "," + b.bottom;
                                    if (seenBounds.add(bKey)) {
                                        rawColRows.add(new Object[]{b.top, AccessibilityNodeInfo.obtain(cur), label});
                                    }
                                }
                            }
                            safeRecycle(cur);
                            continue;
                        }
                    }
                    for (int i = 0; i < cur.getChildCount() && visited + q.size() < MAX_TRAVERSE_NODES; i++) {
                        AccessibilityNodeInfo ch = cur.getChild(i);
                        if (ch != null) q.add(ch);
                    }
                    safeRecycle(cur);
                }
                while (!q.isEmpty()) safeRecycle(q.poll());
                rawColRows.sort(Comparator.comparingInt(row -> (Integer) row[0]));
                for (Object[] row : rawColRows) {
                    colItems.add((AccessibilityNodeInfo) row[1]);
                    colLabels.add((String) row[2]);
                }
                if (!colItems.isEmpty()) break;
            }
        } finally {
            for (AccessibilityNodeInfo r : roots) safeRecycle(r);
        }

        boolean clicked = false;
        try {
            int chosenIdx = selectModalColumnTargetIndex(colLabels, wantedLabel, wantedIndex);
            if (chosenIdx >= 0 && chosenIdx < colItems.size()) {
                AccessibilityNodeInfo chosen = colItems.get(chosenIdx);
                Rect r = new Rect();
                chosen.getBoundsInScreen(r);
                int cx = (r.left + r.right) / 2;
                int cy = (r.top + r.bottom) / 2;
                clicked = sendAdbTap(service.getApplicationContext(), cx, cy);
                if (!clicked) {
                    clicked = dispatchTapGesture(service, cx, cy);
                }
                if (!clicked) {
                    clicked = performClickOrParentClick(chosen);
                }
                AppLog.i("StremioSubtitleAssist: clicked col=" + column + " idx=" + chosenIdx
                        + " label='" + colLabels.get(chosenIdx) + "' at (" + cx + "," + cy + ") ok=" + clicked);
            }
        } finally {
            for (AccessibilityNodeInfo n : colItems) safeRecycle(n);
        }
        return clicked;
    }

    private static String collectCombinedSubtreeText(AccessibilityNodeInfo node) {
        if (node == null) return "";
        String direct = resolveNodeLabel(node);
        if (!direct.isEmpty()) return direct;
        StringBuilder sb = new StringBuilder();
        ArrayDeque<AccessibilityNodeInfo> q = new ArrayDeque<>();
        q.add(AccessibilityNodeInfo.obtain(node));
        int visited = 0;
        while (!q.isEmpty() && visited < 24) {
            AccessibilityNodeInfo cur = q.poll();
            if (cur == null) continue;
            visited++;
            String t = resolveNodeLabel(cur);
            if (!t.isEmpty()) {
                if (sb.length() > 0) sb.append(" · ");
                sb.append(t);
            }
            for (int i = 0; i < cur.getChildCount(); i++) {
                AccessibilityNodeInfo ch = cur.getChild(i);
                if (ch != null) q.add(ch);
            }
            safeRecycle(cur);
        }
        while (!q.isEmpty()) safeRecycle(q.poll());
        return sb.toString().trim();
    }

    private boolean clickDelayButton(AccessibilityService service, boolean increase) {
        AccessibilityNodeInfo btn = findMatchingNode(service, (n, ctx) -> {
            if (!n.isVisibleToUser() || !n.isEnabled()) return false;
            String t = str(n.getText());
            String d = str(n.getContentDescription());
            String id = n.getViewIdResourceName();
            return increase
                    ? isDelayIncreaseCandidate(t, d, id, ctx)
                    : isDelayDecreaseCandidate(t, d, id, ctx);
        });
        if (btn == null) return false;
        try {
            return performClickOrParentClick(btn);
        } finally {
            safeRecycle(btn);
        }
    }

    private String readVisibleDelayReadout(AccessibilityService service) {
        List<AccessibilityNodeInfo> roots = collectStremioRoots(service);
        try {
            for (AccessibilityNodeInfo root : roots) {
                ArrayDeque<AccessibilityNodeInfo> q = new ArrayDeque<>();
                q.add(AccessibilityNodeInfo.obtain(root));
                int visited = 0;
                while (!q.isEmpty() && visited < MAX_TRAVERSE_NODES) {
                    AccessibilityNodeInfo cur = q.poll();
                    if (cur == null) continue;
                    visited++;
                    if (cur.isVisibleToUser()) {
                        String val = extractDelayReadout(str(cur.getText()));
                        if (!val.isEmpty()) {
                            safeRecycle(cur);
                            while (!q.isEmpty()) safeRecycle(q.poll());
                            return val;
                        }
                    }
                    int cc = cur.getChildCount();
                    for (int i = 0; i < cc && visited + q.size() < MAX_TRAVERSE_NODES; i++) {
                        AccessibilityNodeInfo ch = cur.getChild(i);
                        if (ch != null) q.add(ch);
                    }
                    safeRecycle(cur);
                }
                while (!q.isEmpty()) safeRecycle(q.poll());
            }
            return "";
        } finally {
            for (AccessibilityNodeInfo r : roots) safeRecycle(r);
        }
    }

    private interface NodeMatcher {
        boolean matches(AccessibilityNodeInfo node, String parentContext);
    }

    private static AccessibilityNodeInfo findMatchingNode(AccessibilityService service, NodeMatcher matcher) {
        List<AccessibilityNodeInfo> roots = collectStremioRoots(service);
        try {
            for (AccessibilityNodeInfo root : roots) {
                ArrayDeque<AccessibilityNodeInfo> q = new ArrayDeque<>();
                ArrayDeque<String> ctxQ = new ArrayDeque<>();
                q.add(AccessibilityNodeInfo.obtain(root));
                ctxQ.add("");
                int visited = 0;
                while (!q.isEmpty() && visited < MAX_TRAVERSE_NODES) {
                    AccessibilityNodeInfo cur = q.poll();
                    String pCtx = ctxQ.poll();
                    if (cur == null) continue;
                    visited++;
                    if (matcher.matches(cur, pCtx)) {
                        while (!q.isEmpty()) safeRecycle(q.poll());
                        return cur;
                    }
                    String nextCtx = (pCtx == null ? "" : pCtx) + " " + str(cur.getText()) + " "
                            + str(cur.getContentDescription()) + " " + str(cur.getViewIdResourceName());
                    if (nextCtx.length() > 160) {
                        nextCtx = nextCtx.substring(nextCtx.length() - 160);
                    }
                    int cc = cur.getChildCount();
                    for (int i = 0; i < cc && visited + q.size() < MAX_TRAVERSE_NODES; i++) {
                        AccessibilityNodeInfo ch = cur.getChild(i);
                        if (ch != null) {
                            q.add(ch);
                            ctxQ.add(nextCtx);
                        }
                    }
                    safeRecycle(cur);
                }
                while (!q.isEmpty()) safeRecycle(q.poll());
            }
            return null;
        } finally {
            for (AccessibilityNodeInfo r : roots) safeRecycle(r);
        }
    }

    private static boolean performClickOrParentClick(AccessibilityNodeInfo node) {
        if (node == null) return false;
        if (node.isClickable() && node.performAction(AccessibilityNodeInfo.ACTION_CLICK)) {
            return true;
        }
        AccessibilityNodeInfo p = node.getParent();
        int hops = 0;
        while (p != null && hops < 3) {
            hops++;
            boolean ok = p.isClickable() && p.performAction(AccessibilityNodeInfo.ACTION_CLICK);
            AccessibilityNodeInfo next = ok ? null : p.getParent();
            safeRecycle(p);
            if (ok) return true;
            p = next;
        }
        safeRecycle(p);
        return node.performAction(AccessibilityNodeInfo.ACTION_CLICK);
    }

    private void scheduleAutoDismiss(AccessibilityService service) {
        cancelAutoDismiss();
        try {
            autoDismissTask = worker.schedule(() -> dismissPanelIfOpened(service),
                    AUTO_DISMISS_DELAY_MS, TimeUnit.MILLISECONDS);
        } catch (Throwable ignored) {
        }
    }

    private void cancelAutoDismiss() {
        ScheduledFuture<?> task = autoDismissTask;
        if (task != null) {
            task.cancel(false);
            autoDismissTask = null;
        }
    }

    private void dismissPanelIfOpened(AccessibilityService service) {
        if (!openedPanelByMacro || service == null) return;
        openedPanelByMacro = false;
        dismissOpenSubtitleOverlays(service);
    }

    /** Safely dismisses ONLY open subtitle overlays (Delay bar / Subtitles modal), never exiting the player itself. */
    private void dismissOpenSubtitleOverlays(AccessibilityService service) {
        if (service == null) return;
        if (isFloatingDelayBarOpen(service)) {
            try {
                service.performGlobalAction(AccessibilityService.GLOBAL_ACTION_BACK);
                sleepQuiet(220L);
            } catch (Throwable ignored) {
            }
        }
        if (isSubtitlesModalOpen(service)) {
            try {
                service.performGlobalAction(AccessibilityService.GLOBAL_ACTION_BACK);
            } catch (Throwable ignored) {
            }
        }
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

    private static boolean sendAdbTap(Context app, int x, int y) {
        if (x < 0 || y < 0) return false;
        try (Adb adb = Adb.connectSignedOnly(app)) {
            if (adb != null) {
                adb.shell("input tap " + x + " " + y);
                return true;
            }
        } catch (Throwable ignored) {
        }
        return false;
    }

    /** Zero-ADB native Android Accessibility tap gesture fallback for Compose pointerInput buttons. */
    private static boolean dispatchTapGesture(AccessibilityService service, int x, int y) {
        if (service == null || Build.VERSION.SDK_INT < 24 || x < 0 || y < 0) return false;
        try {
            Path path = new Path();
            path.moveTo(x, y);
            GestureDescription.StrokeDescription stroke =
                    new GestureDescription.StrokeDescription(path, 0L, 60L);
            GestureDescription gesture = new GestureDescription.Builder().addStroke(stroke).build();
            CountDownLatch latch = new CountDownLatch(1);
            AtomicBoolean completed = new AtomicBoolean(false);
            boolean accepted = service.dispatchGesture(gesture, new AccessibilityService.GestureResultCallback() {
                @Override public void onCompleted(GestureDescription gestureDescription) {
                    completed.set(true);
                    latch.countDown();
                }
                @Override public void onCancelled(GestureDescription gestureDescription) {
                    latch.countDown();
                }
            }, null);
            if (!accepted) return false;
            latch.await(450L, TimeUnit.MILLISECONDS);
            return completed.get();
        } catch (Throwable ignored) {
            return false;
        }
    }

    public static void writeSnapshot(File filesDir, SubtitleSnapshot snapshot) {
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
            AppLog.w("StremioSubtitleAssist: writeSnapshot failed", t);
        }
    }

    private static String resolveNodeLabel(AccessibilityNodeInfo node) {
        if (node == null) return "";
        String t = str(node.getText());
        if (!t.isEmpty()) return t;
        return str(node.getContentDescription());
    }

    private static String str(CharSequence cs) {
        return cs != null ? cs.toString().trim() : "";
    }

    private static String normalize(String s) {
        return s == null ? "" : s.trim().toLowerCase(Locale.ROOT);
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
