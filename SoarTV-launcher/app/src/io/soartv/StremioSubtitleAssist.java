package io.soartv;

import android.accessibilityservice.AccessibilityService;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.os.Build;
import android.view.KeyEvent;
import android.view.accessibility.AccessibilityNodeInfo;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Two-tier Stremio Android TV subtitle selector &amp; single-tap delay ({@code +/-}) controller inside
 * {@link RemoteKeyService} ({@code :keys}).
 *
 * <p><b>Why:</b> Android's {@code MediaSession} API does not expose subtitle tracks or timing offsets. Users want a
 * single tap on their phone to nudge Stremio subtitle delay ({@code -0.25s} / {@code +0.25s}) or pick a subtitle track.
 *
 * <p><b>What:</b>
 * <ol>
 *   <li><b>Tier 1 (Silent Hotkey Mode):</b> When Stremio hotkey support is verified/enabled, dispatches
 *       {@code KEYCODE_G} / {@code KEYCODE_H} via Zero-PC loopback ADB without popping up any TV overlay.</li>
 *   <li><b>Tier 2 (Accessibility Macro Fallback):</b> Automatically opens Stremio's player subtitle overlay via
 *       {@link AccessibilityService}, clicks Stremio's delay {@code -}/{@code +} buttons or scrapes visible subtitle
 *       tracks into {@code filesDir/tv_subtitles.json}, keeps the panel open during rapid repeat taps, and
 *       auto-dismisses via {@code GLOBAL_ACTION_BACK} after {@value #AUTO_DISMISS_DELAY_MS}ms of inactivity.</li>
 * </ol>
 */
public final class StremioSubtitleAssist {

    public static final String ACTION_SUBTITLE_CMD = "io.soartv.ACTION_SUBTITLE_CMD";
    public static final String EXTRA_CMD = "cmd";
    public static final String EXTRA_TRACK_LABEL = "trackLabel";
    public static final String EXTRA_TRACK_INDEX = "trackIndex";
    public static final String EXTRA_TRY_HOTKEY = "tryHotkey";
    public static final String SNAPSHOT_FILENAME = "tv_subtitles.json";

    public static final long AUTO_DISMISS_DELAY_MS = 2_200L;
    private static final int MAX_TRAVERSE_NODES = 220;
    private static final int MAX_SNAPSHOT_BYTES = 16384;

    private static final Pattern DELAY_VALUE_PATTERN = Pattern.compile(
            "([+\\-\\u2212]?\\s*\\d+(?:\\.\\d+)?\\s*(?:ms|s|sec|seconds?))",
            Pattern.CASE_INSENSITIVE
    );

    /** Immutable scraped subtitle track option exposed to the Companion Remote. */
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
                false, "", "idle", "", Collections.emptyList(), 0L);

        public final boolean panelOpen;
        public final String delayLabel;
        public final String lastMethod; // "idle", "hotkey", "accessibility", "unavailable"
        public final String message;
        public final List<TrackOption> tracks;
        public final long updatedAtMs;

        public SubtitleSnapshot(
                boolean panelOpen,
                String delayLabel,
                String lastMethod,
                String message,
                List<TrackOption> tracks,
                long updatedAtMs) {
            this.panelOpen = panelOpen;
            this.delayLabel = delayLabel != null ? delayLabel.trim() : "";
            this.lastMethod = lastMethod != null ? lastMethod.trim() : "idle";
            this.message = message != null ? message.trim() : "";
            this.tracks = tracks != null
                    ? Collections.unmodifiableList(new ArrayList<>(tracks))
                    : Collections.emptyList();
            this.updatedAtMs = updatedAtMs;
        }

        public String toJsonString() {
            StringBuilder sb = new StringBuilder(320);
            sb.append('{');
            sb.append("\"panelOpen\":").append(panelOpen).append(',');
            sb.append("\"delayLabel\":\"").append(escapeJson(delayLabel)).append("\",");
            sb.append("\"lastMethod\":\"").append(escapeJson(lastMethod)).append("\",");
            sb.append("\"message\":\"").append(escapeJson(message)).append("\",");
            sb.append("\"updatedAtMs\":").append(updatedAtMs).append(',');
            sb.append("\"tracks\":[");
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

    public StremioSubtitleAssist() {}

    /** Pure helper: returns {@code true} if a node's text/description/id represents a Subtitles trigger button. */
    public static boolean isSubtitleButtonCandidate(String text, String contentDesc, String viewId) {
        String combined = normalize(text) + " " + normalize(contentDesc) + " " + normalize(viewId);
        if (combined.trim().isEmpty()) return false;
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

    /** Pure helper: extracts a human-readable delay readout like {@code "+0.25s"} or {@code "-250ms"} from UI text. */
    public static String extractDelayReadout(String rawText) {
        if (rawText == null || rawText.trim().isEmpty()) return "";
        String clean = rawText.trim();
        Matcher m = DELAY_VALUE_PATTERN.matcher(clean);
        if (m.find()) {
            return m.group(1).replace('\u2212', '-').replaceAll("\\s+", "");
        }
        return "";
    }

    /** Pure helper: filters UI labels to identify selectable subtitle track items (excluding player buttons/headers). */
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
        return lower.equals("off") || lower.equals("none")
                || lower.contains("english") || lower.contains("hebrew") || lower.contains("עברית")
                || lower.contains("spanish") || lower.contains("french") || lower.contains("german")
                || lower.contains("arabic") || lower.contains("russian") || lower.contains("portuguese")
                || lower.contains("italian") || lower.contains("japanese") || lower.contains("korean")
                || lower.contains("embedded") || lower.contains("opensubtitles") || lower.contains("addon")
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

        boolean isMinus = "sub_delay_minus".equals(cmd);
        boolean isPlus = "sub_delay_plus".equals(cmd);
        if (isMinus || isPlus) {
            // Tier 1: Optional silent hotkey path (G = -250ms, H = +250ms) when requested/verified
            if (tryHotkey && !openedPanelByMacro) {
                int kc = isMinus ? KeyEvent.KEYCODE_G : KeyEvent.KEYCODE_H;
                if (sendAdbKey(app, kc)) {
                    writeSnapshot(app.getFilesDir(), new SubtitleSnapshot(
                            false,
                            isMinus ? "-0.25s" : "+0.25s",
                            "hotkey",
                            "Sent Stremio subtitle delay shortcut",
                            Collections.emptyList(),
                            System.currentTimeMillis()
                    ));
                    return;
                }
            }

            // Tier 2: Accessibility macro — ensure Stremio subtitle panel is open, click - or +
            boolean clicked = clickDelayButton(service, isPlus);
            if (!clicked) {
                if (ensureSubtitlePanelOpen(service)) {
                    sleepQuiet(260L);
                    clicked = clickDelayButton(service, isPlus);
                }
            }
            String delayReadout = readVisibleDelayReadout(service);
            List<TrackOption> tracks = scrapeVisibleTracks(service);
            if (clicked) {
                scheduleAutoDismiss(service);
                writeSnapshot(app.getFilesDir(), new SubtitleSnapshot(
                        true,
                        delayReadout,
                        "accessibility",
                        delayReadout.isEmpty()
                                ? (isPlus ? "Subtitle delay +0.25s" : "Subtitle delay -0.25s")
                                : ("Delay: " + delayReadout),
                        tracks,
                        System.currentTimeMillis()
                ));
            } else {
                writeSnapshot(app.getFilesDir(), new SubtitleSnapshot(
                        false,
                        delayReadout,
                        "unavailable",
                        "Open Stremio player controls if subtitle delay button was not visible",
                        tracks,
                        System.currentTimeMillis()
                ));
            }
            return;
        }

        if ("sub_open_menu".equals(cmd) || "sub_list_tracks".equals(cmd)) {
            cancelAutoDismiss();
            ensureSubtitlePanelOpen(service);
            sleepQuiet(280L);
            String delayReadout = readVisibleDelayReadout(service);
            List<TrackOption> tracks = scrapeVisibleTracks(service);
            writeSnapshot(app.getFilesDir(), new SubtitleSnapshot(
                    true,
                    delayReadout,
                    tracks.isEmpty() ? "unavailable" : "accessibility",
                    tracks.isEmpty() ? "Opened Stremio subtitles panel on TV" : (tracks.size() + " subtitle tracks"),
                    tracks,
                    System.currentTimeMillis()
            ));
            return;
        }

        if ("sub_select_track".equals(cmd)) {
            cancelAutoDismiss();
            boolean selected = clickTrackNode(service, trackLabel, trackIndex);
            if (selected) {
                sleepQuiet(220L);
                dismissPanelIfOpened(service);
            }
            List<TrackOption> tracks = scrapeVisibleTracks(service);
            writeSnapshot(app.getFilesDir(), new SubtitleSnapshot(
                    !selected,
                    readVisibleDelayReadout(service),
                    selected ? "accessibility" : "unavailable",
                    selected ? ("Selected subtitle: " + (trackLabel != null ? trackLabel : "track")) : "Track not found on screen",
                    tracks,
                    System.currentTimeMillis()
            ));
        }
    }

    private boolean ensureSubtitlePanelOpen(AccessibilityService service) {
        if (hasDelayButtonsVisible(service)) {
            return true;
        }
        if (clickSubtitleTrigger(service)) {
            openedPanelByMacro = true;
            return true;
        }
        // Wake hidden player HUD with DPAD_UP or DPAD_CENTER, then search again
        sendAdbKey(service.getApplicationContext(), KeyEvent.KEYCODE_DPAD_UP);
        sleepQuiet(260L);
        if (hasDelayButtonsVisible(service)) {
            return true;
        }
        if (clickSubtitleTrigger(service)) {
            openedPanelByMacro = true;
            return true;
        }
        return false;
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
        AccessibilityNodeInfo btn = findMatchingNode(service, (n, ctx) ->
                (n.isClickable() || n.isFocusable()) && n.isVisibleToUser()
                        && isSubtitleButtonCandidate(str(n.getText()), str(n.getContentDescription()), n.getViewIdResourceName()));
        if (btn == null) return false;
        try {
            return performClickOrParentClick(btn);
        } finally {
            safeRecycle(btn);
        }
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

    private boolean clickTrackNode(AccessibilityService service, String wantedLabel, int wantedIndex) {
        final String targetNorm = normalize(wantedLabel);
        List<AccessibilityNodeInfo> matches = collectTrackNodes(service);
        boolean clicked = false;
        try {
            for (int i = 0; i < matches.size(); i++) {
                AccessibilityNodeInfo node = matches.get(i);
                String lbl = normalize(resolveNodeLabel(node));
                if ((!targetNorm.isEmpty() && lbl.equals(targetNorm))
                        || (wantedIndex >= 0 && i == wantedIndex)) {
                    clicked = performClickOrParentClick(node);
                    break;
                }
            }
        } finally {
            for (AccessibilityNodeInfo n : matches) safeRecycle(n);
        }
        return clicked;
    }

    private List<TrackOption> scrapeVisibleTracks(AccessibilityService service) {
        List<AccessibilityNodeInfo> nodes = collectTrackNodes(service);
        List<TrackOption> out = new ArrayList<>();
        Set<String> seen = new LinkedHashSet<>();
        try {
            for (AccessibilityNodeInfo n : nodes) {
                String lbl = resolveNodeLabel(n);
                if (lbl.isEmpty() || !seen.add(lbl.toLowerCase(Locale.ROOT))) continue;
                boolean selected = n.isSelected() || n.isChecked();
                out.add(new TrackOption(out.size(), lbl, selected));
            }
        } finally {
            for (AccessibilityNodeInfo n : nodes) safeRecycle(n);
        }
        return out;
    }

    private List<AccessibilityNodeInfo> collectTrackNodes(AccessibilityService service) {
        List<AccessibilityNodeInfo> result = new ArrayList<>();
        AccessibilityNodeInfo root = service.getRootInActiveWindow();
        if (root == null) return result;
        ArrayDeque<AccessibilityNodeInfo> q = new ArrayDeque<>();
        q.add(AccessibilityNodeInfo.obtain(root));
        safeRecycle(root);
        int visited = 0;
        while (!q.isEmpty() && visited < MAX_TRAVERSE_NODES) {
            AccessibilityNodeInfo cur = q.poll();
            if (cur == null) continue;
            visited++;
            if (cur.isVisibleToUser() && cur.isEnabled()) {
                String lbl = resolveNodeLabel(cur);
                if (isTrackItemCandidate(lbl, cur.getViewIdResourceName())) {
                    result.add(AccessibilityNodeInfo.obtain(cur));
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
        return result;
    }

    private String readVisibleDelayReadout(AccessibilityService service) {
        AccessibilityNodeInfo root = service.getRootInActiveWindow();
        if (root == null) return "";
        ArrayDeque<AccessibilityNodeInfo> q = new ArrayDeque<>();
        q.add(AccessibilityNodeInfo.obtain(root));
        safeRecycle(root);
        int visited = 0;
        String found = "";
        while (!q.isEmpty() && visited < MAX_TRAVERSE_NODES) {
            AccessibilityNodeInfo cur = q.poll();
            if (cur == null) continue;
            visited++;
            if (cur.isVisibleToUser()) {
                String val = extractDelayReadout(str(cur.getText()));
                if (!val.isEmpty()) {
                    found = val;
                    safeRecycle(cur);
                    break;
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
        return found;
    }

    private interface NodeMatcher {
        boolean matches(AccessibilityNodeInfo node, String parentContext);
    }

    private static AccessibilityNodeInfo findMatchingNode(AccessibilityService service, NodeMatcher matcher) {
        AccessibilityNodeInfo root = service.getRootInActiveWindow();
        if (root == null) return null;
        ArrayDeque<AccessibilityNodeInfo> q = new ArrayDeque<>();
        ArrayDeque<String> ctxQ = new ArrayDeque<>();
        q.add(AccessibilityNodeInfo.obtain(root));
        ctxQ.add("");
        safeRecycle(root);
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
        return null;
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
        try {
            service.performGlobalAction(AccessibilityService.GLOBAL_ACTION_BACK);
        } catch (Throwable ignored) {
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
