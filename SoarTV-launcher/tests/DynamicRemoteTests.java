package io.soartv;

import java.io.File;
import java.nio.file.Files;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;

/**
 * Headless JVM unit test suite for SoarTV's Dynamic Companion Remote backend modules:
 * <ul>
 *   <li>{@link TvContextTracker} app classification, DRM detection, overlay filtering, JSON round-trip</li>
 *   <li>{@link TvMediaBridge} playback position extrapolation, state mapping, end-of-show sleep minutes</li>
 *   <li>{@link StremioSubtitleAssist} subtitle trigger/delay node matching, delay readout extraction, track filtering</li>
 *   <li>{@link TvScreenCapture} PNG header validation and 1080p downscale aspect math</li>
 *   <li>{@link DynamicCatalogApi} poster/Stremio URL resolution, search match scoring, Settings path encoding</li>
 *   <li>{@link RemoteAuthManager} RBAC boundaries across {@code GUEST}, {@code HOUSEHOLD}, and {@code ADMIN}</li>
 * </ul>
 */
public final class DynamicRemoteTests {
    private static int passed;

    private static void check(boolean cond, String msg) {
        if (!cond) throw new AssertionError("DynamicRemoteTests FAILED: " + msg);
        passed++;
    }

    public static void main(String[] args) throws Exception {
        testTvContextTrackerClassificationAndRoundTrip();
        testTvMediaBridgeMath();
        testStremioSubtitleAssistNodeMatching();
        testTvScreenCaptureHelpers();
        testDynamicCatalogApiHelpers();
        testDeepFuzzySettingsSearchAndThreeSections();
        testDynamicRbacBoundaries();
        testExternalAppScreenJumpAndKeyMapping();
        testTvAppsOrderAndGamingLastPlayedSort();
        testUniformFullBleedIconAnalysis();
        testVendorOverlayFilteringStremioUiAndContinueRevision();
        System.out.println("DynamicRemoteTests: " + passed + " assertions passed");
    }

    private static void testTvContextTrackerClassificationAndRoundTrip() throws Exception {
        check(TvContextTracker.CATEGORY_LAUNCHER.equals(TvContextTracker.classifyAppCategory("io.soartv")),
                "SoarTV classified as launcher");
        check(TvContextTracker.CATEGORY_VIDEO.equals(TvContextTracker.classifyAppCategory("com.stremio.one")),
                "Stremio classified as video");
        check(TvContextTracker.CATEGORY_VIDEO.equals(TvContextTracker.classifyAppCategory("com.netflix.ninja")),
                "Netflix classified as video");
        check(TvContextTracker.CATEGORY_VIDEO.equals(TvContextTracker.classifyAppCategory("com.google.android.youtube.tv")),
                "YouTube classified as video");
        check(TvContextTracker.CATEGORY_VIDEO.equals(TvContextTracker.classifyAppCategory("com.apple.atve.androidtv.appletv")),
                "Apple TV classified as video");
        check(TvContextTracker.CATEGORY_VIDEO.equals(TvContextTracker.classifyAppCategory("com.wbd.stream")),
                "Max classified as video");
        check(TvContextTracker.CATEGORY_VIDEO.equals(TvContextTracker.classifyAppCategory("com.example.provider_tv")),
                "Regional _tv streaming app classified as video");
        check(TvContextTracker.CATEGORY_VIDEO.equals(TvContextTracker.classifyAppCategory("com.applicaster.il.ch1")),
                "Applicaster TV streaming app classified as video");
        check(TvContextTracker.CATEGORY_VIDEO.equals(TvContextTracker.classifyAppCategory("com.keshet.mako.VODAndroidTV")),
                "VOD streaming app classified as video");
        check(TvContextTracker.CATEGORY_VIDEO.equals(TvContextTracker.classifyAppCategory("com.ottplay.ottplay")),
                "OTT streaming app classified as video");
        check(TvContextTracker.CATEGORY_VIDEO.equals(
                TvContextTracker.classifyAppCategory("com.unknown.customapp", android.content.pm.ApplicationInfo.CATEGORY_VIDEO)),
                "Android CATEGORY_VIDEO app classified as video");
        check(TvContextTracker.CATEGORY_OTHER.equals(TvContextTracker.classifyAppCategory("com.android.vending")),
                "Play Store is not classified as video");
        check(TvContextTracker.CATEGORY_OTHER.equals(TvContextTracker.classifyAppCategory("com.esaba.downloader")),
                "Downloader utility is not classified as video");
        check(TvContextTracker.CATEGORY_OTHER.equals(TvContextTracker.classifyAppCategory("com.google.android.tvlauncher")),
                "Stock TV launcher is not classified as video");
        check(TvContextTracker.CATEGORY_MUSIC.equals(TvContextTracker.classifyAppCategory("com.spotify.tv.android")),
                "Spotify classified as music");
        check(TvContextTracker.CATEGORY_SETTINGS.equals(TvContextTracker.classifyAppCategory("com.android.tv.settings")),
                "Android TV Settings classified as settings");

        check(DynamicCatalogApi.isValidAppPackageName("com.netflix.ninja"), "Valid app icon package");
        check(!DynamicCatalogApi.isValidAppPackageName("../etc/passwd"), "Rejects path traversal in app icon package");
        check(!DynamicCatalogApi.isValidAppPackageName("no_dots"), "Rejects invalid app icon package");

        check(TvContextTracker.isStremioPackage("com.stremio.one"), "com.stremio.one is Stremio");
        check(TvContextTracker.isStremioPackage("com.stremio.tv"), "com.stremio.tv is Stremio");
        check(!TvContextTracker.isStremioPackage("com.netflix.ninja"), "Netflix is not Stremio");

        check(TvContextTracker.isKnownDrmApp("com.netflix.ninja"), "Netflix flagged as DRM");
        check(TvContextTracker.isKnownDrmApp("com.disney.disneyplus"), "Disney+ flagged as DRM");
        check(!TvContextTracker.isKnownDrmApp("com.stremio.one"), "Stremio not flagged as DRM");
        check(!TvContextTracker.isKnownDrmApp("com.google.android.youtube.tv"), "YouTube not flagged as DRM");

        check(TvContextTracker.isSystemOverlayPackage("com.google.android.inputmethod.latin", "SoftInputWindow"),
                "Gboard IME ignored as overlay");
        check(TvContextTracker.isSystemOverlayPackage("com.android.systemui", "VolumeDialog"),
                "SystemUI volume dialog ignored");
        check(!TvContextTracker.isSystemOverlayPackage("com.stremio.one", "MainActivity"),
                "Stremio MainActivity not ignored");

        File tmp = Files.createTempDirectory("soartv_ctx_test").toFile();
        try {
            TvContextTracker.ContextSnapshot snap = new TvContextTracker.ContextSnapshot(
                    "com.stremio.one",
                    "com.stremio.tv.PlayerActivity",
                    "Stremio",
                    TvContextTracker.CATEGORY_VIDEO,
                    false,
                    true,
                    1_700_000_000_000L
            );
            TvContextTracker.writeSnapshot(tmp, snap);
            TvContextTracker.ContextSnapshot loaded = TvContextTracker.readSnapshot(tmp);
            check("com.stremio.one".equals(loaded.packageName), "Round-trip packageName");
            check("com.stremio.tv.PlayerActivity".equals(loaded.className), "Round-trip className");
            check("Stremio".equals(loaded.appLabel), "Round-trip appLabel");
            check(loaded.isStremio && !loaded.isDrmApp, "Round-trip Stremio/DRM flags");
            check(loaded.updatedAtMs == 1_700_000_000_000L, "Round-trip timestamp");

            // Authoritative foreground resolution: hostAttached=true must override stale external snapshot
            TvContextTracker.ContextSnapshot staleSettings = new TvContextTracker.ContextSnapshot(
                    "com.android.tv.settings",
                    "com.android.tv.settings.MainSettings",
                    "Settings",
                    TvContextTracker.CATEGORY_SETTINGS,
                    false,
                    false,
                    1_700_000_000_000L
            );
            TvContextTracker.ContextSnapshot resolvedLauncher =
                    TvContextTracker.resolveLiveTvContext(true, "io.soartv", staleSettings);
            check("io.soartv".equals(resolvedLauncher.packageName),
                    "hostAttached=true overrides stale Android TV Settings snapshot");
            check(TvContextTracker.CATEGORY_LAUNCHER.equals(resolvedLauncher.category),
                    "hostAttached=true resolves category to launcher");

            TvContextTracker.ContextSnapshot resolvedExternal =
                    TvContextTracker.resolveLiveTvContext(false, "io.soartv", loaded);
            check("com.stremio.one".equals(resolvedExternal.packageName),
                    "hostAttached=false preserves foreground external app snapshot");
            check(resolvedExternal.isStremio, "hostAttached=false keeps Stremio flag");
        } finally {
            for (File f : tmp.listFiles()) f.delete();
            tmp.delete();
        }
    }

    private static void testTvMediaBridgeMath() {
        long livePos = TvMediaBridge.extrapolatePositionMs(60_000L, 1_000L, 6_000L, 1.0f, true, 120_000L);
        check(livePos == 65_000L, "Extrapolates playing position (+5s)");

        long pausedPos = TvMediaBridge.extrapolatePositionMs(60_000L, 1_000L, 9_000L, 1.0f, false, 120_000L);
        check(pausedPos == 60_000L, "Paused position does not advance");

        long clampedPos = TvMediaBridge.extrapolatePositionMs(118_000L, 1_000L, 11_000L, 1.0f, true, 120_000L);
        check(clampedPos == 120_000L, "Position clamped to duration");

        check(TvMediaBridge.computeEndOfShowMinutes(0L) == 0, "Zero remaining -> 0 min");
        check(TvMediaBridge.computeEndOfShowMinutes(30_000L) == 1, "30s remaining rounds up to 1 min");
        check(TvMediaBridge.computeEndOfShowMinutes(24 * 60_000L + 1000L) == 25, "24m01s rounds up to 25 min");
        check(TvMediaBridge.computeEndOfShowMinutes(999 * 60_000L) == SleepTimer.MAX_MINUTES,
                "End-of-show clamped to SleepTimer.MAX_MINUTES");
    }

    private static void testStremioSubtitleAssistNodeMatching() throws Exception {
        check(StremioSubtitleAssist.isSubtitleButtonCandidate("Subtitles", "", ""), "Matches Subtitles text");
        check(StremioSubtitleAssist.isSubtitleButtonCandidate("", "Closed Captions", "com.stremio.one:id/sub_btn"),
                "Matches subtitles contentDesc/viewId");
        check(!StremioSubtitleAssist.isSubtitleButtonCandidate("Audio Tracks", "Audio", "audio_btn"),
                "Rejects Audio button");

        check(StremioSubtitleAssist.isDelayDecreaseCandidate("-", "", "delay_minus", "Subtitles Delay"),
                "Matches delay minus button");
        check(StremioSubtitleAssist.isDelayIncreaseCandidate("+", "", "delay_plus", "Subtitles Delay"),
                "Matches delay plus button");
        check(!StremioSubtitleAssist.isDelayIncreaseCandidate("+", "", "vol_plus", "Volume"),
                "Rejects volume plus outside delay context");

        check("+0.25s".equals(StremioSubtitleAssist.extractDelayReadout("Delay: +0.25 s")),
                "Extracts positive seconds delay readout");
        check("-250ms".equals(StremioSubtitleAssist.extractDelayReadout("\u2212250 ms")),
                "Normalizes Unicode minus in ms readout");
        check("".equals(StremioSubtitleAssist.extractDelayReadout("English")), "No false delay readout on language");

        check(StremioSubtitleAssist.isTrackItemCandidate("English (OpenSubtitles)", "subtitle_item"),
                "Accepts subtitle track label");
        check(StremioSubtitleAssist.isTrackItemCandidate("Off", ""), "Accepts Off track");
        check(!StremioSubtitleAssist.isTrackItemCandidate("Subtitles", ""), "Rejects section header Subtitles");
        check(!StremioSubtitleAssist.isTrackItemCandidate("12:34", ""), "Rejects timestamp text");

        File tmp = Files.createTempDirectory("soartv_sub_test").toFile();
        try {
            StremioSubtitleAssist.SubtitleSnapshot snap = new StremioSubtitleAssist.SubtitleSnapshot(
                    true,
                    "+0.50s",
                    "accessibility",
                    "Delay: +0.50s",
                    Arrays.asList(
                            new StremioSubtitleAssist.TrackOption(0, "Off", false),
                            new StremioSubtitleAssist.TrackOption(1, "English", true)
                    ),
                    123456L
            );
            StremioSubtitleAssist.writeSnapshot(tmp, snap);
            String json = StremioSubtitleAssist.readSnapshotJson(tmp);
            check(json.contains("\"+0.50s\"") && json.contains("\"English\"") && json.contains("\"selected\":true"),
                    "Subtitle snapshot JSON round-trip contains delay & tracks");
        } finally {
            for (File f : tmp.listFiles()) f.delete();
            tmp.delete();
        }
    }

    private static void testTvScreenCaptureHelpers() {
        byte[] validPng = new byte[]{(byte) 0x89, 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A, 0x00};
        byte[] badPng = new byte[]{0x00, 0x01, 0x02, 0x03, 0x04, 0x05, 0x06, 0x07};
        check(TvScreenCapture.isValidPngSignature(validPng), "Validates PNG magic header");
        check(!TvScreenCapture.isValidPngSignature(badPng), "Rejects invalid PNG header");
        check(!TvScreenCapture.isValidPngSignature(null), "Rejects null PNG bytes");

        int[] d4k = TvScreenCapture.computeScaledDimensions(3840, 2160, 1920, 1080);
        check(d4k[0] == 1920 && d4k[1] == 1080, "Scales 4K 16:9 cleanly to 1920x1080");
        int[] d1080 = TvScreenCapture.computeScaledDimensions(1920, 1080, 1920, 1080);
        check(d1080[0] == 1920 && d1080[1] == 1080, "Leaves 1080p unchanged");
    }

    private static void testDynamicCatalogApiHelpers() {
        check("https://image.tmdb.org/t/p/w342/abc.jpg".equals(
                DynamicCatalogApi.resolveRemotePosterUrl("/abc.jpg", "", "")),
                "Expands relative TMDB poster path");
        check("https://images.metahub.space/poster/medium/tt0903747/img".equals(
                DynamicCatalogApi.resolveRemotePosterUrl("", "", "tt0903747")),
                "Falls back to Metahub poster when IMDb ID present");
        check("stremio:///detail/series/tt0903747".equals(
                DynamicCatalogApi.resolveStremioDeepLink("", "tv", "tt0903747")),
                "Builds Stremio series deep link");
        check("stremio:///detail/movie/tt0133093".equals(
                DynamicCatalogApi.resolveStremioDeepLink("stremio:///detail/movie/tt0133093", "movie", "")),
                "Preserves existing Stremio deep link");

        check("cat_tv>net_wifi".equals(DynamicCatalogApi.encodeSettingsPath(Arrays.asList("cat_tv", "net_wifi"))),
                "Encodes settings path");
        check("".equals(DynamicCatalogApi.encodeSettingsPath(Collections.emptyList())),
                "Empty path encodes to empty string");

        check(DynamicCatalogApi.scoreSearchMatch("Stremio", "com.stremio.one", "stremio") == 3, "Exact score = 3");
        check(DynamicCatalogApi.scoreSearchMatch("Stremio", "com.stremio.one", "str") == 2, "Prefix score = 2");
        check(DynamicCatalogApi.scoreSearchMatch("Stremio", "com.stremio.one", "rem") == 1, "Substring score = 1");
        check(DynamicCatalogApi.scoreSearchMatch("Stremio", "com.stremio.one", "netflix") == 0, "Miss score = 0");
    }

    private static void testDeepFuzzySettingsSearchAndThreeSections() {
        SettingsTree.StateSnapshot snap = new SettingsTree.StateSnapshot();
        snap.initialSetupDone = true;
        snap.developerOptionsEnabled = true;
        snap.tvMacAddress = "aa:bb:cc:dd:ee:ff";
        SettingsTree.Node root = SettingsTree.buildRoot(snap);

        // 1. Exact 3-section grouping mirrors TV Settings rail
        List<DynamicCatalogApi.SettingsSectionGroup> sections =
                DynamicCatalogApi.groupTopLevelSettingsSections(root);
        check(sections.size() == 3, "Completed Settings partitions into exact 3 sections (got " + sections.size() + ")");
        check("sec_tv".equals(sections.get(0).id) && "TV & CONNECTIVITY".equals(sections.get(0).title),
                "Section 1 is TV & CONNECTIVITY");
        check("sec_soartv".equals(sections.get(1).id) && "SOARTV".equals(sections.get(1).title),
                "Section 2 is SOARTV");
        check("sec_system".equals(sections.get(2).id) && "ACCOUNTS & SYSTEM".equals(sections.get(2).title),
                "Section 3 is ACCOUNTS & SYSTEM");
        check(sections.get(0).items.size() == 4, "TV & CONNECTIVITY has 4 top categories");

        // 2. Deep Android TV sub-setting search (specifically 'mac', 'randomized mac', 'wol', 'dolby atmos', 'factory reset', 'clear cache')
        List<SettingsTree.SearchMatch> macHits = SettingsTree.searchNodes(root, "mac");
        check(!macHits.isEmpty(), "Search 'mac' finds Wi-Fi Privacy & MAC Address");
        check("net_mac_privacy".equals(macHits.get(0).node.id),
                "Top hit for 'mac' is net_mac_privacy (got " + macHits.get(0).node.id + ")");
        check(macHits.get(0).pathIds.contains("network_internet"), "MAC path includes network_internet");

        List<SettingsTree.SearchMatch> randMacHits = SettingsTree.searchNodes(root, "randomized mac");
        check(!randMacHits.isEmpty() && "net_mac_privacy".equals(randMacHits.get(0).node.id),
                "Search 'randomized mac' hits net_mac_privacy");

        List<SettingsTree.SearchMatch> wolHits = SettingsTree.searchNodes(root, "wol");
        check(!wolHits.isEmpty() && wolHits.stream().anyMatch(m -> "net_mac_privacy".equals(m.node.id)),
                "Search 'wol' hits net_mac_privacy");

        List<SettingsTree.SearchMatch> atmosHits = SettingsTree.searchNodes(root, "dolby atmos");
        check(!atmosHits.isEmpty() && "ds_sound_open".equals(atmosHits.get(0).node.id),
                "Search 'dolby atmos' hits ds_sound_open");

        List<SettingsTree.SearchMatch> resetHits = SettingsTree.searchNodes(root, "factory reset");
        check(!resetHits.isEmpty() && "sys_about_device".equals(resetHits.get(0).node.id),
                "Search 'factory reset' hits sys_about_device");

        List<SettingsTree.SearchMatch> cacheHits = SettingsTree.searchNodes(root, "clear cache");
        check(!cacheHits.isEmpty() && cacheHits.stream().anyMatch(m -> "apps_see_all".equals(m.node.id)),
                "Search 'clear cache' hits apps_see_all");

        List<SettingsTree.SearchMatch> wifiNoHyphen = SettingsTree.searchNodes(root, "wifi");
        check(!wifiNoHyphen.isEmpty() && wifiNoHyphen.stream().anyMatch(m -> "net_wifi".equals(m.node.id)),
                "Search 'wifi' (no hyphen) hits Wi-Fi & Network Connections");

        // 3. Fuzzy typo tolerance (transpositions, missing letters, extra letters)
        List<SettingsTree.SearchMatch> fuzzyBt = SettingsTree.searchNodes(root, "blutooth");
        check(!fuzzyBt.isEmpty() && fuzzyBt.stream().anyMatch(m -> "bt_sys_accessories".equals(m.node.id) || "gaming_bt_pair".equals(m.node.id)),
                "Fuzzy search 'blutooth' finds Bluetooth settings");

        List<SettingsTree.SearchMatch> fuzzySaver = SettingsTree.searchNodes(root, "scrensaver");
        check(!fuzzySaver.isEmpty() && fuzzySaver.stream().anyMatch(m -> "screensaver".equals(m.node.id)),
                "Fuzzy search 'scrensaver' finds Screensaver");

        List<SettingsTree.SearchMatch> fuzzyBright = SettingsTree.searchNodes(root, "brigtness");
        check(!fuzzyBright.isEmpty() && fuzzyBright.stream().anyMatch(m -> "ds_picture_open".equals(m.node.id)),
                "Fuzzy search 'brigtness' finds Picture Settings");

        List<SettingsTree.SearchMatch> fuzzyNet = SettingsTree.searchNodes(root, "netwrok");
        check(!fuzzyNet.isEmpty() && fuzzyNet.stream().anyMatch(m -> "network_internet".equals(m.node.id)),
                "Fuzzy search 'netwrok' (transposition) finds Network & Internet");

        // 4. Noise floor: gibberish returns zero matches
        List<SettingsTree.SearchMatch> gibberish = SettingsTree.searchNodes(root, "zzzzqwert");
        check(gibberish.isEmpty(), "Gibberish query returns 0 false-positive matches");
    }

    private static void testDynamicRbacBoundaries() {
        // GUEST: allowed to read Home, open Stremio, search, control media, sleep timer, screenshot
        check(RemoteAuthManager.isAuthorized(RemoteAuthManager.Role.GUEST, "/api/home/catalog", "GET", "", false),
                "GUEST can read /api/home/catalog");
        check(RemoteAuthManager.isAuthorized(RemoteAuthManager.Role.GUEST, "/api/home/open", "POST", "", false),
                "GUEST can open Home item");
        check(RemoteAuthManager.isAuthorized(RemoteAuthManager.Role.GUEST, "/api/media", "POST", "pause", false),
                "GUEST can control media playback");
        check(RemoteAuthManager.isAuthorized(RemoteAuthManager.Role.GUEST, "/api/screenshot", "GET", "", false),
                "GUEST can take screenshot");
        check(RemoteAuthManager.isAuthorized(RemoteAuthManager.Role.GUEST, "/api/mirror/status", "GET", "", false),
                "GUEST can read /api/mirror/status");
        check(RemoteAuthManager.isAuthorized(RemoteAuthManager.Role.GUEST, "/api/mirror/start", "POST", "", false),
                "GUEST can start phone mirroring");
        check(RemoteAuthManager.isAuthorized(RemoteAuthManager.Role.GUEST, "/api/mirror/action", "POST", "stop", false),
                "GUEST can control phone mirroring");
        check(RemoteAuthManager.isAuthorized(RemoteAuthManager.Role.GUEST, "/api/mirror/upload", "POST", "", false),
                "GUEST can upload Camera Roll photo/video to TV");

        // GUEST: blocked from mutating Watch List, Settings search/toggles, app management, PC stream
        check(!RemoteAuthManager.isAuthorized(RemoteAuthManager.Role.GUEST, "/api/home/item-action", "POST", "hide", false),
                "GUEST blocked from /api/home/item-action");
        check(!RemoteAuthManager.isAuthorized(RemoteAuthManager.Role.GUEST, "/api/settings/search", "GET", "", false),
                "GUEST blocked from /api/settings/search");
        check(!RemoteAuthManager.isAuthorized(RemoteAuthManager.Role.GUEST, "/api/settings/action", "POST", "toggle", false),
                "GUEST blocked from /api/settings/action");
        check(!RemoteAuthManager.isAuthorized(RemoteAuthManager.Role.GUEST, "/api/apps/manage", "POST", "uninstall", false),
                "GUEST blocked from /api/apps/manage");
        check(!RemoteAuthManager.isAuthorized(RemoteAuthManager.Role.GUEST, "/api/stream", "POST", "pause_toggle", false),
                "GUEST blocked from /api/stream");

        // HOUSEHOLD: allowed all Dynamic mutations except PC unlock
        check(RemoteAuthManager.isAuthorized(RemoteAuthManager.Role.HOUSEHOLD, "/api/home/item-action", "POST", "vote_up", false),
                "HOUSEHOLD allowed /api/home/item-action");
        check(RemoteAuthManager.isAuthorized(RemoteAuthManager.Role.HOUSEHOLD, "/api/settings/search", "GET", "", false),
                "HOUSEHOLD allowed /api/settings/search");
        check(RemoteAuthManager.isAuthorized(RemoteAuthManager.Role.HOUSEHOLD, "/api/settings/action", "POST", "toggle", false),
                "HOUSEHOLD allowed /api/settings/action");
        check(RemoteAuthManager.isAuthorized(RemoteAuthManager.Role.HOUSEHOLD, "/api/gaming", "POST", "controller_pair", false),
                "HOUSEHOLD allowed controller pairing");
        check(!RemoteAuthManager.isAuthorized(RemoteAuthManager.Role.HOUSEHOLD, "/api/gaming", "POST", "unlock", true),
                "HOUSEHOLD still blocked from PC unlock");

        // ADMIN: full access
        check(RemoteAuthManager.isAuthorized(RemoteAuthManager.Role.ADMIN, "/api/gaming", "POST", "unlock", true),
                "ADMIN allowed PC unlock");
        check(RemoteAuthManager.isAuthorized(RemoteAuthManager.Role.ADMIN, "/api/stream", "POST", "pause_toggle", false),
                "ADMIN allowed /api/stream");
    }

    private static void testExternalAppScreenJumpAndKeyMapping() {
        check(HomeActivity.EXTRA_OPEN_HOME.equals(RemoteControlServer.resolveHomeActivityExtraForScreenKey("home")),
                "home maps to EXTRA_OPEN_HOME");
        check(HomeActivity.EXTRA_OPEN_APPS.equals(RemoteControlServer.resolveHomeActivityExtraForScreenKey("apps")),
                "apps maps to EXTRA_OPEN_APPS");
        check(HomeActivity.EXTRA_OPEN_GAMING.equals(RemoteControlServer.resolveHomeActivityExtraForScreenKey("gaming")),
                "gaming maps to EXTRA_OPEN_GAMING");
        check(HomeActivity.EXTRA_OPEN_MIRROR.equals(RemoteControlServer.resolveHomeActivityExtraForScreenKey("mirror")),
                "mirror maps to EXTRA_OPEN_MIRROR");
        check(HomeActivity.EXTRA_OPEN_SMARTHOME.equals(RemoteControlServer.resolveHomeActivityExtraForScreenKey("smarthome")),
                "smarthome maps to EXTRA_OPEN_SMARTHOME");
        check(HomeActivity.EXTRA_OPEN_SETTINGS.equals(RemoteControlServer.resolveHomeActivityExtraForScreenKey("settings")),
                "settings maps to EXTRA_OPEN_SETTINGS");
        check(HomeActivity.EXTRA_OPEN_SEARCH.equals(RemoteControlServer.resolveHomeActivityExtraForScreenKey("search")),
                "search maps to EXTRA_OPEN_SEARCH");
        check(RemoteControlServer.resolveHomeActivityExtraForScreenKey("back") == null,
                "navigation key does not map to screen extra");

        check("input keyevent 19".equals(RemoteControlServer.resolveExternalAdbKeyCommand("up")),
                "up maps to DPAD_UP keyevent");
        check("input keyevent 20".equals(RemoteControlServer.resolveExternalAdbKeyCommand("down")),
                "down maps to DPAD_DOWN keyevent");
        check("input keyevent 21".equals(RemoteControlServer.resolveExternalAdbKeyCommand("left")),
                "left maps to DPAD_LEFT keyevent");
        check("input keyevent 22".equals(RemoteControlServer.resolveExternalAdbKeyCommand("right")),
                "right maps to DPAD_RIGHT keyevent");
        check("input keyevent 23".equals(RemoteControlServer.resolveExternalAdbKeyCommand("ok")),
                "ok maps to DPAD_CENTER keyevent");
        check("input keyevent --longpress 23".equals(RemoteControlServer.resolveExternalAdbKeyCommand("hold_ok")),
                "hold_ok maps to longpress DPAD_CENTER keyevent");
        check("input keyevent 4".equals(RemoteControlServer.resolveExternalAdbKeyCommand("back")),
                "back maps to BACK keyevent");
        check(RemoteControlServer.resolveExternalAdbKeyCommand("home") == null,
                "screen-jump key does not map to raw ADB keyevent");
    }

    private static HomeApps.Item makeAppItem(String pkg, String label, boolean hidden) {
        HomeApps.Item it = new HomeApps.Item();
        it.kind = HomeApps.APP;
        it.pkg = pkg;
        it.label = label;
        it.isHiddenItem = hidden;
        return it;
    }

    private static void testTvAppsOrderAndGamingLastPlayedSort() {
        // 1. DynamicCatalogApi.orderAppsLikeTv preserves TV customOrder, drops permHidden, places tempHidden last
        List<HomeApps.Item> rawApps = Arrays.asList(
                makeAppItem("com.netflix.ninja", "Netflix", false),
                makeAppItem("com.stremio.one", "Stremio", false),
                makeAppItem("com.google.android.youtube.tv", "YouTube", false),
                makeAppItem("com.example.hidden", "HiddenApp", false),
                makeAppItem("com.example.perm", "PermHidden", false),
                makeAppItem("com.stremio.one", "StremioDup", false)
        );
        List<String> tvCustomOrder = Arrays.asList(
                "com.google.android.youtube.tv",
                "com.stremio.one",
                "com.netflix.ninja"
        );
        List<HomeApps.Item> orderedApps = DynamicCatalogApi.orderAppsLikeTv(
                rawApps,
                tvCustomOrder,
                Collections.singleton("com.example.perm"),
                Collections.singleton("com.example.hidden")
        );
        check(orderedApps.size() == 4, "orderAppsLikeTv deduplicates and excludes permHidden (4 remain)");
        check("com.google.android.youtube.tv".equals(orderedApps.get(0).pkg), "App #0 follows TV customOrder");
        check("com.stremio.one".equals(orderedApps.get(1).pkg), "App #1 follows TV customOrder");
        check("com.netflix.ninja".equals(orderedApps.get(2).pkg), "App #2 follows TV customOrder");
        check("com.example.hidden".equals(orderedApps.get(3).pkg), "Temporarily hidden app appended after visible apps");

        // 2. GamingZone.sortGamesByLastPlayed puts most recently played first, ties follow fallbackOrder
        List<GamingZone.GameItem> games = new java.util.ArrayList<>(Arrays.asList(
                new GamingZone.GameItem("g_never_b", "Never B", "steam", "", false, "", 0L),
                new GamingZone.GameItem("g_old", "Played Old", "steam", "", false, "", 1000L),
                new GamingZone.GameItem("g_never_a", "Never A", "steam", "", false, "", 0L),
                new GamingZone.GameItem("g_latest", "Played Latest", "steam", "", false, "", 5000L)
        ));
        GamingZone.sortGamesByLastPlayed(games, Arrays.asList("g_never_a", "g_never_b"));
        check("g_latest".equals(games.get(0).id), "Most recently played game sorts #0");
        check("g_old".equals(games.get(1).id), "Older played game sorts #1");
        check("g_never_a".equals(games.get(2).id), "Unplayed games follow fallback custom order (#2)");
        check("g_never_b".equals(games.get(3).id), "Unplayed games follow fallback custom order (#3)");
    }

    private static void testUniformFullBleedIconAnalysis() {
        int size = 64;

        // 1. Already full-bleed opaque square stays untouched
        int[] full = new int[size * size];
        Arrays.fill(full, 0xFF224466);
        DynamicCatalogApi.IconAnalysis aFull = DynamicCatalogApi.analyzeIconPixels(full, size, size);
        check(aFull.alreadyFullBleed, "Full-bleed opaque icon marked alreadyFullBleed");
        check(aFull.minX == 0 && aFull.maxX == size - 1, "Full-bleed bounds span entire bitmap");

        // 2. Padded orange rounded tile with translucent baked drop-shadow trims shadow & samples orange edge
        int[] padded = new int[size * size];
        int orange = 0xFFEF6C00;
        for (int y = 8; y <= 55; y++) {
            for (int x = 8; x <= 55; x++) {
                boolean corner = (x < 12 || x > 51) && (y < 12 || y > 51);
                if (!corner) padded[y * size + x] = orange;
            }
        }
        // Baked translucent drop shadow below the tile (alpha = 70)
        for (int y = 56; y <= 60; y++) {
            for (int x = 10; x <= 53; x++) {
                padded[y * size + x] = 0x46000000;
            }
        }
        DynamicCatalogApi.IconAnalysis aPadded = DynamicCatalogApi.analyzeIconPixels(padded, size, size);
        check(!aPadded.alreadyFullBleed, "Padded icon with transparent corners needs normalization");
        check(aPadded.minX == 8 && aPadded.maxX == 55 && aPadded.minY == 8 && aPadded.maxY == 55,
                "Tight bounds trim both transparent outer padding and translucent drop shadow");
        check(aPadded.fillRatio > 0.85f, "Rounded solid tile has high opaque fill ratio");
        check(aPadded.edgeFillColor == orange, "Dominant edge fill color matches tile orange");

        // 3. Circular white icon samples white edge color so corners blend seamlessly into uniform square
        int[] circle = new int[size * size];
        double cx = 31.5, cy = 31.5, r = 24.0;
        for (int y = 0; y < size; y++) {
            for (int x = 0; x < size; x++) {
                double dx = x - cx, dy = y - cy;
                if (dx * dx + dy * dy <= r * r) {
                    circle[y * size + x] = 0xFFFFFFFF;
                }
            }
        }
        DynamicCatalogApi.IconAnalysis aCircle = DynamicCatalogApi.analyzeIconPixels(circle, size, size);
        check(!aCircle.alreadyFullBleed, "Circular icon requires corner fill normalization");
        check(aCircle.fillRatio >= 0.72f, "Solid circle satisfies solid-tile ratio (>= 0.70)");
        check(aCircle.edgeFillColor == 0xFFFFFFFF, "Circular white icon samples white edge fill");
    }

    private static void testVendorOverlayFilteringStremioUiAndContinueRevision() throws Exception {
        // 1. Vendor background/overlay services (Xiaomi TV Agent Service, MECOOL Droidlogic/SDT) must be ignored
        check(TvContextTracker.isSystemOverlayPackage("com.mediatek.tv.agent", ""),
                "MediaTek TV Agent Service treated as system overlay");
        check(TvContextTracker.isSystemOverlayPackage("com.droidlogic", ""),
                "Droidlogic System treated as system overlay");
        check(TvContextTracker.isSystemOverlayPackage("com.droidlogic.overlay", ""),
                "Droidlogic overlay treated as system overlay");
        check(TvContextTracker.isSystemOverlayPackage("com.sdt.globalkey", ""),
                "SDT globalkey daemon treated as system overlay");
        check(!TvContextTracker.isSystemOverlayPackage("com.stremio.one", ""),
                "Stremio is NOT a system overlay");
        check(!TvContextTracker.isSystemOverlayPackage("com.android.tv.settings", ""),
                "Android TV Settings is NOT a system overlay");
        check(!TvContextTracker.isSystemOverlayPackage("com.droidlogic.tv.settings", ""),
                "Droidlogic TV Settings is NOT a system overlay");
        check(!TvContextTracker.CATEGORY_VIDEO.equals(TvContextTracker.classifyAppCategory("com.mediatek.tv.agent")),
                "com.mediatek.tv.agent must NOT classify as video via .tv. substring");

        // 2. Stremio Compose bottom bar geometry matcher finds Subtitles button on both Series and Movies
        List<int[]> seriesBar = Arrays.asList(
                new int[]{44, 940, 140, 1036},   // Play
                new int[]{158, 940, 254, 1036},  // Next ep
                new int[]{272, 940, 368, 1036},  // Restart
                new int[]{420, 940, 516, 1036},  // Subtitles (after 52px divider gap)
                new int[]{534, 940, 630, 1036},  // Audio
                new int[]{648, 940, 744, 1036},  // Speed
                new int[]{762, 940, 858, 1036},  // Fit
                new int[]{910, 940, 1006, 1036}, // Streams (after divider 2)
                new int[]{1024, 940, 1120, 1036} // Episodes
        );
        check(StremioSubtitleAssist.findComposeSubtitleButtonIndex(seriesBar) == 3,
                "Series player HUD finds Subtitles button at index 3 (first after divider 1)");

        List<int[]> movieBar = Arrays.asList(
                new int[]{44, 940, 140, 1036},   // Play
                new int[]{158, 940, 254, 1036},  // Restart (no Next Ep button)
                new int[]{306, 940, 402, 1036},  // Subtitles (after 52px divider gap)
                new int[]{420, 940, 516, 1036},  // Audio
                new int[]{534, 940, 630, 1036},  // Speed
                new int[]{648, 940, 744, 1036},  // Fit
                new int[]{796, 940, 892, 1036}   // Streams
        );
        check(StremioSubtitleAssist.findComposeSubtitleButtonIndex(movieBar) == 2,
                "Movie player HUD finds Subtitles button at index 2 (first after divider 1)");

        // 3. StremioUiTracker zero-emoji stream text cleaning & clock parsing
        String cleanedBadge = StremioUiTracker.cleanStreamText("\u26A1 UHD \u2074\u1D37   \n\u231C\u1D21\u1D07\u0299-\u1D05\u029F\u231F\n\u25C6\u25C6\u25C6\u25C6\u25C6");
        check(cleanedBadge.contains("UHD 4K") && !cleanedBadge.contains("\u26A1") && !cleanedBadge.contains("\u25C6"),
                "cleanStreamText strips emojis/geometric clutter and normalizes 4K superscript: " + cleanedBadge);
        check(cleanedBadge.contains("WEB-DL"), "cleanStreamText normalizes small-caps WEB-DL: " + cleanedBadge);

        long[] pair = StremioUiTracker.parsePlayerClockPair(Arrays.asList("Only Murders", "01:17", "/", "29:09"));
        check(pair[0] == 77_000L && pair[1] == 1_749_000L, "parsePlayerClockPair parses 01:17 / 29:09");
        long[] hourPair = StremioUiTracker.parsePlayerClockPair(Arrays.asList("1:02:03 / 2:00:00"));
        check(hourPair[0] == 3_723_000L && hourPair[1] == 7_200_000L, "parsePlayerClockPair parses H:MM:SS");

        StremioUiTracker.StremioUiSnapshot snap = new StremioUiTracker.StremioUiSnapshot(
                StremioUiTracker.MODE_PLAYER, "", "", Collections.emptyList(), Collections.emptyList(),
                false, false, "Only Murders in the Building - S01E02", 77_000L, 1_749_000L, 123456L);
        String snapJson = snap.toJsonString();
        check(StremioUiTracker.extractCachedDurationFromJson(snapJson, "Only Murders in the Building") == 1_749_000L,
                "extractCachedDurationFromJson matches matching title");
        check(StremioUiTracker.extractCachedDurationFromJson(snapJson, "Breaking Bad") == 0L,
                "extractCachedDurationFromJson rejects mismatched title");

        // 4. Continue Watching revision fingerprint changes immediately when items reorder or update progress
        WatchNext.Item w1 = new WatchNext.Item("com.stremio.one", "Stremio", "Show A");
        w1.seasonNumber = 1;
        w1.episodeNumber = 2;
        w1.position = 100_000L;
        w1.duration = 1_000_000L;

        WatchNext.Item w2 = new WatchNext.Item("com.stremio.one", "Stremio", "Show B");
        w2.seasonNumber = 2;
        w2.episodeNumber = 5;
        w2.position = 200_000L;
        w2.duration = 1_000_000L;

        String revOrderAB = DynamicCatalogApi.buildHomeCatalogRevision(0, Arrays.asList(w1, w2), Collections.emptyList());
        String revOrderBA = DynamicCatalogApi.buildHomeCatalogRevision(0, Arrays.asList(w2, w1), Collections.emptyList());
        check(!revOrderAB.equals(revOrderBA), "Home catalog revision changes immediately when Continue Watching reorders");

        w1.episodeNumber = 3;
        String revEpChanged = DynamicCatalogApi.buildHomeCatalogRevision(0, Arrays.asList(w1, w2), Collections.emptyList());
        check(!revOrderAB.equals(revEpChanged), "Home catalog revision changes when episode number advances");

        // 5. Accessibility config must declare flagReportViewIds, flagIncludeNotImportantViews, and canPerformGestures
        try {
            String xml = new String(
                    Files.readAllBytes(new File("app/res/xml/remote_key_service.xml").toPath()),
                    java.nio.charset.StandardCharsets.UTF_8);
            check(xml.contains("flagReportViewIds"),
                    "remote_key_service.xml must include flagReportViewIds for Stremio stream scraping");
            check(xml.contains("flagIncludeNotImportantViews"),
                    "remote_key_service.xml must include flagIncludeNotImportantViews so Stremio containers are not pruned");
            check(xml.contains("flagRetrieveInteractiveWindows"),
                    "remote_key_service.xml must include flagRetrieveInteractiveWindows for overlay-safe window lookup");
            check(xml.contains("canPerformGestures=\"true\""),
                    "remote_key_service.xml must declare canPerformGestures=true for zero-ADB Compose delay tap fallback");
        } catch (Exception e) {
            check(false, "Failed to verify remote_key_service.xml: " + e.getMessage());
        }

        // 6. Stremio 1.14.1 floating top Delay bar target selector picks inner '-' (idx 1) and '+' (idx 3), never Play/Close (idx 0 / 4)
        List<int[]> delayBar5 = Arrays.asList(
                new int[]{636, 24, 732, 120},   // 0: Play/Pause (clickable=true)
                new int[]{776, 30, 860, 114},   // 1: '-' (clickable=false, focusable=true)
                new int[]{910, 56, 1010, 89},   // 2: "0.0s" readout
                new int[]{1060, 30, 1144, 114}, // 3: '+' (clickable=false, focusable=true)
                new int[]{1188, 24, 1284, 120}  // 4: Close/Reset (clickable=true)
        );
        check(StremioSubtitleAssist.findFloatingDelayStepTargetIndex(delayBar5, 2, false) == 1,
                "Floating delay bar decrease selects inner '-' node (idx 1), not Play/Pause (idx 0)");
        check(StremioSubtitleAssist.findFloatingDelayStepTargetIndex(delayBar5, 2, true) == 3,
                "Floating delay bar increase selects inner '+' node (idx 3), not Close/Reset (idx 4)");

        List<int[]> delayBar3 = Arrays.asList(
                new int[]{776, 30, 860, 114},
                new int[]{910, 56, 1010, 89},
                new int[]{1060, 30, 1144, 114}
        );
        check(StremioSubtitleAssist.findFloatingDelayStepTargetIndex(delayBar3, 1, false) == 0,
                "3-child floating delay bar decrease selects idx 0");
        check(StremioSubtitleAssist.findFloatingDelayStepTargetIndex(delayBar3, 1, true) == 2,
                "3-child floating delay bar increase selects idx 2");

        // 7. Subtitles button matcher rejects addon names like OpenSubtitles, and column selector guards against accidental Disabled clicks
        check(!StremioSubtitleAssist.isSubtitleButtonCandidate("OpenSubtitles v3+", "", ""),
                "isSubtitleButtonCandidate must reject OpenSubtitles addon track label");
        check(!StremioSubtitleAssist.isSubtitleButtonCandidate("SubDL", "", ""),
                "isSubtitleButtonCandidate must reject SubDL addon label");
        check(StremioSubtitleAssist.isDisableLabel("Disabled") && StremioSubtitleAssist.isDisableLabel("Off")
                        && !StremioSubtitleAssist.isDisableLabel("עברית"),
                "isDisableLabel accurately distinguishes Disable/Off from real languages");

        List<String> langCol = Arrays.asList("Disabled", "עברית", "English");
        check(StremioSubtitleAssist.selectModalColumnTargetIndex(langCol, "עברית", 1) == 1,
                "selectModalColumnTargetIndex matches exact Hebrew language");
        check(StremioSubtitleAssist.selectModalColumnTargetIndex(langCol, "French", 0) == -1,
                "selectModalColumnTargetIndex refuses fallback to Disabled (idx 0) when requested language is absent");
        check(StremioSubtitleAssist.selectModalColumnTargetIndex(langCol, "", 0) == -1,
                "selectModalColumnTargetIndex refuses empty-label index 0 Disabled click");
        check(StremioSubtitleAssist.selectModalColumnTargetIndex(langCol, "Disabled", 0) == 0,
                "selectModalColumnTargetIndex allows Disabled ONLY when explicitly requested");

        // 8. Stremio 1.14.1 Luq3 active-language toggle-off recovery & modal item bounds filter
        check(StremioSubtitleAssist.shouldReclickLanguageAfterToggleOff("עברית", 0),
                "Clicking Hebrew resulting in 0 tracks triggers automatic re-click recovery");
        check(StremioSubtitleAssist.shouldReclickLanguageAfterToggleOff("English", 0),
                "Clicking English resulting in 0 tracks triggers automatic re-click recovery");
        check(!StremioSubtitleAssist.shouldReclickLanguageAfterToggleOff("עברית", 2),
                "No re-click when Hebrew tracks are visible");
        check(!StremioSubtitleAssist.shouldReclickLanguageAfterToggleOff("Disabled", 0),
                "Never re-click Disabled when user explicitly disabled subtitles");
        check(StremioSubtitleAssist.isModalItemBounds(332, 536, 697, 620, 1920),
                "Accepts 365x84 Stremio Column 1 language row");
        check(StremioSubtitleAssist.isModalItemBounds(717, 452, 1203, 548, 1920),
                "Accepts 486x96 Stremio Column 2 track row");
        check(!StremioSubtitleAssist.isModalItemBounds(0, 108, 1920, 972, 1920),
                "Rejects full-screen modal backdrop scrim so BFS descends into language rows");

        // 9. Multiple subtitles of the same language sharing identical labels are preserved, disambiguated, and individually selectable
        List<StremioSubtitleAssist.TrackOption> dupTracks = StremioSubtitleAssist.disambiguateDuplicateTrackLabels(Arrays.asList(
                new StremioSubtitleAssist.TrackOption(0, "AIOStreams \u00B7 VTT", true),
                new StremioSubtitleAssist.TrackOption(1, "AIOStreams \u00B7 VTT", false),
                new StremioSubtitleAssist.TrackOption(2, "OpenSubtitles v3+ \u00B7 SRT", false),
                new StremioSubtitleAssist.TrackOption(3, "AIOStreams \u00B7 VTT", false)
        ));
        check(dupTracks.size() == 4, "All 4 same-language tracks are preserved without deduplicating away duplicates");
        check("AIOStreams \u00B7 VTT \u00B7 #1".equals(dupTracks.get(0).label), "First duplicate track labeled #1");
        check("AIOStreams \u00B7 VTT \u00B7 #2".equals(dupTracks.get(1).label), "Second duplicate track labeled #2");
        check("OpenSubtitles v3+ \u00B7 SRT".equals(dupTracks.get(2).label), "Unique track keeps clean label without #1");
        check("AIOStreams \u00B7 VTT \u00B7 #3".equals(dupTracks.get(3).label), "Third duplicate track labeled #3");

        List<String> rawCol2 = Arrays.asList("AIOStreams \u00B7 VTT", "AIOStreams \u00B7 VTT", "OpenSubtitles v3+ \u00B7 SRT", "AIOStreams \u00B7 VTT");
        check(StremioSubtitleAssist.selectModalColumnTargetIndex(rawCol2, "AIOStreams \u00B7 VTT \u00B7 #2", 1) == 1,
                "Selecting duplicate track #2 targets index 1, not index 0");
        check(StremioSubtitleAssist.selectModalColumnTargetIndex(rawCol2, "AIOStreams \u00B7 VTT \u00B7 #3", 3) == 3,
                "Selecting duplicate track #3 targets index 3");
        check(StremioSubtitleAssist.selectModalColumnTargetIndex(rawCol2, "AIOStreams \u00B7 VTT \u00B7 #3", -1) == 3,
                "Selecting duplicate track #3 by #N suffix works even without wantedIndex");
    }
}
