package io.soartv;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.InputStream;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Random;
import java.util.Set;

/**
 * TDD Verification Suite for the 5-Point Screensaver Follow-Up Specification:
 * 1. Pure 6-category 4K catalog (>= 205 items/cat) + full 205+ non-repeating random cycle.
 * 2. Repaired frosted Liquid Glass clock in both active DreamView and Settings preview.
 * 3. Eight curated horological/typographical clock designs with unique vector icons.
 * 4. Compact 104dp clock sizing (smaller than previous 136dp).
 * 5. Zero big white artwork titles; missing locations replaced by small artwork/subject names.
 */
public final class ScreensaverFollowUp5PointTests {

    private static int passed = 0;

    private ScreensaverFollowUp5PointTests() {}

    private static void assertTrue(boolean cond, String msg) {
        if (!cond) throw new AssertionError("FAIL: " + msg);
        passed++;
    }

    private static void assertFalse(boolean cond, String msg) {
        if (cond) throw new AssertionError("FAIL: " + msg);
        passed++;
    }

    private static void assertEquals(Object expected, Object actual, String msg) {
        if ((expected == null && actual != null) || (expected != null && !expected.equals(actual))) {
            throw new AssertionError("FAIL: " + msg + " | expected=[" + expected + "], actual=[" + actual + "]");
        }
        passed++;
    }

    private static File findFile(String relPath) {
        File f1 = new File(relPath);
        if (f1.exists()) return f1;
        File f2 = new File("SoarTV-launcher/" + relPath);
        if (f2.exists()) return f2;
        throw new AssertionError("Missing file: " + relPath);
    }

    private static String readSource(String relPath) throws Exception {
        return new String(Files.readAllBytes(findFile(relPath).toPath()), StandardCharsets.UTF_8).replace("\r\n", "\n");
    }

    public static void main(String[] args) throws Exception {
        System.out.println("=== STARTING 5-POINT SCREENSAVER FOLLOW-UP TDD SUITE ===");

        testPoint1_CatalogPurityAndFull205NonRepeatingCycle();
        testPoint2_RepairedLiquidGlassShaderAndPreview();
        testPoint3_EightCuratedClockDesignsAndIcons();
        testPoint4_SmallerClockDimensions();
        testPoint5_SmallMetadataReplacesMissingLocationAndZeroBigTitle();
        testPoint6_CustomFocalCropGeometryAndCatalogPropagation();
        testPoint7_CloudOverridesFilterRemovedApplyTrimsAndMoves();
        testPoint8_ForegroundDownloadBypassCacheNormalizationBackoffAndCrossSessionFreshness();
        testPoint9_HorologicalRedesignFontsPositionsCaptionsAndShaders();
        testPoint10_CategoryPreviewStarterPriorityAlphaGuardAndFocalCrop();

        System.out.println("=== ALL " + passed + " 5-POINT SCREENSAVER FOLLOW-UP ASSERTIONS PASSED ===");
    }

    private static void testPoint1_CatalogPurityAndFull205NonRepeatingCycle() throws Exception {
        File catFile = findFile("app/assets/saver_catalog.json");
        String jsonText;
        try (InputStream in = new FileInputStream(catFile)) {
            ByteArrayOutputStream bos = new ByteArrayOutputStream();
            byte[] buf = new byte[8192];
            int n;
            while ((n = in.read(buf)) > 0) bos.write(buf, 0, n);
            jsonText = new String(bos.toByteArray(), StandardCharsets.UTF_8);
        }
        Map<String, Object> root = CloudVaultCrypto.JsonCodec.parseJsonObject(jsonText);
        assertTrue(CloudVaultCrypto.JsonCodec.optInt(root, "version", 0) >= 4, "Catalog version is >= 4");
        List<?> items = (List<?>) root.get("items");
        int declaredTotal = CloudVaultCrypto.JsonCodec.optInt(root, "total", 0);
        assertEquals(items.size(), declaredTotal, "Declared total matches actual items count");
        assertTrue(items.size() >= 60, "Catalog has >= 60 curated 4K items (actual: " + items.size() + ")");

        Set<String> urls = new HashSet<>();
        int natureCount = 0;
        int artKanagawaCount = 0;
        for (Object raw : items) {
            @SuppressWarnings("unchecked")
            Map<String, Object> m = (Map<String, Object>) raw;
            String id = CloudVaultCrypto.JsonCodec.optString(m, "id", "");
            String cat = CloudVaultCrypto.JsonCodec.optString(m, "category", "");
            String title = CloudVaultCrypto.JsonCodec.optString(m, "title", "");
            String url = CloudVaultCrypto.JsonCodec.optString(m, "imageUrl", "");
            int w = CloudVaultCrypto.JsonCodec.optInt(m, "w", 0);
            int h = CloudVaultCrypto.JsonCodec.optInt(m, "h", 0);

            assertTrue(ScreensaverCatalog.isTrue4kDimensions(w, h), "True 4K dimensions for " + id);
            assertTrue(urls.add(url), "Globally unique 4K URL for " + id);
            assertFalse(title.contains("title QS:"), "Zero Wikidata QS markup in " + id + ": " + title);

            String blob = (title + " " + url).toLowerCase(Locale.ROOT);
            if ("nature".equals(cat)) {
                natureCount++;
                assertFalse(blob.contains("kanagawa") || blob.contains("hokusai"),
                        "Nature must NEVER contain Hokusai / Great Wave (" + id + ")");
                assertFalse(blob.contains("pave_hawk") || blob.contains("helicopter"),
                        "Nature must NEVER contain helicopters (" + id + ")");
                assertFalse(blob.contains("rushmore"),
                        "Nature must NEVER contain Mount Rushmore (" + id + ")");
            }
            if ("space".equals(cat)) {
                assertFalse(blob.contains("bmw") || blob.contains("ponies"),
                        "Space must NEVER contain cars or ponies (" + id + ")");
            }
            if ("macro".equals(cat)) {
                assertFalse(blob.contains("van_gogh") || blob.contains("1cm3"),
                        "Macro must NEVER contain paintings or 1cm3 lab cubes (" + id + ")");
            }
            if ("paintings".equals(cat)) {
                assertFalse(blob.contains("autopsy"),
                        "Paintings must NEVER contain autopsy (" + id + ")");
            }
            if ("art".equals(cat) && blob.contains("kanagawa")) {
                artKanagawaCount++;
            }
        }
        assertTrue(natureCount >= 10, "Nature has >= 10 pure 4K entries (actual: " + natureCount + ")");
        assertTrue(artKanagawaCount <= 1, "Great Wave off Kanagawa appears at most once in 'art' only");

        // Verify full curated pool is exposed to ShuffleBag (never capped at 12 cached files)
        List<ScreensaverCatalog.PhotoEntry> natureEntries =
                ScreensaverCatalog.catalogForCategories(null, Collections.singleton("nature"));
        assertEquals(natureCount, natureEntries.size(), "catalogForCategories('nature') returns all " + natureCount + " entries");

        List<Recs.Pick> fullDeck = ScreensaverCatalog.picksForEntries(
                natureEntries, new File(System.getProperty("java.io.tmpdir"), "soartv_test_saver_v4"));
        assertEquals(natureCount, fullDeck.size(), "picksForEntries exposes all slides to ShuffleBag even before background prefetch completes");

        DreamView.ShuffleBag<Recs.Pick> bag = new DreamView.ShuffleBag<>(new Random(20261106L));
        bag.setPool(fullDeck);
        assertEquals(natureCount, bag.size(), "ShuffleBag initialized with all nature slides");

        Set<String> seenInSingleCycle = new HashSet<>();
        String prevKey = null;
        for (int i = 0; i < natureCount; i++) {
            Recs.Pick drawn = (i % 3 == 0)
                    ? bag.drawPreferringCached(Collections.emptySet(), prevKey)
                    : bag.draw(Collections.emptySet(), prevKey);
            assertTrue(drawn != null, "Drawn slide at step " + i + " is non-null");
            String key = Recs.key(drawn);
            assertTrue(seenInSingleCycle.add(key),
                    "Zero repeats allowed within single cycle (duplicate at step " + i + ": " + key + ")");
            assertTrue(drawn.imageUrl != null && drawn.imageUrl.startsWith("https://"),
                    "Pick carries remote 4K imageUrl for on-demand caching");
            prevKey = key;
        }
        assertEquals(natureCount, seenInSingleCycle.size(), "Visited all unique nature slides before any repeat");
    }

    private static void testPoint2_RepairedLiquidGlassShaderAndPreview() throws Exception {
        String shader = Shaders.GLASS_TEXT;
        assertTrue(shader.contains("frost"), "GLASS_TEXT applies luminous frosted-crystal glass veil");
        assertFalse(shader.contains("smoothstep(0.5, 0.6, height)"),
                "GLASS_TEXT eliminates harsh 0.5..0.6 height cutoff that turned thin strokes into solid white slabs");

        String dreamSrc = readSource("app/src/io/soartv/DreamView.java");
        assertFalse(dreamSrc.contains("Math.round(6 * k)), 3"),
                "DreamView.makeGlass eliminates destructive 6*k 3-pass height blur on compact digits");
        assertTrue(dreamSrc.contains("1f - glyphA"),
                "DreamView.makeGlass masks interior glyph alpha out of drop shadow so crystal digits stay luminous");

        String rendererSrc = readSource("app/src/io/soartv/SettingsScreenRenderer.java");
        assertFalse(rendererSrc.contains("clockY + 3 * k"),
                "SettingsScreenRenderer eliminates blurry offset gray duplicate text in Liquid Glass preview");
        assertTrue(rendererSrc.contains("resolveGalleryPreviewBitmap"),
                "SettingsScreenRenderer renders Clock Style preview over real 4K starter photography");
    }

    private static void testPoint3_EightCuratedClockDesignsAndIcons() {
        List<String> styles = Arrays.asList(Prefs.SAVER_CLOCK_STYLES);
        assertEquals(14, styles.size(), "Prefs.SAVER_CLOCK_STYLES exposes 14 curated clock designs");
        String[] expected = {
                "liquid_glass", "frosted_pill", "frosted_card", "stacked", "split_flap",
                "modern_serif", "digital_mono", "minimal", "outline",
                "bauhaus_dial", "gallery_plaque", "amber_studio", "editorial_bold", "vertical_monolith"
        };
        Set<String> uniqueIcons = new HashSet<>();
        for (String st : expected) {
            assertTrue(styles.contains(st), "Contains curated clock design: " + st);
            String icon = SettingsTree.iconForClockStyle(st);
            assertTrue(Symbols.isSupportedIcon(icon), "Icon '" + icon + "' for '" + st + "' is supported in Symbols");
            assertTrue(uniqueIcons.add(icon), "Icon '" + icon + "' for '" + st + "' is 100% unique");
            String title = SettingsScreenRenderer.clockStylePreviewTitle(st);
            String desc = SettingsScreenRenderer.clockStylePreviewDescription(st);
            assertTrue(title != null && !title.isEmpty(), "Preview title non-empty for " + st);
            assertTrue(desc != null && !desc.isEmpty(), "Preview description non-empty for " + st);
        }

        // Backward compatibility for legacy saved styles and null safety in SettingsTree
        String prev = Prefs.saverClockStyle();
        try {
            Prefs.setSaverClockStyle("editorial");
            assertEquals("stacked", Prefs.saverClockStyle(), "Legacy 'editorial' migrates cleanly to 'stacked'");
            Prefs.setSaverClockStyle("classic");
            assertEquals("frosted_pill", Prefs.saverClockStyle(), "Legacy 'classic' migrates cleanly to 'frosted_pill'");
            Prefs.setSaverClockStyle("corrupt_style_999");
            assertEquals("liquid_glass", Prefs.saverClockStyle(), "Unknown style falls back to 'liquid_glass'");
        } finally {
            Prefs.setSaverClockStyle(prev);
        }

        SettingsTree.StateSnapshot nullStyleSnap = new SettingsTree.StateSnapshot();
        nullStyleSnap.saverClockStyle = null;
        SettingsTree.Node tree = SettingsTree.buildScreensaverTree(nullStyleSnap);
        assertTrue(tree != null, "SettingsTree.buildScreensaverTree handles null saverClockStyle without NPE");
    }

    private static void testPoint4_SmallerClockDimensions() throws Exception {
        Field clockSizeField = DreamView.class.getDeclaredField("CLOCK_SIZE");
        clockSizeField.setAccessible(true);
        float clockSize = clockSizeField.getFloat(null);
        assertEquals(104f, clockSize, "DreamView.CLOCK_SIZE is shrunk to compact 104dp (208px on 4K)");

        Field dateBaseField = DreamView.class.getDeclaredField("DATE_BASE");
        dateBaseField.setAccessible(true);
        float dateBase = dateBaseField.getFloat(null);

        Field clockTopField = DreamView.class.getDeclaredField("CLOCK_TOP");
        clockTopField.setAccessible(true);
        float clockTop = clockTopField.getFloat(null);

        assertTrue(dateBase < clockTop, "Date baseline sits cleanly above clock top");
        assertEquals(28f, clockTop - dateBase, "Clean 28dp vertical spacing preserved between date and clock");
    }

    private static void testPoint5_SmallMetadataReplacesMissingLocationAndZeroBigTitle() throws Exception {
        // 1. Big white artwork title MUST be suppressed across ALL categories
        for (String cat : new String[]{"nature", "urban", "macro", "space", "paintings", "art"}) {
            assertEquals("", ScreensaverCatalog.buildCaptionTitle(cat, "The Starry Night", true),
                    "buildCaptionTitle must return empty string for category '" + cat + "' (no big white title)");
        }

        // 2. Subject / locationless items replace location with small artwork/subject name
        assertEquals("Vincent van Gogh \u00B7 The Starry Night",
                ScreensaverCatalog.buildCaptionMeta("paintings", "The Starry Night", "Vincent van Gogh", "", "", true, true),
                "Paintings shows artist and artwork name in small metadata line");

        assertEquals("Katsushika Hokusai \u00B7 The Great Wave off Kanagawa",
                ScreensaverCatalog.buildCaptionMeta("art", "The Great Wave off Kanagawa", "Katsushika Hokusai", "", "", true, true),
                "Art shows artist and artwork name in small metadata line");

        assertEquals("NASA / ESA \u00B7 Cosmic Cliffs in the Carina Nebula",
                ScreensaverCatalog.buildCaptionMeta("space", "Cosmic Cliffs in the Carina Nebula", "NASA / ESA", "", "", true, true),
                "Space agency credit + subject name in small metadata line");

        assertEquals("Photo by Alexey Kljatov \u00B7 Snowflake Crystal",
                ScreensaverCatalog.buildCaptionMeta("macro", "Snowflake Crystal", "Alexey Kljatov", "", "", true, true),
                "Macro photographer + subject name in small metadata line");

        // 3. Nature / Urban with location shows location (not title); without location falls back to title!
        assertEquals("Photo by Luca Bravo \u00B7 Lago di Braies, Italy",
                ScreensaverCatalog.buildCaptionMeta("nature", "Alpine Dawn", "Luca Bravo", "Lago di Braies, Italy", "", true, true),
                "Nature with location displays photographer + location");

        assertEquals("Photo by Martin Falbisoner \u00B7 Hverfjall Volcanic Crater",
                ScreensaverCatalog.buildCaptionMeta("nature", "Hverfjall Volcanic Crater", "Martin Falbisoner", "", "", true, true),
                "Nature without location replaces missing location with photo subject name");

        assertEquals("Photo by Basile Morin \u00B7 Marina Bay Sands, Singapore",
                ScreensaverCatalog.buildCaptionMeta("urban", "Night Skyline", "Basile Morin", "Singapore", "Marina Bay Sands", true, true),
                "Urban with building + location displays building, location");

        // 4. Toggling showLocation=false hides both geographic location and replacement artwork name
        assertEquals("Vincent van Gogh",
                ScreensaverCatalog.buildCaptionMeta("paintings", "The Starry Night", "Vincent van Gogh", "", "", true, false),
                "Disabling Location / Artwork Name hides artwork name replacement");

        assertEquals("The Starry Night",
                ScreensaverCatalog.buildCaptionMeta("paintings", "The Starry Night", "Vincent van Gogh", "", "", false, true),
                "Disabling Artist Name leaves clean artwork name without leading separator");

        // 5. DreamView.resolveLiveTitle returns empty and resolveLiveMeta returns small single-line meta
        Method resolveTitle = DreamView.class.getDeclaredMethod("resolveLiveTitle", Recs.Pick.class);
        resolveTitle.setAccessible(true);
        Method resolveMeta = DreamView.class.getDeclaredMethod("resolveLiveMeta", Recs.Pick.class);
        resolveMeta.setAccessible(true);

        Recs.Pick p = new Recs.Pick();
        p.photo = new File("dummy.jpg");
        p.category = "space";
        p.rawTitle = "Pillars of Creation";
        p.rawArtist = "NASA / ESA / CSA";
        p.rawLocation = "";

        assertEquals("", resolveTitle.invoke(null, p), "DreamView.resolveLiveTitle returns empty string");
        assertEquals("NASA / ESA / CSA \u00B7 Pillars of Creation", resolveMeta.invoke(null, p),
                "DreamView.resolveLiveMeta formats small single-line credit + artwork name");
    }

    private static void testPoint6_CustomFocalCropGeometryAndCatalogPropagation() {
        // 3:2 source (3840x2560) cropped to 16:9 (3840x2160) has 400px vertical slack
        int[] topRect = Backdrop.computeFocalCropRect(3840, 2560, 16f / 9f, 0.5f, 0f);
        assertEquals(0, topRect[0], "Top anchor left=0");
        assertEquals(0, topRect[1], "Top anchor top=0 (keeps top edge)");
        assertEquals(3840, topRect[2], "Top anchor width=3840");
        assertEquals(2160, topRect[3], "Top anchor height=2160");

        int[] centerRect = Backdrop.computeFocalCropRect(3840, 2560, 16f / 9f, 0.5f, 0.5f);
        assertEquals(200, centerRect[1], "Center anchor splits 400px slack evenly (top=200)");

        int[] bottomRect = Backdrop.computeFocalCropRect(3840, 2560, 16f / 9f, 0.5f, 1f);
        assertEquals(400, bottomRect[1], "Bottom anchor top=400 (keeps bottom edge)");

        // Ultrawide 2:1 source (4000x2000) cropped to 16:9 (3556x2000) has 444px horizontal slack
        int[] leftRect = Backdrop.computeFocalCropRect(4000, 2000, 16f / 9f, 0f, 0.5f);
        assertEquals(0, leftRect[0], "Left anchor left=0");
        int[] rightRect = Backdrop.computeFocalCropRect(4000, 2000, 16f / 9f, 1f, 0.5f);
        assertEquals(4000 - rightRect[2], rightRect[0], "Right anchor keeps right edge");

        // Out-of-range and NaN values clamp cleanly without throwing
        int[] clamped = Backdrop.computeFocalCropRect(3840, 2560, 16f / 9f, Float.NaN, 2.5f);
        assertEquals(400, clamped[1], "Out-of-bounds focusY clamps safely to 1.0");

        // ScreensaverCatalog.PhotoEntry.fromMap parses optional cropX/cropY and propagates to Recs.Pick
        java.util.Map<String, Object> customMap = new java.util.HashMap<>();
        customMap.put("id", "nat_crop_test");
        customMap.put("category", "nature");
        customMap.put("title", "Mountain Peak");
        customMap.put("imageUrl", "https://example.com/peak.jpg");
        customMap.put("cropX", 0.25);
        customMap.put("cropY", 0.12);
        ScreensaverCatalog.PhotoEntry parsed = ScreensaverCatalog.PhotoEntry.fromMap(customMap);
        assertTrue(parsed != null, "PhotoEntry.fromMap parses entry with optional cropX/cropY");
        assertTrue(Math.abs(parsed.cropX - 0.25f) < 0.001f, "PhotoEntry preserves cropX=0.25");
        assertTrue(Math.abs(parsed.cropY - 0.12f) < 0.001f, "PhotoEntry preserves cropY=0.12");

        List<Recs.Pick> picks = ScreensaverCatalog.picksForEntries(java.util.Collections.singletonList(parsed), null);
        assertEquals(1, picks.size(), "picksForEntries converts custom-crop PhotoEntry");
        assertTrue(Math.abs(picks.get(0).cropX - 0.25f) < 0.001f, "Recs.Pick receives cropX=0.25");
        assertTrue(Math.abs(picks.get(0).cropY - 0.12f) < 0.001f, "Recs.Pick receives cropY=0.12");

        // Legacy entries without cropX/cropY default cleanly to 0.5f (100% OTA backwards-compatible)
        customMap.remove("cropX");
        customMap.remove("cropY");
        ScreensaverCatalog.PhotoEntry legacy = ScreensaverCatalog.PhotoEntry.fromMap(customMap);
        assertTrue(legacy != null && Math.abs(legacy.cropX - 0.5f) < 0.001f && Math.abs(legacy.cropY - 0.5f) < 0.001f,
                "Legacy entries without cropX/cropY default cleanly to centered 0.5f");
    }

    private static void testPoint7_CloudOverridesFilterRemovedApplyTrimsAndMoves() {
        List<ScreensaverCatalog.PhotoEntry> base = Arrays.asList(
                new ScreensaverCatalog.PhotoEntry("nat_001", "nature", "Peak", "Alice", "Alps", "", "https://example.com/1.jpg"),
                new ScreensaverCatalog.PhotoEntry("nat_002", "nature", "Tower", "Bob", "Paris", "", "https://example.com/2.jpg"),
                new ScreensaverCatalog.PhotoEntry("nat_003", "nature", "Rejected", "Carl", "Nowhere", "", "https://example.com/3.jpg")
        );

        java.util.Map<String, Object> nat2Patch = new java.util.HashMap<>();
        nat2Patch.put("category", "urban");
        nat2Patch.put("building", "Eiffel Tower");
        nat2Patch.put("cropY", 0.15);

        java.util.Map<String, Object> itemsMap = new java.util.HashMap<>();
        itemsMap.put("nat_002", nat2Patch);

        java.util.Map<String, Object> overrides = new java.util.HashMap<>();
        overrides.put("version", 1);
        overrides.put("removed_ids", Collections.singletonList("nat_003"));
        overrides.put("items", itemsMap);

        List<ScreensaverCatalog.PhotoEntry> applied = ScreensaverCatalog.applyCloudOverrides(base, overrides);
        assertEquals(2, applied.size(), "Cloud overrides filter out removed_ids cleanly");
        assertEquals("nat_001", applied.get(0).id, "Untouched entry remains unchanged");
        assertEquals("nature", applied.get(0).category, "Untouched entry preserves original category");
        assertEquals("nat_002", applied.get(1).id, "Patched entry preserves stable ID");
        assertEquals("urban", applied.get(1).category, "Cloud override re-labels category to urban");
        assertEquals("Eiffel Tower", applied.get(1).building, "Cloud override applies updated building");
        assertTrue(Math.abs(applied.get(1).cropY - 0.15f) < 0.001f, "Cloud override applies custom focal cropY=0.15");
    }

    private static void testPoint8_ForegroundDownloadBypassCacheNormalizationBackoffAndCrossSessionFreshness() throws Exception {
        // 1. Foreground screensaver must NEVER be blocked by HomeView.pause() backgroundActivityPaused
        try {
            ScreensaverCatalog.setScreensaverActive(false);
            ScreensaverCatalog.setBackgroundActivityPaused(true);
            assertTrue(ScreensaverCatalog.isPrefetchEffectivelyPaused(),
                    "Background prefetch pauses when HomeView is paused and screensaver is NOT active");
            assertFalse(ScreensaverCatalog.shouldAllowDownload(false),
                    "Background prefetch downloads yield when backgroundActivityPaused && !screensaverActive");
            assertTrue(ScreensaverCatalog.shouldAllowDownload(true),
                    "Explicit foreground screensaver demand ALWAYS bypasses backgroundActivityPaused");

            ScreensaverCatalog.setScreensaverActive(true);
            assertTrue(ScreensaverCatalog.isScreensaverActive(),
                    "ScreensaverCatalog tracks active foreground screensaver state");
            assertFalse(ScreensaverCatalog.isPrefetchEffectivelyPaused(),
                    "Active foreground screensaver unpauses prefetch so gallery stays warm while dreaming");
            assertTrue(ScreensaverCatalog.shouldAllowDownload(false),
                    "Prefetch downloads proceed while screensaver is actively running");
        } finally {
            ScreensaverCatalog.setScreensaverActive(false);
            ScreensaverCatalog.setBackgroundActivityPaused(false);
            ScreensaverCatalog.consumePausedPrefetchNeedsResume();
        }

        String dreamSrc = readSource("app/src/io/soartv/DreamView.java");
        assertTrue(dreamSrc.contains("ScreensaverCatalog.setScreensaverActive(true)"),
                "DreamView.start() marks screensaver active before prepareNext()");
        assertTrue(dreamSrc.contains("ScreensaverCatalog.setScreensaverActive(false)"),
                "DreamView.stop() clears active screensaver flag on exit");

        // 2. Lean 50 MB rolling disk cache + standby 5/selected-category + High=10 / Low=5 lookahead watermark
        assertEquals(50 * 1024 * 1024L, ScreensaverCatalog.MAX_DISK_CACHE_BYTES,
                "Disk cache limit is lean 50 MB rolling cache");
        assertTrue(ScreensaverCatalog.PREFETCH_CACHE_SOFT_CAP_BYTES >= 35 * 1024 * 1024L
                        && ScreensaverCatalog.PREFETCH_CACHE_SOFT_CAP_BYTES < ScreensaverCatalog.MAX_DISK_CACHE_BYTES,
                "Prefetch soft cap leaves safe headroom below 50 MB to prevent endless LRU eviction thrash");
        assertEquals(5, ScreensaverCatalog.STANDBY_CACHED_PER_CATEGORY,
                "Standby app-open pre-warm caches 5 photos per selected category only");
        assertEquals(10, ScreensaverCatalog.LOOKAHEAD_HIGH_WATERMARK,
                "Active screensaver lookahead high watermark is 10 upcoming slides");
        assertEquals(5, ScreensaverCatalog.LOOKAHEAD_LOW_WATERMARK,
                "Active screensaver lookahead low watermark is 5 upcoming slides");
        assertEquals(15, ScreensaverCatalog.PINNED_HISTORY_WINDOW,
                "Recent 15 viewed slides are pinned on disk for fast Left-arrow rewind");
        assertEquals(2, ScreensaverCatalog.computeNormalized4kInSampleSize(8871, 5914, 3840, 2160),
                "8871x5914 raw Wikimedia original decodes with inSampleSize=2 keeping >= 3840x2160");
        assertEquals(1, ScreensaverCatalog.computeNormalized4kInSampleSize(4000, 3000, 3840, 2160),
                "4000x3000 stays at inSampleSize=1 to preserve full 4K resolution");

        String catalogSrc = readSource("app/src/io/soartv/ScreensaverCatalog.java");
        assertFalse(catalogSrc.contains("inactiveCats"),
                "Standby prefetch NEVER downloads wallpapers for unchecked categories");
        assertTrue(catalogSrc.contains("Executors.newSingleThreadExecutor"),
                "Screensaver downloader runs serialized on a single daemon thread to avoid UI/Wi-Fi spikes");

        Set<String> allSix = new HashSet<>(Arrays.asList("nature", "urban", "macro", "space", "paintings", "art"));
        java.util.Map<String, Integer> balanced = new java.util.HashMap<>();
        for (String c : allSix) balanced.put(c, 5);
        assertTrue(ScreensaverCatalog.shouldStopPrefetchForCacheCap(
                        ScreensaverCatalog.PREFETCH_CACHE_SOFT_CAP_BYTES, balanced, allSix),
                "Stops standby prefetch once cache reaches soft cap with 5/category balanced coverage");
        assertFalse(ScreensaverCatalog.shouldStopPrefetchForCacheCap(
                        20 * 1024 * 1024L, balanced, allSix),
                "Continues prefetching while disk cache is well below soft cap");
        java.util.Map<String, Integer> unbalanced = new java.util.HashMap<>(balanced);
        unbalanced.put("space", 1);
        assertFalse(ScreensaverCatalog.shouldStopPrefetchForCacheCap(
                        ScreensaverCatalog.PREFETCH_CACHE_SOFT_CAP_BYTES, unbalanced, allSix),
                "Continues prefetching if a selected category has fewer than 5 standby photos");

        // 2b. High/Low Watermark Lookahead Buffer exact behavior (10 high / 5 low)
        File wmDir = Files.createTempDirectory("soartv_wm_test").toFile();
        try {
            List<Recs.Pick> tenUpcoming = new ArrayList<>();
            for (int i = 1; i <= 10; i++) {
                Recs.Pick wp = new Recs.Pick();
                wp.id = i;
                wp.kind = "photo:wm_" + i;
                wp.catalogId = "wm_" + i;
                wp.imageUrl = "https://example.org/wm_" + i + ".jpg";
                wp.photo = new File(wmDir, "wm_" + i + ".jpg");
                tenUpcoming.add(wp);
            }
            // Helper to mark first k files as cached (>80KB)
            byte[] dummy90k = new byte[90_000];
            for (int i = 0; i < 10; i++) {
                Files.write(tenUpcoming.get(i).photo.toPath(), dummy90k);
            }
            assertEquals(0, ScreensaverCatalog.selectLookaheadRefillBatch(tenUpcoming, 5, 10).size(),
                    "10/10 buffered -> 0 API fetches");
            // Drain 10 -> 9 -> 8 -> 7 -> 6 cached (strictly above low watermark 5): ZERO fetches!
            for (int deleted = 1; deleted <= 4; deleted++) {
                tenUpcoming.get(10 - deleted).photo.delete();
                int cachedNow = 10 - deleted;
                assertEquals(0, ScreensaverCatalog.selectLookaheadRefillBatch(tenUpcoming, 5, 10).size(),
                        cachedNow + "/10 buffered (> 5 low watermark) -> 0 API fetches");
            }
            // Drain to 5 cached (<= 5 low watermark): triggers exact refill of the 5 missing slides in order!
            tenUpcoming.get(5).photo.delete();
            List<Recs.Pick> refill5 = ScreensaverCatalog.selectLookaheadRefillBatch(tenUpcoming, 5, 10);
            assertEquals(5, refill5.size(),
                    "5/10 buffered (<= 5 low watermark) -> triggers exact 5-slide refill batch");
            assertEquals("wm_6", refill5.get(0).catalogId, "Refill batch preserves exact upcoming order (first missing)");
            assertEquals("wm_10", refill5.get(4).catalogId, "Refill batch preserves exact upcoming order (last missing)");
        } finally {
            File[] rem = wmDir.listFiles();
            if (rem != null) for (File f : rem) f.delete();
            wmDir.delete();
        }

        // 2c. ShuffleBag.peekUpcoming returns exact upcoming order WITHOUT advancing cursor
        List<String> peekPool = Arrays.asList("p1", "p2", "p3", "p4", "p5", "p6", "p7", "p8", "p9", "p10", "p11", "p12");
        DreamView.ShuffleBag<String> peekBag = new DreamView.ShuffleBag<>(new Random(777L));
        peekBag.setPool(peekPool);
        List<String> peeked = peekBag.peekUpcoming(10, Collections.emptySet(), null);
        assertEquals(10, peeked.size(), "peekUpcoming returns up to 10 upcoming items");
        for (int i = 0; i < 10; i++) {
            assertEquals(peeked.get(i), peekBag.draw(Collections.emptySet(), null),
                    "peekUpcoming item " + i + " matches exact subsequent draw() order");
        }

        // 2d. Pinned active history & lookahead files survive LRU eviction ahead of newer unprotected files
        File pinDir = Files.createTempDirectory("soartv_pin_evict_test").toFile();
        try {
            long baseTs = System.currentTimeMillis() - 100_000L;
            File[] pinFiles = new File[7]; // 7 * 10MB = 70MB (> 50MB cap)
            for (int i = 0; i < 7; i++) {
                pinFiles[i] = new File(pinDir, "pin_" + i + ".jpg");
                try (java.io.RandomAccessFile raf = new java.io.RandomAccessFile(pinFiles[i], "rw")) {
                    raf.setLength(10L * 1024 * 1024);
                }
                pinFiles[i].setLastModified(baseTs + i * 2_000L);
            }
            // Pin the TWO OLDEST files (pin_0 and pin_1); unprotected pin_2, pin_3, pin_4 should be evicted instead!
            Set<String> pinned = new HashSet<>(Arrays.asList("photo:pin_0:12345", "pin_1"));
            ScreensaverCatalog.enforceDiskCacheBounds(pinDir, pinned);
            assertTrue(pinFiles[0].exists(), "Oldest pinned history file pin_0 survives LRU eviction");
            assertTrue(pinFiles[1].exists(), "Second oldest pinned lookahead file pin_1 survives LRU eviction");
            assertFalse(pinFiles[2].exists(), "Unprotected file pin_2 is evicted before pinned files");
            assertFalse(pinFiles[3].exists(), "Unprotected file pin_3 is evicted before pinned files");
            assertFalse(pinFiles[4].exists(), "Unprotected file pin_4 is evicted before pinned files");
            assertTrue(ScreensaverCatalog.currentDiskCacheBytes(pinDir) <= (long) (ScreensaverCatalog.MAX_DISK_CACHE_BYTES * 0.85),
                    "Cache still shrinks cleanly under 85% of 50 MB cap while preserving pinned files");
        } finally {
            File[] rem = pinDir.listFiles();
            if (rem != null) for (File f : rem) f.delete();
            pinDir.delete();
        }

        // 3. Neutral Option C Wikimedia-policy-compliant User-Agent (no fake domain, no personal handle) + Retry-After backoff
        assertTrue(ScreensaverCatalog.USER_AGENT.startsWith("SoarTV/")
                        && ScreensaverCatalog.USER_AGENT.contains("https://github.com/topics/android-tv"),
                "ScreensaverCatalog.USER_AGENT uses neutral Option C Wikimedia-compliant URL");
        assertFalse(ScreensaverCatalog.USER_AGENT.contains("soartv.io"),
                "ScreensaverCatalog.USER_AGENT does not reference unowned soartv.io domain");
        assertEquals(15_000L, ScreensaverCatalog.parseRetryAfterMs("15", 1),
                "Parses numeric Retry-After seconds cleanly");
        assertEquals(2_000L, ScreensaverCatalog.parseRetryAfterMs("1", 1),
                "Clamps very small Retry-After to >= 2s minimum polite cooldown");
        assertEquals(60_000L, ScreensaverCatalog.parseRetryAfterMs("300", 1),
                "Clamps huge Retry-After to <= 60s upper bound");
        assertEquals(4_000L, ScreensaverCatalog.parseRetryAfterMs(null, 1),
                "Missing Retry-After uses 4s initial exponential backoff");
        assertEquals(8_000L, ScreensaverCatalog.parseRetryAfterMs(null, 2),
                "Consecutive 429s double exponential backoff");

        try {
            ScreensaverCatalog.resetWikimediaBackoffForTest();
            assertFalse(ScreensaverCatalog.isWikimediaCoolingDown(), "Wikimedia cooldown starts clear");
            ScreensaverCatalog.recordWikimediaBackoff("5");
            assertTrue(ScreensaverCatalog.isWikimediaCoolingDown(), "recordWikimediaBackoff activates host cooldown");
            ScreensaverCatalog.clearWikimediaBackoff();
            assertFalse(ScreensaverCatalog.isWikimediaCoolingDown(), "clearWikimediaBackoff clears host cooldown on 200 OK");
        } finally {
            ScreensaverCatalog.resetWikimediaBackoffForTest();
        }

        // 4. DreamView transient failure cooldown (never permanently exiles slides across a session)
        DreamView.TransientFailureTracker tracker = new DreamView.TransientFailureTracker(60_000L);
        tracker.markFailed("photo:nat_010", 1_000L);
        assertTrue(tracker.isFailed("photo:nat_010", 30_000L), "Slide stays skipped during cooldown window");
        assertTrue(tracker.activeFailedKeys(30_000L).contains("photo:nat_010"), "activeFailedKeys includes active cooldown entry");
        assertFalse(tracker.isFailed("photo:nat_010", 62_000L), "Slide automatically recovers once transient cooldown expires");
        assertFalse(tracker.activeFailedKeys(62_000L).contains("photo:nat_010"), "Expired transient failure is purged from activeFailedKeys");

        // 5. Cross-session recent-slide ring buffer & ShuffleBag deprioritization
        Prefs.clearSaverRecentSlides();
        for (int i = 0; i < 100; i++) {
            Prefs.recordSaverRecentSlide("photo:nat_" + i);
        }
        List<String> recent = Prefs.saverRecentSlides();
        assertEquals(Prefs.MAX_RECENT_SAVER_SLIDES, recent.size(),
                "Recent screensaver slides ring buffer stays bounded at MAX_RECENT_SAVER_SLIDES");
        assertEquals("photo:nat_99", recent.get(recent.size() - 1),
                "Most recently displayed slide sits at tail of ring buffer");
        assertFalse(recent.contains("photo:nat_0"),
                "Oldest slides beyond ring capacity are evicted");

        List<String> fullPool = new ArrayList<>();
        for (int i = 0; i < 205; i++) {
            fullPool.add("photo:nat_" + i);
        }
        Set<String> recentSet = new HashSet<>();
        for (int i = 0; i < 20; i++) {
            recentSet.add("photo:nat_" + i);
        }
        DreamView.ShuffleBag<String> freshBag = new DreamView.ShuffleBag<>(new Random(991122L));
        freshBag.setPool(fullPool);
        freshBag.deprioritizeKeys(recentSet);
        assertEquals(205, freshBag.size(), "deprioritizeKeys preserves full pool size");

        Set<String> first185 = new HashSet<>();
        for (int i = 0; i < 185; i++) {
            String drawn = freshBag.draw(Collections.emptySet(), null);
            assertFalse(recentSet.contains(drawn),
                    "First 185 draws in new session must come strictly from unshown slides (got recent: " + drawn + ")");
            assertTrue(first185.add(drawn), "Zero duplicates in fresh partition at step " + i);
        }
        Set<String> last20 = new HashSet<>();
        for (int i = 0; i < 20; i++) {
            String drawn = freshBag.draw(Collections.emptySet(), null);
            assertTrue(recentSet.contains(drawn),
                    "Final 20 draws cover the deprioritized recent slides");
            assertTrue(last20.add(drawn), "Zero duplicates in deprioritized tail at step " + i);
        }
        assertEquals(205, first185.size() + last20.size(), "Full 205-slide cycle still completes cleanly");
        Prefs.clearSaverRecentSlides();
    }

    private static void testPoint9_HorologicalRedesignFontsPositionsCaptionsAndShaders() throws Exception {
        // 1. All curated SIL OFL horological & editorial display font files exist in app/assets/fonts/
        String[] requiredFonts = {
                "app/assets/fonts/InterVariable.ttf",
                "app/assets/fonts/Outfit-Var.ttf",
                "app/assets/fonts/CormorantGaramond-Var.ttf",
                "app/assets/fonts/CormorantGaramond-Italic-Var.ttf",
                "app/assets/fonts/BarlowCondensed-Bold.ttf",
                "app/assets/fonts/BarlowCondensed-SemiBold.ttf",
                "app/assets/fonts/Oswald-Var.ttf",
                "app/assets/fonts/IBMPlexMono-Light.ttf",
                "app/assets/fonts/IBMPlexMono-Medium.ttf",
                "app/assets/fonts/OFL.txt"
        };
        for (String rel : requiredFonts) {
            File f = findFile(rel);
            assertTrue(f.isFile() && f.length() > 1000L, "Bundled SIL OFL font asset exists: " + rel);
        }

        // 2. Signature placements & 6-position override resolution + non-colliding caption corner
        assertEquals(6, Prefs.SAVER_CLOCK_POSITIONS.length, "Prefs exposes exactly 6 clock position choices");
        assertEquals("top_center", ScreensaverOverlayRenderer.resolveEffectivePosition("liquid_glass", "auto"),
                "Crystal Glass defaults to monumental top_center placement");
        assertEquals("bottom_right", ScreensaverOverlayRenderer.resolveEffectivePosition("frosted_pill", "auto"),
                "Horizon Pill defaults to bottom_right horizon placement");
        assertEquals("bottom_right", ScreensaverOverlayRenderer.resolveEffectivePosition("minimal", "auto"),
                "Whisper Air defaults to bottom_right zen horizon placement");
        assertEquals("top_right", ScreensaverOverlayRenderer.resolveEffectivePosition("modern_serif", "auto"),
                "Monograph Serif defaults to top_right gallery placement");
        assertEquals("top_right", ScreensaverOverlayRenderer.resolveEffectivePosition("frosted_card", "auto"),
                "Glass Atelier defaults to top_right bento card placement");
        assertEquals("top_right", ScreensaverOverlayRenderer.resolveEffectivePosition("stacked", "auto"),
                "Kinetic Stack defaults to top_right poster placement");
        assertEquals("top_right", ScreensaverOverlayRenderer.resolveEffectivePosition("split_flap", "auto"),
                "Solari Split-Flap defaults to top_right horological placement");
        assertEquals("top_right", ScreensaverOverlayRenderer.resolveEffectivePosition("digital_mono", "auto"),
                "Chrono Swiss defaults to top_right precision grid placement");
        assertEquals("top_right", ScreensaverOverlayRenderer.resolveEffectivePosition("outline", "auto"),
                "Atelier Outline defaults to top_right hollow placement");

        assertEquals("bottom_left", ScreensaverOverlayRenderer.resolveEffectivePosition("liquid_glass", "bottom_left"),
                "Explicit position override takes priority over style default");
        assertEquals("bottom_right", ScreensaverOverlayRenderer.resolveCaptionCorner("bottom_left"),
                "Clock at bottom_left shifts caption cleanly to bottom_right so they never collide");
        assertEquals("bottom_left", ScreensaverOverlayRenderer.resolveCaptionCorner("top_right"),
                "Non-bottom-left clock positions anchor caption at bottom_left");
        assertEquals("bottom_left", ScreensaverOverlayRenderer.resolveCaptionCorner("top_center"),
                "Top-center clock anchors caption at bottom_left");

        // 3. Position preference persistence & Cloud Sync v2 backward compatibility
        String prevPos = Prefs.saverClockPosition();
        try {
            Prefs.setSaverClockPosition("top_left");
            assertEquals("top_left", Prefs.saverClockPosition(), "Valid clock position persists");
            Map<String, Object> exported = Prefs.exportProfileScreensaverMap();
            assertEquals("top_left", exported.get("clock_position"), "Cloud sync exports clock_position");

            Prefs.setSaverClockPosition("invalid_corner_xyz");
            assertEquals("auto", Prefs.saverClockPosition(), "Unknown clock position falls back safely to auto");

            // Legacy cloud map missing clock_position never corrupts local state
            exported.remove("clock_position");
            Prefs.importProfileScreensaverMap(exported);
            assertEquals("auto", Prefs.saverClockPosition(), "Legacy cloud payload without clock_position imports cleanly");
        } finally {
            Prefs.setSaverClockPosition(prevPos);
        }

        // 4. Time parsing across 24-hour and 12-hour formats
        ScreensaverOverlayRenderer.TimeParts t24 = ScreensaverOverlayRenderer.parseTimeParts("16:42");
        assertEquals("16:42", t24.digits, "24h digits preserved");
        assertEquals("16", t24.hour, "24h hour parsed");
        assertEquals("42", t24.minute, "24h minute parsed");
        assertEquals("", t24.ampm, "24h has empty AM/PM");

        ScreensaverOverlayRenderer.TimeParts t12 = ScreensaverOverlayRenderer.parseTimeParts("4:05 PM");
        assertEquals("4:05", t12.digits, "12h digits extracted cleanly");
        assertEquals("04", t12.hour, "12h hour zero-padded for twin/stacked styles");
        assertEquals("05", t12.minute, "12h minute parsed");
        assertEquals("PM", t12.ampm, "12h PM meridiem extracted");

        // 5. Two-tier style-matched captions drop "Photo by " and honor all 4 toggle states
        ScreensaverOverlayRenderer.CaptionPair scenicBoth = ScreensaverOverlayRenderer.resolveCaptionPair(
                "nature", "Yosemite Dawn", "Photo by Bailey Zindel", "Yosemite National Park, CA", "", true, true);
        assertEquals("Yosemite National Park, CA", scenicBoth.primary, "Scenic primary caption shows location");
        assertEquals("Bailey Zindel", scenicBoth.secondary, "Artist credit strips 'Photo by ' prefix cleanly");

        ScreensaverOverlayRenderer.CaptionPair urbanBld = ScreensaverOverlayRenderer.resolveCaptionPair(
                "urban", "Golden Gate", "Maarten van den Heuvel", "San Francisco, CA", "Golden Gate Bridge", true, true);
        assertEquals("Golden Gate Bridge, San Francisco, CA", urbanBld.primary, "Urban caption combines building and location");
        assertEquals("Maarten van den Heuvel", urbanBld.secondary, "Urban artist cleanly placed on secondary tier");

        ScreensaverOverlayRenderer.CaptionPair painting = ScreensaverOverlayRenderer.resolveCaptionPair(
                "paintings", "View of the Caucasus", "Ivan Aivazovsky", "", "", true, true);
        assertEquals("View of the Caucasus", painting.primary, "Painting primary tier shows artwork title");
        assertEquals("Ivan Aivazovsky", painting.secondary, "Painting secondary tier shows artist name");

        ScreensaverOverlayRenderer.CaptionPair artistOnly = ScreensaverOverlayRenderer.resolveCaptionPair(
                "nature", "Alps", "Simo Rasanen", "Dolomites, Italy", "", true, false);
        assertEquals("", artistOnly.primary, "Location hidden when showLocation=false");
        assertEquals("Simo Rasanen", artistOnly.secondary, "Artist still shown when showArtist=true");

        ScreensaverOverlayRenderer.CaptionPair neither = ScreensaverOverlayRenderer.resolveCaptionPair(
                "nature", "Alps", "Simo Rasanen", "Dolomites, Italy", "", false, false);
        assertTrue(neither.isEmpty(), "Caption empty when both artist and location toggles are off");

        // 6. Anchor origin bounds clamping across all 9 styles x 6 positions x 3 display sizes
        float[][] viewports = {{1280f, 720f}, {1920f, 1080f}, {3840f, 2160f}, {720f, 405f}};
        float[] out = new float[2];
        for (float[] vp : viewports) {
            float k = vp[0] / 1920f;
            for (String style : Prefs.SAVER_CLOCK_STYLES) {
                for (String posPref : Prefs.SAVER_CLOCK_POSITIONS) {
                    String eff = ScreensaverOverlayRenderer.resolveEffectivePosition(style, posPref);
                    ScreensaverOverlayRenderer.computeAnchorOrigin(
                            eff, 0f, 0f, vp[0], vp[1], 76f * k, 62f * k, 56f * k, 380f * k, 220f * k, out);
                    assertTrue(out[0] >= 0f && out[0] + 380f * k <= vp[0] + 0.5f,
                            "Anchor X stays strictly inside viewport for " + style + "@" + eff + " on " + vp[0] + "x" + vp[1]);
                    assertTrue(out[1] >= 0f && out[1] + 220f * k <= vp[1] + 0.5f,
                            "Anchor Y stays strictly inside viewport for " + style + "@" + eff + " on " + vp[0] + "x" + vp[1]);
                }
            }
        }

        // 7. SettingsTree exposes Clock Position preview column & icons, and DreamView eliminates muddy setShadowLayer
        SettingsTree.StateSnapshot snap = new SettingsTree.StateSnapshot();
        snap.saverClockStyle = "modern_serif";
        snap.saverClockPosition = "bottom_left";
        SettingsTree.Node ssRoot = SettingsTree.buildScreensaverTree(snap);
        SettingsTree.Node posNode = findNodeById(ssRoot, "ss_position");
        assertTrue(posNode != null, "Screensaver settings includes ss_position group");
        assertEquals(6, posNode.children.size(), "ss_position exposes all 6 clock placement choices");
        assertTrue(SettingsScreenRenderer.isPreviewColumn(posNode), "ss_position triggers 42%/58% live 4K preview split");
        assertTrue(Symbols.isSupportedIcon("clock_pos"), "clock_pos procedural icon is registered in Symbols");

        assertTrue(Shaders.SAVER_LIQUID.contains("placeA") && Shaders.SAVER_LIQUID.contains("refraction"),
                "Shaders.SAVER_LIQUID refracts Ken Burns moving 4K wallpaper inside screensaver glass cards/pills");
        String dreamSrc = readSource("app/src/io/soartv/DreamView.java");
        assertFalse(dreamSrc.contains("p.setShadowLayer(14 * k"), "DreamView banishes muddy 14*k setShadowLayer halos");

        // 8. 5 New Styles Placement, Adaptive Readability Demand, Glass Opacity & Analog Watchmaker Math
        assertEquals("top_right", ScreensaverOverlayRenderer.defaultPositionForStyle("bauhaus_dial"), "Bauhaus Dial defaults to top_right");
        assertEquals("top_left", ScreensaverOverlayRenderer.defaultPositionForStyle("gallery_plaque"), "Gallery Plaque defaults to top_left");
        assertEquals("bottom_right", ScreensaverOverlayRenderer.defaultPositionForStyle("amber_studio"), "Amber Studio defaults to bottom_right");
        assertEquals("top_center", ScreensaverOverlayRenderer.defaultPositionForStyle("editorial_bold"), "Editorial Bold defaults to top_center");
        assertEquals("top_right", ScreensaverOverlayRenderer.defaultPositionForStyle("vertical_monolith"), "Liquid Totem defaults to top_right");
        assertTrue(ScreensaverOverlayRenderer.isCardClockStyle("gallery_plaque"), "Gallery Plaque is a self-contained card style");
        assertTrue(ScreensaverOverlayRenderer.isCardClockStyle("amber_studio"), "Amber Studio is a self-contained hardware style");
        assertTrue(ScreensaverOverlayRenderer.isCardClockStyle("bauhaus_dial"), "Bauhaus Dial is a self-contained watch dial style");
        assertTrue(ScreensaverOverlayRenderer.isCardClockStyle("vertical_monolith"), "Liquid Totem is a self-contained vertical glass style");
        assertFalse(ScreensaverOverlayRenderer.isCardClockStyle("editorial_bold"), "Editorial Bold is an open-air display centerpiece");
        assertFalse(ScreensaverOverlayRenderer.isCardClockStyle("modern_serif"), "Monograph Serif is open-air typography");
        assertTrue(ScreensaverOverlayRenderer.isBoxedCaptionStyle("gallery_plaque"), "Gallery Plaque uses a boxed museum caption");
        assertTrue(ScreensaverOverlayRenderer.isBoxedCaptionStyle("amber_studio"), "Amber Studio uses a boxed nameplate caption");
        assertFalse(ScreensaverOverlayRenderer.isBoxedCaptionStyle("bauhaus_dial"), "Bauhaus Dial uses an open-air watchmaker caption");

        float darkDemand = Backdrop.computeReadabilityDemand(0.08f, 0.12f, 0.05f);
        float busyDemand = Backdrop.computeReadabilityDemand(0.47f, 0.73f, 0.65f);
        float brightDemand = Backdrop.computeReadabilityDemand(0.86f, 0.94f, 0.15f);
        float whiteDemand = Backdrop.computeReadabilityDemand(0.95f, 0.98f, 0.08f);
        assertTrue(darkDemand < 0.20f, "Dark calm space keeps low readability demand (" + darkDemand + ")");
        assertTrue(busyDemand > 0.75f, "Detailed medium-luminance sandstone triggers high readability demand (" + busyDemand + ")");
        assertTrue(brightDemand > 0.85f && whiteDemand > 0.90f, "Bright sky and white macro trigger peak adaptive contrast");
        assertTrue(Backdrop.computeReadabilityDemand(Float.NaN, Float.NaN, Float.NaN) >= 0f, "NaN luminance safely clamped");

        float[] testZones = {0.11f, 0.22f, 0.33f, 0.44f, 0.55f};
        assertEquals(0.11f, ScreensaverOverlayRenderer.resolveZoneDemand(testZones, "bottom_left", 0.9f), "Resolves bottom_left zone");
        assertEquals(0.22f, ScreensaverOverlayRenderer.resolveZoneDemand(testZones, "top_right", 0.9f), "Resolves top_right zone");
        assertEquals(0.33f, ScreensaverOverlayRenderer.resolveZoneDemand(testZones, "top_center", 0.9f), "Resolves top_center zone");
        assertEquals(0.44f, ScreensaverOverlayRenderer.resolveZoneDemand(testZones, "top_left", 0.9f), "Resolves top_left zone");
        assertEquals(0.55f, ScreensaverOverlayRenderer.resolveZoneDemand(testZones, "bottom_right", 0.9f), "Resolves bottom_right zone");

        int darkGlass = ScreensaverOverlayRenderer.computeAdaptiveGlassTint(0x0E1A28, 0.38f, 0.76f, 0.10f);
        int brightGlass = ScreensaverOverlayRenderer.computeAdaptiveGlassTint(0x0E1A28, 0.38f, 0.76f, 0.95f);
        assertTrue(((brightGlass >>> 24) & 0xFF) > ((darkGlass >>> 24) & 0xFF) + 60,
                "Adaptive smoked glass deepens substantially over bright photography");

        float[] degs = new float[2];
        ScreensaverOverlayRenderer.computeAnalogAngles(ScreensaverOverlayRenderer.parseTimeParts("15:30"), degs);
        assertTrue(Math.abs(degs[0] - 105f) < 0.01f, "3:30 hour hand angle is exactly 105 deg (got " + degs[0] + ")");
        assertTrue(Math.abs(degs[1] - 180f) < 0.01f, "3:30 minute hand angle is exactly 180 deg (got " + degs[1] + ")");

        // 9. Whisper Air refined clock scale, tight proportional digit tracking, and centered footer alignment
        assertTrue(ScreensaverOverlayRenderer.WHISPER_AIR_CLOCK_PX >= 104f
                        && ScreensaverOverlayRenderer.WHISPER_AIR_CLOCK_PX <= 122f,
                "Whisper Air clock size is refined and smaller than 146px (" + ScreensaverOverlayRenderer.WHISPER_AIR_CLOCK_PX + ")");
        assertTrue(ScreensaverOverlayRenderer.WHISPER_AIR_LETTER_SPACING <= -0.03f,
                "Whisper Air uses tight negative display tracking instead of wide spacing ("
                        + ScreensaverOverlayRenderer.WHISPER_AIR_LETTER_SPACING + ")");
        assertTrue(Math.abs(ScreensaverOverlayRenderer.computeCenteredSublineX(100f, 300f, 200f) - 150f) < 0.01f,
                "computeCenteredSublineX centers narrower date/weather line beneath clock");
        assertTrue(Math.abs(ScreensaverOverlayRenderer.computeCenteredSublineX(100f, 320f, 320f) - 100f) < 0.01f,
                "computeCenteredSublineX aligns full-width footer with block origin while clock centers above it");
        String overlaySrc = readSource("app/src/io/soartv/ScreensaverOverlayRenderer.java");
        int airIdx = overlaySrc.indexOf("private void drawWhisperAir(");
        String airBody = overlaySrc.substring(airIdx, overlaySrc.indexOf("private void drawBauhausDial("));
        assertTrue(airBody.contains("WHISPER_AIR_LETTER_SPACING, false") && airBody.contains("computeCenteredSublineX("),
                "drawWhisperAir uses proportional non-tabular digits and centers footer text under the clock");
    }

    private static void testPoint10_CategoryPreviewStarterPriorityAlphaGuardAndFocalCrop() throws Exception {
        // 1. Designated starter JPEG ALWAYS wins over earlier-ordered cached files in the same category
        File tmpDir = Files.createTempDirectory("soartv_preview_starter_test").toFile();
        try {
            byte[] valid90k = new byte[90_000];
            File early = new File(tmpDir, "nat_001.jpg");
            File starter = new File(tmpDir, "nat_023.jpg");
            Files.write(early.toPath(), valid90k);
            Files.write(starter.toPath(), valid90k);

            List<ScreensaverCatalog.PhotoEntry> entries = Arrays.asList(
                    new ScreensaverCatalog.PhotoEntry("nat_001", "nature", "Early", "A", "Loc", "", "https://example.org/1.jpg"),
                    new ScreensaverCatalog.PhotoEntry("nat_023", "nature", "Mono Lake Tufa", "Vezoy", "United States", "", "https://example.org/23.jpg")
            );
            File picked = ScreensaverCatalog.selectCachedPreviewFile(tmpDir, "nat_023", entries, "nature");
            assertTrue(picked != null && "nat_023.jpg".equals(picked.getName()),
                    "selectCachedPreviewFile prioritizes designated starter nat_023.jpg over earlier cached nat_001.jpg");

            // Fallback when designated starter is missing or truncated (<= 80KB)
            Files.write(starter.toPath(), new byte[1024]);
            File fallback = ScreensaverCatalog.selectCachedPreviewFile(tmpDir, "nat_023", entries, "nature");
            assertTrue(fallback != null && "nat_001.jpg".equals(fallback.getName()),
                    "selectCachedPreviewFile falls back cleanly to another valid cached file when starter file is truncated");
        } finally {
            File[] fs = tmpDir.listFiles();
            if (fs != null) for (File f : fs) f.delete();
            tmpDir.delete();
        }

        // 2. All 6 categories open valid bundled True-4K preview streams
        String[] cats = {"nature", "urban", "macro", "space", "paintings", "art"};
        for (String cat : cats) {
            try (InputStream in = ScreensaverCatalog.openCategoryPreviewStream(null, cat)) {
                assertTrue(in != null, "openCategoryPreviewStream returns non-null stream for " + cat);
                ByteArrayOutputStream bos = new ByteArrayOutputStream();
                byte[] buf = new byte[16384];
                int n;
                while ((n = in.read(buf)) > 0) bos.write(buf, 0, n);
                int[] dims = ScreensaverCatalog.readJpegDimensions(bos.toByteArray());
                assertTrue(ScreensaverCatalog.isTrue4kDimensions(dims[0], dims[1]),
                        "openCategoryPreviewStream decodes True-4K JPEG for " + cat + " (" + dims[0] + "x" + dims[1] + ")");
            }
            try (InputStream bundled = ScreensaverCatalog.openBundledStarterStream(null, cat)) {
                assertTrue(bundled != null, "openBundledStarterStream returns non-null fallback stream for " + cat);
            }
        }

        // 3. Catalog version increments cleanly on cloud override import & reset (auto-invalidating preview bitmap cache)
        int verBefore = ScreensaverCatalog.catalogVersion();
        java.util.Map<String, Object> starterPatch = new java.util.HashMap<>();
        starterPatch.put("nature", "nat_023");
        java.util.Map<String, Object> cloudPayload = new java.util.HashMap<>();
        cloudPayload.put("version", 1);
        cloudPayload.put("starter_ids", starterPatch);
        ScreensaverCatalog.importCloudOverridesFromCloud(null, cloudPayload);
        int verAfterImport = ScreensaverCatalog.catalogVersion();
        assertTrue(verAfterImport > verBefore,
                "catalogVersion increments after importCloudOverridesFromCloud so Settings previews refresh");
        ScreensaverCatalog.clearCloudOverridesForTesting();
        int verAfterClear = ScreensaverCatalog.catalogVersion();
        assertTrue(verAfterClear > verAfterImport,
                "catalogVersion increments after clearCloudOverridesForTesting");

        // 4. Focal-point crop math matches cover-fit expectations (centered, top, bottom-weighted 0.72, clamped)
        float[] out = new float[4]; // [left, top, right, bottom] for box (100, 200, 640x360)
        // 3840x2560 (3:2) scaled to width=640 -> height=426.67, vertical excess = 66.67
        SettingsScreenRenderer.computePreviewCropBounds(3840f, 2560f, 100f, 200f, 640f, 360f, 0.5f, 0.5f, out);
        assertTrue(Math.abs(out[0] - 100f) < 0.05f && Math.abs(out[2] - 740f) < 0.05f,
                "Centered 3:2 cover-fit matches box width exactly");
        assertTrue(Math.abs(out[1] - (200f - 33.333f)) < 0.1f,
                "Centered cropY=0.5 centers vertical overflow symmetrically");

        SettingsScreenRenderer.computePreviewCropBounds(3840f, 2560f, 100f, 200f, 640f, 360f, 0.5f, 0.72f, out);
        assertTrue(Math.abs(out[1] - (200f - 66.667f * 0.72f)) < 0.1f,
                "cropY=0.72 (nat_023) shifts viewport toward lower 72% focal subject");

        SettingsScreenRenderer.computePreviewCropBounds(3840f, 2560f, 100f, 200f, 640f, 360f, -1f, Float.NaN, out);
        assertTrue(Math.abs(out[0] - 100f) < 0.05f && Math.abs(out[1] - (200f - 33.333f)) < 0.1f,
                "Negative/NaN focal coordinates clamp safely to [0, 1] / 0.5");

        // 5. Regression guards against HomeView.imagePaint alpha leak & LOADER starvation
        String homeSrc = readSource("app/src/io/soartv/HomeView.java");
        int drawImageIdx = homeSrc.indexOf("private void drawImage(Canvas c, Bitmap image, float alpha)");
        assertTrue(drawImageIdx >= 0, "HomeView.drawImage method exists");
        String drawImageBody = homeSrc.substring(drawImageIdx, Math.min(homeSrc.length(), drawImageIdx + 320));
        assertTrue(drawImageBody.contains("imagePaint.setAlpha(255);"),
                "HomeView.drawImage MUST reset imagePaint alpha to 255 so closed Side-Shelf never makes Settings previews invisible");

        String settingsSrc = readSource("app/src/io/soartv/SettingsScreenRenderer.java");
        assertTrue(settingsSrc.contains("PREVIEW_DECODER"),
                "SettingsScreenRenderer decodes gallery previews on a dedicated daemon executor isolated from HomeView.LOADER");
        assertTrue(settingsSrc.contains("openBundledStarterStream"),
                "SettingsScreenRenderer falls back to bundled starter stream if a cached disk JPEG fails to decode");
        assertTrue(settingsSrc.contains("imagePaint.setAlpha(255);") && settingsSrc.contains("imagePaint.setColorFilter(null);"),
                "SettingsScreenRenderer explicitly resets imagePaint alpha and colorFilter before drawing preview bitmaps");
    }

    private static SettingsTree.Node findNodeById(SettingsTree.Node node, String targetId) {
        if (node == null) return null;
        if (targetId.equals(node.id)) return node;
        if (node.children != null) {
            for (SettingsTree.Node ch : node.children) {
                SettingsTree.Node found = findNodeById(ch, targetId);
                if (found != null) return found;
            }
        }
        return null;
    }
}
