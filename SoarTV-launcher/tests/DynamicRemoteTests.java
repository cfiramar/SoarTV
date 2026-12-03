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
        System.out.println("DynamicRemoteTests: " + passed + " assertions passed");
    }

    private static void testTvContextTrackerClassificationAndRoundTrip() throws Exception {
        check(TvContextTracker.CATEGORY_LAUNCHER.equals(TvContextTracker.classifyAppCategory("io.soartv")),
                "SoarTV classified as launcher");
        check(TvContextTracker.CATEGORY_VIDEO.equals(TvContextTracker.classifyAppCategory("com.stremio.one")),
                "Stremio classified as video");
        check(TvContextTracker.CATEGORY_VIDEO.equals(TvContextTracker.classifyAppCategory("com.netflix.ninja")),
                "Netflix classified as video");
        check(TvContextTracker.CATEGORY_MUSIC.equals(TvContextTracker.classifyAppCategory("com.spotify.tv.android")),
                "Spotify classified as music");
        check(TvContextTracker.CATEGORY_SETTINGS.equals(TvContextTracker.classifyAppCategory("com.android.tv.settings")),
                "Android TV Settings classified as settings");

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
}
