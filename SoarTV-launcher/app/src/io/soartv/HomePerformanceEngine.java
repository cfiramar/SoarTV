package io.soartv;

import android.content.Context;
import android.os.StatFs;

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Unified performance, caching, and RAM-lifecycle engine for SoarTV's Home, Continue Watching, and Apps screens.
 *
 * <p><b>Why:</b> Android TV boxes vary from 2 GB 1080p streamers to 4K Google TV panels while offering gigabytes
 * of free internal flash storage. Centralizing display-matched sizing, 3-phase RAM lifecycle transitions,
 * write-once pre-baked disk caches, frame-0 Continue Watching snapshots with optimistic resume promotion,
 * 4-file split catalog serialization, and free-tier-safe idle preloading keeps UI navigation at 60fps while
 * protecting RAM during gaming/4K streaming and staying strictly inside free API quotas.
 *
 * <p>All policy and serialization methods are pure Java so they run identically on Android TV and headless JVM tests.
 */
public final class HomePerformanceEngine {

    private HomePerformanceEngine() {}

    // MARK: - 1. Constants & Policy Thresholds

    /** 24-hour full Trending / Recommended / Genre catalog auto-refresh interval. */
    public static final long CATALOG_REFRESH_INTERVAL_MS = 24L * 3600_000L;
    /** Background delay (3 minutes) before automatically escalating from WARM to DEEP_SHED. */
    public static final long DEEP_SHED_DELAY_MS = 180_000L;
    /** Optimistic local Continue Watching promotion validity window (4 hours). */
    public static final long OPTIMISTIC_WATCH_TTL_MS = 4L * 3600_000L;
    /** Minimum idle quiet time on Home before gentle idle preloading runs. */
    public static final long IDLE_MIN_QUIET_MS = 4_000L;
    /** Minimum Stremio cloud refresh interval when returning directly from Stremio. */
    public static final long STREMIO_RESUME_FROM_STREMIO_MIN_MS = 5_000L;
    /** Minimum Stremio cloud refresh interval when returning from non-Stremio apps (Settings, YouTube, etc.). */
    public static final long STREMIO_RESUME_OTHER_APP_MIN_MS = 60_000L;
    /** Minimum cooldown between LRU disk cache prunes. */
    public static final long DISK_PRUNE_COOLDOWN_MS = 180_000L;

    /** Idle pre-loader per-session bounds (free CDN images + keyless Cinemeta only). */
    public static final int MAX_IDLE_POSTERS_PER_SESSION = 180;
    public static final int MAX_IDLE_BACKDROPS_PER_SESSION = 10;
    public static final int MAX_IDLE_CINEMETA_SERIES_PER_SESSION = 8;

    /** App tile disk cache format version (bump if tile rendering layout changes). */
    public static final int APP_TILE_CACHE_VERSION = 1;

    private static final int MAGIC_PICKS_BIN = 0x53545032;      // "STP2"
    private static final int VERSION_PICKS_BIN = 1;
    private static final int MAGIC_META_BIN = 0x53544D31;       // "STM1"
    private static final int VERSION_META_BIN = 1;
    private static final int MAGIC_SIDECAR_BIN = 0x53545331;    // "STS1"
    private static final int VERSION_SIDECAR_BIN = 1;

    private static final long BYTES_MB = 1024L * 1024L;
    private static final long BYTES_GB = 1024L * 1024L * 1024L;

    /** Allowed zero-quota / static CDN hosts for Method 4C idle pre-hydration. */
    private static final String[] IDLE_ALLOWED_HOSTS = {
            "image.tmdb.org",
            "images.metahub.space",
            "live.metahub.space",
            "episodes.metahub.space",
            "v3-cinemeta.strem.io"
    };

    /** Explicitly blocked quota-sensitive or backend API hosts for Method 4C idle pre-hydration. */
    private static final String[] IDLE_BLOCKED_HOSTS = {
            "omdbapi.com",
            "mdblist.com",
            "supabase.co",
            "api.trakt.tv",
            "api.tmdb.org",
            "api.themoviedb.org",
            "generativelanguage.googleapis.com",
            "api.strem.io"
    };

    private static volatile long lastDiskPruneAtMs = 0L;
    private static final Map<String, String> LAST_WRITTEN_HASH = new java.util.concurrent.ConcurrentHashMap<>();

    // MARK: - 2. 3-Phase RAM Lifecycle & Display-Matched Sizing (Methods 1A, 3A, 3B)

    /** 3-phase RAM posture balancing 0ms Home return against low-RAM protection during streaming/gaming. */
    public enum RamPhase {
        ACTIVE_BROWSING,
        BACKGROUND_WARM,
        BACKGROUND_DEEP_SHED
    }

    /**
     * Resolves display-matched hero backdrop width: full native 4K (3840) on 4K TV windows,
     * and crisp 1080p (1920) on 1080p UI boxes (e.g. 2 GB Bedroom MECOOL). Never caps 4K TVs below 4K.
     */
    public static int resolveHeroWidth(int windowWidth) {
        return windowWidth > 1920 ? 3840 : 1920;
    }

    /** Resolves display-matched 16:9 hero backdrop height (2160 on 4K, 1080 on 1080p). */
    public static int resolveHeroHeight(int windowWidth) {
        return windowWidth > 1920 ? 2160 : 1080;
    }

    /**
     * Resolves exact native focused 2:3 poster pixel width (full 32-bit ARGB_8888, zero banding):
     * 440px on 4K windows (196 * 2.0 * 1.12 = 439px) and 220px on 1080p windows (196 * 1.0 * 1.12 = 220px).
     */
    public static int resolvePosterWidth(int windowWidth) {
        return windowWidth > 1920 ? 440 : 220;
    }

    /** Resolves exact native focused 2:3 poster pixel height (660 on 4K, 330 on 1080p). */
    public static int resolvePosterHeight(int windowWidth) {
        return windowWidth > 1920 ? 660 : 330;
    }

    /**
     * Scales the number of hot posters retained during {@link RamPhase#BACKGROUND_WARM} based on total device RAM.
     * Keeps Continue Watching + top visible rows ready in RAM while respecting 2 GB boxes.
     */
    public static int computeWarmPosterBudget(long totalRamBytes) {
        if (totalRamBytes > 0L && totalRamBytes < (long) (2.5 * BYTES_GB)) {
            return 20;
        }
        return 36;
    }

    /**
     * Computes dynamic LRU storage cap for {@code filesDir/fast_cache/} based on free storage via {@link StatFs}.
     */
    public static long computeDiskCacheByteLimit(long availableStorageBytes) {
        if (availableStorageBytes >= 2L * BYTES_GB) return 250L * BYTES_MB;
        if (availableStorageBytes >= BYTES_GB) return 120L * BYTES_MB;
        return 60L * BYTES_MB;
    }

    /**
     * Returns {@code true} only for genuine OS memory pressure levels ({@code TRIM_MEMORY_RUNNING_CRITICAL = 15},
     * {@code TRIM_MEMORY_MODERATE = 60}, {@code TRIM_MEMORY_COMPLETE = 80}), NOT routine {@code TRIM_MEMORY_UI_HIDDEN (20)}.
     */
    public static boolean shouldShedDeepForTrimLevel(int trimLevel) {
        return trimLevel == 15 || trimLevel >= 60;
    }

    /** Returns {@code true} when a full 24-hour catalog refresh is genuinely needed. */
    public static boolean shouldRefreshCatalog(
            boolean newKey,
            boolean newTrakt,
            boolean picksEmpty,
            boolean languageChanged,
            long lastListAtMs,
            long nowMs) {
        if (newKey || newTrakt || picksEmpty || languageChanged) return true;
        if (lastListAtMs <= 0L || nowMs < lastListAtMs) return true;
        return (nowMs - lastListAtMs) >= CATALOG_REFRESH_INTERVAL_MS;
    }

    /** Returns {@code true} when Stremio cloud library refresh should execute on launcher resume. */
    public static boolean shouldRefreshStremioCloudOnResume(
            boolean returningFromStremio,
            boolean coldStart,
            long lastCloudRefreshAtMs,
            long nowMs) {
        if (coldStart || lastCloudRefreshAtMs <= 0L) return true;
        long elapsed = nowMs - lastCloudRefreshAtMs;
        if (elapsed < 0L) return true;
        long threshold = returningFromStremio ? STREMIO_RESUME_FROM_STREMIO_MIN_MS : STREMIO_RESUME_OTHER_APP_MIN_MS;
        return elapsed >= threshold;
    }

    /**
     * Monotonic generation-guarded RAM lifecycle state machine preventing races between a delayed Phase-3
     * deep-shed timer and the user returning to the Home screen.
     */
    public static final class RamLifecycleController {
        private RamPhase phase = RamPhase.ACTIVE_BROWSING;
        private long generation = 1L;
        private long backgroundedAtMs = 0L;

        public synchronized RamPhase getPhase() {
            return phase;
        }

        public synchronized long getGeneration() {
            return generation;
        }

        public synchronized long onResume() {
            generation++;
            phase = RamPhase.ACTIVE_BROWSING;
            backgroundedAtMs = 0L;
            return generation;
        }

        /** Transitions to Phase 2 (BACKGROUND_WARM) and returns the token for scheduling delayed Phase 3. */
        public synchronized long onStopToWarm(long nowMs) {
            if (phase == RamPhase.BACKGROUND_DEEP_SHED) {
                return generation;
            }
            generation++;
            phase = RamPhase.BACKGROUND_WARM;
            backgroundedAtMs = nowMs;
            return generation;
        }

        /**
         * Attempts to escalate from Phase 2 to Phase 3 (BACKGROUND_DEEP_SHED) when a delayed timer fires.
         * Returns {@code false} if the user already resumed (generation changed) or deep shed already ran.
         */
        public synchronized boolean tryEscalateDelayedDeepShed(long scheduledGeneration) {
            if (scheduledGeneration != generation || phase != RamPhase.BACKGROUND_WARM) {
                return false;
            }
            phase = RamPhase.BACKGROUND_DEEP_SHED;
            return true;
        }

        /** Immediately escalates to Phase 3 (e.g. Gaming stream, Phone Mirroring, or OS TRIM_MEMORY_CRITICAL). */
        public synchronized boolean forceDeepShed() {
            if (phase == RamPhase.BACKGROUND_DEEP_SHED) return false;
            generation++;
            phase = RamPhase.BACKGROUND_DEEP_SHED;
            return true;
        }

        public synchronized long getBackgroundedAtMs() {
            return backgroundedAtMs;
        }
    }

    // MARK: - 3. Pre-Baked Write-Once Disk Cache Paths & LRU Pruner (Method 4A)

    public static File fastCacheRoot(Context c) {
        File dir = new File(c.getApplicationContext().getFilesDir(), "fast_cache");
        //noinspection ResultOfMethodCallIgnored
        dir.mkdirs();
        return dir;
    }

    public static File appsTileCacheDir(File root) {
        File dir = new File(root, "apps");
        //noinspection ResultOfMethodCallIgnored
        dir.mkdirs();
        return dir;
    }

    public static File postersCacheDir(File root) {
        File dir = new File(root, "posters");
        //noinspection ResultOfMethodCallIgnored
        dir.mkdirs();
        return dir;
    }

    public static File sidecarsCacheDir(File root) {
        File dir = new File(root, "sidecars");
        //noinspection ResultOfMethodCallIgnored
        dir.mkdirs();
        return dir;
    }

    public static File catalogCacheDir(File root) {
        File dir = new File(root, "catalog");
        //noinspection ResultOfMethodCallIgnored
        dir.mkdirs();
        return dir;
    }

    /** Collision-resistant deterministic filename token (first 16 hex chars of SHA-256). */
    public static String safeFileToken(String raw) {
        String input = raw == null ? "" : raw;
        return sha256Hex(input).substring(0, 16);
    }

    public static File appTileCacheFile(File fastRoot, String keyOrPkg, long lastUpdateTime) {
        String prefix = sanitizePrefix(keyOrPkg, 24);
        String name = "t" + APP_TILE_CACHE_VERSION + "_" + prefix + "_" + safeFileToken(keyOrPkg)
                + "_" + Math.max(0L, lastUpdateTime) + ".webp";
        return new File(appsTileCacheDir(fastRoot), name);
    }

    /** Deletes outdated cached tile files for {@code keyOrPkg} when the app updates to a new {@code lastUpdateTime}. */
    public static void cleanStaleAppTiles(File fastRoot, String keyOrPkg, File keepFile) {
        File dir = appsTileCacheDir(fastRoot);
        String matchPrefix = "t" + APP_TILE_CACHE_VERSION + "_" + sanitizePrefix(keyOrPkg, 24)
                + "_" + safeFileToken(keyOrPkg) + "_";
        File[] files = dir.listFiles((d, name) -> name.startsWith(matchPrefix));
        if (files == null) return;
        for (File f : files) {
            if (keepFile == null || !f.getName().equals(keepFile.getName())) {
                //noinspection ResultOfMethodCallIgnored
                f.delete();
            }
        }
    }

    public static File prebakedPosterFile(File fastRoot, String cacheKey, int targetW, int targetH) {
        String name = "p1_" + targetW + "x" + targetH + "_" + safeFileToken(cacheKey) + ".webp";
        return new File(postersCacheDir(fastRoot), name);
    }

    public static File backdropSidecarFile(File fastRoot, String backdropKey) {
        String name = "sc1_" + safeFileToken(backdropKey) + ".bin";
        return new File(sidecarsCacheDir(fastRoot), name);
    }

    /** Pure container for pre-baked compressed backdrop {@code frost} (192x108) and {@code glass} (480x270) blobs. */
    public static final class BackdropSidecarBlobs {
        public final byte[] frostBytes;
        public final byte[] glassBytes;

        public BackdropSidecarBlobs(byte[] frostBytes, byte[] glassBytes) {
            this.frostBytes = frostBytes;
            this.glassBytes = glassBytes;
        }
    }

    /** Atomically writes a single pre-baked backdrop sidecar file containing compressed frost & glass images. */
    public static boolean writeBackdropSidecarBlobs(File file, byte[] frostBytes, byte[] glassBytes) {
        if (file == null || frostBytes == null || frostBytes.length == 0
                || glassBytes == null || glassBytes.length == 0) {
            return false;
        }
        File parent = file.getParentFile();
        if (parent != null) {
            //noinspection ResultOfMethodCallIgnored
            parent.mkdirs();
        }
        File tmp = new File(file.getPath() + ".tmp");
        try (DataOutputStream out = new DataOutputStream(new BufferedOutputStream(new FileOutputStream(tmp)))) {
            out.writeInt(MAGIC_SIDECAR_BIN);
            out.writeInt(VERSION_SIDECAR_BIN);
            out.writeInt(frostBytes.length);
            out.write(frostBytes);
            out.writeInt(glassBytes.length);
            out.write(glassBytes);
            out.flush();
        } catch (IOException e) {
            //noinspection ResultOfMethodCallIgnored
            tmp.delete();
            return false;
        }
        return atomicReplace(tmp, file);
    }

    /** Reads pre-baked frost & glass blobs from a single sidecar file, or returns {@code null} on miss/corruption. */
    public static BackdropSidecarBlobs readBackdropSidecarBlobs(File file) {
        if (file == null || !file.exists() || file.length() < 16L) return null;
        boolean corrupt = false;
        try (DataInputStream in = new DataInputStream(new BufferedInputStream(new FileInputStream(file)))) {
            if (in.readInt() != MAGIC_SIDECAR_BIN || in.readInt() != VERSION_SIDECAR_BIN) {
                corrupt = true;
            } else {
                int frostLen = in.readInt();
                if (frostLen <= 0 || frostLen > 2 * BYTES_MB) {
                    corrupt = true;
                } else {
                    byte[] frost = new byte[frostLen];
                    in.readFully(frost);
                    int glassLen = in.readInt();
                    if (glassLen <= 0 || glassLen > 4 * BYTES_MB) {
                        corrupt = true;
                    } else {
                        byte[] glass = new byte[glassLen];
                        in.readFully(glass);
                        return new BackdropSidecarBlobs(frost, glass);
                    }
                }
            }
        } catch (IOException | RuntimeException e) {
            corrupt = true;
        }
        if (corrupt) {
            //noinspection ResultOfMethodCallIgnored
            file.delete();
        }
        return null;
    }

    /** Queries available free storage bytes on Android (returns fallback 4 GB on headless JVM tests). */
    public static long queryAvailableStorageBytes(File path) {
        if (path == null) return 4L * BYTES_GB;
        try {
            StatFs stat = new StatFs(path.getAbsolutePath());
            return stat.getAvailableBytes();
        } catch (Throwable ignored) {
            return 4L * BYTES_GB;
        }
    }

    /**
     * Prunes oldest-modified files across {@code prunableDirs} until their combined byte size fits within
     * {@code maxBytes}, never touching protected directories (such as {@code apps/} and {@code catalog/}).
     */
    public static long pruneDirectoriesToByteLimit(List<File> prunableDirs, long maxBytes) {
        if (prunableDirs == null || prunableDirs.isEmpty() || maxBytes <= 0L) return 0L;
        List<File> files = new ArrayList<>();
        long total = 0L;
        for (File dir : prunableDirs) {
            if (dir == null || !dir.isDirectory()) continue;
            File[] listed = dir.listFiles();
            if (listed == null) continue;
            for (File f : listed) {
                if (f != null && f.isFile()) {
                    files.add(f);
                    total += f.length();
                }
            }
        }
        if (total <= maxBytes) return total;
        Collections.sort(files, Comparator.comparingLong(File::lastModified));
        for (File f : files) {
            if (total <= maxBytes) break;
            long len = f.length();
            if (f.delete()) {
                total -= len;
            }
        }
        return total;
    }

    /** Cooldown-gated disk cache pruner triggered after new asset writes. */
    public static void pruneFastCacheIfDue(Context c) {
        if (c == null) return;
        long now = System.currentTimeMillis();
        if (now - lastDiskPruneAtMs < DISK_PRUNE_COOLDOWN_MS) return;
        lastDiskPruneAtMs = now;
        try {
            File root = fastCacheRoot(c);
            long avail = queryAvailableStorageBytes(root);
            long cap = computeDiskCacheByteLimit(avail);
            File legacyRecs = new File(c.getApplicationContext().getCacheDir(), "recs");
            pruneDirectoriesToByteLimit(
                    Arrays.asList(postersCacheDir(root), sidecarsCacheDir(root), legacyRecs),
                    cap);
        } catch (Throwable ignored) {
        }
    }

    // MARK: - 4. Continue Watching Disk Snapshot & Optimistic Local Promotion (Methods 2A + 2B)

    /**
     * Immutable record of the most recently launched or actively playing show/movie, enabling 0ms optimistic
     * promotion to slot #0 of Continue Watching before Android TV TvContract or Stremio cloud responds.
     */
    public static final class OptimisticWatchRecord {
        public final String pkg;
        public final String title;
        public final String imdbId;
        public final String intent;
        public final String posterUrl;
        public final String backdropUrl;
        public final boolean isSeries;
        public final int season;
        public final int episode;
        public final String episodeTitle;
        public final long positionMs;
        public final long durationMs;
        public final long timestampMs;

        public OptimisticWatchRecord(
                String pkg,
                String title,
                String imdbId,
                String intent,
                String posterUrl,
                String backdropUrl,
                boolean isSeries,
                int season,
                int episode,
                String episodeTitle,
                long positionMs,
                long durationMs,
                long timestampMs) {
            this.pkg = safeStr(pkg);
            this.title = safeStr(title);
            this.imdbId = safeStr(imdbId);
            this.intent = safeStr(intent);
            this.posterUrl = safeStr(posterUrl);
            this.backdropUrl = safeStr(backdropUrl);
            this.isSeries = isSeries;
            this.season = Math.max(0, season);
            this.episode = Math.max(0, episode);
            this.episodeTitle = safeStr(episodeTitle);
            this.positionMs = Math.max(0L, positionMs);
            this.durationMs = Math.max(0L, durationMs);
            this.timestampMs = Math.max(0L, timestampMs);
        }

        public boolean isValidMedia() {
            return !title.isEmpty() && !WatchNext.isYouTubePackage(pkg);
        }
    }

    private static volatile OptimisticWatchRecord lastOptimisticRecord = null;
    private static volatile String lastLaunchedPackage = "";

    public static void recordLaunchedPackage(String pkg) {
        lastLaunchedPackage = safeStr(pkg);
    }

    public static String getLastLaunchedPackage() {
        return lastLaunchedPackage;
    }

    public static boolean wasReturningFromStremio() {
        return WatchNext.isStremioPackage(lastLaunchedPackage);
    }

    public static void recordOptimisticWatch(OptimisticWatchRecord record) {
        if (record != null && record.isValidMedia()) {
            lastOptimisticRecord = record;
            if (!record.pkg.isEmpty()) {
                lastLaunchedPackage = record.pkg;
            }
        }
    }

    public static OptimisticWatchRecord getLastOptimisticWatch() {
        return lastOptimisticRecord;
    }

    public static void clearOptimisticWatchForTesting() {
        lastOptimisticRecord = null;
        lastLaunchedPackage = "";
    }

    /** Parses the lightweight playback fields of {@link StremioUiTracker#SNAPSHOT_FILENAME} from {@code filesDir}. */
    public static StremioUiTracker.StremioUiSnapshot readStremioUiSnapshot(File filesDir) {
        if (filesDir == null) return StremioUiTracker.StremioUiSnapshot.EMPTY;
        try {
            String json = StremioUiTracker.readSnapshotJson(filesDir);
            if (json == null || json.isEmpty()) return StremioUiTracker.StremioUiSnapshot.EMPTY;
            Map<String, Object> m = CloudVaultCrypto.JsonCodec.parseJsonObject(json);
            if (m == null || m.isEmpty()) return StremioUiTracker.StremioUiSnapshot.EMPTY;
            return new StremioUiTracker.StremioUiSnapshot(
                    CloudVaultCrypto.JsonCodec.optString(m, "mode", StremioUiTracker.MODE_IDLE),
                    CloudVaultCrypto.JsonCodec.optString(m, "title", ""),
                    CloudVaultCrypto.JsonCodec.optString(m, "episodeLabel", ""),
                    Collections.emptyList(),
                    Collections.emptyList(),
                    CloudVaultCrypto.JsonCodec.optBoolean(m, "canScrollLeft", false),
                    CloudVaultCrypto.JsonCodec.optBoolean(m, "canScrollRight", false),
                    CloudVaultCrypto.JsonCodec.optString(m, "playerTitle", ""),
                    CloudVaultCrypto.JsonCodec.optLong(m, "playerPositionMs", 0L),
                    CloudVaultCrypto.JsonCodec.optLong(m, "playerDurationMs", 0L),
                    CloudVaultCrypto.JsonCodec.optLong(m, "updatedAtMs", 0L));
        } catch (Throwable ignored) {
            return StremioUiTracker.StremioUiSnapshot.EMPTY;
        }
    }

    /**
     * Merges a launched media record with live {@link StremioUiTracker.StremioUiSnapshot} player data so
     * mid-episode progress or title changes made inside Stremio are reflected immediately at 0ms on resume.
     */
    public static OptimisticWatchRecord mergeWithLiveStremioSnapshot(
            OptimisticWatchRecord launched,
            StremioUiTracker.StremioUiSnapshot stremioSnap,
            long nowMs) {
        if (stremioSnap == null || stremioSnap.updatedAtMs <= 0L
                || (nowMs - stremioSnap.updatedAtMs) > OPTIMISTIC_WATCH_TTL_MS) {
            return launched;
        }
        String liveTitle = !safeStr(stremioSnap.playerTitle).isEmpty()
                ? stremioSnap.playerTitle.trim() : safeStr(stremioSnap.title).trim();
        String liveEp = safeStr(stremioSnap.episodeLabel).trim();
        boolean hasLivePlayback = stremioSnap.playerPositionMs > 1_000L
                || StremioUiTracker.MODE_PLAYER.equals(stremioSnap.mode);
        if (!hasLivePlayback || liveTitle.isEmpty()) {
            return launched;
        }
        int[] se = WatchNext.extractSeasonEpisode(0, 0, liveEp + " " + liveTitle, null);
        // Strip trailing " - S1E2" from playerTitle if scraped combined
        String cleanLiveTitle = liveTitle.replaceAll("(?i)\\s*[-·:]\\s*S\\d+\\s*E\\d+.*$", "").trim();
        if (cleanLiveTitle.isEmpty()) cleanLiveTitle = liveTitle;

        if (launched != null && WatchNext.normalizeTitle(launched.title).equals(WatchNext.normalizeTitle(cleanLiveTitle))) {
            int s = se[0] > 0 ? se[0] : launched.season;
            int e = se[1] > 0 ? se[1] : launched.episode;
            long pos = stremioSnap.playerPositionMs > 0L ? stremioSnap.playerPositionMs : launched.positionMs;
            long dur = stremioSnap.playerDurationMs > 0L ? stremioSnap.playerDurationMs : launched.durationMs;
            long ts = Math.max(launched.timestampMs, stremioSnap.updatedAtMs);
            return new OptimisticWatchRecord(
                    launched.pkg.isEmpty() ? Recs.STREMIO_ONE : launched.pkg,
                    launched.title,
                    launched.imdbId,
                    launched.intent,
                    launched.posterUrl,
                    launched.backdropUrl,
                    launched.isSeries || (s > 0 && e > 0),
                    s,
                    e,
                    launched.episodeTitle,
                    pos,
                    dur,
                    ts);
        }
        if (launched == null || stremioSnap.updatedAtMs >= launched.timestampMs) {
            return new OptimisticWatchRecord(
                    Recs.STREMIO_ONE,
                    cleanLiveTitle,
                    "",
                    "",
                    "",
                    "",
                    se[0] > 0 && se[1] > 0,
                    se[0],
                    se[1],
                    "",
                    stremioSnap.playerPositionMs,
                    stremioSnap.playerDurationMs,
                    stremioSnap.updatedAtMs);
        }
        return launched;
    }

    /**
     * Optimistically promotes {@code opt} to slot #0 of Continue Watching when its timestamp is fresher
     * than the currently cached entry, updating progress/episode immediately with zero network wait.
     */
    public static List<WatchNext.Item> applyOptimisticPromotion(
            List<WatchNext.Item> current,
            OptimisticWatchRecord opt,
            Set<String> hiddenKeys,
            long nowMs) {
        List<WatchNext.Item> out = current == null ? new ArrayList<>() : new ArrayList<>(current);
        if (opt == null || !opt.isValidMedia()) return out;
        if (opt.timestampMs <= 0L || (nowMs - opt.timestampMs) > OPTIMISTIC_WATCH_TTL_MS) return out;

        String optNorm = WatchNext.normalizeTitle(opt.title);
        if (hiddenKeys != null && (hiddenKeys.contains("title|" + optNorm)
                || hiddenKeys.contains(opt.pkg + "|" + optNorm))) {
            return out;
        }

        int matchIdx = -1;
        for (int i = 0; i < out.size(); i++) {
            WatchNext.Item it = out.get(i);
            if (it == null) continue;
            String itemImdb = WatchNext.extractImdbId(it);
            boolean imdbMatch = !opt.imdbId.isEmpty() && opt.imdbId.equals(itemImdb);
            boolean titleMatch = !optNorm.isEmpty() && optNorm.equals(WatchNext.normalizeTitle(it.title));
            if (imdbMatch || titleMatch) {
                matchIdx = i;
                break;
            }
        }

        if (matchIdx >= 0) {
            WatchNext.Item existing = out.get(matchIdx);
            if (opt.timestampMs <= existing.realEngaged) {
                return out;
            }
            WatchNext.Item updated = cloneWatchItem(existing);
            updated.realEngaged = opt.timestampMs;
            updated.engaged = opt.timestampMs;
            if (opt.season > 0 && opt.episode > 0) {
                boolean episodeChanged = (opt.season != updated.seasonNumber || opt.episode != updated.episodeNumber);
                updated.isSeries = true;
                updated.seasonNumber = opt.season;
                updated.episodeNumber = opt.episode;
                if (episodeChanged) {
                    updated.episodeTitle = opt.episodeTitle;
                    updated.episodeOverview = "";
                }
                updated.episode = "Continue: " + WatchNext.formatCompactSeasonEpisode(opt.season, opt.episode);
            }
            if (opt.positionMs > 0L) {
                updated.position = opt.positionMs;
                if (opt.durationMs > 0L) updated.duration = opt.durationMs;
                // If user finished >= 90% of an episode, suggest Up Next S{s}E{e+1}
                if (updated.isSeries && updated.duration > 0L
                        && updated.position >= (long) (updated.duration * 0.90f)
                        && updated.seasonNumber > 0 && updated.episodeNumber > 0) {
                    updated.episodeNumber = updated.episodeNumber + 1;
                    updated.position = 0L;
                    updated.episode = "Up next: "
                            + WatchNext.formatCompactSeasonEpisode(updated.seasonNumber, updated.episodeNumber);
                    updated.episodeTitle = "";
                    updated.episodeOverview = "";
                }
            }
            if (!opt.posterUrl.isEmpty() && (updated.resolvedPosterUrl == null || updated.resolvedPosterUrl.isEmpty())) {
                updated.resolvedPosterUrl = opt.posterUrl;
            }
            if (!opt.backdropUrl.isEmpty() && (updated.backdropUrl == null || updated.backdropUrl.isEmpty())) {
                updated.backdropUrl = opt.backdropUrl;
            }
            out.remove(matchIdx);
            out.add(0, updated);
            return out;
        }

        // Only synthesize a brand-new Continue Watching card when we have real playback or a concrete media launch intent
        if (opt.positionMs > 1_000L || !opt.intent.isEmpty() || !opt.imdbId.isEmpty()) {
            String intentUri = !opt.intent.isEmpty()
                    ? opt.intent
                    : (!opt.imdbId.isEmpty()
                    ? Recs.buildStremioDetailUri(opt.isSeries, opt.imdbId, opt.season, opt.episode, null) : "");
            String pkg = opt.pkg.isEmpty() ? Recs.STREMIO_ONE : opt.pkg;
            WatchNext.Item created = new WatchNext.Item(pkg, opt.posterUrl, opt.backdropUrl, intentUri);
            created.title = opt.title;
            created.isSeries = opt.isSeries;
            created.seasonNumber = opt.season;
            created.episodeNumber = opt.episode;
            created.episodeTitle = opt.episodeTitle;
            if (opt.isSeries && opt.season > 0 && opt.episode > 0) {
                created.episode = "Continue: " + WatchNext.formatCompactSeasonEpisode(opt.season, opt.episode);
            }
            created.position = opt.positionMs;
            created.duration = opt.durationMs;
            created.realEngaged = opt.timestampMs;
            created.engaged = opt.timestampMs;
            created.resolvedPosterUrl = opt.posterUrl;
            created.app = WatchNext.isStremioPackage(pkg) ? "Stremio" : "";
            out.add(0, created);
            if (out.size() > WatchNext.MAX) {
                out = new ArrayList<>(out.subList(0, WatchNext.MAX));
            }
        }
        return out;
    }

    private static WatchNext.Item cloneWatchItem(WatchNext.Item src) {
        WatchNext.Item copy = new WatchNext.Item(src.pkg, src.picture(), src.backdropUrl, src.intent);
        copy.title = src.title;
        copy.episode = src.episode;
        copy.app = src.app;
        copy.duration = src.duration;
        copy.position = src.position;
        copy.engaged = src.engaged;
        copy.realEngaged = src.realEngaged;
        copy.fallbackOrder = src.fallbackOrder;
        copy.isSeries = src.isSeries;
        copy.seasonNumber = src.seasonNumber;
        copy.episodeNumber = src.episodeNumber;
        copy.description = src.description == null ? "" : src.description;
        copy.episodeOverview = src.episodeOverview == null ? "" : src.episodeOverview;
        copy.episodeTitle = src.episodeTitle == null ? "" : src.episodeTitle;
        copy.resolvedPosterUrl = src.resolvedPosterUrl;
        return copy;
    }

    public static File continueWatchingSnapshotFile(File fastRoot) {
        return new File(catalogCacheDir(fastRoot), "continue_watching.json");
    }

    /** Serializes Continue Watching items into compact JSON using pure Java (headless JVM safe). */
    public static String serializeContinueWatchingJson(List<WatchNext.Item> items) {
        StringBuilder sb = new StringBuilder(2048);
        sb.append('[');
        if (items != null) {
            boolean first = true;
            for (int i = 0; i < Math.min(items.size(), WatchNext.MAX); i++) {
                WatchNext.Item it = items.get(i);
                if (it == null || safeStr(it.title).isEmpty()) continue;
                if (!first) sb.append(',');
                first = false;
                Map<String, Object> m = new LinkedHashMap<>();
                m.put("pkg", safeStr(it.pkg));
                m.put("title", safeStr(it.title));
                m.put("episode", safeStr(it.episode));
                m.put("app", safeStr(it.app));
                m.put("duration", it.duration);
                m.put("position", it.position);
                m.put("engaged", it.engaged);
                m.put("realEngaged", it.realEngaged);
                m.put("fallbackOrder", it.fallbackOrder);
                m.put("intent", safeStr(it.intent));
                m.put("isSeries", it.isSeries);
                m.put("seasonNumber", it.seasonNumber);
                m.put("episodeNumber", it.episodeNumber);
                m.put("description", safeStr(it.description));
                m.put("episodeOverview", safeStr(it.episodeOverview));
                m.put("episodeTitle", safeStr(it.episodeTitle));
                m.put("resolvedPosterUrl", safeStr(it.resolvedPosterUrl));
                m.put("picture", safeStr(it.picture()));
                m.put("backdropUrl", safeStr(it.backdropUrl));
                sb.append(CloudVaultCrypto.JsonCodec.toJsonObjectString(m));
            }
        }
        sb.append(']');
        return sb.toString();
    }

    /** Parses Continue Watching snapshot JSON back into ready-to-render {@link WatchNext.Item} objects. */
    public static List<WatchNext.Item> parseContinueWatchingJson(String json) {
        List<WatchNext.Item> out = new ArrayList<>();
        if (json == null || json.trim().isEmpty()) return out;
        try {
            List<Map<String, Object>> arr = CloudVaultCrypto.JsonCodec.parseJsonObjectArray(json);
            if (arr == null) return out;
            for (Map<String, Object> m : arr) {
                if (m == null) continue;
                String title = CloudVaultCrypto.JsonCodec.optString(m, "title", "").trim();
                String pkg = CloudVaultCrypto.JsonCodec.optString(m, "pkg", "").trim();
                if (title.isEmpty() || WatchNext.isYouTubePackage(pkg)) continue;
                String picture = CloudVaultCrypto.JsonCodec.optString(m, "picture", "");
                String backdropUrl = CloudVaultCrypto.JsonCodec.optString(m, "backdropUrl", "");
                String intent = CloudVaultCrypto.JsonCodec.optString(m, "intent", "");
                WatchNext.Item it = new WatchNext.Item(pkg, picture, backdropUrl, intent);
                it.title = title;
                String ep = CloudVaultCrypto.JsonCodec.optString(m, "episode", "");
                it.episode = ep.isEmpty() ? null : ep;
                it.app = CloudVaultCrypto.JsonCodec.optString(m, "app", "");
                it.duration = CloudVaultCrypto.JsonCodec.optLong(m, "duration", 0L);
                it.position = CloudVaultCrypto.JsonCodec.optLong(m, "position", 0L);
                it.engaged = CloudVaultCrypto.JsonCodec.optLong(m, "engaged", 0L);
                it.realEngaged = CloudVaultCrypto.JsonCodec.optLong(m, "realEngaged", 0L);
                it.fallbackOrder = CloudVaultCrypto.JsonCodec.optLong(m, "fallbackOrder", 0L);
                it.isSeries = CloudVaultCrypto.JsonCodec.optBoolean(m, "isSeries", false);
                it.seasonNumber = CloudVaultCrypto.JsonCodec.optInt(m, "seasonNumber", 0);
                it.episodeNumber = CloudVaultCrypto.JsonCodec.optInt(m, "episodeNumber", 0);
                it.description = CloudVaultCrypto.JsonCodec.optString(m, "description", "");
                it.episodeOverview = CloudVaultCrypto.JsonCodec.optString(m, "episodeOverview", "");
                it.episodeTitle = CloudVaultCrypto.JsonCodec.optString(m, "episodeTitle", "");
                String rpu = CloudVaultCrypto.JsonCodec.optString(m, "resolvedPosterUrl", "");
                it.resolvedPosterUrl = rpu.isEmpty() ? null : rpu;
                out.add(it);
                if (out.size() >= WatchNext.MAX) break;
            }
        } catch (RuntimeException ignored) {
        }
        return out;
    }

    /** Writes Continue Watching snapshot only when content changed (eliminating needless flash writes). */
    public static boolean saveContinueWatchingSnapshot(File fastRoot, List<WatchNext.Item> items) {
        if (fastRoot == null || items == null) return false;
        return writeTextIfChanged(continueWatchingSnapshotFile(fastRoot), serializeContinueWatchingJson(items));
    }

    /** Loads Continue Watching snapshot from disk in <5ms for frame-0 cold-start rendering. */
    public static List<WatchNext.Item> loadContinueWatchingSnapshot(File fastRoot) {
        if (fastRoot == null) return Collections.emptyList();
        String json = readText(continueWatchingSnapshotFile(fastRoot));
        if (json == null || json.isEmpty()) return Collections.emptyList();
        return parseContinueWatchingJson(json);
    }

    // MARK: - 5. 4-File Split Catalog Binary Cache & Permanent Metadata Archive (Method 4B)

    public static File hotCatalogFile(File fastRoot) {
        return new File(catalogCacheDir(fastRoot), "home_hot.bin");
    }

    public static File fullCatalogFile(File fastRoot) {
        return new File(catalogCacheDir(fastRoot), "catalog_full.bin");
    }

    public static File metadataArchiveFile(File fastRoot) {
        return new File(catalogCacheDir(fastRoot), "metadata_archive.bin");
    }

    public static File stremioLibraryFile(File fastRoot) {
        return new File(catalogCacheDir(fastRoot), "stremio_library.json");
    }

    /**
     * Permanent per-title metadata archive entry that survives 24h Trending/Recommended/Genre refreshes
     * so IMDb/RT/MC scores, overviews, runtimes, seasons, and clean TMDB poster paths are never re-fetched.
     */
    public static final class CatalogMetadataEntry {
        public final String archiveKey; // "tt..." or "tv:123" / "movie:456"
        public final String imdbId;
        public final String imdbScore;
        public final String rtScore;
        public final String mcScore;
        public final String overview;
        public final int runtime;
        public final String releaseDate;
        public final String firstAirDate;
        public final String lastAirDate;
        public final int seasonsCount;
        public final int airedSeasonsCount;
        public final String status;
        public final boolean hasConfirmedRenewal;
        public final String posterPath;
        public final String backdropPath;
        public final long cachedAtMs;

        public CatalogMetadataEntry(
                String archiveKey,
                String imdbId,
                String imdbScore,
                String rtScore,
                String mcScore,
                String overview,
                int runtime,
                String releaseDate,
                String firstAirDate,
                String lastAirDate,
                int seasonsCount,
                int airedSeasonsCount,
                String status,
                boolean hasConfirmedRenewal,
                String posterPath,
                String backdropPath,
                long cachedAtMs) {
            this.archiveKey = safeStr(archiveKey);
            this.imdbId = safeStr(imdbId);
            this.imdbScore = safeStr(imdbScore);
            this.rtScore = safeStr(rtScore);
            this.mcScore = safeStr(mcScore);
            this.overview = safeStr(overview);
            this.runtime = Math.max(0, runtime);
            this.releaseDate = safeStr(releaseDate);
            this.firstAirDate = safeStr(firstAirDate);
            this.lastAirDate = safeStr(lastAirDate);
            this.seasonsCount = Math.max(0, seasonsCount);
            this.airedSeasonsCount = Math.max(0, airedSeasonsCount);
            this.status = safeStr(status);
            this.hasConfirmedRenewal = hasConfirmedRenewal;
            this.posterPath = safeStr(posterPath);
            this.backdropPath = safeStr(backdropPath);
            this.cachedAtMs = Math.max(0L, cachedAtMs);
        }
    }

    /**
     * Selects the compact hot subset for instant frame-0 cold start:
     * Watch List + top {@code maxPerPrimary} Recommended/Trending + top {@code maxPerTopGenre} of EVERY
     * visible genre for both TV Shows and Movies, deduplicated while preserving insertion priority.
     * Covering every visible genre prevents lower rows (e.g. Rom-Coms, Animation) from ever booting with 1-3 items.
     */
    public static List<Recs.Pick> selectHotPicks(
            List<Recs.Pick> allPicks,
            List<String> tvGenres,
            List<String> movieGenres,
            int maxPerPrimary,
            int maxPerTopGenre) {
        if (allPicks == null || allPicks.isEmpty()) return Collections.emptyList();
        LinkedHashMap<String, Recs.Pick> hot = new LinkedHashMap<>();

        // 1. Always include all Watch List and in-progress picks
        for (Recs.Pick p : allPicks) {
            if (p == null) continue;
            if (p.onWatchlist || p.mine == 3 || p.mine == 1) {
                hot.putIfAbsent(Recs.key(p), p);
            }
        }

        // 2. Top Recommended + Trending + EVERY visible genre per sub-kind (TV + Movie)
        for (String sub : new String[] { "tv", "movie" }) {
            List<Recs.Pick> subList = new ArrayList<>();
            for (Recs.Pick p : allPicks) {
                if (p != null && sub.equals(p.kind) && !p.watched) subList.add(p);
            }
            subList.sort((a, b) -> Double.compare(b.matchScore, a.matchScore));
            for (int i = 0; i < Math.min(maxPerPrimary, subList.size()); i++) {
                hot.putIfAbsent(Recs.key(subList.get(i)), subList.get(i));
            }
            subList.sort((a, b) -> Double.compare(b.trendingScore, a.trendingScore));
            for (int i = 0; i < Math.min(maxPerPrimary, subList.size()); i++) {
                hot.putIfAbsent(Recs.key(subList.get(i)), subList.get(i));
            }
            subList.sort((a, b) -> Double.compare(b.matchScore, a.matchScore));
            List<String> topGenres = "tv".equals(sub) ? tvGenres : movieGenres;
            if (topGenres != null && maxPerTopGenre > 0) {
                for (String g : topGenres) {
                    if (g == null || g.trim().isEmpty()) continue;
                    int added = 0;
                    for (Recs.Pick p : subList) {
                        if (Recs.matchesGenre(p, g)) {
                            hot.putIfAbsent(Recs.key(p), p);
                            if (++added >= maxPerTopGenre) break;
                        }
                    }
                }
            }
        }
        return new ArrayList<>(hot.values());
    }

    /** Serializes a pick list to compact binary format (5-10x faster and ~80% less GC than org.json). */
    public static boolean writePicksBinary(File file, List<Recs.Pick> picks) {
        if (file == null || picks == null) return false;
        File parent = file.getParentFile();
        if (parent != null) {
            //noinspection ResultOfMethodCallIgnored
            parent.mkdirs();
        }
        File tmp = new File(file.getPath() + ".tmp");
        try (DataOutputStream out = new DataOutputStream(new BufferedOutputStream(new FileOutputStream(tmp), 16384))) {
            out.writeInt(MAGIC_PICKS_BIN);
            out.writeInt(VERSION_PICKS_BIN);
            out.writeInt(picks.size());
            for (Recs.Pick p : picks) {
                if (p == null) {
                    out.writeBoolean(false);
                    continue;
                }
                out.writeBoolean(true);
                out.writeInt(p.id);
                writeStr(out, p.kind);
                writeStr(out, p.title);
                writeStr(out, p.backdrop);
                writeStr(out, p.poster);
                writeStr(out, p.link);
                writeStr(out, p.meta);
                writeStr(out, p.app);
                writeStr(out, p.pkg);
                writeStr(out, p.servicePkg);
                writeStr(out, p.tag);
                out.writeInt(p.mine);
                out.writeBoolean(p.detailed);
                out.writeLong(p.engaged);
                out.writeFloat(p.progressPct);
                out.writeInt(p.progressSeason);
                out.writeInt(p.progressEpisode);
                out.writeBoolean(p.watched);
                out.writeBoolean(p.onWatchlist);
                out.writeDouble(p.rating);
                out.writeInt(p.votesCount);
                out.writeDouble(p.popularity);
                out.writeDouble(p.matchScore);
                out.writeDouble(p.trendingScore);
                out.writeBoolean(p.highQuality);
                writeStr(out, p.lang);
                out.writeBoolean(p.isAnime);
                writeStr(out, p.imdbId);
                writeStr(out, p.imdbScore);
                writeStr(out, p.rtScore);
                writeStr(out, p.mcScore);
                writeStr(out, p.overview);
                out.writeInt(p.runtime);
                writeStr(out, p.releaseDate);
                writeStr(out, p.firstAirDate);
                writeStr(out, p.lastAirDate);
                out.writeInt(p.seasonsCount);
                out.writeInt(p.airedSeasonsCount);
                writeStr(out, p.status);
                out.writeBoolean(p.hasConfirmedRenewal);
                out.writeInt(p.lazyPage);
                int gCount = p.genres == null ? 0 : p.genres.size();
                out.writeInt(gCount);
                for (int gi = 0; gi < gCount; gi++) {
                    writeStr(out, p.genres.get(gi));
                }
            }
            out.flush();
        } catch (IOException e) {
            //noinspection ResultOfMethodCallIgnored
            tmp.delete();
            return false;
        }
        return atomicReplace(tmp, file);
    }

    /** Reads a compact binary pick list written by {@link #writePicksBinary}, returning null on miss/corruption. */
    public static List<Recs.Pick> readPicksBinary(File file) {
        if (file == null || !file.exists() || file.length() < 12L) return null;
        boolean corrupt = false;
        try (DataInputStream in = new DataInputStream(new BufferedInputStream(new FileInputStream(file), 16384))) {
            if (in.readInt() != MAGIC_PICKS_BIN || in.readInt() != VERSION_PICKS_BIN) {
                corrupt = true;
            } else {
                int count = in.readInt();
                if (count < 0 || count > 20_000) {
                    corrupt = true;
                } else {
                    List<Recs.Pick> out = new ArrayList<>(count);
                    for (int i = 0; i < count; i++) {
                        if (!in.readBoolean()) continue;
                        Recs.Pick p = new Recs.Pick();
                        p.id = in.readInt();
                        p.kind = readStr(in);
                        p.title = readStr(in);
                        p.backdrop = readStr(in);
                        p.poster = readStr(in);
                        String link = readStr(in);
                        p.link = link.isEmpty() ? null : link;
                        p.meta = readStr(in);
                        String app = readStr(in);
                        p.app = app.isEmpty() ? null : app;
                        String pkg = readStr(in);
                        p.pkg = pkg.isEmpty() ? null : pkg;
                        String spkg = readStr(in);
                        p.servicePkg = spkg.isEmpty() ? null : spkg;
                        String tag = readStr(in);
                        p.tag = tag.isEmpty() ? null : WatchNext.compactEpisodeSpacing(tag);
                        p.mine = in.readInt();
                        p.detailed = in.readBoolean();
                        p.engaged = in.readLong();
                        p.progressPct = in.readFloat();
                        p.progressSeason = in.readInt();
                        p.progressEpisode = in.readInt();
                        p.watched = in.readBoolean();
                        p.onWatchlist = in.readBoolean();
                        p.rating = in.readDouble();
                        p.votesCount = in.readInt();
                        p.popularity = in.readDouble();
                        p.matchScore = in.readDouble();
                        p.trendingScore = in.readDouble();
                        p.highQuality = in.readBoolean();
                        String lang = readStr(in);
                        p.lang = lang.isEmpty() ? "en" : lang;
                        p.isAnime = in.readBoolean();
                        p.imdbId = readStr(in);
                        p.imdbScore = readStr(in);
                        p.rtScore = readStr(in);
                        p.mcScore = readStr(in);
                        p.overview = readStr(in);
                        p.runtime = in.readInt();
                        p.releaseDate = readStr(in);
                        p.firstAirDate = readStr(in);
                        p.lastAirDate = readStr(in);
                        p.seasonsCount = in.readInt();
                        p.airedSeasonsCount = in.readInt();
                        p.status = readStr(in);
                        p.hasConfirmedRenewal = in.readBoolean();
                        p.lazyPage = in.readInt();
                        int gCount = in.readInt();
                        if (gCount < 0 || gCount > 64) {
                            corrupt = true;
                            break;
                        }
                        for (int gi = 0; gi < gCount; gi++) {
                            String g = readStr(in);
                            if (!g.isEmpty() && !p.genres.contains(g)) p.genres.add(g);
                        }
                        if (p.poster != null && !p.poster.isEmpty() && !WatchNext.isCleanPosterUrl(p.poster, true)) {
                            String clean = WatchNext.sanitizePosterUrl(p.poster, !p.imdbId.isEmpty() ? p.imdbId : p.link, true);
                            p.poster = clean != null ? clean : "";
                        }
                        if (p.genres.contains("Anime")) p.isAnime = true;
                        if ("ko".equalsIgnoreCase(p.lang)) p.genres.remove("Rom-Coms");
                        out.add(p);
                    }
                    if (!corrupt) return out;
                }
            }
        } catch (IOException | RuntimeException e) {
            corrupt = true;
        }
        if (corrupt) {
            //noinspection ResultOfMethodCallIgnored
            file.delete();
        }
        return null;
    }

    /** Writes permanent metadata archive (ratings, overviews, runtimes, seasons, poster/backdrop paths). */
    public static boolean writeMetadataArchive(File file, Map<String, CatalogMetadataEntry> archive) {
        if (file == null || archive == null) return false;
        File parent = file.getParentFile();
        if (parent != null) {
            //noinspection ResultOfMethodCallIgnored
            parent.mkdirs();
        }
        File tmp = new File(file.getPath() + ".tmp");
        try (DataOutputStream out = new DataOutputStream(new BufferedOutputStream(new FileOutputStream(tmp), 16384))) {
            out.writeInt(MAGIC_META_BIN);
            out.writeInt(VERSION_META_BIN);
            // Bound archive to 4,000 most recent entries so flash stays compact forever
            List<CatalogMetadataEntry> entries = new ArrayList<>(archive.values());
            if (entries.size() > 4000) {
                entries.sort((a, b) -> Long.compare(b.cachedAtMs, a.cachedAtMs));
                entries = entries.subList(0, 4000);
            }
            out.writeInt(entries.size());
            for (CatalogMetadataEntry e : entries) {
                if (e == null || e.archiveKey.isEmpty()) {
                    out.writeBoolean(false);
                    continue;
                }
                out.writeBoolean(true);
                writeStr(out, e.archiveKey);
                writeStr(out, e.imdbId);
                writeStr(out, e.imdbScore);
                writeStr(out, e.rtScore);
                writeStr(out, e.mcScore);
                writeStr(out, e.overview);
                out.writeInt(e.runtime);
                writeStr(out, e.releaseDate);
                writeStr(out, e.firstAirDate);
                writeStr(out, e.lastAirDate);
                out.writeInt(e.seasonsCount);
                out.writeInt(e.airedSeasonsCount);
                writeStr(out, e.status);
                out.writeBoolean(e.hasConfirmedRenewal);
                writeStr(out, e.posterPath);
                writeStr(out, e.backdropPath);
                out.writeLong(e.cachedAtMs);
            }
            out.flush();
        } catch (IOException e) {
            //noinspection ResultOfMethodCallIgnored
            tmp.delete();
            return false;
        }
        return atomicReplace(tmp, file);
    }

    /** Reads permanent metadata archive from disk (never returns null; empty map on miss). */
    public static Map<String, CatalogMetadataEntry> readMetadataArchive(File file) {
        Map<String, CatalogMetadataEntry> out = new HashMap<>();
        if (file == null || !file.exists() || file.length() < 12L) return out;
        boolean corrupt = false;
        try (DataInputStream in = new DataInputStream(new BufferedInputStream(new FileInputStream(file), 16384))) {
            if (in.readInt() != MAGIC_META_BIN || in.readInt() != VERSION_META_BIN) {
                corrupt = true;
            } else {
                int count = in.readInt();
                if (count < 0 || count > 20_000) {
                    corrupt = true;
                } else {
                    for (int i = 0; i < count; i++) {
                        if (!in.readBoolean()) continue;
                        CatalogMetadataEntry e = new CatalogMetadataEntry(
                                readStr(in), readStr(in), readStr(in), readStr(in), readStr(in),
                                readStr(in), in.readInt(), readStr(in), readStr(in), readStr(in),
                                in.readInt(), in.readInt(), readStr(in), in.readBoolean(),
                                readStr(in), readStr(in), in.readLong());
                        if (!e.archiveKey.isEmpty()) {
                            out.put(e.archiveKey, e);
                        }
                        if (!e.imdbId.isEmpty()) {
                            out.putIfAbsent(e.imdbId, e);
                        }
                    }
                }
            }
        } catch (IOException | RuntimeException e) {
            corrupt = true;
        }
        if (corrupt) {
            //noinspection ResultOfMethodCallIgnored
            file.delete();
            out.clear();
        }
        return out;
    }

    /** Hydrates missing ratings/details on {@code p} from permanent {@code archive} with zero API calls. */
    public static boolean applyArchiveToPick(Recs.Pick p, Map<String, CatalogMetadataEntry> archive) {
        if (p == null || archive == null || archive.isEmpty()) return false;
        CatalogMetadataEntry e = null;
        if (p.imdbId != null && !p.imdbId.isEmpty()) e = archive.get(p.imdbId);
        if (e == null && p.id > 0) e = archive.get(Recs.key(p));
        if (e == null) return false;
        boolean applied = false;
        if ((p.imdbId == null || p.imdbId.isEmpty()) && !e.imdbId.isEmpty()) { p.imdbId = e.imdbId; applied = true; }
        if ((p.imdbScore == null || p.imdbScore.isEmpty()) && !e.imdbScore.isEmpty()) { p.imdbScore = e.imdbScore; applied = true; }
        if ((p.rtScore == null || p.rtScore.isEmpty()) && !e.rtScore.isEmpty()) { p.rtScore = e.rtScore; applied = true; }
        if ((p.mcScore == null || p.mcScore.isEmpty()) && !e.mcScore.isEmpty()) { p.mcScore = e.mcScore; applied = true; }
        if ((p.overview == null || p.overview.isEmpty()) && !e.overview.isEmpty()) { p.overview = e.overview; applied = true; }
        if (p.runtime <= 0 && e.runtime > 0) { p.runtime = e.runtime; applied = true; }
        if ((p.releaseDate == null || p.releaseDate.isEmpty()) && !e.releaseDate.isEmpty()) { p.releaseDate = e.releaseDate; applied = true; }
        if ((p.firstAirDate == null || p.firstAirDate.isEmpty()) && !e.firstAirDate.isEmpty()) { p.firstAirDate = e.firstAirDate; applied = true; }
        if ((p.lastAirDate == null || p.lastAirDate.isEmpty()) && !e.lastAirDate.isEmpty()) { p.lastAirDate = e.lastAirDate; applied = true; }
        if (p.seasonsCount <= 0 && e.seasonsCount > 0) { p.seasonsCount = e.seasonsCount; applied = true; }
        if (p.airedSeasonsCount <= 0 && e.airedSeasonsCount > 0) { p.airedSeasonsCount = e.airedSeasonsCount; applied = true; }
        if ((p.status == null || p.status.isEmpty()) && !e.status.isEmpty()) { p.status = e.status; applied = true; }
        if (!p.hasConfirmedRenewal && e.hasConfirmedRenewal) { p.hasConfirmedRenewal = true; applied = true; }
        if ((p.poster == null || p.poster.isEmpty()) && !e.posterPath.isEmpty()) { p.poster = e.posterPath; applied = true; }
        if ((p.backdrop == null || p.backdrop.isEmpty()) && !e.backdropPath.isEmpty()) { p.backdrop = e.backdropPath; applied = true; }
        return applied;
    }

    /** Records a pick's resolved ratings/details into {@code archive} so future 24h refreshes never re-fetch them. */
    public static void mergePickIntoArchive(Recs.Pick p, Map<String, CatalogMetadataEntry> archive, long nowMs) {
        if (p == null || archive == null) return;
        String key = (p.imdbId != null && p.imdbId.startsWith("tt")) ? p.imdbId : (p.id > 0 ? Recs.key(p) : "");
        if (key.isEmpty()) return;
        boolean hasUseful = (p.imdbScore != null && !p.imdbScore.isEmpty())
                || (p.rtScore != null && !p.rtScore.isEmpty())
                || (p.mcScore != null && !p.mcScore.isEmpty())
                || (p.overview != null && !p.overview.isEmpty())
                || p.runtime > 0
                || (p.poster != null && !p.poster.isEmpty());
        if (!hasUseful) return;
        CatalogMetadataEntry prev = archive.get(key);
        CatalogMetadataEntry merged = new CatalogMetadataEntry(
                key,
                firstNonEmpty(p.imdbId, prev != null ? prev.imdbId : ""),
                firstNonEmpty(p.imdbScore, prev != null ? prev.imdbScore : ""),
                firstNonEmpty(p.rtScore, prev != null ? prev.rtScore : ""),
                firstNonEmpty(p.mcScore, prev != null ? prev.mcScore : ""),
                firstNonEmpty(p.overview, prev != null ? prev.overview : ""),
                p.runtime > 0 ? p.runtime : (prev != null ? prev.runtime : 0),
                firstNonEmpty(p.releaseDate, prev != null ? prev.releaseDate : ""),
                firstNonEmpty(p.firstAirDate, prev != null ? prev.firstAirDate : ""),
                firstNonEmpty(p.lastAirDate, prev != null ? prev.lastAirDate : ""),
                p.seasonsCount > 0 ? p.seasonsCount : (prev != null ? prev.seasonsCount : 0),
                p.airedSeasonsCount > 0 ? p.airedSeasonsCount : (prev != null ? prev.airedSeasonsCount : 0),
                firstNonEmpty(p.status, prev != null ? prev.status : ""),
                p.hasConfirmedRenewal || (prev != null && prev.hasConfirmedRenewal),
                firstNonEmpty(p.poster, prev != null ? prev.posterPath : ""),
                firstNonEmpty(p.backdrop, prev != null ? prev.backdropPath : ""),
                nowMs);
        archive.put(key, merged);
        if (p.id > 0) {
            archive.put(Recs.key(p), merged);
        }
    }

    // MARK: - 6. Free-Tier-Safe Idle Pre-Loader Policy (Method 4C)

    /**
     * Hard API-quota safety gate for Method 4C idle pre-loading:
     * ONLY permits static image CDNs (TMDB images, Metahub) and keyless unlimited Cinemeta.
     * Strictly rejects all quota-capped or backend APIs (OMDb, MDBList, Supabase, Trakt, TMDB JSON, Gemini, Stremio).
     */
    public static boolean isAllowedIdleSource(String url) {
        if (url == null) return false;
        String u = url.trim().toLowerCase(Locale.ROOT);
        if (u.isEmpty()) return false;
        // Relative TMDB image path ("/abc.jpg") resolves strictly to https://image.tmdb.org/t/p/...
        if (u.startsWith("/") && !u.startsWith("//")) return true;
        if (!u.startsWith("http://") && !u.startsWith("https://")) return false;
        String host = extractHost(u);
        if (host.isEmpty()) return false;
        for (String blocked : IDLE_BLOCKED_HOSTS) {
            if (host.equals(blocked) || host.endsWith("." + blocked)) return false;
        }
        for (String allowed : IDLE_ALLOWED_HOSTS) {
            if (host.equals(allowed) || host.endsWith("." + allowed)) return true;
        }
        return false;
    }

    /**
     * Returns {@code true} only when the TV is quietly idle on Home (or active Screensaver) and no video/gaming
     * app is running in the foreground.
     */
    public static boolean canRunIdlePreloadStep(
            boolean homeActive,
            boolean screensaverActive,
            boolean backgroundPaused,
            long lastUserInteractionMs,
            long nowMs) {
        if (backgroundPaused) return false;
        if (screensaverActive) return true;
        if (!homeActive) return false;
        return lastUserInteractionMs <= 0L || (nowMs - lastUserInteractionMs) >= IDLE_MIN_QUIET_MS;
    }

    // MARK: - 7. Plain-File Hash-Gated Text I/O, FileStatCache & Helpers

    /** Functional parser interface for {@link FileStatCache} (avoids java.util.function API-level edge cases). */
    public interface SnapshotParser<T> {
        T parse(String rawUtf8);
    }

    /**
     * Thread-safe mtime+length-keyed RAM cache for cross-process snapshot JSON files polled frequently
     * by {@code GET /api/live} ({@code tv_input_field.json}, {@code tv_context.json}, {@code tv_stremio_ui.json}).
     * Eliminates repeated flash opens, byte[] allocations, and JSON parsing whenever a file has not changed.
     */
    public static final class FileStatCache<T> {
        private final int maxBytes;
        private String cachedPath = "";
        private long cachedMtime = Long.MIN_VALUE;
        private long cachedLen = -1L;
        private T cachedValue = null;

        public FileStatCache(int maxBytes) {
            this.maxBytes = Math.max(1024, maxBytes);
        }

        public synchronized void invalidate() {
            cachedPath = "";
            cachedMtime = Long.MIN_VALUE;
            cachedLen = -1L;
            cachedValue = null;
        }

        public synchronized T read(File target, SnapshotParser<T> parser, T emptyValue) {
            if (target == null || parser == null) return emptyValue;
            if (!target.exists()) {
                invalidate();
                return emptyValue;
            }
            long len = target.length();
            if (len <= 0L || len > maxBytes) {
                invalidate();
                return emptyValue;
            }
            long mtime = target.lastModified();
            String path = target.getAbsolutePath();
            if (cachedValue != null && mtime == cachedMtime && len == cachedLen && path.equals(cachedPath)) {
                return cachedValue;
            }
            try {
                byte[] buf = new byte[(int) len];
                int total = 0;
                try (FileInputStream fis = new FileInputStream(target)) {
                    int n;
                    while (total < buf.length && (n = fis.read(buf, total, buf.length - total)) > 0) {
                        total += n;
                    }
                }
                if (total <= 0) {
                    invalidate();
                    return emptyValue;
                }
                T parsed = parser.parse(new String(buf, 0, total, StandardCharsets.UTF_8));
                if (parsed == null) {
                    invalidate();
                    return emptyValue;
                }
                cachedPath = path;
                cachedMtime = mtime;
                cachedLen = len;
                cachedValue = parsed;
                return parsed;
            } catch (Throwable ignored) {
                invalidate();
                return emptyValue;
            }
        }
    }

    /** Writes UTF-8 text atomically ONLY when its SHA-256 hash differs from the last written content (zero idle flash wear). */
    public static boolean writeTextIfChanged(File file, String content) {
        if (file == null || content == null) return false;
        String path = file.getAbsolutePath();
        String hash = sha256Hex(content);
        if (file.exists() && hash.equals(LAST_WRITTEN_HASH.get(path))) {
            return false;
        }
        File parent = file.getParentFile();
        if (parent != null) {
            //noinspection ResultOfMethodCallIgnored
            parent.mkdirs();
        }
        File tmp = new File(path + ".tmp");
        try (FileOutputStream out = new FileOutputStream(tmp)) {
            out.write(content.getBytes(StandardCharsets.UTF_8));
            out.flush();
        } catch (IOException e) {
            //noinspection ResultOfMethodCallIgnored
            tmp.delete();
            return false;
        }
        if (atomicReplace(tmp, file)) {
            LAST_WRITTEN_HASH.put(path, hash);
            return true;
        }
        return false;
    }

    public static String readText(File file) {
        if (file == null || !file.exists() || file.length() <= 0L) return null;
        try (FileInputStream in = new FileInputStream(file)) {
            byte[] buf = new byte[(int) Math.min(file.length(), 8 * BYTES_MB)];
            int offset = 0;
            int n;
            while (offset < buf.length && (n = in.read(buf, offset, buf.length - offset)) > 0) {
                offset += n;
            }
            return new String(buf, 0, offset, StandardCharsets.UTF_8);
        } catch (IOException | RuntimeException e) {
            return null;
        }
    }

    private static boolean atomicReplace(File tmp, File target) {
        if (tmp.renameTo(target)) return true;
        //noinspection ResultOfMethodCallIgnored
        target.delete();
        if (tmp.renameTo(target)) return true;
        //noinspection ResultOfMethodCallIgnored
        tmp.delete();
        return false;
    }

    private static void writeStr(DataOutputStream out, String s) throws IOException {
        if (s == null || s.isEmpty()) {
            out.writeInt(0);
            return;
        }
        byte[] bytes = s.getBytes(StandardCharsets.UTF_8);
        out.writeInt(bytes.length);
        out.write(bytes);
    }

    private static String readStr(DataInputStream in) throws IOException {
        int len = in.readInt();
        if (len <= 0) return "";
        if (len > 2 * BYTES_MB) throw new IOException("corrupt string length " + len);
        byte[] bytes = new byte[len];
        in.readFully(bytes);
        return new String(bytes, StandardCharsets.UTF_8);
    }

    private static String extractHost(String lowerUrl) {
        int schemeEnd = lowerUrl.indexOf("://");
        if (schemeEnd < 0) return "";
        int start = schemeEnd + 3;
        int end = lowerUrl.length();
        for (int i = start; i < lowerUrl.length(); i++) {
            char ch = lowerUrl.charAt(i);
            if (ch == '/' || ch == '?' || ch == '#' || ch == ':') {
                end = i;
                break;
            }
        }
        int at = lowerUrl.lastIndexOf('@', end - 1);
        if (at >= start) start = at + 1;
        return start < end ? lowerUrl.substring(start, end) : "";
    }

    private static String sanitizePrefix(String raw, int maxLen) {
        if (raw == null || raw.isEmpty()) return "x";
        String clean = raw.replaceAll("[^A-Za-z0-9_-]", "_");
        return clean.length() > maxLen ? clean.substring(0, maxLen) : clean;
    }

    private static String safeStr(String s) {
        return s == null ? "" : s;
    }

    private static String firstNonEmpty(String a, String b) {
        if (a != null && !a.isEmpty()) return a;
        return b == null ? "" : b;
    }

    static String sha256Hex(String input) {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            byte[] dig = md.digest((input == null ? "" : input).getBytes(StandardCharsets.UTF_8));
            StringBuilder sb = new StringBuilder(dig.length * 2);
            for (byte b : dig) {
                sb.append(Character.forDigit((b >>> 4) & 0xF, 16));
                sb.append(Character.forDigit(b & 0xF, 16));
            }
            return sb.toString();
        } catch (Exception e) {
            return Integer.toHexString((input == null ? "" : input).hashCode()) + "0000000000000000";
        }
    }
}
