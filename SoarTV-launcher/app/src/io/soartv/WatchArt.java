package io.soartv;

import android.content.Context;
import android.content.pm.PackageManager;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.BitmapShader;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Rect;
import android.graphics.Shader;
import android.graphics.drawable.Drawable;
import android.net.Uri;
import android.os.Handler;
import android.os.Looper;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * The "Continue watching" cards' pictures, decoded in the background once, at the card's size on screen (16:9,
 * centre-cropped), and kept in memory. Supports content://, android.resource://, and http/https:// artwork URIs,
 * plus automatic TMDB / Cinemeta movie & series backdrop lookup by title when an app omits artwork. Never falls back
 * to the streaming app's icon/banner as the card image.
 */
final class WatchArt {
    /** Exact 2:3 portrait card size (500×750 high-res portrait) matching Backdrop.TALL_W × TALL_H. */
    static final int W = 500, H = 750;
    private static final int MAX_BYTES = 12 << 20;
    /** At most this many pixels decoded (~16 MB): supports native 4K card bitmaps. */
    private static final long MAX_PIXELS = 4_000_000;

    private final Context app;
    private final Runnable onLoaded;
    private final Handler main = new Handler(Looper.getMainLooper());
    /** Dedicated 4-thread daemon pool so all visible Continue Watching posters decode concurrently. */
    private static final ExecutorService IO = Executors.newFixedThreadPool(4, r -> {
        Thread t = new Thread(() -> {
            try {
                android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_BACKGROUND);
            } catch (Throwable ignored) {
            }
            r.run();
        }, "soartv-watch-art");
        t.setDaemon(true);
        return t;
    });
    private volatile boolean closed;
    private volatile int pw = 220, ph = 330;   // exact native focused card pixel size (updated by setScale)
    /** Number of consecutive failed real-art attempts before showing a temporary offline title placeholder. */
    static final int PLACEHOLDER_AFTER_FAILS = 3;
    private final Set<String> pending = new HashSet<>();
    private final Map<String, Integer> failCounts = new HashMap<>();
    private final Map<String, Long> nextRetryAt = new HashMap<>();
    private final Map<String, Bitmap> placeholders = new HashMap<>();
    private final Map<String, Integer> colors = new HashMap<>();   // each picture's colour, for the background
    private final Map<Bitmap, BitmapShader> shaders = new HashMap<>();   // for the rounded corners, made with the picture
    private final Map<Bitmap, Shader> scrimShaders = new HashMap<>();    // single-pass poster + Continue Watching dark scrim
    private long scheduledRetryAtMs = 0L;
    private final Runnable retryWake = this::onScheduledRetryWake;

    private void onScheduledRetryWake() {
        synchronized (cache) {
            scheduledRetryAtMs = 0L;
        }
        if (!closed && onLoaded != null) onLoaded.run();
    }
    private final Map<String, Bitmap> cache = new LinkedHashMap<String, Bitmap>(24, 0.75f, true) {
        @Override protected boolean removeEldestEntry(Map.Entry<String, Bitmap> eldest) {
            if (size() <= 24) return false;
            Bitmap evicted = eldest.getValue();
            shaders.remove(evicted);
            scrimShaders.remove(evicted);
            Backdrop.scheduleSafeBitmapRecycle(evicted);
            return true;
        }
    };

    /**
     * Computes exponential backoff delay (ms) before retrying a failed Continue Watching artwork fetch.
     *
     * <p><b>Why:</b> Cold TV boot or brief Wi-Fi reconnects fail for 1–3 seconds; a short backoff
     * (2s -> 5s -> 15s -> 30s -> 60s -> 5m) ensures posters self-heal rapidly instead of staying blank
     * or stuck on a placeholder for 10+ minutes.
     */
    static long retryBackoffMs(int consecutiveFailures) {
        if (consecutiveFailures <= 1) return 2_000L;
        if (consecutiveFailures == 2) return 5_000L;
        if (consecutiveFailures == 3) return 15_000L;
        if (consecutiveFailures == 4) return 30_000L;
        if (consecutiveFailures == 5) return 60_000L;
        return 5 * 60_000L;
    }

    WatchArt(Context c, Runnable onLoaded) {
        app = c.getApplicationContext();
        this.onLoaded = onLoaded;
        IO.execute(() -> {
            try {
                java.io.File dir = new java.io.File(app.getCacheDir(), "watch-art");
                java.io.File[] stale = dir.listFiles((d, name) -> name.startsWith("wa16_") || name.startsWith("wa17_"));
                for (int i = 0; stale != null && i < stale.length; i++) {
                    //noinspection ResultOfMethodCallIgnored
                    stale[i].delete();
                }
            } catch (Exception ignored) {
            }
        });
    }

    /**
     * The card's movie/series picture, looking up TMDB/Cinemeta by title if the app provided no URI or the URI failed.
     */
    Bitmap get(Uri uri, String key, String bannerKey, String pkg) {
        return get(uri, key, bannerKey, pkg, null, false, null);
    }

    Bitmap get(Uri uri, String key, String bannerKey, String pkg, String title, boolean isSeries) {
        return get(uri, key, bannerKey, pkg, title, isSeries, null);
    }

    Bitmap get(Uri uri, String key, String bannerKey, String pkg, String title, boolean isSeries, String preferredPosterUrl) {
        String effectiveKey = (key != null && !key.isEmpty()) ? key
                : (preferredPosterUrl != null && !preferredPosterUrl.isEmpty() ? preferredPosterUrl
                : (title != null && !title.isEmpty() ? ("tmdb:" + (isSeries ? "tv:" : "movie:") + title) : bannerKey));
        if (effectiveKey == null || effectiveKey.isEmpty()) return null;
        return fetch(effectiveKey, uri, pkg, title, isSeries, preferredPosterUrl);
    }

    /**
     * Immediately clears retry backoff timers for any failed or placeholder Continue Watching artwork
     * (e.g., when Wi-Fi connects, metadata resolves, or the Home screen resumes) so real posters load right away.
     */
    void retryFailedNow() {
        if (closed) return;
        boolean shouldTrigger;
        synchronized (cache) {
            shouldTrigger = !nextRetryAt.isEmpty() || !placeholders.isEmpty();
            if (shouldTrigger) {
                nextRetryAt.clear();
                for (Map.Entry<String, Integer> e : failCounts.entrySet()) {
                    if (e.getValue() > 1) e.setValue(1);
                }
                scheduledRetryAtMs = 0L;
            }
        }
        if (shouldTrigger) {
            main.removeCallbacks(retryWake);
            main.post(() -> { if (!closed) onLoaded.run(); });
        }
    }

    /**
     * Computes exact focused Continue Watching card pixel width for UI scale {@code k = windowW / 1920f}:
     * 220px on 1080p UI (k=1.0) and 440px on native 4K UI (k=2.0), fixing oversized 1000x1500 (6 MB) decodes.
     */
    static int computeCardPixelWidth(float k) {
        float safeK = (Float.isNaN(k) || k <= 0f) ? 1f : k;
        int raw = Math.round(HomeView.MEDIA_CARD_W * safeK * 1.12f);
        return Math.max(220, Math.min(W, raw));
    }

    /** Exact 2:3 Continue Watching card pixel height matching {@link #computeCardPixelWidth(float)}. */
    static int computeCardPixelHeight(float k) {
        int cw = computeCardPixelWidth(k);
        return Math.max(330, Math.min(H, Math.round(cw * 3f / 2f)));
    }

    /** The UI's scale (width / 1920): matches native 4K posters on 4K TVs (even with 1080p wm override) and 220x330 on 1080p boxes. */
    void setScale(float k) {
        int width = Math.max(computeCardPixelWidth(k), Backdrop.activePosterWidth());
        int height = Math.max(computeCardPixelHeight(k), Backdrop.activePosterHeight());
        if (width == pw && height == ph) return;
        pw = width;
        ph = height;
        synchronized (cache) {
            for (Bitmap bmp : cache.values()) {
                Backdrop.scheduleSafeBitmapRecycle(bmp);
            }
            for (Bitmap bmp : placeholders.values()) {
                Backdrop.scheduleSafeBitmapRecycle(bmp);
            }
            cache.clear();
            placeholders.clear();
            shaders.clear();
            scrimShaders.clear();
        }
    }

    /** Releases decoded Continue Watching bitmaps ONLY on Phase-3 deep shed (gaming/mirroring/critical RAM). */
    void trimForDeepShed() {
        synchronized (cache) {
            for (Bitmap bmp : cache.values()) {
                Backdrop.scheduleSafeBitmapRecycle(bmp);
            }
            for (Bitmap bmp : placeholders.values()) {
                Backdrop.scheduleSafeBitmapRecycle(bmp);
            }
            cache.clear();
            placeholders.clear();
            shaders.clear();
            scrimShaders.clear();
        }
    }

    /** The picture's shader (get's pictures only). */
    BitmapShader shader(Bitmap b) {
        synchronized (cache) {
            return shaders.get(b);
        }
    }

    /**
     * Single-pass composed shader combining the card poster with the Continue Watching bottom dark scrim
     * before rounded-corner anti-aliasing (eliminates bottom-corner white AA fringes).
     */
    Shader scrimShader(Bitmap b) {
        synchronized (cache) {
            Shader s = scrimShaders.get(b);
            return s != null ? s : shaders.get(b);
        }
    }

    /** The colour of the card's picture (or of the banner in its place), or null until it's decoded. */
    Integer color(String key, String bannerKey) {
        synchronized (cache) {
            if (key != null) {
                Integer c = colors.get(key);
                if (c != null) return c;
            }
            return colors.get(bannerKey);
        }
    }

    /** The home screen went away: nothing more is posted to it, and the pictures go. */
    void close() {
        closed = true;
        main.removeCallbacks(retryWake);
        synchronized (cache) {
            scheduledRetryAtMs = 0L;
            for (Bitmap bmp : cache.values()) {
                Backdrop.scheduleSafeBitmapRecycle(bmp);
            }
            for (Bitmap bmp : placeholders.values()) {
                Backdrop.scheduleSafeBitmapRecycle(bmp);
            }
            cache.clear();
            placeholders.clear();
            shaders.clear();
            scrimShaders.clear();
            colors.clear();
            nextRetryAt.clear();
            failCounts.clear();
        }
    }

    private void scheduleRetryLocked(long retryAtMs, long delayMs) {
        if (closed) return;
        if (scheduledRetryAtMs == 0L || retryAtMs < scheduledRetryAtMs) {
            scheduledRetryAtMs = retryAtMs;
            main.removeCallbacks(retryWake);
            main.postDelayed(retryWake, Math.max(500L, delayMs));
        }
    }

    private static BitmapShader buildBitmapShader(Bitmap b) {
        if (b == null) return null;
        BitmapShader shader = new BitmapShader(b, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP);
        if (android.os.Build.VERSION.SDK_INT >= 33) {
            shader.setFilterMode(BitmapShader.FILTER_MODE_LINEAR);
        }
        return shader;
    }

    /** Pure helper returning true when a failed artwork key is eligible for a retry attempt at {@code nowMs}. */
    static boolean shouldRetryAfterFailure(long nowMs, Long nextRetryAtMs) {
        return nextRetryAtMs == null || nowMs >= nextRetryAtMs;
    }

    /** Pure helper determining when to synthesize a temporary replaceable offline placeholder. */
    static boolean shouldCreateTemporaryPlaceholder(int consecutiveFailures, boolean alreadyHasPlaceholder, String title) {
        return consecutiveFailures >= PLACEHOLDER_AFTER_FAILS
                && !alreadyHasPlaceholder
                && title != null && !title.trim().isEmpty();
    }

    private Bitmap fetch(String key, Uri uri, String pkg, String title, boolean isSeries, String preferredPosterUrl) {
        if (closed) return null;
        final long now = System.currentTimeMillis();
        final Bitmap placeholder;
        synchronized (cache) {
            Bitmap real = cache.get(key);
            if (real != null) return real;
            placeholder = placeholders.get(key);
            if (pending.contains(key)) return placeholder;
            Long retryAt = nextRetryAt.get(key);
            if (!shouldRetryAfterFailure(now, retryAt)) {
                scheduleRetryLocked(retryAt, retryAt - now);
                return placeholder;
            }
            pending.add(key);
        }
        // Keep returning any temporary offline placeholder while the background retry runs
        IO.execute(() -> loadAndStoreArtwork(key, uri, pkg, title, isSeries, preferredPosterUrl));
        return placeholder;
    }

    private void loadAndStoreArtwork(String key, Uri uri, String pkg, String title, boolean isSeries, String preferredPosterUrl) {
        if (closed) {
            synchronized (cache) {
                pending.remove(key);
            }
            return;
        }
        boolean pendingCleared = false;
        try {
            Bitmap realBitmap = null;
            String triedPreferred = null;
            if (preferredPosterUrl != null && !preferredPosterUrl.isEmpty()
                    && WatchNext.isCleanPosterUrl(preferredPosterUrl, WatchNext.isStremioPackage(pkg))) {
                triedPreferred = preferredPosterUrl.trim();
                try {
                    realBitmap = load(Uri.parse(triedPreferred), title, isSeries, pkg);
                } catch (IOException | RuntimeException | OutOfMemoryError e) {
                    AppLog.w("continue watching preferred poster: " + e.getMessage());
                }
            }
            if (realBitmap == null && uri != null && (triedPreferred == null || !triedPreferred.equals(uri.toString()))) {
                try {
                    realBitmap = load(uri, title, isSeries, pkg);
                } catch (IOException | RuntimeException | OutOfMemoryError e) {
                    AppLog.w("continue watching picture: " + e.getMessage());
                }
            }
            if (realBitmap == null) {
                try {
                    String fromRecs = Recs.get(app).resolveWatchItemPosterUrlByMeta(
                            title, isSeries, uri != null ? uri.toString() : null);
                    if (fromRecs != null && !fromRecs.isEmpty()
                            && !fromRecs.equals(triedPreferred)
                            && (uri == null || !fromRecs.equals(uri.toString()))) {
                        realBitmap = load(Uri.parse(fromRecs), title, isSeries, pkg);
                    }
                } catch (IOException | RuntimeException | OutOfMemoryError ignored) {
                }
            }
            if (realBitmap == null && title != null && !title.isEmpty()) {
                try {
                    realBitmap = loadMediaArtByTitle(title, isSeries, pkg);
                } catch (IOException | RuntimeException | OutOfMemoryError e) {
                    AppLog.w("continue watching title art: " + e.getMessage());
                }
            }

            if (realBitmap != null) {
                Integer color = colorOf(realBitmap);
                Bitmap gpuBitmap = Backdrop.gpu(realBitmap);
                BitmapShader shader = buildBitmapShader(gpuBitmap);
                Shader composed = HomeView.createBitmapContinueScrimShader(shader, gpuBitmap.getHeight());
                synchronized (cache) {
                    pending.remove(key);
                    pendingCleared = true;
                    if (closed) {
                        Backdrop.scheduleSafeBitmapRecycle(gpuBitmap);
                        return;
                    }
                    Bitmap oldPh = placeholders.remove(key);
                    if (oldPh != null) {
                        shaders.remove(oldPh);
                        scrimShaders.remove(oldPh);
                        Backdrop.scheduleSafeBitmapRecycle(oldPh);
                    }
                    failCounts.remove(key);
                    nextRetryAt.remove(key);
                    shaders.put(gpuBitmap, shader);
                    if (composed != null) scrimShaders.put(gpuBitmap, composed);
                    cache.put(key, gpuBitmap);
                    colors.put(key, color);
                }
                main.post(() -> { if (!closed) onLoaded.run(); });
                return;
            }

            // Real poster fetch failed transiently: NEVER cache a placeholder into `cache`.
            // Schedule exponential backoff retry and only generate a temporary replaceable placeholder after repeated failures.
            int fails;
            boolean needPlaceholder;
            long doneAt = System.currentTimeMillis();
            synchronized (cache) {
                pending.remove(key);
                pendingCleared = true;
                if (closed) return;
                Integer prevFails = failCounts.get(key);
                fails = (prevFails == null ? 0 : prevFails) + 1;
                failCounts.put(key, fails);
                long delay = retryBackoffMs(fails);
                long retryAt = doneAt + delay;
                nextRetryAt.put(key, retryAt);
                scheduleRetryLocked(retryAt, delay);
                needPlaceholder = shouldCreateTemporaryPlaceholder(fails, placeholders.containsKey(key), title);
            }
            if (needPlaceholder) {
                Bitmap ph = titleCard(title, pkg);
                BitmapShader phShader = buildBitmapShader(ph);
                Shader phScrim = HomeView.createBitmapContinueScrimShader(phShader, ph.getHeight());
                synchronized (cache) {
                    if (closed || cache.containsKey(key)) {
                        Backdrop.scheduleSafeBitmapRecycle(ph);
                        return;
                    }
                    placeholders.put(key, ph);
                    shaders.put(ph, phShader);
                    if (phScrim != null) scrimShaders.put(ph, phScrim);
                }
                main.post(() -> { if (!closed) onLoaded.run(); });
            }
        } finally {
            if (!pendingCleared) {
                synchronized (cache) {
                    pending.remove(key);
                }
            }
        }
    }

    private Bitmap load(Uri uri) throws IOException {
        return load(uri, null, false, null);
    }

    private Bitmap load(Uri uri, String title, boolean isSeries, String pkg) throws IOException {
        String rawUriStr = uri.toString();
        boolean strict = WatchNext.isStremioPackage(pkg);
        if (!WatchNext.isCleanPosterUrl(rawUriStr, strict)) {
            String clean = WatchNext.sanitizePosterUrl(rawUriStr, null, strict);
            if (clean == null || clean.isEmpty()) {
                if (title != null && !title.isEmpty()) return loadMediaArtByTitle(title, isSeries, pkg);
                throw new IOException("rejected rating-badged poster");
            }
            uri = Uri.parse(clean);
            rawUriStr = clean;
        }
        // Disk-first resolution for Metahub URLs: check permanent archive + local pre-sized disk cache BEFORE any network TMDB /3/find call!
        String cacheTag = rawUriStr;
        if (rawUriStr.contains("metahub.space/poster/")) {
            String tt = WatchNext.extractImdbIdFromStrings(rawUriStr);
            if (!tt.isEmpty()) {
                cacheTag = "imdb:" + tt;
                // 1. Instant local pre-sized disk cache hit (0ms network!)
                Bitmap fromDisk = decodePrebakedDiskHit(cacheTag);
                if (fromDisk != null) return fromDisk;
                // 2. Check permanent metadata archive (0ms network!)
                String archived = Recs.get(app).lookupArchivedPosterUrl(tt);
                if (archived != null && !archived.isEmpty() && !archived.contains("metahub.space/poster/")) {
                    try {
                        Bitmap b = loadWithDiskKey(Uri.parse(archived), cacheTag, null, isSeries, pkg);
                        if (b != null) return b;
                    } catch (Exception ignored) {
                    }
                }
                // 3. Only on genuine disk + archive miss, query TMDB /3/find once and persist to archive
                String tmdbByTt = findTmdbPosterByImdbId(tt, isSeries);
                if (tmdbByTt != null && !tmdbByTt.isEmpty()) {
                    Recs.get(app).rememberArchivedPosterUrl(tt, tmdbByTt);
                    try {
                        return loadWithDiskKey(Uri.parse(tmdbByTt), cacheTag, null, isSeries, pkg);
                    } catch (Exception ignored) {
                    }
                }
            }
        }
        return loadWithDiskKey(uri, cacheTag, title, isSeries, pkg);
    }

    private Bitmap decodePrebakedDiskHit(String cacheTag) {
        if (cacheTag == null || cacheTag.isEmpty()) return null;
        try {
            java.io.File fastRoot = HomePerformanceEngine.fastCacheRoot(app);
            java.io.File f = HomePerformanceEngine.prebakedPosterFile(fastRoot, "wa18:" + cacheTag, pw, ph);
            if (!f.exists() || f.length() <= 128L) return null;
            Bitmap decoded = BitmapFactory.decodeFile(f.getPath());
            if (decoded != null && decoded.getWidth() > 0 && decoded.getHeight() > 0) {
                return decoded;
            }
            //noinspection ResultOfMethodCallIgnored
            f.delete();
        } catch (Throwable ignored) {
        }
        return null;
    }

    private Bitmap loadWithDiskKey(Uri uri, String cacheTag, String title, boolean isSeries, String pkg) throws IOException {
        Bitmap prebaked = decodePrebakedDiskHit(cacheTag);
        if (prebaked != null) return prebaked;
        byte[] data = read(uri, false);
        BitmapFactory.Options bounds = new BitmapFactory.Options();
        bounds.inJustDecodeBounds = true;
        BitmapFactory.decodeByteArray(data, 0, data.length, bounds);
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) {
            // Self-heal corrupt/truncated disk cache entry by purging it and redownloading once
            if (purgeDiskCacheForUri(uri)) {
                data = read(uri, true);
                bounds = new BitmapFactory.Options();
                bounds.inJustDecodeBounds = true;
                BitmapFactory.decodeByteArray(data, 0, data.length, bounds);
            }
            if (bounds.outWidth <= 0 || bounds.outHeight <= 0) throw new IOException("unreadable picture");
        }
        // If an external provider supplied a wide 16:9 thumbnail for a 2:3 tall card, prefer a true 2:3 portrait poster by title
        if (bounds.outWidth > bounds.outHeight * 1.12f && title != null && title.trim().length() >= 3) {
            try {
                String cleanTitle = title.replaceAll("\\s*\\(\\d{4}\\)\\s*$", "").replaceAll("\\s*-\\s*S\\d+.*$", "").trim();
                String portraitUrl = findTmdbBackdropUrl(cleanTitle, isSeries);
                if (portraitUrl == null) portraitUrl = findCinemetaBackdropUrl(cleanTitle, isSeries);
                if (portraitUrl != null && !portraitUrl.isEmpty() && !portraitUrl.equals(uri.toString())) {
                    return loadWithDiskKey(Uri.parse(portraitUrl), cacheTag, null, isSeries, pkg);
                }
            } catch (Exception ignored) {
            }
        }
        int cw = pw, ch = ph, bw = bounds.outWidth, bh = bounds.outHeight;
        BitmapFactory.Options opts = new BitmapFactory.Options();
        opts.inSampleSize = 1;
        // Halved while both sides stay at least the card's, or while it's still too many pixels (either side too big).
        for (int s = 1; bw / (s * 2) >= cw && bh / (s * 2) >= ch || (long) (bw / s) * (bh / s) > MAX_PIXELS; s *= 2) {
            opts.inSampleSize = s * 2;
        }
        Bitmap src = BitmapFactory.decodeByteArray(data, 0, data.length, opts);
        if (src == null) {
            purgeDiskCacheForUri(uri);
            throw new IOException("unreadable picture");
        }
        // Anchor at top (top = 0) when cropping vertically so top-placed poster titles are never cut off.
        int sw = src.getWidth(), sh = src.getHeight();
        Rect from = (long) sw * ch > (long) sh * cw ? new Rect((sw - sh * cw / ch) / 2, 0, (sw + sh * cw / ch) / 2, sh)
                : new Rect(0, 0, sw, Math.min(sh, sw * ch / cw));
        Bitmap out = Bitmap.createBitmap(cw, ch, Bitmap.Config.ARGB_8888);
        new Canvas(out).drawBitmap(src, from, new Rect(0, 0, cw, ch), new Paint(Paint.FILTER_BITMAP_FLAG | Paint.DITHER_FLAG));
        src.recycle();
        // Write exact-size pre-baked WebP once to filesDir/fast_cache/posters/ without blocking fsync
        writePrebakedWatchPoster(cacheTag, out);
        return out;
    }

    private void writePrebakedWatchPoster(String cacheTag, Bitmap exactCard) {
        if (cacheTag == null || cacheTag.isEmpty() || exactCard == null || exactCard.isRecycled()) return;
        try {
            java.io.File fastRoot = HomePerformanceEngine.fastCacheRoot(app);
            java.io.File target = HomePerformanceEngine.prebakedPosterFile(
                    fastRoot, "wa18:" + cacheTag, exactCard.getWidth(), exactCard.getHeight());
            if (target.exists() && target.length() > 128L) return;
            java.io.File tmp = new java.io.File(target.getPath() + ".tmp");
            try (java.io.FileOutputStream fos = new java.io.FileOutputStream(tmp)) {
                exactCard.compress(GamingZone.webpLossyFormat(), 90, fos);
                fos.flush();
            }
            if (!tmp.renameTo(target)) {
                //noinspection ResultOfMethodCallIgnored
                target.delete();
                if (!tmp.renameTo(target)) {
                    //noinspection ResultOfMethodCallIgnored
                    tmp.delete();
                }
            }
            HomePerformanceEngine.pruneFastCacheIfDue(app);
        } catch (Throwable ignored) {
        }
    }

    /**
     * One colour for the whole picture, worked out once here in the background: the average of a tiny copy, with its
     * saturation lifted (a plain average comes out greyish) and its brightness kept in the middle.
     */
    private static int colorOf(Bitmap b) {
        Bitmap tiny = Bitmap.createScaledBitmap(b, 8, 5, true);
        int[] px = new int[40];
        tiny.getPixels(px, 0, 8, 0, 0, 8, 5);
        tiny.recycle();
        long r = 0, g = 0, bl = 0;
        for (int p : px) {
            r += (p >> 16) & 255;
            g += (p >> 8) & 255;
            bl += p & 255;
        }
        float[] hsv = new float[3];
        android.graphics.Color.RGBToHSV((int) (r / 40), (int) (g / 40), (int) (bl / 40), hsv);
        hsv[1] = Math.min(1, hsv[1] * 1.5f + 0.08f);
        hsv[2] = Math.max(0.45f, Math.min(0.85f, hsv[2]));
        return android.graphics.Color.HSVToColor(hsv);
    }

    /**
     * Looks up the movie or series 2:3 portrait poster by title via TMDB (if key is present) or Cinemeta.
     *
     * <p><b>Why:</b> Never returns a synthetic {@code titleCard} here; returning {@code null} on failure
     * lets {@link #loadAndStoreArtwork} schedule automatic backoff retries so placeholders never get stuck.
     */
    private Bitmap loadMediaArtByTitle(String title, boolean isSeries, String pkg) throws IOException {
        String cleanTitle = title.replaceAll("\\s*\\(\\d{4}\\)\\s*$", "").replaceAll("\\s*-\\s*S\\d+.*$", "").trim();
        String tmdbUrl = findTmdbBackdropUrl(cleanTitle, isSeries);
        if (tmdbUrl != null && !tmdbUrl.isEmpty()) {
            try {
                Bitmap b = load(Uri.parse(tmdbUrl));
                if (b != null) return b;
            } catch (IOException | RuntimeException e) {
                AppLog.w("continue watching TMDB title poster failed: " + e.getMessage());
            }
        }
        String cinemetaUrl = findCinemetaBackdropUrl(cleanTitle, isSeries);
        if (cinemetaUrl != null && !cinemetaUrl.isEmpty() && !cinemetaUrl.equals(tmdbUrl)) {
            try {
                Bitmap b = load(Uri.parse(cinemetaUrl));
                if (b != null) return b;
            } catch (IOException | RuntimeException e) {
                AppLog.w("continue watching Cinemeta title poster failed: " + e.getMessage());
            }
        }
        return null;
    }

    private String findTmdbPosterByImdbId(String imdbId, boolean isSeries) {
        String key = Recs.key();
        if (key == null || key.isEmpty() || imdbId == null || !imdbId.startsWith("tt")) return null;
        try {
            boolean bearer = key.startsWith("eyJ");
            String url = "https://api.tmdb.org/3/find/" + java.net.URLEncoder.encode(imdbId, "UTF-8")
                    + "?external_source=imdb_id"
                    + (bearer ? "" : "&api_key=" + java.net.URLEncoder.encode(key, "UTF-8"));
            java.net.HttpURLConnection c = (java.net.HttpURLConnection) new java.net.URL(url).openConnection();
            c.setConnectTimeout(5000);
            c.setReadTimeout(5000);
            c.setRequestProperty("Accept", "application/json");
            if (bearer) c.setRequestProperty("Authorization", "Bearer " + key);
            try {
                if (c.getResponseCode() != 200) return null;
                byte[] bytes = readAll(c.getInputStream());
                org.json.JSONObject root = new org.json.JSONObject(new String(bytes, java.nio.charset.StandardCharsets.UTF_8));
                String[] buckets = isSeries ? new String[] {"tv_results", "movie_results"} : new String[] {"movie_results", "tv_results"};
                for (String bucket : buckets) {
                    org.json.JSONArray arr = root.optJSONArray(bucket);
                    for (int i = 0; arr != null && i < arr.length(); i++) {
                        String poster = arr.getJSONObject(i).optString("poster_path", "");
                        if (!poster.isEmpty() && !"null".equals(poster)) {
                            return "https://image.tmdb.org/t/p/w780" + poster;
                        }
                    }
                }
            } finally {
                c.disconnect();
            }
        } catch (Exception ignored) {
        }
        return null;
    }

    private String findTmdbBackdropUrl(String query, boolean isSeries) {
        String key = Recs.key();
        if (key == null || key.isEmpty() || query.isEmpty()) return null;
        String[] endpoints = isSeries ? new String[] {"/search/tv", "/search/multi"} : new String[] {"/search/multi"};
        for (String endpoint : endpoints) {
            String found = queryTmdbSearchPoster(key, endpoint, query);
            if (found != null && !found.isEmpty()) return found;
        }
        return null;
    }

    private String queryTmdbSearchPoster(String key, String endpoint, String query) {
        try {
            boolean bearer = key.startsWith("eyJ");
            String url = "https://api.tmdb.org/3" + endpoint + "?query="
                    + java.net.URLEncoder.encode(query, "UTF-8")
                    + "&include_adult=false"
                    + (bearer ? "" : "&api_key=" + java.net.URLEncoder.encode(key, "UTF-8"));
            java.net.HttpURLConnection c = (java.net.HttpURLConnection) new java.net.URL(url).openConnection();
            c.setConnectTimeout(6000);
            c.setReadTimeout(6000);
            c.setRequestProperty("Accept", "application/json");
            if (bearer) c.setRequestProperty("Authorization", "Bearer " + key);
            try {
                if (c.getResponseCode() != 200) return null;
                byte[] bytes = readAll(c.getInputStream());
                org.json.JSONObject root = new org.json.JSONObject(new String(bytes, java.nio.charset.StandardCharsets.UTF_8));
                org.json.JSONArray results = root.optJSONArray("results");
                if (results == null) return null;
                // Check poster_path first for portrait 2:3 composition
                for (int i = 0; i < results.length(); i++) {
                    org.json.JSONObject item = results.optJSONObject(i);
                    if (item == null) continue;
                    String poster = item.optString("poster_path", "");
                    if (!poster.isEmpty() && !"null".equals(poster)) {
                        return "https://image.tmdb.org/t/p/w780" + poster;
                    }
                }
                // Fallback to backdrop_path
                for (int i = 0; i < results.length(); i++) {
                    org.json.JSONObject item = results.optJSONObject(i);
                    if (item == null) continue;
                    String bd = item.optString("backdrop_path", "");
                    if (!bd.isEmpty() && !"null".equals(bd)) {
                        return "https://image.tmdb.org/t/p/original" + bd;
                    }
                }
            } finally {
                c.disconnect();
            }
        } catch (Exception ignored) {
        }
        return null;
    }

    private String findCinemetaBackdropUrl(String query, boolean isSeries) {
        try {
            List<CinemetaClient.MediaItem> items = CinemetaClient.get(app).searchSync(query, isSeries ? "series" : "movie");
            if (items.isEmpty()) items = CinemetaClient.get(app).searchSync(query, isSeries ? "movie" : "series");
            for (CinemetaClient.MediaItem item : items) {
                if (item.posterUrl != null && !item.posterUrl.isEmpty()) return item.posterUrl;
                if (item.backdropUrl != null && !item.backdropUrl.isEmpty()) return item.backdropUrl;
            }
        } catch (Exception ignored) {
        }
        return null;
    }

    /** Clean cinema title card when offline and no artwork URL is reachable (never uses the app's icon/banner). */
    private Bitmap titleCard(String title, String pkg) {
        int cw = pw, ch = ph;
        Bitmap out = Bitmap.createBitmap(cw, ch, Bitmap.Config.ARGB_8888);
        Canvas c = new Canvas(out);
        Paint bg = new Paint(Paint.ANTI_ALIAS_FLAG);
        int hash = (title == null ? 0 : title.hashCode());
        float hue = Math.abs(hash % 360);
        int c1 = android.graphics.Color.HSVToColor(new float[] {hue, 0.55f, 0.28f});
        int c2 = android.graphics.Color.HSVToColor(new float[] {(hue + 40) % 360, 0.65f, 0.14f});
        bg.setShader(new android.graphics.LinearGradient(0, 0, cw, ch, c1, c2, Shader.TileMode.CLAMP));
        c.drawRect(0, 0, cw, ch, bg);
        if (title != null && !title.isEmpty()) {
            Paint tp = Ui.text(Ui.displaySemibold, Math.max(20f, ch * 0.11f), 0xF2FFFFFF);
            tp.setTextAlign(Paint.Align.CENTER);
            String shown = android.text.TextUtils.ellipsize(title, new android.text.TextPaint(tp), cw * 0.84f,
                    android.text.TextUtils.TruncateAt.END).toString();
            c.drawText(shown, cw / 2f, ch / 2f + Ui.halfCap(tp), tp);
        }
        return out;
    }

    static java.io.File resolveCachedWatchArtFile(java.io.File dir, String basePrefix) {
        java.io.File webp = new java.io.File(dir, basePrefix + ".webp");
        if (webp.exists() && webp.length() > 128) return webp;
        java.io.File jpg = new java.io.File(dir, basePrefix + ".jpg");
        if (jpg.exists() && jpg.length() > 128) return jpg;
        java.io.File legacyImg = new java.io.File(dir, basePrefix + ".img");
        if (legacyImg.exists() && legacyImg.length() > 256) return legacyImg;
        return null;
    }

    private boolean purgeDiskCacheForUri(Uri uri) {
        if (uri == null) return false;
        String scheme = uri.getScheme();
        if (!"http".equalsIgnoreCase(scheme) && !"https".equalsIgnoreCase(scheme)) return false;
        java.io.File dir = new java.io.File(app.getCacheDir(), "watch-art");
        String basePrefix = "wa17_" + Integer.toHexString(uri.toString().hashCode());
        boolean deletedAny = false;
        for (String ext : new String[] {".webp", ".jpg", ".img"}) {
            java.io.File f = new java.io.File(dir, basePrefix + ext);
            if (f.exists() && f.delete()) deletedAny = true;
        }
        return deletedAny;
    }

    /** Reads content://, android.resource://, and http/https:// (with Native WebP Q86 disk cache in getCacheDir()/watch-art). */
    private byte[] read(Uri uri, boolean bypassDiskCache) throws IOException {
        String scheme = uri.getScheme();
        if ("http".equalsIgnoreCase(scheme) || "https".equalsIgnoreCase(scheme)) {
            java.io.File dir = new java.io.File(app.getCacheDir(), "watch-art");
            //noinspection ResultOfMethodCallIgnored
            dir.mkdirs();
            String basePrefix = "wa17_" + Integer.toHexString(uri.toString().hashCode());
            if (!bypassDiskCache) {
                java.io.File cached = resolveCachedWatchArtFile(dir, basePrefix);
                if (cached != null) {
                    try (java.io.FileInputStream fis = new java.io.FileInputStream(cached)) {
                        return readAll(fis);
                    }
                }
            }
            java.net.HttpURLConnection conn = (java.net.HttpURLConnection) new java.net.URL(uri.toString()).openConnection();
            conn.setConnectTimeout(8000);
            conn.setReadTimeout(12000);
            conn.setInstanceFollowRedirects(true);
            conn.setRequestProperty("User-Agent", "SoarTV/1.4");
            try {
                int code = conn.getResponseCode();
                if (code != 200) throw new IOException("HTTP " + code);
                return readAll(conn.getInputStream());
            } finally {
                conn.disconnect();
            }
        }
        try (InputStream in = app.getContentResolver().openInputStream(uri)) {
            if (in == null) throw new IOException("no picture there");
            return readAll(in);
        }
    }

    private static byte[] readAll(InputStream in) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] buffer = new byte[16384];
        int n;
        while ((n = in.read(buffer)) > 0) {
            out.write(buffer, 0, n);
            if (out.size() > MAX_BYTES) throw new IOException("picture too large");
        }
        return out.toByteArray();
    }
}
