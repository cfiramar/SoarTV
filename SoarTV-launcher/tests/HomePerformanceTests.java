package io.soartv;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Headless JVM test suite verifying the SoarTV Home, Continue Watching, and Apps Performance Overhaul:
 * - Methods 1A, 1B, 1C (3-phase RAM trim preserving #1 4K hero & hot posters, decoupled Prefs.appsVersion, VSYNC poster redraw)
 * - Methods 2A, 2B, 2C (frame-0 Continue Watching snapshot, dedicated lane, optimistic resume promotion, disk-first WatchArt)
 * - Methods 3A, 3B, 3C (display-matched lossless sizing keeping true 4K on 4K TVs, timed deep shed, Home-key pre-warm)
 * - Methods 4A, 4B, 4C (pre-baked write-once disk caches + StatFs LRU, 4-file split binary catalog + 24h cadence, free-tier-safe idle pre-loader)
 */
public final class HomePerformanceTests {
    private static int passed = 0;

    private static void assertTrue(boolean cond, String msg) {
        if (!cond) throw new AssertionError("FAIL: " + msg);
        passed++;
    }

    private static void assertEquals(Object expected, Object actual, String msg) {
        if (!java.util.Objects.equals(expected, actual)) {
            throw new AssertionError("FAIL: " + msg + " — expected <" + expected + "> but got <" + actual + ">");
        }
        passed++;
    }

    public static void main(String[] args) throws Exception {
        testDisplayMatchedLosslessSizing3A();
        testRamLifecycleAndThreePhaseTrim1A3B();
        testContinueWatchingSnapshotAndOptimisticPromotion2A2B();
        testWatchArtSizingAndDiskFirstSourceInvariants2C();
        testPrebakedDiskCacheAndStatFsLruPruner4A();
        testSplitBinaryCatalogMetadataArchiveAnd24hCadence4B();
        testFreeTierSafeIdlePreloader4C();
        testDecoupledAppsReloadAndHomeKeyPrewarm1B1C3C();
        testFullGenreRowCoveragePriorityPostersAndAsyncBaking();
        testPhase2DualTabGamingPrewarmLocalSearchAndRemoteMemo();
        testPhase3LookaheadDetailsDeferredBootEpisodesAndFileStatCache();
        System.out.println("HomePerformanceTests: ALL " + passed + " ASSERTIONS PASSED.");
    }

    private static void testDisplayMatchedLosslessSizing3A() throws Exception {
        // 4K TV ALWAYS keeps true native 3840x2160 hero backdrops (never capped at 1440p)
        assertEquals(3840, HomePerformanceEngine.resolveHeroWidth(3840), "4K window uses native 3840 hero width");
        assertEquals(2160, HomePerformanceEngine.resolveHeroHeight(3840), "4K window uses native 2160 hero height");
        assertEquals(440, HomePerformanceEngine.resolvePosterWidth(3840), "4K window uses exact 440px focused poster width");
        assertEquals(660, HomePerformanceEngine.resolvePosterHeight(3840), "4K window uses exact 660px focused poster height");

        // 1080p box (e.g. 2 GB Bedroom MECOOL) decodes crisp 1080p hero and 220x330 posters
        assertEquals(1920, HomePerformanceEngine.resolveHeroWidth(1920), "1080p window uses 1920 hero width");
        assertEquals(1080, HomePerformanceEngine.resolveHeroHeight(1920), "1080p window uses 1080 hero height");
        assertEquals(220, HomePerformanceEngine.resolvePosterWidth(1920), "1080p window uses exact 220px focused poster width");
        assertEquals(330, HomePerformanceEngine.resolvePosterHeight(1920), "1080p window uses exact 330px focused poster height");

        // Runtime Backdrop display tier upgrade detection (1080p boot -> 4K mode switch)
        Backdrop.updateDisplaySize(1920, 1080);
        assertEquals(1920, Backdrop.activeHeroWidth(), "Backdrop activeHeroWidth matches 1080p box");
        assertEquals(220, Backdrop.activePosterWidth(), "Backdrop activePosterWidth matches 1080p box");
        boolean upgraded = Backdrop.updateDisplaySize(3840, 2160);
        assertTrue(upgraded, "Upgrading window from 1920 to 3840 reports display tier upgrade");
        assertEquals(3840, Backdrop.activeHeroWidth(), "Backdrop activeHeroWidth upgrades to true 4K 3840");
        assertEquals(440, Backdrop.activePosterWidth(), "Backdrop activePosterWidth upgrades to 440");
        assertTrue(!Backdrop.updateDisplaySize(3840, 2160), "Steady 4K window does not re-trigger upgrade");

        // WatchArt exact focused card pixels (eliminates oversized 1000x1500 = 6 MB bug on 4K)
        assertEquals(220, WatchArt.computeCardPixelWidth(1.0f), "WatchArt 1080p card width is 220px");
        assertEquals(330, WatchArt.computeCardPixelHeight(1.0f), "WatchArt 1080p card height is 330px");
        assertEquals(439, WatchArt.computeCardPixelWidth(2.0f), "WatchArt 4K card width is 439px (not 1000px)");
        assertEquals(659, WatchArt.computeCardPixelHeight(2.0f), "WatchArt 4K card height is 659px (not 1500px)");

        // Verify Backdrop.updateDisplaySize(Activity, ...) inspects physical Display.Mode width so 4K TVs with 1080p wm override stay true 4K
        String bdSrc = new String(java.nio.file.Files.readAllBytes(
                new java.io.File("app/src/io/soartv/Backdrop.java").toPath()), java.nio.charset.StandardCharsets.UTF_8);
        assertTrue(bdSrc.contains("d.getMode().getPhysicalWidth()"),
                "Backdrop resolves physical 4K panel width via Display.Mode even when Android TV sets 1080p wm override");
    }

    private static void testRamLifecycleAndThreePhaseTrim1A3B() {
        HomePerformanceEngine.RamLifecycleController ctrl = new HomePerformanceEngine.RamLifecycleController();
        assertEquals(HomePerformanceEngine.RamPhase.ACTIVE_BROWSING, ctrl.getPhase(), "Starts in ACTIVE_BROWSING");

        // Phase 1 -> Phase 2 (BACKGROUND_WARM) -> delayed Phase 3 cancelled by quick user resume!
        long stopToken = ctrl.onStopToWarm(1_000L);
        assertEquals(HomePerformanceEngine.RamPhase.BACKGROUND_WARM, ctrl.getPhase(), "onStop transitions to BACKGROUND_WARM");
        ctrl.onResume();
        assertEquals(HomePerformanceEngine.RamPhase.ACTIVE_BROWSING, ctrl.getPhase(), "onResume returns to ACTIVE_BROWSING");
        assertTrue(!ctrl.tryEscalateDelayedDeepShed(stopToken),
                "Stale delayed deep-shed timer MUST NOT fire after user already resumed");
        assertEquals(HomePerformanceEngine.RamPhase.ACTIVE_BROWSING, ctrl.getPhase(), "Remains ACTIVE_BROWSING after stale timer");

        // Phase 1 -> Phase 2 -> valid 3-min delayed Phase 3 escalation
        long stopToken2 = ctrl.onStopToWarm(5_000L);
        assertTrue(ctrl.tryEscalateDelayedDeepShed(stopToken2), "Matching generation escalates to BACKGROUND_DEEP_SHED");
        assertEquals(HomePerformanceEngine.RamPhase.BACKGROUND_DEEP_SHED, ctrl.getPhase(), "Phase is BACKGROUND_DEEP_SHED");
        assertTrue(!ctrl.tryEscalateDelayedDeepShed(stopToken2), "Duplicate escalation is a no-op");

        // OS trim memory level filtering (routine UI_HIDDEN does NOT wipe warm cache)
        assertTrue(!HomePerformanceEngine.shouldShedDeepForTrimLevel(20), "TRIM_MEMORY_UI_HIDDEN (20) keeps warm cache");
        assertTrue(!HomePerformanceEngine.shouldShedDeepForTrimLevel(10), "TRIM_MEMORY_RUNNING_LOW (10) keeps warm cache");
        assertTrue(HomePerformanceEngine.shouldShedDeepForTrimLevel(15), "TRIM_MEMORY_RUNNING_CRITICAL (15) forces deep shed");
        assertTrue(HomePerformanceEngine.shouldShedDeepForTrimLevel(60), "TRIM_MEMORY_MODERATE (60) forces deep shed");
        assertTrue(HomePerformanceEngine.shouldShedDeepForTrimLevel(80), "TRIM_MEMORY_COMPLETE (80) forces deep shed");

        // Device RAM-aware warm poster budgets (2 GB Bedroom box vs >=3 GB Living Room TV)
        assertEquals(20, HomePerformanceEngine.computeWarmPosterBudget(2L * 1024 * 1024 * 1024),
                "2 GB TV retains compact 20 hot posters in BACKGROUND_WARM");
        assertEquals(36, HomePerformanceEngine.computeWarmPosterBudget(3L * 1024 * 1024 * 1024),
                "3+ GB TV retains 36 hot posters in BACKGROUND_WARM");
    }

    private static void testContinueWatchingSnapshotAndOptimisticPromotion2A2B() throws Exception {
        File tmpRoot = Files.createTempDirectory("soartv-perf-cw").toFile();
        try {
            WatchNext.Item sev = new WatchNext.Item("com.stremio.one",
                    "https://image.tmdb.org/t/p/w780/sev.jpg",
                    "https://image.tmdb.org/t/p/original/sev_bd.jpg",
                    "stremio:///detail/series/tt11280740/tt11280740:1:9");
            sev.title = "Severance";
            sev.isSeries = true;
            sev.seasonNumber = 1;
            sev.episodeNumber = 9;
            sev.episode = "Continue: S1E9";
            sev.episodeTitle = "The We We Are";
            sev.position = 12 * 60_000L;
            sev.duration = 48 * 60_000L;
            sev.realEngaged = 1_760_000_000_000L;
            sev.engaged = sev.realEngaged;

            WatchNext.Item bear = new WatchNext.Item("com.stremio.one",
                    "https://image.tmdb.org/t/p/w780/bear.jpg",
                    "https://image.tmdb.org/t/p/original/bear_bd.jpg",
                    "stremio:///detail/series/tt14452776/tt14452776:2:3");
            bear.title = "The Bear";
            bear.isSeries = true;
            bear.seasonNumber = 2;
            bear.episodeNumber = 3;
            bear.episode = "Continue: S2E3";
            bear.realEngaged = 1_760_000_050_000L;
            bear.engaged = bear.realEngaged;

            List<WatchNext.Item> initial = Arrays.asList(bear, sev);
            assertTrue(HomePerformanceEngine.saveContinueWatchingSnapshot(tmpRoot, initial),
                    "First snapshot save writes to disk");
            assertTrue(!HomePerformanceEngine.saveContinueWatchingSnapshot(tmpRoot, initial),
                    "Identical snapshot skips redundant flash write via SHA-256 hash gate");

            List<WatchNext.Item> reloaded = HomePerformanceEngine.loadContinueWatchingSnapshot(tmpRoot);
            assertEquals(2, reloaded.size(), "Reloaded snapshot preserves both Continue Watching items");
            assertEquals("The Bear", reloaded.get(0).title, "Order preserved on disk reload");
            assertEquals("The We We Are", reloaded.get(1).episodeTitle, "Episode title preserved on disk reload");
            assertEquals(12 * 60_000L, reloaded.get(1).position, "Playback position preserved on disk reload");

            // Optimistic promotion: user watches Severance and finishes 95% of S1E9 -> promotes to slot #0 as Up next S1E10!
            long nowMs = 1_760_000_200_000L;
            HomePerformanceEngine.OptimisticWatchRecord launched = new HomePerformanceEngine.OptimisticWatchRecord(
                    "com.stremio.one", "Severance", "tt11280740", sev.intent,
                    sev.picture(), sev.backdropUrl, true, 1, 9, "The We We Are",
                    12 * 60_000L, 48 * 60_000L, nowMs - 60_000L);
            StremioUiTracker.StremioUiSnapshot liveSnap = new StremioUiTracker.StremioUiSnapshot(
                    StremioUiTracker.MODE_PLAYER, "Severance", "S1E9",
                    Collections.emptyList(), Collections.emptyList(),
                    false, false, "Severance - S1E9", 46 * 60_000L, 48 * 60_000L, nowMs);
            HomePerformanceEngine.OptimisticWatchRecord mergedOpt =
                    HomePerformanceEngine.mergeWithLiveStremioSnapshot(launched, liveSnap, nowMs);
            assertEquals(46 * 60_000L, mergedOpt.positionMs, "Live Stremio player position merged into optimistic record");

            List<WatchNext.Item> promoted = HomePerformanceEngine.applyOptimisticPromotion(
                    reloaded, mergedOpt, Collections.emptySet(), nowMs);
            assertEquals("Severance", promoted.get(0).title, "Just-watched show promoted immediately to slot #0");
            assertEquals(10, promoted.get(0).episodeNumber, "Finishing >=90% of S1E9 advances optimistically to S1E10");
            assertEquals("Up next: S1E10", promoted.get(0).episode, "Up next compact S1E10 label formatted cleanly");
            assertEquals(0L, promoted.get(0).position, "Next episode resets position to 0");

            // Hidden show is NEVER resurrected by optimistic promotion
            Set<String> hidden = new HashSet<>(Collections.singletonList("title|severance"));
            List<WatchNext.Item> withHidden = HomePerformanceEngine.applyOptimisticPromotion(
                    Collections.singletonList(bear), mergedOpt, hidden, nowMs);
            assertEquals(1, withHidden.size(), "Hidden show is never re-added by optimistic promotion");
            assertEquals("The Bear", withHidden.get(0).title, "Non-hidden item remains slot #0");

            // Brand-new show started from Watch List synthesizes slot #0 immediately
            HomePerformanceEngine.OptimisticWatchRecord brandNew = new HomePerformanceEngine.OptimisticWatchRecord(
                    "com.stremio.one", "Silo", "tt14688458", "stremio:///detail/series/tt14688458/tt14688458:1:1",
                    "https://image.tmdb.org/t/p/w780/silo.jpg", "", true, 1, 1, "",
                    5 * 60_000L, 50 * 60_000L, nowMs);
            List<WatchNext.Item> withNew = HomePerformanceEngine.applyOptimisticPromotion(
                    reloaded, brandNew, Collections.emptySet(), nowMs);
            assertEquals("Silo", withNew.get(0).title, "Newly started show appears at slot #0 immediately");
            assertEquals(3, withNew.size(), "Existing items preserved below newly started show");

            // YouTube is strictly ignored
            HomePerformanceEngine.OptimisticWatchRecord yt = new HomePerformanceEngine.OptimisticWatchRecord(
                    "com.google.android.youtube.tv", "Some Video", "", "", "", "", false, 0, 0, "", 10_000L, 60_000L, nowMs);
            assertTrue(!yt.isValidMedia(), "YouTube packages are excluded from optimistic Continue Watching");
        } finally {
            deleteRecursive(tmpRoot);
        }
    }

    private static void testWatchArtSizingAndDiskFirstSourceInvariants2C() throws Exception {
        java.lang.reflect.Field watchIoField = WatchArt.class.getDeclaredField("IO");
        watchIoField.setAccessible(true);
        java.util.concurrent.ThreadPoolExecutor pool = (java.util.concurrent.ThreadPoolExecutor) watchIoField.get(null);
        assertEquals(4, pool.getCorePoolSize(), "WatchArt.IO uses 4 parallel threads for instant Continue Watching art");

        String watchArtSrc = new String(Files.readAllBytes(new File("app/src/io/soartv/WatchArt.java").toPath()),
                StandardCharsets.UTF_8);
        int diskCheckIdx = watchArtSrc.indexOf("decodePrebakedDiskHit(cacheTag)");
        int archiveIdx = watchArtSrc.indexOf("lookupArchivedPosterUrl(tt)");
        int tmdbFindIdx = watchArtSrc.indexOf("findTmdbPosterByImdbId(tt, isSeries)");
        assertTrue(diskCheckIdx > 0 && archiveIdx > diskCheckIdx && tmdbFindIdx > archiveIdx,
                "WatchArt checks pre-baked disk cache and permanent archive BEFORE calling TMDB /3/find");
        assertTrue(watchArtSrc.contains("Backdrop.gpu(realBitmap)"),
                "WatchArt uploads decoded Continue Watching posters to HARDWARE GPU memory");
        assertTrue(!watchArtSrc.substring(watchArtSrc.indexOf("writePrebakedWatchPoster"),
                watchArtSrc.indexOf("private static byte[] readAll")).contains("getFD().sync()"),
                "WatchArt pre-baked poster writer does not block display thread with fsync()");
    }

    private static void testPrebakedDiskCacheAndStatFsLruPruner4A() throws Exception {
        assertEquals(250L * 1024 * 1024, HomePerformanceEngine.computeDiskCacheByteLimit(4L * 1024 * 1024 * 1024),
                ">=2 GB free storage gets 250 MB cache cap");
        assertEquals(120L * 1024 * 1024, HomePerformanceEngine.computeDiskCacheByteLimit(1500L * 1024 * 1024),
                "1-2 GB free storage scales down to 120 MB cap");
        assertEquals(60L * 1024 * 1024, HomePerformanceEngine.computeDiskCacheByteLimit(500L * 1024 * 1024),
                "<1 GB free storage tightens to 60 MB cap");

        File tmpRoot = Files.createTempDirectory("soartv-perf-disk").toFile();
        try {
            // App tile versioning & stale cleanup
            File oldTile = HomePerformanceEngine.appTileCacheFile(tmpRoot, "com.stremio.one", 1000L);
            File newTile = HomePerformanceEngine.appTileCacheFile(tmpRoot, "com.stremio.one", 2000L);
            Files.write(oldTile.toPath(), new byte[256]);
            Files.write(newTile.toPath(), new byte[256]);
            HomePerformanceEngine.cleanStaleAppTiles(tmpRoot, "com.stremio.one", newTile);
            assertTrue(!oldTile.exists(), "Old app tile version deleted on app update");
            assertTrue(newTile.exists(), "Current app tile version preserved");

            // Pre-baked backdrop frost+glass sidecar round-trip + corruption recovery
            File sidecar = HomePerformanceEngine.backdropSidecarFile(tmpRoot, "/abc4k.jpg");
            byte[] frost = new byte[] { 1, 2, 3, 4, 5, 6 };
            byte[] glass = new byte[] { 9, 8, 7, 6, 5, 4, 3, 2 };
            assertTrue(HomePerformanceEngine.writeBackdropSidecarBlobs(sidecar, frost, glass), "Sidecar writes atomically");
            HomePerformanceEngine.BackdropSidecarBlobs loaded = HomePerformanceEngine.readBackdropSidecarBlobs(sidecar);
            assertTrue(loaded != null && Arrays.equals(frost, loaded.frostBytes) && Arrays.equals(glass, loaded.glassBytes),
                    "Sidecar frost & glass blobs round-trip byte-for-byte");

            Files.write(sidecar.toPath(), new byte[] { 0, 1, 2, 3, 4, 5, 6, 7, 8, 9, 10, 11, 12, 13, 14, 15, 16 });
            assertEquals(null, HomePerformanceEngine.readBackdropSidecarBlobs(sidecar), "Corrupt sidecar returns null");
            assertTrue(!sidecar.exists(), "Corrupt sidecar is self-healed (deleted)");

            // LRU byte-cap pruner deletes oldest poster/sidecar files while keeping apps/ untouched
            File pOld = HomePerformanceEngine.prebakedPosterFile(tmpRoot, "pk:tv:1", 440, 660);
            File pMid = HomePerformanceEngine.prebakedPosterFile(tmpRoot, "pk:tv:2", 440, 660);
            File pNew = HomePerformanceEngine.prebakedPosterFile(tmpRoot, "pk:tv:3", 440, 660);
            Files.write(pOld.toPath(), new byte[1000]);
            Files.write(pMid.toPath(), new byte[1000]);
            Files.write(pNew.toPath(), new byte[1000]);
            assertTrue(pOld.setLastModified(10_000L), "set oldest mtime");
            assertTrue(pMid.setLastModified(20_000L), "set mid mtime");
            assertTrue(pNew.setLastModified(30_000L), "set newest mtime");

            long remaining = HomePerformanceEngine.pruneDirectoriesToByteLimit(
                    Collections.singletonList(HomePerformanceEngine.postersCacheDir(tmpRoot)), 2100L);
            assertTrue(remaining <= 2100L, "Pruner enforces exact byte budget");
            assertTrue(!pOld.exists(), "Oldest poster evicted first");
            assertTrue(pMid.exists() && pNew.exists(), "Newer posters retained");
            assertTrue(newTile.exists(), "Protected apps/ directory is untouched by poster pruning");
        } finally {
            deleteRecursive(tmpRoot);
        }
    }

    private static void testSplitBinaryCatalogMetadataArchiveAnd24hCadence4B() throws Exception {
        // 24-hour refresh cadence (user preference)
        long now = 1_760_100_000_000L;
        assertEquals(24L * 3600_000L, Recs.LIST_EVERY, "Recs.LIST_EVERY is set to 24 hours");
        assertTrue(!HomePerformanceEngine.shouldRefreshCatalog(false, false, false, false, now - 3600_000L, now),
                "Catalog does NOT re-fetch after 1 hour");
        assertTrue(!HomePerformanceEngine.shouldRefreshCatalog(false, false, false, false, now - 23L * 3600_000L, now),
                "Catalog does NOT re-fetch after 23 hours");
        assertTrue(HomePerformanceEngine.shouldRefreshCatalog(false, false, false, false, now - 24L * 3600_000L, now),
                "Catalog refreshes after 24 hours");
        assertTrue(HomePerformanceEngine.shouldRefreshCatalog(false, true, false, false, now - 60_000L, now),
                "Trakt account change triggers refresh immediately");

        // Smart Stremio cloud resume gating
        assertTrue(!HomePerformanceEngine.shouldRefreshStremioCloudOnResume(false, false, now - 20_000L, now),
                "Returning from Settings/YouTube after 20s skips redundant Stremio cloud call");
        assertTrue(HomePerformanceEngine.shouldRefreshStremioCloudOnResume(true, false, now - 6_000L, now),
                "Returning directly from Stremio after 6s refreshes Stremio cloud");
        assertTrue(HomePerformanceEngine.shouldRefreshStremioCloudOnResume(false, false, now - 65_000L, now),
                "Returning from any app after >60s refreshes Stremio cloud");
        assertTrue(HomePerformanceEngine.shouldRefreshStremioCloudOnResume(false, true, now - 1_000L, now),
                "Cold start always refreshes Stremio cloud");

        // 4-file split binary picks + hot subset + permanent metadata archive round-trip
        File tmpRoot = Files.createTempDirectory("soartv-perf-cat").toFile();
        try {
            List<Recs.Pick> all = new ArrayList<>();
            for (int i = 1; i <= 60; i++) {
                Recs.Pick p = new Recs.Pick();
                p.id = i;
                p.kind = (i % 2 == 0) ? "movie" : "tv";
                p.title = "Title " + i;
                p.backdrop = "/bd" + i + ".jpg";
                p.poster = "/ps" + i + ".jpg";
                p.imdbId = String.format("tt%07d", i);
                p.imdbScore = "8.4";
                p.rtScore = "92%";
                p.mcScore = "81";
                p.overview = "Overview text for title " + i;
                p.runtime = 52;
                p.seasonsCount = 3;
                p.airedSeasonsCount = 3;
                p.rating = 7.5 + (i % 10) * 0.2;
                p.matchScore = 100.0 - i;
                p.trendingScore = 50.0 + i;
                p.onWatchlist = (i <= 5);
                p.genres.add(i % 3 == 0 ? "Drama" : "Comedy");
                all.add(p);
            }

            List<Recs.Pick> hot = HomePerformanceEngine.selectHotPicks(
                    all, Arrays.asList("Comedy", "Drama"), Arrays.asList("Comedy", "Drama"), 6, 4);
            assertTrue(hot.size() >= 10 && hot.size() < all.size(),
                    "Hot boot subset is significantly smaller than full catalog (" + hot.size() + " < " + all.size() + ")");
            Set<Integer> hotIds = new HashSet<>();
            for (Recs.Pick hp : hot) hotIds.add(hp.id);
            for (int w = 1; w <= 5; w++) {
                assertTrue(hotIds.contains(w), "All Watch List picks are guaranteed in home_hot.bin: id=" + w);
            }

            File hotFile = HomePerformanceEngine.hotCatalogFile(tmpRoot);
            File fullFile = HomePerformanceEngine.fullCatalogFile(tmpRoot);
            assertTrue(HomePerformanceEngine.writePicksBinary(hotFile, hot), "home_hot.bin writes cleanly");
            assertTrue(HomePerformanceEngine.writePicksBinary(fullFile, all), "catalog_full.bin writes cleanly");
            List<Recs.Pick> readFull = HomePerformanceEngine.readPicksBinary(fullFile);
            assertTrue(readFull != null && readFull.size() == 60, "catalog_full.bin restores all 60 picks");
            assertEquals("8.4", readFull.get(0).imdbScore, "IMDb score preserved in binary format");
            assertEquals("92%", readFull.get(0).rtScore, "RT score preserved in binary format");
            assertEquals("81", readFull.get(0).mcScore, "MC score preserved in binary format");
            assertEquals("Overview text for title 1", readFull.get(0).overview, "Overview preserved in binary format");

            // Permanent metadata archive survives fresh 24h catalog rebuilds with zero OMDb/MDBList re-fetches
            Map<String, HomePerformanceEngine.CatalogMetadataEntry> archive = new HashMap<>();
            HomePerformanceEngine.mergePickIntoArchive(all.get(0), archive, now);
            File archiveFile = HomePerformanceEngine.metadataArchiveFile(tmpRoot);
            assertTrue(HomePerformanceEngine.writeMetadataArchive(archiveFile, archive), "metadata_archive.bin writes cleanly");
            Map<String, HomePerformanceEngine.CatalogMetadataEntry> readArchive =
                    HomePerformanceEngine.readMetadataArchive(archiveFile);
            Recs.Pick freshPick = new Recs.Pick();
            freshPick.id = 1;
            freshPick.kind = "tv";
            freshPick.imdbId = "tt0000001";
            assertTrue(HomePerformanceEngine.applyArchiveToPick(freshPick, readArchive), "Archive hydrates fresh pick");
            assertEquals("8.4", freshPick.imdbScore, "Hydrated IMDb score from permanent archive");
            assertEquals("92%", freshPick.rtScore, "Hydrated RT score from permanent archive");
            assertEquals("81", freshPick.mcScore, "Hydrated MC score from permanent archive");
            assertEquals(52, freshPick.runtime, "Hydrated runtime from permanent archive");
            assertEquals("/ps1.jpg", freshPick.poster, "Hydrated poster path from permanent archive");
        } finally {
            deleteRecursive(tmpRoot);
        }
    }

    private static void testFreeTierSafeIdlePreloader4C() {
        // Hard allowlist: ONLY static image CDNs & keyless Cinemeta
        assertTrue(HomePerformanceEngine.isAllowedIdleSource("/abc123.jpg"), "Relative TMDB image path allowed");
        assertTrue(HomePerformanceEngine.isAllowedIdleSource("https://image.tmdb.org/t/p/original/hero.jpg"), "TMDB image CDN allowed");
        assertTrue(HomePerformanceEngine.isAllowedIdleSource("https://images.metahub.space/poster/large/tt11280740/img"), "Metahub image CDN allowed");
        assertTrue(HomePerformanceEngine.isAllowedIdleSource("https://v3-cinemeta.strem.io/meta/series/tt11280740.json"), "Free keyless Cinemeta allowed");

        // Hard blocklist: NEVER call quota-capped or cloud APIs during idle preloading
        assertTrue(!HomePerformanceEngine.isAllowedIdleSource("https://www.omdbapi.com/?i=tt11280740&apikey=x"), "OMDb STRICTLY blocked");
        assertTrue(!HomePerformanceEngine.isAllowedIdleSource("https://api.mdblist.com/imdb/tt11280740"), "MDBList STRICTLY blocked");
        assertTrue(!HomePerformanceEngine.isAllowedIdleSource("https://demo.supabase.co/rest/v1/watchlist_items"), "Supabase STRICTLY blocked");
        assertTrue(!HomePerformanceEngine.isAllowedIdleSource("https://api.trakt.tv/sync/watchlist"), "Trakt STRICTLY blocked");
        assertTrue(!HomePerformanceEngine.isAllowedIdleSource("https://api.tmdb.org/3/discover/tv"), "TMDB JSON API STRICTLY blocked");
        assertTrue(!HomePerformanceEngine.isAllowedIdleSource("https://generativelanguage.googleapis.com/v1beta/models"), "Gemini STRICTLY blocked");
        assertTrue(!HomePerformanceEngine.isAllowedIdleSource("https://api.strem.io/api/datastoreGet"), "Stremio API STRICTLY blocked");

        // Quiet idle timing gate
        long now = 100_000L;
        assertTrue(!HomePerformanceEngine.canRunIdlePreloadStep(true, false, true, 0L, now),
                "Blocked whenever backgroundActivityPaused is true");
        assertTrue(!HomePerformanceEngine.canRunIdlePreloadStep(true, false, false, now - 2_000L, now),
                "Yields while user touched remote < 4s ago");
        assertTrue(HomePerformanceEngine.canRunIdlePreloadStep(true, false, false, now - 4_500L, now),
                "Runs on Home after >= 4s quiet idle");
        assertTrue(HomePerformanceEngine.canRunIdlePreloadStep(false, true, false, now - 100L, now),
                "Runs gently during active Screensaver");
    }

    private static void testDecoupledAppsReloadAndHomeKeyPrewarm1B1C3C() throws Exception {
        String homeViewSrc = new String(Files.readAllBytes(new File("app/src/io/soartv/HomeView.java").toPath()),
                StandardCharsets.UTF_8);
        assertTrue(homeViewSrc.contains("Prefs.appsVersion != appsVersion"),
                "Method 1B: HomeView.reload() decouples PackageManager scans from global Prefs.version");
        assertTrue(homeViewSrc.contains("CONTINUE_LOADER"),
                "Method 2A: HomeView uses dedicated CONTINUE_LOADER lane separate from Apps LOADER");
        assertTrue(homeViewSrc.contains("buildHomeRowsSignature()"),
                "Method 1B: HomeView coalesces redundant SCREEN_HOME row rebuilds");

        String recsSrc = new String(Files.readAllBytes(new File("app/src/io/soartv/Recs.java").toPath()),
                StandardCharsets.UTF_8);
        assertTrue(recsSrc.contains("long delayMs = isUserActivelyNavigating() ? 32L : 16L;"),
                "Method 1C: Recs.schedulePosterCallback paints newly decoded posters on next VSYNC (16-32ms, no 96-650ms stall)");

        String keySvcSrc = new String(Files.readAllBytes(new File("app/src/io/soartv/RemoteKeyService.java").toPath()),
                StandardCharsets.UTF_8);
        String hostSvcSrc = new String(Files.readAllBytes(new File("app/src/io/soartv/RemoteHostService.java").toPath()),
                StandardCharsets.UTF_8);
        assertTrue(keySvcSrc.contains("KeyEvent.KEYCODE_HOME") && keySvcSrc.contains("FLAG_ONEWAY"),
                "Method 3C: RemoteKeyService sends zero-blocking FLAG_ONEWAY pre-warm hint on KEYCODE_HOME");
        assertTrue(hostSvcSrc.contains("TRANSACTION_PREWARM_HOME") && hostSvcSrc.contains("triggerSpeculativePrewarm"),
                "Method 3C: RemoteHostService triggers HomeView speculative pre-warm in :home");

        String homeActSrc = new String(Files.readAllBytes(new File("app/src/io/soartv/HomeActivity.java").toPath()),
                StandardCharsets.UTF_8);
        assertTrue(homeActSrc.contains("home.enterBackgroundWarm()") && homeActSrc.contains("DEEP_SHED_DELAY_MS"),
                "Methods 1A+3B: HomeActivity uses Phase-2 warm retention on onStop() with delayed Phase-3 deep shed");
        assertTrue(homeActSrc.contains("shouldShedDeepForTrimLevel(level)"),
                "Method 3B: HomeActivity.onTrimMemory only deep-sheds on genuine OS memory pressure");
    }

    private static void testFullGenreRowCoveragePriorityPostersAndAsyncBaking() throws Exception {
        // 1. selectHotPicks MUST cover ALL visible genres (not just the first 3!) so Rom-Coms / Animation never boot with 1-3 items
        List<String> twelveGenres = Arrays.asList(
                "Comedy", "Drama", "Action", "Thriller", "Rom-Coms", "Sci-Fi",
                "Crime", "Horror", "Fantasy", "Adventure", "Animation", "Mystery");
        List<Recs.Pick> catalog = new ArrayList<>();
        int nextId = 1;
        for (int gIdx = 0; gIdx < twelveGenres.size(); gIdx++) {
            String g = twelveGenres.get(gIdx);
            for (int i = 0; i < 15; i++) {
                Recs.Pick p = new Recs.Pick();
                p.id = nextId++;
                p.kind = "tv";
                p.title = g + " Show " + i;
                p.backdrop = "/bd_" + p.id + ".jpg";
                p.poster = "/ps_" + p.id + ".jpg";
                p.matchScore = 90.0 - i;
                p.trendingScore = 80.0 - i;
                p.genres.add(g);
                if ("Rom-Coms".equals(g)) {
                    p.genres.add("Comedy");
                    p.genres.add("Romance");
                }
                catalog.add(p);
            }
        }
        List<Recs.Pick> hot = HomePerformanceEngine.selectHotPicks(
                catalog, twelveGenres, Collections.emptyList(), 12, 10);
        for (String g : twelveGenres) {
            int matched = 0;
            for (Recs.Pick hp : hot) {
                if (Recs.matchesGenre(hp, g)) matched++;
            }
            assertTrue(matched >= 10,
                    "home_hot.bin guarantees full row coverage for ALL visible genres including " + g + " (got " + matched + ")");
        }

        // 2. Recs.mergePickGenres preserves explicit genres (Rom-Coms, Sitcoms, Superhero) on duplicate picks instead of dropping them
        Recs.Pick existingComedy = new Recs.Pick();
        existingComedy.id = 42;
        existingComedy.kind = "tv";
        existingComedy.title = "Emily in Paris";
        existingComedy.lang = "en";
        existingComedy.genres.add("Comedy");

        Recs.Pick incomingRomCom = new Recs.Pick();
        incomingRomCom.id = 42;
        incomingRomCom.kind = "tv";
        incomingRomCom.title = "Emily in Paris";
        incomingRomCom.lang = "en";
        incomingRomCom.genres.add("Comedy");
        incomingRomCom.genres.add("Rom-Coms");

        assertTrue(Recs.mergePickGenres(existingComedy, incomingRomCom),
                "Duplicate pick from later genre row merges explicit Rom-Coms tag into existing pick");
        assertTrue(Recs.matchesGenre(existingComedy, "Rom-Coms"),
                "Merged pick now appears in Rom-Coms genre row");

        // Korean drama never picks up Rom-Coms via merge; Anime never leaks into live-action genres
        Recs.Pick existingKdrama = new Recs.Pick();
        existingKdrama.id = 99;
        existingKdrama.kind = "tv";
        existingKdrama.lang = "ko";
        existingKdrama.genres.add("K-Drama");
        Recs.mergePickGenres(existingKdrama, incomingRomCom);
        assertTrue(!Recs.matchesGenre(existingKdrama, "Rom-Coms"),
                "Korean titles never absorb Rom-Coms via genre merge");

        Recs.Pick existingAnime = new Recs.Pick();
        existingAnime.id = 100;
        existingAnime.kind = "tv";
        existingAnime.isAnime = true;
        existingAnime.genres.add("Anime");
        existingAnime.genres.add("Animation");
        Recs.Pick incomingAction = new Recs.Pick();
        incomingAction.id = 100;
        incomingAction.kind = "tv";
        incomingAction.isAnime = false;
        incomingAction.genres.add("Action");
        assertTrue(!Recs.mergePickGenres(existingAnime, incomingAction),
                "Anime isolation prevents non-anime genres from merging into anime picks");

        // 3. PosterPriorityTask ordering: VISIBLE(0) < NEARBY(1) < PREWARM(2); LIFO for visible/nearby, FIFO for prewarm
        Recs.PosterPriorityTask prewarmRow1 = new Recs.PosterPriorityTask(Recs.POSTER_PRIORITY_PREWARM, 1L, () -> {});
        Recs.PosterPriorityTask prewarmRow5 = new Recs.PosterPriorityTask(Recs.POSTER_PRIORITY_PREWARM, 5L, () -> {});
        Recs.PosterPriorityTask nearbyOld = new Recs.PosterPriorityTask(Recs.POSTER_PRIORITY_NEARBY, 10L, () -> {});
        Recs.PosterPriorityTask nearbyNew = new Recs.PosterPriorityTask(Recs.POSTER_PRIORITY_NEARBY, 20L, () -> {});
        Recs.PosterPriorityTask visibleRow3 = new Recs.PosterPriorityTask(Recs.POSTER_PRIORITY_VISIBLE, 30L, () -> {});
        Recs.PosterPriorityTask visibleRow10 = new Recs.PosterPriorityTask(Recs.POSTER_PRIORITY_VISIBLE, 40L, () -> {});

        assertTrue(visibleRow10.compareTo(visibleRow3) < 0, "Visible poster queue is LIFO (newest scrolled row loads FIRST)");
        assertTrue(visibleRow3.compareTo(nearbyNew) < 0, "Visible posters always preempt nearby lookahead");
        assertTrue(nearbyNew.compareTo(nearbyOld) < 0, "Nearby lookahead is LIFO (latest target row first)");
        assertTrue(nearbyOld.compareTo(prewarmRow1) < 0, "Nearby lookahead always preempts background prewarm");
        assertTrue(prewarmRow1.compareTo(prewarmRow5) < 0, "Background prewarm is FIFO (top-to-bottom user row order)");

        // 4. Source invariants: save() never truncates catalog_full.bin, prefetchMoreForRow persists, async WebP baking, full-genre prewarm & multi-tab idle preload
        String recsSrc = new String(Files.readAllBytes(new File("app/src/io/soartv/Recs.java").toPath()),
                StandardCharsets.UTF_8);
        assertTrue(!recsSrc.contains("if (fullCatalogLoaded || snapshot.size() >= hot.size())"),
                "Recs.save() MUST NOT overwrite catalog_full.bin with truncated hot picks before fullCatalogLoaded");
        assertTrue(recsSrc.contains("if (fullCatalogLoaded) {\n                HomePerformanceEngine.writePicksBinary(HomePerformanceEngine.fullCatalogFile(fastRoot), snapshot);")
                        || recsSrc.replace("\r\n", "\n").contains("if (fullCatalogLoaded) {\n                HomePerformanceEngine.writePicksBinary(HomePerformanceEngine.fullCatalogFile(fastRoot), snapshot);"),
                "Recs.save() writes catalog_full.bin strictly when fullCatalogLoaded is true");
        assertTrue(recsSrc.contains("Backdrop.gpuKeepSource("),
                "Recs.loadPoster() uploads GPU poster immediately and offloads WebP baking asynchronously");
        assertTrue(recsSrc.contains("ensureUnderPopulatedGenreRowsAsync"),
                "Recs proactively tops up under-populated visible genre rows before the user scrolls to them");
        assertTrue(Recs.POOL_CAPACITY >= 2000,
                "Recs.POOL_CAPACITY accommodates all user-ordered TV & Movie genre rows without truncating later genres");
        assertTrue(HomePerformanceEngine.MAX_IDLE_POSTERS_PER_SESSION >= 150,
                "Idle pre-loader covers all visible Home genre rows using zero-quota static image CDNs");

        String homeViewSrc = new String(Files.readAllBytes(new File("app/src/io/soartv/HomeView.java").toPath()),
                StandardCharsets.UTF_8);
        assertTrue(homeViewSrc.contains("Recs.POSTER_PRIORITY_VISIBLE") && homeViewSrc.contains("Recs.POSTER_PRIORITY_NEARBY"),
                "HomeView dispatches visible & nearby row posters with explicit priority levels");
        assertTrue(homeViewSrc.contains("prewarmRowCacheAsyncIfNeeded"),
                "HomeView gently fills any missing poster RAM slots when returning to Home from another tab");
    }

    private static void testPhase2DualTabGamingPrewarmLocalSearchAndRemoteMemo() throws Exception {
        // #1. Home Dual-Tab (TV <-> Movies) pre-warm & deeper vertical hero lookahead
        String recsSrc = new String(Files.readAllBytes(new File("app/src/io/soartv/Recs.java").toPath()),
                StandardCharsets.UTF_8);
        assertTrue(!recsSrc.contains("if (!isActiveSub) continue;"),
                "#1: Recs.prewarmRowCache pre-warms BOTH active and inactive sub-tabs (TV Shows <-> Movies)");
        String homeViewSrc = new String(Files.readAllBytes(new File("app/src/io/soartv/HomeView.java").toPath()),
                StandardCharsets.UTF_8);
        assertTrue(homeViewSrc.contains("rIdx <= homeRow + 3 && rIdx != homeRow && cIdx == 0"),
                "#1: HomeView pre-decodes upcoming rows' #1 hero backdrops 3 rows ahead for instant vertical scroll");

        // #3. Gaming Screen 5-column vertical grid cover/hero pre-warming & 40-tile cover cache
        assertEquals(40, GamingZone.MAX_GAME_ART_BITMAPS,
                "#3: GamingZone cover art cache holds 40 covers (8 rows of 5-column vertical grid)");
        List<GamingZone.GameItem> sampleGames = new ArrayList<>();
        sampleGames.add(new GamingZone.GameItem("steam_1", "Hades", "steam", "", false));
        sampleGames.add(new GamingZone.GameItem("steam_bigpicture", "Steam Big Picture", "system", "", false));
        sampleGames.add(new GamingZone.GameItem("steam_2", "Hollow Knight", "steam", "", true));
        sampleGames.add(new GamingZone.GameItem(GamingZone.HIDDEN_TILE_ID, "Hidden", "hidden_tile", "", false));
        sampleGames.add(new GamingZone.GameItem("steam_3", "Cyberpunk 2077", "steam", "", false));
        sampleGames.add(new GamingZone.GameItem("steam_4", "Elden Ring", "steam", "", false));
        List<GamingZone.GameItem> selected = GamingZone.selectGamesForGridPrewarm(sampleGames, 2);
        assertEquals(2, selected.size(), "#3: Grid prewarm selects exact bounded count of visible playable games");
        assertEquals("steam_1", selected.get(0).id, "#3: First visible game prioritized");
        assertEquals("steam_3", selected.get(1).id, "#3: Skips system, hidden, and hidden-toggle entries");
        String gamingSrc = new String(Files.readAllBytes(new File("app/src/io/soartv/GamingZone.java").toPath()),
                StandardCharsets.UTF_8);
        assertTrue(gamingSrc.contains("prewarmGridArtworkFromDiskAsync") && gamingSrc.contains("FeatureTabs.isGamingEnabled"),
                "#3: GamingZone pre-warms 5-column grid covers & heroes off UI thread only when Gaming tab is enabled");
        assertTrue(gamingSrc.contains("backdropSidecarFile("),
                "#3: GamingZone hero backdrops reuse pre-baked frost/glass sidecars to skip CPU box-blur passes");

        // #5. Search Screen instant ranked local catalog matches across all genres + Watch List + Continue Watching
        List<Recs.Pick> catalog = new ArrayList<>();
        Recs.Pick pSub = new Recs.Pick();
        pSub.id = 1; pSub.kind = "tv"; pSub.title = "Box Office Hits"; pSub.rating = 7.0; pSub.genres.add("Documentary");
        Recs.Pick pExact = new Recs.Pick();
        pExact.id = 2; pExact.kind = "tv"; pExact.title = "The Office"; pExact.rating = 8.9; pExact.onWatchlist = true; pExact.genres.add("Comedy");
        Recs.Pick pPrefix = new Recs.Pick();
        pPrefix.id = 3; pPrefix.kind = "movie"; pPrefix.title = "Office Space"; pPrefix.rating = 7.7; pPrefix.genres.add("Comedy");
        Recs.Pick pGenreOnly = new Recs.Pick();
        pGenreOnly.id = 4; pGenreOnly.kind = "tv"; pGenreOnly.title = "Brooklyn Nine-Nine"; pGenreOnly.rating = 8.4; pGenreOnly.genres.add("Comedy"); pGenreOnly.overview = "Police precinct office antics";
        Recs.Pick pOther = new Recs.Pick();
        pOther.id = 5; pOther.kind = "movie"; pOther.title = "Dune"; pOther.rating = 8.2; pOther.genres.add("Sci-Fi");
        catalog.addAll(Arrays.asList(pSub, pGenreOnly, pPrefix, pOther, pExact));

        List<Recs.Pick> hits = Recs.searchLocalPicks(catalog, "office", 10);
        assertEquals(4, hits.size(), "#5: Instant local search matches title + overview across full catalog (excludes non-matching Dune)");
        assertEquals("Office Space", hits.get(0).title, "#5: Prefix match ranks ahead of middle-word and overview matches");
        assertEquals("The Office", hits.get(1).title, "#5: Word-boundary Watch List hit ranks above non-word/overview hits");
        assertEquals("Brooklyn Nine-Nine", hits.get(3).title, "#5: Overview-only match ranks after direct title matches");

        List<Recs.Pick> exactHits = Recs.searchLocalPicks(catalog, "the office", 10);
        assertEquals(1, exactHits.size(), "#5: Exact multi-word query narrows cleanly");
        assertEquals("The Office", exactHits.get(0).title, "#5: Exact title match always wins slot #0");
        assertTrue(homeViewSrc.contains("recs.searchLocalCatalog("),
                "#5: HomeView TV Search & Remote local search both use full-catalog ranked Recs.searchLocalCatalog");

        // #6. Phone Companion Remote revision-keyed JSON response memoization cache
        DynamicCatalogApi.ResponseMemoCache memo = new DynamicCatalogApi.ResponseMemoCache(2);
        assertEquals(null, memo.get("tv|rev1|1|1"), "#6: Cache miss returns null");
        assertEquals(1L, memo.misses(), "#6: Miss counter increments");
        memo.put("tv|rev1|1|1", "{\"ok\":true,\"subTab\":\"tv\"}");
        assertEquals("{\"ok\":true,\"subTab\":\"tv\"}", memo.get("tv|rev1|1|1"), "#6: Identical revision returns instant cached JSON");
        assertEquals(1L, memo.hits(), "#6: Hit counter increments");
        assertEquals(null, memo.get("tv|rev2|1|1"), "#6: Changed revision automatically invalidates stale payload");
        memo.put("movie|rev1|1|1", "{\"ok\":true,\"subTab\":\"movie\"}");
        memo.put("genre|rev1|1|1", "{\"ok\":true,\"genre\":\"Comedy\"}");
        assertEquals(2, memo.size(), "#6: ResponseMemoCache strictly enforces bounded LRU capacity");
        assertEquals(null, memo.get("tv|rev1|1|1"), "#6: Least-recently-used entry evicted cleanly");
        assertEquals("{\"ok\":true,\"genre\":\"Comedy\"}", memo.get("genre|rev1|1|1"), "#6: Most-recently-used entry retained");
        memo.clear();
        assertEquals(0, memo.size(), "#6: clear() empties cache cleanly");

        String rcsSrc = new String(Files.readAllBytes(new File("app/src/io/soartv/RemoteControlServer.java").toPath()),
                StandardCharsets.UTF_8);
        assertTrue(rcsSrc.contains("homeCatalogMemo") && rcsSrc.contains("homeGenreMemo"),
                "#6: RemoteControlServer memoizes /api/home/catalog and /api/home/genre JSON by revision key");
    }

    private static void testPhase3LookaheadDetailsDeferredBootEpisodesAndFileStatCache() throws Exception {
        // #1. Instant direct Stremio deep-link fallback & quota-safe horizontal metadata lookahead
        Recs.Pick seriesPick = new Recs.Pick();
        seriesPick.kind = "tv";
        seriesPick.imdbId = "tt11280740";
        seriesPick.link = null;
        seriesPick.progressSeason = 2;
        seriesPick.progressEpisode = 4;
        assertEquals("stremio:///detail/series/tt11280740/tt11280740:2:4",
                Recs.resolveEffectiveStremioLink(seriesPick),
                "#1: Resolves exact Stremio series episode URI from imdbId even when p.link is not yet populated");

        Recs.Pick moviePick = new Recs.Pick();
        moviePick.kind = "movie";
        moviePick.imdbId = "tt15239678";
        moviePick.link = null;
        assertEquals("stremio:///detail/movie/tt15239678",
                Recs.resolveEffectiveStremioLink(moviePick),
                "#1: Resolves exact Stremio movie URI from imdbId even when p.link is null");

        String recsSrc = new String(Files.readAllBytes(new File("app/src/io/soartv/Recs.java").toPath()),
                StandardCharsets.UTF_8);
        assertTrue(recsSrc.contains("void prefetchPickDetailsQuotaSafeAsync(final Pick p)"),
                "#1: Recs exposes quota-safe lookahead detail prefetcher");
        assertTrue(recsSrc.contains("fetchDetails(p, false)") && recsSrc.contains("fetchExternalRatings(p, allowPaidRatingsApi)"),
                "#1: Lookahead detail prefetcher strictly skips daily-capped OMDb/MDBList APIs");

        String homeViewSrc = new String(Files.readAllBytes(new File("app/src/io/soartv/HomeView.java").toPath()),
                StandardCharsets.UTF_8);
        assertTrue(homeViewSrc.contains("recs.prefetchPickDetailsQuotaSafeAsync(p)"),
                "#1: HomeView pre-fetches TMDB/Cinemeta details 2-3 cards ahead while browsing horizontally");
        assertTrue(homeViewSrc.contains("Recs.resolveEffectiveStremioLink(p)"),
                "#1: HomeView OK-press fallback uses Recs.resolveEffectiveStremioLink so Stremio opens directly on the show");

        // #2. Faster cold-start first frame: defer non-visual boot sync tasks after setContentView
        assertEquals(500L, HomeActivity.DEFERRED_BOOT_SYNC_DELAY_MS,
                "#2: Non-visual boot sync tasks are deferred 500ms after first frame");
        String homeActSrc = new String(Files.readAllBytes(new File("app/src/io/soartv/HomeActivity.java").toPath()),
                StandardCharsets.UTF_8);
        int setContentIdx = homeActSrc.indexOf("setContentView(home);");
        int deferScheduleIdx = homeActSrc.indexOf("deferredBootSyncRunnable = () ->");
        assertTrue(setContentIdx > 0 && deferScheduleIdx > setContentIdx,
                "#2: Deferred boot sync (CloudSync, ProfileSync, Location, Screensaver prefetch) runs AFTER setContentView");
        assertTrue(homeActSrc.contains("lifecycleHandler.removeCallbacks(deferredBootSyncRunnable)"),
                "#2: Deferred boot sync runnable is cleanly cancelled in onDestroy()");

        // #3. Continue Watching pre-fetches BOTH episode titles AND episode synopses for all series cards
        assertTrue(recsSrc.contains("getCachedEpisodeTitle(it, m).isEmpty() || getCachedEpisodeOverview(it, m).isEmpty()"),
                "#3: Continue Watching batch prefetcher hydrates both missing episode titles and episode synopses");

        // #4. HomePerformanceEngine.FileStatCache eliminates repeated flash reads/JSON parses during /api/live polling
        File tmpDir = Files.createTempDirectory("soartv-filestat").toFile();
        try {
            File snap = new File(tmpDir, "snap.json");
            HomePerformanceEngine.FileStatCache<String> cache = new HomePerformanceEngine.FileStatCache<>(64 * 1024);
            final int[] parseCalls = { 0 };

            assertEquals("EMPTY", cache.read(snap, raw -> { parseCalls[0]++; return "PARSED:" + raw; }, "EMPTY"),
                    "#4: Missing snapshot file returns empty fallback without invoking parser");
            assertEquals(0, parseCalls[0], "#4: Missing file does not invoke parser");

            Files.write(snap.toPath(), "{\"mode\":\"idle\"}".getBytes(StandardCharsets.UTF_8));
            assertTrue(snap.setLastModified(100_000L), "set initial mtime");
            assertEquals("PARSED:{\"mode\":\"idle\"}", cache.read(snap, raw -> { parseCalls[0]++; return "PARSED:" + raw; }, "EMPTY"),
                    "#4: First read parses file cleanly");
            assertEquals(1, parseCalls[0], "#4: First read increments parse counter to 1");

            // Repeat polls with unchanged mtime + length hit RAM cache with ZERO disk reads/parses
            for (int i = 0; i < 5; i++) {
                assertEquals("PARSED:{\"mode\":\"idle\"}", cache.read(snap, raw -> { parseCalls[0]++; return "PARSED:" + raw; }, "EMPTY"),
                        "#4: Repeat poll " + i + " returns cached snapshot");
            }
            assertEquals(1, parseCalls[0], "#4: 5 repeat /api/live polls executed ZERO additional disk reads or parses");

            // Updated file (new content / mtime) invalidates automatically
            Files.write(snap.toPath(), "{\"mode\":\"player\",\"title\":\"Severance\"}".getBytes(StandardCharsets.UTF_8));
            assertTrue(snap.setLastModified(101_000L), "advance mtime");
            assertEquals("PARSED:{\"mode\":\"player\",\"title\":\"Severance\"}",
                    cache.read(snap, raw -> { parseCalls[0]++; return "PARSED:" + raw; }, "EMPTY"),
                    "#4: Changed file mtime/length re-parses immediately");
            assertEquals(2, parseCalls[0], "#4: Parse counter advances to 2 on file change");

            // Explicit invalidate() forces fresh read even if same length & mtime
            cache.invalidate();
            assertEquals("PARSED:{\"mode\":\"player\",\"title\":\"Severance\"}",
                    cache.read(snap, raw -> { parseCalls[0]++; return "PARSED:" + raw; }, "EMPTY"),
                    "#4: Explicit invalidate triggers fresh parse");
            assertEquals(3, parseCalls[0], "#4: Parse counter advances to 3 after invalidate()");

            // Deleted file clears cache cleanly
            assertTrue(snap.delete(), "delete snapshot");
            assertEquals("EMPTY", cache.read(snap, raw -> { parseCalls[0]++; return "PARSED:" + raw; }, "EMPTY"),
                    "#4: Deleted file returns empty fallback");
            assertEquals(3, parseCalls[0], "#4: Deleted file does not invoke parser");
        } finally {
            deleteRecursive(tmpDir);
        }

        // Verify all 3 /api/live snapshot readers + HomeView.getHomeCatalogRevision use zero-I/O caching
        String inputSyncSrc = new String(Files.readAllBytes(new File("app/src/io/soartv/TvInputFieldSync.java").toPath()),
                StandardCharsets.UTF_8);
        String ctxTrackerSrc = new String(Files.readAllBytes(new File("app/src/io/soartv/TvContextTracker.java").toPath()),
                StandardCharsets.UTF_8);
        String stremioTrackerSrc = new String(Files.readAllBytes(new File("app/src/io/soartv/StremioUiTracker.java").toPath()),
                StandardCharsets.UTF_8);
        assertTrue(inputSyncSrc.contains("HomePerformanceEngine.FileStatCache"),
                "#4: TvInputFieldSync caches tv_input_field.json by file mtime+length");
        assertTrue(ctxTrackerSrc.contains("HomePerformanceEngine.FileStatCache"),
                "#4: TvContextTracker caches tv_context.json by file mtime+length");
        assertTrue(stremioTrackerSrc.contains("HomePerformanceEngine.FileStatCache"),
                "#4: StremioUiTracker caches tv_stremio_ui.json by file mtime+length");
        assertTrue(homeViewSrc.contains("cachedHomeCatalogRevKey") && homeViewSrc.contains("watchingVersion"),
                "#4: HomeView.getHomeCatalogRevision memoizes revision string between Continue Watching & catalog updates");
    }

    private static void deleteRecursive(File f) {
        if (f == null || !f.exists()) return;
        File[] children = f.listFiles();
        if (children != null) {
            for (File c : children) deleteRecursive(c);
        }
        //noinspection ResultOfMethodCallIgnored
        f.delete();
    }
}
