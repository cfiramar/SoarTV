package io.soartv;

import android.content.Context;
import android.content.Intent;
import android.content.pm.ActivityInfo;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.content.res.Resources;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Rect;
import android.graphics.drawable.AdaptiveIconDrawable;
import android.graphics.drawable.Drawable;
import android.os.Build;
import android.util.DisplayMetrics;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Modular JSON catalog, search autocomplete, Settings search, and Apps directory builder for the
 * Companion Remote's Dynamic tab ({@link RemoteControlServer}).
 *
 * <p><b>Why:</b> Keeps {@link RemoteControlServer} focused on HTTP/auth transport while encapsulating Dynamic
 * payload assembly, RBAC filtering (e.g. hiding Settings actions from {@code GUEST}), lazy genre pagination,
 * and clean TMDB/Metahub poster URL resolution (Single Responsibility Principle).
 */
public final class DynamicCatalogApi {

    public static final int DEFAULT_ROW_LIMIT = 24;
    public static final int MAX_ROW_LIMIT = 60;
    public static final int MAX_SEARCH_HITS_PER_GROUP = 6;
    private static final int APP_ICON_PX = 256;
    private static final int APP_ICON_CACHE_MAX = 72;

    private static final Map<String, byte[]> APP_ICON_CACHE =
            new LinkedHashMap<String, byte[]>(APP_ICON_CACHE_MAX + 1, 0.75f, true) {
                @Override
                protected boolean removeEldestEntry(Map.Entry<String, byte[]> eldest) {
                    return size() > APP_ICON_CACHE_MAX;
                }
            };

    private DynamicCatalogApi() {}

    /**
     * Thread-safe bounded LRU memoization cache for pre-serialized Companion Remote JSON responses
     * ({@code /api/home/catalog} and {@code /api/home/genre}), keyed by catalog revision + preferences version
     * so repeat phone refreshes return in &lt;0.1ms with zero JSON rebuilding while auto-invalidating on any change.
     */
    public static final class ResponseMemoCache {
        private final int maxEntries;
        private final LinkedHashMap<String, String> lru;
        private long hitCount;
        private long missCount;

        public ResponseMemoCache(int maxEntries) {
            this.maxEntries = Math.max(1, maxEntries);
            this.lru = new LinkedHashMap<String, String>(this.maxEntries + 1, 0.75f, true) {
                @Override protected boolean removeEldestEntry(Map.Entry<String, String> eldest) {
                    return size() > ResponseMemoCache.this.maxEntries;
                }
            };
        }

        public synchronized String get(String revisionKey) {
            if (revisionKey == null || revisionKey.isEmpty()) {
                missCount++;
                return null;
            }
            String hit = lru.get(revisionKey);
            if (hit != null) {
                hitCount++;
                return hit;
            }
            missCount++;
            return null;
        }

        public synchronized void put(String revisionKey, String serializedJson) {
            if (revisionKey == null || revisionKey.isEmpty() || serializedJson == null) return;
            lru.put(revisionKey, serializedJson);
        }

        public synchronized void clear() {
            lru.clear();
        }

        public synchronized int size() {
            return lru.size();
        }

        public synchronized long hits() {
            return hitCount;
        }

        public synchronized long misses() {
            return missCount;
        }
    }

    /** Pure helper: validates an Android package identifier before loading its launcher icon. */
    public static boolean isValidAppPackageName(String pkg) {
        if (pkg == null) return false;
        String clean = pkg.trim();
        if (clean.length() < 3 || clean.length() > 140 || !clean.contains(".")) return false;
        for (int i = 0; i < clean.length(); i++) {
            char c = clean.charAt(i);
            boolean ok = (c >= 'a' && c <= 'z')
                    || (c >= 'A' && c <= 'Z')
                    || (c >= '0' && c <= '9')
                    || c == '.' || c == '_';
            if (!ok) return false;
        }
        return true;
    }

    private static Drawable loadHighResResourceDrawable(Resources res, int resId) {
        if (res == null || resId == 0) return null;
        int[] densities = new int[]{
                DisplayMetrics.DENSITY_XXXHIGH,
                DisplayMetrics.DENSITY_XXHIGH,
                DisplayMetrics.DENSITY_XHIGH
        };
        for (int dpi : densities) {
            try {
                Drawable d = res.getDrawableForDensity(resId, dpi, null);
                if (d != null) return d;
            } catch (Throwable ignored) {
            }
        }
        try {
            return res.getDrawable(resId, null);
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static final int ICON_FALLBACK_BG = 0xFF1C212E;

    /**
     * Pure JVM-testable pixel bounding-box and background-color analysis for normalizing heterogeneous
     * Android app icons (padded rounded squares, circles, banners, floating glyphs) into uniform
     * full-bleed squares before CSS rounded-square masking on the Companion Remote.
     */
    public static final class IconAnalysis {
        public final int minX;
        public final int minY;
        public final int maxX;
        public final int maxY;
        public final int opaqueCount;
        public final float fillRatio;
        public final int edgeFillColor;
        public final boolean alreadyFullBleed;

        public IconAnalysis(
                int minX,
                int minY,
                int maxX,
                int maxY,
                int opaqueCount,
                float fillRatio,
                int edgeFillColor,
                boolean alreadyFullBleed) {
            this.minX = minX;
            this.minY = minY;
            this.maxX = maxX;
            this.maxY = maxY;
            this.opaqueCount = opaqueCount;
            this.fillRatio = fillRatio;
            this.edgeFillColor = edgeFillColor;
            this.alreadyFullBleed = alreadyFullBleed;
        }
    }

    /**
     * Pure JVM-testable pixel analyzer: finds the tight solid-opaque bounding box (ignoring baked-in
     * translucent drop shadows via {@code alpha >= 200}), detects whether the icon is already full-bleed,
     * and extracts the dominant opaque perimeter color so circular or pre-rounded icons extend cleanly
     * behind corners without clipping inner artwork.
     */
    public static IconAnalysis analyzeIconPixels(int[] pixels, int w, int h) {
        if (pixels == null || w <= 0 || h <= 0 || pixels.length < w * h) {
            return new IconAnalysis(0, 0, Math.max(0, w - 1), Math.max(0, h - 1), 0, 0f, ICON_FALLBACK_BG, true);
        }
        int minX = w, minY = h, maxX = -1, maxY = -1;
        int solidCount = 0;
        for (int y = 0; y < h; y++) {
            int row = y * w;
            for (int x = 0; x < w; x++) {
                int alpha = (pixels[row + x] >>> 24) & 0xFF;
                if (alpha >= 200) {
                    if (x < minX) minX = x;
                    if (x > maxX) maxX = x;
                    if (y < minY) minY = y;
                    if (y > maxY) maxY = y;
                    solidCount++;
                }
            }
        }
        // Fallback for mostly translucent/wireframe glyphs
        if (solidCount < Math.max(16, (w * h) / 40)) {
            minX = w; minY = h; maxX = -1; maxY = -1; solidCount = 0;
            for (int y = 0; y < h; y++) {
                int row = y * w;
                for (int x = 0; x < w; x++) {
                    int alpha = (pixels[row + x] >>> 24) & 0xFF;
                    if (alpha >= 32) {
                        if (x < minX) minX = x;
                        if (x > maxX) maxX = x;
                        if (y < minY) minY = y;
                        if (y > maxY) maxY = y;
                        solidCount++;
                    }
                }
            }
        }
        if (solidCount <= 0 || maxX < minX || maxY < minY) {
            return new IconAnalysis(0, 0, w - 1, h - 1, 0, 0f, ICON_FALLBACK_BG, false);
        }
        int bw = maxX - minX + 1;
        int bh = maxY - minY + 1;
        float fillRatio = (float) solidCount / (float) (bw * bh);

        int inset = Math.min(2, Math.min(w - 1, h - 1));
        boolean c0 = ((pixels[inset * w + inset] >>> 24) & 0xFF) >= 220;
        boolean c1 = ((pixels[inset * w + (w - 1 - inset)] >>> 24) & 0xFF) >= 220;
        boolean c2 = ((pixels[(h - 1 - inset) * w + inset] >>> 24) & 0xFF) >= 220;
        boolean c3 = ((pixels[(h - 1 - inset) * w + (w - 1 - inset)] >>> 24) & 0xFF) >= 220;
        boolean alreadyFullBleed = c0 && c1 && c2 && c3
                && minX <= 2 && minY <= 2 && maxX >= w - 3 && maxY >= h - 3;

        int edgeColor = sampleDominantEdgeColor(pixels, w, h, minX, minY, maxX, maxY);
        return new IconAnalysis(minX, minY, maxX, maxY, solidCount, fillRatio, edgeColor, alreadyFullBleed);
    }

    private static int sampleDominantEdgeColor(int[] pixels, int w, int h, int minX, int minY, int maxX, int maxY) {
        int bw = maxX - minX + 1;
        int bh = maxY - minY + 1;
        int padX = Math.max(1, Math.min(4, bw / 14));
        int padY = Math.max(1, Math.min(4, bh / 14));
        int diagX = Math.max(padX, Math.round(bw * 0.18f));
        int diagY = Math.max(padY, Math.round(bh * 0.18f));

        int[] xs = new int[]{
                minX + bw / 2, minX + bw / 3, minX + (bw * 2) / 3,
                minX + bw / 2, minX + bw / 3, minX + (bw * 2) / 3,
                minX + padX, minX + padX, maxX - padX, maxX - padX,
                minX + diagX, maxX - diagX, minX + diagX, maxX - diagX
        };
        int[] ys = new int[]{
                minY + padY, minY + padY, minY + padY,
                maxY - padY, maxY - padY, maxY - padY,
                minY + bh / 3, minY + (bh * 2) / 3, minY + bh / 3, minY + (bh * 2) / 3,
                minY + diagY, minY + diagY, maxY - diagY, maxY - diagY
        };

        Map<Integer, int[]> buckets = new HashMap<>();
        int bestKey = -1;
        int bestCount = 0;
        for (int i = 0; i < xs.length; i++) {
            int sx = Math.max(0, Math.min(w - 1, xs[i]));
            int sy = Math.max(0, Math.min(h - 1, ys[i]));
            int argb = pixels[sy * w + sx];
            if (((argb >>> 24) & 0xFF) < 240) continue;
            int r = (argb >>> 16) & 0xFF;
            int g = (argb >>> 8) & 0xFF;
            int b = argb & 0xFF;
            int bucketKey = ((r >> 4) << 8) | ((g >> 4) << 4) | (b >> 4);
            int[] acc = buckets.get(bucketKey);
            if (acc == null) {
                acc = new int[4];
                buckets.put(bucketKey, acc);
            }
            acc[0]++;
            acc[1] += r;
            acc[2] += g;
            acc[3] += b;
            if (acc[0] > bestCount) {
                bestCount = acc[0];
                bestKey = bucketKey;
            }
        }
        if (bestCount <= 0 || bestKey < 0) {
            return ICON_FALLBACK_BG;
        }
        int[] win = buckets.get(bestKey);
        int avgR = win[1] / win[0];
        int avgG = win[2] / win[0];
        int avgB = win[3] / win[0];
        return 0xFF000000 | (avgR << 16) | (avgG << 8) | avgB;
    }

    /**
     * Renders any Android {@link Drawable} into a 100% opaque, full-bleed {@code size x size} square
     * bitmap: unwraps API 26+ {@link AdaptiveIconDrawable} layers without OS shape clipping, trims
     * transparent margins/drop-shadows on legacy icons, and seamlessly extends corner fill colors so
     * every app adopts the exact same shape on the Companion Remote.
     */
    private static Bitmap renderNormalizedSquareIcon(Drawable drawable, int size) {
        Bitmap raw = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888);
        boolean usedAdaptive = false;
        try {
            Canvas rawCanvas = new Canvas(raw);
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && drawable instanceof AdaptiveIconDrawable) {
                AdaptiveIconDrawable adaptive = (AdaptiveIconDrawable) drawable;
                Drawable bg = adaptive.getBackground();
                Drawable fg = adaptive.getForeground();
                if (bg != null || fg != null) {
                    usedAdaptive = true;
                    // Official Android Adaptive Icon spec: 108dp full layer over 72dp viewport -> 0.25 extra inset
                    int extra = Math.round(size * 0.25f);
                    if (bg != null) {
                        bg.setBounds(-extra, -extra, size + extra, size + extra);
                        bg.draw(rawCanvas);
                    } else {
                        rawCanvas.drawColor(ICON_FALLBACK_BG);
                    }
                    if (fg != null) {
                        fg.setBounds(-extra, -extra, size + extra, size + extra);
                        fg.draw(rawCanvas);
                    }
                }
            }
            if (!usedAdaptive) {
                int iw = drawable.getIntrinsicWidth();
                int ih = drawable.getIntrinsicHeight();
                if (iw > 0 && ih > 0 && iw > ih * 1.35f) {
                    int targetW = size;
                    int targetH = Math.max(48, Math.round((size * (float) ih) / iw));
                    int top = (size - targetH) / 2;
                    drawable.setBounds(0, top, targetW, top + targetH);
                } else {
                    drawable.setBounds(0, 0, size, size);
                }
                drawable.draw(rawCanvas);
            }

            int[] pixels = new int[size * size];
            raw.getPixels(pixels, 0, size, 0, 0, size, size);
            IconAnalysis analysis = analyzeIconPixels(pixels, size, size);
            if (analysis.alreadyFullBleed) {
                return raw;
            }

            Bitmap normalized = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888);
            Canvas outCanvas = new Canvas(normalized);
            Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);

            int bw = Math.max(1, analysis.maxX - analysis.minX + 1);
            int bh = Math.max(1, analysis.maxY - analysis.minY + 1);
            float aspect = (float) bw / (float) bh;
            boolean isSolidSquareTile = analysis.opaqueCount > 0
                    && analysis.fillRatio >= 0.70f
                    && bw >= size * 0.42f
                    && bh >= size * 0.42f
                    && aspect >= 0.75f
                    && aspect <= 1.33f;

            if (isSolidSquareTile) {
                outCanvas.drawColor(analysis.edgeFillColor);
                Rect src = new Rect(analysis.minX, analysis.minY, analysis.maxX + 1, analysis.maxY + 1);
                Rect dst = new Rect(0, 0, size, size);
                outCanvas.drawBitmap(raw, src, dst, paint);
            } else if (analysis.opaqueCount > 0) {
                // Wide banner or floating transparent symbol: give clean uniform full-bleed backdrop
                outCanvas.drawColor(analysis.fillRatio >= 0.75f ? analysis.edgeFillColor : ICON_FALLBACK_BG);
                int pad = Math.round(size * 0.10f);
                int avail = size - pad * 2;
                float scale = Math.min((float) avail / bw, (float) avail / bh);
                int drawW = Math.max(1, Math.round(bw * scale));
                int drawH = Math.max(1, Math.round(bh * scale));
                int left = (size - drawW) / 2;
                int top = (size - drawH) / 2;
                Rect src = new Rect(analysis.minX, analysis.minY, analysis.maxX + 1, analysis.maxY + 1);
                Rect dst = new Rect(left, top, left + drawW, top + drawH);
                outCanvas.drawBitmap(raw, src, dst, paint);
            } else {
                outCanvas.drawColor(ICON_FALLBACK_BG);
                outCanvas.drawBitmap(raw, 0f, 0f, paint);
            }
            raw.recycle();
            return normalized;
        } catch (Throwable ignored) {
            return raw;
        }
    }

    /**
     * Renders an installed TV app's highest-resolution launcher icon (requesting {@code DENSITY_XXXHIGH}
     * / adaptive vector assets before falling back to {@code loadIcon} or centered banner) normalized to a
     * uniform full-bleed {@code 256x256} Retina PNG for {@code GET /api/apps/icon?pkg=...}.
     */
    public static byte[] renderAppIconPng(Context ctx, String rawPkg) {
        if (ctx == null || !isValidAppPackageName(rawPkg)) return null;
        String pkg = rawPkg.trim();
        synchronized (APP_ICON_CACHE) {
            byte[] hit = APP_ICON_CACHE.get(pkg);
            if (hit != null) return hit;
        }
        try {
            PackageManager pm = ctx.getPackageManager();
            if (pm == null) return null;
            Drawable drawable = null;
            ApplicationInfo appInfo = null;
            Resources appRes = null;
            try {
                appInfo = pm.getApplicationInfo(pkg, 0);
                if (appInfo != null) {
                    appRes = pm.getResourcesForApplication(appInfo);
                }
            } catch (Throwable ignored) {
            }

            // 1. Prefer highest-density (xxxhdpi / anydpi vector) icon from launch / leanback activity or ApplicationInfo
            Intent launch = pm.getLaunchIntentForPackage(pkg);
            Intent leanback = pm.getLeanbackLaunchIntentForPackage(pkg);
            ResolveInfo launchRi = launch != null ? pm.resolveActivity(launch, 0) : null;
            ResolveInfo leanbackRi = leanback != null ? pm.resolveActivity(leanback, 0) : null;

            int[] candidateResIds = new int[]{
                    launchRi != null && launchRi.activityInfo != null ? launchRi.activityInfo.icon : 0,
                    appInfo != null ? appInfo.icon : 0,
                    leanbackRi != null && leanbackRi.activityInfo != null ? leanbackRi.activityInfo.icon : 0,
                    launchRi != null ? launchRi.getIconResource() : 0,
                    leanbackRi != null ? leanbackRi.getIconResource() : 0
            };
            if (appRes != null) {
                for (int resId : candidateResIds) {
                    if (resId == 0) continue;
                    Drawable d = loadHighResResourceDrawable(appRes, resId);
                    if (d != null) {
                        drawable = d;
                        break;
                    }
                }
            }
            if (drawable == null && launchRi != null) {
                try { drawable = launchRi.loadIcon(pm); } catch (Throwable ignored) {}
            }
            if (drawable == null && leanbackRi != null) {
                try { drawable = leanbackRi.loadIcon(pm); } catch (Throwable ignored) {}
            }
            if (drawable == null) {
                try { drawable = pm.getApplicationIcon(pkg); } catch (Throwable ignored) {}
            }
            if (drawable == null) {
                try { drawable = pm.getApplicationBanner(pkg); } catch (Throwable ignored) {}
            }
            if (drawable == null) return null;

            Bitmap bmp = renderNormalizedSquareIcon(drawable, APP_ICON_PX);
            try {
                ByteArrayOutputStream baos = new ByteArrayOutputStream(8192);
                if (!bmp.compress(Bitmap.CompressFormat.PNG, 100, baos)) return null;
                byte[] bytes = baos.toByteArray();
                if (bytes.length > 0) {
                    synchronized (APP_ICON_CACHE) {
                        APP_ICON_CACHE.put(pkg, bytes);
                    }
                    return bytes;
                }
            } finally {
                bmp.recycle();
            }
        } catch (Throwable ignored) {
        }
        return null;
    }

    /**
     * Pure helper: resolves a browser-loadable HTTPS poster URL for a {@link Recs.Pick} or {@link WatchNext.Item}
     * (converting relative TMDB paths like {@code "/abc.jpg"} into {@code "https://image.tmdb.org/t/p/w342/abc.jpg"}).
     */
    public static String resolveRemotePosterUrl(String rawPoster, String rawBackdrop, String imdbId) {
        String candidate = pickFirstNonEmpty(rawPoster, rawBackdrop);
        if (!candidate.isEmpty()) {
            if (candidate.startsWith("/") && !candidate.startsWith("//")) {
                return "https://image.tmdb.org/t/p/w342" + candidate;
            }
            if (candidate.startsWith("http://") || candidate.startsWith("https://")) {
                return candidate;
            }
        }
        String imdb = imdbId != null ? imdbId.trim() : "";
        if (imdb.startsWith("tt")) {
            return "https://images.metahub.space/poster/medium/" + imdb + "/img";
        }
        return "";
    }

    /** Pure helper: resolves a Stremio deep link for a show/movie when IMDb ID or existing Stremio link is available. */
    public static String resolveStremioDeepLink(String existingLink, String kind, String imdbId) {
        if (existingLink != null && existingLink.trim().toLowerCase(Locale.ROOT).startsWith("stremio://")) {
            return existingLink.trim();
        }
        String imdb = imdbId != null ? imdbId.trim() : "";
        if (imdb.startsWith("tt")) {
            String mediaType = ("tv".equalsIgnoreCase(kind) || "series".equalsIgnoreCase(kind)) ? "series" : "movie";
            return CinemetaClient.buildStremioLink(mediaType, imdb);
        }
        return "";
    }

    /** Pure helper: clamps requested row item limit into {@code [1, MAX_ROW_LIMIT]}. */
    public static int clampRowLimit(int requested) {
        if (requested <= 0) return DEFAULT_ROW_LIMIT;
        return Math.min(MAX_ROW_LIMIT, requested);
    }

    /** Pure helper: joins Settings path IDs into {@code "a>b>c"} format used by {@code HomeView.jumpToSettingsPath}. */
    public static String encodeSettingsPath(List<String> pathIds) {
        if (pathIds == null || pathIds.isEmpty()) return "";
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < pathIds.size(); i++) {
            if (i > 0) sb.append('>');
            sb.append(pathIds.get(i));
        }
        return sb.toString();
    }

    /**
     * Pure helper: scores a case-insensitive title match ({@code 3} exact, {@code 2} starts-with,
     * {@code 1} contains, {@code 0} no match). Safe for headless JVM unit tests.
     */
    public static int scoreSearchMatch(String title, String extraKeywords, String rawQuery) {
        if (rawQuery == null || rawQuery.trim().isEmpty()) return 0;
        String q = rawQuery.trim().toLowerCase(Locale.ROOT);
        String t = title != null ? title.trim().toLowerCase(Locale.ROOT) : "";
        if (t.equals(q)) return 3;
        if (t.startsWith(q)) return 2;
        if (t.contains(q)) return 1;
        String ex = extraKeywords != null ? extraKeywords.trim().toLowerCase(Locale.ROOT) : "";
        if (!ex.isEmpty() && ex.contains(q)) return 1;
        return 0;
    }

    /**
     * Pure JVM-testable helper: builds a compact, deterministic fingerprint of the ordered Continue Watching
     * list + subTab + Watch List head so {@code GET /api/live} notifies the Companion Remote immediately
     * whenever items reorder, change episode, update progress, or are added/removed on TV.
     */
    public static String buildHomeCatalogRevision(
            int subTab,
            List<WatchNext.Item> watching,
            List<Recs.Pick> watchList) {
        StringBuilder sb = new StringBuilder(192);
        sb.append("s").append(subTab).append("|cw:");
        if (watching != null && !watching.isEmpty()) {
            int n = Math.min(DEFAULT_ROW_LIMIT, watching.size());
            for (int i = 0; i < n; i++) {
                WatchNext.Item it = watching.get(i);
                if (it == null) continue;
                if (i > 0) sb.append(',');
                int pct = it.progress() > 0f ? Math.round(it.progress() * 100f) : 0;
                sb.append(WatchNext.hideKey(it))
                        .append(':')
                        .append(it.seasonNumber).append('x').append(it.episodeNumber)
                        .append(':')
                        .append(pct);
            }
        }
        sb.append("|wl:");
        if (watchList != null && !watchList.isEmpty()) {
            int n = Math.min(12, watchList.size());
            for (int i = 0; i < n; i++) {
                Recs.Pick p = watchList.get(i);
                if (p == null) continue;
                if (i > 0) sb.append(',');
                sb.append(Recs.key(p)).append(p.watched ? ":1" : ":0");
            }
        }
        return Integer.toHexString(sb.toString().hashCode()) + ":" + (watching != null ? watching.size() : 0);
    }

    /** Serializes a {@link WatchNext.Item} for the Remote Home Continue Watching carousel. */
    public static JSONObject watchItemToJson(WatchNext.Item it, int index) throws JSONException {
        JSONObject o = new JSONObject();
        o.put("index", index);
        o.put("rowType", "continue");
        o.put("id", WatchNext.hideKey(it));
        o.put("title", it.title != null ? it.title : "");
        o.put("subtitle", WatchNext.formatContinueWatchingStatus(it));
        o.put("episodeLine", it.formatEpisodeLine());
        o.put("pkg", it.pkg != null ? it.pkg : "");
        o.put("app", it.app != null ? it.app : "");
        o.put("poster", resolveRemotePosterUrl(it.picture(), it.backdropUrl, extractImdbId(it.intent)));
        o.put("progress", it.progress());
        o.put("season", it.seasonNumber);
        o.put("episode", it.episodeNumber);
        o.put("uri", HomeView.resolveWatchingUri(it) != null ? HomeView.resolveWatchingUri(it) : "");
        o.put("kind", it.seasonNumber > 0 || it.episodeNumber > 0 ? "tv" : "movie");
        return o;
    }

    /** Serializes a {@link Recs.Pick} for Watch List, Recommended, Trending, and Genre rows. */
    public static JSONObject pickToJson(Recs.Pick p, String rowKind, int index) throws JSONException {
        JSONObject o = new JSONObject();
        o.put("index", index);
        o.put("rowType", rowKind != null ? rowKind : "");
        o.put("key", Recs.key(p));
        o.put("tmdbId", p.id);
        o.put("imdbId", p.imdbId != null ? p.imdbId : "");
        o.put("kind", p.kind != null ? p.kind : "tv");
        o.put("title", p.title != null ? p.title : "");
        o.put("poster", resolveRemotePosterUrl(p.poster, p.backdrop, p.imdbId));
        o.put("watched", p.watched);
        o.put("onWatchlist", p.onWatchlist);
        o.put("rating", !isBlank(p.imdbScore) ? p.imdbScore : (p.rating > 0 ? String.format(Locale.US, "%.1f", p.rating) : ""));
        o.put("year", extractYear(p));
        o.put("stremioLink", resolveStremioDeepLink(p.link, p.kind, p.imdbId));
        return o;
    }

    /**
     * Builds the unified direct-execute autocomplete payload for {@code GET /api/search/suggest}.
     */
    public static JSONObject buildSearchSuggestionsJson(
            Context ctx,
            RemoteControlServer.Host host,
            String rawQuery,
            boolean includeRemoteMedia,
            RemoteAuthManager.Role role) throws JSONException {
        JSONObject out = new JSONObject();
        String q = rawQuery != null ? rawQuery.trim() : "";
        out.put("ok", true);
        out.put("query", q);
        JSONArray appsArr = new JSONArray();
        JSONArray mediaArr = new JSONArray();
        JSONArray settingsArr = new JSONArray();
        JSONArray gamesArr = new JSONArray();
        JSONArray smartArr = new JSONArray();
        JSONArray youtubeArr = new JSONArray();

        if (!q.isEmpty()) {
            // 1. Installed TV Apps
            try {
                List<HomeApps.Item> installed = host != null ? host.getAllInstalledApps() : Collections.emptyList();
                if (installed.isEmpty()) {
                    installed = loadFallbackLaunchableApps(ctx);
                }
                List<ScoredEntry<HomeApps.Item>> scoredApps = new ArrayList<>();
                for (HomeApps.Item app : installed) {
                    if (app == null || isBlank(app.label) || isBlank(app.pkg)) continue;
                    int sc = scoreSearchMatch(app.label, app.pkg, q);
                    if (sc > 0) scoredApps.add(new ScoredEntry<>(app, sc));
                }
                Collections.sort(scoredApps, (a, b) -> Integer.compare(b.score, a.score));
                for (int i = 0; i < Math.min(MAX_SEARCH_HITS_PER_GROUP, scoredApps.size()); i++) {
                    HomeApps.Item app = scoredApps.get(i).item;
                    JSONObject ao = new JSONObject();
                    ao.put("type", "app");
                    ao.put("id", app.pkg);
                    ao.put("title", app.label);
                    ao.put("subtitle", "Open App");
                    ao.put("pkg", app.pkg);
                    appsArr.put(ao);
                }
            } catch (Exception ignored) {
            }

            // 2. Settings (excluded for GUEST role per RBAC)
            if (role != RemoteAuthManager.Role.GUEST) {
                try {
                    SettingsTree.Node root = host != null ? host.getSettingsTreeRoot() : null;
                    if (root != null) {
                        List<SettingsTree.SearchMatch> hits = SettingsTree.searchNodes(root, q);
                        for (int i = 0; i < Math.min(MAX_SEARCH_HITS_PER_GROUP, hits.size()); i++) {
                            SettingsTree.SearchMatch sm = hits.get(i);
                            JSONObject so = new JSONObject();
                            so.put("type", "setting");
                            so.put("id", sm.node.id);
                            so.put("title", Ui.tr(sm.node.title));
                            so.put("subtitle", sm.breadcrumb + (isBlank(sm.node.value) ? "" : (" \u00B7 " + Ui.tr(sm.node.value))));
                            so.put("encodedPath", encodeSettingsPath(sm.pathIds));
                            so.put("rowType", sm.node.rowType == SettingsTree.RowType.TOGGLE ? "toggle" : "nav");
                            so.put("checked", sm.node.checked);
                            settingsArr.put(so);
                        }
                    }
                } catch (Exception ignored) {
                }
            }

            // 3. PC Games (when Gaming enabled and caller is HOUSEHOLD/ADMIN)
            if (role != RemoteAuthManager.Role.GUEST && FeatureTabs.isGamingEnabled(ctx)) {
                try {
                    GamingZone.LaptopStatus cached = GamingZone.getCachedLaptopStatus(ctx);
                    List<GamingZone.GameItem> games = cached != null && cached.games != null
                            ? GamingZone.filterGames(cached.games, GamingZone.getHiddenGameIds(ctx), false)
                            : Collections.emptyList();
                    List<ScoredEntry<GamingZone.GameItem>> scoredGames = new ArrayList<>();
                    for (GamingZone.GameItem g : games) {
                        if (g == null || g.hidden || "system".equalsIgnoreCase(g.category)) continue;
                        int sc = scoreSearchMatch(g.title, g.category, q);
                        if (sc > 0) scoredGames.add(new ScoredEntry<>(g, sc));
                    }
                    Collections.sort(scoredGames, (a, b) -> Integer.compare(b.score, a.score));
                    for (int i = 0; i < Math.min(4, scoredGames.size()); i++) {
                        GamingZone.GameItem g = scoredGames.get(i).item;
                        JSONObject go = new JSONObject();
                        go.put("type", "game");
                        go.put("id", g.id);
                        go.put("title", g.title);
                        go.put("subtitle", "Launch PC Game");
                        go.put("imageUrl", g.imageUrl != null ? g.imageUrl : "");
                        gamesArr.put(go);
                    }
                } catch (Exception ignored) {
                }
            }

            // 4. Smart-Home devices & routines (when Smart-Home enabled)
            if (FeatureTabs.isSmartHomeEnabled(ctx)) {
                try {
                    SmartHomeManager shm = SmartHomeManager.get(ctx);
                    JSONArray devArr = shm.toJsonArray();
                    for (int i = 0; i < devArr.length() && smartArr.length() < 4; i++) {
                        JSONObject d = devArr.optJSONObject(i);
                        if (d == null) continue;
                        String dName = d.optString("name", "");
                        String dProto = d.optString("protocol", "");
                        if (role == RemoteAuthManager.Role.GUEST && !"WIZ_LIGHT".equalsIgnoreCase(dProto)) continue;
                        if (scoreSearchMatch(dName, dProto, q) > 0) {
                            JSONObject so = new JSONObject();
                            so.put("type", "smarthome_device");
                            so.put("id", d.optString("id", ""));
                            so.put("title", dName);
                            so.put("subtitle", d.optBoolean("isOn", false) ? "On \u00B7 Tap to toggle" : "Off \u00B7 Tap to toggle");
                            so.put("isOn", d.optBoolean("isOn", false));
                            smartArr.put(so);
                        }
                    }
                    if (role != RemoteAuthManager.Role.GUEST) {
                        String[][] routines = {
                                {"movie_time", "Movie Time", "Dim warm lights + AC", "movie cinema dim lights"},
                                {"good_night", "Good Night", "All lights off", "sleep night off lights"},
                                {"all_lights_bright", "Lights 100%", "Full brightness", "bright lights full on"}
                        };
                        for (String[] r : routines) {
                            if (smartArr.length() >= 6) break;
                            if (scoreSearchMatch(r[1], r[3], q) > 0) {
                                JSONObject ro = new JSONObject();
                                ro.put("type", "smarthome_routine");
                                ro.put("id", r[0]);
                                ro.put("title", r[1]);
                                ro.put("subtitle", r[2]);
                                smartArr.put(ro);
                            }
                        }
                    }
                } catch (Exception ignored) {
                }
            }

            // 5. Shows & Movies (instant local Recs pool + optional Cinemeta Stremio lookup)
            Set<String> seenMedia = new HashSet<>();
            try {
                List<Recs.Pick> localPicks = host != null ? host.searchLocalMediaPicks(q, MAX_SEARCH_HITS_PER_GROUP) : Collections.emptyList();
                for (Recs.Pick p : localPicks) {
                    String dedupe = (p.title != null ? p.title.toLowerCase(Locale.ROOT) : "") + ":" + p.kind;
                    if (!seenMedia.add(dedupe)) continue;
                    JSONObject mo = new JSONObject();
                    mo.put("type", "media");
                    mo.put("id", !isBlank(p.imdbId) ? p.imdbId : Recs.key(p));
                    mo.put("tmdbId", p.id);
                    mo.put("imdbId", p.imdbId != null ? p.imdbId : "");
                    mo.put("kind", p.kind != null ? p.kind : "tv");
                    mo.put("title", p.title != null ? p.title : "");
                    mo.put("subtitle", ("tv".equals(p.kind) ? "Series" : "Movie")
                            + (!isBlank(extractYear(p)) ? (" \u00B7 " + extractYear(p)) : "") + " \u00B7 Open in Stremio");
                    mo.put("poster", resolveRemotePosterUrl(p.poster, p.backdrop, p.imdbId));
                    mo.put("stremioLink", resolveStremioDeepLink(p.link, p.kind, p.imdbId));
                    mediaArr.put(mo);
                }
            } catch (Exception ignored) {
            }

            if (includeRemoteMedia && q.length() >= 2 && mediaArr.length() < MAX_SEARCH_HITS_PER_GROUP) {
                try {
                    CinemetaClient cm = CinemetaClient.get(ctx);
                    for (String cmType : new String[]{"series", "movie"}) {
                        List<CinemetaClient.MediaItem> hits = cm.searchSync(q, cmType);
                        for (int i = 0; i < Math.min(4, hits.size()) && mediaArr.length() < MAX_SEARCH_HITS_PER_GROUP; i++) {
                            CinemetaClient.MediaItem item = hits.get(i);
                            String kind = "series".equals(cmType) ? "tv" : "movie";
                            String dedupe = item.name.toLowerCase(Locale.ROOT) + ":" + kind;
                            if (!seenMedia.add(dedupe)) continue;
                            JSONObject mo = new JSONObject();
                            mo.put("type", "media");
                            mo.put("id", item.imdbId);
                            mo.put("imdbId", item.imdbId);
                            mo.put("kind", kind);
                            mo.put("title", item.name);
                            mo.put("subtitle", ("series".equals(cmType) ? "Series" : "Movie")
                                    + (!isBlank(item.releaseInfo) ? (" \u00B7 " + item.releaseInfo) : "")
                                    + " \u00B7 Open in Stremio");
                            mo.put("poster", resolveRemotePosterUrl(item.posterUrl, item.backgroundUrl, item.imdbId));
                            mo.put("stremioLink", item.stremioDeepLink);
                            mediaArr.put(mo);
                        }
                    }
                } catch (Exception ignored) {
                }
            }

            // 6. YouTube quick action
            JSONObject yt = new JSONObject();
            yt.put("type", "youtube");
            yt.put("id", "youtube_query:" + q);
            yt.put("title", "YouTube: " + q);
            yt.put("subtitle", "Search videos in YouTube");
            yt.put("query", q);
            youtubeArr.put(yt);
        }

        out.put("apps", appsArr);
        out.put("media", mediaArr);
        out.put("settings", settingsArr);
        out.put("games", gamesArr);
        out.put("smarthome", smartArr);
        out.put("youtube", youtubeArr);
        out.put("geminiAvailable", GeminiClient.isConfigured(ctx));
        return out;
    }

    /**
     * Builds the Settings-only browse &amp; deep/fuzzy search payload for {@code GET /api/settings/search}.
     *
     * <p>When {@code rawQuery} is empty, preserves the exact TV Settings section structure
     * ({@code TV &amp; CONNECTIVITY}, {@code SOARTV}, {@code ACCOUNTS &amp; SYSTEM}, plus {@code GET STARTED}
     * if onboarding is incomplete) inside both {@code sections[]} and section-annotated {@code results[]}.
     */
    public static JSONObject buildSettingsSearchJson(
            RemoteControlServer.Host host,
            String rawQuery) throws JSONException {
        SettingsTree.Node root = host != null ? host.getSettingsTreeRoot() : null;
        return buildSettingsSearchJsonFromRoot(root, rawQuery);
    }

    /** Pure JVM-testable section container mirroring the TV Settings left-rail sections. */
    public static final class SettingsSectionGroup {
        public final String id;
        public final String title;
        public final List<SettingsTree.Node> items;

        public SettingsSectionGroup(String id, String title, List<SettingsTree.Node> items) {
            this.id = id != null ? id : "";
            this.title = title != null ? title : "";
            this.items = Collections.unmodifiableList(new ArrayList<>(items));
        }
    }

    /**
     * Pure JVM-testable helper: partitions top-level Settings categories into the exact section groups
     * displayed on the TV Settings rail ({@code TV & CONNECTIVITY}, {@code SOARTV}, {@code ACCOUNTS & SYSTEM},
     * plus {@code GET STARTED} when initial setup is incomplete).
     */
    public static List<SettingsSectionGroup> groupTopLevelSettingsSections(SettingsTree.Node root) {
        if (root == null) return Collections.emptyList();
        List<SettingsSectionGroup> groups = new ArrayList<>();
        String curId = "sec_general";
        String curTitle = "SETTINGS";
        List<SettingsTree.Node> curItems = null;

        for (SettingsTree.Node ch : root.children) {
            if (ch == null) continue;
            if (ch.rowType == SettingsTree.RowType.SECTION_HEADER) {
                if (curItems != null && !curItems.isEmpty()) {
                    groups.add(new SettingsSectionGroup(curId, curTitle, curItems));
                }
                curId = !isBlank(ch.id) ? ch.id : "sec_general";
                curTitle = safeUiTr(ch.title);
                curItems = new ArrayList<>();
                continue;
            }
            if (curItems == null) {
                curItems = new ArrayList<>();
            }
            curItems.add(ch);
        }
        if (curItems != null && !curItems.isEmpty()) {
            groups.add(new SettingsSectionGroup(curId, curTitle, curItems));
        }
        return groups;
    }

    /** Pure JVM-testable helper assembling grouped Settings sections and deep/fuzzy search results. */
    public static JSONObject buildSettingsSearchJsonFromRoot(
            SettingsTree.Node root,
            String rawQuery) throws JSONException {
        JSONObject out = new JSONObject();
        String q = rawQuery != null ? rawQuery.trim() : "";
        out.put("ok", true);
        out.put("query", q);
        JSONArray results = new JSONArray();
        JSONArray sections = new JSONArray();
        if (root != null) {
            List<SettingsSectionGroup> grouped = groupTopLevelSettingsSections(root);
            Map<String, String[]> topNodeSectionMap = new HashMap<>();
            for (SettingsSectionGroup grp : grouped) {
                JSONObject secObj = q.isEmpty() ? new JSONObject() : null;
                JSONArray secItems = q.isEmpty() ? new JSONArray() : null;
                if (secObj != null) {
                    secObj.put("id", grp.id);
                    secObj.put("title", grp.title);
                    secObj.put("items", secItems);
                }
                for (SettingsTree.Node ch : grp.items) {
                    topNodeSectionMap.put(ch.id, new String[]{grp.id, grp.title});
                    if (q.isEmpty()) {
                        JSONObject item = new JSONObject();
                        item.put("id", ch.id);
                        item.put("title", safeUiTr(ch.title));
                        item.put("subtitle", safeUiTr(ch.subtitle));
                        item.put("value", safeUiTr(ch.value));
                        item.put("breadcrumb", grp.title);
                        item.put("sectionId", grp.id);
                        item.put("sectionTitle", grp.title);
                        item.put("encodedPath", ch.id);
                        item.put("rowType", ch.rowType == SettingsTree.RowType.TOGGLE ? "toggle" : "nav");
                        item.put("isExternal", ch.rowType == SettingsTree.RowType.EXTERNAL);
                        item.put("hasChildren", ch.hasChildren());
                        item.put("checked", ch.checked);
                        item.put("icon", ch.icon != null ? ch.icon : "settings");
                        results.put(item);
                        secItems.put(item);
                    }
                }
                if (secObj != null && secItems.length() > 0) {
                    sections.put(secObj);
                }
            }

            if (!q.isEmpty()) {
                List<SettingsTree.SearchMatch> matches = SettingsTree.searchNodes(root, q);
                int max = Math.min(30, matches.size());
                for (int i = 0; i < max; i++) {
                    SettingsTree.SearchMatch sm = matches.get(i);
                    String topId = !sm.pathIds.isEmpty() ? sm.pathIds.get(0) : sm.node.id;
                    String[] sec = topNodeSectionMap.get(topId);
                    String secId = sec != null ? sec[0] : "";
                    String secTitle = sec != null ? sec[1] : "SETTINGS";
                    JSONObject item = new JSONObject();
                    item.put("id", sm.node.id);
                    item.put("title", safeUiTr(sm.node.title));
                    item.put("subtitle", safeUiTr(sm.node.subtitle));
                    item.put("value", safeUiTr(sm.node.value));
                    item.put("breadcrumb", sm.breadcrumb);
                    item.put("sectionId", secId);
                    item.put("sectionTitle", secTitle);
                    item.put("encodedPath", encodeSettingsPath(sm.pathIds));
                    item.put("rowType", sm.node.rowType == SettingsTree.RowType.TOGGLE ? "toggle" : "nav");
                    item.put("isExternal", sm.node.rowType == SettingsTree.RowType.EXTERNAL);
                    item.put("hasChildren", sm.node.hasChildren());
                    item.put("checked", sm.node.checked);
                    item.put("icon", sm.node.icon != null ? sm.node.icon : "settings");
                    results.put(item);
                }
            }
        }
        out.put("sections", sections);
        out.put("results", results);
        return out;
    }

    private static String safeUiTr(String text) {
        if (text == null || text.isEmpty()) return "";
        try {
            return Ui.tr(text);
        } catch (Throwable ignored) {
            return text;
        }
    }

    /**
     * Pure JVM-testable helper: orders installed TV apps identically to the TV's Apps screen
     * ({@code HomeView.rebuildAllAppsList}): deduplicates by package, excludes permanently hidden apps
     * and internal tiles, sorts visible apps by {@code customOrder} ({@code Prefs.appOrder()}), and
     * appends temporarily hidden apps at the end.
     */
    public static List<HomeApps.Item> orderAppsLikeTv(
            List<HomeApps.Item> raw,
            List<String> customOrder,
            Set<String> permHidden,
            Set<String> tempHidden) {
        if (raw == null || raw.isEmpty()) return Collections.emptyList();
        Set<String> perm = permHidden != null ? permHidden : Collections.emptySet();
        Set<String> temp = tempHidden != null ? tempHidden : Collections.emptySet();
        Set<String> seen = new HashSet<>();
        List<HomeApps.Item> visible = new ArrayList<>();
        List<HomeApps.Item> hidden = new ArrayList<>();
        for (HomeApps.Item it : raw) {
            if (it == null || isBlank(it.pkg) || it.kind == HomeApps.HIDDEN_APPS_TILE) continue;
            if (!seen.add(it.pkg)) continue;
            if (perm.contains(it.pkg)) continue;
            if (temp.contains(it.pkg) || it.isHiddenItem) {
                hidden.add(it);
            } else {
                visible.add(it);
            }
        }
        if (customOrder != null && !customOrder.isEmpty()) {
            Map<String, Integer> rank = new HashMap<>(customOrder.size() * 2);
            for (int i = 0; i < customOrder.size(); i++) {
                String p = customOrder.get(i);
                if (!isBlank(p) && !rank.containsKey(p)) rank.put(p, i);
            }
            visible.sort((a, b) -> {
                int ra = rank.containsKey(a.pkg) ? rank.get(a.pkg) : Integer.MAX_VALUE;
                int rb = rank.containsKey(b.pkg) ? rank.get(b.pkg) : Integer.MAX_VALUE;
                return Integer.compare(ra, rb);
            });
        }
        List<HomeApps.Item> ordered = new ArrayList<>(visible.size() + hidden.size());
        ordered.addAll(visible);
        ordered.addAll(hidden);
        return ordered;
    }

    /**
     * Builds the full installed TV apps catalog for {@code GET /api/apps} in exact TV Apps screen order.
     */
    public static JSONObject buildAppsCatalogJson(Context ctx, RemoteControlServer.Host host) throws JSONException {
        JSONObject out = new JSONObject();
        out.put("ok", true);
        JSONArray arr = new JSONArray();
        Set<String> shelfPkgs = new HashSet<>(HomeApps.shelfPackages(ctx));
        Set<String> hiddenPkgs = new HashSet<>(Prefs.hiddenApps());
        Set<String> permHiddenPkgs = new HashSet<>(Prefs.permHiddenApps());
        List<String> customOrder = Prefs.appOrder();

        List<HomeApps.Item> raw = new ArrayList<>();
        if (host != null) {
            raw.addAll(host.getAllInstalledApps());
        }
        if (raw.isEmpty() || !hiddenPkgs.isEmpty()) {
            raw.addAll(loadFallbackLaunchableApps(ctx));
        }
        List<HomeApps.Item> ordered = orderAppsLikeTv(raw, customOrder, permHiddenPkgs, hiddenPkgs);

        PackageManager pm = ctx != null ? ctx.getPackageManager() : null;
        for (HomeApps.Item app : ordered) {
            if (app == null || isBlank(app.pkg) || app.kind == HomeApps.HIDDEN_APPS_TILE) continue;
            JSONObject ao = new JSONObject();
            ao.put("pkg", app.pkg);
            ao.put("label", !isBlank(app.label) ? app.label : app.pkg);
            ao.put("favorite", shelfPkgs.contains(app.pkg));
            ao.put("hidden", hiddenPkgs.contains(app.pkg) || app.isHiddenItem);
            boolean canUninstall = false;
            if (pm != null) {
                try {
                    android.content.pm.ApplicationInfo ai = pm.getApplicationInfo(app.pkg, 0);
                    canUninstall = (ai.flags & android.content.pm.ApplicationInfo.FLAG_SYSTEM) == 0;
                } catch (Exception ignored) {
                }
            }
            ao.put("canUninstall", canUninstall);
            arr.put(ao);
        }
        out.put("apps", arr);
        return out;
    }

    private static List<HomeApps.Item> loadFallbackLaunchableApps(Context ctx) {
        if (ctx == null) return Collections.emptyList();
        List<HomeApps.Item> combined = new ArrayList<>();
        Set<String> seen = new HashSet<>();
        try {
            for (HomeApps.Item it : HomeApps.shelf(ctx, false)) {
                if (it != null && !isBlank(it.pkg) && seen.add(it.pkg)) combined.add(it);
            }
            for (HomeApps.Item it : HomeApps.others(ctx)) {
                if (it != null && !isBlank(it.pkg) && seen.add(it.pkg)) combined.add(it);
            }
        } catch (Throwable ignored) {
        }
        return combined;
    }

    private static final class ScoredEntry<T> {
        final T item;
        final int score;

        ScoredEntry(T item, int score) {
            this.item = item;
            this.score = score;
        }
    }

    private static String extractImdbId(String raw) {
        if (raw == null) return "";
        int idx = raw.indexOf("tt");
        if (idx < 0) return "";
        int end = idx + 2;
        while (end < raw.length() && Character.isDigit(raw.charAt(end))) end++;
        return (end - idx >= 7) ? raw.substring(idx, end) : "";
    }

    private static String extractYear(Recs.Pick p) {
        if (p == null) return "";
        String date = !isBlank(p.releaseDate) ? p.releaseDate : p.firstAirDate;
        if (date != null && date.length() >= 4) return date.substring(0, 4);
        return p.meta != null ? p.meta : "";
    }

    private static String pickFirstNonEmpty(String a, String b) {
        if (a != null && !a.trim().isEmpty()) return a.trim();
        if (b != null && !b.trim().isEmpty()) return b.trim();
        return "";
    }

    private static boolean isBlank(String s) {
        return s == null || s.trim().isEmpty();
    }
}
