package io.soartv;

import android.accessibilityservice.AccessibilityService;
import android.content.Context;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageManager;
import android.os.Build;
import android.view.accessibility.AccessibilityEvent;
import android.view.accessibility.AccessibilityNodeInfo;
import android.view.accessibility.AccessibilityWindowInfo;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Lightweight cross-process foreground TV context tracker running inside {@link RemoteKeyService} ({@code :keys}).
 *
 * <p><b>Why:</b> Enables the Companion Remote's Dynamic tab to know immediately what is on the TV screen even when a
 * third-party app (Stremio, YouTube, Netflix, Spotify, Android TV Settings, etc.) is in front and {@link HomeView}
 * is paused in the background — with zero PC dependency and zero synchronous IPC on the {@code :keys} main looper.
 *
 * <p><b>What:</b> Observes {@code TYPE_WINDOW_STATE_CHANGED}, ignores transient IME/system overlays, classifies the
 * foreground app category ({@code launcher}, {@code video}, {@code music}, {@code settings}, {@code other}) and DRM
 * screenshot boundary, and atomically writes {@code filesDir/tv_context.json} for {@link RemoteControlServer}.
 */
public final class TvContextTracker {

    public static final String SNAPSHOT_FILENAME = "tv_context.json";
    public static final String CATEGORY_LAUNCHER = "launcher";
    public static final String CATEGORY_VIDEO = "video";
    public static final String CATEGORY_MUSIC = "music";
    public static final String CATEGORY_SETTINGS = "settings";
    public static final String CATEGORY_OTHER = "other";

    private static final int MAX_SNAPSHOT_BYTES = 4096;
    private static final long SNAPSHOT_REFRESH_INTERVAL_MS = 2000L;

    private static final Set<String> VIDEO_PACKAGES;
    private static final Set<String> MUSIC_PACKAGES;
    private static final Set<String> DRM_PACKAGES;
    private static final Set<String> IGNORED_OVERLAY_PACKAGES;

    static {
        Set<String> video = new HashSet<>();
        video.add("com.stremio.one");
        video.add("com.stremio.tv");
        video.add("com.netflix.ninja");
        video.add("com.google.android.youtube.tv");
        video.add("com.amazon.firetv.youtube");
        video.add("org.smarttube.stable");
        video.add("com.liskovsoft.smarttubetv");
        video.add("com.liskovsoft.smarttubetv.beta");
        video.add("com.disney.disneyplus");
        video.add("com.amazon.amazonvideo.livingroom");
        video.add("com.amazon.avod");
        video.add("com.apple.atve.androidtv.appletv");
        video.add("com.apple.atve.sony.appletv");
        video.add("com.apple.atve.amazon.appletv");
        video.add("com.wbd.stream");
        video.add("com.hbo.hbonow");
        video.add("com.hulu.livingroomplus");
        video.add("com.hulu.plus");
        video.add("com.plexapp.android");
        video.add("org.xbmc.kodi");
        video.add("org.videolan.vlc");
        video.add("com.twitch.android.app");
        video.add("tv.twitch.android.app");
        video.add("com.crunchyroll.crunchyroid");
        video.add("com.peacocktv.peacockandroid");
        video.add("com.cbs.ott");
        video.add("com.google.android.videos");
        video.add("org.jellyfin.androidtv");
        video.add("tv.emby.embyatv");
        video.add("com.fubo.firetv.screen");
        video.add("com.sling");
        video.add("com.tubitv");
        video.add("tv.pluto.android");
        video.add("com.starz.starzplay.android");
        video.add("com.showtime.standalone");
        video.add("com.dazn");
        video.add("com.rakuten.tv");
        video.add("com.viaplay.android");
        video.add("com.bbc.iplayer");
        video.add("com.mubi");
        video.add("tv.arte.plus7");
        video.add("com.ottplay.ottplay");
        video.add("com.applicaster.il.ch1");
        video.add("com.applicaster.iReshet");
        video.add("com.keshet.mako.VODAndroidTV");
        VIDEO_PACKAGES = Collections.unmodifiableSet(video);

        Set<String> music = new HashSet<>();
        music.add("com.spotify.tv.android");
        music.add("com.google.android.youtube.tvmusic");
        music.add("com.apple.android.music");
        music.add("com.aspiro.tidal");
        music.add("deezer.android.tv");
        music.add("com.amazon.music.tv");
        music.add("tunein.player");
        MUSIC_PACKAGES = Collections.unmodifiableSet(music);

        Set<String> drm = new HashSet<>();
        drm.add("com.netflix.ninja");
        drm.add("com.disney.disneyplus");
        drm.add("com.amazon.amazonvideo.livingroom");
        drm.add("com.amazon.avod");
        drm.add("com.apple.atve.androidtv.appletv");
        drm.add("com.apple.atve.sony.appletv");
        drm.add("com.apple.atve.amazon.appletv");
        drm.add("com.wbd.stream");
        drm.add("com.hbo.hbonow");
        drm.add("com.hulu.livingroomplus");
        drm.add("com.hulu.plus");
        drm.add("com.peacocktv.peacockandroid");
        drm.add("com.cbs.ott");
        DRM_PACKAGES = Collections.unmodifiableSet(drm);

        Set<String> ignored = new HashSet<>();
        ignored.add("android");
        ignored.add("com.android.systemui");
        ignored.add("com.google.android.inputmethod.latin");
        ignored.add("com.google.android.tv.remote.service");
        ignored.add("com.android.inputmethod.latin");
        ignored.add("com.google.android.katniss");
        ignored.add("com.mediatek.tv.agent");
        ignored.add("com.droidlogic");
        ignored.add("com.droidlogic.overlay");
        ignored.add("com.droidlogic.systemui.overlay");
        ignored.add("com.android.mitv.globalkeyoverlay");
        ignored.add("com.mitv.overseaservice");
        ignored.add("com.mitv.toolhouse");
        ignored.add("com.mitv.upgrader");
        ignored.add("com.mitv.setup");
        ignored.add("com.google.android.tvrecommendations");
        ignored.add("com.google.android.backdrop");
        ignored.add("com.google.android.gms");
        ignored.add("com.google.android.gsf");
        IGNORED_OVERLAY_PACKAGES = Collections.unmodifiableSet(ignored);
    }

    /** Immutable snapshot of the TV's currently visible foreground app & activity. */
    public static final class ContextSnapshot {
        public static final ContextSnapshot EMPTY =
                new ContextSnapshot("", "", "", CATEGORY_OTHER, false, false, 0L);

        public final String packageName;
        public final String className;
        public final String appLabel;
        public final String category;
        public final boolean isDrmApp;
        public final boolean isStremio;
        public final long updatedAtMs;

        public ContextSnapshot(
                String packageName,
                String className,
                String appLabel,
                String category,
                boolean isDrmApp,
                boolean isStremio,
                long updatedAtMs) {
            this.packageName = packageName != null ? packageName.trim() : "";
            this.className = className != null ? className.trim() : "";
            this.appLabel = appLabel != null ? appLabel.trim() : "";
            this.category = category != null && !category.trim().isEmpty() ? category.trim() : CATEGORY_OTHER;
            this.isDrmApp = isDrmApp;
            this.isStremio = isStremio;
            this.updatedAtMs = updatedAtMs;
        }

        public boolean sameForeground(ContextSnapshot other) {
            if (other == null) return false;
            return packageName.equals(other.packageName)
                    && className.equals(other.className)
                    && appLabel.equals(other.appLabel)
                    && category.equals(other.category);
        }

        /** Serializes to flat RFC 8259 JSON without relying on stubbed Android {@code org.json}. */
        public String toJsonString() {
            StringBuilder sb = new StringBuilder(224);
            sb.append('{');
            sb.append("\"packageName\":\"").append(escapeJson(packageName)).append("\",");
            sb.append("\"className\":\"").append(escapeJson(className)).append("\",");
            sb.append("\"appLabel\":\"").append(escapeJson(appLabel)).append("\",");
            sb.append("\"category\":\"").append(escapeJson(category)).append("\",");
            sb.append("\"isDrmApp\":").append(isDrmApp).append(',');
            sb.append("\"isStremio\":").append(isStremio).append(',');
            sb.append("\"updatedAtMs\":").append(updatedAtMs);
            sb.append('}');
            return sb.toString();
        }

        /** Parses a JSON snapshot written by {@link #toJsonString()}. */
        public static ContextSnapshot fromJsonString(String json) {
            if (json == null || json.trim().isEmpty()) return EMPTY;
            Map<String, String> fields = parseFlatJsonObject(json);
            if (fields.isEmpty()) return EMPTY;
            String pkg = fields.containsKey("packageName") ? fields.get("packageName") : "";
            String cls = fields.containsKey("className") ? fields.get("className") : "";
            String lbl = fields.containsKey("appLabel") ? fields.get("appLabel") : "";
            String cat = fields.containsKey("category") ? fields.get("category") : classifyAppCategory(pkg);
            boolean drm = "true".equalsIgnoreCase(fields.get("isDrmApp")) || isKnownDrmApp(pkg);
            boolean stremio = "true".equalsIgnoreCase(fields.get("isStremio")) || isStremioPackage(pkg);
            long updated = parseLongSafe(fields.get("updatedAtMs"), 0L);
            return new ContextSnapshot(pkg, cls, lbl, cat, drm, stremio, updated);
        }
    }

    private final ExecutorService worker = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "soartv-context-tracker");
        t.setDaemon(true);
        return t;
    });

    private volatile ContextSnapshot lastWritten = ContextSnapshot.EMPTY;

    public TvContextTracker() {}

    /** Returns {@code true} for Stremio Android TV packages. */
    public static boolean isStremioPackage(String packageName) {
        if (packageName == null) return false;
        String p = packageName.trim().toLowerCase(Locale.ROOT);
        return "com.stremio.one".equals(p) || "com.stremio.tv".equals(p);
    }

    /** Returns {@code true} for known Widevine L1 DRM apps where Android blocks video-layer screenshots. */
    public static boolean isKnownDrmApp(String packageName) {
        if (packageName == null || packageName.trim().isEmpty()) return false;
        return DRM_PACKAGES.contains(packageName.trim().toLowerCase(Locale.ROOT));
    }

    /** Returns {@code true} for transient system overlays, vendor daemons, keyboards, and volume HUDs that should not replace foreground app state. */
    public static boolean isSystemOverlayPackage(String packageName, String className) {
        if (packageName == null || packageName.trim().isEmpty()) return true;
        String p = packageName.trim().toLowerCase(Locale.ROOT);
        if (IGNORED_OVERLAY_PACKAGES.contains(p)) return true;
        if ("com.android.tv.settings".equals(p) || "com.android.settings".equals(p)
                || "com.droidlogic.tv.settings".equals(p)) {
            return false;
        }
        if (p.contains("inputmethod") || p.contains(".ime") || p.contains("keyboard")) return true;
        // Chipset & TV vendor background/overlay daemons (Xiaomi MediaTek TV Agent, MECOOL Droidlogic/SDT, Amlogic, Realtek)
        if (p.startsWith("com.mediatek.")
                || p.startsWith("com.droidlogic.")
                || p.startsWith("com.sdt.")
                || p.startsWith("com.amlogic.")
                || p.startsWith("com.realtek.")
                || p.startsWith("com.xiaomi.tvqs.")
                || p.startsWith("com.xiaomi.mitv.")
                || p.startsWith("com.android.providers.")
                || p.endsWith(".overlay")
                || p.contains(".overlay.")
                || p.contains("globalkey")
                || p.contains("tv.agent")
                || p.contains("tvagent")) {
            return true;
        }
        if (className != null) {
            String c = className.toLowerCase(Locale.ROOT);
            if (c.contains("toast") || c.contains("volumedialog") || c.contains("inputmethod")) {
                return true;
            }
        }
        return false;
    }

    private static boolean isSystemOrUtilityNonVideoPackage(String p) {
        return p.equals("com.android.vending")
                || p.equals("com.amazon.venezia")
                || p.startsWith("com.android.tv.")
                || p.startsWith("com.google.android.tvlauncher")
                || p.startsWith("com.google.android.apps.tv.launcher")
                || p.startsWith("com.google.android.gms")
                || p.startsWith("com.google.android.play.games")
                || p.startsWith("com.mediatek.")
                || p.startsWith("com.droidlogic")
                || p.startsWith("com.sdt.")
                || p.startsWith("com.amlogic.")
                || p.contains("launcher")
                || p.contains("downloader")
                || p.contains("filemanager")
                || p.contains("fileexplorer")
                || p.contains("browser")
                || p.contains("settings")
                || p.contains("packageinstaller")
                || p.contains("vending")
                || p.contains(".overlay")
                || p.endsWith(".agent")
                || p.contains(".agent.")
                || p.endsWith(".service");
    }

    /** Classifies an Android TV package into {@code launcher}, {@code video}, {@code music}, {@code settings}, or {@code other}. */
    public static String classifyAppCategory(String packageName) {
        return classifyAppCategory(packageName, ApplicationInfo.CATEGORY_UNDEFINED);
    }

    /**
     * Classifies an Android TV package using both known streaming packages, Android {@link ApplicationInfo#category}
     * ({@code CATEGORY_VIDEO} / {@code CATEGORY_AUDIO} / {@code CATEGORY_GAME}), and generic streaming package heuristics
     * so regional and third-party TV/VOD/OTT streaming apps automatically trigger the Media screen.
     */
    public static String classifyAppCategory(String packageName, int appCategory) {
        if (packageName == null || packageName.trim().isEmpty()) return CATEGORY_OTHER;
        String p = packageName.trim().toLowerCase(Locale.ROOT);
        if ("io.soartv".equals(p)) return CATEGORY_LAUNCHER;
        if ("com.android.tv.settings".equals(p) || "com.android.settings".equals(p)) return CATEGORY_SETTINGS;
        if (MUSIC_PACKAGES.contains(p)) return CATEGORY_MUSIC;
        if (VIDEO_PACKAGES.contains(p)) return CATEGORY_VIDEO;
        if (isSystemOrUtilityNonVideoPackage(p)) return CATEGORY_OTHER;
        if (appCategory == ApplicationInfo.CATEGORY_GAME) return CATEGORY_OTHER;
        if (appCategory == ApplicationInfo.CATEGORY_AUDIO) return CATEGORY_MUSIC;
        if (appCategory == ApplicationInfo.CATEGORY_VIDEO) return CATEGORY_VIDEO;
        if (p.contains("music") || p.contains("spotify") || p.contains("radio") || p.contains("tidal")) {
            return CATEGORY_MUSIC;
        }
        if (p.contains("video")
                || p.contains("player")
                || p.contains("tube")
                || p.contains("tvplayer")
                || p.contains("vod")
                || p.contains("ott")
                || p.contains("iptv")
                || p.contains("stream")
                || p.contains("cinema")
                || p.contains("movie")
                || p.contains("applicaster")
                || p.contains("livetv")
                || p.contains("tvplus")
                || p.endsWith("_tv")
                || p.endsWith(".tv")
                || p.contains("_tv.")
                || p.contains(".tv.")) {
            return CATEGORY_VIDEO;
        }
        return CATEGORY_OTHER;
    }

    /**
     * Resolves the authoritative live TV foreground context for {@code GET /api/live}.
     *
     * <p><b>Why:</b> {@link HomeView} only stays attached to {@link RemoteControlServer} while
     * {@link HomeActivity} is visibly resumed in the foreground (it detaches immediately in {@code onPause()}).
     * When returning to SoarTV from Android TV Settings or a third-party app, Android TV does not always emit a
     * fresh {@code TYPE_WINDOW_STATE_CHANGED} event for {@code io.soartv}, leaving {@code tv_context.json} stale.
     * Preferring {@code hostAttached} prevents the Companion Remote Dynamic tab from getting stuck on a prior app.
     */
    public static ContextSnapshot resolveLiveTvContext(
            boolean hostAttached,
            String selfPackage,
            ContextSnapshot externalSnapshot) {
        String pkgSelf = (selfPackage != null && !selfPackage.trim().isEmpty())
                ? selfPackage.trim()
                : "io.soartv";
        if (hostAttached) {
            return new ContextSnapshot(
                    pkgSelf,
                    "io.soartv.HomeActivity",
                    "SoarTV",
                    CATEGORY_LAUNCHER,
                    false,
                    false,
                    System.currentTimeMillis()
            );
        }
        if (externalSnapshot != null && !externalSnapshot.packageName.isEmpty()) {
            return externalSnapshot;
        }
        return ContextSnapshot.EMPTY;
    }

    /** Called from {@link RemoteKeyService#onAccessibilityEvent(AccessibilityEvent)} with zero main-looper IPC. */
    public void onAccessibilityEvent(AccessibilityService service, AccessibilityEvent event) {
        if (service == null || event == null) return;
        int type = event.getEventType();
        if (type != AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED
                && type != AccessibilityEvent.TYPE_WINDOWS_CHANGED) {
            return;
        }
        CharSequence pkgCs = event.getPackageName();
        CharSequence clsCs = event.getClassName();
        String pkg = pkgCs != null ? pkgCs.toString().trim() : "";
        String cls = clsCs != null ? clsCs.toString().trim() : "";

        // Prefer the topmost interactive TYPE_APPLICATION window when event package is missing,
        // is a system overlay daemon, or arrived from TYPE_WINDOWS_CHANGED.
        if (type == AccessibilityEvent.TYPE_WINDOWS_CHANGED || isSystemOverlayPackage(pkg, cls)) {
            String appWinPkg = resolveTopApplicationWindowPackage(service);
            if (!appWinPkg.isEmpty()) {
                pkg = appWinPkg;
                if (type == AccessibilityEvent.TYPE_WINDOWS_CHANGED) {
                    cls = "";
                }
            }
        }
        if (isSystemOverlayPackage(pkg, cls)) return;

        final String resolvedPkg = pkg;
        final String resolvedCls = cls;
        final Context appCtx = service.getApplicationContext();
        worker.execute(() -> {
            try {
                ApplicationInfo appInfo = resolveApplicationInfo(appCtx, resolvedPkg);
                if (!isUserFacingForegroundApp(appCtx, resolvedPkg, appInfo)) {
                    return;
                }
                String pmLabel = resolvePmLabel(appCtx, appInfo);
                String label = TvInputFieldSync.friendlyAppName(resolvedPkg, pmLabel);
                int appCategory = (Build.VERSION.SDK_INT >= 26 && appInfo != null)
                        ? appInfo.category
                        : ApplicationInfo.CATEGORY_UNDEFINED;
                String cat = classifyAppCategory(resolvedPkg, appCategory);
                long now = System.currentTimeMillis();
                ContextSnapshot next = new ContextSnapshot(
                        resolvedPkg,
                        resolvedCls,
                        label,
                        cat,
                        isKnownDrmApp(resolvedPkg),
                        isStremioPackage(resolvedPkg),
                        now
                );
                ContextSnapshot prev = lastWritten;
                boolean stale = (now - prev.updatedAtMs) >= SNAPSHOT_REFRESH_INTERVAL_MS;
                if (!next.sameForeground(prev) || stale) {
                    lastWritten = next;
                    writeSnapshot(appCtx.getFilesDir(), next);
                }
            } catch (Throwable t) {
                AppLog.w("TvContextTracker: update failed", t);
            }
        });
    }

    /**
     * Walks active accessibility windows to find the topmost {@link AccessibilityWindowInfo#TYPE_APPLICATION}
     * window that is not a transient overlay, preventing system overlays (HDR/CEC/agent daemons) from
     * hijacking the foreground app snapshot.
     */
    private static String resolveTopApplicationWindowPackage(AccessibilityService service) {
        try {
            List<AccessibilityWindowInfo> windows = service.getWindows();
            if (windows != null && !windows.isEmpty()) {
                String fallbackPkg = "";
                for (AccessibilityWindowInfo win : windows) {
                    if (win == null || win.getType() != AccessibilityWindowInfo.TYPE_APPLICATION) continue;
                    AccessibilityNodeInfo root = null;
                    try {
                        root = win.getRoot();
                        if (root != null && root.getPackageName() != null) {
                            String p = root.getPackageName().toString().trim();
                            if (!isSystemOverlayPackage(p, "")) {
                                if (win.isActive() || win.isFocused()) {
                                    return p;
                                }
                                if (fallbackPkg.isEmpty()) {
                                    fallbackPkg = p;
                                }
                            }
                        }
                    } catch (Throwable ignored) {
                    } finally {
                        if (root != null) {
                            try { root.recycle(); } catch (Throwable ignored) {}
                        }
                    }
                }
                if (!fallbackPkg.isEmpty()) return fallbackPkg;
            }
        } catch (Throwable ignored) {
        }
        AccessibilityNodeInfo root = null;
        try {
            root = service.getRootInActiveWindow();
            if (root != null && root.getPackageName() != null) {
                String p = root.getPackageName().toString().trim();
                if (!isSystemOverlayPackage(p, "")) return p;
            }
        } catch (Throwable ignored) {
        } finally {
            if (root != null) {
                try { root.recycle(); } catch (Throwable ignored) {}
            }
        }
        return "";
    }

    /**
     * Rejects non-launchable system background services (like TV Agent Service / Droidlogic system daemons)
     * while always allowing SoarTV, Android TV Settings, and any known video/music or launchable app.
     */
    private static boolean isUserFacingForegroundApp(Context ctx, String pkg, ApplicationInfo info) {
        if (pkg == null || pkg.isEmpty()) return false;
        String lower = pkg.toLowerCase(Locale.ROOT);
        if ("io.soartv".equals(lower)
                || "com.android.tv.settings".equals(lower)
                || "com.android.settings".equals(lower)
                || "com.droidlogic.tv.settings".equals(lower)
                || VIDEO_PACKAGES.contains(lower)
                || MUSIC_PACKAGES.contains(lower)) {
            return true;
        }
        if (info == null || ctx == null) return true;
        boolean isSystem = (info.flags & ApplicationInfo.FLAG_SYSTEM) != 0;
        if (!isSystem) return true;
        try {
            PackageManager pm = ctx.getPackageManager();
            if (pm == null) return true;
            return pm.getLeanbackLaunchIntentForPackage(pkg) != null
                    || pm.getLaunchIntentForPackage(pkg) != null;
        } catch (Throwable ignored) {
            return true;
        }
    }

    /** Atomically writes {@code snapshot} to {@code filesDir/tv_context.json}. */
    public static void writeSnapshot(File filesDir, ContextSnapshot snapshot) {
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
            AppLog.w("TvContextTracker: writeSnapshot failed", t);
        }
    }

    /** Reads the latest cross-process foreground context snapshot from {@code filesDir/tv_context.json}. */
    public static ContextSnapshot readSnapshot(File filesDir) {
        if (filesDir == null) return ContextSnapshot.EMPTY;
        File target = new File(filesDir, SNAPSHOT_FILENAME);
        if (!target.exists() || target.length() <= 0 || target.length() > MAX_SNAPSHOT_BYTES) {
            return ContextSnapshot.EMPTY;
        }
        try {
            byte[] buf = new byte[(int) target.length()];
            int read;
            try (FileInputStream fis = new FileInputStream(target)) {
                read = fis.read(buf);
            }
            if (read <= 0) return ContextSnapshot.EMPTY;
            return ContextSnapshot.fromJsonString(new String(buf, 0, read, StandardCharsets.UTF_8));
        } catch (Throwable t) {
            return ContextSnapshot.EMPTY;
        }
    }

    /** Convenience overload reading from {@code context.getFilesDir()}. */
    public static ContextSnapshot readSnapshot(Context context) {
        return context != null ? readSnapshot(context.getFilesDir()) : ContextSnapshot.EMPTY;
    }

    private static ApplicationInfo resolveApplicationInfo(Context ctx, String pkg) {
        if (ctx == null || pkg == null || pkg.isEmpty()) return null;
        try {
            PackageManager pm = ctx.getPackageManager();
            return pm != null ? pm.getApplicationInfo(pkg, 0) : null;
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static String resolvePmLabel(Context ctx, ApplicationInfo info) {
        if (ctx == null || info == null) return "";
        try {
            PackageManager pm = ctx.getPackageManager();
            CharSequence cs = pm != null ? pm.getApplicationLabel(info) : null;
            return cs != null ? cs.toString() : "";
        } catch (Throwable ignored) {
            return "";
        }
    }

    private static String escapeJson(String s) {
        if (s == null || s.isEmpty()) return "";
        StringBuilder sb = new StringBuilder(s.length() + 8);
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            switch (c) {
                case '"': sb.append("\\\""); break;
                case '\\': sb.append("\\\\"); break;
                case '\b': sb.append("\\b"); break;
                case '\f': sb.append("\\f"); break;
                case '\n': sb.append("\\n"); break;
                case '\r': sb.append("\\r"); break;
                case '\t': sb.append("\\t"); break;
                default:
                    if (c < 0x20) {
                        sb.append(String.format(Locale.ROOT, "\\u%04x", (int) c));
                    } else {
                        sb.append(c);
                    }
                    break;
            }
        }
        return sb.toString();
    }

    private static Map<String, String> parseFlatJsonObject(String json) {
        Map<String, String> out = new HashMap<>();
        int n = json.length();
        int i = 0;
        while (i < n && json.charAt(i) != '{') i++;
        if (i >= n) return out;
        i++;
        while (i < n) {
            while (i < n && (Character.isWhitespace(json.charAt(i)) || json.charAt(i) == ',')) i++;
            if (i >= n || json.charAt(i) == '}') break;
            if (json.charAt(i) != '"') break;
            int[] next = new int[1];
            String key = readJsonString(json, i, next);
            if (key == null) break;
            i = next[0];
            while (i < n && Character.isWhitespace(json.charAt(i))) i++;
            if (i >= n || json.charAt(i) != ':') break;
            i++;
            while (i < n && Character.isWhitespace(json.charAt(i))) i++;
            if (i >= n) break;
            String val;
            if (json.charAt(i) == '"') {
                val = readJsonString(json, i, next);
                if (val == null) break;
                i = next[0];
            } else {
                int start = i;
                while (i < n && json.charAt(i) != ',' && json.charAt(i) != '}' && !Character.isWhitespace(json.charAt(i))) {
                    i++;
                }
                val = json.substring(start, i);
            }
            out.put(key, val);
        }
        return out;
    }

    private static String readJsonString(String s, int startQuote, int[] nextIdx) {
        int n = s.length();
        if (startQuote >= n || s.charAt(startQuote) != '"') return null;
        StringBuilder sb = new StringBuilder();
        int i = startQuote + 1;
        while (i < n) {
            char c = s.charAt(i++);
            if (c == '"') {
                nextIdx[0] = i;
                return sb.toString();
            }
            if (c == '\\' && i < n) {
                char esc = s.charAt(i++);
                switch (esc) {
                    case '"': sb.append('"'); break;
                    case '\\': sb.append('\\'); break;
                    case '/': sb.append('/'); break;
                    case 'b': sb.append('\b'); break;
                    case 'f': sb.append('\f'); break;
                    case 'n': sb.append('\n'); break;
                    case 'r': sb.append('\r'); break;
                    case 't': sb.append('\t'); break;
                    case 'u':
                        if (i + 4 <= n) {
                            try {
                                sb.append((char) Integer.parseInt(s.substring(i, i + 4), 16));
                            } catch (NumberFormatException ignored) {
                            }
                            i += 4;
                        }
                        break;
                    default:
                        sb.append(esc);
                        break;
                }
            } else {
                sb.append(c);
            }
        }
        return null;
    }

    private static long parseLongSafe(String raw, long fallback) {
        if (raw == null || raw.isEmpty()) return fallback;
        try {
            return Long.parseLong(raw.trim());
        } catch (NumberFormatException e) {
            return fallback;
        }
    }
}
